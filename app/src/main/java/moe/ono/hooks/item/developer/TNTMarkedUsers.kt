package moe.ono.hooks.item.developer

import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Path
import android.graphics.drawable.Drawable
import android.view.View
import android.os.SystemClock
import android.view.MotionEvent
import android.view.Gravity
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ListView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.tencent.qqnt.kernel.nativeinterface.MsgRecord
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import moe.ono.config.ConfigManager
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.hooks.base.api.QQMessageViewListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.WeakHashMap
import java.io.File
import java.io.FileOutputStream
import moe.ono.util.ContextUtils

@HookItem(
    path = "抓取区/标记用户",
    description = "获取当前群友 QQ 号和名称，标记多个用户；其消息会显示头像标记、描边和醒目的消息文字。"
)
class TNTMarkedUsersEntry : BaseClickableFunctionHookItem() {
    override fun alwaysRun(): Boolean = true
    override fun entry(classLoader: ClassLoader) = TNTMarkedUsers.install(classLoader)
    override fun onClick(context: Context) = TNTMarkedUsers.showSettings(context)
}

/**
 * Mark badges are attached to each recycled AIO message item overlay, not to the screen.
 * This makes the avatar ring and label travel with the message while the list scrolls.
 */
internal object TNTMarkedUsers : QQMessageViewListener.OnChatViewUpdateListener {
    private const val KEY_ENABLED = "tnt.marked_users.enabled"
    private const val KEY_MEMBERS = "tnt.marked_users.members"
    private const val KEY_EFFECTS = "tnt.marked_users.effects"
    private const val KEY_PETS = "tnt.marked_users.pets"
    private const val KEY_PET_POSITIONS = "tnt.marked_users.pet_positions"
    private const val HOOK_CLASS = "com.tencent.mobileqq.aio.msglist.holder.AIOBubbleMsgItemVB"

    private data class MarkedMember(val uin: String, val name: String, val effects: Set<String> = emptySet(), val effectsCustom: Boolean = false, val avatarPath: String = "") {
        fun label(): String = (name.ifBlank { "未命名群友" }) + "  ·  " + uin
    }

    private val originals = WeakHashMap<TextView, Int>()
    private val badges = WeakHashMap<View, MarkBadgeDrawable>()
    private val renderedRows = WeakHashMap<View, MsgRecord>()
    private val installedFor = WeakHashMap<ClassLoader, Boolean>()
    private val lastEffectAt = HashMap<String, Long>()
    private var lastScreenEffectAt = 0L

    fun install(loader: ClassLoader) {
        // Registered through QQMessageViewListener below; avoid relying on a guessed
        // AIO holder class/method name that changes between QQ builds.
        android.util.Log.i("TNT-Marked", "Marker listener prepared")
    }

    override fun onViewUpdateAfter(msgItemView: View, msgRecord: Any) {
        val record = msgRecord as? MsgRecord ?: return
        msgItemView.post { applyToMessageRow(msgItemView, record) }
    }

    private fun findViewField(owner: Any): View? {
        var type: Class<*>? = owner.javaClass
        while (type != null) {
            for (field in type.declaredFields) {
                if (!View::class.java.isAssignableFrom(field.type)) continue
                val value = runCatching { field.isAccessible = true; field.get(owner) as? View }.getOrNull()
                if (value != null) return value
            }
            type = type.superclass
        }
        return null
    }

    private fun findAioItemField(owner: Any): Any? {
        var type: Class<*>? = owner.javaClass
        while (type != null) {
            for (field in type.declaredFields) {
                if (!field.type.name.contains("AIOMsgItem")) continue
                val value = runCatching { field.isAccessible = true; field.get(owner) }.getOrNull()
                if (value != null) return value
            }
            type = type.superclass
        }
        return null
    }

    private fun readMembers(): LinkedHashMap<String, MarkedMember> {
        val result = LinkedHashMap<String, MarkedMember>()
        val raw = runCatching {
            JSONArray(ConfigManager.getDefaultConfig().getStringOrDefault(KEY_MEMBERS, "[]"))
        }.getOrDefault(JSONArray())
        for (index in 0 until raw.length()) {
            val row = raw.optJSONObject(index) ?: continue
            val uin = row.optString("uin")
            if (uin.matches(Regex("[1-9][0-9]{4,11}"))) {
                result[uin] = MarkedMember(
                    uin, row.optString("name"),
                    (row.optJSONArray("effects")?.let { arr -> (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { value -> value.isNotBlank() } }.toSet() } ?: emptySet()),
                    row.optBoolean("effectsCustom", false),
                    row.optString("avatarPath")
                )
            }
        }
        return result
    }

    private fun persistMembers(members: Map<String, MarkedMember>) {
        val array = JSONArray()
        members.values.forEach { member ->
            val row = JSONObject().put("uin", member.uin).put("name", member.name.take(80))
            if (member.effectsCustom) {
                val effects = JSONArray()
                member.effects.forEach { effects.put(it) }
                row.put("effects", effects).put("effectsCustom", true)
            }
            if (member.avatarPath.isNotBlank()) row.put("avatarPath", member.avatarPath)
            array.put(row)
        }
        ConfigManager.getDefaultConfig().edit().putString(KEY_MEMBERS, array.toString()).commit()
        refreshRenderedRows()
    }

    private fun isEnabled(): Boolean = runCatching {
        ConfigManager.getDefaultConfig().getBooleanOrFalse(KEY_ENABLED)
    }.getOrDefault(false)

    fun showSettings(context: Context) {
        val cfg = ConfigManager.getDefaultConfig()
        val enabledBox = CheckBox(context).apply {
            text = "开启标记功能"
            textSize = 14f
            setTextColor(TNTColors.ink)
            isChecked = isEnabled()
        }
        val summary = TextView(context).apply {
            textSize = 12f
            setTextColor(TNTColors.textSecondary)
            setPadding(0, dp(context, 8), 0, dp(context, 8))
        }
        fun refreshSummary() {
            val members = readMembers()
            summary.text = if (members.isEmpty()) {
                "尚未标记群友。获取群友信息后，勾选一人或多人加入标记名单。"
            } else {
                "已标记 " + members.size + " 人：\n" +
                    members.values.joinToString("\n") { it.label() }
            }
        }
        refreshSummary()
        val fetch = android.widget.Button(context).apply {
            text = "获取群友信息 / 选择标记用户"
            isAllCaps = false
            setOnClickListener {
                if (TNTAutoPoke.currentGroup().isBlank()) {
                    Toast.makeText(context, "请先进入一个 QQ 群聊，再获取群友信息", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                isEnabled = false
                text = "正在读取当前群成员…"
                TNTAutoPoke.fetchCurrentGroupMembers { members ->
                    isEnabled = true
                    text = "获取群友信息 / 选择标记用户"
                    if (members.isEmpty()) {
                        Toast.makeText(context, "群成员列表为空，请确认当前群已加载完成后重试", Toast.LENGTH_LONG).show()
                        return@fetchCurrentGroupMembers
                    }
                    val current = readMembers()
                    val selected = LinkedHashMap(current)
                    val filtered = members.toMutableList()
                    val search = EditText(context).apply {
                        hint = "搜索 QQ 号、昵称或群名片（支持部分匹配）"
                        textSize = 14f
                        setSingleLine(true)
                        setPadding(dp(context, 12), dp(context, 8), dp(context, 12), dp(context, 8))
                        setTextColor(TNTColors.ink)
                        setHintTextColor(TNTColors.textMuted)
                    }
                    val list = ListView(context)
                    val adapter = ArrayAdapter(context, android.R.layout.simple_list_item_1, ArrayList<String>())
                    list.adapter = adapter
                    val count = TNTUi.label(context, "", 12f, TNTColors.textSecondary)
                    fun refresh(query: String = search.text?.toString().orEmpty()) {
                        val key = query.trim().lowercase(java.util.Locale.ROOT)
                        filtered.clear()
                        filtered.addAll(members.filter { member ->
                            key.isBlank() || member.uin.contains(key) ||
                                member.displayName.lowercase(java.util.Locale.ROOT).contains(key) ||
                                member.nick.lowercase(java.util.Locale.ROOT).contains(key) ||
                                member.card.lowercase(java.util.Locale.ROOT).contains(key) ||
                                member.remark.lowercase(java.util.Locale.ROOT).contains(key)
                        })
                        adapter.clear()
                        filtered.forEach { member ->
                            adapter.add((if (selected.containsKey(member.uin)) "✓  " else "＋  ") +
                                member.displayName + "   ·   " + member.uin)
                        }
                        count.text = "已标记 ${selected.size} 人 · 当前显示 ${filtered.size} 人"
                    }
                    search.addTextChangedListener(object : android.text.TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = refresh(s?.toString().orEmpty())
                        override fun afterTextChanged(s: android.text.Editable?) = Unit
                    })
                    val pickerPanel = LinearLayout(context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(context, 16), dp(context, 8), dp(context, 16), dp(context, 4))
                        addView(search, LinearLayout.LayoutParams(-1, dp(context, 46)))
                        addView(count, LinearLayout.LayoutParams(-1, dp(context, 30)))
                        addView(list, LinearLayout.LayoutParams(-1, dp(context, 340)))
                    }
                    refresh("")
                    val picker = AlertDialog.Builder(context)
                        .setTitle("当前群成员 · ${members.size} 人")
                        .setView(pickerPanel)
                        .setPositiveButton("保存标记名单", null)
                        .setNeutralButton("全选搜索结果", null)
                        .setNegativeButton("取消", null)
                        .create()
                    list.setOnItemClickListener { _, _, which, _ ->
                        val member = filtered.getOrNull(which) ?: return@setOnItemClickListener
                        if (selected.containsKey(member.uin)) selected.remove(member.uin)
                        else selected[member.uin] = MarkedMember(member.uin, member.displayName)
                        refresh()
                    }
                    picker.setOnShowListener {
                        picker.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                            filtered.forEach { selected[it.uin] = MarkedMember(it.uin, it.displayName) }
                            refresh()
                        }
                        picker.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                            persistMembers(selected)
                            refreshSummary()
                            Toast.makeText(context, "已标记 ${selected.size} 人", Toast.LENGTH_SHORT).show()
                            picker.dismiss()
                        }
                    }
                    picker.show()
                }
            }
        }
        val clear = android.widget.Button(context).apply {
            text = "清空标记名单"
            isAllCaps = false
            setOnClickListener {
                AlertDialog.Builder(context)
                    .setTitle("清空标记名单")
                    .setMessage("确定移除全部已标记用户吗？")
                    .setPositiveButton("清空") { _, _ ->
                        persistMembers(emptyMap())
                        refreshSummary()
                    }
                    .setNegativeButton("取消", null)
                    .showTNTStarfield(context)
            }
        }
        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 18), dp(context, 12), dp(context, 18), dp(context, 12))
            background = TNTUi.rounded(context, TNTColors.paperBright, TNTColors.paperLine, 18)
            addView(enabledBox)
            addView(fetch, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(context, 46)
            ).apply { topMargin = dp(context, 8) })
            addView(android.widget.Button(context).apply {
                text = "标记特效设置"
                isAllCaps = false
                setOnClickListener { showEffectsSettings(context) }
            }, LinearLayout.LayoutParams(-1, dp(context, 42)))
            addView(android.widget.Button(context).apply {
                text = "宠物扮演 · 管理 QQ 界面宠物"
                isAllCaps = false
                setOnClickListener { showPetManager(context) }
            }, LinearLayout.LayoutParams(-1, dp(context, 42)))
            addView(summary)
            addView(clear, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(context, 42)
            ))
            addView(TNTUi.label(
                context,
                "标记效果会附着在消息项中的头像位置：橙红色头像描边、头像下方“标记用户”徽标和消息文字强调色。列表滚动时徽标跟随消息项移动。",
                11f,
                TNTColors.textMuted
            ).apply { setPadding(0, dp(context, 10), 0, 0) })
        }
        AlertDialog.Builder(context)
            .setTitle("TNT · 标记用户")
            .setView(ScrollView(context).apply { addView(panel) })
            .setPositiveButton("保存设置") { _, _ ->
                val enabledNow = enabledBox.isChecked
                cfg.edit().putBoolean(KEY_ENABLED, enabledNow).commit()
                refreshRenderedRows()
                Toast.makeText(
                    context,
                    if (enabledNow) "标记功能已开启" else "标记功能已关闭",
                    Toast.LENGTH_SHORT
                ).show()
            }
            .setNegativeButton("关闭", null)
            .showTNTStarfield(context)
    }

    private val effectOptions = linkedMapOf(
        "stars" to "星光横穿屏幕（大范围动画）",
        "crack" to "屏幕碎裂（消息附近全屏裂纹）",
        "name_color" to "昵称/消息强调色",
        "emoji" to "搞怪表情徽标",
        "pea" to "远距离豌豆射手（向标记用户发射）"
    )

    private fun globalEffects(): Set<String> = runCatching {
        val raw = JSONArray(ConfigManager.getDefaultConfig().getStringOrDefault(KEY_EFFECTS, """["stars","name_color","emoji","pea"]"""))
        (0 until raw.length()).mapNotNull { raw.optString(it).takeIf(String::isNotBlank) }.toSet()
    }.getOrDefault(setOf("stars", "name_color", "emoji", "pea"))

    private fun effectsFor(member: MarkedMember): Set<String> =
        if (member.effectsCustom) member.effects else globalEffects()

    private fun showEffectsSettings(context: Context) {
        val current = globalEffects()
        val keys = effectOptions.keys.toList()
        val checks = BooleanArray(keys.size) { keys[it] in current }
        val labels = keys.map { effectOptions[it] ?: it }.toTypedArray()
        AlertDialog.Builder(context)
            .setTitle("标记特效 · 全局默认")
            .setMultiChoiceItems(labels, checks) { _, which, checked -> checks[which] = checked }
            .setPositiveButton("应用到全部标记用户") { _, _ ->
                val effects = keys.filterIndexed { index, _ -> checks[index] }
                val array = JSONArray().also { out -> effects.forEach { out.put(it) } }
                ConfigManager.getDefaultConfig().edit().putString(KEY_EFFECTS, array.toString()).commit()
                val members = readMembers().mapValues { (_, member) -> member.copy(effects = emptySet(), effectsCustom = false) }
                persistMembers(members)
                Toast.makeText(context, "已更新全部标记用户的特效", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("为指定用户设置") { _, _ ->
                val effects = keys.filterIndexed { index, _ -> checks[index] }.toSet()
                showPerUserEffectsPicker(context, effects)
            }
            .setNegativeButton("取消", null)
            .showTNTStarfield(context)
    }

    private fun showPerUserEffectsPicker(context: Context, effects: Set<String>) {
        val members = readMembers().values.toList()
        if (members.isEmpty()) {
            Toast.makeText(context, "请先标记至少一位群友", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = members.map { it.label() }.toTypedArray()
        val checked = BooleanArray(members.size)
        AlertDialog.Builder(context)
            .setTitle("选择应用特效的标记用户")
            .setMultiChoiceItems(labels, checked) { _, which, value -> checked[which] = value }
            .setPositiveButton("应用") { _, _ ->
                val updated = readMembers()
                members.forEachIndexed { index, member ->
                    if (checked[index]) updated[member.uin] = member.copy(effects = effects, effectsCustom = true)
                }
                persistMembers(updated)
                Toast.makeText(context, "已为选中的用户单独设置特效", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("全选") { _, _ ->
                val updated = readMembers()
                members.forEach { updated[it.uin] = it.copy(effects = effects, effectsCustom = true) }
                persistMembers(updated)
                Toast.makeText(context, "已为全部标记用户设置特效", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("返回", null)
            .showTNTStarfield(context)
    }

    private fun readPetIds(): Set<String> = runCatching {
        val raw = JSONArray(ConfigManager.getDefaultConfig().getStringOrDefault(KEY_PETS, "[]"))
        (0 until raw.length()).mapNotNull { raw.optString(it).takeIf { value -> value.isNotBlank() } }.toSet()
    }.getOrDefault(emptySet())

    private fun savePetIds(ids: Set<String>) {
        val array = JSONArray()
        ids.forEach { array.put(it) }
        ConfigManager.getDefaultConfig().edit().putString(KEY_PETS, array.toString()).commit()
    }

    private fun capturePetAvatar(row: View, member: MarkedMember) {
        if (member.avatarPath.isNotBlank() && File(member.avatarPath).isFile) return
        val avatar = findAvatar(row) ?: return
        val drawable = avatar.drawable ?: return
        runCatching {
            val width = avatar.width.coerceIn(1, 512)
            val height = avatar.height.coerceIn(1, 512)
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            drawable.setBounds(0, 0, width, height)
            drawable.draw(canvas)
            val directory = File(row.context.filesDir, "tnt_pet_avatars")
            if (!directory.exists()) directory.mkdirs()
            val file = File(directory, member.uin + ".png")
            FileOutputStream(file).use { output ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
                output.flush()
            }
            bitmap.recycle()
            val all = readMembers()
            val current = all[member.uin] ?: member
            all[member.uin] = current.copy(avatarPath = file.absolutePath)
            persistMembers(all)
        }
    }

    private fun showPetManager(context: Context) {
        val members = readMembers().values.toList()
        if (members.isEmpty()) {
            Toast.makeText(context, "请先标记群友，再创建宠物", Toast.LENGTH_SHORT).show()
            return
        }
        val active = readPetIds()
        val checked = BooleanArray(members.size) { members[it].uin in active }
        val labels = members.map { it.label() + if (File(it.avatarPath).isFile) " · 已保存头像" else " · 等待捕获头像" }.toTypedArray()
        AlertDialog.Builder(context)
            .setTitle("宠物扮演 · 选择要展示的群友")
            .setMultiChoiceItems(labels, checked) { _, which, value -> checked[which] = value }
            .setPositiveButton("创建 / 更新宠物") { _, _ ->
                val selected = members.filterIndexed { index, _ -> checked[index] }
                val withoutAvatar = selected.filter { !File(it.avatarPath).isFile }
                val activeIds = selected.filter { File(it.avatarPath).isFile }.map { it.uin }.toSet()
                savePetIds(activeIds)
                // Reconcile both additions and removals; unchecked pets must disappear immediately.
                showPetOverlays()
                Toast.makeText(context,
                    if (withoutAvatar.isEmpty()) "已更新 QQ 界面宠物" else "部分头像尚未捕获，请在群聊中等对应用户发言后重试",
                    Toast.LENGTH_LONG).show()
            }
            .setNeutralButton("删除选中宠物") { _, _ ->
                val remove = members.filterIndexed { index, _ -> checked[index] }.map { it.uin }.toSet()
                savePetIds(active - remove)
                removePetOverlays(remove)
                Toast.makeText(context, "已删除选中的宠物", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("关闭", null)
            .showTNTStarfield(context)
    }

    private fun showPetOverlays() {
        val activity = ContextUtils.getCurrentActivity() ?: return
        if (activity.isFinishing || activity.isDestroyed) return
        val root = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
        val pets = readPetIds()
        val activeTags = pets.map { "tnt_pet_$it" }.toSet()
        // Remove stale overlay views when a pet is unchecked or its record was deleted.
        for (index in root.childCount - 1 downTo 0) {
            val child = root.getChildAt(index)
            val tag = child.tag as? String
            if (tag?.startsWith("tnt_pet_") == true && tag !in activeTags) {
                child.animate().alpha(0f).scaleX(0.75f).scaleY(0.75f).setDuration(140L)
                    .withEndAction { (child.parent as? ViewGroup)?.removeView(child) }.start()
            }
        }
        val members = readMembers()
        val positions = runCatching {
            JSONObject(ConfigManager.getDefaultConfig().getStringOrDefault(KEY_PET_POSITIONS, "{}"))
        }.getOrDefault(JSONObject())
        val sayings = listOf("今天也要开心呀！", "摸鱼中，请勿打扰。", "收到！马上出现！", "我正在观察群聊。", "主人，给我点个赞？", "今天的运气是——大吉！")
        pets.forEachIndexed { index, uin ->
            val member = members[uin] ?: return@forEachIndexed
            val tagName = "tnt_pet_$uin"
            if (root.findViewWithTag<View>(tagName) != null) return@forEachIndexed
            // A little character rather than a flat avatar tile: speech bubble, ears,
            // round portrait, paws and a name tag form a recognizable chat pet.
            val card = FrameLayout(activity).apply {
                tag = tagName
                background = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
                elevation = dp(activity, 10).toFloat()
                isClickable = true
                contentDescription = "TNT 宠物 " + member.name
            }
            val bubble = TextView(activity).apply {
                text = sayings.random()
                textSize = 11f
                setTextColor(Color.rgb(58, 49, 70))
                maxLines = 2
                gravity = Gravity.CENTER
                setPadding(dp(activity, 8), dp(activity, 5), dp(activity, 8), dp(activity, 5))
                background = TNTUi.rounded(activity, Color.WHITE, 0xFFFFC857.toInt(), 14)
                elevation = dp(activity, 3).toFloat()
            }
            card.addView(bubble, FrameLayout.LayoutParams(dp(activity, 104), FrameLayout.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            })
            val ears = TextView(activity).apply {
                text = "ฅ^•ﻌ•^ฅ"
                textSize = 20f
                gravity = Gravity.CENTER
                setTextColor(0xFF8C5B37.toInt())
            }
            card.addView(ears, FrameLayout.LayoutParams(dp(activity, 82), dp(activity, 30)).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                topMargin = dp(activity, 32)
            })
            val avatarFrame = FrameLayout(activity).apply {
                background = TNTUi.rounded(activity, 0xFFFFE9C7.toInt(), 0xFFFFB84D.toInt(), 32)
                clipToOutline = true
                elevation = dp(activity, 5).toFloat()
            }
            val avatar = ImageView(activity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                val bitmap = BitmapFactory.decodeFile(member.avatarPath)
                if (bitmap != null) setImageBitmap(bitmap) else setImageResource(android.R.drawable.sym_def_app_icon)
                clipToOutline = true
                background = TNTUi.rounded(activity, Color.WHITE, Color.TRANSPARENT, 30)
            }
            avatarFrame.addView(avatar, FrameLayout.LayoutParams(dp(activity, 58), dp(activity, 58), Gravity.CENTER))
            card.addView(avatarFrame, FrameLayout.LayoutParams(dp(activity, 62), dp(activity, 62)).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                topMargin = dp(activity, 49)
            })
            card.addView(TextView(activity).apply {
                text = "🐾  " + member.name.ifBlank { uin } + "  🐾"
                textSize = 10f
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                maxLines = 1
                setPadding(dp(activity, 7), dp(activity, 3), dp(activity, 7), dp(activity, 3))
                background = TNTUi.rounded(activity, 0xFF7652A2.toInt(), 0xFFBDA3E8.toInt(), 20)
            }, FrameLayout.LayoutParams(dp(activity, 104), FrameLayout.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                topMargin = dp(activity, 114)
            })
            card.setOnClickListener {
                bubble.text = sayings.filterNot { line -> line == bubble.text }.randomOrNull() ?: sayings.random()
                card.animate().rotationBy(if (card.rotation == 0f) 5f else -5f).setDuration(150L)
                    .withEndAction { card.animate().rotation(0f).setDuration(150L).start() }.start()
            }
            var downX = 0f
            var downY = 0f
            var startLeft = 0
            var startTop = 0
            val position = positions.optJSONObject(uin) ?: JSONObject()
            val params = FrameLayout.LayoutParams(dp(activity, 112), dp(activity, 148)).apply {
                leftMargin = position.optInt("x", dp(activity, 12 + index * 116))
                topMargin = position.optInt("y", dp(activity, 190 + index * 32))
                gravity = Gravity.TOP or Gravity.START
            }
            card.setOnTouchListener { view, event ->
                val lp = view.layoutParams as FrameLayout.LayoutParams
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.rawX; downY = event.rawY
                        startLeft = lp.leftMargin; startTop = lp.topMargin
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        lp.leftMargin = (startLeft + event.rawX - downX).toInt().coerceIn(0, (root.width - view.width).coerceAtLeast(0))
                        lp.topMargin = (startTop + event.rawY - downY).toInt().coerceIn(0, (root.height - view.height).coerceAtLeast(0))
                        view.layoutParams = lp
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        val moved = kotlin.math.abs(event.rawX - downX) + kotlin.math.abs(event.rawY - downY)
                        if (moved < dp(activity, 8)) view.performClick()
                        positions.put(uin, JSONObject().put("x", lp.leftMargin).put("y", lp.topMargin))
                        ConfigManager.getDefaultConfig().edit().putString(KEY_PET_POSITIONS, positions.toString()).apply()
                        true
                    }
                    else -> true
                }
            }
            root.addView(card, params)
            val autoSay = object : Runnable {
                override fun run() {
                    if (!card.isAttachedToWindow) return
                    bubble.text = sayings.filterNot { line -> line == bubble.text }.randomOrNull() ?: sayings.random()
                    card.postDelayed(this, 45_000L)
                }
            }
            card.postDelayed(autoSay, 45_000L)
        }
    }

    private fun removePetOverlays(ids: Set<String>) {
        val activity = ContextUtils.getCurrentActivity() ?: return
        val root = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
        ids.forEach { uin -> root.findViewWithTag<View>("tnt_pet_$uin")?.let { root.removeView(it) } }
    }

    private fun triggerScreenEffects(row: View, member: MarkedMember, effects: Set<String>) {
        val now = SystemClock.uptimeMillis()
        synchronized(lastEffectAt) {
            val previous = lastEffectAt[member.uin] ?: 0L
            if (now - previous < 3_500L || now - lastScreenEffectAt < 700L) return
            lastEffectAt[member.uin] = now
            lastScreenEffectAt = now
            if (lastEffectAt.size > 128) lastEffectAt.entries.removeAll { now - it.value > 60_000L }
        }
        val activity = ContextUtils.getCurrentActivity() ?: return
        if (activity.isFinishing || activity.isDestroyed) return
        val root = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
        val avatar = findAvatar(row)
        val point = IntArray(2)
        val rootPoint = IntArray(2)
        (avatar ?: row).getLocationOnScreen(point)
        root.getLocationOnScreen(rootPoint)
        val targetX = (point[0] - rootPoint[0] + (avatar?.width ?: row.width) / 2f).coerceIn(0f, root.width.toFloat())
        val targetY = (point[1] - rootPoint[1] + (avatar?.height ?: row.height) / 2f).coerceIn(0f, root.height.toFloat())
        root.findViewWithTag<View>("tnt_mark_screen_effect")?.let { root.removeView(it) }
        val overlay = ScreenEffectOverlay(activity, effects, targetX, targetY).apply {
            tag = "tnt_mark_screen_effect"
            isClickable = false
            isFocusable = false
        }
        root.addView(overlay, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT
        ))
        overlay.postDelayed({
            (overlay.parent as? ViewGroup)?.removeView(overlay)
        }, 1_900L)
    }

    private class ScreenEffectOverlay(
        context: Context,
        private val effects: Set<String>,
        private val targetX: Float,
        private val targetY: Float
    ) : View(context) {
        private val density = resources.displayMetrics.density.coerceAtLeast(1f)
        private val started = SystemClock.uptimeMillis()
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val elapsed = SystemClock.uptimeMillis() - started
            val progress = (elapsed / 1_650f).coerceIn(0f, 1f)
            val fade = (1f - progress).coerceIn(0f, 1f)
            if ("stars" in effects) drawStarTrail(canvas, progress, fade)
            if ("crack" in effects) drawScreenCrack(canvas, progress, fade)
            if ("pea" in effects) drawPeaShooter(canvas, progress, fade)
            if (elapsed < 1_650L) postInvalidateDelayed(16L)
        }

        private fun drawStarTrail(canvas: Canvas, progress: Float, fade: Float) {
            val y = height * 0.27f
            val x = -dp(80) + (width + dp(160)) * progress
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(5).toFloat()
            paint.strokeCap = Paint.Cap.ROUND
            paint.color = 0xFFFFD45E.toInt()
            paint.alpha = (220 * fade).toInt()
            canvas.drawLine(x - dp(95), y + dp(24), x, y, paint)
            paint.style = Paint.Style.FILL
            paint.color = Color.WHITE
            paint.alpha = (245 * fade).toInt()
            canvas.drawCircle(x, y, dp(8).toFloat(), paint)
            paint.color = 0xFFFFC94F.toInt()
            canvas.drawCircle(x, y, dp(15).toFloat(), paint)
            for (index in 0..4) {
                val sx = (x - dp(55) + index * dp(27)).coerceIn(0f, width.toFloat())
                val sy = y + kotlin.math.sin((index + progress * 7.0) * 1.4).toFloat() * dp(20)
                drawStar(canvas, sx, sy, dp(if (index % 2 == 0) 10 else 6).toFloat(), fade)
            }
        }

        private fun drawStar(canvas: Canvas, cx: Float, cy: Float, radius: Float, fade: Float) {
            val path = Path()
            for (index in 0 until 10) {
                val angle = Math.PI * index / 5.0 - Math.PI / 2.0
                val r = if (index % 2 == 0) radius else radius * 0.42f
                val x = cx + kotlin.math.cos(angle).toFloat() * r
                val y = cy + kotlin.math.sin(angle).toFloat() * r
                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            paint.style = Paint.Style.FILL
            paint.color = 0xFFFFD54F.toInt()
            paint.alpha = (255 * fade).toInt()
            canvas.drawPath(path, paint)
        }

        private fun drawScreenCrack(canvas: Canvas, progress: Float, fade: Float) {
            val radius = dp(24) + maxOf(width, height) * 0.86f * progress
            val path = Path()
            for (ray in 0 until 12) {
                val angle = Math.PI * 2.0 * ray / 12.0
                val x1 = targetX + kotlin.math.cos(angle).toFloat() * dp(10)
                val y1 = targetY + kotlin.math.sin(angle).toFloat() * dp(10)
                val x2 = targetX + kotlin.math.cos(angle + 0.10).toFloat() * radius * 0.55f
                val y2 = targetY + kotlin.math.sin(angle + 0.10).toFloat() * radius * 0.55f
                val x3 = targetX + kotlin.math.cos(angle).toFloat() * radius
                val y3 = targetY + kotlin.math.sin(angle).toFloat() * radius
                path.moveTo(x1, y1); path.lineTo(x2, y2); path.lineTo(x3, y3)
            }
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dp(4).toFloat()
            paint.strokeJoin = Paint.Join.ROUND
            paint.color = 0xFFBDEBFF.toInt()
            paint.alpha = (230 * fade).toInt()
            canvas.drawPath(path, paint)
            paint.strokeWidth = 1.5f * density
            paint.color = Color.WHITE
            paint.alpha = (255 * fade).toInt()
            canvas.drawPath(path, paint)
            paint.style = Paint.Style.FILL
            paint.color = 0x55FFFFFF
            paint.alpha = (70 * fade).toInt()
            canvas.drawCircle(targetX, targetY, radius * 0.35f, paint)
        }

        private fun drawPeaShooter(canvas: Canvas, progress: Float, fade: Float) {
            val shooterX = if (targetX > width * 0.52f) dp(54).toFloat() else width - dp(54).toFloat()
            val shooterY = if (targetY < height * 0.55f) height * 0.78f else height * 0.18f
            val direction = if (targetX > shooterX) 1f else -1f
            paint.style = Paint.Style.FILL
            paint.color = 0xFF3B9D55.toInt(); paint.alpha = (255 * fade).toInt()
            canvas.drawOval(shooterX - dp(23), shooterY + dp(17), shooterX + dp(23), shooterY + dp(34), paint)
            canvas.drawOval(shooterX - dp(26), shooterY + dp(8), shooterX - dp(5), shooterY + dp(20), paint)
            canvas.drawOval(shooterX + dp(5), shooterY + dp(8), shooterX + dp(26), shooterY + dp(20), paint)
            paint.color = 0xFF66C65A.toInt()
            canvas.drawCircle(shooterX, shooterY, dp(24).toFloat(), paint)
            paint.color = 0xFF2D8C48.toInt()
            val muzzleA = shooterX + direction * dp(10)
            val muzzleB = shooterX + direction * dp(43)
            canvas.drawOval(minOf(muzzleA, muzzleB), shooterY - dp(16), maxOf(muzzleA, muzzleB), shooterY + dp(3), paint)
            paint.color = 0xFF174F35.toInt()
            canvas.drawCircle(shooterX - dp(7), shooterY - dp(4), dp(3).toFloat(), paint)
            paint.color = Color.WHITE
            canvas.drawCircle(shooterX - dp(8), shooterY - dp(5), dp(1).toFloat(), paint)
            paint.color = 0xFFB7ED66.toInt()
            for (shot in 0..2) {
                val shotProgress = (progress * 1.35f - shot * 0.24f).coerceIn(0f, 1f)
                if (progress * 1.35f < shot * 0.24f) continue
                val x = shooterX + (targetX - shooterX) * shotProgress
                val y = shooterY - dp(8) + (targetY - shooterY) * shotProgress
                canvas.drawCircle(x, y, dp(6).toFloat(), paint)
                paint.color = 0xFF4D9E39.toInt()
                canvas.drawCircle(x - dp(2), y - dp(2), dp(2).toFloat(), paint)
                paint.color = 0xFFB7ED66.toInt()
            }
            paint.color = 0xFFFFD166.toInt()
            paint.textSize = dp(12).toFloat()
            paint.alpha = (255 * fade).toInt()
            canvas.drawText("PEW!", shooterX - dp(23), shooterY + dp(53), paint)
        }

        private fun dp(value: Int): Int = (value * density + 0.5f).toInt()
    }

    private fun applyToMessageRow(row: View, record: MsgRecord) {
        synchronized(renderedRows) { renderedRows[row] = record }
        // Restore previous colors first because QQ recycles view holders for different senders.
        restoreTextColors(row)
        val sender = runCatching { record.senderUin.toString() }.getOrDefault("")
        val isGroup = runCatching { record.chatType == moe.ono.bridge.ntapi.ChatTypeConstants.GROUP }.getOrDefault(false)
        val member = if (isEnabled() && isGroup && sender.isNotBlank()) readMembers()[sender] else null
        if (member == null) {
            removeBadge(row)
            return
        }
        val effects = effectsFor(member)
        if ("name_color" in effects) highlightSenderName(row, member.name)
        attachBadge(row, member, effects)
        capturePetAvatar(row, member)
        if (effects.any { it == "stars" || it == "crack" || it == "pea" }) {
            row.post { triggerScreenEffects(row, member, effects) }
        }
        if (readPetIds().isNotEmpty()) row.post { showPetOverlays() }
    }

    private fun restoreTextColors(root: View) {
        walk(root) { view ->
            if (view is TextView) {
                val previous = synchronized(originals) { originals.remove(view) }
                if (previous != null) runCatching { view.setTextColor(previous) }
            }
        }
    }

    private fun highlightSenderName(root: View, senderName: String) {
        if (senderName.isBlank()) return
        val candidates = ArrayList<TextView>()
        walk(root) { view ->
            if (view !is TextView) return@walk
            val value = view.text?.toString()?.trim().orEmpty()
            if (value == senderName || value.startsWith(senderName + " ") || value.startsWith(senderName + "·")) {
                candidates.add(view)
            }
        }
        val target = candidates.minByOrNull { it.width * it.height }
        if (target != null) {
            synchronized(originals) { originals[target] = target.currentTextColor }
            target.setTextColor(TNTColors.accentWarm)
        } else {
            // Some compact QQ layouts omit the sender label; retain a visible fallback.
            highlightMessageText(root)
        }
    }

    private fun highlightMessageText(root: View) {
        val candidates = ArrayList<TextView>()
        walk(root) { view ->
            if (view !is TextView) return@walk
            val value = view.text?.toString()?.trim().orEmpty()
            if (value.isBlank() || value.length > 800) return@walk
            if (value.matches(Regex("[0-9:：./ -]{2,24}"))) return@walk
            candidates.add(view)
        }
        val prioritized = candidates.sortedByDescending { view ->
            val idName = runCatching {
                if (view.id == View.NO_ID) "" else view.resources.getResourceEntryName(view.id)
            }.getOrDefault("").lowercase()
            val idScore = when {
                idName.contains("content") || idName.contains("message") || idName.contains("msg_text") -> 1000
                idName.contains("text") || idName.contains("body") -> 600
                idName.contains("name") || idName.contains("nick") || idName.contains("time") -> -500
                else -> 0
            }
            idScore + (view.width * view.height / 100).coerceAtMost(500) +
                view.text?.length.orZero().coerceAtMost(100)
        }
        // Prefer the actual message body; do not color the sender's nickname or timestamp.
        prioritized.take(1).forEach { view ->
            synchronized(originals) { originals[view] = view.currentTextColor }
            view.setTextColor(TNTColors.accentWarm)
        }
    }

    private fun Int?.orZero(): Int = this ?: 0

    private fun refreshRenderedRows() {
        val snapshot = synchronized(renderedRows) {
            renderedRows.entries.map { it.key to it.value }
        }
        snapshot.forEach { (row, record) ->
            row.post { applyToMessageRow(row, record) }
        }
    }

    private fun attachBadge(root: View, member: MarkedMember, effects: Set<String>) {
        val avatar = findAvatar(root)
        if (avatar == null || root.width <= 0 || root.height <= 0) {
            removeBadge(root)
            return
        }
        val rootLocation = IntArray(2)
        val avatarLocation = IntArray(2)
        root.getLocationOnScreen(rootLocation)
        avatar.getLocationOnScreen(avatarLocation)
        val d = root.resources.displayMetrics.density
        val rect = RectF(
            (avatarLocation[0] - rootLocation[0]).toFloat(),
            (avatarLocation[1] - rootLocation[1]).toFloat(),
            (avatarLocation[0] - rootLocation[0] + avatar.width).toFloat(),
            (avatarLocation[1] - rootLocation[1] + avatar.height).toFloat()
        )
        val drawable = synchronized(badges) {
            val old = badges.remove(root)
            if (old != null) root.overlay.remove(old)
            MarkBadgeDrawable(d, rect, member.name.ifBlank { "标记用户" }, effects).also {
                badges[root] = it
            }
        }
        drawable.bounds = Rect(0, 0, root.width, root.height)
        root.overlay.add(drawable)
        root.invalidate()
    }

    private fun removeBadge(root: View) {
        synchronized(badges) {
            badges.remove(root)?.let { root.overlay.remove(it) }
        }
        root.invalidate()
    }

    private fun findAvatar(root: View): ImageView? {
        val preferred = ArrayList<Pair<Int, ImageView>>()
        val fallback = ArrayList<Pair<Int, ImageView>>()
        val density = root.resources.displayMetrics.density.coerceAtLeast(1f)
        walk(root) { view ->
            if (view !is ImageView || view.width <= 0 || view.height <= 0) return@walk
            val widthDp = view.width / density
            val heightDp = view.height / density
            if (widthDp !in 24f..68f || heightDp !in 24f..68f) return@walk
            val idName = runCatching {
                if (view.id == View.NO_ID) "" else view.resources.getResourceEntryName(view.id)
            }.getOrDefault("").lowercase()
            val className = view.javaClass.simpleName.lowercase()
            val description = view.contentDescription?.toString().orEmpty()
            val nameHit = idName.contains("avatar") || idName.contains("head") ||
                idName.contains("portrait") || idName.contains("profile") ||
                idName.contains("aio_user_icon") || idName.contains("user_icon") ||
                className.contains("avatar") || className.contains("headicon") ||
                description.contains("头像")
            val sizeScore = (kotlin.math.abs(widthDp - 40f) + kotlin.math.abs(heightDp - 40f)).toInt()
            if (nameHit) preferred.add(sizeScore to view)
            else {
                val xy = IntArray(2)
                view.getLocationOnScreen(xy)
                val rootXY = IntArray(2)
                root.getLocationOnScreen(rootXY)
                val x = xy[0] - rootXY[0]
                val clickableAvatar = view.isClickable || view.hasOnClickListeners() ||
                    description.contains("头像") || className.contains("avatar") || className.contains("head")
                // Only use fallback when it behaves like an avatar; never choose an arbitrary emoji image.
                if (clickableAvatar && (x < root.width * .28f || x + view.width > root.width * .72f)) {
                    fallback.add((sizeScore + 20) to view)
                }
            }
        }
        return (preferred.ifEmpty { fallback }).minByOrNull { it.first }?.second
    }

    private fun walk(root: View, action: (View) -> Unit) {
        action(root)
        if (root is ViewGroup) {
            for (index in 0 until minOf(root.childCount, 120)) {
                walk(root.getChildAt(index), action)
            }
        }
    }

    private class MarkBadgeDrawable(
        private val density: Float,
        private var avatar: RectF,
        private val displayName: String,
        private val effects: Set<String>
    ) : Drawable() {
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = TNTColors.accentWarm
            style = Paint.Style.STROKE
            strokeWidth = 2.6f * density
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(245, 69, 16)
            style = Paint.Style.FILL
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 9f * density
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x55F54510
            style = Paint.Style.STROKE
            strokeWidth = 6f * density
        }

        override fun draw(canvas: Canvas) {
            val rect = RectF(avatar)
            val pad = 3f * density
            val expanded = RectF(rect.left - pad, rect.top - pad, rect.right + pad, rect.bottom + pad)
            canvas.drawRoundRect(expanded, 13f * density, 13f * density, glowPaint)
            canvas.drawRoundRect(expanded, 13f * density, 13f * density, ringPaint)

            val label = when {
                "emoji" in effects -> "🤪 标记用户"
                "stars" in effects -> "标记用户"
                else -> "◆ 标记用户"
            }
            val textWidth = textPaint.measureText(label)
            val badgeWidth = textWidth + 12f * density
            val badgeHeight = 17f * density
            val centerX = rect.centerX()
            val left = (centerX - badgeWidth / 2f).coerceAtLeast(0f)
            val below = rect.bottom + 2f * density
            val top = if (below + badgeHeight + 2f * density <= bounds.height().toFloat()) {
                below
            } else {
                (rect.top - badgeHeight - 2f * density).coerceAtLeast(0f)
            }
            val badge = RectF(left, top, left + badgeWidth, top + badgeHeight)
            canvas.drawRoundRect(badge, 7f * density, 7f * density, fillPaint)
            canvas.drawText(label, badge.left + 6f * density, badge.top + 11.8f * density, textPaint)

            // Large stars, cracks and the pea-shooter are rendered in a screen overlay, not here.
        }

        override fun setAlpha(alpha: Int) {
            ringPaint.alpha = alpha
            fillPaint.alpha = alpha
            textPaint.alpha = alpha
            glowPaint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
            ringPaint.colorFilter = colorFilter
            fillPaint.colorFilter = colorFilter
            textPaint.colorFilter = colorFilter
            glowPaint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()
}
