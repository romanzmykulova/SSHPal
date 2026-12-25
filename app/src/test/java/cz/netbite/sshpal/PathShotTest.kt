package cz.netbite.sshpal

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import cz.netbite.sshpal.data.WorkspaceEntity
import cz.netbite.sshpal.term.ConnState
import cz.netbite.sshpal.ui.AppRoot
import cz.netbite.sshpal.ui.Navigator
import cz.netbite.sshpal.ui.Route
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

/** Every field for a folder, the picker, and what the lists of files copy and say, against the lab server as in [FilesShotTest]. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w384dp-h832dp-night-xhdpi")
class PathShotTest {

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val lab = System.getenv("SSHPAL_LAB").orEmpty()
    private val out = System.getenv("SSHPAL_SHOTS").orEmpty()
    private val port = System.getenv("SSHPAL_LAB_PORT")?.toIntOrNull() ?: 2299
    private val app get() = ApplicationProvider.getApplicationContext<TestApp>()
    private val home = File(lab, "home")
    private val sites = File(home, "sites")
    private val nav = Navigator()

    @Before fun setUp() {
        assumeTrue(lab.isNotEmpty() && out.isNotEmpty())
        run("bash ../tools/lab-sshd.sh stop '$lab' $port; bash ../tools/lab-sshd.sh start '$lab' $port")
        clean()
        run("mkdir -p '$sites/quietshop/docs' '$sites/quietshop/assets' '$sites/quietshop-old' '$sites/my-quietshop' \"$sites/Eva's photos\" '$sites/.hidden' && echo x > '$sites/readme.txt'")
    }

    @After fun clean() { if (lab.isNotEmpty()) run("chmod -R u+rwx '$sites'; rm -rf '$sites'") }

    private fun run(script: String): String {
        val p = ProcessBuilder("bash", "-c", script).redirectErrorStream(true).apply {
            environment()["TMUX_TMPDIR"] = "$lab/tmux"
            environment()["HOME"] = home.path
            environment()["SHELL"] = "/bin/bash"
            environment()["LANG"] = "C.UTF-8"
            environment().remove("TMUX")
        }.start()
        return p.inputStream.bufferedReader().readText().also { p.waitFor() }.trim()
    }

    private fun shot(name: String) { rule.waitForIdle(); captureScreenRoboImage("$out/$name.png") }

    private fun until(what: String, seconds: Int = 30, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.mainClock.advanceTimeBy(50)
            if (condition()) return
            Thread.sleep(30)
        }
        runCatching { captureScreenRoboImage("$out/FAILED.png") }
        throw AssertionError("not in time: $what")
    }

    private fun settle(ms: Long = 700) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.mainClock.advanceTimeBy(50)
            Thread.sleep(20)
        }
    }

    private fun there(tag: String) = runCatching { rule.onNodeWithTag(tag).assertExists() }.isSuccess
    private fun said(text: String) = rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun tap(tag: String) { until(tag) { there(tag) }; rule.onNodeWithTag(tag).performClick(); settle(400) }
    private fun type(text: String) { rule.onNodeWithTag("path").performTextClearance(); rule.onNodeWithTag("path").performTextInput(text); settle(300) }
    private fun top(tag: String) = rule.onNodeWithTag(tag).getUnclippedBoundsInRoot().top

    /** The lab server at the end of a mobile network: everything takes [ms] longer in each direction. */
    private fun far(ms: Long): Int {
        val door = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        fun carry(from: java.net.Socket, to: java.net.Socket) = kotlin.concurrent.thread(isDaemon = true) {
            runCatching {
                val buffer = ByteArray(65536)
                while (true) {
                    val n = from.getInputStream().read(buffer)
                    if (n < 0) break
                    Thread.sleep(ms)
                    to.getOutputStream().write(buffer, 0, n)
                }
            }
            runCatching { to.close() }
        }
        kotlin.concurrent.thread(isDaemon = true) {
            while (true) {
                val phone = door.accept()
                val server = java.net.Socket("127.0.0.1", port)
                carry(phone, server)
                carry(server, phone)
            }
        }
        return door.localPort
    }

    private fun save(port: Int = this.port) = runBlocking {
        app.repository.save(WorkspaceEntity(name = "Studio box", host = "127.0.0.1", port = port, username = System.getProperty("user.name")!!, defaultCwd = "")).also {
            app.repository.keys.savePrivateKey(it, File(lab, "client").readText(), null)
        }
    }

    private fun show(route: Route) {
        nav.show(route)
        rule.activity.runOnUiThread { rule.activity.setContent { SshPalTheme { AppRoot(app, nav) } } }
        settle()
    }

    private fun openTerminal(port: Int = this.port, session: Boolean = true): Long {
        val id = save(port)
        if (session) run("tmux -u new-session -d -s work -x 150 -y 45 -c '$sites'")
        app.settings.update { it.copy(fontSize = 12f) }
        app.settings.composerOpen = false
        show(Route.Terminal(id))
        val c = app.connections.get(id)
        until("trust") { c.state.value is ConnState.AskTrust }
        c.answerTrust(true)
        until("connected") { if (session) c.state.value == ConnState.Connected && c.windows.value.isNotEmpty() else c.state.value is ConnState.NoSession }
        settle()
        return id
    }

    private fun newWindow() { rule.onNodeWithContentDescription("New window").performClick(); settle(600) }

    @Test fun dark() = tour("dark")
    @Test @Config(qualifiers = "w384dp-h832dp-notnight-xhdpi") fun light() = tour("light")
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi", fontScale = 1.5f) fun bigText() = tour("bigtext")

    private fun tour(theme: String) {
        val id = openTerminal()
        newWindow()
        shot("p1-form-$theme")
        type("quietshop")
        until("found on the server") { there("suggest:$sites/quietshop") && there("suggest:$sites/quietshop-old") }
        settle(300)
        shot("p2-typed-$theme")
        val button = top("empty-shell")
        val field = top("path")
        assertTrue("the same name stands first", top("suggest:$sites/quietshop") < top("suggest:$sites/quietshop-old"))
        type("no such folder anywhere")
        until("says so") { said("No such folder found") }
        assertEquals("the button stays where it was", button, top("empty-shell"))
        assertEquals("and so does the field", field, top("path"))
        shot("p3-nothing-$theme")
        type("$sites/quiet")
        until("completed") { there("suggest:$sites/quietshop") }
        tap("suggest:$sites/quietshop")
        until("goes on inside") { there("suggest:$sites/quietshop/docs") }
        assertTrue("the field holds the choice", said("$sites/quietshop"))
        shot("p4-completed-$theme")
        tap("path-pick")
        until("begins where the field is") { there("pick-this") && there("entry:docs") }
        settle(300)
        shot("p5-picker-$theme")
        rule.onNodeWithTag("pick-search").performTextInput("Eva's ph")
        until("searched") { there("found:$sites/Eva's photos") }
        settle(300)
        shot("p6-search-$theme")
        tap("found:$sites/Eva's photos")
        until("inside it") { said("No folders in here") }
        shot("p7-inside-$theme")
        tap("pick-this")
        until("back in the form") { !there("pick-this") && said("$sites/Eva's photos") }
        tap("empty-shell")
        until("a window there") { app.connections.get(id).windows.value.any { it.path == "$sites/Eva's photos" } }
        until("remembered") { app.settings.usedFolders(id) == listOf("$sites/Eva's photos") }
        newWindow()
        rule.onNodeWithTag("path").performClick()
        until("used before, before all others") { there("suggest:$sites/Eva's photos") }
        settle(300)
        shot("p8-used-$theme")
    }

    @Test fun oneReadingServesEveryLetterOverASlowConnection() {
        val id = openTerminal(far(60))
        newWindow()
        rule.onNodeWithTag("path").performClick()
        settle(150)
        // Closed before the answer: the question goes on, and the next field has it.
        rule.onNodeWithTag("empty-shell").performClick()
        until("a second window") { app.connections.get(id).windows.value.size == 2 }
        val folders = app.desks.get(id).folders
        until("read although nobody waited") { folders.all.isNotEmpty() }
        val read = folders.all
        newWindow()
        for (letter in "quietshop") rule.onNodeWithTag("path").performTextInput("$letter")
        until("found") { there("suggest:$sites/quietshop") }
        assertTrue("not asked again", read === folders.all && !folders.looking)
        type("$sites/quietshop/")
        until("completed over the same line") { there("suggest:$sites/quietshop/docs") }
        until("the terminal goes on") { app.connections.get(id).state.value == ConnState.Connected }
    }

    @Test fun withoutASessionTheFormHelpsToo() {
        openTerminal(session = false)
        shot("p20-no-session")
        type("quietshop")
        until("found") { there("suggest:$sites/quietshop") }
        settle(300)
        shot("p21-no-session-typed")
        tap("suggest:$sites/quietshop")
        rule.onNodeWithTag("empty-shell").performScrollTo()
        tap("empty-shell")
        until("started there") { run("tmux list-panes -a -F '#{pane_current_path}'").lines().contains("$sites/quietshop") }
    }

    @Test fun withoutAConnectionOnlyWhatIsKnownIsOffered() {
        val id = save()
        app.settings.useFolder(id, "/srv/example/shop")
        show(Route.EditServer(id))
        until("the form") { there("path") }
        rule.onNodeWithTag("path").performScrollTo()
        type("shop")
        until("used before") { there("suggest:/srv/example/shop") }
        until("says why there is no more") { said("The server is not connected") }
        shot("p30-edit-offline")
        tap("path-pick")
        until("the picker says why") { said("The server is not connected") }
        settle(300)
        shot("p31-picker-offline")
        tap("found:/srv/example/shop")
        assertTrue(said("/srv/example/shop"))
        type("/not/there/yet")
        rule.onNodeWithTag("save").performScrollTo()
        tap("save")
        until("saved as typed") { runBlocking { app.repository.byId(id) }?.defaultCwd == "/not/there/yet" }
        app.connections.forget(id)
        assertEquals("gone with the server", emptyList<String>(), app.settings.usedFolders(id))
    }
}
