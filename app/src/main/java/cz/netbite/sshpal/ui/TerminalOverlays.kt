package cz.netbite.sshpal.ui

import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import cz.netbite.sshpal.R
import cz.netbite.sshpal.term.PaneBorder
import cz.netbite.sshpal.term.copyPrivately
import cz.netbite.sshpal.ui.theme.MonoSmall
import org.connectbot.terminal.SelectionController
import org.connectbot.terminal.SelectionMode
import kotlin.math.abs
import kotlin.math.ceil
import org.connectbot.terminal.R as LibraryR

/** Size of one character cell in pixels, computed the way the terminal library does. */
fun cellSize(typeface: Typeface, textPixels: Float): Size {
    val paint = Paint().apply { this.typeface = typeface; textSize = textPixels }
    val metrics = paint.fontMetrics
    return Size(paint.measureText("M").coerceAtLeast(1f), ceil(metrics.descent - metrics.ascent).coerceAtLeast(1f))
}

/** The line between panes a finger at [at] means, if any. Rows are thin and scrolling is upright, so flat lines reach less far. */
fun borderNear(borders: List<PaneBorder>, at: Offset, cell: Size, reachUpright: Float, reachFlat: Float): PaneBorder? = borders.mapNotNull { b ->
    val across = if (b.upright) at.x / cell.width else at.y / cell.height
    val along = if (b.upright) at.y / cell.height else at.x / cell.width
    val away = abs(across - b.at - 0.5f) * if (b.upright) cell.width else cell.height
    if (away > (if (b.upright) reachUpright else reachFlat) || along < b.from || along > b.to + 1) null else b to away
}.minByOrNull { it.second }?.first

/** A grip on every line between panes; the whole line while it is [held]. */
@Composable
fun PaneGrips(borders: List<PaneBorder>, held: PaneBorder?, cell: Size, modifier: Modifier) {
    val color = MaterialTheme.colorScheme.primary
    Canvas(modifier.testTag("grips")) {
        val thick = 4.dp.toPx()
        fun bar(b: PaneBorder, length: Float, alpha: Float) {
            val across = (b.at + 0.5f) * if (b.upright) cell.width else cell.height
            val unit = if (b.upright) cell.height else cell.width
            val middle = (b.from + b.to + 1) / 2f * unit
            val long = minOf(length, (b.to - b.from + 1) * unit)
            drawRoundRect(
                color.copy(alpha = alpha),
                if (b.upright) Offset(across - thick / 2, middle - long / 2) else Offset(middle - long / 2, across - thick / 2),
                if (b.upright) Size(thick, long) else Size(long, thick), CornerRadius(thick / 2),
            )
        }
        for (b in borders) if (held == null) bar(b, 30.dp.toPx(), 0.75f)
        if (held != null) bar(held, Float.MAX_VALUE, 0.9f)
    }
}

/** The library's own copy buttons are fixed squares in which longer words than "Copy" break; this shape leaves nothing of them. */
object Gone : CornerBasedShape(CornerSize(0f), CornerSize(0f), CornerSize(0f), CornerSize(0f)) {
    override fun copy(topStart: CornerSize, topEnd: CornerSize, bottomEnd: CornerSize, bottomStart: CornerSize) = this
    override fun createOutline(size: Size, topStart: Float, topEnd: Float, bottomEnd: Float, bottomStart: Float, layoutDirection: LayoutDirection): Outline = Outline.Rectangle(Rect.Zero)
}

/** What to do with selected text, near the finger that selected it but never under it. */
@Composable
fun SelectionBar(selection: SelectionController, touch: Offset, onPaste: () -> Unit, link: Link? = null, links: LinkDoor? = null) {
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    Box(
        Modifier.layout { measurable, constraints ->
            val bar = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
            layout(constraints.maxWidth, constraints.maxHeight) {
                val margin = 8.dp.roundToPx()
                // The handles of the selection hang under the text.
                val below = touch.y.toInt() + 44.dp.roundToPx()
                bar.place(
                    (touch.x.toInt() - bar.width / 2).coerceIn(margin, (constraints.maxWidth - bar.width - margin).coerceAtLeast(margin)),
                    if (below + bar.height <= constraints.maxHeight) below else (touch.y.toInt() - 60.dp.roundToPx() - bar.height).coerceAtLeast(0),
                )
            }
        },
    ) {
        Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface, shadowElevation = 4.dp, modifier = Modifier.testTag("selection-bar")) {
            Column(Modifier.width(IntrinsicSize.Max)) {
            if (link != null && links != null) {
                Column(Modifier.widthIn(max = 280.dp).testTag("link-bar")) {
                    Text(link.address, Modifier.padding(horizontal = 14.dp).padding(top = 10.dp, bottom = 2.dp), style = MonoSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    @Composable fun act(text: Int, tag: String, action: () -> Unit) = Text(
                        stringResource(text), Modifier.fillMaxWidth().clickable { selection.clearSelection(); action() }.testTag(tag).padding(horizontal = 14.dp, vertical = 14.dp), style = MaterialTheme.typography.labelLarge,
                    )
                    // What cannot open at once explains itself in the sheet.
                    act(R.string.link_open, "bar-open") { links.tap(link) }
                    act(R.string.link_copy, "bar-copy") { links.copy(link) }
                    act(R.string.link_share, "bar-share") { links.share(link) }
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.25f)))
            }
            Row(Modifier.height(38.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.height(38.dp).clickable { selection.copySelection() }.testTag("copy-selection").padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(stringResource(LibraryR.string.terminal_selection_copy), style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false) }
                Box(Modifier.size(1.dp, 20.dp).background(MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = 0.25f)))
                Box {
                    val more = stringResource(LibraryR.string.terminal_selection_more_options_description)
                    Box(
                        Modifier.size(38.dp).clickable { menu = true }.semantics { contentDescription = more },
                        contentAlignment = Alignment.Center,
                    ) { Text("⋮", style = MaterialTheme.typography.labelLarge) }
                    DropdownMenu(menu, { menu = false }) {
                        @Composable fun item(text: Int, action: () -> Unit) = DropdownMenuItem({ Text(stringResource(text)) }, { menu = false; action() })
                        item(LibraryR.string.terminal_selection_select_all, selection::selectAll)
                        item(LibraryR.string.terminal_selection_select_all_visible, selection::selectAllVisible)
                        item(LibraryR.string.terminal_selection_share) { selection.copySelection().takeIf { it.isNotEmpty() }?.let { shareText(context, it) } }
                        item(LibraryR.string.terminal_selection_paste) { selection.clearSelection(); onPaste() }
                        item(LibraryR.string.terminal_selection_mode_character) { selection.setSelectionMode(SelectionMode.CHARACTER) }
                        item(LibraryR.string.terminal_selection_mode_word) { selection.setSelectionMode(SelectionMode.WORD) }
                        item(LibraryR.string.terminal_selection_mode_line) { selection.setSelectionMode(SelectionMode.LINE) }
                    }
                }
            }
            }
        }
    }
}

/** Takes the library's plain copies and marks them as sensitive, so that no other copy ever exists. */
@Suppress("DEPRECATION")
class PrivateClipboard(private val context: Context, private val real: androidx.compose.ui.platform.ClipboardManager) : androidx.compose.ui.platform.ClipboardManager by real {
    override fun setText(annotatedString: AnnotatedString) = copyPrivately(context, annotatedString.text)
}
