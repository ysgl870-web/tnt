package moe.ono.hooks.item.clean

import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.AppRuntimeHelper
import moe.ono.util.Logger

/**
 * QFun-inspired local QQ Show avatar filter. The current account's own avatar is
 * preserved; only other users' optional QQ Show avatar flag is hidden locally.
 */
@HookItem(
    path = "界面净化/隐藏好友QQ秀头像",
    description = "仅在本机隐藏好友资料中的 QQ 秀头像展示，保留自己的头像状态"
)
class QQHideFriendQQShow : BaseSwitchFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) {
        val target = runCatching {
            classLoader.loadClass("com.tencent.mobileqq.ai.avatar.api.impl.AIAvatarSwitchApiImpl")
        }.getOrNull() ?: run {
            Logger.w("TNT QQ Show filter skipped: target class not found")
            return
        }

        val method = target.declaredMethods.singleOrNull {
            it.name == "hasAvatarUrlOrInfo" &&
                it.returnType == Boolean::class.javaPrimitiveType &&
                it.parameterTypes.size == 1 &&
                it.parameterTypes[0] == Long::class.javaPrimitiveType
        } ?: run {
            Logger.w("TNT QQ Show filter skipped: target method not unique")
            return
        }

        runCatching {
            method.isAccessible = true
            hookAfter(method) { param ->
                val targetUin = (param.args.firstOrNull() as? Number)?.toLong() ?: return@hookAfter
                val currentUin = runCatching { AppRuntimeHelper.getLongAccountUin() }.getOrDefault(0L)
                if (currentUin >= 10000L && targetUin != currentUin) {
                    param.result = false
                }
            }
        }.onFailure {
            Logger.w("TNT QQ Show filter skipped: " + it.javaClass.simpleName)
        }
    }
}
