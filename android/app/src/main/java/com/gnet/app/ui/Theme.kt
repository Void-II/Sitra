package com.gnet.app.ui

import android.os.Build
import com.gnet.app.R
import androidx.compose.ui.text.font.Font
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

/** Monochrome schemes: black and white, grey borders, blue for links. */

private val LightColors = lightColorScheme(
    primary = Color(0xFF171717),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFEDEDED),
    onPrimaryContainer = Color(0xFF171717),
    inversePrimary = Color(0xFFEDEDED),
    secondary = Color(0xFF525252),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFEDEDED),
    onSecondaryContainer = Color(0xFF171717),
    tertiary = Color(0xFF0060D1),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFE3F0FF),
    onTertiaryContainer = Color(0xFF00316B),
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF171717),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF171717),
    surfaceVariant = Color(0xFFF5F5F5),
    onSurfaceVariant = Color(0xFF5E5E5E),
    surfaceTint = Color(0xFF171717),
    inverseSurface = Color(0xFF171717),
    inverseOnSurface = Color(0xFFFAFAFA),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    outline = Color(0xFF8F8F8F),
    outlineVariant = Color(0xFFE5E5E5),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFEBEBEB),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFAFAFA),
    surfaceContainer = Color(0xFFF5F5F5),
    surfaceContainerHigh = Color(0xFFF0F0F0),
    surfaceContainerHighest = Color(0xFFEBEBEB),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFEDEDED),
    onPrimary = Color(0xFF0A0A0A),
    primaryContainer = Color(0xFF262626),
    onPrimaryContainer = Color(0xFFEDEDED),
    inversePrimary = Color(0xFF171717),
    secondary = Color(0xFFA1A1A1),
    onSecondary = Color(0xFF0A0A0A),
    secondaryContainer = Color(0xFF262626),
    onSecondaryContainer = Color(0xFFEDEDED),
    tertiary = Color(0xFF52A8FF),
    onTertiary = Color(0xFF00254D),
    tertiaryContainer = Color(0xFF0A3566),
    onTertiaryContainer = Color(0xFFD6E9FF),
    background = Color(0xFF000000),
    onBackground = Color(0xFFEDEDED),
    surface = Color(0xFF000000),
    onSurface = Color(0xFFEDEDED),
    surfaceVariant = Color(0xFF141414),
    onSurfaceVariant = Color(0xFFA1A1A1),
    surfaceTint = Color(0xFFEDEDED),
    inverseSurface = Color(0xFFEDEDED),
    inverseOnSurface = Color(0xFF171717),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF707070),
    outlineVariant = Color(0xFF2E2E2E),
    scrim = Color(0xFF000000),
    surfaceBright = Color(0xFF262626),
    surfaceDim = Color(0xFF000000),
    surfaceContainerLowest = Color(0xFF000000),
    surfaceContainerLow = Color(0xFF0A0A0A),
    surfaceContainer = Color(0xFF141414),
    surfaceContainerHigh = Color(0xFF1C1C1C),
    surfaceContainerHighest = Color(0xFF242424),
)

/** Shield+G logo colors: dark purple tile, blue gradient mark. */
val LogoDark = Color(0xFF150830)
val LogoBlue = Color(0xFF1E63C8)

/** Semantic success green (connected state); tertiary is purple now. */
val SuccessGreen = Color(0xFF157F5B)

/** Bright success dot that stays readable on the navy hero in both themes. */
val SuccessOnHero = Color(0xFF7BD3AC)

/** Hero-card button pair: primary tone 90 container, tone 20 content. */
val HeroButtonContainer = Color(0xFFEDEDED)
val HeroButtonContent = Color(0xFF0A0A0A)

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
private val Geist = FontFamily(
    Font(R.font.geist_regular, FontWeight.Normal),
    Font(R.font.geist_medium, FontWeight.Medium),
    Font(R.font.geist_semibold, FontWeight.SemiBold),
)

private val GNetTypography = Typography(
    displayLarge = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Normal,
        fontSize = 44.sp,
        lineHeight = 50.sp,
    ),
    displayMedium = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Normal,
        fontSize = 36.sp,
        lineHeight = 42.sp,
    ),
    displaySmall = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Normal,
        fontSize = 32.sp,
        lineHeight = 38.sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Normal,
        fontSize = 36.sp,
        lineHeight = 42.sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.SemiBold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.5.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = Geist,
        fontWeight = FontWeight.Bold,
        fontSize = 11.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.8.sp,
    ),
)

/** Figma radii: fields/chips 8-12, selectors 16, cards 24, hero/dialogs 28. */
private val GNetShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(8.dp),
    large = RoundedCornerShape(12.dp),
    extraLarge = RoundedCornerShape(12.dp),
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
