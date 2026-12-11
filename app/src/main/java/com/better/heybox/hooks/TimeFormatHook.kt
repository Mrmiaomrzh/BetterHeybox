@file:Suppress("DEPRECATION")
package com.better.heybox.hooks

import android.content.Context
import android.util.Log
import com.better.heybox.App
import com.better.heybox.MainModule
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class TimeFormatHook(private val module: MainModule) {

    private val formatters: ThreadLocal<HashMap<String, SimpleDateFormat>> =
        object : ThreadLocal<HashMap<String, SimpleDateFormat>>() {
            override fun initialValue(): HashMap<String, SimpleDateFormat> = HashMap()
        }

    @Volatile
    private var reportedCount = 0

    fun install(cl: ClassLoader) {
        val cls = try {
            Class.forName(CLASS_TIME_UTILS, false, cl)
        } catch (t: Throwable) {
            module.logd(Log.WARN, MainModule.TAG, "未找到时间工具类 " + CLASS_TIME_UTILS + "，跳过时间格式接管")
            return
        }
        var hooked = 0
        for (m in cls.declaredMethods) {
            if (m.name != "t" && m.name != "o") {
                continue
            }
            val params = m.parameterTypes
            if (params.size != 2 || params[0] != Context::class.java ||
                params[1] != Long::class.javaPrimitiveType
            ) {
                continue
            }
            try {
                module.hook(m).intercept { chain ->
                    val mode = currentMode()
                    if (mode == MODE_OFF) {
                        return@intercept chain.proceed()
                    }
                    val ts = chain.argOrNull(1) as? Long
                    if (ts == null) {
                        return@intercept chain.proceed()
                    }
                    val original = chain.proceed() as? String
                    val text = buildText(ts, original, mode)
                    if (text == null || text == original) {
                        original
                    } else {
                        reportOnce(ts, original, text)
                        text
                    }
                }
                hooked++
                module.logd(Log.INFO, MainModule.TAG, "✔ 时间格式已接管: " + m.name + "(Context, long)")
            } catch (t: Throwable) {
                module.logd(Log.WARN, MainModule.TAG, "时间格式接管失败: " + m.name, t)
            }
        }
        if (hooked == 0) {
            module.logd(Log.WARN, MainModule.TAG, "未找到时间格式化方法 t / o，跳过时间格式接管")
        }
    }

    fun onConfigChanged() {
        reportedCount = 0
        try {
            formatters.get()?.clear()
        } catch (ignored: Throwable) {
        }
    }

    private fun currentMode(): Int {
        val raw = try {
            module.getString(App.KEY_TIME_FORMAT, "0")
        } catch (t: Throwable) {
            "0"
        }
        val mode = raw?.trim()?.toIntOrNull() ?: MODE_OFF
        return if (mode < MODE_OFF || mode > MODE_CUSTOM) MODE_OFF else mode
    }

    private fun currentPattern(): String {
        val raw = try {
            module.getString(App.KEY_TIME_PATTERN, PATTERN_DEFAULT)
        } catch (t: Throwable) {
            null
        }
        val pattern = raw?.trim()
        return if (pattern.isNullOrEmpty()) PATTERN_DEFAULT else pattern
    }

    private fun buildText(ts: Long, original: String?, mode: Int): String? {
        if (ts <= 0L) {
            return original
        }
        val absolute = formatAbsolute(ts, mode) ?: return original
        return when (mode) {
            MODE_ABSOLUTE, MODE_CHINESE, MODE_CUSTOM -> absolute
            MODE_ABSOLUTE_RELATIVE -> if (isRelativeText(original)) absolute + " · " + original else absolute
            else -> original
        }
    }

    private fun isRelativeText(text: String?): Boolean {
        if (text.isNullOrEmpty()) {
            return false
        }
        if ("刚刚" == text) {
            return true
        }
        if (text.contains("前")) {
            return true
        }
        return text.startsWith("今天") || text.startsWith("昨天") ||
                text.startsWith("明天") || text.startsWith("后天")
    }

    private fun formatAbsolute(ts: Long, mode: Int): String? {
        val pattern = when (mode) {
            MODE_CHINESE -> PATTERN_CHINESE
            MODE_CUSTOM -> currentPattern()
            else -> PATTERN_DEFAULT
        }
        return try {
            val cache = formatters.get() ?: return null
            var format = cache[pattern]
            if (format == null) {
                format = SimpleDateFormat(pattern, Locale.getDefault())
                cache[pattern] = format
            }
            format.format(Date(ts * 1000L))
        } catch (t: Throwable) {
            null
        }
    }

    private fun reportOnce(ts: Long, original: String?, text: String) {
        if (reportedCount >= LOG_SAMPLES) {
            return
        }
        reportedCount++
        module.logd(
            Log.INFO, MainModule.TAG,
            "时间显示: " + ts + " 「" + original + "」→「" + text + "」"
        )
    }

    companion object {
        private const val CLASS_TIME_UTILS = "com.max.hbutils.utils.a0"

        const val MODE_OFF = 0
        const val MODE_ABSOLUTE = 1
        const val MODE_ABSOLUTE_RELATIVE = 2
        const val MODE_CHINESE = 3
        const val MODE_CUSTOM = 4

        const val PATTERN_DEFAULT = "yyyy-MM-dd HH:mm:ss"
        const val PATTERN_CHINESE = "yyyy年MM月dd日 HH时mm分ss秒"

        private const val LOG_SAMPLES = 3
    }
}
