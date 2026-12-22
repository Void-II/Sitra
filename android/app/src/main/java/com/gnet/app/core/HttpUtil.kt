package com.gnet.app.core

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream

data class HttpRequest(
    val method: String,
    val target: String,               // path or absolute URL
    val version: String,
    val headers: LinkedHashMap<String, String>,
    val body: ByteArray,
) {
    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, true) }?.value
}

data class HttpResponse(
    val status: Int,
    val reason: String,
    val headers: LinkedHashMap<String, String>,
    val body: ByteArray,
)

object HttpUtil {

    private val HOP_BY_HOP = setOf(
        "connection", "proxy-connection", "keep-alive", "te", "trailer",
        "transfer-encoding", "upgrade", "proxy-authorization",
    )

    /** Read one HTTP request (headers + body per Content-Length / chunked).
     *  Returns null on clean EOF before a request line. */
    fun readRequest(input: BufferedInputStream): HttpRequest? {
        val line = readLine(input) ?: return null
        if (line.isBlank()) return readRequest(input)
        val parts = line.split(' ', limit = 3)
        if (parts.size < 2) return null
        val headers = readHeaders(input)
        val body = readBody(input, headers, isResponse = false, status = 0)
        return HttpRequest(
            parts[0].uppercase(), parts[1],
            parts.getOrElse(2) { "HTTP/1.1" }, headers, body,
        )
    }

    fun readResponse(input: BufferedInputStream, requestMethod: String = "GET"): HttpResponse? {
        val line = readLine(input) ?: return null
        if (line.isBlank()) return readResponse(input, requestMethod)
        val parts = line.split(' ', limit = 3)
        val status = parts.getOrNull(1)?.toIntOrNull() ?: return null
        val headers = readHeaders(input)
        val body = if (requestMethod == "HEAD" || status in 100..199 ||
            status == 204 || status == 304
        ) ByteArray(0) else readBody(input, headers, isResponse = true, status = status)
        return HttpResponse(status, parts.getOrElse(2) { "" }, headers, body)
    }

    private fun readHeaders(input: BufferedInputStream): LinkedHashMap<String, String> {
        val headers = LinkedHashMap<String, String>()
        while (true) {
            val line = readLine(input) ?: break
            if (line.isEmpty()) break
            val idx = line.indexOf(':')
            if (idx <= 0) continue
            val name = line.substring(0, idx).trim()
            val value = line.substring(idx + 1).trim()
            // Merge repeats (e.g. Cookie) with ", " except Set-Cookie.
            val existing = headers.entries
                .firstOrNull { it.key.equals(name, true) }
            if (existing != null && !name.equals("set-cookie", true)) {
                headers[existing.key] = existing.value + ", " + value
            } else {
                headers[name] = value
            }
        }
        return headers
    }

    private fun readBody(
        input: BufferedInputStream,
        headers: Map<String, String>,
        isResponse: Boolean,
        status: Int,
    ): ByteArray {
        val te = headerOf(headers, "transfer-encoding")?.lowercase().orEmpty()
        if (te.contains("chunked")) return readChunked(input)
        val len = headerOf(headers, "content-length")?.toLongOrNull()
        if (len != null) return readExactly(input, len)
        // Responses without length are delimited by connection close.
        if (isResponse) return input.readBytes()
        return ByteArray(0)
    }

    private fun readChunked(input: BufferedInputStream): ByteArray {
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readLine(input) ?: break
            val size = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: break
            if (size == 0) {
                // Trailer headers until blank line.
                while (true) {
                    val t = readLine(input)
                    if (t.isNullOrEmpty()) break
                }
                break
            }
            out.write(readExactly(input, size.toLong()))
            readLine(input) // trailing CRLF
        }
        return out.toByteArray()
    }

    fun readExactly(input: InputStream, count: Long): ByteArray {
        val out = ByteArrayOutputStream()
        var remaining = count
        val buf = ByteArray(16 * 1024)
        while (remaining > 0) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), remaining).toInt())
            if (n < 0) break
            out.write(buf, 0, n)
            remaining -= n
        }
        return out.toByteArray()
    }

    fun readLine(input: InputStream): String? {
        val out = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b < 0) return if (out.size() == 0) null else out.toString("ISO-8859-1")
            if (b == '\n'.code) {
                val s = out.toString("ISO-8859-1")
                return if (s.endsWith('\r')) s.dropLast(1) else s
            }
            out.write(b)
            prev = b
            if (out.size() > 64 * 1024) return out.toString("ISO-8859-1")
        }
    }

    fun headerOf(headers: Map<String, String>, name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, true) }?.value

    /** Headers safe to forward upstream / downstream. */
    fun scrub(headers: Map<String, String>, dropHost: Boolean = false):
        LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        for ((k, v) in headers) {
            val lk = k.lowercase()
            if (lk in HOP_BY_HOP) continue
            if (lk == "content-length") continue
            if (dropHost && lk == "host") continue
            out[k] = v
        }
        return out
    }

    fun writeResponse(
        out: OutputStream,
        resp: HttpResponse,
        keepAlive: Boolean,
        requestMethod: String = "GET",
    ) {
        val noBody = resp.status == 204 || resp.status == 304 ||
            resp.status in 100..199
        val headOnly = requestMethod.equals("HEAD", true)
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(resp.status).append(' ')
            .append(resp.reason.ifBlank { reasonFor(resp.status) }).append("\r\n")
        for ((k, v) in scrub(resp.headers)) {
            // Content-Encoding must match the actual body: relay legs
            // may decompress upstream while keeping the header, and
            // Chrome then gunzips plain HTML -> blank page. gzip is
            // verifiable by magic bytes; anything else claiming an
            // encoding we cannot verify is dropped only for gzip
            // mismatch (accept-encoding is normalized to gzip in
            // dispatch, so br/zstd should not arrive).
            if (k.equals("content-encoding", true) &&
                v.contains("gzip", true) && !isGzip(resp.body)
            ) continue
            if (k.equals("set-cookie", true)) {
                // Worker/Code.gs fold multiple cookies with '\n';
                // emit one header line per cookie. A raw embedded
                // newline would corrupt the response head.
                for (cookie in v.split('\n')) {
                    val c = cookie.trim()
                    if (c.isNotEmpty()) {
                        sb.append(k).append(": ").append(c).append("\r\n")
                    }
                }
            } else {
                // No raw CR/LF in header values, ever.
                val clean = v.replace(Regex("[\r\n]+"), " ").trim()
                sb.append(k).append(": ").append(clean).append("\r\n")
            }
        }
        // Content-Length always recomputed from the actual body
        // (scrub already dropped upstream content-length / TE).
        sb.append("Content-Length: ")
            .append(if (noBody) 0 else resp.body.size).append("\r\n")
        sb.append("Connection: ").append(if (keepAlive) "keep-alive" else "close").append("\r\n")
        sb.append("\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        if (!noBody && !headOnly && resp.body.isNotEmpty()) {
            out.write(resp.body)
        }
        out.flush()
    }

    private fun isGzip(body: ByteArray): Boolean =
        body.size >= 2 &&
            body[0] == 0x1f.toByte() && body[1] == 0x8b.toByte()

    fun writeSimple(out: OutputStream, status: Int, text: String) {
        writeResponse(
            out,
            HttpResponse(
                status, reasonFor(status),
                linkedMapOf("Content-Type" to "text/plain; charset=utf-8"),
                text.toByteArray(Charsets.UTF_8),
            ),
            keepAlive = false,
        )
    }

    fun reasonFor(status: Int): String = when (status) {
        200 -> "OK"; 201 -> "Created"; 204 -> "No Content"
        301 -> "Moved Permanently"; 302 -> "Found"; 304 -> "Not Modified"
        307 -> "Temporary Redirect"; 308 -> "Permanent Redirect"
        400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"
        404 -> "Not Found"; 407 -> "Proxy Authentication Required"
        429 -> "Too Many Requests"; 500 -> "Internal Server Error"
        501 -> "Not Implemented"; 502 -> "Bad Gateway"
        503 -> "Service Unavailable"; 504 -> "Gateway Timeout"
        else -> "Status"
    }
}
