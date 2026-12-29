package com.voiceinput

import android.annotation.SuppressLint
import android.content.Context
import com.voiceinput.config.PreferencesManager

/** The user's settings that tests change. [restore] returns only when they are on disk: the test process ends right after. */
class SavedSettings(private val context: Context) {

    private val prefs = PreferencesManager(context)
    private val keepRecordings = prefs.keepRecordings
    private val personalWords = prefs.personalWords

    @SuppressLint("ApplySharedPref")
    fun restore() {
        prefs.keepRecordings = keepRecordings
        prefs.personalWords = personalWords
        context.getSharedPreferences("voice_ime_prefs", Context.MODE_PRIVATE).edit().commit() // waits for the writes above
    }
}
