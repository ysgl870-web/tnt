package moe.ono.util

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.DialogInterface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.widget.CheckBox
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import moe.ono.BuildConfig
import moe.ono.config.ConfigManager
import moe.ono.hooks.item.developer.TNTColors
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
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
    private const val KEY_BOUND_ACCOUNT = "tnt.cloud.bound_account"
    private const val KEY_BIND_CODE = "tnt.cloud.bind_code"
    private const val KEY_SYNC_STATUS = "tnt.cloud.sync_status"
    private const val KEY_SYNC_TIME = "tnt.cloud.sync_time"
    private const val KEY_SYNC_ERROR = "tnt.cloud.sync_error"
    private const val KEY_PRIVACY_NOTICE_SHOWN = "tnt.cloud.privacy_notice_shown"
    private const val KEY_ACCOUNT_BANNED = "tnt.cloud.account_banned"
    private const val PREF_NOTICE = "tnt_cloud_notices"
    private const val HEARTBEAT_MS = 60_000L
    private val main = Handler(Looper.getMainLooper())
    private fun applySignalDialog(dialog: android.app.AlertDialog, context: Context) {
        val density = context.resources.displayMetrics.density
        fun dp(value: Int) = (value * density + .5f).toInt()
        dialog.window?.let { window ->
            window.setBackgroundDrawable(GradientDrawable().apply {
                cornerRadius = dp(20).toFloat()
                setColor(TNTColors.paperBright)
                setStroke(dp(1), TNTColors.paperLine)
            })
            window.setLayout(
                (context.resources.displayMetrics.widthPixels * .94f).toInt().coerceAtMost(dp(540)),
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            )
            window.setDimAmount(.28f)
        }
        val titleId = context.resources.getIdentifier("alertTitle", "id", "android")
        dialog.findViewById<TextView>(titleId)?.setTextColor(TNTColors.ink)
        dialog.findViewById<TextView>(android.R.id.message)?.setTextColor(TNTColors.textSecondary)
        dialog.getButton(DialogInterface.BUTTON_POSITIVE)?.setTextColor(TNTColors.accent)
        dialog.getButton(DialogInterface.BUTTON_NEGATIVE)?.setTextColor(TNTColors.textMuted)
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL)?.setTextColor(TNTColors.accentWarm)
        dialog.listView?.let { list ->
            list.setBackgroundColor(TNTColors.paperBright)
            list.divider = android.graphics.drawable.ColorDrawable(TNTColors.paperLine)
            list.dividerHeight = dp(1)
            list.setCacheColorHint(TNTColors.paperBright)
        }
    }

    @Volatile private var appContext: Context? = null
    @Volatile private var installed = false
    @Volatile private var startedActivities = 0
    @Volatile private var sendingPresence = false
    @Volatile private var checkingAnnouncement = false
    @Volatile private var lastAnnouncementCheckAt = 0L
    @Volatile private var foregroundActivity = WeakReference<Activity>(null)
    @Volatile private var privacyDialogShowing = false
    @Volatile private var accountBanCache: Boolean? = null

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
    fun isAccountBanned(): Boolean = runCatching {
        val config = ConfigManager.getDefaultConfig()
        val banned = accountBanCache ?: config.getBooleanOrFalse(KEY_ACCOUNT_BANNED).also { accountBanCache = it }
        if (!banned) return@runCatching false
        val current = runCatching {
            val longUin = AppRuntimeHelper.getLongAccountUin()
            if (longUin >= 1000L) longUin.toString() else AppRuntimeHelper.getAccount()?.trim().orEmpty()
        }.getOrDefault("")
        val blocked = config.getStringOrDefault(KEY_BOUND_ACCOUNT, "")
        if (current.isNotBlank() && blocked.isNotBlank() && current != blocked) {
            config.edit().putBoolean(KEY_ACCOUNT_BANNED, false)
                .remove(KEY_CLIENT_TOKEN).remove(KEY_BOUND_ACCOUNT).apply()
            accountBanCache = false
            false
        } else true
    }.getOrDefault(false)

    @JvmStatic
    fun configuredBaseUrl(): String = DEFAULT_SERVER

    @JvmStatic
    fun install(context: Context) {
        val app = context.applicationContext as? Application ?: return
        synchronized(this) {
            if (installed) return
            installed = true
            appContext = app.applicationContext
            runCatching { ConfigManager.getDefaultConfig().edit().remove(KEY_BIND_CODE).apply() }
            app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
                override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
                override fun onActivityStarted(activity: Activity) {
                    runCatching {
                        startedActivities++
                        if (startedActivities == 1) {
                            if (isEnabled()) sendPresence("online")
                            main.removeCallbacks(heartbeat)
                            main.postDelayed(heartbeat, HEARTBEAT_MS)
                        }
                    }.onFailure {
                        android.util.Log.w("TNT-Cloud", "Activity start callback failed", it)
                    }
                }
                override fun onActivityResumed(activity: Activity) {
                    runCatching {
                        foregroundActivity = WeakReference(activity)
                        ensurePrivacyChoice(activity)
                        main.postDelayed({
                            runCatching { checkAnnouncement(activity) }
                                .onFailure { error -> android.util.Log.w("TNT-Cloud", "Announcement check callback failed", error) }
                        }, 800L)
                    }.onFailure {
                        android.util.Log.w("TNT-Cloud", "Activity resume callback failed", it)
                    }
                }
                override fun onActivityPaused(activity: Activity) {
                    if (foregroundActivity.get() === activity) foregroundActivity = WeakReference(null)
                }
                override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
                override fun onActivityStopped(activity: Activity) {
                    runCatching {
                        startedActivities = (startedActivities - 1).coerceAtLeast(0)
                        if (startedActivities == 0) {
                            main.removeCallbacks(heartbeat)
                            main.postDelayed({
                                runCatching {
                                    if (startedActivities == 0 && isEnabled()) sendPresence("offline")
                                }.onFailure { error -> android.util.Log.w("TNT-Cloud", "Offline presence callback failed", error) }
                            }, 1800L)
                        }
                    }.onFailure {
                        android.util.Log.w("TNT-Cloud", "Activity stop callback failed", it)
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
        if (privacyDialogShowing) {
            main.postDelayed({ checkAnnouncement(activity) }, 900L)
            return
        }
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
                    runCatching {
                        showAnnouncementDialog(target, payload, body, revision, prefs)
                    }.onFailure {
                        android.util.Log.w("TNT-Cloud", "Cannot show announcement dialog", it)
                    }
                }
            } catch (failure: Throwable) {
                android.util.Log.w("TNT-Cloud", "Announcement fetch failed; will retry on next QQ resume", failure)
                lastAnnouncementCheckAt = 0L
                showOfflineDisclaimer(activity)
            } finally {
                checkingAnnouncement = false
            }
        }.start()
    }
    private fun showAnnouncementDialog(
        activity: Activity,
        payload: JSONObject,
        body: String,
        revision: String,
        prefs: android.content.SharedPreferences
    ) {
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int) = (value * density + .5f).toInt()
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(16))
            background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
                intArrayOf(TNTColors.paperBright, TNTColors.paper)
            ).apply { cornerRadius = dp(18).toFloat() }
        }
        card.addView(TextView(activity).apply {
            text = "TNT  OFFICIAL NOTICE"
            textSize = 10f; letterSpacing = .16f
            setTextColor(TNTColors.accent)
        })
        card.addView(TextView(activity).apply {
            text = payload.optString("announcement_title").ifBlank { "TNT 官方公告" }
            textSize = 21f; setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(TNTColors.ink)
            setPadding(0, dp(9), 0, dp(7))
        })
        card.addView(TextView(activity).apply {
            text = "官方通知 · 请仔细阅读以下内容"
            textSize = 11f; setTextColor(TNTColors.textMuted)
        })
        val bodyCard = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(13), dp(14), dp(13))
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(12).toFloat(); setColor(TNTColors.paperRaised)
                setStroke(dp(1), TNTColors.paperLine)
            }
            addView(TextView(activity).apply {
                text = body
                textSize = 14f; setTextColor(TNTColors.textSecondary)
                setLineSpacing(dp(4).toFloat(), 1.05f)
                setTextIsSelectable(true)
            })
        }
        val scroll = android.widget.ScrollView(activity).apply {
            isFillViewport = false
            addView(bodyCard, android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }
        card.addView(scroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(280)
        ).apply { topMargin = dp(16) })
        val dialog = android.app.AlertDialog.Builder(activity)
            .setView(card)
            .setPositiveButton("我知道了") { _, _ -> prefs.edit().putString("seen_revision", revision).apply() }
            .setNegativeButton("稍后再看", null)
            .create()
        dialog.show()
        applySignalDialog(dialog, activity)
    }

    private fun ensurePrivacyChoice(activity: Activity) {
        val config = runCatching { ConfigManager.getDefaultConfig() }.getOrNull() ?: return
        if (config.containsKey(KEY_PRIVACY_NOTICE_SHOWN)) return
        if (activity.isFinishing || activity.isDestroyed || privacyDialogShowing) return
        main.post {
            if (activity.isFinishing || activity.isDestroyed || privacyDialogShowing) return@post
            privacyDialogShowing = true
            try {
                val dialog = android.app.AlertDialog.Builder(activity)
                    .setTitle("TNT 云端数据说明")
                    .setMessage("继续后，TNT 仅以当前 QQ 号作为用户标识，并上传手机型号、QQ 版本、TNT 模块版本及随机设备标识，用于云端登记和资源同步。不会上传聊天记录、好友、Cookie 或定位。你可以随时在 TNT 功能中心关闭同步并删除绑定。")
                    .setPositiveButton("继续并启用统计") { _, _ ->
                        privacyDialogShowing = false
                        config.edit().putBoolean(KEY_PRIVACY_NOTICE_SHOWN, true)
                            .putBoolean(KEY_CONSENT, true)
                            .putString(KEY_DEVICE, config.getStringOrDefault(KEY_DEVICE, "").ifBlank { UUID.randomUUID().toString() })
                            .apply()
                        refresh()
                    }
                    .setNegativeButton("关闭数据上传") { _, _ ->
                        privacyDialogShowing = false
                        config.edit().putBoolean(KEY_PRIVACY_NOTICE_SHOWN, true).putBoolean(KEY_CONSENT, false).apply()
                    }
                    .setOnDismissListener { privacyDialogShowing = false }
                    .setCancelable(false)
                    .create()
                dialog.show()
                applySignalDialog(dialog, activity)
            } catch (failure: Throwable) {
                privacyDialogShowing = false
                android.util.Log.w("TNT-Cloud", "Cannot show privacy notice; skipped safely", failure)
            }
        }
    }

    private fun showOfflineDisclaimer(activity: Activity) {
        val prefs = activity.applicationContext.getSharedPreferences(PREF_NOTICE, Context.MODE_PRIVATE)
        val revision = "local-safety-notice-v1"
        if (prefs.getString("seen_revision", "") == revision) return
        main.post {
            if (privacyDialogShowing) {
                main.postDelayed({ showOfflineDisclaimer(activity) }, 900L)
                return@post
            }
            val target = foregroundActivity.get()?.takeUnless { it.isFinishing || it.isDestroyed }
                ?: activity.takeUnless { it.isFinishing || it.isDestroyed } ?: return@post
            runCatching {
                val dialog = android.app.AlertDialog.Builder(target)
                    .setTitle("TNT 使用声明")
                    .setMessage("请勿将本模块用于任何违法违规行为。使用者应对自己的操作和行为承担全部责任；相关行为与作者无关。\\n\\n当前未连接 TNT 云端，显示的是本地默认公告。")
                    .setPositiveButton("我已知晓") { _, _ -> prefs.edit().putString("seen_revision", revision).apply() }
                    .setCancelable(true).create()
                dialog.show()
                applySignalDialog(dialog, target)
            }.onFailure { error ->
                android.util.Log.w("TNT-Cloud", "Cannot show offline disclaimer", error)
            }
        }
    }
    @JvmStatic
    fun showSettingsDialog(context: Context) {
        val activity = context as? Activity
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            android.util.Log.w("TNT-Cloud", "Cloud settings requires a live Activity context")
            return
        }
        runCatching { showSettingsDialogInternal(activity) }
            .onFailure { error ->
                android.util.Log.e("TNT-Cloud", "Cannot open cloud settings", error)
                main.post {
                    runCatching {
                        Toast.makeText(activity.applicationContext,
                            "云端页面打开失败：" + (error.message ?: error.javaClass.simpleName),
                            Toast.LENGTH_LONG).show()
                    }
                }
            }
    }

    private fun showSettingsDialogInternal(context: Activity) {
        if (context.isFinishing || context.isDestroyed) return
        val config = ConfigManager.getDefaultConfig()
        val oldConsent = isEnabled()
        val serverLabel = TextView(context).apply {
            text = DEFAULT_SERVER
            textSize = 12f
            setTextColor(TNTColors.textSecondary)
            setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10))
            background = GradientDrawable().apply {
                cornerRadius = dp(context, 10).toFloat()
                setColor(TNTColors.paperRaised)
                setStroke(dp(context, 1), TNTColors.paperLine)
            }
        }
        val consent = CheckBox(context).apply {
            text = "我已阅读并同意以 QQ 号为唯一用户标识，并上传手机型号、QQ 版本、TNT 模块版本和设备标识。"
            textSize = 13f
            isChecked = oldConsent
        }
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
                    config.edit().putBoolean(KEY_ACCOUNT_BANNED, false).apply()
                    accountBanCache = false
                    refresh()
                    Toast.makeText(context, "已重新验证云端账号；稍后查看同步状态", Toast.LENGTH_LONG).show()
                }
            }
        }
        val testConnectionButton = Button(context).apply {
            text = "测试云端连接 / 查看在线人数"
            isAllCaps = false
            setOnClickListener {
                testConnection(context)
            }
        }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 20), dp(context, 8), dp(context, 20), dp(context, 4))
            addView(TextView(context).apply {
                text = "TNT 云端：仅按 QQ 号登记，支持气泡与字体同步、公告推送和正式版本更新。无需核验码或验证码。"
                textSize = 13f
            })
            addView(label(context, "云端 HTTPS 地址"))
            addView(serverLabel)
            addView(consent)
            addView(syncState)
            addView(syncNowButton)
            addView(testConnectionButton)
            addView(TextView(context).apply {
                text = "开启后会自动按当前 QQ 号登记，同时记录手机型号、QQ 版本和 TNT 模块版本。每 60 秒发送一次心跳，超过 3 分钟无心跳视为离线。可随时取消上传并删除云端记录；不会上传聊天、好友、Cookie 或定位。"
                textSize = 12f
                setPadding(0, dp(context, 8), 0, 0)
            })
        }
        val dialog = android.app.AlertDialog.Builder(context)
            .setTitle("TNT 云端与更新")
            .setView(panel)
            .setNegativeButton("取消", null)
            .setNeutralButton("删除云端绑定", null)
            .setPositiveButton("保存设置", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val allow = consent.isChecked
                val legacyServer = config.getStringOrDefault(KEY_SERVER, DEFAULT_SERVER).trimEnd('/')
                if (oldConsent && !allow) revokeCloudBinding(config)
                if (!legacyServer.equals(DEFAULT_SERVER, true)) {
                    config.edit().remove(KEY_CLIENT_TOKEN).remove(KEY_BOUND_ACCOUNT).remove(KEY_BIND_CODE).apply()
                }
                config.edit()
                    .remove(KEY_SERVER)
                    .putBoolean(KEY_CONSENT, allow)
                    .putString(KEY_DEVICE, config.getStringOrDefault(KEY_DEVICE, "").ifBlank { UUID.randomUUID().toString() })
                    .apply()
                refresh()
                Toast.makeText(context,
                    if (allow) "已开启 QQ 使用统计；下次心跳自动登记" else "云端统计已关闭",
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
        applySignalDialog(dialog, context)
    }

    /**
     * Revalidate the locally cached token against the current server before using it.
     * Old installs may keep a token from a removed/reinstalled cloud database; a stale
     * token must be cleared and rebound instead of permanently showing "not bound".
     */
    private fun ensureClientToken(config: ConfigManager, account: Long, status: String = "online"): String {
        if (!isEnabled()) throw IOException("请先在 TNT 云端设置中启用授权")
        if (config.getBooleanOrFalse(KEY_ACCOUNT_BANNED)) throw IOException("该 QQ 号已被管理员禁用，云端同步已暂停；解除禁用后可手动重新验证")
        if (account < 1000L) throw IOException("QQ 账号信息尚未就绪，请进入 QQ 主界面后重试")
        val server = configuredBaseUrl()
        val localDeviceId = config.getStringOrDefault(KEY_DEVICE, "").ifBlank {
            UUID.randomUUID().toString().also { config.edit().putString(KEY_DEVICE, it).apply() }
        }
        // A cloud device identity belongs to one QQ account. Reusing the same raw device id
        // after switching QQ accounts caused the server to reject the second account as
        // "already bound to another account".
        val deviceId = sha256("$localDeviceId|qq:$account")
        val previousAccount = config.getStringOrDefault(KEY_BOUND_ACCOUNT, "").toLongOrNull()
        val previousToken = config.getStringOrDefault(KEY_CLIENT_TOKEN, "")
        if (previousToken.isNotBlank() && previousAccount != account) {
            runCatching {
                postJson("$server/api.php?action=unbind", previousToken, JSONObject().put("confirm", true))
            }.onFailure {
                android.util.Log.w("TNT-Cloud", "Old account token could not be revoked; switching to account-scoped device id", it)
            }
            config.edit().remove(KEY_CLIENT_TOKEN).remove(KEY_BIND_CODE).apply()
        }
        fun bind(): String {
            val payload = JSONObject()
                .put("consent", true)
                .put("qq", account.toString())
                .put("device_id", deviceId)
                .put("module_version", BuildConfig.VERSION_NAME)
                .put("device_model", currentDeviceModel())
                .put("qq_version", currentQqVersion())
            val response = postJson("$server/api.php?action=bind", null, payload)
            val token = response.optString("client_token")
            if (token.isBlank()) throw IOException("云端绑定接口未返回客户端令牌")
            config.edit()
                .putString(KEY_CLIENT_TOKEN, token)
                .putString(KEY_BOUND_ACCOUNT, account.toString())
                .remove(KEY_BIND_CODE)
                .putString(KEY_SYNC_STATUS, if (response.optBoolean("approved", false)) "已按 QQ 号登记" else "登记未完成")
                .apply()
            return token
        }
        fun heartbeat(token: String) {
            val payload = JSONObject()
                .put("consent", true)
                .put("status", status)
                .put("module_version", BuildConfig.VERSION_NAME)
                .put("device_model", currentDeviceModel())
                .put("qq_version", currentQqVersion())
            postJson("$server/api.php?action=heartbeat", token, payload)
        }

        val cached = config.getStringOrDefault(KEY_CLIENT_TOKEN, "")
        if (cached.isNotBlank()) {
            try {
                heartbeat(cached)
                config.edit().putString(KEY_BOUND_ACCOUNT, account.toString())
                    .putString(KEY_SYNC_STATUS, "已绑定并验证").remove(KEY_SYNC_ERROR).apply()
                return cached
            } catch (error: Throwable) {
                val reason = error.message.orEmpty()
                val tokenInvalid = reason.contains("令牌") || reason.contains("绑定已失效") ||
                    reason.contains("设备绑定无效") || reason.contains("其他账号") ||
                    reason.contains("绑定到其他账号") || reason.contains("already bound", true) ||
                    reason.contains("different account", true) || reason.contains("HTTP 401") ||
                    reason.contains("HTTP 403") || reason.contains("HTTP 409") ||
                    reason.contains("缺少客户端令牌")
                if (!tokenInvalid) throw error
                config.edit().remove(KEY_CLIENT_TOKEN).remove(KEY_BIND_CODE).remove(KEY_BOUND_ACCOUNT)
                    .putString(KEY_SYNC_STATUS, "旧令牌已失效，正在重新绑定")
                    .apply()
            }
        }
        val fresh = bind()
        heartbeat(fresh)
        config.edit().putString(KEY_BOUND_ACCOUNT, account.toString())
            .putString(KEY_SYNC_STATUS, "已绑定并验证").remove(KEY_SYNC_ERROR).apply()
        return fresh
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
        val blockedAccount = config.getStringOrDefault(KEY_BOUND_ACCOUNT, "")
        if (config.getBooleanOrFalse(KEY_ACCOUNT_BANNED) && blockedAccount.isNotBlank() && blockedAccount != account.toString()) {
            config.edit().putBoolean(KEY_ACCOUNT_BANNED, false)
                .remove(KEY_CLIENT_TOKEN).remove(KEY_BOUND_ACCOUNT).apply()
            accountBanCache = false
        }
        if (config.getBooleanOrFalse(KEY_ACCOUNT_BANNED)) return
        val server = configuredBaseUrl()
        val deviceId = config.getStringOrDefault(KEY_DEVICE, "")
        if (deviceId.isBlank()) return
        if (status == "offline" && config.getStringOrDefault(KEY_CLIENT_TOKEN, "").isBlank()) return
        synchronized(this) {
            if (sendingPresence) return
            sendingPresence = true
        }
        Thread {
            try {
                val token = ensureClientToken(config, account, status)
                val response = JSONObject().put("approved", true)
                val approved = response.optBoolean("approved", false)
                config.edit()
                    .putString(KEY_SYNC_STATUS, if (approved) "已登记并同步" else "已提交")
                    .putString(KEY_SYNC_TIME, java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date()))
                    .remove(KEY_SYNC_ERROR)
                    .apply()
                config.edit().remove(KEY_BIND_CODE).apply()
            } catch (failure: Throwable) {
                val reason = failure.message ?: failure.javaClass.simpleName
                val banned = reason.contains("已被管理员禁用")
                val editor = config.edit()
                    .putBoolean(KEY_ACCOUNT_BANNED, banned)
                    .putString(KEY_SYNC_STATUS, if (banned) "QQ 账号已被管理员禁用" else "同步失败")
                    .putString(KEY_SYNC_ERROR, reason.take(120))
                if (banned) editor.remove(KEY_CLIENT_TOKEN)
                editor.apply()
                accountBanCache = banned
                if (banned) {
                    val toastContext = foregroundActivity.get() ?: appContext
                    toastContext?.let { target ->
                        main.post { Toast.makeText(target, "该 QQ 号已被管理员禁用，TNT 模块功能已暂停", Toast.LENGTH_LONG).show() }
                    }
                }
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
                        "云端连接成功\\n在线 QQ：$online / 已登记用户：$total\\n最新版本：$version",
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
            .remove(KEY_CLIENT_TOKEN).remove(KEY_BIND_CODE).remove(KEY_BOUND_ACCOUNT).apply()
    }

    private fun currentDeviceModel(): String {
        val manufacturer = Build.MANUFACTURER.orEmpty().trim()
        val model = Build.MODEL.orEmpty().trim()
        return listOf(manufacturer, model).filter { it.isNotBlank() }.distinct().joinToString(" ").take(120)
    }

    @Suppress("DEPRECATION")
    private fun currentQqVersion(): String = runCatching {
        val context = appContext ?: foregroundActivity.get()?.applicationContext ?: return ""
        val packageName = if (context.packageName == "com.tencent.tim") "com.tencent.tim" else "com.tencent.mobileqq"
        context.packageManager.getPackageInfo(packageName, 0).versionName.orEmpty().take(48)
    }.getOrDefault("")

    /** Manual, per-action bubble-library backup. This never runs automatically. */
    private fun ensureBubbleBackupToken(config: ConfigManager): String {
        val account = runCatching {
            val longUin = AppRuntimeHelper.getLongAccountUin()
            if (longUin >= 1000L) longUin else AppRuntimeHelper.getAccount()?.trim()?.toLongOrNull() ?: -1L
        }.getOrDefault(-1L)
        return ensureClientToken(config, account, "online")
    }

    /** Manual bubble backup upload. It waits for first-time device binding instead of failing early. */
    @JvmStatic
    fun uploadBubbleBackup(json: String, callback: (Boolean, String) -> Unit) {
        if (!isEnabled()) { callback(false, "请先在云端设置中启用云端授权"); return }
        val config = ConfigManager.getDefaultConfig()
        Thread({
            try {
                val token = ensureBubbleBackupToken(config)
                val root = JSONObject(json)
                val bubbles = root.optJSONArray("bubbles") ?: throw IOException("气泡备份格式无效")
                if (bubbles.length() == 0) throw IOException("本地气泡库为空，已阻止空数据覆盖云端备份")
                val response = postJson(
                    configuredBaseUrl() + "/api.php?action=bubble_backup_upload",
                    token, JSONObject().put("bubbles", bubbles)
                        .put("device_model", currentDeviceModel())
                        .put("qq_version", currentQqVersion())
                )
                main.post { callback(true, "已上传 " + response.optInt("count") + " 个气泡") }
            } catch (error: Throwable) {
                val message = error.message ?: "上传失败"
                config.edit().putString(KEY_SYNC_ERROR, message.take(120)).apply()
                main.post { callback(false, message) }
            }
        }, "TNT-Bubble-Upload").start()
    }

    /** Download is user-triggered; the returned list is merged by the caller. */
    @JvmStatic
    fun downloadBubbleBackup(callback: (Boolean, String, String) -> Unit) {
        if (!isEnabled()) { callback(false, "", "请先在云端设置中启用云端授权"); return }
        val config = ConfigManager.getDefaultConfig()
        Thread({
            try {
                val token = ensureBubbleBackupToken(config)
                val connection = (URL(configuredBaseUrl() + "/api.php?action=bubble_backup_download").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 10000
                    readTimeout = 15000
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("Authorization", "Bearer " + token)
                }
                val result = try {
                    val code = connection.responseCode
                    val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                    val body = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val json = JSONObject(body)
                    if (code !in 200..299 || !json.optBoolean("ok", false)) {
                        val reason = json.optString("error").ifBlank { "HTTP " + code }
                        if (code == 401 || code == 403) throw IOException(reason + "；请确认云端设备验证状态")
                        throw IOException(reason)
                    }
                    json
                } finally {
                    connection.disconnect()
                }
                val bubbles = result.optJSONObject("backup")?.optJSONArray("bubbles")
                    ?: result.optJSONArray("bubbles")
                    ?: result.optJSONObject("data")?.optJSONObject("backup")?.optJSONArray("bubbles")
                    ?: org.json.JSONArray()
                val payload = JSONObject().put("format", "TNT-BUBBLES").put("version", 1).put("bubbles", bubbles).toString()
                main.post { callback(true, payload, "云端有 " + bubbles.length() + " 个气泡") }
            } catch (error: Throwable) {
                val message = error.message ?: "下载失败"
                config.edit().putString(KEY_SYNC_ERROR, message.take(120)).apply()
                main.post { callback(false, "", message) }
            }
        }, "TNT-Bubble-Download").start()
    }

    /** Manual font-library backup. QQ font IDs and local TTF/OTF bytes share one QQ-owned archive. */
    @JvmStatic
    fun uploadFontBackup(json: String, callback: (Boolean, String) -> Unit) {
        if (!isEnabled()) { callback(false, "请先在云端设置中启用云端授权"); return }
        val config = ConfigManager.getDefaultConfig()
        Thread({
            try {
                val token = ensureBubbleBackupToken(config)
                val root = JSONObject(json)
                val fonts = root.optJSONArray("fonts") ?: throw IOException("字体备份格式无效")
                if (fonts.length() == 0) throw IOException("本地字体库为空，已阻止空数据覆盖云端备份")
                val response = postJson(
                    configuredBaseUrl() + "/api.php?action=font_backup_upload",
                    token, JSONObject().put("fonts", fonts)
                        .put("device_model", currentDeviceModel())
                        .put("qq_version", currentQqVersion())
                )
                main.post { callback(true, "已上传/合并 ${response.optInt("count")} 条字体记录（文件 ${response.optInt("bytes")} B）") }
            } catch (error: Throwable) {
                val message = error.message ?: "字体上传失败"
                config.edit().putString(KEY_SYNC_ERROR, message.take(120)).apply()
                main.post { callback(false, message) }
            }
        }, "TNT-Font-Upload").start()
    }

    /** Download is user-triggered; local metadata and font files are merged by stable ID. */
    @JvmStatic
    fun downloadFontBackup(callback: (Boolean, String, String) -> Unit) {
        if (!isEnabled()) { callback(false, "", "请先在云端设置中启用云端授权"); return }
        val config = ConfigManager.getDefaultConfig()
        Thread({
            try {
                val token = ensureBubbleBackupToken(config)
                val connection = (URL(configuredBaseUrl() + "/api.php?action=font_backup_download").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 15000
                    readTimeout = 45000
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("Authorization", "Bearer " + token)
                }
                val result = try {
                    val code = connection.responseCode
                    val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                    val body = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                    val json = JSONObject(body)
                    if (code !in 200..299 || !json.optBoolean("ok", false)) {
                        val reason = json.optString("error").ifBlank { "HTTP " + code }
                        if (code == 401 || code == 403) throw IOException(reason + "；请确认云端设备绑定状态")
                        throw IOException(reason)
                    }
                    json
                } finally {
                    connection.disconnect()
                }
                val fonts = result.optJSONObject("backup")?.optJSONArray("fonts")
                    ?: result.optJSONArray("fonts")
                    ?: result.optJSONObject("data")?.optJSONObject("backup")?.optJSONArray("fonts")
                    ?: org.json.JSONArray()
                val payload = JSONObject().put("format", "TNT-FONTS").put("version", 1)
                    .put("fonts", fonts).toString()
                main.post { callback(true, payload, "云端有 " + fonts.length() + " 条字体记录") }
            } catch (error: Throwable) {
                val message = error.message ?: "字体下载失败"
                config.edit().putString(KEY_SYNC_ERROR, message.take(120)).apply()
                main.post { callback(false, "", message) }
            }
        }, "TNT-Font-Download").start()
    }

    private fun getJson(endpoint: String): JSONObject {
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10000
            readTimeout = 12000
            instanceFollowRedirects = true
            setRequestProperty("Accept", "application/json")
        }
        return try {
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            if (code !in 200..299) throw IOException("HTTP " + code + " · " + text.take(180))
            JSONObject(text)
        } finally {
            connection.disconnect()
        }
    }

    private fun postJson(endpoint: String, token: String?, payload: JSONObject): JSONObject {
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            // Bubble backups may contain hundreds of entries; avoid failing on a slow mobile connection.
            connectTimeout = 15000
            readTimeout = 20000
            doOutput = true
            instanceFollowRedirects = true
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
                throw IOException(result.optString("error").ifBlank { "HTTP " + code } + if (text.isNotBlank()) " · " + text.take(160) else "")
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
