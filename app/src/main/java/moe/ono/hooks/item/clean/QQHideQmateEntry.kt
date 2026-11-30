package moe.ono.hooks.item.clean

import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.Logger

/**
 * Independent TNT implementation of the QEdge-requested local Qmate entry cleanup.
 * It only suppresses the optional title-bar entry callback if the host exposes the
 * expected narrow method signature; no network, account, or entitlement behavior is touched.
 */
@HookItem(
    path = "界面净化/隐藏合养秋秋人入口",
    description = "隐藏好友单聊标题栏的合养秋秋人入口，仅影响本地显示"
)
class QQHideQmateEntry : BaseSwitchFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) {
        val target = runCatching {
            classLoader.loadClass("com.tencent.mobileqq.qmate.aio.QmateEntryIconManager")
        }.getOrNull() ?: run {
            Logger.w("TNT Qmate entry filter skipped: manager class not found")
            return
        }

        val methods = target.declaredMethods.filter {
            it.name == "showQmateIcon" &&
                it.returnType == Void.TYPE &&
                it.parameterTypes.size == 1 &&
                it.parameterTypes[0] == Boolean::class.javaPrimitiveType
        }
        if (methods.size != 1) {
            Logger.w("TNT Qmate entry filter skipped: showQmateIcon(boolean) not unique")
            return
        }

        runCatching {
            val method = methods.single()
            method.isAccessible = true
            hookBefore(method) { param -> param.result = null }
        }.onFailure {
            Logger.w("TNT Qmate entry filter skipped: " + it.javaClass.simpleName)
        }
    }
}
