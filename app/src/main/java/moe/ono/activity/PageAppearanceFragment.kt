package moe.ono.activity

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*
import moe.ono.config.ConfigManager
import moe.ono.hooks.item.developer.TNTLiquidGlassRuntime
import moe.ono.hooks.item.developer.QQInterfaceStateDialog
import moe.ono.hooks.item.developer.glassChrome
import moe.ono.hooks.item.developer.glassPaper

/** Hosted by QQ's existing settings activity: no exported component or cross-process config. */
class PageAppearanceFragment : androidx.fragment.app.Fragment() {
    private val screenActivity get() = requireActivity()
    private var previewChange: (() -> Unit)? = null
    override fun onDestroyView() { previewChange = null; super.onDestroyView() }
    private val cfg get() = ConfigManager.getDefaultConfig()
    private val ink = Color.rgb(238, 244, 255)
    private val muted = Color.rgb(158, 176, 204)
    private val accent = Color.rgb(108, 190, 255)
    private val panel = Color.argb(168, 22, 34, 54)
    private val stroke = Color.argb(80, 220, 238, 255)

    override fun onCreateView(inflater: android.view.LayoutInflater, container: android.view.ViewGroup?, state: Bundle?): View {
        TNTLiquidGlassRuntime.install(screenActivity)
        val scroll = ScrollView(screenActivity).apply {
            setBackgroundColor(Color.rgb(9, 17, 30))
            isFillViewport = true
            setPadding(dp(16), dp(18), dp(16), dp(30))
            clipToPadding = false
        }
        val root = LinearLayout(screenActivity).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(root)


        root.addView(label("QQ  /  外观", 11f, accent, true))
        root.addView(label("页面风格", 28f, ink, true).apply { setPadding(0, dp(8), 0, dp(4)) })
        root.addView(label(
            "主界面与聊天可以分别设置。消息、手势和导航仍由 QQ 处理。",
            13f, muted
        ))
        root.addView(space(14))
        val preview = LinearLayout(screenActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(9), dp(10), dp(9), dp(10))
        }
        val sampleTitle = label("消息", 15f, ink, true).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        val sampleRow = label("小雨     周末去看海吧", 13f, ink).apply {
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        val sampleTabs = label("消息       联系人       动态", 13f, ink, true).apply { gravity = Gravity.CENTER }
        preview.addView(sampleTitle, LinearLayout.LayoutParams(-1, dp(44)))
        preview.addView(sampleRow)
        preview.addView(sampleTabs, LinearLayout.LayoutParams(-1, dp(44)))
        root.addView(preview)

        // Page style selector — the single source of truth for native vs. glass.
        val modeCard = card(root, "界面风格")
        val mode = RadioGroup(screenActivity).apply { orientation = RadioGroup.VERTICAL }
        val native = RadioButton(screenActivity).apply {
            id = View.generateViewId(); text = "原生 QQ 界面"; textSize = 14f; setTextColor(ink)
            buttonTintList = android.content.res.ColorStateList.valueOf(accent)
        }
        val glass = RadioButton(screenActivity).apply {
            id = View.generateViewId(); text = "液态玻璃"; textSize = 14f; setTextColor(ink)
            buttonTintList = android.content.res.ColorStateList.valueOf(accent)
        }
        mode.addView(native, RadioGroup.LayoutParams(-1, -2))
        mode.addView(glass, RadioGroup.LayoutParams(-1, -2))
        val glassNow = TNTLiquidGlassRuntime.isGlassEnabled()
        mode.check(if (glassNow) glass.id else native.id)
        modeCard.addView(mode)

        val pageCard = card(root, "页面独立开关")
        pageCard.addView(label("仅在液态玻璃模式下生效。", 12f, muted))
        pageCard.addView(space(6))
        val main = switchRow(pageCard, "QQ 主界面", "消息列表、联系人列表、顶栏和底部导航。",
            cfg.getBooleanOrDefault(KEY_MAIN, true))
        val mainTint = pageTintSpinner(cfg.getIntOrDefault(KEY_MAIN_TINT, -1))
        pageCard.addView(label("主界面专属色调", 12f, muted).apply { setPadding(0, dp(4), 0, dp(2)) })
        pageCard.addView(mainTint, LinearLayout.LayoutParams(-1, dp(46)))
        val chat = switchRow(pageCard, "QQ 聊天界面", "聊天标题栏、输入区域和底部操作栏。",
            cfg.getBooleanOrDefault(KEY_CHAT, true))
        val chatTint = pageTintSpinner(cfg.getIntOrDefault(KEY_CHAT_TINT, -1))
        pageCard.addView(label("聊天界面专属色调", 12f, muted).apply { setPadding(0, dp(4), 0, dp(2)) })
        pageCard.addView(chatTint, LinearLayout.LayoutParams(-1, dp(46)))

        val material = card(root, "材质与动效")
        val opacity = seekRow(material, "玻璃不透明度", 25, 95, cfg.getIntOrDefault(KEY_OPACITY, 72))
        val radius = seekRow(material, "圆角半径（dp）", 10, 34, cfg.getIntOrDefault(KEY_RADIUS, 22))
        material.addView(label("玻璃色调", 13f, ink, true).apply { setPadding(0, dp(8), 0, dp(4)) })
        val tint = Spinner(android.view.ContextThemeWrapper(screenActivity, android.R.style.Theme_Material)).apply {
            adapter = ArrayAdapter(
                context,
                android.R.layout.simple_spinner_item,
                listOf("星云蓝 · 默认", "冰川白 · 清透", "晨雾青 · 柔和")
            ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            setSelection(cfg.getIntOrDefault(KEY_TINT, 0).coerceIn(0, 2))
        }
        material.addView(tint, LinearLayout.LayoutParams(-1, dp(48)))
        val animation = switchRow(
            material, "切换动效", "切换页面时短暂淡入，不在后台持续绘制。",
            cfg.getBooleanOrFalse(KEY_ANIMATION)
        )

        fun updatePreview() {
            val isChat = !main.isChecked && chat.isChecked
            val enabled = glass.isChecked && (main.isChecked || chat.isChecked)
            val override = (if (isChat) chatTint else mainTint).selectedItemPosition - 1
            val shade = override.takeIf { it >= 0 } ?: tint.selectedItemPosition
            val night = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            preview.background = if (enabled) glassPaper(shade, night).apply { cornerRadius = dp(18).toFloat() }
                else rounded(if (night) Color.rgb(24, 25, 29) else Color.WHITE, stroke, 18)
            sampleTitle.text = if (isChat) "小雨" else "消息"
            sampleRow.text = if (isChat) "周末去看海吧" else "小雨     周末去看海吧"
            sampleTabs.text = if (isChat) "输入消息…" else "消息       联系人       动态"
            for (part in listOf(sampleTitle, sampleRow, sampleTabs)) {
                part.setTextColor(if (night) ink else Color.rgb(18, 39, 63))
                if (part !== sampleRow) {
                    part.background = if (enabled) glassChrome(screenActivity, night, dp(radius.progress + 10),
                        (opacity.progress + 25) * 255 / 100) else null
                    part.setPadding(dp(16), 0, dp(16), 0)
                }
            }
        }
        previewChange = ::updatePreview
        mode.setOnCheckedChangeListener { _, _ -> updatePreview() }
        for (sw in listOf(main, chat)) sw.setOnCheckedChangeListener { _, _ -> updatePreview() }
        for (spinner in listOf(tint, mainTint, chatTint)) spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = updatePreview()
        }
        updatePreview()
        val bars = card(root, "导航与状态栏")
        bars.addView(label("单独指定的栏位颜色优先于玻璃。设为跟随页面即可取消覆盖。", 12f, muted))
        bars.addView(Button(screenActivity).apply {
            text = "顶栏与底栏设置"
            setTextColor(ink)
            background = rounded(panel, stroke, 16)
            setOnClickListener { QQInterfaceStateDialog.show(screenActivity) }
        })
        root.addView(space(18))

        val save = Button(screenActivity).apply {
            text = "保存并应用"
            isAllCaps = false
            textSize = 15f
            setTextColor(Color.WHITE)
            background = rounded(Color.rgb(40, 124, 208), stroke, 18)
            setOnClickListener {
                val useGlass = glass.isChecked
                if (useGlass && !main.isChecked && !chat.isChecked) {
                    Toast.makeText(screenActivity, "至少选择一个玻璃页面", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                cfg.edit()
                    .putBoolean(moe.ono.config.FeatureAreaConfig.GLASS_MASTER_KEY, true)
                    .putBoolean(KEY_ENABLED, useGlass)
                    .putInt(KEY_MODE, if (useGlass) 1 else 0)
                    .putBoolean(KEY_MAIN, main.isChecked)
                    .putBoolean(KEY_CHAT, chat.isChecked)
                    .putInt(KEY_MAIN_TINT, mainTint.selectedItemPosition - 1)
                    .putInt(KEY_CHAT_TINT, chatTint.selectedItemPosition - 1)
                    .putInt(KEY_OPACITY, opacity.progress + 25)
                    .putInt(KEY_RADIUS, radius.progress + 10)
                    .putInt(KEY_TINT, tint.selectedItemPosition.coerceIn(0, 2))
                    .putBoolean(KEY_ANIMATION, animation.isChecked)
                    .apply()
                TNTLiquidGlassRuntime.refreshAll()
                Toast.makeText(
                    screenActivity,
                    if (useGlass) "已保存，返回 QQ 查看" else "已关闭液态玻璃",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        root.addView(save, LinearLayout.LayoutParams(-1, dp(54)))
        root.addView(space(10))
        val reset = Button(screenActivity).apply {
            text = "全部恢复原生 QQ"
            isAllCaps = false
            textSize = 13f
            setTextColor(ink)
            background = rounded(panel, stroke, 18)
            setOnClickListener {
                cfg.edit().putBoolean(KEY_ENABLED, false).putInt(KEY_MODE, 0).apply()
                QQInterfaceStateDialog.reset(screenActivity)
                mode.check(native.id)
                TNTLiquidGlassRuntime.refreshAll()
                Toast.makeText(screenActivity, "已恢复原生 QQ 界面", Toast.LENGTH_SHORT).show()
            }
        }
        root.addView(reset, LinearLayout.LayoutParams(-1, dp(50)))
        return scroll
    }

    private fun card(parent: LinearLayout, title: String): LinearLayout {
        val box = LinearLayout(screenActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(15), dp(14), dp(15), dp(14))
            background = rounded(panel, stroke, 21)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }
            addView(label(title, 15f, ink, true))
        }
        parent.addView(box)
        return box
    }

    private fun switchRow(parent: LinearLayout, title: String, detail: String, checked: Boolean): Switch {
        val row = LinearLayout(screenActivity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(5))
        }
        val texts = LinearLayout(screenActivity).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(label(title, 14f, ink, true))
        texts.addView(label(detail, 11f, muted).apply { setPadding(0, dp(3), 0, 0) })
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        val sw = Switch(screenActivity).apply {
            isChecked = checked
            thumbTintList = android.content.res.ColorStateList.valueOf(accent)
        }
        row.addView(sw)
        row.setOnClickListener { sw.toggle() }
        sw.contentDescription = title
        parent.addView(row)
        return sw
    }

    private fun pageTintSpinner(value: Int): Spinner = Spinner(android.view.ContextThemeWrapper(screenActivity, android.R.style.Theme_Material)).apply {
        adapter = ArrayAdapter(
            context,
            android.R.layout.simple_spinner_item,
            listOf("跟随全局", "星云蓝", "冰川白", "晨雾青")
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        setSelection((value + 1).coerceIn(0, 3))
    }

    private fun seekRow(parent: LinearLayout, title: String, min: Int, max: Int, value: Int): SeekBar {
        val caption = label("$title：${value.coerceIn(min, max)}", 13f, ink, true)
        parent.addView(caption)
        val seek = SeekBar(screenActivity).apply {
            this.max = max - min
            progress = value.coerceIn(min, max) - min
            progressTintList = android.content.res.ColorStateList.valueOf(accent)
            thumbTintList = android.content.res.ColorStateList.valueOf(accent)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, p: Int, fromUser: Boolean) {
                    caption.text = "$title：${p + min}"
                    previewChange?.invoke()
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        }
        parent.addView(seek)
        return seek
    }

    private fun label(value: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(screenActivity).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun space(height: Int) = View(screenActivity).apply { layoutParams = LinearLayout.LayoutParams(1, dp(height)) }

    private fun rounded(fill: Int, border: Int, radius: Int) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(radius).toFloat()
        setColor(fill)
        setStroke(dp(1), border)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density + .5f).toInt()

    companion object {
        const val KEY_ENABLED = "tnt_glass_enabled"
        const val KEY_MODE = "tnt_glass_mode"
        const val KEY_MAIN = "tnt_glass_main_page"
        const val KEY_CHAT = "tnt_glass_chat_page"
        const val KEY_ANIMATION = "tnt_glass_animation"
        const val KEY_OPACITY = "tnt_glass_opacity"
        const val KEY_RADIUS = "tnt_glass_radius"
        const val KEY_TINT = "tnt_glass_tint"
        const val KEY_MAIN_TINT = "tnt_glass_main_tint"
        const val KEY_CHAT_TINT = "tnt_glass_chat_tint"
    }
}
