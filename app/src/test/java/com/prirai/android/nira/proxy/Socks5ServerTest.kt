package com.prirai.android.nira.proxy

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.Socket

class Socks5ServerTest {
    private fun greet(s: Socket) {
        s.getOutputStream().writeAndFlush(byteArrayOf(5, 1, 0))
        assertArrayEquals(byteArrayOf(5, 0), s.getInputStream().readExactly(2))
    }

    private fun domainRequest(cmd: Int, host: String, port: Int): ByteArray {
        val h = host.toByteArray()
        return byteArrayOf(5, cmd.toByte(), 0, 3, h.size.toByte()) + h + byteArrayOf((port shr 8).toByte(), port.toByte())
    }

    @Test
    fun connectByDomainRelaysDataAndNeverResolvesLocally() {
        EchoServer().use { echo ->
            val up = DirectTestUpstream()
            val server = Socks5Server { h, p -> up.connect(h, p) }
            val port = server.start()
            try {
                Socket(InetAddress.getLoopbackAddress(), port).use { s ->
                    greet(s)
                    s.getOutputStream().writeAndFlush(domainRequest(1, "some.example.invalid", echo.port))
                    val reply = s.getInputStream().readExactly(10)
                    assertEquals(0, reply[1].toInt())
                    val payload = ByteArray(100_000) { (it % 251).toByte() }
                    Thread { s.getOutputStream().writeAndFlush(payload) }.start()
                    assertArrayEquals(payload, s.getInputStream().readExactly(payload.size))
                }
                // the host name reached the upstream untouched (remote DNS)
                assertEquals("some.example.invalid:${echo.port}", up.requested.first())
            } finally {
                server.stop()
            }
        }
    }

    @Test
    fun listensOnExplicitIpv4Loopback() {
        val server = Socks5Server { _, _ -> throw AllUpstreamsDownException() }
        val port = server.start()
        try {
            Socket(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), port).use { greet(it) }
            assertEquals("127.0.0.1:$port", GatewayDiagnostics.snapshot().listen)
        } finally {
            server.stop()
        }
    }

    @Test
    fun udpAssociateIsRefused() {
        val server = Socks5Server { _, _ -> throw AssertionError("must not connect") }
        val port = server.start()
        try {
            Socket(InetAddress.getLoopbackAddress(), port).use { s ->
                greet(s)
                s.getOutputStream().writeAndFlush(domainRequest(3, "x.invalid", 53))
                assertEquals(7, s.getInputStream().readExactly(10)[1].toInt())
            }
        } finally {
            server.stop()
        }
    }

    @Test
    fun whenAllUpstreamsAreDownTheClientGetsAnErrorNotADirectConnection() {
        val server = Socks5Server { _, _ -> throw AllUpstreamsDownException() }
        val port = server.start()
        try {
            Socket(InetAddress.getLoopbackAddress(), port).use { s ->
                greet(s)
                s.getOutputStream().writeAndFlush(domainRequest(1, "x.invalid", 80))
                assertTrue(s.getInputStream().readExactly(10)[1].toInt() != 0)
            }
        } finally {
            server.stop()
        }
    }
}
