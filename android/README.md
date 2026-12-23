# Sitra Android

Native Kotlin rewrite (not a fork of mhrv-rs). Jetpack Compose + Material 3,
clean UI, orange accent, light + dark. Logo matches `../logo.svg`
(orange cloud + G + signal arcs on dark).

Architecture: app → Apps Script deployment (TLS to pinned Google frontend IP,
SNI from pool e.g. `www.google.com`, `Host: script.google.com`,
`POST /macros/s/<deploymentId>/exec`) → Cloudflare Worker → outbound.
Envelope: single `{k,u,m,h,b,ct,r,o}` → `{s,h,b}`/`{e}`;
batch `{k,q:[...]}` → `{q:[...]}`. `o` = outbound id defined in the Worker.

## Build

Requirements: JDK 17, Android SDK platform 34 + build-tools 34.0.0.

```bash
cd android
# point Gradle at your SDK (or set ANDROID_HOME)
echo "sdk.dir=$ANDROID_HOME" > local.properties
./gradlew assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

The Gradle wrapper is committed; a fresh checkout needs only JDK 17 +
Android SDK 34 (`ANDROID_HOME` set, no `local.properties` required).

**GitHub Actions:** `.github/workflows/build-android.yml` at the repo root
builds the debug APK on pushes touching `android/`, manual dispatch, and
attaches the APK to a GitHub Release on `v*` tags.

## Feature-parity checklist (vs mhrv-rs)

### Implemented
- [x] Per-user random CA generated on first run (EC P-256, BouncyCastle,
      app-private storage only, never shipped/shared), on-the-fly
      per-domain leaf certs (SAN, cached), CA export (.crt via SAF),
      guided install (KeyChain intent + Settings fallback), SHA-256
      fingerprint display, regenerate CA.
- [x] Local HTTP proxy (8085) + SOCKS5 (8086), configurable ports.
- [x] VpnService TUN mode: user-space TCP termination → local SOCKS5
      (domain recovered from TLS SNI / HTTP Host), UDP NAT forwarding,
      DNS interception (10.8.0.1 → 8.8.8.8), app excludes itself from the
      VPN so core sockets never loop. Proxy-only mode also available.
- [x] Apps Script relay mode: SNI-fronted envelope POST, redirect follow,
      batching (30 ms window, max 40), identical-GET coalescing, LRU
      response cache (50 MB, Cache-Control aware), multi-script
      round-robin, 10-min blacklist on 429/quota, parallel-relay option.
- [x] Direct mode: SNI-rewrite fronting for Google hosts + configurable
      fronting groups (data model + dispatch; groups editable via config
      JSON import in this pass).
- [x] Upstream SOCKS5 chaining for raw TCP (Telegram/MTProto, SSH…).
- [x] Outbounds stored in Cloudflare KV, managed via Worker API:
      list (secrets masked), add/edit/delete with per-type forms
      (http-proxy / socks5 host/port/user/pass, vless-ws url+uuid,
      paste-a-vless://-link import), per-outbound test button, sync
      status/errors, KV eventual-consistency note in UI. Preferred path
      is the Apps Script relay envelope `{k, op, admin, data}` with op in
      outbounds.list/upsert/delete/test; fallback direct HTTPS to Worker
      URL with `x-admin-key` (GET/POST/DELETE /api/outbounds[/:id],
      POST /api/outbounds/test). Admin key separate from AUTH_KEY, stored
      encrypted (AndroidKeyStore AES-GCM), never exported. Settings:
      Worker URL, admin key, management-path toggle.
- [x] Current-outbound selector on Home + Outbounds (sets the `o` id in
      relay envelopes; per-domain rules override), optional local inline
      outbound JSON (advanced; credentials then pass through Google).
- [x] SNI pool editor + test-sni probe, Google IP scan (28 known frontend
      IPs, latency-ranked, one-tap apply), connection test button.
- [x] Live stats: requests, errors, bytes up/down, cache hit ratio,
      per-script request/error/blacklist status. Log viewer (copy/clear).
- [x] Hotspot sharing: 0.0.0.0 listen toggle + LAN proxy instructions
      with detected LAN IP.
- [x] Settings persistence (DataStore), config JSON import/export/copy.
- [x] Foreground service with notification + stop action; VPN permission
      flow; POST_NOTIFICATIONS request.
- [x] UI: bottom nav Home / Outbounds / Scripts / Settings / Logs,
      big connect button, mode + outbound selectors, stats cards,
      empty states, Material 3 light/dark.

### Partial / stubbed (TODO)
- [ ] SOCKS5 UDP ASSOCIATE (UDP goes through TUN NAT instead).
- [ ] TCP retransmission/congestion control in the TUN stack — none;
      relies on TUN+loopback reliability. Lossy paths may stall a flow.
      IPv6 not routed (no v6 route; apps fall back to IPv4).
- [ ] MITM failure fallback: if an app pins certificates / rejects the
      user CA, that connection is closed (handshake bytes are consumed).
      Such apps need to bypass Sitra; browsers work after CA install.
      Android 7+: only apps trusting user CAs (Chrome/Firefox) MITM;
      others get raw-TCP treatment only when they speak non-TLS or via
      upstream — same platform limitation as mhrv-rs.
- [ ] WebSockets: 501 in relay mode (request/response protocol);
      piped in direct/fronting mode.
- [ ] Fronting-group editor UI (model + import/export exist).
- [ ] Full-tunnel mode (raw TCP via Apps Script batches to a tunnel node)
      — phase 2, Durable Object exit.
- [ ] Per-app split tunneling UI, always-on VPN, boot autostart.
- [ ] Release signing config (debug APK only in this pass).

## Layout

```
app/src/main/java/com/gnet/app/
  MainActivity.kt  GNetApp.kt
  data/    Models, SettingsStore (DataStore), Runtime (logs/stats)
  ca/      CaManager — per-user CA + leaf minting
  core/    ProxyCore (HTTP/SOCKS5/MITM/dispatch), RelayClient (envelope,
           batch/cache/round-robin), TlsUtil (SNI pinning), HttpUtil, Probes
  service/ ProxyService (foreground), GNetVpnService (TUN stack)
  ui/      Theme, App (nav + Home), Screens, GNetViewModel
```
