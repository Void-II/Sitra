package com.gnet.app.core

import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSocket

object TlsUtil {

    private val defaultContext: SSLContext by lazy { SSLContext.getDefault() }

    /**
     * TLS to a pinned [ip]:[port] presenting SNI [sni] and verifying the
     * peer certificate against [sni]. This is the SNI-concealment leg:
     * DPI sees [sni] (e.g. www.google.com); the real host travels inside
     * the encrypted stream as the HTTP Host header.
     */
    fun connectPinned(ip: String, port: Int, sni: String, timeoutMs: Int = 15_000): SSLSocket {
        val raw = Socket()
        raw.connect(InetSocketAddress(ip, port), timeoutMs)
        raw.soTimeout = 60_000
        raw.tcpNoDelay = true
        return wrap(raw, sni, verifyHost = sni)
    }

    /** Normal TLS to [host] (DNS resolved by the system). */
    fun connectHost(host: String, port: Int, timeoutMs: Int = 15_000): SSLSocket {
        val raw = Socket()
        raw.connect(InetSocketAddress(host, port), timeoutMs)
        raw.soTimeout = 60_000
        raw.tcpNoDelay = true
        return wrap(raw, host, verifyHost = host)
    }

    /** Wrap an already-connected socket in TLS with SNI [sni]. */
    fun wrap(raw: Socket, sni: String, verifyHost: String?): SSLSocket {
        val ssl = defaultContext.socketFactory
            .createSocket(raw, sni, raw.port, true) as SSLSocket
        val params: SSLParameters = ssl.sslParameters
        if (!isIp(sni)) params.serverNames = listOf(SNIHostName(sni))
        if (verifyHost != null && !isIp(verifyHost)) {
            params.endpointIdentificationAlgorithm = "HTTPS"
        }
        ssl.sslParameters = params
        ssl.startHandshake()
        return ssl
    }

    fun isIp(host: String): Boolean =
        host.matches(Regex("""\d+\.\d+\.\d+\.\d+""")) || host.contains(':')
}
