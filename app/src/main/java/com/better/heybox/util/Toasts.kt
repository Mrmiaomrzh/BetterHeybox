package com.better.heybox.util

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast

internal fun showToast(context: Context?, text: String, long: Boolean = false) {
    if (context == null) {
        return
    }
    val app = context.applicationContext ?: context
    if (Looper.myLooper() == Looper.getMainLooper()) {
        toastOnMain(app, text, long)
    } else {
        MAIN_HANDLER.post { toastOnMain(app, text, long) }
    }
}

private val MAIN_HANDLER = Handler(Looper.getMainLooper())

private fun toastOnMain(context: Context, text: String, long: Boolean) {
    try {
        Toast.makeText(context, text, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
    } catch (_: Throwable) {
    }
}
