package com.better.heybox.util

internal fun stringify(v: Any?): String = if (v == null) "null" else v.toString()
