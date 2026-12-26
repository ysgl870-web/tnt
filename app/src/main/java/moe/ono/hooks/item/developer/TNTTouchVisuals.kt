package moe.ono.hooks.item.developer

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import moe.ono.config.ConfigManager
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.Logger
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.hypot

@HookItem(
    path = "抓取区/触摸视觉特效",
    description = "触摸拖尾、点击脉冲和页面动效；只绘制视觉效果，不拦截点击或修改 QQ 控件。"
)
class TNTTouchVisuals : BaseSwitchFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) {
        if (installed) return
        synchronized(TNTTouchVisuals::class.java) {
            if (installed) return
            runCatching {
                XposedBridge.hookAllMethods(Activity::class.java, "dispatchTouchEvent", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        val event = param.args.firstOrNull() as? MotionEvent ?: return
                        if (!this@TNTTouchVisuals.isEnabled()) return
                        runCatching { TNTTouchOverlay.attach(activity).onMotion(event) }
                        runCatching { TNTTouchVisualEnhancements.onTouch(activity, event) }
                    }
                })
                // dispatchActivityResult is the framework entry point and still runs when
                // the concrete QQ Activity overrides onActivityResult.
                XposedBridge.hookAllMethods(Activity::class.java, "dispatchActivityResult", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        val request = param.args.getOrNull(1) as? Int ?: return
                        val result = param.args.getOrNull(2) as? Int ?: return
                        val data = param.args.getOrNull(3) as? android.content.Intent ?: return
                        if (result == Activity.RESULT_OK) TNTTouchVisualEnhancements.onActivityResult(activity, request, data)
                    }
                })
                XposedBridge.hookAllMethods(Activity::class.java, "onPostResume", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val activity = param.thisObject as? Activity ?: return
                        if (this@TNTTouchVisuals.isEnabled()) runCatching { TNTPageMotion.apply(activity) }
                    }
                })
                installed = true
                Logger.i("TNT touch visual hooks installed")
            }.onFailure { Logger.e("TNT touch visual hook install failed", it) }
        }
    }

    companion object {
        @Volatile private var installed = false
    }
}

@HookItem(
    path = "抓取区/触摸特效设置",
    description = "设置拖尾、点击脉冲、13 种页面动效和动效时长。"
)
class TNTTouchVisualsSettings : BaseClickableFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) = Unit
    override fun onClick(context: Context) = TNTTouchVisualSettingsDialog.show(context)
}

private object TNTTouchVisualSettingsDialog {
    private const val TRAIL = "tnt.touch.visual.trail"
    private const val PULSE = "tnt.touch.visual.pulse"
    private const val MOTION = "tnt.touch.visual.motion"
    private const val STYLE = "tnt.touch.visual.style"
    private const val DURATION = "tnt.touch.visual.duration"
    private const val POWER = "tnt.touch.visual.power"
    private const val RANGE = "tnt.touch.visual.range"
    private const val HIT = "tnt.touch.visual.hit"
    private const val DEEP = "tnt.touch.visual.deep"
    private const val CONTINUOUS = "tnt.touch.visual.continuous"
    private val styles = listOf(
        "helix" to "螺旋翻", "flip" to "上下翻", "fade" to "淡入", "zoom" to "缩放",
        "drop" to "下落", "slide" to "推拉", "rotate" to "旋转", "stretch" to "拉伸",
        "bounce" to "回弹", "glitch" to "故障", "swing" to "摇摆", "shake" to "抖动", "jiggle" to "摇晃"
    )

    fun show(context: Context) {
        val cfg = ConfigManager.getDefaultConfig()
        var trail = cfg.getBooleanOrDefault(TRAIL, true)
        var pulse = cfg.getBooleanOrDefault(PULSE, true)
        var motion = cfg.getBooleanOrDefault(MOTION, false)
        var hit = cfg.getBooleanOrDefault(HIT, true)
        var deep = cfg.getBooleanOrDefault(DEEP, false)
        var continuous = cfg.getBooleanOrDefault(CONTINUOUS, false)
        var style = cfg.getStringOrDefault(STYLE, "helix")
        var duration = cfg.getIntOrDefault(DURATION, 320).coerceIn(100, 1200)
        var power = cfg.getIntOrDefault(POWER, 60).coerceIn(10, 100)
        var range = cfg.getIntOrDefault(RANGE, 100).coerceIn(50, 300)
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 18), dp(context, 8), dp(context, 18), dp(context, 4))
        }
        fun toggle(label: String, checked: Boolean, onChanged: (Boolean) -> Unit) {
            panel.addView(android.widget.Switch(context).apply {
                text = label
                isChecked = checked
                textSize = 14f
                setPadding(0, dp(context, 7), 0, dp(context, 7))
                setOnCheckedChangeListener { _, value -> onChanged(value) }
            })
        }
        toggle("触摸拖尾", trail) { trail = it }
        toggle("点击脉冲", pulse) { pulse = it }
        toggle("页面进入动效", motion) { motion = it }
        toggle("控件受击效果（裂纹 + 血条）", hit) { hit = it }
        toggle("深度受击（同时标记触点下的嵌套控件）", deep) { deep = it }
        toggle("长按持续受击（按住后连续生成裂纹）", continuous) { continuous = it }
        panel.addView(android.widget.Button(context).apply {
            text = "选择拖尾自定义图片"
            isAllCaps = false
            setOnClickListener { TNTTouchVisualEnhancements.chooseImage(context) }
        })
        panel.addView(android.widget.Button(context).apply {
            text = "选择脉冲触发音乐"
            isAllCaps = false
            setOnClickListener { TNTTouchVisualEnhancements.chooseMusic(context) }
        })
        panel.addView(android.widget.Button(context).apply {
            text = "清除自定义图片 / 音乐"
            isAllCaps = false
            setOnClickListener { TNTTouchVisualEnhancements.clearAssets(context) }
        })
        val styleLabel = TextView(context).apply {
            text = "当前动效：" + (styles.firstOrNull { it.first == style }?.second ?: "螺旋翻")
            textSize = 13f
            setPadding(0, dp(context, 8), 0, dp(context, 4))
        }
        panel.addView(styleLabel)
        panel.addView(android.widget.Button(context).apply {
            text = "选择动效样式"
            isAllCaps = false
            setOnClickListener {
                AlertDialog.Builder(context).setTitle("页面动效")
                    .setSingleChoiceItems(styles.map { it.second }.toTypedArray(), styles.indexOfFirst { it.first == style }.coerceAtLeast(0)) { dialog, which ->
                        style = styles[which].first
                        styleLabel.text = "当前动效：" + styles[which].second
                        dialog.dismiss()
                    }.setNegativeButton("关闭", null).show()
            }
        })
        val durationLabel = TextView(context).apply { text = "动效时长：" + duration + "ms"; textSize = 13f }
        panel.addView(durationLabel)
        panel.addView(SeekBar(context).apply {
            max = 1100
            progress = duration - 100
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    duration = value + 100
                    durationLabel.text = "动效时长：" + duration + "ms"
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        })
        val powerLabel = TextView(context).apply { text = "点击威力：" + power + "%"; textSize = 13f }
        panel.addView(powerLabel)
        panel.addView(SeekBar(context).apply {
            max = 90
            progress = power - 10
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    power = value + 10
                    powerLabel.text = "点击威力：" + power + "%"
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        })
        val rangeLabel = TextView(context).apply { text = "反馈范围：" + range + "%"; textSize = 13f }
        panel.addView(rangeLabel)
        panel.addView(SeekBar(context).apply {
            max = 250
            progress = range - 50
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, value: Int, fromUser: Boolean) {
                    range = value + 50
                    rangeLabel.text = "反馈范围：" + range + "%"
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        })
        AlertDialog.Builder(context).setTitle("TNT · 触摸视觉特效")
            .setMessage("特效仅绘制在 QQ 页面上方，不会拦截按钮点击或修改控件。")
            .setView(panel)
            .setPositiveButton("保存") { _, _ ->
                cfg.edit().putBoolean(TRAIL, trail).putBoolean(PULSE, pulse)
                    .putBoolean(MOTION, motion).putBoolean(HIT, hit)
                    .putBoolean(DEEP, deep).putBoolean(CONTINUOUS, continuous)
                    .putString(STYLE, style).putInt(DURATION, duration)
                    .putInt(POWER, power).putInt(RANGE, range).apply()
                TNTTouchOverlay.refreshAll()
                Toast.makeText(context, "设置已保存", Toast.LENGTH_SHORT).show()
            }.setNegativeButton("取消", null).show()
    }

    private fun dp(context: Context, value: Int) = (value * context.resources.displayMetrics.density + .5f).toInt()
}

private object TNTTouchOverlay {
    private const val TRAIL = "tnt.touch.visual.trail"
    private const val PULSE = "tnt.touch.visual.pulse"
    private val views = WeakHashMap<Activity, WeakReference<TouchCanvas>>()

    @Synchronized fun attach(activity: Activity): TouchCanvas {
        views[activity]?.get()?.let { if (it.parent != null) return it }
        val decor = activity.window?.decorView as? ViewGroup ?: error("QQ decor view unavailable")
        val overlay = TouchCanvas(activity)
        overlay.isClickable = false
        overlay.isFocusable = false
        overlay.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        decor.addView(overlay, ViewGroup.LayoutParams(-1, -1))
        views[activity] = WeakReference(overlay)
        return overlay
    }

    @Synchronized fun refreshAll() { views.values.forEach { it.get()?.postInvalidateOnAnimation() } }
    private fun power() = runCatching { ConfigManager.getDefaultConfig().getIntOrDefault("tnt.touch.visual.power", 60).coerceIn(10, 100) / 60f }.getOrDefault(1f)
    private fun range() = runCatching { ConfigManager.getDefaultConfig().getIntOrDefault("tnt.touch.visual.range", 100).coerceIn(50, 300) / 100f }.getOrDefault(1f)

    private fun enabled(key: String, fallback: Boolean) =
        runCatching { ConfigManager.getDefaultConfig().getBooleanOrDefault(key, fallback) }.getOrDefault(fallback)

    class TouchCanvas(context: Context) : View(context) {
        private data class Dot(val x: Float, val y: Float, val at: Long, val ring: Boolean)
        private val dots = ArrayList<Dot>(128)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var lastX = 0f
        private var lastY = 0f
        private var lastAt = 0L

        fun onMotion(event: MotionEvent) {
            val now = SystemClock.uptimeMillis()
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastX = event.x; lastY = event.y; lastAt = now
                    if (enabled(PULSE, true)) add(event.x, event.y, now, true)
                    if (enabled(TRAIL, true)) add(event.x, event.y, now, false)
                }
                MotionEvent.ACTION_MOVE -> if (enabled(TRAIL, true)) {
                    val distance = hypot((event.x - lastX).toDouble(), (event.y - lastY).toDouble())
                    if (distance > 5.0 * resources.displayMetrics.density || now - lastAt > 24L) {
                        add(event.x, event.y, now, false)
                        lastX = event.x; lastY = event.y; lastAt = now
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (enabled(PULSE, true)) add(event.x, event.y, now, true)
                }
            }
            postInvalidateOnAnimation()
        }

        private fun add(x: Float, y: Float, at: Long, ring: Boolean) {
            synchronized(dots) {
                dots.add(Dot(x, y, at, ring))
                while (dots.size > 128) dots.removeAt(0)
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val now = SystemClock.uptimeMillis()
            val density = resources.displayMetrics.density
            val snapshot = synchronized(dots) {
                dots.removeAll { now - it.at > if (it.ring) 520L else 360L }
                dots.toList()
            }
            val trail = snapshot.filterNot { it.ring }
            if (trail.size > 1) {
                val path = Path()
                trail.forEachIndexed { index, dot ->
                    if (index == 0) path.moveTo(dot.x, dot.y) else path.lineTo(dot.x, dot.y)
                }
                paint.style = Paint.Style.STROKE
                paint.strokeCap = Paint.Cap.ROUND
                paint.strokeJoin = Paint.Join.ROUND
                paint.strokeWidth = 4f * density * power()
                paint.color = 0xAA67D9FF.toInt()
                canvas.drawPath(path, paint)
            }
            snapshot.filter { it.ring }.forEach { dot ->
                val progress = ((now - dot.at) / 520f).coerceIn(0f, 1f)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 3f * density
                paint.color = 0xFF8B7CFF.toInt()
                paint.alpha = (190 * (1f - progress)).toInt()
                canvas.drawCircle(dot.x, dot.y, (10f + 34f * progress) * density * range() * power(), paint)
            }
            if (snapshot.isNotEmpty()) postInvalidateDelayed(16L)
        }
    }
}

private object TNTPageMotion {
    private val lastApplied = WeakHashMap<Activity, Long>()

    @Synchronized fun apply(activity: Activity) {
        val cfg = ConfigManager.getDefaultConfig()
        if (!cfg.getBooleanOrDefault("tnt.touch.visual.motion", false)) return
        val now = SystemClock.uptimeMillis()
        if (now - (lastApplied[activity] ?: 0L) < 650L) return
        val root = activity.findViewById<View>(android.R.id.content) ?: return
        if (root.width <= 0 || root.height <= 0) { root.post { apply(activity) }; return }
        lastApplied[activity] = now
        val duration = cfg.getIntOrDefault("tnt.touch.visual.duration", 320).coerceIn(100, 1200).toLong()
        val anim = when (cfg.getStringOrDefault("tnt.touch.visual.style", "helix")) {
            "flip" -> listOf(ObjectAnimator.ofFloat(root, View.ROTATION_X, 65f, 0f))
            "fade" -> listOf(ObjectAnimator.ofFloat(root, View.ALPHA, .25f, 1f))
            "zoom" -> listOf(ObjectAnimator.ofFloat(root, View.SCALE_X, .82f, 1f), ObjectAnimator.ofFloat(root, View.SCALE_Y, .82f, 1f))
            "drop" -> listOf(ObjectAnimator.ofFloat(root, View.TRANSLATION_Y, -root.height * .16f, 0f))
            "slide" -> listOf(ObjectAnimator.ofFloat(root, View.TRANSLATION_X, root.width * .16f, 0f))
            "rotate" -> listOf(ObjectAnimator.ofFloat(root, View.ROTATION, -8f, 0f))
            "stretch" -> listOf(ObjectAnimator.ofFloat(root, View.SCALE_X, 1.12f, 1f), ObjectAnimator.ofFloat(root, View.SCALE_Y, .9f, 1f))
            "bounce" -> listOf(ObjectAnimator.ofFloat(root, View.TRANSLATION_Y, -18f, 0f))
            "glitch" -> listOf(ObjectAnimator.ofFloat(root, View.TRANSLATION_X, -5f, 4f, 0f), ObjectAnimator.ofFloat(root, View.ALPHA, .65f, 1f))
            "swing" -> listOf(ObjectAnimator.ofFloat(root, View.ROTATION, -5f, 4f, -2f, 0f))
            "shake" -> listOf(ObjectAnimator.ofFloat(root, View.TRANSLATION_X, -7f, 7f, -4f, 0f))
            "jiggle" -> listOf(ObjectAnimator.ofFloat(root, View.ROTATION, -3f, 3f, -2f, 0f))
            else -> listOf(ObjectAnimator.ofFloat(root, View.ROTATION_Y, -35f, 0f), ObjectAnimator.ofFloat(root, View.SCALE_X, .94f, 1f))
        }
        AnimatorSet().apply {
            playTogether(anim)
            this.duration = duration
            interpolator = DecelerateInterpolator()
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = reset(root)
                override fun onAnimationCancel(animation: Animator) = reset(root)
            })
            runCatching { start() }.onFailure { Logger.w("TNT page motion failed: " + it.javaClass.simpleName) }
        }
    }

    private fun reset(view: View) {
        view.alpha = 1f; view.rotation = 0f; view.rotationX = 0f; view.rotationY = 0f
        view.translationX = 0f; view.translationY = 0f; view.scaleX = 1f; view.scaleY = 1f
    }
}
