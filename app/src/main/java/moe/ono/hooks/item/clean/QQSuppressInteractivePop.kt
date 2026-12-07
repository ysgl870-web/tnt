package moe.ono.hooks.item.clean

import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.Logger

/**
 * QFun-inspired animation cleanup. Matches a narrow Fragment/Function0 callback
 * signature and leaves normal chat messages and controls untouched.
 */
@HookItem(
    path = "界面净化/屏蔽交互弹出动画",
    description = "屏蔽聊天中少数互动彩蛋弹出动画，不影响普通消息与页面操作"
)
class QQSuppressInteractivePop : BaseSwitchFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) {
        val candidates = listOf(
            "com.tencent.mobileqq.springhb.interactive.ui.InteractivePopManager",
            "com.tencent.mobileqq.aio.animation.pag.PagEasterEggPopManager"
        ).flatMap { className ->
            val clazz = runCatching { classLoader.loadClass(className) }.getOrNull()
                ?: return@flatMap emptyList()
            clazz.declaredMethods.filter { method ->
                method.returnType == Void.TYPE &&
                    method.parameterTypes.size == 4 &&
                    method.parameterTypes[0].name == "androidx.fragment.app.Fragment" &&
                    method.parameterTypes[3].name == "kotlin.jvm.functions.Function0"
            }
        }

        if (candidates.isEmpty()) {
            Logger.w("TNT interactive pop filter skipped: no compatible callback found")
            return
        }

        candidates.distinct().forEach { method ->
            runCatching {
                method.isAccessible = true
                hookBefore(method) { param -> param.result = null }
            }.onFailure {
                Logger.w("TNT interactive pop filter skipped: " + it.javaClass.simpleName)
            }
        }
    }
}
