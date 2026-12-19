package moe.ono.hooks.item.developer

import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.tencent.qqnt.kernel.nativeinterface.MsgRecord
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import moe.ono.config.ConfigManager
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import org.json.JSONArray
import org.json.JSONObject
import java.util.WeakHashMap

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
internal object TNTMarkedUsers {
    private const val KEY_ENABLED = "tnt.marked_users.enabled"
    private const val KEY_MEMBERS = "tnt.marked_users.members"
    private const val HOOK_CLASS = "com.tencent.mobileqq.aio.msglist.holder.AIOBubbleMsgItemVB"

    private data class MarkedMember(val uin: String, val name: String) {
        fun label(): String = (name.ifBlank { "未命名群友" }) + "  ·  " + uin
    }

    private val originals = WeakHashMap<TextView, Int>()
    private val badges = WeakHashMap<View, MarkBadgeDrawable>()
    private val renderedRows = WeakHashMap<View, MsgRecord>()
    private val installedFor = WeakHashMap<ClassLoader, Boolean>()

    @Synchronized
    fun install(loader: ClassLoader) {
        if (installedFor[loader] == true) return
        try {
            val holder = loader.loadClass(HOOK_CLASS)
            XposedBridge.hookAllMethods(holder, "handleUIState", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    runCatching {
                        val row = findViewField(param.thisObject) ?: return
                        val item = findAioItemField(param.thisObject) ?: return
                        val record = item.javaClass.methods.firstOrNull {
                            it.name == "getMsgRecord" && it.parameterTypes.isEmpty()
                        }?.invoke(item) as? MsgRecord ?: return
                        row.post { applyToMessageRow(row, record) }
                    }.onFailure {
                        android.util.Log.w("TNT-Marked", "Unable to inspect AIO message row", it)
                    }
                }
            })
            installedFor[loader] = true
            android.util.Log.i("TNT-Marked", "AIO marker hook installed")
        } catch (error: Throwable) {
            android.util.Log.e("TNT-Marked", "AIO marker hook installation failed", error)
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
                result[uin] = MarkedMember(uin, row.optString("name"))
            }
        }
        return result
    }

    private fun persistMembers(members: Map<String, MarkedMember>) {
        val array = JSONArray()
        members.values.forEach { member ->
            array.put(JSONObject().put("uin", member.uin).put("name", member.name.take(80)))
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
                    val labels = members.map { it.displayName + "   " + it.uin }.toTypedArray()
                    val checked = BooleanArray(members.size) { index -> current.containsKey(members[index].uin) }
                    val selected = LinkedHashMap(current)
                    AlertDialog.Builder(context)
                        .setTitle("当前群成员 · " + members.size + " 人")
                        .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                            val member = members.getOrNull(which) ?: return@setMultiChoiceItems
                            if (isChecked) {
                                selected[member.uin] = MarkedMember(member.uin, member.displayName)
                            } else {
                                selected.remove(member.uin)
                            }
                        }
                        .setPositiveButton("保存标记名单") { _, _ ->
                            persistMembers(selected)
                            refreshSummary()
                            Toast.makeText(context, "已标记 " + selected.size + " 人", Toast.LENGTH_SHORT).show()
                        }
                        .setNeutralButton("全选当前群") { _, _ ->
                            members.forEach { selected[it.uin] = MarkedMember(it.uin, it.displayName) }
                            persistMembers(selected)
                            refreshSummary()
                        }
                        .setNegativeButton("取消", null)
                        .showTNTStarfield(context)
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
        highlightMessageText(row)
        attachBadge(row, member)
    }

    private fun restoreTextColors(root: View) {
        walk(root) { view ->
            if (view is TextView) {
                val previous = synchronized(originals) { originals.remove(view) }
                if (previous != null) runCatching { view.setTextColor(previous) }
            }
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

    private fun attachBadge(root: View, member: MarkedMember) {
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
            MarkBadgeDrawable(d, rect, member.name.ifBlank { "标记用户" }).also {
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
        private val displayName: String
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

            val label = "◆ 标记用户"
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
