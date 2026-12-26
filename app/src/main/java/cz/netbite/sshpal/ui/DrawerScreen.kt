package cz.netbite.sshpal.ui

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Article
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.ClearAll
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderZip
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.netbite.sshpal.R
import cz.netbite.sshpal.SshPalApp
import cz.netbite.sshpal.drawer.Drawer
import cz.netbite.sshpal.drawer.Origin
import cz.netbite.sshpal.drawer.Reached
import cz.netbite.sshpal.drawer.Sort
import cz.netbite.sshpal.drawer.Thing
import cz.netbite.sshpal.drawer.Unreachable
import cz.netbite.sshpal.files.Paths
import cz.netbite.sshpal.files.Place
import cz.netbite.sshpal.term.copyPrivately
import cz.netbite.sshpal.ui.theme.MonoSmall
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

private sealed interface DrawerMenu {
    data object Main : DrawerMenu
    data object Clear : DrawerMenu
    data class One(val thing: Thing) : DrawerMenu
    data class Comment(val thing: Thing, val text: String = "", val marked: File? = null) : DrawerMenu
    data class Mark(val comment: Comment) : DrawerMenu
    data class Address(val address: String) : DrawerMenu
    data class Refused(val why: Unreachable, val label: String, val text: String) : DrawerMenu
}

/** What agents made on this server, newest first. */
@Composable
fun DrawerScreen(app: SshPalApp, nav: Navigator, serverId: Long) {
    val context = LocalContext.current
    val drawer = remember(serverId) { app.drawers.get(serverId) }
    val desk = drawer.desk
    val server by app.repository.dao.observe(serverId).collectAsStateWithLifecycle(null)
    val state by desk.connection.state.collectAsStateWithLifecycle()
    val windows by desk.connection.windows.collectAsStateWithLifecycle()
    val notHere by drawer.notHere.collectAsStateWithLifecycle()
    val all by drawer.things.collectAsStateWithLifecycle()
    val things = remember(all) { all.filterNot { it.gone } }
    // What was new when the drawer opened keeps its mark until it closes.
    val news = remember(drawer) { drawer.things.value.filter { !it.seen && !it.gone }.map { it.target to it.version }.toSet() }
    LaunchedEffect(drawer) { drawer.allSeen() }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf<DrawerMenu?>(null) }
    val close = { menu = null }

    var toSave by remember { mutableStateOf<String?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri -> toSave?.let { if (uri != null) desk.transfers.save(it, uri) } }
    TransferEnd(desk, snackbar, onAgent = null)

    fun open(t: Thing) { if (t.isLink) menu = DrawerMenu.Address(t.target) else nav.open(Route.Files(serverId, Place.View(t.target))) }
    fun copy(text: String) { copyPrivately(context, text); scope.launch { snackbar.showSnackbar(context.getString(R.string.drawer_copied)) } }

    /** Into the message field of the open window; the person reads it there and sends it. */
    fun write(text: String) {
        val draft = app.settings.draft(serverId)
        app.settings.saveDraft(serverId, draft + (if (draft.isBlank() || draft.endsWith("\n")) "" else "\n") + text)
        app.settings.composerOpen = true
        nav.toTerminal()
    }
    fun goTo(origin: Origin, text: String, then: () -> Unit) = scope.launch {
        when (val there = drawer.reach(origin)) {
            is Reached.No -> menu = DrawerMenu.Refused(there.why, origin.label, text)
            is Reached.Yes -> {
                desk.connection.switchSession(there.session.name, there.window, there.window.place)
                then()
            }
        }
    }
    fun send(c: DrawerMenu.Comment) {
        val text = aboutText(context, c.thing, c.text, c.marked != null)
        fun go() {
            // The path of the marked copy is typed behind the text when it has arrived, as with every upload for an agent.
            c.marked?.let { desk.transfers.upload(listOf(FileProvider.getUriForFile(context, "${context.packageName}.shared", it)), null) }
            write(text)
        }
        val origin = c.thing.origin
        if (origin == null) go() else goTo(origin, text, ::go)
    }

    Page(
        stringResource(R.string.drawer), nav::back, server?.name.orEmpty(), snackbar,
        actions = { IconButton({ menu = DrawerMenu.Main }, Modifier.testTag("drawer-menu")) { Icon(Icons.Default.MoreVert, stringResource(R.string.more)) } },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            StateStrip(state, desk.connection::checkNow)
            LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("things"), contentPadding = PaddingValues(bottom = 24.dp)) {
                notHere?.let { (me, owner) ->
                    item {
                        Text(
                            stringResource(R.string.drawer_not_here, owner, me), Modifier.fillMaxWidth().padding(16.dp).clip(Rounded).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(14.dp).testTag("not-here"),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
                if (things.isEmpty() && notHere == null) item { Nothing { write(askText(context)) } }
                items(things, key = { it.target }) { t ->
                    ThingRow(drawer, t, new = (t.target to t.version) in news, onOpen = { open(t) }, onMenu = { menu = DrawerMenu.One(t) })
                }
            }
            TransferStrip(desk.transfers)
        }
    }

    when (val now = menu) {
        null -> Unit
        DrawerMenu.Main -> Sheet(close) {
            if (notHere == null) MenuRow(stringResource(R.string.drawer_ask), Icons.Outlined.ChatBubbleOutline, stringResource(R.string.drawer_ask_about), tag = "drawer-ask") { close(); write(askText(context)) }
            MenuRow(stringResource(R.string.drawer_add), Icons.Outlined.Folder, stringResource(R.string.drawer_add_about), tag = "drawer-add") {
                close(); nav.open(Route.Files(serverId, Place.Folder(windows.firstOrNull { it.active }?.path?.ifEmpty { null })))
            }
            if (things.isNotEmpty()) MenuRow(stringResource(R.string.drawer_clear), Icons.Outlined.ClearAll, stringResource(R.string.drawer_clear_about), tag = "drawer-clear") { menu = DrawerMenu.Clear }
        }
        DrawerMenu.Clear -> ConfirmDialog(stringResource(R.string.drawer_clear), stringResource(R.string.drawer_clear_text), stringResource(R.string.drawer_clear_do), close, danger = false) { drawer.clear() }
        is DrawerMenu.One -> Sheet(close) {
            val t = now.thing
            MenuTitle(Paths.shown(t.name))
            Text(Paths.shown(t.target), Modifier.padding(horizontal = 20.dp).padding(bottom = 6.dp), style = MonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 4, overflow = TextOverflow.Ellipsis)
            if (!t.isLink && Readable.other(t.target)) MenuRow(stringResource(if (t.sort == Sort.Page) R.string.drawer_open_browser else R.string.drawer_open_with), Icons.Outlined.OpenInNew, stringResource(R.string.drawer_open_with_about), tag = "thing-open-with") {
                close(); desk.transfers.share(listOf(t.target), open = true)
            }
            MenuRow(stringResource(R.string.drawer_comment), Icons.Outlined.ChatBubbleOutline, stringResource(R.string.drawer_comment_about), tag = "thing-comment") { menu = DrawerMenu.Comment(t) }
            if (!t.isLink) MenuRow(stringResource(R.string.save_to_phone), Icons.Outlined.FileDownload, tag = "thing-save") { close(); toSave = t.target; runCatching { save.launch(Paths.fileName(t.name)) } }
            MenuRow(stringResource(R.string.share), Icons.Outlined.Share, tag = "thing-share") { close(); if (t.isLink) shareText(context, t.target) else desk.transfers.share(listOf(t.target)) }
            MenuRow(stringResource(if (t.isLink) R.string.link_copy else R.string.copy_path), Icons.Outlined.ContentCopy) { close(); copy(t.target) }
            if (!t.isLink) MenuRow(stringResource(R.string.drawer_copy_name), Icons.Outlined.ContentCopy) { close(); copy(t.name) }
            t.origin?.let { o -> MenuRow(stringResource(R.string.drawer_window), Icons.Outlined.Terminal, Paths.shown(o.label), tag = "thing-window") { close(); goTo(o, "") { nav.toTerminal() } } }
            if (!t.isLink) MenuRow(stringResource(R.string.drawer_in_files), Icons.Outlined.Folder, Paths.shown(Paths.parent(t.target).orEmpty()), detailIsCode = true, tag = "thing-files") { close(); nav.open(Route.Files(serverId, Place.Folder(Paths.parent(t.target)))) }
            MenuRow(stringResource(R.string.drawer_remove), Icons.Outlined.Close, stringResource(R.string.drawer_remove_about), tag = "thing-remove") { close(); drawer.remove(t) }
        }
        is DrawerMenu.Comment -> CommentDialog(now, windows.firstOrNull { it.active }?.label.orEmpty(), { menu = it }, close) { close(); send(it) }
        is DrawerMenu.Mark -> MarkSpot(desk.files, now.comment.thing.target, { menu = now.comment }) { menu = now.comment.copy(marked = it) }
        is DrawerMenu.Address -> LinkQuestion(now.address, close)
        is DrawerMenu.Refused -> AlertDialog(
            onDismissRequest = close,
            title = { Text(stringResource(R.string.drawer_refused)) },
            text = {
                Text(
                    stringResource(
                        when (now.why) {
                            Unreachable.NotConnected -> R.string.drawer_refused_connection
                            Unreachable.OtherTmux -> R.string.drawer_refused_tmux
                            Unreachable.Gone -> R.string.drawer_refused_gone
                            Unreachable.OtherProgram -> R.string.drawer_refused_program
                            Unreachable.Shell -> R.string.drawer_refused_shell
                        },
                        Paths.shown(now.label),
                    ),
                    Modifier.testTag("refused"),
                )
            },
            confirmButton = { Button(close) { Text(stringResource(R.string.ok)) } },
            dismissButton = { if (now.text.isNotEmpty()) TextButton({ close(); copy(now.text) }) { Text(stringResource(R.string.drawer_copy_text)) } },
        )
    }
}

private fun askText(context: Context) = context.getString(R.string.drawer_ask_text, "~/" + Drawer.FOLDER)

/** Goes to the agent, so it stays English and has the path as one would type it. */
internal fun aboutText(context: Context, t: Thing, comment: String, marked: Boolean): String =
    context.getString(R.string.drawer_about, if (t.isLink) t.target else Paths.typed(t.target), comment.trim()) + if (marked) " " + context.getString(R.string.drawer_circled) else ""

@Composable
private fun Nothing(onAsk: () -> Unit) = Column(Modifier.fillMaxWidth().padding(28.dp).testTag("drawer-empty"), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
    Icon(Icons.Outlined.Inbox, null, Modifier.padding(top = 32.dp).size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(stringResource(R.string.drawer_empty), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
    Text(stringResource(R.string.drawer_empty_text), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(stringResource(R.string.drawer_empty_ask), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Button(onAsk, Modifier.testTag("ask-agent")) { Text(stringResource(R.string.drawer_ask)) }
}

private fun iconOf(sort: Sort): ImageVector = when (sort) {
    Sort.Picture, Sort.Drawing -> Icons.Outlined.Image
    Sort.Page -> Icons.Outlined.Language
    Sort.Text, Sort.Document -> Icons.Outlined.Article
    Sort.Pdf -> Icons.Outlined.PictureAsPdf
    Sort.Table -> Icons.Outlined.TableChart
    Sort.Media -> Icons.Outlined.PlayCircle
    Sort.Archive -> Icons.Outlined.FolderZip
    Sort.Link -> Icons.Outlined.Link
    Sort.Other -> Icons.Outlined.InsertDriveFile
}

private fun nameOf(sort: Sort): Int = when (sort) {
    Sort.Picture -> R.string.sort_picture
    Sort.Drawing -> R.string.sort_drawing
    Sort.Page -> R.string.sort_page
    Sort.Text -> R.string.sort_text
    Sort.Pdf -> R.string.sort_pdf
    Sort.Table -> R.string.sort_table
    Sort.Document -> R.string.sort_document
    Sort.Media -> R.string.sort_media
    Sort.Archive -> R.string.sort_archive
    Sort.Link -> R.string.sort_link
    Sort.Other -> R.string.kind_file
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ThingRow(drawer: Drawer, t: Thing, new: Boolean, onOpen: () -> Unit, onMenu: () -> Unit) {
    val context = LocalContext.current
    Row(
        Modifier.fillMaxWidth().combinedClickable(onClick = onOpen, onLongClick = onMenu).heightIn(min = 72.dp).padding(start = 16.dp, top = 6.dp, bottom = 6.dp).testTag("thing:${t.name}"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Thumb(drawer, t)
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val fresh = stringResource(R.string.drawer_fresh)
                if (new) Dot(MaterialTheme.colorScheme.primary, 8.dp, Modifier.semantics { contentDescription = fresh })
                Text(Paths.shown(t.name), Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyLarge, fontWeight = if (new) FontWeight.SemiBold else null, color = MaterialTheme.colorScheme.onBackground, maxLines = 2, overflow = TextOverflow.MiddleEllipsis)
            }
            val about = listOfNotNull(
                stringResource(nameOf(t.sort)), bytes(t.size).takeIf { !t.isLink }, age(context, t.at),
                stringResource(R.string.drawer_version, t.version).takeIf { t.version > 1 },
            )
            Text(about.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (t.isLink) Text(Paths.shown(t.target), style = MonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
            t.named?.let { Text(stringResource(R.string.drawer_leads, Paths.shown(t.target)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            t.origin?.label?.takeIf { it.isNotBlank() }?.let { Text(stringResource(R.string.drawer_from, Paths.shown(it)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
        IconButton(onMenu, Modifier.testTag("more:${t.name}")) { Icon(Icons.Default.MoreVert, stringResource(R.string.file_actions, Paths.shown(t.name)), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

@Composable
private fun Thumb(drawer: Drawer, t: Thing) {
    val preview by produceState(drawer.previewKnown(t), t.target, t.at, t.size) {
        // A slow or broken connection answers later; a file that has no preview says so at once.
        repeat(5) { n -> if (value == null) { if (n > 0) delay(4_000L * n); value = drawer.preview(t) } }
    }
    Box(Modifier.size(56.dp).clip(Rounded).background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
        val picture = (preview as? Drawer.Preview.Picture)?.bitmap
        if (picture != null) Image(remember(picture) { picture.asImageBitmap() }, null, Modifier.fillMaxSize().testTag("preview:${t.name}"), contentScale = ContentScale.Crop)
        else Icon(iconOf(t.sort), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun CommentDialog(c: DrawerMenu.Comment, open: String, show: (DrawerMenu) -> Unit, onDismiss: () -> Unit, onDone: (DrawerMenu.Comment) -> Unit) {
    var text by remember { mutableStateOf(c.text) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.drawer_comment_on, Paths.shown(c.thing.name)), maxLines = 2, overflow = TextOverflow.MiddleEllipsis) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    text, { text = it }, Modifier.fillMaxWidth().testTag("comment"), minLines = 3, maxLines = 8, shape = Rounded,
                    placeholder = { Text(stringResource(R.string.drawer_comment_hint)) },
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                )
                if (c.thing.sort == Sort.Picture) OutlinedButton({ show(DrawerMenu.Mark(c.copy(text = text))) }, Modifier.testTag("mark")) { Text(stringResource(if (c.marked == null) R.string.drawer_mark else R.string.drawer_mark_again)) }
                val origin = c.thing.origin
                Text(
                    if (origin != null) stringResource(R.string.drawer_comment_where, Paths.shown(origin.label)) else stringResource(R.string.drawer_comment_open, Paths.shown(open)),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { Button({ onDone(c.copy(text = text)) }, Modifier.testTag("comment-ok"), enabled = text.isNotBlank() || c.marked != null) { Text(stringResource(R.string.drawer_comment_do)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
