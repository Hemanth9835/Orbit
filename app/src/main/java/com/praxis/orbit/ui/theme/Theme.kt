package com.praxis.orbit.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

@Immutable
data class OrbitQuietPalette(
    val isDark: Boolean,
    val bg: Color,
    val card: Color,
    val soft: Color,
    val border: Color,
    val text: Color,
    val muted: Color,
    val accent: Color,
    val accentText: Color,
    val trust: Color,
    val trustSoft: Color,
    val danger: Color
)

val WarmPaperPalette = OrbitQuietPalette(
    isDark = false,
    bg = Color(0xFFF8F6F1),
    card = Color(0xFFFFFFFF),
    soft = Color(0xFFEFECE4),
    border = Color(0xFFE6E2D8),
    text = Color(0xFF1A1917),
    muted = Color(0xFF78746B),
    accent = Color(0xFF1A1917),
    accentText = Color(0xFFFFFFFF),
    trust = Color(0xFF1F6F4A),
    trustSoft = Color(0xFFEAF4EE),
    danger = Color(0xFFC83E3B)
)

val CalmInkPalette = OrbitQuietPalette(
    isDark = true,
    bg = Color(0xFF121316),
    card = Color(0xFF1A1C22),
    soft = Color(0xFF22252E),
    border = Color(0xFF2A2E38),
    text = Color(0xFFF2F0EB),
    muted = Color(0xFF8E929E),
    accent = Color(0xFFF2F0EB),
    accentText = Color(0xFF121316),
    trust = Color(0xFF4ADE80),
    trustSoft = Color(0x1F4ADE80),
    danger = Color(0xFFEF4444)
)

val LocalOrbitPalette = staticCompositionLocalOf { WarmPaperPalette }

private val OrbitLightColors = lightColorScheme(
    primary = Color(0xFF1F6F4A),
    onPrimary = Color.White,
    secondary = Color(0xFF1A1917),
    onSecondary = Color.White,
    background = Color(0xFFF8F6F1),
    surface = Color.White,
    surfaceVariant = Color(0xFFEFECE4),
    onBackground = Color(0xFF1A1917),
    onSurface = Color(0xFF1A1917),
    onSurfaceVariant = Color(0xFF78746B),
    outline = Color(0xFFE6E2D8),
    error = Color(0xFFC83E3B)
)

private val OrbitDarkColors = darkColorScheme(
    primary = Color(0xFF4ADE80),
    onPrimary = Color(0xFF0A2414),
    background = Color(0xFF121316),
    surface = Color(0xFF1A1C22),
    surfaceVariant = Color(0xFF22252E),
    onBackground = Color(0xFFF2F0EB),
    onSurface = Color(0xFFF2F0EB),
    onSurfaceVariant = Color(0xFF8E929E),
    outline = Color(0xFF2A2E38),
    error = Color(0xFFEF4444),
    onError = Color.White
)

/**
 * Quiet Paper Material 3 theme for Orbit.
 * Defaults to Warm Paper Light so Orbit feels like a calm, trustworthy personal sanctuary
 * instead of a dark neon demo.
 */
@Composable
fun OrbitTheme(
    darkTheme: Boolean = false,
    content: @Composable () -> Unit
) {
    val palette = if (darkTheme) CalmInkPalette else WarmPaperPalette
    val colorScheme = if (darkTheme) OrbitDarkColors else OrbitLightColors
    CompositionLocalProvider(LocalOrbitPalette provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content
        )
    }
}
