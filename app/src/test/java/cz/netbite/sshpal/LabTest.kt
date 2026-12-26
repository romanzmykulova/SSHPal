package cz.netbite.sshpal

import android.app.Application
import android.os.Looper
import cz.netbite.sshpal.data.WorkspaceEntity
import cz.netbite.sshpal.monitor.Checks
import cz.netbite.sshpal.monitor.Machine
import cz.netbite.sshpal.monitor.Reader
import cz.netbite.sshpal.monitor.Templates
import cz.netbite.sshpal.ssh.ConnectOutcome
import cz.netbite.sshpal.ssh.SshConnector
import cz.netbite.sshpal.term.ConnState
import cz.netbite.sshpal.term.ConnectionHost
import cz.netbite.sshpal.term.Failure
import cz.netbite.sshpal.term.ServerConnection
import cz.netbite.sshpal.term.Tmux
import cz.netbite.sshpal.term.TmuxPlace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import net.i2p.crypto.eddsa.EdDSASecurityProvider
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.connectbot.terminal.VTermKey
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.security.Security
import java.util.concurrent.TimeUnit

/**
 * The app's own connection against a real sshd and tmux: `tools/lab-sshd.sh start <folder>`, then run with
 * SSHPAL_LAB=<folder> and SSHPAL_HOST_JNI=<folder of the host-built terminal library>. Skipped otherwise.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LabTest {

    private val lab = System.getenv("SSHPAL_LAB").orEmpty()
    private val port = System.getenv("SSHPAL_LAB_PORT")?.toIntOrNull() ?: 2299
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val host = Host()
    private val open = mutableListOf<ServerConnection>()

    private inner class Host : ConnectionHost {
        var server = WorkspaceEntity(1, "lab", "127.0.0.1", port, System.getProperty("user.name")!!, "")
        var key = if (lab.isEmpty()) "" else File(lab, "client").readText()
        var online = true
        var last: Pair<String, Long>? = null
        var copied: String? = null
        override suspend fun server(id: Long) = server
        /** Outcomes given instead of a real connection, first one first. */
        val instead = ArrayDeque<(password: String?) -> ConnectOutcome?>()
        val passwords = mutableListOf<String?>()
        override suspend fun connect(server: WorkspaceEntity, password: String?, onUnknownHost: suspend (String) -> Boolean, onQuestion: suspend (String, Boolean) -> String?): ConnectOutcome {
            passwords += password
            return instead.removeFirstOrNull()?.invoke(password) ?: SshConnector().connect(server, key.ifEmpty { null }, null, onUnknownHost, password, onQuestion)
        }
        override suspend fun trustHostKey(id: Long, fingerprint: String) { server = server.copy(knownHostKeyFingerprint = fingerprint) }
        override fun isOnline() = online
        override fun lastSession(id: Long) = last
        override fun rememberSession(id: Long, name: String, at: Long) { last = name to at }
        override fun copyFromServer(text: String) { copied = text }
        var place: TmuxPlace? = null
        override fun lastPlace(id: Long) = place
        override fun rememberPlace(id: Long, place: TmuxPlace?) { this.place = place }
    }

    @Before fun setUp() {
        assumeTrue(lab.isNotEmpty())
        Security.addProvider(EdDSASecurityProvider())
        Security.removeProvider("BC")
        Security.insertProviderAt(BouncyCastleProvider(), 1)
        server("start")
        tmux("kill-server")
    }

    @After fun tearDown() {
        if (lab.isEmpty()) return
        open.forEach { it.disconnect() }
        Thread.sleep(300)
        tmux("kill-server")
    }

    private fun sh(vararg command: String): String {
        val p = ProcessBuilder(*command).redirectErrorStream(true).apply {
            environment()["TMUX_TMPDIR"] = "$lab/tmux"
            environment()["HOME"] = "$lab/home"
            environment()["SHELL"] = "/bin/bash"
            environment().remove("TMUX")
        }.start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor(10, TimeUnit.SECONDS)
        return out.trim()
    }

    private fun tmux(vararg args: String) = sh("tmux", "-u", *args)
    private fun server(action: String) = sh("bash", File("../tools/lab-sshd.sh").path, action, lab, port.toString())
    private fun sessions() = tmux("list-sessions", "-F", "#{session_name}").lines().filter { it.isNotBlank() }

    private fun until(what: String, seconds: Int = 15, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            Thread.sleep(40)
        }
        throw AssertionError("not in time: $what; state=${open.lastOrNull()?.state?.value}\n${screen()}")
    }

    private fun screen() = open.lastOrNull()?.emulator?.text().orEmpty()

    private fun connect(tag: String = "test", trust: Boolean = true, start: Boolean = true): ServerConnection {
        val c = ServerConnection(1, Tmux(tag), host, scope).also { open += it }
        c.connect()
        until("trust or connected") { c.state.value.let { it is ConnState.AskTrust || !(it is ConnState.Connecting || it is ConnState.Idle) } }
        if (c.state.value is ConnState.AskTrust) c.answerTrust(trust)
        until("decided") { c.state.value.let { it.hasLink || it is ConnState.Failed } }
        if (start && c.state.value is ConnState.NoSession) {
            c.newSession("main", "", place = null)
            until("started") { c.state.value == ConnState.Connected }
        }
        return c
    }

    private fun type(c: ServerConnection, text: String) = text.codePoints().forEach { c.emulator.dispatchCharacter(0, it) }

    @Test fun joinsTheMostRecentSessionAndLeavesNothingBehind() {
        tmux("new-session", "-d", "-s", "old", "-x", "180", "-y", "50")
        Thread.sleep(1100)
        tmux("new-session", "-d", "-s", "work", "-x", "180", "-y", "50")
        tmux("new-window", "-t", "=work:", "-n", "second")
        tmux("select-window", "-t", "=work:0")
        val c = connect()
        assertEquals("work", c.session.value)
        until("windows") { c.windows.value.size == 2 }
        c.selectWindow(c.windows.value[1])
        until("phone moved") { tmux("display-message", "-p", "-t", "=work-phone-test:", "#{window_index}") == "1" }
        assertEquals("the computer's window must not move", "0", tmux("display-message", "-p", "-t", "=work:", "#{window_index}"))
        assertEquals("on", tmux("show-options", "-v", "-A", "-t", "=work:", "status"))
        assertEquals("off", tmux("show-options", "-v", "-A", "-t", "=work-phone-test:", "status"))
        c.disconnect()
        until("phone session gone") { sessions() == listOf("old", "work") }
        assertEquals("2", tmux("display-message", "-p", "-t", "=work:", "#{session_windows}"))
    }

    @Test fun findsAndJoinsATmuxOnAnotherSocket() {
        val box = java.nio.file.Files.createTempDirectory("sshpal-other").toFile()
        val socket = "$box/o.sock"
        try {
            tmux("-S", socket, "new-session", "-d", "-s", "work", "-x", "90", "-y", "30")
            val c = connect(start = false)
            assertTrue("never joined unasked", c.state.value is ConnState.NoSession)
            until("found") { c.look.value?.places.orEmpty().any { it.place?.socket == socket } }
            val found = c.look.value!!.places.first { it.place?.socket == socket }
            c.switchSession("work", place = found.place)
            until("joined") { c.state.value == ConnState.Connected && c.session.value == "work" && c.windows.value.size == 1 }
            type(c, "echo at-\$((40+2))")
            c.emulator.dispatchKey(0, VTermKey.ENTER)
            until("typed there") { "at-42" in tmux("-S", socket, "capture-pane", "-p", "-t", "=work:") }
            assertEquals("the usual tmux was not started", "", sessions().filter { "no server" !in it && "error" !in it }.joinToString())
            server("cut")
            until("back at the same place") { c.state.value == ConnState.Connected && c.place == found.place && host.place == found.place }
            c.disconnect()
            c.connect()
            until("remembered") { c.state.value == ConnState.Connected && c.session.value == "work" && c.place == found.place }
            tmux("new-session", "-d", "-s", "home")
            c.switchSession("home", place = null)
            until("the usual one") { c.state.value == ConnState.Connected && c.session.value == "home" && c.place == null && host.place == null }
            c.switchSession("work", place = found.place)
            until("there again") { c.state.value == ConnState.Connected && c.session.value == "work" }
            until("its window") { c.windows.value.size == 1 && c.windows.value[0].place == found.place }
            val (window, session) = c.windows.value[0] to runBlocking { c.sessions() }.first.single()
            tmux("-S", socket, "kill-server")
            until("asks when that one ends") { c.state.value == ConnState.NoSession("work", restarted = false, choose = true) }
            assertEquals("nobody is put into another session", listOf("home"), sessions())
            type(c, "echo lost")
            c.emulator.dispatchKey(0, VTermKey.ENTER)
            until("offers the usual one") { c.look.value?.at(null)?.sessions?.map { it.name } == listOf("home") }
            // Questions that were on the screen when it ended: the ids mean the first window and session of the usual tmux now.
            c.closeWindow(window)
            c.endSession(session, listOf(session))
            c.renameSession(session, "mine")
            // A form that was open for the other tmux: its command was meant for that user, in that folder.
            c.newWindow("/tmp", "touch ${box.path}/ran-window", run = true, place = found.place)
            Thread.sleep(2500)
            assertEquals("nothing was made of the window", listOf("home"), sessions())
            c.newSession("late", "/tmp", "touch ${box.path}/ran-session", run = true, place = found.place)
            Thread.sleep(2500)
            assertEquals("nothing was made of it", listOf("home"), sessions())
            assertEquals("and nothing ran", listOf<String>(), box.list()!!.filter { it.startsWith("ran") })
            assertEquals("nor will it be joined by itself", null, host.place)
            c.switchSession("work", place = found.place)
            Thread.sleep(1500)
            c.switchSession("nothing", place = null)
            until("a tap on what is gone makes nothing") { c.state.value == ConnState.NoSession("nothing", restarted = false, choose = true) }
            server("cut")
            Thread.sleep(2500)
            until("still asks after a drop") { c.state.value == ConnState.NoSession("nothing", restarted = false, choose = true) }
            assertEquals(listOf("home"), sessions())
            c.switchSession("home", place = null)
            until("chosen") { c.state.value == ConnState.Connected && c.session.value == "home" }
            tmux("-S", socket, "new-session", "-d", "-s", "frozen")
            val pid = tmux("-S", socket, "display-message", "-p", "#{pid}")
            sh("kill", "-STOP", pid)
            try {
                c.switchSession("frozen", place = found.place)
                until("a tmux that does not answer holds nobody", 20) { c.state.value == ConnState.NoSession("frozen", restarted = false, choose = true) }
                // The other way round: a tap on a tmux that keeps quiet, and then a start of one's own.
                c.switchSession("frozen", place = found.place)
                Thread.sleep(700)
                assertEquals("the screen still shows the usual one", null, c.place)
                c.newWindow("/tmp", "touch ${box.path}/ran-meanwhile", run = true, place = c.place)
                c.newSession("home", "/tmp", "echo own-\$((40+2))", run = true, place = null)
                until("made here, beside the old one", 20) { c.state.value == ConnState.Connected && c.session.value == "home-2" && c.place == null && "own-42" in screen() }
                assertFalse(File(box, "ran-meanwhile").exists())
                c.switchSession("home", place = null)
                until("and the old one still works") { c.state.value == ConnState.Connected && c.session.value == "home" }
                tmux("kill-session", "-t", "=home-2")
            } finally {
                sh("kill", "-CONT", pid)
            }
            assertFalse("typed while nothing was open", "lost" in tmux("capture-pane", "-p", "-t", "=home:"))
        } finally {
            tmux("-S", socket, "kill-server")
            box.deleteRecursively()
        }
    }

    /** The line goes down between a question and the terminal: that must reach the app as a lost line, not end it. */
    @Test fun aLineThatIsGoneIsLostAndNoCrash() = runBlocking<Unit> {
        val link = (host.connect(host.server, null, { true }, { _, _ -> null }) as ConnectOutcome.Success).link
        assertEquals("yes", link.exec("echo yes").output)
        link.close()
        val end = System.currentTimeMillis() + 5_000
        while (link.isOpen && System.currentTimeMillis() < end) Thread.sleep(50)
        for (use in listOf<suspend () -> Any?>({ link.exec("echo no") }, { link.openTerminal("true", 80, 24) }, { link.openSftp() })) {
            val thrown = runCatching { use() }.exceptionOrNull()
            assertTrue("$thrown", thrown is java.io.IOException)
        }
    }

    /** The line drops when the session is made and its command perhaps started already. */
    @Test fun whatWasStartedOnceIsNotStartedAgain() {
        val count = File(java.nio.file.Files.createTempDirectory("sshpal-once").toFile(), "count")
        val c = connect(start = false)
        c.newSession("once", "/tmp", "echo x >> ${count.path}", run = true, place = null)
        until("made") { "once" in sessions() }
        server("cut")
        until("joined", 30) { c.state.value == ConnState.Connected && c.session.value == "once" || (c.state.value as? ConnState.NoSession)?.choose == true }
        Thread.sleep(1500)
        assertEquals(listOf("once"), sessions().filter { "phone" !in it })
        assertTrue("${count.takeIf { it.exists() }?.readText()}", !count.exists() || count.readLines().size == 1)
        count.parentFile!!.deleteRecursively()
    }

    /** While the line was down somebody ended the open session; another one runs. */
    @Test fun aDropDoesNotLeadIntoAnotherSession() {
        tmux("new-session", "-d", "-s", "other")
        Thread.sleep(1100)
        tmux("new-session", "-d", "-s", "work")
        val c = connect()
        assertEquals("work", c.session.value)
        host.online = false
        server("down")
        until("down") { c.state.value is ConnState.Reconnecting }
        tmux("kill-session", "-t", "=work")
        tmux("list-sessions", "-F", "#{session_name}").lines().filter { it.startsWith("work") }.forEach { tmux("kill-session", "-t", "=$it") }
        host.online = true
        server("start")
        c.checkNow()
        until("asks", 30) { c.state.value == ConnState.NoSession("work", restarted = false, choose = true) }
        assertEquals(listOf("other"), sessions())
    }

    @Test fun asksBeforeItStartsTmuxAndJoinsWhatAComputerStarts() {
        host.last = "work" to 1_000L
        val c = connect(start = false)
        assertEquals("the server started after 1970", ConnState.NoSession("work", restarted = true), c.state.value)
        assertEquals("nothing is made unasked", listOf<String>(), sessions().filter { "phone" in it || it == "main" })
        assertEquals("commands work without a session", 0, runBlocking { c.exec("true") }!!.exit)
        c.newSession("shop", "/tmp", "echo in-\$PWD-\$((40+2))", run = true, place = null)
        until("started there") { c.state.value == ConnState.Connected && screen().contains("in-/tmp-42") }
        assertEquals(listOf("shop", "shop-phone-test"), sessions())
        type(c, "exit")
        c.emulator.dispatchKey(0, VTermKey.ENTER)
        until("asks again when the last program ends") { c.state.value is ConnState.NoSession }
        tmux("new-session", "-d", "-s", "desk")
        c.checkNow()
        until("joined") { c.state.value == ConnState.Connected && c.session.value == "desk" }
    }

    @Test fun comesBackAlsoWhenItsWindowIsGone() {
        tmux("new-session", "-d", "-s", "work")
        tmux("new-window", "-t", "=work:")
        tmux("select-window", "-t", "=work:0")
        val c = connect()
        until("windows") { c.windows.value.size == 2 }
        c.selectWindow(c.windows.value[1])
        until("second") { c.windows.value.lastOrNull()?.active == true }
        server("down")
        until("reconnecting") { c.state.value is ConnState.Reconnecting }
        tmux("kill-window", "-t", "=work:1")
        server("start")
        c.checkNow()
        until("back in the window that is left") { c.state.value == ConnState.Connected && c.windows.value.size == 1 }
        assertEquals("work", c.session.value)
    }

    @Test fun aTapPicksThePaneWithoutClickingInItsProgram() {
        tmux("new-session", "-d", "-s", "work")
        val c = connect()
        until("listed") { c.windows.value.size == 1 }
        // A program that asks for the mouse and shows what it hears.
        type(c, "printf '\\033[?1000h\\033[?1006h'; cat -v")
        c.emulator.dispatchKey(0, VTermKey.ENTER)
        Thread.sleep(400)
        c.split(c.windows.value.single(), beside = true)
        until("two panes") { c.panes.value.size == 2 }
        val first = c.panes.value.first()
        c.click(3, 5)
        until("picked") { tmux("display-message", "-p", "-t", "=work:", "#{pane_id}") == first.id }
        Thread.sleep(1_200)
        assertFalse("no click reached it", tmux("capture-pane", "-p", "-t", first.id).contains("[<0;"))
    }

    @Test fun asksForThePasswordOnceAndForgetsItAtTheEnd() {
        tmux("new-session", "-d", "-s", "work")
        host.server = host.server.copy(knownHostKeyFingerprint = sh("ssh-keygen", "-lf", "$lab/host_ed25519.pub").split(' ')[1])
        host.instead += { ConnectOutcome.PasswordWanted(wrong = false, keyRefused = true) }
        host.instead += { ConnectOutcome.PasswordWanted(wrong = true, keyRefused = true) }
        val c = ServerConnection(1, Tmux("test"), host, scope).also { open += it }
        c.connect()
        until("asked") { c.state.value == ConnState.AskSecret(null, keyRefused = true) }
        c.answerSecret("first")
        until("asked again") { c.state.value == ConnState.AskSecret(null, wrong = true, keyRefused = true) }
        c.answerSecret("second")
        until("in") { c.state.value == ConnState.Connected }
        server("down")
        until("lost") { c.state.value is ConnState.Reconnecting }
        server("start")
        c.checkNow()
        until("back without a question") { c.state.value == ConnState.Connected }
        assertEquals(listOf(null, "first", "second"), host.passwords.take(3))
        assertTrue("${host.passwords}", host.passwords.drop(3).all { it == "second" })
        c.disconnect()
        host.passwords.clear()
        c.connect()
        until("in with the key") { c.state.value == ConnState.Connected }
        assertEquals("forgotten", listOf<String?>(null), host.passwords)
        c.disconnect()
        host.instead += { ConnectOutcome.PasswordWanted(wrong = false, keyRefused = false) }
        c.connect()
        until("asked") { c.state.value is ConnState.AskSecret }
        c.answerSecret(null)
        until("given up") { (c.state.value as? ConnState.Failed)?.why == Failure.NoPassword }
    }

    @Test fun leavesNoScrolledViewBehindOnTheComputer() {
        tmux("new-session", "-d", "-s", "work", "-x", "60", "-y", "20")
        tmux("new-window", "-d", "-t", "=work:")
        for (w in 0..1) tmux("send-keys", "-t", "=work:$w", "seq 1 300", "Enter")
        fun modes() = tmux("list-panes", "-s", "-t", "=work:", "-F", "#{pane_in_mode}").lines()
        val c = connect()
        until("windows") { c.windows.value.size == 2 }
        tmux("copy-mode", "-t", "=work:1")
        fun scroll() {
            c.wheel(up = true, column = 5, row = 5, times = 4)
            until("scrolled") { modes() == listOf("1", "1") }
            Thread.sleep(700)
        }
        scroll()
        c.selectWindow(c.windows.value[1])
        until("another window opened") { modes() == listOf("0", "1") }
        c.selectWindow(c.windows.value[0])
        Thread.sleep(400)
        runBlocking { c.refreshWindows() }
        scroll()
        c.outOfSight()
        Thread.sleep(700)
        assertEquals("nobody at the computer: the place is kept", listOf("1", "1"), modes())
        server("cut")
        until("the server tidied up, and only after the phone") { modes() == listOf("0", "1") }
        until("back") { c.state.value == ConnState.Connected && !c.scrolled.value }
        c.wheel(up = true, column = 5, row = 5, times = 4)
        until("scrolled again") { modes() == listOf("1", "1") }
        Thread.sleep(700)
        c.disconnect()
        until("left politely") { modes() == listOf("0", "1") }
    }

    @Test fun noticesTmuxTypedInsideTmux() {
        tmux("new-session", "-d", "-s", "work")
        val c = connect()
        var refused = 0
        val watch = scope.launch { c.nested.collect { refused++ } }
        until("prompt") { screen().contains("demo@server") }
        type(c, "echo sessions should be")
        c.emulator.dispatchKey(0, VTermKey.ENTER)
        Thread.sleep(700)
        assertEquals(0, refused)
        type(c, "tmux attach")
        c.emulator.dispatchKey(0, VTermKey.ENTER)
        until("noticed") { refused == 1 }
        Thread.sleep(3_200)
        c.emulator.resize(20, 60)
        Thread.sleep(700)
        assertEquals("a redraw of the same words is no new attempt", 1, refused)
        // Beside another pane the message breaks over several lines.
        c.emulator.resize(20, 48)
        c.split(c.windows.value.single(), beside = true)
        until("two panes") { c.panes.value.size == 2 }
        Thread.sleep(500)
        type(c, "tmux")
        c.emulator.dispatchKey(0, VTermKey.ENTER)
        until("noticed in a narrow pane") { refused == 2 }
        watch.cancel()
    }

    @Test fun pullsTheLineBetweenPanes() {
        tmux("new-session", "-d", "-s", "work")
        val c = connect()
        until("listed") { c.windows.value.size == 1 }
        c.split(c.windows.value.single(), beside = true)
        until("two panes") { c.panes.value.size == 2 }
        val line = cz.netbite.sshpal.term.bordersOf(c.panes.value).single()
        assertTrue(line.upright)
        fun pull(from: Int, to: Int, row: Int) {
            c.dragBorder(ServerConnection.Drag.Press, from, row)
            c.dragBorder(ServerConnection.Drag.Move, (from + to) / 2, row)
            c.dragBorder(ServerConnection.Drag.Move, to, row)
            c.dragBorder(ServerConnection.Drag.Release, to, row)
        }
        pull(line.at + 1, 11, 5)
        until("moved") { cz.netbite.sshpal.term.bordersOf(c.panes.value).single().at == 10 }
        assertEquals("10", tmux("list-panes", "-t", "=work:", "-F", "#{pane_width}").lines().first())
        c.split(c.windows.value.single(), beside = false)
        until("three panes") { c.panes.value.size == 3 }
        assertEquals("one upright line and one flat", setOf(true, false), cz.netbite.sshpal.term.bordersOf(c.panes.value).map { it.upright }.toSet())
        c.toggleZoom(c.windows.value.single())
        until("no lines while one pane fills the window") { c.panes.value.isEmpty() }
    }

    @Test fun makesNoSessionAfterALastOneWasStopped() {
        val c = connect()
        assertEquals("main", c.session.value)
        until("both") { sessions() == listOf("main", "main-phone-test") }
        c.disconnect()
        until("one stays") { sessions() == listOf("main") }
    }

    @Test fun typesCzechAndKeysAndPastes() {
        val c = connect()
        until("prompt") { screen().contains("demo@server") }
        type(c, "echo Příliš žluťoučký kůň")
        c.emulator.dispatchKey(0, VTermKey.ENTER)
        until("czech") { screen().lines().any { it.startsWith("Příliš žluťoučký kůň") } }
        type(c, "cat -v")
        c.emulator.dispatchKey(0, VTermKey.ENTER)
        Thread.sleep(300)
        c.emulator.dispatchCharacter(4, 'a'.code)
        c.emulator.dispatchKey(1, VTermKey.TAB)
        c.emulator.dispatchKey(0, VTermKey.UP)
        c.emulator.dispatchKey(0, VTermKey.ENTER)
        until("keys") { screen().contains(Regex("\\^A\\^\\[\\[Z\\^\\[[\\[O]A")) }
        c.emulator.dispatchCharacter(4, 'c'.code)
        // Only a shell that is back at its prompt says that it can tell pasted text from typed one.
        until("prompt again") { screen().trimEnd().endsWith("$") }
        Thread.sleep(300)
        c.paste("echo one\necho two")
        until("bracketed paste waits") { screen().contains("echo two") }
        Thread.sleep(300)
        assertFalse("a pasted line break must not run it", screen().lines().any { it.trim() == "one" })
        c.emulator.dispatchKey(0, VTermKey.ENTER)
        until("pasted ran") { screen().lines().any { it.trim() == "two" } }
    }

    @Test fun comesBackToTheSameWindowAfterADrop() {
        tmux("new-session", "-d", "-s", "work")
        tmux("new-window", "-t", "=work:")
        tmux("select-window", "-t", "=work:0")
        val c = connect()
        until("windows") { c.windows.value.size == 2 }
        c.selectWindow(c.windows.value[1])
        until("second") { c.windows.value.lastOrNull()?.active == true }
        type(c, "echo before-the-drop")
        c.emulator.dispatchKey(0, VTermKey.ENTER)
        until("typed") { screen().lines().any { it.trim() == "before-the-drop" } }
        // Something newer on the server must not pull the phone elsewhere.
        tmux("new-session", "-d", "-s", "newer")
        server("down")
        until("reconnecting") { c.state.value is ConnState.Reconnecting }
        assertTrue("the last screen stays", screen().contains("before-the-drop"))
        type(c, "LOST")
        Thread.sleep(2500)
        server("start")
        val began = System.currentTimeMillis()
        c.checkNow()
        until("back") { c.state.value == ConnState.Connected }
        println("reconnected in ${System.currentTimeMillis() - began} ms")
        assertEquals("work", c.session.value)
        until("same window") { tmux("display-message", "-p", "-t", "=work-phone-test:", "#{window_index}") == "1" }
        until("redrawn") { screen().contains("before-the-drop") }
        assertFalse("keys typed into a dead line are not replayed", screen().contains("LOST"))
    }

    @Test fun noticesASilentLineAndTakesItsPlace() {
        tmux("new-session", "-d", "-s", "work")
        val c = connect()
        type(c, "echo here")
        c.emulator.dispatchKey(0, VTermKey.ENTER)
        until("typed") { screen().lines().any { it.trim() == "here" } }
        server("freeze")
        c.checkNow()
        val began = System.currentTimeMillis()
        until("noticed") { c.state.value is ConnState.Reconnecting }
        until("back") { c.state.value == ConnState.Connected }
        println("silent line replaced in ${System.currentTimeMillis() - began} ms")
        assertEquals(listOf("work", "work-phone-test"), sessions())
        type(c, "echo again")
        c.emulator.dispatchKey(0, VTermKey.ENTER)
        until("works") { screen().lines().any { it.trim() == "again" } }
    }

    @Test fun survivesTheEndOfTheSessionItJoined() {
        tmux("new-session", "-d", "-s", "work")
        val c = connect()
        until("joined") { sessions().size == 2 }
        tmux("kill-session", "-t", "=work")
        Thread.sleep(300)
        assertEquals(ConnState.Connected, c.state.value)
        c.disconnect()
        until("alone") { tmux("list-sessions", "-F", "#{session_attached}") == "0" }
        val again = connect()
        assertEquals("work", again.session.value)
        until("renamed back") { sessions() == listOf("work", "work-phone-test") }
        assertEquals("on", tmux("show-options", "-v", "-A", "-t", "=work:", "status"))
    }

    @Test fun switchesCreatesRenamesAndEndsSessions() {
        tmux("new-session", "-d", "-s", "a")
        val c = connect()
        c.newSession("b", "", place = null)
        until("b made") { c.session.value == "b" && c.state.value == ConnState.Connected }
        until("a is alone") { sessions() == listOf("a", "b", "b-phone-test") }
        c.renameSession(runBlocking { c.sessions() }.first.first { it.name == "b" }, "beta x")
        until("renamed") { c.session.value == "beta x" }
        until("still works") { runBlocking { c.refreshWindows() }; c.windows.value.isNotEmpty() }
        assertEquals(listOf("a", "beta x", "beta x-phone-test"), sessions())
        val (own, all) = runBlocking { c.sessions() }
        assertEquals(setOf("a", "beta x"), own.map { it.name }.toSet())
        c.endSession(own.first { it.name == "beta x" }, all)
        until("ended") { c.state.value == ConnState.Ended }
        assertEquals(listOf("a"), sessions())
    }

    @Test fun splitsZoomsAndClosesOnlyTheNewestPane() {
        tmux("new-session", "-d", "-s", "work")
        val c = connect()
        fun w() = c.windows.value.single()
        fun panes() = tmux("list-panes", "-t", "=work:", "-F", "#{pane_id}").lines()
        until("listed") { c.windows.value.size == 1 }
        val first = panes().single()
        c.split(w(), beside = true)
        until("two") { w().panes == 2 }
        assertEquals("beside", "0", tmux("display-message", "-p", "-t", "=work:", "#{pane_top}"))
        val second = panes().first { it != first }
        c.split(w(), beside = false)
        until("three") { w().panes == 3 }
        c.click(2, 2)
        until("picked by touch") { tmux("display-message", "-p", "-t", "=work:", "#{pane_id}") == first }
        c.toggleZoom(w())
        until("zoomed") { w().zoomed }
        c.toggleZoom(w())
        until("all again") { !w().zoomed }
        c.closeLastSplit(w())
        until("newest gone") { w().panes == 2 }
        assertEquals(setOf(first, second), panes().toSet())
        c.closeLastSplit(w())
        until("one left") { w().panes == 1 }
        c.closeLastSplit(w())
        Thread.sleep(600)
        assertEquals("the only pane is never closed", listOf(first), panes())
    }

    @Test fun showsEverySessionAndJumpsToAnyWindow() {
        tmux("new-session", "-d", "-s", "desk", "-n", "mail")
        tmux("new-window", "-d", "-t", "=desk:", "-n", "build")
        tmux("new-session", "-d", "-s", "phone work")
        host.last = "phone work" to Long.MAX_VALUE
        val c = connect()
        assertEquals("the pinned one opens, whatever is newer", "phone work", c.session.value)
        val seen = runBlocking { c.overview() }!!
        assertEquals(setOf("desk", "phone work"), seen.sessions.map { it.first.name }.toSet())
        val (desk, windows) = seen.sessions.first { it.first.name == "desk" }
        assertEquals(listOf("mail", "build"), windows.map { it.label })
        c.switchSession(desk.name, windows[1])
        until("at that window") { c.session.value == "desk" && tmux("display-message", "-p", "-t", "=desk-phone-test:", "#{window_name}") == "build" }
        assertEquals("the computer's window stays", "mail", tmux("display-message", "-p", "-t", "=desk:", "#{window_name}"))
        assertEquals(listOf("desk", "desk-phone-test", "phone work"), sessions())
        until("listed") { c.windows.value.size == 2 }
        c.switchSession("desk", c.windows.value[0])
        until("moved inside") { tmux("display-message", "-p", "-t", "=desk-phone-test:", "#{window_name}") == "mail" }
    }

    @Test fun stopsTheOpenSessionAndMovesToAnother() {
        tmux("new-session", "-d", "-s", "keep")
        tmux("new-session", "-d", "-s", "rid")
        host.last = "rid" to Long.MAX_VALUE
        val c = connect()
        runBlocking { c.refreshOverview() }
        val seen = c.sessionsSeen.value!!
        val tabs = cz.netbite.sshpal.ui.tabsOf(listOf(), seen, "rid", setOf("keep"))
        assertEquals("the other one is a tab", listOf("keep"), tabs.map { (it as cz.netbite.sshpal.ui.Tab.Session).session.name })
        assertTrue("one that nobody opened is not", cz.netbite.sshpal.ui.tabsOf(listOf(), seen, "rid", emptySet()).isEmpty())
        c.endSession(seen.sessions.first { it.first.name == "rid" }.first, seen.all, "keep")
        until("moved and gone") { c.session.value == "keep" && sessions() == listOf("keep", "keep-phone-test") }
        assertEquals(ConnState.Connected, c.state.value)
        until("listed") { c.sessionsSeen.value!!.sessions.size == 1 }
        // The last one leaves nowhere to go.
        c.endSession(c.sessionsSeen.value!!.sessions.single().first, c.sessionsSeen.value!!.all)
        until("nothing left to join") { c.state.value == ConnState.NoSession("keep", restarted = false) }
        assertTrue(sessions().none { it == "keep" })
    }

    @Test fun saysWhichWindowFinishedBehindYourBack() {
        tmux("new-session", "-d", "-s", "work")
        tmux("new-window", "-d", "-t", "=work:")
        tmux("select-pane", "-t", "=work:1", "-T", "⠂ Fix it")
        val c = connect()
        fun refresh() = runBlocking { c.refreshWindows() }
        until("working") { refresh(); c.windows.value.getOrNull(1)?.working == true }
        assertTrue(c.finished.value.isEmpty())
        tmux("select-pane", "-t", "=work:1", "-T", "✳ Fix it")
        until("finished") { refresh(); c.finished.value == setOf(c.windows.value[1].id) }
        refresh()
        assertEquals("stays until looked at", 1, c.finished.value.size)
        c.selectWindow(c.windows.value[1])
        until("seen") { refresh(); c.finished.value.isEmpty() && c.windows.value[1].active }
    }

    @Test fun typesACommandWithoutRunningIt() {
        tmux("new-session", "-d", "-s", "work")
        val c = connect()
        c.newWindow("/tmp", "echo it's \$HOME\nrm x", place = null)
        until("typed") { screen().contains("echo it's \$HOME rm x") }
        Thread.sleep(500)
        assertFalse(screen().contains("it's $lab"))
        assertTrue(screen().contains("/tmp"))
        assertEquals("the computer stays", "0", tmux("display-message", "-p", "-t", "=work:", "#{window_index}"))
        c.newWindow("~", "echo started-\$((40+2))", run = true, place = null)
        until("ran") { screen().contains("started-42") }
    }

    @Test fun scrollsBackAndTypingReturnsToThePresent() {
        val c = connect()
        type(c, "seq 1 300")
        c.emulator.dispatchKey(0, VTermKey.ENTER)
        until("listed") { screen().contains("300") }
        c.wheel(up = true, column = 5, row = 5, times = 4)
        until("scrolled") { !screen().lines().any { it.trim() == "300" } }
        until("noticed") { c.scrolled.value }
        type(c, "echo quick")
        c.emulator.dispatchKey(0, VTermKey.ENTER)
        until("typed into the shell") { screen().lines().any { it.trim() == "quick" } }
        assertFalse(c.scrolled.value)
        assertTrue(runBlocking { c.history() }!!.lines().containsAll(listOf("1", "300", "quick")))
    }

    @Test fun drawsFullScreenProgramsAndFollowsTheSize() {
        val c = connect()
        type(c, "seq 1 500 | less")
        c.emulator.dispatchKey(0, VTermKey.ENTER)
        until("less") { screen().trimEnd().lines().last().startsWith(":") }
        c.emulator.resize(12, 60)
        until("resized") { tmux("display-message", "-p", "-t", "=main-phone-test:", "#{window_width}x#{window_height}") == "60x12" }
        Thread.sleep(300)
        until("settled") { screen().lines().first().trim().toIntOrNull() != null }
        val top = screen().lines().first().trim().toInt()
        c.emulator.dispatchKey(0, VTermKey.PAGEDOWN)
        until("next page") { screen().lines().first().trim() == "${top + 11}" }
        type(c, "q")
        until("prompt") { screen().trimEnd().endsWith("$") }
        type(c, "printf '\\033[38;2;10;200;30mTRUE\\033[0m\\n'; printf '\\033]52;c;aGVsbG8=\\a'; tput colors")
        c.emulator.dispatchKey(0, VTermKey.ENTER)
        until("color") { screen().contains("TRUE") }
    }

    @Test fun stopsHardWhenTheHostKeyChanges() {
        host.server = host.server.copy(knownHostKeyFingerprint = "SHA256:" + "A".repeat(43))
        val c = connect()
        val failed = c.state.value as ConnState.Failed
        assertEquals(Failure.HostKeyChanged, failed.why)
        assertTrue(failed.detail.startsWith("SHA256:"))
        assertEquals("nothing may reach the server", listOf<String>(), sessions().filter { it.contains("phone") })
        Thread.sleep(1500)
        assertTrue("no retry", c.state.value is ConnState.Failed)
    }

    @Test fun upgradesAFingerprintSavedByTheOldApp() {
        val md5 = sh("ssh-keygen", "-l", "-E", "md5", "-f", "$lab/host_ed25519.pub").split(' ')[1].removePrefix("MD5:")
        host.server = host.server.copy(knownHostKeyFingerprint = "SHA256:$md5")
        assertEquals(ConnState.Connected, connect().state.value)
        assertEquals(sh("ssh-keygen", "-lf", "$lab/host_ed25519.pub").split(' ')[1], host.server.knownHostKeyFingerprint)
    }

    @Test fun trustsAnotherKeyOfTheSameServer() {
        val rsa = sh("ssh-keygen", "-lf", "$lab/host_rsa.pub").split(' ')[1]
        host.server = host.server.copy(knownHostKeyFingerprint = rsa)
        assertEquals(ConnState.Connected, connect().state.value)
    }

    @Test fun refusalsAreFinalAndExplained() {
        val c = connect(trust = false)
        assertEquals(Failure.HostKeyRejected, (c.state.value as ConnState.Failed).why)
        assertEquals(null, host.server.knownHostKeyFingerprint)
        host.key = cz.netbite.sshpal.ssh.KeyPairGenerator.generateEd25519("x").privatePem
        assertEquals(Failure.KeyRefused, (connect().state.value as ConnState.Failed).why)
        host.key = "nonsense"
        assertEquals(Failure.BadKey, (connect().state.value as ConnState.Failed).why)
        host.key = File(lab, "client").readText()
        host.server = host.server.copy(port = 1)
        assertEquals(Failure.PortClosed, (connect().state.value as ConnState.Failed).why)
    }

    @Test fun aGeneratedKeyOpensTheServer() {
        val made = cz.netbite.sshpal.ssh.KeyPairGenerator.generateEd25519("my phone")
        val file = File(lab, "authorized")
        val before = file.readText()
        try {
            file.appendText(made.publicSshLine + "\n")
            host.key = made.privatePem
            assertEquals(ConnState.Connected, connect().state.value)
            assertEquals(made.publicSshLine.split(' ')[1], cz.netbite.sshpal.ssh.KeyPairGenerator.publicLine(made.privatePem, null)!!.split(' ')[1])
        } finally {
            file.writeText(before)
        }
    }

    @Test fun readsThisMachineAndChecks() = runBlocking {
        val c = connect()
        val spinner = ProcessBuilder("bash", "-c", "exec -a 'x' timeout 20 yes").redirectOutput(File("/dev/null")).start()
        Thread.sleep(300)
        val first = Machine.parse(c.exec(Machine.script(listOf("ssh", "no-such-unit")))!!.output)!!
        Thread.sleep(700)
        val second = Machine.parse(c.exec(Machine.script(emptyList()))!!.output)!!
        spinner.destroy()
        println("OUT busy ${first.busy.take(4)}")
        assertTrue("what runs now is on top, with its share of now", first.busy.take(3).any { it.name == "yes" && it.percent * first.cores > 40 })
        assertTrue(first.processes.any { "yes" in it.command && it.cpu * first.cores > 40 })
        val cpu = Machine.cpuPercent(first.cpuTicks, second.cpuTicks)
        println("machine: cores=${first.cores} load=${first.load} mem=${first.memPercent}% disks=${first.disks.size} failed=${first.failedUnits?.size} cpu=$cpu top=${first.processes.size} claude=${first.claudes.size}")
        assertTrue(first.memTotalKb > 100_000 && first.disks.isNotEmpty() && first.processes.isNotEmpty())
        assertNotEquals(null, cpu)
        val both = Machine.compare(first, second, 0.7)
        println("OUT pressure ${both.pressure}")
        println("OUT database ${both.database}")
        assertNotEquals("the kernel tells the pressure", null, both.pressure.memory)
        assertNotEquals(null, both.pressure.ioWaitPercent)
        assertEquals(listOf("ssh", "no-such-unit"), first.services.map { it.unit })
        assertFalse(first.services[1].ok)
        val slow = c.exec("sleep 9", 700)!!
        assertTrue(slow.timedOut)
        val linux = Templates.all.last().build(mapOf("backups" to "$lab/home"))
        val rows = Checks.read(linux, c.exec(linux.command)!!)
        println("linux: " + rows.joinToString { "${it.level} ${it.name} ${it.detail}" })
        assertEquals(Reader.List.name, linux.reader)
        assertTrue(rows.size >= 4)
    }

    /** Reads only. SSHPAL_CRM_SITES names sites this machine can reach, separated by spaces. */
    @Test fun readsCrmSites() = runBlocking {
        val sites = System.getenv("SSHPAL_CRM_SITES").orEmpty().split(' ').filter { it.isNotBlank() }
        assumeTrue(sites.isNotEmpty())
        val c = connect()
        val engine = Templates.all[2].build(mapOf("url" to System.getenv("SSHPAL_ENGINE_URL").orEmpty(), "unit" to System.getenv("SSHPAL_ENGINE_UNIT").orEmpty()))
        val checks = sites.map { Templates.all[0].build(mapOf("host" to it, "backups" to "$lab/home", "errorlog" to "$lab/error.log")) }
        System.getenv("SSHPAL_EXPORT")?.let { file ->
            // For pasting into the app; paths may hold a star for the site.
            val real = sites.map { site ->
                fun path(name: String) = System.getenv(name).orEmpty().replace("*", site)
                Templates.all[0].build(mapOf("host" to site, "backups" to path("SSHPAL_BACKUPS"), "errorlog" to path("SSHPAL_ERRORLOG")))
            }
            File(file).writeText(Checks.export(real + engine))
        }
        val php = Templates.all.first { t -> t.fields.any { it.key == "phplog" } }.build(mapOf("host" to sites[0], "phplog" to System.getenv("SSHPAL_PHPLOG").orEmpty()))
        System.getenv("SSHPAL_EXPORT")?.let { File(it + ".php").writeText(Checks.export(listOf(php))) }
        for (check in checks + engine + php) {
            val began = System.currentTimeMillis()
            val rows = Checks.read(check, c.exec(check.command, 45_000)!!)
            println("OUT ${check.name} ${System.currentTimeMillis() - began} ms")
            rows.forEach { println("OUT    ${it.level} | ${it.name} | ${it.detail}") }
            assertTrue(rows.size >= 2)
        }
    }

    @Test fun staysOpenWhileNothingHappens() {
        val c = connect()
        until("prompt") { screen().contains("demo@server") }
        // Longer than every handshake timeout: silence must not count as a failure.
        val end = System.currentTimeMillis() + 50_000
        while (System.currentTimeMillis() < end) {
            assertEquals(ConnState.Connected, c.state.value)
            Thread.sleep(500)
        }
        type(c, "echo alive")
        c.emulator.dispatchKey(0, VTermKey.ENTER)
        until("alive") { screen().lines().any { it.trim() == "alive" } }
    }
}
