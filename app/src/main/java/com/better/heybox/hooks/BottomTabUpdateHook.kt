package com.better.heybox.hooks

import android.util.Log
import com.better.heybox.App
import com.better.heybox.HeyboxBuilds
import com.better.heybox.MainModule
import java.lang.reflect.Method

class BottomTabUpdateHook(private val module: MainModule) {

    private val TAB_LIST_CLASSES = arrayOf(
        "com.max.xiaoheihe.utils.f1",
        "com.max.xiaoheihe.utils.z0"
    )

    fun install(cl: ClassLoader) {
        val context = App.resolveAppContext()
        if (!HeyboxBuilds.isVerified(context)) {
            module.logd(
                Log.WARN, MainModule.TAG,
                "禁止底栏热更新：仅支持小黑盒 " + HeyboxBuilds.describe() + "，已跳过"
            )
            return
        }
        val targets = try {
            val tips = Class.forName("com.max.xiaoheihe.module.account.utils.TipsStateManager", false, cl)
            listOf(
                findTabUpdate(cl),
                find(tips, "k", emptyList(), "AppTabsObj"),
                find(tips, "l", emptyList(), "AppTabsObj")
            )
        } catch (t: Throwable) {
            module.logd(Log.WARN, MainModule.TAG, "禁止底栏热更新：定位目标失败", t)
            return
        }
        if (targets.any { it == null }) {
            module.logd(Log.WARN, MainModule.TAG, "禁止底栏热更新：目标方法签名不匹配，已跳过")
            return
        }
        for (method in targets.filterNotNull()) {
            module.hook(method).intercept { chain ->
                if (module.isEnabled(App.KEY_BLOCK_BOTTOM_TAB_UPDATE, false)) null else chain.proceed()
            }
        }
        module.logd(Log.INFO, MainModule.TAG, "✔ 底栏策略和图标更新拦截已安装")
    }

    private fun findTabUpdate(cl: ClassLoader): Method? {
        try {
            val tabManager = Class.forName("com.max.xiaoheihe.utils.TabManager", false, cl)
            find(
                tabManager,
                "Q",
                listOf(
                    "java.lang.String",
                    "java.lang.String",
                    "com.max.xiaoheihe.bean.account.tab.TabListObj",
                    "com.max.xiaoheihe.bean.account.tab.TabListObj"
                ),
                "TabListObj"
            )?.let { return it }
        } catch (_: Throwable) {
        }
        for (name in TAB_LIST_CLASSES) {
            val tabs = try {
                Class.forName(name, false, cl)
            } catch (t: Throwable) {
                continue
            }
            find(tabs, "W", listOf("java.lang.String", "java.lang.String"), "TabListObj")
                ?.let { return it }
        }
        return null
    }

    private fun find(clazz: Class<*>, name: String, prefix: List<String>, lastType: String): Method? {
        val matches = clazz.declaredMethods.filter { method ->
            val types = method.parameterTypes
            method.name == name && method.returnType == Void.TYPE &&
                types.size == prefix.size + 1 &&
                prefix.indices.all { types[it].name == prefix[it] } &&
                types.last().simpleName == lastType
        }
        return matches.singleOrNull()?.apply { isAccessible = true }
    }
}
