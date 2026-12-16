package app.dayshift.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object DSColors {
    val Bg = Color(0xFF0F1117)
    val Card = Color(0xFF171B26)
    val CardElevated = Color(0xFF212738)
    val Border = Color(0xFF2A3146)
    val Text = Color(0xFFF3F5FA)
    val Muted = Color(0xFF9BA4BC)
    val Accent = Color(0xFF818CF8)
    val Sleep = Color(0xFFA78BFA)
    val SleepBg = Color(0xFF1D1830)
    val Amber = Color(0xFFFBBF24)
    val Green = Color(0xFF34D399)
    val Red = Color(0xFFF87171)
}

private val DarkScheme = darkColorScheme(
    primary = DSColors.Accent,
    onPrimary = Color(0xFF0F1117),
    secondary = DSColors.Sleep,
    onSecondary = Color(0xFF0F1117),
    tertiary = DSColors.Amber,
    background = DSColors.Bg,
    onBackground = DSColors.Text,
    surface = DSColors.Card,
    onSurface = DSColors.Text,
    surfaceVariant = DSColors.CardElevated,
    onSurfaceVariant = DSColors.Muted,
    outline = DSColors.Border,
    error = DSColors.Red,
)

@Composable
fun DayShiftTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkScheme,
        content = content,
    )
}
