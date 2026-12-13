package moe.ono.hooks.item.chat

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.View
import android.widget.Toast
import com.tencent.qqnt.kernel.nativeinterface.MsgRecord
import de.robv.android.xposed.XC_MethodHook
import moe.ono.R
import moe.ono.bridge.ntapi.MsgServiceHelper
import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.hooks.base.api.QQSendMsgListener
import moe.ono.hooks.dispatcher.OnMenuBuilder
import moe.ono.reflex.Reflex
import moe.ono.util.AppRuntimeHelper
import moe.ono.util.ContextUtils
import moe.ono.util.CustomMenu
import moe.ono.util.Logger
import moe.ono.util.Session
import moe.ono.util.SyncUtils

/**
 * TNT-native implementations of two Hicores-inspired helpers:
 * copy the XML payload of a selected merged-forward message, and promote
 * outgoing super-face elements to the large-face type.
 */
@HookItem(
    path = "抓取区/复制 XML 代码",
    description = "长按合并转发 / XML 消息，菜单里多一个「复制XML」，直接拿到原始 XML 内容。"
)
class TNTCopyXmlCode : BaseSwitchFunctionHookItem(), OnMenuBuilder {
    override fun entry(classLoader: ClassLoader) = Unit

    override val targetTypes = arrayOf(
        "com.tencent.mobileqq.aio.msglist.holder.component.multifoward.AIOMultifowardContentComponent"
    )

    override fun onGetMenu(aioMsgItem: Any, targetType: String, param: XC_MethodHook.MethodHookParam) {
        if (!isEnabled) return
        val menu = runCatching {
            CustomMenu.createItemIconNt(
                aioMsgItem,
                "复制XML",
                R.drawable.ic_baseline_checklist_24,
                View.generateViewId()
            ) { copyXml(aioMsgItem) }
        }.onFailure { Logger.w("TNT copy-xml menu unavailable: " + it.javaClass.simpleName) }.getOrNull() ?: return
        val existing = param.result as? List<*> ?: emptyList<Any>()
        param.result = listOf(menu) + existing
    }

    private fun copyXml(aioMsgItem: Any) {
        val context = ContextUtils.getCurrentActivity() ?: return
        runCatching {
            val msgId = Reflex.invokeVirtual(aioMsgItem, "getMsgId") as Long
            val runtime = AppRuntimeHelper.getAppRuntime() ?: return
            val service = MsgServiceHelper.getKernelMsgService(runtime) ?: return
            val ids = arrayListOf(msgId)
            service.getMsgsByMsgId(Session.getContact(), ids) { _, _, msgList: ArrayList<MsgRecord> ->
                SyncUtils.runOnUiThread {
                    val xml = msgList.firstOrNull()
                        ?.elements?.firstOrNull { it.multiForwardMsgElement != null }
                        ?.multiForwardMsgElement?.xmlContent
                    if (xml.isNullOrBlank()) {
                        Toast.makeText(context, "这条消息里没有 XML 内容", Toast.LENGTH_SHORT).show()
                    } else {
                        copy(context, xml)
                    }
                }
            }
        }.onFailure {
            Toast.makeText(context, "读取 XML 失败：" + (it.message ?: it.javaClass.simpleName), Toast.LENGTH_SHORT).show()
        }
    }

    private fun copy(context: Context, value: String) {
        runCatching {
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText("xml", value))
            Toast.makeText(context, "已复制 XML（${value.length} 字）", Toast.LENGTH_SHORT).show()
        }
    }
}

@HookItem(
    path = "抓取区/中表情转大表情",
    description = "发送动态表情时把超级表情（faceType 2）改为大表情（faceType 3）。移植自黑壳模块。"
)
class TNTMiddleFaceToBigFace : BaseSwitchFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) {
        QQSendMsgListener.listeners.add { _, elements ->
            if (!isEnabled) return@add
            runCatching {
                elements.forEach { element ->
                    val face = element.faceElement ?: return@forEach
                    if (face.faceType == 2) face.faceType = 3
                }
            }.onFailure { Logger.w("TNT face type rewrite skipped: " + it.javaClass.simpleName) }
        }
    }
}
