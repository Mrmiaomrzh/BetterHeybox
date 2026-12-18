package com.better.heybox.screenshot

import kotlin.math.sqrt

internal class CapturePlan(val width: Int, val height: Int, bytes: Long) {
    init { require(width > 0 && height > 0 && bytes > 0) }
    val scale = minOf(1.0, sqrt(bytes.toDouble() / 4 / width / height))
    val outputWidth = (width * scale).toInt()
    val outputHeight = (height * scale).toInt()
    init { require(outputWidth >= minOf(width, 320) && outputHeight > 0) }

    fun row(source: Int) = (source.toLong() * outputHeight / height).toInt()

    fun scrollTarget(done: Int, viewport: Int): Int {
        require(viewport > 0)
        return (done - viewport / 6).coerceIn(0, maxOf(0, height - viewport))
    }

    fun scrollSlice(done: Int, actual: Int, viewport: Int): IntRange? {
        if (viewport <= 0 || actual < 0 || actual > done) return null
        val inset = viewport / 6
        if (actual > 0 && done - actual < inset) return null
        val bottom = if (height - actual <= viewport) viewport else viewport - inset
        return slice(done, actual, bottom)
    }

    fun slice(done: Int, actual: Int, viewport: Int): IntRange? {
        if (actual < 0 || actual > done || done >= height) return null
        val end = minOf(height.toLong(), actual.toLong() + viewport, done.toLong() + 2048).toInt()
        return if (end > done) done until end else null
    }
}
