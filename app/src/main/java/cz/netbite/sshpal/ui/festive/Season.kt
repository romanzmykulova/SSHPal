package cz.netbite.sshpal.ui.festive

import android.animation.ValueAnimator
import android.app.Activity
import android.os.PowerManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalContext
import androidx.core.view.WindowCompat
import java.time.LocalDate

enum class Season { None, Christmas, NewYear }

enum class FestiveMode { Auto, Always, Off }

val LocalSeason = staticCompositionLocalOf { Season.None }

object Festive {
    /** Christmas from 20 December, New Year from 30 December to 6 January. */
    fun seasonOn(day: LocalDate): Season = when {
        day.monthValue == 12 && day.dayOfMonth in 20..29 -> Season.Christmas
        day.monthValue == 12 && day.dayOfMonth >= 30 -> Season.NewYear
        day.monthValue == 1 && day.dayOfMonth <= 6 -> Season.NewYear
        else -> Season.None
    }

    fun season(mode: FestiveMode, day: LocalDate): Season = when (mode) {
        FestiveMode.Off -> Season.None
        FestiveMode.Auto -> seasonOn(day)
        FestiveMode.Always -> seasonOn(day).takeIf { it != Season.None } ?: Season.Christmas
    }

    /** The year being welcomed. */
    fun newYear(day: LocalDate): Int = if (day.monthValue == 12) day.year + 1 else day.year
}

/**
 * Seconds since the scene appeared, read only while drawing. It stands still when the phone saves
 * power or its owner switched animations off.
 */
@Composable
fun sceneTime(still: Float = 7f): State<Float> {
    val context = LocalContext.current
    val moves = remember {
        ValueAnimator.areAnimatorsEnabled() && !context.getSystemService(PowerManager::class.java).isPowerSaveMode
    }
    if (!moves) return remember { mutableFloatStateOf(still) }
    return produceState(still) {
        val start = withFrameNanos { it }
        while (true) withFrameNanos { value = still + (it - start) / 1_000_000_000f }
    }
}

/** The scene is night in both themes, so the clock and battery over it have to be white. */
@Composable
fun NightStatusBar() {
    val window = (LocalContext.current as? Activity)?.window ?: return
    DisposableEffect(window) {
        val bars = WindowCompat.getInsetsController(window, window.decorView)
        val before = bars.isAppearanceLightStatusBars
        bars.isAppearanceLightStatusBars = false
        onDispose { bars.isAppearanceLightStatusBars = before }
    }
}
