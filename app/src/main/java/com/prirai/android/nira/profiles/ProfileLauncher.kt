package com.prirai.android.nira.profiles

import android.app.Activity
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.Process
import com.prirai.android.nira.BrowserActivity
import com.prirai.android.nira.browser.profile.BrowserProfile
import com.prirai.android.nira.browser.profile.ProfileManager
import com.prirai.android.nira.browser.profile.ProfileRuntime
import java.io.File

/**
 * Runs in the ":profiles" process. The browser (and its engine) lives in the main process and
 * serves exactly one profile; switching means ending that process and starting a new one.
 */
object ProfileLauncher {
    /** Id of the profile the main process is running right now, or null if the browser is not running. */
    fun runningProfileId(context: Context): String? {
        val lines = runCatching { File(context.filesDir, ProfileRuntime.RUNNING_FILE).readLines() }.getOrNull() ?: return null
        val id = lines.getOrNull(0)?.takeIf { it.isNotBlank() } ?: return null
        val pid = lines.getOrNull(1)?.trim()?.toIntOrNull() ?: return null
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val alive = am.runningAppProcesses?.any { it.pid == pid && it.processName == context.packageName } == true
        return if (alive) id else null
    }

    private fun browserIntent(context: Context) = Intent(context, BrowserActivity::class.java)

    /** Bring the already running browser back to the front. */
    fun resume(activity: Activity) {
        activity.startActivity(browserIntent(activity))
    }

    /**
     * Launch [profile]. With [replaceRunning] the browser process of the previously running
     * profile is ended first (its tabs were already saved when it went to the background).
     */
    fun start(activity: Activity, profile: BrowserProfile, replaceRunning: Boolean) {
        val manager = ProfileManager.getInstance(activity)
        manager.markLaunched(profile)
        manager.setActiveProfile(manager.getAllProfiles().firstOrNull { it.id == profile.id } ?: profile)
        if (!replaceRunning) {
            activity.startActivity(browserIntent(activity))
            return
        }
        val app = activity.applicationContext
        killBrowserProcesses(app)
        Handler(Looper.getMainLooper()).postDelayed({
            app.startActivity(
                browserIntent(app).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            )
        }, 700)
    }

    /**
     * Ends the running browser session. The browser saved its tabs when it went to the
     * background; a short delay lets that finish before the processes are ended.
     */
    fun closeRunning(context: Context, onDone: () -> Unit) {
        val app = context.applicationContext
        Handler(Looper.getMainLooper()).postDelayed({
            killBrowserProcesses(app)
            runCatching { File(app.filesDir, ProfileRuntime.RUNNING_FILE).delete() }
            onDone()
        }, 900)
    }

    /** Ends the main process and the engine's child processes; keeps this (list) process. */
    private fun killBrowserProcesses(context: Context) {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val me = Process.myPid()
        am.runningAppProcesses?.filter { it.pid != me && it.processName.startsWith(context.packageName) }
            ?.forEach { Process.killProcess(it.pid) }
    }
}
