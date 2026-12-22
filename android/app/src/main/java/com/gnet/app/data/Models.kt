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
) {
    val summary: String
        get() = when (type) {
            "vless-ws" -> url ?: "vless-ws"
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
    val selectedOutboundId: String = "direct",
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
    /** Exact hosts learned to reject our CA (app pinning / no user-CA
     *  trust). Future TLS to them raw-pipes instead of MITM. Insertion
     *  ordered, capped at [MAX_MITM_BYPASS_HOSTS] with FIFO trim. */
    val mitmBypassHosts: Set<String> = emptySet(),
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
) {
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

    /** Selector list: synced outbounds with script-direct always present. */
    fun selectorOutbounds(): List<Outbound> {
        val base = outbounds.filter { it.id != SCRIPT_DIRECT_ID }
        val directIdx = base.indexOfFirst { it.id == "direct" }
        val insertAt = if (directIdx >= 0) directIdx + 1 else 0
        return base.toMutableList().apply {
            add(insertAt, SCRIPT_DIRECT_OUTBOUND)
        }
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
        put("mitmBypassHosts", JSONArray(mitmBypassHosts.toList()))
        put("blockDoh", blockDoh); put("blockQuic", blockQuic)
        put("blockStun", blockStun); put("youtubeViaRelay", youtubeViaRelay)
        put("passthroughHosts", JSONArray(passthroughHosts))
        put("quotaPerDay", quotaPerDay)
        put("corsPreflightLocal", corsPreflightLocal)
        put("envelopePadding", envelopePadding)
        put("normalizeXGraphql", normalizeXGraphql)
        put("tunnelEnabled", tunnelEnabled)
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
        const val MAX_MITM_BYPASS_HOSTS = 200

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

        val DEFAULT_FRONTING_GROUPS = listOf(
            FrontingGroup(
                name = "Google",
                domains = listOf(
                    "google.com", "youtube.com", "youtu.be",
                    "youtube-nocookie.com", "fonts.googleapis.com",
                    "googleapis.com", "gstatic.com", "googleusercontent.com",
                ),
                frontSni = "www.google.com",
            ),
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
                selectedOutboundId = json.optString("selectedOutboundId", "direct"),
                workerUrl = json.optString("workerUrl"),
                adminKey = json.optString("adminKey"),
                manageViaScript = json.optBoolean("manageViaScript", true),
                darkMode = if (json.has("darkMode") && !json.isNull("darkMode"))
                    json.optBoolean("darkMode") else null,
                autoConnect = json.optBoolean("autoConnect", false),
                googlePipe = json.optBoolean("googlePipe", true),
                mitmBypassHosts = strList("mitmBypassHosts")
                    .map { it.lowercase() }.distinct()
                    .takeLast(MAX_MITM_BYPASS_HOSTS)
                    .toCollection(LinkedHashSet()),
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
                    }
                } ?: d.frontingGroups,
            )
        }
    }
}
