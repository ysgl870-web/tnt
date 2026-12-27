package moe.ono.hooks.item.developer

import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.widget.Button
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import moe.ono.config.ConfigManager
import moe.ono.dexkit.DexKitFinder
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.AppRuntimeHelper
import moe.ono.util.ContextUtils
import moe.ono.util.HostInfo
import org.json.JSONObject
import org.luckypray.dexkit.query.matchers.MethodMatcher
import java.lang.reflect.Proxy
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

@HookItem(
    path = "抓取区/自动拍一拍",
    description = "进入包含指定群友的群聊时，按每日次数上限与发送间隔自动拍一拍；支持成员选择和手动 QQ 号。"
)
class TNTAutoPokeEntry : BaseClickableFunctionHookItem() {
    override fun alwaysRun(): Boolean = true
    override fun entry(classLoader: ClassLoader) = TNTAutoPoke.install(classLoader)
    override fun onClick(context: Context) = TNTAutoPoke.showSettings(context)
}

/** QQ NT PaiYiPaiHandler integration. QQ's own cooldown/anti-spam checks remain enabled. */
internal data class TNTGroupMember(val uin: String, val nick: String, val card: String, val remark: String) {
    val displayName: String get() = card.ifBlank { remark.ifBlank { nick.ifBlank { uin } } }
}

internal object TNTAutoPoke {
    private const val KEY_ENABLED = "tnt.auto_poke.enabled"
    private const val KEY_TARGETS = "tnt.auto_poke.targets"
    private const val KEY_PERSON_LIMIT = "tnt.auto_poke.person_limit"
    private const val KEY_DAILY_LIMIT = "tnt.auto_poke.daily_limit"
    private const val KEY_INTERVAL = "tnt.auto_poke.interval_seconds"
    private const val KEY_DAILY_STATE = "tnt.auto_poke.daily_state"

    private val main = Handler(Looper.getMainLooper())
    private val lastGroupProbe = ConcurrentHashMap<String, Long>()
    private val groupMemberCache = ConcurrentHashMap<String, List<TNTGroupMember>>()
    private val sendQueue = ArrayDeque<Pair<String, String>>()
    @Volatile private var hostLoader: ClassLoader? = null
    @Volatile private var installed = false
    @Volatile private var currentGroupUin = ""
    @Volatile private var runGeneration = 0
    private var nextSend: Runnable? = null

    @Synchronized
    fun install(classLoader: ClassLoader) {
        if (installed) return
        hostLoader = classLoader
        try {
            val method = DexKitFinder(
                HostInfo.getApplication().applicationInfo.sourceDir, classLoader
            ).use { finder ->
                finder.findMethod(MethodMatcher.create().usingStrings("rootVMBuild", "recursiveBuildVM"))
            }
            XposedBridge.hookMethod(method, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    runCatching {
                        val aio = findAioParam(param.thisObject)
                            ?: param.args.firstOrNull { it?.javaClass?.name == "com.tencent.aio.data.AIOParam" }
                            ?: return
                        val session = findObjectByType(aio, "com.tencent.aio.data.AIOSession") ?: return
                        val contact = findObjectByType(session, "com.tencent.aio.data.AIOContact") ?: return
                        val chatType = readMemberValue(contact, listOf("d", "chatType", "aioChatType")) as? Number
                        val peerUid = readMemberValue(contact, listOf("e", "peerUid", "peerUidStr", "uid", "uin")) as? String
                        if (chatType?.toInt() != 2 || peerUid.isNullOrBlank()) {
                            leaveGroup()
                            return
                        }
                        val group = resolveUidToUin(peerUid, classLoader)
                        if (group.toLongOrNull() == null) {
                            android.util.Log.w("TNT-AutoPoke", "Unable to resolve group UIN")
                            leaveGroup()
                            return
                        }
                        onGroupEntered(group, classLoader)
                    }.onFailure {
                        android.util.Log.w("TNT-AutoPoke", "Unable to read QQ NT AIO contact", it)
                    }
                }
            })
            installed = true
            android.util.Log.i("TNT-AutoPoke", "AIO hook installed")
        } catch (error: Throwable) {
            installed = false
            android.util.Log.e("TNT-AutoPoke", "AIO hook installation failed", error)
        }
    }

    private fun findAioParam(owner: Any?): Any? {
        if (owner == null) return null
        var type: Class<*>? = owner.javaClass
        while (type != null) {
            type.declaredFields.firstOrNull { it.type.name == "com.tencent.aio.data.AIOParam" }?.let { field ->
                return runCatching { field.isAccessible = true; field.get(owner) }.getOrNull()
            }
            type = type.superclass
        }
        return null
    }

    private fun findObjectByType(owner: Any, className: String): Any? {
        var type: Class<*>? = owner.javaClass
        while (type != null) {
            for (field in type.declaredFields) {
                if (field.type.name == className) {
                    val value = runCatching { field.isAccessible = true; field.get(owner) }.getOrNull()
                    if (value != null) return value
                }
            }
            type = type.superclass
        }
        return null
    }

    private fun readField(owner: Any, name: String): Any? {
        var type: Class<*>? = owner.javaClass
        while (type != null) {
            val field = runCatching { type.getDeclaredField(name) }.getOrNull()
            if (field != null) return runCatching { field.isAccessible = true; field.get(owner) }.getOrNull()
            type = type.superclass
        }
        return null
    }

    private fun readMemberValue(owner: Any, names: List<String>): Any? {
        for (name in names) {
            val method = owner.javaClass.methods.firstOrNull {
                it.parameterTypes.isEmpty() &&
                    (it.name == name || it.name == "get" + name.replaceFirstChar { c -> c.uppercase() })
            }
            if (method != null) {
                val value = runCatching { method.invoke(owner) }.getOrNull()
                if (value != null) return value
            }
            val value = readField(owner, name)
            if (value != null) return value
        }
        return null
    }

    private fun resolveUidToUin(value: String, loader: ClassLoader): String {
        if (!value.startsWith("u_")) return value
        return runCatching {
            val routeClass = loader.loadClass("com.tencent.mobileqq.qroute.QRoute")
            val apiClass = loader.loadClass("com.tencent.relation.common.api.IRelationNTUinAndUidApi")
            val apiMethod = routeClass.methods.first {
                it.name == "api" && it.parameterTypes.contentEquals(arrayOf(Class::class.java))
            }
            val api = apiMethod.invoke(null, apiClass)
            apiClass.getMethod("getUinFromUid", String::class.java).invoke(api, value) as? String ?: ""
        }.getOrDefault("")
    }

    /** Keep group context synchronized from the actual MsgRecord shown by QQ's message-view pipeline. */
    internal fun observeMessageRecord(record: com.tencent.qqnt.kernel.nativeinterface.MsgRecord, loader: ClassLoader) {
        hostLoader = loader
        val chatType = runCatching { record.chatType }.getOrDefault(-1)
        val peer = runCatching { record.peerUid }.getOrDefault("").toString()
        if (chatType != moe.ono.bridge.ntapi.ChatTypeConstants.GROUP || peer.isBlank()) {
            if (currentGroupUin.isNotBlank()) leaveGroup()
            return
        }
        val group = resolveUidToUin(peer, loader)
        if (group.toLongOrNull() == null) return
        if (currentGroupUin != group) {
            currentGroupUin = group
            onGroupEntered(group, loader)
        }
    }

    internal fun currentGroup(): String = currentGroupUin
    internal fun cachedCurrentGroupMembers(): List<TNTGroupMember> = groupMemberCache[currentGroupUin].orEmpty()

    internal fun fetchCurrentGroupMembers(callback: (List<TNTGroupMember>) -> Unit) {
        val group = currentGroupUin
        val loader = hostLoader
        if (group.isBlank() || loader == null) {
            main.post { callback(emptyList()) }
            return
        }
        val cached = groupMemberCache[group]
        if (!cached.isNullOrEmpty()) {
            main.post { callback(cached) }
            return
        }
        loadGroupMembers(group, loader) { members ->
            if (members.isNotEmpty()) groupMemberCache[group] = members
            callback(members)
        }
    }

    private fun leaveGroup(clearCurrentGroup: Boolean = true) {
        if (clearCurrentGroup) currentGroupUin = ""
        runGeneration++
        nextSend?.let(main::removeCallbacks)
        nextSend = null
        synchronized(sendQueue) { sendQueue.clear() }
    }

    private fun onGroupEntered(group: String, loader: ClassLoader) {
        currentGroupUin = group
        if (!isEnabled()) return
        val now = System.currentTimeMillis()
        val last = lastGroupProbe[group] ?: 0L
        if (now - last < 12_000L) return
        lastGroupProbe[group] = now

        fun fetch(retry: Boolean) {
            loadGroupMembers(group, loader) { members ->
                if (currentGroupUin != group || !isEnabled()) return@loadGroupMembers
                if (members.isNotEmpty()) {
                    groupMemberCache[group] = members
                    val present = members.map { it.uin }.toSet()
                    val matched = configuredTargets().filter { it in present }
                    if (matched.isNotEmpty()) enqueuePokes(group, matched)
                } else if (retry) {
                    // QQ can report the AIO group before its member list is ready.
                    main.postDelayed({
                        if (currentGroupUin == group && isEnabled()) fetch(false)
                    }, 2200L)
                }
            }
        }
        fetch(true)
    }

    private fun loadGroupMembers(group: String, loader: ClassLoader, callback: (List<TNTGroupMember>) -> Unit) {
        Thread({
            try {
                val app = AppRuntimeHelper.getAppRuntime() ?: throw IllegalStateException("QQ Runtime 尚未就绪")
                val kernelType = loader.loadClass("com.tencent.qqnt.kernel.api.IKernelService")
                val getRuntime = app.javaClass.methods.first {
                    it.name == "getRuntimeService" && it.parameterTypes.size == 2 &&
                        it.parameterTypes[0] == Class::class.java
                }
                val kernel = getRuntime.invoke(app, kernelType, "")
                    ?: throw IllegalStateException("QQ KernelService 不可用")
                val groupWrapper = kernel.javaClass.methods.first {
                    it.name == "getGroupService" && it.parameterTypes.isEmpty()
                }.invoke(kernel) ?: throw IllegalStateException("GroupService 不可用")
                val groupService = groupWrapper.javaClass.methods.firstOrNull {
                    it.name == "getService" && it.parameterTypes.isEmpty()
                }?.invoke(groupWrapper) ?: groupWrapper

                val callbackType = loader.loadClass("com.tencent.qqnt.kernel.nativeinterface.IGroupMemberListCallback")
                val members = ConcurrentHashMap<String, TNTGroupMember>()
                val delivered = java.util.concurrent.atomic.AtomicBoolean(false)
                val deliveryLock = Any()
                var deliveryTask: Runnable? = null

                fun stringValue(owner: Any, names: List<String>): String {
                    for (name in names) {
                        val value = runCatching {
                            owner.javaClass.methods.firstOrNull {
                                it.parameterTypes.isEmpty() && (it.name == name || it.name == "get" + name.replaceFirstChar { c -> c.uppercase() })
                            }?.invoke(owner)
                        }.getOrNull()?.toString().orEmpty()
                        if (value.isNotBlank()) return value
                        val field = runCatching {
                            generateSequence(owner.javaClass as Class<*>?) { it.superclass }
                                .mapNotNull { type -> runCatching { type.getDeclaredField(name).apply { isAccessible = true } }.getOrNull() }
                                .firstOrNull()?.get(owner)?.toString()
                        }.getOrNull().orEmpty()
                        if (field.isNotBlank()) return field
                    }
                    return ""
                }

                fun addMember(key: String?, info: Any?) {
                    if (info == null) return
                    val rawUin = listOf(
                        stringValue(info, listOf("uin", "Uin", "memberUin", "member_uin")),
                        stringValue(info, listOf("uid", "Uid")),
                        key.orEmpty()
                    ).firstOrNull { it.matches(Regex("[0-9]{5,12}")) || it.startsWith("u_") }.orEmpty()
                    val uin = if (rawUin.startsWith("u_")) resolveUidToUin(rawUin, loader) else rawUin
                    if (!uin.matches(Regex("[0-9]{5,12}"))) return
                    val nick = stringValue(info, listOf("nick", "nickName", "nickname", "name"))
                    val card = stringValue(info, listOf("cardName", "card", "groupCard", "groupName"))
                    val remark = stringValue(info, listOf("remark", "friendRemark"))
                    members[uin] = TNTGroupMember(uin, nick, card, remark)
                }

                fun consume(value: Any?, depth: Int = 0) {
                    if (value == null || depth > 3) return
                    when (value) {
                        is Map<*, *> -> value.forEach { (key, item) ->
                            if (item != null && item !is String && item !is Number && item !is Boolean) addMember(key?.toString(), item)
                        }
                        is Iterable<*> -> value.forEach { consume(it, depth + 1) }
                        is Array<*> -> value.forEach { consume(it, depth + 1) }
                        else -> {
                            val getters = listOf("getInfos", "getMemberList", "getList", "getGroupMemberList", "getMembers")
                            for (getter in getters) {
                                val child = callGetter(value, getter)
                                if (child != null && child !== value) {
                                    consume(child, depth + 1)
                                    break
                                }
                            }
                            addMember(null, value)
                        }
                    }
                }

                fun deliver(force: Boolean) {
                    synchronized(deliveryLock) {
                        deliveryTask?.let(main::removeCallbacks)
                        deliveryTask = null
                        if (delivered.get()) return
                        val rows = members.values.sortedBy { it.displayName.lowercase(Locale.ROOT) }
                        if (force || rows.isNotEmpty()) {
                            delivered.set(true)
                            main.post { callback(rows) }
                        }
                    }
                }

                fun readProperty(owner: Any?, names: List<String>): Any? {
                    if (owner == null) return null
                    for (name in names) {
                        val method = owner.javaClass.methods.firstOrNull {
                            it.parameterTypes.isEmpty() &&
                                (it.name == name || it.name == "get" + name.replaceFirstChar { c -> c.uppercase() })
                        }
                        val fromMethod = runCatching { method?.invoke(owner) }.getOrNull()
                        if (fromMethod != null) return fromMethod
                        val field = generateSequence(owner.javaClass as Class<*>?) { it.superclass }
                            .mapNotNull { type -> runCatching { type.getDeclaredField(name).apply { isAccessible = true } }.getOrNull() }
                            .firstOrNull()
                        val fromField = runCatching { field?.get(owner) }.getOrNull()
                        if (fromField != null) return fromField
                    }
                    return null
                }

                fun consumeResult(result: Any?) {
                    if (result == null) return
                    // QQNT's callback result is GroupMemberListResult { HashMap<String, MemberInfo> infos }.
                    val infos = readProperty(result, listOf("infos", "memberList", "members", "list"))
                    if (infos != null) consume(infos) else consume(result)
                }

                val proxy = Proxy.newProxyInstance(callbackType.classLoader, arrayOf(callbackType)) { proxyObject, method, args ->
                    when (method.name) {
                        "toString" -> "TNTGroupMemberListCallback"
                        "hashCode" -> System.identityHashCode(proxyObject)
                        "equals" -> proxyObject === args?.firstOrNull()
                        "onResult" -> {
                            val code = args?.getOrNull(0) as? Number
                            val result = args?.getOrNull(2)
                            if (code == null || code.toInt() == 0) consumeResult(result)
                            else android.util.Log.w("TNT-GroupMembers", "getAllMemberList failed code=${code.toInt()}")
                            deliver(true)
                            null
                        }
                        else -> when (method.returnType) {
                            java.lang.Boolean.TYPE -> false
                            java.lang.Integer.TYPE -> 0
                            java.lang.Long.TYPE -> 0L
                            else -> null
                        }
                    }
                }
                val getAll = groupService.javaClass.methods.firstOrNull {
                    it.name in setOf("getAllMemberList", "getAllMemberListV2") &&
                        it.parameterTypes.size == 3 &&
                        (it.parameterTypes[0] == java.lang.Long.TYPE || it.parameterTypes[0] == java.lang.Long::class.java) &&
                        (it.parameterTypes[1] == java.lang.Boolean.TYPE || it.parameterTypes[1] == java.lang.Boolean::class.java) &&
                        it.parameterTypes[2].isAssignableFrom(callbackType)
                } ?: throw IllegalStateException("当前 QQ 未找到 getAllMemberList/getAllMemberListV2 接口")
                runCatching { getAll.invoke(groupService, group.toLong(), true, proxy) }
                    .recoverCatching { getAll.invoke(groupService, group.toLong(), false, proxy) }
                    .getOrThrow()
                main.postDelayed({ deliver(true) }, 10000L)
            } catch (error: Throwable) {
                android.util.Log.w("TNT-AutoPoke", "Unable to load group members", error)
                main.post {
                    val ctx = ContextUtils.getCurrentActivity() ?: HostInfo.getApplication()
                    Toast.makeText(ctx, "读取群成员失败：" + (error.message ?: error.javaClass.simpleName), Toast.LENGTH_LONG).show()
                    callback(emptyList())
                }
            }
        }, "TNT-AutoPoke-Members").start()
    }

    private fun callGetter(owner: Any, name: String): Any? =
        runCatching { owner.javaClass.methods.firstOrNull { it.name == name && it.parameterTypes.isEmpty() }?.invoke(owner) }.getOrNull()

    private fun enqueuePokes(group: String, targets: List<String>) {
        val state = readDailyState()
        val perPersonMax = config().getIntOrDefault(KEY_PERSON_LIMIT, 1).coerceIn(1, 10)
        val dailyMax = config().getIntOrDefault(KEY_DAILY_LIMIT, 5).coerceIn(1, 100)
        val pending = ArrayDeque<Pair<String, String>>()
        targets.forEach { target ->
            val already = state.optJSONObject("people")?.optInt(target, 0) ?: 0
            repeat((perPersonMax - already).coerceAtLeast(0)) { pending.addLast(group to target) }
        }
        synchronized(sendQueue) {
            if (currentGroupUin != group) return
            sendQueue.clear()
            while (pending.isNotEmpty() && state.optInt("total", 0) + sendQueue.size < dailyMax) {
                sendQueue.addLast(pending.removeFirst())
            }
        }
        if (sendQueue.isNotEmpty()) {
            runGeneration++
            sendNextPoke(runGeneration)
        }
    }

    private fun sendNextPoke(generation: Int) {
        if (generation != runGeneration || !isEnabled()) return
        val next = synchronized(sendQueue) { if (sendQueue.isEmpty()) null else sendQueue.removeFirst() } ?: return
        val group = next.first
        val target = next.second
        if (currentGroupUin != group) {
            synchronized(sendQueue) { sendQueue.clear() }
            return
        }
        val state = readDailyState()
        val total = state.optInt("total", 0)
        val dailyMax = config().getIntOrDefault(KEY_DAILY_LIMIT, 5).coerceIn(1, 100)
        if (total >= dailyMax) return
        val people = state.optJSONObject("people") ?: JSONObject()
        val personMax = config().getIntOrDefault(KEY_PERSON_LIMIT, 1).coerceIn(1, 10)
        val already = people.optInt(target, 0)
        if (already >= personMax) {
            main.post { sendNextPoke(generation) }
            return
        }
        try {
            sendPoke(group, target)
            people.put(target, already + 1)
            state.put("people", people).put("total", total + 1)
            config().edit().putString(KEY_DAILY_STATE, state.toString()).apply()
            val ctx = ContextUtils.getCurrentActivity() ?: HostInfo.getApplication()
            Toast.makeText(ctx, "已对群友 " + target + " 拍一拍（" + (already + 1) + "/" + personMax + "）", Toast.LENGTH_SHORT).show()
        } catch (error: Throwable) {
            android.util.Log.w("TNT-AutoPoke", "PaiYiPaiHandler send call failed", error)
            val ctx = ContextUtils.getCurrentActivity() ?: HostInfo.getApplication()
            Toast.makeText(ctx, "拍一拍发送失败：" + (error.message ?: error.javaClass.simpleName), Toast.LENGTH_LONG).show()
        }
        if (synchronized(sendQueue) { sendQueue.isNotEmpty() }) {
            val seconds = config().getIntOrDefault(KEY_INTERVAL, 15).coerceIn(12, 600)
            val task = Runnable { sendNextPoke(generation) }
            nextSend = task
            main.postDelayed(task, seconds * 1000L)
        }
    }

    private fun sendPoke(group: String, target: String) {
        val loader = hostLoader ?: throw IllegalStateException("QQ ClassLoader 未准备")
        val app = AppRuntimeHelper.getQQAppInterface() ?: throw IllegalStateException("QQ AppInterface 不可用")
        val handlerClass = loader.loadClass("com.tencent.mobileqq.paiyipai.PaiYiPaiHandler")
        val getter = app.javaClass.methods.firstOrNull {
            it.name == "getBusinessHandler" && it.parameterTypes.contentEquals(arrayOf(String::class.java))
        } ?: throw IllegalStateException("QQ AppInterface 缺少 getBusinessHandler")
        val handler = getter.invoke(app, handlerClass.name) ?: throw IllegalStateException("PaiYiPaiHandler 不可用")
        val signature = arrayOf(
            String::class.java, String::class.java,
            Int::class.javaPrimitiveType, Int::class.javaPrimitiveType
        )
        val all = (handlerClass.declaredMethods.asSequence() + handlerClass.methods.asSequence())
            .filter { it.parameterTypes.contentEquals(signature) }
            .distinctBy { it.name + it.parameterTypes.joinToString { type -> type.name } }
            .toList()
        if (all.isEmpty()) throw IllegalStateException("当前 QQ 的拍一拍发送方法签名不匹配")
        val knownNames = listOf("S2", "r4", "H2", "p4", "P2")
        val candidates = all.sortedWith(compareBy< java.lang.reflect.Method >(
            { knownNames.indexOf(it.name).let { rank -> if (rank < 0) Int.MAX_VALUE else rank } },
            { it.name.length }
        ))
        val selected = when {
            candidates.size == 1 -> candidates.first()
            candidates.first().name in knownNames -> candidates.first()
            else -> throw IllegalStateException("检测到多个候选发送方法，无法安全确定：" + candidates.joinToString { it.name })
        }
        selected.isAccessible = true
        val result = selected.invoke(handler, target, group, 2, 0)
        if (result is Boolean && !result) {
            throw IllegalStateException("QQ 拍一拍接口拒绝了此次请求")
        }
    }

    fun showSettings(context: Context) {
        val cfg = config()
        val enabled = CheckBox(context).apply {
            text = "开启自动拍一拍"
            isChecked = cfg.getBooleanOrFalse(KEY_ENABLED)
            setTextColor(TNTColors.ink)
            textSize = 14f
        }
        val targets = TNTUi.searchField(context, "输入 QQ 号；多个号码用逗号或空格分隔")
        targets.setText(cfg.getStringOrDefault(KEY_TARGETS, ""))
        val pick = Button(context).apply {
            text = if (currentGroupUin.isBlank()) "从当前群选择群友（先进入群聊）" else "从当前群选择群友 · " + currentGroupUin
            isAllCaps = false
            setOnClickListener { showMemberPicker(context, targets) }
        }
        val person = numberInput(context, cfg.getIntOrDefault(KEY_PERSON_LIMIT, 1).toString(), "同一人每天最多次数")
        val daily = numberInput(context, cfg.getIntOrDefault(KEY_DAILY_LIMIT, 5).toString(), "每天最多发送次数")
        val interval = numberInput(context, cfg.getIntOrDefault(KEY_INTERVAL, 15).toString(), "发送间隔（秒，最少 12 秒）")
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpOf(context, 18), dpOf(context, 12), dpOf(context, 18), dpOf(context, 8))
            background = TNTUi.rounded(context, TNTColors.paperBright, TNTColors.paperLine, 18)
            addView(enabled)
            addView(TNTUi.label(context, "目标 QQ 号", 12f, TNTColors.accent, true))
            addView(targets, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dpOf(context, 48)))
            addView(pick, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dpOf(context, 46)))
            addView(TNTUi.label(context, "次数与速度限制", 12f, TNTColors.accent, true).apply {
                setPadding(0, dpOf(context, 12), 0, dpOf(context, 4))
            })
            addView(person, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dpOf(context, 48)))
            addView(daily, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dpOf(context, 48)).apply { topMargin = dpOf(context, 7) })
            addView(interval, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dpOf(context, 48)).apply { topMargin = dpOf(context, 7) })
            addView(TNTUi.label(
                context,
                "进入包含目标 QQ 号的群聊后才会发送。次数按自然日统计；不会关闭 QQ 自身的防刷屏和冷却限制。悬浮窗与此处共用配置。",
                11f, TNTColors.textMuted
            ).apply { setPadding(0, dpOf(context, 10), 0, dpOf(context, 4)) })
        }
        AlertDialog.Builder(context)
            .setTitle("抓取区 · 自动拍一拍")
            .setView(panel)
            .setPositiveButton("保存配置") { _, _ ->
                val selected = parseTargets(targets.text?.toString().orEmpty())
                val personMax = person.text?.toString()?.toIntOrNull()
                val dailyMax = daily.text?.toString()?.toIntOrNull()
                val seconds = interval.text?.toString()?.toIntOrNull()
                if ((enabled.isChecked && selected.isEmpty()) || personMax == null || dailyMax == null || seconds == null) {
                    Toast.makeText(context, "开启自动拍一拍时至少填写一个有效 QQ 号，并填写次数与间隔", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                cfg.edit()
                    .putBoolean(KEY_ENABLED, enabled.isChecked)
                    .putString(KEY_TARGETS, selected.joinToString(","))
                    .putInt(KEY_PERSON_LIMIT, personMax.coerceIn(1, 10))
                    .putInt(KEY_DAILY_LIMIT, dailyMax.coerceIn(1, 100))
                    .putInt(KEY_INTERVAL, seconds.coerceIn(12, 600))
                    .apply()
                Toast.makeText(context, if (enabled.isChecked) "自动拍一拍已开启（每位对象依次发送，间隔不少于 12 秒）" else "自动拍一拍已关闭", Toast.LENGTH_LONG).show()
                if (enabled.isChecked && currentGroupUin.isNotBlank()) {
                    hostLoader?.let { onGroupEntered(currentGroupUin, it) }
                } else if (!enabled.isChecked) {
                    // Stop the auto-poke queue but keep the current group context for Marked Users.
                    leaveGroup(clearCurrentGroup = false)
                }
            }
            .setNegativeButton("关闭", null)
            .showTNTStarfield(context)
    }

    private fun showMemberPicker(context: Context, targetInput: EditText) {
        val group = currentGroupUin
        val loader = hostLoader
        if (group.isBlank() || loader == null) {
            Toast.makeText(context, "请先进入目标群聊，再打开成员选择", Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(context, "正在读取群成员…", Toast.LENGTH_SHORT).show()
        loadGroupMembers(group, loader) { members ->
            if (members.isEmpty()) {
                Toast.makeText(context, "当前群没有可读取的成员资料", Toast.LENGTH_LONG).show()
                return@loadGroupMembers
            }
            val selected = parseTargets(targetInput.text?.toString().orEmpty()).toMutableSet()
            val filtered = members.toMutableList()
            val search = TNTUi.searchField(context, "搜索群昵称、群名片或 QQ 号（支持部分匹配）")
            val list = ListView(context).apply { dividerHeight = dpOf(context, 1) }
            val labels = ArrayAdapter(context, android.R.layout.simple_list_item_1, ArrayList<String>())
            list.adapter = labels
            val count = TNTUi.label(context, "", 12f, TNTColors.textSecondary)
            fun refresh(query: String = search.text?.toString().orEmpty()) {
                filtered.clear()
                val key = query.trim().lowercase(Locale.ROOT)
                filtered.addAll(members.filter {
                    key.isBlank() || it.uin.contains(key) ||
                        it.displayName.lowercase(Locale.ROOT).contains(key) ||
                        it.nick.lowercase(Locale.ROOT).contains(key) ||
                        it.card.lowercase(Locale.ROOT).contains(key) ||
                        it.remark.lowercase(Locale.ROOT).contains(key)
                })
                labels.clear()
                filtered.forEach { member ->
                    labels.add((if (member.uin in selected) "✓  " else "＋  ") +
                        member.displayName + "   ·   " + member.uin)
                }
                count.text = "已选 ${selected.size} 人 · 当前显示 ${filtered.size} 人"
            }
            search.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = refresh(s?.toString().orEmpty())
                override fun afterTextChanged(s: android.text.Editable?) = Unit
            })
            val panel = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dpOf(context, 16), dpOf(context, 8), dpOf(context, 16), dpOf(context, 4))
                addView(search, LinearLayout.LayoutParams(-1, dpOf(context, 46)))
                addView(count, LinearLayout.LayoutParams(-1, dpOf(context, 32)))
                addView(list, LinearLayout.LayoutParams(-1, dpOf(context, 340)))
            }
            refresh("")
            val dialog = AlertDialog.Builder(context)
                .setTitle("选择当前群友 · ${members.size} 人")
                .setView(panel)
                .setPositiveButton("完成", null)
                .setNeutralButton("全选搜索结果", null)
                .setNegativeButton("取消", null)
                .create()
            list.setOnItemClickListener { _, _, position, _ ->
                val member = filtered.getOrNull(position) ?: return@setOnItemClickListener
                if (!selected.add(member.uin)) selected.remove(member.uin)
                refresh()
            }
            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                    filtered.forEach { selected.add(it.uin) }
                    refresh()
                    Toast.makeText(context, "已选中当前搜索结果", Toast.LENGTH_SHORT).show()
                }
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    targetInput.setText(selected.joinToString(","))
                    targetInput.setSelection(targetInput.text?.length ?: 0)
                    dialog.dismiss()
                }
            }
            dialog.show()
        }
    }

    private fun numberInput(context: Context, value: String, hint: String): EditText =
        TNTUi.searchField(context, hint).apply {
            setText(value)
            inputType = InputType.TYPE_CLASS_NUMBER
        }

    private fun parseTargets(value: String): List<String> =
        value.split(Regex("[,，;；\\s]+"))
            .map { it.trim() }
            .filter { it.matches(Regex("[1-9][0-9]{4,11}")) }
            .distinct()
            .take(20)

    private fun configuredTargets(): List<String> = parseTargets(config().getStringOrDefault(KEY_TARGETS, ""))
    private fun isEnabled(): Boolean = config().getBooleanOrFalse(KEY_ENABLED)
    private fun config(): ConfigManager = ConfigManager.getDefaultConfig()

    private fun readDailyState(): JSONObject {
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        val stored = runCatching { JSONObject(config().getStringOrDefault(KEY_DAILY_STATE, "")) }.getOrDefault(JSONObject())
        if (stored.optString("date") != date) {
            return JSONObject().put("date", date).put("total", 0).put("people", JSONObject())
        }
        if (stored.optJSONObject("people") == null) stored.put("people", JSONObject())
        return stored
    }
}
