package moe.ono.hooks.item.developer

import android.content.Context
import android.widget.Toast
import com.tencent.qqnt.kernel.nativeinterface.FaceElement
import com.tencent.qqnt.kernel.nativeinterface.MsgElement
import moe.ono.bridge.ntapi.MsgServiceHelper
import moe.ono.config.CacheConfig
import moe.ono.util.AppRuntimeHelper
import moe.ono.util.Logger
import moe.ono.util.Session

/**
 * One send path for every TNT panel.
 *
 * QQ exposes `sendMsg` twice (kernel Contact and kernelpublic Contact) and reflection by
 * parameter count alone picks whichever overload happens to come first, which then throws
 * IllegalArgumentException at invoke time. Every overload is tried here with a Contact object
 * built from that overload's own parameter type.
 */
internal object TNTSendHelper {

    data class Peer(val chatType: Int, val peerUid: String, val guildId: String)

    /** Current chat, from the live session first and the last rendered message as fallback. */
    fun currentPeer(): Peer? {
        val uid = runCatching { Session.getCurrentPeerID() }.getOrNull()
        val type = runCatching { Session.getCurrentChatType() }.getOrDefault(-1)
        if (!uid.isNullOrBlank() && type >= 0) return Peer(type, uid, "")

        val record = runCatching { CacheConfig.getMsgRecord() }.getOrNull() ?: return null
        val recordUid = runCatching { record.peerUid }.getOrNull()
        val recordType = runCatching { record.chatType }.getOrDefault(-1)
        if (recordUid.isNullOrBlank() || recordType < 0) return null
        runCatching {
            Session.setCurrentPeerID(recordUid)
            Session.setCurrentChatType(recordType)
        }
        return Peer(recordType, recordUid, "")
    }

    fun peerLabel(peer: Peer?): String =
        if (peer == null) "未识别当前聊天" else "chatType=${peer.chatType} peer=${peer.peerUid.take(10)}…"

    fun send(elements: List<MsgElement>, context: Context? = null, quiet: Boolean = false): Boolean {
        if (elements.isEmpty()) return fail(context, quiet, "没有可发送的内容")

        val runtime = AppRuntimeHelper.getAppRuntime()
            ?: return fail(context, quiet, "QQ 还没启动完成")
        val service = runCatching { MsgServiceHelper.getKernelMsgServiceRaw(runtime) }.getOrNull()
            ?: return fail(context, quiet, "取不到 QQ 消息服务")
        val peer = currentPeer()
            ?: return fail(context, quiet, "请先进入一个聊天窗口再发送")

        val methods = (service.javaClass.methods.asList() +
            service.javaClass.interfaces.flatMap { it.methods.asList() })
            .distinctBy { it.name + "#" + it.parameterTypes.joinToString { type -> type.name } }

        val generateId = methods.firstOrNull {
            it.name == "generateMsgUniqueId" && it.parameterTypes.size == 2
        } ?: return fail(context, quiet, "当前 QQ 版本没有取到消息 ID 接口")

        val sendMethods = methods.filter { it.name == "sendMsg" && it.parameterTypes.size == 5 }
        if (sendMethods.isEmpty()) return fail(context, quiet, "当前 QQ 版本没有取到发送接口")

        var last: String = "未知错误"
        for (sendMethod in sendMethods) {
            val contactClass = runCatching { sendMethod.parameterTypes[1] }.getOrNull() ?: continue
            val contact = runCatching { buildContact(contactClass, peer) }.getOrNull() ?: continue
            val msgId = runCatching {
                generateId.invoke(service, peer.chatType, System.currentTimeMillis()) as? Long
            }.getOrNull() ?: continue
            val ok = runCatching {
                sendMethod.isAccessible = true
                sendMethod.invoke(service, msgId, contact, ArrayList(elements), HashMap<Int, Any>(), null)
                true
            }.onFailure {
                last = it.javaClass.simpleName + ": " + (it.message ?: "")
            }.getOrDefault(false)
            if (ok) return true
        }

        Logger.w("TNT send failed: $last (${peerLabel(peer)})")
        return fail(context, quiet, "发送失败（$last）")
    }

    private fun buildContact(cls: Class<*>, peer: Peer): Any {
        val ctor = runCatching {
            cls.getDeclaredConstructor(Int::class.javaPrimitiveType, String::class.java, String::class.java)
        }.getOrElse {
            cls.getDeclaredConstructor(Integer::class.java, String::class.java, String::class.java)
        }
        ctor.isAccessible = true
        return ctor.newInstance(peer.chatType, peer.peerUid, peer.guildId)
    }

    fun sendText(text: String, context: Context? = null, quiet: Boolean = false): Boolean {
        val element = runCatching { moe.ono.builder.MsgBuilder.nt_build_text(text) }.getOrNull()
            ?: return fail(context, quiet, "构造文本消息失败")
        return send(listOf(element), context, quiet)
    }

    /**
     * System face element. `faceIndex` is the server-side system face id (14 = /微笑);
     * the local id is only used when the server id is missing.
     */
    fun buildFace(faceType: Int, serverId: Int, localId: Int, desc: String): MsgElement? {
        val index = if (serverId > 0) serverId else localId
        if (index <= 0) return null

        runCatching {
            val cls = Class.forName("com.tencent.qqnt.msg.api.impl.MsgUtilApiImpl")
            val instance = cls.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
            val method = cls.declaredMethods.firstOrNull {
                it.name == "createFaceElement" && it.parameterTypes.size == 3
            } ?: return@runCatching
            method.isAccessible = true
            val built = method.invoke(instance, faceType, index, desc) as? MsgElement
            if (built?.faceElement != null) return built
        }

        return runCatching {
            val face = FaceElement().apply {
                setFaceType(faceType)
                setFaceIndex(index)
                setFaceText(desc)
            }
            MsgElement().apply {
                setElementType(6)
                setFaceElement(face)
            }
        }.getOrNull()
    }

    fun sendFace(faceType: Int, serverId: Int, localId: Int, desc: String, context: Context? = null): Boolean {
        val element = buildFace(faceType, serverId, localId, desc)
            ?: return fail(context, false, "这个表情没有可用 ID")
        return send(listOf(element), context)
    }

    private fun fail(context: Context?, quiet: Boolean, message: String): Boolean {
        Logger.w("TNT send: $message")
        if (!quiet && context != null) {
            runCatching { Toast.makeText(context, message, Toast.LENGTH_LONG).show() }
        }
        return false
    }
}
