package com.better.heybox.archive

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

object XiaojunImport {

    const val PACKAGE = "com.melonhu.indexrecord"
    private const val TAG = "ArchiveXiaojun"
    private const val HOST = "com.max.xiaoheihe"
    private val RAW_DATA_URI: Uri = Uri.parse("content://com.melonhu.indexrecord.provider/raw_data")

    fun isInstalled(context: Context): Boolean = try {
        context.packageManager.getPackageInfo(PACKAGE, 0) != null
    } catch (t: Throwable) {
        false
    }

    fun importPost(context: Context, post: ArchivedPost): Boolean {
        if (post.linkId.isBlank() || !isInstalled(context)) return false
        val values = ContentValues().apply {
            put("url", "https://api.xiaoheihe.cn/bbs/app/link/tree/v2?link_id=" + post.linkId + "&page=1&limit=30&is_first=1")
            put("hostApp", HOST)
            put("json", buildTreeJson(post))
            put("timestamp", System.currentTimeMillis())
        }
        return try {
            val uri = context.contentResolver.insert(RAW_DATA_URI, values)
            Log.i(TAG, "导入小菌记录 link=" + post.linkId + " -> " + uri)
            uri != null
        } catch (t: Throwable) {
            Log.w(TAG, "导入小菌记录失败 link=" + post.linkId + ": " + t)
            false
        }
    }

    private fun buildTreeJson(post: ArchivedPost): String {
        val groups = JSONArray()
        for (c in post.comments) {
            val list = JSONArray()
            list.put(commentJson(c, "0"))
            for (child in c.children) list.put(commentJson(child, c.id))
            groups.put(JSONObject().put("comment", list))
        }
        val body = JSONObject()
            .put("link_id", post.linkId)
            .put("linkid", post.linkId)
            .put("title", post.title)
            .put("text", blocksJson(post))
            .put("user", JSONObject().put("userid", post.authorId).put("username", post.author).put("avatar", ""))
            .put("create_time", if (post.createdAt > 0L) post.createdAt else System.currentTimeMillis() / 1000L)
            .put("need_login", 0)
        val favour = post.favourCount.trim().toLongOrNull() ?: 0L
        val stats = JSONObject()
            .put("link_award_num", favour)
            .put("favour_count", favour)
            .put("comment_num", post.commentCount)
        val link = JSONObject().put("body", body).put("stats", stats)
        if (post.shareUrl.isNotBlank()) {
            link.put("share_info", JSONObject().put("share_url", post.shareUrl))
        }
        val result = JSONObject()
            .put("link", link)
            .put("comment", JSONObject().put("comments", groups))
        return JSONObject().put("status", "ok").put("result", result).toString()
    }

    private fun commentJson(c: ArchiveComment, replyId: String): JSONObject {
        val user = JSONObject()
            .put("userid", c.authorId)
            .put("username", c.author)
            .put("avatar", "")
        val o = JSONObject()
            .put("commentid", c.id)
            .put("text", c.text)
            .put("user", user)
            .put("create_at", if (c.createdAt > 0L) c.createdAt else System.currentTimeMillis() / 1000L)
            .put("up", c.up)
            .put("child_num", c.childNum)
            .put("floor_num", c.floor.trim().toLongOrNull() ?: 0L)
            .put("ip_location", c.ip)
            .put("replyid", replyId)
        return o
    }

    private fun blocksJson(post: ArchivedPost): String {
        val arr = JSONArray()
        for (b in post.blocks) {
            val o = JSONObject()
            val image = (b.image ?: b.url).orEmpty().takeIf { it.startsWith("http") }
            when {
                image != null -> {
                    o.put("type", "img")
                    o.put("url", image)
                    if (b.width > 0) o.put("width", b.width)
                    if (b.height > 0) o.put("height", b.height)
                }
                b.type == "html" -> {
                    val html = b.html ?: b.text ?: ""
                    if (html.isBlank()) continue
                    o.put("type", "html")
                    o.put("text", html)
                }
                else -> {
                    val text = b.text ?: ""
                    if (text.isBlank()) continue
                    if (text.startsWith("/storage/") || text.startsWith("/data/") || text.startsWith("file://")) continue
                    o.put("type", "text")
                    o.put("text", text)
                }
            }
            arr.put(o)
        }
        if (arr.length() == 0 && post.rawText.isNotBlank()) {
            val text = post.rawText.trim()
            val looksJson = text.startsWith("{") && (text.contains("\"result\"") || text.contains("\"msg\""))
            if (!looksJson) arr.put(JSONObject().put("type", "text").put("text", text))
        }
        return arr.toString()
    }
}
