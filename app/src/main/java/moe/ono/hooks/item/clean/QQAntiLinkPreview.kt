package moe.ono.hooks.item.clean

import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.Logger

/**
 * Stops the local rich-text renderer from attaching a link preview card.
 * It does not block the URL itself or interfere with browser navigation.
 */
@HookItem(
    path = "界面净化/屏蔽链接预览",
    description = "仅隐藏聊天文本下方的链接预览卡片，原始链接仍可点击和复制"
)
class QQAntiLinkPreview : BaseSwitchFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) {
        val targetClass = runCatching {
            classLoader.loadClass("com.tencent.mobileqq.aio.msg.TextMsgContent")
        }.getOrNull() ?: return

        val linkInfoClass = runCatching {
            classLoader.loadClass("com.tencent.qqnt.kernel.nativeinterface.LinkInfo")
        }.getOrNull() ?: run {
            Logger.w("TNT link preview hook skipped: QQ LinkInfo class not found")
            return
        }
        val candidates = targetClass.declaredMethods.filter { method ->
            method.returnType == Void.TYPE &&
                method.parameterTypes.size == 2 &&
                method.parameterTypes[1] == linkInfoClass
        }
        if (candidates.isEmpty()) {
            Logger.w("TNT link preview hook skipped: TextMsgContent.addPreview not found")
            return
        }

        candidates.forEach { method ->
            runCatching {
                method.isAccessible = true
                hookBefore(method) { param -> param.result = null }
            }.onFailure {
                Logger.w("TNT link preview hook skipped: " + it.javaClass.simpleName)
            }
        }
    }
}
