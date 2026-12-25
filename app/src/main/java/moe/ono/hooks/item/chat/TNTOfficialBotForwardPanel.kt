package moe.ono.hooks.item.chat

import android.app.Dialog
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Toast
import java.io.IOException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import java.util.concurrent.TimeUnit
import moe.ono.hooks.item.developer.TNTColors
import moe.ono.hooks.item.developer.TNTUi
import moe.ono.hooks.item.developer.dpOf
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * Explicit, user-confirmed forwarding to a QQ Bot OpenAPI conversation.
 * Only official bot credentials and OpenID targets are used; no QQ login state is scraped.
 */
internal object TNTOfficialBotForwardPanel {
    private const val PREFS = "tnt_official_bot_forward_v1"
    private const val KEY_ALIAS = "tnt_official_bot_forward_secret_v1"
    private const val API_BASE = "https://api.bot.qq.com"
    private val main = Handler(Looper.getMainLooper())
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .build()

    @Volatile private var cachedAppId = ""
    @Volatile private var cachedToken = ""
    @Volatile private var tokenExpiresAt = 0L

    fun show(context: Context) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val dialog = Dialog(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpOf(context, 18), dpOf(context, 18), dpOf(context, 18), dpOf(context, 16))
            background = TNTUi.rounded(context, TNTColors.paper, TNTColors.paperLine, 24)
        }

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TNTUi.label(context, "TNT · 官方机器人转发", 19f, TNTColors.ink, true),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val close = Button(context).apply { text = "关闭"; TNTUi.styleButton(context, this) }
        header.addView(close)
        root.addView(header)
        root.addView(TNTUi.label(
            context,
            "把你复制的聊天文字，主动发送到已授权的 QQ 机器人单聊或群聊。发送前会再次确认。",
            12f, TNTColors.textSecondary
        ).apply { setPadding(0, dpOf(context, 8), 0, dpOf(context, 12)) })

        val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val appId = TNTUi.searchField(context, "机器人 AppID").apply {
            setText(prefs.getString("app_id", "").orEmpty())
        }
        val secret = TNTUi.searchField(context, "机器人 AppSecret（本机加密保存）").apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(decryptSecret(app).orEmpty())
        }
        val target = TNTUi.searchField(context, "目标 OpenID（不是 QQ 号/QQ群号）").apply {
            setText(prefs.getString("target_id", "").orEmpty())
        }
        body.addView(TNTUi.label(context, "机器人凭证", 13f, TNTColors.ink, true))
        body.addView(TNTUi.spacer(context, 6))
        body.addView(appId)
        body.addView(TNTUi.spacer(context, 8))
        body.addView(secret)
        body.addView(TNTUi.spacer(context, 12))
        body.addView(TNTUi.label(context, "转发目标", 13f, TNTColors.ink, true))

        val targetType = RadioGroup(context).apply { orientation = RadioGroup.HORIZONTAL }
        val group = RadioButton(context).apply {
            text = "机器人群聊"; setTextColor(TNTColors.textPrimary); id = 1001
        }
        val user = RadioButton(context).apply {
            text = "机器人单聊"; setTextColor(TNTColors.textPrimary); id = 1002
        }
        targetType.addView(group)
        targetType.addView(user)
        targetType.check(if (prefs.getBoolean("is_group", true)) group.id else user.id)
        body.addView(targetType)
        body.addView(target)
        val profileActions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val saveProfile = Button(context).apply {
            text = "保存机器人配置"
            TNTUi.styleButton(context, this, primary = true)
            setOnClickListener {
                val currentId = appId.text.toString().trim()
                val currentSecret = secret.text.toString().ifBlank { decryptSecret(app).orEmpty() }
                val currentTarget = target.text.toString().trim()
                if (currentId.isBlank() || currentSecret.isBlank() || currentTarget.isBlank()) {
                    Toast.makeText(context, "请先填写 AppID、AppSecret 和目标 OpenID", Toast.LENGTH_LONG).show()
                } else {
                    runCatching {
                        saveBotProfile(app, currentId, currentSecret, currentTarget,
                            targetType.checkedRadioButtonId == group.id)
                    }.onSuccess {
                        Toast.makeText(context, "机器人配置已加密保存到本机", Toast.LENGTH_SHORT).show()
                    }.onFailure {
                        Toast.makeText(context, "保存失败：${it.message ?: it.javaClass.simpleName}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
        val loadProfile = Button(context).apply {
            text = "选择已保存配置"
            TNTUi.styleButton(context, this)
            setOnClickListener {
                val saved = readBotProfiles(app)
                if (saved.isEmpty()) {
                    Toast.makeText(context, "还没有保存过机器人配置", Toast.LENGTH_SHORT).show()
                } else {
                    val labels = saved.map {
                        "${it.optString("appId")} · ${if (it.optBoolean("isGroup", true)) "群聊" else "单聊"} · ${it.optString("target").take(22)}"
                    }.toTypedArray()
                    android.app.AlertDialog.Builder(context)
                        .setTitle("选择机器人配置")
                        .setItems(labels) { _, index ->
                            saved.getOrNull(index)?.let { profile ->
                                appId.setText(profile.optString("appId"))
                                target.setText(profile.optString("target"))
                                targetType.check(if (profile.optBoolean("isGroup", true)) group.id else user.id)
                                secret.setText(runCatching { decryptSecretValue(profile.optString("secretEnc")) }.getOrDefault(""))
                                Toast.makeText(context, "已载入配置，可修改后重新保存", Toast.LENGTH_SHORT).show()
                            }
                        }
                        .setNegativeButton("关闭", null)
                        .show()
                }
            }
        }
        profileActions.addView(saveProfile, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        profileActions.addView(loadProfile, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dpOf(context, 8)
        })
        body.addView(profileActions)
        body.addView(TNTUi.spacer(context, 12))
        body.addView(TNTUi.label(context, "转发内容", 13f, TNTColors.ink, true))

        val message = EditText(context).apply {
            hint = "先在 QQ 中复制要转发的文字，也可以直接输入"
            setTextColor(TNTColors.textPrimary)
            setHintTextColor(TNTColors.textMuted)
            textSize = 14f
            minLines = 4
            maxLines = 7
            gravity = Gravity.TOP
            setPadding(dpOf(context, 12), dpOf(context, 10), dpOf(context, 12), dpOf(context, 10))
            background = TNTUi.rounded(context, TNTColors.paperBright, TNTColors.paperLine, 14)
        }
        body.addView(message, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dpOf(context, 132)
        ))
        body.addView(TNTUi.spacer(context, 8))
        val paste = Button(context).apply {
            text = "从剪贴板粘贴"
            TNTUi.styleButton(context, this)
            setOnClickListener {
                runCatching {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    clipboard?.primaryClip?.takeIf { it.itemCount > 0 }
                        ?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                }.onSuccess { copied ->
                    if (copied.isBlank()) Toast.makeText(context, "剪贴板没有可用文字", Toast.LENGTH_SHORT).show()
                    else message.setText(copied)
                }.onFailure {
                    Toast.makeText(context, "读取剪贴板失败：${it.javaClass.simpleName}", Toast.LENGTH_LONG).show()
                }
            }
        }
        body.addView(paste)
        root.addView(ScrollView(context).apply {
            isFillViewport = true
            addView(body)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        root.addView(TNTUi.label(
            context,
            "注意：OpenID 必须来自该机器人收到的官方事件。此处发送属于主动消息，受机器人权限、用户接收设置和平台频率限制约束。",
            11f, TNTColors.textMuted
        ).apply { setPadding(0, dpOf(context, 10), 0, dpOf(context, 10)) })

        val send = Button(context).apply {
            text = "确认转发"
            TNTUi.styleButton(context, this, primary = true)
        }
        root.addView(send)
        close.setOnClickListener { dialog.dismiss() }
        send.setOnClickListener {
            try {
            val id = appId.text.toString().trim()
            val secretText = secret.text.toString()
            val openid = target.text.toString().trim()
            val content = message.text.toString().trim()
            val isGroup = targetType.checkedRadioButtonId == group.id
            if (id.isBlank() || openid.isBlank() || content.isBlank()) {
                Toast.makeText(context, "请填写 AppID、目标 OpenID 和转发内容", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val finalSecret = if (secretText.isNotBlank()) secretText else decryptSecret(app).orEmpty()
            if (finalSecret.isBlank()) {
                Toast.makeText(context, "请填写 AppSecret", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            android.app.AlertDialog.Builder(context)
                .setTitle("确认发送")
                .setMessage("将 ${content.length} 个字符发送到机器人${if (isGroup) "群聊" else "单聊"}：\n$openid\n\n请确认目标和内容无误。")
                .setNegativeButton("取消", null)
                .setPositiveButton("发送") { _, _ ->
                    prefs.edit().putString("app_id", id).putString("target_id", openid)
                        .putBoolean("is_group", isGroup).apply()
                    runCatching { encryptSecret(app, finalSecret) }
                        .onFailure { Toast.makeText(context, "凭证加密保存失败：${it.javaClass.simpleName}", Toast.LENGTH_LONG).show() }
                    send.isEnabled = false
                    send.text = "正在发送…"
                    Thread {
                        val result = runCatching { sendMessage(id, finalSecret, openid, isGroup, content) }
                        main.post {
                            send.isEnabled = true
                            send.text = "确认转发"
                            result.onSuccess {
                                Toast.makeText(context, "已提交给 QQ 机器人平台", Toast.LENGTH_LONG).show()
                                dialog.dismiss()
                            }.onFailure {
                                Toast.makeText(context, "转发失败：${it.message ?: it.javaClass.simpleName}", Toast.LENGTH_LONG).show()
                            }
                        }
                    }.start()
                }
                .show()
            } catch (error: Throwable) {
                Toast.makeText(context.applicationContext,
                    "转发操作未能启动：${error.message ?: error.javaClass.simpleName}",
                    Toast.LENGTH_LONG).show()
            }
        }

        dialog.setContentView(root)
        dialog.setOnShowListener {
            dialog.window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
                setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            }
        }
        dialog.show()
    }

    private fun sendMessage(appId: String, secret: String, openid: String, isGroup: Boolean, text: String) {
        val token = accessToken(appId, secret)
        val segment = Uri.encode(openid)
        val path = if (isGroup) "/v2/groups/$segment/messages" else "/v2/users/$segment/messages"
        val payload = JSONObject().put("content", text).put("msg_type", 0)
        val request = Request.Builder()
            .url(API_BASE + path)
            .header("Authorization", "QQBot $token")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            val json = runCatching { JSONObject(raw) }.getOrNull()
            val errCode = json?.optInt("err_code", 0) ?: 0
            if (!response.isSuccessful || errCode != 0) {
                val detail = json?.optString("message").orEmpty().ifBlank { "HTTP ${response.code}" }
                throw IOException(detail + if (errCode != 0) "（$errCode）" else "")
            }
        }
    }

    private fun accessToken(appId: String, secret: String): String {
        val now = System.currentTimeMillis()
        if (cachedAppId == appId && cachedToken.isNotBlank() && now < tokenExpiresAt) return cachedToken
        val payload = JSONObject().put("appId", appId).put("clientSecret", secret)
        val request = Request.Builder()
            .url("$API_BASE/app/getAppAccessToken")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        client.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            val json = runCatching { JSONObject(raw) }.getOrNull()
                ?: throw IOException("机器人凭证接口返回无效数据")
            val token = json.optString("access_token")
            if (!response.isSuccessful || token.isBlank()) {
                throw IOException(json.optString("message").ifBlank { "获取机器人令牌失败" })
            }
            val expires = json.optLong("expires_in", 7200L).coerceIn(60L, 7200L)
            cachedAppId = appId
            cachedToken = token
            tokenExpiresAt = now + expires * 1000L - 60_000L
            return token
        }
    }

    private fun saveBotProfile(context: Context, appId: String, secret: String, target: String, isGroup: Boolean) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val profiles = readBotProfiles(context)
        val key = "$appId|$target|$isGroup"
        val merged = org.json.JSONArray()
        profiles.filterNot {
            "${it.optString("appId")}|${it.optString("target")}|${it.optBoolean("isGroup", true)}" == key
        }.forEach { merged.put(it) }
        merged.put(JSONObject()
            .put("appId", appId)
            .put("target", target)
            .put("isGroup", isGroup)
            .put("secretEnc", encryptSecretValue(secret))
            .put("updatedAt", System.currentTimeMillis()))
        prefs.edit().putString("profiles", merged.toString())
            .putString("app_id", appId).putString("target_id", target)
            .putBoolean("is_group", isGroup).apply()
        encryptSecret(context, secret)
    }

    private fun readBotProfiles(context: Context): List<JSONObject> = runCatching {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("profiles", "[]")
        val array = org.json.JSONArray(raw)
        (0 until array.length()).mapNotNull { array.optJSONObject(it) }
    }.getOrDefault(emptyList())

    private fun encryptSecret(context: Context, secret: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("secret_enc", encryptSecretValue(secret)).apply()
    }

    private fun encryptSecretValue(secret: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val encrypted = cipher.doFinal(secret.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)
    }

    private fun decryptSecretValue(raw: String): String {
        val packed = Base64.decode(raw, Base64.NO_WRAP)
        require(packed.size > 12) { "加密配置数据无效" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(),
            GCMParameterSpec(128, packed.copyOfRange(0, 12)))
        return String(cipher.doFinal(packed.copyOfRange(12, packed.size)), Charsets.UTF_8)
    }

    private fun decryptSecret(context: Context): String? = runCatching {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("secret_enc", null)
            ?: return null
        decryptSecretValue(raw)
    }.getOrNull()

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }
}
