package com.better.heybox.screenshot

import android.app.Activity
import android.app.Dialog
import android.content.DialogInterface
import android.content.res.ColorStateList
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.better.heybox.DexKitResolver
import com.better.heybox.MainModule
import com.better.heybox.ThemeUtils
import com.better.heybox.hooks.SettingsEntryHook
import com.better.heybox.util.ScreenshotLog
import java.lang.ref.WeakReference

internal class CaptureProgress(
    private val module: MainModule,
    activity: Activity,
    onCancel: () -> Unit
) {
    private val owner = WeakReference(activity)
    private var cancelAction: (() -> Unit)? = onCancel
    private var requested = false
    private var dialog: Dialog? = null
    private var detail: TextView? = null
    private var bar: ProgressBar? = null
    private var stage = "正在准备截图"
    private var done = 0
    private var total = 0

    fun show() {
        if (requested || cancelAction == null) return
        val host = owner.get() ?: return
        if (host.isFinishing || host.isDestroyed) return
        requested = true
        try {
            DexKitResolver.getHeyboxDialogSpec(module, host, object : DexKitResolver.SpecCallback {
                override fun onReady(spec: DexKitResolver.HeyboxDialogSpec) {
                    val activity = owner.get() ?: return
                    if (activity.isFinishing || activity.isDestroyed || dialog != null) return
                    try {
                        attach(activity, spec)
                    } catch (t: Throwable) {
                        unavailable(t.javaClass.simpleName)
                    }
                }

                override fun onFailed(reason: String) = unavailable(reason)
            })
        } catch (t: Throwable) {
            unavailable(t.javaClass.simpleName)
        }
    }

    private fun attach(host: Activity, spec: DexKitResolver.HeyboxDialogSpec) {
        val pad = ThemeUtils.dp(host, 12f)
        val content = LinearLayout(host).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        }
        detail = TextView(host).apply {
            textSize = 14f
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            val color = SettingsEntryHook.hostColor(host, "color_text_primary_day_night", 0)
            if (color != 0) setTextColor(color)
            content.addView(this, MATCH_PARENT, WRAP_CONTENT)
        }
        bar = ProgressBar(host, null, android.R.attr.progressBarStyleHorizontal).apply {
            contentDescription = "长截图进度"
            val accent = SettingsEntryHook.hostColor(host, "color_text_link_day_night", 0)
            if (accent != 0) {
                progressTintList = ColorStateList.valueOf(accent)
                indeterminateTintList = ColorStateList.valueOf(accent)
            }
            content.addView(this, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = pad })
        }
        render()
        val window = spec.buildAndShow(
            host, "正在生成长截图", content, null, null,
            "取消", DialogInterface.OnClickListener { _, _ -> cancel() }
        )
        dialog = window
        window.setCancelable(true)
        window.setCanceledOnTouchOutside(false)
        window.setOnKeyListener { _, key, event ->
            if (key != KeyEvent.KEYCODE_BACK) return@setOnKeyListener false
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) cancel()
            true
        }
        window.setOnCancelListener { cancel() }
        window.setOnDismissListener { if (dialog === window) cancel() }
    }

    fun update(stage: String, done: Int, total: Int) {
        if (cancelAction == null) return
        this.stage = stage.ifBlank { "正在生成长截图" }
        this.total = total.coerceAtLeast(0)
        this.done = done.coerceIn(0, this.total)
        render()
    }

    private fun render() {
        val progress = bar ?: return
        detail?.text = if (total > 0) "$stage（$done/$total）" else stage
        progress.isIndeterminate = total == 0
        if (total > 0) {
            progress.max = total
            progress.progress = done
        }
    }

    private fun cancel() {
        val action = cancelAction ?: return
        dismiss()
        action()
    }

    private fun unavailable(reason: String) {
        if (cancelAction == null) return
        ScreenshotLog.w("宿主长截图进度窗口不可用，继续截图：$reason")
        dismiss()
    }

    fun dismiss() {
        cancelAction = null
        owner.clear()
        detail = null
        bar = null
        val window = dialog ?: return
        dialog = null
        runCatching { window.setOnKeyListener(null) }
        runCatching { window.setOnCancelListener(null) }
        runCatching { window.setOnDismissListener(null) }
        runCatching { window.dismiss() }
    }
}
