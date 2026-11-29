package com.better.heybox

import android.content.Context
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets

object LogExport {

    private const val TAG = "BetterHeybox"

    @JvmStatic
    fun buildExportText(context: Context?): String {
        val sb = StringBuilder(8192)
        appendHeader(sb, context)
        appendSummary(sb, context)
        LogRecorder.flush()
        appendFile(sb, LogRecorder.getLogFilePath(), "Log log.txt")
        appendFile(sb, LogRecorder.getLogBackupFilePath(), "Previous log log.1.txt")
        return sb.toString()
    }

    @JvmStatic
    fun buildSummaryText(context: Context?): String {
        val sb = StringBuilder(4096)
        appendHeader(sb, context)
        appendSummary(sb, context)
        sb.append('\n').append("----- Diagnostic files -----\n")
        sb.append("Module logs: ").append(LogRecorder.sizeInfoEnglish()).append('\n')
        val modulePath = LogRecorder.getLogFilePath()
        val backupPath = LogRecorder.getLogBackupFilePath()
        sb.append("log.txt: ").append(fileState(modulePath)).append('\n')
        sb.append("log.1.txt: ").append(fileState(backupPath)).append('\n')
        return sb.toString()
    }

    private fun appendHeader(sb: StringBuilder, context: Context?) {
        sb.append("========== BetterHeybox module log export ==========\n")
        EnvironmentInfo.appendSummary(sb, context)
        sb.append("Build type: ").append(if (BuildFlags.DEBUG) "debug" else "release").append('\n')
    }

    private fun appendSummary(sb: StringBuilder, context: Context?) {
        sb.append('\n')
            .append(
                if (isModuleProcess()) "----- Module process checkpoints -----\n"
                else "----- Host process checkpoints (this process) -----\n"
            )
            .append(Checkpoint.dump()).append('\n')

        sb.append('\n').append("----- Module stats (this process) -----\n")
            .append(ModuleStats.snapshot()).append('\n')
    }

    private fun isModuleProcess(): Boolean =
        App.currentProcessName().startsWith("com.better.heybox")

    private fun fileState(path: String?): String {
        if (path == null) return "(not configured)"
        val file = File(path)
        return if (file.isFile) file.length().toString() + " bytes" else "(missing)"
    }

    private fun appendFile(sb: StringBuilder, path: String?, title: String) {
        if (path == null) {
            return
        }
        val file = File(path)
        if (!file.exists() || !file.isFile()) {
            return
        }
        try {
            val data = file.inputStream().use { readAll(it) }
            sb.append('\n').append("===== ").append(title).append(" =====\n")
                .append(String(data, StandardCharsets.UTF_8))
            if (data.isNotEmpty() && data[data.size - 1] != '\n'.code.toByte()) {
                sb.append('\n')
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to read log file: " + path, t)
        }
    }

    private fun readAll(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        while (true) {
            val n = input.read(buf)
            if (n == -1) break
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
