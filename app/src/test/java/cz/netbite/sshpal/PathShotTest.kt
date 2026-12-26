package cz.netbite.sshpal

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import cz.netbite.sshpal.data.WorkspaceEntity
import cz.netbite.sshpal.files.Paths
import cz.netbite.sshpal.term.ConnState
import cz.netbite.sshpal.ui.AppRoot
import cz.netbite.sshpal.ui.Navigator
import cz.netbite.sshpal.ui.Route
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
        settle(500)
        // With large text it stands in a second row, perhaps below the edge.
        rule.onNodeWithTag("empty-shell").performScrollTo().performClick()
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

    private fun clipboard() = app.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString()

    private fun openFiles() {
        rule.onNodeWithContentDescription("More").performClick()
        settle(600)
        tap("files")
        until("listed") { there("entry:quietshop") }
        settle(300)
    }

    @Test fun aTapCopiesTheNameAndHoldingOffersThePath() {
        openTerminal()
        openFiles()
        tap("copy:Eva's photos")
        assertEquals("Eva's photos", clipboard())
        until("says so") { said("Copied: Eva's photos") }
        shot("p40-copied")
        rule.onNodeWithTag("copy:quietshop").performTouchInput { longClick() }
        settle(400)
        shot("p41-path-offered")
        assertEquals("holding copies nothing yet", "Eva's photos", clipboard())
        rule.onNodeWithText("Copy the path").performClick()
        settle(300)
        assertEquals("$sites/quietshop", clipboard())
        tap("entry:quietshop")
        until("a tap on the row still opens it") { there("entry:docs") }
    }

    /** A shell without bracketed paste runs a pasted line at its line break, and a name can end the brackets of one that has it. */
    /** Seen on a real Android: a folder chosen a moment ago was called missing, because it has none inside. */
    @Test fun aFolderWithoutFoldersIsNotCalledMissing() {
        openTerminal()
        newWindow()
        type("$sites/quietshop/docs")
        until("known") { said("This folder is there") }
        assertFalse(said("No such folder"))
        type("$sites/quietshop/dogs")
        until("missing") { said("No such folder") }
    }

    /** Seen on a real Android: what was typed was added to the server's own folder, "/tmpquietsh". */
    @Test fun typingTakesThePlaceOfTheProposal() {
        val id = openTerminal()
        runBlocking { app.repository.dao.update(app.repository.byId(id)!!.copy(defaultCwd = "/tmp")) }
        settle(800)
        newWindow()
        fun stands() = rule.onNodeWithTag("path").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text
        assertEquals("/tmp", stands())
        rule.onNodeWithTag("path").performClick()
        settle(600)
        rule.onNodeWithTag("path").performTextInput("qui")
        settle(300)
        assertEquals("qui", stands())
        rule.onNodeWithTag("path").performTextInput("et")
        assertEquals("only the first time", "quiet", stands())
    }

    @Test fun aCopiedNameNeverRunsWhereItIsPasted() {
        val id = openTerminal(session = true)
        val c = app.connections.get(id)
        run("tmux new-window -t =work: -c '$sites' sh")
        until("a plain shell") { c.windows.value.any { it.active && it.command == "sh" } || run("tmux display-message -p -t =work: '#{pane_current_command}'") in setOf("sh", "dash") }
        val names = listOf("a\ntouch ran-1\nb", "a\u001b[201~\ntouch ran-2\nb", "a\rtouch ran-3\rb")
        names.forEach { File(sites, it).writeText("") }
        openFiles()
        for (n in names) { tap("copy:$n"); assertTrue(clipboard().none { it.isISOControl() }) }
        until("says why it looks different") { said("Copied in quotes") }
        shot("p42-copied-quoted")
        fun ran() = sites.list()!!.filter { it.startsWith("ran-") }.sorted()
        rule.activity.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        settle()
        fun fresh(shell: String) {
            run("tmux respawn-window -k -t =work:1 -c '$sites' $shell")
            // The phone has a window of its own choice, and only what it sees counts.
            rule.activity.runOnUiThread { c.selectWindow(c.windows.value.first { it.index == 1 }) }
            until("$shell in front of the person") { c.windows.value.any { it.active && it.index == 1 && it.command in (if (shell == "sh") setOf("sh", "dash") else setOf(shell)) } }
            settle(1500)
        }
        // First everything the app copies, in both shells: a late file can then only come from there.
        for (shell in listOf("sh", "bash")) {
            fresh(shell)
            names.forEach { c.paste(Paths.copied(it)); settle(500) }
        }
        settle(2500)
        assertEquals("pasted names only lie there", emptyList<String>(), ran())
        // Then what the names themselves would have done; else this test proves nothing.
        fresh("sh")
        names.forEach { c.paste(it); settle(500) }
        until("the danger is real") { ran().isNotEmpty() }
    }

    @Test fun namesInGitsListsAreCopiedToo() {
        run("cd '$sites/quietshop' && git init -q -b main . && git config user.name x && git config user.email x@example.com && echo 1 > docs/plan.txt && git add -A && git commit -qm start && echo 2 >> docs/plan.txt && echo n > new.txt")
        openTerminal()
        openFiles()
        tap("entry:quietshop")
        tap("folder-changes")
        until("changes") { there("copy:plan.txt") }
        settle(300)
        shot("p43-changes")
        tap("copy:plan.txt")
        assertEquals("plan.txt", clipboard())
        rule.onNodeWithTag("copy:plan.txt").performTouchInput { longClick() }
        settle(400)
        rule.onNodeWithText("Copy the path").performClick()
        settle(300)
        assertEquals("$sites/quietshop/docs/plan.txt", clipboard())
    }

    @Test fun sizesDark() = sizes("dark")
    @Test @Config(qualifiers = "w384dp-h832dp-notnight-xhdpi") fun sizesLight() = sizes("light")
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi", fontScale = 1.5f) fun sizesBigText() = sizes("bigtext")

    private fun sizes(theme: String) {
        run("head -c 9000000 /dev/zero > '$sites/quietshop/assets/film.bin'; head -c 70000 /dev/zero > '$sites/quietshop-old/x'; head -c 2000000 /dev/zero > '$sites/backup.tar'")
        openTerminal()
        openFiles()
        until("counted") { said("8.6 MB") && said("72 KB") }
        settle(300)
        shot("p50-sizes-$theme")
        tap("folder-menu")
        shot("p51-menu-$theme")
        tap("largest")
        rule.onNodeWithText("Read again").performClick()
        until("sorted") { there("entry:quietshop") && top("entry:quietshop") < top("entry:backup.tar") && top("entry:backup.tar") < top("entry:quietshop-old") }
        settle(300)
        shot("p52-largest-$theme")
        assertTrue("the open menu is gone", !there("largest"))
    }

    /** Two hundred folders over a slow line: the list is there at once, only what is seen is counted, and leaving ends it. */
    @Test fun onlyWhatIsOnTheScreenIsCountedAndTheListDoesNotWait() {
        run("cd '$sites' && for i in ${'$'}(seq 100 299); do mkdir f${'$'}i; done")
        val id = openTerminal(far(60))
        rule.onNodeWithContentDescription("More").performClick()
        settle(600)
        tap("files")
        until("listed") { there("entry:f100") }
        val sizes = app.desks.get(id).sizes
        fun counted() = (100..299).count { sizes["$sites/f$it"] != null }
        assertTrue("the list did not wait: ${counted()}", counted() < 3)
        until("some counted") { counted() >= 2 }
        settle(9000)
        val seen = counted()
        assertTrue("a screenful: $seen", seen in 3..25)
        rule.onNodeWithTag("entries").performScrollToNode(androidx.compose.ui.test.hasTestTag("entry:f290"))
        until("then what came into view", 10) { sizes["$sites/f290"] != null }
        assertTrue("and not what was passed", sizes["$sites/f200"] == null)
        rule.onNodeWithTag("entries").performScrollToNode(androidx.compose.ui.test.hasTestTag("entry:f200"))
        tap("to-terminal")
        val left = counted()
        settle(2500)
        assertTrue("leaving ends it: $left, ${counted()}", counted() <= left + 1)
    }
}
