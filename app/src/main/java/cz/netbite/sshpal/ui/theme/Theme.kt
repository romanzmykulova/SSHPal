package cz.netbite.sshpal.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cz.netbite.sshpal.R
import cz.netbite.sshpal.ui.festive.LocalSeason
import cz.netbite.sshpal.ui.festive.Season

/** Colours with a meaning. The accent is blue so that green, amber and red only ever speak about health. */
@Immutable
data class StatusColors(val fine: Color, val warn: Color, val bad: Color, val quiet: Color)

private val DarkStatus = StatusColors(Color(0xFF6CC38F), Color(0xFFF0B95B), Color(0xFFFF8A80), Color(0xFF7C8796))
private val LightStatus = StatusColors(Color(0xFF1F7A48), Color(0xFF8F5A00), Color(0xFFB3261E), Color(0xFF66707E))

private val LocalStatus = staticCompositionLocalOf { DarkStatus }

val MaterialTheme.status: StatusColors
    @Composable @ReadOnlyComposable get() = LocalStatus.current

private val DarkColors = darkColorScheme(
    primary = Color(0xFF8FBEF7),
    onPrimary = Color(0xFF07203F),
    primaryContainer = Color(0xFF1D3553),
    onPrimaryContainer = Color(0xFFD5E6FD),
    secondary = Color(0xFFB3BFCE),
    onSecondary = Color(0xFF1B2430),
    secondaryContainer = Color(0xFF26303D),
    onSecondaryContainer = Color(0xFFDCE4EE),
    background = Color(0xFF0B0E13),
    onBackground = Color(0xFFE3E8EF),
    surface = Color(0xFF0B0E13),
    onSurface = Color(0xFFE3E8EF),
    surfaceVariant = Color(0xFF1B212B),
    onSurfaceVariant = Color(0xFFA3AEBC),
    surfaceContainerLowest = Color(0xFF080A0E),
    surfaceContainerLow = Color(0xFF11161D),
    surfaceContainer = Color(0xFF151A22),
    surfaceContainerHigh = Color(0xFF1B212B),
    surfaceContainerHighest = Color(0xFF232B37),
    outline = Color(0xFF5B6675),
    outlineVariant = Color(0xFF262E3A),
    error = Color(0xFFFF8A80),
    onError = Color(0xFF45090A),
    errorContainer = Color(0xFF4A1B1C),
    onErrorContainer = Color(0xFFFFDAD6),
    inverseSurface = Color(0xFFDCE4EE),
    inverseOnSurface = Color(0xFF1B2430),
    inversePrimary = Color(0xFF1F5FAE),
)

/** Pine woods at night with candlelight; green, amber and red still belong to health alone. */
private val DarkFestive = DarkColors.copy(
    primary = Color(0xFFF4E3BC), onPrimary = Color(0xFF33270A), primaryContainer = Color(0xFF274A3D), onPrimaryContainer = Color(0xFFFBF1DA),
    background = Color(0xFF08120F), surface = Color(0xFF08120F), surfaceVariant = Color(0xFF172822),
    surfaceContainerLowest = Color(0xFF050C0A), surfaceContainerLow = Color(0xFF0D1A16), surfaceContainer = Color(0xFF11211B),
    surfaceContainerHigh = Color(0xFF182B24), surfaceContainerHighest = Color(0xFF21372F), outline = Color(0xFF5E7569), outlineVariant = Color(0xFF20352D),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFF1F5FAE),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD8E7FB),
    onPrimaryContainer = Color(0xFF0C2F5C),
    secondary = Color(0xFF4C5A6B),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE1E8F0),
    onSecondaryContainer = Color(0xFF1C2733),
    background = Color(0xFFF5F7FA),
    onBackground = Color(0xFF151B23),
    surface = Color(0xFFF5F7FA),
    onSurface = Color(0xFF151B23),
    surfaceVariant = Color(0xFFE4E9F0),
    onSurfaceVariant = Color(0xFF4F5B69),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFFFFFFF),
    surfaceContainerHigh = Color(0xFFEDF1F6),
    surfaceContainerHighest = Color(0xFFE4E9F0),
    outline = Color(0xFF7B8795),
    outlineVariant = Color(0xFFD5DCE5),
    error = Color(0xFFB3261E),
    onError = Color.White,
    errorContainer = Color(0xFFFBE1DE),
    onErrorContainer = Color(0xFF5C120E),
    inverseSurface = Color(0xFF26303D),
    inverseOnSurface = Color(0xFFE3E8EF),
    inversePrimary = Color(0xFF8FBEF7),
)

private val LightFestive = LightColors.copy(
    primary = Color(0xFF1E5E49), primaryContainer = Color(0xFFD3E9DF), onPrimaryContainer = Color(0xFF0B3527),
    background = Color(0xFFEFF5FA), surface = Color(0xFFEFF5FA), surfaceContainerHigh = Color(0xFFE6EFF5), surfaceContainerHighest = Color(0xFFDCE8F0),
)

val Mono = FontFamily(Font(R.font.jetbrains_mono_nl))

private val Type = Typography().run {
    copy(
        titleLarge = titleLarge.copy(fontWeight = FontWeight.SemiBold, fontSize = 20.sp),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold),
        bodyMedium = bodyMedium.copy(letterSpacing = 0.1.sp),
    )
}

/** Small menus and messages have the corners of everything else. */
private val Corners = Shapes(extraSmall = RoundedCornerShape(12.dp))

/** Addresses, numbers and commands: whatever a person would compare character by character. */
val MonoSmall = TextStyle(fontFamily = Mono, fontSize = 12.sp, lineHeight = 17.sp)
val MonoBody = TextStyle(fontFamily = Mono, fontSize = 14.sp, lineHeight = 20.sp)

@Composable
fun SshPalTheme(season: Season = Season.None, darkTheme: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalStatus provides if (darkTheme) DarkStatus else LightStatus, LocalSeason provides season) {
        val festive = season != Season.None
        val colors = if (darkTheme) (if (festive) DarkFestive else DarkColors) else (if (festive) LightFestive else LightColors)
        MaterialTheme(colors, Corners, Type, content)
    }
}
