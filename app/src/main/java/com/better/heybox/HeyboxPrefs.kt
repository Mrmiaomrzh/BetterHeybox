package com.better.heybox

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.util.Log
import android.util.Xml
import com.better.heybox.watch.WatchConfig
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FileInputStream

object HeyboxPrefs {

    const val PREFS_NAME = "betterheybox"

    private const val TAG = "BHX-Prefs"

    private const val LOCAL_WRITE_GRACE_MS = 1500L

    @Volatile private var sPrefs: SharedPreferences? = null

    @Volatile private var sContext: Context? = null

    @Volatile private var diskStamp: Long = -1L

    @Volatile private var diskBooleans: Map<String, Boolean>? = null

    @Volatile private var lastLocalWriteAt: Long = 0L

    @JvmStatic
    fun init(context: Context?) {
        if (context != null) {
            sContext = context.applicationContext
            if (sPrefs == null) {
                sPrefs = context.applicationContext
                    .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            }
        }
    }

    @JvmStatic
    fun get(): SharedPreferences? {
        var prefs = sPrefs
        if (prefs == null) {
            val context = App.resolveAppContext()
            if (context != null) {
                sContext = context.applicationContext
                prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                sPrefs = prefs
            }
        }
        return prefs
    }

    @JvmStatic
    fun getBoolean(key: String, defaultValue: Boolean): Boolean {
        val prefs = get() ?: return defaultValue
        if (key == App.KEY_SCREENSHOT_HIDE_IMAGE_COUNT) {
            val legacyValue = prefs.all[key]
            if (legacyValue is String) {
                val repaired = legacyValue.toBooleanStrictOrNull() ?: defaultValue
                prefs.edit().putBoolean(key, repaired).apply()
                return repaired
            }
        }
        val memory = try {
            prefs.getBoolean(key, defaultValue)
        } catch (t: Throwable) {
            Log.w(TAG, "读取开关失败，使用默认值: key=" + key + ", error=" + t)
            defaultValue
        }
        val disk = diskBoolean(key) ?: return memory
        if (disk == memory) {
            return memory
        }
        if (SystemClock.elapsedRealtime() - lastLocalWriteAt < LOCAL_WRITE_GRACE_MS) {
            return memory
        }


        LogRecorder.record(
            Log.WARN, "BetterHeybox",
            "[开关] 跨进程值不一致，改用磁盘值: key=" + key + ", memory=" + memory + ", disk=" + disk
        )
        return disk
    }


    private fun diskBoolean(key: String): Boolean? {
        val context = sContext ?: App.resolveAppContext()?.applicationContext ?: return null
        val file = File(
            File(context.applicationInfo.dataDir, "shared_prefs").absolutePath,
            PREFS_NAME + ".xml"
        )
        if (!file.isFile) {
            return null
        }
        val stamp = file.lastModified() * 31L + file.length()
        if (stamp != diskStamp) {
            val parsed = parseBooleanFile(file) ?: return null
            diskBooleans = parsed
            diskStamp = stamp
        }
        return diskBooleans?.get(key)
    }

    private fun parseBooleanFile(file: File): Map<String, Boolean>? {
        return try {
            FileInputStream(file).use { input ->
                val parser = Xml.newPullParser()
                parser.setInput(input, "utf-8")
                val result = HashMap<String, Boolean>()
                var event = parser.eventType
                while (event != XmlPullParser.END_DOCUMENT) {
                    if (event == XmlPullParser.START_TAG && "boolean" == parser.name) {
                        val name = parser.getAttributeValue(null, "name")
                        if (name != null) {
                            result[name] = "true" == parser.getAttributeValue(null, "value")
                        }
                    }
                    event = parser.next()
                }
                result
            }
        } catch (t: Throwable) {
            Log.w(TAG, "解析本地配置失败: " + t)
            null
        }
    }

    @JvmStatic
    fun contains(key: String): Boolean = get()?.contains(key) ?: false

    @JvmStatic
    fun setBoolean(key: String, value: Boolean): Boolean {
        val prefs = get() ?: return false
        lastLocalWriteAt = SystemClock.elapsedRealtime()
        prefs.edit().putBoolean(key, value).apply()
        if (isWatchKey(key)) {
            WatchConfig.invalidate()
        }
        if (isFeedFilterKey(key)) {
            val hook = com.better.heybox.hooks.PostFilterHook.get()
            hook?.invalidateConfig()
        }
        if (isPostDetailKey(key)) {
            com.better.heybox.hooks.PostDetailCleanHook.refresh()
        }
        return true
    }

    @JvmStatic
    fun getString(key: String, defaultValue: String?): String? {
        val prefs = get()
        return if (prefs != null) prefs.getString(key, defaultValue) else defaultValue
    }

    @JvmStatic
    fun setString(key: String, value: String?): Boolean {
        val prefs = get() ?: return false
        prefs.edit().putString(key, value).apply()
        if (isWatchKey(key)) {
            WatchConfig.invalidate()
        }
        if (isFeedFilterKey(key)) {
            val hook = com.better.heybox.hooks.PostFilterHook.get()
            hook?.invalidateConfig()
        }
        if (isPostDetailKey(key)) {
            com.better.heybox.hooks.PostDetailCleanHook.refresh()
        }
        return true
    }

    private fun isWatchKey(key: String?): Boolean = key != null && key.startsWith("watch_")

    private fun isFeedFilterKey(key: String?): Boolean {
        if (key == null) {
            return false
        }
        return key.startsWith("post_filter_") || key.startsWith("post_min_")
                || "promote_ad" == key || "block_video_post" == key
                || "flow_diagnose" == key || "verbose_log" == key
                || "single_column_feed" == key
                || "ai_base_url" == key || "ai_model" == key
    }

    private fun isPostDetailKey(key: String?): Boolean =
        key != null && key.startsWith("post_detail_")
}
