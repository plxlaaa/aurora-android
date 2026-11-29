package com.aurora.mobile.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

// Aurora palette: dark terminal first, teal accent.
val Ink = Color(0xFF0E1116)
val Surface = Color(0xFF161B22)
val SurfaceHigh = Color(0xFF1D242E)
val Teal = Color(0xFF5EEAD4)
val TealDim = Color(0xFF2DD4BF)
val TextMain = Color(0xFFE6EDF3)
val TextDim = Color(0xFF8B949E)
val Danger = Color(0xFFF87171)
val Ok = Color(0xFF4ADE80)

private val DarkScheme = darkColorScheme(
    primary = Teal,
    onPrimary = Ink,
    secondary = TealDim,
    background = Ink,
    onBackground = TextMain,
    surface = Surface,
    onSurface = TextMain,
    surfaceVariant = SurfaceHigh,
    onSurfaceVariant = TextDim,
    error = Danger,
)

private val LightScheme = lightColorScheme(
    primary = TealDim,
    onPrimary = Color.White,
    secondary = Teal,
    background = Color(0xFFF6F8FA),
    onBackground = Color(0xFF1F2328),
    surface = Color.White,
    onSurface = Color(0xFF1F2328),
    surfaceVariant = Color(0xFFEAEFF2),
    onSurfaceVariant = Color(0xFF57606A),
    error = Color(0xFFCF222E),
)

/**
 * Aurora ships a fixed dark terminal theme: the teal-on-ink look is part of
 * the product identity, independent of the system light/dark setting.
 */
@Composable
fun AuroraTheme(dark: Boolean = true, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (dark) DarkScheme else LightScheme,
        content = content,
    )
}
