package moe.ono.hooks.item.developer

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.SystemClock
import android.view.View
import android.view.animation.OvershootInterpolator
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.RadioButton
import android.widget.SeekBar
import android.widget.Toast
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import com.tencent.qqnt.kernel.nativeinterface.MsgRecord
import moe.ono.config.ConfigManager
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.hooks.base.api.QQMessageViewListener
import moe.ono.util.Logger
import moe.ono.util.Session
import java.util.WeakHashMap

private object TNTChatCompressionRuntime : QQMessageViewListener.OnChatViewUpdateListener {
    const val KEY_ENABLED = "tnt.chat.compression.enabled"
    const val KEY_AXIS = "tnt.chat.compression.axis"
    const val KEY_DURATION = "tnt.chat.compression.duration"
    const val KEY_MUSIC = "tnt.chat.compression.music"
    private val lastAnimated = WeakHashMap<View, Pair<Long, Long>>()
    private val lastMusicActivity = WeakHashMap<Activity, Boolean>()

    override fun onViewUpdateAfter(msgItemView: View, msgRecord: Any) {
        val record = msgRecord as? MsgRecord ?: return
        val cfg = ConfigManager.getDefaultConfig()
        if (!cfg.getBooleanOrDefault(KEY_ENABLED, false)) return
        val sequence = runCatching { record.msgSeq }.getOrDefault(0L)
        msgItemView.post {
            if (!msgItemView.isAttachedToWindow || msgItemView.width <= 0 || msgItemView.height <= 0) return@post
            val now = SystemClock.uptimeMillis()
            synchronized(lastAnimated) {
                val previous = lastAnimated[msgItemView]
                if (sequence != 0L && previous?.first == sequence) return@post
                if (sequence == 0L && previous != null && now - previous.second < 900L) return@post
                lastAnimated[msgItemView] = sequence to now
            }
            val axis = cfg.getIntOrDefault(KEY_AXIS, 0).coerceIn(0, 2)
            val duration = cfg.getIntOrDefault(KEY_DURATION, 300).coerceIn(120, 1200).toLong()
            val originalX = msgItemView.scaleX
            val originalY = msgItemView.scaleY
            msgItemView.pivotX = msgItemView.width / 2f
            msgItemView.pivotY = msgItemView.height / 2f
            msgItemView.animate().cancel()
            when (axis) {
                1 -> { msgItemView.scaleX = originalX * .76f; msgItemView.scaleY = originalY * 1.08f }
                2 -> { msgItemView.scaleX = originalX * 1.08f; msgItemView.scaleY = originalY * .70f }
                else -> { msgItemView.scaleX = originalX * .78f; msgItemView.scaleY = originalY * .78f }
            }
            msgItemView.animate()
                .scaleX(originalX)
                .scaleY(originalY)
                .setDuration(duration)
                .setInterpolator(OvershootInterpolator(1.45f))
                .withEndAction {
                    msgItemView.scaleX = originalX
                    msgItemView.scaleY = originalY
                }
                .start()
        }
    }

    fun onActivityResumed(activity: Activity, featureEnabled: Boolean) {
        val cfg = ConfigManager.getDefaultConfig()
        if (!featureEnabled || !cfg.getBooleanOrDefault(KEY_MUSIC, false) || !isChatActivity(activity)) {
            if (lastMusicActivity.remove(activity) != null) TNTTouchVisualEnhancements.stopBackgroundMusic()
            return
        }
        lastMusicActivity[activity] = true
        TNTTouchVisualEnhancements.startBackgroundMusic(activity)
    }

    fun onActivityPaused(activity: Activity) {
        if (lastMusicActivity.remove(activity) != null) TNTTouchVisualEnhancements.stopBackgroundMusic()
    }

    private fun isChatActivity(activity: Activity): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return false
        if (activity.packageName != "com.tencent.mobileqq" && activity.packageName != "com.tencent.tim") return false
        val name = activity.javaClass.name.lowercase()
        return (name.contains("aio") || name.contains("chat") || name.contains("conversation")) &&
            runCatching { Session.getCurrentPeerID().isNotBlank() }.getOrDefault(false)
    }
}

@HookItem(
    path = "抓取区/消息压扁特效",
    description = "聊天消息气泡弹性压缩动效；支持水平、垂直和双向压缩，并可在进入聊天页时循环播放自定义音乐。"
)
class TNTChatCompressionFeature : BaseSwitchFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) {
        QQMessageViewListener.addMessageViewUpdateListener(this, TNTChatCompressionRuntime)
        if (hooksInstalled) return
        synchronized(TNTChatCompressionFeature::class.java) {
            if (hooksInstalled) return
            runCatching {
                XposedBridge.hookAllMethods(Activity::class.java, "onResume", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        TNTChatCompressionRuntime.onActivityResumed(activity, this@TNTChatCompressionFeature.isEnabled())
                    }
                })
                XposedBridge.hookAllMethods(Activity::class.java, "onPause", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        TNTChatCompressionRuntime.onActivityPaused(activity)
                    }
                })
                hooksInstalled = true
            }.onFailure { Logger.e("TNT chat compression hooks failed", it) }
        }
    }

    companion object {
        @Volatile private var hooksInstalled = false
    }
}

@HookItem(
    path = "抓取区/消息压扁设置",
    description = "设置消息压缩方向、弹性时长和聊天背景音乐。背景音乐需先在触摸特效设置里选择音频。"
)
class TNTChatCompressionSettings : BaseClickableFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) = Unit

    override fun onClick(context: Context) {
        val cfg = ConfigManager.getDefaultConfig()
        var enabled = cfg.getBooleanOrDefault(TNTChatCompressionRuntime.KEY_ENABLED, false)
        var music = cfg.getBooleanOrDefault(TNTChatCompressionRuntime.KEY_MUSIC, false)
        var axis = cfg.getIntOrDefault(TNTChatCompressionRuntime.KEY_AXIS, 0).coerceIn(0, 2)
        var duration = cfg.getIntOrDefault(TNTChatCompressionRuntime.KEY_DURATION, 300).coerceIn(120, 1200)
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 18), dp(context, 8), dp(context, 18), dp(context, 4))
        }
        val compressionToggle = CheckBox(context).apply {
            text = "开启消息压扁动效"
            isChecked = enabled
        }
        val musicToggle = CheckBox(context).apply {
            text = "进入聊天页时循环播放已选择的音乐"
            isChecked = music
        }
        panel.addView(compressionToggle)
        panel.addView(musicToggle)
        panel.addView(TNTUi.label(context, "压缩方向", 13f, TNTColors.ink, true))
        val axisGroup = RadioGroup(context).apply {
            orientation = RadioGroup.VERTICAL
            val names = listOf("水平与垂直", "左右挤压", "上下挤压")
            names.forEachIndexed { index, label ->
                addView(RadioButton(context).apply {
                    id = 6100 + index
                    text = label
                    setTextColor(TNTColors.ink)
                    isChecked = axis == index
                })
            }
            setOnCheckedChangeListener { _, checked -> axis = (checked - 6100).coerceIn(0, 2) }
        }
        panel.addView(axisGroup)
        val durationLabel = TNTUi.label(context, "弹性时长：${duration}ms", 12f, TNTColors.textSecondary)
        panel.addView(durationLabel)
        panel.addView(SeekBar(context).apply {
            max = 1080
            progress = duration - 120
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    duration = value + 120
                    durationLabel.text = "弹性时长：${duration}ms"
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        })
        panel.addView(TNTUi.label(
            context,
            "说明：背景音乐会在进入 QQ 聊天页时循环播放，离开聊天页后停止。请先在「触摸特效设置」中选择音乐文件。",
            11f, TNTColors.textMuted
        ))
        AlertDialog.Builder(context)
            .setTitle("TNT · 消息压扁")
            .setView(panel)
            .setPositiveButton("保存") { _, _ ->
                enabled = compressionToggle.isChecked
                music = musicToggle.isChecked
                cfg.edit()
                    .putBoolean(TNTChatCompressionRuntime.KEY_ENABLED, enabled)
                    .putBoolean(TNTChatCompressionRuntime.KEY_MUSIC, music)
                    .putInt(TNTChatCompressionRuntime.KEY_AXIS, axis)
                    .putInt(TNTChatCompressionRuntime.KEY_DURATION, duration)
                    .apply()
                Toast.makeText(context, "消息压扁设置已保存", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("取消", null)
            .showTNTStarfield(context)
    }

    private fun dp(context: Context, value: Int) =
        (value * context.resources.displayMetrics.density + .5f).toInt()
}
