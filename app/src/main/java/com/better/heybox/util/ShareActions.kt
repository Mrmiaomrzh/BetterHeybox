package com.better.heybox.util

import android.content.Context
import com.better.heybox.MainModule

internal fun appendBatchSaveAction(
    actions: MutableList<Any?>,
    context: Context?,
    cl: ClassLoader,
    actionTag: String,
) {
    if (actions.any { actionTagOf(it) == actionTag }) {
        return
    }
    val actionType = Class.forName("com.max.data.model.share.IAction", false, cl)
    val customType = Class.forName("com.max.data.model.share.IAction\$CustomAction", false, cl)
    val itemType = Class.forName("com.max.data.bean.share.ActionObj", false, cl)
    val icon = context?.resources?.getIdentifier("bbs_sharebutton_download_46x46", "drawable", MainModule.TARGET_PKG) ?: 0
    val action = customType.getConstructor(String::class.java).newInstance(actionTag)
    val item = itemType.getConstructor(String::class.java, Int::class.javaObjectType, String::class.java,
        String::class.java, String::class.java, String::class.java, actionType)
        .newInstance("批量保存原图", icon, null, null, null, null, action)
    actions.add(item)
}

private fun actionTagOf(item: Any?): Any? = try {
    val action = item?.javaClass?.getMethod("getAction")?.invoke(item)
    action?.javaClass?.getMethod("getActionTag")?.invoke(action)
} catch (_: Throwable) {
    null
}
