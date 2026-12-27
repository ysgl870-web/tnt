package moe.ono.hooks.item.developer

import android.app.Activity
import android.net.Uri
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView

/** Resolve the foreground page only; stale views in another Activity must not win. */
internal object QQPageLinks {
    private val keys = listOf("url", "targetUrl", "target_url", "jumpUrl", "jump_url", "webUrl", "web_url", "scheme", "link", "srcUrl")
    private val encoded = Regex("^(?:https?|mqq(?:api|wpa)?|qqdocurl|tencent)%3a", RegexOption.IGNORE_CASE)
    private fun valid(value: String?): String? {
        var raw = value?.trim()?.takeIf { it.length in 6..8192 } ?: return null
        if (encoded.containsMatchIn(raw)) raw = Uri.decode(raw)
        if (raw.any { it.isWhitespace() || it.isISOControl() }) return null
        return raw.takeIf { QQInspectorLinks.sanitize(it) != null && Uri.parse(it).userInfo == null }
    }
    private fun property(owner: Any, name: String): String? = runCatching {
        valid(owner.javaClass.getMethod(name).invoke(owner) as? String)
    }.getOrNull()

    fun webUrl(v: View): String? {
        if (v is WebView) return runCatching { valid(v.url) ?: valid(v.originalUrl) }.getOrNull()
        val name = v.javaClass.name
        if (!name.contains("WebView", true) && !name.contains("X5", true) && !name.contains("TWeb", true)) return null
        return property(v, "getUrl") ?: property(v, "getCurrentUrl") ?: property(v, "getWebUrl") ?: property(v, "getOriginalUrl")
    }

    fun roots(activity: Activity): List<View> {
        val decor = activity.window.decorView
        val windows = runCatching {
            if (Build.VERSION.SDK_INT >= 29) android.view.inspector.WindowInspector.getGlobalWindowViews().toList()
            else {
                val type = Class.forName("android.view.WindowManagerGlobal")
                val manager = type.getMethod("getInstance").invoke(null)
                (type.getDeclaredField("mViews").apply { isAccessible = true }.get(manager) as? List<*>)?.filterIsInstance<View>().orEmpty()
            }
        }.getOrDefault(emptyList())
        return (windows.asReversed() + decor).distinct().filter { root ->
            root.isAttachedToWindow && root.isShown && root.windowVisibility == View.VISIBLE &&
                root.tag != "tnt.dialog.root" && !QQInspectorControls.secureWindow(root) &&
                (root === decor || root.applicationWindowToken == decor.applicationWindowToken ||
                    (root.layoutParams as? android.view.WindowManager.LayoutParams)?.token == decor.windowToken ||
                    root.context === activity)
        }
    }

    fun current(activity: Activity): String? = runCatching {
        if (activity.javaClass.name.startsWith("moe.ono.") || QQInspectorControls.secureWindow(activity.window.decorView)) return null
        val browser = activity.javaClass.name.contains("Browser", true)
        var remaining = 1800
        val rect = android.graphics.Rect()
        fun visit(v: View, depth: Int): String? {
            if (--remaining < 0 || depth > 48 || v.visibility != View.VISIBLE || v.alpha <= 0f || v.tag == "tnt.qq.inspector.entry") return null
            webUrl(v)?.takeIf { v.getGlobalVisibleRect(rect) }?.let { return it }
            if (v is ViewGroup) for (index in v.childCount - 1 downTo 0) {
                if (remaining <= 0) break
                visit(v.getChildAt(index), depth + 1)?.let { return it }
            }
            return null
        }
        for (root in roots(activity)) {
            // QQBrowserActivity.getCurrentUrl delegates to the active tab's host WebView in QQ 9.5.
            if (root === activity.window.decorView && browser) property(activity, "getCurrentUrl")?.let { return it }
            visit(root, 0)?.let { return it }
        }
        val intent = activity.intent ?: return null
        keys.firstNotNullOfOrNull { key -> runCatching { valid(intent.getStringExtra(key)) }.getOrNull() }
            ?: valid(intent.dataString) ?: if (browser) property(activity, "getOriginalUrl") else null
    }.getOrNull()
}
