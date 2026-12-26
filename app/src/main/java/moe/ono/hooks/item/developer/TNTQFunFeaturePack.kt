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
    override fun entry(classLoader: ClassLoader) = Unit
    override fun onClick(context: Context) = TNTInteractiveFeatureSettings.show(context, "christmas")
}

@HookItem(
    path = "抓取区/群友头像篮球",
    description = "使用当前群成员或已标记头像作为演员，摇一摇触发篮球动作。"
)
class TNTGroupBasketballFeature : BaseClickableFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) = Unit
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
                text = "打开原版圣诞互动场景"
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
                text = "打开原版篮球动作面板"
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
            .show()
    }

    private fun dp(context: Context, value: Int) =
        (value * context.resources.displayMetrics.density + .5f).toInt()
}

private object TNTSeasonalInteractionRuntime {
    private const val CHRISTMAS = "tnt.qfun.christmas.enabled"
    private const val SHAKE = "tnt.qfun.christmas.shake"
    private const val BASKETBALL_SHAKE = "tnt.qfun.basketball.shake"
    private const val TAG = "tnt.qfun.christmas.overlay"
    private const val BASKETBALL_TAG = "tnt.native.basketball.overlay"
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var application: Application? = null
    @Volatile private var callbacksInstalled = false
    @Volatile private var activeActivity = WeakReference<Activity>(null)
    private var sensorManager: SensorManager? = null
    private var accelerometer: Sensor? = null
    private var lastMagnitude = 0f
    private var lastShakeAt = 0L

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val x = event.values.getOrNull(0) ?: return
            val y = event.values.getOrNull(1) ?: return
            val z = event.values.getOrNull(2) ?: return
            val magnitude = kotlin.math.sqrt(x * x + y * y + z * z)
            val delta = abs(magnitude - lastMagnitude)
            lastMagnitude = magnitude
            val now = SystemClock.uptimeMillis()
            if (delta < 5.2f || now - lastShakeAt < 1400L) return
            lastShakeAt = now
            main.post { onShake() }
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }

    private val lifecycle = object : Application.ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) {
            handleResumed(activity)
        }
        override fun onActivityPaused(activity: Activity) {
            removeOverlay(activity)
            removeBasketballOverlay(activity)
            if (activeActivity.get() === activity) {
                activeActivity.clear()
                unregisterSensor()
            }
        }
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) {
            removeOverlay(activity)
            removeBasketballOverlay(activity)
        }
    }

    fun refresh(context: Context) {
        val app = context.applicationContext as? Application ?: return
        val enabled = anyFeatureEnabled()
        if (enabled && !callbacksInstalled) {
            synchronized(this) {
                if (!callbacksInstalled) {
                    application = app
                    runCatching { app.registerActivityLifecycleCallbacks(lifecycle) }
                        .onSuccess { callbacksInstalled = true }
                        .onFailure { Logger.w("TNT QFun lifecycle registration failed: " + it.javaClass.simpleName) }
                }
            }
        } else if (!enabled && callbacksInstalled) {
            synchronized(this) {
                runCatching { application?.unregisterActivityLifecycleCallbacks(lifecycle) }
                callbacksInstalled = false
                application = null
                val active = activeActivity.get()
                active?.let(::removeOverlay)
                active?.let(::removeBasketballOverlay)
                activeActivity.clear()
                unregisterSensor()
            }
        }
        if (enabled) {
            val current = runCatching { moe.ono.util.ContextUtils.getCurrentActivity() }.getOrNull()
            if (current != null) handleResumed(current)
        }
    }

    private fun anyFeatureEnabled(): Boolean = runCatching {
        val cfg = ConfigManager.getDefaultConfig()
        cfg.getBooleanOrDefault(CHRISTMAS, false) || cfg.getBooleanOrDefault(BASKETBALL_SHAKE, false)
    }.getOrDefault(false)

    private fun isGroupChat(): Boolean = runCatching {
        Session.getCurrentChatType() == ChatTypeConstants.GROUP &&
            Session.getCurrentPeerID().matches(Regex("[1-9][0-9]{4,14}"))
    }.getOrDefault(false)

    fun previewChristmas(context: Context) {
        val activity = runCatching { moe.ono.util.ContextUtils.getCurrentActivity() }.getOrNull()
        if (activity == null || !isGroupChat()) {
            Toast.makeText(context, "请先进入 QQ 群聊页面", Toast.LENGTH_SHORT).show()
            return
        }
        attachOverlay(activity)
        val root = activity.findViewById<ViewGroup>(android.R.id.content)
        if (root != null) root.post { root.findViewWithTag<ChristmasOverlay>(TAG)?.trigger() }
    }

    fun previewBasketball(context: Context) {
        val activity = runCatching { moe.ono.util.ContextUtils.getCurrentActivity() }.getOrNull()
        if (activity == null || !isGroupChat()) {
            Toast.makeText(context, "请先进入 QQ 群聊页面", Toast.LENGTH_SHORT).show()
            return
        }
        showBasketballOverlay(activity)
    }

    private fun showBasketballOverlay(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed || !isGroupChat()) return
        val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
        removeBasketballOverlay(activity)
        val actors = runCatching { TNTMarkedUsers.snapshotAvatarActors(8) }.getOrDefault(emptyList())
        val speed = ConfigManager.getDefaultConfig()
            .getIntOrDefault("tnt.qfun.basketball.speed", 100).coerceIn(20, 200)
        lateinit var overlay: BasketballOverlay
        overlay = BasketballOverlay(activity, actors, speed) {
            if (overlay.parent === root) root.removeView(overlay)
            overlay.release()
        }.apply {
            tag = BASKETBALL_TAG
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        root.addView(overlay, ViewGroup.LayoutParams(-1, -1))
        overlay.start()
        if (actors.isEmpty()) {
            Toast.makeText(activity, "当前没有缓存的群友头像，先到「标记用户」缓存头像后即可显示真人头像演员", Toast.LENGTH_LONG).show()
        }
    }

    private fun removeBasketballOverlay(activity: Activity) {
        runCatching {
            val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
            val view = root.findViewWithTag<View>(BASKETBALL_TAG) ?: return
            (view as? BasketballOverlay)?.release()
            root.removeView(view)
        }
    }


    private fun handleResumed(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed || !isGroupChat()) {
            removeOverlay(activity)
            removeBasketballOverlay(activity)
            if (activeActivity.get() === activity) unregisterSensor()
            return
        }
        activeActivity = WeakReference(activity)
        val cfg = ConfigManager.getDefaultConfig()
        if (cfg.getBooleanOrDefault(CHRISTMAS, false)) attachOverlay(activity) else removeOverlay(activity)
        val wantsShake = (cfg.getBooleanOrDefault(SHAKE, true) &&
            cfg.getBooleanOrDefault(CHRISTMAS, false)) ||
            cfg.getBooleanOrDefault(BASKETBALL_SHAKE, false)
        if (wantsShake) registerSensor(activity) else unregisterSensor()
    }

    private fun attachOverlay(activity: Activity) {
        runCatching {
            val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
            val existing = root.findViewWithTag<ChristmasOverlay>(TAG)
            if (existing != null) {
                existing.invalidate()
                return
            }
            val overlay = ChristmasOverlay(activity).apply {
                tag = TAG
                isClickable = false
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            root.addView(overlay, ViewGroup.LayoutParams(-1, -1))
        }.onFailure { Logger.w("TNT QFun Christmas overlay attach failed: " + it.javaClass.simpleName) }
    }

    private fun removeOverlay(activity: Activity) {
        runCatching {
            val root = activity.findViewById<ViewGroup>(android.R.id.content) ?: return
            root.findViewWithTag<View>(TAG)?.let { root.removeView(it) }
        }
    }

    private fun registerSensor(activity: Activity) {
        runCatching {
            val manager = activity.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return
            val sensor = manager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) ?: return
            if (sensorManager === manager && accelerometer === sensor) return
            unregisterSensor()
            sensorManager = manager
            accelerometer = sensor
            manager.registerListener(sensorListener, sensor, SensorManager.SENSOR_DELAY_UI, main)
        }.onFailure { Logger.w("TNT QFun shake listener failed: " + it.javaClass.simpleName) }
    }

    private fun unregisterSensor() {
        runCatching { sensorManager?.unregisterListener(sensorListener) }
        sensorManager = null
        accelerometer = null
        lastMagnitude = 0f
    }

    private fun onShake() {
        val activity = activeActivity.get() ?: return
        if (activity.isFinishing || activity.isDestroyed || !isGroupChat()) return
        val cfg = ConfigManager.getDefaultConfig()
        if (cfg.getBooleanOrDefault(CHRISTMAS, false) && cfg.getBooleanOrDefault(SHAKE, true)) {
            val root = activity.findViewById<ViewGroup>(android.R.id.content)
            root?.findViewWithTag<ChristmasOverlay>(TAG)?.trigger()
            if (cfg.getBooleanOrDefault("tnt.qfun.christmas.sound", false)) {
                runCatching { TNTTouchVisualEnhancements.playConfiguredMusic(activity) }
            }
        }
        if (cfg.getBooleanOrDefault(BASKETBALL_SHAKE, false)) {
            showBasketballOverlay(activity)
        }
    }
}

/**
 * Short-lived, non-interactive basketball scene. It uses the user's locally
 * cached marked avatars and releases every bitmap when the animation ends.
 */
private class BasketballOverlay(
    context: Context,
    private val actors: List<Pair<String, Bitmap>>,
    speedPercent: Int,
    private val onFinished: () -> Unit
) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var progress = 0f
    private var disposed = false
    private var finishSent = false
    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = (3000L * 100L / speedPercent.coerceIn(20, 200)).coerceIn(1500L, 9000L)
        interpolator = LinearInterpolator()
        addUpdateListener {
            progress = it.animatedValue as Float
            postInvalidateOnAnimation()
        }
        addListener(object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) = finish()
            override fun onAnimationCancel(animation: Animator) = finish()
        })
    }

    fun start() {
        if (!disposed) animator.start()
    }

    private fun finish() {
        if (finishSent) return
        finishSent = true
        post { onFinished() }
    }

    fun release() {
        if (disposed) return
        disposed = true
        runCatching { animator.cancel() }
        actors.forEach { (_, bitmap) -> runCatching { if (!bitmap.isRecycled) bitmap.recycle() } }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0 || disposed) return
        val d = resources.displayMetrics.density
        val w = width.toFloat()
        val h = height.toFloat()
        val panel = RectF(w * .055f, h * .22f, w * .945f, h * .75f)
        paint.style = Paint.Style.FILL
        paint.color = 0xC91A2440.toInt()
        canvas.drawRoundRect(panel, 24f * d, 24f * d, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.4f * d
        paint.color = 0x99B8E8FF.toInt()
        canvas.drawRoundRect(panel, 24f * d, 24f * d, paint)
        canvas.drawLine(panel.centerX(), panel.top + 12f * d, panel.centerX(), panel.bottom - 12f * d, paint)
        canvas.drawCircle(panel.centerX(), panel.centerY(), panel.width() * .13f, paint)
        paint.color = 0x55FFFFFF
        canvas.drawRect(panel.left + panel.width() * .08f, panel.top + panel.height() * .18f,
            panel.left + panel.width() * .30f, panel.bottom - panel.height() * .18f, paint)
        canvas.drawRect(panel.right - panel.width() * .30f, panel.top + panel.height() * .18f,
            panel.right - panel.width() * .08f, panel.bottom - panel.height() * .18f, paint)
        drawHoop(canvas, panel.right - 24f * d, panel.centerY(), d)

        val actorCount = actors.size.coerceIn(1, 4)
        for (index in 0 until actorCount) {
            val x = panel.left + panel.width() * (.19f + index * (0.62f / maxOf(1, actorCount - 1)))
            val bounce = kotlin.math.abs(sin((progress * 6.283f * 1.7f) + index * 1.1f))
            val y = panel.bottom - 55f * d - bounce * 34f * d
            val radius = 23f * d
            val actor = actors.getOrNull(index)
            if (actor != null) drawAvatar(canvas, actor.second, x, y, radius)
            else drawSilhouette(canvas, x, y, radius, d)
            paint.style = Paint.Style.FILL
            paint.color = 0xFFF7FAFF.toInt()
            paint.textSize = 10f * d
            paint.textAlign = Paint.Align.CENTER
            canvas.drawText(actor?.first?.take(8) ?: "PLAYER", x, y + radius + 14f * d, paint)
        }

        val ballProgress = (progress * 1.4f).coerceIn(0f, 1f)
        val ballX = panel.left + panel.width() * (.14f + .70f * ballProgress)
        val ballY = panel.centerY() - abs(sin(progress * 11f)) * panel.height() * .25f
        drawBall(canvas, ballX, ballY, 15f * d, d)

        paint.style = Paint.Style.FILL
        paint.color = 0xFFFFD978.toInt()
        paint.textAlign = Paint.Align.CENTER
        paint.typeface = android.graphics.Typeface.create("sans-serif-black", android.graphics.Typeface.BOLD)
        paint.textSize = 19f * d
        canvas.drawText("TNT  HOOPS", panel.centerX(), panel.top + 27f * d, paint)
        paint.typeface = android.graphics.Typeface.DEFAULT
        paint.textSize = 10f * d
        paint.color = 0xFFE6F3FF.toInt()
        canvas.drawText("SHAKE  TO  PLAY", panel.centerX(), panel.bottom - 15f * d, paint)
    }

    private fun drawHoop(canvas: Canvas, x: Float, y: Float, d: Float) {
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3f * d
        paint.color = 0xFFE8F4FF.toInt()
        canvas.drawLine(x - 7f * d, y - 56f * d, x - 7f * d, y + 18f * d, paint)
        canvas.drawLine(x - 7f * d, y - 56f * d, x + 20f * d, y - 56f * d, paint)
        paint.color = 0xFFFF8B52.toInt()
        canvas.drawArc(RectF(x - 26f * d, y - 2f * d, x + 9f * d, y + 12f * d), 0f, 180f, false, paint)
        paint.strokeWidth = 1.1f * d
        for (i in 0..4) {
            val offset = (-20f + i * 7f) * d
            canvas.drawLine(x + offset, y + 10f * d, x + offset * .55f, y + 31f * d, paint)
        }
    }

    private fun drawBall(canvas: Canvas, x: Float, y: Float, radius: Float, d: Float) {
        paint.style = Paint.Style.FILL
        paint.color = 0xFFFF8A2A.toInt()
        canvas.drawCircle(x, y, radius, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.5f * d
        paint.color = 0xFF6D2D14.toInt()
        canvas.drawCircle(x, y, radius, paint)
        canvas.drawArc(RectF(x - radius, y - radius * .36f, x + radius, y + radius * .36f), 180f, 180f, false, paint)
        canvas.drawArc(RectF(x - radius * .36f, y - radius, x + radius * .36f, y + radius), -90f, 180f, false, paint)
        canvas.drawLine(x - radius * .88f, y + radius * .52f, x + radius * .88f, y - radius * .52f, paint)
    }

    private fun drawAvatar(canvas: Canvas, bitmap: Bitmap, x: Float, y: Float, radius: Float) {
        val shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        val scale = maxOf(radius * 2f / bitmap.width, radius * 2f / bitmap.height)
        val matrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate(x - bitmap.width * scale / 2f, y - bitmap.height * scale / 2f)
        }
        shader.setLocalMatrix(matrix)
        paint.style = Paint.Style.FILL
        paint.shader = shader
        canvas.drawCircle(x, y, radius, paint)
        paint.shader = null
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 3f * resources.displayMetrics.density
        paint.color = 0xFFFFD978.toInt()
        canvas.drawCircle(x, y, radius, paint)
    }

    private fun drawSilhouette(canvas: Canvas, x: Float, y: Float, radius: Float, d: Float) {
        paint.style = Paint.Style.FILL
        paint.color = 0xFF6C83A8.toInt()
        canvas.drawCircle(x, y, radius, paint)
        paint.color = 0xFFE3ECF8.toInt()
        canvas.drawCircle(x, y - radius * .22f, radius * .30f, paint)
        paint.color = 0xFFE3ECF8.toInt()
        canvas.drawRoundRect(
            RectF(x - radius * .48f, y + radius * .12f, x + radius * .48f, y + radius * .8f),
            10f * d, 10f * d, paint
        )
    }
}

private class ChristmasOverlay(context: Context) : View(context) {
    private data class Snow(val x: Float, val y: Float, val radius: Float, val speed: Float, val phase: Float)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val snow = List(46) {
        Snow(Random.nextFloat(), Random.nextFloat(), 1.2f + Random.nextFloat() * 2.6f,
            18f + Random.nextFloat() * 42f, Random.nextFloat() * 6.28f)
    }
    private var burstUntil = 0L
    private val density = resources.displayMetrics.density.coerceAtLeast(1f)

    fun trigger() {
        burstUntil = SystemClock.uptimeMillis() + 2200L
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cfg = ConfigManager.getDefaultConfig()
        val scene = cfg.getIntOrDefault("tnt.qfun.christmas.scene", 0).coerceIn(0, 4)
        val size = cfg.getIntOrDefault("tnt.qfun.christmas.size", 152).coerceIn(80, 240) * density
        val loop = cfg.getBooleanOrDefault("tnt.qfun.christmas.loop", false)
        val now = SystemClock.uptimeMillis()
        val elapsed = now / 1000f
        val burst = now < burstUntil
        drawScene(canvas, scene, size, elapsed, burst)
        if (loop || burst) postInvalidateDelayed(32L)
    }

    private fun drawScene(canvas: Canvas, scene: Int, size: Float, time: Float, burst: Boolean) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val centerX = w * .82f
        val baseY = h * .34f
        val treeSize = size.coerceAtMost(minOf(w * .34f, h * .34f)).coerceAtLeast(56f * density)
        val left = centerX - treeSize * .46f
        val top = baseY - treeSize * .95f
        if (scene == 1) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3f * density
            paint.color = 0x6654D9FF
            for (i in 0..3) {
                val path = Path()
                path.moveTo(w * .50f, h * (.10f + i * .035f))
                path.cubicTo(w * .66f, h * (.02f + i * .04f), w * .78f, h * (.24f + i * .025f), w, h * (.11f + i * .045f))
                canvas.drawPath(path, paint)
            }
        } else if (scene == 2) {
            paint.style = Paint.Style.FILL
            paint.color = 0x55212E54
            canvas.drawRoundRect(RectF(left - 22f * density, top - 28f * density,
                centerX + treeSize * .52f, baseY + 22f * density), 18f * density, 18f * density, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1f * density
            paint.color = 0x99F4D99A.toInt()
            canvas.drawRoundRect(RectF(left - 22f * density, top - 28f * density,
                centerX + treeSize * .52f, baseY + 22f * density), 18f * density, 18f * density, paint)
        } else if (scene == 3) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f * density
            paint.color = 0x886FE7FF.toInt()
            for (i in 0..5) {
                val y = baseY + i * 8f * density
                canvas.drawLine(centerX - treeSize * .50f - i * 5f * density, y,
                    centerX + treeSize * .50f + i * 5f * density, y, paint)
            }
        }
        paint.style = Paint.Style.FILL
        paint.color = if (scene == 1) 0xFF2E9C9C.toInt() else 0xFF176B53.toInt()
        val tree = Path().apply {
            moveTo(centerX, top)
            lineTo(left, baseY)
            lineTo(centerX + treeSize * .46f, baseY)
            close()
        }
        canvas.drawPath(tree, paint)
        paint.color = if (scene == 1) 0xFF55BFC5.toInt() else 0xFF2D9B70.toInt()
        val middle = Path().apply {
            moveTo(centerX, top + treeSize * .25f)
            lineTo(left + treeSize * .10f, baseY - treeSize * .04f)
            lineTo(centerX + treeSize * .36f, baseY - treeSize * .04f)
            close()
        }
        canvas.drawPath(middle, paint)
        paint.color = if (scene == 1) 0xFF79D9E7.toInt() else 0xFF4CC18A.toInt()
        val upper = Path().apply {
            moveTo(centerX, top + treeSize * .06f)
            lineTo(centerX - treeSize * .28f, top + treeSize * .56f)
            lineTo(centerX + treeSize * .28f, top + treeSize * .56f)
            close()
        }
        canvas.drawPath(upper, paint)
        paint.color = 0xFF8B5A36.toInt()
        canvas.drawRect(centerX - treeSize * .07f, baseY - 2f * density,
            centerX + treeSize * .07f, baseY + treeSize * .16f, paint)
        val ornaments = listOf(0xFFFFD36E.toInt(), 0xFFFF7E91.toInt(), 0xFF7DE7FF.toInt(), 0xFFE9E2FF.toInt())
        for (i in 0..8) {
            val x = centerX + sin(time * 1.3f + i) * treeSize * .24f
            val y = top + treeSize * (.22f + (i % 4) * .15f)
            paint.color = ornaments[i % ornaments.size]
            canvas.drawCircle(x, y, (2.8f + if (burst) 1.8f else 0f) * density, paint)
        }
        paint.color = 0xFFFFE7A8.toInt()
        paint.textSize = 18f * density
        paint.textAlign = Paint.Align.CENTER
        canvas.drawText("✦", centerX, top - 4f * density, paint)
        paint.color = if (scene == 1) 0xFFBDEFFF.toInt() else 0xFFFFE7B5.toInt()
        paint.textSize = 10f * density
        canvas.drawText(if (scene == 3) "HAPPY NEW YEAR" else "MERRY CHRISTMAS",
            centerX, baseY + treeSize * .28f, paint)

        snow.forEach { flake ->
            val drift = sin(time * .9f + flake.phase) * 9f * density
            val y = ((flake.y * h + time * flake.speed * density) % (h + 16f * density))
            val x = (flake.x * w + drift).rem(w)
            paint.color = if (scene == 1) 0xDDADEFFF.toInt() else 0xDDF7FBFF.toInt()
            canvas.drawCircle(x, y, flake.radius * density, paint)
            if (burst) {
                paint.strokeWidth = 1f * density
                canvas.drawLine(x - 4f * density, y, x + 4f * density, y, paint)
                canvas.drawLine(x, y - 4f * density, x, y + 4f * density, paint)
            }
        }
    }
}
