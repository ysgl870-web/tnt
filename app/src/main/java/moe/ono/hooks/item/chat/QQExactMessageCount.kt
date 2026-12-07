package moe.ono.hooks.item.chat

import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.Logger

/**
 * QFun-inspired local unread badge display. This only changes the text shown by QQ;
 * it does not read or modify message history.
 */
@HookItem(
    path = "聊天增强/显示完整未读消息数",
    description = "将消息角标的 99+ 显示为实际未读数；只修改本地界面"
)
class QQExactMessageCount : BaseSwitchFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) {
        val badgeClass = runCatching {
            classLoader.loadClass("com.tencent.mobileqq.quibadge.QUIBadge")
        }.getOrNull() ?: run {
            Logger.w("TNT exact unread count skipped: QUIBadge class not found")
            return
        }

        val updateMethod = badgeClass.declaredMethods.singleOrNull {
            it.name == "updateNum" &&
                it.returnType == Void.TYPE &&
                it.parameterTypes.size == 1 &&
                it.parameterTypes[0] == Int::class.javaPrimitiveType
        } ?: run {
            Logger.w("TNT exact unread count skipped: updateNum(int) is not unique")
            return
        }
        val textField = badgeClass.declaredFields.firstOrNull {
            it.name == "mText" && it.type == String::class.java
        } ?: run {
            Logger.w("TNT exact unread count skipped: mText field not found")
            return
        }

        runCatching {
            updateMethod.isAccessible = true
            textField.isAccessible = true
            hookAfter(updateMethod) { param ->
                val count = (param.args.firstOrNull() as? Number)?.toInt() ?: return@hookAfter
                runCatching { textField.set(param.thisObject, count.toString()) }
                    .onFailure { Logger.w("TNT exact unread count update skipped: " + it.javaClass.simpleName) }
            }
        }.onFailure {
            Logger.w("TNT exact unread count hook skipped: " + it.javaClass.simpleName)
        }
    }
}
