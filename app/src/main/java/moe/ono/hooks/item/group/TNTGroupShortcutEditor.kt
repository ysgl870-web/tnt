package moe.ono.hooks.item.group

import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import moe.ono.bridge.ntapi.ChatTypeConstants
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.service.QQInterfaces
import moe.ono.util.AppRuntimeHelper
import moe.ono.util.FunProtoData
import moe.ono.util.Session
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors

@HookItem(
    path = "群聊与成员/群快捷栏自定义",
    description = "仅在当前群聊中，为群底部快捷栏添加或更新一个自定义入口；需要群主或管理员权限。"
)
class TNTGroupShortcutEditor : BaseClickableFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) = Unit
    override fun onClick(context: Context) = GroupShortcutEditor.show(context)
}

private object GroupShortcutEditor {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    fun show(context: Context) {
        val peer = runCatching { Session.getCurrentPeerID() }.getOrNull().orEmpty()
        val chatType = runCatching { Session.getCurrentChatType() }.getOrDefault(-1)
        if (chatType != ChatTypeConstants.GROUP || peer.isBlank() || peer.toLongOrNull() == null) {
            Toast.makeText(context, "请先进入需要修改的 QQ 群聊，再打开此功能", Toast.LENGTH_LONG).show()
            return
        }

        val form = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 20), dp(context, 8), dp(context, 20), dp(context, 4))
        }
        form.addView(TextView(context).apply {
            text = "当前群号：$peer\n保存前会重新读取群快捷栏，并只替换相同 AppID 的项目，不会清空其他入口。"
            textSize = 13f
            setPadding(0, 0, 0, dp(context, 10))
        })
        fun field(label: String, hint: String, value: String = ""): EditText {
            form.addView(TextView(context).apply {
                text = label
                textSize = 12f
                setPadding(0, dp(context, 8), 0, dp(context, 4))
            })
            return EditText(context).apply {
                this.hint = hint
                setSingleLine(true)
                setText(value)
                textSize = 14f
                setPadding(dp(context, 12), dp(context, 8), dp(context, 12), dp(context, 8))
                form.addView(this)
            }
        }
        val title = field("按钮名称", "例如：我的入口")
        val icon = field("图标图片 URL", "https://.../icon.png")
        val jump = field("跳转链接", "支持 https:// 或 mqqapi://")
        val desc = field("简介描述（选填）", "快捷入口")
        val appId = field("AppID（留空自动生成）", "用于更新已有入口；更新时请填写原 AppID")

        val dialog = AlertDialog.Builder(context)
            .setTitle("群快捷栏自定义")
            .setMessage("仅群主/管理员可操作。请确认链接和图标来自可信来源。")
            .setView(form)
            .setPositiveButton("查询并保存", null)
            .setNegativeButton("取消", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = title.text.toString().trim()
                val image = icon.text.toString().trim()
                val target = jump.text.toString().trim()
                val description = desc.text.toString().trim()
                val id = appId.text.toString().trim().ifBlank { "tnt" + System.currentTimeMillis() }
                if (name.isBlank() || image.isBlank() || target.isBlank()) {
                    Toast.makeText(context, "按钮名称、图标 URL 和跳转链接不能为空", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (!image.startsWith("https://", true) ||
                    !(target.startsWith("https://", true) || target.startsWith("mqqapi://", true))) {
                    Toast.makeText(context, "图标必须使用 HTTPS，跳转仅支持 HTTPS 或 mqqapi://", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
                Toast.makeText(context, "正在校验群权限并保存，请稍候", Toast.LENGTH_SHORT).show()
                val group = peer
                worker.execute {
                    val result = runCatching {
                        save(group, AppRuntimeHelper.getLongAccountUin().toString(), id, name, image, target, description, context.classLoader)
                    }.getOrElse { "操作失败：" + (it.message ?: it.javaClass.simpleName) }
                    main.post {
                        if (dialog.isShowing) dialog.dismiss()
                        Toast.makeText(context, result, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        dialog.show()
    }

    private fun save(
        group: String, self: String, appId: String, title: String,
        icon: String, jump: String, desc: String, loader: ClassLoader
    ): String {
        when (checkAdmin(group, self, loader)) {
            true -> Unit
            false -> return "权限不足：只有本群群主或管理员可以修改快捷栏"
            null -> return "无法可靠确认群管理身份，已停止操作；不会尝试绕过权限校验"
        }

        if (!QQInterfaces.ensureReady()) return "QQ 协议服务尚未就绪，请返回聊天页等待 QQ 完成初始化后重试"

        val queryBody = JSONObject().put("1", group.toLong()).put("2", 30003).put("3", 2)
        val items = readShortcutItems(queryBody) ?: return "读取群快捷栏失败：QQ 未返回可识别的数据"

        val item = JSONObject()
            .put("1", appId).put("3", 6).put("4", title)
            .put("5", icon).put("6", desc).put("7", jump)
        var replaced = false
        for (i in 0 until items.length()) {
            if (items.optJSONObject(i)?.optString("1") == appId) {
                items.put(i, item)
                replaced = true
                break
            }
        }
        if (!replaced) items.put(item)

        val saveBody = JSONObject().put("1", group.toLong()).put("2", items).put("3", 1)
        val saveSeq = QQInterfaces.sendOidbSvcTrpcTcp(
            "OidbSvcTrpcTcp.0x970c_0", 38668, 0, proto(saveBody)
        )
        val response = QQInterfaces.receive(saveSeq) ?: return "保存请求超时；请稍后重新查询确认，避免重复添加"
        val resultCode = response.optLong("3", -1L)
        if (resultCode != 0L) return "QQ 返回保存失败（状态码：$resultCode）"
        refresh(group.toLong(), loader)

        // Do not report success from the write acknowledgement alone. Re-read the
        // server state and compare the exact fields we just submitted.
        val verifiedItems = readShortcutItems(queryBody)
            ?: return "QQ 已接受写入请求，但回读验证失败；请重新打开本页查询，不要重复添加"
        val verified = (0 until verifiedItems.length()).mapNotNull { verifiedItems.optJSONObject(it) }
            .firstOrNull { it.optString("1") == appId }
        val matches = verified != null &&
            verified.optString("4") == title &&
            verified.optString("5") == icon &&
            verified.optString("6") == desc &&
            verified.optString("7") == jump
        if (!matches) {
            return "QQ 已返回写入成功状态，但服务器回读内容不一致；请稍后重新查询确认"
        }
        return if (replaced) "群快捷栏入口已更新，并通过 QQ 回读验证" else "群快捷栏入口已添加，并通过 QQ 回读验证"
    }

    private fun readShortcutItems(queryBody: JSONObject): JSONArray? {
        val querySeq = QQInterfaces.sendOidbSvcTrpcTcp(
            "OidbSvcTrpcTcp.0x9709_0", 38665, 0, proto(queryBody)
        )
        val query = QQInterfaces.receive(querySeq) ?: return null
        val body = query.optJSONObject("4") ?: return null
        val rawItems = body.opt("1")
        val items = JSONArray()
        when (rawItems) {
            is JSONArray -> for (i in 0 until rawItems.length()) {
                rawItems.optJSONObject(i)?.let { items.put(JSONObject(it.toString())) }
            }
            is JSONObject -> items.put(JSONObject(rawItems.toString()))
            null -> Unit // QQ may omit the repeated field when the group has no custom shortcuts yet.
            else -> return null
        }
        return items
    }

    private fun proto(json: JSONObject): ByteArray =
        FunProtoData().apply { fromJSON(json) }.toBytes()

    /**
     * Fail closed: if QQ's troop-member service or role field is unavailable in this build,
     * do not send the write request. Numeric QQ role values 1/2 are owner/admin.
     */
    private fun checkAdmin(group: String, self: String, loader: ClassLoader): Boolean? = runCatching {
        val route = loader.loadClass("com.tencent.mobileqq.qroute.QRoute")
        val apiClass = loader.loadClass("com.tencent.mobileqq.troop.api.ITroopMemberInfoService")
        val api = route.methods.first { it.name == "api" && it.parameterTypes.size == 1 }
            .invoke(null, apiClass) ?: return@runCatching null
        val method = apiClass.methods.firstOrNull {
            it.name.contains("getTroopMemberInfo", true) && it.parameterTypes.size == 2 &&
                it.parameterTypes.all { type -> type == String::class.java }
        } ?: return@runCatching null
        val info = method.invoke(api, group, self) ?: return@runCatching false
        val booleanRoles = info.javaClass.methods.filter {
            it.parameterTypes.isEmpty() && it.name in setOf("isOwner", "isAdmin", "getIsOwner", "getIsAdmin")
        }
        if (booleanRoles.any { method -> runCatching { method.invoke(info) == true }.getOrDefault(false) }) {
            return@runCatching true
        }
        if (booleanRoles.isNotEmpty() && booleanRoles.all { method ->
                runCatching { method.invoke(info) == false }.getOrDefault(false)
            }) return@runCatching false
        val roleMethod = info.javaClass.methods.firstOrNull {
            it.parameterTypes.isEmpty() && it.name in setOf("getMemberRole", "getRole", "getRoleType")
        } ?: return@runCatching null
        val role = roleMethod.invoke(info)
        // Numeric role enums vary between QQ builds; unknown numeric values are not trusted.
        if (role is Number) return@runCatching null
        role?.toString()?.uppercase()?.let { it.contains("OWNER") || it.contains("ADMIN") }
    }.getOrNull()

    private fun refresh(group: Long, loader: ClassLoader) {
        runCatching {
            val route = loader.loadClass("com.tencent.mobileqq.qroute.QRoute")
            val apiClass = loader.loadClass("com.tencent.mobileqq.troop.shortcut.api.ITroopShortcutApi")
            val api = route.methods.first { it.name == "api" && it.parameterTypes.size == 1 }
                .invoke(null, apiClass) ?: return
            api.javaClass.methods.firstOrNull {
                it.name == "onShortcutChangePush" && it.parameterTypes.size == 1
            }?.invoke(api, group)
        }
    }

    private fun dp(context: Context, value: Int) =
        (value * context.resources.displayMetrics.density + .5f).toInt()
}
