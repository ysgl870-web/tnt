package moe.ono.hooks.item.developer

import android.app.AlertDialog
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.util.Base64
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import com.tencent.qqnt.kernel.nativeinterface.MsgRecord
import moe.ono.config.ConfigManager
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.Logger
import moe.ono.util.ContextUtils
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

@HookItem(
    path = "抓取区/字体库管理",
    description = "查看收藏的 QQ 字体、添加字体 ID、导入本地 TTF/OTF，并选择发送字体或本机显示字体。"
)
class TNTFontLibraryEntry : BaseClickableFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) = Unit
    override fun onClick(context: Context) = TNTFontLibrary.show(context)
}

/**
 * Local QQ VAS font collection. Message font IDs are learned from received messages;
 * optional TTF/OTF files are used only for this device's own TextView rendering.
 */
object TNTFontLibrary {
    private const val KEY = "tnt.font.library.v1"
    private const val SEND_KEY = "tnt.font.active.send.id"
    private const val TTF_KEY = "tnt.font.active.ttf.path"
    private const val TTF_ON_KEY = "tnt.font.active.ttf.on"
    private const val SNAPSHOT = "font_library.json"
    private val typefaceCache = ConcurrentHashMap<String, Typeface>()
    private val fontResolver = Executors.newSingleThreadExecutor()
    @Volatile private var activeTypefaceCache: Typeface? = null
    @Volatile private var activeTypefaceKey: String? = null

    private fun localDataDir(): File? = runCatching {
        ConfigManager.getDefaultConfig().file?.parentFile?.let { File(it, "tnt_local_data") }
    }.getOrNull()

    private fun read(): JSONArray {
        val durable = runCatching {
            localDataDir()?.let { File(it, SNAPSHOT) }?.takeIf { it.isFile }
                ?.let { JSONArray(it.readText(Charsets.UTF_8)) }
        }.getOrNull()
        if (durable != null) return durable
        return runCatching {
            JSONArray(ConfigManager.getDefaultConfig().getStringOrDefault(KEY, "[]"))
        }.getOrDefault(JSONArray())
    }

    private fun persist(rows: JSONArray) {
        val json = rows.toString()
        runCatching { ConfigManager.getDefaultConfig().edit().putString(KEY, json).commit() }
        runCatching { ConfigManager.getCache().edit().putString(KEY, json).commit() }
        runCatching {
            val dir = localDataDir() ?: return@runCatching
            if (!dir.exists() && !dir.mkdirs()) return@runCatching
            val target = File(dir, SNAPSHOT)
            val temp = File(dir, "$SNAPSHOT.tmp")
            FileOutputStream(temp).use {
                it.write(json.toByteArray(Charsets.UTF_8))
                it.fd.sync()
            }
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        }.onFailure { Logger.w("TNT font library snapshot failed: " + it.javaClass.simpleName) }
    }

    fun count(): Int = read().length()

    /** Export QQ font metadata and small local TTF/OTF files for the user's own QQ account. */
    fun exportCloudJson(): String {
        val rows = read()
        require(rows.length() <= 100) { "字体收藏超过云端单次 100 条限制，请先清理重复记录" }
        val fonts = JSONArray()
        var totalBytes = 0L
        for (index in 0 until rows.length()) {
            val row = rows.optJSONObject(index) ?: continue
            val id = row.optString("id").trim()
            if (!id.matches(Regex("[A-Za-z0-9._:-]{1,120}"))) continue
            val fontId = row.optInt("fontId", 0)
            val item = JSONObject()
                .put("id", id)
                .put("fontId", fontId)
                .put("name", row.optString("name").ifBlank { id }.take(80))
                .put("imageUrl", row.optString("imageUrl"))
            val localPath = row.optString("ttfPath")
            if (localPath.isNotBlank()) {
                val file = File(localPath)
                require(file.isFile && file.length() > 0L) { "字体文件不存在：${row.optString("name")}" }
                require(file.length() <= 2L * 1024L * 1024L) { "字体文件超过单个 2 MB 限制：${file.name}" }
                val bytes = file.readBytes()
                val magic = if (bytes.size >= 4) String(bytes, 0, 4, Charsets.US_ASCII) else ""
                val format = when {
                    bytes.copyOfRange(0, 4).contentEquals(byteArrayOf(0, 1, 0, 0)) -> "ttf"
                    magic == "OTTO" -> "otf"
                    magic == "wOFF" -> "woff"
                    magic == "wOF2" -> "woff2"
                    else -> throw IllegalArgumentException("字体文件格式不受支持：${file.name}")
                }
                totalBytes += bytes.size
                require(totalBytes <= 5L * 1024L * 1024L) { "字体文件总量超过 5 MB 限制，请分批上传" }
                item.put("format", format)
                    .put("data", Base64.encodeToString(bytes, Base64.NO_WRAP))
                    .put("sha256", MessageDigest.getInstance("SHA-256").digest(bytes)
                        .joinToString("") { "%02x".format(it) })
            }
            fonts.put(item)
        }
        require(fonts.length() > 0) { "字体库为空，没有可上传的数据" }
        return JSONObject().put("format", "TNT-FONTS").put("version", 1)
            .put("exportedAt", System.currentTimeMillis()).put("fonts", fonts).toString()
    }

    /** Merge downloaded fonts by stable font ID. Local files are restored into TNT's private folder. */
    fun importCloudJson(context: Context, raw: String): Int {
        val root = JSONObject(raw)
        val fonts = root.optJSONObject("backup")?.optJSONArray("fonts")
            ?: root.optJSONArray("fonts")
            ?: root.optJSONObject("data")?.optJSONObject("backup")?.optJSONArray("fonts")
            ?: throw IllegalArgumentException("云端字体备份缺少 fonts 列表")
        val current = read()
        val fontDir = File(context.filesDir, "tnt_fonts/cloud")
        var merged = 0
        for (index in 0 until fonts.length()) {
            val incoming = fonts.optJSONObject(index) ?: continue
            val id = incoming.optString("id").trim()
            if (!id.matches(Regex("[A-Za-z0-9._:-]{1,120}"))) continue
            val name = incoming.optString("name").trim().ifBlank { id }.take(80)
            val fontId = incoming.optInt("fontId", 0)
            var restoredPath = ""
            val encoded = incoming.optString("data")
            if (encoded.isNotBlank()) {
                val bytes = runCatching { Base64.decode(encoded, Base64.DEFAULT) }
                    .getOrElse { throw IllegalArgumentException("字体数据损坏：$name") }
                require(bytes.isNotEmpty() && bytes.size <= 2 * 1024 * 1024) { "字体文件大小无效：$name" }
                val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
                    .joinToString("") { "%02x".format(it) }
                val expected = incoming.optString("sha256")
                require(expected.isBlank() || expected.equals(hash, true)) { "字体 SHA-256 校验失败：$name" }
                val magic = if (bytes.size >= 4) String(bytes, 0, 4, Charsets.US_ASCII) else ""
                val format = when {
                    bytes.copyOfRange(0, 4).contentEquals(byteArrayOf(0, 1, 0, 0)) -> "ttf"
                    magic == "OTTO" -> "otf"
                    magic == "wOFF" -> "woff"
                    magic == "wOF2" -> "woff2"
                    else -> throw IllegalArgumentException("字体文件格式不受支持：$name")
                }
                if (!fontDir.exists() && !fontDir.mkdirs()) throw IllegalStateException("无法创建本地字体目录")
                val safeName = id.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)
                val target = File(fontDir, "$safeName.$format")
                val temp = File(fontDir, "$safeName.$format.tmp")
                FileOutputStream(temp).use { output ->
                    output.write(bytes)
                    output.fd.sync()
                }
                if (!temp.renameTo(target)) {
                    temp.copyTo(target, overwrite = true)
                    temp.delete()
                }
                restoredPath = target.absolutePath
                if (format == "ttf" || format == "otf") {
                    runCatching { Typeface.createFromFile(target) }.onSuccess {
                        typefaceCache[target.absolutePath] = it
                    }
                }
            }
            var old: JSONObject? = null
            for (position in 0 until current.length()) {
                val candidate = current.optJSONObject(position) ?: continue
                if (candidate.optString("id") == id) { old = candidate; break }
            }
            val row = old ?: JSONObject().put("id", id).also { current.put(it) }
            row.put("id", id).put("fontId", fontId).put("name", name)
            if (incoming.optString("imageUrl").startsWith("https://")) row.put("imageUrl", incoming.optString("imageUrl"))
            if (restoredPath.isNotBlank()) {
                row.put("ttfPath", restoredPath).put("size", File(restoredPath).length())
            }
            if (fontId > 0 && !row.has("createdAt")) row.put("createdAt", System.currentTimeMillis())
            merged++
        }
        persist(current)
        return merged
    }

    fun addFontId(fontId: Int, name: String? = null, note: String? = null): JSONObject? {
        if (fontId <= 0) return null
        val id = "vas:$fontId"
        val rows = read()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            if (row.optString("id") == id) {
                if (!name.isNullOrBlank() && row.optString("name").startsWith("字体 ")) {
                    row.put("name", name.take(40)).put("nameCustom", true)
                }
                if (!note.isNullOrBlank()) row.put("note", note.take(120))
                persist(rows)
                return row
            }
        }
        val entry = JSONObject()
            .put("id", id)
            .put("fontId", fontId)
            .put("name", name?.takeIf { it.isNotBlank() }?.take(40) ?: "字体 $fontId")
            .put("nameCustom", !name.isNullOrBlank())
            .put("note", note.orEmpty())
            .put("createdAt", System.currentTimeMillis())
        rows.put(entry)
        persist(rows)
        return entry
    }

    fun addLocalFont(file: File, name: String? = null): JSONObject? {
        if (!file.isFile || file.length() <= 0L) return null
        val typeface = runCatching { Typeface.createFromFile(file) }.getOrNull() ?: return null
        typefaceCache[file.absolutePath] = typeface
        val id = "ttf:" + file.absolutePath.hashCode().toUInt().toString(16)
        val rows = read()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            if (row.optString("id") == id) {
                row.put("ttfPath", file.absolutePath)
                persist(rows)
                return row
            }
        }
        val entry = JSONObject()
            .put("id", id)
            .put("fontId", 0)
            .put("name", name?.takeIf { it.isNotBlank() }?.take(40) ?: file.nameWithoutExtension.take(40))
            .put("ttfPath", file.absolutePath)
            .put("size", file.length())
            .put("createdAt", System.currentTimeMillis())
        rows.put(entry)
        persist(rows)
        return entry
    }

    fun captureFromRecord(record: MsgRecord?) {
        if (record == null) return
        val attrs = runCatching { record.msgAttrs }.getOrNull() ?: return
        runCatching {
            attrs.values.forEach { value ->
                val vas = value?.vasMsgInfo ?: return@forEach
                val font = vas.vasFont ?: return@forEach
                val id = font.fontId ?: 0
                if (id > 0) {
                    val sender = runCatching { record.sendNickName }.getOrNull().orEmpty()
                    addFontId(id, null, if (sender.isNotBlank()) "捕获自 $sender" else null)
                }
            }
        }.onFailure { Logger.w("TNT font capture failed: " + it.javaClass.simpleName) }
    }

    fun activeSendFontId(): Int = runCatching {
        ConfigManager.getDefaultConfig().getIntOrDefault(SEND_KEY, 0)
    }.getOrDefault(0)

    fun setSendFontId(id: Int) {
        ConfigManager.getDefaultConfig().edit().putInt(SEND_KEY, id.coerceAtLeast(0)).apply()
    }

    fun isLocalDisplayOn(): Boolean = runCatching {
        ConfigManager.getDefaultConfig().getBooleanOrFalse(TTF_ON_KEY)
    }.getOrDefault(false)

    fun setLocalDisplayOn(enabled: Boolean) {
        ConfigManager.getDefaultConfig().edit().putBoolean(TTF_ON_KEY, enabled).apply()
        activeTypefaceCache = null
        activeTypefaceKey = null
    }

    fun activeLocalPath(): String = runCatching {
        ConfigManager.getDefaultConfig().getStringOrDefault(TTF_KEY, "")
    }.getOrDefault("")

    fun setActiveLocalPath(path: String) {
        ConfigManager.getDefaultConfig().edit().putString(TTF_KEY, path).apply()
        activeTypefaceCache = null
        activeTypefaceKey = null
    }

    fun activeTypeface(): Typeface? {
        if (!isLocalDisplayOn()) return null
        val path = activeLocalPath()
        if (path.isBlank()) return null
        if (activeTypefaceKey == path && activeTypefaceCache != null) return activeTypefaceCache
        val typeface = typefaceCache[path] ?: runCatching { Typeface.createFromFile(path) }.getOrNull()
        if (typeface != null) {
            typefaceCache[path] = typeface
            activeTypefaceCache = typeface
            activeTypefaceKey = path
        }
        return typeface
    }

    private fun remove(id: String) {
        val rows = read()
        val removed = (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }
            .firstOrNull { it.optString("id") == id }
        for (i in rows.length() - 1 downTo 0) {
            if (rows.optJSONObject(i)?.optString("id") == id) rows.remove(i)
        }
        persist(rows)
        if (removed?.optString("ttfPath") == activeLocalPath()) {
            setLocalDisplayOn(false)
            setActiveLocalPath("")
        }
        if (removed?.optInt("fontId", 0) == activeSendFontId()) setSendFontId(0)
    }

    fun preview(entry: JSONObject, width: Int = 640, height: Int = 190): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val scale = width / 320f
        canvas.drawRoundRect(
            RectF(0f, 0f, width.toFloat(), height.toFloat()),
            16f * scale, 16f * scale,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF21A2B45.toInt() }
        )
        canvas.drawRoundRect(
            RectF(1f, 1f, width - 1f, height - 1f),
            16f * scale, 16f * scale,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f * scale
                color = 0xFF3E6FA8.toInt()
            }
        )
        val typeface = entry.optString("ttfPath").takeIf { it.isNotBlank() }
            ?.let { typefaceCache[it] ?: runCatching { Typeface.createFromFile(it) }.getOrNull() }
            ?: Typeface.DEFAULT_BOLD
        val title = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.typeface = typeface
            color = Color.WHITE
            textSize = 46f * scale
        }
        canvas.drawText("永和九年 TNT", 22f * scale, 78f * scale, title)
        val sub = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.typeface = typeface
            color = 0xFF9CC4EA.toInt()
            textSize = 25f * scale
        }
        canvas.drawText("ABCDefg 0123 你好世界", 22f * scale, 128f * scale, sub)
        val meta = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF6E8FB5.toInt()
            textSize = 21f * scale
        }
        val fontId = entry.optInt("fontId", 0)
        canvas.drawText(if (fontId > 0) "ID $fontId" else entry.optString("name"), 22f * scale, 168f * scale, meta)
        return bitmap
    }

    fun show(context: Context) {
        val rows = read()
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 10, 16, 10)
        }
        root.addView(TextView(context).apply {
            text = "发送字体：${if (activeSendFontId() > 0) "ID ${activeSendFontId()}" else "未启用"} · 本机字体：${if (isLocalDisplayOn()) "已开启" else "关闭"}"
            textSize = 12f
            setTextColor(TNTColors.textSecondary)
            setPadding(0, 0, 0, 10)
        })
        val cloudActions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(context, 4), 0, dp(context, 12))
        }
        cloudActions.addView(Button(context).apply {
            text = "上传字体到云端"
            isAllCaps = false
            setOnClickListener {
                runCatching { exportCloudJson() }.onSuccess { payload ->
                    moe.ono.util.TNTCloudPresence.uploadFontBackup(payload) { ok, message ->
                        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                    }
                }.onFailure {
                    Toast.makeText(context, "准备字体备份失败：${it.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
                }
            }
        }, LinearLayout.LayoutParams(0, dp(context, 44), 1f).apply { marginEnd = dp(context, 6) })
        cloudActions.addView(Button(context).apply {
            text = "从云端下发"
            isAllCaps = false
            setOnClickListener {
                moe.ono.util.TNTCloudPresence.downloadFontBackup { ok, payload, message ->
                    if (ok) {
                        runCatching { importCloudJson(context, payload) }.onSuccess { count ->
                            Toast.makeText(context, "字体同步完成：合并 $count 条 · $message", Toast.LENGTH_LONG).show()
                        }.onFailure {
                            Toast.makeText(context, "字体下载成功，但本地合并失败：${it.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
                        }
                    } else Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                }
            }
        }, LinearLayout.LayoutParams(0, dp(context, 44), 1f).apply { marginStart = dp(context, 6) })
        root.addView(cloudActions, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ))
        if (rows.length() == 0) {
            root.addView(TextView(context).apply {
                text = "字体库为空。开启「字体库与重定向」后，收到带字体的消息会自动收录；也可以手动添加字体 ID 或导入 TTF/OTF。"
                textSize = 13f
                setTextColor(TNTColors.textPrimary)
                setPadding(0, 8, 0, 8)
            })
        }
        for (i in 0 until rows.length()) {
            val entry = rows.optJSONObject(i) ?: continue
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(6, 6, 6, 6)
                background = TNTUi.rounded(context, TNTColors.cardBackground, TNTColors.cardStroke, 12)
            }
            val imageView = ImageView(context).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                val cached = entry.optString("imagePath").takeIf { it.isNotBlank() }?.let { File(it) }
                    ?.takeIf { it.isFile }?.let { runCatching { BitmapFactory.decodeFile(it.absolutePath) }.getOrNull() }
                setImageBitmap(cached ?: preview(entry))
                contentDescription = "字体预览图"
            }
            row.addView(imageView, LinearLayout.LayoutParams(dp(context, 132), dp(context, 72)))
            val textBlock = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(context, 10), 0, dp(context, 4), 0)
            }
            val nameView = TextView(context).apply {
                text = entry.optString("name").ifBlank { "未命名字体" }
                textSize = 13f
                setTextColor(TNTColors.textPrimary)
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                maxLines = 2
            }
            textBlock.addView(nameView)
            textBlock.addView(TextView(context).apply {
                text = if (entry.optInt("fontId", 0) > 0) "QQ 字体 ID  " + entry.optInt("fontId") else "本地 TTF / OTF"
                textSize = 10.5f
                setTextColor(TNTColors.textMuted)
                setPadding(0, dp(context, 5), 0, 0)
            })
            textBlock.addView(TextView(context).apply {
                text = if (entry.optString("imagePath").isNotBlank()) "官方预览已获取" else "正在尝试获取官方名称与图片…"
                textSize = 9.5f
                setTextColor(TNTColors.accent)
                setPadding(0, dp(context, 3), 0, 0)
            })
            row.addView(textBlock, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.setOnClickListener { showDetail(context, entry) }
            root.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(context, 8) })
            if (entry.optInt("fontId", 0) > 0) {
                resolveFontDetailAsync(context, entry.optInt("fontId"), entry, imageView, nameView)
            }
        }
        val scroll = ScrollView(context).apply { addView(root) }
        AlertDialog.Builder(context)
            .setTitle("TNT 字体库 · ${rows.length()} 个")
            .setView(scroll)
            .setPositiveButton("添加字体 ID") { _, _ -> showAddFontIdDialog(context) }
            .setNeutralButton("导入本地字体") { _, _ -> showImportDialog(context) }
            .setNegativeButton("关闭", null)
            .showTNTStarfield(context)
    }

    private fun showDetail(context: Context, entry: JSONObject) {
        val fontId = entry.optInt("fontId", 0)
        val path = entry.optString("ttfPath")
        val actions = ArrayList<String>()
        if (fontId > 0) {
            actions.add("获取官方字体名称与预览图")
            actions.add("查看 QQ 官方字体详情")
            actions.add("把发送字体设为 ID $fontId")
            actions.add("关闭发送字体")
            actions.add("复制字体 ID")
        }
        if (path.isNotBlank()) {
            actions.add("用这个字体显示本机文字")
            actions.add("关闭本机字体显示")
        }
        actions.add("删除这条收藏")
        AlertDialog.Builder(context)
            .setTitle(entry.optString("name").ifBlank { "字体详情" })
            .setItems(actions.toTypedArray()) { _, which ->
                when (actions[which]) {
                    "获取官方字体名称与预览图" -> {
                        resolveFontDetailAsync(context, fontId, entry, null, null, force = true)
                        Toast.makeText(context, "已开始获取字体名称与官方预览图", Toast.LENGTH_SHORT).show()
                    }
                    "查看 QQ 官方字体详情" -> openOfficialFontDetail(context, fontId)
                    "把发送字体设为 ID $fontId" -> {
                        setSendFontId(fontId)
                        Toast.makeText(context, "已选择发送字体 ID $fontId", Toast.LENGTH_SHORT).show()
                    }
                    "关闭发送字体" -> {
                        setSendFontId(0)
                        Toast.makeText(context, "已关闭发送字体重定向", Toast.LENGTH_SHORT).show()
                    }
                    "复制字体 ID" -> copy(context, fontId.toString())
                    "用这个字体显示本机文字" -> {
                        setActiveLocalPath(path)
                        setLocalDisplayOn(true)
                        Toast.makeText(context, "已开启本机字体显示；部分页面需重启 QQ", Toast.LENGTH_LONG).show()
                    }
                    "关闭本机字体显示" -> {
                        setLocalDisplayOn(false)
                        Toast.makeText(context, "已关闭本机字体显示", Toast.LENGTH_SHORT).show()
                    }
                    else -> {
                        remove(entry.optString("id"))
                        Toast.makeText(context, "已删除字体收藏", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .showTNTStarfield(context)
    }

    private fun officialFontUrl(fontId: Int): String =
        "https://club.vip.qq.com/openKuikly/vas_gxh_dress_detail?app_id=5&item_id=$fontId"

    private fun openOfficialFontDetail(context: Context, fontId: Int) {
        val url = officialFontUrl(fontId)
        val launched = runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .setPackage("com.tencent.mobileqq")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess || runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.isSuccess
        if (!launched) copy(context, url)
    }

    private fun resolveFontDetailAsync(
        context: Context,
        fontId: Int,
        entry: JSONObject,
        targetImage: ImageView?,
        targetName: TextView?,
        force: Boolean = false
    ) {
        if (fontId <= 0) return
        val cachedPath = entry.optString("imagePath")
        val cachedName = entry.optString("name")
        val fetchedAt = entry.optLong("fontDetailFetchedAt", 0L)
        if (!force && fetchedAt > 0L && cachedPath.isNotBlank() &&
            File(cachedPath).isFile && !isRejectedFontName(cachedName) &&
            !cachedName.startsWith("字体 ")) return
        fontResolver.execute {
            val dom = readOfficialFontDetail(context, fontId) ?: return@execute
            val validName = dom.first?.takeIf { !isRejectedFontName(it) }
            val imageUrl = dom.second
            val imagePath = imageUrl?.let { downloadFontPreview(fontId, it) }
            val rows = read()
            var updated = false
            for (i in 0 until rows.length()) {
                val row = rows.optJSONObject(i) ?: continue
                if (row.optInt("fontId", 0) != fontId) continue
                if (!row.optBoolean("nameCustom", false) && !validName.isNullOrBlank()) {
                    row.put("name", validName).put("nameSource", "qq-kuikly")
                }
                if (!imageUrl.isNullOrBlank() && !imageUrl.contains("avatar", true) &&
                    !imageUrl.contains("logo", true)) row.put("imageUrl", imageUrl)
                if (!imagePath.isNullOrBlank()) row.put("imagePath", imagePath)
                row.put("officialUrl", officialFontUrl(fontId))
                    .put("fontDetailFetchedAt", System.currentTimeMillis())
                updated = true
            }
            if (updated) persist(rows)
            val bitmap = imagePath?.let { runCatching { BitmapFactory.decodeFile(it) }.getOrNull() }
            targetImage?.let { image ->
                image.post {
                    if (image.isAttachedToWindow && bitmap != null) image.setImageBitmap(bitmap)
                }
            }
            targetName?.let { nameView ->
                nameView.post {
                    if (nameView.isAttachedToWindow && !validName.isNullOrBlank() &&
                        !entry.optBoolean("nameCustom", false)) nameView.text = validName
                }
            }
        }
    }

    private fun readOfficialFontDetail(context: Context, fontId: Int): Pair<String?, String?>? {
        val activity = (context as? Activity) ?: runCatching { ContextUtils.getCurrentActivity() }.getOrNull()
            ?: return null
        val latch = java.util.concurrent.CountDownLatch(1)
        val result = java.util.concurrent.atomic.AtomicReference<Pair<String?, String?>?>(null)
        val webRef = java.util.concurrent.atomic.AtomicReference<WebView?>()
        activity.runOnUiThread {
            runCatching {
                val web = WebView(activity)
                webRef.set(web)
                web.settings.javaScriptEnabled = true
                web.settings.domStorageEnabled = true
                web.settings.loadsImagesAutomatically = true
                web.settings.userAgentString = web.settings.userAgentString + " QQ/9.3"
                CookieManager.getInstance().setAcceptCookie(true)
                web.isClickable = false
                web.isFocusable = false
                web.alpha = 0.01f
                (activity.window?.decorView as? ViewGroup)?.addView(web, ViewGroup.LayoutParams(1, 1))
                web.webViewClient = object : WebViewClient() {
                    private var attempts = 0
                    private fun inspect(view: WebView) {
                        val script = "(function(){try{" +
                            "var b=document.body?document.body.innerText:'';" +
                            "var m=document.querySelector('meta[property=\\\"og:title\\\"]');" +
                            "var imgs=[].slice.call(document.images||[]).map(function(i){return {src:i.currentSrc||i.src||i.getAttribute('data-src')||'',alt:i.alt||'',w:i.naturalWidth||i.width||0,h:i.naturalHeight||i.height||0}});" +
                            "var bg=[].slice.call(document.querySelectorAll('*')).map(function(e){var v=getComputedStyle(e).backgroundImage||'';var m=v.match(/url\\([\\\"']?(.*?)[\\\"']?\\)/);return m?m[1]:''}).filter(Boolean).slice(0,100);" +
                            "var scripts=[].slice.call(document.scripts||[]).map(function(e){return e.textContent||''}).filter(function(t){return /font|dress|item|goods|name|preview/i.test(t)}).join('\\n').slice(0,12000);" +
                            "var targetId = '$fontId';" +
                            "var idKeys=['item_id','itemId','goods_id','goodsId','dress_id','dressId','font_id','fontId','id'];" +
                            "var nameKeys=['item_name','itemName','goods_name','goodsName','dress_name','dressName','font_name','fontName','name'];" +
                            "var imageKeys=['preview_url','previewUrl','image_url','imageUrl','cover_url','coverUrl','pic_url','picUrl','icon_url','iconUrl'];" +
                            "function findProduct(node,depth,budget){if(!node||depth>12||budget.n++>5000)return null;if(Array.isArray(node)){for(var i=0;i<node.length;i++){var r=findProduct(node[i],depth+1,budget);if(r)return r;}return null;}if(typeof node!=='object')return null;var keys=Object.keys(node);var matched=keys.some(function(k){return idKeys.indexOf(k)>=0&&String(node[k])===targetId;});if(matched){var n='',im='';for(var a=0;a<nameKeys.length;a++){var v=node[nameKeys[a]];if(typeof v==='string'&&v.trim().length>=2&&v.trim().length<=32&&!/(登录|验证|会员|客服|返回|取消|装扮商城)/.test(v)){n=v.trim();break;}}for(var b=0;b<imageKeys.length;b++){var q=node[imageKeys[b]];if(typeof q==='string'&&/^https:\\/\\//i.test(q)){im=q;break;}}if(n||im)return {name:n,image:im};}for(var j=0;j<keys.length;j++){var child=node[keys[j]];if(child&&typeof child==='object'){var found=findProduct(child,depth+1,budget);if(found)return found;}}return null;}" +
                            "var roots=[];['__INITIAL_STATE__','__INITIAL_DATA__','__APP_DATA__','__NUXT__','__NEXT_DATA__','__APOLLO_STATE__','__PRELOADED_STATE__'].forEach(function(k){try{if(window[k])roots.push(window[k]);}catch(e){}});" +
                            "[].slice.call(document.querySelectorAll('script[type=application/json],script#__NEXT_DATA__,script[data-state]')).forEach(function(el){try{roots.push(JSON.parse(el.textContent||''));}catch(e){}});" +
                            "var product=null;roots.forEach(function(root){if(!product)product=findProduct(root,0,{n:0});});" +
                            "if(product)window.__tntFontProduct=product;" +
                            "var fetchedUrls=window.__tntFontFetchedUrls||(window.__tntFontFetchedUrls={});" +
                            "(performance.getEntriesByType('resource')||[]).map(function(e){return e.name;}).filter(function(u){try{var p=new URL(u);return p.origin===location.origin&&/(api|detail|item|goods|dress|font|vas)/i.test(p.pathname+p.search);}catch(e){return false;}}).slice(-32).forEach(function(u){if(fetchedUrls[u])return;fetchedUrls[u]=true;fetch(u,{credentials:'include'}).then(function(r){return r.text();}).then(function(t){try{var p=findProduct(JSON.parse(t),0,{n:0});if(p)window.__tntFontProduct=p;}catch(e){}}).catch(function(){});});" +
                            "var productData=window.__tntFontProduct||{};" +
                            "return JSON.stringify({productName:productData.name||'',productImage:productData.image||'',title:document.title||'',og:m?m.content:'',body:b.slice(0,8000),images:imgs,backgrounds:bg,scripts:scripts});" +
                            "}catch(e){return ''}})()"
                        view.evaluateJavascript(script) { raw ->
                            val detail = parseFontDom(raw)
                            if (detail?.first != null || detail?.second != null || attempts++ >= 9) {
                                result.set(detail)
                                latch.countDown()
                            } else {
                                view.postDelayed({ inspect(view) }, 800L)
                            }
                        }
                    }
                    override fun onPageFinished(view: WebView, url: String) {
                        inspect(view)
                    }
                }
                web.loadUrl(officialFontUrl(fontId))
            }.onFailure { latch.countDown() }
        }
        runCatching { latch.await(12, java.util.concurrent.TimeUnit.SECONDS) }
        activity.runOnUiThread {
            runCatching {
                webRef.get()?.stopLoading()
                (webRef.get()?.parent as? ViewGroup)?.removeView(webRef.get())
                webRef.get()?.destroy()
            }
        }
        return result.get()
    }

    private fun parseFontDom(raw: String?): Pair<String?, String?>? {
        if (raw.isNullOrBlank() || raw == "null") return null
        val jsonText = runCatching {
            org.json.JSONObject(org.json.JSONTokener(raw).nextValue().toString())
        }.getOrNull() ?: return null
        val title = jsonText.optString("title")
        val og = jsonText.optString("og")
        val body = jsonText.optString("body")
        val scripts = jsonText.optString("scripts")
        val productName = jsonText.optString("productName").trim()
        val productImage = jsonText.optString("productImage").trim()
        val lines = (listOf(body, scripts).joinToString("\\n"))
            .replace("\\n", "\n")
            .split('\n')
            .map { it.replace(Regex("\\s+"), " ").trim() }
            .filter { it.isNotBlank() }
        fun isName(value: String): Boolean =
            value.length in 2..32 && !isRejectedFontName(value) &&
                !value.contains("http", true) &&
                (value.any { it.code > 0x4E00 } || value.any { it.isLetter() })
        var name: String? = productName.takeIf { isName(it) }
        for (index in lines.indices) {
            val line = lines[index]
            if (line.contains("字体名称") || line.contains("装扮名称") ||
                line.contains("商品名称") || line.contains("字体名")) {
                val inline = line.substringAfter("：", "").substringAfter(":", "").trim()
                if (isName(inline)) { name = inline; break }
                for (next in index + 1..minOf(index + 3, lines.lastIndex)) {
                    if (isName(lines[next])) { name = lines[next]; break }
                }
                if (name != null) break
            }
        }
        // Never treat the mall page title or unrelated navigation text as a product name.
        if (name == null) {
            val labeled = lines.firstOrNull { it.contains("字体名称") || it.contains("商品名称") || it.contains("字体名") }
            val candidate = labeled?.let { it.substringAfter("：", "").substringAfter(":", "").trim() }
            name = candidate?.takeIf { isName(it) }
        }

        val candidates = ArrayList<Triple<String, String, Int>>()
        if (productImage.startsWith("https://")) candidates.add(Triple(productImage, "font item preview product", 10000000))
        val images = jsonText.optJSONArray("images")
        if (images != null) for (index in 0 until images.length()) {
            val item = images.optJSONObject(index) ?: continue
            val src = item.optString("src")
            if (src.startsWith("https://")) {
                candidates.add(Triple(src, item.optString("alt") + " " + src,
                    item.optInt("w", 0) * item.optInt("h", 0)))
            }
        }
        val backgrounds = jsonText.optJSONArray("backgrounds")
        if (backgrounds != null) for (index in 0 until backgrounds.length()) {
            val src = backgrounds.optString(index)
            if (src.startsWith("https://")) candidates.add(Triple(src, src, 0))
        }
        fun score(item: Triple<String, String, Int>): Int {
            val source = item.second.lowercase()
            if (listOf("avatar", "qlogo", "logo", "icon", "sprite", "loading").any { source.contains(it) }) return Int.MIN_VALUE
            var value = item.third.coerceAtMost(2_000_000) / 1000
            if (listOf("font", "dress", "item", "goods", "preview", "show", "vas").any { source.contains(it) }) value += 10000
            if (item.third == 0) value -= 2000
            return value
        }
        val image = candidates.distinctBy { it.first }.maxByOrNull(::score)
            ?.takeIf { score(it) > Int.MIN_VALUE }?.first
        return if (name != null || image != null) name to image else null
    }

    private fun isRejectedFontName(value: String): Boolean {
        val compact = value.replace(Regex("\\s+"), "")
        val blocked = listOf(
            "找回密码", "忘记密码", "登录", "统一登录", "安全验证", "验证码",
            "账号", "帐号", "立即开通", "开通会员", "我的装扮", "装扮商城",
            "QQ轻松聊出趣", "手机统一登录", "腾讯视频", "返回", "确认", "取消", "客服", "帮助"
        )
        return compact.length < 2 || compact.length > 32 ||
            blocked.any { compact.contains(it, true) } ||
            compact.startsWith("http", true)
    }

    private fun downloadFontPreview(fontId: Int, imageUrl: String): String? {
        if (!imageUrl.startsWith("https://")) return null
        val connection = (URL(imageUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 7000
            readTimeout = 9000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 QQ/9.3 TNT")
            CookieManager.getInstance().getCookie(imageUrl)?.takeIf { it.isNotBlank() }?.let { setRequestProperty("Cookie", it) }
        }
        return try {
            val code = connection.responseCode
            if (code !in 200..299) return null
            // Some QQ CDN nodes label valid image bytes as application/octet-stream.
            // Trust the actual BitmapFactory decode rather than a fragile MIME header.
            val size = connection.contentLengthLong
            if (size > 8L * 1024L * 1024L) return null
            val bitmap = connection.inputStream.use { BitmapFactory.decodeStream(it) } ?: return null
            val dir = localDataDir()?.let { File(it, "font_images") } ?: return null
            if (!dir.exists() && !dir.mkdirs()) return null
            val file = File(dir, "$fontId.png")
            FileOutputStream(file).use { output ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
                output.flush()
                output.fd.sync()
            }
            file.absolutePath
        } catch (error: Throwable) {
            Logger.w("TNT font preview download failed: " + error.javaClass.simpleName)
            null
        } finally {
            connection.disconnect()
        }
    }

    private fun showAddFontIdDialog(context: Context) {
        val idInput = EditText(context).apply {
            hint = "字体 ID，例如 69000"
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        val nameInput = EditText(context).apply { hint = "字体名称（可留空）" }
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 20), dp(context, 8), dp(context, 20), 0)
            addView(idInput)
            addView(nameInput)
        }
        AlertDialog.Builder(context)
            .setTitle("添加 QQ 字体 ID")
            .setView(box)
            .setPositiveButton("保存") { _, _ ->
                val id = idInput.text.toString().trim().toIntOrNull() ?: 0
                if (id <= 0) Toast.makeText(context, "请输入有效数字 ID", Toast.LENGTH_SHORT).show()
                else {
                    addFontId(id, nameInput.text.toString().trim())
                    Toast.makeText(context, "已收藏字体 ID $id", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .showTNTStarfield(context)
    }

    private fun showImportDialog(context: Context) {
        val input = EditText(context).apply {
            hint = "/sdcard/Download/example.ttf"
            setText("/sdcard/Download/")
        }
        AlertDialog.Builder(context)
            .setTitle("导入 TTF / OTF 字体")
            .setMessage("输入当前设备可访问的字体文件路径。导入后会复制到 TNT 私有目录，避免原文件移动后失效。")
            .setView(input)
            .setPositiveButton("导入") { _, _ ->
                runCatching {
                    val source = File(input.text.toString().trim())
                    require(source.isFile) { "字体文件不存在或不可访问" }
                    val dir = File(context.filesDir, "tnt_fonts")
                    if (!dir.exists() && !dir.mkdirs()) error("无法创建字体目录")
                    val target = File(dir, source.name)
                    source.copyTo(target, overwrite = true)
                    val entry = addLocalFont(target)
                    if (entry == null) error("字体格式无法识别")
                    Toast.makeText(context, "已导入字体：${entry.optString("name")}", Toast.LENGTH_SHORT).show()
                }.onFailure {
                    Toast.makeText(context, "导入失败：${it.message ?: it.javaClass.simpleName}", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("取消", null)
            .showTNTStarfield(context)
    }

    private fun addLocalFont(file: File): JSONObject? {
        if (!file.isFile || file.length() <= 0L) return null
        val typeface = runCatching { Typeface.createFromFile(file) }.getOrNull() ?: return null
        typefaceCache[file.absolutePath] = typeface
        val id = "ttf:" + file.absolutePath.hashCode().toUInt().toString(16)
        val rows = read()
        for (i in 0 until rows.length()) {
            val old = rows.optJSONObject(i) ?: continue
            if (old.optString("id") == id) return old
        }
        val row = JSONObject()
            .put("id", id)
            .put("fontId", 0)
            .put("name", file.nameWithoutExtension.take(40))
            .put("ttfPath", file.absolutePath)
            .put("size", file.length())
            .put("createdAt", System.currentTimeMillis())
        rows.put(row)
        persist(rows)
        return row
    }

    private fun copy(context: Context, value: String) {
        runCatching {
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText("TNT 字体 ID", value))
            Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
        }
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()
}
