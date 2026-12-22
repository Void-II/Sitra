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
import com.gnet.app.data.FrontingGroup
import com.gnet.app.data.GNetSettings
import com.gnet.app.data.LogStore
import com.gnet.app.data.Outbound
import com.gnet.app.data.RemoteOutbound
import com.gnet.app.data.SCRIPT_DIRECT_ID
import com.gnet.app.data.SCRIPT_DIRECT_OUTBOUND
import com.gnet.app.data.SettingsStore
import org.json.JSONObject
import com.gnet.app.service.ProxyService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class GNetViewModel(app: Application) : AndroidViewModel(app) {

    private val store = SettingsStore(app)
    // Lazy: constructing CaManager installs BouncyCastle; keep it off
    // the first-frame path until CA state is actually needed.
    val caManager: CaManager by lazy { CaManager(app) }

    private val _settings = MutableStateFlow(GNetSettings())
    val settings: StateFlow<GNetSettings> = _settings
    private var saveJob: Job? = null
    @Volatile private var localEditAtMs = 0L

    private val _busy = MutableStateFlow<String?>(null)
    val busy: StateFlow<String?> = _busy

    private val _probeResults = MutableStateFlow<List<ProbeResult>>(emptyList())
    val probeResults: StateFlow<List<ProbeResult>> = _probeResults

    private val _caFingerprint = MutableStateFlow<String?>(null)
    val caFingerprint: StateFlow<String?> = _caFingerprint

    /** null = not checked yet; true/false = CA in Android trust store. */
    private val _caInstalled = MutableStateFlow<Boolean?>(null)
    val caInstalled: StateFlow<Boolean?> = _caInstalled

    /** Result of the local MITM chain self-test (Settings CA card). */
    private val _caSelfTest = MutableStateFlow<String?>(null)
    val caSelfTest: StateFlow<String?> = _caSelfTest

    fun testMitm() {
        _caSelfTest.value = "Testing…"
        viewModelScope.launch(Dispatchers.IO) {
            _caSelfTest.value = runCatching { caManager.selfTestMitm() }
                .getOrElse { "MITM self-test FAILED: ${it.message}" }
            _caInstalled.value = runCatching { caManager.isCaInstalled() }
                .getOrDefault(false)
        }
    }

    fun refreshCaInstalled() {
        viewModelScope.launch(Dispatchers.IO) {
            _caInstalled.value = runCatching { caManager.isCaInstalled() }
                .getOrDefault(false)
        }
    }

    init {
        viewModelScope.launch {
            store.settings.collect { persisted ->
                // Don't let a stale persisted emission overwrite a
                // newer optimistic local edit still being debounced.
                if (System.currentTimeMillis() - localEditAtMs > 1_000) {
                    _settings.value = persisted
                }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            // Never let CA generation crash the app on launch; surface
            // the failure in Logs and leave the fingerprint unset.
            _caFingerprint.value = runCatching { caManager.caFingerprintSha256() }
                .onFailure { LogStore.log("ca", "CA generation failed: ${it.message}") }
                .getOrNull()
            _caInstalled.value = runCatching { caManager.isCaInstalled() }
                .getOrDefault(false)
        }
    }

    fun update(transform: (GNetSettings) -> GNetSettings) {
        // Optimistic: UI reflects the change immediately; persistence
        // (JSON + KeyStore encrypt + DataStore edit) is debounced so
        // rapid toggles/slider drags don't queue a write per change.
        val new = transform(settings.value)
        if (new == settings.value) return
        _settings.value = new
        localEditAtMs = System.currentTimeMillis()
        ProxyService.applySettings(new)
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(300)
            store.save(new)
        }
    }

    fun importConfig(json: String) {
        viewModelScope.launch {
            runCatching { store.importJson(json) }
                .onSuccess {
                    _settings.value = it
                    localEditAtMs = System.currentTimeMillis()
                    ProxyService.applySettings(it)
                    LogStore.log("config", "imported")
                }
                .onFailure { LogStore.log("config", "import failed: ${it.message}") }
        }
    }

    fun exportConfig(): String = settings.value.toJson().toString(2)

    /** Relay self-test results (Settings diagnostics dialog). */
    private val _relaySelfTest =
        MutableStateFlow<List<ProbeResult>?>(null)
    val relaySelfTest: StateFlow<List<ProbeResult>?> = _relaySelfTest
    private val _relaySelfTesting = MutableStateFlow(false)
    val relaySelfTesting: StateFlow<Boolean> = _relaySelfTesting

    fun testRelayPaths() {
        if (_relaySelfTesting.value) return
        _relaySelfTesting.value = true
        _relaySelfTest.value = null
        viewModelScope.launch {
            val relay = ProxyService.core?.relay
                ?: RelayClient(settings.value)
            _relaySelfTest.value = runCatching {
                Probes.testRelayPaths(settings.value, relay)
            }.getOrElse {
                listOf(ProbeResult("self-test", false, 0,
                    it.message ?: "failed"))
            }
            _relaySelfTesting.value = false
        }
    }

    fun dismissRelaySelfTest() { _relaySelfTest.value = null }

    fun testRelay() = runProbe("Testing relay…") {
        val relay = ProxyService.core?.relay ?: RelayClient(settings.value)
        listOf(Probes.testRelay(settings.value, relay))
    }

    fun testSniPool() {
        testSniList(settings.value.sniPool)
    }

    // ── SNI testing (editor + inline pool results) ───────────────────────

    private val _sniResults =
        MutableStateFlow<Map<String, ProbeResult>>(emptyMap())
    val sniResults: StateFlow<Map<String, ProbeResult>> = _sniResults

    private val _sniTesting = MutableStateFlow(false)
    val sniTesting: StateFlow<Boolean> = _sniTesting

    /** Drop SNI test results (inline pool section Clear). */
    fun clearSniResults() {
        _sniResults.value = emptyMap()
    }

    /** Probe an arbitrary SNI list (e.g. unsaved editor rows) in parallel. */
    fun testSniList(list: List<String>) {
        val targets = list.map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }.distinct()
        if (targets.isEmpty() || _sniTesting.value) return
        _sniTesting.value = true
        viewModelScope.launch {
            val results = withContext(Dispatchers.IO) {
                coroutineScope {
                    targets.map { sni ->
                        async { Probes.probeSni(settings.value.googleIp, sni) }
                    }.awaitAll()
                }
            }
            _sniResults.value = results.associateBy { it.target }
            _probeResults.value = results
            results.forEach {
                LogStore.log(
                    "test-sni",
                    "${it.target}: " +
                        if (it.ok) "OK ${it.latencyMs}ms" else "FAIL (${it.detail})",
                )
            }
            _sniTesting.value = false
        }
    }

    // ── Per-account (script) testing ─────────────────────────────────────

    private val _scriptTests =
        MutableStateFlow<Map<String, ProbeResult>>(emptyMap())
    val scriptTests: StateFlow<Map<String, ProbeResult>> = _scriptTests

    private val _scriptTesting = MutableStateFlow<Set<String>>(emptySet())
    val scriptTesting: StateFlow<Set<String>> = _scriptTesting

    /** Relay probe pinned to a single deployment ID. */
    fun testScript(id: String) {
        if (id in _scriptTesting.value) return
        _scriptTesting.value = _scriptTesting.value + id
        viewModelScope.launch {
            val pinned = settings.value.copy(scriptIds = listOf(id))
            val result = withContext(Dispatchers.IO) {
                runCatching { Probes.testRelay(pinned, RelayClient(pinned)) }
                    .getOrElse {
                        ProbeResult("relay", false, 0, it.message ?: "failed")
                    }
            }
            _scriptTests.value = _scriptTests.value + (id to result)
            _scriptTesting.value = _scriptTesting.value - id
            LogStore.log(
                "test-script",
                "${id.take(8)}…: " +
                    if (result.ok) "OK ${result.latencyMs}ms"
                    else "FAIL (${result.detail})",
            )
        }
    }

    // ── Google IP scan / auto-detect ─────────────────────────────────────

    private val _ipScanResults =
        MutableStateFlow<List<ProbeResult>>(emptyList())
    val ipScanResults: StateFlow<List<ProbeResult>> = _ipScanResults

    /** (done, total) while a scan runs; null when idle. */
    private val _ipScanProgress = MutableStateFlow<Pair<Int, Int>?>(null)
    val ipScanProgress: StateFlow<Pair<Int, Int>?> = _ipScanProgress

    private val _googleIpMessage = MutableStateFlow<String?>(null)
    val googleIpMessage: StateFlow<String?> = _googleIpMessage

    /** Drop IP scan results (scan card Clear). */
    fun clearIpScanResults() {
        _ipScanResults.value = emptyList()
    }

    fun scanGoogleIps() {
        if (_ipScanProgress.value != null) return
        _ipScanProgress.value = 0 to Probes.GOOGLE_FRONTEND_IPS.size
        _googleIpMessage.value = null
        viewModelScope.launch {
            val results = runCatching {
                Probes.scanGoogleIps(settings.value) { done, total ->
                    _ipScanProgress.value = done to total
                }
            }.getOrElse {
                listOf(ProbeResult("error", false, 0, it.message ?: "failed"))
            }
            _ipScanResults.value = results
            _probeResults.value = results
            _ipScanProgress.value = null
        }
    }

    /** Resolve www.google.com and pin the result as googleIp. */
    fun autoDetectGoogleIp() {
        if (_ipScanProgress.value != null) return
        _googleIpMessage.value = "Resolving www.google.com…"
        viewModelScope.launch {
            val ip = withContext(Dispatchers.IO) {
                Probes.autoDetectGoogleIp()
            }
            if (ip != null) {
                update { it.copy(googleIp = ip) }
                _googleIpMessage.value =
                    "Auto-detected $ip and saved as the Google IP. " +
                        "If DNS is poisoned/filtered this address can " +
                        "be wrong — prefer Scan IPs and pick a fast, " +
                        "working result."
                LogStore.log("scan-ips", "auto-detected googleIp=$ip")
            } else {
                _googleIpMessage.value =
                    "Could not resolve www.google.com — DNS may be " +
                        "poisoned or blocked. Try Scan IPs instead."
                LogStore.log("scan-ips", "auto-detect failed")
            }
        }
    }

    // ── Fronting groups ──────────────────────────────────────────────────

    private val _frontingTests =
        MutableStateFlow<Map<String, ProbeResult>>(emptyMap())
    val frontingTests: StateFlow<Map<String, ProbeResult>> = _frontingTests

    private val _frontingTesting = MutableStateFlow<Set<String>>(emptySet())
    val frontingTesting: StateFlow<Set<String>> = _frontingTesting

    private val _frontingMessage = MutableStateFlow<String?>(null)
    val frontingMessage: StateFlow<String?> = _frontingMessage

    fun testFrontingGroup(group: FrontingGroup) {
        if (group.name in _frontingTesting.value) return
        _frontingTesting.value = _frontingTesting.value + group.name
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { Probes.testFrontingGroup(group) }
                    .getOrElse {
                        ProbeResult(
                            group.name, false, 0, it.message ?: "failed",
                        )
                    }
            }
            _frontingTests.value = _frontingTests.value +
                (group.name to result)
            _frontingTesting.value = _frontingTesting.value - group.name
            LogStore.log(
                "fronting",
                "${group.name}: " +
                    if (result.ok) "OK ${result.latencyMs}ms (${result.detail})"
                    else "FAIL (${result.detail})",
            )
        }
    }

    /** DNS-resolve the group's front SNI and pin it as frontIp. */
    fun reResolveFrontingGroup(group: FrontingGroup) {
        if (group.name in _frontingTesting.value) return
        _frontingTesting.value = _frontingTesting.value + group.name
        _frontingMessage.value = null
        viewModelScope.launch {
            val ip = withContext(Dispatchers.IO) {
                Probes.resolveHost(group.frontSni)
            }
            _frontingTesting.value = _frontingTesting.value - group.name
            if (ip != null) {
                update { s ->
                    s.copy(
                        frontingGroups = s.frontingGroups.map {
                            if (it.name == group.name) {
                                it.copy(frontIp = ip)
                            } else it
                        },
                    )
                }
                _frontingMessage.value =
                    "${group.name}: ${group.frontSni} → $ip (pinned)"
                LogStore.log(
                    "fronting",
                    "${group.name}: re-resolved ${group.frontSni} → $ip",
                )
            } else {
                _frontingMessage.value =
                    "${group.name}: could not resolve ${group.frontSni} " +
                        "(DNS may be poisoned/blocked)"
                LogStore.log(
                    "fronting",
                    "${group.name}: resolve ${group.frontSni} failed",
                )
            }
        }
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
                it.id !in remoteIds && it.id != "direct" &&
                    it.id != SCRIPT_DIRECT_ID && it.inlineJson != null
            }
            // Built-ins are pinned regardless of KV contents. The old
            // merge dropped "direct" when KV contained it (excluded
            // from localOnly as remote, then filtered from remote).
            val builtIns = listOf(
                Outbound("direct", "Direct (Worker fetch)"),
                SCRIPT_DIRECT_OUTBOUND,
            )
            val merged = builtIns + localOnly + remote
                .filter { it.id != "direct" && it.id != SCRIPT_DIRECT_ID }
                .map { Outbound(it.id, "${it.id} (${it.type})") }
            s.copy(
                outbounds = merged.ifEmpty { s.outbounds },
                selectedOutboundId =
                    if (s.selectedOutboundId == SCRIPT_DIRECT_ID ||
                        merged.any { it.id == s.selectedOutboundId })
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
            // Built-in pseudo-outbound: probe through the relay pinned to it.
            val result = if (id == SCRIPT_DIRECT_ID) {
                runCatching {
                    val relay = ProxyService.core?.relay
                        ?: RelayClient(settings.value)
                    val probe = Probes.testRelay(
                        settings.value.copy(selectedOutboundId = id), relay,
                    )
                    OutboundTestResult(
                        probe.ok, if (probe.ok) 200 else null,
                        probe.latencyMs, if (probe.ok) null else probe.detail,
                    )
                }.getOrElse { OutboundTestResult(false, null, null, it.message) }
            } else runCatching { outboundApi().test(id) }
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

    /** Test every given outbound; results land in [outboundTests]. */
    fun testAllOutbounds(ids: List<String>, onDone: () -> Unit = {}) {
        if (ids.isEmpty() || _busy.value != null) return
        viewModelScope.launch {
            ids.forEachIndexed { index, id ->
                _busy.value = "Testing $id (${index + 1}/${ids.size})…"
                val result = runCatching { outboundApi().test(id) }
                    .getOrElse {
                        OutboundTestResult(false, null, null, it.message)
                    }
                _outboundTests.value = _outboundTests.value + (id to result)
                LogStore.log(
                    "admin",
                    "test '$id': ok=${result.ok} ms=${result.ms} " +
                        "error=${result.error}",
                )
            }
            _busy.value = null
            onDone()
        }
    }

    fun regenerateCa() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                caManager.regenerate()
                caManager.caFingerprintSha256()
            }.onSuccess {
                _caFingerprint.value = it
                _caInstalled.value = false
                LogStore.log("ca", "CA regenerated — reinstall the new certificate")
            }.onFailure {
                _caFingerprint.value = null
                LogStore.log("ca", "CA regeneration failed: ${it.message}")
            }
        }
    }
}
