package moe.ono.hooks.item.developer

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

/** Small, dependency-free UI primitives shared by TNT's in-process panels. */
internal object TNTUi {
    fun rounded(context: Context, fill: Int = TNTColors.cardBackground, stroke: Int = TNTColors.cardStroke, radiusDp: Int = 16): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpOf(context, radiusDp).toFloat()
            setColor(fill)
            setStroke(dpOf(context, 1), stroke)
        }

    fun ripple(context: Context, radiusDp: Int = 16): RippleDrawable =
        RippleDrawable(
            ColorStateList.valueOf(TNTColors.ripple),
            rounded(context, TNTColors.cardBackground, TNTColors.cardStroke, radiusDp),
            rounded(context, TNTColors.paperBright, Color.TRANSPARENT, radiusDp)
        )

    fun card(context: Context, paddingDp: Int = 14): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpOf(context, paddingDp), dpOf(context, paddingDp), dpOf(context, paddingDp), dpOf(context, paddingDp))
            background = ripple(context)
            isClickable = true
            isFocusable = true
        }

    fun chip(context: Context, text: String): TextView =
        TextView(context).apply {
            this.text = text
            textSize = 11f
            setTextColor(TNTColors.accent)
            setPadding(dpOf(context, 9), dpOf(context, 4), dpOf(context, 9), dpOf(context, 4))
            background = rounded(context, 0x22F54510, TNTColors.paperLine, 24)
        }

    fun searchField(context: Context, hint: String): EditText =
        EditText(context).apply {
            this.hint = hint
            textSize = 14f
            setSingleLine(true)
            setTextColor(TNTColors.textPrimary)
            setHintTextColor(TNTColors.textMuted)
            setPadding(dpOf(context, 14), 0, dpOf(context, 14), 0)
            background = rounded(context, TNTColors.paperBright, TNTColors.paperLine, 14)
            minHeight = dpOf(context, 48)
            contentDescription = hint
        }


    /** Consistent cloud-theme action button for every TNT settings panel. */
    fun styleButton(context: Context, button: Button, primary: Boolean = false) {
        val fill = if (primary) TNTColors.accent else TNTColors.paperRaised
        val stroke = if (primary) TNTColors.accent else TNTColors.paperLine
        button.apply {
            isAllCaps = false
            textSize = 13f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(if (primary) Color.WHITE else TNTColors.ink)
            minHeight = dpOf(context, 46)
            minimumHeight = dpOf(context, 46)
            setPadding(dpOf(context, 14), dpOf(context, 8), dpOf(context, 14), dpOf(context, 8))
            gravity = Gravity.CENTER
            background = RippleDrawable(
                ColorStateList.valueOf(TNTColors.ripple),
                rounded(context, fill, stroke, 14),
                rounded(context, TNTColors.paperBright, Color.TRANSPARENT, 14)
            )
            stateListAnimator = null
            elevation = 0f
        }
    }

    fun sectionCard(context: Context, paddingDp: Int = 14): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpOf(context, paddingDp), dpOf(context, paddingDp), dpOf(context, paddingDp), dpOf(context, paddingDp))
            background = rounded(context, TNTColors.cardBackground, TNTColors.cardStroke, 18)
        }

    fun emptyState(context: Context, title: String, detail: String): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dpOf(context, 20), dpOf(context, 28), dpOf(context, 20), dpOf(context, 28))
            addView(TextView(context).apply {
                text = title
                textSize = 15f
                gravity = Gravity.CENTER
                setTextColor(TNTColors.textPrimary)
            }, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            addView(TextView(context).apply {
                text = detail
                textSize = 12f
                gravity = Gravity.CENTER
                setTextColor(TNTColors.textMuted)
                setPadding(0, dpOf(context, 8), 0, 0)
            }, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

    fun listHeight(context: Context, count: Int, rowHeightDp: Int = 76, maxHeightDp: Int = 440): Int =
        dpOf(context, (count.coerceAtLeast(1) * rowHeightDp).coerceIn(112, maxHeightDp))

    fun label(context: Context, text: String, sizeSp: Float = 13f, color: Int = TNTColors.textPrimary, bold: Boolean = false): TextView =
        TextView(context).apply {
            this.text = text
            textSize = sizeSp
            setTextColor(color)
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
        }

    fun spacer(context: Context, heightDp: Int): View = View(context).apply {
        layoutParams = LinearLayout.LayoutParams(1, dpOf(context, heightDp))
    }
}
