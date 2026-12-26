package cz.netbite.sshpal

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import cz.netbite.sshpal.data.WorkspaceEntity
import cz.netbite.sshpal.term.ConnState
import cz.netbite.sshpal.term.ServerConnection
import cz.netbite.sshpal.term.TmuxPlace
import cz.netbite.sshpal.ui.AppRoot
import cz.netbite.sshpal.ui.Navigator
import cz.netbite.sshpal.ui.Route
import cz.netbite.sshpal.ui.festive.Season
import cz.netbite.sshpal.ui.theme.SshPalTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The buttons over the message field, the marks and the easy text, drawn with stand-ins on the lab server. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w384dp-h832dp-night-xhdpi")
class AgentShotTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val lab = System.getenv("SSHPAL_LAB").orEmpty()
    private val out = System.getenv("SSHPAL_SHOTS").orEmpty()
    private val port = System.getenv("SSHPAL_LAB_PORT")?.toIntOrNull() ?: 2299
    private val app get() = ApplicationProvider.getApplicationContext<TestApp>()
    private val her by lazy { StandIns(lab) }

    @Before fun setUp() {
        assumeTrue(lab.isNotEmpty())
        for (action in listOf("stop", "start")) ProcessBuilder("bash", "../tools/lab-sshd.sh", action, lab, "$port").inheritIO().start().waitFor()
        her.clean()
    }

    @After fun tearDown() { if (lab.isNotEmpty()) { app.connections.disconnectAll(); her.tmux("kill-server") } }

    private fun shot(name: String) { if (out.isNotEmpty()) captureScreenRoboImage("$out/$name.png") }

    private fun until(what: String, seconds: Int = 20, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.mainClock.advanceTimeBy(50)
            if (condition()) return
            Thread.sleep(30)
        }
        shot("agents-failed-${what.replace(' ', '-')}")
        throw AssertionError("not in time: $what; keys=${her.got()}\n${her.tmux("capture-pane", "-p", "-t", "=work:")}")
    }

    private fun settle(ms: Long = 1500) { val end = System.currentTimeMillis() + ms; until("settled") { System.currentTimeMillis() > end } }
    private fun there(tag: String) = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    private fun enabled(tag: String) = runCatching { rule.onNodeWithTag(tag).assertIsEnabled() }.isSuccess

    private fun long(ask: String) = "\u001b]2;✳ Fix the import\u0007" + (1..30).joinToString("\n") { "  earlier line $it" } + "\n" + ask
    private val claude = long(narrow("python3 -m pytest tests"))
    private val delete = long(narrow("rm -r build/cache"))

    /** As Claude Code draws it for a window as narrow as the phone's. */
    private fun narrow(command: String) = """
        |● Bash($command)
        |  ⎿  Waiting…
        |
        |${"─".repeat(44)}
        | Bash command
        |${"╌".repeat(44)}
        | │ $command
        |${"╌".repeat(44)}
        | This command requires approval
        |
        | Do you want to proceed?
        | ❯ 1. Yes
        |   2. Yes, and don’t ask again for:
        |      ${command.substringBefore(' ')} *
        |   3. No
        |
        | Esc to cancel · Tab to amend
    """.trimMargin()

    private fun open(command: String, dark: Boolean = true, season: Season = Season.None): Pair<ServerConnection, Navigator> {
        her.tmux("new-session", "-d", "-s", "work", "-x", "48", "-y", "40", command)
        val id = runBlocking {
            app.repository.save(WorkspaceEntity(name = "Studio box", host = "127.0.0.1", port = port, username = System.getProperty("user.name")!!, defaultCwd = ""))
                .also { app.repository.keys.savePrivateKey(it, File(lab, "client").readText(), null) }
        }
        app.settings.update { it.copy(fontSize = 12f) }
        val nav = Navigator().apply { show(Route.Terminal(id)) }
        rule.activity.runOnUiThread { rule.activity.setContent { SshPalTheme(season, dark) { AppRoot(app, nav) } } }
        val c = app.connections.get(id)
        until("trust") { c.state.value is ConnState.AskTrust }
        c.answerTrust(true)
        until("connected") { c.state.value == ConnState.Connected && c.windows.value.isNotEmpty() }
        return c to nav
    }

    @Test fun aTapAnswersAndSaysSo() {
        val (c) = open(her.agent(claude, delete))
        until("buttons") { there("answer:3") }
        rule.onNodeWithTag("answer:1").assertIsNotEnabled()
        until("settled") { enabled("answer:1") }
        val size = c.emulator.dimensions
        settle()
        assertEquals("the buttons do not resize the window", size, c.emulator.dimensions)
        shot("60-agent-asks")
        rule.onNodeWithTag("answer:3").performClick()
        until("registers at once") { rule.onAllNodesWithTag("answer-state").fetchSemanticsNodes().any { "Sending" in it.config.toString() || "Sent" in it.config.toString() } }
        shot("61-agent-sending")
        until("arrived") { her.got() == "a0 3" }
        until("said") { rule.onAllNodesWithTag("answer-state").fetchSemanticsNodes().any { "has changed" in it.config.toString() } }
        until("the next question") { c.agents.asking.value.any { "rm -r build" in it.asking.question.toString() } && there("answer:1") }
        rule.onNodeWithTag("answer:1").assertIsNotEnabled()
        rule.onNodeWithTag("answer:1").performClick()
        settle(500)
        assertEquals("a second tap in a hurry hits nothing", "a0 3", her.got())
        until("settled again") { enabled("answer:1") }
        rule.onNodeWithTag("answers-away").performClick()
        until("put away") { !there("answers") }
        settle(4000)
        assertTrue("and stays away", !there("answers"))
    }

    @Test fun aLateTapOnTheScreenAnswersNothing() {
        open(her.agent(claude, delete))
        until("buttons") { enabled("answer:1") }
        // The screen of the phone is still the old one: no frame between the change and the tap.
        her.tmux("send-keys", "-t", "=work:", "3")
        val end = System.currentTimeMillis() + 5000
        while ("rm -r build" !in her.tmux("capture-pane", "-p", "-t", "=work:") && System.currentTimeMillis() < end) Thread.sleep(30)
        rule.onNodeWithTag("answer:1").performClick()
        until("said") { rule.onAllNodesWithTag("answer-state").fetchSemanticsNodes().any { "Nothing was sent" in it.config.toString() } }
        settle(500)
        shot("62-agent-late")
        assertEquals("a0 3", her.got())
    }

    /** Through the app's own connection: the person changes to another tmux with the same ids and the same question. */
    @Test fun aTapFromBeforeTheChangeOfTmuxStaysThere() {
        val socket = java.nio.file.Files.createTempDirectory("sshpal-other").resolve("other").toString()
        val uid = her.sh("id -u").toInt()
        try {
            val (c) = open(her.agent(claude, delete, id = "a"))
            her.tmux("-S", socket, "new-session", "-d", "-s", "work", "-x", "48", "-y", "40", her.agent(claude, delete, id = "b"))
            until("the first") { c.agents.asking.value.any { it.asking.question != null } }
            val shown = c.agents.asking.value.single()
            val other = TmuxPlace(socket, uid, null)
            c.switchSession("work", place = other)
            until("the other") { c.agents.asking.value.singleOrNull()?.takeIf { it.asking.question != null }?.place == other && there("answer:1") }
            assertEquals("the same ids", shown.pane to shown.window, c.agents.asking.value.single().let { it.pane to it.window })
            runBlocking { c.agents.answer(shown.asking.question!!, shown.asking.question!!.choices[2]) }
            assertEquals("a0 3", her.got())
            until("settled") { enabled("answer:1") }
            rule.onNodeWithTag("answer:1").performClick()
            until("the button answers what is on the screen") { her.got() == "a0 3\nb0 1" }
        } finally {
            her.tmux("-S", socket, "kill-server")
        }
    }

    @Test @Config(qualifiers = "w384dp-h832dp-notnight-xhdpi") fun lightWithSeveralSessions() {
        val (c, nav) = open(her.agent(claude), dark = false)
        her.tmux("new-window", "-d", "-t", "=work:", "bash")
        her.tmux("new-session", "-d", "-s", "site", "-x", "48", "-y", "40", her.agent(Asks.CODEX, name = "codex", id = "b"))
        her.tmux("new-window", "-d", "-t", "=site:", "printf '\\033]2;⠂ Write the release notes\\007'; exec -a claude sleep 60")
        until("all seen") { c.agents.asking.value.size == 2 && c.sessionsSeen.value?.sessions?.size == 2 && there("answer:1") }
        settle()
        shot("63-agent-light")
        rule.onNodeWithTag("title").performClick()
        settle(2500)
        shot("64-agent-sessions")
        rule.activity.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        settle()
        rule.activity.runOnUiThread { nav.back() }
        until("the list tells it") { rule.onAllNodesWithText("2 wait for you", substring = true).fetchSemanticsNodes().isNotEmpty() }
        settle(500)
        shot("65-agent-servers")
    }

    @Test @Config(qualifiers = "w384dp-h832dp-night-xhdpi", fontScale = 1.6f) fun largeText() {
        open(her.agent(claude))
        until("the command lies above the edge") { there("answer-read") }
        settle()
        assertFalse(enabled("answer:1"))
        shot("66-agent-large")
    }

    @Test @Config(qualifiers = "w832dp-h384dp-land-night-xhdpi") fun lyingPhone() {
        open(her.agent(claude.replace("python3 -m pytest tests\n", (1..6).joinToString("") { "python3 -m pytest tests/part$it &&\n │ " } + "echo done\n")))
        // On its side the phone has no room for both: what is above the edge has to be read before anybody can agree.
        until("asked to read") { there("answer-read") }
        settle(1500)
        assertFalse(enabled("answer:1"))
        shot("67-agent-lying")
        rule.onNodeWithTag("answer-read").performClick()
        until("all of it") { there("whole-question") }
        until("its first line, which the terminal has no room for") { runCatching { rule.onNodeWithText("tests/part1", substring = true).assertExists() }.isSuccess }
        shot("67-agent-whole")
        rule.onAllNodesWithContentDescription("Back").onLast().performClick()
        settle(1500)
        assertFalse("a look alone opens nothing", enabled("answer:1"))
        rule.onNodeWithTag("answer-read").performClick()
        for (i in 1..20) { if (there("answer-seen")) break; runCatching { rule.onNodeWithText("Read on").performClick() }; settle(500) }
        rule.onNodeWithTag("answer-seen").performClick()
        until("buttons") { enabled("answer:1") && !there("answer-read") }
    }

    /** Four windows and another session: each state once, first in the order of tmux and then as the person needs them. */
    private fun tabs(name: String, dark: Boolean) {
        val still = "exec bash -c 'printf \"\\033]2;%s\\007\"; exec -a claude sleep 90'"
        val (c) = open(still.format("✳ Read the plan"), dark)
        her.tmux("new-window", "-d", "-t", "=work:", still.format("⠂ Release notes"))
        her.tmux("new-window", "-d", "-t", "=work:", "exec bash -c 'printf \"\\033]2;⠂ Fix login\\007\"; sleep 6; printf \"\\033]2;✳ Fix login\\007\"; exec -a claude sleep 90'")
        her.tmux("new-window", "-d", "-t", "=work:", her.agent(claude.replace("✳ Fix the import", "✳ Import")))
        until("four windows") { c.windows.value.size == 4 && c.agents.asking.value.size == 1 }
        until("one finished") { c.finished.value.size == 1 }
        until("in order") { runCatching { rule.onNodeWithTag("window:3").getUnclippedBoundsInRoot().left < rule.onNodeWithTag("window:2").getUnclippedBoundsInRoot().left }.getOrDefault(false) }
        assertEquals("tmux keeps its order", listOf(0, 1, 2, 3), c.windows.value.map { it.index })
        assertEquals("and its open window", 0, c.windows.value.first { it.active }.index)
        settle()
        shot(name)
    }

    @Test fun tabsDark() = tabs("71-tabs-dark", true)
    @Test @Config(qualifiers = "w384dp-h832dp-notnight-xhdpi") fun tabsLight() = tabs("72-tabs-light", false)
    @Test @Config(qualifiers = "w384dp-h832dp-night-xhdpi", fontScale = 1.6f) fun tabsLarge() = tabs("73-tabs-large", true)
    @Test @Config(qualifiers = "w832dp-h384dp-land-night-xhdpi") fun tabsLying() = tabs("74-tabs-lying", true)

    @Test fun easyText() {
        open(her.agent("\u001b]2;✳ Fix the import\u0007" + TALK))
        settle(3000)
        shot("68-text-terminal")
        rule.onNodeWithContentDescription("More").performClick()
        settle(500)
        rule.onNodeWithTag("read-text").performClick()
        until("text") { there("clean-text") }
        settle()
        shot("69-text-easy")
        rule.onNodeWithTag("text-raw").performClick()
        settle(2000)
        shot("70-text-raw")
    }

    private companion object {
        val TALK = """
            ❯ The CSV import breaks on ž and ř. Find out why.

            ● I will read the importer first, because the
              error comes from the place where the lines are
              converted.

            ● Read(src/Import/CsvReader.php)
              ⎿  Read 142 lines

            ● The file was read as Latin-1. Two things follow
              from that:

              1. Lines are converted twice, which breaks every
                 letter outside of ASCII.
              2. The test does not notice, because its sample
                 has only plain letters.

              The change is small:

              ${'$'}row = mb_convert_encoding(${'$'}line, "UTF-8", ${'$'}from);
              return ${'$'}row;

              Shall I write it?

            ────────────────────────────────────────────────
            ❯
            ────────────────────────────────────────────────
              ? for shortcuts
        """.trimIndent()
    }
}
