package cz.netbite.sshpal.ui.festive

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.luminance
import androidx.compose.material3.MaterialTheme
import kotlin.math.abs
import kotlin.math.sin

/** A string of lights in which every bulb is something the monitor watches: its colour is its health. */
@Composable
fun HealthLights(bulbs: List<Color>, alarmed: List<Boolean>, wire: Color, modifier: Modifier = Modifier) {
    val time by sceneTime()
    Canvas(modifier) {
        if (bulbs.isEmpty()) return@Canvas
        val arcs = (bulbs.size / 4).coerceIn(2, 5)
        val dip = size.height * 0.42f
        val top = size.height * 0.10f
        val arc = size.width / arcs
        val path = Path().apply {
            moveTo(0f, top)
            for (i in 0 until arcs) quadraticTo(arc * (i + 0.5f), top + dip * 2, arc * (i + 1), top)
        }
        drawPath(path, wire, style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round))
        bulbs.forEachIndexed { i, color ->
            val along = (i + 0.5f) / bulbs.size * arcs
            val local = along - along.toInt()
            val at = Offset(along * arc, top + 4 * dip * local * (1 - local))
            val on = if (alarmed[i]) 0.35f + 0.65f * abs(sin(time * 3.2f)) else 0.82f + 0.18f * sin(time * 1.1f + i * 1.7f)
            bulb(at, 5.dp.toPx(), color, on, wire, (local - 0.5f) * 36f)
        }
    }
}

private fun DrawScope.bulb(at: Offset, r: Float, color: Color, on: Float, cap: Color, lean: Float) = rotate(lean, at) {
    val centre = at + Offset(0f, r * 1.9f)
    drawCircle(color.copy(alpha = 0.22f * on), r * 2.3f, centre)
    drawPath(
        Path().apply {
            moveTo(centre.x - r * 0.45f, centre.y - r * 1.2f)
            cubicTo(centre.x - r * 1.5f, centre.y, centre.x - r * 0.8f, centre.y + r * 1.4f, centre.x, centre.y + r * 1.7f)
            cubicTo(centre.x + r * 0.8f, centre.y + r * 1.4f, centre.x + r * 1.5f, centre.y, centre.x + r * 0.45f, centre.y - r * 1.2f)
            close()
        },
        color.copy(alpha = on),
    )
    drawCircle(Color.White.copy(alpha = 0.5f * on), r * 0.28f, centre - Offset(r * 0.35f, r * 0.2f))
    drawRoundRect(cap, Offset(centre.x - r * 0.5f, centre.y - r * 1.9f), Size(r, r * 0.8f), CornerRadius(r * 0.2f))
}

/** Tiny lights along the lower edge of a bar. They take no room and stand still, so nothing moves beside the text. */
fun Modifier.barLights(on: Boolean): Modifier = if (!on) this else drawWithContent {
    drawContent()
    val gap = 22.dp.toPx()
    val y = size.height - 1.5.dp.toPx()
    val count = (size.width / gap).toInt()
    val colors = listOf(Color(0xFFFFD27A), Color(0xFFFF7A7A), Color(0xFF8FE3C0), Color(0xFF8FBEF7))
    drawLine(Color(0x55A3AEBC), Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
    for (i in 0..count) {
        val centre = Offset(gap * (i + 0.5f), y)
        drawCircle(colors[i % colors.size].copy(alpha = 0.2f), 4.5.dp.toPx(), centre)
        drawCircle(colors[i % colors.size], 1.8.dp.toPx(), centre)
    }
}

/** Snow resting on the upper edge of a card. Goes outside the card's clip. */
fun Modifier.snowCap(on: Boolean, seed: Int): Modifier = if (!on) this else composed {
    val light = MaterialTheme.colorScheme.background.luminance() > 0.5f
    val snow = if (light) Color(0xFFCFE0EF) else Color(0xFFE6EFF8)
    drawWithContent {
        drawContent()
        val h = 5.dp.toPx()
        val inset = 7.dp.toPx()
        // A drift that ends somewhere along the card, different on each.
        val end = size.width * (0.45f + 0.4f * ((seed * 37 % 10) / 10f))
        val path = Path().apply {
            moveTo(inset, h * 0.55f)
            quadraticTo(inset + h, -h * 0.9f, size.width * 0.14f, -h * 0.7f)
            quadraticTo(end * 0.5f, -h * 1.25f, end * 0.72f, -h * 0.5f)
            quadraticTo(end * 0.9f, -h * 0.3f, end, 0f)
            var x = end
            var i = 0
            while (x > inset + h * 2) {
                val step = h * (2.2f + (seed + i * 3) % 4)
                val to = (x - step).coerceAtLeast(inset)
                quadraticTo((x + to) / 2, h * (0.7f + 0.5f * ((seed + i) % 3)) , to, h * 0.25f)
                x = to
                i++
            }
            close()
        }
        drawPath(path, snow)
    }
}
