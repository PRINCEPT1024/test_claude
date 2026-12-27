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
        // Following a link back to an open note closes the screens on top of it.
        com.inknotes.app.ui.LinkNav.register(this)
        // Words in pictures and PDF pages are read in the background, so search finds them.
        val repo = com.inknotes.app.data.NoteRepository.get(this)
        repo.onMediaAdded = { runCatching { com.inknotes.app.data.TextScanner.schedule(this) } }
        repo.onMediaAdded?.invoke()
        // The AI study tools are gone: forget any Claude API key an earlier version saved.
        runCatching { deleteSharedPreferences(LEGACY_AI_PREFS) }
    }

    private companion object {
        const val LEGACY_AI_PREFS = "ai"
    }
}
