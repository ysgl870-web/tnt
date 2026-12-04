package moe.ono.hooks._core

import moe.ono.config.ConfigManager
import moe.ono.config.FeatureAreaConfig
import moe.ono.constants.Constants.PrekClickableXXX
import moe.ono.constants.Constants.PrekXXX
import moe.ono.hooks._base.ApiHookItem
import moe.ono.hooks._base.BaseHookItem
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.factory.HookItemFactory
import moe.ono.util.Logger

class HookItemLoader {
    private fun migrateMisplacedSwitchKeys(items: List<BaseHookItem>) {
        val config = ConfigManager.getDefaultConfig()
        var migrated = 0
        items.forEach { item ->
            val path = item.path
            if (path.isBlank()) return@forEach
            val target = when (item) {
                is BaseSwitchFunctionHookItem -> PrekXXX + path
                is BaseClickableFunctionHookItem -> PrekClickableXXX + path
                else -> return@forEach
            }
            val legacy = when (item) {
                is BaseSwitchFunctionHookItem -> PrekClickableXXX + path
                else -> PrekXXX + path
            }
            if (config.containsKey(target) || !config.containsKey(legacy)) return@forEach
            config.edit().putBoolean(target, config.getBooleanOrFalse(legacy)).apply()
            migrated++
        }
        if (migrated > 0) Logger.i("[Config] migrated $migrated misplaced feature switch key(s)")
    }

    fun loadHookItem(process: Int) {
        val allHookItems = HookItemFactory.getAllItemList()
        FeatureAreaConfig.initialize(allHookItems)
        migrateMisplacedSwitchKeys(allHookItems)
        allHookItems.forEach { hookItem ->
            val path = hookItem.path
            if (!FeatureAreaConfig.isPathEnabled(path)) {
                when (hookItem) {
                    is BaseSwitchFunctionHookItem -> hookItem.isEnabled = false
                    is BaseClickableFunctionHookItem -> hookItem.isEnabled = false
                }
                Logger.i("[FeatureArea] skipped disabled area item: $path")
                return@forEach
            }
            if (hookItem is BaseSwitchFunctionHookItem) {
                hookItem.isEnabled = ConfigManager.getDefaultConfig().getBooleanOrFalse("$PrekXXX${hookItem.path}")
                if (hookItem.isEnabled && (process and hookItem.targetProcess) != 0) {
                    Logger.i("[BaseSwitchFunctionHookItem] Initializing $path...")
                    hookItem.startLoad()
                }
            } else if (hookItem is BaseClickableFunctionHookItem) {
                hookItem.isEnabled = ConfigManager.getDefaultConfig().getBooleanOrFalse("$PrekClickableXXX${hookItem.path}")
                if (hookItem.isEnabled && (process and hookItem.targetProcess) != 0) {
                    Logger.i("[BaseClickableFunctionHookItem] Initializing $path...")
                    hookItem.startLoad()
                }
                if (hookItem.alwaysRun) {
                    Logger.i("[BaseClickableFunctionHookItem-AlwaysRun] Initializing $path...")
                    hookItem.startLoad()
                }
            } else if (hookItem is ApiHookItem && (process and hookItem.targetProcess) != 0) {
                Logger.i("[API] Initializing $path...")
                hookItem.startLoad()
            }
        }
    }
}
