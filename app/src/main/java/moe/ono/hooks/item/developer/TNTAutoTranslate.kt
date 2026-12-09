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
        if (!isEnabled || !msgItemView.isAttachedToWindow) return
        val record = msgRecord as? MsgRecord ?: return
        val sourceText = extractMessageText(record).trim()
        if (sourceText.length !in 2..2400 || sourceText.none { it.isLetter() }) return
        if (sourceText.startsWith("[") && sourceText.endsWith("]")) return
        val sourceView = findExactMessageTextView(msgItemView, sourceText) ?: return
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
        val row = LinearLayout(msgItemView.context).apply {
            tag = rowTag; orientation = LinearLayout.VERTICAL
            setPadding(dp(msgItemView, 8), dp(msgItemView, 5), dp(msgItemView, 8), dp(msgItemView, 5))
            background = GradientDrawable().apply {
                cornerRadius = dp(msgItemView, 8).toFloat()
                setColor(0x182F80ED); setStroke(dp(msgItemView, 1), 0x663F9AE5)
            }
        }
        val label = TextView(msgItemView.context).apply {
            text = "✦ TNT 翻译 · 正在识别"; textSize = 10f
            setTextColor(0xFF438FD8.toInt()); setPadding(0, 0, 0, dp(msgItemView, 3))
        }
        val translated = TextView(msgItemView.context).apply {
            textSize = 13f; setTextColor(if (isDark(msgItemView)) Color.WHITE else 0xFF25364A.toInt())
            setTextIsSelectable(true)
        }
        val cancel = TextView(msgItemView.context).apply {
            text = "取消本条翻译"; visibility = View.GONE; textSize = 10f
            setTextColor(0xFF438FD8.toInt()); setPadding(0, dp(msgItemView, 4), 0, 0)
            setOnClickListener { cancelledKeys.add(seq); (row.parent as? ViewGroup)?.removeView(row) }
        }
        row.addView(label); row.addView(translated); row.addView(cancel)
        parent.addView(row, (parent.indexOfChild(sourceView) + 1).coerceIn(0, parent.childCount),
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        translate(sourceText, from, to,
            onReady = { detected, result ->
                if (row.parent === parent && sourceView.parent === parent &&
                    sourceView.text?.toString()?.trim() == sourceText) {
                    label.text = "✦ TNT 翻译 · ${languageName(detected)} → ${languageName(to)}"
                    translated.text = result; cancel.visibility = View.VISIBLE
                }
            },
            onError = { message ->
                if (row.parent === parent && sourceView.parent === parent &&
                    sourceView.text?.toString()?.trim() == sourceText) {
                    label.text = "✦ TNT 翻译 · 翻译失败"; translated.text = message
                }
            })
    }

    private fun findExactMessageTextView(root: View, source: String): TextView? {
        val matches = ArrayList<TextView>()
        fun visit(view: View) {
            if (view is TextView && view !is EditText && view.text?.toString()?.trim() == source) matches.add(view)
            if (view is ViewGroup) for (i in 0 until view.childCount) visit(view.getChildAt(i))
        }
        visit(root)
        return matches.maxByOrNull { candidate ->
            var depth = 0; var parent = candidate.parent
            while (parent is View) { depth++; parent = parent.parent }
            depth
        }
    }

    private fun translate(text: String, from: String, to: String, onReady: (String, String) -> Unit, onError: (String) -> Unit) {
        val identifier = LanguageIdentification.getClient()
        val detect: (String) -> Unit = { detected ->
            val source = if (from == "auto") detected else from
            if (source == "und" || source == to) onError("未识别到需要翻译的语言")
            else {
                val sourceCode = TranslateLanguage.fromLanguageTag(source)
                val targetCode = TranslateLanguage.fromLanguageTag(to)
                if (sourceCode == null || targetCode == null) onError("当前语言方向暂不支持")
                else {
                    val translator = Translation.getClient(TranslatorOptions.Builder()
                        .setSourceLanguage(sourceCode).setTargetLanguage(targetCode).build())
                    // Do not require Wi-Fi: requiring it blocked first-time model downloads on mobile data.
                    translator.downloadModelIfNeeded(DownloadConditions.Builder().build())
                        .addOnSuccessListener {
                            translator.translate(text)
                                .addOnSuccessListener { result -> onReady(source, result); translator.close() }
                                .addOnFailureListener { error -> onError(error.message ?: "翻译失败"); translator.close() }
                        }
                        .addOnFailureListener { error ->
                            onError("语言包下载失败：" + (error.message ?: "请检查网络"))
                            translator.close()
                            Logger.w("TNT translate model download failed: " + error.javaClass.simpleName)
                        }
                }
            }
        }
        if (from == "auto") {
            identifier.identifyLanguage(text)
                .addOnSuccessListener { code -> identifier.close(); detect(code) }
                .addOnFailureListener { error -> identifier.close(); onError("语言识别失败：" + (error.message ?: "未知错误")) }
        } else { identifier.close(); detect(from) }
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
                text = "翻译使用 Google ML Kit 本地模型。首次使用会自动下载所需语言包（允许移动网络）；下载完成后可离线翻译。消息内容不会发送到 TNT 云端。译文紧跟对应正文，每条消息只显示一条译文。"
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
    }
}
