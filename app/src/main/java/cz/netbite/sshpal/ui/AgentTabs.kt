package cz.netbite.sshpal.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.netbite.sshpal.R
import cz.netbite.sshpal.term.TmuxWindow
import cz.netbite.sshpal.ui.theme.MonoSmall
import cz.netbite.sshpal.ui.theme.status
import kotlinx.coroutines.delay

/** In the order in which tabs stand. [Rest] is also everything of which nothing is known. */
enum class TabState {
    Waiting, Finished, Working, Rest;

    val needsYou get() = this == Waiting || this == Finished
}

fun stateOf(w: TmuxWindow, finished: Boolean, waiting: Set<String>) = when {
    w.id in waiting -> TabState.Waiting
    w.working -> TabState.Working
    finished || w.bell -> TabState.Finished
    else -> TabState.Rest
}

@Composable
fun stateOf(w: TmuxWindow, finished: Boolean) = stateOf(w, finished, LocalWaiting.current)

/** What a whole session is worth looking at for: the state of its most urgent window. */
fun stateOf(windows: List<TmuxWindow>, finished: Set<String>, waiting: Set<String>): TabState =
    windows.minOfOrNull { stateOf(it, it.id in finished, waiting) } ?: TabState.Rest

@Composable
fun stateOf(windows: List<TmuxWindow>, finished: Set<String>) = stateOf(windows, finished, LocalWaiting.current)

/** The window for which a session's tab stands: the most urgent one, of finished ones the latest, else the open one. */
fun Tab.Session.urgent(finished: Set<String>, waiting: Set<String>): TmuxWindow? =
    windows.minWithOrNull(compareBy({ stateOf(it, it.id in finished, waiting) }, { -finished.indexOf(it.id) }, { !it.active }))

private fun Tab.stands(finished: Set<String>, waiting: Set<String>): Pair<TabState, Int> {
    val w = when (this) { is Tab.Window -> window; is Tab.Session -> urgent(finished, waiting) } ?: return TabState.Rest to 0
    val state = stateOf(w, w.id in finished, waiting)
    return state to if (state == TabState.Finished) -finished.indexOf(w.id) else 0
}

/** What needs the person first; [finished] is in the order in which the windows finished. */
fun arranged(tabs: List<Tab>, finished: Set<String>, waiting: Set<String>): List<Tab> {
    val at = tabs.associateWith { it.stands(finished, waiting) }
    return tabs.sortedWith(compareBy({ at.getValue(it).first }, { at.getValue(it).second }))
}

/**
 * [tabs] on the seats of [held]. Whoever left keeps the seat for a while: when the person changes the session, its tab
 * gives way to its windows and theirs to a tab. A new one goes to the end, where it pushes nobody aside.
 */
fun seated(held: List<Tab>, tabs: List<Tab>): List<Tab> {
    val keys = tabs.map { it.key }.toSet()
    val seats = held.withIndex().associate { (i, t) -> t.key to i }
    fun related(a: Tab, b: Tab) = a is Tab.Session && b is Tab.Window && a.windows.any { it.id == b.window.id && it.place == b.window.place }
    fun seat(t: Tab) = seats[t.key] ?: held.indexOfFirst { related(it, t) || related(t, it) }.takeIf { it >= 0 } ?: Int.MAX_VALUE
    return (tabs + held.filter { it.key !in keys }).sortedBy(::seat)
}

/** The tabs in the order in which they stand now, and whether anybody is about to touch them. Not a state: whoever draws them is given [shown]. */
class TabRow(val list: LazyListState) {
    private var held = emptyList<Tab>()
    var shown = emptyList<Tab>()
        private set
    var sorts = false
        private set

    /** Whether the first one stands there because it needs the person. */
    var urgentFirst = false
        private set
    internal var moves by mutableIntStateOf(0)
        private set
    internal var touches = 0
    internal var down = false
    internal var moving = false

    internal fun offer(tabs: List<Tab>, wanted: List<Tab>, sorts: Boolean, urgentFirst: Boolean) {
        held = if (!sorts || shown.isEmpty()) wanted else seated(held, tabs)
        val keys = tabs.map { it.key }.toSet()
        shown = held.filter { it.key in keys }
        this.sorts = sorts
        this.urgentFirst = sorts && urgentFirst && shown.firstOrNull()?.key == wanted.firstOrNull()?.key
    }

    internal fun move(wanted: List<Tab>, toStart: Boolean) {
        held = wanted
        moving = true
        if (toStart) list.requestScrollToItem(0)
        moves++
    }
}

/** Nobody touched the row or typed for this long. */
internal const val CALM = 3_000L
private const val STEP = 250L

/** A finger on its way when the tabs moved lands on another one than it was meant for. */
internal const val LANDING = 700L

/** @param busy while a menu is open; [typed] changes with everything the person types */
@Composable
fun rememberTabRow(tabs: List<Tab>, finished: Set<String>, sorts: Boolean, busy: () -> Boolean, typed: () -> Any): TabRow {
    val list = rememberLazyListState()
    val row = remember { TabRow(list) }
    val waiting = LocalWaiting.current
    val wanted = if (sorts) arranged(tabs, finished, waiting) else tabs
    val urgent = wanted.firstOrNull()?.stands(finished, waiting)?.first?.needsYou == true
    // Read, so that a move draws the row anew.
    row.moves
    row.offer(tabs, wanted, sorts, urgent)
    val latest by rememberUpdatedState(wanted to urgent)
    val occupied by rememberUpdatedState(busy)
    val words by rememberUpdatedState(typed)
    val differs = row.shown.map { it.key } != wanted.map { it.key }
    LaunchedEffect(differs) {
        if (!differs) return@LaunchedEffect
        var calm = 0L
        var before = row.touches to words()
        while (calm < CALM) {
            delay(STEP)
            val now = row.touches to words()
            calm = if (now != before || row.down || list.isScrollInProgress || occupied()) 0 else calm + STEP
            before = now
        }
        row.move(latest.first, latest.second)
    }
    LaunchedEffect(row.moves) {
        delay(LANDING)
        row.moving = false
    }
    return row
}

/** Notes every touch before the tabs get it, and lets none through right after they moved. */
fun Modifier.guard(row: TabRow) = pointerInput(row) {
    awaitPointerEventScope {
        var missed = false
        try {
            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val pressed = event.changes.any { it.pressed }
                if (pressed && !row.down) missed = row.moving
                row.touches++
                row.down = pressed
                if (missed) event.changes.forEach { it.consume() }
            }
        } finally {
            row.down = false
        }
    }
}

/** Scrolls to the tab the person opens. One that only moved is not followed: that would hide the ones that need the person. */
@Composable
fun ShowOpenTab(tabs: List<Tab>, row: TabRow) {
    val open = tabs.indexOfFirst { it is Tab.Window && it.window.active }
    val key = tabs.getOrNull(open)?.key
    val before = remember { arrayOfNulls<String>(1) }
    LaunchedEffect(key, tabs.size) {
        val chosen = before[0] != null && before[0] != key
        before[0] = key
        if (open >= 0 && (chosen || !row.urgentFirst)) row.list.animateScrollToItem(open, -60)
    }
}

/** Told apart by shape, not only by colour, and still: a question mark, a tick, three dots, a faint ring, a shell's prompt. */
@Composable
fun StateMark(state: TabState, shell: Boolean, color: Color, spoken: Boolean = true) {
    val said = when (state) {
        TabState.Waiting -> stringResource(R.string.window_waiting)
        TabState.Finished -> stringResource(R.string.window_finished)
        TabState.Working -> stringResource(R.string.window_working)
        TabState.Rest -> ""
    }
    // Grows with the text, as far as a tab has room.
    val size = with(LocalDensity.current) { 14.sp.toDp() }.coerceIn(14.dp, 22.dp)
    Box(Modifier.size(size).semantics { if (spoken && said.isNotEmpty()) contentDescription = said }, Alignment.Center) {
        when (state) {
            TabState.Waiting -> Box(Modifier.fillMaxSize().background(MaterialTheme.status.warn, CircleShape), Alignment.Center) {
                val letter = with(LocalDensity.current) { (size * 0.75f).toSp() }
                Text("?", fontSize = letter, lineHeight = letter, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.surface)
            }
            TabState.Finished -> Box(Modifier.fillMaxSize().background(MaterialTheme.status.fine, CircleShape), Alignment.Center) {
                Icon(Icons.Default.Check, null, Modifier.fillMaxSize().padding(size * 0.12f), tint = MaterialTheme.colorScheme.surface)
            }
            TabState.Working -> Canvas(Modifier.fillMaxSize()) {
                for (i in 0..2) drawCircle(color, this.size.width * 0.13f, Offset(this.size.width * (0.14f + 0.36f * i), center.y))
            }
            TabState.Rest ->
                if (shell) Text(">_", style = MonoSmall, color = color.copy(alpha = 0.6f), softWrap = false, maxLines = 1, fontSize = 10.sp)
                else Box(Modifier.size(8.dp).border(1.5.dp, color.copy(alpha = 0.6f), CircleShape))
        }
    }
}
