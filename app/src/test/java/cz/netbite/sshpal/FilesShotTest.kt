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
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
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

/** The screens of files and changes against the lab server, as in [ShotTest]. Example data only. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w384dp-h832dp-night-xhdpi")
class FilesShotTest {

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val lab = System.getenv("SSHPAL_LAB").orEmpty()
    private val out = System.getenv("SSHPAL_SHOTS").orEmpty()
    private val port = System.getenv("SSHPAL_LAB_PORT")?.toIntOrNull() ?: 2299
    private val app get() = ApplicationProvider.getApplicationContext<TestApp>()
    private val shop = File(lab, "home/shop")
    private val nav = Navigator()

    @Before fun setUp() {
        assumeTrue(lab.isNotEmpty() && out.isNotEmpty())
        run("bash ../tools/lab-sshd.sh stop '$lab' $port; bash ../tools/lab-sshd.sh start '$lab' $port; rm -rf '$shop'")
        shop.mkdirs()
    }

    @After fun clean() { if (lab.isNotEmpty()) run("rm -rf '$shop'") }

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

    private fun there(tag: String) = runCatching { rule.onNodeWithTag(tag).assertExists() }.isSuccess
    private fun said(text: String) = runCatching { rule.onNodeWithText(text, substring = true).assertExists() }.isSuccess
    private fun tap(tag: String) { until(tag) { there(tag) }; rule.onNodeWithTag(tag).performClick(); settle(400) }

    private fun sample() {
        run("""
            git init -q -b main . && git config user.name 'Eva Example' && git config user.email eva@example.com
            mkdir -p src/Import templates/mail "Client photos" .github
            printf '<?php\n\nfinal class CsvReader\n{\n    public function read(string ${'$'}file): array\n    {\n        ${'$'}rows = [];\n        foreach (file(${'$'}file) as ${'$'}line) {\n            ${'$'}rows[] = str_getcsv(utf8_encode(${'$'}line));\n        }\n\n        return ${'$'}rows;\n    }\n}\n' > src/Import/CsvReader.php
            printf '# Shop\n\nThe shop of an example company.\n\n## Start\n\n\tcomposer install\n\tphp -S 127.0.0.1:8080\n\nThe import reads files from suppliers. Every supplier writes them differently, so look at the encoding first and only then at the separator.\n' > README.md
            seq 1 400 | sed 's/.*/{"id": &, "name": "Product &"},/' > products.json; echo 'DB_NAME=example' > .env.example; echo old > old-report.txt; echo '<h1>Order</h1>' > templates/mail/order.html
            GIT_COMMITTER_DATE='2026-12-20T10:00:00Z' git add -A; GIT_COMMITTER_DATE='2026-12-20T10:00:00Z' git commit -qm 'Start the shop'
            git checkout -qb mail; echo '<p>Thank you.</p>' >> templates/mail/order.html; GIT_COMMITTER_DATE='2026-12-23T10:00:00Z' git commit -qam 'Thank the customer in the order mail'
            git checkout -q main; echo 'BASE_URL=' >> .env.example; GIT_COMMITTER_DATE='2026-12-24T10:00:00Z' git commit -qam 'Read the address of the shop from the environment, so that the test server can have another one'
            git merge -q --no-ff -m "Merge branch 'mail'" mail
            sed -i 's/str_getcsv(utf8_encode(${'$'}line))/str_getcsv(mb_convert_encoding(${'$'}line, "UTF-8", ${'$'}this->encodingOf(${'$'}line)), separator: ";")/; s/^    public function read/    private const KNOWN = ["UTF-8", "Windows-1250"];\n\n&/' src/Import/CsvReader.php
            printf 'ž;ř\n1;2\n' > src/Import/sample.csv; git rm -q old-report.txt; git mv products.json catalogue.json; head -c 5000 /dev/urandom > "Client photos/raw.bin"; chmod +x README.md
            ln -s src/Import import; ln -s nowhere broken-link; touch -d '2026-11-02' .env.example
        """)
        // A picture made here, so that the tests carry none.
        val bitmap = android.graphics.Bitmap.createBitmap(900, 600, android.graphics.Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(bitmap).apply {
            drawColor(0xFF2B5D8A.toInt())
            drawCircle(650f, 180f, 90f, android.graphics.Paint().apply { color = 0xFFF4E3BC.toInt() })
            drawRect(0f, 420f, 900f, 600f, android.graphics.Paint().apply { color = 0xFF274A3D.toInt() })
        }
        File(shop, "Client photos/window.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    }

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

    /** The list restarted the loading and cut off the question whether git is here, whenever its answer took longer than a frame. */
    @Test fun showsTheChangesOverASlowConnectionToo() {
        sample()
        openTerminal(far(60))
        rule.onNodeWithContentDescription("More").performClick()
        settle()
        tap("files")
        until("listed") { there("entry:src") }
        until("changes offered", 8) { there("folder-changes") }
    }

    private fun openTerminal(port: Int = this.port): Long {
        val id = runBlocking {
            app.repository.save(WorkspaceEntity(name = "Studio box", host = "127.0.0.1", port = Door.onTheWayTo(port), username = System.getProperty("user.name")!!, defaultCwd = "")).also {
                app.repository.keys.savePrivateKey(it, File(lab, "client").readText(), null)
            }
        }
        run("tmux -u new-session -d -s work -x 150 -y 45 -c '$shop'")
        app.settings.update { it.copy(fontSize = 12f) }
        app.settings.composerOpen = false
        nav.show(Route.Terminal(id))
        rule.activity.runOnUiThread { rule.activity.setContent { SshPalTheme { AppRoot(app, nav) } } }
        val c = app.connections.get(id)
        until("trust") { c.state.value is ConnState.AskTrust }
        c.answerTrust(true)
        until("connected") { c.state.value == ConnState.Connected && c.windows.value.singleOrNull()?.path == shop.path }
        settle()
        return id
    }

    @Test fun dark() = tour("dark")
    @Test @Config(qualifiers = "w384dp-h832dp-notnight-xhdpi") fun light() = tour("light")
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi", fontScale = 1.5f) fun bigText() = tour("bigtext")

    private fun tour(theme: String) {
        sample()
        openTerminal()
        rule.onNodeWithContentDescription("More").performClick()
        settle()
        shot("70-menu-$theme")
        tap("files")
        until("listed") { there("entry:src") && there("folder-changes") }
        settle()
        shot("71-folder-$theme")
        rule.onNodeWithTag("entries").performScrollToNode(hasTestTag("entry:README.md"))
        rule.onNodeWithTag("entry:README.md").performTouchInput { longClick() }
        rule.onNodeWithTag("entries").performScrollToNode(hasTestTag("entry:catalogue.json"))
        rule.onNodeWithTag("entry:catalogue.json").performClick()
        settle(300)
        shot("72-selected-$theme")
        rule.activity.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        settle(300)
        rule.onNodeWithTag("entries").performScrollToNode(hasTestTag("more:README.md"))
        tap("more:README.md")
        shot("73-file-menu-$theme")
        // Back would go to the activity here, not to the sheet's own window.
        rule.onNodeWithText("Copy the path").performClick()
        settle(5000)
        tap("entry:README.md")
        until("formatted") { there("markdown") }
        tap("as-text")
        until("text") { there("text") }
        settle(300)
        shot("74-text-$theme")
        rule.activity.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        settle(300)
        rule.onNodeWithTag("entries").performScrollToNode(hasTestTag("entry:Client photos"))
        tap("entry:Client photos")
        tap("entry:window.png")
        until("picture") { there("picture") }
        shot("75-picture-$theme")
        rule.activity.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        settle(300)
        tap("entry:raw.bin")
        until("no text") { said("There is no text to show") }
        shot("76-binary-$theme")
        tap("to-terminal")
        until("one tap back") { there("terminal") }
        rule.onNodeWithContentDescription("More").performClick()
        tap("changes")
        until("changes") { there("changed:src/Import/CsvReader.php") }
        settle()
        shot("80-changes-$theme")
        tap("changed:src/Import/CsvReader.php")
        until("diff") { there("diff") }
        settle(300)
        shot("81-diff-$theme")
        tap("wrap")
        rule.onNodeWithTag("diff").performTouchInput { swipe(androidx.compose.ui.geometry.Offset(right - 40f, top + 200f), androidx.compose.ui.geometry.Offset(left + 260f, top + 200f), 500) }
        settle(500)
        shot("82-diff-sideways-$theme")
        tap("wrap")
        tap("next")
        until("next file") { there("diff") }
        settle(300)
        shot("83-next-$theme")
        rule.activity.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        settle(300)
        rule.onNodeWithTag("changes").performScrollToNode(androidx.compose.ui.test.hasText("Merge branch 'mail'"))
        rule.onNodeWithText("Merge branch 'mail'").performClick()
        until("merge") { there("changed:templates/mail/order.html") }
        settle(300)
        shot("84-merge-$theme")
        tap("changed:templates/mail/order.html")
        until("its diff") { there("diff") && said("Thank you") }
        assertTrue("a single file has nothing to go to", !there("next"))
    }

    /** What Android's file dialog or photo picker would answer. */
    private fun answer(vararg uris: Uri) {
        val shadow = shadowOf(rule.activity)
        until("asked Android") { shadow.peekNextStartedActivityForResult() != null }
        val asked = shadow.nextStartedActivityForResult
        val data = Intent().apply {
            data = uris.first()
            clipData = android.content.ClipData.newRawUri(null, uris.first()).apply { uris.drop(1).forEach { addItem(android.content.ClipData.Item(it)) } }
        }
        rule.activity.runOnUiThread { shadow.receiveResult(asked.intent, Activity.RESULT_OK, data) }
        settle(300)
    }

    private fun offered(name: String, bytes: ByteArray): Uri = Uri.fromFile(File(app.cacheDir, name).apply { writeBytes(bytes) })

    @Test fun aPictureReachesTheMessageAndTheTerminal() {
        openTerminal()
        val folder = "/tmp/sshpal-${run("id -u")}"
        val before = File(folder).list().orEmpty().toSet()
        fun fresh() = File(folder).list().orEmpty().toSet() - before
        try {
            rule.onNodeWithContentDescription("Write a message").performClick()
            rule.onNodeWithTag("composer").performTextInput("Look at this:")
            tap("attach")
            shot("90-attach")
            tap("pick-pictures")
            answer(offered("Screenshot 7.png", ByteArray(300_000) { 1 }))
            until("path in the message") { said("Look at this: $folder/Screenshot-7") }
            rule.onNodeWithTag("composer").performTextInput("and tell me")
            until("writing goes on behind the path") { said("Screenshot-7.png and tell me") }
            shot("91-attached")
            assertEquals(1, fresh().size)
            rule.onNodeWithContentDescription("Write a message").performClick()
            settle(300)
            rule.onNodeWithContentDescription("More").performClick()
            settle(400)
            tap("attach-menu")
            tap("pick-files")
            answer(offered("notes.txt", "x".toByteArray()))
            until("typed, not sent") { run("tmux capture-pane -p -t =work:").contains(Regex("sshpal-\\d+/notes")) }
            settle(300)
            shot("92-typed")
            assertEquals("the project stays clean", emptyList<String>(), shop.list()!!.toList())
        } finally {
            fresh().forEach { File(folder, it).delete() }
            if (before.isEmpty()) File(folder).delete()
        }
    }

    @Test fun uploadsIntoTheFolderAndOpensAWindowThere() {
        sample()
        val id = openTerminal()
        rule.onNodeWithContentDescription("More").performClick()
        tap("files")
        until("listed") { there("entry:src") }
        tap("entry:src")
        until("inside") { there("entry:Import") }
        File(shop, "src/plan.txt").writeText("theirs")
        tap("upload")
        shot("93-upload")
        tap("pick-files")
        answer(offered("plan.txt", "mine".toByteArray()), offered("other.txt", "second".toByteArray()))
        until("shown by itself") { there("entry:plan (2).txt") && there("entry:other.txt") }
        settle(300)
        shot("94-uploaded")
        assertEquals("theirs", File(shop, "src/plan.txt").readText())
        assertEquals("mine", File(shop, "src/plan (2).txt").readText())
        tap("more:plan (2).txt")
        tap("type-path")
        until("typed") { run("tmux capture-pane -p -J -t =work:").contains("src/plan (2).txt'") }
        rule.onNodeWithContentDescription("More").performClick()
        tap("files")
        until("again") { there("entry:src") }
        tap("more:src")
        tap("window-here")
        until("a window there") { app.connections.get(id).windows.value.let { w -> w.size == 2 && w.any { it.path == "$shop/src" } } }
    }

    @Test fun plainWordsWhenThereIsNothingToShow() {
        openTerminal()
        rule.onNodeWithContentDescription("More").performClick()
        tap("changes")
        until("no repository") { said("not in a git repository") }
        shot("95-no-repository")
        rule.onNodeWithText("Files").performClick()
        until("empty") { said("This folder is empty") }
        // Two names that are not UTF-8 look the same once they are read.
        run("""touch "${'$'}(printf 'old\377')" "${'$'}(printf 'old\376')" """)
        assertEquals(2, run("ls | wc -l").toInt())
        tap("folder-menu")
        rule.onNodeWithText("Read again").performClick()
        until("both shown") { rule.onAllNodesWithTag("entry:old\ufffd").fetchSemanticsNodes().size == 2 }
        rule.onAllNodesWithTag("entry:old\ufffd")[0].performClick()
        until("says why it cannot open it") { said("not written in UTF-8") }
        run("rm -rf '$shop'")
        tap("folder-menu")
        rule.onNodeWithText("Read again").performClick()
        until("gone") { there("trouble") }
        settle(300)
        shot("96-gone")
        rule.onNodeWithText("Home folder").performClick()
        until("home") { there("entries") }
        settle(300)
        shot("97-home")
    }

    @Test fun aLongFileAndALongDiffComeInParts() {
        run("git init -q -b main .; git config user.name x; git config user.email x@example.com; git commit -q --allow-empty -m start; seq 1 300000 | sed 's/.*/line & of the log/' > long.log; seq 1 5000 | xargs -I{} touch f{}; printf 'f*\n' > .git/info/exclude")
        openTerminal()
        rule.onNodeWithContentDescription("More").performClick()
        tap("files")
        until("5000 listed") { there("entries") }
        rule.onNodeWithTag("entries").performScrollToNode(hasTestTag("entry:long.log"))
        tap("entry:long.log")
        until("beginning") { there("other-end") }
        settle(300)
        shot("77-long")
        tap("other-end")
        until("end") { said("line 300000 of the log") }
        settle(300)
        shot("78-long-end")
        tap("to-terminal")
        until("terminal") { there("terminal") }
        rule.onNodeWithContentDescription("More").performClick()
        tap("changes")
        tap("changed:long.log")
        until("diff") { there("diff") }
        val diff = nav.stack.last() as Route.Files
        fun lines() = (diff.places.stack.last() as cz.netbite.sshpal.files.Place.Diff).lines.size
        until("first part") { lines() in 1000..1600 }
        rule.onNodeWithTag("diff").performScrollToNode(androidx.compose.ui.test.hasText("line 1450 of the log"))
        until("second part by itself") { lines() > 2500 }
        shot("85-long-diff")
    }
}
