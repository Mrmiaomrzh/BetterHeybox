package com.better.heybox.screenshot

import android.app.Activity
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import com.better.heybox.util.*
import java.util.ArrayDeque

internal class CaptureSession(
    val activity: Activity,
    private val entries: List<Pair<View?, Bitmap?>>,
    private val progress: (String, Int, Int) -> Unit,
    private val stream: StreamSave? = null,
    private val done: (List<List<Bitmap>>?) -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private val background = ScreenshotRenderer.backgroundColor(activity)
    private val parts = mutableListOf<List<Bitmap>>()
    private val views = entries.mapNotNull { it.first }
    private var folded: ScreenshotRenderer.FoldedText? = null
    private var web: WebCapture? = null
    private var cleanup: (() -> Unit)? = null
    private var ended = false
    private var remaining = minOf(128L shl 20, Runtime.getRuntime().maxMemory() / 3) -
        entries.sumOf { it.second?.allocationByteCount?.toLong() ?: 0L }

    fun start() {
        handler.postDelayed({ finish(false) }, 90_000)
        guarded {
            check(activity.javaClass.simpleName != "NativeWebActionActivity")
            report("准备截图", 0, entries.size)
            if (ended) return@guarded
            folded = ScreenshotRenderer.expandFoldedTexts(views)
            val delay = if (folded?.clicked == true) 400L else 160L
            handler.postDelayed({ guarded { next() } }, delay)
        }
    }

    private fun report(label: String, current: Int, total: Int) {
        if (Looper.myLooper() != handler.looper) {
            handler.post { report(label, current, total) }
            return
        }
        if (!ended) runCatching { progress(label, current, total) }
    }

    private fun guarded(block: () -> Unit) {
        if (ended) return
        try {
            check(!activity.isFinishing && !activity.isDestroyed)
            block()
        } catch (error: Throwable) {
            ScreenshotLog.w("长截图中止 $error")
            finish(false)
        }
    }

    private fun next() {
        val index = parts.size
        if (index == entries.size) {
            report("完成截图", index, entries.size)
            return finish(true)
        }
        report("正在截图", index, entries.size)
        if (ended) return
        val (view, snapshot) = entries[index]
        if (snapshot != null) {
            check(!snapshot.isRecycled)
            parts.add(listOf(snapshot))
            handler.post { guarded { next() } }
            return
        }
        check(view != null && view.isAttachedToWindow)
        val webRoot = ScreenshotSelectionManager.isWebView(view)
        val children = if (webRoot) listOf(view) else collectWebViews(view, 4)
        val helper = ScreenshotCleanupHelper()
        cleanup = {
            children.forEach { runCatching { WebViewHider.restore(it) } }
            helper.restore()
        }
        val reserve = entries.drop(index + 1).sumOf {
            val pending = it.first
            if (pending == null) 0L else minOf(remaining / entries.size,
                pending.width.toLong() * pending.height * 4)
        }
        val budget = remaining - reserve
        check(budget > 0)
        fun accept(tiles: List<Bitmap>?) {
            if (ended || activity.isFinishing || activity.isDestroyed || !view.isAttachedToWindow) {
                tiles?.forEach { it.recycle() }
                return finish(false)
            }
            guarded {
                check(!tiles.isNullOrEmpty())
                parts.add(tiles)
                remaining -= tiles.sumOf { it.allocationByteCount.toLong() }
                ScreenshotLog.i("长截图单元 $index ${view.javaClass.simpleName} 分块=${tiles.size} 高=${tiles.sumOf { it.height }}")
                web = null
                restoreUnit()
                handler.post { guarded { next() } }
            }
        }
        val rules = ScreenshotCleanupHelper.currentRules()
        var started = false
        fun render() {
            if (started || ended) return
            started = true
            guarded {
                if (webRoot) {
                    web = WebCapture(activity, view, background, budget, { ready ->
                        WebViewHider.hide(view, rules, ready)
                    }, ::accept)
                    web!!.start()
                } else if (stream != null && entries.size == 1 &&
                    (view.height > 2048 || ScreenshotIds.entryName(view) == ScreenshotIds.POST_BODY ||
                        ScreenshotSelectionManager.get().findPostBody(activity) === view)
                ) {
                    val beforeDraw = Runnable { if (!ended) helper.hideInside(view) }
                    stream.start(activity, view, background, beforeDraw, budget, ::report) { uri ->
                        val complete = Runnable { finish(true) { stream.done(uri) } }
                        if (Looper.myLooper() == handler.looper) complete.run() else handler.post(complete)
                    }
                } else {
                    ScreenshotRenderer.captureTilesAsync(
                        view, background, Runnable { if (!ended) helper.hideInside(view) }, budget,
                        { ended || activity.isFinishing || activity.isDestroyed || !view.isAttachedToWindow },
                        { current, total -> report("正在绘制第 ${index + 1}/${entries.size} 项", current, total) },
                        ::accept
                    )
                }
            }
        }
        if (children.isEmpty()) return render()
        var pending = children.size
        children.forEach { child ->
            WebViewHider.hide(child, rules, Runnable { if (--pending == 0) render() })
        }
        handler.postDelayed({ if (!started) finish(false) }, 3000)
    }

    private fun collectWebViews(root: View, limit: Int): ArrayList<android.webkit.WebView> {
        val found = ArrayList<android.webkit.WebView>()
        val queue = ArrayDeque<View>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited++ < 400 && found.size < limit) {
            val current = queue.poll() ?: break
            if (current !== root && current is WebView) {
                found.add(current)
                continue
            }
            if (current is ViewGroup) {
                for (i in 0 until current.childCount) {
                    queue.add(current.getChildAt(i))
                }
            }
        }
        return found
    }

    private fun restoreUnit() {
        val action = cleanup
        cleanup = null
        runCatching { action?.invoke() }
    }

    fun cancel() = finish(false)

    private fun finish(success: Boolean, streamComplete: (() -> Unit)? = null) {
        if (ended) return
        ended = true
        handler.removeCallbacksAndMessages(null)
        if (!success) runCatching { stream?.cancel() }
        runCatching { web?.cancel() }
        web = null
        restoreUnit()
        runCatching { folded?.restore() }
        folded = null
        if (!success) {
            parts.forEach { group -> group.forEach { it.recycle() } }
            entries.forEach { it.second?.takeUnless { b -> b.isRecycled }?.recycle() }
        }
        if (streamComplete != null) streamComplete() else done(if (success) parts else null)
    }
}
