package com.prirai.android.nira.proxy

import com.prirai.android.nira.proxy.UpstreamException.Kind
import java.io.IOException
import java.io.InputStream
import java.util.Base64

/** HTTP proxy using CONNECT; with [tls] the connection to the proxy itself is TLS (HTTPS proxy). */
class HttpConnectUpstream(private val entry: ProxyEntry, private val tls: Boolean = false) : Upstream {
    override val id get() = entry.id
    override val label get() = entry.label

    override fun connect(host: String, port: Int): Tunnel {
        val authority = if (Target.ipv6(host) != null) "[${host.removeSurrounding("[", "]")}]:$port" else "$host:$port"
        if (host.any { it == '\r' || it == '\n' || it == ' ' }) throw UpstreamException(Kind.TARGET_FAILED, "bad target address")
        val socket = openProxySocket(entry.host, entry.port, tls)
        return handshake(socket) {
            val sb = StringBuilder()
            sb.append("CONNECT ").append(authority).append(" HTTP/1.1\r\nHost: ").append(authority).append("\r\n")
            if (entry.username != null) {
                val cred = "${entry.username}:${entry.password ?: ""}".toByteArray(Charsets.UTF_8)
                sb.append("Proxy-Authorization: Basic ").append(Base64.getEncoder().encodeToString(cred)).append("\r\n")
            }
            sb.append("\r\n")
            val out = socket.getOutputStream()
            val inp = socket.getInputStream()
            out.write(sb.toString().toByteArray(Charsets.ISO_8859_1)); out.flush()
            val head = readHead(inp)
            val status = head.lineSequence().first().split(' ').getOrNull(1)?.toIntOrNull()
                ?: throw UpstreamException(Kind.UPSTREAM_DOWN, "not an HTTP proxy")
            when {
                status in 200..299 -> {}
                status == 407 -> throw UpstreamException(Kind.UPSTREAM_DOWN, "proxy authentication failed")
                else -> throw UpstreamException(Kind.TARGET_FAILED, "proxy refused CONNECT (status $status)")
            }
            Tunnel(inp, out, socket)
        }
    }

    /** Reads the response head byte by byte so no tunnel data is consumed. */
    private fun readHead(inp: InputStream): String {
        val sb = StringBuilder()
        while (sb.length < 16 * 1024) {
            val b = inp.read()
            if (b < 0) throw IOException("proxy closed connection")
            sb.append(b.toChar())
            val n = sb.length
            if (n >= 4 && sb[n - 4] == '\r' && sb[n - 3] == '\n' && sb[n - 2] == '\r' && sb[n - 1] == '\n') return sb.toString()
        }
        throw UpstreamException(Kind.UPSTREAM_DOWN, "proxy response too large")
    }
}
