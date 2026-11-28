package com.prirai.android.nira.proxy

import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Probes only the proxy currently in use, plus proxies that are marked down (to notice recovery).
 * Healthy fallback proxies are left alone so their IPs are not used without need.
 */
class HealthMonitor(
    private val pool: UpstreamPool,
    private val upstreams: List<Upstream>,
    private val probeHost: String = "cp.cloudflare.com",
    private val probePath: String = "/generate_204",
    private val intervalMs: Long = 30_000,
    private val probeTimeoutMs: Int = 8_000,
) {
    private var scheduler: ScheduledExecutorService? = null

    fun start() {
        val s = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "nira-health").apply { isDaemon = true } }
        scheduler = s
        s.scheduleWithFixedDelay({ runCatching { runOnce() } }, intervalMs, intervalMs, TimeUnit.MILLISECONDS)
    }

    fun stop() {
        scheduler?.shutdownNow()
        scheduler = null
    }

    fun runOnce() {
        val current = pool.currentIndex
        for (i in upstreams.indices) {
            if (i == current || pool.needsRecoveryProbe(i)) pool.onProbe(i, probe(upstreams[i]))
        }
    }

    private fun probe(u: Upstream): Boolean = try {
        u.connect(probeHost, 80).use { t ->
            t.setReadTimeout(probeTimeoutMs)
            t.output.write("HEAD $probePath HTTP/1.1\r\nHost: $probeHost\r\nConnection: close\r\n\r\n".toByteArray())
            t.output.flush()
            val buf = ByteArray(7)
            var got = 0
            while (got < buf.size) {
                val n = t.input.read(buf, got, buf.size - got)
                if (n < 0) break
                got += n
            }
            got == buf.size && String(buf, Charsets.ISO_8859_1) == "HTTP/1."
        }
    } catch (_: IOException) {
        false
    }
}
