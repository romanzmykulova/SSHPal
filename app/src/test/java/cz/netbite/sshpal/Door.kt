package cz.netbite.sshpal

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * A door before the lab server that behaves like a bad mobile line. Bytes keep their order and are never lost on an
 * open connection, as with TCP: they come late, or wait until the line speaks again.
 */
class Door(private val port: Int, @Volatile var delayMs: Long = 0) {
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val pairs = CopyOnWriteArrayList<Pair>()
    val localPort: Int get() = socket.localPort
    val up = AtomicLong()
    val down = AtomicLong()
    val opened = AtomicLong()

    private class Piece(val bytes: ByteArray, val due: Long)

    private inner class Pair(val phone: Socket, val server: Socket) {
        @Volatile var silent = false
        @Volatile var thrownAway = false

        fun start() {
            carry(phone, server, up)
            carry(server, phone, down)
        }

        private fun carry(from: Socket, to: Socket, count: AtomicLong) {
            val waiting = LinkedBlockingQueue<Piece>()
            thread(isDaemon = true) {
                val buffer = ByteArray(65536)
                try {
                    while (true) {
                        val n = from.getInputStream().read(buffer)
                        if (n < 0) break
                        count.addAndGet(n.toLong())
                        waiting.put(Piece(buffer.copyOf(n), System.nanoTime() + delayMs * 1_000_000))
                    }
                } catch (_: java.io.IOException) {
                    // Reset, not closed: the kernel of the sender threw away what had not left yet.
                    thrownAway = true
                }
                waiting.put(Piece(ByteArray(0), System.nanoTime() + delayMs * 1_000_000))
            }
            thread(isDaemon = true) {
                runCatching {
                    while (true) {
                        val piece = waiting.take()
                        val wait = (piece.due - System.nanoTime()) / 1_000_000
                        if (wait > 0) Thread.sleep(wait)
                        while (silent) Thread.sleep(5)
                        if (piece.bytes.isEmpty() || thrownAway) break
                        to.getOutputStream().write(piece.bytes)
                    }
                }
                runCatching { to.close() }
            }
        }
    }

    init {
        thread(isDaemon = true) {
            runCatching {
                while (true) {
                    val phone = socket.accept().apply { tcpNoDelay = true }
                    opened.incrementAndGet()
                    Pair(phone, Socket("127.0.0.1", port).apply { tcpNoDelay = true }).also { pairs += it }.start()
                }
            }
        }
    }

    /** The open connections fall silent without an end; new ones work. */
    fun silence() = pairs.forEach { it.silent = true }

    /** The silent ones speak again and deliver what waited. */
    fun speak() = pairs.forEach { it.silent = false }

    fun close() {
        runCatching { socket.close() }
        pairs.forEach { it.silent = false; runCatching { it.phone.close() }; runCatching { it.server.close() } }
    }

    companion object {
        /** SSHPAL_LAB_DELAY=60 puts a line of 60 ms each way before the server of the screen tests. */
        fun onTheWayTo(port: Int): Int = System.getenv("SSHPAL_LAB_DELAY")?.toLongOrNull()?.let { Door(port, it).localPort } ?: port
    }
}
