package com.gnet.app.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.gnet.app.ca.CaManager
import com.gnet.app.core.OutboundApi
import com.gnet.app.core.OutboundTestResult
import com.gnet.app.core.ProbeResult
import com.gnet.app.core.Probes
import com.gnet.app.core.RelayClient
import com.gnet.app.data.GNetSettings
import com.gnet.app.data.LogStore
import com.gnet.app.data.Outbound
import com.gnet.app.data.RemoteOutbound
import com.gnet.app.data.SettingsStore
import org.json.JSONObject
import com.gnet.app.service.ProxyService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class GNetViewModel(app: Application) : AndroidViewModel(app) {

    private val store = SettingsStore(app)
    val caManager = CaManager(app)

    val settings: StateFlow<GNetSettings> = store.settings.stateIn(
        viewModelScope, SharingStarted.Eagerly, GNetSettings(),
    )

    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy

    private val _probeResults = MutableStateFlow<List<ProbeResult>>(emptyList())
    val probeResults: StateFlow<List<ProbeResult>> = _probeResults

    private val _caFingerprint = MutableStateFlow<String?>(null)
    val caFingerprint: StateFlow<String?> = _caFingerprint

    init {
        viewModelScope.launch(Dispatchers.IO) {
            // Never let CA generation crash the app on launch; surface
            // the failure in Logs and leave the fingerprint unset.
            _caFingerprint.value = runCatching { caManager.caFingerprintSha256() }
                .onFailure { LogStore.log("ca", "CA generation failed: ${it.message}") }
                .getOrNull()
        }
    }

    fun update(transform: (GNetSettings) -> GNetSettings) {
        val new = transform(settings.value)
        viewModelScope.launch {
            store.save(new)
            ProxyService.applySettings(new)
        }
    }

    fun importConfig(json: String) {
        viewModelScope.launch {
            runCatching { store.importJson(json) }
                .onSuccess {
                    ProxyService.applySettings(it)
                    LogStore.log("config", "imported")
                }
                .onFailure { LogStore.log("config", "import failed: ${it.message}") }
        }
    }

    fun exportConfig(): String = settings.value.toJson().toString(2)

    fun testRelay() = runProbe("Testing relay…") {
        val relay = ProxyService.core?.relay ?: RelayClient(settings.value)
        listOf(Probes.testRelay(settings.value, relay))
    }

    fun testSniPool() = runProbe("Testing SNI pool…") {
        Probes.testSniPool(settings.value)
    }

    fun scanGoogleIps() = runProbe("Scanning Google IPs…") {
        Probes.scanGoogleIps(settings.value)
    }

    private fun runProbe(label: String, block: suspend () -> List<ProbeResult>) {
        if (_busy.value != null) return
        _busy.value = label
        viewModelScope.launch {
            _probeResults.value = withContext(Dispatchers.IO) {
                runCatching { block() }.getOrElse {
                    listOf(ProbeResult("error", false, 0, it.message ?: "failed"))
                }
            }
            _busy.value = null
        }
    }

    // ── KV outbound management ───────────────────────────────────────────

    private val _remoteOutbounds = MutableStateFlow<List<RemoteOutbound>?>(null)
    val remoteOutbounds: StateFlow<List<RemoteOutbound>?> = _remoteOutbounds

    private val _syncState = MutableStateFlow<String?>(null)
    /** Human-readable sync status / error for the Outbounds screen. */
    val syncState: StateFlow<String?> = _syncState

    private val _outboundTests = MutableStateFlow<Map<String, OutboundTestResult>>(emptyMap())
    val outboundTests: StateFlow<Map<String, OutboundTestResult>> = _outboundTests

    private fun outboundApi(): OutboundApi = OutboundApi(settings.value) {
        ProxyService.core?.relay ?: RelayClient(settings.value)
    }

    fun refreshOutbounds() {
        if (_busy.value != null) return
        _busy.value = "Syncing outbounds…"
        viewModelScope.launch {
            runCatching { outboundApi().list() }
                .onSuccess { remote ->
                    _remoteOutbounds.value = remote
                    _syncState.value =
                        "Synced ${remote.size} outbound(s) from KV · " +
                            java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
                                .format(java.util.Date())
                    mergeRemoteIntoSettings(remote)
                }
                .onFailure {
                    _syncState.value = "Sync failed: ${it.message}"
                    LogStore.log("admin", "list failed: ${it.message}")
                }
            _busy.value = null
        }
    }

    /** Keep the local selector/rules list in step with KV contents,
     *  preserving local-only entries (direct, inline). */
    private fun mergeRemoteIntoSettings(remote: List<RemoteOutbound>) {
        val remoteIds = remote.map { it.id }.toSet()
        update { s ->
            val localOnly = s.outbounds.filter {
                it.id !in remoteIds && (it.id == "direct" || it.inlineJson != null)
            }
            val merged = localOnly + remote
                .filter { it.id != "direct" }
                .map { Outbound(it.id, "${it.id} (${it.type})") }
            s.copy(
                outbounds = merged.ifEmpty { s.outbounds },
                selectedOutboundId =
                    if (merged.any { it.id == s.selectedOutboundId })
                        s.selectedOutboundId else "direct",
            )
        }
    }

    fun upsertOutbound(data: JSONObject, onDone: (Boolean) -> Unit) {
        _busy.value = "Saving outbound…"
        viewModelScope.launch {
            val ok = runCatching { outboundApi().upsert(data) }
                .onSuccess {
                    _syncState.value =
                        "Saved. KV changes may take ~a minute to apply everywhere."
                }
                .onFailure { _syncState.value = "Save failed: ${it.message}" }
                .isSuccess
            _busy.value = null
            onDone(ok)
            if (ok) refreshOutbounds()
        }
    }

    fun deleteOutbound(id: String) {
        _busy.value = "Deleting outbound…"
        viewModelScope.launch {
            runCatching { outboundApi().delete(id) }
                .onSuccess {
                    _syncState.value =
                        "Deleted. KV changes may take ~a minute to apply everywhere."
                    if (settings.value.selectedOutboundId == id) {
                        update { it.copy(selectedOutboundId = "direct") }
                    }
                }
                .onFailure { _syncState.value = "Delete failed: ${it.message}" }
            _busy.value = null
            refreshOutbounds()
        }
    }

    fun testOutbound(id: String) {
        viewModelScope.launch {
            val result = runCatching { outboundApi().test(id) }
                .getOrElse {
                    OutboundTestResult(false, null, null, it.message)
                }
            _outboundTests.value = _outboundTests.value + (id to result)
            LogStore.log(
                "admin",
                "test '$id': ok=${result.ok} status=${result.status} " +
                    "ms=${result.ms} error=${result.error}",
            )
        }
    }

    fun regenerateCa() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                caManager.regenerate()
                caManager.caFingerprintSha256()
            }.onSuccess {
                _caFingerprint.value = it
                LogStore.log("ca", "CA regenerated — reinstall the new certificate")
            }.onFailure {
                _caFingerprint.value = null
                LogStore.log("ca", "CA regeneration failed: ${it.message}")
            }
        }
    }
}
