package moe.ono.hooks.item.developer

import android.app.Activity
import android.app.Application
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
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

/**
 * TNT Liquid Glass — page-level glass theme (Telegram-inspired).
 *
 * Instead of patching random controls, this replaces the page's base surface (the window
 * background) with a full-page glass paper and turns QQ's own top / bottom bars into floating
 * glass capsules. Everything underneath stays QQ's original view tree and click handling.
 * The style can be switched back to native QQ at any time from the standalone center page.
 */
object TNTLiquidGlassRuntime {
    private data class StyledView(val view: View, val original: Drawable?)

    private data class Scene(
        val windowBackground: Drawable?,
        val styled: List<StyledView>
    )

    private val scenes = WeakHashMap<Activity, Scene>()
    private val tracked = WeakHashMap<Activity, WeakReference<Activity>>()
    private val pageKinds = WeakHashMap<Activity, Boolean>()
    private val lastPageProbeAt = WeakHashMap<Activity, Long>()
    private val watchers = WeakHashMap<View, ViewTreeObserver.OnGlobalLayoutListener>()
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
                        if (!isQQ(activity)) return
                        synchronized(tracked) { tracked[activity] = WeakReference(activity) }
                        installPageWatcher(activity)
                        // QQ builds AIO / main fragments asynchronously; probe after each layout phase.
                        listOf(120L, 420L, 900L, 1600L).forEach { delay ->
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
                        synchronized(tracked) { tracked.remove(activity) }
                        synchronized(pageKinds) { pageKinds.remove(activity) }
                        synchronized(lastPageProbeAt) { lastPageProbeAt.remove(activity) }
                        val decor = runCatching { activity.window.decorView }.getOrNull() ?: return
                        val watcher = synchronized(watchers) { watchers.remove(decor) }
                        if (watcher != null) runCatching {
                            if (decor.viewTreeObserver.isAlive) decor.viewTreeObserver.removeOnGlobalLayoutListener(watcher)
                        }
                    }
                })
                installed = true
            }
            val current = runCatching { ContextUtils.getCurrentActivity() }.getOrNull()
            if (current != null && isQQ(current)) {
                synchronized(tracked) { tracked[current] = WeakReference(current) }
                installPageWatcher(current)
                current.window.decorView.postDelayed({ runCatching { apply(current) } }, 400L)
            }
        }
    }

    fun isGlassEnabled(): Boolean {
        val cfg = ConfigManager.getDefaultConfig()
        return cfg.getBooleanOrFalse(TNTLiquidGlassCenterActivity.KEY_ENABLED) &&
            cfg.getIntOrDefault(TNTLiquidGlassCenterActivity.KEY_MODE, 1) == 1
    }

    fun refreshAll() {
        val snapshot = synchronized(tracked) { tracked.keys.toList() }
        snapshot.forEach { activity ->
            runCatching {
                restore(activity)
                activity.window.decorView.post { apply(activity) }
            }
        }
    }

    private fun isQQ(activity: Activity): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return false
        val pkg = activity.packageName
        if (pkg != "com.tencent.mobileqq" && pkg != "com.tencent.tim") return false
        return !activity.javaClass.name.startsWith("moe.ono.")
    }

    private fun installPageWatcher(activity: Activity) {
        val decor = activity.window.decorView
        synchronized(watchers) {
            if (watchers.containsKey(decor)) return
            val watcher = ViewTreeObserver.OnGlobalLayoutListener {
                if (!isGlassEnabled()) return@OnGlobalLayoutListener
                val root = runCatching { activity.findViewById<ViewGroup>(android.R.id.content) }.getOrNull()
                    ?: return@OnGlobalLayoutListener
                val className = activity.javaClass.name.lowercase()
                val explicitChat = className.contains("aio") || className.contains("chat") ||
                    className.contains("conversation")
                val previous = synchronized(pageKinds) { pageKinds[activity] }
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
            watchers[decor] = watcher
            runCatching { decor.viewTreeObserver.addOnGlobalLayoutListener(watcher) }
        }
    }

    private fun apply(activity: Activity) {
        if (!isQQ(activity)) return
        if (!isGlassEnabled()) { restore(activity); return }
        val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        if (root.width <= 0 || root.height <= 0) return
        val cfg = ConfigManager.getDefaultConfig()
        val className = activity.javaClass.name.lowercase()
        val chatPage = className.contains("aio") || className.contains("chat") ||
            className.contains("conversation") || containsBottomEditor(root)
        synchronized(pageKinds) { pageKinds[activity] = chatPage }
        val pageEnabled = cfg.getBooleanOrDefault(
            if (chatPage) TNTLiquidGlassCenterActivity.KEY_CHAT else TNTLiquidGlassCenterActivity.KEY_MAIN,
            true
        )
        if (!pageEnabled) { restore(activity); return }
        // Already applied for this page kind — avoid stacking duplicate work.
        if (scenes.containsKey(activity)) return

        val dark = (activity.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        val tint = cfg.getIntOrDefault(
            if (chatPage) TNTLiquidGlassCenterActivity.KEY_CHAT_TINT else TNTLiquidGlassCenterActivity.KEY_MAIN_TINT,
            -1
        ).let { if (it in 0..2) it else cfg.getIntOrDefault(TNTLiquidGlassCenterActivity.KEY_TINT, 0) }
            .coerceIn(0, 2)
        val opacity = cfg.getIntOrDefault(TNTLiquidGlassCenterActivity.KEY_OPACITY, 72).coerceIn(25, 95)
        val radius = cfg.getIntOrDefault(TNTLiquidGlassCenterActivity.KEY_RADIUS, 22).coerceIn(10, 34)
        val globalAnimation = cfg.getBooleanOrFalse(TNTLiquidGlassCenterActivity.KEY_ANIMATION)
        val pageAnimation = cfg.getIntOrDefault(
            if (chatPage) TNTLiquidGlassCenterActivity.KEY_CHAT_ANIMATION
            else TNTLiquidGlassCenterActivity.KEY_MAIN_ANIMATION,
            -1
        )
        val animate = when (pageAnimation) { 0 -> true; 1 -> false; else -> globalAnimation }

        val styled = ArrayList<StyledView>(8)
        // 1) Replace the page's own base surface with a full-page glass paper.
        val window = activity.window
        val originalWindowBackground = window.decorView.background
        runCatching {
            window.setBackgroundDrawable(
                LiquidGlassPaperDrawable(activity, tint, dark, chatPage)
            )
        }

        // 2) Turn QQ's top / bottom bars into floating glass capsules (geometry only, no touch changes).
        val bars = findChromeBars(activity, root, chatPage, dark)
        val alpha = (opacity * 1.7f).toInt().coerceIn(55, 200)
        bars.forEach { bar ->
            styled.add(StyledView(bar, bar.background))
            bar.background = GlassSurfaceDrawable(alpha, radius.toFloat(), animate, tint, dark)
            bar.invalidate()
        }

        scenes[activity] = Scene(originalWindowBackground, styled)
    }

    private fun restore(activity: Activity) {
        val scene = synchronized(scenes) { scenes.remove(activity) } ?: return
        runCatching {
            activity.window.setBackgroundDrawable(scene.windowBackground)
        }
        scene.styled.forEach { item ->
            runCatching {
                (item.view.background as? GlassSurfaceDrawable)?.stop()
                item.view.background = item.original
                item.view.invalidate()
            }
        }
    }

    private fun findChromeBars(activity: Activity, root: ViewGroup, chatPage: Boolean, dark: Boolean): List<View> {
        val width = root.width
        val height = root.height
        if (width <= 0 || height <= 0) return emptyList()
        val nodes = ArrayList<View>(64)
        fun collect(view: View, depth: Int) {
            if (depth > 14 || nodes.size >= 900) return
            nodes.add(view)
            if (view is ViewGroup) for (i in 0 until minOf(view.childCount, 80)) collect(view.getChildAt(i), depth + 1)
        }
        collect(root, 0)
        val rootLocation = IntArray(2)
        root.getLocationOnScreen(rootLocation)
        fun topOffset(view: View): Int {
            val p = IntArray(2)
            view.getLocationOnScreen(p)
            return p[1] - rootLocation[1]
        }
        fun tokens(view: View): String = runCatching {
            if (view.id == View.NO_ID) "" else activity.resources.getResourceEntryName(view.id).lowercase()
        }.getOrDefault("")
        fun dp(value: Int) = (value * activity.resources.displayMetrics.density + .5f).toInt()

        val topTokens = listOf("toolbar", "title_bar", "titlebar", "actionbar", "top_bar", "topbar", "nav_title", "aio_title")
        val bottomTokens = if (chatPage) {
            listOf("aio_input", "input_panel", "input_bar", "composer", "chat_bottom", "bottom_panel", "send_panel")
        } else {
            listOf("bottom_tab", "tab_bar", "tabbar", "bottom_nav", "navigation_bar", "nav_bar")
        }

        val topBar = nodes.filterIsInstance<ViewGroup>().filter { v ->
            v.width >= width * .62f && v.height in dp(34)..dp(118) && topOffset(v) < height * .24f &&
                (tokens(v).let { t -> topTokens.any { t.contains(it) } } || v.childCount in 1..14)
        }.sortedByDescending { it.width * minOf(it.childCount + 1, 8) }.firstOrNull()

        val bottomBar = nodes.filterIsInstance<ViewGroup>().filter { v ->
            v.width >= width * .62f && v.height in dp(36)..dp(164) && topOffset(v) > height * .68f &&
                (tokens(v).let { t -> bottomTokens.any { t.contains(it) } } || v.childCount in 1..16)
        }.sortedByDescending { it.width * minOf(it.childCount + 1, 8) }.firstOrNull()

        return listOfNotNull(topBar, bottomBar)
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
}

/** Full-page glass paper drawn under QQ's content (Telegram-inspired soft gradient + light blobs). */
private class LiquidGlassPaperDrawable(
    private val ctx: Context,
    private val tintMode: Int,
    private val dark: Boolean,
    private val chatPage: Boolean
) : Drawable() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val blob = Paint(Paint.ANTI_ALIAS_FLAG)
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.1f
        color = if (dark) Color.argb(40, 200, 224, 255) else Color.argb(70, 255, 255, 255)
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        val palette = when (tintMode) {
            1 -> if (dark) intArrayOf(0xFF12161D.toInt(), 0xFF1A202A.toInt(), 0xFF222A36.toInt())
                 else intArrayOf(0xFFFAFCFF.toInt(), 0xFFF1F5FB.toInt(), 0xFFE8EEF7.toInt())
            2 -> if (dark) intArrayOf(0xFF0F1F1D.toInt(), 0xFF132825.toInt(), 0xFF18322E.toInt())
                 else intArrayOf(0xFFEDF9F6.toInt(), 0xFFE0F3EF.toInt(), 0xFFD2EAE5.toInt())
            else -> if (dark) intArrayOf(0xFF0B1220.toInt(), 0xFF101A2C.toInt(), 0xFF17233A.toInt())
                    else intArrayOf(0xFFECF4FE.toInt(), 0xFFDCE9F8.toInt(), 0xFFCFDFF3.toInt())
        }
        fill.shader = LinearGradient(
            b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(),
            palette, floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawRect(b, fill)
        fill.shader = null

        // Soft light blobs give the flat gradient a liquid-glass depth.
        val blobColor = if (dark) Color.argb(38, 120, 170, 255) else Color.argb(120, 255, 255, 255)
        blob.shader = RadialGradient(
            b.left + w * .82f, b.top + h * .18f, maxOf(w, h) * .55f,
            intArrayOf(blobColor, Color.TRANSPARENT), floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawRect(b, blob)
        blob.shader = RadialGradient(
            b.left + w * .12f, b.top + h * (if (chatPage) .82f else .92f), maxOf(w, h) * .5f,
            intArrayOf(if (dark) Color.argb(26, 90, 160, 240) else Color.argb(70, 190, 224, 255), Color.TRANSPARENT),
            floatArrayOf(0f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawRect(b, blob)
        blob.shader = null
        canvas.drawRect(b, border)
    }

    override fun setAlpha(alpha: Int) { fill.alpha = alpha; blob.alpha = alpha }
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { fill.colorFilter = colorFilter }
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** Glass capsule used by QQ's own top / bottom bars. Soft, static by default — no neon sweep. */
private class GlassSurfaceDrawable(
    private val fillAlpha: Int,
    private val cornerRadius: Float,
    animated: Boolean,
    private val tintMode: Int,
    private val dark: Boolean
) : Drawable() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.0f
    }
    private val shine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 16f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private var animator: android.animation.ValueAnimator? = null
    private var phase = .5f

    init {
        if (animated) {
            animator = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 9000L
                repeatCount = android.animation.ValueAnimator.INFINITE
                repeatMode = android.animation.ValueAnimator.REVERSE
                interpolator = android.view.animation.AccelerateDecelerateInterpolator()
                addUpdateListener {
                    phase = it.animatedValue as Float
                    invalidateSelf()
                }
                start()
            }
        }
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val rect = RectF(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat())
        val r = cornerRadius.coerceAtMost(rect.height() / 2f)

        // Base tint
        val (top, mid, bottom) = when (tintMode) {
            1 -> if (dark) Triple(0xFF20, 0xFF26, 0xFF2E) else Triple(0xFA, 0xF1, 0xE6)
            2 -> if (dark) Triple(0x14, 0x2A, 0x28) else Triple(0xEC, 0xFA, 0xF4)
            else -> if (dark) Triple(0x14, 0x1F, 0x30) else Triple(0xF2, 0xF8, 0xFF)
        }
        val a = fillAlpha.coerceIn(40, 215)
        val cTop = Color.argb((a * .96f).toInt(), top, (top + 22).coerceAtMost(255), (top + 34).coerceAtMost(255))
        val cMid = Color.argb((a * .82f).toInt(), mid, (mid + 18).coerceAtMost(255), (mid + 28).coerceAtMost(255))
        val cBottom = Color.argb((a * .92f).toInt(), bottom, (bottom + 12).coerceAtMost(255), (bottom + 22).coerceAtMost(255))

        fill.shader = LinearGradient(
            rect.left, rect.top, rect.left, rect.bottom,
            intArrayOf(cTop, cMid, cBottom), floatArrayOf(0f, .55f, 1f), Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, r, r, fill)
        fill.shader = null

        // Top specular highlight
        fill.shader = LinearGradient(
            rect.left, rect.top, rect.left, rect.top + rect.height() * .5f,
            intArrayOf(Color.argb(if (dark) 26 else 96, 255, 255, 255), Color.TRANSPARENT),
            null, Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(rect, r, r, fill)
        fill.shader = null

        // Moving sheen (subtle, optional)
        if (animator != null) {
            val cx = rect.left + rect.width() * phase
            shine.color = Color.argb(if (dark) 10 else 26, 255, 255, 255)
            canvas.save()
            canvas.clipRect(rect.left, rect.top, rect.left + rect.width() * phase, rect.bottom)
            canvas.drawLine(cx - rect.width() * .18f, rect.top, cx, rect.bottom, shine)
            canvas.restore()
        }

        rim.color = if (dark) Color.argb(70, 190, 220, 255) else Color.argb(115, 255, 255, 255)
        canvas.drawRoundRect(rect, r, r, rim)
    }

    fun stop() { animator?.cancel(); animator = null }
    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { fill.colorFilter = colorFilter }
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

@HookItem(
    path = "液态玻璃/液态玻璃中心",
    description = "独立管理 QQ 主界面与聊天界面的原生 / 液态玻璃页面风格；整页玻璃底与悬浮顶栏底栏。"
)
class TNTLiquidGlassCenterEntry : BaseClickableFunctionHookItem() {
    override fun targetProcess(): Int = SyncUtils.PROC_MAIN
    override fun alwaysRun(): Boolean = true
    override fun entry(classLoader: ClassLoader) = TNTLiquidGlassRuntime.install()
    override fun onClick(context: Context) {
        openCenter(context)
    }

    companion object {
        /** Opens the standalone Liquid Glass page from either QQ or the TNT module process. */
        fun openCenter(context: Context) {
            TNTLiquidGlassRuntime.install(context)
            val moduleIntent = android.content.Intent().setClassName(
                moe.ono.BuildConfig.APPLICATION_ID,
                TNTLiquidGlassCenterActivity::class.java.name
            ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            val opened = runCatching { context.startActivity(moduleIntent) }.isSuccess
            if (!opened) {
                runCatching {
                    val fallback = android.content.Intent(context, TNTLiquidGlassCenterActivity::class.java)
                    if (context !is Activity) fallback.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(fallback)
                }
            }
        }
    }
}
