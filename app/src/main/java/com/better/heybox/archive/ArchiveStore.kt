package com.better.heybox.archive

import android.content.Context
import android.util.Log
import com.better.heybox.MainModule
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

object ArchiveStore {

    private const val TAG = "ArchiveStore"

    @Volatile
    private var sRoot: File? = null

    fun root(context: Context): File {
        var root = sRoot
        if (root == null) {
            root = File(context.filesDir, "betterheybox/archive")
            sRoot = root
        }
        if (!root.exists()) root.mkdirs()
        return root
    }

    fun postsDir(context: Context): File = File(root(context), "posts").apply { if (!exists()) mkdirs() }

    fun imagesDir(context: Context): File = File(root(context), "images").apply { if (!exists()) mkdirs() }

    fun imageFile(context: Context, url: String): File {
        val name = sha1(url) + extension(url)
        return File(imagesDir(context), name)
    }

    fun save(context: Context, post: ArchivedPost) {
        val json = toJson(post)
        val target = File(postsDir(context), post.linkId + ".json")
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeText(json)
        if (target.exists()) target.delete()
        if (!tmp.renameTo(target)) {
            target.writeText(json)
            tmp.delete()
        }
        val meta = JSONObject()
            .put("linkId", post.linkId)
            .put("title", post.title)
            .put("author", post.author)
            .put("savedAt", post.savedAt)
            .put("commentCount", countComments(post.comments))
            .put("imageCount", post.images.size)
        File(postsDir(context), post.linkId + ".meta.json").writeText(meta.toString())
        Log.i(TAG, "saved " + post.linkId + " size=" + target.length())
    }

    fun list(context: Context): List<ArchiveMeta> {
        val dir = postsDir(context)
        val files = dir.listFiles { f -> f.name.endsWith(".meta.json") } ?: return emptyList()
        val out = ArrayList<ArchiveMeta>(files.size)
        for (f in files) {
            try {
                val o = JSONObject(f.readText())
                out += ArchiveMeta(
                    linkId = o.optString("linkId"),
                    title = o.optString("title"),
                    author = o.optString("author"),
                    savedAt = o.optLong("savedAt"),
                    commentCount = o.optInt("commentCount"),
                    imageCount = o.optInt("imageCount"),
                )
            } catch (t: Throwable) {
                Log.w(TAG, "bad meta " + f.name + ": " + t)
            }
        }
        return out.sortedByDescending { it.savedAt }
    }

    fun load(context: Context, linkId: String): ArchivedPost? {
        val f = File(postsDir(context), linkId + ".json")
        if (!f.exists()) return null
        return try { fromJson(f.readText()) } catch (t: Throwable) {
            Log.w(TAG, "load failed " + linkId + ": " + t)
            null
        }
    }

    fun delete(context: Context, linkId: String) {
        val post = load(context, linkId)
        File(postsDir(context), linkId + ".json").delete()
        File(postsDir(context), linkId + ".meta.json").delete()
        val referenced = HashSet<String>()
        for (meta in list(context)) load(context, meta.linkId)?.localImages?.values?.let { referenced.addAll(it) }
        post?.localImages?.values?.forEach { path ->
            if (path !in referenced) try { File(path).delete() } catch (ignored: Throwable) {}
        }
    }

    fun totalBytes(context: Context): Long {
        var total = 0L
        total += walk(postsDir(context))
        total += walk(imagesDir(context))
        return total
    }

    private fun walk(dir: File): Long {
        val files = dir.listFiles() ?: return 0L
        var total = 0L
        for (f in files) total += if (f.isDirectory) walk(f) else f.length()
        return total
    }

    fun cleanup(context: Context, maxBytes: Long) {
        if (maxBytes <= 0L) return
        var total = totalBytes(context)
        if (total <= maxBytes) return
        val metas = list(context).sortedBy { it.savedAt }
        val posts = metas.associate { it.linkId to load(context, it.linkId) }
        val refs = HashMap<String, Int>()
        for (post in posts.values) for (path in post?.localImages?.values?.toSet().orEmpty()) refs[path] = (refs[path] ?: 0) + 1
        fun removeFile(file: File) { val size = file.length(); if (file.delete()) total -= size }
        for (meta in metas) {
            if (total <= maxBytes) break
            removeFile(File(postsDir(context), meta.linkId + ".json"))
            removeFile(File(postsDir(context), meta.linkId + ".meta.json"))
            for (path in posts[meta.linkId]?.localImages?.values?.toSet().orEmpty()) {
                val remaining = (refs[path] ?: 1) - 1
                refs[path] = remaining
                if (remaining == 0) removeFile(File(path))
            }
            Log.i(TAG, "cleanup removed " + meta.linkId)
        }
    }

    private fun countComments(list: List<ArchiveComment>): Int {
        var n = 0
        for (c in list) { n += 1 + c.children.size }
        return n
    }

    fun toJson(post: ArchivedPost): String {
        val o = JSONObject()
        o.put("linkId", post.linkId)
        o.put("title", post.title)
        o.put("author", post.author)
        o.put("authorId", post.authorId)
        o.put("createdAt", post.createdAt)
        o.put("rawText", post.rawText)
        o.put("savedAt", post.savedAt)
        o.put("commentCount", post.commentCount)
        o.put("favourCount", post.favourCount)
        if (post.shareUrl.isNotBlank()) o.put("shareUrl", post.shareUrl)
        val blocks = JSONArray()
        for (b in post.blocks) {
            val bo = JSONObject().put("type", b.type)
            if (b.text != null) bo.put("text", b.text)
            if (b.image != null) bo.put("image", b.image)
            if (b.html != null) bo.put("html", b.html)
            if (b.url != null) bo.put("url", b.url)
            if (b.width > 0) bo.put("width", b.width)
            if (b.height > 0) bo.put("height", b.height)
            blocks.put(bo)
        }
        o.put("blocks", blocks)
        o.put("images", JSONArray(post.images))
        val locals = JSONObject()
        for ((url, path) in post.localImages) locals.put(url, path)
        o.put("localImages", locals)
        o.put("comments", commentsJson(post.comments))
        return o.toString()
    }

    private fun commentsJson(list: List<ArchiveComment>): JSONArray {
        val arr = JSONArray()
        for (c in list) {
            val o = JSONObject()
                .put("id", c.id)
                .put("author", c.author)
                .put("authorId", c.authorId)
                .put("text", c.text)
                .put("createdAt", c.createdAt)
                .put("floor", c.floor)
                .put("childNum", c.childNum)
                .put("up", c.up)
                .put("ip", c.ip)
            if (c.children.isNotEmpty()) o.put("children", commentsJson(c.children))
            arr.put(o)
        }
        return arr
    }

    fun fromJson(text: String): ArchivedPost {
        val o = JSONObject(text)
        val blocks = ArrayList<ArchiveBlock>()
        val ba = o.optJSONArray("blocks")
        if (ba != null) for (i in 0 until ba.length()) {
            val b = ba.optJSONObject(i) ?: continue
            blocks += ArchiveBlock(
                type = b.optString("type", "text"),
                text = if (b.has("text")) b.optString("text") else null,
                image = if (b.has("image")) b.optString("image") else null,
                html = if (b.has("html")) b.optString("html") else null,
                width = b.optInt("width"),
                height = b.optInt("height"),
                url = if (b.has("url")) b.optString("url") else null,
            )
        }
        val images = ArrayList<String>()
        val ia = o.optJSONArray("images")
        if (ia != null) for (i in 0 until ia.length()) images += ia.optString(i)
        val locals = LinkedHashMap<String, String>()
        val lo = o.optJSONObject("localImages")
        if (lo != null) {
            for (key in lo.keys()) locals[key] = lo.optString(key)
        }
        return ArchivedPost(
            linkId = o.optString("linkId"),
            title = o.optString("title"),
            author = o.optString("author"),
            authorId = o.optString("authorId"),
            createdAt = o.optLong("createdAt"),
            rawText = o.optString("rawText"),
            blocks = blocks,
            images = images,
            localImages = locals,
            comments = commentsFrom(o.optJSONArray("comments")),
            commentCount = o.optInt("commentCount"),
            favourCount = o.optString("favourCount"),
            shareUrl = o.optString("shareUrl"),
            savedAt = o.optLong("savedAt"),
        )
    }

    private fun commentsFrom(arr: JSONArray?): List<ArchiveComment> {
        if (arr == null) return emptyList()
        val out = ArrayList<ArchiveComment>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out += ArchiveComment(
                id = o.optString("id"),
                author = o.optString("author"),
                authorId = o.optString("authorId"),
                text = o.optString("text"),
                createdAt = o.optLong("createdAt"),
                floor = o.optString("floor"),
                childNum = o.optInt("childNum"),
                up = o.optInt("up"),
                ip = o.optString("ip"),
                children = commentsFrom(o.optJSONArray("children")).toMutableList(),
            )
        }
        return out
    }

    private fun sha1(value: String): String {
        val md = MessageDigest.getInstance("SHA-1")
        val bytes = md.digest(value.toByteArray())
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) sb.append(String.format("%02x", b))
        return sb.toString()
    }

    private fun extension(url: String): String {
        val path = url.substringBefore('?').substringBefore('#')
        val dot = path.lastIndexOf('.')
        if (dot < 0) return ".jpg"
        val ext = path.substring(dot).lowercase()
        return if (ext.length in 4..6) ext else ".jpg"
    }
}
