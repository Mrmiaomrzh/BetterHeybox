package com.better.heybox.hooks

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.better.heybox.App
import com.better.heybox.HeyboxPrefs
import com.better.heybox.MainModule
import com.better.heybox.ThemeUtils
import com.better.heybox.screenshot.CaptureSession
import com.better.heybox.screenshot.CaptureProgress
import com.better.heybox.screenshot.EntryActivityPolicy
import com.better.heybox.screenshot.EntryAnchorPolicy
import com.better.heybox.screenshot.EntryProbeState
import com.better.heybox.screenshot.StreamSave
import com.better.heybox.util.ScreenshotDecor
import com.better.heybox.util.ScreenshotDecorResolver
import com.better.heybox.util.ScreenshotExporter
import com.better.heybox.util.ScreenshotIds
import com.better.heybox.util.ScreenshotLog
import com.better.heybox.util.ScreenshotPages
import com.better.heybox.util.ScreenshotRenderer
import com.better.heybox.util.ScreenshotSelectionManager
import com.better.heybox.util.ScreenshotUnit
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.io.File
import kotlin.math.max
import kotlin.math.min
import com.better.heybox.util.isRecyclerView
import com.better.heybox.util.showToast

class ScreenshotCaptureHook(private val module: MainModule) {

    private val mainHandler = Handler(Looper.getMainLooper())

    private var resumedActivity: WeakReference<Activity?> = WeakReference(null)
    private var lifecycleToken = 0L
    private var lifecycleSettled = false
    private val activePageRoots = ArrayList<PageRoot>()

    private var barHost: WeakReference<Activity?> = WeakReference(null)
    private var entryButton: View? = null
    private var actionBar: LinearLayout? = null
    private var countView: TextView? = null
    private var postChip: TextView? = null
    private var idsLogged = false

    private var capturing = false
    private var session: CaptureSession? = null
    private var modeListener: ScreenshotSelectionManager.Listener? = null

    @Volatile
    private var captureCancelled = false
    @Volatile
    private var captureSeq = 0
    private var capturePhase = PHASE_IDLE
    private var captureActivity: WeakReference<Activity?> = WeakReference(null)
    private var captureContext: Context? = null
    private var captureShare = false
    private var captureSource = SOURCE_SELECTION
    private var captureDecor: ScreenshotDecor? = null
    private var captureBackground = 0
    private var captureRequestAt = 0L
    private var captureSessionAt = 0L
    private var captureEncodeAt = 0L
    private var progress: CaptureProgress? = null
    private val progressLock = Any()
    private var progressPostPending = false
    private var progressLastPostAt = 0L
    private var pendingStage = ""
    private var pendingDone = 0
    private var pendingTotal = 0
    private val entryProbe = EntryProbeState()
    private var probeScheduled = false
    private var probeScheduledGeneration = 0
    private var probeScheduledAt = 0L
    private var observedDecor: WeakReference<View?> = WeakReference(null)
    private val watchedAnchors = ArrayList<WeakReference<View>>()
    private val anchorWatcher = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) {}
        override fun onViewDetachedFromWindow(view: View) {
            mainHandler.post { onAnchorDetached(view) }
        }
    }
    private val entryButtonWatcher = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) {}
        override fun onViewDetachedFromWindow(view: View) {
            mainHandler.post { onEntryButtonDetached(view) }
        }
    }

    private val probeRunnable = Runnable {
        if (!probeScheduled) return@Runnable
        val generation = probeScheduledGeneration
        probeScheduled = false
        probeScheduledAt = 0L
        if (generation != entryProbe.generation) return@Runnable
        try {
            runProbe(generation)
        } catch (throwable: Throwable) {
            module.logd(Log.WARN, TAG, "截图入口探测异常: $throwable")
            stopEntryProbe("probe-error")
        }
    }

    private val layoutListener = ViewTreeObserver.OnGlobalLayoutListener {
        try {
            onLayoutHint()
        } catch (throwable: Throwable) {
            module.logd(Log.WARN, TAG, "截图入口布局监听异常: $throwable")
            stopEntryProbe("layout-error")
        }
    }

    fun install(classLoader: ClassLoader) {
        if (!module.isEnabled(App.KEY_SCREENSHOT_ENABLED, true)) {
            module.logd(Log.INFO, TAG, "截图功能已关闭，跳过安装")
            return
        }
        instance = this
        modeListener?.let { ScreenshotSelectionManager.get().removeListener(it) }
        val listener = object : ScreenshotSelectionManager.Listener {
            override fun onSelectionChanged(count: Int) {
                updateBarState()
            }

            override fun onModeChanged(active: Boolean) {
                onSelectionModeChanged(active)
            }
        }
        modeListener = listener
        ScreenshotSelectionManager.get().addListener(listener)
        try {
            ScreenshotPageEvents.install(module, classLoader) { activity, root, active ->
                onPageEvent(activity, root, active)
            }
        } catch (throwable: Throwable) {
            module.logd(Log.WARN, TAG, "截图页面事件安装失败: $throwable")
        }
        try {
            hookActivityLifecycle()
            module.logd(Log.INFO, TAG, "截图捕获已安装")
        } catch (throwable: Throwable) {
            module.logd(Log.ERROR, TAG, "截图捕获安装失败: $throwable", throwable)
        }
    }

    @Throws(Throwable::class)
    private fun hookActivityLifecycle() {
        val onResume = Activity::class.java.getDeclaredMethod("onResume")
        module.hook(onResume).intercept { chain ->
            val self = chain.instanceOrNull
            val activity = self as? Activity
            if (activity == null) {
                return@intercept chain.proceed()
            }
            val token = ++lifecycleToken
            lifecycleSettled = false
            resumedActivity = WeakReference(activity)
            val result = chain.proceed()
            if (token == lifecycleToken && resumedActivity.get() === activity
                && !activity.isFinishing && !activity.isDestroyed
            ) {
                lifecycleSettled = true
                if (entryProbe.recoveryUsed) {
                    entryProbe.resetRecoveryBudget()
                    probeLog("截图入口恢复预算重置 reason=activity-resumed")
                }
                try {
                    refreshFor(activity)
                } catch (throwable: Throwable) {
                    module.logd(Log.DEBUG, TAG, "截图入口首次刷新失败: $throwable")
                }
            }
            result
        }
        val onPause = Activity::class.java.getDeclaredMethod("onPause")
        module.hook(onPause).intercept { chain ->
            val self = chain.instanceOrNull
            if (self is Activity && resumedActivity.get() === self) {
                val activity = self
                lifecycleToken++
                lifecycleSettled = false
                resumedActivity = WeakReference(null)
                stopEntryProbe("activity-pausing")
                try {
                    onPaused(activity)
                } catch (throwable: Throwable) {
                    module.logd(Log.WARN, TAG, "宿主页面暂停清理失败: $throwable")
                }
            }
            chain.proceed()
        }

        try {
            val onBackPressed = Activity::class.java.getDeclaredMethod("onBackPressed")
            module.hook(onBackPressed).intercept { chain ->
                val self = chain.instanceOrNull
                if (self is Activity) {
                    val activity = self
                    if (session?.activity === activity) {
                        session?.cancel()
                        return@intercept null
                    }
                    if (resumedActivity.get() === activity
                        && ScreenshotSelectionManager.get().isActive()
                    ) {
                        module.logd(Log.INFO, TAG, "截图模式拦截 BACK，退出选择模式")
                        ScreenshotSelectionManager.get().exit()
                        return@intercept null
                    }
                }
                chain.proceed()
            }
        } catch (throwable: Throwable) {
            module.logd(Log.WARN, TAG, "截图 BACK 拦截安装失败: $throwable")
        }

        val dispatch = Activity::class.java.getDeclaredMethod("dispatchTouchEvent", MotionEvent::class.java)
        module.hook(dispatch).intercept { chain ->
            val self = chain.instanceOrNull
            val arg = chain.arg(0)
            if (self is Activity && arg is MotionEvent) {
                try {
                    if (ScreenshotSelectionManager.get().onActivityTouch(self, arg)) {
                        return@intercept java.lang.Boolean.TRUE
                    }
                } catch (throwable: Throwable) {
                    module.logd(Log.DEBUG, TAG, "截图触摸处理失败: $throwable")
                }
            }
            chain.proceed()
        }
    }

    private fun onPaused(activity: Activity) {
        if (capturing && captureActivity.get() === activity) {
            module.logd(Log.INFO, TAG, "宿主页面暂停，取消进行中的截图")
            cancelCapture()
        }
        stopEntryProbe("activity-paused")
        if (ScreenshotSelectionManager.get().isActive()) {
            ScreenshotSelectionManager.get().exit()
        }
        removeActionBar()
        removeEntryButton()
        clearPageRoots(activity)
    }

    private fun refreshFor(activity: Activity) {
        if (resumedActivity.get() !== activity || !lifecycleSettled) return
        if (activity.isFinishing || activity.isDestroyed) return
        refreshEntry(activity)
    }

    private fun attachLayoutObserver(activity: Activity) {
        val decor: View? = try {
            activity.window?.decorView
        } catch (throwable: Throwable) {
            null
        }
        val previous = observedDecor.get()
        if (previous != null && previous !== decor) detachLayoutObserver()
        if (decor == null || observedDecor.get() === decor) return
        detachLayoutObserver()
        try {
            decor.viewTreeObserver.addOnGlobalLayoutListener(layoutListener)
            observedDecor = WeakReference(decor)
        } catch (throwable: Throwable) {
            module.logd(Log.DEBUG, TAG, "截图入口布局监听注册失败: $throwable")
        }
    }

    private fun detachLayoutObserver() {
        val decor = observedDecor.get()
        observedDecor = WeakReference(null)
        if (decor == null) return
        try {
            val observer = decor.viewTreeObserver
            if (observer.isAlive) observer.removeOnGlobalLayoutListener(layoutListener)
        } catch (throwable: Throwable) {
            module.logd(Log.DEBUG, TAG, "截图入口布局监听移除失败: $throwable")
        }
    }

    private fun refreshEntry(activity: Activity) {
        if (resumedActivity.get() !== activity || !lifecycleSettled) return
        if (activity.isFinishing || activity.isDestroyed) return
        if (capturing) {
            stopEntryProbe("capturing")
            removeEntryButton()
            return
        }
        if (ScreenshotSelectionManager.get().isActive()) {
            stopEntryProbe("selection-mode")
            removeEntryButton()
            ensureActionBar()
            return
        }
        if (!isEligibleActivity(activity)) {
            stopEntryProbe("not-eligible")
            removeEntryButton()
            return
        }
        if (entryProbe.mode == EntryProbeState.Mode.EXHAUSTED) {
            if (!entryProbe.recoveryUsed) attachLayoutObserver(activity)
            return
        }
        if (entryProbe.mode == EntryProbeState.Mode.FOUND && entryButton != null) return
        if (entryProbe.isSearching) return
        beginEntryProbe(activity, "refresh")
    }

    private class PageRoot(sourceActivity: Activity, sourceRoot: View) {
        val activity = WeakReference(sourceActivity)
        val root = WeakReference(sourceRoot)
    }

    private class EntryTarget(val body: View?, val comments: List<View>, val anchors: List<View>)

    private fun onPageEvent(activity: Activity, root: View, active: Boolean) {
        if (active) {
            if (resumedActivity.get() !== activity) return
            val targetPage = isTargetActivity(activity)
            val firstSharedRoot = !targetPage && activeRootsFor(activity).isEmpty()
            if (firstSharedRoot && (entryProbe.recoveryUsed || entryProbe.mode == EntryProbeState.Mode.EXHAUSTED)) {
                stopEntryProbe("new-shared-page")
                entryProbe.resetRecoveryBudget()
                probeLog("截图入口恢复预算重置 reason=new-shared-page")
            }
            if (!addPageRoot(activity, root)) return
            probeLog("截图入口页面事件 active root=" + describe(root) + " roots=" + activePageRoots.size)
            if (!lifecycleSettled || capturing || ScreenshotSelectionManager.get().isActive()) return
            if (activity.isFinishing || activity.isDestroyed) return
            if (entryProbe.mode == EntryProbeState.Mode.EXHAUSTED) return
            if (entryProbe.isSearching) return
            if (entryProbe.mode == EntryProbeState.Mode.FOUND && entryButton != null) return
            beginEntryProbe(activity, "page-root-active")
            return
        }
        if (!removePageRoot(activity, root)) return
        probeLog("截图入口页面事件 inactive root=" + describe(root) + " roots=" + activePageRoots.size)
        if (resumedActivity.get() !== activity || !lifecycleSettled) return
        if (activity.isFinishing || activity.isDestroyed) return
        stopEntryProbe("page-root-inactive")
        if (capturing && captureActivity.get() === activity) cancelCapture()
        if (ScreenshotSelectionManager.get().isActive()) ScreenshotSelectionManager.get().exit()
        removeActionBar()
        removeEntryButton()
        refreshEntry(activity)
    }

    private fun addPageRoot(activity: Activity, root: View): Boolean {
        pruneActiveRoots()
        if (activePageRoots.any { it.activity.get() === activity && it.root.get() === root }) return false
        activePageRoots.add(PageRoot(activity, root))
        return true
    }

    private fun removePageRoot(activity: Activity, root: View): Boolean {
        pruneActiveRoots()
        return activePageRoots.removeAll { it.activity.get() === activity && it.root.get() === root }
    }

    private fun pruneActiveRoots() {
        val iterator = activePageRoots.iterator()
        while (iterator.hasNext()) {
            val page = iterator.next()
            if (page.activity.get() == null || page.root.get() == null) iterator.remove()
        }
    }

    private fun activeRootsFor(activity: Activity): List<View> {
        pruneActiveRoots()
        val roots = ArrayList<View>()
        for (page in activePageRoots) {
            if (page.activity.get() !== activity) continue
            val root = page.root.get() ?: continue
            roots.add(root)
        }
        return roots
    }

    private fun clearPageRoots(activity: Activity) {
        pruneActiveRoots()
        activePageRoots.removeAll { it.activity.get() === activity }
    }

    private fun isHostActivity(activity: Activity): Boolean {
        return try {
            activity.packageName == MainModule.TARGET_PKG
        } catch (throwable: Throwable) {
            false
        }
    }

    private fun superClassNames(activity: Activity): List<String> {
        val names = ArrayList<String>()
        var type: Class<*>? = activity.javaClass.superclass
        while (type != null && type != Any::class.java && names.size < 64) {
            names.add(type.name)
            type = type.superclass
        }
        return names
    }

    private fun isTargetActivity(activity: Activity): Boolean {
        return try {
            isHostActivity(activity) && EntryActivityPolicy.isTarget(activity.javaClass.name, superClassNames(activity))
        } catch (throwable: Throwable) {
            false
        }
    }

    private fun isEligibleActivity(activity: Activity): Boolean {
        if (!isHostActivity(activity)) return false
        val className = activity.javaClass.name
        val supers = superClassNames(activity)
        if (EntryActivityPolicy.isDeniedActivity(className, supers)) return false
        if (EntryActivityPolicy.isTarget(className, supers)) return true
        return activeRootsFor(activity).isNotEmpty()
    }

    private fun probeLog(message: String) {
        if (ScreenshotSelectionManager.get().isDebug()) ScreenshotLog.i(message)
        else module.logd(Log.DEBUG, TAG, message)
    }

    private fun scheduleProbeAt(generation: Int, targetAtMs: Long) {
        mainHandler.removeCallbacks(probeRunnable)
        probeScheduled = true
        probeScheduledGeneration = generation
        probeScheduledAt = targetAtMs
        mainHandler.postDelayed(probeRunnable, max(0L, targetAtMs - SystemClock.uptimeMillis()))
    }

    private fun scheduleProbeIfEarlier(generation: Int, targetAtMs: Long) {
        if (generation != entryProbe.generation || !entryProbe.isSearching) return
        if (probeScheduled && probeScheduledGeneration == generation && probeScheduledAt <= targetAtMs) return
        scheduleProbeAt(generation, targetAtMs)
    }

    private fun onLayoutHint() {
        val activity = resumedActivity.get() ?: return
        if (!lifecycleSettled || activity.isFinishing || activity.isDestroyed) return
        if (capturing || ScreenshotSelectionManager.get().isActive()) return
        val now = SystemClock.uptimeMillis()
        if (entryProbe.mode == EntryProbeState.Mode.EXHAUSTED) {
            if (!isEligibleActivity(activity) || entryProbe.recoveryUsed) {
                detachLayoutObserver()
                return
            }
            val step = entryProbe.recoverAfterExhausted(now)
            if (step == null) {
                detachLayoutObserver()
                return
            }
            scheduleProbeAt(entryProbe.generation, now + step.delayMs)
            probeLog("截图入口探测耗尽后恢复 reason=host-layout activity=${activity.javaClass.name}" +
                " generation=${entryProbe.generation} delay=${step.delayMs}ms recoveryUsed=${entryProbe.recoveryUsed}")
            return
        }
        val generation = entryProbe.generation
        if (!entryProbe.isSearching) return
        val step = entryProbe.onLayout(generation, now)
        when (step.action) {
            EntryProbeState.Action.SCAN_NOW -> scheduleProbeIfEarlier(generation, now)
            EntryProbeState.Action.SCHEDULE -> scheduleProbeIfEarlier(generation, now + step.delayMs)
            EntryProbeState.Action.STOP -> finishProbeExhausted(activity, now, "layout-timeout")
            else -> {}
        }
    }

    private fun finishProbeExhausted(activity: Activity, now: Long, via: String) {
        val canRecover = entryProbe.canRecoverAfterExhausted
        probeLog("截图入口探测耗尽 reason=$via attempts=${entryProbe.attempts} scans=${entryProbe.totalScans}" +
            " elapsed=${now - entryProbe.startedAtMs}ms layoutRecovery=$canRecover recoveryUsed=${entryProbe.recoveryUsed}")
        stopEntryProbe("exhausted", preserveExhausted = true)
        if (!canRecover) return
        if (resumedActivity.get() !== activity || !lifecycleSettled) return
        if (activity.isFinishing || activity.isDestroyed) return
        if (capturing || ScreenshotSelectionManager.get().isActive()) return
        if (!isEligibleActivity(activity)) return
        attachLayoutObserver(activity)
        probeLog("截图入口等待宿主容器布局恢复一次 activity=${activity.javaClass.name}" +
            " generation=${entryProbe.generation}")
    }

    private fun beginEntryProbe(activity: Activity, reason: String) {
        if (resumedActivity.get() !== activity || !lifecycleSettled) return
        if (activity.isFinishing || activity.isDestroyed) return
        if (capturing || ScreenshotSelectionManager.get().isActive()) return
        if (!isEligibleActivity(activity)) {
            stopEntryProbe("not-eligible")
            removeEntryButton()
            return
        }
        verifyIdsOnce(activity)
        stopEntryProbe("restart:$reason")
        removeEntryButton()
        val now = SystemClock.uptimeMillis()
        val step = entryProbe.begin(now)
        scheduleProbeAt(entryProbe.generation, now + step.delayMs)
        attachLayoutObserver(activity)
        probeLog("截图入口探测开始 reason=$reason activity=${activity.javaClass.name}" +
            " generation=${entryProbe.generation} initial=${step.delayMs}ms attemptsMax=${entryProbe.maxAttempts}" +
            " timeout=${entryProbe.timeoutMs}ms")
    }

    private fun stopEntryProbe(reason: String, preserveExhausted: Boolean = false) {
        val wasSearching = entryProbe.isSearching
        val attempts = entryProbe.attempts
        val scans = entryProbe.totalScans
        val startedAt = entryProbe.startedAtMs
        mainHandler.removeCallbacks(probeRunnable)
        probeScheduled = false
        probeScheduledAt = 0L
        if (wasSearching) {
            probeLog("截图入口探测停止 reason=$reason attempts=$attempts scans=$scans" +
                " elapsed=${SystemClock.uptimeMillis() - startedAt}ms")
        }
        if (preserveExhausted && entryProbe.mode == EntryProbeState.Mode.EXHAUSTED) {
            entryProbe.invalidatePendingAtExhausted()
        } else {
            entryProbe.invalidate()
        }
        detachLayoutObserver()
        detachAnchorWatchers()
    }

    private fun runProbe(generation: Int) {
        if (generation != entryProbe.generation || !entryProbe.isSearching) return
        val activity = resumedActivity.get()
        if (activity == null || !lifecycleSettled || activity.isFinishing || activity.isDestroyed) {
            stopEntryProbe("stale-page")
            return
        }
        if (capturing || ScreenshotSelectionManager.get().isActive()) {
            stopEntryProbe("ui-active")
            return
        }
        if (!isEligibleActivity(activity)) {
            removeEntryButton()
            stopEntryProbe("not-eligible")
            return
        }
        val hit = try {
            findEntryTargets(activity)
        } catch (throwable: Throwable) {
            module.logd(Log.DEBUG, TAG, "截图入口查找目标失败: $throwable")
            null
        }
        val now = SystemClock.uptimeMillis()
        val step = entryProbe.onScan(generation, now, hit != null)
        when (step.action) {
            EntryProbeState.Action.SCHEDULE -> {
                probeLog("截图入口探测扫描 attempt=${entryProbe.attempts}/${entryProbe.maxAttempts}" +
                    " totalScans=${entryProbe.totalScans} found=false next=${step.delayMs}ms mode=${entryProbe.mode}")
                scheduleProbeAt(generation, now + step.delayMs)
            }
            EntryProbeState.Action.FOUND -> {
                detachLayoutObserver()
                val target = hit!!
                val attached = ensureEntryButton(activity)
                if (attached) {
                    attachAnchorWatchers(target.anchors)
                    probeLog("截图入口探测命中 attempt=${entryProbe.attempts} totalScans=${entryProbe.totalScans}" +
                        " body=${describe(target.body)} comments=${target.comments.size} stableAnchors=${target.anchors.size}")
                } else {
                    stopEntryProbe("entry-attach-failed")
                    module.logd(Log.WARN, TAG, "截图入口按钮挂载失败 activity=${activity.javaClass.name}")
                }
            }
            EntryProbeState.Action.STOP -> finishProbeExhausted(activity, now, "scan")
            else -> {}
        }
    }

    private fun ensureActionBar() {
        var activity = barHost.get()
        if (activity == null || activity.isFinishing) {
            activity = resumedActivity.get()
        }
        if (activity == null || activity.isFinishing) {
            return
        }
        val bar = actionBar
        if (bar != null && bar.parent is ViewGroup) {
            return
        }
        module.logd(
            Log.INFO, TAG, "截图工具条已脱离父容器，重新挂载 activity="
                    + activity.javaClass.simpleName
        )
        barHost = WeakReference(activity)
        showActionBar(activity)
    }

    private fun isWithinScope(view: View, root: View): Boolean {
        var current: View? = view
        while (current != null) {
            if (current === root) return true
            current = current.parent as? View
        }
        return false
    }

    private fun findEntryTargets(activity: Activity): EntryTarget? {
        val decor = try {
            activity.window?.decorView
        } catch (throwable: Throwable) {
            null
        }
        if (decor == null) return null
        pruneActiveRoots()
        val scopes = if (isTargetActivity(activity)) listOf(decor) else activeRootsFor(activity)
        if (scopes.isEmpty()) return null
        val comments = ArrayList<View>()
        val commentId = try {
            ScreenshotIds.id(activity, ScreenshotIds.COMMENT_BLOCK)
        } catch (throwable: Throwable) {
            0
        }
        if (commentId != 0) {
            for (scope in scopes) {
                val block = ScreenshotIds.findDescendantById(scope, commentId)
                if (block != null && block.isShown && block.height > 100 && comments.none { it === block }) {
                    comments.add(block)
                }
            }
        }
        val body = try {
            ScreenshotSelectionManager.get().findPostBody(activity)
        } catch (throwable: Throwable) {
            module.logd(Log.DEBUG, TAG, "截图入口正文查找失败: $throwable")
            null
        }
        val scopedBody = if (body != null && body.isAttachedToWindow && scopes.any { isWithinScope(body, it) }) body else null
        if (scopedBody == null && comments.isEmpty()) return null
        val anchors = ArrayList<View>()
        for (scope in scopes) {
            if (anchors.none { it === scope }) anchors.add(scope)
        }
        fun addStableAnchor(target: View) {
            for (scope in scopes) {
                val chain = ancestorsWithin(target, scope)
                if (chain.isEmpty()) continue
                val stable = EntryAnchorPolicy.stableAnchor(scope, chain) { isRecyclerView(it) }
                if (anchors.none { it === stable }) anchors.add(stable)
            }
        }
        for (comment in comments) addStableAnchor(comment)
        if (scopedBody != null) addStableAnchor(scopedBody)
        return EntryTarget(scopedBody, comments, anchors)
    }

    private fun ancestorsWithin(view: View, scope: View): List<View> {
        val chain = ArrayList<View>()
        var current: View? = view
        while (current != null) {
            chain.add(current)
            if (current === scope) return chain
            current = current.parent as? View
        }
        return emptyList()
    }

    private fun attachAnchorWatchers(anchors: List<View>) {
        detachAnchorWatchers()
        for (anchor in anchors) {
            try {
                anchor.addOnAttachStateChangeListener(anchorWatcher)
                watchedAnchors.add(WeakReference(anchor))
            } catch (throwable: Throwable) {
                module.logd(Log.DEBUG, TAG, "截图入口锚点监听注册失败: $throwable")
            }
        }
    }

    private fun detachAnchorWatchers() {
        if (watchedAnchors.isEmpty()) return
        for (reference in watchedAnchors) {
            val anchor = reference.get() ?: continue
            try {
                anchor.removeOnAttachStateChangeListener(anchorWatcher)
            } catch (_: Throwable) {
            }
        }
        watchedAnchors.clear()
    }

    private fun onAnchorDetached(view: View) {
        if (watchedAnchors.none { it.get() === view }) return
        val activity = resumedActivity.get() ?: return
        if (!lifecycleSettled || capturing || ScreenshotSelectionManager.get().isActive()) return
        if (entryProbe.mode != EntryProbeState.Mode.FOUND || entryButton == null) return
        if (!isEligibleActivity(activity)) return
        probeLog("截图入口失效 reason=anchor-detached anchor=${describe(view)}")
        beginEntryProbe(activity, "anchor-detached")
    }

    private fun onEntryButtonDetached(view: View) {
        if (entryButton !== view) return
        entryButton = null
        try {
            view.removeOnAttachStateChangeListener(entryButtonWatcher)
        } catch (_: Throwable) {
        }
        ScreenshotSelectionManager.get().unignore(view)
        val activity = resumedActivity.get() ?: return
        if (!lifecycleSettled || capturing || ScreenshotSelectionManager.get().isActive()) return
        if (entryProbe.mode != EntryProbeState.Mode.FOUND || !isEligibleActivity(activity)) return
        probeLog("截图入口失效 reason=entry-button-detached button=${describe(view)}")
        beginEntryProbe(activity, "entry-button-detached")
    }

    private fun describe(view: View?): String {
        if (view == null) {
            return "null"
        }
        return view.javaClass.simpleName + "#" + ScreenshotIds.entryName(view) +
                "(w=" + view.width + ",h=" + view.height + ")"
    }

    private fun ensureEntryButton(activity: Activity): Boolean {
        val content = contentOf(activity) ?: return false
        if (entryButton != null && entryButton!!.parent === content) {
            return true
        }
        removeEntryButton()
        val context: Context = activity
        val dark = ThemeUtils.isDarkMode(context)
        val button = TextView(context)
        button.text = "截图"
        button.textSize = 13f
        button.setTextColor(0xFFFFFFFF.toInt())
        button.gravity = Gravity.CENTER
        button.setCompoundDrawablesWithIntrinsicBounds(
            CameraIconDrawable(0xFFFFFFFF.toInt(), context.resources.displayMetrics.density),
            null, null, null
        )
        button.compoundDrawablePadding = ThemeUtils.dp(context, 5f)
        val padH = ThemeUtils.dp(context, 12f)
        val padV = ThemeUtils.dp(context, 8f)
        button.setPadding(padH, padV, padH, padV)
        val background = GradientDrawable()
        background.shape = GradientDrawable.RECTANGLE
        background.cornerRadius = ThemeUtils.dp(context, 20f).toFloat()
        background.setColor(if (dark) 0xE6333338.toInt() else 0xE61F2937.toInt())
        background.setStroke(ThemeUtils.dp(context, 1f), 0x55FFFFFF)
        button.background = background
        button.alpha = 0.92f
        button.elevation = ThemeUtils.dp(context, 4f).toFloat()
        button.setOnClickListener {
            module.logd(Log.INFO, TAG, "截图入口被点击")
            var current = resumedActivity.get()
            if (current == null || current.isFinishing) {
                current = activity
            }
            enterSelectionMode(current)
        }
        val margin = ThemeUtils.dp(context, 12f)
        val params: ViewGroup.LayoutParams
        if (content is FrameLayout) {
            val frameParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END
            )
            frameParams.rightMargin = margin
            frameParams.bottomMargin = ThemeUtils.dp(context, 140f)
            params = frameParams
        } else {
            params = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        try {
            content.addView(button, params)
            button.addOnAttachStateChangeListener(entryButtonWatcher)
            entryButton = button
            ScreenshotSelectionManager.get().ignore(button)
            animateIn(button, ThemeUtils.dp(context, 10f), 0.92f)
            return true
        } catch (throwable: Throwable) {
            module.logd(Log.DEBUG, TAG, "截图入口按钮添加失败: $throwable")
            if (entryButton === button) {
                removeEntryButton()
            } else {
                try {
                    content.removeView(button)
                } catch (_: Throwable) {
                }
            }
            return false
        }
    }

    private fun removeEntryButton() {
        val button = entryButton
        entryButton = null
        if (button != null) {
            try {
                button.removeOnAttachStateChangeListener(entryButtonWatcher)
            } catch (_: Throwable) {
            }
            ScreenshotSelectionManager.get().unignore(button)
        }
        animateOut(button)
    }

    fun enterSelectionMode(activity: Activity?) {
        if (activity == null || activity.isFinishing) {
            return
        }
        val entered = ScreenshotSelectionManager.get().enter(activity)
        module.logd(
            Log.INFO, TAG, "进入多选模式 entered=$entered activity="
                    + activity.javaClass.simpleName
        )
        if (!entered) {
            toast(activity, "当前页面没有可截图的内容")
            return
        }
        barHost = WeakReference(activity)
        if (HeyboxPrefs.getBoolean(App.KEY_SCREENSHOT_QRCODE, false)) {
            ScreenshotDecorResolver.warmUp(activity)
        }
        ScreenshotSelectionManager.get().logBodySearch(activity)
    }

    private fun onSelectionModeChanged(active: Boolean) {
        if (active) {
            var activity = barHost.get()
            if (activity == null || activity.isFinishing) {
                activity = resumedActivity.get()
            }
            if (activity == null || activity.isFinishing) {
                ScreenshotSelectionManager.get().exit()
                return
            }
            barHost = WeakReference(activity)
            stopEntryProbe("selection-mode")
            removeEntryButton()
            showActionBar(activity)
        } else {
            removeActionBar()
            if (capturing) return
            val activity = resumedActivity.get()
            if (activity != null && !activity.isFinishing && !activity.isDestroyed) {
                refreshEntry(activity)
            }
        }
    }

    private fun showActionBar(activity: Activity) {
        val content = contentOf(activity) ?: return
        detachActionBar()
        val context: Context = activity
        val dark = ThemeUtils.isDarkMode(context)
        val surface = if (dark) 0xFF232327.toInt() else 0xFFFFFFFF.toInt()
        val textColor = if (dark) 0xFFECECEC.toInt() else 0xFF1F1F1F.toInt()

        val bar = LinearLayout(context)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.gravity = Gravity.CENTER_VERTICAL
        bar.setPadding(
            ThemeUtils.dp(context, 12f), ThemeUtils.dp(context, 8f),
            ThemeUtils.dp(context, 12f), ThemeUtils.dp(context, 8f)
        )
        val background = GradientDrawable()
        background.shape = GradientDrawable.RECTANGLE
        background.cornerRadius = ThemeUtils.dp(context, 14f).toFloat()
        background.setColor(surface)
        background.setStroke(
            ThemeUtils.dp(context, 1f),
            if (dark) 0x33FFFFFF else 0x14000000
        )
        bar.background = background
        bar.elevation = ThemeUtils.dp(context, 8f).toFloat()

        countView = TextView(context)
        countView!!.setTextColor(textColor)
        countView!!.textSize = 13f
        countView!!.text = "已选 0"
        bar.addView(
            countView,
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )

        postChip = newChip(context, "帖子", textColor)
        postChip!!.setOnClickListener {
            val host = barHost.get() ?: return@setOnClickListener
            val postBody = ScreenshotSelectionManager.get().findPostBody(host)
            if (postBody != null) {
                ScreenshotSelectionManager.get().togglePostBody(postBody)
            }
        }
        bar.addView(postChip)

        val selectAll = newChip(context, "全选", textColor)
        selectAll.setOnClickListener { ScreenshotSelectionManager.get().selectAll() }
        bar.addView(selectAll)

        val save = newChip(context, "保存", ACCENT)
        save.setOnClickListener { requestCapture(false) }
        bar.addView(save)

        val share = newChip(context, "分享", ACCENT)
        share.setOnClickListener { requestCapture(true) }
        bar.addView(share)

        val exit = newChip(context, "退出", textColor)
        exit.setOnClickListener { ScreenshotSelectionManager.get().exit() }
        bar.addView(exit)

        val margin = ThemeUtils.dp(context, 10f)
        val params: ViewGroup.LayoutParams
        if (content is FrameLayout) {
            val frameParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
            frameParams.leftMargin = margin
            frameParams.rightMargin = margin
            frameParams.bottomMargin = margin
            params = frameParams
        } else {
            params = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        try {
            content.addView(bar, params)
            actionBar = bar
            ScreenshotSelectionManager.get().ignore(bar)
            animateIn(bar, ThemeUtils.dp(context, 16f), 1f)
            module.logd(Log.INFO, TAG, "截图工具条已显示")
        } catch (throwable: Throwable) {
            module.logd(Log.DEBUG, TAG, "截图工具条添加失败: $throwable")
            return
        }
        updateBarState()
    }

    private fun updateBarState() {
        if (countView != null) {
            countView!!.text = "已选 " + ScreenshotSelectionManager.get().count()
        }
        val chip = postChip ?: return
        val activity = barHost.get() ?: return
        if (activity.isFinishing) {
            return
        }
        val postBody = ScreenshotSelectionManager.get().findPostBody(activity)
        if (postBody == null) {
            chip.visibility = View.GONE
            return
        }
        chip.visibility = View.VISIBLE
        applyChipBackground(chip, ScreenshotSelectionManager.get().isSelected(postBody), activity)
    }

    private fun removeActionBar() {
        val bar = actionBar
        actionBar = null
        countView = null
        postChip = null
        if (bar != null) {
            ScreenshotSelectionManager.get().unignore(bar)
        }
        animateOut(bar)
    }

    private fun detachActionBar() {
        val bar = actionBar
        actionBar = null
        countView = null
        postChip = null
        if (bar != null) {
            ScreenshotSelectionManager.get().unignore(bar)
            detach(bar)
        }
    }

    private fun animateIn(view: View?, offsetPx: Int, endAlpha: Float) {
        if (view == null) {
            return
        }
        view.alpha = 0f
        view.translationY = offsetPx.toFloat()
        view.animate().alpha(endAlpha).translationY(0f).setDuration(UI_ANIM_MS).start()
    }

    private fun animateOut(view: View?) {
        if (view == null) {
            return
        }
        if (view.parent !is ViewGroup) {
            return
        }
        view.animate().alpha(0f)
            .translationY(ThemeUtils.dp(view.context, 8f).toFloat())
            .setDuration(UI_ANIM_MS)
            .withEndAction { detach(view) }
            .start()
        mainHandler.postDelayed({ detach(view) }, UI_ANIM_MS + 120L)
    }

    private fun detach(view: View?) {
        if (view == null) {
            return
        }
        view.animate().cancel()
        if (view.parent is ViewGroup) {
            (view.parent as ViewGroup).removeView(view)
        }
    }

    private fun newChip(context: Context, label: String, textColor: Int): TextView {
        val chip = TextView(context)
        chip.text = label
        chip.textSize = 13f
        chip.setTextColor(textColor)
        chip.gravity = Gravity.CENTER
        chip.isClickable = true
        chip.setPadding(
            ThemeUtils.dp(context, 12f), ThemeUtils.dp(context, 6f),
            ThemeUtils.dp(context, 12f), ThemeUtils.dp(context, 6f)
        )
        applyChipBackground(chip, false, context)
        return chip
    }

    private fun applyChipBackground(chip: TextView, selected: Boolean, context: Context) {
        val background = GradientDrawable()
        background.shape = GradientDrawable.RECTANGLE
        background.cornerRadius = ThemeUtils.dp(context, 10f).toFloat()
        background.setColor(if (selected) ACCENT else 0x00000000)
        background.setStroke(ThemeUtils.dp(context, 1f), if (selected) ACCENT else 0x22FFFFFF)
        chip.background = background
    }

    private fun requestCapture(share: Boolean) {
        val activity = barHost.get() ?: return
        if (capturing || activity.isFinishing || activity.isDestroyed) return
        val manager = ScreenshotSelectionManager.get()
        val wanted = manager.count()
        if (wanted == 0) return toast(activity, "请先选择要截图的贴文或留言")
        val requestAt = SystemClock.uptimeMillis()
        val decor = resolveDecor(activity) { manager.selectedCommentDecor() }
        if (capturing) return
        val token = startCaptureRun(activity, share, SOURCE_SELECTION, decor, requestAt)
        capturePhase = PHASE_READING
        showProgress(token, activity)
        manager.takeCaptureEntriesAsync { entries ->
            onEntriesReady(token, activity, entries, wanted)
        }
    }

    private fun startCaptureRun(
        activity: Activity, share: Boolean, source: Int, decor: ScreenshotDecor?, requestAt: Long
    ): Int {
        val token = ++captureSeq
        capturing = true
        captureCancelled = false
        capturePhase = PHASE_READING
        captureActivity = WeakReference(activity)
        captureContext = activity.applicationContext
        captureShare = share
        captureSource = source
        captureDecor = decor
        captureBackground = ScreenshotRenderer.backgroundColor(activity)
        captureRequestAt = requestAt
        captureSessionAt = 0L
        captureEncodeAt = 0L
        session = null
        synchronized(progressLock) {
            progressPostPending = false
            progressLastPostAt = 0L
            pendingStage = "正在准备截图"
            pendingDone = 0
            pendingTotal = 0
        }
        stopEntryProbe("capture-start")
        removeEntryButton()
        PostImageSaveButtonHook.suspendForCapture()
        ArchiveSaveHook.suspendForCapture()
        return token
    }

    private fun showProgress(token: Int, activity: Activity) {
        val created = CaptureProgress(module, activity) { onProgressCancel(token) }
        progress = created
        try {
            created.show()
        } catch (throwable: Throwable) {
            module.logd(Log.WARN, TAG, "截图进度窗口显示失败: $throwable")
        }
    }

    private fun onProgressCancel(token: Int) {
        if (token != captureSeq || !capturing) return
        module.logd(Log.INFO, TAG, "用户点击取消长截图 phase=$capturePhase")
        cancelCapture()
    }

    private fun dismissProgress() {
        val current = progress
        progress = null
        synchronized(progressLock) { progressPostPending = false }
        if (current != null) {
            try {
                current.dismiss()
            } catch (throwable: Throwable) {
                module.logd(Log.DEBUG, TAG, "截图进度窗口关闭失败: $throwable")
            }
        }
    }

    private fun offerProgress(token: Int, stage: String, done: Int, total: Int) {
        if (token != captureSeq || !capturing) return
        val now = SystemClock.uptimeMillis()
        synchronized(progressLock) {
            pendingStage = stage
            pendingDone = done
            pendingTotal = total
            if (progressPostPending) return
            if (done < total && now - progressLastPostAt < PROGRESS_INTERVAL_MS) return
            progressPostPending = true
            progressLastPostAt = now
        }
        mainHandler.post { flushProgress(token) }
    }

    private fun flushProgress(token: Int) {
        val stage: String
        val done: Int
        val total: Int
        synchronized(progressLock) {
            progressPostPending = false
            stage = pendingStage
            done = pendingDone
            total = pendingTotal
        }
        if (token != captureSeq || !capturing) return
        progress?.update(stage, done, total)
    }

    private fun onEntriesReady(
        token: Int, activity: Activity, entries: List<Pair<View?, Bitmap?>>?, wanted: Int
    ) {
        if (token != captureSeq || !capturing) {
            entries?.forEach { it.second?.recycle() }
            return
        }
        val readElapsed = SystemClock.uptimeMillis() - captureRequestAt
        if (entries == null) {
            val cancelled = captureCancelled
            val failureHint = if (cancelled) null else
                (ScreenshotSelectionManager.get().lastCaptureError() ?: "截图未完成，已停止保存")
            module.logd(
                if (cancelled) Log.INFO else Log.WARN, TAG,
                "截图快照读取未完成 cancelled=$cancelled elapsed=${readElapsed}ms reason=$failureHint"
            )
            finishCapture(
                token, failureHint,
                if (cancelled) Log.INFO else Log.WARN,
                if (cancelled) null else "长截图失败：选区快照读取失败 elapsed=${readElapsed}ms"
            )
            return
        }
        ScreenshotSelectionManager.get().exit()
        if (entries.size != wanted) {
            entries.forEach { it.second?.recycle() }
            module.logd(Log.WARN, TAG, "截图快照数量不一致 wanted=$wanted got=${entries.size}")
            val mismatchHint = ScreenshotSelectionManager.get().lastCaptureError()
                ?: "选中内容已失效，请重新选择后截图"
            finishCapture(
                token, mismatchHint, Log.WARN, "长截图失败：选区内容已失效 wanted=$wanted got=${entries.size}"
            )
            return
        }
        module.logd(Log.INFO, TAG, "截图快照读取完成 count=${entries.size} elapsed=${readElapsed}ms")
        beginCapture(token, activity, entries)
    }

    private fun beginCapture(token: Int, activity: Activity, entries: List<Pair<View?, Bitmap?>>) {
        if (token != captureSeq || !capturing) {
            entries.forEach { it.second?.recycle() }
            return
        }
        capturePhase = PHASE_CAPTURE
        captureSessionAt = SystemClock.uptimeMillis()
        val splitPages = HeyboxPrefs.getBoolean(App.KEY_SCREENSHOT_SPLIT_PAGES, false)
        val stream = if (!captureShare && !splitPages) {
            StreamSave(captureDecor) { uri -> onStreamFinished(token, uri) }
        } else {
            null
        }
        val created = CaptureSession(
            activity,
            entries,
            progress = { stage, done, total -> offerProgress(token, stage, done, total) },
            stream = stream
        ) { parts ->
            onSessionFinished(token, parts)
        }
        session = created
        try {
            created.start()
        } catch (throwable: Throwable) {
            module.logd(Log.ERROR, TAG, "截图会话启动失败: $throwable", throwable)
            finishCapture(token, "截图未完成，已停止保存", Log.ERROR, "长截图失败：会话启动异常 $throwable")
        }
    }

    private fun onSessionFinished(token: Int, parts: List<List<Bitmap>>?) {
        if (token != captureSeq || !capturing) {
            parts?.forEach { group -> group.forEach { it.recycle() } }
            return
        }
        session = null
        val now = SystemClock.uptimeMillis()
        if (parts == null) {
            val cancelled = captureCancelled
            module.logd(
                if (cancelled) Log.INFO else Log.WARN, TAG,
                "截图绘制未完成 cancelled=$cancelled elapsed=${now - captureRequestAt}ms"
            )
            finishCapture(
                token, if (cancelled) null else "截图未完成，已停止保存",
                if (cancelled) Log.INFO else Log.WARN, null
            )
            return
        }
        if (captureCancelled) {
            parts.forEach { group -> group.forEach { it.recycle() } }
            finishCapture(token, null, Log.INFO, "长截图已取消")
            return
        }
        module.logd(
            Log.INFO, TAG,
            "截图绘制完成 耗时=${now - captureSessionAt}ms 单元=${parts.size} " +
                "分块=${parts.sumOf { it.size }} 累计=${now - captureRequestAt}ms"
        )
        saveAndShare(token, parts)
    }

    private fun onStreamFinished(token: Int, uri: Uri?) {
        if (token != captureSeq || !capturing) return
        if (uri == null) {
            val cancelled = captureCancelled
            if (!cancelled) {
                module.logd(
                    Log.ERROR, TAG,
                    "流式截图保存失败 elapsed=${SystemClock.uptimeMillis() - captureRequestAt}ms"
                )
            }
            finishCapture(
                token, if (cancelled) null else "截图未完成，已停止保存",
                if (cancelled) Log.INFO else Log.ERROR, null
            )
            return
        }
        val source = captureSource
        val suffix = if (source == SOURCE_COMMENT) "（单条长按截图 #50）" else ""
        val message = if (source == SOURCE_COMMENT) COMMENT_SAVED_TEXT else SAVED_TEXT
        finishCapture(token, message, Log.INFO, "流式截图直接保存完成: $uri$suffix")
    }

    private fun finishCapture(
        token: Int, toastMessage: String?, logLevel: Int = Log.INFO, logMessage: String? = null
    ) {
        if (token != captureSeq || !capturing) return
        val now = SystemClock.uptimeMillis()
        val phase = capturePhase
        val cancelled = captureCancelled
        val sessionAt = captureSessionAt
        val encodeAt = captureEncodeAt
        val readMs = if (sessionAt > 0) sessionAt - captureRequestAt else 0L
        val drawMs = if (sessionAt > 0) (if (encodeAt > 0) encodeAt else now) - sessionAt else 0L
        val saveMs = if (encodeAt > 0) now - encodeAt else 0L
        val context = captureContext
        val activity = captureActivity.get()
        dismissProgress()
        session = null
        capturing = false
        capturePhase = PHASE_IDLE
        captureCancelled = false
        captureActivity = WeakReference(null)
        captureContext = null
        captureDecor = null
        captureShare = false
        captureSource = SOURCE_SELECTION
        if (logMessage != null) module.logd(logLevel, TAG, logMessage)
        module.logd(
            Log.INFO, TAG,
            "长截图结束 phase=$phase cancelled=$cancelled elapsed=${now - captureRequestAt}ms " +
                "读取=${readMs}ms 绘制=${drawMs}ms 保存=${saveMs}ms"
        )
        try {
            PostImageSaveButtonHook.resumeAfterCapture()
            ArchiveSaveHook.resumeAfterCapture()
        } catch (throwable: Throwable) {
            module.logd(Log.DEBUG, TAG, "截图结束恢复宿主钩子失败: $throwable")
        }
        if (activity != null && !activity.isFinishing && !activity.isDestroyed) {
            try {
                refreshEntry(activity)
            } catch (throwable: Throwable) {
                module.logd(Log.DEBUG, TAG, "截图结束刷新入口失败: $throwable")
            }
        }
        if (toastMessage != null && context != null) toast(context, toastMessage)
    }

    private fun cancelCapture() {
        if (!capturing || captureCancelled) return
        captureCancelled = true
        val token = captureSeq
        val phase = capturePhase
        module.logd(
            Log.INFO, TAG,
            "截图被取消 phase=$phase elapsed=${SystemClock.uptimeMillis() - captureRequestAt}ms"
        )
        dismissProgress()
        if (phase == PHASE_READING) {
            val manager = ScreenshotSelectionManager.get()
            if (manager.isActive()) manager.exit()
            return
        }
        val current = session
        if (current != null) {
            try {
                current.cancel()
            } catch (throwable: Throwable) {
                module.logd(Log.WARN, TAG, "截图取消失败: $throwable")
                finishCapture(token, null)
            }
            return
        }
        if (phase == PHASE_ENCODING) return
        finishCapture(token, null)
    }

    private fun resolveDecor(activity: Activity, comment: () -> ScreenshotDecor?): ScreenshotDecor? {
        if (!HeyboxPrefs.getBoolean(App.KEY_SCREENSHOT_QRCODE, false)) {
            module.logd(Log.DEBUG, TAG, "截图二维码开关已关闭")
            return null
        }
        return try {
            val selected = comment()
            val decor = selected ?: ScreenshotDecorResolver.resolvePost(activity)
            if (decor != null) {
                module.logd(Log.INFO, TAG, if (selected == null) "截图二维码已解析 帖子" else "截图二维码已解析 指定内容")
            } else {
                module.logd(Log.WARN, TAG, "截图二维码缺少链接 页面=${activity.javaClass.simpleName}")
            }
            decor
        } catch (t: Throwable) {
            module.logd(Log.WARN, TAG, "截图二维码信息解析失败: " + t.javaClass.simpleName)
            null
        }
    }

    private fun saveAndShare(token: Int, parts: List<List<Bitmap>>) {
        val context = captureContext
        if (context == null) {
            parts.forEach { group -> group.forEach { it.recycle() } }
            finishCapture(token, "截图未完成，已停止保存", Log.WARN, "长截图失败：上下文已失效")
            return
        }
        val share = captureShare
        val source = captureSource
        val decor = captureDecor
        val background = captureBackground
        val splitPages = !share && HeyboxPrefs.getBoolean(App.KEY_SCREENSHOT_SPLIT_PAGES, false)
        val shareNoSave = HeyboxPrefs.getBoolean(App.KEY_SCREENSHOT_SHARE_NO_SAVE, true)
        capturePhase = PHASE_ENCODING
        captureEncodeAt = SystemClock.uptimeMillis()
        Thread(Runnable {
            var result: Uri? = null
            var savedUris: List<Uri> = emptyList()
            var pageCount = 0
            var fellBackToCache = false
            var failure: String? = null
            var stoppedEarly = false
            val cancelled = { captureCancelled || token != captureSeq }
            val report = { done: Int, total: Int ->
                offerProgress(token, if (splitPages) "正在保存分页" else "正在保存截图", done, total)
            }
            try {
                if (splitPages) {
                    val uris = ScreenshotPages.save(parts, context, decor, background, report, cancelled)
                    if (uris.isNotEmpty()) savedUris = uris
                    if (cancelled()) {
                        stoppedEarly = true
                    } else if (uris.isNotEmpty()) {
                        result = uris.first()
                        pageCount = uris.size
                    }
                } else {
                    fun export(cache: Boolean) = ScreenshotExporter.exportParts(
                        parts, context, decor, cache, background, report, cancelled
                    )
                    result = export(share && shareNoSave)
                    if (result == null && share && !shareNoSave && !cancelled()) {
                        fellBackToCache = true
                        result = export(true)
                    }
                    result?.let { savedUris = listOf(it) }
                    if (result == null && cancelled()) stoppedEarly = true
                }
            } catch (throwable: Throwable) {
                failure = throwable.toString()
            } finally {
                parts.forEach { group -> group.forEach { it.recycle() } }
            }
            val uri = result
            val error = failure
            val stopped = stoppedEarly || captureCancelled || token != captureSeq
            val pages = pageCount
            val fallback = fellBackToCache
            val saved = savedUris
            mainHandler.post {
                onExportFinished(token, context, uri, saved, error, stopped, pages, fallback)
            }
        }, if (share) "heybox-screenshot-share" else "heybox-screenshot-save").start()
    }

    private fun onExportFinished(
        token: Int, context: Context, uri: Uri?, savedUris: List<Uri>, error: String?,
        cancelled: Boolean,
        pageCount: Int, fellBackToCache: Boolean
    ) {
        if (token != captureSeq || !capturing || cancelled || captureCancelled) {
            if (savedUris.isNotEmpty()) cleanupSavedUris(context, savedUris)
            if (token == captureSeq && capturing) {
                finishCapture(
                    token, null, Log.INFO,
                    "长截图保存已取消，已后台清理新生成图片 ${savedUris.size} 个"
                )
            }
            return
        }
        val share = captureShare
        val source = captureSource
        val elapsed = SystemClock.uptimeMillis() - captureEncodeAt
        if (uri == null) {
            module.logd(
                Log.ERROR, TAG,
                (if (share) "准备分享截图失败: " else "保存截图失败: ") + error + " elapsed=${elapsed}ms"
            )
            finishCapture(token, if (share) "分享截图失败" else saveFailureText(source), Log.ERROR, null)
            return
        }
        if (share) {
            val shareNoSave = HeyboxPrefs.getBoolean(App.KEY_SCREENSHOT_SHARE_NO_SAVE, true)
            if (fellBackToCache) {
                module.logd(Log.WARN, TAG, "相册保存失败，已回退缓存临时文件并分享: $uri")
            } else if (shareNoSave) {
                module.logd(Log.INFO, TAG, "分享截图使用缓存临时文件: $uri")
            } else {
                module.logd(Log.INFO, TAG, "分享截图已保存到相册: $uri")
            }
            var shareError: Throwable? = null
            try {
                ScreenshotExporter.shareScreenshot(context, uri)
            } catch (throwable: Throwable) {
                shareError = throwable
                module.logd(Log.ERROR, TAG, "分享截图失败: $throwable", throwable)
            }
            finishCapture(
                token, if (shareError != null) "分享失败" else null,
                if (shareError != null) Log.ERROR else Log.INFO,
                "分享截图完成: $uri elapsed=${elapsed}ms"
            )
        } else {
            val suffix = if (source == SOURCE_COMMENT) "（单条长按截图 #50）" else ""
            val pageInfo = if (pageCount > 1) " 分页=${pageCount}页" else ""
            val pageToast = if (pageCount > 1) "，共${pageCount}张" else ""
            val savedText = (if (source == SOURCE_COMMENT) COMMENT_SAVED_TEXT else SAVED_TEXT) + pageToast
            finishCapture(
                token, savedText, Log.INFO,
                "截图保存完成: $uri$suffix$pageInfo elapsed=${elapsed}ms"
            )
        }
    }

    private fun cleanupSavedUris(context: Context, uris: List<Uri>) {
        if (uris.isEmpty()) return
        Thread(Runnable {
            var removed = 0
            for (uri in uris) {
                try {
                    val ok = if (uri.scheme == "file") {
                        uri.path?.let { File(it).delete() } ?: false
                    } else {
                        context.contentResolver.delete(uri, null, null) > 0
                    }
                    if (ok) removed++
                } catch (throwable: Throwable) {
                    module.logd(Log.WARN, TAG, "取消后清理新生成截图失败: $uri $throwable")
                }
            }
            module.logd(Log.INFO, TAG, "取消后清理新生成截图 $removed/${uris.size} 个")
        }, "heybox-screenshot-cleanup").start()
    }

    fun captureCommentDirectly(
        activity: Activity?,
        anyViewInComment: View?,
        source: Int,
        decor: ScreenshotDecor? = null
    ) {
        if (activity == null || anyViewInComment == null) {
            return
        }
        mainHandler.post {
            if (capturing || activity.isFinishing || activity.isDestroyed) return@post
            val unit = ScreenshotUnit.resolve(anyViewInComment)
            if (unit == null) {
                toast(
                    activity,
                    if (source == SOURCE_COMMENT) "没有识别到这条评论" else "没有识别到这条留言"
                )
                return@post
            }
            if (ScreenshotSelectionManager.get().isActive()) {
                ScreenshotSelectionManager.get().exit()
            }
            val resolved = resolveDecor(activity) { decor ?: ScreenshotDecorResolver.resolveCommentOnly(unit.view) }
            val now = SystemClock.uptimeMillis()
            val token = startCaptureRun(activity, false, source, resolved, now)
            showProgress(token, activity)
            beginCapture(token, activity, listOf(unit.view to null))
        }
    }

    fun captureCommentDirectly(activity: Activity?, anyViewInComment: View?) {
        captureCommentDirectly(activity, anyViewInComment, SOURCE_SELECTION)
    }

    private fun contentOf(activity: Activity): ViewGroup? {
        val content: View? = activity.findViewById(android.R.id.content)
        return content as? ViewGroup
    }


    private fun toast(context: Context, message: String) {
        try {
            CommentCopyHook.noteOwnToast(message)
        } catch (_: Throwable) {
        }
        showToast(context, message)
    }

    private fun verifyIdsOnce(activity: Activity) {
        if (idsLogged) {
            return
        }
        idsLogged = true
        try {
            var found = 0
            val missing = StringBuilder()
            for (name in ScreenshotIds.VERIFY) {
                if (ScreenshotIds.id(activity, name) != 0) {
                    found++
                } else {
                    missing.append(name).append(' ')
                }
            }
            module.logd(
                Log.INFO, TAG, "截图资源 id 校验: 命中 " + found + "/" + ScreenshotIds.VERIFY.size
                        + (if (missing.isNotEmpty()) " 缺失=$missing" else "")
            )
        } catch (throwable: Throwable) {
            module.logd(Log.DEBUG, TAG, "截图资源 id 校验异常: $throwable")
        }
    }

    private class CameraIconDrawable(color: Int, val density: Float) : Drawable() {

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        init {
            paint.color = color
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = max(1.4f, 1.5f * density)
            paint.strokeCap = Paint.Cap.ROUND
        }

        override fun draw(canvas: Canvas) {
            val bounds = bounds
            val width = bounds.width().toFloat()
            val height = bounds.height().toFloat()
            val left = bounds.left + width * 0.06f
            val right = bounds.right - width * 0.06f
            val top = bounds.top + height * 0.26f
            val bottom = bounds.bottom - height * 0.10f
            val radius = height * 0.18f
            canvas.drawRoundRect(RectF(left, top, right, bottom), radius, radius, paint)

            canvas.drawLine(left + width * 0.30f, top, left + width * 0.30f,
                bounds.top + height * 0.12f, paint)
            canvas.drawLine(right - width * 0.30f, top, right - width * 0.30f,
                bounds.top + height * 0.12f, paint)

            canvas.drawCircle(bounds.exactCenterX(), (top + bottom) / 2f, height * 0.20f, paint)
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
        }

        @Deprecated("Deprecated in Java")
        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

        override fun getIntrinsicWidth(): Int = max(1, (16 * density).toInt())

        override fun getIntrinsicHeight(): Int = max(1, (16 * density).toInt())
    }

    companion object {

        private const val TAG = "BetterHeybox"
        private const val PROGRESS_INTERVAL_MS = 80L

        private const val UI_ANIM_MS = 140L
        private const val ACCENT = 0xFF3B82F6.toInt()
        private const val SAVED_TEXT = "已保存到相册 Pictures/Heybox"
        private const val COMMENT_SAVED_TEXT = "单条评论截图已保存到相册 Pictures/Heybox"

        const val SOURCE_SELECTION = 0
        const val SOURCE_COMMENT = 1

        private const val PHASE_IDLE = 0
        private const val PHASE_READING = 1
        private const val PHASE_CAPTURE = 2
        private const val PHASE_ENCODING = 3

        @Volatile
        private var instance: ScreenshotCaptureHook? = null

        @JvmStatic
        fun getInstance(): ScreenshotCaptureHook? = instance

        private fun isMostlyOnScreen(view: View?): Boolean {
            if (view == null || view.width <= 0 || view.height <= 0) {
                return false
            }
            val visible = Rect()
            if (!view.getGlobalVisibleRect(visible)) {
                return false
            }
            val area = view.width.toLong() * view.height.toLong()
            return visible.width().toLong() * visible.height().toLong() * 2 >= area
        }

        private fun saveFailureText(source: Int): String =
            if (source == SOURCE_COMMENT) "单条评论截图保存失败" else "保存截图失败"
    }
}
