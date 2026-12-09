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
import de.robv.android.xposed.XC_MethodHook
import moe.ono.R
import moe.ono.config.ConfigManager
import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.hooks.dispatcher.OnMenuBuilder
import moe.ono.hooks.item.chat.QQBubbleRedirect
import moe.ono.util.ContextUtils
import moe.ono.util.CustomMenu
import moe.ono.util.Logger
import org.json.JSONArray
import org.json.JSONObject

@HookItem(
    path = "抓取区/重定向气泡保存",
    description = "在消息长按菜单保存当前 ONO/TNT 重定向气泡；悬浮窗中可查看、命名、应用和删除本地收藏。需要先启用「聊天与消息/气泡重定向」。"
)
class TNTBubbleSaver : BaseSwitchFunctionHookItem(), OnMenuBuilder {
    override fun entry(classLoader: ClassLoader) = Unit

    override fun onGetMenu(aioMsgItem: Any, targetType: String, param: XC_MethodHook.MethodHookParam) {
        if (!isEnabled) return
        val item = runCatching {
            CustomMenu.createItemIconNt(aioMsgItem, "保存重定向气泡", R.drawable.ic_twotone_message_24, View.generateViewId()) {
                saveCurrentBubble(aioMsgItem)
            }
        }.onFailure { Logger.w("TNT bubble save menu failed: " + it.javaClass.simpleName) }.getOrNull() ?: return
        val existing = param.result as? List<*> ?: emptyList<Any>()
        param.result = listOf(item) + existing
    }

    private fun saveCurrentBubble(aioMsgItem: Any) {
        val context = ContextUtils.getCurrentActivity() ?: return
        val id = runCatching { extractMessageBubbleId(aioMsgItem) }
            .getOrNull()?.takeIf { it.isNotBlank() && it != "0" }
            ?: runCatching { QQBubbleRedirect.getItemId() }.getOrDefault("")
        if (id.isBlank() || id == "0") {
            Toast.makeText(context, "当前没有可保存的重定向气泡，请先在 QQ 气泡商城应用一个气泡", Toast.LENGTH_LONG).show()
            return
        }
        val name = EditText(context).apply {
            hint = "给这个气泡起个名字"
            setSingleLine(true)
            setText("气泡 $id")
        }
        AlertDialog.Builder(context).setTitle("收藏当前重定向气泡")
            .setMessage("当前收藏的是 TNT/ONO 重定向配置中的气泡 ID：$id。")
            .setView(name)
            .setPositiveButton("保存到本地") { _, _ ->
                val label = name.text.toString().trim().ifBlank { "气泡 $id" }.take(40)
                TNTBubbleLibrary.add(context, id, label)
                Toast.makeText(context, "已保存到本地气泡库", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null).show()
    }

    private fun extractMessageBubbleId(aioMsgItem: Any): String {
        val record = runCatching {
            aioMsgItem.javaClass.methods.firstOrNull { it.parameterTypes.isEmpty() && it.name == "getMsgRecord" }?.invoke(aioMsgItem)
        }.getOrNull() ?: return ""
        val fields = generateSequence(record.javaClass as Class<*>?) { it.superclass }
            .flatMap { it.declaredFields.asSequence() }
            .filter { it.name.contains("bubble", true) || it.name.contains("vas", true) }
        for (field in fields) {
            val value = runCatching { field.isAccessible = true; field.get(record) }.getOrNull() ?: continue
            val id = when (value) {
                is Number -> value.toLong().toString()
                is String -> value
                else -> runCatching {
                    value.javaClass.methods.firstOrNull { it.parameterTypes.isEmpty() && (it.name.contains("id", true) || it.name.contains("item", true)) }?.invoke(value)?.toString()
                }.getOrNull().orEmpty()
            }
            if (id.matches(Regex("[0-9]{1,12}"))) return id
        }
        val methods = record.javaClass.methods.filter { it.parameterTypes.isEmpty() && it.name.contains("bubble", true) }
        for (method in methods) {
            val value = runCatching { method.invoke(record) }.getOrNull() ?: continue
            val id = value.toString()
            if (id.matches(Regex("[0-9]{1,12}"))) return id
        }
        return ""
    }

    companion object { const val MENU_KEY = "tnt.bubble.save" }
}

object TNTBubbleLibrary {
    /** Save the bubble associated with the currently selected message control in the inspector. */
    fun saveFromMessageView(context: Context, selected: View) {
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
        val id = record?.let { extractBubbleId(it) }.orEmpty()
            .takeIf { it.isNotBlank() && it != "0" }
            ?: runCatching { QQBubbleRedirect.getItemId() }.getOrDefault("")
        if (id.isBlank() || id == "0") {
            Toast.makeText(context, "没有读取到当前消息的气泡 ID。请在聊天消息气泡内部点选控件，并确认已启用气泡重定向。", Toast.LENGTH_LONG).show()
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

    private fun extractBubbleId(record: Any): String {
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
                .setMessage("还没有收藏气泡。请先启用「聊天与消息/气泡重定向」，在 QQ 气泡商城应用气泡后长按一条消息，选择「保存重定向气泡」。")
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
