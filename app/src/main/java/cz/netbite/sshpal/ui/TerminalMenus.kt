package cz.netbite.sshpal.ui

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Difference
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material.icons.outlined.Fullscreen
import androidx.compose.material.icons.outlined.HorizontalSplit
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.VerticalSplit
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Subject
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.ViewList
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.semantics.contentDescription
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
    /** [listed]: opened from the list of sessions, which comes back afterwards. */
    data class Session(val session: TmuxSession, val listed: Boolean = false) : TerminalMenu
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
    data object Commands : TerminalMenu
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
    detailLines: Int = 2,
    danger: Boolean = false,
    tag: String = "",
    trailing: @Composable () -> Unit = {},
    onClick: () -> Unit,
) {
    val color = if (danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).testTag(tag).heightIn(min = 52.dp).padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (icon != null) Icon(icon, null, tint = if (danger) color else MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            Text(title, color = color, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(detail, style = if (detailIsCode) MonoSmall else MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = detailLines, overflow = TextOverflow.Ellipsis)
        }
        trailing()
    }
}

@Composable
internal fun MenuTitle(text: String, modifier: Modifier = Modifier) =
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = modifier.padding(horizontal = 20.dp, vertical = 8.dp))

/** A part of a sheet. */
@Composable
internal fun MenuSection(text: String, action: @Composable () -> Unit = {}) = Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(text, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    action()
}

/** What ends something stands behind it. */
@Composable
internal fun MenuLine() = HorizontalDivider(Modifier.padding(horizontal = 20.dp, vertical = 6.dp), color = MaterialTheme.colorScheme.outlineVariant)

private fun filesTiles(folder: String?, close: () -> Unit, onFiles: (Place) -> Unit) = listOfNotNull(
    Tile(R.string.files, Icons.Outlined.Folder, R.string.files_about, "files") { close(); onFiles(Place.Folder(folder?.ifEmpty { null })) },
    if (folder.isNullOrEmpty()) null else Tile(R.string.changes, Icons.Outlined.Difference, R.string.changes_here_about, "changes") { close(); onFiles(Place.Changes(folder)) },
)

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
    /** Sessions that have a tab. */
    opened: Set<String>,
    putAway: (String) -> Unit,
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
    fun type(c: SavedCommandEntity) {
        close()
        connection.newWindow(folder, c.command, place = place)
        app.typedNotice.value = true
    }
    val folders = (windows.sortedByDescending { it.active }.map { it.path } + folder).filter { it.isNotBlank() }.distinct()
    val known = remember(connection) { app.desks.get(connection.serverId).folders }
    when (menu) {
        TerminalMenu.Main -> Sheet(close) {
            val open = windows.firstOrNull { it.active }
            Tiles(
                filesTiles(open?.path, close, onFiles) + listOfNotNull(
                    Tile(R.string.attach_short, Icons.Outlined.AttachFile, R.string.attach, "attach-menu") { show(TerminalMenu.Attach) },
                    if (session == null) null else Tile(R.string.read_text_short, Icons.Outlined.Subject, R.string.read_text_about, "read-text") { show(TerminalMenu.ReadText) },
                ),
                Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp),
            )
            if (session != null) {
                if (open != null) MenuRow(stringResource(R.string.this_window), Icons.Outlined.VerticalSplit, stringResource(R.string.this_window_about)) { show(TerminalMenu.Window(open)) }
                MenuRow(stringResource(R.string.sessions), Icons.Outlined.ViewList, stringResource(R.string.sessions_about)) { show(TerminalMenu.Sessions()) }
            }
            MenuRow(
                stringResource(R.string.saved_commands), Icons.Outlined.BookmarkBorder,
                if (commands.isEmpty()) stringResource(R.string.commands_none) else commands.joinToString(" · ") { it.label }, detailLines = 1, tag = "commands",
            ) { show(TerminalMenu.Commands) }
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.FormatSize, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(R.string.text_size), Modifier.weight(1f).padding(start = 16.dp), style = MaterialTheme.typography.bodyLarge)
                val large = largeScreen()
                fun size(by: Float) = app.settings.update { it.withTextSize(large, (it.textSize(large) + by).coerceIn(MIN_FONT, MAX_FONT)) }
                val smaller = stringResource(R.string.shortcut_smaller)
                val larger = stringResource(R.string.shortcut_larger)
                TextButton({ size(-1f) }, Modifier.semantics { contentDescription = smaller }) { Text("A−") }
                Text(if (fontSize % 1f == 0f) "${fontSize.toInt()}" else "$fontSize")
                TextButton({ size(1f) }, Modifier.semantics { contentDescription = larger }) { Text("A+") }
            }
            MenuLine()
            MenuRow(stringResource(R.string.disconnect), Icons.Outlined.PowerSettingsNew, stringResource(R.string.disconnect_about).takeIf { session != null }) {
                close()
                onDisconnect()
            }
        }

        TerminalMenu.Commands -> Sheet(close) {
            MenuTitle(stringResource(R.string.saved_commands))
            Text(
                stringResource(R.string.saved_commands_about), Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            commands.forEach { c ->
                MenuRow(
                    c.label, Icons.Outlined.BookmarkBorder, c.command, detailIsCode = true,
                    trailing = { IconButton({ show(TerminalMenu.Command(c)) }) { Icon(Icons.Outlined.Edit, stringResource(R.string.edit_named, c.label), tint = MaterialTheme.colorScheme.onSurfaceVariant) } },
                ) { type(c) }
            }
            MenuRow(stringResource(R.string.add_command), Icons.Default.Add, tag = "add-command") { show(TerminalMenu.Command(null)) }
        }

        is TerminalMenu.Session -> Sheet(close) {
            val s = menu.session
            val here = s.name == session
            val done = { if (menu.listed) show(TerminalMenu.Sessions()) else close() }
            MenuTitle(s.name)
            if (!here) MenuRow(stringResource(R.string.open_session), Icons.Outlined.Terminal) { close(); connection.switchSession(s.name, place = s.place) }
            MenuRow(stringResource(R.string.rename), Icons.Outlined.Edit) { show(TerminalMenu.RenameSession(s)) }
            val pinned = app.settings.pinnedHere(connection) == s.name
            MenuRow(stringResource(if (pinned) R.string.session_unpin else R.string.session_pin), Icons.Outlined.PushPin) {
                app.settings.pinSession(connection.serverId, s.name.takeIf { !pinned }, s.place)
                done()
            }
            if (if (here) opened.size > 1 else s.name in opened) {
                MenuRow(stringResource(R.string.close_tab), Icons.Outlined.Close, stringResource(R.string.close_tab_about), tag = "close-tab") { putAway(s.name); done() }
            }
            MenuLine()
            MenuRow(stringResource(R.string.stop_session), Icons.Outlined.PowerSettingsNew, stringResource(R.string.stop_session_about), danger = true) {
                show(TerminalMenu.EndSession(s, connection.sessionsSeen.value?.all.orEmpty()))
            }
        }

        TerminalMenu.NewWindow -> Sheet(close) {
            val seen by connection.sessionsSeen.collectAsState()
            LaunchedEffect(Unit) { connection.refreshOverview() }
            val finished by connection.finished.collectAsState()
            val look by connection.look.collectAsState()
            LaunchedEffect(Unit) { connection.lookAround() }
            // Above the rest: a sheet stands on its lower edge, so what is found late moves nothing under the thumb.
            if (session != null) {
                val asking = LocalWaiting.current
                val waiting = seen?.sessions.orEmpty().filter { (s, _) -> s.name != session && s.name !in opened }.sortedBy { (_, inside) -> stateOf(inside, finished, asking) }
                val others = look?.places.orEmpty().filter { it.place != connection.place }
                if (waiting.isNotEmpty() || others.isNotEmpty()) MenuTitle(stringResource(R.string.running_sessions))
                waiting.forEach { (s, inside) ->
                    RunningSession(s, inside, finished, { show(TerminalMenu.Session(s)) }) { close(); connection.switchSession(s.name, place = s.place) }
                }
                look?.let { l -> OtherPlaces(l, connection.place, true, Modifier.padding(horizontal = 20.dp).padding(top = 6.dp)) { place, s -> close(); connection.switchSession(s.name, place = place) } }
                if (waiting.isNotEmpty() || others.isNotEmpty()) MenuLine()
            }
            MenuTitle(if (session == null) stringResource(R.string.new_window) else stringResource(R.string.new_window_in, session))
            StartForm(folder, folders, startCommand, Modifier.padding(horizontal = 20.dp), known = known) { where, text -> close(); connection.newWindow(where, text, run = true, place = place) }
            if (commands.isNotEmpty()) {
                MenuSection(stringResource(R.string.saved_commands)) { TextButton({ show(TerminalMenu.Commands) }) { Text(stringResource(R.string.edit)) } }
                commands.forEach { c -> MenuRow(c.label, Icons.Outlined.BookmarkBorder, c.command, detailIsCode = true) { type(c) } }
            }
            if (session != null) {
                MenuLine()
                MenuRow(stringResource(R.string.new_session), Icons.Default.Add, stringResource(R.string.new_session_about)) { show(TerminalMenu.NewSession) }
            }
        }

        is TerminalMenu.Window -> Sheet(close) {
            MenuTitle(menu.window.label)
            Text(menu.window.path, style = MonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 20.dp))
            Tiles(
                filesTiles(menu.window.path, close, onFiles) + Tile(R.string.read_text_short, Icons.Outlined.Subject, R.string.read_text_about, "read-text") {
                    if (!menu.window.active) connection.selectWindow(menu.window)
                    show(TerminalMenu.ReadText)
                },
                Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
            )
            if (menu.window.panes > 1) {
                MenuRow(stringResource(if (menu.window.zoomed) R.string.zoom_out else R.string.zoom_in), Icons.Outlined.Fullscreen) { close(); connection.toggleZoom(menu.window) }
                MenuRow(stringResource(R.string.next_pane), Icons.Outlined.SwapHoriz) { close(); connection.nextPane(menu.window) }
            }
            MenuRow(stringResource(R.string.split_beside), Icons.Outlined.VerticalSplit) { close(); connection.split(menu.window, beside = true) }
            MenuRow(stringResource(R.string.split_below), Icons.Outlined.HorizontalSplit) { close(); connection.split(menu.window, beside = false) }
            MenuRow(stringResource(R.string.rename), Icons.Outlined.Edit) { show(TerminalMenu.RenameWindow(menu.window)) }
            MenuLine()
            if (menu.window.panes > 1) MenuRow(stringResource(R.string.close_split), Icons.Outlined.Close, danger = true) { show(TerminalMenu.CloseSplit(menu.window)) }
            MenuRow(stringResource(R.string.close_window), Icons.Outlined.Close, danger = true) { show(TerminalMenu.CloseWindow(menu.window)) }
            connection.sessionsSeen.value?.let { seen ->
                seen.sessions.firstOrNull { it.first.name == session }?.first?.let { s ->
                    MenuRow(stringResource(R.string.stop_session_named, s.name), Icons.Outlined.PowerSettingsNew, danger = true) { show(TerminalMenu.EndSession(s, seen.all)) }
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
            val look by connection.look.collectAsState()
            LaunchedEffect(Unit) {
                connection.refreshOverview()
                connection.lookAround()
            }
            FlowRow(Modifier.fillMaxWidth().padding(end = 12.dp), Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                MenuTitle(stringResource(R.string.sessions))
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
                seen, session, app.settings.pinnedHere(connection), opened, finished,
                onOpen = { s, w -> close(); connection.switchSession(s.name, w, s.place) },
                onMenu = { show(TerminalMenu.Session(it, listed = true)) },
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
            connection.endSession(menu.session, menu.all, others.firstOrNull { it in opened } ?: others.firstOrNull())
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
                            scope.launch { app.repository.dao.saveCommand(saved); show(TerminalMenu.Commands) }
                        },
                        enabled = text.isNotBlank(),
                    ) { Text(stringResource(R.string.save)) }
                    menu.command?.let { c ->
                        TextButton({ scope.launch { app.repository.dao.deleteCommand(c); show(TerminalMenu.Commands) } }) {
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

/** A session without a tab: what runs in it, how it goes, and a tap that opens it. */
@Composable
private fun RunningSession(s: TmuxSession, inside: List<TmuxWindow>, finished: Set<String>, onMenu: () -> Unit, onOpen: () -> Unit) = Row(
    Modifier.fillMaxWidth().clickable(onClickLabel = stringResource(R.string.open_session), onClick = onOpen).testTag("join:${s.name}").heightIn(min = 56.dp).padding(start = 20.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
) {
    Icon(Icons.Outlined.Terminal, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(s.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val asking = LocalWaiting.current
        inside.sortedBy { stateOf(it, it.id in finished, asking) }.take(MANY).forEach { w ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                WindowMark(w, w.id in finished, MaterialTheme.colorScheme.onSurfaceVariant)
                Text(w.label, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                AgentWord(w, w.id in finished)
            }
        }
        if (inside.size > MANY) Text(stringResource(R.string.and_more, inside.size - MANY), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    IconButton(onMenu, Modifier.testTag("session-menu:${s.name}")) { Icon(Icons.Default.MoreVert, stringResource(R.string.session_actions), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
}

/** More windows than this would push the start of a new one out of sight. */
private const val MANY = 3

/** What is open anywhere on the server under this user, whoever opened it. */
@Composable
fun SessionList(
    overview: Overview?,
    current: String?,
    pinned: String?,
    /** Sessions that have a tab. */
    opened: Set<String>,
    finished: Set<String>,
    onOpen: (TmuxSession, TmuxWindow?) -> Unit,
    onMenu: (TmuxSession) -> Unit,
) {
    if (overview == null) CircularProgressIndicator(Modifier.padding(20.dp).size(24.dp))
    Column(Modifier.padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        overview?.sessions?.forEach { (s, windows) ->
            val here = s.name == current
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
                                stringResource(R.string.session_open).takeIf { !here && s.name in opened },
                                stringResource(R.string.session_used, duration(LocalContext.current, overview.now - s.activity)).takeIf { !here && s.activity > 0 },
                            )
                            Text(about.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (s.name == pinned) Icon(Icons.Filled.PushPin, stringResource(R.string.session_pinned), Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary)
                        IconButton({ onMenu(s) }, Modifier.testTag("session-menu:${s.name}")) { Icon(Icons.Default.MoreVert, stringResource(R.string.session_actions), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                    windows.forEach { w ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onOpen(s, w) }.heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 6.dp),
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
        // Large text puts the second one below: half a word says nothing about what starts.
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (startCommand.isNotBlank()) {
                Button({ start(startCommand) }, enabled = enabled) {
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
