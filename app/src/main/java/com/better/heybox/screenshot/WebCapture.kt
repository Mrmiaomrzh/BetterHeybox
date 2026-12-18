@file:Suppress("DEPRECATION")
package com.better.heybox.screenshot

import android.app.Activity
import android.graphics.*
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.webkit.WebView
import kotlin.math.max
import kotlin.math.min
import com.better.heybox.util.ScreenshotLog

internal class WebCapture(
    private val activity: Activity, private val view: View, private val background: Int,
    private val budget: Long, private val refresh: (Runnable) -> Unit,
    private val complete: (List<Bitmap>?) -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private val web = view as? WebView
    private val savedX = view.scrollX
    private val savedY = view.scrollY
    private val verticalBar = view.isVerticalScrollBarEnabled
    private val horizontalBar = view.isHorizontalScrollBarEnabled
    private val tiles = mutableListOf<Bitmap>()
    private lateinit var plan: CapturePlan
    private var stopped = false
    private var drawn = 0
    private var hasContent = false
    private var restarts = 0
    private var previous: Long? = null
    private var picture: Picture? = null

    private fun height(): Int {
        if (web != null) return (web.contentHeight * web.scale).toInt()
        val raw = view.javaClass.getMethod("getContentHeight").invoke(view) as Number
        val scale = runCatching { view.javaClass.getMethod("getScale").invoke(view) as Number }.getOrNull()
        return (raw.toDouble() * (scale?.toDouble() ?: 1.0)).toInt()
    }

    private fun later(delay: Long = 0, block: () -> Unit) {
        if (stopped) return
        handler.postDelayed({
            if (!stopped) try {
                check(view.isAttachedToWindow && !activity.isDestroyed)
                block()
            } catch (error: Throwable) {
                ScreenshotLog.w("网页截图中止 $error")
                finish(false)
            }
        }, delay)
    }

    fun start() = later {
        check(view.width > 0 && view.height > 0)
        view.isVerticalScrollBarEnabled = false
        view.isHorizontalScrollBarEnabled = false
        if (web != null && web.settings.javaScriptEnabled) {
            var resolved = false
            fun ready(warm: Boolean) {
                if (resolved || stopped) return
                resolved = true
                if (warm) warmup(0) else stabilize(0, 0)
            }
            later(400) { ready(true) }
            web.evaluateJavascript("Array.from(document.images).some(i=>!i.complete || i.loading==='lazy')") {
                later { ready(it != "false") }
            }
        } else warmup(0)
    }

    private fun warmup(y: Int) {
        view.scrollTo(0, y)
        val next = y + maxOf(240, view.height * 3 / 4)
        if (y + view.height < height() && next > y) {
            later(90) { warmup(next) }
        } else {
            view.scrollTo(0, 0)
            later(260) { waitForImages(0) }
        }
    }

    private fun waitForImages(attempt: Int) {
        if (web == null || !web.settings.javaScriptEnabled || attempt >= 8) {
            refresh(Runnable { later { stabilize(0, 0) } })
            return
        }
        var handled = false
        fun resume(pending: Boolean) {
            if (handled || stopped) return
            handled = true
            later(if (pending) 180 else 0) { waitForImages(if (pending) attempt + 1 else 8) }
        }
        later(400) { resume(false) }
        web.evaluateJavascript("Array.from(document.images).some(i=>!i.complete)") { resume(it == "true") }
    }

    private fun stabilize(last: Int, tries: Int) {
        val total = height()
        if (total <= 0 || total != last) {
            check(tries < 12)
            later(160) { stabilize(total, tries + 1) }
            return
        }
        plan = CapturePlan(view.width, total, budget)
        picture = if (restarts == 0 && web != null && total.toLong() * view.width * 4 <= budget) {
            runCatching { web?.capturePicture() }.getOrNull()?.takeIf {
                it.width == plan.width && it.height == total
            }
        } else null
        ScreenshotLog.i("网页截图 $total px 离屏=${picture != null} 输出=${plan.outputWidth}x${plan.outputHeight}")
        step()
    }

    private fun restart() {
        check(restarts++ < 2) { "网页多次重排或无法校验" }
        tiles.forEach { it.recycle() }
        tiles.clear()
        picture = null
        previous = null
        hasContent = false
        drawn = 0
        later(180) { stabilize(0, 0) }
    }

    private fun step(retry: Int = 0) {
        if (height() != plan.height || view.width != plan.width) return restart()
        if (drawn == plan.height) {
            later(120) { if (height() == plan.height && hasContent) finish(true) else restart() }
            return
        }
        if (picture != null) {
            capture(drawn, 2048, retry)
            return
        }
        view.scrollTo(0, plan.scrollTarget(drawn, view.height))
        var ready = false
        fun sample() {
            if (ready || stopped) return
            ready = true
            later(if (retry == 0) 90L else 200L) { capture(view.scrollY, view.height, retry) }
        }
        later(300) { sample() }
        web?.postVisualStateCallback(drawn.toLong(), object : WebView.VisualStateCallback() {
            override fun onComplete(requestId: Long) = sample()
        })
    }

    private fun capture(actual: Int, viewport: Int, retry: Int) {
        val range = if (picture == null) plan.scrollSlice(drawn, actual, viewport)
                    else plan.slice(drawn, actual, viewport)
        if (range == null) {
            check(retry < 3) { "滚动未覆盖 $drawn" }
            later(150) { step(retry + 1) }
            return
        }
        val end = range.last + 1
        val rows = plan.row(end) - plan.row(drawn)
        if (rows == 0) { drawn = end; later { step() }; return }
        val tile = Bitmap.createBitmap(plan.outputWidth, rows, Bitmap.Config.ARGB_8888)
        val visible = Rect()
        val offset = drawn - actual
        val rect = Rect(0, offset, view.width, end - actual)
        if (picture == null && retry < 2 && view.getLocalVisibleRect(visible) &&
            visible.apply { offset(-view.scrollX, -actual) }.contains(rect)) {
            val pos = IntArray(2)
            view.getLocationInWindow(pos)
            rect.offset(pos[0], pos[1])
            try {
                PixelCopy.request(activity.window, rect, tile, { result ->
                    if (stopped || result != PixelCopy.SUCCESS || view.scrollY != actual) {
                        tile.recycle()
                        if (!stopped) later { if (retry < 1) step(retry + 1) else step(2) }
                    } else accept(tile, end, retry, pixelCopy = true)
                }, Handler(Looper.getMainLooper()))
                return
            } catch (_: IllegalArgumentException) { }
        }
        try {
            val canvas = Canvas(tile)
            canvas.drawColor(background)
            canvas.scale(tile.width.toFloat() / plan.width, rows.toFloat() / (end - drawn))
            canvas.translate(0f, -drawn.toFloat())
            picture?.let { canvas.drawPicture(it) } ?: view.draw(canvas)
        } catch (error: Throwable) {
            tile.recycle()
            throw error
        }
        accept(tile, end, retry)
    }

    private fun accept(tile: Bitmap, end: Int, retry: Int, pixelCopy: Boolean = false) {
        var owned = true
        try {
            val signature = signature(tile)
            val uniform = isUniform(tile)
            val suspect = uniform || signature == previous
            if (suspect && picture != null) {
                later { restart() }
                return
            }
            if (suspect && retry < 2) {
                later(160) { step(retry + 1) }
                return
            }
            if (pixelCopy && retry == 0 && hasBlankWebTail(tile.width, tile.height, tile::getPixel)) {
                ScreenshotLog.i("网页截图尾部近纯色，延迟重采 $drawn..<$end")
                later(160) { step(1) }
                return
            }
            hasContent = hasContent || !uniform
            tiles.add(tile)
            owned = false
            previous = signature
            drawn = end
            later { step() }
        } catch (_: Throwable) {
            finish(false)
        } finally {
            if (owned) tile.recycle()
        }
    }

    private fun isUniform(chunk: Bitmap): Boolean {
        val width = chunk.width
        val height = chunk.height
        val step = max(8, min(width, height) / 48)
        val reference = chunk.getPixel(0, 0)
        var sampled = 0
        var different = 0
        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                sampled++
                if (chunk.getPixel(x, y) != reference) {
                    different++
                }
                x += step
            }
            y += step
        }
        return sampled == 0 || different * 100 < sampled
    }

    private fun signature(chunk: Bitmap): Long {
        val width = chunk.width
        val height = chunk.height
        var hash = 1125899906842597L
        for (gy in 0 until 16) {
            val y = min(height - 1, gy * max(1, height / 16))
            for (gx in 0 until 16) {
                val x = min(width - 1, gx * max(1, width / 16))
                hash = hash * 31 + chunk.getPixel(x, y)
            }
        }
        return hash
    }

    fun cancel() = finish(false)

    private fun finish(success: Boolean) {
        if (stopped) return
        stopped = true
        handler.removeCallbacksAndMessages(null)
        picture = null
        runCatching { view.scrollTo(savedX, savedY) }
        runCatching { view.isVerticalScrollBarEnabled = verticalBar }
        runCatching { view.isHorizontalScrollBarEnabled = horizontalBar }
        if (!success) tiles.forEach { it.recycle() }
        complete(if (success) tiles else null)
    }
}

internal inline fun hasBlankWebTail(width: Int, height: Int, pixel: (Int, Int) -> Int): Boolean {
    if (height < 128 || width < 96) return false
    val depth = height / 8
    val base = pixel(width / 2, height - depth / 2)
    var different = 0
    for (row in 0 until 16) {
        val y = height - depth + (2 * row + 1) * depth / 32
        for (column in 0 until 96) {
            val color = pixel((2 * column + 1) * width / 192, y)
            if (kotlin.math.abs((color and 255) - (base and 255)) > 12 ||
                kotlin.math.abs((color shr 8 and 255) - (base shr 8 and 255)) > 12 ||
                kotlin.math.abs((color shr 16 and 255) - (base shr 16 and 255)) > 12
            ) {
                if (++different > 2 * 16) return false
            }
        }
    }
    return true
}
