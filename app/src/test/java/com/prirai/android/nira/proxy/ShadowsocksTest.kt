package com.prirai.android.nira.proxy

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

class ShadowsocksTest {
    /** Minimal Shadowsocks server built from the same primitives; real-server interop is checked manually with ss-server. */
    private class TestSsServer(private val method: SsMethod, password: String, private val echo: EchoServer) : AutoCloseable {
        private val key = SsKdf.evpBytesToKey(password.toByteArray(), method.keyLen)
        val socket = ServerSocket(0, 10, InetAddress.getLoopbackAddress())
        @Volatile var firstAddress: ByteArray? = null

        init {
            thread(isDaemon = true) {
                while (!socket.isClosed) {
                    val c = try { socket.accept() } catch (_: Exception) { break }
                    thread(isDaemon = true) { try { serve(c) } catch (_: Exception) { } finally { c.close() } }
                }
            }
        }

        private fun serve(c: Socket) {
            val inp = SsInput(c.getInputStream(), method, key)
            val atyp = inp.read()
            val addr = when (atyp) {
                3 -> { val n = inp.read(); byteArrayOf(3, n.toByte()) + inp.readExactly(n) }
                1 -> byteArrayOf(1) + inp.readExactly(4)
                else -> throw IOException("atyp")
            }
            inp.readExactly(2)
            firstAddress = addr
            val target = Socket(InetAddress.getLoopbackAddress(), echo.port)
            val out = SsOutput(c.getOutputStream(), method, key, ByteArray(0))
            thread(isDaemon = true) { try { inp.copyTo(target.getOutputStream()) } catch (_: Exception) {} }
            try { target.getInputStream().copyTo(out) } catch (_: Exception) {}
        }

        override fun close() = socket.close()
    }

    private fun roundTrip(method: SsMethod) {
        if (!method.isAvailable) return
        EchoServer().use { echo ->
            TestSsServer(method, "secret", echo).use { ss ->
                val entry = ProxyEntry("s", ProxyType.SHADOWSOCKS, "127.0.0.1", ss.socket.localPort, password = "secret", method = method.wire)
                val t = ShadowsocksUpstream(entry).connect("remote.example.invalid", echo.port)
                val payload = ByteArray(70_000) { (it * 13).toByte() } // several chunks (max 0x3FFF each)
                Thread { t.output.write(payload); t.output.flush() }.start()
                assertArrayEquals(payload, t.input.readExactly(payload.size))
                t.close()
                // the host name is sent to the server as a domain, not resolved locally
                assertEquals(3, ss.firstAddress!![0].toInt())
            }
        }
    }

    @Test fun aes256gcm() = roundTrip(SsMethod.AES_256_GCM)
    @Test fun aes128gcm() = roundTrip(SsMethod.AES_128_GCM)
    @Test fun aes192gcm() = roundTrip(SsMethod.AES_192_GCM)
    @Test fun chacha20() = roundTrip(SsMethod.CHACHA20_IETF_POLY1305)

    @Test
    fun tamperedStreamIsRejected() {
        val key = SsKdf.evpBytesToKey("k".toByteArray(), 32)
        val bos = ByteArrayOutputStream()
        SsOutput(bos, SsMethod.AES_256_GCM, key, byteArrayOf(1, 2, 3)).use { it.write("hello".toByteArray()) }
        val bytes = bos.toByteArray()
        bytes[bytes.size - 3] = (bytes[bytes.size - 3].toInt() xor 1).toByte()
        try {
            SsInput(ByteArrayInputStream(bytes), SsMethod.AES_256_GCM, key).readBytes()
            fail("tampering must be detected")
        } catch (e: IOException) {
            assertTrue(e.message!!.contains("authentication") || e.message!!.contains("truncated"))
        }
    }

    @Test
    fun cipherNamesAreParsed() {
        assertEquals(SsMethod.AES_256_GCM, SsMethod.parse("AES-256-GCM"))
        assertEquals(SsMethod.CHACHA20_IETF_POLY1305, SsMethod.parse("chacha20-poly1305"))
        assertEquals(null, SsMethod.parse("rc4-md5"))
    }
}
