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
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs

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
    background = Color(0xFF0A0A0A),
    onBackground = Color(0xFFEDEDED),
    surface = Color(0xFF111111),
    onSurface = Color(0xFFEDEDED),
    surfaceVariant = Color(0xFF1C1C1C),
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
    surfaceDim = Color(0xFF0A0A0A),
    surfaceContainerLowest = Color(0xFF050505),
    surfaceContainerLow = Color(0xFF111111),
    surfaceContainer = Color(0xFF161616),
    surfaceContainerHigh = Color(0xFF1E1E1E),
    surfaceContainerHighest = Color(0xFF262626),
)

/**
 * One curated accent choice for Settings. [hex] is "#RRGGBB" and is
 * stored verbatim in `GNetSettings.accentSeed`; "" (Mono) means the
 * default monochrome scheme above.
 */
data class AccentPreset(val name: String, val hex: String)

/** Accent choices offered in Settings, in display order. */
val AccentPresets: List<AccentPreset> = listOf(
    AccentPreset("Blue", "#0060D1"),
    AccentPreset("Violet", "#7C3AED"),
    AccentPreset("Green", "#067647"),
    AccentPreset("Orange", "#B54708"),
    AccentPreset("Pink", "#C11574"),
    AccentPreset("Teal", "#0E7490"),
    AccentPreset("Red", "#B42318"),
    AccentPreset("Mono", ""),
)

/**
 * Parse a user/preset accent seed: "#RRGGBB", "RRGGBB", "#RGB", or
 * "#AARRGGBB" (alpha ignored, result opaque). Returns null for ""
 * (Mono) and for anything unparseable, so callers fall back to the
 * monochrome scheme. Also usable by Settings to validate custom hex.
 */
fun parseAccentSeed(hex: String): Color? {
    val s = hex.trim().removePrefix("#")
    if (s.isEmpty() || s.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) {
        return null
    }
    val rgb = when (s.length) {
        3 -> s.map { "$it$it" }.joinToString("")
        6 -> s
        8 -> s.substring(2)
        else -> return null
    }
    val value = rgb.toLongOrNull(16) ?: return null
    return Color(0xFF000000L or value)
}

// ── Accent scheme generation ─────────────────────────────────────────
// Tonal derivation in HSL (a lightweight stand-in for HCT tonal
// palettes): the seed keeps its hue, saturation is capped per role so
// nothing turns garish, and lightness is pinned to the role's tone.
// Surfaces stay the monochrome near-white/near-black base with only a
// few percent of seed mixed in, so the Geist look survives any accent.

private data class Hsl(
    val hue: Float,
    val saturation: Float,
    val lightness: Float,
)

private fun Color.toHsl(): Hsl {
    val max = maxOf(red, green, blue)
    val min = minOf(red, green, blue)
    val delta = max - min
    val lightness = (max + min) / 2f
    if (delta == 0f) return Hsl(0f, 0f, lightness)
    val saturation = if (lightness > 0.5f) {
        delta / (2f - max - min)
    } else {
        delta / (max + min)
    }
    val hue = when (max) {
        red -> 60f * (((green - blue) / delta) % 6f)
        green -> 60f * ((blue - red) / delta + 2f)
        else -> 60f * ((red - green) / delta + 4f)
    }
    return Hsl(
        (hue + 360f) % 360f,
        saturation.coerceIn(0f, 1f),
        lightness,
    )
}

private fun hslColor(hue: Float, saturation: Float, lightness: Float): Color {
    val h = ((hue % 360f) + 360f) % 360f
    val s = saturation.coerceIn(0f, 1f)
    val l = lightness.coerceIn(0f, 1f)
    val c = (1f - abs(2f * l - 1f)) * s
    val x = c * (1f - abs((h / 60f) % 2f - 1f))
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

/** Seed hue at a fixed [lightness] tone; saturation scaled then capped. */
private fun Hsl.tone(
    lightness: Float,
    saturationCap: Float,
    hueShift: Float = 0f,
    saturationScale: Float = 1f,
): Color = hslColor(
    hue + hueShift,
    minOf(saturation * saturationScale, saturationCap),
    lightness,
)

/** WCAG contrast ratio between two opaque colors (1.0..21.0). */
fun Color.contrastRatio(other: Color): Float {
    val a = luminance()
    val b = other.luminance()
    val hi = maxOf(a, b)
    val lo = minOf(a, b)
    return (hi + 0.05f) / (lo + 0.05f)
}

/**
 * [preferred] adjusted until it reads on [background] at at least
 * [minRatio] (WCAG AA for normal text by default): returned as-is
 * when it already passes, otherwise lerped toward black or white —
 * whichever endpoint contrasts more with [background] — by the
 * smallest amount that passes. The better of black/white always
 * reaches ~4.58 against any background, so the default 4.5 is
 * always attainable while keeping as much of the preferred hue as
 * the background allows. Scheme role pairs alone do not guarantee
 * this for every accent (e.g. a white/yellow seed), so text drawn
 * on accent-derived fills (Telegram bubbles, filled buttons) goes
 * through here.
 */
fun readableOn(
    background: Color,
    preferred: Color,
    minRatio: Float = 4.5f,
): Color {
    if (preferred.contrastRatio(background) >= minRatio) {
        return preferred
    }
    val end = if (
        Color.Black.contrastRatio(background) >=
        Color.White.contrastRatio(background)
    ) {
        Color.Black
    } else {
        Color.White
    }
    // Contrast grows monotonically along the lerp toward the better
    // endpoint, so binary-search the smallest passing fraction.
    var lo = 0f
    var hi = 1f
    repeat(24) {
        val mid = (lo + hi) / 2f
        if (lerp(preferred, end, mid).contrastRatio(background) >=
            minRatio
        ) {
            hi = mid
        } else {
            lo = mid
        }
    }
    return lerp(preferred, end, hi)
}

/** White content, unless the fill is luminous (e.g. a yellow seed),
 *  where the dark tone of the same hue reads better; either way the
 *  result is guaranteed AA-readable on the fill (the old luminance
 *  threshold alone left white text at ~2.7:1 on luminous fills). */
private fun onFill(fill: Color, darkTone: Color): Color {
    val preferred = if (
        Color.White.contrastRatio(fill) >=
        darkTone.contrastRatio(fill)
    ) {
        Color.White
    } else {
        darkTone
    }
    return readableOn(fill, preferred)
}

private fun accentLightScheme(seed: Color): ColorScheme {
    val hsl = seed.toHsl()
    // Keep the seed's own lightness inside a usable primary band, so
    // presets render as picked and pale/deep customs are normalized.
    val primary = hslColor(
        hsl.hue,
        minOf(hsl.saturation, 0.90f),
        hsl.lightness.coerceIn(0.26f, 0.46f),
    )
    val secondary = hsl.tone(0.40f, 0.35f, saturationScale = 0.35f)
    val tertiary = hsl.tone(0.40f, 0.55f, hueShift = 60f)
    return LightColors.copy(
        primary = primary,
        onPrimary = onFill(primary, hsl.tone(0.16f, 0.80f)),
        primaryContainer = hsl.tone(0.90f, 0.60f),
        onPrimaryContainer = hsl.tone(0.18f, 0.80f),
        inversePrimary = hsl.tone(0.80f, 0.70f),
        secondary = secondary,
        onSecondary = onFill(secondary, hsl.tone(0.16f, 0.35f)),
        secondaryContainer = hsl.tone(0.90f, 0.28f, saturationScale = 0.35f),
        onSecondaryContainer = hsl.tone(0.18f, 0.35f),
        tertiary = tertiary,
        onTertiary = onFill(tertiary, hsl.tone(0.16f, 0.55f, hueShift = 60f)),
        tertiaryContainer = hsl.tone(0.90f, 0.50f, hueShift = 60f),
        onTertiaryContainer = hsl.tone(0.18f, 0.60f, hueShift = 60f),
        background = lerp(LightColors.background, seed, 0.025f),
        onBackground = lerp(LightColors.onBackground, seed, 0.06f),
        surface = lerp(LightColors.surface, seed, 0.025f),
        onSurface = lerp(LightColors.onSurface, seed, 0.06f),
        surfaceVariant = lerp(LightColors.surfaceVariant, seed, 0.06f),
        onSurfaceVariant = lerp(LightColors.onSurfaceVariant, seed, 0.10f),
        surfaceTint = primary,
        inverseSurface = lerp(LightColors.inverseSurface, seed, 0.15f),
        inverseOnSurface = lerp(LightColors.inverseOnSurface, seed, 0.05f),
        outline = lerp(LightColors.outline, seed, 0.18f),
        outlineVariant = lerp(LightColors.outlineVariant, seed, 0.12f),
        surfaceBright = lerp(LightColors.surfaceBright, seed, 0.01f),
        surfaceDim = lerp(LightColors.surfaceDim, seed, 0.08f),
        surfaceContainerLowest = lerp(
            LightColors.surfaceContainerLowest, seed, 0.01f,
        ),
        surfaceContainerLow = lerp(LightColors.surfaceContainerLow, seed, 0.03f),
        surfaceContainer = lerp(LightColors.surfaceContainer, seed, 0.05f),
        surfaceContainerHigh = lerp(LightColors.surfaceContainerHigh, seed, 0.07f),
        surfaceContainerHighest = lerp(
            LightColors.surfaceContainerHighest, seed, 0.09f,
        ),
    )
}

private fun accentDarkScheme(seed: Color): ColorScheme {
    val hsl = seed.toHsl()
    val primary = hsl.tone(0.80f, 0.70f)
    val secondary = hsl.tone(0.80f, 0.30f, saturationScale = 0.35f)
    val tertiary = hsl.tone(0.80f, 0.50f, hueShift = 60f)
    return DarkColors.copy(
        primary = primary,
        onPrimary = hsl.tone(0.20f, 0.80f),
        primaryContainer = hsl.tone(0.30f, 0.70f),
        onPrimaryContainer = hsl.tone(0.90f, 0.60f),
        inversePrimary = hslColor(
            hsl.hue,
            minOf(hsl.saturation, 0.90f),
            hsl.lightness.coerceIn(0.26f, 0.46f),
        ),
        secondary = secondary,
        onSecondary = hsl.tone(0.20f, 0.35f),
        secondaryContainer = hsl.tone(0.30f, 0.28f, saturationScale = 0.35f),
        onSecondaryContainer = hsl.tone(0.90f, 0.28f, saturationScale = 0.35f),
        tertiary = tertiary,
        onTertiary = hsl.tone(0.20f, 0.55f, hueShift = 60f),
        tertiaryContainer = hsl.tone(0.30f, 0.50f, hueShift = 60f),
        onTertiaryContainer = hsl.tone(0.90f, 0.50f, hueShift = 60f),
        background = lerp(DarkColors.background, seed, 0.05f),
        onBackground = lerp(DarkColors.onBackground, seed, 0.05f),
        surface = lerp(DarkColors.surface, seed, 0.05f),
        onSurface = lerp(DarkColors.onSurface, seed, 0.05f),
        surfaceVariant = lerp(DarkColors.surfaceVariant, seed, 0.08f),
        onSurfaceVariant = lerp(DarkColors.onSurfaceVariant, seed, 0.10f),
        surfaceTint = primary,
        inverseSurface = lerp(DarkColors.inverseSurface, seed, 0.05f),
        inverseOnSurface = lerp(DarkColors.inverseOnSurface, seed, 0.10f),
        outline = lerp(DarkColors.outline, seed, 0.18f),
        outlineVariant = lerp(DarkColors.outlineVariant, seed, 0.12f),
        surfaceBright = lerp(DarkColors.surfaceBright, seed, 0.10f),
        surfaceDim = lerp(DarkColors.surfaceDim, seed, 0.05f),
        surfaceContainerLowest = lerp(
            DarkColors.surfaceContainerLowest, seed, 0.03f,
        ),
        surfaceContainerLow = lerp(DarkColors.surfaceContainerLow, seed, 0.06f),
        surfaceContainer = lerp(DarkColors.surfaceContainer, seed, 0.08f),
        surfaceContainerHigh = lerp(DarkColors.surfaceContainerHigh, seed, 0.09f),
        surfaceContainerHighest = lerp(
            DarkColors.surfaceContainerHighest, seed, 0.10f,
        ),
    )
}

/**
 * AMOLED surfaces for the dark scheme: pure black background/surface/
 * containers (incl. surfaceBright/surfaceDim), near-black variant,
 * dark-grey hairlines. Applied after dynamic/accent selection, so it
 * wins over both; content/container accent roles are untouched.
 */
private fun ColorScheme.withAmoledSurfaces(): ColorScheme = copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceVariant = Color(0xFF0A0A0A),
    outlineVariant = Color(0xFF262626),
    surfaceBright = Color.Black,
    surfaceDim = Color.Black,
    surfaceContainerLowest = Color.Black,
    surfaceContainerLow = Color.Black,
    surfaceContainer = Color.Black,
    surfaceContainerHigh = Color.Black,
    surfaceContainerHighest = Color.Black,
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

val GeistMono = FontFamily(Font(R.font.geist_mono))

private fun gnetTypography(persian: Boolean): Typography {
    // Geist carries no Arabic-script glyphs. In Persian the
    // platform default family (Roboto + system Naskh fallback)
    // renders fa text correctly instead of tofu/fallback mix.
    val family = if (persian) FontFamily.Default else Geist
    return Typography(
    displayLarge = TextStyle(
        fontFamily = family,
        fontWeight = FontWeight.Normal,
        fontSize = 44.sp,
        lineHeight = 50.sp,
    ),
    displayMedium = TextStyle(
        fontFamily = family,
        fontWeight = FontWeight.Normal,
        fontSize = 36.sp,
        lineHeight = 42.sp,
    ),
    displaySmall = TextStyle(
        fontFamily = family,
        fontWeight = FontWeight.Normal,
        fontSize = 32.sp,
        lineHeight = 38.sp,
    ),
    headlineLarge = TextStyle(
        fontFamily = family,
        fontWeight = FontWeight.Normal,
        fontSize = 36.sp,
        lineHeight = 42.sp,
    ),
    headlineMedium = TextStyle(
        fontFamily = family,
        fontWeight = FontWeight.SemiBold,
        fontSize = 28.sp,
        lineHeight = 34.sp,
    ),
    headlineSmall = TextStyle(
        fontFamily = family,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
    ),
    titleLarge = TextStyle(
        fontFamily = family,
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
    ),
    titleMedium = TextStyle(
        fontFamily = family,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp,
    ),
    titleSmall = TextStyle(
        fontFamily = family,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodyLarge = TextStyle(
        fontFamily = family,
        fontWeight = FontWeight.Normal,
        fontSize = 16.sp,
        lineHeight = 24.sp,
    ),
    bodyMedium = TextStyle(
        fontFamily = family,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    bodySmall = TextStyle(
        fontFamily = family,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
    ),
    labelLarge = TextStyle(
        fontFamily = family,
        fontWeight = FontWeight.SemiBold,
        fontSize = 14.sp,
        lineHeight = 20.sp,
    ),
    labelMedium = TextStyle(
        fontFamily = family,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.5.sp,
    ),
    labelSmall = TextStyle(
        fontFamily = family,
        fontWeight = FontWeight.Bold,
        fontSize = 11.sp,
        lineHeight = 16.sp,
        letterSpacing = 0.8.sp,
    ),
)
}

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

/**
 * App theme. Precedence: Material You dynamic color (when
 * [dynamicColor] is on, Android 12+) > [accentSeed] tonal scheme
 * (preset/custom "#RRGGBB"; "" or invalid = Mono) > monochrome
 * default. [amoled] then forces pure-black surfaces on the dark
 * scheme, whichever source produced it; light is unaffected.
 */
@Composable
fun GNetTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    amoled: Boolean = false,
    accentSeed: String = "",
    persian: Boolean = false,
    content: @Composable () -> Unit,
) {
    val useDynamic = dynamicColor && Build.VERSION.SDK_INT >= 31
    val context = LocalContext.current
    val seed = remember(accentSeed) { parseAccentSeed(accentSeed) }
    val accentLight = remember(seed) { seed?.let(::accentLightScheme) }
    val accentDark = remember(seed) { seed?.let(::accentDarkScheme) }
    val lightScheme = when {
        useDynamic -> dynamicLightColorScheme(context)
        accentLight != null -> accentLight
        else -> LightColors
    }
    // AMOLED is baked into the final dark scheme (not gated on
    // darkTheme) so the light<->dark crossfade below lerps into the
    // pure-black palette instead of snapping to it.
    val darkScheme = when {
        useDynamic -> dynamicDarkColorScheme(context)
        accentDark != null -> accentDark
        else -> DarkColors
    }.let { if (amoled) it.withAmoledSurfaces() else it }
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
        colorScheme = remember(lightScheme, darkScheme, progress) {
            lerpScheme(lightScheme, darkScheme, progress)
        },
        typography = remember(persian) { gnetTypography(persian) },
        shapes = GNetShapes,
        content = content,
    )
}
