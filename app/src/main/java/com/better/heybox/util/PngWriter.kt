package com.better.heybox.util

import java.io.Closeable
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import kotlin.math.abs

class PngWriter @JvmOverloads constructor(
    private val out: OutputStream,
    val width: Int,
    val height: Int,
    level: Int = Deflater.DEFAULT_COMPRESSION,
    val opaque: Boolean = false
) : Closeable {

    init {
        require(width > 0) { "width must be positive: $width" }
        require(height > 0) { "height must be positive: $height" }
        require(level == Deflater.DEFAULT_COMPRESSION || level in 0..9) {
            "invalid deflate level: $level"
        }
        require(width <= (Int.MAX_VALUE - 1) / 4) { "width too large: $width" }
    }

    private val deflater = Deflater(level)
    private val crc = CRC32()
    private val channels = if (opaque) 3 else 4
    private val bpp = channels
    private val rowBytes = width * channels
    private val filteredRow = ByteArray(rowBytes + 1)
    private val currentRaw = ByteArray(rowBytes)
    private val previousRaw = ByteArray(rowBytes)
    private val idat = ByteArray(IDAT_CHUNK_SIZE)
    private var idatSize = 0
    private var rowsWritten = 0
    private var finished = false
    private var deflaterEnded = false

    init {
        try {
            out.write(PNG_SIGNATURE)
            val ihdr = ByteArray(13)
            putInt(ihdr, 0, width)
            putInt(ihdr, 4, height)
            ihdr[8] = 8
            ihdr[9] = if (opaque) 2 else 6
            ihdr[10] = 0
            ihdr[11] = 0
            ihdr[12] = 0
            writeChunk("IHDR", ihdr, 0, ihdr.size)
        } catch (error: Throwable) {
            endDeflater()
            throw error
        }
    }

    @JvmOverloads
    fun writeRow(argb: IntArray, offset: Int = 0) {
        check(!finished) { "PNG already finished" }
        check(rowsWritten < height) { "too many rows: expected $height" }
        require(offset >= 0 && offset <= argb.size - width) {
            "row does not contain $width pixels at offset $offset (size ${argb.size})"
        }

        if (opaque) {
            var p = 0
            var i = 0
            while (i < width) {
                val color = argb[offset + i]
                val alpha = color ushr 24
                if (alpha != 0xFF) {
                    throw IllegalArgumentException(
                        "opaque PNG requires alpha 255 (row $rowsWritten, pixel $i, alpha $alpha)"
                    )
                }
                currentRaw[p++] = (color ushr 16 and 0xFF).toByte()
                currentRaw[p++] = (color ushr 8 and 0xFF).toByte()
                currentRaw[p++] = (color and 0xFF).toByte()
                i++
            }
        } else {
            var p = 0
            var i = 0
            while (i < width) {
                val color = argb[offset + i]
                currentRaw[p++] = (color ushr 16 and 0xFF).toByte()
                currentRaw[p++] = (color ushr 8 and 0xFF).toByte()
                currentRaw[p++] = (color and 0xFF).toByte()
                currentRaw[p++] = (color ushr 24 and 0xFF).toByte()
                i++
            }
        }

        if (currentRaw.contentEquals(previousRaw)) {
            filteredRow.fill(0)
            filteredRow[0] = 2
        } else {
            val bestType = chooseFastFilter()
            filterInto(bestType)
            filteredRow[0] = bestType.toByte()
        }

        rowsWritten++
        currentRaw.copyInto(previousRaw, 0, 0, rowBytes)
        deflater.setInput(filteredRow, 0, filteredRow.size)
        while (!deflater.needsInput()) {
            if (idatSize == idat.size) {
                flushIdat()
            }
            val room = idat.size - idatSize
            val produced = deflater.deflate(idat, idatSize, room)
            idatSize += produced
            if (idatSize == idat.size) {
                flushIdat()
            } else if (produced == 0 && !deflater.needsInput()) {
                throw IllegalStateException("Deflater made no progress")
            }
        }
    }

    fun finish() {
        if (finished) {
            return
        }
        check(rowsWritten == height) {
            "incomplete PNG: wrote $rowsWritten of $height rows"
        }
        finished = true
        try {
            deflater.finish()
            while (!deflater.finished()) {
                if (idatSize == idat.size) {
                    flushIdat()
                }
                val produced = deflater.deflate(idat, idatSize, idat.size - idatSize)
                idatSize += produced
                if (idatSize == idat.size) {
                    flushIdat()
                } else if (produced == 0 && !deflater.finished()) {
                    throw IllegalStateException("Deflater made no progress")
                }
            }
            if (idatSize > 0) {
                flushIdat()
            }
            writeChunk("IEND", EMPTY, 0, 0)
            out.flush()
        } finally {
            endDeflater()
        }
    }

    override fun close() {
        try {
            finish()
        } finally {
            try {
                endDeflater()
            } finally {
                out.close()
            }
        }
    }

    private fun endDeflater() {
        if (!deflaterEnded) {
            deflaterEnded = true
            deflater.end()
        }
    }

    private fun chooseFastFilter(): Int {
        val cur = currentRaw
        val prev = previousRaw
        var rawSum = 0
        var subSum = 0
        var upSum = 0
        var avgSum = 0
        var paethSum = 0

        var i = 0
        while (i < bpp) {
            val x = cur[i].toInt() and 0xFF
            val up = prev[i].toInt() and 0xFF
            rawSum += residualAbs(x)
            subSum += residualAbs(x)
            upSum += residualAbs(x - up)
            avgSum += residualAbs(x - (up ushr 1))
            paethSum += residualAbs(x - up)
            i++
        }
        while (i < rowBytes) {
            val x = cur[i].toInt() and 0xFF
            val left = cur[i - bpp].toInt() and 0xFF
            val up = prev[i].toInt() and 0xFF
            val upLeft = prev[i - bpp].toInt() and 0xFF
            rawSum += residualAbs(x)
            subSum += residualAbs(x - left)
            upSum += residualAbs(x - up)
            avgSum += residualAbs(x - ((left + up) ushr 1))
            paethSum += residualAbs(x - paeth(left, up, upLeft))
            i++
        }

        var bestType = 0
        var bestSum = rawSum
        if (subSum < bestSum) {
            bestSum = subSum
            bestType = 1
        }
        if (upSum < bestSum) {
            bestSum = upSum
            bestType = 2
        }
        if (avgSum < bestSum) {
            bestSum = avgSum
            bestType = 3
        }
        if (paethSum < bestSum) {
            bestType = 4
        }
        return bestType
    }

    private fun residualAbs(diff: Int): Int {
        val value = diff and 0xFF
        return if (value < 128) value else 256 - value
    }

    private fun filterInto(type: Int) {
        val cur = currentRaw
        val prev = previousRaw
        val dst = filteredRow
        when (type) {
            0 -> cur.copyInto(dst, 1, 0, rowBytes)
            1 -> {
                for (i in 0 until bpp) dst[1 + i] = cur[i]
                for (i in bpp until rowBytes) {
                    dst[i + 1] = ((cur[i].toInt() and 0xFF) - (cur[i - bpp].toInt() and 0xFF)).toByte()
                }
            }
            2 -> for (i in 0 until rowBytes) {
                dst[i + 1] = ((cur[i].toInt() and 0xFF) - (prev[i].toInt() and 0xFF)).toByte()
            }
            3 -> {
                for (i in 0 until bpp) {
                    val up = prev[i].toInt() and 0xFF
                    dst[1 + i] = ((cur[i].toInt() and 0xFF) - (up ushr 1)).toByte()
                }
                for (i in bpp until rowBytes) {
                    val left = cur[i - bpp].toInt() and 0xFF
                    val up = prev[i].toInt() and 0xFF
                    dst[i + 1] = ((cur[i].toInt() and 0xFF) - ((left + up) ushr 1)).toByte()
                }
            }
            else -> {
                for (i in 0 until bpp) {
                    val up = prev[i].toInt() and 0xFF
                    dst[1 + i] = ((cur[i].toInt() and 0xFF) - up).toByte()
                }
                for (i in bpp until rowBytes) {
                    val left = cur[i - bpp].toInt() and 0xFF
                    val up = prev[i].toInt() and 0xFF
                    val upLeft = prev[i - bpp].toInt() and 0xFF
                    dst[i + 1] = ((cur[i].toInt() and 0xFF) - paeth(left, up, upLeft)).toByte()
                }
            }
        }
    }

    private fun paeth(a: Int, b: Int, c: Int): Int {
        val p = a + b - c
        val pa = abs(p - a)
        val pb = abs(p - b)
        val pc = abs(p - c)
        return when {
            pa <= pb && pa <= pc -> a
            pb <= pc -> b
            else -> c
        }
    }

    private fun flushIdat() {
        if (idatSize == 0) {
            return
        }
        writeChunk("IDAT", idat, 0, idatSize)
        idatSize = 0
    }

    private fun writeChunk(type: String, data: ByteArray, offset: Int, length: Int) {
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        out.write((length ushr 24) and 0xFF)
        out.write((length ushr 16) and 0xFF)
        out.write((length ushr 8) and 0xFF)
        out.write(length and 0xFF)
        out.write(typeBytes)
        if (length > 0) {
            out.write(data, offset, length)
        }
        crc.reset()
        crc.update(typeBytes)
        crc.update(data, offset, length)
        val value = crc.value
        out.write(((value ushr 24) and 0xFF).toInt())
        out.write(((value ushr 16) and 0xFF).toInt())
        out.write(((value ushr 8) and 0xFF).toInt())
        out.write((value and 0xFF).toInt())
    }

    private fun putInt(dest: ByteArray, offset: Int, value: Int) {
        dest[offset] = (value ushr 24 and 0xFF).toByte()
        dest[offset + 1] = (value ushr 16 and 0xFF).toByte()
        dest[offset + 2] = (value ushr 8 and 0xFF).toByte()
        dest[offset + 3] = (value and 0xFF).toByte()
    }

    companion object {
        const val IDAT_CHUNK_SIZE = 64 * 1024

        private val PNG_SIGNATURE = byteArrayOf(
            0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A
        )
        private val EMPTY = ByteArray(0)
    }
}
