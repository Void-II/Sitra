package com.gnet.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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

/** Bright success dot that stays readable on the navy hero in both themes. */
val SuccessOnHero = Color(0xFF7BD3AC)

/** Amber warning pair (latency 300-999 ms, warning log rows). Light amber
 *  container with dark amber content reads correctly on light and dark
 *  surfaces alike, so it is not split per theme. */
val WarningContainer = Color(0xFFFDEBC8)
val WarningContent = Color(0xFF8A5A00)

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

/**
 * Full type scale matching the Figma frames: 36sp page titles
 * (headlineLarge), 28sp hero status (headlineMedium), 20/16sp card
 * titles, 14sp primary section labels (labelLarge), 12sp captions.
 * FontFamily.Default is Roboto on Android, as in the design.
 */
private val GNetTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 44.sp,
        lineHeight = 50.sp,
    ),
    displayMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 36.sp,
        lineHeight = 42.sp,
    ),
    displaySmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 32.sp,
        lineHeight = 38.sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 36.sp,
        lineHeight = 42.sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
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
    titleSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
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
        lineHeight = 16.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.5.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.Default,
        fontWeight = FontWeight.Bold,
        fontSize = 11.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.8.sp,
    ),
)

/** Figma radii: fields/chips 8-12, selectors 16, cards 24, hero/dialogs 28. */
private val GNetShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

@Composable
fun GNetTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit,
) {
    // Crossfade between the schemes by lerping every role in use.
    // (Crossfade{} would compose the content twice in separate slots and
    // reset remembered state such as the selected tab on theme change;
    // a color lerp keeps one composition and all of its state.)
    val progress by animateFloatAsState(
        targetValue = if (darkTheme) 1f else 0f,
        animationSpec = tween(durationMillis = 350),
        label = "themeCrossfade",
    )
    val base = if (darkTheme) DarkColors else LightColors
    val colors = base.copy(
        primary = lerp(LightColors.primary, DarkColors.primary, progress),
        onPrimary = lerp(LightColors.onPrimary, DarkColors.onPrimary, progress),
        primaryContainer = lerp(
            LightColors.primaryContainer, DarkColors.primaryContainer, progress,
        ),
        onPrimaryContainer = lerp(
            LightColors.onPrimaryContainer,
            DarkColors.onPrimaryContainer,
            progress,
        ),
        secondary = lerp(LightColors.secondary, DarkColors.secondary, progress),
        onSecondary = lerp(
            LightColors.onSecondary, DarkColors.onSecondary, progress,
        ),
        secondaryContainer = lerp(
            LightColors.secondaryContainer,
            DarkColors.secondaryContainer,
            progress,
        ),
        onSecondaryContainer = lerp(
            LightColors.onSecondaryContainer,
            DarkColors.onSecondaryContainer,
            progress,
        ),
        tertiary = lerp(LightColors.tertiary, DarkColors.tertiary, progress),
        onTertiary = lerp(
            LightColors.onTertiary, DarkColors.onTertiary, progress,
        ),
        tertiaryContainer = lerp(
            LightColors.tertiaryContainer,
            DarkColors.tertiaryContainer,
            progress,
        ),
        onTertiaryContainer = lerp(
            LightColors.onTertiaryContainer,
            DarkColors.onTertiaryContainer,
            progress,
        ),
        error = lerp(LightColors.error, DarkColors.error, progress),
        onError = lerp(LightColors.onError, DarkColors.onError, progress),
        errorContainer = lerp(
            LightColors.errorContainer, DarkColors.errorContainer, progress,
        ),
        onErrorContainer = lerp(
            LightColors.onErrorContainer,
            DarkColors.onErrorContainer,
            progress,
        ),
        background = lerp(
            LightColors.background, DarkColors.background, progress,
        ),
        onBackground = lerp(
            LightColors.onBackground, DarkColors.onBackground, progress,
        ),
        surface = lerp(LightColors.surface, DarkColors.surface, progress),
        onSurface = lerp(LightColors.onSurface, DarkColors.onSurface, progress),
        surfaceVariant = lerp(
            LightColors.surfaceVariant, DarkColors.surfaceVariant, progress,
        ),
        onSurfaceVariant = lerp(
            LightColors.onSurfaceVariant,
            DarkColors.onSurfaceVariant,
            progress,
        ),
        outline = lerp(LightColors.outline, DarkColors.outline, progress),
        outlineVariant = lerp(
            LightColors.outlineVariant, DarkColors.outlineVariant, progress,
        ),
        surfaceContainerLowest = lerp(
            LightColors.surfaceContainerLowest,
            DarkColors.surfaceContainerLowest,
            progress,
        ),
        surfaceContainerLow = lerp(
            LightColors.surfaceContainerLow,
            DarkColors.surfaceContainerLow,
            progress,
        ),
        surfaceContainer = lerp(
            LightColors.surfaceContainer,
            DarkColors.surfaceContainer,
            progress,
        ),
        surfaceContainerHigh = lerp(
            LightColors.surfaceContainerHigh,
            DarkColors.surfaceContainerHigh,
            progress,
        ),
        surfaceContainerHighest = lerp(
            LightColors.surfaceContainerHighest,
            DarkColors.surfaceContainerHighest,
            progress,
        ),
    )
    MaterialTheme(
        colorScheme = colors,
        typography = GNetTypography,
        shapes = GNetShapes,
        content = content,
    )
}
