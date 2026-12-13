package moe.ono.hooks.item.developer

import android.app.AlertDialog
import android.content.Context
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView

/** Shared TNT panel palette. Every custom screen in 抓取区 uses these so text stays readable. */
internal object TNTColors {
    const val textPrimary = 0xFFEAF2FF.toInt()
    const val textSecondary = 0xFFBFD1EC.toInt()
    const val textMuted = 0xFF9AB0CF.toInt()
    const val accent = 0xFF8BDFFF.toInt()
    const val accentWarm = 0xFFD0B5FF.toInt()
    const val success = 0xFF42C99A.toInt()
    const val danger = 0xFFFF7D89.toInt()
    const val ripple = 0x557ACBFF
    const val cardBackground = 0x332A4568
    const val cardStroke = 0x665FBCFF
    const val panelTop = 0xFF172746.toInt()
    const val panelBottom = 0xFF111C35.toInt()
}

internal fun dpOf(context: Context, value: Int): Int {
    val density = context.resources.displayMetrics.density
    return (value * density + .5f).toInt()
}

/** Consistent midnight/nebula styling with readable system-dialog foregrounds. */
internal fun AlertDialog.Builder.showTNTStarfield(context: Context): AlertDialog {
    val dialog = create()
    dialog.show()
    dialog.window?.let { window ->
        window.setBackgroundDrawable(GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(0xFF172746.toInt(), 0xFF111C35.toInt(), 0xFF211B3D.toInt())
        ).apply {
            cornerRadius = dpOf(context, 24).toFloat()
            setStroke(dpOf(context, 1), 0x995FBCFF.toInt())
        })
        window.setLayout(
            (context.resources.displayMetrics.widthPixels * .92f).toInt().coerceAtMost(dpOf(context, 520)),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)\n        window.setDimAmount(0.58f)\n        window.statusBarColor = 0xFF111C35.toInt()
        window.navigationBarColor = 0xFF111C35.toInt()
    }
    dialog.window?.decorView?.post {
        enforceTNTDialogContrast(dialog)
        enforceReadableContent(dialog.window?.decorView)
    }
    return dialog
}

/**
 * Only style the platform-owned title/message/buttons/list.
 *
 * Do not recursively recolor custom content: some TNT screens intentionally use
 * light cards with dark text, and a global dark-text override makes those unreadable.
 */
internal fun enforceTNTDialogContrast(dialog: AlertDialog) {
    val context = dialog.context
    val titleId = context.resources.getIdentifier("alertTitle", "id", "android")
    dialog.findViewById<TextView>(titleId)?.setTextColor(TNTColors.textPrimary)
    dialog.findViewById<TextView>(android.R.id.message)?.apply {
        setTextColor(TNTColors.textPrimary)
        setLinkTextColor(TNTColors.accent)
    }
    dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(TNTColors.accent)
    dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(TNTColors.textSecondary)
    dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(TNTColors.accentWarm)
    dialog.listView?.let { list ->
        list.setBackgroundColor(TNTColors.panelTop)
        list.divider = ColorDrawable(0x554B6798)
        list.dividerHeight = 1
        list.setCacheColorHint(TNTColors.panelTop)
        for (index in 0 until list.childCount) {
            (list.getChildAt(index) as? TextView)?.setTextColor(TNTColors.textPrimary)
        }
    }
}

/**
 * Fixes "dark text on the dark TNT background" without touching deliberately styled cards.
 *
 * A TextView is only adjusted when it paints no background of its own and its current colour is
 * too dark to be legible over the panel gradient. Buttons, edit boxes and light cards keep
 * whatever they were given.
 */
internal fun enforceReadableContent(root: View?) {
    if (root == null) return
    var visited = 0

    fun luminance(color: Int): Float {
        val r = android.graphics.Color.red(color) / 255f
        val g = android.graphics.Color.green(color) / 255f
        val b = android.graphics.Color.blue(color) / 255f
        return 0.299f * r + 0.587f * g + 0.114f * b
    }

    /** Background brightness of a view, or null when it paints nothing visible. */
    fun backgroundTone(view: View): Boolean? {
        val background: Drawable = runCatching { view.background }.getOrNull() ?: return null
        val color = when (background) {
            is ColorDrawable -> background.color
            is GradientDrawable -> runCatching {
                background.color?.defaultColor ?: return null
            }.getOrNull() ?: return null
            else -> return null
        }
        if (android.graphics.Color.alpha(color) < 24) return null
        return luminance(color) > 0.55f
    }

    fun walk(view: View, onLightCard: Boolean) {
        if (visited++ > 600) return
        val lightHere = backgroundTone(view) ?: onLightCard
        if (view is TextView && view !is Button && view !is EditText) {
            val color = runCatching { view.currentTextColor }.getOrDefault(0xFF000000.toInt())
            val invisible = android.graphics.Color.alpha(color) < 32
            val ownLight = backgroundTone(view) == true
            if (!lightHere && !ownLight && (invisible || luminance(color) < 0.45f)) {
                view.setTextColor(TNTColors.textPrimary)
            }
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) walk(view.getChildAt(index), lightHere)
        }
    }

    walk(root, false)
}
