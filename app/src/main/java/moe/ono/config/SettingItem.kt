package moe.ono.config

import android.util.Log
import moe.ono.hooks._base.BaseHookItem
import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.factory.HookItemFactory

private fun buildSettingItem(
    hookItem: BaseHookItem,
    isSwitch: Boolean
): SettingItem? = runCatching {
    val path = hookItem.path.trim()
    require(path.isNotEmpty()) { "empty hook path" }
    val title = path.substringAfterLast('/').ifBlank { hookItem.simpleName }
    SettingItem(
        key = (if (isSwitch) "switch:" else "action:") + hookItem.javaClass.name + ":" + path,
        title = title,
        summary = hookItem.desc,
        isSwitch = isSwitch && (hookItem as? BaseSwitchFunctionHookItem)?.isEnabled == true,
        t = FeatureAreaConfig.zoneForPath(path),
        group = FeatureAreaConfig.groupForPath(path),
        path = path,
        clazz = hookItem
    )
}.onFailure {
    Log.e("TNT-Settings", "Skip invalid hook setting: ${hookItem.javaClass.name}", it)
}.getOrNull()

fun getDynamicSwitchSettings(): List<SettingItem> {
    return HookItemFactory.getAllSwitchFunctionItemList()
        .mapNotNull { buildSettingItem(it, true) }
        .distinctBy { it.key }
}

fun getDynamicClickableSettings(): List<SettingItem> {
    return HookItemFactory.getAllClickableFunctionItemList()
        .mapNotNull { buildSettingItem(it, false) }
        .distinctBy { it.key }
}
