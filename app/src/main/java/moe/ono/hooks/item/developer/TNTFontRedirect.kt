package moe.ono.hooks.item.developer

import android.graphics.Typeface
import android.view.View
import android.widget.TextView
import com.tencent.qqnt.kernel.nativeinterface.MsgRecord
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.hooks.base.api.QQMessageViewListener
import moe.ono.util.Logger

@HookItem(
    path = "抓取区/字体库与重定向",
    description = "收藏消息里的 QQ 字体，发消息时可使用收藏的字体 ID；也支持用本地 TTF 显示本机文字。"
)
class TNTFontRedirect : BaseSwitchFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) {
        QQMessageViewListener.addMessageViewUpdateListener(this, object : QQMessageViewListener.OnChatViewUpdateListener {
            override fun onViewUpdateAfter(msgItemView: View, msgRecord: Any) {
                TNTFontLibrary.captureFromRecord(msgRecord as? MsgRecord)
            }
        })
        hookOutgoingAttributes(classLoader)
        hookLocalTypeface()
    }

    private fun hookOutgoingAttributes(classLoader: ClassLoader) {
        runCatching {
            val serviceClass = XposedHelpers.findClassIfExists(
                "com.tencent.qqnt.kernel.nativeinterface.IKernelMsgService\$CppProxy", classLoader
            ) ?: XposedHelpers.findClassIfExists(
                "com.tencent.qqnt.kernel.nativeinterface.IKernelMsgService", classLoader
            ) ?: return
            var hooked = 0
            serviceClass.declaredMethods.filter { it.name == "sendMsg" }.forEach { method ->
                method.isAccessible = true
                XposedBridge.hookMethod(method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!isEnabled) return
                        runCatching {
                            val attrs = param.args.firstOrNull { it is HashMap<*, *> } as? HashMap<*, *> ?: return
                            val selectedFontId = TNTFontLibrary.activeSendFontId()
                            attrs.values.forEach { value ->
                                if (value == null) return@forEach
                                val vas = value.javaClass.methods.firstOrNull {
                                    it.name == "getVasMsgInfo" && it.parameterTypes.isEmpty()
                                }?.invoke(value) ?: return@forEach
                                val font = vas.javaClass.methods.firstOrNull {
                                    it.name == "getVasFont" && it.parameterTypes.isEmpty()
                                }?.invoke(vas) ?: return@forEach
                                if (selectedFontId > 0) {
                                    applyFontId(font, selectedFontId)
                                } else {
                                    val current = readFontId(font)
                                    if (current > 0) TNTFontLibrary.addFontId(current)
                                }
                            }
                        }.onFailure { Logger.w("TNT font redirect skipped: " + it.javaClass.simpleName) }
                    }
                })
                hooked++
            }
            Logger.i("TNT font redirect: hooked $hooked sendMsg method(s)")
        }.onFailure { Logger.w("TNT font redirect unavailable: " + it.javaClass.simpleName) }
    }

    private fun readFontId(font: Any): Int = runCatching {
        (font.javaClass.methods.firstOrNull { it.name == "getFontId" && it.parameterTypes.isEmpty() }
            ?.invoke(font) as? Number)?.toInt() ?: 0
    }.getOrDefault(0)

    private fun applyFontId(font: Any, fontId: Int) {
        val setter = font.javaClass.methods.firstOrNull {
            it.name == "setFontId" && it.parameterTypes.size == 1
        }
        if (setter != null) {
            setter.invoke(font, fontId)
            return
        }
        val field = font.javaClass.getDeclaredField("fontId").apply { isAccessible = true }
        field.set(font, fontId)
    }

    private fun hookLocalTypeface() {
        val methods = listOfNotNull(
            runCatching { TextView::class.java.getDeclaredMethod("setTypeface", Typeface::class.java) }.getOrNull(),
            runCatching {
                TextView::class.java.getDeclaredMethod(
                    "setTypeface", Typeface::class.java, Int::class.javaPrimitiveType
                )
            }.getOrNull()
        )
        val callback = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (!isEnabled || param.args.isEmpty()) return
                val typeface = TNTFontLibrary.activeTypeface() ?: return
                if (param.args[0] !== typeface) param.args[0] = typeface
            }
        }
        methods.forEach { method ->
            runCatching { XposedBridge.hookMethod(method, callback) }
                .onFailure { Logger.w("TNT local font hook skipped: " + it.javaClass.simpleName) }
        }
    }
}
