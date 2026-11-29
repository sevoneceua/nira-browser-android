package com.prirai.android.nira.profiles

import android.content.Context
import android.text.InputType
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import com.prirai.android.nira.R
import com.prirai.android.nira.browser.profile.ProfileManager
import com.prirai.android.nira.browser.profile.ProfileRuntime

/** Edit the note of the profile that is running right now, without closing it. */
object ProfileNoteDialog {
    fun show(context: Context) {
        val running = ProfileRuntime.profile ?: return
        val input = EditText(context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 4
            setText(running.note)
            setSelection(text.length)
            hint = context.getString(R.string.np_field_note)
        }
        AlertDialog.Builder(context)
            .setTitle(context.getString(R.string.np_note_title, running.name))
            .setView(input)
            .setPositiveButton(R.string.np_action_save) { _, _ ->
                val manager = ProfileManager.getInstance(context)
                val current = manager.getAllProfiles().firstOrNull { it.id == running.id } ?: running
                manager.updateProfile(current.copy(note = input.text.toString().trim()))
                ProfileRuntime.reloadProfile(context)
            }
            .setNegativeButton(R.string.np_action_cancel, null)
            .show()
    }
}
