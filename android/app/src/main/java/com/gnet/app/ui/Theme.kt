package com.gnet.app.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.ui.platform.LocalContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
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


/** Brand orange of the B3 logo node; default accent preset. */
val LogoNodeOrange = Color(0xFFFF8A3D)
val LogoPeriwinkle = Color(0xFF8CA5FF)
val LogoDark = Color(0xFF12162C)

/** Accent presets offered in Settings (name to ARGB). 0 = indigo. */
val AccentPresets: List<Pair<String, Long>> = listOf(
    "Indigo" to 0L,
    "Node orange" to 0xFFFF8A3DL,
    "Teal" to 0xFF0E9594L,
    "Green" to 0xFF2E7D5BL,
    "Violet" to 0xFF7C4DBDL,
    "Pink" to 0xFFC2187AL,
    "Red" to 0xFFB3261EL,
    "Amber" to 0xFFF59E0BL,
    "Sky" to 0xFF0288D1L,
)

/** HSL -> Color (h 0..360, s/l 0..1). */
fun hslColor(h: Float, s: Float, l: Float): Color {
    val c = (1f - abs(2f * l - 1f)) * s
    val x = c * (1f - abs(((h / 60f) % 2f) - 1f))
    val m = l - c / 2f
    val (r, g, b) = when {
        h < 60f -> Triple(c, x, 0f)
        h < 120f -> Triple(x, c, 0f)
        h < 180f -> Triple(0f, c, x)
        h < 240f -> Triple(0f, x, c)
        h < 300f -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    return Color(r + m, g + m, b + m)
}

/** Color -> (h 0..360, s 0..1, l 0..1). */
fun Color.toHsl(): Triple<Float, Float, Float> {
    val mx = max(red, max(green, blue))
    val mn = min(red, min(green, blue))
    val l = (mx + mn) / 2f
    if (mx == mn) return Triple(0f, 0f, l)
    val d = mx - mn
    val s = if (l > 0.5f) d / (2f - mx - mn) else d / (mx + mn)
    val h = when (mx) {
        red -> 60f * (((green - blue) / d) % 6f)
        green -> 60f * ((blue - red) / d + 2f)
        else -> 60f * ((red - green) / d + 4f)
    }
    return Triple((h + 360f) % 360f, s, l)
}

/**
 * Tonal scheme generated from an accent seed: hue kept, saturation
 * clamped, lightness set per role. Not full HCT, but every role is
 * derived from the seed so the whole UI (and hero) recolors.
 */
fun accentScheme(seed: Color, dark: Boolean): ColorScheme {
    val (h, rawS, _) = seed.toHsl()
    val s = rawS.coerceIn(0.35f, 0.85f)
    fun tone(lightness: Float, satScale: Float = 1f): Color =
        hslColor(h, (s * satScale).coerceIn(0f, 1f), lightness)
    return if (!dark) {
        LightColors.copy(
            primary = tone(0.42f),
            onPrimary = Color.White,
            primaryContainer = tone(0.90f, 0.9f),
            onPrimaryContainer = tone(0.16f),
            secondary = tone(0.42f, 0.35f),
            secondaryContainer = tone(0.90f, 0.45f),
            onSecondaryContainer = tone(0.16f, 0.4f),
            tertiary = tone(0.40f, 0.7f),
            tertiaryContainer = tone(0.90f, 0.6f),
            onTertiaryContainer = tone(0.15f, 0.7f),
            background = tone(0.985f, 0.35f),
            surface = tone(0.99f, 0.3f),
            surfaceVariant = tone(0.93f, 0.4f),
            onSurfaceVariant = tone(0.30f, 0.35f),
            outline = tone(0.50f, 0.3f),
            outlineVariant = tone(0.82f, 0.35f),
            surfaceContainerLow = tone(0.985f, 0.3f),
            surfaceContainer = tone(0.93f, 0.4f),
            surfaceContainerHigh = tone(0.93f, 0.4f),
            surfaceContainerHighest = tone(0.90f, 0.45f),
        )
    } else {
        DarkColors.copy(
            primary = tone(0.80f, 0.85f),
            onPrimary = tone(0.18f),
            primaryContainer = tone(0.32f, 0.8f),
            onPrimaryContainer = tone(0.92f, 0.7f),
            secondary = tone(0.80f, 0.35f),
            secondaryContainer = tone(0.30f, 0.45f),
            onSecondaryContainer = tone(0.92f, 0.4f),
            tertiary = tone(0.78f, 0.65f),
            tertiaryContainer = tone(0.28f, 0.6f),
            onTertiaryContainer = tone(0.90f, 0.6f),
            background = tone(0.09f, 0.4f),
            surface = tone(0.14f, 0.35f),
            surfaceVariant = tone(0.17f, 0.35f),
            onSurfaceVariant = tone(0.80f, 0.3f),
            outline = tone(0.65f, 0.3f),
            outlineVariant = tone(0.26f, 0.35f),
            surfaceContainerLowest = tone(0.09f, 0.4f),
            surfaceContainerLow = tone(0.14f, 0.35f),
            surfaceContainer = tone(0.17f, 0.35f),
            surfaceContainerHigh = tone(0.17f, 0.35f),
            surfaceContainerHighest = tone(0.30f, 0.45f),
        )
    }
}

/** Hero gradient stops derived from the active primary/accent. */
fun heroGradient(primary: Color): List<Color> {
    val (h, rawS, _) = primary.toHsl()
    val s = rawS.coerceIn(0.40f, 0.85f)
    return listOf(
        hslColor(h, s, 0.16f),
        hslColor(h, s, 0.20f),
        hslColor(h, s, 0.34f),
    )
}

@Composable
fun GNetTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    accentColor: Long = 0L,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val useDynamic = dynamicColor && Build.VERSION.SDK_INT >= 31
    val lightScheme = when {
        useDynamic -> dynamicLightColorScheme(context)
        accentColor != 0L -> accentScheme(Color(accentColor), dark = false)
        else -> LightColors
    }
    val darkScheme = when {
        useDynamic -> dynamicDarkColorScheme(context)
        accentColor != 0L -> accentScheme(Color(accentColor), dark = true)
        else -> DarkColors
    }
    // Crossfade between the schemes by lerping every role in use.
    // (Crossfade{} would compose the content twice in separate slots and
    // reset remembered state such as the selected tab on theme change;
    // a color lerp keeps one composition and all of its state.)
    val progress by animateFloatAsState(
        targetValue = if (darkTheme) 1f else 0f,
        animationSpec = tween(durationMillis = 350),
        label = "themeCrossfade",
    )
    val base = if (darkTheme) darkScheme else lightScheme
    val colors = base.copy(
        primary = lerp(lightScheme.primary, darkScheme.primary, progress),
        onPrimary = lerp(lightScheme.onPrimary, darkScheme.onPrimary, progress),
        primaryContainer = lerp(
            lightScheme.primaryContainer, darkScheme.primaryContainer, progress,
        ),
        onPrimaryContainer = lerp(
            lightScheme.onPrimaryContainer,
            darkScheme.onPrimaryContainer,
            progress,
        ),
        secondary = lerp(lightScheme.secondary, darkScheme.secondary, progress),
        onSecondary = lerp(
            lightScheme.onSecondary, darkScheme.onSecondary, progress,
        ),
        secondaryContainer = lerp(
            lightScheme.secondaryContainer,
            darkScheme.secondaryContainer,
            progress,
        ),
        onSecondaryContainer = lerp(
            lightScheme.onSecondaryContainer,
            darkScheme.onSecondaryContainer,
            progress,
        ),
        tertiary = lerp(lightScheme.tertiary, darkScheme.tertiary, progress),
        onTertiary = lerp(
            lightScheme.onTertiary, darkScheme.onTertiary, progress,
        ),
        tertiaryContainer = lerp(
            lightScheme.tertiaryContainer,
            darkScheme.tertiaryContainer,
            progress,
        ),
        onTertiaryContainer = lerp(
            lightScheme.onTertiaryContainer,
            darkScheme.onTertiaryContainer,
            progress,
        ),
        error = lerp(lightScheme.error, darkScheme.error, progress),
        onError = lerp(lightScheme.onError, darkScheme.onError, progress),
        errorContainer = lerp(
            lightScheme.errorContainer, darkScheme.errorContainer, progress,
        ),
        onErrorContainer = lerp(
            lightScheme.onErrorContainer,
            darkScheme.onErrorContainer,
            progress,
        ),
        background = lerp(
            lightScheme.background, darkScheme.background, progress,
        ),
        onBackground = lerp(
            lightScheme.onBackground, darkScheme.onBackground, progress,
        ),
        surface = lerp(lightScheme.surface, darkScheme.surface, progress),
        onSurface = lerp(lightScheme.onSurface, darkScheme.onSurface, progress),
        surfaceVariant = lerp(
            lightScheme.surfaceVariant, darkScheme.surfaceVariant, progress,
        ),
        onSurfaceVariant = lerp(
            lightScheme.onSurfaceVariant,
            darkScheme.onSurfaceVariant,
            progress,
        ),
        outline = lerp(lightScheme.outline, darkScheme.outline, progress),
        outlineVariant = lerp(
            lightScheme.outlineVariant, darkScheme.outlineVariant, progress,
        ),
        surfaceContainerLowest = lerp(
            lightScheme.surfaceContainerLowest,
            darkScheme.surfaceContainerLowest,
            progress,
        ),
        surfaceContainerLow = lerp(
            lightScheme.surfaceContainerLow,
            darkScheme.surfaceContainerLow,
            progress,
        ),
        surfaceContainer = lerp(
            lightScheme.surfaceContainer,
            darkScheme.surfaceContainer,
            progress,
        ),
        surfaceContainerHigh = lerp(
            lightScheme.surfaceContainerHigh,
            darkScheme.surfaceContainerHigh,
            progress,
        ),
        surfaceContainerHighest = lerp(
            lightScheme.surfaceContainerHighest,
            darkScheme.surfaceContainerHighest,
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
