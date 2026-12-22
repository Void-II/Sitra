package com.gnet.app.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/** Kept for compatibility with older references; brand color is now blue. */
val GNetOrange = Color(0xFF4458B5)

/** Navy hero-card gradient stops from the Figma design. */
val HeroNavyStart = Color(0xFF17285F)
val HeroNavyMid = Color(0xFF202D64)
val HeroNavyEnd = Color(0xFF3A4C91)
val HeroButtonContainer = Color(0xFFCFD8FF)
val HeroButtonContent = Color(0xFF17285F)
val SuccessGreen = Color(0xFF2E7D5B)

private val LightColors = lightColorScheme(
    primary = Color(0xFF4458B5),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCFD8FF),
    onPrimaryContainer = Color(0xFF17285F),
    secondary = Color(0xFF4B4D61),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDEE3FF),
    onSecondaryContainer = Color(0xFF191B26),
    tertiary = SuccessGreen,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFCDEEDD),
    onTertiaryContainer = Color(0xFF0B3D2A),
    error = Color(0xFFB3261E),
    onError = Color.White,
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF410E0B),
    background = Color(0xFFF9F9FF),
    onBackground = Color(0xFF191B26),
    surface = Color(0xFFFAF9FF),
    onSurface = Color(0xFF191B26),
    surfaceVariant = Color(0xFFEBEBF8),
    onSurfaceVariant = Color(0xFF4B4D61),
    outline = Color(0xFF77798F),
    outlineVariant = Color(0xFFC7C9D9),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFFAF9FF),
    surfaceContainer = Color(0xFFEBEBF8),
    surfaceContainerHigh = Color(0xFFEBEBF8),
    surfaceContainerHighest = Color(0xFFDEE3FF),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFB8C5FF),
    onPrimary = Color(0xFF17285F),
    primaryContainer = Color(0xFF2F407C),
    onPrimaryContainer = Color(0xFFDEE3FF),
    secondary = Color(0xFFC3C7DF),
    onSecondary = Color(0xFF25283D),
    secondaryContainer = Color(0xFF2F407C),
    onSecondaryContainer = Color(0xFFEDF0FF),
    tertiary = Color(0xFF7BD3AC),
    onTertiary = Color(0xFF0B3D2A),
    tertiaryContainer = Color(0xFF14532D),
    onTertiaryContainer = Color(0xFFCDEEDD),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF8C1D18),
    onErrorContainer = Color(0xFFF9DEDC),
    background = Color(0xFF121421),
    onBackground = Color(0xFFEDF0FF),
    surface = Color(0xFF202335),
    onSurface = Color(0xFFEDF0FF),
    surfaceVariant = Color(0xFF25283D),
    onSurfaceVariant = Color(0xFFC3C7DF),
    outline = Color(0xFF979CB7),
    outlineVariant = Color(0xFF3A3E55),
    surfaceContainerLowest = Color(0xFF121421),
    surfaceContainerLow = Color(0xFF202335),
    surfaceContainer = Color(0xFF25283D),
    surfaceContainerHigh = Color(0xFF25283D),
    surfaceContainerHighest = Color(0xFF2F407C),
)

private val GNetTypography = Typography(
    headlineLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 36.sp,
        lineHeight = 42.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 19.sp,
    ),
)

@Composable
fun GNetTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColors else LightColors,
        typography = GNetTypography,
        content = content,
    )
}
