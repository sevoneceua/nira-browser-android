package com.prirai.android.nira.components

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import java.io.File

/**
 * DEBUG-ONLY experiment #1: does GeckoView honour `-profile <dir>` passed through
 * GeckoRuntimeSettings.Builder.arguments()? If yes, every Nira profile can own a full,
 * separate Gecko data directory (cookies, extensions, storage, prefs) and deleting a
 * profile is just deleting a folder.
 *
 * The report is logged (tag NiraSpike), shown as a Toast and saved to
 * <externalFilesDir>/spike-report.txt.
 */
object ProfileSpike {
    private const val TAG = "NiraSpike"

    fun profileDir(context: Context): File =
        File(context.filesDir, "spike-profiles/p1").apply { mkdirs() }

    private fun listing(dir: File): String {
        val files = dir.listFiles()?.sortedBy { it.name }.orEmpty()
        if (files.isEmpty()) return "  (empty or missing)"
        return files.joinToString("\n") { f ->
            "  ${f.name}${if (f.isDirectory) "/" else "  ${f.length()} B"}"
        }
    }

    fun scheduleReport(context: Context) {
        val app = context.applicationContext
        val handler = Handler(Looper.getMainLooper())
        // Check twice: Gecko creates its files lazily after startup.
        longArrayOf(15_000L, 60_000L).forEach { delay ->
            handler.postDelayed({ report(app, delay / 1000) }, delay)
        }
    }

    private fun report(context: Context, afterSeconds: Long) {
        val custom = profileDir(context)
        val defaultRoot = File(context.filesDir, "mozilla")
        val text = buildString {
            appendLine("NiraSpike report (+${afterSeconds}s)")
            appendLine("custom -profile dir: ${custom.absolutePath}")
            appendLine(listing(custom))
            appendLine("default gecko dir: ${defaultRoot.absolutePath}")
            appendLine(listing(defaultRoot))
            defaultRoot.listFiles()?.filter { it.isDirectory }?.forEach {
                appendLine("  inside ${it.name}:")
                appendLine(listing(it).prependIndent("  "))
            }
        }
        Log.i(TAG, text)
        runCatching {
            File(context.getExternalFilesDir(null), "spike-report.txt").writeText(text)
        }
        val customCount = custom.listFiles()?.size ?: 0
        val verdict = if (customCount > 0) "YES: -profile used ($customCount entries)"
        else "NO: custom dir still empty"
        Toast.makeText(context, "Spike +${afterSeconds}s: $verdict", Toast.LENGTH_LONG).show()
    }
}
