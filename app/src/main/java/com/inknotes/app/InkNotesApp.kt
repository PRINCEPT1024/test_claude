package com.inknotes.app

import android.app.Application
import com.inknotes.app.ui.ThemeSettings

class InkNotesApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Light, dark or follow the system, as chosen in the Theme menu.
        ThemeSettings.apply(this)
    }
}
