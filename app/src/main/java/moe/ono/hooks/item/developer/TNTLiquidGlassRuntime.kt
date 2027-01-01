package moe.ono.hooks.item.developer

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.EditText
import android.widget.TextView
import moe.ono.activity.OUOSettingActivity
import moe.ono.activity.PageAppearanceFragment as Page
import moe.ono.config.ConfigManager
import moe.ono.config.FeatureAreaConfig
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.ContextUtils
import moe.ono.util.HostInfo
import moe.ono.util.SyncUtils
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** One owner for QQ's page surface and chrome. Never reparent a QQ fragment or intercept input. */
object TNTLiquidGlassRuntime {
    private val pages = WeakHashMap<Activity, Session>()
    @Volatile private var installed = false
    private val config get() = ConfigManager.getDefaultConfig()
    private fun host(a: Activity) = !a.isDestroyed && !a.isFinishing &&
        (a.packageName == "com.tencent.mobileqq" || a.packageName == "com.tencent.tim") &&
        !a.javaClass.name.startsWith("moe.ono.")

    @Synchronized fun install(context: Context? = null) {
        if (installed) return
        val app = (context?.applicationContext as? Application)
            ?: runCatching { HostInfo.getApplication() as? Application }.getOrNull() ?: return
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) = resume(activity)
            override fun onActivityPaused(activity: Activity) { pages[activity]?.pause() }
            override fun onActivityDestroyed(activity: Activity) { pages.remove(activity)?.close() }
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        })
        installed = true
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            runCatching { ContextUtils.getCurrentActivity()?.let(::resume) }
        }
    }

    private fun resume(activity: Activity) {
        if (!host(activity)) return
        runCatching {
            pages.getOrPut(activity) { Session(activity) }.resume()
            InterfaceStateRuntime.apply(activity)
        }
    }

    fun isGlassEnabled() = config.getBooleanOrDefault(FeatureAreaConfig.GLASS_MASTER_KEY, true) &&
        config.getBooleanOrFalse(Page.KEY_ENABLED) && config.getIntOrDefault(Page.KEY_MODE, 1) == 1

    fun refreshAll() {
        pages.toMap().forEach { (activity, session) ->
            if (host(activity)) runCatching {
                session.refresh()
                InterfaceStateRuntime.apply(activity)
            }
        }
    }

    private data class Surface(val role: Int, val color: Int, val dark: Boolean, val radius: Int, val opacity: Int)
    private data class Applied(val before: Drawable?, val after: Drawable, val surface: Surface)
    private const val PAPER = 1
    private const val CHROME = 3
    private const val CUSTOM = 4

    private class Session(activity: Activity) : ViewTreeObserver.OnGlobalLayoutListener, Runnable {
        private val owner = WeakReference(activity)
        private val decor = WeakReference(activity.window.decorView)
        private var observing = false
        private var active = false
        private var queued = false
        private var lastRun = 0L
        private var lastSignature: Int? = null
        private var lastQuickSignature: Int? = null
        private val changes = WeakHashMap<View, Applied>()
        private val labels = WeakHashMap<TextView, Pair<android.content.res.ColorStateList, Int>>()
        fun resume() {
            active = true
            refresh()
        }
        fun pause() {
            active = false
            val view = decor.get() ?: return
            view.removeCallbacks(this)
            queued = false
            if (observing && view.viewTreeObserver.isAlive) view.viewTreeObserver.removeOnGlobalLayoutListener(this)
            observing = false
        }
        fun close() { pause(); restore() }
        fun refresh() {
            lastSignature = null
            lastQuickSignature = null
            val view = decor.get() ?: return
            if (!isGlassEnabled() && !InterfaceStateRuntime.enabled()) { restore(); if (active) { pause(); active = true }; return }
            if (!active) { restore(); return }
            if (!observing && view.viewTreeObserver.isAlive) {
                view.viewTreeObserver.addOnGlobalLayoutListener(this)
                observing = true
            }
            view.removeCallbacks(this)
            queued = view.post(this)
        }
        override fun onGlobalLayout() {
            if (!active || queued) return
            val activity = owner.get() ?: return
            val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
            // Most QQ global-layout callbacks are caused by RecyclerView scrolling or
            // item animations. Compare a bounded shallow signature first; do not run
            // the expensive structural inspector unless the page tree actually changed.
            val quick = quickSignature(root)
            if (lastQuickSignature == quick) return
            lastQuickSignature = quick
            val delay = (lastRun + 400L - SystemClock.uptimeMillis()).coerceAtLeast(120L)
            queued = decor.get()?.postDelayed(this, delay) == true
        }

        private fun quickSignature(root: ViewGroup): Int {
            var signature = 31 * (root.width * 31 + root.height) + root.childCount
            var remaining = 96
            fun visit(view: View, depth: Int) {
                if (remaining-- <= 0 || depth > 3 || view.visibility != View.VISIBLE) return
                val group = view as? ViewGroup
                val type = view.javaClass.simpleName
                signature = 31 * signature + System.identityHashCode(view)
                signature = 31 * signature + view.width
                signature = 31 * signature + view.height
                signature = 31 * signature + view.id
                signature = 31 * signature + System.identityHashCode(view.background)
                signature = 31 * signature + (group?.childCount ?: 0)
                if (group != null && !type.contains("RecyclerView", true) &&
                    !type.contains("ListView", true) && !type.contains("GridView", true)
                ) {
                    for (i in 0 until minOf(group.childCount, 12)) {
                        if (remaining <= 0) break
                        visit(group.getChildAt(i), depth + 1)
                    }
                }
            }
            visit(root, 0)
            return signature
        }
        override fun run() {
            queued = false
            val a = owner.get() ?: return
            if (!active || !host(a)) return
            lastRun = SystemClock.uptimeMillis()
            runCatching { render(a) }.onFailure { lastSignature = null; lastQuickSignature = null; restore() }
        }
        private fun restore(keep: Set<View> = emptySet(), keepText: Set<TextView> = emptySet()) {
            changes.keys.toList().forEach { view ->
                if (view !in keep) changes.remove(view)?.let { old ->
                    if (view.background === old.after) runCatching { view.setSurface(old.before) }
                }
            }
            labels.keys.toList().forEach { label ->
                if (label !in keepText) labels.remove(label)?.let { (before, applied) ->
                    if (label.currentTextColor == applied) label.setTextColor(before)
                }
            }
        }
        private fun original(view: View): Drawable? {
            val old = changes[view]
            return if (old != null && view.background === old.after) old.before else view.background
        }
        private fun render(a: Activity) {
            val root = a.findViewById<ViewGroup>(android.R.id.content) ?: return
            if (!root.isShown || root.width == 0 || root.height == 0) return
            val frame = QQPageFrame.inspect(root, a.javaClass.simpleName)
            lastQuickSignature = quickSignature(root)
            val cfg = config
            val dark = (a.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            var signature = 31 * (root.width * 31 + root.height) + frame.hashCode()
            signature = 31 * signature + System.identityHashCode(frame.top)
            signature = 31 * signature + System.identityHashCode(frame.top?.background)
            signature = 31 * signature + System.identityHashCode(frame.bottom)
            signature = 31 * signature + System.identityHashCode(frame.bottom?.background)
            signature = 31 * signature + System.identityHashCode(root.background)
            signature = 31 * signature + frame.layers.fold(1) { acc, layer ->
                31 * acc + System.identityHashCode(layer) + layer.width + layer.height + layer.childCount +
                    System.identityHashCode(layer.background)
            }
            signature = 31 * signature + cfg.getIntOrDefault(Page.KEY_MODE, 1)
            signature = 31 * signature + cfg.getIntOrDefault(Page.KEY_TINT, 0)
            signature = 31 * signature + cfg.getIntOrDefault(Page.KEY_OPACITY, 76)
            signature = 31 * signature + cfg.getIntOrDefault(Page.KEY_RADIUS, 22)
            signature = 31 * signature + cfg.getIntOrDefault(Page.KEY_MAIN_TINT, -1)
            signature = 31 * signature + cfg.getIntOrDefault(Page.KEY_CHAT_TINT, -1)
            signature = 31 * signature + if (cfg.getBooleanOrFalse(Page.KEY_ENABLED)) 1 else 0
            signature = 31 * signature + if (cfg.getBooleanOrDefault(Page.KEY_MAIN, true)) 1 else 0
            signature = 31 * signature + if (cfg.getBooleanOrDefault(Page.KEY_CHAT, true)) 1 else 0
            signature = 31 * signature + if (InterfaceStateRuntime.enabled()) 1 else 0
            signature = 31 * signature + (InterfaceStateRuntime.pageColor(true) ?: 0)
            signature = 31 * signature + (InterfaceStateRuntime.pageColor(false) ?: 0)
            signature = 31 * signature + if (dark) 1 else 0
            if (lastSignature == signature) return
            lastSignature = signature
            val glass = isGlassEnabled() && (frame.chat || frame.home) &&
                cfg.getBooleanOrDefault(if (frame.chat) Page.KEY_CHAT else Page.KEY_MAIN, true)
            val tint = cfg.getIntOrDefault(if (frame.chat) Page.KEY_CHAT_TINT else Page.KEY_MAIN_TINT, -1)
                .takeIf { it in 0..2 } ?: cfg.getIntOrDefault(Page.KEY_TINT, 0).coerceIn(0, 2)
            val surface = Surface(PAPER, tint, dark, dpOf(a, cfg.getIntOrDefault(Page.KEY_RADIUS, 22).coerceIn(10, 34)),
                cfg.getIntOrDefault(Page.KEY_OPACITY, 76).coerceIn(25, 95) * 255 / 100)
            val targets = LinkedHashMap<View, Surface>()
            val textTargets = HashSet<TextView>()
            if (glass) {
                // Prefer the outermost detected page plane. Applying the same translucent
                // material to every nested page container compounds overdraw and darkens
                // the UI several times. Fall back to the content root only when no plane
                // can be identified on this QQ build.
                // Never paint the decor/content root as a fallback. On QQ builds
                // where page-plane detection is uncertain, a root-sized translucent
                // drawable still becomes a full-screen veil and can hide the entire UI.
                // Only decorate positively identified, non-root QQ page containers.
                frame.layers.asSequence()
                    .filter { it !== root && it.isShown && it.width >= root.width * .82f }
                    .distinct()
                    .forEach { targets[it] = surface }
            }
            fun bar(view: ViewGroup?, top: Boolean) {
                view ?: return
                val custom = InterfaceStateRuntime.pageColor(top)
                if (!glass && custom == null) return
                targets[view] = if (custom != null) surface.copy(role = CUSTOM, color = custom) else surface.copy(role = CHROME)
                var remainingLabels = 96
                fun visit(v: View, depth: Int) {
                    if (remainingLabels-- <= 0 || depth > 3 ||
                        v.visibility != View.VISIBLE || v is EditText
                    ) return
                    if (v is TextView && v.background == null && v.text.isNotEmpty()) {
                        val base = if (dark) 0xff152331.toInt() else 0xffedf5ff.toInt()
                        val bg = if (custom == null) base else compositeOn(custom, base)
                        val old = labels[v]
                        val before = if (old != null && v.currentTextColor == old.second) old.first else v.textColors
                        val color = readableInk(before.defaultColor, bg)
                        if (color != before.defaultColor) {
                            textTargets.add(v)
                            labels[v] = before to color
                            if (v.currentTextColor != color) v.setTextColor(color)
                        }
                    }
                    if (v is ViewGroup &&
                        !v.javaClass.simpleName.contains("RecyclerView", true) &&
                        !v.javaClass.simpleName.contains("ListView", true)
                    ) {
                        for (i in 0 until minOf(16, v.childCount)) {
                            if (remainingLabels <= 0) break
                            visit(v.getChildAt(i), depth + 1)
                        }
                    }
                }
                visit(view, 0)
            }
            bar(frame.top, true); bar(frame.bottom, false)
            restore(targets.keys, textTargets)
            targets.forEach { (v, spec) ->
                val old = changes[v]
                if (old != null && old.surface == spec && old.after === v.background) return@forEach
                val before = original(v)
                val overlay = when (spec.role) {
                    CUSTOM -> ColorDrawable(spec.color)
                    PAPER -> glassPaper(spec.color, spec.dark).apply {
                        // On existing QQ surfaces the material is a translucent tint layer;
                        // the original drawable remains underneath and is restored verbatim.
                        // Keep the QQ content dominant: glass is a subtle tint,
                        // not an opaque replacement background. Empty surfaces get an
                        // even lighter treatment because there is no original drawable
                        // to preserve beneath the material.
                        alpha = if (before == null) spec.opacity.coerceAtMost(88)
                            else (spec.opacity * 0.22f).toInt().coerceIn(24, 64)
                    }
                    else -> glassChrome(a, spec.dark, spec.radius, spec.opacity)
                }
                val next = if (before == null) overlay else LayerDrawable(arrayOf(before, overlay))
                changes[v] = Applied(before, next, spec)
                v.setSurface(next)
            }
        }
    }
}

private fun View.setSurface(drawable: Drawable?) {
    val l = paddingLeft; val t = paddingTop; val r = paddingRight; val b = paddingBottom
    background = drawable
    if (l != paddingLeft || t != paddingTop || r != paddingRight || b != paddingBottom) setPadding(l, t, r, b)
}

internal fun glassPaper(tint: Int, dark: Boolean): GradientDrawable {
    val colors = when (tint) {
        1 -> if (dark) intArrayOf(0xff1d2430.toInt(), 0xff101924.toInt(), 0xff27303c.toInt())
             else intArrayOf(0xfffbfdff.toInt(), 0xffdfe7f2.toInt(), 0xfff5f7fb.toInt())
        2 -> if (dark) intArrayOf(0xff142c32.toInt(), 0xff0d1e23.toInt(), 0xff183937.toInt())
             else intArrayOf(0xffdaf6ee.toInt(), 0xffeaf5fa.toInt(), 0xffb7e4da.toInt())
        else -> if (dark) intArrayOf(0xff192e48.toInt(), 0xff101c30.toInt(), 0xff203b4e.toInt())
             else intArrayOf(0xffcae4fa.toInt(), 0xffedf3ff.toInt(), 0xffc0e5ef.toInt())
    }
    return GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply {
        // A restrained specular edge gives the material a glass-like boundary
        // without adding another full-screen overlay or expensive blur pass.
        setStroke(1, if (dark) 0x557fb9e8 else 0x88ffffff.toInt())
    }
}

internal fun glassChrome(context: Context, dark: Boolean, radius: Int, opacity: Int): Drawable {
    val fill = if (dark) 0x192c43 else 0xffffff
    val shape = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(((opacity + 25).coerceAtMost(255) shl 24) or fill, ((opacity - 25) shl 24) or fill)).apply {
        cornerRadius = radius.toFloat()
        setStroke(dpOf(context, 1), if (dark) 0x447ab9ee else 0xbfffffff.toInt())
    }
    val x = dpOf(context, 6); val y = dpOf(context, 2)
    return InsetDrawable(shape, x, y, x, y)
}

@HookItem(path = "页面 UI 区/页面风格", description = "主界面与聊天页外观")
class TNTLiquidGlassCenterEntry : BaseClickableFunctionHookItem() {
    override fun targetProcess(): Int = SyncUtils.PROC_MAIN
    override fun alwaysRun(): Boolean = true
    override fun entry(classLoader: ClassLoader) = TNTLiquidGlassRuntime.install()
    override fun onClick(context: Context) = openCenter(context)
    companion object {
        fun openCenter(context: Context) {
            TNTLiquidGlassRuntime.install(context)
            context.startActivity(Intent(context, OUOSettingActivity::class.java).apply {
                putExtra("title", FeatureAreaConfig.GLASS_AREA)
                if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            })
        }
    }
}
