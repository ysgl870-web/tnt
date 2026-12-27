package moe.ono.hooks.item.developer

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import moe.ono.config.ConfigManager
import java.util.WeakHashMap

/**
 * TNT interface state controller.
 *
 * System-bar color is applied through Window.statusBarColor/navigationBarColor.
 * A genuinely transparent bar additionally requires drawing the app content behind it,
 * enabled with LAYOUT_FULLSCREEN / LAYOUT_HIDE_NAVIGATION. The original flags are
 * retained per Activity and restored when the user selects "follow system".
 */
internal object InterfaceStateRuntime {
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
    fun enabled() = ConfigManager.getDefaultConfig().getBooleanOrFalse(ENABLED)

    fun pageColor(top: Boolean): Int? {
        if (!enabled()) return null
        val cfg = ConfigManager.getDefaultConfig()
        return when (cfg.getIntOrDefault(if (top) TOP_MODE else BOTTOM_MODE, 0)) {
            1 -> withAlpha(cfg.getIntOrDefault(if (top) TOP_COLOR else BOTTOM_COLOR, 0x182740),
                cfg.getIntOrDefault(if (top) TOP_ALPHA else BOTTOM_ALPHA, 86).coerceIn(0, 100))
            2 -> Color.TRANSPARENT
            else -> null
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
        TNTLiquidGlassRuntime.install(context)
        TNTLiquidGlassRuntime.refreshAll()
    }

    fun disableAndRestore(context: Context) {
        ConfigManager.getDefaultConfig().edit().putBoolean(ENABLED, false)
            .putInt(TOP_MODE, 0).putInt(BOTTOM_MODE, 0).apply()
        TNTLiquidGlassRuntime.install(context)
        TNTLiquidGlassRuntime.refreshAll()
    }

    private fun restore(activity: Activity) {
        val original = synchronized(originals) { originals.remove(activity) } ?: return
        runCatching {
            activity.window.statusBarColor = original.statusColor
            activity.window.navigationBarColor = original.navigationColor
            val decor = activity.window.decorView
            val mask = View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
            decor.systemUiVisibility = (decor.systemUiVisibility and mask.inv()) or (original.uiFlags and mask)
            val flags = WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS or
                WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS or WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION
            activity.window.setFlags(original.windowFlags, flags)
            if (Build.VERSION.SDK_INT >= 28) activity.window.navigationBarDividerColor = original.dividerColor
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                activity.window.isStatusBarContrastEnforced = original.statusContrastEnforced
                activity.window.isNavigationBarContrastEnforced = original.navigationContrastEnforced
            }
        }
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
        nextFlags = if (topMode != 1 || Color.alpha(window.statusBarColor) < 80) {
            (nextFlags and lightStatus.inv()) or (original.uiFlags and lightStatus)
        } else {
            if (isLightColor(window.statusBarColor)) nextFlags or lightStatus else nextFlags and lightStatus.inv()
        }
        if (Build.VERSION.SDK_INT >= 26) {
            nextFlags = if (bottomMode != 1 || Color.alpha(window.navigationBarColor) < 80) {
                (nextFlags and lightNavigation.inv()) or (original.uiFlags and lightNavigation)
            } else {
                if (isLightColor(window.navigationBarColor)) nextFlags or lightNavigation else nextFlags and lightNavigation.inv()
            }
        }
        // Preserve unrelated QQ flags and restore layout flags independently per system bar.
        window.decorView.systemUiVisibility = nextFlags

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                window.isStatusBarContrastEnforced = topMode == 0 && original.statusContrastEnforced
                window.isNavigationBarContrastEnforced = bottomMode == 0 && original.navigationContrastEnforced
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

    fun reset(context: Context) = InterfaceStateRuntime.disableAndRestore(context)

    fun show(context: Context) {
        TNTLiquidGlassRuntime.install(context)
        val cfg = ConfigManager.getDefaultConfig()
        var topMode = cfg.getIntOrDefault("tnt_interface_top_mode", 0).coerceIn(0, 2)
        var bottomMode = cfg.getIntOrDefault("tnt_interface_bottom_mode", 0).coerceIn(0, 2)
        var topColor = cfg.getIntOrDefault("tnt_interface_top_color", 0x182740)
        var bottomColor = cfg.getIntOrDefault("tnt_interface_bottom_color", 0x182740)
        var topAlpha = cfg.getIntOrDefault("tnt_interface_top_alpha", 86).coerceIn(0, 100)
        var bottomAlpha = cfg.getIntOrDefault("tnt_interface_bottom_alpha", 86).coerceIn(0, 100)
        val floatAlpha = cfg.getIntOrDefault("tnt_interface_float_alpha", 94).coerceIn(35, 100)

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
        fun modeRow(title: String, initial: Int, changed: (Int) -> Unit): View {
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
            return row.getChildAt(1)
        }
        fun alphaControl(title: String, initial: Int, min: Int, max: Int, onChanged: (Int) -> Unit) {
            heading("$title：$initial%")
            val label = root.getChildAt(root.childCount - 1) as TextView
            val seek = SeekBar(context).apply { this.max = max - min; progress = initial.coerceIn(min, max) - min }
            seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    label.text = "$title：${progress + min}%"
                    if (fromUser) onChanged(progress + min)
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
            root.addView(seek)
        }

        val customTop = modeRow("顶栏状态", topMode) { topMode = it }
        alphaControl("顶栏不透明度", topAlpha, 0, 100) { topAlpha = it; if (topMode != 1) customTop.performClick() }
        val customBottom = modeRow("底栏状态", bottomMode) { bottomMode = it }
        alphaControl("底栏不透明度", bottomAlpha, 0, 100) { bottomAlpha = it; if (bottomMode != 1) customBottom.performClick() }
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
                    setTextColor(if (Color.luminance(color or Color.BLACK) < .45f) Color.WHITE else Color.BLACK)
                    background = android.graphics.drawable.GradientDrawable().apply {
                        cornerRadius = dp(context, 8).toFloat()
                        setColor(Color.rgb(Color.red(color), Color.green(color), Color.blue(color)))
                    }
                    setPadding(dp(context, 5), dp(context, 8), dp(context, 5), dp(context, 8))
                    setOnClickListener {
                        selected(color)
                        for (i in 0 until row.childCount) (row.getChildAt(i) as TextView).text = colors[i].first
                        text = "✓ $name"
                    }
                }, LinearLayout.LayoutParams(0, -2, 1f).apply {
                    marginEnd = dp(context, 4)
                })
            }
            root.addView(row)
        }
        colorPicker("顶栏颜色") { topColor = it; customTop.performClick() }
        colorPicker("底栏颜色") { bottomColor = it; customBottom.performClick() }
        TextView(context).apply {
            text = "悬浮面板同步使用顶栏颜色；透明度可单独调整。"
            textSize = 11f
            setTextColor(TNTColors.textMuted)
            setPadding(0, dp(context, 7), 0, 0)
        }.also(root::addView)
        AlertDialog.Builder(context)
            .setTitle("顶栏与底栏")
            .setMessage("选择颜色或拖动滑块会自动启用该栏。完全透明会将内容延伸至系统栏后方。")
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
