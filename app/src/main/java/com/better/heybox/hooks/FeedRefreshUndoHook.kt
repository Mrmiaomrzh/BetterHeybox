package com.better.heybox.hooks

import android.os.SystemClock
import android.util.Log
import com.better.heybox.App
import com.better.heybox.Checkpoint
import com.better.heybox.MainModule
import com.better.heybox.VersionUtils
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.WeakHashMap













class FeedRefreshUndoHook(private val module: MainModule) {

    private data class RefreshSnapshot(val state: Any, val hasNewItems: Boolean)

    private data class PendingScroll(
        val list: List<*>,
        val newCount: Int,
        val oldCount: Int,
        val at: Long
    )






    private data class CopyLayout(
        val method: Method,
        val fieldCount: Int,
        val lastLoadedIndex: Int,
        val feedsIndex: Int
    )

    @Volatile
    private var pendingScroll: PendingScroll? = null

    @Volatile
    private var coldStartScrollAt = 0L

    private val controllerRvs = WeakHashMap<Any, WeakReference<Any>>()

    fun install(cl: ClassLoader) {
        var undo = false
        var keep = false
        var cache = false
        var scroll = false
        var hostVersion = -1L
        var linkClassName = "未找到"
        try {
            hostVersion = VersionUtils.getHeyboxVersionCode(App.resolveAppContext())
            val vm = Class.forName(VM_CLASS, false, cl)
            val uiState = Class.forName(UI_STATE_CLASS, false, cl)
            val loadType = Class.forName(LOAD_TYPE_CLASS, false, cl)
            val listCls = List::class.java
            val refresh = requireNotNull(loadType.enumConstants).first { (it as Enum<*>).name == "REFRESH" }
            val getItems = uiState.getMethod("getFeedsFlowList")
            val getLastLoaded = findNoArgMethod(uiState, "getLastLoadedLinkItemList")
            val linkClass = findLinkClass(cl)
            if (linkClass != null) {
                linkClassName = linkClass.name
            }
            val linkId = linkClass?.let { findNoArgMethod(it, "getLinkId") }
            val copyLayout = resolveCopyLayout(uiState, listCls)
            val snapshots = WeakHashMap<Any, RefreshSnapshot>()

            val methods = vm.declaredMethods.filter { method ->
                val p = method.parameterTypes
                !Modifier.isStatic(method.modifiers) && p.size == 4 &&
                    p[0] == uiState && p[1] == loadType && p[3] == java.lang.Boolean.TYPE
            }
            val tips = methods.singleOrNull { it.parameterTypes[2] == uiState && it.returnType == uiState }
            val merge = methods.singleOrNull { it.parameterTypes[2] == listCls && it.returnType == listCls }

            val versionOk = hostVersion < 0 || hostVersion >= MIN_HOST_VERSION
            val canKeep = copyLayout != null && linkClass != null && versionOk

            if (merge != null) {
                module.hook(merge).intercept { chain ->
                    val args = chain.args
                    val self = chain.instanceOrNull
                    var replacement: Any? = null
                    var pendingNewCount = 0
                    var pendingOldCount = 0
                    if (args.size == 4 && args[1] == refresh && self != null) {
                        try {
                            val state = args[0]
                            val oldItems = getItems.invoke(state) as? List<*>
                            val newItems = args[2] as? List<*>
                            if (state != null && oldItems != null && newItems != null) {
                                synchronized(snapshots) {
                                    snapshots[self] = RefreshSnapshot(state, newItems.isNotEmpty())
                                }
                                if (canKeep &&
                                    module.isEnabled(App.KEY_FEED_KEEP_PREVIOUS, false) &&
                                    oldItems.isNotEmpty() && newItems.isNotEmpty()
                                ) {
                                    val displayItems = trimAtTip(oldItems)
                                    val previous = previousLinks(displayItems, linkClass, linkId)
                                    if (previous.isNotEmpty()) {
                                        val copied = copyStateWith(
                                            copyLayout, state,
                                            mapOf(copyLayout.lastLoadedIndex to ArrayList(previous)),
                                            getItems, getLastLoaded, previous.size
                                        )
                                        if (copied != null) {
                                            replacement = copied
                                            pendingNewCount = newItems.size
                                            pendingOldCount = previous.size
                                            val replacementItems = getItems.invoke(copied) as? List<*>
                                            module.logd(
                                                Log.INFO, MainModule.TAG,
                                                "首页刷新保留上次内容: 旧=" + oldItems.size +
                                                        " 注入链接=" + previous.size +
                                                        " 合并后=" + (replacementItems?.size ?: -1)
                                            )
                                        }
                                    }
                                }
                            }
                        } catch (t: Throwable) {
                            module.logd(Log.WARN, MainModule.TAG, "首页刷新快照失败: " + t)
                        }
                    }
                    if (replacement != null) {
                        val copy = args.toTypedArray()
                        copy[0] = replacement
                        copy[3] = true
                        val merged = try {
                            chain.proceed(copy)
                        } catch (t: Throwable) {


                            pendingScroll = null
                            module.logd(Log.WARN, MainModule.TAG, "首页刷新合并失败，回退原参数: " + t)
                            chain.proceed()
                        }

                        if (pendingOldCount > 0 && merged is List<*>) {

                            val mergedTip = findTipIndex(merged)
                            if (mergedTip >= 0) {
                                pendingNewCount = mergedTip
                            }
                            pendingScroll = PendingScroll(
                                merged, pendingNewCount, pendingOldCount,
                                SystemClock.uptimeMillis()
                            )
                        }
                        merged
                    } else {
                        chain.proceed()
                    }
                }
                keep = canKeep
            }

            if (tips != null && merge != null) {
                module.hook(tips).intercept { chain ->
                    val args = chain.args
                    val self = chain.instanceOrNull
                    val snapshot = if (self != null && args.size == 4 && args[1] == refresh) {
                        synchronized(snapshots) { snapshots.remove(self) }
                    } else null
                    var oldState: Any? = null
                    if (snapshot != null && snapshot.hasNewItems &&
                        module.isEnabled(App.KEY_FEED_REFRESH_UNDO, false)
                    ) {
                        try {
                            if (!(getItems.invoke(snapshot.state) as List<*>).isEmpty()) {
                                oldState = snapshot.state
                            }
                        } catch (t: Throwable) {
                            module.logd(Log.WARN, MainModule.TAG, "首页撤销快照读取失败: " + t)
                        }
                    }
                    if (oldState != null) {
                        val copy = args.toTypedArray()
                        copy[2] = oldState
                        copy[3] = true
                        try {
                            chain.proceed(copy)
                        } catch (t: Throwable) {
                            module.logd(Log.WARN, MainModule.TAG, "首页撤销刷新失败，回退原参数: " + t)
                            chain.proceed()
                        }
                    } else {
                        chain.proceed()
                    }
                }
                undo = true
            }



            if (canKeep) {
                cache = installCacheHook(cl, copyLayout, uiState, getItems, getLastLoaded)
                scroll = installScrollHook(cl)
            }
        } catch (t: Throwable) {
            Checkpoint.mark("首页信息流 Hook 安装失败: %s", t.toString())
            module.logd(Log.WARN, MainModule.TAG, "✘ 首页信息流 Hook 失败: " + t)
        }
        Checkpoint.mark(
            "首页信息流 Hook 安装: 气泡=" + (if (undo) "ok" else "未匹配") +
                    " keep_previous=" + (if (keep) "ok" else "未匹配") +
                    " cache=" + (if (cache) "ok" else "未启用") +
                    " scroll=" + (if (scroll) "ok" else "未匹配") +
                    " host=" + hostVersion + " link=" + linkClassName
        )
        module.logd(
            Log.INFO, MainModule.TAG, "✔ 首页信息流 Hook: 撤销气泡=" +
                    (if (undo) "ok" else "未匹配") + " 保留上次内容=" +
                    (if (keep) "ok" else "未匹配") + " 缓存裁剪=" +
                    (if (cache) "ok" else "未启用") + " 刷新回顶=" +
                    (if (scroll) "ok" else "未匹配") + " 宿主=" + hostVersion +
                    " 链接类=" + linkClassName +
                    " 开关[撤销=" + module.isEnabled(App.KEY_FEED_REFRESH_UNDO, false) +
                    ", 保留=" + module.isEnabled(App.KEY_FEED_KEEP_PREVIOUS, false) + "]"
        )
    }

    private fun installCacheHook(
        cl: ClassLoader,
        copyLayout: CopyLayout,
        uiState: Class<*>,
        getItems: Method,
        getLastLoaded: Method?
    ): Boolean {
        return try {
            val cacheClass = Class.forName(CACHE_CLASS, false, cl)
            val writers = cacheClass.declaredMethods.filter { method ->
                method.name == "e" && !Modifier.isStatic(method.modifiers) &&
                    method.parameterTypes.size == 1
            }
            val readers = cacheClass.declaredMethods.filter { method ->
                method.name == "b" && !Modifier.isStatic(method.modifiers) &&
                    method.parameterTypes.isEmpty()
            }
            if (writers.isEmpty() && readers.isEmpty()) {
                module.logd(Log.WARN, MainModule.TAG, "首页缓存 Hook: 未找到读写方法")
                return false
            }
            for (writer in writers) {
                writer.isAccessible = true
                module.hook(writer).intercept { chain ->
                    val value = chain.arg(0)
                    if (value != null && uiState.isInstance(value) &&
                        module.isEnabled(App.KEY_FEED_KEEP_PREVIOUS, false)
                    ) {
                        val stripped = stripCachedState(copyLayout, value, getItems, getLastLoaded)
                        if (stripped != null) {
                            module.logd(Log.INFO, MainModule.TAG, "首页缓存裁剪: 写入前去掉「上次浏览」旧块")
                            try {
                                chain.proceed(arrayOf<Any?>(stripped))
                            } catch (t: Throwable) {
                                module.logd(Log.WARN, MainModule.TAG, "首页缓存写入裁剪失败，回退原值: " + t)
                                chain.proceed()
                            }
                        } else {
                            chain.proceed()
                        }
                    } else {
                        chain.proceed()
                    }
                }
            }
            for (reader in readers) {
                reader.isAccessible = true
                module.hook(reader).intercept { chain ->
                    val result = chain.proceed()
                    if (result != null && uiState.isInstance(result) &&
                        module.isEnabled(App.KEY_FEED_KEEP_PREVIOUS, false)
                    ) {
                        val restoredTip = try {
                            (getItems.invoke(result) as? List<*>)?.let { findTipIndex(it) } ?: -1
                        } catch (t: Throwable) {
                            -1
                        }
                        if (restoredTip > 0) {
                            coldStartScrollAt = SystemClock.uptimeMillis()
                            module.logd(
                                Log.INFO, MainModule.TAG,
                                "首页缓存读回「上次浏览」旧块(tip=" + restoredTip + ")，标记冷启动回顶"
                            )
                        }
                        val stripped = stripCachedState(copyLayout, result, getItems, getLastLoaded)
                        if (stripped != null) {
                            module.logd(Log.INFO, MainModule.TAG, "首页缓存裁剪: 读回时去掉「上次浏览」旧块")
                            stripped
                        } else {
                            result
                        }
                    } else {
                        result
                    }
                }
            }
            true
        } catch (t: Throwable) {
            module.logd(Log.WARN, MainModule.TAG, "首页缓存 Hook 失败: " + t)
            false
        }
    }

    private fun installScrollHook(cl: ClassLoader): Boolean {
        return try {
            val controller = Class.forName(CONTROLLER_CLASS, false, cl)
            val attach = findInstanceMethod(controller, "onAttachedToRecyclerView", 1)
            val detach = findInstanceMethod(controller, "onDetachedFromRecyclerView", 1)



            val build = findInstanceMethod(controller, "buildModels", 1) {
                it.parameterTypes[0] == List::class.java
            }
            if (attach == null || build == null) {
                module.logd(Log.WARN, MainModule.TAG, "首页刷新回顶: 未找到 RecyclerView 挂载/buildModels")
                return false
            }
            attach.isAccessible = true
            module.hook(attach).intercept { chain ->
                val result = chain.proceed()
                val ctrl = chain.instanceOrNull
                val rv = chain.arg(0)
                if (ctrl != null && rv != null && isTargetController(ctrl)) {
                    synchronized(controllerRvs) {
                        controllerRvs[ctrl] = WeakReference(rv)
                    }
                }
                result
            }
            if (detach != null) {
                detach.isAccessible = true
                module.hook(detach).intercept { chain ->
                    val ctrl = chain.instanceOrNull
                    if (ctrl != null && isTargetController(ctrl)) {
                        synchronized(controllerRvs) { controllerRvs.remove(ctrl) }
                    }
                    chain.proceed()
                }
            }
            build.isAccessible = true
            module.hook(build).intercept { chain ->
                val result = chain.proceed()
                try {
                    val ctrl = chain.instanceOrNull
                    if (ctrl != null && isTargetController(ctrl) &&
                        module.isEnabled(App.KEY_FEED_KEEP_PREVIOUS, false)
                    ) {
                        val models = chain.arg(0)
                        val rv = synchronized(controllerRvs) { controllerRvs[ctrl]?.get() }
                        if (rv != null) {
                            when {
                                shouldScroll(models) -> scrollToTop(rv, "刷新")
                                consumeColdStartScroll(models) -> scrollToTop(rv, "冷启动", settle = true)
                            }
                        }
                    }
                } catch (t: Throwable) {
                    module.logd(Log.WARN, MainModule.TAG, "首页刷新回顶异常: " + t)
                }
                result
            }
            true
        } catch (t: Throwable) {
            module.logd(Log.WARN, MainModule.TAG, "首页刷新回顶 Hook 失败: " + t)
            false
        }
    }

    private fun shouldScroll(models: Any?): Boolean {
        val pending = pendingScroll ?: return false
        if (SystemClock.uptimeMillis() - pending.at > SCROLL_WINDOW_MS) {
            pendingScroll = null
            return false
        }
        val list = models as? List<*> ?: return false
        if (list === pending.list) {
            pendingScroll = null
            return true
        }
        val tip = findTipIndex(list)


        if (tip >= 0 && tip == pending.newCount) {
            pendingScroll = null
            return true
        }
        return false
    }

    private fun consumeColdStartScroll(models: Any?): Boolean {
        val at = coldStartScrollAt
        if (at == 0L) {
            return false
        }
        if (SystemClock.uptimeMillis() - at > COLD_START_WINDOW_MS) {
            coldStartScrollAt = 0L
            return false
        }
        val list = models as? List<*> ?: return false
        if (list.isEmpty()) {
            return false
        }
        coldStartScrollAt = 0L
        return true
    }

    private fun scrollToTop(rv: Any, reason: String, settle: Boolean = false) {
        coldStartScrollAt = 0L
        val view = rv as? android.view.View ?: return
        view.post {
            scrollToTopOnce(rv, reason)
            if (settle) {
                view.postDelayed({ scrollToTopOnce(rv, reason) }, COLD_START_SETTLE_MS)
            }
        }
    }

    private fun scrollToTopOnce(rv: Any, reason: String) {
        try {
            rv.javaClass.getMethod("scrollToPosition", java.lang.Integer.TYPE).invoke(rv, 0)
            module.logd(Log.INFO, MainModule.TAG, "首页回顶(" + reason + ")，已滚到新内容第一条")
        } catch (t: Throwable) {
            module.logd(Log.WARN, MainModule.TAG, "首页回顶(" + reason + ")调用失败: " + t)
        }
    }

    private fun stripCachedState(
        copyLayout: CopyLayout,
        state: Any,
        getItems: Method,
        getLastLoaded: Method?
    ): Any? {
        val items = getItems.invoke(state) as? List<*> ?: return null
        val tip = findTipIndex(items)
        val end = when {
            tip > 0 -> tip


            items.size > MAX_CACHED_ITEMS -> MAX_CACHED_ITEMS
            else -> return null
        }
        val trimmed = ArrayList(items.subList(0, end))
        if (trimmed.isEmpty()) {
            return null
        }
        return copyStateWith(
            copyLayout, state,
            mapOf(
                copyLayout.lastLoadedIndex to ArrayList<Any>(),
                copyLayout.feedsIndex to trimmed
            ),
            getItems, getLastLoaded, 0
        )
    }

    private fun copyStateWith(
        copyLayout: CopyLayout,
        state: Any,
        fields: Map<Int, Any?>,
        getItems: Method,
        getLastLoaded: Method?,
        expectedOldCount: Int
    ): Any? {
        try {
            val copy = copyLayout.method
            val count = copy.parameterTypes.size
            val maskIndex = copyLayout.fieldCount + 1
            val markerIndex = copyLayout.fieldCount + 2
            if (count != markerIndex + 1) {
                return null
            }
            val args = arrayOfNulls<Any>(count)
            args[0] = state
            for (index in 1..copyLayout.fieldCount) {


                args[index] = when (copy.parameterTypes[index]) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Long.TYPE -> 0L
                    java.lang.Integer.TYPE -> 0
                    else -> null
                }
            }


            var mask = (1 shl copyLayout.fieldCount) - 1
            for ((index, value) in fields) {
                if (index <= 0 || index > copyLayout.fieldCount) {
                    return null
                }
                args[index] = value
                mask = mask and (1 shl (index - 1)).inv()
            }
            args[maskIndex] = mask
            args[markerIndex] = null
            val result = copy.invoke(null, *args) ?: return null


            val resultItems = getItems.invoke(result) as? List<*> ?: return null
            val expectedItems = fields[copyLayout.feedsIndex]
            if (expectedItems != null) {
                if (resultItems !== expectedItems) {
                    module.logd(Log.WARN, MainModule.TAG, "首页 copy 校验失败: feedsFlowList 未按预期替换")
                    return null
                }
            } else {
                val originalItems = getItems.invoke(state) as? List<*>
                if (originalItems != null && resultItems !== originalItems) {
                    module.logd(Log.WARN, MainModule.TAG, "首页 copy 校验失败: feedsFlowList 被意外修改")
                    return null
                }
            }
            if (getLastLoaded != null) {
                val last = getLastLoaded.invoke(result) as? List<*>
                if (last == null) {
                    module.logd(Log.WARN, MainModule.TAG, "首页 copy 校验失败: lastLoadedLinkItemList 为空")
                    return null
                }
                if (last.size != expectedOldCount) {
                    module.logd(Log.WARN, MainModule.TAG, "首页 copy 校验失败: 上次浏览条数=" + last.size)
                    return null
                }
            }
            return result
        } catch (t: Throwable) {
            module.logd(Log.WARN, MainModule.TAG, "首页 copy 调用失败: " + t)
            return null
        }
    }

    private fun previousLinks(
        items: List<*>,
        linkClass: Class<*>,
        linkId: Method?
    ): List<Any> {
        val seen = HashSet<String>()
        val out = ArrayList<Any>(minOf(items.size, MAX_PREVIOUS_ITEMS))
        for (item in items) {
            if (item == null || !linkClass.isInstance(item)) {
                continue
            }
            val id = try {
                linkId?.invoke(item)?.toString()
            } catch (t: Throwable) {
                null
            }
            val key = if (id.isNullOrEmpty()) "@" + System.identityHashCode(item) else id
            if (!seen.add(key)) {
                continue
            }
            out.add(item)
            if (out.size >= MAX_PREVIOUS_ITEMS) {
                break
            }
        }
        return out
    }

    private fun trimAtTip(items: List<*>): List<*> {
        val tip = findTipIndex(items)
        return if (tip >= 0) items.subList(0, tip).toList() else items
    }

    private fun isTargetController(ctrl: Any): Boolean =
        ctrl.javaClass.name == CONTROLLER_CLASS

    private fun findTipIndex(items: List<*>): Int {
        for (index in items.indices) {
            val item = items[index] ?: continue
            if (item.javaClass.name.contains("PreviousReadTip")) {
                return index
            }
        }
        return -1
    }

    private fun findLinkClass(cl: ClassLoader): Class<*>? {
        return try {
            Class.forName(LINK_CLASS, false, cl)
        } catch (t: Throwable) {
            module.logd(Log.WARN, MainModule.TAG, "首页保留上次内容: 未找到链接帖类 " + LINK_CLASS + ": " + t)
            null
        }
    }

    companion object {
        private const val VM_CLASS = "com.max.feature.feeds.viewmodel.RecommendFeedsFlowViewModel"
        private const val UI_STATE_CLASS = "com.max.feature.feeds.uistate.RecommendFeedsFlowUiState"
        private const val LOAD_TYPE_CLASS = "com.max.common.common.datasource.FeedsLoadType"
        private const val LINK_CLASS = "com.max.data.model.feeds.LinkFeedsFlowItemModel"
        private const val CACHE_CLASS = "com.max.common.common.cache.a"
        private const val CONTROLLER_CLASS = "com.max.feature.feeds.view.RecommendFlowRVController"
        private const val MIN_HOST_VERSION = 1138L
        private const val MAX_PREVIOUS_ITEMS = 30
        private const val MAX_CACHED_ITEMS = 300
        private const val SCROLL_WINDOW_MS = 8000L
        private const val COLD_START_WINDOW_MS = 20000L
        private const val COLD_START_SETTLE_MS = 500L





        private fun resolveCopyLayout(uiState: Class<*>, listCls: Class<*>): CopyLayout? {
            val layouts = uiState.declaredMethods.mapNotNull { method ->
                if (method.name != "copy" + "$" + "default" ||
                    !Modifier.isStatic(method.modifiers) ||
                    method.returnType != uiState
                ) {
                    return@mapNotNull null
                }
                val p = method.parameterTypes
                val layout = when {
                    p.size == 21 && p[0] == uiState && p[8] == listCls &&
                        p[14] == listCls && p[19] == java.lang.Integer.TYPE &&
                        p[20] == Any::class.java ->
                        CopyLayout(method, 18, 8, 14)

                    p.size == 26 && p[0] == uiState && p[8] == listCls &&
                        p[19] == listCls && p[24] == java.lang.Integer.TYPE &&
                        p[25] == Any::class.java ->
                        CopyLayout(method, 23, 8, 19)

                    else -> null
                }
                layout?.also { method.isAccessible = true }
            }
            return layouts.singleOrNull()
        }

        private fun findNoArgMethod(clazz: Class<*>, name: String): Method? {
            return try {
                clazz.getMethod(name).apply { isAccessible = true }
            } catch (t: Throwable) {
                null
            }
        }





        private fun findInstanceMethod(
            clazz: Class<*>, name: String, paramCount: Int,
            accept: (Method) -> Boolean = { true }
        ): Method? {
            var current: Class<*>? = clazz
            while (current != null && current != Any::class.java) {
                current.declaredMethods.firstOrNull { method ->
                    method.name == name && !Modifier.isStatic(method.modifiers) &&
                        method.parameterTypes.size == paramCount && accept(method)
                }?.let {
                    it.isAccessible = true
                    return it
                }
                current = current.superclass
            }
            return null
        }
    }
}
