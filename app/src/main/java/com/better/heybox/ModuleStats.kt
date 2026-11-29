package com.better.heybox

import android.os.SystemClock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

object ModuleStats {

    @JvmField val commentCopyHelperCalls = AtomicInteger()

    @JvmField val commentCopyWithRecord = AtomicInteger()

    @JvmField val commentCopyNoRecord = AtomicInteger()

    @JvmField val commentDfsRuns = AtomicInteger()

    @JvmField val commentDfsBudgetHits = AtomicInteger()

    @JvmField val commentDfsNodes = AtomicLong()

    @JvmField val commentDfsMillis = AtomicLong()

    @JvmField val commentCopyMatched = AtomicInteger()

    @JvmField val commentCopyNoMatch = AtomicInteger()

    @JvmField val dailyTaskResumeChecks = AtomicInteger()

    @JvmField val dailyTaskNoLink = AtomicInteger()

    @JvmField val bbsListItemsSeen = AtomicInteger()

    @JvmField val bbsListItemsDropped = AtomicInteger()

    @JvmField val bbsListItemsHidden = AtomicInteger()

    @JvmField val trackerBlocked = AtomicInteger()

    @JvmField val topicFeedRequests = AtomicInteger()

    @JvmField val topicFeedStallRuns = AtomicInteger()

    @JvmField val myTaskResumeChecks = AtomicInteger()

    @JvmField val myTaskRuns = AtomicInteger()

    @JvmField val myTaskReadFail = AtomicInteger()

    @JvmField val myTaskNoMatch = AtomicInteger()

    @JvmField val myTaskMatched = AtomicInteger()

    @JvmField val myTaskPublished = AtomicInteger()

    @JvmField val myTaskPublishFail = AtomicInteger()

    @JvmField val myTaskVerified = AtomicInteger()

    @JvmField val myTaskVerifyFail = AtomicInteger()

    @JvmField val myTaskClaimed = AtomicInteger()

    @JvmField val myTaskDeleted = AtomicInteger()

    @JvmField val myTaskAbort = AtomicInteger()

    @JvmField val bottomTabApplies = AtomicInteger()

    @JvmField val bottomTabReentrySkips = AtomicInteger()

    @JvmField val bottomTabLayoutListeners = AtomicInteger()

    @JvmField val bottomTabHides = AtomicInteger()

    @JvmField val bottomTabHideNoops = AtomicInteger()

    @JvmField val bottomTabLayoutFixes = AtomicInteger()

    @JvmField val videoControllersCreated = AtomicInteger()

    @JvmField val videoDecorListenersRemoved = AtomicInteger()

    @JvmField val textSelectionSwept = AtomicInteger()

    private fun liveTextSelections(): Int = try {
        CustomTextSelection.liveControllerCount()
    } catch (t: Throwable) {
        -1
    }

    private fun liveTextSelectionsReadOnly(): Int = try {
        CustomTextSelection.liveControllerCountReadOnly()
    } catch (t: Throwable) {
        -1
    }

    @JvmField val abnormalExits = AtomicInteger()

    @JvmField val processStartedAt: Long = SystemClock.elapsedRealtime()

    @JvmField val feedBinds = AtomicInteger()

    @JvmField val feedFlowListItems = AtomicInteger()

    @JvmField val feedConfigRebuilds = AtomicInteger()

    @JvmField val tipWatcherScans = AtomicInteger()

    @JvmField val slowOps = AtomicInteger()

    private const val SLOW_MS = 50L

    private val SLOW_BY_NAME = ConcurrentHashMap<String, AtomicInteger>()

    @JvmStatic
    fun slow(name: String?, ms: Long) {
        if (ms < SLOW_MS || name == null) {
            return
        }
        slowOps.incrementAndGet()
        val counter = SLOW_BY_NAME.computeIfAbsent(name) { AtomicInteger() }
        counter.incrementAndGet()
    }

    @JvmStatic
    fun snapshot(): String = snapshot(false)

    @JvmStatic
    fun crashSnapshot(): String = snapshot(true)

    private fun snapshot(crashPath: Boolean): String {
        val sb = StringBuilder(320)
        sb.append("Comment copy: helper calls=").append(commentCopyHelperCalls.get())
            .append(" (long-press record=").append(commentCopyWithRecord.get())
            .append(" / no-record allowed=").append(commentCopyNoRecord.get())
            .append(" / matched=").append(commentCopyMatched.get())
            .append(" / unmatched=").append(commentCopyNoMatch.get()).append(")")
        sb.append(" / tree walks=").append(commentDfsRuns.get())
            .append(" runs, visited ").append(commentDfsNodes.get())
            .append(" views, total ").append(commentDfsMillis.get()).append(" ms")
        sb.append('\n').append("Daily task: onResume checks=").append(dailyTaskResumeChecks.get())
            .append(" / link not configured=").append(dailyTaskNoLink.get())
        sb.append('\n').append("Community/topic list (#41): data items=").append(bbsListItemsSeen.get())
            .append(" / data dropped=").append(bbsListItemsDropped.get())
            .append(" / views hidden=").append(bbsListItemsHidden.get())
        sb.append('\n').append("Tracker block: intercepted=").append(trackerBlocked.get())
        sb.append('\n').append("Topic feed paging (#41): host requests=").append(topicFeedRequests.get())
            .append(" / suspected stalls=").append(topicFeedStallRuns.get())
        sb.append('\n').append("My tasks (#42): checks=").append(myTaskResumeChecks.get())
            .append(" / runs=").append(myTaskRuns.get())
            .append(" / matched=").append(myTaskMatched.get())
            .append(" / publish ok=").append(myTaskPublished.get())
            .append(" / publish failed=").append(myTaskPublishFail.get())
            .append(" / progress confirmed=").append(myTaskVerified.get())
            .append(" / progress unconfirmed=").append(myTaskVerifyFail.get())
            .append(" / reward claimed=").append(myTaskClaimed.get())
            .append(" / post deleted=").append(myTaskDeleted.get())
            .append(" / list read failed=").append(myTaskReadFail.get())
            .append(" / no match=").append(myTaskNoMatch.get())
            .append(" / aborted=").append(myTaskAbort.get())
        sb.append('\n').append("Slow ops (>").append(SLOW_MS).append("ms)=").append(slowOps.get())
        sb.append('\n').append("Home feed filter (#44): item checks=").append(feedBinds.get())
            .append(" / flow list items=").append(feedFlowListItems.get())
            .append(" / config snapshot rebuilds=").append(feedConfigRebuilds.get())
            .append(" / tip bar full scans=").append(tipWatcherScans.get())
        sb.append('\n').append("Bottom nav (#37): applies=").append(bottomTabApplies.get())
            .append(" / reentry skips=").append(bottomTabReentrySkips.get())
            .append(" / layout listeners registered=").append(bottomTabLayoutListeners.get())
            .append(" / hides=").append(bottomTabHides.get())
            .append(" / repeated hides skipped=").append(bottomTabHideNoops.get())
            .append(" / layout fixes=").append(bottomTabLayoutFixes.get())
        sb.append('\n').append("Resource recycle: video window controllers=").append(videoControllersCreated.get())
            .append(" / video listeners removed=").append(videoDecorListenersRemoved.get())
            .append(" / text selections tracked=")
            .append(if (crashPath) liveTextSelectionsReadOnly() else liveTextSelections())
            .append(" / text selections recycled=").append(textSelectionSwept.get())
        sb.append('\n').append("Process: alive=")
            .append((SystemClock.elapsedRealtime() - processStartedAt) / 1000L)
            .append("s / last abnormal exit=").append(abnormalExits.get())
        if (SLOW_BY_NAME.isNotEmpty()) {
            sb.append(": ")
            var first = true
            for ((key, value) in SLOW_BY_NAME) {
                if (!first) {
                    sb.append(", ")
                }
                first = false
                sb.append(key).append('x').append(value.get())
            }
        }
        return sb.toString()
    }
}
