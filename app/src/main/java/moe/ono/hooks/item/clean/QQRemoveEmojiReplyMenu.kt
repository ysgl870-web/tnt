package moe.ono.hooks.item.clean

import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.Logger

/**
 * Removes the long-press emoji-reaction menu entry. It does not delete existing
 * reaction messages, modify chat content, or suppress unrelated message-tail controls.
 */
@HookItem(
    path = "界面净化/移除表情回应入口",
    description = "隐藏长按菜单中的表情回应入口；不会删除已经发送的回应消息或其他消息尾部控件"
)
class QQRemoveEmojiReplyMenu : BaseSwitchFunctionHookItem() {

    override fun entry(classLoader: ClassLoader) {
        hookMenuProvider(classLoader)
    }

    private fun hookMenuProvider(classLoader: ClassLoader) {
        val target = runCatching {
            classLoader.loadClass("com.tencent.qqnt.aio.api.impl.AIOEmoReplyMenuApiImpl")
        }.getOrNull() ?: return

        val methods = target.declaredMethods.filter { method ->
            method.parameterTypes.isNotEmpty() &&
                (method.name == "getEmoReplyMenuView" ||
                    method.name == "getSeparateEmoReplyMenuView")
        }
        methods.forEach { method ->
            runCatching {
                method.isAccessible = true
                hookBefore(method) { param -> param.result = null }
            }.onFailure {
                Logger.w("TNT emoji reaction menu hook skipped: " + it.javaClass.simpleName)
            }
        }
    }
}
