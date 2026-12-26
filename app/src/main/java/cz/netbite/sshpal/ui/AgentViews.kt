package cz.netbite.sshpal.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import cz.netbite.sshpal.R
import cz.netbite.sshpal.SshPalApp
import cz.netbite.sshpal.term.AgentCount
import cz.netbite.sshpal.term.Agents
import cz.netbite.sshpal.term.Answering
import cz.netbite.sshpal.term.Asking
import cz.netbite.sshpal.term.Choice
import cz.netbite.sshpal.term.ConnState
import cz.netbite.sshpal.term.Outcome
import cz.netbite.sshpal.term.Prompts
import cz.netbite.sshpal.term.Question
import cz.netbite.sshpal.term.ServerConnection
import cz.netbite.sshpal.term.TmuxWindow
import cz.netbite.sshpal.term.Together
import cz.netbite.sshpal.ui.theme.status
import cz.netbite.sshpal.ui.theme.MonoSmall
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Windows of the open server in which an agent waits for an answer. */
val LocalWaiting = compositionLocalOf { emptySet<String>() }

private const val LIST_PACE = 5_000L

/** A tap that was already on its way when the question changed must not hit the new one's button. */
private const val SETTLE = 800L

/** So many lines are read when a question is taller than the screen. */
private const val BEFORE = 200

/** Looks for waiting agents while [content], the terminal, is on the screen. */
@Composable
fun WithAgents(app: SshPalApp, serverId: Long, content: @Composable () -> Unit) {
    val connection = remember(serverId) { app.connections.get(serverId) }
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(serverId) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                if (connection.state.value == ConnState.Connected) connection.agents.look()
                Together.beat()
            }
        }
    }
    val asking by connection.agents.asking.collectAsState()
    val seen by connection.sessionsSeen.collectAsState()
    val windows by connection.windows.collectAsState()
    val waiting = remember(asking, seen, windows) { Agents.waiting(windows + seen?.sessions.orEmpty().flatMap { it.second }, asking) }
    CompositionLocalProvider(LocalWaiting provides waiting, content = content)
}

/** Asks the servers that are connected anyway while the list of servers is on the screen; opens no connection. */
@Composable
fun WatchAgents(app: SshPalApp) {
    val lifecycle = LocalLifecycleOwner.current
    LaunchedEffect(Unit) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            app.connections.states.map { all -> all.filterValues { it == ConnState.Connected }.keys }.distinctUntilChanged().collectLatest { ids ->
                coroutineScope {
                    ids.mapNotNull(app.connections::known).forEach { connection ->
                        launch {
                            while (true) {
                                coroutineScope {
                                    launch { connection.refreshOverview() }
                                    launch { connection.agents.look() }
                                }
                                delay(LIST_PACE)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Under a connected server: how many agents wait, work, or stopped; nothing when there are none. */
@Composable
fun AgentLine(app: SshPalApp, serverId: Long) {
    val connection = app.connections.known(serverId) ?: return
    val state by connection.state.collectAsState()
    if (state != ConnState.Connected) return
    val asking by connection.agents.asking.collectAsState()
    val seen by connection.sessionsSeen.collectAsState()
    val finished by connection.finished.collectAsState()
    AgentLine(remember(asking, seen, finished) { Agents.count(seen, asking, finished) })
}

@Composable
fun AgentLine(count: AgentCount) {
    if (count == AgentCount(0, 0, 0)) return
    Row(Modifier.padding(top = 3.dp).testTag("agents"), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
        val style = MaterialTheme.typography.labelMedium
        if (count.waiting > 0) {
            StateMark(TabState.Waiting, false, MaterialTheme.colorScheme.onSurface, spoken = false)
            Text(pluralStringResource(R.plurals.agents_waiting, count.waiting, count.waiting), style = style, color = MaterialTheme.status.warn, fontWeight = FontWeight.Bold)
        }
        val rest = listOfNotNull(
            count.working.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.agents_working, it, it) },
            count.stopped.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.agents_stopped, it, it) },
        )
        if (rest.isNotEmpty()) Text(rest.joinToString(" · "), style = style, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** In the list of sessions the marks have words too; where nothing is known, nothing is said. */
@Composable
fun AgentWord(window: TmuxWindow, finished: Boolean) {
    val waits = window.id in LocalWaiting.current
    val word = if (waits) R.string.word_waiting else if (window.working) R.string.word_working else if (finished) R.string.word_stopped else return
    Text(stringResource(word), style = MaterialTheme.typography.labelMedium, color = if (waits) MaterialTheme.status.warn else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
}

/**
 * The terminal with the agent's choices as buttons under it. The terminal keeps its size, so that the program is not
 * made to draw anew: it only moves up, and not at all when the rows under the question are empty.
 */
@Composable
fun AnswerSpace(connection: ServerConnection, terminal: @Composable () -> Unit) {
    val state by connection.state.collectAsState()
    val windows by connection.windows.collectAsState()
    val panes by connection.panes.collectAsState()
    val scrolled by connection.scrolled.collectAsState()
    val asking by connection.agents.asking.collectAsState()
    val answering by connection.agents.answering.collectAsState()
    val scope = rememberCoroutineScope()
    var away by remember(connection) { mutableStateOf<Question?>(null) }

    val open = windows.firstOrNull { it.active }
    val here = asking.firstOrNull { it.window == open?.id && it.active && it.place == open.place }?.takeIf { state == ConnState.Connected && !scrolled }
    val question = here?.asking?.question?.takeIf { it != away }
    // The result belongs to the pane it was given in.
    val result = answering?.takeIf { a -> state == ConnState.Connected && open != null && a.question.place == open.place && asking.none { it.active && it.window == open.id && it.place == open.place && it.pane != a.question.pane } }
    LaunchedEffect(result) {
        if (result == null || result.outcome.busy) return@LaunchedEffect
        delay(if (result.outcome == Outcome.Answered) 2_500 else 8_000)
        connection.agents.seen()
    }
    val rows = connection.emulator.dimensions.rows
    // In a split window more rows lie under the pane.
    val under = panes.firstOrNull { it.id == here?.pane }?.let { rows - it.top - it.height } ?: 0
    val spare = ((here?.asking?.below ?: 0) + under).coerceIn(0, rows)
    // Nobody agrees to a command whose beginning lies above the edge.
    val shape = panes.firstOrNull { it.id == here?.pane }
    val columns = (shape?.width ?: connection.emulator.dimensions.columns).coerceAtLeast(1)
    fun rowsOf(cells: List<Int>) = cells.sumOf { ((it + columns - 1) / columns).coerceAtLeast(1) }
    // Counted from above and from below: what an agent writes over its question must not move it down.
    val top = here?.asking?.over?.let { over ->
        val under = question?.asked.orEmpty().map(Prompts::cells)
        (shape?.top ?: 0) + minOf(rowsOf(over), (shape?.height ?: rows) - here.asking.below - rowsOf(under)).coerceAtLeast(0)
    }
    var pushed by remember { mutableIntStateOf(0) }
    var readWhole by remember(connection) { mutableStateOf<Question?>(null) }
    var reading by remember(connection) { mutableStateOf<Question?>(null) }
    val unread = question != null && question != readWhole && (top == null || pushed > top)
    Layout(
        {
            Box { terminal() }
            Box {
                if (question != null || result != null) AnswerBar(
                    question, result, onHide = { away = question; connection.agents.seen() }, onRead = { reading = question }.takeIf { unread },
                ) { q, choice -> scope.launch { connection.agents.answer(q, choice) } }
            }
        },
        Modifier.fillMaxSize().clipToBounds(),
    ) { (screen, bar), room ->
        // The terminal is never covered by more than half.
        val buttons = bar.measure(room.copy(minWidth = room.maxWidth, minHeight = 0, maxHeight = room.maxHeight / 2))
        val whole = screen.measure(room)
        val up = (buttons.height - spare * room.maxHeight / rows.coerceAtLeast(1)).coerceAtLeast(0)
        // In rows, a part of one counts.
        val gone = (up * rows + room.maxHeight - 1) / room.maxHeight.coerceAtLeast(1)
        if (gone != pushed) pushed = gone
        layout(room.maxWidth, room.maxHeight) {
            whole.place(0, -up)
            buttons.place(0, room.maxHeight - buttons.height)
        }
    }
    reading?.let { q ->
        var begins by remember(q) { mutableStateOf(here?.asking?.over != null) }
        val text by produceState(q.asked.joinToString("\n").takeIf { begins }, q) {
            if (value != null) return@produceState
            // It is taller than the screen, so what tmux keeps above is read too: mostly its beginning is there.
            val older = connection.history()?.lines()?.takeLast(BEFORE)?.joinToString("\n")
            val whole = older?.let { Prompts.read(q.pane, it, q.place) }?.takeIf { it.over != null && it.question?.choices == q.choices }
            begins = whole != null
            value = whole?.question?.asked?.joinToString("\n") ?: older ?: q.asked.joinToString("\n")
        }
        Dialog({ reading = null }, DialogProperties(usePlatformDefaultWidth = false)) { WholeQuestion(text, begins, { reading = null }) { reading = null; readWhole = q } }
    }
}

/** All of a question the terminal has no room for beside the buttons. The choices open once its end was on the screen, and never without its beginning. */
@Composable
fun WholeQuestion(text: String?, begins: Boolean, onBack: () -> Unit, onRead: () -> Unit) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    var seen by remember(text) { mutableStateOf(false) }
    LaunchedEffect(text, scroll.value, scroll.maxValue) { if (text != null && scroll.maxValue != Int.MAX_VALUE && scroll.value >= scroll.maxValue) seen = true }
    GuidePage(
        stringResource(R.string.answer_whole), null, onBack, scroll,
        bottom = {
            if (text != null && begins) {
                if (seen) MainButton(stringResource(R.string.answer_seen), Modifier.testTag("answer-seen"), onClick = onRead)
                else MainButton(stringResource(R.string.request_read_on)) { scope.launch { scroll.animateScrollBy(scroll.viewportSize * 0.8f) } }
            }
        },
    ) {
        if (text == null) return@GuidePage Waiting()
        if (!begins) Text(stringResource(R.string.answer_no_beginning), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.status.warn)
        SelectionContainer(Modifier.testTag("whole-question")) {
            Text(remember(text) { text.lines().joinToString("\n", transform = Prompts::plain).trim('\n') }, style = MonoSmall, color = MaterialTheme.colorScheme.onBackground)
        }
    }
}

@Composable
fun AnswerBar(
    question: Question?, result: Answering?, onHide: () -> Unit,
    /** Set while a part of the question is out of sight: the choices wait until it was read. */
    onRead: (() -> Unit)? = null, onAnswer: (Question, Choice) -> Unit,
) =
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, modifier = Modifier.fillMaxWidth().testTag("answers")) {
        Column(Modifier.padding(start = 12.dp, bottom = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    result?.let { said(it) } ?: question?.title?.ifEmpty { stringResource(R.string.answer_read_above) }.orEmpty(),
                    Modifier.weight(1f).padding(vertical = 8.dp).testTag("answer-state").semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.titleSmall, maxLines = 3, overflow = TextOverflow.Ellipsis,
                    color = if (result == null || result.outcome.busy || result.outcome == Outcome.Answered) MaterialTheme.colorScheme.onSurface else MaterialTheme.status.warn,
                )
                IconButton(onHide, Modifier.testTag("answers-away")) { Icon(Icons.Outlined.Close, stringResource(R.string.answers_away), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            if (question != null && onRead != null) TextButton(onRead, Modifier.testTag("answer-read")) { Text(stringResource(R.string.answer_read)) }
            // A new question gets new buttons: a finger that is down on an old one lets go of nothing.
            if (question != null) key(question) {
                var settled by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) { delay(SETTLE); settled = true }
                @Composable fun Button(c: Choice, modifier: Modifier) {
                    val pressed = result?.takeIf { it.question == question && it.choice == c }?.outcome?.busy == true
                    ChoiceButton(c, pressed, settled && onRead == null && result?.outcome?.busy != true, modifier) { onAnswer(question, c) }
                }
                BoxWithConstraints(Modifier.verticalScroll(rememberScrollState()).padding(end = 12.dp)) {
                    // A phone lying on its side has no height for more than one: "Yes" alone would be no choice.
                    if (maxWidth / question.choices.size >= 180.dp) Row(Modifier.height(IntrinsicSize.Max), Arrangement.spacedBy(6.dp)) {
                        question.choices.forEach { Button(it, Modifier.weight(1f).fillMaxHeight()) }
                    } else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        question.choices.forEach { Button(it, Modifier.fillMaxWidth()) }
                    }
                }
            }
        }
    }

@Composable
private fun ChoiceButton(choice: Choice, pressed: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick, modifier.testTag("answer:${choice.number}").then(if (pressed) Modifier.border(2.dp, colors.primary, Rounded) else Modifier),
        enabled = enabled, shape = Rounded, color = if (pressed) colors.primaryContainer else colors.surfaceContainerHighest,
        contentColor = if (enabled || pressed) colors.onSurface else colors.onSurface.copy(alpha = 0.5f),
    ) {
        Row(Modifier.heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Box(Modifier.widthIn(min = 20.dp), Alignment.Center) {
                if (pressed) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else Text("${choice.number}", style = MaterialTheme.typography.titleMedium, color = colors.primary)
            }
            // Never shortened: the end of a sentence can be what matters.
            Column {
                Text(choice.text, style = MaterialTheme.typography.bodyLarge)
                if (choice.more.isNotEmpty()) Text(choice.more, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun said(a: Answering): String {
    val choice = a.choice.text
    return when (a.outcome) {
        Outcome.Sending -> stringResource(R.string.answer_sending, choice)
        Outcome.Sent -> stringResource(R.string.answer_sent, choice)
        Outcome.Answered -> stringResource(R.string.answer_done, choice)
        Outcome.OnlyMarked -> stringResource(R.string.answer_marked, choice)
        Outcome.Unchanged -> stringResource(R.string.answer_unchanged, choice)
        Outcome.OtherQuestion -> stringResource(R.string.answer_other)
        Outcome.Scrolled -> stringResource(R.string.answer_scrolled)
        Outcome.Synchronized -> stringResource(R.string.answer_synchronized)
        Outcome.TooLate -> stringResource(R.string.answer_late)
        Outcome.TooOld -> stringResource(R.string.answer_too_old)
        Outcome.NoConnection -> stringResource(R.string.answer_no_connection)
        Outcome.Unknown -> stringResource(R.string.answer_unknown)
    }
}
