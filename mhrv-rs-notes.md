# mhrv-rs study notes → G-net/Relay

Source: https://github.com/therealaleph/MasterHttpRelayVPN-RUST (v1.9.38, MIT license,
Rust port of masterking32's MasterHttpRelayVPN; Android = same Rust crate via JNI +
tun2proxy TUN). Read-only study 2026-12-22; ideas/patterns only, no code copied.

## 1. Their architecture

- **Modes**: `apps_script` (MITM + Apps Script relay), `direct` (SNI-rewrite fronting
  only, bootstrap when script.google.com blocked), `full` (raw TCP/UDP tunnel through
  Apps Script batch mux → self-hosted tunnel-node VPS; **no MITM CA needed**, any app).
- **Relay leg**: TLS to pinned `google_ip` (216.239.38.120) with rotating SNI from pool
  {www,mail,drive,docs,calendar}.google.com; inner Host `script.google.com` routes at
  Google edge. **HTTP/2 multiplexing** on this leg (~100 streams, one connection;
  `force_http1` kill switch), connection pool 45s TTL/max 20 idle, **pre-warm on startup**.
- **Dispatch precedence** (per CONNECT): passthrough_hosts → DoH handling → full-mode →
  fronting_groups → Google SNI-rewrite suffixes → direct raw → MITM+relay peek.
- **Fronting groups**: multi-edge (Vercel/Fastly/CloudFront/GitHub…) triples
  (edge IP, benign front SNI, member domains). MITM locally, re-encrypt to edge IP with
  front SNI, real Host inside. Ships example catalog (reddit/githubassets via Fastly
  SNI pypi.org; vercel.app/nextjs via Vercel; netlify via CloudFront…). Warns about
  cross-tenant leak if domain isn't really on that edge.
- **Google domains**: SNI-rewrite tunnel directly (like our googlePipe but MITM+rewrite,
  so real UA preserved); `youtube_via_relay` option because SNI=www.google.com triggers
  YouTube SafeSearch/restricted mode.
- **Batching**: apps_script mode does NOT batch (single-URL envelopes); batching only in
  full mode: pipelined batch mux, 50 ops/batch, 4MB cap, 30s timeout, adaptive coalesce
  windows (network_preset auto/fast/slow: 50/300ms or 150/600ms), 30 concurrent
  executions per Google account → concurrency = 30 × accounts.
- **Caching/coalescing**: 50MB LRU+TTL response cache, Cache-Control aware + static-asset
  heuristics; concurrent identical GETs coalesce to one upstream fetch; per-site stats
  (requests, cache %, bytes, avg latency); `normalize_x_graphql` trims X GraphQL query
  params to improve cache hits.
- **Multi-account**: round-robin script IDs, auto-blacklist on 429/quota (10 min),
  optional `parallel_relay` fan-out (first success wins, costs quota), quota tracker UI
  ("Usage today" vs 20k/day), periodic stats log (relay calls, cache %, blacklisted).
- **CA/MITM**: per-user local CA (rcgen), leaf LRU cache, desktop auto-install into OS +
  Firefox NSS; Android: save PEM to Downloads + open Settings + instruct **search
  "CA certificate"** in Settings (more reliable than menu paths), verify via
  AndroidCAStore fingerprint, snackbar confirm. Explicit: apps don't trust user CAs →
  use upstream SOCKS5/xray or full mode for Telegram/WhatsApp/etc.
- **DNS/DoH/QUIC/STUN**: `block_doh` default ON — reject CONNECTs to known DoH hosts so
  browsers fall back to system/virtual DNS instantly (tunneling DoH cost ~1.5s/lookup;
  direct DoH is ISP-filtered in Iran). `block_quic` drops UDP/443 → TCP fallback.
  `block_stun` default ON drops STUN/TURN UDP ports → WebRTC falls back to TCP TURN 443
  instantly instead of 10–30s ICE timeout. SOCKS5 domain targets fail closed rather
  than leak plaintext DNS when no tunnel available.
- **Padding**: random `_pad` field in relay envelopes (DPI length-fingerprint defense,
  +~25% bandwidth; `disable_padding` opt-out for throttled links).
- **Exit node**: selective per-host routing via small serverless handler (Deno/fly/VPS)
  for Cloudflare-anti-bot sites (chatgpt/claude/x/grok) — destination sees non-Google IP.
- **Cloudflare variant**: Code.cfw.gs + Worker (exactly our default architecture);
  they note batch path exists server-side but their client never emits it, so quota
  unchanged; 30s Worker wall hurts YouTube long-form vs 6min Apps Script.
- **Diagnostics**: `test` end-to-end probe, `scan-ips` (28 Google IPs ranked; optional
  dynamic discovery from goog.json CIDRs + frontend validation), `test-sni` with
  "Keep ✓ only" auto-trim, auto-detect google_ip via DNS, masked script IDs in logs,
  CORS preflight answered locally (204) instead of relaying.
- **Other**: hotspot sharing (0.0.0.0, ports 8080/1081 on Android), OpenWRT/musl,
  iOS app, update check, header scrubbing incl. identity headers both client+server,
  Goog.script.init iframe unwrap, decoy page on bad auth.

## 2. Gap analysis vs G-net

They have, we lack/weaker:
1. **Full tunnel mode** (raw TCP/UDP via Apps Script mux → tunnel-node; no CA, all apps).
   Our phase-2 DO tunnel is the analogue but unbuilt; theirs needs a VPS, ours could be
   Worker+Durable Objects (no VPS) — potential advantage if built.
2. **HTTP/2 multiplexing + pre-warm + bigger pool** on relay leg. We batch (they don't
   in apps_script mode) — batching saves quota, h2 saves latency; we could have both.
3. **Fronting-group catalog + editor**: we have model/defaults but no editor UI and thin
   defaults; they ship verified Vercel/Fastly/CloudFront domain lists.
4. **block_doh / block_quic / block_stun** fast-fallback tricks. We fast-fail DoT only.
5. **Quota tracker UI** (usage today vs 20k), per-site stats, periodic stats.
6. **scan-ips / auto-detect google_ip**; we have SNI test-all but no IP scan.
7. **youtube_via_relay** (SafeSearch-on-SNI), **passthrough_hosts** user list,
   **exit-node selective routing** (our outbounds partially cover this),
   **envelope padding**, **local CORS preflight answer**, **normalize_x_graphql**.
8. Desktop/OpenWRT/iOS builds, update check, Persian docs.

We have, they lack:
1. **Worker outbounds system** (direct/script-direct/http-proxy/socks5/vless-ws in KV,
   per-domain rules, management API + app UI) — they have only upstream SOCKS5 chaining
   + exit node; no VLESS, no proxy outbound selection.
2. **Batching actually emitted by client** (quota ÷40) — their CFW batch path is dead code.
3. **Learned MITM bypass** (auto raw-pipe CA-rejecting hosts) + mtalk 5228→443 fallback +
   DoT fast-fail cache. They just document app-CA limitation.
4. **SNI pinning + latency-annotated selector**, 30-domain pool, script rename/test,
   CA installed-status chip, richer Android-native UI (Material3, animations).
5. Script-direct as selectable outbound mixed with Worker outbounds per-domain.

## 3. Prioritized improvements for G-net

P1. **Block DoH CONNECTs (fast DNS fallback)** — reject known DoH hosts
    (dns.google, cloudflare-dns.com, chrome/mozilla variants, quad9, adguard…) in
    ProxyCore so Chrome uses TUN DNS (10.8.0.1→8.8.8.8) instantly. Why: Mahdi's ISP
    blocks 853/DoH; tunneling DoH would add ~1.5s/lookup. Sketch: host suffix set +
    setting `blockDoh=true`, close connection + throttled log. Effort S, risk low.
P2. **Block QUIC + STUN UDP in TUN** — drop UDP/443 and STUN ports (3478/5349/19302)
    in VPN service so apps fall back to TCP/443 immediately (Meet/WhatsApp calls,
    Chrome HTTP/3 stalls). Sketch: packet filter in TUN loop + settings toggles
    (blockStun default on). Effort S–M, risk low (rare h3-only sites).
P3. **Fronting-groups editor + shipped catalog** — UI editor (add/edit/test group:
    IP+SNI+domains) and default groups for Fastly (reddit, githubassets), Vercel
    (vercel.app, nextjs), CloudFront (netlify) with cross-tenant warning. Why: those
    domains then bypass relay quota AND work in apps via raw pipe variant; big win in
    Iran where reddit/github assets are throttled. Note: our googlePipe raw-pipes
    (client SNI visible); fronting groups need MITM+rewrite for SNI concealment —
    browser-only on Android, still valuable. Effort M, risk med (stale IPs; add
    per-group test + re-resolve SNI domain to refresh IP).
P4. **Quota/usage card** — count relay fetches per script per day locally (batch items,
    not envelopes), show vs 20,000 with per-account bars + warning at 80/95% (like our
    Telegram bot /usage). Sketch: StatsStore counters persisted by date+scriptId.
    Effort S, risk low.
P5. **scan-ips + auto-detect google_ip** — parallel TLS probe of known Google frontend
    IPs (reuse SNI test infra), rank, one-tap apply; auto-detect re-resolves
    www.google.com. Why: google_ip goes stale/blocked; Mahdi already hit reachability
    issues. Effort M, risk low.
P6. **youtube_via_relay toggle** — route youtube/googlevideo via relay instead of
    googlePipe when restricted-mode appears. Sketch: setting + host check before pipe.
    Effort S, risk low (quota cost noted in UI).
P7. **Passthrough hosts user list** — explicit never-MITM/never-relay list (exact +
    suffix), editable, dispatched first. Complements learned bypass (proactive vs
    reactive). Effort S, risk low.
P8. **Relay-leg performance**: connection pre-warm on connect (open pool to script
    hosts), keep-alive reuse audit, local CORS preflight 204 answer, envelope `_pad`
    random padding toggle. Effort S–M each, risk low. (HTTP/2 to Google edge from
    Kotlin: Conscrypt/OkHttp not in deps; manual h2 is what they warn against —
    skip; our batching already amortizes.)
P9. **Per-site stats + cache tuning** — top hosts by requests/bytes/cache% in Logs or
    VPN tab; X-GraphQL query normalization toggle. Effort M, risk low.
P10. **Phase-2 full tunnel via Worker Durable Objects** (our differentiator vs their
    VPS tunnel-node): raw TCP sessions multiplexed in batch envelopes through Apps
    Script → Worker DO → target; UDP via DO where possible. Solves Telegram/WhatsApp/
    banking apps without CA. Effort L, risk high — schedule after P1–P7.
Also: CA install UX — add "search 'CA certificate' in Settings search bar" instruction
(Samsung-proof) to our CA card; screen-lock requirement note. Effort XS.

## 4. CA / pinning / performance tricks worth noting
- CA: Downloads save + Settings search instruction + fingerprint verify + snackbar
  (we have save+status; add search instruction + screen-lock note).
- Pinning: they don't learn bypass; they route around via upstream xray or full mode.
  Our learned bypass is genuinely ahead for app telemetry/push-adjacent hosts.
- Performance: h2 mux, pre-warm, coalescing+cache (we have both), parallel fan-out
  (we have parallelRelay), adaptive coalesce windows tuned for Iran links (our batch
  window is fixed 30ms — consider RTT-adaptive), padding vs throttle trade-off,
  block-doh/quic/stun fast-fallbacks (biggest perceived-speed wins).
