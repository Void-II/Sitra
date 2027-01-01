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
import com.gnet.app.data.PerfLog
import com.gnet.app.data.RemoteOutbound
import com.gnet.app.data.SCRIPT_DIRECT_ID
import com.gnet.app.data.SCRIPT_DIRECT_OUTBOUND
import com.gnet.app.data.SettingsStore
import com.gnet.app.data.StatsStore
import org.json.JSONObject
import com.gnet.app.service.ProxyService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Health of the relay path while connected, from the automatic
 *  connection test / periodic ping. IDLE = disconnected (shield
 *  neutral); TESTING = first test after connect still in flight
 *  (shield neutral + spinner); OK = last ping succeeded (green);
 *  FAILED = last ping failed (red). Periodic re-pings keep the
 *  previous OK/FAILED color until their result lands. */
enum class ConnectionHealth { IDLE, TESTING, OK, FAILED }

data class ConnectionPingState(
    val health: ConnectionHealth = ConnectionHealth.IDLE,
    val latencyMs: Long? = null,
    val pinging: Boolean = false,
)

/** Auto-ping cadence while connected: one lightweight relay request
 *  per interval, counted from the previous ping completing. */
private const val CONNECTION_PING_INTERVAL_MS = 30_000L

/**
 * Latest settings as the UI sees them, mirrored by [GNetViewModel]
 * on every load/edit. Lets process-level consumers (the downloader
 * engine, wired in GNetApp) read current settings without running
 * a second DataStore collector that re-parses the settings JSON
 * and re-decrypts the admin key on every change.
 */
object CurrentSettings {
    @Volatile
    var value: GNetSettings = GNetSettings()
}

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

    /** Automatic connection test + periodic ping while connected;
     *  drives the VPN card shield color and relay-ping value. Kept
     *  apart from [probeResults] so the 30s ping never clobbers
     *  SNI/scan results the user is looking at on another tab. */
    private val _connectionPing = MutableStateFlow(ConnectionPingState())
    val connectionPing: StateFlow<ConnectionPingState> = _connectionPing
    private var connectionPingJob: Job? = null
    // Bumped on every connect/disconnect so a ping that was in
    // flight across a disconnect (blocking IO ignores cancellation)
    // cannot publish a stale result over the reset state.
    private var connectionPingGeneration = 0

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

    // ── Connection test / auto-ping while connected ─────────────────────

    private fun startConnectionPing() {
        if (connectionPingJob?.isActive == true) return
        val generation = ++connectionPingGeneration
        _connectionPing.value =
            ConnectionPingState(health = ConnectionHealth.TESTING)
        connectionPingJob = viewModelScope.launch {
            while (true) {
                pingConnection(generation)
                delay(CONNECTION_PING_INTERVAL_MS)
            }
        }
    }

    private fun stopConnectionPing() {
        connectionPingGeneration++
        connectionPingJob?.cancel()
        connectionPingJob = null
        // Shield/ping back to neutral on disconnect.
        _connectionPing.value = ConnectionPingState()
    }

    /**
     * One connection-test ping: the existing relay probe
     * ([Probes.testRelay], single example.com fetch through the
     * running core's relay path, cache bypassed). Skipped when a
     * ping is already in flight, so the periodic loop and the
     * manual Ping button can never stack requests.
     */
    private suspend fun pingConnection(generation: Int) {
        if (_connectionPing.value.pinging) return
        _connectionPing.value =
            _connectionPing.value.copy(pinging = true)
        val result = withContext(Dispatchers.IO) {
            runCatching {
                val relay = ProxyService.core?.relay
                    ?: RelayClient(settings.value)
                Probes.testRelay(settings.value, relay)
            }.getOrElse {
                ProbeResult("relay", false, 0, it.message ?: "failed")
            }
        }
        if (generation != connectionPingGeneration ||
            !StatsStore.stats.value.running
        ) {
            return
        }
        val previous = _connectionPing.value.health
        val health = if (result.ok) ConnectionHealth.OK
            else ConnectionHealth.FAILED
        _connectionPing.value = ConnectionPingState(
            health = health,
            latencyMs = if (result.ok) result.latencyMs else null,
            pinging = false,
        )
        // Log the first result and health changes only; a steady
        // 30s OK would otherwise push real entries out of the
        // 500-line log ring.
        if (health != previous) {
            LogStore.log(
                "connection-test",
                if (result.ok) {
                    "OK ${result.latencyMs}ms (${result.detail})"
                } else {
                    "FAIL (${result.detail})"
                },
            )
        }
    }

    // CA state loads lazily on first need (VPN tab warning / CA
    // section), not in init: generating/loading the CA and scanning
    // AndroidCAStore (every system cert, encoded-compared) competed
    // with first frame, and init + the VPN tab each ran the scan.
    // Single-flight + a short throttle keep tab revisits cheap;
    // [force] (the CA section's "Check again") always rechecks.
    private val caCheckInFlight =
        java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var caCheckedAtMs = 0L
    @Volatile private var caFingerprintLoaded = false

    fun refreshCaInstalled(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && _caInstalled.value != null &&
            now - caCheckedAtMs < 15_000
        ) {
            return
        }
        if (!caCheckInFlight.compareAndSet(false, true)) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (!caFingerprintLoaded) {
                    // Never let CA generation crash the app;
                    // surface the failure in Logs and leave the
                    // fingerprint unset.
                    _caFingerprint.value = runCatching {
                        caManager.caFingerprintSha256()
                    }.onFailure {
                        LogStore.log(
                            "ca",
                            "CA generation failed: ${it.message}",
                        )
                    }.getOrNull()
                    caFingerprintLoaded = true
                }
                _caInstalled.value =
                    runCatching { caManager.isCaInstalled() }
                        .getOrDefault(false)
                caCheckedAtMs = System.currentTimeMillis()
            } finally {
                caCheckInFlight.set(false)
            }
        }
    }

    /** [perf] hook for the bottom nav (App.kt): one line per
     *  switch in Logs, via the coalesced LogStore. */
    fun onTabSelected(tab: String) = PerfLog.tabSwitch(tab)

    init {
        val initStartedNs = PerfLog.nowNs()
        var firstSettingsLogged = false
        viewModelScope.launch {
            // flowOn(IO): the settings flow's map parses the stored
            // JSON and KeyStore-decrypts the admin key; collecting
            // it on the main dispatcher did that work on the UI
            // thread at startup and on every persisted change.
            store.settings.flowOn(Dispatchers.IO)
                .collect { persisted ->
                    // Don't let a stale persisted emission overwrite
                    // a newer optimistic local edit still being
                    // debounced.
                    if (System.currentTimeMillis() - localEditAtMs >
                        1_000
                    ) {
                        _settings.value = persisted
                        CurrentSettings.value = persisted
                        if (!firstSettingsLogged) {
                            firstSettingsLogged = true
                            PerfLog.since(
                                "settings first load " +
                                    "(parse+decrypt, IO)",
                                initStartedNs,
                            )
                        }
                    }
                }
        }
        // Connection test on VPN/proxy start, then auto-ping every
        // CONNECTION_PING_INTERVAL_MS until disconnect. Lives in the
        // ViewModel (not the VPN tab) so tab switches don't stop it.
        // The first emission also covers opening the UI while the
        // service is already running.
        viewModelScope.launch {
            // Distinct running slice only: collecting the whole
            // Stats object woke this (main-dispatcher) collector on
            // every counter publish while traffic flowed.
            StatsStore.stats.map { it.running }
                .distinctUntilChanged()
                .collect { running ->
                    if (running) startConnectionPing()
                    else stopConnectionPing()
                }
        }
    }

    fun update(transform: (GNetSettings) -> GNetSettings) {
        // Optimistic: UI reflects the change immediately; persistence
        // (JSON + KeyStore encrypt + DataStore edit) is debounced so
        // rapid toggles/slider drags don't queue a write per change.
        val new = transform(settings.value)
        if (new == settings.value) return
        _settings.value = new
        CurrentSettings.value = new
        localEditAtMs = System.currentTimeMillis()
        ProxyService.applySettings(new)
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(300)
            // Explicit IO: save() serializes JSON and KeyStore-
            // encrypts the admin key; don't rely on DataStore's
            // internal dispatcher for that work.
            withContext(Dispatchers.IO) { store.save(new) }
        }
    }

    fun importConfig(json: String) {
        viewModelScope.launch {
            // JSON parse + encrypt + DataStore write off main.
            runCatching {
                withContext(Dispatchers.IO) { store.importJson(json) }
            }
                .onSuccess {
                    _settings.value = it
                    CurrentSettings.value = it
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

    fun testRelay() {
        if (StatsStore.stats.value.running) {
            // Connected: manual Ping is an immediate connection-test
            // ping (updates shield + ms, skipped if one is in
            // flight) instead of a separate probe.
            val generation = connectionPingGeneration
            viewModelScope.launch { pingConnection(generation) }
        } else {
            runProbe("Testing relay…") {
                val relay = ProxyService.core?.relay
                    ?: RelayClient(settings.value)
                listOf(Probes.testRelay(settings.value, relay))
            }
        }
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
                        s.selectedOutboundId else SCRIPT_DIRECT_ID,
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
                        update {
                            it.copy(
                                selectedOutboundId = SCRIPT_DIRECT_ID,
                            )
                        }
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
                caFingerprintLoaded = true
                _caInstalled.value = false
                caCheckedAtMs = System.currentTimeMillis()
                LogStore.log("ca", "CA regenerated — reinstall the new certificate")
            }.onFailure {
                _caFingerprint.value = null
                LogStore.log("ca", "CA regeneration failed: ${it.message}")
            }
        }
    }
}
