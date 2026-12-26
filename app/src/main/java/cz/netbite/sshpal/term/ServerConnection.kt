package cz.netbite.sshpal.term

import android.os.SystemClock
import androidx.compose.ui.graphics.Color
import cz.netbite.sshpal.data.WorkspaceEntity
import cz.netbite.sshpal.ssh.ConnectOutcome
import cz.netbite.sshpal.ssh.ExecResult
import cz.netbite.sshpal.ssh.Reach
import cz.netbite.sshpal.ssh.SshLink
import cz.netbite.sshpal.ssh.TerminalChannel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.schmizz.sshj.sftp.SFTPClient
import org.connectbot.terminal.TerminalEmulator
import org.connectbot.terminal.TerminalEmulatorFactory
import org.connectbot.terminal.VTermKey

sealed interface ConnState {
    data object Idle : ConnState
    data object Connecting : ConnState

    /** First contact: the person compares the fingerprint. */
    data class AskTrust(val fingerprint: String) : ConnState
    /** The server asks something: its password when [question] is null, else for example a one-time code. */
    data class AskSecret(val question: String?, val visible: Boolean = false, val wrong: Boolean = false, val keyRefused: Boolean = false) : ConnState
    data object Connected : ConnState

    /**
     * Connected, but tmux has no session to join: the person decides what to start. [lost] was open here last
     * time; [restarted] says that the server went down since.
     */
    data class NoSession(val lost: String?, val restarted: Boolean, /** Others run, but nothing opens until a person chooses. */ val choose: Boolean = false) : ConnState

    /** The screen stays; [retryAt] is on the elapsed-realtime clock, null while trying. */
    data class Reconnecting(val retryAt: Long?, val reason: String?, val offline: Boolean) : ConnState

    /** The terminal ended on the server's side (detached, last window closed). */
    data object Ended : ConnState
    data class Failed(val why: Failure, val detail: String = "", val stored: String = "") : ConnState

    val isLive: Boolean get() = this is Connecting || this is AskTrust || this is AskSecret || hasLink || this is Reconnecting

    /** Commands beside the terminal work. */
    val hasLink: Boolean get() = this is Connected || this is NoSession
}

enum class Failure { HostKeyChanged, HostKeyRejected, KeyRefused, BadKey, NoPassword, Attach, Unreachable, NoSuchName, PortClosed, Silent, NotSsh }

/** What the connection needs from the outside; the app provides Room and the vault, tests provide plain values. */
interface ConnectionHost {
    suspend fun server(id: Long): WorkspaceEntity?
    suspend fun connect(server: WorkspaceEntity, password: String?, onUnknownHost: suspend (String) -> Boolean, onQuestion: suspend (String, Boolean) -> String?): ConnectOutcome
    suspend fun trustHostKey(id: Long, fingerprint: String)
    fun isOnline(): Boolean
    fun lastSession(id: Long): Pair<String, Long>?
    fun rememberSession(id: Long, name: String, at: Long)
    fun sessionRenamed(id: Long, from: String, to: String) = Unit
    fun copyFromServer(text: String)

    /** The tmux this phone used last on the server, when it is not the login user's usual one. */
    fun lastPlace(id: Long): TmuxPlace? = null
    fun rememberPlace(id: Long, place: TmuxPlace?) = Unit
}

/**
 * Keeps one server's terminal alive: connects, joins tmux, and after a drop comes back to the same
 * window by itself. The emulator belongs here, so the screen outlives both the activity and the link.
 */
class ServerConnection(
    val serverId: Long,
    tmux: Tmux,
    private val host: ConnectionHost,
    private val scope: CoroutineScope,
) {
    /** Changes only between two terminals, in the loop. */
    @Volatile private var tmux: Tmux = tmux

    /** The tmux of what is on the screen; [tmux] may be on its way to another one already. */
    @Volatile private var shown: TmuxPlace? = null
    val place: TmuxPlace? get() = shown

    private val looking = Mutex()
    private val _look = MutableStateFlow<Look?>(null)

    /** What else there is on the server; read when no session runs and when the list of sessions opens. */
    val look: StateFlow<Look?> = _look.asStateFlow()

    private val _state = MutableStateFlow<ConnState>(ConnState.Idle)
    val state: StateFlow<ConnState> = _state.asStateFlow()

    /** Name of the joined tmux session; null in a plain shell or before the first attach. */
    private val _session = MutableStateFlow<String?>(null)
    val session: StateFlow<String?> = _session.asStateFlow()

    /** False only after the server turned out to have no tmux. */
    private val _hasTmux = MutableStateFlow(true)
    val hasTmux: StateFlow<Boolean> = _hasTmux.asStateFlow()

    private val _windows = MutableStateFlow<List<TmuxWindow>>(emptyList())
    val windows: StateFlow<List<TmuxWindow>> = _windows.asStateFlow()

    private val _panes = MutableStateFlow<List<TmuxPane>>(emptyList())

    /** Panes of the open window; empty when only one shows. */
    val panes: StateFlow<List<TmuxPane>> = _panes.asStateFlow()

    private val _finished = MutableStateFlow<Set<String>>(emptySet())

    /** Windows whose program stopped working while the person looked at another one. */
    val finished: StateFlow<Set<String>> = _finished.asStateFlow()

    private val wasWorking = HashMap<String, Boolean>()

    private val _sessions = MutableStateFlow<Overview?>(null)
    val sessionsSeen: StateFlow<Overview?> = _sessions.asStateFlow()

    private val _scrolled = MutableStateFlow(false)

    /** The pane shows its history instead of the present. */
    val scrolled: StateFlow<Boolean> = _scrolled.asStateFlow()
    private var wheelSettled: Job? = null

    /** Counts the ways back and forth; what was read before the last one says nothing about now. */
    private val turns = java.util.concurrent.atomic.AtomicInteger()
    private var answer: Job? = null

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 8)

    /** Errors of actions, in the server's words. */
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private val _bells = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val bells: SharedFlow<Unit> = _bells.asSharedFlow()

    private val _nested = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Somebody typed tmux inside tmux and was refused. */
    val nested: SharedFlow<Unit> = _nested.asSharedFlow()
    @Volatile private var enteredAt = NEVER

    val emulator: TerminalEmulator = TerminalEmulatorFactory.create(
        initialRows = 30,
        initialCols = 48,
        defaultForeground = TERMINAL_FOREGROUND,
        defaultBackground = TERMINAL_BACKGROUND,
        onKeyboardInput = ::fromTerminal,
        onBell = { _bells.tryEmit(Unit) },
        onResize = { size -> commands.trySend(Command.Work { it.resize(size.columns, size.rows) }) },
        onClipboardCopy = host::copyFromServer,
        autoDetectUrls = true,
    ).also { it.applyColorScheme(TERMINAL_PALETTE, TERMINAL_FOREGROUND.toArgbInt(), TERMINAL_BACKGROUND.toArgbInt()) }

    /** Input and resizes in order; what is typed without a connection is dropped, never replayed later. */
    private val commands = Channel<Command>(Channel.UNLIMITED)

    private sealed interface Command {
        /** Bytes for whatever is open. */
        class Input(val bytes: ByteArray) : Command
        class Work(val run: (TerminalChannel) -> Unit) : Command

        /** Opens the place what follows is meant for; says whether it did. */
        class Move(val run: () -> Boolean) : Command
        class Arrived(val after: Move) : Command
    }

    private val _strayed = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** A window or pane did not open, and what was typed for it was thrown away. */
    val strayed: SharedFlow<Unit> = _strayed.asSharedFlow()
    private val wake = Channel<Unit>(Channel.CONFLATED)
    private var trust: CompletableDeferred<Boolean>? = null
    private var secret: CompletableDeferred<String?>? = null

    /** Kept only in memory and only while connected, so that a drop needs no new typing. */
    private var password: String? = null
    private var job: Job? = null

    @Volatile private var link: SshLink? = null
    @Volatile private var terminal: TerminalChannel? = null

    /** For a session about to be made. */
    private data class Start(val folder: String, val text: String?, val run: Boolean)

    /** What a person asked for, in one piece: the loop must never see half of it. A session is only made with a [start]. */
    private class Want(val place: TmuxPlace?, val name: String?, val window: String? = null, val start: Start? = null)
    @Volatile private var want: Want? = null

    /** Set when what was open belonged to another tmux or was not there: keys must not land in the next best session. */
    private var choosing = false
    private var gone: String? = null
    @Volatile private var windowId: String? = null
    private var switching = false
    private var clockOffset = 0L
    @Volatile private var heardAt = 0L
    @Volatile private var checkedAt = 0L
    @Volatile private var typedAt = 0L

    /** Counts the taps that lead to another window or pane. */
    private val moves = java.util.concurrent.atomic.AtomicInteger()

    /** Counts them again when they have arrived: what was read in between can name either place. */
    private val places = java.util.concurrent.atomic.AtomicInteger()

    fun connect(session: String? = null) {
        if (job?.isActive == true) {
            if (session != null) switchSession(session) else checkNow()
            return
        }
        shown = null
        want = Want(host.lastPlace(serverId), session)
        choosing = false
        windowId = null
        _session.value = null
        _look.value = null
        job = scope.launch { run() }
    }

    fun disconnect() {
        remember()
        job?.cancel()
        job = null
        password = null
        drop(polite = true)
        _state.value = ConnState.Idle
    }

    /** Releases the native terminal; the object is unusable afterwards. */
    fun close() {
        disconnect()
        emulator.close()
    }

    fun answerTrust(trusted: Boolean) {
        trust?.complete(trusted)
    }

    /** Null means the person gave up. */
    fun answerSecret(text: String?) {
        secret?.complete(text)
    }

    /** Called when the network changed or the screen came back: tries at once, or proves the link is alive. */
    fun checkNow() {
        wake.trySend(Unit)
        proveAlive()
    }

    private fun proveAlive() {
        val current = link ?: return
        if (!_state.value.hasLink) return
        checkedAt = SystemClock.elapsedRealtime()
        scope.launch {
            // On its own: on a dead line it blocks until the abort below, and must not hold up the verdict.
            val probe = scope.async { withContext(Dispatchers.IO) { runCatching { current.answers(PROBE_TIMEOUT) }.getOrDefault(false) } }
            val alive = withTimeoutOrNull(PROBE_TIMEOUT) { probe.await() }
            if (alive != true && link === current) current.abort()
        }
    }

    /** What terminals say about themselves when tmux asks at the beginning; the kinds given on this terminal, and since when it is open. */
    private val given = HashSet<String>()
    @Volatile private var openedAt = NEVER

    /**
     * Keys, and the terminal library's own answers, which are nobody's typing. tmux waits five seconds to hear what the
     * terminal is and wants that once; when it comes later, or was meant for the terminal before, tmux types it into the
     * program. It asks for the size again whenever that changes.
     */
    private fun fromTerminal(bytes: ByteArray) {
        val answers = Tmux.answers(bytes) ?: return send(bytes)
        for (answer in answers) {
            val once = answer.endsWith('c') || answer.startsWith("\u001bP>")
            val wanted = _session.value == null || !once || SystemClock.elapsedRealtime() - openedAt < ANSWERED_WITHIN && synchronized(given) { given.add(answer.take(3)) }
            if (wanted) commands.trySend(Command.Input(answer.toByteArray(Charsets.ISO_8859_1)))
        }
    }

    fun send(bytes: ByteArray) {
        typed++
        if (_scrolled.value) backToLive()
        commands.trySend(Command.Input(bytes))
        val now = SystemClock.elapsedRealtime()
        typedAt = now
        if (bytes.contains('\r'.code.toByte())) enteredAt = now
        // Typing after a quiet while is the moment a dead line would be noticed: ask before the person does.
        if (now - heardAt > QUIET && now - checkedAt > QUIET) proveAlive()
        // Else the answer to what was typed is the proof; a program may also have nothing to say.
        else if (answer?.isActive != true) answer = scope.launch {
            do {
                val typed = typedAt
                delay(PATIENCE)
                if (heardAt < typed && checkedAt < typed) proveAlive()
            } while (typedAt > typed)
        }
    }

    /** tmux takes the wheel as an xterm mouse report and scrolls the pane under it. */
    fun wheel(up: Boolean, column: Int, row: Int, times: Int) {
        val base = _session.value ?: return
        val begins = up && !_scrolled.value
        if (begins) turns.incrementAndGet()
        if (up) _scrolled.value = true
        val report = "\u001b[<${if (up) 64 else 65};$column;${row}M".repeat(times).toByteArray()
        commands.trySend(Command.Input(report))
        wheelSettled?.cancel()
        wheelSettled = scope.launch {
            delay(250)
            refreshWindows()
        }
        // The mark tells the server which scrolled view to end when this phone goes away.
        if (begins) commands.trySend(Command.Work { runBlocking { exec(tmux.markScrolled(base), PROBE_TIMEOUT) } })
    }

    /** The app went out of sight: whoever sits at the computer gets the present back. */
    fun outOfSight() {
        val base = _session.value ?: return
        if (_scrolled.value) scope.launch { exec(tmux.leaveScrolled(base, onlyIfWatched = true), PROBE_TIMEOUT) }
    }

    /** Queued with the input, so what is typed next reaches the program and not tmux. */
    fun backToLive() {
        val base = _session.value ?: return
        // A reading still on its way would bring the old state back.
        wheelSettled?.cancel()
        turns.incrementAndGet()
        _scrolled.value = false
        commands.trySend(Command.Work {
            runBlocking { exec(tmux.backToLive(base), PROBE_TIMEOUT) }
            turns.incrementAndGet()
        })
    }

    fun paste(text: String) = emulator.pasteText(harmless(text))

    /**
     * Types a message and presses Enter. False when another window, pane or terminal was opened in between: there
     * Enter would run whatever stands at the prompt, so it is not pressed at all.
     */
    suspend fun submit(text: String): Boolean {
        if (text.isNotEmpty()) {
            val here = terminal
            val window = windowId
            val before = moves.get()
            paste(text)
            // Claude Code treats an Enter that arrives with the text as part of the paste.
            delay(200)
            if (terminal !== here || moves.get() != before || (window != null && windowId != window)) return false
        }
        emulator.dispatchKey(0, VTermKey.ENTER)
        return true
    }

    suspend fun exec(script: String, timeoutMs: Long = 15_000, openly: Boolean = false): ExecResult? {
        val current = link ?: return null
        val doubt = scope.launch {
            delay(PATIENCE)
            if (SystemClock.elapsedRealtime() - checkedAt > QUIET) proveAlive()
        }
        try {
            return runCatching { current.exec(script, timeoutMs, openly) }.getOrElse {
                if (it is CancellationException) throw it
                null
            }
        } finally {
            doubt.cancel()
        }
    }

    /** For what is read again and again while a screen shows it. */
    val together = Together(scope) { exec(it) }

    /** Who waits for an answer in this tmux; asked only while a screen shows it. */
    val agents = Agents(
        { place, script -> exec(tmux.at(place).script(script)).whole() },
        { place },
        ask = { place, script -> together.ask(tmux.at(place).script(script)).whole() },
    )

    private fun ExecResult?.whole() = this?.takeIf { it.exit == 0 && !it.timedOut }?.output

    /** Grows with everything typed. */
    @Volatile var typed = 0
        private set

    /** File transfer beside the terminal; null without a connection. */
    suspend fun openSftp(): SFTPClient? = link?.openSftp()

    // --- tmux -----------------------------------------------------------------------------------

    /**
     * True when the server listed them.
     * @param aside the question may wait a moment for others
     * @param wait the terminal opened just now, and its session may not be there yet
     */
    suspend fun refreshWindows(aside: Boolean = false, wait: Boolean = false): Boolean {
        val asked = tmux
        val base = _session.value?.takeIf { asked.place == shown } ?: return false
        val turn = turns.get()
        val before = places.get()
        val script = asked.windowsScript(base, wait)
        val result = (if (aside) together.ask(script) else exec(script, openly = wait)) ?: return false
        val list = if (result.exit == 0) asked.parseWindows(result.output) else emptyList()
        // An answer that comes late is about another session or another tmux.
        if (list.isEmpty() || base != _session.value || asked !== tmux || before != places.get()) return false
        _windows.value = list
        _panes.value = if (list.any { it.active && it.panes > 1 && !it.zoomed }) tmux.parsePanes(result.output) else emptyList()
        val active = list.firstOrNull { it.active } ?: return true
        windowId = active.id
        noteWork(list, complete = false)
        if (turn == turns.get()) _scrolled.value = active.scrolled
        return true
    }

    /** Every session on the server; also notices work that ended in the ones not open. */
    suspend fun refreshOverview() {
        val asked = tmux
        val seen = together.ask(asked.overviewScript())?.takeIf { it.exit == 0 }?.let { asked.parseOverview(it.output) } ?: return
        if (asked !== tmux) return
        _sessions.value = seen
        noteWork(seen.sessions.flatMap { it.second }, complete = true)
    }

    /** Reads where else tmux runs, what runs outside of it, and where Claude was used before. */
    suspend fun lookAround() {
        if (!looking.tryLock()) return
        try {
            val said = exec(Elsewhere.script(), 25_000) ?: return
            tmux.parseLook(said.output)?.let { _look.value = it }
        } finally {
            looking.unlock()
        }
    }

    private fun noteWork(list: List<TmuxWindow>, complete: Boolean) {
        val stopped = list.filter { !it.working && wasWorking[it.id] == true }.map { it.id }
        if (complete) wasWorking.keys.retainAll(list.map { it.id }.toSet())
        list.forEach { wasWorking[it.id] = it.working }
        _finished.value = (_finished.value + stopped).filter { id -> id != windowId && wasWorking[id] == false }.toSet()
    }

    fun selectWindow(window: TmuxWindow) {
        val here = tmux
        val base = _session.value ?: return
        if (window.place != here.place) return
        windowId = window.id
        _finished.value -= window.id
        _windows.value = _windows.value.map { it.copy(active = it.id == window.id, bell = it.bell && it.id != window.id) }
        // In the input queue: what is typed right after the tap belongs to the new window.
        val leaving = _scrolled.value
        move { exec(here.selectWindow(base, window.id, leaving), PROBE_TIMEOUT)?.exit == 0 }
    }

    /** @param place the tmux the person was looking at when he was asked; another one may be open by now */
    fun newWindow(folder: String, text: String? = null, run: Boolean = false, name: String? = null, place: TmuxPlace?) {
        if (place != shown || tmux.place != shown) {
            _messages.tryEmit(MOVED)
            return
        }
        val here = tmux
        val base = _session.value
        if (_state.value is ConnState.NoSession) return newSession(freeName(""), folder, text, run, place = null)
        if (base == null) {
            if (text != null) send((Tmux.singleLine(text) + if (run) "\r" else "").toByteArray())
            return
        }
        // In the input queue: a window chosen just before must not come after it, and what is typed next belongs to the new one.
        move { perform(here.newWindow(base, folder, text, run, name)) }
    }

    /** A name for a new session where nothing is open. */
    fun freeName(folder: String) = Tmux.freeName(folder, _look.value?.at(null)?.sessions.orEmpty().map { it.name })

    fun renameWindow(window: TmuxWindow, name: String) = act(window) { it.renameWindow(window.id, name) }
    fun split(window: TmuxWindow, beside: Boolean) = act(window) { it.split(window.id, beside) }
    fun closeLastSplit(window: TmuxWindow) = act(window) { it.closeLastSplit(window.id) }
    fun toggleZoom(window: TmuxWindow) = act(window) { it.toggleZoom(window.id) }
    fun nextPane(window: TmuxWindow) = act(window) { it.nextPane(window.id) }

    /** A tap in a split window picks the pane under the finger; the program in it hears nothing of it. */
    fun click(column: Int, row: Int) {
        val pane = _panes.value.firstOrNull { column - 1 in it.left until it.left + it.width && row - 1 in it.top until it.top + it.height } ?: return
        val here = tmux
        // In the input queue: what is typed right after the tap belongs to that pane.
        move { exec(here.selectPane(pane.id), PROBE_TIMEOUT)?.exit == 0 }
    }

    enum class Drag(val code: Int, val end: Char) { Press(0, 'M'), Move(32, 'M'), Release(0, 'm') }

    /** Pulls a line between panes: tmux moves the one that lies under the press, for everybody who sees the window. */
    fun dragBorder(what: Drag, column: Int, row: Int) {
        if (_session.value == null) return
        commands.trySend(Command.Input("\u001b[<${what.code};$column;$row${what.end}".toByteArray()))
        if (what == Drag.Release) scope.launch {
            delay(200)
            refreshWindows()
        }
    }

    fun closeWindow(window: TmuxWindow) = act(window) { it.closeWindow(window.id) }

    suspend fun sessions(): Pair<List<TmuxSession>, List<TmuxSession>> {
        val asked = tmux
        val result = exec(asked.probeScript()) ?: return emptyList<TmuxSession>() to emptyList()
        val state = asked.parseProbe(result.output)
        return asked.ownSessions(state) to state.sessions
    }

    suspend fun overview(): Overview? = tmux.let { asked -> exec(asked.overviewScript())?.takeIf { it.exit == 0 }?.let { asked.parseOverview(it.output) } }

    /** Joins another session over the same connection, at [window] if given. One that is gone is not made again. */
    fun switchSession(name: String, window: TmuxWindow? = null, place: TmuxPlace? = this.place) {
        if (name == _session.value && place == this.place && want == null && _state.value == ConnState.Connected) {
            window?.let(::selectWindow)
            return
        }
        window?.let { _finished.value -= it.id }
        go(Want(place, name, window?.id))
    }

    private fun go(new: Want) {
        remember()
        want = new
        switching = true
        val current = terminal
        if (current != null) scope.launch(Dispatchers.IO) { current.close() } else wake.trySend(Unit)
    }

    /** Makes a session and joins it; [text] is typed there and only [run] presses Enter. */
    fun newSession(name: String, folder: String, text: String? = null, run: Boolean = false, place: TmuxPlace?) {
        go(Want(place, name, start = Start(folder, text, run)))
    }

    fun renameSession(session: TmuxSession, to: String) {
        val from = session.name
        scope.launch {
            val result = exec(tmux.at(session.place).renameSession(from, to))
            if (result?.exit == 0) {
                host.sessionRenamed(serverId, from, to)
                if (_session.value == from && place == session.place) {
                    _session.value = to
                    remember()
                }
            } else {
                result?.output?.lines()?.lastOrNull()?.let(_messages::tryEmit)
            }
        }
    }

    /** Stops a session and its programs. Leaves it first when it is the open one and there is a [next] to go to. */
    fun endSession(session: TmuxSession, all: List<TmuxSession>, next: String? = null) {
        scope.launch {
            if (session.name == _session.value && session.place == place && next != null) {
                switchSession(next)
                withTimeoutOrNull(10_000) { combine(_session, _state) { name, state -> name == next && state == ConnState.Connected }.first { it } } ?: return@launch
            }
            val result = exec(tmux.at(session.place).endSession(session, all.filter { it.place == session.place }))
            if (result != null && result.exit != 0) result.output.lines().lastOrNull { it.isNotBlank() }?.let(_messages::tryEmit)
            refreshOverview()
        }
    }

    suspend fun history(): String? {
        val here = tmux
        val base = _session.value?.takeIf { here.place == shown } ?: return null
        return exec(here.history(base))?.takeIf { it.exit == 0 }?.output
    }

    suspend fun paneText(): PaneText? {
        val base = _session.value ?: return null
        val said = exec(tmux.paneText(base))?.takeIf { it.exit == 0 }?.output ?: return null
        val (width, alternate) = Regex("""(\d+) (\d)""").matchEntire(said.substringBefore('\n'))?.destructured ?: return null
        return PaneText(said.substringAfter('\n', ""), width.toInt(), alternate == "1")
    }

    /** Where the window lives, whatever is open by now: a question on the screen may be older than the tmux behind it. */
    private fun act(window: TmuxWindow, script: (Tmux) -> String) {
        scope.launch { perform(script(tmux.at(window.place))) }
    }

    private fun move(open: suspend () -> Boolean) {
        moves.incrementAndGet()
        places.incrementAndGet()
        commands.trySend(Command.Move { try { runBlocking { open() } } finally { places.incrementAndGet() } })
    }

    private suspend fun perform(script: String): Boolean {
        val result = exec(script)
        if (result != null && result.exit != 0) result.output.lines().lastOrNull { it.isNotBlank() }?.let(_messages::tryEmit)
        refreshWindows()
        return result?.exit == 0
    }

    /** Where the phone was last, by the server's clock. */
    fun remember() {
        val base = _session.value ?: return
        if (link == null) return
        host.rememberSession(serverId, base, System.currentTimeMillis() / 1000 + clockOffset)
    }

    // --- the loop -------------------------------------------------------------------------------

    private suspend fun run() {
        _state.value = ConnState.Connecting
        var everConnected = false
        var failures = 0
        while (true) {
            val server = host.server(serverId) ?: return fail(Failure.Unreachable)
            // Older calls are answered by this attempt; one that comes during it means another at once.
            while (wake.tryReceive().isSuccess) Unit
            val outcome = try {
                host.connect(server, password, ::askTrust, ::askSecret)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The phone's keystore can refuse to open the vault, for example after its lock was reset.
                return fail(Failure.BadKey, e.message.orEmpty())
            }
            var reason: String? = null
            when (outcome) {
                is ConnectOutcome.Success -> {
                    link = outcome.link
                    outcome.acceptedFingerprint?.let { host.trustHostKey(serverId, it) }
                    val started = SystemClock.elapsedRealtime()
                    val end = try {
                        serve(outcome.link, server) { everConnected = true }
                    } finally {
                        drop(polite = false)
                    }
                    when (end) {
                        End.Finished -> {
                            _windows.value = emptyList()
                            password = null
                            _state.value = ConnState.Ended
                            return
                        }
                        End.AttachFailed -> return
                        End.Lost -> if (SystemClock.elapsedRealtime() - started > STABLE_AFTER) failures = 0
                    }
                }
                is ConnectOutcome.HostKeyMismatch ->
                    return fail(Failure.HostKeyChanged, outcome.newFingerprint, outcome.storedFingerprint)
                ConnectOutcome.HostKeyRejected -> return fail(Failure.HostKeyRejected)
                ConnectOutcome.KeyRefused -> return fail(Failure.KeyRefused)
                is ConnectOutcome.PasswordWanted -> {
                    password = ask(ConnState.AskSecret(null, wrong = outcome.wrong, keyRefused = outcome.keyRefused))
                        ?: return fail(if (outcome.keyRefused) Failure.KeyRefused else Failure.NoPassword)
                    // At once: nothing failed, the server only waits for the answer.
                    continue
                }
                is ConnectOutcome.BadKey -> return fail(Failure.BadKey, outcome.message)
                is ConnectOutcome.Failure -> {
                    // On the very first try a wrong address should say so instead of trying for ever.
                    if (!everConnected && host.isOnline()) return fail(
                        when (outcome.cause) {
                            Reach.NoSuchName -> Failure.NoSuchName
                            Reach.PortClosed -> Failure.PortClosed
                            Reach.Silent -> Failure.Silent
                            Reach.NotSsh -> Failure.NotSsh
                            Reach.Other -> Failure.Unreachable
                        },
                        outcome.message,
                    )
                    reason = outcome.message
                }
            }
            val pause = BACKOFF[failures.coerceAtMost(BACKOFF.lastIndex)]
            failures++
            val offline = !host.isOnline()
            _state.value = ConnState.Reconnecting(SystemClock.elapsedRealtime() + pause, reason, offline)
            if (withTimeoutOrNull(pause) { wake.receive() } != null) failures = 0
            _state.value = ConnState.Reconnecting(null, reason, !host.isOnline())
        }
    }

    private enum class End { Finished, Lost, AttachFailed }

    /** Runs terminals over [current] until the link or the last terminal ends. */
    private suspend fun serve(current: SshLink, server: WorkspaceEntity, onConnected: () -> Unit): End {
        while (true) {
            switching = false
            var ask = want
            if (ask != null) {
                change(ask.place)
                windowId = ask.window
            }
            val here = tmux
            // For this question, the terminal and the list of its windows.
            current.ahead(3)
            val probe = try {
                current.exec(here.probeScript(), if (here.place == null) PROBE_LIMIT else PLACE_LIMIT, openly = true)
            } catch (_: java.io.IOException) {
                return End.Lost
            }
            // Somebody chose something else meanwhile.
            if (want !== ask) continue
            val state = here.parseProbe(probe.output)
            // An answer cut short must not pass for a server without tmux.
            if (here.place == null && (probe.timedOut || !state.installed && !state.missing)) return End.Lost
            val own = here.ownSessions(state)
            if (state.now > 0) clockOffset = state.now - System.currentTimeMillis() / 1000
            // Without a tap nobody is led into a session he did not have open: not after a drop, and not into another
            // user's tmux because it was open here once.
            val known = if (choosing) null else _session.value ?: host.lastSession(serverId)?.first?.takeIf { here.place?.user != null }
            val expected = if (ask?.start != null) null else ask?.name ?: known
            val missing = expected != null && own.isNotEmpty() && own.none { it.name == expected }
            if (if (here.place != null) probe.timedOut || own.isEmpty() || missing else state.installed && missing) {
                leave(ask, expected)
                continue
            }
            if (state.installed && ask?.start == null && (own.isEmpty() || choosing && ask == null)) {
                noSession(state)
                onConnected()
                scope.launch { lookAround() }
                // Also joins what somebody starts on a computer meanwhile, unless a choice is awaited.
                withTimeoutOrNull(NO_SESSION_POLL) { wake.receive() }
                if (!current.isOpen) return End.Lost
                continue
            }
            val plan = here.plan(
                state,
                // A new one never turns out to be an old one: what was to be started there would be lost.
                if (ask?.start != null) ask.name?.let { Tmux.unused(it, own.map { s -> s.name }) } else ask?.name,
                // After a drop the same session wins over a more recently used one.
                _session.value?.let { it to Long.MAX_VALUE } ?: host.lastSession(serverId),
                windowId,
                ask?.start?.folder ?: server.defaultCwd,
                ask?.start?.text,
                ask?.start?.run == true,
            )
            // From here on only a join: when the line drops after the command was started, it must not start again.
            if (ask?.start != null && plan is AttachPlan.Tmux) Want(here.place, plan.session).let { join ->
                if (want === ask) want = join
                ask = join
            }
            val channel = try {
                if (plan.prepare.isNotBlank()) {
                    val prepared = current.exec(plan.prepare)
                    if (prepared.exit == 1) {
                        if (here.place != null) {
                            leave(ask, ask?.name ?: _session.value)
                            continue
                        }
                        fail(Failure.Attach, prepared.output)
                        return End.AttachFailed
                    }
                }
                val size = emulator.dimensions
                current.openTerminal(plan.command, size.columns, size.rows).also {
                    val now = emulator.dimensions
                    // Writes to the network, which Android forbids on the main thread.
                    if (now.columns != size.columns || now.rows != size.rows) withContext(Dispatchers.IO) { it.resize(now.columns, now.rows) }
                }
            } catch (_: java.io.IOException) {
                return End.Lost
            }
            _hasTmux.value = plan is AttachPlan.Tmux
            shown = here.place
            _session.value = (plan as? AttachPlan.Tmux)?.session
            choosing = false
            synchronized(given) { given.clear() }
            openedAt = SystemClock.elapsedRealtime()
            terminal = channel
            while (commands.tryReceive().isSuccess) Unit
            // A choice made while the terminal opened came too early to close it.
            if (want === ask) want = null
            if (want != null) withContext(Dispatchers.IO) { channel.close() }
            onConnected()
            _state.value = ConnState.Connected
            remember()
            host.rememberPlace(serverId, here.place)
            val lost = pump(current, channel)
            terminal = null
            if (want != null) continue
            remember()
            if (lost) return End.Lost
            // The last program ended: with nothing left to join, the next round offers a new start.
            val left = (if (plan is AttachPlan.Tmux) runCatching { current.exec(here.probeScript(), if (here.place == null) PROBE_LIMIT else PLACE_LIMIT) }.getOrNull() else null) ?: return End.Finished
            val nothing = here.parseProbe(left.output).let { here.ownSessions(it).isEmpty() && (here.place != null || it.installed) }
            if (here.place != null && (left.timedOut || nothing)) leave(null, _session.value)
            else if (left.timedOut || !nothing) return End.Finished
        }
    }

    /** What was asked for or open is not there. Back to the usual tmux, but into none of its sessions. */
    private fun leave(ask: Want?, name: String?) {
        if (want === ask) want = null
        change(null)
        host.rememberPlace(serverId, null)
        choosing = true
        gone = name
    }

    /** Window numbers mean something else there. */
    private fun change(place: TmuxPlace?) {
        if (place == tmux.place) return
        tmux = tmux.at(place)
        windowId = null
        wasWorking.clear()
        _finished.value = emptySet()
        _windows.value = emptyList()
        _panes.value = emptyList()
        _sessions.value = null
    }

    private fun noSession(state: TmuxState) {
        val shown = _state.value as? ConnState.NoSession
        if (shown != null) {
            if (choosing) _state.value = ConnState.NoSession(gone, restarted = false, choose = true)
            return
        }
        val last = host.lastSession(serverId)
        val restarted = last != null && last.second != Long.MAX_VALUE && state.upSeconds != null && state.now - state.upSeconds > last.second
        val lost = _session.value ?: last?.first
        _hasTmux.value = true
        this.shown = null
        _session.value = null
        _windows.value = emptyList()
        _panes.value = emptyList()
        _sessions.value = null
        _scrolled.value = false
        windowId = null
        emulator.clearScreen()
        _state.value = if (choosing) ConnState.NoSession(gone, restarted = false, choose = true) else ConnState.NoSession(lost, restarted)
    }

    /** Copies both directions until the terminal ends; true when the connection went away under it. */
    private suspend fun pump(current: SshLink, channel: TerminalChannel): Boolean = coroutineScope {
        val listed = CompletableDeferred<Unit>()
        val writer = launch(Dispatchers.IO) {
            // Under load the phone's session comes later than the terminal; before that no window can be opened in it.
            suspend fun ready() = withTimeoutOrNull(PROBE_TIMEOUT) { listed.await() }
            // Set while the last tap led nowhere: what was typed after it must not reach the place left before.
            var astray: Command.Move? = null
            for (command in commands) when (command) {
                is Command.Input -> if (astray == null) runCatching { channel.write(command.bytes) }
                is Command.Work -> runCatching { command.run(channel) }
                is Command.Arrived -> if (astray === command.after) astray = null
                is Command.Move -> if (runCatching { ready(); command.run() }.getOrDefault(false)) {
                    astray = null
                    // While it waited here, somebody may have read the place before it.
                    launch { refreshWindows() }
                } else {
                    astray = command
                    // Belongs to the writer: when the terminal ends, this list never comes and nobody may wait for it.
                    launch {
                        // Typing goes on once the screen shows again where it goes.
                        while (!refreshWindows()) delay(500)
                        _strayed.tryEmit(Unit)
                        commands.trySend(Command.Arrived(command))
                    }
                }
            }
        }
        val refresher = launch {
            // tmux needs a moment to make the phone's session.
            try {
                repeat(20) {
                    if (refreshWindows(wait = it == 0)) return@launch
                    delay(100)
                }
            } finally {
                listed.complete(Unit)
            }
        }
        val failed = withContext(Dispatchers.IO) {
            val closer = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                try {
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    // Unblocks the read below when the whole connection is cancelled.
                    kotlin.concurrent.thread(isDaemon = true) { channel.close() }
                }
            }
            val buffer = ByteArray(32 * 1024)
            val rows = MarkedRows { emulator.dimensions.columns }
            var tail = ""
            val error = runCatching {
                while (true) {
                    val n = channel.read(buffer)
                    if (n < 0) break
                    heardAt = SystemClock.elapsedRealtime()
                    if (n > 0) {
                        rows.pass(buffer, n)
                        if (rows.size > 0) emulator.writeInput(rows.bytes, 0, rows.size)
                    }
                    // Only right after Enter: the same words may come back later when tmux redraws a window.
                    if (heardAt - enteredAt > NESTED_WITHIN) tail = ""
                    else {
                        tail += String(buffer, 0, n, Charsets.ISO_8859_1)
                        if (Tmux.refusesNesting(tail)) {
                            // Said once; the same words must not be found again in what is kept.
                            enteredAt = NEVER
                            tail = ""
                            _nested.tryEmit(Unit)
                        }
                        tail = tail.takeLast(400)
                    }
                }
            }.isFailure
            channel.awaitExit()
            closer.cancel()
            error || !current.isOpen || channel.exitStatus == null
        }
        writer.cancel()
        refresher.cancel()
        failed
    }

    private suspend fun askTrust(fingerprint: String): Boolean {
        val answer = CompletableDeferred<Boolean>()
        trust = answer
        _state.value = ConnState.AskTrust(fingerprint)
        return try {
            answer.await().also { if (it) _state.value = ConnState.Connecting }
        } finally {
            trust = null
        }
    }

    private suspend fun askSecret(question: String, visible: Boolean): String? = ask(ConnState.AskSecret(question, visible))

    private suspend fun ask(question: ConnState.AskSecret): String? {
        val answer = CompletableDeferred<String?>()
        secret = answer
        _state.value = question
        return try {
            answer.await().also { if (it != null) _state.value = ConnState.Connecting }
        } finally {
            secret = null
        }
    }

    private fun fail(why: Failure, detail: String = "", stored: String = "") {
        password = null
        _state.value = ConnState.Failed(why, detail, stored)
    }

    private fun drop(polite: Boolean) {
        val old = link
        link = null
        terminal = null
        if (polite) old?.close() else old?.abort()
    }

    companion object {
        private const val PROBE_TIMEOUT = 4_000L
        private const val QUIET = 5_000L

        /** How long an answer may take before the line is asked for a sign of life. */
        private const val PATIENCE = 3_000L
        private const val STABLE_AFTER = 10_000L
        private const val MOVED = "Another tmux is open by now. Nothing was started."
        private const val PROBE_LIMIT = 15_000L

        /** Another user can hold his tmux up for as long as he likes. */
        private const val PLACE_LIMIT = 8_000L
        private const val NO_SESSION_POLL = 15_000L
        private const val NESTED_WITHIN = 3_000L

        /** A second less than tmux waits, for the way there. */
        private const val ANSWERED_WITHIN = 4_000L
        private const val NEVER = Long.MIN_VALUE / 2
        private val BACKOFF = longArrayOf(300, 1_000, 2_000, 4_000, 8_000, 15_000, 30_000, 60_000)

        val TERMINAL_BACKGROUND = Color(0xFF0B0E13)
        val TERMINAL_FOREGROUND = Color(0xFFD7DDE5)
        private val TERMINAL_PALETTE = longArrayOf(
            0xFF1B212B, 0xFFE5686B, 0xFF6CC38F, 0xFFD9A94E, 0xFF6BA3E8, 0xFFB58BE0, 0xFF5FBFC4, 0xFFC3CBD6,
            0xFF6B7686, 0xFFFF8A8C, 0xFF8CDDAB, 0xFFF0C674, 0xFF8FBEF7, 0xFFCFA9F5, 0xFF82D9DD, 0xFFF3F6FA,
        ).map { it.toInt() }.toIntArray()

        private fun Color.toArgbInt(): Int =
            (0xFF shl 24) or ((red * 255 + .5f).toInt() shl 16) or ((green * 255 + .5f).toInt() shl 8) or (blue * 255 + .5f).toInt()
    }
}
