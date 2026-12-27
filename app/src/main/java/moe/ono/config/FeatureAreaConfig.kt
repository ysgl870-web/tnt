package moe.ono.config

import moe.ono.hooks._base.BaseHookItem

/**
 * Independent master switches for every TNT feature area.
 *
 * Existing TNT hooks remain in 基础区 without changing their persisted item paths.
 * Grab-area keeps its legacy key and migration behavior.
 */
object FeatureAreaConfig {
    const val GRAB_AREA = "抓取区"
    const val BASE_AREA = "基础区"
    const val CHAT_AREA = "聊天增强区"
    const val CLEAN_AREA = "界面净化区"
    const val GLASS_AREA = "页面 UI 区"
    const val GROUP_AREA = "群组工具区"
    const val LOCAL_AREA = "本地工具区"

    const val BASE_MASTER_KEY = "tnt_base_area_enabled"
    const val CHAT_MASTER_KEY = "tnt_chat_enhance_area_enabled"
    const val CLEAN_MASTER_KEY = "tnt_ui_clean_area_enabled"
    const val GLASS_MASTER_KEY = "tnt_liquid_glass_area_enabled"
    const val GROUP_MASTER_KEY = "tnt_group_tools_area_enabled"
    const val LOCAL_MASTER_KEY = "tnt_local_tools_area_enabled"

    fun zoneForPath(path: String): String {
        return when (path.substringBefore('/')) {
            GRAB_AREA -> GRAB_AREA
            "聊天增强" -> CHAT_AREA
            "界面净化" -> CLEAN_AREA
            "液态玻璃", GLASS_AREA -> GLASS_AREA
            "群组工具" -> GROUP_AREA
            "本地工具" -> LOCAL_AREA
            else -> BASE_AREA
        }
    }

    fun groupForPath(path: String): String = path.substringBefore('/').ifBlank { BASE_AREA }

    fun masterKeyForZone(zone: String): String = when (zone) {
        GRAB_AREA -> GrabAreaConfig.MASTER_KEY
        CHAT_AREA -> CHAT_MASTER_KEY
        CLEAN_AREA -> CLEAN_MASTER_KEY
        GLASS_AREA -> GLASS_MASTER_KEY
        GROUP_AREA -> GROUP_MASTER_KEY
        LOCAL_AREA -> LOCAL_MASTER_KEY
        else -> BASE_MASTER_KEY
    }

    fun initialize(items: List<BaseHookItem>) {
        GrabAreaConfig.migrateLegacySettings(items)
        val config = ConfigManager.getDefaultConfig()
        val defaults = listOf(
            BASE_MASTER_KEY,
            CHAT_MASTER_KEY,
            CLEAN_MASTER_KEY,
            GLASS_MASTER_KEY,
            GROUP_MASTER_KEY,
            LOCAL_MASTER_KEY
        )
        val editor = config.edit()
        var changed = false
        defaults.forEach { key ->
            if (!config.containsKey(key)) {
                editor.putBoolean(key, true)
                changed = true
            }
        }
        if (changed) editor.apply()
    }

    /**
     * Core callback APIs and the QQ settings entry must remain available even when
     * a user disables a feature area. Feature hooks themselves follow their area gate.
     */
    fun isPathEnabled(path: String): Boolean {
        if (path.startsWith("API/") || path == "设置模块入口") return true
        val zone = zoneForPath(path)
        val config = ConfigManager.getDefaultConfig()
        return if (zone == GRAB_AREA) {
            config.getBooleanOrFalse(GrabAreaConfig.MASTER_KEY)
        } else {
            config.getBooleanOrDefault(masterKeyForZone(zone), true)
        }
    }
}
