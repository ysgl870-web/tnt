package moe.ono.hooks.item.group

import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.Logger
import java.lang.reflect.Field

/**
 * Hides only the local notification generated for an @all mention.
 * The underlying group message remains in chat history and is not modified.
 */
@HookItem(
    path = "群组工具/屏蔽@全体通知",
    description = "不弹出群聊 @全体 提醒；原消息仍正常显示在聊天记录中"
)
class QQAntiAtAllNotification : BaseSwitchFunctionHookItem() {

    override fun entry(classLoader: ClassLoader) {
        val facade = runCatching {
            classLoader.loadClass("com.tencent.qqnt.notification.NotificationFacade")
        }.getOrNull() ?: return
        val recentInfo = runCatching {
            classLoader.loadClass("com.tencent.qqnt.kernel.nativeinterface.RecentContactInfo")
        }.getOrNull() ?: return

        val targets = facade.declaredMethods.filter { method ->
            method.returnType == Void.TYPE &&
                method.parameterTypes.size == 4 &&
                method.parameterTypes[1] == recentInfo &&
                method.parameterTypes[3] == Boolean::class.javaPrimitiveType
        }
        if (targets.isEmpty()) {
            Logger.w("TNT @all notification filter skipped: host callback not found")
            return
        }

        targets.forEach { method ->
            runCatching {
                method.isAccessible = true
                hookBefore(method) { param ->
                    val info = param.args.getOrNull(1) ?: return@hookBefore
                    if (readAtType(info) == 1) {
                        param.result = null
                    }
                }
            }.onFailure {
                Logger.w("TNT @all notification filter skipped: " + it.javaClass.simpleName)
            }
        }
    }

    private fun readAtType(info: Any): Int? {
        val getter = info.javaClass.methods.firstOrNull {
            it.parameterTypes.isEmpty() && it.name.equals("getAtType", ignoreCase = true)
        }
        val fromGetter = runCatching { getter?.invoke(info) as? Int }.getOrNull()
        if (fromGetter != null) return fromGetter

        var current: Class<*>? = info.javaClass
        while (current != null) {
            val field: Field? = current.declaredFields.firstOrNull {
                it.name.equals("atType", ignoreCase = true) &&
                    (it.type == Int::class.javaPrimitiveType || it.type == Int::class.java)
            }
            if (field != null) {
                return runCatching {
                    field.isAccessible = true
                    field.get(info) as? Int
                }.getOrNull()
            }
            current = current.superclass
        }
        return null
    }
}
