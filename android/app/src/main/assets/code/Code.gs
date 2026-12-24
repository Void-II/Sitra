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
 *
 * MAIL (Gmail, v0.16.0 — Utilities -> Email):
 *   { k, mail: "<op>", ...params }  ->  { ok:true, result } | { e }
 *   Ops: labels | list | thread | send | reply | forward |
 *        markRead | markUnread | archive | trash | star | unstar |
 *        attachment | drafts | draftCreate | draftSend | draftDelete
 *   This script runs as YOU ("Execute as: Me"), so GmailApp reads and
 *   sends mail for the Google account that deployed it — one script
 *   deployment per Gmail account. Anyone holding AUTH_KEY + the
 *   deployment URL has full read/send access to that mailbox: keep
 *   AUTH_KEY long and private, exactly like the relay key.
 *   SETUP for mail (ORDER MATTERS — adding GmailApp changes the
 *   script's OAuth scopes, and until you re-authorize, Google
 *   answers EVERY web-app call with HTTP 403, relay included):
 *     1. Paste this Code.gs, KEEP your AUTH_KEY and WORKER_URL
 *        values (pasting resets them to CHANGE_ME placeholders).
 *     2. In the editor, select function authorizeSitra and Run it.
 *        Approve every permission (Gmail read/send, external
 *        requests). This is the step that clears the 403.
 *     3. Deploy > Manage deployments > edit (pencil) > Version:
 *        New version, Execute as "Me", Who has access "Anyone"
 *        (NOT "Anyone with Google account" — the app POSTs without
 *        a Google sign-in and gets 403), then Deploy.
 *   Caps: list max 50 threads, message bodies truncated (plain
 *   100k / HTML 200k chars), attachment download 15 MB, send
 *   attachments 7 MB total decoded. GmailApp/MailApp daily quotas
 *   apply (consumer send quota ~100/day via Apps Script).
 */

// ── Configuration ────────────────────────────────────────────────────────────
// Fail-closed placeholder: until AUTH_KEY is replaced, every request gets
// the decoy page and nothing is forwarded. WORKER_URL may stay empty /
// CHANGE_ME for script-only mode (see header).
var AUTH_KEY = 'CHANGE_ME_TO_A_LONG_RANDOM_SECRET';
var WORKER_URL = 'https://CHANGE_ME.workers.dev/';

/** RUN THIS ONCE in the Apps Script editor after pasting a Code.gs
 *  that adds new services (e.g. GmailApp): it triggers Google's
 *  authorization prompt for every scope this script needs. Until
 *  approved, the Web App returns HTTP 403 for relay AND mail. */
function authorizeSitra() {
  var report = {};
  report.inboxUnread = GmailApp.getInboxUnreadCount();
  report.aliases = GmailApp.getAliases();
  report.sendQuotaRemaining = MailApp.getRemainingDailyQuota();
  report.workerConfigured = hasWorker_();
  report.authKeySet = isConfigured_();
  Logger.log(JSON.stringify(report));
  return report;
}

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

    if (typeof req.mail === 'string' && req.mail) {
      return jsonOut_(handleMail_(req));
    }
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

// ── Mail (GmailApp bridge, v0.16.0) ──────────────────────────────────────────
// Reached only AFTER auth in doPost, so bad-key traffic still gets the
// decoy and learns nothing. Every op returns {ok:true,result} or {e}.

var MAIL_MAX_LIST = 50;
var MAIL_PLAIN_CAP = 100000;      // chars of plain body per message
var MAIL_HTML_CAP = 200000;       // chars of HTML body per message
var MAIL_SEND_BODY_CAP = 200000;  // chars accepted on send/reply/forward
var MAIL_ATTACH_DOWN_CAP = 15 * 1024 * 1024;  // decoded bytes
var MAIL_ATTACH_SEND_CAP = 7 * 1024 * 1024;   // decoded total (envelope cap)
var MAIL_MAX_ATTACHMENTS = 10;
var MAIL_SYSTEM_LABELS = {
  'Inbox': 'in:inbox', 'Starred': 'is:starred', 'Important': 'is:important',
  'Sent': 'in:sent', 'Drafts': 'in:drafts', 'Spam': 'in:spam',
  'Trash': 'in:trash', 'All Mail': 'in:anywhere'
};

function handleMail_(req) {
  try {
    var op = req.mail;
    var result;
    switch (op) {
      case 'labels': result = mailLabels_(); break;
      case 'list': result = mailList_(req); break;
      case 'thread': result = mailThread_(req); break;
      case 'send': result = mailSend_(req); break;
      case 'reply': result = mailReply_(req); break;
      case 'forward': result = mailForward_(req); break;
      case 'markRead': result = mailThreadAction_(req, 'read'); break;
      case 'markUnread': result = mailThreadAction_(req, 'unread'); break;
      case 'archive': result = mailThreadAction_(req, 'archive'); break;
      case 'trash': result = mailThreadAction_(req, 'trash'); break;
      case 'star': result = mailThreadAction_(req, 'star'); break;
      case 'unstar': result = mailThreadAction_(req, 'unstar'); break;
      case 'attachment': result = mailAttachment_(req); break;
      case 'drafts': result = mailDrafts_(req); break;
      case 'draftCreate': result = mailDraftCreate_(req); break;
      case 'draftSend': result = mailDraftSend_(req); break;
      case 'draftDelete': result = mailDraftDelete_(req); break;
      default: return { e: 'unknown mail op: ' + String(op).slice(0, 40) };
    }
    return { ok: true, result: result };
  } catch (err) {
    return { e: 'mail ' + String(req.mail).slice(0, 40) + ' failed: ' +
      (err && err.message ? err.message : err) };
  }
}

function mailStr_(v, cap) {
  return typeof v === 'string' ? v.slice(0, cap || 10000) : '';
}

function mailLabels_() {
  var labels = [];
  Object.keys(MAIL_SYSTEM_LABELS).forEach(function (name) {
    labels.push({ name: name, system: true, unread: -1 });
  });
  // Inbox unread count is cheap; per-label unread for every user label
  // is one Gmail call each — cap the label list to bound execution time.
  try { labels[0].unread = GmailApp.getInboxUnreadCount(); } catch (e) {}
  var user = GmailApp.getUserLabels().slice(0, 100);
  user.forEach(function (label) {
    var unread = -1;
    try { unread = label.getUnreadCount(); } catch (e) {}
    labels.push({ name: label.getName(), system: false, unread: unread });
  });
  var me = '';
  try { me = GmailApp.getAliases()[0] || ''; } catch (e) {}
  var quota = -1;
  try { quota = MailApp.getRemainingDailyQuota(); } catch (e) {}
  return { labels: labels, me: me, sendQuotaRemaining: quota };
}

function mailList_(req) {
  var start = Math.max(0, Math.min(10000, parseInt(req.start, 10) || 0));
  var max = Math.max(1, Math.min(MAIL_MAX_LIST,
    parseInt(req.max, 10) || 25));
  var query = mailStr_(req.query, 500).trim();
  var label = mailStr_(req.label, 200).trim();
  var threads;
  if (query) {
    var q = query;
    if (label && MAIL_SYSTEM_LABELS[label]) q += ' ' + MAIL_SYSTEM_LABELS[label];
    threads = GmailApp.search(q, start, max);
  } else if (label && MAIL_SYSTEM_LABELS[label]) {
    threads = GmailApp.search(MAIL_SYSTEM_LABELS[label], start, max);
  } else if (label) {
    var userLabel = GmailApp.getUserLabelByName(label);
    if (!userLabel) throw new Error('label not found: ' + label);
    threads = userLabel.getThreads(start, max);
  } else {
    threads = GmailApp.getInboxThreads(start, max);
  }
  return {
    start: start,
    threads: threads.map(mailThreadSummary_),
  };
}

/** Thread row for the list. GmailThread has no snippet/from API, so
 *  the last message supplies both (one extra load per thread). */
function mailThreadSummary_(thread) {
  var messages = thread.getMessages();
  var last = messages[messages.length - 1];
  var snippet = '';
  try {
    snippet = String(last.getPlainBody() || '')
      .replace(/\s+/g, ' ').trim().slice(0, 200);
  } catch (e) {}
  return {
    id: thread.getId(),
    subject: thread.getFirstMessageSubject() || '(no subject)',
    from: last ? last.getFrom() : '',
    date: thread.getLastMessageDate().getTime(),
    snippet: snippet,
    unread: thread.isUnread(),
    messageCount: thread.getMessageCount(),
    starred: thread.hasStarredMessages(),
    important: thread.isImportant(),
    labels: thread.getLabels().map(function (l) { return l.getName(); }),
  };
}

function mailThread_(req) {
  var id = mailStr_(req.id, 200);
  if (!id) throw new Error('thread id required');
  var thread = GmailApp.getThreadById(id);
  if (!thread) throw new Error('thread not found');
  return {
    id: thread.getId(),
    subject: thread.getFirstMessageSubject() || '(no subject)',
    unread: thread.isUnread(),
    starred: thread.hasStarredMessages(),
    labels: thread.getLabels().map(function (l) { return l.getName(); }),
    messages: thread.getMessages().slice(-50).map(mailMessage_),
  };
}

function mailMessage_(msg) {
  var plain = '', html = '';
  try { plain = String(msg.getPlainBody() || ''); } catch (e) {}
  try { html = String(msg.getBody() || ''); } catch (e) {}
  var attachments = [];
  try {
    attachments = msg.getAttachments({
      includeInlineImages: false, includeAttachments: true,
    }).slice(0, 50).map(function (blob, i) {
      return {
        index: i,
        name: blob.getName() || ('attachment-' + i),
        mime: blob.getContentType() || 'application/octet-stream',
        size: blob.getBytes().length,
      };
    });
  } catch (e) {}
  return {
    id: msg.getId(),
    from: msg.getFrom(),
    to: msg.getTo(),
    cc: msg.getCc() || '',
    date: msg.getDate().getTime(),
    subject: msg.getSubject() || '',
    plain: plain.slice(0, MAIL_PLAIN_CAP),
    plainTruncated: plain.length > MAIL_PLAIN_CAP,
    html: html.slice(0, MAIL_HTML_CAP),
    htmlTruncated: html.length > MAIL_HTML_CAP,
    unread: msg.isUnread(),
    starred: msg.isStarred(),
    attachments: attachments,
  };
}

/** Decode + cap client attachments [{name,mime,b64}] into Blobs. */
function mailBlobs_(list) {
  if (!Array.isArray(list) || !list.length) return [];
  if (list.length > MAIL_MAX_ATTACHMENTS) {
    throw new Error('too many attachments (max ' + MAIL_MAX_ATTACHMENTS + ')');
  }
  var total = 0;
  return list.map(function (a) {
    if (!a || typeof a.b64 !== 'string') {
      throw new Error('attachment missing base64 data');
    }
    var bytes = Utilities.base64Decode(a.b64);
    total += bytes.length;
    if (total > MAIL_ATTACH_SEND_CAP) {
      throw new Error('attachments too large (max ' +
        Math.round(MAIL_ATTACH_SEND_CAP / 1048576) + ' MB total)');
    }
    return Utilities.newBlob(
      bytes,
      mailStr_(a.mime, 200) || 'application/octet-stream',
      mailStr_(a.name, 200) || 'attachment');
  });
}

function mailRecipients_(v, field) {
  var s = mailStr_(v, 2000).trim();
  if (s && s.indexOf('@') === -1) {
    throw new Error(field + ' must contain an email address');
  }
  return s;
}

function mailSendOptions_(req) {
  var options = {};
  var cc = mailRecipients_(req.cc, 'cc');
  var bcc = mailRecipients_(req.bcc, 'bcc');
  if (cc) options.cc = cc;
  if (bcc) options.bcc = bcc;
  var html = mailStr_(req.html, MAIL_SEND_BODY_CAP);
  if (html) options.htmlBody = html;
  var blobs = mailBlobs_(req.attachments);
  if (blobs.length) options.attachments = blobs;
  return options;
}

function mailSend_(req) {
  var to = mailRecipients_(req.to, 'to');
  if (!to) throw new Error('recipient (to) required');
  GmailApp.sendEmail(
    to,
    mailStr_(req.subject, 500) || '(no subject)',
    mailStr_(req.text, MAIL_SEND_BODY_CAP),
    mailSendOptions_(req));
  return { sent: true, sendQuotaRemaining: mailQuota_() };
}

function mailQuota_() {
  try { return MailApp.getRemainingDailyQuota(); } catch (e) { return -1; }
}

/** Message for reply/forward: explicit messageId, else thread's last. */
function mailTargetMessage_(req) {
  var messageId = mailStr_(req.messageId, 200);
  if (messageId) {
    var msg = GmailApp.getMessageById(messageId);
    if (!msg) throw new Error('message not found');
    return msg;
  }
  var threadId = mailStr_(req.threadId, 200);
  if (!threadId) throw new Error('messageId or threadId required');
  var thread = GmailApp.getThreadById(threadId);
  if (!thread) throw new Error('thread not found');
  var messages = thread.getMessages();
  return messages[messages.length - 1];
}

function mailReply_(req) {
  var msg = mailTargetMessage_(req);
  var options = mailSendOptions_(req);
  // reply() keeps Gmail threading + Re: subject; cc/bcc/htmlBody/
  // attachments ride in options. replyAll widens the recipient set.
  if (req.replyAll) {
    msg.replyAll(mailStr_(req.text, MAIL_SEND_BODY_CAP), options);
  } else {
    msg.reply(mailStr_(req.text, MAIL_SEND_BODY_CAP), options);
  }
  return { sent: true, sendQuotaRemaining: mailQuota_() };
}

function mailForward_(req) {
  var msg = mailTargetMessage_(req);
  var to = mailRecipients_(req.to, 'to');
  if (!to) throw new Error('recipient (to) required');
  var options = mailSendOptions_(req);
  if (req.includeAttachments && !options.attachments) {
    var blobs = [];
    var total = 0;
    msg.getAttachments({
      includeInlineImages: false, includeAttachments: true,
    }).forEach(function (blob) {
      total += blob.getBytes().length;
      if (total <= MAIL_ATTACH_SEND_CAP &&
          blobs.length < MAIL_MAX_ATTACHMENTS) blobs.push(blob);
    });
    if (blobs.length) options.attachments = blobs;
  }
  var subject = mailStr_(req.subject, 500) ||
    ('Fwd: ' + (msg.getSubject() || '(no subject)'));
  var note = mailStr_(req.text, MAIL_SEND_BODY_CAP);
  var quoted = '';
  try { quoted = String(msg.getPlainBody() || ''); } catch (e) {}
  var body = (note ? note + '\n\n' : '') +
    '---------- Forwarded message ----------\n' +
    'From: ' + msg.getFrom() + '\n' +
    'Date: ' + msg.getDate().toISOString() + '\n' +
    'Subject: ' + (msg.getSubject() || '') + '\n' +
    'To: ' + msg.getTo() + '\n\n' +
    quoted.slice(0, MAIL_PLAIN_CAP);
  if (!options.htmlBody) {
    var html = '';
    try { html = String(msg.getBody() || ''); } catch (e) {}
    if (html) {
      options.htmlBody = (note
        ? '<div>' + note.replace(/&/g, '&amp;').replace(/</g, '&lt;')
            .replace(/\n/g, '<br>') + '</div><br>'
        : '') + html.slice(0, MAIL_HTML_CAP);
    }
  }
  GmailApp.sendEmail(to, subject, body, options);
  return { sent: true, sendQuotaRemaining: mailQuota_() };
}

function mailThreadAction_(req, action) {
  var threadId = mailStr_(req.threadId || req.id, 200);
  if (!threadId) throw new Error('threadId required');
  var thread = GmailApp.getThreadById(threadId);
  if (!thread) throw new Error('thread not found');
  switch (action) {
    case 'read': GmailApp.markThreadRead(thread); break;
    case 'unread': GmailApp.markThreadUnread(thread); break;
    case 'archive': thread.moveToArchive(); break;
    case 'trash': thread.moveToTrash(); break;
    case 'star': case 'unstar': {
      var messages = thread.getMessages();
      var last = messages[messages.length - 1];
      if (action === 'star') GmailApp.starMessage(last);
      else GmailApp.unstarMessage(last);
      break;
    }
  }
  return { done: true, action: action, threadId: threadId };
}

function mailAttachment_(req) {
  var messageId = mailStr_(req.messageId, 200);
  if (!messageId) throw new Error('messageId required');
  var msg = GmailApp.getMessageById(messageId);
  if (!msg) throw new Error('message not found');
  var attachments = msg.getAttachments({
    includeInlineImages: false, includeAttachments: true,
  });
  var blob = null;
  var name = mailStr_(req.name, 200);
  if (name) {
    for (var i = 0; i < attachments.length; i++) {
      if (attachments[i].getName() === name) { blob = attachments[i]; break; }
    }
  }
  if (!blob) {
    var index = parseInt(req.index, 10);
    if (isNaN(index) || index < 0 || index >= attachments.length) {
      throw new Error('attachment not found');
    }
    blob = attachments[index];
  }
  var bytes = blob.getBytes();
  if (bytes.length > MAIL_ATTACH_DOWN_CAP) {
    throw new Error('attachment is ' +
      (bytes.length / 1048576).toFixed(1) + ' MB, over the ' +
      Math.round(MAIL_ATTACH_DOWN_CAP / 1048576) +
      ' MB download cap — open Gmail on the web for this file');
  }
  return {
    name: blob.getName() || 'attachment',
    mime: blob.getContentType() || 'application/octet-stream',
    size: bytes.length,
    b64: Utilities.base64Encode(bytes),
  };
}

function mailDrafts_(req) {
  var max = Math.max(1, Math.min(MAIL_MAX_LIST,
    parseInt(req.max, 10) || 25));
  var drafts = GmailApp.getDrafts().slice(0, max);
  return {
    drafts: drafts.map(function (draft) {
      var msg = draft.getMessage();
      var snippet = '';
      try {
        snippet = String(msg.getPlainBody() || '')
          .replace(/\s+/g, ' ').trim().slice(0, 200);
      } catch (e) {}
      return {
        id: draft.getId(),
        messageId: msg.getId(),
        to: msg.getTo(),
        subject: msg.getSubject() || '(no subject)',
        date: msg.getDate().getTime(),
        snippet: snippet,
      };
    }),
  };
}

function mailDraftCreate_(req) {
  var to = mailRecipients_(req.to, 'to');
  var draft = GmailApp.createDraft(
    to,
    mailStr_(req.subject, 500) || '(no subject)',
    mailStr_(req.text, MAIL_SEND_BODY_CAP),
    mailSendOptions_(req));
  return { id: draft.getId() };
}

function mailDraftSend_(req) {
  var id = mailStr_(req.id, 200);
  if (!id) throw new Error('draft id required');
  var draft = GmailApp.getDraft(id);
  if (!draft) throw new Error('draft not found');
  draft.send();
  return { sent: true, sendQuotaRemaining: mailQuota_() };
}

function mailDraftDelete_(req) {
  var id = mailStr_(req.id, 200);
  if (!id) throw new Error('draft id required');
  var draft = GmailApp.getDraft(id);
  if (!draft) throw new Error('draft not found');
  draft.deleteDraft();
  return { done: true };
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
