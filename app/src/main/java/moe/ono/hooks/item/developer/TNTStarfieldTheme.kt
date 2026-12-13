package moe.ono.hooks.item.developer

import android.app.AlertDialog
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView

/**
 * High-contrast midnight dialog styling.
 *
 * Keep every standard AlertDialog surface dark as well as its text; setting only
 * the text color caused light text to be rendered on the platform's light panel
 * on some QQ/Android themes.
 */
internal fun AlertDialog.Builder.showTNTStarfield(context: Context): AlertDialog {
    val dialog = create()
    dialog.show()
    val density = context.resources.displayMetrics.density
    fun dp(value: Int) = (value * density + .5f).toInt()
    val panel = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(0xFF111D36.toInt(), 0xFF0B1429.toInt(), 0xFF17162F.toInt())
    ).apply {
        cornerRadius = dp(18).toFloat()
        setStroke(dp(1), 0x995FBCFF.toInt())
    }
    dialog.window?.let { window ->
        window.setBackgroundDrawable(panel)
        window.decorView.background = panel
        window.setLayout(
            (context.resources.displayMetrics.widthPixels * .92f).toInt().coerceAtMost(dp(520)),
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    val titleId = context.resources.getIdentifier("alertTitle", "id", "android")
    dialog.findViewById<TextView>(titleId)?.apply {
        setTextColor(0xFFF2F7FF.toInt())
        setLinkTextColor(0xFF8DDCFF.toInt())
    }
    dialog.findViewById<TextView>(android.R.id.message)?.apply {
        setTextColor(0xFFE1EAF8.toInt())
        setLinkTextColor(0xFF8DDCFF.toInt())
    }
    dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(0xFF80D8FF.toInt())
    dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(0xFFD1DDF1.toInt())
    dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(0xFFC7A5FF.toInt())

    dialog.listView?.let { list ->
        list.setBackgroundColor(0xFF111D36.toInt())
        list.divider = android.graphics.drawable.ColorDrawable(0x665F7FA8)
        list.dividerHeight = dp(1)
        list.setCacheColorHint(0xFF111D36.toInt())
        for (index in 0 until list.childCount) {
            (list.getChildAt(index) as? TextView)?.apply {
                setTextColor(0xFFF0F5FF.toInt())
                setHintTextColor(0xFFB6C6DE.toInt())
                setLinkTextColor(0xFF8DDCFF.toInt())
            }
        }
    }
    // Standard input widgets inherit a light text color on some OEM themes.
    val decor = dialog.window?.decorView
    fun styleInputs(group: android.view.ViewGroup) {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child is EditText) {
                child.setTextColor(0xFFF2F7FF.toInt())
                child.setHintTextColor(0xFF9EADC5.toInt())
                child.backgroundTintList = android.content.res.ColorStateList.valueOf(0xFF77CFFF.toInt())
            } else if (child is android.view.ViewGroup) {
                styleInputs(child)
            }
        }
    }
    if (decor is android.view.ViewGroup) styleInputs(decor)
    return dialog
}
