package com.prirai.android.nira.proxy

import com.prirai.android.nira.proxy.UpstreamException.Kind
import java.io.IOException

sealed interface PoolEvent {
    /** The exit proxy changed: the profile's outgoing IP changes. Tell the user. */
    data class Switched(val fromId: String?, val toId: String) : PoolEvent
    data class UpstreamDown(val id: String, val reason: String) : PoolEvent
    data class Recovered(val id: String) : PoolEvent
    data object AllDown : PoolEvent
}

/**
 * Ordered proxy list with "sticky" failover: stay on the current proxy while it works, move to the
 * next one by priority only when it fails, and do not return automatically (the exit IP of a
 * profile should not flap). There is intentionally NO direct fallback: when everything is down,
 * connections fail.
 */
class UpstreamPool(
    private val upstreams: List<Upstream>,
    private val listener: (PoolEvent) -> Unit = {},
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val baseCooldownMs: Long = 5_000,
    private val maxCooldownMs: Long = 300_000,
) {
    init { require(upstreams.isNotEmpty()) { "profile has no proxy" } }

    private val lock = Any()
    private var current = 0
    private val downUntil = LongArray(upstreams.size)
    private val failures = IntArray(upstreams.size)
    private val probeFailures = IntArray(upstreams.size)
    private var allDownAnnounced = false

    val size get() = upstreams.size
    val currentId: String get() = synchronized(lock) { upstreams[current].id }
    val currentIndex: Int get() = synchronized(lock) { current }

    fun connect(host: String, port: Int): Tunnel {
        val order = synchronized(lock) { candidates() }
        for (idx in order) {
            try {
                val tunnel = upstreams[idx].connect(host, port)
                markUp(idx)
                return tunnel
            } catch (e: UpstreamException) {
                if (e.kind == Kind.TARGET_FAILED) {
                    markUp(idx)
                    throw e
                }
                markDown(idx, e.message ?: "failed")
            } catch (e: IOException) {
                markDown(idx, e.javaClass.simpleName)
            }
        }
        announceAllDown()
        throw AllUpstreamsDownException()
    }

    /** Current proxy first, then the others by priority; proxies cooling down are skipped. */
    private fun candidates(): List<Int> {
        val now = nowMs()
        val list = ArrayList<Int>()
        if (downUntil[current] <= now) list += current
        for (i in upstreams.indices) if (i != current && downUntil[i] <= now) list += i
        return list
    }

    /** True when the proxy is marked down but its cooldown has expired, i.e. worth a recovery probe. */
    fun needsRecoveryProbe(index: Int): Boolean = synchronized(lock) {
        (failures[index] > 0 || downUntil[index] > 0) && downUntil[index] <= nowMs()
    }

    /** Result of a background health probe. Two consecutive failures of the current proxy trigger a switch. */
    fun onProbe(index: Int, ok: Boolean) {
        if (ok) { markUp(index); return }
        val fails = synchronized(lock) { ++probeFailures[index] }
        if (index != current || fails >= 2 || failures[index] > 0) markDown(index, "health probe failed")
    }

    private fun markUp(idx: Int) {
        val events = ArrayList<PoolEvent>()
        synchronized(lock) {
            val wasDown = failures[idx] > 0 || downUntil[idx] > 0
            failures[idx] = 0
            probeFailures[idx] = 0
            downUntil[idx] = 0
            allDownAnnounced = false
            if (wasDown && idx != current) events += PoolEvent.Recovered(upstreams[idx].id)
            if (idx != current) {
                events += PoolEvent.Switched(upstreams[current].id, upstreams[idx].id)
                current = idx
            }
        }
        events.forEach(listener)
    }

    private fun markDown(idx: Int, reason: String) {
        val events = ArrayList<PoolEvent>()
        synchronized(lock) {
            failures[idx]++
            val shift = (failures[idx] - 1).coerceAtMost(20)
            downUntil[idx] = nowMs() + (baseCooldownMs shl shift).coerceAtMost(maxCooldownMs)
            events += PoolEvent.UpstreamDown(upstreams[idx].id, reason)
            if (idx == current) {
                val now = nowMs()
                val next = upstreams.indices.firstOrNull { it != idx && downUntil[it] <= now }
                if (next != null) {
                    events += PoolEvent.Switched(upstreams[idx].id, upstreams[next].id)
                    current = next
                }
            }
        }
        events.forEach(listener)
    }

    private fun announceAllDown() {
        val announce = synchronized(lock) { !allDownAnnounced.also { allDownAnnounced = true } }
        if (announce) listener(PoolEvent.AllDown)
    }
}
