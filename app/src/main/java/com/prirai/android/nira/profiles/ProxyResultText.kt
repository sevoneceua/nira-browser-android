package com.prirai.android.nira.profiles

import com.prirai.android.nira.proxy.ProxyTester
import java.util.Locale

/** "✓ 143 ms · 203.0.113.7 · Netherlands (NL) · Europe/Amsterdam" */
internal fun ProxyTester.Result.Ok.summary(): String {
    val g = geo
    val parts = ArrayList<String>()
    parts += "✓ $millis ms"
    if (g != null) {
        parts += g.ip
        if (g.countryCode.isNotBlank()) {
            val name = Locale("", g.countryCode).displayCountry.ifBlank { g.country }
            parts += "$name (${g.countryCode})"
        }
        if (g.timezone.isNotBlank()) parts += g.timezone
    }
    return parts.joinToString(" · ")
}

/** Public alias used by the home page card. */
fun ProxyTester.Result.Ok.summaryText(): String = summary()
