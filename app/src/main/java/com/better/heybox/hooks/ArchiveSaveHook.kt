package com.better.heybox.hooks

import android.app.Activity
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import com.better.heybox.App
import com.better.heybox.MainModule
import com.better.heybox.ThemeUtils
import com.better.heybox.archive.ArchiveFetcher
import com.better.heybox.archive.ArchiveCapture
import com.better.heybox.archive.ArchiveStore
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

class ArchiveSaveHook(private val module: MainModule) {

    private val handler = Handler(Looper.getMainLooper())

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "bhx-archive").apply { isDaemon = true }
    }

    @Volatile
    private var button: TextView? = null

    private var host = WeakReference<Activity>(null)

    @Volatile
    private var busy = false

    @Volatile
    private var captureSuspended = false

    private val autoSaved = HashSet<String>()

    fun install(classLoader: ClassLoader) {
        current = WeakReference(this)
        try {
            module.hook(Activity::class.java.getDeclaredMethod("onResume")).intercept { chain ->
                val result = chain.proceed()
                val activity = chain.instanceOrNull as? Activity
                if (activity != null && activity.packageName == MainModule.TARGET_PKG) {
                    handler.post { attach(activity) }
                }
                result
            }
            module.logd(Log.INFO, MainModule.TAG, "✔ 帖子存档入口已安装")
            ArchiveCapture.install(module, classLoader)
        } catch (t: Throwable) {
            module.logd(Log.WARN, MainModule.TAG, "帖子存档入口安装失败: " + t)
        }
    }

    private fun attach(activity: Activity) {
        val manual = module.isEnabled(App.KEY_ARCHIVE_BUTTON, false)
        val auto = module.isEnabled(App.KEY_ARCHIVE_AUTO, false)
        if (!manual && !auto) {
            remove()
            return
        }
        if (activity !== host.get()) remove()
        host = WeakReference(activity)
        val linkId = resolveLinkId(activity)
        if (linkId == null) {
            remove()
            module.logd(Log.INFO, MainModule.TAG, "存档：未识别到帖子页 " + activity.javaClass.name)
            return
        }
        module.logd(Log.INFO, MainModule.TAG, "存档：帖子页 " + activity.javaClass.simpleName + " link_id=" + linkId)
        if (manual) ensureButton(activity, linkId)
        if (auto) scheduleAutoSave(activity, linkId)
    }

    private fun scheduleAutoSave(activity: Activity, linkId: String) {
        if (!autoSaved.add(linkId)) return
        val context = activity.applicationContext
        handler.postDelayed({
            if (!busy) doSave(context, linkId, null)
        }, 4000L)
    }

    private fun ensureButton(activity: Activity, linkId: String) {
        val content = activity.findViewById<View>(android.R.id.content) as? FrameLayout ?: return
        val existing = button
        if (existing != null && existing.parent === content) {
            existing.tag = linkId
            existing.visibility = if (captureSuspended) View.GONE else View.VISIBLE
            return
        }
        remove()
        val view = TextView(activity).apply {
            text = "存档"
            textSize = 13f
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
            setPadding(ThemeUtils.dp(activity, 12f), ThemeUtils.dp(activity, 8f),
                ThemeUtils.dp(activity, 12f), ThemeUtils.dp(activity, 8f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = ThemeUtils.dp(activity, 20f).toFloat()
                setColor(if (ThemeUtils.isDarkTheme(activity)) 0xE6333338.toInt() else 0xE61F2937.toInt())
                setStroke(ThemeUtils.dp(activity, 1f), 0x55FFFFFF)
            }
            alpha = 0.92f
            elevation = ThemeUtils.dp(activity, 4f).toFloat()
            tag = linkId
            setOnClickListener { onSaveClick(linkId, this) }
        }
        val params = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        )
        params.gravity = Gravity.BOTTOM or Gravity.END
        params.rightMargin = ThemeUtils.dp(activity, 14f)
        params.bottomMargin = ThemeUtils.dp(activity, 96f)
        content.addView(view, params)
        button = view
        if (captureSuspended) view.visibility = View.GONE
        view.post {
            module.logd(Log.INFO, MainModule.TAG, "存档：按钮就位 bounds=" + view.left + "," + view.top
                + " 父=" + view.parent?.javaClass?.simpleName + " 点击性=" + view.isClickable)
        }
    }

    private fun onSaveClick(linkId: String, view: TextView) {
        module.logd(Log.INFO, MainModule.TAG, "存档：点击 link_id=" + linkId)
        if (busy) {
            toast("正在存档，请稍候")
            return
        }
        doSave(view.context.applicationContext, linkId, view)
    }

    private fun doSave(context: android.content.Context, linkId: String, view: TextView?) {
        if (busy) return
        busy = true
        if (view != null) view.text = "存档中"
        executor.execute {
            val post = try {
                ArchiveFetcher.save(context, linkId) { step ->
                    handler.post { if (view != null) view.text = step.take(6) }
                }
            } catch (t: Throwable) {
                module.logd(Log.WARN, MainModule.TAG, "存档失败: " + t)
                null
            }
            if (post != null) {
                try {
                    ArchiveStore.cleanup(context, module.archiveMaxBytes())
                } catch (t: Throwable) {
                    module.logd(Log.WARN, MainModule.TAG, "存档清理失败: " + t)
                }
            }
            handler.post {
                busy = false
                if (post == null) {
                    if (view != null) view.text = "存档"
                    toast("存档失败，详见日志")
                } else {
                    if (view != null) view.text = "存档"
                    toast("已存档：" + post.blocks.size + " 块 / " + post.comments.size + " 楼 / " + post.localImages.size + " 图")
                }
            }
        }
    }

    private fun toast(text: String) {
        handler.post {
            val activity = host.get() ?: return@post
            Toast.makeText(activity, text, Toast.LENGTH_SHORT).show()
        }
    }

    private fun remove() {
        button?.let { (it.parent as? ViewGroup)?.removeView(it) }
        button = null
    }

    private fun setCaptureSuspended(suspended: Boolean) {
        captureSuspended = suspended
        button?.visibility = if (suspended) View.GONE else View.VISIBLE
    }

    private fun resolveLinkId(activity: Activity): String? {
        if (!isPostPage(activity)) return null
        intentLinkId(activity.intent)?.let { return it }
        try {
            val cls: Class<*>? = activity.javaClass
            for (name in LINK_GETTERS) {
                val m = try { cls?.getMethod(name) } catch (t: Throwable) { null } ?: continue
                val value = try { m.invoke(activity) } catch (t: Throwable) { null } ?: continue
                val text = value.toString().trim()
                if (text.isNotEmpty() && text.all { it.isDigit() }) return text
            }
        } catch (ignored: Throwable) {
        }
        return null
    }

    private fun intentLinkId(intent: Intent?): String? {
        if (intent == null) return null
        try {
            val data = intent.data
            if (data != null) {
                for (key in arrayOf("link_id", "linkid", "linkId")) {
                    val v = data.getQueryParameter(key)
                    if (!v.isNullOrBlank()) return v
                }
            }
        } catch (ignored: Throwable) {
        }
        val extras = try { intent.extras } catch (t: Throwable) { null } ?: return null
        for (key in extras.keySet()) {
            val lower = key.lowercase()
            if (!lower.contains("link")) continue
            if (!lower.contains("id")) continue
            val value = extras.get(key) ?: continue
            val text = value.toString().trim()
            if (text.isNotEmpty() && text.all { it.isDigit() }) return text
        }
        return null
    }

    private fun isPostPage(activity: Activity): Boolean {
        val name = activity.javaClass.name
        if (name.endsWith(".WebNewsPostPageActivityV2")) return true
        return POST_PAGE_MARKERS.any { name.contains(it) }
    }

    companion object {
        private var current = WeakReference<ArchiveSaveHook>(null)

        @JvmStatic
        fun suspendForCapture() {
            current.get()?.setCaptureSuspended(true)
        }

        @JvmStatic
        fun resumeAfterCapture() {
            current.get()?.setCaptureSuspended(false)
        }

        private val POST_PAGE_MARKERS = arrayOf(
            "BasePostPageActivity",
            "PostDetailActivity",
            "PostPageActivity",
            "LittleProgramPostPage",
        )

        private val LINK_GETTERS = arrayOf(
            "getLinkId", "getLinkid", "getLinkID", "getPid", "getPostId",
        )
    }
}
