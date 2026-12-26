package cz.netbite.sshpal.term

import android.os.SystemClock
import cz.netbite.sshpal.ssh.ExecResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * Sends questions that come within a moment as one, and gives each its own answer. Whoever asks again and again waits
 * for [beat] in between: so all of them ask in the same moment.
 */
class Together(private val scope: CoroutineScope, private val exec: suspend (String) -> ExecResult?) {
    private class Asked(val script: String, val long: Boolean) {
        val answer = CompletableDeferred<ExecResult?>()
    }

    private var waiting = mutableListOf<Asked>()

    /** @param long its answer can be a large one: it comes after the others, and only itself falls to the limit of an answer */
    suspend fun ask(script: String, long: Boolean = false): ExecResult? {
        val mine = Asked(script, long)
        val first = synchronized(this) { waiting += mine; waiting.size == 1 }
        if (first) scope.launch(Dispatchers.Default) { delay(MOMENT); send() }.invokeOnCompletion { mine.answer.complete(null) }
        try {
            return mine.answer.await()
        } finally {
            // Nobody waits for it any more.
            mine.answer.cancel()
        }
    }

    private suspend fun send() {
        val all = synchronized(this) { waiting.also { waiting = mutableListOf() } }.filter { it.answer.isActive }.sortedBy { it.long }
        try {
            if (all.size < 2) return all.forEach { it.answer.complete(whileAsked(all, it.script)) }
            // What stands on a screen can look like anything, but nobody there knows this number.
            val nonce = Random.nextLong().toULong().toString(16)
            val said = whileAsked(all, all.joinToString("\n") { "(\n${it.script}\n)\nprintf '\\n\\001$nonce:%s\\n' $?" }) ?: return
            val pieces = split(said.output, nonce)
            all.forEachIndexed { i, asked -> asked.answer.complete(pieces.getOrNull(i)) }
        } finally {
            all.forEach { it.answer.complete(null) }
        }
    }

    /** Given up with the last who waits: it would hold one of the few places beside the terminal. */
    private suspend fun whileAsked(all: List<Asked>, script: String): ExecResult? = coroutineScope {
        val said = async { exec(script) }
        val left = launch { all.forEach { it.answer.join() }; said.cancel() }
        said.await().also { left.cancel() }
    }

    companion object {
        private const val MOMENT = 50L
        private const val BEAT = 3_000L

        suspend fun beat() = delay(BEAT - SystemClock.elapsedRealtime() % BEAT)

        /** An answer without its end is none. */
        internal fun split(output: String, nonce: String): List<ExecResult> {
            // The last line break is gone from every answer.
            val parts = "$output\n".split("\n\u0001$nonce:")
            return parts.drop(1).mapIndexed { i, end ->
                val before = if (i == 0) parts[0] else parts[i].substringAfter('\n', "")
                ExecResult(end.substringBefore('\n').toIntOrNull(), before.trimEnd('\n', '\r'))
            }
        }
    }
}
