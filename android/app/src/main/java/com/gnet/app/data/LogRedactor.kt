package com.gnet.app.data

/**
 * Central log redactor, applied at the single log sink
 * ([LogStore.log], plus [StatsStore.onError] which surfaces the
 * same text in the UI) so every current and future log call is
 * safe without callers having to remember to mask anything.
 * That matters because most log lines interpolate `e.message`,
 * and exception text routinely embeds the failing URL, header
 * or credential; Python/Telethon logs reach the same sink via
 * the bridge (`_bridge.log` -> TelegramManager.log -> LogStore).
 *
 * Covered: AUTH_KEY / api keys & hashes, access/refresh/auth
 * tokens, session strings & ids, passwords, secrets, cookies,
 * Authorization/Bearer/Basic values, private keys, URLs with
 * userinfo or sensitive query/fragment params, Apps Script
 * deployment ids, known token shapes (JWT, GitHub, Google,
 * sk-*, Slack, Telegram bot), UUIDs (VLESS etc.), phone numbers
 * (international + Iranian mobile), OTP codes, and long opaque
 * base64/hex blobs (Telethon session strings).
 *
 * Deliberately kept for debugging: hosts, IPs, ports, paths,
 * non-sensitive query params, HTTP statuses, model/file names,
 * truncated ids (`sid=abcd1234`, masked script ids), commit
 * SHAs, and prose like "auth ready" / "token expired" /
 * "keys=result,error" (a sensitive key only redacts when a
 * `=`/`:` value actually follows it).
 *
 * Rules run in order, most specific first. Keep patterns
 * JS-compatible and one per line: test/log_redactor_fixture.mjs
 * extracts them from this file and runs the fixtures against
 * the real patterns (no JDK/kotlinc in the dev environment).
 */
object LogRedactor {

    private val rules: List<Pair<Regex, String>> = listOf(
        // PEM private key block (possibly multi-line).
        Regex("""(?s)-----BEGIN [A-Z ]*PRIVATE KEY-----.*?-----END [A-Z ]*PRIVATE KEY-----""") to "[redacted-private-key]",
        Regex("""-----BEGIN [A-Z ]*PRIVATE KEY-----[A-Za-z0-9+/=\s]{20,}""") to "[redacted-private-key]",
        // Whole header value to end of line (cookies carry many pairs).
        Regex("""(?i)\b(authorization|proxy-authorization|cookie|set-cookie)\s*[:=]\s*[^\n]+""") to "$1: [redacted]",
        Regex("""(?i)\b(Bearer|Basic)\s+[A-Za-z0-9._~+/=-]{8,}""") to "$1 [redacted]",
        // URL userinfo: scheme://user:pass@host, vless://uuid@host,
        // ss://base64@host. Host/path URLs without userinfo don't match
        // (the value class excludes '/').
        Regex("""\b([A-Za-z][A-Za-z0-9+.-]{1,30}://)[^\s/@:]+(?::[^\s/@]*)?@""") to "$1[redacted]@",
        // Phone as a named field, value may contain separators/spaces.
        Regex("""(?i)\b(phone|msisdn|mobile)\s*[:=]\s*\+?[\d][\d\s().-]{6,}\d""") to "$1=[redacted]",
        // Sensitive query/fragment params; other params stay visible.
        Regex("""(?i)([#?&](?:key|code|auth|sig|signature|token|access_token|refresh_token|api_key|apikey|auth_key|password|secret|session|hash|otp|pin|credential|private_key)=)[^&\s#]+""") to "$1[redacted]",
        // Sensitive key=value / key: value / "key": "value" (JSON).
        // Bare values stop at & and # so a URL's other params survive;
        // token-shaped remainders are still caught by the rules below.
        Regex("""(?i)(["']?\b(?:auth[_-]?key|api[_-]?key|api[_-]?hash|access[_-]?token|refresh[_-]?token|id[_-]?token|auth[_-]?token|session[_-]?string|session[_-]?id|phone[_-]?code[_-]?hash|phone[_-]?code|client[_-]?secret|private[_-]?key|secret[_-]?key|secret|password|passwd|pwd|token|session|cookie|x-api-key|x-auth-key|x-access-token|apikey|cf[_-]?api[_-]?token|github[_-]?token|bot[_-]?token|otp|verification[_-]?code|login[_-]?code|phone|msisdn|mobile)["']?\s*[:=]\s*)(?:"[^"\n]*"|'[^'\n]*'|[^\s,;}\]\)&#]+)""") to "$1[redacted]",
        // Very specific keys with a bare space-separated value
        // (config dumps). Prose like "session string invalid" or
        // "access token expired" cannot match: no space in the key.
        Regex("""(?i)\b(auth[_-]?key|api[_-]?hash|session[_-]?string|access[_-]?token|refresh[_-]?token)(\s+)[A-Za-z0-9._~+/=-]{8,}""") to "$1$2[redacted]",
        Regex("""(?i)\b(otp|verification code|phone code|login code|one-time code)(\s*(?:is|:|=)\s*)\d{4,8}\b""") to "$1$2[redacted]",
        // Known token shapes, wherever they appear.
        Regex("""\b(?:eyJ[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{10,}\.[A-Za-z0-9_-]{5,}|gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|AIza[A-Za-z0-9_-]{30,}|ya29\.[A-Za-z0-9._-]{20,}|sk-(?:ant-|proj-)?[A-Za-z0-9_-]{20,}|gsk_[A-Za-z0-9]{20,}|hf_[A-Za-z0-9]{20,}|xox[baprs]-[A-Za-z0-9-]{10,}|AKfyc[A-Za-z0-9_-]{20,}|\d{6,}:[A-Za-z0-9_-]{30,})\b""") to "[redacted]",
        Regex("""(?i)\b[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\b""") to "[redacted-uuid]",
        // Full tunnel session id; the truncated sid=abcd1234 form
        // already used in logs stays.
        Regex("""(?i)\b(sid\s*=\s*)[A-Za-z0-9_-]{16,}""") to "$1[redacted]",
        // Phone numbers: contiguous international, grouped
        // international, Iranian mobile (bare or grouped).
        Regex("""\+\d{7,15}\b""") to "[redacted-phone]",
        Regex("""\+\d{1,3}(?:[\s.-]\(?\d{2,4}\)?){2,4}\b""") to "[redacted-phone]",
        Regex("""\b09\d{9}\b""") to "[redacted-phone]",
        Regex("""\b09\d\d[\s-]\d{3}[\s-]\d{4}\b""") to "[redacted-phone]",
        // Long hex (keys/hashes; a 40-char commit SHA survives) and
        // long opaque base64url/base64 blobs (session strings).
        Regex("""\b[0-9a-fA-F]{64,}\b""") to "[redacted]",
        Regex("""\b(?=[A-Za-z0-9_-]*\d)(?=[A-Za-z0-9_-]*[A-Za-z])[A-Za-z0-9_-]{72,}={0,2}""") to "[redacted]",
        Regex("""\b(?=[A-Za-z0-9+/]*\d)(?=[A-Za-z0-9+/]*[A-Za-z])[A-Za-z0-9+/]{72,}={1,2}""") to "[redacted]",
    )

    fun redact(input: String): String {
        if (input.isEmpty()) return input
        var out = input
        for ((pattern, replacement) in rules) {
            out = pattern.replace(out, replacement)
        }
        return out
    }
}
