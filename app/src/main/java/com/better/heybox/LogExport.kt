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
        appendFile(sb, LogRecorder.getLogFilePath(), "日志 log.txt")
        appendFile(sb, LogRecorder.getLogBackupFilePath(), "上一份日志 log.1.txt")
        return sb.toString()
    }

    @JvmStatic
    fun buildSummaryText(context: Context?): String {
        val sb = StringBuilder(4096)
        appendHeader(sb, context)
        appendSummary(sb, context)
        sb.append('\n').append("----- 诊断文件 -----\n")
        sb.append("模块日志: ").append(LogRecorder.sizeInfo()).append('\n')
        val modulePath = LogRecorder.getLogFilePath()
        val backupPath = LogRecorder.getLogBackupFilePath()
        sb.append("log.txt: ").append(fileState(modulePath)).append('\n')
        sb.append("log.1.txt: ").append(fileState(backupPath)).append('\n')
        return sb.toString()
    }

    private fun appendHeader(sb: StringBuilder, context: Context?) {
        sb.append("========== BetterHeybox 模块日志导出 ==========\n")
        EnvironmentInfo.appendSummary(sb, context)
        sb.append("构建类型: ").append(if (BuildFlags.DEBUG) "debug" else "release").append('\n')
    }

    private fun appendSummary(sb: StringBuilder, context: Context?) {
        sb.append('\n')
            .append(if (isModuleProcess()) "----- 模块进程检查点 -----\n" else "----- 本进程（小黑盒）检查点 -----\n")
            .append(Checkpoint.dump()).append('\n')

        sb.append('\n').append("----- 模块统计（本进程） -----\n")
            .append(ModuleStats.snapshot()).append('\n')
    }

    private fun isModuleProcess(): Boolean =
        App.currentProcessName().startsWith("com.better.heybox")

    private fun fileState(path: String?): String {
        if (path == null) return "未配置"
        val file = File(path)
        return if (file.isFile) file.length().toString() + " bytes" else "不存在"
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
            Log.e(TAG, "读取日志文件失败: $path", t)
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
