package moe.ono.hooks.item.developer

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.tencent.qqnt.kernel.nativeinterface.MsgRecord
import moe.ono.config.ConfigManager
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.Logger
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap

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

    fun addFontId(fontId: Int, name: String? = null, note: String? = null): JSONObject? {
        if (fontId <= 0) return null
        val id = "vas:$fontId"
        val rows = read()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            if (row.optString("id") == id) {
                if (!name.isNullOrBlank() && row.optString("name").startsWith("字体 ")) {
                    row.put("name", name.take(40))
                }
                persist(rows)
                return row
            }
        }
        val entry = JSONObject()
            .put("id", id)
            .put("fontId", fontId)
            .put("name", name?.takeIf { it.isNotBlank() }?.take(40) ?: "字体 $fontId")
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
                    addFontId(id, if (sender.isNotBlank()) "来自 $sender" else null)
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
            setTextColor(0xFF9CC4EA.toInt())
            setPadding(0, 0, 0, 10)
        })
        if (rows.length() == 0) {
            root.addView(TextView(context).apply {
                text = "字体库为空。开启「字体库与重定向」后，收到带字体的消息会自动收录；也可以手动添加字体 ID 或导入 TTF/OTF。"
                textSize = 13f
                setTextColor(0xFFD8E5F7.toInt())
                setPadding(0, 8, 0, 8)
            })
        }
        for (i in 0 until rows.length()) {
            val entry = rows.optJSONObject(i) ?: continue
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(6, 6, 6, 6)
                background = TNTUi.rounded(context, 0x331E3A5F, 0x665FBCFF, 12)
            }
            row.addView(ImageView(context).apply {
                setImageBitmap(preview(entry))
                scaleType = ImageView.ScaleType.FIT_XY
            }, LinearLayout.LayoutParams(dp(context, 172), dp(context, 58)))
            row.addView(TextView(context).apply {
                text = entry.optString("name").ifBlank { "未命名字体" } +
                    if (entry.optInt("fontId", 0) > 0) "\nID ${entry.optInt("fontId")}" else "\n本地 TTF/OTF"
                textSize = 12f
                setTextColor(0xFFEAF2FF.toInt())
                setPadding(dp(context, 10), 0, 0, 0)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.setOnClickListener { showDetail(context, entry) }
            root.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(context, 8) })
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
