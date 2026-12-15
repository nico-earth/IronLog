package app.ironlog.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import app.ironlog.domain.model.ThemeMode

// Dark theme first, one accent colour (SPEC §7). Dynamic colour is off on purpose.
val Accent = Color(0xFFFF8A3D)
val Success = Color(0xFF4CC38A)

private val DarkColors = darkColorScheme(
    primary = Accent,
    onPrimary = Color(0xFF1A0E05),
    primaryContainer = Color(0xFF4A2A12),
    onPrimaryContainer = Color(0xFFFFDBC7),
    secondary = Color(0xFF9DB0C4),
    onSecondary = Color(0xFF0F1A24),
    secondaryContainer = Color(0xFF26323E),
    onSecondaryContainer = Color(0xFFD6E3F0),
    tertiary = Success,
    onTertiary = Color(0xFF00210F),
    tertiaryContainer = Color(0xFF15402B),
    onTertiaryContainer = Color(0xFFB8F0D2),
    background = Color(0xFF101214),
    onBackground = Color(0xFFE6E8EA),
    surface = Color(0xFF101214),
    onSurface = Color(0xFFE6E8EA),
    surfaceVariant = Color(0xFF22262A),
    onSurfaceVariant = Color(0xFFB4BAC0),
    surfaceContainerLowest = Color(0xFF0B0D0E),
    surfaceContainerLow = Color(0xFF16191B),
    surfaceContainer = Color(0xFF1A1D20),
    surfaceContainerHigh = Color(0xFF212528),
    surfaceContainerHighest = Color(0xFF2A2E32),
    outline = Color(0xFF4A5056),
    outlineVariant = Color(0xFF30353A),
    error = Color(0xFFFF6B6B),
    // Snackbars: light card with the accent action, readable on the dark UI.
    inverseSurface = Color(0xFFE6E8EA),
    inverseOnSurface = Color(0xFF1A1D20),
    inversePrimary = Color(0xFFB8530F),
)

private val LightColors = lightColorScheme(
    primary = Color(0xFFB8530F),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFFDBC7),
    onPrimaryContainer = Color(0xFF331200),
    tertiary = Color(0xFF1E7A50),
    tertiaryContainer = Color(0xFFB8F0D2),
    onTertiaryContainer = Color(0xFF00210F),
)

/** Large tabular numerals for weights, reps and timers (NFR-5: ≥ 20sp in the logger). */
val NumberStyle = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum")
val BigNumberStyle = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum")

@Composable
fun IronLogTheme(themeMode: ThemeMode = ThemeMode.DARK, content: @Composable () -> Unit) {
    val dark = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    // The app theme can differ from the system theme, so set the status/nav bar icon colour ourselves.
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    MaterialTheme(
        colorScheme = if (dark) DarkColors else LightColors,
        typography = Typography(),
        content = content,
    )
}
