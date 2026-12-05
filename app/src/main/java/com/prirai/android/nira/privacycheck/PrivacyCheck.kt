package com.prirai.android.nira.privacycheck

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.prirai.android.nira.R
import com.prirai.android.nira.browser.profile.ProfileRuntime
import com.prirai.android.nira.ext.components
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import mozilla.components.concept.engine.EngineSession
import mozilla.components.concept.engine.webextension.MessageHandler
import mozilla.components.concept.engine.webextension.Port
import mozilla.components.concept.engine.webextension.WebExtension
import org.json.JSONObject

enum class CheckStatus { OK, WARN, BAD, INFO }

data class CheckRow(val title: String, val value: String, val status: CheckStatus, val note: String = "")

sealed interface CheckState {
    data object Idle : CheckState
    data object Running : CheckState
    data class Done(val rows: List<CheckRow>, val atMillis: Long) : CheckState
    data class Failed(val reason: String) : CheckState
}

/**
 * Extended privacy check shown on the profile start page. The engine loads BrowserScan in a
 * hidden session (so it sees exactly what a website would see: same proxy, same fingerprint);
 * the "niraex-check" built-in extension reads the finished result page and passes it here.
 *
 * Note: this reads a third-party page's text, so it can break when that site changes.
 */
object PrivacyCheck {
    private const val TAG = "PrivacyCheck"
    private const val PORT_NAME = "niraex.check"
    const val EXTENSION_ID = "niraex-check@niraex.local"
    const val EXTENSION_URL = "resource://android/assets/extensions/niraex-check/"
    private const val SCAN_URL = "https://www.browserscan.net/"
    private const val CONTAINER = "niraex-check"
    private const val TIMEOUT_MS = 120_000L

    private val _state = MutableStateFlow<CheckState>(CheckState.Idle)
    val state: StateFlow<CheckState> = _state.asStateFlow()

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var bridgeReady = false
    @Volatile private var autoStarted = false
    private var session: EngineSession? = null
    private var timeout: Runnable? = null
    private var appContext: Context? = null
    @Volatile private var waitingForBridge = false

    /** Called once the built-in extension is installed. */
    fun attach(extension: WebExtension) {
        val handler = object : MessageHandler {
            override fun onPortConnected(port: Port) {
                bridgeReady = true
                if (waitingForBridge) {
                    waitingForBridge = false
                    appContext?.let { ctx -> main.post { startScan(ctx) } }
                }
            }

            override fun onPortDisconnected(port: Port) {
                bridgeReady = false
            }

            override fun onPortMessage(message: Any, port: Port) {
                val json = message as? JSONObject ?: return
                if (json.optString("type") != "niraex.check.result") return
                val result = json.optJSONObject("result") ?: return
                main.post { finish(result) }
            }
        }
        extension.registerBackgroundMessageHandler(PORT_NAME, handler)
    }

    /** Runs the check once per browser start (when the start page opens); never repeats by itself. */
    fun ensureStarted(context: Context) {
        if (autoStarted) return
        autoStarted = true
        start(context)
    }

    fun start(context: Context) {
        if (_state.value == CheckState.Running) return
        _state.value = CheckState.Running
        appContext = context.applicationContext
        if (bridgeReady) startScan(context.applicationContext) else waitingForBridge = true
        timeout?.let { main.removeCallbacks(it) }
        timeout = Runnable { fail("timeout") }.also { main.postDelayed(it, TIMEOUT_MS) }
    }

    private fun startScan(context: Context) {
        try {
            closeSession()
            val engine = context.components.engine
            val s = engine.createSession(false, CONTAINER)
            session = s
            s.loadUrl(SCAN_URL)
        } catch (t: Throwable) {
            Log.w(TAG, "could not start the scan", t)
            fail(t.javaClass.simpleName)
        }
    }

    private fun finish(result: JSONObject) {
        if (_state.value != CheckState.Running) return
        timeout?.let { main.removeCallbacks(it) }
        closeSession()
        val rows = try {
            summarize(appContext ?: return, result)
        } catch (t: Throwable) {
            Log.w(TAG, "could not read the result", t)
            _state.value = CheckState.Failed("unreadable result")
            return
        }
        _state.value = CheckState.Done(rows, System.currentTimeMillis())
    }

    private fun fail(reason: String) {
        timeout?.let { main.removeCallbacks(it) }
        waitingForBridge = false
        closeSession()
        if (_state.value == CheckState.Running) _state.value = CheckState.Failed(reason)
    }

    private fun closeSession() {
        session?.let { runCatching { it.close() } }
        session = null
    }

    /** Port of the page checks (status colours and consistency rules). */
    internal fun summarize(context: Context, r: JSONObject): List<CheckRow> {
        val s = r.optJSONObject("summary") ?: JSONObject()
        val sections = r.optJSONObject("sections") ?: JSONObject()
        val ip = sections.optJSONObject("IP address") ?: JSONObject()
        val sw = sections.optJSONObject("Software") ?: JSONObject()
        val hw = sections.optJSONObject("Hardware") ?: JSONObject()
        fun str(o: JSONObject, k: String) = o.optString(k, "")
        fun bare(v: String) = v.replace(Regex("\\(.*?\\)"), "").trim()
        val rows = ArrayList<CheckRow>()
        fun add(titleRes: Int, value: String, status: CheckStatus, note: String = "") =
            rows.add(CheckRow(context.getString(titleRes), value.ifBlank { "—" }, status, note))
        val no = Regex("^no$", RegexOption.IGNORE_CASE)

        add(R.string.np_chk_ip, "${str(s, "ip")} — ${str(s, "place")}", CheckStatus.INFO)
        // does BrowserScan see the same IP as our own lookup through the proxy chain?
        val ours = ProfileRuntime.lastKnownExitIp
        if (ours != null && str(s, "ip").isNotBlank()) {
            val same = ours == str(s, "ip")
            add(R.string.np_chk_same_ip, ours, if (same) CheckStatus.OK else CheckStatus.WARN,
                if (same) "" else context.getString(R.string.np_chk_same_ip_note))
        }
        add(R.string.np_chk_isp, str(s, "ISP"), CheckStatus.INFO)
        add(R.string.np_chk_proxy, str(s, "Proxy"), if (no.matches(str(s, "Proxy"))) CheckStatus.OK else CheckStatus.WARN)
        val webrtc = bare(str(ip, "WebRTC"))
        val webrtcOk = webrtc.isEmpty() || webrtc == str(s, "ip")
        add(R.string.np_chk_webrtc, str(ip, "WebRTC").ifBlank { "—" }, if (webrtcOk) CheckStatus.OK else CheckStatus.BAD,
            if (webrtcOk) "" else context.getString(R.string.np_chk_webrtc_note))
        val dns = str(s, "DNS Leak")
        val more = Regex("(\\d+) more").find(dns)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        add(R.string.np_chk_dns, dns, CheckStatus.INFO, context.getString(R.string.np_chk_dns_note, 1 + more))
        val tzIp = str(s, "IP Time Zone")
        val tzBrowser = str(sw, "Time Zone")
        val tzOk = tzIp.isNotBlank() && tzBrowser.contains(tzIp)
        add(R.string.np_chk_timezone, "$tzIp / $tzBrowser", if (tzOk) CheckStatus.OK else CheckStatus.BAD,
            if (tzOk) "" else context.getString(R.string.np_chk_timezone_note))
        add(R.string.np_chk_language, "${str(s, "language")} (${str(sw, "Languages")})", CheckStatus.INFO)
        add(R.string.np_chk_browser, "${str(s, "Browser")}, ${str(s, "Platform")}", CheckStatus.INFO)
        add(R.string.np_chk_screen, "${str(hw, "Screen Resolution")}, ${str(hw, "Touch Support")}", CheckStatus.INFO)
        add(R.string.np_chk_gpu, str(hw, "Unmasked Renderer"), CheckStatus.INFO)
        add(R.string.np_chk_bot, str(s, "Bot Detection"), if (no.matches(str(s, "Bot Detection"))) CheckStatus.OK else CheckStatus.BAD)
        val a = str(s, "authenticity").filter { it.isDigit() }.toIntOrNull()
        add(R.string.np_chk_authenticity, str(s, "authenticity"),
            when {
                a == null -> CheckStatus.INFO
                a >= 90 -> CheckStatus.OK
                a >= 70 -> CheckStatus.WARN
                else -> CheckStatus.BAD
            })
        return rows
    }
}
