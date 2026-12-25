package cz.netbite.sshpal.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import cz.netbite.sshpal.files.Paths
import cz.netbite.sshpal.ui.theme.MonoSmall

/** Longer lines go on in the next row: neither the screen nor the text engine takes a line of a megabyte. */
const val ROW_LENGTH = 1000

/** What a line looks like: tabs become spaces, other control characters are drawn. */
fun displayed(line: String): String = Paths.shown(if ('\t' in line) line.replace("\t", "    ") else line)

/** A line in rows of at most [ROW_LENGTH]; no letter is cut in two. */
fun rowsOf(line: String): List<String> {
    if (line.length <= ROW_LENGTH) return listOf(line)
    val rows = ArrayList<String>()
    var from = 0
    while (from < line.length) {
        var to = minOf(from + ROW_LENGTH, line.length)
        if (to < line.length && line[to - 1].isHighSurrogate()) to--
        rows += line.substring(from, to)
        from = to
    }
    return rows
}

/** Width in letters; Chinese letters and most pictures take two. */
fun cells(text: String): Int = text.length + text.count { it.code in 0x1100..0x115f || it.code in 0x2e80..0xffe6 && !it.isSurrogate() }

@Composable
fun cellWidth(): Dp {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    return remember(density) { with(density) { (measurer.measure("0".repeat(100), MonoSmall).size.width / 100f).toDp() } }
}

/**
 * One row of code. Its numbers stay while the text moves sideways; every row shares [sideways], so they move together.
 * [width] is that of the longest line, null to wrap.
 */
@Composable
fun CodeRow(numbers: List<String>, numberWidth: Dp, text: String, sideways: ScrollState, width: Dp?, background: Color = Color.Transparent, sign: String? = null, signColor: Color = Color.Unspecified) = Row(
    Modifier.fillMaxWidth().background(background), verticalAlignment = Alignment.Top,
) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
    DisableSelection {
        for (n in numbers) Text(n, Modifier.width(numberWidth).padding(end = 6.dp), style = MonoSmall, color = quiet, textAlign = TextAlign.End, maxLines = 1, softWrap = false)
        if (sign != null) Text(sign, Modifier.padding(end = 4.dp), style = MonoSmall, color = signColor, maxLines = 1)
    }
    if (width == null) Text(text, Modifier.weight(1f).padding(end = 8.dp), style = MonoSmall, color = MaterialTheme.colorScheme.onBackground)
    else Box(Modifier.weight(1f).horizontalScroll(sideways)) {
        Text(text, Modifier.width(width), style = MonoSmall, color = MaterialTheme.colorScheme.onBackground, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip)
    }
}
