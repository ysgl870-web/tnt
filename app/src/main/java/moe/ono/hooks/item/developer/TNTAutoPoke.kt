package moe.ono.hooks.item.developer

import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.widget.Button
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
internal object TNTAutoPoke {
    private const val KEY_ENABLED = "tnt.auto_poke.enabled"
    private const val KEY_TARGETS = "tnt.auto_poke.targets"
    private const val KEY_PERSON_LIMIT = "tnt.auto_poke.person_limit"
    private const val KEY_DAILY_LIMIT = "tnt.auto_poke.daily_limit"
    private const val KEY_INTERVAL = "tnt.auto_poke.interval_seconds"
    private const val KEY_DAILY_STATE = "tnt.auto_poke.daily_state"

    private val main = Handler(Looper.getMainLooper())
    private val lastGroupProbe = ConcurrentHashMap<String, Long>()
    private val sendQueue = ArrayDeque<Pair<String, String>>()
    @Volatile private var hostLoader: ClassLoader? = null
    @Volatile private var installed = false
    @Volatile private var currentGroupUin = ""
    @Volatile private var runGeneration = 0
    private var nextSend: Runnable? = null

    private data class Member(val uin: String, val nick: String, val card: String, val remark: String) {
        val displayName: String get() = card.ifBlank { remark.ifBlank { nick.ifBlank { uin } } }
    }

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
                        val chatType = readField(contact, "d") as? Number
                        val peerUid = readField(contact, "e") as? String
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

    private fun leaveGroup() {
        currentGroupUin = ""
        runGeneration++
        nextSend?.let(main::removeCallbacks)
        nextSend = null
        synchronized(sendQueue) { sendQueue.clear() }
    }

    private fun onGroupEntered(group: String, loader: ClassLoader) {
        currentGroupUin = group
        if (!isEnabled()) return
        val targets = configuredTargets()
        if (targets.isEmpty()) return
        val now = System.currentTimeMillis()
        val last = lastGroupProbe[group] ?: 0L
        if (now - last < 12_000L) return
        lastGroupProbe[group] = now
        loadGroupMembers(group, loader) { members ->
            if (currentGroupUin != group || !isEnabled()) return@loadGroupMembers
            val present = members.map { it.uin }.toSet()
            val matched = targets.filter { it in present }
            if (matched.isNotEmpty()) enqueuePokes(group, matched)
        }
    }

    private fun loadGroupMembers(group: String, loader: ClassLoader, callback: (List<Member>) -> Unit) {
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
                val members = ConcurrentHashMap<String, Member>()
                val proxy = Proxy.newProxyInstance(loader, arrayOf(callbackType)) { _, method, args ->
                    if (method.name == "onResult" && args != null && args.size >= 3) {
                        val result = args[2]
                        if (result != null) {
                            val infos = result.javaClass.methods.firstOrNull {
                                it.name == "getInfos" && it.parameterTypes.isEmpty()
                            }?.invoke(result) as? Map<*, *>
                            infos?.values?.forEach { info ->
                                if (info != null) {
                                    val uin = callGetter(info, "getUin")?.toString().orEmpty()
                                    if (uin.matches(Regex("[0-9]{5,12}"))) {
                                        members[uin] = Member(
                                            uin,
                                            callGetter(info, "getNick")?.toString().orEmpty(),
                                            callGetter(info, "getCardName")?.toString().orEmpty(),
                                            callGetter(info, "getRemark")?.toString().orEmpty()
                                        )
                                    }
                                }
                            }
                            val finished = (callGetter(result, "getFinish") as? Boolean)
                                ?: (readField(result, "finish") as? Boolean) ?: true
                            if (finished) {
                                val rows = members.values.sortedBy { it.displayName.lowercase(Locale.ROOT) }
                                main.post { callback(rows) }
                            }
                        }
                    }
                    null
                }
                val getAll = groupService.javaClass.methods.first {
                    it.name == "getAllMemberList" && it.parameterTypes.size == 3
                }
                getAll.invoke(groupService, group.toLong(), true, proxy)
            } catch (error: Throwable) {
                android.util.Log.w("TNT-AutoPoke", "Unable to load group members", error)
                main.post {
                    val ctx = ContextUtils.getCurrentActivity() ?: HostInfo.getApplication()
                    Toast.makeText(ctx, "读取群成员失败：" + (error.message ?: error.javaClass.simpleName), Toast.LENGTH_LONG).show()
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
            android.util.Log.w("TNT-AutoPoke", "PaiYiPaiHandler.S2 call failed", error)
            val ctx = ContextUtils.getCurrentActivity() ?: HostInfo.getApplication()
            Toast.makeText(ctx, "拍一拍发送失败：" + (error.message ?: error.javaClass.simpleName), Toast.LENGTH_LONG).show()
        }
        if (synchronized(sendQueue) { sendQueue.isNotEmpty() }) {
            val seconds = config().getIntOrDefault(KEY_INTERVAL, 10).coerceIn(10, 600)
            val task = Runnable { sendNextPoke(generation) }
            nextSend = task
            main.postDelayed(task, seconds * 1000L)
        }
    }

    private fun sendPoke(group: String, target: String) {
        val loader = hostLoader ?: throw IllegalStateException("QQ ClassLoader 未准备")
        val app = AppRuntimeHelper.getQQAppInterface() ?: throw IllegalStateException("QQ AppInterface 不可用")
        val handlerClass = loader.loadClass("com.tencent.mobileqq.paiyipai.PaiYiPaiHandler")
        val getter = app.javaClass.methods.first {
            it.name == "getBusinessHandler" && it.parameterTypes.contentEquals(arrayOf(String::class.java))
        }
        val handler = getter.invoke(app, handlerClass.name) ?: throw IllegalStateException("PaiYiPaiHandler 不可用")
        val send = handlerClass.methods.first {
            it.name == "S2" && it.parameterTypes.contentEquals(
                arrayOf(String::class.java, String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            )
        }
        send.isAccessible = true
        send.invoke(handler, target, group, 2, 0)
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
        val interval = numberInput(context, cfg.getIntOrDefault(KEY_INTERVAL, 10).toString(), "发送间隔（秒，最少 10 秒）")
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
                if (selected.isEmpty() || personMax == null || dailyMax == null || seconds == null) {
                    Toast.makeText(context, "请填写有效 QQ 号及数字次数配置", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                cfg.edit()
                    .putBoolean(KEY_ENABLED, enabled.isChecked)
                    .putString(KEY_TARGETS, selected.joinToString(","))
                    .putInt(KEY_PERSON_LIMIT, personMax.coerceIn(1, 10))
                    .putInt(KEY_DAILY_LIMIT, dailyMax.coerceIn(1, 100))
                    .putInt(KEY_INTERVAL, seconds.coerceIn(10, 600))
                    .apply()
                Toast.makeText(context, if (enabled.isChecked) "自动拍一拍已开启（间隔不少于 10 秒）" else "自动拍一拍已关闭", Toast.LENGTH_LONG).show()
                if (enabled.isChecked && currentGroupUin.isNotBlank()) {
                    hostLoader?.let { onGroupEntered(currentGroupUin, it) }
                } else if (!enabled.isChecked) {
                    leaveGroup()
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
            val labels = members.map { it.displayName + "   " + it.uin }.toTypedArray()
            AlertDialog.Builder(context)
                .setTitle("选择当前群友 · " + members.size + " 人")
                .setItems(labels) { _, which ->
                    members.getOrNull(which)?.let { member ->
                        val selected = parseTargets(targetInput.text?.toString().orEmpty()).toMutableList()
                        if (member.uin !in selected) selected.add(member.uin)
                        targetInput.setText(selected.joinToString(","))
                        targetInput.setSelection(targetInput.text?.length ?: 0)
                    }
                }
                .setNegativeButton("取消", null)
                .showTNTStarfield(context)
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
