package com.gnet.app.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gnet.app.data.GNetSettings
import com.gnet.app.data.QuotaStore
import com.gnet.app.data.SiteStats
import kotlinx.coroutines.delay

val CardShape = RoundedCornerShape(8.dp)
val PillShape = RoundedCornerShape(6.dp)

/**
 * Info icon button: explanatory text lives behind this instead of
 * inline. Tap opens an AlertDialog with [title] + [text] and Close.
 * Place at the right side of a row, before its switch/selector/control.
 */
@Composable
fun InfoButton(title: String, text: String) {
    var open by remember { mutableStateOf(false) }
    IconButton(onClick = { open = true }, modifier = Modifier.size(32.dp)) {
        Icon(
            Icons.Outlined.Info,
            contentDescription = "About $title",
            modifier = Modifier.size(18.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(title) },
            text = { Text(text) },
            confirmButton = {
                TextButton(onClick = { open = false }) { Text("Close") }
            },
        )
    }
}

/** Selected marker: check icon in a small filled circle (~18dp). */
@Composable
fun SelectedMark() {
    Box(
        Modifier.size(18.dp).clip(CircleShape)
            .background(MaterialTheme.colorScheme.primary),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Outlined.Check,
            contentDescription = "Selected",
            modifier = Modifier.size(12.dp),
            tint = MaterialTheme.colorScheme.onPrimary,
        )
    }
}

/**
 * One-shot appear animation for list rows and result chips: fade +
 * slight rise/scale, optionally staggered by [delayMillis] (callers cap
 * it). Runs once when the item first composes; already-shown items do
 * not re-animate on recomposition.
 */
@Composable
fun AnimatedAppear(
    modifier: Modifier = Modifier,
    delayMillis: Int = 0,
    content: @Composable () -> Unit,
) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { shown = true }
    AnimatedVisibility(
        visible = shown,
        modifier = modifier,
        enter = fadeIn(tween(durationMillis = 260, delayMillis = delayMillis)) +
            slideInVertically(
                animationSpec = tween(
                    durationMillis = 260,
                    delayMillis = delayMillis,
                ),
                initialOffsetY = { it / 5 },
            ) +
            scaleIn(
                animationSpec = tween(
                    durationMillis = 260,
                    delayMillis = delayMillis,
                ),
                initialScale = 0.97f,
            ),
        exit = fadeOut(tween(durationMillis = 150)) +
            scaleOut(tween(durationMillis = 150), targetScale = 0.97f),
    ) {
        content()
    }
}

/**
 * Press-scale for primary buttons: returns the interaction source to
 * pass to the button plus a scale modifier (0.96 while pressed,
 * springing back on release).
 */
@Composable
fun rememberPressScale(): Pair<MutableInteractionSource, Modifier> {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.96f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "pressScale",
    )
    return interactionSource to Modifier.scale(scale)
}


/**
 * Shield+G logo drawn on Canvas, matching logo.svg: two stroke paths
 * (shield diagonal connected to the G bar, low tail) in a blue ->
 * dark-blue diagonal gradient on a dark purple rounded tile.
 * [onDarkTile] draws the tile behind it (launcher look); otherwise
 * transparent. [loopColor] kept for call-site compatibility; when
 * non-null it overrides the gradient with a flat color.
 */
@Composable
fun GNetLogo(
    modifier: Modifier = Modifier,
    onDarkTile: Boolean = true,
    loopColor: Color? = null,
) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val u = minOf(w, h)
        // Map SVG 512-space (with its translate/scale) into the canvas.
        fun px(x: Float): Float = (256f + 0.8f * (x - 256f)) / 512f * w
        fun py(y: Float): Float = (258f + 0.8f * (y - 306f)) / 512f * h
        if (onDarkTile) {
            drawRoundRect(
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color(0xFF27104A),
                        Color(0xFF150830),
                        Color(0xFF0C0518),
                    ),
                    start = Offset(0f, 0f),
                    end = Offset(w, h),
                ),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(
                    u * 0.22f, u * 0.22f,
                ),
                size = Size(w, h),
            )
            // Violet glow, upper left.
            drawRoundRect(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color(0x387C3AED),
                        Color(0x147C3AED),
                        Color(0x007C3AED),
                    ),
                    center = Offset(w * 0.32f, h * 0.18f),
                    radius = u * 0.82f,
                ),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(
                    u * 0.22f, u * 0.22f,
                ),
                size = Size(w, h),
            )
        }
        val shield = Path().apply {
            moveTo(px(372f), py(196f))
            lineTo(px(372f), py(158f))
            lineTo(px(256f), py(104f))
            lineTo(px(140f), py(158f))
            lineTo(px(140f), py(268f))
            cubicTo(
                px(140f), py(348f), px(182f), py(408f),
                px(248f), py(438f),
            )
            cubicTo(
                px(262f), py(444f), px(276f), py(440f),
                px(288f), py(426f),
            )
            lineTo(px(368f), py(296f))
        }
        val gBar = Path().apply {
            moveTo(px(262f), py(282f))
            lineTo(px(372f), py(282f))
            lineTo(px(372f), py(412f))
            cubicTo(
                px(372f), py(486f), px(318f), py(532f),
                px(248f), py(532f),
            )
            cubicTo(
                px(200f), py(532f), px(164f), py(510f),
                px(140f), py(472f),
            )
        }
        val style = Stroke(
            width = u * 40f * 0.8f / 512f,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        )
        if (loopColor != null) {
            drawPath(shield, loopColor, style = style)
            drawPath(gBar, loopColor, style = style)
        } else {
            val brush = Brush.linearGradient(
                colorStops = arrayOf(
                    0f to Color(0xFF2E9BD6),
                    0.45f to Color(0xFF1E63C8),
                    1f to Color(0xFF123A8F),
                ),
                start = Offset(px(150f), py(80f)),
                end = Offset(px(380f), py(560f)),
            )
            drawPath(shield, brush, style = style)
            drawPath(gBar, brush, style = style)
        }
    }
}

/**
 * Collapsible accordion section (Mahdi's v0.7 frames): pill header
 * with title + chevron, animated expand/collapse. State is owned by
 * the caller so it survives recomposition in-session.
 */
@Composable
fun Accordion(
    title: String,
    expanded: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Column(modifier.fillMaxWidth()) {
        Surface(
            shape = CardShape,
            color = MaterialTheme.colorScheme.surface,
            border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth().clip(CardShape)
                .clickable(role = Role.Button) { onToggle() },
        ) {
            Row(
                Modifier.padding(horizontal = 18.dp, vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val rotation by animateFloatAsState(
                    targetValue = if (expanded) 180f else 0f,
                    animationSpec = tween(durationMillis = 250),
                    label = "accordionChevron",
                )
                Icon(
                    Icons.Outlined.KeyboardArrowDown,
                    contentDescription = if (expanded) {
                        "Collapse $title"
                    } else {
                        "Expand $title"
                    },
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.graphicsLayer {
                        rotationZ = rotation
                    },
                )
            }
        }
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(durationMillis = 250)) +
                expandVertically(tween(durationMillis = 280)),
            exit = fadeOut(tween(durationMillis = 180)) +
                shrinkVertically(tween(durationMillis = 220)),
        ) {
            Column(
                Modifier.padding(top = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                content()
            }
        }
    }
}

/** Big page title; [subtitle] is explanatory, so it sits behind an
 *  [InfoButton] at the right instead of rendering inline. */
@Composable
fun PageHeader(title: String, subtitle: String) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.headlineSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (subtitle.isNotBlank()) InfoButton(title, subtitle)
    }
}

/**
 * Utility sub-page header, same pattern as the Cloudflare page:
 * headline title on the left, optional action icons, then the info
 * button. No in-page back button: system back steps one level up
 * (handled by the navigation stack in App.kt).
 */
@Composable
fun UtilityPageHeader(
    title: String,
    info: String,
    actions: @Composable () -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            style = MaterialTheme.typography.headlineSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        actions()
        if (info.isNotBlank()) InfoButton(title, info)
    }
}

/** Primary-colored semibold section label ("Routing", "Appearance", …). */
@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier.padding(top = 8.dp),
    )
}

/** Standard rounded card used across the redesigned screens. */
@Composable
fun RelayCard(
    modifier: Modifier = Modifier,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = CardShape,
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        content()
    }
}

/** Icon inside a tinted circle, as used in list rows and card headers. */
@Composable
fun IconCircle(
    icon: ImageVector,
    contentDescription: String? = null,
    containerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    tint: Color = MaterialTheme.colorScheme.primary,
    size: Dp = 42.dp,
) {
    Box(
        Modifier.size(size).clip(CircleShape).background(containerColor),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription, Modifier.size(size * 0.52f), tint = tint)
    }
}

/**
 * Outlined selector field from the design: leading icon, small label over
 * the current value, chevron on the right. Caller wraps it in a Box with a
 * DropdownMenu.
 */
@Composable
fun SelectorField(
    icon: ImageVector,
    label: String,
    value: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    description: String = "",
) {
    Surface(
        modifier = modifier.fillMaxWidth()
            .clickable(role = Role.Button) { onClick() },
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(
                icon, null, Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(Modifier.weight(1f)) {
                Text(
                    label,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    value,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (description.isNotBlank()) InfoButton(label, description)
            Icon(
                Icons.Outlined.KeyboardArrowDown, null, Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Status-dot colors for tags; fixed (not scheme roles) so green/
 *  amber/red stay semantic under dynamic/accent themes and read on
 *  the muted tag background in both light and dark. */
private val TagDotGreen = Color(0xFF12B76A)
private val TagDotAmber = Color(0xFFF79009)
private val TagDotRed = Color(0xFFF04438)

/**
 * Small Vercel-style tag: 6dp pill, muted surfaceVariant fill, 1dp
 * outlineVariant hairline, small Geist Mono label. No status dot —
 * this chip carries no status semantics; see [LatencyChip].
 */
@Composable
fun SmallChip(text: String, modifier: Modifier = Modifier) {
    AnimatedAppear(modifier) {
        Surface(
            shape = PillShape,
            color = MaterialTheme.colorScheme.surfaceVariant,
            border = BorderStroke(
                1.dp, MaterialTheme.colorScheme.outlineVariant,
            ),
        ) {
            Text(
                text,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontFamily = GeistMono,
                    fontWeight = FontWeight.Normal,
                    letterSpacing = 0.sp,
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
    }
}

/** Explanatory note, hidden behind an [InfoButton] (no inline text). */
@Composable
fun InfoBanner(text: String, modifier: Modifier = Modifier) {
    Row(
        modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.weight(1f))
        InfoButton("Info", text)
    }
}

/**
 * Status tag with a dot, used on the navy hero card. Same Vercel tag
 * language as [SmallChip] (6dp pill, hairline border, Geist Mono
 * label, status dot), in translucent white since it sits on the hero
 * gradient rather than a scheme surface. Grey dot = disconnected.
 */
@Composable
fun StatusPill(text: String, connected: Boolean) {
    val dotColor by animateColorAsState(
        targetValue = if (connected) {
            SuccessOnHero
        } else {
            Color.White.copy(alpha = 0.45f)
        },
        animationSpec = tween(durationMillis = 350),
        label = "statusDot",
    )
    Surface(
        shape = PillShape,
        color = Color.White.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.18f)),
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Box(
                Modifier.size(7.dp).clip(CircleShape).background(dotColor),
            )
            Crossfade(
                targetState = text,
                animationSpec = tween(durationMillis = 250),
                label = "statusText",
            ) { label ->
                Text(
                    label,
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = GeistMono,
                        fontWeight = FontWeight.Normal,
                        letterSpacing = 0.5.sp,
                    ),
                    maxLines = 1,
                )
            }
        }
    }
}

/** Normalize user-typed SNI text: strip scheme/path/port, lowercase. */
fun cleanSniDomain(raw: String): String {
    var s = raw.trim().lowercase()
    s = s.removePrefix("https://").removePrefix("http://")
    s = s.substringBefore('/').substringBefore('?').substringBefore('#')
    s = s.substringBefore(':').trim().trim('.')
    return s
}

private val SniDomainRegex =
    Regex("""^(?=.{1,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\.)+[a-z]{2,}$""")

fun isValidSniDomain(raw: String): Boolean =
    SniDomainRegex.matches(cleanSniDomain(raw))

/**
 * Clean test-result tag: status dot + ms only (no debug prose;
 * details go to Logs). Vercel tag styling like [SmallChip] — muted
 * fill and hairline border in every band; only the dot carries the
 * status color (green <=greenMaxMs (default 500) or passed untimed,
 * amber <=amberMaxMs (default 1000), red above/failed).
 */
@Composable
fun LatencyChip(
    ok: Boolean,
    ms: Long?,
    modifier: Modifier = Modifier,
    greenMaxMs: Long = 500,
    amberMaxMs: Long = 1000,
) {
    val dotColor = when {
        !ok -> TagDotRed
        ms == null || ms <= greenMaxMs -> TagDotGreen
        ms <= amberMaxMs -> TagDotAmber
        else -> TagDotRed
    }
    val label = ms?.let { "$it ms" } ?: ""
    AnimatedAppear(modifier) {
        Surface(
            shape = PillShape,
            color = MaterialTheme.colorScheme.surfaceVariant,
            border = BorderStroke(
                1.dp, MaterialTheme.colorScheme.outlineVariant,
            ),
            modifier = Modifier.semantics {
                contentDescription = if (ok) "Passed" else "Failed"
            },
        ) {
            Row(
                Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    Modifier.size(6.dp).clip(CircleShape)
                        .background(dotColor),
                )
                if (label.isNotEmpty()) {
                    Text(
                        label,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFamily = GeistMono,
                            fontWeight = FontWeight.Normal,
                            letterSpacing = 0.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}


// ── Quota (P4) + site stats (P9) ─────────────────────────────────────────

/** Amber used for the 80–95% quota band (primary → amber → error). */
val QuotaAmber = Color(0xFFF59E0B)

@Composable
private fun quotaBarColor(fraction: Float): Color {
    val target = when {
        fraction >= 0.95f -> MaterialTheme.colorScheme.error
        fraction >= 0.80f -> QuotaAmber
        else -> MaterialTheme.colorScheme.primary
    }
    val animated by animateColorAsState(
        targetValue = target,
        animationSpec = tween(durationMillis = 400),
        label = "quotaBarColor",
    )
    return animated
}

/** One animated quota bar + "items / quota · pct · calls" line. */
@Composable
private fun QuotaBarRow(
    label: String,
    items: Long,
    quota: Long,
    calls: Long,
    bold: Boolean = false,
) {
    val fraction = if (quota > 0) {
        (items.toFloat() / quota.toFloat()).coerceIn(0f, 1f)
    } else 0f
    val animated by animateFloatAsState(
        targetValue = fraction,
        animationSpec = tween(durationMillis = 600),
        label = "quotaFraction",
    )
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (bold) FontWeight.Bold
                else FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Text(
                "${(fraction * 100).toInt()}%",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Bold,
                color = quotaBarColor(fraction),
                maxLines = 1,
            )
        }
        LinearProgressIndicator(
            progress = { animated },
            modifier = Modifier.fillMaxWidth().height(8.dp)
                .clip(PillShape),
            color = quotaBarColor(fraction),
            trackColor = MaterialTheme.colorScheme.surface,
        )
        Text(
            "%,d / %,d items · %,d calls".format(items, quota, calls),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Per-account Apps Script quota usage for today (items vs
 * [GNetSettings.quotaPerDay]), total row, and reset countdown.
 * Reads [QuotaStore] on composition and re-reads every 30 s.
 */
@Composable
fun QuotaCard(settings: GNetSettings, modifier: Modifier = Modifier) {
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            tick++
        }
    }
    val entries = remember(
        tick, settings.scriptIds, settings.quotaPerDay,
    ) {
        runCatching { QuotaStore.snapshot() }.getOrDefault(emptyList())
    }
    val resetMs = remember(tick) {
        runCatching { QuotaStore.resetCountdownMs() }.getOrDefault(0L)
    }
    val quota = settings.quotaPerDay.toLong().coerceAtLeast(1)
    RelayCard(modifier) {
        Column(
            Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.weight(1f))
                InfoButton(
                    "Quota",
                    "Per-account Apps Script quota usage for today. " +
                        "Add a deployment under Setup to track its " +
                        "daily quota. Resets at midnight Pacific.",
                )
            }
            var totalItems = 0L
            var totalCalls = 0L
            settings.scriptIds.forEachIndexed { index, id ->
                val entry = entries.firstOrNull { it.scriptId == id }
                val items = entry?.items?.toLong() ?: 0L
                val calls = entry?.calls?.toLong() ?: 0L
                totalItems += items
                totalCalls += calls
                AnimatedAppear(
                    delayMillis = (index * 40).coerceAtMost(240),
                ) {
                    QuotaBarRow(
                        label = settings.scriptLabel(id, index),
                        items = items, quota = quota, calls = calls,
                    )
                }
            }
            // Entries for ids no longer in settings still count in
            // the total (they burned quota today).
            entries.filter { it.scriptId !in settings.scriptIds }
                .forEach {
                    totalItems += it.items.toLong()
                    totalCalls += it.calls.toLong()
                }
            if (settings.scriptIds.isNotEmpty()) {
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                )
                QuotaBarRow(
                    label = "Total (${settings.scriptIds.size} " +
                        (if (settings.scriptIds.size == 1) {
                            "account)"
                        } else {
                            "accounts)"
                        }),
                    items = totalItems,
                    quota = quota * settings.scriptIds.size,
                    calls = totalCalls,
                    bold = true,
                )
            }
            val hours = (resetMs / 3_600_000).coerceAtLeast(0)
            val minutes = ((resetMs % 3_600_000) / 60_000)
                .coerceAtLeast(0)
            Text(
                "Resets in ${hours}h ${minutes}m (midnight Pacific)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}


/**
 * Dual quota card (v0.7 frames): Google quota per account, then
 * Cloudflare quota (Worker requests today vs free-plan ceiling).
 * Both reset at midnight Pacific.
 */
@Composable
fun DualQuotaCard(settings: GNetSettings, modifier: Modifier = Modifier) {
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            tick++
        }
    }
    val entries = remember(tick, settings.scriptIds, settings.quotaPerDay) {
        runCatching { QuotaStore.snapshot() }.getOrDefault(emptyList())
    }
    val cfToday = remember(tick) {
        runCatching { QuotaStore.cloudflareToday() }.getOrDefault(0L)
    }
    val resetMs = remember(tick) {
        runCatching { QuotaStore.resetCountdownMs() }.getOrDefault(0L)
    }
    val hours = (resetMs / 3_600_000).coerceAtLeast(0)
    val minutes = ((resetMs % 3_600_000) / 60_000).coerceAtLeast(0)
    val quota = settings.quotaPerDay.toLong().coerceAtLeast(1)
    RelayCard(modifier) {
        Column(
            Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Google quota",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                InfoButton(
                    "Google quota",
                    "Per-account Apps Script quota usage for today. " +
                        "Add a deployment under Setup to track its " +
                        "daily quota. Resets at midnight Pacific.",
                )
                Text(
                    "resets in ${hours}h ${minutes}m",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            settings.scriptIds.forEachIndexed { index, id ->
                val entry = entries.firstOrNull { it.scriptId == id }
                QuotaBarRow(
                    label = settings.scriptLabel(id, index),
                    items = entry?.items ?: 0L,
                    quota = quota,
                    calls = entry?.calls ?: 0L,
                )
            }
            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Cloudflare quota",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                InfoButton(
                    "Cloudflare quota",
                    "Worker requests today vs the free-plan ceiling, " +
                        "counted on-device: each relay batch or admin " +
                        "call that reaches the Worker = 1 request. " +
                        "Apps Script direct batches do not count. " +
                        "Resets at midnight Pacific.",
                )
                Text(
                    "resets in ${hours}h ${minutes}m",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            QuotaBarRow(
                label = "Outbounds",
                items = cfToday,
                quota = settings.cfQuotaPerDay.toLong().coerceAtLeast(1),
                calls = cfToday,
            )
        }
    }
}

/**
 * Collapsible "Top sites today" card (Logs tab): host, requests,
 * bytes, cache-hit %. Reads [SiteStats] on composition, re-reads
 * every 30 s while composed.
 */
@Composable
fun TopSitesCard(modifier: Modifier = Modifier) {
    var expanded by remember { mutableStateOf(false) }
    var tick by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            tick++
        }
    }
    val sites = remember(tick) {
        runCatching { SiteStats.snapshot() }.getOrDefault(emptyList())
            .sortedByDescending { it.requests.toLong() }
            .take(10)
    }
    RelayCard(modifier) {
        Column(Modifier.padding(horizontal = 18.dp, vertical = 14.dp)) {
            Row(
                Modifier.fillMaxWidth()
                    .clickable(role = Role.Button) { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Top sites today",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (sites.isNotEmpty()) SmallChip("${sites.size}")
                InfoButton(
                    "Top sites today",
                    "Per-host requests, bytes and cache hits for today.",
                )
                Crossfade(
                    targetState = expanded,
                    animationSpec = tween(durationMillis = 200),
                    label = "topSitesChevron",
                ) { open ->
                    Icon(
                        if (open) Icons.Outlined.KeyboardArrowUp
                        else Icons.Outlined.KeyboardArrowDown,
                        contentDescription = if (open) {
                            "Collapse top sites"
                        } else {
                            "Expand top sites"
                        },
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            AnimatedVisibility(
                visible = expanded,
                enter = fadeIn(tween(durationMillis = 250)) +
                    expandVertically(tween(durationMillis = 250)),
                exit = fadeOut(tween(durationMillis = 180)) +
                    shrinkVertically(tween(durationMillis = 180)),
            ) {
                Column(
                    Modifier.padding(top = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (sites.isEmpty()) SmallChip("No data")
                    sites.forEachIndexed { index, site ->
                        val hits = site.cacheHits.toLong()
                        val misses = site.cacheMisses.toLong()
                        val cachePct = if (hits + misses > 0) {
                            (hits * 100 / (hits + misses)).toInt()
                        } else 0
                        AnimatedAppear(
                            delayMillis = (index * 30).coerceAtMost(210),
                        ) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment =
                                    Alignment.CenterVertically,
                                horizontalArrangement =
                                    Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    "${index + 1}. ${site.host}",
                                    style = MaterialTheme.typography
                                        .bodyMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    "%,d req · %s · cache %d%%".format(
                                        site.requests.toLong(),
                                        formatBytes(site.bytes.toLong()),
                                        cachePct,
                                    ),
                                    style = MaterialTheme.typography
                                        .bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
