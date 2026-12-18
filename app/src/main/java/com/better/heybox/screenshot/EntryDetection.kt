package com.better.heybox.screenshot

object EntryActivityPolicy {
    const val HOST_PACKAGE_PREFIX = "com.max.xiaoheihe."

    private const val NATIVE_WEB_ACTION = "com.max.xiaoheihe.module.webview.NativeWebActionActivity"
    private val TARGET_BASE_CLASSES = setOf(
        "com.max.xiaoheihe.module.bbs.post.ui.activitys.BasePostPageActivity",
        "com.max.xiaoheihe.module.bbs.post.ui.activitys.v2.BasePostPageActivityV2"
    )
    private val LEGACY_DETAIL_CLASSES = setOf(
        "com.max.xiaoheihe.module.bbs.post.ui.activitys.PostDetailActivity",
        "com.max.xiaoheihe.module.bbs.post.ui.activitys.PostPageActivity"
    )
    private val LEGACY_DETAIL_SUFFIXES = arrayOf(
        ".PostDetailActivity",
        ".PostDetailActivityV2",
        ".PostPageActivity",
        ".PostPageActivityV2",
        ".WebNewsPostPageActivityV2",
        ".LittleProgramPostPage",
        ".LittleProgramPostPageActivity"
    )

    fun isHostClass(className: String): Boolean = className.startsWith(HOST_PACKAGE_PREFIX)

    fun isDeniedActivity(className: String, superClassNames: List<String>): Boolean {
        return className == NATIVE_WEB_ACTION || superClassNames.any { it == NATIVE_WEB_ACTION }
    }

    fun isTarget(className: String, superClassNames: List<String>): Boolean {
        if (!isHostClass(className)) return false
        if (isDeniedActivity(className, superClassNames)) return false
        if (className in LEGACY_DETAIL_CLASSES) return true
        if (LEGACY_DETAIL_SUFFIXES.any { className.endsWith(it) }) return true
        if (className in TARGET_BASE_CLASSES) return true
        return superClassNames.any { it in TARGET_BASE_CLASSES }
    }
}

object EntryAnchorPolicy {
    fun <T> stableAnchor(
        scopeRoot: T,
        ancestorsFromTarget: List<T>,
        isRecyclerView: (T) -> Boolean
    ): T {
        return ancestorsFromTarget.firstOrNull(isRecyclerView) ?: scopeRoot
    }
}

class EntryProbeState(
    val initialDelayMs: Long = DEFAULT_INITIAL_DELAY_MS,
    retryDelaysMs: LongArray = DEFAULT_RETRY_DELAYS_MS,
    val maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
    val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    val minLayoutIntervalMs: Long = DEFAULT_MIN_LAYOUT_INTERVAL_MS
) {
    enum class Mode { IDLE, WAITING, PROBING, FOUND, EXHAUSTED }

    enum class Action { STALE, SCAN_NOW, SCHEDULE, FOUND, STOP }

    data class Step(val action: Action, val delayMs: Long = 0L)

    private val retryDelays: LongArray = retryDelaysMs.copyOf()

    var generation: Int = 0
        private set
    var mode: Mode = Mode.IDLE
        private set
    var attempts: Int = 0
        private set
    var totalScans: Int = 0
        private set
    var startedAtMs: Long = 0L
        private set
    var lastScanAtMs: Long = -1L
        private set
    var recoveryUsed: Boolean = false
        private set

    val isSearching: Boolean
        get() = mode == Mode.WAITING || mode == Mode.PROBING

    val canRecoverAfterExhausted: Boolean
        get() = mode == Mode.EXHAUSTED && !recoveryUsed

    init {
        require(initialDelayMs >= 0L) { "initialDelayMs must be non-negative" }
        require(retryDelays.isNotEmpty()) { "at least one retry delay is required" }
        require(retryDelays.all { it > 0L }) { "retry delays must be positive" }
        require(maxAttempts >= 1) { "maxAttempts must be positive" }
        require(timeoutMs > 0L) { "timeoutMs must be positive" }
        require(minLayoutIntervalMs >= 0L) { "minLayoutIntervalMs must be non-negative" }
    }

    fun begin(nowMs: Long): Step {
        generation++
        attempts = 0
        startedAtMs = nowMs
        lastScanAtMs = -1L
        mode = Mode.WAITING
        return Step(Action.SCHEDULE, initialDelayMs)
    }

    fun onScan(generation: Int, nowMs: Long, found: Boolean): Step {
        if (generation != this.generation || !isSearching) return STALE
        val elapsed = nowMs - startedAtMs
        if (elapsed >= timeoutMs) {
            mode = Mode.EXHAUSTED
            return STOP
        }
        attempts++
        totalScans++
        lastScanAtMs = nowMs
        if (found) {
            mode = Mode.FOUND
            return Step(Action.FOUND)
        }
        if (attempts >= maxAttempts) {
            mode = Mode.EXHAUSTED
            return STOP
        }
        val retryIndex = minOf(attempts - 1, retryDelays.size - 1)
        val remaining = timeoutMs - elapsed
        mode = Mode.PROBING
        return Step(Action.SCHEDULE, minOf(retryDelays[retryIndex], remaining))
    }

    fun onLayout(generation: Int, nowMs: Long): Step {
        if (generation != this.generation || mode != Mode.PROBING) return STALE
        val elapsed = nowMs - startedAtMs
        if (elapsed >= timeoutMs || attempts >= maxAttempts) {
            mode = Mode.EXHAUSTED
            return STOP
        }
        val sinceLast = nowMs - lastScanAtMs
        val remainingThrottle = minLayoutIntervalMs - sinceLast
        return if (remainingThrottle <= 0L) Step(Action.SCAN_NOW) else Step(Action.SCHEDULE, remainingThrottle)
    }

    fun invalidate() {
        generation++
        mode = Mode.IDLE
    }

    fun resetRecoveryBudget() {
        recoveryUsed = false
    }

    fun invalidatePendingAtExhausted(): Boolean {
        if (mode != Mode.EXHAUSTED) return false
        generation++
        return true
    }

    fun recoverAfterExhausted(nowMs: Long): Step? {
        if (mode != Mode.EXHAUSTED || recoveryUsed) return null
        recoveryUsed = true
        generation++
        attempts = 0
        startedAtMs = nowMs
        lastScanAtMs = -1L
        mode = Mode.WAITING
        return Step(Action.SCHEDULE, initialDelayMs)
    }

    companion object {
        private const val DEFAULT_INITIAL_DELAY_MS = 280L
        private val DEFAULT_RETRY_DELAYS_MS = longArrayOf(250L, 350L, 500L, 700L, 900L, 1100L, 1300L, 1500L, 1700L, 1900L, 2100L)
        private const val DEFAULT_MAX_ATTEMPTS = 12
        private const val DEFAULT_TIMEOUT_MS = 6000L
        private const val DEFAULT_MIN_LAYOUT_INTERVAL_MS = 300L

        private val STALE = Step(Action.STALE)
        private val STOP = Step(Action.STOP)
    }
}
