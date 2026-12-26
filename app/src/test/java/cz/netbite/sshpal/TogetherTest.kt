package cz.netbite.sshpal

import cz.netbite.sshpal.ssh.ExecResult
import cz.netbite.sshpal.term.Together
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Red when answers get mixed up, or when one question's trouble becomes another's. The shell is a real one. */
class TogetherTest {
    private val sent = mutableListOf<String>()
    private val together = Together(CoroutineScope(Dispatchers.Default)) { script ->
        sent += script
        val p = ProcessBuilder("sh", "-c", "{\n$script\n} </dev/null 2>&1").start()
        val out = p.inputStream.bufferedReader().readText()
        ExecResult(p.waitFor(), out.trimEnd('\n', '\r'))
    }

    private fun ask(vararg scripts: Pair<String, Boolean>) = runBlocking { withTimeout(10_000) { scripts.map { (s, long) -> async { together.ask(s, long) } }.map { it.await() } } }

    @Test fun eachGetsItsOwn() {
        val said = ask("echo one; exit 3" to false, "printf 'a\\nb'" to true, "x=5; echo two" to false, "echo \"[\$x]\"" to false, ":" to false)
        assertEquals(listOf(3 to "one", 0 to "a\nb", 0 to "two", 0 to "[]", 0 to ""), said.map { it!!.exit to it.output })
        assertEquals(1, sent.size)
    }

    @Test fun oneAloneGoesAsItIs() {
        assertEquals(listOf(ExecResult(4, "hi")), ask("echo hi; exit 4" to false))
        assertEquals(listOf("echo hi; exit 4"), sent)
    }

    @Test fun whoStoppedWaitingIsNotAsked() = runBlocking {
        val gone = async { together.ask("echo gone") }
        delay(5)
        val other = async { together.ask("echo other") }
        gone.cancelAndJoin()
        assertEquals("other", withTimeout(5_000) { other.await() }!!.output)
        assertEquals(listOf("echo other"), sent)
        assertEquals("and the next ones are answered", "more", withTimeout(5_000) { together.ask("echo more") }!!.output)
    }

    @Test fun anAnswerCutShortIsNone() {
        val all = Together.split("one\n\n\u0001ab:0\ntwo\n\n\u0001ab:1\nthr", "ab")
        assertEquals(listOf(ExecResult(0, "one"), ExecResult(1, "two")), all)
        assertEquals("what a screen shows is not the number", listOf(ExecResult(0, "x\n\u0001cd:0")), Together.split("x\n\u0001cd:0\n\n\u0001ab:0", "ab"))
    }

    /** Else it holds one of the few places beside the terminal until its time is up, and a tap waits for it. */
    @Test fun aQuestionNobodyWaitsForIsGivenUp() = runBlocking {
        val state = java.util.concurrent.ConcurrentLinkedQueue<String>()
        val slow = Together(CoroutineScope(Dispatchers.Default)) { state += "asked"; try { delay(8_000); null } finally { state += "given up" } }
        val both = List(2) { async { slow.ask("echo") } }
        while (state.isEmpty()) delay(10)
        both[0].cancelAndJoin()
        delay(200)
        assertEquals("one still waits", listOf("asked"), state.toList())
        both[1].cancelAndJoin()
        delay(200)
        assertEquals(listOf("asked", "given up"), state.toList())
    }

    @Test fun aLostLineAnswersNobody() = runBlocking {
        val lost = Together(CoroutineScope(Dispatchers.Default)) { null }
        val both = List(2) { async { lost.ask("echo") } }
        withTimeout(5_000) { both.forEach { assertNull(it.await()) } }
    }
}
