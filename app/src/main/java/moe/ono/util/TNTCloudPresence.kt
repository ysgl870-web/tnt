package moe.ono.util

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.DialogInterface
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import moe.ono.BuildConfig
import moe.ono.config.ConfigManager
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.security.MessageDigest
import java.util.UUID

/** Public remote notices and explicitly authorized QQ foreground presence. */
object TNTCloudPresence {
    private const val DEFAULT_SERVER = "https://ysgl.bot.cd/tntyd"
    private const val KEY_SERVER = "tnt.cloud.server"
    private const val KEY_TOKEN = "tnt.cloud.api_token"
    private const val KEY_NICK = "tnt.cloud.display_nickname"
    private const val KEY_CONSENT = "tnt.cloud.presence_consent"
    private const val KEY_DEVICE = "tnt.cloud.device_id"
    private const val PREF_NOTICE = "tnt_remote_notice"
    private const val HEARTBEAT_MS = 60_000L
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var installed = false
    @Volatile private var startedActivities = 0

    private val heartbeat = object : Runnable {
        override fun run() {
            if (startedActivities > 0 && isEnabled()) {
                sendPresence("online")
                main.postDelayed(this, HEARTBEAT_MS)
            }
        }
    }

    @JvmStatic
    fun isEnabled(): Boolean = runCatching {
        ConfigManager.getDefaultConfig().getBooleanOrFalse(KEY_CONSENT)
    }.getOrDefault(false)

    @JvmStatic
    fun install(context: Context) {
        val app = context.applicationContext as? Application ?: return
        synchronized(this) {
            if (installed) return
            installed = true
            app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
                override fun onActivityStarted(activity: Activity) {
                    startedActivities++
                    if (startedActivities == 1) {
                        if (isEnabled()) sendPresence("online")
                        main.removeCallbacks(heartbeat)
                        main.postDelayed(heartbeat, HEARTBEAT_MS)
                    }
                }
                override fun onActivityResumed(activity: Activity) = Unit
                override fun onActivityPaused(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
                override fun onActivityStopped(activity: Activity) {
                    startedActivities = (startedActivities - 1).coerceAtLeast(0)
                    if (startedActivities == 0) {
                        main.removeCallbacks(heartbeat)
                        main.postDelayed({
                            if (startedActivities == 0 && isEnabled()) sendPresence("offline")
                        }, 1800L)
                    }
                }
                override fun onActivityDestroyed(activity: Activity) = Unit
            })
        }
    }

    @JvmStatic
    fun refresh() {
        if (!isEnabled()) {
            main.removeCallbacks(heartbeat)
            return
        }
        if (startedActivities > 0) {
            sendPresence("online")
            main.removeCallbacks(heartbeat)
            main.postDelayed(heartbeat, HEARTBEAT_MS)
        }
    }

    @JvmStatic
    fun checkAnnouncement(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        Thread {
            try {
                val server = ConfigManager.getDefaultConfig()
                    .getStringOrDefault(KEY_SERVER, DEFAULT_SERVER).trimEnd('/')
                val uri = URI(server)
                if (!uri.scheme.equals("https", true) || uri.host.isNullOrBlank() ||
                    uri.userInfo != null || (uri.port != -1 && uri.port != 443)) return@Thread
                val response = getJson("$server/api.php?action=meta")
                val announcement = response.optString("announcement").trim()
                if (announcement.isBlank() || !response.optBoolean("announcement_popup", true)) return@Thread
                val revision = response.optString("announcement_revision").ifBlank {
                    sha256(announcement)
                }
                val uin = runCatching { AppRuntimeHelper.getLongAccountUin() }.getOrDefault(-1L)
                val seenKey = "seen_notice_" + if (uin >= 10000L) uin.toString() else "default"
                val prefs = activity.getSharedPreferences(PREF_NOTICE, Context.MODE_PRIVATE)
                if (prefs.getString(seenKey, "") == revision) return@Thread
                main.post {
                    if (activity.isFinishing || activity.isDestroyed) return@post
                    val dialog = MaterialAlertDialogBuilder(activity)
                        .setTitle(response.optString("announcement_title").ifBlank { "TNT 官方公告" })
                        .setMessage(announcement)
                        .setPositiveButton("我知道了", null)
                        .setCancelable(true)
                        .create()
                    dialog.setOnDismissListener {
                        prefs.edit().putString(seenKey, revision).apply()
                    }
                    runCatching { dialog.show() }
                }
            } catch (_: Throwable) {
                // Remote notices must never block QQ startup.
            }
        }.start()
    }

    @JvmStatic
    fun showSettingsDialog(context: Context) {
        val config = ConfigManager.getDefaultConfig()
        val currentConsent = isEnabled()
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 20), dp(context, 8), dp(context, 20), dp(context, 4))
        }
        fun label(value: String) {
            panel.addView(TextView(context).apply {
                text = value
                textSize = 12f
                setPadding(0, dp(context, 8), 0, dp(context, 2))
            })
        }
        fun edit(value: String, hintText: String, password: Boolean = false): EditText {
            return EditText(context).apply {
                setText(value)
                hint = hintText
                inputType = if (password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                maxLines = 2
                panel.addView(this, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ))
            }
        }
        label("云端站点地址（HTTPS）")
        val server = edit(config.getStringOrDefault(KEY_SERVER, DEFAULT_SERVER), DEFAULT_SERVER)
        label("网站账号 API 令牌（先在云端网站注册并生成）")
        val token = edit(config.getStringOrDefault(KEY_TOKEN, ""), "粘贴 API 令牌", true)
        label("展示昵称（自行填写，可留空；不会读取 QQ 资料）")
        val nickname = edit(config.getStringOrDefault(KEY_NICK, ""), "例如：TNT 用户")
        val consent = CheckBox(context).apply {
            text = "我同意上传 QQ 号、此处填写的昵称及 TNT 前台心跳，用于用户数量和在线状态统计"
            isChecked = currentConsent
            textSize = 13f
            panel.addView(this, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ))
        }
        panel.addView(TextView(context).apply {
            text = "统计默认关闭。开启后仅当 QQ 前台运行时每 60 秒发送心跳；超过 3 分钟无心跳视为离线。不会上传聊天、好友、Cookie、定位或消息内容。QQ 号在服务器端加密保存并在后台脱敏显示。可随时撤回或删除。"
            textSize = 12f
            setPadding(0, dp(context, 8), 0, 0)
        })
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle("TNT 云端公告与统计")
            .setView(panel)
            .setNegativeButton("取消", null)
            .setNeutralButton("删除云端统计", null)
            .setPositiveButton("保存设置", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val serverText = server.text.toString().trim().trimEnd('/')
                val tokenText = token.text.toString().trim()
                val nicknameText = nickname.text.toString().trim().take(40)
                val allow = consent.isChecked
                val validServer = runCatching {
                    val u = URI(serverText)
                    u.scheme.equals("https", true) && !u.host.isNullOrBlank() &&
                        u.userInfo == null && (u.port == -1 || u.port == 443) &&
                        u.query.isNullOrEmpty() && u.fragment.isNullOrEmpty()
                }.getOrDefault(false)
                if (!validServer) {
                    Toast.makeText(context, "只允许 HTTPS 云端地址", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                if (allow && tokenText.isBlank()) {
                    Toast.makeText(context, "请先注册云端账号并填写 API 令牌", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                dialog.getButton(DialogInterface.BUTTON_POSITIVE).isEnabled = false
                Thread {
                    try {
                        if (tokenText.isNotBlank()) {
                            postJson("$serverText/api.php?action=set_telemetry_consent", tokenText,
                                JSONObject().put("consent", allow))
                        } else if (allow) {
                            throw IOException("缺少 API 令牌")
                        }
                        config.edit()
                            .putString(KEY_SERVER, serverText)
                            .putString(KEY_TOKEN, tokenText)
                            .putString(KEY_NICK, nicknameText)
                            .putBoolean(KEY_CONSENT, allow)
                            .putString(KEY_DEVICE, config.getStringOrDefault(KEY_DEVICE, "").ifBlank { UUID.randomUUID().toString() })
                            .apply()
                        refresh()
                        main.post {
                            Toast.makeText(context, if (allow) "统计授权已开启" else "统计授权已关闭", Toast.LENGTH_LONG).show()
                            dialog.dismiss()
                        }
                    } catch (failure: Throwable) {
                        main.post {
                            dialog.getButton(DialogInterface.BUTTON_POSITIVE).isEnabled = true
                            Toast.makeText(context, "保存失败：" + failure.message, Toast.LENGTH_LONG).show()
                        }
                    }
                }.start()
            }
            dialog.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener {
                val serverText = server.text.toString().trim().trimEnd('/')
                val tokenText = token.text.toString().trim()
                if (tokenText.isBlank()) {
                    Toast.makeText(context, "请先填写 API 令牌", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                dialog.getButton(DialogInterface.BUTTON_NEUTRAL).isEnabled = false
                Thread {
                    try {
                        postJson("$serverText/api.php?action=delete_telemetry", tokenText,
                            JSONObject().put("confirm", true))
                        config.edit().putBoolean(KEY_CONSENT, false).apply()
                        refresh()
                        main.post {
                            Toast.makeText(context, "云端统计已删除并撤销授权", Toast.LENGTH_LONG).show()
                            dialog.dismiss()
                        }
                    } catch (failure: Throwable) {
                        main.post {
                            dialog.getButton(DialogInterface.BUTTON_NEUTRAL).isEnabled = true
                            Toast.makeText(context, "删除失败：" + failure.message, Toast.LENGTH_LONG).show()
                        }
                    }
                }.start()
            }
        }
        dialog.show()
    }

    private fun sendPresence(state: String) {
        val config = runCatching { ConfigManager.getDefaultConfig() }.getOrNull() ?: return
        if (!config.getBooleanOrFalse(KEY_CONSENT)) return
        val uin = runCatching { AppRuntimeHelper.getLongAccountUin() }.getOrDefault(-1L)
        if (uin < 10000L) return
        val server = config.getStringOrDefault(KEY_SERVER, DEFAULT_SERVER).trimEnd('/')
        val token = config.getStringOrDefault(KEY_TOKEN, "")
        val device = config.getStringOrDefault(KEY_DEVICE, "")
        if (token.isBlank() || device.isBlank()) return
        val nickname = config.getStringOrDefault(KEY_NICK, "")
        val payload = JSONObject()
            .put("consent", true)
            .put("qq", uin.toString())
            .put("nickname", nickname)
            .put("status", state)
            .put("device_id", device)
            .put("module_version", BuildConfig.VERSION_NAME)
        Thread {
            runCatching { postJson("$server/api.php?action=presence", token, payload) }
        }.start()
    }

    private fun getJson(endpoint: String): JSONObject {
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 3500
            readTimeout = 3500
            instanceFollowRedirects = false
            setRequestProperty("Accept", "application/json")
        }
        return try {
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            if (code !in 200..299) throw IOException("HTTP " + code)
            JSONObject(text)
        } finally {
            connection.disconnect()
        }
    }

    private fun postJson(endpoint: String, token: String, payload: JSONObject): JSONObject {
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 4500
            readTimeout = 4500
            doOutput = true
            instanceFollowRedirects = false
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Authorization", "Bearer " + token)
            setRequestProperty("Accept", "application/json")
        }
        return try {
            connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val result = JSONObject(text)
            if (code !in 200..299 || !result.optBoolean("ok", false)) {
                throw IOException(result.optString("error").ifBlank { "HTTP " + code })
            }
            result
        } finally {
            connection.disconnect()
        }
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()
}
