package moe.ono.hooks.item.chat

import android.app.AlertDialog
import android.content.Context
import android.widget.Toast
import moe.ono.config.ConfigManager
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.Logger

private const val VOICE_SPEED_KEY = "tnt_chat_voice_speed_percent"

@HookItem(
    path = "聊天增强/语音消息倍速",
    description = "将 QQ 语音播放器速度调整为下方参数；默认 1.5 倍，重启 QQ 后生效"
)
class QQVoiceSpeed : BaseSwitchFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) {
        val playerClasses = listOf(
            "com.tencent.mobileqq.qqaudio.audioplayer.SilkPlayer",
            "com.tencent.mobileqq.qqaudio.audioplayer.AmrPlayer"
        )
        playerClasses.forEach { className ->
            val hostClass = runCatching { classLoader.loadClass(className) }.getOrNull()
                ?: return@forEach
            val method = generateSequence(hostClass as Class<*>?) { it.superclass }
                .flatMap { it.declaredMethods.asSequence() }
                .firstOrNull {
                    it.name == "setPlaySpeed" &&
                        it.parameterTypes.size == 1 &&
                        it.parameterTypes[0] == Float::class.javaPrimitiveType
                } ?: run {
                    Logger.w("TNT voice speed hook skipped " + className + ": setPlaySpeed(float) not found")
                    return@forEach
                }
            runCatching {
                method.isAccessible = true
                hookBefore(method) { param ->
                    val percent = ConfigManager.getDefaultConfig()
                        .getIntOrDefault(VOICE_SPEED_KEY, 150)
                        .coerceIn(100, 300)
                    param.args[0] = percent / 100f
                }
            }.onFailure {
                Logger.w("TNT voice speed hook skipped " + className + ": " + it.javaClass.simpleName)
            }
        }
    }
}

@HookItem(
    path = "聊天增强/语音倍速参数",
    description = "选择语音播放倍率（1.0x - 3.0x）；需开启「语音消息倍速」"
)
class QQVoiceSpeedSetting : BaseClickableFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) = Unit

    override fun onClick(context: Context) {
        val choices = intArrayOf(100, 125, 150, 175, 200, 250, 300)
        val labels = choices.map { (it / 100f).toString() + "x" }.toTypedArray()
        val config = ConfigManager.getDefaultConfig()
        val current = config.getIntOrDefault(VOICE_SPEED_KEY, 150).coerceIn(100, 300)
        val selected = choices.indexOf(current).takeIf { it >= 0 } ?: choices.indexOf(150)

        AlertDialog.Builder(context)
            .setTitle("语音播放倍率")
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                config.edit().putInt(VOICE_SPEED_KEY, choices[which]).apply()
                Toast.makeText(context, "已保存 " + labels[which] + "，重启 QQ 后生效", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
