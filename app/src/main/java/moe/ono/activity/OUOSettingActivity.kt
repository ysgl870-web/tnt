package moe.ono.activity

import android.annotation.SuppressLint
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsetsController
import android.view.WindowManager
import androidx.annotation.CallSuper
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceCategory
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.color.DynamicColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import moe.ono.BuildConfig
import moe.ono.R
import moe.ono.config.ConfigManager
import moe.ono.config.GrabAreaConfig
import moe.ono.config.FeatureAreaConfig
import moe.ono.config.SettingItem
import moe.ono.config.getDynamicClickableSettings
import moe.ono.config.getDynamicSwitchSettings
import moe.ono.constants.Constants.PrekCfgXXX
import moe.ono.constants.Constants.PrekEnableLog
import moe.ono.constants.Constants.PrekSendFakeFile
import moe.ono.constants.Constants.PrekXXX
import moe.ono.constants.Constants.PrekClickableXXX
import moe.ono.creator.center.ClickableFunctionDialog.showCFGDialogQQMessageTracker
import moe.ono.creator.center.ClickableFunctionDialog.showCFGDialogStickerPanelEntry
import moe.ono.creator.center.ClickableFunctionDialog.showCFGDialogSurnamePredictor
import moe.ono.databinding.ActivitySettingBinding
import moe.ono.dexkit.TargetManager
import moe.ono.dexkit.TargetManager.removeAllMethodSignature
import moe.ono.fragment.BaseSettingFragment
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.factory.HookItemFactory.getItem
import moe.ono.hooks.base.util.Toasts
import moe.ono.hooks.item.chat.StickerPanelEntry
import moe.ono.hooks.item.sigma.QQMessageTracker
import moe.ono.hooks.item.sigma.QQSurnamePredictor
import moe.ono.hostInfo
import moe.ono.isInHostProcess
import moe.ono.ui.ThemeAttrUtils
import moe.ono.ui.view.BgEffectPainter
import moe.ono.util.Utils.convertTimestampToDate
import moe.ono.util.TNTCloudPresence
import moe.ono.util.Utils.jump
import rikka.material.preference.MaterialSwitchPreference
import rikka.preference.SimpleMenuPreference
import java.lang.Integer.max
import androidx.core.graphics.drawable.toDrawable
import moe.ono.creator.center.ClickableFunctionDialog.showCFGDialogMessageEncryptor
import moe.ono.creator.center.ClickableFunctionDialog.showCFGDialogQQBubbleRedirect
import moe.ono.creator.center.ClickableFunctionDialog.showCFGDialogQQPacketHelperEntry
import moe.ono.creator.center.ClickableFunctionDialog.showCFGDialogSelfMessageReactor
import moe.ono.hooks.item.chat.BottomShortcutMenu
import moe.ono.hooks.item.chat.MessageEncryptor
import moe.ono.hooks.item.chat.QQBubbleRedirect
import moe.ono.hooks.item.chat.SelfMessageReactor
import moe.ono.hooks.item.developer.QQPacketHelperEntry
import moe.ono.hooks.item.developer.TNTUi
import android.widget.LinearLayout
import moe.ono.hooks.item.entertainment.FuckSport

open class OUOSettingActivity : BaseActivity() {
    private var mAppBarLayoutHeight: Int = 0
    private val mPendingOnStartActions = ArrayList<Runnable>(4)
    private val mPendingOnResumeActions = ArrayList<Runnable>(4)
    private val mPendingActionsLock = Any()
    private val mFragmentStack = ArrayList<BaseSettingFragment>(4)

    private lateinit var mBgEffectView: View
    private lateinit var mBgEffectPainter: BgEffectPainter
    private val startTime = System.nanoTime().toFloat()
    private val mHandler = Handler(Looper.getMainLooper())
    private lateinit var binding: ActivitySettingBinding
    private lateinit var mAppBarLayout: AppBarLayout
    lateinit var mAppToolBar: androidx.appcompat.widget.Toolbar

    private val runnableBgEffect = object : Runnable {
        override fun run() {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                mBgEffectPainter.setAnimTime(((System.nanoTime() - startTime) / 1.0E9f) % 62.831852f)
                mBgEffectPainter.setResolution(floatArrayOf(mBgEffectView.width.toFloat(), mBgEffectView.height.toFloat()))
                mBgEffectPainter.updateMaterials()
                mBgEffectView.setRenderEffect(mBgEffectPainter.renderEffect)
                mHandler.postDelayed(this, 16L)
            }
        }
    }

    @CallSuper
    override fun doOnEarlyCreate(savedInstanceState: Bundle?, isInitializing: Boolean) {
        super.doOnEarlyCreate(savedInstanceState, isInitializing)
        setTheme(R.style.Theme_Ono)
    }

    /**
     * Handle saved instance state ourselves
     */
    override fun shouldRetainActivitySavedInstanceState() = false

    @SuppressLint("CommitTransaction")
    override fun doOnCreate(savedInstanceState: Bundle?): Boolean {
        // we don't want the Fragment to be recreated
        // Signal colors are defined by Theme.Ono; dynamic wallpaper colors must not override them.
        getTheme().applyStyle(rikka.material.preference.R.style.ThemeOverlay_Rikka_Material3_Preference, true)

        val title = intent.getStringExtra("title")
        val subtitle = intent.getStringExtra("subtitle")

        super.doOnCreate(null)
        binding = ActivitySettingBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // update window background, I don't know why, but it's necessary
        val bgColor = ThemeAttrUtils.resolveColorOrDefaultColorInt(this, android.R.attr.windowBackground, 0)
        window.setBackgroundDrawable(bgColor.toDrawable())
        window.setSoftInputMode(
            WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
                    or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_PAN
        )
        requestTranslucentStatusBar()

        if (isInHostProcess) {
            val isThemeLightMode = resources.getBoolean(R.bool.is_not_night_mode)
            if (isThemeLightMode) {
                // QQ 8.9.78(4548)+
                // We need to tell system we are using a light title bar and we want a dark status bar text
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val insetsController = window.decorView.windowInsetsController
                    val flags = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                            WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                    insetsController?.setSystemBarsAppearance(flags, flags)
                } else {
                    window.decorView.systemUiVisibility = window.decorView.systemUiVisibility or
                            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                }
            }
        }

        if (title != FeatureAreaConfig.GLASS_AREA) setHyperBackground()

        mAppBarLayout = findViewById(R.id.topAppBarLayout)
        mAppToolBar = findViewById(R.id.topAppBar)
        mAppBarLayout.background = mAppToolBar.background
        setSupportActionBar(mAppToolBar)
        requestTranslucentStatusBar()
        mAppBarLayout.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            mAppBarLayoutHeight = bottom - top
            for (fragment in mFragmentStack) {
                fragment.notifyLayoutPaddingsChanged()
            }
        }


        if (title != null) {
            mAppToolBar.title = title
            mAppToolBar.menu.clear()
        }

        if (subtitle != null) {
            mAppToolBar.subtitle = subtitle
        }


        supportFragmentManager
            .beginTransaction()
            .replace(
                R.id.settings,
                if (title == null) {
                    SettingsFragment()
                } else if (isInHostProcess && title == FeatureAreaConfig.GLASS_AREA) {
                    PageAppearanceFragment()
                } else {
                    SettingsFragmentNextStep(title)
                }
            )
            .commit()


        return true
    }

    class SettingsFragment : PreferenceFragmentCompat() {
        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            val inflateResult = runCatching {
                setPreferencesFromResource(R.xml.root_preferences, rootKey)
            }
            if (inflateResult.isFailure) {
                val error = inflateResult.exceptionOrNull()
                android.util.Log.e("TNT-Settings", "Failed to inflate root preferences", error)
                val context = requireContext()
                val fallback = preferenceManager.createPreferenceScreen(context)
                // Publish the root before adding child rows so IDs are stable.
                preferenceScreen = fallback
                fallback.addPreference(Preference(context).apply {
                    title = "设置首页加载异常"
                    summary = "基础功能列表初始化失败：" +
                        (error?.javaClass?.simpleName ?: "Unknown") + " · " +
                        (error?.message ?: "无详细错误信息").take(220)
                    isSelectable = false
                })
                fallback.addPreference(Preference(context).apply {
                    title = "返回 TNT 主界面"
                    summary = "关闭设置页面后可重新打开 TNT 设置中心"
                    setOnPreferenceClickListener {
                        requireActivity().finish()
                        true
                    }
                })
                return
            }
            findPreference<Preference>(FeatureAreaConfig.GLASS_AREA)?.isVisible = isInHostProcess
            val version = findPreference<Preference>("version")
            val buildTime = findPreference<Preference>("build_time")
            val buildUUID = findPreference<Preference>("build_uuid")
            val enableLog = findPreference<MaterialSwitchPreference>("prek_enable_log")
            val hookPriority = findPreference<SimpleMenuPreference>("hook_priority")
            version?.setSummary(BuildConfig.VERSION_NAME)
            buildTime?.setSummary(convertTimestampToDate(BuildConfig.BUILD_TIMESTAMP))
            buildUUID?.setSummary(BuildConfig.BUILD_UUID)
            enableLog?.isChecked = ConfigManager.getDefaultConfig().getBooleanOrFalse(PrekEnableLog)
            enableLog?.setOnPreferenceChangeListener { _, newValue ->
                val isEnabled = newValue as Boolean
                ConfigManager.getDefaultConfig().edit().putBoolean(PrekEnableLog, isEnabled).apply()
                true
            }

            hookPriority?.value = ConfigManager.getDefaultConfig().getInt(PrekCfgXXX+"hook_priority", 50).toString()

            hookPriority?.setOnPreferenceChangeListener { _, newValue ->
                ConfigManager.getDefaultConfig().edit().putInt(PrekCfgXXX+"hook_priority",
                    Integer.parseInt(newValue.toString())
                ).apply()
                true
            }

            // First-class cloud center entry on the feature-center home page.
            val cloudCategory = PreferenceCategory(requireContext()).apply {
                key = "tnt.cloud.category"
                title = "TNT 云端服务"
                summary = "公告推送 · QQ 绑定与用户统计 · 模块更新"
            }
            preferenceScreen.addPreference(cloudCategory)
            cloudCategory.addPreference(Preference(requireContext()).apply {
                key = "tnt.cloud.center"
                title = "云端公告与用户中心"
                summary = if (TNTCloudPresence.isEnabled()) "已授权同步 · 查看审核码、在线统计和公告设置" else "连接 TNT 云端，查看公告并按需授权 QQ 账号数据同步"
                setOnPreferenceClickListener {
                    TNTCloudPresence.showSettingsDialog(requireContext())
                    true
                }
            })
            cloudCategory.addPreference(Preference(requireContext()).apply {
                key = "tnt.cloud.update"
                title = "检查 TNT 模块更新"
                summary = "查询云端正式版本与更新说明"
                setOnPreferenceClickListener {
                    moe.ono.util.TNTUpdateManager.check(requireContext(), false)
                    true
                }
            })
        }

        override fun onResume() {
            super.onResume()
            if (!isInHostProcess) return
            runCatching {
                val cfg = ConfigManager.getDefaultConfig()
                val groups = getDynamicSwitchSettings().distinctBy { it.path }.groupBy { it.t }
                groups.forEach { (zone, items) ->
                    val row = findPreference<Preference>(zone) ?: return@forEach
                    val count = items.count { cfg.getBooleanOrFalse(PrekXXX + it.path) }
                    val status = if (cfg.getBooleanOrDefault(FeatureAreaConfig.masterKeyForZone(zone), true))
                        "已选 $count / ${items.size}" else "分区已停用"
                    row.summary = row.summary?.toString()?.substringBefore("  ·  ").orEmpty() + "  ·  " + status
                }
                findPreference<Preference>(FeatureAreaConfig.GLASS_AREA)?.summary =
                    (if (moe.ono.hooks.item.developer.TNTLiquidGlassRuntime.isGlassEnabled()) "液态玻璃" else "原生 QQ") + "  ·  页面风格与顶底栏"
            }.onFailure { android.util.Log.w("TNT-Settings", "分区状态暂不可用", it) }
        }

        override fun onPreferenceTreeClick(preference: Preference): Boolean {
            // Prefer the real key, but fall back to the visible title so all areas remain navigable.
            val key = preference.key?.takeIf { it.isNotBlank() }
                ?: preference.title?.toString()?.trim()?.takeIf { it.isNotBlank() }
            when (key) {
                "telegram" -> {
                    jump(requireContext(), "https://t.me/ouom_pub")
                    return true
                }
                "github" -> {
                    jump(requireContext(), "https://github.com/ysgl870-web/tnt/tree/main")
                    return true
                }
                "build_time", "build_uuid", "version", "prek_enable_log", "hook_priority" -> {
                    return super.onPreferenceTreeClick(preference)
                }
            }

            if (key != null) {
                val opened = runCatching {
                    startActivity(Intent(requireContext(), OUOSettingActivity::class.java).apply {
                        putExtra("title", key)
                        if (key == "Sigma") {
                            putExtra("subtitle", "此窗口内的功能存在一定风险和争议，请谨慎使用")
                        }
                    })
                }
                opened.onFailure { error ->
                    android.util.Log.e("TNT-Settings", "Failed to open feature area: " + key, error)
                    Toasts.info(requireContext(), "无法打开 " + key + "：" + (error.message ?: error.javaClass.simpleName))
                }
                return true
            }
            return super.onPreferenceTreeClick(preference)
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        super.onCreateOptionsMenu(menu)
        if (intent.getStringExtra("title") == null){
            menuInflater.inflate(R.menu.ouo_setting_menu, menu)
        }

        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        val id = item.itemId
        if (id == R.id.menu_remove_all_method_signature) {

            MaterialAlertDialogBuilder(this)
                .setTitle("确定重新适配宿主吗？")
                .setMessage("这可能会花费一些时间。")
                .setPositiveButton("确定") { _: DialogInterface?, _: Int ->
                    Toasts.info(this, "重启QQ生效")
                    removeAllMethodSignature()
                    TargetManager.setIsNeedFindTarget(true)
                }
                .setNegativeButton("取消") { _: DialogInterface, _: Int -> }
                .show()

        } else {
            return super@OUOSettingActivity.onOptionsItemSelected(item)
        }
        return true
    }


    open val layoutPaddingTop: Int
        get() = max(mAppBarLayoutHeight, statusBarLayoutInsect)

    open val layoutPaddingBottom: Int
        get() = navigationBarLayoutInsect

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // notifies the fragment that it is attached to the window
        for (fragment in mFragmentStack) {
            fragment.notifyLayoutPaddingsChanged()
        }
    }

    override fun doOnDestroy() {
        mHandler.removeCallbacks(runnableBgEffect)
        super.doOnDestroy()
        synchronized(mPendingActionsLock) {
            mPendingOnStartActions.clear()
            mPendingOnResumeActions.clear()
        }
    }

    

    @CallSuper
    override fun doOnResume() {
        super.doOnResume()
        synchronized(mPendingActionsLock) {
            // on start actions
            for (action in mPendingOnStartActions) {
                action.run()
            }
            mPendingOnStartActions.clear()
            // on resume actions
            for (action in mPendingOnResumeActions) {
                action.run()
            }
            mPendingOnResumeActions.clear()
        }
    }

    @CallSuper
    override fun doOnStart() {
        super.doOnStart()
        // on start actions
        synchronized(mPendingActionsLock) {
            for (action in mPendingOnStartActions) {
                action.run()
            }
            mPendingOnStartActions.clear()
        }
    }

    /*
   * Hyper OS 2.0 !
   * */
    private fun setHyperBackground() {
        val contentView = findViewById<ViewGroup>(android.R.id.content)

        contentView.setBackgroundColor(getColor(R.color.bg))
        mBgEffectView = LayoutInflater.from(this).inflate(R.layout.layout_effect_bg, contentView, false)
        contentView.addView(mBgEffectView, 0)
        mBgEffectView = contentView.findViewById(R.id.bgEffectView)

        mBgEffectView.post {
            if (isFinishing || isDestroyed) return@post
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                mBgEffectPainter = BgEffectPainter(hostInfo.application)
                val isThemeLightMode = resources.getBoolean(R.bool.is_night_mode)
                mBgEffectPainter.showRuntimeShader(hostInfo.application, mBgEffectView, binding.topAppBar, isThemeLightMode)
            }

            mHandler.post(runnableBgEffect)
        }

    }

    class SettingsFragmentNextStep(private val requestedZone: String) : PreferenceFragmentCompat() {

        override fun onCreateView(
            inflater: LayoutInflater,
            container: ViewGroup?,
            savedInstanceState: Bundle?
        ): View {
            val content = super.onCreateView(inflater, container, savedInstanceState)
                ?: return LinearLayout(requireContext())
            val ctx = requireContext()
            val wrapper = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(ctx, 12), dp(ctx, 8), dp(ctx, 12), 0)
            }
            val search = TNTUi.searchField(ctx, "搜索当前分区功能名称或说明")
            wrapper.addView(search, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(ctx, 48)
            ).apply { bottomMargin = dp(ctx, 8) })
            wrapper.addView(content, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            ))
            search.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    preferenceScreen?.let { filterPreferenceTree(it, s?.toString().orEmpty()) }
                }
                override fun afterTextChanged(s: android.text.Editable?) = Unit
            })
            return wrapper
        }

        private fun dp(context: Context, value: Int): Int =
            (value * context.resources.displayMetrics.density + 0.5f).toInt()

        private fun filterPreferenceTree(group: PreferenceGroup, rawQuery: String): Boolean {
            val query = rawQuery.trim().lowercase()
            var anyVisible = false
            for (index in 0 until group.preferenceCount) {
                val preference = group.getPreference(index)
                val ownMatch = query.isEmpty() ||
                    preference.title?.toString()?.lowercase()?.contains(query) == true ||
                    preference.summary?.toString()?.lowercase()?.contains(query) == true
                val visible = if (preference is PreferenceGroup) {
                    val childVisible = filterPreferenceTree(preference, query)
                    if (query.isNotEmpty() && ownMatch) setDescendantsVisible(preference, true)
                    query.isEmpty() || ownMatch || childVisible
                } else {
                    ownMatch
                }
                preference.isVisible = visible
                anyVisible = anyVisible || visible
            }
            return anyVisible
        }

        private fun setDescendantsVisible(group: PreferenceGroup, visible: Boolean) {
            for (index in 0 until group.preferenceCount) {
                val child = group.getPreference(index)
                child.isVisible = visible
                if (child is PreferenceGroup) setDescendantsVisible(child, visible)
            }
        }

        /**
         * Build each row/group independently. One incompatible TNT hook must never
         * prevent 基础区 from opening or hide every other valid feature row.
         */
        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            val ctx = requireContext()
            val screen = preferenceManager.createPreferenceScreen(ctx)
            // Attach before adding children: AndroidX Preference needs a live manager
            // to assign stable IDs. Delaying this caused a crash on populated zones.
            preferenceScreen = screen
            val problems = ArrayList<String>()
            fun note(message: String, error: Throwable? = null) {
                problems += message + (error?.let { " · " + it.javaClass.simpleName + ": " + it.message.orEmpty() } ?: "")
                android.util.Log.e("TNT-Settings", "[" + requestedZone + "] " + message, error)
            }

            val zone = requestedZone.trim().ifBlank { FeatureAreaConfig.BASE_AREA }
            val config = runCatching { ConfigManager.getDefaultConfig() }.getOrElse {
                note("读取配置存储失败", it)
                screen.addPreference(Preference(ctx).apply {
                    title = "配置存储不可用"
                    summary = "模块配置初始化失败，本页暂时无法读取或保存开关。请重启 QQ 后重试。"
                    isSelectable = false
                })
                addDiagnostics(screen, ctx, zone, problems, 0, 0)
                return
            }

            val allSwitchSettings = runCatching { getDynamicSwitchSettings() }
                .onFailure { note("读取功能开关列表失败", it) }
                .getOrDefault(emptyList())
            val allClickableSettings = runCatching { getDynamicClickableSettings() }
                .onFailure { note("读取功能入口列表失败", it) }
                .getOrDefault(emptyList())

            runCatching {
                GrabAreaConfig.migrateLegacySettings(
                    (allSwitchSettings + allClickableSettings).map { it.clazz }.distinctBy { it.path }
                )
            }.onFailure { note("迁移旧版抓取区配置失败", it) }

            val areaKey = runCatching { FeatureAreaConfig.masterKeyForZone(zone) }
                .getOrElse {
                    note("无法识别分区开关键，已使用基础区默认开关", it)
                    FeatureAreaConfig.BASE_MASTER_KEY
                }
            val areaEnabled = runCatching { config.getBooleanOrDefault(areaKey, true) }
                .onFailure { note("读取分区总开关失败", it) }
                .getOrDefault(true)
            val areaGroups = ArrayList<PreferenceCategory>()

            fun addSwitch(setting: SettingItem, target: PreferenceGroup?) {
                runCatching {
                    val key = "$PrekXXX" + setting.path
                    val current = runCatching { config.getBooleanOrFalse(key) }.getOrDefault(false)
                    val row = MaterialSwitchPreference(ctx).apply {
                        this.key = setting.key
                        title = setting.title
                        summary = setting.summary
                        icon = setting.iconResId?.let { resId -> runCatching { ctx.getDrawable(resId) }.getOrNull() }
                        isChecked = current
                        isPersistent = false
                        setOnPreferenceChangeListener { _, newValue ->
                            val enabled = newValue as? Boolean ?: false
                            runCatching { applySwitch(setting, enabled) }
                                .onFailure { note("应用开关失败：" + setting.path, it) }
                            true
                        }
                    }
                    (target ?: screen).addPreference(row)
                }.onFailure { note("创建开关条目失败：" + setting.path, it) }
            }

            fun addAction(setting: SettingItem, target: PreferenceGroup?) {
                runCatching {
                    val row = Preference(ctx).apply {
                        this.key = "action:" + setting.key
                        title = setting.title
                        summary = setting.summary
                        icon = setting.iconResId?.let { resId -> runCatching { ctx.getDrawable(resId) }.getOrNull() }
                        isPersistent = false
                        setOnPreferenceClickListener {
                            runCatching { dispatchAction(setting) }
                                .onFailure {
                                    note("执行入口失败：" + setting.path, it)
                                    Toasts.info(ctx, "执行失败：" + (it.message ?: it.javaClass.simpleName))
                                }
                            true
                        }
                    }
                    (target ?: screen).addPreference(row)
                }.onFailure { note("创建功能入口失败：" + setting.path, it) }
            }

            // Rebuild area membership from HookItem path. Legacy/unknown paths stay in 基础区.
            val switches = allSwitchSettings.filter { it.t == zone }.distinctBy { it.path }
            val actions = allClickableSettings.filter { it.t == zone }.distinctBy { it.path }

            runCatching {
                val masterGroup = PreferenceCategory(ctx).apply {
                    key = "master-group:" + zone
                    title = zone + " · 总开关"
                    summary = "关闭后本分区功能不会加载；每个功能自己的开关状态会保留"
                }
                screen.addPreference(masterGroup)
                val master = MaterialSwitchPreference(ctx).apply {
                    key = areaKey
                    title = "开启" + zone
                    summary = "停用只影响本分区，不会清除其他区域的设置"
                    isChecked = areaEnabled
                    isPersistent = false
                    setOnPreferenceChangeListener { _, newValue ->
                        val enabled = newValue as? Boolean ?: false
                        runCatching { config.edit().putBoolean(areaKey, enabled).apply() }
                            .onFailure { note("保存分区总开关失败", it) }
                        areaGroups.forEach { it.isEnabled = enabled }
                        Toasts.info(ctx, if (enabled) zone + " 已开启，重启 QQ 后完全生效" else zone + " 已停用，重启 QQ 后生效")
                        true
                    }
                }
                masterGroup.addPreference(master)
            }.onFailure { note("创建分区总开关失败", it) }

            if (zone == GrabAreaConfig.CATEGORY) {
                runCatching {
                    val control = PreferenceCategory(ctx).apply {
                        title = "控件探测与样式"
                        summary = "控件扫描、收集库、样式替换、悬浮窗外观和位置控制"
                    }
                    val messages = PreferenceCategory(ctx).apply {
                        title = "消息与卡片抓取"
                        summary = "消息、图片、Ark JSON 与提取记录"
                    }
                    val links = PreferenceCategory(ctx).apply {
                        title = "链接与协议工具"
                        summary = "图片直链、链接记录、Scheme / URL 跳板"
                    }
                    val diagnostics = PreferenceCategory(ctx).apply {
                        title = "页面诊断"
                        summary = "Activity、WebView、控件树与宿主环境"
                    }
                    listOf(control, messages, links, diagnostics).forEach {
                        it.isEnabled = areaEnabled
                        areaGroups.add(it)
                        screen.addPreference(it)
                    }
                    fun destination(path: String): PreferenceCategory = when {
                        path.contains("页面诊断") -> diagnostics
                        path.contains("记录") || path.contains("链接") || path.contains("跳板") -> links
                        path.contains("消息") || path.contains("卡片") || path.contains("提取") -> messages
                        else -> control
                    }
                    switches.forEach { addSwitch(it, destination(it.path)) }
                    actions.forEach { addAction(it, destination(it.path)) }
                }.onFailure { note("创建抓取区分组失败", it) }
            } else {
                val entries = switches.map { it.path } + actions.map { it.path }
                val groupNames = entries.map { it.substringBefore('/').trim().ifBlank { "其他功能" } }
                    .distinct().sorted()
                val categories = HashMap<String, PreferenceCategory?>()
                groupNames.forEach { name ->
                    categories[name] = runCatching {
                        PreferenceCategory(ctx).apply {
                            key = "feature-group:" + zone + ":" + name
                            title = name
                            isEnabled = areaEnabled
                            areaGroups.add(this)
                            screen.addPreference(this)
                        }
                    }.onFailure { note("创建功能分组失败：" + name, it) }.getOrNull()
                }
                fun groupName(path: String) = path.substringBefore('/').trim().ifBlank { "其他功能" }
                switches.forEach { addSwitch(it, categories[groupName(it.path)] ?: screen) }
                actions.forEach { addAction(it, categories[groupName(it.path)] ?: screen) }
            }

            if (zone == FeatureAreaConfig.BASE_AREA) {
                runCatching {
                    val extra = PreferenceCategory(ctx).apply {
                        title = "其他基础设置"
                        summary = "TNT 的常用兼容选项"
                        isEnabled = areaEnabled
                        areaGroups.add(this)
                    }
                    extra.addPreference(MaterialSwitchPreference(ctx).apply {
                        key = "tnt.extra.fake_file"
                        title = "发送假文件"
                        summary = "配合聊天与消息中的快捷菜单使用"
                        isChecked = config.getBooleanOrFalse(PrekSendFakeFile)
                        isPersistent = false
                        setOnPreferenceChangeListener { _, newValue ->
                            runCatching {
                                config.edit().putBoolean(PrekSendFakeFile, newValue as? Boolean ?: false).apply()
                            }.onFailure { note("保存发送假文件设置失败", it) }
                            true
                        }
                    })
                    screen.addPreference(extra)
                }.onFailure { note("创建基础附加设置失败", it) }
            }

            if (switches.isEmpty() && actions.isEmpty()) {
                screen.addPreference(infoPreference(
                    ctx,
                    "本分区暂时没有可显示的功能项",
                    "分区：" + zone + "。请打开下方「运行诊断」查看功能注册情况。"
                ))
            }

            addDiagnostics(screen, ctx, zone, problems, switches.size, actions.size)
        }

        private fun infoPreference(context: Context, titleText: String, summaryText: String) =
            Preference(context).apply {
                title = titleText
                summary = summaryText
                isSelectable = false
            }

        private fun addDiagnostics(
            screen: androidx.preference.PreferenceScreen,
            context: Context,
            zone: String,
            problems: List<String>,
            switchCount: Int,
            actionCount: Int
        ) {
            runCatching {
                val category = PreferenceCategory(context).apply { title = "诊断与修复" }
                val message = buildString {
                    append("分区：").append(zone)
                    append("\n开关功能：").append(switchCount)
                    append("\n入口功能：").append(actionCount)
                    append("\n异常数量：").append(problems.size)
                    if (problems.isNotEmpty()) {
                        append("\n\n最近异常：\n")
                        append(problems.takeLast(12).joinToString("\n"))
                    } else {
                        append("\n\n当前未发现设置页面构建异常。")
                    }
                }
                category.addPreference(Preference(context).apply {
                    key = "tnt.zone.diagnostics:" + zone
                    title = if (problems.isEmpty()) "运行诊断" else "检测到 " + problems.size + " 项异常"
                    summary = "查看本分区功能注册、页面构建与配置保存情况"
                    setOnPreferenceClickListener {
                        MaterialAlertDialogBuilder(context)
                            .setTitle(zone + " · 运行诊断")
                            .setMessage(message)
                            .setPositiveButton("知道了", null)
                            .setNeutralButton("复制诊断") { _, _ ->
                                runCatching {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("TNT diagnostics", message))
                                    Toasts.info(context, "诊断信息已复制")
                                }
                            }
                            .show()
                        true
                    }
                })
                screen.addPreference(category)
            }.onFailure { android.util.Log.e("TNT-Settings", "Cannot add diagnostics row for " + zone, it) }
        }

        private fun applySwitch(setting: SettingItem, enabled: Boolean) {
            val context = requireContext()
            val config = ConfigManager.getDefaultConfig()
            config.edit().putBoolean("$PrekXXX" + setting.path, enabled).apply()
            val item = setting.clazz
            if (item !is BaseSwitchFunctionHookItem) return
            item.isEnabled = enabled
            if (!enabled) {
                Toasts.info(context, setting.title + " 已关闭，重启 QQ 后完全停用")
                return
            }
            if (!isInHostProcess) {
                Toasts.info(context, "已保存 " + setting.title + "；请在 QQ 里打开 TNT 设置后加载")
                return
            }
            runCatching { item.startLoad() }
                .onFailure { Toasts.info(context, "加载失败：" + (it.message ?: it.javaClass.simpleName)) }
            Toasts.info(context, setting.title + " 已开启；若未生效，请查看本分区诊断")
        }

        private fun dispatchAction(setting: SettingItem) {
            val context = requireContext()
            val item = setting.clazz
            if (item is BaseClickableFunctionHookItem) {
                ConfigManager.getDefaultConfig().edit()
                    .putBoolean("$PrekClickableXXX" + setting.path, true).apply()
                item.isEnabled = true
                when (item) {
                    is QQSurnamePredictor -> showCFGDialogSurnamePredictor(item, context)
                    is StickerPanelEntry -> showCFGDialogStickerPanelEntry(item, context)
                    is QQMessageTracker -> showCFGDialogQQMessageTracker(item, context)
                    is SelfMessageReactor -> showCFGDialogSelfMessageReactor(item, context)
                    is MessageEncryptor -> showCFGDialogMessageEncryptor(item, context)
                    is QQBubbleRedirect -> showCFGDialogQQBubbleRedirect(item, context)
                    is QQPacketHelperEntry -> showCFGDialogQQPacketHelperEntry(item, context)
                    is BottomShortcutMenu -> BottomShortcutMenu.showCFGDialog(context)
                    is FuckSport -> FuckSport.showDialog(context)
                    else -> item.onClick(context)
                }
            } else {
                Toasts.info(context, setting.title + " 不是可直接执行的功能入口")
            }
        }
    }

    companion object {
        const val TARGET_FRAGMENT_KEY: String = "OUOSettingActivity.TARGET_FRAGMENT_KEY"
        const val TARGET_FRAGMENT_ARGS_KEY: String = "OUOSettingActivity.TARGET_FRAGMENT_ARGS_KEY"

        @JvmStatic
        @JvmOverloads
        fun createStartActivityForFragmentIntent(
            context: Context,
            fragmentClass: Class<out BaseSettingFragment>,
            args: Bundle? = null
        ): Intent {
            val intent = Intent(context, OUOSettingActivity::class.java)
            intent.putExtra(TARGET_FRAGMENT_KEY, fragmentClass.name)
            intent.putExtra(TARGET_FRAGMENT_ARGS_KEY, args)
            return intent
        }
    }
}