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
           'const connect = globalThis.__connectStub;')
  .replace(/^export default \{/m, 'const __defaultExport = {');

const sandbox = {
  module: { exports: {} },
  console,
  TextEncoder, TextDecoder, URL, Set, Map, Promise, Uint8Array, ArrayBuffer,
  btoa, atob, setTimeout, clearTimeout,
  fetch: async () => { throw new Error('fetch not stubbed in this test'); },
  Response: class { constructor(body, init) { this.body = body; this.status = init?.status; } },
  __connectStub: () => { throw new Error('connect not stubbed in this test'); },
};
sandbox.globalThis = sandbox;
vm.createContext(sandbox);
vm.runInContext(src, sandbox, { filename: 'worker.js' });
const h = sandbox.module.exports;
// The worker resolves `fetch` from its global at call time, so tests can
// swap the stub on the sandbox object.
const setFetch = (fn) => { sandbox.fetch = fn; };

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
  // CONNECT example.com:443
  assert.equal(hex(h.buildSocks5Connect('example.com', 443)),
    '050100' + '02' + '0b' + Buffer.from('example.com').toString('hex') + '01bb');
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
