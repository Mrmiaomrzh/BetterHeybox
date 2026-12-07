package com.better.heybox.hooks

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import com.better.heybox.App
import com.better.heybox.HeyboxDialogs
import com.better.heybox.HeyboxPrefs
import com.better.heybox.MainModule
import com.better.heybox.util.ScreenshotCleanupHelper
import com.better.heybox.util.ScreenshotDecor
import com.better.heybox.util.ScreenshotDecorResolver
import com.better.heybox.util.ScreenshotExporter
import com.better.heybox.util.ScreenshotRenderer
import com.better.heybox.util.ScreenshotUnit
import com.better.heybox.util.ShareLinkHolder
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ShareCardDecorHook(private val module: MainModule) {

    fun install(cl: ClassLoader) {
        try {
            val manager = Class.forName("com.max.common.common.share.ShareViewManager", false, cl)
            val render = manager.getDeclaredMethod(
                "f",
                Context::class.java,
                View::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType
            )
            module.hook(render).intercept { chain ->
                val context = chain.arg(0) as? Context
                val view = chain.arg(1) as? View
                if (context != null && view != null &&
                    module.isEnabled(App.KEY_SHARE_CARD_DECOR, false) &&
                    (view.findViewById<View>(ID_TV_COMMENT) != null ||
                            CommentCopyHook.recordedCommentForSharePanel() != null)
                ) {
                    val replaced = try {
                        renderOwnCard(context, view)
                    } catch (t: Throwable) {
                        module.logd(Log.WARN, MainModule.TAG, "分享卡替换失败，回退内置样式: " + t)
                        null
                    }
                    if (replaced != null) {
                        module.logd(
                            Log.INFO, MainModule.TAG,
                            "分享卡已替换为单条评论样式: " + replaced.name
                        )
                        return@intercept replaced
                    }
                }
                chain.proceed()
            }
            installSaveHook(cl)
            module.logd(Log.INFO, MainModule.TAG, "✔ 分享卡美化 Hook 已安装: ShareViewManager.f")
        } catch (t: Throwable) {
            module.logd(Log.WARN, MainModule.TAG, "分享卡美化 Hook 安装失败: " + t)
        }
    }

    private fun renderOwnCard(context: Context, card: View): File? {
        val comment = CommentCopyHook.recordedCommentForSharePanel() ?: return null
        val target = preferredTarget(comment)
        val bitmap = renderTarget(context, target, target !== comment) ?: return null
        val activity = context as? Activity
        val decor = buildFooterDecor(activity)
        var out = bitmap
        if (decor != null) {
            out = ScreenshotExporter.appendShareFooter(out, context, decor)
        }
        if (module.isEnabled(App.KEY_SHARE_CARD_WATERMARK, false)) {
            drawWatermark(out)
        }
        val file = File(context.cacheDir, "heybox_sharecard_" + System.currentTimeMillis() + ".png")
        FileOutputStream(file).use { stream ->
            out.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
        module.logd(
            Log.INFO, MainModule.TAG,
            "分享卡单条评论已渲染: " + out.width + "x" + out.height +
                " url=" + (decor?.shareUrl ?: "-") + " card=" + card.javaClass.simpleName
        )
        return file
    }

    private fun preferredTarget(comment: View): View {
        if (!module.isEnabled(App.KEY_SHARE_CARD_SUB_MAIN_ONLY, false)) {
            return comment
        }
        val main = mainCommentOf(comment) ?: return comment
        module.logd(Log.INFO, MainModule.TAG, "分享卡楼中楼：按设置直取主评论")
        return main
    }

    private fun mainCommentOf(comment: View): View? {
        val fresh = CommentCopyHook.recordedCommentForSharePanel() === comment
        if (fresh) {
            CommentCopyHook.recordedMainComment()?.let { return it }
        }
        if (findAncestorByName(comment, "vg_main_comment") != null) {
            return null
        }
        val block = blockOf(comment) ?: return null
        return findDescendantByName(block, "vg_main_comment")
    }

    private fun blockOf(comment: View): View? {
        if (CommentCopyHook.recordedCommentForSharePanel() === comment) {
            CommentCopyHook.recordedCommentBlock()?.let { return it }
        }
        return findAncestorByName(comment, "vg_comments_detail")
    }

    private fun renderTarget(context: Context, target: View, direct: Boolean = false): Bitmap? {
        val cleanup = ScreenshotCleanupHelper()
        val unitView = if (direct) target else ScreenshotUnit.resolve(target)?.view ?: return null
        var hideLevel = false
        var hideTime = false
        var hideLike = false
        var hideBadge = false
        var hideFrame = false
        var hiddenCount = 0
        hideLevel = module.isEnabled(App.KEY_SHARE_CARD_HIDE_LEVEL, false)
        hideTime = module.isEnabled(App.KEY_SHARE_CARD_HIDE_TIME, false)
        hideLike = module.isEnabled(App.KEY_SHARE_CARD_HIDE_LIKE, false)
        hideBadge = module.isEnabled(App.KEY_SHARE_CARD_HIDE_BADGE, false)
        hideFrame = module.isEnabled(App.KEY_SHARE_CARD_HIDE_AVATAR_FRAME, false)
        val bitmap = runOnMainGet<Bitmap?>(10_000) {
            hiddenCount = cleanup.hideShareCardExtras(
                unitView, hideLevel, hideTime, hideLike, hideBadge, hideFrame
            )
            try {
                ScreenshotRenderer.captureUnit(unitView, Color.WHITE)
            } finally {
                cleanup.restore()
            }
        }
        if (hiddenCount > 0) {
            module.logd(
                Log.DEBUG, MainModule.TAG,
                "分享卡已隐藏信息: 等级=" + hideLevel + " 时间地区=" + hideTime +
                    " 点赞=" + hideLike + " 角标=" + hideBadge +
                    " 头像框=" + hideFrame + " 共 " + hiddenCount + " 处"
            )
        }
        return bitmap
    }

    private fun installSaveHook(cl: ClassLoader) {
        try {
            val dispatcher = Class.forName("com.max.common.common.share.ShareChannelDispatcher", false, cl)
            var target: java.lang.reflect.Method? = null
            for (method in dispatcher.declaredMethods) {
                if (method.name == "e" && method.parameterCount == 3 &&
                    method.parameterTypes[2].name.endsWith("BaseActionModel")
                ) {
                    target = method
                    break
                }
            }
            if (target == null) {
                module.logd(Log.WARN, MainModule.TAG, "分享卡保存拦截未找到 ShareChannelDispatcher#e")
                return
            }
            val saveMethod = target ?: return
            saveMethod.isAccessible = true
            module.hook(saveMethod).intercept { chain ->
                val action = chain.arg(1)
                val tag = action?.let {
                    try {
                        it::class.java.getMethod("getActionTag").invoke(it) as? String
                    } catch (t: Throwable) {
                        null
                    }
                }
                if (tag != "SaveToDevice" || !module.isEnabled(App.KEY_SHARE_CARD_DECOR, false)) {
                    return@intercept chain.proceed()
                }
                val context = chain.arg(0) as? Context ?: return@intercept chain.proceed()
                val comment = CommentCopyHook.recordedCommentForSharePanel()
                    ?: return@intercept chain.proceed()
                val main = mainCommentOf(comment) ?: return@intercept chain.proceed()
                if (module.isEnabled(App.KEY_SHARE_CARD_SUB_MAIN_ONLY, false)) {
                    saveScope(context, main, true)
                    return@intercept null
                }
                Handler(Looper.getMainLooper()).post {
                    try {
                        val activity = HeyboxDialogs.activityOf(context)
                        if (activity == null) {
                            module.logd(Log.WARN, MainModule.TAG, "分享卡截图范围弹窗失败: 未取到 Activity")
                            return@post
                        }
                        HeyboxDialogs.choose(
                            module, activity, "截图范围",
                            arrayOf("截全部（含楼中楼）", "只截主评论"),
                            onPick = { which ->
                                module.logd(
                                    Log.INFO, MainModule.TAG,
                                    "分享卡楼中楼：用户选择 " + (if (which == 1) "只截主评论" else "截全部")
                                )
                                val block = blockOf(comment)
                                if (which == 1) saveScope(context, main, true)
                                else saveScope(context, block ?: comment, true)
                            }
                        )
                    } catch (t: Throwable) {
                        module.logd(Log.WARN, MainModule.TAG, "分享卡截图范围弹窗失败: " + t)
                    }
                }
                null
            }
            module.logd(Log.INFO, MainModule.TAG, "✔ 分享卡保存拦截已安装: ShareChannelDispatcher#e")
        } catch (t: Throwable) {
            module.logd(Log.WARN, MainModule.TAG, "分享卡保存拦截安装失败: " + t)
        }
    }

    private fun saveScope(context: Context, view: View, mainOnly: Boolean) {
        val bitmap = renderTarget(context, view, mainOnly) ?: run {
            toast(context, "保存失败：未取到评论内容")
            return
        }
        val activity = context as? Activity
        val decor = buildFooterDecor(activity)
        var out = bitmap
        if (decor != null && module.isEnabled(App.KEY_SHARE_CARD_DECOR, false)) {
            out = ScreenshotExporter.appendShareFooter(out, context, decor)
        }
        if (module.isEnabled(App.KEY_SHARE_CARD_WATERMARK, false)) {
            drawWatermark(out)
        }
        val uri = publishToGallery(context, out)
        if (uri == null) {
            toast(context, "保存失败：写入相册失败")
        } else {
            toast(context, "已保存到相册")
        }
        module.logd(
            Log.INFO, MainModule.TAG,
            "分享卡楼中楼已保存: " + out.width + "x" + out.height + " uri=" + uri
        )
    }

    private fun publishToGallery(context: Context, bitmap: Bitmap): Uri? {
        var uri: Uri? = null
        try {
            val name = "heybox_sharecard_" + System.currentTimeMillis() + ".png"
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                if (Build.VERSION.SDK_INT >= 29) {
                    put(
                        MediaStore.Images.Media.RELATIVE_PATH,
                        Environment.DIRECTORY_PICTURES + "/Heybox"
                    )
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
            }
            uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return null
            val output = context.contentResolver.openOutputStream(uri) ?: return null
            output.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (Build.VERSION.SDK_INT >= 29) {
                val published = ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }
                context.contentResolver.update(uri, published, null, null)
            }
            return uri
        } catch (t: Throwable) {
            uri?.let { try { context.contentResolver.delete(it, null, null) } catch (_: Throwable) {} }
            module.logd(Log.WARN, MainModule.TAG, "分享卡写入相册失败: " + t)
            return null
        }
    }

    private fun toast(context: Context, text: String) {
        try {
            Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
        } catch (_: Throwable) {
        }
    }

    private fun findAncestorByName(view: View, name: String): View? {
        var parent = view.parent
        var depth = 0
        while (parent is View && depth++ < 30) {
            if (idName(parent) == name) {
                return parent
            }
            parent = parent.parent
        }
        return null
    }

    private fun findDescendantByName(root: View, name: String): View? {
        val queue = java.util.ArrayDeque<View>()
        queue.add(root)
        var visited = 0
        while (!queue.isEmpty() && visited++ < 2000) {
            val current = queue.poll() ?: break
            if (current !== root && idName(current) == name) {
                return current
            }
            if (current is android.view.ViewGroup) {
                for (i in 0 until current.childCount) {
                    queue.add(current.getChildAt(i))
                }
            }
        }
        return null
    }

    private fun idName(view: View): String {
        val id = view.id
        if (id == View.NO_ID) {
            return ""
        }
        return try {
            view.resources.getResourceEntryName(id)
        } catch (t: Throwable) {
            ""
        }
    }

    private fun <T> runOnMainGet(timeoutMs: Long, block: () -> T): T? {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            return try {
                block()
            } catch (t: Throwable) {
                module.logd(Log.WARN, MainModule.TAG, "分享卡主线程处理失败: " + t)
                null
            }
        }
        val latch = CountDownLatch(1)
        var result: T? = null
        Handler(Looper.getMainLooper()).post {
            try {
                result = block()
            } catch (t: Throwable) {
                module.logd(Log.WARN, MainModule.TAG, "分享卡主线程处理失败: " + t)
            } finally {
                latch.countDown()
            }
        }
        latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        return result
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
            return
        }
        val latch = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            try {
                block()
            } catch (t: Throwable) {
                module.logd(Log.WARN, MainModule.TAG, "分享卡主线程处理失败: " + t)
            } finally {
                latch.countDown()
            }
        }
        latch.await(2, TimeUnit.SECONDS)
    }

    private fun buildFooterDecor(activity: Activity?): ScreenshotDecor? {
        val post = ScreenshotDecorResolver.resolvePost(activity)
        val url = ShareLinkHolder.recent().ifEmpty { post?.shareUrl.orEmpty() }
        if (url.isEmpty()) {
            return null
        }
        val title = HeyboxPrefs.getString(App.KEY_SHARE_CARD_QR_TITLE, "").orEmpty().trim()
            .ifEmpty { post?.title.orEmpty().ifEmpty { "小黑盒评论" } }
        val subtitle = HeyboxPrefs.getString(App.KEY_SHARE_CARD_QR_DESC, "").orEmpty().trim()
            .ifEmpty { post?.subtitle.orEmpty().ifEmpty { "来自小黑盒 · 评论" } }
        return ScreenshotDecor(url, title, subtitle)
    }

    private fun drawWatermark(bitmap: Bitmap) {
        val text = watermarkText()
        if (text.isEmpty() || bitmap.isRecycled) return
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.textSize = maxOf(bitmap.width * 0.014f, 20f)
        paint.color = Color.argb(120, 20, 20, 20)
        paint.setShadowLayer(2f, 0f, 1f, Color.argb(170, 255, 255, 255))
        val margin = bitmap.width * 0.02f
        val x = maxOf(bitmap.width - margin - paint.measureText(text), margin)
        val y = bitmap.height - margin - paint.descent()
        Canvas(bitmap).drawText(text, x, y, paint)
        module.logd(Log.DEBUG, MainModule.TAG, "分享卡水印已绘制: " + text)
    }

    private fun watermarkText(): String {
        val own = HeyboxPrefs.getString(App.KEY_SHARE_CARD_WATERMARK_TEXT, "").orEmpty().trim()
        if (own.isNotEmpty()) return own
        val fallback = HeyboxPrefs.getString(App.KEY_SCREENSHOT_WATERMARK_TEXT, "").orEmpty().trim()
        return fallback.ifEmpty { "BetterHeybox" }
    }

    companion object {
        private const val ID_TV_COMMENT = 0x7f0a0d77
    }
}
