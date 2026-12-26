package cz.netbite.sshpal.files

import cz.netbite.sshpal.term.ServerConnection
import cz.netbite.sshpal.term.Tmux
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import net.schmizz.sshj.sftp.FileAttributes
import net.schmizz.sshj.sftp.FileMode
import net.schmizz.sshj.sftp.OpenMode
import net.schmizz.sshj.sftp.RemoteFile
import net.schmizz.sshj.sftp.Response
import net.schmizz.sshj.sftp.SFTPClient
import net.schmizz.sshj.sftp.SFTPException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.EnumSet
import java.util.concurrent.TimeoutException
import kotlin.random.Random

enum class Kind { Folder, File, Special, LostLink }

data class Entry(
    val name: String,
    val kind: Kind,
    val size: Long,
    /** Seconds since 1970. */
    val changed: Long,
    val link: Boolean = false,
) {
    val hidden: Boolean get() = name.startsWith(".")
}

enum class FileTrouble {
    NotConnected, NoSftp, ShellPrints, NotAllowed, NotThere, NotAFolder, IsAFolder, Special, UnreadableName, ServerFull, Slow, NoPrivateFolder, Phone, Other
}

class FileException(val why: FileTrouble, val detail: String = "", cause: Throwable? = null) : IOException("$why $detail", cause)

/** A file or folder as it is behind every link; [real] is where that is. */
data class Found(val real: String, val kind: Kind, val size: Long, val changed: Long, val uid: Int, val othersWrite: Boolean)

/** The beginning or the end of a file. */
class Piece(val bytes: ByteArray, val size: Long, val from: Long) {
    val whole: Boolean get() = from == 0L && bytes.size >= size
}

/** Files of one server over SFTP on the connection that is open anyway. Reads, and adds new files; never overwrites, renames or deletes what is there. */
class ServerFiles(private val connection: ServerConnection, private val scope: CoroutineScope) {

    private val lock = Mutex()
    private var client: SFTPClient? = null
    private var users = 0
    private var closing: Job? = null

    /** Unfinished uploads a broken connection left behind: ours, so they are removed on the next occasion. */
    private val unfinished = LinkedHashSet<String>()

    suspend fun home(): String = use { it.canonicalize(".") }

    /** Folders first, then by name as people sort; a link says where it leads. */
    suspend fun list(folder: String): List<Entry> = use { sftp ->
        val found = sftp.ls(folder).map { it.name to it.attributes }
        val links = found.filter { it.second.type == FileMode.Type.SYMLINK }.map { it.first }
        val behind = coroutineScope {
            links.withIndex().groupBy { it.index % 16 }.values.map { share ->
                async(Dispatchers.IO) {
                    share.map { (_, name) ->
                        ensureActive()
                        name to runCatching { sftp.stat(Paths.join(folder, name)) }.getOrNull()
                    }
                }
            }.awaitAll().flatten().toMap()
        }
        found.map { (name, own) ->
            if (own.type == FileMode.Type.SYMLINK) behind[name]?.let { entry(name, it, link = true) } ?: Entry(name, Kind.LostLink, 0, own.mtime, link = true)
            else entry(name, own, link = false)
        }.sortedWith(ORDER)
    }

    private fun entry(name: String, a: FileAttributes, link: Boolean) = Entry(name, kind(a), a.size, a.mtime, link)

    private fun kind(a: FileAttributes) = when (a.type) {
        FileMode.Type.DIRECTORY -> Kind.Folder
        FileMode.Type.REGULAR -> Kind.File
        else -> Kind.Special
    }

    suspend fun isFolder(path: String): Boolean = use { it.stat(path).type == FileMode.Type.DIRECTORY }

    /** What of [paths] is there. A path that is not, or may not be seen, is simply missing. */
    suspend fun find(paths: Collection<String>): Map<String, Found> = use { sftp ->
        coroutineScope {
            paths.distinct().withIndex().groupBy { it.index % 16 }.values.map { share ->
                async(Dispatchers.IO) {
                    share.mapNotNull { (_, path) ->
                        ensureActive()
                        try {
                            val a = sftp.stat(path)
                            path to Found(sftp.canonicalize(path), kind(a), a.size, a.mtime, a.uid, a.mode.permissionsMask and 2 != 0)
                        } catch (e: SFTPException) {
                            if (e.statusCode !in ANSWERS) throw e
                            null
                        }
                    }
                }
            }.awaitAll().flatten().toMap()
        }
    }

    /** Whether git keeps something here or in a folder above. */
    suspend fun inRepository(folder: String): Boolean = use { sftp ->
        coroutineScope { Paths.steps(folder).map { step -> async(Dispatchers.IO) { runCatching { sftp.lstat(Paths.join(step, ".git")) }.isSuccess } }.awaitAll().any { it } }
    }

    /** At most [limit] bytes, from the beginning or the end. The size is not believed: files in /proc claim to be empty. */
    suspend fun read(path: String, limit: Int, end: Boolean = false): Piece = use { sftp ->
        val size = regular(sftp, path).size
        val from = if (end) (size - limit).coerceAtLeast(0) else 0
        sftp.open(path).use { file ->
            val out = ByteArray(limit)
            var n = 0
            file.ReadAheadRemoteFileInputStream(READ_AHEAD, from).use { input ->
                while (n < limit) {
                    currentCoroutineContext().ensureActive()
                    val got = input.read(out, n, minOf(limit - n, CHUNK))
                    if (got < 0) break
                    n += got
                }
            }
            Piece(out.copyOf(n), maxOf(size, from + n), from)
        }
    }

    /** Opening a pipe or a device can hang the server's side for good. */
    private fun regular(sftp: SFTPClient, path: String): FileAttributes = sftp.stat(path).also {
        when (kind(it)) {
            Kind.Folder -> throw FileException(FileTrouble.IsAFolder)
            Kind.File -> Unit
            else -> throw FileException(FileTrouble.Special)
        }
    }

    suspend fun size(path: String): Long = use { regular(it, path).size }

    suspend fun download(path: String, to: OutputStream, onBytes: (Long) -> Unit) = use { sftp ->
        regular(sftp, path)
        sftp.open(path).use { file ->
            val buffer = ByteArray(CHUNK)
            file.ReadAheadRemoteFileInputStream(READ_AHEAD).use { input ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val n = input.read(buffer)
                    if (n < 0) break
                    try { to.write(buffer, 0, n) } catch (e: IOException) { throw FileException(FileTrouble.Phone, e.message.orEmpty(), e) }
                    onBytes(n.toLong())
                }
            }
        }
    }

    /**
     * Writes a new file and returns its final name. Until it is complete it has a hidden name of its own; then it
     * takes the first free name, by a rename that OpenSSH refuses when somebody took the name meanwhile.
     */
    suspend fun upload(folder: String, name: String, from: InputStream, plainNames: Boolean = false, onBytes: (Long) -> Unit): String = use { sftp ->
        val part = Paths.join(folder, ".sshpal-upload-${Random.nextLong().toULong().toString(36)}")
        var ours = false
        try {
            sftp.open(part, EnumSet.of(OpenMode.WRITE, OpenMode.CREAT, OpenMode.EXCL)).use { file ->
                ours = true
                file.RemoteFileOutputStream(0, UNCONFIRMED).use { out ->
                    val buffer = ByteArray(CHUNK)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = try { from.read(buffer) } catch (e: IOException) { throw FileException(FileTrouble.Phone, e.message.orEmpty(), e) }
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        onBytes(n.toLong())
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            var n = 1
            while (true) {
                val free = Paths.numbered(name, n++, space = !plainNames)
                val target = Paths.join(folder, free)
                if (exists(sftp, target)) continue
                try {
                    sftp.rename(part, target)
                    ours = false
                    return@use free
                } catch (e: SFTPException) {
                    if (n > MAX_NUMBER || !exists(sftp, target)) throw e
                }
            }
            @Suppress("UNREACHABLE_CODE") name
        } finally {
            if (ours) withContext(NonCancellable) { if (runCatching { sftp.rm(part) }.isFailure) unfinished += part }
        }
    }

    private fun exists(sftp: SFTPClient, path: String): Boolean = try {
        sftp.lstat(path)
        true
    } catch (e: SFTPException) {
        if (e.statusCode != Response.StatusCode.NO_SUCH_FILE) throw e
        false
    }

    /** A folder only this user can enter, outside every project; made on first use. */
    suspend fun privateFolder(): String {
        val said = connection.exec(PRIVATE_FOLDER) ?: throw FileException(FileTrouble.NotConnected)
        return said.output.substringAfterLast("sshpal-folder:", "").substringBefore('\n').takeIf { it.startsWith("/") } ?: throw FileException(FileTrouble.NoPrivateFolder)
    }

    /** Runs [block] with an open client, on the IO threads, and puts failures into [FileTrouble]s. */
    private suspend fun <T> use(block: suspend (SFTPClient) -> T): T = withContext(Dispatchers.IO) {
        val sftp = take()
        try {
            block(sftp)
        } catch (e: CancellationException) {
            throw e
        } catch (e: FileException) {
            throw e
        } catch (e: IOException) {
            // Anything but a plain refusal means that the channel is of no more use.
            if ((e as? SFTPException)?.statusCode in ANSWERS) throw FileException(meaning(e as SFTPException), e.message.orEmpty(), e)
            discard(sftp)
            throw FileException(if (generateSequence<Throwable>(e) { it.cause }.any { it is TimeoutException }) FileTrouble.Slow else FileTrouble.NotConnected, e.message.orEmpty(), e)
        } finally {
            withContext(NonCancellable) { give() }
        }
    }

    private fun meaning(e: SFTPException) = when (e.statusCode) {
        Response.StatusCode.NO_SUCH_FILE, Response.StatusCode.NO_SUCH_PATH -> FileTrouble.NotThere
        Response.StatusCode.PERMISSION_DENIED, Response.StatusCode.WRITE_PROTECT -> FileTrouble.NotAllowed
        Response.StatusCode.NO_SPACE_ON_FILESYSTEM, Response.StatusCode.QUOTA_EXCEEDED -> FileTrouble.ServerFull
        else -> FileTrouble.Other
    }

    private suspend fun take(): SFTPClient = lock.withLock {
        closing?.cancel()
        val open = client?.takeIf { it.sftpEngine.subsystem.isOpen }
        val sftp = open ?: try {
            connection.openSftp() ?: throw FileException(FileTrouble.NotConnected)
        } catch (e: IOException) {
            throw e as? FileException ?: whyNot(e)
        }
        client = sftp
        if (open == null) {
            val old = unfinished.toList()
            unfinished.clear()
            old.forEach { runCatching { sftp.rm(it) } }
        }
        users++
        sftp
    }

    /** The bare failure says nothing useful; a shell that talks when it should be silent is the usual cause. */
    private suspend fun whyNot(e: IOException): FileException {
        val said = connection.exec("echo; echo sshpal-begins") ?: return FileException(FileTrouble.NotConnected, cause = e)
        val greeting = said.output.substringBefore("sshpal-begins").trim()
        if (said.timedOut || "sshpal-begins" !in said.output) return FileException(FileTrouble.NotConnected, cause = e)
        return if (greeting.isEmpty()) FileException(FileTrouble.NoSftp, cause = e) else FileException(FileTrouble.ShellPrints, greeting.lines().first().take(80), e)
    }

    private suspend fun give() = lock.withLock {
        if (--users == 0) closing = scope.launch {
            delay(IDLE)
            lock.withLock { if (users == 0) { close(client); client = null } }
        }
    }

    private suspend fun discard(sftp: SFTPClient) = lock.withLock {
        if (client === sftp) client = null
        close(sftp)
    }

    private fun close(sftp: SFTPClient?) {
        if (sftp != null) kotlin.concurrent.thread(isDaemon = true) { runCatching { sftp.close() } }
    }

    companion object {
        private const val CHUNK = 30_000
        private const val READ_AHEAD = 16
        private const val UNCONFIRMED = 16
        private const val MAX_NUMBER = 500
        private const val IDLE = 20_000L

        private val ANSWERS = setOf(
            Response.StatusCode.NO_SUCH_FILE, Response.StatusCode.PERMISSION_DENIED, Response.StatusCode.FAILURE, Response.StatusCode.OP_UNSUPPORTED, Response.StatusCode.NO_SUCH_PATH,
            Response.StatusCode.WRITE_PROTECT, Response.StatusCode.NO_SPACE_ON_FILESYSTEM, Response.StatusCode.QUOTA_EXCEEDED, Response.StatusCode.NOT_A_DIRECTORY, Response.StatusCode.INVALID_FILENAME,
            Response.StatusCode.LINK_LOOP, Response.StatusCode.FILE_IS_A_DIRECTORY, Response.StatusCode.FILE_ALREADY_EXISTS,
        )

        val ORDER: Comparator<Entry> = compareBy<Entry> { it.kind != Kind.Folder }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }.thenBy { it.name }

        /** Others can prepare a folder of this name: one that is not ours, or is a link, is not used. */
        private val PRIVATE_FOLDER = """
            ${Tmux.ENV}
            umask 077
            t=${'$'}{TMPDIR:-/tmp}; case ${'$'}t in /*) ;; *) t=/tmp;; esac
            d=${'$'}{t%/}/sshpal-${'$'}(id -u)
            mkdir -m 700 -- "${'$'}d" 2>/dev/null
            if [ -L "${'$'}d" ] || [ ! -d "${'$'}d" ] || [ "${'$'}(ls -ldn -- "${'$'}d" | awk 'NR==1{print ${'$'}3}')" != "${'$'}(id -u)" ]; then d=${'$'}(mktemp -d "${'$'}d-XXXXXX") || exit 1; fi
            chmod 700 "${'$'}d" && echo "sshpal-folder:${'$'}d"
        """.trimIndent()
    }
}
