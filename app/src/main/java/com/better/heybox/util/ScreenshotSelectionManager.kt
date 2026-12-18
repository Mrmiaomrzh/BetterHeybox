package com.better.heybox.util

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.util.Log
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewParent
import android.view.Window
import android.widget.TextView
import com.better.heybox.App
import com.better.heybox.HeyboxPrefs
import com.better.heybox.MainModule
import android.os.Handler
import android.os.Looper
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.lang.reflect.Method
import java.util.ArrayDeque
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max

class ScreenshotSelectionManager private constructor() {

    private val selected = LinkedHashMap<String, Selection>()
    private val originalForegrounds = WeakHashMap<View, Drawable?>()
    private val activeBindings = WeakHashMap<View, String>()
    private val snapshots = SnapshotStore()
    private var selectionSequence = 0L
    private var lastBindingSweep = 0L
    private val mainHandler = Handler(Looper.getMainLooper())
    private var selectionEpoch = 0L
    private var pendingCapture: PendingCapture? = null

    private val ignored: MutableSet<View> =
        java.util.Collections.newSetFromMap(WeakHashMap<View, Boolean>())

    private var activityRef: WeakReference<Activity?> = WeakReference(null)
    private var postBodyRef: WeakReference<View?> = WeakReference(null)
    private val listeners: MutableList<Listener> =
        java.util.concurrent.CopyOnWriteArrayList()
    private var active = false
    private var lastInvalidCount = 0
    private var lastCaptureFailure: String? = null
    private var downRawX = 0f
    private var downRawY = 0f
    private var moved = false

    fun addListener(listener: Listener?) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener)
        }
    }

    fun removeListener(listener: Listener?) {
        if (listener != null) {
            listeners.remove(listener)
        }
    }

    fun isActive(): Boolean = active

    fun count(): Int = selected.size

    fun isSelected(unitView: View): Boolean {
        val unit = ScreenshotUnit.resolve(unitView)
        if (unit != null) {
            val identity = identify(unit.view, unit.comment, unit.idName)
            val selection = selected[identity.key]
            if (selection != null && selection.view === unit.view && stillValid(selection)) {
                return true
            }
        }
        for (selection in selected.values) {
            if (selection.view === unitView && stillValid(selection)) {
                return true
            }
        }
        val body = selected[postBodyKey()]
        return body != null && body.view === unitView
    }

    fun ignore(view: View?) {
        if (view != null) {
            ignored.add(view)
        }
    }

    fun unignore(view: View?) {
        if (view != null) {
            ignored.remove(view)
        }
    }

    fun enter(activity: Activity?): Boolean {
        if (activity == null || activity.isFinishing) {
            return false
        }
        refreshDebug()
        if (active) {
            exit()
        }
        activityRef = WeakReference(activity)
        postBodyRef = WeakReference(null)
        active = true
        clearSelectionInternal()

        val body = findPostBody(activity)
        if (body != null) {
            postBodyRef = WeakReference(body)
            applySelection(ScreenshotUnit.postBody(body), true)
        }
        notifyMode(true)
        notifyCount()
        return true
    }

    fun exit() {
        if (!active && selected.isEmpty() && originalForegrounds.isEmpty()
            && activeBindings.isEmpty() && snapshots.isEmpty() && pendingCapture == null
        ) {
            return
        }
        active = false
        for (view in ArrayList(originalForegrounds.keys)) {
            restoreForeground(view)
        }
        activeBindings.clear()
        clearSelectionInternal()
        activityRef = WeakReference(null)
        postBodyRef = WeakReference(null)
        notifyMode(false)
        notifyCount()
    }

    fun toggle(anyViewInsideUnit: View?) {
        val unit = ScreenshotUnit.resolve(anyViewInsideUnit)
        if (unit == null) {
            val body = postBodyOf()
            if (body != null && anyViewInsideUnit != null && isDescendant(anyViewInsideUnit, body)) {
                togglePostBody(body)
            }
            return
        }
        val key = identify(unit.view, unit.comment, unit.idName).key
        applySelection(unit, !selected.containsKey(key))
    }

    fun togglePostBody(body: View?) {
        if (body != null) {
            val unit = ScreenshotUnit.postBody(body) ?: return
            val key = identify(unit.view, unit.comment, unit.idName).key
            applySelection(unit, !selected.containsKey(key))
        }
    }

    fun toggleUnit(unit: ScreenshotUnit?) {
        if (unit != null) {
            val key = identify(unit.view, unit.comment, unit.idName).key
            val want = !selected.containsKey(key)
            if (DEBUG) {
                Log.i(TAG, "截图触控 切换 ${unit.idName} -> $want")
            }
            applySelection(unit, want)
        }
    }

    fun setSelected(unit: ScreenshotUnit?, wantSelected: Boolean) {
        if (unit != null) {
            applySelection(unit, wantSelected)
        }
    }

    fun onActivityTouch(activity: Activity?, event: MotionEvent?): Boolean {
        if (!active || activity == null || event == null) {
            return false
        }
        val current = activityRef.get()
        if (current != null && current !== activity) {
            return false
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = event.rawX
                downRawY = event.rawY
                moved = false
                try {
                    reclaimRecycledHighlights()
                } catch (ignored: Throwable) {
                }
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!moved) {
                    val slop = touchSlop(activity)
                    if (abs(event.rawX - downRawX) > slop
                        || abs(event.rawY - downRawY) > slop
                    ) {
                        moved = true
                    }
                }
                if (moved && event.eventTime - lastBindingSweep >= BINDING_SWEEP_MS) {
                    lastBindingSweep = event.eventTime
                    try {
                        reclaimRecycledHighlights()
                    } catch (ignored: Throwable) {
                    }
                }
                return false
            }
            MotionEvent.ACTION_UP -> {
                val tap = !moved
                moved = false
                try {
                    reconcileVisibleBindings(activity)
                } catch (ignored: Throwable) {
                }
                if (!tap) {
                    return false
                }
                if (isOverlayOnTop(activity, downRawX, downRawY)) {
                    if (DEBUG) {
                        Log.i(TAG, "截图触控 轻点 浮层 -> null")
                    }
                    return false
                }
                val hit = deepestPoint(activity, downRawX, downRawY)
                var unit = pickUnit(activity, downRawX, downRawY)
                if (unit == null) {
                    val body = postBodyOf()
                    if (body != null && containsPoint(body, downRawX, downRawY)) {
                        unit = ScreenshotUnit.postBody(body)
                    }
                }
                if (DEBUG) {
                    Log.i(
                        TAG, "截图触控 轻点 " + describe(hit) + " -> "
                                + (if (unit == null) "null" else unit.idName + " comment=" + unit.comment)
                    )
                }
                if (unit == null) {
                    return false
                }
                toggleUnit(unit)
                cancelHostGesture(activity, event)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                moved = false
                return false
            }
            else -> return false
        }
    }

    fun selectAll() {
        val activity = activityRef.get() ?: return
        val screenHeight = activity.resources.displayMetrics.heightPixels
        val location = IntArray(2)
        val decor = activity.window.decorView
        val windowBounds = Rect().also { decor.getWindowVisibleDisplayFrame(it) }
        val rootOrigin = IntArray(2).also { decor.rootView.getLocationOnScreen(it) }
        val visible = Rect()
        val units = visibleUnits(activity)
        val candidates = units.filter { unit ->
            try {
                val view = unit.view
                view.getLocationOnScreen(location)
                if (!unit.comment) {
                    location[1] <= screenHeight && location[1] + view.height >= 0
                } else {
                    val accepted = view.isAttachedToWindow && view.isShown &&
                        view.windowVisibility == View.VISIBLE && hasVisibleAncestors(view) &&
                        view.getGlobalVisibleRect(visible) && !visible.isEmpty &&
                        visible.apply { offset(rootOrigin[0], rootOrigin[1]) }.intersect(windowBounds)
                    if (unit.idName == ScreenshotIds.COMMENT_BLOCK) {
                        logCommentCandidate(view, location, accepted)
                    }
                    accepted
                }
            } catch (ignored: Throwable) {
                false
            }
        }
        val roots = candidates.filter { it.comment }.map { it.view }
        val nested = coveredComments(roots, units.filter { it.comment }.map { it.view }) {
            it.parent as? View
        }
        for (unit in units) {
            if (unit.comment && unit.view in nested && selected.isNotEmpty()) {
                applySelection(unit, false)
            }
        }
        for (unit in candidates) {
            if (!unit.comment || unit.view !in nested) applySelection(unit, true)
        }
    }

    private fun hasVisibleAncestors(view: View): Boolean {
        var node: View? = view
        while (node != null) {
            if (node.visibility != View.VISIBLE || node.alpha <= 0f) return false
            node = node.parent as? View
        }
        return true
    }

    private fun logCommentCandidate(view: View, location: IntArray, accepted: Boolean) {
        var recycler = view.parent as? View
        while (recycler != null && !isRecyclerLike(recycler)) {
            recycler = recycler.parent as? View
        }
        val id = recycler?.let { Integer.toHexString(System.identityHashCode(it)) } ?: "-"
        ScreenshotLog.i("截图全选 父评论 x=${location[0]} y=${location[1]} w=${view.width} h=${view.height} " +
            "采纳=$accepted rv=$id pos=${adapterPositionOf(view)}")
    }

    fun clearSelection() {
        clearSelectionInternal()
        notifyCount()
    }

    fun orderedValidSelections(): List<Selection> {
        val valid = ArrayList<Selection>()
        val activity = activityRef.get()
        var recovered = 0
        var dropped = 0
        for (selection in ArrayList(selected.values)) {
            if (stillValid(selection)) {
                valid.add(selection)
                continue
            }
            val replacement = recoverSelection(activity, selection)
            if (replacement != null) {
                valid.add(replacement)
                recovered++
            } else {
                dropped++
            }
        }
        lastInvalidCount = dropped
        if (DEBUG && (recovered > 0 || dropped > 0)) {
            ScreenshotLog.i("截图诊断 选区校验 恢复=$recovered 丢弃=$dropped"
                        + " 有效=${valid.size} 已选=${selected.size}"
            )
        }
        valid.sortWith(selectionComparator())
        return valid
    }

    fun lastInvalidCount(): Int = lastInvalidCount

    fun lastCaptureError(): String? = lastCaptureFailure

    fun selectedCommentDecor(): ScreenshotDecor? {
        if (selected.values.any { !it.comment }) return null
        val first = selected.values.minWithOrNull(selectionComparator()) ?: return null
        if (snapshots.containsKey(first.key)) return snapshots.commentDecor(first.key)
        val view = if (stillValid(first)) first.view else {
            val activity = activityRef.get() ?: return null
            findMatchingUnit(activity, first)?.view ?: return null
        }
        return resolveCommentDecor(view)
    }

    private fun resolveCommentDecor(view: View): ScreenshotDecor? = try {
        ScreenshotDecorResolver.resolveCommentOnly(view)
    } catch (ignored: Throwable) {
        null
    }

    fun takeCaptureEntries(): List<Pair<View?, Bitmap?>> {
        val activity = activityRef.get()
        val ordered = sortedSelections()
        val entries = ArrayList<Pair<View?, Bitmap?>>(ordered.size)
        val usedViews = ArrayList<View>(ordered.size)
        for (selection in ordered) {
            val cached = if (selection.comment) snapshots.takeMemory(selection.key) else null
            if (cached != null && !cached.isRecycled) {
                if (selection.comment) {
                    entries.add(null to cached)
                    continue
                }
                try {
                    cached.recycle()
                } catch (ignored: Throwable) {
                }
            }
            var live: View? = if (stillValid(selection)) selection.view else null
            if (live == null && activity != null) {
                val found = findMatchingUnit(activity, selection)
                if (found != null) {
                    selection.view = found.view
                    live = found.view
                }
            }
            val liveView = live
            if (liveView == null) {
                if (DEBUG) {
                    ScreenshotLog.i("截图诊断 选区快照缺失且当前不可见 "
                                + "comment=${selection.comment} order=${selection.order}"
                    )
                }
                continue
            }
            if (usedViews.any { it === liveView }) {
                continue
            }
            val boundKey = activeBindings[liveView]
            if (boundKey != null && boundKey != selection.key) {
                restoreForeground(liveView)
            }
            usedViews.add(liveView)
            entries.add(liveView to null)
        }
        return entries
    }

    fun takeCaptureEntriesAsync(done: (List<Pair<View?, Bitmap?>>?) -> Unit) {
        if (Looper.myLooper() !== Looper.getMainLooper()) {
            mainHandler.post { takeCaptureEntriesAsync(done) }
            return
        }
        if (pendingCapture != null) {
            lastCaptureFailure = "正在准备截图，请稍候"
            mainHandler.post { done(null) }
            return
        }
        if (!active) {
            lastCaptureFailure = "当前没有可截图的内容"
            mainHandler.post { done(null) }
            return
        }
        val activity = activityRef.get()
        if (activity == null || activity.isFinishing || activity.isDestroyed || selected.isEmpty()) {
            lastCaptureFailure = "当前没有可截图的内容"
            mainHandler.post { done(null) }
            return
        }
        val ordered = sortedSelections()
        val cachedKeys = ArrayList<String>()
        for (selection in ordered) {
            if (selection.comment && snapshots.containsKey(selection.key)) {
                cachedKeys.add(selection.key)
            }
        }
        val request = PendingCapture(
            selectionEpoch, WeakReference(activity), ordered, cachedKeys, done
        )
        pendingCapture = request
        lastInvalidCount = 0
        lastCaptureFailure = null
        if (cachedKeys.isEmpty()) {
            mainHandler.post { finishPreparedRequest(request, null, SnapshotStore.PrepareStatus.READY) }
            return
        }
        val reserveBytes = if (ordered.any { !it.comment }) {
            snapshots.captureDecodeBudgetBytes() / 3L
        } else 0L
        snapshots.prepareAsync(cachedKeys, reserveBytes) { prepared, status ->
            mainHandler.post { finishPreparedRequest(request, prepared, status) }
        }
    }

    private fun finishPreparedRequest(
        request: PendingCapture,
        prepared: SnapshotStore.PreparedCapture?,
        status: SnapshotStore.PrepareStatus
    ) {
        if (pendingCapture !== request || request.finished) {
            prepared?.cancel()
            return
        }
        val activity = activityRef.get()
        if (!active || request.epoch != selectionEpoch || activity == null
            || request.activity.get() !== activity || activity.isFinishing || activity.isDestroyed
        ) {
            pendingCapture = null
            request.cancelled = true
            snapshots.cancelPendingCaptures()
            prepared?.cancel()
            lastInvalidCount = 0
            lastCaptureFailure = null
            finishRequest(request, null)
            return
        }
        if (request.cachedKeys.isNotEmpty() && prepared == null) {
            pendingCapture = null
            lastInvalidCount = 0
            lastCaptureFailure = if (status == SnapshotStore.PrepareStatus.BUDGET_EXCEEDED) {
                "待解码的评论快照过多，请减少选中的评论数量后重试"
            } else {
                "评论快照读取失败，请重试或减少选中的评论数量"
            }
            finishRequest(request, null)
            return
        }
        val cached = HashSet<String>(request.cachedKeys.size)
        cached.addAll(request.cachedKeys)
        val liveViews = ArrayList<View?>(request.ordered.size)
        val invalid = ArrayList<Selection>()
        for (selection in request.ordered) {
            if (cached.contains(selection.key)) {
                liveViews.add(null)
                continue
            }
            var live: View? = if (stillValid(selection)) selection.view else null
            if (live == null) {
                val found = findMatchingUnit(activity, selection)
                if (found != null) {
                    if (selection.view !== found.view) {
                        bindSelectionView(selection, found.view)
                    }
                    live = found.view
                }
            }
            if (live == null) invalid.add(selection)
            liveViews.add(live)
        }
        if (invalid.isNotEmpty()) {
            prepared?.cancel()
            pendingCapture = null
            var removed = 0
            for (selection in invalid) {
                if (selected[selection.key] !== selection) continue
                selected.remove(selection.key)
                val view = selection.view
                if (activeBindings[view] == selection.key) restoreForeground(view)
                recycleQuietly(snapshots.remove(selection.key))
                removed++
            }
            selectionEpoch++
            lastInvalidCount = removed
            lastCaptureFailure = "部分选中内容已失效，已移除失效项，请重新选择后截图"
            notifyCount()
            finishRequest(request, null)
            return
        }
        val bitmaps: List<Bitmap>? = if (request.cachedKeys.isEmpty()) {
            emptyList()
        } else {
            prepared?.take()
        }
        if (bitmaps == null || bitmaps.size != request.cachedKeys.size) {
            prepared?.cancel()
            bitmaps?.forEach { recycleQuietly(it) }
            pendingCapture = null
            lastInvalidCount = 0
            lastCaptureFailure = "评论快照读取失败，请重试或减少选中的评论数量"
            finishRequest(request, null)
            return
        }
        val byKey = HashMap<String, Bitmap>(bitmaps.size)
        for (i in request.cachedKeys.indices) {
            byKey[request.cachedKeys[i]] = bitmaps[i]
        }
        val entries = ArrayList<Pair<View?, Bitmap?>>(request.ordered.size)
        for (i in request.ordered.indices) {
            val bitmap = byKey[request.ordered[i].key]
            if (bitmap != null) entries.add(null to bitmap)
            else entries.add(liveViews[i] to null)
        }
        pendingCapture = null
        lastInvalidCount = 0
        lastCaptureFailure = null
        finishRequest(request, entries)
    }

    private fun finishRequest(
        request: PendingCapture,
        entries: List<Pair<View?, Bitmap?>>?
    ) {
        if (request.finished) {
            entries?.forEach { recycleQuietly(it.second) }
            return
        }
        request.finished = true
        request.callback(entries)
    }

    private fun invalidatePendingCapture() {
        selectionEpoch++
        val request = pendingCapture ?: return
        pendingCapture = null
        request.cancelled = true
        snapshots.cancelPendingCaptures()
        if (!request.finished) {
            request.finished = true
            mainHandler.post { request.callback(null) }
        }
    }

    private fun stillValid(selection: Selection): Boolean {
        val view = selection.view
        if (!view.isAttachedToWindow || view.width <= 0
            || view.parent == null
        ) {
            return false
        }
        if (selection.key.isNotEmpty()) {
            val currentIdentity = identify(view, selection.comment, selection.idName)
            if (currentIdentity.key == selection.key) {
                return true
            }
            if (DEBUG) {
                ScreenshotLog.i("截图诊断 选区标识已变 " + describe(view))
            }
            return false
        }
        val position = adapterPositionOf(view)
        if (position >= 0 && selection.adapterPosition >= 0) {
            if (position != selection.adapterPosition) {
                if (DEBUG) {
                    ScreenshotLog.i("截图诊断 选区位置已变 " + describe(view)
                                + " 选中=${selection.adapterPosition} 当前=$position"
                    )
                }
                return false
            }
            return true
        }
        val nowSignature = signature(view)
        val same = selection.signature.isEmpty() || selection.signature == nowSignature
        if (!same && DEBUG) {
            ScreenshotLog.i("截图诊断 选区签名已变 " + describe(view)
                        + " old=${selection.signature} now=$nowSignature"
            )
        }
        return same
    }

    private fun recoverSelection(activity: Activity?, stale: Selection?): Selection? {
        if (activity == null || stale == null) {
            return null
        }
        val found = findMatchingUnit(activity, stale) ?: return null
        val previous = stale.view
        if (previous !== found.view) {
            if (activeBindings[previous] == stale.key) {
                restoreForeground(previous)
            }
            stale.view = found.view
        }
        if (active) {
            bindSelectionView(stale, found.view)
        }
        return stale
    }

    private fun findMatchingUnit(activity: Activity, selection: Selection): ScreenshotUnit? {
        val units = visibleUnits(activity)
        for (unit in units) {
            if (unit.comment != selection.comment) {
                continue
            }
            val identity = identify(unit.view, unit.comment, unit.idName)
            if (selection.key.isNotEmpty()) {
                if (identity.key == selection.key) {
                    return unit
                }
                continue
            }
            if (selection.adapterPosition >= 0
                && identity.adapterPosition == selection.adapterPosition
            ) {
                return unit
            }
            if (selection.signature.isNotEmpty()
                && selection.signature == identity.signature
            ) {
                return unit
            }
        }
        return null
    }

    private fun sortedSelections(): List<Selection> {
        val ordered = ArrayList(selected.values)
        ordered.sortWith(selectionComparator())
        return ordered
    }

    private fun selectionComparator(): Comparator<Selection> {
        return Comparator { left, right ->
            val byOrder = left.order.compareTo(right.order)
            if (byOrder != 0) byOrder else left.sequence.compareTo(right.sequence)
        }
    }

    fun visibleUnits(activity: Activity?): List<ScreenshotUnit> {
        val units = ArrayList<ScreenshotUnit>()
        if (activity == null || activity.window == null) {
            return units
        }
        val seen = ArrayList<View>()
        try {
            collectUnits(activity.window.decorView, units, seen, 0, intArrayOf(0))
        } catch (throwable: Throwable) {
            Log.i(TAG, "截图触控 收集单元失败: $throwable")
        }
        val body = findPostBody(activity)
        if (body != null && !seen.contains(body)) {
            units.add(0, ScreenshotUnit.postBody(body)!!)
        }
        val location = IntArray(2)
        units.sortBy { screenTop(it.view, location) }
        return units
    }

    fun findPostBody(activity: Activity?): View? {
        if (activity == null) {
            return null
        }
        return try {
            val window = activity.window ?: return null
            val decor = window.decorView
            val bodyId = ScreenshotIds.id(activity, ScreenshotIds.POST_BODY)
            val byId = if (bodyId == 0) null else ScreenshotIds.findDescendantById(decor, bodyId)
            if (byId != null) {
                return byId
            }
            val derived = derivePostBody(activity, decor)
            if (derived != null) {
                return derived
            }
            if (isRealPostActivity(activity)) findArticleWebView(decor) else null
        } catch (ignored: Throwable) {
            null
        }
    }

    private fun isRealPostActivity(activity: Activity): Boolean {
        val name = activity.javaClass.name
        if (name == "com.max.xiaoheihe.module.webview.NativeWebActionActivity") return false
        if (!name.startsWith("com.max.xiaoheihe.")) return false
        if (name.endsWith(".WebNewsPostPageActivityV2")) return true
        return POST_PAGE_MARKERS.any { name.contains(it) }
    }

    private fun findArticleWebView(decor: View): View? {
        val minHeight = (decor.resources.displayMetrics.heightPixels * 0.5f).toInt()
        val queue = ArrayDeque<View>()
        queue.add(decor)
        var visited = 0
        while (queue.isNotEmpty() && visited++ < 3000) {
            val current = queue.poll() ?: break
            if (isWebView(current) && current.isShown
                && current.width > 200 && current.height >= minHeight
            ) {
                return current
            }
            if (current is ViewGroup) {
                val group = current
                for (i in 0 until group.childCount) {
                    queue.add(group.getChildAt(i))
                }
            }
        }
        return null
    }

    fun logBodySearch(activity: Activity?) {
        if (!DEBUG || activity == null) {
            return
        }
        try {
            val window = activity.window
            val decor = window?.decorView ?: return
            val bodyId = ScreenshotIds.id(activity, ScreenshotIds.POST_BODY)
            val titleId = ScreenshotIds.id(activity, ScreenshotIds.POST_TITLE)
            val byId = if (bodyId == 0) null else ScreenshotIds.findDescendantById(decor, bodyId)
            val text = findPostText(activity, decor)
            val title = if (titleId == 0) null else ScreenshotIds.findDescendantById(decor, titleId)
            ScreenshotLog.i("截图诊断 post_content_container($bodyId)=" + describe(byId)
                        + " post_text=" + describe(text)
                        + " tv_title($titleId)=" + describe(title)
            )
            if (text != null) {
                ScreenshotLog.i("截图诊断 tv_content 祖先=" + ancestorChain(text))
            }
            if (title != null) {
                ScreenshotLog.i("截图诊断 tv_title 祖先=" + ancestorChain(title))
            }
            ScreenshotLog.i("截图诊断 滚动容器=" + scrollerList(decor))
            ScreenshotLog.i("截图诊断 分页子块=" + childList(decor))
            ScreenshotLog.i("截图诊断 网页视图=" + webViewList(decor))
        } catch (throwable: Throwable) {
            ScreenshotLog.i("截图诊断失败: $throwable")
        }
    }

    private fun webViewList(root: View): String {
        val builder = StringBuilder()
        val queue = ArrayDeque<View>()
        queue.add(root)
        var visited = 0
        var found = 0
        while (queue.isNotEmpty() && visited++ < 3000 && found < 4) {
            val current = queue.poll() ?: break
            if (isWebView(current)) {
                found++
                val parent: ViewParent? = current.parent
                val parentHeight = if (parent is View) parent.height else -1
                builder.append(describe(current))
                    .append(" shown=").append(current.isShown)
                    .append(" w=").append(current.width)
                    .append(" h=").append(current.height)
                    .append(" 父h=").append(parentHeight)
                    .append(" | ")
            }
            if (current is ViewGroup) {
                val group = current
                for (i in 0 until group.childCount) {
                    queue.add(group.getChildAt(i))
                }
            }
        }
        return if (builder.isEmpty()) "无" else builder.toString()
    }

    private fun childList(root: View): String {
        val builder = StringBuilder()
        val queue = ArrayDeque<View>()
        queue.add(root)
        var visited = 0
        var sections = 0
        while (queue.isNotEmpty() && visited++ < 3000 && sections < 4) {
            val current = queue.poll() ?: break
            if (current is ViewGroup && isScrollerLike(current)
                && current.childCount > 0
                && current.height > 400
            ) {
                sections++
                builder.append('[').append(describe(current)).append("] ")
                val group = current
                var i = 0
                while (i < group.childCount && i < 14) {
                    val child = group.getChildAt(i)
                    builder.append(describe(child)).append("(h=").append(child.height)
                        .append(",kids=")
                        .append(if (child is ViewGroup) child.childCount else 0)
                        .append(") ")
                    i++
                }
                builder.append(" | ")
            }
            if (current is ViewGroup) {
                val group = current
                for (i in 0 until group.childCount) {
                    queue.add(group.getChildAt(i))
                }
            }
        }
        return builder.toString()
    }

    private fun ancestorChain(view: View): String {
        val builder = StringBuilder()
        var current: View? = view
        var i = 0
        while (i < 14 && current != null) {
            if (i > 0) {
                builder.append(" < ")
            }
            builder.append(describe(current))
            val parent: ViewParent? = current.parent
            current = parent as? View
            i++
        }
        return builder.toString()
    }

    private fun scrollerList(root: View): String {
        val builder = StringBuilder()
        val queue = ArrayDeque<View>()
        queue.add(root)
        var visited = 0
        var count = 0
        while (queue.isNotEmpty() && visited++ < 3000 && count < 12) {
            val current = queue.poll() ?: break
            if (isScrollerLike(current)) {
                var adapter = "?"
                try {
                    val value = current.javaClass.getMethod("getAdapter").invoke(current)
                    adapter = value?.javaClass?.simpleName ?: "null"
                } catch (ignored: Throwable) {
                    adapter = "-"
                }
                builder.append(describe(current)).append("[adapter=").append(adapter)
                    .append(" children=")
                    .append(if (current is ViewGroup) current.childCount else -1)
                    .append(" h=").append(current.height).append("] ")
                count++
            }
            if (current is ViewGroup) {
                val group = current
                for (i in 0 until group.childCount) {
                    queue.add(group.getChildAt(i))
                }
            }
        }
        return builder.toString()
    }

    private fun postBodyOf(): View? {
        var body = postBodyRef.get()
        if (body == null) {
            val activity = activityRef.get()
            if (activity != null) {
                body = findPostBody(activity)
                if (body != null) {
                    postBodyRef = WeakReference(body)
                }
            }
        }
        return body
    }

    private fun findPostText(activity: Activity, decor: View): View? {
        for (name in ScreenshotIds.POST_TEXT_CANDIDATES) {
            val id = ScreenshotIds.id(activity, name)
            if (id != 0) {
                val found = ScreenshotIds.findDescendantById(decor, id)
                if (found != null) {
                    return found
                }
            }
        }
        return null
    }

    private fun derivePostBody(activity: Activity, decor: View): View? {
        var anchor = findPostText(activity, decor)
        if (anchor == null) {
            val titleId = ScreenshotIds.id(activity, ScreenshotIds.POST_TITLE)
            anchor = if (titleId == 0) null else ScreenshotIds.findDescendantById(decor, titleId)
        }
        if (anchor == null) {
            return null
        }

        if (ScreenshotIds.findAncestorByName(anchor, ScreenshotIds.FEED_CARD) != null) {
            return null
        }
        val commentId = ScreenshotIds.id(activity, ScreenshotIds.COMMENT_BLOCK)
        var best: View? = null
        var current = anchor
        for (i in 0 until 12) {
            val parent: ViewParent? = current!!.parent
            if (parent !is View) {
                break
            }
            val candidate = parent as View
            if (candidate.id == android.R.id.content
                || isScrollerLike(candidate)
                || hasDescendantId(candidate, commentId)
            ) {
                break
            }
            best = candidate
            current = candidate
        }

        if (best != null) {
            val minHeight = (decor.resources.displayMetrics.heightPixels * 0.35f).toInt()
            if (best.height < minHeight || hasRecyclerAncestor(best)) {
                if (DEBUG) {
                    ScreenshotLog.i("截图诊断 正文派生被否 h=${best.height} 阈值=$minHeight")
                }
                return null
            }
        }
        return best
    }

    private fun applySelection(unit: ScreenshotUnit?, wantSelected: Boolean) {
        if (unit == null) {
            return
        }
        val identity = identify(unit.view, unit.comment, unit.idName)
        val key = identity.key
        if (wantSelected) {
            val existing = selected[key]
            if (unit.comment && DEBUG) {
                val source = when {
                    key.startsWith("c:id:") -> "模型"
                    key.startsWith("c:fields:") -> "字段"
                    else -> "位置"
                }
                ScreenshotLog.i("截图评论标识 来源=$source pos=${identity.adapterPosition} 复用=${existing != null}")
            }
            if (existing != null) {
                if (existing.view !== unit.view) {
                    val previous = existing.view
                    if (activeBindings[previous] == key) {
                        restoreForeground(previous)
                    }
                    existing.view = unit.view
                }
                if (active) {
                    bindSelectionView(existing, unit.view)
                }
                return
            }
            invalidatePendingCapture()
            detachViewBinding(unit.view)
            if (unit.comment) {
                val snapshot = captureCommentSnapshot(unit.view)
                if (snapshot != null && !snapshots.put(key, snapshot, resolveCommentDecor(unit.view))) {
                    recycleQuietly(snapshot)
                }
            }
            val selection = Selection(
                unit.view, unit.comment, identity.signature, identity.adapterPosition
            )
            selection.key = key
            selection.order = identity.order
            selection.idName = identity.idName
            selection.sequence = ++selectionSequence
            selected[key] = selection
            if (active) {
                applyHighlight(unit.view, true, key)
            }
            notifyCount()
        } else {
            if (selected.containsKey(key)) invalidatePendingCapture()
            val removed = selected.remove(key)
            if (removed != null) {
                if (activeBindings[removed.view] == key) {
                    restoreForeground(removed.view)
                }
                if (activeBindings[unit.view] == key) {
                    restoreForeground(unit.view)
                }
                recycleQuietly(snapshots.remove(key))
                notifyCount()
            } else if (activeBindings[unit.view] != null) {
                restoreForeground(unit.view)
            }
        }
    }

    private fun clearSelectionInternal() {
        invalidatePendingCapture()
        for (view in ArrayList(originalForegrounds.keys)) {
            restoreForeground(view)
        }
        activeBindings.clear()
        selected.clear()
        snapshots.clear()
    }

    private fun notifyCount() {
        for (item in listeners) {
            item.onSelectionChanged(selected.size)
        }
    }

    private fun notifyMode(isActive: Boolean) {
        for (item in listeners) {
            item.onModeChanged(isActive)
        }
    }

    private fun applyHighlight(view: View, highlight: Boolean, key: String = "") {
        try {
            if (highlight) {
                if (key.isNotEmpty() && activeBindings[view] == key
                    && originalForegrounds.containsKey(view)
                ) {
                    return
                }
                if (originalForegrounds.containsKey(view)) {
                    restoreForeground(view)
                } else {
                    activeBindings.remove(view)
                }
                originalForegrounds[view] = view.foreground
                view.foreground = buildHighlight(view)
                if (key.isNotEmpty()) {
                    activeBindings[view] = key
                }
            } else {
                restoreForeground(view)
            }
        } catch (ignored: Throwable) {
        }
    }

    private fun restoreForeground(view: View?) {
        if (view == null) {
            return
        }
        activeBindings.remove(view)
        if (!originalForegrounds.containsKey(view)) {
            return
        }
        val original = originalForegrounds.remove(view)
        try {
            view.foreground = original
        } catch (ignored: Throwable) {
        }
    }

    private fun detachViewBinding(view: View?) {
        if (view == null) {
            return
        }
        activeBindings.remove(view)
        restoreForeground(view)
    }

    private fun bindSelectionView(selection: Selection, view: View) {
        if (selection.view !== view) {
            val previous = selection.view
            if (activeBindings[previous] == selection.key) {
                restoreForeground(previous)
            }
            selection.view = view
        }
        if (!active) {
            return
        }
        val boundKey = activeBindings[view]
        if (boundKey != null && boundKey != selection.key) {
            restoreForeground(view)
        }
        applyHighlight(view, true, selection.key)
    }

    private fun reclaimRecycledHighlights() {
        val bindings = ArrayList(activeBindings.entries)
        for ((view, key) in bindings) {
            if (activeBindings[view] != key) {
                continue
            }
            val selection = selected[key]
            if (selection == null) {
                restoreForeground(view)
                continue
            }
            val valid = try {
                view.isAttachedToWindow && view.width > 0 && view.parent != null
                        && identify(view, selection.comment, selection.idName).key == key
            } catch (ignored: Throwable) {
                false
            }
            if (!valid) {
                restoreForeground(view)
            }
        }
    }

    private fun reconcileVisibleBindings(activity: Activity) {
        reclaimRecycledHighlights()
        if (!active || selected.isEmpty()) {
            return
        }
        val visible = Rect()
        val bound = HashSet<String>()
        for (unit in visibleUnits(activity)) {
            if (unit.comment && (!unit.view.getGlobalVisibleRect(visible) || visible.isEmpty ||
                    !hasVisibleAncestors(unit.view))) continue
            val identity = identify(unit.view, unit.comment, unit.idName)
            val selection = selected[identity.key] ?: continue
            if (!bound.add(identity.key)) continue
            if (selection.view !== unit.view
                || activeBindings[unit.view] != selection.key
            ) {
                bindSelectionView(selection, unit.view)
            }
        }
    }

    private fun captureCommentSnapshot(view: View): Bitmap? {
        if (!view.isAttachedToWindow || view.width <= 0 || view.height <= 0) {
            return null
        }
        val highlighted = originalForegrounds.containsKey(view)
        val original = originalForegrounds[view]
        if (highlighted) {
            try {
                view.foreground = original
            } catch (ignored: Throwable) {
            }
        }
        val cleanup = ScreenshotCleanupHelper()
        var bitmap: Bitmap? = null
        try {
            cleanup.hideInside(view)
            val background = ScreenshotRenderer.backgroundColor(view.context)
            bitmap = ScreenshotRenderer.captureUnit(view, background, null)
        } catch (ignored: Throwable) {
            recycleQuietly(bitmap)
            bitmap = null
        } finally {
            try {
                cleanup.restore()
            } catch (ignored: Throwable) {
            }
            if (highlighted) {
                try {
                    view.foreground = buildHighlight(view)
                } catch (ignored: Throwable) {
                }
            }
            try {
                view.requestLayout()
            } catch (ignored: Throwable) {
            }
        }
        return bitmap
    }

    private fun recycleQuietly(bitmap: Bitmap?) {
        if (bitmap == null) {
            return
        }
        try {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        } catch (ignored: Throwable) {
        }
    }

    private fun buildHighlight(view: View): Drawable {
        val density = view.resources.displayMetrics.density
        val drawable = GradientDrawable()
        drawable.shape = GradientDrawable.RECTANGLE
        drawable.setColor(0x223B82F6)
        drawable.setStroke(maxOf(2, (2 * density).toInt()), 0xFF3B82F6.toInt())
        drawable.cornerRadius = 6f * density
        return HighlightDrawable(drawable, density, longLabel(view))
    }

    private fun longLabel(view: View): String? {
        if (!isWebView(view)) {
            return null
        }
        val content = webContentHeight(view)
        val height = view.height
        if (content <= 0 || height <= 0 || content <= height + 32) {
            return null
        }
        val screens = ceil(content / height.toDouble()).toInt()
        return "长图 · 共 " + maxOf(2, screens) + " 屏"
    }

    private fun screenTop(view: View, location: IntArray): Int {
        return try {
            view.getLocationOnScreen(location)
            location[1]
        } catch (ignored: Throwable) {
            Int.MAX_VALUE
        }
    }

    private fun cancelHostGesture(activity: Activity, event: MotionEvent) {
        try {
            val window = activity.window ?: return
            val decor = window.decorView
            val cancel = MotionEvent.obtain(event)
            cancel.action = MotionEvent.ACTION_CANCEL
            decor.dispatchTouchEvent(cancel)
            cancel.recycle()
        } catch (ignored: Throwable) {
        }
    }

    private fun deepestPoint(activity: Activity, rawX: Float, rawY: Float): View? {
        return try {
            val window = activity.window ?: return null
            descendDeepest(window.decorView, rawX, rawY, 0)
        } catch (throwable: Throwable) {
            null
        }
    }

    private fun pickUnit(activity: Activity, rawX: Float, rawY: Float): ScreenshotUnit? {
        return try {
            val window = activity.window ?: return null
            pickIn(window.decorView, rawX, rawY, 0)
        } catch (throwable: Throwable) {
            null
        }
    }

    fun isDebug(): Boolean = DEBUG

    private fun isOverlayOnTop(activity: Activity, rawX: Float, rawY: Float): Boolean =
        overlayContains(rawX, rawY)

    fun overlayContains(rawX: Float, rawY: Float): Boolean {
        for (view in ArrayList(ignored)) {
            if (view.visibility != View.VISIBLE
                || view.width <= 0 || view.height <= 0
            ) {
                continue
            }
            if (containsPoint(view, rawX, rawY)) {
                return true
            }
        }
        return false
    }

    private fun pickIn(node: View?, rawX: Float, rawY: Float, depth: Int): ScreenshotUnit? {
        if (node == null || depth > MAX_HIT_DEPTH) {
            return null
        }
        if (node !is ViewGroup) {
            return ScreenshotUnit.resolve(node)
        }
        val group = node
        for (i in group.childCount - 1 downTo 0) {
            val child = group.getChildAt(i)
            if (!isHitCandidate(child) || !containsPoint(child, rawX, rawY)) {
                continue
            }
            if (ignored.contains(child)) {
                return null
            }
            var unit = pickIn(child, rawX, rawY, depth + 1)
            if (unit == null) {
                unit = ScreenshotUnit.resolveAncestors(child)
            }
            if (unit != null) {
                if (DEBUG) {
                    Log.i(TAG, "截图触控 命中 " + describe(child) + " -> " + unit.idName)
                }
                return unit
            }
            if (DEBUG) {
                Log.i(TAG, "截图触控 跳过 " + describe(child))
            }
        }
        return null
    }

    private fun descendDeepest(node: View?, rawX: Float, rawY: Float, depth: Int): View? {
        if (node == null || depth > MAX_HIT_DEPTH || node.visibility != View.VISIBLE
            || ignored.contains(node)
        ) {
            return null
        }
        if (node !is ViewGroup) {
            return node
        }
        val group = node
        for (i in group.childCount - 1 downTo 0) {
            val child = group.getChildAt(i)
            if (!isHitCandidate(child) || !containsPoint(child, rawX, rawY)
                || ignored.contains(child)
            ) {
                continue
            }
            val inner = descendDeepest(child, rawX, rawY, depth + 1)
            return inner ?: child
        }
        return node
    }

    private fun isHitCandidate(view: View?): Boolean =
        view != null && view.visibility == View.VISIBLE
                && view.width > 0 && view.height > 0

    private fun containsPoint(view: View?, rawX: Float, rawY: Float): Boolean {
        if (view == null) {
            return false
        }
        val location = IntArray(2)
        view.getLocationOnScreen(location)
        return rawX >= location[0] && rawX < location[0] + view.width
                && rawY >= location[1] && rawY < location[1] + view.height
    }

    private fun collectUnits(
        node: View?, out: MutableList<ScreenshotUnit>, seen: MutableList<View>,
        depth: Int, visited: IntArray
    ) {
        if (node == null || depth > MAX_WALK_DEPTH || visited[0] > MAX_WALK_NODES
            || out.size >= MAX_UNITS
        ) {
            return
        }
        visited[0]++
        if (ignored.contains(node)) {
            return
        }
        if (node.isShown && node.width > 0) {
            val unit = ScreenshotUnit.resolve(node)
            if (unit != null && unit.view.isShown && !seen.contains(unit.view)) {
                seen.add(unit.view)
                out.add(unit)
            }
        }
        if (node is ViewGroup) {
            val group = node
            for (i in 0 until group.childCount) {
                collectUnits(group.getChildAt(i), out, seen, depth + 1, visited)
            }
        }
    }

    private fun isDescendant(node: View, ancestor: View): Boolean {
        var current: View? = node
        var i = 0
        while (i < 24 && current != null) {
            if (current === ancestor) {
                return true
            }
            val parent: ViewParent? = current.parent
            current = parent as? View
            i++
        }
        return false
    }

    private fun hasDescendantId(root: View, viewId: Int): Boolean {
        if (viewId == 0) {
            return false
        }
        val queue = ArrayDeque<View>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited++ < 4000) {
            val current = queue.poll() ?: break
            if (current !== root && current.id == viewId) {
                return true
            }
            if (current is ViewGroup) {
                val group = current
                for (i in 0 until group.childCount) {
                    queue.add(group.getChildAt(i))
                }
            }
        }
        return false
    }

    private fun describe(view: View?): String {
        if (view == null) {
            return "null"
        }
        return view.javaClass.simpleName + "#" + ScreenshotIds.entryName(view)
    }

    private class HighlightDrawable(
        private val inner: Drawable,
        private val density: Float,
        private val label: String?
    ) : Drawable() {

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val labelBg = Paint(Paint.ANTI_ALIAS_FLAG)

        init {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = maxOf(2f, 2f * density)
            paint.color = 0xFF3B82F6.toInt()
            labelPaint.color = Color.WHITE
            labelPaint.textSize = 11f * density
            labelBg.color = 0xE63B82F6.toInt()
        }

        override fun draw(canvas: Canvas) {
            inner.bounds = bounds
            inner.draw(canvas)
            canvas.drawRect(bounds, paint)
            if (label.isNullOrEmpty()) {
                return
            }
            val bounds = bounds
            val pad = 6f * density
            val textWidth = labelPaint.measureText(label)
            val metrics = labelPaint.fontMetrics
            val textHeight = metrics.descent - metrics.ascent
            val right = bounds.right - pad
            val bottom = bounds.bottom - pad
            if (right - textWidth - pad * 2 < bounds.left || bottom - textHeight - pad < bounds.top) {
                return
            }
            val box = RectF(
                right - textWidth - pad * 2, bottom - textHeight - pad,
                right, bottom
            )
            val radius = 4f * density
            canvas.drawRoundRect(box, radius, radius, labelBg)
            canvas.drawText(label, box.left + pad, box.bottom - pad - metrics.descent, labelPaint)
        }

        override fun setAlpha(alpha: Int) {
            inner.alpha = alpha
        }

        @Deprecated("Deprecated in Java")
        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
            inner.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    class Selection(
        var view: View,
        val comment: Boolean,
        val signature: String,
        val adapterPosition: Int = -1
    ) {
        internal var key: String = ""
        internal var order: String = ""
        internal var idName: String = ""
        internal var sequence: Long = 0L
    }

    interface Listener {
        fun onSelectionChanged(count: Int)

        fun onModeChanged(active: Boolean)
    }

    private class PendingCapture(
        val epoch: Long,
        val activity: WeakReference<Activity>,
        val ordered: List<Selection>,
        val cachedKeys: List<String>,
        val callback: (List<Pair<View?, Bitmap?>>?) -> Unit
    ) {
        var finished: Boolean = false
        var cancelled: Boolean = false
    }

    companion object {

        private const val TAG = "BetterHeybox"

        private const val MAX_HIT_DEPTH = 32

        private const val MAX_WALK_DEPTH = 24

        private const val MAX_WALK_NODES = 3000

        private const val MAX_UNITS = 60

        private const val SIGNATURE_NODES = 400

        private const val SIGNATURE_CHARS = 400

        private const val BINDING_SWEEP_MS = 80L

        private val POST_PAGE_MARKERS = arrayOf(
            "BasePostPageActivity",
            "PostDetailActivity",
            "PostPageActivity",
            "LittleProgramPostPage"
        )

        @JvmField
        @Volatile
        var DEBUG = false

        @JvmStatic
        fun refreshDebug() {
            DEBUG = HeyboxPrefs.getBoolean(App.KEY_VERBOSE_LOG, false)
            ScreenshotLog.i("截图诊断 调试开关=$DEBUG")
        }

        @JvmStatic
        fun isWebView(view: View?): Boolean {
            if (view == null) {
                return false
            }
            var type: Class<*>? = view.javaClass
            while (type != null && type !== View::class.java) {
                if ("WebView" == type.simpleName) {
                    return true
                }
                type = type.superclass
            }
            return false
        }

        internal fun adapterPositionOf(view: View?): Int {
            if (view == null) {
                return -1
            }
            var child = view
            var parent: ViewParent? = view.parent
            var depth = 0
            while (parent is View && depth++ < 24) {
                val current = parent as View
                if (isRecyclerLike(current)) {
                    return try {
                        val holderMethod: Method = current.javaClass
                            .getMethod("getChildViewHolder", View::class.java)
                        val holder = holderMethod.invoke(current, child)
                        if (holder != null) {
                            val position = holder.javaClass
                                .getMethod("getBindingAdapterPosition").invoke(holder)
                            if (position is Int) {
                                return position
                            }
                        }
                        -1
                    } catch (ignored: Throwable) {
                        -1
                    }
                }
                child = current
                parent = current.parent
            }
            return -1
        }

        private fun hasRecyclerAncestor(view: View): Boolean {
            var parent: ViewParent? = view.parent
            var depth = 0
            while (parent is View && depth++ < 20) {
                val ancestor = parent as View
                if (isRecyclerLike(ancestor)) {
                    return true
                }
                parent = ancestor.parent
            }
            return false
        }

        private fun isRecyclerLike(view: View): Boolean {
            var type: Class<*>? = view.javaClass
            while (type != null && type !== View::class.java) {
                if ("RecyclerView" == type.simpleName) {
                    return true
                }
                type = type.superclass
            }
            return false
        }

        private fun isScrollerLike(view: View): Boolean {
            val name = view.javaClass.simpleName
            return name.contains("Scroller") || name.contains("RecyclerView")
                    || name.contains("ViewPager") || name.contains("ScrollView")
        }

        private data class SelectionIdentity(
            val key: String,
            val order: String,
            val signature: String,
            val adapterPosition: Int,
            val idName: String
        )

        private fun postBodyKey(): String = "post:" + ScreenshotIds.POST_BODY

        private fun commentKey(root: View, kind: String): String? {
            var author = ""
            var stamp = ""
            var body = ""
            val queue = ArrayDeque<View>()
            queue.add(root)
            var remaining = SIGNATURE_NODES - 1
            while (queue.isNotEmpty()) {
                val node = queue.removeFirst()
                val name = ScreenshotIds.entryName(node)
                if (node !== root && (name == ScreenshotIds.SUB_COMMENT_LIST ||
                        node.javaClass.name == "com.max.xiaoheihe.view.SubCommentView")) continue
                val tag = node.tag
                if (tag != null && tag.javaClass.name == "com.max.basebbs.bean.BBSCommentObj") {
                    val id = runCatching { tag.javaClass.getMethod("getCommentid").invoke(tag)?.toString() }.getOrNull()
                    CommentSelectionIdentity.key(kind, id, "", "", "")?.let { return it }
                }
                if (node is TextView) {
                    when (name) {
                        "bbs_name", "tv_username", "tv_user_name" -> author = node.text.toString()
                        "bbs_desc", "tv_time" -> if (stamp.isEmpty()) stamp = node.text.toString()
                        ScreenshotIds.COMMENT_TEXT, "tv_sub_comment_content" -> body = node.text.toString()
                    }
                }
                if (node is ViewGroup && remaining > 0) {
                    val count = minOf(remaining, node.childCount)
                    for (i in 0 until count) queue.add(node.getChildAt(i))
                    remaining -= count
                }
            }
            return CommentSelectionIdentity.key(kind, null, author, stamp, body)
        }

        private fun identify(view: View, comment: Boolean, idName: String): SelectionIdentity {
            val stable = if (comment) commentKey(view, idName) else null
            val sig = stable ?: signature(view)
            val positions = recyclerPositions(view)
            val nearest = if (positions.isNotEmpty()) positions[positions.size - 1] else adapterPositionOf(view)
            if (!comment && idName == ScreenshotIds.POST_BODY) {
                return SelectionIdentity(postBodyKey(), "0", sig, nearest, idName)
            }
            val path = if (positions.isEmpty()) structuralPath(view) else ""
            val order = if (positions.isNotEmpty()) {
                "1:" + positions.joinToString(".") { padded(it) }
            } else {
                "2:" + paddedPath(path)
            }
            val key = stable ?: if (positions.isNotEmpty()) {
                (if (comment) "c:" else "u:") + idName + ":r:" +
                    positions.joinToString(".") + ":s:" + sig
            } else {
                (if (comment) "c:" else "u:") + idName + ":s:" + sig + ":p:" + path
            }
            return SelectionIdentity(key, order, sig, nearest, idName)
        }

        private fun padded(value: Int): String = value.toString().padStart(8, '0')

        private fun paddedPath(path: String): String {
            if (path.isEmpty()) {
                return ""
            }
            val parts = path.split('.')
            val builder = StringBuilder()
            for (i in parts.indices) {
                if (i > 0) {
                    builder.append('.')
                }
                builder.append(padded(parts[i].toIntOrNull() ?: 0))
            }
            return builder.toString()
        }

        private fun recyclerPositions(view: View): IntArray {
            val reversed = ArrayList<Int>(4)
            var child: View = view
            var parent: ViewParent? = view.parent
            var depth = 0
            while (parent is View && depth++ < 24) {
                val current = parent as View
                if (isRecyclerLike(current)) {
                    val position = recyclerPositionOf(current, child)
                    if (position >= 0) {
                        reversed.add(position)
                    }
                }
                child = current
                parent = current.parent
            }
            if (reversed.isEmpty()) {
                return IntArray(0)
            }
            val result = IntArray(reversed.size)
            for (i in reversed.indices) {
                result[i] = reversed[reversed.size - 1 - i]
            }
            return result
        }

        private fun recyclerPositionOf(recycler: View, child: View): Int {
            try {
                val holder = recycler.javaClass
                    .getMethod("getChildViewHolder", View::class.java)
                    .invoke(recycler, child)
                if (holder != null) {
                    val methods = arrayOf(
                        "getBindingAdapterPosition",
                        "getAbsoluteAdapterPosition",
                        "getAdapterPosition"
                    )
                    for (name in methods) {
                        try {
                            val position = holder.javaClass.getMethod(name).invoke(holder)
                            if (position is Int && position >= 0) {
                                return position
                            }
                        } catch (ignored: Throwable) {
                        }
                    }
                }
            } catch (ignored: Throwable) {
            }
            try {
                val position = recycler.javaClass
                    .getMethod("getChildAdapterPosition", View::class.java)
                    .invoke(recycler, child)
                if (position is Int && position >= 0) {
                    return position
                }
            } catch (ignored: Throwable) {
            }
            return -1
        }

        private fun structuralPath(view: View): String {
            val reversed = ArrayList<Int>(12)
            var child: View = view
            var depth = 0
            while (depth++ < 32) {
                val parent = child.parent as? ViewGroup ?: break
                var index = -1
                for (i in 0 until parent.childCount) {
                    if (parent.getChildAt(i) === child) {
                        index = i
                        break
                    }
                }
                if (index < 0) {
                    break
                }
                reversed.add(index)
                child = parent
            }
            val builder = StringBuilder()
            for (i in reversed.indices.reversed()) {
                if (builder.isNotEmpty()) {
                    builder.append('.')
                }
                builder.append(reversed[i])
            }
            return builder.toString()
        }

        private fun signature(root: View): String {
            val builder = StringBuilder(64)
            val queue = ArrayDeque<View>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && visited++ < SIGNATURE_NODES
                && builder.length < SIGNATURE_CHARS
            ) {
                val current = queue.poll() ?: break
                if (current is TextView) {
                    val text: CharSequence? = current.text
                    if (text != null && text.isNotEmpty()) {
                        builder.append(text.subSequence(0, minOf(text.length, 32))).append('|')
                    }
                }
                if (current is ViewGroup) {
                    val group = current
                    for (i in 0 until group.childCount) {
                        queue.add(group.getChildAt(i))
                    }
                }
            }
            return if (builder.length > SIGNATURE_CHARS)
                builder.substring(0, SIGNATURE_CHARS)
            else
                builder.toString()
        }

        private fun webContentHeight(view: View): Int {
            return try {
                val raw = view.javaClass.getMethod("getContentHeight").invoke(view)
                var height = if (raw is Int) raw else 0
                if (height <= 0) {
                    return 0
                }
                try {
                    val scale = view.javaClass.getMethod("getScale").invoke(view)
                    if (scale is Float) {
                        height = (height * scale).toInt()
                    }
                } catch (ignored: Throwable) {
                }
                height
            } catch (ignored: Throwable) {
                0
            }
        }

        private fun touchSlop(activity: Activity): Float {
            return try {
                ViewConfiguration.get(activity).scaledTouchSlop.toFloat()
            } catch (ignored: Throwable) {
                12f
            }
        }

        @Volatile
        private var instance: ScreenshotSelectionManager? = null

        @JvmStatic
        @Synchronized
        fun get(): ScreenshotSelectionManager {
            if (instance == null) {
                instance = ScreenshotSelectionManager()
            }
            return instance!!
        }
    }
}
