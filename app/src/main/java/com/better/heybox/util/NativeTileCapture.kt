package com.better.heybox.util

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import com.better.heybox.screenshot.CapturePlan
import kotlin.math.min

internal fun drawNativeTile(
    unit: View,
    bgColor: Int,
    outWidth: Int,
    top: Int,
    rows: Int,
    scale: Double
): Bitmap {
    val tile = Bitmap.createBitmap(outWidth, rows, Bitmap.Config.ARGB_8888)
    try {
        val canvas = Canvas(tile)
        canvas.drawColor(bgColor)
        val save = canvas.save()
        canvas.translate(0f, -top.toFloat())
        canvas.scale(scale.toFloat(), scale.toFloat())
        unit.draw(canvas)
        canvas.restoreToCount(save)
    } catch (error: Throwable) {
        tile.recycle()
        throw error
    }
    return tile
}

internal class NativeTileCapture(
    private val view: View,
    private val background: Int,
    private val beforeDraw: Runnable,
    private val budget: Long,
    private val cancelled: () -> Boolean,
    private val onPlan: (outputWidth: Int, outputHeight: Int) -> Unit,
    private val onTile: (index: Int, top: Int, bitmap: Bitmap, resume: Runnable) -> Boolean,
    private val onFinished: (success: Boolean) -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private var plan: CapturePlan? = null
    private var done = 0
    private var delivered = 0
    private var finished = false
    private var paused = false
    private var pauseToken: Any? = null

    private var frameWidth = 0
    private var fixedHeight = false
    private var originalHeight = 0
    private var captureHeight = 0
    private var savedLeft = 0
    private var savedTop = 0
    private var savedRight = 0
    private var savedBottom = 0
    private var savedMeasuredWidth = 0
    private var savedMeasuredHeight = 0
    private var savedScrollX = 0
    private var savedScrollY = 0
    private var touching = false

    private val pauseWatcher = object : Runnable {
        override fun run() {
            if (finished || !paused) return
            if (isCancelled()) {
                finish(false)
                return
            }
            handler.postDelayed(this, PAUSE_POLL_MS)
        }
    }

    fun start() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { start() }
            return
        }
        frame()
    }

    private fun frame() {
        if (finished) return
        if (isCancelled()) {
            finish(false)
            return
        }
        val frameStart = SystemClock.uptimeMillis()
        try {
            prepare()
            var current = plan
            if (current == null) {
                val created = try {
                    CapturePlan(frameWidth, captureHeight, budget)
                } catch (error: Throwable) {
                    ScreenshotLog.w("原生分帧捕获无法规划输出: " + error.message)
                    finish(false)
                    return
                }
                plan = created
                current = created
                onPlan(created.outputWidth, created.outputHeight)
            } else if (current.width != frameWidth || current.height != captureHeight) {
                ScreenshotLog.w("原生分帧捕获尺寸变化，中止")
                finish(false)
                return
            }
            val active: CapturePlan = current ?: run {
                finish(false)
                return
            }
            while (done < active.outputHeight) {
                if (isCancelled()) {
                    finish(false)
                    return
                }
                val top = done
                val rows = min(ScreenshotRenderer.TILE_HEIGHT, active.outputHeight - done)
                val tile = drawNativeTile(
                    view, background, active.outputWidth, top, rows, active.scale
                )
                done += rows
                val token = Any()
                val resume = Runnable {
                    handler.post {
                        if (!finished && paused && pauseToken === token) {
                            paused = false
                            pauseToken = null
                            frame()
                        }
                    }
                }
                var more = true
                try {
                    more = onTile(delivered, top, tile, resume)
                } catch (error: Throwable) {
                    ScreenshotLog.w("原生分帧捕获 onTile 异常: " + error)
                    finish(false)
                    return
                }
                delivered++
                if (done >= active.outputHeight) break
                if (!more) {
                    paused = true
                    pauseToken = token
                    break
                }
                if (SystemClock.uptimeMillis() - frameStart >= FRAME_BUDGET_MS) break
            }
            restore()
            if (isCancelled()) {
                finish(false)
            } else if (done >= active.outputHeight) {
                finish(true)
            } else if (paused) {
                handler.removeCallbacks(pauseWatcher)
                handler.postDelayed(pauseWatcher, PAUSE_POLL_MS)
            } else {
                handler.postDelayed({ frame() }, FRAME_DELAY_MS)
            }
        } catch (error: Throwable) {
            ScreenshotLog.w("原生分帧捕获失败: " + error)
            finish(false)
        }
    }

    private fun prepare() {
        val width = view.width
        if (width <= 0) {
            throw IllegalStateException("view width <= 0")
        }
        frameWidth = width
        fixedHeight = ScreenshotSelectionManager.isWebView(view)
        savedLeft = view.left
        savedTop = view.top
        savedRight = view.right
        savedBottom = view.bottom
        savedMeasuredWidth = view.measuredWidth
        savedMeasuredHeight = view.measuredHeight
        savedScrollX = view.scrollX
        savedScrollY = view.scrollY
        originalHeight = view.height
        touching = true
        view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val measured = view.measuredHeight
        var height = if (fixedHeight) {
            originalHeight
        } else {
            ScreenshotRenderer.fallbackHeight(measured, originalHeight)
        }
        if (height <= 0) {
            throw IllegalStateException("view height <= 0")
        }
        view.layout(0, 0, width, height)
        runBeforeDraw()
        if (!fixedHeight) {
            try {
                view.measure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                )
                val remeasured = view.measuredHeight
                if (remeasured > 0) {
                    val next = ScreenshotRenderer.fallbackHeight(remeasured, originalHeight)
                    if (next > 0 && next != height) {
                        height = next
                        view.layout(0, 0, width, height)
                    }
                }
            } catch (ignored: Throwable) {
            }
        }
        runBeforeDraw()
        captureHeight = height
    }

    private fun runBeforeDraw() {
        try {
            beforeDraw.run()
        } catch (ignored: Throwable) {
        }
    }

    private fun restore() {
        if (!touching) return
        touching = false
        try {
            view.layout(savedLeft, savedTop, savedRight, savedBottom)
            if (savedMeasuredWidth > 0 && savedMeasuredHeight > 0
                && (view.measuredWidth != savedMeasuredWidth
                    || view.measuredHeight != savedMeasuredHeight)
            ) {
                try {
                    view.measure(
                        View.MeasureSpec.makeMeasureSpec(savedMeasuredWidth, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(savedMeasuredHeight, View.MeasureSpec.EXACTLY)
                    )
                    view.layout(savedLeft, savedTop, savedRight, savedBottom)
                } catch (ignored: Throwable) {
                }
            }
            try {
                view.scrollTo(savedScrollX, savedScrollY)
            } catch (ignored: Throwable) {
            }
        } catch (ignored: Throwable) {
        } finally {
            try {
                view.requestLayout()
            } catch (ignored: Throwable) {
            }
        }
    }

    private fun isCancelled(): Boolean {
        return try {
            cancelled()
        } catch (ignored: Throwable) {
            true
        }
    }

    private fun finish(success: Boolean) {
        if (finished) return
        finished = true
        paused = false
        pauseToken = null
        handler.removeCallbacksAndMessages(null)
        restore()
        try {
            onFinished(success)
        } catch (ignored: Throwable) {
        }
    }

    private companion object {
        private const val FRAME_BUDGET_MS = 8L
        private const val FRAME_DELAY_MS = 16L
        private const val PAUSE_POLL_MS = 100L
    }
}
