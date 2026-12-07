package moe.ono.hooks.item.clean

import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.Logger

/**
 * QFun-inspired profile-page cleanup. The method is resolved only when present and
 * only its local card-rendering callback is suppressed.
 */
@HookItem(
    path = "界面净化/屏蔽好友资料卡DIY名片",
    description = "在本机隐藏好友资料卡中的自定义名片区域，不修改好友资料"
)
class QQHideFriendDiyCard : BaseSwitchFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) {
        val target = runCatching {
            classLoader.loadClass("com.tencent.mobileqq.profilecard.activity.FriendProfileCardActivity")
        }.getOrNull() ?: run {
            Logger.w("TNT DIY profile card filter skipped: target class not found")
            return
        }

        val method = target.declaredMethods.singleOrNull {
            it.name == "handleSwitchVasCard" &&
                it.returnType == Void.TYPE &&
                it.parameterTypes.isEmpty()
        } ?: run {
            Logger.w("TNT DIY profile card filter skipped: renderer method not unique")
            return
        }

        runCatching {
            method.isAccessible = true
            hookBefore(method) { param -> param.result = null }
        }.onFailure {
            Logger.w("TNT DIY profile card filter skipped: " + it.javaClass.simpleName)
        }
    }
}
