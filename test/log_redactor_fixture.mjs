// LogRedactor fixtures. No JDK/kotlinc in the dev environment, so
// this extracts the real regex rules from LogRedactor.kt (kept
// JS-compatible, one per line) and runs them in order, exactly as
// LogRedactor.redact does. Run: node test/log_redactor_fixture.mjs
import { readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const root = join(dirname(fileURLToPath(import.meta.url)), "..");
const kt = readFileSync(
  join(root, "android/app/src/main/java/com/gnet/app/data/LogRedactor.kt"),
  "utf8",
);
const runtime = readFileSync(
  join(root, "android/app/src/main/java/com/gnet/app/data/Runtime.kt"),
  "utf8",
);

const rules = [];
for (const m of kt.matchAll(/Regex\("""(.*?)"""\)\s+to\s+"((?:[^"\\]|\\.)*)"/gs)) {
  let [, pattern, replacement] = m;
  let flags = "g";
  // Kotlin inline flags -> JS flags (only ever at pattern start).
  pattern = pattern.replace(/^\(\?([is]+)\)/, (_, f) => {
    flags += f;
    return "";
  });
  rules.push([new RegExp(pattern, flags), replacement]);
}
if (rules.length < 10) throw new Error(`only ${rules.length} rules extracted`);

const redact = (s) => rules.reduce((out, [re, rep]) => out.replace(re, rep), s);

let pass = 0;
const failures = [];
function secretGone(label, input, secret, mustKeep = []) {
  const out = redact(input);
  const ok =
    !out.includes(secret) &&
    out.includes("[redacted") &&
    mustKeep.every((k) => out.includes(k));
  if (ok) pass++;
  else failures.push(`${label}\n  in:  ${input}\n  out: ${out}`);
}
function unchanged(label, input) {
  const out = redact(input);
  if (out === input) pass++;
  else failures.push(`${label} (benign line altered)\n  in:  ${input}\n  out: ${out}`);
}

// --- secrets must not survive ---
secretGone("AUTH_KEY=", "relay AUTH_KEY=FakeAuthKey123456 failed", "FakeAuthKey123456", ["relay", "failed"]);
secretGone("auth_key json", '{"auth_key":"FakeJsonKey987","op":"fetch"}', "FakeJsonKey987", ['"op":"fetch"']);
secretGone("api_hash space", "start api_hash 0123456789abcdef0123456789abcdef ok", "0123456789abcdef0123456789abcdef");
secretGone("password colon", "login failed password: hunter2fake", "hunter2fake");
secretGone("session string kv", "session=1BVtsOKFakeSessionStringValue0123456789", "1BVtsOKFakeSessionStringValue0123456789");
secretGone(
  "telethon session bare",
  "import " + "1BVtsOKFake".repeat(12) + "abc123",
  "1BVtsOKFake".repeat(4),
);
secretGone("bearer", "GET /x Authorization: Bearer FakeBearerToken123", "FakeBearerToken123");
secretGone("bearer bare", "header Bearer FakeBearerToken123 rejected", "FakeBearerToken123", ["rejected"]);
secretGone("cookie", "Cookie: sessionid=FakeCookieVal; csrftoken=FakeCsrfVal", "FakeCsrfVal");
secretGone("url userinfo", "POST https://user:FakePass99@example.com/path failed", "FakePass99", ["example.com/path"]);
secretGone(
  "url key param",
  "GET https://api.example.com/v1?key=FakeQueryKey123&page=2 -> HTTP 403",
  "FakeQueryKey123",
  ["page=2", "HTTP 403"],
);
secretGone(
  "url fragment token",
  "redirect https://example.com/cb#access_token=FakeFragToken123&state=ok",
  "FakeFragToken123",
  ["state=ok"],
);
secretGone(
  "apps script url",
  "script https://script.google.com/macros/s/AKfycFakeDeploymentId0123456789abcd/exec failed",
  "AKfycFakeDeploymentId0123456789abcd",
  ["script.google.com"],
);
secretGone(
  "vless link",
  "config vless://123e4567-e89b-12d3-a456-426614174000@host.example:443?security=tls#name",
  "123e4567-e89b-12d3-a456-426614174000",
  ["host.example:443"],
);
secretGone("bare uuid", "outbound 123e4567-e89b-12d3-a456-426614174000 saved", "123e4567-e89b-12d3-a456-426614174000");
secretGone("jwt", "token eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.FakeSignature123 expired", "FakeSignature123");
secretGone("github token", "gh auth ghp_FakeGithubToken0123456789abcd failed", "ghp_FakeGithubToken0123456789abcd");
secretGone("google api key", "key AIzaFakeGoogleApiKey0123456789abcde rejected", "AIzaFakeGoogleApiKey0123456789abcde");
secretGone("sk key", "ai sk-proj-FakeOpenAiKey0123456789abcd HTTP 401", "sk-proj-FakeOpenAiKey0123456789abcd");
secretGone("bot token", "bot 123456789:AAFakeBotToken0123456789abcdefghij send failed", "AAFakeBotToken0123456789abcdefghij");
secretGone("phone intl grouped", "send_code +98 912 345 6789 flood", "912 345 6789", ["flood"]);
secretGone("phone intl bare", "send_code +989123456789 flood", "+989123456789");
secretGone("phone field spaced", "phone=+98 912 345 6789 retry", "912 345 6789", ["retry"]);
secretGone("phone iranian", "contact 09123456789 added", "09123456789");
secretGone("otp", "verification code is 482913 for login", "482913");
secretGone("phone_code_hash", "phone_code_hash=FakeCodeHash0123456789 wait", "FakeCodeHash0123456789");
secretGone("full sid", "open host:443 sid=FakeFullSessionId0123456789", "FakeFullSessionId0123456789", ["host:443"]);
secretGone(
  "pem",
  "key -----BEGIN PRIVATE KEY-----\nFakePemBody0123456789\n-----END PRIVATE KEY----- loaded",
  "FakePemBody0123456789",
);
secretGone("long hex", "hash " + "ab12cd34".repeat(8) + " mismatch", "ab12cd34".repeat(4));

// --- benign log lines must pass through byte-identical ---
unchanged("packet line", "packet dc=2 endpoint=https://worker.example.dev outbound=direct up=512B down=1024B 38ms");
unchanged("truncated sid", "open api.telegram.org:443 sid=abcd1234");
unchanged("masked script", "script AKfyc…x9y8z7 blacklisted 10m (HTTP 403)");
unchanged("auth prose", "auth ready");
unchanged("token prose", "token expired, refreshing");
unchanged("keys list", "moondream empty reply (HTTP 200, 123B) keys=result,error");
unchanged("ai line", "POST https://api.cloudflare.com/client/v4/accounts/abc123/ai/run/@cf/meta/llama-3 -> HTTP 200 (456B, relay)");
unchanged("google ip", "auto-detected googleIp=142.250.72.14");
unchanged("commit sha", "update at commit 0123456789abcdef0123456789abcdef01234567 done");
unchanged("timestamp+host", "12:03:45 [proxy] GET example.com:443 failed: timeout after 5000ms");
unchanged("filename", "completed report-2027-01-02-final.pdf");
unchanged("perf", "[perf] tab switch vpn->logs (prev tab 1234ms)");
unchanged("session prose", "session string invalid, paste again");
unchanged("password prose", "password needed to continue");
unchanged("version", "Sitra v0.22.0 build 61, telethon import 812ms");

// --- sink wiring ---
for (const [label, needle] of [
  ["LogStore redacts message", "val message = LogRedactor.redact(message)"],
  ["LogStore redacts tag", "val tag = LogRedactor.redact(tag)"],
  ["StatsStore.onError redacts", "val safe = LogRedactor.redact(message)"],
]) {
  if (runtime.includes(needle)) pass++;
  else failures.push(`wiring: ${label} not found in Runtime.kt`);
}
// Redaction must precede dedupe/storage in LogStore.log.
const logFn = runtime.slice(runtime.indexOf("fun log(tag: String"));
if (logFn.indexOf("LogRedactor.redact") < logFn.indexOf("recent[key]")) pass++;
else failures.push("wiring: redaction does not precede dedupe storage");

if (failures.length) {
  console.error(`FAIL ${failures.length}, pass ${pass}\n` + failures.join("\n"));
  process.exit(1);
}
console.log(`OK ${pass} checks (${rules.length} rules extracted from LogRedactor.kt)`);
