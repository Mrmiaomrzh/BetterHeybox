package com.better.heybox.liquidglass

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewParent
import android.view.ViewTreeObserver
import com.better.heybox.ThemeUtils
import kotlin.math.max
import kotlin.math.roundToInt

internal class MiuixGlassTabBar(context: Context) :
    com.example.liquidglass.LiquidGlassTabBar(context, null, 0) {

    private val mDensity: Float = context.resources.displayMetrics.density

    private val mBounds = RectF()

    private val mGlassPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mFallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mTintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mTopDividerPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var mUseAboveOnly = false
    private var mBackdrop: Bitmap? = null
    private var mLastCaptureAt = 0L
    private var mCapturing = false

    private var mDrawnViews = 0

    private var mCaptureFailures = 0

    private var mTriedRootFallback = false

    private var mHasBackdrop = false
    private var mOverLight = false
    private var mDark = false
    private var mLogs = 0

    private var mPreDrawListener: ViewTreeObserver.OnPreDrawListener? = null
    private var mInheritedLiquidDroplet: View? = null

    init {
        try {
            GlassConfig.load(context)
        } catch (t: Throwable) {
            LiquidGlassLog.logErr("miuix tabbar config load failed", t)
        }
        mDark = initialDarkGuess()
        applyFallbackColor()
        suppressInheritedLiquidDroplet()
    }

    private fun initialDarkGuess(): Boolean {
        return ThemeUtils.isDarkTheme(context)
    }

    private fun surfaceColor(): Int {
        return try {
            ThemeUtils.surfaceColor(context)
        } catch (ignored: Throwable) {
            if (mDark) FALLBACK_DARK else FALLBACK_LIGHT
        }
    }

    private fun applyFallbackColor() {
        mFallbackPaint.color = surfaceColor()
        mFallbackPaint.alpha = 255
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        suppressInheritedLiquidDroplet()
        if (mPreDrawListener == null) {
            mPreDrawListener = ViewTreeObserver.OnPreDrawListener {
                maybeCapture()
                true
            }
            viewTreeObserver.addOnPreDrawListener(mPreDrawListener)
        }
        resetCaptureState()
    }

    private fun resetCaptureState() {
        mHasBackdrop = false
        mLastCaptureAt = 0L
        mDrawnViews = 0
        mCaptureFailures = 0
        mTriedRootFallback = false
        val bmp = mBackdrop
        if (bmp != null && !bmp.isRecycled) {
            bmp.eraseColor(0)
        }
        applyFallbackColor()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        val listener = mPreDrawListener
        if (listener != null) {
            try {
                viewTreeObserver.removeOnPreDrawListener(listener)
            } catch (ignored: Throwable) {
            }
            mPreDrawListener = null
        }
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        suppressInheritedLiquidDroplet()
        mBounds.set(0f, 0f, w.toFloat(), h.toFloat())
        resetCaptureState()
    }

    private fun ensureBackdrop(w: Int, h: Int) {
        val bw = max(1, (w * BACKDROP_SCALE).roundToInt())
        val bh = max(1, (h * BACKDROP_SCALE).roundToInt())
        val old = mBackdrop
        if (old == null || old.isRecycled || old.width != bw || old.height != bh) {
            if (old != null && !old.isRecycled) {
                old.recycle()
            }
            try {
                mBackdrop = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
            } catch (t: Throwable) {
                LiquidGlassLog.logErr("miuix tabbar backdrop alloc failed", t)
                mBackdrop = null
            }
        }
    }

    private fun maybeCapture() {
        if (mCapturing || !isAttachedToWindow || visibility != VISIBLE) {
            return
        }
        val now = SystemClock.uptimeMillis()

        var interval = CAPTURE_INTERVAL_MS
        if (!mHasBackdrop) {
            interval = if (mCaptureFailures >= MAX_FAST_RETRIES)
                SLOW_RETRY_INTERVAL_MS
            else
                RETRY_INTERVAL_MS
        }
        if (now - mLastCaptureAt < interval) {
            return
        }
        if (width <= 0 || height <= 0) {
            return
        }

        mLastCaptureAt = now
        mCapturing = true
        try {
            ensureBackdrop(width, height)
            val bmp = mBackdrop
            if (bmp == null) {
                onCaptureFailed()
                return
            }
            val root = rootView
            if (root == null) {
                onCaptureFailed()
                return
            }
            val rootLoc = IntArray(2)
            val selfLoc = IntArray(2)
            root.getLocationOnScreen(rootLoc)
            getLocationOnScreen(selfLoc)
            val dx = (selfLoc[0] - rootLoc[0]).toFloat()
            val dy = (selfLoc[1] - rootLoc[1]).toFloat()

            val shift = if (height > 0) height.toFloat() else 0f
            mUseAboveOnly = dy >= shift

            bmp.eraseColor(0)
            val c = Canvas(bmp)
            c.save()
            c.scale(BACKDROP_SCALE, BACKDROP_SCALE)
            c.translate(-dx, -(if (mUseAboveOnly) dy - shift else dy))
            val vis = visibility
            setVisibility(INVISIBLE)
            try {
                drawAboveSiblings(root, c)
            } finally {
                setVisibility(vis)
                c.restore()
            }

            if (mDrawnViews == 0) {
                if (!mTriedRootFallback) {
                    mTriedRootFallback = true
                    captureWholeRoot(root, c, shift)
                }
                if (mDrawnViews == 0) {
                    if (!bmp.isRecycled) {
                        bmp.eraseColor(0)
                    }
                    onCaptureFailed()
                    return
                }
            }

            val luma = averageLuma()

            mDark = ThemeUtils.isDarkTheme(context)
            applyFallbackColor()
            StackBlur.blur(bmp, 4)
            mHasBackdrop = true
            mCaptureFailures = 0
            mTriedRootFallback = false
            updateAppearance(luma)
            invalidate()
        } catch (t: Throwable) {
            LiquidGlassLog.logErr("miuix tabbar capture failed", t)
            onCaptureFailed()
        } finally {
            mCapturing = false
        }
    }

    private fun onCaptureFailed() {
        mCaptureFailures++
        mHasBackdrop = false
        mTriedRootFallback = false
        applyFallbackColor()
        invalidate()
        if (mCaptureFailures == 1 || DEBUG_APPEARANCE) {
            LiquidGlassLog.log(Log.INFO, "miuix tabbar capture retry, failures=" + mCaptureFailures)
        }
    }

    private fun captureWholeRoot(root: View, canvas: Canvas, shift: Float) {
        if (!mUseAboveOnly) {
            return
        }
        val vis = visibility
        setVisibility(INVISIBLE)
        try {
            if (shift <= 0f) {
                return
            }
            canvas.save()
            canvas.clipRect(0f, 0f, width.toFloat(), shift)
            root.draw(canvas)
            canvas.restore()
            mDrawnViews = 1
        } catch (t: Throwable) {
            LiquidGlassLog.logErr("miuix tabbar root fallback failed", t)
        } finally {
            setVisibility(vis)
        }
    }

    private fun drawAboveSiblings(root: View, canvas: Canvas) {
        mDrawnViews = 0
        if (root !is ViewGroup) {
            return
        }
        var child: View? = this
        val chain = ArrayList<View>()
        while (child != null && child !== root) {
            chain.add(child)
            val p: ViewParent? = child.parent
            child = p as? View
        }
        if (chain.isEmpty() || child !== root) {
            return
        }
        chain.reverse()
        var group: ViewGroup = root
        val selfLoc = IntArray(2)
        getLocationOnScreen(selfLoc)
        val selfTop = selfLoc[1]

        val aboveTop = max(0, selfTop - height)
        for (level in chain.indices) {
            val current = chain[level]
            val next = if (level + 1 < chain.size) chain[level + 1] else null
            val count: Int
            try {
                count = group.childCount
            } catch (t: Throwable) {
                return
            }
            for (i in 0 until count) {
                var c: View? = null
                try {
                    c = group.getChildAt(i)
                } catch (ignored: Throwable) {
                    continue
                }
                if (c == null || c === next || c === current) {
                    continue
                }
                if (!visibleInTree(c, group)) {
                    continue
                }
                val loc = IntArray(2)
                c.getLocationOnScreen(loc)

                if (loc[1] + c.height <= selfTop && loc[1] + c.height > aboveTop) {
                    try {
                        canvas.save()
                        canvas.clipRect(0, aboveTop, width, selfTop)
                        c.draw(canvas)
                        canvas.restore()
                        mDrawnViews++
                    } catch (ignored: Throwable) {
                    }
                }
            }
            if (current !is ViewGroup) {
                return
            }
            group = current
        }
    }

    private fun visibleInTree(v: View, ancestor: View): Boolean {
        var cur: View? = v
        while (cur != null) {
            if (cur.visibility != VISIBLE) {
                return false
            }
            if (cur === ancestor) {
                return true
            }
            val p: ViewParent? = cur.parent
            cur = p as? View
        }
        return false
    }

    private fun averageLuma(): Int {
        val bmp = mBackdrop
        if (bmp == null || bmp.isRecycled) {
            return 255
        }
        val w = bmp.width
        val h = bmp.height
        val stepX = max(1, w / 24)
        val stepY = max(1, h / 8)
        var sum = 0L
        var count = 0
        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val px = bmp.getPixel(x, y)
                sum += (((px shr 16) and 0xFF) * 30 + ((px shr 8) and 0xFF) * 59
                        + (px and 0xFF) * 11) / 100
                count++
                x += stepX
            }
            y += stepY
        }
        return if (count == 0) 255 else (sum / count).toInt()
    }

    private fun updateAppearance(luma: Int) {
        val overLight = !ThemeUtils.isDarkTheme(context)
        mOverLight = overLight
        try {
            onAppearanceChanged(overLight)
        } catch (t: Throwable) {
            LiquidGlassLog.logErr("miuix tabbar appearance failed", t)
        }

        if (DEBUG_APPEARANCE && mLogs++ < 20) {
            Log.i(
                "BetterHeybox", "miuix tabbar overLight=$overLight"
                        + " avg=" + luma
                        + " dark=" + mDark + " aboveOnly=" + mUseAboveOnly
                        + " w=$width h=$height"
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        mDark = initialDarkGuess()
        applyFallbackColor()
        val bmp = mBackdrop
        if (mHasBackdrop && bmp != null && !bmp.isRecycled) {
            mGlassPaint.alpha = GLASS_ALPHA
            mGlassPaint.isFilterBitmap = true
            canvas.drawBitmap(bmp, null, mBounds, mGlassPaint)

            mTintPaint.color = surfaceColor()
            mTintPaint.alpha = SURFACE_BLEND_ALPHA
            canvas.drawRect(mBounds, mTintPaint)
            mTintPaint.alpha = 255
        } else {
            canvas.drawRect(mBounds, mFallbackPaint)
        }
        mTopDividerPaint.color = if (mDark) 0x24FFFFFF else 0x18000000
        mTopDividerPaint.strokeWidth = max(1f, 0.5f * mDensity)
        canvas.drawLine(0f, 0f, width.toFloat(), 0f, mTopDividerPaint)
    }

    override fun dispatchDraw(canvas: Canvas) {
        suppressInheritedLiquidDroplet()
        super.dispatchDraw(canvas)
    }

    private fun suppressInheritedLiquidDroplet() {
        try {
            var droplet = mInheritedLiquidDroplet
            if (droplet == null) {
                val field = com.example.liquidglass.LiquidGlassTabBar::class.java
                    .getDeclaredField("droplet")
                field.isAccessible = true
                val value = field.get(this)
                if (value is View) {
                    droplet = value
                    mInheritedLiquidDroplet = value
                }
            }
            if (droplet != null) {
                droplet.animate().cancel()
                droplet.alpha = 0f
                droplet.visibility = View.GONE
                droplet.isEnabled = false
                droplet.isClickable = false
            }
        } catch (t: Throwable) {
            if (mLogs++ < 1) {
                LiquidGlassLog.logErr("miuix failed to suppress inherited liquid droplet", t)
            }
        }
    }

    companion object {

        private const val CAPTURE_INTERVAL_MS = 32L

        private const val RETRY_INTERVAL_MS = 200L

        private const val MAX_FAST_RETRIES = 12
        private const val SLOW_RETRY_INTERVAL_MS = 500L

        private const val DEBUG_APPEARANCE = false

        private const val BACKDROP_SCALE = 0.20f

        private const val GLASS_ALPHA = 255
        private const val SURFACE_BLEND_ALPHA = 208

        private const val FALLBACK_DARK = 0xFF1C1C1E.toInt()
        private const val FALLBACK_LIGHT = 0xFFF7F7F8.toInt()
    }
}
