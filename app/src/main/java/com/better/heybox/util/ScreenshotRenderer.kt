@file:Suppress("DEPRECATION")
package com.better.heybox.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import java.util.ArrayDeque
import kotlin.math.min
import com.better.heybox.screenshot.CapturePlan

object ScreenshotRenderer {

    private const val MAX_UNIT_PIXELS = 20_000_000L
    internal const val TILE_HEIGHT = 2048
    private const val EXPAND_NODES = 600

    class FoldedText {
        val relaxed = ArrayList<TextView>()
        val maxLines = ArrayList<Int>()
        val ellipsize = ArrayList<TextUtils.TruncateAt?>()
        var clicked = false

        fun restore() {
            for (i in relaxed.indices) {
                try {
                    relaxed[i].maxLines = maxLines[i]
                    relaxed[i].ellipsize = ellipsize[i]
                } catch (ignored: Throwable) {
                }
            }
            relaxed.clear()
            maxLines.clear()
            ellipsize.clear()
        }
    }

    @JvmStatic
    fun expandFoldedTexts(units: List<View>?): FoldedText {
        val state = FoldedText()
        if (units == null) {
            return state
        }
        for (unit in units) {
            try {
                relaxFoldedText(unit, state)
                if (clickExpandControl(unit)) {
                    state.clicked = true
                }
            } catch (ignored: Throwable) {
            }
        }
        return state
    }

    private fun relaxFoldedText(root: View, state: FoldedText) {
        val queue = ArrayDeque<View>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited++ < EXPAND_NODES) {
            val current = queue.poll()
            if (current is TextView) {
                val text = current
                val lines = text.maxLines
                if (lines > 0 && lines != Int.MAX_VALUE) {
                    state.relaxed.add(text)
                    state.maxLines.add(lines)
                    state.ellipsize.add(text.ellipsize)
                    text.maxLines = Int.MAX_VALUE
                    text.ellipsize = null
                }
            }
            if (current is ViewGroup) {
                val group = current
                for (i in 0 until group.childCount) {
                    queue.add(group.getChildAt(i))
                }
            }
        }
    }

    private fun clickExpandControl(root: View): Boolean {
        val queue = ArrayDeque<View>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited++ < EXPAND_NODES) {
            val current = queue.poll()
            if (current is TextView && current.isShown && current.isClickable) {
                val raw: CharSequence? = current.text
                val text = raw?.toString()?.trim() ?: ""
                if (text.isNotEmpty() && text.length <= 12
                    && (text.contains("展开全文") || text.contains("展开剩余")
                        || text == "全文")
                ) {
                    current.performClick()
                    return true
                }
            }
            if (current is ViewGroup) {
                val group = current
                for (i in 0 until group.childCount) {
                    queue.add(group.getChildAt(i))
                }
            }
        }
        return false
    }

    @JvmStatic
    fun backgroundColor(context: Context): Int {
        return try {
            val value = TypedValue()
            if (context.theme.resolveAttribute(android.R.attr.colorBackground, value, true)) {
                if (value.type >= TypedValue.TYPE_FIRST_COLOR_INT
                    && value.type <= TypedValue.TYPE_LAST_COLOR_INT
                ) {
                    return value.data
                }
                if (value.resourceId != 0) {
                    return context.resources.getColor(value.resourceId)
                }
            }
            Color.WHITE
        } catch (ignored: Throwable) {
            Color.WHITE
        }
    }

    internal fun fallbackHeight(measured: Int, originalHeight: Int): Int {
        if (originalHeight <= 0) {
            return measured
        }
        if (measured <= 0 || measured < originalHeight * 0.6f) {
            return originalHeight
        }
        return measured
    }

    @JvmStatic
    @JvmOverloads
    fun captureUnit(unit: View?, bgColor: Int, beforeDraw: Runnable? = null): Bitmap? {
        if (unit == null) return null
        return captureTiles(unit, bgColor, beforeDraw ?: Runnable {}, MAX_UNIT_PIXELS * 4,
            tileHeight = Int.MAX_VALUE)?.singleOrNull()
    }

    @JvmStatic
    fun captureTiles(
        unit: View,
        bgColor: Int,
        beforeDraw: Runnable,
        maxBytes: Long,
        tileHeight: Int = TILE_HEIGHT
    ): List<Bitmap>? {
        val width = unit.width
        if (width <= 0 || maxBytes < 4L || tileHeight <= 0) {
            return null
        }
        val fixedHeight = ScreenshotSelectionManager.isWebView(unit)
        val originalHeight = unit.height
        var height = originalHeight
        val savedLeft = unit.left
        val savedTop = unit.top
        val savedRight = unit.right
        val savedBottom = unit.bottom
        val savedMeasuredWidth = unit.measuredWidth
        val savedMeasuredHeight = unit.measuredHeight
        try {
            unit.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            val measured = unit.measuredHeight
            if (!fixedHeight) {
                height = fallbackHeight(measured, originalHeight)
            }
            if (height <= 0) {
                return null
            }
            unit.layout(0, 0, width, height)

            runBeforeDraw(beforeDraw)
            if (!fixedHeight) {
                try {
                    unit.measure(
                        View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
                    )
                    val remeasured = unit.measuredHeight
                    if (remeasured > 0) {
                        val nextHeight = fallbackHeight(remeasured, originalHeight)
                        if (nextHeight > 0) {
                            height = nextHeight
                            unit.layout(0, 0, width, height)
                        }
                    }
                } catch (ignored: Throwable) {
                }
            }
            runBeforeDraw(beforeDraw)

            var scale = CapturePlan(width, height, maxBytes).scale
            val maxPixels = maxBytes / 4L
            var lastOom: OutOfMemoryError? = null
            var attempts = 0
            while (scale > 0.0 && attempts++ < 16) {
                val outWidth = (width * scale).toInt()
                val outHeight = (height * scale).toInt()
                if (outWidth < min(width, 320) || outHeight < 1) {
                    break
                }
                if (outWidth.toLong() * outHeight.toLong() > maxPixels) {
                    scale *= 0.98
                    continue
                }
                val tiles = ArrayList<Bitmap>()
                var ok = true
                try {
                    var top = 0
                    while (top < outHeight) {
                        val rows = min(tileHeight, outHeight - top)
                        tiles.add(drawNativeTile(unit, bgColor, outWidth, top, rows, scale))
                        top += rows
                    }
                } catch (oom: OutOfMemoryError) {
                    lastOom = oom
                    ok = false
                } catch (ignored: Throwable) {
                    recycleTiles(tiles)
                    return null
                }
                if (ok) {
                    if (ScreenshotSelectionManager.DEBUG) {
                        ScreenshotLog.i("截图诊断 单元分块 " + unit.javaClass.simpleName
                                    + " 原 " + width + "x" + height
                                    + " -> 输出 " + outWidth + "x" + outHeight
                                    + " 分块=" + tiles.size + " 缩放=" + scale
                        )
                    }
                    return tiles
                }
                recycleTiles(tiles)
                ScreenshotLog.i("截图诊断 单元分块内存不足，降级绘制 scale=" + scale)
                scale *= 0.75
            }
            if (lastOom != null) {
                ScreenshotLog.w("截图诊断 单元分块失败 oom=" + lastOom.message)
            }
            return null
        } catch (ignored: Throwable) {
            return null
        } finally {
            restoreUnit(
                unit, savedLeft, savedTop, savedRight, savedBottom,
                savedMeasuredWidth, savedMeasuredHeight
            )
        }
    }

    @JvmStatic
    fun captureTilesAsync(
        view: View,
        background: Int,
        beforeDraw: Runnable,
        budget: Long,
        cancelled: () -> Boolean,
        progress: (Int, Int) -> Unit,
        complete: (List<Bitmap>?) -> Unit
    ) {
        val collected = ArrayList<Bitmap>()
        var totalHeight = 0
        fun notifyProgress(doneRows: Int) {
            try {
                progress(doneRows, totalHeight)
            } catch (ignored: Throwable) {
            }
        }
        NativeTileCapture(
            view = view,
            background = background,
            beforeDraw = beforeDraw,
            budget = budget,
            cancelled = cancelled,
            onPlan = { _, outputHeight ->
                totalHeight = outputHeight
                notifyProgress(0)
            },
            onTile = { _, top, bitmap, _ ->
                collected.add(bitmap)
                notifyProgress(top + bitmap.height)
                true
            },
            onFinished = { success ->
                if (success && collected.isNotEmpty()) {
                    val result = ArrayList(collected)
                    collected.clear()
                    try {
                        complete(result)
                    } catch (ignored: Throwable) {
                    }
                } else {
                    for (tile in collected) {
                        try {
                            tile.recycle()
                        } catch (ignored: Throwable) {
                        }
                    }
                    collected.clear()
                    try {
                        complete(null)
                    } catch (ignored: Throwable) {
                    }
                }
            }
        ).start()
    }

    @JvmStatic
    fun captureTilesStream(
        view: View,
        background: Int,
        beforeDraw: Runnable,
        budget: Long,
        cancelled: () -> Boolean,
        onPlan: (outputWidth: Int, outputHeight: Int) -> Unit,
        onTile: (index: Int, top: Int, bitmap: Bitmap, resume: Runnable) -> Boolean,
        complete: (success: Boolean) -> Unit
    ) {
        NativeTileCapture(
            view = view,
            background = background,
            beforeDraw = beforeDraw,
            budget = budget,
            cancelled = cancelled,
            onPlan = onPlan,
            onTile = onTile,
            onFinished = { success ->
                try {
                    complete(success)
                } catch (ignored: Throwable) {
                }
            }
        ).start()
    }

    private fun runBeforeDraw(beforeDraw: Runnable) {
        try {
            beforeDraw.run()
        } catch (ignored: Throwable) {
        }
    }

    private fun recycleTiles(tiles: List<Bitmap>) {
        for (tile in tiles) {
            try {
                tile.recycle()
            } catch (ignored: Throwable) {
            }
        }
    }

    private fun restoreUnit(
        unit: View,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        measuredWidth: Int,
        measuredHeight: Int
    ) {
        try {
            unit.layout(left, top, right, bottom)
            if (measuredWidth > 0 && measuredHeight > 0
                && (unit.measuredWidth != measuredWidth || unit.measuredHeight != measuredHeight)
            ) {
                try {
                    unit.measure(
                        View.MeasureSpec.makeMeasureSpec(measuredWidth, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(measuredHeight, View.MeasureSpec.EXACTLY)
                    )
                    unit.layout(left, top, right, bottom)
                } catch (ignored: Throwable) {
                }
            }
        } catch (ignored: Throwable) {
        } finally {
            try {
                unit.requestLayout()
            } catch (ignored: Throwable) {
            }
        }
    }
}
