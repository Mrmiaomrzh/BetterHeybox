package com.better.heybox

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import android.util.Log
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

object Diagnostics {

    private const val TAG = "BetterHeybox"

    private const val MAX_EXIT_RECORDS = 10
    private const val MAX_EXIT_TRACE = 256 * 1024
    private const val MAX_EXIT_TRACE_TOTAL = 1024 * 1024
    private const val MAX_LOGCAT_MAIN = 512 * 1024
    private const val MAX_LOGCAT_CRASH = 256 * 1024
    private const val MAX_ZIP_ENTRY = 2 * 1024 * 1024
    private const val LOGCAT_TIMEOUT_MS = 2500L

    data class TraceBlob(val name: String, val data: ByteArray)

    data class ExitReport(val text: String, val traces: List<TraceBlob>)

    private data class LogcatPair(val main: String, val crash: String)

    fun writeZip(context: Context, output: OutputStream) {
        val zip = ZipOutputStream(BufferedOutputStream(output, 64 * 1024))
        try {
            putText(zip, "summary.txt", buildSummary(context))
            putText(zip, "README.txt", readme())
            putFile(zip, "module-log.txt", LogRecorder.getLogFilePath())
            putFile(zip, "module-log.1.txt", LogRecorder.getLogBackupFilePath())

            val logcat = collectLogcat()
            putText(zip, "logcat-main.txt", logcat.main)
            putText(zip, "logcat-crash.txt", logcat.crash)

            val exit = collectExitReport(context)
            putText(zip, "application-exit-info.txt", exit.text)
            for (trace in exit.traces) {
                putBytes(zip, "traces/" + trace.name, trace.data)
            }

            zip.finish()
        } finally {
            try {
                zip.close()
            } catch (ignored: Throwable) {
            }
        }
    }

    private fun buildSummary(context: Context): String {
        val sb = StringBuilder(4096)
        sb.append(LogExport.buildSummaryText(context))
        sb.append('\n').append("----- AppLog -----\n")
        sb.append("PackageName: ").append(context.packageName).append('\n')
        sb.append("HostVersionCode: ").append(VersionUtils.getHeyboxVersionCode(context)).append('\n')
        sb.append("CurrentProcess: ").append(App.currentProcessName().ifBlank { "unknown" }).append('\n')
        sb.append("CurrentPid: ").append(Process.myPid()).append('\n')
        sb.append("CollectionNotes: logcat only collects the current process; abnormal exits are from ApplicationExitInfo's recent ")
            .append(MAX_EXIT_RECORDS).append(" entries.\n")
        return sb.toString()
    }

    private fun collectLogcat(): LogcatPair {
        val pid = Process.myPid()
        val mainArgs = listOf(
            "/system/bin/logcat", "-d", "-v", "threadtime", "-t", "3000", "--pid=$pid"
        )
        val crashArgs = listOf(
            "/system/bin/logcat", "-d", "-v", "threadtime", "-t", "1000", "-b", "crash", "--pid=$pid"
        )
        return LogcatPair(
            runLogcat(mainArgs, MAX_LOGCAT_MAIN),
            runLogcat(crashArgs, MAX_LOGCAT_CRASH)
        )
    }

    private fun runLogcat(args: List<String>, maxBytes: Int): String {
        val commandLine = args.joinToString(" ")
        val process = try {
            ProcessBuilder(args).redirectErrorStream(true).start()
        } catch (t: Throwable) {
            return "Command: " + commandLine + "\nUnavailable: " + t + "\n"
        }
        val out = ByteArrayOutputStream(minOf(maxBytes, 64 * 1024))
        var truncated = false
        val reader = Thread {
            try {
                process.inputStream.use { input ->
                    val buf = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        if (total < maxBytes) {
                            val take = minOf(n, maxBytes - total)
                            out.write(buf, 0, take)
                            total += take
                            if (take < n) truncated = true
                        } else {
                            truncated = true
                        }
                    }
                }
            } catch (ignored: Throwable) {
            }
        }.apply {
            isDaemon = true
            start()
        }

        var finished = false
        try {
            finished = process.waitFor(LOGCAT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        } catch (ignored: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        if (!finished) {
            process.destroy()
            try {
                process.waitFor(300, TimeUnit.MILLISECONDS)
            } catch (ignored: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        try {
            reader.join(600)
        } catch (ignored: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        val body = String(out.toByteArray(), StandardCharsets.UTF_8)
        val sb = StringBuilder(body.length + 256)
        sb.append("Command: ").append(commandLine).append('\n')
        if (!finished) {
            sb.append("[Timeout after ").append(LOGCAT_TIMEOUT_MS).append(" ms; partial output follows]\n")
        }
        if (truncated) {
            sb.append("[Truncated to ").append(maxBytes).append(" bytes]\n")
        }
        if (body.isEmpty()) {
            sb.append("(Empty; logcat may be unreadable or this process has no records in this buffer)\n")
        } else {
            sb.append(body)
        }
        return sb.toString()
    }

    fun collectExitReport(context: Context): ExitReport {
        val sb = StringBuilder(4096)
        val traces = ArrayList<TraceBlob>()
        sb.append("===== ApplicationExitInfo =====\n")
        sb.append("GenerationTime: ").append(formatTime(System.currentTimeMillis())).append('\n')
        sb.append("Tips: reason is the exit reason recorded by the system; trace is the trajectory retained by the system for ANR/native crashes.\n\n")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            sb.append("Current Android SDK=").append(Build.VERSION.SDK_INT)
                .append(" < 30, does not support ApplicationExitInfo.\n")
            return ExitReport(sb.toString(), traces)
        }
        val manager = try {
            context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        } catch (t: Throwable) {
            null
        }
        if (manager == null) {
            sb.append("Unable to retrieve ActivityManager.\n")
            return ExitReport(sb.toString(), traces)
        }
        val records = try {
            manager.getHistoricalProcessExitReasons(context.packageName, 0, MAX_EXIT_RECORDS)
        } catch (t: Throwable) {
            sb.append("Failed to read: ").append(t).append('\n')
            return ExitReport(sb.toString(), traces)
        }
        if (records.isEmpty()) {
            sb.append("No available exit records.\n")
            return ExitReport(sb.toString(), traces)
        }

        var traceBudget = MAX_EXIT_TRACE_TOTAL
        for ((index, info) in records.withIndex()) {
            appendExit(sb, index + 1, info)
            if (traceBudget <= 0) continue
            try {
                val input = info.traceInputStream ?: continue
                val max = minOf(MAX_EXIT_TRACE, traceBudget)
                val bytes = input.use { readMax(it, max) }
                if (bytes.isEmpty()) continue
                traceBudget -= bytes.size
                val suffix = if (isProbablyText(bytes)) ".txt" else ".bin"
                val name = "exit-" + (index + 1) + "-" + info.pid + "-" + info.timestamp +
                        "-" + sanitize(info.processName.ifBlank { "process" }) + suffix
                traces.add(TraceBlob(name, bytes))
                sb.append("  trace: ").append(name).append(" (").append(bytes.size).append(" bytes")
                if (bytes.size >= max) {
                    sb.append(", truncated")
                }
                sb.append(")\n")
            } catch (t: Throwable) {
                sb.append("  trace: Failed to read ").append(t).append('\n')
            }
        }
        sb.append('\n')
        return ExitReport(sb.toString(), traces)
    }

    private fun appendExit(sb: StringBuilder, index: Int, info: ApplicationExitInfo) {
        sb.append('#').append(index).append('\n')
        sb.append("  timestamp: ").append(formatTime(info.timestamp)).append('\n')
        sb.append("  reason: ").append(reasonName(info.reason))
            .append(" (").append(info.reason).append(")\n")
        sb.append("  status: ").append(info.status).append('\n')
        sb.append("  importance: ").append(info.importance).append('\n')
        sb.append("  pid: ").append(info.pid).append('\n')
        sb.append("  process: ").append(info.processName.ifBlank { "unknown" }).append('\n')
        sb.append("  pss_kb: ").append(info.pss).append('\n')
        sb.append("  rss_kb: ").append(info.rss).append('\n')
        val description = info.description
        if (!description.isNullOrEmpty()) {
            sb.append("  description: ").append(description.replace('\n', ' ')).append('\n')
        }
    }

    private fun reasonName(reason: Int): String {
        return when (reason) {
            1 -> "EXIT_SELF"
            2 -> "SIGNALED"
            3 -> "LOW_MEMORY"
            4 -> "CRASH"
            5 -> "CRASH_NATIVE"
            6 -> "ANR"
            7 -> "INITIALIZATION_FAILURE"
            8 -> "PERMISSION_CHANGE"
            9 -> "EXCESSIVE_RESOURCE_USAGE"
            10 -> "USER_REQUESTED"
            11 -> "USER_STOPPED"
            12 -> "DEPENDENCY_DIED"
            13 -> "OTHER"
            14 -> "FREEZER"
            15 -> "PACKAGE_STATE_CHANGE"
            16 -> "PACKAGE_UPDATED"
            else -> "UNKNOWN"
        }
    }

    private fun formatTime(timestamp: Long): String {
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        format.timeZone = TimeZone.getDefault()
        return format.format(Date(timestamp))
    }

    private fun isProbablyText(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return true
        var bad = 0
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            if (v == 0) return false
            if (v < 9 || (v in 14..31) || v > 126) {
                bad++
            }
        }
        return bad * 100 / bytes.size < 10
    }

    private fun sanitize(name: String): String {
        val sb = StringBuilder(name.length)
        for (c in name) {
            if (c.isLetterOrDigit() || c == '.' || c == '_' || c == '-') {
                sb.append(c)
            } else {
                sb.append('_')
            }
        }
        return sb.toString().take(48).ifEmpty { "process" }
    }

    private fun putText(zip: ZipOutputStream, name: String, text: String) {
        putBytes(zip, name, text.toByteArray(StandardCharsets.UTF_8))
    }

    private fun putBytes(zip: ZipOutputStream, name: String, bytes: ByteArray) {
        zip.putNextEntry(ZipEntry(name))
        try {
            zip.write(bytes)
        } finally {
            zip.closeEntry()
        }
    }

    private fun putFile(zip: ZipOutputStream, name: String, path: String?) {
        if (path == null) return
        val file = File(path)
        if (!file.isFile) return
        zip.putNextEntry(ZipEntry(name))
        var truncated = false
        try {
            file.inputStream().use { input ->
                val buf = ByteArray(8192)
                var total = 0
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (total < MAX_ZIP_ENTRY) {
                        val take = minOf(n, MAX_ZIP_ENTRY - total)
                        zip.write(buf, 0, take)
                        total += take
                        if (take < n) truncated = true
                    } else {
                        truncated = true
                    }
                }
            }
            if (truncated) {
                zip.write("\n[Truncated to $MAX_ZIP_ENTRY bytes]\n".toByteArray(StandardCharsets.UTF_8))
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to append diagnostic file: " + path, t)
            try {
                zip.write(("\n[Read failed: " + t + "]\n").toByteArray(StandardCharsets.UTF_8))
            } catch (ignored: Throwable) {
            }
        } finally {
            try {
                zip.closeEntry()
            } catch (ignored: Throwable) {
            }
        }
    }

    private fun readMax(input: InputStream, max: Int): ByteArray {
        val out = ByteArrayOutputStream(minOf(max, 8192))
        var total = 0
        val buf = ByteArray(8192)
        while (total < max) {
            val n = input.read(buf, 0, minOf(buf.size, max - total))
            if (n < 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    private fun readme(): String {
        return """
             BetterHeybox Diagnostics
             ========================

             Contents:
             - summary.txt: version, device, checkpoints, statistics, and diagnostic file status
             - module-log.txt / module-log.1.txt: module logs
             - logcat-main.txt: logcat for this process (up to 3000 lines, 512 KB)
             - logcat-crash.txt: crash buffer for this process (up to 1000 lines, 256 KB)
             - application-exit-info.txt: the 10 most recent system-recorded exit reasons
             - traces/: ANR/native crash traces; .bin files are binary (possibly protobuf tombstones)

             LSPosed logs are not included in this package; please provide them separately.

             Note: module-log.txt holds raw runtime lines emitted by the module itself; those
             lines are Chinese and are kept verbatim. summary.txt, README.txt, logcat headers
             and application-exit-info.txt are generated in English.

             Note: logs may contain account or post information. Review them before sharing.
             
        """.trimIndent() + "\n"
    }
}
