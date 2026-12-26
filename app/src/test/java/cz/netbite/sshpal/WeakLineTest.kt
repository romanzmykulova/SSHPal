package cz.netbite.sshpal

import android.app.Application
import android.os.Looper
import cz.netbite.sshpal.data.WorkspaceEntity
import cz.netbite.sshpal.ssh.ConnectOutcome
import cz.netbite.sshpal.ssh.SshConnector
import cz.netbite.sshpal.term.ConnState
import cz.netbite.sshpal.term.ConnectionHost
import cz.netbite.sshpal.term.ServerConnection
import cz.netbite.sshpal.term.Tmux
import cz.netbite.sshpal.term.TmuxPlace
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import net.i2p.crypto.eddsa.EdDSASecurityProvider
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.connectbot.terminal.VTermKey
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

/** Bad lines between the phone and the real server: slow, silent, crowded. Prints what it measures as `MEASURED`. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WeakLineTest {

    private val lab = System.getenv("SSHPAL_LAB").orEmpty()
    private val port = System.getenv("SSHPAL_LAB_PORT")?.toIntOrNull() ?: 2299
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val door by lazy { Door(port) }
    private val host = Host()
    private val open = mutableListOf<ServerConnection>()

    private inner class Host : ConnectionHost {
        var server = WorkspaceEntity(1, "lab", "127.0.0.1", door.localPort, System.getProperty("user.name")!!, "")
        var key = if (lab.isEmpty()) "" else File(lab, "client").readText()
        var online = true
        var keepAlive = 60
        var last: Pair<String, Long>? = null
        var copied: String? = null
        override suspend fun server(id: Long) = server
        override suspend fun connect(server: WorkspaceEntity, password: String?, onUnknownHost: suspend (String) -> Boolean, onQuestion: suspend (String, Boolean) -> String?): ConnectOutcome {
            return SshConnector(keepAlive).connect(server, key.ifEmpty { null }, null, onUnknownHost, password, onQuestion)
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
        door.close()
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
            tick()
            if (condition()) return
            Thread.sleep(40)
        }
        throw AssertionError("not in time: $what; state=${open.lastOrNull()?.state?.value}\n${screen()}")
    }

    private fun screen() = open.lastOrNull()?.emulator?.text().orEmpty()

    private fun connect(tag: String = "test", trust: Boolean = true, start: Boolean = true): ServerConnection {
        val c = ServerConnection(1, Tmux(tag), host, scope).also { open += it }
        c.connect()
        until("trust or connected", 60) { c.state.value.let { it is ConnState.AskTrust || !(it is ConnState.Connecting || it is ConnState.Idle) } }
        if (c.state.value is ConnState.AskTrust) c.answerTrust(trust)
        until("decided", 60) { c.state.value.let { it.hasLink || it is ConnState.Failed } }
        if (start && c.state.value is ConnState.NoSession) {
            c.newSession("main", "", place = null)
            until("started") { c.state.value == ConnState.Connected }
        }
        return c
    }

    private fun type(c: ServerConnection, text: String) = text.codePoints().forEach { c.emulator.dispatchCharacter(0, it) }

    private fun enter(c: ServerConnection, text: String) { type(c, text); c.emulator.dispatchKey(0, VTermKey.ENTER) }
    private fun pane(window: Int) = tmux("capture-pane", "-p", "-J", "-t", "=work:$window")
    private var clock = System.nanoTime()

    /** Robolectric's clock stands still by itself, and the app measures quiet with it. */
    private fun tick() {
        val ms = (System.nanoTime() - clock) / 1_000_000
        if (ms > 0) { clock += ms * 1_000_000; org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(ms)) }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun measured(what: String, value: Any) = println("MEASURED $what: $value")
    private fun pause(ms: Long) { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { tick(); Thread.sleep(10) } }

    /** Seconds until [condition] holds, or null. */
    private fun time(seconds: Int, condition: () -> Boolean): Double? {
        val from = System.nanoTime()
        while (System.nanoTime() - from < seconds * 1_000_000_000L) {
            tick()
            if (condition()) return (System.nanoTime() - from) / 1e9
            Thread.sleep(10)
        }
        return null
    }

    private fun work(windows: Int = 2): ServerConnection {
        tmux("new-session", "-d", "-s", "work", "-x", "100", "-y", "40")
        repeat(windows - 1) { tmux("new-window", "-d", "-t", "=work:") }
        val c = connect()
        until("windows", 40) { c.windows.value.size == windows }
        return c
    }

    private fun silent(what: String, quiet: Long, typing: Boolean) {
        val c = work(1)
        enter(c, "echo ready-$((1+1))")
        until("ready") { "ready-2" in pane(0) }
        pause(quiet)
        door.silence()
        pause(500)
        if (typing) enter(c, "echo ghost-$((40+2))")
        val before = door.opened.get()
        val seen = java.util.Collections.synchronizedList(mutableListOf<String>())
        val from = System.nanoTime()
        val watcher = scope.launch { c.state.collect { seen += "%.1f %s".format((System.nanoTime() - from) / 1e9, it::class.java.simpleName) } }
        val told = time(80) { c.state.value is ConnState.Reconnecting || door.opened.get() > before }
        pause(3_000)
        watcher.cancel()
        measured("silent line, $what: states", "$seen, new connections ${door.opened.get() - before}")
        measured("silent line, $what: seconds until told", told ?: "over 80")
        val givenUp = told != null
        door.speak()
        pause(1500)
        val ran = pane(0).lines().count { it == "ghost-42" }
        measured("silent line, $what: how often the late command ran", ran)
        assertTrue("told after $told s", told != null && told < 12)
        if (givenUp) assertEquals("what was typed into a line given up must not arrive later", 0, ran)
    }

    @Test fun aSilentLineIsNoticedWhileTypingAfterAQuietWhile() = silent("typed after 6 s of quiet", 6_000, true)
    @Test fun theClockOfTheseTestsRuns() {
        val before = android.os.SystemClock.elapsedRealtime()
        pause(1_000)
        assertTrue(android.os.SystemClock.elapsedRealtime() - before in 900..2_000)
    }

    @Test fun aSilentLineIsNoticedWhileTypingAtOnce() = silent("typed at once", 0, true)

    /** The terminal's screen asks for the windows every three seconds; the person only looks. */
    @Test fun aSilentLineIsNoticedByLooking() {
        val c = work(1)
        val before = door.opened.get()
        val screen = scope.launch { while (true) { c.refreshWindows(); kotlinx.coroutines.delay(3_000) } }
        pause(4_000)
        door.silence()
        val told = time(80) { door.opened.get() > before }
        measured("silent line, only watched: seconds until a new connection", told ?: "over 80")
        screen.cancel()
        assertTrue("noticed after $told s", told != null && told < 15)
    }

    /** The app is out of sight, nothing is asked and nothing typed. */
    @Test fun aSilentLineIsNoticedWhileNobodyLooks() {
        host.keepAlive = 2
        work(1)
        pause(3_000)
        val before = door.opened.get()
        door.silence()
        val told = time(40) { door.opened.get() > before }
        measured("silent line, nobody looks, a sign of life every 2 s: noticed after seconds", told ?: "over 40")
        assertTrue("noticed after $told s", told != null && told < 12)
    }

    /** The line speaks again while the app is still on its way back: the old connection delivers what waited in it. */
    @Test fun whatWaitedInALineGivenUpIsThrownAway() {
        val c = work(1)
        pause(6_000)
        door.silence()
        enter(c, "echo ghost-$((40+2))")
        val before = door.opened.get()
        door.delayMs = 250
        assertTrue(time(80) { door.opened.get() > before } != null)
        door.speak()
        until("back", 40) { c.state.value == ConnState.Connected }
        pause(2_000)
        val ran = pane(0).lines().count { it == "ghost-42" }
        measured("the line speaks while the app comes back: how often the late command ran", ran)
        assertEquals(0, ran)
    }

    @Test fun aSlowLineIsKeptAndTypingGoesOn() {
        for (ms in listOf(0L, 60L, 250L, 700L)) {
            tmux("kill-server")
            door.delayMs = ms
            host.last = null
            val began = System.nanoTime()
            val c = work(1)
            measured("$ms ms each way: seconds to the first windows", (System.nanoTime() - began) / 1e9)
            pause(ms * 6)
            enter(c, "echo slow-$((40+2))")
            measured("$ms ms each way: seconds to the answer on the screen", time(20) { "slow-42" in screen() } ?: "over 20")
            val connections = door.opened.get()
            c.checkNow()
            pause(6_000)
            measured("$ms ms each way: new connections after a check", door.opened.get() - connections)
            assertEquals("a slow line was taken for a dead one at $ms ms", connections, door.opened.get())
            c.disconnect()
            pause(500)
        }
    }

    @Test fun whatIsTypedAfterATapOnATabNeverReachesTheOldWindow() {
        val c = work()
        // The question to tmux takes longer than its limit, the terminal's own bytes still pass.
        door.delayMs = 1_600
        c.selectWindow(c.windows.value[1])
        enter(c, "echo tab-$((40+2))")
        pause(16_000)
        measured("typed after a tap on a slow line: old window, new window", pane(0).contains("tab-42") to pane(1).contains("tab-42"))
        assertFalse("typed into the window the person had left", "echo tab" in pane(0))
    }

    @Test fun whatIsTypedAfterATapOnAVanishedTabReachesNoOtherWindow() {
        val c = work()
        val gone = c.windows.value[1]
        tmux("kill-window", "-t", gone.id)
        c.selectWindow(gone)
        enter(c, "echo tab-$((40+2))")
        pause(3_000)
        measured("typed after a tap on a vanished tab: runs in the old window", "tab-42" in pane(0))
        assertFalse("typed into the window the person had left", "echo tab" in pane(0))
        until("the list tells the truth") { c.windows.value.size == 1 && c.windows.value[0].active }
        enter(c, "echo after-$((40+2))")
        until("typing goes on") { "after-42" in pane(0) }
    }

    @Test fun aBusyConnectionIsNotTakenForADeadOne() {
        val c = work(1)
        val connections = door.opened.get()
        repeat(4) { scope.launch { c.exec("sleep 7", 20_000) } }
        pause(500)
        c.checkNow()
        pause(8_000)
        measured("four long questions and a check: new connections", door.opened.get() - connections)
        assertEquals(connections, door.opened.get())
    }

    /** Every step at 250 ms each way, in round trips of half a second. */
    @Test fun countsTheRoundTripsOfAStart() = kotlinx.coroutines.runBlocking {
        connect().disconnect()
        door.delayMs = 250
        suspend fun <T> trips(what: String, block: suspend () -> T): T { val from = System.nanoTime(); return block().also { measured("round trips, $what", "%.1f".format((System.nanoTime() - from) / 5e8)) } }
        val outcome = trips("sign in") { SshConnector().connect(host.server, host.key, null, { true }) }
        val link = (outcome as ConnectOutcome.Success).link
        repeat(2) { trips("one question") { link.exec("echo hello") } }
        trips("open a terminal") { link.openTerminal("sleep 5", 80, 24) }
        trips("sign of life") { link.answers(5_000) }
        link.close()
    }

    /** What was read before the tap says nothing about the place after it. */
    @Test fun anOldListDoesNotUndoATap() {
        val c = work(3)
        val (from, to) = c.windows.value.let { all -> all.first { it.active } to all.last { !it.active } }
        door.delayMs = 250
        for (wait in listOf(300L, 700, 1_000, 1_300)) {
            c.selectWindow(from)
            pause(3_000)
            assertEquals(from.id, c.windows.value.first { it.active }.id)
            scope.launch { c.refreshWindows(aside = true) }
            pause(wait)
            c.selectWindow(to)
            assertNull("tapped $wait ms after the question", time(3) { c.windows.value.first { it.active }.id != to.id })
        }
    }

    /** The tap waits in the queue behind the scrolling, and a list asked for after it still names the old place. */
    @Test fun aListReadWhileTheTapWaitsIsCorrected() {
        val c = work(2)
        val to = c.windows.value.last { !it.active }
        repeat(80) { enter(c, "echo line") }
        pause(1_000)
        door.delayMs = 250
        c.wheel(up = true, column = 5, row = 5, times = 3)
        c.selectWindow(to)
        scope.launch { c.refreshWindows() }
        pause(6_000)
        assertEquals("the server is there", to.id, tmux("list-windows", "-t", "=work-phone-test:", "-F", "#{window_active} #{window_id}").lines().first { it.startsWith("1") }.drop(2))
        assertEquals("and so is the phone", to.id, c.windows.value.first { it.active }.id)
    }

    /** Red when a step of the start waits for an answer it could do without: 17 round trips once. */
    @Test fun startsInFewRoundTrips() {
        work(3).disconnect()
        door.delayMs = 250
        val from = System.nanoTime()
        val c = ServerConnection(1, Tmux("test"), host, scope).also { open += it }
        c.connect()
        fun trips(what: String, condition: () -> Boolean) = (time(30, condition)!!.let { (System.nanoTime() - from) / 5e8 }).also { measured("round trips until $what", "%.1f".format(it)) }
        val screen = trips("the screen shows") { "$" in c.emulator.text() }
        val windows = trips("the windows show") { c.windows.value.size == 3 }
        assertTrue("screen after $screen", screen < 8.5)
        assertTrue("windows after $windows", windows < 9.5)
    }

    /** The message field presses Enter a moment after the text. */
    @Test fun theEnterOfAMessageStaysWithItsWindow() {
        val c = work()
        until("prompts") { "$" in pane(0) && "$" in pane(1) }
        tmux("send-keys", "-t", "=work:1", "-l", "echo waiting-$((40+2))")
        var entered = true
        val sending = scope.launch { entered = c.submit("echo message-$((40+2))") }
        pause(100)
        c.selectWindow(c.windows.value[1])
        pause(2_500)
        assertTrue(sending.isCompleted)
        assertFalse("the person has to be told", entered)
        measured("Enter after a change of window ran what stood there", "waiting-42" in pane(1))
        assertFalse("ran what somebody left at the other prompt", "waiting-42" in pane(1))
        c.selectWindow(c.windows.value[0])
        pause(1_000)
        runBlockingSubmit(c, "")
        until("an empty message is an Enter") { "message-42" in pane(0) }
    }

    private fun runBlockingSubmit(c: ServerConnection, text: String) { val job = scope.launch { c.submit(text) }; until("sent") { job.isCompleted } }

    private fun threads() = Thread.getAllStackTraces().keys.filter { it.isAlive }
    private fun heapMb(): Double { repeat(3) { System.gc(); Thread.sleep(150) }; return Runtime.getRuntime().let { (it.totalMemory() - it.freeMemory()) / 1048576.0 } }
    private fun jobs(job: kotlinx.coroutines.Job = scope.coroutineContext[kotlinx.coroutines.Job]!!): Int = job.children.sumOf { 1 + jobs(it) }

    /** Hours of use in a minute: drops, other sessions, questions and file transfer. */
    @Test fun nothingGrowsWithReconnectsAndSwitches() {
        tmux("new-session", "-d", "-s", "other", "-x", "100", "-y", "40")
        Thread.sleep(1_100)
        val c = work()
        fun round() {
            val before = door.opened.get()
            server("cut")
            until("back", 40) {
                // Cut every two seconds the app waits longer each time; a phone that finds a network wakes it like this.
                if (c.state.value is ConnState.Reconnecting) c.checkNow()
                door.opened.get() > before && c.state.value == ConnState.Connected && c.session.value == "work"
            }
            c.switchSession("other", place = null)
            until("other") { c.state.value == ConnState.Connected && c.session.value == "other" }
            val files = scope.launch { c.refreshOverview(); runCatching { c.openSftp()?.use { it.ls(".") } } }
            until("files") { files.isCompleted }
            c.switchSession("work", place = null)
            until("work") { c.state.value == ConnState.Connected && c.session.value == "work" }
        }
        fun state(rounds: Int): Triple<Int, Int, Double> {
            pause(6_000)
            return Triple(threads().size, jobs(), heapMb()).also { measured("after $rounds rounds: threads, coroutines, MB", it) }
        }
        repeat(8) { round() }
        val early = state(8)
        val names = threads().groupingBy { it.name.replace(Regex("[0-9]+"), "#") }.eachCount()
        repeat(24) { round() }
        val late = state(32)
        val grown = threads().groupingBy { it.name.replace(Regex("[0-9]+"), "#") }.eachCount().filter { (n, k) -> k > (names[n] ?: 0) }
        measured("threads that grew", grown)
        assertTrue("threads grow: $grown", late.first <= early.first + 6)
        assertTrue("coroutines grow", late.second <= early.second + 2)
        assertTrue("memory grows", late.third <= early.third + 15)
    }

    @Test fun aFloodStopsAtCtrlC() {
        val c = work(1)
        enter(c, "yes a-long-line-of-a-build-log-that-goes-on-and-on")
        pause(8_000)
        measured("MB of output in 8 s of yes", door.down.get() / 1048576)
        val slowest = (1..20).maxOf { val from = System.nanoTime(); c.emulator.dispatchCharacter(0, 'x'.code); shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20); (System.nanoTime() - from) / 1e9 - 0.02 }
        measured("slowest key during the flood, seconds", slowest)
        c.emulator.dispatchCharacter(4, 'c'.code)
        val stopped = time(20) { "yes" !in tmux("display-message", "-p", "-t", "=work:0", "#{pane_current_command}") }
        measured("Ctrl+C ended the flood after seconds", stopped ?: "over 20")
        assertTrue(stopped != null && stopped < 3)
        enter(c, "seq 1 50000; echo end-$((40+2))")
        val shown = time(40) { "end-42" in screen() }
        measured("50,000 lines are through after seconds", shown ?: "over 40")
        measured("MB after 50,000 lines", heapMb())
        assertTrue(shown != null && shown < 15)
    }

    private var sum = ""

    /** What asks while the terminal is on the screen. */
    private suspend fun readers(c: ServerConnection) = kotlinx.coroutines.coroutineScope {
        launch { c.agents.look() }
        launch { c.refreshWindows(aside = true) }
        launch { c.refreshOverview() }
        launch { look(c) }
        Unit
    }

    private suspend fun look(c: ServerConnection) {
        val window = c.windows.value.first { it.active }.id
        sum = cz.netbite.sshpal.drawer.PaneLook.run { parse(c.together.ask(script(null, window, sum, "abc"), long = true)!!.output, "abc") }!!.sum
    }

    @Test fun countsTheTrafficOfAnHour() {
        val c = work(3)
        fun hour(what: String, every: Long?, ask: suspend () -> Unit) {
            pause(2_000)
            val up = door.up.get(); val down = door.down.get(); val from = System.nanoTime(); var asked = 0
            val job = scope.launch { while (every != null) { ask(); asked++; kotlinx.coroutines.delay(every) } }
            pause(60_000)
            job.cancel()
            val scale = 3600 / ((System.nanoTime() - from) / 1e9)
            measured("$what, per hour: rounds, kB up, kB down", listOf((asked * scale).toInt(), ((door.up.get() - up) * scale / 1024).toInt(), ((door.down.get() - down) * scale / 1024).toInt()))
        }
        hour("terminal in front", 3_000) { readers(c) }
        enter(c, "while sleep 0.5; do clear; date; seq -f 'line %g of a program that works' 30; done")
        hour("terminal in front, a program works", 3_000) { readers(c) }
        hour("the same without the readers", null) {}
        c.emulator.dispatchCharacter(4, 'c'.code)
        hour("out of sight", null) {}
        hour("out of sight with the alert", 20_000) { c.refreshOverview() }
        hour("monitor in front, machine only", 5_000) { c.exec(cz.netbite.sshpal.monitor.Machine.script(emptyList())); c.sessions() }
    }

    /** What each program does with two pasted lines is seen in tmux itself, not assumed. */
    @Test fun severalLinesAreAskedAboutWhereTheyWouldRun() {
        val c = work(1)
        fun paste(text: String): Boolean {
            val guard = cz.netbite.sshpal.ui.PasteGuard(c, scope) { c.paste(it) }
            guard.paste(text)
            pause(1_500)
            return guard.waiting != null
        }
        val lines = "echo one-$((40+2))\necho two-$((40+2))\n"
        assertFalse("bash takes a paste as one piece", paste(lines))
        assertFalse("and did not run it", "one-42" in pane(0))
        c.emulator.dispatchCharacter(4, 'c'.code)
        // The terminal throws away what stands behind an interrupt.
        pause(600)
        assertFalse("one line is no question", paste("echo single"))
        c.emulator.dispatchCharacter(4, 'c'.code)
        // The terminal throws away what stands behind an interrupt.
        pause(600)
        enter(c, "exec dash")
        until("dash") { "dash" in tmux("display-message", "-p", "-t", "=work:0", "#{pane_current_command}") }
        assertTrue("dash runs line by line", paste(lines))
        assertFalse("nothing ran before the answer", "one-42" in pane(0))
        c.paste(lines)
        until("it really would have run") { "one-42" in pane(0) && "two-42" in pane(0) }
        enter(c, "cat > /dev/null")
        pause(500)
        assertTrue("an unknown program is asked about", paste(lines))
    }

    @Test fun anAnswerForAnotherWindowPastesNothing() {
        val c = work()
        val pasted = mutableListOf<String>()
        c.selectWindow(c.windows.value[0])
        enter(c, "exec dash")
        until("dash") { "dash" in tmux("display-message", "-p", "-t", "=work:0", "#{pane_current_command}") }
        val guard = cz.netbite.sshpal.ui.PasteGuard(c, scope) { pasted += it }
        guard.paste("a\nb")
        until("asked") { guard.waiting != null }
        val asked = guard.waiting!!
        assertEquals(2, asked.lines.size)
        c.selectWindow(c.windows.value[1])
        guard.confirmed(asked)
        assertEquals(emptyList<String>(), pasted)
        c.selectWindow(c.windows.value[0])
        guard.confirmed(asked)
        assertEquals(listOf("a\nb"), pasted)
    }

    /** A text that ends the shell's paste protection itself and then brings a command with its Enter. */
    private val trap = "echo harmless\u001b[201~\recho ran-$((40+2))\r"

    private fun trapped(way: String, bring: (ServerConnection) -> Unit) {
        val c = work(1)
        until("prompt") { "$" in pane(0) }
        bring(c)
        pause(2_500)
        val ran = "ran-42" in pane(0)
        measured("a crafted text through $way runs by itself", ran)
        assertFalse(way, ran)
    }

    @Test fun aCraftedPasteDoesNotRun() = trapped("ServerConnection.paste") { it.paste(trap) }
    @Test fun aCraftedPasteThroughTheTypistDoesNotRun() = trapped("Typist.insert") { cz.netbite.sshpal.ui.Typist(it.emulator, cz.netbite.sshpal.ui.StickyModifiers()).insert(trap) }
    @Test fun aCraftedSavedCommandStaysOneLine() {
        val c = work(1)
        c.newWindow("", "echo one\u001b[201~\u0003\u0015echo two\recho three\u009b", place = null)
        until("window") { c.windows.value.size == 2 }
        pause(2_000)
        val line = pane(1).trim()
        measured("a saved command with control characters stands as", line.replace("\n", "|"))
        assertTrue(line, line.endsWith("echo one[201~echo two echo three"))
    }

    @Test fun whatIsTypedAfterATapOnAVanishedPaneReachesNoOtherPane() {
        val c = work(1)
        tmux("split-window", "-h", "-d", "-t", "=work:0")
        until("panes") { kotlinx.coroutines.runBlocking { c.refreshWindows() }; c.panes.value.size == 2 }
        val right = c.panes.value.maxBy { it.left }
        tmux("kill-pane", "-t", right.id)
        c.click(right.left + 2, 2)
        enter(c, "echo pane-$((40+2))")
        pause(3_000)
        measured("typed after a tap on a vanished pane: runs in the other one", "pane-42" in pane(0))
        assertFalse("typed into another pane", "echo pane" in pane(0))
        enter(c, "echo after-$((40+2))")
        until("typing goes on") { "after-42" in pane(0) }
    }

    @Test fun whatIsTypedForANewWindowThatDidNotOpenIsNotTypedElsewhere() {
        val c = work(1)
        // Its own session under another name: every question about it fails, the terminal goes on.
        val session = c.session.value!!
        tmux("rename-session", "-t", "=$session-phone-test", "$session-phone-moved")
        c.newWindow("", place = null)
        enter(c, "echo new-$((40+2))")
        pause(3_000)
        measured("typed for a window that did not open: runs in the old one", "new-42" in pane(0))
        tmux("rename-session", "-t", "=$session-phone-moved", "$session-phone-test")
        assertFalse("typed into the old window", "echo new" in pane(0))
        pause(2_000)
        enter(c, "echo after-$((40+2))")
        until("typing goes on") { "after-42" in pane(0) }
    }

    /** The list that would allow typing again never comes when the line goes, or the session is left, in that moment. */
    @Test fun aWindowThatDidNotOpenHoldsUpNeitherTheWayBackNorAnotherSession() {
        tmux("new-session", "-d", "-s", "other", "-x", "100", "-y", "40")
        Thread.sleep(1_100)
        val c = work(1)
        fun astray(session: String) {
            tmux("rename-session", "-t", "=$session-phone-test", "$session-phone-moved")
            c.newWindow("", place = null)
            pause(2_000)
        }
        astray("work")
        val before = door.opened.get()
        server("cut")
        until("back after a drop", 40) { door.opened.get() > before && c.state.value == ConnState.Connected && c.windows.value.isNotEmpty() }
        enter(c, "echo back-$((40+2))")
        until("typing goes on") { "back-42" in pane(0) }
        astray("work")
        c.switchSession("other", place = null)
        until("in the other session") { c.state.value == ConnState.Connected && c.session.value == "other" }
    }

    private fun back(c: ServerConnection) {
        enter(c, "seq 1 300")
        until("listed") { "300" in screen() }
        c.wheel(up = true, column = 5, row = 5, times = 4)
        until("scrolled") { screen().lines().none { it.trim() == "300" } }
        pause(1_500)
        assertTrue(c.scrolled.value)
    }

    /** The screen asks for the windows every few seconds; an answer from before the typing must not undo it. */
    @Test fun anOldReadingDoesNotScrollBackAgain() {
        val c = work(1)
        back(c)
        door.delayMs = 400
        scope.launch { c.refreshWindows() }
        pause(300)
        type(c, "x")
        pause(3_000)
        assertFalse(c.scrolled.value)
    }

    /** tmux asks for the size whenever it changes, for example when the phone is turned. */
    @Test fun theTerminalsOwnWordsDoNotEndReadingBack() {
        val c = work(1)
        back(c)
        val typed = c.typed
        "\u001b[18t\u001b[14t".toByteArray().let { c.emulator.writeInput(it, 0, it.size) }
        pause(1_500)
        assertTrue("nobody typed", c.scrolled.value)
        assertEquals(typed, c.typed)
        assertEquals("1", tmux("display-message", "-p", "-t", "=work:0", "#{pane_in_mode}"))
    }

    /** The terminal library answers when tmux asks what it is; under load or over a slow line that answer comes late, or twice. */
    @Test fun theTerminalsOwnAnswersAreNeverTypedIntoAProgram() {
        val c = work(1)
        enter(c, "exec cat -v")
        until("cat") { tmux("display-message", "-p", "-t", "=work:0", "#{pane_current_command}") == "cat" }
        fun ask() = "\u001b[c\u001b[>c\u001b[>q".toByteArray().let { c.emulator.writeInput(it, 0, it.size) }
        ask()
        pause(6_000)
        ask()
        type(c, "typed")
        until("typing arrives") { "typed" in pane(0) }
        assertFalse(pane(0), "^[" in pane(0))
    }

    /** A new window can hold a command that waits for the person's own Enter. */
    @Test fun theEnterOfAMessageDoesNotRunWhatANewWindowHolds() {
        val c = work(1)
        until("prompt") { "$" in pane(0) }
        val sending = scope.launch { c.submit("echo message") }
        pause(100)
        c.newWindow("", "echo held-$((40+2))", place = null)
        pause(4_000)
        assertTrue(sending.isCompleted)
        measured("Enter of a message ran the command held in a new window", "held-42" in pane(1))
        assertTrue("typed there", "echo held" in pane(1))
        assertFalse("and run", "held-42" in pane(1))
    }

    @Test fun theEnterOfAMessageStaysWithItsPane() {
        val c = work(1)
        tmux("split-window", "-h", "-d", "-t", "=work:0")
        until("panes") { kotlinx.coroutines.runBlocking { c.refreshWindows() }; c.panes.value.size == 2 }
        val right = c.panes.value.maxBy { it.left }
        pause(1_000)
        tmux("send-keys", "-t", right.id, "-l", "echo held-$((40+2))")
        scope.launch { c.submit("echo message") }
        pause(100)
        c.click(right.left + 2, 2)
        pause(2_500)
        val there = tmux("capture-pane", "-p", "-J", "-t", right.id)
        measured("Enter of a message ran what stood in another pane", "held-42" in there)
        assertTrue("it stands there", "echo held" in there)
        assertFalse("and did not run", "held-42" in there)
    }
}
