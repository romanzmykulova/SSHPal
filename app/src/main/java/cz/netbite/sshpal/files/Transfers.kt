package cz.netbite.sshpal.files

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Something on its way; [total] is null when nobody knows the size. */
data class Moving(val up: Boolean, val name: String, val index: Int, val count: Int, val done: Long, val total: Long?)

/** How it ended. [folder] is where the files are now, null on the phone. */
sealed interface Moved {
    data class Up(val folder: String, val names: List<String>, val numbered: List<String>, val forAgent: Boolean) : Moved
    data class Saved(val count: Int) : Moved
    data class Share(val files: List<File>, /** With an app that shows it, instead of one that takes it. */ val open: Boolean = false) : Moved
    data class Failed(val error: Throwable, val name: String, val doneBefore: Int) : Moved
}

/** One server's transfers, one after another; they go on when the person looks at another screen of the app. */
class Transfers(private val context: Context, private val files: ServerFiles, private val scope: CoroutineScope) {

    private val _now = MutableStateFlow<Moving?>(null)
    val now: StateFlow<Moving?> = _now.asStateFlow()

    /** Stays until a screen has shown it. */
    val ended = MutableStateFlow<Moved?>(null)
    private val jobs = ArrayList<Job>()
    private var current: Progress? = null

    init {
        scope.launch(Dispatchers.IO) { tidy() }
    }

    fun cancel() {
        jobs.forEach { it.cancel() }
        jobs.clear()
        current = null
        _now.value = null
    }

    /** Into [folder], or into the private folder for an agent when it is null. */
    fun upload(uris: List<Uri>, folder: String?) = start(uris.size) { progress ->
        val where = folder ?: files.privateFolder()
        val names = ArrayList<String>()
        val numbered = ArrayList<String>()
        for (uri in uris) {
            val (given, size) = withContext(Dispatchers.IO) { about(uri) }
            val name = Paths.fileName(given, plain = folder == null)
            progress.begin(true, name, size)
            val input = withContext(Dispatchers.IO) { runCatching { context.contentResolver.openInputStream(uri) }.getOrNull() } ?: throw FileException(FileTrouble.Phone)
            val final = input.use { files.upload(where, name, it, plainNames = folder == null, onBytes = progress::add) }
            if (final != name) numbered += final
            names += final
        }
        Moved.Up(where, names, numbered, forAgent = folder == null)
    }

    fun save(path: String, to: Uri) = start(1) { progress ->
        fetch(path, to, progress)
        Moved.Saved(1)
    }

    /** Android's own file store gives a taken name a number. */
    fun saveAll(paths: List<String>, tree: Uri) = start(paths.size) { progress ->
        val resolver = context.contentResolver
        val folder = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        for (path in paths) {
            val name = Paths.fileName(Paths.name(path))
            val to = withContext(Dispatchers.IO) { DocumentsContract.createDocument(resolver, folder, "application/octet-stream", name) } ?: throw FileException(FileTrouble.Phone)
            fetch(path, to, progress)
        }
        Moved.Saved(paths.size)
    }

    fun share(paths: List<String>, open: Boolean = false) = start(paths.size) { progress ->
        val box = File(context.cacheDir, "$SHARED/${System.currentTimeMillis()}")
        withContext(Dispatchers.IO) { tidy() }
        Moved.Share(paths.mapIndexed { i, path ->
            val file = withContext(Dispatchers.IO) { File(box, "$i").apply { mkdirs() }.resolve(Paths.fileName(Paths.name(path))) }
            progress.begin(false, file.name, files.size(path))
            withContext(Dispatchers.IO) { file.outputStream() }.use { files.download(path, it, progress::add) }
            file
        }, open)
    }

    /** A file that did not arrive whole is not left on the phone. */
    private suspend fun fetch(path: String, to: Uri, progress: Progress) {
        var complete = false
        try {
            progress.begin(false, Paths.name(path), files.size(path))
            val out = withContext(Dispatchers.IO) { context.contentResolver.openOutputStream(to, "w") } ?: throw FileException(FileTrouble.Phone)
            out.use { files.download(path, it, progress::add) }
            complete = true
        } finally {
            if (!complete) withContext(NonCancellable + Dispatchers.IO) { runCatching { DocumentsContract.deleteDocument(context.contentResolver, to) } }
        }
    }

    private fun about(uri: Uri): Pair<String?, Long?> {
        if (uri.scheme != ContentResolver.SCHEME_CONTENT) return uri.lastPathSegment to null
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) to (if (c.isNull(1)) null else c.getLong(1)) else null
            }
        }.getOrNull() ?: (uri.lastPathSegment to null)
    }

    /** The app a file was shared with may still read it for a while. */
    private fun tidy() {
        val old = System.currentTimeMillis() - 3_600_000
        File(context.cacheDir, SHARED).listFiles()?.filter { (it.name.toLongOrNull() ?: 0) < old }?.forEach { it.deleteRecursively() }
    }

    private inner class Progress(val count: Int) {
        var index = 0
        private var shownAt = 0L
        private var bytes = 0L
        private lateinit var moving: Moving

        fun begin(up: Boolean, name: String, total: Long?) {
            index++
            bytes = 0
            moving = Moving(up, name, index, count, 0, total?.takeIf { it > 0 })
            show(moving)
        }

        /** A cancelled transfer may need a moment to notice; it no longer speaks. */
        private fun show(what: Moving) {
            if (current === this) _now.value = what
        }

        fun add(n: Long) {
            bytes += n
            val now = System.nanoTime() / 1_000_000
            if (now - shownAt < 100) return
            shownAt = now
            show(moving.copy(done = bytes))
        }
    }

    private fun start(count: Int, work: suspend (Progress) -> Moved) {
        if (count == 0) return
        val before = jobs.lastOrNull()
        val progress = Progress(count)
        jobs += scope.launch {
            before?.join()
            current = progress
            val result = try {
                work(progress)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ensureActive()
                Moved.Failed(e, _now.value?.name.orEmpty(), (progress.index - 1).coerceAtLeast(0))
            }
            current = null
            jobs.removeAt(0)
            _now.value = null
            ended.value = result
        }
    }

    companion object {
        const val SHARED = "shared"
    }
}
