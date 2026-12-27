package moe.ono.hooks.item.developer

import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Shared by scanning, thumbnails, the editor and rule replay. Never inspect an input's value. */
internal object QQInspectorControls {
    private val sensitiveName = Regex(
        "password|passwd|passcode|pwd|pin_?code|verify_?code|verification_?code|sms_?code|captcha|one_?time|otp_?(input|code)|credit_?card|bank_?card",
        RegexOption.IGNORE_CASE
    )

    fun secureWindow(view: View): Boolean {
        val params = view.rootView.layoutParams as? WindowManager.LayoutParams ?: return false
        return (params.flags and WindowManager.LayoutParams.FLAG_SECURE) != 0
    }

    fun isProtected(view: View): Boolean = runCatching {
        if (view is EditText || view.onCheckIsTextEditor()) return true
        if (view is TextView) {
            if (view.transformationMethod is PasswordTransformationMethod) return true
            val type = view.inputType
            val variation = type and InputType.TYPE_MASK_VARIATION
            when (type and InputType.TYPE_MASK_CLASS) {
                InputType.TYPE_CLASS_TEXT -> if (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                    variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD) return true
                InputType.TYPE_CLASS_NUMBER -> if (variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) return true
            }
        }
        val resource = if (view.id == View.NO_ID) "" else
            runCatching { view.resources.getResourceEntryName(view.id) }.getOrDefault("")
        sensitiveName.containsMatchIn(view.javaClass.simpleName) || sensitiveName.containsMatchIn(resource) ||
            view.autofillHints.orEmpty().any { sensitiveName.containsMatchIn(it) } || secureWindow(view)
    }.getOrDefault(true)

    // Drawing a parent also draws its children. Reject unknown/large subtrees rather than
    // accidentally capturing a search box, verification field, browser or our own panel.
    fun safeSubtree(root: View): Boolean = runCatching {
        var remaining = 96
        fun visit(view: View, depth: Int): Boolean {
            if (--remaining < 0 || depth > 16 || view is WebView || view is android.view.SurfaceView ||
                view is android.view.TextureView || view.javaClass.name.contains("webview", true) ||
                view.tag == "tnt.qq.inspector.entry" || view.javaClass.simpleName == "InspectorOverlay" ||
                isProtected(view)) return false
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) {
                    if (!visit(view.getChildAt(i), depth + 1)) return false
                }
            }
            return true
        }
        visit(root, 0)
    }.getOrDefault(false)

    // Only public, paired label accessors are reversible. Never probe fields, models or
    // arbitrary setter names; a host widget can reject a String or only accept CharSequence.
    private data class Label(val getter: Method, val setter: Method)
    private val labels = mutableMapOf<Class<*>, Label?>()
    private fun label(view: View): Label? {
        if (view is ImageView || view is ViewGroup || view is TextView) return null
        val type = view.javaClass
        return synchronized(labels) {
            if (labels.containsKey(type)) return@synchronized labels[type]
            val binding = runCatching {
                val getter = type.getMethod("getText")
                if (Modifier.isStatic(getter.modifiers) || !CharSequence::class.java.isAssignableFrom(getter.returnType) ||
                    android.text.Editable::class.java.isAssignableFrom(getter.returnType)) return@runCatching null
                val setter = runCatching { type.getMethod("setText", CharSequence::class.java) }
                    .getOrElse { type.getMethod("setText", String::class.java) }
                if (Modifier.isStatic(setter.modifiers)) null else Label(getter, setter)
            }.getOrNull()
            labels[type] = binding
            binding
        }
    }

    fun canEditText(view: View): Boolean = !isProtected(view) && (view is TextView || label(view) != null)

    fun text(view: View): CharSequence? = runCatching {
        if (isProtected(view)) return null
        if (view is TextView) view.text else label(view)?.getter?.invoke(view) as? CharSequence
    }.getOrNull()

    fun writeText(view: View, value: CharSequence): Boolean = runCatching {
        if (isProtected(view)) return false
        if (view is TextView) view.text = value else {
            val binding = label(view) ?: return false
            binding.setter.invoke(view, if (binding.setter.parameterTypes[0] == String::class.java) value.toString() else value)
        }
        view.requestLayout()
        view.invalidate()
        text(view)?.toString() == value.toString()
    }.getOrDefault(false)

    /** Return only real, visible child widgets. A wrapper with multiple labels needs a choice. */
    fun descendants(root: View, matches: (View) -> Boolean): List<View> {
        val result = mutableListOf<View>()
        var remaining = 256
        fun visit(view: View, depth: Int) {
            if (remaining-- <= 0 || depth > 24 || !view.isShown || view.alpha <= 0f ||
                view is WebView || isProtected(view)) return
            if (view !== root && matches(view)) result.add(view)
            if (view is ViewGroup) for (i in 0 until view.childCount) {
                if (remaining <= 0) break
                visit(view.getChildAt(i), depth + 1)
            }
        }
        visit(root, 0)
        return result
    }
}
