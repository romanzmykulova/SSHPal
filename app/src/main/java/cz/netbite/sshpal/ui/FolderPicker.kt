package cz.netbite.sshpal.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.netbite.sshpal.R
import cz.netbite.sshpal.files.FileException
import cz.netbite.sshpal.files.FileTrouble
import cz.netbite.sshpal.files.FolderSearch
import cz.netbite.sshpal.files.Folders
import cz.netbite.sshpal.files.Kind
import cz.netbite.sshpal.files.Paths
import cz.netbite.sshpal.files.Place
import cz.netbite.sshpal.files.Places
import cz.netbite.sshpal.files.ServerFiles
import kotlinx.coroutines.launch

private const val RESULTS = 100

/** Walks the server's folders and searches them by name, over whatever screen asked. Begins at [start] when that is a path. */
@Composable
fun FolderPicker(folders: Folders, start: String, onDismiss: () -> Unit, onPick: (String) -> Unit) = Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false)) {
    val state by folders.state.collectAsStateWithLifecycle()
    val stack = remember { Places(Place.Folder(FolderSearch.absolute(start, folders.home))).stack }
    val place = stack.last() as Place.Folder
    var query by remember { mutableStateOf(if (start.isEmpty() || FolderSearch.isPath(start)) "" else start) }
    var hidden by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val snackbar = remember { SnackbarHostState() }
    fun open(path: String) {
        focus.clearFocus()
        query = ""
        if (path != place.path) stack.add(Place.Folder(path))
    }
    BackHandler(query.isNotEmpty() || stack.size > 1) { if (query.isNotEmpty()) query = "" else stack.removeAt(stack.lastIndex) }
    // A dialog is a window of its own, so scripts need the tags opened here again.
    Box(Modifier.semantics { testTagsAsResourceId = true }) {
        Page(
            stringResource(R.string.pick_folder), onDismiss, snackbar = snackbar,
            actions = {
                IconButton({ hidden = !hidden }, Modifier.testTag("pick-hidden")) {
                    Icon(if (hidden) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff, stringResource(R.string.show_hidden), tint = if (hidden) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
                PlainField(query, { query = it }, stringResource(R.string.pick_search), Modifier.padding(horizontal = 16.dp).testTag("pick-search"))
                val path = place.path
                val files = folders.files
                if (query.isNotBlank() || !state.hasLink || files == null) Results(folders, query.trim(), place, Modifier.weight(1f)) { if (state.hasLink) open(it) else onPick(it) }
                else {
                    key(place) { Walk(files, place, state.hasLink, hidden, snackbar, Modifier.weight(1f), ::open) }
                    if (path != null && place.error == null) Button({ onPick(path) }, Modifier.fillMaxWidth().padding(16.dp).testTag("pick-this")) {
                        Text(stringResource(R.string.pick_this, Paths.shown(Paths.name(path))), maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun Walk(files: ServerFiles, place: Place.Folder, connected: Boolean, hidden: Boolean, snackbar: SnackbarHostState, modifier: Modifier, onOpen: (String) -> Unit) = Column(modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val path = place.path
    LaunchedEffect(connected) { if (connected && (place.error as? FileException)?.why == FileTrouble.NotConnected) place.error = null }
    Loading(place, path, missing = place.entries == null) { readFolder(files, place) { scope.launch { snackbar.showSnackbar(context.getString(R.string.folder_gone, Paths.shown(it))) } } }
    if (path != null) Crumbs(path, onOpen)
    val all = place.entries
    val error = place.error
    when {
        error != null -> TroubleView(error, { place.error = null })
        all == null || path == null -> Waiting()
        else -> {
            val shown = remember(all, hidden) { all.filter { it.kind == Kind.Folder && !Paths.unreadable(it.name) && (hidden || !it.hidden) } }
            LazyColumn(Modifier.fillMaxSize().testTag("pick-folders"), place.list, contentPadding = PaddingValues(bottom = 8.dp)) {
                if (shown.isEmpty()) item { Text(stringResource(R.string.pick_none_inside), Modifier.padding(24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                items(shown) { e -> EntryRow(e, onOpen = { onOpen(Paths.join(path, e.name)) }) }
            }
        }
    }
}

/** Found by name, or without a connection those used before. */
@Composable
private fun Results(folders: Folders, query: String, place: Place.Folder, modifier: Modifier, onOpen: (String) -> Unit) {
    val here = remember(place.entries) { place.entries.orEmpty().filter { it.kind == Kind.Folder && !Paths.unreadable(it.name) }.map { Paths.join(place.path.orEmpty(), it.name) } }
    val seen = rememberSuggestions(folders, query, RESULTS, here)
    val row = folderRowHeight()
    LazyColumn(modifier.fillMaxWidth().padding(top = 8.dp).testTag("pick-results")) {
        folderRows(seen, folders, row, "found", onOpen)
        item { FolderNote(folders, query, seen.isEmpty()) }
    }
}
