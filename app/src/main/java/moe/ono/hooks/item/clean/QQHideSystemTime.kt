package moe.ono.hooks.item.clean

import android.util.SparseArray
import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.Logger

/**
 * Removes only the standalone timeline separator components from the AIO component
 * provider. Message timestamps remain available through TNT's optional bubble overlay.
 */
@HookItem(
    path = "界面净化/隐藏系统时间分隔条",
    description = "隐藏聊天消息列表中居中显示的系统时间分隔条；可搭配「显示消息时间」使用"
)
class QQHideSystemTime : BaseSwitchFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) {
        val providerClass = runCatching {
            classLoader.loadClass("com.tencent.mobileqq.aio.msglist.holder.AIOItemComponentProvider\$mComponentList\$2")
        }.getOrNull() ?: return

        val invoke = providerClass.declaredMethods.firstOrNull {
            it.name == "invoke" &&
                it.parameterTypes.isEmpty() &&
                SparseArray::class.java.isAssignableFrom(it.returnType)
        } ?: run {
            Logger.w("TNT hide system time skipped: component provider method not found")
            return
        }

        runCatching {
            invoke.isAccessible = true
            hookAfter(invoke) { param ->
                val components = param.result as? SparseArray<*> ?: return@hookAfter
                for (index in components.size() - 1 downTo 0) {
                    val component = components.valueAt(index)
                    if (component?.javaClass?.name?.contains("AIOTimestampComponent") == true) {
                        components.remove(components.keyAt(index))
                    }
                }
            }
        }.onFailure {
            Logger.w("TNT hide system time hook skipped: " + it.javaClass.simpleName)
        }
    }
}
