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

    private fun process(command: List<String>) = ProcessBuilder(command).redirectErrorStream(true).apply {
        environment().keys.removeAll(setOf("TMUX", "TMUX_PANE"))
        environment()["TMUX_TMPDIR"] = box.path
        environment()["HOME"] = box.path
        environment()["SHELL"] = "/bin/sh"
        environment()["TERM"] = "xterm-256color"
    }

    private val terminals = mutableListOf<Process>()

    /** Runs [command] in a terminal, as over SSH. Its input stays open: at the end of it the shell inside would end too. */
    private fun terminal(command: String) {
        terminals += process(shell.dropLast(2) + listOf("setsid", "script", "-qfc", command, "$box/typescript")).redirectOutput(File("/dev/null")).start()
    }

    private fun until(what: String, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!condition()) {
            if (System.currentTimeMillis() > end) throw AssertionError("not in time: $what")
            Thread.sleep(100)
        }
    }

    private fun run(script: String): Pair<Int, String> {
        val p = process(shell).start()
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
        terminals.forEach { it.destroy() }
        run("for s in \"\$TMUX_TMPDIR\"/tmux-*/* \"\$TMUX_TMPDIR\"/*.sock; do tmux -S \"\$s\" kill-server; done")
        box.deleteRecursively()
    }

    @Test fun findsEverySocketOfTheSameUser() {
        run("tmux -L second new-session -d -s work; tmux -S '$box/own.sock' new-session -d -s deep; tmux -S '$box/own.sock' new-window -t deep; sleep 0.5")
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
        assertEquals("a place", there.place, there.parseWindows(run(there.overviewScript()).second.lines().last().substringAfter('\t')).single().place)
        assertEquals(0, run(there.renameSession("work", "shop")).first)
        assertEquals("shop home", run("tmux -L second list-sessions -F '#{session_name}'; tmux list-sessions -F '#{session_name}'").second.replace('\n', ' '))
    }

    /** Whoever can swap the socket could have the login user run anything. */
    @Test fun leavesASocketAloneThatSomebodyElseCouldReplace() {
        run("mkdir -m 777 '$box/open'; tmux -S '$box/open/a' new-session -d -s open; mkdir -m 1777 '$box/sticky'; tmux -S '$box/sticky/b' new-session -d -s sticky; ln -s '$box/sticky/b' '$box/link'; sleep 0.5")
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
        val said = "me\troot\t0\nnow\t1000\nusual\t/tmp/tmux-0/default\nat\t/tmp/tmux-7/default\t7\tshop\n=$1\twork\t900\t\t0\t1\t\t500\n" +
            "=at\t/tmp/evil\t0\troot\n=$2;id\tbad\t900\t\t0\t1\t\t500\n=$3x\tcr\rat\t/tmp/evil\t0\t\r=$9\tevil\t900\t\t0\t1\t\t500\nat\t/tmp/tmux-0/default\t7\tshop\n=$1\tsquatted\t900\t\t0\t1\t\t500\nlocked\tdeploy\noutside\tclaude\t/srv/shop\ntalk\t990\t/srv/shop"
        val look = tmux.parseLook(said)!!
        assertEquals("the usual socket in another user's hands is that user's", listOf(TmuxPlace("/tmp/tmux-7/default", 7, "shop"), TmuxPlace("/tmp/tmux-0/default", 7, "shop")), look.places.map { it.place })
        assertEquals(listOf("work"), look.places.first().sessions.map { it.name })
        assertEquals(look.places.first().place, look.places.first().sessions.single().place)
        assertEquals(500L, look.places.first().since)
        assertTrue("only root is offered the tmux of others", tmux.parseLook(said.replace("root\t0", "demo\t5"))!!.places.isEmpty())
        assertEquals(listOf("deploy") to listOf(Outside("claude", "/srv/shop")), look.locked to look.outside)
        fun window(id: String) = "$id\t0\tn\t1\tt\t1\t0\tbash\t/\tbox\t0\t1\t0"
        assertEquals(listOf("@3"), tmux.parseWindows(listOf("@3", "@3;id", "@$(id)", "@", "@3 -x", "%3").joinToString("\n", transform = ::window)).map { it.id })
        assertEquals(listOf("%1"), tmux.parsePanes("%1\t0\t0\t9\t9\n%1;id\t0\t0\t9\t9").map { it.id })
        assertNull(tmux.parseLook("sh: not found"))
    }

    /** tmux expands `#(…)` in names and folders: whoever named a session or a folder could run a command. */
    @Test fun aNameIsOnlyAName() {
        val trap = "a#(touch $box/ran)#{host}#S"
        val folder = File(box, "f#(touch ran-in-folder)#b").apply { mkdirs() }
        val name = Tmux.sessionName(trap)
        val fresh = tmux.plan(tmux.parseProbe("tmux 3.6\n1\n"), name, null, null, folder.path) as AttachPlan.Tmux
        assertEquals(0 to "", run(fresh.prepare))
        val state = tmux.parseProbe(run(tmux.probeScript()).second)
        assertEquals(listOf(name), tmux.ownSessions(state).map { it.name })
        val join = tmux.plan(state, name, null, null, "") as AttachPlan.Tmux
        terminal(join.command)
        until("the phone is there") { "$name-phone-t" in run("tmux list-sessions -F '#{session_name}'").second.lines() }
        val (exit, said) = run(tmux.newWindow(name, folder.path, null, false, trap) + tmux.windowsScript(name))
        assertEquals(said, 0, exit)
        // A window that was made this moment still stands where tmux was started.
        until("both windows stand in the folder") { tmux.parseWindows(run(tmux.windowsScript(name)).second).map { it.path } == listOf(folder.path, folder.path) }
        val windows = tmux.parseWindows(said)
        assertEquals(trap, windows.last().name)
        run(tmux.renameWindow(windows.first().id, "$trap again"))
        assertEquals(0, run(tmux.renameSession(name, "$name-2")).first)
        run("sleep 0.5")
        assertEquals("$name-2", tmux.ownSessions(tmux.parseProbe(run(tmux.probeScript()).second)).single().name)
        assertEquals(listOf<String>(), box.walk().map { it.name }.filter { it.startsWith("ran") }.toList())
        assertFalse("nor where the app was started", File("ran-in-folder").exists())
    }

    /** That a socket belongs to the login user does not say that his tmux listens there. */
    @Test fun believesNoProgramThatNamesASocketOfSomethingElse() {
        run("tmux -S '$box/true.sock' new-session -d -s true; mkdir '$box/d'; sleep 0.5")
        val other = ProcessBuilder("python3", "-c", "import socket,sys,time; s=socket.socket(socket.AF_UNIX); s.bind(sys.argv[1]); s.listen(); time.sleep(60)", "$box/other.sock").start()
        run("for i in 1 2 3 4 5 6 7 8 9; do [ -S '$box/other.sock' ] && break; sleep 0.3; done")
        assertTrue(File(box, "other.sock").exists())
        val pid = run("tmux -S '$box/true.sock' display-message -p '#{pid}'").second
        val liars = listOf("$box/other.sock,$pid,0", "$box/other.sock,${ProcessHandle.current().pid()}x,0").map { ProcessBuilder("sleep", "30").apply { environment()["TMUX"] = it }.start() }
        try {
            assertEquals(listOf("$box/true.sock"), mine(look()).mapNotNull { it.place?.socket })
            assertFalse("it is not even asked", "$box/other.sock" in run(Elsewhere.script()).second)
        } finally {
            liars.forEach { it.destroy() }
            other.destroy()
        }
    }

    /** It ended between the look and the tap: joining must not make a new, empty one in its place. */
    @Test fun joiningNeverStartsATmux() {
        run("tmux new-session -d -s home; tmux -L second new-session -d -s work")
        for (there in listOf(tmux, tmux.at(TmuxPlace("$box/tmux-$uid/second", uid, null)))) {
            val state = there.parseProbe(run(there.probeScript()).second)
            val plan = there.plan(state, null, null, null, "") as AttachPlan.Tmux
            assertEquals("", plan.prepare.lines().last { it.isNotBlank() }.takeIf { "new-session" in it }.orEmpty())
            val name = there.place?.socket ?: "$box/tmux-$uid/default"
            run("tmux -S '$name' kill-server; sleep 0.3")
            // As after a crash: the socket is there and nobody listens.
            run("python3 -c \"import socket,sys; s=socket.socket(socket.AF_UNIX); s.bind(sys.argv[1])\" '$name'")
            terminal(plan.command)
            Thread.sleep(1500)
            assertFalse(name, run("tmux -S '$name' list-sessions").first == 0)
        }
    }

    /** The answer passes through a pipe of ours; its end and its exit code still count. */
    @Test fun commandsAtAPlaceAnswerAsUsual() {
        run("tmux -L second new-session -d -s work")
        val env = "${Tmux.ENV}\n${Elsewhere.prelude(TmuxPlace("$box/tmux-$uid/second", uid, null))}\n"
        assertEquals(0 to "work", run(env + "tmux list-sessions -F '#{session_name}'"))
        assertEquals(0 to "yes no", run(env + "tmux has-session -t =work && printf 'yes '; tmux has-session -t =none 2>/dev/null || printf no"))
        assertEquals(0 to "WORK", run(env + "tmux list-sessions -F '#{session_name}' | tr a-z A-Z"))
        assertEquals(0 to "[work]", run(env + "x=\$(tmux list-sessions -F '#{session_name}'); echo \"[\$x]\""))
        assertEquals("one that has no time limit", 0 to "work", run(env + "T=; tmux list-sessions -F '#{session_name}'"))
    }

    /** Ended, while others run: the server lives, so only the question before the join helps. */
    @Test fun joiningNeverMakesASession() {
        run("tmux new-session -d -s home; tmux new-session -d -s work")
        val plan = tmux.plan(tmux.parseProbe(run(tmux.probeScript()).second), "work", null, null, "") as AttachPlan.Tmux
        run("tmux kill-session -t =work")
        terminal(plan.command)
        Thread.sleep(1500)
        assertEquals("home", run("tmux list-sessions -F '#{session_name}'").second)
    }

    /** Whoever floods the machine must not be able to hide a tmux. */
    @Test fun manyLiarsHideNothing() {
        run("tmux -S '$box/true.sock' new-session -d -s true; sleep 0.5")
        val crowd = (1..450).map { ProcessBuilder("sleep", "60").apply { environment()["TMUX"] = "/x$it,1,0" }.start() }
        try {
            assertEquals(listOf("$box/true.sock"), mine(look()).mapNotNull { it.place?.socket })
        } finally {
            crowd.forEach { it.destroy() }
        }
    }

    @Test fun aHangingTmuxHoldsNothingUp() {
        run("tmux -L second new-session -d -s work; tmux -L stuck new-session -d -s never")
        val pid = run("tmux -L stuck display-message -p '#{pid}'").second
        run("kill -STOP $pid")
        try {
            val began = System.currentTimeMillis()
            assertEquals(listOf("work"), mine(look()).flatMap { it.sessions }.map { it.name })
            assertTrue("${System.currentTimeMillis() - began} ms", System.currentTimeMillis() - began < 15_000)
            val asked = System.currentTimeMillis()
            // Into a file: a tmux client hands its output over to the server, and a pipe would stay open with it.
            // The last line is needed: dash forgets the redirection of a subshell that ends a group.
            run("(\n${tmux.at(TmuxPlace("$box/tmux-$uid/stuck", uid, null)).probeScript()}\n) > '$box/said' 2>&1\n:")
            assertTrue("${System.currentTimeMillis() - asked} ms", System.currentTimeMillis() - asked < 18_000)
        } finally {
            run("kill -CONT $pid")
        }
    }

    @Test fun findsFoldersOfEarlierConversations() {
        val shop = File(box, "shop ž").apply { mkdirs() }
        val store = File(box, ".claude/projects/x").apply { mkdirs() }
        File(store, "a.jsonl").writeText("{\"type\":\"summary\"}\n{\"cwd\":\"${shop.path}\",\"message\":\"secret\"}\n")
        File(store, "b.jsonl").writeText("{\"cwd\":\"${shop.path}\"}\n")
        File(store, "gone.jsonl").writeText("{\"cwd\":\"$box/gone\"}\n")
        val odd = File(box, "x\nat\t/tmp/tmux-33/default\t33\troot").apply { mkdirs() }
        File(store, "odd.jsonl").writeText("{\"cwd\":\"${odd.path}\"}\n")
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
            terminal(plan.command)
            until("the phone is there") { there.parseWindows(run(there.windowsScript("work")).second).isNotEmpty() }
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
