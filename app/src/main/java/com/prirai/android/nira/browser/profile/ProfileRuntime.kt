package com.prirai.android.nira.browser.profile

import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Process
import com.prirai.android.nira.proxy.AllUpstreamsDownException
import com.prirai.android.nira.proxy.GeckoProxyPrefs
import com.prirai.android.nira.proxy.PoolEvent
import com.prirai.android.nira.proxy.ProfileGateway
import com.prirai.android.nira.proxy.Socks5Server
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.mozilla.geckoview.GeckoRuntimeSettings
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.Locale

/** Live state of the running profile's proxy chain, for the profile page. */
data class GatewayStatus(
    val currentProxyId: String? = null,
    val downProxyIds: Set<String> = emptySet(),
    val allDown: Boolean = false,
    val lastSwitch: String? = null,
)

data class ExitInfo(val ip: String, val countryCode: String) {
    val country: String get() = Locale("", countryCode).displayCountry.ifBlank { countryCode }
}

/**
 * The profile this (main) process runs. One process = one profile: the profile is chosen before
 * the engine is created, and switching profiles means killing this process and starting a new one.
 */
object ProfileRuntime {
    const val RUNNING_FILE = "running_profile.txt"

    private val _profile = MutableStateFlow<BrowserProfile?>(null)
    val profileFlow: StateFlow<BrowserProfile?> = _profile.asStateFlow()
    val profile: BrowserProfile? get() = _profile.value

    /** Re-reads the running profile (e.g. after its note was edited). */
    fun reloadProfile(context: Context) {
        val cur = _profile.value ?: return
        ProfileManager.getInstance(context).getAllProfiles().firstOrNull { it.id == cur.id }?.let { _profile.value = it }
    }

    @Volatile private var gateway: ProfileGateway? = null
    @Volatile private var denyServer: Socks5Server? = null
    @Volatile private var gatewayPort: Int = 0

    private val _status = MutableStateFlow(GatewayStatus())
    val status: StateFlow<GatewayStatus> = _status.asStateFlow()

    /** A profile is a persistent identity: do not wipe its cookies/session when the engine stops. */
    private val persistencePrefs: Map<String, Any> = mapOf(
        "privacy.clearOnShutdown.cookies" to false,
        "privacy.clearOnShutdown.sessions" to false,
    )

    /** Called once when Components is created: picks the profile, starts its gateway, returns the storage context. */
    fun contextFor(app: Application): Context {
        val p = ProfileManager.getInstance(app).getActiveProfile()
        _profile.value = p
        startNetwork(p)
        runCatching { File(app.filesDir, RUNNING_FILE).writeText("${p.id}\n${Process.myPid()}\n") }
        return if (p.isDefault) app else ProfileContext(app, p)
    }

    private fun startNetwork(p: BrowserProfile) {
        if (p.proxies.isEmpty()) return // intentionally direct
        _status.value = GatewayStatus(currentProxyId = p.proxies.first().id)
        try {
            val g = ProfileGateway(p.proxies, listener = ::onPoolEvent)
            gatewayPort = g.start()
            gateway = g
        } catch (e: Exception) {
            // Invalid proxy configuration: fail closed (everything is refused), never go direct.
            val s = Socks5Server { _, _ -> throw AllUpstreamsDownException("invalid proxy configuration") }
            gatewayPort = s.start()
            denyServer = s
            _status.update { it.copy(allDown = true) }
        }
    }

    private fun onPoolEvent(e: PoolEvent) {
        _status.update { s ->
            when (e) {
                is PoolEvent.Switched -> s.copy(currentProxyId = e.toId, lastSwitch = "${e.fromId} -> ${e.toId}", allDown = false)
                is PoolEvent.UpstreamDown -> s.copy(downProxyIds = s.downProxyIds + e.id)
                is PoolEvent.Recovered -> s.copy(downProxyIds = s.downProxyIds - e.id, allDown = false)
                PoolEvent.AllDown -> s.copy(allDown = true)
            }
        }
    }

    /** Extra engine preferences for this profile (merged into the Gecko config file). */
    fun extraPrefs(): Map<String, Any> {
        val p = profile ?: return persistencePrefs
        val m = LinkedHashMap<String, Any>(persistencePrefs)
        if (p.proxies.isNotEmpty()) m.putAll(GeckoProxyPrefs.forGateway(gatewayPort, webRtcEnabled = false))
        if (p.language.isNotBlank()) m["intl.accept_languages"] = acceptLanguages(p.language)
        return m
    }

    /** Own engine data directory for non-default profiles, plus the (experimental) time zone. */
    fun applyTo(builder: GeckoRuntimeSettings.Builder, context: Context) {
        val p = profile ?: return
        (context as? ProfileContext)?.let {
            builder.arguments(arrayOf("-profile", it.geckoProfileDir().absolutePath))
        }
        if (p.timezone.isNotBlank()) {
            // Experiment: Gecko reads TZ from its environment at startup.
            builder.extras(Bundle().apply { putString("env0", "TZ=${p.timezone.trim()}") })
        }
    }

    private fun acceptLanguages(tag: String): String {
        val t = tag.trim()
        val base = t.substringBefore('-')
        return if (base.equals(t, ignoreCase = true)) t else "$t, $base"
    }

    /**
     * Exit IP and country as seen from outside, fetched through the profile's own proxy chain
     * (or directly if the profile intentionally has no proxy). Blocking: call off the main thread.
     */
    fun fetchExitInfo(): ExitInfo? {
        val p = profile ?: return null
        if (denyServer != null) return null
        val host = "cp.cloudflare.com"
        val request = "GET /cdn-cgi/trace HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n".toByteArray()
        return try {
            val text = if (p.proxies.isNotEmpty()) {
                val pool = gateway?.pool ?: return null
                pool.connect(host, 80).use { t ->
                    t.setReadTimeout(8000)
                    t.output.write(request)
                    t.output.flush()
                    t.input.readBytes().toString(Charsets.ISO_8859_1)
                }
            } else {
                Socket().use { s ->
                    s.connect(InetSocketAddress(host, 80), 8000)
                    s.soTimeout = 8000
                    s.getOutputStream().write(request)
                    s.getOutputStream().flush()
                    s.getInputStream().readBytes().toString(Charsets.ISO_8859_1)
                }
            }
            val map = text.lines().mapNotNull { l -> l.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1].trim() } }.toMap()
            val ip = map["ip"] ?: return null
            ExitInfo(ip, map["loc"] ?: "")
        } catch (_: Exception) {
            null
        }
    }
}
