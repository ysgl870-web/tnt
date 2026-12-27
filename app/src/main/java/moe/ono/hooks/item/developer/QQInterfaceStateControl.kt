package moe.ono.hooks.item.developer

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import moe.ono.config.ConfigManager
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.ContextUtils
import moe.ono.util.SyncUtils
import java.util.WeakHashMap

/**
 * TNT interface state controller.
 *
 * System-bar color is applied through Window.statusBarColor/navigationBarColor.
 * A genuinely transparent bar additionally requires drawing the app content behind it,
 * enabled with LAYOUT_FULLSCREEN / LAYOUT_HIDE_NAVIGATION. The original flags are
 * retained per Activity and restored when the user selects "follow system".
 */
@HookItem(
    path = "抓取区/界面状态控制",
    description = "控制 QQ 顶栏、底栏颜色与透明度，并同步设置控件探测悬浮面板外观。"
)
class QQInterfaceStateControl : BaseClickableFunctionHookItem() {
    override fun targetProcess(): Int = SyncUtils.PROC_MAIN
    override fun alwaysRun(): Boolean = true
    override fun entry(classLoader: ClassLoader) = InterfaceStateRuntime.install()

    override fun onClick(context: Context) {
        InterfaceStateRuntime.install()
        QQInterfaceStateDialog.show(context)
    }
}

private object InterfaceStateRuntime {
    private const val ENABLED = "tnt_interface_state_enabled"
    private const val TOP_MODE = "tnt_interface_top_mode"
    private const val BOTTOM_MODE = "tnt_interface_bottom_mode"
    private const val TOP_COLOR = "tnt_interface_top_color"
    private const val BOTTOM_COLOR = "tnt_interface_bottom_color"
    private const val TOP_ALPHA = "tnt_interface_top_alpha"
    private const val BOTTOM_ALPHA = "tnt_interface_bottom_alpha"
    private const val FLOAT_ALPHA = "tnt_interface_float_alpha"
    private const val FLOAT_COLOR = "tnt_interface_float_color"

    private data class Original(
        val statusColor: Int,
        val navigationColor: Int,
        val uiFlags: Int,
        val windowFlags: Int,
        val dividerColor: Int,
        val statusContrastEnforced: Boolean,
        val navigationContrastEnforced: Boolean
    )
    private val originals = WeakHashMap<Activity, Original>()
    private val barOriginals = WeakHashMap<View, android.graphics.drawable.Drawable?>()
    private val barTouched = WeakHashMap<Activity, MutableList<View>>()
    @Volatile private var installed = false

    fun install() {
        if (installed) return
        synchronized(this) {
            if (installed) return
            val app = (runCatching { moe.ono.util.HostInfo.getApplication() }.getOrNull() as? Application)
                ?: runCatching { ContextUtils.getCurrentActivity()?.application }.getOrNull()
                ?: return
            runCatching {
                app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
                    override fun onActivityStarted(activity: Activity) = Unit
                    override fun onActivityResumed(activity: Activity) {
                        activity.window.decorView.post {
                            runCatching { apply(activity) }
                        }
                    }
                    override fun onActivityPaused(activity: Activity) = Unit
                    override fun onActivityStopped(activity: Activity) = Unit
                    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
                    override fun onActivityDestroyed(activity: Activity) { originals.remove(activity) }
                })
                installed = true
            }
        }
    }

    fun saveAndApply(
        context: Context,
        topMode: Int,
        bottomMode: Int,
        topColor: Int,
        bottomColor: Int,
        topAlpha: Int,
        bottomAlpha: Int,
        floatAlpha: Int,
        floatColor: Int
    ) {
        val cfg = ConfigManager.getDefaultConfig()
        cfg.edit()
            .putBoolean(ENABLED, topMode != 0 || bottomMode != 0)
            .putInt(TOP_MODE, topMode).putInt(BOTTOM_MODE, bottomMode)
            .putInt(TOP_COLOR, topColor).putInt(BOTTOM_COLOR, bottomColor)
            .putInt(TOP_ALPHA, topAlpha).putInt(BOTTOM_ALPHA, bottomAlpha)
            .putInt(FLOAT_ALPHA, floatAlpha).putInt(FLOAT_COLOR, floatColor)
            // Keep the existing TNT floating panel renderer in sync with this page.
            .putInt("tnt_qq_inspector_panel_alpha", floatAlpha)
            .putInt("tnt_qq_inspector_panel_color", floatColor)
            .apply()
        install()
        val activity = context as? Activity ?: ContextUtils.getCurrentActivity()
        if (activity != null) apply(activity)
    }

    fun disableAndRestore(context: Context) {
        ConfigManager.getDefaultConfig().edit().putBoolean(ENABLED, false).apply()
        val activity = context as? Activity ?: ContextUtils.getCurrentActivity()
        if (activity != null) restore(activity)
    }

    private fun restore(activity: Activity) {
        synchronized(barTouched) {
            barTouched.remove(activity)?.forEach { view ->
                runCatching {
                    if (barOriginals.containsKey(view)) {
                        view.background = barOriginals.remove(view)
                        view.invalidate()
                    }
                }
            }
        }
        val original = synchronized(originals) { originals.remove(activity) } ?: return
        runCatching {
            activity.window.statusBarColor = original.statusColor
            activity.window.navigationBarColor = original.navigationColor
            activity.window.decorView.systemUiVisibility = original.uiFlags
            activity.window.attributes = activity.window.attributes.apply { flags = original.windowFlags }
            if (Build.VERSION.SDK_INT >= 28) activity.window.navigationBarDividerColor = original.dividerColor
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                activity.window.isStatusBarContrastEnforced = original.statusContrastEnforced
                activity.window.isNavigationBarContrastEnforced = original.navigationContrastEnforced
            }
        }
    }

    /** Locate QQ's own in-page top bar / bottom bar and paint them like the system bars. */
    private fun applyPageBars(
        activity: Activity,
        topMode: Int,
        bottomMode: Int,
        topColor: Int,
        topAlpha: Int,
        bottomColor: Int,
        bottomAlpha: Int
    ) {
        val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val width = root.width
        val height = root.height
        if (width <= 0 || height <= 0) return
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int) = (value * density + .5f).toInt()

        val nodes = ArrayList<View>(96)
        fun collect(view: View, depth: Int) {
            if (depth > 14 || nodes.size > 700) return
            nodes.add(view)
            if (view is ViewGroup) for (i in 0 until minOf(view.childCount, 60)) collect(view.getChildAt(i), depth + 1)
        }
        collect(root, 0)

        val rootLocation = IntArray(2)
        root.getLocationOnScreen(rootLocation)
        fun topOffset(view: View): Int {
            val p = IntArray(2)
            view.getLocationOnScreen(p)
            return p[1] - rootLocation[1]
        }
        fun token(view: View): String = runCatching {
            if (view.id == View.NO_ID) "" else activity.resources.getResourceEntryName(view.id).lowercase()
        }.getOrDefault("")

        val topTokens = listOf("toolbar", "title_bar", "titlebar", "actionbar", "top_bar", "topbar", "nav_title", "aio_title")
        val bottomTokens = listOf("bottom_tab", "tab_bar", "tabbar", "bottom_nav", "navigation_bar", "nav_bar", "aio_input", "input_panel", "chat_bottom", "bottom_panel")

        val topBar = nodes.filterIsInstance<ViewGroup>().filter { v ->
            v.width >= width * .62f && v.height in dp(36)..dp(120) &&
                topOffset(v) < height * .24f &&
                (token(v).let { t -> topTokens.any { t.contains(it) } } || v.childCount in 1..14)
        }.sortedByDescending { it.width * minOf(it.childCount + 1, 8) }.firstOrNull()

        val bottomBar = nodes.filterIsInstance<ViewGroup>().filter { v ->
            v.width >= width * .62f && v.height in dp(36)..dp(160) &&
                topOffset(v) > height * .68f &&
                (token(v).let { t -> bottomTokens.any { t.contains(it) } } || v.childCount in 1..16)
        }.sortedByDescending { it.width * minOf(it.childCount + 1, 8) }.firstOrNull()

        val touched = synchronized(barTouched) { barTouched.getOrPut(activity) { ArrayList() } }
        fun paint(view: View?, mode: Int, color: Int, alpha: Int) {
            view ?: return
            synchronized(barOriginals) {
                if (!barOriginals.containsKey(view)) barOriginals[view] = view.background
            }
            if (!touched.contains(view)) touched.add(view)
            runCatching {
                if (mode == 0) {
                    view.background = synchronized(barOriginals) { barOriginals.remove(view) }
                } else {
                    val a = if (mode == 2) 0 else (alpha * 255 / 100)
                    view.background = android.graphics.drawable.ColorDrawable(
                        Color.argb(a.coerceIn(0, 255), Color.red(color), Color.green(color), Color.blue(color))
                    )
                }
                view.invalidate()
            }
        }
        // Only paint the side the user actually changed; mode 0 restores the original drawable.
        paint(topBar, topMode, topColor, topAlpha)
        paint(bottomBar, bottomMode, bottomColor, bottomAlpha)
    }

    fun apply(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (activity.packageName !in setOf("com.tencent.mobileqq", "com.tencent.tim")) return
        if (activity.javaClass.name.startsWith("moe.ono.")) return
        val cfg = ConfigManager.getDefaultConfig()
        if (!cfg.getBooleanOrFalse(ENABLED)) {
            restore(activity)
            return
        }
        val window = activity.window ?: return
        val original = synchronized(originals) {
            originals.getOrPut(activity) {
                Original(
                    statusColor = window.statusBarColor,
                    navigationColor = window.navigationBarColor,
                    uiFlags = window.decorView.systemUiVisibility,
                    windowFlags = window.attributes.flags,
                    dividerColor = if (Build.VERSION.SDK_INT >= 28) window.navigationBarDividerColor else Color.TRANSPARENT,
                    statusContrastEnforced = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isStatusBarContrastEnforced else false,
                    navigationContrastEnforced = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) window.isNavigationBarContrastEnforced else false
                )
            }
        }
        val topMode = cfg.getIntOrDefault(TOP_MODE, 0)
        val bottomMode = cfg.getIntOrDefault(BOTTOM_MODE, 0)
        if (topMode == 0 && bottomMode == 0) {
            restore(activity)
            return
        }
        val flags = window.decorView.systemUiVisibility
        val fullScreen = View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
        val hideNavigation = View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        val stable = View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        val managedLayoutFlags = fullScreen or hideNavigation or stable
        var nextFlags = flags and managedLayoutFlags.inv()

        if (topMode == 0) {
            window.statusBarColor = original.statusColor
            nextFlags = nextFlags or (original.uiFlags and fullScreen)
        } else {
            val alpha = if (topMode == 2) 0 else cfg.getIntOrDefault(TOP_ALPHA, 100).coerceIn(0, 100)
            window.statusBarColor = withAlpha(cfg.getIntOrDefault(TOP_COLOR, 0x182740), alpha)
            if (topMode == 2) nextFlags = nextFlags or fullScreen
        }

        if (bottomMode == 0) {
            window.navigationBarColor = original.navigationColor
            nextFlags = nextFlags or (original.uiFlags and hideNavigation)
        } else {
            val alpha = if (bottomMode == 2) 0 else cfg.getIntOrDefault(BOTTOM_ALPHA, 100).coerceIn(0, 100)
            window.navigationBarColor = withAlpha(cfg.getIntOrDefault(BOTTOM_COLOR, 0x182740), alpha)
            if (bottomMode == 2) nextFlags = nextFlags or hideNavigation
        }

        if (topMode == 2 || bottomMode == 2) {
            nextFlags = nextFlags or stable
        } else {
            nextFlags = nextFlags or (original.uiFlags and stable)
        }

        // Window colors are ignored while the matching translucent window flag is set.
        // Enable system-bar drawing and clear translucency only for bars controlled here.
        val params = window.attributes
        val drawSystemBars = WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS
        val translucentStatus = WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
        val translucentNavigation = WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION
        var windowFlags = params.flags or drawSystemBars
        windowFlags = if (topMode == 0) {
            (windowFlags and translucentStatus.inv()) or (original.windowFlags and translucentStatus)
        } else {
            windowFlags and translucentStatus.inv()
        }
        windowFlags = if (bottomMode == 0) {
            (windowFlags and translucentNavigation.inv()) or (original.windowFlags and translucentNavigation)
        } else {
            windowFlags and translucentNavigation.inv()
        }
        if (params.flags != windowFlags) {
            params.flags = windowFlags
            window.attributes = params
        }

        // Pick readable system icon colors while leaving all unrelated QQ UI flags intact.
        val lightStatus = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        val lightNavigation = View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        nextFlags = if (topMode == 0) {
            (nextFlags and lightStatus.inv()) or (original.uiFlags and lightStatus)
        } else {
            if (isLightColor(window.statusBarColor)) nextFlags or lightStatus else nextFlags and lightStatus.inv()
        }
        if (Build.VERSION.SDK_INT >= 26) {
            nextFlags = if (bottomMode == 0) {
                (nextFlags and lightNavigation.inv()) or (original.uiFlags and lightNavigation)
            } else {
                if (isLightColor(window.navigationBarColor)) nextFlags or lightNavigation else nextFlags and lightNavigation.inv()
            }
        }
        // Preserve unrelated QQ flags and restore layout flags independently per system bar.
        window.decorView.systemUiVisibility = nextFlags

        // Paint QQ's own in-page top / bottom bars with the same palette so the control
        // actually changes what the user sees inside the app, not just the system bars.
        // When liquid glass is active it owns those bars; skip to avoid fighting over them.
        val glassOwnsBars = runCatching {
            cfg.getBooleanOrFalse("tnt_glass_enabled") && cfg.getIntOrDefault("tnt_glass_mode", 1) == 1
        }.getOrDefault(false)
        if (!glassOwnsBars) {
            applyPageBars(
                activity, topMode, bottomMode,
                cfg.getIntOrDefault(TOP_COLOR, 0x182740), cfg.getIntOrDefault(TOP_ALPHA, 86),
                cfg.getIntOrDefault(BOTTOM_COLOR, 0x182740), cfg.getIntOrDefault(BOTTOM_ALPHA, 86)
            )
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                window.isStatusBarContrastEnforced = false
                window.isNavigationBarContrastEnforced = false
            }
        }
    }

    private fun withAlpha(rgb: Int, alpha: Int): Int =
        Color.argb((alpha * 255 / 100).coerceIn(0, 255), Color.red(rgb), Color.green(rgb), Color.blue(rgb))

    private fun isLightColor(color: Int): Boolean =
        (Color.red(color) * 299 + Color.green(color) * 587 + Color.blue(color) * 114) >= 150_000
}

internal object QQInterfaceStateDialog {
    private val colors = listOf(
        "深海蓝" to 0x182740, "曜石黑" to 0x1B1D22, "星空紫" to 0x251D3A,
        "翡翠绿" to 0x15302B, "雾面白" to 0xF4F7FB
    )

    fun show(context: Context) {
        InterfaceStateRuntime.install()
        val cfg = ConfigManager.getDefaultConfig()
        var topMode = cfg.getIntOrDefault("tnt_interface_top_mode", 0).coerceIn(0, 2)
        var bottomMode = cfg.getIntOrDefault("tnt_interface_bottom_mode", 0).coerceIn(0, 2)
        var topColor = cfg.getIntOrDefault("tnt_interface_top_color", 0x182740)
        var bottomColor = cfg.getIntOrDefault("tnt_interface_bottom_color", 0x182740)
        var topAlpha = cfg.getIntOrDefault("tnt_interface_top_alpha", 86).coerceIn(0, 100)
        var bottomAlpha = cfg.getIntOrDefault("tnt_interface_bottom_alpha", 86).coerceIn(0, 100)
        val floatAlpha = cfg.getIntOrDefault("tnt_interface_float_alpha", 94).coerceIn(35, 100)
        val floatColor = cfg.getIntOrDefault("tnt_interface_float_color", 0x182740)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 18), dp(context, 8), dp(context, 18), dp(context, 8))
        }
        fun heading(value: String) {
            root.addView(TextView(context).apply {
                text = value; textSize = 14f; setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(TNTColors.ink)
                setPadding(0, dp(context, 10), 0, dp(context, 5))
            })
        }
        fun modeRow(title: String, initial: Int, changed: (Int) -> Unit) {
            heading(title)
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            listOf("跟随页面", "颜色/半透明", "完全透明").forEachIndexed { index, label ->
                row.addView(TextView(context).apply {
                    text = if (index == initial) "● $label" else label
                    textSize = 12f; gravity = android.view.Gravity.CENTER
                    setTextColor(if (index == initial) TNTColors.accent else TNTColors.textSecondary)
                    setPadding(dp(context, 7), dp(context, 9), dp(context, 7), dp(context, 9))
                    setOnClickListener {
                        for (i in 0 until row.childCount) (row.getChildAt(i) as TextView).text =
                            listOf("跟随页面", "颜色/半透明", "完全透明")[i]
                        for (i in 0 until row.childCount) (row.getChildAt(i) as TextView).setTextColor(
                            if (i == index) TNTColors.accent else TNTColors.textSecondary
                        )
                        text = "● $label"
                        changed(index)
                    }
                }, LinearLayout.LayoutParams(0, -2, 1f))
            }
            root.addView(row)
        }
        fun alphaControl(title: String, initial: Int, min: Int, max: Int, onChanged: (Int) -> Unit) {
            heading("$title：$initial%")
            val label = root.getChildAt(root.childCount - 1) as TextView
            val seek = SeekBar(context).apply { this.max = max - min; progress = initial.coerceIn(min, max) - min }
            seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    label.text = "$title：${progress + min}%"
                    onChanged(progress + min)
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
            root.addView(seek)
        }

        modeRow("顶栏状态", topMode) { topMode = it }
        alphaControl("顶栏透明度", topAlpha, 0, 100) { topAlpha = it }
        modeRow("底栏状态", bottomMode) { bottomMode = it }
        alphaControl("底栏透明度", bottomAlpha, 0, 100) { bottomAlpha = it }
        heading("悬浮面板同步透明度")
        var currentFloatAlpha = floatAlpha
        val floatLabel = root.getChildAt(root.childCount - 1) as TextView
        root.addView(SeekBar(context).apply {
            max = 65; progress = floatAlpha - 35
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    currentFloatAlpha = progress + 35
                    floatLabel.text = "悬浮面板同步透明度：$currentFloatAlpha%"
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        })
        fun colorPicker(title: String, selected: (Int) -> Unit) {
            heading(title)
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            colors.forEach { (name, color) ->
                row.addView(TextView(context).apply {
                    text = name
                    textSize = 10f
                    gravity = android.view.Gravity.CENTER
                    setTextColor(if (Color.luminance(color) < .45f) Color.WHITE else Color.BLACK)
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = dp(context, 8).toFloat()
                        setColor(Color.rgb(Color.red(color), Color.green(color), Color.blue(color)))
                    }
                    setPadding(dp(context, 5), dp(context, 8), dp(context, 5), dp(context, 8))
                    setOnClickListener { selected(color) }
                }, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    marginEnd = dp(context, 4)
                })
            }
            root.addView(row)
        }
        colorPicker("顶栏颜色") { topColor = it }
        colorPicker("底栏颜色") { bottomColor = it }
        TextView(context).apply {
            text = "悬浮面板同步使用顶栏颜色；透明度可单独调整。"
            textSize = 11f
            setTextColor(TNTColors.textMuted)
            setPadding(0, dp(context, 7), 0, 0)
        }.also(root::addView)
        AlertDialog.Builder(context)
            .setTitle("抓取区 · 界面状态控制")
            .setMessage("颜色/半透明模式按透明度绘制系统栏与 QQ 顶栏/底栏；完全透明模式会让 QQ 内容延伸到系统栏后方。若页面布局不适配，改回“跟随页面”。")
            .setView(ScrollView(context).apply { addView(root) })
            .setPositiveButton("保存并应用") { _, _ ->
                InterfaceStateRuntime.saveAndApply(
                    context, topMode, bottomMode, topColor, bottomColor,
                    topAlpha, bottomAlpha, currentFloatAlpha, topColor
                )
                Toast.makeText(context, "界面状态已保存并应用；其他页面切换后自动同步", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("恢复系统默认") { _, _ ->
                InterfaceStateRuntime.disableAndRestore(context)
                Toast.makeText(context, "已恢复当前页面原始系统栏与顶栏/底栏状态", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .showTNTStarfield(context)
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density + .5f).toInt()
}
