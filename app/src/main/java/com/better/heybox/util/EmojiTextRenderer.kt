package com.better.heybox.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.LruCache
import java.io.File

object EmojiTextRenderer {

    private val tokenRegex = Regex("\\[[^\\[\\]\\s]{1,64}]")
    private val bitmapCache = object : LruCache<String, Bitmap>(128) {}

    sealed class Piece {
        data class Text(val text: String) : Piece()
        data class Emoji(val bitmap: Bitmap) : Piece()
    }

    fun pieces(context: Context, text: String): List<Piece> {
        if (text.isEmpty()) return emptyList()
        val out = ArrayList<Piece>()
        var last = 0
        for (match in tokenRegex.findAll(text)) {
            if (match.range.first > last) {
                out += Piece.Text(text.substring(last, match.range.first))
            }
            val bitmap = bitmap(context, match.value)
            if (bitmap != null) {
                out += Piece.Emoji(bitmap)
            } else {
                out += Piece.Text(match.value)
            }
            last = match.range.last + 1
        }
        if (last < text.length) {
            out += Piece.Text(text.substring(last))
        }
        return out
    }

    fun measure(pieces: List<Piece>, paint: Paint): Float {
        var width = 0f
        for (piece in pieces) {
            width += when (piece) {
                is Piece.Text -> paint.measureText(piece.text)
                is Piece.Emoji -> emojiSize(paint)
            }
        }
        return width
    }

    fun ellipsize(pieces: List<Piece>, paint: Paint, maxWidth: Float): List<Piece> {
        if (maxWidth <= 0f || pieces.isEmpty()) return emptyList()
        if (measure(pieces, paint) <= maxWidth) return pieces
        val ellipsis = "…"
        val ellipsisWidth = paint.measureText(ellipsis)
        val out = ArrayList<Piece>()
        var used = 0f
        for (piece in pieces) {
            when (piece) {
                is Piece.Text -> {
                    var i = 0
                    while (i < piece.text.length) {
                        val codePoint = piece.text.codePointAt(i)
                        val chunk = String(Character.toChars(codePoint))
                        val chunkWidth = paint.measureText(chunk)
                        if (used + chunkWidth + ellipsisWidth > maxWidth) {
                            out += Piece.Text(ellipsis)
                            return out
                        }
                        out += Piece.Text(chunk)
                        used += chunkWidth
                        i += Character.charCount(codePoint)
                    }
                }
                is Piece.Emoji -> {
                    val width = emojiSize(paint)
                    if (used + width + ellipsisWidth > maxWidth) {
                        out += Piece.Text(ellipsis)
                        return out
                    }
                    out += piece
                    used += width
                }
            }
        }
        return out
    }

    fun draw(canvas: Canvas, pieces: List<Piece>, startX: Float, baseline: Float, paint: Paint): Float {
        var x = startX
        val size = emojiSize(paint)
        for (piece in pieces) {
            when (piece) {
                is Piece.Text -> {
                    canvas.drawText(piece.text, x, baseline, paint)
                    x += paint.measureText(piece.text)
                }
                is Piece.Emoji -> {
                    val bottom = baseline + paint.textSize * 0.12f
                    val top = bottom - size
                    canvas.drawBitmap(piece.bitmap, null, RectF(x, top, x + size, bottom), paint)
                    x += size
                }
            }
        }
        return x
    }

    private fun emojiSize(paint: Paint): Float = paint.textSize * 1.15f

    private fun bitmap(context: Context, token: String): Bitmap? {
        bitmapCache.get(token)?.let { return it }
        val file = findFile(context, token) ?: return null
        val bitmap = decodeSquare(file) ?: return null
        bitmapCache.put(token, bitmap)
        return bitmap
    }

    private fun findFile(context: Context, token: String): File? {
        val key = token.substring(1, token.length - 1)
        val separator = key.indexOf('_')
        val group = if (separator > 0) key.substring(0, separator) else ""
        val code = if (separator > 0) key.substring(separator + 1) else key
        val root = File(context.filesDir, "emojis")
        if (group.isNotEmpty()) {
            File(root, group + File.separator + code + ".png").takeIf { it.isFile }?.let { return it }
            File(root, group + File.separator + key + ".png").takeIf { it.isFile }?.let { return it }
        }
        File(root, key + ".png").takeIf { it.isFile }?.let { return it }
        return root.listFiles()?.asSequence()
            ?.filter { it.isDirectory }
            ?.mapNotNull { dir ->
                File(dir, code + ".png").takeIf { it.isFile }
                    ?: File(dir, key + ".png").takeIf { it.isFile }
            }
            ?.firstOrNull()
    }

    private fun decodeSquare(file: File): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            var sample = 1
            val longest = maxOf(bounds.outWidth, bounds.outHeight)
            while (longest / sample > 128) {
                sample *= 2
            }
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeFile(file.absolutePath, options)
        } catch (ignored: Throwable) {
            null
        }
    }
}
