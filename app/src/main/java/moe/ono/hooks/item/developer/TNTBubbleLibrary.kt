package moe.ono.hooks.item.developer

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import android.graphics.Color
import android.graphics.BitmapFactory
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import android.webkit.WebView
import android.webkit.WebViewClient
import com.tencent.qqnt.kernel.nativeinterface.MsgRecord
import moe.ono.hooks.base.api.QQMessageViewListener
import java.util.WeakHashMap
import moe.ono.config.ConfigManager
import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.hooks.item.chat.QQBubbleRedirect
import moe.ono.util.ContextUtils
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

@HookItem(
    path = "抓取区/重定向气泡保存",
    description = "在抓取区控件探测器中选中消息控件即可自动拉取并保存对应气泡；悬浮窗中可查看、命名、应用和删除本地收藏。"
)
class TNTBubbleSaver : BaseSwitchFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) {
        // Register against this switch item: QQMessageViewListener only accepts BaseSwitchFunctionHookItem.
        QQMessageViewListener.addMessageViewUpdateListener(this, TNTBubbleLibrary)
        // Install the QQ response observer even if the optional protocol recorder is off.
        TNTProtocolCaptureHook.installCaptureHooks(classLoader)
    }


    companion object { const val MENU_KEY = "tnt.bubble.save" }
}

object TNTBubbleLibrary : QQMessageViewListener.OnChatViewUpdateListener {
    private val messageViews = WeakHashMap<View, MsgRecord>()
    private val imageLoader = Executors.newSingleThreadExecutor()

    override fun onViewUpdateAfter(msgItemView: View, msgRecord: Any) {
        val record = msgRecord as? MsgRecord ?: return
        synchronized(messageViews) { messageViews[msgItemView] = record }
    }

    private fun findMessageRecord(view: View): MsgRecord? {
        var current: View? = view
        var depth = 0
        synchronized(messageViews) {
            while (current != null && depth++ < 16) {
                messageViews[current]?.let { return it }
                current = current?.parent as? View
            }
        }
        return null
    }

    private fun readLong(record: Any?, getter: String): Long {
        if (record == null) return 0L
        return runCatching {
            (record.javaClass.methods.firstOrNull { it.name == getter && it.parameterTypes.isEmpty() }
                ?.invoke(record) as? Number)?.toLong() ?: 0L
        }.getOrDefault(0L)
    }
    private data class PendingSave(val seq: Long, val context: Context)
    @Volatile private var pendingSave: PendingSave? = null

    /** Save directly from the selected live message; pull its protobuf automatically if needed. */
    fun saveFromMessageView(context: Context, selected: View) {
        val record = findMessageRecord(selected)
            ?: runCatching { moe.ono.config.CacheConfig.getMsgRecord() }.getOrNull()
        if (record == null) {
            Toast.makeText(context, "无法关联当前消息记录，请在消息气泡内部重新点选控件", Toast.LENGTH_LONG).show()
            return
        }
        val immediateId = extractBubbleId(record).takeIf { it.isNotBlank() && it != "0" }
        if (immediateId != null) {
            add(context, immediateId, "气泡 $immediateId")
            Toast.makeText(context, "已自动保存气泡 ID：$immediateId，可在悬浮窗气泡重定向中查看", Toast.LENGTH_LONG).show()
            return
        }
        val seq = readLong(record, "getMsgSeq")
        if (seq <= 0L) {
            Toast.makeText(context, "当前消息缺少有效序号，无法安全拉取气泡数据", Toast.LENGTH_LONG).show()
            return
        }
        pendingSave = PendingSave(seq, context.applicationContext)
        runCatching {
            when (readLong(record, "getChatType").toInt()) {
                moe.ono.bridge.ntapi.ChatTypeConstants.GROUP -> QQMessageFetcher.pullGroupMsg(record as MsgRecord)
                moe.ono.bridge.ntapi.ChatTypeConstants.C2C -> QQMessageFetcher.pullC2CMsg(record as MsgRecord)
                else -> throw IllegalStateException("暂不支持此聊天类型的自动拉取")
            }
        }.onFailure {
            pendingSave = null
            Toast.makeText(context, "自动拉取失败：${it.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
        }.onSuccess {
            Toast.makeText(context, "已自动拉取当前消息，正在识别气泡并保存…", Toast.LENGTH_SHORT).show()
        }
    }

    /** Called by the protocol response hook after a PbGet* response is decoded. */
    fun onPulledMessage(json: String) {
        val pending = pendingSave ?: return
        if (!responseMatchesMessage(json, pending.seq)) return
        val id = extractBubbleIdFromJson(json)
        if (id.isBlank() || id == "0") {
            pendingSave = null
            Toast.makeText(pending.context, "已收到当前消息，但其中没有可识别的气泡 ID", Toast.LENGTH_LONG).show()
            return
        }
        add(pending.context, id, "气泡 $id")
        pendingSave = null
        Toast.makeText(pending.context, "已自动保存气泡 ID：$id，可在悬浮窗气泡重定向中查看", Toast.LENGTH_LONG).show()
    }
    private fun responseMatchesMessage(json: String, expectedSeq: Long): Boolean {
        if (json.isBlank()) return false
        if (expectedSeq <= 0L) return true
        return runCatching {
            val root = org.json.JSONObject(json)
            fun containsSeq(node: Any?, depth: Int): Boolean {
                if (node == null || depth > 14) return false
                if (node is org.json.JSONObject) {
                    // QQ group pulls put 4/5 at the root; C2C/roam responses may nest them.
                    if ((node.has("4") && node.optLong("4", Long.MIN_VALUE) == expectedSeq) ||
                        (node.has("5") && node.optLong("5", Long.MIN_VALUE) == expectedSeq)) return true
                    val keys = node.keys()
                    while (keys.hasNext()) if (containsSeq(node.opt(keys.next()), depth + 1)) return true
                } else if (node is org.json.JSONArray) {
                    for (i in 0 until node.length()) if (containsSeq(node.opt(i), depth + 1)) return true
                }
                return false
            }
            val rootSeqA = root.optLong("4", 0L)
            val rootSeqB = root.optLong("5", 0L)
            (rootSeqA == 0L && rootSeqB == 0L && containsSeq(root, 0)) ||
                rootSeqA == expectedSeq || rootSeqB == expectedSeq || containsSeq(root, 0)
        }.getOrDefault(false)
    }

    private fun extractBubbleIdFromJson(json: String): String {
        if (json.isBlank()) return ""
        return runCatching {
            val root = org.json.JSONObject(json)

            fun numericId(value: Any?): Long {
                val id = when (value) {
                    is Number -> value.toLong()
                    is String -> value.trim().toLongOrNull() ?: 0L
                    else -> 0L
                }
                return id.takeIf { it > 0L && it <= 9_223_372_036_854_775_807L } ?: 0L
            }

            // Primary path from QQ's protobuf tree: 6 -> 3 -> 1 -> 2 -> element -> 37 -> 16.
            val elements = root.optJSONObject("6")?.optJSONObject("3")
                ?.optJSONObject("1")?.opt("2")
            fun findField37(node: Any?, depth: Int): Long {
                if (node == null || depth > 16) return 0L
                if (node is org.json.JSONObject) {
                    val field37 = node.opt("37")
                    if (field37 is org.json.JSONObject) {
                        val id = numericId(field37.opt("16"))
                        if (id > 0L) return id
                    } else if (field37 is org.json.JSONArray) {
                        for (i in 0 until field37.length()) {
                            val item = field37.optJSONObject(i) ?: continue
                            val id = numericId(item.opt("16"))
                            if (id > 0L) return id
                        }
                    }
                    val keys = node.keys()
                    while (keys.hasNext()) {
                        val found = findField37(node.opt(keys.next()), depth + 1)
                        if (found > 0L) return found
                    }
                } else if (node is org.json.JSONArray) {
                    for (i in 0 until node.length()) {
                        val found = findField37(node.opt(i), depth + 1)
                        if (found > 0L) return found
                    }
                }
                return 0L
            }

            // PB element variant: element 9 -> field 1 is the bubble/item id in the supplied sample.
            fun findElementNineId(node: Any?, depth: Int): Long {
                if (node == null || depth > 16) return 0L
                if (node is org.json.JSONArray) {
                    for (i in 0 until node.length()) {
                        val item = node.optJSONObject(i) ?: continue
                        val nine = item.optJSONObject("9")
                        val id = numericId(nine?.opt("1"))
                        if (id > 0L) return id
                    }
                } else if (node is org.json.JSONObject) {
                    val nine = node.optJSONObject("9")
                    val id = numericId(nine?.opt("1"))
                    if (id > 0L) return id
                    val keys = node.keys()
                    while (keys.hasNext()) {
                        val found = findElementNineId(node.opt(keys.next()), depth + 1)
                        if (found > 0L) return found
                    }
                }
                return 0L
            }
            val fromElements37 = findField37(elements, 0)
            val fromElements9 = findElementNineId(elements, 0)
            val result = when {
                fromElements37 > 0L -> fromElements37
                fromElements9 > 0L -> fromElements9
                else -> findField37(root, 0)
            }
            result.takeIf { it > 0L }?.toString().orEmpty()
        }.getOrDefault("")
    }

    private fun extractBubbleId(record: Any): String {
        // Prefer the observed QQNT response path from the user's pulled packet.
        val serialized = runCatching { record.toString() }.getOrDefault("")
        runCatching {
            val root = org.json.JSONObject(serialized)
            val id = root.optJSONObject("6")
                ?.optJSONObject("3")
                ?.optJSONObject("1")
                ?.optJSONArray("2")
                ?.optJSONObject(0)
                ?.optJSONObject("37")
                ?.optLong("16", 0L) ?: 0L
            if (id > 0L) return id.toString()
        }
        // Also handle Gson/JSON-like MsgRecord serializers and wrappers.
        runCatching {
            val root = org.json.JSONObject(serialized)
            fun find(node: Any?): String {
                if (node is org.json.JSONObject) {
                    val direct37 = node.optJSONObject("37")?.optLong("16", 0L) ?: 0L
                    if (direct37 > 0L) return direct37.toString()
                    // Alternate element encoding seen in pb elem: element 9 -> field 1.
                    val direct9 = node.optJSONObject("9")?.optLong("1", 0L) ?: 0L
                    if (direct9 > 0L) return direct9.toString()
                    val keys = node.keys()
                    while (keys.hasNext()) {
                        val found = find(node.opt(keys.next()))
                        if (found.isNotBlank()) return found
                    }
                } else if (node is org.json.JSONArray) {
                    for (i in 0 until node.length()) {
                        val found = find(node.opt(i))
                        if (found.isNotBlank()) return found
                    }
                }
                return ""
            }
            val found = find(root)
            if (found.isNotBlank()) return found
        }

        val fields = generateSequence(record.javaClass as Class<*>?) { it.superclass }
            .flatMap { it.declaredFields.asSequence() }
            .filter { it.name.contains("bubble", true) || it.name.contains("vas", true) }
        for (field in fields) {
            val value = runCatching { field.isAccessible = true; field.get(record) }.getOrNull() ?: continue
            val id = when (value) {
                is Number -> value.toLong().toString()
                is String -> value
                else -> runCatching {
                    value.javaClass.methods.firstOrNull {
                        it.parameterTypes.isEmpty() && (it.name.contains("id", true) || it.name.contains("item", true))
                    }?.invoke(value)?.toString()
                }.getOrNull().orEmpty()
            }
            if (id.matches(Regex("[0-9]{1,12}"))) return id
        }
        return record.javaClass.methods
            .filter { it.parameterTypes.isEmpty() && it.name.contains("bubble", true) }
            .asSequence().mapNotNull { method -> runCatching { method.invoke(record)?.toString() }.getOrNull() }
            .firstOrNull { it.matches(Regex("[0-9]{1,12}")) }.orEmpty()
    }

    private const val KEY = "tnt.bubble.library"
    fun count(): Int = read().length()

    fun add(context: Context, id: String, name: String) {
        val rows = read()
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            if (row.optString("id") == id) {
                row.put("name", name).put("updatedAt", System.currentTimeMillis())
                ConfigManager.getDefaultConfig().edit().putString(KEY, rows.toString()).apply()
                return
            }
        }
        rows.put(JSONObject().put("id", id).put("name", name).put("createdAt", System.currentTimeMillis()))
        ConfigManager.getDefaultConfig().edit().putString(KEY, rows.toString()).apply()
    }

    private fun read(): JSONArray = runCatching {
        JSONArray(ConfigManager.getDefaultConfig().getStringOrDefault(KEY, "[]"))
    }.getOrDefault(JSONArray())

    fun show(context: Context) {
        val rows = read()
        if (rows.length() == 0) {
            AlertDialog.Builder(context).setTitle("本地气泡收藏")
                .setMessage("还没有收藏气泡。请在 TNT 控件探测器中选中一条带气泡的消息并点击「保存本消息气泡」，TNT 会自动拉取当前消息并识别、收藏气泡 ID。")
                .setPositiveButton("知道了", null).show()
            return
        }
        val labels = (0 until rows.length()).map { i ->
            val row = rows.getJSONObject(i)
            "◉  ${row.optString("name")}\nID：${row.optString("id")}"
        }.toTypedArray()
        AlertDialog.Builder(context).setTitle("本地气泡库 · ${rows.length()} 个")
            .setItems(labels) { _, which ->
                val row = rows.optJSONObject(which) ?: return@setItems
                showDetail(context, row)
            }
            .setNegativeButton("关闭", null).show()
    }

    private fun showDetail(context: Context, row: JSONObject) {
        val id = row.optString("id")
        val preview = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 16, 24, 16)
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF172A46.toInt(), 0xFF315B88.toInt())).apply { cornerRadius = 18f }
            addView(TextView(context).apply {
                text = "TNT BUBBLE PREVIEW"
                textSize = 10f
                setTextColor(0xFF9BD8FF.toInt())
            })
            addView(TextView(context).apply {
                text = row.optString("name")
                textSize = 18f
                setTextColor(Color.WHITE)
                setPadding(0, 10, 0, 6)
            })
            val imageUrl = row.optString("imageUrl")
            if (imageUrl.startsWith("http")) {
                val image = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    background = GradientDrawable().apply {
                        cornerRadius = 12f
                        setColor(0x33202A3A)
                    }
                }
                addView(image, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    (context.resources.displayMetrics.density * 116).toInt()
                ).apply { bottomMargin = 10 })
                imageLoader.execute {
                    runCatching {
                        val connection = (URL(imageUrl).openConnection() as HttpURLConnection).apply {
                            connectTimeout = 6000
                            readTimeout = 8000
                            setRequestProperty("User-Agent", "Mozilla/5.0 TNT-Android")
                        }
                        val bitmap = try {
                            connection.inputStream.use { BitmapFactory.decodeStream(it) }
                        } finally { connection.disconnect() }
                        if (bitmap != null) image.post { if (image.isAttachedToWindow) image.setImageBitmap(bitmap) }
                    }
                }
            }
            addView(TextView(context).apply {
                text = "气泡 ID  ·  $id"
                textSize = 13f
                setTextColor(0xFFDCEBFF.toInt())
            })
            addView(TextView(context).apply {
                text = "查看官方气泡详情与图片  ↗"
                textSize = 13f
                setTextColor(0xFF9BD8FF.toInt())
                setPadding(0, 14, 0, 2)
                setOnClickListener { openOfficialDetail(context, row) }
            })
        }
        AlertDialog.Builder(context).setTitle("气泡详情").setView(preview)
            .setPositiveButton("应用此气泡") { _, _ ->
                if (!runCatching { moe.ono.hooks._core.factory.HookItemFactory.getItem(QQBubbleRedirect::class.java).isEnabled }.getOrDefault(false)) {
                    Toast.makeText(context, "请先开启气泡重定向功能", Toast.LENGTH_LONG).show()
                } else {
                    QQBubbleRedirect.createCacheFile(id)
                    Toast.makeText(context, "已设置气泡 ID：$id，重启 QQ 后生效", Toast.LENGTH_LONG).show()
                }
            }
            .setNeutralButton("删除收藏") { _, _ -> remove(id); Toast.makeText(context, "已删除", Toast.LENGTH_SHORT).show() }
            .setNegativeButton("关闭", null).show()
    }

    private fun decodeMqapiTarget(raw: String): String? = runCatching {
        val encodedQuery = Uri.parse(raw).encodedQuery ?: return@runCatching null
        // QQ sometimes percent-encodes the complete query string:
        // mqapi://forward/url?src_type%3Dweb%26version%3D1%26url_prefix%3D...
        val decodedQuery = Uri.decode(encodedQuery)
        val prefix = Regex("(?:^|&)url_prefix=([^&]+)").find(decodedQuery)
            ?.groupValues?.getOrNull(1) ?: return@runCatching null
        val normalized = prefix.replace(' ', '+')
        val bytes = runCatching {
            Base64.decode(normalized, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        }.getOrElse {
            Base64.decode(normalized, Base64.DEFAULT)
        }
        String(bytes, Charsets.UTF_8).takeIf { it.startsWith("https://") || it.startsWith("http://") }
    }.getOrNull()

    private fun openOfficialDetail(context: Context, row: JSONObject) {
        val id = row.optString("id")
        if (!id.matches(Regex("[0-9]{1,12}"))) return
        val url = "https://club.vip.qq.com/openKuikly/vas_gxh_dress_detail" +
            "?open_kuikly_info=%7B%22bundle_name%22%3A%22vas_gxh_dress_detail%22%7D" +
            "&qqmc_config=vas_kuikly_config&page_name=vas_gxh_dress_detail&from=share" +
            "&kr_turbo_display=2_2143287&app_id=2&item_id=$id&bottom_nav_bar_immersive=1"
        val web = WebView(context)
        var mqapiUnwrapped = false
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.loadsImagesAutomatically = true
        web.settings.useWideViewPort = true
        web.settings.loadWithOverviewMode = true
        web.settings.userAgentString = web.settings.userAgentString + " QQ/Android TNT"
        fun interceptNavigation(view: WebView, raw: String): Boolean {
            val scheme = runCatching { Uri.parse(raw).scheme?.lowercase() }.getOrNull().orEmpty()
            if (scheme == "http" || scheme == "https") return false
            if (scheme == "mqapi" || scheme == "mqqapi") {
                val target = decodeMqapiTarget(raw)
                // The native QQ wrapper usually carries the real HTTPS URL in url_prefix.
                // Load that URL directly instead of letting Android WebView throw
                // ERR_UNKNOWN_URL_SCHEME. Guard against the wrapper pointing back to itself.
                if (!mqapiUnwrapped && target != null && target != url) {
                    mqapiUnwrapped = true
                    view.loadUrl(target)
                } else {
                    // If the wrapper does not expose a decodable HTTPS target, hand the
                    // original QQ route to QQ itself instead of showing WebView's scheme error.
                    val launched = runCatching {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(raw))
                            .setPackage("com.tencent.mobileqq")
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        context.startActivity(intent)
                    }.isSuccess
                    if (!launched) {
                        Toast.makeText(context, "QQ 内部详情跳转暂不可用，请复制链接后在 QQ 浏览器打开", Toast.LENGTH_LONG).show()
                    }
                }
                return true
            }
            // Never pass unknown schemes back to WebView.
            return true
        }
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: android.webkit.WebResourceRequest): Boolean =
                interceptNavigation(view, request.url.toString())

            @Suppress("DEPRECATION")
            override fun shouldOverrideUrlLoading(view: WebView, rawUrl: String): Boolean =
                interceptNavigation(view, rawUrl)

            override fun onPageFinished(view: WebView, loadedUrl: String) {
                super.onPageFinished(view, loadedUrl)
                val script = """
                    (function(){
                      var meta=function(s){var e=document.querySelector(s);return e?(e.content||e.src||''):'';};
                      var title=meta('meta[property="og:title"]')||meta('meta[name="twitter:title"]')||document.title||'';
                      var images=[];
                      document.querySelectorAll('img').forEach(function(e){
                        var u=e.currentSrc||e.src||'';
                        if(u && /^https?:/.test(u)) images.push({url:u,w:e.naturalWidth||e.width||0,h:e.naturalHeight||e.height||0,alt:e.alt||''});
                      });
                      document.querySelectorAll('*').forEach(function(e){
                        var b=getComputedStyle(e).backgroundImage||'';
                        var m=b.match(/url\(["']?(.*?)["']?\)/);
                        if(m && m[1] && /^https?:/.test(m[1])) images.push({url:m[1],w:e.clientWidth||0,h:e.clientHeight||0,alt:''});
                      });
                      var text=(document.body&&document.body.innerText||'').slice(0,12000);
                      return JSON.stringify({title:title,text:text,images:images});
                    })()
                """.trimIndent()
                view.evaluateJavascript(script) { raw ->
                    runCatching {
                        val decoded = org.json.JSONTokener(raw ?: "null").nextValue() as? String ?: return@runCatching
                        val data = JSONObject(decoded)
                        val title = data.optString("title").trim()
                        val body = data.optString("text")
                        // Do not save generic QQ/SVIP landing-page titles as bubble names.
                        val validTitle = title.takeIf {
                            it.length in 2..48 && !it.equals("QQ", true) &&
                                !it.contains("SVIP", true) && !it.contains("轻松聊出趣")
                        }
                        val images = data.optJSONArray("images") ?: JSONArray()
                        var bestImage = ""
                        var bestScore = 0
                        for (i in 0 until images.length()) {
                            val item = images.optJSONObject(i) ?: continue
                            val imageUrl = item.optString("url")
                            if (!imageUrl.startsWith("https://")) continue
                            val w = item.optInt("w", 0)
                            val h = item.optInt("h", 0)
                            val score = (if (imageUrl.contains(id)) 1000 else 0) +
                                (if (imageUrl.contains("gxh", true) || imageUrl.contains("bubble", true)) 300 else 0) +
                                (if (w >= 80 && h >= 40) 100 else 0) +
                                (if (w > 0 && h > 0) minOf(w * h / 10000, 100) else 0)
                            if (score > bestScore) { bestScore = score; bestImage = imageUrl }
                        }
                        row.put("detailUrl", url)
                        if (validTitle != null && (body.contains("气泡") || body.contains(id) || loadedUrl.contains("vas_gxh_dress_detail"))) {
                            row.put("name", validTitle)
                        }
                        // Avoid caching unrelated QQ banners or the SVIP splash artwork.
                        if (bestScore >= 300) row.put("imageUrl", bestImage)
                        val rows = read()
                        for (i in 0 until rows.length()) {
                            val item = rows.optJSONObject(i) ?: continue
                            if (item.optString("id") == id) {
                                item.put("detailUrl", row.optString("detailUrl"))
                                if (row.has("imageUrl")) item.put("imageUrl", row.optString("imageUrl"))
                                if (row.optString("name") != "气泡 $id") item.put("name", row.optString("name"))
                            }
                        }
                        ConfigManager.getDefaultConfig().edit().putString(KEY, rows.toString()).apply()
                    }.onFailure { android.util.Log.w("TNTBubbleLibrary", "bubble metadata parse failed", it) }
                }
            }
        }
        web.loadUrl(url)
        val width = (context.resources.displayMetrics.widthPixels * 0.92f).toInt()
        val height = (context.resources.displayMetrics.heightPixels * 0.72f).toInt()
        val webContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(web, LinearLayout.LayoutParams(width, height))
        }
        AlertDialog.Builder(context).setTitle("官方气泡详情 · $id")
            .setView(webContainer)
            .setPositiveButton("完成", null)
            .setNegativeButton("复制详情链接") { _, _ ->
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("QQ 气泡详情", url))
                Toast.makeText(context, "已复制官方详情链接", Toast.LENGTH_SHORT).show()
            }
            .setOnDismissListener { web.stopLoading(); web.destroy() }
            .show()
    }
}
