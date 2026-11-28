package com.prirai.android.nira.proxy

import com.prirai.android.nira.proxy.UpstreamException.Kind
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import kotlin.concurrent.thread

class UpstreamProtocolsTest {
    /** Runs [handler] once for the first connection; echoes afterwards if the handler returns true. */
    private class FakeProxy(handler: (Socket) -> Boolean) : AutoCloseable {
        val socket = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
        val port get() = socket.localPort

        init {
            thread(isDaemon = true) {
                val c = try { socket.accept() } catch (_: Exception) { return@thread }
                try {
                    if (handler(c)) c.getInputStream().copyTo(c.getOutputStream())
                } catch (_: Exception) {
                } finally { c.close() }
            }
        }

        override fun close() = socket.close()
    }

    private fun entry(type: ProxyType, port: Int, user: String? = null, pass: String? = null) =
        ProxyEntry("p", type, "127.0.0.1", port, user, pass)

    private fun socks5Server(replyCode: Int, requireAuth: Boolean = false, seen: MutableList<String>): FakeProxy = FakeProxy { c ->
        val i = DataInputStream(c.getInputStream()); val o = c.getOutputStream()
        i.readUnsignedByte(); val n = i.readUnsignedByte(); i.readFully(ByteArray(n))
        if (requireAuth) {
            o.write(byteArrayOf(5, 2)); o.flush()
            i.readUnsignedByte(); val u = ByteArray(i.readUnsignedByte()).also { i.readFully(it) }
            val p = ByteArray(i.readUnsignedByte()).also { i.readFully(it) }
            seen += "auth:${String(u)}:${String(p)}"
            o.write(byteArrayOf(1, 0)); o.flush()
        } else { o.write(byteArrayOf(5, 0)); o.flush() }
        i.readFully(ByteArray(3))
        val atyp = i.readUnsignedByte()
        val host = if (atyp == 3) String(ByteArray(i.readUnsignedByte()).also { i.readFully(it) }) else "atyp$atyp"
        val port = i.readUnsignedShort()
        seen += "$host:$port"
        o.write(byteArrayOf(5, replyCode.toByte(), 0, 1, 0, 0, 0, 0, 0, 0)); o.flush()
        replyCode == 0
    }

    @Test
    fun socks5SendsDomainUnresolvedAndTunnels() {
        val seen = ArrayList<String>()
        socks5Server(0, seen = seen).use { p ->
            val t = Socks5Upstream(entry(ProxyType.SOCKS5, p.port)).connect("site.example.invalid", 443)
            t.output.writeAndFlush("ping".toByteArray())
            assertArrayEquals("ping".toByteArray(), t.input.readExactly(4))
            assertEquals("site.example.invalid:443", seen.single())
        }
    }

    @Test
    fun socks5UsernamePassword() {
        val seen = ArrayList<String>()
        socks5Server(0, requireAuth = true, seen = seen).use { p ->
            Socks5Upstream(entry(ProxyType.SOCKS5, p.port, "bob", "pw")).connect("a.invalid", 80).close()
            assertEquals("auth:bob:pw", seen.first())
        }
    }

    @Test
    fun socks5ErrorCodesMapToTheRightKind() {
        for ((code, kind) in listOf(5 to Kind.TARGET_FAILED, 4 to Kind.TARGET_FAILED, 1 to Kind.UPSTREAM_DOWN, 2 to Kind.UPSTREAM_DOWN)) {
            socks5Server(code, seen = ArrayList()).use { p ->
                try { Socks5Upstream(entry(ProxyType.SOCKS5, p.port)).connect("a.invalid", 80); fail() }
                catch (e: UpstreamException) { assertEquals("code $code", kind, e.kind) }
            }
        }
    }

    @Test
    fun socks4aSendsHostName() {
        var request = ByteArray(0)
        FakeProxy { c ->
            // 8 header bytes, then user id + NUL, then host name + NUL (SOCKS4a)
            val i = c.getInputStream(); val buf = ByteArray(128); var n = 0; var zeros = 0
            while (zeros < 2 && n < buf.size) {
                val b = i.read(); if (b < 0) break
                buf[n++] = b.toByte()
                if (n > 8 && b == 0) zeros++
            }
            request = buf.copyOf(n)
            c.getOutputStream().write(byteArrayOf(0, 0x5A, 0, 0, 0, 0, 0, 0)); c.getOutputStream().flush()
            true
        }.use { p ->
            val t = Socks4aUpstream(entry(ProxyType.SOCKS4A, p.port)).connect("site.invalid", 8080)
            t.output.writeAndFlush("x".toByteArray()); t.input.readExactly(1)
            assertEquals(4, request[0].toInt()); assertEquals(1, request[1].toInt())
            assertArrayEquals(byteArrayOf(0, 0, 0, 1), request.copyOfRange(4, 8)) // 0.0.0.x marks SOCKS4a
            assertTrue(String(request, Charsets.ISO_8859_1).contains("site.invalid"))
        }
    }

    private fun httpProxy(status: String, seen: MutableList<String>) = FakeProxy { c ->
        val sb = StringBuilder(); val i = c.getInputStream()
        while (!sb.endsWith("\r\n\r\n")) sb.append(i.read().toChar())
        seen += sb.toString()
        c.getOutputStream().write("HTTP/1.1 $status\r\nContent-Length: 0\r\n\r\n".toByteArray()); c.getOutputStream().flush()
        status.startsWith("200")
    }

    @Test
    fun httpConnectWithBasicAuth() {
        val seen = ArrayList<String>()
        httpProxy("200 Connection established", seen).use { p ->
            val t = HttpConnectUpstream(entry(ProxyType.HTTP, p.port, "u", "p")).connect("site.invalid", 443)
            t.output.writeAndFlush("abc".toByteArray())
            assertArrayEquals("abc".toByteArray(), t.input.readExactly(3))
            assertTrue(seen.single().startsWith("CONNECT site.invalid:443 HTTP/1.1"))
            assertTrue(seen.single().contains("Proxy-Authorization: Basic " + Base64.getEncoder().encodeToString("u:p".toByteArray())))
        }
    }

    @Test
    fun httpStatusMapping() {
        for ((status, kind) in listOf("407 Proxy Authentication Required" to Kind.UPSTREAM_DOWN, "403 Forbidden" to Kind.TARGET_FAILED)) {
            httpProxy(status, ArrayList()).use { p ->
                try { HttpConnectUpstream(entry(ProxyType.HTTP, p.port)).connect("a.invalid", 443); fail() }
                catch (e: UpstreamException) { assertEquals(status, kind, e.kind) }
            }
        }
    }

    @Test
    fun unreachableProxyIsUpstreamDown() {
        val closed = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).also { it.close() }
        try { Socks5Upstream(entry(ProxyType.SOCKS5, closed.localPort)).connect("a.invalid", 80); fail() }
        catch (e: UpstreamException) { assertEquals(Kind.UPSTREAM_DOWN, e.kind) }
    }

    @Test
    fun xrayStubFailsClosed() {
        try { XrayUpstream(entry(ProxyType.XRAY, 1)).connect("a.invalid", 80); fail() }
        catch (e: UpstreamException) { assertEquals(Kind.UPSTREAM_DOWN, e.kind) }
    }
}
