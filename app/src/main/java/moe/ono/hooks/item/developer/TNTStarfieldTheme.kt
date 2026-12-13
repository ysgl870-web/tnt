package moe.ono.hooks.item.developer

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView

/** Consistent midnight/nebula styling with readable system-dialog foregrounds. */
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
    dialog.window?.decorView?.post { enforceTNTDialogContrast(dialog) }
    return dialog
}

/**
 * Only style the platform-owned title/message/buttons/list.
 *
 * Do not recursively recolor custom content: some TNT dialogs intentionally
 * use light cards with dark text, and a global dark-text override makes those
 * screens unreadable.
 */
internal fun enforceTNTDialogContrast(dialog: AlertDialog) {
    val context = dialog.context
    val titleId = context.resources.getIdentifier("alertTitle", "id", "android")
    dialog.findViewById<TextView>(titleId)?.setTextColor(0xFFE4F4FF.toInt())
    dialog.findViewById<TextView>(android.R.id.message)?.apply {
        setTextColor(0xFFE6ECFA.toInt())
        setLinkTextColor(0xFF8BDFFF.toInt())
    }
    dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(0xFF8BE2FF.toInt())
    dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(0xFFD4DDF2.toInt())
    dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(0xFFD0B5FF.toInt())
    dialog.listView?.let { list ->
        list.setBackgroundColor(0xFF172541.toInt())
        list.divider = android.graphics.drawable.ColorDrawable(0x554B6798)
        list.dividerHeight = 1
        list.setCacheColorHint(0xFF172541.toInt())
        for (index in 0 until list.childCount) {
            (list.getChildAt(index) as? TextView)?.setTextColor(0xFFF0F5FF.toInt())
        }
    }
}
