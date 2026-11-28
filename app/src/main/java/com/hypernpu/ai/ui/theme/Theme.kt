package com.hypernpu.ai.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val ObsidianBg = Color(0xFF0B0F19)
val SurfaceDark = Color(0xFF131A2A)
val SurfaceCard = Color(0xFF1A2338)
val ElectricCyan = Color(0xFF00E5FF)
val NeonViolet = Color(0xFF7C4DFF)
val EmeraldOk = Color(0xFF00E676)
val AmberWarn = Color(0xFFFFB300)
val CoralAlert = Color(0xFFFF5252)

private val HyperNpuColorScheme = darkColorScheme(
    primary = ElectricCyan,
    onPrimary = Color(0xFF001F24),
    secondary = NeonViolet,
    onSecondary = Color.White,
    tertiary = EmeraldOk,
    background = ObsidianBg,
    onBackground = Color(0xFFE6EDF7),
    surface = SurfaceDark,
    onSurface = Color(0xFFE6EDF7),
    surfaceVariant = SurfaceCard,
    onSurfaceVariant = Color(0xFF9FB0CC),
    error = CoralAlert
)

@Composable
fun HyperNpuTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = HyperNpuColorScheme,
        content = content
    )
}
