package moe.ono.hooks.item.developer

import android.app.AlertDialog
import android.content.Context
import android.widget.Toast
import dalvik.system.DexClassLoader
import moe.ono.config.ConfigManager
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.HostInfo
import java.io.File

@HookItem(
    path = "抓取区/触摸反馈强化",
    description = "移植原脚本的触摸反馈控制：威力、范围、深度模式、长按持续与一键恢复。"
)
class TNTTouchFeedbackFeature : BaseClickableFunctionHookItem() {
    override fun alwaysRun(): Boolean = true

    override fun entry(classLoader: ClassLoader) {
        TNTTouchFeedbackRuntime.install(classLoader)
    }

    override fun onClick(context: Context) {
        TNTTouchFeedbackSettings.show(context)
    }
}

private object TNTTouchFeedbackRuntime {
    private const val POWER = "tnt.qfun.touch.power"
    private const val RANGE = "tnt.qfun.touch.range"
    private const val DEEP = "tnt.qfun.touch.deep"
    private const val CONTINUOUS = "tnt.qfun.touch.continuous"

    @Volatile private var helper: Class<*>? = null

    @Synchronized
    fun install(hostLoader: ClassLoader) {
        if (helper != null) return
        runCatching {
            val app = HostInfo.getApplication()
            val directory = File(app.filesDir, "tnt_qfun_original/QQ触摸反馈强化游戏版")
            if (!File(directory, "crack.dex").isFile || !File(directory, "boom.mp3").isFile) {
                copyAssetTree(app, "qfun/QQ触摸反馈强化游戏版", directory)
            }
            check(File(directory, "crack.dex").isFile) { "缺少 crack.dex" }
            val optimized = File(app.codeCacheDir, "tnt_qfun_touch_dex").apply { mkdirs() }
            val loader = DexClassLoader(File(directory, "crack.dex").absolutePath, optimized.absolutePath, null, hostLoader)
            val type = loader.loadClass("com.awa.touchcrack.CrackHelper")
            type.getMethod("initCrashLog", Context::class.java).invoke(null, app)
            helper = type
            applySaved()
        }.onFailure {
            android.util.Log.e("TNT-QFun-Touch", "Touch feedback engine initialization failed", it)
        }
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
        children.forEach { child -> copyAssetTree(context, "$assetPath/$child", File(destination, child)) }
    }

    fun applySaved() {
        val cfg = ConfigManager.getDefaultConfig()
        setPower(cfg.getStringOrDefault(POWER, "1"))
        setRange(cfg.getStringOrDefault(RANGE, "1"))
        setDeep(cfg.getBooleanOrDefault(DEEP, false))
        setContinuous(cfg.getBooleanOrDefault(CONTINUOUS, false))
    }

    fun setPower(value: String): Boolean = invoke("setPowerFromString", value)
    fun setRange(value: String): Boolean = invoke("setRangeFromString", value)
    fun setDeep(value: Boolean): Boolean = invoke("setDeepMode", value)
    fun setContinuous(value: Boolean): Boolean = invoke("setContinuous", value)
    fun revive(): Boolean = invoke("reviveAll")

    private fun invoke(name: String, vararg args: Any): Boolean = runCatching {
        val type = helper ?: return false
        val method = type.methods.firstOrNull {
            it.name == name && it.parameterTypes.size == args.size
        } ?: return false
        method.invoke(null, *args)
        true
    }.getOrDefault(false)
}

internal object TNTTouchFeedbackSettings {
    private const val POWER = "tnt.qfun.touch.power"
    private const val RANGE = "tnt.qfun.touch.range"
    private const val DEEP = "tnt.qfun.touch.deep"
    private const val CONTINUOUS = "tnt.qfun.touch.continuous"

    private val powerLabels = arrayOf("0.1 倍", "0.5 倍", "1 倍", "2 倍", "5 倍", "超级模式")
    private val powerValues = arrayOf("0.1", "0.5", "1", "2", "5", "kill")
    private val rangeLabels = arrayOf("0.5 倍", "1 倍", "2 倍", "3 倍", "5 倍", "10 倍", "单个控件")
    private val rangeValues = arrayOf("0.5", "1", "2", "3", "5", "10", "single")

    fun show(context: Context) {
        val cfg = ConfigManager.getDefaultConfig()
        val labels = arrayOf(
            "触摸威力 · 当前 ${powerTitle(cfg.getStringOrDefault(POWER, "1"))}",
            "触摸范围 · 当前 ${rangeTitle(cfg.getStringOrDefault(RANGE, "1"))}",
            "深度反馈模式 · ${if (cfg.getBooleanOrDefault(DEEP, false)) "开启" else "关闭"}",
            "长按持续反馈 · ${if (cfg.getBooleanOrDefault(CONTINUOUS, false)) "开启" else "关闭"}",
            "一键恢复已隐藏控件"
        )
        AlertDialog.Builder(context)
            .setTitle("TNT · 触摸反馈控制")
            .setItems(labels) { _, which ->
                when (which) {
                    0 -> choose(context, "选择触摸威力", powerLabels, powerValues,
                        cfg.getStringOrDefault(POWER, "1")) { value ->
                        cfg.edit().putString(POWER, value).apply()
                        val ok = TNTTouchFeedbackRuntime.setPower(value)
                        toast(context, if (ok) "威力已应用" else "引擎未就绪，无法应用威力")
                    }
                    1 -> choose(context, "选择作用范围", rangeLabels, rangeValues,
                        cfg.getStringOrDefault(RANGE, "1")) { value ->
                        cfg.edit().putString(RANGE, value).apply()
                        val ok = TNTTouchFeedbackRuntime.setRange(value)
                        toast(context, if (ok) "范围已应用" else "引擎未就绪，无法应用范围")
                    }
                    2 -> {
                        val next = !cfg.getBooleanOrDefault(DEEP, false)
                        cfg.edit().putBoolean(DEEP, next).apply()
                        toast(context, if (TNTTouchFeedbackRuntime.setDeep(next)) "深度模式已" + if (next) "开启" else "关闭" else "引擎未就绪")
                        show(context)
                    }
                    3 -> {
                        val next = !cfg.getBooleanOrDefault(CONTINUOUS, false)
                        cfg.edit().putBoolean(CONTINUOUS, next).apply()
                        toast(context, if (TNTTouchFeedbackRuntime.setContinuous(next)) "长按持续反馈已" + if (next) "开启" else "关闭" else "引擎未就绪")
                        show(context)
                    }
                    4 -> toast(context, if (TNTTouchFeedbackRuntime.revive()) "已执行一键恢复" else "引擎未就绪，恢复失败")
                }
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun choose(
        context: Context,
        title: String,
        labels: Array<String>,
        values: Array<String>,
        current: String,
        apply: (String) -> Unit
    ) {
        val selected = values.indexOf(current).coerceAtLeast(0)
        AlertDialog.Builder(context).setTitle(title)
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                values.getOrNull(which)?.let(apply)
                dialog.dismiss()
                show(context)
            }
            .setNegativeButton("返回", null)
            .show()
    }

    private fun powerTitle(value: String) = powerLabels.getOrNull(powerValues.indexOf(value)) ?: powerLabels[2]
    private fun rangeTitle(value: String) = rangeLabels.getOrNull(rangeValues.indexOf(value)) ?: rangeLabels[1]

    private fun toast(context: Context, message: String) {
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }
}
