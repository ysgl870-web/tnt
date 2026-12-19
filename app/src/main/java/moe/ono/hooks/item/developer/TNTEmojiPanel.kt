package moe.ono.hooks.item.developer

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import moe.ono.config.ConfigManager
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import org.json.JSONArray
import org.json.JSONObject

/**
 * Emoji panel.
 *
 * Face ids come from QQ 9.3.95 itself: the runtime resolver (QQSysFaceUtil) is preferred, and the
 * decrypted `assets/face_config.json` shipped in the APK is bundled as a fallback so the panel
 * still lists ids when a future QQ build renames those helper methods.
 *
 * Sending reuses QQ's own kernel: MsgUtilApiImpl.createFaceElement builds the element, and the
 * message is submitted through IKernelMsgService.sendMsg exactly like a normal send.
 */
@HookItem(
    path = "抓取区/表情面板",
    description = "表情面板：按 QQ 表情 ID 列出全部系统表情，点击直接发送到当前聊天；悬浮窗和设置里都能打开。"
)
class TNTEmojiPanelEntry : BaseClickableFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) = Unit
    override fun onClick(context: Context) = TNTEmojiPanel.show(context)
}

object TNTEmojiPanel {
    private const val ASSET = "face_config.json"
    private const val KEY_FACE_SIZE = "tnt.emoji.face_type"
    private const val FACE_SMALL = 1
    private const val FACE_LARGE = 4

    private fun selectedFaceType(): Int = runCatching {
        ConfigManager.getDefaultConfig().getIntOrDefault(KEY_FACE_SIZE, FACE_SMALL)
    }.getOrDefault(FACE_SMALL).let { if (it == FACE_LARGE) FACE_LARGE else FACE_SMALL }

    private data class Emoji(
        val localId: Int,
        val serverId: Int,
        val name: String,
        val emCode: String,
        val drawable: Drawable?
    )

    private fun emojiList(context: Context): List<Emoji> {
        val runtime = runtimeList()
        if (runtime.isNotEmpty()) return runtime
        return assetList(context)
    }

    private fun runtimeList(): List<Emoji> = runCatching {
        val cls = moe.ono.util.Initiator.loadClass("com.tencent.mobileqq.emoticon.QQSysFaceUtil")
        val ids = cls.getMethod("getFullFaceCodeList").invoke(null) as? List<*> ?: return emptyList()
        ids.mapNotNull { raw ->
            val localId = (raw as? Number)?.toInt() ?: return@mapNotNull null
            Emoji(
                localId = localId,
                serverId = runCatching {
                    cls.getMethod("convertToServer", Int::class.javaPrimitiveType).invoke(null, localId) as Int
                }.getOrDefault(localId),
                name = runCatching {
                    cls.getMethod("getFaceDescription", Int::class.javaPrimitiveType).invoke(null, localId) as? String
                }.getOrNull().orEmpty(),
                emCode = runCatching {
                    cls.getMethod("getEMCode", Int::class.javaPrimitiveType).invoke(null, localId) as? String
                }.getOrNull().orEmpty(),
                drawable = runCatching {
                    cls.getMethod("getFaceDrawable", Int::class.javaPrimitiveType).invoke(null, localId) as? Drawable
                }.getOrNull()
            )
        }
    }.getOrDefault(emptyList())

    private fun readFaceConfig(context: Context): String? {
        runCatching {
            context.createPackageContext("com.tencent.mobileqq", Context.CONTEXT_IGNORE_SECURITY)
                .assets.open(ASSET).bufferedReader().use { it.readText() }
        }.getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }

        runCatching {
            context.assets.open(ASSET).bufferedReader().use { it.readText() }
        }.getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }

        // The archive's metadata is bundled as gzip/base64 text to keep the source payload compact.
        return runCatching {
            val encoded = context.assets.open("face_config.json.gz.b64")
                .bufferedReader().use { it.readText() }
            val compressed = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
            java.util.zip.GZIPInputStream(java.io.ByteArrayInputStream(compressed))
                .bufferedReader().use { it.readText() }
        }.getOrNull()
    }

    private fun assetList(context: Context): List<Emoji> {
        val json = readFaceConfig(context) ?: return emptyList()
        return runCatching {
            val array = JSONObject(json).optJSONArray("sysface") ?: JSONArray()
            (0 until array.length()).mapNotNull { index ->
                val row = array.optJSONObject(index) ?: return@mapNotNull null
                val serverId = row.optString("QSid").toIntOrNull() ?: return@mapNotNull null
                val localId = row.optString("AQLid").toIntOrNull() ?: serverId
                Emoji(localId, serverId, row.optString("QDes").removePrefix("/"), row.optString("EMCode"), null)
            }
        }.getOrDefault(emptyList())
    }

    fun show(context: Context) {
        val list = emojiList(context)
        if (list.isEmpty()) {
            Toast.makeText(context, "没有读到表情表，当前 QQ 版本可能改了表情接口", Toast.LENGTH_LONG).show()
            return
        }
        val density = context.resources.displayMetrics.density
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(14, 8, 14, 8)
        }
        root.addView(TextView(context).apply {
            text = "发送规格"
            textSize = 12f
            setTextColor(TNTColors.textPrimary)
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(4, dp(context, 4), 4, dp(context, 2))
        })
        val faceSize = RadioGroup(context).apply {
            orientation = RadioGroup.HORIZONTAL
            setPadding(dp(context, 4), dp(context, 2), dp(context, 4), dp(context, 6))
            val small = RadioButton(context).apply {
                id = FACE_SMALL
                text = "小型表情"
                textSize = 13f
                setTextColor(TNTColors.textPrimary)
            }
            val large = RadioButton(context).apply {
                id = FACE_LARGE
                text = "大型表情"
                textSize = 13f
                setTextColor(TNTColors.textPrimary)
            }
            addView(small, RadioGroup.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(large, RadioGroup.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            check(selectedFaceType())
            setOnCheckedChangeListener { _, checkedId ->
                ConfigManager.getDefaultConfig().edit()
                    .putInt(KEY_FACE_SIZE, if (checkedId == FACE_LARGE) FACE_LARGE else FACE_SMALL)
                    .apply()
            }
        }
        root.addView(faceSize)
        root.addView(TextView(context).apply {
            text = "共 ${list.size} 个系统表情 · 点一下按所选规格发送，长按复制 ID。大型表情使用 QQ 的扩展表情类型，是否支持取决于当前 QQ 版本。"
            textSize = 11.5f
            setTextColor(TNTColors.textSecondary)
            setPadding(4, 0, 4, dp(context, 8))
        })
        val peer = TNTSendHelper.currentPeer()
        root.addView(TextView(context).apply {
            text = if (peer == null) "⚠ 没识别到当前聊天，先打开一个聊天窗口再点表情"
            else "发送到：${peer.peerUid.take(16)}（chatType=${peer.chatType}）"
            textSize = 10.5f
            setTextColor(if (peer == null) TNTColors.accentWarm else TNTColors.textMuted)
            setPadding(4, 0, 4, 8)
        })

        var row: LinearLayout? = null
        list.forEachIndexed { index, emoji ->
            if (index % 6 == 0) {
                val newRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                root.addView(newRow, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ))
                row = newRow
            }
            row?.addView(buildCell(context, emoji, density), LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(2, 2, 2, 2) })
        }

        val scroll = ScrollView(context).apply { addView(root) }
        AlertDialog.Builder(context)
            .setTitle("TNT 表情面板")
            .setView(scroll)
            .setPositiveButton("复制表情 ID 表") { _, _ ->
                copy(context, "TNT emoji ids", list.joinToString("\n") {
                    "${it.name}\tlocal=${it.localId}\tserver=${it.serverId}\tem=${it.emCode}"
                })
            }
            .setNeutralButton("Unicode 表情") { _, _ -> showUnicode(context) }
            .setNegativeButton("关闭", null)
            .showTNTStarfield(context)
    }

    /** QQ's Unicode emoji table (165 entries in face_config.json) - sent as plain text. */
    private fun unicodeList(context: Context): List<Pair<String, String>> = runCatching {
        val json = readFaceConfig(context) ?: return emptyList()
        val array = JSONObject(json).optJSONArray("emoji") ?: JSONArray()
        (0 until array.length()).mapNotNull { index ->
            val row = array.optJSONObject(index) ?: return@mapNotNull null
            val char = row.optString("QSid")
            if (char.isBlank()) return@mapNotNull null
            char to row.optString("QDes").removePrefix("/")
        }
    }.getOrDefault(emptyList())

    private fun showUnicode(context: Context) {
        val list = unicodeList(context)
        if (list.isEmpty()) {
            Toast.makeText(context, "没有读到 Unicode 表情表", Toast.LENGTH_SHORT).show()
            return
        }
        val density = context.resources.displayMetrics.density
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(14, 8, 14, 8)
        }
        var row: LinearLayout? = null
        list.forEachIndexed { index, pair ->
            if (index % 8 == 0) {
                row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                root.addView(row)
            }
            row?.addView(TextView(context).apply {
                text = pair.first
                textSize = 24f
                gravity = Gravity.CENTER
                setPadding(4, 6, 4, 6)
                setOnClickListener {
                    val sent = sendText(context, pair.first)
                    Toast.makeText(context, if (sent) "已发送 ${pair.second}" else "发送失败", Toast.LENGTH_SHORT).show()
                }
                setOnLongClickListener {
                    copy(context, "emoji", pair.first + " " + pair.second)
                    true
                }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        val scroll = ScrollView(context).apply { addView(root) }
        AlertDialog.Builder(context)
            .setTitle("Unicode 表情 · ${list.size}")
            .setView(scroll)
            .setNegativeButton("关闭", null)
            .showTNTStarfield(context)
    }

    private fun sendText(context: Context, text: String): Boolean =
        TNTSendHelper.sendText(text, context)

    private fun buildCell(context: Context, emoji: Emoji, density: Float): View {
        val cell = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(4, 6, 4, 6)
            background = GradientDrawable().apply {
                cornerRadius = (10 * density)
                setColor(0x33FFFFFF)
                setStroke((1 * density).toInt().coerceAtLeast(1), 0x665FBCFF)
            }
        }
        val image = ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams((32 * density).toInt(), (32 * density).toInt())
            scaleType = ImageView.ScaleType.FIT_CENTER
            if (emoji.drawable != null) setImageDrawable(emoji.drawable)
        }
        cell.addView(image)
        cell.addView(TextView(context).apply {
            text = if (emoji.name.isNotBlank()) emoji.name else "表情"
            textSize = 9.5f
            gravity = Gravity.CENTER
            maxLines = 1
            setTextColor(TNTColors.textPrimary)
        })
        cell.addView(TextView(context).apply {
            text = "ID ${emoji.serverId}"
            textSize = 8.5f
            gravity = Gravity.CENTER
            setTextColor(TNTColors.textMuted)
        })
        cell.setOnClickListener {
            val sent = send(context, emoji)
            if (!sent) {
                // Fall back to the panel's own diagnostics instead of a bare "failed".
                val peer = TNTSendHelper.peerLabel(TNTSendHelper.currentPeer())
                Toast.makeText(context, "发送失败 · $peer", Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(context, "已发送表情 ${emoji.name}", Toast.LENGTH_SHORT).show()
            }
        }
        cell.setOnLongClickListener {
            copy(context, "faceId", "${emoji.serverId}\t/${emoji.name}\tlocal=${emoji.localId}")
            true
        }
        return cell
    }

    /** Builds the face element with QQ's own factory and submits it through the kernel. */
    private fun send(context: Context, emoji: Emoji): Boolean =
        TNTSendHelper.sendFace(
            selectedFaceType(),
            emoji.serverId,
            emoji.localId,
            "/" + emoji.name.ifBlank { "表情" },
            context
        )

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()

    private fun copy(context: Context, label: String, value: String) {
        runCatching {
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText(label, value))
            Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
        }
    }
}
