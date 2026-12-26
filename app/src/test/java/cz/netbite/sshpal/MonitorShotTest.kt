package cz.netbite.sshpal

import android.os.Looper
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import cz.netbite.sshpal.data.WorkspaceEntity
import cz.netbite.sshpal.monitor.Container
import cz.netbite.sshpal.monitor.Containers
import cz.netbite.sshpal.monitor.Flow
import cz.netbite.sshpal.monitor.Health
import cz.netbite.sshpal.monitor.Machine
import cz.netbite.sshpal.monitor.MonitorState
import cz.netbite.sshpal.monitor.Refusal
import cz.netbite.sshpal.monitor.Sample
import cz.netbite.sshpal.monitor.Sensor
import cz.netbite.sshpal.monitor.Usage
import cz.netbite.sshpal.monitor.UsageSample
import cz.netbite.sshpal.monitor.Used
import cz.netbite.sshpal.term.ConnState
import cz.netbite.sshpal.ui.AppRoot
import cz.netbite.sshpal.ui.MonitorActions
import cz.netbite.sshpal.ui.MonitorView
import cz.netbite.sshpal.ui.Navigator
import cz.netbite.sshpal.ui.Page
import cz.netbite.sshpal.ui.Route
import cz.netbite.sshpal.ui.festive.Season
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

/** Containers, network, disks and temperature on the real screen: once over SSH with a stand-in docker, and as pictures of example data. */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class, qualifiers = "w384dp-h832dp-night-xhdpi")
class MonitorShotTest {

    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val lab = System.getenv("SSHPAL_LAB").orEmpty()
    private val out = System.getenv("SSHPAL_SHOTS").orEmpty()
    private val port = System.getenv("SSHPAL_LAB_PORT")?.toIntOrNull() ?: 2299
    private val app get() = ApplicationProvider.getApplicationContext<TestApp>()
    private val bin get() = File(lab, "bin")

    @Before fun setUp() {
        assumeTrue(lab.isNotEmpty() && out.isNotEmpty())
        lab("stop")
        lab("start")
        bin.deleteRecursively()
        bin.mkdirs()
        File("../tools/stand-in-docker.py").copyTo(File(bin, "docker")).setExecutable(true)
        File(lab, "home/.bashrc").appendText("PATH=$bin:\$PATH\n")
    }

    /** The other tests know nothing of a docker. */
    @After fun tearDown() { if (lab.isNotEmpty()) bin.deleteRecursively() }

    private fun lab(action: String) = ProcessBuilder("bash", "../tools/lab-sshd.sh", action, lab, "$port").inheritIO().start().waitFor()

    private fun tmux(vararg args: String): String {
        val p = ProcessBuilder("tmux", "-u", *args).redirectErrorStream(true).apply {
            environment()["TMUX_TMPDIR"] = "$lab/tmux"; environment()["HOME"] = "$lab/home"; environment()["SHELL"] = "/bin/bash"; environment()["LANG"] = "C.UTF-8"
            environment().remove("TMUX")
        }.start()
        return p.inputStream.bufferedReader().readText().also { p.waitFor() }
    }

    private fun settle(ms: Long = 700) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            rule.mainClock.advanceTimeBy(50)
            Thread.sleep(20)
        }
    }

    private fun until(what: String, seconds: Int = 25, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < end) {
            settle(80)
            if (condition()) return
        }
        shot("failed")
        throw AssertionError("not in time: $what")
    }

    private fun shot(name: String) {
        settle(200)
        captureScreenRoboImage("$out/$name.png")
    }

    private fun scrollTo(tag: String) = rule.onNodeWithTag("monitor").performScrollToNode(hasTestTag(tag))
    private fun there(tag: String) = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    @Test fun readsContainersOverSshAndOnlyTypes() {
        val id = runBlocking {
            app.repository.save(WorkspaceEntity(name = "Studio box", host = "127.0.0.1", port = Door.onTheWayTo(port), username = System.getProperty("user.name")!!, defaultCwd = "")).also {
                app.repository.keys.savePrivateKey(it, File(lab, "client").readText(), null)
            }
        }
        tmux("new-session", "-d", "-s", "work", "-x", "150", "-y", "45")
        val nav = Navigator().apply { show(Route.Terminal(id)) }
        rule.activity.runOnUiThread { rule.activity.setContent { SshPalTheme(Season.None) { AppRoot(app, nav) } } }
        val c = app.connections.get(id)
        until("trust") { c.state.value is ConnState.AskTrust }
        c.answerTrust(true)
        until("connected") { c.state.value == ConnState.Connected }
        rule.activity.runOnUiThread { nav.show(Route.Monitor(id)) }
        val monitor = app.monitors.get(id)
        until("containers") { monitor.state.value.containers?.all?.size == 6 }
        until("rates") { monitor.state.value.machine?.network?.any { it.inRate != null } == true && monitor.state.value.machine?.diskActivity?.any { it.inRate != null } == true }
        settle(2500)
        val asked = File(bin, "stats-asked")
        assertFalse("nobody looks at the containers yet", asked.exists())
        assertTrue("trouble with containers is on top without scrolling", rule.onNodeWithText("Restarts again and again: 14 times so far").fetchSemanticsNode().boundsInRoot.top > 0)
        scrollTo("container:shop-db-1")
        until("usage") { monitor.state.value.usage.isNotEmpty() }
        rule.onNodeWithTag("container:shop-db-1").performClick()
        settle()
        scrollTo("container-log")
        rule.onNodeWithTag("container-log").performClick()
        until("log") { there("log-lines") }
        rule.onNodeWithTag("monitor").performTouchInput { swipeUp(startY = height * 0.8f, endY = height * 0.4f, durationMillis = 400) }
        shot("60-live-container")
        // Away from the containers the engine is left alone.
        scrollTo("measure:cpu")
        settle(3500)
        val before = asked.length()
        settle(8000)
        assertEquals(before, asked.length())
        scrollTo("container:shop-db-1")
        settle()
        // What stands above grows with the server's services, so the row can lie at the lower edge.
        rule.onNodeWithText("Stop").performScrollTo().performClick()
        fun panes() = tmux("list-panes", "-a", "-F", "#{pane_id}").lines().filter { it.isNotBlank() }.map { tmux("capture-pane", "-p", "-t", it).trim() }
        until("typed") { panes().any { "docker stop shop-db-1" in it } }
        // A busy machine shows the text before the shell's prompt.
        until("it waits at the prompt") { panes().any { it.endsWith("docker stop shop-db-1") } }
        settle(600)
        assertTrue("typed, not run: ${panes()}", panes().any { it.endsWith("docker stop shop-db-1") } && panes().none { "not a docker command" in it || "not found" in it })
    }

    private fun container(name: String, project: String = "", state: String = "running", health: Health = Health.None, seconds: Long = 3 * 86400L, code: Int = 0, restarts: Int = 0, ports: String = "") =
        Container("docker", name.hashCode().toUInt().toString(16).padStart(12, '0').repeat(5), name, "example/$name:latest", ports, state, health, project, seconds, code, false, restarts)

    private fun example(): MonitorState {
        val all = listOf(
            container("importer", state = "exited", seconds = 2 * 86400L, code = 1), container("photos", health = Health.Bad, seconds = 7200, ports = "0.0.0.0:2283->2283/tcp"),
            container("shop-db-1", "shop", health = Health.Good), container("shop-web-1", "shop", health = Health.Good, ports = "0.0.0.0:8080->80/tcp, [::]:8080->80/tcp"),
            container("shop-worker-1", "shop", "restarting", seconds = 4, code = 1, restarts = 14),
        )
        val random = kotlin.random.Random(7)
        val now = SystemClock.elapsedRealtime()
        val start = 1_766_650_000_000L
        val history = (0 until 240).map { i ->
            val pause = if (i > 150) 3 * 3_600_000L else 0
            val backup = i in 90..118
            fun rate(base: Double) = base * (0.6 + random.nextDouble())
            val eth = Flow("eth0", 0, 0, true, rate(42_000.0), rate(if (backup) 9_400_000.0 else 310_000.0))
            Sample(
                start + i * 6_000L + pause, now + (i - 240) * 6_000L + pause, 20, 2.4, 52, 25, mapOf("/" to 61), listOf(Used("restic", 41.0), Used("postgres", 9.2)), emptyList(), emptyList(),
                listOf(eth, Flow("eth1", 0, 0, true, rate(2_000.0), rate(900.0))), listOf(Flow("nvme0n1", 0, 0, true, rate(if (backup) 60_000_000.0 else 12_000.0), rate(800_000.0))),
                if (backup) 66.0 + random.nextInt(4) else 47.0 + random.nextInt(4),
            )
        }
        val names = all.associate { it.id.take(12) to it.name }
        val usage = (0 until 60).map { i ->
            UsageSample(start + i * 7_000L, now - (60 - i) * 7_000L, names, all.filter { it.state == "running" }.associate {
                it.id.take(12) to if (it.name == "shop-db-1") Usage(12.0 + random.nextDouble(8.0), 1.35e9 + i * 1e6, 2.147e9) else Usage(random.nextDouble(1.4), 1.9e7 + random.nextInt(900_000), 3.3e10)
            })
        }
        val last = history.last()
        val machine = Machine.parse(File("src/test/resources/machine.txt").readText())!!.copy(
            cpuPercent = 21,
            network = listOf(last.network[0].copy(inBytes = 705_477_343_943, outBytes = 466_765_597_293), last.network[1].copy(inBytes = 9_000_000_000, outBytes = 41_000_000), Flow("docker0", 41_000_000_000, 9_000_000_000, false, 21_000.0, 160_000.0)),
            diskActivity = listOf(last.diskActivity[0].copy(inBytes = 9_919_372_000_000, outBytes = 8_978_890_000_000)),
            sensors = listOf(Sensor("coretemp", "Package id 0", 49.0, 100.0, 48.0), Sensor("coretemp", "Core 0", 47.0, 100.0, 47.0), Sensor("nvme", "Composite", 38.9, 84.8, 38.9), Sensor("acpitz", "", 27.8, null, 27.8)),
        )
        return MonitorState(machine, history = history, containers = Containers(all, engines = listOf("docker")), usage = usage)
    }

    private fun show(state: MonitorState) {
        val none = object : MonitorActions {
            override fun type(command: String) = Unit
            override fun openTerminal(session: cz.netbite.sshpal.term.TmuxSession?) = Unit
            override fun checkNow() = Unit
            override fun addCheck() = Unit
            override fun editCheck(id: Long) = Unit
            override fun editServices() = Unit
        }
        rule.activity.runOnUiThread { rule.activity.setContent { SshPalTheme(Season.None) { Page("Studio box", {}, "Running for 51 days") { p -> Box(Modifier.padding(p)) { MonitorView(state, emptyList(), listOf("nginx"), none) } } } } }
        settle()
    }

    private fun open(tag: String) { scrollTo(tag); rule.onNodeWithTag(tag).performClick(); settle() }

    private fun pictures(theme: String) {
        show(example())
        shot("61-problems-$theme")
        scrollTo("measure:temperature")
        shot("62-machine-$theme")
        open("measure:network")
        rule.onAllNodesWithTag("chart")[0].performTouchInput { down(center); moveBy(Offset(-60f, 0f)); moveBy(Offset(-40f, 0f)); up() }
        shot("63-network-$theme")
        rule.onNodeWithTag("monitor").performTouchInput { swipeUp(startY = height * 0.95f, endY = height * 0.1f, durationMillis = 1500) }
        shot("68-network-below-$theme")
        scrollTo("measure:network")
        open("measure:network")
        open("measure:temperature")
        scrollTo("measure:temperature")
        rule.onNodeWithTag("chart").performTouchInput { down(center); moveBy(Offset(-60f, 0f)); moveBy(Offset(-20f, 0f)); up() }
        shot("64-temperature-$theme")
        open("measure:temperature")
        scrollTo("container:importer")
        shot("65-containers-$theme")
        open("container:shop-db-1")
        val memory = "memory " + example().containers!!.all.first { it.name == "shop-db-1" }.id
        open("measure:$memory")
        shot("66-container-$theme")
        rule.onNodeWithTag("monitor").performTouchInput { swipeUp(startY = height * 0.95f, endY = height * 0.25f, durationMillis = 1500) }
        shot("69-container-below-$theme")
    }

    @Test fun picturesDark() = pictures("dark")
    @Test @Config(qualifiers = "w384dp-h832dp-notnight-xhdpi") fun picturesLight() = pictures("light")
    @Test @Config(qualifiers = "w360dp-h740dp-night-xhdpi", fontScale = 1.5f) fun picturesBigText() = pictures("bigtext")

    @Test fun saysWhyThereAreNoContainers() {
        show(MonitorState(example().machine, containers = Containers(emptyList(), mapOf("docker" to Refusal.NotAllowed), listOf("docker"))))
        scrollTo("containers")
        rule.onNodeWithTag("monitor").performTouchInput { swipeUp(durationMillis = 400) }
        rule.onNodeWithText("This user may not talk to Docker. Sign in as root or as a member of its group to see the containers.").assertExists()
        shot("67-not-allowed")
    }
}
