package moe.ono.hooks.item.clean

import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.Logger
import java.lang.reflect.Method
import java.util.ArrayList

/**
 * QEdge-inspired local banner cleanup.
 *
 * This TNT implementation intentionally filters only the home-page banner data
 * source. It does not modify SSO results, block ad requests, or affect other
 * recommendation/content surfaces.
 */
@HookItem(
    path = "界面净化/主页/隐藏顶部横幅广告",
    description = "清空 QQ 主页顶部横幅组件的数据源；不拦截广告网络请求，也不影响其他内容"
)
class QQHideHomeBannerAds : BaseSwitchFunctionHookItem() {

    override fun entry(classLoader: ClassLoader) {
        val target = runCatching {
            classLoader.loadClass(BANNER_VIEW_CLASS)
        }.getOrElse {
            Logger.w("TNT home banner filter skipped: target class not found")
            return
        }

        val methods = target.declaredMethods.filter { method ->
            method.name == "setData" &&
                method.parameterTypes.size == 1 &&
                List::class.java.isAssignableFrom(method.parameterTypes[0])
        }
        if (methods.size != 1) {
            Logger.w(
                "TNT home banner filter skipped: expected one setData(List) method, found " +
                    methods.size
            )
            return
        }

        val method: Method = methods.single()
        runCatching {
            method.isAccessible = true
            hookBefore(method) { param ->
                if (param.args.isEmpty()) return@hookBefore
                if (param.args[0] !is List<*>) return@hookBefore
                // Let the host's own empty-data branch hide the banner and update layout.
                param.args[0] = ArrayList<Any>()
            }
        }.onFailure {
            Logger.w("TNT home banner filter installation skipped: " + it.javaClass.simpleName)
        }
    }

    private companion object {
        const val BANNER_VIEW_CLASS = "com.tencent.mobileqq.leba.banner.LebaPluginBannerView"
    }
}
