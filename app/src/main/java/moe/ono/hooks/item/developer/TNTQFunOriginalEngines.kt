package moe.ono.hooks.item.developer

import android.app.Activity
import android.content.Context
import android.os.Build
import dalvik.system.DexClassLoader
import moe.ono.config.ConfigManager
import moe.ono.util.QAppUtils
import moe.ono.util.Logger
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.lang.reflect.Constructor
import java.lang.reflect.Method
import java.util.LinkedHashSet
import java.util.concurrent.Callable

/**
 * Runtime bridge for the original QFun DEX engines shipped in 脚本.zip.
 * Reflection is deliberate: these engines are third-party DEX payloads and are
 * not part of TNT's compile-time classpath.
 */
internal object TNTQFunOriginalEngines {
    private const val WINTER_DIR = "#U5723#U8bde#U8282#U5feb#U4e50"
    private const val COURT_DIR = "#U5764#U5764#U6253#U7bee#U7403"
    private const val MEMBER_KEY = "tnt.marked_users.members"
    private var winterLoader: ClassLoader? = null
    private var courtLoader: ClassLoader? = null
    private var winter: Any? = null
    private var hoops: Any? = null
    private var winterPeer: String? = null
    private var courtPeer: String? = null
    private var courtStarted = false
    private var winterPath: File? = null
    private var courtPath: File? = null

    @Synchronized
    private fun prepare(context: Context) {
        if (winterPath?.isDirectory == true && courtPath?.isDirectory == true) return
        val root = File(context.filesDir, "tnt_qfun_original")
        if (!File(root, WINTER_DIR + "/winter.dex").isFile ||
            !File(root, COURT_DIR + "/court.dex").isFile) {
            copyAssetTree(context, "qfun", root)
        }
        winterPath = File(root, WINTER_DIR).takeIf { it.isDirectory }
        courtPath = File(root, COURT_DIR).takeIf { it.isDirectory }
    }

    private fun copyAssetTree(context: Context, assetPath: String, target: File) {
        val entries = runCatching { context.assets.list(assetPath).orEmpty() }.getOrDefault(emptyArray())
        if (entries.isEmpty()) {
            runCatching {
                target.parentFile?.mkdirs()
                context.assets.open(assetPath).use { input ->
                    FileOutputStream(target).use { output -> input.copyTo(output) }
                }
            }
            return
        }
        target.mkdirs()
        entries.forEach { name ->
            copyAssetTree(context, "$assetPath/$name", File(target, name))
        }
    }

    private fun dexLoader(context: Context, dex: File, optimized: String): ClassLoader {
        val opt = File(context.codeCacheDir, optimized).apply { mkdirs() }
        return DexClassLoader(dex.absolutePath, opt.absolutePath, null, context.classLoader)
    }

    private fun compatible(type: Class<*>, value: Any?): Boolean {
        if (value == null) return !type.isPrimitive
        if (type.isInstance(value)) return true
        return when (type) {
            java.lang.Integer.TYPE -> value is Int
            java.lang.Boolean.TYPE -> value is Boolean
            java.lang.Long.TYPE -> value is Long
            java.lang.Float.TYPE -> value is Float
            java.lang.Double.TYPE -> value is Double
            java.lang.Short.TYPE -> value is Short
            java.lang.Byte.TYPE -> value is Byte
            java.lang.Character.TYPE -> value is Char
            else -> false
        }
    }

    private fun invoke(target: Any, name: String, vararg args: Any?): Any? {
        val method = (target.javaClass.methods.asSequence() + target.javaClass.declaredMethods.asSequence())
            .firstOrNull { it.name == name && it.parameterTypes.size == args.size &&
                it.parameterTypes.indices.all { i -> compatible(it.parameterTypes[i], args[i]) } }
            ?: throw NoSuchMethodException("${target.javaClass.name}.$name/${args.size}")
        method.isAccessible = true
        return method.invoke(target, *args)
    }

    private fun staticInvoke(type: Class<*>, name: String, vararg args: Any?): Any? {
        val method = (type.methods.asSequence() + type.declaredMethods.asSequence())
            .firstOrNull { it.name == name && it.parameterTypes.size == args.size &&
                it.parameterTypes.indices.all { i -> compatible(it.parameterTypes[i], args[i]) } }
            ?: throw NoSuchMethodException("${type.name}.$name/${args.size}")
        method.isAccessible = true
        return method.invoke(null, *args)
    }

    private fun currentMembers(groupId: String? = null): LinkedHashSet<String> {
        val ids = LinkedHashSet<String>()
        // Reuse TNT's QQNT group-member explorer so the original engines receive
        // real UINs for the active group rather than only the small marked-user set.
        if (!groupId.isNullOrBlank()) runCatching {
            val panel = Class.forName("moe.ono.hooks.item.developer.TNTGroupMemberPanel")
            val instance = panel.getDeclaredField("INSTANCE").apply { isAccessible = true }.get(null)
            val fetch = panel.declaredMethods.firstOrNull { it.name == "fetch" && it.parameterTypes.size == 3 }
                ?: error("TNT member fetch entry missing")
            fetch.isAccessible = true
            val hostLoader = moe.ono.util.Initiator.getHostClassLoader() ?: Thread.currentThread().contextClassLoader
            val result = fetch.invoke(instance, hostLoader, groupId, 500)
            val rows = result.javaClass.methods.firstOrNull { it.name == "getRows" }?.invoke(result) as? Iterable<*>
                ?: emptyList<Any>()
            rows.forEach { row ->
                val id = row?.javaClass?.methods?.firstOrNull { it.name == "getUin" }?.invoke(row)?.toString().orEmpty()
                if (id.matches(Regex("[1-9][0-9]{4,14}"))) ids.add(id)
            }
        }.onFailure { Logger.w("TNT QFun group roster fallback: " + it.javaClass.simpleName) }

        val cfg = ConfigManager.getDefaultConfig()
        val raw = cfg.getStringOrDefault(MEMBER_KEY, "[]")
        runCatching {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                val row = array.optJSONObject(i) ?: continue
                val id = row.optString("uin").trim()
                if (id.matches(Regex("[1-9][0-9]{4,14}"))) ids.add(id)
            }
        }
        QAppUtils.getCurrentUin()?.trim()?.takeIf { it.matches(Regex("[1-9][0-9]{4,14}")) }?.let(ids::add)
        return ids
    }

    @Synchronized
    fun bindWinter(activity: Activity, peer: String): Boolean = runCatching {
        prepare(activity)
        val dir = winterPath ?: error("Winter assets missing")
        val loader = winterLoader ?: dexLoader(activity, File(dir, "winter.dex"), "tnt_qfun_winter").also { winterLoader = it }
        val type = loader.loadClass("by.sss.xmas.Winter")
        val cfg = ConfigManager.getDefaultConfig()
        val instance = winter ?: run {
            val args = arrayOf(dir.absolutePath,
                cfg.getIntOrDefault("tnt.qfun.christmas.size", 152).coerceIn(80, 240),
                cfg.getBooleanOrDefault("tnt.qfun.christmas.loop", false),
                cfg.getBooleanOrDefault("tnt.qfun.christmas.sound", false),
                cfg.getBooleanOrDefault("tnt.qfun.christmas.shake", true),
                cfg.getIntOrDefault("tnt.qfun.christmas.scene", 0).coerceIn(0, 4))
            val ctor = type.declaredConstructors.firstOrNull { c ->
                c.parameterTypes.size == 6 && c.parameterTypes[0] == String::class.java &&
                    c.parameterTypes[1] == Int::class.javaPrimitiveType &&
                    c.parameterTypes[2] == Boolean::class.javaPrimitiveType &&
                    c.parameterTypes[3] == Boolean::class.javaPrimitiveType &&
                    c.parameterTypes[4] == Boolean::class.javaPrimitiveType &&
                    c.parameterTypes[5] == Int::class.javaPrimitiveType
            } ?: error("Winter constructor signature changed")
            ctor.isAccessible = true
            ctor.newInstance(*args).also { winter = it }
        }
        invoke(instance, "change", peer)
        val roster = Callable {
            val allowed = LinkedHashSet<String>()
            val allowedMethod = type.methods.firstOrNull { it.name == "allowed" && it.parameterTypes.size == 1 }
            currentMembers(peer).forEach { id ->
                val ok = runCatching { allowedMethod?.invoke(null, id) as? Boolean ?: true }.getOrDefault(false)
                if (ok) allowed.add(id)
            }
            allowed
        }
        invoke(instance, "bind", activity, peer, roster)
        winterPeer = peer
        true
    }.onFailure { Logger.w("TNT original Winter bind failed: " + it.javaClass.simpleName) }.getOrDefault(false)

    @Synchronized
    fun openWinter(activity: Activity, peer: String): Boolean {
        return runCatching {
            if (!bindWinter(activity, peer)) false
            else {
                val instance = winter ?: error("Winter engine unavailable")
                invoke(instance, "open", activity, peer, Runnable { })
                true
            }
        }.onFailure { Logger.w("TNT original Winter open failed: " + it.javaClass.simpleName) }.getOrDefault(false)
    }

    @Synchronized
    fun bindBasketball(activity: Activity, peer: String, chatType: Int = 2): Boolean = runCatching {
        prepare(activity)
        val dir = courtPath ?: error("Hoops assets missing")
        val loader = courtLoader ?: dexLoader(activity, File(dir, "court.dex"), "tnt_qfun_court").also { courtLoader = it }
        val type = loader.loadClass("by.sss.Hoops")
        val cfg = ConfigManager.getDefaultConfig()
        val instance = hoops ?: run {
            val ctor = type.declaredConstructors.firstOrNull { it.parameterTypes.size == 2 &&
                Context::class.java.isAssignableFrom(it.parameterTypes[0]) &&
                it.parameterTypes[1] == String::class.java } ?: error("Hoops constructor signature changed")
            ctor.isAccessible = true
            ctor.newInstance(activity.applicationContext, dir.absolutePath).also { hoops = it }
        }
        val speed = cfg.getIntOrDefault("tnt.qfun.basketball.speed", 100).coerceIn(20, 200)
        val source = cfg.getIntOrDefault("tnt.qfun.basketball.source", 0).coerceIn(0, 1)
        val shake = cfg.getBooleanOrDefault("tnt.qfun.basketball.shake", false)
        invoke(instance, "configure", shake, source, speed)
        val teamClass = loader.loadClass("by.sss.Team")
        val myUin = QAppUtils.getCurrentUin().orEmpty()
        val roster = Callable {
            val ctor = teamClass.getDeclaredConstructor(String::class.java).apply { isAccessible = true }
            val team = ctor.newInstance(myUin)
            currentMembers(peer).forEach { id -> runCatching { invoke(team, "member", id) } }
            team
        }
        // The original script initializes the Hoops home/friend data source before
        // attaching the current conversation surface.
        if (!courtStarted) {
            invoke(instance, "start", activity.applicationContext, activity, myUin, roster, roster)
            courtStarted = true
        }
        invoke(instance, "chat", activity, chatType, peer, myUin, roster, roster)
        courtPeer = peer
        true
    }.onFailure { Logger.w("TNT original Hoops bind failed: " + it.javaClass.simpleName) }.getOrDefault(false)

    @Synchronized
    fun openBasketball(): Boolean {
        return runCatching {
            val instance = hoops ?: error("Hoops engine unavailable")
            invoke(instance, "open", Runnable { })
            true
        }.onFailure { Logger.w("TNT original Hoops open failed: " + it.javaClass.simpleName) }.getOrDefault(false)
    }

    @Synchronized
    fun leave(activity: Activity? = null) {
        runCatching { winter?.let { invoke(it, "leave") } }
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            runCatching { hoops?.let { invoke(it, "close") } }
            courtPeer = null
            courtStarted = false
        }
        winterPeer = null
    }

    @Synchronized
    fun close() {
        runCatching { winter?.let { invoke(it, "close") } }
        runCatching { hoops?.let { invoke(it, "close") } }
        winter = null
        hoops = null
        winterPeer = null
        courtPeer = null
        courtStarted = false
    }
}
