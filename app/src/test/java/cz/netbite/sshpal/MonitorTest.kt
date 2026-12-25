package cz.netbite.sshpal

import android.app.Application
import cz.netbite.sshpal.monitor.Container
import cz.netbite.sshpal.monitor.ContainerReader
import cz.netbite.sshpal.monitor.Flows
import cz.netbite.sshpal.monitor.Health
import cz.netbite.sshpal.monitor.Level
import cz.netbite.sshpal.monitor.Machine
import cz.netbite.sshpal.monitor.MonitorState
import cz.netbite.sshpal.monitor.Refusal
import cz.netbite.sshpal.monitor.Sensor
import cz.netbite.sshpal.monitor.amount
import cz.netbite.sshpal.monitor.hottest
import cz.netbite.sshpal.monitor.problemsOf
import cz.netbite.sshpal.monitor.total
import cz.netbite.sshpal.ui.Scale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** The new parts of the monitor: their scripts run in the real shells of this machine, their answers are read as on a phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MonitorTest {
    private val work = File("build/monitor-test").absoluteFile
    private val bin = File(work, "bin")

    @Before fun standIn() {
        work.deleteRecursively()
        bin.mkdirs()
        File("../tools/stand-in-docker.py").copyTo(File(bin, "docker")).setExecutable(true)
    }

    private fun run(shell: List<String>, script: String, path: String = "$bin:/usr/bin:/bin"): String {
        val p = ProcessBuilder(shell).redirectErrorStream(true).apply { environment()["PATH"] = path; environment()["HOME"] = work.path; environment().remove("XDG_DATA_HOME") }.start()
        p.outputStream.use { it.write("{\n$script\n} </dev/null 2>&1\n".toByteArray()) }
        return p.inputStream.bufferedReader().readText()
    }

    private val shells = listOf(listOf("dash", "-s"), listOf("bash", "-s"), listOf("busybox", "sh", "-s"))

    /** Only the programs of BusyBox, and the stand-in with its Python. */
    private fun busyboxPath(): String {
        val box = File(work, "box").apply { mkdirs() }
        ProcessBuilder("busybox", "--install", "-s", box.path).start().waitFor()
        ProcessBuilder("ln", "-sf", "/usr/bin/python3", "$box/python3").start().waitFor()
        return "$bin:$box"
    }

    private fun mode(m: String) = File(bin, "stand-in").writeText(m)

    @Test fun readsContainersInEveryShell() {
        for ((shell, path) in shells.map { it to "$bin:/usr/bin:/bin" } + (listOf("busybox", "sh", "-s") to busyboxPath())) {
            val c = ContainerReader.parse(run(shell, ContainerReader.STATES, path))!!
            assertEquals("$shell", listOf("importer", "nightly-backup", "photos", "shop-db-1", "shop-web-1", "shop-worker-1"), c.all.map { it.name })
            val by = c.all.associateBy { it.name }
            assertEquals(listOf("shop", ""), listOf("shop-db-1", "photos").map { by[it]!!.project })
            assertEquals(listOf(Health.Good, Health.Bad, Health.None), listOf("shop-web-1", "photos", "importer").map { by[it]!!.health })
            assertTrue("${by["photos"]}", by["photos"]!!.seconds!! in 7195..7260)
            assertTrue("stopped since its end, not since its start", by["nightly-backup"]!!.seconds!! in 9 * 3600L - 5..9 * 3600L + 60)
            assertTrue(by["importer"]!!.outOfMemory)
            assertEquals(listOf("photos", "shop-worker-1"), c.all.filter { it.level == Level.Bad }.map { it.name })
        }
    }

    @Test fun readsWhatTheyUse() {
        val used = ContainerReader.parseUsage(run(shells[0], ContainerReader.USAGE), 8)
        assertEquals(3, used.size)
        val db = used["020202020202"]!!
        assertEquals("of the whole machine, not of one processor", 162.5 / 8, db.cpu, 0.001)
        assertEquals(1.352 * 1024 * 1024 * 1024, db.memory, 1.0)
        assertEquals(2.0 * 1024 * 1024 * 1024, db.limit!!, 1.0)
        assertEquals(listOf(2.4e6, 512e0, 0.0, null, null), listOf("2.4MB", "512B", "0B", "--", "").map(ContainerReader::bytes))
        assertEquals("a container that is just stopping", emptyMap<String, Any>(), ContainerReader.parseUsage("[\"0a0a0a0a0a0a\",\"--\",\"-- / --\"]", 1))
    }

    @Test fun saysWhyThereAreNoContainers() {
        fun refused(m: String): Refusal? { mode(m); return ContainerReader.parse(run(shells[0], ContainerReader.STATES))!!.refused["docker"] }
        assertEquals(listOf(Refusal.NotAllowed, Refusal.NotRunning, null), listOf("denied", "down", "empty").map(::refused))
        bin.deleteRecursively()
        // Only the programs of BusyBox: the machine of the test may have a Docker of its own.
        assertEquals("no engine, no section", emptyList<String>(), ContainerReader.parse(run(shells[2], ContainerReader.STATES, busyboxPath()))!!.engines)
    }

    @Test fun doesNotWakePodmanWhereNobodyUsesIt() {
        val asked = File(work, "asked")
        File(bin, "podman").apply { writeText("#!/bin/sh\necho x >> $asked\n"); setExecutable(true) }
        File(bin, "docker").writeText("#!/bin/sh\n# Emulate Docker CLI using podman.\nexec podman \"$@\"\n")
        assertEquals(emptyList<String>(), ContainerReader.parse(run(shells[0], ContainerReader.STATES))!!.engines)
        assertFalse(asked.exists())
        File(work, ".local/share/containers/storage").mkdirs()
        assertEquals("under its own name only", listOf("podman"), ContainerReader.parse(run(shells[0], ContainerReader.STATES))!!.engines)
        assertTrue(asked.exists())
    }

    @Test fun survivesUglyContainers() {
        val id = "ab".repeat(32)
        // Podman gives local times; the project's name holds a quote and a line break; the third was removed in between.
        val out = "## now\n1766650000\n4\n## podman\nps [\"$id\",\"we\\u202eird\\n; rm\",\"x\",\"Up 5 minutes (starting)\",\"\"]\nis [\"$id\",\"running\",\"2025-12-25T09:01:40.5+01:00\",\"0001-01-01T00:00:00Z\",0,false,2,\"a\\\"\\nb\"]\nps [\"${"cd".repeat(32)}\",\"gone\",\"y\",\"Exited (1) 3 days ago\",\"\"]\nps [broken\n"
        val c = ContainerReader.parse(out)!!
        assertEquals(listOf("gone", "weird; rm"), c.all.map { it.name })
        assertEquals("podman stop 'weird; rm'", c.all[1].command("stop"))
        assertEquals("a\"b", c.all[1].project)
        assertEquals(Health.Starting, c.all[1].health)
        assertEquals(1766650000L - 1766649700L, c.all[1].seconds)
        assertEquals("exited" to null, c.all[0].let { it.state to it.seconds })
        assertEquals("ok\n3/3\nend", ContainerReader.cleanLog("\u001b[32mok\u001b[0m\r\n1/3\r2/3\r3/3\n\u001b]0;title\u0007end\u0008\n"))
    }

    private fun container(restarts: Int, seconds: Long, state: String = "running") = Container("docker", "a", "a", "", "", state, Health.None, "", seconds, 0, false, restarts)

    @Test fun complainsOnlyWhenItRestartsAgainAndAgain() {
        assertEquals(listOf(Level.Bad, Level.Bad, Level.Fine, Level.Fine, Level.Fine), listOf(
            container(14, 2, "restarting"), container(3, 40), container(1, 40), container(14, 86_400), container(14, 30, "exited"),
        ).map { it.level })
    }

    private val net = listOf("hardware eth0", "route eth0", "if 1000 500 eth0", "if 900 400 docker0", "if 900 400 br-0a1b", "if 7 7 wg0")

    @Test fun countsTrafficOnce() {
        val flows = Flows.network(net)
        assertEquals(listOf("eth0"), flows.filter { it.counts }.map { it.name })
        assertEquals(1000L to 500L, flows.total()!!.let { it.inBytes to it.outBytes })
        assertEquals("inside a container the way out counts", listOf("eth0"), Flows.network(listOf("hardware", "route eth0", "if 5 5 eth0", "if 5 5 eth1")).filter { it.counts }.map { it.name })
        assertEquals("without a route what is not stacked", listOf("venet0"), Flows.network(listOf("hardware", "if 5 5 venet0", "if 5 5 docker0")).filter { it.counts }.map { it.name })
        assertEquals(null, Flows.network(emptyList()).total())
        val later = Flows.rates(flows, Flows.network(listOf("hardware eth0", "if 6000 1500 eth0", "if 100 1 docker0", "if 1 1 new0")), 5.0).associateBy { it.name }
        assertEquals(1000.0 to 200.0, later["eth0"]!!.let { it.inRate to it.outRate })
        assertEquals("a counter that began anew says nothing", null, later["docker0"]!!.inRate)
        assertEquals(null, later["new0"]!!.inRate)
    }

    @Test fun findsTheHottestThatCanBeBelieved() {
        // An Intel board: the zone doubles the chip, nothing hangs on AUXTIN, one sensor is broken.
        val s = Flows.sensors(listOf("27800 - acpitz", "61000 - x86_pkg_temp", "-273200 - thermal-fan-est", "61000 100000 coretemp|Package id 0", "58000 100000 coretemp|Core 0", "44850 84850 nvme|Composite", "39850 84850 nvme|Composite", "98000 - nct6798|AUXTIN0", "127000 - nct6798|AUXTIN1"))
        assertEquals(listOf("nct6798 AUXTIN0", "coretemp Package id 0", "coretemp Core 0", "nvme Composite", "nvme Composite 2", "acpitz"), s.map { it.name })
        val m = Machine.parse("## load\n1 1 1 1/1 1\n")!!.copy(sensors = s)
        assertEquals("coretemp Package id 0", m.hottest!!.name)
        val pi = Flows.sensors(listOf("48312 - cpu-thermal", "48800 110000 cpu_thermal|")).single()
        assertEquals("cpu_thermal", pi.name)
        assertEquals("one peak is silence", Level.Fine, pi.copy(celsius = 86.0, before = 70.0).level)
        assertEquals(Level.Bad, pi.copy(celsius = 86.0, before = 85.5).level)
        assertEquals("a processor built to run at 95", Level.Fine, Sensor("k10temp", "Tctl", 95.4, null, 95.3).level)
        assertEquals(Level.Warn, Sensor("nvme", "Composite", 81.0, 84.85, 82.0).level)
        assertEquals("nothing hangs on it", Level.Fine, Sensor("nct6798", "AUXTIN0", 120.0, null, 120.0).level)
        val hot = MonitorState(m.copy(sensors = listOf(Sensor("coretemp", "Core 0", 101.0, 100.0, 100.0))))
        assertEquals(listOf(Level.Bad), problemsOf(androidx.test.core.app.ApplicationProvider.getApplicationContext(), hot).map { it.level })
    }

    @Test fun readsFlowsInEveryShell() {
        for ((shell, path) in shells.map { it to "/usr/bin:/bin" } + (listOf("busybox", "sh", "-s") to busyboxPath())) {
            val out = run(shell, Machine.script(emptyList()), path)
            val m = Machine.parse(out)!!
            assertTrue("$shell $out", m.network.any { it.counts && it.inBytes > 0 && it.outBytes > 0 })
            assertFalse(m.network.any { it.name == "lo" })
            assertTrue(m.diskActivity.isNotEmpty() && m.diskActivity.none { it.name.startsWith("loop") || it.name.last().isDigit() && it.name.startsWith("sd") })
            assertFalse("no complaint of a shell in the answer", listOf("not found", "cannot open", "can't open", "o such file").any { it in out })
        }
    }

    @Test fun writesAmountsAndRoundAxes() {
        assertEquals(listOf("0 B", "999 B", "1.0 KB", "9.9 KB", "10 KB", "1.0 MB", "1.5 GB"), listOf(0.0, 999.0, 1000.0, 10_150.0, 10_239.0, 1_040_000.0, 1.5 * 1024 * 1024 * 1024).map(::amount))
        val s = Scale.amounts(::amount)
        fun marks(max: Double) = s.marks(listOf(0.0, max)).map(s.mark)
        assertEquals(listOf("0 B", "5.0 KB", "10 KB"), marks(300.0))
        assertEquals(listOf("0 B", "50 KB", "100 KB"), marks(70_000.0))
        assertEquals(listOf("0 B", "1.0 MB", "2.0 MB"), marks(1_030_000.0))
        assertEquals(listOf(40.0, 50.0, 60.0), Scale.Degrees.marks(listOf(47.0, 49.0)))
        assertEquals(listOf(0.0, 50.0, 100.0), Scale.Percent.marks(listOf(3.0)))
    }
}
