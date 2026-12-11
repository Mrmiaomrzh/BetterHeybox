package com.better.heybox.util

import android.view.View

internal fun isRecyclerView(view: View): Boolean {
    var cls: Class<*>? = view.javaClass
    while (cls != null) {
        if ("androidx.recyclerview.widget.RecyclerView" == cls.name) {
            return true
        }
        cls = cls.superclass
    }
    return false
}

internal fun isInstanceNamed(cls: Class<*>, name: String): Boolean {
    var walk: Class<*>? = cls
    while (walk != null && walk != Any::class.java) {
        if (name == walk.name) {
            return true
        }
        walk = walk.superclass
    }
    return false
}
