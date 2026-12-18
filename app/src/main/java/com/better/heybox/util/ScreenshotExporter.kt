package com.better.heybox.util

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.TypedValue
import com.better.heybox.App
import com.better.heybox.HeyboxPrefs
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.zip.Deflater
import kotlin.math.floor

object ScreenshotExporter {

    private const val TILE_HEIGHT = 2048
    private const val FOLDER_NAME = "Heybox"
    private const val FILE_PREFIX = "heybox_screenshot_"
    private const val MIME_TYPE = "image/png"

    private const val SHARE_DIR_NAME = "share"
    private const val SHARE_FILE_TTL_MS = 60L * 60L * 1000L
    private const val GAP_DP = 10f
    private const val PADDING_DP = 10f
    private const val PIXEL_BATCH_ROWS = 64
    private const val LONG_IMAGE_LEVEL = 3
    private const val LONG_IMAGE_MIN_HEIGHT = TILE_HEIGHT * 2

    private class TilePart(
        val bitmap: Bitmap,
        val top: Int,
        val width: Int,
        val height: Int
    )

    private class UnitLayout(val tiles: List<TilePart>, val width: Int, val height: Int) {
        var left: Int = 0
        var top: Int = 0
    }

    private class Layout(
        val units: List<UnitLayout>,
        val width: Int,
        val contentHeight: Int,
        val maxTileWidth: Int
    )

    private interface RowSource {
        val width: Int
        val height: Int
        val row: IntArray
        fun nextRow(): IntArray
        fun close() {}
    }

    private fun recycleSafely(bitmap: Bitmap?) {
        if (bitmap == null) return
        try {
            bitmap.recycle()
        } catch (ignored: Throwable) {
        }
    }

    private class LayoutRowCursor(
        private val layout: Layout,
        private val background: Int
    ) : RowSource {
        override val width = layout.width
        override val height = layout.contentHeight
        override val row = IntArray(layout.width)
        private val tilePixels = IntArray(layout.maxTileWidth * PIXEL_BATCH_ROWS)
        private var y = 0
        private var unitIndex = 0
        private var tileIndex = 0
        private var cachedTile: TilePart? = null
        private var cachedStartRow = 0
        private var cachedRows = 0

        fun seek(targetRow: Int) {
            require(targetRow in 0..layout.contentHeight) {
                "row out of range: $targetRow (0..${layout.contentHeight})"
            }
            y = targetRow
            var index = 0
            while (index < layout.units.size &&
                layout.units[index].top + layout.units[index].height <= targetRow
            ) {
                index++
            }
            unitIndex = index
            tileIndex = 0
            cachedTile = null
            cachedRows = 0
            if (index < layout.units.size) {
                val unit = layout.units[index]
                val unitRow = targetRow - unit.top
                if (unitRow >= 0) {
                    while (tileIndex < unit.tiles.size &&
                        unit.tiles[tileIndex].top + unit.tiles[tileIndex].height <= unitRow
                    ) {
                        tileIndex++
                    }
                }
            }
        }

        override fun nextRow(): IntArray {
            check(y < layout.contentHeight) { "cursor past the end: $y" }
            val currentY = y
            row.fill(background)
            while (unitIndex < layout.units.size) {
                val unit = layout.units[unitIndex]
                if (currentY < unit.top) break
                if (currentY >= unit.top + unit.height) {
                    unitIndex++
                    tileIndex = 0
                    cachedTile = null
                    continue
                }
                val unitRow = currentY - unit.top
                while (tileIndex < unit.tiles.size) {
                    val tile = unit.tiles[tileIndex]
                    if (unitRow < tile.top) break
                    if (unitRow >= tile.top + tile.height) {
                        tileIndex++
                        cachedTile = null
                        continue
                    }
                    val localRow = unitRow - tile.top
                    if (cachedTile !== tile ||
                        localRow < cachedStartRow ||
                        localRow >= cachedStartRow + cachedRows
                    ) {
                        val requested = minOf(PIXEL_BATCH_ROWS, tile.height - localRow)
                        tile.bitmap.getPixels(
                            tilePixels, 0, tile.width,
                            0, localRow, tile.width, requested
                        )
                        cachedTile = tile
                        cachedStartRow = localRow
                        cachedRows = requested
                    }
                    val sourceOffset = (localRow - cachedStartRow) * tile.width
                    val left = unit.left + (unit.width - tile.width) / 2
                    blendRow(row, left, tilePixels, sourceOffset, tile.width)
                    break
                }
                break
            }
            y = currentY + 1
            return row
        }
    }

    private class StreamingRowSource(
        override val width: Int,
        override val height: Int,
        private val background: Int,
        private val nextTile: () -> Bitmap
    ) : RowSource {
        override val row = IntArray(width)
        private val tilePixels = IntArray(width * PIXEL_BATCH_ROWS)
        private var current: Bitmap? = null
        private var currentRow = 0
        private var pendingRow = 0
        private var pendingRows = 0
        private var emitted = 0

        override fun nextRow(): IntArray {
            if (emitted >= height) throw IllegalStateException("stream rows exhausted")
            if (pendingRow >= pendingRows) loadBatch()
            val offset = pendingRow * width
            pendingRow++
            row.fill(background)
            blendRow(row, 0, tilePixels, offset, width)
            emitted++
            return row
        }

        private fun loadBatch() {
            var bitmap = current
            if (bitmap == null) {
                val candidate: Bitmap? = nextTile()
                if (candidate == null) throw IOException("stream tile unavailable")
                if (candidate.isRecycled || candidate.width != width || candidate.height <= 0) {
                    recycleSafely(candidate)
                    throw IllegalArgumentException("invalid stream tile")
                }
                current = candidate
                currentRow = 0
                bitmap = candidate
            }
            val rows = minOf(PIXEL_BATCH_ROWS, bitmap.height - currentRow, height - emitted)
            if (rows <= 0) throw IllegalStateException("empty stream tile")
            bitmap.getPixels(tilePixels, 0, width, 0, currentRow, width, rows)
            currentRow += rows
            if (currentRow >= bitmap.height || emitted + rows >= height) {
                current = null
                recycleSafely(bitmap)
            }
            pendingRow = 0
            pendingRows = rows
        }

        override fun close() {
            val bitmap = current
            current = null
            recycleSafely(bitmap)
        }
    }

    private object ExportCancelled : RuntimeException()

    private class WatermarkSpec(
        val paint: Paint,
        val text: String,
        val x: Float,
        val baseline: Float,
        val top: Int
    )

    @JvmStatic
    fun saveScreenshot(screenshot: Bitmap?, context: Context?): Uri? {
        return saveScreenshot(screenshot, context, null)
    }

    @JvmStatic
    fun saveScreenshot(
        screenshot: Bitmap?, context: Context?, decor: ScreenshotDecor?
    ): Uri? {
        if (screenshot == null || context == null || screenshot.isRecycled) {
            return null
        }
        return exportParts(listOf(listOf(screenshot)), context, enabledDecor(decor), false, Color.TRANSPARENT)
    }

    @JvmStatic
    fun prepareShareScreenshot(screenshot: Bitmap?, context: Context?): Uri? {
        return prepareShareScreenshot(screenshot, context, null)
    }

    @JvmStatic
    fun prepareShareScreenshot(
        screenshot: Bitmap?, context: Context?, decor: ScreenshotDecor?
    ): Uri? {
        if (screenshot == null || context == null || screenshot.isRecycled) {
            return null
        }
        return exportParts(listOf(listOf(screenshot)), context, enabledDecor(decor), true, Color.TRANSPARENT)
    }

    @JvmStatic
    fun exportParts(
        parts: List<List<Bitmap>>,
        context: Context,
        decor: ScreenshotDecor?,
        cache: Boolean,
        background: Int,
        progress: ((Int, Int) -> Unit)? = null,
        cancelled: () -> Boolean = { false }
    ): Uri? {
        return try {
            if (cancelled()) return null
            val layout = layoutParts(parts, context) ?: return null
            if (cache) {
                writeShareFile(context) { out ->
                    encode(layout, context, decor, background, out, progress, cancelled)
                }
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveToMediaStore(context) { out ->
                    encode(layout, context, decor, background, out, progress, cancelled)
                }
            } else {
                saveToLegacyStorage(context) { out ->
                    encode(layout, context, decor, background, out, progress, cancelled)
                }
            }
        } catch (ignored: Throwable) {
            null
        }
    }

    internal fun saveStream(
        context: Context,
        decor: ScreenshotDecor?,
        background: Int,
        width: Int,
        height: Int,
        nextTile: () -> Bitmap,
        progress: (Int, Int) -> Unit,
        cancelled: () -> Boolean
    ): Uri? {
        if (width <= 0 || height <= 0) return null
        return try {
            if (cancelled()) return null
            val opaque = (background ushr 24) == 0xFF
            val source = StreamingRowSource(width, height, background, nextTile)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    saveToMediaStore(context) { out ->
                        encode(source, context, decor, background, out, progress, cancelled, opaque)
                    }
                } else {
                    saveToLegacyStorage(context) { out ->
                        encode(source, context, decor, background, out, progress, cancelled, opaque)
                    }
                }
            } finally {
                source.close()
            }
        } catch (ignored: Throwable) {
            null
        }
    }

    private fun layoutParts(parts: List<List<Bitmap>>, context: Context): Layout? {
        val units = ArrayList<UnitLayout>()
        var maxTileWidth = 0
        for (group in parts) {
            if (group.isEmpty()) continue
            var width = 0
            var height = 0
            val tiles = ArrayList<TilePart>()
            for (bitmap in group) {
                if (bitmap.isRecycled || bitmap.width <= 0 || bitmap.height <= 0) {
                    return null
                }
                width = maxOf(width, bitmap.width)
                maxTileWidth = maxOf(maxTileWidth, bitmap.width)
                tiles.add(TilePart(bitmap, height, bitmap.width, bitmap.height))
                height += bitmap.height
            }
            if (width <= 0 || height <= 0) continue
            units.add(UnitLayout(tiles, width, height))
        }
        if (units.isEmpty()) return null

        val density = context.resources.displayMetrics.density
        val multi = units.size > 1
        val gap = if (multi) maxOf(1, (GAP_DP * density).toInt()) else 0
        val padding = if (multi) maxOf(0, (PADDING_DP * density).toInt()) else 0
        val contentWidth = units.maxOf { it.width }
        val width = contentWidth + padding * 2
        var y = padding
        for (index in units.indices) {
            val unit = units[index]
            unit.left = padding + (contentWidth - unit.width) / 2
            unit.top = y
            y += unit.height
            if (index != units.lastIndex) y += gap
        }
        val contentHeight = y + padding
        if (width <= 0 || contentHeight <= 0) return null
        return Layout(units, width, contentHeight, maxTileWidth)
    }

    private fun isCompletelyOpaque(
        layout: Layout,
        background: Int,
        cancelled: () -> Boolean
    ): Boolean {
        if ((background ushr 24) == 0xFF) return true
        val cursor = LayoutRowCursor(layout, background)
        for (y in 0 until layout.contentHeight) {
            if (cancelled()) throw ExportCancelled
            val row = cursor.nextRow()
            for (pixel in row) {
                if ((pixel ushr 24) != 0xFF) return false
            }
        }
        return true
    }

    private fun blendRow(
        dst: IntArray, left: Int, src: IntArray, srcOffset: Int, width: Int
    ) {
        for (i in 0 until width) {
            val s = src[srcOffset + i]
            val sa = s ushr 24
            if (sa == 0) continue
            val pos = left + i
            val d = dst[pos]
            if (sa == 255) {
                dst[pos] = s
                continue
            }
            val da = d ushr 24
            if (da == 0) {
                dst[pos] = s
                continue
            }
            if (da == 255) {
                val inv = 255 - sa
                val r = (((s shr 16) and 0xFF) * sa + ((d shr 16) and 0xFF) * inv + 127) / 255
                val g = (((s shr 8) and 0xFF) * sa + ((d shr 8) and 0xFF) * inv + 127) / 255
                val b = ((s and 0xFF) * sa + (d and 0xFF) * inv + 127) / 255
                dst[pos] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            } else {
                val inv = 255 - sa
                val outA = (sa * 255 + da * inv + 127) / 255
                val denom = outA * 255
                val half = denom / 2
                val r = (((s shr 16) and 0xFF) * sa * 255 + ((d shr 16) and 0xFF) * da * inv + half) / denom
                val g = (((s shr 8) and 0xFF) * sa * 255 + ((d shr 8) and 0xFF) * da * inv + half) / denom
                val b = ((s and 0xFF) * sa * 255 + (d and 0xFF) * da * inv + half) / denom
                dst[pos] = (outA shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
    }

    private fun watermarkSpec(context: Context, width: Int, height: Int): WatermarkSpec {
        val metrics = context.resources.displayMetrics
        val density = metrics.density
        var textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 11f, metrics)
        if (textSize <= 0f) {
            textSize = 11f * density
        }

        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.argb(110, 0, 0, 0)
        paint.textSize = textSize
        paint.setShadowLayer(maxOf(1f, density), 0f, 0f, Color.argb(60, 255, 255, 255))

        val custom = (HeyboxPrefs.getString(App.KEY_SCREENSHOT_WATERMARK_TEXT, "") ?: "").trim()
        val watermark = if (custom.isEmpty()) "BetterHeybox" else custom
        val textWidth = paint.measureText(watermark)
        val margin = 8f * density
        val left = HeyboxPrefs.getBoolean(App.KEY_SCREENSHOT_WATERMARK_LEFT, false)
        val x = if (left) margin else maxOf(margin, width - textWidth - margin)
        val baseline = height - maxOf(margin, paint.descent() + 2f)
        val radius = maxOf(1f, density)
        val top = floor((baseline + paint.ascent() - radius).toDouble()).toInt() - 2
        return WatermarkSpec(paint, watermark, x, baseline, top.coerceAtLeast(0))
    }

    private fun enabledDecor(decor: ScreenshotDecor?): ScreenshotDecor? =
        decor?.takeIf { HeyboxPrefs.getBoolean(App.KEY_SCREENSHOT_QRCODE, false) }

    private fun encode(
        layout: Layout,
        context: Context,
        decor: ScreenshotDecor?,
        background: Int,
        out: OutputStream,
        progress: ((Int, Int) -> Unit)?,
        cancelled: () -> Boolean
    ) {
        val opaque = isCompletelyOpaque(layout, background, cancelled)
        encode(
            LayoutRowCursor(layout, background), context, decor, background,
            out, progress, cancelled, opaque
        )
    }

    private fun encode(
        source: RowSource,
        context: Context,
        decor: ScreenshotDecor?,
        background: Int,
        out: OutputStream,
        progress: ((Int, Int) -> Unit)?,
        cancelled: () -> Boolean,
        opaque: Boolean
    ) {
        try {
            val density = context.resources.displayMetrics.density
            val hasFooter = !decor?.shareUrl.isNullOrBlank()
            val footerHeight = if (hasFooter) {
                val pad = (12f * density).toInt().coerceAtLeast(12)
                val qrSize = (72f * density).toInt().coerceAtLeast(144)
                qrSize + pad * 2
            } else {
                0
            }
            val finalHeight = source.height + footerHeight
            val width = source.width

            val watermark = if (HeyboxPrefs.getBoolean(App.KEY_SCREENSHOT_ADD_WATERMARK, false)) {
                watermarkSpec(context, width, finalHeight)
            } else {
                null
            }

            var bandTop = if (hasFooter) source.height else finalHeight
            if (watermark != null) {
                bandTop = minOf(bandTop, watermark.top)
            }
            bandTop = bandTop.coerceIn(0, finalHeight)
            val bandHeight = finalHeight - bandTop
            var band: Bitmap? = null
            try {
                if (cancelled()) throw ExportCancelled
                if (bandHeight > 0) {
                    band = Bitmap.createBitmap(width, bandHeight, Bitmap.Config.ARGB_8888)
                }
                val level = if (finalHeight >= LONG_IMAGE_MIN_HEIGHT) {
                    LONG_IMAGE_LEVEL
                } else {
                    Deflater.DEFAULT_COMPRESSION
                }
                PngWriter(out, width, finalHeight, level, opaque).use { png ->
                    var written = 0
                    fun emit(pixels: IntArray) {
                        png.writeRow(pixels)
                        written++
                        progress?.invoke(written, finalHeight)
                    }
                    for (y in 0 until source.height) {
                        if (cancelled()) throw ExportCancelled
                        val pixels = source.nextRow()
                        if (cancelled()) throw ExportCancelled
                        if (band != null && y >= bandTop) {
                            band.setPixels(pixels, 0, width, 0, y - bandTop, width, 1)
                        } else {
                            emit(pixels)
                        }
                    }
                    if (band != null) {
                        val canvas = Canvas(band)
                        if (hasFooter) {
                            drawFooterBand(canvas, context, decor!!, source.height - bandTop, footerHeight)
                        }
                        if (watermark != null) {
                            canvas.drawText(
                                watermark.text, watermark.x, watermark.baseline - bandTop,
                                watermark.paint
                            )
                        }
                        val bandRow = source.row
                        for (i in 0 until bandHeight) {
                            if (cancelled()) throw ExportCancelled
                            band.getPixels(bandRow, 0, width, 0, i, width, 1)
                            emit(bandRow)
                        }
                    }
                    if (cancelled()) throw ExportCancelled
                }
            } finally {
                recycleSafely(band)
            }
        } finally {
            source.close()
        }
    }

    fun appendShareFooter(source: Bitmap, context: Context, decor: ScreenshotDecor): Bitmap {
        return addShareFooter(source, context, decor)
    }

    private fun drawBitmapTiled(canvas: Canvas, bitmap: Bitmap, left: Float, top: Float) {
        var y = 0
        while (y < bitmap.height) {
            val bottom = minOf(bitmap.height, y + TILE_HEIGHT)
            val src = android.graphics.Rect(0, y, bitmap.width, bottom)
            val dst = android.graphics.RectF(left, top + y, left + bitmap.width, top + bottom)
            canvas.drawBitmap(bitmap, src, dst, null)
            y = bottom
        }
    }

    private fun addShareFooter(
        source: Bitmap, context: Context, decor: ScreenshotDecor
    ): Bitmap {
        val density = context.resources.displayMetrics.density
        val pad = (12f * density).toInt().coerceAtLeast(12)
        val qrSize = (72f * density).toInt().coerceAtLeast(144)
        val footerHeight = qrSize + pad * 2
        val width = source.width
        val config = source.config ?: Bitmap.Config.ARGB_8888
        val output = Bitmap.createBitmap(width, source.height + footerHeight, config)
        val canvas = Canvas(output)
        drawBitmapTiled(canvas, source, 0f, 0f)
        drawFooterBand(canvas, context, decor, source.height, footerHeight)
        return output
    }

    fun paintShareFooterBand(
        target: Bitmap, context: Context, decor: ScreenshotDecor, top: Int, bandHeight: Int
    ) {
        if (target.isRecycled || bandHeight <= 0) {
            return
        }
        val safeTop = top.coerceIn(0, target.height - 1)
        val safeHeight = bandHeight.coerceAtMost(target.height - safeTop)
        drawFooterBand(Canvas(target), context, decor, safeTop, safeHeight)
    }

    private fun drawFooterBand(
        canvas: Canvas, context: Context, decor: ScreenshotDecor, topPx: Int, bandHeight: Int
    ) {
        val density = context.resources.displayMetrics.density
        val width = canvas.width
        val pad = (12f * density).toInt().coerceAtLeast(12)
        val qrSize = minOf(
            (72f * density).toInt().coerceAtLeast(144),
            (bandHeight - pad * 2).coerceAtLeast(pad)
        )
        val top = topPx.toFloat()
        val bottom = (topPx + bandHeight).toFloat()
        canvas.drawRect(0f, top, width.toFloat(), bottom, Paint().apply { color = Color.WHITE })
        canvas.drawRect(
            0f, top, width.toFloat(), top + maxOf(1f, density),
            Paint().apply { color = Color.argb(24, 0, 0, 0) }
        )

        val qr = try {
            encodeQr(decor.shareUrl, qrSize)
        } catch (error: Throwable) {
            android.util.Log.w("BetterHeybox", "截图二维码编码失败 ${error.javaClass.simpleName}")
            null
        }
        if (qr != null) {
            canvas.drawBitmap(qr, pad.toFloat(), top + pad, null)
            qr.recycle()
        }

        val textLeft = (if (qr != null) pad + qrSize + pad else pad).toFloat()
        val textRight = width - pad
        val maxWidth = (textRight - textLeft).coerceAtLeast(1f)

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(24, 24, 24)
            textSize = 14f * density
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(140, 140, 140)
            textSize = 11f * density
        }

        val title = EmojiTextRenderer.ellipsize(
            EmojiTextRenderer.pieces(context, decor.title), titlePaint, maxWidth
        )
        val subtitle = EmojiTextRenderer.ellipsize(
            EmojiTextRenderer.pieces(context, decor.subtitle), subPaint, maxWidth
        )
        val titleY = top + pad + titlePaint.textSize + density * 6f
        val subY = titleY + subPaint.textSize + density * 8f
        EmojiTextRenderer.draw(canvas, title, textLeft, titleY, titlePaint)
        EmojiTextRenderer.draw(canvas, subtitle, textLeft, subY, subPaint)
    }

    private fun encodeQr(content: String, size: Int): Bitmap? {
        val hints = HashMap<EncodeHintType, Any>()
        hints[EncodeHintType.MARGIN] = 1
        hints[EncodeHintType.CHARACTER_SET] = "UTF-8"
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size, hints)
        val pixels = IntArray(size * size)
        for (y in 0 until size) {
            val offset = y * size
            for (x in 0 until size) {
                pixels[offset + x] = if (matrix.get(x, y)) Color.BLACK else Color.WHITE
            }
        }
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        bitmap.setPixels(pixels, 0, size, 0, 0, size, size)
        return bitmap
    }

    @Throws(Exception::class)
    private fun writeShareFile(context: Context, write: (OutputStream) -> Unit): Uri? {
        val dir = shareDir(context) ?: return null
        pruneShareDir(dir)

        val outputFile = File(dir, FILE_PREFIX + System.currentTimeMillis() + ".png")
        try {
            FileOutputStream(outputFile).use { out ->
                write(out)
            }
            val uri = HostFileProvider.getUriForFile(context, outputFile)
            if (uri == null) {
                outputFile.delete()
            }
            return uri
        } catch (error: Throwable) {
            outputFile.delete()
            throw error
        }
    }

    private fun shareDir(context: Context): File? {
        val base = context.cacheDir ?: return null
        val dir = File(base, SHARE_DIR_NAME)
        if (!dir.exists() && !dir.mkdirs()) {
            return null
        }
        return dir
    }

    private fun pruneShareDir(dir: File) {
        try {
            val files = dir.listFiles() ?: return
            val deadline = System.currentTimeMillis() - SHARE_FILE_TTL_MS
            for (file in files) {
                if (file.isFile && file.lastModified() < deadline) {
                    file.delete()
                }
            }
        } catch (ignored: Throwable) {
        }
    }

    @JvmStatic
    fun shareScreenshot(context: Context?, uri: Uri?) {
        if (context == null || uri == null) {
            return
        }
        try {
            val intent = Intent(Intent.ACTION_SEND)
            intent.type = MIME_TYPE
            intent.putExtra(Intent.EXTRA_STREAM, uri)
            intent.clipData = ClipData.newRawUri("screenshot", uri)
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val chooser = Intent.createChooser(intent, "分享截图")
            chooser.addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK
                        or Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            context.startActivity(chooser)
        } catch (ignored: Throwable) {
        }
    }

    @Throws(Exception::class)
    private fun saveToMediaStore(context: Context, write: (OutputStream) -> Unit): Uri? {
        val filename = FILE_PREFIX + System.currentTimeMillis() + ".png"

        val values = ContentValues()
        values.put(MediaStore.Images.Media.DISPLAY_NAME, filename)
        values.put(MediaStore.Images.Media.MIME_TYPE, MIME_TYPE)
        values.put(
            MediaStore.Images.Media.RELATIVE_PATH,
            Environment.DIRECTORY_PICTURES + File.separator + FOLDER_NAME
        )
        values.put(MediaStore.Images.Media.IS_PENDING, 1)

        val collection =
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val itemUri = context.contentResolver.insert(collection, values) ?: return null

        try {
            val out = context.contentResolver.openOutputStream(itemUri)
                ?: throw IOException("Unable to open MediaStore output")
            out.use {
                write(out)
            }
            val publish = ContentValues()
            publish.put(MediaStore.Images.Media.IS_PENDING, 0)
            if (context.contentResolver.update(itemUri, publish, null, null) <= 0) {
                throw IOException("Unable to publish MediaStore image")
            }
        } catch (error: Throwable) {
            try {
                context.contentResolver.delete(itemUri, null, null)
            } catch (ignored: Throwable) {
            }
            throw error
        }
        return itemUri
    }

    @Throws(Exception::class)
    private fun saveToLegacyStorage(context: Context, write: (OutputStream) -> Unit): Uri? {
        val picturesDir = Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_PICTURES
        )
        val heyboxDir = File(picturesDir, FOLDER_NAME)
        if (!heyboxDir.exists() && !heyboxDir.mkdirs()) {
            return null
        }

        val filename = FILE_PREFIX + System.currentTimeMillis() + ".png"
        val outputFile = File(heyboxDir, filename)

        try {
            FileOutputStream(outputFile).use { out ->
                write(out)
            }
        } catch (error: Throwable) {
            outputFile.delete()
            throw error
        }

        val values = ContentValues()
        values.put(MediaStore.Images.Media.DISPLAY_NAME, filename)
        values.put(MediaStore.Images.Media.MIME_TYPE, MIME_TYPE)
        values.put(MediaStore.Images.Media.DATA, outputFile.absolutePath)
        try {
            val registered = context.contentResolver
                .insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            if (registered != null) {
                return registered
            }
        } catch (ignored: Throwable) {
        }
        return Uri.fromFile(outputFile)
    }
}
