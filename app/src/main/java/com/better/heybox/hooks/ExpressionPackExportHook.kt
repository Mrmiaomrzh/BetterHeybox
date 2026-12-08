package com.better.heybox.hooks

import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import android.view.View
import android.widget.Toast
import com.better.heybox.App
import com.better.heybox.HeyboxDialogs
import com.better.heybox.MainModule
import org.json.JSONObject
import java.io.File
import java.lang.reflect.Method
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ExpressionPackExportHook(private val module: MainModule) {

    private val methodCache = HashMap<String, Method>()

    fun install(cl: ClassLoader) {
        try {
            val clazz = Class.forName("com.max.hbexpression.ExpressionShowFragmentV2", false, cl)
            val tabClass = Class.forName("com.google.android.material.tabs.TabLayout\$h", false, cl)
            val method = findTabMethod(clazz, tabClass)
            if (method == null) {
                module.logd(Log.WARN, MainModule.TAG, "表情包导出：未找到分组 Tab 方法，跳过")
                return
            }
            method.isAccessible = true
            module.hook(method).intercept { chain ->
                val result = chain.proceed()
                try {
                    if (module.isEnabled(App.KEY_EXPRESSION_EXPORT, true)) {
                        val fragment = chain.arg(0)
                        val tab = chain.arg(1)
                        val index = (chain.arg(2) as? Number)?.toInt() ?: -1
                        val custom = if (tab != null) invoke(tab, "g") as? View else null
                        if (custom != null && index >= 0) {
                            val host = tabHost(custom)
                            host.setOnLongClickListener { view ->
                                onLongPress(view, fragment, index, tab)
                                true
                            }
                        }
                    }
                } catch (t: Throwable) {
                    module.logd(Log.WARN, MainModule.TAG, "表情包导出：分组长按挂载失败: " + t)
                }
                result
            }
            module.logd(Log.INFO, MainModule.TAG, "✔ 表情包导出 Hook 已安装: ExpressionShowFragmentV2#" + method.name)
        } catch (t: Throwable) {
            module.logd(Log.WARN, MainModule.TAG, "表情包导出：Hook 安装失败: " + t)
        }
    }

    private fun findTabMethod(clazz: Class<*>, tabClass: Class<*>): Method? {
        val declared = clazz.declaredMethods
        declared.firstOrNull {
            it.name == "n5" && it.parameterTypes.size == 3 &&
                it.parameterTypes[0] == clazz && it.parameterTypes[1] == tabClass &&
                it.parameterTypes[2] == Integer.TYPE
        }?.let { return it }
        return declared.firstOrNull {
            !it.isSynthetic && it.parameterTypes.size == 3 &&
                it.parameterTypes[0] == clazz && it.parameterTypes[1] == tabClass &&
                it.parameterTypes[2] == Integer.TYPE
        }
    }

    private fun tabHost(custom: View): View {
        var current: View = custom
        var depth = 0
        while (depth < 5) {
            val parent = current.parent
            if (parent !is View) return current
            current = parent
            if (current.javaClass.name.endsWith("TabView")) return current
            depth++
        }
        return current
    }

    private fun onLongPress(view: View, fragment: Any?, index: Int, tab: Any?) {
        val context = view.context
        val pack = packAt(fragment, index)
        if (pack == null) {
            toast(context, "该分组暂不支持导出")
            module.logd(Log.WARN, MainModule.TAG, "表情包导出：未取到分组数据 index=" + index)
            return
        }
        val isFavorite = getter(pack, "isFavoriteTab") as? Boolean ?: false
        if (isFavorite) {
            selectTab(tab, view)
            view.postDelayed({ showFavoriteDialog(view, fragment) }, 700L)
            return
        }
        val code = getter(pack, "getPackGroupCode") as? String ?: ""
        val name = getter(pack, "getPackGroupName") as? String ?: code
        if (code.isBlank()) {
            toast(context, "该分组没有可导出的表情包")
            module.logd(Log.INFO, MainModule.TAG, "表情包导出：分组无编码，跳过 name=" + name)
            return
        }
        val title = if (name.isBlank()) code else name
        try {
            val activity = HeyboxDialogs.activityOf(context)
            if (activity != null) {
                HeyboxDialogs.confirm(
                    module, activity, title,
                    "导出该表情包为 zip，保存到「下载/BetterHeybox/emoji」。",
                    "导出",
                    onPositive = { startExport(context, code, title) }
                )
            } else {
                AlertDialog.Builder(context)
                    .setTitle(title)
                    .setMessage("导出该表情包为 zip，保存到「下载/BetterHeybox/emoji」。")
                    .setPositiveButton("导出") { _, _ -> startExport(context, code, title) }
                    .setNegativeButton("取消", null)
                    .show()
            }
        } catch (t: Throwable) {
            module.logd(Log.WARN, MainModule.TAG, "表情包导出：弹窗失败: " + t)
        }
    }

    private fun selectTab(tab: Any?, view: View) {
        if (tab != null) {
            val method = tab.javaClass.methods.firstOrNull {
                it.parameterTypes.isEmpty() && it.returnType == Void.TYPE &&
                    (it.name == "select" || it.name == "f")
            }
            if (method != null) {
                try {
                    method.invoke(tab)
                    return
                } catch (t: Throwable) {
                    module.logd(Log.WARN, MainModule.TAG, "表情包导出：反射选中收藏分组失败: " + t)
                }
            }
        }
        try {
            view.performClick()
        } catch (t: Throwable) {
            module.logd(Log.WARN, MainModule.TAG, "表情包导出：点击选中收藏分组失败: " + t)
        }
    }

    private fun showFavoriteDialog(view: View, fragment: Any?, attempt: Int = 0) {
        val context = view.context
        val favorites = readFavorites(fragment)
        if (favorites.isEmpty()) {
            if (attempt < 5) {
                view.postDelayed({ showFavoriteDialog(view, fragment, attempt + 1) }, 400L)
                return
            }
            toast(context, "收藏夹为空，或数据还在加载，请稍后重试")
            module.logd(Log.INFO, MainModule.TAG, "表情包导出：收藏夹为空")
            return
        }
        try {
            val activity = HeyboxDialogs.activityOf(context)
            if (activity != null) {
                HeyboxDialogs.confirm(
                    module, activity, "导出收藏表情",
                    "把收藏夹中的 " + favorites.size + " 个表情打包为 zip，保存到「下载/BetterHeybox/emoji」。",
                    "导出",
                    onPositive = { exportFavorites(context, favorites) }
                )
            } else {
                AlertDialog.Builder(context)
                    .setTitle("导出收藏表情")
                    .setMessage("把收藏夹中的 " + favorites.size + " 个表情打包为 zip，保存到「下载/BetterHeybox/emoji」。")
                    .setPositiveButton("导出") { _, _ -> exportFavorites(context, favorites) }
                    .setNegativeButton("取消", null)
                    .show()
            }
        } catch (t: Throwable) {
            module.logd(Log.WARN, MainModule.TAG, "表情包导出：收藏弹窗失败: " + t)
        }
    }

    private fun readFavorites(fragment: Any?): List<Any> {
        if (fragment == null) return emptyList()
        return try {
            val vm = invoke(fragment, "l5") ?: return emptyList()
            val live = readField(vm, "f") ?: return emptyList()
            val list = invoke(live, "f") as? List<*> ?: return emptyList()
            list.filterNotNull()
        } catch (t: Throwable) {
            module.logd(Log.WARN, MainModule.TAG, "表情包导出：读取收藏失败: " + t)
            emptyList()
        }
    }

    private fun exportFavorites(context: Context, favorites: List<Any>) {
        toast(context, "正在导出收藏表情…")
        Thread {
            var saved: String? = null
            var reason: String? = null
            try {
                val entries = ArrayList<Pair<String, ByteArray>>()
                val used = HashSet<String>()
                for (item in favorites) {
                    val path = getter(item, "getUrl") as? String ?: continue
                    val file = File(path)
                    if (!file.isFile) continue
                    var entryName = file.name.ifBlank { "emoji" }
                    if (!entryName.contains('.')) entryName = entryName + ".png"
                    var unique = entryName
                    var seq = 2
                    while (!used.add(unique)) {
                        val dot = entryName.lastIndexOf('.')
                        unique = if (dot > 0) {
                            entryName.substring(0, dot) + "_" + seq + entryName.substring(dot)
                        } else {
                            entryName + "_" + seq
                        }
                        seq++
                    }
                    entries.add(unique to file.readBytes())
                }
                if (entries.isEmpty()) {
                    reason = "收藏夹为空或文件不存在"
                } else {
                    val out = java.io.ByteArrayOutputStream()
                    ZipOutputStream(out).use { zip ->
                        for ((entryName, bytes) in entries) {
                            zip.putNextEntry(ZipEntry(entryName))
                            zip.write(bytes)
                            zip.closeEntry()
                        }
                    }
                    val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
                    saved = saveZipBytes(context, "收藏表情_" + stamp + ".zip", out.toByteArray())
                }
            } catch (t: Throwable) {
                reason = t.message ?: t.toString()
            }
            val finalSaved = saved
            val finalReason = reason
            if (finalSaved != null) {
                toast(context, "已导出到 下载/BetterHeybox/emoji/" + finalSaved)
                module.logd(Log.INFO, MainModule.TAG, "表情收藏导出完成: " + finalSaved)
            } else {
                toast(context, "导出失败：" + (finalReason ?: "未知错误"))
                module.logd(Log.WARN, MainModule.TAG, "表情收藏导出失败: " + finalReason)
            }
        }.start()
    }

    private fun startExport(context: Context, code: String, name: String) {
        toast(context, "正在导出「" + name + "」…")
        Thread {
            var saved: String? = null
            var reason: String? = null
            try {
                val version = hostVersion(context)
                val catalog = httpGetString(CATALOG_URL + version)
                val group = findGroup(catalog, code, name)
                if (group == null) {
                    reason = "接口未返回该表情包"
                } else {
                    val zipUrl = group.optString("source_url")
                    if (zipUrl.isBlank()) {
                        reason = "该表情包没有下载地址"
                    } else {
                        val label = group.optString("expression_pack_name").ifBlank { name }
                        val bytes = httpGetBytes(zipUrl)
                        saved = saveZip(context, label, code, bytes)
                    }
                }
            } catch (t: Throwable) {
                reason = t.message ?: t.toString()
            }
            val finalSaved = saved
            val finalReason = reason
            if (finalSaved != null) {
                toast(context, "已导出到 下载/BetterHeybox/emoji/" + finalSaved)
                module.logd(Log.INFO, MainModule.TAG, "表情包导出完成: " + code + " -> " + finalSaved)
            } else {
                toast(context, "导出失败：" + (finalReason ?: "未知错误"))
                module.logd(Log.WARN, MainModule.TAG, "表情包导出失败: " + code + " " + finalReason)
            }
        }.start()
    }

    private fun packAt(fragment: Any?, index: Int): Any? {
        if (fragment == null || index < 0) return null
        return try {
            val vm = invoke(fragment, "l5") ?: return null
            val live = invoke(vm, "s") ?: return null
            val list = invoke(live, "f") as? List<*> ?: return null
            list.getOrNull(index)
        } catch (t: Throwable) {
            module.logd(Log.WARN, MainModule.TAG, "表情包导出：读取分组失败: " + t)
            null
        }
    }

    private fun findGroup(catalog: String, code: String, name: String): JSONObject? {
        val groups = JSONObject(catalog).optJSONObject("result")?.optJSONArray("emoji_groups") ?: return null
        for (i in 0 until groups.length()) {
            val group = groups.optJSONObject(i) ?: continue
            if (group.optString("group_code") == code ||
                group.optString("group_name") == code ||
                group.optString("expression_pack_name") == name
            ) {
                return group
            }
        }
        return null
    }

    private fun saveZip(context: Context, label: String, code: String, bytes: ByteArray): String? {
        val safeLabel = label.replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_").trim('_').ifBlank { code }
        return saveZipBytes(context, safeLabel + "_" + code + ".zip", bytes)
    }

    private fun saveZipBytes(context: Context, fileName: String, bytes: ByteArray): String? {
        val app = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/BetterHeybox/emoji"
                )
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = app.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
            resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: run {
                resolver.delete(uri, null, null)
                return null
            }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return fileName
        }
        val dir = File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "BetterHeybox/emoji"
        )
        if (!dir.exists() && !dir.mkdirs()) return null
        val file = File(dir, fileName)
        file.writeBytes(bytes)
        return fileName
    }

    private fun hostVersion(context: Context): String {
        return try {
            @Suppress("DEPRECATION")
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            val name = info.versionName
            if (name.isNullOrBlank()) FALLBACK_VERSION else name
        } catch (t: Throwable) {
            FALLBACK_VERSION
        }
    }

    private fun httpGetString(url: String): String {
        val connection = open(url)
        try {
            val text = connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            return text
        } finally {
            connection.disconnect()
        }
    }

    private fun httpGetBytes(url: String): ByteArray {
        val connection = open(url)
        try {
            val length = connection.contentLengthLong
            if (length > MAX_BYTES) throw IllegalStateException("文件过大")
            val out = java.io.ByteArrayOutputStream()
            connection.inputStream.use { input ->
                val buffer = ByteArray(16 * 1024)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    total += read
                    if (total > MAX_BYTES) throw IllegalStateException("文件过大")
                    out.write(buffer, 0, read)
                }
            }
            return out.toByteArray()
        } finally {
            connection.disconnect()
        }
    }

    private fun open(url: String): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 60_000
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", USER_AGENT)
        connection.setRequestProperty("Accept", "*/*")
        connection.setRequestProperty("Referer", "https://www.xiaoheihe.cn/")
        val code = connection.responseCode
        if (code !in 200..299) {
            connection.disconnect()
            throw IllegalStateException("HTTP " + code)
        }
        return connection
    }

    private fun toast(context: Context, text: String) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            try {
                Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
            } catch (_: Throwable) {
            }
        }
    }

    private fun getter(target: Any, name: String): Any? = try {
        val method = methodCache.getOrPut(target.javaClass.name + "#" + name) {
            var clazz: Class<*>? = target.javaClass
            var found: Method? = null
            while (clazz != null && found == null) {
                found = try {
                    clazz.getDeclaredMethod(name)
                } catch (_: NoSuchMethodException) {
                    null
                }
                clazz = clazz.superclass
            }
            found?.also { it.isAccessible = true } ?: throw NoSuchMethodException(name)
        }
        method.invoke(target)
    } catch (t: Throwable) {
        null
    }

    private fun invoke(target: Any, name: String): Any? = getter(target, name)

    private fun readField(instance: Any, name: String): Any? {
        var clazz: Class<*>? = instance.javaClass
        while (clazz != null) {
            try {
                val field = clazz.getDeclaredField(name)
                field.isAccessible = true
                return field.get(instance)
            } catch (_: NoSuchFieldException) {
                clazz = clazz.superclass
            } catch (t: Throwable) {
                return null
            }
        }
        return null
    }

    companion object {
        private const val CATALOG_URL = "https://api.xiaoheihe.cn/bbs/app/api/emojis/list?version="
        private const val USER_AGENT = "okhttp/4.9.0"
        private const val FALLBACK_VERSION = "1.3.405"
        private const val MAX_BYTES = 100L * 1024 * 1024
    }
}
