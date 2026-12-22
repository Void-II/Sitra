package com.gnet.app.ui

import android.os.Build
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Color system, Hail-style (github.com/aistra0528/Hail Theme.kt):
 * complete static Material 3 light/dark schemes declared as constants,
 * generated from the indigo seed #4458B5 (Material Theme Builder tonal
 * palettes: primary/secondary/tertiary/error/neutral/neutralVariant,
 * every role assigned by tone). Material You dynamic color replaces the
 * static schemes when enabled in Settings on Android 12+; there is no
 * custom color derivation.
 *
 * Tonal palettes (tone -> hex), seed hue 229, tertiary hue 289:
 *   primary        10 #0F1B4D  20 #17285F  30 #2F407C
 *                  40 #4458B5  80 #B8C5FF  90 #CFD8FF
 *   secondary      10 #14161F  20 #292D3D  30 #3F445A
 *                  40 #565C76  80 #BEC3DA  90 #DCDFEF
 *   tertiary       10 #201023  20 #3E2244  30 #5B3663
 *                  40 #784983  80 #DEB0E8  90 #F1D4F7
 *   error          10 #410002  20 #690005  30 #93000A
 *                  40 #BA1A1A  80 #FFB4AB  90 #FFDAD6
 *   neutral         0 #000000   4 #07080D   6 #0B0D13  10 #131620
 *                  12 #181A25  17 #232634  20 #2A2D3C  22 #2F3242
 *                  24 #333747  87 #D4D8E8  90 #DDE0EE  92 #E3E6F2
 *                  94 #E9ECF6  95 #EDEFF8  96 #F0F2FA  98 #F7F8FD
 *                 100 #FFFFFF
 *   neutralVariant 30 #3F445A  50 #6E7491  60 #898FA9
 *                  80 #C0C4D8  90 #DEE1ED
 */

private val LightColors = lightColorScheme(
    primary = Color(0xFF4458B5),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFCFD8FF),
    onPrimaryContainer = Color(0xFF0F1B4D),
    inversePrimary = Color(0xFFB8C5FF),
    secondary = Color(0xFF565C76),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDCDFEF),
    onSecondaryContainer = Color(0xFF14161F),
    tertiary = Color(0xFF784983),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFF1D4F7),
    onTertiaryContainer = Color(0xFF201023),
    background = Color(0xFFF7F8FD),
    onBackground = Color(0xFF131620),
    surface = Color(0xFFF7F8FD),
    onSurface = Color(0xFF131620),
    surfaceVariant = Color(0xFFDEE1ED),
    onSurfaceVariant = Color(0xFF3F445A),
    surfaceTint = Color(0xFF4458B5),
    inverseSurface = Color(0xFF2A2D3C),
    inverseOnSurface = Color(0xFFEDEFF8),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    outline = Color(0xFF6E7491),
    outlineVariant = Color(0xFFC0C4D8),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFF7F8FD),
    surfaceDim = Color(0xFFD4D8E8),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF0F2FA),
    surfaceContainer = Color(0xFFE9ECF6),
    surfaceContainerHigh = Color(0xFFE3E6F2),
    surfaceContainerHighest = Color(0xFFDDE0EE),
    primaryFixed = Color(0xFFCFD8FF),
    primaryFixedDim = Color(0xFFB8C5FF),
    onPrimaryFixed = Color(0xFF0F1B4D),
    onPrimaryFixedVariant = Color(0xFF2F407C),
    secondaryFixed = Color(0xFFDCDFEF),
    secondaryFixedDim = Color(0xFFBEC3DA),
    onSecondaryFixed = Color(0xFF14161F),
    onSecondaryFixedVariant = Color(0xFF3F445A),
    tertiaryFixed = Color(0xFFF1D4F7),
    tertiaryFixedDim = Color(0xFFDEB0E8),
    onTertiaryFixed = Color(0xFF201023),
    onTertiaryFixedVariant = Color(0xFF5B3663),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFB8C5FF),
    onPrimary = Color(0xFF17285F),
    primaryContainer = Color(0xFF2F407C),
    onPrimaryContainer = Color(0xFFCFD8FF),
    inversePrimary = Color(0xFF4458B5),
    secondary = Color(0xFFBEC3DA),
    onSecondary = Color(0xFF292D3D),
    secondaryContainer = Color(0xFF3F445A),
    onSecondaryContainer = Color(0xFFDCDFEF),
    tertiary = Color(0xFFDEB0E8),
    onTertiary = Color(0xFF3E2244),
    tertiaryContainer = Color(0xFF5B3663),
    onTertiaryContainer = Color(0xFFF1D4F7),
    background = Color(0xFF0B0D13),
    onBackground = Color(0xFFDDE0EE),
    surface = Color(0xFF0B0D13),
    onSurface = Color(0xFFDDE0EE),
    surfaceVariant = Color(0xFF3F445A),
    onSurfaceVariant = Color(0xFFC0C4D8),
    surfaceTint = Color(0xFFB8C5FF),
    inverseSurface = Color(0xFFDDE0EE),
    inverseOnSurface = Color(0xFF2A2D3C),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF898FA9),
    outlineVariant = Color(0xFF3F445A),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF333747),
    surfaceDim = Color(0xFF0B0D13),
    surfaceContainerLowest = Color(0xFF07080D),
    surfaceContainerLow = Color(0xFF131620),
    surfaceContainer = Color(0xFF181A25),
    surfaceContainerHigh = Color(0xFF232634),
    surfaceContainerHighest = Color(0xFF2F3242),
    primaryFixed = Color(0xFFCFD8FF),
    primaryFixedDim = Color(0xFFB8C5FF),
    onPrimaryFixed = Color(0xFF0F1B4D),
    onPrimaryFixedVariant = Color(0xFF2F407C),
    secondaryFixed = Color(0xFFDCDFEF),
    secondaryFixedDim = Color(0xFFBEC3DA),
    onSecondaryFixed = Color(0xFF14161F),
    onSecondaryFixedVariant = Color(0xFF3F445A),
    tertiaryFixed = Color(0xFFF1D4F7),
    tertiaryFixedDim = Color(0xFFDEB0E8),
    onTertiaryFixed = Color(0xFF201023),
    onTertiaryFixedVariant = Color(0xFF5B3663),
)

/** B3 logo colors: dark loop-G, periwinkle arc, orange node. */
val LogoDark = Color(0xFF12162C)
val LogoPeriwinkle = Color(0xFF8CA5FF)
val LogoNodeOrange = Color(0xFFFF8A3D)

/** Semantic success green (connected state); tertiary is purple now. */
val SuccessGreen = Color(0xFF2E7D5B)

/** Bright success dot that stays readable on the navy hero in both themes. */
val SuccessOnHero = Color(0xFF7BD3AC)

/** Hero-card button pair: primary tone 90 container, tone 20 content. */
val HeroButtonContainer = Color(0xFFCFD8FF)
val HeroButtonContent = Color(0xFF17285F)

/** Amber warning pair (latency 300-999 ms, warning log rows). Light amber
 *  container with dark amber content reads correctly on light and dark
 *  surfaces alike, so it is not split per theme. */
val WarningContainer = Color(0xFFFDEBC8)
val WarningContent = Color(0xFF8A5A00)

/**
 * Hero gradient stops derived from the active scheme's
 * primary/primaryContainer, darkened toward black so the hero stays a
 * deep navy (or the dynamic-color equivalent) with light content in
 * both themes.
 */
fun heroGradient(colorScheme: ColorScheme): List<Color> = listOf(
    lerp(colorScheme.primary, Color.Black, 0.68f),
    lerp(
        lerp(colorScheme.primary, colorScheme.primaryContainer, 0.35f),
        Color.Black,
        0.55f,
    ),
    lerp(
        lerp(colorScheme.primary, colorScheme.primaryContainer, 0.60f),
        Color.Black,
        0.30f,
    ),
)

/** Hero gradient from a bare primary color (existing call sites). */
fun heroGradient(primary: Color): List<Color> = listOf(
    lerp(primary, Color.Black, 0.68f),
    lerp(primary, Color.Black, 0.52f),
    lerp(primary, Color.Black, 0.42f),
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

/** Every role lerped between the light and dark schemes, so the theme
 *  crossfade moves the whole palette (containers, inverse, fixed). */
private fun lerpScheme(light: ColorScheme, dark: ColorScheme, f: Float): ColorScheme =
    (if (f < 0.5f) light else dark).copy(
        primary = lerp(light.primary, dark.primary, f),
        onPrimary = lerp(light.onPrimary, dark.onPrimary, f),
        primaryContainer = lerp(light.primaryContainer, dark.primaryContainer, f),
        onPrimaryContainer = lerp(
            light.onPrimaryContainer, dark.onPrimaryContainer, f,
        ),
        inversePrimary = lerp(light.inversePrimary, dark.inversePrimary, f),
        secondary = lerp(light.secondary, dark.secondary, f),
        onSecondary = lerp(light.onSecondary, dark.onSecondary, f),
        secondaryContainer = lerp(
            light.secondaryContainer, dark.secondaryContainer, f,
        ),
        onSecondaryContainer = lerp(
            light.onSecondaryContainer, dark.onSecondaryContainer, f,
        ),
        tertiary = lerp(light.tertiary, dark.tertiary, f),
        onTertiary = lerp(light.onTertiary, dark.onTertiary, f),
        tertiaryContainer = lerp(
            light.tertiaryContainer, dark.tertiaryContainer, f,
        ),
        onTertiaryContainer = lerp(
            light.onTertiaryContainer, dark.onTertiaryContainer, f,
        ),
        background = lerp(light.background, dark.background, f),
        onBackground = lerp(light.onBackground, dark.onBackground, f),
        surface = lerp(light.surface, dark.surface, f),
        onSurface = lerp(light.onSurface, dark.onSurface, f),
        surfaceVariant = lerp(light.surfaceVariant, dark.surfaceVariant, f),
        onSurfaceVariant = lerp(
            light.onSurfaceVariant, dark.onSurfaceVariant, f,
        ),
        surfaceTint = lerp(light.surfaceTint, dark.surfaceTint, f),
        inverseSurface = lerp(light.inverseSurface, dark.inverseSurface, f),
        inverseOnSurface = lerp(
            light.inverseOnSurface, dark.inverseOnSurface, f,
        ),
        error = lerp(light.error, dark.error, f),
        onError = lerp(light.onError, dark.onError, f),
        errorContainer = lerp(light.errorContainer, dark.errorContainer, f),
        onErrorContainer = lerp(
            light.onErrorContainer, dark.onErrorContainer, f,
        ),
        outline = lerp(light.outline, dark.outline, f),
        outlineVariant = lerp(light.outlineVariant, dark.outlineVariant, f),
        scrim = lerp(light.scrim, dark.scrim, f),
        surfaceBright = lerp(light.surfaceBright, dark.surfaceBright, f),
        surfaceDim = lerp(light.surfaceDim, dark.surfaceDim, f),
        surfaceContainerLowest = lerp(
            light.surfaceContainerLowest, dark.surfaceContainerLowest, f,
        ),
        surfaceContainerLow = lerp(
            light.surfaceContainerLow, dark.surfaceContainerLow, f,
        ),
        surfaceContainer = lerp(
            light.surfaceContainer, dark.surfaceContainer, f,
        ),
        surfaceContainerHigh = lerp(
            light.surfaceContainerHigh, dark.surfaceContainerHigh, f,
        ),
        surfaceContainerHighest = lerp(
            light.surfaceContainerHighest, dark.surfaceContainerHighest, f,
        ),
        primaryFixed = lerp(light.primaryFixed, dark.primaryFixed, f),
        primaryFixedDim = lerp(light.primaryFixedDim, dark.primaryFixedDim, f),
        onPrimaryFixed = lerp(light.onPrimaryFixed, dark.onPrimaryFixed, f),
        onPrimaryFixedVariant = lerp(
            light.onPrimaryFixedVariant, dark.onPrimaryFixedVariant, f,
        ),
        secondaryFixed = lerp(light.secondaryFixed, dark.secondaryFixed, f),
        secondaryFixedDim = lerp(
            light.secondaryFixedDim, dark.secondaryFixedDim, f,
        ),
        onSecondaryFixed = lerp(
            light.onSecondaryFixed, dark.onSecondaryFixed, f,
        ),
        onSecondaryFixedVariant = lerp(
            light.onSecondaryFixedVariant, dark.onSecondaryFixedVariant, f,
        ),
        tertiaryFixed = lerp(light.tertiaryFixed, dark.tertiaryFixed, f),
        tertiaryFixedDim = lerp(
            light.tertiaryFixedDim, dark.tertiaryFixedDim, f,
        ),
        onTertiaryFixed = lerp(light.onTertiaryFixed, dark.onTertiaryFixed, f),
        onTertiaryFixedVariant = lerp(
            light.onTertiaryFixedVariant, dark.onTertiaryFixedVariant, f,
        ),
    )

@Composable
fun GNetTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    // Material You when enabled in Settings (settings.dynamicColor,
    // passed in by MainActivity) on Android 12+; static schemes otherwise.
    val useDynamic = dynamicColor && Build.VERSION.SDK_INT >= 31
    val context = LocalContext.current
    val lightScheme =
        if (useDynamic) dynamicLightColorScheme(context) else LightColors
    val darkScheme =
        if (useDynamic) dynamicDarkColorScheme(context) else DarkColors
    // Crossfade between the schemes by lerping every role.
    // (Crossfade{} would compose the content twice in separate slots and
    // reset remembered state such as the selected tab on theme change;
    // a color lerp keeps one composition and all of its state.)
    val progress by animateFloatAsState(
        targetValue = if (darkTheme) 1f else 0f,
        animationSpec = tween(durationMillis = 350),
        label = "themeCrossfade",
    )
    MaterialTheme(
        colorScheme = lerpScheme(lightScheme, darkScheme, progress),
        typography = GNetTypography,
        shapes = GNetShapes,
        content = content,
    )
}
