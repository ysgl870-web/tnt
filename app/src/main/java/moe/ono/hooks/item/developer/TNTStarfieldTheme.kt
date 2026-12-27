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
import android.widget.SeekBar
import android.widget.CompoundButton

/**
 * TNT Signal design tokens, adapted from the official TNT Cloud 1.5.0 interface:
 * warm paper surfaces, ink typography and signal-orange actions.
 */
internal object TNTColors {
    const val paper = 0xFFF1ECDF.toInt()
    const val paperRaised = 0xFFE9E3D3.toInt()
    const val paperBright = 0xFFFAF6EC.toInt()
    const val paperLine = 0xFFDED7C4.toInt()
    const val ink = 0xFF11120F.toInt()
    const val inkRaised = 0xFF1B1C18.toInt()
    const val textPrimary = ink
    const val textSecondary = 0xFF3D3B34.toInt()
    const val textMuted = 0xFF6B665A.toInt()
    const val accent = 0xFFF54510.toInt()
    const val accentWarm = 0xFFC73206.toInt()
    const val success = 0xFF2F8A5B.toInt()
    const val danger = 0xFFC5332B.toInt()
    const val ripple = 0x22F54510.toInt()
    const val cardBackground = paperBright
    const val cardStroke = 0xFFD6CEBC.toInt()
    const val panelTop = paper
    const val panelBottom = paperRaised
}

internal fun dpOf(context: Context, value: Int): Int {
    val density = context.resources.displayMetrics.density
    return (value * density + .5f).toInt()
}

/** Shared Signal-styled dialog used by the inspector, bubble library and local tools. */
internal fun AlertDialog.Builder.showTNTStarfield(context: Context): AlertDialog {
    val dialog = create()
    dialog.show()
    dialog.window?.let { window ->
        runCatching { window.decorView.tag = "tnt.dialog.root" }
        window.setBackgroundDrawable(GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(TNTColors.paperBright, TNTColors.paper, TNTColors.paperRaised)
        ).apply {
            cornerRadius = dpOf(context, 20).toFloat()
            setStroke(dpOf(context, 1), TNTColors.paperLine)
        })
        window.setLayout(
            (context.resources.displayMetrics.widthPixels * .94f).toInt().coerceAtMost(dpOf(context, 540)),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.setDimAmount(0.28f)
        window.statusBarColor = TNTColors.paper
        window.navigationBarColor = TNTColors.paper
    }
    dialog.window?.decorView?.post {
        styleTNTControls(dialog.window?.decorView)
        enforceTNTDialogContrast(dialog)
        enforceReadableContent(dialog.window?.decorView)
    }
    return dialog
}

internal fun enforceTNTDialogContrast(dialog: AlertDialog) {
    val context = dialog.context
    val titleId = context.resources.getIdentifier("alertTitle", "id", "android")
    dialog.findViewById<TextView>(titleId)?.setTextColor(TNTColors.ink)
    dialog.findViewById<TextView>(android.R.id.message)?.apply {
        setTextColor(TNTColors.textSecondary)
        setLinkTextColor(TNTColors.accent)
    }
    dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(TNTColors.accent)
    dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(TNTColors.textMuted)
    dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(TNTColors.accentWarm)
    dialog.listView?.let { list ->
        list.setBackgroundColor(TNTColors.paperBright)
        list.divider = ColorDrawable(TNTColors.paperLine)
        list.dividerHeight = dpOf(context, 1)
        list.setCacheColorHint(TNTColors.paperBright)
        for (index in 0 until list.childCount) {
            (list.getChildAt(index) as? TextView)?.setTextColor(TNTColors.ink)
        }
    }
}

/** Style an already-created AlertDialog with the shared TNT Signal paper surface. */
internal fun AlertDialog.applyTNTDialogSkin(
    context: Context,
    maxWidthDp: Int = 520,
    maxHeightFraction: Float? = null
) {
    window?.let { window ->
        runCatching { window.decorView.tag = "tnt.dialog.root" }
        val metrics = context.resources.displayMetrics
        val width = (metrics.widthPixels * .94f).toInt().coerceAtMost(dpOf(context, maxWidthDp))
        window.setBackgroundDrawable(GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(TNTColors.paperBright, TNTColors.paper, TNTColors.paperRaised)
        ).apply {
            cornerRadius = dpOf(context, 20).toFloat()
            setStroke(dpOf(context, 1), TNTColors.paperLine)
        })
        val height = if (maxHeightFraction != null) {
            (metrics.heightPixels * maxHeightFraction).toInt().coerceAtLeast(dpOf(context, 260))
        } else {
            ViewGroup.LayoutParams.WRAP_CONTENT
        }
        window.setLayout(width, height)
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.setDimAmount(0.28f)
        window.decorView.post {
            styleTNTControls(window.decorView)
            enforceTNTDialogContrast(this)
            enforceReadableContent(window.decorView)
        }
    }
}

/** Apply TNT Signal controls to every dialog-based feature page, including legacy panels. */
private fun styleTNTControls(root: View?) {
    if (root == null) return
    var visited = 0
    fun walk(view: View) {
        if (visited++ > 900) return
        when (view) {
            is Button -> {
                view.isAllCaps = false
                view.textSize = if (view.textSize > 15f) 13f else view.textSize
                view.setTextColor(TNTColors.accentWarm)
                view.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dpOf(view.context, 13).toFloat()
                    setColor(TNTColors.paperRaised)
                    setStroke(dpOf(view.context, 1), TNTColors.paperLine)
                }
                view.minHeight = maxOf(view.minHeight, dpOf(view.context, 40))
            }
            is SeekBar -> {
                view.progressTintList = android.content.res.ColorStateList.valueOf(TNTColors.accent)
                view.thumbTintList = android.content.res.ColorStateList.valueOf(TNTColors.accent)
            }
            is CompoundButton -> {
                view.buttonTintList = android.content.res.ColorStateList.valueOf(TNTColors.accent)
                view.setTextColor(TNTColors.ink)
            }
            is EditText -> {
                view.setTextColor(TNTColors.ink)
                view.setHintTextColor(TNTColors.textMuted)
                if (view.background == null) {
                    view.background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dpOf(view.context, 12).toFloat()
                        setColor(TNTColors.paperBright)
                        setStroke(dpOf(view.context, 1), TNTColors.paperLine)
                    }
                }
            }
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) walk(view.getChildAt(index))
        }
    }
    walk(root)
}

/** Correct low-contrast inherited text without recolouring intentionally styled cards. */
internal fun enforceReadableContent(root: View?) {
    if (root == null) return
    var visited = 0

    fun luminance(color: Int): Float {
        val r = android.graphics.Color.red(color) / 255f
        val g = android.graphics.Color.green(color) / 255f
        val b = android.graphics.Color.blue(color) / 255f
        return 0.299f * r + 0.587f * g + 0.114f * b
    }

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

    fun walk(view: View, onLightSurface: Boolean) {
        if (visited++ > 700) return
        val lightHere = backgroundTone(view) ?: onLightSurface
        if (view is TextView && view !is Button && view !is EditText) {
            val color = runCatching { view.currentTextColor }.getOrDefault(TNTColors.ink)
            val invisible = android.graphics.Color.alpha(color) < 32
            val ownLight = backgroundTone(view) == true
            if (!ownLight) {
                if (lightHere && (invisible || luminance(color) > 0.78f)) {
                    view.setTextColor(TNTColors.ink)
                } else if (!lightHere && (invisible || luminance(color) < 0.45f)) {
                    view.setTextColor(TNTColors.paperBright)
                }
            }
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) walk(view.getChildAt(index), lightHere)
        }
    }

    walk(root, true)
}
