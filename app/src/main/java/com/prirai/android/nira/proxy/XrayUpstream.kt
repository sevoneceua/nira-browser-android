package com.prirai.android.nira.proxy

/**
 * PLACEHOLDER for an Xray (or sing-box / v2ray fork) backed upstream. Not implemented on purpose.
 * See docs/xray-upstream.md for what it is for and how it is meant to plug in.
 */
class XrayUpstream(private val entry: ProxyEntry) : Upstream {
    override val id get() = entry.id
    override val label get() = entry.label

    override fun connect(host: String, port: Int): Tunnel =
        throw UpstreamException(
            UpstreamException.Kind.UPSTREAM_DOWN,
            "Xray upstream is not implemented in this build",
        )
}
