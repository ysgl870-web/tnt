package moe.ono.hooks.item.chat

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import com.tencent.qqnt.kernel.nativeinterface.MsgRecord
import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.hooks.base.api.QQMessageViewListener
import moe.ono.util.Logger
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Adds a small local timestamp label to message bubbles.
 * A view tag prevents duplicate children when QQ recycles a bubble holder.
 */
@HookItem(
    path = "聊天增强/显示消息时间",
    description = "在消息气泡右下角显示发送时间；只修改本机显示，不改动消息内容"
)
class QQMessageTimeOverlay : BaseSwitchFunctionHookItem(),
    QQMessageViewListener.OnChatViewUpdateListener {

    override fun entry(classLoader: ClassLoader) {
        QQMessageViewListener.addMessageViewUpdateListener(this, this)
    }

    override fun onViewUpdateAfter(msgItemView: View, msgRecord: Any) {
        val frame = msgItemView as? FrameLayout ?: return
        val record = msgRecord as? MsgRecord ?: return
        if (record.msgTime <= 0L || !frame.isAttachedToWindow) return

        try {
            val timeView = frame.findViewWithTag<TextView>(VIEW_TAG) ?: TextView(frame.context).apply {
                tag = VIEW_TAG
                textSize = 9f
                setTextColor(Color.WHITE)
                setPadding(dp(frame, 5), dp(frame, 2), dp(frame, 5), dp(frame, 2))
                background = GradientDrawable().apply {
                    cornerRadius = dp(frame, 6).toFloat()
                    setColor(0x66000000)
                }
                isClickable = false
                isFocusable = false
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                elevation = dp(frame, 2).toFloat()
                frame.addView(
                    this,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT,
                        Gravity.END or Gravity.BOTTOM
                    ).apply {
                        marginEnd = dp(frame, 5)
                        bottomMargin = dp(frame, 3)
                    }
                )
            }
            timeView.text = FORMAT.format(Date(record.msgTime * 1000L))
            timeView.visibility = View.VISIBLE
        } catch (error: Throwable) {
            Logger.w("TNT message time overlay: " + error.javaClass.simpleName)
        }
    }

    private fun dp(view: View, value: Int): Int =
        (value * view.resources.displayMetrics.density + .5f).toInt()

    companion object {
        private const val VIEW_TAG = "tnt.message.time.overlay"
        private val FORMAT = SimpleDateFormat("HH:mm", Locale.getDefault())
    }
}
