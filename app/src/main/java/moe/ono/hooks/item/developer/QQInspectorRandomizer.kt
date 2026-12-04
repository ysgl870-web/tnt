package moe.ono.hooks.item.developer

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Rect
import android.os.SystemClock
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import moe.ono.config.ConfigManager
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.Logger
import kotlin.math.roundToInt
import kotlin.random.Random
import java.util.WeakHashMap
import java.lang.ref.WeakReference

@HookItem(
    path = "抓取区/随机控件参数",
    description = "选择要随机改变的可见控件属性与随机系数；支持只随机可点击控件，效果仅作用于当前页面，可单独还原。"
)
class QQInspectorRandomControlSettings : BaseClickableFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) = Unit
    override fun onClick(context: Context) {
        QQInspectorRandomizer.showDialog(context)
    }
}

/**
 * Continuous, bounded and eased local view randomizer for the current Activity only.
 *
 * It excludes input fields, password views, WebViews and TNT's own overlay. A small
 * independent snapshot map is used for the "restore last randomization" action, so
 * restoring random changes does not undo unrelated edits made before randomization.
 */
internal object QQInspectorRandomizer {
    private const val KEY_POSITION = "tnt_inspector_random_position"
    private const val KEY_SIZE = "tnt_inspector_random_size"
    private const val KEY_ALPHA = "tnt_inspector_random_alpha"
    private const val KEY_BACKGROUND = "tnt_inspector_random_background"
    private const val KEY_TEXT_COLOR = "tnt_inspector_random_text_color"
    private const val KEY_TEXT_SIZE = "tnt_inspector_random_text_size"
    private const val KEY_INCLUDE_NON_CLICKABLE = "tnt_inspector_random_include_non_clickable"
    private const val KEY_COEFFICIENT = "tnt_inspector_random_coefficient"

    private const val MAX_VISITED = 1800
    private const val MAX_TARGETS = 100
    private val colorPalette = intArrayOf(
        0xFF42A5F5.toInt(), 0xFF26A69A.toInt(), 0xFF66BB6A.toInt(),
        0xFFFFCA28.toInt(), 0xFFFF8A65.toInt(), 0xFFEC407A.toInt(),
        0xFFAB47BC.toInt(), 0xFF5C6BC0.toInt(), 0xFF78909C.toInt(),
        0xFFECEFF1.toInt(), 0xFF263238.toInt(), 0xFF1565C0.toInt()
    )

    private data class Snapshot(
        val translationX: Float,
        val translationY: Float,
        val alpha: Float,
        val width: Int,
        val height: Int,
        val background: Drawable?,
        val backgroundTint: ColorStateList?,
        val textColor: ColorStateList?,
        val textSizePx: Float
    )

    private val lastChanges = WeakHashMap<View, Snapshot>()

    private data class MotionState(
        val view: View,
        var x0: Float = 0f, var x1: Float = 0f,
        var y0: Float = 0f, var y1: Float = 0f,
        var w0: Int = 0, var w1: Int = 0,
        var h0: Int = 0, var h1: Int = 0,
        var a0: Float = 1f, var a1: Float = 1f,
        var bg0: Int = 0, var bg1: Int = 0,
        var tc0: Int = 0, var tc1: Int = 0,
        var ts0: Float = 0f, var ts1: Float = 0f
    )

    private data class ContinuousSession(
        val activity: WeakReference<Activity>,
        val root: ViewGroup,
        val options: Options,
        val factor: Float,
        val states: List<MotionState>
    )

    private var continuousAnimator: ValueAnimator? = null
    private var continuousSession: ContinuousSession? = null
    private var lastFrameAt = 0L
    private val colorEvaluator = ArgbEvaluator()
    private val colorEvaluator = ArgbEvaluator()

    private data class Options(
        val position: Boolean,
        val size: Boolean,
        val alpha: Boolean,
        val background: Boolean,
        val textColor: Boolean,
        val textSize: Boolean,
        val includeNonClickable: Boolean,
        val coefficient: Int
    )

    fun showDialog(context: Context, onApplied: (Int) -> Unit = {}) {
        val activity = context as? Activity ?: run {
            Toast.makeText(context, "当前窗口无法读取页面控件", Toast.LENGTH_SHORT).show()
            return
        }
        if (activity.isFinishing || activity.isDestroyed) return

        val cfg = ConfigManager.getDefaultConfig()
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int) = (value * density + .5f).toInt()
        val body = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(12))
        }

        body.addView(TextView(activity).apply {
            text = "随机操作只作用于当前页面的可见控件，不会改变 QQ 消息内容或发送行为。输入框、密码框、WebView 和 TNT 悬浮面板会自动排除。"
            textSize = 12f
            setTextColor(0xFF58718A.toInt())
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, 0, 0, dp(10))
        })

        fun check(key: String, title: String, defaultValue: Boolean): CheckBox =
            CheckBox(activity).apply {
                text = title
                textSize = 13f
                setTextColor(0xFF1B344D.toInt())
                isChecked = cfg.getBooleanOrDefault(key, defaultValue)
                buttonTintList = ColorStateList.valueOf(0xFF168DCE.toInt())
                setPadding(0, dp(3), 0, dp(3))
                body.addView(this)
            }

        val position = check(KEY_POSITION, "随机位置（水平 / 垂直偏移）", true)
        val sizeOption = check(KEY_SIZE, "随机大小（宽度 / 高度）", true)
        val alpha = check(KEY_ALPHA, "随机透明度", false)
        val background = check(KEY_BACKGROUND, "随机背景颜色", false)
        val textColor = check(KEY_TEXT_COLOR, "随机文字颜色", false)
        val textSizeOption = check(KEY_TEXT_SIZE, "随机文字大小", false)
        val includeNonClickable = check(
            KEY_INCLUDE_NON_CLICKABLE,
            "同时包含非点击的文字 / 图片控件",
            true
        )

        val initialCoefficient = cfg.getIntOrDefault(KEY_COEFFICIENT, 15).coerceIn(5, 40)
        val coefficientLabel = TextView(activity).apply {
            text = "随机系数：±$initialCoefficient%"
            textSize = 13f
            setTextColor(0xFF1B344D.toInt())
            setPadding(0, dp(10), 0, dp(3))
        }
        body.addView(coefficientLabel)
        val coefficient = SeekBar(activity).apply {
            max = 35
            progress = initialCoefficient - 5
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    coefficientLabel.text = "随机系数：±" + (progress + 5) + "%"
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        body.addView(coefficient)

        body.addView(TextView(activity).apply {
            text = "位置按当前页面尺寸计算偏移量；大小按原宽高乘以随机倍率；透明度最低保留 50%。建议先从 10%–15% 开始。"
            textSize = 11f
            setTextColor(0xFF75899D.toInt())
            setPadding(0, dp(5), 0, 0)
        })

        val scroll = ScrollView(activity).apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = false
            addView(body, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }

        val dialog = AlertDialog.Builder(activity)
            .setTitle("抓取区 · 随机控件参数")
            .setView(scroll)
            .setPositiveButton("开始持续随机", null)
            .setNeutralButton("仅保存", null)
            .setNegativeButton("停止并恢复", null)
            .create()

        fun saveOptions() {
            cfg.edit()
                .putBoolean(KEY_POSITION, position.isChecked)
                .putBoolean(KEY_SIZE, sizeOption.isChecked)
                .putBoolean(KEY_ALPHA, alpha.isChecked)
                .putBoolean(KEY_BACKGROUND, background.isChecked)
                .putBoolean(KEY_TEXT_COLOR, textColor.isChecked)
                .putBoolean(KEY_TEXT_SIZE, textSizeOption.isChecked)
                .putBoolean(KEY_INCLUDE_NON_CLICKABLE, includeNonClickable.isChecked)
                .putInt(KEY_COEFFICIENT, coefficient.progress + 5)
                .apply()
        }

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                saveOptions()
                Toast.makeText(activity, "随机参数已保存", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                saveOptions()
                val count = startContinuous(activity)
                onApplied(count)
                Toast.makeText(
                    activity,
                    if (count > 0) "已启动持续缓动随机：$count 个控件；可再次打开此页停止并恢复"
                    else "当前页面没有符合条件的控件，或没有勾选随机项目",
                    Toast.LENGTH_LONG
                ).show()
                dialog.dismiss()
            }
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                val count = stopContinuous(restore = true)
                onApplied(0)
                Toast.makeText(activity, "已停止持续随机并恢复 $count 个控件", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
        dialog.show()
        dialog.window?.let { window ->
            window.setBackgroundDrawable(android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = dp(18).toFloat()
                setColor(0xFFF7FAFD.toInt())
                setStroke(dp(1), 0x9957BFE5.toInt())
            })
            val metrics = activity.resources.displayMetrics
            window.setLayout(
                (metrics.widthPixels * .92f).toInt().coerceAtMost(dp(480)),
                (metrics.heightPixels * .78f).toInt().coerceAtMost(dp(680))
            )
            window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
    }

    /** Start continuous smooth random transitions using the configured coefficient. */
    fun startContinuous(activity: Activity): Int {
        if (activity.isFinishing || activity.isDestroyed) return 0
        restoreLastRandomization()
        val config = ConfigManager.getDefaultConfig()
        val options = Options(
            position = config.getBooleanOrDefault(KEY_POSITION, true),
            size = config.getBooleanOrDefault(KEY_SIZE, true),
            alpha = config.getBooleanOrDefault(KEY_ALPHA, false),
            background = config.getBooleanOrDefault(KEY_BACKGROUND, false),
            textColor = config.getBooleanOrDefault(KEY_TEXT_COLOR, false),
            textSize = config.getBooleanOrDefault(KEY_TEXT_SIZE, false),
            includeNonClickable = config.getBooleanOrDefault(KEY_INCLUDE_NON_CLICKABLE, true),
            coefficient = config.getIntOrDefault(KEY_COEFFICIENT, 15).coerceIn(5, 40)
        )
        if (!(options.position || options.size || options.alpha || options.background ||
                options.textColor || options.textSize)) return 0
        val root = runCatching { activity.findViewById<ViewGroup>(android.R.id.content) }.getOrNull() ?: return 0
        if (root.width <= 0 || root.height <= 0 || !root.isAttachedToWindow) return 0
        val factor = options.coefficient / 100f
        val states = collectTargets(root, options.includeNonClickable)
            .asSequence()
            .filter { it.isAttachedToWindow && it.width > 0 && it.height > 0 && it.parent != null }
            .take(40)
            .map { view ->
                synchronized(lastChanges) { lastChanges[view] = capture(view) }
                MotionState(view).also { state ->
                    state.x0 = view.translationX; state.x1 = state.x0
                    state.y0 = view.translationY; state.y1 = state.y0
                    state.w0 = view.width; state.w1 = state.w0
                    state.h0 = view.height; state.h1 = state.h0
                    state.a0 = view.alpha; state.a1 = state.a0
                    state.bg0 = (view.background as? ColorDrawable)?.color ?: 0
                    state.bg1 = state.bg0
                    (view as? TextView)?.let {
                        state.tc0 = it.currentTextColor; state.tc1 = state.tc0
                        state.ts0 = it.textSize; state.ts1 = state.ts0
                    }
                }
            }.toList()
        if (states.isEmpty()) return 0
        val session = ContinuousSession(WeakReference(activity), root, options, factor, states)
        continuousSession = session
        states.forEach { retarget(it, session) }
        continuousAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1500L
            repeatCount = ValueAnimator.INFINITE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { animation ->
                val active = continuousSession ?: return@addUpdateListener
                val owner = active.activity.get()
                if (owner == null || owner.isFinishing || owner.isDestroyed || !active.root.isAttachedToWindow) {
                    stopAnimatorOnly()
                    return@addUpdateListener
                }
                val now = SystemClock.uptimeMillis()
                if (now - lastFrameAt < 32L) return@addUpdateListener
                lastFrameAt = now
                val fraction = animation.animatedValue as Float
                active.states.forEach { applyFrame(it, fraction, active.options) }
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationRepeat(animation: Animator) {
                    continuousSession?.let { active -> active.states.forEach { retarget(it, active) } }
                }
            })
            start()
        }
        Logger.i("TNT continuous randomizer started for ${states.size} controls")
        return states.size
    }

    fun stopContinuous(restore: Boolean = true): Int {
        stopAnimatorOnly()
        return if (restore) restoreLastRandomization() else 0
    }

    private fun stopAnimatorOnly() {
        continuousAnimator?.removeAllUpdateListeners()
        continuousAnimator?.removeAllListeners()
        runCatching { continuousAnimator?.cancel() }
        continuousAnimator = null
        continuousSession = null
        lastFrameAt = 0L
    }

    private fun retarget(state: MotionState, session: ContinuousSession) {
        val view = state.view
        if (!view.isAttachedToWindow || view.width <= 0 || view.height <= 0) return
        val o = session.options
        val f = session.factor
        state.x0 = view.translationX; state.x1 = state.x0
        state.y0 = view.translationY; state.y1 = state.y0
        state.w0 = view.width; state.w1 = state.w0
        state.h0 = view.height; state.h1 = state.h0
        state.a0 = view.alpha; state.a1 = state.a0
        state.bg0 = (view.background as? ColorDrawable)?.color ?: state.bg0
        state.bg1 = state.bg0
        (view as? TextView)?.let {
            state.tc0 = it.currentTextColor; state.tc1 = state.tc0
            state.ts0 = it.textSize; state.ts1 = state.ts0
        }
        if (o.position) {
            val bounds = currentBounds(view)
            if (bounds != null) {
                val rootLoc = IntArray(2).also(session.root::getLocationOnScreen)
                val minDx = rootLoc[0] - bounds.left
                val maxDx = rootLoc[0] + session.root.width - bounds.right
                val minDy = rootLoc[1] - bounds.top
                val maxDy = rootLoc[1] + session.root.height - bounds.bottom
                if (minDx <= maxDx && minDy <= maxDy) {
                    val dx = Random.nextInt(-(session.root.width * f).roundToInt().coerceAtLeast(1),
                        (session.root.width * f).roundToInt().coerceAtLeast(1) + 1).coerceIn(minDx, maxDx)
                    val dy = Random.nextInt(-(session.root.height * f).roundToInt().coerceAtLeast(1),
                        (session.root.height * f).roundToInt().coerceAtLeast(1) + 1).coerceIn(minDy, maxDy)
                    state.x1 = state.x0 + dx
                    state.y1 = state.y0 + dy
                }
            }
        }
        if (o.size) {
            state.w1 = (state.w0 * randomScale(f)).roundToInt().coerceIn(20, (session.root.width * .88f).roundToInt().coerceAtLeast(20))
            state.h1 = (state.h0 * randomScale(f)).roundToInt().coerceIn(20, (session.root.height * .55f).roundToInt().coerceAtLeast(20))
        }
        if (o.alpha) {
            val low = (state.a0 * (1f - f)).coerceAtLeast(.5f)
            val high = (state.a0 * (1f + f)).coerceAtMost(1f).coerceAtLeast(low)
            state.a1 = Random.nextFloat() * (high - low) + low
        }
        if (o.background) state.bg1 = colorPaletteRandom()
        (view as? TextView)?.let {
            if (o.textColor) state.tc1 = colorPaletteRandom()
            if (o.textSize) state.ts1 = (state.ts0 * randomScale(f)).coerceIn(6f, 48f)
        }
    }

    private fun applyFrame(state: MotionState, fraction: Float, options: Options) {
        val view = state.view
        if (!view.isAttachedToWindow) return
        fun lerp(a: Float, b: Float) = a + (b - a) * fraction
        if (options.position) {
            view.translationX = lerp(state.x0, state.x1)
            view.translationY = lerp(state.y0, state.y1)
        }
        if (options.size) {
            val params = view.layoutParams
            if (params != null) {
                params.width = lerp(state.w0.toFloat(), state.w1.toFloat()).roundToInt().coerceAtLeast(1)
                params.height = lerp(state.h0.toFloat(), state.h1.toFloat()).roundToInt().coerceAtLeast(1)
                view.layoutParams = params
            }
        }
        if (options.alpha) view.alpha = lerp(state.a0, state.a1).coerceIn(.5f, 1f)
        if (options.background) {
            view.background = ColorDrawable(colorEvaluator.evaluate(fraction, state.bg0, state.bg1) as Int)
        }
        (view as? TextView)?.let {
            if (options.textColor) it.setTextColor(colorEvaluator.evaluate(fraction, state.tc0, state.tc1) as Int)
            if (options.textSize) it.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, lerp(state.ts0, state.ts1).coerceIn(6f, 48f))
        }
    }

    fun randomize(activity: Activity): Int {
        if (activity.isFinishing || activity.isDestroyed) return 0
        val config = ConfigManager.getDefaultConfig()
        val options = Options(
            position = config.getBooleanOrDefault(KEY_POSITION, true),
            size = config.getBooleanOrDefault(KEY_SIZE, true),
            alpha = config.getBooleanOrDefault(KEY_ALPHA, false),
            background = config.getBooleanOrDefault(KEY_BACKGROUND, false),
            textColor = config.getBooleanOrDefault(KEY_TEXT_COLOR, false),
            textSize = config.getBooleanOrDefault(KEY_TEXT_SIZE, false),
            includeNonClickable = config.getBooleanOrDefault(KEY_INCLUDE_NON_CLICKABLE, true),
            coefficient = config.getIntOrDefault(KEY_COEFFICIENT, 15).coerceIn(5, 40)
        )
        if (!(options.position || options.size || options.alpha || options.background ||
                options.textColor || options.textSize)
        ) return 0

        restoreLastRandomization()
        val root = runCatching { activity.findViewById<ViewGroup>(android.R.id.content) }.getOrNull()
            ?: return 0
        if (root.width <= 0 || root.height <= 0) return 0

        val targets = collectTargets(root, options.includeNonClickable)
        if (targets.isEmpty()) return 0

        val factor = options.coefficient / 100f
        val density = activity.resources.displayMetrics.density
        val rootLocation = IntArray(2).also(root::getLocationOnScreen)
        val minVisible = (10f * density).roundToInt()
        var changedCount = 0

        targets.forEach { view ->
            if (!view.isAttachedToWindow || view.parent == null) return@forEach
            val params = view.layoutParams
            val measuredWidth = view.width
            val measuredHeight = view.height
            if (measuredWidth <= 0 || measuredHeight <= 0) return@forEach

            val snapshot = capture(view)
            var changed = false

            if (options.position) {
                val bounds = currentBounds(view)
                if (bounds != null) {
                    val maxDx = (root.width * factor).roundToInt().coerceAtLeast(1)
                    val maxDy = (root.height * factor).roundToInt().coerceAtLeast(1)
                    val proposedX = Random.nextInt(-maxDx, maxDx + 1)
                    val proposedY = Random.nextInt(-maxDy, maxDy + 1)
                    val minDx = rootLocation[0] + minVisible - bounds.left
                    val maxAllowedDx = rootLocation[0] + root.width - minVisible - bounds.right
                    val minDy = rootLocation[1] + minVisible - bounds.top
                    val maxAllowedDy = rootLocation[1] + root.height - minVisible - bounds.bottom
                    if (minDx <= maxAllowedDx && minDy <= maxAllowedDy) {
                        val dx = proposedX.coerceIn(minDx, maxAllowedDx)
                        val dy = proposedY.coerceIn(minDy, maxAllowedDy)
                        if ((dx != 0 || dy != 0) && moveBy(view, dx, dy)) changed = true
                    }
                }
            }

            if (options.size && params != null) {
                val maxWidth = (root.width * .88f).roundToInt().coerceAtLeast(minVisible * 2)
                val maxHeight = (root.height * .55f).roundToInt().coerceAtLeast(minVisible * 2)
                val newWidth = (measuredWidth * randomScale(factor)).roundToInt()
                    .coerceIn(minVisible * 2, maxWidth)
                val newHeight = (measuredHeight * randomScale(factor)).roundToInt()
                    .coerceIn(minVisible * 2, maxHeight)
                if ((newWidth != measuredWidth || newHeight != measuredHeight) &&
                    resizeBy(view, newWidth - measuredWidth, newHeight - measuredHeight)
                ) changed = true
            }

            if (options.alpha) {
                val lower = (1f - factor).coerceAtLeast(.5f)
                val newAlpha = Random.nextFloat() * (1f - lower) + lower
                if (kotlin.math.abs(newAlpha - view.alpha) > .025f &&
                    setAlpha(view, newAlpha)
                ) changed = true
            }

            if (options.background) {
                val color = colorPaletteRandom()
                if (setBackgroundColor(view, color)) changed = true
            }

            if (view is TextView) {
                if (options.textColor && setTextColor(view, colorPaletteRandom())) {
                    changed = true
                }
                if (options.textSize) {
                    val currentSp = view.textSize / view.resources.displayMetrics.scaledDensity
                    val nextSp = (currentSp * randomScale(factor)).coerceIn(6f, 48f)
                    if (kotlin.math.abs(nextSp - currentSp) > .35f &&
                        setTextSizeSp(view, nextSp)
                    ) changed = true
                }
            }

            if (changed) {
                synchronized(lastChanges) { lastChanges[view] = snapshot }
                changedCount++
            }
        }

        Logger.i("TNT inspector randomizer applied to " + changedCount + " controls")
        return changedCount
    }

    fun restoreLastRandomization(): Int {
        stopAnimatorOnly()
        val entries = synchronized(lastChanges) {
            val result = lastChanges.entries.map { it.key to it.value }
            lastChanges.clear()
            result
        }
        entries.forEach { (view, snapshot) ->
            runCatching {
                val params = view.layoutParams
                if (params != null) {
                    params.width = snapshot.width
                    params.height = snapshot.height
                    view.layoutParams = params
                }
                view.translationX = snapshot.translationX
                view.translationY = snapshot.translationY
                view.alpha = snapshot.alpha
                view.background = snapshot.background
                view.backgroundTintList = snapshot.backgroundTint
                if (view is TextView && snapshot.textColor != null) {
                    view.setTextColor(snapshot.textColor)
                    if (snapshot.textSizePx > 0f) {
                        view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, snapshot.textSizePx)
                    }
                }
                view.requestLayout()
                view.invalidate()
            }.onFailure {
                Logger.w("TNT random control restore skipped: " + it.javaClass.simpleName)
            }
        }
        return entries.size
    }

    private fun currentBounds(view: View): Rect? = runCatching {
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        Rect(location[0], location[1], location[0] + view.width, location[1] + view.height)
    }.getOrNull()

    private fun moveBy(view: View, dx: Int, dy: Int): Boolean = runCatching {
        view.translationX += dx
        view.translationY += dy
        view.invalidate()
        true
    }.getOrDefault(false)

    private fun resizeBy(view: View, dw: Int, dh: Int): Boolean = runCatching {
        val params = view.layoutParams ?: return@runCatching false
        params.width = (view.width + dw).coerceAtLeast(1)
        params.height = (view.height + dh).coerceAtLeast(1)
        view.layoutParams = params
        true
    }.getOrDefault(false)

    private fun setAlpha(view: View, alpha: Float): Boolean = runCatching {
        view.alpha = alpha.coerceIn(.5f, 1f)
        true
    }.getOrDefault(false)

    private fun setBackgroundColor(view: View, color: Int): Boolean = runCatching {
        view.background = ColorDrawable(color)
        true
    }.getOrDefault(false)

    private fun setTextColor(view: TextView, color: Int): Boolean = runCatching {
        view.setTextColor(color)
        true
    }.getOrDefault(false)

    private fun setTextSizeSp(view: TextView, sizeSp: Float): Boolean = runCatching {
        view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, sizeSp)
        true
    }.getOrDefault(false)

    private fun collectTargets(root: ViewGroup, includeNonClickable: Boolean): List<View> {
        val result = ArrayList<View>(96)
        var visited = 0
        fun walk(view: View, depth: Int) {
            if (visited >= MAX_VISITED || depth > 36 || result.size >= MAX_TARGETS) return
            visited++
            if (view.visibility != View.VISIBLE || view.alpha <= .08f || !view.isShown) return

            val className = view.javaClass.name
            if (className.contains("InspectorOverlay") ||
                className.contains("InspectorBoxLayer") ||
                className.contains("MorphMenuHandleView") ||
                view.tag == "tnt.qq.inspector.entry" ||
                view.tag == "tnt_bubble_menu_marker_v2" ||
                view.tag == "tnt_bottom_shortcut_menu_marker_v3" ||
                view is WebView || view is android.widget.EditText ||
                (view as? TextView)?.transformationMethod is PasswordTransformationMethod
            ) return

            if (view !== root) {
                val isControl = view.isClickable || view.isLongClickable
                val isTextOrImage = view is TextView || view is android.widget.ImageView
                val dimensionsOk = view.width >= 12 && view.height >= 12 &&
                    view.width < root.width * .9f && view.height < root.height * .6f
                if (dimensionsOk && (isControl || (includeNonClickable && isTextOrImage))) {
                    result.add(view)
                    if (result.size >= MAX_TARGETS) return
                }
            }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    walk(view.getChildAt(index), depth + 1)
                    if (visited >= MAX_VISITED || result.size >= MAX_TARGETS) break
                }
            }
        }
        walk(root, 0)
        return result
    }

    private fun capture(view: View): Snapshot = Snapshot(
        translationX = view.translationX,
        translationY = view.translationY,
        alpha = view.alpha,
        width = view.layoutParams?.width ?: view.width,
        height = view.layoutParams?.height ?: view.height,
        background = view.background,
        backgroundTint = view.backgroundTintList,
        textColor = (view as? TextView)?.textColors,
        textSizePx = (view as? TextView)?.textSize ?: 0f
    )

    private fun randomScale(coefficient: Float): Float =
        Random.nextFloat() * (coefficient * 2f) + (1f - coefficient)

    private fun colorPaletteRandom(): Int = colorPalette[Random.nextInt(colorPalette.size)]
}
