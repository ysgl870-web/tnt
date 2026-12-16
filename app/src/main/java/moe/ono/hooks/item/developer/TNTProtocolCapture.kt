package moe.ono.hooks.item.developer

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.tencent.qphone.base.remote.FromServiceMsg
import com.tencent.qphone.base.remote.ToServiceMsg
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import moe.ono.config.ConfigManager
import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.FunProtoData
import moe.ono.util.FunProtoData.getUnpPackage
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import moe.ono.constants.Constants
import java.util.concurrent.atomic.AtomicBoolean

@HookItem(
    path = "抓取区/协议抓取",
    description = "监听 QQ 原生请求与响应，并从消息结构中提取 Ark 数据；本地保存，可复制 PB HEX/JSON。"
)
class TNTProtocolCaptureHook : BaseSwitchFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) = installCaptureHooks(classLoader)

    companion object {
        private val installed = AtomicBoolean(false)

        @JvmStatic
        fun installCaptureHooks(classLoader: ClassLoader) {
            if (!installed.compareAndSet(false, true)) return
            var hooked = 0
            runCatching {
                val appClass = XposedHelpers.findClassIfExists("com.tencent.common.app.AppInterface", classLoader)
                if (appClass != null) {
                    appClass.methods.filter { method ->
                        method.name == "sendToService" && method.parameterTypes.any { it == ToServiceMsg::class.java }
                    }.forEach { method ->
                        XposedBridge.hookMethod(method, object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                runCatching {
                                    val msg = param.args.firstOrNull { it is ToServiceMsg } as? ToServiceMsg ?: return
                                    val bytes = readBytes(msg)
                                    if (bytes.isNotEmpty()) TNTProtocolCapture.recordPacket("OUT", readCommand(msg), bytes)
                                }
                            }
                        })
                        hooked++
                    }
                }
            }.onFailure { android.util.Log.e("TNTProtocolCapture", "AppInterface hook failed", it) }

            runCatching {
                val companion = XposedHelpers.findClassIfExists("moe.ono.service.QQInterfaces\$Companion", classLoader)
                companion?.declaredMethods?.filter { it.name == "sendBuffer" }?.forEach { method ->
                    XposedBridge.hookMethod(method, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            runCatching {
                                val command = param.args.getOrNull(0) as? String ?: return
                                val bytes = param.args.getOrNull(2) as? ByteArray ?: return
                                TNTProtocolCapture.recordPacket("OUT/TNT", command, bytes)
                            }
                        }
                    })
                    hooked++
                }
            }.onFailure { android.util.Log.w("TNTProtocolCapture", "TNT sendBuffer fallback hook failed", it) }

            runCatching {
                val serviceClass = XposedHelpers.findClassIfExists("com.tencent.mobileqq.service.MobileQQServiceBase", classLoader)
                serviceClass?.methods?.filter { method ->
                    method.parameterTypes.any { it == FromServiceMsg::class.java } &&
                        method.parameterTypes.any { it == ToServiceMsg::class.java }
                }?.forEach { method ->
                    XposedBridge.hookMethod(method, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            runCatching {
                                val from = param.args.firstOrNull { it is FromServiceMsg } as? FromServiceMsg ?: return
                                val to = param.args.firstOrNull { it is ToServiceMsg } as? ToServiceMsg
                                val cmd = to?.let { readCommand(it) } ?: "QQ_RESPONSE"
                                val bytes = readBytes(from)
                                if (bytes.isNotEmpty()) {
                                    recordResponse(cmd, bytes)
                                }
                            }
                        }
                    })
                    hooked++
                }
            }.onFailure { android.util.Log.e("TNTProtocolCapture", "response hook failed", it) }
            android.util.Log.i("TNTProtocolCapture", "native protocol hooks installed: $hooked")
            if (hooked == 0) installed.set(false)
        }

        private fun readCommand(message: Any): String {
            message.javaClass.methods.firstOrNull {
                it.parameterTypes.isEmpty() && it.name in setOf("getServiceCmd", "getCmd", "getServiceName")
            }?.let { method -> runCatching { method.invoke(message)?.toString() }.getOrNull()?.let { if (it.isNotBlank()) return it } }
            return "QQ_REQUEST"
        }

        private fun readBytes(target: Any): ByteArray {
            target.javaClass.methods.firstOrNull {
                it.parameterTypes.isEmpty() && (it.name == "getWupBuffer" || it.name == "getBuffer")
            }?.let { method -> runCatching { method.invoke(target) as? ByteArray }.getOrNull()?.let { return it } }
            generateSequence(target.javaClass as Class<*>?) { it.superclass }.forEach { type ->
                type.declaredFields.firstOrNull { it.name.contains("wupBuffer", true) || it.name == "buffer" }?.let { field ->
                    runCatching { field.isAccessible = true; field.get(target) as? ByteArray }.getOrNull()?.let { return it }
                }
            }
            return byteArrayOf()
        }

        private fun recordResponse(command: String, bytes: ByteArray) {
            // Message-pull responses are parsed only for a pending bubble save; never archived.
            if (command.contains("PbGetGroupMsg", true) || command.contains("PbGetOneDayRoamMsg", true) ||
                command.contains("PbGetC2CMsg", true)) {
                runCatching {
                    val proto = FunProtoData()
                    proto.fromBytes(getUnpPackage(bytes))
                    TNTBubbleLibrary.onPulledMessage(proto.toJSON().toString())
                }.onFailure { android.util.Log.w("TNTProtocolCapture", "message-pull parse failed", it) }
                return
            }
            TNTProtocolCapture.recordPacket("IN", command, bytes)
        }
    }


}

@HookItem(
    path = "抓取区/协议保存查看",
    description = "查看、复制和导出捕获的 QQ PB 请求、响应与 Ark 结构。"
)
class TNTProtocolCaptureViewer : BaseClickableFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) = Unit
    override fun onClick(context: Context) = TNTProtocolCapture.show(context)
}

object TNTProtocolCapture {
    private const val KEY = "tnt.protocol.capture.v2"
    private const val KEY_LAST_PULL = "tnt.last.pulled.proto.json"
    private const val MAX_RECORDS = 30
    private const val MAX_BYTES = 16 * 1024

    @Synchronized
    fun recordPacket(direction: String, command: String, payload: ByteArray) {
        if (payload.isEmpty() || !isCaptureEnabled() || !shouldCaptureCommand(command)) return
        val decoded = decodeWup(payload)
        record(direction, command, payload, decoded)
    }

    private fun shouldCaptureCommand(command: String): Boolean {
        val c = command.trim().lowercase()
        if (c.isBlank() || c == "qq_request" || c == "qq_response") return false
        // Never archive ordinary chat content or message delivery traffic.
        val excluded = listOf("messagesvc", "msgsvc", "msgpush", "sendmsg", "sendmessage",
            "pbgetgroupmsg", "pbgetc2cmsg", "pbgetonedayroammsg", "recallmsg", "message")
        if (excluded.any { c.contains(it) }) return false
        // Keep structured feature/API calls instead of indiscriminately recording every request.
        val included = listOf("ark", "vas", "bubble", "gxh", "profile", "group", "friend",
            "query", "get", "search", "setting", "config", "struct", "aio", "qzone", "sso")
        return included.any { c.contains(it) }
    }

    @JvmStatic
    fun isCaptureEnabled(): Boolean = runCatching {
        ConfigManager.getDefaultConfig().getBooleanOrFalse(Constants.PrekXXX + "抓取区/协议抓取")
    }.getOrDefault(false)

    @JvmStatic
    fun toggleCapture(): Boolean {
        val enabled = !isCaptureEnabled()
        ConfigManager.getDefaultConfig().edit()
            .putBoolean(Constants.PrekXXX + "抓取区/协议抓取", enabled).commit()
        return isCaptureEnabled()
    }

    @Synchronized
    fun recordStructured(kind: String, command: String, value: String) {
        if (!isCaptureEnabled()) return
        val bytes = value.toByteArray(Charsets.UTF_8)
        record("DATA", "$kind/$command", bytes, value)
    }

    private fun record(direction: String, command: String, payload: ByteArray, decoded: String) {
        val safeBytes = payload.copyOf(minOf(payload.size, MAX_BYTES))
        val rows = read()
        rows.put(JSONObject()
            .put("direction", direction)
            .put("command", command.take(180))
            .put("time", System.currentTimeMillis())
            .put("size", payload.size)
            .put("truncated", payload.size > MAX_BYTES)
            .put("hex", safeBytes.joinToString("") { "%02X".format(it) })
            .put("decoded", decoded.take(32 * 1024)))
        while (rows.length() > MAX_RECORDS) rows.remove(0)
        val value = rows.toString()
        ConfigManager.getDefaultConfig().edit().putString(KEY, value).commit()
        runCatching {
            val root = ConfigManager.getDefaultConfig().file?.parentFile ?: return@runCatching
            val dir = File(root, "tnt_local_data")
            if (!dir.exists() && !dir.mkdirs()) return@runCatching
            val target = File(dir, "protocol_records.json")
            val temp = File(dir, "protocol_records.json.tmp")
            FileOutputStream(temp).use { stream ->
                stream.write(value.toByteArray(Charsets.UTF_8))
                stream.fd.sync()
            }
            if (!temp.renameTo(target)) { temp.copyTo(target, overwrite = true); temp.delete() }
        }
    }

    private fun decodeWup(bytes: ByteArray): String = runCatching {
        val proto = FunProtoData()
        proto.fromBytes(getUnpPackage(bytes))
        proto.toJSON().toString()
    }.getOrDefault("")

    fun extractArkPayload(element: Any): String {
        val chunks = LinkedHashSet<String>()
        val queue = ArrayDeque<Pair<Any, Int>>()
        queue.add(element to 0)
        val seen = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Any, Boolean>())
        while (queue.isNotEmpty() && seen.size < 80) {
            val (value, depth) = queue.removeFirst()
            if (!seen.add(value) || depth > 4) continue
            if (value is String) {
                if (value.trim().startsWith("{") || value.trim().startsWith("<")) chunks.add(value.take(32_000))
                continue
            }
            if (value is Number || value is Boolean || value.javaClass.isPrimitive) continue
            value.javaClass.methods.filter {
                it.parameterTypes.isEmpty() && it.name.startsWith("get") &&
                    (it.name.contains("ark", true) || it.name.contains("json", true) ||
                     it.name.contains("content", true) || it.name.contains("payload", true) ||
                     it.name.contains("data", true))
            }.take(24).forEach { method ->
                runCatching { method.invoke(value) }.getOrNull()?.let { child ->
                    if (child is String) {
                        if (child.trim().startsWith("{") || child.trim().startsWith("<")) chunks.add(child.take(32_000))
                    } else if (child != null) queue.add(child to depth + 1)
                }
            }
            value.javaClass.declaredFields.filter {
                it.name.contains("ark", true) || it.name.contains("json", true) ||
                    it.name.contains("content", true) || it.name.contains("payload", true) ||
                    it.name.contains("data", true)
            }.take(24).forEach { field ->
                runCatching { field.isAccessible = true; field.get(value) }.getOrNull()?.let { child ->
                    if (child is String) {
                        if (child.trim().startsWith("{") || child.trim().startsWith("<")) chunks.add(child.take(32_000))
                    } else if (child != null) queue.add(child to depth + 1)
                }
            }
        }
        return chunks.joinToString("\n---\n").take(64_000)
    }

    @JvmStatic
    fun clearRecords() {
        ConfigManager.getDefaultConfig().edit().putString(KEY, "[]").commit()
        runCatching {
            val root = ConfigManager.getDefaultConfig().file?.parentFile ?: return@runCatching
            val dir = File(root, "tnt_local_data")
            File(dir, "protocol_records.json").delete()
            dir.listFiles()?.filter { it.isFile && it.name == "protocol_records.json.tmp" }?.forEach { it.delete() }
        }
    }

    private fun read(): JSONArray {
        val durable = runCatching {
            val root = ConfigManager.getDefaultConfig().file?.parentFile
            val file = root?.let { File(File(it, "tnt_local_data"), "protocol_records.json") }
            if (file?.isFile == true) JSONArray(file.readText(Charsets.UTF_8)) else null
        }.getOrNull()
        if (durable != null) {
            runCatching { ConfigManager.getDefaultConfig().edit().putString(KEY, durable.toString()).commit() }
            return durable
        }
        val fallback = runCatching {
            JSONArray(ConfigManager.getDefaultConfig().getStringOrDefault(KEY, "[]"))
        }.getOrDefault(JSONArray())
        if (fallback.length() > 0) {
            runCatching {
                val root = ConfigManager.getDefaultConfig().file?.parentFile ?: return@runCatching
                val dir = File(root, "tnt_local_data")
                if (!dir.exists()) dir.mkdirs()
                File(dir, "protocol_records.json").writeText(fallback.toString(), Charsets.UTF_8)
            }
        }
        return fallback
    }

    fun show(context: Context) {
        val rows = read()
        val labels = (0 until rows.length()).map { i ->
            val row = rows.optJSONObject(i) ?: JSONObject()
            val time = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.getDefault())
                .format(java.util.Date(row.optLong("time")))
            "$time · ${row.optString("direction")} · ${row.optString("command")} · ${row.optInt("size")} B"
        }.toMutableList()
        labels.add("导出全部协议记录")
        labels.add("清空协议记录（${rows.length()}）")
        AlertDialog.Builder(context).setTitle("TNT · 协议记录（${rows.length()}）")
            .setItems(labels.toTypedArray()) { _, which ->
                when {
                    which < rows.length() -> showDetail(context, rows.optJSONObject(which) ?: return@setItems)
                    which == rows.length() -> copy(context, "TNT 协议记录", rows.toString(2))
                    else -> AlertDialog.Builder(context).setTitle("清空协议记录？")
                        .setMessage("仅清除 TNT 本地保存的数据。")
                        .setPositiveButton("清空") { _, _ ->
                            clearRecords()
                            Toast.makeText(context, "协议记录已清空（本地备份同步删除）", Toast.LENGTH_SHORT).show()
                        }.setNegativeButton("取消", null).showTNTStarfield(context)
                }
            }
            .setNeutralButton("按分类查看") { _, _ -> showCategories(context, rows) }
            .setNegativeButton("关闭", null).showTNTStarfield(context)
    }

    private fun categoryOf(command: String): String {
        val value = command.lowercase(java.util.Locale.ROOT)
        return when {
            value.contains("ark") || value.contains("struct") -> "卡片 / Ark"
            value.contains("bubble") || value.contains("vas") || value.contains("gxh") -> "气泡 / 装扮"
            value.contains("profile") || value.contains("friend") -> "好友 / 资料"
            value.contains("group") -> "群组"
            value.contains("setting") || value.contains("config") -> "设置 / 配置"
            value.contains("search") || value.contains("query") -> "查询 / 搜索"
            else -> "其他协议"
        }
    }

    private fun showCategories(context: Context, rows: JSONArray) {
        val groups = (0 until rows.length()).mapNotNull { index ->
            rows.optJSONObject(index)?.let { index to it }
        }.groupBy { categoryOf(it.second.optString("command")) }
        val categories = groups.keys.sorted()
        if (categories.isEmpty()) {
            Toast.makeText(context, "暂无协议记录", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(context).setTitle("协议分类")
            .setItems(categories.map { "$it（${groups[it]?.size ?: 0}）" }.toTypedArray()) { _, which ->
                val category = categories[which]
                val items = groups[category].orEmpty()
                val labels = items.map { (_, row) ->
                    val time = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.getDefault())
                        .format(java.util.Date(row.optLong("time")))
                    "$time · ${row.optString("direction")} · ${row.optString("command")}"
                }
                AlertDialog.Builder(context).setTitle(category)
                    .setItems(labels.toTypedArray()) { _, index ->
                        items.getOrNull(index)?.second?.let { showDetail(context, it) }
                    }
                    .setPositiveButton("导出本分类") { _, _ ->
                        val export = JSONArray().apply { items.forEach { put(JSONObject(it.second.toString())) } }
                        copy(context, category, export.toString(2))
                    }
                    .setNegativeButton("返回") { _, _ -> show(context) }
                    .showTNTStarfield(context)
            }
            .setNegativeButton("关闭", null).showTNTStarfield(context)
    }

    private fun showDetail(context: Context, row: JSONObject) {
        val decoded = row.optString("decoded")
        val hex = row.optString("hex")
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpOf(context, 24), dpOf(context, 12), dpOf(context, 24), dpOf(context, 8))
            addView(TextView(context).apply {
                text = "方向：${row.optString("direction")}\n命令：${row.optString("command")}\n时间：${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(row.optLong("time")))}\n长度：${row.optInt("size")} 字节${if (row.optBoolean("truncated")) "（HEX 已截断）" else ""}"
                textSize = 13f
            })
            if (decoded.isNotBlank()) {
                addView(TextView(context).apply {
                    text = "解码 JSON / Ark 数据"
                    setTypeface(Typeface.DEFAULT, Typeface.BOLD); textSize = 12f; setPadding(0, dpOf(context, 12), 0, dpOf(context, 6))
                })
                addView(TextView(context).apply {
                    text = decoded; setTypeface(Typeface.MONOSPACE); textSize = 11f
                    setTextIsSelectable(true)
                })
            }
            addView(TextView(context).apply {
                text = "PROTOBUF HEX"; setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                textSize = 11f; setPadding(0, dpOf(context, 14), 0, dpOf(context, 6))
            })
            addView(TextView(context).apply {
                text = hex.chunked(96).joinToString("\n"); setTypeface(Typeface.MONOSPACE)
                textSize = 11f; setTextIsSelectable(true)
            })
        }
        val scroll = ScrollView(context).apply { addView(body) }
        val assistantPayload = toAssistantPayload(row)
        AlertDialog.Builder(context).setTitle("协议包详情").setView(scroll)
            .setPositiveButton("复制 HEX") { _, _ -> copy(context, "protobuf-hex", hex) }
            .setNeutralButton(if (assistantPayload != null) "交给 QQ 协议助手" else if (decoded.isNotBlank()) "复制 JSON" else "复制记录") { _, _ ->
                if (assistantPayload != null) {
                    runCatching {
                        moe.ono.creator.PacketHelperDialog.createView(null, context, assistantPayload)
                    }.onFailure {
                        Toast.makeText(context, "无法打开 QQ 协议助手：" + (it.message ?: "未知错误"), Toast.LENGTH_LONG).show()
                    }
                } else {
                    copy(context, "protocol-json", if (decoded.isNotBlank()) decoded else row.toString(2))
                }
            }
            .setNegativeButton("关闭", null).showTNTStarfield(context)
    }

    private fun toAssistantPayload(row: JSONObject): String? {
        val decoded = row.optString("decoded")
        if (decoded.isBlank()) return null
        return runCatching {
            val root = JSONObject(decoded)
            val elements = root.optJSONObject("6")?.optJSONObject("3")
                ?.optJSONObject("1")?.opt("2")
            when (elements) {
                is JSONArray -> elements.toString()
                is JSONObject -> JSONArray().put(elements).toString()
                else -> if (row.optString("command").startsWith("ARK/") && root.has("app")) decoded else null
            }
        }.getOrNull()
    }

    private fun copy(context: Context, label: String, value: String) {
        runCatching {
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText(label, value))
            Toast.makeText(context, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
        }.onFailure { Toast.makeText(context, "复制失败", Toast.LENGTH_SHORT).show() }
    }
}
