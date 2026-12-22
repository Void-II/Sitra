/**
 * G-net — Cloudflare Worker relay with selectable outbounds (phase 1)
 * =====================================================================
 *
 *   G-net client -> Apps Script (Code.gs) -> THIS WORKER -> outbound -> target
 *
 * Outbounds: direct | http-proxy | socks5 | vless-ws.
 * Selection is per request item, field `o` = outbound id defined below
 * (Apps Script doPost cannot read HTTP headers, so selection travels in the
 * JSON envelope, never in a header). Credentials live HERE, in the Worker,
 * so they never pass through Google.
 *
 * Inline outbounds: an item may instead carry `o: {type:..., ...}`.
 * ⚠ WARNING: inline outbound credentials pass through Google Apps Script
 * (and sit in the client config). Personal use / testing only — prefer ids.
 * Set ALLOW_INLINE_OUTBOUNDS = false (or env ALLOW_INLINE_OUTBOUNDS="false")
 * to forbid them.
 *
 * Config overrides (optional, no code edit needed):
 *   env.AUTH_KEY          — overrides AUTH_KEY below (use a Worker secret)
 *   env.ADMIN_KEY         — management-API key (secret); falls back to AUTH_KEY
 *   env.OUTBOUNDS_JSON    — JSON object merged over OUTBOUNDS below
 *   env.OUTBOUNDS_KV      — KV binding; key "outbounds" holds the same JSON.
 *                           This is the primary store: the app manages
 *                           proxies through the API below, no redeploy.
 *
 * Outbound merge precedence (later wins):
 *   built-in defaults (direct) <- OUTBOUNDS const <- env.OUTBOUNDS_JSON <- KV
 *
 * Management API (admin key required, fail-closed):
 *   Direct (header `x-admin-key`):
 *     GET    /api/outbounds          list (secrets masked)
 *     POST   /api/outbounds          upsert {id, ...def} into KV
 *     DELETE /api/outbounds/:id      delete from KV ("direct" refused)
 *     POST   /api/outbounds/test     probe {id} or {def} -> {ok,status,ms}
 *   Via Apps Script relay (workers.dev may be filtered for the app):
 *     POST   /api/relay-op           {op, admin, data} — same handlers;
 *     op in outbounds.list|upsert|delete|test. Code.gs forwards the
 *     client envelope {k, op, admin, data} here. NOTE: in this path the
 *     admin key transits Google — prefer the direct path when reachable
 *     and use a separate ADMIN_KEY distinct from AUTH_KEY.
 *
 * Tunnel mode (v0.6.0, phase 2.0 — raw TCP via Durable Objects):
 *   An envelope item carrying `t` instead of `u` is a tunnel op against
 *   a persistent TCP connection held by a TunnelSession Durable Object
 *   (one DO instance per session id, env.TUNNEL binding):
 *     {t:{op:"open",  sid, host, port}}        -> {t:{op,sid,ok,host,port}}
 *     {t:{op:"write", sid, data:"<base64>"}}   -> {t:{op,sid,ok,written}}
 *     {t:{op:"read",  sid, wait:<ms>}}         -> {t:{op,sid,ok,data,closed}}
 *     {t:{op:"close", sid}}                    -> {t:{op,sid,ok,closed:true}}
 *     any failure                              -> {e:"..."} (per item)
 *   sid: client-generated, 8-64 chars [A-Za-z0-9._-], unique per live
 *   connection (UUID or 32+ hex chars recommended). Read long-polls up
 *   to `wait` ms (default 15000, capped 20000) and returns at most
 *   256 KiB per item; write chunks are at most 256 KiB. TCP only (no
 *   UDP, no half-close), direct from the DO (outbound `o` is ignored
 *   for tunnel items in phase 2.0). Requires deploying with wrangler
 *   (DO binding TUNNEL) — dashboard paste cannot create the binding;
 *   without it tunnel items return a clear "not configured" error and
 *   all phase-1 traffic keeps working. See README "Tunnel mode".
 *
 * https targets via http-proxy/socks5/vless-ws use a pure-JS TLS 1.3
 * client (tlsConnect below) over the tunnelled stream, SNI = target.
 * (connect().startTls() sent SNI = proxy hostname, hanging SNI-requiring
 * targets.) Cert verification: SAN/validity/EKU/CertificateVerify +
 * leaf-signed-by-next-cert; no root-store anchoring (see tls-js header).
 * Outbound def option tlsVerify: "chain" (default) | "none".
 *
 * Known limitations (see README.md for detail):
 *   - JS TLS is TLS 1.3 + AES-GCM only; a target without TLS 1.3 fails
 *     with a clear tls-js error (use direct/script-direct for those).
 *   - connect() cannot dial Cloudflare IP ranges, so a proxy/VLESS server
 *     hosted behind Cloudflare IPs is unreachable via socks5/http-proxy
 *     outbounds (vless-ws via fetch Upgrade is fine — that's the point).
 *
 * Inspired by MasterHttpRelayVPN / mhrv-rs (masterking32; therealaleph/
 * MasterHttpRelayVPN-RUST, MIT) and its Cloudflare Worker variant pattern.
 * Written fresh for G-net.
 */

import { connect } from 'cloudflare:sockets';

// ── Configuration ────────────────────────────────────────────────────────────
// Fail-closed placeholder: until replaced (or env.AUTH_KEY is set), the
// Worker refuses every request.
const AUTH_KEY = 'CHANGE_ME_TO_A_LONG_RANDOM_SECRET';
const ALLOW_INLINE_OUTBOUNDS = true;

const OUTBOUNDS = {
  // Always available. Worker fetch() straight to the target.
  direct: { type: 'direct' },

  // HTTP proxy. For https targets: CONNECT + JS TLS 1.3 (SNI = target).
  // 'my-http': {
  //   type: 'http-proxy',
  //   host: 'proxy.example.com', port: 8080,
  //   username: 'user', password: 'pass',   // optional
  // },

  // SOCKS5 proxy (no-auth or username/password). Domain targets are sent
  // as domains, so DNS resolves at the proxy, not here.
  // 'my-socks': {
  //   type: 'socks5',
  //   host: 'socks.example.com', port: 1080,
  //   username: 'user', password: 'pass',   // optional
  // },

  // VLESS over WebSocket (e.g. a VLESS-WS inbound on a VPS, or a
  // Cloudflare-hosted VLESS worker). https targets: JS TLS inside WS.
  // 'my-vless': {
  //   type: 'vless-ws',
  //   url: 'wss://vless.example.com/path',  // ws:// or wss://
  //   uuid: '00000000-0000-4000-8000-000000000000',
  //   // host: 'cdn.example.com',           // optional Host header override
  // },
};

const MAX_BATCH_ITEMS = 200;
const MAX_RESPONSE_BYTES = 32 * 1024 * 1024; // Apps Script caps ~50 MB
const SOCKET_TIMEOUT_MS = 25000;
const FETCH_TIMEOUT_MS = 20000; // direct fetch + probe ceiling
const MAX_REDIRECTS = 5;
const KV_KEY = 'outbounds';
const KV_CACHE_TTL_MS = 10000; // in-isolate cache; saves KV read quota
const PROBE_URL = 'http://example.com/';
const OUTBOUND_TYPES = new Set(['direct', 'http-proxy', 'socks5', 'vless-ws']);

// Tunnel mode (phase 2.0). Chunk caps keep one envelope item comfortably
// inside Apps Script payload limits after base64 (+33%).
const TUNNEL_MAX_CHUNK_BYTES = 256 * 1024;  // per write item / read result
const TUNNEL_BUFFER_CAP_BYTES = 1024 * 1024; // per-session DO read buffer
const TUNNEL_MAX_WAIT_MS = 20000;            // read long-poll cap
const TUNNEL_DEFAULT_WAIT_MS = 15000;
const TUNNEL_IDLE_TIMEOUT_MS = 120000;       // no op for 120 s -> close
const TUNNEL_OPS = new Set(['open', 'write', 'read', 'close']);

const SCRUB_HEADERS = new Set([
  'host', 'content-length', 'connection', 'proxy-connection', 'keep-alive',
  'te', 'trailer', 'transfer-encoding', 'upgrade', 'proxy-authorization',
  'x-forwarded-for', 'x-forwarded-host', 'x-forwarded-proto', 'x-real-ip',
  'forwarded', 'via', 'cf-connecting-ip', 'cf-ipcountry', 'cf-ray',
  'cf-visitor', 'true-client-ip', 'fastly-client-ip', 'x-client-ip',
  'x-cluster-client-ip',
]);

// Targets that must never be fetched, whatever the outbound (SSRF hygiene;
// the auth key is the real gate, this is belt-and-braces).
const BLOCKED_HOSTS = new Set([
  '169.254.169.254', 'metadata.google.internal', 'metadata.google',
]);

// ── Entry point ──────────────────────────────────────────────────────────────

export default {
  async fetch(request, env) {
    // Top-level guard: an uncaught throw here makes Cloudflare return
    // its plain-text "error code: 1101" page, which Apps Script then
    // fails to JSON-parse — the client sees a cryptic relay error and
    // the real exception is buried in the CF dashboard logs. Always
    // answer JSON with the actual message instead.
    try {
      return await handleRequest(request, env);
    } catch (err) {
      return jsonResponse(
        { e: 'worker exception: ' + (err && err.message ? err.message : err) },
        500);
    }
  },
};

async function handleRequest(request, env) {
    const authKey = stringEnv(env, 'AUTH_KEY') || AUTH_KEY;
    if (!authKey || authKey.startsWith('CHANGE_ME')) {
      return jsonResponse(
        { e: 'worker not configured: set AUTH_KEY as a text secret' }, 503);
    }
    const pathname = new URL(request.url).pathname;
    if (pathname === '/api' || pathname.startsWith('/api/')) {
      return handleApiRequest(request, env);
    }
    if (request.method === 'GET') {
      // Health check / decoy. Reveals nothing.
      return new Response('G-net worker\n', { status: 200 });
    }
    if (request.method !== 'POST') {
      return jsonResponse({ e: 'method not allowed' }, 405);
    }

    let req;
    try {
      req = await request.json();
    } catch {
      return jsonResponse({ e: 'invalid JSON' }, 400);
    }
    if (!req || typeof req !== 'object' || !keyMatches(req.k, authKey)) {
      return jsonResponse({ e: 'unauthorized' }, 401);
    }

    const ctx = {
      env: env || {},
      selfHost: new URL(request.url).hostname.toLowerCase(),
      outbounds: await loadOutbounds(env),
      allowInline: env && env.ALLOW_INLINE_OUTBOUNDS !== undefined
        ? env.ALLOW_INLINE_OUTBOUNDS !== 'false'
        : ALLOW_INLINE_OUTBOUNDS,
    };

    if (Array.isArray(req.q)) {
      const items = req.q.slice(0, MAX_BATCH_ITEMS);
      // Sequential on purpose: bounded subrequests per invocation and
      // predictable ordering; Apps Script already chunks at 40.
      const results = [];
      for (const item of items) results.push(await processOne(item, ctx));
      return jsonResponse({ q: results });
    }
    return jsonResponse(await processOne(req, ctx));
}

// Env vars/secrets must be text. A binding accidentally created under
// the AUTH_KEY/ADMIN_KEY name (KV, D1, JSON var...) would otherwise
// crash .startsWith() and surface as error 1101.
function stringEnv(env, name) {
  const v = env && env[name];
  return typeof v === 'string' && v ? v : '';
}

// ── Outbound storage: defaults <- const <- env JSON <- KV (KV wins) ─────────

// In-isolate KV cache. KV itself is eventually consistent (~60 s global
// propagation); this adds up to KV_CACHE_TTL_MS more staleness in exchange
// for not burning a KV read on every relay request. Writes through this
// isolate update the cache immediately (write-through below).
let kvCache = { kv: null, at: 0, value: null };

function clearOutboundsCache() {
  kvCache = { kv: null, at: 0, value: null };
}

async function readKvOutbounds(env) {
  if (!env || !env.OUTBOUNDS_KV) return null;
  const now = Date.now();
  if (kvCache.kv === env.OUTBOUNDS_KV && kvCache.value !== null &&
      now - kvCache.at < KV_CACHE_TTL_MS) {
    return kvCache.value;
  }
  let value = {};
  try {
    const raw = await env.OUTBOUNDS_KV.get(KV_KEY);
    if (raw) {
      const parsed = JSON.parse(raw);
      if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
        value = parsed;
      }
    }
  } catch {
    // Unreadable/corrupt KV: treat as empty rather than dying; the API
    // upsert path will overwrite it with valid JSON.
    value = {};
  }
  kvCache = { kv: env.OUTBOUNDS_KV, at: now, value };
  return value;
}

async function writeKvOutbounds(env, obj) {
  await env.OUTBOUNDS_KV.put(KV_KEY, JSON.stringify(obj));
  kvCache = { kv: env.OUTBOUNDS_KV, at: Date.now(), value: obj };
}

/** Merged outbound view + where each id came from (for the app UI). */
async function loadOutboundsWithSources(env) {
  const outbounds = { direct: { type: 'direct' } };
  const sources = { direct: 'builtin' };
  const merge = (obj, source) => {
    if (!obj || typeof obj !== 'object') return;
    for (const [id, def] of Object.entries(obj)) {
      outbounds[id] = def;
      sources[id] = source;
    }
  };
  merge(OUTBOUNDS, 'builtin');
  try {
    if (env && env.OUTBOUNDS_JSON) merge(JSON.parse(env.OUTBOUNDS_JSON), 'env');
  } catch { /* bad env JSON: ignore, KV/builtins still apply */ }
  merge(await readKvOutbounds(env), 'kv');
  return { outbounds, sources };
}

async function loadOutbounds(env) {
  return (await loadOutboundsWithSources(env)).outbounds;
}

// ── Management API ───────────────────────────────────────────────────────────
//
// Handlers return {status, body}; the direct routes and /api/relay-op
// share them so both paths behave identically. Auth: env.ADMIN_KEY if
// set, else AUTH_KEY. Fail-closed: unconfigured key -> 503, wrong or
// missing key -> 401, no KV binding on writes -> 503.

function adminKeyFor(env) {
  return stringEnv(env, 'ADMIN_KEY') || stringEnv(env, 'AUTH_KEY') || AUTH_KEY;
}

function isAdmin(given, env) {
  const expected = adminKeyFor(env);
  if (!expected || expected.startsWith('CHANGE_ME')) return false;
  return keyMatches(given, expected);
}

async function handleApiRequest(request, env) {
  const url = new URL(request.url);
  const path = url.pathname.replace(/\/+$/, '') || '/api';
  const authKey = stringEnv(env, 'AUTH_KEY') || AUTH_KEY;
  if (!authKey || authKey.startsWith('CHANGE_ME') ||
      adminKeyFor(env).startsWith('CHANGE_ME')) {
    return jsonResponse({ e: 'worker not configured: set AUTH_KEY/ADMIN_KEY' }, 503);
  }

  // Relay path: admin key travels in the JSON body (Apps Script cannot
  // set/forward the x-admin-key header from the client envelope).
  if (path === '/api/relay-op') {
    if (request.method !== 'POST') {
      return jsonResponse({ e: 'method not allowed' }, 405);
    }
    let req;
    try { req = await request.json(); } catch {
      return jsonResponse({ e: 'invalid JSON' }, 400);
    }
    if (!req || typeof req !== 'object' || !isAdmin(req.admin, env)) {
      return jsonResponse({ e: 'unauthorized' }, 401);
    }
    const r = await dispatchOp(req.op, req.data || {}, env, url.hostname);
    return jsonResponse(r.body, r.status);
  }

  // Direct path: header auth.
  const given = request.headers && typeof request.headers.get === 'function'
    ? request.headers.get('x-admin-key') : null;
  if (!isAdmin(given, env)) {
    return jsonResponse({ e: 'unauthorized' }, 401);
  }

  if (path === '/api/outbounds' && request.method === 'GET') {
    const r = await opList(env);
    return jsonResponse(r.body, r.status);
  }
  if (path === '/api/outbounds' && request.method === 'POST') {
    const data = await readJsonBody(request);
    if (data.error) return jsonResponse({ e: data.error }, 400);
    const r = await opUpsert(data, env);
    return jsonResponse(r.body, r.status);
  }
  if (path === '/api/outbounds/test' && request.method === 'POST') {
    const data = await readJsonBody(request);
    if (data.error) return jsonResponse({ e: data.error }, 400);
    const r = await opTest(data, env, url.hostname);
    return jsonResponse(r.body, r.status);
  }
  const del = path.match(/^\/api\/outbounds\/(.+)$/);
  if (del && request.method === 'DELETE') {
    const r = await opDelete({ id: decodeURIComponent(del[1]) }, env);
    return jsonResponse(r.body, r.status);
  }
  return jsonResponse({ e: 'not found' }, 404);
}

async function readJsonBody(request) {
  try {
    const body = await request.json();
    if (!body || typeof body !== 'object' || Array.isArray(body)) {
      return { error: 'body must be a JSON object' };
    }
    return body;
  } catch {
    return { error: 'invalid JSON' };
  }
}

/** Dispatch a relay op to the same handlers as the direct API. */
async function dispatchOp(op, data, env, selfHost) {
  switch (op) {
    case 'outbounds.list': return opList(env);
    case 'outbounds.upsert': return opUpsert(data, env);
    case 'outbounds.delete': return opDelete(data, env);
    case 'outbounds.test': return opTest(data, env, selfHost);
    default: return { status: 400, body: { e: `unknown op: ${op}` } };
  }
}

async function opList(env) {
  const { outbounds, sources } = await loadOutboundsWithSources(env);
  // Array form [{id, ...maskedDef}] — the app expects a list. (Older
  // workers returned an object map; the app parses both.)
  const masked = Object.entries(outbounds).map(([id, def]) => ({
    id, ...maskOutbound(def),
  }));
  return {
    status: 200,
    body: { ok: true, outbounds: masked, sources, kv: Boolean(env && env.OUTBOUNDS_KV) },
  };
}

async function opUpsert(data, env) {
  if (!env || !env.OUTBOUNDS_KV) {
    return { status: 503, body: { e: 'OUTBOUNDS_KV binding not configured' } };
  }
  // Accept {id, ...def} or {id, def: {...}}.
  const id = data && data.id;
  const rawDef = data && data.def && typeof data.def === 'object'
    ? data.def : data;
  const kvObj = { ...(await readKvOutbounds(env)) };
  // Editing: a blank password/uuid means "keep the stored secret" (the
  // app only ever sees masked values, so it cannot resend them).
  const existing = kvObj[id];
  if (existing && rawDef && existing.type === rawDef.type) {
    if (!rawDef.password && existing.password) rawDef.password = existing.password;
    if (!rawDef.uuid && existing.uuid) rawDef.uuid = existing.uuid;
  }
  const checked = validateOutboundDef(id, rawDef);
  if (checked.error) return { status: 400, body: { e: checked.error } };
  kvObj[id] = checked.def;
  try {
    await writeKvOutbounds(env, kvObj);
  } catch (err) {
    return { status: 502, body: { e: `KV write failed: ${err && err.message ? err.message : err}` } };
  }
  return { status: 200, body: { ok: true, id, outbound: maskOutbound(checked.def) } };
}

async function opDelete(data, env) {
  const id = data && data.id;
  if (typeof id !== 'string' || !id) {
    return { status: 400, body: { e: 'id required' } };
  }
  if (id === 'direct') {
    return { status: 400, body: { e: 'refusing to delete "direct"' } };
  }
  if (!env || !env.OUTBOUNDS_KV) {
    return { status: 503, body: { e: 'OUTBOUNDS_KV binding not configured' } };
  }
  const kvObj = { ...(await readKvOutbounds(env)) };
  if (!Object.prototype.hasOwnProperty.call(kvObj, id)) {
    return {
      status: 404,
      body: { e: `outbound "${id}" not found in KV (it may be defined in code/env)` },
    };
  }
  delete kvObj[id];
  try {
    await writeKvOutbounds(env, kvObj);
  } catch (err) {
    return { status: 502, body: { e: `KV write failed: ${err && err.message ? err.message : err}` } };
  }
  return { status: 200, body: { ok: true, id, deleted: true } };
}

async function opTest(data, env, selfHost) {
  const probeUrl = data && typeof data.url === 'string' && data.url
    ? data.url : PROBE_URL;
  const parsed = parseTargetUrl(probeUrl);
  if (parsed.error) return { status: 400, body: { e: parsed.error } };

  const ctx = {
    env: env || {},
    selfHost: String(selfHost || '').toLowerCase(),
    outbounds: await loadOutbounds(env),
    allowInline: true, // test-by-def is an admin-only path
  };
  let item;
  if (data && typeof data.id === 'string' && data.id) {
    if (!ctx.outbounds[data.id]) {
      return { status: 404, body: { e: `unknown outbound id: ${data.id}` } };
    }
    item = { u: probeUrl, m: 'GET', o: data.id };
  } else if (data && data.def && typeof data.def === 'object') {
    const checked = validateOutboundDef('test-probe', data.def);
    if (checked.error) return { status: 400, body: { e: checked.error } };
    item = { u: probeUrl, m: 'GET', o: checked.def };
  } else {
    return { status: 400, body: { e: 'test requires {id} or {def}' } };
  }

  const started = Date.now();
  const result = await processOne(item, ctx);
  const ms = Date.now() - started;
  if (result.e) {
    return { status: 200, body: { ok: false, ms, error: result.e } };
  }
  return {
    status: 200,
    body: { ok: result.s >= 200 && result.s < 400, status: result.s, ms },
  };
}

/** Validate + clean an outbound definition for storage. Returns {def}|{error}. */
function validateOutboundDef(id, def) {
  if (typeof id !== 'string' ||
      !/^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/.test(id)) {
    return { error: 'id must be 1-64 chars: letters, digits, dot, dash, underscore' };
  }
  if (!def || typeof def !== 'object' || Array.isArray(def)) {
    return { error: 'outbound definition must be an object' };
  }
  if (!OUTBOUND_TYPES.has(def.type)) {
    return { error: `type must be one of: ${[...OUTBOUND_TYPES].join(', ')}` };
  }
  const clean = { type: def.type };
  if (def.label !== undefined) {
    if (typeof def.label !== 'string' || def.label.length > 64) {
      return { error: 'label must be a string of at most 64 chars' };
    }
    if (def.label) clean.label = def.label;
  }
  if (def.enabled !== undefined) {
    if (typeof def.enabled !== 'boolean') {
      return { error: 'enabled must be a boolean' };
    }
    clean.enabled = def.enabled;
  }

  if (def.type === 'http-proxy' || def.type === 'socks5') {
    const colonCount = typeof def.host === 'string'
      ? (def.host.match(/:/g) || []).length : 0;
    if (typeof def.host !== 'string' || !def.host ||
        /\s/.test(def.host) || def.host.includes('/') ||
        (colonCount === 1 && !def.host.startsWith('['))) {
      // Single colon = host:port pasted into host; IPv6 has 2+ (or [..]).
      return { error: 'host must be a hostname or IP (no scheme/port)' };
    }
    if (def.host.length > 255) return { error: 'host too long' };
    const port = Number(def.port);
    if (!Number.isInteger(port) || port < 1 || port > 65535) {
      return { error: 'port must be an integer 1-65535' };
    }
    clean.host = def.host;
    clean.port = port;
    for (const field of ['username', 'password']) {
      if (def[field] !== undefined && def[field] !== null && def[field] !== '') {
        if (typeof def[field] !== 'string' || def[field].length > 255) {
          return { error: `${field} must be a string of at most 255 chars` };
        }
        clean[field] = def[field];
      }
    }
  }

  if (def.type === 'vless-ws') {
    let url;
    try { url = new URL(def.url); } catch {
      return { error: 'url must be a valid ws:// or wss:// URL' };
    }
    // Accept https:// / http:// too (the app's vless:// import and most
    // panels spell the WS endpoint that way) and normalize to wss/ws.
    if (url.protocol === 'https:') url.protocol = 'wss:';
    else if (url.protocol === 'http:') url.protocol = 'ws:';
    if (url.protocol !== 'ws:' && url.protocol !== 'wss:') {
      return { error: 'url must use ws:// or wss://' };
    }
    if (!isValidUuid(def.uuid || '')) {
      return { error: 'uuid is not a valid UUID' };
    }
    clean.url = url.toString();
    clean.uuid = def.uuid;
    if (def.host !== undefined && def.host !== null && def.host !== '') {
      if (typeof def.host !== 'string' || /[\s/]/.test(def.host) ||
          def.host.length > 255) {
        return { error: 'host override must be a hostname' };
      }
      clean.host = def.host;
    }
    // Original link address (often a CDN anycast IP): display /
    // fallback only — fetch() dials the URL host for correct SNI.
    if (def.address !== undefined && def.address !== null &&
        def.address !== '') {
      if (typeof def.address !== 'string' ||
          /[\s/]/.test(def.address) || def.address.length > 255) {
        return { error: 'address must be a hostname or IP' };
      }
      clean.address = def.address;
    }
  }
  if (def.tlsVerify !== undefined) {
    if (def.tlsVerify !== 'chain' && def.tlsVerify !== 'none') {
      return { error: 'tlsVerify must be "chain" or "none"' };
    }
    if (def.type !== 'direct') clean.tlsVerify = def.tlsVerify;
  }
  return { def: clean };
}

/** Copy of a def with secrets partially masked — never returned in full. */
function maskOutbound(def) {
  if (!def || typeof def !== 'object') return def;
  const out = { ...def };
  if (typeof out.password === 'string' && out.password) {
    out.password = maskSecret(out.password);
  }
  if (typeof out.uuid === 'string' && out.uuid) {
    out.uuid = out.uuid.slice(0, 8) + '-…-' + out.uuid.slice(-4);
  }
  return out;
}

function maskSecret(value) {
  return value.length <= 4 ? '••••' : '••••' + value.slice(-2);
}

// ── Core ─────────────────────────────────────────────────────────────────────

/** Process one envelope item. Never throws: errors come back as {e}. */
async function processOne(item, ctx, redirectDepth = 0) {
  try {
    if (!item || typeof item !== 'object') return { e: 'item is not an object' };
    // Tunnel item: `t` wins over `u`/`o`/`d` (raw TCP, phase 2.0).
    if (item.t !== undefined) return await processTunnel(item.t, ctx);
    const url = parseTargetUrl(item.u);
    if (url.error) return { e: url.error };
    if (BLOCKED_HOSTS.has(url.hostname.toLowerCase())) {
      return { e: 'target host is blocked' };
    }
    if (url.hostname.toLowerCase() === ctx.selfHost) {
      return { e: 'loop guard: target is this worker' };
    }

    const outbound = resolveOutbound(item.o, ctx);
    if (outbound.error) return { e: outbound.error };

    const norm = normalizeItem(item, url);
    switch (outbound.type) {
      case 'direct':
        return await viaDirect(norm, ctx);
      case 'http-proxy':
      case 'socks5':
        return await viaSocketProxy(norm, outbound, ctx, redirectDepth);
      case 'vless-ws':
        return await viaVlessWs(norm, outbound, ctx, redirectDepth);
      default:
        return { e: `unknown outbound type: ${outbound.type}` };
    }
  } catch (err) {
    return { e: `worker error: ${err && err.message ? err.message : err}` };
  }
}

function parseTargetUrl(u) {
  if (typeof u !== 'string') return { error: 'item.u must be a URL string' };
  let url;
  try {
    url = new URL(u);
  } catch {
    return { error: `invalid URL: ${u}` };
  }
  if (url.protocol !== 'http:' && url.protocol !== 'https:') {
    return { error: `unsupported scheme: ${url.protocol}` };
  }
  return url;
}

function resolveOutbound(o, ctx) {
  if (o === undefined || o === null || o === '') return { type: 'direct' };
  if (typeof o === 'string') {
    const found = ctx.outbounds[o];
    if (!found) return { error: `unknown outbound id: ${o}` };
    if (found.enabled === false) return { error: `outbound disabled: ${o}` };
    return validateOutbound(found, o);
  }
  if (typeof o === 'object') {
    if (!ctx.allowInline) return { error: 'inline outbounds are disabled' };
    return validateOutbound(o, '(inline)');
  }
  return { error: 'item.o must be an outbound id string or object' };
}

function validateOutbound(ob, label) {
  if (!ob || typeof ob !== 'object' || typeof ob.type !== 'string') {
    return { error: `outbound ${label}: missing type` };
  }
  if (ob.type === 'http-proxy' || ob.type === 'socks5') {
    if (!ob.host || !ob.port) {
      return { error: `outbound ${label}: host and port required` };
    }
  }
  if (ob.type === 'vless-ws') {
    if (!ob.url || !ob.uuid) {
      return { error: `outbound ${label}: url and uuid required` };
    }
    if (!isValidUuid(ob.uuid)) {
      return { error: `outbound ${label}: uuid is not a valid UUID` };
    }
  }
  return ob;
}

/** Normalize an envelope item into {url, method, headers, bodyBytes, follow}. */
function normalizeItem(item, url) {
  const headers = {};
  if (item.h && typeof item.h === 'object') {
    for (const [name, value] of Object.entries(item.h)) {
      if (SCRUB_HEADERS.has(name.toLowerCase())) continue;
      headers[name] = String(value);
    }
  }
  if (item.ct && !Object.keys(headers).some((n) => n.toLowerCase() === 'content-type')) {
    headers['Content-Type'] = String(item.ct);
  }
  const method = (typeof item.m === 'string' && item.m ? item.m : 'GET').toUpperCase();
  let bodyBytes = null;
  if (typeof item.b === 'string' && item.b && method !== 'GET' && method !== 'HEAD') {
    bodyBytes = base64ToBytes(item.b);
  }
  // Per-item direct-fetch ceiling (ms): Telegram long-poll packets
  // are held by the DC past the 20s default. Clamp to sane bounds.
  const ft = Number(item.ft);
  const fetchTimeoutMs = Number.isFinite(ft) && ft > 0
    ? Math.min(120000, Math.max(1000, Math.round(ft)))
    : FETCH_TIMEOUT_MS;
  return { url, method, headers, bodyBytes, follow: item.r !== false,
    fetchTimeoutMs };
}

function envelope(status, headers, bodyBytes) {
  return { s: status, h: headers, b: bytesToBase64(bodyBytes) };
}

// ── Tunnel mode (phase 2.0): raw TCP via Durable Objects ─────────────────────
//
// One TunnelSession DO instance per client session id (idFromName(sid))
// holds one outbound TCP socket (cloudflare:sockets connect()) plus a
// bounded in-memory read buffer. The client drives it with envelope
// items {t:{op,sid,...}} relayed through Apps Script exactly like HTTP
// items — same AUTH_KEY envelope, same batching. Internal Worker->DO
// routes (never exposed externally; the DO is only reachable via the
// TUNNEL binding): POST /open {sid,host,port} | /write {sid,data} |
// /read {sid,waitMs} | /close {sid}. DO replies {ok:true,...} | {e}.
//
// Semantics the client relies on:
//   - open on a live sid errors ("already open"); after close / remote
//     EOF+drain / idle expiry the sid may be reused for a new open.
//   - read returns buffered data immediately (<=256 KiB), else waits up
//     to waitMs for the first byte. Timeout is NOT an error:
//     {data:"", closed:false}. closed:true means the remote closed AND
//     the buffer is fully drained (the final data chunk carries it).
//   - write after remote close, or any op (except close) on an unknown
//     / idle-expired sid, errors. close is idempotent (always ok) and
//     discards unread buffered data.
//   - No half-close: client close and remote FIN both end the session
//     (writes after remote EOF error). UDP is not supported.
//   - State is in-memory only. If Cloudflare evicts/restarts the DO
//     instance the socket dies with it; the next op reports
//     "not found or expired" and the client must re-open.

/** Validate a tunnel item `t`. Returns {t: cleaned} | {error}. */
function validateTunnelItem(t) {
  if (!t || typeof t !== 'object' || Array.isArray(t)) {
    return { error: 'tunnel: item.t must be an object {op,sid,...}' };
  }
  if (!TUNNEL_OPS.has(t.op)) {
    return { error: `tunnel: op must be one of: ${[...TUNNEL_OPS].join(', ')}` };
  }
  if (typeof t.sid !== 'string' ||
      !/^[A-Za-z0-9][A-Za-z0-9._-]{7,63}$/.test(t.sid)) {
    return { error: 'tunnel: sid must be 8-64 chars: letters, digits, dot, dash, underscore' };
  }
  const clean = { op: t.op, sid: t.sid };
  if (t.op === 'open') {
    const colonCount = typeof t.host === 'string'
      ? (t.host.match(/:/g) || []).length : 0;
    if (typeof t.host !== 'string' || !t.host || t.host.length > 255 ||
        /\s/.test(t.host) || t.host.includes('/') || t.host.includes('://') ||
        (colonCount === 1 && !t.host.startsWith('['))) {
      return { error: 'tunnel: host must be a hostname or IP (no scheme/port)' };
    }
    const port = Number(t.port);
    if (!Number.isInteger(port) || port < 1 || port > 65535) {
      return { error: 'tunnel: port must be an integer 1-65535' };
    }
    if (port === 25) {
      return { error: 'tunnel: port 25 is blocked by Cloudflare connect()' };
    }
    clean.host = t.host.replace(/^\[|\]$/g, '');
    clean.port = port;
  }
  if (t.op === 'write') {
    if (typeof t.data !== 'string') {
      return { error: 'tunnel: write requires data (base64 string)' };
    }
    // base64 expands 3 bytes -> 4 chars; reject oversize before decoding.
    if (t.data.length > Math.ceil(TUNNEL_MAX_CHUNK_BYTES / 3) * 4) {
      return { error: `tunnel: write chunk too large (max ${TUNNEL_MAX_CHUNK_BYTES} bytes)` };
    }
    clean.data = t.data;
  }
  if (t.op === 'read') {
    const wait = t.wait === undefined ? TUNNEL_DEFAULT_WAIT_MS : Number(t.wait);
    if (!Number.isFinite(wait) || wait < 0) {
      return { error: 'tunnel: wait must be a non-negative number of ms' };
    }
    clean.waitMs = Math.min(Math.floor(wait), TUNNEL_MAX_WAIT_MS);
  }
  return { t: clean };
}

/** Dispatch one validated tunnel item to its TunnelSession DO. */
async function processTunnel(rawT, ctx) {
  const checked = validateTunnelItem(rawT);
  if (checked.error) return { e: checked.error };
  const t = checked.t;
  if (t.op === 'open') {
    if (BLOCKED_HOSTS.has(t.host.toLowerCase())) {
      return { e: 'tunnel: target host is blocked' };
    }
    if (t.host.toLowerCase() === ctx.selfHost) {
      return { e: 'tunnel: loop guard: target is this worker' };
    }
  }
  const ns = ctx.env && ctx.env.TUNNEL;
  if (!ns || typeof ns.idFromName !== 'function' ||
      typeof ns.get !== 'function') {
    return {
      e: 'tunnel not configured: deploy with wrangler (DO binding TUNNEL)',
    };
  }
  let resp;
  try {
    const stub = ns.get(ns.idFromName(t.sid));
    resp = await stub.fetch(`https://tunnel.internal/${t.op}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify(t),
    });
  } catch (err) {
    return { e: `tunnel: DO dispatch failed: ${err && err.message ? err.message : err}` };
  }
  let body;
  try {
    body = await resp.json();
  } catch {
    return { e: `tunnel: bad DO response (HTTP ${resp && resp.status})` };
  }
  if (!body || typeof body !== 'object') {
    return { e: 'tunnel: bad DO response (not an object)' };
  }
  if (body.e) return { e: String(body.e) };
  const out = { op: t.op, sid: t.sid, ok: true };
  if (t.op === 'open') { out.host = t.host; out.port = t.port; }
  if (t.op === 'write') out.written = typeof body.written === 'number' ? body.written : 0;
  if (t.op === 'read') {
    out.data = typeof body.data === 'string' ? body.data : '';
    out.closed = body.closed === true;
  }
  if (t.op === 'close') out.closed = true;
  return { t: out };
}

/**
 * Durable Object holding one tunnel TCP session. All state is
 * in-memory (socket, read buffer); SQLite storage exists only because
 * the free plan requires sqlite-backed classes and alarms need it.
 */
export class TunnelSession {
  constructor(state, env) {
    this.state = state;
    this.env = env;
    this.reset();
  }

  reset() {
    this.socket = null;
    this.writer = null;
    this.chunks = [];          // Uint8Array queue from the socket reader
    this.bufferedBytes = 0;
    this.everOpened = false;   // distinguishes unknown sid from closed
    this.remoteClosed = false; // EOF/error from the target
    this.lastAccess = 0;
    this.alarmAt = 0;
    this.waiters = new Set();  // pending read long-polls: resolve fns
    this.drainWaiters = new Set(); // reader pump paused on a full buffer
  }

  async fetch(request) {
    try {
      const path = new URL(request.url).pathname;
      let body = {};
      try { body = await request.json(); } catch { /* handled below */ }
      if (!body || typeof body !== 'object') body = {};
      switch (path) {
        case '/open': return jsonResponse(await this.opOpen(body));
        case '/write': return jsonResponse(await this.opWrite(body));
        case '/read': return jsonResponse(await this.opRead(body));
        case '/close': return jsonResponse(await this.opClose(body));
        default: return jsonResponse({ e: `tunnel: unknown DO route ${path}` }, 404);
      }
    } catch (err) {
      return jsonResponse(
        { e: `tunnel: DO error: ${err && err.message ? err.message : err}` }, 500);
    }
  }

  /** Idle cleanup: alarm fires 120 s after the last op (see touch()). */
  async alarm() {
    this.alarmAt = 0;
    if (!this.everOpened) return;
    const idleFor = Date.now() - this.lastAccess;
    if (idleFor >= TUNNEL_IDLE_TIMEOUT_MS) {
      await this.teardown();
      this.reset();
    } else {
      // Touched since the alarm was set: re-arm for the remainder.
      this.scheduleAlarm(this.lastAccess + TUNNEL_IDLE_TIMEOUT_MS);
    }
  }

  touch() {
    this.lastAccess = Date.now();
    // Re-arming the alarm is a storage write; only do it when the
    // pending alarm would fire within half the idle window. alarm()
    // re-checks lastAccess, so an early fire is harmless.
    if (this.alarmAt < this.lastAccess + TUNNEL_IDLE_TIMEOUT_MS / 2) {
      this.scheduleAlarm(this.lastAccess + TUNNEL_IDLE_TIMEOUT_MS);
    }
  }

  scheduleAlarm(at) {
    this.alarmAt = at;
    try {
      const p = this.state.storage.setAlarm(at);
      if (p && typeof p.catch === 'function') p.catch(() => {});
    } catch { /* alarm unavailable (tests): lastAccess check still applies on ops */ }
  }

  /** True if the session idle-expired since the last op; resets state. */
  async expireIfIdle() {
    if (this.everOpened && this.lastAccess &&
        Date.now() - this.lastAccess >= TUNNEL_IDLE_TIMEOUT_MS) {
      await this.teardown();
      this.reset();
      return true;
    }
    return false;
  }

  async opOpen(body) {
    await this.expireIfIdle();
    if (this.socket && !this.remoteClosed) {
      return { e: `tunnel session already open: ${body.sid}` };
    }
    if (this.everOpened && this.bufferedBytes > 0) {
      // Remote closed but client hasn't drained: reopening would
      // silently drop unread bytes. Make the client read/close first.
      return { e: `tunnel session closed with unread data: ${body.sid} (read or close first)` };
    }
    await this.teardown();
    this.reset();
    let socket;
    try {
      socket = connect(
        { hostname: body.host, port: body.port },
        { allowHalfOpen: false, secureTransport: 'off' });
      // Wait for the TCP handshake so open errors surface here, not on
      // the first write/read. (The client speaks TLS itself if needed;
      // the DO is a dumb byte pipe.)
      if (socket.opened) await socket.opened;
    } catch (err) {
      return {
        e: `tunnel connect failed: ${body.host}:${body.port}: ` +
           `${err && err.message ? err.message : err}`,
      };
    }
    this.socket = socket;
    this.writer = socket.writable.getWriter();
    this.everOpened = true;
    this.touch();
    const pump = this.pumpReader(socket);
    if (this.state && typeof this.state.waitUntil === 'function') {
      this.state.waitUntil(pump);
    }
    return { ok: true };
  }

  async opWrite(body) {
    if (await this.expireIfIdle() || !this.everOpened) {
      return { e: `tunnel session not found or expired: ${body.sid}` };
    }
    this.touch();
    if (!this.socket || this.remoteClosed) {
      return { e: `tunnel session closed: ${body.sid}` };
    }
    let bytes;
    try {
      bytes = base64ToBytes(body.data || '');
    } catch {
      return { e: 'tunnel: write data is not valid base64' };
    }
    if (bytes.length > TUNNEL_MAX_CHUNK_BYTES) {
      return { e: `tunnel: write chunk too large (max ${TUNNEL_MAX_CHUNK_BYTES} bytes)` };
    }
    if (bytes.length === 0) return { ok: true, written: 0 };
    try {
      // Awaited write = stream backpressure toward the target; a stuck
      // target stalls this item, bounded by the Apps Script/Worker
      // invocation limits upstream.
      await this.writer.write(bytes);
    } catch (err) {
      this.remoteClosed = true;
      this.wakeAll();
      return { e: `tunnel write failed: ${err && err.message ? err.message : err}` };
    }
    return { ok: true, written: bytes.length };
  }

  async opRead(body) {
    if (await this.expireIfIdle() || !this.everOpened) {
      return { e: `tunnel session not found or expired: ${body.sid}` };
    }
    const waitMs = Math.min(
      Math.max(0, Number(body.waitMs) || 0), TUNNEL_MAX_WAIT_MS);
    const deadline = Date.now() + waitMs;
    for (;;) {
      this.touch();
      if (this.bufferedBytes > 0) {
        const data = this.drain(TUNNEL_MAX_CHUNK_BYTES);
        return {
          ok: true,
          data: bytesToBase64(data),
          closed: this.remoteClosed && this.bufferedBytes === 0,
        };
      }
      if (this.remoteClosed || !this.socket) {
        return { ok: true, data: '', closed: true };
      }
      const remaining = deadline - Date.now();
      if (remaining <= 0) return { ok: true, data: '', closed: false };
      await this.waitForData(remaining);
    }
  }

  async opClose(body) {
    // Idempotent by design: closing an unknown/expired/closed sid is
    // ok, so client cleanup paths never need to track exact state.
    await this.teardown();
    this.reset();
    return { ok: true, closed: true };
  }

  /** Socket reader pump: fills the bounded buffer, wakes long-polls. */
  async pumpReader(socket) {
    const reader = socket.readable.getReader();
    try {
      for (;;) {
        // Backpressure: stop pulling from the socket while the client
        // is behind; the TCP receive window then throttles the target.
        // (A single socket chunk may push us past the cap; we pause
        // before the NEXT read, so memory stays ~cap + one chunk.)
        while (this.socket === socket &&
               this.bufferedBytes >= TUNNEL_BUFFER_CAP_BYTES) {
          await new Promise((resolve) => this.drainWaiters.add(resolve));
        }
        if (this.socket !== socket) return; // superseded / closed
        const { value, done } = await reader.read();
        if (done) break;
        if (value && value.length) {
          this.chunks.push(value);
          this.bufferedBytes += value.length;
          this.wakeAll();
        }
      }
    } catch {
      // Socket error/reset: same client-visible state as EOF.
    } finally {
      try { reader.releaseLock(); } catch { /* ignore */ }
      if (this.socket === socket) {
        this.remoteClosed = true;
        this.wakeAll();
      }
    }
  }

  /** Take up to `max` bytes from the buffer queue. */
  drain(max) {
    const parts = [];
    let taken = 0;
    while (this.chunks.length && taken < max) {
      const head = this.chunks[0];
      if (head.length <= max - taken) {
        parts.push(head);
        taken += head.length;
        this.chunks.shift();
      } else {
        parts.push(head.slice(0, max - taken));
        this.chunks[0] = head.slice(max - taken);
        taken = max;
      }
    }
    this.bufferedBytes -= taken;
    if (this.bufferedBytes < TUNNEL_BUFFER_CAP_BYTES) this.wakeDrain();
    return concatBytes(parts);
  }

  waitForData(ms) {
    return new Promise((resolve) => {
      const timer = setTimeout(() => {
        this.waiters.delete(done);
        resolve();
      }, ms);
      const done = () => { clearTimeout(timer); resolve(); };
      this.waiters.add(done);
    });
  }

  wakeAll() {
    const waiters = [...this.waiters];
    this.waiters.clear();
    for (const resolve of waiters) resolve();
  }

  wakeDrain() {
    const waiters = [...this.drainWaiters];
    this.drainWaiters.clear();
    for (const resolve of waiters) resolve();
  }

  async teardown() {
    const socket = this.socket;
    this.socket = null;
    this.writer = null;
    this.wakeAll();
    this.wakeDrain();
    if (socket) {
      try { await socket.close(); } catch { /* already closed */ }
    }
  }
}

// ── direct ───────────────────────────────────────────────────────────────────

async function viaDirect(norm, ctx) {
  let resp;
  let buf;
  try {
    resp = await fetch(norm.url.toString(), {
      method: norm.method,
      headers: norm.headers,
      body: norm.bodyBytes || undefined,
      redirect: norm.follow ? 'follow' : 'manual',
      // Hard ceiling: a hanging target must not stall the whole
      // Apps Script execution. Per-item `ft` may raise it (Telegram
      // long-poll, 55s); default stays 20s.
      signal: (typeof AbortSignal !== 'undefined' &&
        AbortSignal.timeout)
        ? AbortSignal.timeout(norm.fetchTimeoutMs) : undefined,
    });
    buf = new Uint8Array(await resp.arrayBuffer());
  } catch (err) {
    if (err && (err.name === 'TimeoutError' ||
        err.name === 'AbortError')) {
      return {
        e: `direct fetch timed out after ${norm.fetchTimeoutMs / 1000}s: ` +
          norm.url.hostname,
      };
    }
    throw err;
  }
  if (buf.length > MAX_RESPONSE_BYTES) return { e: 'response too large' };
  const headers = {};
  resp.headers.forEach((value, name) => { headers[name] = value; });
  // Preserve multiple Set-Cookie values (Headers.forEach folds them).
  if (typeof resp.headers.getSetCookie === 'function') {
    const cookies = resp.headers.getSetCookie();
    if (cookies.length) headers['set-cookie'] = cookies.join('\n');
  }
  return envelope(resp.status, headers, buf);
}

// ── TLS 1.3 client in pure JS (tls-js) ───────────────────────────────────────
//
// Why: Cloudflare connect().startTls() derives SNI from the connect()
// hostname — for proxy outbounds that is the PROXY, not the target — so
// https targets that require correct SNI (Wikipedia, most CDNs) hang.
// This is a minimal TLS 1.3 client (RFC 8446) over an already-connected
// byte stream (post SOCKS5/CONNECT handshake, or inside VLESS-WS), so
// SNI = target hostname. WebCrypto only, no dependencies.
//
// Scope: TLS 1.3 preferred, TLS 1.2 fallback (ECDHE+AES-GCM only):
// some edges (observed: venus.web.telegram.org via an HTTP proxy,
// 2026-12-23) are TLS 1.2-only and answered a 1.3-only ClientHello
// with alert protocol_version, while other edges of the same host
// negotiate 1.3. AES-128/256-GCM suites (ChaCha20-Poly1305 is not
// in WebCrypto, so not offered); X25519 + secp256r1 key shares (both
// offered, avoiding HelloRetryRequest in the common case; HRR handled);
// ALPN http/1.1. Certificate checks: SAN match, validity, EKU serverAuth,
// CertificateVerify signature, and leaf signature by the next cert in
// the presented chain (chain length >= 2 required in "chain" mode).
// NOT anchored to a root store (none available in a Worker): a proxy
// presenting any CA-issued (or chain-signed) cert for the right name
// would pass. Outbound def option tlsVerify: "chain" (default) | "none".

const TLS13_SUITES = {
  0x1301: { hash: 'SHA-256', hashLen: 32, keyLen: 16 },
  0x1302: { hash: 'SHA-384', hashLen: 48, keyLen: 32 },
};
// TLS 1.2 ECDHE+AES-GCM suites (PRF hash = suite hash).
const TLS12_SUITES = {
  0xc02f: { hash: 'SHA-256', hashLen: 32, keyLen: 16 }, // ECDHE-RSA-AES128-GCM
  0xc02b: { hash: 'SHA-256', hashLen: 32, keyLen: 16 }, // ECDHE-ECDSA-AES128-GCM
  0xc030: { hash: 'SHA-384', hashLen: 48, keyLen: 32 }, // ECDHE-RSA-AES256-GCM
  0xc02c: { hash: 'SHA-384', hashLen: 48, keyLen: 32 }, // ECDHE-ECDSA-AES256-GCM
};
const TLS_GROUPS = { x25519: 0x001d, secp256r1: 0x0017 };
const HRR_RANDOM = new Uint8Array([
  0xcf, 0x21, 0xad, 0x74, 0xe5, 0x9a, 0x61, 0x11, 0xbe, 0x1d, 0x8c, 0x02,
  0x1e, 0x65, 0xb8, 0x91, 0xc2, 0xa2, 0x11, 0x16, 0x7a, 0xbb, 0x8c, 0x5e,
  0x07, 0x9e, 0x09, 0xe2, 0xc8, 0xa8, 0x33, 0x9c,
]);
const TLS_ALERTS = {
  0: 'close_notify', 10: 'unexpected_message', 20: 'bad_record_mac',
  21: 'decryption_failed', 22: 'record_overflow', 40: 'handshake_failure',
  42: 'bad_certificate', 43: 'unsupported_certificate',
  44: 'certificate_revoked', 45: 'certificate_expired',
  46: 'certificate_unknown', 47: 'illegal_parameter',
  48: 'unknown_ca', 49: 'access_denied', 50: 'decode_error',
  51: 'decrypt_error', 70: 'protocol_version', 71: 'insufficient_security',
  80: 'internal_error', 86: 'inappropriate_fallback', 90: 'user_canceled',
  109: 'missing_extension', 110: 'unsupported_extension',
  112: 'unrecognized_name', 113: 'bad_certificate_status_response',
  115: 'unknown_psk_identity', 116: 'certificate_required',
  120: 'no_application_protocol',
};

function tlsError(msg) { return new Error(`tls-js: ${msg}`); }

function u16be(n) { return new Uint8Array([(n >> 8) & 0xff, n & 0xff]); }
function u24be(n) {
  return new Uint8Array([(n >> 16) & 0xff, (n >> 8) & 0xff, n & 0xff]);
}
function readU16(b, off) { return (b[off] << 8) | b[off + 1]; }
function readU24(b, off) { return (b[off] << 16) | (b[off + 1] << 8) | b[off + 2]; }
function vec16(bytes) { return concatBytes([u16be(bytes.length), bytes]); }
function vec8(bytes) { return concatBytes([new Uint8Array([bytes.length]), bytes]); }
function ext(type, body) { return concatBytes([u16be(type), vec16(body)]); }
function bytesEqual(a, b) {
  if (!a || !b || a.length !== b.length) return false;
  let d = 0;
  for (let i = 0; i < a.length; i++) d |= a[i] ^ b[i];
  return d === 0;
}

async function tlsHash(suite, data) {
  return new Uint8Array(await crypto.subtle.digest(suite.hash, data));
}
async function hmac(suite, keyBytes, data) {
  const key = await crypto.subtle.importKey(
    'raw', keyBytes, { name: 'HMAC', hash: suite.hash }, false, ['sign']);
  return new Uint8Array(await crypto.subtle.sign('HMAC', key, data));
}
/** HKDF-Extract(salt, IKM) per RFC 5869. */
async function hkdfExtract(suite, salt, ikm) {
  const s = salt && salt.length ? salt : new Uint8Array(suite.hashLen);
  return hmac(suite, s, ikm);
}
/** HKDF-Expand-Label per RFC 8446 §7.1. */
async function hkdfExpandLabel(suite, secret, label, context, length) {
  const labelBytes = new TextEncoder().encode('tls13 ' + label);
  const info = concatBytes([
    u16be(length), vec8(labelBytes), vec8(context || new Uint8Array(0)),
  ]);
  // HKDF-Expand(PRK, info, L)
  const out = [];
  let t = new Uint8Array(0);
  let produced = 0;
  for (let counter = 1; produced < length; counter++) {
    t = await hmac(suite, secret,
      concatBytes([t, info, new Uint8Array([counter])]));
    out.push(t);
    produced += t.length;
  }
  return concatBytes(out).slice(0, length);
}
async function deriveSecret(suite, secret, label, transcriptHash) {
  return hkdfExpandLabel(suite, secret, label, transcriptHash, suite.hashLen);
}

async function tlsTrafficKeys(suite, trafficSecret) {
  const key = await hkdfExpandLabel(suite, trafficSecret, 'key', null, suite.keyLen);
  const iv = await hkdfExpandLabel(suite, trafficSecret, 'iv', null, 12);
  const cryptoKey = await crypto.subtle.importKey(
    'raw', key, { name: 'AES-GCM' }, false, ['encrypt', 'decrypt']);
  return { key: cryptoKey, iv, seq: 0n, secret: trafficSecret };
}
function tlsNonce(iv, seq) {
  const nonce = new Uint8Array(iv);
  let s = seq;
  for (let i = 11; i >= 4 && s > 0n; i--) {
    nonce[i] ^= Number(s & 0xffn);
    s >>= 8n;
  }
  return nonce;
}
/** Encrypt one record; returns full record bytes. */
async function tlsRecordEncrypt(keys, innerType, plaintext) {
  const inner = concatBytes([plaintext, new Uint8Array([innerType])]);
  const header = new Uint8Array([23, 0x03, 0x03, 0, 0]);
  const cipherLen = inner.length + 16; // GCM tag
  header[3] = (cipherLen >> 8) & 0xff;
  header[4] = cipherLen & 0xff;
  const ct = new Uint8Array(await crypto.subtle.encrypt(
    { name: 'AES-GCM', iv: tlsNonce(keys.iv, keys.seq), additionalData: header },
    keys.key, inner));
  keys.seq += 1n;
  return concatBytes([header, ct]);
}
/** Decrypt one record payload; returns {type, data}. */
async function tlsRecordDecrypt(keys, header, payload) {
  let pt;
  try {
    pt = new Uint8Array(await crypto.subtle.decrypt(
      { name: 'AES-GCM', iv: tlsNonce(keys.iv, keys.seq), additionalData: header },
      keys.key, payload));
  } catch {
    throw tlsError('record decryption failed (bad_record_mac)');
  }
  keys.seq += 1n;
  let end = pt.length;
  while (end > 0 && pt[end - 1] === 0) end--; // strip padding
  if (end === 0) throw tlsError('empty encrypted record');
  return { type: pt[end - 1], data: pt.slice(0, end - 1) };
}

// Key shares ---------------------------------------------------------------
let x25519Available = null;
async function genKeyShare(groupName) {
  if (groupName === 'x25519') {
    if (x25519Available === false) return null;
    try {
      const pair = await crypto.subtle.generateKey(
        { name: 'X25519' }, true, ['deriveBits']);
      x25519Available = true;
      const pub = new Uint8Array(
        await crypto.subtle.exportKey('raw', pair.publicKey));
      return { group: TLS_GROUPS.x25519, name: 'x25519', pair, pub };
    } catch {
      x25519Available = false;
      return null;
    }
  }
  const pair = await crypto.subtle.generateKey(
    { name: 'ECDH', namedCurve: 'P-256' }, true, ['deriveBits']);
  const pub = new Uint8Array(
    await crypto.subtle.exportKey('raw', pair.publicKey));
  return { group: TLS_GROUPS.secp256r1, name: 'secp256r1', pair, pub };
}
async function deriveSharedSecret(share, peerPub) {
  const algo = share.name === 'x25519'
    ? { name: 'X25519' } : { name: 'ECDH', namedCurve: 'P-256' };
  let peer;
  try {
    peer = await crypto.subtle.importKey('raw', peerPub, algo, false, []);
  } catch {
    throw tlsError(`bad server key_share for ${share.name}`);
  }
  const bits = await crypto.subtle.deriveBits(
    { ...algo, public: peer }, share.pair.privateKey, 256);
  return new Uint8Array(bits);
}

function buildClientHello({ hostname, random, sessionId, shares, cookie }) {
  const exts = [];
  // server_name (skip for IP literals)
  if (hostname && !isIpLiteral(hostname)) {
    const name = new TextEncoder().encode(hostname);
    const entry = concatBytes([new Uint8Array([0]), vec16(name)]);
    exts.push(ext(0x0000, vec16(entry)));
  }
  // supported_versions: TLS 1.3, then TLS 1.2 (fallback for
  // 1.2-only edges; a 1.3-only offer drew protocol_version there)
  exts.push(ext(0x002b, vec8(new Uint8Array([0x03, 0x04, 0x03, 0x03]))));
  // supported_groups
  exts.push(ext(0x000a, vec16(concatBytes([
    u16be(TLS_GROUPS.x25519), u16be(TLS_GROUPS.secp256r1),
  ]))));
  // ec_point_formats: uncompressed
  exts.push(ext(0x000b, vec8(new Uint8Array([0]))));
  // signature_algorithms
  const sigAlgs = [0x0403, 0x0804, 0x0401, 0x0503, 0x0805, 0x0501,
    0x0806, 0x0601, 0x0807];
  exts.push(ext(0x000d, vec16(concatBytes(sigAlgs.map(u16be)))));
  // ALPN http/1.1
  exts.push(ext(0x0010, vec16(vec8(new TextEncoder().encode('http/1.1')))));
  // psk_key_exchange_modes: psk_dhe_ke (we never send a PSK)
  exts.push(ext(0x002d, vec8(new Uint8Array([1]))));
  // extended_master_secret + renegotiation_info: required/expected
  // by TLS 1.2 servers (ignored by 1.3).
  exts.push(ext(0x0017, new Uint8Array(0)));
  exts.push(ext(0xff01, vec8(new Uint8Array(0))));
  if (cookie) exts.push(ext(0x002c, vec16(cookie)));
  // key_share
  const shareList = shares.map((s) =>
    concatBytes([u16be(s.group), vec16(s.pub)]));
  exts.push(ext(0x0033, vec16(concatBytes(shareList))));

  const body = concatBytes([
    new Uint8Array([0x03, 0x03]),          // legacy_version
    random,
    vec8(sessionId),                        // legacy_session_id
    vec16(concatBytes([0x1301, 0x1302,
      0xc02f, 0xc02b, 0xc030, 0xc02c].map(u16be))), // cipher_suites
    vec8(new Uint8Array([0])),              // compression: null
    vec16(concatBytes(exts)),
  ]);
  return concatBytes([new Uint8Array([1]), u24be(body.length), body]);
}

function parseExtensions(bytes, off, end) {
  const map = new Map();
  let p = off;
  while (p + 4 <= end) {
    const type = readU16(bytes, p);
    const len = readU16(bytes, p + 2);
    p += 4;
    if (p + len > end) throw tlsError('truncated extension');
    map.set(type, bytes.slice(p, p + len));
    p += len;
  }
  return map;
}

function parseServerHello(msg) {
  // msg includes 4-byte handshake header
  const body = msg.slice(4);
  if (body.length < 2 + 32 + 1 + 2 + 1 + 2) throw tlsError('short ServerHello');
  let p = 0;
  p += 2; // legacy_version
  const random = body.slice(p, p + 32); p += 32;
  const sidLen = body[p]; p += 1 + sidLen;
  const cipher = readU16(body, p); p += 2;
  p += 1; // compression
  const extLen = readU16(body, p); p += 2;
  const exts = parseExtensions(body, p, Math.min(body.length, p + extLen));
  const isHrr = bytesEqual(random, HRR_RANDOM);
  const versions = exts.get(0x002b);
  if (!versions || readU16(versions, 0) !== 0x0304) {
    // No supported_versions extension: TLS 1.2 ServerHello.
    if (!TLS12_SUITES[cipher]) {
      throw tlsError(
        `server chose unsupported TLS 1.2 cipher 0x${cipher.toString(16)}`);
    }
    return { cipher, isHrr: false, version: '1.2', random,
             group: null, peerPub: null, cookie: null,
             renegInfo: exts.get(0xff01) || null,
             ems: exts.has(0x0017) };
  }
  const keyShare = exts.get(0x0033);
  if (!keyShare) throw tlsError('ServerHello without key_share');
  let group; let peerPub = null;
  if (isHrr) {
    group = readU16(keyShare, 0);
  } else {
    group = readU16(keyShare, 0);
    const len = readU16(keyShare, 2);
    peerPub = keyShare.slice(4, 4 + len);
  }
  return { cipher, isHrr, version: '1.3', random, group, peerPub,
           cookie: exts.get(0x002c) || null };
}

// Minimal X.509 / DER --------------------------------------------------------
function derRead(bytes, off) {
  if (off >= bytes.length) throw tlsError('truncated certificate');
  const tag = bytes[off];
  let p = off + 1;
  if ((tag & 0x1f) === 0x1f) { // multi-byte tag (rare here)
    while (p < bytes.length && (bytes[p] & 0x80)) p++;
    p++;
  }
  if (p >= bytes.length) throw tlsError('truncated certificate');
  let len = bytes[p++];
  if (len & 0x80) {
    const n = len & 0x7f;
    if (n === 0 || n > 4) throw tlsError('bad DER length');
    len = 0;
    for (let i = 0; i < n; i++) len = (len << 8) | bytes[p++];
  }
  if (p + len > bytes.length) throw tlsError('truncated certificate');
  return {
    tag, start: off, headerLen: p - off, len,
    content: bytes.slice(p, p + len),
    raw: bytes.slice(off, p + len),
    end: p + len,
  };
}
function derChildren(node) {
  const out = [];
  let p = 0;
  const b = node.content;
  while (p < b.length) {
    const child = derRead(b, p);
    out.push(child);
    p = child.end;
  }
  return out;
}
function oidToString(content) {
  if (!content.length) return '';
  const parts = [Math.floor(content[0] / 40), content[0] % 40];
  let val = 0;
  for (let i = 1; i < content.length; i++) {
    val = (val << 7) | (content[i] & 0x7f);
    if (!(content[i] & 0x80)) { parts.push(val); val = 0; }
  }
  return parts.join('.');
}
function parseCertTime(node) {
  const s = new TextDecoder().decode(node.content);
  // UTCTime YYMMDDHHMMSSZ | GeneralizedTime YYYYMMDDHHMMSSZ (offsets rare;
  // handle Z and ±HHMM by normalizing to ISO)
  let m = s.match(/^(\d{2})(\d{2})(\d{2})(\d{2})(\d{2})(\d{2})?(Z|[+-]\d{4})?$/);
  let year;
  if (node.tag === 0x17 && m) { // UTCTime
    const yy = Number(m[1]);
    year = yy < 50 ? 2000 + yy : 1900 + yy;
    return Date.parse(
      `${year}-${m[2]}-${m[3]}T${m[4]}:${m[5]}:${m[6] || '00'}` +
      tzSuffix(m[7]));
  }
  m = s.match(/^(\d{4})(\d{2})(\d{2})(\d{2})(\d{2})(\d{2})?(Z|[+-]\d{4})?$/);
  if (m) {
    return Date.parse(
      `${m[1]}-${m[2]}-${m[3]}T${m[4]}:${m[5]}:${m[6] || '00'}` +
      tzSuffix(m[7]));
  }
  return NaN;
}
function tzSuffix(tz) {
  if (!tz || tz === 'Z') return 'Z';
  return `${tz.slice(0, 3)}:${tz.slice(3)}`;
}

/** Parse the bits of a cert we verify. Throws tlsError on malformed DER. */
function parseCertificate(der) {
  const cert = derRead(der, 0);
  const parts = derChildren(cert);
  if (parts.length !== 3) throw tlsError('malformed certificate');
  const [tbs, sigAlgNode, sigBits] = parts;
  const tbsParts = derChildren(tbs);
  let i = 0;
  if (tbsParts[0].tag === 0xa0) i = 1; // [0] version
  // serial, signature, issuer, validity, subject, SPKI, ...
  const validity = derChildren(tbsParts[i + 3]);
  const spki = tbsParts[i + 5];
  const spkiParts = derChildren(spki);
  const spkiAlg = derChildren(spkiParts[0]);
  const spkiOid = oidToString(spkiAlg[0].content);
  const spkiParams = spkiAlg[1] || null;
  let sanDns = [];
  let sanIps = [];
  let eku = null;
  for (let j = i + 6; j < tbsParts.length; j++) {
    if (tbsParts[j].tag !== 0xa3) continue; // [3] extensions
    const extSeq = derChildren(derChildren(tbsParts[j])[0]);
    for (const extNode of extSeq) {
      const fields = derChildren(extNode);
      const oid = oidToString(fields[0].content);
      const valueNode = fields[fields.length - 1];
      if (oid === '2.5.29.17') { // subjectAltName
        const names = derChildren(derRead(valueNode.content, 0));
        for (const name of names) {
          if (name.tag === 0x82) { // dNSName IA5String
            sanDns.push(new TextDecoder().decode(name.content));
          } else if (name.tag === 0x87) { // iPAddress
            sanIps.push([...name.content].join('.'));
          }
        }
      } else if (oid === '2.5.29.37') { // extKeyUsage
        eku = derChildren(derRead(valueNode.content, 0))
          .map((n) => oidToString(n.content));
      }
    }
  }
  const sigAlgParts = derChildren(sigAlgNode);
  return {
    der, tbsRaw: tbs.raw,
    sigAlgOid: oidToString(sigAlgParts[0].content),
    sigAlgParams: sigAlgParts[1] || null,
    signature: sigBits.content.slice(1), // drop unused-bits byte
    notBefore: parseCertTime(validity[0]),
    notAfter: parseCertTime(validity[1]),
    spkiRaw: spki.raw, spkiOid, spkiParams,
    sanDns, sanIps, eku,
  };
}

function sanMatches(hostname, leaf) {
  const host = hostname.toLowerCase();
  if (isIpLiteral(host)) return leaf.sanIps.includes(host);
  return leaf.sanDns.some((pattern) => {
    const p = pattern.toLowerCase();
    if (p === host) return true;
    if (p.startsWith('*.')) {
      const suffix = p.slice(1); // ".example.com"
      if (!host.endsWith(suffix)) return false;
      const left = host.slice(0, host.length - suffix.length);
      return left.length > 0 && !left.includes('.');
    }
    return false;
  });
}

/** WebCrypto verify params for an SPKI, or null if unsupported. */
function spkiVerifyParams(cert, hash) {
  switch (cert.spkiOid) {
    case '1.2.840.10045.2.1': { // EC public key
      const curveOid = cert.spkiParams
        ? oidToString(cert.spkiParams.content) : '';
      const namedCurve = curveOid === '1.2.840.10045.3.1.7' ? 'P-256'
        : curveOid === '1.3.132.0.34' ? 'P-384'
        : curveOid === '1.3.132.0.35' ? 'P-521' : null;
      if (!namedCurve) return null;
      return {
        importAlg: { name: 'ECDSA', namedCurve },
        verifyAlg: { name: 'ECDSA', hash },
        ecdsa: true,
      };
    }
    case '1.2.840.113549.1.1.1': // RSA
      return {
        importAlg: { name: 'RSASSA-PKCS1-v1_5', hash },
        verifyAlg: { name: 'RSASSA-PKCS1-v1_5' },
      };
    case '1.2.840.113549.1.1.10': // RSA-PSS key
      return {
        importAlg: { name: 'RSA-PSS', hash },
        verifyAlg: { name: 'RSA-PSS', saltLength: hash === 'SHA-384' ? 48 : 32 },
      };
    case '1.3.101.112': // Ed25519
      return { importAlg: { name: 'Ed25519' }, verifyAlg: { name: 'Ed25519' } };
    default:
      return null;
  }
}
function ecdsaDerToRaw(der, size) {
  const seq = derRead(der, 0);
  const [rNode, sNode] = derChildren(seq);
  const pad = (node) => {
    let b = node.content;
    while (b.length > size && b[0] === 0) b = b.slice(1);
    const out = new Uint8Array(size);
    out.set(b.slice(-size), size - Math.min(b.length, size));
    return out;
  };
  return concatBytes([pad(rNode), pad(sNode)]);
}
async function verifyWithSpki(cert, hash, signature, data, pssSaltLen) {
  const params = spkiVerifyParams(cert, hash);
  if (!params) return false;
  if (pssSaltLen !== undefined && params.verifyAlg.name === 'RSA-PSS') {
    params.verifyAlg = { name: 'RSA-PSS', saltLength: pssSaltLen };
  }
  let key;
  try {
    key = await crypto.subtle.importKey(
      'spki', cert.spkiRaw, params.importAlg, false, ['verify']);
  } catch {
    return false;
  }
  let sig = signature;
  if (params.ecdsa) {
    const size = params.importAlg.namedCurve === 'P-256' ? 32
      : params.importAlg.namedCurve === 'P-384' ? 48 : 66;
    try { sig = ecdsaDerToRaw(signature, size); } catch { return false; }
  }
  try {
    return await crypto.subtle.verify(params.verifyAlg, key, sig, data);
  } catch {
    return false;
  }
}

/** Verify leaf signature was made by issuer cert's key. */
async function verifyCertSignature(leaf, issuer) {
  const oid = leaf.sigAlgOid;
  const table = {
    '1.2.840.10045.4.3.2': 'SHA-256', // ecdsa-with-SHA256
    '1.2.840.10045.4.3.3': 'SHA-384',
    '1.2.840.10045.4.3.4': 'SHA-512',
    '1.2.840.113549.1.1.11': 'SHA-256', // sha256WithRSAEncryption
    '1.2.840.113549.1.1.12': 'SHA-384',
    '1.2.840.113549.1.1.13': 'SHA-512',
    '1.3.101.112': 'SHA-256', // Ed25519 (hash unused)
  };
  if (oid === '1.2.840.113549.1.1.10') { // RSASSA-PSS: parse params
    let hash = 'SHA-1'; let saltLen = 20;
    try {
      if (leaf.sigAlgParams) {
        for (const field of derChildren(leaf.sigAlgParams)) {
          const inner = derChildren(field)[0];
          if (field.tag === 0xa0) {
            const hOid = oidToString(derChildren(inner)[0].content);
            hash = { '2.16.840.1.101.3.4.2.1': 'SHA-256',
                     '2.16.840.1.101.3.4.2.2': 'SHA-384',
                     '2.16.840.1.101.3.4.2.3': 'SHA-512' }[hOid] || hash;
          } else if (field.tag === 0xa2) {
            saltLen = inner.content.reduce((n, b) => (n << 8) | b, 0);
          }
        }
      }
    } catch { /* fall through with defaults */ }
    // RSA-PSS issuer key may be plain RSA SPKI: import as RSA-PSS.
    const issuerAsPss = { ...issuer, spkiOid: '1.2.840.113549.1.1.10' };
    return verifyWithSpki(issuerAsPss, hash, leaf.signature, leaf.tbsRaw, saltLen);
  }
  const hash = table[oid];
  if (!hash) return false;
  return verifyWithSpki(issuer, hash, leaf.signature, leaf.tbsRaw);
}

const TLS_SIG_SCHEMES = {
  0x0403: { hash: 'SHA-256' },                    // ecdsa_secp256r1_sha256
  0x0503: { hash: 'SHA-384' },                    // ecdsa_secp384r1_sha384
  0x0804: { hash: 'SHA-256', pss: true },         // rsa_pss_rsae_sha256
  0x0805: { hash: 'SHA-384', pss: true },         // rsa_pss_rsae_sha384
  0x0806: { hash: 'SHA-512', pss: true },         // rsa_pss_rsae_sha512
  0x0401: { hash: 'SHA-256' },                    // rsa_pkcs1_sha256
  0x0501: { hash: 'SHA-384' },                    // rsa_pkcs1_sha384
  0x0807: { hash: 'SHA-256' },                    // ed25519
};
async function verifyCertificateVerify(leaf, scheme, signature, transcriptHash) {
  const info = TLS_SIG_SCHEMES[scheme];
  if (!info) throw tlsError(`unsupported CertificateVerify scheme 0x${scheme.toString(16)}`);
  const content = concatBytes([
    new Uint8Array(64).fill(0x20),
    new TextEncoder().encode('TLS 1.3, server CertificateVerify'),
    new Uint8Array([0]),
    transcriptHash,
  ]);
  let certForVerify = leaf;
  if (info.pss && leaf.spkiOid === '1.2.840.113549.1.1.1') {
    certForVerify = { ...leaf, spkiOid: '1.2.840.113549.1.1.10' };
  }
  const saltLen = info.hash === 'SHA-384' ? 48 : info.hash === 'SHA-512' ? 64 : 32;
  const ok = await verifyWithSpki(
    certForVerify, info.hash, signature, content, info.pss ? saltLen : undefined);
  if (!ok) throw tlsError('CertificateVerify signature invalid');
}

async function verifyServerCertificate(certsDer, hostname, mode) {
  if (mode === 'none') return;
  if (!certsDer.length) throw tlsError('server sent no certificate');
  const leaf = parseCertificate(certsDer[0]);
  const now = Date.now();
  if (!(leaf.notBefore <= now && now <= leaf.notAfter)) {
    throw tlsError(`certificate for ${hostname} expired/not yet valid`);
  }
  if (!sanMatches(hostname, leaf)) {
    throw tlsError(
      `certificate SAN mismatch for ${hostname} ` +
      `(cert: ${leaf.sanDns.join(', ') || leaf.sanIps.join(', ') || 'no SAN'})`);
  }
  if (leaf.eku && !leaf.eku.includes('1.3.6.1.5.5.7.3.1') &&
      !leaf.eku.includes('2.5.29.37.0')) {
    throw tlsError('certificate EKU lacks serverAuth');
  }
  if (certsDer.length < 2) {
    throw tlsError(
      'server presented a single (self-signed?) certificate; ' +
      'chain mode requires leaf+issuer (set tlsVerify:"none" to allow)');
  }
  const issuer = parseCertificate(certsDer[1]);
  if (!await verifyCertSignature(leaf, issuer)) {
    throw tlsError('leaf certificate signature does not verify against issuer');
  }
  return leaf;
}

// Buffered byte reader shared by socket / WS / TLS streams ------------------
class BufferedByteReader {
  constructor(fillFn) {
    this.fillFn = fillFn;
    this.buf = new Uint8Array(0);
    this.done = false;
  }
  get buffered() { return this.buf.length; }
  async fill() {
    if (this.done) return false;
    const chunk = await this.fillFn();
    if (!chunk || chunk.length === 0) { this.done = true; return false; }
    const merged = new Uint8Array(this.buf.length + chunk.length);
    merged.set(this.buf, 0);
    merged.set(chunk, this.buf.length);
    this.buf = merged;
    return true;
  }
  async readExact(n) {
    while (this.buf.length < n) {
      if (!await this.fill()) throw new Error('socket closed early');
    }
    const out = this.buf.slice(0, n);
    this.buf = this.buf.slice(n);
    return out;
  }
  async readUntilHeaderEnd() {
    for (;;) {
      const idx = indexOfHeaderEnd(this.buf);
      if (idx !== -1) {
        const out = this.buf.slice(0, idx + 4);
        this.buf = this.buf.slice(idx + 4);
        return out;
      }
      if (this.buf.length > 128 * 1024) throw new Error('HTTP headers too large');
      if (!await this.fill()) throw new Error('socket closed before HTTP headers');
    }
  }
  async readLine() {
    for (;;) {
      const idx = indexOfCrlf(this.buf, 0);
      if (idx !== -1) {
        const line = new TextDecoder().decode(this.buf.slice(0, idx));
        this.buf = this.buf.slice(idx + 2);
        return line;
      }
      if (!await this.fill()) throw new Error('socket closed mid-line');
    }
  }
  async readToEnd(max) {
    while (!this.done) {
      if (this.buf.length > max) throw new Error('response too large');
      await this.fill();
    }
    const out = this.buf;
    this.buf = new Uint8Array(0);
    return out;
  }
}

/** Byte stream over a WebSocket (VLESS-WS), with read timeout. */
class WsByteStream extends BufferedByteReader {
  constructor(ws) {
    const queue = [];
    let waiter = null;
    let closed = false;
    super(async () => {
      if (queue.length) return queue.shift();
      if (closed) return null;
      return new Promise((resolve, reject) => {
        const timer = setTimeout(() => {
          waiter = null;
          reject(new Error('socket read timeout'));
        }, SOCKET_TIMEOUT_MS);
        waiter = (chunk) => { clearTimeout(timer); resolve(chunk); };
      });
    });
    this.ws = ws;
    this.closeCode = null;
    this.closeReason = '';
    this.totalRead = 0;
    this.firstBytes = new Uint8Array(0); // first <=32B, for error diagnosis
    // Cloudflare Workers deliver binary WS messages as Blob by default;
    // ask for ArrayBuffer, and still handle Blob below (String(blob)
    // is "[object Blob]" — that string was being parsed as VLESS data).
    try { ws.binaryType = 'arraybuffer'; } catch { /* ignore */ }
    let msgChain = Promise.resolve();
    ws.addEventListener('message', (event) => {
      // Serialize conversions so Blob messages keep their order.
      msgChain = msgChain.then(async () => {
        let data;
        if (event.data instanceof ArrayBuffer) {
          data = new Uint8Array(event.data);
        } else if (typeof Blob !== 'undefined' &&
                   event.data instanceof Blob) {
          data = new Uint8Array(await event.data.arrayBuffer());
        } else if (ArrayBuffer.isView(event.data)) {
          data = new Uint8Array(event.data.buffer, event.data.byteOffset,
            event.data.byteLength);
        } else {
          data = new TextEncoder().encode(String(event.data));
        }
        this.totalRead += data.length;
        if (this.firstBytes.length < 32) {
          this.firstBytes = concatBytes(
            [this.firstBytes, data]).slice(0, 32);
        }
        if (waiter) { const w = waiter; waiter = null; w(data); }
        else queue.push(data);
      });
    });
    const onClose = (event) => {
      // Let in-flight Blob conversions land before signalling EOF.
      msgChain.then(() => {
        closed = true;
        if (event && typeof event.code === 'number') {
          this.closeCode = event.code;
        }
        if (event && event.reason) this.closeReason = String(event.reason);
        if (waiter) { const w = waiter; waiter = null; w(null); }
      });
    };
    ws.addEventListener('close', onClose);
    ws.addEventListener('error', onClose);
  }
  async write(bytes) {
    // Never hand ws.send a Blob/typed-array view it might stringify or
    // mis-slice: always send an exact ArrayBuffer.
    if (typeof Blob !== 'undefined' && bytes instanceof Blob) {
      this.ws.send(await bytes.arrayBuffer());
    } else if (ArrayBuffer.isView(bytes)) {
      this.ws.send(bytes.buffer.slice(
        bytes.byteOffset, bytes.byteOffset + bytes.byteLength));
    } else {
      this.ws.send(bytes);
    }
  }
  close() { try { this.ws.close(); } catch { /* ignore */ } }
}

async function readTlsRecord(transport) {
  const header = await transport.readExact(5);
  const len = readU16(header, 3);
  if (len > 16640 + 256) throw tlsError(`record too large (${len})`);
  const payload = len ? await transport.readExact(len) : new Uint8Array(0);
  return { type: header[0], header, payload };
}
function alertError(data) {
  const desc = data.length >= 2 ? data[1] : -1;
  return tlsError(`server alert ${TLS_ALERTS[desc] || desc}`);
}

// TLS 1.2 (ECDHE + AES-GCM) -------------------------------------------------
/** TLS 1.2 PRF (RFC 5246 §5) with the suite hash. */
async function tls12Prf(suite, secret, label, seed, length) {
  const labelSeed = concatBytes([new TextEncoder().encode(label), seed]);
  const out = [];
  let a = await hmac(suite, secret, labelSeed);
  let produced = 0;
  while (produced < length) {
    const block = await hmac(suite, secret, concatBytes([a, labelSeed]));
    out.push(block);
    produced += block.length;
    a = await hmac(suite, secret, a);
  }
  return concatBytes(out).slice(0, length);
}
function tls12SeqBytes(seq) {
  const out = new Uint8Array(8);
  let v = seq;
  for (let i = 7; i >= 0 && v > 0n; i--) {
    out[i] = Number(v & 0xffn);
    v >>= 8n;
  }
  return out;
}
/** Encrypt one TLS 1.2 AES-GCM record; explicit nonce = seq. */
async function tls12RecordEncrypt(keys, type, plaintext) {
  const explicit = tls12SeqBytes(keys.seq);
  const iv = concatBytes([keys.salt, explicit]);
  const aad = concatBytes([
    explicit, new Uint8Array([type, 0x03, 0x03]), u16be(plaintext.length),
  ]);
  const ct = new Uint8Array(await crypto.subtle.encrypt(
    { name: 'AES-GCM', iv, additionalData: aad }, keys.key, plaintext));
  keys.seq += 1n;
  const payload = concatBytes([explicit, ct]);
  return concatBytes([
    new Uint8Array([type, 0x03, 0x03]), u16be(payload.length), payload,
  ]);
}
async function tls12RecordDecrypt(keys, type, payload) {
  if (payload.length < 8 + 16) throw tlsError('short TLS 1.2 record');
  const explicit = payload.slice(0, 8);
  const ct = payload.slice(8);
  const plainLen = ct.length - 16;
  const aad = concatBytes([
    tls12SeqBytes(keys.seq), new Uint8Array([type, 0x03, 0x03]),
    u16be(plainLen),
  ]);
  let pt;
  try {
    pt = new Uint8Array(await crypto.subtle.decrypt(
      { name: 'AES-GCM', iv: concatBytes([keys.salt, explicit]),
        additionalData: aad }, keys.key, ct));
  } catch {
    throw tlsError('TLS 1.2 record decryption failed (bad_record_mac)');
  }
  keys.seq += 1n;
  return pt;
}
async function tls12Keys(suite, masterSecret, clientRandom, serverRandom) {
  const keyBlock = await tls12Prf(suite, masterSecret, 'key expansion',
    concatBytes([serverRandom, clientRandom]), 2 * (suite.keyLen + 4));
  let off = 0;
  const take = (n) => { const v = keyBlock.slice(off, off + n); off += n; return v; };
  const clientKey = take(suite.keyLen);
  const serverKey = take(suite.keyLen);
  const clientSalt = take(4);
  const serverSalt = take(4);
  const imp = (raw) => crypto.subtle.importKey(
    'raw', raw, { name: 'AES-GCM' }, false, ['encrypt', 'decrypt']);
  return {
    client: { key: await imp(clientKey), salt: clientSalt, seq: 0n },
    server: { key: await imp(serverKey), salt: serverSalt, seq: 0n },
  };
}

/** Application-data stream after handshake; reader + write(). */
class TlsStream extends BufferedByteReader {
  constructor(transport, suite, clientKeys, serverKeys, version = '1.3') {
    const self = { stream: null };
    super(async () => self.stream.readAppRecord());
    self.stream = this;
    this.transport = transport;
    this.suite = suite;
    this.clientKeys = clientKeys;
    this.serverKeys = serverKeys;
    this.version = version;
    this.handshakeBuf = new Uint8Array(0);
  }
  async write(plaintext) {
    // Split into <=16KiB records.
    for (let off = 0; off < plaintext.length || off === 0; off += 16384) {
      const chunk = plaintext.slice(off, off + 16384);
      const record = this.version === '1.2'
        ? await tls12RecordEncrypt(this.clientKeys, 23, chunk)
        : await tlsRecordEncrypt(this.clientKeys, 23, chunk);
      await this.transport.write(record);
      if (plaintext.length === 0) break;
    }
  }
  async updateKeys(which) {
    const keys = which === 'server' ? this.serverKeys : this.clientKeys;
    const nextSecret = await hkdfExpandLabel(
      this.suite, keys.secret, 'traffic upd', null, this.suite.hashLen);
    const fresh = await tlsTrafficKeys(this.suite, nextSecret);
    if (which === 'server') this.serverKeys = fresh;
    else this.clientKeys = fresh;
  }
  /** Returns next plaintext chunk, or null on close_notify/EOF. */
  async readAppRecord() {
    for (;;) {
      let record;
      try {
        record = await readTlsRecord(this.transport);
      } catch (e) {
        if (/socket closed early/.test(e.message)) return null;
        throw e;
      }
      if (record.type === 20) continue; // ChangeCipherSpec: ignore
      if (this.version === '1.2') {
        if (record.type !== 23 && record.type !== 21) {
          throw tlsError(
            `unexpected record type ${record.type} after TLS 1.2 handshake`);
        }
        const plain = await tls12RecordDecrypt(
          this.serverKeys, record.type, record.payload);
        if (record.type === 21) { // encrypted alert
          if (plain[1] === 0) return null; // close_notify
          throw alertError(plain);
        }
        return plain;
      }
      if (record.type === 21) { // plaintext alert
        if (record.payload[1] === 0) return null;
        throw alertError(record.payload);
      }
      if (record.type !== 23) {
        throw tlsError(`unexpected record type ${record.type} after handshake`);
      }
      const { type, data } = await tlsRecordDecrypt(
        this.serverKeys, record.header, record.payload);
      if (type === 23) return data;
      if (type === 21) {
        if (data[1] === 0) return null; // close_notify
        throw alertError(data);
      }
      if (type === 22) {
        // Post-handshake handshake messages (tickets, KeyUpdate).
        this.handshakeBuf = concatBytes([this.handshakeBuf, data]);
        await this.handlePostHandshake();
        continue;
      }
      throw tlsError(`unexpected inner content type ${type}`);
    }
  }
  async handlePostHandshake() {
    for (;;) {
      if (this.handshakeBuf.length < 4) return;
      const len = readU24(this.handshakeBuf, 1);
      if (this.handshakeBuf.length < 4 + len) return;
      const msgType = this.handshakeBuf[0];
      const body = this.handshakeBuf.slice(4, 4 + len);
      this.handshakeBuf = this.handshakeBuf.slice(4 + len);
      if (msgType === 4) continue; // NewSessionTicket: skip
      if (msgType === 24) { // KeyUpdate
        const requested = body[0] === 1;
        await this.updateKeys('server');
        if (requested) {
          const ku = new Uint8Array([24, 0, 0, 1, 0]);
          const record = await tlsRecordEncrypt(this.clientKeys, 22, ku);
          await this.transport.write(record);
          await this.updateKeys('client');
        }
        continue;
      }
      throw tlsError(`unexpected post-handshake message ${msgType}`);
    }
  }
}

/**
 * TLS 1.2 handshake continuation after ServerHello (ECDHE+AES-GCM).
 * transcript already holds [ClientHello, ServerHello].
 */
async function tls12Handshake(transport, hostname, verifyMode, ctx) {
  const { suite, serverHello, clientRandom, shares, transcript,
          checkDeadline } = ctx;
  const serverRandom = serverHello.random;
  let certsDer = null;
  let leaf = null;
  let ske = null; // {group, peerPub, params, scheme, signature}
  let hsBuf = new Uint8Array(0);
  let done = false;
  while (!done) {
    checkDeadline();
    const record = await readTlsRecord(transport);
    if (record.type === 21) throw alertError(record.payload);
    if (record.type !== 22) {
      throw tlsError(
        `expected TLS 1.2 handshake, got record type ${record.type}`);
    }
    hsBuf = concatBytes([hsBuf, record.payload]);
    while (hsBuf.length >= 4) {
      const len = readU24(hsBuf, 1);
      if (hsBuf.length < 4 + len) break;
      const msg = hsBuf.slice(0, 4 + len);
      const msgType = msg[0];
      const body = msg.slice(4);
      hsBuf = hsBuf.slice(4 + len);
      transcript.push(msg);
      if (msgType === 11) { // Certificate (1.2: no context/extensions)
        certsDer = [];
        let q = 0;
        const listLen = readU24(body, q); q += 3;
        const listEnd = Math.min(body.length, q + listLen);
        while (q + 3 <= listEnd) {
          const certLen = readU24(body, q); q += 3;
          certsDer.push(body.slice(q, q + certLen));
          q += certLen;
        }
        leaf = await verifyServerCertificate(certsDer, hostname, verifyMode);
        if (!leaf && certsDer.length) {
          try { leaf = parseCertificate(certsDer[0]); } catch { leaf = null; }
        }
      } else if (msgType === 12) { // ServerKeyExchange (ECDHE)
        if (body[0] !== 3) {
          throw tlsError(`unsupported EC curve type ${body[0]}`);
        }
        const group = readU16(body, 1);
        const pubLen = body[3];
        const peerPub = body.slice(4, 4 + pubLen);
        const params = body.slice(0, 4 + pubLen);
        const scheme = readU16(body, 4 + pubLen);
        const sigLen = readU16(body, 6 + pubLen);
        const signature = body.slice(8 + pubLen, 8 + pubLen + sigLen);
        ske = { group, peerPub, params, scheme, signature };
      } else if (msgType === 13) {
        throw tlsError('server requested a client certificate (unsupported)');
      } else if (msgType === 14) { // ServerHelloDone
        done = true;
      } else {
        throw tlsError(`unexpected TLS 1.2 handshake message ${msgType}`);
      }
    }
  }
  if (!certsDer || !leaf) throw tlsError('TLS 1.2 server sent no certificate');
  if (!ske) throw tlsError('TLS 1.2 server sent no ServerKeyExchange');
  // Verify SKE signature: clientRandom + serverRandom + EC params,
  // signed by the leaf key (scheme per signature_algorithms).
  const schemeInfo = TLS_SIG_SCHEMES[ske.scheme];
  if (!schemeInfo) {
    throw tlsError(
      `unsupported ServerKeyExchange scheme 0x${ske.scheme.toString(16)}`);
  }
  const skeSigned = concatBytes([clientRandom, serverRandom, ske.params]);
  // Some 1.2 servers sign SKE with rsa_pss_rsae_* (observed live).
  let leafForSke = leaf;
  if (schemeInfo.pss && leaf.spkiOid === '1.2.840.113549.1.1.1') {
    leafForSke = { ...leaf, spkiOid: '1.2.840.113549.1.1.10' };
  }
  const pssSalt = schemeInfo.hash === 'SHA-384' ? 48
    : schemeInfo.hash === 'SHA-512' ? 64 : 32;
  if (!await verifyWithSpki(leafForSke, schemeInfo.hash, ske.signature,
      skeSigned, schemeInfo.pss ? pssSalt : undefined)) {
    throw tlsError('ServerKeyExchange signature invalid');
  }
  const groupName = ske.group === TLS_GROUPS.x25519 ? 'x25519'
    : ske.group === TLS_GROUPS.secp256r1 ? 'secp256r1' : null;
  if (!groupName) {
    throw tlsError(`unsupported ECDHE group 0x${ske.group.toString(16)}`);
  }
  let share = shares.find((sh) => sh.group === ske.group);
  if (!share) {
    share = await genKeyShare(groupName);
    if (!share) throw tlsError(`cannot generate ${groupName} key share`);
    shares.push(share);
  }
  const premaster = await deriveSharedSecret(share, ske.peerPub);
  // ClientKeyExchange first: the RFC 7627 session hash runs from
  // ClientHello through ClientKeyExchange inclusive.
  const ckeBody = vec8(share.pub);
  const cke = concatBytes([new Uint8Array([16]), u24be(ckeBody.length), ckeBody]);
  transcript.push(cke);
  // Extended master secret (RFC 7627) when the server echoed EMS.
  let masterSecret;
  if (serverHello.ems) {
    const sessionHash = await tlsHash(suite, concatBytes(transcript));
    masterSecret = await tls12Prf(
      suite, premaster, 'extended master secret', sessionHash, 48);
  } else {
    masterSecret = await tls12Prf(suite, premaster, 'master secret',
      concatBytes([clientRandom, serverRandom]), 48);
  }
  const keys = await tls12Keys(suite, masterSecret, clientRandom, serverRandom);
  // ChangeCipherSpec + encrypted Finished.
  const clientVerify = await tls12Prf(suite, masterSecret, 'client finished',
    await tlsHash(suite, concatBytes(transcript)), 12);
  const clientFinished = concatBytes([
    new Uint8Array([20]), u24be(clientVerify.length), clientVerify,
  ]);
  transcript.push(clientFinished);
  await transport.write(concatBytes([
    new Uint8Array([22, 0x03, 0x03]), u16be(cke.length), cke,
    new Uint8Array([20, 0x03, 0x03, 0x00, 0x01, 0x01]),
    await tls12RecordEncrypt(keys.client, 22, clientFinished),
  ]));
  // Server ChangeCipherSpec + encrypted Finished.
  let serverFinished = null;
  let finBuf = hsBuf;
  while (!serverFinished) {
    checkDeadline();
    const record = await readTlsRecord(transport);
    if (record.type === 20) continue; // CCS
    if (record.type === 21) throw alertError(record.payload);
    if (record.type !== 22) {
      throw tlsError(
        `expected TLS 1.2 Finished, got record type ${record.type}`);
    }
    const plain = await tls12RecordDecrypt(keys.server, 22, record.payload);
    finBuf = concatBytes([finBuf, plain]);
    if (finBuf.length >= 4 && finBuf.length >= 4 + readU24(finBuf, 1)) {
      serverFinished = finBuf.slice(0, 4 + readU24(finBuf, 1));
      finBuf = finBuf.slice(serverFinished.length);
    }
  }
  if (serverFinished[0] !== 20) {
    throw tlsError('expected TLS 1.2 server Finished');
  }
  const expectedVerify = await tls12Prf(
    suite, masterSecret, 'server finished',
    await tlsHash(suite, concatBytes(transcript)), 12);
  if (!bytesEqual(expectedVerify, serverFinished.slice(4))) {
    throw tlsError('TLS 1.2 server Finished verify_data mismatch');
  }
  const stream = new TlsStream(
    transport, suite, keys.client, keys.server, '1.2');
  if (finBuf.length) stream.buf = finBuf;
  return stream;
}

/**
 * TLS handshake over transport {readExact(n), write(bytes)}:
 * TLS 1.3 preferred, TLS 1.2 (ECDHE+AES-GCM) fallback.
 * Returns a TlsStream (BufferedByteReader + write) for app data.
 */
async function tlsConnect(transport, hostname, opts = {}) {
  const verifyMode = opts.tlsVerify === 'none' ? 'none' : 'chain';
  const deadline = Date.now() + SOCKET_TIMEOUT_MS;
  const checkDeadline = () => {
    if (Date.now() > deadline) throw tlsError('handshake timeout');
  };

  const shares = [];
  const x = await genKeyShare('x25519');
  if (x) shares.push(x);
  shares.push(await genKeyShare('secp256r1'));
  const random = crypto.getRandomValues(new Uint8Array(32));
  const sessionId = crypto.getRandomValues(new Uint8Array(32));

  let transcript = []; // handshake message bytes, in order
  const transcriptHash = async (suite) =>
    tlsHash(suite, concatBytes(transcript));

  let clientHello = buildClientHello(
    { hostname, random, sessionId, shares });
  transcript.push(clientHello);
  // No middlebox-compat ChangeCipherSpec after ClientHello: TLS 1.3
  // servers tolerate its absence, but a TLS 1.2 server reads an early
  // CCS in the wrong state and aborts with unexpected_message
  // (observed live + local OpenSSL 1.2 server, 2026-12-23).
  await transport.write(concatBytes([
    new Uint8Array([22, 0x03, 0x01]), u16be(clientHello.length), clientHello,
  ]));

  // ServerHello (possibly after HelloRetryRequest).
  let serverHello = null;
  let suite = null;
  let chosenShare = null;
  for (let attempt = 0; attempt < 2; attempt++) {
    checkDeadline();
    let record = await readTlsRecord(transport);
    while (record.type === 20) record = await readTlsRecord(transport);
    if (record.type === 21) throw alertError(record.payload);
    if (record.type !== 22) {
      throw tlsError(`expected ServerHello, got record type ${record.type}`);
    }
    const msg = record.payload;
    if (msg[0] !== 2) throw tlsError(`expected ServerHello, got handshake ${msg[0]}`);
    const parsed = parseServerHello(msg);
    if (parsed.version === '1.2') {
      transcript.push(msg);
      return tls12Handshake(transport, hostname, verifyMode, {
        suite: TLS12_SUITES[parsed.cipher], serverHello: parsed,
        clientRandom: random, shares, transcript, checkDeadline,
      });
    }
    suite = TLS13_SUITES[parsed.cipher];
    if (!suite) {
      throw tlsError(
        `server chose unsupported cipher 0x${parsed.cipher.toString(16)} ` +
        '(only AES-GCM suites offered)');
    }
    if (!parsed.isHrr) {
      transcript.push(msg);
      serverHello = parsed;
      chosenShare = shares.find((s) => s.group === parsed.group);
      if (!chosenShare) {
        throw tlsError(`server key_share group 0x${parsed.group.toString(16)} not offered`);
      }
      break;
    }
    // HelloRetryRequest: synthetic transcript + new ClientHello.
    if (attempt === 1) throw tlsError('second HelloRetryRequest');
    const ch1Hash = await tlsHash(suite, concatBytes(transcript));
    transcript = [concatBytes([
      new Uint8Array([254]), u24be(ch1Hash.length), ch1Hash,
    ]), msg];
    const groupName = parsed.group === TLS_GROUPS.x25519 ? 'x25519'
      : parsed.group === TLS_GROUPS.secp256r1 ? 'secp256r1' : null;
    if (!groupName) {
      throw tlsError(`HelloRetryRequest for unsupported group 0x${parsed.group.toString(16)}`);
    }
    let share = shares.find((s) => s.group === parsed.group);
    if (!share) {
      share = await genKeyShare(groupName);
      if (!share) throw tlsError(`cannot generate ${groupName} key share`);
      shares.push(share);
    }
    clientHello = buildClientHello({
      hostname, random, sessionId, shares: [share],
      cookie: parsed.cookie ? parsed.cookie.slice(2) : null,
    });
    transcript.push(clientHello);
    await transport.write(concatBytes([
      new Uint8Array([22, 0x03, 0x01]), u16be(clientHello.length), clientHello,
    ]));
  }

  const shared = await deriveSharedSecret(chosenShare, serverHello.peerPub);
  const zeros = new Uint8Array(suite.hashLen);
  const early = await hkdfExtract(suite, null, zeros);
  const derived1 = await deriveSecret(
    suite, early, 'derived', await tlsHash(suite, new Uint8Array(0)));
  const handshakeSecret = await hkdfExtract(suite, derived1, shared);
  const hsHash = await transcriptHash(suite); // CH..SH
  const clientHsSecret = await deriveSecret(
    suite, handshakeSecret, 'c hs traffic', hsHash);
  const serverHsSecret = await deriveSecret(
    suite, handshakeSecret, 's hs traffic', hsHash);
  const clientHsKeys = await tlsTrafficKeys(suite, clientHsSecret);
  const serverHsKeys = await tlsTrafficKeys(suite, serverHsSecret);
  const derived2 = await deriveSecret(
    suite, handshakeSecret, 'derived', await tlsHash(suite, new Uint8Array(0)));
  const masterSecret = await hkdfExtract(suite, derived2, zeros);

  // Encrypted server flight until Finished.
  let hsBuf = new Uint8Array(0);
  let certsDer = null;
  let leaf = null;
  let certRequest = false;
  let serverFinished = false;
  while (!serverFinished) {
    checkDeadline();
    const record = await readTlsRecord(transport);
    if (record.type === 20) continue; // CCS
    if (record.type === 21) throw alertError(record.payload);
    if (record.type !== 23) {
      throw tlsError(`expected encrypted handshake, got record type ${record.type}`);
    }
    const { type, data } = await tlsRecordDecrypt(
      serverHsKeys, record.header, record.payload);
    if (type === 21) throw alertError(data);
    if (type !== 22) throw tlsError(`unexpected inner type ${type} in handshake`);
    hsBuf = concatBytes([hsBuf, data]);
    while (hsBuf.length >= 4) {
      const len = readU24(hsBuf, 1);
      if (hsBuf.length < 4 + len) break;
      const msg = hsBuf.slice(0, 4 + len);
      const msgType = msg[0];
      const body = msg.slice(4);
      hsBuf = hsBuf.slice(4 + len);
      if (msgType === 8) { // EncryptedExtensions: nothing required
        transcript.push(msg);
      } else if (msgType === 13) { // CertificateRequest
        certRequest = true;
        transcript.push(msg);
      } else if (msgType === 11) { // Certificate
        transcript.push(msg);
        certsDer = [];
        let p = 0;
        const ctxLen = body[p]; p += 1 + ctxLen;
        const listLen = readU24(body, p); p += 3;
        const listEnd = Math.min(body.length, p + listLen);
        while (p + 3 <= listEnd) {
          const certLen = readU24(body, p); p += 3;
          certsDer.push(body.slice(p, p + certLen));
          p += certLen;
          const extLen = readU16(body, p); p += 2 + extLen;
        }
        leaf = await verifyServerCertificate(certsDer, hostname, verifyMode);
        if (!leaf && certsDer.length) {
          try { leaf = parseCertificate(certsDer[0]); } catch { leaf = null; }
        }
      } else if (msgType === 15) { // CertificateVerify
        if (!leaf) throw tlsError('CertificateVerify without certificate');
        const scheme = readU16(body, 0);
        const sigLen = readU16(body, 2);
        const signature = body.slice(4, 4 + sigLen);
        await verifyCertificateVerify(
          leaf, scheme, signature, await transcriptHash(suite));
        transcript.push(msg);
      } else if (msgType === 20) { // Finished
        const finishedKey = await hkdfExpandLabel(
          suite, serverHsSecret, 'finished', null, suite.hashLen);
        const expected = await hmac(
          suite, finishedKey, await transcriptHash(suite));
        if (!bytesEqual(expected, body)) {
          throw tlsError('server Finished MAC mismatch');
        }
        transcript.push(msg);
        serverFinished = true;
      } else {
        throw tlsError(`unexpected handshake message ${msgType}`);
      }
    }
  }

  // Application traffic secrets: transcript through server Finished.
  const appHash = await transcriptHash(suite);
  const clientAppSecret = await deriveSecret(
    suite, masterSecret, 'c ap traffic', appHash);
  const serverAppSecret = await deriveSecret(
    suite, masterSecret, 's ap traffic', appHash);
  const clientAppKeys = await tlsTrafficKeys(suite, clientAppSecret);
  const serverAppKeys = await tlsTrafficKeys(suite, serverAppSecret);

  // Client flight: [empty Certificate if requested] + Finished,
  // encrypted with client handshake keys.
  if (certRequest) {
    const emptyCert = new Uint8Array([11, 0, 0, 4, 0, 0, 0, 0]);
    transcript.push(emptyCert);
    await transport.write(
      await tlsRecordEncrypt(clientHsKeys, 22, emptyCert));
  }
  const clientFinishedKey = await hkdfExpandLabel(
    suite, clientHsSecret, 'finished', null, suite.hashLen);
  const verifyData = await hmac(
    suite, clientFinishedKey, await transcriptHash(suite));
  const finishedMsg = concatBytes([
    new Uint8Array([20]), u24be(verifyData.length), verifyData,
  ]);
  await transport.write(
    await tlsRecordEncrypt(clientHsKeys, 22, finishedMsg));

  const stream = new TlsStream(
    transport, suite, clientAppKeys, serverAppKeys);
  if (hsBuf.length) stream.handshakeBuf = hsBuf;
  return stream;
}

// ── http-proxy / socks5 via cloudflare:sockets ───────────────────────────────

/** "Basic ..." Proxy-Authorization value, or null when no username. */
function proxyAuthValue(outbound) {
  if (!outbound.username) return null;
  return 'Basic ' + bytesToBase64(new TextEncoder().encode(
    `${outbound.username}:${outbound.password || ''}`));
}

async function viaSocketProxy(norm, outbound, ctx, redirectDepth) {
  const isHttps = norm.url.protocol === 'https:';
  const targetPort = Number(norm.url.port) || (isHttps ? 443 : 80);

  // Loop guard: don't dial the proxy to reach itself.
  if (norm.url.hostname.toLowerCase() === String(outbound.host).toLowerCase() &&
      targetPort === Number(outbound.port)) {
    return { e: 'loop guard: target is the proxy itself' };
  }

  // Plain TCP always: https targets get TLS from our JS TLS 1.3 client
  // (tlsConnect) so SNI = target, not the proxy (startTls sends the
  // connect() hostname as SNI, which hangs SNI-requiring targets).
  const socket = connect(
    { hostname: outbound.host, port: Number(outbound.port) },
    { allowHalfOpen: false, secureTransport: 'off' },
  );
  // Stage label so a bare "socket closed early" becomes actionable.
  let stage = outbound.type === 'socks5' ? 'socks5 handshake'
    : isHttps ? 'http-proxy CONNECT' : 'connect';
  try {
    let reader = new SocketReader(socket.readable);
    const writer = socket.writable.getWriter();

    if (outbound.type === 'socks5') {
      await socks5Handshake(reader, writer, outbound, norm.url.hostname, targetPort);
    } else if (isHttps) {
      await httpConnectHandshake(reader, writer, outbound, norm.url.hostname, targetPort);
    }
    // http-proxy + http target needs no handshake: absolute-URI request line.
    let stream = reader;
    let write = (bytes) => writer.write(bytes);
    if (isHttps) {
      stage = 'target TLS (JS)';
      const tls = await tlsConnect(
        { readExact: (n) => reader.readExact(n), write },
        norm.url.hostname, { tlsVerify: outbound.tlsVerify });
      stream = tls;
      write = (bytes) => tls.write(bytes);
    }

    stage = 'HTTP response';
    const absoluteUri = outbound.type === 'http-proxy' && !isHttps;
    await write(buildHttpRequest(
      norm, absoluteUri, absoluteUri ? proxyAuthValue(outbound) : null));

    const resp = await readHttpResponse(stream, norm.method);
    return await maybeRedirect(resp, norm, outbound, ctx, redirectDepth,
      (next) => viaSocketProxy(next, outbound, ctx, redirectDepth + 1));
  } catch (err) {
    const msg = err && err.message ? err.message : String(err);
    // Already-labeled protocol errors pass through; transport failures
    // get the stage they died in.
    if (/^(socks5|http-proxy|tls-js):/.test(msg)) throw err;
    if (/socket closed|socket read timeout/.test(msg)) {
      throw new Error(
        `${outbound.type}: server closed connection during ${stage} ` +
        '(wrong type? http-proxy vs socks5, or bad credentials)');
    }
    throw new Error(`${outbound.type}: failed during ${stage}: ${msg}`);
  } finally {
    try { await socket.close(); } catch { /* already closed */ }
  }
}

async function socks5Handshake(reader, writer, outbound, targetHost, targetPort) {
  const hasAuth = Boolean(outbound.username);
  let stage = 'greeting';
  const read = async (n) => {
    try {
      return await reader.readExact(n);
    } catch (err) {
      const msg = err && err.message ? err.message : String(err);
      if (/socket closed|socket read timeout/.test(msg)) {
        throw new Error(
          `socks5: server closed connection during ${stage} ` +
          '(wrong type? http-proxy vs socks5, or bad credentials)');
      }
      throw err;
    }
  };
  await writer.write(buildSocks5Greeting(hasAuth));
  const greeting = await read(2);
  if (greeting[0] === 0x48) { // 'H' of "HTTP/1.1 ..."
    throw new Error(
      'socks5: server replied with HTTP — this looks like an HTTP ' +
      'proxy, not SOCKS5 (change the outbound type)');
  }
  if (greeting[0] !== 0x05) throw new Error('socks5: bad version in greeting reply');
  if (greeting[1] === 0xff) throw new Error('socks5: no acceptable auth method');
  if (greeting[1] === 0x02) {
    if (!hasAuth) throw new Error('socks5: server demands auth, none configured');
    stage = 'auth';
    await writer.write(buildSocks5Auth(outbound.username, outbound.password || ''));
    const auth = await read(2);
    if (auth[1] !== 0x00) throw new Error('socks5: username/password rejected');
  } else if (greeting[1] !== 0x00) {
    throw new Error(`socks5: unsupported auth method ${greeting[1]}`);
  }
  stage = 'connect';
  await writer.write(buildSocks5Connect(targetHost, targetPort));
  // Reply: VER REP RSV ATYP BND.ADDR BND.PORT — address length varies.
  const head = await read(4);
  if (head[0] !== 0x05) throw new Error('socks5: bad version in connect reply');
  if (head[1] !== 0x00) throw new Error(`socks5: connect failed, REP=${head[1]}`);
  const atyp = head[3];
  if (atyp === 0x01) await read(4 + 2);
  else if (atyp === 0x03) {
    const len = (await read(1))[0];
    await read(len + 2);
  } else if (atyp === 0x04) await read(16 + 2);
  else throw new Error(`socks5: unknown ATYP ${atyp} in reply`);
}

async function httpConnectHandshake(reader, writer, outbound, targetHost, targetPort) {
  const authority = `${targetHost}:${targetPort}`;
  let req = `CONNECT ${authority} HTTP/1.1\r\nHost: ${authority}\r\n`;
  const proxyAuth = proxyAuthValue(outbound);
  if (proxyAuth) req += `Proxy-Authorization: ${proxyAuth}\r\n`;
  req += 'Proxy-Connection: keep-alive\r\n\r\n';
  await writer.write(new TextEncoder().encode(req));
  const head = await reader.readUntilHeaderEnd();
  const statusLine = new TextDecoder().decode(head).split('\r\n')[0];
  const status = Number((statusLine.match(/^HTTP\/\d\.\d\s+(\d{3})/) || [])[1]);
  if (status !== 200) {
    throw new Error(`http-proxy: CONNECT failed (${statusLine.trim()})`);
  }
  // Bytes buffered past the CONNECT headers stay in the SocketReader and
  // are consumed by the JS TLS client as the start of the TLS stream.
}

// ── Manual HTTP/1.1 client (shared by socket + vless paths) ─────────────────

/**
 * Build request bytes. absoluteUri=true for http-proxy http targets.
 * proxyAuth (optional) is a full "Basic ..." value sent as
 * Proxy-Authorization — required on absolute-URI requests too, not
 * just CONNECT, or authenticated proxies answer 407.
 */
function buildHttpRequest(norm, absoluteUri, proxyAuth) {
  const { url, method, headers, bodyBytes } = norm;
  const target = absoluteUri
    ? url.toString()
    : (url.pathname || '/') + url.search;
  const lines = [`${method} ${target} HTTP/1.1`];
  lines.push(`Host: ${url.host}`);
  if (proxyAuth) lines.push(`Proxy-Authorization: ${proxyAuth}`);
  let hasAcceptEncoding = false;
  for (const [name, value] of Object.entries(headers)) {
    const lower = name.toLowerCase();
    if (lower === 'host' || lower === 'content-length' || lower === 'connection') continue;
    if (proxyAuth && lower === 'proxy-authorization') continue;
    if (lower === 'accept-encoding') hasAcceptEncoding = true;
    lines.push(`${name}: ${value}`);
  }
  // gzip passes through untouched in the envelope; the client decodes.
  // (Brotli is not offered: the client/MITM layer may not decode it.)
  if (!hasAcceptEncoding) lines.push('Accept-Encoding: gzip');
  if (bodyBytes) lines.push(`Content-Length: ${bodyBytes.length}`);
  lines.push('Connection: close');
  const head = new TextEncoder().encode(lines.join('\r\n') + '\r\n\r\n');
  if (!bodyBytes) return head;
  const out = new Uint8Array(head.length + bodyBytes.length);
  out.set(head, 0);
  out.set(bodyBytes, head.length);
  return out;
}

/** Read a full HTTP response from a SocketReader. */
async function readHttpResponse(reader, method) {
  const headBytes = await reader.readUntilHeaderEnd();
  const head = parseHttpHead(headBytes);
  let body;
  if (method === 'HEAD' || head.status === 204 || head.status === 304 ||
      (head.status >= 100 && head.status < 200)) {
    body = new Uint8Array(0);
  } else if (/chunked/i.test(head.headers['transfer-encoding'] || '')) {
    body = await readChunkedBody(reader);
  } else if (head.headers['content-length'] !== undefined) {
    const len = Number(head.headers['content-length']);
    if (!Number.isFinite(len) || len < 0 || len > MAX_RESPONSE_BYTES) {
      throw new Error(`bad content-length: ${head.headers['content-length']}`);
    }
    body = await reader.readExact(len);
  } else {
    body = await reader.readToEnd(MAX_RESPONSE_BYTES);
  }
  // The envelope carries the raw body; hop headers are meaningless to the
  // client and content-length would be wrong after base64 anyway.
  const headers = { ...head.headers };
  delete headers['transfer-encoding'];
  delete headers['connection'];
  return { status: head.status, headers, bodyBytes: body };
}

async function readChunkedBody(reader) {
  const chunks = [];
  let total = 0;
  for (;;) {
    const line = await reader.readLine();
    const size = parseInt(line.split(';')[0].trim(), 16);
    if (!Number.isFinite(size) || size < 0) {
      throw new Error(`bad chunk size line: ${line}`);
    }
    if (size === 0) {
      // Trailers end with an empty line.
      let trailer;
      do { trailer = await reader.readLine(); } while (trailer !== '');
      break;
    }
    total += size;
    if (total > MAX_RESPONSE_BYTES) throw new Error('response too large');
    chunks.push(await reader.readExact(size));
    const crlf = await reader.readExact(2);
    if (crlf[0] !== 0x0d || crlf[1] !== 0x0a) throw new Error('bad chunk terminator');
  }
  return concatBytes(chunks);
}

/** Parse status line + headers from raw head bytes (incl. final CRLFCRLF). */
function parseHttpHead(headBytes) {
  const text = new TextDecoder().decode(headBytes);
  const lines = text.split('\r\n');
  const m = lines[0].match(/^HTTP\/\d\.\d\s+(\d{3})/);
  if (!m) throw new Error(`bad HTTP status line: ${lines[0]}`);
  const headers = {};
  for (let i = 1; i < lines.length; i++) {
    const idx = lines[i].indexOf(':');
    if (idx <= 0) continue;
    const name = lines[i].slice(0, idx).trim().toLowerCase();
    const value = lines[i].slice(idx + 1).trim();
    // Fold repeats with \n (matters for set-cookie).
    headers[name] = headers[name] !== undefined
      ? headers[name] + '\n' + value : value;
  }
  return { status: Number(m[1]), headers };
}

/** Pure one-shot parser (used by tests; socket path streams instead). */
function parseHttpResponse(bytes) {
  const headEnd = indexOfHeaderEnd(bytes);
  if (headEnd === -1) throw new Error('incomplete HTTP headers');
  const head = parseHttpHead(bytes.slice(0, headEnd + 4));
  let rest = bytes.slice(headEnd + 4);
  let body;
  if (/chunked/i.test(head.headers['transfer-encoding'] || '')) {
    body = decodeChunked(rest);
  } else if (head.headers['content-length'] !== undefined) {
    body = rest.slice(0, Number(head.headers['content-length']));
  } else {
    body = rest;
  }
  return { status: head.status, headers: head.headers, bodyBytes: body };
}

function decodeChunked(bytes) {
  const chunks = [];
  let pos = 0;
  for (;;) {
    const lineEnd = indexOfCrlf(bytes, pos);
    if (lineEnd === -1) throw new Error('incomplete chunk size');
    const size = parseInt(
      new TextDecoder().decode(bytes.slice(pos, lineEnd)).split(';')[0].trim(), 16);
    if (!Number.isFinite(size)) throw new Error('bad chunk size');
    pos = lineEnd + 2;
    if (size === 0) break;
    chunks.push(bytes.slice(pos, pos + size));
    pos += size + 2; // chunk + CRLF
  }
  return concatBytes(chunks);
}

/** Follow redirects for the manual-HTTP paths (direct uses fetch's). */
async function maybeRedirect(resp, norm, outbound, ctx, depth, retry) {
  const isRedirect = [301, 302, 303, 307, 308].includes(resp.status);
  const location = resp.headers['location'];
  if (!norm.follow || !isRedirect || !location) {
    return envelope(resp.status, resp.headers, resp.bodyBytes);
  }
  if (depth >= MAX_REDIRECTS) return { e: 'too many redirects' };
  let nextUrl;
  try {
    nextUrl = new URL(location, norm.url);
  } catch {
    return envelope(resp.status, resp.headers, resp.bodyBytes);
  }
  if (nextUrl.hostname.toLowerCase() === ctx.selfHost ||
      BLOCKED_HOSTS.has(nextUrl.hostname.toLowerCase())) {
    return { e: 'loop guard: redirect to blocked/self host' };
  }
  const next = { ...norm, url: nextUrl };
  if (resp.status === 303 ||
      ((resp.status === 301 || resp.status === 302) && norm.method === 'POST')) {
    next.method = 'GET';
    next.bodyBytes = null;
    delete next.headers['Content-Type'];
    delete next.headers['content-type'];
  }
  return retry(next);
}

/** Buffered reader over a socket readable stream, with timeout. */
class SocketReader extends BufferedByteReader {
  constructor(readable) {
    const reader = readable.getReader();
    super(async () => {
      let timer;
      const timeout = new Promise((_, reject) => {
        timer = setTimeout(
          () => reject(new Error('socket read timeout')), SOCKET_TIMEOUT_MS);
      });
      try {
        const { value, done } = await Promise.race([reader.read(), timeout]);
        return done ? null : value;
      } finally {
        clearTimeout(timer);
      }
    });
  }
}

// ── vless-ws ─────────────────────────────────────────────────────────────────
//
// VLESS over WebSocket to the configured server, then HTTP to the target
// inside that TCP stream; https targets run the JS TLS 1.3 client inside
// the stream (SNI = target).

/** True for IPv4/IPv6 literal hostnames (URL.hostname strips []). */
function isIpLiteral(host) {
  return /^\d{1,3}(\.\d{1,3}){3}$/.test(host) || host.includes(':');
}

/**
 * URL the Worker actually fetches for a vless-ws outbound.
 * Xray dials the link address (often a CDN anycast IP) with TLS
 * SNI + WS Host = host param, but fetch() cannot set SNI apart
 * from the URL host — fetching wss://<IP>/... sends SNI=<IP> and
 * edges like Vercel cannot route it. So when the stored URL host
 * is an IP literal and outbound.host is a domain, rewrite the
 * fetch hostname to that domain (correct SNI + Host). Returns
 * {url, rewrittenFrom} — rewrittenFrom is the original IP or null.
 */
function vlessFetchUrl(outbound) {
  const url = new URL(outbound.url);
  if (url.protocol === 'wss:') url.protocol = 'https:';
  else if (url.protocol === 'ws:') url.protocol = 'http:';
  const host = typeof outbound.host === 'string' ? outbound.host.trim() : '';
  let rewrittenFrom = null;
  if (isIpLiteral(url.hostname) && host && !isIpLiteral(host) &&
      /^[a-z0-9.-]+$/i.test(host)) {
    rewrittenFrom = url.hostname.replace(/^\[|\]$/g, '');
    url.hostname = host;
  }
  return { url, rewrittenFrom };
}

function bytesPreview(bytes) {
  const hex = [...bytes].map((b) => b.toString(16).padStart(2, '0')).join('');
  const ascii = [...bytes]
    .map((b) => (b >= 0x20 && b < 0x7f ? String.fromCharCode(b) : '.'))
    .join('');
  return `first bytes hex=${hex} ascii="${ascii}"`;
}

async function viaVlessWs(norm, outbound, ctx, redirectDepth) {
  const isHttps = norm.url.protocol === 'https:';
  const targetPort = Number(norm.url.port) || (isHttps ? 443 : 80);

  const { url: wsUrl, rewrittenFrom } = vlessFetchUrl(outbound);
  if (wsUrl.hostname.toLowerCase() === ctx.selfHost) {
    return { e: 'loop guard: vless server is this worker' };
  }

  const headers = { Upgrade: 'websocket' };
  if (outbound.host) headers.Host = outbound.host;
  const resp = await fetch(wsUrl.toString(), {
    headers,
    signal: (typeof AbortSignal !== 'undefined' &&
      AbortSignal.timeout)
      ? AbortSignal.timeout(FETCH_TIMEOUT_MS) : undefined,
  });
  const ws = resp.webSocket;
  if (!ws) {
    return { e: `vless-ws: server did not upgrade (HTTP ${resp.status})` +
      (rewrittenFrom
        ? ` [dialed ${wsUrl.hostname} for SNI instead of link IP ${rewrittenFrom}]`
        : '') };
  }
  ws.accept();

  const stream = new WsByteStream(ws);
  // VLESS response header (version + addons) precedes target bytes; it
  // arrives with the first response data, so skip it lazily on first read.
  let respHeaderSkipped = false;
  let stage = 'vless response header';
  const skipRespHeader = async () => {
    respHeaderSkipped = true;
    const head = await stream.readExact(2);
    if (head[0] !== 0) {
      throw new Error('vless-ws: bad response version ' +
        `${head[0]} (server not speaking VLESS / rejected) ` +
        bytesPreview(stream.firstBytes));
    }
    if (head[1] > 0) await stream.readExact(head[1]);
    stage = 'target response';
  };
  const transport = {
    async readExact(n) {
      if (!respHeaderSkipped) await skipRespHeader();
      return stream.readExact(n);
    },
    write: (bytes) => stream.write(bytes),
  };

  try {
    const header = buildVlessHeader(outbound.uuid, norm.url.hostname, targetPort);
    const request = buildHttpRequest(norm, false);
    let reader = stream;
    if (isHttps) {
      // JS TLS 1.3 inside the VLESS stream, SNI = target.
      stream.write(header);
      const tls = await tlsConnect(transport, norm.url.hostname,
        { tlsVerify: outbound.tlsVerify });
      await tls.write(request);
      reader = tls;
    } else {
      // Header as its OWN WS message, payload in the next: Xray accepts
      // header+payload coalesced, but several JS VLESS-WS servers parse
      // only the first message as the header and drop/misread the rest.
      stream.write(header);
      stream.write(request);
      await skipRespHeader();
    }
    const httpResp = await readHttpResponse(reader, norm.method);
    return await maybeRedirect(httpResp, norm, outbound, ctx, redirectDepth,
      (next) => viaVlessWs(next, outbound, ctx, redirectDepth + 1));
  } catch (err) {
    const msg = err && err.message ? err.message : String(err);
    if (/^tls-js:/.test(msg)) throw err;
    if (/socket closed|socket read timeout/.test(msg)) {
      const closeInfo = stream.closeCode !== null
        ? `, ws closed code=${stream.closeCode}` +
          (stream.closeReason ? ` (${stream.closeReason})` : '')
        : /timeout/.test(msg) ? ', timed out waiting for response' : '';
      return {
        e: `vless-ws: empty response from server at ${stage} ` +
           `(${stream.totalRead} bytes, ` +
           `${bytesPreview(stream.firstBytes)}` +
           `${closeInfo}, upgrade HTTP ${resp.status}) — check ` +
           'uuid/path/host of the outbound' +
           (rewrittenFrom
             ? ` [dialed ${wsUrl.hostname} for SNI instead of link IP ${rewrittenFrom}]`
             : ''),
      };
    }
    throw err;
  } finally {
    stream.close();
  }
}

/** Length of the VLESS response header in buf, or -1 if not yet complete. */
function vlessResponseHeaderLength(buf) {
  if (buf.length < 2) return -1;
  const total = 2 + buf[1];
  return buf.length >= total ? total : -1;
}

function chunkedComplete(bytes) {
  try {
    decodeChunked(bytes);
    return true;
  } catch {
    return false;
  }
}

/**
 * Collect WS messages until isComplete, close, or timeout.
 * Resolves {bytes, closeCode, closeReason, timedOut} so callers can
 * report WHY the stream ended (e.g. server rejecting the uuid usually
 * closes immediately with no bytes).
 */
function collectWsBytes(ws, isComplete) {
  return new Promise((resolve, reject) => {
    const chunks = [];
    let total = 0;
    let closeCode = null;
    let closeReason = '';
    let timedOut = false;
    const timer = setTimeout(() => { timedOut = true; finish(); },
      SOCKET_TIMEOUT_MS);
    function finish() {
      clearTimeout(timer);
      resolve({ bytes: concatBytes(chunks), closeCode, closeReason, timedOut });
    }
    ws.addEventListener('message', (event) => {
      const data = event.data instanceof ArrayBuffer
        ? new Uint8Array(event.data)
        : new TextEncoder().encode(String(event.data));
      chunks.push(data);
      total += data.length;
      if (total > MAX_RESPONSE_BYTES + 1024 * 1024) {
        clearTimeout(timer);
        reject(new Error('response too large'));
        return;
      }
      if (isComplete(concatBytes(chunks))) finish();
    });
    ws.addEventListener('close', (event) => {
      if (event && typeof event.code === 'number') closeCode = event.code;
      if (event && event.reason) closeReason = String(event.reason);
      finish();
    });
    ws.addEventListener('error', () => {
      clearTimeout(timer);
      reject(new Error('vless-ws: websocket error'));
    });
  });
}

/**
 * VLESS request header (TCP):
 *   [0] version=0, [1..16] uuid, [17] addons length=0,
 *   [18] command=1 (TCP), [19..20] port BE,
 *   [21] addr type (1=IPv4, 2=domain, 3=IPv6), then address.
 */
function buildVlessHeader(uuid, targetHost, targetPort) {
  const uuidBytes = uuidToBytes(uuid);
  const addr = encodeVlessAddress(targetHost); // {type, bytes}
  const out = new Uint8Array(1 + 16 + 1 + 1 + 2 + 1 + addr.bytes.length);
  let p = 0;
  out[p++] = 0x00;
  out.set(uuidBytes, p); p += 16;
  out[p++] = 0x00; // addons length
  out[p++] = 0x01; // command: TCP
  out[p++] = (targetPort >> 8) & 0xff;
  out[p++] = targetPort & 0xff;
  out[p++] = addr.type;
  out.set(addr.bytes, p);
  return out;
}

/**
 * Address encoding differs per protocol — do NOT share the type byte:
 *   VLESS:  1=IPv4, 2=domain, 3=IPv6
 *   SOCKS5: 1=IPv4, 3=domain, 4=IPv6   (ATYP, RFC 1928)
 * Reusing VLESS types for SOCKS sent ATYP=2 for domain targets,
 * which servers reject by closing during CONNECT.
 */
function encodeAddressWith(host, domainType, ipv6Type) {
  const v4 = host.match(/^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/);
  if (v4 && v4.slice(1).every((n) => Number(n) <= 255)) {
    return { type: 0x01, bytes: new Uint8Array(v4.slice(1).map(Number)) };
  }
  if (host.includes(':')) {
    return { type: ipv6Type, bytes: ipv6ToBytes(host) };
  }
  const name = new TextEncoder().encode(host);
  if (name.length > 255) throw new Error('target hostname too long');
  const bytes = new Uint8Array(1 + name.length);
  bytes[0] = name.length;
  bytes.set(name, 1);
  return { type: domainType, bytes };
}

function encodeVlessAddress(host) {
  return encodeAddressWith(host, 0x02, 0x03);
}

function encodeSocksAddress(host) {
  return encodeAddressWith(host, 0x03, 0x04);
}

/** Back-compat alias: VLESS encoding. */
function encodeAddress(host) {
  return encodeVlessAddress(host);
}

function ipv6ToBytes(host) {
  let h = host.replace(/^\[|\]$/g, '');
  const halves = h.split('::');
  let groups;
  if (halves.length === 2) {
    const left = halves[0] ? halves[0].split(':') : [];
    const right = halves[1] ? halves[1].split(':') : [];
    const missing = 8 - left.length - right.length;
    groups = [...left, ...Array(missing).fill('0'), ...right];
  } else {
    groups = h.split(':');
  }
  if (groups.length !== 8) throw new Error(`bad IPv6 address: ${host}`);
  const out = new Uint8Array(16);
  groups.forEach((g, i) => {
    const v = parseInt(g || '0', 16);
    out[i * 2] = (v >> 8) & 0xff;
    out[i * 2 + 1] = v & 0xff;
  });
  return out;
}

function isValidUuid(uuid) {
  return /^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$/
    .test(uuid);
}

function uuidToBytes(uuid) {
  if (!isValidUuid(uuid)) throw new Error(`invalid uuid: ${uuid}`);
  const hex = uuid.replace(/-/g, '');
  const out = new Uint8Array(16);
  for (let i = 0; i < 16; i++) out[i] = parseInt(hex.substr(i * 2, 2), 16);
  return out;
}

// ── SOCKS5 byte builders (pure, unit-tested) ─────────────────────────────────

function buildSocks5Greeting(hasAuth) {
  return hasAuth
    ? new Uint8Array([0x05, 0x02, 0x00, 0x02]) // no-auth + user/pass
    : new Uint8Array([0x05, 0x01, 0x00]);
}

function buildSocks5Auth(username, password) {
  const u = new TextEncoder().encode(username);
  const p = new TextEncoder().encode(password);
  if (u.length > 255 || p.length > 255) throw new Error('socks5 credentials too long');
  const out = new Uint8Array(1 + 1 + u.length + 1 + p.length);
  let i = 0;
  out[i++] = 0x01; // auth subnegotiation version
  out[i++] = u.length;
  out.set(u, i); i += u.length;
  out[i++] = p.length;
  out.set(p, i);
  return out;
}

function buildSocks5Connect(targetHost, targetPort) {
  const addr = encodeSocksAddress(targetHost); // SOCKS ATYP 1/3/4
  const out = new Uint8Array(3 + 1 + addr.bytes.length + 2);
  out[0] = 0x05; // VER
  out[1] = 0x01; // CMD = CONNECT
  out[2] = 0x00; // RSV
  out[3] = addr.type;
  out.set(addr.bytes, 4);
  out[out.length - 2] = (targetPort >> 8) & 0xff;
  out[out.length - 1] = targetPort & 0xff;
  return out;
}

// ── Small helpers ────────────────────────────────────────────────────────────

function keyMatches(given, expected) {
  if (typeof given !== 'string' || given.length !== expected.length) return false;
  let diff = 0;
  for (let i = 0; i < expected.length; i++) {
    diff |= given.charCodeAt(i) ^ expected.charCodeAt(i);
  }
  return diff === 0;
}

function jsonResponse(obj, status = 200) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

function bytesToBase64(bytes) {
  let binary = '';
  const CHUNK = 0x8000;
  for (let i = 0; i < bytes.length; i += CHUNK) {
    binary += String.fromCharCode.apply(null, bytes.subarray(i, i + CHUNK));
  }
  return btoa(binary);
}

function base64ToBytes(b64) {
  const binary = atob(b64);
  const out = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) out[i] = binary.charCodeAt(i);
  return out;
}

function concatBytes(chunks) {
  const total = chunks.reduce((n, c) => n + c.length, 0);
  const out = new Uint8Array(total);
  let p = 0;
  for (const c of chunks) { out.set(c, p); p += c.length; }
  return out;
}

function indexOfHeaderEnd(bytes) {
  for (let i = 0; i + 3 < bytes.length; i++) {
    if (bytes[i] === 0x0d && bytes[i + 1] === 0x0a &&
        bytes[i + 2] === 0x0d && bytes[i + 3] === 0x0a) return i;
  }
  return -1;
}

function indexOfCrlf(bytes, from) {
  for (let i = from; i + 1 < bytes.length; i++) {
    if (bytes[i] === 0x0d && bytes[i + 1] === 0x0a) return i;
  }
  return -1;
}

// Test hook: inert in the Worker (no CommonJS `module` there), lets the
// node test harness import the pure helpers without a build step. Safe to
// leave in when paste-deploying.
if (typeof module !== 'undefined' && module.exports) {
  module.exports = {
    buildVlessHeader, buildSocks5Greeting, buildSocks5Auth,
    buildSocks5Connect, buildHttpRequest, parseHttpResponse, parseHttpHead,
    proxyAuthValue, collectWsBytes,
    decodeChunked, bytesToBase64, base64ToBytes, uuidToBytes, isValidUuid,
    encodeAddress, encodeVlessAddress, encodeSocksAddress, vlessFetchUrl,
    resolveOutbound, normalizeItem, vlessResponseHeaderLength,
    loadOutbounds, loadOutboundsWithSources, readKvOutbounds,
    clearOutboundsCache, validateOutboundDef, maskOutbound, maskSecret,
    handleApiRequest, dispatchOp, isAdmin, adminKeyFor, handleRequest,
    processOne, processTunnel, validateTunnelItem, TunnelSession,
    viaSocketProxy, viaVlessWs,
    _tls: {
      tlsConnect, buildClientHello, hkdfExpandLabel, hkdfExtract,
      tlsTrafficKeys, tlsRecordEncrypt, tlsRecordDecrypt,
      parseCertificate, sanMatches, TLS13_SUITES, TLS12_SUITES,
      tls12Prf, tls12RecordEncrypt, tls12RecordDecrypt,
    },
  };
}
