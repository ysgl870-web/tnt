package moe.ono.hooks.item.developer

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.media.MediaPlayer
import android.net.Uri
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Toast
import moe.ono.config.ConfigManager
import moe.ono.util.Logger
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import kotlin.math.hypot
import kotlin.math.atan2
import kotlin.math.PI

/**
 * Optional effects for the touch-visual script. It only draws in a non-interactive
 * overlay; it never changes the target View's click listener, bounds or alpha.
 */
internal object TNTTouchVisualEnhancements {
    private const val IMAGE_KEY = "tnt.touch.visual.trail.image.uri"
    private const val MUSIC_KEY = "tnt.touch.visual.pulse.music.uri"
    private const val REQUEST_IMAGE = 0x7A31
    private const val REQUEST_AUDIO = 0x7A32
    private val overlays = WeakHashMap<Activity, WeakReference<EffectOverlay>>()
    private val hiddenTargets = WeakHashMap<View, Int>()
    @Volatile private var player: MediaPlayer? = null
    @Volatile private var backgroundPlayer: MediaPlayer? = null
    @Volatile private var lastMusicAt = 0L

    fun chooseImage(context: Context) = choose(context, REQUEST_IMAGE, "image/*")
    fun chooseMusic(context: Context) = choose(context, REQUEST_AUDIO, "audio/*")

    private fun activityOf(context: Context): Activity? {
        var current: Context? = context
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return current as? Activity
    }

    private fun choose(context: Context, request: Int, mime: String) {
        val activity = activityOf(context)
        if (activity == null) {
            Toast.makeText(context, "请从 QQ 页面内打开设置后选择资源", Toast.LENGTH_LONG).show()
            return
        }
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = mime
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        }
        runCatching { activity.startActivityForResult(intent, request) }
            .onFailure { Toast.makeText(context, "系统文件选择器暂不可用", Toast.LENGTH_SHORT).show() }
    }

    fun onActivityResult(activity: Activity, request: Int, data: Intent) {
        if (request != REQUEST_IMAGE && request != REQUEST_AUDIO) return
        val uri = data.data ?: return
        runCatching {
            activity.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val key = if (request == REQUEST_IMAGE) IMAGE_KEY else MUSIC_KEY
        val edit = ConfigManager.getDefaultConfig().edit().putString(key, uri.toString())
        if (request == REQUEST_IMAGE) edit.putString("tnt.touch.visual.trail.mode", "image")
        edit.apply()
        synchronized(overlays) { overlays.values.forEach { it.get()?.invalidate() } }
        Toast.makeText(activity, if (request == REQUEST_IMAGE) "拖尾图片已保存，已切换为图片拖尾" else "脉冲音乐已保存", Toast.LENGTH_SHORT).show()
    }

    fun clearAssets(context: Context) {
        ConfigManager.getDefaultConfig().edit().remove(IMAGE_KEY).remove(MUSIC_KEY).putString("tnt.touch.visual.trail.mode", "line").apply()
        synchronized(overlays) { overlays.values.forEach { it.get()?.clearBitmap(); it.get()?.invalidate() } }
        runCatching { player?.release() }
        runCatching { backgroundPlayer?.release() }
        player = null
        backgroundPlayer = null
        Toast.makeText(context, "自定义图片和音乐已清除", Toast.LENGTH_SHORT).show()
    }

    fun onTouch(activity: Activity, event: MotionEvent) {
        val overlay = attach(activity)
        overlay.onTouch(event)
        if (event.actionMasked == MotionEvent.ACTION_DOWN && enabled("tnt.touch.visual.pulse", true)) playMusic(activity)
    }

    /** Deep-hit mode hides clickable controls reversibly; it never removes view objects. */
    private fun hideTarget(target: View) {
        if (target is EditText || target.visibility != View.VISIBLE || target.width < 12 || target.height < 12) return
        synchronized(hiddenTargets) {
            if (!hiddenTargets.containsKey(target)) hiddenTargets[target] = target.visibility
        }
        target.visibility = View.INVISIBLE
    }

    fun reviveAllControls(context: Context): Int {
        val snapshot = synchronized(hiddenTargets) {
            hiddenTargets.entries.map { it.key to it.value }.also { hiddenTargets.clear() }
        }
        var restored = 0
        snapshot.forEach { (view, visibility) ->
            runCatching {
                if (view.visibility == View.INVISIBLE) {
                    view.visibility = visibility
                    restored++
                }
            }
        }
        Toast.makeText(context, if (restored > 0) "已复活 $restored 个控件" else "没有需要复活的控件", Toast.LENGTH_SHORT).show()
        return restored
    }

    private fun attach(activity: Activity): EffectOverlay {
        synchronized(overlays) {
            overlays[activity]?.get()?.let { if (it.parent != null) return it }
            val decor = activity.window?.decorView as? ViewGroup ?: error("QQ decor view unavailable")
            val overlay = EffectOverlay(activity)
            overlay.isClickable = false
            overlay.isFocusable = false
            overlay.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            decor.addView(overlay, ViewGroup.LayoutParams(-1, -1))
            overlays[activity] = WeakReference(overlay)
            return overlay
        }
    }

    private fun enabled(key: String, fallback: Boolean): Boolean = runCatching {
        ConfigManager.getDefaultConfig().getBooleanOrDefault(key, fallback)
    }.getOrDefault(fallback)

    /** Reuse the user-selected local audio for other explicitly triggered visual effects. */
    fun playConfiguredMusic(context: Context) {
        val activity = activityOf(context) ?: return
        playMusic(activity)
    }
    /** Start the selected local audio as chat-page background music. */
    fun startBackgroundMusic(context: Context) {
        val activity = activityOf(context) ?: return
        val uri = runCatching {
            ConfigManager.getDefaultConfig().getStringOrDefault(MUSIC_KEY, "")
        }.getOrDefault("")
        if (uri.isBlank()) return
        if (runCatching { backgroundPlayer?.isPlaying == true }.getOrDefault(false)) return
        runCatching {
            backgroundPlayer?.release()
            backgroundPlayer = MediaPlayer().apply {
                isLooping = true
                setDataSource(activity.applicationContext, Uri.parse(uri))
                setOnPreparedListener { media ->
                    if (backgroundPlayer === media) runCatching { media.start() }
                }
                setOnErrorListener { media, _, _ ->
                    runCatching { media.release() }
                    if (backgroundPlayer === media) backgroundPlayer = null
                    true
                }
                prepareAsync()
            }
        }.onFailure {
            runCatching { backgroundPlayer?.release() }
            backgroundPlayer = null
            Logger.w("TNT chat background music failed: " + it.javaClass.simpleName)
        }
    }

    fun stopBackgroundMusic() {
        runCatching { backgroundPlayer?.stop() }
        runCatching { backgroundPlayer?.release() }
        backgroundPlayer = null
    }

    private fun playMusic(activity: Activity) {
        val now = SystemClock.uptimeMillis()
        if (now - lastMusicAt < 850L) return
        if (runCatching { backgroundPlayer?.isPlaying == true }.getOrDefault(false)) return
        lastMusicAt = now
        val uri = runCatching { ConfigManager.getDefaultConfig().getStringOrDefault(MUSIC_KEY, "") }.getOrDefault("")
        if (uri.isBlank()) return
        runCatching {
            player?.release()
            player = MediaPlayer().apply {
                setDataSource(activity.applicationContext, Uri.parse(uri))
                setOnPreparedListener { media -> runCatching { media.start() } }
                setOnCompletionListener { media ->
                    runCatching { media.release() }
                    if (player === media) player = null
                }
                setOnErrorListener { media, _, _ ->
                    runCatching { media.release() }
                    if (player === media) player = null
                    true
                }
                prepareAsync()
            }
        }.onFailure {
            runCatching { player?.release() }
            player = null
            Logger.w("TNT touch pulse music failed: " + it.javaClass.simpleName)
        }
    }

    private class EffectOverlay(context: Context) : View(context) {
        private data class TrailPoint(val x: Float, val y: Float, val time: Long, val rotation: Float)
        private data class Impact(val rect: RectF, val x: Float, val y: Float, val time: Long, val rangeScale: Float, val damage: Float)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val trail = ArrayList<TrailPoint>(96)
        private val impacts = ArrayList<Impact>(6)
        @Volatile private var bitmap: Bitmap? = null
        @Volatile private var bitmapUri = ""
        @Volatile private var loading = false
        private var lastTrailAt = 0L
        private var lastX = 0f
        private var lastY = 0f
        private var pressStartedAt = 0L
        private var lastContinuousAt = 0L

        fun clearBitmap() {
            bitmap = null
            bitmapUri = ""
        }

        fun onTouch(event: MotionEvent) {
            val now = SystemClock.uptimeMillis()
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    lastX = event.x
                    lastY = event.y
                    lastTrailAt = now
                    pressStartedAt = now
                    lastContinuousAt = now
                    if (enabled("tnt.touch.visual.trail", true)) addTrail(event.x, event.y, now, 0f)
                    if (enabled("tnt.touch.visual.hit", true)) addImpact(event.x, event.y, now)
                }
                MotionEvent.ACTION_MOVE -> {
                    val distance = hypot((event.x - lastX).toDouble(), (event.y - lastY).toDouble())
                    if (enabled("tnt.touch.visual.trail", true) &&
                        (distance > 6.0 * resources.displayMetrics.density || now - lastTrailAt > 28L)) {
                        val rotation = (atan2((event.y - lastY).toDouble(), (event.x - lastX).toDouble()) * 180.0 / PI).toFloat()
                        addTrail(event.x, event.y, now, rotation)
                        lastX = event.x
                        lastY = event.y
                        lastTrailAt = now
                    }
                    if (enabled("tnt.touch.visual.hit", true) &&
                        enabled("tnt.touch.visual.continuous", false) &&
                        pressStartedAt > 0L && now - pressStartedAt >= 380L &&
                        now - lastContinuousAt >= 140L) {
                        addImpact(event.x, event.y, now)
                        lastContinuousAt = now
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    pressStartedAt = 0L
                    lastContinuousAt = 0L
                }
            }
            postInvalidateOnAnimation()
        }

        private fun addTrail(x: Float, y: Float, time: Long, rotation: Float) {
            synchronized(trail) {
                trail.add(TrailPoint(x, y, time, rotation))
                while (trail.size > 96) trail.removeAt(0)
            }
        }

        private fun addImpact(x: Float, y: Float, time: Long) {
            val decor = (parent as? ViewGroup) ?: return
            val cfg = ConfigManager.getDefaultConfig()
            val deep = enabled("tnt.touch.visual.deep", false)
            val powerMode = cfg.getStringOrDefault("tnt.touch.visual.power.mode", "1")
            val rangeMode = cfg.getStringOrDefault("tnt.touch.visual.range.mode", "1")
            val rangeScale = when (rangeMode) {
                "0.5" -> 0.5f
                "2" -> 2f
                "3" -> 3f
                "5" -> 5f
                "10" -> 10f
                else -> 1f
            }
            val damage = when (powerMode) {
                "0.1" -> 0.06f
                "0.5" -> 0.15f
                "2" -> 0.50f
                "5" -> 0.78f
                "kill" -> 1f
                else -> 0.28f
            }
            val origin = IntArray(2)
            decor.getLocationOnScreen(origin)
            val sx = origin[0] + x.toInt()
            val sy = origin[1] + y.toInt()
            val targets = if (deep) {
                ArrayList<View>().also { findTargets(decor, sx, sy, this, it, 6) }
            } else {
                listOfNotNull(findTarget(decor, sx, sy, this))
            }
            val targetLimit = if (rangeMode == "single") 1 else 6
            targets.distinct().take(targetLimit).forEach { target ->
                val pos = IntArray(2)
                target.getLocationOnScreen(pos)
                val rect = RectF(
                    (pos[0] - origin[0]).toFloat(),
                    (pos[1] - origin[1]).toFloat(),
                    (pos[0] - origin[0] + target.width).toFloat(),
                    (pos[1] - origin[1] + target.height).toFloat()
                )
                if (rect.width() < 12f || rect.height() < 12f) return@forEach
                synchronized(impacts) {
                    impacts.add(Impact(rect, x, y, time, rangeScale, damage))
                    while (impacts.size > 12) impacts.removeAt(0)
                }
                if (deep) TNTTouchVisualEnhancements.hideTarget(target)
            }
        }

        private fun findTargets(root: View, sx: Int, sy: Int, overlay: View, out: MutableList<View>, limit: Int) {
            if (out.size >= limit || root === overlay || root.visibility != View.VISIBLE || root.alpha < .05f) return
            val loc = IntArray(2)
            root.getLocationOnScreen(loc)
            if (sx < loc[0] || sy < loc[1] || sx >= loc[0] + root.width || sy >= loc[1] + root.height) return
            if (root is ViewGroup) {
                for (i in root.childCount - 1 downTo 0) {
                    if (out.size >= limit) break
                    findTargets(root.getChildAt(i), sx, sy, overlay, out, limit)
                }
            }
            if ((root.isClickable || root.isLongClickable) && out.none { it === root } && out.size < limit) {
                out.add(root)
            }
        }

        private fun findTarget(root: View, sx: Int, sy: Int, overlay: View): View? {
            if (root === overlay || root.visibility != View.VISIBLE || root.alpha < .05f) return null
            val loc = IntArray(2)
            root.getLocationOnScreen(loc)
            if (sx < loc[0] || sy < loc[1] || sx >= loc[0] + root.width || sy >= loc[1] + root.height) return null
            if (root is ViewGroup) {
                for (i in root.childCount - 1 downTo 0) {
                    val child = findTarget(root.getChildAt(i), sx, sy, overlay)
                    if (child != null) return child
                }
            }
            return if (root.isClickable || root.isLongClickable) root else null
        }

        private fun loadBitmapIfNeeded() {
            val uri = runCatching { ConfigManager.getDefaultConfig().getStringOrDefault(IMAGE_KEY, "") }.getOrDefault("")
            val sourceKey = uri.ifBlank { "__tnt_builtin_cat_paw__" }
            if (sourceKey == bitmapUri || loading) return
            loading = true
            Thread {
                val loaded = runCatching {
                    if (uri.isBlank()) {
                        context.assets.open("tnt/cat_paw.webp").use { BitmapFactory.decodeStream(it) }
                    } else {
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        context.contentResolver.openInputStream(Uri.parse(uri))?.use { BitmapFactory.decodeStream(it, null, bounds) }
                        var sample = 1
                        while (bounds.outWidth / sample > 512 || bounds.outHeight / sample > 512) sample *= 2
                        val options = BitmapFactory.Options().apply { inSampleSize = sample.coerceAtLeast(1) }
                        context.contentResolver.openInputStream(Uri.parse(uri))?.use { BitmapFactory.decodeStream(it, null, options) }
                    }
                }.getOrNull()
                post {
                    val oldBitmap = bitmap
                    bitmap = loaded
                    bitmapUri = sourceKey
                    loading = false
                    if (oldBitmap !== loaded) runCatching { oldBitmap?.recycle() }
                    invalidate()
                }
            }.start()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val now = SystemClock.uptimeMillis()
            val density = resources.displayMetrics.density
            loadBitmapIfNeeded()
            val cfg = ConfigManager.getDefaultConfig()
            val fadeMs = cfg.getIntOrDefault("tnt.touch.visual.trail.fade", 680).coerceIn(120, 1800)
            val maxPoints = cfg.getIntOrDefault("tnt.touch.visual.trail.length", 48).coerceIn(8, 128)
            val points = synchronized(trail) {
                trail.removeAll { now - it.time > fadeMs }
                if (trail.size > maxPoints) trail.subList(0, trail.size - maxPoints).clear()
                trail.toList()
            }
            val image = bitmap
            val trailMode = cfg.getStringOrDefault("tnt.touch.visual.trail.mode", "image")
            if (image != null && trailMode == "image") {
                val size = cfg.getIntOrDefault("tnt.touch.visual.trail.image.size", 26).coerceIn(8, 80) * density
                val opacity = cfg.getIntOrDefault("tnt.touch.visual.trail.image.alpha", 85).coerceIn(10, 100) / 100f
                val rotate = cfg.getBooleanOrDefault("tnt.touch.visual.trail.image.rotate", true)
                points.forEach { point ->
                    val fade = (1f - (now - point.time).toFloat() / fadeMs).coerceIn(0f, 1f)
                    val dst = RectF(point.x - size / 2f, point.y - size / 2f, point.x + size / 2f, point.y + size / 2f)
                    paint.alpha = (255 * opacity * fade).toInt()
                    if (rotate) {
                        canvas.save()
                        canvas.rotate(point.rotation, point.x, point.y)
                        canvas.drawBitmap(image, null, dst, paint)
                        canvas.restore()
                    } else {
                        canvas.drawBitmap(image, null, dst, paint)
                    }
                }
            }
            val hits = synchronized(impacts) {
                impacts.removeAll { now - it.time > 900L }
                impacts.toList()
            }
            hits.forEach { drawHit(canvas, it, now, density) }
            if (points.isNotEmpty() || hits.isNotEmpty()) postInvalidateDelayed(16L)
        }

        private fun drawHit(canvas: Canvas, hit: Impact, now: Long, density: Float) {
            val fade = (1f - (now - hit.time) / 900f).coerceIn(0f, 1f)
            val alpha = (190 * fade).toInt()
            val rect = hit.rect
            paint.style = Paint.Style.FILL
            paint.color = 0x55FF234F
            paint.alpha = (65 * fade).toInt()
            canvas.drawRoundRect(rect, 5f * density, 5f * density, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = (1.2f + hit.damage * 1.5f) * density
            paint.color = 0xFFFF3D59.toInt()
            paint.alpha = alpha
            canvas.drawRoundRect(rect, 5f * density, 5f * density, paint)

            val radius = (minOf(rect.width(), rect.height()) * .48f * hit.rangeScale).coerceAtLeast(18f * density).coerceAtMost(maxOf(width, height) * .45f)
            val crack = Path()
            for (i in 0 until 10) {
                val angle = Math.PI * 2.0 * i / 10.0
                val endX = hit.x + kotlin.math.cos(angle).toFloat() * radius
                val endY = hit.y + kotlin.math.sin(angle).toFloat() * radius
                crack.moveTo(hit.x, hit.y)
                crack.lineTo(hit.x + (endX - hit.x) * .58f - 2f * density, hit.y + (endY - hit.y) * .58f + 2f * density)
                crack.lineTo(endX, endY)
            }
            paint.strokeWidth = 1.1f * density
            paint.color = 0xFFFFDDE3.toInt()
            paint.alpha = alpha
            canvas.drawPath(crack, paint)

            val width = rect.width().coerceAtLeast(34f * density)
            val height = 5f * density
            val left = rect.left.coerceIn(0f, (this.width - width).coerceAtLeast(0f))
            val top = (rect.top - 9f * density).coerceAtLeast(2f * density)
            val bar = RectF(left, top, left + width, top + height)
            paint.style = Paint.Style.FILL
            paint.color = 0xCC202431.toInt()
            paint.alpha = alpha
            canvas.drawRoundRect(bar, height, height, paint)
            bar.right = bar.left + bar.width() * (1f - hit.damage)
            paint.color = 0xFFFF3D59.toInt()
            paint.alpha = alpha
            canvas.drawRoundRect(bar, height, height, paint)
        }
    }
}
