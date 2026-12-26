package cz.netbite.sshpal

import android.app.Application
import cz.netbite.sshpal.term.Agents
import cz.netbite.sshpal.term.AskingPane
import cz.netbite.sshpal.term.Outcome
import cz.netbite.sshpal.term.Tmux
import cz.netbite.sshpal.term.TmuxPlace
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

/** Stand-ins for agents: they print the real shapes, take one key per question, and write down every key they got. */
class StandIns(private val lab: String) {
    val keys = File(lab, "home/keys")

    fun sh(script: String): String {
        val p = ProcessBuilder("sh", "-s").redirectErrorStream(true).apply {
            environment()["TMUX_TMPDIR"] = "$lab/tmux"
            environment()["HOME"] = "$lab/home"
            environment()["SHELL"] = "/bin/bash"
            environment()["LANG"] = "C.UTF-8"
            environment().remove("TMUX")
            directory(File("$lab/home"))
        }.start()
        p.outputStream.use { it.write(script.toByteArray()) }
        return p.inputStream.bufferedReader().readText().trimEnd('\n').also { p.waitFor(10, TimeUnit.SECONDS) }
    }

    fun tmux(vararg args: String) = sh("tmux -u " + args.joinToString(" ") { cz.netbite.sshpal.term.shellQuote(it) })

    fun clean() {
        File("$lab/home").mkdirs()
        keys.delete()
        File(lab, "home").listFiles { f -> f.name.startsWith("ask") }?.forEach { it.delete() }
    }

    /** The command of a program called [name] that asks [screens] one after another; [ignores] keys, or only [marks]. */
    fun agent(vararg screens: String, name: String = "claude", id: String = "a", then: String = "", ignores: Boolean = false, marks: String? = null): String {
        screens.forEachIndexed { i, s -> File(lab, "home/ask-$id-$i").writeText(s) }
        marks?.let { File(lab, "home/ask-$id-marked").writeText(it) }
        val script = File(lab, "home/ask-$id.sh")
        script.writeText(
            """
            stty -echo
            i=0
            while [ -f "$lab/home/ask-$id-${'$'}i" ]; do
              printf '\033[2J\033[H'; cat "$lab/home/ask-$id-${'$'}i"
              IFS= read -rsn1 k; printf '%s %q\n' "$id${'$'}i" "${'$'}k" >> $keys
              ${if (ignores) "while :; do IFS= read -rsn1 k; done" else ""}
              ${if (marks != null) "printf '\\033[2J\\033[H'; cat $lab/home/ask-$id-marked; sleep 60" else ""}
              i=${'$'}((i+1))
            done
            printf '\033[2J\033[H'
            $then
            sleep 60
            """.trimIndent(),
        )
        return "exec bash -c 'exec -a $name bash ${script.path}'"
    }

    fun got() = if (keys.exists()) keys.readText().trim() else ""
}

/** Answers against a real tmux. The one thing that must never happen: a tap that answers another question than it was meant for. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AgentsTest {
    private val lab = System.getenv("SSHPAL_LAB").orEmpty()
    private val her by lazy { StandIns(lab) }

    /** Runs before the script that sends. */
    private var beforeSending: () -> Unit = {}
    /** Put before every script; for commands that are missing, or that something else overtakes. */
    private var shim = ""
    private var skew = 0L
    private var here: TmuxPlace? = null

    /** In a folder nobody else may write to; the app touches no other. */
    private val socket = java.nio.file.Files.createTempDirectory("sshpal-other").resolve("other").toString()

    // Robolectric's clock stands still.
    private fun now() = System.nanoTime() / 1_000_000
    private val agents = Agents({ place, script ->
        if ("send-keys" in script) beforeSending()
        her.sh(Tmux("test", place).script("$shim\n$script")).takeUnless { "this tmux is gone" in it }
    }, { here }, { now() + skew })

    @Before fun setUp() {
        assumeTrue(lab.isNotEmpty())
        her.clean()
        endAll()
    }

    @After fun tearDown() { if (lab.isNotEmpty()) endAll() }

    private fun endAll() { her.tmux("kill-server"); her.tmux("-S", socket, "kill-server") }

    private fun start(command: String, width: Int = 90) = her.tmux("new-session", "-d", "-s", "work", "-x", "$width", "-y", "34", command)

    private fun look(): List<AskingPane> = runBlocking { agents.look(); agents.asking.value }
    private fun <T : Any> until(what: String, seconds: Int = 10, read: () -> T?): T {
        val end = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < end) { read()?.let { return it }; Thread.sleep(50) }
        throw AssertionError("not in time: $what; asking=${agents.asking.value} keys=${her.got()}\n${her.tmux("capture-pane", "-p", "-t", "=work:")}")
    }
    private fun asked(text: String = "") = until("a question") { look().firstOrNull { it.asking.question != null && text in it.asking.question!!.toString() } }
    private fun tap(pane: AskingPane, number: Int): Outcome = runBlocking {
        val q = pane.asking.question!!
        agents.answer(q, q.choices.first { it.number == number })
        agents.answering.value!!.outcome
    }

    private val delete = Asks.CLAUDE.replace("""python3 -I -c "import json"""", "rm -rf /srv/data")

    @Test fun anAnswerArrivesOnceAndIsSeenToWork() {
        start(her.agent(Asks.CLAUDE, delete))
        val first = asked()
        assertEquals(Outcome.Answered, tap(first, 2))
        assertEquals("one key, and no Enter after it", "a0 2", her.got())
        assertEquals(1, agents.asking.value.size)
        assertTrue("the next one is shown", "rm -rf" in agents.asking.value.single().asking.question!!.asked.toString())
    }

    @Test fun aLateTapNeverAnswersTheNextQuestion() {
        start(her.agent(Asks.CLAUDE, delete, Asks.CLAUDE))
        val shown = asked()
        // Somebody at the computer answers; the phone still shows the first question.
        her.tmux("send-keys", "-t", "=work:", "3")
        until("the next one") { her.tmux("capture-pane", "-p", "-t", "=work:").takeIf { "rm -rf" in it } }
        assertEquals(Outcome.OtherQuestion, tap(shown, 1))
        Thread.sleep(300)
        assertEquals("only the computer's key", "a0 3", her.got())
    }

    @Test fun aQuestionThatComesWhileTheAnswerTravelsGetsNothing() {
        start(her.agent(Asks.CLAUDE, delete))
        val shown = asked()
        var times = 0
        beforeSending = {
            if (times++ == 0) {
                her.tmux("send-keys", "-t", "=work:", "3")
                until("the next one") { her.tmux("capture-pane", "-p", "-t", "=work:").takeIf { "rm -rf" in it } }
            }
            Unit
        }
        assertEquals(Outcome.OtherQuestion, tap(shown, 1))
        Thread.sleep(300)
        assertEquals("only the computer's key", "a0 3", her.got())
        assertEquals("not tried again on the next one", 1, times)
    }

    /** The computer's key arrives after the server compared the screen and before it types. */
    @Test fun aQuestionThatComesBetweenTheComparisonAndTheKeyGetsNothing() {
        start(her.agent(Asks.CLAUDE, delete))
        val shown = asked()
        shim = """
            tmux() {
              case "$*" in *send-keys*) if [ ! -e $lab/home/ask-once ]; then
                : > $lab/home/ask-once; command tmux send-keys -t =work: 3
                until command tmux capture-pane -p -t =work: | grep -q 'rm -rf'; do sleep 0.02; done
              fi;; esac
              command tmux "$@"
            }
        """.trimIndent()
        assertEquals(Outcome.OtherQuestion, tap(shown, 1))
        Thread.sleep(300)
        assertTrue("it did overtake", File(lab, "home/ask-once").exists())
        assertEquals("only the computer's key", "a0 3", her.got())
    }

    /** Both have a window @0 with a pane %0, and both ask the very same. */
    @Test fun theAnswerGoesToTheTmuxOfItsQuestion() {
        start(her.agent(Asks.CLAUDE, id = "a"))
        her.tmux("-S", socket, "new-session", "-d", "-s", "work", "-x", "90", "-y", "34", her.agent(Asks.CLAUDE, delete, id = "b"))
        val uid = her.sh("id -u").toInt()
        val other = TmuxPlace(socket, uid, null)
        val usual = asked()
        here = other
        val there = until("the other one") { look().firstOrNull { it.asking.question?.place == other } }
        assertEquals("the same ids", usual.pane to usual.window, there.pane to there.window)
        assertEquals("the same words", usual.asking.question!!.asked, there.asking.question!!.asked)
        assertEquals(Outcome.Answered, tap(usual, 2))
        assertEquals("a0 2", her.got())
        assertEquals(Outcome.Answered, tap(there, 3))
        assertEquals("a0 2\nb0 3", her.got())
        // One that is gone gets nothing, and neither does the one that is left.
        val next = until("the next one") { look().firstOrNull { "rm -rf" in it.toString() } }
        here = null
        her.tmux("-S", socket, "kill-server")
        File(socket).delete()
        her.tmux("new-window", "-t", "=work:", her.agent(delete, id = "c"))
        assertEquals(Outcome.NoConnection, tap(next, 1))
        Thread.sleep(300)
        assertEquals("a0 2\nb0 3", her.got())
    }

    @Test fun aChangedScreenIsSeenWithoutTheUsualTools() {
        for (missing in listOf("cksum() { return 127; }", "cksum() { return 127; }; md5sum() { return 127; }")) {
            shim = missing
            start(her.agent(Asks.CLAUDE, delete))
            val first = asked()
            assertEquals("read again and still there", listOf(first), look())
            her.tmux("send-keys", "-t", "=work:", "1")
            asked("rm -rf")
            endAll(); her.clean()
        }
    }

    @Test fun aLongWrappedCommandIsAnsweredToo() {
        val long = Asks.CLAUDE.replace("import json", (1..60).joinToString(" ") { "řádek_$it,#{x}" })
        start(her.agent(long), width = 50)
        assertEquals(Outcome.Answered, tap(asked(), 1))
        assertEquals("a0 1", her.got())
    }

    @Test fun aClockOverTheQuestionDoesNotStopTheAnswer() {
        fun at(s: Int) = "✻ Pondering… (${s}s · ↑ 1.2k tokens)\n" + Asks.CLAUDE
        start(her.agent(at(3), Asks.CLAUDE.replace("python3", "php")))
        val shown = asked()
        beforeSending = {
            beforeSending = {}
            her.sh("printf '\\033[HX\\r✻ Pondering… (4s' > $(tmux display-message -p -t '=work:' '#{pane_tty}')")
            until("ticked") { her.tmux("capture-pane", "-p", "-t", "=work:").takeIf { "(4s" in it } }
            Unit
        }
        assertEquals(Outcome.Answered, tap(shown, 1))
        assertEquals("a0 1", her.got())
    }

    @Test fun saysWhenNothingHappenedAndWhenOnlyTheMarkMoved() {
        start(her.agent(Asks.CLAUDE, ignores = true))
        assertEquals(Outcome.Unchanged, tap(asked(), 1))
        assertEquals("a0 1", her.got())
        her.tmux("kill-server"); her.clean()
        start(her.agent(Asks.CLAUDE, marks = Asks.CLAUDE.replace("❯ 1", "  1").replace("  3. No", "❯ 3. No")))
        assertEquals(Outcome.OnlyMarked, tap(asked(), 3))
    }

    @Test fun anOldTapIsNotSent() {
        start(her.agent(Asks.CLAUDE))
        val shown = asked()
        beforeSending = { Thread.sleep(11_000) }
        assertEquals("the server looks at its own clock", Outcome.TooLate, tap(shown, 1))
        val slow = Agents({ _, script -> her.sh(Tmux("test").script(script)).also { skew += 20_000 } }, clock = { skew })
        runBlocking { slow.answer(shown.asking.question!!, shown.asking.question!!.choices[0]) }
        assertEquals(Outcome.TooLate, slow.answering.value!!.outcome)
        assertEquals("", her.got())
    }

    @Test fun aFileThatShowsAQuestionIsNone() {
        File(lab, "home/ask-file").writeText(Asks.CLAUDE)
        start("cat $lab/home/ask-file; exec sleep 60")
        her.tmux("new-window", "-t", "=work:", "less $lab/home/ask-file")
        her.tmux("new-window", "-t", "=work:", "vim $lab/home/ask-file 2>/dev/null || less $lab/home/ask-file")
        // Shown by the agent itself: its own input line stands under it.
        her.tmux("new-window", "-t", "=work:", her.agent(Asks.CLAUDE + "\n\n────────────\n❯ \n────────────\n  ? for shortcuts", id = "v"))
        Thread.sleep(1500)
        assertTrue(her.tmux("capture-pane", "-p", "-t", "=work:1").contains("Do you want to proceed?"))
        assertEquals(emptyList<AskingPane>(), look())
        her.tmux("new-window", "-t", "=work:", her.agent(Asks.CLAUDE, id = "real"))
        asked()
    }

    @Test fun answersThePaneThatAsksAndNotTheActiveOne() {
        start(her.agent(Asks.CLAUDE))
        val shown = asked()
        assertTrue(shown.active)
        her.tmux("split-window", "-t", "=work:", her.agent(Asks.CODEX, name = "codex", id = "b"))
        val both = until("two") { look().takeIf { it.size == 2 } }
        assertEquals("only one of them takes the keys", listOf(shown.pane), both.filter { !it.active }.map { it.pane })
        val first = both.first { !it.active }
        assertEquals(Outcome.Answered, tap(first, 3))
        assertEquals("a0 3", her.got())
    }

    @Test fun neverIntoSeveralPanesOrAScrolledOne() {
        start(her.agent(Asks.CLAUDE))
        her.tmux("split-window", "-t", "=work:", her.agent(Asks.CODEX, name = "codex", id = "b"))
        val both = until("two") { look().takeIf { all -> all.size == 2 && all.all { it.asking.question != null } } }
        her.tmux("set-option", "-w", "-t", "=work:", "synchronize-panes", "on")
        assertEquals(Outcome.Synchronized, tap(both[0], 1))
        assertTrue("still waits, but offers nothing", look().let { all -> all.size == 2 && all.all { it.asking.question == null } })
        her.tmux("set-option", "-w", "-t", "=work:", "synchronize-panes", "off")
        her.tmux("copy-mode", "-t", both[0].pane)
        assertEquals(Outcome.Scrolled, tap(both[0], 1))
        assertEquals("", her.got())
    }

    @Test fun aNarrowPaneAndUglyChoicesAreAnsweredToo() {
        val ugly = Asks.CLAUDE.lines().dropWhile { "Bash command" !in it }.joinToString("\n")
            .replace("3. No", "3. No '\"\$(touch $lab/home/ask-ran)`id`\\\u202E | x").replace(Regex("[─╌]{30,}"), "╌".repeat(28))
        start(her.agent(ugly), width = 30)
        val shown = asked()
        val text = shown.asking.question!!.choices[2].let { it.text + it.more }
        assertTrue(text, '\u202E' !in text && "touch" in text)
        assertEquals(Outcome.Answered, tap(shown, 3))
        assertEquals("a0 3", her.got())
        assertTrue(!File(lab, "home/ask-ran").exists())
    }

    @Test fun asksForAScreenOnlyWhenItChanged() {
        start(her.agent(Asks.CLAUDE))
        val shown = asked()
        val pane = shown.pane
        val sum = her.sh(Tmux("t").script(Agents.lookScript(emptyMap()))).lines().first { it.startsWith("pane ") }.substringAfterLast(' ')
        val again = her.sh(Tmux("t").script(Agents.lookScript(mapOf(pane to sum))))
        assertEquals("one line and the end", 2, again.lines().size)
        assertEquals(listOf(shown), look())
        her.tmux("send-keys", "-t", "=work:", "1")
        until("gone") { look().takeIf { it.isEmpty() }?.let { true } }
        assertNull(agents.answering.value)
    }
}
