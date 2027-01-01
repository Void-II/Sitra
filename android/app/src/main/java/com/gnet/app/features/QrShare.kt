package com.gnet.app.features

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.gnet.app.ui.GNetViewModel
import com.gnet.app.ui.InfoButton
import com.gnet.app.ui.RelayCard
import com.gnet.app.ui.UtilityPageHeader
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.MultiFormatWriter
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * QR share/import for an Apps Script deployment (feature 9).
 * Payload is JSON: {type, v, name, scriptId, url, authKey, workerUrl}.
 * It contains the auth key in plain text by design - anyone who
 * scans it can use the deployment - so the UI says so before showing
 * the code. Scanning is CameraX image analysis + ZXing core decode
 * (no ML Kit / Play services dependency).
 */
data class DeploymentShare(
    val name: String,
    val scriptId: String,
    val authKey: String,
    val workerUrl: String,
) {
    val url: String
        get() = "https://script.google.com/macros/s/$scriptId/exec"

    fun toJson(): String = JSONObject().apply {
        put("type", "sitra-deployment")
        put("v", 1)
        put("name", name)
        put("scriptId", scriptId)
        put("url", url)
        put("authKey", authKey)
        if (workerUrl.isNotBlank()) put("workerUrl", workerUrl)
    }.toString()

    companion object {
        fun parse(raw: String): DeploymentShare? = runCatching {
            val json = JSONObject(raw.trim())
            if (json.optString("type") != "sitra-deployment") {
                return null
            }
            var id = json.optString("scriptId").trim()
            if (id.isBlank()) {
                // Recover the id from .../macros/s/<id>/exec.
                val url = json.optString("url")
                id = Regex("/macros/s/([^/]+)/")
                    .find(url)?.groupValues?.get(1) ?: ""
            }
            if (id.isBlank()) return null
            DeploymentShare(
                name = json.optString("name").trim(),
                scriptId = id,
                authKey = json.optString("authKey"),
                workerUrl = json.optString("workerUrl").trim(),
            )
        }.getOrNull()
    }
}

fun qrBitmap(content: String, sizePx: Int = 720): Bitmap {
    val matrix = MultiFormatWriter().encode(
        content, BarcodeFormat.QR_CODE, sizePx, sizePx,
    )
    val pixels = IntArray(sizePx * sizePx)
    for (y in 0 until sizePx) {
        for (x in 0 until sizePx) {
            pixels[y * sizePx + x] =
                if (matrix[x, y]) 0xFF000000.toInt()
                else 0xFFFFFFFF.toInt()
        }
    }
    return Bitmap.createBitmap(
        pixels, sizePx, sizePx, Bitmap.Config.ARGB_8888,
    )
}

/** Decode one CameraX frame (Y plane) with ZXing; null = no code. */
private fun decodeFrame(image: ImageProxy): String? {
    val plane = image.planes.firstOrNull() ?: return null
    val buffer = plane.buffer
    val width = image.width
    val height = image.height
    val rowStride = plane.rowStride
    val pixelStride = plane.pixelStride
    // PlanarYUVLuminanceSource wants tightly packed rows; copy out
    // of the (possibly padded / strided) Y plane.
    val data = ByteArray(width * height)
    val row = ByteArray(rowStride)
    for (y in 0 until height) {
        val pos = y * rowStride
        if (pos >= buffer.limit()) break
        buffer.position(pos)
        val len = minOf(rowStride, buffer.remaining())
        buffer.get(row, 0, len)
        if (pixelStride == 1) {
            System.arraycopy(row, 0, data, y * width, minOf(width, len))
        } else {
            for (x in 0 until width) {
                val src = x * pixelStride
                if (src < len) data[y * width + x] = row[src]
            }
        }
    }
    val source = PlanarYUVLuminanceSource(
        data, width, height, 0, 0, width, height, false,
    )
    val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to
                    listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true,
            ),
        )
    }
    return runCatching {
        reader.decodeWithState(
            BinaryBitmap(HybridBinarizer(source)),
        ).text
    }.getOrNull()
}

@Composable
fun QrShareScreen(vm: GNetViewModel) {
    val settings by vm.settings.collectAsState()
    val context = LocalContext.current
    var mode by remember { mutableIntStateOf(0) } // 0 share, 1 scan
    var selected by remember { mutableIntStateOf(0) }
    var revealed by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<DeploymentShare?>(null) }
    var pasteText by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf<String?>(null) }
    var cameraGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context, Manifest.permission.CAMERA,
            ) == PackageManager.PERMISSION_GRANTED,
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        cameraGranted = granted
        if (granted) scanning = true
        else notice = "Camera permission denied. Paste the " +
            "payload text instead."
    }

    fun offerImport(raw: String) {
        val parsed = DeploymentShare.parse(raw)
        if (parsed == null) {
            notice = "That is not a Sitra deployment code."
        } else {
            scanning = false
            pending = parsed
        }
    }

    Column(
        Modifier.fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        UtilityPageHeader(
            "QR share",
            "Share or import an Apps Script deployment. The " +
                "code contains the auth key in plain text.",
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = mode == 0,
                onClick = { mode = 0; scanning = false },
                label = { Text("Share mine") },
            )
            FilterChip(
                selected = mode == 1,
                onClick = { mode = 1 },
                label = { Text("Scan / import") },
            )
        }
        notice?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (mode == 0) {
            RelayCard {
                Column(
                    Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row {
                        Text(
                            "Deployment",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        InfoButton(
                            "QR share",
                            "The QR code encodes the deployment " +
                                "name, its script.google.com URL " +
                                "and the auth key as JSON. Anyone " +
                                "who scans it can use your " +
                                "deployment and spend its quota. " +
                                "Only show it to a device you own.",
                        )
                    }
                    if (settings.scriptIds.isEmpty()) {
                        Text(
                            "No deployment saved yet. Add one in " +
                                "the Script tab first.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                        )
                    } else {
                        settings.scriptIds.forEachIndexed { i, id ->
                            FilterChip(
                                selected = selected == i,
                                onClick = {
                                    selected = i
                                    revealed = false
                                },
                                label = {
                                    Text(settings.scriptLabel(id, i))
                                },
                            )
                        }
                        Text(
                            "Warning: this code contains your auth " +
                                "key. Anyone who scans it can use " +
                                "this deployment.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        if (!revealed) {
                            Button(
                                onClick = { revealed = true },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text("Show QR code") }
                        } else {
                            val index = selected.coerceIn(
                                0, settings.scriptIds.lastIndex,
                            )
                            val id = settings.scriptIds[index]
                            val share = DeploymentShare(
                                name = settings.scriptLabel(id, index),
                                scriptId = id,
                                authKey = settings.authKey,
                                workerUrl = settings.workerUrl,
                            )
                            val bitmap = remember(share) {
                                runCatching {
                                    qrBitmap(share.toJson())
                                }.getOrNull()
                            }
                            if (bitmap != null) {
                                Image(
                                    bitmap = bitmap.asImageBitmap(),
                                    contentDescription =
                                        "Deployment QR code",
                                    modifier = Modifier.fillMaxWidth()
                                        .aspectRatio(1f),
                                )
                            } else {
                                Text(
                                    "Could not encode this " +
                                        "deployment as a QR code " +
                                        "(payload too large?).",
                                    style = MaterialTheme.typography
                                        .bodySmall,
                                    color = MaterialTheme.colorScheme
                                        .error,
                                )
                            }
                            Text(
                                share.url,
                                style = MaterialTheme.typography
                                    .bodySmall,
                                color = MaterialTheme.colorScheme
                                    .onSurfaceVariant,
                            )
                            OutlinedButton(
                                onClick = { revealed = false },
                                modifier = Modifier.fillMaxWidth(),
                            ) { Text("Hide") }
                        }
                    }
                }
            }
        } else {
            RelayCard {
                Column(
                    Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        "Scan a deployment code",
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (scanning && cameraGranted) {
                        QrCameraPreview(
                            onCode = { offerImport(it) },
                            modifier = Modifier.fillMaxWidth()
                                .aspectRatio(1f),
                        )
                        OutlinedButton(
                            onClick = { scanning = false },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Stop camera") }
                    } else {
                        Button(
                            onClick = {
                                if (cameraGranted) {
                                    scanning = true
                                } else {
                                    permissionLauncher.launch(
                                        Manifest.permission.CAMERA,
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text("Open camera") }
                    }
                    OutlinedTextField(
                        value = pasteText,
                        onValueChange = { pasteText = it },
                        label = { Text("Or paste payload JSON") },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                    )
                    OutlinedButton(
                        onClick = { offerImport(pasteText) },
                        enabled = pasteText.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Import pasted payload") }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }

    pending?.let { share ->
        val already = share.scriptId in settings.scriptIds
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text("Import deployment?") },
            text = {
                Text(
                    "Name: ${share.name.ifBlank { "(unnamed)" }}\n" +
                        "Deployment: ...${share.scriptId.takeLast(8)}\n" +
                        "Auth key: " +
                        if (share.authKey.isNotBlank()) {
                            "included (replaces current key)"
                        } else {
                            "not included"
                        } +
                        if (already) {
                            "\nAlready saved; importing only " +
                                "updates the name/key."
                        } else {
                            ""
                        },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        vm.update { s ->
                            s.copy(
                                scriptIds = if (already) {
                                    s.scriptIds
                                } else {
                                    s.scriptIds + share.scriptId
                                },
                                scriptLabels = if (
                                    share.name.isNotBlank()
                                ) {
                                    s.scriptLabels +
                                        (share.scriptId to share.name)
                                } else {
                                    s.scriptLabels
                                },
                                authKey = share.authKey
                                    .ifBlank { s.authKey },
                                workerUrl = share.workerUrl
                                    .ifBlank { s.workerUrl },
                            )
                        }
                        notice = "Deployment imported. Test it in " +
                            "the Script tab."
                        pending = null
                    },
                ) { Text("Import") }
            },
            dismissButton = {
                TextButton(onClick = { pending = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun QrCameraPreview(
    onCode: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = context as? LifecycleOwner
    val executor = remember { Executors.newSingleThreadExecutor() }
    var delivered by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                ProcessCameraProvider.getInstance(context)
                    .get().unbindAll()
            }
            executor.shutdown()
        }
    }
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            val previewView = PreviewView(ctx)
            val future = ProcessCameraProvider.getInstance(ctx)
            future.addListener(
                {
                    val provider = runCatching { future.get() }
                        .getOrNull() ?: return@addListener
                    val preview = Preview.Builder().build().also {
                        it.setSurfaceProvider(
                            previewView.surfaceProvider,
                        )
                    }
                    val analysis = ImageAnalysis.Builder()
                        .setBackpressureStrategy(
                            ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST,
                        )
                        .build()
                    analysis.setAnalyzer(executor) { image ->
                        try {
                            if (!delivered) {
                                val text = decodeFrame(image)
                                if (text != null) {
                                    delivered = true
                                    // Deliver on the main thread:
                                    // the callback mutates Compose
                                    // state.
                                    previewView.post { onCode(text) }
                                }
                            }
                        } finally {
                            image.close()
                        }
                    }
                    if (lifecycleOwner != null) {
                        runCatching {
                            provider.unbindAll()
                            provider.bindToLifecycle(
                                lifecycleOwner,
                                CameraSelector.DEFAULT_BACK_CAMERA,
                                preview,
                                analysis,
                            )
                        }
                    }
                },
                ContextCompat.getMainExecutor(ctx),
            )
            previewView
        },
    )
}
