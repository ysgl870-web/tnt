package moe.ono.hooks.item.developer

import android.content.Context
import moe.ono.creator.JumpSchemeUriDialog
import moe.ono.hooks._base.BaseClickableFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem

/**
 * Grab-zone entry for the existing AWA-style URL / Scheme bridge.
 * Keep the original developer switch untouched so existing settings remain valid.
 */
@HookItem(
    path = "抓取区/URL 与 Scheme 跳板",
    description = "解析 URL、QQ Scheme 和 Android Intent 链接；支持参数解码、复制转换结果，并在确认后跳转。"
)
class TNTJumpBridgeEntry : BaseClickableFunctionHookItem() {
    override fun entry(classLoader: ClassLoader) = Unit

    override fun onClick(context: Context) {
        JumpSchemeUriDialog.createView(context)
    }
}
