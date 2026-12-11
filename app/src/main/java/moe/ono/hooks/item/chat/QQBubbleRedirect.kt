package moe.ono.hooks.item.chat

import android.annotation.SuppressLint
import android.content.Context
import android.webkit.JavascriptInterface
import de.robv.android.xposed.XposedHelpers.findMethodExact
import moe.ono.config.CacheConfig
import moe.ono.config.ConfigManager
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.hooks._core.factory.HookItemFactory.getItem
import moe.ono.hooks.base.util.Toasts
import moe.ono.hooks.clazz
import moe.ono.util.AppRuntimeHelper
import moe.ono.util.Logger
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.lang.reflect.Method


@SuppressLint("DiscouragedApi")
@HookItem(path = "聊天与消息/气泡重定向", description = "重定向后的气泡对 iOS 设备无效\n开启后可从 TNT 气泡收藏中直接应用\n配置会持久保存并在 QQ 启动时自动恢复；应用后会尝试刷新当前会话")
class QQBubbleRedirect : BaseClickableFunctionHookItem() {
    @Throws(Throwable::class)
    override fun entry(classLoader: ClassLoader) {
        // Restore the selected bubble if QQ recreated its private cache directory.
        restoreCacheFile()
        try {
            val mI: Method = findMethodExact("com.tencent.mobileqq.bubble.BubbleManager".clazz,
                "I", String::class.java)

            hookBefore(mI) {
                val cacheFile = File(CACHE_FILE)
                // QQ may clean its private files between launches. Rebuild the
                // redirect file from durable MMKV state whenever BubbleManager reads it.
                val savedId = getActiveBubbleId()
                val cachedId = runCatching {
                    JSONObject(cacheFile.readText()).optJSONArray("loopList")?.optString(0).orEmpty()
                }.getOrDefault("")
                if (savedId.matches(Regex("[0-9]{1,12}")) && (!cacheFile.exists() || cachedId != savedId)) {
                    writeCacheFile(savedId)
                }
                if (cacheFile.exists() && getItem(QQBubbleRedirect::class.java).isEnabled) {
                    it.args[0] = CACHE_FILE
                }
            }

        } catch (_: NoSuchMethodError) {
            try {
                val mI: Method = findMethodExact("com.tencent.mobileqq.bubble.BubbleManager".clazz,
                    "J", String::class.java)

                hookBefore(mI) {
                    val cacheFile = File(CACHE_FILE)
                    val savedId = getActiveBubbleId()
                    val cachedId = runCatching {
                        JSONObject(cacheFile.readText()).optJSONArray("loopList")?.optString(0).orEmpty()
                    }.getOrDefault("")
                    if (savedId.matches(Regex("[0-9]{1,12}")) && (!cacheFile.exists() || cachedId != savedId)) {
                        writeCacheFile(savedId)
                    }
                    if (cacheFile.exists() && getItem(QQBubbleRedirect::class.java).isEnabled) {
                        it.args[0] = CACHE_FILE
                    }
                }
            } catch (_: NoSuchMethodError) {
                val mI: Method = findMethodExact("com.tencent.mobileqq.bubble.BubbleManager".clazz,
                    "w", String::class.java)

                hookBefore(mI) {
                    val cacheFile = File(CACHE_FILE)
                    val savedId = getActiveBubbleId()
                    val cachedId = runCatching {
                        JSONObject(cacheFile.readText()).optJSONArray("loopList")?.optString(0).orEmpty()
                    }.getOrDefault("")
                    if (savedId.matches(Regex("[0-9]{1,12}")) && (!cacheFile.exists() || cachedId != savedId)) {
                        writeCacheFile(savedId)
                    }
                    if (cacheFile.exists() && getItem(QQBubbleRedirect::class.java).isEnabled) {
                        it.args[0] = CACHE_FILE
                    }
                }
            }
        } catch (t: Throwable) {
            Logger.e("QQBubbleRedirect", t)
        }

    }



    companion object {
        @JvmStatic
        fun invokeGetAioVasMsgData() {
            if (!getItem(QQBubbleRedirect::class.java).isEnabled){
                return
            }
            try {
                val vasAioDataImplClass =
                    Class.forName("com.tencent.mobileqq.vas.api.impl.VasAioDataImpl")
                val vasAioDataImplInstance = vasAioDataImplClass.getDeclaredConstructor().newInstance()
                val getAioVasMsgDataMethod = vasAioDataImplClass.getMethod(
                    "getAioVasMsgData",
                    String::class.java
                )

                getAioVasMsgDataMethod.invoke(vasAioDataImplInstance, AppRuntimeHelper.getAccount())
            } catch (e: Exception) {
                Logger.e("InvokeGetAioVasMsgData", e)
            }
        }

        @JvmStatic
        fun injectWebViewForBubble(webView: Any, itemId: String) {
            try {
                val x5WebViewClass = Class.forName("com.tencent.smtt.sdk.WebView")
                val x5ValueCallbackClass = Class.forName("com.tencent.smtt.sdk.ValueCallback")

                createX5WebViewClient(
                    itemId = itemId,
                    x5WebViewClass = x5WebViewClass,
                    x5ValueCallbackClass = x5ValueCallbackClass
                )

                val addJsInterfaceMethod = webView.javaClass.getMethod(
                    "addJavascriptInterface",
                    Any::class.java,
                    String::class.java
                )
                val context = getWebViewContext(webView)
                addJsInterfaceMethod.invoke(webView, WebAppInterfaceForBubble(context), "obj")
            } catch (e: Exception) {
                Logger.e("注入失败: ${e.stackTraceToString()}")
            }
        }
        private fun createX5WebViewClient(
            itemId: String,
            x5WebViewClass: Class<*>,
            x5ValueCallbackClass: Class<*>
        ) {
            try {
                CacheConfig.setItemID(itemId)
                CacheConfig.setX5WebViewClass(x5WebViewClass)
                CacheConfig.setX5ValueCallbackClass(x5ValueCallbackClass)
            } catch (e: Exception) {
                Logger.e("创建 X5 WebViewClient 失败: ${e.stackTraceToString()}")
                throw RuntimeException("无法创建 X5 WebViewClient", e)
            }
        }
        fun injectJavaScriptLogic(
            x5WebView: Any?,
            itemId: String,
            x5WebViewClass: Class<*>,
            x5ValueCallbackClass: Class<*>
        ) {
            if (!getItem(QQBubbleRedirect::class.java).isEnabled) return
            try {
                val jsCode = """
            (function() {
                var existingCustomButton = document.querySelector('button[data-custom-button="true"]');
                if (existingCustomButton) {
                    return; 
                }

                var buttons = document.querySelectorAll('button[vt-itemid][vt-itemtype][vt-actionid]');
                buttons.forEach(function(button) {
                    if (button.innerText.includes('分享')) {
                        var customButton = document.createElement('button');
                        customButton.innerText = '应用';
                        customButton.style.marginLeft = '10px';
                        customButton.style.whiteSpace = 'nowrap';
                        customButton.setAttribute('data-custom-button', 'true');
                        customButton.onclick = function() {
                            alert("气泡 $itemId 已尝试应用");
                            obj.onCustomButtonClicked("$itemId");
                        };
                        button.parentNode.insertBefore(customButton, button.nextSibling);
                    }
                });
            })();
        """.trimIndent()

                val evaluateMethod = x5WebViewClass.getMethod(
                    "evaluateJavascript",
                    String::class.java,
                    x5ValueCallbackClass
                )

                evaluateMethod.invoke(x5WebView, jsCode, null)

            } catch (e: Exception) {
                Logger.e("JS注入失败: ${e.stackTraceToString()}")
            }
        }


        private fun getWebViewContext(webView: Any): Context {
            return try {
                webView.javaClass.getMethod("getContext").invoke(webView) as Context
            } catch (e: NoSuchMethodException) {
                val field = webView.javaClass.getDeclaredField("mContext").apply {
                    isAccessible = true
                }
                field.get(webView) as Context
            } catch (e: Exception) {
                throw RuntimeException("无法获取WebView Context", e)
            }
        }

        private const val KEY_ACTIVE_BUBBLE = "tnt.bubble.redirect.active_id"

        fun createCacheFile(id: String): Boolean {
            if (!id.matches(Regex("[0-9]{1,12}"))) {
                Logger.e("[QQBubbleRedirect] invalid bubble id: $id")
                return false
            }
            val persisted = runCatching {
                ConfigManager.getDefaultConfig().edit().putString(KEY_ACTIVE_BUBBLE, id).commit()
                ConfigManager.getCache().edit().putString(KEY_ACTIVE_BUBBLE, id).commit()
            }.onFailure {
                Logger.e("[QQBubbleRedirect] persist active id failed", it)
            }.isSuccess
            if (!persisted) return false
            persistActiveBubbleId(id)
            writeCacheFile(id)
            val written = File(CACHE_FILE).exists() && runCatching {
                JSONObject(File(CACHE_FILE).readText()).optJSONArray("loopList")?.optString(0) == id
            }.getOrDefault(false)
            if (!written) return false
            // Trigger QQ's VAS refresh in the current process; the on-disk file remains
            // the durable fallback for the next process launch.
            runCatching { invokeGetAioVasMsgData() }
                .onFailure { Logger.w("QQBubbleRedirect live refresh unavailable", it) }
            return true
        }

        private fun activeIdBackupFile(): File? = runCatching {
            ConfigManager.getDefaultConfig().file?.parentFile?.let { File(File(it, "tnt_local_data"), "active_bubble.json") }
        }.getOrNull()

        private fun persistActiveBubbleId(id: String) {
            runCatching {
                val target = activeIdBackupFile() ?: return@runCatching
                val dir = target.parentFile ?: return@runCatching
                if (!dir.exists() && !dir.mkdirs()) return@runCatching
                val temp = File(dir, target.name + ".tmp")
                FileOutputStream(temp).use { stream ->
                    stream.write(JSONObject().put("id", id).put("updatedAt", System.currentTimeMillis()).toString().toByteArray(Charsets.UTF_8))
                    stream.fd.sync()
                }
                if (!temp.renameTo(target)) { temp.copyTo(target, overwrite = true); temp.delete() }
            }.onFailure { Logger.w("[QQBubbleRedirect] active ID backup failed", it) }
        }

        private fun getActiveBubbleId(): String {
            val durable = runCatching {
                val file = activeIdBackupFile()
                if (file?.isFile == true) JSONObject(file.readText(Charsets.UTF_8)).optString("id") else ""
            }.getOrDefault("")
            if (durable.matches(Regex("[0-9]{1,12}"))) return durable

            val primary = runCatching {
                ConfigManager.getDefaultConfig().getStringOrDefault(KEY_ACTIVE_BUBBLE, "")
            }.getOrDefault("")
            if (primary.matches(Regex("[0-9]{1,12}"))) {
                persistActiveBubbleId(primary)
                return primary
            }
            val backup = runCatching {
                ConfigManager.getCache().getStringOrDefault(KEY_ACTIVE_BUBBLE, "")
            }.getOrDefault("")
            val id = backup.takeIf { it.matches(Regex("[0-9]{1,12}") ) }.orEmpty()
            if (id.isNotBlank()) persistActiveBubbleId(id)
            return id
        }

        @JvmStatic
        fun restoreCacheFile(): Boolean {
            val id = getActiveBubbleId()
            if (!id.matches(Regex("[0-9]{1,12}"))) return false
            val file = File(CACHE_FILE)
            val cachedId = runCatching {
                JSONObject(file.readText()).optJSONArray("loopList")?.optString(0).orEmpty()
            }.getOrDefault("")
            if (!file.exists() || cachedId != id) writeCacheFile(id)
            return runCatching {
                file.exists() && JSONObject(file.readText()).optJSONArray("loopList")?.optString(0) == id
            }.getOrDefault(false)
        }

        private fun writeCacheFile(id: String) {
            val jsonContent =
                "{\"animations\":{\"stc1\":{\"align\":\"BL\",\"alpha\":\"false\",\"count\":\"12\",\"cycle_count\":\"3\",\"rect\":[\"0\",\"-80\",\"56\",\"80\"],\"time\":\"100\",\"type\":\"static\",\"zip_name\":\"voice\"}},\"color\":\"0xFFffffff\",\"id\":2727,\"key_animations\":[{\"align\":\"BL\",\"animation\":\"stc1\",\"count\":\"12\",\"cycle_count\":\"3\",\"key_word\":[\"我\",\"你\",\"他\",\"她\",\"它\",\"爱\",\"乐\",\"美\",\"高兴\",\"笑\",\"好\",\"的\",\"那\",\"拜拜\",\"么么\",\"晚安\",\"乖\",\"帅\",\"睡\",\"想\",\"是\",\"88\",\"不\",\"啊\",\"哈\",\"嗯\",\"呵\"],\"rect\":[\"0\",\"-80\",\"56\",\"80\"],\"time\":\"100\",\"version\":1516189158,\"zip_name\":\"voice\"}],\"link_color\":\"0xFF04018d\",\"loopList\":[#>id<#],\"name\":\"七彩心情\",\"version\":1516189158,\"voice_animation\":{\"align\":\"BL\",\"animation\":\"stc1\",\"count\":\"12\",\"rect\":[\"0\",\"-80\",\"56\",\"80\"],\"time\":\"100\"},\"zoom_point\":[\"65\",\"56\"]}"
            val cacheFile = File(CACHE_FILE)
            try {
                cacheFile.parentFile?.let {
                    if (!it.exists() && !it.mkdirs()) throw IOException("无法创建缓存目录")
                }
                val tempFile = File(cacheFile.parentFile, cacheFile.name + ".tmp")
                FileOutputStream(tempFile).use { fos ->
                    fos.write(jsonContent.replace("#>id<#", id).toByteArray(Charsets.UTF_8))
                    fos.fd.sync()
                }
                if (cacheFile.exists() && !cacheFile.delete()) throw IOException("无法替换旧缓存")
                if (!tempFile.renameTo(cacheFile)) {
                    tempFile.copyTo(cacheFile, overwrite = true)
                    tempFile.delete()
                }
                Logger.i("[QQBubbleRedirect] cache file updated: $CACHE_FILE, id=$id")
            } catch (e: IOException) {
                Logger.e("[QQBubbleRedirect] cache file update failed", e)
            }
        }

        fun getItemId(): String {
            try {
                val persisted = getActiveBubbleId()
                if (persisted.matches(Regex("[0-9]{1,12}"))) return persisted
                val cacheFile = File(CACHE_FILE)
                if (cacheFile.exists()) {
                    val jsonContent = cacheFile.readText()
                    val json = JSONObject(jsonContent)
                    val itemId = json.optJSONArray("loopList")
                        ?.optString(0)
                    if (itemId == null) {
                        return ""
                    } else if (itemId == "#>id<#") {
                        return ""
                    }
                    return itemId
                } else {
                    return ""
                }
            } catch (e: Exception) {
                Logger.e(e)
                return ""
            }
        }

        class WebAppInterfaceForBubble(private val context: Context) {
            @JavascriptInterface
            fun onCustomButtonClicked(itemId: String) {
                Logger.d("itemID: $itemId")
                createCacheFile(itemId)
                runCatching { invokeGetAioVasMsgData() }
                Toasts.show(context, Toasts.TYPE_SUCCESS, "已保存气泡，正在尝试即时刷新")

            }
        }



        @SuppressLint("SdCardPath")
        const val CACHE_FILE =
            "/data/user/0/com.tencent.mobileqq/files/files/ono_bubble_cache.json"
    }
}

