package com.better.heybox.hooks

import android.content.res.Resources
import android.util.Log
import android.view.View
import android.view.ViewTreeObserver
import com.better.heybox.App
import com.better.heybox.MainModule
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap

class MePageCleanHook(private val module: MainModule) {

    init {
        sInstance = this
    }

    fun install(cl: ClassLoader) {
        refresh()
        var hooked = 0
        hooked += hookMainFragment(cl)
        hooked += hookDataFragment(cl)
        module.logd(
            Log.INFO, MainModule.TAG,
            "✔ 我的页精简 Hook 已安装（" + hooked + " 处）" +
                    " | 我的任务=" + onOff(sHideTask) +
                    " 小程序=" + onOff(sHideMiniprogram) +
                    " 黑盒商城=" + onOff(sHideMall) +
                    " 游戏平台卡=" + onOff(sHideGameCard) +
                    " Steam 绑定卡=" + onOff(sHideBind) +
                    " 心愿单/评分=" + onOff(sHideWishlist) +
                    " 头部统计=" + onOff(sHideStats) +
                    " 头部杂项=" + onOff(sHideHead)
        )
    }

    private fun hookMainFragment(cl: ClassLoader): Int {
        var hooked = 0
        val fragment = try {
            Class.forName(MAIN_FRAGMENT, false, cl)
        } catch (t: Throwable) {
            module.logd(Log.ERROR, MainModule.TAG, "我的页精简：未找到 " + MAIN_FRAGMENT)
            return 0
        }
        try {
            val getView = fragment.getMethod("getView")
            val onResume = fragment.getDeclaredMethod("onResume")
            module.hook(onResume).intercept { chain ->
                val result = chain.proceed()
                try {
                    val view = getView.invoke(chain.instanceOrNull)
                    if (view is View) {
                        applyMain(view)
                    }
                } catch (ignored: Throwable) {
                }
                result
            }
            hooked++
        } catch (t: Throwable) {
            module.logd(Log.WARN, MainModule.TAG, "我的页精简：onResume Hook 失败: " + t)
        }
        return hooked
    }

    private fun hookDataFragment(cl: ClassLoader): Int {
        var hooked = 0
        val fragment = try {
            Class.forName(DATA_FRAGMENT, false, cl)
        } catch (t: Throwable) {
            module.logd(Log.ERROR, MainModule.TAG, "我的页精简：未找到 " + DATA_FRAGMENT)
            return 0
        }
        try {
            val onViewCreated = fragment.getDeclaredMethod(
                "onViewCreated", View::class.java, android.os.Bundle::class.java
            )
            module.hook(onViewCreated).intercept { chain ->
                val result = chain.proceed()
                try {
                    val view = chain.args[0]
                    if (view is View) {
                        applyData(view)
                    }
                } catch (ignored: Throwable) {
                }
                result
            }
            hooked++
        } catch (t: Throwable) {
            module.logd(Log.WARN, MainModule.TAG, "我的页精简：onViewCreated Hook 失败: " + t)
        }
        return hooked
    }

    companion object {
        private const val MAIN_FRAGMENT = "com.max.xiaoheihe.module.account.MehomefragmentV2"
        private const val DATA_FRAGMENT = "com.max.xiaoheihe.module.account.MeHomeFragmentx"

        private val IDS_TASK = arrayOf("vg_menu_task_v2", "vg_menu_task")
        private val IDS_MINIPROGRAM = arrayOf("vg_menu_miniprogram")
        private val IDS_MALL = arrayOf("vg_menu_mall_v2", "vg_menu_mall")
        private val IDS_PLATFORM = arrayOf("vg_game_card")
        private val IDS_BIND = arrayOf("vg_binding_fragment")
        private val IDS_WISHLIST = arrayOf("vg_heybox_filter", "rv", "vg_empty")
        private val IDS_STATS = arrayOf("vg_bbs_info")
        private val IDS_HEAD = arrayOf(
            "vg_person_award",
            "rl_me_home_fragment_level",
            "tv_signature",
            "vg_theme_background"
        )

        @Volatile private var sInstance: MePageCleanHook? = null
        @Volatile private var sHideTask = false
        @Volatile private var sHideMiniprogram = false
        @Volatile private var sHideMall = false
        @Volatile private var sHideGameCard = false
        @Volatile private var sHideBind = false
        @Volatile private var sHideWishlist = false
        @Volatile private var sHideStats = false
        @Volatile private var sHideHead = false

        private val sSeenMain: MutableMap<View, Boolean> =
            Collections.synchronizedMap(WeakHashMap())
        private val sSeenData: MutableMap<View, Boolean> =
            Collections.synchronizedMap(WeakHashMap())
        private val sWatching: MutableMap<View, Boolean> =
            Collections.synchronizedMap(WeakHashMap())
        private val sOriginal: MutableMap<View, Int> =
            Collections.synchronizedMap(WeakHashMap())
        private val sIds = ConcurrentHashMap<String, Int>()
        private val sMissing = ConcurrentHashMap.newKeySet<String>()
        private val sNotFound = ConcurrentHashMap.newKeySet<String>()

        @JvmStatic
        fun refresh() {
            val instance = sInstance ?: return
            val m = instance.module
            sHideTask = m.isEnabled(App.KEY_ME_HIDE_TASK, false)
            sHideMiniprogram = m.isEnabled(App.KEY_ME_HIDE_MINIPROGRAM, false)
            sHideMall = m.isEnabled(App.KEY_ME_HIDE_MALL, false)
            sHideGameCard = m.isEnabled(App.KEY_ME_HIDE_GAME_CARD, false)
            sHideBind = m.isEnabled(App.KEY_ME_HIDE_BIND, false)
            sHideWishlist = m.isEnabled(App.KEY_ME_HIDE_WISHLIST, false)
            sHideStats = m.isEnabled(App.KEY_ME_HIDE_STATS, false)
            sHideHead = m.isEnabled(App.KEY_ME_HIDE_HEAD, false)
            for (root in ArrayList(sSeenMain.keys)) {
                try {
                    applyMain(root)
                } catch (ignored: Throwable) {
                }
            }
            for (root in ArrayList(sSeenData.keys)) {
                try {
                    applyData(root)
                } catch (ignored: Throwable) {
                }
            }
        }

        private fun onOff(enabled: Boolean): String = if (enabled) "隐藏" else "保留"

        private fun anyDataEnabled(): Boolean =
            sHideTask || sHideMiniprogram || sHideMall ||
                    sHideGameCard || sHideBind || sHideWishlist

        private fun anyMainEnabled(): Boolean = sHideStats || sHideHead

        private fun applyMain(root: View?): Boolean {
            if (root == null) {
                return false
            }
            sSeenMain.put(root, true)
            var changed = false
            changed = changed or applyGroup(root, sHideStats, "头部统计", IDS_STATS)
            changed = changed or applyGroup(root, sHideHead, "头部杂项", IDS_HEAD)
            if (anyMainEnabled()) {
                watch(root, true)
            }
            return changed
        }

        private fun applyData(root: View?): Boolean {
            if (root == null) {
                return false
            }
            sSeenData.put(root, true)
            var changed = false
            changed = changed or applyGroup(root, sHideTask, "我的任务", IDS_TASK)
            changed = changed or applyGroup(root, sHideMiniprogram, "小程序", IDS_MINIPROGRAM)
            changed = changed or applyGroup(root, sHideMall, "黑盒商城", IDS_MALL)
            changed = changed or applyGroup(root, sHideGameCard, "游戏平台卡", IDS_PLATFORM)
            changed = changed or applyGroup(root, sHideBind, "Steam 绑定卡", IDS_BIND)
            changed = changed or applyGroup(root, sHideWishlist, "心愿单/评分", IDS_WISHLIST)
            if (anyDataEnabled()) {
                watch(root, false)
            }
            return changed
        }

        private fun applyGroup(root: View, hide: Boolean, label: String, names: Array<String>): Boolean {
            var changed = false
            var found = false
            for (name in names) {
                val id = idOf(root, name)
                if (id == 0) {
                    continue
                }
                val view = root.findViewById<View>(id) ?: continue
                found = true
                changed = changed or if (hide) hideView(view, label, name) else restore(view)
            }
            if (hide && !found && sNotFound.add(label)) {
                sInstance?.module?.logd(
                    Log.WARN, MainModule.TAG,
                    "我的页精简：本页未找到 " + label + " 的目标视图，跳过"
                )
            }
            return changed
        }

        private fun hideView(view: View, label: String, name: String): Boolean {
            if (view.visibility == View.GONE) {
                return false
            }
            if (!sOriginal.containsKey(view)) {
                sOriginal[view] = view.visibility
            }
            view.visibility = View.GONE
            sInstance?.module?.logd(Log.INFO, MainModule.TAG, "我的页精简：隐藏" + label + " (" + name + ")")
            return true
        }

        private fun restore(view: View): Boolean {
            val original = sOriginal.remove(view) ?: return false
            if (view.visibility == original) {
                return false
            }
            view.visibility = original
            return true
        }

        private fun watch(root: View, main: Boolean) {
            if (sWatching.put(root, true) != null) {
                return
            }
            try {
                root.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                    override fun onPreDraw(): Boolean {
                        try {
                            val enabled = if (main) anyMainEnabled() else anyDataEnabled()
                            if (!enabled || !root.isAttachedToWindow) {
                                sWatching.remove(root)
                                val observer = root.viewTreeObserver
                                if (observer != null && observer.isAlive) {
                                    observer.removeOnPreDrawListener(this)
                                }
                                return true
                            }
                            return !if (main) applyMain(root) else applyData(root)
                        } catch (ignored: Throwable) {
                            return true
                        }
                    }
                })
            } catch (t: Throwable) {
                sWatching.remove(root)
                sInstance?.module?.logd(Log.WARN, MainModule.TAG, "我的页精简：挂绘制监听失败: " + t)
            }
        }

        private fun idOf(root: View, name: String): Int {
            sIds[name]?.let { return it }
            var id = 0
            try {
                val context = root.context
                val resources: Resources? = context?.resources
                if (resources != null) {
                    id = resources.getIdentifier(name, "id", context.packageName)
                    if (id == 0) {
                        id = resources.getIdentifier(name, "id", MainModule.TARGET_PKG)
                    }
                }
            } catch (ignored: Throwable) {
            }
            if (id == 0) {
                sIds[name] = 0
                if (sMissing.add(name)) {
                    sInstance?.module?.logd(
                        Log.WARN, MainModule.TAG,
                        "我的页精简：当前版本没有资源 " + name + "，跳过"
                    )
                }
                return 0
            }
            sIds[name] = id
            return id
        }
    }
}
