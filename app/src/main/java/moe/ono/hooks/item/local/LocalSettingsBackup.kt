package moe.ono.hooks.item.local

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import com.alibaba.fastjson2.JSON
import moe.ono.config.ConfigManager
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Offline configuration export. Authentication/session-like values are filtered
 * before writing a backup so credentials are not copied into a portable JSON file.
 */
@HookItem(
    path = "本地工具/导出模块设置",
    description = "将 TNT 本地设置导出为 JSON；自动排除 Cookie、Token、Skey、密码等敏感字段"
)
class LocalSettingsBackup : BaseClickableFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) = Unit

    override fun onClick(context: Context) {
        runCatching {
            val config = ConfigManager.getDefaultConfig()
            val safeSettings = config.all.filterKeys { key ->
                val normalized = key.lowercase(Locale.ROOT)
                SENSITIVE_KEYS.none { normalized.contains(it) }
            }
            val payload = mapOf(
                "schemaVersion" to 1,
                "createdAt" to System.currentTimeMillis(),
                "settings" to safeSettings
            )
            val directory = context.getExternalFilesDir("TNT/backups")
                ?: File(context.filesDir, "TNT/backups")
            if (!directory.exists() && !directory.mkdirs()) {
                throw IllegalStateException("无法创建备份目录")
            }
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date())
            val file = File(directory, "tnt-settings-" + stamp + ".json")
            file.writeText(JSON.toJSONString(payload), Charsets.UTF_8)

            AlertDialog.Builder(context)
                .setTitle("本地设置备份完成")
                .setMessage("已导出 " + safeSettings.size + " 项设置（敏感凭据已排除）：\n" + file.absolutePath)
                .setPositiveButton("复制路径") { _, _ ->
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("TNT 设置备份", file.absolutePath))
                    Toast.makeText(context, "备份路径已复制", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("关闭", null)
                .show()
        }.onFailure {
            Toast.makeText(context, "备份失败：" + (it.message ?: it.javaClass.simpleName), Toast.LENGTH_LONG).show()
        }
    }

    companion object {
        private val SENSITIVE_KEYS = setOf(
            "cookie", "skey", "pskey", "p_skey", "bkn", "token", "ticket",
            "password", "passwd", "session", "auth", "signature", "sign",
            "rkey", "uin", "credential", "secret"
        )
    }
}
