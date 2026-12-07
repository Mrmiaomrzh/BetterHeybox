package com.better.heybox

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.ContextWrapper
import android.content.DialogInterface
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.better.heybox.hooks.SettingsEntryHook

object HeyboxDialogs {

    fun activityOf(context: Context?): Activity? {
        var current = context
        var depth = 0
        while (current != null && depth < 8) {
            if (current is Activity) return current
            if (current !is ContextWrapper) return null
            val base = current.baseContext
            if (base === current) return null
            current = base
            depth++
        }
        return null
    }

    fun choose(
        module: MainModule,
        activity: Activity,
        title: String,
        labels: Array<String>,
        onPick: (Int) -> Unit,
        onCancel: () -> Unit = {}
    ) {
        val fallback = Runnable {
            try {
                AlertDialog.Builder(activity)
                    .setTitle(title)
                    .setItems(labels) { dialog, which ->
                        dialog.dismiss()
                        onPick(which)
                    }
                    .setOnCancelListener { onCancel() }
                    .setNegativeButton("取消") { dialog, _ ->
                        dialog.dismiss()
                        onCancel()
                    }
                    .show()
            } catch (ignored: Throwable) {
            }
        }
        DexKitResolver.getHeyboxDialogSpec(module, activity, object : DexKitResolver.SpecCallback {
            override fun onReady(spec: DexKitResolver.HeyboxDialogSpec) {
                try {
                    val list = buildRows(activity, labels)
                    val dialog = spec.buildAndShow(
                        activity, title, list, null, null,
                        "取消", DialogInterface.OnClickListener { d, _ ->
                            d.dismiss()
                            onCancel()
                        }
                    )
                    bindRows(dialog, list, labels.size) { index ->
                        try {
                            dialog.dismiss()
                        } catch (ignored: Throwable) {
                        }
                        onPick(index)
                    }
                } catch (t: Throwable) {
                    module.logd(android.util.Log.WARN, MainModule.TAG, "原生选择弹窗失败，回退系统弹窗: " + t)
                    fallback.run()
                }
            }

            override fun onFailed(reason: String) {
                module.logd(android.util.Log.WARN, MainModule.TAG, "原生选择弹窗解析失败(" + reason + ")，回退系统弹窗")
                fallback.run()
            }
        })
    }

    fun info(
        module: MainModule,
        activity: Activity,
        title: String,
        message: String,
        positiveText: String = "确定",
        onClose: (() -> Unit)? = null
    ) {
        val fallback = Runnable {
            try {
                AlertDialog.Builder(activity)
                    .setTitle(title)
                    .setMessage(message)
                    .setPositiveButton(positiveText) { dialog, _ ->
                        dialog.dismiss()
                        onClose?.invoke()
                    }
                    .show()
            } catch (ignored: Throwable) {
            }
        }
        DexKitResolver.getHeyboxDialogSpec(module, activity, object : DexKitResolver.SpecCallback {
            override fun onReady(spec: DexKitResolver.HeyboxDialogSpec) {
                try {
                    val body = TextView(activity).apply {
                        text = message
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                        val pad = (16 * resources.displayMetrics.density).toInt()
                        setPadding(pad, pad, pad, pad)
                        setTextIsSelectable(true)
                        val color = SettingsEntryHook.hostColor(
                            activity, "color_text_primary_day_night", 0xFF333333.toInt()
                        )
                        if (color != 0) setTextColor(color)
                    }
                    val scroller = android.widget.ScrollView(activity).apply {
                        addView(body)
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            (320 * resources.displayMetrics.density).toInt()
                        )
                    }
                    spec.buildAndShow(
                        activity, title, scroller, positiveText,
                        DialogInterface.OnClickListener { d, _ ->
                            d.dismiss()
                            onClose?.invoke()
                        },
                        null, null
                    )
                } catch (t: Throwable) {
                    module.logd(android.util.Log.WARN, MainModule.TAG, "原生信息弹窗失败，回退系统弹窗: " + t)
                    fallback.run()
                }
            }

            override fun onFailed(reason: String) {
                module.logd(android.util.Log.WARN, MainModule.TAG, "原生信息弹窗解析失败(" + reason + ")，回退系统弹窗")
                fallback.run()
            }
        })
    }

    fun confirm(
        module: MainModule,
        activity: Activity,
        title: String,
        message: String,
        positiveText: String,
        onPositive: () -> Unit,
        negativeText: String = "取消",
        onNegative: (() -> Unit)? = null
    ) {
        val fallback = Runnable {
            try {
                AlertDialog.Builder(activity)
                    .setTitle(title)
                    .setMessage(message)
                    .setPositiveButton(positiveText) { dialog, _ ->
                        dialog.dismiss()
                        onPositive()
                    }
                    .setNegativeButton(negativeText) { dialog, _ ->
                        dialog.dismiss()
                        onNegative?.invoke()
                    }
                    .show()
            } catch (ignored: Throwable) {
            }
        }
        DexKitResolver.getHeyboxDialogSpec(module, activity, object : DexKitResolver.SpecCallback {
            override fun onReady(spec: DexKitResolver.HeyboxDialogSpec) {
                try {
                    val body = TextView(activity).apply {
                        text = message
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                        val pad = (16 * resources.displayMetrics.density).toInt()
                        setPadding(pad, pad, pad, pad)
                        val color = SettingsEntryHook.hostColor(
                            activity, "color_text_primary_day_night", 0xFF333333.toInt()
                        )
                        if (color != 0) setTextColor(color)
                    }
                    spec.buildAndShow(
                        activity, title, body,
                        positiveText, DialogInterface.OnClickListener { d, _ ->
                            d.dismiss()
                            onPositive()
                        },
                        negativeText, DialogInterface.OnClickListener { d, _ ->
                            d.dismiss()
                            onNegative?.invoke()
                        }
                    )
                } catch (t: Throwable) {
                    module.logd(android.util.Log.WARN, MainModule.TAG, "原生确认弹窗失败，回退系统弹窗: " + t)
                    fallback.run()
                }
            }

            override fun onFailed(reason: String) {
                module.logd(android.util.Log.WARN, MainModule.TAG, "原生确认弹窗解析失败(" + reason + ")，回退系统弹窗")
                fallback.run()
            }
        })
    }

    private fun buildRows(activity: Activity, labels: Array<String>): LinearLayout {
        val density = activity.resources.displayMetrics.density
        val list = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (8 * density).toInt()
            setPadding(pad, pad, pad, pad)
        }
        for (i in labels.indices) {
            val row = TextView(activity).apply {
                text = labels[i]
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                gravity = Gravity.CENTER_VERTICAL
                val h = (14 * density).toInt()
                setPadding((8 * density).toInt(), h, (8 * density).toInt(), h)
                val color = SettingsEntryHook.hostColor(
                    activity, "color_text_primary_day_night", 0xFF333333.toInt()
                )
                if (color != 0) setTextColor(color)
                isClickable = true
                isFocusable = true
            }
            list.addView(
                row,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        return list
    }

    private fun bindRows(dialog: android.app.Dialog, list: LinearLayout, count: Int, onPick: (Int) -> Unit) {
        for (i in 0 until count) {
            val index = i
            list.getChildAt(i)?.setOnClickListener {
                onPick(index)
            }
        }
    }
}
