package moe.ono.hooks.item.developer

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView

/** Consistent midnight/nebula styling with enforced readable foreground contrast. */
internal fun AlertDialog.Builder.showTNTStarfield(context: Context): AlertDialog {
    val dialog = create()
    dialog.show()
    val density = context.resources.displayMetrics.density
    fun dp(value: Int) = (value * density + .5f).toInt()
    dialog.window?.let { window ->
        window.setBackgroundDrawable(GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(0xFF172746.toInt(), 0xFF111C35.toInt(), 0xFF211B3D.toInt())
        ).apply {
            cornerRadius = dp(18).toFloat()
            setStroke(dp(1), 0x995FBCFF.toInt())
        })
        window.setLayout(
            (context.resources.displayMetrics.widthPixels * .92f).toInt().coerceAtMost(dp(520)),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        window.statusBarColor = 0xFF111C35.toInt()
        window.navigationBarColor = 0xFF111C35.toInt()
    }
    dialog.findViewById<TextView>(context.resources.getIdentifier("alertTitle", "id", "android"))?.setTextColor(0xFFE4F4FF.toInt())
    dialog.findViewById<TextView>(android.R.id.message)?.setTextColor(0xFFE6ECFA.toInt())
    dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(0xFF8BE2FF.toInt())
    dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(0xFFD4DDF2.toInt())
    dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(0xFFD0B5FF.toInt())
    dialog.listView?.let { list ->
        list.setBackgroundColor(0xFF172541.toInt())
        list.divider = android.graphics.drawable.ColorDrawable(0x554B6798)
        list.dividerHeight = dp(1)
    }
    dialog.window?.decorView?.post { enforceTNTDialogContrast(dialog) }
    return dialog
}

/** Fix dark/default Android text colors inside dark custom dialog surfaces too. */
internal fun enforceTNTDialogContrast(dialog: AlertDialog) {
    val pale = 0xFFE8F0FF.toInt()
    val hint = 0xFFB8C9E4.toInt()
    fun isLowContrast(color: Int): Boolean {
        val r = Color.red(color) / 255.0
        val g = Color.green(color) / 255.0
        val b = Color.blue(color) / 255.0
        val luminance = 0.2126 * r + 0.7152 * g + 0.0722 * b
        return luminance < 0.34
    }
    fun visit(view: View) {
        if (view is TextView) {
            if (isLowContrast(view.currentTextColor)) view.setTextColor(pale)
            if (view is EditText) {
                view.setHintTextColor(hint)
                view.setLinkTextColor(0xFF8BDFFF.toInt())
            }
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) visit(view.getChildAt(index))
        }
    }
    dialog.window?.decorView?.let(::visit)
    dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(0xFF8BE2FF.toInt())
    dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(0xFFD4DDF2.toInt())
    dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(0xFFD0B5FF.toInt())
}
