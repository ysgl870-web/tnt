package moe.ono.hooks.item.chat

import android.view.View
import android.widget.Toast
import com.tencent.qqnt.kernel.nativeinterface.MsgRecord
import de.robv.android.xposed.XC_MethodHook
import moe.ono.R
import moe.ono.bridge.ntapi.MsgServiceHelper
import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.hooks.dispatcher.OnMenuBuilder
import moe.ono.reflex.MethodUtils
import moe.ono.util.AppRuntimeHelper
import moe.ono.util.ContextUtils
import moe.ono.util.CustomMenu
import moe.ono.util.Logger
import java.lang.reflect.Method
import java.util.ArrayList

/**
 * User-triggered message repeat. Uses the already-loaded MsgRecord in the current
 * message menu and reuses QQ's own kernel send API; it performs no background sending.
 */
@HookItem(
    path = "聊天增强/消息复读",
    description = "长按消息选择「复读」；只对当前明确选中的消息执行，不会自动群发"
)
class QQMessageRepeat : BaseSwitchFunctionHookItem(), OnMenuBuilder {

    override fun entry(classLoader: ClassLoader) = Unit

    override fun onGetMenu(
        aioMsgItem: Any,
        targetType: String,
        param: XC_MethodHook.MethodHookParam
    ) {
        if (!isEnabled) return
        val menuItem = runCatching {
            CustomMenu.createItemIconNt(
                aioMsgItem,
                "复读",
                R.drawable.ic_twotone_message_24,
                View.generateViewId()
            ) {
                repeatSelected(aioMsgItem)
            }
        }.onFailure {
            Logger.w("TNT message repeat menu unavailable: " + it.javaClass.simpleName)
        }.getOrNull() ?: return

        val existing = param.result as? List<*> ?: emptyList<Any>()
        param.result = listOf(menuItem) + existing
    }

    private fun repeatSelected(aioMsgItem: Any) {
        val context = ContextUtils.getCurrentActivity() ?: return
        try {
            val record = MethodUtils.create(aioMsgItem.javaClass)
                .methodName("getMsgRecord")
                .callFirst(aioMsgItem) as? MsgRecord
                ?: run {
                    Toast.makeText(context, "无法读取这条消息", Toast.LENGTH_SHORT).show()
                    return
                }

            val elements = record.elements
            if (elements.isNullOrEmpty()) {
                Toast.makeText(context, "这条消息没有可复读的内容", Toast.LENGTH_SHORT).show()
                return
            }

            val runtime = AppRuntimeHelper.getAppRuntime()
            if (runtime == null) {
                Toast.makeText(context, "QQ 消息服务尚未就绪", Toast.LENGTH_SHORT).show()
                return
            }
            val service = MsgServiceHelper.getKernelMsgServiceRaw(runtime)
                ?: run {
                    Toast.makeText(context, "无法取得 QQ 消息服务", Toast.LENGTH_SHORT).show()
                    return
                }

            val serviceClass = service.javaClass
            val methods = (serviceClass.methods.asList() +
                serviceClass.interfaces.flatMap { it.methods.asList() })
                .distinctBy { it.name + "#" + it.parameterTypes.joinToString { type -> type.name } }

            val generateId = methods.firstOrNull {
                it.name == "generateMsgUniqueId" && it.parameterTypes.size == 2
            } ?: throw NoSuchMethodException("generateMsgUniqueId")
            val msgId = generateId.invoke(service, record.chatType, System.currentTimeMillis())
                ?: throw IllegalStateException("QQ did not return a new message id")

            val contactClass = runCatching {
                serviceClass.classLoader?.loadClass("com.tencent.qqnt.kernelpublic.nativeinterface.Contact")
            }.getOrNull() ?: Class.forName("com.tencent.qqnt.kernelpublic.nativeinterface.Contact")
            val contactCtor = contactClass.getDeclaredConstructor(
                Int::class.javaPrimitiveType,
                String::class.java,
                String::class.java
            ).apply { isAccessible = true }
            val contact = contactCtor.newInstance(record.chatType, record.peerUid, record.guildId)

            val sendMethod: Method = methods.firstOrNull {
                it.name == "sendMsg" && it.parameterTypes.size == 5
            } ?: throw NoSuchMethodException("sendMsg")
            sendMethod.isAccessible = true
            sendMethod.invoke(
                service,
                msgId,
                contact,
                ArrayList(elements),
                record.msgAttrs,
                null
            )
            Toast.makeText(context, "已向 QQ 提交复读请求", Toast.LENGTH_SHORT).show()
        } catch (error: Throwable) {
            Logger.w("TNT message repeat failed: " + error.javaClass.simpleName)
            Toast.makeText(context, "复读失败，请检查 QQ 版本兼容性", Toast.LENGTH_SHORT).show()
        }
    }
}
