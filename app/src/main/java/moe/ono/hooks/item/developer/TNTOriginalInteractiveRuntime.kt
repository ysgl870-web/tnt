package moe.ono.hooks.item.developer

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import dalvik.system.DexClassLoader
import moe.ono.bridge.ntapi.ChatTypeConstants
import moe.ono.config.ConfigManager
import moe.ono.util.ContextUtils
import moe.ono.util.HostInfo
import moe.ono.util.QAppUtils
import moe.ono.util.Session
import java.io.File
import java.util.LinkedHashSet
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.lang.ref.WeakReference

/**
 * Runs the original user-supplied Winter and Hoops engines from 脚本.zip.
 * The engines remain isolated in their own DexClassLoaders; TNT only adapts
 * QQ chat/member lifecycle and persists their settings.
 */
internal object TNTOriginalInteractiveRuntime {
    private const val CHRISTMAS_ENABLED = "tnt.qfun.christmas.enabled"
    private const val CHRISTMAS_SCENE = "tnt.qfun.christmas.scene"
    private const val CHRISTMAS_SIZE = "tnt.qfun.christmas.size"
    private const val CHRISTMAS_LOOP = "tnt.qfun.christmas.loop"
    private const val CHRISTMAS_SOUND = "tnt.qfun.christmas.sound"
    private const val CHRISTMAS_SHAKE = "tnt.qfun.christmas.shake"
    private const val BASKETBALL_SHAKE = "tnt.qfun.basketball.shake"
    private const val BASKETBALL_SPEED = "tnt.qfun.basketball.speed"
    private const val BASKETBALL_SOURCE = "tnt.qfun.basketball.source"

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var hostLoader: ClassLoader? = null
    @Volatile private var app: Application? = null
    @Volatile private var callbacksInstalled = false
    @Volatile private var activeActivity = WeakReference<Activity>(null)

    private var winterLoader: DexClassLoader? = null
    private var winter: Any? = null
    private var winterDirectory: File? = null
    private var winterPeer = ""
    private var winterActivity = WeakReference<Activity>(null)

    private var hoopsLoader: DexClassLoader? = null
    private var hoops: Any? = null
    private var hoopsDirectory: File? = null
    private var hoopsPeer = ""
    private var hoopsActivity = WeakReference<Activity>(null)

    private val lifecycle = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) {
            if (activity.packageName != "com.tencent.mobileqq") return
            activeActivity = WeakReference(activity)
            // QQNT restores the Activity before its AIO session/contact is ready.
            // Retry after the chat fragment and peer id have been populated.
            longArrayOf(220L, 620L, 1180L, 1960L, 2860L).forEach { delay ->
                main.postDelayed({
                    if (activeActivity.get() === activity && !activity.isFinishing && !activity.isDestroyed) {
                        syncActivity(activity)
                    }
                }, delay)
            }
        }
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) {
            if (activeActivity.get() === activity) activeActivity.clear()
        }
    }

    @Synchronized
    fun install(loader: ClassLoader) {
        hostLoader = loader
        if (callbacksInstalled) return
        val application = runCatching { HostInfo.getApplication() as? Application }.getOrNull() ?: return
        app = application
        runCatching { application.registerActivityLifecycleCallbacks(lifecycle) }
            .onSuccess { callbacksInstalled = true }
    }

    fun refresh(context: Context) {
        install(context.classLoader)
        val cfg = ConfigManager.getDefaultConfig()
        val christmasOn = cfg.getBooleanOrDefault(CHRISTMAS_ENABLED, false)
        val basketballOn = cfg.getBooleanOrDefault(BASKETBALL_SHAKE, false)
        val activity = activeActivity.get() ?: runCatching { ContextUtils.getCurrentActivity() }.getOrNull()
        // Recreate the isolated engines so changed TNT settings (scene, size, loop,
        // speed and avatar source) are applied instead of keeping constructor-time values.
        main.post {
            closeWinter()
            closeHoops()
            if (christmasOn || basketballOn) activity?.let(::syncActivity)
        }
    }

    fun previewChristmas(context: Context) {
        val activity = currentGroupActivity(context) ?: return
        val engine = ensureWinter(context) ?: return
        bindWinter(engine, activity, currentGroupId())
        // The original menu/dialog is intentionally not invoked. TNT owns the controls;
        // the engine is only bound to the active group and receives the selected scene.
        runCatching {
            engine.javaClass.getMethod("change", String::class.java).invoke(engine, currentGroupId())
            persistWinter(engine)
            toast(context, "圣诞场景参数已应用到当前群聊")
        }.onFailure { toast(context, "圣诞场景应用失败：" + (it.cause?.message ?: it.message)) }
    }

    fun previewBasketball(context: Context) {
        val activity = currentGroupActivity(context) ?: return
        val engine = ensureHoops(context, activity) ?: return
        bindHoops(engine, activity, currentGroupId())
        // Hoops is bound directly to QQ's current group. Do not expose its legacy panel.
        runCatching {
            persistHoops(engine)
            toast(context, "篮球动作已绑定当前群聊；摇一摇控制由 TNT 设置")
        }.onFailure { toast(context, "篮球动作应用失败：" + (it.cause?.message ?: it.message)) }
    }

    private fun currentGroupActivity(context: Context): Activity? {
        val activity = activeActivity.get() ?: runCatching { ContextUtils.getCurrentActivity() }.getOrNull()
        val group = currentGroupId()
        if (activity == null || activity.isFinishing || activity.isDestroyed ||
            activity.packageName != "com.tencent.mobileqq" || group.isBlank()) {
            toast(context, "请先进入 QQ 群聊页面，并等待群成员信息加载完成")
            return null
        }
        return activity
    }

    private fun currentGroupId(): String {
        val type = runCatching { Session.getCurrentChatType() }.getOrDefault(-1)
        if (type != ChatTypeConstants.GROUP) return ""
        val cached = runCatching { TNTAutoPoke.currentGroup() }.getOrDefault("")
        if (cached.matches(Regex("[1-9][0-9]{4,11}"))) return cached
        val peer = runCatching { Session.getCurrentPeerID() }.getOrDefault("")
        if (peer.matches(Regex("[1-9][0-9]{4,11}"))) return peer
        return resolveUid(peer)
    }

    private fun resolveUid(peer: String): String {
        if (!peer.startsWith("u_")) return ""
        return runCatching {
            val loader = hostLoader ?: return ""
            val qroute = loader.loadClass("com.tencent.mobileqq.qroute.QRoute")
            val apiClass = loader.loadClass("com.tencent.relation.common.api.IRelationNTUinAndUidApi")
            val api = qroute.methods.first { it.name == "api" && it.parameterTypes.contentEquals(arrayOf(Class::class.java)) }
                .invoke(null, apiClass)
            apiClass.getMethod("getUinFromUid", String::class.java).invoke(api, peer)?.toString().orEmpty()
        }.getOrDefault("")
    }

    private fun syncActivity(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed || activity.packageName != "com.tencent.mobileqq") return
        val cfg = ConfigManager.getDefaultConfig()
        val group = currentGroupId()
        if (group.isBlank()) {
            // Never leave a previous group's scene attached after switching to a private chat.
            closeWinter()
            closeHoops()
            return
        }
        if (cfg.getBooleanOrDefault(CHRISTMAS_ENABLED, false)) {
            val engine = ensureWinter(activity)
            if (engine != null) bindWinter(engine, activity, group)
        } else {
            closeWinter()
        }
        if (cfg.getBooleanOrDefault(BASKETBALL_SHAKE, false)) {
            val engine = ensureHoops(activity, activity)
            if (engine != null) bindHoops(engine, activity, group)
        } else {
            closeHoops()
        }
    }

    private fun ensurePayload(context: Context, folder: String): File {
        val root = File(context.filesDir, "tnt_qfun_original")
        val destination = File(root, folder)
        val required = if (folder == "圣诞节快乐") {
            listOf("winter.dex", "winter.m4a", "圣诞树/core.html", "圣诞树/tree.html")
        } else {
            listOf("court.dex", "court.bin")
        }
        if (required.all { File(destination, it).isFile }) return destination
        // A previous interrupted copy must not be mistaken for a complete engine install.
        root.mkdirs()
        copyAssetTree(context, "qfun/$folder", destination)
        val missing = required.filterNot { File(destination, it).isFile }
        check(missing.isEmpty()) {
            "原脚本资源不完整（" + folder + "）：" + missing.joinToString("、") +
                "；请检查 APK assets/qfun/" + folder
        }
        return destination
    }

    private fun copyAssetTree(context: Context, assetPath: String, destination: File) {
        val children = runCatching { context.assets.list(assetPath) }.getOrNull().orEmpty()
        if (children.isEmpty()) {
            destination.parentFile?.mkdirs()
            context.assets.open(assetPath).use { input ->
                destination.outputStream().use { output -> input.copyTo(output) }
            }
            return
        }
        destination.mkdirs()
        children.forEach { child ->
            copyAssetTree(context, "$assetPath/$child", File(destination, child))
        }
    }

    private fun dexLoader(context: Context, directory: File, dexName: String): DexClassLoader {
        val dex = File(directory, dexName)
        check(dex.isFile) { "缺少原版资源：${dex.absolutePath}" }
        val optimized = File(context.codeCacheDir, "tnt_qfun_dex").apply { mkdirs() }
        return DexClassLoader(dex.absolutePath, optimized.absolutePath, null, hostLoader ?: javaClass.classLoader)
    }

    @Synchronized
    private fun ensureWinter(context: Context): Any? {
        winter?.let { return it }
        return runCatching {
            val directory = ensurePayload(context, "圣诞节快乐")
            val loader = dexLoader(context, directory, "winter.dex")
            val type = loader.loadClass("by.sss.xmas.Winter")
            val cfg = ConfigManager.getDefaultConfig()
            val instance = type.getConstructor(
                String::class.java, Integer.TYPE, java.lang.Boolean.TYPE, java.lang.Boolean.TYPE,
                java.lang.Boolean.TYPE, Integer.TYPE
            ).newInstance(
                directory.absolutePath,
                cfg.getIntOrDefault(CHRISTMAS_SIZE, 152).coerceIn(80, 240),
                cfg.getBooleanOrDefault(CHRISTMAS_LOOP, false),
                cfg.getBooleanOrDefault(CHRISTMAS_SOUND, false),
                cfg.getBooleanOrDefault(CHRISTMAS_SHAKE, true),
                cfg.getIntOrDefault(CHRISTMAS_SCENE, 0).coerceIn(0, 4)
            )
            winterDirectory = directory
            winterLoader = loader
            winter = instance
            instance
        }.onFailure { android.util.Log.e("TNT-QFun", "Original Winter engine load failed", it) }.getOrNull()
    }

    @Synchronized
    private fun ensureHoops(context: Context, activity: Activity): Any? {
        hoops?.let { return it }
        return runCatching {
            val directory = ensurePayload(context, "坤坤打篮球")
            val loader = dexLoader(context, directory, "court.dex")
            val type = loader.loadClass("by.sss.Hoops")
            val instance = type.getConstructor(Context::class.java, String::class.java)
                .newInstance(context.applicationContext, directory.absolutePath)
            val cfg = ConfigManager.getDefaultConfig()
            type.getMethod("configure", java.lang.Boolean.TYPE, Integer.TYPE, Integer.TYPE).invoke(
                instance,
                cfg.getBooleanOrDefault(BASKETBALL_SHAKE, false),
                cfg.getIntOrDefault(BASKETBALL_SOURCE, 0).coerceIn(0, 1),
                cfg.getIntOrDefault(BASKETBALL_SPEED, 100).coerceIn(20, 200)
            )
            val self = QAppUtils.getCurrentUin().ifBlank { "0" }
            val emptyRoster = Callable<Any> { newTeam(loader, self, emptyList()) }
            type.getMethod(
                "start", Context::class.java, Activity::class.java, String::class.java,
                Callable::class.java, Callable::class.java
            ).invoke(instance, context.applicationContext, activity, self, emptyRoster, emptyRoster)
            hoopsDirectory = directory
            hoopsLoader = loader
            hoops = instance
            instance
        }.onFailure { android.util.Log.e("TNT-QFun", "Original Hoops engine load failed", it) }.getOrNull()
    }

    private fun bindWinter(engine: Any, activity: Activity, group: String) {
        if (winterPeer == group && winterActivity.get() === activity) {
            runCatching { engine.javaClass.getMethod("change", String::class.java).invoke(engine, group) }
            return
        }
        val roster = Callable<Any> { winterRoster(group) }
        runCatching {
            engine.javaClass.getMethod("bind", Activity::class.java, String::class.java, Callable::class.java)
                .invoke(engine, activity, group, roster)
            engine.javaClass.getMethod("change", String::class.java).invoke(engine, group)
            winterPeer = group
            winterActivity = WeakReference(activity)
        }.onFailure { android.util.Log.e("TNT-QFun", "Original Winter bind failed", it) }
    }

    private fun winterRoster(group: String): LinkedHashSet<String> {
        val result = LinkedHashSet<String>()
        val rows = awaitGroupMembers(group)
        rows.forEach { if (it.uin.matches(Regex("[1-9][0-9]{4,11}"))) result.add(it.uin) }
        val self = QAppUtils.getCurrentUin()
        if (self.matches(Regex("[1-9][0-9]{4,11}"))) result.add(self)
        return result
    }

    private fun bindHoops(engine: Any, activity: Activity, group: String) {
        if (hoopsPeer == group && hoopsActivity.get() === activity) return
        val loader = hoopsLoader ?: return
        val self = QAppUtils.getCurrentUin().ifBlank { "0" }
        val members = Callable<Any> {
            val uins = awaitGroupMembers(group).map { it.uin }.toMutableList()
            if (ConfigManager.getDefaultConfig().getIntOrDefault(BASKETBALL_SOURCE, 0) == 1) {
                uins.addAll(TNTMarkedUsers.snapshotAvatarUins())
            }
            newTeam(loader, self, uins.distinct())
        }
        val friends = Callable<Any> {
            newTeam(loader, self, TNTMarkedUsers.snapshotAvatarUins())
        }
        val cfg = ConfigManager.getDefaultConfig()
        runCatching {
            engine.javaClass.getMethod("configure", java.lang.Boolean.TYPE, Integer.TYPE, Integer.TYPE).invoke(
                engine,
                cfg.getBooleanOrDefault(BASKETBALL_SHAKE, false),
                cfg.getIntOrDefault(BASKETBALL_SOURCE, 0).coerceIn(0, 1),
                cfg.getIntOrDefault(BASKETBALL_SPEED, 100).coerceIn(20, 200)
            )
            engine.javaClass.getMethod(
                "chat", Activity::class.java, Integer.TYPE, String::class.java, String::class.java,
                Callable::class.java, Callable::class.java
            ).invoke(engine, activity, ChatTypeConstants.GROUP, group, self, members, friends)
            hoopsPeer = group
            hoopsActivity = WeakReference(activity)
        }.onFailure { android.util.Log.e("TNT-QFun", "Original Hoops chat bind failed", it) }
    }

    private fun newTeam(loader: ClassLoader, self: String, members: List<String>): Any {
        val type = loader.loadClass("by.sss.Team")
        val team = type.getConstructor(String::class.java).newInstance(self)
        val add = type.getMethod("member", String::class.java)
        members.forEach { uin ->
            if (uin.matches(Regex("[1-9][0-9]{4,11}"))) runCatching { add.invoke(team, uin) }
        }
        return team
    }

    private fun awaitGroupMembers(group: String): List<TNTGroupMember> {
        if (TNTAutoPoke.currentGroup() != group) return emptyList()
        if (Looper.myLooper() == Looper.getMainLooper()) return TNTAutoPoke.cachedCurrentGroupMembers()
        val latch = CountDownLatch(1)
        var result = emptyList<TNTGroupMember>()
        TNTAutoPoke.fetchCurrentGroupMembers {
            result = it
            latch.countDown()
        }
        latch.await(12, TimeUnit.SECONDS)
        return result
    }

    private fun persistWinter(engine: Any) {
        runCatching {
            val cfg = ConfigManager.getDefaultConfig()
            val type = engine.javaClass
            cfg.edit()
                .putInt(CHRISTMAS_SCENE, type.getMethod("sceneIndex").invoke(engine) as Int)
                .putInt(CHRISTMAS_SIZE, type.getMethod("size").invoke(engine) as Int)
                .putBoolean(CHRISTMAS_LOOP, type.getMethod("loop").invoke(engine) as Boolean)
                .putBoolean(CHRISTMAS_SOUND, type.getMethod("sound").invoke(engine) as Boolean)
                .putBoolean(CHRISTMAS_SHAKE, type.getMethod("shakeEnabled").invoke(engine) as Boolean)
                .apply()
        }
    }

    private fun persistHoops(engine: Any) {
        runCatching {
            val type = engine.javaClass
            ConfigManager.getDefaultConfig().edit()
                .putBoolean(BASKETBALL_SHAKE, type.getMethod("enabled").invoke(engine) as Boolean)
                .putInt(BASKETBALL_SOURCE, type.getMethod("source").invoke(engine) as Int)
                .putInt(BASKETBALL_SPEED, type.getMethod("speed").invoke(engine) as Int)
                .apply()
        }
    }

    @Synchronized
    private fun closeWinter() {
        val instance = winter ?: return
        runCatching { instance.javaClass.getMethod("close").invoke(instance) }
        winter = null
        winterLoader = null
        winterDirectory = null
        winterPeer = ""
        winterActivity.clear()
    }

    @Synchronized
    private fun closeHoops() {
        val instance = hoops ?: return
        runCatching { instance.javaClass.getMethod("close").invoke(instance) }
        hoops = null
        hoopsLoader = null
        hoopsDirectory = null
        hoopsPeer = ""
        hoopsActivity.clear()
    }

    private fun toast(context: Context, message: String) {
        main.post { android.widget.Toast.makeText(context, message, android.widget.Toast.LENGTH_LONG).show() }
    }
}
