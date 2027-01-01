package moe.ono.hooks.item.developer

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.EditText
import android.widget.TabWidget

/** Only structural containers participate. Never score message rows or individual tab buttons. */
internal data class QQPageFrame(
    val home: Boolean, val chat: Boolean, val layers: List<ViewGroup>,
    val top: ViewGroup?, val bottom: ViewGroup?
) {
    companion object {
        // QQ 9.5.0 FrameFragment.updateViewPageAndBottomLayout; IDs are hints, not selectors.
        private const val PAGE_950 = 2131395268
        private const val TABS_950 = 2131395230
        private val headers = Regex("toolbar|title_?bar|action_?bar|top_?bar|nav_title|aio_title|titlelayout|title_root|header_layout|immersivetitle")
        private val tabs = Regex("bottom_?tab|tab_?bar|tab_?widget|bottom_?nav|navigation_?bar|nav_bar|bottomlayout")
        private val input = Regex("aio_?input|input_?(panel|bar|root|layout)|composer|chat_bottom|bottom_panel|send_panel")
        private val lists = Regex("listview|recyclerview|recycler_view|gridview|scrollview")
        fun inspect(root: ViewGroup, activity: String): QQPageFrame {
            val w = root.width; val h = root.height
            val px = root.resources.displayMetrics.density
            val loc = IntArray(2); root.getLocationOnScreen(loc)
            val left = loc[0]; val y = loc[1]
            val visible = Rect()
            val layers = ArrayList<ViewGroup>()
            var bestTop: ViewGroup? = null; var bestBottom: ViewGroup? = null
            var topScore = 0; var bottomScore = 0
            var home = activity == "SplashActivity" || activity == "MainActivity"
            var chat = activity.contains("aio", true) || activity.contains("chat", true)
            var remaining = 550
            fun visit(v: View, depth: Int, editorBar: ViewGroup?, pageAncestor: ViewGroup?) {
                if (--remaining < 0 || depth > 36 || v.visibility != View.VISIBLE || v.alpha < .05f ||
                    v.width == 0 || v.height == 0 || v.tag == "tnt.qq.inspector.entry") return
                if (v is EditText && editorBar != null && v.isShown) {
                    chat = true; bestBottom = editorBar; bottomScore = 150
                    return
                }
                if (v !is ViewGroup || v.width < w * .35f || !v.getGlobalVisibleRect(visible)) return
                val type = v.javaClass.simpleName.lowercase()
                if (type.contains("webview") || type.contains("inspectoroverlay")) return
                val isList = v is AbsListView || lists.containsMatchIn(type)
                var editorCandidate = editorBar
                var isPage = false
                if (v.width >= w * .74f && visible.width() >= w * .67f) {
                    v.getLocationOnScreen(loc)
                    val start = loc[1] - y; val end = start + v.height
                    isPage = v !== root && v.width >= w * .90f && v.height >= h * .52f &&
                        end >= h * .54f && start <= h * .37f && kotlin.math.abs(loc[0] - left) < w * .08f
                    if (isPage) {
                        // Keep the deepest full-page surface on each branch. Its background
                        // is the one most likely to remain visible beneath QQ's page content.
                        pageAncestor?.let(layers::remove)
                        layers += v
                        if (v.id == PAGE_950) home = true
                    }
                    if (!isList && v.height in (30 * px).toInt()..(175 * px).toInt() && v.childCount > 0) {
                        val token = type + ":" + if (v.id <= 0) "" else runCatching { v.resources.getResourceEntryName(v.id).lowercase() }.getOrDefault("")
                        if (start >= -px * 4 && start <= px * 66 && v.height <= px * 126) {
                            val score = when {
                                headers.containsMatchIn(token) -> 110
                                !isPage && v.width >= w * .95f && v.height <= px * 92 && !v.isClickable && v.childCount > 1 -> 36
                                else -> 0
                            } - depth
                            if (score > topScore) { bestTop = v; topScore = score }
                        }
                        if (end >= h - px * 62 && end <= h + px * 8 && start > h * .48f) {
                            val nav = v is TabWidget || v.id == TABS_950 || tabs.containsMatchIn(token)
                            val composer = input.containsMatchIn(token)
                            if (nav) home = true
                            if (composer && (chat || token.contains("aio"))) chat = true
                            val score = when {
                                composer -> 135
                                nav -> 115
                                !isPage && v.width >= w * .95f && !v.isClickable && v.childCount in 2..8 && v.height <= px * 102 -> 35
                                else -> 0
                            } - depth
                            if (score > bottomScore) { bestBottom = v; bottomScore = score }
                            if (editorCandidate == null) editorCandidate = v
                        }
                    }
                }
                if (!isList) for (i in v.childCount - 1 downTo 0) {
                    if (remaining <= 0) break
                    visit(v.getChildAt(i), depth + 1, editorCandidate, if (isPage) v else pageAncestor)
                }
            }
            visit(root, 0, null, null)
            return QQPageFrame(home, chat, layers, bestTop, bestBottom)
        }
    }
}
