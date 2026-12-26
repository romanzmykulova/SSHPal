package cz.netbite.sshpal.ui

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.HorizontalSplit
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.VerticalSplit
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Subject
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.ViewList
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Surface
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cz.netbite.sshpal.R
import cz.netbite.sshpal.Settings
import cz.netbite.sshpal.SshPalApp
import cz.netbite.sshpal.data.SavedCommandEntity
import cz.netbite.sshpal.data.WorkspaceEntity
import cz.netbite.sshpal.files.Folders
import cz.netbite.sshpal.files.Place
import cz.netbite.sshpal.term.Overview
import cz.netbite.sshpal.term.ServerConnection
import cz.netbite.sshpal.term.Tmux
import cz.netbite.sshpal.term.TmuxSession
import cz.netbite.sshpal.term.TmuxWindow
import cz.netbite.sshpal.term.copyPrivately
import cz.netbite.sshpal.ui.theme.MonoSmall
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

sealed interface TerminalMenu {
    data object Main : TerminalMenu
    data object NewWindow : TerminalMenu
    data class Session(val session: TmuxSession) : TerminalMenu
    /** [nested]: opened because somebody typed tmux inside tmux. */
    data class Sessions(val nested: Boolean = false) : TerminalMenu
    data object NewSession : TerminalMenu
    data object ReadText : TerminalMenu
    data object Attach : TerminalMenu
    data class Window(val window: TmuxWindow) : TerminalMenu
    data class RenameWindow(val window: TmuxWindow) : TerminalMenu
    data class CloseSplit(val window: TmuxWindow) : TerminalMenu
    data class CloseWindow(val window: TmuxWindow) : TerminalMenu
    data class RenameSession(val session: TmuxSession) : TerminalMenu
    data class EndSession(val session: TmuxSession, val all: List<TmuxSession>) : TerminalMenu
    data class Command(val command: SavedCommandEntity?) : TerminalMenu
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Sheet(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        // A sheet is a window of its own, so scripts need the tags opened here again.
        Column(Modifier.semantics { testTagsAsResourceId = true }.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) { content() }
    }
}

@Composable
internal fun MenuRow(
    title: String,
    icon: ImageVector? = null,
    detail: String? = null,
    detailIsCode: Boolean = false,
    danger: Boolean = false,
    tag: String = "",
    trailing: @Composable () -> Unit = {},
    onClick: () -> Unit,
) {
    val color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).testTag(tag).padding(horizontal = 20.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (icon != null) Icon(icon, null, tint = if (danger) color else MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            Text(title, color = color, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(detail, style = if (detailIsCode) MonoSmall else MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        trailing()
    }
}

@Composable
internal fun MenuTitle(text: String, modifier: Modifier = Modifier) =
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = modifier.padding(horizontal = 20.dp, vertical = 8.dp))

@Composable
fun TerminalMenus(
    app: SshPalApp,
    menu: TerminalMenu,
    connection: ServerConnection,
    server: WorkspaceEntity?,
    commands: List<SavedCommandEntity>,
    windows: List<TmuxWindow>,
    session: String?,
    fontSize: Float,
    hidden: Set<String>,
    hide: (String, Boolean) -> Unit,
    show: (TerminalMenu?) -> Unit,
    onFiles: (Place) -> Unit,
    onAttach: (List<Uri>) -> Unit,
    onDisconnect: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val close = { show(null) }
    // The question on the screen is about this one, whatever is open when it is answered.
    val place = remember(menu) { connection.place }
    val folder = server?.defaultCwd.orEmpty()
    val startCommand = server?.startCommand.orEmpty()
    // The open window's folder first: that is where the next one is most often wanted.
    val folders = (windows.sortedByDescending { it.active }.map { it.path } + folder).filter { it.isNotBlank() }.distinct()
    val known = remember(connection) { app.desks.get(connection.serverId).folders }
    when (menu) {
        TerminalMenu.Main -> Sheet(close) {
            // At the top: a sheet stands on its lower edge, so everything below stays where the thumb knows it.
            FilesRows(windows.firstOrNull { it.active }?.path, close, onFiles) { show(TerminalMenu.Attach) }
            if (session != null) {
                MenuRow(stringResource(R.string.read_text), Icons.Outlined.Subject, stringResource(R.string.read_text_about)) { show(TerminalMenu.ReadText) }
                windows.firstOrNull { it.active }?.let { w ->
                    MenuRow(stringResource(R.string.this_window), Icons.Outlined.VerticalSplit, stringResource(R.string.this_window_about)) { show(TerminalMenu.Window(w)) }
                }
                MenuRow(stringResource(R.string.sessions), Icons.Outlined.ViewList, stringResource(R.string.sessions_about)) { show(TerminalMenu.Sessions()) }
            }
            Row(Modifier.fillMaxWidth().padding(start = 60.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.text_size), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                val large = largeScreen()
                fun size(by: Float) = app.settings.update { it.withTextSize(large, (it.textSize(large) + by).coerceIn(MIN_FONT, MAX_FONT)) }
                OutlinedButton({ size(-1f) }) { Text("A−") }
                Text(if (fontSize % 1f == 0f) "${fontSize.toInt()}" else "$fontSize", Modifier.padding(horizontal = 12.dp))
                OutlinedButton({ size(1f) }) { Text("A+") }
            }
            MenuTitle(stringResource(R.string.saved_commands))
            commands.forEach { c ->
                MenuRow(
                    c.label, Icons.Outlined.Terminal, c.command, detailIsCode = true,
                    trailing = { IconButton({ show(TerminalMenu.Command(c)) }) { Icon(Icons.Outlined.Edit, stringResource(R.string.edit)) } },
                ) {
                    close()
                    connection.newWindow(folder, c.command, place = place)
                    app.typedNotice.value = true
                }
            }
            MenuRow(stringResource(R.string.add_command), Icons.Default.Add, stringResource(R.string.saved_commands_about).takeIf { commands.isEmpty() }) {
                show(TerminalMenu.Command(null))
            }
            MenuRow(stringResource(R.string.disconnect), Icons.Outlined.PowerSettingsNew, stringResource(R.string.disconnect_about).takeIf { session != null }) {
                close()
                onDisconnect()
            }
        }

        is TerminalMenu.Session -> Sheet(close) {
            val s = menu.session
            MenuTitle(s.name)
            MenuRow(stringResource(R.string.open_session), Icons.Outlined.Terminal) { close(); connection.switchSession(s.name, place = s.place) }
            MenuRow(stringResource(R.string.rename), Icons.Outlined.Edit) { show(TerminalMenu.RenameSession(s)) }
            val pinned = app.settings.pinnedHere(connection) == s.name
            MenuRow(stringResource(if (pinned) R.string.session_unpin else R.string.session_pin), Icons.Outlined.PushPin) {
                close()
                app.settings.pinSession(connection.serverId, s.name.takeIf { !pinned }, s.place)
            }
            MenuRow(stringResource(R.string.hide_tab), Icons.Outlined.VisibilityOff, stringResource(R.string.hide_tab_about)) { close(); hide(s.name, true) }
            MenuRow(stringResource(R.string.stop_session), Icons.Outlined.PowerSettingsNew, stringResource(R.string.stop_session_about), danger = true) {
                show(TerminalMenu.EndSession(s, connection.sessionsSeen.value?.all.orEmpty()))
            }
        }

        TerminalMenu.NewWindow -> Sheet(close) {
            val seen by connection.sessionsSeen.collectAsState()
            LaunchedEffect(Unit) { connection.refreshOverview() }
            MenuTitle(if (session == null) stringResource(R.string.new_window) else stringResource(R.string.new_window_in, session))
            StartForm(folder, folders, startCommand, Modifier.padding(horizontal = 20.dp), known = known) { where, text -> close(); connection.newWindow(where, text, run = true, place = place) }
            if (session != null) {
                val others = seen?.sessions.orEmpty().filter { it.first.name != session }
                if (others.isNotEmpty()) MenuTitle(stringResource(R.string.join_session), Modifier.padding(top = 14.dp))
                others.forEach { (s, inside) ->
                    MenuRow(s.name, Icons.Outlined.Terminal, inside.joinToString(" · ") { it.label }, tag = "join:${s.name}") {
                        close(); hide(s.name, false); connection.switchSession(s.name, place = s.place)
                    }
                }
                MenuRow(stringResource(R.string.new_session), Icons.Default.Add, stringResource(R.string.new_session_about)) { show(TerminalMenu.NewSession) }
            }
        }

        is TerminalMenu.Window -> Sheet(close) {
            MenuTitle(menu.window.label)
            Text(menu.window.path, style = MonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp))
            FilesRows(menu.window.path, close, onFiles)
            MenuRow(stringResource(R.string.read_text), Icons.Outlined.Subject) {
                if (!menu.window.active) connection.selectWindow(menu.window)
                show(TerminalMenu.ReadText)
            }
            MenuRow(stringResource(R.string.split_beside), Icons.Outlined.VerticalSplit) { close(); connection.split(menu.window, beside = true) }
            MenuRow(stringResource(R.string.split_below), Icons.Outlined.HorizontalSplit) { close(); connection.split(menu.window, beside = false) }
            if (menu.window.panes > 1) {
                MenuRow(stringResource(if (menu.window.zoomed) R.string.zoom_out else R.string.zoom_in), Icons.Outlined.Fullscreen) { close(); connection.toggleZoom(menu.window) }
                MenuRow(stringResource(R.string.next_pane), Icons.Outlined.SwapHoriz) { close(); connection.nextPane(menu.window) }
                MenuRow(stringResource(R.string.close_split), Icons.Outlined.Close, danger = true) { show(TerminalMenu.CloseSplit(menu.window)) }
            }
            MenuRow(stringResource(R.string.rename), Icons.Outlined.Edit) { show(TerminalMenu.RenameWindow(menu.window)) }
            MenuRow(stringResource(R.string.close_window), Icons.Outlined.Close, stringResource(R.string.close_window_text), danger = true) { show(TerminalMenu.CloseWindow(menu.window)) }
            connection.sessionsSeen.value?.let { seen ->
                seen.sessions.firstOrNull { it.first.name == session }?.first?.let { s ->
                    MenuRow(stringResource(R.string.stop_session_named, s.name), Icons.Outlined.PowerSettingsNew, stringResource(R.string.stop_session_about), danger = true) {
                        show(TerminalMenu.EndSession(s, seen.all))
                    }
                }
            }
        }
        is TerminalMenu.RenameWindow -> NameDialog(
            stringResource(R.string.rename), if (menu.window.autoNamed) "" else menu.window.name, stringResource(R.string.save), close,
            allowEmpty = true, help = stringResource(R.string.rename_window_help),
        ) { connection.renameWindow(menu.window, it) }
        is TerminalMenu.CloseSplit -> ConfirmDialog(
            stringResource(R.string.close_split), stringResource(R.string.close_split_text), stringResource(R.string.close_split), close,
        ) { connection.closeLastSplit(menu.window) }
        is TerminalMenu.CloseWindow -> ConfirmDialog(
            stringResource(R.string.close_window_title, menu.window.label), stringResource(R.string.close_window_text),
            stringResource(R.string.close_window), close,
        ) { connection.closeWindow(menu.window) }

        is TerminalMenu.Sessions -> Sheet(close) {
            val seen by connection.sessionsSeen.collectAsState()
            val finished by connection.finished.collectAsState()
            val settings by app.settings.state.collectAsState()
            var pinned by remember { mutableStateOf(app.settings.pinnedHere(connection)) }
            val look by connection.look.collectAsState()
            LaunchedEffect(Unit) {
                connection.refreshOverview()
                connection.lookAround()
            }
            Row(Modifier.fillMaxWidth().padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                MenuTitle(stringResource(R.string.sessions), Modifier.weight(1f))
                TextButton({ show(TerminalMenu.NewSession) }, Modifier.testTag("new-session")) {
                    Icon(Icons.Default.Add, null, Modifier.padding(end = 6.dp).size(18.dp))
                    Text(stringResource(R.string.new_session))
                }
            }
            if (menu.nested) Text(
                stringResource(R.string.nested_text, session.orEmpty()), style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 10.dp).fillMaxWidth().clip(Rounded).background(MaterialTheme.colorScheme.primaryContainer).padding(12.dp).testTag("nested"),
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            SessionList(
                seen, session, pinned, hidden.takeIf { settings.sessionTabs }, finished,
                onOpen = { s, w -> close(); hide(s.name, false); connection.switchSession(s.name, w, s.place) },
                onPin = { s ->
                    pinned = s.name.takeIf { it != pinned }
                    app.settings.pinSession(connection.serverId, pinned, connection.place)
                },
                onHide = { s -> hide(s.name, s.name !in hidden) },
                onRename = { show(TerminalMenu.RenameSession(it)) },
                onEnd = { show(TerminalMenu.EndSession(it, seen?.all.orEmpty())) },
            )
            look?.let {
                ElsewhereView(
                    it, connection.place, true, Modifier.padding(horizontal = 20.dp).padding(top = 10.dp),
                    onJoin = { there, s -> close(); connection.switchSession(s.name, place = there) },
                ) { where ->
                    close()
                    connection.newSession(Tmux.freeName(where, seen?.sessions.orEmpty().map { (s, _) -> s.name }), where, RESUME, run = true, place = place)
                }
            }
            Row(
                Modifier.fillMaxWidth().toggleable(settings.sessionTabs, role = Role.Switch, onValueChange = { on -> app.settings.update { it.copy(sessionTabs = on) } })
                    .padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.session_tabs), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                Switch(settings.sessionTabs, null)
            }
        }
        TerminalMenu.NewSession -> Sheet(close) {
            var name by remember { mutableStateOf("") }
            val taken = connection.sessionsSeen.collectAsState().value?.sessions.orEmpty().map { it.first.name }
            val exists = Tmux.sessionName(name) in taken
            MenuTitle(stringResource(R.string.new_session))
            Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PlainField(
                    name, { name = it }, stringResource(R.string.name), error = exists,
                    help = stringResource(if (exists) R.string.session_exists else R.string.session_name_help),
                )
                StartForm(folder, folders, startCommand, enabled = !exists, known = known) { where, text ->
                    close()
                    connection.newSession(Tmux.sessionName(name).ifEmpty { Tmux.freeName(where, taken) }, where, text, run = true, place = place)
                }
            }
        }
        is TerminalMenu.RenameSession -> NameDialog(stringResource(R.string.rename), menu.session.name, stringResource(R.string.save), close) {
            if (it != menu.session.name) connection.renameSession(menu.session, Tmux.sessionName(it))
        }
        is TerminalMenu.EndSession -> ConfirmDialog(
            stringResource(R.string.end_session_title, menu.session.name),
            pluralStringResource(R.plurals.end_session_text, menu.session.windows, menu.session.windows),
            stringResource(R.string.stop), close,
        ) {
            // The open session's place is taken by the most recently used other one that has a tab.
            val others = connection.sessionsSeen.value?.sessions?.map { it.first.name }.orEmpty() - menu.session.name
            connection.endSession(menu.session, menu.all, others.firstOrNull { it !in hidden } ?: others.firstOrNull())
        }

        is TerminalMenu.Command -> Sheet(close) {
            var label by remember { mutableStateOf(menu.command?.label.orEmpty()) }
            var text by remember { mutableStateOf(menu.command?.command.orEmpty()) }
            MenuTitle(stringResource(if (menu.command == null) R.string.add_command else R.string.edit_command))
            Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PlainField(label, { label = it }, stringResource(R.string.name))
                PlainField(text, { text = it }, stringResource(R.string.command), help = stringResource(R.string.saved_commands_about), maxLines = 4)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        {
                            val saved = (menu.command ?: SavedCommandEntity(workspaceId = connection.serverId, label = "", command = ""))
                                .copy(label = label.trim().ifEmpty { text.trim() }, command = text.trim())
                            scope.launch { app.repository.dao.saveCommand(saved); show(TerminalMenu.Main) }
                        },
                        enabled = text.isNotBlank(),
                    ) { Text(stringResource(R.string.save)) }
                    menu.command?.let { c ->
                        TextButton({ scope.launch { app.repository.dao.deleteCommand(c); show(TerminalMenu.Main) } }) {
                            Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
            }
        }

        TerminalMenu.ReadText -> AgentText(connection, close) { ReadText(connection, close) }
        TerminalMenu.Attach -> AttachSheet(connection.place?.user?.let { server?.username.orEmpty() to it }, close, onAttach)
    }
}

/** Another tmux may have a session of the same name. */
private fun Settings.pinnedHere(connection: ServerConnection) = pinnedSession(connection.serverId)?.takeIf { pinnedPlace(connection.serverId) == connection.place }

/** What is open anywhere on the server under this user, whoever opened it. */
@Composable
fun SessionList(
    overview: Overview?,
    current: String?,
    pinned: String?,
    /** Sessions without a tab; null when other sessions have none at all. */
    hidden: Set<String>?,
    finished: Set<String>,
    onOpen: (TmuxSession, TmuxWindow?) -> Unit,
    onPin: (TmuxSession) -> Unit,
    onHide: (TmuxSession) -> Unit,
    onRename: (TmuxSession) -> Unit,
    onEnd: (TmuxSession) -> Unit,
) {
    if (overview == null) CircularProgressIndicator(Modifier.padding(20.dp).size(24.dp))
    Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        overview?.sessions?.forEach { (s, windows) ->
            val here = s.name == current
            var menu by remember(s.id) { mutableStateOf(false) }
            Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = Rounded, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(bottom = 6.dp)) {
                    Row(
                        Modifier.fillMaxWidth().clickable { onOpen(s, null) }.padding(start = 14.dp, top = 6.dp, bottom = 4.dp).testTag("session:${s.name}"),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(s.name, style = MaterialTheme.typography.titleMedium, color = if (here) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            val about = listOfNotNull(
                                stringResource(R.string.session_here).takeIf { here },
                                stringResource(R.string.session_on_computer).takeIf { s.attached > 0 },
                                stringResource(R.string.session_hidden).takeIf { !here && hidden != null && s.name in hidden },
                                stringResource(R.string.session_used, duration(LocalContext.current, overview.now - s.activity)).takeIf { !here && s.activity > 0 },
                            )
                            Text(about.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (s.name == pinned) Icon(Icons.Filled.PushPin, stringResource(R.string.session_pinned), Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                        Box {
                            IconButton({ menu = true }, Modifier.testTag("session-menu:${s.name}")) { Icon(Icons.Default.MoreVert, stringResource(R.string.session_actions)) }
                            DropdownMenu(menu, { menu = false }) {
                                DropdownMenuItem({ Text(stringResource(if (s.name == pinned) R.string.session_unpin else R.string.session_pin)) }, { menu = false; onPin(s) })
                                if (!here && hidden != null) DropdownMenuItem({ Text(stringResource(if (s.name in hidden) R.string.show_tab else R.string.hide_tab)) }, { menu = false; onHide(s) })
                                DropdownMenuItem({ Text(stringResource(R.string.rename)) }, { menu = false; onRename(s) })
                                DropdownMenuItem({ Text(stringResource(R.string.stop_session), color = MaterialTheme.colorScheme.error) }, { menu = false; onEnd(s) })
                            }
                        }
                    }
                    windows.forEach { w ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onOpen(s, w) }.padding(horizontal = 14.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            WindowMark(w, w.id in finished, MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(w.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            AgentWord(w, w.id in finished)
                        }
                    }
                }
            }
        }
    }
}

/** Where to start and what: the server's own program, or an empty shell (no text). */
@Composable
fun StartForm(
    folder: String, folders: List<String>, startCommand: String, modifier: Modifier = Modifier, enabled: Boolean = true, known: Folders? = null, onStart: (String, String?) -> Unit,
) {
    var where by remember { mutableStateOf(folder) }
    fun start(text: String?) { where.trim().let { known?.use(it); onStart(it, text) } }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PathField(where, { where = it }, stringResource(R.string.folder_or_home), known) {
            // Until somebody types, the open windows' folders are a tap away.
            if (folders.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                folders.forEach { path ->
                    Text(
                        path, style = MonoSmall, color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.clip(Rounded).background(MaterialTheme.colorScheme.surfaceContainerHighest).clickable { where = path }.padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (startCommand.isNotBlank()) {
                Button({ start(startCommand) }, Modifier.weight(1f, fill = false), enabled) {
                    Text(stringResource(R.string.start_program, startCommand), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            OutlinedButton({ start(null) }, Modifier.testTag("empty-shell"), enabled) { Text(stringResource(R.string.empty_shell), maxLines = 1) }
        }
    }
}

/** The window's history as ordinary text: whole sentences, any length, the system's own selection. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReadText(connection: ServerConnection, onClose: () -> Unit) {
    val context = LocalContext.current
    var text by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        delay(150)
        text = connection.history().orEmpty()
    }
    androidx.compose.ui.window.Dialog(onClose, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        ReadTextView(text, { copyPrivately(context, it); onClose() }, onClose)
    }
}

@Composable
fun ReadTextView(text: String?, onCopyAll: (String) -> Unit, onClose: () -> Unit) {
    Page(
        stringResource(R.string.read_text), onClose,
        actions = {
            IconButton({ text?.let(onCopyAll) }) { Icon(Icons.Outlined.ContentCopy, stringResource(R.string.copy_all)) }
        },
    ) { padding ->
        val scroll = rememberScrollState()
        var shown by remember { mutableIntStateOf(0) }
        LaunchedEffect(text, scroll.maxValue) {
            // Start at the end, where the conversation is.
            if (scroll.maxValue != Int.MAX_VALUE && shown < 2 && text != null) { scroll.scrollTo(scroll.maxValue); shown++ }
        }
        SelectionContainer(Modifier.fillMaxSize().padding(padding)) {
            Column(Modifier.verticalScroll(scroll).padding(horizontal = 14.dp, vertical = 8.dp)) {
                // One Text per paragraph group keeps long histories light to lay out.
                text?.trimEnd()?.lines()?.chunked(60)?.forEach { Text(it.joinToString("\n"), style = MonoSmall, color = MaterialTheme.colorScheme.onBackground) }
            }
        }
    }
}
