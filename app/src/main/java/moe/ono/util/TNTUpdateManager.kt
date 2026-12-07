package moe.ono.util

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import moe.ono.BuildConfig
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL

/** Release check and APK download for the standalone TNT cloud. */
object TNTUpdateManager {
    const val MENU_ID: Int = 0x54544E54
    private val main = Handler(Looper.getMainLooper())

    @JvmStatic
    fun check(context: Context, quiet: Boolean) {
        Thread {
            try {
                val base = TNTCloudPresence.configuredBaseUrl().trimEnd('/')
                val baseUri = URI(base)
                require(baseUri.scheme.equals("https", true) && !baseUri.host.isNullOrBlank()) {
                    "云端地址必须使用 HTTPS"
                }
                val connection = (URL(base + "/api.php?action=public").openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 5000
                    readTimeout = 5000
                    instanceFollowRedirects = false
                    setRequestProperty("Accept", "application/json")
                }
                val data = try {
                    val code = connection.responseCode
                    require(code in 200..299) { "服务器返回 HTTP " + code }
                    JSONObject(connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() })
                } finally {
                    connection.disconnect()
                }
                require(data.optBoolean("ok", false)) { "版本接口返回无效数据" }
                val latestCode = data.optInt("version_code", 0)
                val latestName = data.optString("version_name", "")
                val minVersionCode = data.optInt("min_version_code", 0)
                val forceUpdate = data.optBoolean("force_update", false)
                val currentCode = BuildConfig.VERSION_CODE
                if (latestCode <= currentCode) {
                    if (!quiet) main.post {
                        Toast.makeText(context, "当前已是最新版本（" + BuildConfig.VERSION_NAME + "）", Toast.LENGTH_LONG).show()
                    }
                    return@Thread
                }
                val notes = data.optString("release_notes").ifBlank { "暂无更新说明" }
                val apkUrl = data.optString("apk_url")
                val mandatory = apkUrl.isNotBlank() && (forceUpdate ||
                    (minVersionCode > 0 && currentCode < minVersionCode))
                main.post {
                    if (context is android.app.Activity && (context.isFinishing || context.isDestroyed)) return@post
                    val message = "当前版本：" + BuildConfig.VERSION_NAME + "（" + currentCode + "）\n" +
                        "最新版本：" + latestName + "（" + latestCode + "）\n\n更新内容：\n" + notes
                    val builder = MaterialAlertDialogBuilder(context)
                        .setTitle(if (mandatory) "TNT 必须更新" else "发现 TNT 新版本")
                        .setMessage(message)
                    if (apkUrl.isNotBlank()) {
                        builder.setPositiveButton("下载更新") { _, _ -> download(context, base, apkUrl, latestName) }
                    } else {
                        builder.setPositiveButton("知道了", null)
                    }
                    if (!mandatory) builder.setNegativeButton("稍后", null)
                    builder.setCancelable(!mandatory)
                    builder.show()
                }
            } catch (failure: Throwable) {
                if (!quiet) main.post {
                    Toast.makeText(context, "检查更新失败：" + (failure.message ?: "网络错误"), Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun download(context: Context, base: String, apkUrl: String, version: String) {
        try {
            val apk = URI(apkUrl)
            val origin = URI(base)
            require(apk.scheme.equals("https", true) && apk.host.equals(origin.host, true) && apk.userInfo == null) {
                "安装包地址必须来自当前 HTTPS 云端"
            }
            val request = DownloadManager.Request(Uri.parse(apkUrl))
                .setTitle("TNT " + version + " 更新包")
                .setDescription("下载完成后点击系统通知安装，安装时确认应用来源")
                .setMimeType("application/vnd.android.package-archive")
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setAllowedOverMetered(true)
                .setAllowedOverRoaming(false)
                .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, "TNT-Module-" + version + ".apk")
            val manager = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            manager.enqueue(request)
            Toast.makeText(context, "已开始下载；完成后点击下载通知安装新版本", Toast.LENGTH_LONG).show()
        } catch (failure: Throwable) {
            Toast.makeText(context, "无法下载更新：" + (failure.message ?: "未知错误"), Toast.LENGTH_LONG).show()
        }
    }
}
