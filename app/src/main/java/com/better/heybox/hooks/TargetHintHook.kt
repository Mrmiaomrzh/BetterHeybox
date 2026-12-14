package com.better.heybox.hooks

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.Log
import android.view.View
import android.view.ViewGroup
import com.better.heybox.MainModule
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.hypot
import com.better.heybox.ThemeUtils

class TargetHintHook(private val module: MainModule) {

    fun install(cl: ClassLoader) {
        try {
            val activityCls = Class.forName("android.app.Activity", false, cl)
            module.hook(activityCls.getDeclaredMethod("onResume")).intercept { chain ->
                val result = chain.proceed()
                try {
                    val activity = chain.instanceOrNull as? Activity
                    if (activity != null && !activity.isFinishing) {
                        attach(activity, cl)
                    }
                } catch (t: Throwable) {
                    module.logd(Log.WARN, MainModule.TAG, "提示信息挂载失败: $t")
                }
                result
            }
            hookUidCapture(cl)
            module.logd(Log.INFO, MainModule.TAG, "✔ 提示信息 Hook 已安装")
        } catch (t: Throwable) {
            module.logd(Log.ERROR, MainModule.TAG, "✘ 提示信息 Hook 安装失败", t)
        }
    }

    private fun attach(activity: Activity, cl: ClassLoader) {
        val decor = activity.window.decorView as ViewGroup
        if (decor.findViewWithTag<View>(TAG_OVERLAY) != null) {
            return
        }
        val view = HintView(activity, null, sUidCache)
        view.tag = TAG_OVERLAY
        decor.addView(
            view,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )
        if (sUidCache == null && sResolving.compareAndSet(false, true)) {
            val target = view
            Thread({
                val uid = resolveUid(cl)
                if (uid != null) {
                    target.post {
                        target.setHiddenText(uid)
                        target.invalidate()
                    }
                }
            }, "bhb-uid-resolve").start()
        }
    }

    private fun resolveUid(cl: ClassLoader): String? {
        sUidCache?.let { return it }
        val userCls = try {
            Class.forName("com.max.xiaoheihe.bean.account.User", false, cl)
        } catch (t: Throwable) {
            return sCapturedUid
        }
        val detailCls = try {
            Class.forName("com.max.xiaoheihe.bean.account.AccountDetailObj", false, cl)
        } catch (t: Throwable) {
            return sCapturedUid
        }
        for (name in ACCOUNT_UTIL_CLASSES) {
            val util = try {
                Class.forName(name, false, cl)
            } catch (t: Throwable) {
                continue
            }
            var hasUserGetter = false
            for (m in util.declaredMethods) {
                if (m.parameterTypes.isNotEmpty() || !Modifier.isStatic(m.modifiers) ||
                    !userCls.equals(m.returnType)
                ) {
                    continue
                }
                hasUserGetter = true
                try {
                    val user = m.invoke(null) ?: continue
                    val login = userCls.getMethod("isLoginFlag")
                    if (!(login.invoke(user) as Boolean)) {
                        continue
                    }
                    val detail = userCls.getMethod("getAccount_detail").invoke(user) ?: continue
                    val uid = detailCls.getMethod("getUserid").invoke(detail)
                    if (uid is String && uid.isNotEmpty()) {
                        sUidCache = uid
                        return sUidCache
                    }
                } catch (ignored: Throwable) {
                }
            }
            if (!hasUserGetter) {
                continue
            }
            try {
                val uid = util.getDeclaredMethod("j").invoke(null)
                if (uid is String && uid.isNotEmpty() && uid != "-1") {
                    sUidCache = uid
                    return sUidCache
                }
            } catch (ignored: Throwable) {
            }
        }
        return sCapturedUid
    }

    private fun hookUidCapture(cl: ClassLoader) {
        for (name in ACCOUNT_UTIL_CLASSES) {
            val util = try {
                Class.forName(name, false, cl)
            } catch (t: Throwable) {
                continue
            }
            val isAccountUtil = util.declaredMethods.any {
                it.parameterTypes.isEmpty() && Modifier.isStatic(it.modifiers) &&
                    it.returnType.name == "com.max.xiaoheihe.bean.account.User"
            }
            if (!isAccountUtil) {
                continue
            }
            try {
                val extract = util.getDeclaredMethod("j")
                module.hook(extract).intercept { chain ->
                    val result = chain.proceed()
                    try {
                        if (result is String && result.isNotEmpty() && result != "-1") {
                            sCapturedUid = result
                        }
                    } catch (ignored: Throwable) {
                    }
                    result
                }
                module.logd(Log.INFO, MainModule.TAG, "✔ 提示信息被动 Hook: $name#j")
                return
            } catch (t: Throwable) {
                module.logd(Log.WARN, MainModule.TAG, "提示信息被动 Hook 跳过 $name#j: $t")
            }
        }
        try {
            val x0 = Class.forName("com.max.xiaoheihe.utils.x0", false, cl)
            val extract = x0.getDeclaredMethod("U", String::class.java, String::class.java)
            module.hook(extract).intercept { chain ->
                val result = chain.proceed()
                try {
                    val key = chain.args[1]
                    if ("heybox_id" == key && result is String && result.isNotEmpty() &&
                        result != "-1"
                    ) {
                        sCapturedUid = result
                    }
                } catch (ignored: Throwable) {
                }
                result
            }
        } catch (t: Throwable) {
            module.logd(Log.WARN, MainModule.TAG, "提示信息被动 Hook 未安装: $t")
        }
    }

    private class HintView(context: Context, visibleText: String?, hiddenText: String?) :
        View(context) {

        private val mVisiblePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val mHiddenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val mVisibleText: String? = visibleText
        @Volatile private var mHiddenText: String? = hiddenText

        init {
            val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                Configuration.UI_MODE_NIGHT_YES
            val color = if (night) Color.WHITE else Color.BLACK
            val textSize = android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_SP, 14f, context.resources.displayMetrics
            )
            mVisiblePaint.color = color
            mVisiblePaint.alpha = VISIBLE_ALPHA
            mVisiblePaint.textSize = textSize
            mHiddenPaint.color = color
            mHiddenPaint.alpha = HIDDEN_ALPHA
            mHiddenPaint.textSize = textSize
        }

        fun setHiddenText(text: String?) {
            mHiddenText = text
        }

        private fun dp(v: Float): Float = ThemeUtils.dpF(context, v)

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width
            val h = height
            if (w == 0 || h == 0) {
                return
            }
            canvas.save()
            canvas.rotate(ROTATION_DEG, w / 2f, h / 2f)
            val half = hypot(w.toDouble(), h.toDouble()).toFloat() / 2f
            mVisibleText?.let {
                drawLayer(canvas, w / 2f, h / 2f, half, it, mVisiblePaint, true)
            }
            mHiddenText?.let {
                drawLayer(canvas, w / 2f, h / 2f, half, it, mHiddenPaint, false)
            }
            canvas.restore()
        }

        private fun drawLayer(
            canvas: Canvas, cx: Float, cy: Float, half: Float,
            text: String, paint: Paint, staggered: Boolean
        ) {
            val stepX = paint.measureText(text) + dp(80f)
            val stepY = dp(90f)
            var row = 0
            var y = cy - half
            while (y < cy + half) {
                val offset = if (staggered && (row and 1) == 1) stepX / 2f else 0f
                var x = cx - half + offset
                while (x < cx + half) {
                    canvas.drawText(text, x, y, paint)
                    x += stepX
                }
                y += stepY
                row++
            }
        }

        companion object {
            private const val VISIBLE_ALPHA = 36
            private const val HIDDEN_ALPHA = 3
            private const val ROTATION_DEG = -25f
        }
    }

    companion object {
        private const val TAG_OVERLAY = "betterheybox_target_hint"
        private const val VISIBLE_TEXT = "免费模块 请勿在小黑盒宣传"
        private val ACCOUNT_UTIL_CLASSES = arrayOf(
            "com.max.xiaoheihe.utils.l1",
            "com.max.xiaoheihe.utils.m1",
            "com.max.xiaoheihe.utils.g1",
            "com.max.xiaoheihe.utils.x0",
        )

        @Volatile private var sUidCache: String? = null
        @Volatile private var sCapturedUid: String? = null
        private val sResolving = AtomicBoolean(false)

        @JvmStatic
        fun createVisibleHint(context: Context): View =
            HintView(context, VISIBLE_TEXT, null)
    }
}
