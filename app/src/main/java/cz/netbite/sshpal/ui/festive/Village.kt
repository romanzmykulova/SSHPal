package cz.netbite.sshpal.ui.festive

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import cz.netbite.sshpal.ui.theme.Mono
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** A server's cottage: its windows shine while the server is connected. */
enum class Light { Dark, Lit, Trouble }

private val SNOW = Color(0xFFEAF2FA)
private val WINDOW = Color(0xFFFFD27A)
private val BERRY = Color(0xFFD94A4A)
private val PINE = Color(0xFF1D4A3A)
private val PARTY = listOf(Color(0xFFFFD27A), Color(0xFFFF7A7A), Color(0xFF8FE3C0), Color(0xFF8FBEF7), Color(0xFFE3A5F5))

/** Fractions of the scene, so one picture fits a header, a sideways phone and a whole screen. */
private class Speck(random: Random) {
    val x = random.nextFloat()
    val y = random.nextFloat()
    val size = random.nextFloat()
    val phase = random.nextFloat()
}

/**
 * A winter night drawn by hand. [ground] is the colour of the page below, into which the snow runs out.
 * @param snowline how far down the village stands, as a fraction of the height
 */
@Composable
fun Village(
    season: Season,
    houses: List<Light>,
    ground: Color,
    year: Int,
    modifier: Modifier = Modifier,
    snowline: Float = 0.78f,
) {
    NightStatusBar()
    val time by sceneTime()
    val stars = remember { Random(4).let { r -> List(70) { Speck(r) } } }
    val flakes = remember { Random(9).let { r -> List(80) { Speck(r) } } }
    val text = rememberTextMeasurer()
    Canvas(modifier.clipToBounds()) {
        val t = time
        // One unit is a hundredth of a phone's width, whatever the scene's shape.
        val u = minOf(size.width, size.height * 2f) / 100f
        val base = size.height * snowline
        drawRect(Brush.verticalGradient(listOf(Color(0xFF050A1C), Color(0xFF10264A), Color(0xFF35557B)), endY = base))
        aurora(t, base)
        for (s in stars) {
            val shine = 0.35f + 0.65f * abs(sin(t * (0.4f + s.phase) + s.phase * 9f))
            drawCircle(Color.White.copy(alpha = shine * 0.9f), u * (0.12f + 0.22f * s.size), Offset(s.x * size.width, s.y * base * 0.72f))
        }
        val moon = Offset(size.width * 0.74f, base * 0.33f)
        drawCircle(Brush.radialGradient(listOf(Color(0x66FFF3D0), Color.Transparent), moon, u * 20f), u * 20f, moon)
        drawCircle(Color(0xFFFFF6DC), u * 6.4f, moon)
        for ((dx, dy, r) in listOf(Triple(-2f, -1.6f, 1.2f), Triple(1.8f, 1.2f, 1.6f), Triple(2.4f, -2.4f, 0.8f))) {
            drawCircle(Color(0x22A08A5A), u * r, moon + Offset(u * dx, u * dy))
        }
        if (season == Season.NewYear) fireworks(t, u, base, year, text) else sleigh(t, u, moon)

        ridge(base - u * 13f, u * 7f, 0.4f, Color(0xFF24425F), Color(0xFF1B3550))
        ridge(base - u * 6f, u * 3.4f, 2.1f, Color(0xFF6F8FAE), Color(0xFF3D5C7C))
        for (i in 0..15) {
            val x = size.width * (i + 0.5f * (i % 2)) / 15f
            pine(Offset(x, base - u * (3.2f - (i % 3) * 0.8f)), u * (5.5f + (i * 7 % 5)), Color(0xFF17364A), 0.35f)
        }

        // The village stands in the middle, however many servers there are.
        val shown = houses.take(6).ifEmpty { listOf(Light.Dark) }
        val step = u * 14.5f
        val left = size.width * 0.46f - step * (shown.size - 1) / 2f
        shown.forEachIndexed { i, light ->
            cottage(Offset(left + step * i, base + u * (0.8f + (i % 2) * 1.4f)), u * (1f + 0.08f * (i * 5 % 3)), light, t + i * 1.7f)
        }
        tree(Offset(size.width * 0.89f, base + u * 6f), u * 25f, t)

        val front = Path().apply {
            moveTo(0f, base + u * 5f)
            cubicTo(size.width * 0.25f, base - u * 0.5f, size.width * 0.45f, base + u * 8f, size.width * 0.7f, base + u * 4.5f)
            cubicTo(size.width * 0.85f, base + u * 2.5f, size.width * 0.95f, base + u * 4f, size.width, base + u * 5f)
            lineTo(size.width, size.height)
            lineTo(0f, size.height)
            close()
        }
        drawPath(front, Brush.verticalGradient(listOf(Color(0xFFC9DAEA), ground), startY = base, endY = size.height))
        snowman(Offset(size.width * 0.12f, base + u * 6.5f), u * 1.05f, t)

        for (f in flakes) {
            val fall = (f.y + t * (0.035f + 0.05f * f.size)) % 1f
            val sway = sin(t * 0.7f + f.phase * 12f) * u * 1.6f
            // Fades before the text below begins.
            val fade = ((1f - fall) * 4f).coerceAtMost(1f)
            drawCircle(Color.White.copy(alpha = (0.35f + 0.55f * f.size) * fade), u * (0.25f + 0.5f * f.size), Offset(f.x * size.width + sway, fall * size.height))
        }
    }
}

private fun DrawScope.aurora(t: Float, base: Float) {
    for ((k, color) in listOf(Color(0xFF4FE0A8), Color(0xFF5FA8F0)).withIndex()) {
        val steps = 26
        val path = Path()
        fun top(i: Int): Float {
            val x = i / steps.toFloat()
            return base * (0.20f + 0.10f * k) + base * 0.07f * sin(x * 7f + t * 0.16f + k * 2f) + base * 0.03f * sin(x * 17f - t * 0.23f)
        }
        path.moveTo(0f, top(0))
        for (i in 1..steps) path.lineTo(size.width * i / steps, top(i))
        for (i in steps downTo 0) path.lineTo(size.width * i / steps, top(i) + base * (0.30f + 0.05f * sin(i * 0.9f + t * 0.2f)))
        path.close()
        val glow = 0.20f + 0.07f * sin(t * 0.3f + k)
        drawPath(path, Brush.verticalGradient(listOf(color.copy(alpha = 0f), color.copy(alpha = glow), color.copy(alpha = 0f)), base * 0.1f, base * 0.72f))
    }
}

private fun DrawScope.ridge(y: Float, height: Float, shift: Float, top: Color, bottom: Color) {
    val path = Path().apply {
        moveTo(0f, size.height)
        for (i in 0..40) {
            val x = i / 40f
            lineTo(size.width * x, y - height * (0.5f + 0.5f * sin(x * 6.3f + shift)) - height * 0.35f * sin(x * 15f + shift * 2))
        }
        lineTo(size.width, size.height)
        close()
    }
    drawPath(path, Brush.verticalGradient(listOf(top, bottom), y - height, y + height * 2))
}

private fun DrawScope.pine(foot: Offset, height: Float, color: Color, snow: Float) {
    for (k in 0..2) {
        val y = foot.y - height * (0.12f + 0.27f * k)
        val half = height * (0.27f - 0.06f * k)
        val tip = y - height * 0.42f
        drawPath(triangle(foot.x, y, half, tip), color)
        drawPath(triangle(foot.x, tip + height * 0.17f, half * 0.42f, tip), SNOW.copy(alpha = snow))
    }
}

private fun triangle(x: Float, y: Float, half: Float, tip: Float) = Path().apply {
    moveTo(x - half, y)
    quadraticTo(x, y + half * 0.22f, x + half, y)
    lineTo(x, tip)
    close()
}

private fun DrawScope.cottage(foot: Offset, u: Float, light: Light, t: Float) {
    val w = u * 9.5f
    val h = u * 6.2f
    val x = foot.x - w / 2
    val y = foot.y - h
    val lit = light != Light.Dark
    val flicker = 0.92f + 0.08f * sin(t * 3.1f)
    val glow = if (light == Light.Trouble) Color(0xFFFF8A6A).copy(alpha = 0.55f + 0.45f * abs(sin(t * 2.4f))) else WINDOW.copy(alpha = flicker)
    if (lit) {
        val centre = Offset(foot.x, foot.y - h * 0.4f)
        drawCircle(Brush.radialGradient(listOf(glow.copy(alpha = 0.34f), Color.Transparent), centre, w * 1.15f), w * 1.15f, centre)
    }
    // Chimney, and smoke when somebody is at home.
    drawRect(Color(0xFF5B3A34), Offset(x + w * 0.70f, y - h * 0.62f), Size(w * 0.13f, h * 0.5f))
    drawRoundRect(SNOW, Offset(x + w * 0.67f, y - h * 0.70f), Size(w * 0.19f, h * 0.13f), CornerRadius(u))
    if (lit) for (k in 0..4) {
        val p = (t * 0.16f + k / 5f) % 1f
        drawCircle(
            Color.White.copy(alpha = 0.26f * (1 - p)), u * (0.6f + 1.7f * p),
            Offset(x + w * 0.765f + u * 2.4f * p + u * 0.7f * sin(p * 7f + k), y - h * 0.8f - u * 8f * p),
        )
    }
    drawRect(Brush.verticalGradient(listOf(Color(0xFF7A4A3C), Color(0xFF573328)), y, foot.y), Offset(x, y), Size(w, h))
    for (k in 1..3) drawLine(Color(0x33000000), Offset(x, y + h * k / 4f), Offset(x + w, y + h * k / 4f), u * 0.18f)
    val roof = Path().apply {
        moveTo(x - w * 0.12f, y + h * 0.06f)
        lineTo(foot.x, y - h * 0.72f)
        lineTo(x + w * 1.12f, y + h * 0.06f)
        close()
    }
    drawPath(roof, Color(0xFF3A2A35))
    val snow = Path().apply {
        moveTo(x - w * 0.14f, y + h * 0.05f)
        quadraticTo(foot.x - w * 0.22f, y - h * 0.62f, foot.x, y - h * 0.84f)
        quadraticTo(foot.x + w * 0.22f, y - h * 0.62f, x + w * 1.14f, y + h * 0.05f)
        // The lower edge hangs in soft lumps.
        val lumps = 6
        for (k in 1..lumps) {
            val part = k / lumps.toFloat()
            val to = x + w * 1.14f - w * 1.28f * part
            val under = if (part <= 0.5f) y - h * 0.42f * (part * 2) else y - h * 0.42f * (2 - part * 2)
            quadraticTo(to + w * 0.107f, under + h * 0.16f, to, under - h * 0.02f)
        }
        close()
    }
    drawPath(snow, SNOW)
    for (k in 0..1) {
        val at = Offset(x + w * (0.13f + 0.51f * k), y + h * 0.24f)
        val pane = Size(w * 0.23f, h * 0.36f)
        drawRoundRect(if (lit) glow else Color(0xFF26313F), at, pane, CornerRadius(u * 0.3f))
        val bar = Color(0xFF45291F)
        drawLine(bar, at + Offset(pane.width / 2, 0f), at + Offset(pane.width / 2, pane.height), u * 0.28f)
        drawLine(bar, at + Offset(0f, pane.height / 2), at + Offset(pane.width, pane.height / 2), u * 0.28f)
        drawRoundRect(SNOW, at + Offset(-u * 0.25f, pane.height - u * 0.1f), Size(pane.width + u * 0.5f, u * 0.6f), CornerRadius(u * 0.3f))
    }
    val door = Offset(foot.x - w * 0.085f, foot.y - h * 0.52f)
    drawRoundRect(Color(0xFF8E2F2F), door, Size(w * 0.17f, h * 0.52f), CornerRadius(u * 0.5f))
    drawCircle(PINE, u * 0.72f, door + Offset(w * 0.085f, h * 0.17f), style = Stroke(u * 0.42f))
    drawCircle(BERRY, u * 0.26f, door + Offset(w * 0.085f, h * 0.17f + u * 0.72f))
}

private fun DrawScope.tree(foot: Offset, height: Float, t: Float) {
    drawRect(Color(0xFF4A2F25), Offset(foot.x - height * 0.035f, foot.y - height * 0.14f), Size(height * 0.07f, height * 0.14f))
    val shades = listOf(Color(0xFF17483A), Color(0xFF1D5644), Color(0xFF24644F), Color(0xFF2B735B))
    for (k in 0..3) {
        val y = foot.y - height * (0.10f + 0.19f * k)
        val half = height * (0.31f - 0.062f * k)
        drawPath(triangle(foot.x, y, half, y - height * 0.31f), shades[k])
        // Snow on the ends of the branches.
        for (side in listOf(-1f, 1f)) drawLine(SNOW.copy(alpha = 0.9f), Offset(foot.x + side * half * 0.97f, y - height * 0.004f), Offset(foot.x + side * half * 0.56f, y - height * 0.075f), height * 0.022f, StrokeCap.Round)
        val lights = 6 - k
        for (i in 0 until lights) {
            val at = (i + 0.5f) / lights * 2 - 1
            val centre = Offset(foot.x + at * half * 0.78f, y - height * 0.035f - height * 0.03f * (1 - at * at))
            val on = 0.45f + 0.55f * abs(sin(t * 1.3f + i * 1.9f + k * 2.3f))
            val color = PARTY[(i + k * 2) % PARTY.size]
            drawCircle(color.copy(alpha = 0.28f * on), height * 0.038f, centre)
            drawCircle(color.copy(alpha = on), height * 0.017f, centre)
        }
    }
    star(Offset(foot.x, foot.y - height * 1.0f), height * 0.075f, t)
}

private fun DrawScope.star(centre: Offset, radius: Float, t: Float) {
    val shine = 0.7f + 0.3f * sin(t * 2f)
    drawCircle(Brush.radialGradient(listOf(WINDOW.copy(alpha = 0.6f * shine), Color.Transparent), centre, radius * 3f), radius * 3f, centre)
    val path = Path()
    for (i in 0 until 10) {
        val r = if (i % 2 == 0) radius else radius * 0.45f
        val a = -PI / 2 + i * PI / 5
        val p = centre + Offset((r * cos(a)).toFloat(), (r * sin(a)).toFloat())
        if (i == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
    }
    path.close()
    drawPath(path, Color(0xFFFFE08A))
}

/** The house mascot: a snowman with a prompt for buttons. */
private fun DrawScope.snowman(foot: Offset, u: Float, t: Float) {
    val belly = foot - Offset(0f, u * 4.2f)
    val head = foot - Offset(0f, u * 10.6f)
    drawOval(Color(0x33203040), Offset(foot.x - u * 5f, foot.y - u * 0.7f), Size(u * 10f, u * 1.8f))
    val arm = Color(0xFF5A3B2C)
    drawLine(arm, belly + Offset(-u * 3.6f, -u * 1.6f), belly + Offset(-u * 7.2f, -u * 4f), u * 0.5f, StrokeCap.Round)
    val wave = u * 1.2f * sin(t * 3f)
    drawLine(arm, belly + Offset(u * 3.6f, -u * 1.6f), belly + Offset(u * 7f, -u * 5f + wave), u * 0.5f, StrokeCap.Round)
    fun ball(at: Offset, r: Float) = drawCircle(Brush.radialGradient(listOf(Color.White, Color(0xFFB9CCDF)), at - Offset(r * 0.35f, r * 0.4f), r * 1.7f), r, at)
    ball(belly, u * 4.6f)
    ball(head, u * 3.1f)
    val coal = Color(0xFF1B2430)
    drawPath(Path().apply { moveTo(belly.x - u * 2f, belly.y - u * 1.2f); lineTo(belly.x - u * 0.3f, belly.y + u * 0.2f); lineTo(belly.x - u * 2f, belly.y + u * 1.6f) }, coal, style = Stroke(u * 0.75f, cap = StrokeCap.Round))
    if (sin(t * 4.2f) > -0.2f) drawLine(coal, belly + Offset(u * 0.6f, u * 1.7f), belly + Offset(u * 2.5f, u * 1.7f), u * 0.75f, StrokeCap.Round)
    drawCircle(coal, u * 0.42f, head + Offset(-u * 1.05f, -u * 0.6f))
    drawCircle(coal, u * 0.42f, head + Offset(u * 1.05f, -u * 0.6f))
    drawPath(Path().apply { moveTo(head.x, head.y - u * 0.1f); lineTo(head.x + u * 3f, head.y + u * 0.6f); lineTo(head.x, head.y + u * 0.8f); close() }, Color(0xFFF08A3C))
    drawLine(BERRY, head + Offset(-u * 2.6f, u * 2.5f), head + Offset(u * 2.6f, u * 2.5f), u * 1.4f, StrokeCap.Round)
    drawLine(BERRY, head + Offset(u * 1.6f, u * 2.7f), head + Offset(u * 2.4f, u * 6f), u * 1.3f, StrokeCap.Round)
    // Hat
    rotate(-10f, head) {
        drawPath(
            Path().apply {
                moveTo(head.x - u * 2.9f, head.y - u * 1.9f)
                quadraticTo(head.x - u * 0.8f, head.y - u * 8f, head.x + u * 4f, head.y - u * 5.4f)
                quadraticTo(head.x + u * 2.2f, head.y - u * 4.4f, head.x + u * 2.9f, head.y - u * 1.9f)
                close()
            },
            BERRY,
        )
        drawLine(Color.White, Offset(head.x - u * 2.9f, head.y - u * 1.9f), Offset(head.x + u * 2.9f, head.y - u * 1.9f), u * 1.5f, StrokeCap.Round)
        drawCircle(Color.White, u * 1.1f, Offset(head.x + u * 4.2f, head.y - u * 5.2f))
    }
}

/** Crosses the sky in front of the moon, then stays away for a while. */
private fun DrawScope.sleigh(t: Float, u: Float, moon: Offset) {
    val part = (t % 26f) / 14f
    if (part > 1f) return
    val s = u * 0.62f
    val x = -u * 30f + (size.width + u * 60f) * part
    val y = moon.y + u * 4f - u * 9f * sin(part * PI).toFloat() + u * 0.8f * sin(t * 2.2f)
    val ink = Color(0xFF0A0F1E)
    fun line(a: Offset, b: Offset, w: Float) = drawLine(ink, a, b, s * w, StrokeCap.Round)
    translate(x, y) {
        // Sleigh, sack and Santa
        drawPath(Path().apply { moveTo(0f, -s * 4f); quadraticTo(s * 1f, s * 0.6f, s * 4f, s * 0.6f); lineTo(s * 9f, s * 0.6f); quadraticTo(s * 11f, -s * 0.4f, s * 11f, -s * 2.6f); lineTo(s * 4.4f, -s * 1.8f); close() }, ink)
        drawPath(Path().apply { moveTo(s * 0.6f, s * 2.2f); lineTo(s * 10.5f, s * 2.2f); quadraticTo(s * 13f, s * 2f, s * 12.4f, 0f) }, ink, style = Stroke(s * 0.5f, cap = StrokeCap.Round))
        line(Offset(s * 3f, s * 0.6f), Offset(s * 3f, s * 2.2f), 0.4f)
        line(Offset(s * 8.4f, s * 0.6f), Offset(s * 8.4f, s * 2.2f), 0.4f)
        drawCircle(ink, s * 2.5f, Offset(s * 3.4f, -s * 3.4f))
        drawOval(ink, Offset(s * 5.6f, -s * 5.2f), Size(s * 3.6f, s * 4.6f))
        drawCircle(ink, s * 1.2f, Offset(s * 7.8f, -s * 5.9f))
        drawPath(Path().apply { moveTo(s * 6.7f, -s * 6.3f); lineTo(s * 5.4f, -s * 8.6f); lineTo(s * 8.9f, -s * 6.5f); close() }, ink)
        line(Offset(s * 8.6f, -s * 3.6f), Offset(s * 38f, -s * 3.6f), 0.2f)
        for (k in 0..2) {
            val deer = s * (16f + 9f * k)
            val hop = s * 0.8f * sin(t * 7f + k * 1.4f)
            val top = -s * 3f + hop
            drawOval(ink, Offset(deer, top - s * 1f), Size(s * 5.2f, s * 2.2f))
            line(Offset(deer + s * 4.6f, top), Offset(deer + s * 6f, top - s * 2.6f), 1f)
            drawOval(ink, Offset(deer + s * 5.4f, top - s * 3.7f), Size(s * 2.4f, s * 1.3f))
            line(Offset(deer + s * 5.8f, top - s * 3.4f), Offset(deer + s * 4.9f, top - s * 5.8f), 0.3f)
            line(Offset(deer + s * 5.4f, top - s * 4.7f), Offset(deer + s * 6.3f, top - s * 5.8f), 0.3f)
            val run = sin(t * 7f + k * 1.4f)
            line(Offset(deer + s * 0.8f, top + s * 0.6f), Offset(deer - s * 0.8f - s * run, top + s * 3.2f), 0.45f)
            line(Offset(deer + s * 1.4f, top + s * 0.6f), Offset(deer + s * 1f + s * run, top + s * 3.4f), 0.45f)
            line(Offset(deer + s * 4f, top + s * 0.6f), Offset(deer + s * 5.4f + s * run, top + s * 3f), 0.45f)
            line(Offset(deer + s * 4.4f, top + s * 0.4f), Offset(deer + s * 6.4f - s * run, top + s * 2.4f), 0.45f)
            if (k == 2) drawCircle(Color(0xFFFF5A4A), s * 0.55f, Offset(deer + s * 7.8f, top - s * 3f))
        }
    }
}

private fun DrawScope.fireworks(t: Float, u: Float, base: Float, year: Int, text: TextMeasurer) {
    for (k in 0..4) {
        val period = 3.6f + k * 0.5f
        val round = ((t + k * 1.3f) / period).toInt()
        val part = ((t + k * 1.3f) % period) / period
        val random = Random(round * 31 + k)
        val centre = Offset(size.width * (0.1f + 0.8f * random.nextFloat()), base * (0.12f + 0.42f * random.nextFloat()))
        val color = PARTY[random.nextInt(PARTY.size)]
        if (part < 0.25f) {
            val rise = part / 0.25f
            val from = Offset(centre.x, base)
            val head = from + (centre - from) * rise
            drawLine(Brush.verticalGradient(listOf(color, Color.Transparent), head.y, head.y + u * 7f), head, head + Offset(0f, u * 7f), u * 0.4f, StrokeCap.Round)
            continue
        }
        val burst = (part - 0.25f) / 0.75f
        val reach = u * (11f + 6f * random.nextFloat()) * (1f - (1f - burst) * (1f - burst) * (1f - burst))
        val fade = (1f - burst).coerceIn(0f, 1f)
        drawCircle(Brush.radialGradient(listOf(color.copy(alpha = 0.25f * fade), Color.Transparent), centre, u * 18f), u * 18f, centre)
        for (ring in 1..2) {
            val rays = 11 * ring
            for (i in 0 until rays) {
                val a = 2 * PI * i / rays + k
                val way = Offset(cos(a).toFloat(), sin(a).toFloat())
                val end = centre + way * (reach * ring / 2f) + Offset(0f, u * 5f * burst * burst)
                drawLine(color.copy(alpha = 0.45f * fade), end - way * (u * 2.4f * (1 - burst)), end, u * 0.3f, StrokeCap.Round)
                drawCircle(Color.White.copy(alpha = fade), u * 0.42f, end)
            }
        }
    }
    val style = TextStyle(fontFamily = Mono, fontWeight = FontWeight.Bold, fontSize = (u * 15f).toSp(), letterSpacing = 1.sp)
    val measured = text.measure("$year", style)
    val at = Offset((size.width - measured.size.width) / 2f, base * 0.30f)
    val shine = 0.93f + 0.07f * sin(t * 1.6f)
    for (glow in listOf(3f, 1.5f)) for (dx in listOf(-glow, glow)) drawText(measured, WINDOW.copy(alpha = 0.22f * shine), at + Offset(dx * u * 0.35f, 0f))
    drawText(measured, Color(0xFFFFE9B8).copy(alpha = shine), at)
}
