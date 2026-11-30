package moe.ono.hooks.item.chat

import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.Logger

/**
 * QFun-derived display preference. QQ's own emoji resolver is left untouched
 * unless the two named integer-returning resolver methods exist.
 */
@HookItem(
    path = "聊天增强/表情显示/强制使用系统 Emoji",
    description = "优先使用系统 Emoji 字形显示常见表情；只拦截 QQ 的两个专用表情解析方法"
)
class QQForceSystemEmoji : BaseSwitchFunctionHookItem() {

    override fun entry(classLoader: ClassLoader) {
        val target = runCatching {
            classLoader.loadClass("com.tencent.mobileqq.text.EmotcationConstants")
        }.getOrElse {
            Logger.w("TNT system emoji hook skipped: resolver class not found")
            return
        }

        val methodNames = setOf("getSingleEmoji", "getDoubleEmoji")
        val methods = target.declaredMethods.filter { method ->
            method.name in methodNames &&
                method.returnType == Int::class.javaPrimitiveType
        }
        if (methods.isEmpty()) {
            Logger.w("TNT system emoji hook skipped: compatible resolver methods not found")
            return
        }

        methods.forEach { method ->
            runCatching {
                method.isAccessible = true
                hookBefore(method) { param ->
                    param.result = -1
                }
            }.onFailure {
                Logger.w("TNT system emoji resolver skipped: " + it.javaClass.simpleName)
            }
        }
    }
}
