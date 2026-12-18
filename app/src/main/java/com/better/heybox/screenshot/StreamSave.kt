package com.better.heybox.screenshot

import android.app.Activity
import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import com.better.heybox.util.ScreenshotDecor
import com.better.heybox.util.ScreenshotExporter
import com.better.heybox.util.ScreenshotLog
import com.better.heybox.util.ScreenshotRenderer
import java.io.File
import java.util.concurrent.CancellationException
import kotlin.concurrent.thread

internal class StreamSaveQueue<T : Any>(private val release: (T) -> Unit) {
    private class Slot<T>(val tile: T, val resume: Runnable?)
    private val lock = Object()
    private var slot: Slot<T>? = null
    private var confirmed = false
    @Volatile var cancelled = false
        private set

    fun offer(tile: T, resume: Runnable?): Boolean {
        synchronized(lock) {
            if (!cancelled && !confirmed && slot == null) {
                slot = Slot(tile, resume)
                if (resume != null) lock.notifyAll()
                return true
            }
        }
        release(tile)
        return false
    }

    fun confirm(): Boolean = synchronized(lock) {
        val last = slot ?: return false
        if (cancelled || last.resume != null || confirmed) return false
        confirmed = true
        lock.notifyAll()
        true
    }

    fun take(): T {
        val next = synchronized(lock) {
            while (!cancelled && !confirmed && slot?.resume == null) lock.wait()
            if (cancelled) throw CancellationException("截图已取消")
            val current = checkNotNull(slot) { "已读完所有截图分块" }
            slot = null
            current
        }
        try {
            next.resume?.run()
        } catch (error: Throwable) {
            release(next.tile)
            throw error
        }
        return next.tile
    }

    fun cancel() {
        val pending = synchronized(lock) {
            if (cancelled) return
            cancelled = true
            val current = slot
            slot = null
            lock.notifyAll()
            current
        }
        if (pending != null) {
            release(pending.tile)
            pending.resume?.run()
        }
    }
}

internal class StreamSave(private val decor: ScreenshotDecor?, val done: (Uri?) -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private val queue = StreamSaveQueue<Bitmap> { it.recycle() }
    private var started = false
    private var producerFinished = false
    private var encoding = false
    private var callback: ((Uri?) -> Unit)? = null
    private var result: Uri? = null

    fun start(
        activity: Activity, view: View, background: Int, beforeDraw: Runnable, budget: Long,
        progress: (String, Int, Int) -> Unit, complete: (Uri?) -> Unit
    ) {
        check(!started)
        started = true
        callback = complete
        val context = activity.applicationContext
        var height = 0
        try {
            val rowBytes = view.width.toLong() * 4
            val tileHeight = ScreenshotRenderer.TILE_HEIGHT
            val planBudget = if (rowBytes * tileHeight <= budget / 2) {
                rowBytes * MAX_HEIGHT
            } else budget
            ScreenshotRenderer.captureTilesStream(
                view, background, beforeDraw, planBudget,
                { queue.cancelled || activity.isFinishing || activity.isDestroyed || !view.isAttachedToWindow },
                onPlan = { width, rows ->
                    require(rows in 1..MAX_HEIGHT && width > 0)
                    require(width.toLong() * minOf(rows, 2 * tileHeight) * 4 <= budget)
                    height = rows
                    runCatching { progress("正在绘制长截图", 0, rows) }
                    if (!queue.cancelled) {
                        thread(name = "bhx-screenshot-png") {
                            var lastUpdate = 0L
                            val uri = try {
                                ScreenshotExporter.saveStream(
                                    context, decor, background, width, rows, queue::take,
                                    { saved, total ->
                                        val now = SystemClock.uptimeMillis()
                                        if (saved == total || now - lastUpdate >= 100L) {
                                            lastUpdate = now
                                            main.post {
                                                if (!queue.cancelled && callback != null) {
                                                    runCatching { progress("正在保存长截图", saved, total) }
                                                }
                                            }
                                        }
                                    }, { queue.cancelled }
                                )
                            } catch (error: Throwable) {
                                if (!queue.cancelled) ScreenshotLog.w("长截图流式保存失败 $error")
                                null
                            }
                            if (uri == null) queue.cancel()
                            main.post {
                                encoding = false
                                result = uri
                                finishIfReady(context)
                            }
                        }
                        encoding = true
                    }
                },
                onTile = { _, top, bitmap, resume ->
                    val last = top + bitmap.height == height
                    if (!queue.offer(bitmap, if (last) null else resume)) queue.cancel()
                    last || queue.cancelled
                },
                complete = { success ->
                    producerFinished = true
                    if (!success || !queue.confirm()) queue.cancel()
                    finishIfReady(context)
                }
            )
        } catch (error: Throwable) {
            ScreenshotLog.w("长截图流式绘制失败 $error")
            producerFinished = true
            queue.cancel()
            finishIfReady(context)
        }
    }

    fun cancel() = queue.cancel()

    private fun finishIfReady(context: Context) {
        if (!producerFinished || encoding) return
        val complete = callback ?: return
        callback = null
        val uri = result
        result = null
        if (!queue.cancelled) return complete(uri)
        if (uri != null) {
            runCatching { discardPublished(context, uri) }
                .onFailure { ScreenshotLog.w("无法启动长截图清理任务 ${it.javaClass.simpleName}") }
        }
        complete(null)
    }

    private companion object {
        const val MAX_HEIGHT = 131_072

        fun discardPublished(context: Context, uri: Uri) {
            thread(name = "bhx-screenshot-discard") {
                try {
                    val deleted = when (uri.scheme) {
                        ContentResolver.SCHEME_CONTENT -> context.contentResolver.delete(uri, null, null) > 0
                        ContentResolver.SCHEME_FILE -> uri.path?.let { File(it).delete() } == true
                        else -> false
                    }
                    if (!deleted) ScreenshotLog.w("取消长截图后未能删除已保存的图片")
                } catch (error: Throwable) {
                    ScreenshotLog.w("取消长截图后清理失败 ${error.javaClass.simpleName}")
                }
            }
        }
    }
}
