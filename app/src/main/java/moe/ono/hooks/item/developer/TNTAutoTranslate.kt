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
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.languageid.LanguageIdentification
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.tencent.qqnt.kernel.nativeinterface.MsgRecord
import moe.ono.config.ConfigManager
import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.hooks.base.api.QQMessageViewListener
import moe.ono.util.Logger
import java.util.concurrent.ConcurrentHashMap

@HookItem(
    path = "抓取区/自动翻译",
    description = "自动识别聊天消息语言，在原文下方显示带标识的译文；支持手动设置语言方向和逐条取消。使用 Google ML Kit 本地模型，首次使用需下载语言包。"
)
class TNTAutoTranslate : BaseSwitchFunctionHookItem(), QQMessageViewListener.OnChatViewUpdateListener {
    override fun entry(classLoader: ClassLoader) {
        QQMessageViewListener.addMessageViewUpdateListener(this, this)
    }

    override fun onViewUpdateAfter(msgItemView: View, msgRecord: Any) {
        if (!isEnabled) return
        val frame = msgItemView as? ViewGroup ?: return
        val record = msgRecord as? MsgRecord ?: return
        val text = extractMessageText(record).trim()
        if (text.length !in 2..2400 || text.none { it.isLetter() }) return
        if (text.startsWith("[") && text.endsWith("]")) return
        val parent = findMessageTextView(frame)?.parent as? ViewGroup ?: return
        val seq = record.msgSeq.toString()
        val sourceView = findMessageTextView(frame) ?: return
        if (sourceView.tag == "tnt.translate.original") return
        val existing = parent.findViewWithTag<View>("tnt.translate.row")
        if (existing != null && existing.getTag(R.idTag()) == seq) return
        if (existing != null) parent.removeView(existing)
        sourceView.tag = "tnt.translate.original"
        val row = LinearLayout(frame.context).apply {
            tag = "tnt.translate.row"
            orientation = LinearLayout.VERTICAL
            setPadding(dp(frame, 8), dp(frame, 5), dp(frame, 8), dp(frame, 5))
            background = GradientDrawable().apply {
                cornerRadius = dp(frame, 8).toFloat()
                setColor(0x182F80ED)
                setStroke(dp(frame, 1), 0x663F9AE5)
            }
            setTag(R.idTag(), seq)
        }
        val label = TextView(frame.context).apply {
            text = "✦ TNT 翻译 · 识别中"
            textSize = 10f
            setTextColor(0xFF438FD8.toInt())
            setPadding(0, 0, 0, dp(frame, 3))
        }
        val translated = TextView(frame.context).apply {
            textSize = 13f
            setTextColor(if (isDark(frame)) Color.WHITE else 0xFF25364A.toInt())
            setTextIsSelectable(true)
        }
        val cancel = Button(frame.context).apply {
            text = "取消本条翻译"
            textSize = 10f
            minHeight = dp(frame, 30)
            minimumHeight = dp(frame, 30)
            setPadding(dp(frame, 8), 0, dp(frame, 8), 0)
            setOnClickListener {
                parent.removeView(row)
                sourceView.tag = null
                row.setTag(R.idTag(), "cancelled:$seq")
            }
        }
        row.addView(label)
        row.addView(translated)
        row.addView(cancel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(frame, 32)))
        val insertAt = (parent.indexOfChild(sourceView) + 1).coerceAtMost(parent.childCount)
        parent.addView(row, insertAt, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val cfg = ConfigManager.getDefaultConfig()
        val from = cfg.getStringOrDefault(KEY_FROM, "auto")
        val to = cfg.getStringOrDefault(KEY_TO, "zh")
        translate(text, from, to,
            onReady = { detected, result ->
                if (row.parent === parent && row.getTag(R.idTag()) == seq) {
                    label.text = "✦ TNT 翻译 · ${languageName(detected)} → ${languageName(to)}"
                    translated.text = result
                }
            },
            onError = { message ->
                if (row.parent === parent && row.getTag(R.idTag()) == seq) {
                    label.text = "✦ TNT 翻译 · 暂不可用"
                    translated.text = message
                }
            })
    }

    private fun translate(text: String, from: String, to: String, onReady: (String, String) -> Unit, onError: (String) -> Unit) {
        val id = LanguageIdentification.getClient()
        val detectAndTranslate: (String) -> Unit = { detected ->
            val source = if (from == "auto") detected else from
            if (source == "und" || source == to) {
                onError("未识别到需要翻译的语言")
            } else {
                val sourceCode = TranslateLanguage.fromLanguageTag(source)
                val targetCode = TranslateLanguage.fromLanguageTag(to)
                if (sourceCode == null || targetCode == null) {
                    onError("当前语言方向暂不支持")
                } else {
                    val options = TranslatorOptions.Builder().setSourceLanguage(sourceCode).setTargetLanguage(targetCode).build()
                    val translator = Translation.getClient(options)
                    translator.downloadModelIfNeeded(DownloadConditions.Builder().requireWifi().build())
                        .addOnSuccessListener {
                            translator.translate(text)
                                .addOnSuccessListener { result ->
                                    onReady(source, result)
                                    translator.close()
                                }
                                .addOnFailureListener { error ->
                                    onError(error.message ?: "翻译失败")
                                    translator.close()
                                }
                        }
                        .addOnFailureListener { error ->
                            onError("语言包下载失败，请检查网络或切换 Wi-Fi")
                            translator.close()
                            Logger.w("TNT translate model download failed: " + error.javaClass.simpleName)
                        }
                }
            }
            id.close()
        }
        if (from == "auto") {
            id.identifyLanguage(text)
                .addOnSuccessListener { code -> detectAndTranslate(code) }
                .addOnFailureListener {
                    id.close()
                    onError("语言识别失败")
                }
        } else {
            detectAndTranslate(from)
        }
    }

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
        if (root is TextView && root.text?.isNotBlank() == true && root.tag != "tnt.translate.original") return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                val found = findMessageTextView(root.getChildAt(i))
                if (found != null && found.text.toString().length > 1) return found
            }
        }
        return null
    }

    companion object {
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
                text = "翻译使用 Google ML Kit 本地模型。首次下载语言包约 30 MB，下载后离线可用；消息内容不会发送到 TNT 云端。"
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
                .setNegativeButton("关闭", null).show()
        }

        private fun languageName(code: String): String = langNames[code] ?: code
        private fun isDark(view: View): Boolean = true
        private fun dp(view: View, n: Int) = (n * view.resources.displayMetrics.density + .5f).toInt()
        private fun dp(context: Context, n: Int) = (n * context.resources.displayMetrics.density + .5f).toInt()
        private fun View.setTag(key: Int, value: Any) = setTag(key, value)
        private fun View.getTag(key: Int): Any? = getTag(key)
        private fun R.idTag(): Int = 0x7f0f7a31
    }
}
