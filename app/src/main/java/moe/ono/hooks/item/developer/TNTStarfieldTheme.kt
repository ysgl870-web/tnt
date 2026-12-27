package moe.ono.hooks.item.developer

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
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
        list.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> enforceReadableContent(list) }
        list.setRecyclerListener { row -> row.post { if (row.isShown) enforceReadableContent(row) } }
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
            is CompoundButton -> {
                view.buttonTintList = android.content.res.ColorStateList.valueOf(TNTColors.accentWarm)
                view.setTextColor(TNTColors.ink)
            }
            is Button -> {
                view.isAllCaps = false
                view.textSize = 13f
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

/** Composite a translucent panel over its actual parent before testing text contrast. */
internal fun compositeOn(front: Int, background: Int): Int {
    val a = Color.alpha(front)
    fun channel(x: Int, y: Int) = (x * a + y * (255 - a) + 127) / 255
    return Color.rgb(channel(Color.red(front), Color.red(background)),
        channel(Color.green(front), Color.green(background)), channel(Color.blue(front), Color.blue(background)))
}

internal fun readableInk(foreground: Int, background: Int): Int {
    val bg = Color.luminance(background) + .05f
    val fg = Color.luminance(compositeOn(foreground, background)) + .05f
    if (maxOf(bg, fg) >= 4.5f * minOf(bg, fg)) return foreground
    return if (bg * bg >= .0525f) Color.BLACK else Color.WHITE
}

internal fun enforceReadableContent(root: View?, panel: Int = TNTColors.paper) {
    if (root == null) return
    var visited = 0
    fun fill(drawable: Drawable?): Int? = when (drawable) {
        is ColorDrawable -> drawable.color
        is GradientDrawable -> drawable.color?.defaultColor ?: if (android.os.Build.VERSION.SDK_INT >= 29)
            drawable.colors?.let { it.getOrNull(it.size / 2) } else null
        is android.graphics.drawable.LayerDrawable -> if (drawable.numberOfLayers > 0) fill(drawable.getDrawable(0)) else null
        else -> null
    }
    fun walk(view: View, parent: Int) {
        if (visited++ >= 900) return
        val surface = fill(view.background)?.let { compositeOn(it, parent) } ?: parent
        if (view is TextView) {
            val ink = readableInk(view.currentTextColor, surface)
            if (ink != view.currentTextColor) view.setTextColor(ink)
            if (view is EditText) {
                val hint = readableInk(view.currentHintTextColor, surface)
                if (hint != view.currentHintTextColor) view.setHintTextColor(hint)
            }
        }
        if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i), surface)
    }
    walk(root, compositeOn(panel, TNTColors.paper))
}
