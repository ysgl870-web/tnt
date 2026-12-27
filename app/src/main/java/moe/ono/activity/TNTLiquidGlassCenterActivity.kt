package moe.ono.activity

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*
import moe.ono.config.ConfigManager
import moe.ono.hooks.item.developer.TNTLiquidGlassRuntime

/**
 * Standalone Liquid Glass center — opened from QQ's TNT feature center, not from the TNT app.
 * Lets the user choose native QQ or the Telegram-inspired liquid glass page style.
 */
class TNTLiquidGlassCenterActivity : Activity() {
    private val cfg get() = ConfigManager.getDefaultConfig()
    private val ink = Color.rgb(238, 244, 255)
    private val muted = Color.rgb(158, 176, 204)
    private val accent = Color.rgb(108, 190, 255)
    private val panel = Color.argb(168, 22, 34, 54)
    private val stroke = Color.argb(80, 220, 238, 255)

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(android.R.style.Theme_DeviceDefault)
        super.onCreate(savedInstanceState)
        TNTLiquidGlassRuntime.install(this)
        window.statusBarColor = Color.rgb(9, 17, 30)
        window.navigationBarColor = Color.rgb(9, 17, 30)

        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.rgb(9, 17, 30))
            isFillViewport = true
            setPadding(dp(16), dp(18), dp(16), dp(30))
            clipToPadding = false
        }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(root)
        setContentView(scroll)

        root.addView(label("TNT  /  LIQUID GLASS", 11f, accent, true))
        root.addView(label("液态玻璃中心", 28f, ink, true).apply { setPadding(0, dp(8), 0, dp(4)) })
        root.addView(label(
            "整页液态玻璃底 + 悬浮玻璃顶栏/底栏（仿 Telegram 风格）。QQ 原生结构与交互保持不变，可随时切回原生界面。",
            13f, muted
        ))
        root.addView(space(18))

        // Page style selector — the single source of truth for native vs. glass.
        val modeCard = card(root, "界面风格")
        val mode = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        val native = RadioButton(this).apply {
            id = View.generateViewId(); text = "原生 QQ 界面"; textSize = 14f; setTextColor(ink)
            buttonTintList = android.content.res.ColorStateList.valueOf(accent)
        }
        val glass = RadioButton(this).apply {
            id = View.generateViewId(); text = "TNT 液态玻璃（Telegram 风格）"; textSize = 14f; setTextColor(ink)
            buttonTintList = android.content.res.ColorStateList.valueOf(accent)
        }
        mode.addView(native, RadioGroup.LayoutParams(-1, -2))
        mode.addView(glass, RadioGroup.LayoutParams(-1, -2))
        val glassNow = cfg.getBooleanOrFalse(KEY_ENABLED) &&
            cfg.getIntOrDefault(KEY_MODE, 1) == 1
        mode.check(if (glassNow) glass.id else native.id)
        modeCard.addView(mode)

        val pageCard = card(root, "页面独立开关")
        pageCard.addView(label("原生模式下所有页面都恢复 QQ 默认外观。", 12f, muted))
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
        val tint = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@TNTLiquidGlassCenterActivity,
                android.R.layout.simple_spinner_item,
                listOf("星云蓝 · 默认", "冰川白 · 清透", "晨雾青 · 柔和")
            ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
            setSelection(cfg.getIntOrDefault(KEY_TINT, 0).coerceIn(0, 2))
        }
        material.addView(tint, LinearLayout.LayoutParams(-1, dp(48)))
        val animation = switchRow(
            material, "流动高光", "低频、低亮度的高光扫过；关闭后保持静态玻璃质感。",
            cfg.getBooleanOrFalse(KEY_ANIMATION)
        )

        root.addView(label("说明", 14f, ink, true).apply { setPadding(dp(2), dp(18), 0, dp(6)) })
        root.addView(label(
            "• 主界面与聊天界面可分别开启或关闭。\n• 液态玻璃只替换页面底色与顶栏/底栏材质，不改变 QQ 的点击与消息逻辑。\n• 如款式与当前 QQ 版本不匹配，切回“原生 QQ 界面”即可立即恢复。",
            12f, muted
        ))
        root.addView(space(18))

        val save = Button(this).apply {
            text = "保存并应用"
            isAllCaps = false
            textSize = 15f
            setTextColor(Color.WHITE)
            background = rounded(Color.rgb(40, 124, 208), stroke, 18)
            setOnClickListener {
                val useGlass = glass.isChecked
                cfg.edit()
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
                    this@TNTLiquidGlassCenterActivity,
                    if (useGlass) "已应用液态玻璃，返回 QQ 查看" else "已恢复原生 QQ 界面",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        root.addView(save, LinearLayout.LayoutParams(-1, dp(54)))
        root.addView(space(10))
        val reset = Button(this).apply {
            text = "全部恢复原生 QQ"
            isAllCaps = false
            textSize = 13f
            setTextColor(ink)
            background = rounded(panel, stroke, 18)
            setOnClickListener {
                cfg.edit().putBoolean(KEY_ENABLED, false).putInt(KEY_MODE, 0).apply()
                TNTLiquidGlassRuntime.refreshAll()
                mode.check(native.id)
                Toast.makeText(this@TNTLiquidGlassCenterActivity, "已恢复原生 QQ 界面", Toast.LENGTH_SHORT).show()
            }
        }
        root.addView(reset, LinearLayout.LayoutParams(-1, dp(50)))
    }

    private fun card(parent: LinearLayout, title: String): LinearLayout {
        val box = LinearLayout(this).apply {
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
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(5))
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(label(title, 14f, ink, true))
        texts.addView(label(detail, 11f, muted).apply { setPadding(0, dp(3), 0, 0) })
        row.addView(texts, LinearLayout.LayoutParams(0, -2, 1f))
        val sw = Switch(this).apply {
            isChecked = checked
            thumbTintList = android.content.res.ColorStateList.valueOf(accent)
        }
        row.addView(sw)
        parent.addView(row)
        return sw
    }

    private fun pageTintSpinner(value: Int): Spinner = Spinner(this).apply {
        adapter = ArrayAdapter(
            this@TNTLiquidGlassCenterActivity,
            android.R.layout.simple_spinner_item,
            listOf("跟随全局", "星云蓝", "冰川白", "晨雾青")
        ).also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        setSelection((value + 1).coerceIn(0, 3))
    }

    private fun seekRow(parent: LinearLayout, title: String, min: Int, max: Int, value: Int): SeekBar {
        val caption = label("$title：${value.coerceIn(min, max)}", 13f, ink, true)
        parent.addView(caption)
        val seek = SeekBar(this).apply {
            this.max = max - min
            progress = value.coerceIn(min, max) - min
            progressTintList = android.content.res.ColorStateList.valueOf(accent)
            thumbTintList = android.content.res.ColorStateList.valueOf(accent)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(bar: SeekBar?, p: Int, fromUser: Boolean) {
                    caption.text = "$title：${p + min}"
                }
                override fun onStartTrackingTouch(bar: SeekBar?) = Unit
                override fun onStopTrackingTouch(bar: SeekBar?) = Unit
            })
        }
        parent.addView(seek)
        return seek
    }

    private fun label(value: String, size: Float, color: Int, bold: Boolean = false) =
        TextView(this).apply {
            text = value
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
        }

    private fun space(height: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, dp(height)) }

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
        const val KEY_MAIN_ANIMATION = "tnt_glass_main_animation"
        const val KEY_CHAT_ANIMATION = "tnt_glass_chat_animation"
    }
}
