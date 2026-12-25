package cz.netbite.sshpal

import android.app.Application
import cz.netbite.sshpal.data.CheckEntity
import cz.netbite.sshpal.monitor.Checks
import cz.netbite.sshpal.monitor.Level
import cz.netbite.sshpal.monitor.Reader
import cz.netbite.sshpal.ssh.ExecResult
import cz.netbite.sshpal.term.AttachPlan
import cz.netbite.sshpal.term.Tmux
import cz.netbite.sshpal.term.TmuxWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ReadingTest {

    private fun level(reader: Reader, output: String, exit: Int? = 0, warn: Double? = null, bad: Double? = null, expect: String = "", timedOut: Boolean = false) =
        Checks.read(CheckEntity(1, 1, "x", "c", reader.name, warn, bad, expect = expect), ExecResult(exit, output, timedOut)).first().level

    @Test fun readsAnswers() {
        assertEquals(listOf(Level.Fine, Level.Warn, Level.Bad), listOf(0, 1, 2).map { level(Reader.ExitCode, "", it) })
        assertEquals(listOf(Level.Fine, Level.Warn, Level.Bad), listOf("70 %", "85", "disk 97,5").map { level(Reader.Number, it, warn = 80.0, bad = 95.0) })
        assertEquals("fewer days left is worse", listOf(Level.Fine, Level.Warn, Level.Bad), listOf("60", "20", "3").map { level(Reader.Number, it, warn = 20.0, bad = 7.0) })
        assertEquals(Level.Unknown, level(Reader.Number, "no idea"))
        assertEquals(Level.Fine, level(Reader.Contains, "status: ok", expect = "ok"))
        assertEquals(Level.Bad, level(Reader.Contains, "", expect = "ok"))
        assertEquals(Level.Fine, level(Reader.Silent, ""))
        assertEquals(Level.Bad, level(Reader.Silent, "boom"))
        assertEquals("a command that failed silently answered nothing", Level.Unknown, level(Reader.Silent, "", 2))
        assertEquals("a missing command is not a verdict", Level.Unknown, level(Reader.ExitCode, "sh: x: not found", 127))
        assertEquals(Level.Unknown, level(Reader.Show, "", null, timedOut = true))
    }

    @Test fun knowsWhenToCelebrate() {
        fun on(d: String) = cz.netbite.sshpal.ui.festive.Festive.seasonOn(java.time.LocalDate.parse(d)).name
        assertEquals(listOf("None", "Christmas", "Christmas", "NewYear", "NewYear", "None"), listOf("2026-12-19", "2026-12-20", "2026-12-29", "2026-12-30", "2027-01-06", "2027-01-07").map(::on))
        assertEquals(listOf(2027, 2027), listOf("2026-12-31", "2027-01-01").map { cz.netbite.sshpal.ui.festive.Festive.newYear(java.time.LocalDate.parse(it)) })
    }

    @Test fun readsLists() {
        val rows = Checks.read(CheckEntity(1, 1, "orgs", "c", Reader.List.name), ExecResult(0, "ok\tone\t\nnoise\nbad\ttwo\tlate\twith tab"))
        assertEquals(listOf("one", "two"), rows.map { it.name })
        assertEquals("late with tab", rows[1].detail)
        assertEquals(Level.Unknown, Checks.read(CheckEntity(1, 1, "orgs", "c", Reader.List.name), ExecResult(0, "")).single().level)
    }

    @Test fun checksTravelBetweenPhones() {
        val checks = listOf(CheckEntity(5, 1, "A", "echo \"1\"\ndf", Reader.Number.name, 80.0, 95.0, "%", "", 120), CheckEntity(6, 1, "B", "true", Reader.List.name))
        assertEquals(checks.map { it.copy(id = 0, workspaceId = 9) }, Checks.import(Checks.export(checks), 9))
        assertEquals(null, Checks.import("hello", 9))
        assertEquals(null, Checks.import(Checks.export(checks).replace("\"List\"", "\"Nonsense\""), 9))
    }

    @Test fun keepsTheStretchesOfWatchingApart() {
        fun sample(at: Long) = cz.netbite.sshpal.monitor.Sample(at, at, 1, 0.0, 1, 0, emptyMap(), emptyList(), emptyList(), emptyList())
        val places = cz.netbite.sshpal.monitor.History.places(listOf(0L, 5_000, 10_000, 10_000 + 8 * 3_600_000L, 15_000 + 8 * 3_600_000L).map(::sample))
        assertEquals(0f, places.first())
        assertEquals(1f, places.last())
        assertTrue("a night away takes a narrow strip: $places", places[3] - places[2] < 0.06f)
        assertEquals("the rest is to scale", places[1] - places[0], places[4] - places[3], 0.001f)
    }

    @Test fun readsPanesIntoLines() {
        val panes = tmux.parsePanes("@1\t0\tx\n%0\t0\t0\t20\t30\n%2\t21\t0\t39\t15\n%3\t21\t16\t39\t14")
        assertEquals(listOf(cz.netbite.sshpal.term.PaneBorder(true, 20, 0, 29), cz.netbite.sshpal.term.PaneBorder(false, 15, 21, 59)), cz.netbite.sshpal.term.bordersOf(panes))
        val cell = androidx.compose.ui.geometry.Size(10f, 20f)
        fun near(x: Float, y: Float) = cz.netbite.sshpal.ui.borderNear(cz.netbite.sshpal.term.bordersOf(panes), androidx.compose.ui.geometry.Offset(x, y), cell, 40f, 25f)
        assertEquals(true, near(230f, 100f)?.upright)
        assertEquals(false, near(500f, 300f)?.upright)
        assertEquals("far from every line", null, near(100f, 100f))
        assertEquals("left of where the flat line begins", null, near(100f, 310f))
    }

    @Test fun hearsTmuxRefuseAlsoInANarrowPane() {
        assertTrue(Tmux.refusesNesting("tmux\r\nsessions should be nested with care, unset \$TMUX to force"))
        // As tmux 3.6 draws it into a pane 23 columns wide.
        assertTrue(Tmux.refusesNesting("tmux\u001b[2;26Hsessions should be nest\u001b[3;26Hed with care, unset \$TM\u001b[4;26HUX to force\u001b[5;26Hbash-5.3\$ "))
        assertFalse(Tmux.refusesNesting("echo sessions should be\r\nsessions should be\r\n"))
    }

    @Test fun namesSessionsNobodyNamed() {
        assertEquals(listOf("main", "shop", "my_site-2", "main-2"), listOf(Tmux.freeName("~", listOf()), Tmux.freeName("/srv/shop/", listOf()), Tmux.freeName("/srv/my.site", listOf("my_site")), Tmux.freeName("", listOf("main"))))
    }

    private val tmux = Tmux("t")
    private fun probe(version: String, vararg sessions: String) = tmux.parseProbe("tmux $version\n1000\n" + sessions.joinToString("\n"))

    @Test fun choosesHowToJoin() {
        val two = probe("3.6", "$0\told\t100\t\t0\t1\t", "$1\tnew\t200\t\t1\t2\t")
        assertEquals("new", (tmux.plan(two, null, null, null, "") as AttachPlan.Tmux).session)
        assertEquals("work from the phone counts", "old", (tmux.plan(two, null, "old" to 300L, null, "") as AttachPlan.Tmux).session)
        assertEquals("newer work on the computer wins", "new", (tmux.plan(two, null, "old" to 150L, null, "") as AttachPlan.Tmux).session)
        assertTrue(tmux.plan(two, null, null, null, "").command.contains("keep-last"))
        assertFalse("unknown there, and fatal to the chain", tmux.plan(probe("3.2a", "$0\told\t100\t\t0\t1\t"), null, null, null, "").command.contains("destroy-unattached"))
        assertFalse(tmux.plan(probe("3.0", "$0\told\t100\t\t0\t1\t"), null, null, null, "").command.contains("-T RGB"))
        assertTrue(tmux.plan(tmux.parseProbe("none"), null, null, null, "") is AttachPlan.PlainShell)
    }

    @Test fun namesWindowsAsAPersonWould() {
        fun window(name: String, auto: Boolean, title: String, command: String) = TmuxWindow("@1", 0, name, auto, title, true, false, command, "/", "box")
        assertEquals("deploy", window("deploy", false, "✳ Fix it", "claude").label)
        assertEquals("Fix it", window("claude", true, "✳ Fix it", "claude").label)
        assertEquals("Fix it", window("claude", true, "⠂ Fix it", "claude").label)
        assertTrue(window("claude", true, "⠂ Fix it", "claude").working)
        assertFalse(window("claude", true, "✳ Fix it", "claude").working)
        assertEquals("/", window("bash", true, "box", "bash").label)
        assertEquals("shop", window("bash", true, "box", "bash").copy(path = "/srv/shop").label)
    }
}
