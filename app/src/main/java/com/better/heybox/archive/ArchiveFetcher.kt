package com.better.heybox.archive

import android.content.Context
import android.util.Log
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

object ArchiveFetcher {

    private const val TAG = "ArchiveFetcher"
    private val imagePool = java.util.concurrent.ThreadPoolExecutor(
        4, 4, 0L, TimeUnit.MILLISECONDS, java.util.concurrent.ArrayBlockingQueue(128),
        { r -> Thread(r, "bhx-archive-image").apply { isDaemon = true } },
        java.util.concurrent.ThreadPoolExecutor.CallerRunsPolicy()
    )

    fun interface Progress {
        fun onStep(text: String)
    }

    fun save(context: Context, linkId: String, progress: Progress?): ArchivedPost? {
        val clean = linkId.trim()
        if (clean.isEmpty()) return null
        progress?.onStep("读取已捕获数据")
        val pageJsons = ArchiveCapture.pagesOf(clean)
        if (pageJsons.isEmpty()) {
            Log.w(TAG, "尚未捕获该帖数据，请先在宿主打开该帖 link=" + clean)
            return null
        }
        var head: ArchiveJson.Page? = null
        val roots = LinkedHashMap<String, ArchiveComment>()
        for (raw in pageJsons) {
            val page = ArchiveJson.parsePage(raw) ?: continue
            if (head == null) {
                head = page
            }
            for (comment in page.comments) {
                if (comment.id.isEmpty()) continue
                roots.putIfAbsent(comment.id, comment)
            }
        }
        val first = head
        if (first == null) {
            Log.w(TAG, "捕获数据解析失败 link=" + clean)
            return null
        }
        val total = roots.size
        roots.values.forEachIndexed { index, root ->
            if (root.childNum <= 0) return@forEachIndexed
            val subs = ArchiveCapture.childrenOf(root.id)
            if (subs.isEmpty()) return@forEachIndexed
            progress?.onStep("整理楼中楼 " + (index + 1) + "/" + total)
            val seen = root.children.map { it.id }.toHashSet()
            for (raw in subs) {
                val sub = ArchiveJson.parseSubPage(raw) ?: continue
                for (child in sub.comments) {
                    if (child.id.isEmpty()) continue
                    if (!seen.add(child.id)) continue
                    root.children += child
                }
            }
        }
        var blocks = first.blocks
        var images = first.images
        var rawText = first.rawText
        var title = first.title
        if (blocks.size == 1 && blocks[0].text?.trimStart()?.startsWith("{") == true) {
            blocks = emptyList()
        }
        if (blocks.isEmpty()) {
            val html = ArchiveCapture.webPageOf(clean) ?: fetchWebHtml(clean)
            val web = ArchiveJson.parseWebHtml(html)
            if (web != null && web.blocks.isNotEmpty()) {
                blocks = web.blocks
                images = if (web.images.isEmpty()) first.images else web.images
                rawText = web.text
                if (title.isBlank() || title == "无标题") title = web.title.ifBlank { title }
                Log.i(TAG, "网页正文解析 link=" + clean + " blocks=" + blocks.size + " images=" + images.size)
            }
        }
        val local = LinkedHashMap<String, String>()
        blocks = blocks.filterNot { b ->
            b.type == "text" && b.text?.trimStart()?.startsWith("{") == true &&
                (b.text.contains("\"result\"") || b.text.contains("\"msg\""))
        }
        if (rawText.trimStart().startsWith("{")) rawText = ""
        downloadImages(context, images, local, progress)
        val post = ArchivedPost(
            linkId = clean,
            title = title,
            author = first.author,
            authorId = first.authorId,
            createdAt = first.createdAt,
            rawText = rawText,
            blocks = blocks,
            images = images,
            localImages = local,
            comments = ArrayList(roots.values),
            commentCount = first.commentCount,
            favourCount = first.favourCount,
            shareUrl = first.shareUrl,
            savedAt = System.currentTimeMillis(),
        )
        ArchiveStore.save(context, post)
        return post
    }

    fun refetchWeb(context: Context, linkId: String): ArchivedPost? {
        val clean = linkId.trim()
        if (clean.isEmpty()) return null
        val post = ArchiveStore.load(context, clean) ?: return null
        val html = fetchWebHtml(clean) ?: return null
        val web = ArchiveJson.parseWebHtml(html) ?: return null
        if (web.blocks.isEmpty()) return null
        val local = LinkedHashMap<String, String>()
        downloadImages(context, web.images, local, null)
        val title = if (post.title.isBlank() || post.title == "无标题") web.title.ifBlank { post.title } else post.title
        val updated = post.copy(
            title = title,
            rawText = web.text,
            blocks = web.blocks,
            images = web.images,
            localImages = local,
        )
        ArchiveStore.save(context, updated)
        Log.i(TAG, "重新抓取网页正文 link=" + clean + " blocks=" + web.blocks.size + " images=" + web.images.size)
        return updated
    }

    private fun fetchWebHtml(linkId: String): String? {
        val url = "https://api.xiaoheihe.cn/bbs/app/link/web/view?link_id=" + linkId + "&os_type=web"
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 20000
                setRequestProperty("Accept-Encoding", "identity")
                setRequestProperty("Referer", "https://www.xiaoheihe.cn/")
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/126.0 Mobile Safari/537.36")
            }
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            if (text.contains("<article")) text else null
        } catch (t: Throwable) {
            Log.w(TAG, "抓取网页正文失败 link=" + linkId + ": " + t)
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun downloadImages(context: Context, urls: List<String>, out: MutableMap<String, String>, progress: Progress?) {
        if (urls.isEmpty()) return
        val futures = ArrayList<java.util.concurrent.Future<*>>()
        val accepting = java.util.concurrent.atomic.AtomicBoolean(true)
        val total = urls.size
        val counter = java.util.concurrent.atomic.AtomicInteger(0)
        try {
            for (url in urls) {
                futures += imagePool.submit {
                    try {
                        val file = ArchiveStore.imageFile(context, url)
                        if (!file.exists() || file.length() == 0L) {
                            if (download(url, file)) {
                                synchronized(out) { if (accepting.get()) out[url] = file.absolutePath }
                            }
                        } else {
                            synchronized(out) { if (accepting.get()) out[url] = file.absolutePath }
                        }
                    } catch (t: Throwable) {
                        Log.w(TAG, "图片下载失败 " + url + ": " + t)
                    } finally {
                        val done = counter.incrementAndGet()
                        if (done % 3 == 0 || done == total) progress?.onStep("下载图片 " + done + "/" + total)
                    }
                }
            }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(180)
            for (future in futures) {
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) break
                try { future.get(remaining, TimeUnit.NANOSECONDS) } catch (_: java.util.concurrent.TimeoutException) { break }
                catch (_: java.util.concurrent.ExecutionException) {}
            }
        } finally {
            synchronized(out) { accepting.set(false) }
            for (future in futures) if (!future.isDone) future.cancel(true)
        }
    }

    private fun download(url: String, target: File): Boolean {
        var conn: HttpURLConnection? = null
        var tempFile: File? = null
        return try {
            conn = URL(url).openConnection() as HttpURLConnection
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
            conn.setRequestProperty("Referer", "https://www.xiaoheihe.cn/")
            val code = conn.responseCode
            if (code !in 200..299) return false
            val tmp = File.createTempFile(target.name + ".", ".part", target.parentFile)
            tempFile = tmp
            conn.inputStream.use { input ->
                tmp.outputStream().use { output -> input.copyTo(output, 64 * 1024) }
            }
            if (tmp.length() <= 0L || Thread.currentThread().isInterrupted) { tmp.delete(); return false }
            if (target.exists()) { tmp.delete(); return target.length() > 0L }
            val renamed = tmp.renameTo(target)
            if (!renamed) tmp.delete()
            renamed
        } catch (t: Throwable) {
            Log.w(TAG, "download failed " + url + ": " + t)
            false
        } finally {
            try { conn?.disconnect() } catch (ignored: Throwable) {}
            try { tempFile?.delete() } catch (ignored: Throwable) {}
        }
    }
}
