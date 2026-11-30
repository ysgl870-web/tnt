package moe.ono.hooks.item.chat

import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.Logger

/**
 * QEdge-derived input-area option. QQ represents the full-screen button state in a
 * dedicated UI-state object; only constructors whose first parameter is Boolean
 * are modified. Missing or changed host signatures are treated as unsupported.
 */
@HookItem(
    path = "聊天增强/输入框/强制显示全屏按钮",
    description = "强制显示聊天输入框的全屏编辑按钮；目标类或构造参数不匹配时自动跳过"
)
class QQForceFullScreenButton : BaseSwitchFunctionHookItem() {

    override fun entry(classLoader: ClassLoader) {
        val stateClassName =
            "com.tencent.mobileqq.aio.input.fullscreen.entry.FullScreenBtnUIState$UpdateFullScreenBtnStatus"
        val stateClass = runCatching { classLoader.loadClass(stateClassName) }
            .getOrElse {
                Logger.w("TNT full-screen button hook skipped: state class not found")
                return
            }

        val constructors = stateClass.declaredConstructors.filter { constructor ->
            constructor.parameterTypes.size >= 2 &&
                constructor.parameterTypes[0] == Boolean::class.javaPrimitiveType
        }
        if (constructors.isEmpty()) {
            Logger.w("TNT full-screen button hook skipped: no compatible state constructor")
            return
        }

        constructors.forEach { constructor ->
            runCatching {
                constructor.isAccessible = true
                hookBefore(constructor) { param ->
                    if (param.args.isNotEmpty()) {
                        // The host state constructor's first argument is isShowBtn.
                        param.args[0] = true
                    }
                }
            }.onFailure {
                Logger.w("TNT full-screen button constructor skipped: " + it.javaClass.simpleName)
            }
        }
    }
}
