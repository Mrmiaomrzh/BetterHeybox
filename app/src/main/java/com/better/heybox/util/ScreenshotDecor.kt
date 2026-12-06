package com.better.heybox.util

import android.app.Activity
import android.util.Log
import android.view.View
import android.view.ViewGroup

data class ScreenshotDecor(
    val shareUrl: String,
    val title: String,
    val subtitle: String
)

object ScreenshotDecorResolver {

    private const val SHARE_URL_PREFIX =
        "https://api.xiaoheihe.cn/v3/bbs/app/api/web/share?link_id="
    private const val COMMENT_OBJ_CLASS = "com.max.basebbs.bean.BBSCommentObj"
    private const val POST_ACTIVITY_CLASS =
        "com.max.xiaoheihe.module.bbs.post.ui.activitys.v2.BasePostPageActivityV2"

    private val POST_MODEL_GETTERS = arrayOf("v5", "s5", "b5")
    private val WHITESPACE = Regex("\\s+")

    fun resolve(activity: Activity?, units: List<View>?): ScreenshotDecor? {
        val comment = findComment(units)
        if (comment != null) {
            val decor = fromComment(comment)
            if (decor != null) {
                return decor
            }
        }
        return fromPost(activity)
    }

    fun resolvePost(activity: Activity?): ScreenshotDecor? = fromPost(activity)

    private fun findComment(units: List<View>?): Any? {
        if (units == null) {
            return null
        }
        val seen = LinkedHashSet<String>()
        for (unit in units) {
            var view: View? = unit
            var guard = 0
            while (view != null && guard++ < 40) {
                val tag = view.tag
                if (isCommentObj(tag)) {
                    return tag
                }
                if (tag != null && tag !is String) {
                    seen.add(tag.javaClass.name)
                }
                val child = findTaggedChild(view, seen)
                if (child != null) {
                    return child
                }
                view = view.parent as? View
            }
        }
        if (seen.isNotEmpty()) {
            Log.i("BetterHeybox", "截图二维码 未识别的标签: " + seen)
        }
        return null
    }

    private fun findTaggedChild(root: View, seen: MutableSet<String>): Any? {
        val queue = ArrayDeque<View>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited++ < 600) {
            val view = queue.removeFirst()
            if (view !== root && isCommentObj(view.tag)) {
                return view.tag
            }
            val tag = view.tag
            if (view !== root && tag != null && tag !is String && seen.size < 12) {
                seen.add(tag.javaClass.name)
            }
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    queue.add(view.getChildAt(index))
                }
            }
        }
        return null
    }

    private fun isCommentObj(tag: Any?): Boolean {
        if (tag == null || tag is String) {
            return false
        }
        var cls: Class<*>? = tag.javaClass
        var guard = 0
        var hasText = false
        var hasLink = false
        while (cls != null && guard++ < 8) {
            if (cls.name == COMMENT_OBJ_CLASS) {
                return true
            }
            for (method in cls.declaredMethods) {
                if (method.parameterTypes.isEmpty()) {
                    when (method.name) {
                        "getText" -> hasText = true
                        "getLinkid" -> hasLink = true
                    }
                }
            }
            cls = cls.superclass
        }
        return hasText && hasLink
    }

    private fun fromComment(comment: Any): ScreenshotDecor? {
        val linkId = text(call(comment, "getLinkid"))
        if (linkId.isEmpty()) {
            return null
        }
        val commentId = text(call(comment, "getCommentid"))
        val url = if (commentId.isEmpty()) {
            SHARE_URL_PREFIX + linkId
        } else {
            SHARE_URL_PREFIX + linkId + "&comment_id=" + commentId
        }
        val userName = text(call(comment, "getUsername"))
        val body = collapse(text(call(comment, "getText")))
        val title = if (body.isEmpty()) "小黑盒评论" else body
        val subtitle = if (userName.isEmpty()) "来自小黑盒 · 评论" else "来自小黑盒 · @" + userName
        return ScreenshotDecor(url, title, subtitle)
    }

    private fun fromPost(activity: Activity?): ScreenshotDecor? {
        if (activity == null) {
            return null
        }
        val cl = activity.classLoader
        val base = Class.forName(POST_ACTIVITY_CLASS, false, cl)
        if (!base.isInstance(activity)) {
            return null
        }
        var model: Any? = null
        for (name in POST_MODEL_GETTERS) {
            val holder = try {
                base.getMethod(name).invoke(activity)
            } catch (ignored: Throwable) {
                null
            } ?: continue
            val current = try {
                holder.javaClass.getMethod("Z").invoke(holder)
            } catch (ignored: Throwable) {
                null
            }
            if (current != null) {
                model = current
                break
            }
        }
        if (model == null) {
            return null
        }

        val meta = call(model, "getMetaInfo")
        var shareUrl = ""
        var title = ""
        val share = call(model, "getShare")
        val content = call(share, "getShareContent")
        if (content != null) {
            shareUrl = text(call(content, "getShareUrl"))
            title = collapse(text(call(content, "getShareTitle")))
        }
        if (shareUrl.isEmpty()) {
            val linkId = call(meta, "getLinkId") as? Long
            if (linkId != null && linkId > 0L) {
                shareUrl = SHARE_URL_PREFIX + java.lang.Long.toHexString(linkId)
            }
        }
        if (shareUrl.isEmpty()) {
            return null
        }
        if (title.isEmpty()) {
            val section = call(model, "getPostContentSection")
            val postContent = call(section, "getContent")
            title = collapse(text(call(postContent, "getTitle")))
        }
        if (title.isEmpty()) {
            title = "小黑盒帖子"
        }
        val author = collapse(text(call(call(meta, "getAuthor"), "getUsername")))
        val subtitle = if (author.isEmpty()) "来自小黑盒" else "来自小黑盒 · @" + author
        return ScreenshotDecor(shareUrl, title, subtitle)
    }

    private fun call(target: Any?, name: String): Any? {
        if (target == null) {
            return null
        }
        var cls: Class<*>? = target.javaClass
        var guard = 0
        while (cls != null && guard++ < 12) {
            try {
                val method = cls.getDeclaredMethod(name)
                method.isAccessible = true
                return method.invoke(target)
            } catch (ignored: NoSuchMethodException) {
                cls = cls.superclass
            } catch (ignored: Throwable) {
                return null
            }
        }
        return null
    }

    private fun text(value: Any?): String {
        return value?.toString()?.trim() ?: ""
    }

    private fun collapse(value: String): String {
        return WHITESPACE.replace(value, " ").trim()
    }
}

object ShareLinkHolder {
    private const val TTL_MS = 120_000L

    @Volatile private var url: String = ""
    @Volatile private var stamp: Long = 0L

    fun remember(shareUrl: String) {
        val value = shareUrl.trim()
        if (value.isEmpty()) {
            return
        }
        url = value
        stamp = android.os.SystemClock.uptimeMillis()
    }

    fun recent(): String {
        if (url.isEmpty()) {
            return ""
        }
        if (android.os.SystemClock.uptimeMillis() - stamp > TTL_MS) {
            return ""
        }
        return url
    }
}
