package moe.ono.config

import moe.ono.hooks._base.BaseHookItem
import moe.ono.config.FeatureAreaConfig
import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.factory.HookItemFactory

data class SettingItem(
    val key: String,
    val title: String,
    val path: String,
    val t: String,
    val group: String = t,
    val iconResId: Int? = null,
    val summary: String? = null,
    val isSwitch: Boolean,
    val clazz: BaseHookItem
)

fun getDynamicSwitchSettings(): List<SettingItem> {

    return HookItemFactory.getAllSwitchFunctionItemList().map { hookItem ->
        val path = hookItem.path.split("/")
        SettingItem(
            key = "switch:" + hookItem.javaClass.name + ":" + hookItem.path,
            title = path[path.size - 1],
            summary = hookItem.desc,
            isSwitch = hookItem.isEnabled,
            t = FeatureAreaConfig.zoneForPath(hookItem.path),
            group = FeatureAreaConfig.groupForPath(hookItem.path),
            path = hookItem.path,
            clazz =  hookItem
        )
    }
}

fun getDynamicClickableSettings(): List<SettingItem> {
    return HookItemFactory.getAllClickableFunctionItemList().map { hookItem ->
        val path = hookItem.path.split("/")
        SettingItem(
            key = "action:" + hookItem.javaClass.name + ":" + hookItem.path,
            title = path[path.size - 1],
            summary = hookItem.desc,
            isSwitch = hookItem.isEnabled,
            t = FeatureAreaConfig.zoneForPath(hookItem.path),
            group = FeatureAreaConfig.groupForPath(hookItem.path),
            path = hookItem.path,
            clazz =  hookItem
        )
    }
}
