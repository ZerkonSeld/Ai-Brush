package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val LightColors = lightColorScheme(
    primary = InkCharcoal,
    onPrimary = PaperSurface,
    primaryContainer = PaperElevated,
    onPrimaryContainer = InkCharcoal,
    secondary = VermilionAccent,
    onSecondary = Color.White,
    secondaryContainer = VermilionSoft,
    onSecondaryContainer = VermilionAccent,
    tertiary = VerifiedGreen,
    onTertiary = Color.White,
    tertiaryContainer = VerifiedGreenSoft,
    onTertiaryContainer = VerifiedGreen,
    background = PaperBackground,
    onBackground = InkCharcoal,
    surface = PaperSurface,
    onSurface = InkCharcoal,
    surfaceVariant = PaperElevated,
    onSurfaceVariant = InkMuted,
    outline = InkBorder,
    error = VermilionAccent,
    errorContainer = VermilionSoft,
    onErrorContainer = VermilionAccent
)

private val DarkColors = darkColorScheme(
    primary = DarkStudioInk,
    onPrimary = DarkStudioBg,
    primaryContainer = DarkStudioElevated,
    onPrimaryContainer = DarkStudioInk,
    secondary = Color(0xFFE06452),
    onSecondary = DarkStudioBg,
    secondaryContainer = Color(0xFF42211C),
    onSecondaryContainer = Color(0xFFF7C7BF),
    tertiary = Color(0xFF66B38E),
    onTertiary = DarkStudioBg,
    tertiaryContainer = Color(0xFF1A362A),
    onTertiaryContainer = Color(0xFFBDE3D1),
    background = DarkStudioBg,
    onBackground = DarkStudioInk,
    surface = DarkStudioSurface,
    onSurface = DarkStudioInk,
    surfaceVariant = DarkStudioElevated,
    onSurfaceVariant = DarkStudioMuted,
    outline = DarkStudioBorder,
    error = Color(0xFFE06452),
    errorContainer = Color(0xFF42211C),
    onErrorContainer = Color(0xFFF7C7BF)
)

@Composable
fun AiBrushTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colors = if (darkTheme) DarkColors else LightColors
    MaterialTheme(
        colorScheme = colors,
        typography = AiBrushTypography,
        content = content
    )
}
