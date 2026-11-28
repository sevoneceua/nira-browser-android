package com.prirai.android.nira.proxy

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

internal object Timeouts {
    const val CONNECT_MS = 10_000
    const val HANDSHAKE_MS = 10_000
}

/**
 * Opens the TCP (optionally TLS) connection to the proxy server itself.
 * NOTE: a proxy given as a host name is resolved by the system resolver (unavoidable bootstrap);
 * giving an IP address avoids that. Targets are never resolved here.
 */
internal fun openProxySocket(host: String, port: Int, tls: Boolean): Socket {
    val addr = InetSocketAddress(host, port)
    if (addr.isUnresolved) {
        throw UpstreamException(UpstreamException.Kind.UPSTREAM_DOWN, "cannot resolve proxy host")
    }
    val raw = Socket()
    try {
        raw.tcpNoDelay = true
        raw.connect(addr, Timeouts.CONNECT_MS)
        raw.soTimeout = Timeouts.HANDSHAKE_MS
        if (!tls) return raw
        val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, host, port, true) as SSLSocket
        ssl.startHandshake()
        return ssl
    } catch (e: IOException) {
        try { raw.close() } catch (_: Exception) {}
        throw UpstreamException(UpstreamException.Kind.UPSTREAM_DOWN, "proxy connect failed: ${e.javaClass.simpleName}", e)
    }
}

/** Runs a handshake; any I/O problem means the proxy is unusable. Closes the socket on failure. */
internal inline fun <T> handshake(socket: Socket, block: () -> T): T {
    try {
        val result = block()
        socket.soTimeout = 0
        return result
    } catch (e: UpstreamException) {
        try { socket.close() } catch (_: Exception) {}
        throw e
    } catch (e: IOException) {
        try { socket.close() } catch (_: Exception) {}
        throw UpstreamException(UpstreamException.Kind.UPSTREAM_DOWN, "proxy handshake failed: ${e.javaClass.simpleName}", e)
    }
}

internal object Target {
    private val IPV4 = Regex("""^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$""")

    fun ipv4(host: String): ByteArray? {
        val m = IPV4.matchEntire(host) ?: return null
        val out = ByteArray(4)
        for (i in 0..3) {
            val v = m.groupValues[i + 1].toInt()
            if (v > 255) return null
            out[i] = v.toByte()
        }
        return out
    }

    /** Parses an IPv6 literal without any DNS lookup. */
    fun ipv6(host: String): ByteArray? {
        val h = host.removeSurrounding("[", "]")
        if (!h.contains(':')) return null
        if (!h.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }) return null
        return try {
            InetAddress.getByName(h).address.takeIf { it.size == 16 }
        } catch (_: Exception) {
            null
        }
    }

    /** SOCKS5 / Shadowsocks address block: ATYP, address, port (big endian). */
    fun encode(host: String, port: Int): ByteArray {
        val bos = ByteArrayOutputStream()
        val v4 = ipv4(host)
        val v6 = if (v4 == null) ipv6(host) else null
        when {
            v4 != null -> { bos.write(1); bos.write(v4) }
            v6 != null -> { bos.write(4); bos.write(v6) }
            else -> {
                val d = host.toByteArray(Charsets.ISO_8859_1)
                require(d.size in 1..255) { "bad host length" }
                bos.write(3); bos.write(d.size); bos.write(d)
            }
        }
        bos.write(port ushr 8)
        bos.write(port and 0xFF)
        return bos.toByteArray()
    }
}
