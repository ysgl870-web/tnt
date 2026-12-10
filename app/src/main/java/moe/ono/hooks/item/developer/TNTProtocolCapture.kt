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
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers
import moe.ono.config.ConfigManager
import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Captures outgoing protobuf requests from the current QQ process.
 * Payloads remain on-device; records are bounded and can be cleared/exported by the user.
 */
@HookItem(
    path = "抓取区/协议抓取",
    description = "在本机记录 QQ 发出的协议请求（命令、时间、Protobuf 原始数据）；仅本地保存，最多保留 100 条。"
)
class TNTProtocolCaptureHook : BaseSwitchFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) {
        if (!installed.compareAndSet(false, true)) return
        runCatching {
            XposedHelpers.findAndHookMethod(
                "moe.ono.service.QQInterfaces\$Companion",
                classLoader,
                "sendBuffer",
                String::class.java,
                Boolean::class.javaPrimitiveType,
                ByteArray::class.java,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        runCatching {
                            val command = param.args.getOrNull(0) as? String ?: return
                            val bytes = param.args.getOrNull(2) as? ByteArray ?: return
                            TNTProtocolCapture.record(command, bytes)
                        }
                    }
                }
            )
        }.onFailure {
            installed.set(false)
            android.util.Log.e("TNTProtocolCapture", "Hook install failed", it)
        }
    }

    companion object {
        private val installed = AtomicBoolean(false)
    }
}

@HookItem(
    path = "抓取区/协议保存查看",
    description = "查看、复制和导出本机捕获的 QQ 协议包。"
)
class TNTProtocolCaptureViewer : BaseClickableFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) = Unit
    override fun onClick(context: Context) = TNTProtocolCapture.show(context)
}

object TNTProtocolCapture {
    private const val KEY = "tnt.protocol.capture.v1"
    private const val MAX_RECORDS = 100
    private const val MAX_BYTES = 48 * 1024

    @Synchronized
    fun record(command: String, payload: ByteArray) {
        if (payload.isEmpty()) return
        val safeBytes = payload.copyOf(minOf(payload.size, MAX_BYTES))
        val rows = read()
        val hex = safeBytes.joinToString("") { "%02X".format(it) }
        rows.put(JSONObject()
            .put("command", command.take(180))
            .put("time", System.currentTimeMillis())
            .put("size", payload.size)
            .put("truncated", payload.size > MAX_BYTES)
            .put("hex", hex))
        while (rows.length() > MAX_RECORDS) rows.remove(0)
        ConfigManager.getDefaultConfig().edit().putString(KEY, rows.toString()).apply()
    }

    private fun read(): JSONArray = runCatching {
        JSONArray(ConfigManager.getDefaultConfig().getStringOrDefault(KEY, "[]"))
    }.getOrDefault(JSONArray())

    fun show(context: Context) {
        val rows = read()
        val labels = (0 until rows.length()).map { i ->
            val row = rows.optJSONObject(i) ?: JSONObject()
            val time = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.getDefault())
                .format(java.util.Date(row.optLong("time")))
            "$time  ·  ${row.optString("command")}  ·  ${row.optInt("size")} B"
        }.toMutableList()
        labels.add("导出全部协议记录")
        labels.add("清空协议记录（${rows.length()}）")
        AlertDialog.Builder(context)
            .setTitle("TNT · 协议记录（${rows.length()}）")
            .setItems(labels.toTypedArray()) { _, which ->
                when {
                    which < rows.length() -> showDetail(context, rows.optJSONObject(which) ?: return@setItems)
                    which == rows.length() -> copy(context, "TNT 协议记录", rows.toString(2))
                    else -> AlertDialog.Builder(context).setTitle("清空协议记录？")
                        .setMessage("仅清除 TNT 本地保存的请求数据。")
                        .setPositiveButton("清空") { _, _ ->
                            ConfigManager.getDefaultConfig().edit().putString(KEY, "[]").apply()
                            Toast.makeText(context, "协议记录已清空", Toast.LENGTH_SHORT).show()
                        }.setNegativeButton("取消", null).show()
                }
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun showDetail(context: Context, row: JSONObject) {
        val hex = row.optString("hex")
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 12, 24, 8)
            addView(TextView(context).apply {
                text = "命令：${row.optString("command")}\n时间：${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(row.optLong("time")))}\n长度：${row.optInt("size")} 字节${if (row.optBoolean("truncated")) "（已截断）" else ""}"
                textSize = 13f
            })
            addView(TextView(context).apply {
                text = "PROTOBUF HEX"
                setTypeface(Typeface.MONOSPACE, Typeface.BOLD)
                textSize = 11f
                setPadding(0, 14, 0, 6)
            })
            addView(TextView(context).apply {
                text = hex.chunked(96).joinToString("\n")
                setTypeface(Typeface.MONOSPACE)
                textSize = 11f
                setTextIsSelectable(true)
            })
        }
        val scroll = ScrollView(context).apply { addView(body) }
        AlertDialog.Builder(context).setTitle("协议包详情").setView(scroll)
            .setPositiveButton("复制 HEX") { _, _ -> copy(context, "protobuf-hex", hex) }
            .setNeutralButton("复制记录 JSON") { _, _ -> copy(context, "protocol-record", row.toString(2)) }
            .setNegativeButton("关闭", null).show()
    }

    private fun copy(context: Context, label: String, value: String) {
        runCatching {
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText(label, value))
            Toast.makeText(context, "已复制到剪贴板", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(context, "复制失败", Toast.LENGTH_SHORT).show()
        }
    }
}
