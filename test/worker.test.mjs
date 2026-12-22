// G-net worker unit tests — run: node --test test/
// worker.js is a single paste-deploy file with a cloudflare:sockets import,
// so the harness strips that import + the ESM default export, then evals the
// rest in a vm with stubs. The guarded `module.exports` hook at the bottom
// of worker.js hands back the pure helpers.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';
import { fileURLToPath } from 'node:url';
import { dirname, join } from 'node:path';

const here = dirname(fileURLToPath(import.meta.url));
let src = readFileSync(join(here, '..', 'worker.js'), 'utf8');
src = src
  .replace(/^import \{ connect \} from 'cloudflare:sockets';$/m,
           'const connect = (...a) => globalThis.__connectStub(...a);')
  .replace(/^export default \{/m, 'const __defaultExport = {')
  .replace(/^export class TunnelSession/m, 'class TunnelSession');

const sandbox = {
  module: { exports: {} },
  console,
  TextEncoder, TextDecoder, URL, Set, Map, Promise, Uint8Array, ArrayBuffer,
  Blob,
  ReadableStream, WritableStream,
  btoa, atob, setTimeout, clearTimeout, AbortSignal, crypto: globalThis.crypto,
  fetch: async () => { throw new Error('fetch not stubbed in this test'); },
  Response: class {
    constructor(body, init) { this.body = body; this.status = init?.status ?? 200; }
    async json() { return JSON.parse(this.body); }
  },
  __connectStub: () => { throw new Error('connect not stubbed in this test'); },
};
sandbox.globalThis = sandbox;
vm.createContext(sandbox);
vm.runInContext(src, sandbox, { filename: 'worker.js' });
const h = sandbox.module.exports;
// The worker resolves `fetch` from its global at call time, so tests can
// swap the stub on the sandbox object.
const setFetch = (fn) => { sandbox.fetch = fn; };
const setConnect = (fn) => {
  sandbox.__connectStub = fn ??
    (() => { throw new Error('connect not stubbed in this test'); });
};

const hex = (bytes) => Buffer.from(bytes).toString('hex');

test('exports are present', () => {
  for (const name of ['buildVlessHeader', 'buildSocks5Connect',
    'parseHttpResponse', 'bytesToBase64']) {
    assert.equal(typeof h[name], 'function', name);
  }
});

test('VLESS header: domain target', () => {
  const hdr = h.buildVlessHeader(
    '00000000-0000-4000-8000-000000000001', 'example.com', 80);
  // ver | uuid | addons0 | cmd1 | port 0050 | atyp2 | len 0b | example.com
  assert.equal(hex(hdr),
    '00' + '00000000000040008000000000000001' + '00' + '01' + '0050' +
    '02' + '0b' + Buffer.from('example.com').toString('hex'));
});

test('VLESS header: IPv4 target, port 443', () => {
  const hdr = h.buildVlessHeader(
    'ffffffff-ffff-4fff-afff-ffffffffffff', '1.2.3.4', 443);
  assert.equal(hex(hdr),
    '00' + 'ffffffffffff4fffafffffffffffffff' + '00' + '01' + '01bb' +
    '01' + '01020304');
});

test('VLESS header: IPv6 target', () => {
  const hdr = h.buildVlessHeader(
    '00000000-0000-4000-8000-000000000000', '2001:db8::1', 8080);
  assert.equal(hdr[21], 0x03);
  assert.equal(hex(hdr.slice(22)), '20010db8000000000000000000000001');
});

test('uuid validation', () => {
  assert.equal(h.isValidUuid('00000000-0000-4000-8000-000000000000'), true);
  assert.equal(h.isValidUuid('not-a-uuid'), false);
  assert.throws(() => h.uuidToBytes('nope'));
});

test('SOCKS5 greeting / auth / connect bytes', () => {
  assert.equal(hex(h.buildSocks5Greeting(false)), '050100');
  assert.equal(hex(h.buildSocks5Greeting(true)), '05020002');
  assert.equal(hex(h.buildSocks5Auth('user', 'pass')),
    '01' + '04' + Buffer.from('user').toString('hex') +
    '04' + Buffer.from('pass').toString('hex'));
  // CONNECT example.com:443 (SOCKS ATYP domain = 0x03, not VLESS 0x02)
  assert.equal(hex(h.buildSocks5Connect('example.com', 443)),
    '050100' + '03' + '0b' + Buffer.from('example.com').toString('hex') + '01bb');
  // CONNECT 10.0.0.1:1080
  assert.equal(hex(h.buildSocks5Connect('10.0.0.1', 1080)),
    '050100' + '01' + '0a000001' + '0438');
});

test('HTTP response parser: content-length', () => {
  const raw = new TextEncoder().encode(
    'HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: 5\r\n' +
    'Set-Cookie: a=1\r\nSet-Cookie: b=2\r\n\r\nhelloEXTRA');
  const r = h.parseHttpResponse(raw);
  assert.equal(r.status, 200);
  assert.equal(r.headers['content-type'], 'text/plain');
  assert.equal(r.headers['set-cookie'], 'a=1\nb=2');
  assert.equal(new TextDecoder().decode(r.bodyBytes), 'hello');
});

test('HTTP response parser: chunked with extensions + trailers', () => {
  const raw = new TextEncoder().encode(
    'HTTP/1.1 404 Not Found\r\nTransfer-Encoding: chunked\r\n\r\n' +
    '4;ext=1\r\nWiki\r\n5\r\npedia\r\n0\r\nX-Trailer: t\r\n\r\n');
  const r = h.parseHttpResponse(raw);
  assert.equal(r.status, 404);
  assert.equal(new TextDecoder().decode(r.bodyBytes), 'Wikipedia');
});

test('HTTP request builder: origin-form, headers, body', () => {
  const norm = h.normalizeItem(
    { u: 'http://example.com/a?b=1', m: 'POST',
      h: { 'X-Test': 'v', Host: 'evil.example', 'Content-Length': '999' },
      b: h.bytesToBase64(new TextEncoder().encode('hi')) },
    new URL('http://example.com/a?b=1'));
  const req = new TextDecoder().decode(h.buildHttpRequest(norm, false));
  assert.match(req, /^POST \/a\?b=1 HTTP\/1\.1\r\n/);
  assert.match(req, /\r\nHost: example\.com\r\n/);
  assert.doesNotMatch(req, /evil/);
  assert.match(req, /\r\nContent-Length: 2\r\n/);
  assert.ok(req.endsWith('\r\n\r\nhi'));
});

test('HTTP request builder: absolute-URI for http-proxy', () => {
  const norm = h.normalizeItem({ u: 'http://example.com/x' },
    new URL('http://example.com/x'));
  const req = new TextDecoder().decode(h.buildHttpRequest(norm, true));
  assert.match(req, /^GET http:\/\/example\.com\/x HTTP\/1\.1\r\n/);
  assert.doesNotMatch(req, /Proxy-Authorization/);
});

test('HTTP request builder: Proxy-Authorization on absolute-URI (407 fix)', () => {
  // Authenticated http-proxy + http:// target (the probe URL shape):
  // without this header the proxy answers 407.
  const norm = h.normalizeItem({ u: 'http://example.com/x' },
    new URL('http://example.com/x'));
  const auth = h.proxyAuthValue(
    { type: 'http-proxy', username: 'user', password: 'pass' });
  assert.equal(auth, 'Basic ' + Buffer.from('user:pass').toString('base64'));
  const req = new TextDecoder().decode(h.buildHttpRequest(norm, true, auth));
  assert.match(req, /^GET http:\/\/example\.com\/x HTTP\/1\.1\r\n/);
  assert.match(req, new RegExp(
    '\\r\\nProxy-Authorization: Basic ' +
    Buffer.from('user:pass').toString('base64') + '\\r\\n'));
  // No username -> no header value.
  assert.equal(h.proxyAuthValue({ type: 'http-proxy' }), null);
});

test('Telegram apiw1 shape: HTTPS POST binary body via proxy paths', () => {
  // RelayBridge packet: POST https://<dc>.web.telegram.org/apiw1,
  // binary MTProto body, Accept-Encoding identity. The socket paths
  // (http-proxy CONNECT / socks5 + JS TLS, and VLESS) all send
  // buildHttpRequest(norm, false) inside the tunnel, so assert that
  // shape: origin-form, exact content-length, identity preserved
  // (no gzip offer that would corrupt the packet reply), and the
  // binary body byte-identical incl. 0x00/0xff.
  const packet = new Uint8Array([0x00, 0xff, 0x10, 0x80, 0x7f, 0x00]);
  const norm = h.normalizeItem(
    { u: 'https://venus.web.telegram.org/apiw1', m: 'POST',
      h: { 'Content-Type': 'application/x-www-form-urlencoded',
           'Accept-Encoding': 'identity' },
      ct: 'application/x-www-form-urlencoded',
      b: h.bytesToBase64(packet), r: false, ft: 55000 },
    new URL('https://venus.web.telegram.org/apiw1'));
  const req = h.buildHttpRequest(norm, false);
  const head = new TextDecoder().decode(
    req.slice(0, req.length - packet.length));
  assert.match(head, /^POST \/apiw1 HTTP\/1\.1\r\n/);
  assert.match(head, /\r\nHost: venus\.web\.telegram\.org\r\n/);
  assert.match(head, /\r\nAccept-Encoding: identity\r\n/);
  assert.doesNotMatch(head, /gzip/);
  assert.match(head, new RegExp(
    '\\r\\nContent-Length: ' + packet.length + '\\r\\n'));
  assert.deepEqual([...req.slice(req.length - packet.length)],
    [...packet]);
});

test('collectWsBytes: captures close code/reason', async () => {
  const listeners = {};
  const ws = {
    addEventListener: (name, fn) => { listeners[name] = fn; },
  };
  const promise = h.collectWsBytes(ws, () => false);
  listeners.message({ data: new Uint8Array([1, 2]).buffer });
  listeners.close({ code: 1008, reason: 'bad uuid' });
  const r = await promise;
  assert.deepEqual([...r.bytes], [1, 2]);
  assert.equal(r.closeCode, 1008);
  assert.equal(r.closeReason, 'bad uuid');
  assert.equal(r.timedOut, false);
});

test('base64 roundtrip incl. binary + large', () => {
  const small = new Uint8Array([0, 1, 2, 250, 251, 252, 255]);
  assert.deepEqual([...h.base64ToBytes(h.bytesToBase64(small))], [...small]);
  const big = new Uint8Array(200000).map((_, i) => i % 256);
  assert.deepEqual(h.base64ToBytes(h.bytesToBase64(big)), big);
});

test('outbound resolution: default, id, unknown, inline gating', () => {
  const ctx = {
    outbounds: { direct: { type: 'direct' },
                 s: { type: 'socks5', host: 'h', port: 1080 } },
    allowInline: false,
  };
  assert.equal(h.resolveOutbound(undefined, ctx).type, 'direct');
  assert.equal(h.resolveOutbound('s', ctx).type, 'socks5');
  assert.match(h.resolveOutbound('nope', ctx).error, /unknown outbound/);
  assert.match(
    h.resolveOutbound({ type: 'socks5', host: 'h', port: 1 }, ctx).error,
    /inline outbounds are disabled/);
  ctx.allowInline = true;
  assert.equal(
    h.resolveOutbound({ type: 'socks5', host: 'h', port: 1 }, ctx).type,
    'socks5');
  assert.match(
    h.resolveOutbound({ type: 'vless-ws', url: 'wss://x', uuid: 'bad' }, ctx).error,
    /not a valid UUID/);
});

test('VLESS response header length', () => {
  assert.equal(h.vlessResponseHeaderLength(new Uint8Array([0])), -1);
  assert.equal(h.vlessResponseHeaderLength(new Uint8Array([0, 0, 65])), 2);
  assert.equal(h.vlessResponseHeaderLength(new Uint8Array([0, 2, 1])), -1);
  assert.equal(h.vlessResponseHeaderLength(new Uint8Array([0, 2, 1, 2, 65])), 4);
});

test('normalizeItem scrubs identity headers, keeps the rest', () => {
  const norm = h.normalizeItem(
    { u: 'https://example.com/', h: {
        'X-Forwarded-For': '1.2.3.4', 'CF-Connecting-IP': '1.2.3.4',
        'User-Agent': 'G-net test' } },
    new URL('https://example.com/'));
  assert.deepEqual(Object.keys(norm.headers), ['User-Agent']);
  assert.equal(norm.follow, true);
});

// ── KV-backed outbound management API ────────────────────────────────────────

class FakeKV {
  constructor(init = {}) {
    this.store = new Map(Object.entries(init));
    this.puts = 0;
  }
  async get(k) { return this.store.has(k) ? this.store.get(k) : null; }
  async put(k, v) { this.puts++; this.store.set(k, v); }
}

const apiReq = (method, path, { admin, body } = {}) => ({
  method,
  url: 'https://g-net.example.workers.dev' + path,
  headers: {
    get: (n) => (n.toLowerCase() === 'x-admin-key' ? (admin ?? null) : null),
  },
  json: async () => body,
});
const parseResp = (resp) => ({ status: resp.status, body: JSON.parse(resp.body) });
const adminEnv = (kv) => ({
  AUTH_KEY: 'test-auth-key', ADMIN_KEY: 'test-admin-key', OUTBOUNDS_KV: kv,
});

test('KV merge precedence: builtin <- env JSON <- KV (KV wins)', async () => {
  h.clearOutboundsCache();
  const kv = new FakeKV({
    outbounds: JSON.stringify({
      a: { type: 'socks5', host: 'kv.example', port: 1080 },
      c: { type: 'direct' },
    }),
  });
  const env = {
    OUTBOUNDS_JSON: JSON.stringify({
      a: { type: 'socks5', host: 'env.example', port: 1080 },
      b: { type: 'http-proxy', host: 'env.example', port: 8080 },
    }),
    OUTBOUNDS_KV: kv,
  };
  const { outbounds, sources } = await h.loadOutboundsWithSources(env);
  assert.equal(outbounds.a.host, 'kv.example');
  assert.equal(outbounds.b.host, 'env.example');
  assert.equal(outbounds.direct.type, 'direct');
  assert.deepEqual(
    { a: sources.a, b: sources.b, c: sources.c, direct: sources.direct },
    { a: 'kv', b: 'env', c: 'kv', direct: 'builtin' });
});

test('masking: password and uuid never returned in full', () => {
  const masked = h.maskOutbound({
    type: 'socks5', host: 'h', port: 1080,
    username: 'user', password: 'supersecret',
  });
  assert.equal(masked.host, 'h');
  assert.equal(masked.username, 'user');
  assert.ok(!masked.password.includes('supersecret'));
  assert.ok(masked.password.endsWith('et'));
  const v = h.maskOutbound({
    type: 'vless-ws', url: 'wss://x.example/p',
    uuid: '12345678-1234-4000-8000-123456789abc',
  });
  assert.ok(!v.uuid.includes('1234-4000-8000'));
  assert.ok(v.uuid.startsWith('12345678'));
  assert.ok(v.uuid.endsWith('9abc'));
});

test('validation: rejects bad id/type/host/port/uuid/url, cleans junk', () => {
  const bad = [
    ['bad id!', { type: 'direct' }],
    ['', { type: 'direct' }],
    ['x', { type: 'wireguard' }],
    ['x', { type: 'socks5', port: 1080 }],               // no host
    ['x', { type: 'socks5', host: 'h:1080', port: 1080 }], // port in host
    ['x', { type: 'socks5', host: 'https://h', port: 1080 }],
    ['x', { type: 'socks5', host: 'h', port: 0 }],
    ['x', { type: 'http-proxy', host: 'h', port: 70000 }],
    ['x', { type: 'http-proxy', host: 'h', port: 'abc' }],
    ['x', { type: 'vless-ws', url: 'ftp://x.example', uuid: '12345678-1234-4000-8000-123456789abc' }],
    ['x', { type: 'vless-ws', url: 'wss://x.example', uuid: 'nope' }],
    ['x', null],
  ];
  for (const [id, def] of bad) {
    assert.ok(h.validateOutboundDef(id, def).error, JSON.stringify([id, def]));
  }
  const ok = h.validateOutboundDef('my-socks', {
    type: 'socks5', host: 'socks.example', port: '1080',
    username: 'u', password: 'p', label: 'Home', junk: 'drop me',
  });
  assert.equal(ok.error, undefined);
  // JSON roundtrip: ok.def comes from the vm realm (different prototypes).
  // https:// WS endpoints are accepted and normalized to wss://.
  const vless = h.validateOutboundDef('v', {
    type: 'vless-ws', url: 'https://x.example/ws',
    uuid: '12345678-1234-4000-8000-123456789abc',
  });
  assert.equal(vless.error, undefined);
  assert.equal(vless.def.url, 'wss://x.example/ws');
  assert.deepEqual(JSON.parse(JSON.stringify(ok.def)), {
    type: 'socks5', label: 'Home', host: 'socks.example', port: 1080,
    username: 'u', password: 'p',
  });
});

test('admin auth (direct): missing/wrong 401, ADMIN_KEY ok, AUTH_KEY fallback', async () => {
  h.clearOutboundsCache();
  const kv = new FakeKV();
  let r = parseResp(await h.handleApiRequest(
    apiReq('GET', '/api/outbounds'), adminEnv(kv)));
  assert.equal(r.status, 401);
  r = parseResp(await h.handleApiRequest(
    apiReq('GET', '/api/outbounds', { admin: 'wrong' }), adminEnv(kv)));
  assert.equal(r.status, 401);
  // AUTH_KEY is not accepted when a separate ADMIN_KEY is set.
  r = parseResp(await h.handleApiRequest(
    apiReq('GET', '/api/outbounds', { admin: 'test-auth-key' }), adminEnv(kv)));
  assert.equal(r.status, 401);
  r = parseResp(await h.handleApiRequest(
    apiReq('GET', '/api/outbounds', { admin: 'test-admin-key' }), adminEnv(kv)));
  assert.equal(r.status, 200);
  assert.equal(r.body.outbounds.find((o) => o.id === 'direct').type, 'direct');
  assert.equal(r.body.kv, true);
  // No ADMIN_KEY configured -> AUTH_KEY is the admin key.
  const env2 = { AUTH_KEY: 'only-key', OUTBOUNDS_KV: kv };
  r = parseResp(await h.handleApiRequest(
    apiReq('GET', '/api/outbounds', { admin: 'only-key' }), env2));
  assert.equal(r.status, 200);
});

test('upsert/delete roundtrip against fake KV', async () => {
  h.clearOutboundsCache();
  const kv = new FakeKV();
  const env = adminEnv(kv);
  const A = { admin: 'test-admin-key' };

  let r = parseResp(await h.handleApiRequest(apiReq('POST', '/api/outbounds', {
    ...A,
    body: { id: 'my-socks', type: 'socks5', host: 'socks.example',
            port: 1080, username: 'u', password: 'supersecret' },
  }), env));
  assert.equal(r.status, 200);
  assert.ok(!JSON.stringify(r.body).includes('supersecret'));
  // Stored in KV under "outbounds", credentials intact there.
  const stored = JSON.parse(kv.store.get('outbounds'));
  assert.equal(stored['my-socks'].password, 'supersecret');

  r = parseResp(await h.handleApiRequest(
    apiReq('GET', '/api/outbounds', A), env));
  assert.equal(r.body.outbounds.find((o) => o.id === 'my-socks').host, 'socks.example');
  assert.equal(r.body.sources['my-socks'], 'kv');
  assert.ok(!JSON.stringify(r.body).includes('supersecret'));

  // Invalid upsert: 400, KV untouched.
  const putsBefore = kv.puts;
  r = parseResp(await h.handleApiRequest(apiReq('POST', '/api/outbounds', {
    ...A, body: { id: 'bad', type: 'socks5', host: 'h', port: 99999 },
  }), env));
  assert.equal(r.status, 400);
  assert.equal(kv.puts, putsBefore);

  // Delete direct refused; delete missing 404; delete real ok.
  r = parseResp(await h.handleApiRequest(
    apiReq('DELETE', '/api/outbounds/direct', A), env));
  assert.equal(r.status, 400);
  r = parseResp(await h.handleApiRequest(
    apiReq('DELETE', '/api/outbounds/nope', A), env));
  assert.equal(r.status, 404);
  r = parseResp(await h.handleApiRequest(
    apiReq('DELETE', '/api/outbounds/my-socks', A), env));
  assert.equal(r.status, 200);
  r = parseResp(await h.handleApiRequest(
    apiReq('GET', '/api/outbounds', A), env));
  assert.equal(r.body.outbounds.find((o) => o.id === 'my-socks'), undefined);

  // Writes without a KV binding fail closed with 503.
  r = parseResp(await h.handleApiRequest(apiReq('POST', '/api/outbounds', {
    ...A, body: { id: 'x', type: 'direct' },
  }), { AUTH_KEY: 'test-auth-key', ADMIN_KEY: 'test-admin-key' }));
  assert.equal(r.status, 503);
});

test('relay-op: admin in body, same handlers, unknown op 400', async () => {
  h.clearOutboundsCache();
  const kv = new FakeKV();
  const env = adminEnv(kv);

  let r = parseResp(await h.handleApiRequest(apiReq('POST', '/api/relay-op', {
    body: { op: 'outbounds.list', admin: 'wrong', data: {} },
  }), env));
  assert.equal(r.status, 401);

  r = parseResp(await h.handleApiRequest(apiReq('POST', '/api/relay-op', {
    body: { op: 'outbounds.upsert', admin: 'test-admin-key',
            data: { id: 'via-relay', type: 'http-proxy',
                    host: 'proxy.example', port: 8080 } },
  }), env));
  assert.equal(r.status, 200);
  assert.equal(JSON.parse(kv.store.get('outbounds'))['via-relay'].port, 8080);

  r = parseResp(await h.handleApiRequest(apiReq('POST', '/api/relay-op', {
    body: { op: 'outbounds.list', admin: 'test-admin-key', data: {} },
  }), env));
  assert.equal(r.status, 200);
  assert.equal(r.body.outbounds.find((o) => o.id === 'via-relay').type, 'http-proxy');

  r = parseResp(await h.handleApiRequest(apiReq('POST', '/api/relay-op', {
    body: { op: 'outbounds.explode', admin: 'test-admin-key', data: {} },
  }), env));
  assert.equal(r.status, 400);
});

test('test op: probe through outbound with stubbed fetch', async () => {
  h.clearOutboundsCache();
  const kv = new FakeKV();
  const env = adminEnv(kv);
  const A = { admin: 'test-admin-key' };
  setFetch(async (url) => {
    assert.equal(url, 'http://example.com/');
    return {
      status: 200,
      headers: { forEach: (cb) => cb('text/html', 'content-type') },
      arrayBuffer: async () => new TextEncoder().encode('ok').buffer,
    };
  });
  try {
    let r = parseResp(await h.handleApiRequest(
      apiReq('POST', '/api/outbounds/test', { ...A, body: { id: 'direct' } }),
      env));
    assert.equal(r.status, 200);
    assert.equal(r.body.ok, true);
    assert.equal(r.body.status, 200);
    assert.equal(typeof r.body.ms, 'number');

    r = parseResp(await h.handleApiRequest(
      apiReq('POST', '/api/outbounds/test',
             { ...A, body: { def: { type: 'direct' } } }), env));
    assert.equal(r.body.ok, true);

    r = parseResp(await h.handleApiRequest(
      apiReq('POST', '/api/outbounds/test', { ...A, body: { id: 'ghost' } }),
      env));
    assert.equal(r.status, 404);
  } finally {
    setFetch(async () => { throw new Error('fetch not stubbed in this test'); });
  }
});

// ── Tunnel mode (phase 2.0): dispatch + TunnelSession DO ─────────────────────

/** Mock env.TUNNEL namespace recording idFromName/get/fetch calls. */
function mockTunnel(replies = {}) {
  const calls = [];
  const ns = {
    calls,
    idFromName: (sid) => { calls.push(['idFromName', sid]); return { sid }; },
    get: (id) => ({
      fetch: async (url, opts) => {
        const body = JSON.parse(opts.body);
        calls.push(['fetch', id.sid, new URL(url).pathname, body]);
        const reply = replies[body.op] ?? { ok: true };
        return { status: 200, json: async () => reply };
      },
    }),
  };
  return ns;
}
const tunnelCtx = (env) => ({
  env, selfHost: 'g-net.example.workers.dev',
  outbounds: { direct: { type: 'direct' } }, allowInline: false,
});
const SID = 'test-session-0001';

test('tunnel dispatch: open/write/read/close shapes + DO routing', async () => {
  const ns = mockTunnel({
    write: { ok: true, written: 2 },
    read: { ok: true, data: 'aGk=', closed: false },
    close: { ok: true, closed: true },
  });
  const ctx = tunnelCtx({ TUNNEL: ns });

  let r = await h.processOne(
    { t: { op: 'open', sid: SID, host: 'example.com', port: 443 } }, ctx);
  assert.deepEqual(JSON.parse(JSON.stringify(r)),
    { t: { op: 'open', sid: SID, ok: true, host: 'example.com', port: 443 } });

  r = await h.processOne(
    { t: { op: 'write', sid: SID, data: 'aGk=' } }, ctx);
  assert.deepEqual(JSON.parse(JSON.stringify(r)),
    { t: { op: 'write', sid: SID, ok: true, written: 2 } });

  // wait over the cap is clamped to 20000 before it reaches the DO.
  r = await h.processOne(
    { t: { op: 'read', sid: SID, wait: 999999 } }, ctx);
  assert.deepEqual(JSON.parse(JSON.stringify(r)),
    { t: { op: 'read', sid: SID, ok: true, data: 'aGk=', closed: false } });

  r = await h.processOne({ t: { op: 'close', sid: SID } }, ctx);
  assert.deepEqual(JSON.parse(JSON.stringify(r)),
    { t: { op: 'close', sid: SID, ok: true, closed: true } });

  // One DO instance per sid, internal routes carry the cleaned item.
  assert.deepEqual(ns.calls.filter((c) => c[0] === 'idFromName'),
    [['idFromName', SID], ['idFromName', SID],
     ['idFromName', SID], ['idFromName', SID]]);
  const fetches = ns.calls.filter((c) => c[0] === 'fetch');
  assert.deepEqual(fetches.map((c) => c[2]),
    ['/open', '/write', '/read', '/close']);
  assert.equal(fetches[2][3].waitMs, 20000);

  // DO-level error propagates as per-item {e}.
  const nsErr = mockTunnel({ read: { e: `tunnel session not found or expired: ${SID}` } });
  r = await h.processOne({ t: { op: 'read', sid: SID } },
    tunnelCtx({ TUNNEL: nsErr }));
  assert.match(r.e, /not found or expired/);
  // Default wait is 15000.
  assert.equal(nsErr.calls.find((c) => c[0] === 'fetch')[3].waitMs, 15000);
});

test('tunnel dispatch: missing TUNNEL binding -> clear error', async () => {
  const r = await h.processOne(
    { t: { op: 'open', sid: SID, host: 'example.com', port: 443 } },
    tunnelCtx({}));
  assert.equal(r.e,
    'tunnel not configured: deploy with wrangler (DO binding TUNNEL)');
});

test('tunnel validation: bad op/sid/host/port/chunk, blocked + loop guard', async () => {
  const ctx = tunnelCtx({ TUNNEL: mockTunnel() });
  const bad = [
    { op: 'explode', sid: SID },
    { op: 'open', sid: 'short', host: 'example.com', port: 443 },
    { op: 'open', sid: SID, host: 'https://example.com', port: 443 },
    { op: 'open', sid: SID, host: 'example.com:443', port: 443 },
    { op: 'open', sid: SID, host: 'example.com', port: 0 },
    { op: 'open', sid: SID, host: 'example.com', port: 25 },
    { op: 'open', sid: SID, host: '169.254.169.254', port: 80 },
    { op: 'open', sid: SID, host: 'g-net.example.workers.dev', port: 443 },
    { op: 'write', sid: SID },
    { op: 'write', sid: SID, data: 'A'.repeat(400000) }, // > 256 KiB b64
    { op: 'read', sid: SID, wait: -1 },
  ];
  for (const t of bad) {
    const r = await h.processOne({ t }, ctx);
    assert.ok(r.e, JSON.stringify(t).slice(0, 80));
  }
  assert.match((await h.processOne({ t: 'nope' }, ctx)).e, /must be an object/);
});

test('tunnel auth: envelope key gates dispatch (401, DO untouched)', async () => {
  const ns = mockTunnel({ read: { ok: true, data: '', closed: false } });
  const env = { AUTH_KEY: 'test-auth-key', TUNNEL: ns };
  const req = (body) => ({
    method: 'POST',
    url: 'https://g-net.example.workers.dev/',
    headers: { get: () => null },
    json: async () => body,
  });
  let r = parseResp(await h.handleRequest(
    req({ k: 'wrong', q: [{ t: { op: 'read', sid: SID, wait: 0 } }] }), env));
  assert.equal(r.status, 401);
  assert.equal(ns.calls.length, 0);

  r = parseResp(await h.handleRequest(
    req({ k: 'test-auth-key', q: [{ t: { op: 'read', sid: SID, wait: 0 } }] }),
    env));
  assert.equal(r.status, 200);
  assert.deepEqual(r.body.q,
    [{ t: { op: 'read', sid: SID, ok: true, data: '', closed: false } }]);
  assert.equal(ns.calls.length, 2); // idFromName + fetch
});

/** Fake cloudflare:sockets socket with test-driven readable side. */
function fakeSocket() {
  let controller;
  const written = [];
  const socket = {
    written,
    closed: false,
    opened: Promise.resolve({}),
    readable: new ReadableStream({ start(c) { controller = c; } }),
    writable: new WritableStream({ write(chunk) { written.push(chunk); } }),
    push(bytes) { controller.enqueue(bytes); },
    remoteClose() { try { controller.close(); } catch { /* closed */ } },
    async close() { socket.closed = true; socket.remoteClose(); },
  };
  return socket;
}
const doCall = async (session, path, body) => {
  const resp = await session.fetch({
    url: 'https://tunnel.internal' + path,
    json: async () => body,
  });
  return { status: resp.status, body: JSON.parse(resp.body) };
};
const newSession = () => new h.TunnelSession(
  { storage: { setAlarm: async () => {} }, waitUntil: () => {} }, {});
const tick = () => new Promise((resolve) => setTimeout(resolve, 5));

test('TunnelSession: open/write/read/close lifecycle', async () => {
  const sockets = [];
  setConnect((addr, opts) => {
    // addr comes from the vm realm: compare fields, not prototypes.
    assert.equal(addr.hostname, 'example.com');
    assert.equal(addr.port, 443);
    assert.equal(opts.secureTransport, 'off');
    const s = fakeSocket();
    sockets.push(s);
    return s;
  });
  try {
    const session = newSession();
    // Unknown sid: read/write error, close is idempotent ok.
    let r = await doCall(session, '/read', { sid: SID, waitMs: 0 });
    assert.match(r.body.e, /not found or expired/);
    r = await doCall(session, '/close', { sid: SID });
    assert.deepEqual(r.body, { ok: true, closed: true });

    r = await doCall(session, '/open',
      { sid: SID, host: 'example.com', port: 443 });
    assert.deepEqual(r.body, { ok: true });
    // Double open on a live session errors.
    r = await doCall(session, '/open',
      { sid: SID, host: 'example.com', port: 443 });
    assert.match(r.body.e, /already open/);

    r = await doCall(session, '/write', { sid: SID, data: 'aGk=' });
    assert.deepEqual(r.body, { ok: true, written: 2 });
    assert.equal(new TextDecoder().decode(sockets[0].written[0]), 'hi');

    // Long-poll with no data times out empty, not an error.
    r = await doCall(session, '/read', { sid: SID, waitMs: 20 });
    assert.deepEqual(r.body, { ok: true, data: '', closed: false });

    // Long-poll wakes when data arrives.
    const pending = doCall(session, '/read', { sid: SID, waitMs: 5000 });
    await tick();
    sockets[0].push(new TextEncoder().encode('hello'));
    r = await pending;
    assert.equal(atob(r.body.data), 'hello');
    assert.equal(r.body.closed, false);

    // Remote close: final chunk carries closed:true, then writes error.
    sockets[0].push(new TextEncoder().encode('bye'));
    sockets[0].remoteClose();
    await tick();
    r = await doCall(session, '/read', { sid: SID, waitMs: 0 });
    assert.equal(atob(r.body.data), 'bye');
    assert.equal(r.body.closed, true);
    r = await doCall(session, '/write', { sid: SID, data: 'aGk=' });
    assert.match(r.body.e, /session closed/);
    // Drained + closed: sid is reusable for a fresh open.
    r = await doCall(session, '/open',
      { sid: SID, host: 'example.com', port: 443 });
    assert.deepEqual(r.body, { ok: true });
    assert.equal(sockets.length, 2);

    r = await doCall(session, '/close', { sid: SID });
    assert.deepEqual(r.body, { ok: true, closed: true });
    assert.equal(sockets[1].closed, true);
    r = await doCall(session, '/read', { sid: SID, waitMs: 0 });
    assert.match(r.body.e, /not found or expired/);
  } finally {
    setConnect(null);
  }
});

test('TunnelSession: read chunk cap, connect failure, idle expiry', async () => {
  const sock = fakeSocket();
  setConnect(() => sock);
  try {
    const session = newSession();
    await doCall(session, '/open', { sid: SID, host: 'example.com', port: 80 });
    sock.push(new Uint8Array(300 * 1024).fill(7));
    await tick();
    let r = await doCall(session, '/read', { sid: SID, waitMs: 0 });
    assert.equal(atob(r.body.data).length, 256 * 1024);
    assert.equal(r.body.closed, false);
    r = await doCall(session, '/read', { sid: SID, waitMs: 0 });
    assert.equal(atob(r.body.data).length, 44 * 1024);

    // Idle > 120 s: next op expires the session and closes the socket.
    session.lastAccess = Date.now() - 121000;
    r = await doCall(session, '/read', { sid: SID, waitMs: 0 });
    assert.match(r.body.e, /not found or expired/);
    assert.equal(sock.closed, true);
  } finally {
    setConnect(null);
  }

  // Connect failure surfaces on open and leaves the sid reusable.
  setConnect(() => ({
    opened: Promise.reject(new Error('connection refused')),
    readable: new ReadableStream(),
    writable: new WritableStream(),
    close: async () => {},
  }));
  try {
    const session = newSession();
    const r = await doCall(session, '/open',
      { sid: SID, host: 'example.com', port: 443 });
    assert.match(r.body.e, /tunnel connect failed: example\.com:443/);
    const r2 = await doCall(session, '/read', { sid: SID, waitMs: 0 });
    assert.match(r2.body.e, /not found or expired/);
  } finally {
    setConnect(null);
  }
});

test('direct fetch timeout returns clear error + signal passed', async () => {
  let sawSignal = false;
  setFetch(async (url, init) => {
    sawSignal = !!init.signal;
    const err = new Error('The operation timed out');
    err.name = 'TimeoutError';
    throw err;
  });
  try {
    const ctx = {
      env: {}, selfHost: 'worker.example',
      outbounds: { direct: { type: 'direct' } }, allowInline: false,
    };
    const r = await h.processOne(
      { u: 'https://slow.example/', m: 'GET', o: 'direct' }, ctx);
    assert.equal(sawSignal, true);
    assert.match(r.e, /direct fetch timed out after 20s: slow\.example/);
  } finally {
    setFetch(async () => { throw new Error('fetch not stubbed in this test'); });
  }
});

test('direct fetch per-item ft raises timeout ceiling (telegram long-poll)', async () => {
  setFetch(async (url, init) => {
    const err = new Error('The operation timed out');
    err.name = 'TimeoutError';
    throw err;
  });
  try {
    const ctx = {
      env: {}, selfHost: 'worker.example',
      outbounds: { direct: { type: 'direct' } }, allowInline: false,
    };
    const r = await h.processOne(
      { u: 'https://venus.web.telegram.org/apiw1', m: 'POST',
        o: 'direct', ft: 55000 }, ctx);
    assert.match(r.e, /direct fetch timed out after 55s: venus\.web\.telegram\.org/);
    // Absurd ft is clamped to 120s, not honored verbatim.
    const r2 = await h.processOne(
      { u: 'https://venus.web.telegram.org/apiw1', m: 'POST',
        o: 'direct', ft: 99999999 }, ctx);
    assert.match(r2.e, /timed out after 120s/);
  } finally {
    setFetch(async () => { throw new Error('fetch not stubbed in this test'); });
  }
});

test('SOCKS5 CONNECT ATYP: domain=3, IPv4=1, IPv6=4 (not VLESS types)', () => {
  // Domain target: VER CMD RSV ATYP=3 len name port
  assert.equal(hex(h.buildSocks5Connect('example.com', 80)),
    '050100' + '03' + '0b' + Buffer.from('example.com').toString('hex') + '0050');
  assert.equal(hex(h.buildSocks5Connect('1.2.3.4', 443)),
    '050100' + '01' + '01020304' + '01bb');
  assert.equal(hex(h.buildSocks5Connect('2001:db8::1', 8080)),
    '050100' + '04' + '20010db8000000000000000000000001' + '1f90');
  assert.equal(h.encodeSocksAddress('example.com').type, 0x03);
  assert.equal(h.encodeSocksAddress('2001:db8::1').type, 0x04);
});

test('VLESS address types stay domain=2, IPv6=3', () => {
  assert.equal(h.encodeVlessAddress('example.com').type, 0x02);
  assert.equal(h.encodeVlessAddress('2001:db8::1').type, 0x03);
  assert.equal(h.encodeVlessAddress('1.2.3.4').type, 0x01);
  const hdr = h.buildVlessHeader(
    '00000000-0000-4000-8000-000000000001', 'example.com', 80);
  assert.equal(hdr[21], 0x02);
});

test('vlessFetchUrl: IP url + domain host rewrites to domain for SNI', () => {
  const r = h.vlessFetchUrl({
    url: 'wss://203.0.113.7:443/ws/abc/cf-direct',
    host: 'edge.example.app',
  });
  assert.equal(r.url.toString(), 'https://edge.example.app/ws/abc/cf-direct');
  assert.equal(r.rewrittenFrom, '203.0.113.7');
  // IPv6 literal too
  const r6 = h.vlessFetchUrl({
    url: 'wss://[2001:db8::1]/ws', host: 'edge.example.app',
  });
  assert.equal(r6.url.hostname, 'edge.example.app');
  assert.equal(r6.rewrittenFrom, '2001:db8::1');
});

test('vlessFetchUrl: domain url unchanged, IP without host unchanged', () => {
  const d = h.vlessFetchUrl({
    url: 'wss://edge.example.app/ws', host: 'edge.example.app',
  });
  assert.equal(d.url.toString(), 'https://edge.example.app/ws');
  assert.equal(d.rewrittenFrom, null);
  const ip = h.vlessFetchUrl({ url: 'wss://203.0.113.7/ws' });
  assert.equal(ip.url.hostname, '203.0.113.7');
  assert.equal(ip.rewrittenFrom, null);
  const ipHost = h.vlessFetchUrl({
    url: 'wss://203.0.113.7/ws', host: '198.51.100.9',
  });
  assert.equal(ipHost.url.hostname, '203.0.113.7');
  assert.equal(ipHost.rewrittenFrom, null);
});

test('validateOutboundDef keeps vless address (display only)', () => {
  const v = h.validateOutboundDef('ro', {
    type: 'vless-ws',
    url: 'wss://edge.example.app/ws/abc',
    uuid: '12345678-1234-4000-8000-123456789abc',
    host: 'edge.example.app',
    address: '203.0.113.7',
  });
  assert.equal(v.error, undefined);
  assert.equal(v.def.address, '203.0.113.7');
  assert.equal(v.def.url, 'wss://edge.example.app/ws/abc');
});

// ── TLS-in-JS (tls-js) ───────────────────────────────────────────────────────
import https from 'node:https';
import net from 'node:net';
import { execSync } from 'node:child_process';
import { mkdtempSync, readFileSync as readFs } from 'node:fs';
import { tmpdir } from 'node:os';
import { Readable, Writable } from 'node:stream';

test('tls-js: ClientHello carries SNI + ALPN http/1.1', async () => {
  const share = {
    group: 0x001d, name: 'x25519', pair: null, pub: new Uint8Array(32).fill(7),
  };
  const hello = h._tls.buildClientHello({
    hostname: 'en.wikipedia.org',
    random: new Uint8Array(32), sessionId: new Uint8Array(32),
    shares: [share],
  });
  const text = Buffer.from(hello).toString('latin1');
  assert.ok(text.includes('en.wikipedia.org'), 'SNI present');
  assert.ok(text.includes('http/1.1'), 'ALPN present');
  assert.equal(hello[0], 1); // client_hello
});

test('tls-js: record encrypt/decrypt round-trip', async () => {
  const suite = h._tls.TLS13_SUITES[0x1301];
  const secret = new Uint8Array(32).fill(3);
  const encKeys = await h._tls.tlsTrafficKeys(suite, secret);
  const decKeys = await h._tls.tlsTrafficKeys(suite, secret);
  const record = await h._tls.tlsRecordEncrypt(
    encKeys, 23, new TextEncoder().encode('hello tls'));
  const { type, data } = await h._tls.tlsRecordDecrypt(
    decKeys, record.slice(0, 5), record.slice(5));
  assert.equal(type, 23);
  assert.equal(new TextDecoder().decode(data), 'hello tls');
});

test('tls-js: HKDF-Expand-Label deterministic + label-sensitive', async () => {
  const suite = h._tls.TLS13_SUITES[0x1301];
  const secret = new Uint8Array(32).fill(9);
  const a = await h._tls.hkdfExpandLabel(suite, secret, 'key', null, 16);
  const b = await h._tls.hkdfExpandLabel(suite, secret, 'key', null, 16);
  const c = await h._tls.hkdfExpandLabel(suite, secret, 'iv', null, 16);
  assert.deepEqual(a, b);
  assert.notDeepEqual(a, c);
  assert.equal(a.length, 16);
});

test('validateOutboundDef tlsVerify option', () => {
  const ok = h.validateOutboundDef('s', {
    type: 'socks5', host: '127.0.0.1', port: 1080, tlsVerify: 'none',
  });
  assert.equal(ok.def.tlsVerify, 'none');
  const bad = h.validateOutboundDef('s', {
    type: 'socks5', host: '127.0.0.1', port: 1080, tlsVerify: 'bogus',
  });
  assert.ok(bad.error);
});

function makeTestCerts(ec = false) {
  const dir = mkdtempSync(join(tmpdir(), 'gnet-tls-'));
  const run = (cmd) => execSync(cmd, { cwd: dir, stdio: 'pipe' });
  const caKey = ec ? 'ec -pkeyopt ec_paramgen_curve:P-256' : 'rsa:2048';
  const leafKey = ec ? 'ec -pkeyopt ec_paramgen_curve:P-256' : 'rsa:2048';
  run(`openssl req -x509 -newkey ${caKey} -keyout ca.key -out ca.crt ` +
      '-days 2 -nodes -subj "/CN=G-net Test CA" ' +
      '-addext basicConstraints=critical,CA:TRUE ' +
      '-addext keyUsage=critical,keyCertSign,cRLSign');
  run(`openssl req -newkey ${leafKey} -keyout leaf.key -out leaf.csr ` +
      '-nodes -subj "/CN=localhost"');
  run('printf "subjectAltName=DNS:localhost,IP:127.0.0.1\\n' +
      'extendedKeyUsage=serverAuth\\n" > leaf.ext');
  run('openssl x509 -req -in leaf.csr -CA ca.crt -CAkey ca.key ' +
      '-CAcreateserial -out leaf.crt -days 2 -extfile leaf.ext');
  return {
    key: readFs(join(dir, 'leaf.key')),
    cert: Buffer.concat([
      readFs(join(dir, 'leaf.crt')), readFs(join(dir, 'ca.crt'))]),
  };
}

test('tls-js: https via SOCKS5 end-to-end, SNI = target', async (t) => {
  const { key, cert } = makeTestCerts();
  let seenSni = null;
  const httpsServer = https.createServer({
    key, cert,
    SNICallback: (servername, cb) => { seenSni = servername; cb(null, undefined); },
  }, (req, res) => {
    res.writeHead(200, { 'Content-Type': 'text/plain' });
    res.end('hello over js tls');
  });
  await new Promise((r) => httpsServer.listen(0, '127.0.0.1', r));
  const httpsPort = httpsServer.address().port;
  t.after(() => httpsServer.close());

  // Fake SOCKS5: no-auth, CONNECT domain -> dial the https server.
  const socksServer = net.createServer((client) => {
    let stage = 0;
    let buf = Buffer.alloc(0);
    client.on('data', (chunk) => {
      if (stage === 2) return; // piping
      buf = Buffer.concat([buf, chunk]);
      if (stage === 0) {
        if (buf.length < 2 + buf[1]) return;
        client.write(Buffer.from([5, 0]));
        buf = buf.slice(2 + buf[1]);
        stage = 1;
      }
      if (stage === 1 && buf.length >= 4) {
        const atyp = buf[3];
        let off = 4;
        if (atyp === 3) off += 1 + buf[4];
        else if (atyp === 1) off += 4;
        else if (atyp === 4) off += 16;
        if (buf.length < off + 2) return;
        const rest = buf.slice(off + 2);
        stage = 2;
        const upstream = net.connect(httpsPort, '127.0.0.1', () => {
          client.write(Buffer.from([5, 0, 0, 1, 127, 0, 0, 1, 0, 0]));
          if (rest.length) upstream.write(rest);
          client.pipe(upstream);
          upstream.pipe(client);
        });
        upstream.on('error', () => client.destroy());
      }
    });
    client.on('error', () => {});
  });
  await new Promise((r) => socksServer.listen(0, '127.0.0.1', r));
  const socksPort = socksServer.address().port;
  t.after(() => socksServer.close());

  setConnect(({ hostname, port }) => {
    const sock = net.connect(port, hostname);
    return {
      readable: Readable.toWeb(sock),
      writable: Writable.toWeb(sock),
      close: async () => { sock.destroy(); },
    };
  });
  t.after(() => setConnect(null));

  const norm = {
    url: new URL(`https://localhost:${httpsPort}/`),
    method: 'GET', headers: {}, bodyBytes: null, follow: true,
  };
  const outbound = { type: 'socks5', host: '127.0.0.1', port: socksPort };
  const result = await h.viaSocketProxy(
    norm, outbound, { selfHost: 'worker.example' }, 0);
  assert.equal(result.s, 200);
  assert.equal(
    Buffer.from(result.b, 'base64').toString(), 'hello over js tls');
  assert.equal(seenSni, 'localhost');

  // SAN mismatch must fail in chain mode.
  const badNorm = {
    ...norm, url: new URL(`https://wrong.local:${httpsPort}/`),
  };
  await assert.rejects(
    h.viaSocketProxy(badNorm, outbound, { selfHost: 'worker.example' }, 0),
    /tls-js: certificate SAN mismatch/);
});

test('tls-js: ECDSA cert chain + CertificateVerify', async (t) => {
  const { key, cert } = makeTestCerts(true);
  const server = https.createServer({ key, cert }, (req, res) => {
    res.writeHead(200, { 'Content-Type': 'text/plain' });
    res.end('ec ok');
  });
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  t.after(() => server.close());
  const port = server.address().port;
  // Direct transport (no proxy): tlsConnect over a plain TCP socket.
  const sock = net.connect(port, '127.0.0.1');
  await new Promise((r) => sock.once('connect', r));
  const reader = new (class {
    constructor() { this.buf = Buffer.alloc(0); this.waiters = []; 
      sock.on('data', (c) => { this.buf = Buffer.concat([this.buf, c]); this.pump(); }); }
    pump() { while (this.waiters.length && this.buf.length >= this.waiters[0].n) {
      const w = this.waiters.shift(); const out = this.buf.slice(0, w.n);
      this.buf = this.buf.slice(w.n); w.resolve(new Uint8Array(out)); } }
    readExact(n) { return new Promise((resolve) => { this.waiters.push({ n, resolve }); this.pump(); }); }
  })();
  const tls = await h._tls.tlsConnect(
    { readExact: (n) => reader.readExact(n),
      write: async (b) => { sock.write(b); } },
    'localhost', {});
  await tls.write(new TextEncoder().encode(
    'GET / HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n'));
  const body = await tls.readToEnd(1024 * 1024);
  assert.match(new TextDecoder().decode(body), /ec ok/);
  sock.destroy();
});


// TLS 1.2-only servers (observed: some venus.web.telegram.org edges
// answer a 1.3-only ClientHello with alert protocol_version).
async function tls12RoundTrip(t, ec, ciphers) {
  const { key, cert } = makeTestCerts(ec);
  const server = https.createServer({
    key, cert, minVersion: 'TLSv1.2', maxVersion: 'TLSv1.2', ciphers,
  }, (req, res) => {
    const chunks = [];
    req.on('data', (c) => chunks.push(c));
    req.on('end', () => {
      res.writeHead(200, { 'Content-Type': 'application/octet-stream' });
      res.end(Buffer.concat(chunks));
    });
  });
  await new Promise((r) => server.listen(0, '127.0.0.1', r));
  t.after(() => server.close());
  const port = server.address().port;
  const sock = net.connect(port, '127.0.0.1');
  await new Promise((r) => sock.once('connect', r));
  t.after(() => sock.destroy());
  const reader = new (class {
    constructor() { this.buf = Buffer.alloc(0); this.waiters = [];
      sock.on('data', (c) => { this.buf = Buffer.concat([this.buf, c]); this.pump(); }); }
    pump() { while (this.waiters.length && this.buf.length >= this.waiters[0].n) {
      const w = this.waiters.shift(); const out = this.buf.slice(0, w.n);
      this.buf = this.buf.slice(w.n); w.resolve(new Uint8Array(out)); } }
    readExact(n) { return new Promise((resolve) => { this.waiters.push({ n, resolve }); this.pump(); }); }
  })();
  const tls = await h._tls.tlsConnect(
    { readExact: (n) => reader.readExact(n),
      write: async (b) => { sock.write(b); } },
    'localhost', {});
  assert.equal(tls.version, '1.2');
  const packet = Buffer.from([0x00, 0xff, 0x10, 0x80, 0x7f, 0x00, 0x01]);
  await tls.write(new TextEncoder().encode(
    'POST /apiw1 HTTP/1.1\r\nHost: localhost\r\n' +
    'Content-Type: application/x-www-form-urlencoded\r\n' +
    'Accept-Encoding: identity\r\n' +
    `Content-Length: ${packet.length}\r\nConnection: close\r\n\r\n`));
  await tls.write(new Uint8Array(packet));
  const body = Buffer.from(await tls.readToEnd(1024 * 1024));
  assert.ok(body.includes(packet), 'binary packet echoed over TLS 1.2');
}

test('tls-js: TLS 1.2 fallback, ECDHE-RSA-AES128-GCM-SHA256', async (t) => {
  await tls12RoundTrip(t, false, 'ECDHE-RSA-AES128-GCM-SHA256');
});

test('tls-js: TLS 1.2 fallback, ECDHE-ECDSA-AES256-GCM-SHA384', async (t) => {
  await tls12RoundTrip(t, true, 'ECDHE-ECDSA-AES256-GCM-SHA384');
});

test('tls-js: ClientHello offers TLS 1.3 and 1.2 + 1.2 GCM suites', async () => {
  const share = {
    group: 0x001d, name: 'x25519', pair: null, pub: new Uint8Array(32).fill(7),
  };
  const hello = Buffer.from(h._tls.buildClientHello({
    hostname: 'venus.web.telegram.org',
    random: new Uint8Array(32), sessionId: new Uint8Array(32),
    shares: [share],
  }));
  // supported_versions ext (002b) listing 0304,0303; 1.2 suites present.
  assert.ok(hello.includes(Buffer.from([0x00, 0x2b, 0x00, 0x05, 0x04, 0x03, 0x04, 0x03, 0x03])));
  for (const suite of [0xc02f, 0xc02b, 0xc030, 0xc02c]) {
    assert.ok(hello.includes(Buffer.from([suite >> 8, suite & 0xff])),
      `suite ${suite.toString(16)} offered`);
  }
});

test('range forwarding: Range header kept, 206 + Content-Range preserved', async () => {
  // Downloader path A relies on this end to end.
  const norm = h.normalizeItem(
    { u: 'https://example.com/big.zip',
      h: { Range: 'bytes=4194304-8388607',
           'Accept-Encoding': 'identity' } },
    new URL('https://example.com/big.zip'));
  assert.equal(norm.headers.Range, 'bytes=4194304-8388607');

  let sawRange = null;
  setFetch(async (url, init) => {
    sawRange = init.headers.Range;
    const body = new Uint8Array([1, 2, 3, 4]);
    return {
      status: 206,
      headers: {
        forEach: (fn) => {
          fn('bytes 4194304-4194307/10485760', 'content-range');
          fn('4', 'content-length');
          fn('bytes', 'accept-ranges');
        },
        getSetCookie: () => [],
      },
      arrayBuffer: async () => body.buffer,
    };
  });
  try {
    const ctx = {
      env: {}, selfHost: 'worker.example',
      outbounds: { direct: { type: 'direct' } }, allowInline: false,
    };
    const r = await h.processOne(
      { u: 'https://example.com/big.zip', m: 'GET', o: 'direct',
        h: { Range: 'bytes=4194304-8388607' } }, ctx);
    assert.equal(sawRange, 'bytes=4194304-8388607');
    assert.equal(r.s, 206);
    assert.equal(r.h['content-range'], 'bytes 4194304-4194307/10485760');
    assert.equal(Buffer.from(r.b, 'base64').length, 4);
  } finally {
    setFetch(async () => { throw new Error('fetch not stubbed in this test'); });
  }
});

// ── Mock VLESS-WS server (fake fetch Upgrade + fake WebSocket) ──────────────
function mockVlessServer(onFirstMessage) {
  const listeners = {};
  const sent = [];
  const sentRaw = [];
  const ws = {
    accept() {},
    addEventListener: (n, fn) => { (listeners[n] ??= []).push(fn); },
    send(bytes) {
      sentRaw.push(bytes);
      sent.push(new Uint8Array(bytes));
      if (sent.length === 1) queueMicrotask(() => onFirstMessage(api, sent));
    },
    close() {},
  };
  const api = {
    sent,
    sentRaw,
    emit(bytes) {
      const buf = new Uint8Array(bytes);
      for (const fn of listeners.message ?? [])
        fn({ data: buf.buffer.slice(buf.byteOffset, buf.byteOffset + buf.length) });
    },
    emitBlob(bytes) {
      // Cloudflare Workers default: binary WS messages arrive as Blob.
      for (const fn of listeners.message ?? [])
        fn({ data: new Blob([new Uint8Array(bytes)]) });
    },
    close(code = 1000, reason = '') {
      for (const fn of listeners.close ?? []) fn({ code, reason });
    },
  };
  setFetch(async () => ({ status: 101, webSocket: ws }));
  return api;
}
const vlessNorm = () => h.normalizeItem(
  { u: 'http://example.com/', m: 'GET', r: false },
  new URL('http://example.com/'));
const vlessOut = { type: 'vless-ws', url: 'wss://v.example/ws',
  uuid: '12345678-1234-4000-8000-123456789abc', host: 'v.example' };
const httpOk = new TextEncoder().encode(
  'HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok');

test('vless-ws mock: header own message, correct response', async () => {
  const srv = mockVlessServer((api) => {
    api.emit(new Uint8Array([0, 0, ...httpOk]));
    api.close();
  });
  const r = await h.viaVlessWs(vlessNorm(), vlessOut, { selfHost: 'x' }, 0);
  assert.equal(r.s, 200);
  // First WS message is exactly the VLESS header (no payload coalesced):
  // 1+16+1+1+2+1+1+11 = 34 for example.com:80.
  assert.equal(srv.sent[0].length, 34);
  assert.equal(srv.sent[0][0], 0);
  assert.match(new TextDecoder().decode(srv.sent[1]), /^GET \/ HTTP\/1\.1/);
});

test('vless-ws mock: split response header + addons', async () => {
  mockVlessServer(async (api) => {
    api.emit(new Uint8Array([0]));            // version alone
    api.emit(new Uint8Array([3, 1, 2]));      // addon len 3, 2 addon bytes
    api.emit(new Uint8Array([3, ...httpOk])); // last addon + response
    api.close();
  });
  const r = await h.viaVlessWs(vlessNorm(), vlessOut, { selfHost: 'x' }, 0);
  assert.equal(r.s, 200);
});

test('vless-ws mock: 13-byte text rejection is diagnosed', async () => {
  mockVlessServer((api) => {
    api.emit(new TextEncoder().encode('Unauthorized\n')); // 13 bytes
    api.close(1000);
  });
  await assert.rejects(
    h.viaVlessWs(vlessNorm(), vlessOut, { selfHost: 'x' }, 0),
    /bad response version 85.*ascii="Unauthorized\."/);
});

test('vless-ws mock: header ok then close -> stage+hex in error', async () => {
  mockVlessServer((api) => {
    api.emit(new Uint8Array([0, 0]));
    api.close(1000);
  });
  const r = await h.viaVlessWs(vlessNorm(), vlessOut, { selfHost: 'x' }, 0);
  assert.match(r.e, /at target response \(2 bytes, first bytes hex=0000/);
  assert.match(r.e, /ws closed code=1000/);
});

test('vless-ws mock: Blob-delivered response parses (CF default)', async () => {
  const srv = mockVlessServer((api) => {
    api.emitBlob(new Uint8Array([0, 0, ...httpOk]));
    api.close();
  });
  const r = await h.viaVlessWs(vlessNorm(), vlessOut, { selfHost: 'x' }, 0);
  assert.equal(r.s, 200);
  // Sent payloads are exact ArrayBuffers, never Blob/stringified objects.
  for (const raw of srv.sentRaw) {
    assert.ok(raw instanceof ArrayBuffer,
      `sent payload must be ArrayBuffer, got ${typeof raw}`);
  }
});
