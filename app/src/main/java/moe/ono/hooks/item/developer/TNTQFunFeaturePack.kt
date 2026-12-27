package moe.ono.hooks.item.developer

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import moe.ono.bridge.ntapi.ChatTypeConstants
import moe.ono.config.ConfigManager
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.Logger
import moe.ono.util.Session
import java.lang.ref.WeakReference
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

@HookItem(
    path = "抓取区/圣诞互动场景",
    description = "群聊圣诞装饰、雪景、主题场景、摇一摇粒子效果和场景参数。"
)
class TNTChristmasSceneFeature : BaseClickableFunctionHookItem() {
    override fun alwaysRun(): Boolean = true
    override fun entry(classLoader: ClassLoader) = TNTOriginalInteractiveRuntime.install(classLoader)
    override fun onClick(context: Context) = TNTInteractiveFeatureSettings.show(context, "christmas")
}

@HookItem(
    path = "抓取区/群友头像篮球",
    description = "使用当前群成员或已标记头像作为演员，摇一摇触发篮球动作。"
)
class TNTGroupBasketballFeature : BaseClickableFunctionHookItem() {
    override fun alwaysRun(): Boolean = true
    override fun entry(classLoader: ClassLoader) = TNTOriginalInteractiveRuntime.install(classLoader)
    override fun onClick(context: Context) = TNTInteractiveFeatureSettings.show(context, "basketball")
}

internal object TNTInteractiveFeatureSettings {
    private const val CHRISTMAS = "tnt.qfun.christmas.enabled"
    private const val SCENE = "tnt.qfun.christmas.scene"
    private const val SIZE = "tnt.qfun.christmas.size"
    private const val LOOP = "tnt.qfun.christmas.loop"
    private const val SOUND = "tnt.qfun.christmas.sound"
    private const val SHAKE = "tnt.qfun.christmas.shake"
    private const val BASKETBALL_SHAKE = "tnt.qfun.basketball.shake"
    private val sceneNames = listOf("鎏金圣诞树", "极光星河", "圣诞贺卡", "冰雪阶梯", "星夜雪景")

    fun show(context: Context, section: String) {
        val cfg = ConfigManager.getDefaultConfig()
        var scene = cfg.getIntOrDefault(SCENE, 0).coerceIn(0, sceneNames.lastIndex)
        var size = cfg.getIntOrDefault(SIZE, 152).coerceIn(80, 240)
        var basketballSpeed = cfg.getIntOrDefault("tnt.qfun.basketball.speed", 100).coerceIn(20, 200)
        var basketballSource = cfg.getIntOrDefault("tnt.qfun.basketball.source", 0).coerceIn(0, 1)
        val christmas = CheckBox(context).apply {
            text = "开启圣诞互动场景"
            setTextColor(TNTColors.ink)
            isChecked = cfg.getBooleanOrDefault(CHRISTMAS, false)
        }
        val loop = CheckBox(context).apply {
            text = "持续循环飘雪"
            setTextColor(TNTColors.ink)
            isChecked = cfg.getBooleanOrDefault(LOOP, false)
        }
        val sound = CheckBox(context).apply {
            text = "摇一摇时播放已选择的触摸音乐"
            setTextColor(TNTColors.ink)
            isChecked = cfg.getBooleanOrDefault(SOUND, false)
        }
        val shake = CheckBox(context).apply {
            text = "摇一摇触发圣诞粒子爆发"
            setTextColor(TNTColors.ink)
            isChecked = cfg.getBooleanOrDefault(SHAKE, true)
        }
        val basketball = CheckBox(context).apply {
            text = "摇一摇触发群友头像篮球动作"
            setTextColor(TNTColors.ink)
            isChecked = cfg.getBooleanOrDefault(BASKETBALL_SHAKE, false)
        }
        val sceneLabel = TNTUi.label(context, "场景：" + sceneNames[scene], 13f, TNTColors.textSecondary)
        val sizeLabel = TNTUi.label(context, "场景尺寸：" + size + " dp", 13f, TNTColors.textSecondary)
        val sceneGroup = RadioGroup(context).apply {
            orientation = RadioGroup.VERTICAL
            sceneNames.forEachIndexed { index, name ->
                addView(RadioButton(context).apply {
                    id = 4100 + index
                    text = name
                    setTextColor(TNTColors.ink)
                    isChecked = index == scene
                })
            }
            setOnCheckedChangeListener { _, checked ->
                scene = (checked - 4100).coerceIn(0, sceneNames.lastIndex)
                sceneLabel.text = "场景：" + sceneNames[scene]
            }
        }
        val sizeSeek = SeekBar(context).apply {
            max = 160
            progress = size - 80
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                    size = progress + 80
                    sizeLabel.text = "场景尺寸：" + size + " dp"
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 16), dp(context, 10), dp(context, 16), dp(context, 10))
            background = TNTUi.rounded(context, TNTColors.paper, TNTColors.paperLine, 20)
        }
        fun sectionCard(title: String, subtitle: String? = null): LinearLayout {
            val card = TNTUi.sectionCard(context, 13)
            card.addView(TNTUi.label(context, title, 14f, TNTColors.ink, true))
            if (!subtitle.isNullOrBlank()) {
                card.addView(TNTUi.label(context, subtitle, 11f, TNTColors.textMuted).apply {
                    setPadding(0, dp(context, 4), 0, dp(context, 6))
                })
            }
            panel.addView(card, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(context, 10)
            })
            return card
        }
        if (section != "basketball") {
            val sceneCard = sectionCard("WINTER SCENE  /  圣诞互动", "只在群聊页面绘制透明装饰层，不拦截 QQ 点击、滑动或输入。")
            sceneCard.addView(christmas)
            sceneCard.addView(sceneLabel)
            sceneCard.addView(sceneGroup)
            sceneCard.addView(sizeLabel)
            sceneCard.addView(sizeSeek)
            sceneCard.addView(loop)
            sceneCard.addView(shake)
            sceneCard.addView(sound)
            sceneCard.addView(Button(context).apply {
                text = "预览圣诞互动效果"
                TNTUi.styleButton(context, this)
                setOnClickListener {
                    val activity = moe.ono.util.ContextUtils.getCurrentActivity()
                    val peer = runCatching { Session.getCurrentPeerID() }.getOrDefault("")
                    if (activity != null && peer.isNotBlank()) {
                        TNTSeasonalInteractionRuntime.previewChristmas(context)
                    } else {
                        Toast.makeText(context, "请先进入 QQ 群聊页面", Toast.LENGTH_SHORT).show()
                    }
                }
            })
        }
        if (section != "christmas") {
            val basketballCard = sectionCard("HOOPS  /  群友篮球动作", "接入原版 Hoops 引擎，使用已标记群友名单；不会自动点赞、邀请或加群。")
            basketballCard.addView(basketball)
            val basketballSourceLabel = TNTUi.label(context,
                "演员来源：" + if (basketballSource == 0) "当前群成员" else "标记群友名单混合",
                13f, TNTColors.textSecondary)
            val basketballSourceGroup = RadioGroup(context).apply {
                orientation = RadioGroup.VERTICAL
                addView(RadioButton(context).apply {
                    id = 5200
                    text = "当前群成员"
                    setTextColor(TNTColors.ink)
                    isChecked = basketballSource == 0
                })
                addView(RadioButton(context).apply {
                    id = 5201
                    text = "标记群友名单混合"
                    setTextColor(TNTColors.ink)
                    isChecked = basketballSource == 1
                })
                setOnCheckedChangeListener { _, checked ->
                    basketballSource = if (checked == 5201) 1 else 0
                    basketballSourceLabel.text = "演员来源：" +
                        if (basketballSource == 0) "当前群成员" else "标记群友名单混合"
                }
            }
            val basketballSpeedLabel = TNTUi.label(context,
                "动作速度：${basketballSpeed}%", 13f, TNTColors.textSecondary)
            val basketballSpeedSeek = SeekBar(context).apply {
                max = 180
                progress = basketballSpeed - 20
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                        basketballSpeed = progress + 20
                        basketballSpeedLabel.text = "动作速度：${basketballSpeed}%"
                    }
                    override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                    override fun onStopTrackingTouch(bar: SeekBar?) = Unit
                })
            }
            basketballCard.addView(basketballSourceLabel)
            basketballCard.addView(basketballSourceGroup)
            basketballCard.addView(basketballSpeedLabel)
            basketballCard.addView(basketballSpeedSeek)
            basketballCard.addView(Button(context).apply {
                text = "预览篮球动作效果"
                TNTUi.styleButton(context, this)
                setOnClickListener {
                    val activity = moe.ono.util.ContextUtils.getCurrentActivity()
                    val peer = runCatching { Session.getCurrentPeerID() }.getOrDefault("")
                    if (activity != null && peer.isNotBlank()) {
                        TNTSeasonalInteractionRuntime.previewBasketball(context)
                    } else {
                        Toast.makeText(context, "请先进入 QQ 群聊页面", Toast.LENGTH_SHORT).show()
                    }
                }
            })
            basketballCard.addView(Button(context).apply {
                text = "头像演员与动作参数"
                TNTUi.styleButton(context, this)
                setOnClickListener { TNTMarkedUsers.showAvatarMotionSettings(context) }
            })
            panel.addView(TNTUi.label(context,
                "说明：篮球动作需要先在「标记用户」中缓存群友头像。摇一摇检测仅在 QQ 群聊页面启用，带冷却时间，不会发送消息或点赞。",
                11f, TNTColors.textMuted).apply { setPadding(dp(context, 4), dp(context, 2), dp(context, 4), dp(context, 8)) })
        }
        AlertDialog.Builder(context)
            .setTitle(if (section == "christmas") "TNT · 圣诞互动场景" else "TNT · 群友头像篮球")
            .setView(ScrollView(context).apply { addView(panel) })
            .setPositiveButton("保存并应用") { _, _ ->
                cfg.edit()
                    .putBoolean(CHRISTMAS, christmas.isChecked)
                    .putInt(SCENE, scene)
                    .putInt(SIZE, size)
                    .putBoolean(LOOP, loop.isChecked)
                    .putBoolean(SOUND, sound.isChecked)
                    .putBoolean(SHAKE, shake.isChecked)
                    .putBoolean(BASKETBALL_SHAKE, basketball.isChecked)
                    .putInt("tnt.qfun.basketball.speed", basketballSpeed)
                    .putInt("tnt.qfun.basketball.source", basketballSource)
                    .apply()
                TNTSeasonalInteractionRuntime.refresh(context)
                Toast.makeText(context, "互动效果设置已保存，并应用到当前 QQ 页面", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("关闭", null)
            .showTNTStarfield(context)
    }

    private fun dp(context: Context, value: Int) =
        (value * context.resources.displayMetrics.density + .5f).toInt()
}

private object TNTSeasonalInteractionRuntime {
    fun refresh(context: Context) = TNTOriginalInteractiveRuntime.refresh(context)
    fun previewChristmas(context: Context) = TNTOriginalInteractiveRuntime.previewChristmas(context)
    fun previewBasketball(context: Context) = TNTOriginalInteractiveRuntime.previewBasketball(context)
}
