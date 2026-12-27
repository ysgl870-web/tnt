package moe.ono.hooks.item.developer

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.animation.LinearInterpolator
import android.widget.EditText
import moe.ono.activity.TNTLiquidGlassCenterActivity
import moe.ono.config.ConfigManager
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.ContextUtils
import moe.ono.util.HostInfo
import moe.ono.util.SyncUtils
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** Conservative QQ chrome styling. It never replaces the host content tree or click listeners. */
object TNTLiquidGlassRuntime {
    private data class Applied(val original: android.graphics.drawable.Drawable?, val glass: GlassSurfaceDrawable)
    private val applied = WeakHashMap<View, Applied>()
    private val activities = WeakHashMap<Activity, WeakReference<Activity>>()
    private val pageKinds = WeakHashMap<Activity, Boolean>()
    private val lastPageProbeAt = WeakHashMap<Activity, Long>()
    private val pageWatchers = WeakHashMap<View, ViewTreeObserver.OnGlobalLayoutListener>()
    @Volatile private var installed = false

    fun install(context: Context? = null) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            val app = (runCatching { HostInfo.getApplication() }.getOrNull() as? Application)
                ?: (context?.applicationContext as? Application)
                ?: runCatching { ContextUtils.getCurrentActivity()?.application }.getOrNull()
                ?: return
            runCatching {
                app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
                    override fun onActivityStarted(activity: Activity) = Unit
                    override fun onActivityResumed(activity: Activity) {
                        if (activity.packageName != "com.tencent.mobileqq" && activity.packageName != "com.tencent.tim") return
                        installPageWatcher(activity)
                        // QQ builds AIO and main-page fragments asynchronously; probe after each layout phase.
                        listOf(260L, 720L, 1500L).forEach { delay ->
                            activity.window.decorView.postDelayed({
                                if (!activity.isFinishing && !activity.isDestroyed) runCatching { apply(activity) }
                            }, delay)
                        }
                    }
                    override fun onActivityPaused(activity: Activity) = Unit
                    override fun onActivityStopped(activity: Activity) = Unit
                    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
                    override fun onActivityDestroyed(activity: Activity) {
                        restore(activity)
                        synchronized(activities) { activities.remove(activity) }
                        synchronized(pageKinds) { pageKinds.remove(activity) }
                        synchronized(lastPageProbeAt) { lastPageProbeAt.remove(activity) }
                        val decor = activity.window.decorView
                        val watcher = synchronized(pageWatchers) { pageWatchers.remove(decor) }
                        if (watcher != null) runCatching {
                            if (decor.viewTreeObserver.isAlive) decor.viewTreeObserver.removeOnGlobalLayoutListener(watcher)
                        }
                    }
                })
                installed = true
            }
            // Hook installation may happen after QQ has already resumed its first page.
            val current = runCatching { ContextUtils.getCurrentActivity() }.getOrNull()
            if (current != null && (current.packageName == "com.tencent.mobileqq" || current.packageName == "com.tencent.tim")) {
                installPageWatcher(current)
                current.window.decorView.postDelayed({ runCatching { apply(current) } }, 500L)
            }
        }
    }

    fun refreshAll() {
        val snapshot = synchronized(activities) { activities.keys.toList() }
        snapshot.forEach { activity ->
            runCatching {
                restore(activity)
                activity.window.decorView.post { apply(activity) }
            }
        }
    }

    private fun installPageWatcher(activity: Activity) {
        val decor = activity.window.decorView
        synchronized(pageWatchers) {
            if (pageWatchers.containsKey(decor)) return
            val watcher = ViewTreeObserver.OnGlobalLayoutListener {
                val root = runCatching { activity.findViewById<ViewGroup>(android.R.id.content) }.getOrNull()
                    ?: return@OnGlobalLayoutListener
                val className = activity.javaClass.name.lowercase()
                val explicitChat = className.contains("aio") || className.contains("chat") ||
                    className.contains("conversation")
                val previous = synchronized(pageKinds) { pageKinds[activity] }
                // QQ can trigger dozens of global-layout callbacks per second. Only walk
                // the view tree for an editor probe twice per second on ambiguous pages.
                val shouldProbe = explicitChat || synchronized(lastPageProbeAt) {
                    val now = android.os.SystemClock.uptimeMillis()
                    val last = lastPageProbeAt[activity] ?: 0L
                    if (now - last >= 500L) {
                        lastPageProbeAt[activity] = now
                        true
                    } else false
                }
                val chatNow = when {
                    explicitChat -> true
                    shouldProbe -> containsBottomEditor(root)
                    else -> previous ?: false
                }
                if (previous != null && previous != chatNow) {
                    synchronized(pageKinds) { pageKinds[activity] = chatNow }
                    restore(activity)
                    root.post { runCatching { apply(activity) } }
                } else if (previous == null) {
                    synchronized(pageKinds) { pageKinds[activity] = chatNow }
                }
            }
            pageWatchers[decor] = watcher
            runCatching { decor.viewTreeObserver.addOnGlobalLayoutListener(watcher) }
        }
    }

    private fun apply(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (activity.packageName != "com.tencent.mobileqq" && activity.packageName != "com.tencent.tim") return
        if (activity.javaClass.name.startsWith("moe.ono.")) return
        val cfg = ConfigManager.getDefaultConfig()
        val enabled = cfg.getBooleanOrFalse(TNTLiquidGlassCenterActivity.KEY_ENABLED) &&
            cfg.getIntOrDefault(TNTLiquidGlassCenterActivity.KEY_MODE, 1) == 1
        if (!enabled) { restore(activity); return }

        val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val className = activity.javaClass.name.lowercase()
        val chatPage = className.contains("aio") || className.contains("chat") ||
            className.contains("conversation") || containsBottomEditor(root)
        synchronized(pageKinds) { pageKinds[activity] = chatPage }
        val pageEnabled = cfg.getBooleanOrDefault(
            if (chatPage) TNTLiquidGlassCenterActivity.KEY_CHAT else TNTLiquidGlassCenterActivity.KEY_MAIN,
            true
        )
        if (!pageEnabled) { restore(activity); return }

        val opacity = cfg.getIntOrDefault(TNTLiquidGlassCenterActivity.KEY_OPACITY, 72).coerceIn(25, 95)
        val radius = cfg.getIntOrDefault(TNTLiquidGlassCenterActivity.KEY_RADIUS, 22).coerceIn(10, 34)
        val globalAnimation = cfg.getBooleanOrFalse(TNTLiquidGlassCenterActivity.KEY_ANIMATION)
        val pageAnimation = cfg.getIntOrDefault(
            if (chatPage) TNTLiquidGlassCenterActivity.KEY_CHAT_ANIMATION
            else TNTLiquidGlassCenterActivity.KEY_MAIN_ANIMATION,
            -1
        )
        // -1 follows global, 0 forces on, 1 forces off (same order as the settings spinner).
        val animate = when (pageAnimation) {
            0 -> true
            1 -> false
            else -> globalAnimation
        }
        val nodes = ArrayList<View>(32)
        collect(root, nodes, 0)
        val rootLocation = IntArray(2)
        root.getLocationOnScreen(rootLocation)
        val rootWidth = root.width
        val rootHeight = root.height
        if (rootWidth <= 0 || rootHeight <= 0) return

        fun bounds(view: View): IntArray {
            val p = IntArray(2)
            view.getLocationOnScreen(p)
            return intArrayOf(p[0] - rootLocation[0], p[1] - rootLocation[1])
        }
        fun wide(view: View, ratio: Float = .62f) = view.width >= rootWidth * ratio
        fun tokenMatch(view: View, tokens: List<String>) =
            view.resourceToken(activity).let { token -> token.isNotEmpty() && tokens.any(token::contains) }

        val topTokens = listOf("toolbar", "title_bar", "titlebar", "actionbar", "top_bar", "topbar")
        val bottomTokens = if (chatPage)
            listOf("aio_input", "input_panel", "input_bar", "composer", "chat_bottom", "bottom_panel", "send_panel")
        else listOf("bottom_tab", "tab_bar", "tabbar", "bottom_nav", "navigation_bar", "nav_bar")

        // QQ 9.x resource names vary between builds. Prefer exact semantic IDs, then use
        // conservative geometry + child structure as a fallback rather than styling random panels.
        val topById = nodes.filter { view ->
            view is ViewGroup && view.height in dp(activity, 36)..dp(activity, 112) &&
                tokenMatch(view, topTokens)
        }
        val topFallback = nodes.filter { view ->
            view is ViewGroup && wide(view, .72f) &&
                view.height in dp(activity, 40)..dp(activity, 104) &&
                bounds(view)[1] < rootHeight * .22f &&
                view.childCount in 1..14
        }.maxByOrNull { it.width }
        val top = (topById.ifEmpty { listOfNotNull(topFallback) }).take(1)

        val bottomById = nodes.filter { view ->
            view is ViewGroup && view.height in dp(activity, 42)..dp(activity, 160) &&
                tokenMatch(view, bottomTokens)
        }
        val bottomFallback = if (chatPage) {
            findEditorBar(root, rootWidth, rootHeight, activity)
                ?: findBottomChrome(nodes, rootWidth, rootHeight, activity)
        } else {
            nodes.filter { view ->
                view is ViewGroup && wide(view, .76f) &&
                    view.height in dp(activity, 40)..dp(activity, 144) &&
                    bounds(view)[1] > rootHeight * .76f &&
                    view.childCount in 2..12 &&
                    countClickableChildren(view) >= 1
            }.maxByOrNull { it.width }
                ?: findBottomChrome(nodes, rootWidth, rootHeight, activity)
        }
        val bottom = bottomById.ifEmpty { listOfNotNull(bottomFallback) }

        val bubbles = if (chatPage) nodes.filter { view ->
            view is ViewGroup && view.height in dp(activity, 24)..dp(activity, 180) &&
                tokenMatch(view, listOf("bubble", "msg_bubble", "chat_bubble", "aio_item_bg"))
        } else emptyList()
        // Style existing QQ layout containers, not replacement controls or overlay widgets.
        // QQ 9.x often nests the actual page surface directly under android.R.id.content.
        val pageSurface = nodes.filterIsInstance<ViewGroup>().filter { view ->
            view.parent === root && wide(view, .94f) &&
                view.height >= rootHeight * .42f && view.childCount > 0 && view !== root
        }.maxByOrNull { it.width.toLong() * it.height.toLong() }
        val targets = (top + bottom + bubbles + listOfNotNull(pageSurface)).distinct().take(18)
        if (targets.isEmpty()) return
        val alpha = (opacity * 1.75f).toInt().coerceIn(55, 190)
        val globalTint = cfg.getIntOrDefault(TNTLiquidGlassCenterActivity.KEY_TINT, 0).coerceIn(0, 2)
        val pageTint = cfg.getIntOrDefault(
            if (chatPage) TNTLiquidGlassCenterActivity.KEY_CHAT_TINT else TNTLiquidGlassCenterActivity.KEY_MAIN_TINT,
            -1
        )
        val tint = if (pageTint in 0..2) pageTint else globalTint
        targets.forEach { view ->
            synchronized(applied) {
                if (applied.containsKey(view)) return@synchronized
                val glass = GlassSurfaceDrawable(alpha, radius.toFloat(), animate, tint)
                applied[view] = Applied(view.background, glass)
                view.background = glass
                view.invalidate()
            }
        }
        synchronized(activities) { activities[activity] = WeakReference(activity) }
    }

    private fun countClickableChildren(group: ViewGroup): Int {
        var count = 0
        for (i in 0 until minOf(group.childCount, 16)) {
            val child = group.getChildAt(i)
            if (child.isClickable || child.hasOnClickListeners()) count++
        }
        return count
    }

    private fun findEditorBar(root: ViewGroup, rootWidth: Int, rootHeight: Int, activity: Activity): ViewGroup? {
        var editor: EditText? = null
        fun walk(view: View, depth: Int) {
            if (editor != null || depth > 18) return
            if (view is EditText && view.isShown) {
                val p = IntArray(2)
                view.getLocationOnScreen(p)
                val rp = IntArray(2)
                root.getLocationOnScreen(rp)
                if (p[1] - rp[1] > rootHeight * .58f) editor = view
                return
            }
            if (view is ViewGroup) for (i in 0 until minOf(view.childCount, 80)) walk(view.getChildAt(i), depth + 1)
        }
        walk(root, 0)
        var candidate = editor?.parent as? ViewGroup
        repeat(5) {
            val current = candidate ?: return@repeat
            if (current.width >= rootWidth * .62f &&
                current.height in dp(activity, 42)..dp(activity, 190)) return current
            candidate = current.parent as? ViewGroup
        }
        return null
    }

    private fun findBottomChrome(
        nodes: List<View>,
        rootWidth: Int,
        rootHeight: Int,
        activity: Activity
    ): ViewGroup? {
        return nodes.asSequence()
            .filterIsInstance<ViewGroup>()
            .filter { view ->
                val location = IntArray(2)
                view.getLocationOnScreen(location)
                val rootLocation = IntArray(2)
                activity.findViewById<View>(android.R.id.content)?.getLocationOnScreen(rootLocation)
                val top = location[1] - rootLocation[1]
                view.width >= rootWidth * .76f &&
                    view.height in dp(activity, 40)..dp(activity, 176) &&
                    top > rootHeight * .72f &&
                    view.childCount in 1..16
            }
            .maxByOrNull { it.width * minOf(it.childCount, 6) }
    }

    private fun containsBottomEditor(root: View): Boolean {
        var found = false
        fun walk(view: View, depth: Int) {
            if (found || depth > 18) return
            if (view is EditText && view.isShown) {
                val location = IntArray(2)
                view.getLocationOnScreen(location)
                val rootLocation = IntArray(2)
                root.getLocationOnScreen(rootLocation)
                if (location[1] - rootLocation[1] > root.height * .58f) {
                    found = true
                    return
                }
            }
            if (view is ViewGroup) for (i in 0 until minOf(view.childCount, 80)) walk(view.getChildAt(i), depth + 1)
        }
        walk(root, 0)
        return found
    }

    private fun collect(view: View, out: MutableList<View>, depth: Int) {
        if (depth > 16 || out.size >= 1400) return
        out.add(view)
        if (view is ViewGroup) {
            for (i in 0 until minOf(view.childCount, 100)) collect(view.getChildAt(i), out, depth + 1)
        }
    }

    private fun restore(activity: Activity) {
        val root = runCatching { activity.findViewById<ViewGroup>(android.R.id.content) }.getOrNull()
        val toRestore = synchronized(applied) {
            val entries = applied.entries.filter { entry ->
                entry.key.rootView === activity.window.decorView.rootView ||
                    (root != null && entry.key.rootView === root.rootView)
            }
            entries.map { Triple(it.key, it.value.original, it.value.glass) }.also {
                entries.forEach { entry -> applied.remove(entry.key) }
            }
        }
        toRestore.forEach { (view, original, glass) ->
            runCatching {
                glass.stop()
                view.background = original
                view.invalidate()
            }
        }
    }

    private fun dp(context: Context, value: Int) = (value * context.resources.displayMetrics.density + .5f).toInt()

    private fun View.resourceToken(context: Context): String = runCatching {
        if (id == View.NO_ID) "" else context.resources.getResourceEntryName(id).lowercase()
    }.getOrDefault("")
}

/** Android 10+ safe glass material: translucent layered gradient, rim light and optional shimmer. */
private class GlassSurfaceDrawable(
    private val fillAlpha: Int,
    private val cornerRadius: Float,
    animated: Boolean,
    private val tintMode: Int
) : android.graphics.drawable.Drawable() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f
        color = Color.argb(118, 235, 247, 255)
    }
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f
        color = Color.argb(48, 255, 255, 255)
    }
    private var phase = 0f
    private val animator: ValueAnimator? = if (animated) ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 7200L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            phase = it.animatedValue as Float
            invalidateSelf()
        }
        start()
    } else null

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val rect = RectF(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
        val r = cornerRadius
        val pulse = if (animator == null) 1f else (0.94f + 0.06f * kotlin.math.sin(phase * 6.28318f))
        val a = (fillAlpha * pulse).toInt().coerceIn(0, 220)
        val palette = when (tintMode) {
            1 -> Triple(intArrayOf(224, 240, 250), intArrayOf(128, 178, 207), intArrayOf(42, 75, 103))
            2 -> Triple(intArrayOf(226, 207, 255), intArrayOf(151, 119, 196), intArrayOf(54, 39, 88))
            else -> Triple(intArrayOf(174, 211, 245), intArrayOf(74, 128, 190), intArrayOf(23, 47, 82))
        }
        val bright = Color.argb((a * .72f).toInt(), palette.first[0], palette.first[1], palette.first[2])
        val base = Color.argb(a, palette.second[0], palette.second[1], palette.second[2])
        val dark = Color.argb((a * .86f).toInt(), palette.third[0], palette.third[1], palette.third[2])
        val startX = rect.left + rect.width() * (phase - .25f)
        fill.shader = LinearGradient(
            startX, rect.top, startX + rect.width() * .8f, rect.bottom,
            intArrayOf(bright, base, dark), floatArrayOf(0f, .52f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, r, r, fill)
        fill.shader = null
        val highlight = RectF(rect.left + 1f, rect.top + 1f, rect.right - 1f, rect.top + rect.height() * .32f)
        fill.shader = LinearGradient(
            highlight.left, highlight.top, highlight.left, highlight.bottom,
            intArrayOf(Color.argb(34, 255, 255, 255), Color.TRANSPARENT), null, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(highlight, r, r, fill)
        fill.shader = null
        canvas.drawRoundRect(rect, r, r, rim)
        val x = rect.left + rect.width() * phase
        canvas.drawLine(x, rect.top + 5f, x + rect.width() * .13f, rect.bottom - 5f, shine)
    }

    fun stop() { animator?.cancel() }
    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { fill.colorFilter = colorFilter }
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

@HookItem(
    path = "界面定制/液态玻璃中心",
    description = "独立管理 QQ 主界面与聊天界面的原生/液态玻璃样式、透明度、圆角和动态高光。"
)
class TNTLiquidGlassCenterEntry : BaseClickableFunctionHookItem() {
    override fun targetProcess(): Int = SyncUtils.PROC_MAIN
    override fun alwaysRun(): Boolean = true
    override fun entry(classLoader: ClassLoader) = TNTLiquidGlassRuntime.install()
    override fun onClick(context: Context) {
        TNTLiquidGlassRuntime.install(context)
        val intent = Intent(context, TNTLiquidGlassCenterActivity::class.java)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}
