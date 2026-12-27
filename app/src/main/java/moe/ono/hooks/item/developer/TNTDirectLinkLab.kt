package moe.ono.hooks.item.developer

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.text.Spanned
import android.text.style.URLSpan
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import moe.ono.config.ConfigManager
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Page / popup link grabber.
 *
 * Everything here is read-only: it walks the visible view trees of the current activity and of
 * every window currently attached by QQ (dialogs, popups, X5 pages), then pulls links out of
 * text, content descriptions, tags, URLSpans and WebView urls. Nothing is uploaded; the last 100
 * grabs are kept locally so the floating panel can show them by category.
 */
@HookItem(
    path = "抓取区/页面直链与弹窗链接",
    description = "一键取当前页面直链、弹窗/浮层里的链接，按图片直链、卡片、小程序、网页分类，可复制与留档。"
)
class TNTDirectLinkEntry : BaseClickableFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) = Unit
    override fun onClick(context: Context) {
        val activity = context as? Activity ?: moe.ono.util.ContextUtils.getCurrentActivity()
        if (activity == null) {
            Toast.makeText(context, "请先在 QQ 聊天界面里打开", Toast.LENGTH_SHORT).show()
            return
        }
        if (activity.javaClass.name.startsWith("moe.ono.")) {
            AlertDialog.Builder(activity).setTitle("页面直链")
                .setMessage("设置页没有目标网页。返回 QQ，打开要查看的网页或弹窗，再从控件探测器选择“页面直链”。")
                .setPositiveButton("知道了", null)
                .setNeutralButton("查看历史") { _, _ -> TNTDirectLinkLab.showHistory(activity) }
                .showTNTStarfield(activity)
        } else TNTDirectLinkLab.show(activity)
    }
}

object TNTDirectLinkLab {
    private const val KEY = "tnt.direct.links.v1"
    private const val MAX = 100

    private val IMAGE_HOSTS = listOf(
        "multimedia.nt.qq.com.cn", "gchat.qpic.cn", "gxh.vip.qq.com", "qpic.cn",
        "qlogo.cn", "gtimg.cn", "qq.com/ac/", "video.qq.com"
    )

    data class Item(val category: String, val url: String, val source: String, val full: Boolean = false)

    data class Bundle(
        val pageUrl: String?,
        val pageLinks: List<Item>,
        val popupLinks: List<Item>
    ) {
        val all: List<Item> get() = (pageLinks + popupLinks).distinctBy { it.url }
    }

    fun categoryOf(url: String): String {
        val lower = url.lowercase(Locale.ROOT)
        return when {
            lower.startsWith("mqqapi://") && lower.contains("miniapp") -> "小程序"
            lower.startsWith("mqqapi://") || lower.startsWith("mqq://") || lower.startsWith("qqdocurl")
                || lower.startsWith("intent://") || lower.startsWith("mqqwpa://") -> "跳转 Scheme"
            IMAGE_HOSTS.any { lower.contains(it) } ||
                Regex("(?i)\\.(jpg|jpeg|png|gif|webp|bmp)(\\?|$)").containsMatchIn(lower) -> "图片直链"
            lower.contains("/ark/") || lower.contains("card") && lower.contains("qq.com") -> "卡片"
            lower.startsWith("http") -> "网页"
            else -> "其它"
        }
    }

    private fun isOwnOverlay(view: View): Boolean {
        if (view.tag == "tnt.qq.inspector.entry" || view.tag == "tnt.dialog.root") return true
        val name = view.javaClass.name
        return name.contains("InspectorOverlay", true) || name.contains("tnt.inspector", true)
    }

    fun scan(activity: Activity): Bundle {
        val pageUrl = QQInspectorLinks.currentPageUrl(activity)
        val pageLinks = LinkedHashMap<String, Item>()
        val popupLinks = LinkedHashMap<String, Item>()

        val activityRoot = runCatching { activity.window?.decorView }.getOrNull()
        val activitySource = activity.javaClass.simpleName

        fun add(into: LinkedHashMap<String, Item>, url: String, source: String, full: Boolean) {
            val trimmed = url.trim()
            if (trimmed.length < 8) return
            val category = categoryOf(trimmed)
            if (QQInspectorLinks.sanitize(trimmed) == null || into.size >= 80) return
            // Keep SPA #routes and escaped query bytes for explicit copy, never in persistent history.
            into.putIfAbsent(trimmed, Item(category, trimmed, source, full))
        }
        pageUrl?.let { add(pageLinks, it, "当前页面", true) }

        var visited = 0
        fun readView(view: View, source: String, into: LinkedHashMap<String, Item>) {
            // Keep the walk bounded so a deep chat list cannot block the UI thread.
            if (visited++ > 2000) return
            if (view.visibility != View.VISIBLE || isOwnOverlay(view)) return
            if (view is EditText || (view is TextView && QQInspectorControls.isProtected(view))) return
            QQPageLinks.webUrl(view)?.let { add(into, it, "$source/WebView", false) }
            val className = view.javaClass.simpleName
            view.contentDescription?.toString()?.let { value ->
                QQInspectorLinks.extractUrls(value).take(8).forEach { add(into, it, "$source/$className/contentDescription", false) }
            }
            (view.tag as? String)?.let { value ->
                QQInspectorLinks.extractUrls(value).take(8).forEach { add(into, it, "$source/$className/tag", false) }
            }
            if (view is TextView && view !is EditText) {
                val text = runCatching { view.text }.getOrNull()
                if (text != null && text.isNotEmpty()) {
                    val spans: Array<URLSpan> = if (text is Spanned) {
                        text.getSpans(0, text.length, URLSpan::class.java)
                    } else {
                        emptyArray()
                    }
                    spans.take(12).forEach { add(into, it.url, "$source/$className/URLSpan", false) }
                    QQInspectorLinks.extractUrls(text.toString()).take(12).forEach { url ->
                        add(into, url, "$source/$className/text", false)
                    }
                }
            }
            if (view is ViewGroup) {
                for (index in 0 until minOf(view.childCount, 80)) {
                    if (visited > 2000) break
                    readView(view.getChildAt(index), source, into)
                }
            }
        }

        QQPageLinks.roots(activity).forEachIndexed { index, root ->
            visited = 0
            if (root === activityRoot) readView(root, activitySource, pageLinks)
            else readView(root, "弹窗#${index + 1}", popupLinks)
        }
        return Bundle(pageUrl, pageLinks.values.toList(), popupLinks.values.toList())
    }

    private fun historyUrl(value: String): String = QQInspectorLinks.sanitize(value)
        ?.let { QQInspectorLinks.mask(it) }.orEmpty()

    fun grabAndStore(activity: Activity): Bundle {
        val bundle = scan(activity)
        runCatching { store(bundle) }
        return bundle
    }

    private fun store(bundle: Bundle) {
        if (bundle.all.isEmpty()) return
        val rows = read()
        val now = System.currentTimeMillis()
        bundle.all.take(40).forEach { item ->
            rows.put(JSONObject()
                .put("time", now)
                .put("category", item.category)
                .put("url", historyUrl(item.url))
                .put("source", item.source)
                .put("page", historyUrl(bundle.pageUrl.orEmpty())))
        }
        while (rows.length() > MAX) rows.remove(0)
        ConfigManager.getDefaultConfig().edit().putString(KEY, rows.toString()).apply()
    }

    private fun read(): JSONArray = runCatching {
        JSONArray(ConfigManager.getDefaultConfig().getStringOrDefault(KEY, "[]"))
    }.getOrDefault(JSONArray())

    fun history(): JSONArray = read()

    fun show(activity: Activity) {
        val bundle = grabAndStore(activity)
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpOf(activity, 16), dpOf(activity, 10), dpOf(activity, 16), dpOf(activity, 12))
        }
        val pageCard = TNTUi.card(activity, 12)
        pageCard.addView(TNTUi.chip(activity, if (bundle.pageUrl != null) "当前页面 · 点按复制" else "当前页面"))
        bundle.pageUrl?.let { url -> pageCard.setOnClickListener { copy(activity, "页面直链", url) } }
        pageCard.addView(TNTUi.label(
            activity,
            bundle.pageUrl?.let { QQInspectorLinks.mask(it) } ?: "当前原生页没有可识别的网页地址",
            12f, TNTColors.textSecondary
        ).apply { setPadding(0, dpOf(activity, 8), 0, 0) })
        root.addView(pageCard, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dpOf(activity, 12) })

        fun section(title: String, items: List<Item>) {
            if (items.isEmpty()) return
            root.addView(TNTUi.label(activity, "$title（${items.size}）", 13f, TNTColors.accent, true).apply {
                setPadding(dpOf(activity, 2), dpOf(activity, 8), 0, dpOf(activity, 8))
            })
            items.forEach { item ->
                val card = TNTUi.card(activity, 13).apply {
                    orientation = LinearLayout.VERTICAL
                    setOnClickListener { copy(activity, item.category, item.url) }
                    setOnLongClickListener {
                        open(activity, item.url)
                        true
                    }
                    contentDescription = "${item.category} 链接，点按复制，长按打开"
                }
                card.addView(TNTUi.chip(activity, item.category))
                card.addView(TNTUi.label(
                    activity, QQInspectorLinks.mask(item.url), 12f, TNTColors.textPrimary
                ).apply {
                    setPadding(0, dpOf(activity, 9), 0, dpOf(activity, 6))
                    maxLines = 3
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                card.addView(TNTUi.label(activity, "来源：${item.source}   ·   点按复制 / 长按打开", 10.5f, TNTColors.textMuted))
                root.addView(card, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dpOf(activity, 8) })
            }
        }

        section("页面链接", bundle.pageLinks.filterNot { it.url == bundle.pageUrl })
        section("弹窗 / 浮层链接", bundle.popupLinks.filterNot { it.url == bundle.pageUrl })
        if (bundle.all.isEmpty()) {
            root.addView(TNTUi.emptyState(
                activity, "当前页面没有可识别链接",
                "可以进入卡片详情、网页或弹窗后重新扫描，也可以使用下方剪贴板解析。"
            ))
        }
        val clipboardAction = TextView(activity).apply {
            text = "⌁  从剪贴板解析链接"
            textSize = 13f
            gravity = android.view.Gravity.CENTER
            setTextColor(TNTColors.accent)
            setPadding(0, dpOf(activity, 16), 0, dpOf(activity, 8))
            minHeight = dpOf(activity, 48)
            isClickable = true
            isFocusable = true
            setOnClickListener { parseClipboard(activity) }
        }
        root.addView(clipboardAction)
        val scroll = ScrollView(activity).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(root)
        }
        AlertDialog.Builder(activity)
            .setTitle("页面直链 / 弹窗链接 · ${bundle.all.size}")
            .setView(scroll)
            .setPositiveButton("复制全部") { _, _ ->
                if (bundle.all.isNotEmpty()) copy(activity, "TNT links", bundle.all.joinToString("\n") { "[${it.category}] ${it.url}" })
            }
            .setNeutralButton("按分类") { _, _ -> showCategories(activity, bundle.all) }
            .setNegativeButton("关闭", null)
            .showTNTStarfield(activity)
    }

    /** Fallback: pull links out of whatever the user just copied (image url, card, scheme). */
    private fun parseClipboard(activity: Activity) {
        val text = runCatching {
            val manager = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            manager.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(activity)?.toString()
        }.getOrNull().orEmpty()
        if (text.isBlank()) {
            Toast.makeText(activity, "剪贴板里没有内容", Toast.LENGTH_SHORT).show()
            return
        }
        val direct = text.trim().takeIf { it.startsWith("http", true) || it.startsWith("mqq", true) }
        val found = (direct?.let { listOf(it) } ?: QQInspectorLinks.extractUrls(text)).distinct()
        if (found.isEmpty()) {
            Toast.makeText(activity, "剪贴板里没找到链接", Toast.LENGTH_SHORT).show()
            return
        }
        val items = found.map { Item(categoryOf(it), it, "剪贴板", true) }
        runCatching {
            val rows = read()
            items.take(40).forEach { item ->
                rows.put(JSONObject().put("time", System.currentTimeMillis())
                    .put("category", item.category).put("url", historyUrl(item.url))
                    .put("source", item.source).put("page", "clipboard"))
            }
            while (rows.length() > MAX) rows.remove(0)
            ConfigManager.getDefaultConfig().edit().putString(KEY, rows.toString()).apply()
        }
        AlertDialog.Builder(activity)
            .setTitle("剪贴板链接 · ${items.size}")
            .setItems(items.map { "[${it.category}] ${QQInspectorLinks.mask(it.url)}" }.toTypedArray()) { _, which ->
                copy(activity, items[which].category, items[which].url)
            }
            .setPositiveButton("复制全部") { _, _ ->
                copy(activity, "TNT links", items.joinToString("\n") { it.url })
            }
            .setNegativeButton("关闭", null)
            .showTNTStarfield(activity)
    }

    private fun showCategories(context: Context, items: List<Item>) {
        val grouped = items.groupBy { it.category }.toSortedMap()
        val names = grouped.keys.toTypedArray()
        AlertDialog.Builder(context).setTitle("按分类查看")
            .setItems(names.map { "$it（${grouped[it]?.size ?: 0}）" }.toTypedArray()) { _, which ->
                val category = names[which]
                val rows = grouped[category].orEmpty()
                AlertDialog.Builder(context).setTitle(category)
                    .setItems(rows.map { QQInspectorLinks.mask(it.url) }.toTypedArray()) { _, index ->
                        copy(context, category, rows[index].url)
                    }
                    .setPositiveButton("复制本类") { _, _ ->
                        copy(context, category, rows.joinToString("\n") { it.url })
                    }
                    .setNegativeButton("关闭", null)
                    .showTNTStarfield(context)
            }
            .setNegativeButton("关闭", null)
            .showTNTStarfield(context)
    }

    fun showHistory(context: Context) {
        val rows = read()
        if (rows.length() == 0) {
            Toast.makeText(context, "还没有抓过链接", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = (rows.length() - 1 downTo 0).map { index ->
            val row = rows.optJSONObject(index) ?: JSONObject()
            val time = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(row.optLong("time")))
            "$time · ${row.optString("category")} · " + QQInspectorLinks.mask(row.optString("url")).take(60)
        }.toTypedArray()
        AlertDialog.Builder(context)
            .setTitle("直链历史 · 已脱敏（${rows.length()}）")
            .setItems(labels) { _, which ->
                val row = rows.optJSONObject(rows.length() - 1 - which) ?: return@setItems
                copy(context, "link", row.optString("url"))
            }
            .setPositiveButton("清空") { _, _ ->
                ConfigManager.getDefaultConfig().edit().putString(KEY, "[]").commit()
            }
            .setNegativeButton("关闭", null)
            .showTNTStarfield(context)
    }

    private fun copy(context: Context, label: String, value: String) {
        runCatching {
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText(label, value))
            Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
        }
    }

    private fun open(context: Context, url: String) {
        runCatching {
            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }.onFailure { Toast.makeText(context, "打不开这个链接", Toast.LENGTH_SHORT).show() }
    }
}
