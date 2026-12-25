package cz.netbite.sshpal.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.NavigateBefore
import androidx.compose.material.icons.automirrored.outlined.NavigateNext
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cz.netbite.sshpal.R
import cz.netbite.sshpal.files.Change
import cz.netbite.sshpal.files.ChangedFile
import cz.netbite.sshpal.files.Commit
import cz.netbite.sshpal.files.DiffLine
import cz.netbite.sshpal.files.DiffPart
import cz.netbite.sshpal.files.Git
import cz.netbite.sshpal.files.LineKind
import cz.netbite.sshpal.files.Paths
import cz.netbite.sshpal.files.Place
import cz.netbite.sshpal.term.ConnState
import cz.netbite.sshpal.ui.theme.MonoSmall
import cz.netbite.sshpal.ui.theme.status
import kotlinx.coroutines.launch

/** So many changed files stand above the commits before the rest is folded. */
private const val FILES_FIRST = 12

/** Not committed first: that is what the agent just did. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChangesScreen(way: Way, place: Place.Changes, state: ConnState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    suspend fun read() {
        val seen = way.desk.git.overview(place.folder)
        place.seen = seen
        place.commits = seen.commits
        place.allRead = seen.commits.size < Git.COMMITS
    }
    fun refresh() {
        if (place.error != null) { place.error = null; return }
        scope.launch {
            refreshing = true
            try { reading({ place.seen = null; place.error = it }) { read() } } finally { refreshing = false }
        }
    }
    Loading(place, missing = place.seen == null) { read() }
    val seen = place.seen
    FilesPage(
        way, stringResource(R.string.changes), seen?.let { Paths.shown(Paths.name(it.top)) + if (it.bare) "" else " · " + (it.branch?.let(Paths::shown) ?: stringResource(R.string.no_branch)) } ?: way.server, state,
        actions = { IconButton(::refresh, Modifier.testTag("changes-refresh")) { Icon(Icons.Outlined.Refresh, stringResource(R.string.refresh)) } },
    ) {
        val error = place.error
        when {
            error != null -> TroubleView(error, ::refresh, stringResource(R.string.files) to { way.open(Place.Folder(place.folder)) })
            seen == null -> Waiting()
            else -> PullToRefreshBox(refreshing, ::refresh, Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize().testTag("changes"), place.list, contentPadding = PaddingValues(bottom = 24.dp)) {
                    if (!seen.bare) {
                        item { Head(stringResource(R.string.not_committed), seen.files) }
                        if (seen.files.isEmpty() && seen.tooManyNew == null) item { Quiet(stringResource(R.string.all_committed)) }
                        val shown = if (place.allFiles || seen.files.size <= FILES_FIRST + 3) seen.files else seen.files.take(FILES_FIRST)
                        changedFiles(way, shown, seen.top) { i -> way.open(Place.Diff(place.folder, null, seen.files, i)) }
                        if (shown.size < seen.files.size) item {
                            val rest = seen.files.size - shown.size
                            TextButton({ place.allFiles = true }, Modifier.padding(horizontal = 6.dp)) { Text(pluralStringResource(R.plurals.show_all_files, rest, rest)) }
                        }
                        seen.tooManyNew?.let { n -> item { Quiet(stringResource(R.string.too_many_new, n)) } }
                        if (seen.cut) item { Quiet(stringResource(R.string.list_cut)) }
                    }
                    seen.warning?.let { item { Quiet(stringResource(R.string.git_said, Paths.shown(it))) } }
                    seen.readAs?.let { item { Quiet(stringResource(R.string.read_as, Paths.shown(it))) } }
                    item { Head(stringResource(R.string.commits)) }
                    if (place.commits.isEmpty()) item { Quiet(stringResource(R.string.no_commits)) }
                    items(place.commits.size) { i -> CommitRow(place.commits[i], seen.now) { way.open(Place.OneCommit(place.folder, place.commits[i], seen.top.takeIf { !seen.bare })) } }
                    val head = seen.head
                    if (!place.allRead && head != null) item {
                        TextButton(
                            {
                                scope.launch {
                                    more = true
                                    try {
                                        reading({ way.say(troubleText(context, it)) }) {
                                            val older = way.desk.git.older(place.folder, head, place.commits.size)
                                            place.commits += older
                                            place.allRead = older.size < Git.COMMITS
                                        }
                                    } finally { more = false }
                                }
                            },
                            Modifier.padding(horizontal = 6.dp).testTag("older"), enabled = !more,
                        ) { Text(stringResource(R.string.older_commits)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Quiet(text: String) = Text(text, Modifier.padding(horizontal = 18.dp, vertical = 6.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Head(title: String, files: List<ChangedFile> = emptyList()) = Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 18.dp), verticalAlignment = Alignment.Bottom) {
    SectionTitle(title, Modifier.weight(1f))
    if (files.isNotEmpty()) Counts(files.sumOf { it.added ?: 0 }, files.sumOf { it.removed ?: 0 }, Modifier.padding(bottom = 8.dp))
}

@Composable
private fun Counts(added: Int, removed: Int, modifier: Modifier = Modifier) = Row(modifier, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
    if (added > 0) Text("+$added", style = MonoSmall, color = MaterialTheme.status.fine, maxLines = 1, softWrap = false)
    if (removed > 0) Text("−$removed", style = MonoSmall, color = MaterialTheme.status.bad, maxLines = 1, softWrap = false)
}

private fun LazyListScope.changedFiles(way: Way, files: List<ChangedFile>, top: String?, onOpen: (Int) -> Unit) = items(files.size) { i ->
    val f = files[i]
    Row(
        Modifier.fillMaxWidth().clickable { onOpen(i) }.heightIn(min = 52.dp).padding(start = 18.dp, end = 4.dp).padding(vertical = 2.dp).testTag("changed:${f.path}"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            Text(Paths.shown(Paths.name(f.path)), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
            val word = stringResource(wordOf(f.change)).takeIf { f.change != Change.Changed || f.added == 0 && f.removed == 0 }
            val folder = f.path.substringBeforeLast('/', "").takeIf { it.isNotEmpty() }?.let(Paths::shown)
            if (word != null || folder != null) Text(
                listOfNotNull(word, folder).joinToString(" · "), style = MaterialTheme.typography.bodySmall,
                color = if (f.change == Change.Conflict) MaterialTheme.status.bad else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
            )
        }
        if (f.added != null && !f.repository && (f.added > 0 || (f.removed ?: 0) > 0)) Counts(f.added, f.removed ?: 0)
        CopyName(way, Paths.name(f.path), if (top == null) f.path else Paths.join(top, f.path))
    }
}

private fun wordOf(change: Change) = when (change) {
    Change.New -> R.string.change_new
    Change.Changed -> R.string.change_changed
    Change.Deleted -> R.string.change_deleted
    Change.Renamed -> R.string.change_renamed
    Change.Kind -> R.string.change_kind
    Change.Conflict -> R.string.change_conflict
}

@Composable
private fun aboutCommit(c: Commit, now: Long): String = listOfNotNull(
    Paths.shown(c.author), age(LocalContext.current, c.time, now.takeIf { it > 0 } ?: (System.currentTimeMillis() / 1000)),
    if (c.isMerge) stringResource(R.string.commit_merge) else pluralStringResource(R.plurals.files_count, c.files, c.files),
).joinToString(" · ")

@Composable
private fun CommitRow(c: Commit, now: Long, onOpen: () -> Unit) = Column(
    Modifier.fillMaxWidth().clickable(onClick = onOpen).heightIn(min = 56.dp).padding(horizontal = 18.dp, vertical = 9.dp).testTag("commit:${c.hash.take(8)}"),
) {
    Text(Paths.shown(c.subject).ifBlank { c.hash.take(8) }, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onBackground, maxLines = 2, overflow = TextOverflow.Ellipsis)
    Text(aboutCommit(c, now), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
fun CommitScreen(way: Way, place: Place.OneCommit, state: ConnState) {
    val c = place.commit
    Loading(place, missing = place.seen == null) { place.seen = way.desk.git.commit(place.folder, c.hash) }
    FilesPage(way, stringResource(R.string.commit), c.hash.take(8), state) {
        val seen = place.seen
        val error = place.error
        when {
            error != null -> TroubleView(error, { place.error = null })
            seen == null -> Waiting()
            else -> LazyColumn(Modifier.fillMaxSize().testTag("commit"), place.list, contentPadding = PaddingValues(bottom = 24.dp)) {
                item {
                    SelectionContainer {
                        Column(Modifier.padding(horizontal = 18.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            val lines = seen.message.lines()
                            Text(Paths.shown(lines.first()), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onBackground)
                            val rest = lines.drop(1).joinToString("\n") { Paths.shown(it) }.trim()
                            if (rest.isNotEmpty()) Text(rest, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onBackground)
                            Text(aboutCommit(c, 0), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if (c.isMerge) item { Quiet(stringResource(R.string.commit_merge_about)) }
                item { Head(pluralStringResource(R.plurals.files_count, seen.files.size, seen.files.size), seen.files) }
                if (seen.files.isEmpty()) item { Quiet(stringResource(R.string.no_files_changed)) }
                changedFiles(way, seen.files, place.top) { i -> way.open(Place.Diff(place.folder, c, seen.files, i)) }
                if (seen.cut) item { Quiet(stringResource(R.string.list_cut)) }
            }
        }
    }
}

private class DiffRow(val line: DiffLine, val text: String, val first: Boolean)

@Composable
fun DiffScreen(way: Way, place: Place.Diff, state: ConnState) {
    val desk = way.desk
    val file = place.files[place.index]
    fun go(to: Int) {
        place.index = to
        place.part = null
        place.lines = emptyList()
        place.error = null
        place.changedMeanwhile = false
    }
    suspend fun read(from: DiffPart.Position) {
        val before = place.part
        val part = desk.git.diff(place.folder, place.commit?.hash, file, from)
        if (before != null && before.stamp != part.stamp) {
            place.part = null
            place.lines = emptyList()
            place.changedMeanwhile = true
            return
        }
        place.lines += part.lines
        place.part = part
    }
    Loading(place, place.index, missing = place.part == null) { read(DiffPart.Position()) }
    LaunchedEffect(place.index, place.part == null) { if (place.part == null) place.list.scrollToItem(0) }
    // The next part is on its way before the person reaches the end.
    val near by remember { derivedStateOf { place.list.layoutInfo.let { (it.visibleItemsInfo.lastOrNull()?.index ?: 0) > it.totalItemsCount - 200 && it.totalItemsCount > 0 } } }
    val part = place.part
    if (part?.more == true) Loading(place, place.index, part.position, near, missing = near) { read(part.position) }

    FilesPage(
        way, Paths.shown(Paths.name(file.path)), Paths.shown(file.path.substringBeforeLast('/', "")).ifEmpty { place.commit?.let { Paths.shown(it.subject) } ?: stringResource(R.string.not_committed) }, state,
        actions = {
            WrapButton(desk)
            if (place.commit == null && file.change != Change.Deleted) IconButton({ go(place.index) }) { Icon(Icons.Outlined.Refresh, stringResource(R.string.refresh)) }
        },
    ) {
        Column(Modifier.fillMaxSize()) {
            val error = place.error
            Box(Modifier.weight(1f)) {
                when {
                    error != null && place.lines.isEmpty() -> TroubleView(error, { place.error = null })
                    part == null -> Waiting()
                    else -> DiffLines(place, file, part, desk.wrap)
                }
            }
            if (place.files.size > 1) Column(Modifier.background(MaterialTheme.colorScheme.surfaceContainerLow)) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton({ go(place.index - 1) }, Modifier.testTag("previous"), enabled = place.index > 0) { Icon(Icons.AutoMirrored.Outlined.NavigateBefore, stringResource(R.string.previous_file)) }
                    Text(
                        stringResource(R.string.file_of, place.index + 1, place.files.size), Modifier.weight(1f),
                        style = MaterialTheme.typography.labelLarge, textAlign = androidx.compose.ui.text.style.TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    IconButton({ go(place.index + 1) }, Modifier.testTag("next"), enabled = place.index < place.files.lastIndex) { Icon(Icons.AutoMirrored.Outlined.NavigateNext, stringResource(R.string.next_file)) }
                }
            }
        }
    }
}

/** What happened to the file besides its lines. */
@Composable
private fun aboutChange(file: ChangedFile, part: DiffPart, lines: List<DiffLine>): List<String> = listOfNotNull(
    when (file.change) {
        Change.New -> stringResource(R.string.diff_new)
        Change.Deleted -> stringResource(R.string.diff_deleted)
        Change.Renamed -> stringResource(R.string.diff_renamed, Paths.shown(file.from.orEmpty()))
        Change.Kind -> stringResource(R.string.diff_kind)
        Change.Conflict -> stringResource(R.string.diff_conflict)
        Change.Changed -> null
    },
    stringResource(R.string.diff_repository).takeIf { file.repository },
    lines.firstOrNull { it.kind == LineKind.Note && it.text.startsWith("new mode ") }?.let { stringResource(if (it.text.endsWith("755")) R.string.diff_runnable else R.string.diff_not_runnable) },
    when {
        part.binary -> stringResource(R.string.diff_binary)
        lines.any { it.kind != LineKind.Note } || file.repository -> null
        file.change == Change.Changed && lines.isEmpty() -> stringResource(R.string.diff_not_any_more)
        else -> stringResource(R.string.diff_nothing)
    },
)

@Composable
private fun DiffLines(place: Place.Diff, file: ChangedFile, part: DiffPart, wrap: Boolean) {
    val lines = place.lines
    val cut = stringResource(R.string.line_cut)
    val rows = remember(lines) {
        lines.filterNot { it.kind == LineKind.Note && it.text.length > 1 }.flatMap { line -> rowsOf(displayed(line.text) + if (line.cut) " $cut" else "").mapIndexed { i, text -> DiffRow(line, text, i == 0) } }
    }
    val cell = cellWidth()
    val sideways = rememberScrollState()
    val widest = remember(rows) { rows.maxOfOrNull { cells(it.text) } ?: 0 }
    val digits = remember(lines) { lines.maxOfOrNull { maxOf(it.old ?: 0, it.new ?: 0) }.toString().length.coerceAtLeast(2) }
    val numberWidth = cell * digits + 8.dp
    val about = aboutChange(file, part, lines)
    val fine = MaterialTheme.status.fine
    val bad = MaterialTheme.status.bad
    SelectionContainer {
        LazyColumn(Modifier.fillMaxSize().testTag("diff"), place.list, contentPadding = PaddingValues(bottom = 24.dp)) {
            if (place.changedMeanwhile) item { Quiet(stringResource(R.string.diff_changed_meanwhile)) }
            if (about.isNotEmpty()) item { Column(Modifier.padding(vertical = 4.dp)) { about.forEach { Quiet(it) } } }
            items(rows.size) { i ->
                val row = rows[i]
                val line = row.line
                when (line.kind) {
                    LineKind.Hunk -> Text(
                        listOf(stringResource(R.string.diff_line, line.new?.coerceAtLeast(1) ?: 1), row.text).filter { it.isNotBlank() }.joinToString(" · "),
                        Modifier.fillMaxWidth().padding(top = if (i == 0) 0.dp else 8.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(horizontal = 12.dp, vertical = 5.dp),
                        style = MonoSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    LineKind.Note -> Quiet(stringResource(R.string.diff_no_newline))
                    else -> {
                        val color = when (line.kind) { LineKind.Added -> fine; LineKind.Removed -> bad; else -> null }
                        CodeRow(
                            if (row.first) listOf(line.old?.toString().orEmpty(), line.new?.toString().orEmpty()) else listOf("", ""), numberWidth, row.text, sideways, if (wrap) null else cell * (widest + 2),
                            background = color?.copy(alpha = 0.16f) ?: androidx.compose.ui.graphics.Color.Transparent,
                            sign = when (line.kind) { LineKind.Added -> "+"; LineKind.Removed -> "−"; else -> " " }, signColor = color ?: MaterialTheme.colorScheme.onBackground,
                        )
                    }
                }
            }
            if (part.more) item {
                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    val error = place.error
                    if (error == null) CircularProgressIndicator(Modifier.size(24.dp)) else TextButton({ place.error = null }) { Text(stringResource(R.string.try_again)) }
                }
            }
        }
    }
}
