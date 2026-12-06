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
import java.io.OutputStream

object ScreenshotExporter {

    private const val TILE_HEIGHT = 2048
    private const val FOLDER_NAME = "Heybox"
    private const val FILE_PREFIX = "heybox_screenshot_"
    private const val MIME_TYPE = "image/png"

    private const val SHARE_DIR_NAME = "share"
    private const val SHARE_FILE_TTL_MS = 60L * 60L * 1000L

    private fun interface BitmapSink {
        @Throws(Exception::class)
        fun write(bitmap: Bitmap): Uri?
    }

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
        return exportWithDecor(screenshot, context, decor) { bitmap ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveToMediaStore(bitmap, context)
            } else {
                saveToLegacyStorage(bitmap, context)
            }
        }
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
        return exportWithDecor(screenshot, context, decor) { bitmap ->
            writeShareFile(bitmap, context)
        }
    }

    private fun exportWithDecor(
        screenshot: Bitmap,
        context: Context,
        decor: ScreenshotDecor?,
        sink: BitmapSink
    ): Uri? {
        var current = screenshot
        val owned = ArrayList<Bitmap>(2)
        try {
            if (decor != null && decor.shareUrl.isNotEmpty()
                && HeyboxPrefs.getBoolean(App.KEY_SCREENSHOT_QRCODE, false)
            ) {
                val withFooter = addShareFooter(current, context, decor)
                if (withFooter !== current) {
                    owned.add(withFooter)
                    current = withFooter
                }
            }
            if (HeyboxPrefs.getBoolean(App.KEY_SCREENSHOT_ADD_WATERMARK, false)) {
                val withMark = addWatermark(current, context)
                if (withMark !== current) {
                    owned.add(withMark)
                    current = withMark
                }
            }
            return sink.write(current)
        } catch (ignored: Throwable) {
            return null
        } finally {
            for (bitmap in owned) {
                if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }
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
        } catch (ignored: Throwable) {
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
    private fun writeShareFile(bitmap: Bitmap, context: Context): Uri? {
        val dir = shareDir(context) ?: return null
        pruneShareDir(dir)

        val outputFile = File(dir, FILE_PREFIX + System.currentTimeMillis() + ".png")
        val written: Boolean
        FileOutputStream(outputFile).use { out ->
            written = bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        if (!written) {
            outputFile.delete()
            return null
        }

        val uri = HostFileProvider.getUriForFile(context, outputFile)
        if (uri == null) {
            outputFile.delete()
        }
        return uri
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
    private fun saveToMediaStore(bitmap: Bitmap, context: Context): Uri? {
        val filename = FILE_PREFIX + System.currentTimeMillis() + ".png"

        val values = ContentValues()
        values.put(MediaStore.Images.Media.DISPLAY_NAME, filename)
        values.put(MediaStore.Images.Media.MIME_TYPE, MIME_TYPE)
        values.put(
            MediaStore.Images.Media.RELATIVE_PATH,
            Environment.DIRECTORY_PICTURES + File.separator + FOLDER_NAME
        )

        val collection =
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val itemUri = context.contentResolver.insert(collection, values) ?: return null

        context.contentResolver.openOutputStream(itemUri).use { out ->
            if (out == null) {
                return null
            }
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                return null
            }
        }
        return itemUri
    }

    @Throws(Exception::class)
    private fun saveToLegacyStorage(bitmap: Bitmap, context: Context): Uri? {
        val picturesDir = Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_PICTURES
        )
        val heyboxDir = File(picturesDir, FOLDER_NAME)
        if (!heyboxDir.exists() && !heyboxDir.mkdirs()) {
            return null
        }

        val filename = FILE_PREFIX + System.currentTimeMillis() + ".png"
        val outputFile = File(heyboxDir, filename)

        FileOutputStream(outputFile).use { out ->
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                return null
            }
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

    private fun addWatermark(source: Bitmap, context: Context): Bitmap {
        return try {
            val config = source.config ?: Bitmap.Config.ARGB_8888
            val watermarked = Bitmap.createBitmap(source.width, source.height, config)
            val canvas = Canvas(watermarked)
            drawBitmapTiled(canvas, source, 0f, 0f)

            val density = context.resources.displayMetrics.density
            var textSize = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, 11f, context.resources.displayMetrics
            )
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
            val x = if (left) margin else maxOf(margin, canvas.width - textWidth - margin)
            val y = canvas.height - maxOf(margin, paint.descent() + 2f)

            canvas.drawText(watermark, x, y, paint)
            watermarked
        } catch (ignored: Throwable) {
            source
        }
    }
}
