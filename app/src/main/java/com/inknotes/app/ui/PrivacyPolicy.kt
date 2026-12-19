package com.inknotes.app.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.method.LinkMovementMethod
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.text.HtmlCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.inknotes.app.R

/**
 * The privacy policy, shown in the app (Google Play asks for it both on the store listing and
 * inside the app). The text ships with the app so it works offline; when
 * [R.string.privacy_policy_url] is set to the published copy, the dialog also links to it.
 */
object PrivacyPolicy {

    fun show(context: Context) {
        val pad = (20 * context.resources.displayMetrics.density).toInt()
        val text = TextView(context).apply {
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
            text = HtmlCompat.fromHtml(context.getString(R.string.privacy_policy_text), HtmlCompat.FROM_HTML_MODE_COMPACT)
            movementMethod = LinkMovementMethod.getInstance()
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        val url = context.getString(R.string.privacy_policy_url).trim()
        val b = MaterialAlertDialogBuilder(context)
            .setTitle(R.string.privacy_policy)
            .setView(ScrollView(context).apply { addView(text) })
            .setPositiveButton(android.R.string.ok, null)
        if (url.startsWith("https://")) {
            b.setNeutralButton(R.string.privacy_policy_online) { _, _ ->
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                } catch (_: ActivityNotFoundException) {
                }
            }
        }
        b.show()
    }
}
