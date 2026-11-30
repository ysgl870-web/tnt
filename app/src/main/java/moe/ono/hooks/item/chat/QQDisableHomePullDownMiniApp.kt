package moe.ono.hooks.item.chat

import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.Logger

/**
 * Keeps the normal pull-to-refresh gesture but clamps the optional second-level
 * mini-app panel transition. QQ's own page refresh remains enabled.
 */
@HookItem(
    path = "聊天增强/禁用首页下拉小程序",
    description = "保留普通下拉刷新，阻止长距离下拉展开小程序面板（QQ 专属）"
)
class QQDisableHomePullDownMiniApp : BaseSwitchFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) {
        val header = runCatching {
            classLoader.loadClass("com.qqnt.widget.smartrefreshlayout.header.TwoLevelHeader")
        }.getOrNull()
        if (header != null) {
            val booleanType = Boolean::class.javaPrimitiveType
            val floatType = Float::class.javaPrimitiveType
            val intType = Int::class.javaPrimitiveType
            val method = header.declaredMethods.singleOrNull { candidate ->
                candidate.returnType == Void.TYPE &&
                    candidate.parameterTypes.size == 5 &&
                    candidate.parameterTypes[0] == booleanType &&
                    candidate.parameterTypes[1] == floatType &&
                    candidate.parameterTypes.drop(2).all { it == intType }
            }
            if (method != null) {
                runCatching {
                    method.isAccessible = true
                    hookBefore(method) { param ->
                        val percent = param.args.getOrNull(1) as? Float ?: return@hookBefore
                        if (percent > 1f) param.args[1] = 1f
                    }
                }.onFailure {
                    Logger.w("TNT home pull-down threshold hook skipped: " + it.javaClass.simpleName)
                }
            } else {
                Logger.w("TNT home pull-down hook skipped: refresh header method not found")
            }
        }

        val miniAppHost = runCatching {
            classLoader.loadClass("com.tencent.mobileqq.mini.entry.expDesktop.part.MiniAppExpDesktopPartHost")
        }.getOrNull() ?: return
        val floatType = Float::class.javaPrimitiveType
        val progressMethods = miniAppHost.declaredMethods.filter { method ->
            method.returnType == Void.TYPE &&
                method.parameterTypes.contentEquals(arrayOf(floatType))
        }
        val progressMethod = progressMethods.firstOrNull { it.name == "onHeaderShowProgress" }
            ?: progressMethods.singleOrNull()
            ?: return
        runCatching {
            progressMethod.isAccessible = true
            hookBefore(progressMethod) { param -> param.args[0] = 0f }
        }.onFailure {
            Logger.w("TNT mini-app pull-down hook skipped: " + it.javaClass.simpleName)
        }
    }
}
