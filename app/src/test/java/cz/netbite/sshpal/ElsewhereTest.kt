package cz.netbite.sshpal

import cz.netbite.sshpal.term.AttachPlan
import cz.netbite.sshpal.term.Elsewhere
import cz.netbite.sshpal.term.Look
import cz.netbite.sshpal.term.Outside
import cz.netbite.sshpal.term.Tmux
import cz.netbite.sshpal.term.TmuxPlace
import cz.netbite.sshpal.term.shellQuote
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/** Runs the real scripts with the real tmux of this machine, on sockets of its own. */
class ElsewhereTest {
    private val box: File = Files.createTempDirectory("sshpal-elsewhere").toFile()
    private val tmux = Tmux("t")
    private var shell = listOf("sh", "-s")

    private fun run(script: String): Pair<Int, String> {
        val p = ProcessBuilder(shell).redirectErrorStream(true).apply {
            environment().keys.removeAll(setOf("TMUX", "TMUX_PANE"))
            environment()["TMUX_TMPDIR"] = box.path
            environment()["HOME"] = box.path
            environment()["SHELL"] = "/bin/sh"
        }.start()
        p.outputStream.use { it.write("{\n$script\n} </dev/null 2>&1\n".toByteArray()) }
        val out = p.inputStream.bufferedReader().readText().trimEnd('\n')
        p.waitFor(20, TimeUnit.SECONDS)
        return p.exitValue() to out
    }

    private val uid by lazy { run("id -u").second.toInt() }
    private fun look(): Look = tmux.parseLook(run(Elsewhere.script()).second)!!
    private fun mine(look: Look) = look.places.filter { it.place?.socket?.startsWith(box.path) != false }

    @Before fun setUp() = assumeTrue(run("command -v tmux").first == 0)

    @After fun tearDown() {
        run("for s in \"\$TMUX_TMPDIR\"/tmux-*/* \"\$TMUX_TMPDIR\"/*.sock; do tmux -S \"\$s\" kill-server; done")
        box.deleteRecursively()
    }

    @Test fun findsEverySocketOfTheSameUser() {
        run("tmux -L second new-session -d -s work; tmux -S '$box/own.sock' new-session -d -s deep; tmux -S '$box/own.sock' new-window -t deep")
        val before = look()
        assertEquals("$box/tmux-$uid/default", before.socket)
        assertNull("the usual one does not run, and looking did not start it", before.at(null))
        assertEquals(mapOf("own.sock" to "deep", "second" to "work"), mine(before).associate { it.place!!.socket.substringAfterLast('/') to it.sessions.single().name })
        assertTrue("the login user himself", mine(before).all { it.place!!.user == null && it.place.uid == uid })
        assertEquals(2, before.places.first { it.sessions.single().name == "deep" }.sessions.single().windows)
        run("tmux new-session -d -s home")
        val after = look()
        assertEquals("home", after.at(null)!!.sessions.single().name)
        assertTrue(after.now - after.at(null)!!.since!! in 0..60)
    }

    @Test fun commandsReachTheChosenOneOnly() {
        run("tmux new-session -d -s home; tmux -L second new-session -d -s work")
        val there = tmux.at(TmuxPlace("$box/tmux-$uid/second", uid, null))
        assertEquals(listOf("work"), there.ownSessions(there.parseProbe(run(there.probeScript()).second)).map { it.name })
        assertEquals(listOf("home"), tmux.ownSessions(tmux.parseProbe(run(tmux.probeScript()).second)).map { it.name })
        val plan = there.plan(there.parseProbe(run(there.probeScript()).second), null, null, null, "") as AttachPlan.Tmux
        assertEquals("work", plan.session)
        assertEquals(0, run(there.renameSession("work", "shop")).first)
        assertEquals("shop home", run("tmux -L second list-sessions -F '#{session_name}'; tmux list-sessions -F '#{session_name}'").second.replace('\n', ' '))
    }

    /** Whoever can swap the socket could have the login user run anything. */
    @Test fun leavesASocketAloneThatSomebodyElseCouldReplace() {
        run("mkdir -m 777 '$box/open'; tmux -S '$box/open/a' new-session -d -s open; mkdir -m 1777 '$box/sticky'; tmux -S '$box/sticky/b' new-session -d -s sticky; ln -s '$box/sticky/b' '$box/link'")
        try {
            assertEquals(listOf("sticky"), mine(look()).flatMap { it.sessions }.map { it.name })
            for (bad in listOf("open/a", "link", "nothing")) {
                val (exit, said) = run(tmux.at(TmuxPlace("$box/$bad", uid, null)).probeScript())
                assertEquals(bad, 1 to "$box/$bad: this tmux is gone", exit to said)
            }
            assertEquals("only root becomes another user", 1, run(tmux.at(TmuxPlace("$box/sticky/b", uid, "shop")).probeScript()).first)
        } finally {
            run("tmux -S '$box/open/a' kill-server; tmux -S '$box/sticky/b' kill-server")
        }
    }

    /** The answer of another user's tmux is that user's to write. */
    @Test fun believesNothingButNamesAndNumbers() {
        val said = "me\troot\nnow\t1000\nusual\t/tmp/tmux-0/default\nat\t/tmp/tmux-7/default\t7\tshop\n=$1\twork\t900\t\t0\t1\t\t500\n" +
            "=at\t/tmp/evil\t0\troot\n=$2;id\tbad\t900\t\t0\t1\t\t500\nlocked\tdeploy\noutside\tclaude\t/srv/shop\ntalk\t990\t/srv/shop"
        val look = tmux.parseLook(said)!!
        assertEquals(listOf(TmuxPlace("/tmp/tmux-7/default", 7, "shop")), look.places.map { it.place })
        assertEquals(listOf("work"), look.places.single().sessions.map { it.name })
        assertEquals(500L, look.places.single().since)
        assertEquals(listOf("deploy") to listOf(Outside("claude", "/srv/shop")), look.locked to look.outside)
        fun window(id: String) = "$id\t0\tn\t1\tt\t1\t0\tbash\t/\tbox\t0\t1\t0"
        assertEquals(listOf("@3"), tmux.parseWindows(listOf("@3", "@3;id", "@$(id)", "@", "@3 -x", "%3").joinToString("\n", transform = ::window)).map { it.id })
        assertEquals(listOf("%1"), tmux.parsePanes("%1\t0\t0\t9\t9\n%1;id\t0\t0\t9\t9").map { it.id })
        assertNull(tmux.parseLook("sh: not found"))
    }

    @Test fun findsFoldersOfEarlierConversations() {
        val shop = File(box, "shop ž").apply { mkdirs() }
        val store = File(box, ".claude/projects/x").apply { mkdirs() }
        File(store, "a.jsonl").writeText("{\"type\":\"summary\"}\n{\"cwd\":\"${shop.path}\",\"message\":\"secret\"}\n")
        File(store, "b.jsonl").writeText("{\"cwd\":\"${shop.path}\"}\n")
        File(store, "gone.jsonl").writeText("{\"cwd\":\"$box/gone\"}\n")
        File(store, "agent-1.jsonl").writeText("{\"cwd\":\"$box\"}\n")
        val said = run(Elsewhere.script()).second
        assertEquals(listOf(shop.path), tmux.parseLook(said)!!.talks.map { it.folder })
        assertFalse("only the folder is read out", "secret" in said)
    }

    /** With a real root and a real other account. Only where sudo asks nothing and nothing can be harmed: SSHPAL_SUDO=1. */
    @Test fun aRealRootJoinsAsTheOther() {
        assumeTrue(System.getenv("SSHPAL_SUDO") == "1")
        run("sudo -n useradd -m -s /bin/bash shopper; sudo -n -u shopper env -i HOME=/home/shopper PATH=\"\$PATH\" tmux new-session -d -s work -x 90 -y 30")
        try {
            shell = listOf("sudo", "-n", "TOKEN=of-root", "TMUX_TMPDIR=$box/none", "sh", "-s")
            val found = look().places.firstOrNull { it.place?.user == "shopper" }
            assertNotNull("root finds it", found)
            assertEquals(listOf("work"), found!!.sessions.map { it.name })
            val there = tmux.at(found.place)
            val plan = there.plan(there.parseProbe(run(there.probeScript()).second), null, null, null, "") as AttachPlan.Tmux
            assertEquals("", run(plan.prepare).second)
            // A terminal of root's, as over SSH.
            run("(TERM=xterm-256color setsid script -qfc ${shellQuote(plan.command)} '$box/typescript' >/dev/null 2>&1 &) ; sleep 3")
            val (exit, said) = run(there.windowsScript("work"))
            assertEquals(said, 0, exit)
            assertEquals(1, there.parseWindows(said).size)
            val clients = run("for p in \$(pgrep -x 'tmux: client'); do ps -o user= -p \$p; tr '\\0' ' ' < /proc/\$p/environ; done").second
            assertTrue("a client runs: $clients", "shopper" in clients)
            assertFalse("and none of root's", clients.lines().any { it.trim() == "root" })
            assertFalse("nor its environment: $clients", "of-root" in clients)
        } finally {
            shell = listOf("sh", "-s")
            run("sudo -n pkill -KILL -u shopper; sleep 1; sudo -n userdel -r shopper")
        }
    }
}
