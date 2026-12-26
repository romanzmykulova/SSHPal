package cz.netbite.sshpal

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import cz.netbite.sshpal.data.WorkspaceEntity
import cz.netbite.sshpal.monitor.Found
import cz.netbite.sshpal.monitor.Machine
import cz.netbite.sshpal.monitor.Manager
import cz.netbite.sshpal.monitor.MonitorState
import cz.netbite.sshpal.monitor.Purpose
import cz.netbite.sshpal.monitor.ServiceState
import cz.netbite.sshpal.term.ConnState
import cz.netbite.sshpal.ui.AppRoot
import cz.netbite.sshpal.ui.MonitorActions
import cz.netbite.sshpal.ui.MonitorView
import cz.netbite.sshpal.ui.Navigator
import cz.netbite.sshpal.ui.Page
import cz.netbite.sshpal.ui.Route
import cz.netbite.sshpal.ui.theme.SshPalTheme
import kotlinx.coroutines.runBlocking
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

/** What the monitor finds by itself and what a person makes of it. Pictures show made-up services, never this machine's. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w384dp-h832dp-night-xhdpi")
class ServicesShotTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val lab = System.getenv("SSHPAL_LAB").orEmpty()
    private val out = System.getenv("SSHPAL_SHOTS").orEmpty()
    private val port = System.getenv("SSHPAL_LAB_PORT")?.toIntOrNull() ?: 2299
    private val app get() = ApplicationProvider.getApplicationContext<TestApp>()

    @Before fun setUp() = assumeTrue(lab.isNotEmpty() && out.isNotEmpty())

    private fun settle(ms: Long = 500) {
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
            settle(80)
            if (condition()) return
        }
        throw AssertionError("not in time: $what")
    }

    private fun shot(name: String) { settle(200); captureScreenRoboImage("$out/$name.png") }
    private fun there(tag: String) = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    private fun scrollTo(tag: String) = rule.onNodeWithTag("monitor").performScrollToNode(hasTestTag(tag))

    @Test fun suggestsOnceAndKeepsWhatWasDecided() {
        assumeTrue(File("/run/systemd/system").isDirectory)
        ProcessBuilder("bash", "../tools/lab-sshd.sh", "start", lab, "$port").inheritIO().start().waitFor()
        val id = runBlocking {
            app.repository.save(WorkspaceEntity(name = "Studio box", host = "127.0.0.1", port = port, username = System.getProperty("user.name")!!, defaultCwd = "")).also {
                app.repository.keys.savePrivateKey(it, File(lab, "client").readText(), null)
            }
        }
        val nav = Navigator()
        nav.show(Route.Monitor(id))
        rule.activity.runOnUiThread { rule.activity.setContent { SshPalTheme { AppRoot(app, nav) } } }
        val c = app.connections.get(id)
        until("trust") { c.state.value is ConnState.AskTrust }
        c.answerTrust(true)
        val monitor = app.monitors.get(id)
        fun chosen() = runBlocking { app.repository.byId(id)!!.serviceList }
        until("found with their states") { monitor.state.value.let { s -> s.suggested.size >= 2 && s.suggested.all { f -> s.machine!!.services.any { it.unit == f.unit } } } }
        val all = monitor.state.value.suggested.map { it.unit }
        assertEquals("nothing is watched unasked", emptyList<String>(), chosen())
        scrollTo("found-services")
        rule.onNodeWithTag("leave-out:${all.first()}").performClick()
        until("left out at once", 2) { !there("service:${all.first()}") }
        rule.onNodeWithTag("watch-all").performClick()
        until("watched") { chosen() == all.drop(1) }
        until("nothing left to suggest") { !there("found-services") }
        // One the person takes off the list later is not suggested again either.
        runBlocking { monitor.choose(chosen() - all[1]) }
        settle(6000)
        assertEquals(emptyList<Found>(), monitor.state.value.suggested)
        assertEquals(setOf(all[0], all[1]), app.settings.leftOut(id))
        runBlocking { monitor.choose(chosen() + all[0]) }
        assertEquals("chosen after all", setOf(all[1]), app.settings.leftOut(id))
        app.connections.forget(id)
        assertEquals("goes with the server", emptySet<String>(), app.settings.leftOut(id))
    }

    private val none = object : MonitorActions {
        override fun type(command: String) = Unit
        override fun openTerminal(session: cz.netbite.sshpal.term.TmuxSession?) = Unit
        override fun checkNow() = Unit
        override fun addCheck() = Unit
        override fun editCheck(id: Long) = Unit
        override fun editServices() = Unit
    }

    private fun show(name: String, state: MonitorState, services: List<String>, to: String?) {
        rule.activity.runOnUiThread { rule.activity.setContent { SshPalTheme { Page("Studio box", {}, "Running for 51 days") { p -> Box(Modifier.padding(p)) { MonitorView(state, emptyList(), services, none) } } } } }
        settle()
        if (to != null) scrollTo(to)
        shot(name)
    }

    private val machine = Machine.parse("## load\n0.4 0.3 0.2 1/200 1\n8\n## mem\nMemTotal: 8000000 kB\nMemAvailable: 5000000 kB\n## failed\n")!!

    @Test fun dark() = pictures("dark")
    @Test @Config(qualifiers = "w384dp-h832dp-notnight-xhdpi") fun light() = pictures("light")
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi", fontScale = 1.5f) fun bigText() = pictures("bigtext")

    private fun pictures(theme: String) {
        val states = listOf(
            ServiceState("nginx", "active", "running"), ServiceState("php8.3-fpm", "active", "running"), ServiceState("mariadb", "inactive", "dead"), ServiceState("shop-api", "activating", "auto-restart"),
            ServiceState("ssh", "active", "running"), ServiceState("shop-backup", "inactive", "dead", type = "oneshot", start = "static", onDemand = true), ServiceState("ufw", "active", "exited", type = "oneshot"),
        )
        val found = listOf(Purpose.Web, Purpose.Php, Purpose.Database, Purpose.NodeApp, Purpose.Ssh, Purpose.Backup, Purpose.Firewall).zip(states) { p, s -> Found(s.unit, p) }
        show("s1-found-$theme", MonitorState(machine.copy(services = states), suggested = found), emptyList(), "found-services")
        show("s2-watched-$theme", MonitorState(machine.copy(services = states)), states.map { it.unit }, "service:ufw")
        assertTrue(!there("found-services"))
        show("s3-top-$theme", MonitorState(machine.copy(services = states), suggested = found), emptyList(), null)
    }

    @Test fun saysWhenServicesCannotBeRead() {
        show("s4-neither", MonitorState(machine.copy(failedUnits = null, manager = Manager.None)), emptyList(), null)
        assertTrue(rule.onAllNodesWithTag("found-services").fetchSemanticsNodes().isEmpty())
    }
}
