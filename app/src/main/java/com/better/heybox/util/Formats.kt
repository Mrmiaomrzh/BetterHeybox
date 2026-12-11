package com.better.heybox.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

internal fun formatTime(timestamp: Long): String {
    val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    format.timeZone = TimeZone.getDefault()
    return format.format(Date(timestamp))
}
