package com.inknotes.app.ui

import android.app.Activity
import android.content.res.ColorStateList
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.divider.MaterialDivider
import com.google.android.material.materialswitch.MaterialSwitch

/**
 * A panel that slides up from the bottom with options in labelled groups: actions with an
 * icon and a line of explanation, on/off switches, and one-of-several choices. It keeps a long
 * list of options readable where a plain menu would be a wall of text.
 */
class OptionSheet(private val activity: Activity, title: String) {
    private val density = activity.resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()

    private val dialog = BottomSheetDialog(activity)
    private val box = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, dp(4), 0, dp(20))
    }
    private val secondary = MaterialColors.getColor(box, com.google.android.material.R.attr.colorOnSurfaceVariant)
    private val primary = MaterialColors.getColor(box, androidx.appcompat.R.attr.colorPrimary)
    private var sections = 0

    init {
        box.addView(TextView(activity).apply {
            text = title
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleLarge)
            setPadding(dp(24), dp(8), dp(24), dp(4))
        })
        dialog.setContentView(NestedScrollView(activity).apply { addView(box) })
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
    }

    /** A group's heading; groups after the first are set apart by a thin line. */
    fun section(name: String?): OptionSheet {
        if (sections++ > 0) box.addView(MaterialDivider(activity).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(8); bottomMargin = dp(4)
            }
        })
        if (name != null) box.addView(TextView(activity).apply {
            text = name
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge)
            setTextColor(primary)
            setPadding(dp(24), dp(12), dp(24), dp(4))
        })
        return this
    }

    private fun row(icon: Int?, title: String, sub: String?, end: View? = null): LinearLayout {
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(24), dp(8), dp(16), dp(8))
            val ripple = TypedValue()
            activity.theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)
            setBackgroundResource(ripple.resourceId)
            isClickable = true
            isFocusable = true
        }
        if (icon != null) row.addView(ImageView(activity).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(secondary)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            layoutParams = LinearLayout.LayoutParams(dp(24), dp(24)).apply { marginEnd = dp(20) }
        })
        val texts = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(activity).apply {
                text = title
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
            })
            if (!sub.isNullOrBlank()) addView(TextView(activity).apply {
                text = sub
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
                setTextColor(secondary)
            })
        }
        row.addView(texts)
        if (end != null) row.addView(end)
        box.addView(row)
        return row
    }

    /** A row that closes the panel and does [onClick]. */
    fun action(title: String, sub: String? = null, icon: Int? = null, onClick: () -> Unit): OptionSheet {
        row(icon, title, sub).setOnClickListener { dialog.dismiss(); onClick() }
        return this
    }

    /** An on/off row; the panel stays open so several can be changed in one go. */
    fun toggle(title: String, sub: String? = null, icon: Int? = null, checked: Boolean, onChange: (Boolean) -> Unit): OptionSheet {
        val sw = MaterialSwitch(activity).apply {
            isChecked = checked
            // The whole row is the control for touch and for screen readers.
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val r = row(icon, title, sub, sw)
        r.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = android.widget.Switch::class.java.name
                info.isCheckable = true
                info.isChecked = sw.isChecked
            }
        }
        r.setOnClickListener {
            sw.isChecked = !sw.isChecked
            onChange(sw.isChecked)
        }
        return this
    }

    /** One of several, as chips; picking applies at once and the panel stays open. */
    fun choices(labels: List<String>, selected: Int, enabled: (Int) -> Boolean = { true }, note: String? = null, onPick: (Int) -> Unit): OptionSheet {
        val group = ChipGroup(activity).apply {
            isSingleSelection = true
            isSelectionRequired = true
            setPadding(dp(24), dp(4), dp(24), dp(4))
        }
        labels.forEachIndexed { i, label ->
            group.addView(Chip(activity).apply {
                setChipDrawable(
                    com.google.android.material.chip.ChipDrawable.createFromAttributes(
                        activity, null, 0, com.google.android.material.R.style.Widget_Material3_Chip_Filter,
                    ),
                )
                id = View.generateViewId()
                text = label
                isCheckable = true
                isChecked = i == selected
                isEnabled = enabled(i)
                setOnClickListener { if (isChecked) onPick(i) }
            })
        }
        box.addView(group)
        if (note != null) box.addView(TextView(activity).apply {
            text = note
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall)
            setTextColor(secondary)
            setPadding(dp(24), 0, dp(24), dp(4))
        })
        return this
    }

    fun show() = dialog.show()
}
