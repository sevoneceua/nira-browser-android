package com.prirai.android.nira.proxy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

class GeoLookupTest {
    @Test
    fun parsesIpApiJson() {
        val g = GeoLookup.parseIpApi(
            """{"status":"success","country":"Netherlands","countryCode":"NL","city":"Amsterdam","lat":52.3676,"lon":4.9041,"timezone":"Europe/Amsterdam","query":"203.0.113.7"}""",
        )!!
        assertEquals("203.0.113.7", g.ip)
        assertEquals("NL", g.countryCode)
        assertEquals("Netherlands", g.country)
        assertEquals("Amsterdam", g.city)
        assertEquals("Europe/Amsterdam", g.timezone)
        assertEquals(52.3676, g.lat)
        assertEquals(4.9041, g.lon)
    }

    @Test
    fun failedStatusGivesNull() {
        assertEquals(null, GeoLookup.parseIpApi("""{"status":"fail","message":"reserved range","query":"10.0.0.1"}"""))
    }

    @Test
    fun lookupTalksPlainHttpThroughTheTunnel() {
        // a tiny HTTP server that plays "ip-api.com"
        val server = ServerSocket(0, 5, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
        val requests = ArrayList<String>()
        thread(isDaemon = true) {
            val c = server.accept()
            val sb = StringBuilder()
            while (!sb.endsWith("\r\n\r\n")) sb.append(c.getInputStream().read().toChar())
            requests += sb.toString()
            val body = """{"status":"success","countryCode":"DE","country":"Germany","city":"Berlin","timezone":"Europe/Berlin","lat":52.5,"lon":13.4,"query":"198.51.100.2"}"""
            c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nConnection: close\r\n\r\n$body".toByteArray())
            c.close()
        }
        val geo = GeoLookup.lookup { host, _ ->
            requests += "connect:$host"
            val s = java.net.Socket(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), server.localPort)
            Tunnel(s.getInputStream(), s.getOutputStream(), s)
        }
        assertEquals("198.51.100.2", geo!!.ip)
        assertEquals("Europe/Berlin", geo.timezone)
        assertTrue(requests.first() == "connect:ip-api.com")
        server.close()
    }
}
