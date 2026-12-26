package cz.netbite.sshpal

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import cz.netbite.sshpal.data.SavedCommandEntity
import cz.netbite.sshpal.data.WorkspaceEntity
import cz.netbite.sshpal.monitor.Machine
import cz.netbite.sshpal.monitor.MonitorState
import cz.netbite.sshpal.monitor.Sample
import cz.netbite.sshpal.monitor.Used
import cz.netbite.sshpal.term.ConnState
import cz.netbite.sshpal.term.Found
import cz.netbite.sshpal.term.Look
import cz.netbite.sshpal.term.Outside
import cz.netbite.sshpal.term.ServerConnection
import cz.netbite.sshpal.term.Talk
import cz.netbite.sshpal.term.TmuxPlace
import cz.netbite.sshpal.term.TmuxSession
import cz.netbite.sshpal.ui.AppRoot
import cz.netbite.sshpal.ui.MonitorActions
import cz.netbite.sshpal.ui.MonitorView
import cz.netbite.sshpal.ui.Navigator
import cz.netbite.sshpal.ui.NoSessionPanel
import cz.netbite.sshpal.ui.Page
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

/** Every menu and page with the same data on every kind of screen: dark, light, text twice as large, a phone on its side, a tablet. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w384dp-h832dp-night-xhdpi")
class LookShotTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val lab = System.getenv("SSHPAL_LAB").orEmpty()
    private val out = System.getenv("SSHPAL_SHOTS").orEmpty()
    private val port = System.getenv("SSHPAL_LAB_PORT")?.toIntOrNull() ?: 2299
    private val app get() = ApplicationProvider.getApplicationContext<TestApp>()
    private var season = Season.None

    @Before fun setUp() {
        assumeTrue(lab.isNotEmpty() && out.isNotEmpty())
        lab("stop")
        lab("start")
        // The database outlives a test, and its servers would fill the list.
        runBlocking { app.repository.observeAll().first().forEach { app.repository.delete(it) } }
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

    private fun until(what: String, seconds: Int = 40, condition: () -> Boolean) {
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

    private fun seed(): Long = runBlocking {
        val id = app.repository.save(WorkspaceEntity(name = "Studio box", host = "127.0.0.1", port = port, username = System.getProperty("user.name")!!, defaultCwd = "", startCommand = "claude"))
        app.repository.keys.savePrivateKey(id, File(lab, "client").readText(), null)
        for ((label, command) in listOf("Free space" to "df -h", "Follow the web log" to "tail -f /var/log/nginx/error.log", "Deploy the shop" to "cd ~/shop && ./deploy.sh")) {
            app.repository.dao.saveCommand(SavedCommandEntity(workspaceId = id, label = label, command = command))
        }
        id
    }

    /** Session `work` with two windows open on the phone, `desktop` beside it. */
    private fun connected(opened: List<String> = listOf("work", "desktop")): Pair<ServerConnection, () -> Unit> {
        val id = seed()
        for ((name, title) in listOf("work" to "✳ Fix the import encoding", "desktop" to "✳ Prepare the presentation")) {
            tmux("new-session", "-d", "-s", name, "-x", "150", "-y", "45", "printf '\\033]2;$title\\007'; printf '\\n  The import is repaired.\\n  All 48 tests pass.\\n'; sleep 600")
        }
        tmux("new-window", "-d", "-t", "=work:", "sleep 600")
        app.settings.update { it.copy(fontSize = 12f, batteryAsked = true) }
        app.settings.typingTipSeen = true
        app.settings.paneTipSeen = true
        opened.forEach { app.settings.openTab(id, null, it) }
        /** The terminal anew, with no sheet open. */
        val fresh = { draw {}; draw { AppRoot(app, Navigator().apply { show(Route.Terminal(id)) }) } }
        fresh()
        val c = app.connections.get(id)
        until("trust") { c.state.value is ConnState.AskTrust }
        c.answerTrust(true)
        until("any session") { c.state.value == ConnState.Connected && c.windows.value.isNotEmpty() }
        c.switchSession("work")
        until("connected") { c.state.value == ConnState.Connected && c.session.value == "work" && c.windows.value.size == 2 && c.sessionsSeen.value?.sessions?.size == 2 }
        settle()
        // The app went to the session used last first, and what was open keeps its tab.
        if ("desktop" !in opened) { app.settings.closeTab(id, null, "desktop"); fresh() }
        return c to fresh
    }

    @Test fun menusDark() = menus("dark")
    @Test @Config(qualifiers = "w384dp-h832dp-notnight-xhdpi") fun menusLight() = menus("light")
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi", fontScale = 2f) fun menusLarge() = menus("large")
    @Test @Config(qualifiers = "w832dp-h384dp-night-xhdpi") fun menusSideways() = menus("sideways")
    @Test @Config(qualifiers = "w800dp-h1280dp-night-hdpi") fun menusTablet() = menus("tablet")

    private fun menus(kind: String) {
        val (c, fresh) = connected()
        shot("terminal-$kind")
        rule.onNodeWithContentDescription("More").performClick(); settle(); shot("menu-$kind"); fresh()
        rule.onNodeWithTag("new-window").performClick(); settle(1200); shot("plus-$kind"); fresh()
        // The same with sessions that nobody opened here.
        app.settings.closeTab(c.serverId, null, "desktop"); fresh()
        rule.onNodeWithTag("new-window").performClick(); settle(1200); shot("plus-running-$kind")
        app.settings.openTab(c.serverId, null, "desktop"); fresh()
        rule.onNodeWithTag("title").performClick(); settle(2500); shot("sessions-$kind"); fresh()
        // Large text leaves it no room beside the open window.
        if (runCatching { rule.onNodeWithTag("tab:desktop").assertExists() }.isFailure) { rule.onNodeWithTag("window:0").performTouchInput { swipe(center, center - Offset(500f, 0f), 400) }; settle() }
        rule.onNodeWithTag("tab:desktop").performTouchInput { longClick() }; settle(); shot("session-$kind"); fresh()
        c.split(c.windows.value.first { it.active }, beside = true)
        until("two panes") { c.panes.value.size == 2 && c.windows.value.any { it.active && it.panes == 2 } }
        settle(); shot("split-$kind")
        rule.onNodeWithTag("window:0").performClick(); settle(); shot("window-$kind"); fresh()
    }

    private fun there(text: String) = runCatching { rule.onNodeWithText(text).assertExists() }.isSuccess

    @Test fun holdingPlusOnlyOffers() = holdingPlus("dark")
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi", fontScale = 2f) fun holdingPlusLarge() = holdingPlus("large")

    /** Until 1.6.1 a finger that rested on + started the server's program. */
    private fun holdingPlus(kind: String) {
        val (c) = connected()
        rule.onNodeWithTag("new-window").performTouchInput { longClick() }
        settle(2500)
        runBlocking { c.refreshWindows() }
        assertEquals("nothing starts by itself", 2, c.windows.value.size)
        shot("held-plus-$kind")
        assertTrue(there("Start claude"))
        rule.onNodeWithText("Empty shell").performClick()
        until("the offered shell") { runBlocking { c.refreshWindows() }; c.windows.value.size == 3 }
    }

    @Test fun commandsAreUnderPlusAndInTheMenu() = commands("dark")
    @Test @Config(qualifiers = "w384dp-h832dp-notnight-xhdpi") fun commandsLight() = commands("light")
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi", fontScale = 2f) fun commandsLarge() = commands("large")

    private fun commands(kind: String) {
        val (c, fresh) = connected()
        rule.onNodeWithContentDescription("More").performClick(); settle()
        rule.onNodeWithTag("commands").performScrollTo().performClick(); settle()
        shot("commands-$kind")
        rule.onNodeWithContentDescription("Edit Free space").performScrollTo().performClick(); settle()
        assertTrue(there("Saved command")); fresh()
        rule.onNodeWithTag("new-window").performClick(); settle(1200)
        rule.onNodeWithText("Free space").performScrollTo().performClick()
        until("a window for it") { runBlocking { c.refreshWindows() }; c.windows.value.size == 3 }
        until("typed") { c.emulator.text().trimEnd().endsWith("df -h") }
        settle(800)
        assertTrue("typed, not run", "Filesystem" !in c.emulator.text())
    }

    @Test fun pullingALineIsToldOnce() {
        val (c, fresh) = connected()
        app.settings.paneTipSeen = false
        val told = "Pull the line between two panes to resize them."
        settle(1500)
        assertFalse("nothing to pull yet", there(told))
        c.split(c.windows.value.first { it.active }, beside = true)
        until("told") { there(told) }
        shot("pane-tip")
        until("gone by itself", 30) { !there(told) }
        until("remembered") { app.settings.paneTipSeen }
        fresh(); settle(2500)
        assertFalse("told twice", there(told))
    }

    private fun has(tag: String) = runCatching { rule.onNodeWithTag(tag).assertExists() }.isSuccess

    @Test fun theListOfSessionsComesBackAfterAnAction() {
        connected()
        rule.onNodeWithTag("title").performClick(); settle(2500)
        rule.onNodeWithTag("session-menu:desktop").performClick(); settle()
        rule.onNodeWithTag("close-tab").performClick(); settle(1500)
        assertTrue("the list is back", has("session-menu:desktop"))
        assertFalse(has("tab:desktop"))
        shot("listed")
        rule.onNodeWithTag("session-menu:work").performClick(); settle()
        assertFalse("the only tab stays", has("close-tab"))
    }

    @Test fun aSessionWaitsUnderPlusUntilSomebodyOpensIt() {
        val (c, fresh) = connected(listOf("work"))
        settle(3500)
        assertFalse("no tab by itself", has("tab:desktop"))
        rule.onNodeWithTag("new-window").performClick(); settle(1500)
        rule.onNodeWithTag("join:desktop").performScrollTo().performClick()
        until("opened") { c.session.value == "desktop" && c.windows.value.size == 1 }
        until("the other one keeps its tab") { has("tab:work") }
        settle(); shot("opened-from-plus")
        fresh(); settle()
        assertTrue("still there after a new start of the screen", has("tab:work"))
        // Closing the open one goes to the other and ends nothing.
        rule.onNodeWithTag("title").performClick(); settle(2500)
        rule.onNodeWithTag("session-menu:desktop").performClick(); settle()
        rule.onNodeWithTag("close-tab").performClick()
        until("back at work") { c.session.value == "work" && c.windows.value.size == 2 }
        settle(3500)
        assertFalse("it does not come back by itself", has("tab:desktop"))
        assertTrue("it runs on", c.sessionsSeen.value!!.sessions.any { it.first.name == "desktop" })
    }

    /** As a screen reader says it: the mark itself is a part of the button. */
    private fun plusCalls() = runCatching { rule.onNodeWithContentDescription("New window. A session without a tab has finished.").assertExists() }.isSuccess

    @Test fun plusSaysThatSomethingBehindItNeedsThePerson() {
        val (c) = connected(listOf("work"))
        assertFalse(plusCalls())
        tmux("new-session", "-d", "-s", "bells", "sleep 1; printf '\\a'; sleep 600")
        until("the mark on plus") { runBlocking { c.refreshOverview() }; plusCalls() }
        shot("plus-waiting")
        app.settings.openTab(c.serverId, null, "bells")
        until("a tab shows it itself") { runBlocking { c.refreshOverview() }; has("tab:bells") && !plusCalls() }
    }

    @Test fun whoUpdatesKeepsTheTabsHeSaw() {
        val old = app.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE)
        old.edit().clear().putString("session:7", "work").putStringSet("hidden:7", setOf("spare")).commit()
        val settings = Settings(app)
        settings.sessionsSeen(7, null, listOf("work", "desktop", "spare"))
        assertEquals(setOf("work", "desktop"), settings.openTabs(7, null))
        settings.sessionsSeen(7, null, listOf("work", "desktop", "spare", "new"))
        assertEquals("a new one is no tab by itself any more", setOf("work", "desktop"), Settings(app).openTabs(7, null))
        settings.sessionsSeen(7, null, listOf("work"))
        assertEquals("what ended has none", setOf("work"), settings.openTabs(7, null))
        settings.sessionsSeen(8, null, listOf("a", "b"))
        assertEquals("a server never used before", emptySet<String>(), settings.openTabs(8, null))
        old.edit().clear().putString("session:7", "work").putBoolean("sessionTabs", false).commit()
        assertEquals("who had them switched off", emptySet<String>(), Settings(app).apply { sessionsSeen(7, null, listOf("work", "desktop")) }.openTabs(7, null))
        old.edit().clear().commit()
    }

    @Test fun pagesDark() = pages("dark")
    @Test @Config(qualifiers = "w384dp-h832dp-notnight-xhdpi") fun pagesLight() = pages("light")
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi", fontScale = 2f) fun pagesLarge() = pages("large")
    @Test @Config(qualifiers = "w832dp-h384dp-night-xhdpi") fun pagesSideways() = pages("sideways")
    @Test @Config(qualifiers = "w800dp-h1280dp-night-hdpi") fun pagesTablet() = pages("tablet")
    @Test fun pagesChristmas() { season = Season.Christmas; rule.mainClock.autoAdvance = false; pages("christmas") }

    private fun pages(kind: String) {
        val nav = Navigator()
        draw { AppRoot(app, nav) }
        shot("empty-$kind")
        val id = seed()
        runBlocking { app.repository.save(WorkspaceEntity(name = "Client shop", host = "shop.example.com", username = "admin", defaultCwd = "/srv/shop")) }
        app.settings.update { it.copy(batteryAsked = true) }
        settle(); shot("servers-$kind")
        nav.open(Route.Settings); settle(); shot("settings-$kind")
        if (season == Season.None) rule.onNodeWithTag("shortcuts-line").assertExists()
        nav.back()
        nav.open(Route.EditServer(id)); settle(); shot("server-$kind"); nav.back()
        val server = WorkspaceEntity(id, "Studio box", "studio.example.com", 22, "root", "", startCommand = "claude")
        fun session(name: String, used: Long, windows: Int) = TmuxSession("$1", name, 100_000 - used, "", 0, windows, "")
        val look = Look(
            "root", "/tmp/tmux-0/default", 100_000,
            listOf(Found(TmuxPlace("/tmp/tmux-1000/default", 1000, "shop"), listOf(session("work", 300, 4)), 20_000)),
            listOf(), listOf(Outside("claude", "/srv/shop")),
            listOf(Talk("/srv/shop", 97_000), Talk("/home/shop/projects/website", 60_000), Talk("/srv/api", 50_000), Talk("/srv/mail", 40_000), Talk("/root", 20_000)),
        )
        draw { NoSessionPanel(ConnState.NoSession(null, false), server, look) { _, _ -> } }
        shot("nosession-$kind")
        chart(kind)
    }

    private val none = object : MonitorActions {
        override fun type(command: String) = Unit
        override fun openTerminal(session: cz.netbite.sshpal.term.TmuxSession?) = Unit
        override fun checkNow() = Unit
        override fun addCheck() = Unit
        override fun editCheck(id: Long) = Unit
        override fun editServices() = Unit
    }

    private fun chart(kind: String) {
        val start = 1_766_650_000_000L
        val history = (0 until 60).map { Sample(start + it * 6_000L, it * 6_000L, 20 + it % 17, 2.4, 52, 25, mapOf("/" to 61), listOf(Used("claude", 9.4)), listOf(Used("claude", 610_000.0)), emptyList()) }
        val machine = Machine("server", Triple(2.4, 2.1, 1.9), 8, 10L to 20L, 32L * 1024 * 1024, 13L * 1024 * 1024, 0, 0, 51L * 86400, listOf(), listOf(), listOf(), listOf(), listOf(), 31)
        draw { Page("Studio box", {}, "Running for 51 days") { p -> Box(Modifier.padding(p)) { MonitorView(MonitorState(machine, history = history), listOf(), listOf(), none) } } }
        // Only as far as the row needs: the clock over the chart belongs into the picture.
        rule.onNodeWithTag("monitor").performScrollToNode(hasTestTag("measure:cpu")); settle()
        rule.onNodeWithTag("measure:cpu").performClick(); settle()
        if (kind == "sideways") { rule.onNodeWithTag("monitor").performTouchInput { swipe(Offset(centerX, height * 0.9f), Offset(centerX, height * 0.4f), 1500) }; settle() }
        rule.onNodeWithTag("chart").performTouchInput { down(center); moveBy(Offset(-60f, 0f)); moveBy(Offset(-20f, 0f)); up() }; settle()
        shot("chart-$kind")
    }

    /** The icon as a launcher draws it, small, in one colour and on light; beside it the one of the notifications. */
    @Test @Config(qualifiers = "w280dp-h440dp-night-xhdpi") fun icons() {
        val all = listOf("App" to R.drawable.ic_launcher_foreground, "Notification" to R.drawable.ic_notification)
        draw {
            Column(Modifier.fillMaxSize().background(Color(0xFF20262F)).padding(16.dp), Arrangement.spacedBy(18.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    for ((name, icon) in all) Column(Modifier.width(104.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
                        Text(name, color = Color.White)
                        // An adaptive icon shows the middle 72 of its 108 units.
                        @Composable fun face(size: Int, back: Color, front: Color, shape: Shape) = Box(Modifier.size(size.dp).clip(shape).background(back), Alignment.Center) {
                            Icon(painterResource(icon), null, Modifier.requiredSize((if (icon == R.drawable.ic_notification) size * 0.6f else size * 1.5f).dp), tint = front)
                        }
                        face(96, Color(0xFF0B0E13), Color.White, RoundedCornerShape(28.dp))
                        face(48, Color(0xFF0B0E13), Color(0xFF8FBEF7), CircleShape)
                        face(48, Color(0xFFD8E7FB), Color(0xFF0C2F5C), CircleShape)
                        face(24, Color(0xFF0B0E13), Color.White, RoundedCornerShape(0.dp))
                        face(24, Color.White, Color.Black, RoundedCornerShape(0.dp))
                    }
                }
                Text("96, 48, 48, 24 and 24 dp", color = Color.White)
            }
        }
        shot("icons")
    }
}
