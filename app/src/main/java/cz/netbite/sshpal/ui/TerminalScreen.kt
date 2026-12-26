package cz.netbite.sshpal.ui

import android.Manifest
import android.content.ClipboardManager
import android.graphics.Typeface
import android.view.KeyEvent
import android.view.ViewGroup
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.res.ResourcesCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import cz.netbite.sshpal.R
import cz.netbite.sshpal.SshPalApp
import cz.netbite.sshpal.data.WorkspaceEntity
import cz.netbite.sshpal.files.Folders
import cz.netbite.sshpal.files.Place
import cz.netbite.sshpal.monitor.problemsOf
import cz.netbite.sshpal.term.ConnState
import cz.netbite.sshpal.term.Failure
import cz.netbite.sshpal.term.Overview
import cz.netbite.sshpal.term.PaneBorder
import cz.netbite.sshpal.term.ServerConnection
import cz.netbite.sshpal.term.TmuxPane
import cz.netbite.sshpal.term.TmuxSession
import cz.netbite.sshpal.term.Look
import cz.netbite.sshpal.term.TmuxPlace
import cz.netbite.sshpal.term.TmuxWindow
import cz.netbite.sshpal.term.Together
import cz.netbite.sshpal.term.bordersOf
import cz.netbite.sshpal.ui.festive.LocalSeason
import cz.netbite.sshpal.ui.festive.Season
import cz.netbite.sshpal.ui.festive.barLights
import cz.netbite.sshpal.ui.theme.MonoSmall
import cz.netbite.sshpal.ui.theme.status
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import org.connectbot.terminal.Terminal
import org.connectbot.terminal.VTermKey
import kotlin.math.abs

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TerminalScreen(app: SshPalApp, nav: Navigator, serverId: Long) {
    val context = LocalContext.current
    val host = LocalView.current
    val connection = remember(serverId) { app.connections.get(serverId) }
    val server by app.repository.dao.observe(serverId).collectAsStateWithLifecycle(null)
    val commands by app.repository.dao.observeCommands(serverId).collectAsStateWithLifecycle(emptyList())
    val state by connection.state.collectAsStateWithLifecycle()
    val windows by connection.windows.collectAsStateWithLifecycle()
    val finished by connection.finished.collectAsStateWithLifecycle()
    val overview by connection.sessionsSeen.collectAsStateWithLifecycle()
    val session by connection.session.collectAsStateWithLifecycle()
    /** Sessions that have a tab here: those somebody opened. */
    var opened by remember(serverId) { mutableStateOf(app.settings.openTabs(serverId, connection.place)) }
    /** Its tab was closed while it was open; it stays so for the moment until another session is. */
    var leaving by remember(serverId) { mutableStateOf<String?>(null) }
    LaunchedEffect(session, overview) {
        // Just after a change to another tmux the list may still be that of the last one.
        val names = overview?.sessions.orEmpty().map { it.first }.takeIf { all -> all.all { it.place == connection.place } }.orEmpty().map { it.name }
        app.settings.sessionsSeen(serverId, connection.place, names)
        if (session != leaving) leaving = null
        session?.let { if (it != leaving && (it in names || names.isEmpty())) app.settings.openTab(serverId, connection.place, it) }
        opened = app.settings.openTabs(serverId, connection.place)
    }
    fun putAway(name: String) {
        // The open one gives way to the tab used last; it can only go when there is one.
        if (name == session) {
            val next = nextTab(overview, name, opened) ?: return
            connection.switchSession(next.name, place = next.place)
            leaving = name
        }
        app.settings.closeTab(serverId, connection.place, name)
        opened = opened - name
    }
    val hasTmux by connection.hasTmux.collectAsStateWithLifecycle()
    val scrolled by connection.scrolled.collectAsStateWithLifecycle()
    val panes by connection.panes.collectAsStateWithLifecycle()
    val monitor = remember(serverId) { app.monitors.get(serverId) }
    val monitorState by monitor.state.collectAsStateWithLifecycle()
    val settings by app.settings.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var menu by remember { mutableStateOf<TerminalMenu?>(null) }
    var composer by remember { mutableStateOf(app.settings.composerOpen) }
    var draft by remember(serverId) { mutableStateOf(app.settings.draft(serverId)) }

    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(serverId) {
        if (connection.state.value.let { it == ConnState.Idle }) app.connections.open(serverId)
        app.settings.openServer = serverId
        connection.state.first { it.hasLink }
        if (Build.VERSION.SDK_INT >= 33) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(serverId) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            launch {
                // Fills the badge; watching goes on only on the monitor's own screen.
                connection.state.first { it.hasLink }
                monitor.once()
            }
            while (true) {
                if (connection.state.value == ConnState.Connected) coroutineScope {
                    launch { connection.refreshWindows(aside = true) }
                    launch { connection.refreshOverview() }
                }
                Together.beat()
            }
        }
    }
    DisposableEffect(serverId) {
        onDispose {
            connection.remember()
            app.settings.saveDraft(serverId, draft)
            // It belongs to the terminal, and would stay open over the page that comes.
            context.getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(host.windowToken, 0)
        }
    }
    LaunchedEffect(serverId) { connection.messages.collect { snackbar.showSnackbar(it.take(200)) } }
        LaunchedEffect(serverId) { connection.nested.collect { menu = TerminalMenu.Sessions(nested = true) } }
    val borders = remember(panes) { bordersOf(panes) }
    val divided = borders.isNotEmpty() && menu == null
    LaunchedEffect(divided) {
        if (!divided || app.settings.paneTipSeen) return@LaunchedEffect
        delay(800)
        snackbar.showSnackbar(context.getString(R.string.pane_tip), withDismissAction = true, duration = SnackbarDuration.Long)
        app.settings.paneTipSeen = true
    }
    LaunchedEffect(hasTmux) { if (!hasTmux) snackbar.showSnackbar(context.getString(R.string.no_tmux_installed)) }
    LaunchedEffect(serverId) {
        app.typedNotice.collect { if (it) { app.typedNotice.value = false; snackbar.showSnackbar(context.getString(R.string.typed_not_run)) } }
    }

    val typist = remember(serverId) { Typist(connection.emulator, StickyModifiers()) }
    LaunchedEffect(typist) {
        connection.strayed.collect {
            typist.onAside()
            launch { snackbar.showSnackbar(context.getString(R.string.typed_for_nothing)) }
        }
    }
    val guard = remember(typist) { PasteGuard(connection, scope, typist::insert).also { typist.onLines = it::paste } }
    val marks = remember(serverId) { Marks(MouseSelection(connection.emulator)) }
    val hardware = hardwareKeyboard()
    var keysAnyway by remember(hardware) { mutableStateOf(false) }
    var shortcuts by remember { mutableStateOf(false) }
    val large = largeScreen()
    val fontSize = settings.textSize(large)
    fun size(new: Float) = app.settings.update { it.withTextSize(large, new.coerceIn(MIN_FONT, MAX_FONT)) }
    var keyboard by remember { mutableStateOf(false) }
    val imeVisible = WindowInsets.isImeVisible
    val composerFocus = remember { FocusRequester() }
    val shell = windows.firstOrNull { it.active }?.isShell ?: !hasTmux
    val badge = remember(monitorState) { problemsOf(context, monitorState).size }

    val desk = remember(connection) { app.desks.get(serverId) }
    /** Where the person was when the upload began; a path must not land in another program. */
    var attachedIn by remember { mutableStateOf<Pair<String, TmuxPlace?>?>(null) }
    fun here() = windows.firstOrNull { it.active }?.let { it.id to it.place }
    fun give(path: String) = if (composer) draft = withPath(draft, path) else typist.insert("$path ")

    fun paste() {
        val text = context.getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(context)
        if (text.isNullOrEmpty()) scope.launch { snackbar.showSnackbar(context.getString(R.string.nothing_to_paste)) }
        else if (composer) draft += text
        else guard.paste(text.toString())
    }

    /** Claude Code takes Ctrl+J as a new line; a shell would run the command, but continues after a backslash. */
    fun newline() {
        if (shell) {
            typist.character('\\'.code)
            typist.key(VTermKey.ENTER)
        } else typist.character('\n'.code)
    }
    val lines by rememberUpdatedState({ newline() })
    LaunchedEffect(typist) { typist.onNewline = { lines() } }
    // What was typed in another window, or into a line that broke, lies no longer before the cursor.
    LaunchedEffect(here(), session, state == ConnState.Connected) { typist.onAside() }

    fun compose(open: Boolean) {
        composer = open
        app.settings.composerOpen = open
        keyboard = !open && !hardware
        if (open) scope.launch { delay(60); runCatching { composerFocus.requestFocus() } }
    }

    val uris = LocalUriHandler.current
    val links = remember(serverId) {
        LinkDoor(context, uris, { app.drawers.get(serverId).things.value }, { nav.open(Route.Files(serverId, Place.View(it.target))) }) { text -> scope.launch { snackbar.showSnackbar(context.getString(text)) } }
    }
    links.asked?.let { link -> LinkSheet(link, links::open, { links.copy(link) }) { links.asked = null } }

    var tip by remember { mutableStateOf(!app.settings.typingTipSeen) }
    fun hideTip() {
        tip = false
        app.settings.typingTipSeen = true
    }

    fun shortcut(e: KeyEvent): Boolean {
        val which = shortcutOf(e) ?: return false
        if (which == Shortcut.Copy && composer && !marks.any) return false
        if (e.repeatCount > 0 && which != Shortcut.Larger && which != Shortcut.Smaller) return true
        fun window(step: Int) = windows.indexOfFirst { it.active }.takeIf { it >= 0 }?.let { connection.selectWindow(windows[(it + step).mod(windows.size)]) }
        when (which) {
            Shortcut.Copy -> if (!marks.copy(context)) scope.launch { snackbar.showSnackbar(context.getString(R.string.nothing_marked)) }
            Shortcut.Paste -> paste()
            Shortcut.NextWindow -> window(1)
            Shortcut.PreviousWindow -> window(-1)
            Shortcut.Window -> windows.getOrNull(e.keyCode - KeyEvent.KEYCODE_1)?.let(connection::selectWindow)
            Shortcut.NewWindow -> if (state.hasLink) connection.newWindow(windows.firstOrNull { it.active }?.path ?: server?.defaultCwd.orEmpty(), place = connection.place)
            Shortcut.Larger -> size(fontSize + 1)
            Shortcut.Smaller -> size(fontSize - 1)
            Shortcut.Message -> compose(!composer)
            Shortcut.List -> shortcuts = true
        }
        return true
    }

    Column(
        Modifier.fillMaxSize().onPreviewKeyEvent { it.type == KeyEventType.KeyDown && shortcut(it.nativeKeyEvent) }.background(MaterialTheme.colorScheme.surfaceContainerLow)
            .windowInsetsPadding(WindowInsets.displayCutout).statusBarsPadding().navigationBarsPadding().imePadding(),
    ) {
        TerminalTopBar(
            server?.name.orEmpty(), state, session, badge,
            compact = imeVisible,
            onBack = nav::back,
            onSessions = { if (hasTmux && session != null) menu = TerminalMenu.Sessions() },
            onMonitor = { nav.show(Route.Monitor(serverId)) },
            onMenu = { menu = TerminalMenu.Main },
            drawer = { DrawerButton(app, serverId) { nav.open(Route.Drawer(serverId)) } },
        )
        if (hasTmux && session != null) {
            val row = rememberTabRow(tabsOf(windows, overview, session.orEmpty(), opened), finished, settings.tabsFirst, { menu != null || shortcuts }) { connection.typed to draft }
            WindowTabs(
                row.shown, row, finished, server?.startCommand.orEmpty(), connection.place,
                onSelect = connection::selectWindow,
                onMenu = { menu = TerminalMenu.Window(it) },
                onSession = { s, w -> connection.switchSession(s.name, w, s.place) },
                onSessionMenu = { menu = TerminalMenu.Session(it) },
                onStart = { command -> connection.newWindow(server?.defaultCwd.orEmpty(), command, run = true, place = connection.place) },
                onNew = { menu = TerminalMenu.NewWindow },
                waiting = overview?.sessions.orEmpty().any { (s, inside) -> s.name != session && s.name !in opened && stateOf(inside, finished).needsYou },
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth().background(ServerConnection.TERMINAL_BACKGROUND)) {
            AnswerSpace(connection) { TerminalPane(
                connection, fontSize, scrollable = hasTmux && session != null,
                keyboardEnabled = !composer, keyboard = keyboard && !composer, hardware = hardware, typist = typist, marks = marks, panes = panes, borders = borders,
                onKey = { shortcut(it) },
                onKeyboard = { keyboard = it && !hardware },
                onFontSize = { size(it) },
                onPaste = ::paste,
                links = links,
            ) }
            Column(Modifier.align(Alignment.TopCenter).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                StateStrip(state, onRetry = connection::checkNow)
            }
            if (scrolled && state == ConnState.Connected) {
                Surface(
                    onClick = connection::backToLive,
                    shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(12.dp).testTag("live"),
                ) {
                    Text(
                        "↓ " + stringResource(R.string.back_to_live),
                        color = MaterialTheme.colorScheme.onPrimaryContainer, style = MaterialTheme.typography.labelLarge,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                    )
                }
            }
            (state as? ConnState.NoSession)?.let { none ->
                val look by connection.look.collectAsStateWithLifecycle()
                NoSessionPanel(none, server, look, desk.folders, onJoin = { place, s -> connection.switchSession(s.name, place = place) }) { folder, text ->
                    connection.newSession(connection.freeName(if (text == RESUME) folder else ""), folder, text, run = true, place = null)
                }
            }
            ConnectionProblem(
                state, server,
                onRetry = { app.connections.open(serverId) },
                onEdit = { nav.open(Route.EditServer(serverId)) },
                onForgetHostKey = {
                    scope.launch {
                        app.repository.dao.setHostKey(serverId, null)
                        app.connections.open(serverId)
                    }
                },
            )
            TransferEnd(desk, snackbar) { paths, folder ->
                if (composer || attachedIn == here()) {
                    give(paths)
                    snackbar.showSnackbar(context.getString(R.string.sent_to, folder))
                } else if (snackbar.showSnackbar(context.getString(R.string.sent_other_window, folder), context.getString(R.string.type_here), withDismissAction = true) == SnackbarResult.ActionPerformed) give(paths)
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
        }
        TransferStrip(desk.transfers)
        SetupUnderTerminal(app, nav, serverId, connection) { if (it.isNotEmpty()) draft = if (draft.isBlank()) it else "$draft\n$it"; compose(true) }
        // Without a session there is nothing to type into.
        val typing = state !is ConnState.NoSession
        if (composer && typing) {
            Composer(
                draft, { draft = it }, Modifier.focusRequester(composerFocus), focusShowsKeyboard = !hardware,
                enabled = state == ConnState.Connected,
                onAttach = { menu = TerminalMenu.Attach },
                onInsert = { connection.paste(draft); draft = "" },
                onSend = {
                    val text = draft
                    draft = ""
                    scope.launch {
                        if (!connection.submit(text)) snackbar.showSnackbar(context.getString(R.string.typed_without_enter))
                    }
                },
            )
        }
        if (typing && tip && imeVisible && !composer && !hardware) TypingTip({ hideTip(); compose(true) }, { hideTip() })
        if (typing && (!hardware || keysAnyway || imeVisible)) KeyRows(
            typist, imeVisible, composer, remember(settings.rowKeys) { RowKeys.read(settings.rowKeys) }, { nav.open(Route.Keys) },
            onNewline = { if (composer) draft += "\n" else newline() },
            onPaste = ::paste,
            onComposer = { compose(!composer) },
            onKeyboard = {
                if (composer && !imeVisible) runCatching { composerFocus.requestFocus() }
                keyboard = !imeVisible
                if (composer) app.showKeyboard(context, !imeVisible)
            },
        )
        if (typing && hardware) KeyboardStrip(keysAnyway, { keysAnyway = !keysAnyway }, { compose(!composer) }, { shortcuts = true })
    }
    PasteQuestion(guard)
    if (shortcuts) ShortcutsDialog { shortcuts = false }

    (state as? ConnState.AskTrust)?.let { ask ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text(stringResource(R.string.trust_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.trust_text, server?.host.orEmpty()))
                    SelectionContainer { Text(ask.fingerprint, style = MonoSmall) }
                    Text(stringResource(R.string.trust_check))
                    SelectionContainer { Text("ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub", style = MonoSmall) }
                }
            },
            confirmButton = { Button({ connection.answerTrust(true) }) { Text(stringResource(R.string.trust)) } },
            dismissButton = { TextButton({ connection.answerTrust(false) }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    (state as? ConnState.AskSecret)?.let { ask ->
        val lines = listOfNotNull(
            stringResource(R.string.password_wrong).takeIf { ask.wrong },
            stringResource(R.string.password_key_refused).takeIf { ask.keyRefused && !ask.wrong },
            ask.question ?: stringResource(R.string.password_kept),
        )
        SecretDialog(
            stringResource(R.string.password_title, server?.address.orEmpty()), lines.joinToString("\n\n"), stringResource(R.string.connect),
            visible = ask.visible, label = stringResource(if (ask.question == null) R.string.password else R.string.answer),
            onDismiss = { connection.answerSecret(null) }, onDone = connection::answerSecret,
        )
    }

    menu?.let { open ->
        TerminalMenus(app, open, connection, server, commands, windows, session, fontSize, opened, ::putAway, { menu = it }, onFiles = { nav.open(Route.Files(serverId, it)) }, onAttach = { attachedIn = here(); desk.transfers.upload(it, null) }) {
            app.connections.disconnect(serverId)
            nav.back()
        }
    }
}

@Composable
fun TerminalTopBar(
    name: String,
    state: ConnState,
    session: String?,
    problems: Int,
    compact: Boolean,
    onBack: () -> Unit,
    onSessions: () -> Unit,
    onMonitor: () -> Unit,
    onMenu: () -> Unit,
    drawer: @Composable () -> Unit = {},
) {
    // The bar keeps its height, so with large text its words grow only as far as they fit, and the monitor becomes its picture.
    val large = LocalDensity.current.fontScale
    val roomy = large < 1.3f
    val scale = large.coerceAtMost(1.2f) / large
    Row(Modifier.fillMaxWidth().height(if (compact) 40.dp else 48.dp).barLights(LocalSeason.current != Season.None), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back), tint = MaterialTheme.colorScheme.onSurface) }
        Row(
            Modifier.weight(1f).clip(RoundedCornerShape(8.dp))
                .combinedClickable(onClickLabel = stringResource(R.string.sessions), onClick = onSessions).padding(vertical = if (roomy) 6.dp else 0.dp, horizontal = 4.dp)
                .testTag("title"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Dot(
                when (state) {
                    ConnState.Connected, is ConnState.NoSession -> MaterialTheme.status.fine
                    is ConnState.Failed -> MaterialTheme.status.bad
                    ConnState.Idle, ConnState.Ended -> MaterialTheme.status.quiet
                    else -> MaterialTheme.status.warn
                },
            )
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleSmall.let { it.copy(fontSize = it.fontSize * scale, lineHeight = it.lineHeight * scale) }, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val word = when (state) {
                    // The dot says that it is connected; which tmux session is open says nothing else on this screen.
                    ConnState.Connected -> session?.let { "tmux  $it" } ?: stringResource(R.string.state_connected)
                    is ConnState.NoSession -> stringResource(R.string.state_connected)
                    is ConnState.Reconnecting -> stringResource(R.string.state_reconnecting)
                    ConnState.Connecting, is ConnState.AskTrust, is ConnState.AskSecret -> stringResource(R.string.state_connecting)
                    else -> stringResource(R.string.state_failed)
                }
                // The low bar over an open keyboard has room for one line; the dot still tells the state.
                if (!compact) Text(
                    word,
                    style = MaterialTheme.typography.bodySmall.let { it.copy(fontSize = it.fontSize * scale, lineHeight = it.lineHeight * scale) },
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        drawer()
        val spoken = if (problems > 0) pluralStringResource(R.plurals.monitor_problems, problems, problems) else stringResource(R.string.monitor)
        // The finger has the whole height of the bar.
        Box(Modifier.fillMaxHeight().combinedClickable(onClick = onMonitor).semantics(mergeDescendants = true) { contentDescription = spoken }, Alignment.Center) {
            Row(
                Modifier.height(36.dp).clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (roomy) Text(stringResource(R.string.monitor), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                else Icon(Icons.Outlined.MonitorHeart, null, tint = MaterialTheme.colorScheme.primary)
                if (problems > 0) Badge { Text("$problems") }
            }
        }
        IconButton(onMenu) { Icon(Icons.Default.MoreVert, stringResource(R.string.more), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** Ids repeat from one tmux to the next, and two equal keys would end the app. */
private fun keyOf(place: TmuxPlace?, id: String) = if (place == null) id else "${place.socket}:$id"

sealed interface Tab {
    val key: String

    /** [session] is told when more than one session has a tab. */
    data class Window(val window: TmuxWindow, val session: String? = null, override val key: String = keyOf(window.place, window.id)) : Tab

    /** Another running session, folded into one tab. */
    data class Session(val session: TmuxSession, val windows: List<TmuxWindow>, override val key: String = keyOf(session.place, session.id)) : Tab {
        /** The session's name stands over it. */
        val label: String get() = (windows.firstOrNull { it.active } ?: windows.firstOrNull())?.label ?: session.name
    }
}

/**
 * The open session's windows, and the other sessions in the order they were made, so that switching
 * unfolds one and folds another without moving anything. A session has a tab when somebody opened it: [opened].
 */
fun tabsOf(windows: List<TmuxWindow>, overview: Overview?, current: String, opened: Set<String>): List<Tab> {
    val alone = overview == null || overview.sessions.none { it.first.name != current && it.first.name in opened }
    val open = windows.map { Tab.Window(it, current.takeIf { !alone }) }
    if (overview == null) return open
    val sessions = overview.sessions.sortedBy { it.first.id.drop(1).toIntOrNull() ?: 0 }
    if (sessions.none { it.first.name == current }) return open
    return sessions.flatMap { (s, inside) ->
        if (s.name == current) open else if (s.name in opened) listOf(Tab.Session(s, inside)) else emptyList()
    }
}

/** What opens when the tab of [name] goes: the session with a tab that was used last. */
fun nextTab(overview: Overview?, name: String, opened: Set<String>): TmuxSession? =
    overview?.sessions.orEmpty().map { it.first }.filter { it.name != name && it.name in opened }.maxByOrNull { it.activity }

/** Browser-like tabs: the open one runs into the terminal below it and carries the menu of its window. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun WindowTabs(
    tabs: List<Tab>,
    row: TabRow,
    finished: Set<String>,
    startCommand: String,
    place: TmuxPlace?,
    onSelect: (TmuxWindow) -> Unit,
    onMenu: (TmuxWindow) -> Unit,
    /** The window is the one that needs the person, null when none does. */
    onSession: (TmuxSession, TmuxWindow?) -> Unit,
    onSessionMenu: (TmuxSession) -> Unit,
    onStart: (String?) -> Unit,
    onNew: () -> Unit,
    /** Something without a tab needs the person. */
    waiting: Boolean = false,
) {
    ShowOpenTab(tabs, row)
    // What it offers was meant for the tmux that was open then.
    var offer by remember(place) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.Bottom) {
        BoxWithConstraints(Modifier.weight(1f).guard(row)) {
            // A few tabs share the room; more of them keep a readable width and scroll.
            val room = maxWidth - 6.dp
            val fair = room / tabs.size.coerceAtLeast(1)
            val open = fair.coerceIn(150.dp.coerceAtMost(room), 210.dp.coerceAtLeast(150.dp.coerceAtMost(room)))
            val each = ((room - open) / (tabs.size - 1).coerceAtLeast(1)).coerceIn(104.dp, 210.dp)
            LazyRow(state = row.list, contentPadding = PaddingValues(start = 6.dp)) {
                itemsIndexed(tabs, key = { _, t -> t.key }) { i, tab ->
                    val before = tabs.getOrNull(i - 1)
                    Row(if (row.sorts) Modifier.animateItem() else Modifier, verticalAlignment = Alignment.CenterVertically) {
                        // A line where one session ends and another begins.
                        if (before != null && (before is Tab.Session || tab is Tab.Session)) {
                            Box(Modifier.padding(end = 1.dp).size(1.dp, 18.dp).background(MaterialTheme.colorScheme.outlineVariant))
                        }
                        when (tab) {
                            is Tab.Window -> WindowTab(tab.window, tab.session, tab.window.id in finished, Modifier.width(if (tab.window.active) open else each), onSelect, onMenu)
                            is Tab.Session -> SessionTab(tab, finished, Modifier.width(each), onSession, onSessionMenu)
                        }
                    }
                }
            }
        }
        Box(
            Modifier.size(44.dp, 40.dp).combinedClickable(
                onClickLabel = stringResource(R.string.new_window), onClick = onNew,
                onLongClickLabel = stringResource(R.string.start_here), onLongClick = { offer = true },
            ).testTag("new-window"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Default.Add, stringResource(if (waiting) R.string.plus_waiting else R.string.new_window), tint = MaterialTheme.colorScheme.primary)
            if (waiting) Dot(MaterialTheme.status.warn, 9.dp, Modifier.align(Alignment.TopEnd).padding(top = 7.dp, end = 7.dp))
            // Holding only offers: nothing starts on a server because a finger rested.
            DropdownMenu(offer, { offer = false }) {
                if (startCommand.isNotBlank()) DropdownMenuItem(
                    { Text(stringResource(R.string.start_program, startCommand.trim()), maxLines = 1, overflow = TextOverflow.Ellipsis) }, { offer = false; onStart(startCommand) },
                )
                DropdownMenuItem({ Text(stringResource(R.string.empty_shell)) }, { offer = false; onStart(null) })
            }
        }
    }
}

/** The word in a tab, and over it the session as soon as more than one has a tab. The row keeps its height, so both grow only as far as they fit. */
@Composable
private fun TabText(label: String, session: String?, color: Color, bold: Boolean, modifier: Modifier) {
    val scale = LocalDensity.current.fontScale.let { it.coerceAtMost(1.15f) / it }
    Column(modifier) {
        if (session != null) Text(session, style = MonoSmall, fontSize = 9.sp * scale, lineHeight = 11.sp * scale, color = color.copy(alpha = 0.8f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            label, style = MaterialTheme.typography.labelLarge, color = color, fontWeight = if (bold) FontWeight.Bold else null, maxLines = 1, overflow = TextOverflow.Ellipsis,
            fontSize = if (session != null) 13.sp * scale else MaterialTheme.typography.labelLarge.fontSize,
            lineHeight = if (session != null) 16.sp * scale else MaterialTheme.typography.labelLarge.lineHeight,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun WindowTab(w: TmuxWindow, session: String?, finished: Boolean, modifier: Modifier, onSelect: (TmuxWindow) -> Unit, onMenu: (TmuxWindow) -> Unit) {
    val shape = RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp)
    // The terminal is dark in both themes, so the open tab is too.
    val color = if (w.active) ServerConnection.TERMINAL_FOREGROUND else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier.padding(end = 2.dp).height(36.dp).clip(shape)
            .background(if (w.active) ServerConnection.TERMINAL_BACKGROUND else Color.Transparent)
            .combinedClickable(
                onLongClickLabel = stringResource(R.string.window_actions), onLongClick = { onMenu(w) },
                onClick = { if (w.active) onMenu(w) else onSelect(w) },
            )
            .testTag("window:${w.index}").padding(start = 11.dp, end = if (w.active) 5.dp else 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        WindowMark(w, finished, color)
        TabText(w.label, session, color, stateOf(w, finished).needsYou, Modifier.weight(1f))
        if (w.active) Icon(Icons.Default.MoreVert, null, Modifier.size(16.dp), tint = color.copy(alpha = 0.7f))
    }
}

/** Another session: a tap opens it, at the window that needs the person if one does; holding offers to close the tab or to stop the session. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SessionTab(tab: Tab.Session, finished: Set<String>, modifier: Modifier, onOpen: (TmuxSession, TmuxWindow?) -> Unit, onMenu: (TmuxSession) -> Unit) {
    val color = MaterialTheme.colorScheme.onSurfaceVariant
    val urgent = tab.urgent(finished, LocalWaiting.current)
    val needing = urgent?.takeIf { stateOf(it, it.id in finished).needsYou }
    Row(
        modifier.padding(end = 2.dp).height(36.dp).clip(RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp))
            .combinedClickable(
                onLongClickLabel = stringResource(R.string.session_actions), onLongClick = { onMenu(tab.session) },
                onClickLabel = stringResource(R.string.open_session), onClick = { onOpen(tab.session, needing) },
            )
            .testTag("tab:${tab.session.name}").padding(start = 9.dp, end = 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        urgent?.let { WindowMark(it, it.id in finished, color) }
        TabText(needing?.label ?: tab.label, tab.session.name, color, needing != null, Modifier.weight(1f))
        if (tab.windows.size > 1) Text("${tab.windows.size}", style = MonoSmall, color = color.copy(alpha = 0.7f))
    }
}

@Composable
fun WindowMark(w: TmuxWindow, finished: Boolean, color: Color) = StateMark(stateOf(w, finished), w.isShell && !w.isClaude, color)

@Composable
fun TerminalPane(
    connection: ServerConnection,
    fontSize: Float,
    scrollable: Boolean,
    keyboardEnabled: Boolean,
    keyboard: Boolean,
    hardware: Boolean,
    typist: Typist,
    marks: Marks,
    panes: List<TmuxPane>,
    borders: List<PaneBorder>,
    onKey: (KeyEvent) -> Boolean,
    onKeyboard: (Boolean) -> Unit,
    onFontSize: (Float) -> Unit,
    onPaste: () -> Unit,
    links: LinkDoor,
) {
    val context = LocalContext.current
    val typeface = remember { runCatching { ResourcesCompat.getFont(context, R.font.jetbrains_mono_nl) }.getOrNull() ?: Typeface.MONOSPACE }
    var selection by marks::touch
    val size by rememberUpdatedState(fontSize)
    val changeSize by rememberUpdatedState(onFontSize)
    val canScroll by rememberUpdatedState(scrollable)
    val slop = LocalViewConfiguration.current.touchSlop
    val density = LocalDensity.current
    val cell = remember(typeface, fontSize, density) { cellSize(typeface, with(density) { fontSize.sp.toPx() }) }
    val lines by rememberUpdatedState(borders)
    val grid by rememberUpdatedState(cell)
    var held by remember { mutableStateOf<PaneBorder?>(null) }
    var touching by remember { mutableStateOf(false) }
    var touch by remember { mutableStateOf(Offset.Zero) }
    val scope = rememberCoroutineScope()
    val emulator = connection.emulator
    /** What the finger came down on, drawn until shortly after it is lifted. */
    var hit by remember { mutableStateOf<Under?>(null) }
    /** Under the text that is being marked; the bar offers both. */
    var linked by remember { mutableStateOf<Link?>(null) }
    val split by rememberUpdatedState(panes)
    val mouse = remember(connection) {
        MouseHost(marks.mouse, connection, { grid }, { lines }, { split }, { canScroll }, { by -> changeSize(size + by) }, links)
    }
    val real = LocalViewConfiguration.current
    val quiet = remember(real, mouse) { QuietForMouse(real) { mouse.here && canScroll } }
    val typing = remember(connection) { TypingView(context) }
    typing.typist = typist
    typing.onPaste = onPaste
    typing.before = { onKey(it) || marks.key(it) }
    // Without a tap only a real keyboard may write: it brings nothing up over the screen.
    LaunchedEffect(hardware, keyboardEnabled) { if (hardware && keyboardEnabled) typing.requestFocus() }
    LaunchedEffect(keyboard) { if (keyboard) typing.showKeyboard() else typing.hideKeyboard() }

    Box(Modifier.fillMaxSize()) {
    if (keyboardEnabled) AndroidView({ typing.also { (it.parent as? ViewGroup)?.removeView(it) } }, Modifier.size(1.dp))
    @Suppress("DEPRECATION") val clipboard = LocalClipboardManager.current
    val private = remember(context, clipboard) { PrivateClipboard(context, clipboard) }
    MaterialTheme(MaterialTheme.colorScheme, MaterialTheme.shapes.copy(large = Gone), MaterialTheme.typography) { @Suppress("DEPRECATION") CompositionLocalProvider(LocalClipboardManager provides private, LocalViewConfiguration provides quiet) { Terminal(
        terminalEmulator = emulator,
        modifier = Modifier.fillMaxSize().padding(horizontal = 2.dp).testTag("terminal").mouse(mouse).pointerInput(connection) {
            var fling: kotlinx.coroutines.Job? = null
            // The library knows neither tmux nor its mouse, and forgets a pinch when it ends. Both are
            // taken here before it sees them; taps, long presses and selection stay with it.
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                fling?.cancel()
                if (down.type == PointerType.Mouse && canScroll) return@awaitEachGesture
                touching = true
                touch = down.position
                // Without tmux the library may stand somewhere in its own past, and only it knows where.
                val under = if (canScroll && selection?.isSelectionActive != true) underTap(emulator, Cell((touch.x / grid.width).toInt(), (touch.y / grid.height).toInt()), split, links.made()) else null
                hit = under
                linked = null
                val pinchFrom = size
                var zoom = 1f
                var mode = Gesture.Undecided
                var moved = Offset.Zero
                var rest = 0f
                fun columnAt(p: Offset) = (p.x / grid.width).toInt().coerceIn(0, emulator.dimensions.columns - 1) + 1
                fun rowAt(p: Offset) = (p.y / grid.height).toInt().coerceIn(0, emulator.dimensions.rows - 1) + 1
                val column = columnAt(down.position)
                val row = rowAt(down.position)
                val step = grid.height * LINES_PER_WHEEL
                val border = borderNear(lines, down.position, grid, 22.dp.toPx(), 13.dp.toPx())
                var pulled = column to row
                val velocity = VelocityTracker()

                fun scrollBy(delta: Float) {
                    rest += delta
                    val ticks = (rest / step).toInt()
                    if (ticks != 0) {
                        rest -= ticks * step
                        connection.wheel(up = ticks > 0, column = column, row = row, times = abs(ticks))
                    }
                }
                /** The bar of a selection waits until the finger is gone, and appears where it was. */
                suspend fun AwaitPointerEventScope.lifted() {
                    while (true) {
                        val event = currentEvent
                        event.changes.firstOrNull { it.pressed }?.let { touch = it.position }
                        if (event.changes.none { it.pressed }) break
                        awaitPointerEvent(PointerEventPass.Initial)
                    }
                    touching = false
                }
                if (selection?.isSelectionActive == true) {
                    lifted()
                    return@awaitEachGesture
                }
                try { while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val fingers = event.changes.count { it.pressed }
                    if (mode == Gesture.Undecided && selection?.isSelectionActive == true) break
                    if (fingers >= 2 && mode != Gesture.Resize) mode = Gesture.Pinch
                    val change = event.changes.first()
                    if (mode == Gesture.Undecided) {
                        moved += change.positionChange()
                        if (border != null && abs(if (border.upright) moved.x else moved.y) > slop && (abs(moved.x) > abs(moved.y)) == border.upright) {
                            mode = Gesture.Resize
                            held = border
                            pulled = if (border.upright) border.at + 1 to row.coerceIn(border.from + 1, border.to + 1) else column.coerceIn(border.from + 1, border.to + 1) to border.at + 1
                            connection.dragBorder(ServerConnection.Drag.Press, pulled.first, pulled.second)
                        } else if (canScroll && abs(moved.y) > slop && abs(moved.y) > abs(moved.x)) {
                            mode = Gesture.Scroll
                            scrollBy(moved.y)
                        }
                    } else if (mode == Gesture.Resize && border != null && change.pressed) {
                        val now = if (border.upright) columnAt(change.position) to pulled.second else pulled.first to rowAt(change.position)
                        if (now != pulled) {
                            pulled = now
                            held = border.copy(at = (if (border.upright) now.first else now.second) - 1)
                            connection.dragBorder(ServerConnection.Drag.Move, now.first, now.second)
                        }
                    } else if (mode == Gesture.Scroll && fingers == 1) {
                        velocity.addPosition(change.uptimeMillis, change.position)
                        scrollBy(change.positionChange().y)
                    } else if (mode == Gesture.Pinch && fingers >= 2) {
                        zoom *= event.calculateZoom()
                        // Half points: every step resizes the remote screen.
                        val wanted = (Math.round(pinchFrom * zoom * 2) / 2f).coerceIn(MIN_FONT, MAX_FONT)
                        if (wanted != size) changeSize(wanted)
                    }
                    if (mode != Gesture.Undecided || moved.getDistance() >= slop) hit = null
                    if (mode != Gesture.Undecided) event.changes.forEach { it.consume() }
                    if (fingers == 0) {
                        // Taken from the library, so that no keyboard comes up behind the browser.
                        if (mode == Gesture.Undecided && hit != null) {
                            event.changes.forEach { it.consume() }
                            under?.let(links::tap)
                        }
                        break
                    }
                } } finally {
                    if (mode == Gesture.Resize) {
                        connection.dragBorder(ServerConnection.Drag.Release, pulled.first, pulled.second)
                        held = null
                    }
                }
                lifted()
                if (selection?.isSelectionActive == true) linked = under as? Link
                if (hit != null) {
                    scope.launch { delay(200); if (hit === under) hit = null }
                    return@awaitEachGesture
                }
                if (mode == Gesture.Undecided && moved.getDistance() < slop && selection?.isSelectionActive != true) connection.click(column, row)
                if (mode == Gesture.Scroll) {
                    val speed = velocity.calculateVelocity().y
                    if (abs(speed) > 400) fling = scope.launch {
                        var last = 0f
                        AnimationState(0f, speed).animateDecay(splineBasedDecay(this@pointerInput)) {
                            scrollBy(value - last)
                            last = value
                        }
                    }
                }
            }
        },
        typeface = typeface,
        initialFontSize = fontSize.sp,
        backgroundColor = ServerConnection.TERMINAL_BACKGROUND,
        foregroundColor = ServerConnection.TERMINAL_FOREGROUND,
        // Typing goes through the view above; the library's own loses and doubles text.
        keyboardEnabled = false,
        onTerminalTap = {
            if (keyboardEnabled) {
                typing.requestFocus()
                if (keyboard) typing.showKeyboard()
                onKeyboard(true)
            }
        },
        onImeVisibilityChanged = { if (!it && keyboardEnabled) onKeyboard(false) },
        onSelectionControllerAvailable = { selection = it },
        // Only from a screen reader, or without tmux.
        onHyperlinkClick = { links.heard(emulator, it) },
        onPasteRequest = onPaste,
    ) } }
    if (borders.isNotEmpty()) PaneGrips(borders, mouse.held ?: held, cell, Modifier.fillMaxSize().padding(horizontal = 2.dp))
    hit?.let { HitMark(it.spans, cell, Modifier.fillMaxSize().padding(horizontal = 2.dp)) }
    MarkedText(marks.mouse, cell, Modifier.fillMaxSize().padding(horizontal = 2.dp))
    MouseMenu(mouse, marks.any, { marks.copy(context) }, onPaste, { marks.mouse.all(panes) })
    selection?.let { if (it.isSelectionActive && !touching) SelectionBar(it, touch, onPaste, linked, links) }
    }
}

private enum class Gesture { Undecided, Scroll, Pinch, Resize }

/** Nothing runs in tmux: says so, says why if it is known, and offers a start. */
@Composable
fun NoSessionPanel(
    state: ConnState.NoSession, server: WorkspaceEntity?, look: Look? = null, folders: Folders? = null, onJoin: (TmuxPlace?, TmuxSession) -> Unit = { _, _ -> }, onStart: (String, String?) -> Unit,
) = Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
    // At the top, and what is found comes below: nothing moves away under a finger.
    Surface(shape = Rounded, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.padding(16.dp).widthIn(max = 420.dp).testTag("no-session")) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(if (state.choose) R.string.choose_session_title else R.string.no_session_title), style = MaterialTheme.typography.titleMedium)
            Text(
                when {
                    state.choose -> state.lost?.let { stringResource(R.string.choose_session_named, it) } ?: stringResource(R.string.choose_session)
                    state.lost == null -> stringResource(R.string.no_session_text, server?.username.orEmpty())
                    state.restarted -> stringResource(R.string.no_session_restarted, state.lost)
                    else -> stringResource(R.string.no_session_lost, state.lost)
                },
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // To choose means what runs, and that is known by then; otherwise a start comes first and what is found late, below it.
            if (state.choose) {
                look?.let { OtherPlaces(it, null, false, onJoin = onJoin) }
                Text(stringResource(R.string.new_session), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            StartForm(server?.defaultCwd.orEmpty(), emptyList(), server?.startCommand.orEmpty(), known = folders, onStart = onStart)
            look?.let { ElsewhereView(it, null, false, places = !state.choose, onJoin = onJoin) { folder -> onStart(folder, RESUME) } }
        }
    }
}

const val MIN_FONT = 6f
const val MAX_FONT = 24f
private const val LINES_PER_WHEEL = 3

/** A thin line over the terminal while it is coming back; the last screen stays readable under it. */
@Composable
fun StateStrip(state: ConnState, onRetry: () -> Unit) {
    val text = when (state) {
        ConnState.Connecting -> stringResource(R.string.state_connecting)
        is ConnState.Reconnecting -> {
            var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
            LaunchedEffect(state) {
                while (true) {
                    now = SystemClock.elapsedRealtime()
                    delay(500)
                }
            }
            val wait = state.retryAt?.let { ((it - now) / 1000).toInt() } ?: 0
            when {
                state.offline -> stringResource(R.string.reconnecting_offline)
                wait > 1 -> stringResource(R.string.reconnecting_in, wait)
                else -> stringResource(R.string.state_reconnecting)
            }
        }
        else -> return
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHighest, modifier = Modifier.fillMaxWidth().testTag("strip")) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Dot(MaterialTheme.status.warn)
            Text(text, Modifier.weight(1f).padding(vertical = 6.dp), style = MaterialTheme.typography.bodyMedium)
            if ((state as? ConnState.Reconnecting)?.retryAt != null) TextButton(onRetry) { Text(stringResource(R.string.try_now)) }
        }
    }
}

/** Shown when nobody will retry alone. */
@Composable
fun ConnectionProblem(
    state: ConnState,
    server: WorkspaceEntity?,
    onRetry: () -> Unit,
    onEdit: () -> Unit,
    onForgetHostKey: () -> Unit,
) {
    var confirming by remember { mutableStateOf(false) }
    val failure = state as? ConnState.Failed
    // Idle is also the blink before a connection starts; only staying idle is worth a word.
    var idle by remember { mutableStateOf(false) }
    LaunchedEffect(state) {
        idle = false
        if (state == ConnState.Idle) {
            delay(600)
            idle = true
        }
    }
    if (failure == null && state != ConnState.Ended && !idle) return
    val (title, text) = when (failure?.why) {
        null -> stringResource(R.string.ended_title) to stringResource(R.string.ended_text)
        Failure.HostKeyChanged -> stringResource(R.string.host_changed_title) to stringResource(R.string.host_changed_text, server?.host.orEmpty())
        Failure.HostKeyRejected -> stringResource(R.string.host_rejected_title) to stringResource(R.string.host_rejected_text)
        Failure.KeyRefused -> stringResource(R.string.key_refused_title) to stringResource(R.string.key_refused_text, server?.username.orEmpty())
        Failure.BadKey -> stringResource(R.string.bad_key_title) to stringResource(R.string.key_unreadable)
        Failure.NoPassword -> stringResource(R.string.no_password_title) to stringResource(R.string.no_password_text)
        Failure.NoSuchName -> stringResource(R.string.no_name_title) to stringResource(R.string.no_name_text, server?.host.orEmpty())
        Failure.PortClosed -> stringResource(R.string.port_closed_title) to stringResource(R.string.port_closed_text, server?.host.orEmpty(), server?.port ?: 22)
        Failure.Silent -> stringResource(R.string.unreachable_title) to stringResource(R.string.silent_text, server?.host.orEmpty(), server?.port ?: 22)
        Failure.NotSsh -> stringResource(R.string.not_ssh_title) to stringResource(R.string.not_ssh_text, server?.port ?: 22)
        Failure.Attach -> stringResource(R.string.attach_failed_title) to failure.detail
        Failure.Unreachable -> stringResource(R.string.unreachable_title) to stringResource(R.string.unreachable_text, server?.host.orEmpty(), failure.detail)
    }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)).pointerInput(Unit) { awaitEachGesture { awaitFirstDown().consume() } }, contentAlignment = Alignment.Center) {
        Surface(shape = Rounded, color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.padding(24.dp).widthIn(max = 420.dp).testTag("problem")) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                if (text.isNotBlank()) Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (failure?.why == Failure.HostKeyChanged) {
                    Text(stringResource(R.string.host_changed_keys, failure.stored, failure.detail), style = MonoSmall)
                }
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    when (failure?.why) {
                        Failure.HostKeyChanged -> TextButton({ confirming = true }) {
                            Text(stringResource(R.string.host_changed_accept), color = MaterialTheme.colorScheme.error)
                        }
                        Failure.BadKey -> Button(onEdit) { Text(stringResource(R.string.set_key)) }
                        else -> {
                            Button(onRetry) { Text(stringResource(if (failure == null) R.string.connect else R.string.try_again)) }
                            if (failure != null) TextButton(onEdit) { Text(stringResource(R.string.edit)) }
                        }
                    }
                }
            }
        }
    }
    if (confirming) {
        ConfirmDialog(
            stringResource(R.string.host_forget_title), stringResource(R.string.host_forget_text),
            stringResource(R.string.host_changed_accept), { confirming = false }, onConfirm = onForgetHostKey,
        )
    }
}

/** An ordinary text field, so that autocorrection, dictation and diacritics work as in any other app. */
@Composable
fun Composer(
    text: String,
    onChange: (String) -> Unit,
    modifier: Modifier,
    enabled: Boolean,
    onAttach: () -> Unit,
    focusShowsKeyboard: Boolean = true,
    onInsert: () -> Unit,
    onSend: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow).padding(start = 8.dp, end = 4.dp, top = 6.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        // Text added from outside, a path for example, is followed by what the person types next.
        var field by remember { mutableStateOf(TextFieldValue(text, TextRange(text.length))) }
        if (field.text != text) field = TextFieldValue(text, TextRange(text.length))
        TextField(
            field, { field = it; if (it.text != text) onChange(it.text) },
            modifier.weight(1f).testTag("composer").onPreviewKeyEvent { sends(it.nativeKeyEvent).also { yes -> if (yes && enabled && it.type == KeyEventType.KeyDown) onSend() } },
            placeholder = { Text(stringResource(R.string.composer_hint)) },
            trailingIcon = { IconButton(onAttach, Modifier.testTag("attach"), enabled) { Icon(Icons.Outlined.AttachFile, stringResource(R.string.attach)) } },
            maxLines = 6,
            shape = Rounded,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.Sentences,
                showKeyboardOnFocus = focusShowsKeyboard,
            ),
            colors = TextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
        )
        TextButton(onInsert, enabled = enabled && text.isNotEmpty()) { Text(stringResource(R.string.insert)) }
        FilledIconButton(onSend, enabled = enabled, modifier = Modifier.padding(bottom = 4.dp).testTag("send")) {
            Icon(Icons.AutoMirrored.Outlined.Send, stringResource(R.string.send))
        }
    }
}
