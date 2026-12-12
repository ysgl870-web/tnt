package moe.ono.hooks.item.developer

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import com.tencent.qqnt.kernel.nativeinterface.MsgRecord
import moe.ono.config.ConfigManager
import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.hooks.base.api.QQMessageViewListener
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

@HookItem(
    path = "抓取区/自动翻译",
    description = "自动识别聊天消息语言，在原文下方显示译文；支持语言方向和逐条取消。使用在线翻译接口，无需下载本地语言包。"
)
class TNTAutoTranslate : BaseSwitchFunctionHookItem(), QQMessageViewListener.OnChatViewUpdateListener {
    override fun entry(classLoader: ClassLoader) {
        QQMessageViewListener.addMessageViewUpdateListener(this, this)
    }

    override fun onViewUpdateAfter(msgItemView: View, msgRecord: Any) {
        if (!isEnabled || !msgItemView.isAttachedToWindow) return
        val record = msgRecord as? MsgRecord ?: return
        val sourceText = extractMessageText(record).trim()
        if (sourceText.length !in 2..2400 || sourceText.none { it.isLetter() }) return
        if (sourceText.startsWith("[") && sourceText.endsWith("]")) return
        val sourceView = findMessageTextView(msgItemView, sourceText) ?: return
        val cfg = ConfigManager.getDefaultConfig()
        val from = cfg.getStringOrDefault(KEY_FROM, "auto")
        val to = cfg.getStringOrDefault(KEY_TO, "zh")
        val seq = "${record.peerUid}:${record.msgSeq}:${sourceText.hashCode()}"
        if (cancelledKeys.contains(seq)) return
        val parent = sourceView.parent as? ViewGroup ?: return
        val rowTag = "tnt.translate.row:$seq"
        if (parent.findViewWithTag<View>(rowTag) != null) return
        for (i in parent.childCount - 1 downTo 0) {
            val child = parent.getChildAt(i)
            if (child.tag?.toString()?.startsWith("tnt.translate.row:") == true && child.tag != rowTag) parent.removeViewAt(i)
        }
        // The QQ message remains the original text above. Render a subtle separator,
        // then a compact "T" marker and the translated text underneath, matching the
        // reference layout without wrapping the original message in another bubble.
        val row = LinearLayout(msgItemView.context).apply {
            tag = rowTag
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(msgItemView, 5), 0, dp(msgItemView, 2))
            background = null
        }
        val divider = View(msgItemView.context).apply {
            setBackgroundColor(if (isDark(msgItemView)) 0x667A7A7A else 0x55777777)
            alpha = 0.72f
        }
        row.addView(divider, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(msgItemView, 1)
        ).apply { bottomMargin = dp(msgItemView, 6) })

        val translationLine = LinearLayout(msgItemView.context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
        }
        val tMark = TextView(msgItemView.context).apply {
            text = "T"
            textSize = 10f
            gravity = Gravity.CENTER
            setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
            setTextColor(if (isDark(msgItemView)) 0xFF8CCBFF.toInt() else 0xFF287CC2.toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (isDark(msgItemView)) 0x332F9AE5 else 0x222F80ED)
                setStroke(dp(msgItemView, 1), if (isDark(msgItemView)) 0xAA8CCBFF.toInt() else 0x88287CC2.toInt())
            }
        }
        translationLine.addView(tMark, LinearLayout.LayoutParams(dp(msgItemView, 18), dp(msgItemView, 18)).apply {
            rightMargin = dp(msgItemView, 6); topMargin = dp(msgItemView, 1)
        })
        val translated = TextView(msgItemView.context).apply {
            textSize = 13f
            setTextColor(if (isDark(msgItemView)) 0xFFE0E0E0.toInt() else 0xFF333333.toInt())
            setTextIsSelectable(true)
            setHorizontallyScrolling(false)
            includeFontPadding = false
            maxLines = 30
            if (android.os.Build.VERSION.SDK_INT >= 23) {
                breakStrategy = android.text.Layout.BREAK_STRATEGY_SIMPLE
                hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
            }
        }
        translationLine.addView(translated, LinearLayout.LayoutParams(
            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
        ))
        val label = TextView(msgItemView.context).apply {
            text = "正在翻译"
            textSize = 9f
            setTextColor(if (isDark(msgItemView)) 0xFF8A9AAA.toInt() else 0xFF888888.toInt())
            setPadding(dp(msgItemView, 5), dp(msgItemView, 2), 0, 0)
        }
        row.addView(translationLine)
        row.addView(label)
        val cancel = TextView(msgItemView.context).apply {
            text = "取消本条翻译"; visibility = View.GONE; textSize = 10f
            setTextColor(0xFF438FD8.toInt()); setPadding(dp(msgItemView, 24), dp(msgItemView, 4), 0, 0)
            setOnClickListener { cancelledKeys.add(seq); (row.parent as? ViewGroup)?.removeView(row) }
        }
        row.addView(cancel)
        // Match the original message view width rather than the whole row/container width.
        // QQ bubbles are often wrap-content inside a wider message item; MATCH_PARENT here
        // caused the translation to stretch far beyond the original bubble.
        val initialWidth = sourceView.width.takeIf { it > 0 }
            ?: sourceView.layoutParams?.width?.takeIf { it > 0 }
            ?: ViewGroup.LayoutParams.WRAP_CONTENT
        parent.addView(row, (parent.indexOfChild(sourceView) + 1).coerceIn(0, parent.childCount),
            ViewGroup.LayoutParams(initialWidth, ViewGroup.LayoutParams.WRAP_CONTENT))
        sourceView.post {
            if (row.parent === parent && sourceView.width > 0) {
                row.layoutParams = row.layoutParams.apply { width = sourceView.width }
                translated.maxWidth = (sourceView.width - dp(msgItemView, 30)).coerceAtLeast(dp(msgItemView, 72))
                row.requestLayout()
            }
        }
        translate(sourceText, from, to,
            onReady = { detected, result ->
                if (row.parent === parent && sourceView.parent === parent &&
                    stillMatches(sourceView, sourceText)) {
                    label.text = "${languageName(detected)} → ${languageName(to)}"
                    translated.text = result; cancel.visibility = View.VISIBLE
                }
            },
            onError = { message ->
                if (row.parent === parent && sourceView.parent === parent &&
                    sourceView.text?.toString()?.trim() == sourceText) {
                    label.text = "翻译失败"; translated.text = message
                }
            })
    }

    private fun stillMatches(view: TextView, source: String): Boolean {
        val actual = normalizeText(view.text?.toString().orEmpty())
        val expected = normalizeText(source)
        return actual == expected || actual.contains(expected) || expected.contains(actual)
    }

    private fun findMessageTextView(root: View, source: String): TextView? {
        val normalized = normalizeText(source)
        val candidates = ArrayList<Pair<TextView, Int>>()
        fun visit(view: View) {
            if (view is TextView && view !is EditText) {
                val value = normalizeText(view.text?.toString().orEmpty())
                if (value.isNotBlank()) {
                    val score = when {
                        value == normalized -> 10000 + value.length
                        value.contains(normalized) -> 8000 - (value.length - normalized.length)
                        normalized.contains(value) && value.length >= 4 -> 5000 + value.length
                        else -> 0
                    }
                    if (score > 0) candidates.add(view to score)
                }
            }
            if (view is ViewGroup) for (i in 0 until view.childCount) visit(view.getChildAt(i))
        }
        visit(root)
        return candidates.maxByOrNull { it.second }?.first
    }

    private fun normalizeText(value: String): String =
        value.replace('\u00A0', ' ').replace(Regex("\\s+"), "").trim()

    /**
     * Network translation replaces the ML Kit first-run model download. It runs off the
     * main thread, uses Google Translate's lightweight web endpoint, then MyMemory as fallback.
     */
    private fun translate(text: String, from: String, to: String, onReady: (String, String) -> Unit, onError: (String) -> Unit) {
        translatorExecutor.execute {
            try {
                val detected = if (from == "auto") detectLanguage(text) else from
                if (detected == to) {
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        onError("源语言与目标语言相同，无需翻译")
                    }
                    return@execute
                }
                val providers = listOf<(String, String, String) -> String>(
                    ::requestGoogleTranslate,
                    ::requestMyMemory,
                    ::requestLingvaTranslate,
                    ::requestLibreTranslateMirrors
                )
                var result: String? = null
                val errors = ArrayList<String>()
                for (provider in providers) {
                    try {
                        val candidate = provider(text, detected, to).trim()
                        if (candidate.isNotBlank() && candidate != text.trim()) {
                            result = candidate
                            break
                        }
                        errors.add("服务返回空结果或未翻译")
                    } catch (failure: Throwable) {
                        errors.add(failure.message ?: failure.javaClass.simpleName)
                    }
                }
                val translated = result ?: throw IOException(
                    "翻译服务暂不可用（已依次尝试 Google、MyMemory、Lingva）：${errors.take(3).joinToString("；")}"
                )
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    onReady(detected, translated)
                }
            } catch (error: Throwable) {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    onError(error.message ?: "翻译失败，请检查网络后重试")
                }
            }
        }
    }

    private fun detectLanguage(text: String): String {
        val sample = text.take(800)
        val japanese = sample.count { it in '\u3040'..'\u30FF' }
        val chinese = sample.count { it in '\u4E00'..'\u9FFF' }
        val korean = sample.count { it in '\uAC00'..'\uD7AF' }
        if (japanese > 0 && japanese >= chinese / 2) return "ja"
        if (korean > 0) return "ko"
        if (chinese > 0) return "zh"
        val latin = sample.count { it in 'A'..'Z' || it in 'a'..'z' }
        if (latin > 0) return "en"
        return "auto"
    }

    private fun requestGoogleTranslate(text: String, from: String, to: String): String {
        val url = URL("https://translate.googleapis.com/translate_a/single?client=gtx&sl=${enc(from)}&tl=${enc(to)}&dt=t&q=${enc(text)}")
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"; connectTimeout = 7000; readTimeout = 10000
            setRequestProperty("User-Agent", "Mozilla/5.0 TNT-Android")
            setRequestProperty("Accept", "application/json")
        }
        return try {
            val code = connection.responseCode
            val body = (if (code in 200..299) connection.inputStream else connection.errorStream)
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
            if (code !in 200..299) throw IOException("Google HTTP $code")
            val root = org.json.JSONArray(body)
            val chunks = root.optJSONArray(0) ?: throw IOException("翻译响应格式无效")
            buildString {
                for (i in 0 until chunks.length()) {
                    val chunk = chunks.optJSONArray(i) ?: continue
                    append(chunk.optString(0))
                }
            }.trim().ifBlank { throw IOException("翻译结果为空") }
        } finally { connection.disconnect() }
    }

    private fun requestMyMemory(text: String, from: String, to: String): String {
        val url = URL("https://api.mymemory.translated.net/get?q=${enc(text.take(450))}&langpair=${enc("$from|$to")}")
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"; connectTimeout = 7000; readTimeout = 10000
            setRequestProperty("User-Agent", "TNT-Android")
        }
        return try {
            val code = connection.responseCode
            val body = (if (code in 200..299) connection.inputStream else connection.errorStream)
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
            if (code !in 200..299) throw IOException("备用翻译 HTTP $code")
            val result = org.json.JSONObject(body).optJSONObject("responseData")?.optString("translatedText").orEmpty()
            result.takeIf { it.isNotBlank() } ?: throw IOException("备用翻译没有返回译文")
        } finally { connection.disconnect() }
    }

    /** Third independent fallback; instances can be rate-limited, so failures are non-fatal. */
    private fun requestLingvaTranslate(text: String, from: String, to: String): String {
        val url = URL("https://lingva.ml/api/v1/${enc(from)}/${enc(to)}/${enc(text.take(2400))}")
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 4500
            readTimeout = 7000
            setRequestProperty("User-Agent", "Mozilla/5.0 TNT-Android")
            setRequestProperty("Accept", "application/json")
        }
        return try {
            val code = connection.responseCode
            val body = (if (code in 200..299) connection.inputStream else connection.errorStream)
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
            if (code !in 200..299) throw IOException("Lingva HTTP $code")
            val result = org.json.JSONObject(body).optString("translation").trim()
            result.takeIf { it.isNotBlank() } ?: throw IOException("Lingva 没有返回译文")
        } finally {
            connection.disconnect()
        }
    }

    /**
     * LibreTranslate-compatible public mirrors are used as additional independent
     * fallbacks. Each mirror has a short timeout; an unavailable instance never blocks
     * the next provider for the full default socket timeout.
     */
    private fun requestLibreTranslateMirrors(text: String, from: String, to: String): String {
        val endpoints = listOf(
            "https://translate.terraprint.co/translate",
            "https://translate.argosopentech.com/translate",
            "https://libretranslate.de/translate"
        )
        val errors = ArrayList<String>()
        for (endpoint in endpoints) {
            val connection = try {
                URL(endpoint).openConnection() as HttpURLConnection
            } catch (failure: Throwable) {
                errors.add(failure.message ?: "连接失败")
                continue
            }
            try {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.connectTimeout = 2800
                connection.readTimeout = 4200
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.setRequestProperty("Accept", "application/json")
                connection.setRequestProperty("User-Agent", "TNT-Android")
                val payload = org.json.JSONObject()
                    .put("q", text.take(4000))
                    .put("source", from)
                    .put("target", to)
                    .put("format", "text")
                    .toString()
                connection.outputStream.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                if (code !in 200..299) {
                    errors.add(endpoint.substringAfter("://").substringBefore("/") + ": HTTP " + code)
                    continue
                }
                val translated = org.json.JSONObject(body).optString("translatedText").trim()
                if (translated.isNotBlank()) return translated
                errors.add("实例返回空译文")
            } catch (failure: Throwable) {
                errors.add(failure.message ?: failure.javaClass.simpleName)
            } finally {
                connection.disconnect()
            }
        }
        throw IOException("LibreTranslate 镜像均无响应：" + errors.take(3).joinToString("；"))
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun extractMessageText(record: MsgRecord): String {
        val parts = ArrayList<String>()
        record.elements?.forEach { element ->
            runCatching {
                val elementClass = element.javaClass
                val textElement = elementClass.methods.firstOrNull {
                    it.parameterTypes.isEmpty() && it.name.contains("TextElement", true)
                }?.invoke(element)
                if (textElement != null) {
                    val value = textElement.javaClass.methods.firstOrNull {
                        it.parameterTypes.isEmpty() && (it.name == "getContent" || it.name == "getText")
                    }?.invoke(textElement)?.toString()
                    if (!value.isNullOrBlank()) parts.add(value)
                } else {
                    val value = elementClass.methods.firstOrNull {
                        it.parameterTypes.isEmpty() && (it.name == "getContent" || it.name == "getText")
                    }?.invoke(element)?.toString()
                    if (!value.isNullOrBlank()) parts.add(value)
                }
            }
        }
        return parts.joinToString("\n").take(2400)
    }

    private fun findMessageTextView(root: View): TextView? {
        if (root is TextView && root.text?.isNotBlank() == true) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findMessageTextView(root.getChildAt(i))
                if (found != null && found.text.toString().length > 1) return found
            }
        }
        return null
    }

    companion object {
        private val cancelledKeys = ConcurrentHashMap.newKeySet<String>()
        private val translatorExecutor = Executors.newFixedThreadPool(2)
        private const val KEY_FROM = "tnt.translate.from"
        private const val KEY_TO = "tnt.translate.to"
        private val langCodes = listOf("auto", "en", "zh", "ja", "ko", "fr", "de", "es", "ru", "th", "vi", "id")
        private val langNames = mapOf("auto" to "自动识别", "en" to "英语", "zh" to "中文", "ja" to "日语", "ko" to "韩语", "fr" to "法语", "de" to "德语", "es" to "西班牙语", "ru" to "俄语", "th" to "泰语", "vi" to "越南语", "id" to "印尼语")

        @JvmStatic fun showSettings(context: Context) {
            val cfg = ConfigManager.getDefaultConfig()
            val content = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(context, 20), dp(context, 10), dp(context, 20), dp(context, 8))
            }
            fun addLabel(text: String) {
                content.addView(TextView(context).apply { this.text = text; textSize = 12f; setPadding(0, dp(context, 8), 0, dp(context, 5)) })
            }
            addLabel("源语言")
            val from = Spinner(context).apply {
                adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, langCodes.map { languageName(it) })
                setSelection(langCodes.indexOf(cfg.getStringOrDefault(KEY_FROM, "auto")).coerceAtLeast(0))
            }
            addLabel("目标语言")
            val to = Spinner(context).apply {
                adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, langCodes.drop(1).map { languageName(it) })
                setSelection((langCodes.drop(1).indexOf(cfg.getStringOrDefault(KEY_TO, "zh"))).coerceAtLeast(0))
            }
            content.addView(from)
            content.addView(to)
            content.addView(TextView(context).apply {
                text = "在线翻译多源自动切换：Google、MyMemory、Lingva 与多个 LibreTranslate 镜像。单个服务超时或返回异常会自动尝试下一个；翻译文本会发送给对应翻译服务商处理，不经过 TNT 云端。请确保 QQ 可访问互联网。译文紧跟对应正文，每条消息只显示一条译文。"
                textSize = 11f
                setTextColor(0xFF718096.toInt())
                setPadding(0, dp(context, 10), 0, 0)
            })
            AlertDialog.Builder(context).setTitle("TNT · 自动翻译")
                .setView(content)
                .setPositiveButton("保存设置") { _, _ ->
                    cfg.edit().putString(KEY_FROM, langCodes[from.selectedItemPosition])
                        .putString(KEY_TO, langCodes.drop(1)[to.selectedItemPosition]).apply()
                    Toast.makeText(context, "语言方向已保存，重新进入聊天生效", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("关闭", null).showTNTStarfield(context)
        }

        private fun languageName(code: String): String = langNames[code] ?: code
        private fun isDark(view: View): Boolean = (view.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES
        private fun dp(view: View, n: Int) = (n * view.resources.displayMetrics.density + .5f).toInt()
        private fun dp(context: Context, n: Int) = (n * context.resources.displayMetrics.density + .5f).toInt()
    }
}
