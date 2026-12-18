package com.better.heybox.hooks

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import com.better.heybox.MainModule
import java.lang.ref.WeakReference

internal object ScreenshotPageEvents {
    private const val TAG = "ScreenshotPageEvents"

    private const val POST_COMMENT =
        "com.max.xiaoheihe.module.bbs.post.ui.fragments.PostCommentFragment"
    private const val POST_COMMENT_V2 =
        "com.max.xiaoheihe.module.bbs.post.ui.fragments.v2.PostCommentFragmentV2"
    private const val BASE_POST_PAGE =
        "com.max.xiaoheihe.module.littleprogram.base.BasePostPageFragment"

    private val installLock = Any()
    private val installed = HashSet<String>()

    @Volatile
    private var callback: ((Activity, View, Boolean) -> Unit)? = null

    private val hosts = listOf(
        Host(
            POST_COMMENT,
            listOf(
                LifecycleEvent("onResume", active = true, afterProceed = true),
                LifecycleEvent("onPause", active = false, afterProceed = false),
                LifecycleEvent("onDestroyView", active = false, afterProceed = false)
            )
        ),
        Host(
            POST_COMMENT_V2,
            listOf(
                LifecycleEvent("onResume", active = true, afterProceed = true),
                LifecycleEvent("onPause", active = false, afterProceed = false),
                LifecycleEvent("onDestroyView", active = false, afterProceed = false)
            )
        ),
        Host(
            BASE_POST_PAGE,
            listOf(
                LifecycleEvent("onResume", active = true, afterProceed = true),
                LifecycleEvent("onStop", active = false, afterProceed = false)
            )
        )
    )

    private data class LifecycleEvent(
        val methodName: String,
        val active: Boolean,
        val afterProceed: Boolean
    )

    private data class Host(val className: String, val events: List<LifecycleEvent>)

    fun install(
        module: MainModule,
        classLoader: ClassLoader,
        callback: (Activity, View, Boolean) -> Unit
    ) {
        synchronized(installLock) {
            this.callback = callback
            for (host in hosts) {
                val clazz = try {
                    Class.forName(host.className, false, classLoader)
                } catch (missing: Throwable) {
                    logSafely(module, Log.INFO, "跳过不可用的页面生命周期: ${host.className}", missing)
                    continue
                }
                for (event in host.events) {
                    installEvent(module, clazz, host.className, event)
                }
            }
        }
    }

    private fun installEvent(
        module: MainModule,
        clazz: Class<*>,
        className: String,
        event: LifecycleEvent
    ) {
        val key = className + "#" + event.methodName
        if (!installed.add(key)) return
        try {
            val method = clazz.getDeclaredMethod(event.methodName)
            module.hook(method).intercept { chain ->
                if (event.afterProceed) {
                    val result = chain.proceed()
                    dispatchFragment(module, chain.instanceOrNull, event.active)
                    result
                } else {
                    dispatchFragment(module, chain.instanceOrNull, event.active)
                    chain.proceed()
                }
            }
        } catch (failure: Throwable) {
            installed.remove(key)
            logSafely(module, Log.WARN, "页面生命周期 Hook 安装失败: $key", failure)
        }
    }

    private fun dispatchFragment(module: MainModule, fragment: Any?, active: Boolean) {
        if (fragment == null) return
        try {
            val fragmentClass = fragment.javaClass
            val activity = fragmentClass.getMethod("getActivity")
                .invoke(fragment) as? Activity ?: return
            val root = fragmentClass.getMethod("getView")
                .invoke(fragment) as? View ?: return
            val current = callback ?: return
            val mainLooper = Looper.getMainLooper()
            if (Looper.myLooper() == mainLooper) {
                invokeSafely(module, current, activity, root, active)
            } else {
                val activityRef = WeakReference(activity)
                val rootRef = WeakReference(root)
                try {
                    Handler(mainLooper).post {
                        val liveActivity = activityRef.get() ?: return@post
                        val liveRoot = rootRef.get() ?: return@post
                        val latest = callback ?: return@post
                        invokeSafely(module, latest, liveActivity, liveRoot, active)
                    }
                } catch (failure: Throwable) {
                    logSafely(module, Log.WARN, "页面生命周期主线程派发失败", failure)
                }
            }
        } catch (failure: Throwable) {
            logSafely(module, Log.WARN, "读取页面生命周期根视图失败", failure)
        }
    }

    private fun invokeSafely(
        module: MainModule,
        callback: (Activity, View, Boolean) -> Unit,
        activity: Activity,
        root: View,
        active: Boolean
    ) {
        try {
            callback(activity, root, active)
        } catch (failure: Throwable) {
            logSafely(module, Log.WARN, "页面生命周期回调失败", failure)
        }
    }

    private fun logSafely(module: MainModule, level: Int, message: String, failure: Throwable) {
        try {
            module.logd(level, TAG, message, failure)
        } catch (_: Throwable) {
        }
    }
}

