package com.gnet.app.data

import org.json.JSONArray
import org.json.JSONObject

enum class Mode { APPS_SCRIPT, DIRECT }

/** Built-in pseudo-outbound: Apps Script fetches the target itself
 *  (UrlFetchApp), bypassing the Worker. Envelope flag `d:1`. */
const val SCRIPT_DIRECT_ID = "script-direct"
val SCRIPT_DIRECT_OUTBOUND = Outbound(SCRIPT_DIRECT_ID, "Apps Script direct")

/** An outbound as known by the app. Definitions (proxy/VLESS credentials)
 *  live in the Cloudflare Worker; the app normally stores only id + label
 *  and sends the id as envelope field `o`. [inlineJson] is the advanced
 *  escape hatch: a full outbound object sent inline (passes through Google,
 *  personal use only). */
data class Outbound(
    val id: String,
    val label: String,
    val inlineJson: String? = null,
)

/** Per-domain outbound rule. [pattern] is a suffix match: "example.com"
 *  matches example.com and *.example.com; "*.example.com" same; "*" = all. */
data class DomainRule(
    val pattern: String,
    val outboundId: String,
) {
    fun matches(host: String): Boolean {
        val p = pattern.trim().lowercase().removePrefix("*.")
        if (p == "*" || p.isEmpty()) return true
        val h = host.lowercase()
        return h == p || h.endsWith(".$p")
    }
}

/**
 * An outbound as stored in Cloudflare KV and returned by the management
 * API. Secrets (password, uuid) come back masked from the Worker; when
 * editing, a blank secret field means "keep the stored value" only if the
 * backend supports it — the form warns to re-enter secrets on edit.
 * Types: "direct", "http-proxy", "socks5", "vless-ws".
 */
data class RemoteOutbound(
    val id: String,
    val type: String,
    val host: String? = null,
    val port: Int? = null,
    val username: String? = null,
    val passwordMasked: String? = null,
    val url: String? = null,
    val uuidMasked: String? = null,
    /** Original vless link address (display only; URL dials host). */
    val address: String? = null,
) {
    val summary: String
        get() = when (type) {
            "vless-ws" -> (url ?: "vless-ws") +
                (address?.let { " via $it" } ?: "")
            "direct" -> "Worker fetch"
            else -> buildString {
                username?.takeIf { it.isNotBlank() }?.let { append(it).append('@') }
                append(host ?: "?")
                port?.let { append(':').append(it) }
            }
        }

    companion object {
        fun fromJson(o: JSONObject): RemoteOutbound = RemoteOutbound(
            id = o.optString("id"),
            type = o.optString("type", "direct"),
            host = o.optString("host").ifBlank { null },
            port = if (o.has("port") && !o.isNull("port")) o.optInt("port") else null,
            username = o.optString("username").ifBlank { null },
            passwordMasked = o.optString("password").ifBlank { null },
            url = o.optString("url").ifBlank { null },
            uuidMasked = o.optString("uuid").ifBlank { null },
            address = o.optString("address").ifBlank { null },
        )
    }
}

/** A domain-fronting group for direct mode: hosts in [domains] are reached
 *  by TLS to [frontIp] (or the configured Google IP) with SNI [frontSni],
 *  real host only in the HTTP Host header inside the tunnel. */
data class FrontingGroup(
    val name: String,
    val domains: List<String>,
    val frontSni: String,
    val frontIp: String? = null,
    val enabled: Boolean = true,
) {
    fun matches(host: String): Boolean =
        domains.any { DomainRule(it, "").matches(host) }
}

data class GNetSettings(
    val mode: Mode = Mode.APPS_SCRIPT,
    val scriptIds: List<String> = emptyList(),
    val authKey: String = "",
    val googleIp: String = "216.239.38.120",
    val sniPool: List<String> = DEFAULT_SNI_POOL,
    /** Pinned SNI domain; "" = rotate the whole pool per connection. */
    val selectedSni: String = "",
    val httpPort: Int = 8085,
    val socksPort: Int = 8086,
    /** Hotspot sharing: listen on 0.0.0.0 instead of 127.0.0.1. */
    val listenAll: Boolean = false,
    /** "host:port" of an upstream SOCKS5 (e.g. local Xray) for raw TCP. */
    val upstreamSocks: String = "",
    val parallelRelay: Boolean = false,
    val cacheEnabled: Boolean = true,
    val vpnMode: Boolean = true,
    val outbounds: List<Outbound> = listOf(
        Outbound("direct", "Direct (Worker fetch)"),
        Outbound(SCRIPT_DIRECT_ID, "Apps Script direct"),
    ),
    /** Default exit for new installs / unset selection: Apps Script
     *  direct (no Worker needed). A stored user selection is kept. */
    val selectedOutboundId: String = SCRIPT_DIRECT_ID,
    val domainRules: List<DomainRule> = emptyList(),
    val frontingGroups: List<FrontingGroup> = DEFAULT_FRONTING_GROUPS,
    /** Worker base URL for direct outbound management (fallback path). */
    val workerUrl: String = "",
    /** Admin key for outbound management API. Separate from authKey.
     *  Stored encrypted at rest (see SettingsStore); never exported. */
    val adminKey: String = "",
    /** true = manage outbounds via Apps Script envelope (preferred,
     *  workers.dev may be filtered); false = direct HTTPS to Worker. */
    val manageViaScript: Boolean = true,
    /** null = follow system theme; true/false = forced dark/light. */
    val darkMode: Boolean? = null,
    /** Custom display names for deployment IDs (id -> label). */
    val scriptLabels: Map<String, String> = emptyMap(),
    /** Start the proxy/VPN automatically when the app opens. */
    val autoConnect: Boolean = false,
    /** Google-owned hosts bypass MITM and raw-pipe to the pinned Google
     *  IP. Android apps don't trust user CAs, so MITMing Google domains
     *  only breaks them; their SNI passes DPI directly anyway. */
    val googlePipe: Boolean = true,
    // NOTE: v0.5.1-v0.6.0 learned MITM-bypass hosts were removed in
    // v0.6.1 (they masked the real leaf-issuer bug). The old
    // "mitmBypassHosts" JSON key is no longer read or written, so any
    // previously learned hosts are cleared on first load.
    // ── v0.6.0 traffic shaping (mhrv-rs inspired) ──
    /** Reject CONNECT/TLS to known DoH hosts; browsers fall back to TUN DNS. */
    val blockDoh: Boolean = true,
    /** Drop UDP/443 in TUN; apps fall back to TCP/443 instantly. */
    val blockQuic: Boolean = true,
    /** Drop STUN/TURN UDP ports in TUN; WebRTC falls back to TCP TURN. */
    val blockStun: Boolean = true,
    /** Route YouTube via MITM+relay instead of googlePipe (restricted mode). */
    val youtubeViaRelay: Boolean = false,
    /** Never MITM/relay these hosts (exact or suffix); raw pipe, first. */
    val passthroughHosts: List<String> = emptyList(),
    /** Apps Script daily quota assumption per account (items/day). */
    val quotaPerDay: Int = 20_000,
    /** Answer CORS preflights locally with 204 instead of relaying. */
    val corsPreflightLocal: Boolean = true,
    /** Random _pad field in relay envelopes (DPI length defense, +bandwidth). */
    val envelopePadding: Boolean = false,
    /** Normalize X/Twitter GraphQL URLs for cache-key hit rate. */
    val normalizeXGraphql: Boolean = true,
    /** Experimental full tunnel via Worker Durable Objects (no MITM). */
    val tunnelEnabled: Boolean = false,
    /** On relay failure/timeout via a Worker outbound, retry GET/HEAD
     *  once as Apps Script direct (script fetches, no Worker). */
    val relayFallbackScriptDirect: Boolean = true,
    /** Web-request timeout (seconds) for relayed browsing: sent as
     *  envelope `ft` (Worker clamps 1-120s); UI/fromJson clamp 5-120.
     *  Telegram (fixed 55s) and downloads keep their own timeouts. */
    val webTimeoutSec: Int = 20,
    // ── v0.7.0 appearance ──
    /** Material You dynamic color (Android 12+; ignored below).
     *  Takes precedence over [accentSeed] when on. */
    val dynamicColor: Boolean = false,
    /** Legacy accent seed as ARGB long; unread since v0.9.0, kept
     *  only so old stored JSON round-trips. Use [accentSeed]. */
    val accentColor: Long = 0L,
    /** Pure-black surfaces in dark theme (AMOLED); no effect in light. */
    val amoled: Boolean = false,
    /** Accent seed as "#RRGGBB" hex (preset or custom); "" = default
     *  monochrome scheme. Ignored while [dynamicColor] is on. */
    val accentSeed: String = "",
    /** Cloudflare Workers free-plan requests/day assumption. */
    val cfQuotaPerDay: Int = 100_000,
    /** Per-utility "Use Sitra" switch (Utilities tab): true routes
     *  the utility's network calls through the relay envelope,
     *  false connects directly from the app. Missing = true (first
     *  run). Persisted authoritatively in its own DataStore key by
     *  SettingsStore.setUtilityUseGnet; the copy in this JSON is
     *  legacy/export only, so stale whole-settings saves can never
     *  flip a switch back on. */
    val utilityUseGnet: Map<String, Boolean> = emptyMap(),
    /** Preload the embedded Python/Telethon module once, idle after
     *  launch, so first Telegram open does not pay interpreter +
     *  import cost. Default ON; turning it off only takes effect on
     *  the next process start (Python cannot be unloaded). */
    val pythonPreload: Boolean = true,
    /** One-time VPN-tab setup card discarded; never shown again
     *  once true (hot/plain persisted flag). */
    val setupCardDismissed: Boolean = false,
    /** UI language: "en" or "fa" (Persian, RTL). Default English;
     *  a stored choice is kept across updates. */
    val language: String = "en",
) {
    fun useGnetFor(utility: String): Boolean =
        utilityUseGnet[utility] ?: true

    /** Display name for a deployment: custom label or "Account NN". */
    fun scriptLabel(id: String, index: Int): String =
        scriptLabels[id]?.takeIf { it.isNotBlank() }
            ?: "Account %02d".format(index + 1)

    fun outboundFor(host: String): Outbound {
        val rule = domainRules.firstOrNull { it.matches(host) }
        val id = rule?.outboundId ?: selectedOutboundId
        if (id == SCRIPT_DIRECT_ID) return SCRIPT_DIRECT_OUTBOUND
        return outbounds.firstOrNull { it.id == id }
            ?: Outbound(id, id)
    }

    /** Display label for any outbound id, incl. the built-in pseudo one. */
    fun outboundLabel(id: String): String =
        if (id == SCRIPT_DIRECT_ID) "Apps Script direct"
        else outbounds.firstOrNull { it.id == id }?.label ?: id

    /**
     * Selector list: built-ins ("direct" Worker fetch and Apps Script
     * direct) are ALWAYS pinned first, even if a KV sync dropped them
     * from [outbounds] (v0.6.x bug: KV containing "direct" made the
     * merge filter it out entirely).
     */
    fun selectorOutbounds(): List<Outbound> {
        val rest = outbounds.filter {
            it.id != SCRIPT_DIRECT_ID && it.id != "direct"
        }
        val direct = outbounds.firstOrNull { it.id == "direct" }
            ?: Outbound("direct", "Direct (Worker fetch)")
        return listOf(direct, SCRIPT_DIRECT_OUTBOUND) + rest
    }

    fun frontingGroupFor(host: String): FrontingGroup? =
        frontingGroups.firstOrNull { it.enabled && it.matches(host) }

    fun isPassthrough(host: String): Boolean =
        passthroughHosts.any { DomainRule(it, "").matches(host) }

    fun toJson(): JSONObject = JSONObject().apply {
        put("mode", mode.name)
        put("scriptIds", JSONArray(scriptIds))
        put("authKey", authKey)
        put("googleIp", googleIp)
        put("sniPool", JSONArray(sniPool))
        put("selectedSni", selectedSni)
        put("httpPort", httpPort)
        put("socksPort", socksPort)
        put("listenAll", listenAll)
        put("upstreamSocks", upstreamSocks)
        put("parallelRelay", parallelRelay)
        put("cacheEnabled", cacheEnabled)
        put("vpnMode", vpnMode)
        put("selectedOutboundId", selectedOutboundId)
        put("workerUrl", workerUrl)
        put("manageViaScript", manageViaScript)
        darkMode?.let { put("darkMode", it) }
        put("autoConnect", autoConnect)
        put("googlePipe", googlePipe)
        put("blockDoh", blockDoh); put("blockQuic", blockQuic)
        put("blockStun", blockStun); put("youtubeViaRelay", youtubeViaRelay)
        put("passthroughHosts", JSONArray(passthroughHosts))
        put("quotaPerDay", quotaPerDay)
        put("corsPreflightLocal", corsPreflightLocal)
        put("envelopePadding", envelopePadding)
        put("normalizeXGraphql", normalizeXGraphql)
        put("tunnelEnabled", tunnelEnabled)
        put("relayFallbackScriptDirect", relayFallbackScriptDirect)
        put("webTimeoutSec", webTimeoutSec)
        put("dynamicColor", dynamicColor)
        put("accentColor", accentColor)
        put("amoled", amoled)
        put("accentSeed", accentSeed)
        put("cfQuotaPerDay", cfQuotaPerDay)
        put("utilityUseGnet", JSONObject().apply {
            utilityUseGnet.forEach { (k, v) -> put(k, v) }
        })
        put("pythonPreload", pythonPreload)
        put("setupCardDismissed", setupCardDismissed)
        put("language", language)
        put("scriptLabels", JSONObject().apply {
            scriptLabels.forEach { (k, v) -> put(k, v) }
        })
        // adminKey intentionally NOT exported; SettingsStore persists it
        // separately, encrypted with an AndroidKeyStore key.
        put("outbounds", JSONArray().apply {
            outbounds.forEach { o ->
                put(JSONObject().apply {
                    put("id", o.id); put("label", o.label)
                    o.inlineJson?.let { put("inlineJson", it) }
                })
            }
        })
        put("domainRules", JSONArray().apply {
            domainRules.forEach { r ->
                put(JSONObject().apply {
                    put("pattern", r.pattern); put("outboundId", r.outboundId)
                })
            }
        })
        put("frontingGroups", JSONArray().apply {
            frontingGroups.forEach { g ->
                put(JSONObject().apply {
                    put("name", g.name); put("domains", JSONArray(g.domains))
                    put("frontSni", g.frontSni)
                    g.frontIp?.let { put("frontIp", it) }
                    put("enabled", g.enabled)
                })
            }
        })
    }

    companion object {
        val DEFAULT_SNI_POOL = listOf(
            "www.google.com", "drive.google.com", "docs.google.com",
            "mail.google.com", "calendar.google.com", "accounts.google.com",
            "play.google.com", "fonts.googleapis.com", "fonts.gstatic.com",
            "www.gstatic.com", "ssl.gstatic.com",
            "lh3.googleusercontent.com", "youtube.com", "www.youtube.com",
            "i.ytimg.com", "storage.googleapis.com", "www.googleapis.com",
            "maps.googleapis.com", "translate.googleapis.com",
            "news.google.com", "photos.google.com", "meet.google.com",
            "classroom.google.com", "scholar.google.com", "books.google.com",
            "earth.google.com", "developers.google.com",
            "firebase.googleapis.com", "firestore.googleapis.com",
            "mtalk.google.com",
        )

        // NOTE: no Google fronting group. Google hosts are handled by
        // googlePipe (raw pipe, no MITM) with higher dispatch
        // precedence; a Google fronting group hijacked them into
        // MITM+frontedFetch (android.apis.google.com CA rejections).
        // Legacy stored copies are filtered out in fromJson.
        val DEFAULT_FRONTING_GROUPS = listOf(
            // Catalog groups ship DISABLED: enable after Test passes.
            // frontIp null = resolve frontSni at use/re-resolve time.
            // Cross-tenant warning: only works while member domains are
            // really served by that edge; a wrong edge leaks the Host
            // header to another tenant of the same CDN.
            FrontingGroup(
                name = "Fastly (reddit/github)",
                domains = listOf(
                    "reddit.com", "redditmedia.com", "redd.it",
                    "githubassets.com", "githubusercontent.com",
                ),
                frontSni = "pypi.org",
                enabled = false,
            ),
            FrontingGroup(
                name = "Vercel",
                domains = listOf("vercel.app", "nextjs.org", "vercel.com"),
                frontSni = "nextjs.org",
                enabled = false,
            ),
            FrontingGroup(
                name = "CloudFront (netlify)",
                domains = listOf("netlify.app", "netlify.com"),
                frontSni = "netlify.app",
                enabled = false,
            ),
        )

        fun fromJson(json: JSONObject): GNetSettings {
            fun strList(key: String): List<String> {
                val arr = json.optJSONArray(key) ?: return emptyList()
                return List(arr.length()) { arr.optString(it) }.filter { it.isNotBlank() }
            }
            val d = GNetSettings()
            return GNetSettings(
                mode = runCatching { Mode.valueOf(json.optString("mode")) }
                    .getOrDefault(d.mode),
                scriptIds = strList("scriptIds"),
                authKey = json.optString("authKey"),
                googleIp = json.optString("googleIp", d.googleIp),
                sniPool = strList("sniPool").ifEmpty { d.sniPool },
                selectedSni = json.optString("selectedSni"),
                httpPort = json.optInt("httpPort", d.httpPort),
                socksPort = json.optInt("socksPort", d.socksPort),
                listenAll = json.optBoolean("listenAll", false),
                upstreamSocks = json.optString("upstreamSocks"),
                parallelRelay = json.optBoolean("parallelRelay", false),
                cacheEnabled = json.optBoolean("cacheEnabled", true),
                vpnMode = json.optBoolean("vpnMode", true),
                selectedOutboundId = json
                    .optString("selectedOutboundId")
                    .ifBlank { SCRIPT_DIRECT_ID },
                workerUrl = json.optString("workerUrl"),
                adminKey = json.optString("adminKey"),
                manageViaScript = json.optBoolean("manageViaScript", true),
                darkMode = if (json.has("darkMode") && !json.isNull("darkMode"))
                    json.optBoolean("darkMode") else null,
                autoConnect = json.optBoolean("autoConnect", false),
                googlePipe = json.optBoolean("googlePipe", true),
                blockDoh = json.optBoolean("blockDoh", true),
                blockQuic = json.optBoolean("blockQuic", true),
                blockStun = json.optBoolean("blockStun", true),
                youtubeViaRelay = json.optBoolean("youtubeViaRelay", false),
                passthroughHosts = strList("passthroughHosts"),
                quotaPerDay = json.optInt("quotaPerDay", 20_000).coerceAtLeast(1),
                corsPreflightLocal = json.optBoolean("corsPreflightLocal", true),
                envelopePadding = json.optBoolean("envelopePadding", false),
                normalizeXGraphql = json.optBoolean("normalizeXGraphql", true),
                tunnelEnabled = json.optBoolean("tunnelEnabled", false),
                relayFallbackScriptDirect = json.optBoolean("relayFallbackScriptDirect", true),
                webTimeoutSec = json.optInt("webTimeoutSec", 20).coerceIn(5, 120),
                dynamicColor = json.optBoolean("dynamicColor", false),
                accentColor = json.optLong("accentColor", 0L),
                amoled = json.optBoolean("amoled", false),
                accentSeed = json.optString("accentSeed"),
                cfQuotaPerDay = json.optInt("cfQuotaPerDay", 100_000).coerceAtLeast(1),
                utilityUseGnet = json.optJSONObject("utilityUseGnet")
                    ?.let { obj ->
                        obj.keys().asSequence()
                            .map { it to obj.optBoolean(it, true) }
                            .toMap()
                    } ?: emptyMap(),
                pythonPreload = json.optBoolean("pythonPreload", true),
                setupCardDismissed =
                    json.optBoolean("setupCardDismissed", false),
                language = json.optString("language")
                    .takeIf { it == "fa" || it == "en" } ?: "en",
                scriptLabels = json.optJSONObject("scriptLabels")?.let { obj ->
                    obj.keys().asSequence()
                        .map { it to obj.optString(it) }
                        .filter { it.second.isNotBlank() }
                        .toMap()
                } ?: emptyMap(),
                outbounds = json.optJSONArray("outbounds")?.let { arr ->
                    List(arr.length()) { i ->
                        val o = arr.getJSONObject(i)
                        Outbound(
                            o.optString("id"), o.optString("label", o.optString("id")),
                            o.optString("inlineJson").ifBlank { null },
                        )
                    }.filter { it.id.isNotBlank() }
                }?.let { parsed ->
                    // Built-ins must survive any stored/synced list.
                    val ids = parsed.map { it.id }.toSet()
                    val builtIns = d.outbounds.filter { it.id !in ids }
                    builtIns + parsed
                }?.ifEmpty { d.outbounds } ?: d.outbounds,
                domainRules = json.optJSONArray("domainRules")?.let { arr ->
                    List(arr.length()) { i ->
                        val r = arr.getJSONObject(i)
                        DomainRule(r.optString("pattern"), r.optString("outboundId"))
                    }.filter { it.pattern.isNotBlank() }
                } ?: emptyList(),
                frontingGroups = json.optJSONArray("frontingGroups")?.let { arr ->
                    List(arr.length()) { i ->
                        val g = arr.getJSONObject(i)
                        val doms = g.optJSONArray("domains")
                        FrontingGroup(
                            g.optString("name"),
                            if (doms == null) emptyList()
                            else List(doms.length()) { doms.optString(it) },
                            g.optString("frontSni", "www.google.com"),
                            g.optString("frontIp").ifBlank { null },
                            g.optBoolean("enabled", true),
                        )
                    }.filterNot { g ->
                        // Migration: drop the legacy built-in Google
                        // group; googlePipe owns Google hosts now.
                        g.name == "Google" &&
                            g.frontSni == "www.google.com"
                    }
                } ?: d.frontingGroups,
            )
        }
    }
}
