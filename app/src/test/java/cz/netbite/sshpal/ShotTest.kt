package cz.netbite.sshpal

import android.content.Context
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import cz.netbite.sshpal.data.CheckEntity
import cz.netbite.sshpal.data.KeyVault
import cz.netbite.sshpal.data.SavedCommandEntity
import cz.netbite.sshpal.data.WorkspaceEntity
import cz.netbite.sshpal.monitor.CheckResult
import cz.netbite.sshpal.monitor.Disk
import cz.netbite.sshpal.monitor.Level
import cz.netbite.sshpal.monitor.Machine
import cz.netbite.sshpal.monitor.MonitorState
import cz.netbite.sshpal.monitor.Proc
import cz.netbite.sshpal.monitor.Reader
import cz.netbite.sshpal.monitor.Row
import cz.netbite.sshpal.monitor.ServiceState
import cz.netbite.sshpal.term.ConnState
import cz.netbite.sshpal.term.TmuxSession
import cz.netbite.sshpal.ui.AppRoot
import cz.netbite.sshpal.ui.MonitorActions
import cz.netbite.sshpal.ui.MonitorView
import cz.netbite.sshpal.ui.Navigator
import cz.netbite.sshpal.ui.Page
import cz.netbite.sshpal.ui.Route
import cz.netbite.sshpal.ui.festive.Season
import cz.netbite.sshpal.ui.theme.SshPalTheme
import kotlinx.coroutines.runBlocking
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

class TestApp : SshPalApp() {
    override fun openVault() = KeyVault(getSharedPreferences("plain-keys", Context.MODE_PRIVATE))
}

/** Draws the real screens to PNG files in SSHPAL_SHOTS, with the lab server behind the terminal. Example data only. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w384dp-h832dp-night-xhdpi")
class ShotTest {

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val lab = System.getenv("SSHPAL_LAB").orEmpty()
    private val out = System.getenv("SSHPAL_SHOTS").orEmpty()
    private val port = System.getenv("SSHPAL_LAB_PORT")?.toIntOrNull() ?: 2299
    private val app get() = ApplicationProvider.getApplicationContext<TestApp>()

    @Before fun setUp() {
        assumeTrue(lab.isNotEmpty() && out.isNotEmpty())
        lab("stop")
        lab("start")
    }

    private var season = Season.None

    private fun lab(action: String) = ProcessBuilder("bash", "../tools/lab-sshd.sh", action, lab, "$port").inheritIO().start().waitFor()

    private fun tmux(vararg args: String) = ProcessBuilder("tmux", "-u", *args).apply {
        environment()["TMUX_TMPDIR"] = "$lab/tmux"
        environment()["HOME"] = "$lab/home"
        environment()["SHELL"] = "/bin/bash"
        environment()["LANG"] = "C.UTF-8"
        environment().remove("TMUX")
        directory(File("$lab/home"))
    }.start().waitFor()

    private fun shot(name: String) {
        if (rule.mainClock.autoAdvance) rule.waitForIdle()
        captureScreenRoboImage("$out/$name.png")
    }

    private fun until(what: String, seconds: Int = 20, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.mainClock.advanceTimeBy(50)
            if (condition()) return
            Thread.sleep(30)
        }
        throw AssertionError("not in time: $what")
    }

    private fun settle(ms: Long = 900) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.mainClock.advanceTimeBy(50)
            Thread.sleep(20)
        }
    }

    private fun show(nav: Navigator) = rule.activity.runOnUiThread { rule.activity.setContent { SshPalTheme(season) { AppRoot(app, nav) } } }

    private fun seed(): Long = runBlocking {
        val id = app.repository.save(WorkspaceEntity(name = "Studio box", host = "127.0.0.1", port = Door.onTheWayTo(port), username = System.getProperty("user.name")!!, defaultCwd = ""))
        app.repository.keys.savePrivateKey(id, File(lab, "client").readText(), null)
        app.repository.dao.saveCommand(SavedCommandEntity(workspaceId = id, label = "Free space", command = "df -h"))
        app.repository.dao.saveCommand(SavedCommandEntity(workspaceId = id, label = "Follow the web log", command = "tail -f /var/log/nginx/error.log"))
        id
    }

    private fun claude() {
        File(lab, "home/fake.sh").writeText(FAKE)
        tmux("new-session", "-d", "-s", "work", "-x", "150", "-y", "45", "bash $lab/home/fake.sh")
        tmux("new-window", "-d", "-t", "=work:", "bash $lab/home/fake.sh '⠂ Write the release notes'")
        tmux("new-window", "-d", "-t", "=work:")
        Thread.sleep(500)
    }

    private fun openTerminal(): Pair<Long, Navigator> {
        val id = seed()
        claude()
        app.settings.update { it.copy(fontSize = 12f) }
        val nav = Navigator().apply { show(Route.Terminal(id)) }
        show(nav)
        val c = app.connections.get(id)
        until("trust") { c.state.value is ConnState.AskTrust }
        return id to nav
    }

    @Test fun terminal() {
        val (id) = openTerminal()
        shot("01-trust")
        val c = app.connections.get(id)
        c.answerTrust(true)
        until("connected") { c.state.value == ConnState.Connected && c.windows.value.size == 3 }
        settle(1500)
        shot("02-terminal")
        rule.onNodeWithContentDescription("ctrl").performClick()
        rule.onNodeWithContentDescription("Write a message").performClick()
        rule.onNodeWithTag("composer").performTextInput("Prosím, oprav tu chybu s kódováním a pak pusť testy. Žádné jiné změny.")
        settle(500)
        shot("03-composer")
        rule.onNodeWithContentDescription("Write a message").performClick()
        rule.onNodeWithContentDescription("More").performClick()
        settle(500)
        shot("04-menu")
        rule.onNodeWithText("This window").performClick()
        settle(500)
        shot("09-window")
    }

    @Test fun terminalSheets() {
        val (id) = openTerminal()
        val c = app.connections.get(id)
        c.answerTrust(true)
        until("connected") { c.state.value == ConnState.Connected && c.windows.value.size == 3 }
        tmux("new-session", "-d", "-s", "desktop", "bash $lab/home/fake.sh '⠂ Prepare the client presentation'")
        tmux("new-window", "-d", "-t", "=desktop:")
        app.settings.pinSession(id, "work", null)
        rule.onNodeWithTag("title").performClick()
        settle(2500)
        shot("05-sessions")
        rule.activity.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
    }

    @Test fun startsAndJoins() {
        val id = seed()
        app.settings.rememberSession(id, "work", 1_000)
        app.settings.update { it.copy(fontSize = 12f) }
        show(Navigator().apply { show(Route.Terminal(id)) })
        val c = app.connections.get(id)
        until("trust") { c.state.value is ConnState.AskTrust }
        c.answerTrust(true)
        until("nothing runs") { c.state.value is ConnState.NoSession }
        settle()
        shot("50-no-session")
        claude()
        tmux("new-session", "-d", "-s", "desktop", "bash $lab/home/fake.sh '⠂ Prepare the client presentation'")
        c.checkNow()
        until("joined") { c.state.value == ConnState.Connected && c.windows.value.isNotEmpty() }
        c.switchSession("work")
        until("work") { c.session.value == "work" && c.windows.value.size == 3 }
        c.selectWindow(c.windows.value.last())
        settle()
        for (ch in "tmux attach") c.emulator.dispatchCharacter(0, ch.code)
        c.emulator.dispatchKey(0, org.connectbot.terminal.VTermKey.ENTER)
        until("explained") { runCatching { rule.onNodeWithTag("nested").assertExists() }.isSuccess }
        settle()
        shot("51-typed-tmux")
        rule.onNodeWithTag("new-session").performClick()
        settle()
        shot("52-new-session")
        rule.activity.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
    }

    @Test fun plusOffersOtherSessions() {
        val (id) = openTerminal()
        tmux("new-session", "-d", "-s", "desktop", "bash $lab/home/fake.sh '⠂ Prepare the client presentation'")
        val c = app.connections.get(id)
        c.answerTrust(true)
        until("connected") { c.state.value == ConnState.Connected && c.windows.value.isNotEmpty() }
        settle()
        rule.onNodeWithTag("new-window").performClick()
        settle(1500)
        shot("53-plus")
    }

    @Test @Config(qualifiers = "cs-rCZ-w384dp-h832dp-night-xhdpi") fun splitAndSelectCzech() {
        val (id) = openTerminal()
        val c = app.connections.get(id)
        c.answerTrust(true)
        until("connected") { c.state.value == ConnState.Connected && c.windows.value.size == 3 }
        settle()
        rule.onNodeWithTag("terminal").performTouchInput { longClick(androidx.compose.ui.geometry.Offset(150f, 350f), 900) }
        settle()
        shot("54-selected")
        rule.onNodeWithTag("copy-selection").performClick()
        settle(300)
        val clip = app.getSystemService(android.content.ClipboardManager::class.java).primaryClip!!
        assert(clip.getItemAt(0).text.isNotBlank() && clip.description.extras.getBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE)) { "copied: $clip" }
        c.split(c.windows.value.first { it.active }, beside = true)
        until("two") { c.panes.value.size == 2 }
        c.split(c.windows.value.first { it.active }, beside = false)
        until("three") { c.panes.value.size == 3 }
        settle()
        shot("55-split")
        val before = c.panes.value
        val border = cz.netbite.sshpal.term.bordersOf(before).first { it.upright }
        rule.onNodeWithTag("terminal").performTouchInput {
            val cell = width / c.emulator.dimensions.columns.toFloat()
            val x = (border.at + 0.5f) * cell + 14f
            down(androidx.compose.ui.geometry.Offset(x, 300f))
            for (i in 1..12) moveBy(androidx.compose.ui.geometry.Offset(cell, 0f))
        }
        settle(400)
        shot("56-pulling")
        rule.onNodeWithTag("terminal").performTouchInput { up() }
        until("wider") { c.panes.value.first().width >= before.first().width + 8 }
    }

    @Test fun chartsDark() = charts("dark")
    @Test @Config(qualifiers = "w384dp-h832dp-notnight-xhdpi") fun chartsLight() = charts("light")
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi", fontScale = 1.5f) fun chartsBigText() = charts("bigtext")
    @Test fun chartsChristmas() { season = Season.Christmas; rule.mainClock.autoAdvance = false; charts("christmas") }

    private fun charts(theme: String) {
        val m = machine(61, emptyList(), "active")
        val start = 1_766_650_000_000L
        val random = kotlin.random.Random(4)
        val history = (0 until 260).map { i ->
            val pause = if (i > 150) 3 * 3_600_000L else 0
            val busy = i in 90..118
            val cpu = (if (busy) 78 else 18) + random.nextInt(14)
            cz.netbite.sshpal.monitor.Sample(
                start + i * 6_000L + pause, i * 6_000L + pause, if (i == 151) null else cpu, 2.4, 52 + i / 20 + random.nextInt(3), 25, mapOf("/" to 61),
                if (busy) listOf(cz.netbite.sshpal.monitor.Used("mariadbd", cpu - 14.0), cz.netbite.sshpal.monitor.Used("php-fpm", 9.2), cz.netbite.sshpal.monitor.Used("claude", 1.8))
                else listOf(cz.netbite.sshpal.monitor.Used("claude", 9.4), cz.netbite.sshpal.monitor.Used("php-fpm", 4.1)),
                listOf(cz.netbite.sshpal.monitor.Used("mariadbd", 4_100_000.0), cz.netbite.sshpal.monitor.Used("claude", 610_000.0), cz.netbite.sshpal.monitor.Used("php-fpm: pool www", 180_000.0)), emptyList(),
            )
        }
        monitor("23-closed-$theme", MonitorState(m, history = history), listOf(), listOf("nginx", "mariadb", "php-fpm"))
        if (season != Season.None) return
        rule.onNodeWithTag("measure:cpu").performClick()
        settle(600)
        rule.onNodeWithTag("measure:memory").performClick()
        settle(600)
        rule.onAllNodesWithTag("chart")[0].performTouchInput { down(center); moveBy(androidx.compose.ui.geometry.Offset(-60f, 0f)); moveBy(androidx.compose.ui.geometry.Offset(-40f, 0f)); up() }
        settle(400)
        shot("24-chart-$theme")
    }

    @Test fun elsewhere() = elsewhere("dark")
    @Test @Config(qualifiers = "w384dp-h832dp-notnight-xhdpi") fun elsewhereLight() = elsewhere("light")
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi", fontScale = 1.5f) fun elsewhereBigText() = elsewhere("bigtext")

    private fun elsewhere(theme: String) {
        val id = seed()
        show(Navigator())
        val server = WorkspaceEntity(id, "Studio box", "studio.example.com", 22, "root", "", startCommand = "claude")
        val shop = cz.netbite.sshpal.term.TmuxPlace("/tmp/tmux-1000/default", 1000, "shop")
        fun session(name: String, used: Long, windows: Int) = cz.netbite.sshpal.term.TmuxSession("$1", name, 100_000 - used, "", 0, windows, "")
        val look = cz.netbite.sshpal.term.Look(
            "root", "/tmp/tmux-0/default", 100_000,
            listOf(cz.netbite.sshpal.term.Found(shop, listOf(session("work", 300, 4), session("deploy", 90_000, 1)), 20_000)),
            listOf(), listOf(cz.netbite.sshpal.term.Outside("claude", "/srv/shop")),
            listOf(cz.netbite.sshpal.term.Talk("/srv/shop", 97_000), cz.netbite.sshpal.term.Talk("/home/shop/projects/a-rather-long-name-of-a-folder/website", 20_000)),
        )
        fun draw(name: String, look: cz.netbite.sshpal.term.Look?) {
            rule.activity.runOnUiThread {
                rule.activity.setContent { SshPalTheme(season) { cz.netbite.sshpal.ui.NoSessionPanel(ConnState.NoSession(null, false), server, look) { _, _ -> } } }
            }
            settle(500)
            shot("$name-$theme")
        }
        draw("65-elsewhere", look)
        rule.activity.runOnUiThread {
            rule.activity.setContent { SshPalTheme(season) { cz.netbite.sshpal.ui.NoSessionPanel(ConnState.NoSession("work", false, choose = true), server, look.copy(outside = listOf(), talks = listOf(), places = listOf(cz.netbite.sshpal.term.Found(null, listOf(session("main", 600, 2)), 20_000)))) { _, _ -> } } }
        }
        settle(500)
        shot("67-choose-$theme")
        draw("66-nothing-anywhere", look.copy(places = listOf(), outside = listOf(), talks = listOf(), locked = listOf("deploy")))
    }

    @Test fun newDialogs() = dialogs("dark")
    @Test @Config(qualifiers = "w384dp-h832dp-notnight-xhdpi") fun newDialogsLight() = dialogs("light")

    private fun dialogs(theme: String) {
        val id = seed()
        show(Navigator())
        val server = WorkspaceEntity(id, "Studio box", "studio.example.com", 22, "root", "")
        fun draw(name: String, content: @androidx.compose.runtime.Composable () -> Unit) {
            rule.activity.runOnUiThread { rule.activity.setContent { SshPalTheme(season) { content() } } }
            settle(500)
            shot("$name-$theme")
        }
        draw("60-password") {
            cz.netbite.sshpal.ui.SecretDialog("root@studio.example.com", "The server does not know this phone's key, but it takes a password.\n\nThe password is not saved. The app remembers it until you disconnect.", "Connect", onDismiss = {}) {}
        }
        draw("61-new-password") { cz.netbite.sshpal.ui.NewPasswordDialog({}) {} }
        draw("62-silent") { cz.netbite.sshpal.ui.ConnectionProblem(ConnState.Failed(cz.netbite.sshpal.term.Failure.Silent, "timeout"), server, {}, {}, {}) }
        draw("63-privacy") { cz.netbite.sshpal.ui.ReadingScreen(cz.netbite.sshpal.ui.Reading.Privacy) {} }
        val nav = Navigator().apply { open(Route.Settings) }
        draw("64-settings") { AppRoot(app, nav) }
    }

    @Test fun scrolledAndLost() {
        val (id) = openTerminal()
        val c = app.connections.get(id)
        c.answerTrust(true)
        until("connected") { c.state.value == ConnState.Connected && c.windows.value.size == 3 }
        settle()
        rule.onNodeWithTag("terminal").performTouchInput { swipeDown(startY = top + 80f, endY = bottom - 40f, durationMillis = 300) }
        until("scrolled") { c.scrolled.value }
        settle()
        shot("06-scrolled")
        lab("down")
        until("lost") { c.state.value is ConnState.Reconnecting }
        settle(5000)
        shot("07-reconnecting")
    }

    @Test @Config(qualifiers = "w384dp-h832dp-notnight-xhdpi") fun manyWindowsLight() = manyWindows("light")
    @Test fun manyWindowsDark() = manyWindows("dark")

    private fun manyWindows(theme: String) {
        val (id) = openTerminal()
        for (t in listOf("⠂ Repair the nightly import", "✳ Review the invoices page")) tmux("new-window", "-d", "-t", "=work:", "bash $lab/home/fake.sh '$t'")
        val c = app.connections.get(id)
        c.answerTrust(true)
        until("connected") { c.state.value == ConnState.Connected && c.windows.value.size == 5 }
        until("busy") { c.windows.value.count { it.working } == 2 }
        tmux("select-pane", "-t", "=work:1", "-T", "✳ Write the release notes")
        until("finished") { runBlocking { c.refreshWindows() }; c.finished.value.size == 1 }
        settle()
        tmux("new-session", "-d", "-s", "desktop", "bash $lab/home/fake.sh '⠂ Prepare the client presentation'")
        tmux("new-window", "-d", "-t", "=desktop:")
        tmux("kill-window", "-t", "=work:4"); tmux("kill-window", "-t", "=work:3"); tmux("kill-window", "-t", "=work:2")
        app.settings.openTab(id, null, "desktop")
        until("sessions") { runBlocking { c.refreshWindows(); c.refreshOverview() }; c.sessionsSeen.value!!.sessions.size == 2 && c.windows.value.size == 2 }
        settle(400)
        shot("40-tabs-$theme")
        rule.onNodeWithTag("tab:desktop").performTouchInput { longClick() }
        settle(600)
        shot("42-session-menu-$theme")
        rule.activity.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
    }

    @Test @Config(qualifiers = "w832dp-h384dp-night-xhdpi") fun landscape() {
        val (id) = openTerminal()
        val c = app.connections.get(id)
        c.answerTrust(true)
        until("connected") { c.state.value == ConnState.Connected && c.windows.value.size == 3 }
        settle()
        shot("08-landscape")
    }

    @Test @Config(qualifiers = "w384dp-h832dp-notnight-xhdpi") fun listsLight() = lists("light")
    @Test fun listsDark() = lists("dark")

    private fun lists(theme: String) {
        val nav = Navigator()
        show(nav)
        settle(400)
        if (theme == "light") shot("10-empty-$theme")
        val id = seed()
        runBlocking { app.repository.save(WorkspaceEntity(name = "Client shop", host = "shop.example.com", username = "admin", defaultCwd = "/srv/shop")) }
        settle(400)
        shot("11-servers-$theme")
        nav.open(Route.EditServer(null)); settle(400)
        rule.onNodeWithText("Make a key").performClick(); settle(300)
        shot("12-edit-$theme"); nav.back()
        nav.open(Route.Settings); settle(400); shot("13-settings-$theme"); nav.back()
        nav.open(Route.AddCheck(id)); settle(400); shot("14-add-check-$theme")
        rule.onNodeWithText("CRM site").performClick(); settle(400); shot("15-template-$theme"); nav.back()
        nav.open(Route.EditCheck(id, null)); settle(400)
        rule.onNodeWithText("A number").performClick(); settle(300); shot("16-own-check-$theme")
    }

    @Test fun christmasHome() = festiveHome(Season.Christmas, "dark")
    @Test @Config(qualifiers = "w384dp-h832dp-notnight-xhdpi") fun christmasHomeLight() = festiveHome(Season.Christmas, "light")
    @Test fun newYearHome() = festiveHome(Season.NewYear, "dark")
    @Test @Config(qualifiers = "w832dp-h384dp-night-xhdpi") fun christmasSideways() = festiveHome(Season.Christmas, "sideways")

    private fun festiveHome(which: Season, name: String) {
        season = which
        val server = WorkspaceEntity(1, "Studio box", "studio.example.com", 22, "root", "")
        val servers = listOf(server, server.copy(id = 2, name = "Client shop", host = "shop.example.com"), server.copy(id = 3, name = "Backup", host = "backup.example.com"))
        rule.mainClock.autoAdvance = false
        rule.activity.runOnUiThread {
            rule.activity.setContent {
                SshPalTheme(season) { cz.netbite.sshpal.ui.ServersView(servers, mapOf(1L to ConnState.Connected, 3L to ConnState.Reconnecting(null, null, false)), {}, {}, {}, {}) }
            }
        }
        rule.mainClock.advanceTimeBy(1500)
        captureScreenRoboImage("$out/30-$which-home-$name.png")
    }

    @Test fun christmasLock() {
        season = Season.Christmas
        rule.mainClock.autoAdvance = false
        rule.activity.runOnUiThread { rule.activity.setContent { SshPalTheme(season) { cz.netbite.sshpal.ui.LockScreen {} } } }
        rule.mainClock.advanceTimeBy(1500)
        captureScreenRoboImage("$out/31-christmas-lock.png")
    }

    @Test fun christmasTerminal() {
        season = Season.Christmas
        val (id) = openTerminal()
        val c = app.connections.get(id)
        c.answerTrust(true)
        until("connected") { c.state.value == ConnState.Connected && c.windows.value.size == 3 }
        settle()
        shot("32-christmas-terminal")
    }

    @Test fun christmasMonitor() { season = Season.Christmas; rule.mainClock.autoAdvance = false; trouble("christmas") }

    private val none = object : MonitorActions {
        override fun type(command: String) = Unit
        override fun openTerminal(session: cz.netbite.sshpal.term.TmuxSession?) = Unit
        override fun checkNow() = Unit
        override fun addCheck() = Unit
        override fun editCheck(id: Long) = Unit
        override fun editServices() = Unit
    }

    private fun monitor(name: String, state: MonitorState, checks: List<CheckEntity>, services: List<String>) {
        rule.activity.runOnUiThread { rule.activity.setContent { SshPalTheme(season) { Page("Studio box", {}, "Running for 51 days") { p -> Box(Modifier.padding(p)) { MonitorView(state, checks, services, none) } } } } }
        settle(500)
        shot(name)
    }

    @Test fun monitorTroubleDark() = trouble("dark")
    @Test @Config(qualifiers = "w384dp-h832dp-notnight-xhdpi") fun monitorTroubleLight() = trouble("light")
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi", fontScale = 1.5f) fun monitorBigText() = trouble("bigtext")

    private fun check(id: Long, name: String) = CheckEntity(id, 1, name, "true", Reader.List.name)
    private fun site(backup: Row) = listOf(
        Row(Level.Fine, "Answers", "48 ms"), Row(Level.Info, "Release", "1.4.2 (0a1b2c3d)"),
        Row(Level.Fine, "Scheduler", "all 37 recurring hooks scheduled and none overdue"), backup, Row(Level.Fine, "Certificate", "62 days left"), Row(Level.Fine, "Fatals", "none in 24 h"),
    )

    private fun machine(disk: Int, failed: List<String>, php: String) = Machine(
        "server", Triple(2.4, 2.1, 1.9), 8, 10L to 20L, 32L * 1024 * 1024, 13L * 1024 * 1024, 4L * 1024 * 1024, 3L * 1024 * 1024, 51L * 86400,
        listOf(Disk("/", 387L * 1024 * 1024, 387L * 1024 * 1024 * disk / 100, disk)), failed,
        listOf(ServiceState("nginx", "active", "running"), ServiceState("mariadb", "active", "running"), ServiceState("php-fpm", php, if (php == "active") "running" else "dead")),
        listOf(Proc(812, "mysql", 22.0, 4_100_000, 900000, "/usr/sbin/mariadbd"), Proc(9120, "root", 14.0, 610_000, 7200, "claude"), Proc(77, "www", 3.0, 180_000, 8000, "php-fpm: pool www")),
        listOf(Proc(9120, "root", 14.0, 610_000, 7200, "claude"), Proc(9400, "root", 0.4, 540_000, 86000, "claude")), 31,
        cz.netbite.sshpal.monitor.Pressure(
            4.2, if (disk > 80) 34.0 else 1.3, if (disk > 80) 18.0 else 0.2, 0, 0, 0, 1,
            listOf(cz.netbite.sshpal.monitor.Swapped("mariadbd", if (disk > 80) 1_400_000 else 12_000), cz.netbite.sshpal.monitor.Swapped("node", 640_000)), 9, 0, if (disk > 80) 5200 else 0,
        ),
        cz.netbite.sshpal.monitor.Database(180_000, if (disk > 80) 1_400_000 else 12_000, "mariadb", 3, 21, 151, 1, 99.94),
    )

    private fun trouble(theme: String) {
        val now = android.os.SystemClock.elapsedRealtime()
        val orgs = (1..42).map { Row(if (it == 17) Level.Bad else Level.Fine, "org-$it.example.com", if (it == 17) "scheduler stopped 40 min ago" else "") }
        monitor(
            "20-monitor-trouble-$theme",
            MonitorState(
                machine(88, listOf("certbot.service"), "inactive"), sessions = listOf(TmuxSession("$0", "work", 0, "", 0, 4, "")),
                results = mapOf(
                    1L to CheckResult(site(Row(Level.Bad, "Backup", "61 h old")), now), 2L to CheckResult(site(Row(Level.Fine, "Backup", "5 h old")), now),
                    3L to CheckResult(orgs, now),
                ),
            ),
            listOf(check(1, "crm.example.com"), check(2, "app.example.com"), check(3, "Organizations")), listOf("nginx", "mariadb", "php-fpm"),
        )
        rule.onNodeWithTag("monitor").performTouchInput { swipeUp(durationMillis = 400) }
        settle(400)
        shot("21-monitor-below-$theme")
    }

    @Test fun monitorFine() {
        val now = android.os.SystemClock.elapsedRealtime()
        monitor(
            "22-monitor-fine",
            MonitorState(machine(61, emptyList(), "active"), sessions = listOf(TmuxSession("$0", "work", 0, "", 0, 4, "")), results = mapOf(1L to CheckResult(site(Row(Level.Fine, "Backup", "5 h old")), now), 2L to CheckResult(site(Row(Level.Fine, "Backup", "5 h old")), now))),
            listOf(check(1, "crm.example.com"), check(2, "app.example.com")), listOf("nginx", "mariadb", "php-fpm"),
        )
    }

    private companion object {
        /** Looks like a coding agent at work; no such program runs. */
        val FAKE = """
            title="${'$'}{1:-✳ Fix the import encoding}"
            printf '\033]2;%s\007' "${'$'}title"
            for i in ${'$'}(seq 1 40); do echo "  earlier line ${'$'}i"; done
            printf '\n\033[1m> \033[0mThe CSV import breaks on ž and ř. Find out why.\n\n'
            printf '\033[38;2;215;119;87m⏺\033[0m I will read the importer first.\n\n'
            printf '\033[32m⏺\033[0m \033[1mRead\033[0m(src/Import/CsvReader.php)\n  ⎿  Read 142 lines\n\n'
            printf '\033[32m⏺\033[0m \033[1mUpdate\033[0m(src/Import/CsvReader.php)\n  ⎿  Added 2 lines, removed 1 line\n'
            printf '     \033[48;2;60;20;24m 41 - ${'$'}row = utf8_encode(${'$'}line); \033[0m\n'
            printf '     \033[48;2;20;52;30m 41 + ${'$'}row = mb_convert_encoding( \033[0m\n'
            printf '     \033[48;2;20;52;30m 42 +   ${'$'}line, "UTF-8", ${'$'}from);   \033[0m\n\n'
            printf '\033[38;2;215;119;87m⏺\033[0m The file was read as Latin-1. Run the\n  tests now?\n\n'
            printf ' \033[34m❯ 1. Yes\033[0m\n   2. Yes, and do not ask again\n   3. No, tell me what to change\n\n'
            printf '\033[2m──────────────────────────────────────────\033[0m\n'
            sleep 600
        """.trimIndent()
    }
}
