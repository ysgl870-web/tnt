package moe.ono.hooks.item.developer

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.util.Base64
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import moe.ono.config.ConfigManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import kotlin.math.min

/** Local appearance samples only. No live Views, host models or click listeners are saved. */
internal object QQInspectorCollectedControls {
    private const val STORAGE_KEY = "tnt_qq_inspector_collected_controls_v1"
    private const val MAX_RECORDS = 220
    private const val MAX_PREVIEW_LENGTH = 30_000
    private const val MAX_STORE_LENGTH = 1_050_000
    private const val PREVIEW_EDGE = 144

    private fun readArray(): JSONArray = runCatching {
        JSONArray(ConfigManager.getDefaultConfig().getStringOrDefault(STORAGE_KEY, "[]"))
    }.getOrDefault(JSONArray())

    private fun digest(value: String): String = runCatching {
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .take(12).joinToString("") { "%02x".format(it) }
    }.getOrDefault(value.hashCode().toString(16))

    private fun resourceName(view: View): String = if (view.id != View.NO_ID) {
        runCatching { view.resources.getResourceName(view.id) }
            .getOrDefault("0x" + view.id.toString(16))
    } else "NO_ID"

    private fun parentName(view: View): String {
        val parent = view.parent as? ViewGroup ?: return "ROOT"
        return parent.javaClass.name + "/" + resourceName(parent)
    }

    private fun colorFromBackground(view: View): Int? =
        view.backgroundTintList?.defaultColor
            ?: (view.background as? ColorDrawable)?.color
            ?: (view.background as? GradientDrawable)?.color?.defaultColor

    /** Scale the entire view, including wide toolbars. Do not rasterize protected descendants. */
    fun preview(view: View): Bitmap? = runCatching {
        if (!view.isAttachedToWindow || !view.isShown || view.width <= 0 || view.height <= 0 ||
            !view.getGlobalVisibleRect(Rect()) || !QQInspectorControls.safeSubtree(view)) return null
        val scale = min(1f, PREVIEW_EDGE.toFloat() / maxOf(view.width, view.height))
        val width = (view.width * scale).toInt().coerceAtLeast(1)
        val height = (view.height * scale).toInt().coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(scale, scale)
        view.draw(canvas)
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        if (pixels.any { it ushr 24 != 0 }) bitmap else {
            bitmap.recycle()
            null
        }
    }.getOrNull()

    @Suppress("DEPRECATION") // WEBP with alpha is available on Android 10 too.
    private fun encodePreview(bitmap: Bitmap): String? {
        return try {
            val stream = ByteArrayOutputStream()
            if (!bitmap.compress(Bitmap.CompressFormat.WEBP, 68, stream) || stream.size() > 22_000) null
            else Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP)
        } finally {
            bitmap.recycle()
        }
    }

    private fun kindOf(view: View): String = when {
        view is ImageView -> "IMAGE"
        QQInspectorControls.canEditText(view) -> "TEXT"
        view is ViewGroup -> "CONTAINER"
        else -> "CONTROL"
    }

    private fun toRecord(activity: Activity, node: InspectorNode): JSONObject? {
        val view = node.view
        if (view.parent !is ViewGroup || view.id == android.R.id.content || !view.isAttachedToWindow ||
            !view.isShown || view.alpha <= 0f || !view.getGlobalVisibleRect(Rect()) ||
            !QQInspectorControls.safeSubtree(view)) return null
        val root = view.rootView
        if (view is ViewGroup && view.width.toLong() * view.height > root.width.toLong() * root.height / 2) return null
        val kind = kindOf(view)
        val text = if (kind == "TEXT") QQInspectorControls.text(view)?.toString()?.take(240)?.takeIf { it.isNotBlank() } else null
        val parent = parentName(view)
        val textColor = (view as? TextView)?.currentTextColor
        val textSize = (view as? TextView)?.textSize
        val backgroundColor = colorFromBackground(view)
        // A missing frame or a changed compression setting must not create a duplicate sample.
        val path = buildString {
            var current = view
            repeat(5) {
                val group = current.parent as? ViewGroup ?: return@buildString
                append(group.indexOfChild(current)).append('/')
                current = group
            }
        }
        val identity = listOf(activity.javaClass.name, view.javaClass.name, resourceName(view), parent,
            path, kind, text.orEmpty(), textColor, textSize, backgroundColor, view.alpha).joinToString("|")
        val now = System.currentTimeMillis()
        return JSONObject()
            .put("id", digest(identity))
            .put("activity", activity.javaClass.name)
            .put("class", view.javaClass.name)
            .put("resource", resourceName(view))
            .put("parent", parent)
            .put("kind", kind)
            .put("title", text?.take(48)?.replace('\n', ' ') ?: resourceName(view).substringAfterLast('/').takeIf { it != "NO_ID" } ?: view.javaClass.simpleName)
            .put("textContent", text.orEmpty())
            .put("hasText", text != null)
            .put("textColor", textColor ?: 0)
            .put("hasTextColor", textColor != null)
            .put("textSizePx", textSize ?: 0f)
            .put("backgroundColor", backgroundColor ?: 0)
            .put("hasBackgroundColor", backgroundColor != null)
            .put("backgroundClass", view.background?.javaClass?.name.orEmpty())
            .put("alpha", view.alpha.toDouble())
            .put("width", view.width)
            .put("height", view.height)
            .put("clickable", view.isClickable)
            .put("firstSeen", now)
            .put("lastSeen", now)
            .put("seenCount", 1)
    }

    private val encoder = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val epoch = java.util.concurrent.atomic.AtomicLong()
    private val main = android.os.Handler(Looper.getMainLooper())
    @Volatile private var pending: List<JSONObject> = emptyList()

    // View.draw must stay on the UI thread. Bound its frame budget and keep at most four
    // bitmaps in flight. A new scan or a delete invalidates the previous writer.
    fun capture(activity: Activity, nodes: List<InspectorNode>) {
        if (activity.isFinishing || activity.isDestroyed || nodes.isEmpty()) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { capture(activity, nodes) }
            return
        }
        val ticket = epoch.incrementAndGet()
        pending = emptyList()
        val ordered = nodes.sortedBy { if (it.view is ViewGroup && !it.clickable) 1 else 0 }
        val fresh = LinkedHashMap<String, JSONObject>()
        var index = 0
        var length = 2
        val decor = activity.window.decorView
        encoder.execute {
            val previous = stored().associateBy { it.optString("id") }
            fun nextFrame() {
                if (epoch.get() != ticket || activity.isDestroyed || activity.isFinishing || !decor.isAttachedToWindow) return
                val batch = ArrayList<Pair<JSONObject, Bitmap?>>(4)
                val start = System.nanoTime()
                while (index < ordered.size && batch.size < 4 && System.nanoTime() - start < 3_000_000L) {
                    val node = ordered[index++]
                    val row = runCatching { toRecord(activity, node) }.getOrNull() ?: continue
                    val id = row.optString("id")
                    if (id in fresh) continue
                    val old = previous[id]
                    if (old != null) {
                        row.put("firstSeen", old.optLong("firstSeen", row.optLong("firstSeen")))
                        row.put("seenCount", old.optInt("seenCount") + 1)
                    }
                    val cached = old?.optString("previewBase64").orEmpty()
                    val stable = row.optString("kind") == "TEXT" && cached.isNotBlank() && old != null &&
                        old.optInt("width") == node.view.width && old.optInt("height") == node.view.height
                    batch.add(row to if (stable) null else preview(node.view))
                }
                encoder.execute batchWork@{
                    for ((row, bitmap) in batch) {
                        if (epoch.get() != ticket) { bitmap?.recycle(); continue }
                        val id = row.optString("id")
                        val encoded = bitmap?.let { runCatching { encodePreview(it) }.getOrNull() }
                        row.put("previewBase64", encoded ?: previous[id]?.optString("previewBase64").orEmpty())
                        val size = row.toString().length + 1
                        if (id !in fresh && fresh.size < MAX_RECORDS && length + size <= MAX_STORE_LENGTH) {
                            fresh[id] = row
                            length += size
                        }
                    }
                    synchronized(this) {
                        if (epoch.get() != ticket) return@batchWork
                        pending = fresh.values.toList()
                    }
                    if (index < ordered.size && fresh.size < MAX_RECORDS && length < MAX_STORE_LENGTH - 512) {
                        main.post { if (ticket == epoch.get() && decor.isAttachedToWindow) decor.postOnAnimation { nextFrame() } }
                    } else if (fresh.isNotEmpty()) {
                        val rows = JSONArray(fresh.values.toList())
                        for ((id, old) in previous) {
                            if (rows.length() >= MAX_RECORDS) break
                            if (id in fresh) continue
                            val size = old.toString().length + 1
                            if (length + size <= MAX_STORE_LENGTH) { rows.put(old); length += size }
                        }
                        val json = rows.toString()
                        synchronized(this) {
                            if (epoch.get() == ticket) {
                                ConfigManager.getDefaultConfig().edit().putString(STORAGE_KEY, json).apply()
                                pending = emptyList()
                            }
                        }
                    }
                }
            }
            main.post { if (ticket == epoch.get() && decor.isAttachedToWindow) decor.postOnAnimation { nextFrame() } }
        }
    }

    private fun stored(): List<JSONObject> = runCatching {
        val array = readArray()
        (0 until array.length()).mapNotNull { array.optJSONObject(it) }
            .sortedByDescending { it.optLong("lastSeen") }
    }.getOrDefault(emptyList())

    @Synchronized
    fun all(): List<JSONObject> = (pending + stored()).distinctBy { it.optString("id") }.take(MAX_RECORDS)

    @Synchronized
    fun count(): Int = all().size

    @Synchronized
    fun delete(id: String): Boolean {
        val old = JSONArray(all())
        epoch.incrementAndGet()
        pending = emptyList()
        val next = JSONArray()
        var removed = false
        for (i in 0 until old.length()) {
            val row = old.optJSONObject(i) ?: continue
            if (row.optString("id") == id) removed = true else next.put(row)
        }
        if (removed) ConfigManager.getDefaultConfig().edit().putString(STORAGE_KEY, next.toString()).apply()
        return removed
    }

    @Synchronized
    fun clear(): Int {
        val count = all().size
        epoch.incrementAndGet()
        pending = emptyList()
        ConfigManager.getDefaultConfig().edit().putString(STORAGE_KEY, "[]").apply()
        return count
    }

    fun decodePreview(encoded: String): Bitmap? = runCatching {
        if (encoded.length !in 8..MAX_PREVIEW_LENGTH) return null
        val bytes = Base64.decode(encoded, Base64.DEFAULT)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..PREVIEW_EDGE || bounds.outHeight !in 1..PREVIEW_EDGE) return null
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }.getOrNull()

    /** Older and hardware-only records get a recognizable badge, never a fake replacement image. */
    fun thumbnail(record: JSONObject): Bitmap {
        decodePreview(record.optString("previewBase64"))?.let { return it }
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(TNTColors.paperRaised)
        val glyph = when (record.optString("kind")) {
            "TEXT" -> record.optString("textContent").trim().take(2).ifBlank { "T" }
            "IMAGE" -> "图"
            "CONTAINER" -> "框"
            else -> "控"
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TNTColors.ink
            textSize = 36f
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(glyph, 48f, 60f, paint)
        if (record.optBoolean("hasBackgroundColor")) {
            paint.color = record.optInt("backgroundColor")
            canvas.drawRect(12f, 76f, 84f, 86f, paint)
        }
        return bitmap
    }

    /** Prefer a native label/image (including a unique child); otherwise use a restorable cover. */
    fun resolveTarget(target: View, record: JSONObject): View {
        if (target !is ViewGroup) return target
        val children = when (record.optString("kind")) {
            "TEXT" -> QQInspectorControls.descendants(target, QQInspectorControls::canEditText)
            "IMAGE" -> QQInspectorControls.descendants(target) { it is ImageView }
            else -> emptyList()
        }
        return children.singleOrNull() ?: target
    }

    fun applyTemplate(target: View, record: JSONObject): Int {
        if (!target.isAttachedToWindow || !target.isShown || !QQInspectorControls.safeSubtree(target)) return 0
        var changed = 0
        val encoded = record.optString("previewBase64")
        if (record.optBoolean("hasText") && QQInspectorControls.canEditText(target)) {
            val text = record.optString("textContent").take(240)
            if (QQInspectorGeometry.setText(target, text)) changed++
            else if (QQInspectorControls.text(target)?.toString() != text) return 0
            if (target is TextView) {
                if (record.optBoolean("hasTextColor") && target.currentTextColor != record.optInt("textColor") &&
                    QQInspectorGeometry.setTextColor(target, record.optInt("textColor"))) changed++
                val px = record.optDouble("textSizePx", 0.0).toFloat()
                if (px > 0f && kotlin.math.abs(px - target.textSize) > .5f &&
                    QQInspectorGeometry.setTextSizeSp(target, (px / target.resources.displayMetrics.scaledDensity).coerceIn(6f, 48f))) changed++
            }
        } else if (target is ImageView && encoded.isNotBlank()) {
            val bitmap = decodePreview(encoded) ?: return 0
            if (QQInspectorGeometry.setImageBitmap(target, bitmap)) changed++ else return 0
        } else if (encoded.isNotBlank()) {
            if (QQInspectorGeometry.setTemplateCover(target, encoded)) changed++ else return 0
        } else if (record.optBoolean("hasText") || record.optString("kind") == "IMAGE") {
            return 0
        }
        if (record.optBoolean("hasBackgroundColor") && colorFromBackground(target) != record.optInt("backgroundColor") &&
            QQInspectorGeometry.setBackgroundColor(target, record.optInt("backgroundColor"))) changed++
        val alpha = record.optDouble("alpha", 1.0).toFloat().coerceIn(0.1f, 1f)
        if (kotlin.math.abs(target.alpha - alpha) > .001f && QQInspectorGeometry.setAlpha(target, alpha)) changed++
        if (changed > 0) QQInspectorGeometry.applySameClassFollow(target)
        return changed
    }
}
