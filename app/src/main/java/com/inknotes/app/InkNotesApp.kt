package com.inknotes.app

import android.app.Application
import com.inknotes.app.ui.ThemeSettings
import com.inknotes.app.ui.Vault

class InkNotesApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Light, dark or follow the system, as chosen in the Theme menu.
        ThemeSettings.apply(this)
        // Passwords are asked again whenever the app comes back from the background.
        Vault.watch(this)
        // The AI study tools are gone: forget any Claude API key an earlier version saved.
        runCatching { deleteSharedPreferences(LEGACY_AI_PREFS) }
    }

    private companion object {
        const val LEGACY_AI_PREFS = "ai"
    }
}
