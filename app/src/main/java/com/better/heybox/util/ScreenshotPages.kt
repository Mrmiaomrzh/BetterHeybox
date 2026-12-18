package com.better.heybox.util

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import java.io.File

internal object ScreenshotPages {
    private const val PAGE_HEIGHT = 12_000
    private const val PAGE_PROGRESS = 1_000

    fun save(
        parts: List<List<Bitmap>>, context: Context, decor: ScreenshotDecor?, background: Int,
        progress: (Int, Int) -> Unit, cancelled: () -> Boolean
    ): List<Uri> {
        if (cancelled()) return emptyList()
        val spacing = (10f * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)
        val pages = partition(parts, spacing) { it.height }
        return saveBatch(pages.size, cancelled, rollback = { uri: Uri ->
            if (uri.scheme == "file") {
                uri.path?.let { File(it).delete() }
            } else {
                context.contentResolver.delete(uri, null, null)
            }
        }) { index ->
            val footer = if (index == pages.lastIndex) decor else null
            ScreenshotExporter.exportParts(pages[index], context, footer, false, background,
                { done, total ->
                    val fraction = if (total > 0) done.coerceIn(0, total).toLong() * PAGE_PROGRESS / total else 0L
                    progress(index * PAGE_PROGRESS + fraction.toInt(), pages.size * PAGE_PROGRESS)
                }, cancelled)
        }
    }

    internal fun <T> partition(
        parts: List<List<T>>, spacing: Int, height: (T) -> Int
    ): List<List<List<T>>> {
        val pages = mutableListOf<List<List<T>>>()
        var page = mutableListOf<List<T>>()
        var used = 0L
        fun flush() {
            if (page.isNotEmpty()) pages.add(page)
            page = mutableListOf()
            used = 0L
        }
        for (unit in parts) {
            if (unit.isEmpty()) continue
            val size = unit.sumOf { height(it).toLong() }
            if (page.isNotEmpty() && used + size + (page.size + 2L) * spacing > PAGE_HEIGHT) flush()
            var start = 0
            if (size > PAGE_HEIGHT) {
                for ((index, tile) in unit.withIndex()) {
                    val rows = height(tile)
                    if (index > start && used + rows > PAGE_HEIGHT) {
                        page.add(unit.subList(start, index))
                        flush()
                        start = index
                    }
                    used += rows
                }
            } else {
                used += size
            }
            page.add(if (start == 0) unit else unit.subList(start, unit.size))
        }
        flush()
        return pages
    }

    internal fun <T : Any> saveBatch(
        count: Int, cancelled: () -> Boolean, rollback: (T) -> Unit, write: (Int) -> T?
    ): List<T> {
        val saved = ArrayList<T>(count)
        var complete = false
        try {
            repeat(count) { index ->
                if (cancelled()) return emptyList()
                saved.add(write(index) ?: return emptyList())
            }
            if (cancelled()) return emptyList()
            complete = true
            return saved
        } catch (_: Exception) {
            return emptyList()
        } finally {
            if (!complete) rollbackPages(saved, rollback)
        }
    }

    private fun <T : Any> rollbackPages(saved: List<T>, rollback: (T) -> Unit) {
        for (index in saved.indices.reversed()) {
            try {
                rollback(saved[index])
            } catch (_: Exception) {
            }
        }
    }
}
