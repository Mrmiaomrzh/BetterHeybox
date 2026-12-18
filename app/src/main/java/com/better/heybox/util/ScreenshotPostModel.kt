package com.better.heybox.util

import android.app.Activity
import android.content.Context
import android.util.Log
import com.better.heybox.DexKit
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

internal object ScreenshotPostModel {
    private const val TAG = "BetterHeybox"
    private const val CACHE = "screenshot.post.getters.v1"
    private const val PAGE = "com.max.xiaoheihe.module.bbs.post.ui.activitys.v2.BasePostPageActivityV2"
    private const val VM = "com.max.feature.community.viewmodel.LinkPostDetailVM"
    private const val MODEL = "com.max.data.model.community.CommunityLinkPostModel"

    private data class Getters(val vm: Method, val model: Method)

    @Volatile private var getters: Getters? = null
    private val started = AtomicBoolean()

    fun warmUp(activity: Activity) {
        val context = activity.applicationContext ?: return
        val loader = activity.classLoader
        if (!started.compareAndSet(false, true)) return
        thread(name = "bhx-post-getters", isDaemon = true) {
            try {
                val names = DexKit.read(context, CACHE)?.split('\n')
                if (names != null) {
                    val cached = if (names.size == 2) reflect(loader, names[0], names[1]) else null
                    if (cached != null) {
                        getters = cached
                        Log.i(TAG, "截图帖子模型 DexKit 缓存命中")
                        return@thread
                    }
                    DexKit.drop(context, CACHE)
                }
                val scanned = scan(context, loader)
                val found = scanned ?: reflect(loader) ?: run {
                    Log.w(TAG, "截图帖子模型未找到唯一匹配方法")
                    return@thread
                }
                Log.i(TAG, if (scanned != null) "截图帖子模型 DexKit 扫描成功" else "截图帖子模型反射回退")
                getters = found
                DexKit.write(context, CACHE, "${found.vm.name}\n${found.model.name}")
            } catch (t: Throwable) {
                Log.w(TAG, "帖子模型预热失败，使用反射: ${t.javaClass.simpleName}")
            }
        }
    }

    fun read(activity: Activity): Any? {
        return try {
            val chain = getters ?: reflect(activity.classLoader)?.also { getters = it } ?: return null
            if (!chain.vm.declaringClass.isInstance(activity)) return null
            val vm = chain.vm.invoke(activity) ?: return null
            chain.model.invoke(vm)
        } catch (t: Throwable) {
            Log.w(TAG, "读取帖子模型失败: ${t.javaClass.simpleName}")
            null
        }
    }

    private fun scan(context: Context, loader: ClassLoader): Getters? {
        return try {
            val apk = DexKit.apkPath(context, loader) ?: return null
            DexKit.scan(apk, loader) lookup@{ scanner ->
                val vm = select(scanner.noArgMethods(PAGE, VM), PAGE, VM, "u5") ?: return@lookup null
                val model = select(scanner.noArgMethods(VM, MODEL), VM, MODEL, "Z") ?: return@lookup null
                Getters(vm, model)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "帖子模型 DexKit 不可用，使用反射: ${t.javaClass.simpleName}")
            null
        }
    }

    private fun reflect(loader: ClassLoader, vmName: String? = null, modelName: String? = null): Getters? {
        return try {
            val page = Class.forName(PAGE, false, loader)
            val vm = lookup(page, VM, vmName, "u5") ?: return null
            val model = lookup(vm.returnType, MODEL, modelName, "Z") ?: return null
            Getters(vm, model)
        } catch (_: Throwable) {
            null
        }
    }

    private fun lookup(owner: Class<*>, result: String, cached: String?, known: String): Method? {
        val name = cached ?: known
        val named = try {
            owner.getDeclaredMethod(name)
        } catch (_: NoSuchMethodException) {
            null
        }
        if (named != null) {
            select(listOf(named), owner.name, result, name)?.let { return it }
        }
        if (cached != null) return null
        return select(owner.declaredMethods.asList(), owner.name, result, known)
    }

    internal fun select(methods: List<Method>, owner: String, result: String, preferred: String): Method? {
        val matches = methods.filter {
            it.declaringClass.name == owner && it.returnType.name == result && it.parameterTypes.isEmpty() &&
                !Modifier.isStatic(it.modifiers) && !Modifier.isAbstract(it.modifiers) &&
                !it.isBridge && !it.isSynthetic
        }
        val method = matches.singleOrNull() ?: matches.singleOrNull { it.name == preferred } ?: return null
        method.isAccessible = true
        return method
    }
}
