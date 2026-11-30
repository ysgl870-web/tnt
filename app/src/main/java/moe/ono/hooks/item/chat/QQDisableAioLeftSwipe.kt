package moe.ono.hooks.item.chat

import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.Logger

/**
 * Prevents only the leftward gesture that opens the chat side drawer.
 * Rightward drawer-close gestures and vertical message scrolling are untouched.
 */
@HookItem(
    path = "聊天增强/禁用聊天页左滑",
    description = "禁用聊天页左滑呼出群应用或聊天关系抽屉；右滑关闭和上下滚动不受影响"
)
class QQDisableAioLeftSwipe : BaseSwitchFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) {
        val drawer = runCatching {
            classLoader.loadClass("com.tencent.aio.frame.drawer.DrawerFrameViewGroup")
        }.getOrNull() ?: return
        val floatType = Float::class.javaPrimitiveType
        val candidates = drawer.declaredMethods.filter { method ->
            method.returnType == Boolean::class.javaPrimitiveType &&
                method.parameterTypes.size == 2 &&
                method.parameterTypes[0] == floatType &&
                method.parameterTypes[1] == String::class.java
        }
        if (candidates.size != 1) {
            Logger.w("TNT left-swipe filter skipped: expected one unique drawer method")
            return
        }
        val method = candidates.single()
        runCatching {
            method.isAccessible = true
            hookBefore(method) { param ->
                val deltaX = param.args.getOrNull(0) as? Float ?: return@hookBefore
                if (deltaX < 0f) param.result = false
            }
        }.onFailure {
            Logger.w("TNT left-swipe filter skipped: " + it.javaClass.simpleName)
        }
    }
}
