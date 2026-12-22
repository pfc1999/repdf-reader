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

@Composable
fun RepdfTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = RepdfColors, content = content)
}
