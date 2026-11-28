package com.prirai.android.nira.proxy

import com.prirai.android.nira.proxy.UpstreamException.Kind
import java.io.ByteArrayOutputStream
import java.io.DataInputStream

/** SOCKS4a: sends the host name to the proxy (remote DNS). Plain SOCKS4 is deliberately not offered. */
class Socks4aUpstream(private val entry: ProxyEntry) : Upstream {
    override val id get() = entry.id
    override val label get() = entry.label

    override fun connect(host: String, port: Int): Tunnel {
        if (Target.ipv6(host) != null) throw UpstreamException(Kind.TARGET_FAILED, "SOCKS4 cannot reach IPv6")
        val socket = openProxySocket(entry.host, entry.port, tls = false)
        return handshake(socket) {
            val v4 = Target.ipv4(host)
            val req = ByteArrayOutputStream()
            req.write(4); req.write(1); req.write(port ushr 8); req.write(port and 0xFF)
            if (v4 != null) req.write(v4) else req.write(byteArrayOf(0, 0, 0, 1))
            req.write((entry.username ?: "").toByteArray(Charsets.ISO_8859_1)); req.write(0)
            if (v4 == null) {
                val d = host.toByteArray(Charsets.ISO_8859_1)
                if (d.isEmpty() || d.size > 255) throw UpstreamException(Kind.TARGET_FAILED, "bad target address")
                req.write(d); req.write(0)
            }
            val out = socket.getOutputStream()
            val inp = DataInputStream(socket.getInputStream())
            out.write(req.toByteArray()); out.flush()
            val reply = ByteArray(8)
            inp.readFully(reply)
            when (reply[1].toInt() and 0xFF) {
                0x5A -> {}
                0x5B -> throw UpstreamException(Kind.TARGET_FAILED, "SOCKS4 request rejected")
                else -> throw UpstreamException(Kind.UPSTREAM_DOWN, "SOCKS4 error")
            }
            Tunnel(inp, out, socket)
        }
    }
}
