package moe.ono.hooks.item.developer

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.ArrayAdapter
import android.widget.TextView
import android.widget.Toast
import moe.ono.config.ConfigManager
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.AppRuntimeHelper
import org.json.JSONArray
import org.json.JSONObject
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors

@HookItem(
    path = "群聊与成员/群成员信息获取",
    description = "输入群号并选择获取范围；优先尝试无需加入目标群的 QQ NT Kernel 接口，失败后再尝试当前账号可访问的群成员列表。支持复制与导出。"
)
class TNTGroupMemberExplorer : BaseClickableFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) = Unit
    override fun onClick(context: Context) = TNTGroupMemberPanel.show(context)
}

private data class TNTMemberRow(
    val groupId: String,
    val uin: String,
    val uid: String = "",
    val nick: String = "",
    val card: String = "",
    val remark: String = "",
    val role: String = "未知",
    val level: Int = 0,
    val joinTime: Long = 0L,
    val lastSpeakTime: Long = 0L,
    val shutUpTime: Long = 0L,
    val robot: Boolean = false,
    val title: String = ""
)

private data class TNTMemberFetchResult(
    val rows: List<TNTMemberRow>,
    val source: String,
    val detail: String
)

/** Local-only QQ NT member lookup. No member data is uploaded by this feature. */
private object TNTGroupMemberPanel {
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "TNT-GroupMember") }
    private val main = Handler(Looper.getMainLooper())
    private val scopes = listOf(50, 100, 200, 500, 1000, 2000)

    fun show(context: Context) {
        val cfg = ConfigManager.getDefaultConfig()
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 18), dp(context, 12), dp(context, 18), dp(context, 12))
            background = TNTUi.rounded(context, TNTColors.paper, TNTColors.paperLine, 20)
        }
        root.addView(TNTUi.label(context, "GROUP MEMBER EXPLORER", 11f, TNTColors.accent, true))
        root.addView(TNTUi.label(context, "群成员信息采集", 20f, TNTColors.ink, true))
        root.addView(TNTUi.label(context, "优先使用无需加入目标群的 Kernel 查询；结果仅保存在当前设备，不会上传。部分字段取决于 QQ 服务端返回内容。", 12f, TNTColors.textSecondary).apply {
            setPadding(0, dp(context, 6), 0, dp(context, 12))
        })

        val groupInput = TNTUi.searchField(context, "输入目标 QQ 群号")
        groupInput.inputType = android.text.InputType.TYPE_CLASS_NUMBER
        groupInput.setText(cfg.getStringOrDefault(KEY_GROUP, ""))
        root.addView(groupInput, LinearLayout.LayoutParams(-1, dp(context, 48)))

        root.addView(TNTUi.label(context, "获取范围", 13f, TNTColors.ink, true).apply {
            setPadding(0, dp(context, 14), 0, dp(context, 6))
        })
        val scopeSpinner = Spinner(context)
        scopeSpinner.adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item,
            scopes.map { "最多获取前 $it 位成员" })
        val savedScope = cfg.getIntOrDefault(KEY_SCOPE, 500)
        scopeSpinner.setSelection(scopes.indexOf(savedScope).takeIf { it >= 0 } ?: 3)
        root.addView(scopeSpinner, LinearLayout.LayoutParams(-1, dp(context, 46)))

        val status = TNTUi.label(context, "等待查询 · 支持未入群优先", 12f, TNTColors.textSecondary).apply {
            setPadding(0, dp(context, 12), 0, dp(context, 8))
        }
        root.addView(status)
        val progress = android.widget.ProgressBar(context).apply { visibility = View.GONE }
        root.addView(progress, LinearLayout.LayoutParams(-1, dp(context, 3)))

        val resultText = TNTUi.label(context, "查询结果会显示在这里。", 12f, TNTColors.textPrimary).apply {
            setPadding(dp(context, 12), dp(context, 12), dp(context, 12), dp(context, 12))
            background = TNTUi.rounded(context, TNTColors.paperBright, TNTColors.paperLine, 14)
            minHeight = dp(context, 100)
        }
        val resultScroll = ScrollView(context).apply {
            addView(resultText)
            layoutParams = LinearLayout.LayoutParams(-1, dp(context, 260))
        }
        root.addView(resultScroll)

        var latestRows: List<TNTMemberRow> = emptyList()
        var latestSource = ""
        var latestDialog: AlertDialog? = null
        val queryButton = Button(context).apply {
            text = "开始获取群成员"
            TNTUi.styleButton(context, this, true)
            setOnClickListener {
                val group = groupInput.text?.toString()?.trim().orEmpty()
                if (!group.matches(Regex("[0-9]{5,12}"))) {
                    groupInput.error = "请输入有效的 QQ 群号"
                    return@setOnClickListener
                }
                val maxCount = scopes.getOrElse(scopeSpinner.selectedItemPosition) { 500 }
                cfg.edit().putString(KEY_GROUP, group).putInt(KEY_SCOPE, maxCount).apply()
                isEnabled = false
                progress.visibility = View.VISIBLE
                status.text = "正在初始化 QQ Kernel…"
                resultText.text = "正在尝试无需入群的成员查询接口。"
                worker.execute {
                    val result = runCatching { fetch(context.classLoader, group, maxCount) }
                    main.post {
                        isEnabled = true
                        progress.visibility = View.GONE
                        result.onSuccess {
                            latestRows = it.rows
                            latestSource = it.source
                            status.text = "完成 · ${it.rows.size} 人 · ${it.source}\n${it.detail}"
                            resultText.text = render(it.rows)
                            if (it.rows.isEmpty()) resultText.text = "没有获取到成员数据。\n${it.detail}"
                        }.onFailure {
                            latestRows = emptyList()
                            latestSource = ""
                            status.text = "获取失败"
                            resultText.text = it.message ?: it.javaClass.simpleName
                        }
                    }
                }
            }
        }
        root.addView(queryButton, LinearLayout.LayoutParams(-1, dp(context, 48)))

        val actions = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        fun action(label: String, onClick: () -> Unit) {
            actions.addView(Button(context).apply {
                text = label
                TNTUi.styleButton(context, this)
                setOnClickListener { onClick() }
            }, LinearLayout.LayoutParams(0, dp(context, 44), 1f).apply {
                marginEnd = dp(context, 5)
            })
        }
        action("复制 JSON") {
            if (latestRows.isEmpty()) toast(context, "暂无可复制的数据")
            else copy(context, "TNT 群成员 JSON", toJson(latestRows, latestSource).toString(2))
        }
        action("导出 / 分享") {
            if (latestRows.isEmpty()) toast(context, "暂无可导出的数据")
            else share(context, toJson(latestRows, latestSource).toString(2))
        }
        root.addView(actions)
        root.addView(TNTUi.label(context, "说明：未入群接口主要返回 UIN、权限标记和禁言时间；昵称、名片、等级等扩展字段仅在当前 QQ 接口可补全时显示。接口受 QQ 版本、服务端权限与群隐私设置限制。", 11f, TNTColors.textMuted).apply {
            setPadding(0, dp(context, 10), 0, 0)
        })

        val scroll = ScrollView(context).apply {
            isFillViewport = true
            addView(root)
        }
        latestDialog = AlertDialog.Builder(context)
            .setView(scroll)
            .setNegativeButton("关闭", null)
            .create()
        latestDialog?.show()
        latestDialog?.window?.let { window ->
            window.setBackgroundDrawable(TNTUi.rounded(context, TNTColors.paper, TNTColors.paperLine, 22))
            window.setLayout((context.resources.displayMetrics.widthPixels * .94f).toInt().coerceAtMost(dp(context, 520)),
                (context.resources.displayMetrics.heightPixels * .88f).toInt())
        }
    }

    private fun fetch(loader: ClassLoader, group: String, maxCount: Int): TNTMemberFetchResult {
        val kernel = getGroupService(loader)
        val primary = runCatching { fetchNoJoin(loader, kernel, group, maxCount) }
        if (primary.isSuccess && primary.getOrThrow().isNotEmpty()) {
            return TNTMemberFetchResult(primary.getOrThrow(), "未入群 Kernel · getMemberCommonInfo",
                "已按分页游标获取；可用扩展字段以接口实际返回为准。")
        }
        val primaryError = primary.exceptionOrNull()?.message ?: "未入群接口返回空数据"
        val fallback = runCatching { fetchJoinedFallback(loader, kernel, group, maxCount) }
        if (fallback.isSuccess && fallback.getOrThrow().isNotEmpty()) {
            return TNTMemberFetchResult(fallback.getOrThrow(), "备用 Kernel · getAllMemberList",
                "未入群接口不可用（$primaryError）；已切换到当前账号可访问的成员列表。")
        }
        throw IllegalStateException("未入群接口：$primaryError；备用接口：${fallback.exceptionOrNull()?.message ?: "返回空数据"}")
    }

    private fun getGroupService(loader: ClassLoader): Any {
        val app = AppRuntimeHelper.getAppRuntime() ?: error("QQ Runtime 尚未就绪")
        val kernelType = loader.loadClass("com.tencent.qqnt.kernel.api.IKernelService")
        val runtimeMethod = app.javaClass.methods.firstOrNull {
            it.name == "getRuntimeService" && it.parameterTypes.size == 2 &&
                it.parameterTypes[0] == Class::class.java
        } ?: error("当前 QQ 未找到 getRuntimeService")
        val kernel = runtimeMethod.invoke(app, kernelType, "") ?: error("QQ KernelService 不可用")
        val wrapper = kernel.javaClass.methods.firstOrNull {
            it.name == "getGroupService" && it.parameterTypes.isEmpty()
        }?.invoke(kernel) ?: error("QQ GroupService 不可用")
        return wrapper.javaClass.methods.firstOrNull {
            it.name == "getService" && it.parameterTypes.isEmpty()
        }?.invoke(wrapper) ?: wrapper
    }

    private fun fetchNoJoin(loader: ClassLoader, service: Any, group: String, maxCount: Int): List<TNTMemberRow> {
        val requestClass = loader.loadClass("com.tencent.qqnt.kernel.nativeinterface.GroupMemberCommonReq")
        val callbackClass = loader.loadClass("com.tencent.qqnt.kernel.nativeinterface.IGroupMemberCommonCallback")
        val request = requestClass.getDeclaredConstructor().newInstance()
        set(request, "setGroupCode", group.toLong())
        set(request, "setSourceType", 0)
        set(request, "setMemberNum", "50")
        var cursor = ""
        var identify = ""
        val output = LinkedHashMap<String, TNTMemberRow>()
        var pages = 0
        while (output.size < maxCount && pages < 80) {
            set(request, "setStartUin", cursor)
            set(request, "setIdentifyFlag", identify)
            val response = invokeCallback(service, "getMemberCommonInfo", request, callbackClass)
            val code = response.first as? Number ?: error("getMemberCommonInfo 回调格式不匹配")
            val message = response.second?.toString().orEmpty()
            val result = response.third ?: error("getMemberCommonInfo 未返回结果：$message")
            if (code.toInt() != 0) error("getMemberCommonInfo code=${code.toInt()} $message")
            val responseGroup = prop(result, "groupCode", "getGroupCode")?.toString().orEmpty()
            if (responseGroup.isNotBlank() && responseGroup != group) error("返回群号不匹配，已终止以防止串群")
            val items = prop(result, "memberList", "getMemberList") as? Iterable<*> ?: emptyList<Any>()
            if (!items.iterator().hasNext()) break
            for (item in items) {
                if (item == null) continue
                val uin = prop(item, "memberUin", "getMemberUin")?.toString()?.takeIf { it.toLongOrNull() != null } ?: continue
                val privilege = (prop(item, "privilege", "getPrivilege") as? Number)?.toInt() ?: 0
                val shutUp = (prop(item, "shutUpTime", "getShutUpTime") as? Number)?.toLong() ?: 0L
                output[uin] = TNTMemberRow(group, uin, role = "权限标记 $privilege", shutUpTime = shutUp)
                if (output.size >= maxCount) break
            }
            val nextCursor = prop(result, "startUin", "getStartUin")?.toString().orEmpty()
            val nextIdentify = prop(result, "identifyFlag", "getIdentifyFlag")?.toString().orEmpty()
            if (nextCursor.isBlank() || nextCursor == cursor) break
            cursor = nextCursor
            identify = nextIdentify
            pages++
            if (output.size < maxCount) Thread.sleep(320L)
        }
        if (output.isEmpty()) error("未入群接口返回空成员列表")
        return enrichNoJoin(loader, service, group, output.values.toList())
    }

    /** Optional enrichment calls are isolated: a missing method never discards the common-info page. */
    private fun enrichNoJoin(loader: ClassLoader, service: Any, group: String, sourceRows: List<TNTMemberRow>): List<TNTMemberRow> {
        val rows = LinkedHashMap<String, TNTMemberRow>().apply { sourceRows.forEach { put(it.uin, it) } }
        val uins = sourceRows.mapNotNull { it.uin.toLongOrNull() }
        val uidMap = runCatching {
            val callback = loader.loadClass("com.tencent.qqnt.kernel.nativeinterface.IGroupMemberUidCallback")
            val response = invokeCallback(service, "getUidByUins", ArrayList(uins), callback)
            if ((response.first as? Number)?.toInt() != 0) error("getUidByUins failed")
            val pairs = HashMap<String, String>()
            collectUidPairs(response.third, pairs)
            pairs
        }.getOrDefault(emptyMap())

        if (uidMap.isNotEmpty()) {
            runCatching {
                val callback = loader.loadClass("com.tencent.qqnt.kernel.nativeinterface.IGroupMemberListCallback")
                val uids = ArrayList(uidMap.values.filter { it.isNotBlank() }.distinct())
                val response = invokeCallback(service, "getMemberInfoForMqq", group.toLong(), uids, false, "TNT", callback)
                if ((response.first as? Number)?.toInt() != 0) error("getMemberInfoForMqq failed")
                val infos = prop(response.third ?: return@runCatching, "infos", "getInfos") as? Map<*, *> ?: return@runCatching
                val uidToUin = uidMap.entries.associate { it.value to it.key }
                infos.values.forEach { info ->
                    if (info == null) return@forEach
                    val uid = prop(info, "uid", "getUid")?.toString().orEmpty()
                    val uin = prop(info, "uin", "getUin")?.toString()?.takeIf { it.toLongOrNull() != null }
                        ?: uidToUin[uid] ?: return@forEach
                    val old = rows[uin] ?: TNTMemberRow(group, uin)
                    rows[uin] = old.copy(
                        uid = uid.ifBlank { old.uid },
                        nick = prop(info, "nick", "getNick")?.toString().orEmpty().ifBlank { old.nick },
                        card = prop(info, "cardName", "getCardName")?.toString().orEmpty().ifBlank { old.card },
                        remark = prop(info, "remark", "getRemark")?.toString().orEmpty().ifBlank { old.remark },
                        role = prop(info, "role", "getRole")?.toString().orEmpty().ifBlank { old.role },
                        level = (prop(info, "memberLevel", "getMemberLevel") as? Number)?.toInt() ?: old.level,
                        joinTime = (prop(info, "joinTime", "getJoinTime") as? Number)?.toLong() ?: old.joinTime,
                        lastSpeakTime = (prop(info, "lastSpeakTime", "getLastSpeakTime") as? Number)?.toLong() ?: old.lastSpeakTime,
                        shutUpTime = (prop(info, "shutUpTime", "getShutUpTime") as? Number)?.toLong() ?: old.shutUpTime,
                        robot = (prop(info, "isRobot", "getIsRobot") as? Boolean) ?: old.robot,
                        title = prop(info, "memberSpecialTitle", "getMemberSpecialTitle")?.toString().orEmpty().ifBlank { old.title }
                    )
                }
            }
        }

        runCatching {
            val requestClass = loader.loadClass("com.tencent.qqnt.kernel.nativeinterface.GroupMemberExtReq")
            val callbackClass = loader.loadClass("com.tencent.qqnt.kernel.nativeinterface.IGroupMemberExtCallback")
            val request = requestClass.getDeclaredConstructor().newInstance()
            set(request, "setGroupCode", group.toLong())
            set(request, "setSourceType", 0)
            set(request, "setBeginUin", "")
            set(request, "setUinNum", rows.size.toString())
            set(request, "setUinList", ArrayList(uins))
            val response = invokeCallback(service, "getMemberExtInfo", request, callbackClass)
            if ((response.first as? Number)?.toInt() != 0) return@runCatching
            val result = response.third ?: return@runCatching
            val extRows = prop(result, "memberLevelInfo", "getMemberLevelInfo") as? Iterable<*> ?: return@runCatching
            extRows.forEach { ext ->
                if (ext == null) return@forEach
                val uin = prop(ext, "memberUin", "getMemberUin", "uin", "getUin", "memberLevelInfoUin")?.toString()
                    ?.takeIf { it.toLongOrNull() != null } ?: return@forEach
                val old = rows[uin] ?: return@forEach
                rows[uin] = old.copy(
                    level = (prop(ext, "memberLevelInfoLevel", "level", "getLevel", "memberLevel") as? Number)?.toInt() ?: old.level,
                    title = prop(ext, "memberLevelInfoName", "specialTitle", "getSpecialTitle", "title")?.toString().orEmpty().ifBlank { old.title }
                )
            }
        }
        return rows.values.toList()
    }

    private fun collectUidPairs(value: Any?, output: MutableMap<String, String>, depth: Int = 0) {
        if (value == null || depth > 4) return
        when (value) {
            is Map<*, *> -> value.forEach { (key, item) ->
                val k = key?.toString().orEmpty()
                val v = item?.toString().orEmpty()
                if (k.toLongOrNull() != null && v.isNotBlank()) output[k] = v
                else if (v.toLongOrNull() != null && k.isNotBlank()) output[v] = k
                if (item != null && item !is String && item !is Number && item !is Boolean) collectUidPairs(item, output, depth + 1)
            }
            is Iterable<*> -> value.forEach { collectUidPairs(it, output, depth + 1) }
            is Array<*> -> value.forEach { collectUidPairs(it, output, depth + 1) }
            else -> {
                val uin = prop(value, "uin", "getUin", "memberUin", "getMemberUin")?.toString().orEmpty()
                val uid = prop(value, "uid", "getUid")?.toString().orEmpty()
                if (uin.toLongOrNull() != null && uid.isNotBlank()) output[uin] = uid
            }
        }
    }

    private fun fetchJoinedFallback(loader: ClassLoader, service: Any, group: String, maxCount: Int): List<TNTMemberRow> {
        val callbackClass = loader.loadClass("com.tencent.qqnt.kernel.nativeinterface.IGroupMemberListCallback")
        val response = invokeCallback(service, "getAllMemberList", group.toLong(), true, callbackClass)
        val code = response.first as? Number ?: error("备用接口回调格式不匹配")
        if (code.toInt() != 0) error("getAllMemberList code=${code.toInt()} ${response.second}")
        val result = response.third ?: error("备用接口没有返回成员数据")
        val infos = prop(result, "infos", "getInfos") as? Map<*, *> ?: error("备用接口成员数据结构无法识别")
        return infos.entries.mapNotNull { (key, info) ->
            if (info == null) return@mapNotNull null
            val uin = prop(info, "uin", "getUin")?.toString()?.takeIf { it.toLongOrNull() != null } ?: return@mapNotNull null
            TNTMemberRow(
                group, uin,
                uid = prop(info, "uid", "getUid")?.toString().orEmpty(),
                nick = prop(info, "nick", "getNick")?.toString().orEmpty(),
                card = prop(info, "cardName", "getCardName")?.toString().orEmpty(),
                remark = prop(info, "remark", "getRemark")?.toString().orEmpty(),
                role = prop(info, "role", "getRole")?.toString().orEmpty().ifBlank { "未知" },
                level = (prop(info, "memberLevel", "getMemberLevel") as? Number)?.toInt() ?: 0,
                joinTime = (prop(info, "joinTime", "getJoinTime") as? Number)?.toLong() ?: 0L,
                lastSpeakTime = (prop(info, "lastSpeakTime", "getLastSpeakTime") as? Number)?.toLong() ?: 0L,
                shutUpTime = (prop(info, "shutUpTime", "getShutUpTime") as? Number)?.toLong() ?: 0L,
                robot = (prop(info, "isRobot", "getIsRobot") as? Boolean) ?: false,
                title = prop(info, "memberSpecialTitle", "getMemberSpecialTitle")?.toString().orEmpty()
            )
        }.take(maxCount)
    }

    private fun invokeCallback(service: Any, methodName: String, vararg args: Any): Triple<Any?, Any?, Any?> {
        val callbackClass = args.last() as Class<*>
        val values = args.dropLast(1)
        val method = service.javaClass.methods.firstOrNull {
            it.name == methodName && it.parameterTypes.size == args.size &&
                it.parameterTypes.last().isAssignableFrom(callbackClass) &&
                values.indices.all { index ->
                    val expected = it.parameterTypes[index]
                    when (values[index]) {
                        is Long -> expected == java.lang.Long.TYPE || expected == java.lang.Long::class.java
                        is Boolean -> expected == java.lang.Boolean.TYPE || expected == java.lang.Boolean::class.java
                        else -> expected.isAssignableFrom(values[index].javaClass)
                    }
                }
        } ?: error("当前 QQ 未找到 $methodName 接口")
        val latch = CountDownLatch(1)
        val callbackResult = java.util.concurrent.atomic.AtomicReference<Triple<Any?, Any?, Any?>?>(null)
        val proxy = Proxy.newProxyInstance(callbackClass.classLoader, arrayOf(callbackClass)) { proxyObject, callbackMethod, callbackArgs ->
            when (callbackMethod.name) {
                "toString" -> "TNTGroupMemberCallback"
                "hashCode" -> System.identityHashCode(proxyObject)
                "equals" -> proxyObject === callbackArgs?.firstOrNull()
                "onResult" -> {
                    callbackResult.set(Triple(callbackArgs?.getOrNull(0), callbackArgs?.getOrNull(1), callbackArgs?.getOrNull(2)))
                    latch.countDown()
                    null
                }
                else -> when (callbackMethod.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    else -> null
                }
            }
        }
        method.invoke(service, *(values + proxy).toTypedArray())
        if (!latch.await(8, TimeUnit.SECONDS)) error("$methodName 请求超时")
        return callbackResult.get() ?: error("$methodName 回调没有结果")
    }

    private fun set(target: Any, method: String, value: Any) {
        val setter = target.javaClass.methods.firstOrNull { it.name == method && it.parameterTypes.size == 1 }
            ?: error("请求字段不兼容：$method")
        setter.invoke(target, value)
    }

    private fun prop(target: Any, vararg names: String): Any? {
        for (name in names) {
            val method = target.javaClass.methods.firstOrNull {
                it.parameterTypes.isEmpty() && (it.name == name || it.name == "get" + name.removePrefix("get").replaceFirstChar { c -> c.uppercase() })
            }
            val fromMethod = runCatching { method?.invoke(target) }.getOrNull()
            if (fromMethod != null) return fromMethod
            val field = generateSequence(target.javaClass as Class<*>?) { it.superclass }
                .mapNotNull { type -> runCatching { type.getDeclaredField(name.removePrefix("get").replaceFirstChar { c -> c.lowercase() }).apply { isAccessible = true } }.getOrNull() }
                .firstOrNull()
            val fromField = runCatching { field?.get(target) }.getOrNull()
            if (fromField != null) return fromField
        }
        return null
    }

    private fun render(rows: List<TNTMemberRow>): String = buildString {
        append("共获取 ").append(rows.size).append(" 位成员\n\n")
        rows.take(120).forEachIndexed { index, row ->
            append(index + 1).append(". ")
            append(row.card.ifBlank { row.nick.ifBlank { row.uin } })
            append("  ·  ").append(row.uin)
            if (row.role.isNotBlank()) append("\n   ").append(row.role)
            if (row.shutUpTime > 0) append("  ·  禁言至 ").append(row.shutUpTime)
            if (row.title.isNotBlank()) append("\n   头衔：").append(row.title)
            append('\n')
        }
        if (rows.size > 120) append("\n仅预览前 120 条，复制/导出包含全部结果。")
    }

    private fun toJson(rows: List<TNTMemberRow>, source: String): JSONObject =
        JSONObject().put("source", source).put("count", rows.size).put("members", JSONArray().apply {
            rows.forEach { row ->
                put(JSONObject()
                    .put("group_id", row.groupId).put("uin", row.uin).put("uid", row.uid)
                    .put("nick", row.nick).put("card_name", row.card).put("remark", row.remark)
                    .put("role", row.role).put("level", row.level).put("join_time", row.joinTime)
                    .put("last_speak_time", row.lastSpeakTime).put("shut_up_time", row.shutUpTime)
                    .put("robot", row.robot).put("title", row.title))
            }
        })

    private fun copy(context: Context, label: String, text: String) {
        runCatching {
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText(label, text))
            toast(context, "已复制 ${text.length} 个字符")
        }.onFailure { toast(context, "复制失败：${it.javaClass.simpleName}") }
    }

    private fun share(context: Context, text: String) {
        runCatching {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(Intent.EXTRA_SUBJECT, "TNT 群成员信息")
                putExtra(Intent.EXTRA_TEXT, text)
                if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(Intent.createChooser(intent, "导出群成员数据"))
        }.onFailure { toast(context, "打开导出面板失败：${it.javaClass.simpleName}") }
    }

    private fun toast(context: Context, message: String) =
        main.post { Toast.makeText(context, message, Toast.LENGTH_SHORT).show() }

    private fun dp(context: Context, value: Int) =
        (value * context.resources.displayMetrics.density + .5f).toInt()

    private const val KEY_GROUP = "tnt.group.member.last_group"
    private const val KEY_SCOPE = "tnt.group.member.scope"
}
