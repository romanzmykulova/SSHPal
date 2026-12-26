package cz.netbite.sshpal

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import cz.netbite.sshpal.data.WorkspaceEntity
import cz.netbite.sshpal.term.ConnState
import cz.netbite.sshpal.term.ServerConnection
import cz.netbite.sshpal.ui.AppRoot
import cz.netbite.sshpal.ui.Navigator
import cz.netbite.sshpal.ui.Route
import cz.netbite.sshpal.ui.festive.Season
import cz.netbite.sshpal.ui.theme.SshPalTheme
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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

/** Links in the terminal, from a program in a real tmux to the browser's door. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w384dp-h832dp-night-xhdpi")
class LinkShotTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val lab = System.getenv("SSHPAL_LAB").orEmpty()
    private val out = System.getenv("SSHPAL_SHOTS").orEmpty()
    private val port = System.getenv("SSHPAL_LAB_PORT")?.toIntOrNull() ?: 2299
    private val app get() = ApplicationProvider.getApplicationContext<TestApp>()
    private var season = Season.None
    private lateinit var c: ServerConnection

    @Before fun setUp() {
        assumeTrue(lab.isNotEmpty() && out.isNotEmpty())
        lab("stop")
        lab("start")
    }

    private fun lab(action: String) = ProcessBuilder("bash", "../tools/lab-sshd.sh", action, lab, "$port").inheritIO().start().waitFor()

    private fun tmux(vararg args: String) = ProcessBuilder("tmux", "-u", *args).apply {
        environment() += mapOf("TMUX_TMPDIR" to "$lab/tmux", "HOME" to "$lab/home", "SHELL" to "/bin/bash", "LANG" to "C.UTF-8")
        environment().remove("TMUX")
        directory(File("$lab/home"))
    }.start().waitFor()

    private fun settle(ms: Long = 700) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.mainClock.advanceTimeBy(50)
            Thread.sleep(20)
        }
    }

    private fun until(what: String, seconds: Int = 20, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < end) {
            settle(60)
            if (condition()) return
        }
        throw AssertionError("not in time: $what")
    }

    private fun draw(content: @Composable () -> Unit) {
        rule.activity.runOnUiThread { rule.activity.setContent { SshPalTheme(season) { content() } } }
        settle()
    }

    private fun shot(name: String) = captureScreenRoboImage("$out/look-$name.png")


    private fun mark(url: String, text: String) = "\\033]8;;$url\\007\\033[34m$text\\033[0m\\033]8;;\\007"

    /** What an agent writes: marks, plain addresses, long ones that wrap. */
    private fun open() {
        File("$lab/home/links.sh").writeText(
            """
            write() { clear
            printf 'Read the ${mark("https://docs.example.com/guide/links?x=1", "Documentation")} first.\n'
            printf 'Pull request: ${mark(PULL, PULL)}\n'
            printf 'See (https://plain.example.com/a_(b)), or\n'
            printf 'https://long.example.com/a/very/long/way/to/the/page/that/wraps/over/lines.html\n'
            printf 'Running at http://localhost:5173/\n'
            printf '${mark("https://changes.example.com/1", "Changelog")}\n${mark("https://notes.example.com/2", "Notes")}\n'
            printf 'Mail ${mark("mailto:eva@example.com", "Eva")}\nJust words here.\n'
            }
            # Like every program that draws: again when the size changes.
            trap write WINCH; write; [ -n "${'$'}1" ] && exit
            while :; do sleep 0.2; done
            """.trimIndent(),
        )
        val id = runBlocking {
            app.repository.save(WorkspaceEntity(name = "Studio box", host = "127.0.0.1", port = port, username = System.getProperty("user.name")!!, defaultCwd = "")).also {
                app.repository.keys.savePrivateKey(it, File(lab, "client").readText(), null)
            }
        }
        tmux("new-session", "-d", "-s", "work", "-x", "150", "-y", "45", "bash $lab/home/links.sh")
        app.settings.update { it.copy(fontSize = 12f, batteryAsked = true) }
        app.settings.typingTipSeen = true
        app.settings.paneTipSeen = true
        draw { AppRoot(app, Navigator().apply { show(Route.Terminal(id)) }) }
        c = app.connections.get(id)
        until("trust") { c.state.value is ConnState.AskTrust }
        c.answerTrust(true)
        until("connected") { c.state.value == ConnState.Connected && "Just words" in c.emulator.text() }
        settle()
    }

    /** The middle of [word] on the screen, in pixels. */
    private fun at(word: String): Offset {
        val lines = c.emulator.text().lines()
        val row = lines.indexOfFirst { word in it }
        assertTrue("$word is on the screen:\n${lines.joinToString("\n")}", row >= 0)
        val size = rule.onNodeWithTag("terminal").fetchSemanticsNode().size
        val cell = cz.netbite.sshpal.ui.cellSize(androidx.core.content.res.ResourcesCompat.getFont(app, R.font.jetbrains_mono_nl)!!, 12f * app.resources.displayMetrics.scaledDensity)
        assertTrue(size.width > 0)
        return Offset((lines[row].indexOf(word) + word.length / 2f) * cell.width, (row + 0.5f) * cell.height)
    }

    private fun tap(word: String) {
        val p = at(word)
        rule.onNodeWithTag("terminal").performTouchInput { down(p); up() }
        settle(500)
    }

    /** What the terminal knows of links, for a message that helps. */
    private fun known(): String {
        val m = Class.forName("cz.netbite.sshpal.ui.ScreenText").getDeclaredMethod("links", org.connectbot.terminal.TerminalEmulator::class.java, Boolean::class.javaPrimitiveType).apply { isAccessible = true }
        return (m.invoke(null, c.emulator, false) as List<*>).joinToString("\n")
    }

    private fun opened(): String? = shadowOf(rule.activity).nextStartedActivity?.dataString
    private fun there(tag: String) = runCatching { rule.onNodeWithTag(tag).assertExists() }.isSuccess

    @Test fun aTapOpensWhatAnAgentWrote() {
        open()
        shot("links")
        tap("shop/pull")
        assertEquals("the address stands there: at once, although it wraps\n${known()}", PULL, opened())
        tap("plain.example")
        assertEquals("https://plain.example.com/a_(b)", opened())
        tap("https://long")
        assertEquals(LONG, opened())
        assertTrue("its second row too", LONG.substringAfter("https://long").length > 40)
        tap("lines.html")
        assertEquals(LONG, opened())
        tap("Documentation")
        assertEquals("words that are not the address ask first", null, opened())
        rule.onNodeWithTag("link-host").assertExists()
        shot("link-sheet")
        rule.onNodeWithTag("link-open").performClick(); settle()
        assertEquals("https://docs.example.com/guide/links?x=1", opened())
        assertFalse(there("link-sheet"))
    }

    /** tmux opens such a mark while the cursor is still in the row above, and the library alone loses it. */
    @Test fun aMarkThatBeginsItsLineIsKept() {
        open()
        for ((word, host) in listOf("Changelog" to "changes.example.com", "Notes" to "notes.example.com")) {
            tap(word)
            assertTrue("$word leads somewhere:\n${known()}", there("link-host"))
            rule.onNodeWithText(host).assertExists()
            rule.onNodeWithTag("link-copy").performClick(); settle()
        }
    }

    @Test fun theServersOwnAddressIsExplained() {
        open()
        tap("localhost")
        shot("link-server")
        assertTrue(there("link-sheet") && !there("link-open"))
        rule.onNodeWithTag("link-copy").performClick(); settle()
        assertEquals("http://localhost:5173/", app.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString())
        tap("Eva")
        assertTrue(there("link-sheet") && !there("link-open"))
        assertEquals(null, opened())
    }

    @Test fun beside_aLinkEverythingStaysAsItWas() {
        open()
        tap("words here")
        assertEquals(null, opened())
        assertFalse(there("link-sheet"))
        // A finger that starts on a link and moves scrolls, as everywhere else.
        val p = at("Documentation")
        rule.onNodeWithTag("terminal").performTouchInput { down(p); for (i in 1..10) moveBy(Offset(0f, 30f)); up() }
        settle()
        assertEquals(null, opened())
        assertFalse(there("link-sheet"))
    }

    @Test fun holdingALinkOffersItAndTheText() {
        open()
        val p = at("plain.example")
        rule.onNodeWithTag("terminal").performTouchInput { longClick(p, 900) }
        settle()
        shot("link-held")
        assertEquals(null, opened())
        rule.onNodeWithTag("copy-selection").assertExists()
        rule.onNodeWithTag("bar-share").assertExists()
        rule.onNodeWithTag("bar-open").performClick(); settle()
        assertEquals("https://plain.example.com/a_(b)", opened())
    }

    @Test fun inASplitPaneAndScrolledBack() {
        open()
        c.split(c.windows.value.first { it.active }, beside = true)
        until("two panes") { c.panes.value.size == 2 && "│" in c.emulator.text() }
        settle(1200)
        shot("links-split")
        tap("shop/pull")
        assertEquals("a mark in a narrow pane", PULL, opened())
        tap("lines.html")
        assertEquals("a plain address in a narrow pane", LONG, opened())
        c.closeLastSplit(c.windows.value.first { it.active })
        until("one pane") { c.panes.value.size < 2 }
        tmux("new-window", "-t", "=work:", "bash $lab/home/links.sh once; seq 1 200; sleep 600")
        until("the new window") { runBlocking { c.refreshWindows() }; c.windows.value.size == 2 }
        c.selectWindow(c.windows.value.last())
        until("far down") { "200" in c.emulator.text() }
        c.wheel(up = true, column = 3, row = 3, times = 60)
        until("scrolled to the top") { "Documentation" in c.emulator.text() }
        settle()
        tap("shop/pull")
        assertEquals("in the past too", PULL, opened())
    }

    private companion object {
        const val PULL = "https://git.example.com/shop/pull/12/files?w=1&expand=everything"
        const val LONG = "https://long.example.com/a/very/long/way/to/the/page/that/wraps/over/lines.html"
    }
}
