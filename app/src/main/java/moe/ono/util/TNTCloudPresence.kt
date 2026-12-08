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
import android.widget.Button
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
import java.lang.ref.WeakReference

/** Fresh standalone TNT cloud client. QQ telemetry is strictly opt-in. */
object TNTCloudPresence {
    const val MENU_ID: Int = 0x5454434C
    private const val DEFAULT_SERVER = "https://ysgl.bot.cd/tnt-cloud"
    private const val KEY_SERVER = "tnt.cloud.standalone.server"
    private const val KEY_NICK = "tnt.cloud.nickname"
    private const val KEY_CONSENT = "tnt.cloud.consent"
    private const val KEY_DEVICE = "tnt.cloud.device_id"
    private const val KEY_CLIENT_TOKEN = "tnt.cloud.client_token"
    private const val KEY_BIND_CODE = "tnt.cloud.bind_code"
    private const val KEY_SYNC_STATUS = "tnt.cloud.sync_status"
    private const val KEY_SYNC_TIME = "tnt.cloud.sync_time"
    private const val KEY_SYNC_ERROR = "tnt.cloud.sync_error"
    private const val PREF_NOTICE = "tnt_cloud_notices"
    private const val HEARTBEAT_MS = 60_000L
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var installed = false
    @Volatile private var startedActivities = 0
    @Volatile private var sendingPresence = false
    @Volatile private var checkingAnnouncement = false
    @Volatile private var lastAnnouncementCheckAt = 0L
    @Volatile private var foregroundActivity = WeakReference<Activity>(null)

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
    fun configuredBaseUrl(): String = runCatching {
        ConfigManager.getDefaultConfig().getStringOrDefault(KEY_SERVER, DEFAULT_SERVER).trimEnd('/')
    }.getOrDefault(DEFAULT_SERVER)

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
                override fun onActivityResumed(activity: Activity) {
                    foregroundActivity = WeakReference(activity)
                    main.postDelayed({ checkAnnouncement(activity) }, 1800L)
                }
                override fun onActivityPaused(activity: Activity) {
                    if (foregroundActivity.get() === activity) foregroundActivity = WeakReference(null)
                }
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
        val now = System.currentTimeMillis()
        if (checkingAnnouncement || now - lastAnnouncementCheckAt < 60_000L) return
        if (activity.isFinishing || activity.isDestroyed) return
        synchronized(this) {
            if (checkingAnnouncement || now - lastAnnouncementCheckAt < 60_000L) return
            checkingAnnouncement = true
            lastAnnouncementCheckAt = now
        }
        Thread {
            try {
                var data: JSONObject? = null
                var lastError: Throwable? = null
                for (attempt in 0..2) {
                    try {
                        data = getJson(configuredBaseUrl() + "/api.php?action=public")
                        if (data?.optBoolean("ok", false) != true) throw IOException("公告接口返回无效数据")
                        break
                    } catch (error: Throwable) {
                        lastError = error
                        if (attempt < 2) Thread.sleep(1200L * (attempt + 1))
                    }
                }
                val payload = data ?: throw (lastError ?: IOException("无法读取云端公告"))
                if (!payload.optBoolean("announcement_enabled", false)) return@Thread
                val body = payload.optString("announcement_body").trim()
                if (body.isBlank()) return@Thread
                val revision = payload.optString("announcement_revision").ifBlank {
                    sha256(payload.optString("announcement_title") + "\n" + body)
                }
                val prefs = activity.applicationContext.getSharedPreferences(PREF_NOTICE, Context.MODE_PRIVATE)
                if (prefs.getString("seen_revision", "") == revision) return@Thread
                main.post {
                    val target = foregroundActivity.get()?.takeUnless { it.isFinishing || it.isDestroyed }
                        ?: activity.takeUnless { it.isFinishing || it.isDestroyed }
                    if (target == null) return@post
                    val dialog = MaterialAlertDialogBuilder(target)
                        .setTitle(payload.optString("announcement_title").ifBlank { "TNT 官方公告" })
                        .setMessage(body)
                        .setPositiveButton("我知道了") { _, _ ->
                            prefs.edit().putString("seen_revision", revision).apply()
                        }
                        .setCancelable(true)
                        .create()
                    runCatching { dialog.show() }.onFailure {
                        android.util.Log.w("TNT-Cloud", "Cannot show announcement dialog", it)
                    }
                }
            } catch (failure: Throwable) {
                android.util.Log.w("TNT-Cloud", "Announcement fetch failed; will retry on next QQ resume", failure)
                lastAnnouncementCheckAt = 0L
            } finally {
                checkingAnnouncement = false
            }
        }.start()
    }
    @JvmStatic
    fun showSettingsDialog(context: Context) {
        val config = ConfigManager.getDefaultConfig()
        val oldConsent = isEnabled()
        val serverInput = EditText(context).apply {
            setText(config.getStringOrDefault(KEY_SERVER, DEFAULT_SERVER))
            hint = DEFAULT_SERVER
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            maxLines = 1
        }
        val nicknameInput = EditText(context).apply {
            setText(config.getStringOrDefault(KEY_NICK, ""))
            hint = "填写在后台展示的昵称，可留空"
            maxLines = 1
        }
        val consent = CheckBox(context).apply {
            text = "我已阅读并同意上传当前 QQ 号、此处填写的昵称、设备标识和 QQ 前台心跳。管理员会在后台完整查看 QQ 号。"
            textSize = 13f
            isChecked = oldConsent
        }
        val bindCode = config.getStringOrDefault(KEY_BIND_CODE, "")
        val syncState = TextView(context).apply {
            val state = config.getStringOrDefault(KEY_SYNC_STATUS, "尚未同步")
            val last = config.getStringOrDefault(KEY_SYNC_TIME, "")
            val error = config.getStringOrDefault(KEY_SYNC_ERROR, "")
            text = "数据同步状态：$state" +
                (if (last.isNotBlank()) "\\n最近同步：$last" else "") +
                (if (error.isNotBlank()) "\\n最近错误：$error" else "")
            textSize = 12f
            setPadding(0, dp(context, 8), 0, dp(context, 4))
        }
        val syncNowButton = Button(context).apply {
            text = "立即同步 QQ 账号数据"
            isAllCaps = false
            setOnClickListener {
                if (!TNTCloudPresence.isEnabled()) {
                    Toast.makeText(context, "请先勾选并保存数据同步授权", Toast.LENGTH_SHORT).show()
                } else {
                    refresh()
                    Toast.makeText(context, "已触发同步；稍后重新打开此页面查看结果", Toast.LENGTH_LONG).show()
                }
            }
        }
        val testConnectionButton = Button(context).apply {
            text = "测试云端连接 / 查看在线人数"
            isAllCaps = false
            setOnClickListener {
                testConnection(context, serverInput.text.toString().trim().trimEnd('/'))
            }
        }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 20), dp(context, 8), dp(context, 20), dp(context, 4))
            addView(TextView(context).apply {
                text = "全新独立云端：公告、QQ 绑定审核、在线人数和正式版本更新。"
                textSize = 13f
            })
            addView(label(context, "云端 HTTPS 地址"))
            addView(serverInput)
            addView(label(context, "展示昵称"))
            addView(nicknameInput)
            addView(consent)
            addView(syncState)
            addView(syncNowButton)
            addView(testConnectionButton)
            addView(TextView(context).apply {
                text = "首次授权后，QQ 进程会申请绑定并获得审核码。请将审核码发送给 TNT 管理员核验；审核通过后才计入在线人数。QQ 前台每 60 秒发送一次心跳，超过 3 分钟无心跳视为离线。不会上传聊天、好友、Cookie 或定位。"
                textSize = 12f
                setPadding(0, dp(context, 8), 0, 0)
            })
            if (bindCode.isNotBlank()) addView(TextView(context).apply {
                text = "当前绑定审核码：" + bindCode
                textSize = 13f
                setPadding(0, dp(context, 10), 0, 0)
            })
        }
        val dialog = MaterialAlertDialogBuilder(context)
            .setTitle("TNT 云端与更新")
            .setView(panel)
            .setNegativeButton("取消", null)
            .setNeutralButton("删除云端绑定", null)
            .setPositiveButton("保存设置", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val server = serverInput.text.toString().trim().trimEnd('/')
                val nickname = nicknameInput.text.toString().trim().take(40)
                val allow = consent.isChecked
                val valid = runCatching {
                    val uri = URI(server)
                    uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() &&
                        uri.userInfo == null && (uri.port == -1 || uri.port == 443) &&
                        uri.query.isNullOrEmpty() && uri.fragment.isNullOrEmpty()
                }.getOrDefault(false)
                if (!valid) {
                    Toast.makeText(context, "请输入有效的 HTTPS 云端地址", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val previousServer = configuredBaseUrl()
                if (oldConsent && (!allow || !server.equals(previousServer, true))) revokeCloudBinding(config)
                config.edit()
                    .putString(KEY_SERVER, server)
                    .putString(KEY_NICK, nickname)
                    .putBoolean(KEY_CONSENT, allow)
                    .putString(KEY_DEVICE, config.getStringOrDefault(KEY_DEVICE, "").ifBlank { UUID.randomUUID().toString() })
                    .apply()
                refresh()
                Toast.makeText(context,
                    if (allow) "授权已保存；下次 QQ 前台运行时申请绑定" else "云端统计已关闭",
                    Toast.LENGTH_LONG).show()
                dialog.dismiss()
            }
            dialog.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener {
                revokeCloudBinding(config)
                config.edit().putBoolean(KEY_CONSENT, false)
                    .remove(KEY_CLIENT_TOKEN).remove(KEY_BIND_CODE).apply()
                Toast.makeText(context, "本机授权和云端绑定已删除", Toast.LENGTH_LONG).show()
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    private fun sendPresence(status: String) {
        if (!isEnabled()) return
        val account = runCatching {
            val longUin = AppRuntimeHelper.getLongAccountUin()
            if (longUin >= 1000L) longUin else AppRuntimeHelper.getAccount()?.trim()?.toLongOrNull() ?: -1L
        }.getOrDefault(-1L)
        if (account < 1000L) {
            android.util.Log.d("TNT-Cloud", "QQ account runtime is not ready; next heartbeat will retry")
            return
        }
        val config = runCatching { ConfigManager.getDefaultConfig() }.getOrNull() ?: return
        val server = configuredBaseUrl()
        val deviceId = config.getStringOrDefault(KEY_DEVICE, "")
        val nickname = config.getStringOrDefault(KEY_NICK, "")
        if (deviceId.isBlank()) return
        if (status == "offline" && config.getStringOrDefault(KEY_CLIENT_TOKEN, "").isBlank()) return
        synchronized(this) {
            if (sendingPresence) return
            sendingPresence = true
        }
        Thread {
            try {
                var token = config.getStringOrDefault(KEY_CLIENT_TOKEN, "")
                if (token.isBlank()) {
                    val payload = JSONObject()
                        .put("consent", true)
                        .put("qq", account.toString())
                        .put("nickname", nickname)
                        .put("device_id", deviceId)
                        .put("module_version", BuildConfig.VERSION_NAME)
                    val response = postJson("$server/api.php?action=bind", null, payload)
                    token = response.optString("client_token")
                    if (token.isBlank()) return@Thread
                    config.edit()
                        .putString(KEY_CLIENT_TOKEN, token)
                        .putString(KEY_BIND_CODE, response.optString("verification_code"))
                        .apply()
                }
                val heartbeatPayload = JSONObject()
                    .put("consent", true)
                    .put("status", status)
                    .put("module_version", BuildConfig.VERSION_NAME)
                val response = postJson("$server/api.php?action=heartbeat", token, heartbeatPayload)
                val approved = response.optBoolean("approved", false)
                config.edit()
                    .putString(KEY_SYNC_STATUS, if (approved) "已审核并同步" else "已提交，等待管理员审核")
                    .putString(KEY_SYNC_TIME, java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date()))
                    .remove(KEY_SYNC_ERROR)
                    .apply()
                if (approved) {
                    config.edit().remove(KEY_BIND_CODE).apply()
                } else if (response.optString("verification_code").isNotBlank()) {
                    config.edit().putString(KEY_BIND_CODE, response.optString("verification_code")).apply()
                }
            } catch (failure: Throwable) {
                config.edit()
                    .putString(KEY_SYNC_STATUS, "同步失败")
                    .putString(KEY_SYNC_ERROR, (failure.message ?: failure.javaClass.simpleName).take(120))
                    .apply()
                android.util.Log.w("TNT-Cloud", "Presence request failed", failure)
                // Network failures never interrupt QQ lifecycle; details remain in TNT logs.
            } finally {
                sendingPresence = false
            }
        }.start()
    }

    @JvmStatic
    fun testConnection(context: Context, baseUrl: String = configuredBaseUrl()) {
        val server = baseUrl.trim().trimEnd('/')
        Thread {
            try {
                val data = getJson("$server/api.php?action=public")
                if (!data.optBoolean("ok", false)) throw IOException("版本接口返回无效数据")
                val online = data.optInt("online_users", 0)
                val total = data.optInt("total_users", 0)
                val version = data.optString("version_name").ifBlank { "尚未发布" }
                main.post {
                    Toast.makeText(
                        context.applicationContext,
                        "云端连接成功\\n在线 QQ：$online / 已审核：$total\\n最新版本：$version",
                        Toast.LENGTH_LONG
                    ).show()
                }
            } catch (failure: Throwable) {
                main.post {
                    Toast.makeText(
                        context.applicationContext,
                        "云端连接失败：" + (failure.message ?: "网络错误"),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }.start()
    }

    private fun revokeCloudBinding(config: ConfigManager) {
        val token = config.getStringOrDefault(KEY_CLIENT_TOKEN, "")
        val server = configuredBaseUrl()
        if (token.isNotBlank()) {
            Thread {
                runCatching { postJson("$server/api.php?action=unbind", token, JSONObject().put("confirm", true)) }
            }.start()
        }
        main.removeCallbacks(heartbeat)
        config.edit().putBoolean(KEY_CONSENT, false)
            .remove(KEY_CLIENT_TOKEN).remove(KEY_BIND_CODE).apply()
    }

    private fun getJson(endpoint: String): JSONObject {
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 5000
            readTimeout = 5000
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

    private fun postJson(endpoint: String, token: String?, payload: JSONObject): JSONObject {
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 5000
            readTimeout = 5000
            doOutput = true
            instanceFollowRedirects = false
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            if (!token.isNullOrBlank()) setRequestProperty("Authorization", "Bearer " + token)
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

    private fun label(context: Context, value: String): TextView = TextView(context).apply {
        text = value
        textSize = 12f
        setPadding(0, dp(context, 10), 0, dp(context, 2))
    }

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()
}
