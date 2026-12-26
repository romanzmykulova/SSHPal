package cz.netbite.sshpal

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Looper
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.size
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import kotlinx.coroutines.runBlocking
import org.junit.After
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

/** What this lane shows: the question before several lines are pasted. */
@OptIn(ExperimentalRoborazziApi::class, ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w384dp-h832dp-night-xhdpi")
class SteadyShotTest {

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val lab = System.getenv("SSHPAL_LAB").orEmpty()
    private val out = System.getenv("SSHPAL_SHOTS").orEmpty()
    private val port = System.getenv("SSHPAL_LAB_PORT")?.toIntOrNull() ?: 2299
    private lateinit var here: ServerConnection
    private val app get() = ApplicationProvider.getApplicationContext<TestApp>()

    @Before fun setUp() {
        assumeTrue(lab.isNotEmpty())
        lab("stop")
        lab("start")
    }

    /** Its phone would go on attaching to the next test's tmux. */
    @After fun leave() {
        app.connections.disconnectAll()
        settle(300)
    }

    private fun lab(action: String) = ProcessBuilder("bash", "../tools/lab-sshd.sh", action, lab, "$port").inheritIO().start().waitFor()

    private fun tmux(vararg args: String): String = ProcessBuilder("tmux", "-u", *args).apply {
        environment()["TMUX_TMPDIR"] = "$lab/tmux"
        environment()["HOME"] = "$lab/home"
        environment()["SHELL"] = "/bin/bash"
        environment()["LANG"] = "C.UTF-8"
        environment().remove("TMUX")
        directory(File("$lab/home"))
        redirectErrorStream(true)
    }.start().let { p -> p.inputStream.bufferedReader().readText().trimEnd().also { p.waitFor() } }

    private fun shot(name: String) {
        if (rule.mainClock.autoAdvance) rule.waitForIdle()
        if (out.isNotEmpty()) captureScreenRoboImage("$out/$name.png")
    }

    private fun until(what: String, seconds: Int = 15, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < end) {
            settle(60)
            if (condition()) return
        }
        throw AssertionError("not in time: $what\n" + tmux("capture-pane", "-p", "-t", "=work:"))
    }

    private fun settle(ms: Long = 700) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.mainClock.advanceTimeBy(50)
            Thread.sleep(15)
        }
    }

    private fun open(vararg windows: String = arrayOf("", "", "")): ServerConnection {
        val id = runBlocking {
            app.repository.save(WorkspaceEntity(name = "Studio box", host = "127.0.0.1", port = Door.onTheWayTo(port), username = System.getProperty("user.name")!!, defaultCwd = "")).also {
                app.repository.keys.savePrivateKey(it, File(lab, "client").readText(), null)
            }
        }
        windows.forEachIndexed { i, command ->
            val run = listOf(command).filter { it.isNotEmpty() }.toTypedArray()
            if (i == 0) tmux("new-session", "-d", "-s", "work", "-x", "150", "-y", "45", *run) else tmux("new-window", "-d", "-t", "=work:", *run)
        }
        val nav = Navigator().apply { show(Route.Terminal(id)) }
        rule.activity.runOnUiThread { rule.activity.setContent { SshPalTheme(Season.None) { AppRoot(app, nav) } } }
        val c = app.connections.get(id).also { here = it }
        until("trust") { c.state.value is ConnState.AskTrust }
        c.answerTrust(true)
        until("connected") { c.state.value == ConnState.Connected && c.windows.value.size == windows.size }
        settle()
        return c
    }

    /** Through the window, as Android delivers a key. */
    private fun press(code: Int, meta: Int = 0) {
        rule.activity.runOnUiThread {
            for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                rule.activity.window.superDispatchKeyEvent(KeyEvent(0, 0, action, code, 0, meta, KeyCharacterMap.VIRTUAL_KEYBOARD, 0))
            }
        }
        settle(40)
    }

    private fun type(text: String) = text.forEach { c -> KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD).getEvents(charArrayOf(c)).filter { it.action == KeyEvent.ACTION_DOWN && !KeyEvent.isModifierKey(it.keyCode) }.forEach { press(it.keyCode, it.metaState) } }

    private fun pane() = tmux("capture-pane", "-p", "-J", "-t", "=work:" + here.windows.value.first { it.active }.index)
    private fun find(v: android.view.View): cz.netbite.sshpal.ui.TypingView? = v as? cz.netbite.sshpal.ui.TypingView ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
    private fun active(c: ServerConnection) = c.windows.value.indexOfFirst { it.active }

    private fun ask(name: String) {
        open("dash")
        app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", "cd /srv/shop\nrm -rf cache\nsystemctl restart shop\n"))
        rule.onNodeWithContentDescription("Paste").performClick()
        until("the question") { runCatching { rule.onNodeWithText("Paste 3 lines?").assertExists() }.isSuccess }
        rule.onNodeWithText("cd /srv/shop", substring = true).assertIsDisplayed()
        shot("steady-paste-$name")
        assertTrue("nothing is typed before the answer", "cache" !in pane())
        rule.onNodeWithText("Cancel").performClick()
        settle()
        assertTrue("nor after Cancel", "cache" !in pane())
    }

    @Test fun asksBeforeSeveralLinesDark() = ask("dark")
    @Test @Config(qualifiers = "w384dp-h832dp-notnight-xhdpi") fun asksBeforeSeveralLinesLight() = ask("light")
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi", fontScale = 1.5f) fun asksBeforeSeveralLinesBigText() = ask("bigtext")
}
