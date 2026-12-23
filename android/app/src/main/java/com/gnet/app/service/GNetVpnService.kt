package com.gnet.app.service

import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import com.gnet.app.core.ProxyCore
import com.gnet.app.data.LogStore
import com.gnet.app.data.SettingsStore
import com.gnet.app.data.StatsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue

/**
 * TUN capture with a minimal user-space TCP/UDP stack (tun2socks approach,
 * implemented in Kotlin — no native code):
 *
 *  - The app excludes itself from the VPN, so the proxy core's outbound
 *    sockets bypass the tunnel and never loop.
 *  - TCP flows are terminated here and re-originated as SOCKS5 connections
 *    to the local proxy core (dst IP:port; the core recovers the domain
 *    from the TLS SNI / HTTP Host). This gives every app the MITM/relay
 *    treatment without per-app proxy config.
 *  - UDP is NAT-forwarded through protected datagram sockets; DNS to the
 *    virtual resolver (10.8.0.1) is forwarded to 8.8.8.8.
 *
 * Limitations (documented in README): IPv4 only, no TCP retransmission /
 * congestion control (loopback + TUN delivery is effectively reliable;
 * lossy paths may stall a flow), UDP is best-effort NAT.
 */
class GNetVpnService : VpnService() {

    @Volatile private var running = false
    private var tun: ParcelFileDescriptor? = null
    private var tunOut: FileOutputStream? = null
    private val writeLock = Any()
    @Volatile private var socksPort = 8086
    // Traffic-shaping toggles, kept live from SettingsStore so flipping
    // them in the UI applies without restarting the VPN.
    @Volatile private var blockQuic = true
    @Volatile private var blockStun = true
    private var settingsScope: CoroutineScope? = null
    private val random = SecureRandom()

    // UDP drop counters + throttled (<=1/min each) summary logs.
    private val quicDropped = java.util.concurrent.atomic.AtomicLong(0)
    private val stunDropped = java.util.concurrent.atomic.AtomicLong(0)
    private val dropLogLock = Any()
    private var quicLogAtMs = 0L
    private var quicLoggedCount = 0L
    private var stunLogAtMs = 0L
    private var stunLoggedCount = 0L

    private class TcpFlow(
        val srcIp: ByteArray, val srcPort: Int,
        val dstIp: ByteArray, val dstPort: Int,
    ) {
        @Volatile var socket: Socket? = null
        @Volatile var closed = false
        var ourSeq: Long = 0          // next seq we send
        var clientAck: Long = 0       // next seq expected from client
        val pending = LinkedBlockingQueue<ByteArray>()
        @Volatile var finSent = false
    }

    private class UdpFlow(
        val srcIp: ByteArray, val srcPort: Int,
        val dstIp: ByteArray, val dstPort: Int,
        val socket: DatagramSocket,
    )

    private val tcpFlows = ConcurrentHashMap<String, TcpFlow>()
    private val udpFlows = ConcurrentHashMap<String, UdpFlow>()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopVpn()
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) startVpn()
        return START_STICKY
    }

    private fun startVpn() {
        val store = SettingsStore(applicationContext)
        runBlocking {
            val s = store.settings.first()
            socksPort = s.socksPort
            blockQuic = s.blockQuic
            blockStun = s.blockStun
        }
        // Live-update toggles (and socksPort for new flows) while running.
        settingsScope?.cancel()
        settingsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scope ->
            scope.launch {
                store.settings.collect { s ->
                    socksPort = s.socksPort
                    blockQuic = s.blockQuic
                    blockStun = s.blockStun
                }
            }
        }
        val builder = Builder()
            .setSession("Sitra")
            .setMtu(MTU)
            .addAddress(VPN_ADDR, 32)
            .addRoute("0.0.0.0", 0)
            .addDnsServer(VPN_DNS)
        runCatching { builder.addDisallowedApplication(packageName) }
        val fd = builder.establish()
        if (fd == null) {
            LogStore.log("vpn", "establish() returned null (permission?)")
            StatsStore.onError("VPN permission not granted")
            return
        }
        tun = fd
        tunOut = FileOutputStream(fd.fileDescriptor)
        running = true
        StatsStore.setVpnActive(true)
        LogStore.log("vpn", "TUN up, TCP -> SOCKS5 127.0.0.1:$socksPort")
        Thread({ readLoop(fd) }, "gnet-tun").apply { isDaemon = true }.start()
    }

    private fun stopVpn() {
        running = false
        settingsScope?.cancel()
        settingsScope = null
        tcpFlows.values.forEach { closeFlow(it) }
        tcpFlows.clear()
        udpFlows.values.forEach { runCatching { it.socket.close() } }
        udpFlows.clear()
        runCatching { tun?.close() }
        tun = null; tunOut = null
        StatsStore.setVpnActive(false)
        LogStore.log("vpn", "TUN down")
    }

    override fun onRevoke() {
        stopVpn()
        super.onRevoke()
    }

    override fun onDestroy() {
        stopVpn()
        super.onDestroy()
    }

    // ── Packet loop ──────────────────────────────────────────────────────

    private fun readLoop(fd: ParcelFileDescriptor) {
        val input = FileInputStream(fd.fileDescriptor)
        val buffer = ByteArray(MTU)
        while (running) {
            val n = try {
                input.read(buffer)
            } catch (e: Exception) {
                break
            }
            if (n <= 0) continue
            val packet = buffer.copyOf(n)
            runCatching { handlePacket(packet) }
                .onFailure { LogStore.log("vpn", "packet error: ${it.message}") }
        }
    }

    private fun handlePacket(p: ByteArray) {
        if (p.size < 20) return
        val version = (p[0].toInt() shr 4) and 0xF
        if (version != 4) return // IPv6 not routed (no v6 route added)
        val ihl = (p[0].toInt() and 0xF) * 4
        val totalLen = u16(p, 2).coerceAtMost(p.size)
        val protocol = p[9].toInt() and 0xFF
        val srcIp = p.copyOfRange(12, 16)
        val dstIp = p.copyOfRange(16, 20)
        val payload = p.copyOfRange(ihl, totalLen)
        when (protocol) {
            6 -> handleTcp(srcIp, dstIp, payload)
            17 -> handleUdp(srcIp, dstIp, payload)
            else -> Unit // ICMP etc. dropped
        }
    }

    // ── TCP ──────────────────────────────────────────────────────────────

    private fun handleTcp(srcIp: ByteArray, dstIp: ByteArray, seg: ByteArray) {
        if (seg.size < 20) return
        val srcPort = u16(seg, 0)
        val dstPort = u16(seg, 2)
        val seq = u32(seg, 4)
        val dataOffset = ((seg[12].toInt() shr 4) and 0xF) * 4
        val flags = seg[13].toInt() and 0xFF
        val payload = if (seg.size > dataOffset) seg.copyOfRange(dataOffset, seg.size)
                      else ByteArray(0)
        val key = flowKey(srcIp, srcPort, dstIp, dstPort)

        val syn = flags and 0x02 != 0
        val ackFlag = flags and 0x10 != 0
        val fin = flags and 0x01 != 0
        val rst = flags and 0x04 != 0

        if (rst) {
            tcpFlows.remove(key)?.let { closeFlow(it) }
            return
        }

        if (syn && !ackFlag) {
            val flow = TcpFlow(srcIp, srcPort, dstIp, dstPort)
            flow.ourSeq = (random.nextInt().toLong() and 0xFFFFFFFFL)
            flow.clientAck = (seq + 1) and 0xFFFFFFFFL
            tcpFlows[key] = flow
            // SYN-ACK
            sendTcp(flow, flags = 0x12, payload = ByteArray(0))
            flow.ourSeq = (flow.ourSeq + 1) and 0xFFFFFFFFL
            connectFlow(flow, key)
            return
        }

        val flow = tcpFlows[key] ?: run {
            // Unknown flow: RST so the app retries cleanly.
            sendRst(dstIp, dstPort, srcIp, srcPort, seq)
            return
        }

        if (payload.isNotEmpty()) {
            // Accept in-order data; out-of-order is buffered by simply
            // forwarding (loopback/TUN path does not reorder in practice).
            flow.clientAck = (seq + payload.size) and 0xFFFFFFFFL
            val socket = flow.socket
            if (socket != null && !flow.closed) {
                runCatching {
                    socket.outputStream.write(payload)
                    socket.outputStream.flush()
                }.onFailure { closeFlow(flow) }
            } else {
                flow.pending.offer(payload)
            }
            sendTcp(flow, flags = 0x10, payload = ByteArray(0))
        }

        if (fin) {
            flow.clientAck = (flow.clientAck + 1) and 0xFFFFFFFFL
            sendTcp(flow, flags = 0x10, payload = ByteArray(0))
            runCatching { flow.socket?.shutdownOutput() }
            if (flow.socket == null) flow.pending.offer(FIN_MARKER)
        }
    }

    private fun connectFlow(flow: TcpFlow, key: String) {
        Thread({
            try {
                val dstHost = InetAddress.getByAddress(flow.dstIp).hostAddress
                val socket = socks5ConnectLocal(dstHost, flow.dstPort)
                flow.socket = socket
                // Flush anything buffered while connecting.
                while (true) {
                    val chunk = flow.pending.poll() ?: break
                    if (chunk === FIN_MARKER) {
                        runCatching { socket.shutdownOutput() }
                    } else {
                        socket.outputStream.write(chunk)
                    }
                }
                socket.outputStream.flush()
                // Remote -> TUN pump.
                val input = socket.inputStream
                val buf = ByteArray(1400)
                while (!flow.closed) {
                    val n = input.read(buf)
                    if (n < 0) break
                    sendTcp(flow, flags = 0x18, payload = buf.copyOf(n))
                    flow.ourSeq = (flow.ourSeq + n) and 0xFFFFFFFFL
                }
                if (!flow.closed && !flow.finSent) {
                    flow.finSent = true
                    sendTcp(flow, flags = 0x11, payload = ByteArray(0)) // FIN+ACK
                    flow.ourSeq = (flow.ourSeq + 1) and 0xFFFFFFFFL
                }
            } catch (e: Exception) {
                if (!flow.closed) {
                    sendRst(flow.dstIp, flow.dstPort, flow.srcIp, flow.srcPort, flow.clientAck)
                }
            } finally {
                tcpFlows.remove(key)
                closeFlow(flow)
            }
        }, "gnet-tcp-${flow.dstPort}").apply { isDaemon = true }.start()
    }

    /** SOCKS5 CONNECT to the local proxy core with the original dst. */
    private fun socks5ConnectLocal(host: String, port: Int): Socket {
        val socket = Socket()
        socket.connect(InetSocketAddress("127.0.0.1", socksPort), 10_000)
        socket.tcpNoDelay = true
        val out = socket.outputStream
        val input = socket.inputStream
        out.write(byteArrayOf(5, 1, 0)); out.flush()
        val hello = ByteArray(2)
        check(ProxyCore.readFully(input, hello) && hello[1].toInt() == 0) {
            "local SOCKS5 handshake failed"
        }
        val ipBytes = InetAddress.getByName(host).address
        val req = ByteArray(4 + ipBytes.size + 2)
        req[0] = 5; req[1] = 1; req[2] = 0
        req[3] = if (ipBytes.size == 4) 1 else 4
        ipBytes.copyInto(req, 4)
        req[4 + ipBytes.size] = (port shr 8).toByte()
        req[5 + ipBytes.size] = port.toByte()
        out.write(req); out.flush()
        val reply = ByteArray(4)
        check(ProxyCore.readFully(input, reply) && reply[1].toInt() == 0) {
            "local SOCKS5 connect failed"
        }
        when (reply[3].toInt()) {
            1 -> ProxyCore.readFully(input, ByteArray(4))
            3 -> { val len = input.read(); ProxyCore.readFully(input, ByteArray(len)) }
            4 -> ProxyCore.readFully(input, ByteArray(16))
        }
        ProxyCore.readFully(input, ByteArray(2))
        return socket
    }

    private fun closeFlow(flow: TcpFlow) {
        flow.closed = true
        runCatching { flow.socket?.close() }
    }

    // ── UDP / DNS ────────────────────────────────────────────────────────

    private fun handleUdp(srcIp: ByteArray, dstIp: ByteArray, dgram: ByteArray) {
        if (dgram.size < 8) return
        val srcPort = u16(dgram, 0)
        val dstPort = u16(dgram, 2)
        // DNS (UDP/53) is handled first and never dropped: it is the
        // fallback path the QUIC/STUN/DoH blocks rely on.
        if (dstPort != 53) {
            // QUIC: drop UDP/443 so apps fall back to TCP/443 (which
            // the proxy core can MITM/relay) immediately.
            if (blockQuic && dstPort == 443) {
                noteUdpDrop(quic = true)
                return
            }
            // STUN/TURN: drop so WebRTC falls back to TCP TURN /
            // relayed paths instead of leaking direct UDP.
            if (blockStun && dstPort in STUN_PORTS) {
                noteUdpDrop(quic = false)
                return
            }
        }
        val payload = dgram.copyOfRange(8, dgram.size)
        val key = flowKey(srcIp, srcPort, dstIp, dstPort)

        val flow = udpFlows.getOrPut(key) {
            val socket = DatagramSocket()
            protect(socket)
            val created = UdpFlow(srcIp, srcPort, dstIp, dstPort, socket)
            Thread({
                val buf = ByteArray(65535)
                while (running && !socket.isClosed) {
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(packet)
                    } catch (e: Exception) {
                        break
                    }
                    sendUdp(
                        created.dstIp, created.dstPort,
                        created.srcIp, created.srcPort,
                        buf.copyOf(packet.length),
                    )
                }
                udpFlows.remove(key)
            }, "gnet-udp-$srcPort").apply { isDaemon = true }.start()
            created
        }

        val dstHost = if (dstPort == 53 && ipToString(dstIp) == VPN_DNS) {
            "8.8.8.8"
        } else {
            InetAddress.getByAddress(dstIp).hostAddress
        }
        runCatching {
            flow.socket.send(
                DatagramPacket(
                    payload, payload.size,
                    InetAddress.getByName(dstHost), dstPort,
                ),
            )
        }
    }

    /** Count a dropped UDP packet; summary-log at most once a minute. */
    private fun noteUdpDrop(quic: Boolean) {
        val total = (if (quic) quicDropped else stunDropped).incrementAndGet()
        val now = System.currentTimeMillis()
        synchronized(dropLogLock) {
            val lastAt = if (quic) quicLogAtMs else stunLogAtMs
            if (now - lastAt < 60_000) return
            val lastCount = if (quic) quicLoggedCount else stunLoggedCount
            if (quic) {
                quicLogAtMs = now; quicLoggedCount = total
            } else {
                stunLogAtMs = now; stunLoggedCount = total
            }
            LogStore.log(
                "vpn",
                if (quic) {
                    "dropped ${total - lastCount} QUIC (UDP/443) packets " +
                        "($total total); apps fall back to TCP/443"
                } else {
                    "dropped ${total - lastCount} STUN/TURN UDP packets " +
                        "($total total); WebRTC falls back to TCP"
                },
            )
        }
    }

    // ── Packet crafting ──────────────────────────────────────────────────

    private fun sendTcp(flow: TcpFlow, flags: Int, payload: ByteArray) {
        val packet = buildIpPacket(
            protocol = 6,
            srcIp = flow.dstIp, dstIp = flow.srcIp,
            payload = buildTcpSegment(
                srcPort = flow.dstPort, dstPort = flow.srcPort,
                seq = flow.ourSeq, ack = flow.clientAck,
                flags = flags, payload = payload,
                srcIp = flow.dstIp, dstIp = flow.srcIp,
            ),
        )
        writeTun(packet)
    }

    private fun sendRst(
        srcIp: ByteArray, srcPort: Int,
        dstIp: ByteArray, dstPort: Int,
        ack: Long,
    ) {
        val packet = buildIpPacket(
            protocol = 6, srcIp = srcIp, dstIp = dstIp,
            payload = buildTcpSegment(
                srcPort = srcPort, dstPort = dstPort,
                seq = 0, ack = ack, flags = 0x14, // RST+ACK
                payload = ByteArray(0), srcIp = srcIp, dstIp = dstIp,
            ),
        )
        writeTun(packet)
    }

    private fun sendUdp(
        srcIp: ByteArray, srcPort: Int,
        dstIp: ByteArray, dstPort: Int,
        payload: ByteArray,
    ) {
        val segment = ByteArray(8 + payload.size)
        putU16(segment, 0, srcPort)
        putU16(segment, 2, dstPort)
        putU16(segment, 4, segment.size)
        payload.copyInto(segment, 8)
        // UDP checksum (with pseudo-header).
        val pseudo = pseudoHeader(srcIp, dstIp, 17, segment.size)
        putU16(segment, 6, checksum(pseudo + segment))
        writeTun(buildIpPacket(17, srcIp, dstIp, segment))
    }

    private fun buildTcpSegment(
        srcPort: Int, dstPort: Int, seq: Long, ack: Long,
        flags: Int, payload: ByteArray,
        srcIp: ByteArray, dstIp: ByteArray,
    ): ByteArray {
        val seg = ByteArray(20 + payload.size)
        putU16(seg, 0, srcPort)
        putU16(seg, 2, dstPort)
        putU32(seg, 4, seq)
        putU32(seg, 8, ack)
        seg[12] = (5 shl 4).toByte() // data offset
        seg[13] = flags.toByte()
        putU16(seg, 14, 65535) // window
        payload.copyInto(seg, 20)
        val pseudo = pseudoHeader(srcIp, dstIp, 6, seg.size)
        putU16(seg, 16, checksum(pseudo + seg))
        return seg
    }

    private fun buildIpPacket(
        protocol: Int, srcIp: ByteArray, dstIp: ByteArray, payload: ByteArray,
    ): ByteArray {
        val packet = ByteArray(20 + payload.size)
        packet[0] = 0x45
        putU16(packet, 2, packet.size)
        putU16(packet, 4, random.nextInt(65536))
        packet[6] = 0x40 // DF
        packet[8] = 64   // TTL
        packet[9] = protocol.toByte()
        srcIp.copyInto(packet, 12)
        dstIp.copyInto(packet, 16)
        payload.copyInto(packet, 20)
        putU16(packet, 10, checksum(packet.copyOfRange(0, 20)))
        return packet
    }

    private fun pseudoHeader(
        srcIp: ByteArray, dstIp: ByteArray, protocol: Int, length: Int,
    ): ByteArray {
        val pseudo = ByteArray(12)
        srcIp.copyInto(pseudo, 0)
        dstIp.copyInto(pseudo, 4)
        pseudo[9] = protocol.toByte()
        putU16(pseudo, 10, length)
        return pseudo
    }

    private fun checksum(data: ByteArray): Int {
        var sum = 0L
        var i = 0
        while (i + 1 < data.size) {
            sum += ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
            i += 2
        }
        if (i < data.size) sum += (data[i].toInt() and 0xFF) shl 8
        while (sum shr 16 != 0L) sum = (sum and 0xFFFF) + (sum shr 16)
        return (sum.inv() and 0xFFFF).toInt()
    }

    private fun writeTun(packet: ByteArray) {
        synchronized(writeLock) {
            runCatching {
                tunOut?.write(packet)
                tunOut?.flush()
            }
        }
    }

    // ── Helpers ──────────────────────────────────────────────────────────

    private fun u16(b: ByteArray, off: Int): Int =
        ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)

    private fun u32(b: ByteArray, off: Int): Long =
        ((b[off].toLong() and 0xFF) shl 24) or
            ((b[off + 1].toLong() and 0xFF) shl 16) or
            ((b[off + 2].toLong() and 0xFF) shl 8) or
            (b[off + 3].toLong() and 0xFF)

    private fun putU16(b: ByteArray, off: Int, v: Int) {
        b[off] = (v shr 8).toByte(); b[off + 1] = v.toByte()
    }

    private fun putU32(b: ByteArray, off: Int, v: Long) {
        b[off] = (v shr 24).toByte(); b[off + 1] = (v shr 16).toByte()
        b[off + 2] = (v shr 8).toByte(); b[off + 3] = v.toByte()
    }

    private fun flowKey(a: ByteArray, ap: Int, b: ByteArray, bp: Int): String =
        "${ipToString(a)}:$ap->${ipToString(b)}:$bp"

    private fun ipToString(ip: ByteArray): String =
        ip.joinToString(".") { (it.toInt() and 0xFF).toString() }

    companion object {
        private const val MTU = 1500
        private const val VPN_ADDR = "10.8.0.2"
        private const val VPN_DNS = "10.8.0.1"
        /** STUN/TURN UDP ports dropped when blockStun is on. */
        private val STUN_PORTS = setOf(3478, 5349, 19302, 19305)
        const val ACTION_START = "com.gnet.app.VPN_START"
        const val ACTION_STOP = "com.gnet.app.VPN_STOP"
        private val FIN_MARKER = ByteArray(0)

        fun start(context: Context) {
            context.startService(
                Intent(context, GNetVpnService::class.java).setAction(ACTION_START),
            )
        }

        fun stop(context: Context) {
            context.startService(
                Intent(context, GNetVpnService::class.java).setAction(ACTION_STOP),
            )
        }
    }
}
