package kr.leejimin.localaiagent.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private val Navy = Color(0xFF0A0F16)
private val Panel = Color(0xFF121A24)
private val PanelHigh = Color(0xFF182230)
private val Line = Color(0xFF243040)
private val Sky = Color(0xFF4CC2FF)
private val SkyDeep = Color(0xFF2A8FD0)
private val Ink = Color(0xFFE9EEF6)
private val Dim = Color(0xFF93A2B5)

val AgentColors = darkColorScheme(
    primary = Sky,
    onPrimary = Color(0xFF04121C),
    primaryContainer = SkyDeep,
    onPrimaryContainer = Color(0xFFF2F8FF),
    secondary = Color(0xFF9FD6A8),
    onSecondary = Color(0xFF06210C),
    background = Navy,
    onBackground = Ink,
    surface = Panel,
    onSurface = Ink,
    surfaceVariant = PanelHigh,
    onSurfaceVariant = Dim,
    outline = Line,
    error = Color(0xFFFF6B6B),
    onError = Color(0xFF2A0505),
)

val AgentTypography = Typography(
    titleLarge = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.Bold, fontSize = 22.sp),
    titleMedium = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 17.sp),
    bodyLarge = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
    labelSmall = TextStyle(fontSize = 11.sp, letterSpacing = 0.2.sp),
)

@Composable
fun AgentTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = AgentColors, typography = AgentTypography, content = content)
}
