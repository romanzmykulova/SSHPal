package cz.netbite.sshpal

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Looper
import android.view.KeyCharacterMap
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import cz.netbite.sshpal.data.WorkspaceEntity
import cz.netbite.sshpal.term.ConnState
import cz.netbite.sshpal.term.ServerConnection
import cz.netbite.sshpal.term.bordersOf
import cz.netbite.sshpal.ui.AppRoot
import cz.netbite.sshpal.ui.Navigator
import cz.netbite.sshpal.ui.Route
import cz.netbite.sshpal.ui.RowKey
import cz.netbite.sshpal.ui.festive.Season
import cz.netbite.sshpal.ui.theme.SshPalTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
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

/** A real keyboard, a mouse and large screens on the real terminal screen, with the lab server behind it. */
@OptIn(ExperimentalRoborazziApi::class, ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = TABLET)
class KeyboardShotTest {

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

    @Test fun aRealKeyboardNeedsNoTapAndNoKeysOnTheScreen() {
        val c = open()
        assertEquals("the key rows are in the way", 0, rule.onAllNodesWithTag("key:Escape").fetchSemanticsNodes().size)
        type("echo hello-$((40+2))")
        press(KeyEvent.KEYCODE_ENTER)
        until("typed without a tap") { "\nhello-42" in pane() }
        shot("k01-tablet")
        // What the program in tmux really gets.
        type("cat -v")
        press(KeyEvent.KEYCODE_ENTER)
        // For its first seconds tmux waits for answers about the terminal and holds a lone Escape back.
        settle(5_000)
        press(KeyEvent.KEYCODE_ESCAPE)
        settle(200)
        press(KeyEvent.KEYCODE_TAB, SHIFT)
        press(KeyEvent.KEYCODE_DPAD_UP)
        press(KeyEvent.KEYCODE_DPAD_LEFT, CTRL)
        press(KeyEvent.KEYCODE_F5)
        press(KeyEvent.KEYCODE_F5, SHIFT)
        press(KeyEvent.KEYCODE_MOVE_HOME)
        press(KeyEvent.KEYCODE_MOVE_END, SHIFT)
        press(KeyEvent.KEYCODE_PAGE_DOWN)
        press(KeyEvent.KEYCODE_F, ALT)
        press(KeyEvent.KEYCODE_A, CTRL)
        press(KeyEvent.KEYCODE_ENTER)
        until("keys") { "^[^[[Z^[[A^[[1;5D^[[15~^[[15;2~^[[1~^[[1;2F^[[6~^[f^A" in pane() }
        press(KeyEvent.KEYCODE_C, CTRL)
        until("tmux says a shell is back") { c.windows.value.first { it.active }.isShell }
        // In a shell Shift+Enter goes on on the next line instead of running it.
        type("echo one")
        press(KeyEvent.KEYCODE_ENTER, SHIFT)
        type("two")
        press(KeyEvent.KEYCODE_ENTER)
        until("a new line") { "\nonetwo" in pane() }

        press(KeyEvent.KEYCODE_TAB, CTRL)
        until("next window") { active(c) == 1 }
        press(KeyEvent.KEYCODE_TAB, CTRL or SHIFT)
        press(KeyEvent.KEYCODE_TAB, CTRL or SHIFT)
        until("around to the last") { active(c) == 2 }
        press(KeyEvent.KEYCODE_1, CTRL or SHIFT)
        until("first") { active(c) == 0 }
        press(KeyEvent.KEYCODE_T, CTRL or SHIFT)
        until("a new window") { c.windows.value.size == 4 && active(c) == 3 }

        val before = c.emulator.dimensions.rows
        press(KeyEvent.KEYCODE_EQUALS, CTRL)
        until("larger") { c.emulator.dimensions.rows < before }
        assertEquals("the phone's own size stays", 11f, app.settings.state.value.fontSize)
        press(KeyEvent.KEYCODE_MINUS, CTRL)
        until("as before") { c.emulator.dimensions.rows == before }

        app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", "echo pasted-$((1+1))"))
        press(KeyEvent.KEYCODE_V, CTRL or SHIFT)
        press(KeyEvent.KEYCODE_ENTER)
        until("pasted") { "\npasted-2" in pane() }

        rule.onNodeWithTag("strip-keys").performClick()
        settle(300)
        rule.onNodeWithTag("key:Escape").assertIsDisplayed()
        shot("k02-keys-back")
        rule.onNodeWithTag("strip-keys").performClick()
        press(KeyEvent.KEYCODE_K, CTRL or SHIFT)
        settle(400)
        shot("k03-shortcuts")
        rule.onNodeWithText("OK").performClick()

        press(KeyEvent.KEYCODE_M, CTRL or SHIFT)
        settle(400)
        rule.onNodeWithTag("composer").assertIsDisplayed()
        type("echo written-$((2+3))")
        shot("k04-message")
        press(KeyEvent.KEYCODE_ENTER, CTRL)
        until("sent by the keyboard") { "\nwritten-5" in pane() }
    }

    @Test fun aMouseScrollsMarksCopiesAndPulls() {
        val c = open("sh -c 'seq 1 300; echo; echo alpha /srv/shop/config.php beta; exec bash'")
        val terminal = rule.onNodeWithTag("terminal")
        fun cell() = Offset(terminal.fetchSemanticsNode().size.width / c.emulator.dimensions.columns.toFloat(), terminal.fetchSemanticsNode().size.height / c.emulator.dimensions.rows.toFloat())
        fun at(column: Int, row: Int) = Offset((column + 0.5f) * cell().x, (row + 0.5f) * cell().y)
        fun clip() = app.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.text?.toString()
        val row = c.emulator.text().lines().indexOfFirst { it.startsWith("alpha") }
        assertTrue(row > 0)

        terminal.performMouseInput { moveTo(at(0, row)); press(); moveTo(at(4, row)); }
        settle(200)
        terminal.performMouseInput { release() }
        settle(200)
        press(KeyEvent.KEYCODE_C, CTRL or SHIFT)
        assertEquals("dragged", "alpha", clip())

        terminal.performMouseInput { doubleClick(at(12, row)) }
        settle(200)
        shot("k05-marked")
        terminal.performMouseInput { click(at(14, row), MouseButton.Secondary) }
        settle(400)
        shot("k06-mouse-menu")
        rule.onNodeWithText("Copy").performClick()
        settle(200)
        assertEquals("a double click takes the whole path", "/srv/shop/config.php", clip())

        terminal.performMouseInput { moveTo(center); scroll(-2f) }
        until("scrolled") { c.scrolled.value }
        terminal.performMouseInput { scroll(9f) }
        until("back") { !c.scrolled.value }

        c.split(c.windows.value.single(), beside = true)
        until("two") { c.panes.value.size == 2 }
        settle(400)
        val was = c.panes.value.first().width
        val line = bordersOf(c.panes.value).single()
        terminal.performMouseInput { moveTo(at(line.at, 5)); press(); for (i in 1..6) moveTo(at(line.at + i, 5)) }
        settle(300)
        terminal.performMouseInput { release() }
        until("wider") { c.panes.value.first().width == was + 6 }
        shot("k07-split")
        // A click picks the pane under it; what is marked in one pane has nothing of the other.
        terminal.performMouseInput { click(at(2, 3)) }
        until("picked") { tmux("display-message", "-p", "-t", "=work:", "#{pane_left}") == "0" }
        terminal.performMouseInput { moveTo(at(2, 3)); press(); moveTo(at(line.at + 20, 5)); release() }
        settle(200)
        press(KeyEvent.KEYCODE_C, CTRL or SHIFT)
        assertTrue("two panes mixed: ${clip()}", clip()!!.lines().all { it.length <= was + 6 && "│" !in it })
    }

    @Test @Config(qualifiers = "w384dp-h832dp-night-xhdpi") fun withoutAKeyboardTheRowsStay() {
        open()
        rule.onNodeWithTag("key:Escape").assertIsDisplayed()
        assertEquals(0, rule.onAllNodesWithTag("keyboard-strip").fetchSemanticsNodes().size)
        rule.onNodeWithTag("terminal").performTouchInput { down(center); up() }
        settle(300)
        assertTrue("a tap gives the terminal the keyboard", find(rule.activity.window.decorView)!!.hasFocus())
    }

    /** A window on a monitor, a split screen, a phone that folds: the room changes, the work stays. */
    @Test fun nothingIsLostWhenTheWindowIsPulled() {
        val c = open()
        var room by androidx.compose.runtime.mutableStateOf(1280 to 760)
        rule.activity.runOnUiThread {
            rule.activity.setContent {
                SshPalTheme(Season.None) {
                    androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.size(room.first.dp, room.second.dp)) { AppRoot(app, androidx.compose.runtime.remember { Navigator().apply { show(Route.Terminal(c.serverId)) } }) }
                }
            }
        }
        settle()
        fun follows() = tmux("display-message", "-p", "-t", "=work:", "#{window_width}x#{window_height}") == c.emulator.dimensions.let { "${it.columns}x${it.rows}" }
        type("echo kept-$((40+2))")
        press(KeyEvent.KEYCODE_M, CTRL or SHIFT)
        settle(400)
        type("a draft")
        val wide = c.emulator.dimensions.columns
        for (size in listOf(600 to 700, 420 to 500, 1000 to 400)) {
            room = size
            until("tmux follows to $size") { c.emulator.dimensions.columns < wide && follows() }
            rule.onNodeWithText("a draft").assertIsDisplayed()
        }
        shot("k15-small-window")
        room = 1280 to 760
        until("wide again") { c.emulator.dimensions.columns == wide && follows() }
        press(KeyEvent.KEYCODE_M, CTRL or SHIFT)
        settle(400)
        press(KeyEvent.KEYCODE_ENTER)
        until("the line begun before still runs") { "\nkept-42" in pane() }
        assertEquals(ConnState.Connected, c.state.value)
    }

    /** Fast fingers: the server must do it in the order it was asked. */
    @Test fun aWindowChosenJustBeforeANewOneDoesNotHideIt() {
        val c = open()
        repeat(6) { round ->
            c.selectWindow(c.windows.value.first())
            c.newWindow("", place = null)
            until("round $round: ${c.windows.value.map { it.index to it.active }}") { c.windows.value.size == 4 + round }
            settle(400)
            runBlocking(kotlinx.coroutines.Dispatchers.IO) { c.refreshWindows() }
            assertEquals("round $round", c.windows.value.lastIndex, active(c))
        }
    }

    /** A security key or a remote control also counts as a keyboard; Android's switch says that the person types on the screen all the same. */
    @Test @Config(qualifiers = "w384dp-h832dp-night-xhdpi-keysexposed-qwerty") fun theRowsStayWhenAndroidShowsItsKeyboardAnyway() {
        android.provider.Settings.Secure.putInt(rule.activity.contentResolver, "show_ime_with_hard_keyboard", 1)
        val c = open()
        assertTrue(rule.onAllNodesWithContentDescription("Escape").fetchSemanticsNodes().isNotEmpty())
        assertEquals(0, rule.onAllNodesWithTag("keyboard-strip").fetchSemanticsNodes().size)
        rule.onNodeWithTag("terminal").performClick()
        settle()
        type("echo both-$((40+2))")
        press(KeyEvent.KEYCODE_ENTER)
        until("the real one types as well after a tap") { "\nboth-42" in pane() }
        assertEquals(ConnState.Connected, c.state.value)
    }

    /** Compose's own field; a keyboard that still composes when the message goes must not write it again. */
    @Test @Config(qualifiers = "w384dp-h832dp-night-xhdpi") fun theMessageFieldTakesWhatKeyboardsDo() {
        val c = open()
        rule.onNodeWithContentDescription("Write a message").performClick()
        settle(500)
        fun host(v: android.view.View): android.view.View? = v.takeIf { it.javaClass.simpleName == "AndroidComposeView" } ?: (v as? android.view.ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { host(g.getChildAt(it)) } }
        val view = host(rule.activity.window.decorView)!!
        fun field() = rule.onNodeWithTag("composer").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text
        fun keyboard(use: android.view.inputmethod.InputConnection.() -> Unit) {
            rule.activity.runOnUiThread { view.onCreateInputConnection(android.view.inputmethod.EditorInfo())!!.use() }
            settle(200)
        }
        keyboard { setComposingText("ehco", 1); setComposingText("echo", 1); commitText("echo ", 1); setComposingText("zlu", 1); setComposingText("žluť", 1); finishComposingText() }
        assertEquals("echo žluť", field())
        keyboard { deleteSurroundingText(4, 0); commitText("prosím", 1); setComposingRegion(5, 11); setComposingText("Prosím", 1) }
        assertEquals("echo Prosím", field())
        rule.onNodeWithTag("send").performClick()
        until("sent once") { "\nProsím" in pane() }
        keyboard { finishComposingText() }
        assertEquals("", field())
        keyboard { commitText("a", 1) }
        assertEquals("a", field())
        assertEquals(1, Regex("^Prosím", RegexOption.MULTILINE).findAll(pane()).count())
        assertTrue(c.state.value == ConnState.Connected)
    }

    @Test @Config(qualifiers = "w384dp-h832dp-night-xhdpi") fun keysOfOnesOwnArePressed() = ownKeys("dark")
    @Test @Config(qualifiers = "w384dp-h832dp-notnight-xhdpi") fun keysOfOnesOwnArePressedLight() = ownKeys("light")
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi", fontScale = 1.5f) fun keysOfOnesOwnWithLargeText() = ownKeys("bigtext")

    private fun ownKeys(theme: String) {
        val c = open()
        if (theme != "bigtext") shot("k10-row-$theme")
        rule.onNodeWithTag("key:Choose keys").performScrollTo().performTouchInput { down(center); up() }
        settle(500)
        shot("k11-keys-$theme")
        rule.onNodeWithContentDescription("Move Enter forward").performClick()
        settle(200)
        assertEquals(listOf("⏎", "^C"), cz.netbite.sshpal.ui.RowKeys.read(app.settings.state.value.rowKeys).take(2).map { it.label })
        val keys = cz.netbite.sshpal.ui.RowKeys
        app.settings.update { it.copy(rowKeys = keys.write(listOf(RowKey("wipe", keys = "Ctrl+A Ctrl+K"), RowKey("own", text = "echo own-$((40+2))", enter = true)) + keys.standard)) }
        rule.activity.runOnUiThread { rule.activity.setContent { SshPalTheme(Season.None) { AppRoot(app, Navigator().apply { show(Route.Terminal(c.serverId)) }) } } }
        settle(700)
        rule.onNodeWithTag("terminal").performTouchInput { down(center); up() }
        settle(300)
        type("rubbish")
        until("typed") { "rubbish" in pane() }
        rule.onNodeWithTag("key:Ctrl+A Ctrl+K").performScrollTo().performTouchInput { down(center); up() }
        rule.onNodeWithTag("key:echo own-$((40+2)), then Enter").performScrollTo().performTouchInput { down(center); up() }
        until("both keys") { "\nown-42" in pane() }
        assertTrue(pane(), "rubbish" !in pane())
        shot("k14-own-row-$theme")
    }

    // A text field in a dialog never comes to rest under Robolectric, so this is only drawn; the emulator types into it.
    @Test @Config(qualifiers = "w384dp-h832dp-night-xhdpi") fun ownKeyDialog() = ownKeyDialog("dark")
    @Test @Config(qualifiers = "w384dp-h832dp-notnight-xhdpi") fun ownKeyDialogLight() = ownKeyDialog("light")
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi", fontScale = 1.5f) fun ownKeyDialogWithLargeText() = ownKeyDialog("bigtext")

    private fun ownKeyDialog(theme: String) {
        rule.mainClock.autoAdvance = false
        for ((name, key) in listOf("keys" to RowKey("tmux ↑", keys = "Ctrl+B PageUp"), "text" to RowKey("logs", text = "tail -f /var/log/syslog", enter = true), "wrong" to RowKey("", keys = "Ctrl+Foo"))) {
            rule.activity.runOnUiThread { rule.activity.setContent { SshPalTheme(Season.None) { androidx.compose.runtime.key(name) { cz.netbite.sshpal.ui.OwnKeyDialog(key, {}) {} } } } }
            settle(500)
            shot("k13-own-$name-$theme")
        }
    }

    @Test fun pagesKeepAReadableWidth() = pages("dark")
    @Test @Config(qualifiers = "w1280dp-h800dp-notnight-hdpi-keysexposed-qwerty") fun pagesKeepAReadableWidthLight() = pages("light")

    private fun pages(theme: String) {
        val nav = Navigator().apply { open(Route.Settings) }
        rule.activity.runOnUiThread { rule.activity.setContent { SshPalTheme(Season.None) { AppRoot(app, nav) } } }
        settle(500)
        shot("k08-settings-$theme")
    }

    @Test @Config(qualifiers = "w384dp-h832dp-notnight-xhdpi") fun hintsLight() = hints("light", false)
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi", fontScale = 1.5f) fun hintsLarge() = hints("bigtext", false)
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi", fontScale = 1.5f) fun shortcutsLarge() = hints("shortcuts", true)

    private fun hints(name: String, list: Boolean) {
        rule.activity.runOnUiThread {
            rule.activity.setContent {
                SshPalTheme(Season.None) {
                    androidx.compose.foundation.layout.Column {
                        cz.netbite.sshpal.ui.TypingTip({}, {})
                        cz.netbite.sshpal.ui.KeyboardStrip(false, {}, {}, {})
                    }
                    if (list) cz.netbite.sshpal.ui.ShortcutsDialog {}
                }
            }
        }
        settle(400)
        shot("k09-hints-$name")
    }
}

private const val TABLET = "w1280dp-h800dp-night-hdpi-keysexposed-qwerty"
private const val CTRL = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
private const val SHIFT = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON
private const val ALT = KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON
