package com.inknotes.app.ui

import android.content.Context
import android.content.res.Configuration
import androidx.appcompat.app.AppCompatDelegate
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.inknotes.app.R

/** The app theme (system / light / dark) and whether pages go dark with it. */
object ThemeSettings {

    private const val PREFS = "settings"
    private const val KEY_THEME = "theme_mode"
    private const val KEY_DARK_PAGES = "dark_pages"

    private val MODES = intArrayOf(
        AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM,
        AppCompatDelegate.MODE_NIGHT_NO,
        AppCompatDelegate.MODE_NIGHT_YES,
    )

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun mode(context: Context): Int =
        prefs(context).getInt(KEY_THEME, AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM).takeIf { it in MODES }
            ?: AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM

    fun apply(context: Context) {
        AppCompatDelegate.setDefaultNightMode(mode(context))
    }

    /** Ask for the theme; changing it restyles every open screen. */
    fun showDialog(context: Context) {
        val labels = arrayOf(
            context.getString(R.string.theme_system),
            context.getString(R.string.theme_light),
            context.getString(R.string.theme_dark),
        )
        val current = MODES.indexOf(mode(context)).coerceAtLeast(0)
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.theme)
            .setSingleChoiceItems(labels, current) { dialog, which ->
                dialog.dismiss()
                if (which == current) return@setSingleChoiceItems
                prefs(context).edit().putInt(KEY_THEME, MODES[which]).apply()
                AppCompatDelegate.setDefaultNightMode(MODES[which])
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    fun isNight(context: Context): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    /** "Dark pages in dark mode" (on by default). */
    fun darkPagesEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_DARK_PAGES, true)

    fun setDarkPagesEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_DARK_PAGES, enabled).apply()
    }

    /** Should notes be shown with dark pages right now? */
    fun darkPages(context: Context): Boolean = isNight(context) && darkPagesEnabled(context)
}
