package com.prirai.android.nira.proxy

import java.util.concurrent.atomic.AtomicInteger

/**
 * Counters of the local gateway, shown on the profile page so a "proxy refused the connection"
 * can be traced to its cause. Never stores host names or any browsing data.
 */
object GatewayDiagnostics {
    data class Snapshot(val listen: String, val accepted: Int, val opened: Int, val failed: Int, val lastError: String?)

    @Volatile var listen: String = ""
    @Volatile var lastError: String? = null
    val accepted = AtomicInteger()
    val opened = AtomicInteger()
    val failed = AtomicInteger()

    fun reset(listenAddress: String) {
        listen = listenAddress
        lastError = null
        accepted.set(0)
        opened.set(0)
        failed.set(0)
    }

    fun error(message: String) {
        failed.incrementAndGet()
        lastError = message
    }

    fun snapshot() = Snapshot(listen, accepted.get(), opened.get(), failed.get(), lastError)
}
