package cz.netbite.sshpal.ui

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cz.netbite.sshpal.R
import cz.netbite.sshpal.monitor.History
import cz.netbite.sshpal.monitor.Sample
import cz.netbite.sshpal.ui.theme.MonoBody
import cz.netbite.sshpal.ui.theme.MonoSmall
import kotlin.math.abs

/**
 * One measure in percent over the time the monitor was open. A finger on it picks a moment, and [behind]
 * tells what stood behind the number then: a name and an amount, at most three.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HistoryChart(samples: List<Sample>, value: (Sample) -> Int?, behindTitle: String?, behind: (Sample) -> List<Pair<String, String>>, modifier: Modifier = Modifier) {
    val known = samples.filter { value(it) != null }
    if (known.size < 2) {
        Text(stringResource(R.string.chart_empty), modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val context = LocalContext.current
    var pickedAt by remember { mutableStateOf<Long?>(null) }
    val picked = known.firstOrNull { it.at == pickedAt }
    val shown = picked ?: known.last()
    val places = History.places(known)
    val values = known.map { value(it)!! }
    val peak = known[values.indexOf(values.max())]

    val current by rememberUpdatedState(known to places)
    fun pick(x: Float, width: Float) {
        val (all, at) = current
        val i = at.indices.minBy { abs(at[it] * width - x) }
        pickedAt = if (i == all.lastIndex) null else all[i].at
    }

    val line = MaterialTheme.colorScheme.primary
    val surface = MaterialTheme.colorScheme.surfaceContainer
    val grid = MaterialTheme.colorScheme.outlineVariant
    val ink = MaterialTheme.colorScheme.onSurfaceVariant
    val measurer = rememberTextMeasurer()
    val label = MonoSmall.copy(color = ink, fontSize = MaterialTheme.typography.labelSmall.fontSize)
    val axis = with(LocalDensity.current) { measurer.measure("100", label).size.width.toDp() } + 6.dp
    val spoken = stringResource(R.string.chart_spoken, values.min(), values.average().toInt(), values.max(), clock(context, peak.time))

    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${value(shown)} %", style = MonoBody, color = MaterialTheme.colorScheme.onSurface)
            Text(clock(context, shown.time), Modifier.weight(1f), style = MonoSmall, color = ink)
            if (picked != null) Small(stringResource(R.string.back_to_live)) { pickedAt = null }
        }
        Canvas(
            Modifier.fillMaxWidth().height(116.dp).testTag("chart").semantics { contentDescription = spoken }
                .pointerInput(axis) { detectTapGestures { pick(it.x, size.width - axis.toPx()) } }
                .pointerInput(axis) { detectHorizontalDragGestures { change, _ -> change.consume(); pick(change.position.x, size.width - axis.toPx()) } },
        ) {
            val inset = 5.dp.toPx()
            val width = size.width - axis.toPx()
            val height = size.height - 2 * inset
            fun y(v: Int) = inset + height * (1 - v.coerceIn(0, 100) / 100f)
            for (v in listOf(0, 50, 100)) {
                drawLine(grid, Offset(0f, y(v)), Offset(width, y(v)), 1.dp.toPx())
                val text = measurer.measure("$v", label)
                drawText(text, topLeft = Offset(size.width - text.size.width, (y(v) - text.size.height / 2f).coerceIn(0f, size.height - text.size.height)))
            }
            // Every stretch of watching is a line of its own; between them nobody looked.
            var from = 0
            for (i in known.indices) {
                if (i < known.lastIndex && known[i + 1].at - known[i].at <= History.PAUSE) continue
                val path = Path()
                for (j in from..i) if (j == from) path.moveTo(places[j] * width, y(values[j])) else path.lineTo(places[j] * width, y(values[j]))
                if (i > from) {
                    val area = Path().apply { addPath(path); lineTo(places[i] * width, y(0)); lineTo(places[from] * width, y(0)); close() }
                    drawPath(area, line.copy(alpha = 0.1f))
                    drawPath(path, line, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                } else drawCircle(line, 1.5.dp.toPx(), Offset(places[i] * width, y(values[i])))
                if (i < known.lastIndex) drawRect(grid.copy(alpha = 0.5f), Offset(places[i] * width, inset), Size((places[i + 1] - places[i]) * width, height))
                from = i + 1
            }
            val at = Offset(places[known.indexOf(shown)] * width, y(value(shown)!!))
            if (picked != null) drawLine(ink, Offset(at.x, inset), Offset(at.x, inset + height), 1.dp.toPx())
            drawCircle(surface, 6.dp.toPx(), at)
            drawCircle(line, 4.dp.toPx(), at)
        }
        Row(Modifier.padding(end = axis)) {
            Text(clock(context, known.first().time, seconds = false), Modifier.weight(1f), style = label)
            Text(clock(context, known.last().time, seconds = false), style = label)
        }
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.Center) {
            Text(stringResource(R.string.chart_low_average, values.min(), values.average().toInt()), Modifier.padding(vertical = 5.dp), style = MaterialTheme.typography.bodySmall, color = ink)
            Small(stringResource(R.string.chart_high, values.max(), clock(context, peak.time, seconds = false))) { pickedAt = peak.at }
        }
        if (behindTitle != null) {
            val rows = behind(shown)
            Text(behindTitle, style = MaterialTheme.typography.labelLarge, color = ink)
            // Always three lines, so that the page stands still under a moving finger.
            for (i in 0 until 3) {
                val row = rows.getOrNull(i)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(row?.first ?: if (i == 0) "–" else "", Modifier.weight(1f), style = MonoSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(row?.second.orEmpty(), style = MonoSmall)
                }
            }
        }
    }
}

@Composable
private fun Small(text: String, onClick: () -> Unit) = Text(
    text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
    modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 5.dp),
)

private fun clock(context: Context, time: Long, seconds: Boolean = true): String {
    val fields = (if (DateFormat.is24HourFormat(context)) "Hm" else "hm") + if (seconds) "s" else ""
    return DateFormat.format(DateFormat.getBestDateTimePattern(context.resources.configuration.locales[0], fields), time).toString()
}
