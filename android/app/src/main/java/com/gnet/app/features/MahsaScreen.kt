package com.gnet.app.features

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.gnet.app.core.UtilityCache
import com.gnet.app.core.UtilityNet
import com.gnet.app.core.UtilityStop
import com.gnet.app.core.utilityTimeLabel
import com.gnet.app.ui.GNetViewModel
import com.gnet.app.ui.RelayCard
import com.gnet.app.ui.SectionLabel
import com.gnet.app.ui.SmallChip
import com.gnet.app.ui.UtilityPageHeader
import com.gnet.app.ui.t
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * Mahsa Alert layers (Utilities -> Mahsa Alert).
 *
 * Data: github.com/mahsanet/mahsa-alert-layers — open daily
 * GeoJSON snapshots of the Mahsa Alert map, CC BY 4.0.
 * `state.json` is the manifest (lastUpdated, serial, per-layer
 * content hash); each layer is `<key>.geojson` at the repo root
 * and is fetched raw from raw.githubusercontent.com. Layer list
 * is discovered from the manifest, so new layers appear without
 * an app update; known keys get readable labels/categories.
 * Feature properties include name:fa / name:en, city, province,
 * date (epoch seconds, sometimes a start-end range), status and
 * publicId (opens at mahsaalert.app/fa/<publicId>).
 *
 * Credit: Mahsa Alert (mahsaalert.app), data under CC BY 4.0.
 *
 * v1.0.0 map fix: layer URLs verified live 2027-01-02
 * (state.json: 43 layers; targets/hospital/earthquake/40/
 * newTargets/protestPoint all HTTP 200 FeatureCollections).
 * The screen previously rendered lists only — no map. It now
 * draws an offline scatter map (lon/lat -> canvas, no tiles,
 * so it works through the relay/restricted network) with
 * tap-to-open, and falls back to the jsDelivr GitHub mirror
 * when raw.githubusercontent.com fails (large layers such as
 * hospital.geojson, ~5 MB, are the usual relay failure).
 */

private const val MAHSA_ID = "mahsa"
private const val MAHSA_BASE =
    "https://raw.githubusercontent.com/mahsanet/" +
        "mahsa-alert-layers/main"
private const val MAHSA_MIRROR =
    "https://cdn.jsdelivr.net/gh/mahsanet/" +
        "mahsa-alert-layers@main"
private const val MANIFEST_TTL_MS = 6 * 60 * 60_000L
private const val LAYER_TTL_MS = 24 * 60 * 60_000L
private const val MAX_RENDERED = 200

private data class MahsaLayer(
    val key: String,
    val label: String,
    val category: String,
    val hash: String,
)

private data class MahsaFeature(
    val nameFa: String,
    val nameEn: String,
    val city: String,
    val province: String,
    val status: String,
    val dateMs: Long,
    val dateLabel: String,
    val description: String,
    val lat: Double?,
    val lon: Double?,
    val publicId: String,
    val extra: List<Pair<String, String>>,
)

/** key -> (label, category), from the repo README layer table. */
private val KNOWN_LAYERS: Map<String, Pair<String, String>> = mapOf(
    "newTargets" to ("Confirmed strike targets" to "Threat"),
    "targets" to ("Targets" to "Threat"),
    "strikePoint" to ("Recorded strike points" to "Threat"),
    "militaryBase" to ("Military zones" to "Threat"),
    "basijBase" to ("Basij centers" to "Threat"),
    "marakezEntezami" to ("Police centers" to "Threat"),
    "marakezGhazayi" to ("Judicial centers" to "Threat"),
    "intelligence" to ("Intelligence facilities" to "Threat"),
    "prisonPoly" to ("Prisons" to "Threat"),
    "antiAirBase" to ("Air-defense sites" to "Threat"),
    "radarBase" to ("Radar sites" to "Threat"),
    "missilePrograms" to ("Missile-program sites" to "Threat"),
    "nuclearPrograms" to ("Nuclear-program sites" to "Threat"),
    "areowayBase" to ("Airbase sites" to "Threat"),
    "unknownBase" to ("Unidentified bases" to "Threat"),
    "cameraPoint" to ("Surveillance cameras" to "Threat"),
    "Checkpoint" to ("Checkpoints" to "Threat"),
    "regimeGathering" to ("Regime gatherings" to "Threat"),
    "citizenReport" to ("Citizen reports" to "Civic"),
    "FieldReport" to ("Field reports" to "Civic"),
    "protestPoint" to ("Protest locations" to "Civic"),
    "javidnam" to ("Javidnaman memorials" to "Civic"),
    "Memorials" to ("Memorials" to "Civic"),
    "chelom" to ("Mourning ceremonies" to "Civic"),
    "salgard" to ("Anniversaries" to "Civic"),
    "evacArea" to ("Evacuation zones" to "Civic"),
    "evacAreaII" to ("Evacuation zones II" to "Civic"),
    "chatroom" to ("Community chats" to "Civic"),
    "hospital" to ("Hospitals" to "Health"),
    "clinic" to ("Clinics" to "Health"),
    "medicalClinic" to ("Medical clinics" to "Health"),
    "healthCenter" to ("Health centers" to "Health"),
    "pharmacy" to ("Pharmacies" to "Health"),
    "emergencyBase" to ("Emergency bases" to "Health"),
    "rescueBase" to ("Rescue bases" to "Health"),
    "redCrescent" to ("Red Crescent" to "Health"),
    "amakenMazhabiPoint" to ("Religious sites" to "Other"),
    "culturePoint" to ("Cultural sites" to "Other"),
    "zirsakht" to ("Infrastructure" to "Other"),
    "earthquake" to ("Earthquakes" to "Other"),
    "MaritimeEvents" to ("Maritime events" to "Other"),
    "notam" to ("NOTAM" to "Other"),
    "40" to ("Layer 40" to "Other"),
)

private fun prettifyKey(key: String): String =
    key.replace(Regex("([a-z])([A-Z])"), "$1 $2")
        .replaceFirstChar { it.uppercase() }

private fun parseEpochMs(raw: Any?): Pair<Long, String> {
    // date may be epoch seconds (number), "start-end", or ISO.
    val text = raw?.toString()?.trim().orEmpty()
    if (text.isBlank() || text == "null") return 0L to ""
    val first = text.substringBefore('-').trim()
    val epoch = first.toLongOrNull()
        ?: text.toDoubleOrNull()?.toLong()
    if (epoch != null && epoch > 1_000_000_000L) {
        val ms = if (epoch > 10_000_000_000L) epoch
            else epoch * 1000
        return ms to utilityTimeLabel(ms)
    }
    val iso = runCatching {
        SimpleDateFormat(
            "yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US,
        ).parse(text)?.time
    }.getOrNull()
    if (iso != null) return iso to utilityTimeLabel(iso)
    return 0L to text
}

private fun firstCoordinate(geometry: JSONObject?): Pair<Double?, Double?> {
    if (geometry == null) return null to null
    // GeometryCollection: descend into the first sub-geometry.
    geometry.optJSONArray("geometries")?.optJSONObject(0)
        ?.let { return firstCoordinate(it) }
    var coords: Any? = geometry.opt("coordinates")
    // Descend nested arrays (Polygon/MultiPolygon) to [lon, lat].
    while (coords is JSONArray && coords.length() > 0 &&
        coords.opt(0) is JSONArray
    ) {
        coords = coords.opt(0)
    }
    if (coords is JSONArray && coords.length() >= 2) {
        val lon = coords.optDouble(0, Double.NaN)
        val lat = coords.optDouble(1, Double.NaN)
        if (!lon.isNaN() && !lat.isNaN()) return lat to lon
    }
    return null to null
}

private val SKIP_PROPS = setOf(
    "name:fa", "name:en", "name", "city", "province", "status",
    "date", "description", "description:en", "publicId", "id",
    "layerId", "type", "createdAt", "updatedAt",
    "verificationTag", "sourceId", "eq",
)

private fun parseFeatures(text: String): List<MahsaFeature> {
    val root = JSONObject(text)
    val arr = root.optJSONArray("features") ?: JSONArray()
    val out = ArrayList<MahsaFeature>(arr.length())
    for (i in 0 until arr.length()) {
        val feature = arr.optJSONObject(i) ?: continue
        val props = feature.optJSONObject("properties")
            ?: JSONObject()
        fun str(key: String): String =
            if (props.isNull(key)) "" else props.optString(key)
        val (dateMs, dateLabel) = parseEpochMs(props.opt("date"))
        val (lat, lon) = firstCoordinate(
            feature.optJSONObject("geometry"),
        )
        val extra = mutableListOf<Pair<String, String>>()
        val keys = props.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key in SKIP_PROPS) continue
            // Skip the many translated duplicates; keep fa/en base.
            if (key.contains(':') &&
                !key.endsWith(":fa") && !key.endsWith(":en")
            ) continue
            val value = props.opt(key)?.toString().orEmpty()
            if (value.isNotBlank() && value != "null" &&
                value.length <= 300
            ) {
                extra.add(key to value)
            }
        }
        out.add(
            MahsaFeature(
                // ~13% of targets have no name:fa; city is the
                // next best label instead of "Unnamed".
                nameFa = str("name:fa").ifBlank { str("name") }
                    .ifBlank { str("city") },
                nameEn = str("name:en"),
                city = str("city").ifBlank { str("city:en") },
                province = str("province")
                    .ifBlank { str("province:en") },
                status = str("status"),
                dateMs = dateMs,
                dateLabel = dateLabel,
                description = str("description")
                    .ifBlank { str("description:en") },
                lat = lat, lon = lon,
                publicId = str("publicId"),
                extra = extra.take(12),
            ),
        )
    }
    return out.sortedByDescending { it.dateMs }
}


/**
 * Offline scatter map: feature lon/lat projected onto a canvas
 * (equirectangular, bbox fit). No tiles — nothing extra to
 * fetch through the relay, and it renders identically direct
 * or relayed. Tap selects the nearest point within 48px.
 */
@Composable
private fun MahsaMap(
    features: List<MahsaFeature>,
    highlight: MahsaFeature? = null,
    onPick: ((MahsaFeature) -> Unit)? = null,
) {
    val points = remember(features) {
        features.filter { it.lat != null && it.lon != null }
    }
    if (points.isEmpty()) return
    val dotColor = MaterialTheme.colorScheme.primary
    val gridColor = MaterialTheme.colorScheme.outlineVariant
    val hiColor = MaterialTheme.colorScheme.error
    // Bbox fit with padding; a single point gets a ~55 km span.
    val minLon = points.minOf { it.lon!! }
    val maxLon = points.maxOf { it.lon!! }
    val minLat = points.minOf { it.lat!! }
    val maxLat = points.maxOf { it.lat!! }
    val padLon = maxOf((maxLon - minLon) * 0.08, 0.25)
    val padLat = maxOf((maxLat - minLat) * 0.08, 0.25)
    val lo = minLon - padLon; val hi = maxLon + padLon
    val bo = minLat - padLat; val to = maxLat + padLat
    RelayCard {
        Column(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Canvas(
                Modifier.fillMaxWidth().height(260.dp)
                    .then(
                        if (onPick != null) {
                            Modifier.pointerInput(points) {
                                detectTapGestures { tap ->
                                    var best: MahsaFeature? = null
                                    var bestDist = 48f * 48f
                                    points.forEach { f ->
                                        val x = ((f.lon!! - lo) /
                                            (hi - lo) * size.width)
                                            .toFloat()
                                        val y = ((to - f.lat!!) /
                                            (to - bo) * size.height)
                                            .toFloat()
                                        val dx = x - tap.x
                                        val dy = y - tap.y
                                        val d = dx * dx + dy * dy
                                        if (d < bestDist) {
                                            bestDist = d; best = f
                                        }
                                    }
                                    best?.let(onPick)
                                }
                            }
                        } else Modifier,
                    ),
            ) {
                // 4x4 graticule.
                for (i in 0..4) {
                    val x = size.width * i / 4f
                    val y = size.height * i / 4f
                    drawLine(
                        gridColor, Offset(x, 0f),
                        Offset(x, size.height), 1f,
                    )
                    drawLine(
                        gridColor, Offset(0f, y),
                        Offset(size.width, y), 1f,
                    )
                }
                // Cap drawn dots; the list below stays complete.
                points.take(4000).forEach { f ->
                    val x = ((f.lon!! - lo) / (hi - lo) *
                        size.width).toFloat()
                    val y = ((to - f.lat!!) / (to - bo) *
                        size.height).toFloat()
                    drawCircle(dotColor, 4f, Offset(x, y))
                }
                highlight?.let { f ->
                    if (f.lat != null && f.lon != null) {
                        val x = ((f.lon - lo) / (hi - lo) *
                            size.width).toFloat()
                        val y = ((to - f.lat) / (to - bo) *
                            size.height).toFloat()
                        drawCircle(hiColor, 7f, Offset(x, y))
                        drawCircle(
                            hiColor, 16f, Offset(x, y),
                            style = Stroke(2f),
                        )
                    }
                }
            }
            Text(
                t("Map") + " · " + points.size + " · " +
                    "%.2f..%.2f, %.2f..%.2f".format(
                        Locale.US, bo, to, lo, hi,
                    ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme
                    .onSurfaceVariant,
            )
        }
    }
}

@Composable
fun MahsaScreen(vm: GNetViewModel) {
    val settings by vm.settings.collectAsState()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val useGnet = settings.useGnetFor(MAHSA_ID)

    var layers by remember {
        mutableStateOf<List<MahsaLayer>>(emptyList())
    }
    var manifestInfo by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("All") }
    var query by remember { mutableStateOf("") }
    var openLayer by remember { mutableStateOf<MahsaLayer?>(null) }
    var features by remember {
        mutableStateOf<List<MahsaFeature>>(emptyList())
    }
    var featureQuery by remember { mutableStateOf("") }
    var statusFilter by remember { mutableStateOf<String?>(null) }
    var openFeature by remember {
        mutableStateOf<MahsaFeature?>(null)
    }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }

    // Back steps one level: feature -> layer -> layers -> list.
    BackHandler(
        enabled = openFeature != null || openLayer != null,
    ) {
        if (openFeature != null) openFeature = null
        else {
            openLayer = null
            features = emptyList()
        }
    }

    suspend fun fetchText(
        key: String,
        ttlMs: Long,
        url: String,
        force: Boolean,
    ): String {
        val cached = UtilityCache.read(context, key)
        if (!force && cached != null && cached.fresh(ttlMs)) {
            return cached.text
        }
        suspend fun fetch(u: String): String {
            val r = UtilityNet.get(
                settings, useGnet, MAHSA_ID, u,
                accept = "application/json, application/geo+json",
            ).ok()
            UtilityCache.write(context, key, r.body)
            return r.text
        }
        return try {
            fetch(url)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            // Mirror fallback: same repo file via jsDelivr.
            // raw.githubusercontent.com through the relay is
            // the usual failure for multi-MB layers.
            val mirror = url.replace(MAHSA_BASE, MAHSA_MIRROR)
            val mirrored = if (mirror != url) {
                runCatching { fetch(mirror) }.getOrNull()
            } else null
            when {
                mirrored != null -> mirrored
                cached != null -> {
                    status = "Refresh failed (${e.message}); " +
                        "cache from " +
                        utilityTimeLabel(cached.fetchedAtMs) + "."
                    cached.text
                }
                else -> throw e
            }
        }
    }

    fun loadManifest(force: Boolean) {
        UtilityStop.resume(MAHSA_ID)
        job?.cancel()
        busy = true
        job = scope.launch {
            try {
                val text = fetchText(
                    "mahsa-state", MANIFEST_TTL_MS,
                    "$MAHSA_BASE/state.json", force,
                )
                val root = JSONObject(text)
                val layerObj = root.optJSONObject("layers")
                    ?: JSONObject()
                val list = mutableListOf<MahsaLayer>()
                val keys = layerObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val known = KNOWN_LAYERS[key]
                    list.add(
                        MahsaLayer(
                            key = key,
                            label = known?.first
                                ?: prettifyKey(key),
                            category = known?.second ?: "Other",
                            hash = layerObj.optString(key),
                        ),
                    )
                }
                layers = list.sortedWith(
                    compareBy({ it.category }, { it.label }),
                )
                val updated = root.optString("lastUpdated")
                val serial = root.optLong("serial", 0)
                manifestInfo = buildString {
                    append("${layers.size} layers")
                    if (updated.isNotBlank()) {
                        append(" · published ")
                        append(updated.take(10))
                    }
                    if (serial > 0) append(" · serial $serial")
                }
                if (status == null ||
                    status!!.startsWith("Failed")
                ) {
                    status = manifestInfo
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                status = "Failed: ${e.message}"
            } finally {
                busy = false
            }
        }
    }

    fun loadLayer(layer: MahsaLayer, force: Boolean) {
        UtilityStop.resume(MAHSA_ID)
        openLayer = layer
        openFeature = null
        featureQuery = ""
        statusFilter = null
        job?.cancel()
        busy = true
        job = scope.launch {
            try {
                // Hash in the cache key: a changed layer in the
                // manifest never serves yesterday's file.
                val text = fetchText(
                    "mahsa-${layer.key}-${layer.hash}",
                    LAYER_TTL_MS,
                    "$MAHSA_BASE/${layer.key}.geojson",
                    force,
                )
                features = withContext(Dispatchers.Default) {
                    parseFeatures(text)
                }
                status = "${layer.label}: ${features.size} places"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                features = emptyList()
                status = "Failed: ${e.message}. Large layers " +
                    "may exceed the relay envelope; try direct " +
                    "(Use Sitra off) for this one."
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(useGnet) { loadManifest(false) }

    val feature = openFeature
    if (feature != null) {
        val rtl = feature.nameFa.any { it.code in 0x0590..0x08FF }
        Column(
            Modifier.fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            UtilityPageHeader(
                title = openLayer?.label ?: "Mahsa Alert",
                info = "Data: Mahsa Alert (mahsaalert.app), " +
                    "open GeoJSON layers at " +
                    "github.com/mahsanet/mahsa-alert-layers, " +
                    "licensed CC BY 4.0.",
            ) {
                IconButton(onClick = { openFeature = null }) {
                    Icon(
                        Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = "Back to layer",
                    )
                }
            }
            CompositionLocalProvider(
                LocalLayoutDirection provides
                    if (rtl) LayoutDirection.Rtl
                    else LayoutDirection.Ltr,
            ) {
                Column(
                    verticalArrangement =
                        Arrangement.spacedBy(8.dp),
                ) {
                    SelectionContainer {
                        Text(
                            feature.nameFa.ifBlank {
                                feature.nameEn
                            }.ifBlank { "Unnamed" },
                            style = MaterialTheme.typography
                                .headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    if (feature.nameEn.isNotBlank() &&
                        feature.nameEn != feature.nameFa
                    ) {
                        Text(
                            feature.nameEn,
                            style = MaterialTheme.typography
                                .titleMedium,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                    Row(
                        horizontalArrangement =
                            Arrangement.spacedBy(8.dp),
                    ) {
                        if (feature.status.isNotBlank()) {
                            SmallChip(feature.status)
                        }
                        if (feature.dateLabel.isNotBlank()) {
                            SmallChip(feature.dateLabel)
                        }
                    }
                    val place = listOf(
                        feature.city, feature.province,
                    ).filter { it.isNotBlank() }
                        .joinToString(" · ")
                    if (place.isNotBlank()) {
                        Text(
                            place,
                            style = MaterialTheme.typography
                                .bodyLarge,
                        )
                    }
                    if (feature.description.isNotBlank()) {
                        SelectionContainer {
                            Text(
                                feature.description,
                                style = MaterialTheme.typography
                                    .bodyLarge,
                            )
                        }
                    }
                    feature.extra.forEach { (k, v) ->
                        Text(
                            "$k: $v",
                            style = MaterialTheme.typography
                                .bodyMedium,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    }
                    if (feature.lat != null && feature.lon != null) {
                        Text(
                            "%.5f, %.5f".format(
                                Locale.US,
                                feature.lat, feature.lon,
                            ),
                            style = MaterialTheme.typography
                                .bodyMedium,
                        )
                    }
                }
            }
            MahsaMap(listOf(feature), highlight = feature)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (feature.publicId.isNotBlank()) {
                    Button(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        Intent.ACTION_VIEW,
                                        Uri.parse(
                                            "https://mahsaalert" +
                                                ".app/fa/" +
                                                feature.publicId,
                                        ),
                                    ),
                                )
                            }
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            Icons.Outlined.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.size(6.dp))
                        Text("Mahsa Alert")
                    }
                }
                if (feature.lat != null && feature.lon != null) {
                    OutlinedButton(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(
                                        Intent.ACTION_VIEW,
                                        Uri.parse(
                                            "geo:${feature.lat}," +
                                                "${feature.lon}?q=" +
                                                "${feature.lat}," +
                                                "${feature.lon}",
                                        ),
                                    ),
                                )
                            }
                        },
                    ) {
                        Icon(
                            Icons.Outlined.Place,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.size(6.dp))
                        Text(t("Map"))
                    }
                    OutlinedButton(
                        onClick = {
                            clipboard.setText(
                                AnnotatedString(
                                    "${feature.lat}," +
                                        "${feature.lon}",
                                ),
                            )
                            status = "Coordinates copied."
                        },
                    ) {
                        Icon(
                            Icons.Outlined.ContentCopy,
                            contentDescription =
                                "Copy coordinates",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            status?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
            }
            Text(
                "Source: Mahsa Alert · CC BY 4.0",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(16.dp))
        }
        return
    }

    val layer = openLayer
    if (layer != null) {
        Column(
            Modifier.fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            UtilityPageHeader(
                title = layer.label,
                info = "Layer ${layer.key}.geojson from " +
                    "mahsanet/mahsa-alert-layers (Mahsa Alert, " +
                    "CC BY 4.0). Cached on device; a changed " +
                    "manifest hash refetches it.",
            ) {
                IconButton(
                    onClick = {
                        openLayer = null
                        features = emptyList()
                    },
                ) {
                    Icon(
                        Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = "Back to layers",
                    )
                }
                IconButton(
                    onClick = { loadLayer(layer, true) },
                    enabled = !busy,
                ) {
                    Icon(
                        Icons.Outlined.Refresh,
                        contentDescription = "Refresh layer",
                    )
                }
            }
            OutlinedTextField(
                value = featureQuery,
                onValueChange = { featureQuery = it },
                label = { Text("Search name, city, province") },
                leadingIcon = {
                    Icon(
                        Icons.Outlined.Search,
                        contentDescription = null,
                    )
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            val statuses = remember(features) {
                features.map { it.status }
                    .filter { it.isNotBlank() }
                    .distinct().sorted()
            }
            if (statuses.size > 1) {
                Row(
                    Modifier.fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement =
                        Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = statusFilter == null,
                        onClick = { statusFilter = null },
                        label = { Text(t("All statuses")) },
                    )
                    statuses.forEach { s ->
                        FilterChip(
                            selected = statusFilter == s,
                            onClick = { statusFilter = s },
                            label = { Text(s) },
                        )
                    }
                }
            }
            status?.let {
                Text(
                    it + if (busy) " · loading…" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
            }
            if (features.isNotEmpty()) {
                MahsaMap(features) { openFeature = it }
            }
            val q = featureQuery.trim().lowercase()
            val filtered = features.filter { f ->
                (statusFilter == null ||
                    f.status == statusFilter) &&
                    (q.isBlank() ||
                        f.nameFa.lowercase().contains(q) ||
                        f.nameEn.lowercase().contains(q) ||
                        f.city.lowercase().contains(q) ||
                        f.province.lowercase().contains(q))
            }
            if (filtered.size > MAX_RENDERED) {
                Text(
                    "Showing first $MAX_RENDERED of " +
                        "${filtered.size}. Refine the search " +
                        "to narrow it down.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
            }
            if (filtered.isEmpty() && !busy) {
                Text(
                    "Nothing matches.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme
                        .onSurfaceVariant,
                )
            }
            filtered.take(MAX_RENDERED).forEach { f ->
                val rtl = f.nameFa.any {
                    it.code in 0x0590..0x08FF
                }
                RelayCard {
                    CompositionLocalProvider(
                        LocalLayoutDirection provides
                            if (rtl) LayoutDirection.Rtl
                            else LayoutDirection.Ltr,
                    ) {
                        Column(
                            Modifier.fillMaxWidth()
                                .clickable { openFeature = f }
                                .padding(
                                    horizontal = 16.dp,
                                    vertical = 12.dp,
                                ),
                            verticalArrangement =
                                Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                f.nameFa.ifBlank { f.nameEn }
                                    .ifBlank { "Unnamed" },
                                style = MaterialTheme.typography
                                    .titleSmall,
                                fontWeight = FontWeight.Medium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val sub = listOf(
                                f.city, f.province,
                                f.dateLabel,
                            ).filter { it.isNotBlank() }
                                .joinToString(" · ")
                            if (sub.isNotBlank()) {
                                Text(
                                    sub,
                                    style = MaterialTheme
                                        .typography.bodySmall,
                                    color = MaterialTheme
                                        .colorScheme
                                        .onSurfaceVariant,
                                    maxLines = 1,
                                    overflow =
                                        TextOverflow.Ellipsis,
                                )
                            }
                            if (f.status.isNotBlank()) {
                                SmallChip(f.status)
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
        return
    }

    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        UtilityPageHeader(
            title = "Mahsa Alert",
            info = "Open map layers from Mahsa Alert " +
                "(mahsaalert.app), published daily as GeoJSON " +
                "at github.com/mahsanet/mahsa-alert-layers " +
                "under CC BY 4.0. Use Sitra on fetches through " +
                "the relay and selected outbound; off is " +
                "direct. Layers are cached on device. Some " +
                "layers are large; if one fails through the " +
                "relay, try it with Use Sitra off.",
        ) {
            IconButton(
                onClick = { loadManifest(true) },
                enabled = !busy,
            ) {
                Icon(
                    Icons.Outlined.Refresh,
                    contentDescription = "Refresh layers",
                )
            }
        }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text(t("Search layers")) },
            leadingIcon = {
                Icon(Icons.Outlined.Search, contentDescription = null)
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Row(
            Modifier.fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            listOf(
                "All", "Threat", "Civic", "Health", "Other",
            ).forEach { c ->
                FilterChip(
                    selected = category == c,
                    onClick = { category = c },
                    label = { Text(t(c)) },
                )
            }
        }
        status?.let {
            Text(
                it + if (busy) " · loading…" else "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val q = query.trim().lowercase()
        val shown = layers.filter { l ->
            (category == "All" || l.category == category) &&
                (q.isBlank() ||
                    l.label.lowercase().contains(q) ||
                    l.key.lowercase().contains(q))
        }
        if (shown.isEmpty() && !busy) {
            Text(
                "No layers loaded. Tap refresh.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        var lastCategory = ""
        shown.forEach { l ->
            if (l.category != lastCategory) {
                lastCategory = l.category
                SectionLabel(t(l.category))
            }
            RelayCard {
                Row(
                    Modifier.fillMaxWidth()
                        .clickable { loadLayer(l, false) }
                        .padding(
                            horizontal = 16.dp, vertical = 12.dp,
                        ),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement =
                        Arrangement.spacedBy(10.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            l.label,
                            style = MaterialTheme.typography
                                .titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            l.key + ".geojson",
                            style = MaterialTheme.typography
                                .bodySmall,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    SmallChip(t(l.category))
                }
            }
        }
        Text(
            "Data: Mahsa Alert (mahsaalert.app) · " +
                "github.com/mahsanet/mahsa-alert-layers · " +
                "CC BY 4.0" +
                if (manifestInfo.isNotBlank()) {
                    " · $manifestInfo"
                } else "",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
    }
}
