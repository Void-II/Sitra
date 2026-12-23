# Sitra

Free DPI bypass with selectable outbounds. The Sitra client talks to your own
Google Apps Script (SNI-fronted as `www.google.com`), the script relays to
your Cloudflare Worker, and the Worker fetches the target through an outbound
you choose **per request**: direct, an HTTP proxy, a SOCKS5 proxy, or a
VLESS-over-WebSocket config.

Inspired by [MasterHttpRelayVPN](https://github.com/masterking32/MasterHttpRelayVPN)
and its Rust port [mhrv-rs](https://github.com/therealaleph/MasterHttpRelayVPN-RUST)
(MIT). Sitra code is written fresh; the relay pattern is theirs.

> Backend (this folder): `Code.gs` + `worker.js` + `wrangler.toml` +
> logo + tests. Tunnel mode (raw TCP via Durable Objects) shipped in
> v0.6.0 — see [Tunnel mode](#tunnel-mode-v060-raw-tcp-via-durable-objects).
> The Android app is native Kotlin (per-user random CA, Material UI).


> **v0.8.2 (app only, no backend redeploy):** new shield+G logo
> (dark purple gradient tile, blue gradient mark) as adaptive icon,
> monochrome themed icon, and in-app logo; logo.svg updated.
>
> **v0.7.3 (app only, no backend redeploy):** compile fixes for v0.7.1
> (literal newlines in strings, bogus matchParentSize import, material3
> 1.3 *Fixed* color roles removed).
>
> **v0.7.1 (app only, no backend redeploy):** UI cleanup — notes and
> CA details behind info buttons, debug text out of the UI (details in
> Logs), Selected tag replaced by a check mark, parallel relay and
> per-domain rules in Settings, Google IP scan on the VPN tab, config
> upload/download in Settings, persistent uploaded/downloaded totals
> in the hero, and a Hail-style Material3 theme (full static schemes,
> platform dynamic color, no accent picker).

> **v0.7.0 (app only, no backend redeploy):** Mahdi's Figma redesign —
> Sitra branding with B3 loop-G logo, bottom nav VPN / Downloader /
> Telegram / Settings / About, logs icon in the top bar, VPN tab with
> hero + Ping, dual Google/Cloudflare quota card, Routing and Setup
> (CA Certificate / Deployments / Outbounds) accordions, dynamic color
> + accent picker, About tab with embedded Code.gs / worker.js /
> wrangler.toml. Downloader and Telegram are shells (features next).
> Cloudflare quota is counted on-device: each relay batch or admin
> call that reaches the Worker = 1 request (script-direct batches
> excluded), resetting midnight Pacific.

## Architecture

```
┌────────────┐  TLS, SNI=www.google.com   ┌──────────────────┐
│ Sitra app  │ ─────────────────────────▶ │ Google edge      │
│ (MITM CA,  │   Host: script.google.com  │  └▶ Apps Script  │
│  HTTP/     │ ◀───────────────────────── │     (Code.gs)    │
│  SOCKS5)   │      JSON envelope         └────────┬─────────┘
└────────────┘                                     │ UrlFetchApp
                                          ┌────────▼─────────┐
                                          │ Cloudflare Worker│
                                          │    (worker.js)   │
                                          └────────┬─────────┘
                        outbound `o` per item      │
              ┌──────────────┬──────────────┬──────┴───────┐
              ▼              ▼              ▼              ▼
           direct        HTTP proxy      SOCKS5        VLESS-WS
           (fetch)     (connect+TLS)  (connect+TLS)  (WS upgrade)
              └──────────────┴──────┬───────┴──────────────┘
                                    ▼
                                 target site
```

Why this shape:

- **Apps Script can't read HTTP headers** in `doPost`, so outbound selection
  travels inside the JSON envelope as field `o` (an outbound id string),
  per item, including inside batches.
- **Outbound definitions live in Cloudflare KV** (bound to the Worker), so
  proxy/VLESS credentials never pass through Google during normal traffic
  and never sit in the client. The client only knows ids like `"my-socks"`,
  and manages the definitions through the Worker's
  [management API](#management-api-kv-backed-outbounds) — add a proxy in
  the app, it lands in KV, no Worker redeploy. (Inline `o: {...}` objects
  are supported for personal testing — with a warning, and they can be
  disabled.)
- The Apps Script is a **thin relay**: auth, header scrubbing, chunking.
  All protocol work is in the Worker, where it's easy to update.

## Deploy

Order matters: Worker first (the script needs its URL), then Apps Script,
then the client.

### 1. Cloudflare Worker

**Tunnel mode requires wrangler.** Dashboard paste-deploy still works
for phase-1 relay traffic, but it cannot create the Durable Object
binding, so tunnel items return
`tunnel not configured: deploy with wrangler (DO binding TUNNEL)` until
the Worker is deployed from this folder with the included
`wrangler.toml`:

```sh
npm install -g wrangler
wrangler login
wrangler kv namespace create OUTBOUNDS_KV  # paste the printed id into wrangler.toml
wrangler secret put AUTH_KEY               # same value as Code.gs / client
wrangler secret put ADMIN_KEY              # management API key (different!)
wrangler deploy
```

`wrangler.toml` declares the KV binding (`OUTBOUNDS_KV`), the Durable
Object binding (`TUNNEL` → `TunnelSession`) and a `new_sqlite_classes`
migration (the free plan only allows SQLite-backed Durable Objects).
Secrets go through `wrangler secret put`, never into the toml. If you
already deployed by dashboard paste with KV + secrets configured,
running `wrangler deploy` with the same Worker `name` updates it in
place and keeps existing secrets; just make sure the KV id in the toml
is your existing namespace so your outbounds carry over.

Dashboard-paste alternative (no tunnel):

1. Create a Worker (dashboard paste, or `wrangler deploy worker.js`).
2. Set the auth key: either edit `AUTH_KEY` at the top of `worker.js`, or
   (better) add a Worker **secret** named `AUTH_KEY`. Use a long random
   string. Until it's set, the Worker refuses everything (fail-closed).
3. **Create the KV namespace** (this is where your proxies live):
   dashboard → Storage & Databases → KV → Create namespace, e.g.
   `g-net-outbounds`. Then Worker → Settings → Bindings → Add → KV
   namespace, variable name **`OUTBOUNDS_KV`**, select the namespace.
   (Wrangler: `[[kv_namespaces]] binding = "OUTBOUNDS_KV"`, `id = "..."`.)
   The Worker stores one key, `outbounds`, holding a JSON object
   `{id: definition}`. Without the binding, relay traffic still works
   with built-in/env outbounds, but management writes return `503`.
4. Add a second Worker **secret** `ADMIN_KEY` (different from `AUTH_KEY`)
   for the management API. If unset, the API falls back to `AUTH_KEY`.
5. Note the Worker URL, e.g. `https://g-net.<you>.workers.dev/`.
   A GET on it returns `Sitra worker` (health check / decoy).
6. Add your first proxy via the API (or later from the app) — see
   [Management API](#management-api-kv-backed-outbounds). Static
   definitions in the `OUTBOUNDS` object / env `OUTBOUNDS_JSON` still
   work and merge underneath KV (precedence: built-ins ← code ← env
   JSON ← **KV wins**).

### 2. Google Apps Script

1. [script.google.com](https://script.google.com) → New project → paste
   `Code.gs`.
2. Set `AUTH_KEY` (same value as the Worker) and `WORKER_URL` (step 1.4).
   Until both are replaced, every request gets a decoy page.
3. Deploy → New deployment → **Web app**, Execute as **Me**, access
   **Anyone**. Copy the **Deployment ID**.
4. Updating later: Deploy → Manage deployments → edit → New version
   (keeps the same Deployment ID).

### 3. Client

Give the Sitra app (phase 2) / any mhrv-compatible client:

- Apps Script **Deployment ID** (one per Google account; more accounts =
  more quota/concurrency),
- the **AUTH_KEY** (and **ADMIN_KEY** for the Outbounds section),
- the outbound **id** to use by default (e.g. `direct`, `my-socks`),
  switchable per request/app in the client UI.

## Outbound config format

```js
const OUTBOUNDS = {
  direct: { type: 'direct' },

  'my-http': {                      // HTTP proxy
    type: 'http-proxy',
    host: 'proxy.example.com', port: 8080,
    username: 'user', password: 'pass',        // optional
  },

  'my-socks': {                     // SOCKS5 (domain targets stay domains,
    type: 'socks5',                 // DNS resolves at the proxy)
    host: 'socks.example.com', port: 1080,
    username: 'user', password: 'pass',        // optional
  },

  'my-vless': {                     // VLESS over WebSocket
    type: 'vless-ws',
    url: 'wss://vless.example.com/path',
    uuid: '00000000-0000-4000-8000-000000000000',
    // host: 'cdn.example.com',     // optional Host header override
  },
};
```

Add `"enabled": false` to an outbound to park it without deleting it.
The same object shape works in `OUTBOUNDS_JSON` / KV and (discouraged) as an
inline `o: {...}` in a request item. An optional `"label"` string is kept
for display in the app.

## Management API (KV-backed outbounds)

Proxies are managed through an API and stored in KV — no code edits, no
redeploy. Two paths, same handlers, same responses:

**Direct** (preferred — app/curl/panel straight to the Worker, admin key
in a header):

| endpoint | body | result |
|---|---|---|
| `GET /api/outbounds` | — | `{ok, outbounds:{id:def…}, sources:{id:"kv"\|"env"\|"builtin"}, kv:true}` — passwords/UUIDs **masked**, never returned in full |
| `POST /api/outbounds` | `{id, ...def}` (or `{id, def}`) | upsert into KV → `{ok, id, outbound}` (masked) |
| `DELETE /api/outbounds/:id` | — | delete from KV (`direct` refused; code/env-defined ids return 404) |
| `POST /api/outbounds/test` | `{id}` or `{def}`, optional `url` | probe through that outbound → `{ok, status, ms}` or `{ok:false, ms, error}` |

Auth: header `x-admin-key` must match the `ADMIN_KEY` secret (or `AUTH_KEY`
if no `ADMIN_KEY` is set). Missing/wrong → `401`; unconfigured → `503`;
invalid definition → `400` with a reason; no KV binding on writes → `503`.

```sh
W=https://g-net.<you>.workers.dev
# add a SOCKS5 proxy
curl -X POST $W/api/outbounds -H "x-admin-key: $ADMIN_KEY" \
  -H 'Content-Type: application/json' \
  -d '{"id":"my-socks","type":"socks5","host":"socks.example.com",
       "port":1080,"username":"u","password":"p","label":"Home"}'
# add a VLESS-WS config
curl -X POST $W/api/outbounds -H "x-admin-key: $ADMIN_KEY" \
  -H 'Content-Type: application/json' \
  -d '{"id":"my-vless","type":"vless-ws",
       "url":"wss://vless.example.com/path",
       "uuid":"00000000-0000-4000-8000-000000000000"}'
curl $W/api/outbounds -H "x-admin-key: $ADMIN_KEY"          # list (masked)
curl -X POST $W/api/outbounds/test -H "x-admin-key: $ADMIN_KEY" \
  -H 'Content-Type: application/json' -d '{"id":"my-socks"}' # probe
curl -X DELETE $W/api/outbounds/my-socks -H "x-admin-key: $ADMIN_KEY"
```

**Via Apps Script relay** (when `workers.dev` is filtered and the app
can't reach the Worker directly): the client sends a management envelope
to the script, which forwards it untouched to `POST /api/relay-op`:

```jsonc
{ "k": "<AUTH_KEY>", "op": "outbounds.upsert",
  "admin": "<ADMIN_KEY>",
  "data": { "id": "my-socks", "type": "socks5",
            "host": "socks.example.com", "port": 1080 } }
// op: outbounds.list | outbounds.upsert | outbounds.delete | outbounds.test
// data: {} | {id, ...def} | {id} | {id}|{def}   — response = same JSON as direct
```

⚠ In the relay path the admin key and any proxy credentials in `data`
**transit Google** (unavoidable — that's the road in). Prefer the direct
path when reachable, and always use a separate `ADMIN_KEY` distinct from
`AUTH_KEY` so a leaked relay key can't rewrite your outbounds.

**App flow:** the Outbounds section lists via `outbounds.list` (masked —
the app never needs the secrets back), "add proxy" sends
`outbounds.upsert`, swipe/delete sends `outbounds.delete`, the test button
sends `outbounds.test`, and the "current outbound" selector just sets
which id goes into field `o` of traffic envelopes. Sources let the UI
mark code/env-defined entries as non-editable.

**KV notes:** free tier is roughly 100k reads/day, **1k writes/day**,
1 GB storage (check your dashboard) — plenty for outbound management,
which is why writes are one key holding the whole object. KV is
eventually consistent: a change can take up to ~60 s to propagate
globally, and the Worker additionally caches the KV read in-isolate for
10 s to save read quota (writes through the same isolate are visible
immediately). So after adding a proxy, give it a few seconds before
judging a test from a different network/region.

## Protocol spec

Request (client → Apps Script → Worker; the script forwards verbatim after
scrubbing):

```jsonc
// single
{ "k": "<AUTH_KEY>", "u": "https://example.com/", "m": "GET",
  "h": { "User-Agent": "..." }, "b": "<base64 body>", "ct": "text/plain",
  "r": true, "o": "my-socks" }

// batch (script forwards to the Worker in chunks of 40)
{ "k": "<AUTH_KEY>", "q": [ { "u": "...", "o": "direct" }, { "u": "...", "o": "my-vless" } ] }
```

| field | meaning |
|---|---|
| `k` | auth key (required, top level only) |
| `u` | target URL, `http:`/`https:` only |
| `m` | method, default `GET` |
| `h` | request headers (hop-by-hop + identity headers are scrubbed) |
| `b` | request body, base64 (ignored for GET/HEAD) |
| `ct` | content type if `h` has none |
| `r` | follow redirects, default `true` (max 5 on manual paths) |
| `o` | outbound id string (default `"direct"`) or inline object |
| `t` | tunnel op object instead of `u` (see [Tunnel mode](#tunnel-mode-v060-raw-tcp-via-durable-objects)) |
| `d` | `1` = Apps Script fetches this item directly, bypassing the Worker |
| `op`/`admin`/`data` | management op instead of traffic (see Management API) |

Response:

```jsonc
{ "s": 200, "h": { "content-type": "...", "set-cookie": "a=1\nb=2" }, "b": "<base64>" }
{ "e": "human-readable error" }              // per item, never kills a batch
{ "q": [ /* one response per batch item, same order */ ] }
```

Notes: bodies are raw bytes in base64 — gzip responses pass through as-is
(`Accept-Encoding: gzip` is offered on manual paths; brotli is not).
Repeated response headers (notably `Set-Cookie`) are folded with `\n`.

## Tunnel mode (v0.6.0, raw TCP via Durable Objects)

Phase 2.0: a persistent raw-TCP connection held by a `TunnelSession`
Durable Object in the Worker, driven by envelope items through the
same Apps Script relay (same `AUTH_KEY`, same batching). This unlocks
protocols the request/response relay can't carry — Telegram MTProto,
SSH, raw TLS the client terminates itself, etc. **TCP only: no UDP**
(so no QUIC/HTTP3, no DNS-over-UDP, no WireGuard), **no half-close**,
and the connection dials **direct from the DO** (outbound `o` is
ignored for tunnel items in 2.0; proxy/VLESS chaining is future work).

```jsonc
// items (single envelope or inside "q":[...]; "t" wins over u/o/d)
{ "t": { "op": "open",  "sid": "<sid>", "host": "example.com", "port": 443 } }
{ "t": { "op": "write", "sid": "<sid>", "data": "<base64, ≤256 KiB raw>" } }
{ "t": { "op": "read",  "sid": "<sid>", "wait": 15000 } }
{ "t": { "op": "close", "sid": "<sid>" } }

// results (per item, same position in "q")
{ "t": { "op": "open",  "sid": "<sid>", "ok": true, "host": "example.com", "port": 443 } }
{ "t": { "op": "write", "sid": "<sid>", "ok": true, "written": 1234 } }
{ "t": { "op": "read",  "sid": "<sid>", "ok": true, "data": "<base64, ≤256 KiB>", "closed": false } }
{ "t": { "op": "close", "sid": "<sid>", "ok": true, "closed": true } }
{ "e": "human-readable error" }
```

- **`sid`** is client-generated, 8–64 chars `[A-Za-z0-9._-]`, one live
  TCP connection per sid (use a UUID or ≥32 hex chars; collisions with
  another live session error `tunnel session already open`). After
  close, remote-close-and-drain, or idle expiry the sid may be reused.
- **`open`** waits for the TCP handshake, so connect failures surface
  immediately (`tunnel connect failed: host:port: ...`). Cloudflare
  `connect()` restrictions apply: no Cloudflare IP ranges, port 25
  blocked.
- **`read`** long-polls: buffered data returns immediately (≤256 KiB
  per item — loop to drain more), otherwise it waits up to `wait` ms
  (default 15000, **capped 20000**) for the first byte. Timeout is not
  an error: `{data:"", closed:false}`. `closed:true` means the remote
  closed **and** the buffer is drained; the final data chunk carries
  it. One outstanding read per sid at a time.
- **`write`** chunks are ≤256 KiB raw; `written` echoes the byte count.
  Writing after remote close errors `tunnel session closed`.
- **`close`** is idempotent (unknown/expired sid still returns ok) and
  discards unread buffered data. Read/write on an unknown or expired
  sid error `tunnel session not found or expired` — re-open.
- **Idle timeout 120 s** without any op closes the session (alarm +
  last-access check). Keep a read poll outstanding or ping with reads.
- The DO buffers up to **1 MiB** per session, then stops pulling from
  the socket (TCP backpressure throttles the target) until the client
  drains. State is in-memory: if Cloudflare evicts/restarts the DO
  instance the connection dies and the next op reports not-found.
- **Batching warning:** items in a chunk are processed sequentially,
  so a 15 s read delays every chunk-mate behind it. Send long-wait
  reads in their own batch/request (parallel requests per connection),
  never mixed with HTTP items. Tunnel items require the Worker:
  script-only mode / `d:1` cannot tunnel and error per item.

**Free-tier cost, honestly.** Workers Free Durable Objects: **100k DO
requests/day** and **13,000 GB-s/day** duration (billed at 128 MB per
awake object ≈ **28 awake-hours/day total** across all sessions), plus
SQLite storage quotas this design barely touches (state is in-memory;
only the alarm is stored). Every tunnel item is 1 DO request, and a
long-poll read keeps the object awake for its whole wait. So roughly
**one always-on tunnel connection fits the free tier** (polling every
~15 s ≈ 5,760 DO requests + 5,760 Apps Script `UrlFetchApp` calls/day
per connection, against ~20k/day per Google account), a few
intermittent ones are fine, and several always-on connections will
exhaust duration first and start failing until 00:00 UTC. Latency is
relay-shaped: each read/write is a full client → Apps Script → Worker
→ DO round trip (typically a few hundred ms), and throughput is
chunked at 256 KiB per item — fine for messaging/SSH/light browsing,
not a bulk-download or gaming pipe. Apps Script executions cap at
6 minutes (the 20 s read cap stays well inside it).

## Known limitations

- **https via http-proxy/socks5/vless-ws** uses a pure-JS TLS 1.3 client
  in the Worker (`tlsConnect`, SNI = target), because
  `connect().startTls()` sends SNI = proxy hostname and SNI-requiring
  targets (Wikipedia, CDNs) hang. TLS 1.3 + AES-GCM only; targets
  without TLS 1.3 fail with a clear `tls-js:` error (use
  direct/script-direct there). Certificate verification checks SAN,
  validity, EKU, CertificateVerify, and leaf-signed-by-next-cert, but
  is **not anchored to a root store** (none in a Worker) — a proxy
  presenting any chain-signed cert for the right name would pass.
  Outbound option `tlsVerify: "chain"` (default) | `"none"`.
  Worker-only change: no app rebuild, just redeploy `worker.js`.
- **`connect()` cannot dial Cloudflare IP ranges.** A SOCKS5/HTTP proxy
  hosted behind Cloudflare IPs is unreachable as an outbound. VLESS-WS via
  `fetch` Upgrade works fine against Cloudflare-hosted servers — that's
  the usual setup.
- **Quotas.** Apps Script free tier: ~20,000 `UrlFetchApp` calls/day per
  Google account, 50 MB per fetch, 30 concurrent executions per account.
  Batching helps: one chunk of 40 items = 1 UrlFetchApp call. Workers free
  tier: 100k requests/day; each batch chunk is 1 Worker request but up to
  40 subrequests (mind the subrequest limit on the free plan).
- **Raw TCP via tunnel mode; still no UDP.** Tunnel mode (v0.6.0)
  carries TCP through a Durable Object (Telegram MTProto, SSH, raw
  TLS), but UDP is not supported (no QUIC, WireGuard, or UDP DNS),
  there is no half-close, and tunnel connections dial direct from the
  DO (no outbound selection yet). See
  [Tunnel mode](#tunnel-mode-v060-raw-tcp-via-durable-objects) for the
  free-tier math — about one always-on connection fits.
- **Google sees the envelope**: target URLs and headers of relayed
  requests (same trust model as mhrv). Outbound credentials in the Worker
  are *not* visible to Google; inline `o: {...}` credentials are.
- Response cap 32 MB per item in the Worker (Apps Script ceiling).

## Security notes

- `AUTH_KEY` gates client → script → Worker traffic. Treat it like a
  password; rotate by changing it in both places + the client.
- `ADMIN_KEY` (separate secret) gates outbound management. The direct API
  takes it in the `x-admin-key` header; the relay path carries it in the
  envelope through Google — one more reason to keep it distinct from
  `AUTH_KEY` and to prefer the direct path. List responses mask
  passwords/UUIDs, so the app/panel never holds outbound secrets.
- Anyone with the admin key can point your traffic at their proxy —
  guard it like the keys to the tunnel itself.
- Bad auth / unconfigured script returns a decoy HTML page; the Worker
  returns a plain `401`/`503` JSON (it's not the SNI-fronted surface).
- Loop guards: the Worker refuses to fetch itself, refuses proxy→itself
  targets, blocks cloud metadata hosts, and re-checks redirect targets.
- The client's MITM CA is generated per user on-device (phase 2) and must
  never be shared — same rule as mhrv / MITM-DomainFronting.

## Tests

```sh
node --test test/*.test.mjs # unit tests (VLESS/SOCKS5 bytes, HTTP parser,
                           # base64, outbound resolution, header scrubbing,
                           # KV merge/masking/validation, admin auth direct
                           # + relay-op, upsert/delete roundtrip, probe,
                           # tunnel dispatch/auth + TunnelSession lifecycle
                           # against a fake socket)
node --check worker.js     # syntax (ESM)
cp Code.gs /tmp/Code.js && node --check /tmp/Code.js
```

The harness strips the `cloudflare:sockets` import and evals `worker.js`
in a `vm` with stubs, so no build step or wrangler is needed. Live-path
testing (real proxy/VLESS servers) needs a deployed Worker — not covered
here.

## Phase 2 plan

1. **Android app** — native Kotlin rewrite (not an mhrv-rs fork), clean
   Material Design UI, feature parity with mhrv-rs: HTTP + SOCKS5 local
   proxy, TUN mode, per-user **random CA generation** + install flow,
   multi-deployment round-robin, SNI pool + `test-sni`, IP scanner,
   direct/fronting-groups mode, upstream SOCKS5 chaining, stats/logs,
   and an Outbounds section: send proxies to CF KV via the management
   API (direct or relay-op), test them, and select the outbound for
   current traffic (the selector only sets the `o` id — definitions and
   secrets stay in KV).
2. **Tunnel mode** — ✅ backend shipped in v0.6.0 (phase 2.0, TCP
   only): `TunnelSession` Durable Object holding persistent sessions;
   client batches tunnel ops through Apps Script (mhrv "full" mode
   pattern). Unlocks raw TCP (Telegram MTProto, SSH, client-terminated
   TLS). Still future: TLS-in-VLESS (https via vless-ws), tunnel via
   selectable outbounds, UDP via SOCKS5 UDP ASSOCIATE.
3. **Desktop client** — same core, CLI + tray UI (after Android).

## v0.4.1 notes

- **Google domains direct pipe (no MITM), on by default:** Android apps
  don't trust user CAs, so MITMing Google domains only produced
  `CERTIFICATE_UNKNOWN` alerts. Google-owned hosts (google.com,
  googleapis.com, gstatic.com, googleusercontent.com, youtube.com,
  ytimg.com, googlevideo.com, ggpht.com, google.dev, withgoogle.com,
  android.com) now raw-pipe to the pinned Google IP (fallback:
  resolved host), upstream SOCKS5 if configured. Toggle in
  Settings → "Google domains: direct pipe (no MITM)". Chrome still
  uses the CA for non-Google HTTPS; install it as **CA certificate**
  (not Wi-Fi).
- **mtalk / DoT connect fallbacks:** push tries googleIp:5228 →
  googleIp:443 → host:5228 (6s each). If all fail, push needs an
  upstream SOCKS5/VLESS tunnel (phase 2). DoT (853) to a private TUN
  gateway IP redirects to googleIp:853 → 8.8.8.8:853; other
  private-IP targets fail fast.
- **Worker fixes (redeploy worker.js):** http-proxy absolute-URI
  requests now send `Proxy-Authorization` (was 407 on http targets);
  socks5/vless errors name the failing stage (greeting/auth/connect/
  target TLS/HTTP response, WS close code) instead of
  "socket closed early" / "empty response".

## v0.4.0 notes

- **Script-only mode (no Worker):** leave `WORKER_URL` empty (or as the
  `CHANGE_ME` placeholder) in `Code.gs` and Apps Script fetches targets
  directly with `UrlFetchApp`. Egress is Google datacenter IPs; there is
  no outbound selection (`o` ignored — no proxy/VLESS), outbound
  management ops error out, some sites block datacenter IPs, and Apps
  Script UrlFetch quotas apply. The app needs no change. Direct
  fronting mode in the app also works without a Worker for Google
  domains.
- **CA install:** Android forbids in-app CA installation. Settings →
  Certificate authority → *Save CA file*, then install `relay-ca.crt`
  via system settings (Samsung: Biometrics and security → Other
  security settings → Install from device storage → CA certificate).
  The app checks Android's trust store and shows "Installed ✓" /
  "Not installed yet"; until installed, HTTPS fails in Chrome and only
  plain HTTP works. MITM leaf certs carry EKU `serverAuth` and ALPN is
  pinned to `http/1.1` (Chrome's h2 offer must not be negotiated).
- **mtalk / non-443 TLS bypass:** Google push (`mtalk.google.com`,
  port 5228) and any TLS on a non-443 port are raw-piped, never MITM'd
  (long-lived binary protocol). Google hosts connect to the pinned
  Google IP; upstream SOCKS5 is used when configured.
- **Outbound sync:** the Worker list op returns an array
  `[{id, ...def}]`; the app also parses the old object-map form, so
  sync works even before redeploying the Worker. VLESS WS URLs may be
  spelled `https://` (normalized to `wss://`); blank password/UUID on
  edit keeps the stored secret.
- **SNI selection:** VPN tab → Routing → SNI pins one domain (or
  "Rotate all"); the SNI test dialog pins on tap. The default pool
  covers ~30 Google domains; the editor's *Add Google defaults* merges
  missing ones into an existing list.

## Credits

Relay concept and Apps Script pattern: masterking32 (MasterHttpRelayVPN),
therealaleph (mhrv-rs, MIT). Sitra is an independent implementation.

## v0.5.0 notes

- **Apps Script direct outbound** (`script-direct`): built-in pseudo-outbound,
  always in the VPN tab Routing selector and pinned in the Outbounds tab.
  Items carry envelope flag `d:1`; Code.gs fetches them itself via
  UrlFetchApp, bypassing the Worker even when WORKER_URL is configured
  (Google egress, no proxy/VLESS). Per-domain rules can target it too.
  Requires redeploying Code.gs as a new Apps Script version; Worker unchanged.
- UI perfection pass against the Figma design: full Material 3 type/shape
  scales, color roles, AnimatedContent tab transitions, hero pulse/crossfade,
  list/chip appear animations, theme crossfade.

## v0.5.1 notes

- **Learned MITM bypass:** when a client rejects our CA
  (`CERTIFICATE_UNKNOWN`) *and* the CA is installed, that exact host is
  learned (persisted, FIFO cap 200) and future TLS to it raw-pipes to
  the resolved host — apps that pin certs / ignore user CAs stop dying
  on every retry. If the CA is not installed, nothing is learned.
  Manage the list in Settings → "MITM bypass (learned)".
- **DoT fast-fail:** if all port-853 candidates fail (ISP blocks 853),
  later DoT attempts refuse instantly for 5 minutes so Android Private
  DNS falls back to UDP DNS fast; candidate timeout is 3s. In VPN mode
  Relay forwards UDP DNS (10.8.0.1 → 8.8.8.8), so Private DNS can be
  set to Automatic/Off.
- **Log dedupe:** identical log lines within 10s fold into one line
  with a " (×N)" suffix.
- App-only update; no Worker/Code.gs redeploy needed.

## v0.6.0 (mhrv-rs inspired, P1–P10)

- **Traffic shaping** (Settings): block DoH hosts (browsers fall back to
  TUN DNS), drop UDP/443 QUIC and STUN/TURN ports in TUN (TCP fallback),
  YouTube-via-relay toggle, passthrough host list (never MITM/relay),
  local CORS preflight answers, optional envelope padding, X-GraphQL
  cache normalization.
- **Fronting groups**: full editor + shipped catalog (Fastly/Vercel/
  CloudFront, disabled until tested), per-group test and re-resolve.
  Cross-tenant warning applies: only enable groups whose member domains
  are really served by that edge.
- **Quota tracker**: per-account items+calls per Pacific day vs editable
  quota (default 20,000), bars on VPN/Script tabs, 80/95% warnings,
  reset countdown to midnight Pacific.
- **Google IP scan**: probe 28 known frontend IPs, ranked, tap to apply;
  auto-detect via DNS (resolver may be poisoned — scan is authoritative).
- **Per-site stats**: top hosts today (requests/bytes/cache %) in Logs.
- **Relay perf**: keep-alive pool + pre-warm on connect, RTT-adaptive
  batch window.
- **Full tunnel (experimental, default off)**: raw TCP through Apps
  Script → Worker Durable Object → target, no MITM CA needed. Requires
  wrangler deploy (see Tunnel mode section above); dashboard paste
  cannot create the DO binding. Quota-heavy: every read/write op is an
  Apps Script item (~4/min idle per connection).

## v0.6.2 (dispatch precedence, relay pool, blank-page framing)

- **Google hosts never MITM'd while googlePipe is on:** the legacy
  built-in "Google" fronting group was removed from defaults and is
  filtered out of stored settings on load; dispatch precedence is
  passthrough -> blockDoh -> mtalk/non-443 pipe -> googlePipe ->
  fronting groups -> MITM+relay (also in plain-HTTP dispatch).
- **Relay keep-alive pool keyed by (host, SNI):** a connection that
  served `script.google.com` is never reused for the
  `script.googleusercontent.com` redirect. Stale pooled connections
  retry once on a *forced-fresh* connection (previously the retry
  could borrow another stale prewarmed connection and still fail
  with "no response from GET target"); read-side IOExceptions on
  pooled connections retry too.
- **Blank-page framing fixes:** `Accept-Encoding` normalized to
  `gzip` upstream (br/zstd could be decompressed by Worker/UrlFetchApp
  while keeping `Content-Encoding`, rendering blank); writeResponse
  drops a `Content-Encoding: gzip` header when the body lacks gzip
  magic, emits folded `set-cookie` values as separate header lines,
  strips CR/LF from header values, recomputes Content-Length, and
  handles HEAD/204/304 body rules. Relay results log
  `METHOD host -> status, bytes, content-type` for diagnosis.
- **IP-literal TLS** (no SNI hostname) raw-pipes to the IP instead of
  MITM.

## v0.6.1 (HTTPS MITM root-cause fix)

- **Leaf issuer DN bug fixed:** leaves were minted with
  `X500Name(caCert.subjectX500Principal.name)`. Java renders the CA
  subject as `O=Sitra,CN=Sitra CA` and BouncyCastle re-encoded the RDNs
  in that (reversed) order, so the leaf issuer never byte-matched the
  CA subject and chain building failed for every HTTPS site
  (`CERTIFICATE_UNKNOWN`), even with the CA installed. Issuer is now
  parsed from the encoded DN (`X500Name.getInstance(...encoded)`).
  Verified old vs new with openssl/CertPathValidator. The existing CA
  stays valid — no need to reinstall it if already installed.
- **Learned MITM bypass removed** (it masked the bug above): learning
  code, Settings card/dialog, and the persisted host list are gone;
  previously learned hosts are cleared on first load. Manual
  passthrough list and Google pipe remain.
- Settings → Certificate authority gains **Test MITM**: mints a leaf
  through the production path and PKIX-validates the chain locally.
- App-only update; no Worker/Code.gs redeploy needed.

## v0.6.3 (relay timeout, stage traces, fallback, self-test)

- **Stage traces:** relay failures and slow (>5 s) successes log a
  trace line: script, SNI used (pinned SNI such as www.google.com is
  used for both POST and redirect GET; pool entries with a different
  SNI are pruned), googleIp, payload/response sizes, and per-stage
  timings (connect/TLS or borrow-pooled -> POST sent -> POST response
  -> redirect -> redirect GET response). Timeout errors name the
  stage, e.g. "relay timeout at POST response (script
  execution/worker fetch slow) after 25012ms".
- **Timeouts + failover:** relay socket read timeout is 25 s (relay
  sockets only; raw pipe unaffected). Failover across script IDs;
  a single script retries once on a forced-fresh connection;
  repeated timeouts blacklist a script for 2 minutes. Overall item
  deadline 45 s including fallback, after which Chrome gets a
  rendered HTML 502 naming the failing stage (never blank/hang).
- **Worker direct-fetch timeout:** `AbortSignal.timeout(20s)` on the
  direct outbound (covers probe); timeouts return
  `direct fetch timed out after 20s: <host>`. **Redeploy worker.js**
  (paste over, keep secrets/bindings) for this part.
- **Script-direct fallback** (Settings -> Traffic shaping, default
  on): if a GET/HEAD via a Worker outbound fails/times out, retry
  once with Apps Script fetching directly (`d:1`).
- **Relay self-test** (Settings -> Diagnostics -> Test relay):
  fetches example.com over https + http via the current outbound and
  via Apps Script direct, bypassing MITM/cache; dialog + log report
  per-path status/bytes/ms/stage error plus SNI + googleIp.
- Envelope responses with `Content-Encoding: gzip` are decompressed
  before JSON parsing.
- **SOCKS5 ATYP bug fixed:** `buildSocks5Connect` reused the VLESS
  address encoder (domain=2, IPv6=3); SOCKS5 ATYP is domain=3,
  IPv6=4, so domain targets were rejected by the server closing
  during CONNECT. Separate `encodeSocksAddress`/`encodeVlessAddress`
  with byte-exact unit tests. **Worker redeploy required.**
- **VLESS link import:** dials the link address, stores host/sni
  params as the WS Host header override (editable in the form);
  empty-response errors now include upgrade status + first response
  bytes hex. Re-import existing vless links to pick up address/host.

## v0.6.4 (VLESS SNI correction)
Worker `fetch()` cannot set TLS SNI separately from the URL host, so
vless-ws outbounds whose link address is a CDN anycast IP (host/sni =
domain, e.g. Vercel) must dial the **domain**, not the IP — fetching
`wss://<IP>/...` sends SNI=<IP> and the edge cannot route it. App
import now stores `url=wss://<host><path>` and keeps the link address
in a display-only `address` field. The Worker also rewrites an
IP-literal URL hostname to `outbound.host` at fetch time, so
already-imported IP-form outbounds work without re-import. Redeploy
worker.js + rebuild app; re-import optional.

## v0.8.0 Downloader

Two paths, both in the Downloader tab. Downloads run in a foreground
service (dataSync) with progress notification; job state is persisted,
so pause/resume survives restarts. Finished files are copied to the
Downloads folder (Android 10+) and can also be exported via the system
file picker.

### Path A — chunked range downloads through the relay (no setup)

Paste a URL, tap **Relay ranges**. The app probes with
`Range: bytes=0-0`, then fetches chunks (default 4 MB, adjustable
1–16 MB, up to 4 parallel) through the normal relay envelope using the
selected outbound. Each chunk costs ~1 Apps Script item + ~1
Cloudflare request against the daily quotas (a 1 GB file at 4 MB
chunks ≈ 256 of each). Per-chunk retry/backoff and a persisted chunk
bitmap give resume. Requirements/limits:

- The origin must support Range (206). If it does not, small files
  (≤24 MB) fall back to a single relay response; larger ones need
  path B.
- Use a **Worker outbound**. Apps Script direct (`d:1`) goes through
  UrlFetchApp, which may drop the Range header — the probe detects
  this and the job fails with a hint instead of corrupting the file.
- Optional SHA-256 field is verified on completion.

### Path B — GitHub Actions → encrypt/split → Google Drive

For sources that block the relay or lack Range support. A workflow in
your own repo downloads the file, optionally encrypts it
(AES-256-GCM, PBKDF2-HMAC-SHA256 200k, per-part nonce/AAD — format
`gnet-download-v1`), splits it (default 100 MB parts), uploads parts
to Drive, and publishes `manifest.json` as a workflow artifact. The
app polls the run, downloads the parts (directly, or via relay ranges
if enabled), verifies checksums, decrypts and reassembles.

Setup (one time):

1. Create a **private** GitHub repo for downloads. Copy
   `.github/workflows/gnet-download.yml` and `scripts/` from this
   package into it.
2. Google Cloud: create a service account, download its JSON key,
   enable the Drive API. Create a Drive folder and share it with the
   service account's email (Editor). Note the folder id (from its URL).
3. Repo secrets (Settings → Secrets and variables → Actions):
   `GDRIVE_SA_JSON` = the service-account key JSON;
   `GNET_DOWNLOAD_PASSPHRASE` = your encryption passphrase.
4. Create a **fine-grained personal access token** scoped to that
   repo only, with **Actions: read and write** (Metadata read is
   implied). In the app: Downloader → Pipeline settings → repo
   (`owner/repo`), token, Drive folder id, and the same passphrase.
   The token/passphrase are stored encrypted on the phone
   (AndroidKeyStore) and are never part of config export.

Honest caveats:

- Using GitHub Actions as a download proxy is outside GitHub's
  intended use; keep the repo private and volumes modest — a ban
  would kill this path. Runner limits apply (~14 GB disk, 6 h job).
- Drive parts are owned by the service account; the app does not
  delete them after assembly (clean the folder manually, or the
  parts accumulate against the service account's storage).
- The app talks to api.github.com and drive.google.com directly for
  this path; if those are filtered on your network, enable "Fetch
  parts via relay" for the parts (dispatch/polling still needs
  api.github.com).
- Manifest artifacts expire after 7 days; fetch parts before then
  (the app stores part ids once the manifest is read, so only the
  first fetch is time-sensitive).

## v0.10.0

- UI: red CA-warning border; ping tags with color thresholds on IP scan
  and SNI pool results (green <=500ms, amber <=1000ms, red above) and
  deployment tests (green <=2000ms, amber <=4000ms, red above), shown
  in front of the row actions. Normal dark mode is dark grey again;
  pure black only in AMOLED.
- Performance: settings writes are optimistic + debounced, unrelated
  DataStore writes (traffic totals) no longer recompose the UI, heavy
  startup work (BouncyCastle, ledgers, download store) moved off the
  main thread, R8 minify/shrink enabled for debug (the Actions APK)
  and release, splash screen + baseline profile added.
- Telegram: built-in TDLib client (io.github.tdlib-android:core:0.1.6,
  pinned, arm64-v8a only; APK grows ~21MB). Enter your own api_id /
  api_hash from my.telegram.org in the Telegram tab (stored encrypted).
  With "Via Sitra proxy" on, TDLib connects through the local SOCKS5
  proxy before login. Trust note: this is a young single-maintainer
  prebuilt native library holding a Telegram session; it is pinned and
  never auto-upgraded. Escape hatch is building TDLib from source.

## v0.11.0

- Telegram rewritten on Telethon (embedded CPython 3.12 via Chaquopy
  16.0.0, arm64-v8a only, lazy init on first Telegram-tab use).
  TDLib removed: its raw MTProto TCP stream cannot ride the
  request/response Apps Script relay. Instead MTProto HTTP transport
  is used — each packet is POSTed to http://<dc-ip>/api through the
  relay envelope (binary base64 both ways; payload is MTProto
  encrypted). Updates arrive piggybacked on RPC responses; while the
  tab is open the client polls updates.GetState every 15s, paused
  when the tab closes to save quota. Text-first: dialogs, history,
  send/receive text; media shows as a label, no media download yet.
  api_id/api_hash prefilled, session stored KeyStore-encrypted.

## v0.11.1

- Telegram packets force the Worker `direct` outbound (script-direct /
  UrlFetchApp cannot fetch bare Telegram DC IPs), 60s per-packet
  deadline with bridge retries, no script blacklisting from Telegram
  timeouts, packets bypass relay batching, per-packet timing in Logs.
  Relay redirect following now loops up to 3 redirects.

## v0.11.2

- Build fix: Actions `generateDebugPythonRequirements` failed with
  "buildPython version 3.14.4 is incompatible" — Chaquopy .pyc
  compilation uses the host Python, which must match the embedded
  CPython 3.12, and GitHub runners default to 3.14. Fixed both
  layers: the workflow pins Python 3.12 via actions/setup-python,
  and Chaquopy `pyc { src/pip/stdlib = false }` so the build never
  depends on the host Python version (local builds included). Cost
  is only in-memory .py compilation on first Telegram open, which
  is already lazy. No app behavior change, no backend redeploy.

## v0.11.3

- Telegram DC HTTP 403 fixed. Root cause: packets went to the bare-IP
  endpoint `http://<dc-ip>/api`, and Cloudflare Workers `fetch()`
  refuses IP-literal URLs (403 with 17-byte body `error code: 1003`).
  Packets now POST to the web-DC endpoint
  `https://<dc-name>.web.telegram.org/apiw1` (pluto/venus/aurora/
  vesta/flora by dc_id) — the same MTProto HTTP transport Telegram
  Web uses. Verified live from a desktop egress: req_pq -> resPQ on
  all five web DCs, and a full Telethon auth-key DH +
  initConnection + help.getConfig over venus. Cloudflare/Google
  egress to that endpoint is first exercised on device.
- Bridge retries: 3x Worker `direct`, then 1x script-direct (Google
  egress; possible now that the endpoint is a domain UrlFetchApp can
  fetch). Errors now include status, endpoint, outbound and the
  response-body preview, and the final failure logs its full stack
  trace to Logs. No backend redeploy needed.

## v0.11.4

- Telegram long-poll stall fixed. Most packets answered in 1.5-4.6s,
  but one recurring 104B packet (updates long-poll: the DC holds the
  HTTP response) was killed by the Worker's 20s direct-fetch ceiling
  on all 3 direct attempts, then succeeded via script-direct in
  27-58s. Telethon never sends `http_wait`, so there is no max_delay
  knob; instead the envelope gained a per-item fetch-timeout field
  `ft` (Worker clamps 1-120s, default 20s) and Telegram packets ask
  for 55s with a 90s app read deadline. Direct attempts capped at 2
  before the script-direct fallback. Outgoing packet request types
  are now logged to Logs for diagnosis.
- **Redeploy required:** paste the new `worker.js` over the deployed
  Worker (keep secrets + KV binding). Code.gs unchanged (UrlFetchApp
  has no timeout option). Without the redeploy the app still works
  as v0.11.3 (old Worker ignores `ft`).

## v0.11.5

- Telegram 25s hold removed. The held 104B packet was identified as
  Telethon's internal MsgsAck-only batch: with no `http_wait` in the
  container the DC defaults to `max_wait=25000`ms and holds the HTTP
  response, blocking the synchronous relay send loop behind it
  (connect took 33s in VM reproduction). Fix, proven against the
  real DC: inject `HttpWait(0,0,0)` only into ack/service-only
  batches (no TLRequest) at MessagePacker level, riding the same
  container at no extra relay cost; ack packets return in one relay
  RTT and idle sends nothing. RPC batches are untouched (max_wait=0
  there breaks same-response delivery). The v0.11.4 55s Worker fetch
  ceiling stays as a safety net.
- **Redeploy reminder:** if the v0.11.4 `worker.js` was not yet
  pasted over the deployed Worker, do it now (keep secrets + KV
  binding); Code.gs unchanged.

## v0.11.6

- Settings → Relay options → **Web request timeout (seconds)**
  (default 20, clamped 5-120, persisted + exported with the rest of
  the config; old configs without it load as 20). Relayed web
  requests send it as envelope `ft`, and the app-side read deadline
  (timeout + 15s Apps Script overhead) and overall item deadline
  scale with it — previously a flat 25s read / 45s deadline would
  have cut off any value above ~20s. The script-direct fallback
  inherits the same bound app-side. Telegram (fixed 55s `ft`),
  diagnostics probes and downloader chunks are unchanged.
- Includes v0.11.5 (Telegram ack-only `HttpWait(0,0,0)`); build
  0.11.6 instead of 0.11.5. About version text corrected to match.
- **Redeploy reminder:** the v0.11.4 `worker.js` (per-item `ft`)
  still must be pasted over the deployed Worker if not done yet
  (keep secrets + KV binding); Code.gs unchanged. No new backend
  change in this version — on an old Worker the timeout setting
  only bounds the app side, the Worker fetch stays capped at 20s.

## v0.11.7

- Telegram login card gains **Import session**: paste a Telethon
  session string generated locally (same api_id/api_hash as in the
  app) and it is validated on-device (parse only, no network),
  stored KeyStore-encrypted like a normal login session, and used
  to connect — an already-authorized session skips sendCode, for
  when Telegram refuses to send a code to the api pair in use. A
  string that does not parse is rejected and the stored session is
  left untouched. The pasted string is never logged; treat it as
  full account access and never share it.
- Includes v0.11.6; build 0.11.7 instead of 0.11.6.
- **Redeploy reminder:** no backend change in this version. The
  v0.11.4 `worker.js` (per-item `ft`) still must be pasted over the
  deployed Worker if not done yet (keep secrets + KV binding);
  Code.gs unchanged.

## v0.11.8

- **Telegram routing fix (root cause of the API flood):** Telegram
  packets no longer force the Worker `direct` outbound. They obey
  the **selected outbound** like web traffic (HTTP proxy / SOCKS5 /
  VLESS-WS through the Worker, script-direct allowed), with fallback
  chain selected -> direct -> script-direct (deduped, bounded
  attempts, outbound + attempt logged per packet). Forcing `direct`
  egressed from a Cloudflare edge IP and Telegram flood-limited
  sendCode from it; the same login through a chosen proxy worked.
  Changing the selected outbound restarts Telegram with the new
  bridge. Packets also pin `Accept-Encoding: identity` so proxy
  paths never gzip MTProto replies. Worker test added for the
  apiw1 HTTPS POST binary-body shape through the socket paths.
- **Login with session string** is now a checkbox on the Telegram
  login card that reveals the session textbox + Import button
  (validated, KeyStore-encrypted, as in v0.11.7).
- **Export session:** when logged in (or a session is stored),
  Export session with a full-access warning and confirm dialog,
  then copy to clipboard or share. The string is never logged.
- Includes v0.11.7; build 0.11.8 instead of 0.11.7.
- **Redeploy reminder:** no backend change in this version. The
  v0.11.4 `worker.js` (per-item `ft`) still must be pasted over the
  deployed Worker if not done yet (keep secrets + KV binding);
  Code.gs unchanged.

## v0.11.9

- **JS TLS fixed for TLS 1.2-only edges (Telegram via proxy):**
  every packet through the selected HTTP proxy (`rz`) failed with
  `tls-js: server alert protocol_version` and fell back to direct.
  Root causes: the JS ClientHello offered TLS 1.3 only (some
  `venus.web.telegram.org` edges are TLS 1.2-only nginx,
  ECDHE-RSA-AES128-GCM; others negotiate 1.3), and it appended a
  middlebox-compat ChangeCipherSpec right after ClientHello, which
  a TLS 1.2 server reads in the wrong state
  (`unexpected_message`). `worker.js` tls-js now offers
  TLS 1.3 + 1.2 with ECDHE+AES-GCM suites, extended master secret
  and renegotiation_info, sends no early CCS, and implements the
  full TLS 1.2 fallback (ServerKeyExchange signature verify incl.
  RSA-PSS, ECDHE X25519/P-256, EMS/plain master secret, PRF,
  AES-GCM record layer, Finished verify both ways). TLS 1.3 path
  unchanged for Wikipedia/example etc. Verified: local TLS
  1.2-only servers (RSA AES128-GCM, ECDSA AES256-GCM) end-to-end,
  live CONNECT harness to venus apiw1 (TLS OK, HTTP 200) and
  example/Wikipedia, worker tests 47/47.
- **Outbound failure memory:** if the selected outbound fails
  twice with a tls-js server alert, Telegram skips it for the
  rest of the session (fallback only, logged once), instead of
  paying ~4s of doomed attempts per packet. Resets on Telegram
  restart / outbound change.
- Phone login with the published api pair still returns
  `ApiIdPublishedFloodError` (expected); session-string login
  works and is unaffected.
- **Redeploy required:** paste the new `worker.js` over the
  deployed Worker (keep secrets + `OUTBOUNDS_KV` binding);
  Code.gs unchanged. Without it, proxy-outbound Telegram keeps
  failing over to direct.
- Includes v0.11.8; build 0.11.9 instead of 0.11.8.

## v0.11.10

- **VLESS-WS:** request header now sent as its own WS message
  (payload in the next) — Xray accepts header+payload coalesced,
  several JS VLESS-WS servers parse only the first message.
  Response version byte validated; errors now include stage +
  first-bytes hex/ascii + close code. Mock-server tests added
  (correct, split header, addons, 13-byte text rejection).
- **Redeploy worker.js** (keep secrets + KV); Code.gs unchanged.

## v0.11.11

- **VLESS-WS Blob fix:** Cloudflare Workers deliver binary WS
  messages as `Blob` by default; the message handler stringified
  them to `"[object Blob]"` (13 bytes) and parsed that as VLESS
  data. Now `binaryType='arraybuffer'` is set and Blob messages
  are converted via `arrayBuffer()` in order; sends always use
  exact ArrayBuffers. Regression test added (52/52).
- **Redeploy worker.js** (keep secrets + KV); Code.gs unchanged.

## v0.12.0

- **Utilities tab** replaces the Downloader/Telegram tabs:
  Browser (inactive), Downloader, Telegram, Cloudflare (new),
  GitHub (inactive), Email (inactive). Each utility has a persisted
  "Use Sitra" switch: on routes its calls through the relay
  envelope + selected outbound, off connects directly from the app
  (applied by Cloudflare and Telegram; Downloader behavior
  unchanged, switch stored).
- **Cloudflare manager** (API token, multi-account, tokens
  KeyStore-encrypted): Workers list/create from scratch/upload
  file/edit/deploy/delete; KV namespaces create + key
  explore/get/put/delete; D1 create + tables + SQL console;
  worker variables, secrets (write-only, names listed) and
  KV/D1 bindings; domain/zone check. Single-file module Workers;
  D1 explore is basic (tables + run SQL + rows).
- **Telegram multi-account**: per-account session + api pair,
  switch/add (session import or phone login)/remove; the legacy
  single session migrates in as account #1.
- Fixes: back button closes logs / utility page / returns to the
  VPN home tab before exiting; Config download/upload/copy button
  text centered; About version centered (and updated); lifetime
  upload/download totals get a reset button on the VPN card.
- App only; no backend redeploy needed for this version.

## v0.12.1

- Outbound options trimmed to Test/Edit/Duplicate/Delete with icons.
- Back navigation steps exactly one level everywhere (chat ->
  dialogs -> utility page -> utilities list -> VPN home -> exit);
  nested in-page back buttons removed.
- Cloudflare: worker editor gains Upload file; KV/D1 copy-ID
  buttons; account card only on the Cloudflare home page; worker
  detail shows its workers.dev address + custom domains with a
  workers.dev domain on/off switch.
- KV value write fixed: body now sent as application/octet-stream
  (text/plain was rejected by the CF API).
- "Use Sitra" switches persist in their own DataStore key with
  immediate atomic writes, so stale whole-settings snapshots can
  no longer flip them back on.
- Telegram: Export/Logout in the account box, Refresh in header.
  Downloader/Telegram headers unified with Cloudflare style.
- Top bar shows bold "Sitra ● <Tab>"; in-page About/Settings/
  Utilities headers removed.
- No backend redeploy needed.

## v0.13.0

- Telegram background requests cut: 20s adaptive poll (60s backoff
  on errors), skipped while any RPC/relay post is in flight, single
  poll task, no dialog refetch per incoming message. Utilities list
  gains a Stop button per item (Telegram client, downloader jobs,
  AI generation; Cloudflare requests finish on their own).
- AI utility: Workers AI chat with the active Cloudflare account
  token, model picker, Use Sitra switch respected.
- Bigger bold "Sitra ● Tab" top bar. New Script tab next to VPN
  holds Routing, Setup and Google IP scan; VPN tab gets a
  redesigned connection card and a Connect/Disconnect FAB.
- Local proxy HTTP/SOCKS5 ports + Save now share one row.
- Telegram complete: media shown as file details only (type, size,
  duration, dimensions) with download-on-tap, then view/open;
  stickers, video stickers and video messages follow the same
  policy. Dialogs/messages/downloaded files cached locally and
  shown instantly. History loads 20 at a time, older on scroll.
  Full profiles (bio, username, phone, birthday, members, bot
  commands, avatar on demand), bot inline/reply buttons and
  commands, join by link/id, start bot by id, reactions, forward,
  copy, reply, quote-reply, delete for me/everyone, formatted text
  rendering + markdown-ish composing (**bold** __italic__ `mono`
  ||spoiler|| ~~strike~~ > quote, links), simple file upload.
  Best-effort limits: profile music/videos depend on Telethon TL
  layer (empty on 1.36), custom-emoji reactions skipped.
- No backend redeploy needed.
