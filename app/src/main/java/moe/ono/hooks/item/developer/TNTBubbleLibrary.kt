package moe.ono.hooks.item.developer

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import android.graphics.Color
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.ScrollView
import android.widget.Toast
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.CookieManager
import com.tencent.qqnt.kernel.nativeinterface.MsgRecord
import moe.ono.hooks.base.api.QQMessageViewListener
import java.util.WeakHashMap
import moe.ono.config.ConfigManager
import moe.ono.config.CacheConfig
import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.hooks.item.chat.QQBubbleRedirect
import moe.ono.util.ContextUtils
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

@HookItem(
    path = "抓取区/气泡收藏库",
    description = "直接打开 TNT 气泡收藏库，可搜索、管理、导入导出，并将收藏上传到云端或从云端下发合并。"
)
class TNTBubbleLibraryEntry : moe.ono.hooks._base.BaseClickableFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) = Unit
    override fun onClick(context: Context) = TNTBubbleLibrary.show(context)
}

@HookItem(
    path = "抓取区/重定向气泡保存",
    description = "在抓取区控件探测器中选中消息控件即可自动拉取并保存对应气泡；悬浮窗中可查看、命名、应用和删除本地收藏。"
)
class TNTBubbleSaver : BaseSwitchFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) {
        // Register against this switch item: QQMessageViewListener only accepts BaseSwitchFunctionHookItem.
        QQMessageViewListener.addMessageViewUpdateListener(this, TNTBubbleLibrary)
        // Install the QQ response observer even if the optional protocol recorder is off.
        TNTProtocolCaptureHook.installCaptureHooks(classLoader)
    }


    companion object { const val MENU_KEY = "tnt.bubble.save" }
}

object TNTBubbleLibrary : QQMessageViewListener.OnChatViewUpdateListener {
    private val messageViews = WeakHashMap<View, MsgRecord>()
    private val imageLoader = Executors.newFixedThreadPool(3)

    override fun onViewUpdateAfter(msgItemView: View, msgRecord: Any) {
        val record = msgRecord as? MsgRecord ?: return
        synchronized(messageViews) { messageViews[msgItemView] = record }
        // Rehydrate the current-message fallback after QQ process recreation.
        runCatching { CacheConfig.setMsgRecord(record) }
    }

    private fun findMessageRecord(view: View): MsgRecord? {
        var current: View? = view
        var depth = 0
        synchronized(messageViews) {
            while (current != null && depth++ < 16) {
                messageViews[current]?.let { return it }
                current = current?.parent as? View
            }
        }
        return null
    }

    private fun readLong(record: Any?, getter: String): Long {
        if (record == null) return 0L
        return runCatching {
            (record.javaClass.methods.firstOrNull { it.name == getter && it.parameterTypes.isEmpty() }
                ?.invoke(record) as? Number)?.toLong() ?: 0L
        }.getOrDefault(0L)
    }
    private data class PendingSave(val seq: Long, val context: Context)
    @Volatile private var pendingSave: PendingSave? = null

    /** Save directly from the selected live message; pull its protobuf automatically if needed. */
    fun saveFromMessageView(context: Context, selected: View) {
        val record = findMessageRecord(selected)
            ?: runCatching { moe.ono.config.CacheConfig.getMsgRecord() }.getOrNull()
        if (record == null) {
            Toast.makeText(context, "无法关联当前消息记录，请在消息气泡内部重新点选控件", Toast.LENGTH_LONG).show()
            return
        }
        val immediateId = extractBubbleId(record).takeIf { it.isNotBlank() && it != "0" }
        if (immediateId != null) {
            val localName = localBubbleName(immediateId)?.takeUnless { isGenericBubbleName(it) }
            add(context, immediateId, localName ?: "气泡 #$immediateId")
            if (localName == null) resolveBubbleNameAsync(context, immediateId)
            Toast.makeText(context, "已保存气泡 ID：$immediateId；正在通过 QQ 官方详情页补全名称", Toast.LENGTH_LONG).show()
            return
        }
        val seq = readLong(record, "getMsgSeq")
        if (seq <= 0L) {
            Toast.makeText(context, "当前消息缺少有效序号，无法安全拉取气泡数据", Toast.LENGTH_LONG).show()
            return
        }
        pendingSave = PendingSave(seq, context.applicationContext)
        runCatching {
            when (readLong(record, "getChatType").toInt()) {
                moe.ono.bridge.ntapi.ChatTypeConstants.GROUP -> QQMessageFetcher.pullGroupMsg(record as MsgRecord)
                moe.ono.bridge.ntapi.ChatTypeConstants.C2C -> QQMessageFetcher.pullC2CMsg(record as MsgRecord)
                else -> throw IllegalStateException("暂不支持此聊天类型的自动拉取")
            }
        }.onFailure {
            pendingSave = null
            Toast.makeText(context, "自动拉取失败：${it.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
        }.onSuccess {
            Toast.makeText(context, "已自动拉取当前消息，正在识别气泡并保存…", Toast.LENGTH_SHORT).show()
        }
    }

    /** Called by the protocol response hook after a PbGet* response is decoded. */
    fun onPulledMessage(json: String) {
        val pending = pendingSave ?: return
        if (!responseMatchesMessage(json, pending.seq)) return
        val id = extractBubbleIdFromJson(json)
        if (id.isBlank() || id == "0") {
            pendingSave = null
            Toast.makeText(pending.context, "已收到当前消息，但其中没有可识别的气泡 ID", Toast.LENGTH_LONG).show()
            return
        }
        val localName = localBubbleName(id)?.takeUnless { isGenericBubbleName(it) }
        add(pending.context, id, localName ?: "气泡 #$id")
        if (localName == null) resolveBubbleNameAsync(pending.context, id)
        pendingSave = null
        Toast.makeText(pending.context, "已保存气泡 ID：$id；正在通过 QQ 官方详情页补全名称", Toast.LENGTH_LONG).show()
    }
    private fun responseMatchesMessage(json: String, expectedSeq: Long): Boolean {
        if (json.isBlank()) return false
        if (expectedSeq <= 0L) return true
        return runCatching {
            val root = org.json.JSONObject(json)
            fun containsSeq(node: Any?, depth: Int): Boolean {
                if (node == null || depth > 14) return false
                if (node is org.json.JSONObject) {
                    // QQ group pulls put 4/5 at the root; C2C/roam responses may nest them.
                    if ((node.has("4") && node.optLong("4", Long.MIN_VALUE) == expectedSeq) ||
                        (node.has("5") && node.optLong("5", Long.MIN_VALUE) == expectedSeq)) return true
                    val keys = node.keys()
                    while (keys.hasNext()) if (containsSeq(node.opt(keys.next()), depth + 1)) return true
                } else if (node is org.json.JSONArray) {
                    for (i in 0 until node.length()) if (containsSeq(node.opt(i), depth + 1)) return true
                }
                return false
            }
            val rootSeqA = root.optLong("4", 0L)
            val rootSeqB = root.optLong("5", 0L)
            (rootSeqA == 0L && rootSeqB == 0L && containsSeq(root, 0)) ||
                rootSeqA == expectedSeq || rootSeqB == expectedSeq || containsSeq(root, 0)
        }.getOrDefault(false)
    }

    private fun extractBubbleIdFromJson(json: String): String {
        if (json.isBlank()) return ""
        return runCatching {
            val root = org.json.JSONObject(json)

            fun numericId(value: Any?): Long {
                val id = when (value) {
                    is Number -> value.toLong()
                    is String -> value.trim().toLongOrNull() ?: 0L
                    else -> 0L
                }
                return id.takeIf { it > 0L && it <= 9_223_372_036_854_775_807L } ?: 0L
            }

            // Primary path from QQ's protobuf tree: 6 -> 3 -> 1 -> 2 -> element -> 37 -> 16.
            val elements = root.optJSONObject("6")?.optJSONObject("3")
                ?.optJSONObject("1")?.opt("2")
            fun findField37(node: Any?, depth: Int): Long {
                if (node == null || depth > 16) return 0L
                if (node is org.json.JSONObject) {
                    val field37 = node.opt("37")
                    if (field37 is org.json.JSONObject) {
                        val id = numericId(field37.opt("16"))
                        if (id > 0L) return id
                    } else if (field37 is org.json.JSONArray) {
                        for (i in 0 until field37.length()) {
                            val item = field37.optJSONObject(i) ?: continue
                            val id = numericId(item.opt("16"))
                            if (id > 0L) return id
                        }
                    }
                    val keys = node.keys()
                    while (keys.hasNext()) {
                        val found = findField37(node.opt(keys.next()), depth + 1)
                        if (found > 0L) return found
                    }
                } else if (node is org.json.JSONArray) {
                    for (i in 0 until node.length()) {
                        val found = findField37(node.opt(i), depth + 1)
                        if (found > 0L) return found
                    }
                }
                return 0L
            }

            // PB element variant: element 9 -> field 1 is the bubble/item id in the supplied sample.
            fun findElementNineId(node: Any?, depth: Int): Long {
                if (node == null || depth > 16) return 0L
                if (node is org.json.JSONArray) {
                    for (i in 0 until node.length()) {
                        val item = node.optJSONObject(i) ?: continue
                        val nine = item.optJSONObject("9")
                        val id = numericId(nine?.opt("1"))
                        if (id > 0L) return id
                    }
                } else if (node is org.json.JSONObject) {
                    val nine = node.optJSONObject("9")
                    val id = numericId(nine?.opt("1"))
                    if (id > 0L) return id
                    val keys = node.keys()
                    while (keys.hasNext()) {
                        val found = findElementNineId(node.opt(keys.next()), depth + 1)
                        if (found > 0L) return found
                    }
                }
                return 0L
            }
            // Priority 1: the PB element variant supplied by the user, element 9 -> field 1.
            // Priority 2: other element-9 containers. The legacy 37 -> 16 route is deliberately last.
            val fromElements9 = findElementNineId(elements, 0)
            val fromRoot9 = if (fromElements9 > 0L) 0L else findElementNineId(root, 0)
            val fromElements37 = findField37(elements, 0)
            val fromRoot37 = if (fromElements37 > 0L) 0L else findField37(root, 0)
            val result = when {
                fromElements9 > 0L -> fromElements9
                fromRoot9 > 0L -> fromRoot9
                fromElements37 > 0L -> fromElements37
                else -> fromRoot37
            }
            result.takeIf { it > 0L }?.toString().orEmpty()
        }.getOrDefault("")
    }

    private fun extractBubbleId(record: Any): String {
        // Prefer element 9 -> field 1, the user's later-confirmed PB elem field.
        // The old element 37 -> field 16 route is intentionally the lowest-priority fallback.
        val serialized = runCatching { record.toString() }.getOrDefault("")
        runCatching {
            val root = org.json.JSONObject(serialized)
            val elements = root.optJSONObject("6")?.optJSONObject("3")
                ?.optJSONObject("1")?.optJSONArray("2")
            fun findElementNine(node: org.json.JSONArray?): Long {
                if (node == null) return 0L
                for (i in 0 until node.length()) {
                    val id = node.optJSONObject(i)?.optJSONObject("9")?.optLong("1", 0L) ?: 0L
                    if (id in 1..9_223_372_036_854_775_807L) return id
                }
                return 0L
            }
            val id = findElementNine(elements)
            if (id > 0L) return id.toString()
        }
        // Also handle Gson/JSON-like MsgRecord serializers and wrappers, still preferring field 9.
        runCatching {
            val root = org.json.JSONObject(serialized)
            fun find(node: Any?): String {
                if (node is org.json.JSONObject) {
                    val direct9 = node.optJSONObject("9")?.optLong("1", 0L) ?: 0L
                    if (direct9 > 0L) return direct9.toString()
                    val direct37 = node.optJSONObject("37")?.optLong("16", 0L) ?: 0L
                    if (direct37 > 0L) return direct37.toString()
                    val keys = node.keys()
                    while (keys.hasNext()) {
                        val found = find(node.opt(keys.next()))
                        if (found.isNotBlank()) return found
                    }
                } else if (node is org.json.JSONArray) {
                    for (i in 0 until node.length()) {
                        val found = find(node.opt(i))
                        if (found.isNotBlank()) return found
                    }
                }
                return ""
            }
            val found = find(root)
            if (found.isNotBlank()) return found
        }

        val fields = generateSequence(record.javaClass as Class<*>?) { it.superclass }
            .flatMap { it.declaredFields.asSequence() }
            .filter { it.name.contains("bubble", true) || it.name.contains("vas", true) }
        for (field in fields) {
            val value = runCatching { field.isAccessible = true; field.get(record) }.getOrNull() ?: continue
            val id = when (value) {
                is Number -> value.toLong().toString()
                is String -> value
                else -> runCatching {
                    value.javaClass.methods.firstOrNull {
                        it.parameterTypes.isEmpty() && (it.name.contains("id", true) || it.name.contains("item", true))
                    }?.invoke(value)?.toString()
                }.getOrNull().orEmpty()
            }
            if (id.matches(Regex("[0-9]{1,12}"))) return id
        }
        return record.javaClass.methods
            .filter { it.parameterTypes.isEmpty() && it.name.contains("bubble", true) }
            .asSequence().mapNotNull { method -> runCatching { method.invoke(record)?.toString() }.getOrNull() }
            .firstOrNull { it.matches(Regex("[0-9]{1,12}")) }.orEmpty()
    }

    private const val KEY = "tnt.bubble.library"
    fun count(): Int = read().length()

    fun add(context: Context, id: String, name: String) {
        val rows = read()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            if (row.optString("id") == id) {
                // Keep a user-edited or previously resolved display name when a duplicate
                // message is saved again; generic fallback labels may be upgraded.
                val oldName = row.optString("name")
                if (isGenericBubbleName(oldName) && !isGenericBubbleName(name)) {
                    row.put("name", name).put("nameCustom", false)
                } else if (oldName.isBlank()) {
                    row.put("name", name)
                }
                row.put("updatedAt", System.currentTimeMillis())
                persist(rows)
                return
            }
        }
        rows.put(JSONObject().put("id", id).put("name", name).put("createdAt", System.currentTimeMillis()))
        persist(rows)
    }

    private fun localDataDir(): File? = runCatching {
        ConfigManager.getDefaultConfig().file?.parentFile?.let { File(it, "tnt_local_data") }
    }.getOrNull()

    private fun persist(rows: JSONArray) {
        val value = rows.toString()
        runCatching { ConfigManager.getDefaultConfig().edit().putString(KEY, value).commit() }
        runCatching { ConfigManager.getCache().edit().putString(KEY, value).commit() }
        // Separate atomic snapshot survives accidental MMKV cache/config resets.
        runCatching {
            val dir = localDataDir() ?: return@runCatching
            if (!dir.exists() && !dir.mkdirs()) return@runCatching
            val target = File(dir, "bubble_library.json")
            val temp = File(dir, "bubble_library.json.tmp")
            FileOutputStream(temp).use { stream ->
                stream.write(value.toByteArray(Charsets.UTF_8))
                stream.fd.sync()
            }
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        }
    }

    private fun read(): JSONArray {
        val durable = runCatching {
            val file = localDataDir()?.let { File(it, "bubble_library.json") }
            if (file?.isFile == true) JSONArray(file.readText(Charsets.UTF_8)) else null
        }.getOrNull()
        if (durable != null) {
            runCatching { ConfigManager.getDefaultConfig().edit().putString(KEY, durable.toString()).commit() }
            runCatching { ConfigManager.getCache().edit().putString(KEY, durable.toString()).commit() }
            return durable
        }
        val primary = runCatching {
            JSONArray(ConfigManager.getDefaultConfig().getStringOrDefault(KEY, "[]"))
        }.getOrDefault(JSONArray())
        if (primary.length() > 0) { persist(primary); return primary }
        val backup = runCatching {
            JSONArray(ConfigManager.getCache().getStringOrDefault(KEY, "[]"))
        }.getOrDefault(JSONArray())
        if (backup.length() > 0) { persist(backup); return backup }
        return primary
    }

    private fun remove(id: String) {
        val rows = read()
        for (i in rows.length() - 1 downTo 0) {
            if (rows.optJSONObject(i)?.optString("id") == id) rows.remove(i)
        }
        persist(rows)
    }

    fun show(context: Context) {
        val rows = read()
        val filtered = ArrayList<JSONObject>()
        for (i in 0 until rows.length()) rows.optJSONObject(i)?.let(filtered::add)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpOf(context, 18), dpOf(context, 10), dpOf(context, 18), dpOf(context, 8))
        }
        val search = TNTUi.searchField(context, "搜索气泡名称或 ID")
        root.addView(search, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dpOf(context, 48)
        ))
        val countLabel = TNTUi.label(context, "共 ${rows.length()} 个收藏", 11f, TNTColors.textMuted)
        countLabel.setPadding(dpOf(context, 3), dpOf(context, 9), 0, dpOf(context, 8))
        root.addView(countLabel)

        val cloudActions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        fun cloudAction(label: String, primary: Boolean, action: () -> Unit): TextView =
            TextView(context).apply {
                text = label
                textSize = 12f
                gravity = Gravity.CENTER
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(if (primary) 0xFFFAF6EC.toInt() else 0xFF11120F.toInt())
                setPadding(dpOf(context, 10), dpOf(context, 10), dpOf(context, 10), dpOf(context, 10))
                background = GradientDrawable().apply {
                    cornerRadius = dpOf(context, 10).toFloat()
                    setColor(if (primary) 0xFFF54510.toInt() else 0xFFE9E3D3.toInt())
                    setStroke(dpOf(context, 1), if (primary) 0xFFF54510.toInt() else 0xFFD6CEBC.toInt())
                }
                setOnClickListener { action() }
            }
        cloudActions.addView(cloudAction("↑ 上传到云端", true) {
            if (rows.length() == 0) {
                Toast.makeText(context, "本地气泡库为空，已阻止空数据覆盖云端备份", Toast.LENGTH_LONG).show()
            } else confirmCloudUpload(context)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dpOf(context, 6)
        })
        cloudActions.addView(cloudAction("↓ 从云端下发", false) {
            confirmCloudDownload(context)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dpOf(context, 6)
        })
        root.addView(cloudActions, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dpOf(context, 8) })
        root.addView(TNTUi.label(
            context,
            if (moe.ono.util.TNTCloudPresence.isEnabled()) "云端授权已开启 · 同步前会校验令牌并自动修复失效绑定"
            else "云端同步未授权 · 点击右侧按钮完成授权",
            11f, TNTColors.textMuted
        ).apply { setPadding(dpOf(context, 3), 0, 0, dpOf(context, 4)) })
        root.addView(TNTUi.card(context, 8).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TNTUi.label(
                context,
                "云端状态：" + if (moe.ono.util.TNTCloudPresence.isEnabled()) "授权已开启" else "未授权",
                12f, TNTColors.textSecondary, true
            ), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(cloudAction("云端设置", false) {
                moe.ono.util.TNTCloudPresence.showSettingsDialog(context)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        })

        val empty = TNTUi.emptyState(context, "还没有匹配的气泡", "收藏气泡后会显示在这里；也可以导入 JSON 备份。")
        val list = ListView(context).apply {
            divider = android.graphics.drawable.ColorDrawable(TNTColors.paperLine)
            dividerHeight = dpOf(context, 7)
            clipToPadding = false
            setPadding(0, dpOf(context, 2), 0, dpOf(context, 2))
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            isNestedScrollingEnabled = true
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        }
        root.addView(list, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, TNTUi.listHeight(context, filtered.size, rowHeightDp = 92, maxHeightDp = 360)
        ))
        root.addView(empty, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dpOf(context, 150)
        ))

        val adapter = object : BaseAdapter() {
            override fun getCount(): Int = filtered.size
            override fun getItem(position: Int): JSONObject = filtered[position]
            override fun getItemId(position: Int): Long = getItem(position).optString("id").toLongOrNull() ?: position.toLong()
            override fun getView(position: Int, convertView: View?, parent: android.view.ViewGroup): View {
                val row = getItem(position)
                val item = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(dpOf(context, 12), dpOf(context, 10), dpOf(context, 12), dpOf(context, 10))
                    background = TNTUi.ripple(context, 14)
                    // The ListView owns row clicks. A clickable child consumes the event and
                    // prevents setOnItemClickListener from opening the detail screen.
                    isClickable = false
                    isFocusable = false
                    isFocusableInTouchMode = false
                }
                val id = row.optString("id")
                val thumbnail = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    contentDescription = "气泡 ${id} 预览图"
                    background = GradientDrawable().apply {
                        cornerRadius = dpOf(context, 12).toFloat()
                        setColor(TNTColors.paperRaised)
                        setStroke(dpOf(context, 1), TNTColors.paperLine)
                    }
                }
                item.addView(thumbnail, LinearLayout.LayoutParams(
                    dpOf(context, 60), dpOf(context, 60)
                ).apply { marginEnd = dpOf(context, 12) })

                val textColumn = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                val nameView = TNTUi.label(
                    context,
                    row.optString("name").takeUnless { isGenericBubbleName(it) } ?: "气泡 #$id",
                    14f, TNTColors.textPrimary, true
                )
                textColumn.addView(nameView)
                textColumn.addView(TNTUi.chip(context, "ID  $id").apply {
                    setPadding(dpOf(context, 8), dpOf(context, 3), dpOf(context, 8), dpOf(context, 3))
                }, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dpOf(context, 7) })
                item.addView(textColumn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                item.addView(TNTUi.label(context, "›", 26f, TNTColors.textMuted))
                // List previews load cached/CDN images only; script-rendered name resolution is
                // deferred until the user opens the detail view to avoid one WebView per row.
                loadBubbleImage(context, row, thumbnail, nameView, resolveName = false)
                return item
            }
        }
        list.adapter = adapter
        fun refresh(query: String) {
            val needle = query.trim().lowercase()
            filtered.clear()
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                if (needle.isEmpty() || row.optString("name").lowercase().contains(needle) ||
                    row.optString("id").contains(needle)) filtered.add(row)
            }
            adapter.notifyDataSetChanged()
            countLabel.text = "显示 ${filtered.size} / ${rows.length()} 个收藏"
            list.visibility = if (filtered.isEmpty()) View.GONE else View.VISIBLE
            empty.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
            list.layoutParams = list.layoutParams.apply {
                height = if (filtered.isEmpty()) dpOf(context, 150) else TNTUi.listHeight(context, filtered.size, rowHeightDp = 92, maxHeightDp = 480)
            }
        }
        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = refresh(s?.toString().orEmpty())
            override fun afterTextChanged(s: android.text.Editable?) = Unit
        })
        list.setOnItemClickListener { _, _, position, _ ->
            filtered.getOrNull(position)?.let { showDetail(context, it) }
        }
        list.setOnItemLongClickListener { _, _, position, _ ->
            val id = filtered.getOrNull(position)?.optString("id").orEmpty()
            if (id.isNotBlank()) {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("TNT 气泡 ID", id))
                Toast.makeText(context, "已复制气泡 ID：$id", Toast.LENGTH_SHORT).show()
            }
            true
        }
        refresh("")

        val libraryDialog = AlertDialog.Builder(context)
            .setTitle("TNT 气泡库 · ${rows.length()} 个")
            .setView(root)
            .setPositiveButton("导出 JSON") { _, _ ->
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("TNT 气泡库", exportJson()))
                Toast.makeText(context, "气泡数据 JSON 已复制，可保存为备份文件", Toast.LENGTH_LONG).show()
            }
            .setNeutralButton("数据管理") { _, _ -> showImportAndCleanup(context) }
            .setNegativeButton("关闭", null)
            .showTNTStarfield(context)
        libraryDialog.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            (context.resources.displayMetrics.heightPixels * 0.88f).toInt()
        )
    }

    fun exportJson(): String = JSONObject()
        .put("format", "TNT-BUBBLES")
        .put("version", 1)
        .put("exportedAt", System.currentTimeMillis())
        .put("bubbles", read()).toString(2)

    private fun showImportAndCleanup(context: Context) {
        AlertDialog.Builder(context).setTitle("气泡数据管理")
            .setItems(arrayOf("从 JSON 备份导入", "上传气泡库到云端", "从云端下载并合并", "清理无效收藏和临时文件")) { _, which ->
                when (which) {
                    0 -> showImportDialog(context)
                    1 -> confirmCloudUpload(context)
                    2 -> confirmCloudDownload(context)
                    3 -> cleanLocalBubbleGarbage(context)
                }
            }.setNegativeButton("关闭", null).showTNTStarfield(context)
    }

    private fun showImportDialog(context: Context) {
        val input = EditText(context).apply {
            hint = "粘贴 TNT 气泡库导出的 JSON"
            minLines = 5
            maxLines = 12
        }
        AlertDialog.Builder(context).setTitle("导入气泡 JSON")
            .setMessage("只合并气泡 ID、名称和图片地址；不会覆盖已有收藏。")
            .setView(input)
            .setPositiveButton("导入并合并") { _, _ -> importJson(context, input.text.toString()) }
            .setNegativeButton("取消", null).showTNTStarfield(context)
    }

    private fun importJson(context: Context, raw: String) {
        val incoming = runCatching {
            if (raw.trimStart().startsWith("[")) JSONArray(raw)
            else JSONObject(raw).optJSONArray("bubbles") ?: throw IllegalArgumentException("缺少 bubbles 字段")
        }.getOrElse {
            Toast.makeText(context, "导入失败：JSON 格式不正确", Toast.LENGTH_LONG).show()
            return
        }
        val current = read()
        var added = 0
        var updated = 0
        for (i in 0 until incoming.length()) {
            val item = incoming.optJSONObject(i) ?: continue
            val id = item.optString("id")
            if (!id.matches(Regex("[0-9]{1,12}"))) continue
            val name = item.optString("name").takeIf { it.isNotBlank() && !isGenericBubbleName(it) } ?: "气泡 $id"
            val imageUrl = item.optString("imageUrl").takeIf { it.startsWith("https://") }
            var found: JSONObject? = null
            for (j in 0 until current.length()) {
                val existing = current.optJSONObject(j) ?: continue
                if (existing.optString("id") == id) { found = existing; break }
            }
            if (found == null) {
                val normalized = JSONObject().put("id", id).put("name", name)
                    .put("createdAt", item.optLong("createdAt", System.currentTimeMillis()))
                if (imageUrl != null) normalized.put("imageUrl", imageUrl)
                current.put(normalized); added++
            } else {
                if (found.optString("name").startsWith("气泡 ") && name != "气泡 $id") found.put("name", name)
                if (found.optString("imageUrl").isBlank() && imageUrl != null) found.put("imageUrl", imageUrl)
                updated++
            }
        }
        persist(current)
        Toast.makeText(context, "导入完成：新增 $added 个，合并 $updated 个重复 ID", Toast.LENGTH_LONG).show()
    }

    private fun confirmCloudUpload(context: Context) {
        AlertDialog.Builder(context).setTitle("上传气泡库到 TNT 云端？")
            .setMessage("仅上传你收藏的气泡 ID、名称和预览图片地址，不上传聊天记录、消息内容或好友信息。此操作需要已启用云端授权，并且只在你确认后执行。")
            .setPositiveButton("确认上传") { _, _ ->
                moe.ono.util.TNTCloudPresence.uploadBubbleBackup(exportJson()) { ok, message ->
                    Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                }
            }.setNegativeButton("取消", null).showTNTStarfield(context)
    }

    private fun confirmCloudDownload(context: Context) {
        AlertDialog.Builder(context).setTitle("从云端下载气泡库？")
            .setMessage("下载的数据只会与本地收藏合并，不会删除本地已有气泡。")
            .setPositiveButton("下载并合并") { _, _ ->
                moe.ono.util.TNTCloudPresence.downloadBubbleBackup { ok, payload, message ->
                    if (ok) importJson(context, payload)
                    else Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                }
            }.setNegativeButton("取消", null).showTNTStarfield(context)
    }

    private fun cleanLocalBubbleGarbage(context: Context) {
        val rows = read()
        val seen = HashSet<String>()
        var removed = 0
        for (i in rows.length() - 1 downTo 0) {
            val id = rows.optJSONObject(i)?.optString("id").orEmpty()
            if (!id.matches(Regex("[0-9]{1,12}")) || !seen.add(id)) {
                rows.remove(i); removed++
            } else if (isGenericBubbleName(rows.optJSONObject(i)?.optString("name").orEmpty())) {
                rows.optJSONObject(i)?.put("name", "气泡 $id")
            }
        }
        persist(rows)
        var tempRemoved = 0
        var orphanImages = 0
        runCatching {
            localDataDir()?.listFiles()?.filter { it.isFile && it.name.endsWith(".tmp") }?.forEach {
                if (it.delete()) tempRemoved++
            }
            val validIds = (0 until rows.length()).mapNotNull { rows.optJSONObject(it)?.optString("id") }.toSet()
            localDataDir()?.let { File(it, "bubble_images") }?.listFiles()?.filter { it.isFile }?.forEach { image ->
                if (image.nameWithoutExtension !in validIds) {
                    if (image.delete()) orphanImages++
                }
            }
        }
        Toast.makeText(context, "清理完成：无效/重复收藏 $removed 条、孤立图片 $orphanImages 张、临时文件 $tempRemoved 个；有效收藏已保留", Toast.LENGTH_LONG).show()
    }

    private fun isGenericBubbleName(name: String): Boolean {
        val value = name.trim().replace(Regex("\\s+"), "")
        if (value.length < 2 || value.length > 32) return true
        // Never treat account recovery, authentication or mall navigation copy as a product name.
        val blocked = listOf(
            "找回密码", "忘记密码", "重置密码", "修改密码", "请输入密码", "密码",
            "手机统一登录", "统一登录", "立即登录", "登录", "安全验证", "验证码",
            "账号", "帐号", "账号申诉", "安全中心", "忘记账号", "账号密码",
            "立即开通", "开通会员", "SVIP", "VIP", "网页无法打开", "轻松聊出趣",
            "我的装扮", "装扮商城", "全部装扮", "气泡商城", "个性装扮", "返回", "取消", "确认", "客服", "帮助",
            "QQ", "腾讯视频", "腾讯充值", "商品详情", "详情页", "立即购买", "立即使用", "续费", "暂不支持"
        )
        return value.startsWith("气泡") ||
            blocked.any { value.contains(it, ignoreCase = true) } ||
            value.startsWith("http", true) || value.startsWith("https", true) ||
            value.contains("com.tencent", true)
    }

    private fun showDetail(context: Context, row: JSONObject) {
        val id = row.optString("id")
        val preview = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpOf(context, 24), dpOf(context, 16), dpOf(context, 24), dpOf(context, 16))
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(TNTColors.paperBright, TNTColors.paper)).apply { cornerRadius = dpOf(context, 18).toFloat() }
            addView(TextView(context).apply {
                text = "TNT BUBBLE PREVIEW"
                textSize = 10f
                setTextColor(TNTColors.accent)
            })
            val nameView = TextView(context).apply {
                text = row.optString("name").takeUnless { isGenericBubbleName(it) } ?: "气泡 #$id"
                textSize = 18f
                setTextColor(TNTColors.ink)
                setPadding(0, dpOf(context, 10), 0, dpOf(context, 6))
            }
            addView(nameView)
            addView(TextView(context).apply {
                text = "✎  修改收藏名称"
                textSize = 12f
                setTextColor(TNTColors.accent)
                setPadding(0, 0, 0, dpOf(context, 8))
                setOnClickListener {
                    val input = EditText(context).apply {
                        setSingleLine(true)
                        setText(row.optString("name").takeUnless { isGenericBubbleName(it) }.orEmpty())
                        hint = "输入气泡名称"
                    }
                    AlertDialog.Builder(context)
                        .setTitle("修改气泡名称")
                        .setView(input)
                        .setPositiveButton("保存") { _, _ ->
                            val value = input.text.toString().trim()
                            if (value.isNotBlank() && !isGenericBubbleName(value)) {
                                row.put("name", value.take(40)).put("nameCustom", true)
                                persistMetadata(row)
                                nameView.text = value.take(40)
                                Toast.makeText(context, "名称已保存到本地气泡库", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(context, "名称不能为空或使用 QQ 登录页标题", Toast.LENGTH_SHORT).show()
                            }
                        }
                        .setNegativeButton("取消", null)
                        .showTNTStarfield(context)
                }
            })
            val image = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                adjustViewBounds = true
                background = GradientDrawable().apply {
                    cornerRadius = dpOf(context, 12).toFloat()
                    setColor(TNTColors.paperRaised)
                }
            }
            addView(image, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dpOf(context, 150)
            ).apply { bottomMargin = dpOf(context, 10) })
            loadBubbleImage(context, row, image, nameView)
            addView(TextView(context).apply {
                text = "气泡 ID  ·  $id"
                textSize = 13f
                setTextColor(TNTColors.textSecondary)
            })
            addView(TextView(context).apply {
                text = "查看官方气泡详情与图片  ↗"
                textSize = 13f
                setTextColor(TNTColors.accent)
                setPadding(0, dpOf(context, 14), 0, dpOf(context, 2))
                setOnClickListener { openOfficialDetail(context, row) }
            })
        }
        val detailScroll = ScrollView(context).apply {
            isFillViewport = true
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_ALWAYS
            isVerticalScrollBarEnabled = true
            isNestedScrollingEnabled = true
            // A dialog ScrollView measured WRAP_CONTENT collapses to its child height and then
            // cannot scroll on small screens. Pin its height so the content is scrollable.
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (context.resources.displayMetrics.heightPixels * 0.62f).toInt()
            )
            addView(preview, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        val detailDialog = AlertDialog.Builder(context).setTitle("气泡详情").setView(detailScroll)
            .setPositiveButton("应用此气泡") { _, _ ->
                if (!runCatching { moe.ono.hooks._core.factory.HookItemFactory.getItem(QQBubbleRedirect::class.java).isEnabled }.getOrDefault(false)) {
                    Toast.makeText(context, "请先开启气泡重定向功能", Toast.LENGTH_LONG).show()
                } else {
                    val applied = QQBubbleRedirect.createCacheFile(id)
                    Toast.makeText(
                        context,
                        if (applied) "已保存气泡 ID：$id，并请求刷新当前会话；若当前消息未更新，请切换聊天或重新进入会话，无需退出 QQ"
                        else "气泡 ID 已保存，但 QQ 缓存写入失败，请检查模块权限",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            .setNeutralButton("删除收藏") { _, _ -> remove(id); Toast.makeText(context, "已删除", Toast.LENGTH_SHORT).show() }
            .setNegativeButton("关闭", null).showTNTStarfield(context)
        detailDialog.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT,
            (context.resources.displayMetrics.heightPixels * 0.82f).toInt()
        )
    }

    /**
     * QQ's Kuikly detail page requires QQ's native page runtime. A plain Android
     * WebView is redirected to mqapi:// and can only show ERR_UNKNOWN_URL_SCHEME
     * or QQ's generic landing page, so open the HTTP detail URL in QQ directly.
     */
    private fun openOfficialDetail(context: Context, row: JSONObject) {
        val id = row.optString("id")
        if (!id.matches(Regex("[0-9]{1,12}"))) return
        val legacyUrl = "https://zb.vip.qq.com/v2/pages/newDetailPage?appid=2&itemid=$id"
        val kuiklyUrl = "https://club.vip.qq.com/openKuikly/vas_gxh_dress_detail" +
            "?open_kuikly_info=%7B%22bundle_name%22%3A%22vas_gxh_dress_detail%22%7D" +
            "&qqmc_config=vas_kuikly_config&page_name=vas_gxh_dress_detail&from=share" +
            "&kr_turbo_display=2_2143287&app_id=2&item_id=$id&bottom_nav_bar_immersive=1"

        fun open(url: String) {
            val launchedInQQ = runCatching {
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(url))
                        .setPackage("com.tencent.mobileqq")
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }.isSuccess
            if (!launchedInQQ) {
                val launchedExternal = runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }.isSuccess
                if (!launchedExternal) {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                    clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("QQ 气泡详情", url))
                    Toast.makeText(context, "无法启动浏览器，详情链接已复制", Toast.LENGTH_LONG).show()
                }
            }
        }

        AlertDialog.Builder(context)
            .setTitle("官方气泡详情 · $id")
            .setItems(arrayOf("兼容商城详情入口（优先）", "新版 Kuikly 详情入口", "复制新版详情链接")) { _, which ->
                when (which) {
                    0 -> open(legacyUrl)
                    1 -> open(kuiklyUrl)
                    2 -> {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                        clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("QQ 气泡详情", kuiklyUrl))
                        Toast.makeText(context, "已复制新版官方详情链接", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .showTNTStarfield(context)
    }

    /** Fetch preview images from QQ's public bubble preview CDN, not the Kuikly shell page. */
    private fun loadBubbleImage(context: Context, row: JSONObject, target: ImageView, nameTarget: TextView, resolveName: Boolean = true) {
        val id = row.optString("id")
        if (!id.matches(Regex("[0-9]{1,12}"))) return
        imageLoader.execute {
            if (resolveName && !row.optBoolean("nameCustom", false)) {
                if (isGenericBubbleName(row.optString("name"))) {
                    val fallbackName = "气泡 #$id"
                    row.put("name", fallbackName)
                    persistMetadata(row)
                    nameTarget.post { if (nameTarget.isAttachedToWindow) nameTarget.text = fallbackName }
                }
                val fetchedName = fetchBubbleName(id)
                if (!fetchedName.isNullOrBlank() && !isGenericBubbleName(fetchedName)) {
                    row.put("name", fetchedName)
                    persistMetadata(row)
                    nameTarget.post { if (nameTarget.isAttachedToWindow) nameTarget.text = fetchedName }
                }
            }
            val imageFile = runCatching {
                val dir = localDataDir()?.let { File(it, "bubble_images") } ?: return@runCatching null
                if (!dir.exists()) dir.mkdirs()
                File(dir, "$id.png")
            }.getOrNull()
            val localBitmap = imageFile?.takeIf { it.isFile }?.let { runCatching { BitmapFactory.decodeFile(it.absolutePath) }.getOrNull() }
            if (localBitmap != null) {
                target.post { if (target.isAttachedToWindow) target.setImageBitmap(localBitmap) }
                return@execute
            }
            val cachedUrl = row.optString("imageUrl").takeIf { it.startsWith("https://") }
            val candidates = listOfNotNull(
                cachedUrl,
                "https://tianquan.gtimg.cn/bubble/item/$id/newPreview1.png",
                "https://tianquan.gtimg.cn/bubble/item/$id/250x300_1.png"
            ).distinct()
            for (candidate in candidates) {
                val bitmap = runCatching {
                    val connection = (URL(candidate).openConnection() as HttpURLConnection).apply {
                        connectTimeout = 5000
                        readTimeout = 7000
                        instanceFollowRedirects = true
                        setRequestProperty("User-Agent", "Mozilla/5.0 TNT-Android")
                    }
                    try {
                        if (connection.responseCode !in 200..299 ||
                            !connection.contentType.orEmpty().startsWith("image/")) return@runCatching null
                        connection.inputStream.use { BitmapFactory.decodeStream(it) }
                    } finally { connection.disconnect() }
                }.getOrNull()
                if (bitmap != null) {
                    row.put("imageUrl", candidate)
                    persistMetadata(row)
                    runCatching {
                        imageFile?.let { file ->
                            file.parentFile?.let { if (!it.exists()) it.mkdirs() }
                            FileOutputStream(file).use { output ->
                                bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output)
                                output.flush()
                                output.fd.sync()
                            }
                        }
                    }
                    target.post { if (target.isAttachedToWindow) target.setImageBitmap(bitmap) }
                    return@execute
                }
            }
        }
    }

    /**
     * Resolve the real dress name from QQ's item-detail payload (bubble catalog app_id=2).
     *
     * The previous implementation fetched the public page without QQ's WebView
     * cookies. Tencent then returned the generic "手机统一登录" shell and its
     * title was sometimes mistaken for the bubble name. Read the QQ WebView
     * cookies, inspect item-specific JSON fields first, and reject login shells.
     */
    /**
     * Resolve the bubble display name.
     *
     * QQ keeps no public name table, and the mall detail page is a script-rendered shell that
     * only answers a real WebView with the account ticket. Three sources are tried in order:
     * local downloaded bubble resources, a real WebView on the detail page, then null.
     */
    private fun fetchBubbleName(id: String): String? {
        if (!id.matches(Regex("[0-9]{1,12}"))) return null
        localBubbleName(id)?.let { return it }
        webViewBubbleName(id)?.let { return it }
        return null
    }

    /**
     * Only accept a name from a structured product object whose own item ID matches.
     * A generic page title, navigation label, login shell or unrelated "name" field
     * is never considered a bubble name.
     */
    private fun nameFromJson(text: String, id: String): String? {
        if (!id.matches(Regex("[0-9]{1,12}"))) return null
        val root = runCatching { org.json.JSONTokener(text).nextValue() }.getOrNull() ?: return null

        // Require an item-scoped identifier. A generic page {id, title} is not a product.
        val strongIdKeys = setOf(
            "item_id", "itemid", "itemId", "goods_id", "goodsid", "goodsId",
            "dress_id", "dressid", "dressId", "bubble_id", "bubbleid", "bubbleId",
            "product_id", "productId"
        )
        val explicitNameKeys = listOf(
            "bubble_name", "bubbleName", "dress_name", "dressName",
            "item_name", "itemName", "goods_name", "goodsName",
            "theme_name", "themeName", "sub_name", "subName",
            "str_name", "strName", "product_name", "productName"
        )
        val productContext = Regex("(bubble|dress|product|goods|iteminfo|vas|theme)", RegexOption.IGNORE_CASE)

        fun idMatches(value: Any?): Boolean = when (value) {
            is String -> value.trim().removeSuffix(".0") == id
            is Number -> {
                val n = value.toDouble()
                n.isFinite() && n % 1.0 == 0.0 && n.toLong().toString() == id
            }
            else -> false
        }

        fun valid(value: String): Boolean {
            val name = value.trim().replace(Regex("\\s+"), " ")
            return name.length in 2..40 &&
                name.any { it.isLetterOrDigit() } &&
                !name.contains("http", true) &&
                !isGenericBubbleName(name) &&
                listOf("登录", "统一", "验证", "会员", "客服", "返回", "确认", "取消", "我的装扮", "装扮商城", "商品详情", "立即购买", "详情页", "气泡商城").none { name.contains(it) }
        }

        var budget = 5000
        var bestName: String? = null
        var bestScore = Int.MIN_VALUE
        fun visit(value: Any?, depth: Int, path: String) {
            if (value == null || depth > 14 || budget-- <= 0) return
            if (value is org.json.JSONObject) {
                val keys = value.keys().asSequence().toList()
                val strongMatched = strongIdKeys.any { key -> value.has(key) && idMatches(value.opt(key)) }
                val hasExplicitName = explicitNameKeys.any { value.opt(it) is String }
                val appId = value.optString("app_id", value.optString("appId"))
                val categoryMatches = appId.isBlank() || appId == "2"
                val genericIdMatched = value.has("id") && idMatches(value.opt("id")) &&
                    (appId == "2" || hasExplicitName || productContext.containsMatchIn(path))

                if (categoryMatches && (strongMatched || genericIdMatched)) {
                    for ((index, key) in explicitNameKeys.withIndex()) {
                        val candidate = value.optString(key).trim()
                        if (!valid(candidate)) continue
                        val score = (if (strongMatched) 100 else 60) +
                            (explicitNameKeys.size - index) +
                            (if (productContext.containsMatchIn(path)) 8 else 0)
                        if (score > bestScore) {
                            bestScore = score
                            bestName = candidate
                        }
                    }
                    val genericName = value.optString("name").trim()
                    if (valid(genericName)) {
                        val score = (if (strongMatched) 90 else 50) +
                            (if (productContext.containsMatchIn(path)) 8 else 0)
                        if (score > bestScore) {
                            bestScore = score
                            bestName = genericName
                        }
                    }
                }
                for (key in keys) visit(value.opt(key), depth + 1, "$path.$key")
            } else if (value is org.json.JSONArray) {
                for (index in 0 until value.length()) visit(value.opt(index), depth + 1, "$path[]")
            }
        }
        visit(root, 0, "")
        return bestName
    }

    /** QQ process context, for reading the host app's own data dir. */
    private fun appContext(): Context? {
        val runtime = runCatching { moe.ono.util.AppRuntimeHelper.getAppRuntime() }.getOrNull() ?: return null
        return runCatching {
            runtime.javaClass.getMethod("getApplication").invoke(runtime) as? Context
        }.getOrNull() ?: runCatching {
            Class.forName("android.app.ActivityThread")
                .getMethod("currentApplication").invoke(null) as? Context
        }.getOrNull()
    }

    /** QQ downloads bubble resources under its own data dir; those files carry the real name. */
    private fun localBubbleName(id: String): String? {
        val context = runCatching { ContextUtils.getCurrentActivity() }.getOrNull()
            ?: runCatching { appContext() }.getOrNull()
        val dataRoot = context?.filesDir?.parentFile?.takeIf { it.isDirectory }
            ?: File("/data/user/0/com.tencent.mobileqq").takeIf { it.canRead() }
            ?: return null

        val roots = listOf("files/vas", "files/QQ_VAS", "cache/vas", "files/bubble", "files/vas_bubble")
            .map { File(dataRoot, it) }
            .filter { it.isDirectory }
        if (roots.isEmpty()) return null

        var budget = 1200
        fun scan(dir: File, depth: Int): String? {
            if (budget-- <= 0 || depth > 5) return null
            val children = runCatching { dir.listFiles() }.getOrNull() ?: return null
            for (child in children) {
                if (budget <= 0) return null
                val name = child.name
                if (child.isDirectory && name.contains(id)) {
                    runCatching { child.listFiles() }.getOrNull()?.take(24)?.forEach { file ->
                        if (file.isFile && file.length() in 1..262144L &&
                            (file.name.endsWith(".json") || file.name.endsWith(".cfg") || file.name.endsWith(".txt"))
                        ) {
                            val text = runCatching { file.readText() }.getOrNull().orEmpty()
                            nameFromJson(text, id)?.let { return it }
                        }
                    }
                }
                if (child.isDirectory) scan(child, depth + 1)?.let { return it }
            }
            return null
        }
        for (root in roots) scan(root, 0)?.let { return it }
        return null
    }

    private fun resolveBubbleNameAsync(context: Context, id: String) {
        imageLoader.execute {
            val resolved = runCatching { webViewBubbleName(id) }.getOrNull()
                ?.takeUnless { isGenericBubbleName(it) } ?: return@execute
            val rows = read()
            var changed = false
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                if (row.optString("id") != id) continue
                if (isGenericBubbleName(row.optString("name")) && !row.optBoolean("nameCustom", false)) {
                    row.put("name", resolved).put("nameSource", "qq-kuikly")
                        .put("nameResolvedAt", System.currentTimeMillis())
                    changed = true
                }
            }
            if (changed) {
                persist(rows)
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    Toast.makeText(context, "已获取官方气泡名称：$resolved", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun webViewBubbleName(id: String): String? {
        if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return null
        val activity = runCatching { ContextUtils.getCurrentActivity() }.getOrNull() ?: return null
        val latch = java.util.concurrent.CountDownLatch(1)
        val holder = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val webRef = java.util.concurrent.atomic.AtomicReference<WebView?>()
        activity.runOnUiThread {
            runCatching {
                val web = WebView(activity)
                webRef.set(web)
                web.settings.javaScriptEnabled = true
                web.settings.domStorageEnabled = true
                web.settings.databaseEnabled = true
                web.settings.loadsImagesAutomatically = true
                web.settings.userAgentString = web.settings.userAgentString + " QQ/9.3.85"
                web.isClickable = false
                web.isFocusable = false
                web.alpha = 0.01f
                // A 1x1 WebView never lays out Kuikly product cards correctly. Keep a real
                // mobile viewport off-screen so item-scoped DOM and JSON can finish rendering.
                web.translationX = -10000f
                val cookies = CookieManager.getInstance()
                cookies.setAcceptCookie(true)
                cookies.setAcceptThirdPartyCookies(web, true)
                cookies.flush()
                (activity.window?.decorView as? ViewGroup)?.addView(
                    web, ViewGroup.LayoutParams(dpOf(activity, 360), dpOf(activity, 640))
                )
                web.webViewClient = object : WebViewClient() {
                    private var attempts = 0
                    private fun inspect(view: WebView) {
                        val js = """
                            (function() {
                              try {
                                var target = "$id";
                                var strongIdKeys = ["item_id","itemid","itemId","goods_id","goodsid","goodsId","dress_id","dressid","dressId","bubble_id","bubbleid","bubbleId","product_id","productId"];
                                var explicitNameKeys = ["bubble_name","bubbleName","dress_name","dressName","item_name","itemName","goods_name","goodsName","theme_name","themeName","sub_name","subName","str_name","strName","product_name","productName"];
                                var productContext = /(?:bubble|dress|product|goods|iteminfo|vas|theme)/i;
                                function valid(v) {
                                  if (typeof v !== "string") return false;
                                  v = v.replace(/\s+/g," ").trim();
                                  return v.length >= 2 && v.length <= 40 && /[\u4e00-\u9fffA-Za-z]/.test(v) &&
                                    !/(找回密码|忘记密码|手机统一登录|统一登录|立即登录|登录|安全验证|验证码|会员|客服|返回|确认|取消|我的装扮|装扮商城|气泡商城|商品详情|立即购买|详情页)/.test(v) &&
                                    !/^(QQ|SVIP|VIP|TNT)(\b|$)/i.test(v) && !/^https?:/i.test(v);
                                }
                                var seen = 0;
                                function walk(node, depth, path) {
                                  if (!node || depth > 14 || seen++ > 5000) return null;
                                  path = path || "";
                                  if (Array.isArray(node)) {
                                    for (var i=0;i<node.length;i++) { var v=walk(node[i],depth+1,path+"[]"); if(v) return v; }
                                    return null;
                                  }
                                  if (typeof node !== "object") return null;
                                  var keys = Object.keys(node);
                                  var strongMatched = keys.some(function(k){return strongIdKeys.indexOf(k)>=0 && String(node[k])===target;});
                                  var hasExplicitName = explicitNameKeys.some(function(k){return typeof node[k]==="string";});
                                  var appId = String(node.app_id || node.appId || "");
                                  var categoryMatches = !appId || appId==="2";
                                  var genericIdMatched = String(node.id || "")===target &&
                                    (appId==="2" || hasExplicitName || productContext.test(path));
                                  if (categoryMatches && (strongMatched || genericIdMatched)) {
                                    for (var n=0;n<explicitNameKeys.length;n++) {
                                      var candidate=node[explicitNameKeys[n]];
                                      if (valid(candidate)) return candidate.replace(/\s+/g," ").trim();
                                    }
                                    if (valid(node.name)) return node.name.replace(/\s+/g," ").trim();
                                  }
                                  for (var j=0;j<keys.length;j++) {
                                    var child=node[keys[j]];
                                    if (child && typeof child==="object") {
                                      var found=walk(child,depth+1,path+"."+keys[j]);
                                      if(found) return found;
                                    }
                                  }
                                  return null;
                                }
                                var roots = [];
                                ["__INITIAL_STATE__","__INITIAL_DATA__","__APP_DATA__","__NUXT__","__NEXT_DATA__","__APOLLO_STATE__","__PRELOADED_STATE__"].forEach(function(k) {
                                  try { if (window[k]) roots.push(window[k]); } catch(e) {}
                                });
                                // The mall page loads its item payload asynchronously after DOM ready.
                                // Fetch only same-origin item/detail JSON resources; never use document.title.
                                var cacheKey = "__tntBubbleDetail_" + target;
                                var fetchedUrls = window[cacheKey + "_urls"] || (window[cacheKey + "_urls"] = {});
                                var urls = (performance.getEntriesByType("resource") || []).map(function(e){return e.name;})
                                  .filter(function(u) {
                                    try {
                                      var parsed = new URL(u);
                                      return parsed.origin === location.origin && /(api|detail|item|goods|dress|vas)/i.test(parsed.pathname + parsed.search);
                                    } catch(e) { return false; }
                                  }).slice(-32);
                                urls.forEach(function(u) {
                                  if (fetchedUrls[u]) return;
                                  fetchedUrls[u] = true;
                                  fetch(u, {credentials:"include"}).then(function(r){return r.text();}).then(function(body) {
                                    try {
                                      var data = JSON.parse(body);
                                      var found = walk(data, 0, "");
                                      if (found) window[cacheKey + "_name"] = found;
                                    } catch(e) {}
                                  }).catch(function(){});
                                });
                                Array.prototype.forEach.call(document.querySelectorAll('script[type="application/json"],script#__NEXT_DATA__,script[data-state]'),function(script) {
                                  try { var parsed=JSON.parse(script.textContent||""); if(parsed) roots.push(parsed); } catch(e) {}
                                });
                                var result = null;
                                for (var r=0;r<roots.length && !result;r++) result=walk(roots[r],0,"");
                                if (!result) result = window[cacheKey + "_name"] || null;
                                if (!result) {
                                  var nodes = document.querySelectorAll("[data-item-id],[data-itemid],[item-id],[data-goods-id],[data-dress-id],[data-bubble-id],[data-product-id]");
                                  for (var x=0;x<nodes.length && !result;x++) {
                                    var el=nodes[x];
                                    var vals=[el.getAttribute("data-item-id"),el.getAttribute("data-itemid"),el.getAttribute("item-id"),el.getAttribute("data-goods-id"),el.getAttribute("data-dress-id"),el.getAttribute("data-bubble-id"),el.getAttribute("data-product-id")];
                                    if (!vals.some(function(v){return v && String(v)===target;})) continue;
                                    var direct=[el.getAttribute("data-bubble-name"),el.getAttribute("data-item-name"),el.getAttribute("data-goods-name"),el.getAttribute("data-dress-name"),el.getAttribute("data-product-name")];
                                    for(var d=0;d<direct.length && !result;d++) if(valid(direct[d])) result=direct[d].trim();
                                    var names=el.querySelectorAll('[data-bubble-name],[data-item-name],[data-goods-name],[data-dress-name],[data-product-name],[class*="item-name"],[class*="goods-name"],[class*="dress-name"],[class*="bubble-name"]');
                                    for(var y=0;y<names.length && !result;y++) {
                                      var child=names[y];
                                      var candidate=child.getAttribute("data-bubble-name")||child.getAttribute("data-item-name")||child.getAttribute("data-goods-name")||child.getAttribute("data-dress-name")||child.getAttribute("data-product-name")||child.textContent||"";
                                      if(valid(candidate)) result=candidate.replace(/\s+/g," ").trim();
                                    }
                                  }
                                }
                                return JSON.stringify({appId:2,itemId:target, matched:!!result, name:result});
                              } catch(e) { return JSON.stringify({itemId:target,matched:false,name:null}); }
                            })()
                        """.trimIndent()
                        view.evaluateJavascript(js) { raw ->
                            val name = parseRenderedName(raw, id)
                            if (!name.isNullOrBlank() || attempts++ >= 15) {
                                holder.set(name)
                                latch.countDown()
                            } else view.postDelayed({ inspect(view) }, 700L)
                        }
                    }
                    override fun onPageFinished(view: WebView, url: String) {
                        view.postDelayed({ inspect(view) }, 500L)
                    }
                }
                web.loadUrl("https://club.vip.qq.com/openKuikly/vas_gxh_dress_detail?app_id=2&item_id=$id")
            }.onFailure { latch.countDown() }
        }
        runCatching { latch.await(20, java.util.concurrent.TimeUnit.SECONDS) }
        activity.runOnUiThread {
            runCatching {
                webRef.get()?.stopLoading()
                (webRef.get()?.parent as? ViewGroup)?.removeView(webRef.get())
                webRef.get()?.destroy()
            }
        }
        return holder.get()
    }

    private fun parseRenderedName(raw: String?, expectedId: String): String? {
        if (raw.isNullOrBlank() || raw == "null") return null
        val payload = runCatching {
            org.json.JSONObject(org.json.JSONTokener(raw).nextValue().toString())
        }.getOrNull() ?: return null
        if (!payload.optBoolean("matched", false) ||
            payload.optString("itemId") != expectedId ||
            payload.optInt("appId", 0) != 2) return null
        val name = payload.optString("name").trim().replace(Regex("\\s+"), " ")
        if (name.length !in 2..40 || !name.any { it.isLetterOrDigit() } ||
            isGenericBubbleName(name) ||
            listOf("找回密码", "手机统一登录", "登录", "统一", "安全验证", "验证码", "会员", "客服", "返回", "确认", "取消", "我的装扮", "装扮商城", "商品详情", "立即购买", "详情页").any { name.contains(it) }
        ) return null
        return name
    }

    private fun persistMetadata(updated: JSONObject) {
        val rows = read()
        for (i in 0 until rows.length()) {
            val item = rows.optJSONObject(i) ?: continue
            if (item.optString("id") == updated.optString("id")) {
                if (updated.has("imageUrl")) item.put("imageUrl", updated.optString("imageUrl"))
                if (updated.has("name")) item.put("name", updated.optString("name"))
            }
        }
        persist(rows)
    }
}
