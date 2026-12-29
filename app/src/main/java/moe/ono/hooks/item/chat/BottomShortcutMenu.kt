package moe.ono.hooks.item.chat

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.view.Gravity
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.lxj.xpopup.XPopup
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodHook.MethodHookParam
import de.robv.android.xposed.XposedHelpers
import moe.ono.R
import moe.ono.bridge.ntapi.ChatTypeConstants
import moe.ono.config.CacheConfig
import moe.ono.config.ConfigManager
import moe.ono.constants.Constants
import moe.ono.creator.FakeFileSender
import moe.ono.creator.GetChannelArkDialog
import moe.ono.creator.JumpSchemeUriDialog
import moe.ono.creator.PacketHelperDialog
import moe.ono.creator.QQMessageTrackerDialog
import moe.ono.dexkit.TargetManager
import moe.ono.hooks.XHook
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._base.BaseHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.hooks._core.factory.HookItemFactory.getItem
import moe.ono.hooks.base.util.Toasts
import moe.ono.hooks.item.developer.GetBknByCookie
import moe.ono.hooks.item.developer.GetCookie
import moe.ono.hooks.item.developer.JumpSchemeUri
import moe.ono.hooks.item.developer.QQHookCodec
import moe.ono.hooks.item.developer.QQPacketHelperEntry
import moe.ono.hooks.item.sigma.QQMessageTracker
import moe.ono.loader.hookapi.IShortcutMenu
import moe.ono.reflex.XMethod
import moe.ono.ui.CommonContextWrapper
import moe.ono.util.Initiator
import moe.ono.util.Logger
import moe.ono.util.Session
import moe.ono.util.SyncUtils
import java.util.Collections
import java.util.IdentityHashMap
import java.util.WeakHashMap

@SuppressLint("DiscouragedApi")
@HookItem(
    path = "聊天与消息/快捷菜单",
    description = "点击查看调出方式，部分功能依赖此选项，推荐开启\n* 重启生效"
)
class BottomShortcutMenu : BaseClickableFunctionHookItem() {
    private val classNames: List<String> = mutableListOf(
        "com.tencent.mobileqq.aio.msglist.holder.component.avatar.AIOAvatarContentComponent",
        "com.tencent.mobileqq.aio.msglist.holder.component.nick.block.MainNickNameBlock"
    )

    private fun hook() {
        try {
            if (this.isEnabled) {
                val anchorMode = ConfigManager.getDefaultConfig()
                    .getStringOrDefault(ANCHOR_KEY, "both")
                val anchorModes = if (anchorMode == "both") listOf("bubble", "redpacket") else listOf(anchorMode)
                // The DexKit method cache is version-sensitive. Keep it as an optional fast
                // path, but always install the layout fallback for QQ toolbar rebuilds.
                val method = runCatching {
                    TargetManager.requireMethod(Constants.MethodCacheKey_ChatPanelBtn)
                }.getOrNull()
                if (method != null) {
                    runCatching {
                        hookAfter(method) { param: MethodHookParam? ->
                            val layout = param?.thisObject as? LinearLayout ?: return@hookAfter
                            if (!isSupportedChat() || !this.isEnabled) return@hookAfter
                            anchorModes.forEach { mode -> installConfiguredAnchor(layout, mode) }
                        }
                    }.onFailure {
                        Logger.w("BottomShortcutMenu: cached toolbar hook failed: " + it.javaClass.simpleName)
                    }
                } else {
                    Logger.w("BottomShortcutMenu: cached toolbar method missing; using nested layout fallback")
                }
                anchorModes.forEach { mode -> hookToolbarLayoutFallback(mode) }
                if ("redpacket" in anchorModes) hookRedPacketImageReturn()
            }
            processForInstance()
        } catch (e: Throwable) {
            Logger.e(this.itemName, e)
        }
    }

    private fun isSupportedChat(): Boolean {
        val type = runCatching { Session.getContact().chatType }.getOrNull()
            ?: runCatching { Session.getCurrentChatType() }.getOrNull()
            ?: return false
        return type == ChatTypeConstants.C2C || type == ChatTypeConstants.GROUP
    }

    private fun hookRedPacketImageReturn() {
        val panelClass = runCatching { Initiator.loadClass(Constants.CLAZZ_PANEL_ICON_LINEAR_LAYOUT) }
            .getOrNull() ?: return
        panelClass.declaredMethods
            .filter { View::class.java.isAssignableFrom(it.returnType) }
            .forEach { method ->
                runCatching {
                    hookAfter(method) { param ->
                        if (!this.isEnabled || !isSupportedChat()) return@hookAfter
                        val image = param.result as? ImageView ?: return@hookAfter
                        if (containsLabel(image, "红包")) {
                            attachBubbleMenuAnchor(image)
                        }
                    }
                }.onFailure {
                    Logger.w("BottomShortcutMenu: red-packet method hook skipped: " + it.javaClass.simpleName)
                }
            }
    }

    private fun hookToolbarLayoutFallback(anchorMode: String) {
        // IMPORTANT: never hook LinearLayout.onLayout globally. QQ uses LinearLayout
        // throughout every page; doing so scans unrelated screens and makes the shortcut
        // marker appear in places that are not the chat composer.
        val panelClass = runCatching { Initiator.loadClass(Constants.CLAZZ_PANEL_ICON_LINEAR_LAYOUT) }
            .getOrNull() ?: return
        if (!LinearLayout::class.java.isAssignableFrom(panelClass)) {
            Logger.w("BottomShortcutMenu: resolved panel class is not a LinearLayout; skip fallback")
            return
        }
        val methods = panelClass.declaredMethods.filter { method ->
            method.name == "onLayout" &&
                method.parameterTypes.size == 5 &&
                method.parameterTypes[0] == Boolean::class.javaPrimitiveType &&
                method.parameterTypes.drop(1).all { it == Int::class.javaPrimitiveType }
        }
        if (methods.isEmpty()) {
            Logger.w("BottomShortcutMenu: no concrete panel onLayout method; skip fallback")
            return
        }
        methods.forEach { panelMethod ->
            runCatching {
                hookAfter(panelMethod) { param ->
                    val layout = param.thisObject as? LinearLayout ?: return@hookAfter
                    if (layout.javaClass == panelClass || panelClass.isAssignableFrom(layout.javaClass)) {
                        scanToolbarLayout(layout, anchorMode)
                    }
                }
            }.onFailure {
                Logger.w("BottomShortcutMenu: concrete toolbar hook skipped: " + it.javaClass.simpleName)
            }
        }
    }

    private fun scanToolbarLayout(layout: LinearLayout, anchorMode: String) {
        if (!this.isEnabled || layout.childCount !in 1..20) return
        val location = IntArray(2)
        runCatching { layout.getLocationOnScreen(location) }
        if (layout.height <= 0 ||
            location[1] + layout.height < layout.resources.displayMetrics.heightPixels * .58f
        ) return

        // Throttle before touching the nested hierarchy: QQ calls onLayout often.
        val now = SystemClock.uptimeMillis()
        synchronized(scannedToolbars) {
            val modeTimes = scannedToolbars.getOrPut(layout) { HashMap() }
            val last = modeTimes[anchorMode] ?: 0L
            if (now - last < 500L) return
            modeTimes[anchorMode] = now
        }
        if (!isSupportedChat()) return
        installConfiguredAnchor(layout, anchorMode)
    }

    private inline fun <reified T : BaseHookItem> itemPath(): String? =
        runCatching { getItem(T::class.java)?.path }.getOrNull()

    private fun isItemConfigured(prefix: String, path: String?): Boolean =
        path?.let { ConfigManager.getDefaultConfig().getBooleanOrFalse(prefix + it) } ?: false

    private fun installConfiguredAnchor(layout: LinearLayout, mode: String) {
        // QQ 9.3.85 wraps toolbar icons in RedTouch containers. Search descendants,
        // not only direct children, or the real ImageView is invisible to this hook.
        val candidates = collectDescendantImageViews(layout)
            .filter { it.isShown && it.width > 0 && it.height > 0 }
        if (candidates.isEmpty()) return

        val tokens = when (mode) {
            "redpacket" -> listOf("红包", "redpacket", "red_packet", "red-envelope")
            "voice" -> listOf("语音", "voice", "audio", "ptt", "microphone", "mic")
            "image" -> listOf("图片", "image", "photo", "picture", "gallery", "album")
            "camera" -> listOf("相机", "camera", "拍摄", "capture")
            "file" -> listOf("文件", "file", "document", "attachment")
            "more" -> listOf("更多", "more", "menu")
            else -> listOf("泡泡", "bubble", "filtervideo", "bubblevideo", "livevideo")
        }
        val matched = candidates.filter { view ->
            val label = viewSemanticLabel(view)
            tokens.any { label.contains(it, ignoreCase = true) }
        }
        val chosen = when {
            matched.isNotEmpty() -> matched.last()
            mode == "bubble" -> {
                val excluded = listOf(
                    "红包", "redpacket", "red_packet", "语音", "voice", "图片", "image",
                    "相机", "camera", "文件", "file", "更多", "more", "表情", "emoji"
                )
                val safe = candidates.filter { view ->
                    val label = viewSemanticLabel(view)
                    excluded.none { label.contains(it, ignoreCase = true) }
                }
                // Semantic labels are absent on some QQ builds. In that case the
                // right-most visible toolbar image is the stable bubble-area fallback.
                safe.lastOrNull() ?: candidates.lastOrNull()
            }
            else -> null
        }
        if (chosen == null) {
            Logger.w("BottomShortcutMenu: no safe nested toolbar anchor for mode=" + mode)
            return
        }
        attachBubbleMenuAnchor(chosen)
    }

    private fun collectDescendantImageViews(root: View): List<ImageView> {
        val result = ArrayList<ImageView>()
        fun visit(view: View) {
            if (view is ImageView) result += view
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    visit(view.getChildAt(index))
                }
            }
        }
        visit(root)
        return result
    }

    /**
     * QQ 9.8.5+ may expose "泡泡消息", English labels, or no useful contentDescription.
     * Prefer a semantic match; if QQ removes all semantics, use a conservative toolbar
     * fallback that excludes clearly identified actions like红包/语音/图片.
     */
    private fun installBubbleMenu(layout: LinearLayout) {
        val images = collectDescendantImageViews(layout).filter { it.isShown && it.width > 0 && it.height > 0 }
        if (images.isEmpty()) return
        val semanticMatches = images.filter { view ->
            val label = viewSemanticLabel(view)
            label.contains("泡泡") || label.contains("bubble") ||
                label.contains("filtervideo") || label.contains("bubblevideo") || label.contains("livevideo")
        }
        val fallback = images.filter { view ->
            val label = viewSemanticLabel(view)
            listOf("红包", "redpacket", "语音", "voice", "图片", "image", "相机", "camera",
                "文件", "file", "更多", "more", "表情", "emoji").none { label.contains(it, true) }
        }.lastOrNull() ?: images.lastOrNull()
        val candidates = semanticMatches.ifEmpty { listOfNotNull(fallback) }
        candidates.forEach(::attachBubbleMenuAnchor)
        if (semanticMatches.isEmpty() && fallback != null) {
            Logger.i("BottomShortcutMenu: using nested QQ toolbar fallback for bubble anchor")
        }
    }

    private fun viewSemanticLabel(view: View): String {
        // Labels are sometimes assigned to the RedTouch wrapper rather than its image.
        val parts = ArrayList<String>()
        var current: View? = view
        var depth = 0
        while (current != null && depth < 4) {
            val node = current
            node.contentDescription?.toString()?.takeIf { it.isNotBlank() }?.let(parts::add)
            node.tag?.toString()?.takeIf { it.isNotBlank() }?.let(parts::add)
            if (node.id != View.NO_ID) {
                runCatching { node.resources.getResourceEntryName(node.id) }
                    .getOrNull()?.takeIf { it.isNotBlank() }?.let(parts::add)
            }
            parts += node.javaClass.simpleName
            current = node.parent as? View
            depth++
        }
        return parts.joinToString(" ").lowercase(java.util.Locale.ROOT)
    }

    private fun containsLabel(view: View, label: String): Boolean =
        viewSemanticLabel(view).contains(label.lowercase(java.util.Locale.ROOT))

    private fun attachBubbleMenuAnchor(anchor: ImageView) {
        synchronized(trackedBubbleAnchors) {
            if (!trackedBubbleAnchors.add(anchor)) return
        }
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                addBubbleMenuMarker(v)
            }
            override fun onViewDetachedFromWindow(v: View) = Unit
        }
        anchor.addOnAttachStateChangeListener(listener)
        if (anchor.isAttachedToWindow) addBubbleMenuMarker(anchor)
    }

    private fun addBubbleMenuMarker(anchor: View) {
        anchor.post {
            if (!anchor.isAttachedToWindow) return@post
            val parent = anchor.parent as? ViewGroup ?: return@post
            if ((0 until parent.childCount).any { parent.getChildAt(it).tag == BUBBLE_MENU_MARKER_TAG }) {
                return@post
            }
            val anchorIndex = parent.indexOfChild(anchor)
            if (anchorIndex < 0) return@post
            val density = anchor.resources.displayMetrics.density
            val size = (22f * density).toInt().coerceAtLeast(1)
            val marker = ImageView(anchor.context).apply {
                tag = BUBBLE_MENU_MARKER_TAG
                contentDescription = "TNT 快捷菜单"
                setImageResource(R.drawable.ic_module_settings)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding((3f * density).toInt(), (3f * density).toInt(), (3f * density).toInt(), (3f * density).toInt())
                alpha = 0.92f
                isClickable = true
                isFocusable = true
                setOnClickListener { clicked ->
                    runCatching {
                        popMenu(CommonContextWrapper.createAppCompatContext(clicked.context), clicked)
                    }.onFailure { Logger.e("TNT bubble shortcut menu", it) }
                }
            }
            runCatching {
                if (parent is FrameLayout) {
                    parent.addView(marker, FrameLayout.LayoutParams(
                        size, size, Gravity.TOP or Gravity.END
                    ))
                } else {
                    // Never add a new sibling to LinearLayout/unknown containers: that
                    // changes QQ's toolbar measurement and can hide native actions.
                    anchor.setOnLongClickListener {
                        runCatching {
                            popMenu(CommonContextWrapper.createAppCompatContext(it.context), it)
                        }.onFailure { error -> Logger.e("TNT bubble long-press menu", error) }
                        true
                    }
                    anchor.isLongClickable = true
                }
            }.onFailure { Logger.e("TNT bubble shortcut marker attach", it) }
        }
    }

    private fun popMenu(fixCtx: Context, view: View) {
        val sendFakeFile =
            ConfigManager.getDefaultConfig().getBooleanOrFalse(Constants.PrekSendFakeFile)
        val qqPacketHelper = isItemConfigured(Constants.PrekClickableXXX, itemPath<QQPacketHelperEntry>())
        val qqMessageTracker = isItemConfigured(Constants.PrekClickableXXX, itemPath<QQMessageTracker>())
        val messageEncryptor = isItemConfigured(Constants.PrekClickableXXX, itemPath<MessageEncryptor>())
        val getCookie = isItemConfigured(Constants.PrekXXX, itemPath<GetCookie>())
        val getBknByCookie = isItemConfigured(Constants.PrekXXX, itemPath<GetBknByCookie>())
        val getChannelArk = isItemConfigured(Constants.PrekXXX, itemPath<GetChannelArk>())
        val jumpSchemeUri = isItemConfigured(Constants.PrekXXX, itemPath<JumpSchemeUri>())

        val items = ArrayList<String>()
        if (qqPacketHelper) {
            items.add("QQPacketHelper")
        }
        if (sendFakeFile) {
            items.add("假文件")
        }
        if (qqMessageTracker) {
            items.add("已读追踪")
        }
        if (getCookie) {
            items.add("获取 Cookie")
        }
        if (getBknByCookie) {
            items.add("获取 Bkn")
        }
        if (getChannelArk) {
            items.add("获取频道卡片")
        }
        if (jumpSchemeUri) {
            items.add("打开 Scheme 链接")
        }

        menus.forEach { menu ->
            if (menu.isAdd()) {
                items.add(menu.menuName)
            }
        }

        if (getItem(QQHookCodec::class.java)?.isEnabled == true) {
            if (!messageEncryptor) {
                items.add("开启加密抄送")
            } else {
                items.add("关闭加密抄送")
            }
        }



        items.add("官方机器人转发")
        items.add("音乐快捷播放")
        items.add("匿名化")
        XPopup.Builder(fixCtx)
            .hasShadowBg(false)
            .atView(view)
            .asAttachList(
                items.toTypedArray<String>(),
                intArrayOf()
            ) { _: Int, text: String? ->
                menus.forEach { menu ->
                    if (text == menu.menuName) {
                        menu.clickHandle(view.context)
                        return@asAttachList
                    }
                }

                when (text) {
                    "官方机器人转发" -> SyncUtils.runOnUiThread {
                        TNTOfficialBotForwardPanel.show(CommonContextWrapper.createAppCompatContext(view.context))
                    }
                    "音乐快捷播放" -> SyncUtils.runOnUiThread {
                        TNTMusicQuickPanel.show(CommonContextWrapper.createAppCompatContext(view.context))
                    }
                    "QQPacketHelper" -> SyncUtils.runOnUiThread {
                        PacketHelperDialog.createView(
                            null,
                            view.context,
                            ""
                        )
                    }

                    "匿名化" -> autoMosaicNameNT()
                    "假文件" -> try {
                        SyncUtils.runOnUiThread { FakeFileSender.createView(view.context) }
                    } catch (e: Exception) {
                        Toasts.error(view.context, "请求失败")
                    }
                    "已读追踪" -> try {
                        SyncUtils.runOnUiThread { QQMessageTrackerDialog.createView(view.context) }
                    } catch (e: Exception) {
                        Toasts.error(view.context, "请求失败")
                    }
                    "开启加密抄送" -> {
                        ConfigManager.dPutBoolean(
                            Constants.PrekClickableXXX + (itemPath<MessageEncryptor>() ?: return@asAttachList), true
                        )
                    }
                    "关闭加密抄送" -> {
                        ConfigManager.dPutBoolean(
                            Constants.PrekClickableXXX + (itemPath<MessageEncryptor>() ?: return@asAttachList), false
                        )
                    }
                    "获取 Cookie" -> {
                        SyncUtils.runOnUiThread {
                            val builder = MaterialAlertDialogBuilder(
                                CommonContextWrapper.createAppCompatContext(view.context)
                            )

                            builder.setTitle("请输入域名")

                            val domain =
                                EditText(CommonContextWrapper.createAppCompatContext(view.context))
                            domain.setHint("请输入域名")
                            domain.setText("qzone.qq.com")

                            builder.setView(domain)

                            builder.setNegativeButton("取消") { dialog, i ->
                                dialog.dismiss()
                            }
                            builder.setPositiveButton("确定") { dialog, i ->
                                GetCookie.getCookie(view.context, domain.text.toString())
                            }

                            builder.show()
                        }
                    }
                    "获取 Bkn" -> {
                        SyncUtils.runOnUiThread {
                            val builder = MaterialAlertDialogBuilder(CommonContextWrapper.createAppCompatContext(view.context))

                            builder.setTitle("请输入 Cookie")

                            val cookie = EditText(CommonContextWrapper.createAppCompatContext(view.context))
                            cookie.setHint("请输入 Cookie")

                            builder.setView(cookie)

                            builder.setNegativeButton("取消") { dialog, i ->
                                dialog.dismiss()
                            }
                            builder.setPositiveButton("确定") { dialog, i ->
                                GetBknByCookie.getBkn(CommonContextWrapper.createAppCompatContext(view.context), cookie.text.toString())
                            }

                            builder.show()
                        }
                    }
                    "获取频道卡片" -> {
                        SyncUtils.runOnUiThread { GetChannelArkDialog.createView(view.context) }
                    }
                    "打开 Scheme 链接" -> {
                        SyncUtils.runOnUiThread { JumpSchemeUriDialog.createView(view.context) }
                    }
                }
            }
            .show()
    }


    private fun processForInstance() {
        // com.tencent.mobileqq.aio.msglist.holder.component.avatar.AIOAvatarContentComponent
        try {
            val clazz = checkNotNull(Initiator.load(classNames[0]))
            for (method in clazz.declaredMethods) {
                try {
                    if (method.parameterCount == 1 && method.parameterTypes[0] == java.lang.Boolean.TYPE) {
                        componentMethodName = method.name

                        XHook.hookBefore(method) { param: MethodHookParam ->
                            if (instanceForComponent.size >= MAX_SIZE) {
                                instanceForComponent.removeAt(0)
                            }
                            instanceForComponent.add(param.thisObject)
                            if (CacheConfig.isAutoMosaicNameNT()) {
                                param.args[0] = true
                            }
                        }
                    }
                } catch (ignored: ArrayIndexOutOfBoundsException) {
                }
            }
        } catch (e: Exception) {
            Logger.e(e)
        }

        // com.tencent.mobileqq.aio.msglist.holder.component.nick.block.MainNickNameBlock
        try {
            val clazz = checkNotNull(Initiator.load(classNames[1]))
            for (method in clazz.declaredMethods) {
                try {
                    if (method.parameterCount == 1 && method.parameterTypes[0] == java.lang.Boolean.TYPE) {
                        componentMethodNameForMainNickNameBlock = method.name
                        XHook.hookBefore(method) { param: MethodHookParam ->
                            if (instancesForMainNickNameBlock.size >= MAX_SIZE) {
                                instancesForMainNickNameBlock.removeAt(
                                    0
                                )
                            }
                            instancesForMainNickNameBlock.add(param.thisObject)
                            if (CacheConfig.isAutoMosaicNameNT()) {
                                param.args[0] = true
                            }
                        }
                    }
                } catch (ignored: ArrayIndexOutOfBoundsException) {
                }
            }
        } catch (e: Exception) {
            Logger.e(e)
        }
    }


    private fun autoMosaicNameNT() {
        CacheConfig.setAutoMosaicNameNT(!CacheConfig.isAutoMosaicNameNT())

        val instancesCopy: List<Any> = ArrayList(instanceForComponent)

        for (instance in instancesCopy) {
            try {
                val matchingMethod = componentMethodName?.let {
                    instance.javaClass.getDeclaredMethod(
                        it,
                        Boolean::class.javaPrimitiveType
                    )
                }
                matchingMethod?.isAccessible = true
                matchingMethod?.invoke(instance, CacheConfig.isAutoMosaicNameNT())
            } catch (e: Exception) {
                Logger.e("Error invoking method on instance: " + e.message)
            }
        }

        val instancesCopyForMainNickNameBlock: List<Any> = ArrayList(
            instancesForMainNickNameBlock
        )

        for (instance in instancesCopyForMainNickNameBlock) {
            try {
                val matchingMethod = componentMethodNameForMainNickNameBlock?.let {
                    instance.javaClass.getDeclaredMethod(
                        it,
                        Boolean::class.javaPrimitiveType
                    )
                }
                matchingMethod?.isAccessible = true
                matchingMethod?.invoke(instance, CacheConfig.isAutoMosaicNameNT())
            } catch (e: Exception) {
                Logger.e("Error invoking method on instance: " + e.message)
            }
        }
    }

    private fun scheduleActivityScan(activity: Activity) {
        synchronized(scanScheduled) {
            if (!scanScheduled.add(activity)) return
        }
        val decor = activity.window?.decorView
        if (decor == null) {
            synchronized(scanScheduled) { scanScheduled.remove(activity) }
            return
        }
        decor.postDelayed({
            val found = runCatching {
                !activity.isFinishing && !activity.isDestroyed && this.isEnabled && isSupportedChat() &&
                    scanCurrentBottomToolbar(activity)
            }.onFailure { Logger.w("BottomShortcutMenu resume scan failed: " + it.javaClass.simpleName) }
                .getOrDefault(false)
            if (!found && !activity.isFinishing && !activity.isDestroyed) {
                decor.postDelayed({
                    try {
                        runCatching {
                            if (!activity.isFinishing && !activity.isDestroyed && this.isEnabled && isSupportedChat()) {
                                scanCurrentBottomToolbar(activity)
                            }
                        }.onFailure { Logger.w("BottomShortcutMenu retry scan failed: " + it.javaClass.simpleName) }
                    } finally {
                        synchronized(scanScheduled) { scanScheduled.remove(activity) }
                    }
                }, 850L)
            } else {
                synchronized(scanScheduled) { scanScheduled.remove(activity) }
            }
        }, 650L)
    }

    private fun scanCurrentBottomToolbar(activity: Activity): Boolean {
        val root = runCatching { activity.findViewById<ViewGroup>(android.R.id.content) }.getOrNull() ?: return false
        val density = activity.resources.displayMetrics.density
        val screenHeight = activity.resources.displayMetrics.heightPixels
        val screenWidth = activity.resources.displayMetrics.widthPixels
        val panelClass = runCatching { Initiator.loadClass(Constants.CLAZZ_PANEL_ICON_LINEAR_LAYOUT) }.getOrNull()
        val layouts = ArrayList<LinearLayout>()
        // Collect visible image ancestors in the same DFS. The old implementation called
        // collectDescendantImageViews() for every candidate LinearLayout, producing repeated
        // nested subtree walks (near O(n²)) on QQ's large chat view tree.
        val imageAncestors = Collections.newSetFromMap(IdentityHashMap<ViewGroup, Boolean>())
        fun walk(view: View) {
            if (view is ImageView && view.isShown && view.width > 0 && view.height > 0) {
                var parent = view.parent as? View
                while (parent != null && parent !== root) {
                    if (parent is LinearLayout) imageAncestors.add(parent)
                    parent = parent.parent as? View
                }
            }
            if (view is LinearLayout && view.childCount in 1..24 && view.width > screenWidth * .52f) {
                val location = IntArray(2)
                runCatching { view.getLocationOnScreen(location) }
                val height = view.height
                val bottom = location[1] + height
                if (height in (dp(activity, 28)..dp(activity, 112)) &&
                    bottom >= screenHeight * .62f && location[1] <= screenHeight * .94f) {
                    layouts.add(view)
                }
            }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) walk(view.getChildAt(index))
            }
        }
        walk(root)
        layouts.removeAll { it !in imageAncestors }
        val selected = layouts.firstOrNull { candidate ->
            panelClass != null && panelClass.isAssignableFrom(candidate.javaClass)
        } ?: layouts.minByOrNull { kotlin.math.abs(it.height - dp(activity, 58)) }
        if (selected == null) {
            Logger.w("BottomShortcutMenu: QQ bottom toolbar not found after resume scan")
            return false
        }
        val anchorMode = ConfigManager.getDefaultConfig().getStringOrDefault(ANCHOR_KEY, "both")
        val modes = if (anchorMode == "both") listOf("bubble", "redpacket") else listOf(anchorMode)
        modes.forEach { installConfiguredAnchor(selected, it) }
        Logger.i("BottomShortcutMenu: resume scan attached toolbar candidate=" + selected.javaClass.name)
        return true
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density + .5f).toInt()

    @Throws(Throwable::class)
    override fun entry(classLoader: ClassLoader) {
        synchronized(splashHookLock) {
            if (splashHookInstalled) return
            try {
                val clazz = Initiator.loadClass(Constants.CLAZZ_ACTIVITY_SPLASH)
                XposedHelpers.findAndHookMethod(clazz, "doOnCreate", Bundle::class.java,
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            runCatching { hook() }
                                .onFailure { Logger.e("BottomShortcutMenu startup hook", it) }
                        }
                    })
                // The chat toolbar is created lazily and rebuilt after the first frame on
                // QQNT. Re-scan after resume/focus instead of relying only on a cached DexKit
                // method or the toolbar class' onLayout implementation.
                runCatching {
                    XposedHelpers.findAndHookMethod(clazz, "onResume", object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            val activity = param.thisObject as? Activity ?: return
                            scheduleActivityScan(activity)
                        }
                    })
                }.onFailure { Logger.w("BottomShortcutMenu onResume retry hook unavailable: " + it.javaClass.simpleName) }
                runCatching {
                    XposedHelpers.findAndHookMethod(clazz, "onWindowFocusChanged", Boolean::class.javaPrimitiveType!!,
                        object : XC_MethodHook() {
                            override fun afterHookedMethod(param: MethodHookParam) {
                                if (param.args.firstOrNull() != true) return
                                val activity = param.thisObject as? Activity ?: return
                                scheduleActivityScan(activity)
                            }
                        })
                }.onFailure { Logger.w("BottomShortcutMenu focus retry hook unavailable: " + it.javaClass.simpleName) }
                splashHookInstalled = true
            } catch (e: ClassNotFoundException) {
                Logger.e(this.itemName, e)
            } catch (t: Throwable) {
                Logger.e("BottomShortcutMenu splash hook registration failed", t)
            }
        }
    }

    companion object {
        private const val BUBBLE_MENU_MARKER_TAG = "tnt_bubble_menu_marker_v2"
        private val trackedBubbleAnchors: MutableSet<View> =
            Collections.newSetFromMap(WeakHashMap<View, Boolean>())
        private val scannedToolbars: MutableMap<ViewGroup, MutableMap<String, Long>> = WeakHashMap()
        private val instanceForComponent = ArrayList<Any>()
        private val instancesForMainNickNameBlock = ArrayList<Any>()
        private var componentMethodName: String? = null
        private var componentMethodNameForMainNickNameBlock: String? = null
        private const val MAX_SIZE = 15
        private val splashHookLock = Any()
        private val scanScheduled: MutableSet<Activity> = Collections.newSetFromMap(WeakHashMap<Activity, Boolean>())
        @Volatile private var splashHookInstalled = false

        fun showCFGDialog(context: Context) {
            val fixContext = CommonContextWrapper.createAppCompatContext(context)
            val config = ConfigManager.getDefaultConfig()
            val options = listOf(
                "泡泡和红包区域都可打开" to "both",
                "泡泡消息旁边" to "bubble",
                "语音按钮旁边" to "voice",
                "图片按钮旁边" to "image",
                "相机按钮旁边" to "camera",
                "文件按钮旁边" to "file",
                "更多按钮旁边" to "more",
                "红包按钮长按" to "redpacket"
            )
            val selectedMode = config.getStringOrDefault(ANCHOR_KEY, "both")
            val selectedIndex = options.indexOfFirst { it.second == selectedMode }.coerceAtLeast(0)
            val layout = LinearLayout(fixContext).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(24, 12, 24, 8)
            }
            val enabled = MaterialCheckBox(fixContext).apply {
                text = "启用聊天底栏快捷菜单"
                isChecked = ConfigManager.dGetBoolean(
                    Constants.PrekClickableXXX + ("聊天与消息/快捷菜单")
                )
                setOnCheckedChangeListener { _, checked ->
                    ConfigManager.dPutBoolean(
                        Constants.PrekClickableXXX + getItem(BottomShortcutMenu::class.java).path,
                        checked
                    )
                    getItem(BottomShortcutMenu::class.java)?.isEnabled = checked
                    Toasts.info(fixContext, "设置已保存，重启 QQ 后生效")
                }
            }
            layout.addView(enabled)
            layout.addView(TextView(fixContext).apply {
                text = "可同时启用泡泡和红包区域入口；不会覆盖原按钮的普通点击事件。"
                textSize = 13f
                setPadding(0, 12, 0, 8)
            })
            val dropdown = AutoCompleteTextView(fixContext).apply {
                isFocusable = false
                isCursorVisible = false
                keyListener = null
                inputType = 0
                setAdapter(ArrayAdapter(
                    fixContext, android.R.layout.simple_list_item_1, options.map { it.first }
                ))
                setText(options[selectedIndex].first, false)
                setOnClickListener { showDropDown() }
                setOnItemClickListener { _, _, position, _ ->
                    config.edit().putString(ANCHOR_KEY, options[position].second).apply()
                }
            }
            layout.addView(dropdown)
            layout.addView(TextView(fixContext).apply {
                text = "如果当前 QQ 版本无法识别所选按钮，快捷菜单会跳过插入并记录日志，避免误占用其他按钮。"
                textSize = 11f
                setPadding(0, 10, 0, 0)
            })
            MaterialAlertDialogBuilder(fixContext)
                .setTitle("聊天底栏快捷菜单")
                .setView(layout)
                .setPositiveButton("确定", null)
                .setNegativeButton("关闭", null)
                .show()
        }

        private const val ANCHOR_KEY = "tnt_bottom_shortcut_menu_anchor"
        val menus = arrayListOf<IShortcutMenu>()
    }
}