package moe.ono.hooks.item.chat

import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.Logger

@HookItem(
    path = "聊天增强/禁用聊天页左滑",
    description = "禁用聊天页左滑呼出群应用或聊天关系抽屉；右滑关闭和上下滚动不受影响"
)
class QQDisableAioLeftSwipe : BaseSwitchFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) {
        val drawer = runCatching {
            classLoader.loadClass("com.tencent.aio.frame.drawer.DrawerFrameViewGroup")
        }.getOrElse {
            Logger.w("TNT left-swipe filter skipped: DrawerFrameViewGroup not found")
            return
        }
        val floatType = Float::class.javaPrimitiveType
        val booleanType = Boolean::class.javaPrimitiveType
        val candidates = drawer.declaredMethods.filter { method ->
            method.returnType == booleanType &&
                method.parameterTypes.size == 2 &&
                method.parameterTypes[0] == floatType &&
                method.parameterTypes[1] == String::class.java
        }
        if (candidates.isEmpty()) {
            Logger.w("TNT left-swipe filter skipped: boolean(float, String) predicate not found")
            return
        }
        candidates.forEach { method ->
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
        Logger.i("TNT left-swipe filter installed on ${candidates.size} method(s)")
    }
}
