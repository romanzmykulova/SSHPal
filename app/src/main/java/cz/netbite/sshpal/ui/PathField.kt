package cz.netbite.sshpal.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cz.netbite.sshpal.R
import cz.netbite.sshpal.files.Folders
import cz.netbite.sshpal.ui.theme.MonoBody
import kotlinx.coroutines.delay

private const val MOST = 20

/** Rows in view under the field; the rest of the last one says that there are more. */
private const val ROWS = 3.6f

/**
 * The one field for a folder on the server. Whatever is typed counts, also when nobody knows such a folder. While it
 * is in use, suggestions stand below it in a place of fixed height, so that nothing moves when they come and go;
 * until then [idle] is there. An icon opens the server's folders to look around in.
 */
@Composable
fun PathField(
    value: String, onChange: (String) -> Unit, label: String, folders: Folders?, modifier: Modifier = Modifier, help: String? = null, tag: String = "path", idle: @Composable () -> Unit = {},
) {
    var used by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var typed by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    // Set from outside, the text is new and the cursor belongs behind it.
    val shown = if (typed.text == value) typed else TextFieldValue(value, TextRange(value.length))
    val view = remember { BringIntoViewRequester() }
    val keyboard = WindowInsets.ime.getBottom(LocalDensity.current)
    LaunchedEffect(used, keyboard) { if (used) view.bringIntoView() }
    val now by rememberUpdatedState(value)
    // What stands there already is only a proposal: the first letter takes its place, a second touch puts the cursor into it.
    LaunchedEffect(used) {
        if (!used || value.isEmpty()) return@LaunchedEffect
        // The touch that opens the field sets the cursor a moment later.
        delay(120)
        if (now == value) typed = TextFieldValue(value, TextRange(0, value.length))
    }

    Column(modifier.fillMaxWidth().bringIntoViewRequester(view), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = shown,
            onValueChange = { typed = it; if (it.text != value) onChange(it.text) },
            label = { Text(label) },
            placeholder = { Text("~", style = MonoBody) },
            supportingText = help?.let { { Text(it) } },
            trailingIcon = folders?.let { { IconButton({ picking = true }, Modifier.testTag("$tag-pick")) { Icon(Icons.Outlined.FolderOpen, stringResource(R.string.pick_folder), tint = MaterialTheme.colorScheme.primary) } } },
            modifier = Modifier.fillMaxWidth().onFocusChanged { if (it.isFocused) used = true }.testTag(tag),
            singleLine = true, textStyle = MonoBody, shape = Rounded,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, keyboardType = KeyboardType.Ascii),
        )
        if (used && folders != null) Suggestions(folders, value.trim(), onChange) else idle()
    }
    if (picking && folders != null) FolderPicker(folders, value.trim(), { picking = false }) { picking = false; onChange(it) }
}

@Composable
private fun Suggestions(folders: Folders, text: String, onPick: (String) -> Unit) {
    val seen = rememberSuggestions(folders, text, MOST)
    val row = folderRowHeight()
    val list = rememberLazyListState()
    LaunchedEffect(text) { list.scrollToItem(0) }
    LazyColumn(Modifier.fillMaxWidth().height(row * ROWS).clip(Rounded).background(MaterialTheme.colorScheme.surfaceContainerHighest).testTag("suggestions"), list) {
        folderRows(seen, folders, row, "suggest", onPick)
        item { FolderNote(folders, text, seen.isEmpty()) }
    }
}

/**
 * Folders for [text]. What comes later for the same text is added below: a row somebody is about to touch stays where
 * it is.
 */
@Composable
internal fun rememberSuggestions(folders: Folders, text: String, limit: Int, also: List<String> = emptyList()): List<String> {
    val state by folders.state.collectAsStateWithLifecycle()
    var seen by remember(folders) { mutableStateOf("" to emptyList<String>()) }
    LaunchedEffect(folders, state.hasLink) { folders.refresh() }
    val version = folders.version
    LaunchedEffect(folders, text, state.hasLink, version, also) {
        folders.want(text)
        val found = folders.suggest(text, limit, also)
        seen = text to if (seen.first == text) (seen.second + found).distinct().take(limit) else found
    }
    return seen.second
}

@Composable
internal fun folderRowHeight(): Dp = with(LocalDensity.current) { (20.sp.toDp() + 24.dp).coerceAtLeast(44.dp) }

/** One line for each folder, its own name standing out; when it is too long, the beginning gives way. */
internal fun LazyListScope.folderRows(paths: List<String>, folders: Folders, height: Dp, tag: String, onPick: (String) -> Unit) = items(paths) { path ->
    val before = remember(path) { path in folders.known() }
    Row(
        Modifier.fillMaxWidth().clickable { onPick(path) }.height(height).padding(horizontal = 14.dp).testTag("$tag:$path"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(if (before) Icons.Outlined.History else Icons.Outlined.Folder, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        val name = path.trimEnd('/').substringAfterLast('/')
        Text(
            buildAnnotatedString {
                append(path.trimEnd('/').dropLast(name.length))
                withStyle(SpanStyle(MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)) { append(name) }
            },
            style = MonoBody, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.StartEllipsis,
        )
    }
}

/** Why there is nothing, or not everything. */
@Composable
internal fun FolderNote(folders: Folders, text: String, nothing: Boolean) {
    val state by folders.state.collectAsStateWithLifecycle()
    val note = when {
        !state.hasLink -> R.string.folders_offline
        folders.looking -> R.string.folders_looking
        !nothing -> return
        text.isEmpty() -> R.string.folders_hint
        folders.isThere(text) -> R.string.folders_last
        else -> R.string.folders_none
    }
    Text(stringResource(note), Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 14.dp, vertical = 12.dp).testTag("folder-note"), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
