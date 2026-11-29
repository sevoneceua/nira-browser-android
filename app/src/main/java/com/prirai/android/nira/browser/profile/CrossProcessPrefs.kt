package com.prirai.android.nira.browser.profile

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/**
 * Tiny key-value store shared by every process of the app (the profile list runs in its own
 * ":profiles" process, the browser in the main one). SharedPreferences is not safe across
 * processes, so this keeps one JSON file, re-reads it when it changes, and does every write as
 * lock -> read latest -> modify -> atomic rename.
 *
 * Must be created with the REAL application context (not a [ProfileContext]).
 */
class CrossProcessPrefs(context: Context, name: String) {
    private val file = File(context.filesDir, "$name.json")
    private val lockFile = File(context.filesDir, "$name.lock")
    private var cache = JSONObject()
    private var stamp = Pair(-1L, -1L)

    init {
        // One-time import of the former SharedPreferences file.
        if (!file.exists()) {
            withLock {
                if (!file.exists()) {
                    val sp = context.getSharedPreferences(name, Context.MODE_PRIVATE)
                    val obj = JSONObject()
                    for ((k, v) in sp.all) {
                        when (v) {
                            is String -> obj.put(k, v)
                            is Boolean -> obj.put(k, v)
                        }
                    }
                    writeAtomic(obj)
                }
            }
        }
    }

    class Editor internal constructor(private val obj: JSONObject) {
        fun putString(key: String, value: String?) {
            if (value == null) obj.remove(key) else obj.put(key, value)
        }

        fun putBoolean(key: String, value: Boolean) {
            obj.put(key, value)
        }

        fun remove(key: String) {
            obj.remove(key)
        }
    }

    fun getString(key: String, default: String?): String? = synchronized(this) {
        val o = load()
        if (o.has(key)) o.optString(key) else default
    }

    fun getBoolean(key: String, default: Boolean): Boolean = synchronized(this) {
        val o = load()
        if (o.has(key)) o.optBoolean(key, default) else default
    }

    fun edit(block: Editor.() -> Unit) {
        synchronized(this) {
            withLock {
                val obj = readFile()
                Editor(obj).block()
                writeAtomic(obj)
                cache = obj
                stamp = currentStamp()
            }
        }
    }

    private fun currentStamp() = if (file.exists()) file.lastModified() to file.length() else -2L to -2L

    private fun load(): JSONObject {
        val s = currentStamp()
        if (s != stamp) {
            cache = readFile()
            stamp = s
        }
        return cache
    }

    private fun readFile(): JSONObject = try {
        if (file.exists()) JSONObject(file.readText()) else JSONObject()
    } catch (_: Exception) {
        JSONObject()
    }

    private fun writeAtomic(obj: JSONObject) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(obj.toString())
        if (!tmp.renameTo(file)) {
            file.writeText(obj.toString())
            tmp.delete()
        }
    }

    private fun <T> withLock(block: () -> T): T {
        val raf = RandomAccessFile(lockFile, "rw")
        try {
            val lock = raf.channel.lock()
            try {
                return block()
            } finally {
                lock.release()
            }
        } finally {
            raf.close()
        }
    }
}
