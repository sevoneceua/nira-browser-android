package com.prirai.android.nira.proxy

import com.prirai.android.nira.proxy.UpstreamException.Kind
import java.io.ByteArrayOutputStream
import java.io.DataInputStream

class Socks5Upstream(private val entry: ProxyEntry) : Upstream {
    override val id get() = entry.id
    override val label get() = entry.label

    override fun connect(host: String, port: Int): Tunnel {
        val request = try {
            Target.encode(host, port)
        } catch (e: IllegalArgumentException) {
            throw UpstreamException(Kind.TARGET_FAILED, "bad target address")
        }
        val socket = openProxySocket(entry.host, entry.port, tls = false)
        return handshake(socket) {
            val out = socket.getOutputStream()
            val inp = DataInputStream(socket.getInputStream())
            val useAuth = entry.username != null
            out.write(if (useAuth) byteArrayOf(5, 2, 0, 2) else byteArrayOf(5, 1, 0))
            out.flush()
            if (inp.readUnsignedByte() != 5) throw UpstreamException(Kind.UPSTREAM_DOWN, "not a SOCKS5 server")
            when (inp.readUnsignedByte()) {
                0 -> {}
                2 -> {
                    val u = (entry.username ?: "").toByteArray(Charsets.UTF_8)
                    val p = (entry.password ?: "").toByteArray(Charsets.UTF_8)
                    if (u.size > 255 || p.size > 255) throw UpstreamException(Kind.UPSTREAM_DOWN, "credentials too long")
                    val auth = ByteArrayOutputStream()
                    auth.write(1); auth.write(u.size); auth.write(u); auth.write(p.size); auth.write(p)
                    out.write(auth.toByteArray()); out.flush()
                    inp.readUnsignedByte()
                    if (inp.readUnsignedByte() != 0) throw UpstreamException(Kind.UPSTREAM_DOWN, "proxy authentication failed")
                }
                else -> throw UpstreamException(Kind.UPSTREAM_DOWN, "no acceptable SOCKS5 auth method")
            }
            val req = ByteArrayOutputStream()
            req.write(byteArrayOf(5, 1, 0)); req.write(request)
            out.write(req.toByteArray()); out.flush()
            if (inp.readUnsignedByte() != 5) throw UpstreamException(Kind.UPSTREAM_DOWN, "bad SOCKS5 reply")
            val rep = inp.readUnsignedByte()
            inp.readUnsignedByte()
            val skip = when (inp.readUnsignedByte()) {
                1 -> 4
                4 -> 16
                3 -> inp.readUnsignedByte()
                else -> throw UpstreamException(Kind.UPSTREAM_DOWN, "bad SOCKS5 address type")
            }
            inp.readFully(ByteArray(skip + 2))
            when (rep) {
                0 -> {}
                3, 4, 5, 6 -> throw UpstreamException(Kind.TARGET_FAILED, "target unreachable (code $rep)")
                else -> throw UpstreamException(Kind.UPSTREAM_DOWN, "SOCKS5 error code $rep")
            }
            Tunnel(inp, out, socket)
        }
    }
}
