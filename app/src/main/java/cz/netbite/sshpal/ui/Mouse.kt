package cz.netbite.sshpal.ui

import android.content.Context
import android.view.KeyEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import cz.netbite.sshpal.R
import cz.netbite.sshpal.term.PaneBorder
import cz.netbite.sshpal.term.ServerConnection
import cz.netbite.sshpal.term.TmuxPane
import cz.netbite.sshpal.term.copyPrivately
import org.connectbot.terminal.SelectionController
import org.connectbot.terminal.TerminalEmulator
import kotlin.math.abs

data class Cell(val column: Int, val row: Int)

/** Text marked with a mouse. Stays within the pane where it began, so lines of two panes never mix. */
class MouseSelection(private val emulator: TerminalEmulator) {
    data class Marked(val from: Cell, val to: Cell, val left: Int, val right: Int) {
        val rows get() = from.row..to.row
        fun columns(row: Int) = (if (row == from.row) from.column else left)..(if (row == to.row) to.column else right)
    }

    var marked by mutableStateOf<Marked?>(null)
        private set
    private var pane = TmuxPane("", 0, 0, 0, 0)
    private var start = Cell(0, 0)

    /** As it was when the mouse let go: an agent redraws its screen all the time. */
    private var text = ""

    fun begin(at: Cell, panes: List<TmuxPane>) {
        clear()
        val whole = TmuxPane("", 0, 0, emulator.dimensions.columns, emulator.dimensions.rows)
        pane = panes.firstOrNull { at.column in it.left until it.left + it.width && at.row in it.top until it.top + it.height } ?: whole
        start = at
    }

    fun extend(to: Cell) {
        val end = Cell(to.column.coerceIn(pane.left, pane.left + pane.width - 1), to.row.coerceIn(pane.top, pane.top + pane.height - 1))
        val (a, b) = listOf(start, end).sortedWith(compareBy({ it.row }, { it.column }))
        mark(a, b)
    }

    fun word() {
        val line = ScreenText.columns(emulator, start.row)
        fun belongs(i: Int) = i in pane.left until pane.left + pane.width && line.getOrNull(i)?.let { !it.isWhitespace() && it != '\u0000' && it !in AROUND_WORDS } == true
        if (!belongs(start.column)) return
        var a = start.column
        var b = start.column
        while (belongs(a - 1)) a--
        while (belongs(b + 1)) b++
        mark(Cell(a, start.row), Cell(b, start.row))
    }

    fun line() = mark(Cell(pane.left, start.row), Cell(pane.left + pane.width - 1, start.row))

    fun all(panes: List<TmuxPane>) {
        val here = if (marked != null) start else null
        begin(here ?: Cell(0, 0), if (here != null) panes else emptyList())
        mark(Cell(pane.left, pane.top), Cell(pane.left + pane.width - 1, pane.top + pane.height - 1))
    }

    private fun mark(from: Cell, to: Cell) {
        marked = Marked(from, to, pane.left, pane.left + pane.width - 1).also { m ->
            text = m.rows.joinToString("\n") { row -> m.columns(row).let { ScreenText.text(emulator, row, it.first, it.last) }.trimEnd() }.trim('\n')
        }
    }

    /** The marked text, or null when there is none. */
    fun take(): String? = text.takeIf { marked != null && it.isNotBlank() }

    fun clear() {
        marked = null
        text = ""
    }

    private companion object {
        const val AROUND_WORDS = "\"'`()[]{}<>|;,│┃"
    }
}

/** What a mouse over the terminal may touch. */
class MouseHost(
    val selection: MouseSelection,
    val connection: ServerConnection,
    val cell: () -> Size,
    val borders: () -> List<PaneBorder>,
    val panes: () -> List<TmuxPane>,
    /** Without tmux the lines scroll in the library, which knows only the finger. */
    val active: () -> Boolean,
    val onTextSize: (Float) -> Unit,
    val links: LinkDoor,
) {
    fun under(at: Offset): Under? = cell().let { underTap(connection.emulator, Cell((at.x / it.width).toInt(), (at.y / it.height).toInt()), panes(), links.made()) }

    var held by mutableStateOf<PaneBorder?>(null)
    var menuAt by mutableStateOf<Offset?>(null)

    /** The pointer that acts now is a mouse. */
    var here = false
}

/** Wheel, marking with a drag, a menu on the second button, and lines between panes that can be pulled. */
fun Modifier.mouse(host: MouseHost): Modifier = pointerInput(host) {
    var clicks = 0
    var clickedAt = 0L
    var clicked = Cell(-1, -1)
    var pressed: Offset? = null
    var pulled: Pair<PaneBorder, Cell>? = null
    var marking = false
    var rest = 0f

    fun cellAt(p: Offset) = Cell(
        (p.x / host.cell().width).toInt().coerceIn(0, host.connection.emulator.dimensions.columns - 1),
        (p.y / host.cell().height).toInt().coerceIn(0, host.connection.emulator.dimensions.rows - 1),
    )

    fun scroll(down: Float, at: Offset, sizes: Boolean) {
        // Turned the other way: what was left of the last turn does not count.
        if (rest * down < 0) rest = 0f
        rest += down
        val notches = rest.toInt()
        if (notches == 0) return
        rest -= notches
        val c = cellAt(at)
        if (sizes) host.onTextSize(-notches.toFloat())
        else host.connection.wheel(up = notches < 0, column = c.column + 1, row = c.row + 1, times = abs(notches).coerceAtMost(10))
    }

    awaitPointerEventScope {
        while (true) {
            val event: PointerEvent = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.first()
            fun consume() = event.changes.forEach { it.consume() }
            val at = change.position
            if (event.type == PointerEventType.PanMove && host.active()) {
                scroll(change.panOffset.y / (host.cell().height * ROWS_PER_NOTCH), at, false)
                consume()
                continue
            }
            if (event.type == PointerEventType.Scroll) {
                val sizes = event.keyboardModifiers.isCtrlPressed
                if (sizes || host.active()) {
                    scroll(change.scrollDelta.y, at, sizes)
                    consume()
                }
                continue
            }
            if (event.type == PointerEventType.Press) host.here = change.type == PointerType.Mouse
            if (change.type != PointerType.Mouse) continue
            when (event.type) {
                PointerEventType.Press -> {
                    if (event.buttons.isSecondaryPressed) {
                        host.menuAt = at
                        pressed = null
                        consume()
                        continue
                    }
                    if (!host.active()) continue
                    val c = cellAt(at)
                    clicks = if (change.uptimeMillis - clickedAt < DOUBLE_CLICK && c == clicked) clicks + 1 else 1
                    clickedAt = change.uptimeMillis
                    clicked = c
                    pressed = at
                    marking = false
                    // The second click must not open the first one's link again.
                    if (clicks > 1) consume()
                    host.selection.begin(c, host.panes())
                    if (clicks == 2) host.selection.word() else if (clicks > 2) host.selection.line()
                }
                PointerEventType.Move -> {
                    val from = pressed
                    if (from == null) {
                        if (change.pressed && host.active()) consume()
                        continue
                    }
                    val c = cellAt(at)
                    if (!marking && pulled == null) {
                        if ((at - from).getDistance() < MOUSE_SLOP.dp.toPx()) continue
                        val reach = GRIP.dp.toPx()
                        val border = borderNear(host.borders(), from, host.cell(), reach, reach)
                        if (border != null) {
                            pulled = border to border.cell(cellAt(from))
                            host.held = border
                            host.connection.dragBorder(ServerConnection.Drag.Press, pulled!!.second.column + 1, pulled!!.second.row + 1)
                        } else marking = true
                    }
                    pulled?.let { (border, last) ->
                        val now = if (border.upright) Cell(c.column, last.row) else Cell(last.column, c.row)
                        if (now != last) {
                            pulled = border to now
                            host.held = border.copy(at = if (border.upright) now.column else now.row)
                            host.connection.dragBorder(ServerConnection.Drag.Move, now.column + 1, now.row + 1)
                        }
                    }
                    if (marking) host.selection.extend(c)
                    consume()
                }
                PointerEventType.Release -> {
                    pulled?.let { (_, last) -> host.connection.dragBorder(ServerConnection.Drag.Release, last.column + 1, last.row + 1) }
                    if (pulled != null || marking || clicks > 1 || pressed == null && host.active()) consume()
                    else if (pressed != null) {
                        val under = host.under(at)
                        if (under != null) {
                            consume()
                            host.links.tap(under)
                        } else clicked.let { host.connection.click(it.column + 1, it.row + 1) }
                    }
                    pulled = null
                    host.held = null
                    pressed = null
                    marking = false
                }
            }
        }
    }
}

/** A line is picked up where it runs, wherever beside it the press was. */
private fun PaneBorder.cell(near: Cell) = if (upright) Cell(at, near.row.coerceIn(from, to)) else Cell(near.column.coerceIn(from, to), at)

private const val ROWS_PER_NOTCH = 3
private const val MOUSE_SLOP = 3
private const val GRIP = 6

/** Not the view configuration's: that one is quiet for the library's sake. */
private const val DOUBLE_CLICK = 350L

@Composable
fun MarkedText(selection: MouseSelection, cell: Size, modifier: Modifier) {
    val marked = selection.marked ?: return
    val color = MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)
    Canvas(modifier.testTag("marked")) {
        for (row in marked.rows) {
            val columns = marked.columns(row)
            if (!columns.isEmpty()) drawRect(color, Offset(columns.first * cell.width, row * cell.height), Size((columns.last - columns.first + 1) * cell.width, cell.height))
        }
    }
}

@Composable
fun MouseMenu(host: MouseHost, canCopy: Boolean, onCopy: () -> Unit, onPaste: () -> Unit, onAll: () -> Unit) {
    val at = host.menuAt ?: return
    Box(Modifier.offset { IntOffset(at.x.toInt(), at.y.toInt()) }) {
        DropdownMenu(true, { host.menuAt = null }, Modifier.testTag("mouse-menu")) {
            (remember(at) { host.under(at) } as? Link)?.let { link ->
                for ((text, act) in listOf(R.string.link_open to host.links::tap, R.string.link_copy to host.links::copy, R.string.link_share to host.links::share)) {
                    DropdownMenuItem({ Text(stringResource(text)) }, { host.menuAt = null; act(link) })
                }
                HorizontalDivider()
            }
            @Composable fun item(text: Int, enabled: Boolean, action: () -> Unit) = DropdownMenuItem({ Text(stringResource(text)) }, { host.menuAt = null; action() }, enabled = enabled)
            item(R.string.mouse_copy, canCopy, onCopy)
            item(R.string.paste, true, onPaste)
            item(R.string.mouse_all, true, onAll)
        }
    }
}

/** The library marks text by a long touch or two quick ones, with a magnifying glass; a mouse needs neither. */
class QuietForMouse(private val real: ViewConfiguration, private val mouse: () -> Boolean) : ViewConfiguration by real {
    override val longPressTimeoutMillis get() = if (mouse()) Int.MAX_VALUE.toLong() else real.longPressTimeoutMillis
    override val doubleTapTimeoutMillis get() = if (mouse()) 0 else real.doubleTapTimeoutMillis
}

/** Marked text, by finger or by mouse, for keys and menus. */
class Marks(val mouse: MouseSelection) {
    var touch by mutableStateOf<SelectionController?>(null)
    val any get() = mouse.marked != null || touch?.isSelectionActive == true

    fun copy(context: Context): Boolean {
        mouse.take()?.let {
            copyPrivately(context, it)
            mouse.clear()
            return true
        }
        return touch?.takeIf { it.isSelectionActive }?.copySelection()?.isNotEmpty() == true
    }

    /** Arrows move text marked by finger, Escape lets any go, other keys let it go and are typed. */
    fun key(e: KeyEvent): Boolean {
        if (KeyEvent.isModifierKey(e.keyCode) || !any) return false
        val finger = touch?.takeIf { it.isSelectionActive }
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> finger?.moveSelectionUp()?.let { return true }
            KeyEvent.KEYCODE_DPAD_DOWN -> finger?.moveSelectionDown()?.let { return true }
            KeyEvent.KEYCODE_DPAD_LEFT -> finger?.moveSelectionLeft()?.let { return true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> finger?.moveSelectionRight()?.let { return true }
        }
        mouse.clear()
        finger?.clearSelection()
        return e.keyCode == KeyEvent.KEYCODE_ESCAPE
    }
}
