package moe.ono.hooks.item.developer

import android.app.Activity
import android.animation.ValueAnimator
import android.app.AlertDialog
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.text.Spanned
import android.text.method.PasswordTransformationMethod
import android.text.style.URLSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.animation.TimeInterpolator
import android.webkit.WebView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks.item.chat.TNTMusicQuickPanel
import moe.ono.hooks.item.chat.TNTOfficialBotForwardPanel
import moe.ono.hooks.item.group.TNTGroupShortcutEditor
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.config.ConfigManager
import moe.ono.constants.Constants
import moe.ono.util.ContextUtils
import moe.ono.util.HostInfo
import moe.ono.util.Logger
import moe.ono.util.SyncUtils
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.WeakHashMap
import java.lang.ref.WeakReference
import kotlin.math.max
import kotlin.math.min

/**
 * TNT view hierarchy inspector, implemented on the ONO hook framework.
 *
 * The inspector reads the current visible View tree of the user's own QQ process.
 * With the local collection feature, it stores bounded visible TextView snippets (never EditText
 * or password fields) and small per-control preview thumbnails. It never captures the full screen,
 * changes click listeners, dispatches clicks, or transmits collected data to a server.
 */
@HookItem(
    path = "抓取区/控件探测器",
    description = "在 QQ 页面探测控件、图片、JSON 和链接；控件会以样式快照保存到本地收集库，可查看并将样式模板应用到其他控件。仅采集可见文本控件（排除输入框/密码框）与单控件预览，不上传数据。"
)
class QQViewInspector : BaseSwitchFunctionHookItem() {

    override fun configIsEnable(): Boolean {
        migrateLegacyInspectorSetting()
        return super.configIsEnable()
    }

    override fun targetProcess(): Int {
        return SyncUtils.PROC_MAIN or SyncUtils.PROC_TOOL or
            SyncUtils.PROC_MINI or SyncUtils.PROC_WXA_CONTAINER
    }

    override fun entry(classLoader: ClassLoader) {
        migrateLegacyInspectorSetting()
        val currentActivity = ContextUtils.getCurrentActivity()
        QQInspectorRuntime.install(currentActivity)
        QQInspectorLinks.install(classLoader)
        currentActivity?.let { activity ->
            if (QQInspectorRuntime.isEnabled()) {
                activity.window.decorView.post { QQInspectorRuntime.attach(activity) }
            }
        }
        Logger.i("TNT QQViewInspector installed")
    }
}

private fun migrateLegacyInspectorSetting() {
    runCatching {
        val config = ConfigManager.getDefaultConfig()
        val newKey = Constants.PrekXXX + "抓取区/控件探测器"
        if (!config.getBooleanOrFalse(newKey)) {
            val legacyKeys = listOf(
                "开发者选项/QQ界面控件探测器",
                "黑壳区/控件探测器",
                "抓取区/QQ界面控件探测器"
            ).map { Constants.PrekXXX + it }
            val enabledLegacyKey = legacyKeys.firstOrNull { config.getBooleanOrFalse(it) }
            if (enabledLegacyKey != null) {
                val editor = config.edit().putBoolean(newKey, true)
                legacyKeys.forEach { editor.putBoolean(it, false) }
                editor.apply()
            }
        }
    }.onFailure {
        Logger.w("TNT inspector setting migration failed: " + it.javaClass.simpleName)
    }
}

/** Black-shell floating panel appearance controls, exposed in QQ settings. */
@HookItem(
    path = "抓取区/悬浮窗外观",
    description = "设置悬浮工具面板透明度与背景颜色；面板标题栏可拖动，右下角可调整大小。"
)
class QQInspectorPanelAppearance : BaseClickableFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) = Unit
    override fun onClick(context: Context) = QQInspectorAppearanceDialog.show(context)
}

private object QQInspectorAppearanceDialog {
    private const val ALPHA_KEY = "tnt_qq_inspector_panel_alpha"
    private const val COLOR_KEY = "tnt_qq_inspector_panel_color"
    private val palette = listOf(
        "深空蓝" to 0x0B1023, "星云紫" to 0x17142F,
        "极光青" to 0x0B2638, "暗夜靛" to 0x111B3B
    )
    fun show(context: Context) {
        val cfg = ConfigManager.getDefaultConfig()
        val alpha = cfg.getIntOrDefault(ALPHA_KEY, 94).coerceIn(35, 100)
        var color = cfg.getIntOrDefault(COLOR_KEY, 0x0B1023)
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 20), dp(context, 12), dp(context, 20), dp(context, 8))
        }
        val label = TextView(context).apply { text = "透明度：$alpha%"; textSize = 14f }
        content.addView(label)
        val seek = android.widget.SeekBar(context).apply { max = 65; progress = alpha - 35 }
        content.addView(seek)
        content.addView(TextView(context).apply {
            text = "背景颜色"; textSize = 14f
            setPadding(0, dp(context, 10), 0, dp(context, 6))
        })
        palette.forEach { (name, value) ->
            content.addView(TextView(context).apply {
                text = "●  $name"; textSize = 14f
                setTextColor(0xFF000000.toInt() or value)
                setPadding(dp(context, 8), dp(context, 7), dp(context, 8), dp(context, 7))
                setOnClickListener { color = value; label.text = "透明度：${seek.progress + 35}% · 已选$name" }
            })
        }
        seek.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                label.text = "透明度：${progress + 35}%"
            }
            override fun onStartTrackingTouch(bar: android.widget.SeekBar?) = Unit
            override fun onStopTrackingTouch(bar: android.widget.SeekBar?) = Unit
        })
        AlertDialog.Builder(context).setTitle("✦ 星空面板 · 外观设置")
            .setMessage("拖动面板标题栏可移动位置，拖动面板底部的调整区域可改变大小。")
            .setView(content)
            .setPositiveButton("保存") { _, _ ->
                cfg.edit().putInt(ALPHA_KEY, seek.progress + 35).putInt(COLOR_KEY, color).apply()
                Toast.makeText(context, "设置已保存，重新打开悬浮面板后生效", Toast.LENGTH_SHORT).show()
            }.setNegativeButton("取消", null).showInspectorStyled(context)
    }
}

/**
 * A one-shot history viewer. Link capture is activated with 抓取区控件探测器.
 */
@HookItem(
    path = "抓取区/链接记录",
    description = "按图片直链、卡片 JSON、跳转链接分类查看；相同内容合并并可展开捕获时间与上级页面。"
)
class QQInspectorLinkHistory : BaseClickableFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) = Unit

    override fun onClick(context: Context) {
        QQInspectorLinkHistoryDialog.show(context)
    }
}

/** The same grouped history UI is available from both the floating inspector and module settings. */
private object QQInspectorLinkHistoryDialog {
    fun show(context: Context) {
        val rows = QQInspectorLinks.readAll()
        val categories = listOf("图片直链", "卡片 JSON", "跳转链接")
        val labels = categories.map { category ->
            val count = rows.count { categoryOf(it.optString("kind")) == category }
            "$category（$count 条记录）"
        }.toMutableList()
        labels.add("导出全部记录为 JSON")
        labels.add("清空全部记录（${rows.size}）")
        AlertDialog.Builder(context)
            .setTitle("抓取区 · 链接记录")
            .setItems(labels.toTypedArray()) { _, which ->
                when (which) {
                    0, 1, 2 -> showGroups(context, rows.filter { categoryOf(it.optString("kind")) == categories[which] }, categories[which])
                    3 -> copyText(context, "QQ链接记录", QQInspectorLinks.exportJson())
                    4 -> AlertDialog.Builder(context).setTitle("清空全部链接记录？")
                        .setMessage("只清除 TNT 本机记录，不会删除 QQ 聊天内容。")
                        .setPositiveButton("清空") { _, _ ->
                            QQInspectorLinks.clear()
                            Toast.makeText(context, "本地链接记录已清空", Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton("取消", null).showInspectorStyled(context)
                }
            }
            .setNegativeButton("关闭", null)
            .showInspectorStyled(context)
    }

    private fun categoryOf(kind: String): String = when {
        QQInspectorLinks.isImageKind(kind) -> "图片直链"
        QQInspectorLinks.isCardJsonKind(kind) -> "卡片 JSON"
        else -> "跳转链接"
    }

    private fun showGroups(context: Context, rows: List<JSONObject>, category: String) {
        if (rows.isEmpty()) {
            Toast.makeText(context, "该分类暂无记录", Toast.LENGTH_SHORT).show()
            return
        }
        val groups = rows.groupBy { it.optString("url") }.filterKeys { it.isNotBlank() }
            .entries.sortedByDescending { it.value.maxOfOrNull { row -> row.optLong("time") } ?: 0L }
        val formatter = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
        val labels = groups.map { (url, events) ->
            val latest = events.maxByOrNull { it.optLong("time") }
            val shown = latest?.optString("display", url).orEmpty().replace('\n', ' ')
            "${events.size} 次捕获 · ${shown.take(76)}\n最近：${formatter.format(Date(latest?.optLong("time") ?: 0L))}"
        }.toTypedArray()
        AlertDialog.Builder(context)
            .setTitle("$category · ${groups.size} 个不同内容")
            .setItems(labels) { _, which -> groups.getOrNull(which)?.let { showEvents(context, category, it.key, it.value) } }
            .setPositiveButton("导出本分类") { _, _ ->
                copyText(context, category, JSONArray().apply { rows.forEach { put(JSONObject(it.toString())) } }.toString(2))
            }
            .setNegativeButton("返回") { _, _ -> show(context) }
            .showInspectorStyled(context)
    }

    private fun showEvents(context: Context, category: String, url: String, events: List<JSONObject>) {
        val sorted = events.sortedByDescending { it.optLong("time") }
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        val labels = sorted.map { row ->
            val parent = row.optString("parentUrl")
            "${formatter.format(Date(row.optLong("time")))}\n来源：${row.optString("source").take(64)}" +
                if (parent.isNotBlank()) "\n上级：${QQInspectorLinks.mask(parent).take(74)}" else ""
        }.toTypedArray()
        AlertDialog.Builder(context)
            .setTitle("$category · ${sorted.size} 次捕获")
            .setItems(labels) { _, which -> sorted.getOrNull(which)?.let { showEventDetail(context, category, url, it) } }
            .setPositiveButton("复制链接") { _, _ -> copyText(context, category, url) }
            .setNegativeButton("返回") { _, _ -> showGroups(context, QQInspectorLinks.readAll().filter { categoryOf(it.optString("kind")) == category }, category) }
            .showInspectorStyled(context)
    }

    private fun showEventDetail(context: Context, category: String, url: String, row: JSONObject) {
        val parent = row.optString("parentUrl")
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        val detail = "时间：${formatter.format(Date(row.optLong("time")))}\n来源：${row.optString("source")}\n\n" +
            "链接：\n${row.optString("display", url)}" +
            if (parent.isNotBlank()) "\n\n上级页面：\n${QQInspectorLinks.mask(parent)}" else "\n\n未捕获到上级页面链接"
        val builder = AlertDialog.Builder(context).setTitle("捕获详情").setMessage(detail)
            .setPositiveButton("复制完整内容") { _, _ -> copyText(context, category, url) }
            .setNegativeButton("跳转") { _, _ -> launch(context, url, !QQInspectorLinks.isImageKind(row.optString("kind"))) }
        if (parent.isNotBlank()) builder.setNeutralButton("查看上级链接") { _, _ -> showParent(context, parent) }
        builder.showInspectorStyled(context)
    }

    private fun showParent(context: Context, parent: String) {
        AlertDialog.Builder(context).setTitle("上级页面链接")
            .setMessage(QQInspectorLinks.mask(parent) + "\n\n这是捕获该跳转时所在的来源页面。")
            .setPositiveButton("复制") { _, _ -> copyText(context, "上级页面链接", parent) }
            .setNeutralButton("优先在 QQ 中打开") { _, _ -> launch(context, parent, true) }
            .setNegativeButton("关闭", null).showInspectorStyled(context)
    }

    private fun launch(context: Context, url: String, preferQQ: Boolean) {
        val result = QQInspectorNavigation.open(context, url, preferQQBrowser = preferQQ)
        Toast.makeText(
            context,
            result.message,
            if (result.opened) Toast.LENGTH_SHORT else Toast.LENGTH_LONG
        ).show()
    }
}

private fun AlertDialog.Builder.showInspectorStyled(
    context: Context,
    maxHeightFraction: Float = .84f
): AlertDialog {
    val dialog = create()
    dialog.show()
    dialog.window?.let { window ->
        runCatching { window.decorView.tag = "tnt.dialog.root" }
        val metrics = context.resources.displayMetrics
        val width = (metrics.widthPixels * .94f).toInt().coerceAtMost(dp(context, 500))
        val maxHeight = (metrics.heightPixels * maxHeightFraction).toInt()
            .coerceAtLeast(dp(context, 260))
        window.setBackgroundDrawable(GradientDrawable().apply {
            cornerRadius = dp(context, 20).toFloat()
            setColor(TNTColors.paper)
            setStroke(dp(context, 1), TNTColors.paperLine)
        })
        window.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        dialog.findViewById<TextView>(context.resources.getIdentifier("alertTitle", "id", "android"))?.setTextColor(TNTColors.ink)
        dialog.findViewById<TextView>(android.R.id.message)?.setTextColor(TNTColors.textSecondary)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(TNTColors.accent)
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(TNTColors.textMuted)
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(TNTColors.accentWarm)
        dialog.listView?.let { list ->
            list.divider = android.graphics.drawable.ColorDrawable(TNTColors.paperLine)
            list.dividerHeight = dp(context, 1)
            list.setBackgroundColor(TNTColors.paperBright)
            for (i in 0 until list.childCount) {
                (list.getChildAt(i) as? TextView)?.setTextColor(TNTColors.ink)
            }
        }
        window.decorView.post {
            if (window.decorView.height > maxHeight) {
                window.setLayout(width, maxHeight)
            }
            enforceTNTDialogContrast(dialog)
            enforceReadableContent(dialog.window?.decorView)
        }
    }
    return dialog
}

private fun copyText(context: Context, label: String, value: String) {
    runCatching {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, value))
        Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
    }.onFailure {
        Toast.makeText(context, "复制失败", Toast.LENGTH_SHORT).show()
    }
}

private object QQInspectorRuntime {
    @Volatile private var installed = false
    private const val BUTTON_TAG = "tnt.qq.inspector.entry"
    private const val PANEL_OPEN_KEY = "tnt_qq_inspector_panel_open_v1"
    @Volatile private var lastActivity = java.lang.ref.WeakReference<Activity>(null)
    private val appliedRoots = WeakHashMap<Activity, WeakReference<ViewGroup>>()

    fun install(fallbackActivity: Activity? = null) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            val app = runCatching { HostInfo.getApplication() }.getOrNull()
                ?: fallbackActivity?.application
                ?: runCatching { ContextUtils.getCurrentActivity()?.application }.getOrNull()
                ?: return
            try {
                app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                    override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
                    override fun onActivityStarted(activity: Activity) = Unit
                    override fun onActivityResumed(activity: Activity) {
                        // Apply saved bar values on resume; defer tree work until the content root changes.
                        // Full URL extraction is deliberately user-triggered by the page scanner.
                        activity.window.decorView.post {
                            runCatching {
                                if (isEnabled()) {
                                    val root = activity.findViewById<ViewGroup>(android.R.id.content)
                                    val shouldApplyRules = synchronized(appliedRoots) {
                                        val previous = appliedRoots[activity]?.get()
                                        if (root != null && previous !== root) {
                                            appliedRoots[activity] = WeakReference(root)
                                            true
                                        } else false
                                    }
                                    if (shouldApplyRules) {
                                        InspectorControlState.applyPersistent(activity)
                                        QQInspectorPersistentControls.apply(activity)
                                    }
                                    attach(activity)
                                } else {
                                    setPanelOpen(false)
                                    detach(activity)
                                }
                            }.onFailure {
                                Logger.e("TNT inspector Activity resume failed", it)
                            }
                        }
                    }
                    override fun onActivityPaused(activity: Activity) = Unit
                    override fun onActivityStopped(activity: Activity) = Unit
                    override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
                    override fun onActivityDestroyed(activity: Activity) {
                        removeOverlayOnly(activity)
                        synchronized(appliedRoots) { appliedRoots.remove(activity) }
                        if (lastActivity.get() === activity) lastActivity.clear()
                    }
                })
                installed = true
            } catch (error: Throwable) {
                Logger.e("TNT inspector lifecycle registration failed", error)
            }
        }
    }

    fun isEnabled(): Boolean = runCatching {
        ConfigManager.getDefaultConfig().getBooleanOrFalse(Constants.PrekXXX + "抓取区/控件探测器")
    }.getOrDefault(false)

    fun isPanelOpen(): Boolean = runCatching {
        ConfigManager.getDefaultConfig().getBooleanOrFalse(PANEL_OPEN_KEY)
    }.getOrDefault(false)

    fun setPanelOpen(open: Boolean) {
        runCatching {
            ConfigManager.getDefaultConfig().edit().putBoolean(PANEL_OPEN_KEY, open).apply()
        }.onFailure { Logger.w("TNT inspector panel state save failed: " + it.javaClass.simpleName) }
    }

    private fun removeOverlayOnly(activity: Activity) {
        runCatching {
            val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
            for (index in content.childCount - 1 downTo 0) {
                if (content.getChildAt(index) is InspectorOverlay) content.removeViewAt(index)
            }
        }
    }

    fun detach(activity: Activity) {
        // Keep user-applied changes when the probe is closed or disabled.
        removeOverlayOnly(activity)
        val content = runCatching { activity.findViewById<ViewGroup>(android.R.id.content) }.getOrNull() ?: return
        for (index in content.childCount - 1 downTo 0) {
            if (content.getChildAt(index).tag == BUTTON_TAG) content.removeViewAt(index)
        }
        if (lastActivity.get() === activity) lastActivity.clear()
    }

    fun attach(activity: Activity) {
        install(activity)
        if (!isEnabled() || activity.isFinishing || activity.isDestroyed) return
        val pkg = runCatching { activity.applicationContext.packageName }.getOrDefault(activity.packageName)
        if (pkg != "com.tencent.mobileqq" && pkg != "com.tencent.tim") return
        if (activity.javaClass.name.startsWith("moe.ono.")) return

        val previous = lastActivity.get()
        if (previous != null && previous !== activity && !previous.isDestroyed) {
            removeOverlayOnly(previous)
            val oldRoot = runCatching { previous.findViewById<ViewGroup>(android.R.id.content) }.getOrNull()
            oldRoot?.let { root ->
                for (index in root.childCount - 1 downTo 0) {
                    if (root.getChildAt(index).tag == BUTTON_TAG) root.removeViewAt(index)
                }
            }
        }
        lastActivity = java.lang.ref.WeakReference(activity)

        val content = activity.findViewById<ViewGroup>(android.R.id.content)
            ?: (activity.window.decorView as? ViewGroup)?.findViewById(android.R.id.content)
            ?: return
        if (!content.isAttachedToWindow) {
            val attachListener = object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(view: View) {
                    view.removeOnAttachStateChangeListener(this)
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        view.post { attach(activity) }
                    }
                }
                override fun onViewDetachedFromWindow(view: View) = Unit
            }
            content.addOnAttachStateChangeListener(attachListener)
            return
        }
        val existingOverlay = (0 until content.childCount).any { content.getChildAt(it) is InspectorOverlay }
        val existingButton = content.findViewWithTag<View>(BUTTON_TAG)

        if (isPanelOpen()) {
            if (existingButton != null) content.removeView(existingButton)
            if (!existingOverlay) InspectorOverlay.open(activity)
            return
        }
        if (existingOverlay) removeOverlayOnly(activity)
        if (existingButton != null) return

        val button = InspectorEntryView(activity) {
            InspectorOverlay.open(activity)
        }.apply {
            tag = BUTTON_TAG
            contentDescription = "TNT 控件探测器，按住可拖动，点击打开"
            elevation = dp(activity, 12).toFloat()
            isClickable = true
            isFocusable = true
        }
        val size = dp(activity, 54)
        val lp = FrameLayout.LayoutParams(size, size, Gravity.END or Gravity.CENTER_VERTICAL).apply {
            marginEnd = dp(activity, 10)
        }
        content.addView(button, lp)
    }
}


internal data class InspectorNode(
    val view: View,
    val className: String,
    val resourceId: String,
    val bounds: Rect,
    val width: Int,
    val height: Int,
    val area: Long,
    val depth: Int,
    val clickable: Boolean,
    val longClickable: Boolean,
    val focusable: Boolean,
    val enabled: Boolean,
    val alpha: Float,
    val childCount: Int,
    val directLinks: List<String>,
    val imageLinks: List<String>,
    val cardJsons: List<String>,
    val links: List<String>
)

private fun normalizeImageUrl(raw: String): String? = runCatching {
    val uri = Uri.parse(raw.trim().take(4096))
    val scheme = uri.scheme?.lowercase(Locale.ROOT)
    val host = uri.host?.lowercase(Locale.ROOT)
    if (scheme !in setOf("http", "https") || host.isNullOrBlank() || uri.userInfo != null) return null
    if (host == "localhost" || host.endsWith(".local")) return null
    uri.buildUpon().fragment(null).build().toString().take(4096)
}.getOrNull()

private fun inspectUrlModel(value: Any?, source: String, accept: (Any?, String) -> Unit) {
    if (value == null || value is String || value is Uri || value is Number || value is Boolean) return
    InspectorReflectionCache.methods(value.javaClass, "(uri|url|source|path|origin|image)")
        .take(16).forEach { method -> runCatching { accept(method.invoke(value), "$source.${method.name}") } }
    InspectorReflectionCache.fields(value.javaClass, "(uri|url|source|path|origin|image)").take(32).forEach { field ->
        runCatching { field.isAccessible = true; accept(field.get(value), "$source.${field.name}") }
    }
}

/**
 * Cache reflection metadata by runtime class and query. The inspector can visit hundreds of
 * views per scan; repeatedly enumerating declaredFields/methods and compiling Regex objects
 * for every view was a major avoidable source of main-thread work.
 */
private object InspectorReflectionCache {
    private val lock = Any()
    private val patterns = HashMap<String, Regex>()
    private val fieldCache = WeakHashMap<Class<*>, MutableMap<String, List<java.lang.reflect.Field>>>()
    private val methodCache = WeakHashMap<Class<*>, MutableMap<String, List<java.lang.reflect.Method>>>()

    fun matches(value: String, expression: String): Boolean {
        val pattern = synchronized(lock) {
            patterns.getOrPut(expression) { Regex(expression, RegexOption.IGNORE_CASE) }
        }
        return pattern.containsMatchIn(value)
    }

    fun fields(type: Class<*>, expression: String): List<java.lang.reflect.Field> = synchronized(lock) {
        fieldCache.getOrPut(type) { HashMap() }.getOrPut(expression) {
            val pattern = patterns.getOrPut(expression) { Regex(expression, RegexOption.IGNORE_CASE) }
            type.declaredFields.filter { pattern.containsMatchIn(it.name) }
        }
    }

    fun methods(type: Class<*>, expression: String): List<java.lang.reflect.Method> = synchronized(lock) {
        methodCache.getOrPut(type) { HashMap() }.getOrPut(expression) {
            val pattern = patterns.getOrPut(expression) { Regex(expression, RegexOption.IGNORE_CASE) }
            type.methods.filter { it.parameterTypes.isEmpty() && pattern.containsMatchIn(it.name) }
        }
    }
}

private object InspectorTree {
    private const val MAX_NODES = 3200
    private const val MAX_VISITED = 20000
    private const val MAX_DEPTH = 64
    private const val MAX_WINDOWS = 6
    private const val OUR_DIALOG_TAG = "tnt.dialog.root"

    private fun isAncestor(candidate: View, node: View): Boolean {
        var current: Any? = node
        var guard = 0
        while (current is View && guard++ < 96) {
            if (current === candidate) return true
            current = runCatching { current.parent }.getOrNull()
        }
        return false
    }

    /**
     * Collects every window root owned by the current QQ process, not just the Activity content
     * tree. PopupWindow, Dialog, PopupMenu and floating panels live in their own window and are
     * invisible to `findViewById(android.R.id.content)`, which is why some controls could not be
     * captured before. TNT's own dialogs are skipped via OUR_DIALOG_TAG.
     */
    private fun windowRoots(activity: Activity): List<View> {
        val content = runCatching { activity.findViewById<View>(android.R.id.content) }.getOrNull()
        val roots = ArrayList<View>()
        runCatching {
            val wmg = Class.forName("android.view.WindowManagerGlobal")
            val instance = wmg.getMethod("getInstance").invoke(null)
            val field = wmg.getDeclaredField("mViews").apply { isAccessible = true }
            val views = field.get(instance) as? List<*> ?: return@runCatching
            val pkg = activity.packageName
            for (item in views) {
                val root = item as? View ?: continue
                if (root.tag == OUR_DIALOG_TAG) continue
                val rootPkg = runCatching { root.context.packageName }.getOrNull()
                val owned = rootPkg == pkg || (content != null && isAncestor(root, content))
                if (owned) roots.add(root)
            }
        }
        if (content != null && roots.none { it === content || isAncestor(it, content) }) roots.add(content)
        if (roots.isEmpty() && content != null) roots.add(content)
        val unique = ArrayList<View>()
        for (index in roots.indices) {
            val view = roots[index]
            if (unique.any { it === view }) continue
            val covered = roots.indices.any { other -> other != index && isAncestor(roots[other], view) }
            if (!covered) unique.add(view)
        }
        return unique.take(MAX_WINDOWS)
    }

    private fun isPriorityNode(view: View): Boolean {
        if (view is TextView || view is ImageView || view is EditText) return true
        if (view.isClickable || view.isFocusable || view.isLongClickable) return true
        val name = view.javaClass.name
        return name.contains("Edit", true) || name.contains("Text", true) || name.contains("Button", true)
    }

    fun collect(activity: Activity): List<InspectorNode> {
        val roots = runCatching { windowRoots(activity) }.getOrDefault(emptyList())
        if (roots.isEmpty()) return emptyList()
        val result = ArrayList<InspectorNode>()
        val priorityNodes = ArrayList<InspectorNode>()
        val ordinaryNodes = ArrayList<InspectorNode>()
        val historyEntries = ArrayList<QQInspectorLinks.LinkEntry>(96)
        // The current Activity URL and intent data are captured separately by the
        // scan report. Do not re-walk the whole tree here; collect only per-control data.
        val pageUrl = QQInspectorLinks.currentPageUrl(activity)
        var visitedCount = 0

        fun visit(view: View, depth: Int) {
            if (visitedCount >= MAX_VISITED || depth > MAX_DEPTH) return
            visitedCount++
            if (view is InspectorOverlay || view.tag == "tnt.qq.inspector.entry") return
            // GONE subtrees and detached views cannot be edited anyway. INVISIBLE/covered views are
            // kept on purpose: hidden controls (collapsed panels, zero-alpha animations, ancestor
            // INVISIBLE) were previously dropped by the isShown check and could never be captured.
            if (!view.isAttachedToWindow || view.visibility == View.GONE || view.alpha <= 0.03f) return

            val visibleRect = Rect()
            val isVisible = view.getGlobalVisibleRect(visibleRect)
            val rect = if (isVisible && visibleRect.width() > 1 && visibleRect.height() > 1) {
                visibleRect
            } else {
                val location = IntArray(2)
                view.getLocationOnScreen(location)
                Rect(location[0], location[1], location[0] + view.width, location[1] + view.height)
            }

            if (rect.width() > 1 && rect.height() > 1) {
                val resourceId = if (view.id != View.NO_ID) {
                    runCatching { view.resources.getResourceName(view.id) }
                        .getOrDefault("0x${view.id.toString(16)}")
                } else {
                    "NO_ID"
                }
                val childCount = (view as? ViewGroup)?.childCount ?: 0
                // QQ contains custom Views whose metadata getters can throw or be
                // unavailable across host versions. Isolate each extractor so one
                // unusual control cannot suppress the complete scan result.
                val directLinks = runCatching { collectLinks(view) }.getOrDefault(emptyList())
                val imageLinks = runCatching { collectImageLinks(view) }.getOrDefault(emptyList())
                val cardJsons = runCatching { collectCardJson(view) }.getOrDefault(emptyList())
                val cardLinks = cardJsons.flatMap { QQInspectorLinks.extractUrls(it) }
                val source = "${view.javaClass.name}/$resourceId"
                directLinks.forEach { link ->
                    historyEntries.add(QQInspectorLinks.LinkEntry("VIEW_LINK", link, source, parentUrl = pageUrl))
                }
                if (imageLinks.isNotEmpty()) {
                    val location = "坐标：${rect.left},${rect.top} · 尺寸：${rect.width()}×${rect.height()} · ${view.javaClass.simpleName}"
                    imageLinks.forEach { imageUrl ->
                        historyEntries.add(
                            QQInspectorLinks.LinkEntry(
                                "IMAGE_VIEW", imageUrl, source, full = true, parentUrl = pageUrl,
                                location = location, previewView = view
                            )
                        )
                    }
                }
                cardJsons.forEach { card ->
                    historyEntries.add(QQInspectorLinks.LinkEntry("CARD_JSON_VIEW", card, source, full = true, parentUrl = pageUrl))
                }
                val node = InspectorNode(
                    view = view,
                    className = view.javaClass.name,
                    resourceId = resourceId,
                    bounds = rect,
                    width = rect.width(),
                    height = rect.height(),
                    area = rect.width().toLong() * rect.height().toLong(),
                    depth = depth,
                    clickable = view.isClickable,
                    longClickable = view.isLongClickable,
                    focusable = view.isFocusable,
                    enabled = view.isEnabled,
                    alpha = view.alpha,
                    childCount = childCount,
                    directLinks = directLinks,
                    imageLinks = imageLinks,
                    cardJsons = cardJsons,
                    links = (directLinks + imageLinks + cardLinks).distinct()
                )
                // Text / edit / clickable / image controls are kept first so deep container
                // hierarchies can no longer crowd real controls out when the list is capped.
                if (isPriorityNode(view)) priorityNodes.add(node) else ordinaryNodes.add(node)
            }

            if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    visit(view.getChildAt(index), depth + 1)
                    if (visitedCount >= MAX_VISITED) break
                }
            }
        }

        roots.forEach { visit(it, 0) }
        QQInspectorLinks.addBatch(historyEntries)
        for (node in priorityNodes) {
            if (result.size >= MAX_NODES) break
            result.add(node)
        }
        for (node in ordinaryNodes) {
            if (result.size >= MAX_NODES) break
            result.add(node)
        }
        // Screenshot behavior: smallest controls appear first.
        return result.sortedWith(compareBy<InspectorNode> { it.area }.thenByDescending { it.depth })
    }

    /**
     * Best-effort extraction of image source URLs exposed by QQ's visible image views.
     * This reads only view metadata (tag/contentDescription and URL-like fields); it does
     * not read message databases, network traffic, cookies, request headers or image bytes.
     */
    private fun collectImageLinks(view: View): List<String> {
        val className = view.javaClass.name
        val description = view.contentDescription?.toString().orEmpty()
        var type: Class<*>? = view.javaClass
        var imageMetadata = false
        var hierarchyDepth = 0
        while (type != null && type != View::class.java && hierarchyDepth++ < 4) {
            if (InspectorReflectionCache.fields(type, "(image|img|pic|photo|cover|avatar|thumbnail|thumb|poster|origin)").isNotEmpty() ||
                InspectorReflectionCache.methods(type, "(image|img|pic|photo|cover|avatar|thumbnail|thumb|poster|origin)").isNotEmpty()
            ) imageMetadata = true
            type = type.superclass
        }
        val imageLike = view is ImageView ||
            InspectorReflectionCache.matches(className, "(image|picture|photo|avatar|thumbnail|thumb|poster|picview)") ||
            imageMetadata ||
            InspectorReflectionCache.matches(description, "(image|picture|photo|avatar|thumbnail)")
        if (!imageLike) return emptyList()

        val found = LinkedHashSet<String>()
        fun accept(value: Any?, source: String) {
            val raw = when (value) {
                is String -> value
                is Uri -> value.toString()
                else -> return
            }
            val candidate = raw.trim()
            if (candidate.length !in 8..4096) return
            val safe = normalizeImageUrl(candidate) ?: return
            val uri = runCatching { Uri.parse(safe) }.getOrNull() ?: return
            val host = uri.host.orEmpty().lowercase(Locale.ROOT)
            val path = uri.path.orEmpty().lowercase(Locale.ROOT)
            val hasImageExtension = Regex(".*\\.(png|jpe?g|gif|webp|bmp|heic|avif|svg)(?:$|/).*")
                .containsMatchIn(path)
            val knownImageHost = host.contains("qpic") || host.contains("qlogo") ||
                host.contains("gtimg") || host.contains("qcloud") || host.contains("tencent")
            val imageNamedSource = Regex("(image|img|pic|photo|avatar|cover|thumb|origin|poster|src)", RegexOption.IGNORE_CASE)
                .containsMatchIn(source)
            if ((hasImageExtension || knownImageHost || imageNamedSource) && found.size < 32) found.add(safe)
        }

        accept(view.contentDescription?.toString(), "image contentDescription")
        accept(view.tag, "image tag")
        inspectUrlModel(view.tag, "image.tag", ::accept)

        if (view is ImageView) {
            val drawable = view.drawable
            if (drawable != null) {
                inspectUrlModel(drawable, "image.drawable", ::accept)
                var drawableType: Class<*>? = drawable.javaClass
                var depth = 0
                while (drawableType != null && drawableType != Any::class.java && depth++ < 4) {
                    InspectorReflectionCache.fields(drawableType, "(uri|url|source|path|image|img|pic|photo|origin)").take(32).forEach { field ->
                        runCatching { field.isAccessible = true; accept(field.get(drawable), "drawable." + field.name) }
                    }
                    drawableType = drawableType.superclass
                }
            }
        }

        type = view.javaClass
        hierarchyDepth = 0
        while (type != null && type != View::class.java && hierarchyDepth++ < 5) {
            InspectorReflectionCache.fields(type, "(url|uri|image|img|pic|photo|cover|avatar|origin|source|thumb|poster|path|model|data)")
                .take(72).forEach { field ->
                    runCatching {
                        field.isAccessible = true
                        val value = field.get(view)
                        accept(value, field.name)
                        if (value != null && value !is String && value !is Number && value !is Boolean) {
                            inspectUrlModel(value, field.name, ::accept)
                        }
                    }
                }
            InspectorReflectionCache.methods(type, "(get.*(url|uri|image|img|pic|photo|cover|avatar|origin|source|thumb|poster|path))")
                .take(24).forEach { method ->
                    runCatching { accept(method.invoke(view), method.name) }
                }
            type = type.superclass
        }
        return found.toList()
    }


    private fun collectCardJson(view: View): List<String> {
        val className = view.javaClass.name
        val cardLike = InspectorReflectionCache.matches(className, "(ark|card|struct|json|share|richmsg|arkview)")
        val fieldPattern = "(ark|card|json|payload|extra|meta|struct|share|element|message|msg|content|data|rich|bundle|info)"
        val hasPayloadFields = runCatching { InspectorReflectionCache.fields(view.javaClass, fieldPattern).isNotEmpty() }.getOrDefault(false)
        val inspectPayloadGetters = cardLike || hasPayloadFields || view.tag != null || view.contentDescription != null
        val found = LinkedHashSet<String>()

        fun accept(value: Any?, source: String) {
            val raw = when (value) {
                is String -> value
                is JSONObject, is JSONArray -> value.toString()
                else -> return
            }.trim()
            if (raw.length !in 8..64_000 || found.size >= 10) return
            val parsed = runCatching {
                val unwrapped = if (raw.startsWith("\"") && raw.endsWith("\"")) {
                    org.json.JSONTokener(raw).nextValue()?.toString() ?: raw
                } else raw
                when {
                    unwrapped.startsWith("{") -> JSONObject(unwrapped).toString(2)
                    unwrapped.startsWith("[") -> JSONArray(unwrapped).toString(2)
                    else -> null
                }
            }.getOrNull() ?: return

            val looksProtocol = InspectorReflectionCache.matches(
                parsed,
                "(ark|appid|meta|prompt|view|config|jumpUrl|jump_url|qqdocurl|schema|share|struct|appurl)"
            )
            val looksCard = InspectorReflectionCache.matches(parsed, "(title|name)") &&
                InspectorReflectionCache.matches(parsed, "(url|jump|image|img|preview)") &&
                InspectorReflectionCache.matches(parsed, "(desc|description|meta|app|news|card|share)")
            val payloadSource = InspectorReflectionCache.matches(source, "(json|payload|extra|meta|struct|card|ark|share|data|content|msg|message)")
            if (cardLike || looksProtocol || looksCard || payloadSource || source == "visibleText") {
                found.add(parsed.take(64_000))
            }
        }

        if (view is TextView && view !is EditText) {
            runCatching { view.text?.toString() }.getOrNull()?.let { accept(it, "visibleText") }
        }
        accept(view.tag, "tag")
        accept(view.contentDescription, "contentDescription")

        var type: Class<*>? = view.javaClass
        var depth = 0
        while (type != null && type != View::class.java && depth++ < 5) {
            InspectorReflectionCache.fields(type, fieldPattern).take(64).forEach { field ->
                runCatching {
                    field.isAccessible = true
                    val value = field.get(view)
                    accept(value, field.name)
                    if (value != null && value !is String && value !is Number && value !is Boolean) {
                        InspectorReflectionCache.fields(value.javaClass, fieldPattern).take(32).forEach { nested ->
                            runCatching { nested.isAccessible = true; accept(nested.get(value), field.name + "." + nested.name) }
                        }
                        InspectorReflectionCache.methods(value.javaClass, "(get.*(json|payload|extra|meta|struct|card|ark|data|content))")
                            .take(12).forEach { getter -> runCatching { accept(getter.invoke(value), field.name + "." + getter.name) } }
                    }
                }
            }
            if (inspectPayloadGetters) {
                InspectorReflectionCache.methods(type, "(get.*(json|payload|extra|meta|struct|card|ark|data|content|element|share))")
                    .take(10).forEach { getter ->
                        runCatching { accept(getter.invoke(view), getter.name) }
                    }
            }
            type = type.superclass
        }
        return found.toList()
    }

    private fun collectLinks(view: View): List<String> {
        val found = LinkedHashSet<String>()
        if (view is TextView && view !is EditText) {
            val value = view.text
            if (value is Spanned) {
                value.getSpans(0, value.length, URLSpan::class.java).forEach { span ->
                    QQInspectorLinks.sanitize(span.url)?.let(found::add)
                }
            }
            val plain = runCatching { value?.toString() }.getOrNull()
            if (!plain.isNullOrBlank()) QQInspectorLinks.extractUrls(plain).take(24)
                .forEach { QQInspectorLinks.sanitize(it)?.let(found::add) }
        }

        val className = view.javaClass.name
        val webViewLike = view is WebView ||
            className.contains("webview", ignoreCase = true) ||
            className.contains("x5", ignoreCase = true)
        if (webViewLike) {
            listOf("getUrl", "getOriginalUrl", "getCurrentUrl", "getWebUrl").forEach { methodName ->
                val raw = runCatching {
                    view.javaClass.methods.firstOrNull { it.name == methodName && it.parameterTypes.isEmpty() }
                        ?.invoke(view)?.toString()
                }.getOrNull()
                if (!raw.isNullOrBlank()) QQInspectorLinks.sanitize(raw)?.let(found::add)
            }
        }

        fun acceptModelLink(value: Any?, source: String) {
            when (value) {
                is String -> {
                    val raw = value.trim()
                    QQInspectorLinks.sanitize(raw)?.let(found::add)
                    QQInspectorLinks.extractUrls(raw).forEach { QQInspectorLinks.sanitize(it)?.let(found::add) }
                }
                is Uri -> QQInspectorLinks.sanitize(value.toString())?.let(found::add)
                is JSONObject, is JSONArray -> QQInspectorLinks.extractUrls(value.toString())
                    .forEach { QQInspectorLinks.sanitize(it)?.let(found::add) }
            }
        }
        acceptModelLink(view.contentDescription, "contentDescription")
        acceptModelLink(view.tag, "tag")

        val linkPattern = "(url|uri|link|scheme|jump|target|redirect|deeplink|deep_link|href|route)"
        val inspectGetters = view.isClickable || view.isLongClickable || view.tag != null ||
            view.contentDescription != null ||
            InspectorReflectionCache.matches(className, "(web|link|card|share|ark|jump|scheme)")
        var type: Class<*>? = view.javaClass
        var depth = 0
        while (type != null && type != View::class.java && depth++ < 5) {
            InspectorReflectionCache.fields(type, linkPattern).take(48).forEach { field ->
                runCatching {
                    field.isAccessible = true
                    val value = field.get(view)
                    acceptModelLink(value, field.name)
                    if (value != null && value !is String && value !is Number && value !is Boolean) {
                        InspectorReflectionCache.fields(value.javaClass, linkPattern).take(24).forEach { nested ->
                            runCatching { nested.isAccessible = true; acceptModelLink(nested.get(value), field.name + "." + nested.name) }
                        }
                        InspectorReflectionCache.methods(value.javaClass, "(get.*(url|uri|link|scheme|jump|target|href))")
                            .take(12).forEach { getter -> runCatching { acceptModelLink(getter.invoke(value), field.name + "." + getter.name) } }
                    }
                }
            }
            if (inspectGetters) {
                InspectorReflectionCache.methods(type, "(get.*(url|uri|link|scheme|jump|target|href|deeplink))")
                    .take(12).forEach { getter ->
                        runCatching { acceptModelLink(getter.invoke(view), getter.name) }
                    }
            }
            type = type.superclass
        }
        return found.toList()
    }


}

/**
 * Reversible UI controls. Changes remain in place when the probe closes or is disabled;
 * the explicit restore action is the only normal way to undo them.
 */
private object InspectorControlState {
    private data class SavedState(
        val visibility: Int,
        val enabled: Boolean,
        val clickable: Boolean,
        val longClickable: Boolean,
        val parent: ViewGroup?,
        val index: Int,
        val layoutParams: ViewGroup.LayoutParams?
    )

    private val saved = WeakHashMap<View, SavedState>()
    private const val RULES_KEY = "tnt_qq_inspector_control_rules_v1"

    private fun remember(view: View) {
        if (!saved.containsKey(view)) {
            saved[view] = SavedState(
                visibility = view.visibility,
                enabled = view.isEnabled,
                clickable = view.isClickable,
                longClickable = view.isLongClickable,
                parent = view.parent as? ViewGroup,
                index = (view.parent as? ViewGroup)?.indexOfChild(view) ?: -1,
                layoutParams = view.layoutParams
            )
        }
    }

    private fun resourceName(view: View): String = if (view.id != View.NO_ID) {
        runCatching { view.resources.getResourceName(view.id) }.getOrDefault("0x${view.id.toString(16)}")
    } else "NO_ID"

    @Synchronized
    fun addPersistentRule(activity: Activity, view: View, mode: String): Boolean {
        if (view.id == View.NO_ID || mode !in setOf("hide", "disable")) return false
        return runCatching {
            val config = ConfigManager.getDefaultConfig()
            val array = JSONArray(config.getStringOrDefault(RULES_KEY, "[]"))
            val activityName = activity.javaClass.name
            val className = view.javaClass.name
            val resource = resourceName(view)
            val next = JSONArray()
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                if (item.optString("activity") == activityName &&
                    item.optString("class") == className &&
                    item.optString("resource") == resource) continue
                next.put(item)
            }
            next.put(JSONObject().put("activity", activityName).put("class", className)
                .put("resource", resource).put("mode", mode))
            config.edit().putString(RULES_KEY, next.toString()).apply()
            true
        }.getOrDefault(false)
    }

    fun clearPersistentRules(): Int {
        val config = ConfigManager.getDefaultConfig()
        val count = runCatching { JSONArray(config.getStringOrDefault(RULES_KEY, "[]")).length() }.getOrDefault(0)
        config.edit().putString(RULES_KEY, "[]").apply()
        restoreAll()
        return count
    }

    fun applyPersistent(activity: Activity) {
        runCatching {
            val array = JSONArray(ConfigManager.getDefaultConfig().getStringOrDefault(RULES_KEY, "[]"))
            if (array.length() == 0) return
            val rules = (0 until array.length()).mapNotNull { array.optJSONObject(it) }
                .filter { it.optString("activity") == activity.javaClass.name }
            if (rules.isEmpty()) return
            val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
            fun walk(view: View) {
                val resource = resourceName(view)
                val rule = rules.firstOrNull {
                    it.optString("class") == view.javaClass.name && it.optString("resource") == resource
                }
                if (rule != null) {
                    when (rule.optString("mode")) {
                        "hide", "remove" -> hide(view)
                        "disable" -> disable(view)
                    }
                }
                if (view is ViewGroup) {
                    for (i in view.childCount - 1 downTo 0) walk(view.getChildAt(i))
                }
            }
            walk(root)
        }.onFailure { Logger.w("TNT persistent control rules failed: " + it.javaClass.simpleName) }
    }

    @Synchronized
    fun hide(view: View): Boolean = runCatching {
        if (view.parent == null) return false
        remember(view)
        view.visibility = View.GONE
        true
    }.getOrDefault(false)

    @Synchronized
    fun remove(view: View): Boolean = runCatching {
        val parent = view.parent as? ViewGroup ?: return false
        remember(view)
        parent.removeView(view)
        true
    }.getOrDefault(false)

    @Synchronized
    fun disable(view: View): Boolean = runCatching {
        if (view.parent == null) return false
        remember(view)
        view.isEnabled = false
        view.isClickable = false
        view.isLongClickable = false
        true
    }.getOrDefault(false)

    @Synchronized
    fun restoreAll(): Int {
        val entries = saved.entries.map { it.key to it.value }
        saved.clear()
        entries.forEach { (view, state) ->
            runCatching {
                if (view.parent == null && state.parent != null && state.index >= 0) {
                    state.parent.addView(view, state.index.coerceAtMost(state.parent.childCount), state.layoutParams)
                }
                view.visibility = state.visibility
                view.isEnabled = state.enabled
                view.isClickable = state.clickable
                view.isLongClickable = state.longClickable
            }
        }
        return entries.size
    }
}

/**
 * Draggable TNT launcher. A short tap opens the inspector; a drag only moves the
 * floating launcher and never activates the underlying QQ view.
 */
private class InspectorEntryView(
    context: Context,
    private val onClick: () -> Unit
) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop
    private var downRawX = 0f
    private var downRawY = 0f
    private var startTranslationX = 0f
    private var startTranslationY = 0f
    private var dragged = false

    init {
        setLayerType(View.LAYER_TYPE_SOFTWARE, null)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val inset = 2.5f * density
        val bounds = RectF(inset, inset, w - inset, h - inset)

        // ONO-inspired midnight-blue glass badge with cyan edge lighting.
        paint.style = Paint.Style.FILL
        paint.shader = android.graphics.LinearGradient(
            0f, 0f, w, h,
            intArrayOf(TNTColors.paperBright, TNTColors.paperRaised, TNTColors.paper),
            null, android.graphics.Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(bounds, 17f * density, 17f * density, paint)
        paint.shader = null

        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.5f * density
        paint.color = TNTColors.accent
        canvas.drawRoundRect(bounds, 17f * density, 17f * density, paint)

        // Subtle orbital ring and corner glints.
        paint.strokeWidth = 1.2f * density
        paint.color = 0x44F54510
        canvas.drawCircle(w * .5f, h * .48f, 18f * density, paint)
        paint.style = Paint.Style.FILL
        paint.color = TNTColors.ink
        canvas.drawCircle(w * .79f, h * .22f, 2.1f * density, paint)

        paint.color = TNTColors.ink
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = android.graphics.Typeface.create("sans-serif-black", android.graphics.Typeface.BOLD)
        paint.textSize = 17f * density
        paint.setShadowLayer(4f * density, 0f, 1f * density, TNTColors.paperLine)
        val baseline = h * .57f - (paint.ascent() + paint.descent()) / 2f
        canvas.drawText("TNT", w * .5f, baseline, paint)
        paint.clearShadowLayer()

        paint.color = TNTColors.accent
        val dotY = h * .79f
        canvas.drawCircle(w * .38f, dotY, 1.5f * density, paint)
        canvas.drawCircle(w * .5f, dotY, 1.5f * density, paint)
        canvas.drawCircle(w * .62f, dotY, 1.5f * density, paint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val parentView = parent as? View ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                startTranslationX = translationX
                startTranslationY = translationY
                dragged = false
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - downRawX
                val dy = event.rawY - downRawY
                if (!dragged && (kotlin.math.abs(dx) > touchSlop || kotlin.math.abs(dy) > touchSlop)) {
                    dragged = true
                }
                if (dragged) {
                    val minX = -left.toFloat()
                    val maxX = (parentView.width - right).toFloat()
                    val minY = -top.toFloat()
                    val maxY = (parentView.height - bottom).toFloat()
                    translationX = (startTranslationX + dx).coerceIn(minX, maxX)
                    translationY = (startTranslationY + dy).coerceIn(minY, maxY)
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                if (!dragged) performClick() else {
                    // Snap gently inside the visible content bounds.
                    val minX = -left.toFloat()
                    val maxX = (parentView.width - right).toFloat()
                    val minY = -top.toFloat()
                    val maxY = (parentView.height - bottom).toFloat()
                    translationX = translationX.coerceIn(minX, maxX)
                    translationY = translationY.coerceIn(minY, maxY)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                dragged = false
                return true
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        onClick()
        return true
    }
}

/**
 * Small native morphing menu icon inspired by Morphicons.
 *
 * The three stroke paths morph between a hamburger and an X. A damped spring
 * interpolator gives the transition a soft settle without a JS/RN runtime or
 * per-frame object allocation.
 */
private class MorphMenuHandleView(
    context: Context,
    private val onOpen: () -> Unit
) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = TNTColors.ink
        style = Paint.Style.STROKE
        strokeWidth = 2.6f * density
        strokeCap = Paint.Cap.ROUND
    }
    private var morph = 1f
    private var animator: ValueAnimator? = null
    private val spring = TimeInterpolator { input ->
        val t = input.coerceIn(0f, 1f)
        (1f - kotlin.math.exp((-7.5f * t).toDouble()).toFloat() *
            kotlin.math.cos(10.5f * t)).coerceIn(0f, 1.08f)
    }

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "展开 TNT 控件工具面板"
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpOf(context, 14).toFloat()
            setColor(TNTColors.paperBright)
            setStroke((1f * density).toInt().coerceAtLeast(1), TNTColors.paperLine)
        }
        elevation = 16f * density
        visibility = View.GONE
        setOnClickListener { onOpen() }
    }

    fun animateTo(open: Boolean, onEnd: (() -> Unit)? = null) {
        animator?.cancel()
        val target = if (open) 1f else 0f
        animator = ValueAnimator.ofFloat(morph, target).apply {
            duration = 310L
            interpolator = spring
            addUpdateListener {
                morph = (it.animatedValue as Float).coerceIn(0f, 1.08f)
                invalidate()
            }
            if (onEnd != null) addListener(object : android.animation.AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: android.animation.Animator) {
                    cancelled = true
                }
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (!cancelled) onEnd()
                }
            })
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width * 0.5f
        val cy = height * 0.42f
        val half = 12f * density
        val spread = 8f * density
        val p = morph.coerceIn(0f, 1f)
        fun lerp(a: Float, b: Float) = a + (b - a) * p

        // Top and bottom bars rotate toward the two diagonals; the center bar
        // contracts and fades, mirroring the path correspondence idea.
        paint.alpha = 255
        canvas.drawLine(cx - half, lerp(cy - spread, cy - half), cx + half,
            lerp(cy - spread, cy + half), paint)
        canvas.drawLine(cx - half, lerp(cy + spread, cy + half), cx + half,
            lerp(cy + spread, cy - half), paint)
        paint.alpha = ((1f - p) * 255f).toInt().coerceIn(0, 255)
        val middleHalf = half * (1f - p)
        canvas.drawLine(cx - middleHalf, cy, cx + middleHalf, cy, paint)
        paint.alpha = 255
        paint.style = Paint.Style.FILL
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
        paint.textSize = 9f * density
        canvas.drawText("TNT", cx, height * 0.82f, paint)
        paint.style = Paint.Style.STROKE
    }
}

/** Lightweight, deterministic starfield glass used by the floating inspector. */
private class StarfieldPanelDrawable(
    private val alphaPercent: Int,
    private val baseRgb: Int
) : android.graphics.drawable.Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stars = arrayOf(
        .07f to .10f, .18f to .23f, .31f to .08f, .44f to .17f,
        .57f to .07f, .72f to .19f, .88f to .09f, .94f to .31f,
        .11f to .42f, .26f to .36f, .39f to .48f, .63f to .39f,
        .79f to .47f, .91f to .59f, .08f to .68f, .22f to .77f,
        .48f to .68f, .68f to .79f, .84f to .72f, .94f to .88f,
        .35f to .91f, .57f to .94f
    )

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        if (w <= 0f || h <= 0f) return
        val alpha = (alphaPercent.coerceIn(35, 100) * 255 / 100)
        val base = 0xFF000000.toInt() or (baseRgb and 0x00FFFFFF)
        val top = blend(base, TNTColors.paperRaised, .48f)
        val bottom = blend(base, TNTColors.paperBright, .38f)
        paint.style = Paint.Style.FILL
        paint.shader = android.graphics.LinearGradient(
            0f, 0f, w, h, intArrayOf(withAlpha(top, alpha), withAlpha(bottom, alpha)),
            null, android.graphics.Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(android.graphics.RectF(b), 18f, 18f, paint)
        paint.shader = android.graphics.RadialGradient(
            w * .78f, h * .12f, maxOf(w, h) * .75f,
            intArrayOf(0x22F54510, 0x00F54510),
            null, android.graphics.Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(android.graphics.RectF(b), 18f, 18f, paint)
        paint.shader = null
        stars.forEachIndexed { index, point ->
            paint.color = when (index % 4) {
                0 -> 0xAA6B665A.toInt()
                1 -> 0x886B665A.toInt()
                2 -> 0x996B665A.toInt()
                else -> 0x887F7767.toInt()
            }
            paint.alpha = paint.alpha * alpha / 255
            val radius = if (index % 5 == 0) 1.65f else .9f
            canvas.drawCircle(w * point.first, h * point.second, radius, paint)
        }
        paint.alpha = 255
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.1f
        paint.color = TNTColors.paperLine
        canvas.drawRoundRect(android.graphics.RectF(b).apply { inset(.6f, .6f) }, 18f, 18f, paint)
    }

    private fun blend(a: Int, b: Int, amount: Float): Int {
        val t = amount.coerceIn(0f, 1f)
        fun channel(shift: Int) = (((a ushr shift) and 255) * (1f - t) + ((b ushr shift) and 255) * t).toInt()
        return (channel(24) shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }
    private fun withAlpha(color: Int, alpha: Int) = (color and 0x00FFFFFF) or ((alpha and 255) shl 24)
    override fun setAlpha(alpha: Int) = Unit
    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) = Unit
    @Deprecated("Deprecated in Android")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
}

private class InspectorOverlay private constructor(
    private val activity: Activity,
    private val root: ViewGroup,
    private var nodes: List<InspectorNode>
) : FrameLayout(activity) {

    private val boxes = InspectorBoxLayer(activity)
    private val toolbar = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(activity, 10), dp(activity, 10), dp(activity, 10), dp(activity, 10))
        val cfg = ConfigManager.getDefaultConfig()
        val panelAlpha = cfg.getIntOrDefault("tnt_qq_inspector_panel_alpha", 96).coerceIn(35, 100)
        val panelColor = cfg.getIntOrDefault("tnt_qq_inspector_panel_color", 0x0B1023)
        background = StarfieldPanelDrawable(panelAlpha, panelColor)

        elevation = dp(activity, 16).toFloat()
    }
    private val toolbarScroll = android.widget.ScrollView(activity).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_NEVER
        addView(toolbar, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }
    private val panelHandle = MorphMenuHandleView(activity) { setPanelExpanded(true) }
    private var panelExpanded = true
    private var panelDragX = 0f
    private var panelDragY = 0f
    private var panelStartX = 0f
    private var panelStartY = 0f
    private var panelStartWidth = dp(activity, 224)
    private var panelStartHeight = dp(activity, 360)
    private var bordersVisible = true
    private var scanRequestId = 0
    private var pickMode = false
    private var multiSelect = false
    private data class PendingControlAction(val target: View, val action: String)
    private var pendingControlAction: PendingControlAction? = null
    private var pendingCollectedRecord: JSONObject? = null
    private var positionEditTarget: View? = null
    private var positionStepDp = 1
    private val selectedViews = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<View, Boolean>())

    init {
        // Keep the floating inspector above every edited QQ control.
        elevation = dp(activity, 128).toFloat()
        translationZ = dp(activity, 128).toFloat()
        // Transparent overlay: never tint the entire QQ page.
        setBackgroundColor(0x00000000)
        isClickable = false
        isFocusable = false
        addView(boxes, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        val availableWidth = (root.width.takeIf { it > 0 } ?: activity.resources.displayMetrics.widthPixels)
        val availableHeight = (root.height.takeIf { it > 0 } ?: activity.resources.displayMetrics.heightPixels)
        val panelWidth = (availableWidth * .88f).toInt()
            .coerceAtMost(dp(activity, 340))
            .coerceAtLeast(dp(activity, 220).coerceAtMost(availableWidth))
        val panelHeight = (availableHeight * .76f).toInt()
            .coerceAtMost(dp(activity, 520))
            .coerceAtLeast(dp(activity, 300).coerceAtMost(availableHeight))
        val panelParams = LayoutParams(panelWidth, panelHeight, Gravity.END or Gravity.CENTER_VERTICAL).apply {
            marginEnd = dp(activity, 8)
        }
        panelStartWidth = panelWidth
        panelStartHeight = panelHeight
        addView(toolbarScroll, panelParams)
        val handleParams = LayoutParams(dp(activity, 60), dp(activity, 60), Gravity.END or Gravity.CENTER_VERTICAL).apply {
            marginEnd = dp(activity, 12)
        }
        addView(panelHandle, handleParams)
        setPanelExpanded(true)
        boxes.setNodes(nodes)
        boxes.setPickMode(false)
        boxes.setOnSelectionChanged { views ->
            selectedViews.clear()
            selectedViews.addAll(views)
            buildToolbar()
        }
        boxes.setOnNodeSelected { selected ->
            if (activity.isFinishing || activity.isDestroyed) return@setOnNodeSelected
            val pending = pendingControlAction
            activity.runOnUiThread {
                runSafely {
                    if (!selected.view.isAttachedToWindow || selected.view.parent == null) {
                        pendingControlAction = null
                        pendingCollectedRecord = null
                        showInspectorToast("该控件已离开当前页面，请刷新控件列表")
                        return@runSafely
                    }
                    val collectedTemplate = pendingCollectedRecord
                    if (collectedTemplate != null) {
                        pendingCollectedRecord = null
                        pendingControlAction = null
                        val changed = QQInspectorCollectedControls.applyTemplate(selected.view, collectedTemplate)
                        val saved = QQInspectorPersistentControls.save(activity, selected.view)
                        boxes.setPickMode(false)
                        boxes.setPickAnyControl(false)
                        boxes.setSelectedViews(listOf(selected.view))
                        selectedViews.clear()
                        selectedViews.add(selected.view)
                        buildToolbar()
                        refresh()
                        showInspectorToast(
                            if (changed > 0 && saved) "自定义控件已应用 " + changed + " 项样式，并已保存；可继续编辑或控制该控件"
                            else if (changed > 0) "自定义样式已应用 " + changed + " 项，但无法稳定持久定位此控件"
                            else "当前控件与样本没有可兼容的样式项目；图片只能替换 ImageView，文字只能替换 TextView"
                        )
                        return@runSafely
                    }
                    if (pending != null) {
                        if (selected.view === pending.target) {
                            showInspectorToast("请选择另一个控件，不能选择原控件自身")
                            return@runSafely
                        }
                        pendingControlAction = null
                        val ok = when (pending.action) {
                            "swap" -> QQInspectorGeometry.swapPositions(pending.target, selected.view)
                            "replace" -> QQInspectorGeometry.replaceAtPosition(pending.target, selected.view)
                            else -> false
                        }
                        if (ok) {
                            showInspectorToast(if (pending.action == "swap") "两个控件的位置已交换" else "顶替完成：原控件已退出布局，所选控件已占据原位置；可随时恢复")
                            if (pending.action == "replace") {
                                QQInspectorPersistentControls.save(activity, selected.view)
                                // Wait for the host's GONE/reflow pass and replacement alignment.
                                boxes.postDelayed({
                                    if (!activity.isFinishing && !activity.isDestroyed && parent != null) refresh()
                                }, 120L)
                            } else {
                                QQInspectorPersistentControls.save(activity, pending.target)
                                QQInspectorPersistentControls.save(activity, selected.view)
                                refresh()
                            }
                        } else {
                            showInspectorToast("操作失败：两个控件必须位于当前同一个 QQ 页面，且不能互为父子控件")
                        }
                        pickMode = false
                        multiSelect = false
                        boxes.setPickMode(false)
                        boxes.setPickAnyControl(false)
                        boxes.setMultiSelect(false)
                        boxes.setSelectedViews(emptyList())
                        selectedViews.clear()
                        buildToolbar()
                        return@runSafely
                    }
                    boxes.setSelectedViews(listOf(selected.view))
                    if (selected.view.isAttachedToWindow || selected.view.parent != null) {
                        showNode(selected)
                    } else {
                        showInspectorToast("该控件已离开当前页面，请刷新控件列表")
                    }
                }
            }
        }
        boxes.setOnEditFinished {
            positionEditTarget?.let {
                QQInspectorGeometry.finishEditing(it)
                QQInspectorPersistentControls.save(activity, it)
            }
            nodes = runCatching { InspectorTree.collect(activity) }.getOrDefault(nodes)
            boxes.setNodes(nodes)
            updatePositionEditSummary()
        }
        buildToolbar()
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val x = event.x
            val y = event.y
            val inPanel = toolbarScroll.visibility == View.VISIBLE &&
                x >= toolbarScroll.left + toolbarScroll.translationX &&
                x <= toolbarScroll.right + toolbarScroll.translationX &&
                y >= toolbarScroll.top + toolbarScroll.translationY &&
                y <= toolbarScroll.bottom + toolbarScroll.translationY
            val inHandle = panelHandle.visibility == View.VISIBLE &&
                x >= panelHandle.left + panelHandle.translationX &&
                x <= panelHandle.right + panelHandle.translationX &&
                y >= panelHandle.top + panelHandle.translationY &&
                y <= panelHandle.bottom + panelHandle.translationY
            val inEditTarget = positionEditTarget?.let { boxes.containsEditPoint(it, event.rawX.toInt(), event.rawY.toInt()) } == true
            val selectingControl = pickMode && boxes.hasPickableNode(event.rawX.toInt(), event.rawY.toInt())
            if (!inPanel && !inHandle && !inEditTarget && !selectingControl) {
                close()
                return true
            }
        }
        return super.onInterceptTouchEvent(event)
    }

    private fun setPanelExpanded(expanded: Boolean) {
        if (panelExpanded == expanded) return
        panelExpanded = expanded
        if (expanded) {
            panelHandle.visibility = View.VISIBLE
            panelHandle.animateTo(true) {
                toolbarScroll.visibility = View.VISIBLE
                panelHandle.visibility = View.GONE
            }
        } else {
            toolbarScroll.visibility = View.GONE
            panelHandle.visibility = View.VISIBLE
            panelHandle.animateTo(false)
        }
    }

    private fun buildToolbar() {
        toolbar.removeAllViews()
        fun bindDrag(view: View) {
            view.setOnTouchListener { _, event ->
                val lp = toolbarScroll.layoutParams as? FrameLayout.LayoutParams ?: return@setOnTouchListener false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        panelDragX = event.rawX; panelDragY = event.rawY
                        panelStartX = toolbarScroll.translationX; panelStartY = toolbarScroll.translationY
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - panelDragX; val dy = event.rawY - panelDragY
                        val minX = -toolbarScroll.left.toFloat()
                        val maxX = (root.width - toolbarScroll.right).toFloat()
                        val minY = -toolbarScroll.top.toFloat()
                        val maxY = (root.height - toolbarScroll.bottom).toFloat()
                        toolbarScroll.translationX = (panelStartX + dx).coerceIn(minX, maxX)
                        toolbarScroll.translationY = (panelStartY + dy).coerceIn(minY, maxY)
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                    else -> true
                }
            }
        }

        val header = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 12), dp(activity, 11), dp(activity, 12), dp(activity, 11))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(TNTColors.paperBright, TNTColors.paper, TNTColors.paperRaised)
            ).apply {
                cornerRadius = dp(activity, 16).toFloat()
                setStroke(dp(activity, 1), TNTColors.paperLine)
            }
            elevation = dp(activity, 5).toFloat()
        }
        val titleRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleBlock = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        titleBlock.addView(TextView(activity).apply {
            text = "TNT  /  SIGNAL CONSOLE"
            textSize = 14f
            setTextColor(TNTColors.ink)
            typeface = android.graphics.Typeface.create("sans-serif-black", android.graphics.Typeface.BOLD)
            letterSpacing = 0.055f
        })
        titleBlock.addView(TextView(activity).apply {
            text = "实时页面探测 · 按住标题拖动"
            textSize = 10f
            setTextColor(TNTColors.textMuted)
            setPadding(0, dp(activity, 3), 0, 0)
        })
        titleRow.addView(titleBlock, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        titleRow.addView(TextView(activity).apply {
            text = "● LIVE"
            textSize = 9f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(TNTColors.success)
            gravity = Gravity.CENTER
            setPadding(dp(activity, 8), dp(activity, 5), dp(activity, 8), dp(activity, 5))
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 20).toFloat()
                setColor(0x223F8A5B)
                setStroke(dp(activity, 1), 0x663F8A5B)
            }
        })
        header.addView(titleRow)
        bindDrag(titleRow)
        toolbar.addView(header, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(activity, 12)
        })

        fun addSection(title: String, subtitle: String) {
            val section = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(activity, 3), dp(activity, 5), dp(activity, 3), dp(activity, 6))
            }
            val line = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            line.addView(TextView(activity).apply {
                text = title; textSize = 10f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setTextColor(TNTColors.accent); letterSpacing = 0.08f
            })
            line.addView(View(activity).apply { setBackgroundColor(TNTColors.paperLine) },
                LinearLayout.LayoutParams(0, dp(activity, 1), 1f).apply { marginStart = dp(activity, 8) })
            section.addView(line)
            section.addView(TextView(activity).apply {
                text = subtitle; textSize = 9f
                setTextColor(TNTColors.textMuted)
                setPadding(0, dp(activity, 3), 0, 0)
            })
            toolbar.addView(section, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(activity, 2)
            })
        }

        fun addRow(vararg items: Pair<String, () -> Unit>, colors: IntArray = intArrayOf(TNTColors.accent, TNTColors.ink)) {
            val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            items.forEachIndexed { index, item ->
                val button = toolButton(item.first, item.second, colors)
                row.addView(button, LinearLayout.LayoutParams(0, dp(activity, 58), 1f).apply {
                    if (index > 0) marginStart = dp(activity, 6)
                })
                button.alpha = 0f; button.translationY = dp(activity, 7).toFloat()
                button.post {
                    button.animate().alpha(1f).translationY(0f)
                        .setStartDelay(index * 38L).setDuration(190L)
                        .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
                }
            }
            toolbar.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(activity, 5)
            })
        }

        addSection("LIVE SCAN  /  实时扫描", "仅提取当前页面可见控件与 WebView 数据")
        addRow("✦  扫描当前页面" to { scanCurrentPage() }, "↻  刷新控件树" to { refresh() },
            colors = intArrayOf(TNTColors.accent, TNTColors.ink))
        addRow("▧  控件列表 / 缩略图 · ${nodes.size}" to { showList() }, "⌕  搜索 / 筛选控件" to { showList() })
        addRow("▧  图片 / JSON 数据" to { pullCardData() }, "⌁  保存页面链接" to { saveCurrentLinks() })
        addRow("▤  控件收集库 · " + QQInspectorCollectedControls.count() to { showCollectedControls(null) },
            "✦  自定义控件" to {
                val target = nodes.firstOrNull { it.view in selectedViews }?.view
                if (target == null) showCollectedControls(null) else showCollectedControls(target)
            }, colors = intArrayOf(TNTColors.accent, TNTColors.ink))
        addRow("⌕  快速查找控件" to { searchControls() }, "◎  页面诊断" to { QQInspectorDiagnostics.show(activity) },
            colors = intArrayOf(TNTColors.accentWarm, TNTColors.ink))

        addSection("QFUN / 互动脚本", "把原脚本的控制入口收进 TNT 悬浮面板；配置由 TNT 管理")
        addRow("☝  触摸反馈控制" to { TNTTouchFeedbackSettings.show(activity) },
            colors = intArrayOf(TNTColors.accentWarm, TNTColors.ink))
        addRow("🎄  圣诞互动设置" to {
            TNTInteractiveFeatureSettings.show(activity, "christmas")
        }, "🏀  群友篮球设置" to {
            TNTInteractiveFeatureSettings.show(activity, "basketball")
        }, colors = intArrayOf(TNTColors.accentWarm, TNTColors.accent))
        addRow("✦  互动效果说明" to {
            AlertDialog.Builder(activity)
                .setTitle("TNT · 互动脚本")
                .setMessage("圣诞场景和群友篮球的参数在这里统一配置。进入 QQ 群聊后，启用的效果会由 TNT 自动绑定当前会话。原脚本的旧弹窗不会作为配置入口显示。")
                .setPositiveButton("知道了", null)
                .showInspectorStyled(activity)
        }, colors = intArrayOf(TNTColors.ink, TNTColors.accent))

        addSection("CLOUD / 云端服务", "Signal Console 云端授权、公告与版本更新")
        addRow("☁  云端与更新设置" to { moe.ono.util.TNTCloudPresence.showSettingsDialog(activity) },
            "⇧  气泡云端备份" to { TNTBubbleLibrary.show(activity) },
            colors = intArrayOf(TNTColors.accent, TNTColors.ink))
        
        addSection("AUTO POKE  /  自动拍一拍", "按当前群成员匹配目标，限制次数与发送间隔")
        addRow("☝  自动拍一拍配置" to { TNTAutoPoke.showSettings(activity) }, colors = intArrayOf(TNTColors.accent, TNTColors.ink))

        addSection("MARKED USERS  /  标记功能", "获取群友 QQ 号和名称；标记消息中的头像与正文")
        addRow("✦  标记用户 / 获取群友信息" to { TNTMarkedUsers.showSettings(activity) },
            colors = intArrayOf(TNTColors.accentWarm, TNTColors.ink))
        addRow("✧  页面滑动拖尾设置" to { TNTMarkedUsers.showScrollTrailSettings(activity) },
            colors = intArrayOf(TNTColors.accent, TNTColors.ink))
        addRow("✦  群友头像动作编排" to { TNTMarkedUsers.showAvatarMotionSettings(activity) },
            colors = intArrayOf(TNTColors.accentWarm, TNTColors.accent))

        addSection("TRANSLATION & BUBBLES  /  翻译与气泡", "本地 AI 识别翻译 · 重定向气泡收藏")
        addRow("文/A  自动翻译设置" to { TNTAutoTranslate.showSettings(activity) },
            "◉  气泡重定向 · 已收藏 " + TNTBubbleLibrary.count() + " 个" to { TNTBubbleLibrary.show(activity) },
            colors = intArrayOf(TNTColors.accent, TNTColors.ink))
        addRow("◈  字体库 · ${TNTFontLibrary.count()} 个" to { TNTFontLibrary.show(activity) },
            "☺  表情面板" to { TNTEmojiPanel.show(activity) },
            colors = intArrayOf(TNTColors.accentWarm, TNTColors.ink))

        addSection("TNT QUICK TOOLS  /  快捷工具", "聊天快捷菜单与悬浮窗共用入口；设置保存在本机配置")
        addRow("☁  官方机器人转发" to { TNTOfficialBotForwardPanel.show(activity) },
            "♫  音乐快捷播放" to { TNTMusicQuickPanel.show(activity) },
            colors = intArrayOf(TNTColors.accent, TNTColors.ink))
        addRow("▣  群快捷栏自定义" to { TNTGroupShortcutEditor().onClick(activity) },
            "✧  触摸特效脚本设置" to { TNTTouchVisualsSettings().onClick(activity) },
            colors = intArrayOf(TNTColors.accentWarm, TNTColors.ink))
        addRow("♙  群成员信息获取 / 导出" to { TNTGroupMemberExplorer().onClick(activity) },
            colors = intArrayOf(TNTColors.accent, TNTColors.accentWarm))

        addSection("LINK LAB  /  链接与协议", "链接分类、协议包本地抓取与跳转")
        addRow("◈  链接分类记录" to { showLinkHistory() },
            "⇄  Scheme / URL 跳板" to { QQInspectorBridgeDialog.show(activity) },
            colors = intArrayOf(TNTColors.ink, TNTColors.accent))
        addRow("⌁  页面直链 / 弹窗链接" to { TNTDirectLinkLab.show(activity) },
            "▤  直链历史 · " + TNTDirectLinkLab.history().length() + " 条" to { TNTDirectLinkLab.showHistory(activity) },
            colors = intArrayOf(TNTColors.accent, TNTColors.ink))
        addRow("⌁  协议保存查看" to { TNTProtocolCapture.show(activity) },
            (if (TNTProtocolCapture.isCaptureEnabled()) "◉  协议抓取：已开启" else "○  协议抓取：已关闭") to {
                val enabled = TNTProtocolCapture.toggleCapture()
                if (enabled) runCatching {
                    TNTProtocolCaptureHook.installCaptureHooks(activity.classLoader)
                }.onFailure { Logger.w("TNT protocol hooks could not be installed from floating panel", it) }
                showInspectorToast(if (enabled) "协议抓取已开启：仅记录符合条件的结构化请求，不保存普通聊天消息" else "协议抓取已关闭")
                buildToolbar()
            },
            colors = intArrayOf(TNTColors.accent, TNTColors.ink))

        addSection("INTERFACE STATE  /  界面状态", "顶栏、底栏颜色透明度、悬浮窗与液态玻璃")
        addRow("▤  顶栏 / 底栏控制" to { QQInterfaceStateDialog.show(activity) },
            "◉  悬浮窗外观" to { QQInspectorAppearanceDialog.show(activity) },
            colors = intArrayOf(TNTColors.accent, TNTColors.ink))
        addRow("◈  液态玻璃中心" to {
            runCatching {
                TNTLiquidGlassCenterEntry.openCenter(activity)
            }.onFailure { showInspectorToast("无法打开液态玻璃中心") }
        }, colors = intArrayOf(TNTColors.accentWarm, TNTColors.ink))

        addSection("RANDOM CONTROL  /  随机控件", "随机修改当前页面控件参数；使用同一份抓取区配置")
        addRow("⚄  随机参数配置" to {
            QQInspectorRandomizer.showDialog(activity) { count ->
                if (count > 0) {
                    nodes = runCatching { InspectorTree.collect(activity) }.getOrDefault(nodes)
                    boxes.setNodes(nodes)
                    buildToolbar()
                }
            }
        }, "↶  还原上次随机" to {
            val count = QQInspectorRandomizer.restoreLastRandomization()
            nodes = runCatching { InspectorTree.collect(activity) }.getOrDefault(nodes)
            boxes.setNodes(nodes)
            buildToolbar()
            showInspectorToast("已还原上次随机修改的 $count 个控件")
        }, colors = intArrayOf(TNTColors.ink, TNTColors.ink))

        if (positionEditTarget != null) {
            addSection("POSITION CONTROL  /  精细位置控制", "控件内部拖动移动；四角锚点拖动调整宽高")
            toolbar.addView(TextView(activity).apply {
                tag = "tnt.position.summary"
                text = "正在读取控件位置…"
                textSize = 10f
                setTextColor(TNTColors.paperLine)
                setPadding(dp(activity, 6), dp(activity, 5), dp(activity, 6), dp(activity, 8))
            })
            addRow("↑  上移" to { adjustPosition(dyDp = -1) }, "↓  下移" to { adjustPosition(dyDp = 1) })
            addRow("←  左移" to { adjustPosition(dxDp = -1) }, "→  右移" to { adjustPosition(dxDp = 1) })
            addRow("宽度 −" to { adjustPosition(dwDp = -1) }, "宽度 ＋" to { adjustPosition(dwDp = 1) })
            addRow("高度 −" to { adjustPosition(dhDp = -1) }, "高度 ＋" to { adjustPosition(dhDp = 1) })
            addRow("步进 1dp" to { positionStepDp = 1; buildToolbar(); updatePositionEditSummary() },
                "步进 5dp" to { positionStepDp = 5; buildToolbar(); updatePositionEditSummary() },
                "步进 10dp" to { positionStepDp = 10; buildToolbar(); updatePositionEditSummary() })
            addRow("退出位置控制" to { finishPositionControl() },
                "还原全部位置" to {
                    val count = QQInspectorGeometry.restoreAll()
                    finishPositionControl()
                    showInspectorToast("已还原 $count 个控件的位置与大小")
                }, colors = intArrayOf(TNTColors.accent, TNTColors.accentWarm))
        }

        if (QQInspectorGeometry.activeFollowCount() > 0) {
            addSection("SAME-CLASS FOLLOW  /  同类跟随", "按结构匹配同类控件；位置同步相对偏移，保留每个图片控件自己的图片内容")
            addRow("管理跟随规则 · ${QQInspectorGeometry.activeFollowCount()}" to { showSameClassFollowManager() },
                "取消全部跟随" to {
                    val count = QQInspectorGeometry.clearAllSameClassFollows(restorePeers = true)
                    buildToolbar()
                    showInspectorToast("已取消 $count 组同类跟随规则")
                }, colors = intArrayOf(TNTColors.accent, TNTColors.accentWarm))
        }

        addSection("VIEW CONTROL  /  控件操作", "点选控件后可查看、交换、顶替或调整位置")
        if (pendingControlAction != null) {
            addRow("取消本次交换 / 顶替" to {
                pendingControlAction = null
                boxes.setPickAnyControl(false)
                pickMode = false
                boxes.setPickMode(false)
                buildToolbar()
                showInspectorToast("已取消控件选择操作")
            }, colors = intArrayOf(TNTColors.accentWarm, TNTColors.inkRaised))
        }
        if (pendingCollectedRecord != null) {
            addRow("取消自定义控件选择" to {
                pendingCollectedRecord = null
                pickMode = false
                boxes.setPickAnyControl(false)
                boxes.setPickMode(false)
                buildToolbar()
                showInspectorToast("已取消自定义控件替换")
            }, colors = intArrayOf(TNTColors.accentWarm, TNTColors.inkRaised))
        }
        addRow((if (pickMode) "●  点选模式：开" else "○  点选模式：关") to { togglePickMode() },
            (if (multiSelect) "▣  多选：开 · ${selectedViews.size}" else "▢  多选模式：关") to { toggleMultiSelect() },
            colors = intArrayOf(TNTColors.accent, TNTColors.accent))
        addRow((if (bordersVisible) "▣  控件边框：显示" else "□  控件边框：隐藏") to { toggleBorders() },
            "↶  恢复隐藏 / 移除" to { restoreControls() },
            colors = intArrayOf(TNTColors.accent, TNTColors.accent))
        if (selectedViews.isNotEmpty()) {
            addRow("▦  批量操作 · ${selectedViews.size}" to { showBatchActions() },
                colors = intArrayOf(TNTColors.accentWarm, TNTColors.accentWarm))
        }
        addRow("⌫  清除持续规则" to { clearPersistentRules() },
            "▤  复制控件结构" to { copyTree() },
            colors = intArrayOf(TNTColors.textMuted, TNTColors.ink))

        addSection("SESSION  /  会话", "操作只影响当前 QQ 页面与 TNT 本地设置")
        addRow("⤵  收起悬浮面板" to { setPanelExpanded(false) },
            "⏻  关闭悬浮探测" to { close() },
            colors = intArrayOf(TNTColors.textMuted, TNTColors.ink))
        addRow("⚙  停用探测功能" to { disableFeature() },
            colors = intArrayOf(TNTColors.accentWarm, TNTColors.inkRaised))

        toolbar.addView(TextView(activity).apply {
            text = "↘  拖动这里调整面板大小"
            textSize = 10f; gravity = Gravity.CENTER
            setTextColor(TNTColors.paperLine)
            setPadding(dp(activity, 8), dp(activity, 10), dp(activity, 8), dp(activity, 8))
            setOnTouchListener { _, event ->
                val lp = toolbarScroll.layoutParams as? FrameLayout.LayoutParams ?: return@setOnTouchListener false
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        panelDragX = event.rawX; panelDragY = event.rawY
                        panelStartWidth = lp.width; panelStartHeight = lp.height
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val minWidth = dp(activity, 220).coerceAtMost(root.width)
                        val maxWidth = (root.width * .92f).toInt().coerceAtLeast(minWidth)
                        val minHeight = dp(activity, 280).coerceAtMost(root.height)
                        val maxHeight = (root.height * .9f).toInt().coerceAtLeast(minHeight)
                        lp.width = (panelStartWidth + event.rawX - panelDragX).toInt()
                            .coerceIn(minWidth, maxWidth)
                        lp.height = (panelStartHeight + event.rawY - panelDragY).toInt()
                            .coerceIn(minHeight, maxHeight)
                        toolbarScroll.layoutParams = lp
                        toolbarScroll.post {
                            toolbarScroll.translationX = toolbarScroll.translationX.coerceIn(
                                -toolbarScroll.left.toFloat(),
                                (root.width - toolbarScroll.right).toFloat()
                            )
                            toolbarScroll.translationY = toolbarScroll.translationY.coerceIn(
                                -toolbarScroll.top.toFloat(),
                                (root.height - toolbarScroll.bottom).toFloat()
                            )
                        }
                        true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                    else -> true
                }
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 36)))

        // Labels without an explicit colour would otherwise render dark-on-dark.
        enforceReadableContent(toolbar)
    }

    private fun showSameClassFollowManager() {
        val rules = QQInspectorGeometry.activeFollowDescriptions()
        if (rules.isEmpty()) {
            showInspectorToast("当前没有启用的同类跟随规则")
            return
        }
        AlertDialog.Builder(activity)
            .setTitle("同类跟随 · ${rules.size} 组")
            .setMessage(
                rules.mapIndexed { index, label -> "${index + 1}. $label" }.joinToString("\n") +
                    "\n\n逐条取消：重新选中对应控件，在控件详情中点击“取消同类跟随”。" +
                    "\n取消规则后，已同步的同类控件会恢复到启用跟随前的状态；所选控件自身的修改会保留。"
            )
            .setPositiveButton("取消全部跟随") { _, _ ->
                val count = QQInspectorGeometry.clearAllSameClassFollows(restorePeers = true)
                buildToolbar()
                showInspectorToast("已取消 $count 组同类跟随规则")
            }
            .setNegativeButton("关闭", null)
            .showInspectorStyled(activity)
    }

    private fun showInspectorToast(message: String) {
        val rootView = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        val toastView = TextView(activity).apply {
            text = "$message  ×"
            textSize = 13f
            setTextColor(TNTColors.ink)
            gravity = Gravity.CENTER
            setPadding(dp(activity, 18), dp(activity, 11), dp(activity, 18), dp(activity, 11))
            background = GradientDrawable().apply { cornerRadius = dp(activity, 22).toFloat(); setColor(TNTColors.paperBright); setStroke(dp(activity, 1), TNTColors.accent) }
            elevation = dp(activity, 10).toFloat()
            setOnClickListener { rootView.removeView(this) }
        }
        val params = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(activity, 36) }
        rootView.addView(toastView, params)
        toastView.postDelayed({ runCatching { (toastView.parent as? ViewGroup)?.removeView(toastView) } }, 1500L)
    }

    private fun runSafely(action: () -> Unit) {
        try {
            if (activity.isFinishing || activity.isDestroyed) return
            action()
        } catch (error: Throwable) {
            Logger.e("TNT inspector action failed: " + error.message, error)
            val detail = error.message?.take(100)
            val message = if (detail.isNullOrBlank()) error.javaClass.simpleName
                else "${error.javaClass.simpleName}: $detail"
            showInspectorToast("控件操作失败：$message")
        }
    }

    private fun toolButton(label: String, action: () -> Unit, colors: IntArray = intArrayOf(TNTColors.accent, TNTColors.ink)) = TextView(activity).apply {
        text = label
        textSize = 12f
        gravity = Gravity.CENTER
        maxLines = 3
        ellipsize = android.text.TextUtils.TruncateAt.END
        includeFontPadding = true
        setHorizontallyScrolling(false)
        setLineSpacing(dp(activity, 3).toFloat(), 1f)
        breakStrategy = android.text.Layout.BREAK_STRATEGY_HIGH_QUALITY
        setTextColor(TNTColors.ink)
        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
        val shape = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(TNTColors.paperBright, TNTColors.paperRaised)
        ).apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(activity, 13).toFloat()
            setStroke(dp(activity, 1), 0x88A59A83.toInt())
        }
        background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x33F54510), shape, null
        )
        setPadding(dp(activity, 7), dp(activity, 6), dp(activity, 7), dp(activity, 6))
        minHeight = dp(activity, 54)
        isClickable = true; isFocusable = true; elevation = dp(activity, 3).toFloat()
        setOnClickListener {
            animate().cancel()
            animate().scaleX(0.955f).scaleY(0.955f).alpha(0.86f).setDuration(75L).withEndAction {
                animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(155L)
                    .setInterpolator(android.view.animation.OvershootInterpolator(1.15f)).start()
                runSafely(action)
            }.start()
        }
    }

    private fun startControlSelection(target: View, action: String) {
        if (target.parent == null) {
            showInspectorToast("原控件已离开当前页面，请刷新后重试")
            return
        }
        pendingControlAction = PendingControlAction(target, action)
        positionEditTarget = null
        boxes.setEditTarget(null)
        boxes.setPickAnyControl(true)
        pickMode = true
        multiSelect = false
        boxes.setMultiSelect(false)
        boxes.setPickMode(true)
        selectedViews.clear()
        buildToolbar()
        showInspectorToast(if (action == "swap") "请在当前页面点选另一个控件，交换两者位置" else "请点选要顶替原控件的控件")
    }

    private fun startPositionControl(node: InspectorNode) {
        if (!canModify(node)) {
            showInspectorToast("此控件暂不支持位置编辑")
            return
        }
        pendingControlAction = null
        positionEditTarget = node.view
        QQInspectorGeometry.beginEditing(node.view)
        pickMode = false
        multiSelect = false
        boxes.setMultiSelect(false)
        boxes.setPickMode(false)
        boxes.setEditTarget(node.view)
        boxes.setSelectedViews(listOf(node.view))
        selectedViews.clear()
        selectedViews.add(node.view)
        buildToolbar()
        updatePositionEditSummary()
        showInspectorToast("位置控制已开启：拖动控件内部移动，拖动四角锚点调整宽高")
    }

    private fun finishPositionControl() {
        val target = positionEditTarget
        target?.let { QQInspectorGeometry.finishEditing(it) }
        val persisted = target?.let { QQInspectorPersistentControls.save(activity, it) } == true
        positionEditTarget = null
        boxes.setEditTarget(null)
        pickMode = false
        boxes.setPickMode(false)
        buildToolbar()
        refresh()
        showInspectorToast(
            if (persisted) "已退出位置控制，修改已保存；后续页面重建会尝试恢复"
            else "已退出位置控制；当前修改已保留，但控件结构无法唯一定位，页面重建后可能需要重新设置"
        )
    }

    private fun adjustPosition(dxDp: Int = 0, dyDp: Int = 0, dwDp: Int = 0, dhDp: Int = 0) {
        val target = positionEditTarget ?: return
        val unit = dp(activity, positionStepDp)
        if (dxDp != 0 || dyDp != 0) QQInspectorGeometry.moveBy(target, dxDp * unit, dyDp * unit)
        if (dwDp != 0 || dhDp != 0) QQInspectorGeometry.resizeBy(target, dwDp * unit, dhDp * unit)
        QQInspectorGeometry.finishEditing(target)
        QQInspectorPersistentControls.save(activity, target)
        boxes.invalidate()
        updatePositionEditSummary()
    }

    private fun updatePositionEditSummary() {
        val target = positionEditTarget ?: return
        val bounds = QQInspectorGeometry.currentBounds(target) ?: return
        val summary = "位置：${bounds.left}, ${bounds.top}    尺寸：${bounds.width()} × ${bounds.height()} px"
        val view = toolbar.findViewWithTag<TextView>("tnt.position.summary")
        view?.text = summary
    }

    private fun toggleMultiSelect() {
        multiSelect = !multiSelect
        boxes.setMultiSelect(multiSelect)
        if (multiSelect) { pickMode = true; boxes.setPickMode(true) }
        buildToolbar()
        showInspectorToast(if (multiSelect) "多选已开启，橙色边框为已选控件" else "多选已关闭")
    }

    private fun showBatchActions() {
        val targets = nodes.filter { it.view in selectedViews && canModify(it) }.distinctBy { it.view }
        if (targets.isEmpty()) return
        AlertDialog.Builder(activity).setTitle("批量操作 · ${targets.size} 个控件")
            .setItems(arrayOf("批量隐藏", "批量移除（可恢复）", "批量禁用", "取消选择")) { _, which ->
                when (which) {
                    0 -> targets.forEach { InspectorControlState.hide(it.view) }
                    1 -> targets.forEach { InspectorControlState.remove(it.view) }
                    2 -> targets.forEach { InspectorControlState.disable(it.view) }
                    3 -> { selectedViews.clear(); boxes.setSelectedViews(emptyList()); buildToolbar(); return@setItems }
                }
                val count = targets.size
                selectedViews.clear(); boxes.setSelectedViews(emptyList()); refresh()
                showInspectorToast("已处理 ${count} 个控件，可使用恢复控件还原")
            }.showInspectorStyled(activity)
    }

    private fun togglePickMode() {
        if (positionEditTarget != null) {
            finishPositionControl()
            return
        }
        if (pendingControlAction != null) {
            pendingControlAction = null
            boxes.setPickAnyControl(false)
        }
        if (pendingCollectedRecord != null) {
            pendingCollectedRecord = null
            boxes.setPickAnyControl(false)
        }
        pickMode = !pickMode
        boxes.setPickMode(pickMode)
        if (!pickMode && multiSelect) {
            multiSelect = false
            boxes.setMultiSelect(false)
        }
        buildToolbar()
        Toast.makeText(
            activity,
            if (pickMode) "点选模式已开启：点蓝色控件查看详情" else "点选模式已关闭：QQ 页面点击恢复正常",
            Toast.LENGTH_SHORT
        ).show()
    }

    private fun toggleBorders() {
        bordersVisible = !bordersVisible
        boxes.visibility = if (bordersVisible) View.VISIBLE else View.GONE
        if (!bordersVisible) {
            if (pickMode) {
                pickMode = false
                boxes.setPickMode(false)
            }
            if (pendingControlAction != null) {
                pendingControlAction = null
                boxes.setPickAnyControl(false)
            }
            if (positionEditTarget != null) {
                positionEditTarget?.let {
                    QQInspectorGeometry.finishEditing(it)
                    QQInspectorPersistentControls.save(activity, it)
                }
                positionEditTarget = null
                boxes.setEditTarget(null)
            }
        }
        buildToolbar()
    }

    private fun restoreControls() {
        // clearPersistentRules() also restores the in-memory hide/remove/disable snapshots.
        val rules = InspectorControlState.clearPersistentRules()
        val geometryCount = QQInspectorGeometry.restoreAll()
        val visualRules = QQInspectorPersistentControls.clear()
        positionEditTarget = null
        pendingControlAction = null
        boxes.setEditTarget(null)
        boxes.setPickAnyControl(false)
        pickMode = false
        boxes.setPickMode(false)
        refresh()
        showInspectorToast("已恢复所有已登记控件状态与位置/大小；清除持续规则 $rules 条、视觉规则 $visualRules 条，几何还原 $geometryCount 项")
    }

    private fun clearPersistentRules() {
        val count = InspectorControlState.clearPersistentRules()
        refresh()
        showInspectorToast("已清除 $count 条持续规则并恢复当前控件")
    }

    private fun canModify(node: InspectorNode): Boolean {
        val content = activity.findViewById<ViewGroup>(android.R.id.content) ?: return false
        if (node.view === content || node.view.parent == null) return false
        if (node.view is InspectorOverlay || node.view.tag == QQInspectorRuntimeEntryTag) return false
        val totalArea = content.width.toLong() * content.height.toLong()
        if (totalArea > 0 && node.area.toDouble() > totalArea.toDouble() * 0.35) return false
        return true
    }

    private fun refresh() {
        runCatching {
            QQInspectorLinks.captureActivity(activity)
            InspectorTree.collect(activity)
        }.onSuccess { refreshed ->
            nodes = refreshed
            QQInspectorCollectedControls.capture(activity, refreshed)
            boxes.setNodes(nodes)
            buildToolbar()
            showInspectorToast("已重新扫描 ${nodes.size} 个控件")
        }.onFailure {
            Logger.e("TNT inspector refresh failed", it)
            showInspectorToast("扫描失败：${it.javaClass.simpleName}")
        }
    }


    /** Re-scan visible views and aggregate links, image sources and Ark payloads. */
    private fun scanCurrentPage() {
        showInspectorToast("正在从上到下扫描页面…")
        val requestId = ++scanRequestId
        var completed = false
        val finishScan = {
            if (requestId == scanRequestId && !completed) {
                completed = true
                scanCurrentPageData()
            }
        }
        // Normally the sweep animation invokes finishScan. Keep a delayed fallback
        // as well, so animation cancellation/detachment cannot leave the scan silent.
        boxes.animateScan(finishScan)
        boxes.postDelayed({ finishScan() }, 1350L)
    }

    private fun scanCurrentPageData() {
        if (activity.isFinishing || activity.isDestroyed || parent == null) return

        val activityLinks = runCatching {
            QQInspectorLinks.captureActivity(activity)
        }.onFailure {
            Logger.w("TNT page scan Activity capture failed: ${it.javaClass.simpleName}")
        }.getOrDefault(emptyList())

        val treeResult = runCatching { InspectorTree.collect(activity) }
        val scanned = treeResult.getOrElse { error ->
            Logger.e("TNT page scan View-tree collection failed", error)
            emptyList()
        }
        nodes = scanned
        QQInspectorCollectedControls.capture(activity, scanned)
        runCatching { boxes.setNodes(nodes) }
            .onFailure { Logger.w("TNT page scan overlay update failed: ${it.javaClass.simpleName}") }

        // DOM extraction is asynchronous (evaluateJavascript callback). It has a bounded
        // timeout and reports partial results if a host WebView does not support the API.
        QQInspectorLinks.scanVisibleWebDocuments(activity) { webDocument ->
            if (activity.isFinishing || activity.isDestroyed || parent == null) return@scanVisibleWebDocuments
            showPageScanReport(scanned, activityLinks, webDocument, treeResult.exceptionOrNull()?.javaClass?.simpleName)
        }
    }

    private fun showPageScanReport(
        scanned: List<InspectorNode>,
        activityLinks: List<String>,
        webDocument: QQInspectorLinks.WebDocumentResult,
        treeError: String?
    ) {
        val links = (activityLinks + scanned.flatMap { it.directLinks + it.links } + webDocument.links)
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val images = (scanned.flatMap { it.imageLinks } + webDocument.images).distinct()
        val imageControls = scanned.filter { it.view is ImageView || Regex("(image|picture|photo|avatar|thumbnail|picview)", RegexOption.IGNORE_CASE).containsMatchIn(it.className) }
        val cards = (scanned.flatMap { it.cardJsons } + webDocument.cards).distinct()
        val collectedCount = QQInspectorCollectedControls.count()
        val storedImageLocations = QQInspectorLinks.readAll()
            .filter { QQInspectorLinks.isImageKind(it.optString("kind")) && it.optString("url") in images }
            .groupBy { it.optString("url") }
            .mapValues { (_, rows) -> rows.maxByOrNull { it.optLong("time") }?.optString("location").orEmpty() }
        val report = buildString {
            append("TNT 当前页面实时扫描结果")
            append("\n扫描来源：Activity Intent / 可见控件 / WebView 地址栏 / WebView DOM")
            append("\n控件：").append(scanned.size)
            append("\nActivity 与可见控件链接：").append(activityLinks.size)
            append("\nWebView DOM 链接：").append(webDocument.links.size)
            append("\n当前页面链接（去重）：").append(links.size)
            append("\n当前页面图片控件：").append(imageControls.size)
            append("\n图片直链：").append(images.size)
            append("\nWebView 图片元素：").append(webDocument.images.size)
            append("\n本地控件收集库：").append(collectedCount).append(" 条")
            append("\n当前页面 JSON / Ark 卡片：").append(cards.size)
            if (treeError != null) {
                append("\n控件树扫描状态：部分控件读取失败，已保留其他来源的数据")
                append("\n异常：").append(treeError)
            }
            append("\n\n【当前页面跳转链接】")
            append(if (links.isEmpty()) "\n未从当前页面发现链接" else "\n" + links.joinToString("\n"))
            append("\n\n【当前页面图片直链 / 所在位置】")
            if (images.isEmpty()) {
                append("\n未发现可用图片直链")
                if (imageControls.isNotEmpty()) {
                    append("\n但识别到 ").append(imageControls.size).append(" 个图片控件（QQ 当前未暴露原始图片 URL）")
                    imageControls.take(20).forEach { image ->
                        append("\n· ").append(image.className.substringAfterLast('.'))
                            .append(" / ").append(image.resourceId)
                            .append(" · ").append(image.width).append("×").append(image.height)
                    }
                }
            } else {
                images.forEachIndexed { index, image ->
                    append("\n").append(index + 1).append(". ").append(image)
                    val location = webDocument.imageLocations[image]
                        ?: storedImageLocations[image].orEmpty()
                    if (location.isNotBlank()) append("\n   出现位置：").append(location)
                }
            }
            append("\n\n【当前页面 JSON / Ark 卡片】")
            if (cards.isEmpty()) append("\n未发现符合结构特征的 JSON / 卡片数据")
            else cards.forEachIndexed { index, json ->
                append("\n\n--- 当前页面数据 ").append(index + 1).append(" ---\n").append(json)
            }
            append("\n\n说明：控件快照保存在 TNT 本地收集库；图片直链和页面链接来自当前 Activity、可见控件与 WebView DOM。不包含 Cookie、登录密钥或网络请求正文。")
        }

        runCatching {
            val body = TextView(activity).apply {
                text = report
                textSize = 12.5f
                setTextColor(TNTColors.ink)
                setTextIsSelectable(true)
                setHorizontallyScrolling(false)
                breakStrategy = android.text.Layout.BREAK_STRATEGY_HIGH_QUALITY
                setLineSpacing(dp(activity, 2).toFloat(), 1f)
                setPadding(dp(activity, 16), dp(activity, 14), dp(activity, 16), dp(activity, 18))
            }
            val scroll = android.widget.ScrollView(activity).apply {
                isFillViewport = false
                addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            AlertDialog.Builder(activity)
                .setTitle("实时页面扫描 · ${scanned.size} 个控件 · ${links.size} 条链接")
                .setView(scroll)
                .setPositiveButton("复制扫描结果") { _, _ -> copyText(activity, "TNT 实时页面扫描结果", report) }
                .setNeutralButton("复制当前页 JSON") { _, _ ->
                    if (cards.isEmpty()) showInspectorToast("当前页面没有识别到 JSON / Ark 数据")
                    else copyText(activity, "当前页面 JSON / Ark 卡片", cards.joinToString("\n\n"))
                }
                .setNegativeButton("关闭", null)
                .showInspectorStyled(activity, .88f)
        }.onFailure {
            Logger.e("TNT page scan result dialog failed", it)
            showInspectorToast("扫描完成，但结果窗口显示失败：${it.javaClass.simpleName}")
        }

        runCatching { buildToolbar() }
            .onFailure { Logger.w("TNT page scan toolbar refresh failed: ${it.javaClass.simpleName}") }
    }

    /** Pull refreshes the live view hierarchy and exposed models, not authenticated network traffic. */
    /** Pull only current visible controls and the current WebView DOM, never cross-page message caches. */
    private fun pullCardData() {
        runSafely {
            val scanned = InspectorTree.collect(activity)
            nodes = scanned
            QQInspectorCollectedControls.capture(activity, scanned)
            boxes.setNodes(nodes)
            QQInspectorLinks.scanVisibleWebDocuments(activity) { webDocument ->
                if (activity.isFinishing || activity.isDestroyed || parent == null) return@scanVisibleWebDocuments
                val cards = (scanned.flatMap { it.cardJsons } + webDocument.cards).distinct()
                val images = (scanned.flatMap { it.imageLinks } + webDocument.images).distinct()
                val imageControls = scanned.filter { it.view is ImageView || Regex("(image|picture|photo|avatar|thumbnail|picview)", RegexOption.IGNORE_CASE).containsMatchIn(it.className) }
                if (cards.isEmpty() && images.isEmpty() && imageControls.isEmpty()) {
                    showInspectorToast("当前页面暂未发现图片控件、图片直链或 JSON 数据")
                    buildToolbar()
                    return@scanVisibleWebDocuments
                }

                val latestRows = QQInspectorLinks.readAll()
                    .filter { it.optString("url") in images && QQInspectorLinks.isImageKind(it.optString("kind")) }
                    .groupBy { it.optString("url") }
                    .mapValues { (_, rows) -> rows.maxByOrNull { it.optLong("time") } }
                val combined = buildString {
                    append("当前页面图片直链（").append(images.size).append("）")
                    images.forEachIndexed { index, image ->
                        append("\n\n[").append(index + 1).append("] ").append(image)
                        val location = latestRows[image]?.optString("location").orEmpty()
                        if (location.isNotBlank()) append("\n出现位置：").append(location)
                    }
                    append("\n\n当前页面识别到图片控件（").append(imageControls.size).append("）")
                    imageControls.take(40).forEachIndexed { index, item ->
                        append("\n").append(index + 1).append(". ").append(item.className.substringAfterLast('.'))
                            .append(" · ").append(item.resourceId).append(" · ").append(item.width).append("×").append(item.height)
                    }
                    append("\n\n当前页面 JSON / Ark 卡片（").append(cards.size).append("）")
                    cards.forEachIndexed { index, json ->
                        append("\n\n--- 卡片 ").append(index + 1).append(" ---\n").append(json)
                    }
                }
                val body = TextView(activity).apply {
                    text = combined
                    textSize = 12.5f
                    setTextColor(TNTColors.ink)
                    setTextIsSelectable(true)
                    setHorizontallyScrolling(false)
                    breakStrategy = android.text.Layout.BREAK_STRATEGY_HIGH_QUALITY
                    setLineSpacing(dp(activity, 2).toFloat(), 1f)
                    setPadding(dp(activity, 16), dp(activity, 12), dp(activity, 16), dp(activity, 16))
                }
                val scroll = android.widget.ScrollView(activity).apply {
                    isFillViewport = false
                    addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                }
                AlertDialog.Builder(activity)
                    .setTitle("当前页面 · 图片 ${images.size} · JSON ${cards.size}")
                    .setView(scroll)
                    .setPositiveButton("复制全部") { _, _ -> copyText(activity, "当前页面图片与卡片数据", combined) }
                    .setNeutralButton("复制全部 JSON") { _, _ ->
                        if (cards.isEmpty()) showInspectorToast("当前页面没有识别到 JSON / Ark 卡片")
                        else copyText(activity, "当前页面 JSON / Ark 卡片", cards.joinToString("\n\n"))
                    }
                    .setNegativeButton("关闭", null)
                    .showInspectorStyled(activity, .88f)
                buildToolbar()
            }
        }
    }

    private fun saveCurrentLinks() {
        if (activity.isFinishing || activity.isDestroyed) return
        showInspectorToast("正在收集当前页面链接、图片和卡片数据…")

        // Each source is isolated: a failed WebView/Activity probe must not cancel the other sources.
        val bundleLinks = runCatching {
            TNTDirectLinkLab.grabAndStore(activity).all.map { it.url }
        }.onFailure {
            Logger.w("TNT save-page direct-link probe failed: ${it.javaClass.simpleName}")
        }.getOrDefault(emptyList())

        val activityLinks = runCatching { QQInspectorLinks.captureActivity(activity) }
            .onFailure {
                Logger.w("TNT save-page Activity probe failed: ${it.javaClass.simpleName}")
            }.getOrDefault(emptyList())

        val visibleNodes = runCatching { InspectorTree.collect(activity) }
            .onFailure {
                Logger.w("TNT save-page view-tree probe failed: ${it.javaClass.simpleName}")
            }.getOrDefault(emptyList())

        // QQ's internal browser often keeps the real URL on its WebView rather than
        // Activity.intent.data. Include that URL so "保存页面" records the page itself too.
        val intentUrl = activity.intent?.dataString.orEmpty()
        val currentUrl = QQInspectorLinks.currentPageUrl(activity).orEmpty()
        val parentUrl = currentUrl.takeIf { it.isNotBlank() }
            ?: intentUrl.takeIf { it.isNotBlank() }

        fun persistResults(web: QQInspectorLinks.WebDocumentResult, showResult: Boolean = true) {
            if (activity.isFinishing || activity.isDestroyed) return
            val links = (bundleLinks + activityLinks +
                listOf(intentUrl, currentUrl) +
                visibleNodes.flatMap { it.directLinks + it.links } +
                web.links).map { it.trim() }.filter { it.isNotBlank() }.distinct()

            val images = (visibleNodes.flatMap { it.imageLinks } + web.images)
                .map { it.trim() }.filter { it.isNotBlank() }.distinct()
            val cards = (visibleNodes.flatMap { it.cardJsons } + web.cards)
                .map { it.trim() }.filter { it.isNotBlank() }.distinct()

            val known = QQInspectorLinks.readAll().mapNotNull { row ->
                val url = row.optString("url")
                if (url.isBlank()) null else {
                    val kind = when {
                        QQInspectorLinks.isImageKind(row.optString("kind")) -> "IMAGE"
                        QQInspectorLinks.isCardJsonKind(row.optString("kind")) -> "CARD_JSON"
                        else -> "LINK"
                    }
                    "$kind|$url"
                }
            }.toMutableSet()

            var newLinks = 0
            var newImages = 0
            var newCards = 0
            fun save(kind: String, category: String, value: String, source: String, location: String = "") {
                val key = "$category|$value"
                if (value.isBlank() || !known.add(key)) return
                val full = category != "LINK"
                QQInspectorLinks.add(
                    kind, value, source,
                    full = full,
                    force = true,
                    parentUrl = parentUrl,
                    location = location.takeIf { it.isNotBlank() }
                )
                when (category) {
                    "IMAGE" -> newImages++
                    "CARD_JSON" -> newCards++
                    else -> newLinks++
                }
            }

            links.filterNot { candidate ->
                candidate in images || candidate in cards
            }.forEach { save("MANUAL_SAVE", "LINK", it, "手动保存当前页面") }

            images.forEach { url ->
                val location = web.imageLocations[url].orEmpty()
                save("MANUAL_SAVE_IMAGE", "IMAGE", url, "手动保存当前页面/图片", location)
            }
            cards.forEach { payload ->
                save("MANUAL_SAVE_CARD_JSON", "CARD_JSON", payload, "手动保存当前页面/卡片")
            }

            val total = QQInspectorLinks.readAll().size
            val detail = if (newLinks + newImages + newCards == 0) {
                "当前页面未发现新内容；已检查 ${visibleNodes.size} 个控件，历史共 ${total} 条"
            } else {
                "已保存当前页：链接 +$newLinks · 图片 +$newImages · 卡片 JSON +$newCards · 历史 $total"
            }
            if (showResult) showInspectorToast(detail)
        }

        // Persist local Activity/View results before waiting for asynchronous WebView JavaScript.
        // Some QQ browser pages never complete evaluateJavascript, so the baseline must not be lost.
        val emptyWebResult = QQInspectorLinks.WebDocumentResult(emptyList(), emptyList(), emptyList())
        persistResults(emptyWebResult, showResult = false)

        runCatching {
            QQInspectorLinks.scanVisibleWebDocuments(activity) { web ->
                persistResults(web)
            }
        }.onFailure {
            Logger.w("TNT save-page WebView scan failed: ${it.javaClass.simpleName}")
            persistResults(QQInspectorLinks.WebDocumentResult(emptyList(), emptyList(), emptyList()))
        }
    }

    /** 链接记录按图片直链 / 卡片 JSON / 跳转链接分类，同一内容合并显示捕获次数。 */
    private fun showLinkHistory() = showLinkCategories(QQInspectorLinks.readAll())

    private fun linkCategory(kind: String): String = when {
        QQInspectorLinks.isImageKind(kind) -> "图片直链"
        QQInspectorLinks.isCardJsonKind(kind) -> "卡片 JSON"
        else -> "跳转链接"
    }

    private fun showLinkCategories(rows: List<JSONObject>) {
        val categories = listOf("图片直链", "卡片 JSON", "跳转链接")
        val labels = categories.map { category ->
            val count = rows.count { linkCategory(it.optString("kind")) == category }
            "$category（$count 条记录）"
        }.toMutableList()
        labels.add("导出全部记录为 JSON")
        labels.add("清空全部链接记录（${rows.size}）")
        AlertDialog.Builder(activity)
            .setTitle("链接记录分类 · ${rows.size}")
            .setItems(labels.toTypedArray()) { _, which ->
                when (which) {
                    0, 1, 2 -> showGroupedLinks(rows.filter { linkCategory(it.optString("kind")) == categories[which] }, categories[which])
                    3 -> copyText(activity, "QQ链接记录", QQInspectorLinks.exportJson())
                    4 -> {
                        AlertDialog.Builder(activity).setTitle("清空链接记录？")
                            .setMessage("此操作只清除 TNT 本地保存的记录，不影响 QQ 聊天内容。")
                            .setPositiveButton("清空") { _, _ -> QQInspectorLinks.clear(); showInspectorToast("链接记录已清空") }
                            .setNegativeButton("取消", null).showInspectorStyled(context)
                    }
                }
            }
            .setNegativeButton("关闭", null)
            .showInspectorStyled(activity)
    }

    private fun showGroupedLinks(rows: List<JSONObject>, category: String) {
        if (rows.isEmpty()) {
            showInspectorToast("该分类暂无记录")
            return
        }
        val groups = rows.groupBy { it.optString("url") }
            .filterKeys { it.isNotBlank() }
            .entries.sortedByDescending { entry -> entry.value.maxOfOrNull { it.optLong("time") } ?: 0L }
        val format = SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault())
        val labels = groups.map { (url, events) ->
            val latest = events.maxByOrNull { it.optLong("time") }
            val display = latest?.optString("display", url).orEmpty().replace('\n', ' ')
            val location = latest?.optString("location").orEmpty()
            "${events.size} 次捕获 · ${display.take(120)}" +
                (if (category == "图片直链" && location.isNotBlank()) "\n出现位置：${location.take(84)}" else "") +
                "\n最近：${format.format(Date(latest?.optLong("time") ?: 0L))}"
        }.toTypedArray()
        AlertDialog.Builder(activity)
            .setTitle("$category · ${groups.size} 个不同内容")
            .setItems(labels) { _, which ->
                groups.getOrNull(which)?.let { (url, events) -> showLinkCaptureEvents(category, url, events) }
            }
            .setPositiveButton("导出本分类") { _, _ ->
                copyText(activity, category, JSONArray().apply { rows.forEach { put(JSONObject(it.toString())) } }.toString(2))
            }
            .setNegativeButton("返回") { _, _ -> showLinkCategories(QQInspectorLinks.readAll()) }
            .showInspectorStyled(activity)
    }

    private fun showLinkCaptureEvents(category: String, url: String, events: List<JSONObject>) {
        val sorted = events.sortedByDescending { it.optLong("time") }
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        val labels = sorted.map { row ->
            val time = format.format(Date(row.optLong("time")))
            val source = row.optString("source", "未知来源")
            val parent = row.optString("parentUrl")
            val location = row.optString("location")
            "$time\n来源：$source" +
                (if (category == "图片直链" && location.isNotBlank()) "\n出现位置：${location.take(100)}" else "") +
                if (parent.isNotBlank()) "\n上级：${QQInspectorLinks.mask(parent).take(120)}" else ""
        }.toTypedArray()
        AlertDialog.Builder(activity)
            .setTitle("$category · ${sorted.size} 次捕获")
            .setItems(labels) { _, which -> sorted.getOrNull(which)?.let { showLinkCaptureDetail(category, url, it) } }
            .setPositiveButton("复制完整内容") { _, _ -> copyText(activity, category, url) }
            .setNeutralButton("返回") { _, _ -> showGroupedLinks(QQInspectorLinks.readAll().filter { linkCategory(it.optString("kind")) == category }, category) }
            .setNegativeButton("关闭", null)
            .showInspectorStyled(activity)
    }

    private fun showLinkCaptureDetail(category: String, url: String, row: JSONObject) {
        val parent = row.optString("parentUrl").trim()
        val display = row.optString("display", url)
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(row.optLong("time")))
        val panel = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 18), dp(activity, 12), dp(activity, 18), dp(activity, 8))
        }
        fun textLine(value: String, heading: Boolean = false) {
            panel.addView(TextView(activity).apply {
                text = value
                textSize = if (heading) 14f else 12f
                setTextColor(if (heading) TNTColors.paperRaised else TNTColors.textMuted)
                setHorizontallyScrolling(false)
                breakStrategy = android.text.Layout.BREAK_STRATEGY_HIGH_QUALITY
                setLineSpacing(dp(activity, 2).toFloat(), 1f)
                setPadding(0, dp(activity, 5), 0, dp(activity, 5))
            })
        }
        fun actionButton(label: String, callback: () -> Unit) {
            val button = TextView(activity).apply {
                text = label
                textSize = 12.5f
                gravity = Gravity.CENTER
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                includeFontPadding = false
                setHorizontallyScrolling(false)
                setTextColor(TNTColors.ink)
                isClickable = true
                isFocusable = true
                elevation = dp(activity, 3).toFloat()
                background = GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT,
                    intArrayOf(TNTColors.accent, 0xFF1456A0.toInt())
                ).apply {
                    cornerRadius = dp(activity, 12).toFloat()
                    setStroke(dp(activity, 1), 0x995DD7FF.toInt())
                }
                setPadding(dp(activity, 12), 0, dp(activity, 12), 0)
                setOnClickListener {
                    animate().scaleX(0.97f).scaleY(0.97f).setDuration(75L).withEndAction {
                        animate().scaleX(1f).scaleY(1f).setDuration(125L).start()
                        callback()
                    }.start()
                }
            }
            panel.addView(button, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 46)).apply {
                topMargin = dp(activity, 7)
            })
        }
        textLine("捕获时间：$time")
        textLine("捕获来源：${row.optString("source", "未知来源")}")
        textLine("分类：$category")
        textLine("抓取到的链接", true)
        textLine(display)
        if (category == "图片直链") {
            val location = row.optString("location").ifBlank { "暂未记录具体控件坐标，可查看捕获来源：${row.optString("source")}" }
            textLine("图片所在位置", true)
            textLine(location)
            val preview = QQInspectorLinks.findImagePreview(url)
            if (preview != null) {
                panel.addView(ImageView(activity).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    adjustViewBounds = true
                    maxHeight = dp(activity, 220)
                    setImageDrawable(preview.constantState?.newDrawable()?.mutate() ?: preview)
                    contentDescription = "当前页面图片预览"
                    background = GradientDrawable().apply {
                        cornerRadius = dp(activity, 12).toFloat()
                        setColor(TNTColors.paperBright)
                        setStroke(dp(activity, 1), TNTColors.textMuted)
                    }
                    setPadding(dp(activity, 6), dp(activity, 6), dp(activity, 6), dp(activity, 6))
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 190)).apply {
                    topMargin = dp(activity, 8)
                    bottomMargin = dp(activity, 8)
                })
                textLine("预览来自当前页面已显示的图片控件；若页面已切换，则保留出现位置记录。")
            } else {
                textLine("当前页面已无法取得该图片控件的本地预览，仍可根据上面的来源与坐标定位。")
            }
        }
        textLine("上级界面链接", true)
        textLine(if (parent.isNotBlank()) QQInspectorLinks.mask(parent) else "未捕获到上级界面链接。该跳转可能没有可读取的来源 Activity / WebView URL。")
        if (display != url) textLine("提示：展示内容已隐藏部分签名参数，实际跳转和复制使用完整链接。")
        actionButton(if (QQInspectorLinks.isImageKind(row.optString("kind"))) "打开图片链接" else "跳转打开链接") {
            if (QQInspectorLinks.isImageKind(row.optString("kind"))) openHistoryUrl(url, preferQQ = false)
            else confirmHistoryOpen(url)
        }
        if (parent.isNotBlank()) {
            actionButton("打开上级界面链接") { showParentLink(parent) }
            actionButton("复制上级界面链接") { copyText(activity, "上级界面链接", parent) }
        }
        actionButton("复制抓取链接") { copyText(activity, category, url) }
        val scroll = android.widget.ScrollView(activity).apply {
            addView(panel)
            alpha = 0f
            translationY = dp(activity, 14).toFloat()
        }
        AlertDialog.Builder(activity)
            .setTitle("链接捕获详情")
            .setView(scroll)
            .setNegativeButton("关闭", null)
            .showInspectorStyled(activity)
        scroll.animate().alpha(1f).translationY(0f).setDuration(220L)
            .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
    }

    private fun showParentLink(parentUrl: String) {
        AlertDialog.Builder(activity)
            .setTitle("上级页面链接")
            .setMessage(QQInspectorLinks.mask(parentUrl) + "\n\n此链接是在捕获目标跳转时记录的来源页面。")
            .setPositiveButton("复制上级链接") { _, _ -> copyText(activity, "上级页面链接", parentUrl) }
            .setNeutralButton("优先在 QQ 中打开") { _, _ -> openHistoryUrl(parentUrl, preferQQ = true) }
            .setNegativeButton("关闭", null)
            .showInspectorStyled(activity)
    }

    private fun showLinkRow(row: JSONObject?) {
        if (row == null) return
        showLinkCaptureDetail(linkCategory(row.optString("kind")), row.optString("url"), row)
    }

    private fun confirmHistoryOpen(url: String) {
        AlertDialog.Builder(activity)
            .setTitle("确认在 QQ 中打开？")
            .setMessage("网页链接会优先通过 QQ 内置浏览器打开；QQ Scheme 会保留原协议交给 QQ/TIM 处理，无法接管时再回退到系统浏览器。\n\n$url\n\n请确认链接来源可信。")
            .setPositiveButton("确认跳转") { _, _ -> openHistoryUrl(url, preferQQ = true) }
            .setNegativeButton("取消", null)
            .showInspectorStyled(activity)
    }

    /**
     * Ordinary web links go through QQ's mqqapi://forward/url in-app browser.
     * QQ-specific schemes are sent unchanged to their native handlers.
     */
    private fun openHistoryUrl(url: String, preferQQ: Boolean): Boolean {
        val result = QQInspectorNavigation.open(activity, url, preferQQBrowser = preferQQ)
        showInspectorToast(result.message)
        if (!result.opened) Logger.w("TNT link navigation failed: ${result.message}")
        return result.opened
    }

    private fun searchControls() {
        val input = EditText(activity).apply {
            hint = "输入类名片段或资源 ID 关键词"
            setSingleLine(true)
            textSize = 14f
            setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10))
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle("快速查找控件")
            .setMessage("只匹配控件类名和资源 ID，不搜索聊天文本。")
            .setView(input)
            .setNegativeButton("取消", null)
            .setPositiveButton("搜索", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val query = input.text?.toString()?.trim().orEmpty()
                if (query.isBlank()) {
                    input.error = "请输入类名或资源 ID 关键词"
                    return@setOnClickListener
                }
                dialog.dismiss()
                showControlSearchResults(query)
            }
        }
        dialog.show()
        dialog.window?.let { window ->
            val metrics = activity.resources.displayMetrics
            window.setBackgroundDrawable(GradientDrawable().apply {
                cornerRadius = dp(activity, 18).toFloat()
                setColor(TNTColors.paperBright)
                setStroke(dp(activity, 1), TNTColors.paperLine.toInt())
            })
            window.setLayout(
                (metrics.widthPixels * .92f).toInt().coerceAtMost(dp(activity, 500)),
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            window.setSoftInputMode(
                android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE or
                    android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            )
        }
    }

    private fun showControlSearchResults(query: String) {
        val matches = nodes.filter {
            it.className.contains(query, ignoreCase = true) ||
                it.resourceId.contains(query, ignoreCase = true)
        }.take(180)
        if (matches.isEmpty()) {
            showInspectorToast("没有找到匹配的控件：$query")
            return
        }
        val labels = matches.mapIndexed { index, node ->
            "${index + 1}. ${node.className.substringAfterLast('.').take(56)}\n" +
                "${node.resourceId.take(62)} · ${node.width}×${node.height} · ${node.area}px²"
        }.toTypedArray()
        AlertDialog.Builder(activity)
            .setTitle("查找结果 · ${matches.size} 个")
            .setItems(labels) { _, which ->
                matches.getOrNull(which)?.let { runSafely { showNode(it) } }
            }
            .setPositiveButton("刷新后重新查找") { _, _ ->
                refresh()
                searchControls()
            }
            .setNegativeButton("关闭", null)
            .showInspectorStyled(activity)
    }

    private fun showList() {
        if (nodes.isEmpty()) {
            AlertDialog.Builder(activity)
                .setTitle("全部控件")
                .setMessage("当前页面还没有控件记录。请先扫描当前页面，或刷新控件树。")
                .setPositiveButton("立即扫描") { _, _ -> scanCurrentPage() }
                .setNegativeButton("关闭", null)
                .showInspectorStyled(activity)
            return
        }

        val allNodes = nodes.toList()
        val filtered = ArrayList<InspectorNode>()
        var selectedCategory = "全部"
        val categories = listOf("全部", "图片", "文字", "容器", "可点击", "其他")
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 12), dp(activity, 8), dp(activity, 12), dp(activity, 8))
        }
        val search = EditText(activity).apply {
            hint = "搜索控件类名或资源 ID"
            setSingleLine(true)
            textSize = 14f
            setTextColor(TNTColors.ink)
            setHintTextColor(TNTColors.textMuted)
            setPadding(dp(activity, 12), dp(activity, 9), dp(activity, 12), dp(activity, 9))
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 10).toFloat()
                setColor(TNTColors.paperBright)
                setStroke(dp(activity, 1), TNTColors.paperLine)
            }
        }
        root.addView(search, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 46)
        ))

        val chipScroll = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val chipRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(activity, 9), 0, dp(activity, 8))
        }
        chipScroll.addView(chipRow, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        root.addView(chipScroll)

        val countLabel = TextView(activity).apply {
            textSize = 11f
            setTextColor(TNTColors.textMuted)
            setPadding(dp(activity, 2), 0, 0, dp(activity, 7))
        }
        root.addView(countLabel)

        val emptyLabel = TextView(activity).apply {
            text = "没有符合条件的控件"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(TNTColors.textMuted)
            visibility = View.GONE
        }
        val list = android.widget.ListView(activity).apply {
            divider = android.graphics.drawable.ColorDrawable(TNTColors.paperLine)
            dividerHeight = dp(activity, 1)
            clipToPadding = false
            setPadding(0, dp(activity, 2), 0, dp(activity, 2))
            overScrollMode = View.OVER_SCROLL_NEVER
            cacheColorHint = TNTColors.paper
            setBackgroundColor(TNTColors.paper)
        }
        val listHeight = (activity.resources.displayMetrics.heightPixels * .48f)
            .toInt().coerceAtLeast(dp(activity, 260))
        root.addView(list, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, listHeight
        ))
        root.addView(emptyLabel, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 110)
        ))

        fun categoryMatches(node: InspectorNode, category: String): Boolean = when (category) {
            "图片" -> node.view is ImageView || node.imageLinks.isNotEmpty()
            "文字" -> node.view is TextView && node.view !is EditText
            "容器" -> node.view is ViewGroup
            "可点击" -> node.clickable || node.view.isClickable || node.view.isLongClickable
            "其他" -> node.view !is ImageView && node.imageLinks.isEmpty() &&
                (node.view !is TextView || node.view is EditText) &&
                node.view !is ViewGroup && !node.clickable && !node.view.isClickable
            else -> true
        }

        // Cache each preview for the lifetime of this dialog. ListView may request the same
        // row repeatedly while scrolling; re-drawing complex QQ views on every bind causes jank.
        val previewCache = WeakHashMap<View, Bitmap>()
        fun previewFor(node: InspectorNode): Bitmap? {
            val view = node.view
            previewCache[view]?.let { return it }
            val bitmap = runCatching {
                if (view.width <= 0 || view.height <= 0 || !view.isAttachedToWindow) return@runCatching null
                val edge = dp(activity, 58).coerceAtLeast(48)
                val scale = min(1f, edge.toFloat() / max(view.width, view.height).toFloat())
                val width = (view.width * scale).toInt().coerceAtLeast(1)
                val height = (view.height * scale).toInt().coerceAtLeast(1)
                val preview = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(preview)
                canvas.drawColor(TNTColors.paperBright)
                canvas.scale(scale, scale)
                view.draw(canvas)
                preview
            }.getOrNull()
            if (bitmap != null) previewCache[view] = bitmap
            return bitmap
        }

        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = filtered.size
            override fun getItem(position: Int): InspectorNode = filtered[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val node = getItem(position)
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(activity, 8), dp(activity, 8), dp(activity, 8), dp(activity, 8))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(activity, 10).toFloat()
                        setColor(TNTColors.paperBright)
                    }
                }
                val thumb = ImageView(activity).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setImageBitmap(previewFor(node) ?: run {
                        val edge = dp(activity, 58).coerceAtLeast(48)
                        Bitmap.createBitmap(edge, edge, Bitmap.Config.ARGB_8888).also { bitmap ->
                            val canvas = Canvas(bitmap)
                            canvas.drawColor(TNTColors.paperRaised)
                            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                color = TNTColors.accent
                                textAlign = Paint.Align.CENTER
                                typeface = android.graphics.Typeface.create("sans-serif-black", android.graphics.Typeface.BOLD)
                                textSize = edge * .34f
                            }
                            val glyph = when {
                                node.view is ImageView || node.imageLinks.isNotEmpty() -> "▧"
                                node.view is TextView && node.view !is EditText -> "T"
                                node.view is ViewGroup -> "▦"
                                else -> "V"
                            }
                            canvas.drawText(glyph, edge / 2f, edge * .62f, paint)
                        }
                    })
                    background = GradientDrawable().apply {
                        cornerRadius = dp(activity, 8).toFloat()
                        setColor(TNTColors.paperRaised)
                        setStroke(dp(activity, 1), TNTColors.paperLine)
                    }
                    contentDescription = "控件缩略图"
                }
                row.addView(thumb, LinearLayout.LayoutParams(
                    dp(activity, 58), dp(activity, 58)
                ).apply { marginEnd = dp(activity, 11) })

                val textColumn = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                }
                textColumn.addView(TextView(activity).apply {
                    text = node.className.substringAfterLast('.')
                    textSize = 13f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(TNTColors.ink)
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                })
                textColumn.addView(TextView(activity).apply {
                    text = node.resourceId.takeIf { it != "NO_ID" } ?: "无资源 ID"
                    textSize = 10f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
                    setTextColor(TNTColors.textMuted)
                    setPadding(0, dp(activity, 3), 0, 0)
                })
                textColumn.addView(TextView(activity).apply {
                    val kind = when {
                        node.view is ImageView || node.imageLinks.isNotEmpty() -> "图片"
                        node.view is TextView && node.view !is EditText -> "文字"
                        node.view is ViewGroup -> "容器"
                        else -> "控件"
                    }
                    text = "$kind · ${node.width}×${node.height} · ${if (node.clickable || node.view.isClickable) "可点击" else "普通"}"
                    textSize = 10f
                    maxLines = 1
                    setTextColor(TNTColors.textMuted)
                    setPadding(0, dp(activity, 3), 0, 0)
                })
                row.addView(textColumn, LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                ))
                row.addView(TextView(activity).apply {
                    text = "›"
                    textSize = 22f
                    setTextColor(TNTColors.accent)
                    setPadding(dp(activity, 7), 0, dp(activity, 3), 0)
                })
                return row
            }
        }
        list.adapter = adapter

        fun refresh() {
            val needle = search.text?.toString()?.trim()?.lowercase().orEmpty()
            filtered.clear()
            allNodes.forEach { node ->
                val searchable = (node.className + " " + node.resourceId).lowercase()
                if (categoryMatches(node, selectedCategory) && (needle.isBlank() || searchable.contains(needle))) {
                    filtered.add(node)
                }
            }
            adapter.notifyDataSetChanged()
            countLabel.text = "显示 ${filtered.size} / ${allNodes.size} 个控件 · 点选可查看详情"
            list.visibility = if (filtered.isEmpty()) View.GONE else View.VISIBLE
            emptyLabel.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
        }

        fun renderChips() {
            chipRow.removeAllViews()
            categories.forEach { category ->
                val active = selectedCategory == category
                chipRow.addView(TextView(activity).apply {
                    text = category
                    textSize = 11f
                    gravity = Gravity.CENTER
                    setTextColor(if (active) TNTColors.paperBright else TNTColors.ink)
                    setPadding(dp(activity, 13), dp(activity, 7), dp(activity, 13), dp(activity, 7))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(activity, 30).toFloat()
                        setColor(if (active) TNTColors.ink else TNTColors.paperRaised)
                        setStroke(dp(activity, 1), if (active) TNTColors.ink else TNTColors.paperLine)
                    }
                    setOnClickListener {
                        selectedCategory = category
                        renderChips()
                        refresh()
                    }
                }, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = dp(activity, 6) })
            }
        }
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = refresh()
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })
        list.setOnItemClickListener { _, _, position, _ ->
            filtered.getOrNull(position)?.let {
                runSafely {
                    showNode(it)
                }
            }
        }
        renderChips()
        refresh()

        AlertDialog.Builder(activity)
            .setTitle("全部控件 · ${allNodes.size} 个")
            .setView(root)
            .setNegativeButton("关闭", null)
            .showInspectorStyled(activity, .90f)
    }

    private fun showCollectedControls(target: View?) {
        val records = QQInspectorCollectedControls.all()
        if (records.isEmpty()) {
            AlertDialog.Builder(activity)
                .setTitle("控件收集库")
                .setMessage("收集库暂时为空。扫描或刷新当前页面后，遇到的可见控件会自动收录。")
                .setPositiveButton("立即扫描") { _, _ -> scanCurrentPage() }
                .setNegativeButton("关闭", null)
                .showInspectorStyled(activity)
            return
        }
        fun kindLabel(record: JSONObject): String = when (record.optString("kind")) {
            "IMAGE" -> "图片"
            "TEXT" -> "文字"
            "CONTAINER" -> "容器"
            else -> "控件"
        }

        val list = android.widget.ListView(activity).apply {
            divider = android.graphics.drawable.ColorDrawable(TNTColors.paperLine)
            dividerHeight = dp(activity, 1)
            setPadding(0, dp(activity, 2), 0, dp(activity, 2))
            clipToPadding = false
        }
        list.adapter = object : android.widget.BaseAdapter() {
            override fun getCount(): Int = records.size
            override fun getItem(position: Int): JSONObject = records[position]
            override fun getItemId(position: Int): Long = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val record = getItem(position)
                val row = LinearLayout(activity).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(activity, 10), dp(activity, 8), dp(activity, 10), dp(activity, 8))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(activity, 14).toFloat()
                        setColor(TNTColors.paperBright)
                        setStroke(dp(activity, 1), TNTColors.paperLine)
                    }
                }
                val thumbnail = ImageView(activity).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    contentDescription = "控件缩略图：" + record.optString("title")
                    background = GradientDrawable().apply {
                        cornerRadius = dp(activity, 10).toFloat()
                        setColor(TNTColors.paper)
                        setStroke(dp(activity, 1), TNTColors.paperLine)
                    }
                    setPadding(dp(activity, 2), dp(activity, 2), dp(activity, 2), dp(activity, 2))
                }
                val preview = QQInspectorCollectedControls.decodePreview(record)
                if (preview != null) {
                    thumbnail.setImageBitmap(preview)
                } else {
                    // Older records were captured before thumbnails were always stored.
                    val tint = if (record.optBoolean("hasBackgroundColor")) record.optInt("backgroundColor")
                    else TNTColors.paperRaised
                    thumbnail.background = GradientDrawable().apply {
                        cornerRadius = dp(activity, 10).toFloat()
                        setColor(tint)
                        setStroke(dp(activity, 1), TNTColors.paperLine)
                    }
                }
                row.addView(thumbnail, LinearLayout.LayoutParams(dp(activity, 56), dp(activity, 56)).apply {
                    marginEnd = dp(activity, 10)
                })
                val caption = record.optString("textContent").replace('\n', ' ').take(38)
                val column = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
                column.addView(TextView(activity).apply {
                    text = "[" + kindLabel(record) + "] " + record.optString("title").take(44)
                    textSize = 13f
                    setTextColor(TNTColors.ink)
                    setSingleLine(true)
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                val meta = record.optString("class").substringAfterLast('.') + " · " +
                    record.optInt("width") + "×" + record.optInt("height")
                column.addView(TextView(activity).apply {
                    text = if (caption.isBlank()) meta else meta + " · " + caption
                    textSize = 11f
                    setTextColor(TNTColors.textMuted)
                    setSingleLine(true)
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                row.addView(column, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                return row
            }
        }
        list.setOnItemClickListener { _, _, position, _ ->
            records.getOrNull(position)?.let { showCollectedControlDetail(it, target) }
        }
        val listHeight = dp(activity, (records.size.coerceIn(1, 6) * 78).coerceIn(140, 420))
        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 12), dp(activity, 4), dp(activity, 12), dp(activity, 4))
            addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, listHeight))
        }
        AlertDialog.Builder(activity)
            .setTitle("控件收集库 · " + records.size + " 条")
            .setView(container)
            .setNeutralButton("清空收集库") { _, _ ->
                val count = QQInspectorCollectedControls.clear()
                buildToolbar()
                showInspectorToast("已清空本地控件收集库，共删除 " + count + " 条")
            }
            .setNegativeButton("关闭", null)
            .showInspectorStyled(activity, .88f)
    }

    private fun showCollectedControlDetail(record: JSONObject, target: View?) {
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 14), dp(activity, 10), dp(activity, 14), dp(activity, 12))
        }
        val preview = QQInspectorCollectedControls.decodePreview(record)
        if (preview != null) {
            content.addView(ImageView(activity).apply {
                setImageBitmap(preview)
                scaleType = ImageView.ScaleType.FIT_CENTER
                adjustViewBounds = true
                background = GradientDrawable().apply {
                    cornerRadius = dp(activity, 12).toFloat()
                    setColor(TNTColors.paper)
                    setStroke(dp(activity, 1), 0x887F7767.toInt())
                }
                setPadding(dp(activity, 4), dp(activity, 4), dp(activity, 4), dp(activity, 4))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 160)))
        }
        val backgroundLabel = if (record.optBoolean("hasBackgroundColor")) {
            "#%08X".format(record.optInt("backgroundColor"))
        } else record.optString("backgroundClass").ifBlank { "无可读取的纯色背景" }
        val textColorLabel = if (record.optBoolean("hasTextColor")) {
            "#%08X".format(record.optInt("textColor"))
        } else "无"
        val imageLinks = record.optJSONArray("imageLinks") ?: JSONArray()
        val links = record.optJSONArray("links") ?: JSONArray()
        val jsonRows = record.optJSONArray("json") ?: JSONArray()
        val message = buildString {
            append("类型：").append(record.optString("kind"))
            append("\n控件：").append(record.optString("class"))
            append("\n资源 ID：").append(record.optString("resource"))
            append("\n父级：").append(record.optString("parent"))
            append("\n尺寸：").append(record.optInt("width")).append(" × ").append(record.optInt("height"))
            append("\n背景：").append(backgroundLabel)
            append("\n透明度：").append(record.optDouble("alpha"))
            append("\n文字颜色：").append(textColorLabel)
            if (record.optBoolean("hasText")) {
                append("\n文字大小：").append(record.optDouble("textSizePx")).append(" px")
                append("\n\n内容：\n").append(record.optString("textContent"))
            }
            append("\n\n图片直链：")
            append(if (imageLinks.length() == 0) "未暴露直链" else "\n" + (0 until imageLinks.length()).joinToString("\n") { imageLinks.optString(it) })
            append("\n\n链接：")
            append(if (links.length() == 0) "无" else "\n" + (0 until links.length()).joinToString("\n") { links.optString(it) })
            append("\n\nJSON：")
            append(if (jsonRows.length() == 0) "无" else "\n" + (0 until jsonRows.length()).joinToString("\n\n") { jsonRows.optString(it).take(2400) })
            append("\n\n遇见次数：").append(record.optInt("seenCount"))
        }
        content.addView(TextView(activity).apply {
            text = message
            textSize = 12f
            setTextColor(TNTColors.ink)
            setTextIsSelectable(true)
            setHorizontallyScrolling(false)
            setLineSpacing(dp(activity, 2).toFloat(), 1f)
            setPadding(0, dp(activity, 10), 0, 0)
        })
        val scroll = android.widget.ScrollView(activity).apply {
            addView(content, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle("控件样本 · " + record.optString("title"))
            .setView(scroll)
            .setPositiveButton(if (target != null) "应用到当前控件" else "选择目标控件") { _, _ ->
                if (target != null && target.parent != null) {
                    val changed = QQInspectorCollectedControls.applyTemplate(target, record)
                    val saved = QQInspectorPersistentControls.save(activity, target)
                    refresh()
                    showInspectorToast(
                        if (changed > 0 && saved) "自定义控件已应用 " + changed + " 项样式并保存；仍可用控件改变和位置控制继续修改"
                        else if (changed > 0) "样式已应用 " + changed + " 项，但无法稳定持久定位此控件"
                        else "没有兼容的样式项目可应用；图片只支持 ImageView，文字只支持 TextView"
                    )
                } else {
                    pendingCollectedRecord = JSONObject(record.toString())
                    pendingControlAction = null
                    positionEditTarget = null
                    boxes.setEditTarget(null)
                    boxes.setPickAnyControl(true)
                    pickMode = true
                    multiSelect = false
                    boxes.setMultiSelect(false)
                    boxes.setPickMode(true)
                    buildToolbar()
                    showInspectorToast("已选中样本，请在当前页面点击要替换样式的目标控件")
                }
            }
            .setNeutralButton("删除样本") { _, _ ->
                QQInspectorCollectedControls.delete(record.optString("id"))
                buildToolbar()
                showInspectorToast("已从本地收集库删除该样本")
            }
            .setNegativeButton("返回", null)
            .create()
        dialog.show()
        dialog.applyTNTDialogSkin(activity, maxWidthDp = 480, maxHeightFraction = .78f)
    }

    private fun showNode(node: InspectorNode) {
        // Merge image and control views that occupy substantially the same visible rectangle.
        // QQ often wraps an image in a clickable message/card container; selecting either layer
        // should expose both records instead of making the user guess which nested view to tap.
        val peers = nodes.filter { candidate ->
            val left = max(node.bounds.left, candidate.bounds.left)
            val top = max(node.bounds.top, candidate.bounds.top)
            val right = min(node.bounds.right, candidate.bounds.right)
            val bottom = min(node.bounds.bottom, candidate.bounds.bottom)
            val intersection = (right - left).coerceAtLeast(0).toLong() *
                (bottom - top).coerceAtLeast(0).toLong()
            val smaller = min(node.area, candidate.area).coerceAtLeast(1L)
            candidate === node || intersection.toDouble() / smaller.toDouble() >= 0.78
        }.distinctBy { it.view }
        val controlLinks = peers.flatMap { it.directLinks }.distinct()
        val imageLinks = peers.flatMap { it.imageLinks }.distinct()
        val cardJsons = peers.flatMap { it.cardJsons }.distinct()
        val pageLinks = peers.flatMap { peer ->
            peer.links.filterNot { it in peer.directLinks || it in peer.imageLinks }
        }.distinct()
        val links = (controlLinks + pageLinks).distinct()
        val message = buildString {
            append(if (peers.any { it.view is ImageView || it.imageLinks.isNotEmpty() }) "图片 + 控件合并详情" else "控件详情")
            append("\n选中视图：").append(node.className)
            append("\n资源 ID：").append(node.resourceId)
            if (peers.size > 1) {
                append("\n\n同一框范围内合并了 ").append(peers.size).append(" 个视图：")
                peers.forEachIndexed { index, peer ->
                    append("\n").append(index + 1).append(". ")
                        .append(peer.className.substringAfterLast('.'))
                        .append(" · ").append(peer.width).append("×").append(peer.height)
                        .append(if (peer.view is ImageView || peer.imageLinks.isNotEmpty()) " · 图片" else " · 控件")
                }
            }
            append("\n屏幕坐标：").append(node.bounds.left).append(",")
                .append(node.bounds.top).append(" - ")
                .append(node.bounds.right).append(",").append(node.bounds.bottom)
            append("\n尺寸：").append(node.width).append(" × ").append(node.height)
            append("\n面积：").append(node.area).append(" px²")
            append("\n层级深度：").append(node.depth)
            append("\n透明度：").append(node.alpha)
            append("\n可点击：").append(node.clickable)
            append(" · 长按：").append(node.longClickable)
            append("\n可聚焦：").append(node.focusable)
            append(" · 启用：").append(node.enabled)
            append("\n子控件数：").append(node.childCount)
            append("\nviewInfo：").append(node.view.toString().take(900))
            append("\n\n控件自身链接：")
            append(if (controlLinks.isEmpty()) "无" else "\n" + controlLinks.take(8).joinToString("\n"))
            append("\n\n当前 Activity / WebView 页面链接：")
            append(if (pageLinks.isEmpty()) "无" else "\n" + pageLinks.take(8).joinToString("\n"))
            if (imageLinks.isNotEmpty()) {
                append("\n\n图片直链：\n").append(imageLinks.take(12).joinToString("\n"))
            } else if (peers.any { it.view is ImageView }) {
                append("\n\n图片：已识别图片控件，但 QQ 未向当前视图暴露可用直链。")
            }
            if (cardJsons.isNotEmpty()) {
                append("\n\nArk / 卡片 JSON：已识别 ").append(cardJsons.size).append(" 份结构数据")
                append("\n").append(cardJsons.first().take(1800))
            } else append("\n\nArk / 卡片 JSON：当前视图未暴露可识别的卡片结构")
            append("\n\n控件文本默认隐藏；仅在你明确确认后读取。")
        }

        val actions = mutableListOf("复制控件信息", "保存本消息气泡")
        if (cardJsons.isNotEmpty()) {
            actions.add("复制 Ark 卡片 JSON")
            if (cardJsons.size > 1) cardJsons.indices.forEach { actions.add("复制卡片 JSON ${it + 1}") }
        }
        if (peers.size > 1) actions.add("选择同一图层全部控件")
        if (canModify(node)) {
            actions.add("隐藏此控件")
            actions.add("强制移除此控件（可恢复）")
            actions.add("交换位置")
            actions.add("顶替此控件")
            actions.add("位置控制")
            actions.add("控件改变")
            actions.add("自定义控件（从收集库替换）")
            actions.add(if (QQInspectorGeometry.hasSameClassFollow(node.view)) "取消同类跟随" else "同类跟随")
            if (node.view.isEnabled) actions.add("禁用此控件")
            if (node.resourceId != "NO_ID") {
                actions.add("持续隐藏（重进 QQ 仍生效）")
                actions.add("持续禁用（重进 QQ 仍生效）")
            }
        }
        links.forEachIndexed { index, _ ->
            actions.add("复制链接 ${index + 1}")
            actions.add("跳转链接 ${index + 1}（需确认）")
        }
        imageLinks.forEachIndexed { index, _ ->
            actions.add("复制图片直链 ${index + 1}")
            actions.add("打开图片 ${index + 1}（需确认）")
        }
        val canReadText = node.view is TextView &&
            node.view !is EditText &&
            node.view.transformationMethod !is PasswordTransformationMethod
        if (canReadText) actions.add("读取此控件文本（可能包含聊天内容）")

        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(activity, 16), dp(activity, 12), dp(activity, 16), dp(activity, 12))
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 16).toFloat()
                setColor(TNTColors.paperBright)
                setStroke(dp(activity, 1), 0x887F7767.toInt())
            }
        }
        val detailText = TextView(activity).apply {
            text = message
            textSize = 14f
            setTextColor(TNTColors.ink)
            setLineSpacing(dp(activity, 3).toFloat(), 1.08f)
            setHorizontallyScrolling(false)
            breakStrategy = android.text.Layout.BREAK_STRATEGY_HIGH_QUALITY
            setPadding(dp(activity, 10), dp(activity, 10), dp(activity, 10), dp(activity, 14))
            background = GradientDrawable().apply {
                cornerRadius = dp(activity, 12).toFloat()
                setColor(0x22F54510.toInt())
                setStroke(dp(activity, 1), 0x887F7767.toInt())
            }
            setTextIsSelectable(true)
        }
        // Use one vertical scroller for the entire detail panel. Nested ScrollViews
        // trapped gestures inside the fixed-height text preview.
        content.addView(detailText, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        if (peers.size > 1) {
            content.addView(TextView(activity).apply { text = "同一图层控件（点击单项查看详情）"; textSize = 13f; setTextColor(TNTColors.textSecondary); setPadding(0, dp(activity, 10), 0, dp(activity, 4)) })
            peers.forEachIndexed { index, peer ->
                content.addView(TextView(activity).apply {
                    text = "${index + 1}. ${peer.className.substringAfterLast('.')} · ${peer.width}×${peer.height}  ›"
                    textSize = 13f; setTextColor(TNTColors.ink); setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10))
                    background = GradientDrawable().apply { cornerRadius = dp(activity, 8).toFloat(); setColor(TNTColors.paper) }
                    setOnClickListener { showNode(peer) }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }
        val wholeScroll = android.widget.ScrollView(activity).apply {
            isFillViewport = false
            addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(if (peers.any { it.view is ImageView || it.imageLinks.isNotEmpty() }) "图片与控件详情" else "控件详情")
            .setView(wholeScroll)
            .setNegativeButton("关闭", null)
            .create()
        actions.forEach { actionLabel ->
            val actionButton = TextView(activity).apply {
                text = actionLabel
                textSize = 13f
                setTextColor(TNTColors.ink)
                gravity = Gravity.CENTER_VERTICAL
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                includeFontPadding = false
                setHorizontallyScrolling(false)
                setPadding(dp(activity, 14), dp(activity, 13), dp(activity, 14), dp(activity, 13))
                background = GradientDrawable().apply {
                    cornerRadius = dp(activity, 9).toFloat()
                    setColor(0x22F54510.toInt())
                    setStroke(dp(activity, 1), 0x887F7767.toInt())
                }
                isClickable = true
                setOnClickListener {
                    val which = actions.indexOf(actionLabel)
                    dialog.dismiss()
                    runSafely {
                when (actions[which]) {
                    "复制控件信息" -> copyText(activity, "QQ控件", nodeJson(node).toString(2))
                    "保存本消息气泡" -> TNTBubbleLibrary.saveFromMessageView(activity, node.view)
                    "复制 Ark 卡片 JSON" -> copyText(activity, "Ark 卡片 JSON", cardJsons.firstOrNull().orEmpty())
                    "选择同一图层全部控件" -> {
                        multiSelect = true; pickMode = true; boxes.setPickMode(true); boxes.setMultiSelect(true)
                        boxes.setSelectedViews(peers.map { it.view })
                        showInspectorToast("已选中同一图层 ${peers.size} 个控件")
                        buildToolbar()
                    }
                    "隐藏此控件" -> {
                        if (canModify(node) && InspectorControlState.hide(node.view)) {
                            if (node.view.id != View.NO_ID) InspectorControlState.addPersistentRule(activity, node.view, "hide")
                            showInspectorToast("控件已隐藏；关闭探测器后仍保持隐藏，可在探测界面点“恢复控件”还原")
                            refresh()
                        } else showInspectorToast("此控件当前不可隐藏")
                    }
                    "强制移除此控件（可恢复）" -> {
                        if (canModify(node)) {
                            val ruleSaved = node.view.id != View.NO_ID &&
                                InspectorControlState.addPersistentRule(activity, node.view, "remove")
                            if (InspectorControlState.hide(node.view)) {
                                showInspectorToast(if (ruleSaved) "控件已移除；关闭探测器后仍保持移除，可在探测界面恢复" else "控件已隐藏；无资源 ID，跨页面持久恢复能力有限")
                            refresh()
                            } else showInspectorToast("此控件当前不可移除")
                        } else showInspectorToast("此控件当前不可移除")
                    }
                    "交换位置" -> startControlSelection(node.view, "swap")
                    "顶替此控件" -> startControlSelection(node.view, "replace")
                    "位置控制" -> startPositionControl(node)
                    "自定义控件（从收集库替换）" -> showCollectedControls(node.view)
                    "控件改变" -> QQInspectorStyleEditor.show(activity, node.view) { changed ->
                        val persisted = QQInspectorPersistentControls.save(activity, node.view)
                        refresh()
                        showInspectorToast(
                            when {
                                changed <= 0 -> "未应用样式修改"
                                persisted -> "已应用 $changed 项修改，并已保存到本地"
                                else -> "已应用 $changed 项修改；控件结构暂时无法唯一定位，页面重建后不保证自动恢复，可开启同类跟随同步同组控件"
                            }
                        )
                    }
                    "同类跟随" -> {
                        val count = QQInspectorGeometry.enableSameClassFollow(node.view)
                        val persisted = count >= 0 && QQInspectorPersistentControls.save(activity, node.view)
                        buildToolbar()
                        showInspectorToast(
                            when {
                                count < 0 -> "无法为此控件建立同类跟随"
                                persisted -> "同类跟随已开启：当前同步 $count 个控件，后续新控件自动应用；规则已保存，离开页面再进入仍会恢复"
                                else -> "同类跟随已在当前页面开启，但控件结构无法稳定保存；离开页面后可能需要重新开启"
                            }
                        )
                    }
                    "取消同类跟随" -> {
                        val restored = QQInspectorGeometry.cancelSameClassFollow(node.view)
                        val persisted = QQInspectorPersistentControls.save(activity, node.view)
                        buildToolbar()
                        showInspectorToast(
                            if (persisted) "已取消同类跟随并还原 $restored 个控件；所选控件原有修改仍会保留"
                            else "已取消同类跟随，并还原跟随控件 $restored 个；所选控件自身设置保留"
                        )
                    }
                    "禁用此控件" -> {
                        if (canModify(node) && InspectorControlState.disable(node.view)) {
                            showInspectorToast("控件已临时禁用，点“恢复控件”可还原")
                            refresh()
                        } else showInspectorToast("此控件当前不可禁用")
                    }
                    "持续隐藏（重进 QQ 仍生效）" -> {
                        val saved = InspectorControlState.addPersistentRule(activity, node.view, "hide")
                        val applied = saved && InspectorControlState.hide(node.view)
                        showInspectorToast(if (applied) "持续隐藏规则已保存" else "规则保存或应用失败")
                        refresh()
                    }
                    "持续禁用（重进 QQ 仍生效）" -> {
                        val saved = InspectorControlState.addPersistentRule(activity, node.view, "disable")
                        val applied = saved && InspectorControlState.disable(node.view)
                        showInspectorToast(if (applied) "持续禁用规则已保存" else "规则保存或应用失败")
                        refresh()
                    }
                    "读取此控件文本（可能包含聊天内容）" -> {
                        AlertDialog.Builder(activity)
                            .setTitle("读取此控件文本？")
                            .setMessage("文本可能包含私聊内容、群消息、昵称或其他个人信息。仅在你确认当前页面内容可以读取时继续。")
                            .setPositiveButton("确认读取") { _, _ ->
                                val text = (node.view as? TextView)?.text?.toString().orEmpty().take(600)
                                AlertDialog.Builder(activity)
                                    .setTitle("控件文本（最多600字符）")
                                    .setMessage(if (text.isBlank()) "（空）" else text)
                                    .setPositiveButton("复制") { _, _ -> copyText(activity, "QQ控件文本", text) }
                                    .setNegativeButton("关闭", null)
                                    .showInspectorStyled(activity)
                            }
                            .setNegativeButton("不读取", null)
                            .showInspectorStyled(activity)
                    }
                    else -> {
                        val label = actions[which]
                        val copyLink = Regex("^复制链接 (\\d+)$").matchEntire(label)?.groupValues?.get(1)?.toIntOrNull()
                        val openLink = Regex("^跳转链接 (\\d+)（需确认）$").matchEntire(label)?.groupValues?.get(1)?.toIntOrNull()
                        val copyImage = Regex("^复制图片直链 (\\d+)$").matchEntire(label)?.groupValues?.get(1)?.toIntOrNull()
                        val copyCard = Regex("^复制卡片 JSON (\\d+)$").matchEntire(label)?.groupValues?.get(1)?.toIntOrNull()
                        val openImage = Regex("^打开图片 (\\d+)（需确认）$").matchEntire(label)?.groupValues?.get(1)?.toIntOrNull()
                        when {
                            copyLink != null -> links.getOrNull(copyLink - 1)?.let { copyText(activity, "QQ链接", it) }
                            openLink != null -> links.getOrNull(openLink - 1)?.let { confirmOpenLink(it, "页面链接") }
                            copyImage != null -> imageLinks.getOrNull(copyImage - 1)?.let { copyText(activity, "QQ图片直链", it) }
                            copyCard != null -> cardJsons.getOrNull(copyCard - 1)?.let { copyText(activity, "Ark 卡片 JSON", it) }
                            openImage != null -> imageLinks.getOrNull(openImage - 1)?.let { confirmOpenLink(it, "图片直链") }
                        }
                    }
                }
                    }
                }
            }
            content.addView(actionButton, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(activity, 6) })
        }
        dialog.show()
        dialog.window?.let { window ->
            window.setBackgroundDrawable(GradientDrawable().apply {
                cornerRadius = dp(activity, 22).toFloat()
                setColor(TNTColors.paperBright)
                setStroke(dp(activity, 1), TNTColors.paperLine.toInt())
            })
            window.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            val attrs = window.attributes
            attrs.dimAmount = 0.22f
            window.attributes = attrs
            val metrics = activity.resources.displayMetrics
            val maxWidth = (metrics.widthPixels * .94f).toInt().coerceAtMost(dp(activity, 520))
            val maxHeight = (metrics.heightPixels * .88f).toInt().coerceAtMost(dp(activity, 760))
            window.setLayout(maxWidth, maxHeight)
            window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }

    private fun confirmOpenLink(url: String, label: String) {
        AlertDialog.Builder(activity)
            .setTitle(if (label == "图片直链") "打开图片直链？" else "优先在 QQ 中打开？")
            .setMessage("$label：\n$url\n\n普通网页链接优先通过 QQ 内置浏览器打开；QQ Scheme 则保留原协议交给 QQ/TIM 处理。")
            .setPositiveButton("确认跳转") { _, _ -> openHistoryUrl(url, preferQQ = label != "图片直链") }
            .setNegativeButton("取消", null)
            .showInspectorStyled(activity)
    }

    private fun nodeJson(node: InspectorNode) = JSONObject()
        .put("class", node.className)
        .put("resourceId", node.resourceId)
        .put("bounds", JSONArray(listOf(node.bounds.left, node.bounds.top, node.bounds.right, node.bounds.bottom)))
        .put("width", node.width)
        .put("height", node.height)
        .put("area", node.area)
        .put("depth", node.depth)
        .put("clickable", node.clickable)
        .put("longClickable", node.longClickable)
        .put("focusable", node.focusable)
        .put("enabled", node.enabled)
        .put("alpha", node.alpha.toDouble())
        .put("childCount", node.childCount)
        .put("viewInfo", node.view.toString().take(900))
        .put("directLinks", JSONArray(node.directLinks))
        .put("imageLinks", JSONArray(node.imageLinks))
        .put("arkCardJson", JSONArray(node.cardJsons))
        .put("pageAndControlLinks", JSONArray(node.links))

    private fun copyTree() {
        val array = JSONArray()
        nodes.forEach { array.put(nodeJson(it)) }
        copyText(activity, "QQ控件树", JSONObject().put("count", nodes.size).put("nodes", array).toString(2))
    }

    private fun disableFeature() {
        runSafely {
            positionEditTarget?.let {
                QQInspectorGeometry.finishEditing(it)
                QQInspectorPersistentControls.save(activity, it)
            }
            QQInspectorRuntime.setPanelOpen(false)
            ConfigManager.getDefaultConfig().edit()
                .putBoolean(Constants.PrekXXX + "抓取区/控件探测器", false)
                .apply()
            QQInspectorRuntime.detach(activity)
            showInspectorToast("控件探测器已停用，可在 TNT 设置中重新开启")
        }
    }

    private fun close() {
        QQInspectorRuntime.setPanelOpen(false)
        positionEditTarget?.let {
            QQInspectorGeometry.finishEditing(it)
            QQInspectorPersistentControls.save(activity, it)
        }
        pendingControlAction = null
        pendingCollectedRecord = null
        positionEditTarget = null
        boxes.setPickAnyControl(false)
        boxes.setEditTarget(null)
        (parent as? ViewGroup)?.removeView(this)
        QQInspectorRuntime.attach(activity)
    }

    companion object {
        fun open(activity: Activity) {
            if (activity.isFinishing || activity.isDestroyed) return
            QQInspectorRuntime.setPanelOpen(true)
            runCatching {
                val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
                val alreadyOpen = (0 until root.childCount).any { root.getChildAt(it) is InspectorOverlay }
                if (alreadyOpen) return
                val entry = root.findViewWithTag<View>(QQInspectorRuntimeEntryTag)
                if (entry != null) root.removeView(entry)
                val initialNodes = runCatching { InspectorTree.collect(activity) }
                    .onFailure { Logger.e("TNT inspector initial scan failed", it) }
                    .getOrDefault(emptyList())
                QQInspectorCollectedControls.capture(activity, initialNodes)
                val overlay = InspectorOverlay(activity, root, initialNodes)
                root.addView(overlay, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }.onFailure {
                Logger.e("TNT inspector open failed", it)
                Toast.makeText(activity, "控件探测器打开失败：${it.javaClass.simpleName}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private class InspectorBoxLayer(context: Context) : View(context) {
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TNTColors.accent
            style = Paint.Style.STROKE
            strokeWidth = dp(context, 1).toFloat()
        }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xDDF54510.toInt()
            style = Paint.Style.FILL
        }
        private val numberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TNTColors.ink
            textSize = dp(context, 10).toFloat()
        }
        private var nodes: List<InspectorNode> = emptyList()
        private var drawnNodes: List<InspectorNode> = emptyList()
        private var pressedNode: InspectorNode? = null
        private var onSelected: ((InspectorNode) -> Unit)? = null
        private var pickMode = false
        private var pickAnyControl = false
        private var multiSelect = false
        private var editTarget: View? = null
        private var editMode = false
        private var editDragging = false
        private var editResizing = false
        private var editResizeLeft = false
        private var editResizeTop = false
        private var editLastRawX = 0f
        private var editLastRawY = 0f
        private var onEditFinished: (() -> Unit)? = null
        private val editHandlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFFFC857.toInt()
            style = Paint.Style.FILL
        }
        private val selectedViews = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<View, Boolean>())
        private var onSelectionChanged: ((Set<View>) -> Unit)? = null
        private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var scanProgress = 0f
        private var scanAnimator: ValueAnimator? = null
        fun animateScan(onFinished: () -> Unit) {
            scanAnimator?.cancel()
            scanProgress = 0f
            scanAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1050L
                addUpdateListener { scanProgress = it.animatedValue as Float; invalidate() }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    private var cancelled = false
                    override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        scanProgress = 0f
                        invalidate()
                        if (!cancelled) onFinished()
                    }
                })
                start()
            }
        }
        fun setMultiSelect(enabled: Boolean) { multiSelect = enabled; invalidate(); onSelectionChanged?.invoke(selectedViews.toSet()) }
        fun setOnSelectionChanged(listener: (Set<View>) -> Unit) { onSelectionChanged = listener }
        fun setSelectedViews(views: Collection<View>) { selectedViews.clear(); selectedViews.addAll(views); invalidate(); onSelectionChanged?.invoke(selectedViews.toSet()) }

        fun setPickMode(enabled: Boolean) {
            pickMode = enabled
            isClickable = enabled || editMode
            isFocusable = enabled || editMode
            pressedNode = null
        }

        fun setPickAnyControl(enabled: Boolean) {
            if (pickAnyControl == enabled) return
            pickAnyControl = enabled
            // Rebuild the hit-test/draw list immediately; invalidation alone would
            // leave the previous clickable-only subset in place.
            setNodes(nodes)
        }

        fun setEditTarget(target: View?) {
            editTarget = target
            editMode = target != null
            editDragging = false
            isClickable = pickMode || editMode
            isFocusable = pickMode || editMode
            invalidate()
        }

        fun setOnEditFinished(listener: () -> Unit) {
            onEditFinished = listener
        }

        fun containsEditPoint(target: View, screenX: Int, screenY: Int): Boolean =
            QQInspectorGeometry.currentBounds(target)?.contains(screenX, screenY) == true

        fun hasPickableNode(screenX: Int, screenY: Int): Boolean =
            hitNode(screenX, screenY) != null

        fun setNodes(value: List<InspectorNode>) {
            nodes = value
            val minArea = (dp(context, 9) * dp(context, 9)).toLong()
            drawnNodes = value.filter {
                it.view === editTarget || (it.area >= minArea && (pickAnyControl ||
                    it.view is ImageView || it.clickable || it.longClickable ||
                    it.directLinks.isNotEmpty() || it.imageLinks.isNotEmpty() || (it.focusable && it.childCount == 0)))
            }.take(if (pickAnyControl) 180 else 120)
            invalidate()
        }

        fun setOnNodeSelected(listener: (InspectorNode) -> Unit) {
            onSelected = listener
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val location = IntArray(2)
            getLocationOnScreen(location)
            val screenLeft = location[0]
            val screenTop = location[1]
            if (scanProgress > 0f && scanProgress <= 1f) {
                val y = height * scanProgress
                val band = dp(context, 68).toFloat()
                sweepPaint.style = Paint.Style.FILL
                sweepPaint.color = 0x33F54510
                canvas.drawRect(0f, y - band, width.toFloat(), y, sweepPaint)
                sweepPaint.color = 0x887F7767.toInt()
                sweepPaint.strokeWidth = dp(context, 2).toFloat()
                canvas.drawLine(0f, y, width.toFloat(), y, sweepPaint)
            }
            drawnNodes.forEachIndexed { index, node ->
                val current = if (node.view === editTarget) QQInspectorGeometry.currentBounds(node.view) else null
                val currentBounds = current ?: node.bounds
                val rect = RectF(
                    (currentBounds.left - screenLeft).toFloat(),
                    (currentBounds.top - screenTop).toFloat(),
                    (currentBounds.right - screenLeft).toFloat(),
                    (currentBounds.bottom - screenTop).toFloat()
                )
                val selected = node.view in selectedViews
                borderPaint.color = when { selected -> TNTColors.accentWarm; node.view is ImageView || node.imageLinks.isNotEmpty() -> TNTColors.accent; else -> TNTColors.accent }
                if (selected) {
                    borderPaint.style = Paint.Style.FILL; borderPaint.alpha = 55
                    canvas.drawRect(rect, borderPaint)
                    borderPaint.style = Paint.Style.STROKE; borderPaint.alpha = 255
                    borderPaint.strokeWidth = dp(context, 2).toFloat()
                } else { borderPaint.style = Paint.Style.STROKE; borderPaint.strokeWidth = dp(context, 1).toFloat() }
                canvas.drawRect(rect, borderPaint)
                if (rect.width() >= dp(context, 28) && rect.height() >= dp(context, 18)) {
                    val label = (index + 1).toString()
                    val textWidth = numberPaint.measureText(label)
                    val labelRect = RectF(rect.left, rect.top, rect.left + textWidth + dp(context, 8), rect.top + dp(context, 15))
                    canvas.drawRoundRect(labelRect, dp(context, 3).toFloat(), dp(context, 3).toFloat(), labelPaint)
                    canvas.drawText(label, labelRect.left + dp(context, 4), labelRect.bottom - dp(context, 4).toFloat(), numberPaint)
                }
            }
            editTarget?.let { target ->
                QQInspectorGeometry.currentBounds(target)?.let { bounds ->
                    val rect = RectF(
                        (bounds.left - screenLeft).toFloat(),
                        (bounds.top - screenTop).toFloat(),
                        (bounds.right - screenLeft).toFloat(),
                        (bounds.bottom - screenTop).toFloat()
                    )
                    borderPaint.style = Paint.Style.STROKE
                    borderPaint.color = 0xFFFFC857.toInt()
                    borderPaint.strokeWidth = dp(context, 2).toFloat()
                    borderPaint.pathEffect = android.graphics.DashPathEffect(floatArrayOf(dp(context, 7).toFloat(), dp(context, 4).toFloat()), 0f)
                    canvas.drawRoundRect(rect, dp(context, 5).toFloat(), dp(context, 5).toFloat(), borderPaint)
                    borderPaint.pathEffect = null
                    val handle = dp(context, 7).toFloat()
                    listOf(
                        rect.left to rect.top, rect.right to rect.top,
                        rect.left to rect.bottom, rect.right to rect.bottom
                    ).forEach { (hx, hy) -> canvas.drawCircle(hx, hy, handle, editHandlePaint) }
                }
            }
        }

        private fun hitNode(x: Int, y: Int): InspectorNode? =
            drawnNodes.asSequence()
                .filter { it.bounds.contains(x, y) }
                .minWithOrNull(compareBy<InspectorNode> { it.area }.thenByDescending { it.depth })

        private fun handleEditTouch(event: MotionEvent): Boolean {
            val target = editTarget ?: return false
            val bounds = QQInspectorGeometry.currentBounds(target) ?: return false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val x = event.rawX.toInt()
                    val y = event.rawY.toInt()
                    if (!bounds.contains(x, y)) return false
                    editDragging = true
                    val corner = dp(context, 26)
                    val nearLeft = x <= bounds.left + corner
                    val nearRight = x >= bounds.right - corner
                    val nearTop = y <= bounds.top + corner
                    val nearBottom = y >= bounds.bottom - corner
                    editResizeLeft = nearLeft && !nearRight
                    editResizeTop = nearTop && !nearBottom
                    editResizing = (nearLeft || nearRight) && (nearTop || nearBottom)
                    editLastRawX = event.rawX
                    editLastRawY = event.rawY
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!editDragging) return false
                    val dx = (event.rawX - editLastRawX).toInt()
                    val dy = (event.rawY - editLastRawY).toInt()
                    if (dx != 0 || dy != 0) {
                        if (editResizing) {
                            val widthDelta = if (editResizeLeft) -dx else dx
                            val heightDelta = if (editResizeTop) -dy else dy
                            QQInspectorGeometry.resizeBy(target, widthDelta, heightDelta)
                            if (editResizeLeft || editResizeTop) {
                                QQInspectorGeometry.moveBy(
                                    target,
                                    if (editResizeLeft) dx else 0,
                                    if (editResizeTop) dy else 0
                                )
                            }
                        } else {
                            QQInspectorGeometry.moveBy(target, dx, dy)
                        }
                        editLastRawX = event.rawX
                        editLastRawY = event.rawY
                        invalidate()
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    if (!editDragging) return false
                    editDragging = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    onEditFinished?.invoke()
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    editDragging = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    return false
                }
            }
            return editDragging
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (editMode) return handleEditTouch(event)
            if (!pickMode) {
                pressedNode = null
                return false
            }
            val location = IntArray(2)
            getLocationOnScreen(location)
            val x = (location[0] + event.x).toInt()
            val y = (location[1] + event.y).toInt()
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pressedNode = hitNode(x, y)
                    return pressedNode != null
                }
                MotionEvent.ACTION_MOVE -> return pressedNode != null
                MotionEvent.ACTION_CANCEL -> {
                    pressedNode = null
                    return false
                }
                MotionEvent.ACTION_UP -> {
                    val down = pressedNode
                    pressedNode = null
                    if (down != null) {
                        val up = hitNode(x, y)
                        if (up != null && up.view === down.view) {
                            if (multiSelect) {
                                if (!selectedViews.add(down.view)) selectedViews.remove(down.view)
                                invalidate(); onSelectionChanged?.invoke(selectedViews.toSet())
                            } else {
                                selectedViews.clear()
                                selectedViews.add(down.view)
                                invalidate()
                                onSelectionChanged?.invoke(selectedViews.toSet())
                                onSelected?.invoke(down)
                            }
                        }
                        return true
                    }
                    return false
                }
            }
            return pressedNode != null
        }
    }
}


private const val QQInspectorRuntimeEntryTag = "tnt.qq.inspector.entry"

private fun dp(context: Context, value: Int): Int =
    (value * context.resources.displayMetrics.density + 0.5f).toInt()

/**
 * Small local-only URL store and hooks. Query values with credential-like names are redacted.
 * No request headers, body, response body, chat packet, or login key is accessed.
 */
internal object QQInspectorLinks {
    private const val STORAGE_KEY = "tnt_qq_inspector_links_v4"
    private const val MAX_ROWS = 300
    private val lock = Any()
    private val recent = LinkedHashMap<String, Long>()
    private const val FEATURE_KEY = "抓取区/控件探测器"

    private fun enabled(): Boolean = runCatching {
        ConfigManager.getDefaultConfig().getBooleanOrFalse(Constants.PrekXXX + FEATURE_KEY)
    }.getOrDefault(false)

    fun install(classLoader: ClassLoader) {
        hookActivityNavigation()
        hookWebViews(classLoader)
    }

    private fun extractIntent(intent: android.content.Intent?, source: String, parentUrl: String? = null): List<String> {
        if (intent == null) return emptyList()
        val found = LinkedHashSet<String>()
        intent.dataString?.let { raw ->
            add("ACTIVITY_INTENT", raw, source, parentUrl = parentUrl)
            sanitize(raw)?.let(found::add)
        }
        val extras = runCatching { intent.extras }.getOrNull()
        if (extras != null) {
            runCatching {
                extras.keySet().take(80).forEach { key ->
                    if (!Regex("(url|link|scheme|jump|web|target|path|redirect)", RegexOption.IGNORE_CASE).containsMatchIn(key)) return@forEach
                    val value = extras.get(key) as? String ?: return@forEach
                    val candidate = value.trim()
                    if (looksLikeLink(candidate)) {
                        add("ACTIVITY_EXTRA", candidate, "$source:$key", parentUrl = parentUrl)
                        sanitize(candidate)?.let(found::add)
                    }
                }
            }
        }
        return found.toList()
    }

    fun captureActivity(activity: Activity): List<String> {
        if (!enabled()) return emptyList()
        val found = LinkedHashSet<String>()
        val historyEntries = ArrayList<LinkEntry>(128)
        val parentUrl = currentPageUrl(activity)
        found.addAll(extractIntent(activity.intent, activity.javaClass.simpleName, parentUrl))
        val root = runCatching { activity.findViewById<ViewGroup>(android.R.id.content) }.getOrNull()
        var inspected = 0
        fun walk(view: View) {
            if (inspected++ > 1200) return
            if (view is InspectorOverlay || view.tag == "tnt.qq.inspector.entry") return
            if (view.visibility != View.VISIBLE || view.alpha <= 0.03f) return
            val className = view.javaClass.name
            val webViewLike = view is WebView ||
                className.contains("webview", ignoreCase = true) ||
                className.contains("x5", ignoreCase = true)
            if (webViewLike) {
                listOf("getUrl", "getOriginalUrl", "getCurrentUrl", "getWebUrl").forEach { name ->
                    val raw = runCatching {
                        view.javaClass.methods.firstOrNull { it.name == name && it.parameterTypes.isEmpty() }
                            ?.invoke(view)?.toString()
                    }.getOrNull()
                    if (!raw.isNullOrBlank()) {
                        historyEntries.add(LinkEntry("ACTIVITY_WEBVIEW", raw, activity.javaClass.simpleName + "/" + className, parentUrl = parentUrl))
                        sanitize(raw)?.let(found::add)
                    }
                }
            }
            fun inspectVisibleValue(rawValue: String?, source: String) {
                val content = rawValue?.trim().orEmpty()
                if (content.isBlank() || content.length > 120_000) return
                extractUrls(content).take(20).forEach { url ->
                    historyEntries.add(LinkEntry("VIEW_TEXT", url, activity.javaClass.simpleName + "/$className/$source", parentUrl = parentUrl))
                    sanitize(url)?.let(found::add)
                }
                if ((content.startsWith("{") || content.startsWith("[")) && content.length >= 8) {
                    val isJson = validateCardPayload(content) != null
                    val looksLikeCard = InspectorReflectionCache.matches(
                        content,
                        "(ark|appid|jumpUrl|qqdocurl|schema|share|meta|prompt|title.*url|url.*title)"
                    )
                    if (isJson && looksLikeCard) {
                        historyEntries.add(
                            LinkEntry("CARD_JSON_VIEW", content, activity.javaClass.simpleName + "/$className/$source",
                                full = true, parentUrl = parentUrl)
                        )
                    }
                }
            }
            inspectVisibleValue(view.contentDescription?.toString(), "contentDescription")
            inspectVisibleValue(view.tag?.toString(), "tag")
            inspectUrlModel(view.tag, "$className.tag") { value, source ->
                val raw = (value as? String)?.trim().orEmpty()
                if (looksLikeLink(raw)) {
                    historyEntries.add(LinkEntry("VIEW_MODEL_LINK", raw, "$className/$source", parentUrl = parentUrl))
                    sanitize(raw)?.let(found::add)
                }
            }
            if (view is TextView && view !is EditText) {
                val content = runCatching { view.text?.toString() }.getOrNull()
                // Parse visible text only; never read EditText/input fields automatically.
                if (!content.isNullOrBlank() && content.length in 8..8000) inspectVisibleValue(content, "text")
            }
            if (view is ViewGroup) {
                for (i in 0 until view.childCount) walk(view.getChildAt(i))
            }
        }
        root?.let(::walk)
        addBatch(historyEntries)
        return found.toList()
    }

    data class WebDocumentResult(
        val links: List<String>,
        val images: List<String>,
        val cards: List<String>,
        val imageLocations: Map<String, String> = emptyMap()
    )

    /**
     * Read-only DOM scan for the currently visible WebView/X5 pages.
     * It reads visible anchors/images and JSON data scripts only; it never reads cookies,
     * localStorage, request bodies, arbitrary page globals, or executes page-provided code.
     */
    fun scanVisibleWebDocuments(activity: Activity, onComplete: (WebDocumentResult) -> Unit) {
        val root = runCatching { activity.findViewById<ViewGroup>(android.R.id.content) }.getOrNull()
        if (root == null) {
            onComplete(WebDocumentResult(emptyList(), emptyList(), emptyList()))
            return
        }

        val webViews = ArrayList<View>()
        var visited = 0
        fun walk(view: View) {
            if (visited++ >= 2400 || webViews.size >= 12) return
            if (view is InspectorOverlay || view.tag == "tnt.qq.inspector.entry") return
            if (view.visibility != View.VISIBLE || view.alpha <= 0.03f || !view.isShown) return
            val className = view.javaClass.name
            if (view is WebView || className.contains("webview", true) || className.contains("x5", true)) {
                webViews.add(view)
            }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    if (webViews.size >= 12) break
                    walk(view.getChildAt(index))
                }
            }
        }
        walk(root)
        if (webViews.isEmpty()) {
            onComplete(WebDocumentResult(emptyList(), emptyList(), emptyList()))
            return
        }

        val links = LinkedHashSet<String>()
        val images = LinkedHashSet<String>()
        val imageLocations = LinkedHashMap<String, String>()
        val cards = LinkedHashSet<String>()
        val remaining = java.util.concurrent.atomic.AtomicInteger(webViews.size)
        val completed = java.util.concurrent.atomic.AtomicBoolean(false)
        val handler = android.os.Handler(activity.mainLooper)
        val pageUrl = currentPageUrl(activity)

        fun finish() {
            if (!completed.compareAndSet(false, true)) return
            val result = synchronized(links) {
                WebDocumentResult(links.toList(), images.toList(), cards.toList(), imageLocations.toMap())
            }
            if (activity.isFinishing || activity.isDestroyed) return
            activity.runOnUiThread { onComplete(result) }
        }

        handler.postDelayed({ finish() }, 4200L)

        val script = """
            (function() {
              try {
                const visible = (e) => {
                  const r = e.getBoundingClientRect();
                  const st = window.getComputedStyle(e);
                  return r.width > 0 && r.height > 0 && st.display !== 'none' &&
                    st.visibility !== 'hidden' && Number(st.opacity || 1) > 0.02;
                };
                const unique = (items) => Array.from(new Set(items.filter(Boolean))).slice(0, 240);
                const linkNodes = Array.from(document.querySelectorAll(
                  'a[href],area[href],[data-url],[data-href],[data-jump-url],[data-scheme],[data-link],[data-target]'
                )).filter(visible).slice(0, 240);
                const resolveUrl = (value) => {
                  if (!value) return '';
                  try { return new URL(String(value).trim(), document.baseURI).href; }
                  catch (_) { return String(value).trim(); }
                };
                const urls = unique(linkNodes.map(e => resolveUrl(
                  e.href || e.getAttribute('data-url') || e.getAttribute('data-href') ||
                  e.getAttribute('data-jump-url') || e.getAttribute('data-scheme') ||
                  e.getAttribute('data-link') || e.getAttribute('data-target') || ''
                )));
                const images = [];
                const addImage = (url, e, kind) => {
                  if (!url || images.length >= 240) return;
                  const r = e && e.getBoundingClientRect ? e.getBoundingClientRect() :
                    {left:0,top:0,width:0,height:0};
                  images.push({
                    url: resolveUrl(url),
                    x: Math.round(r.left + window.scrollX),
                    y: Math.round(r.top + window.scrollY),
                    width: Math.round(r.width),
                    height: Math.round(r.height),
                    alt: ((e && (e.alt || e.getAttribute('aria-label'))) || kind || '').slice(0, 80)
                  });
                };
                Array.from(document.querySelectorAll(
                  'img[src],img[srcset],img[data-src],img[data-original],img[data-lazy-src],source[src],source[srcset],video[poster],svg image'
                )).filter(visible).slice(0, 180).forEach(e => {
                  const srcset = e.getAttribute('srcset') || '';
                  const srcsetUrls = srcset.split(',').map(x => x.trim().split(/\s+/)[0]).filter(Boolean);
                  addImage(e.currentSrc || e.src || e.getAttribute('data-src') ||
                    e.getAttribute('data-original') || e.getAttribute('data-lazy-src') ||
                    e.getAttribute('poster') || e.getAttribute('href') ||
                    e.getAttribute('xlink:href') || srcsetUrls[0], e, 'img');
                  srcsetUrls.slice(0, 4).forEach(url => addImage(url, e, 'srcset'));
                });
                Array.from(document.querySelectorAll('*')).slice(0, 1600).filter(visible).slice(0, 900).forEach(e => {
                  const bg = window.getComputedStyle(e).backgroundImage || '';
                  const matches = bg.match(/url\((?:&quot;|['"])?([^'")]+)(?:&quot;|['"])?\)/g) || [];
                  matches.slice(0, 4).forEach(m => {
                    const u = m.replace(/^url\((?:&quot;|['"])?/,'').replace(/(?:&quot;|['"])?\)$/,'');
                    addImage(u, e, 'css-background');
                  });
                });
                try {
                  const resources = performance.getEntriesByType('resource') || [];
                  resources.filter(r => r.initiatorType === 'img' ||
                    /\.(png|jpe?g|gif|webp|bmp|avif|heic|svg)(?:[?#]|$)/i.test(r.name))
                    .slice(0, 180).forEach(r => addImage(r.name, null, 'resource'));
                } catch (_) {}
                const dataNodes = Array.from(document.querySelectorAll(
                  'script[type*="json"],[data-ark],[data-card-json],[data-json],[data-payload],pre'
                )).slice(0, 80);
                const jsons = dataNodes.map(e =>
                  e.textContent || e.getAttribute('data-ark') ||
                  e.getAttribute('data-card-json') || e.getAttribute('data-json') ||
                  e.getAttribute('data-payload') || ''
                ).filter(v => v.length >= 8 && v.length <= 64000)
                  .filter(v => /^\s*[\[{]/.test(v));
                return JSON.stringify({
                  links: urls,
                  images: images.slice(0, 240),
                  cards: unique(jsons).slice(0, 80)
                });
              } catch (_) {
                return JSON.stringify({ links: [], images: [], cards: [] });
              }
            })();
        """.trimIndent()

        webViews.forEach { webView ->
            val done = java.util.concurrent.atomic.AtomicBoolean(false)
            fun completeOne() {
                if (!done.compareAndSet(false, true)) return
                if (remaining.decrementAndGet() <= 0) finish()
            }

            val callbackMethod = runCatching {
                webView.javaClass.methods.firstOrNull { method ->
                    method.name == "evaluateJavascript" &&
                        method.parameterTypes.size == 2 &&
                        method.parameterTypes[0] == String::class.java &&
                        method.parameterTypes[1].isInterface
                }
            }.getOrNull()

            if (callbackMethod == null) {
                completeOne()
                return@forEach
            }

            val callbackType = callbackMethod.parameterTypes[1]
            val callback = runCatching {
                java.lang.reflect.Proxy.newProxyInstance(
                    callbackType.classLoader,
                    arrayOf(callbackType)
                ) { proxy, method, args ->
                    when (method.name) {
                        "onReceiveValue" -> {
                            try {
                                val returned = args?.firstOrNull()?.toString().orEmpty()
                                val payload = runCatching {
                                    when (val parsed = org.json.JSONTokener(returned).nextValue()) {
                                        is String -> parsed
                                        else -> parsed.toString()
                                    }
                                }.getOrDefault(returned)
                                val document = runCatching { JSONObject(payload) }.getOrNull()
                                if (document != null) {
                                    val source = "WebView DOM · ${webView.javaClass.simpleName}"
                                    val domEntries = ArrayList<LinkEntry>()
                                    val urlRows = document.optJSONArray("links") ?: JSONArray()
                                    for (i in 0 until urlRows.length()) {
                                        val raw = urlRows.optString(i).trim()
                                        if (sanitize(raw) != null && synchronized(links) { links.add(raw) }) {
                                            domEntries.add(LinkEntry("WEBVIEW_DOM", raw, source, parentUrl = pageUrl))
                                        }
                                    }
                                    val imageRows = document.optJSONArray("images") ?: JSONArray()
                                    for (i in 0 until imageRows.length()) {
                                        val item = imageRows.optJSONObject(i)
                                        val raw = (item?.optString("url") ?: imageRows.optString(i)).trim()
                                        val normalized = normalizeImageUrl(raw) ?: continue
                                        val location = if (item != null) {
                                            "WebView 坐标：${item.optInt("x")},${item.optInt("y")} · " +
                                                "尺寸：${item.optInt("width")}×${item.optInt("height")}" +
                                                item.optString("alt").takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                                        } else {
                                            "WebView 页面中的可见图片元素"
                                        }
                                        if (synchronized(images) {
                                                imageLocations[normalized] = location
                                                images.add(normalized)
                                            }) {
                                            domEntries.add(
                                                LinkEntry("IMAGE_DOM", normalized, source, full = true,
                                                    parentUrl = pageUrl, location = location)
                                            )
                                        }
                                    }
                                    val cardRows = document.optJSONArray("cards") ?: JSONArray()
                                    for (i in 0 until cardRows.length()) {
                                        val raw = cardRows.optString(i).trim()
                                        val validated = validateCardPayload(raw) ?: continue
                                        if (synchronized(cards) { cards.add(validated) }) {
                                            domEntries.add(LinkEntry("CARD_JSON_DOM", validated, source, full = true, parentUrl = pageUrl))
                                            extractUrls(validated).forEach { candidate ->
                                                if (sanitize(candidate) != null && synchronized(links) { links.add(candidate) }) {
                                                    domEntries.add(LinkEntry("CARD_JSON_LINK", candidate, source, parentUrl = pageUrl))
                                                }
                                            }
                                        }
                                    }
                                    addBatch(domEntries)
                                }
                            } catch (error: Throwable) {
                                Logger.w("TNT WebView DOM callback failed: ${error.javaClass.simpleName}")
                            } finally {
                                completeOne()
                            }
                            null
                        }
                        "hashCode" -> System.identityHashCode(proxy)
                        "equals" -> proxy === args?.firstOrNull()
                        "toString" -> "TNTWebDocumentCallback(${webView.javaClass.simpleName})"
                        else -> when (method.returnType) {
                            java.lang.Boolean.TYPE -> false
                            java.lang.Integer.TYPE -> 0
                            java.lang.Long.TYPE -> 0L
                            java.lang.Float.TYPE -> 0f
                            java.lang.Double.TYPE -> 0.0
                            java.lang.Short.TYPE -> 0.toShort()
                            java.lang.Byte.TYPE -> 0.toByte()
                            java.lang.Character.TYPE -> '\u0000'
                            else -> null
                        }
                    }
                }
            }.getOrNull()

            if (callback == null) {
                completeOne()
            } else {
                webView.post {
                    runCatching { callbackMethod.invoke(webView, script, callback) }
                        .onFailure { completeOne() }
                }
            }
        }
    }

    private fun looksLikeLink(raw: String): Boolean {
        val scheme = runCatching { Uri.parse(raw).scheme?.lowercase(Locale.ROOT) }.getOrNull()
        return scheme in setOf("http", "https", "intent", "mqq", "mqqapi", "mqqwpa", "qqdocurl", "qq", "tim", "tencent")
    }

    fun currentPageUrl(activity: Activity): String? = runCatching {
        var found: String? = null

        fun probe(view: View) {
            if (found != null) return
            if (view is WebView || view.javaClass.name.contains("webview", true) ||
                view.javaClass.name.contains("x5", true) || view.javaClass.name.contains("tweb", true)) {
                val raw = runCatching {
                    view.javaClass.methods.firstOrNull { it.name == "getUrl" && it.parameterTypes.isEmpty() }
                        ?.invoke(view)?.toString()
                }.getOrNull()
                val url = raw?.takeIf { sanitize(it) != null } ?: runCatching {
                    listOf("getOriginalUrl", "getCurrentUrl", "getWebUrl").firstNotNullOfOrNull { name ->
                        view.javaClass.methods.firstOrNull { it.name == name && it.parameterTypes.isEmpty() }
                            ?.invoke(view)?.toString()?.takeIf { sanitize(it) != null }
                    }
                }.getOrNull()
                if (url != null) found = url
            }
        }

        fun walk(view: View, depth: Int) {
            if (found != null || depth > 40) return
            probe(view)
            if (found == null && view is ViewGroup) {
                for (i in 0 until minOf(view.childCount, 80)) walk(view.getChildAt(i), depth + 1)
            }
        }

        // The page can live in a popup / floating window, not only inside the activity content.
        activity.findViewById<ViewGroup>(android.R.id.content)?.let { walk(it, 0) }
        if (found == null) {
            runCatching {
                val cls = Class.forName("android.view.WindowManagerGlobal")
                val instance = cls.getMethod("getInstance").invoke(null)
                val field = cls.getDeclaredField("mViews").apply { isAccessible = true }
                @Suppress("UNCHECKED_CAST")
                (field.get(instance) as? List<View>)?.forEach { walk(it, 0) }
            }
        }

        if (found == null) {
            val intent = activity.intent
            intent?.dataString?.takeIf { sanitize(it) != null }?.let { found = it }
            runCatching {
                intent?.extras?.keySet()?.take(60)?.forEach { key ->
                    if (found != null) return@forEach
                    if (!Regex("(url|link|scheme|jump|web|target|redirect)", RegexOption.IGNORE_CASE).containsMatchIn(key)) return@forEach
                    (intent.extras?.get(key) as? String)?.trim()?.takeIf { looksLikeLink(it) }?.let { found = it }
                }
            }
        }
        found
    }.getOrNull()

    private fun hookActivityNavigation() {
        val callback = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val intent = param.args.firstOrNull { it is android.content.Intent } as? android.content.Intent ?: return
                val activity = param.thisObject as? Activity
                extractIntent(intent, "Activity.${param.method.name}", activity?.let(::currentPageUrl))
            }
        }
        runCatching {
            XposedBridge.hookAllMethods(Activity::class.java, "startActivity", callback)
            XposedBridge.hookAllMethods(Activity::class.java, "startActivityForResult", callback)
            XposedBridge.hookAllMethods(Activity::class.java, "onNewIntent", callback)
            XposedBridge.hookAllMethods(Activity::class.java, "setIntent", callback)
        }.onFailure { Logger.w("TNT Activity link hooks unavailable: " + it.javaClass.simpleName) }
    }

    private fun hookWebViews(classLoader: ClassLoader) {
        val webViews = listOf(
            "android.webkit.WebView",
            "com.tencent.smtt.sdk.WebView",
            "com.tencent.qimei.webview.QmX5Webview"
        )
        for (name in webViews) {
            val clazz = runCatching { classLoader.loadClass(name) }.getOrNull() ?: continue
            listOf("loadUrl", "postUrl").forEach { methodName ->
                runCatching {
                    XposedBridge.hookAllMethods(clazz, methodName, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val raw = param.args.firstOrNull() as? String ?: return
                            val parent = runCatching {
                                param.thisObject.javaClass.methods.firstOrNull { it.name == "getUrl" && it.parameterTypes.isEmpty() }
                                    ?.invoke(param.thisObject)?.toString()
                            }.getOrNull()
                            add("WEBVIEW", raw, "${clazz.simpleName}.$methodName", parentUrl = parent)
                        }
                    })
                }
            }
        }

        for (name in listOf("android.webkit.WebViewClient", "com.tencent.smtt.sdk.WebViewClient")) {
            val clazz = runCatching { classLoader.loadClass(name) }.getOrNull() ?: continue
            listOf("onPageStarted", "onPageFinished", "shouldOverrideUrlLoading").forEach { methodName ->
                runCatching {
                    XposedBridge.hookAllMethods(clazz, methodName, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val candidate = param.args.getOrNull(1) ?: return
                            val raw = if (candidate is String) candidate else {
                                runCatching {
                                    candidate.javaClass.getMethod("getUrl").invoke(candidate)?.toString()
                                }.getOrNull()
                            } ?: return
                            val parent = runCatching {
                                val webView = param.args.firstOrNull() ?: return@runCatching null
                                webView.javaClass.methods.firstOrNull { it.name == "getUrl" && it.parameterTypes.isEmpty() }
                                    ?.invoke(webView)?.toString()
                            }.getOrNull()
                            add("WEBVIEW_NAV", raw, "${clazz.simpleName}.$methodName", parentUrl = parent)
                        }
                    })
                }
            }
        }
    }

    private val RKEY_VALUE = Regex("(rkey=)[A-Za-z0-9\\-_=+/%]{6,}", RegexOption.IGNORE_CASE)
    private val SECRET_VALUE = Regex("((?:token|cookie|auth|ticket|sign|skey|p_skey|pskey|session|password)=)[A-Za-z0-9\\-_=+/%]{6,}", RegexOption.IGNORE_CASE)
    private val PLAIN_URL = Regex(
        "(?i)(?:https?|intent|mqqapi|mqqwpa|mqq|qqdocurl|tim|qq|tencent)://[A-Za-z0-9\\-._~:/?#\\[\\]@!&'()*+,;=%]+",
        RegexOption.IGNORE_CASE
    )
    private val WWW_URL = Regex("(?i)\\bwww\\.[A-Za-z0-9][A-Za-z0-9.-]*\\.[A-Za-z]{2,}(?:/[^\\s\"'<>]*)?")

    /** 界面上展示用的脱敏文本：直链保留可读部分，签名值打码 */
    fun mask(raw: String): String = runCatching {
        raw.replace(RKEY_VALUE) { it.groupValues[1] + "***" }
            .replace(SECRET_VALUE) { it.groupValues[1] + "***" }
            .take(8192)
    }.getOrDefault(raw.take(2048))

    /** 从一段正文/JSON 里提取所有链接 */
    fun extractUrls(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        val text = raw.take(200_000)
        val result = LinkedHashSet<String>()
        PLAIN_URL.findAll(text).forEach { match ->
            val value = match.value.trimEnd('.', ',', ';', ')', ']', '\'', '"', '。', '，', '）')
            if (value.length in 10..4096) result.add(value)
        }
        WWW_URL.findAll(text).forEach { match ->
            val value = match.value.trimEnd('.', ',', ';', ')', ']', '\'', '"', '。', '，', '）')
            if (value.length in 10..4096) result.add("https://$value")
        }
        return result.take(80)
    }

    fun sanitize(raw: String): String? {
        return runCatching {
            val trimmed = raw.trim().take(4096)
            val uri = Uri.parse(trimmed)
            val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
            if (scheme !in setOf("http", "https", "intent", "mqq", "mqqapi", "mqqwpa", "qqdocurl", "qq", "tim", "tencent")) return null
            val builder = uri.buildUpon().clearQuery().fragment(null)
            val sensitive = Regex("(token|cookie|auth|ticket|secret|sign|signature|skey|p_skey|pskey|uin|session|password|passwd|access.?key|refresh)", RegexOption.IGNORE_CASE)
            uri.queryParameterNames.take(32).forEach { key ->
                uri.getQueryParameters(key).take(4).forEach { value ->
                    builder.appendQueryParameter(key, if (sensitive.containsMatchIn(key)) "[redacted]" else value.take(512))
                }
            }
            builder.build().toString().take(2048)
        }.getOrNull()
    }

    /**
     * @param full true 表示保留完整 URL（图片直链必须带 rkey 才能访问），false 时按规则脱敏
     * @param force true 时不受「控件探测器」总开关限制（消息提取功能自己写入时使用）
     */
    data class LinkEntry(
        val kind: String,
        val raw: String,
        val source: String,
        val full: Boolean = false,
        val parentUrl: String? = null,
        val location: String? = null,
        val previewView: View? = null
    )

    private data class ImagePreviewRef(
        val view: WeakReference<ImageView>,
        val drawable: WeakReference<android.graphics.drawable.Drawable>
    )

    private val imageViewRefs = LinkedHashMap<String, ImagePreviewRef>()

    fun add(
        kind: String,
        raw: String,
        source: String,
        full: Boolean = false,
        force: Boolean = false,
        parentUrl: String? = null,
        location: String? = null,
        previewView: View? = null
    ) {
        addBatch(listOf(LinkEntry(kind, raw, source, full, parentUrl, location, previewView)), force)
    }

    fun findImagePreview(raw: String): android.graphics.drawable.Drawable? = runCatching {
        val reference = synchronized(lock) { imageViewRefs[raw] }
        val view = reference?.view?.get() ?: return null
        val drawable = reference.drawable.get() ?: return null
        if (!view.isAttachedToWindow || !view.isShown || view.drawable !== drawable) return null
        drawable
    }.getOrNull()

    /**
     * 批量写入：一次「读-改-写」，避免一条消息里 9 张图触发 9 次全量序列化。
     */
    fun addBatch(entries: List<LinkEntry>, force: Boolean = false) {
        if (entries.isEmpty()) return
        if (!force && !enabled()) return
        val now = System.currentTimeMillis()
        val prepared = ArrayList<Array<Any>>(entries.size)
        for (entry in entries) {
            if (entry.previewView is ImageView && isImageKind(entry.kind)) {
                val drawable = entry.previewView.drawable
                if (drawable != null) synchronized(lock) {
                    imageViewRefs[entry.raw] = ImagePreviewRef(
                        WeakReference(entry.previewView),
                        WeakReference(drawable)
                    )
                    while (imageViewRefs.size > 120) imageViewRefs.remove(imageViewRefs.keys.first())
                }
            }
            val cardPayload = isCardPayloadKind(entry.kind)
            val sanitized = if (cardPayload) validateCardPayload(entry.raw) else sanitize(entry.raw)
            if (sanitized == null) continue
            val value = if (entry.full || cardPayload) entry.raw.trim().take(if (cardPayload) 128_000 else 8192) else sanitized
            if (value.isBlank()) continue
            val parent = entry.parentUrl?.let(::sanitize).orEmpty()
            prepared.add(arrayOf(entry, value, if (cardPayload) mask(value).take(2400) else mask(value), parent, entry.location.orEmpty()))
        }
        if (prepared.isEmpty()) return
        synchronized(lock) {
            val fresh = ArrayList<Array<Any>>(prepared.size)
            for (item in prepared) {
                val entry = item[0] as LinkEntry
                val value = item[1] as String
                val normalizedKind = when {
                    isImageKind(entry.kind) -> "IMAGE"
                    isCardJsonKind(entry.kind) -> "CARD_JSON"
                    else -> entry.kind
                }
                val fingerprint = normalizedKind + "|" + value + "|" + entry.location.orEmpty()
                val previous = recent[fingerprint]
                if (previous != null && now - previous < 1_500L) continue
                recent[fingerprint] = now
                fresh.add(item)
            }
            while (recent.size > 240) recent.remove(recent.keys.first())
            if (fresh.isEmpty()) return
            runCatching { persist(fresh, now) }.onFailure {
                Logger.w("TNT link history write failed: " + it.javaClass.simpleName)
            }
        }
    }

    private fun persist(fresh: List<Array<Any>>, now: Long) {
        val config = ConfigManager.getDefaultConfig()
        val legacy = ConfigManager.cGetString("tnt_qq_inspector_links_v2", "[]")
        val old = JSONArray(config.getStringOrDefault(STORAGE_KEY, legacy))
        val next = JSONArray()
        val keep = (MAX_ROWS - fresh.size).coerceAtLeast(0)
        val first = (old.length() - keep).coerceAtLeast(0)
        for (index in first until old.length()) old.optJSONObject(index)?.let { next.put(it) }
        for (item in fresh) {
            val entry = item[0] as LinkEntry
            next.put(
                JSONObject()
                    .put("time", now)
                    .put("kind", entry.kind.take(32))
                    .put("source", entry.source.take(100))
                    .put("url", item[1] as String)
                    .put("display", item[2] as String)
                    .put("parentUrl", item[3] as String)
                    .put("location", item[4] as String)
            )
        }
        config.edit().putString(STORAGE_KEY, next.toString()).apply()
    }

    fun isImageKind(kind: String): Boolean =
        kind.contains("IMAGE", ignoreCase = true) || kind.contains("PIC", ignoreCase = true)

    fun isCardJsonKind(kind: String): Boolean =
        kind.contains("ARK", ignoreCase = true) || kind.contains("CARD_JSON", ignoreCase = true) || kind.contains("STRUCT", ignoreCase = true)

    private fun isCardPayloadKind(kind: String): Boolean = isCardJsonKind(kind)

    private fun validateCardPayload(raw: String): String? {
        val value = raw.trim()
        if (value.length !in 8..128_000) return null
        val looksStructured = value.startsWith("{") || value.startsWith("[") || value.startsWith("<")
        return value.takeIf { looksStructured }
    }

    /** 导出全部记录（含完整链接），便于把直链/卡片带走 */
    fun exportJson(): String = runCatching {
        val array = JSONArray()
        readAll().forEach { row ->
            array.put(
                JSONObject()
                    .put("time", row.optLong("time"))
                    .put("kind", row.optString("kind"))
                    .put("source", row.optString("source"))
                    .put("url", row.optString("url"))
                    .put("parentUrl", row.optString("parentUrl"))
                    .put("location", row.optString("location"))
            )
        }
        array.toString(2)
    }.getOrDefault("[]")

    fun readAll(): List<JSONObject> = runCatching {
        val config = ConfigManager.getDefaultConfig()
        val legacy = ConfigManager.cGetString("tnt_qq_inspector_links_v2", "[]")
        val array = JSONArray(config.getStringOrDefault(STORAGE_KEY, legacy))
        (0 until array.length()).mapNotNull { array.optJSONObject(it)?.let { row -> JSONObject(row.toString()) } }
    }.getOrDefault(emptyList())

    fun clear() {
        synchronized(lock) {
            recent.clear()
            ConfigManager.getDefaultConfig().edit().putString(STORAGE_KEY, "[]").apply()
        }
    }
}
