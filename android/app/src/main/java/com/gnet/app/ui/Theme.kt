package com.gnet.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val GNetOrange = Color(0xFFFF7A1A)
private val OrangeDark = Color(0xFFB34E00)
private val OrangeContainer = Color(0xFFFFE3D1)
private val OnOrangeContainer = Color(0xFF3A1C00)

private val LightColors = lightColorScheme(
    primary = GNetOrange,
    onPrimary = Color.White,
    primaryContainer = OrangeContainer,
    onPrimaryContainer = OnOrangeContainer,
    secondary = Color(0xFF6B5B4F),
    tertiary = Color(0xFF2E7D5B),
    background = Color(0xFFFFF8F2),
    surface = Color(0xFFFFF8F2),
    surfaceVariant = Color(0xFFF3E6DA),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFFF9A4D),
    onPrimary = Color(0xFF2A1500),
    primaryContainer = Color(0xFF5C2E00),
    onPrimaryContainer = OrangeContainer,
    secondary = Color(0xFFD8C2B2),
    tertiary = Color(0xFF7BD3AC),
    background = Color(0xFF17110C),
    surface = Color(0xFF17110C),
    surfaceVariant = Color(0xFF2A211A),
)

@Composable
fun GNetTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) DarkColors else LightColors,
        content = content,
    )
}
