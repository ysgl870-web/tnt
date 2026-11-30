package moe.ono.hooks.item.clean

import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.Logger

/**
 * Blocks only the optional full-screen AIO easter-egg/combination animation trigger.
 * Regular message rendering and emoji playback are not modified.
 */
@HookItem(
    path = "界面净化/屏蔽聊天动画特效",
    description = "屏蔽聊天界面中的关键词彩蛋和全屏组合动画；不影响普通消息发送"
)
class QQBlockAioEffects : BaseSwitchFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) {
        val target = runCatching {
            classLoader.loadClass("com.tencent.mobileqq.aio.animation.AIOAnimationContainer")
        }.getOrNull() ?: return

        val booleanType = Boolean::class.javaPrimitiveType
        val intType = Int::class.javaPrimitiveType
        val candidates = target.declaredMethods.filter { method ->
            method.returnType == booleanType &&
                method.parameterTypes.size == 3 &&
                method.parameterTypes[0] == intType &&
                method.parameterTypes[1] == intType &&
                method.parameterTypes[2].isArray
        }
        if (candidates.isEmpty()) {
            Logger.w("TNT AIO animation filter skipped: compatible trigger method not found")
            return
        }
        candidates.forEach { method ->
            runCatching {
                method.isAccessible = true
                hookBefore(method) { param -> param.result = true }
            }.onFailure {
                Logger.w("TNT AIO animation filter skipped: " + it.javaClass.simpleName)
            }
        }
    }
}
