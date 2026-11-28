package com.prirai.android.nira.profiles

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.prirai.android.nira.BrowserActivity
import com.prirai.android.nira.browser.profile.BrowserProfile
import com.prirai.android.nira.browser.profile.ProfileManager

/**
 * Start screen: the list of profiles. Choosing one launches the browser with that profile.
 * (Interim step: the browser still runs in the same process; the next step restarts the process
 * so every profile gets its own engine data directory.)
 */
class ProfilesActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ProfilesTheme {
                ProfilesApp(onLaunch = ::launchProfile)
            }
        }
    }

    private fun launchProfile(profile: BrowserProfile) {
        val manager = ProfileManager.getInstance(this)
        manager.markLaunched(profile)
        manager.setActiveProfile(manager.getAllProfiles().firstOrNull { it.id == profile.id } ?: profile)
        startActivity(Intent(this, BrowserActivity::class.java))
        finish()
    }
}

@Composable
private fun ProfilesTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val context = LocalContext.current
    val scheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

@Composable
private fun ProfilesApp(onLaunch: (BrowserProfile) -> Unit) {
    val context = LocalContext.current
    val manager = remember { ProfileManager.getInstance(context) }
    var version by remember { mutableIntStateOf(0) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    var creating by rememberSaveable { mutableStateOf(false) }

    val profiles = remember(version) {
        manager.getAllProfiles().sortedBy { it.name.lowercase() }
    }

    if (creating || editingId != null) {
        BackHandler { creating = false; editingId = null }
        val existing = editingId?.let { id -> profiles.firstOrNull { it.id == id } }
        ProfileEditScreen(
            profile = existing,
            onSave = { saved ->
                if (existing == null) manager.addProfile(saved) else manager.updateProfile(saved)
                creating = false; editingId = null; version++
            },
            onDelete = existing?.takeIf { !it.isDefault }?.let { p ->
                {
                    manager.deleteProfile(p.id)
                    creating = false; editingId = null; version++
                }
            },
            onClose = { creating = false; editingId = null },
        )
    } else {
        ProfilesListScreen(
            profiles = profiles,
            onLaunch = onLaunch,
            onEdit = { editingId = it.id },
            onAdd = { creating = true },
        )
    }
}
