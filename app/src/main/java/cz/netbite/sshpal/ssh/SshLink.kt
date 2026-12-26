package cz.netbite.sshpal.ssh

import cz.netbite.sshpal.term.shellQuote
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import net.schmizz.concurrent.Event
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.connection.ConnectionException
import net.schmizz.sshj.connection.channel.OpenFailException
import net.schmizz.sshj.connection.channel.direct.PTYMode
import net.schmizz.sshj.connection.channel.direct.Session
import net.schmizz.sshj.connection.channel.direct.SessionChannel
import net.schmizz.sshj.connection.channel.direct.SessionFactory
import net.schmizz.sshj.sftp.SFTPClient
import net.schmizz.sshj.sftp.SFTPEngine
import java.io.ByteArrayOutputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** @param instead the words of a server that did not run the script at all, for example because a password has to be changed first */
data class ExecResult(val exit: Int?, val output: String, val timedOut: Boolean = false, val instead: String = "")

/** One authenticated connection: a terminal channel and short read-only commands beside it. */
class SshLink internal constructor(private val client: SSHClient) {

    // sshd allows ten channels per connection by default.
    private val permits = Semaphore(4)

    /** Opened before anybody needs them. */
    private val spare = ConcurrentLinkedQueue<CompletableFuture<QuickSession>>()

    /** The next [count] commands or terminals find their channel open and wait one round trip less. */
    fun ahead(count: Int) = repeat(count - spare.size) {
        val next = CompletableFuture<QuickSession>().also(spare::add)
        thread(isDaemon = true, name = "ssh-ahead") {
            try { next.complete(open()) } catch (e: Exception) { next.completeExceptionally(e) }
        }
    }

    private fun session(): QuickSession {
        while (true) {
            val next = spare.poll() ?: return open()
            // A refusal says little: the server may have room again. A line that does not answer has had its time.
            try {
                next.get().let { if (it.isOpen) return it }
            } catch (e: ExecutionException) {
                if (e.cause !is OpenFailException) throw java.io.IOException(e.cause)
            }
        }
    }

    /** The library answers with an [IllegalStateException] when the line went down a moment ago; that is a lost line like any other. */
    private fun open(): QuickSession = try {
        check(isOpen)
        QuickSession(client).also { it.open() }
    } catch (e: IllegalStateException) {
        throw java.io.IOException(e)
    }

    val isOpen: Boolean get() = client.isConnected && client.isAuthenticated

    /**
     * Runs a POSIX sh script and returns what it printed (errors included), without the last line breaks.
     * The script travels over stdin, so the account's login shell never has to parse it.
     *
     * @param openly it may stand in the command itself, where every user of the server can read it. That saves a round
     *   trip: a server takes no input before the command runs. Only for what each login shell reads the same way.
     */
    suspend fun exec(script: String, timeoutMs: Long = 15_000, openly: Boolean = false): ExecResult = permits.withPermit {
        withContext(Dispatchers.IO) {
            val session = session()
            var finished = false
            var timedOut = false
            val out = ByteArrayOutputStream()
            val watchdog = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    delay(timeoutMs)
                    timedOut = true
                } finally {
                    if (!finished) thread(isDaemon = true) { runCatching { session.close() } }
                }
            }
            try {
                val inside = openly && script.none { it in "\n\\!" }
                val command = session.exec(if (inside) "sh -c " + shellQuote("{ $script; } </dev/null 2>&1") else "sh -s")
                session.confirm()
                try {
                    command.outputStream.use { if (!inside) it.write("{\n$script\n} </dev/null 2>&1\n".toByteArray()) }
                } catch (e: java.io.IOException) {
                    // A server that runs nothing hangs up before it has listened. It said why.
                    if (!isOpen) throw e
                }
                val buffer = ByteArray(16 * 1024)
                while (true) {
                    val n = command.inputStream.read(buffer)
                    if (n < 0) break
                    if (out.size() < MAX_OUTPUT) out.write(buffer, 0, n)
                }
                if (!timedOut) runCatching { command.join(2, TimeUnit.SECONDS) }
                // The script says everything on the first channel, errors too: the second one is the server's own.
                val instead = if (timedOut || out.size() > 0 || command.exitStatus == 0) "" else runCatching { words(command.errorStream) }.getOrDefault("")
                ExecResult(command.exitStatus, out.toString("UTF-8").trimEnd('\n', '\r'), timedOut, instead)
            } catch (e: java.io.IOException) {
                if (timedOut) ExecResult(null, out.toString("UTF-8").trimEnd('\n', '\r'), true) else throw e
            } finally {
                finished = true
                watchdog.cancel()
                runCatching { session.close() }
            }
        }
    }

    /**
     * Asks the server for a sign of life: one round trip, no channel, and no waiting for long commands to end.
     * Blocks, on a dead line possibly longer than [timeoutMs].
     */
    fun answers(timeoutMs: Long): Boolean = try {
        client.connection.sendGlobalRequest("keepalive@openssh.com", true, ByteArray(0)).tryRetrieve(timeoutMs, TimeUnit.MILLISECONDS) != null
    } catch (_: ConnectionException) {
        // Servers refuse this request, and a refusal is an answer too.
        isOpen
    }

    /** Starts [command] on a terminal of the given size. */
    suspend fun openTerminal(command: String, columns: Int, rows: Int): TerminalChannel = withContext(Dispatchers.IO) {
        val session = session()
        session.allocatePTY("xterm-256color", columns, rows, 0, 0, emptyMap())
        TerminalChannel(session, session.exec(command)).also { session.confirm() }
    }

    /** Opens file transfer on this connection; a server that answers with something else ends in an [java.io.IOException]. */
    suspend fun openSftp(timeoutMs: Long = 15_000): SFTPClient = withContext(Dispatchers.IO) {
        var session: Session? = null
        // The library waits for the greeting without a limit.
        val watchdog = launch(start = CoroutineStart.UNDISPATCHED) {
            delay(timeoutMs)
            thread(isDaemon = true) { runCatching { session?.close() } }
        }
        try {
            SFTPClient(SFTPEngine(object : SessionFactory by client { override fun startSession() = client.startSession().also { session = it } }).init())
        } catch (e: Exception) {
            thread(isDaemon = true) { runCatching { session?.close() } }
            throw if (e is java.io.IOException || e is kotlinx.coroutines.CancellationException) e else java.io.IOException(e)
        } finally {
            watchdog.cancel()
        }
    }

    /** Ends the connection without waiting for a server that may be gone. */
    fun close() {
        thread(isDaemon = true, name = "ssh-close") {
            val goodbye = thread(isDaemon = true) { runCatching { client.disconnect() } }
            goodbye.join(1_500)
            runCatching { client.socket?.close() }
        }
    }

    /** For a path known to be dead: readers fail at once, and what was typed but never left the phone is thrown away. */
    fun abort() {
        thread(isDaemon = true, name = "ssh-abort") {
            // Otherwise Android goes on delivering it, and a command could run after the person typed it again.
            runCatching { client.socket?.setSoLinger(true, 0) }
            runCatching { client.socket?.close() }
        }
    }

    private fun words(from: java.io.InputStream): String {
        val buffer = ByteArray(MAX_WORDS)
        var size = 0
        while (size < MAX_WORDS) size += from.read(buffer, size, MAX_WORDS - size).also { if (it < 0) return String(buffer, 0, size).trim() }
        return String(buffer, 0, size).trim()
    }

    private companion object {
        const val MAX_OUTPUT = 1024 * 1024
        const val MAX_WORDS = 4096
    }
}

/**
 * The library waits for the server's yes after every request. The server takes them in order anyway: here they are sent
 * at once, and [confirm] waits for all the answers. They come before the first output, so it costs nothing. Input has to
 * wait for them: until the command runs, OpenSSH takes none, and the library drops it without a word.
 */
private class QuickSession(client: SSHClient) : SessionChannel(client.connection, client.remoteCharset) {
    private val asked = mutableListOf<Event<ConnectionException>>()

    override fun allocatePTY(term: String, cols: Int, rows: Int, width: Int, height: Int, modes: Map<PTYMode, Int>) {
        val size = Buffer.PlainBuffer().putString(term).putUInt32(cols.toLong()).putUInt32(rows.toLong()).putUInt32(width.toLong()).putUInt32(height.toLong())
        asked += sendChannelRequest("pty-req", true, size.putBytes(PTYMode.encode(modes)))
    }

    override fun exec(command: String): Session.Command {
        asked += sendChannelRequest("exec", true, Buffer.PlainBuffer().putString(command, remoteCharset))
        return this
    }

    fun confirm() = asked.forEach { it.await(conn.timeoutMs.toLong(), TimeUnit.MILLISECONDS) }
}

class TerminalChannel internal constructor(private val session: Session, private val command: Session.Command) {

    val exitStatus: Int? get() = command.exitStatus

    /** Blocks; returns -1 at the end. */
    fun read(buffer: ByteArray): Int = command.inputStream.read(buffer)

    fun write(bytes: ByteArray) {
        command.outputStream.write(bytes)
        command.outputStream.flush()
    }

    fun resize(columns: Int, rows: Int) {
        (session as Session.Shell).changeWindowDimensions(columns, rows, 0, 0)
    }

    fun awaitExit() {
        runCatching { command.join(1, TimeUnit.SECONDS) }
    }

    fun close() {
        runCatching { session.close() }
    }
}
