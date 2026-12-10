package moe.ono.hooks.item.developer

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.tencent.qqnt.kernel.nativeinterface.MsgRecord
import moe.ono.hooks.base.api.QQMessageViewListener
import java.util.WeakHashMap
import moe.ono.config.ConfigManager
import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.hooks.item.chat.QQBubbleRedirect
import moe.ono.util.ContextUtils
import org.json.JSONArray
import org.json.JSONObject

@HookItem(
    path = "抓取区/重定向气泡保存",
    description = "在抓取区控件探测器中选中消息控件并保存对应气泡；悬浮窗中可查看、命名、应用和删除本地收藏。需要先拉取该消息并启用气泡重定向。"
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

    override fun onViewUpdateAfter(msgItemView: View, msgRecord: Any) {
        val record = msgRecord as? MsgRecord ?: return
        synchronized(messageViews) { messageViews[msgItemView] = record }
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
    /** Save the bubble associated with the currently selected message control in the inspector. */
    fun saveFromMessageView(context: Context, selected: View) {
        val selectedRecord = findMessageRecord(selected)
            ?: runCatching { moe.ono.config.CacheConfig.getMsgRecord() }.getOrNull()
        var current: View? = selected
        var record: Any? = null
        var depth = 0
        while (current != null && depth++ < 12 && record == null) {
            record = runCatching {
                current!!.javaClass.methods.firstOrNull {
                    it.parameterTypes.isEmpty() && it.name == "getMsgRecord"
                }?.invoke(current)
            }.getOrNull()
            current = current?.parent as? View
        }
        // QQMessageFetcher stores the exact pulled MsgRecord. Its serialized protobuf tree
        // contains the bubble id at 6 -> 3 -> 1 -> 2 -> [0] -> 37 -> 16.
        val pulledJson = runCatching {
            moe.ono.config.ConfigManager.getDefaultConfig()
                .getStringOrDefault("tnt.last.pulled.proto.json", "")
        }.getOrDefault("")
        val expectedSeq = readLong(selectedRecord, "getMsgSeq")
        val responseMatches = responseMatchesMessage(pulledJson, expectedSeq)
        val id = (if (responseMatches) extractBubbleIdFromJson(pulledJson) else "")
            .takeIf { it.isNotBlank() && it != "0" }
            ?: record?.let { extractBubbleId(it) }
                ?.takeIf { it.isNotBlank() && it != "0" }
            ?: selectedRecord?.let { extractBubbleId(it) }
                ?.takeIf { it.isNotBlank() && it != "0" }
            .orEmpty()
        if (id.isBlank() || id == "0") {
            Toast.makeText(context, "没有读取到这条消息的气泡 ID。请先对当前消息点击「拉取」，等待拉取完成后再保存；不要使用其他消息的拉取结果。", Toast.LENGTH_LONG).show()
            return
        }
        val name = EditText(context).apply {
            hint = "给这个气泡起个名字"; setSingleLine(true); setText("气泡 $id")
        }
        AlertDialog.Builder(context)
            .setTitle("保存本消息气泡")
            .setMessage("识别到当前消息使用的气泡 ID：$id")
            .setView(name)
            .setPositiveButton("保存到气泡库") { _, _ ->
                add(context, id, name.text.toString().trim().ifBlank { "气泡 $id" }.take(40))
                Toast.makeText(context, "已保存，可在悬浮窗「气泡重定向」中查看和使用", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null).show()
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

            val fromElements = findField37(elements, 0)
            val result = if (fromElements > 0L) fromElements else findField37(root, 0)
            result.takeIf { it > 0L }?.toString().orEmpty()
        }.getOrDefault("")
    }

    private fun extractBubbleId(record: Any): String {
        // Prefer the observed QQNT response path from the user's pulled packet.
        val serialized = runCatching { record.toString() }.getOrDefault("")
        runCatching {
            val root = org.json.JSONObject(serialized)
            val id = root.optJSONObject("6")
                ?.optJSONObject("3")
                ?.optJSONObject("1")
                ?.optJSONArray("2")
                ?.optJSONObject(0)
                ?.optJSONObject("37")
                ?.optLong("16", 0L) ?: 0L
            if (id > 0L) return id.toString()
        }
        // Also handle Gson/JSON-like MsgRecord serializers and wrappers.
        runCatching {
            val root = org.json.JSONObject(serialized)
            fun find(node: Any?): String {
                if (node is org.json.JSONObject) {
                    val direct = node.optJSONObject("37")?.optLong("16", 0L) ?: 0L
                    if (direct > 0L) return direct.toString()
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
                row.put("name", name).put("updatedAt", System.currentTimeMillis())
                ConfigManager.getDefaultConfig().edit().putString(KEY, rows.toString()).apply()
                return
            }
        }
        rows.put(JSONObject().put("id", id).put("name", name).put("createdAt", System.currentTimeMillis()))
        ConfigManager.getDefaultConfig().edit().putString(KEY, rows.toString()).apply()
    }

    private fun read(): JSONArray = runCatching {
        JSONArray(ConfigManager.getDefaultConfig().getStringOrDefault(KEY, "[]"))
    }.getOrDefault(JSONArray())

    fun show(context: Context) {
        val rows = read()
        if (rows.length() == 0) {
            AlertDialog.Builder(context).setTitle("本地气泡收藏")
                .setMessage("还没有收藏气泡。请先启用「聊天与消息/气泡重定向」，拉取一条带气泡的消息，再在 TNT 控件探测器中选中该消息并点击「保存本消息气泡」。")
                .setPositiveButton("知道了", null).show()
            return
        }
        val labels = (0 until rows.length()).map { i ->
            val row = rows.getJSONObject(i)
            "◉  ${row.optString("name")}\nID：${row.optString("id")}"
        }.toTypedArray()
        AlertDialog.Builder(context).setTitle("本地气泡库 · ${rows.length()} 个")
            .setItems(labels) { _, which ->
                val row = rows.optJSONObject(which) ?: return@setItems
                showDetail(context, row)
            }
            .setNegativeButton("关闭", null).show()
    }

    private fun showDetail(context: Context, row: JSONObject) {
        val id = row.optString("id")
        val preview = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 16, 24, 16)
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF172A46.toInt(), 0xFF315B88.toInt())).apply { cornerRadius = 18f }
            addView(TextView(context).apply {
                text = "TNT BUBBLE PREVIEW"
                textSize = 10f
                setTextColor(0xFF9BD8FF.toInt())
            })
            addView(TextView(context).apply {
                text = row.optString("name")
                textSize = 18f
                setTextColor(Color.WHITE)
                setPadding(0, 10, 0, 6)
            })
            addView(TextView(context).apply {
                text = "气泡 ID  ·  $id"
                textSize = 13f
                setTextColor(0xFFDCEBFF.toInt())
            })
        }
        AlertDialog.Builder(context).setTitle("气泡详情").setView(preview)
            .setPositiveButton("应用此气泡") { _, _ ->
                if (!runCatching { moe.ono.hooks._core.factory.HookItemFactory.getItem(QQBubbleRedirect::class.java).isEnabled }.getOrDefault(false)) {
                    Toast.makeText(context, "请先开启气泡重定向功能", Toast.LENGTH_LONG).show()
                } else {
                    QQBubbleRedirect.createCacheFile(id)
                    Toast.makeText(context, "已设置气泡 ID：$id，重启 QQ 后生效", Toast.LENGTH_LONG).show()
                }
            }
            .setNeutralButton("删除收藏") { _, _ -> remove(id); Toast.makeText(context, "已删除", Toast.LENGTH_SHORT).show() }
            .setNegativeButton("关闭", null).show()
    }

    private fun remove(id: String) {
        val old = read()
        val next = JSONArray()
        for (i in 0 until old.length()) {
            val row = old.optJSONObject(i) ?: continue
            if (row.optString("id") != id) next.put(row)
        }
        ConfigManager.getDefaultConfig().edit().putString(KEY, next.toString()).apply()
    }
}
