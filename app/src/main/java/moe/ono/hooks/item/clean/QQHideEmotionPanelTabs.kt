package moe.ono.hooks.item.clean

import moe.ono.hooks._base.BaseSwitchFunctionHookItem
import moe.ono.hooks._core.annotation.HookItem
import moe.ono.util.Logger
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

/**
 * Shared implementation for QEdge-derived emotion-panel filters.
 *
 * QQ uses integer tab types in both the panel's backing data and the tab adapter.
 * We filter only the requested tab type, preserve all other rows and install hooks
 * only when the host class/signature can be identified. Field lookup is cached by
 * runtime class so the adapter update path does not repeatedly scan reflection data.
 */
private abstract class QQEmotionPanelTabFilter(
    private val blockedTabType: Int,
    private val rebuildViewPager: Boolean
) : BaseSwitchFunctionHookItem() {

    private val typeFields = ConcurrentHashMap<Class<*>, Field>()

    @Volatile
    private var pagesNeedRebuild = false

    override fun entry(classLoader: ClassLoader) {
        val panelClass = runCatching {
            classLoader.loadClass(PANEL_VIEW_CLASS)
        }.getOrNull()
        if (panelClass == null) {
            Logger.w("TNT emotion tab filter skipped: BasePanelView not found")
            return
        }

        hookPanelData(panelClass)
        hookTabAdapter(classLoader)
        if (rebuildViewPager) hookViewPagerAdapter(classLoader)
    }

    private fun hookPanelData(panelClass: Class<*>) {
        val filterMethod = panelClass.declaredMethods.firstOrNull { method ->
            method.name == FILTER_METHOD &&
                method.parameterTypes.size == 1 &&
                List::class.java.isAssignableFrom(method.parameterTypes[0])
        }

        if (filterMethod != null) {
            runCatching {
                filterMethod.isAccessible = true
                if (rebuildViewPager) {
                    hookBefore(filterMethod) { pagesNeedRebuild = false }
                }
                hookAfter(filterMethod) { param ->
                    val data = param.args.getOrNull(0) as? MutableList<*> ?: return@hookAfter
                    val removed = removeBlockedTab(data)
                    if (rebuildViewPager) pagesNeedRebuild = removed
                }
            }.onFailure {
                Logger.w("TNT emotion panel filter hook skipped: " + it.javaClass.simpleName)
            }
            return
        }

        // Older QQ builds may not expose filterPanelDataListInLiveChannel.
        val initializers = panelClass.declaredMethods.filter {
            it.name == "initTabView" && it.parameterTypes.isEmpty()
        }
        if (initializers.isEmpty()) {
            Logger.w("TNT emotion tab filter skipped: no compatible panel data entry point")
            return
        }
        initializers.forEach { method ->
            runCatching {
                method.isAccessible = true
                if (rebuildViewPager) {
                    hookBefore(method) { pagesNeedRebuild = false }
                }
                hookAfter(method) { param ->
                    val controller = readField(param.thisObject, "mPanelController") ?: return@hookAfter
                    val data = invokeNoArg(controller, "getPanelDataList") as? MutableList<*>
                        ?: return@hookAfter
                    val removed = removeBlockedTab(data)
                    if (rebuildViewPager) pagesNeedRebuild = removed
                }
            }.onFailure {
                Logger.w("TNT legacy emotion panel hook skipped: " + it.javaClass.simpleName)
            }
        }
    }

    private fun hookTabAdapter(classLoader: ClassLoader) {
        val adapterClass = runCatching {
            classLoader.loadClass(TAB_ADAPTER_CLASS)
        }.getOrNull() ?: run {
            Logger.w("TNT emotion tab filter skipped: EmoticonTabAdapter not found")
            return
        }

        val updateMethods = adapterClass.declaredMethods.filter { method ->
            method.name == "updateData" &&
                method.parameterTypes.isNotEmpty() &&
                List::class.java.isAssignableFrom(method.parameterTypes[0])
        }
        if (updateMethods.isEmpty()) {
            Logger.w("TNT emotion tab filter skipped: compatible updateData method not found")
            return
        }

        updateMethods.forEach { method ->
            runCatching {
                method.isAccessible = true
                hookBefore(method) { param ->
                    val data = param.args.getOrNull(0) as? List<*> ?: return@hookBefore
                    if (data.none { tabType(it) == blockedTabType }) return@hookBefore
                    val filtered = ArrayList<Any?>(data.size)
                    data.forEach { item ->
                        if (item == null || tabType(item) != blockedTabType) {
                            filtered.add(item)
                        }
                    }
                    param.args[0] = filtered
                }
            }.onFailure {
                Logger.w("TNT emotion tab adapter hook skipped: " + it.javaClass.simpleName)
            }
        }
    }

    private fun hookViewPagerAdapter(classLoader: ClassLoader) {
        val adapterClass = runCatching {
            classLoader.loadClass(VIEW_PAGER_ADAPTER_CLASS)
        }.getOrNull() ?: run {
            Logger.w("TNT super-emotion filter: ViewPager adapter not found; tab data filter remains active")
            return
        }

        val methods = adapterClass.declaredMethods.filter { method ->
            method.name == "getItemPosition" &&
                method.parameterTypes.size == 1 &&
                method.returnType == Int::class.javaPrimitiveType
        }
        if (methods.isEmpty()) {
            Logger.w("TNT super-emotion filter: getItemPosition not found; tab data filter remains active")
            return
        }

        methods.forEach { method ->
            runCatching {
                method.isAccessible = true
                hookBefore(method) { param ->
                    if (pagesNeedRebuild) {
                        // PagerAdapter.POSITION_NONE: invalidate stale pages after tab removal.
                        param.result = POSITION_NONE
                    }
                }
            }.onFailure {
                Logger.w("TNT super-emotion ViewPager hook skipped: " + it.javaClass.simpleName)
            }
        }
    }

    private fun removeBlockedTab(data: MutableList<*>): Boolean {
        var removed = false
        for (index in data.indices.reversed()) {
            val item = data[index] ?: continue
            if (tabType(item) != blockedTabType) continue
            runCatching {
                data.removeAt(index)
                removed = true
            }.onFailure {
                Logger.w("TNT emotion tab removal failed: " + it.javaClass.simpleName)
            }
        }
        return removed
    }

    private fun tabType(item: Any?): Int {
        if (item == null) return -1
        val field = typeFields[item.javaClass] ?: run {
            val resolved = findIntField(item.javaClass) ?: return -1
            typeFields.putIfAbsent(item.javaClass, resolved) ?: resolved
        }
        return runCatching { field.getInt(item) }.getOrDefault(-1)
    }

    private fun findIntField(type: Class<*>): Field? {
        var current: Class<*>? = type
        while (current != null) {
            val field = runCatching { current.getDeclaredField("type") }.getOrNull()
            if (field != null && field.type == Int::class.javaPrimitiveType) {
                return runCatching {
                    field.isAccessible = true
                    field
                }.getOrNull()
            }
            current = current.superclass
        }
        return null
    }

    private fun readField(target: Any, name: String): Any? {
        var current: Class<*>? = target.javaClass
        while (current != null) {
            val field = runCatching { current.getDeclaredField(name) }.getOrNull()
            if (field != null) {
                return runCatching {
                    field.isAccessible = true
                    field.get(target)
                }.getOrNull()
            }
            current = current.superclass
        }
        return null
    }

    private fun invokeNoArg(target: Any, name: String): Any? {
        var current: Class<*>? = target.javaClass
        while (current != null) {
            val method: Method? = current.declaredMethods.firstOrNull {
                it.name == name && it.parameterTypes.isEmpty()
            }
            if (method != null) {
                return runCatching {
                    method.isAccessible = true
                    method.invoke(target)
                }.getOrNull()
            }
            current = current.superclass
        }
        return null
    }

    private companion object {
        const val PANEL_VIEW_CLASS =
            "com.tencent.mobileqq.emoticonview.BasePanelView"
        const val TAB_ADAPTER_CLASS =
            "com.tencent.mobileqq.emoticonview.EmoticonTabAdapter"
        const val VIEW_PAGER_ADAPTER_CLASS =
            "com.tencent.mobileqq.emoticonview.EmotionPanelViewPagerAdapter"
        const val FILTER_METHOD = "filterPanelDataListInLiveChannel"
        const val POSITION_NONE = -2
    }
}

@HookItem(
    path = "界面净化/表情面板/屏蔽虚拟形象",
    description = "从表情面板的数据源与页签列表移除虚拟形象入口；其他表情页签保持原样"
)
class QQHideVirtualAvatarTab : QQEmotionPanelTabFilter(
    blockedTabType = 22,
    rebuildViewPager = false
)

@HookItem(
    path = "界面净化/表情面板/移除超级表情",
    description = "移除表情面板中的超级表情入口，并在页签重排时刷新旧页面索引"
)
class QQHideSuperEmotionTab : QQEmotionPanelTabFilter(
    blockedTabType = 19,
    rebuildViewPager = true
)
