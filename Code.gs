/**
 * G-net — Google Apps Script thin relay (phase 1)
 * =================================================
 *
 * Architecture:
 *   G-net client --(TLS, SNI = www.google.com, Host = script.google.com)-->
 *   this Apps Script --(UrlFetchApp)--> Cloudflare Worker --> internet
 *                                                    \-> direct / HTTP proxy /
 *                                                        SOCKS5 / VLESS-WS outbound
 *
 * This script is intentionally THIN: it authenticates, scrubs headers and
 * forwards the JSON envelope to the Worker. All outbound logic lives in the
 * Worker (worker.js), so proxy/VLESS credentials never pass through Google.
 *
 * Inspired by the MasterHttpRelayVPN / mhrv-rs Apps Script relay pattern
 * (masterking32's original idea; therealaleph/MasterHttpRelayVPN-RUST, MIT).
 * Written fresh for G-net; no upstream code copied.
 *
 * SETUP:
 *   1. Deploy worker.js on Cloudflare first, note its URL.
 *   2. Set AUTH_KEY below to a long random secret (same value in worker.js
 *      and in the client). Set WORKER_URL to your Worker URL.
 *   3. Deploy this script as a Web App: Execute as "Me", access "Anyone".
 *   4. Put the Deployment ID + AUTH_KEY into the G-net client.
 *
 * DIRECT ITEMS: an item with d:1 is fetched by this script directly
 * ("Apps Script direct" outbound), bypassing the Worker even when
 * WORKER_URL is set. SCRIPT-ONLY MODE (no Worker): leave WORKER_URL empty (or as the
 * CHANGE_ME placeholder) and this script fetches targets directly with
 * UrlFetchApp. Egress is Google's datacenter IPs, there is NO outbound
 * selection (o is ignored — no proxy/VLESS), outbound management ops
 * return an error, some sites block datacenter IPs, and Apps Script
 * UrlFetch quotas apply. Everything else (envelope, auth, decoy) is
 * identical, so the app needs no change.
 *
 * PROTOCOL (Apps Script doPost cannot read HTTP headers, so everything —
 * including outbound selection — travels inside the JSON body):
 *   Single: { k, u, m, h, b, ct, r, o }
 *   Batch:  { k, q: [ {u,m,h,b,ct,r,o}, ... ] }
 *     k  = AUTH_KEY
 *     u  = target URL (http/https)
 *     m  = HTTP method (default GET)
 *     h  = request headers object
 *     b  = request body, base64 (optional)
 *     ct = content type (optional, applied if h has none)
 *     r  = follow redirects (default true)
 *     o  = outbound id string defined in the Worker (default "direct"),
 *          or an inline outbound object (personal use only — see worker.js;
 *          inline credentials DO pass through Google, prefer ids)
 *   Response single: { s, h, b }  (status, headers, base64 body)
 *                    { e }        (error message)
 *   Response batch:  { q: [ <single response>, ... ] }  (same order)
 *
 * TUNNEL ITEMS (v0.6.0, raw TCP via the Worker's Durable Object):
 *   { t: { op:"open",  sid, host, port } }
 *   { t: { op:"write", sid, data:"<base64, <=256 KiB>" } }
 *   { t: { op:"read",  sid, wait:<ms, default 15000, cap 20000> } }
 *   { t: { op:"close", sid } }
 *   -> { t: { op, sid, ok:true, ... } }  (read adds data/closed,
 *      write adds written, open echoes host/port, close closed:true)
 *   -> { e } on failure. sid is client-generated (8-64 chars
 *   [A-Za-z0-9._-]), one live TCP connection per sid. Tunnel items
 *   REQUIRE the Worker (script-only mode and d:1 cannot tunnel; they
 *   get a per-item error) and are forwarded like normal items.
 *   ⚠ QUOTA / BATCHING: a read long-poll holds this script execution
 *   AND one UrlFetchApp call open for up to `wait` ms, and items in a
 *   batch chunk are processed SEQUENTIALLY by the Worker — a 15 s read
 *   in a chunk delays every chunk-mate behind it by up to 15 s. Send
 *   long-wait reads in their own batch (ideally one read per sid per
 *   request, parallel requests per connection), never mixed with HTTP
 *   items. Each poll still costs 1 UrlFetchApp call (~20k/day/account
 *   free) + 1 Worker request + 1 DO request, so an always-on tunnel
 *   polling every ~15 s burns ~5,760 UrlFetch calls/day per Google
 *   account even when idle. Apps Script executions also cap at 6 min.
 *
 * MANAGEMENT OPS (outbounds stored in the Worker's KV; the app's
 * "send proxies to CF" section uses these when workers.dev is filtered
 * and the direct Worker API is unreachable):
 *   { k, op, admin, data }
 *     op    = "outbounds.list" | "outbounds.upsert" |
 *             "outbounds.delete" | "outbounds.test"
 *     admin = Worker ADMIN_KEY (or AUTH_KEY if no ADMIN_KEY is set)
 *     data  = op payload, forwarded to the Worker UNTOUCHED
 *   Forwarded as POST {op, admin, data} to WORKER_URL + "api/relay-op";
 *   the Worker's JSON response is returned as-is.
 *   ⚠ In this path the admin key AND any proxy credentials in `data`
 *   transit Google. Prefer the direct Worker API (x-admin-key header)
 *   when reachable, and set a separate ADMIN_KEY on the Worker that is
 *   distinct from AUTH_KEY.
 */

// ── Configuration ────────────────────────────────────────────────────────────
// Fail-closed placeholder: until AUTH_KEY is replaced, every request gets
// the decoy page and nothing is forwarded. WORKER_URL may stay empty /
// CHANGE_ME for script-only mode (see header).
var AUTH_KEY = 'CHANGE_ME_TO_A_LONG_RANDOM_SECRET';
var WORKER_URL = 'https://CHANGE_ME.workers.dev/';

var MAX_BATCH_ITEMS = 200;   // hard cap per client request
var WORKER_CHUNK = 40;       // items per UrlFetchApp call to the Worker
var MAX_ITEM_BYTES = 10 * 1024 * 1024; // rough per-item envelope cap

// Headers that must never be forwarded: hop-by-hop, identity-revealing, or
// ones UrlFetchApp / the Worker set themselves.
var SCRUB_HEADERS = {
  'host': true, 'content-length': true, 'connection': true,
  'proxy-connection': true, 'keep-alive': true, 'te': true,
  'trailer': true, 'transfer-encoding': true, 'upgrade': true,
  'x-forwarded-for': true, 'x-forwarded-host': true, 'x-forwarded-proto': true,
  'x-real-ip': true, 'forwarded': true, 'via': true,
  'cf-connecting-ip': true, 'cf-ipcountry': true, 'cf-ray': true,
  'cf-visitor': true, 'true-client-ip': true, 'fastly-client-ip': true,
  'x-client-ip': true, 'x-cluster-client-ip': true
};

// ── Entry points ─────────────────────────────────────────────────────────────

function doGet() {
  return decoy_();
}

function doPost(e) {
  try {
    if (!isConfigured_()) return decoy_();
    if (!e || !e.postData || !e.postData.contents) return decoy_();

    var req = JSON.parse(e.postData.contents);
    if (!req || typeof req !== 'object') return decoy_();
    if (!keyMatches_(req.k)) return decoy_();

    if (typeof req.op === 'string' && req.op) {
      return jsonOut_(handleOp_(req));
    }
    if (Array.isArray(req.q)) {
      return jsonOut_({ q: handleBatch_(req.q) });
    }
    return jsonOut_(handleSingle_(req));
  } catch (err) {
    // Never leak internals to unauthenticated-looking traffic; a parse error
    // and a wrong key should look the same from outside.
    return decoy_();
  }
}

// ── Handling ─────────────────────────────────────────────────────────────────

/**
 * Forward a management op to the Worker's /api/relay-op. `data` is NOT
 * scrubbed or transformed (it carries outbound definitions); the Worker
 * validates it and checks `admin`. Response JSON returns as-is.
 */
function handleOp_(req) {
  if (!hasWorker_()) {
    return { e: 'outbound management needs the Worker ' +
      '(script-only mode: set WORKER_URL in Code.gs)' };
  }
  var url = WORKER_URL.replace(/\/?$/, '/') + 'api/relay-op';
  try {
    var resp = UrlFetchApp.fetch(url, {
      method: 'post',
      contentType: 'application/json',
      payload: JSON.stringify({
        op: req.op,
        admin: req.admin,
        data: (req.data && typeof req.data === 'object') ? req.data : {}
      }),
      muteHttpExceptions: true,
      followRedirects: true
    });
    var parsed = parseWorkerJson_(resp);
    if (parsed && typeof parsed === 'object' && !parsed.__parseError) return parsed;
    return { e: parsed.__parseError };
  } catch (err) {
    return { e: 'relay to worker failed: ' +
      (err && err.message ? err.message : err) };
  }
}

function handleSingle_(item) {
  var clean = sanitizeItem_(item);
  if (clean.e) return clean;
  return forwardChunk_([clean])[0];
}

function handleBatch_(items) {
  if (items.length > MAX_BATCH_ITEMS) {
    items = items.slice(0, MAX_BATCH_ITEMS);
  }
  var results = new Array(items.length);
  var pendingIdx = [];
  var pending = [];

  for (var i = 0; i < items.length; i++) {
    var clean = sanitizeItem_(items[i]);
    if (clean.e) {
      results[i] = clean; // per-item error, keep the rest of the batch alive
    } else {
      pendingIdx.push(i);
      pending.push(clean);
    }
  }

  // Forward in chunks of 40 (Apps Script execution / payload limits, and it
  // bounds how much one failed UrlFetchApp call can take down).
  for (var start = 0; start < pending.length; start += WORKER_CHUNK) {
    var chunk = pending.slice(start, start + WORKER_CHUNK);
    var chunkResults = forwardChunk_(chunk);
    for (var j = 0; j < chunk.length; j++) {
      results[pendingIdx[start + j]] =
        chunkResults[j] || { e: 'worker returned no result for item' };
    }
  }
  return results;
}

/** Forward one chunk to the Worker (or fetch directly in script-only
 *  mode); always returns an array of chunk.length. */
function forwardChunk_(chunk) {
  if (!hasWorker_()) {
    // Script-only mode: HTTP items fetch directly; tunnel items cannot
    // (Apps Script has no raw TCP) and error per item.
    return chunk.map(function (it) {
      return it.t
        ? { e: 'tunnel needs the Worker ' +
               '(script-only mode: set WORKER_URL in Code.gs)' }
        : fetchDirect_(it);
    });
  }
  // Items flagged d:1 ("Apps Script direct" outbound) are fetched by the
  // script itself even when a Worker is configured; the rest go to the
  // Worker. Mixed batches keep their order.
  if (chunk.some(function (it) { return it.d; })) {
    var directIdx = [], workerIdx = [], workerItems = [];
    chunk.forEach(function (it, i) {
      if (it.d) directIdx.push(i);
      else { workerIdx.push(i); workerItems.push(it); }
    });
    var out = new Array(chunk.length);
    directIdx.forEach(function (i) { out[i] = fetchDirect_(chunk[i]); });
    if (workerItems.length) {
      var wres = forwardChunk_(workerItems);
      workerIdx.forEach(function (idx, j) { out[idx] = wres[j]; });
    }
    return out;
  }
  try {
    var resp = UrlFetchApp.fetch(WORKER_URL, {
      method: 'post',
      contentType: 'application/json',
      payload: JSON.stringify({ k: AUTH_KEY, q: chunk }),
      muteHttpExceptions: true,
      followRedirects: true
    });
    var parsed = parseWorkerJson_(resp);
    if (parsed && Array.isArray(parsed.q) && parsed.q.length === chunk.length) {
      return parsed.q.map(normalizeResult_);
    }
    var msg = (parsed && parsed.e) ? String(parsed.e)
      : (parsed && parsed.__parseError) ? parsed.__parseError
      : 'unexpected worker response (HTTP ' + resp.getResponseCode() + ')';
    return chunk.map(function () { return { e: msg }; });
  } catch (err) {
    var m = 'relay to worker failed: ' + (err && err.message ? err.message : err);
    return chunk.map(function () { return { e: m }; });
  }
}

/** Script-only mode: fetch one sanitized item directly via UrlFetchApp.
 *  Returns the same {s,h,b} / {e} shape the Worker returns. The outbound
 *  field `o` is ignored (no proxy/VLESS without the Worker). */
function fetchDirect_(item) {
  if (item.t) {
    return { e: 'tunnel needs the Worker ' +
      '(script-only mode: set WORKER_URL in Code.gs)' };
  }
  var method = String(item.m || 'GET').toLowerCase();
  if (['get', 'post', 'put', 'patch', 'delete'].indexOf(method) === -1) {
    return { e: 'method ' + item.m +
      ' is not supported in script-only mode (needs the Worker)' };
  }
  var headers = {};
  var contentType = null;
  for (var name in item.h) {
    if (!Object.prototype.hasOwnProperty.call(item.h, name)) continue;
    if (name.toLowerCase() === 'content-type') contentType = item.h[name];
    else headers[name] = item.h[name];
  }
  var options = {
    method: method,
    headers: headers,
    muteHttpExceptions: true,
    followRedirects: item.r !== false,
    validateHttpsCertificates: true
  };
  if (contentType) options.contentType = contentType;
  if (item.b) {
    try {
      options.payload = Utilities.base64Decode(item.b);
    } catch (err) {
      return { e: 'request body is not valid base64' };
    }
  }
  try {
    var resp = UrlFetchApp.fetch(item.u, options);
    var outHeaders = {};
    var all = resp.getAllHeaders() || {};
    for (var hName in all) {
      if (!Object.prototype.hasOwnProperty.call(all, hName)) continue;
      var v = all[hName];
      outHeaders[hName] = Array.isArray(v) ? v.join(', ') : String(v);
    }
    var content = resp.getContent() || [];
    return {
      s: resp.getResponseCode(),
      h: outHeaders,
      b: content.length ? Utilities.base64Encode(content) : ''
    };
  } catch (err) {
    return { e: 'script fetch failed: ' +
      (err && err.message ? err.message : err) };
  }
}

/** Parse a Worker response; on non-JSON (e.g. Cloudflare's plain-text
 *  "error code: 1101" crash page) return {__parseError} describing the
 *  HTTP status + body snippet instead of throwing a JSON parse error. */
function parseWorkerJson_(resp) {
  var text = resp.getContentText() || '';
  try {
    return JSON.parse(text);
  } catch (err) {
    var snippet = text.replace(/\s+/g, ' ').slice(0, 120);
    return { __parseError: 'worker returned HTTP ' + resp.getResponseCode() +
      ' (not JSON): ' + snippet +
      ' — if this is "error code: 1101" the Worker crashed; ' +
      'check Cloudflare dashboard > Worker > Logs' };
  }
}

function normalizeResult_(r) {
  if (!r || typeof r !== 'object') return { e: 'empty worker result' };
  if (r.e) return { e: String(r.e) };
  // Tunnel result {t:{op,sid,ok,...}} passes through untouched.
  if (r.t && typeof r.t === 'object') return { t: r.t };
  return {
    s: typeof r.s === 'number' ? r.s : 502,
    h: (r.h && typeof r.h === 'object') ? r.h : {},
    b: typeof r.b === 'string' ? r.b : ''
  };
}

/** Validate + scrub one request item. Returns the clean item or {e}. */
function sanitizeItem_(item) {
  if (!item || typeof item !== 'object') return { e: 'item is not an object' };
  // Tunnel item: pass a cleaned `t` through (the Worker validates
  // authoritatively). u/o/d are dropped — tunnel is raw TCP via the
  // Worker's Durable Object, never script-direct, no outbound in 2.0.
  if (item.t !== undefined) {
    var t = item.t;
    if (!t || typeof t !== 'object' ||
        ['open', 'write', 'read', 'close'].indexOf(t.op) === -1 ||
        typeof t.sid !== 'string' || !t.sid) {
      return { e: 'tunnel: item.t must be {op:"open|write|read|close", sid, ...}' };
    }
    if (typeof t.data === 'string' && t.data.length > MAX_ITEM_BYTES) {
      return { e: 'item body too large' };
    }
    var cleanT = { op: t.op, sid: t.sid };
    if (t.op === 'open') { cleanT.host = t.host; cleanT.port = t.port; }
    if (t.op === 'write') cleanT.data = t.data;
    if (t.op === 'read' && t.wait !== undefined) cleanT.wait = t.wait;
    return { t: cleanT };
  }
  if (typeof item.u !== 'string' || !/^https?:\/\//i.test(item.u)) {
    return { e: 'item.u must be an http(s) URL' };
  }
  if (item.b && typeof item.b === 'string' && item.b.length > MAX_ITEM_BYTES) {
    return { e: 'item body too large' };
  }

  var headers = {};
  if (item.h && typeof item.h === 'object') {
    for (var name in item.h) {
      if (!Object.prototype.hasOwnProperty.call(item.h, name)) continue;
      if (SCRUB_HEADERS[name.toLowerCase()]) continue;
      headers[name] = String(item.h[name]);
    }
  }
  if (item.ct && !hasHeader_(headers, 'content-type')) {
    headers['Content-Type'] = String(item.ct);
  }

  var clean = {
    u: item.u,
    m: (typeof item.m === 'string' && item.m) ? item.m.toUpperCase() : 'GET',
    h: headers,
    r: item.r !== false
  };
  if (typeof item.b === 'string' && item.b) clean.b = item.b;
  // Outbound selection passes through untouched: an id string resolved by
  // the Worker, or an inline object (see the warning in worker.js).
  if (item.d === 1 || item.d === true) clean.d = 1;
  if (typeof item.o === 'string' && item.o) clean.o = item.o;
  else if (item.o && typeof item.o === 'object') clean.o = item.o;
  return clean;
}

function hasHeader_(headers, lowerName) {
  for (var name in headers) {
    if (name.toLowerCase() === lowerName) return true;
  }
  return false;
}

// ── Auth / decoy / output ────────────────────────────────────────────────────

function hasWorker_() {
  return typeof WORKER_URL === 'string' &&
    WORKER_URL.trim() !== '' &&
    WORKER_URL.indexOf('CHANGE_ME') === -1;
}

function isConfigured_() {
  // AUTH_KEY must be set; WORKER_URL is optional (script-only mode).
  return typeof AUTH_KEY === 'string' &&
    AUTH_KEY.indexOf('CHANGE_ME') !== 0;
}

/** Length-checked compare; Apps Script has no timingSafeEqual, this at
 *  least avoids early-exit on the first differing character. */
function keyMatches_(given) {
  if (typeof given !== 'string' || given.length !== AUTH_KEY.length) return false;
  var diff = 0;
  for (var i = 0; i < AUTH_KEY.length; i++) {
    diff |= given.charCodeAt(i) ^ AUTH_KEY.charCodeAt(i);
  }
  return diff === 0;
}

/** Innocuous page for GETs, bad auth and unconfigured deployments, so the
 *  endpoint doesn't advertise itself to scanners. */
function decoy_() {
  return HtmlService.createHtmlOutput(
    '<!DOCTYPE html><html><head><title>Welcome</title></head>' +
    '<body style="font-family:sans-serif;margin:40px;color:#333">' +
    '<h1>Welcome</h1><p>This page is under construction.</p>' +
    '</body></html>'
  );
}

function jsonOut_(obj) {
  return ContentService
    .createTextOutput(JSON.stringify(obj))
    .setMimeType(ContentService.MimeType.JSON);
}
