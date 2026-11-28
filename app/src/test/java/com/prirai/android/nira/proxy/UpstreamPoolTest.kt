package com.prirai.android.nira.proxy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class UpstreamPoolTest {
    private class Fake(override val id: String, var kind: UpstreamException.Kind? = null, var echo: EchoServer? = null) : Upstream {
        override val label get() = id
        var calls = 0
        override fun connect(host: String, port: Int): Tunnel {
            calls++
            kind?.let { throw UpstreamException(it, "down") }
            val s = java.net.Socket(java.net.InetAddress.getLoopbackAddress(), echo!!.port)
            return Tunnel(s.getInputStream(), s.getOutputStream(), s)
        }
    }

    private var clock = 0L

    private fun pool(vararg u: Upstream, events: MutableList<PoolEvent> = ArrayList()) =
        UpstreamPool(u.toList(), { events += it }, { clock })

    @Test
    fun staysOnTheFirstProxyWhileItWorks() {
        EchoServer().use { echo ->
            val a = Fake("a", echo = echo); val b = Fake("b", echo = echo)
            val p = pool(a, b)
            repeat(3) { p.connect("h", 1).close() }
            assertEquals(3, a.calls); assertEquals(0, b.calls); assertEquals("a", p.currentId)
        }
    }

    @Test
    fun failsOverToTheNextProxyAndStaysThere() {
        EchoServer().use { echo ->
            val a = Fake("a", UpstreamException.Kind.UPSTREAM_DOWN, echo); val b = Fake("b", echo = echo)
            val events = ArrayList<PoolEvent>()
            val p = pool(a, b, events = events)
            p.connect("h", 1).close()
            assertEquals("b", p.currentId)
            assertTrue(events.any { it is PoolEvent.Switched && it.toId == "b" })
            // a recovers, but the profile does NOT jump back (the exit IP must not flap)
            a.kind = null; clock += 10 * 60_000
            p.connect("h", 1).close()
            assertEquals("b", p.currentId)
        }
    }

    @Test
    fun targetFailureDoesNotCauseFailover() {
        EchoServer().use { echo ->
            val a = Fake("a", UpstreamException.Kind.TARGET_FAILED, echo); val b = Fake("b", echo = echo)
            val p = pool(a, b)
            try { p.connect("h", 1); fail() } catch (e: UpstreamException) { assertEquals(UpstreamException.Kind.TARGET_FAILED, e.kind) }
            assertEquals("a", p.currentId); assertEquals(0, b.calls)
        }
    }

    @Test
    fun everythingDownMeansFailureNeverDirect() {
        val a = Fake("a", UpstreamException.Kind.UPSTREAM_DOWN); val b = Fake("b", UpstreamException.Kind.UPSTREAM_DOWN)
        val events = ArrayList<PoolEvent>()
        val p = pool(a, b, events = events)
        try { p.connect("h", 1); fail() } catch (_: AllUpstreamsDownException) {}
        // cooling-down proxies are not hammered
        val calls = a.calls + b.calls
        try { p.connect("h", 1); fail() } catch (_: AllUpstreamsDownException) {}
        assertEquals(calls, a.calls + b.calls)
        assertEquals(1, events.count { it is PoolEvent.AllDown })
    }

    @Test
    fun deadProxyIsRetriedAfterTheCooldown() {
        EchoServer().use { echo ->
            val a = Fake("a", UpstreamException.Kind.UPSTREAM_DOWN, echo)
            val p = pool(a)
            try { p.connect("h", 1); fail() } catch (_: AllUpstreamsDownException) {}
            a.kind = null; clock += 6_000
            p.connect("h", 1).close()
            assertEquals("a", p.currentId)
        }
    }
}
