package com.better.heybox.watch

import com.better.heybox.MainModule

internal fun watchLog(module: MainModule?, level: Int, msg: String) {
    module?.logd(level, MainModule.TAG, "[动态推送] " + msg)
}
