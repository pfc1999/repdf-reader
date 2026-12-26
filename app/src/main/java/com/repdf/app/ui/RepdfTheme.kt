package com.repdf.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val RepdfColors = lightColorScheme(
    primary = Color(0xFF6B4E2E),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFF1DFC7),
    onPrimaryContainer = Color(0xFF2A1B0A),
    secondary = Color(0xFF7A6549),
    onSecondary = Color.White,
    background = Color(0xFFF7F2E7),
    onBackground = Color(0xFF2B2721),
    surface = Color(0xFFFDF9F1),
    onSurface = Color(0xFF2B2721),
    surfaceVariant = Color(0xFFEDE4D3),
    onSurfaceVariant = Color(0xFF5B5245),
    outline = Color(0xFF8A7C68),
)

/** Pure white surfaces, black ink and neutral outlines; no warm tinted paper. */
private val EInkColors = lightColorScheme(
    primary = Color.Black,
    onPrimary = Color.White,
    primaryContainer = Color.White,
    onPrimaryContainer = Color.Black,
    inversePrimary = Color.Black,
    secondary = Color.Black,
    onSecondary = Color.White,
    secondaryContainer = Color.White,
    onSecondaryContainer = Color.Black,
    tertiary = Color.Black,
    onTertiary = Color.White,
    tertiaryContainer = Color.White,
    onTertiaryContainer = Color.Black,
    background = Color.White,
    onBackground = Color.Black,
    surface = Color.White,
    onSurface = Color.Black,
    surfaceVariant = Color.White,
    onSurfaceVariant = Color.Black,
    surfaceTint = Color.White,
    inverseSurface = Color.Black,
    inverseOnSurface = Color.White,
    error = Color.Black,
    onError = Color.White,
    errorContainer = Color.White,
    onErrorContainer = Color.Black,
    outline = Color(0xFF444444),
    outlineVariant = Color(0xFF8A8A8A),
    scrim = Color.Black,
    surfaceBright = Color.White,
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color.White,
    surfaceContainerHighest = Color.White,
    surfaceContainerLow = Color.White,
    surfaceContainerLowest = Color.White,
    surfaceDim = Color.White,
)

@Composable
fun RepdfTheme(eInkMode: Boolean = false, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (eInkMode) EInkColors else RepdfColors,
        content = content,
    )
}
