# Sitra

Free-tier DPI bypass for Android with selectable outbounds, plus a set of
built-in utilities. No paid server needed: you deploy two free pieces
(Google Apps Script + a Cloudflare Worker) and the app relays through them.

```
Sitra app ──TLS, SNI=www.google.com──▶ Apps Script (Code.gs)
          ◀────── JSON envelope ──────        │
                                              ▼ UrlFetchApp
                                       Cloudflare Worker (worker.js)
                                              │
                        direct / script-direct / HTTP proxy /
                        SOCKS5 / VLESS-WS outbound (your choice)
                                              ▼
                                           internet
```

- **Apps Script** is the Google-fronted entry point that survives heavily
  restricted networks. It only authenticates and forwards.
- **The Worker** does the real fetching through an outbound you pick
  per request. Outbound definitions (proxy/VLESS credentials) live in
  Cloudflare KV, never in the app and never pass through Google.
- **The app** (native Kotlin, `com.sitra.app`) provides a local
  HTTP/SOCKS5 proxy + VPN (TUN) mode with a per-user random MITM CA
  generated on-device.

Version history: see [CHANGELOG.md](CHANGELOG.md).

## Setup

Order matters: Worker first, then Apps Script, then the app.
Pick one long random secret now — this is your `AUTH_KEY`, used in all
three places. Treat it like a password.

### 1. Cloudflare Worker

Dashboard way (no tunnel mode):

1. Cloudflare dashboard → Workers → Create → paste `worker.js`, deploy.
2. Worker → Settings → Variables and Secrets → add secret `AUTH_KEY`
   (your secret) and a second, different secret `ADMIN_KEY`
   (for managing outbounds from the app).
3. Storage & Databases → KV → create a namespace (e.g. `sitra-outbounds`).
   Then Worker → Settings → Bindings → add KV namespace with variable
   name exactly **`OUTBOUNDS_KV`** pointing at it.
4. Note the Worker URL, e.g. `https://sitra.<you>.workers.dev/`.
   Opening it in a browser shows `Sitra worker` (health check).

Wrangler way (needed only for raw-TCP tunnel mode):

```sh
npm install -g wrangler
wrangler login
wrangler kv namespace create OUTBOUNDS_KV   # paste the id into wrangler.toml
wrangler secret put AUTH_KEY
wrangler secret put ADMIN_KEY
wrangler deploy
```

### 2. Google Apps Script

1. [script.google.com](https://script.google.com) → New project →
   paste `Code.gs` (also embedded in the app: About tab).
2. At the top set `AUTH_KEY` (same secret) and `WORKER_URL`
   (your Worker URL from step 1).
3. Select function **`authorizeSitra`** and Run it once; approve every
   permission (external requests + Gmail, used by the Email utility).
   Skipping this makes Google return HTTP 403 for everything.
4. Deploy → New deployment → **Web app** → Execute as **Me**,
   Who has access **Anyone** (not "Anyone with Google account").
   Copy the **Deployment ID**.
5. Updating later: paste new `Code.gs` keeping your `AUTH_KEY` /
   `WORKER_URL`, run `authorizeSitra()` again, then Deploy → Manage
   deployments → edit → **New version**. Saving alone does not deploy.

Script-only mode (no Worker): leave `WORKER_URL` empty and the script
fetches directly (`script-direct` outbound). No proxy/VLESS selection,
egress is Google datacenter IPs.

### 3. App

1. Install the APK (Releases, or the Actions artifact — see below).
2. Script tab → Setup → Deployments → add your Deployment ID + `AUTH_KEY`
   (+ `ADMIN_KEY` if you want to manage outbounds).
3. Script tab → Setup → CA Certificate → generate and install the CA
   (Android Settings → Security → Install certificate). The CA is unique
   to your phone; never share it. Without it, HTTPS through the local
   proxy/VPN cannot be intercepted and will fail.
4. Script tab → Setup → Outbounds → add a proxy/VLESS outbound, or use
   the built-ins: `direct` (Worker fetch) and `script-direct`
   (Apps Script fetch, the default).
5. VPN tab → Connect. The shield turns green when the connection test
   passes. Local proxy ports (HTTP/SOCKS5) are on the VPN tab for apps
   that take a proxy manually.

More Google accounts = more Apps Script quota; add extra deployments
and the app spreads requests across them.

## Utilities

Each utility has a **Use Sitra** switch (route through the relay or not)
and a Stop button. Available: Browser, Downloader, Telegram
(Telethon over the relay; session-string login recommended — a Termux
session generator script is in the About tab), Cloudflare manager,
AI (Cloudflare Workers AI + Groq), Email (Gmail through your own
Apps Script; "use same script" reuses the relay deployment), GitHub,
Prices (crypto/currency/gold incl. dollar/IRR), RSS (Persian news
defaults), and Mahsa Alert map layers.

## Limits (free tiers)

- Apps Script: ~20,000 fetch calls/day per Google account.
- Cloudflare Workers: 100,000 requests/day.
- TCP/HTTPS only through the relay — no UDP (no QUIC/WireGuard);
  apps fall back to TCP. The app blocks QUIC so they don't stall.
- Response cap ~32 MB per item; large downloads use the Downloader.

## Build

GitHub Actions builds the debug APK on every push to `android/**`
(artifact `g-net-debug-apk`). Locally: JDK 17 + Android SDK, then
`cd android && ./gradlew assembleDebug`. Telegram uses Chaquopy
(CPython 3.12, arm64).

### Signed release

One-time: generate a keystore and keep it backed up offline forever —
losing it means signed updates can never install over old ones.

```sh
keytool -genkeypair -v -keystore sitra.keystore -alias sitra \
  -keyalg RSA -keysize 2048 -validity 10000
base64 -w0 sitra.keystore > sitra.keystore.b64
```

Add four repo secrets (Settings → Secrets and variables → Actions):
`KEYSTORE_BASE64` (contents of the `.b64` file), `KEYSTORE_PASSWORD`,
`KEY_ALIAS` (`sitra`), `KEY_PASSWORD`.

Then Actions → **Build Sitra Android** → Run workflow → check
**signed_release** → Run. It builds `assembleRelease`, verifies the
signature, and publishes a GitHub Release `v<version>` with the APK.

Note: a signed APK will not install over the debug APK (different
signature). Export a Sitra backup first (Settings → Backup), uninstall
debug, install signed, restore.

## Security notes

- `AUTH_KEY` gates app → script → Worker. Anyone holding it plus your
  Deployment ID can use your relay — and read/send your Gmail if the
  Email bridge is authorized. Keep it long and private; rotate by
  changing it in Worker, script, and app.
- `ADMIN_KEY` gates outbound management; keep it different from
  `AUTH_KEY`. Anyone with it can point your traffic at their proxy.
- Google sees relayed target URLs/headers (same trust model as mhrv);
  outbound credentials stored in KV do not pass through Google.
- Logs in the app redact tokens, keys, and sessions.

## Tests

```sh
node --test test/*.test.mjs
node --check worker.js
```

## Credits

Relay concept and Apps Script pattern: masterking32
([MasterHttpRelayVPN](https://github.com/masterking32/MasterHttpRelayVPN)),
therealaleph ([mhrv-rs](https://github.com/therealaleph/MasterHttpRelayVPN-RUST),
MIT). Sitra is an independent implementation. Mahsa Alert data ©
MahsaNet, CC BY 4.0.
