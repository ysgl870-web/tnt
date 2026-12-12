package moe.ono.hooks.item.developer

import android.app.AlertDialog
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.ViewGroup
import android.widget.TextView

/** Consistent midnight/nebula styling for TNT feature dialogs. */
internal fun AlertDialog.Builder.showTNTStarfield(context: Context): AlertDialog {
    val dialog = create()
    dialog.show()
    val density = context.resources.displayMetrics.density
    fun dp(value: Int) = (value * density + .5f).toInt()
    dialog.window?.let { window ->
        window.setBackgroundDrawable(GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(0xFF101A35.toInt(), 0xFF0A1022.toInt(), 0xFF17132F.toInt())
        ).apply {
            cornerRadius = dp(18).toFloat()
            setStroke(dp(1), 0x995FBCFF.toInt())
        })
        window.setLayout(
            (context.resources.displayMetrics.widthPixels * .92f).toInt().coerceAtMost(dp(520)),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }
    dialog.findViewById<TextView>(context.resources.getIdentifier("alertTitle", "id", "android"))?.setTextColor(0xFFBFE8FF.toInt())
    dialog.findViewById<TextView>(android.R.id.message)?.setTextColor(0xFFD8E2F8.toInt())
    dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(0xFF78D8FF.toInt())
    dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(0xFFB8C8E8.toInt())
    dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(0xFFB88CFF.toInt())
    dialog.listView?.let { list ->
        list.setBackgroundColor(0xFF0E1730.toInt())
        list.divider = android.graphics.drawable.ColorDrawable(0x334B6798)
        list.dividerHeight = dp(1)
        for (index in 0 until list.childCount) {
            (list.getChildAt(index) as? TextView)?.setTextColor(0xFFEAF2FF.toInt())
        }
    }
    return dialog
}
