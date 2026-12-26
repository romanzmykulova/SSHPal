package cz.netbite.sshpal.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Difference
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Sort
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.WrapText
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.netbite.sshpal.R
import cz.netbite.sshpal.SshPalApp
import cz.netbite.sshpal.files.Content
import cz.netbite.sshpal.files.Desk
import cz.netbite.sshpal.files.Entry
import cz.netbite.sshpal.files.FileException
import cz.netbite.sshpal.files.FileTrouble
import cz.netbite.sshpal.files.Kind
import cz.netbite.sshpal.files.Paths
import cz.netbite.sshpal.files.Place
import cz.netbite.sshpal.files.Places
import cz.netbite.sshpal.files.ServerFiles
import cz.netbite.sshpal.files.FolderSize
import cz.netbite.sshpal.files.Sizes
import cz.netbite.sshpal.files.Viewer
import cz.netbite.sshpal.files.What
import cz.netbite.sshpal.term.ConnState
import cz.netbite.sshpal.term.copyPrivately
import cz.netbite.sshpal.ui.theme.MonoSmall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** What the screens of files and changes can do; every one of them has the way back to the terminal. */
class Way(
    val desk: Desk,
    val server: String,
    val snackbar: SnackbarHostState,
    val open: (Place) -> Unit,
    val back: () -> Unit,
    val toTerminal: () -> Unit,
    val say: (String) -> Unit,
    /** The text for the clipboard and what to say about it. */
    val copy: (String) -> Unit,
    val type: (String) -> Unit,
    val window: (String) -> Unit,
    val upload: (List<android.net.Uri>, String) -> Unit,
    val hasTmux: Boolean,
    val keep: (String) -> Unit,
)

@Composable
fun FilesScreen(app: SshPalApp, nav: Navigator, serverId: Long, places: Places) {
    val context = LocalContext.current
    val desk = remember(serverId) { app.desks.get(serverId) }
    val server by app.repository.dao.observe(serverId).collectAsStateWithLifecycle(null)
    val state by desk.connection.state.collectAsStateWithLifecycle()
    val hasTmux by desk.connection.hasTmux.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val stack = places.stack
    val place = stack.last()
    fun back() { if (stack.size > 1) stack.removeAt(stack.lastIndex) else nav.back() }

    val way = Way(
        desk, server?.name.orEmpty(), snackbar,
        open = { next ->
            // A folder on the way here is returned to, so that going back never walks in circles.
            val known = (next as? Place.Folder)?.let { f -> stack.indexOfFirst { it is Place.Folder && it.path == f.path } } ?: -1
            if (known >= 0) while (stack.size > known + 1) stack.removeAt(stack.lastIndex) else stack.add(next)
        },
        back = ::back,
        toTerminal = nav::toTerminal,
        say = { scope.launch { snackbar.showSnackbar(it) } },
        copy = { text ->
            val safe = Paths.copied(text)
            copyPrivately(context, safe)
            // The last one counts: messages about earlier ones do not queue up before it.
            snackbar.currentSnackbarData?.dismiss()
            scope.launch { snackbar.showSnackbar(if (safe == text) context.getString(R.string.copied, Paths.shown(text)) else context.getString(R.string.copied_quoted)) }
        },
        type = { path ->
            if (app.settings.composerOpen) app.settings.saveDraft(serverId, withPath(app.settings.draft(serverId), Paths.typed(path))) else desk.connection.paste(Paths.typed(path) + " ")
            nav.toTerminal()
        },
        window = { folder ->
            desk.folders.use(folder)
            if (hasTmux) desk.connection.newWindow(folder, place = desk.connection.place)
            else {
                desk.connection.paste("cd " + Paths.typed(folder))
                app.typedNotice.value = true
            }
            nav.toTerminal()
        },
        upload = { uris, folder -> desk.transfers.upload(uris, folder) },
        hasTmux = hasTmux,
        keep = { path ->
            scope.launch {
                reading({ scope.launch { snackbar.showSnackbar(troubleText(context, it)) } }) {
                    app.drawers.get(serverId).add(path)
                    snackbar.showSnackbar(context.getString(R.string.drawer_added))
                }
            }
        },
    )
    BackHandler(stack.size > 1 || (place as? Place.Folder)?.selected?.isNotEmpty() == true) {
        if (place is Place.Folder && place.selected.isNotEmpty()) place.selected.clear() else back()
    }
    TransferEnd(desk, snackbar, onAgent = null)
    // What failed for lack of a connection is asked for again when it is back.
    LaunchedEffect(state) {
        if (state.hasLink && ((place.error as? FileException)?.why == FileTrouble.NotConnected || (place.error as? cz.netbite.sshpal.files.GitException)?.why == cz.netbite.sshpal.files.GitTrouble.NoAnswer)) place.error = null
    }
    Column(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f)) {
            androidx.compose.runtime.key(place) {
                when (place) {
                    is Place.Folder -> FolderScreen(way, place, state)
                    is Place.View -> ViewScreen(way, place, state)
                    is Place.Changes -> ChangesScreen(way, place, state)
                    is Place.OneCommit -> CommitScreen(way, place, state)
                    is Place.Diff -> DiffScreen(way, place, state)
                }
            }
        }
    }
}

/** A page of files or changes: the connection's state on top, a transfer at the bottom, the terminal one tap away. */
@Composable
fun FilesPage(
    way: Way, title: String, subtitle: String?, state: ConnState, onBack: () -> Unit = way.back,
    actions: @Composable RowScope.() -> Unit = {}, floating: @Composable () -> Unit = {}, content: @Composable () -> Unit,
) = Page(
    title, onBack, subtitle, way.snackbar,
    actions = {
        actions()
        IconButton(way.toTerminal, Modifier.testTag("to-terminal")) { Icon(Icons.Outlined.Terminal, stringResource(R.string.to_terminal), tint = MaterialTheme.colorScheme.primary) }
    },
    floating = floating,
) { padding ->
    Column(Modifier.fillMaxSize().padding(padding)) {
        StateStrip(state, way.desk.connection::checkNow)
        Box(Modifier.weight(1f).fillMaxWidth()) { content() }
        TransferStrip(way.desk.transfers)
    }
}

/** Reads what [place] shows, unless it is there already or failed. */
@Composable
fun Loading(place: Place, vararg keys: Any?, missing: Boolean, load: suspend () -> Unit) = LaunchedEffect(place, place.error == null, missing, *keys) {
    if (!missing || place.error != null) return@LaunchedEffect
    place.loading = true
    try {
        reading({ place.error = it }, load)
    } finally {
        place.loading = false
    }
}

/** A connection that is told to stop answers with an error of its own; that one is nobody's trouble. */
suspend fun reading(onTrouble: (Exception) -> Unit, work: suspend () -> Unit) = try {
    work()
} catch (e: Exception) {
    currentCoroutineContext().ensureActive()
    if (e is CancellationException) throw e
    onTrouble(e)
}

@Composable
fun TroubleView(e: Throwable, onRetry: () -> Unit, other: Pair<String, () -> Unit>? = null) = Column(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp).testTag("trouble"),
    verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally,
) {
    SelectionContainer { Text(troubleText(LocalContext.current, e), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground, modifier = Modifier.padding(top = 24.dp)) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onRetry) { Text(stringResource(R.string.try_again)) }
        other?.let { (text, action) -> OutlinedButton(action) { Text(text) } }
    }
}

/** Waiting shows only when it takes long enough to be noticed. */
@Composable
fun Waiting() = Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
    var late by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(300); late = true }
    if (late) CircularProgressIndicator()
}

/** Reads what is in the folder. When it is gone, for example deleted under its window, the home folder is next. */
internal suspend fun readFolder(files: ServerFiles, place: Place.Folder, onGone: (String) -> Unit) {
    val asked = place.path
    val folder = asked ?: files.home()
    val entries = try {
        files.list(folder)
    } catch (e: FileException) {
        if (asked == null || e.why != FileTrouble.NotThere || place.entries != null) throw e
        place.path = files.home()
        onGone(asked)
        return
    }
    place.path = folder
    place.entries = entries
}

private sealed interface FolderMenu {
    data object Main : FolderMenu
    data object Upload : FolderMenu
    data class One(val entry: Entry) : FolderMenu
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FolderScreen(way: Way, place: Place.Folder, state: ConnState) {
    val context = LocalContext.current
    val desk = way.desk
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf<FolderMenu?>(null) }
    var refreshing by remember { mutableStateOf(false) }
    val path = place.path
    val chosen = place.selected
    fun full(name: String) = Paths.join(path.orEmpty(), name)

    suspend fun read() {
        readFolder(desk.files, place) { way.say(context.getString(R.string.folder_gone, Paths.shown(it))) }
        place.entries?.let { all -> chosen.retainAll(all.map { it.name }.toSet()) }
    }
    fun refresh() {
        if (place.error != null) { place.error = null; return }
        path?.let(desk.sizes::forget)
        scope.launch {
            refreshing = true
            try { reading({ place.error = it }) { read() } } finally { refreshing = false }
        }
    }
    Loading(place, path, missing = place.entries == null) { read() }
    // On its own: the arrival of the list ends the loading above.
    LaunchedEffect(place, path, place.entries) {
        if (path != null && place.entries != null) reading({}) { place.inRepository = desk.files.inRepository(path) }
    }
    val visible = remember(place.entries, desk.showHidden) { place.entries.orEmpty().filter { desk.showHidden || !it.hidden } }
    val toCount = remember(visible, path) { visible.filter { it.kind == Kind.Folder && !it.link && !Paths.unreadable(it.name) && Sizes.countable(full(it.name)) }.toSet() }
    val left by remember(toCount) { derivedStateOf { toCount.count { desk.sizes[full(it.name)] == null } } }
    // Sorted when all sizes are there, and not again with each one of them.
    val sorted = desk.largestFirst && left == 0
    val shown = remember(visible, sorted) { if (sorted) visible.sortedByDescending { sizeOf(it, desk.sizes[full(it.name)]) } else visible }
    LaunchedEffect(sorted) { if (sorted) place.list.scrollToItem(0) }
    // Only what is on the screen, one after another, while it is there; sorting needs all of them.
    LaunchedEffect(toCount, shown, desk.largestFirst, state.hasLink) {
        if (!state.hasLink || toCount.isEmpty()) return@LaunchedEffect
        snapshotFlow {
            val seen = if (desk.largestFirst) toCount else place.list.layoutInfo.visibleItemsInfo.mapNotNull { shown.getOrNull(it.index) }.filter { it in toCount }
            seen.firstOrNull { desk.sizes[full(it.name)] == null }
        }.collect { if (it != null) desk.sizes.count(full(it.name)) }
    }
    // An upload into this folder shows up by itself.
    val moving by desk.transfers.now.collectAsStateWithLifecycle()
    var wasUp by remember { mutableStateOf(false) }
    LaunchedEffect(moving == null) {
        if (moving == null && wasUp && place.entries != null) refresh()
        wasUp = moving?.up == true
    }

    var toSave by remember { mutableStateOf<List<String>>(emptyList()) }
    val saveOne = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri -> if (uri != null) toSave.firstOrNull()?.let { desk.transfers.save(it, uri) } }
    val saveMany = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> if (uri != null) desk.transfers.saveAll(toSave, uri) }
    fun save(names: List<String>) {
        toSave = names.map(::full)
        runCatching { if (names.size == 1) saveOne.launch(Paths.fileName(names.single())) else saveMany.launch(null) }
        chosen.clear()
    }
    fun share(names: List<String>) { desk.transfers.share(names.map(::full)); chosen.clear() }
    fun openEntry(e: Entry) {
        when {
            Paths.unreadable(e.name) -> way.say(context.getString(R.string.trouble_unreadable_name))
            e.kind == Kind.Folder -> way.open(Place.Folder(full(e.name)))
            e.kind == Kind.File -> way.open(Place.View(full(e.name)))
            else -> way.say(context.getString(if (e.kind == Kind.LostLink) R.string.trouble_not_there else R.string.trouble_special))
        }
    }

    FilesPage(
        way,
        if (chosen.isEmpty()) path?.let { Paths.shown(Paths.name(it)) } ?: stringResource(R.string.files) else pluralStringResource(R.plurals.selected, chosen.size, chosen.size),
        way.server, state,
        actions = {
            if (chosen.isEmpty()) IconButton({ menu = FolderMenu.Main }, Modifier.testTag("folder-menu")) { Icon(Icons.Default.MoreVert, stringResource(R.string.more)) }
            else {
                IconButton({ save(chosen.toList()) }, Modifier.testTag("save-selected")) { Icon(Icons.Outlined.FileDownload, stringResource(R.string.save_to_phone)) }
                IconButton({ share(chosen.toList()) }) { Icon(Icons.Outlined.Share, stringResource(R.string.share)) }
                IconButton({ chosen.clear() }) { Icon(Icons.Outlined.Close, stringResource(R.string.selection_end)) }
            }
        },
        floating = {
            if (place.entries != null && place.error == null && chosen.isEmpty() && moving == null) FloatingActionButton({ menu = FolderMenu.Upload }, Modifier.testTag("upload")) {
                Icon(Icons.Outlined.FileUpload, stringResource(R.string.upload_here))
            }
        },
    ) {
        Column(Modifier.fillMaxSize()) {
            if (path != null) Crumbs(path) { way.open(Place.Folder(it)) }
            if (place.inRepository && path != null) Row(
                Modifier.padding(start = 16.dp, bottom = 6.dp).clip(Rounded).background(MaterialTheme.colorScheme.primaryContainer).clickable { way.open(Place.Changes(path)) }
                    .heightIn(min = 40.dp).padding(horizontal = 14.dp).testTag("folder-changes"),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Outlined.Difference, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                Text(stringResource(R.string.changes_here), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
            val all = place.entries
            val error = place.error
            if (desk.largestFirst && left > 0 && error == null) Text(
                stringResource(R.string.counting, toCount.size - left, toCount.size), Modifier.padding(horizontal = 16.dp, vertical = 6.dp).testTag("counting"),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Box(Modifier.weight(1f)) {
                when {
                    error != null -> TroubleView(error, ::refresh, (stringResource(R.string.home_folder) to { way.open(Place.Folder(null)) }).takeIf { path != null && (error as? FileException)?.why in HERE_ONLY })
                    all == null -> Waiting()
                    else -> PullToRefreshBox(refreshing, ::refresh, Modifier.fillMaxSize()) {
                        LazyColumn(Modifier.fillMaxSize().testTag("entries"), place.list, contentPadding = PaddingValues(bottom = 88.dp)) {
                            if (shown.isEmpty()) item {
                                Text(stringResource(if (all.isEmpty()) R.string.folder_empty else R.string.folder_only_hidden), Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (all.isNotEmpty()) TextButton({ desk.showHidden = true }, Modifier.padding(horizontal = 12.dp)) { Text(stringResource(R.string.show_hidden)) }
                            }
                            // No keys: names that are not UTF-8 can look the same.
                            items(shown) { e ->
                                val selectable = e.kind == Kind.File && !Paths.unreadable(e.name)
                                fun toggle() { if (selectable && !chosen.remove(e.name)) chosen.add(e.name) }
                                EntryRow(
                                    e, size = if (e in toCount) folderSize(desk.sizes[full(e.name)], state.hasLink) else null, selecting = chosen.isNotEmpty(), selectable = selectable, selected = e.name in chosen,
                                    onOpen = { if (chosen.isEmpty()) openEntry(e) else toggle() },
                                    onHold = { if (selectable) toggle() else menu = FolderMenu.One(e) },
                                    onMenu = { menu = FolderMenu.One(e) },
                                ) { CopyName(way, e.name, full(e.name)) }
                            }
                        }
                    }
                }
            }
        }
    }

    val close = { menu = null }
    when (val open = menu) {
        null -> Unit
        FolderMenu.Upload -> PickSheet(stringResource(R.string.upload_here), stringResource(R.string.upload_about), close) { uris -> path?.let { way.upload(uris, it) } }
        FolderMenu.Main -> Sheet(close) {
            Row(Modifier.fillMaxWidth().clickable { desk.showHidden = !desk.showHidden }.padding(horizontal = 20.dp, vertical = 8.dp).testTag("hidden"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Icon(Icons.Outlined.Visibility, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(R.string.show_hidden), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                Switch(desk.showHidden, null)
            }
            Row(Modifier.fillMaxWidth().clickable { desk.largestFirst = !desk.largestFirst }.padding(horizontal = 20.dp, vertical = 8.dp).testTag("largest"), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Icon(Icons.Outlined.Sort, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Column(Modifier.weight(1f)) {
                    Text(stringResource(R.string.largest_first), style = MaterialTheme.typography.bodyLarge)
                    Text(stringResource(R.string.largest_first_about), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(desk.largestFirst, null)
            }
            MenuRow(stringResource(R.string.refresh), Icons.Outlined.Refresh) { close(); refresh() }
            MenuRow(stringResource(R.string.home_folder), Icons.Outlined.Home) { close(); way.open(Place.Folder(null)) }
            if (path != null) FolderRows(way, path, close)
        }
        is FolderMenu.One -> Sheet(close) {
            val e = open.entry
            MenuTitle(Paths.shown(e.name))
            when {
                Paths.unreadable(e.name) -> Text(stringResource(R.string.trouble_unreadable_name), Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                e.kind == Kind.Folder -> FolderRows(way, full(e.name), close)
                else -> {
                    if (e.kind == Kind.File) {
                        MenuRow(stringResource(R.string.save_to_phone), Icons.Outlined.FileDownload, tag = "save") { close(); save(listOf(e.name)) }
                        MenuRow(stringResource(R.string.share), Icons.Outlined.Share) { close(); share(listOf(e.name)) }
                        KeepRow { close(); way.keep(full(e.name)) }
                        MenuRow(stringResource(R.string.select_more), Icons.Outlined.Checklist) { close(); if (e.name !in chosen) chosen.add(e.name) }
                    }
                    PathRows(way, full(e.name), close)
                }
            }
        }
    }
}

/** Troubles of one folder, where another one may do. */
private val HERE_ONLY = setOf(FileTrouble.NotThere, FileTrouble.NotAllowed, FileTrouble.NotAFolder, FileTrouble.Other)

@Composable
private fun FolderRows(way: Way, folder: String, close: () -> Unit) {
    if (way.hasTmux) MenuRow(stringResource(R.string.window_here), Icons.Outlined.Terminal, tag = "window-here") { close(); way.window(folder) }
    else MenuRow(stringResource(R.string.type_cd_here), Icons.Outlined.Terminal, stringResource(R.string.type_cd_here_about)) { close(); way.window(folder) }
    PathRows(way, folder, close)
}

@Composable
private fun PathRows(way: Way, path: String, close: () -> Unit) {
    MenuRow(stringResource(R.string.copy_path), Icons.Outlined.ContentCopy, Paths.shown(path), detailIsCode = true) { close(); way.copy(path) }
    MenuRow(stringResource(R.string.type_path), Icons.Outlined.Keyboard, stringResource(R.string.type_path_about), tag = "type-path") { close(); way.type(path) }
}

@Composable
private fun KeepRow(onClick: () -> Unit) = MenuRow(stringResource(R.string.drawer_keep), Icons.Outlined.Inbox, stringResource(R.string.drawer_keep_about), tag = "keep", onClick = onClick)

/** A tap copies the name, holding offers the whole [path]. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CopyName(way: Way, name: String, path: String) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    fun copy(text: String) = if (Paths.unreadable(text)) way.say(context.getString(R.string.trouble_unreadable_name)) else way.copy(text)
    Box(
        Modifier.size(44.dp, 48.dp).clip(Rounded).combinedClickable(
            role = Role.Button, onLongClickLabel = stringResource(R.string.copy_path), onLongClick = { menu = true }, onClick = { copy(name) },
        ).testTag("copy:$name"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Outlined.ContentCopy, stringResource(R.string.copy_name, Paths.shown(name)), Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        DropdownMenu(menu, { menu = false }) {
            DropdownMenuItem(
                {
                    Column(Modifier.padding(vertical = 6.dp)) {
                        Text(stringResource(R.string.copy_path))
                        Text(Paths.shown(path), style = MonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                { menu = false; copy(path) },
            )
        }
    }
}

/** The path as steps to tap, the end of it in view. */
@Composable
internal fun Crumbs(path: String, onOpen: (String) -> Unit) {
    val scroll = rememberScrollState()
    LaunchedEffect(path, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
    Row(Modifier.fillMaxWidth().horizontalScroll(scroll).padding(horizontal = 10.dp).testTag("crumbs"), verticalAlignment = Alignment.CenterVertically) {
        val steps = Paths.steps(path)
        steps.forEachIndexed { i, step ->
            if (i > 1) Text("/", style = MonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val here = i == steps.lastIndex
            Box(Modifier.clip(Rounded).clickable(enabled = !here) { onOpen(step) }.heightIn(min = 44.dp).padding(horizontal = 7.dp), contentAlignment = Alignment.Center) {
                Text(Paths.shown(Paths.name(step)), style = MonoSmall, color = if (here) MaterialTheme.colorScheme.onBackground else MaterialTheme.colorScheme.primary, maxLines = 1)
            }
        }
    }
}

/** A quiet sign until it is known; nothing when it cannot be told. */
@Composable
private fun folderSize(size: FolderSize?, connected: Boolean): String? = when (size) {
    null -> "…".takeIf { connected }
    is FolderSize.Exact -> bytes(size.bytes)
    is FolderSize.Over -> stringResource(R.string.size_over, size.bytes shr 30)
    FolderSize.Unknown -> null
}

/** Folders nobody could count come last. */
private fun sizeOf(e: Entry, size: FolderSize?): Long = when {
    e.kind != Kind.Folder -> e.size
    size is FolderSize.Exact -> size.bytes
    size is FolderSize.Over -> size.bytes
    else -> -1
}

private val PICTURES = setOf("png", "jpg", "jpeg", "gif", "webp", "bmp", "heic", "avif")

private fun iconOf(e: Entry): ImageVector = when (e.kind) {
    Kind.Folder -> Icons.Outlined.Folder
    Kind.LostLink -> Icons.Outlined.LinkOff
    Kind.Special -> Icons.Outlined.Settings
    Kind.File -> if (e.name.substringAfterLast('.', "").lowercase() in PICTURES) Icons.Outlined.Image else Icons.Outlined.InsertDriveFile
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun EntryRow(e: Entry, size: String? = null, selecting: Boolean = false, selectable: Boolean = false, selected: Boolean = false, onOpen: () -> Unit, onHold: (() -> Unit)? = null, onMenu: (() -> Unit)? = null, copy: @Composable () -> Unit = {}) {
    val context = LocalContext.current
    Row(
        Modifier.fillMaxWidth().background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.background)
            .combinedClickable(onClick = onOpen, onLongClick = onHold).heightIn(min = 56.dp).padding(start = 16.dp).testTag("entry:${e.name}"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        val kind = stringResource(if (e.kind == Kind.Folder) R.string.kind_folder else R.string.kind_file)
        Icon(iconOf(e), kind, tint = if (e.kind == Kind.Folder) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        val faded = selecting && !selectable
        Column(Modifier.weight(1f).padding(vertical = 7.dp)) {
            Text(
                Paths.shown(e.name), style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.MiddleEllipsis,
                color = MaterialTheme.colorScheme.onBackground.copy(alpha = if (faded) 0.45f else 1f),
            )
            val about = listOfNotNull(
                when (e.kind) {
                    Kind.File -> bytes(e.size)
                    Kind.LostLink -> stringResource(R.string.link_lost)
                    Kind.Special -> stringResource(R.string.kind_special)
                    Kind.Folder -> size
                },
                age(context, e.changed),
                stringResource(R.string.kind_link).takeIf { e.link && e.kind != Kind.LostLink },
            )
            Text(about.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (!selecting) copy()
        if (!selecting && onMenu != null) IconButton(onMenu, Modifier.testTag("more:${e.name}")) { Icon(Icons.Default.MoreVert, stringResource(R.string.file_actions, Paths.shown(e.name)), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (selecting && selectable) Checkbox(selected, null, Modifier.padding(end = 14.dp))
    }
}

// --- one file ---------------------------------------------------------------------------------------

@Composable
private fun ViewScreen(way: Way, place: Place.View, state: ConnState) {
    val desk = way.desk
    var menu by remember { mutableStateOf(false) }
    var asText by remember { mutableStateOf(false) }
    val content = place.content
    Loading(place, place.end, missing = content == null) { place.content = Viewer.load(desk.files, place.path, place.end) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri -> if (uri != null) desk.transfers.save(place.path, uri) }
    val name = Paths.name(place.path)
    fun saveIt() { runCatching { save.launch(Paths.fileName(name)) } }

    FilesPage(
        way, Paths.shown(name), content?.let { bytes(it.size) } ?: way.server, state,
        actions = {
            if (content is Content.Text && (asText || !Readable.wanted(place.path, content))) WrapButton(desk)
            IconButton({ menu = true }, Modifier.testTag("view-menu")) { Icon(Icons.Default.MoreVert, stringResource(R.string.more)) }
        },
    ) {
        val error = place.error
        when {
            error != null -> TroubleView(error, { place.error = null })
            content == null -> Waiting()
            content is Content.Text && Readable.wanted(place.path, content) && !asText -> ReadableContent(place.path, content) { asText = true }
            content is Content.Text -> TextContent(place, content, desk.wrap) { place.content = null; place.end = it }
            content is Content.Picture -> PictureContent(content, Paths.shown(name))
            content is Content.Other -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(otherText(content), Modifier.padding(top = 24.dp), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onBackground)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(::saveIt) { Text(stringResource(R.string.save_to_phone)) }
                    OutlinedButton({ desk.transfers.share(listOf(place.path)) }) { Text(stringResource(R.string.share)) }
                }
            }
        }
    }
    if (menu) Sheet({ menu = false }) {
        val close = { menu = false }
        MenuRow(stringResource(R.string.save_to_phone), Icons.Outlined.FileDownload, tag = "save") { close(); saveIt() }
        MenuRow(stringResource(R.string.share), Icons.Outlined.Share) { close(); desk.transfers.share(listOf(place.path)) }
        if (Readable.other(place.path)) MenuRow(stringResource(R.string.drawer_open_with), Icons.Outlined.OpenInNew, stringResource(R.string.drawer_open_with_about), tag = "open-with") { close(); desk.transfers.share(listOf(place.path), open = true) }
        KeepRow { close(); way.keep(place.path) }
        MenuRow(stringResource(R.string.refresh), Icons.Outlined.Refresh) { close(); place.error = null; place.content = null }
        PathRows(way, place.path, close)
    }
}

@Composable
private fun otherText(content: Content.Other): String {
    val size = bytes(content.size)
    return when (content.what) {
        What.PictureLarge -> stringResource(R.string.view_picture_large, size)
        What.PictureBroken -> stringResource(R.string.view_picture_broken)
        else -> stringResource(
            R.string.view_other,
            stringResource(
                when (content.what) {
                    What.Pdf -> R.string.what_pdf
                    What.Archive -> R.string.what_archive
                    What.Program -> R.string.what_program
                    What.Database -> R.string.what_database
                    What.Media -> R.string.what_media
                    else -> R.string.what_binary
                },
            ),
            size,
        )
    }
}

@Composable
fun WrapButton(desk: Desk) = IconButton({ desk.wrap = !desk.wrap }, Modifier.testTag("wrap")) {
    Icon(Icons.Outlined.WrapText, stringResource(R.string.wrap_lines), tint = if (desk.wrap) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun TextContent(place: Place.View, content: Content.Text, wrap: Boolean, onEnd: (Boolean) -> Unit) {
    // Numbers count from the file's beginning; from its end nobody knows them.
    val rows = remember(content) { content.lines.flatMapIndexed { i, line -> rowsOf(displayed(line)).mapIndexed { j, row -> (if (j == 0 && !content.end) "${i + 1}" else "") to row } } }
    val cell = cellWidth()
    val sideways = rememberScrollState()
    val widest = remember(rows) { rows.maxOfOrNull { cells(it.second) } ?: 0 }
    val numberWidth = if (content.end && !content.whole) 8.dp else cell * content.lines.size.toString().length + 12.dp
    LaunchedEffect(content) { if (content.end && !content.whole) place.list.scrollToItem(rows.size) }
    Column(Modifier.fillMaxSize()) {
        if (!content.whole) Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(if (content.end) R.string.view_long_end else R.string.view_long, bytes(content.size), bytes(Viewer.TEXT_LIMIT.toLong())),
                Modifier.weight(1f).padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium,
            )
            TextButton({ onEnd(!content.end) }, Modifier.testTag("other-end")) { Text(stringResource(if (content.end) R.string.view_beginning else R.string.view_end)) }
        }
        if (!content.utf8) Text(stringResource(R.string.view_not_utf8), Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (rows.isEmpty()) Text(stringResource(R.string.view_empty), Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        SelectionContainer(Modifier.weight(1f)) {
            LazyColumn(Modifier.fillMaxSize().testTag("text"), place.list, contentPadding = PaddingValues(top = 6.dp, bottom = 24.dp)) {
                items(rows.size) { i -> CodeRow(if (content.end && !content.whole) listOf("") else listOf(rows[i].first), numberWidth, rows[i].second, sideways, if (wrap) null else cell * (widest + 2)) }
            }
        }
    }
}

@Composable
private fun PictureContent(content: Content.Picture, name: String) {
    var zoom by remember { mutableFloatStateOf(1f) }
    var at by remember { mutableStateOf(Offset.Zero) }
    Box(
        Modifier.fillMaxSize().clipToBounds().testTag("picture")
            .pointerInput(Unit) {
                detectTransformGestures { center, pan, by, _ ->
                    val next = (zoom * by).coerceIn(1f, 12f)
                    val middle = Offset(size.width / 2f, size.height / 2f)
                    // What lies between the fingers stays between them.
                    at = if (next == 1f) Offset.Zero else (at - (center - middle)) * (next / zoom) + (center - middle) + pan
                    val edge = Offset(size.width * (next - 1) / 2, size.height * (next - 1) / 2)
                    at = Offset(at.x.coerceIn(-edge.x, edge.x), at.y.coerceIn(-edge.y, edge.y))
                    zoom = next
                }
            }
            .pointerInput(Unit) { detectTapGestures(onDoubleTap = { zoom = if (zoom > 1f) 1f else 3f; at = Offset.Zero }) },
        contentAlignment = Alignment.Center,
    ) {
        Image(
            content.bitmap.asImageBitmap(), name, contentScale = ContentScale.Fit,
            modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = zoom; scaleY = zoom; translationX = at.x; translationY = at.y },
        )
    }
}
