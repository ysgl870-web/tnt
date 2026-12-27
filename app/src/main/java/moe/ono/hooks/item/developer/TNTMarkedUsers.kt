package moe.ono.hooks.item.developer

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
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
import android.view.ViewTreeObserver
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
    private const val KEY_TRAIL_ENABLED = "tnt.marked_users.scroll_trail_enabled"
    private const val KEY_TRAIL_TYPE = "tnt.marked_users.scroll_trail_type"
    private const val KEY_TRAIL_DENSITY = "tnt.marked_users.scroll_trail_density"
    private const val KEY_AVATAR_MOTION_ENABLED = "tnt.marked_users.avatar_motion_enabled"
    private const val KEY_AVATAR_MOTION_STYLE = "tnt.marked_users.avatar_motion_style"
    private const val KEY_AVATAR_MOTION_SPEED = "tnt.marked_users.avatar_motion_speed"
    private const val KEY_AVATAR_MOTION_SCALE = "tnt.marked_users.avatar_motion_scale"
    private const val KEY_AVATAR_MOTION_MEMBERS = "tnt.marked_users.avatar_motion_members"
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
    private val scrollObservers = WeakHashMap<View, ViewTreeObserver.OnScrollChangedListener>()
    private val lastScrollPositions = WeakHashMap<View, IntArray>()
    private var lastTrailEmitAt = 0L
    private var lastTouchTrailEmitAt = 0L
    private val touchTrailCallbacks = WeakHashMap<android.app.Activity, android.view.Window.Callback>()
    private val lastTouchPoints = WeakHashMap<android.app.Activity, FloatArray>()

    fun install(loader: ClassLoader) {
        // Registered through QQMessageViewListener below; avoid relying on a guessed
        // AIO holder class/method name that changes between QQ builds.
        android.util.Log.i("TNT-Marked", "Marker listener prepared")
    }

    override fun onViewUpdateAfter(msgItemView: View, msgRecord: Any) {
        val record = msgRecord as? MsgRecord ?: return
        msgItemView.post {
            applyToMessageRow(msgItemView, record)
            installTouchTrailCallback(ContextUtils.getCurrentActivity())
            ensureAvatarMotionOverlay()
        }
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

    /**
     * Returns a detached, downsampled snapshot for short-lived visual effects.
     * Callers own the returned bitmaps and must recycle them when finished.
     */
    fun snapshotAvatarUins(): List<String> = readMembers().keys.toList()

    fun snapshotAvatarActors(limit: Int = 12): List<Pair<String, Bitmap>> {
        return readMembers().values.asSequence()
            .filter { it.avatarPath.isNotBlank() && File(it.avatarPath).isFile }
            .take(limit.coerceIn(1, 20))
            .mapNotNull { member ->
                runCatching {
                    val options = BitmapFactory.Options().apply {
                        inSampleSize = 4
                        inPreferredConfig = Bitmap.Config.RGB_565
                    }
                    BitmapFactory.decodeFile(member.avatarPath, options)?.let { bitmap ->
                        (member.name.ifBlank { member.uin }) to bitmap
                    }
                }.getOrNull()
            }
            .toList()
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
            TNTUi.styleButton(context, this)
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
            setPadding(dp(context, 18), dp(context, 16), dp(context, 18), dp(context, 16))
            background = TNTUi.rounded(context, TNTColors.paperBright, TNTColors.paperLine, 20)
            addView(TNTUi.label(context, "TNT SIGNAL  /  MARKED USERS", 11f, TNTColors.accent, true))
            addView(TNTUi.label(context, "标记群友、管理互动特效，并自定义页面触摸光效。", 12f, TNTColors.textSecondary).apply {
                setPadding(0, dp(context, 5), 0, dp(context, 12))
            })
            addView(enabledBox)
            addView(fetch, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(context, 46)
            ).apply { topMargin = dp(context, 8) })
            addView(android.widget.Button(context).apply {
                text = "标记特效设置"
                TNTUi.styleButton(context, this)
                setOnClickListener { showEffectsSettings(context) }
            }, LinearLayout.LayoutParams(-1, dp(context, 42)))
            addView(android.widget.Button(context).apply {
                text = "宠物扮演 · 管理 QQ 界面宠物"
                TNTUi.styleButton(context, this)
                setOnClickListener { showPetManager(context) }
            }, LinearLayout.LayoutParams(-1, dp(context, 42)))
            addView(android.widget.Button(context).apply {
                text = "页面滑动拖尾 · 类型与效果设置"
                TNTUi.styleButton(context, this)
                setOnClickListener { showScrollTrailSettings(context) }
            }, LinearLayout.LayoutParams(-1, dp(context, 42)))
            addView(android.widget.Button(context).apply {
                text = "群友头像动作 · 舞蹈与动作编排"
                TNTUi.styleButton(context, this)
                setOnClickListener { showAvatarMotionSettings(context) }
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
            var longPressed = false
            val longPress = Runnable {
                longPressed = true
                openPrivateChat(activity, uin)
            }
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
                        longPressed = false
                        view.removeCallbacks(longPress)
                        view.postDelayed(longPress, 560L)
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val moved = kotlin.math.abs(event.rawX - downX) + kotlin.math.abs(event.rawY - downY)
                        if (moved > dp(activity, 9)) view.removeCallbacks(longPress)
                        lp.leftMargin = (startLeft + event.rawX - downX).toInt().coerceIn(0, (root.width - view.width).coerceAtLeast(0))
                        lp.topMargin = (startTop + event.rawY - downY).toInt().coerceIn(0, (root.height - view.height).coerceAtLeast(0))
                        view.layoutParams = lp
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        view.removeCallbacks(longPress)
                        val moved = kotlin.math.abs(event.rawX - downX) + kotlin.math.abs(event.rawY - downY)
                        if (!longPressed && moved < dp(activity, 8)) view.performClick()
                        positions.put(uin, JSONObject().put("x", lp.leftMargin).put("y", lp.topMargin))
                        ConfigManager.getDefaultConfig().edit().putString(KEY_PET_POSITIONS, positions.toString()).apply()
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> { view.removeCallbacks(longPress); true }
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


    private fun openPrivateChat(context: Context, uin: String) {
        val activity = ContextUtils.getCurrentActivity() ?: return
        if (!uin.matches(Regex("[1-9][0-9]{4,11}")) || activity.isFinishing || activity.isDestroyed) return
        // Open QQ's own conversation Activity, not the profile card or an external URL.
        val intent = Intent().setClassName("com.tencent.mobileqq", "com.tencent.mobileqq.activity.ChatActivity")
            .putExtra("uin", uin).putExtra("uintype", 0)
        runCatching { activity.startActivity(intent) }.onFailure {
            runCatching {
                activity.startActivity(Intent().setClassName("com.tencent.mobileqq", "com.tencent.mobileqq.activity.SplashActivity")
                    .putExtra("uin", uin).putExtra("uintype", 0))
            }.onFailure { error ->
                Toast.makeText(activity, "打开聊天失败：" + (error.message ?: "QQ 未响应"), Toast.LENGTH_LONG).show()
            }
        }
    }

    private val trailOptions = linkedMapOf(
        "stardust" to "星尘流光", "aurora" to "极光丝带", "sakura" to "樱花飘落",
        "flame" to "炽焰粒子", "bubble" to "梦幻泡泡", "lightning" to "电弧闪烁",
        "heart" to "爱心轨迹", "snow" to "冰晶雪花", "pixel" to "像素方块",
        "comet" to "彗星尾迹", "rainbow" to "彩虹光带", "leaf" to "绿叶旋舞",
        "butterfly" to "蝴蝶飞舞", "petal" to "花瓣飘带",
        "ribbon" to "霓虹丝带", "firefly" to "萤火流星",
        "confetti" to "彩纸庆典", "neon" to "霓虹光轨"
    )

    fun showScrollTrailSettings(context: Context) {
        val cfg = ConfigManager.getDefaultConfig()
        val enabled = CheckBox(context).apply {
            text = "开启页面滑动拖尾"
            setTextColor(TNTColors.ink)
            isChecked = cfg.getBooleanOrFalse(KEY_TRAIL_ENABLED)
        }
        val keys = trailOptions.keys.toList()
        val current = cfg.getStringOrDefault(KEY_TRAIL_TYPE, "stardust").takeIf { it in trailOptions } ?: "stardust"
        val density = cfg.getIntOrDefault(KEY_TRAIL_DENSITY, 2).coerceIn(1, 4)
        val densityLabel = TextView(context).apply {
            text = "粒子密度：" + density + " / 4"
            textSize = 13f
            setTextColor(TNTColors.textSecondary)
        }
        val seek = android.widget.SeekBar(context).apply { max = 3; progress = density - 1 }
        seek.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                densityLabel.text = "粒子密度：" + (progress + 1) + " / 4"
            }
            override fun onStartTrackingTouch(bar: android.widget.SeekBar?) = Unit
            override fun onStopTrackingTouch(bar: android.widget.SeekBar?) = Unit
        })
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 18), dp(context, 8), dp(context, 18), dp(context, 8))
            addView(enabled)
            addView(densityLabel)
            addView(seek, LinearLayout.LayoutParams(-1, dp(context, 42)))
            addView(TNTUi.label(context, "滑动 QQ 页面时生成动态粒子尾迹；模块设置与 TNT 悬浮探测面板共用配置。",
                11f, TNTColors.textMuted))
        }
        AlertDialog.Builder(context).setTitle("页面滑动拖尾 · " + (trailOptions[current] ?: "星尘流光"))
            .setSingleChoiceItems(trailOptions.values.toTypedArray(), keys.indexOf(current)) { dialog, which ->
                cfg.edit().putString(KEY_TRAIL_TYPE, keys[which]).apply()
                dialog.dismiss()
                showScrollTrailSettings(context)
            }
            .setView(content)
            .setPositiveButton("保存") { _, _ ->
                cfg.edit().putBoolean(KEY_TRAIL_ENABLED, enabled.isChecked)
                    .putInt(KEY_TRAIL_DENSITY, seek.progress + 1).apply()
                Toast.makeText(context, if (enabled.isChecked) "拖尾已启用" else "拖尾已关闭", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("预览") { _, _ ->
                val activity = ContextUtils.getCurrentActivity()
                if (activity != null) ScrollTrailRuntime.preview(activity, current)
            }
            .setNegativeButton("关闭", null).showTNTStarfield(context)
    }

    private fun installTouchTrailCallback(activity: android.app.Activity?) {
        if (activity == null || activity.isFinishing || activity.isDestroyed) return
        val window = activity.window ?: return
        synchronized(touchTrailCallbacks) {
            val installed = touchTrailCallbacks[activity]
            if (installed != null && window.callback === installed) return
            val original = window.callback ?: return
            val activityRef = java.lang.ref.WeakReference(activity)
            val proxy = java.lang.reflect.Proxy.newProxyInstance(
                android.view.Window.Callback::class.java.classLoader,
                arrayOf(android.view.Window.Callback::class.java)
            ) { _, method, args ->
                if (method.name == "dispatchTouchEvent") {
                    val event = args?.firstOrNull() as? MotionEvent
                    val target = activityRef.get()
                    if (event != null && target != null) recordTouchTrail(target, event)
                }
                try {
                    method.invoke(original, *(args ?: emptyArray()))
                } catch (error: java.lang.reflect.InvocationTargetException) {
                    throw error.targetException
                }
            } as android.view.Window.Callback
            runCatching {
                window.callback = proxy
                touchTrailCallbacks[activity] = proxy
            }.onFailure {
                android.util.Log.w("TNT-Marked", "Unable to attach touch trail callback", it)
            }
        }
    }

    private fun recordTouchTrail(activity: android.app.Activity, event: MotionEvent) {
        if (!ConfigManager.getDefaultConfig().getBooleanOrFalse(KEY_TRAIL_ENABLED)) return
        if (event.actionMasked != MotionEvent.ACTION_DOWN &&
            event.actionMasked != MotionEvent.ACTION_MOVE &&
            event.actionMasked != MotionEvent.ACTION_UP) return
        val now = SystemClock.uptimeMillis()
        synchronized(this) {
            if (now - lastTouchTrailEmitAt < 16L) return
            lastTouchTrailEmitAt = now
        }
        val x = event.rawX
        val y = event.rawY
        val previous = lastTouchPoints[activity]
        val type = ConfigManager.getDefaultConfig().getStringOrDefault(KEY_TRAIL_TYPE, "stardust")
        val density = ConfigManager.getDefaultConfig().getIntOrDefault(KEY_TRAIL_DENSITY, 2).coerceIn(1, 4)
        if (previous == null || event.actionMasked == MotionEvent.ACTION_DOWN) {
            ScrollTrailRuntime.emit(activity, x, y, x, y, type, density)
        } else {
            val dx = x - previous[0]
            val dy = y - previous[1]
            if (kotlin.math.abs(dx) + kotlin.math.abs(dy) > dp(activity, 1)) {
                ScrollTrailRuntime.emit(activity, previous[0], previous[1], x, y, type, density)
            }
        }
        if (event.actionMasked == MotionEvent.ACTION_UP) lastTouchPoints.remove(activity)
        else lastTouchPoints[activity] = floatArrayOf(x, y)
    }

    private fun installScrollTrailObserver(row: View) {
        if (scrollObservers.containsKey(row)) return
        val observer = row.viewTreeObserver
        if (!observer.isAlive) return
        val initial = IntArray(2)
        row.getLocationOnScreen(initial)
        lastScrollPositions[row] = initial.copyOf()
        val listener = ViewTreeObserver.OnScrollChangedListener {
            if (!row.isAttachedToWindow || !ConfigManager.getDefaultConfig().getBooleanOrFalse(KEY_TRAIL_ENABLED)) return@OnScrollChangedListener
            val current = IntArray(2)
            row.getLocationOnScreen(current)
            val previous = lastScrollPositions[row]
            lastScrollPositions[row] = current.copyOf()
            if (previous == null) return@OnScrollChangedListener
            val dx = current[0] - previous[0]
            val dy = current[1] - previous[1]
            if (kotlin.math.abs(dx) + kotlin.math.abs(dy) < dp(row.context, 4) ||
                kotlin.math.abs(dx) > dp(row.context, 180) || kotlin.math.abs(dy) > dp(row.context, 240)) return@OnScrollChangedListener
            val now = SystemClock.uptimeMillis()
            synchronized(this) {
                if (now - lastTrailEmitAt < 30L) return@OnScrollChangedListener
                lastTrailEmitAt = now
            }
            val activity = ContextUtils.getCurrentActivity() ?: return@OnScrollChangedListener
            if (activity.isFinishing || activity.isDestroyed) return@OnScrollChangedListener
            ScrollTrailRuntime.emit(activity, previous[0] + row.width / 2f, previous[1] + row.height / 2f,
                current[0] + row.width / 2f, current[1] + row.height / 2f,
                ConfigManager.getDefaultConfig().getStringOrDefault(KEY_TRAIL_TYPE, "stardust"),
                ConfigManager.getDefaultConfig().getIntOrDefault(KEY_TRAIL_DENSITY, 2).coerceIn(1, 4))
        }
        runCatching { observer.addOnScrollChangedListener(listener) }
        scrollObservers[row] = listener
        row.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) {
                runCatching { if (observer.isAlive) observer.removeOnScrollChangedListener(listener) }
                scrollObservers.remove(row)
                lastScrollPositions.remove(row)
                row.removeOnAttachStateChangeListener(this)
            }
        })
    }

    private object ScrollTrailRuntime {
        private const val TAG = "tnt_scroll_trail_overlay"
        fun preview(activity: android.app.Activity, type: String) {
            val root = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
            val overlay = root.findViewWithTag<ScrollTrailOverlay>(TAG) ?: ScrollTrailOverlay(activity).also {
                it.tag = TAG
                root.addView(it, FrameLayout.LayoutParams(-1, -1))
            }
            overlay.addTrail(root.width * .22f, root.height * .70f, root.width * .78f, root.height * .30f, type, 3)
        }
        fun emit(activity: android.app.Activity, x1: Float, y1: Float, x2: Float, y2: Float, type: String, amount: Int) {
            val root = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
            val xy = IntArray(2)
            root.getLocationOnScreen(xy)
            val overlay = root.findViewWithTag<ScrollTrailOverlay>(TAG) ?: ScrollTrailOverlay(activity).also {
                it.tag = TAG
                root.addView(it, FrameLayout.LayoutParams(-1, -1))
            }
            overlay.addTrail(x1 - xy[0], y1 - xy[1], x2 - xy[0], y2 - xy[1], type, amount)
        }
    }

    private class ScrollTrailOverlay(context: Context) : View(context) {
        private data class Particle(val x: Float, val y: Float, val vx: Float, val vy: Float,
                                    val size: Float, val born: Long, val color: Int, val shape: Int)
        private data class TrailLine(val x1: Float, val y1: Float, val x2: Float, val y2: Float,
                                     val born: Long, val color: Int, val width: Float)
        private val particles = ArrayList<Particle>(180)
        private val ribbons = ArrayList<TrailLine>(48)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val density = resources.displayMetrics.density.coerceAtLeast(1f)
        init { isClickable = false; isFocusable = false; setBackgroundColor(Color.TRANSPARENT) }
        fun addTrail(x1: Float, y1: Float, x2: Float, y2: Float, type: String, amount: Int) {
            val colors = when (type) {
                "butterfly" -> intArrayOf(0xFF62C8FF.toInt(), 0xFFB68CFF.toInt(), 0xFFFF91C8.toInt())
                "petal" -> intArrayOf(0xFFFFA5C7.toInt(), 0xFFFFD2E4.toInt(), 0xFFFFF0F5.toInt())
                "ribbon" -> intArrayOf(0xFF6CE8D4.toInt(), 0xFF8D9FFF.toInt(), 0xFFD18BFF.toInt())
                "firefly" -> intArrayOf(0xFFB8FF85.toInt(), 0xFFFFF3A1.toInt(), Color.WHITE)
                "confetti" -> intArrayOf(0xFFFF6F91.toInt(), 0xFFFFC45C.toInt(), 0xFF6DD7FF.toInt(), 0xFFB18CFF.toInt())
                "neon" -> intArrayOf(0xFF56F0FF.toInt(), 0xFFB86BFF.toInt(), 0xFFFF71C8.toInt())
                "aurora" -> intArrayOf(0xFF63E7C5.toInt(), 0xFF6CA9FF.toInt(), 0xFFC18BFF.toInt())
                "sakura" -> intArrayOf(0xFFFFA9C9.toInt(), 0xFFFFD2E2.toInt(), Color.WHITE)
                "flame" -> intArrayOf(0xFFFF653D.toInt(), 0xFFFFB347.toInt(), 0xFFFFE17A.toInt())
                "bubble" -> intArrayOf(0xFF8DE8FF.toInt(), 0xFFBCA7FF.toInt(), Color.WHITE)
                "lightning" -> intArrayOf(0xFF9FEAFF.toInt(), 0xFF6B8CFF.toInt(), Color.WHITE)
                "heart" -> intArrayOf(0xFFFF6FAE.toInt(), 0xFFFFA6C8.toInt(), 0xFFFFD5E4.toInt())
                "snow" -> intArrayOf(0xFFBDEBFF.toInt(), Color.WHITE, 0xFF80CFFF.toInt())
                "pixel" -> intArrayOf(0xFF70E0FF.toInt(), 0xFF9C8CFF.toInt(), 0xFFFFC56B.toInt())
                "comet" -> intArrayOf(0xFFFFD66B.toInt(), Color.WHITE, 0xFF9DEBFF.toInt())
                "rainbow" -> intArrayOf(0xFFFF6B6B.toInt(), 0xFFFFC56B.toInt(), 0xFF8BEA9B.toInt(), 0xFF73CFFF.toInt(), 0xFFB68CFF.toInt())
                "leaf" -> intArrayOf(0xFF8BCF78.toInt(), 0xFFB6E59A.toInt(), 0xFFFFE29A.toInt())
                else -> intArrayOf(0xFFFFD76A.toInt(), Color.WHITE, 0xFF9BD8FF.toInt())
            }
            val count = (amount * 3).coerceIn(3, 12)
            val now = SystemClock.uptimeMillis()
            val ribbonWidth = when (type) { "ribbon", "neon" -> 7f; "aurora", "rainbow" -> 5f; else -> 2.2f }
            ribbons.add(TrailLine(x1, y1, x2, y2, now, colors[0], ribbonWidth * density))
            while (ribbons.size > 48) ribbons.removeAt(0)
            repeat(count) { i ->
                val t = (i + 1f) / (count + 1f)
                val angle = i * 2.3999632f
                val speed = (0.4f + (i % 4) * .2f) * density
                particles.add(Particle(x1 + (x2 - x1) * t, y1 + (y2 - y1) * t,
                    kotlin.math.cos(angle) * speed, kotlin.math.sin(angle) * speed - .3f * density,
                    (2f + i % 4) * density, now, colors[i % colors.size],
                    when (type) { "butterfly" -> 6; "petal" -> 7; "firefly" -> 8; "confetti" -> 2; else -> i % 6 }))
            }
            while (particles.size > 180) particles.removeAt(0)
            invalidate()
            postInvalidateOnAnimation()
        }
        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val now = SystemClock.uptimeMillis()
            val ribbonIterator = ribbons.iterator()
            while (ribbonIterator.hasNext()) {
                val line = ribbonIterator.next()
                val age = now - line.born
                if (age > 620L) { ribbonIterator.remove(); continue }
                val fade = (1f - age / 620f).coerceIn(0f, 1f)
                val bend = kotlin.math.sin(age / 90f) * dp(context, 13).toFloat()
                val path = Path().apply {
                    moveTo(line.x1, line.y1)
                    quadTo((line.x1 + line.x2) * .5f + bend, (line.y1 + line.y2) * .5f - bend, line.x2, line.y2)
                }
                paint.style = Paint.Style.STROKE
                paint.strokeCap = Paint.Cap.ROUND
                paint.strokeJoin = Paint.Join.ROUND
                paint.strokeWidth = line.width
                paint.color = line.color
                paint.alpha = (165 * fade).toInt()
                canvas.drawPath(path, paint)
                paint.strokeWidth = maxOf(1f, line.width * .28f)
                paint.color = Color.WHITE
                paint.alpha = (150 * fade).toInt()
                canvas.drawPath(path, paint)
            }
            val it = particles.iterator()
            while (it.hasNext()) {
                val p = it.next()
                val age = now - p.born
                if (age > 1050L) { it.remove(); continue }
                val t = age / 1050f
                val x = p.x + p.vx * age / 16f
                val y = p.y + p.vy * age / 16f + t * t * 10f * density
                paint.color = p.color
                paint.alpha = ((1f - t) * 235).toInt().coerceIn(0, 255)
                paint.style = if (p.shape % 3 == 0) Paint.Style.STROKE else Paint.Style.FILL
                paint.strokeWidth = 1.3f * density
                val z = p.size * (1f - .25f * t)
                when (p.shape) {
                    0 -> canvas.drawCircle(x, y, z, paint)
                    1 -> canvas.drawOval(x-z, y-z*.6f, x+z, y+z*.6f, paint)
                    2 -> canvas.drawRect(x-z, y-z, x+z, y+z, paint)
                    3 -> { canvas.drawCircle(x-z*.35f,y-z*.2f,z*.65f,paint); canvas.drawCircle(x+z*.35f,y-z*.2f,z*.65f,paint); canvas.drawCircle(x,y+z*.35f,z*.75f,paint) }
                    4 -> { canvas.drawLine(x-z,y,x+z,y,paint); canvas.drawLine(x,y-z,x,y+z,paint) }
                    6 -> {
                        canvas.save()
                        canvas.rotate((age / 7f) % 360f, x, y)
                        canvas.drawOval(x-z*1.5f,y-z,x-z*.1f,y+z*.25f,paint)
                        canvas.drawOval(x+z*.1f,y-z,x+z*1.5f,y+z*.25f,paint)
                        paint.style = Paint.Style.STROKE
                        canvas.drawLine(x,y-z*.4f,x,y+z,paint)
                        canvas.restore()
                    }
                    7 -> {
                        canvas.save()
                        canvas.rotate((age / 9f) % 360f, x, y)
                        canvas.drawOval(x-z*.55f,y-z*1.5f,x+z*.55f,y+z*1.5f,paint)
                        canvas.restore()
                    }
                    8 -> { paint.style = Paint.Style.STROKE; canvas.drawCircle(x,y,z*1.6f,paint); canvas.drawCircle(x,y,z*.55f,paint) }
                    else -> canvas.drawCircle(x,y,z*.55f,paint)
                }
            }
            if (particles.isNotEmpty() || ribbons.isNotEmpty()) postInvalidateOnAnimation()
        }
    }


    private val avatarMotionStyles = linkedMapOf(
        "dance" to "自由舞步", "basketball" to "篮球运球", "wave" to "挥手互动", "run" to "奔跑动作",
        "jump" to "弹跳律动", "groove" to "律动摇摆"
    )

    private fun selectedMotionMembers(): List<MarkedMember> {
        val members = readMembers().values.filter { File(it.avatarPath).isFile }
        val saved = ConfigManager.getDefaultConfig().getStringOrDefault(KEY_AVATAR_MOTION_MEMBERS, "*")
        if (saved == "*") return members.take(20)
        val raw = runCatching { JSONArray(saved) }.getOrDefault(JSONArray())
        val selected = (0 until raw.length()).mapNotNull { raw.optString(it).takeIf(String::isNotBlank) }.toSet()
        return members.filter { it.uin in selected }.take(20)
    }

    fun showAvatarMotionSettings(context: Context) {
        val cfg = ConfigManager.getDefaultConfig()
        val ready = readMembers().values.filter { File(it.avatarPath).isFile }
        val styleKeys = avatarMotionStyles.keys.toList()
        var currentStyle = cfg.getStringOrDefault(KEY_AVATAR_MOTION_STYLE, "dance")
            .takeIf { it in avatarMotionStyles } ?: "dance"
        val initialSpeed = cfg.getIntOrDefault(KEY_AVATAR_MOTION_SPEED, 5).coerceIn(1, 10)
        val initialScale = cfg.getIntOrDefault(KEY_AVATAR_MOTION_SCALE, 4).coerceIn(2, 7)

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 16), dp(context, 12), dp(context, 16), dp(context, 12))
            background = TNTUi.rounded(context, TNTColors.paperBright, TNTColors.paperLine, 20)
        }
        fun section(title: String, subtitle: String? = null): LinearLayout {
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(context, 14), dp(context, 12), dp(context, 14), dp(context, 12))
                background = TNTUi.rounded(context, TNTColors.cardBackground, TNTColors.cardStroke, 16)
            }
            card.addView(TNTUi.label(context, title, 14f, TNTColors.ink, true))
            if (!subtitle.isNullOrBlank()) {
                card.addView(TNTUi.label(context, subtitle, 11f, TNTColors.textMuted).apply {
                    setPadding(0, dp(context, 4), 0, 0)
                })
            }
            panel.addView(card, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(context, 10)
            })
            return card
        }
        fun actionButton(label: String, action: () -> Unit): android.widget.Button =
            android.widget.Button(context).apply {
                text = label
                isAllCaps = false
                textSize = 13f
                setTextColor(TNTColors.accentWarm)
                background = TNTUi.rounded(context, TNTColors.paperRaised, TNTColors.paperLine, 13)
                setPadding(dp(context, 10), 0, dp(context, 10), 0)
                minHeight = dp(context, 42)
                setOnClickListener { action() }
            }

        panel.addView(TNTUi.label(context, "TNT SIGNAL  /  AVATAR MOTION", 11f, TNTColors.accent, true))
        panel.addView(TNTUi.label(context, "把群友头像编排成一个连续运动的角色。参数会在保存后立即作用于当前动画。", 12f, TNTColors.textSecondary).apply {
            setPadding(0, dp(context, 5), 0, dp(context, 12))
        })

        val enabled = CheckBox(context).apply {
            text = "开启群友头像动作"
            textSize = 14f
            setTextColor(TNTColors.ink)
            buttonTintList = android.content.res.ColorStateList.valueOf(TNTColors.accent)
            isChecked = cfg.getBooleanOrFalse(KEY_AVATAR_MOTION_ENABLED)
        }
        val status = TNTUi.label(
            context,
            "已缓存头像：${ready.size} 人  ·  当前参与：${selectedMotionMembers().size} 人",
            12f, TNTColors.textSecondary
        )
        val actorCard = section("动作演员", "仅使用本地缓存头像，不会上传头像。")
        actorCard.addView(enabled)
        actorCard.addView(status)
        actorCard.addView(actionButton("选择参与动作的群友头像") {
            if (ready.isEmpty()) {
                Toast.makeText(context, "还没有缓存头像，请先在群聊中让已标记群友发言", Toast.LENGTH_LONG).show()
                return@actionButton
            }
            val savedRaw = cfg.getStringOrDefault(KEY_AVATAR_MOTION_MEMBERS, "*")
            val saved = if (savedRaw == "*") ready.map { it.uin }.toSet() else runCatching {
                val arr = JSONArray(savedRaw)
                (0 until arr.length()).mapNotNull { arr.optString(it).takeIf(String::isNotBlank) }.toSet()
            }.getOrDefault(emptySet())
            val checks = BooleanArray(ready.size) { ready[it].uin in saved }
            AlertDialog.Builder(context).setTitle("动作演员 · 选择头像")
                .setMultiChoiceItems(ready.map { it.label() }.toTypedArray(), checks) { _, which, checked -> checks[which] = checked }
                .setPositiveButton("保存选择") { _, _ ->
                    val array = JSONArray()
                    ready.filterIndexed { index, _ -> checks[index] }.take(20).forEach { array.put(it.uin) }
                    cfg.edit().putString(KEY_AVATAR_MOTION_MEMBERS, array.toString()).apply()
                    status.text = "已缓存头像：${ready.size} 人  ·  当前参与：${checks.count { it }.coerceAtMost(20)} 人"
                    Toast.makeText(context, "已保存头像演员名单", Toast.LENGTH_SHORT).show()
                }
                .setNeutralButton("全选") { _, _ ->
                    val array = JSONArray()
                    ready.take(20).forEach { array.put(it.uin) }
                    cfg.edit().putString(KEY_AVATAR_MOTION_MEMBERS, array.toString()).apply()
                    status.text = "已缓存头像：${ready.size} 人  ·  当前参与：${ready.size.coerceAtMost(20)} 人"
                }
                .setNegativeButton("取消", null).showTNTStarfield(context)
        })

        val motionCard = section("动作编排", "不同模式采用不同的肢体轨迹，不再共用同一套舞蹈姿势。")
        val styleButton = actionButton("动作模式 · ${avatarMotionStyles[currentStyle]}") {}
        styleButton.setOnClickListener {
            AlertDialog.Builder(context).setTitle("选择动作编排")
                .setSingleChoiceItems(avatarMotionStyles.values.toTypedArray(), styleKeys.indexOf(currentStyle)) { dialog, which ->
                    currentStyle = styleKeys[which]
                    styleButton.text = "动作模式 · ${avatarMotionStyles[currentStyle]}"
                    dialog.dismiss()
                }.setNegativeButton("取消", null).showTNTStarfield(context)
        }
        motionCard.addView(styleButton)

        val speedLabel = TNTUi.label(context, "动作速度：${initialSpeed} / 10", 12f, TNTColors.textSecondary)
        val speedSeek = android.widget.SeekBar(context).apply {
            max = 9
            progress = initialSpeed - 1
            progressTintList = android.content.res.ColorStateList.valueOf(TNTColors.accent)
            thumbTintList = android.content.res.ColorStateList.valueOf(TNTColors.accent)
        }
        speedSeek.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                speedLabel.text = "动作速度：${progress + 1} / 10"
            }
            override fun onStartTrackingTouch(bar: android.widget.SeekBar?) = Unit
            override fun onStopTrackingTouch(bar: android.widget.SeekBar?) = Unit
        })
        motionCard.addView(speedLabel)
        motionCard.addView(speedSeek, LinearLayout.LayoutParams(-1, dp(context, 38)))

        val scaleLabel = TNTUi.label(context, "头像大小：${initialScale} / 7", 12f, TNTColors.textSecondary)
        val scaleSeek = android.widget.SeekBar(context).apply {
            max = 5
            progress = initialScale - 2
            progressTintList = android.content.res.ColorStateList.valueOf(TNTColors.accent)
            thumbTintList = android.content.res.ColorStateList.valueOf(TNTColors.accent)
        }
        scaleSeek.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                scaleLabel.text = "头像大小：${progress + 2} / 7"
            }
            override fun onStartTrackingTouch(bar: android.widget.SeekBar?) = Unit
            override fun onStopTrackingTouch(bar: android.widget.SeekBar?) = Unit
        })
        motionCard.addView(scaleLabel)
        motionCard.addView(scaleSeek, LinearLayout.LayoutParams(-1, dp(context, 38)))

        panel.addView(TNTUi.label(context,
            "提示：头像演员来自已标记用户的本地缓存。先在群聊中让对应成员发言，再回到这里选择头像。预览持续 5 秒；开启后会持续循环。",
            11f, TNTColors.textMuted).apply { setPadding(dp(context, 2), dp(context, 2), dp(context, 2), dp(context, 4)) })

        AlertDialog.Builder(context).setTitle("TNT · 群友头像动作")
            .setView(ScrollView(context).apply { isFillViewport = true; addView(panel) })
            .setPositiveButton("保存并应用") { _, _ ->
                cfg.edit()
                    .putBoolean(KEY_AVATAR_MOTION_ENABLED, enabled.isChecked)
                    .putString(KEY_AVATAR_MOTION_STYLE, currentStyle)
                    .putInt(KEY_AVATAR_MOTION_SPEED, speedSeek.progress + 1)
                    .putInt(KEY_AVATAR_MOTION_SCALE, scaleSeek.progress + 2)
                    .apply()
                if (enabled.isChecked) showAvatarMotionOverlay(context)
                else removeAvatarMotionOverlay()
                Toast.makeText(context, if (enabled.isChecked) "头像动作已开启" else "头像动作已关闭", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("立即预览") { _, _ ->
                cfg.edit()
                    .putString(KEY_AVATAR_MOTION_STYLE, currentStyle)
                    .putInt(KEY_AVATAR_MOTION_SPEED, speedSeek.progress + 1)
                    .putInt(KEY_AVATAR_MOTION_SCALE, scaleSeek.progress + 2)
                    .apply()
                showAvatarMotionOverlay(context, true)
            }
            .setNegativeButton("关闭", null)
            .showTNTStarfield(context)
    }

    private fun ensureAvatarMotionOverlay() {
        if (!ConfigManager.getDefaultConfig().getBooleanOrFalse(KEY_AVATAR_MOTION_ENABLED)) return
        val activity = ContextUtils.getCurrentActivity() ?: return
        showAvatarMotionOverlay(activity)
    }

    private fun showAvatarMotionOverlay(context: Context, forcePreview: Boolean = false, styleOverride: String? = null) {
        val activity = (context as? android.app.Activity) ?: ContextUtils.getCurrentActivity() ?: return
        if (activity.isFinishing || activity.isDestroyed) return
        val root = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
        val members = selectedMotionMembers()
        if (members.isEmpty()) {
            Toast.makeText(activity, "没有可用头像，请先缓存群友头像并选择动作成员", Toast.LENGTH_LONG).show()
            return
        }
        val tag = "tnt_avatar_motion_overlay"
        val existing = root.findViewWithTag<AvatarMotionOverlay>(tag)
        if (existing != null) {
            existing.updateMembers(members)
            existing.updateMotion(
                styleOverride ?: ConfigManager.getDefaultConfig().getStringOrDefault(KEY_AVATAR_MOTION_STYLE, "dance"),
                ConfigManager.getDefaultConfig().getIntOrDefault(KEY_AVATAR_MOTION_SPEED, 5).coerceIn(1, 10),
                ConfigManager.getDefaultConfig().getIntOrDefault(KEY_AVATAR_MOTION_SCALE, 4).coerceIn(2, 7),
                forcePreview
            )
            return
        }
        val overlay = AvatarMotionOverlay(activity, members).apply {
            this.tag = "tnt_avatar_motion_overlay"
            isClickable = false
            isFocusable = false
            updateMotion(
                styleOverride ?: ConfigManager.getDefaultConfig().getStringOrDefault(KEY_AVATAR_MOTION_STYLE, "dance"),
                ConfigManager.getDefaultConfig().getIntOrDefault(KEY_AVATAR_MOTION_SPEED, 5).coerceIn(1, 10),
                ConfigManager.getDefaultConfig().getIntOrDefault(KEY_AVATAR_MOTION_SCALE, 4).coerceIn(2, 7),
                forcePreview
            )
        }
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
    }

    /** Trigger the QFun-style basketball choreography without changing the saved style. */
    fun triggerBasketballMotion(context: Context) {
        showAvatarMotionOverlay(context, forcePreview = true, styleOverride = "basketball")
    }
    private fun removeAvatarMotionOverlay() {
        val activity = ContextUtils.getCurrentActivity() ?: return
        val root = activity.findViewById<FrameLayout>(android.R.id.content) ?: return
        root.findViewWithTag<View>("tnt_avatar_motion_overlay")?.let { root.removeView(it) }
    }

    private class AvatarMotionOverlay(context: Context, members: List<MarkedMember>) : View(context) {
        private data class Joint(val x: Float, val y: Float)
        private val density = resources.displayMetrics.density.coerceAtLeast(1f)
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val avatarRect = RectF()
        private val avatarClip = Path()
        private val avatars = ArrayList<Bitmap>()
        private var avatarPaths: List<String> = emptyList()
        private var style = "dance"
        private var speed = 5
        private var sizeLevel = 4
        private var started = SystemClock.uptimeMillis()
        private var previewUntil = 0L

        init {
            isClickable = false
            isFocusable = false
            updateMembers(members)
        }

        fun updateMembers(members: List<MarkedMember>) {
            val paths = members.take(20).map { it.avatarPath }
            if (paths == avatarPaths) return
            avatarPaths = paths
            avatars.forEach { if (!it.isRecycled) it.recycle() }
            avatars.clear()
            members.take(20).forEach { member ->
                val bitmap = runCatching {
                    val options = BitmapFactory.Options().apply { inSampleSize = 2 }
                    BitmapFactory.decodeFile(member.avatarPath, options)
                }.getOrNull()
                if (bitmap != null) avatars.add(bitmap)
            }
            invalidate()
        }

        fun updateMotion(style: String, speed: Int, scale: Int, preview: Boolean) {
            this.style = style.takeIf { it in avatarMotionStyles } ?: "dance"
            this.speed = speed.coerceIn(1, 10)
            this.sizeLevel = scale.coerceIn(2, 7)
            if (preview) previewUntil = SystemClock.uptimeMillis() + 5_000L
            invalidate()
        }

        /**
         * 12-beat looping dance phrase keyed from the supplied video.
         * Each pose contains 16 avatar-joint positions (x/y in normalized dancer space).
         * Catmull-Rom interpolation keeps velocity continuous between beats.
         */
        private fun dancePose(time: Float): FloatArray {
            val poses = arrayOf(
                floatArrayOf(
                    0f,.05f, 0f,.17f, 0f,.29f, -.15f,.30f, .15f,.30f,
                    -.22f,.43f, .22f,.43f, -.28f,.57f, .28f,.57f,
                    0f,.43f, 0f,.54f, 0f,.64f, -.10f,.78f, .10f,.78f,
                    -.17f,1f, .17f,1f
                ),
                floatArrayOf(
                    0f,.04f, 0f,.17f, 0f,.29f, -.15f,.30f, .15f,.30f,
                    -.28f,.30f, .28f,.30f, -.48f,.34f, .48f,.34f,
                    0f,.43f, 0f,.54f, 0f,.64f, -.12f,.78f, .12f,.78f,
                    -.18f,1f, .18f,1f
                ),
                floatArrayOf(
                    .02f,.04f, .02f,.17f, .04f,.29f, -.11f,.30f, .19f,.30f,
                    -.22f,.43f, .34f,.22f, -.28f,.58f, .48f,.06f,
                    .04f,.43f, .02f,.54f, -.02f,.64f, -.20f,.77f, .13f,.79f,
                    -.32f,.98f, .23f,1f
                ),
                floatArrayOf(
                    -.02f,.04f, -.02f,.17f, -.04f,.29f, -.19f,.30f, .11f,.30f,
                    -.34f,.22f, .22f,.43f, -.48f,.06f, .28f,.58f,
                    -.04f,.43f, -.02f,.54f, .02f,.64f, -.13f,.79f, .20f,.77f,
                    -.23f,1f, .32f,.98f
                ),
                floatArrayOf(
                    0f,.04f, 0f,.17f, 0f,.29f, -.15f,.30f, .15f,.30f,
                    -.36f,.20f, .36f,.20f, -.47f,.04f, .47f,.04f,
                    0f,.43f, 0f,.54f, 0f,.64f, -.18f,.76f, .18f,.76f,
                    -.27f,.97f, .27f,.97f
                ),
                floatArrayOf(
                    .04f,.05f, .03f,.18f, .08f,.30f, -.07f,.31f, .23f,.29f,
                    -.23f,.43f, .39f,.42f, -.36f,.59f, .49f,.53f,
                    .08f,.44f, .06f,.55f, .04f,.65f, -.08f,.78f, .21f,.76f,
                    -.08f,.99f, .35f,.94f
                ),
                floatArrayOf(
                    -.04f,.05f, -.03f,.18f, -.08f,.30f, -.23f,.29f, .07f,.31f,
                    -.39f,.42f, .23f,.43f, -.49f,.53f, .36f,.59f,
                    -.08f,.44f, -.06f,.55f, -.04f,.65f, -.21f,.76f, .08f,.78f,
                    -.35f,.94f, .08f,.99f
                ),
                floatArrayOf(
                    0f,.04f, 0f,.17f, 0f,.29f, -.15f,.30f, .15f,.30f,
                    -.30f,.30f, .30f,.30f, -.43f,.48f, .43f,.48f,
                    0f,.43f, 0f,.54f, 0f,.64f, -.12f,.79f, .12f,.79f,
                    -.20f,1f, .20f,1f
                ),
                floatArrayOf(
                    0f,.07f, 0f,.19f, 0f,.31f, -.15f,.32f, .15f,.32f,
                    -.20f,.44f, .20f,.44f, -.32f,.58f, .32f,.58f,
                    0f,.45f, 0f,.56f, 0f,.66f, -.22f,.76f, .22f,.76f,
                    -.34f,.94f, .34f,.94f
                ),
                floatArrayOf(
                    -.03f,.04f, -.02f,.17f, -.05f,.29f, -.20f,.30f, .10f,.30f,
                    -.34f,.20f, .22f,.42f, -.48f,.05f, .30f,.58f,
                    -.05f,.43f, -.03f,.54f, -.02f,.64f, -.12f,.79f, .19f,.77f,
                    -.22f,1f, .32f,.97f
                ),
                floatArrayOf(
                    .03f,.04f, .02f,.17f, .05f,.29f, -.10f,.30f, .20f,.30f,
                    -.22f,.42f, .34f,.20f, -.30f,.58f, .48f,.05f,
                    .05f,.43f, .03f,.54f, .02f,.64f, -.19f,.77f, .12f,.79f,
                    -.32f,.97f, .22f,1f
                ),
                floatArrayOf(
                    0f,.05f, 0f,.17f, 0f,.29f, -.15f,.30f, .15f,.30f,
                    -.28f,.30f, .28f,.30f, -.42f,.36f, .42f,.36f,
                    0f,.43f, 0f,.54f, 0f,.64f, -.10f,.78f, .10f,.78f,
                    -.17f,1f, .17f,1f
                )
            )
            val duration = poses.size.toFloat()
            val cycle = ((time / 0.72f) % duration + duration) % duration
            val index = cycle.toInt()
            val t = cycle - index
            val p0 = poses[(index - 1 + poses.size) % poses.size]
            val p1 = poses[index]
            val p2 = poses[(index + 1) % poses.size]
            val p3 = poses[(index + 2) % poses.size]
            return FloatArray(p1.size) { i ->
                val a = p0[i]; val b = p1[i]; val c = p2[i]; val d = p3[i]
                0.5f * ((2f * b) + (-a + c) * t +
                    (2f*a - 5f*b + 4f*c - d) * t*t +
                    (-a + 3f*b - 3f*c + d) * t*t*t)
            }
        }

        /** Apply the selected choreography to the shared smooth keyframe rig. */
        private fun motionPose(time: Float): FloatArray {
            val pose = dancePose(time)
            val phase = time * 6.28318f
            val sway = kotlin.math.sin(phase)
            val bounce = kotlin.math.abs(kotlin.math.sin(phase * 0.5f))
            when (style) {
                "basketball" -> {
                    // Low stance and alternating dribble arm: based on the Hoops sample's
                    // avatar-team basketball concept, without importing its unrelated hooks.
                    val dribble = kotlin.math.sin(phase * 1.6f)
                    pose[4] += 0.025f
                    pose[5] += 0.055f
                    pose[10] = 0.28f + 0.05f * dribble
                    pose[11] = 0.38f
                    pose[12] = 0.34f + 0.06f * dribble
                    pose[13] = 0.42f + 0.08f * kotlin.math.abs(dribble)
                    pose[14] = 0.38f + 0.08f * dribble
                    pose[15] = 0.56f + 0.10f * kotlin.math.abs(dribble)
                    pose[16] = 0.46f + 0.10f * dribble
                    pose[17] = 0.48f + 0.08f * kotlin.math.abs(dribble)
                    pose[22] = 0.02f
                    pose[23] = 0.66f
                    pose[24] = -0.20f - 0.05f * dribble
                    pose[25] = 0.80f
                    pose[26] = -0.34f
                    pose[27] = 0.98f
                    pose[28] = 0.24f + 0.05f * dribble
                    pose[29] = 0.80f
                    pose[30] = 0.36f
                    pose[31] = 0.98f
                }
                "wave" -> {
                    pose[10] = -0.30f + 0.08f * sway
                    pose[11] = 0.18f + 0.06f * kotlin.math.sin(phase * 1.7f)
                    pose[14] = -0.42f + 0.06f * sway
                    pose[15] = 0.02f + 0.08f * kotlin.math.sin(phase * 1.7f)
                    pose[16] = 0.30f + 0.10f * sway
                    pose[17] = 0.18f + 0.05f * kotlin.math.sin(phase * 1.7f)
                }
                "run" -> {
                    pose[22] = -0.20f - 0.18f * sway
                    pose[23] = 0.75f + 0.06f * bounce
                    pose[24] = 0.20f + 0.18f * sway
                    pose[25] = 0.75f + 0.06f * (1f - bounce)
                    pose[26] = -0.34f - 0.22f * sway
                    pose[27] = 0.96f - 0.10f * bounce
                    pose[28] = 0.34f + 0.22f * sway
                    pose[29] = 0.96f - 0.10f * (1f - bounce)
                    pose[10] = -0.22f - 0.12f * sway
                    pose[11] = 0.26f + 0.08f * bounce
                    pose[14] = 0.22f + 0.12f * sway
                    pose[15] = 0.26f + 0.08f * (1f - bounce)
                }
                "jump" -> {
                    pose[11] -= 0.10f * bounce
                    pose[15] -= 0.12f * bounce
                    pose[17] -= 0.12f * bounce
                    pose[23] = 0.76f - 0.18f * bounce
                    pose[25] = 0.76f - 0.18f * bounce
                    pose[27] = 0.98f - 0.30f * bounce
                    pose[29] = 0.98f - 0.30f * bounce
                }
                "groove" -> {
                    val hip = sway * 0.12f
                    pose[18] += hip
                    pose[20] += hip * 1.25f
                    pose[22] += hip * 1.6f
                    pose[24] += hip * 1.6f
                    pose[2] += sway * 0.035f
                    pose[4] += sway * 0.025f
                }
            }
            return pose
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (avatars.isEmpty()) return
            val now = SystemClock.uptimeMillis()
            if (!ConfigManager.getDefaultConfig().getBooleanOrFalse(KEY_AVATAR_MOTION_ENABLED) && now > previewUntil) {
                post { removeAvatarMotionOverlay() }
                return
            }
            // Choreography follows the reference clip: compact intro, wide arm hits,
            // alternating side reaches, chest/hip groove, then a repeating bounce-step.
            // Coordinates are normalized to the dancer's own bounds, so portrait and
            // landscape QQ windows keep the same proportions.
            val elapsed = (now - started) / 1000f
            val tempo = (0.42f + speed * 0.16f)
            val beat = elapsed * tempo
            val bodyWidth = minOf(width * 0.56f, height * 0.39f)
            val bodyHeight = minOf(height * 0.43f, bodyWidth * 1.58f)
            val cx = width * 0.5f
            val top = height * 0.29f
            val pose = motionPose(beat)
            val bounce = kotlin.math.sin(beat * 6.28318f) * 0.012f
            val drift = kotlin.math.sin(beat * 3.14159f) * 0.018f
            val nodes = ArrayList<Joint>(16)
            for (i in 0 until 16) {
                val x = pose[i * 2]
                val y = pose[i * 2 + 1]
                val hipInfluence = if (i >= 11) 0.7f else if (i >= 9) 0.45f else 0.12f
                nodes.add(Joint(
                    cx + (x + drift * hipInfluence) * bodyWidth,
                    top + (y + bounce * if (i < 2) 0.35f else 1f) * bodyHeight
                ))
            }
            val links = arrayOf(
                0 to 1, 1 to 2, 2 to 3, 2 to 4, 3 to 5, 5 to 7, 4 to 6, 6 to 8,
                2 to 9, 9 to 10, 10 to 11, 11 to 12, 11 to 13, 12 to 14, 13 to 15
            )
            // Build the silhouette from a continuous chain of cached group avatars,
            // matching the reference clip instead of showing a sparse stick figure.
            val avatarRadius = dpF(2.2f + (sizeLevel - 2) * 0.85f)
            var stamp = 0
            fun drawAvatar(x: Float, y: Float) {
                val bitmap = avatars[stamp % avatars.size]
                stamp++
                avatarRect.set(x-avatarRadius, y-avatarRadius, x+avatarRadius, y+avatarRadius)
                val radius = avatarRadius * 0.27f
                avatarClip.reset()
                avatarClip.addRoundRect(avatarRect, radius, radius, Path.Direction.CW)
                paint.style = Paint.Style.FILL
                paint.alpha = 255
                canvas.save()
                canvas.clipPath(avatarClip)
                canvas.drawBitmap(bitmap, null, avatarRect, paint)
                canvas.restore()
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 1f
                paint.color = 0x66FFFFFF
                canvas.drawRoundRect(avatarRect, radius, radius, paint)
            }
            // Sample every limb densely. A small overlap makes the avatar mosaic read
            // as one continuous dancing person, just like the video.
            links.forEach { (from, to) ->
                val p1 = nodes[from]
                val p2 = nodes[to]
                val dx = p2.x - p1.x
                val dy = p2.y - p1.y
                val distance = kotlin.math.sqrt(dx*dx + dy*dy)
                val steps = maxOf(1, (distance / (avatarRadius * 1.48f)).toInt())
                for (step in 0..steps) {
                    val t = step.toFloat() / steps
                    drawAvatar(p1.x + dx*t, p1.y + dy*t)
                }
            }
            if (style == "basketball") {
                val phase = beat * 1.6f
                val side = kotlin.math.sin(phase)
                val ballX = cx + bodyWidth * (0.43f + 0.12f * side)
                val ballY = top + bodyHeight * (0.57f + 0.20f * kotlin.math.abs(side))
                val ballRadius = avatarRadius * 1.9f
                avatarRect.set(ballX - ballRadius, ballY - ballRadius, ballX + ballRadius, ballY + ballRadius)
                paint.style = Paint.Style.FILL
                paint.color = 0xFFF28A28.toInt()
                canvas.drawCircle(ballX, ballY, ballRadius, paint)
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = maxOf(1.2f, avatarRadius * 0.16f)
                paint.color = 0xFF57331D.toInt()
                canvas.drawArc(avatarRect, 0f, 180f, false, paint)
                canvas.drawArc(avatarRect, 180f, 180f, false, paint)
                canvas.drawLine(ballX - ballRadius, ballY, ballX + ballRadius, ballY, paint)
                canvas.drawLine(ballX, ballY - ballRadius, ballX, ballY + ballRadius, paint)
            }
            if (now <= previewUntil || ConfigManager.getDefaultConfig().getBooleanOrFalse(KEY_AVATAR_MOTION_ENABLED)) {
                postInvalidateDelayed(33L)
            }
        }

        private fun dp(value: Int): Int = (value * density + .5f).toInt()

        private fun dpF(value: Float): Float = value * density

        override fun onDetachedFromWindow() {
            avatars.forEach { if (!it.isRecycled) it.recycle() }
            avatars.clear()
            super.onDetachedFromWindow()
        }
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density + 0.5f).toInt()
}
