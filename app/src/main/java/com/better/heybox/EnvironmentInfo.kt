package com.better.heybox

import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.Process
import android.os.SystemClock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone


object EnvironmentInfo {

    private const val UNKNOWN = "unknown"

    @JvmStatic
    fun summary(context: Context?): String {
        val sb = StringBuilder(1600)
        appendSummary(sb, context)
        return sb.toString()
    }

    @JvmStatic
    fun appendSummary(sb: StringBuilder, context: Context?) {
        val ctx = context ?: App.resolveAppContext()
        val now = System.currentTimeMillis()
        val tz = TimeZone.getDefault()
        val offset = offsetText(tz.getOffset(now))

        line(sb, "记录时间", formatTime(now) + " (" + tz.id + ", " + offset + ")")
        line(sb, "模块版本", moduleVersion())
        line(sb, "小黑盒版本", hostVersion(ctx))
        line(sb, "Android", androidVersion())
        line(sb, "设备", Build.MANUFACTURER + " " + Build.MODEL +
                " (" + Build.BRAND + "/" + Build.DEVICE + "/" + Build.PRODUCT + ")")
        line(sb, "硬件", Build.HARDWARE + " / " + Build.BOARD)
        line(sb, "ABI", Build.SUPPORTED_ABIS.joinToString(", "))
        line(sb, "ROM", Build.DISPLAY + " / " + Build.ID + " / " + Build.VERSION.INCREMENTAL)
        line(sb, "系统指纹", Build.FINGERPRINT)
        line(sb, "系统构建时间", if (Build.TIME > 0L) formatTime(Build.TIME) else UNKNOWN)

        val process = processName()
        val role = if (process.startsWith(MainModule.TARGET_PKG)) "宿主进程" else "模块进程"
        line(sb, "进程", process + " (pid=" + Process.myPid() + ", uid=" + Process.myUid() + ", " + role + ")")
        line(sb, "框架服务", frameworkText())
        line(sb, "语言/时区", Locale.getDefault().toLanguageTag() + " / " + tz.id + " (" + offset + ")")
        appendScreen(sb, ctx)
        appendRuntime(sb)
    }

    @JvmStatic
    fun oneLine(context: Context?): String {
        return try {
            "env host=" + hostVersion(context ?: App.resolveAppContext()) +
                    " module=" + moduleVersion() +
                    " android=" + Build.VERSION.RELEASE + "/" + Build.VERSION.SDK_INT +
                    " device=" + Build.MANUFACTURER + " " + Build.MODEL +
                    " abi=" + Build.SUPPORTED_ABIS.firstOrNull().orEmpty() +
                    " process=" + processName() +
                    " pid=" + Process.myPid()
        } catch (t: Throwable) {
            "env unavailable: " + t
        }
    }

    private fun appendScreen(sb: StringBuilder, context: Context?) {
        try {
            val resources = context?.resources ?: return
            val dm = resources.displayMetrics
            val cfg = resources.configuration
            val orientation = when (cfg.orientation) {
                Configuration.ORIENTATION_LANDSCAPE -> "横屏"
                Configuration.ORIENTATION_PORTRAIT -> "竖屏"
                else -> "未知方向"
            }
            val night = (cfg.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                    Configuration.UI_MODE_NIGHT_YES
            line(
                sb, "屏幕",
                dm.widthPixels.toString() + "x" + dm.heightPixels +
                        " @" + dm.densityDpi + "dpi" +
                        ", fontScale=" + cfg.fontScale +
                        ", " + orientation +
                        ", 夜间=" + if (night) "是" else "否"
            )
        } catch (ignored: Throwable) {
        }
    }

    private fun appendRuntime(sb: StringBuilder) {
        try {
            val elapsed = SystemClock.elapsedRealtime()
            val uptime = SystemClock.uptimeMillis()
            val processStart = Process.getStartUptimeMillis()
            val processElapsed = (uptime - processStart).coerceAtLeast(0L)
            line(
                sb, "运行时长",
                "系统=" + duration(elapsed) + ", 进程=" + duration(processElapsed)
            )
        } catch (ignored: Throwable) {
        }
    }

    @Suppress("DEPRECATION")
    private fun hostVersion(context: Context?): String {
        if (context == null) {
            return UNKNOWN
        }
        return try {
            val info = context.packageManager.getPackageInfo(MainModule.TARGET_PKG, 0)
            val code = if (Build.VERSION.SDK_INT >= 28) {
                info.longVersionCode
            } else {
                info.versionCode.toLong()
            }
            (info.versionName ?: UNKNOWN) + " (" + code + ")"
        } catch (ignored: Throwable) {
            UNKNOWN
        }
    }

    private fun moduleVersion(): String {
        return try {
            BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")"
        } catch (ignored: Throwable) {
            UNKNOWN
        }
    }

    private fun androidVersion(): String {
        val sb = StringBuilder()
        sb.append(Build.VERSION.RELEASE)
        sb.append(" (SDK ").append(Build.VERSION.SDK_INT)
        if (Build.VERSION.PREVIEW_SDK_INT > 0) {
            sb.append(", preview=").append(Build.VERSION.PREVIEW_SDK_INT)
        }
        sb.append(", ").append(Build.VERSION.CODENAME).append(')')
        val patch = Build.VERSION.SECURITY_PATCH
        if (patch != null && patch.isNotEmpty()) {
            sb.append(", 安全补丁=").append(patch)
        }
        return sb.toString()
    }

    private fun frameworkText(): String {
        val service = App.getService() ?: return "未连接"
        return try {
            "API " + service.apiVersion
        } catch (ignored: Throwable) {
            "已连接"
        }
    }

    private fun processName(): String {
        return try {
            App.currentProcessName()
        } catch (ignored: Throwable) {
            Process.myPid().toString()
        }
    }

    private fun formatTime(timestamp: Long): String {
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        format.timeZone = TimeZone.getDefault()
        return format.format(Date(timestamp))
    }

    private fun offsetText(offsetMs: Int): String {
        val totalMinutes = offsetMs / 60000
        val sign = if (totalMinutes >= 0) "+" else "-"
        val abs = kotlin.math.abs(totalMinutes)
        return String.format(Locale.US, "UTC%s%02d:%02d", sign, abs / 60, abs % 60)
    }

    private fun duration(ms: Long): String {
        val totalSeconds = ms / 1000L
        val days = totalSeconds / 86400L
        val hours = (totalSeconds % 86400L) / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        val sb = StringBuilder()
        if (days > 0L) sb.append(days).append("天")
        if (days > 0L || hours > 0L) sb.append(hours).append("小时")
        if (days > 0L || hours > 0L || minutes > 0L) sb.append(minutes).append("分")
        sb.append(seconds).append("秒")
        return sb.toString()
    }

    private fun line(sb: StringBuilder, key: String, value: String) {
        sb.append(key).append(": ").append(value).append('\n')
    }
}
