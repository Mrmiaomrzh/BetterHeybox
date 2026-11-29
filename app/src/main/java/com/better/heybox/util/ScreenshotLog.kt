package com.better.heybox.util

import android.util.Log
import com.better.heybox.LogRecorder







object ScreenshotLog {

    private const val TAG = "BetterHeybox"

    @JvmStatic
    fun i(message: String) {
        Log.i(TAG, message)
        try {
            LogRecorder.record(Log.INFO, TAG, message)
        } catch (ignored: Throwable) {
        }
    }

    @JvmStatic
    fun w(message: String) {
        Log.w(TAG, message)
        try {
            LogRecorder.record(Log.WARN, TAG, message)
        } catch (ignored: Throwable) {
        }
    }
}
