package moe.ono.config

import android.util.Log
import moe.ono.hooks._base.BaseHookItem
import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.factory.HookItemFactory

/**
 * Runtime description for one feature row in the TNT settings center.
 * Keep this model separate from the safe row-discovery functions below.
 */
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
