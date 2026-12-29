package com.voiceinput

import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding

/** Android 15 draws every app behind the status and navigation bars; this keeps the content out from under them. */
fun View.keepClearOfSystemBars() {
    ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
        val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        view.updatePadding(top = bars.top, bottom = bars.bottom)
        insets
    }
}
