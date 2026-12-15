package com.better.heybox.archive

import org.json.JSONArray
import org.json.JSONObject

object ArchiveJson {

    class Page(
        val title: String,
        val author: String,
        val authorId: String,
        val createdAt: Long,
        val rawText: String,
        val blocks: List<ArchiveBlock>,
        val images: List<String>,
        val commentCount: Int,
        val favourCount: String,
        val shareUrl: String,
        val comments: List<ArchiveComment>,
    )

    fun parsePage(json: String?): Page? {
        if (json.isNullOrBlank()) return null
        val root = try { JSONObject(json) } catch (t: Throwable) { return null }
        val result = root.optJSONObject("result") ?: root
        val outer = result.optJSONObject("link") ?: return null
        val link = outer.optJSONObject("body") ?: outer
        val user = link.optJSONObject("user")
        val rawText = firstNonBlank(
            str(link, "text"),
            str(outer, "text"),
            str(link, "content"),
            str(outer, "content"),
            webContent(outer),
        )
        val cleanedText = unwrapEnvelope(rawText)
        val blocks = blocksOf(cleanedText)
        val commentArr = result.optJSONObject("comment")?.optJSONArray("comments")
            ?: result.optJSONArray("comments")
        val comments = mutableListOf<ArchiveComment>()
        if (commentArr != null) {
            for (i in 0 until commentArr.length()) collect(commentArr.opt(i), comments)
        }
        val stats = link.optJSONObject("stats") ?: outer.optJSONObject("stats")
        val commentCount = intOf(link, "comment_num")
            .takeIf { it > 0 }
            ?: intOf(stats, "commentNum")
        val shareInfo = outer.optJSONObject("share_info") ?: link.optJSONObject("share_info")
        val shareUrl = str(shareInfo, "share_url").ifBlank { str(shareInfo, "shareUrl") }
        return Page(
            title = str(link, "title").ifBlank { str(outer, "title").ifBlank { "无标题" } },
            author = str(user, "username").ifBlank { str(user, "display_name") },
            authorId = str(user, "userid"),
            createdAt = timeOf(link, "create_at", "createAt", "post_at"),
            rawText = cleanedText,
            blocks = blocks,
            images = imagesOf(blocks, link),
            commentCount = if (commentCount > 0) commentCount else comments.size,
            favourCount = str(link, "favour_count").ifBlank { str(stats, "favourCount") },
            shareUrl = shareUrl,
            comments = comments,
        )
    }

    class SubPage(val comments: List<ArchiveComment>, val hasMore: Boolean, val lastVal: String?)

    fun parseSubPage(json: String?): SubPage? {
        if (json.isNullOrBlank()) return null
        val root = try { JSONObject(json) } catch (t: Throwable) { return null }
        val result = root.optJSONObject("result") ?: root
        val arr = result.optJSONArray("comments") ?: return null
        val out = mutableListOf<ArchiveComment>()
        for (i in 0 until arr.length()) collect(arr.opt(i), out)
        val hasMore = str(result, "has_more").trim()
        return SubPage(
            comments = out,
            hasMore = hasMore == "1" || hasMore.equals("true", true),
            lastVal = str(result, "lastval").ifBlank { null },
        )
    }

    fun parseBlocks(raw: String): List<ArchiveBlock> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        if (!trimmed.startsWith("[")) {
            return listOf(ArchiveBlock(type = "text", text = trimmed))
        }
        val arr = try { JSONArray(trimmed) } catch (t: Throwable) {
            return listOf(ArchiveBlock(type = "text", text = trimmed))
        }
        val out = ArrayList<ArchiveBlock>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val type = str(o, "type").ifBlank { "text" }
            val image = str(o, "img").ifBlank { str(o, "image") }.ifBlank { str(o, "url") }
            if (image.startsWith("http") && (type == "img" || type == "image" || type == "text")) {
                out += ArchiveBlock(
                    type = "image",
                    image = image,
                    width = intOf(o, "width"),
                    height = intOf(o, "height"),
                )
                continue
            }
            val text = str(o, "text").ifBlank { null }
            if (type == "text" && text != null && isLocalPath(text)) continue
            out += ArchiveBlock(
                type = type,
                text = text,
                image = image.ifBlank { null },
                html = str(o, "html").ifBlank { null },
                width = intOf(o, "width"),
                height = intOf(o, "height"),
                url = str(o, "url").ifBlank { null },
            )
        }
        return out
    }

    private fun isLocalPath(s: String): Boolean {
        val t = s.trim()
        if (t.length > 120) return false
        return t.startsWith("/storage/") || t.startsWith("/data/") || t.startsWith("file://")
    }

    private fun collect(node: Any?, out: MutableList<ArchiveComment>) {
        val obj = node as? JSONObject ?: return
        val inner = obj.optJSONArray("comment")
        if (inner != null) {
            for (i in 0 until inner.length()) {
                val c = inner.optJSONObject(i) ?: continue
                out += comment(c)
            }
            return
        }
        out += comment(obj)
    }

    private fun comment(obj: JSONObject): ArchiveComment {
        val user = obj.optJSONObject("user")
        return ArchiveComment(
            id = str(obj, "commentid"),
            author = str(user, "username").ifBlank { str(user, "display_name") },
            authorId = str(user, "userid"),
            text = str(obj, "text"),
            createdAt = timeOf(obj, "create_at", "createAt"),
            floor = str(obj, "floor_num"),
            childNum = intOf(obj, "child_num"),
            up = intOf(obj, "up"),
            ip = str(obj, "ip_location"),
        )
    }

    data class WebContent(
        val title: String,
        val text: String,
        val blocks: List<ArchiveBlock>,
        val images: List<String>,
    )

    fun parseWebHtml(html: String?): WebContent? {
        val raw = html?.trim().orEmpty()
        if (raw.isEmpty()) return null
        if (raw.startsWith("{")) {
            val content = unwrapEnvelope(raw)
            if (content != raw) {
                val blocks = blocksOf(content)
                if (blocks.isNotEmpty()) {
                    val title = try {
                        JSONObject(raw).optJSONObject("result")?.optJSONObject("link")?.optString("title").orEmpty()
                    } catch (ignored: Throwable) { "" }
                    val images = blocks.mapNotNull { it.image }.filter { isHttp(it) }.distinct()
                    val text = blocks.filter { it.type == "text" }.joinToString("\n\n") { it.text ?: "" }
                    return WebContent(title = title, text = text, blocks = blocks, images = images)
                }
            }
        }
        val body = Regex("<body[^>]*>(.*?)</body>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(raw)?.groupValues?.get(1) ?: raw
        val article = ARTICLE.find(body)?.groupValues?.get(1) ?: body
        val blocks = htmlBlocks(article)
        if (blocks.isEmpty()) return null
        val title = Regex("<title[^>]*>(.*?)</title>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(raw)?.groupValues?.get(1)?.let { plainText(it) }.orEmpty()
        val images = blocks.mapNotNull { it.image }.filter { isHttp(it) }.distinct()
        val text = blocks.filter { it.type == "text" }.joinToString("\n\n") { it.text ?: "" }
        return WebContent(title = title, text = text, blocks = blocks, images = images)
    }
    private fun imagesOf(blocks: List<ArchiveBlock>, link: JSONObject): List<String> {
        val set = LinkedHashSet<String>()
        for (b in blocks) {
            val url = b.image
            if (!url.isNullOrBlank() && isHttp(url)) set += url
            val html = b.html
            if (!html.isNullOrBlank()) {
                for (m in IMG_SRC.findAll(html)) {
                    val src = m.groupValues[1]
                    if (isHttp(src)) set += src
                }
            }
        }
        val imgs = link.optJSONArray("imgs")
        if (imgs != null) {
            for (i in 0 until imgs.length()) {
                val v = imgs.opt(i)
                val url = when (v) {
                    is String -> v
                    is JSONObject -> str(v, "url").ifBlank { str(v, "image") }
                    else -> ""
                }
                if (url.isNotBlank() && isHttp(url)) set += url
            }
        }
        return set.toList()
    }

    private val IMG_TAG = Regex("<img[^>]*>", RegexOption.IGNORE_CASE)
    private val ARTICLE = Regex("<article[^>]*>(.*?)</article>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val IMG_SRC = Regex("(?:data-original|data-src|src)\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
    private val IMG_WIDTH = Regex("data-width\\s*=\\s*[\"']?(\\d+)", RegexOption.IGNORE_CASE)
    private val IMG_HEIGHT = Regex("data-height\\s*=\\s*[\"']?(\\d+)", RegexOption.IGNORE_CASE)
    private val SCRIPT_STYLE = Regex("<(script|style)[^>]*>.*?</\\1>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val BREAKS = Regex("<\\s*(br|/p|/div|/li|/h[1-6]|/tr)[^>]*>", RegexOption.IGNORE_CASE)
    private val TAGS = Regex("<[^>]+>")
    private val MULTI_NEWLINE = Regex("\\n{3,}")
    private val SPACES = Regex("[ \\t\\x0B\\f\\r]+")

    private fun firstNonBlank(vararg values: String): String {
        for (v in values) if (v.isNotBlank()) return v
        return ""
    }

    private fun unwrapEnvelope(raw: String): String {
        val t = raw.trimStart()
        if (!t.startsWith("{")) return raw
        val obj = try { JSONObject(t) } catch (ignored: Throwable) { return raw }
        val result = obj.optJSONObject("result") ?: return raw
        val link = result.optJSONObject("link") ?: return raw
        val body = link.optJSONObject("body")
        val candidates = arrayOf(
            body?.optString("text").orEmpty(),
            body?.optString("content").orEmpty(),
            link.optString("text"),
            link.optString("content"),
            link.optJSONArray("content")?.toString().orEmpty(),
            body?.optJSONArray("content")?.toString().orEmpty(),
        )
        for (v in candidates) if (v.isNotBlank()) return v
        return raw
    }

    private fun webContent(outer: JSONObject): String {
        val node = outer.opt("bbs_link_content") ?: return ""
        if (node is String) return contentString(node)
        if (node is JSONObject) {
            for (key in arrayOf("content", "html", "text", "body", "detail", "content_html")) {
                val v = node.opt(key)
                if (v is String && v.isNotBlank()) return contentString(v)
                if (v is JSONArray) return v.toString()
            }
        }
        return ""
    }

    private fun contentString(raw: String): String {
        val t = raw.trim()
        if (t.isEmpty()) return ""
        if (t.startsWith("{")) {
            try { JSONObject(t) } catch (ignored: Throwable) { return t }
        }
        return t
    }

    private fun blocksOf(raw: String): List<ArchiveBlock> {
        val t = raw.trim()
        if (t.isEmpty()) return emptyList()
        if (t.startsWith("[")) return parseBlocks(t)
        if (t.contains("<")) return htmlBlocks(t)
        return listOf(ArchiveBlock(type = "text", text = t))
    }

    private fun htmlBlocks(html: String): List<ArchiveBlock> {
        val out = ArrayList<ArchiveBlock>()
        var last = 0
        for (m in IMG_TAG.findAll(html)) {
            val text = plainText(html.substring(last, m.range.first))
            if (text.isNotBlank()) out += ArchiveBlock(type = "text", text = text)
            val tag = m.value
            val src = imageUrl(tag)
            if (!src.isNullOrBlank() && src.startsWith("http")) {
                val w = IMG_WIDTH.find(tag)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val h = IMG_HEIGHT.find(tag)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                out += ArchiveBlock(type = "image", image = src, url = src, width = w, height = h)
            }
            last = m.range.last + 1
        }
        val tail = plainText(html.substring(last))
        if (tail.isNotBlank()) out += ArchiveBlock(type = "text", text = tail)
        return out
    }

    private fun imageUrl(tag: String): String {
        for (m in IMG_SRC.findAll(tag)) {
            val v = m.groupValues[1]
            if (v.startsWith("http")) return v
        }
        return ""
    }

    private fun plainText(html: String): String {
        if (html.isBlank()) return ""
        var t = html
        t = SCRIPT_STYLE.replace(t, " ")
        t = BREAKS.replace(t, "\n")
        t = TAGS.replace(t, " ")
        t = unescape(t)
        t = SPACES.replace(t, " ")
        t = t.lines().joinToString("\n") { it.trim() }
        t = MULTI_NEWLINE.replace(t, "\n\n")
        return t.trim()
    }

    private fun unescape(text: String): String {
        var t = text.replace("&nbsp;", " ").replace("&amp;", "&")
            .replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")
        t = Regex("&#(\\d+);").replace(t) { m ->
            val code = m.groupValues[1].toIntOrNull() ?: return@replace m.value
            try { String(Character.toChars(code)) } catch (ignored: Throwable) { m.value }
        }
        return t
    }
    private fun isHttp(url: String) = url.startsWith("http://") || url.startsWith("https://")

    private fun str(o: JSONObject?, name: String): String {
        if (o == null || !o.has(name) || o.isNull(name)) return ""
        return try { o.optString(name, "") } catch (t: Throwable) { "" }
    }

    private fun intOf(o: JSONObject?, name: String): Int {
        if (o == null || !o.has(name) || o.isNull(name)) return 0
        return try { o.optInt(name, 0) } catch (t: Throwable) { 0 }
    }

    private fun timeOf(o: JSONObject, vararg names: String): Long {
        for (name in names) {
            if (!o.has(name) || o.isNull(name)) continue
            val raw = o.opt(name)
            val value = when (raw) {
                null -> 0L
                is Number -> raw.toLong()
                is String -> raw.trim().toLongOrNull() ?: 0L
                else -> 0L
            }
            if (value > 0L) return normalizeTime(value)
        }
        return 0L
    }

    private fun normalizeTime(value: Long): Long {
        return if (value > 100000000000L) value / 1000L else value
    }
}
