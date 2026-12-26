package cz.netbite.sshpal

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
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

/** The drawer against the lab server, with a stand-in for an agent: a program that is no shell and shows what one said. Example data only. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w384dp-h832dp-night-xhdpi")
class DrawerShotTest {

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val lab = System.getenv("SSHPAL_LAB").orEmpty()
    private val out = System.getenv("SSHPAL_SHOTS").orEmpty()
    private val port = System.getenv("SSHPAL_LAB_PORT")?.toIntOrNull() ?: 2299
    private val app get() = ApplicationProvider.getApplicationContext<TestApp>()
    private val shop = File(lab, "home/shop")
    private val forMe = File(lab, "home/for-me")
    private val nav = Navigator()
    private var server = 0L

    @Before fun setUp() {
        assumeTrue(lab.isNotEmpty() && out.isNotEmpty())
        run("bash ../tools/lab-sshd.sh stop '$lab' $port; bash ../tools/lab-sshd.sh start '$lab' $port; rm -rf '$shop' '$forMe'")
        shop.mkdirs()
    }

    @After fun clean() { if (lab.isNotEmpty()) run("rm -rf '$shop' '$forMe'") }

    private fun run(script: String): String {
        val p = ProcessBuilder("bash", "-c", script).redirectErrorStream(true).apply {
            environment()["TMUX_TMPDIR"] = "$lab/tmux"
            environment()["HOME"] = "$lab/home"
            environment()["SHELL"] = "/bin/bash"
            environment()["LANG"] = "C.UTF-8"
            environment().remove("TMUX")
            if (shop.isDirectory) directory(shop)
        }.start()
        return p.inputStream.bufferedReader().readText().also { p.waitFor() }.trim()
    }

    private fun shot(name: String) { rule.waitForIdle(); captureScreenRoboImage("$out/$name.png") }

    private fun until(what: String, seconds: Int = 25, condition: () -> Boolean) {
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

    private fun there(tag: String) = runCatching { rule.onNodeWithTag(tag, useUnmergedTree = tag.startsWith("preview:")).assertExists() }.isSuccess
    private fun said(text: String) = runCatching { rule.onNodeWithText(text, substring = true).assertExists() }.isSuccess
    private fun tap(tag: String) { until(tag) { there(tag) }; rule.onNodeWithTag(tag).performClick(); settle(400) }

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

    /** Not `performTextInput`: a field with the focus in a dialog never lets Compose come to rest here, any of the app's dialogs. */
    private fun write(tag: String, text: String) {
        rule.onNodeWithTag(tag).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.SetText) { it(androidx.compose.ui.text.AnnotatedString(text)) }
        settle(300)
    }

    private fun picture(file: File, sky: Long = 0xFF2B5D8A) {
        val bitmap = android.graphics.Bitmap.createBitmap(900, 600, android.graphics.Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(bitmap).apply {
            drawColor(sky.toInt())
            drawCircle(650f, 180f, 90f, android.graphics.Paint().apply { color = 0xFFF4E3BC.toInt() })
            drawRect(0f, 420f, 900f, 600f, android.graphics.Paint().apply { color = 0xFF274A3D.toInt() })
        }
        file.parentFile!!.mkdirs()
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Shows [words] in a window of its own, as `claude`. */
    private fun agent(name: String, words: String, target: String = "new-window -d -t work:") {
        File(shop, ".said-$name").writeText(words)
        run("tmux -u $target -n '$name' -c '$shop' \"bash -c 'clear; cat .said-$name; exec -a claude sleep 9000'\"")
    }

    private fun connect(port: Int = this.port) {
        server = runBlocking {
            app.repository.save(WorkspaceEntity(name = "Studio box", host = "127.0.0.1", port = port, username = System.getProperty("user.name")!!, defaultCwd = "")).also {
                app.repository.keys.savePrivateKey(it, File(lab, "client").readText(), null)
            }
        }
        app.settings.update { it.copy(fontSize = 12f) }
        app.settings.composerOpen = false
        nav.show(Route.Terminal(server))
        rule.activity.runOnUiThread { rule.activity.setContent { SshPalTheme { AppRoot(app, nav) } } }
        val c = app.connections.get(server)
        until("trust") { c.state.value is ConnState.AskTrust }
        c.answerTrust(true)
        until("connected") { c.state.value == ConnState.Connected && c.windows.value.isNotEmpty() }
    }

    private val drawer get() = app.drawers.get(server)
    private fun names() = drawer.things.value.filter { !it.gone }.map { it.name }.toSet()

    private fun work() {
        run("git init -q -b main . && git config user.name 'Eva Example' && git config user.email eva@example.com; mkdir -p docs out; echo '# Guide' > docs/guide.md; echo x > app.py; git add -A; git commit -qm start; echo more >> docs/guide.md")
        picture(File(shop, "out/sales chart.png"))
        File(shop, "docs/plan.md").writeText("# Sales in December\n\nThe shop sold **1,902 orders**. See [the dashboard](https://example.com/dashboard) and `out/orders.csv`.\n\n## What to do\n\n- [x] Check the import\n- [ ] Ask the supplier about *late* parcels\n\n| Week | Orders | Revenue |\n|---|---|---|\n| 50 | 612 | 24,100 |\n| 51 | 840 | 33,900 |\n\n> Numbers without tax.\n\n```sh\nphp bin/report.php --month=12\n```\n")
        File(shop, "docs/report.html").writeText("<h1>Report</h1><script>location='https://evil.example'</script><img src=https://evil.example/x.png>")
        File(shop, "out/orders.csv").writeText("id;total\n1;20\n")
        File(shop, "secret.png").writeText("x")
        File(shop, "out/old.pdf").apply { writeText("%PDF-1.4"); setLastModified(System.currentTimeMillis() - 5 * 86_400_000L) }
        run("ln -s ../docs/report.html out/link.html; ln -s /etc/hostname out/host.png; mkfifo out/pipe.png; sleep 2.2")
    }

    private val said = "● All done:\n\n  - out/sales chart.png shows the weeks\n  - docs/plan.md and docs/report.html\n  - out/orders.csv, and docs/guide.md has one more line\n  - app.py reads it\n  - out/old.pdf, out/host.png, out/pipe.png, out/none.png, secret.png\n\n  More at https://example.com/dashboard?week=51\n"

    @Test fun onlyWhatWasMadeLands() {
        work()
        agent("Sales", said, "new-session -d -s work -x 100 -y 40")
        connect()
        until("landed") { names().size >= 5 }
        settle(5000)
        assertEquals(setOf("sales chart.png", "plan.md", "report.html", "orders.csv", "example.com"), names())
        assertEquals("one movement for all of them", 1, drawer.landings.value)
        settle(4500)
        assertEquals("and no second one", 1, drawer.landings.value)

        run("echo '- One more' >> docs/plan.md; sleep 2.1; tmux send-keys -t work:Sales x")
        until("a new version", 30) { drawer.things.value.first { it.name == "plan.md" }.version == 2 }
        assertEquals("on top, and once", "plan.md", drawer.things.value.first().name)

        // The agreed folder needs no name on the screen.
        forMe.mkdirs()
        picture(File(forMe, "poster.png"))
        File(forMe, "notes.txt").writeText("x")
        run("ln -s /etc/hostname '$forMe/leads-away.txt'; echo x > '$forMe/.hidden'; echo x > '$forMe/server.key'")
        until("from the folder", 40) { "poster.png" in names() }
        assertEquals(setOf("poster.png", "notes.txt"), names() - setOf("sales chart.png", "plan.md", "report.html", "orders.csv", "example.com"))

        rule.runOnUiThread { drawer.clear() }
        settle(16_000)
        assertEquals("cleared stays cleared", emptySet<String>(), names())
        assertTrue("and no file is gone", File(forMe, "poster.png").exists() && File(shop, "docs/plan.md").exists())
        // Names go with the server.
        assertTrue(app.settings.drawer(server)!!.contains("plan.md"))
        app.connections.forget(server)
        assertEquals(null, app.settings.drawer(server))
    }

    /** The real path of what is reached through a link is shown, and a link put there later is not followed. */
    @Test fun aPreviewFollowsNoLink() {
        work()
        agent("Sales", "● See out/link.html and out/sales chart.png\n", "new-session -d -s work -x 100 -y 40")
        connect()
        until("landed") { names().size == 2 }
        val linked = drawer.things.value.first { it.name == "report.html" }
        assertEquals(File(shop, "docs/report.html").canonicalPath, linked.target)
        assertEquals(File(shop, "out/link.html").path, linked.named)
        val chart = drawer.things.value.first { it.sort == cz.netbite.sshpal.drawer.Sort.Picture }
        fun seen(t: cz.netbite.sshpal.drawer.Thing) = runBlocking { drawer.preview(t) }
        assertTrue(seen(chart) is cz.netbite.sshpal.drawer.Drawer.Preview.Picture)
        picture(File(shop, "private.png"))
        run("mv 'out/sales chart.png' away.png; ln -s ../private.png 'out/sales chart.png'")
        assertTrue("another version, so nothing kept helps", seen(chart.copy(at = 1)) is cz.netbite.sshpal.drawer.Drawer.Preview.None)
    }

    /** Root's eyes are not for the owner of another tmux. */
    @Test fun nothingIsReadForAnotherUsersTmux() {
        work()
        agent("Sales", said, "new-session -d -s work -x 100 -y 40")
        connect()
        val c = app.connections.get(server)
        val field = c.javaClass.getDeclaredField("tmux").apply { isAccessible = true }
        until("its own screen landed") { names().size == 5 }
        rule.runOnUiThread { drawer.clear() }
        val before = drawer.things.value
        field.set(c, (field.get(c) as cz.netbite.sshpal.term.Tmux).at(cz.netbite.sshpal.term.TmuxPlace("/tmp/tmux-7/default", 7, "eva")))
        val hers = cz.netbite.sshpal.drawer.Drawer.Spot("@0", cz.netbite.sshpal.term.TmuxPlace("/tmp/tmux-7/default", 7, "eva"))
        runBlocking { drawer.look(hers) }
        assertEquals("eva", drawer.notHere.value?.second)
        assertEquals(before.filter { !it.gone }, drawer.things.value.filter { !it.gone })
        // Even if that tmux did answer: the same screen lands for the login user's own and not for hers.
        picture(File(shop, "out/late.png"))
        run("sleep 2.2")
        val now = run("date +%s").toLong()
        val seen = cz.netbite.sshpal.drawer.PanesSeen(now, run("id -u").toInt(), shop.parent!!, listOf(cz.netbite.sshpal.drawer.PaneText("%0", "@0", 100, "claude", 1, shop.path, "● See out/late.png and https://example.com/late\n")), "1")
        runBlocking { drawer.collect(hers, seen) }
        assertEquals("hers", emptySet<String>(), names())
        runBlocking { drawer.collect(hers.copy(place = null), seen) }
        assertEquals("one's own", setOf("late.png", "example.com"), names())
        rule.runOnUiThread { nav.open(Route.Drawer(server)) }
        until("says why") { there("not-here") }
        settle(500)
        shot("d9-another-user")
    }

    @Test fun aCommentGoesToItsOwnWindowOrNowhere() {
        work()
        agent("Sales", said, "new-session -d -s work -x 100 -y 40")
        run("tmux new-window -d -t work: -n Other -c '$shop'")
        connect()
        val c = app.connections.get(server)
        until("landed") { names().size == 5 }
        rule.runOnUiThread { c.selectWindow(c.windows.value.first { it.name == "Other" }) }
        until("the other one is open") { c.windows.value.first { it.active }.name == "Other" }
        settle(1500)
        fun comment(on: String, text: String) {
            tap("drawer")
            until(on) { there("more:$on") }
            tap("more:$on")
            tap("thing-comment")
            until("dialog") { there("comment") }
            write("comment", text)
            settle(300)
            if (text.startsWith("The sun")) shot("d5-comment")
            tap("comment-ok")
        }
        comment("sales chart.png", "The sun is too high")
        until("back in the terminal") { there("composer") }
        until("in the window it came from") { c.windows.value.firstOrNull { it.active }?.name == "Sales" }
        settle(600)
        val path = File(shop, "out/sales chart.png").canonicalPath
        assertTrue("written, not sent", said("About '$path': The sun is too high"))
        assertTrue("nothing reached the program", "The sun" !in run("tmux capture-pane -p -t work:Sales"))
        shot("d6-written")
        rule.onNodeWithTag("composer").performClick()
        app.settings.saveDraft(server, "")

        // The agent ended; its window is a command line now.
        run("tmux respawn-pane -k -t work:Sales bash; sleep 0.5")
        comment("plan.md", "Shorter, please")
        until("says so") { said("would take the text as a command") }
        shot("d7-refused")
        rule.onNodeWithText("OK").performClick()
        settle(400)
        run("tmux respawn-pane -k -t work:Sales \"bash -c 'exec -a vim sleep 900'\"; sleep 0.5")
        tap("more:plan.md")
        tap("thing-comment")
        write("comment", "Shorter, please")
        tap("comment-ok")
        until("another program") { said("Another program runs now") }
        rule.onNodeWithText("OK").performClick()
        settle(400)
        run("tmux kill-window -t work:Sales")
        tap("more:plan.md")
        tap("thing-comment")
        write("comment", "Shorter, please")
        tap("comment-ok")
        until("gone") { said("is gone") }
        assertTrue("Shorter" !in run("tmux capture-pane -p -t work:Other"))
    }

    @Test fun aRingAroundTheSpotTravelsAsACopy() {
        work()
        val chart = File(shop, "out/sales chart.png")
        val before = chart.readBytes().toList()
        agent("Sales", said, "new-session -d -s work -x 100 -y 40")
        connect()
        until("landed") { names().size == 5 }
        tap("drawer")
        tap("more:sales chart.png")
        tap("thing-comment")
        tap("mark")
        until("the picture") { there("mark-area") }
        rule.onNodeWithTag("mark-area").performTouchInput { swipe(androidx.compose.ui.geometry.Offset(width * 0.6f, height * 0.1f), androidx.compose.ui.geometry.Offset(width * 0.85f, height * 0.5f), 400) }
        settle(400)
        shot("d8-ring")
        tap("mark-ok")
        until("back in the dialog") { there("comment") }
        write("comment", "Smaller")
        tap("comment-ok")
        // The name alone stands in the line about the upload, too, and earlier.
        until("the copy's path is typed behind it") { said("circled in red here: /tmp/sshpal-") }
        assertTrue(said("Smaller The spot I mean is circled in red here: /tmp/sshpal-"))
        val copy = Regex("/tmp/sshpal-[0-9]+/sales-chart-marked[-0-9]*[.]png").find(rule.onNodeWithTag("composer").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.EditableText].text)!!.value
        assertTrue(android.graphics.BitmapFactory.decodeFile(copy).let { it.width == 900 })
        File(copy).delete()
        assertEquals("the picture itself is as it was", before, chart.readBytes().toList())
    }

    @Test fun landsOverASlowConnection() {
        work()
        agent("Sales", said, "new-session -d -s work -x 100 -y 40")
        connect(far(120))
        until("landed", 40) { names().size == 5 }
        tap("drawer")
        until("preview", 30) { there("preview:sales chart.png") }
    }

    @Test fun dark() = tour("dark")
    @Test @Config(qualifiers = "w384dp-h832dp-notnight-xhdpi") fun light() = tour("light")
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi", fontScale = 2.0f) fun bigText() = tour("bigtext")

    /** A tap on a word in the terminal. */
    private fun touch(word: String) {
        val c = app.connections.get(server)
        val lines = c.emulator.text().lines()
        val row = lines.indexOfFirst { word in it }
        assertTrue("$word is on the screen:\n${lines.joinToString("\n")}", row >= 0)
        val cell = cz.netbite.sshpal.ui.cellSize(androidx.core.content.res.ResourcesCompat.getFont(app, R.font.jetbrains_mono_nl)!!, app.settings.state.value.fontSize * app.resources.displayMetrics.scaledDensity)
        val p = androidx.compose.ui.geometry.Offset((lines[row].indexOf(word) + word.length / 2f) * cell.width, (row + 0.5f) * cell.height)
        rule.onNodeWithTag("terminal").performTouchInput { down(p); up() }
    }

    private fun tour(theme: String) {
        run("tmux -u new-session -d -s work -x 100 -y 40 -c '$shop'")
        connect()
        settle(1500)
        tap("drawer")
        until("empty") { there("drawer-empty") }
        shot("d0-empty-$theme")
        rule.runOnUiThread { nav.toTerminal() }
        work()
        agent("Sales", said)
        val c = app.connections.get(server)
        until("window") { c.windows.value.any { it.name == "Sales" } }
        rule.runOnUiThread { c.selectWindow(c.windows.value.first { it.name == "Sales" }) }
        until("landed") { names().size == 5 }
        settle(1500)
        shot("d1-landed-$theme")
        touch("plan.md")
        until("the file itself") { there("markdown") }
        rule.runOnUiThread { nav.back() }
        settle(400)
        tap("drawer")
        until("preview") { there("preview:sales chart.png") }
        settle()
        shot("d2-drawer-$theme")
        tap("more:sales chart.png")
        shot("d3-actions-$theme")
        rule.onNodeWithTag("thing-files").performScrollTo().performClick()
        until("its folder") { there("entry:sales chart.png") }
        rule.runOnUiThread { nav.back() }
        settle(400)
        tap("thing:plan.md")
        until("formatted") { there("markdown") }
        settle(500)
        shot("d4-markdown-$theme")
        tap("as-text")
        until("as text") { there("text") }
        rule.runOnUiThread { nav.back() }
        settle(400)
        rule.onNodeWithTag("things").performScrollToNode(hasTestTag("thing:example.com"))
        tap("thing:example.com")
        until("address") { there("link-address") }
        assertEquals("nothing opened by itself", null, shadowOf(rule.activity).peekNextStartedActivity()?.data?.takeIf { it.scheme == "https" })
        shot("d4-link-$theme")
        tap("link-open")
        assertEquals("https://example.com/dashboard?week=51", generateSequence { shadowOf(rule.activity).nextStartedActivity }.mapNotNull { it.data?.toString() }.last())
    }
}
