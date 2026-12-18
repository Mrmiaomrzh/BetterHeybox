package com.better.heybox.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.better.heybox.App
import java.io.File
import java.io.FileOutputStream
import java.util.ArrayList
import java.util.IdentityHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class SnapshotStore @JvmOverloads constructor(
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val maxDiskBytes: Long = DEFAULT_MAX_DISK_BYTES
) {
    internal enum class State { MEMORY, WRITING, DISK }

    internal class Entry(val key: String, val decor: ScreenshotDecor?) {
        var state: State = State.MEMORY
        var bitmap: Bitmap? = null
        var bytes: Long = 0L
        var decodedBytes: Long = 0L
        var file: File? = null
        var pin: CaptureJob? = null
        var detached: Boolean = false
    }

    internal class CaptureJob(val keys: List<String>, val reserveBytes: Long) {
        @Volatile var cancelled: Boolean = false
        var prepared: PreparedCapture? = null
    }

    enum class PrepareStatus { READY, BUDGET_EXCEEDED, UNAVAILABLE }

    internal class PreparedItem(
        val entry: Entry,
        val bitmap: Bitmap,
        val disposeOnCancel: Boolean
    )

    class PreparedCapture internal constructor(
        private val store: SnapshotStore,
        internal val job: CaptureJob,
        internal val items: List<PreparedItem>
    ) {
        internal var finished: Boolean = false
        fun take(): List<Bitmap>? = store.takePrepared(this)
        fun cancel() = store.cancelPrepared(this)
    }

    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry>(16, 0.75f, true)
    private val jobs = HashSet<CaptureJob>()
    private var memoryBytes = 0L
    private var writeBytes = 0L
    private var diskBytes = 0L
    private val pruneRequested = AtomicBoolean(true)
    private val maxPendingWriteBytes: Long =
        minOf(maxDiskBytes, maxOf(maxBytes, 16L * 1024L * 1024L)).coerceAtLeast(0L)

    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "heybox-snapshot-cache").apply { isDaemon = true }
    }

    fun maxBytes(): Long = maxBytes

    fun captureDecodeBudgetBytes(): Long = decodeBudgetBase()

    private fun decodeBudgetBase(): Long =
        minOf(MAX_PREPARE_DECODE_BYTES, Runtime.getRuntime().maxMemory() / 3L).coerceAtLeast(0L)

    fun maxDiskBytes(): Long = maxDiskBytes

    fun sizeBytes(): Long = synchronized(lock) { memoryBytes }

    fun diskBytes(): Long = synchronized(lock) { diskBytes }

    fun pendingWriteBytes(): Long = synchronized(lock) { writeBytes }

    fun count(): Int = synchronized(lock) { entries.size }

    fun isEmpty(): Boolean = synchronized(lock) { entries.isEmpty() }

    fun containsKey(key: String?): Boolean = synchronized(lock) {
        key != null && entries.containsKey(key)
    }

    fun peek(key: String?): Bitmap? = synchronized(lock) {
        if (key == null) null else memoryBitmapLocked(entries[key])
    }

    fun get(key: String?): Bitmap? = synchronized(lock) {
        if (key == null) null else memoryBitmapLocked(entries[key])
    }

    fun commentDecor(key: String): ScreenshotDecor? = synchronized(lock) {
        val entry = entries[key] ?: return@synchronized null
        if (entry.detached) null
        else if (entry.state == State.MEMORY
            && (entry.bitmap == null || entry.bitmap!!.isRecycled)
        ) null
        else entry.decor
    }

    @JvmOverloads
    fun put(key: String?, bitmap: Bitmap?, decor: ScreenshotDecor? = null): Boolean {
        if (key.isNullOrEmpty() || bitmap == null || bitmap.isRecycled) {
            return false
        }
        val bytes = byteCount(bitmap)
        val largestTier = maxOf(maxBytes, maxDiskBytes)
        if (bytes <= 0L || largestTier <= 0L || bytes > largestTier) {
            return false
        }
        val discarded = ArrayList<Bitmap>()
        val files = ArrayList<File>()
        synchronized(lock) {
            if (memoryBytes + writeBytes + bytes > maxBytes + maxPendingWriteBytes) {
                return false
            }
            val previous = entries.remove(key)
            if (previous != null) {
                invalidateEntryLocked(previous, discarded, files)
            }
            val entry = Entry(key, decor)
            entry.decodedBytes = bytes
            entries[key] = entry
            if (bytes <= maxBytes) {
                entry.state = State.MEMORY
                entry.bitmap = bitmap
                entry.bytes = bytes
                memoryBytes += bytes
                enforceMemoryBudgetLocked()
            } else {
                entry.bytes = bytes
                submitWriteLocked(entry, bitmap)
            }
        }
        recycleDistinct(discarded)
        scheduleFileDeletes(files)
        return true
    }

    fun takeMemory(key: String?): Bitmap? {
        if (key == null) return null
        val discarded = ArrayList<Bitmap>()
        val files = ArrayList<File>()
        var taken: Bitmap? = null
        synchronized(lock) {
            val entry = entries[key] ?: return@synchronized
            if (entry.state != State.MEMORY || entry.pin != null) {
                return@synchronized
            }
            taken = invalidateEntryLocked(entry, discarded, files, transferMemory = true)
        }
        recycleDistinct(discarded)
        scheduleFileDeletes(files)
        return taken?.takeUnless { it.isRecycled }
    }

    fun remove(key: String?): Bitmap? {
        if (key == null) return null
        val discarded = ArrayList<Bitmap>()
        val files = ArrayList<File>()
        var taken: Bitmap? = null
        synchronized(lock) {
            val entry = entries[key] ?: return@synchronized
            taken = invalidateEntryLocked(
                entry, discarded, files,
                transferMemory = entry.pin == null && entry.state == State.MEMORY
            )
        }
        recycleDistinct(discarded)
        scheduleFileDeletes(files)
        return taken?.takeUnless { it.isRecycled }
    }

    fun take(key: String?): Bitmap? = remove(key)

    fun prepareAsync(keys: List<String>, done: (PreparedCapture?) -> Unit) {
        enqueuePrepare(keys, 0L) { prepared, status ->
            done(if (status == PrepareStatus.READY) prepared else null)
        }
    }

    fun prepareAsync(
        keys: List<String>,
        reserveBytes: Long,
        done: (PreparedCapture?, PrepareStatus) -> Unit
    ) {
        enqueuePrepare(keys, reserveBytes.coerceAtLeast(0L), done)
    }

    private fun enqueuePrepare(
        keys: List<String>,
        reserveBytes: Long,
        done: (PreparedCapture?, PrepareStatus) -> Unit
    ) {
        val copy = ArrayList<String>(keys.size)
        val seen = HashSet<String>(keys.size)
        for (key in keys) {
            if (key.isEmpty() || !seen.add(key)) {
                executor.execute { done(null, PrepareStatus.UNAVAILABLE) }
                return
            }
            copy.add(key)
        }
        val job = CaptureJob(copy, reserveBytes)
        synchronized(lock) { jobs.add(job) }
        try {
            executor.execute { runPrepare(job, done) }
        } catch (ignored: Throwable) {
            synchronized(lock) { jobs.remove(job) }
            done(null, PrepareStatus.UNAVAILABLE)
        }
    }

    fun cancelPendingCaptures() {
        val prepared = ArrayList<PreparedCapture>()
        synchronized(lock) {
            for (job in ArrayList(jobs)) {
                job.cancelled = true
                job.prepared?.let { prepared.add(it) }
            }
        }
        for (item in prepared) {
            item.cancel()
        }
    }

    fun clear() {
        val discarded = ArrayList<Bitmap>()
        val files = ArrayList<File>()
        val prepared = ArrayList<PreparedCapture>()
        synchronized(lock) {
            for (entry in ArrayList(entries.values)) {
                invalidateEntryLocked(entry, discarded, files)
            }
            for (job in ArrayList(jobs)) {
                job.cancelled = true
                job.prepared?.let { prepared.add(it) }
            }
        }
        recycleDistinct(discarded)
        scheduleFileDeletes(files)
        for (item in prepared) {
            item.cancel()
        }
    }

    private fun memoryBitmapLocked(entry: Entry?): Bitmap? {
        if (entry == null || entry.detached || entry.state != State.MEMORY) {
            return null
        }
        val bitmap = entry.bitmap ?: return null
        return if (bitmap.isRecycled) null else bitmap
    }

    private fun invalidateEntryLocked(
        entry: Entry,
        discarded: MutableList<Bitmap>,
        files: MutableList<File>,
        transferMemory: Boolean = false
    ): Bitmap? {
        if (entries[entry.key] === entry) {
            entries.remove(entry.key)
        }
        if (entry.detached) return null
        entry.detached = true
        var transferred: Bitmap? = null
        when (entry.state) {
            State.MEMORY -> {
                memoryBytes -= entry.bytes
                if (memoryBytes < 0L) memoryBytes = 0L
                val bitmap = entry.bitmap
                if (bitmap != null && entry.pin == null) {
                    entry.bitmap = null
                    if (!bitmap.isRecycled) {
                        if (transferMemory) transferred = bitmap else discarded.add(bitmap)
                    }
                }
            }
            State.DISK -> {
                diskBytes -= entry.bytes
                if (diskBytes < 0L) diskBytes = 0L
                val file = entry.file
                if (file != null && entry.pin == null) {
                    entry.file = null
                    files.add(file)
                }
            }
            State.WRITING -> {
            }
        }
        return transferred
    }

    private fun enforceMemoryBudgetLocked() {
        while (memoryBytes > maxBytes) {
            var victim: Entry? = null
            var spillable: Entry? = null
            val writeRoom = maxPendingWriteBytes - writeBytes
            for (entry in entries.values) {
                if (entry.state == State.MEMORY && entry.pin == null && !entry.detached) {
                    val bitmap = entry.bitmap
                    if (bitmap != null && !bitmap.isRecycled) {
                        if (victim == null) victim = entry
                        if (entry.bytes <= writeRoom) {
                            spillable = entry
                            break
                        }
                    }
                }
            }
            if (spillable != null) {
                val spill = spillable
                val bitmap = spill.bitmap ?: continue
                memoryBytes -= spill.bytes
                if (memoryBytes < 0L) memoryBytes = 0L
                submitWriteLocked(spill, bitmap)
                continue
            }
            val drop = victim ?: break
            val discarded = ArrayList<Bitmap>()
            invalidateEntryLocked(drop, discarded, ArrayList())
            recycleDistinct(discarded)
        }
    }

    private fun submitWriteLocked(entry: Entry, bitmap: Bitmap) {
        val held = entry.bytes
        entry.state = State.WRITING
        entry.bitmap = null
        writeBytes += held
        try {
            executor.execute { writeEntry(entry, bitmap) }
        } catch (ignored: Throwable) {
            writeBytes -= held
            if (writeBytes < 0L) writeBytes = 0L
            entry.bytes = 0L
            if (entries[entry.key] === entry) entries.remove(entry.key)
            entry.detached = true
            recycleQuietly(bitmap)
        }
    }

    private fun writeEntry(entry: Entry, bitmap: Bitmap) {
        val discarded = ArrayList<Bitmap>()
        val files = ArrayList<File>()
        var file: File? = null
        var encoded = false
        var accepted = false
        try {
            val skip = synchronized(lock) {
                entry.detached || entries[entry.key] !== entry || entry.state != State.WRITING
            }
            if (!skip && !bitmap.isRecycled) {
                val dir = ensureSpillDirectory()
                if (dir != null) {
                    pruneStaleFiles(dir)
                    val temp = File.createTempFile(TEMP_PREFIX, TEMP_SUFFIX, dir)
                    file = temp
                    var written = false
                    FileOutputStream(temp).use { output ->
                        written = bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
                        output.flush()
                    }
                    if (!written) throw IllegalStateException("snapshot encode failed")
                    encoded = true
                }
            }
        } catch (ignored: Throwable) {
            encoded = false
        }
        val output = file
        synchronized(lock) {
            val held = entry.bytes
            if (encoded && output != null && !entry.detached && entries[entry.key] === entry
                && entry.state == State.WRITING && output.isFile
            ) {
                val length = output.length()
                if (length > 0L && length <= maxDiskBytes) {
                    writeBytes -= held
                    if (writeBytes < 0L) writeBytes = 0L
                    entry.file = output
                    entry.bytes = length
                    entry.state = State.DISK
                    diskBytes += length
                    accepted = true
                    enforceDiskBudgetLocked(files)
                }
            }
            if (!accepted) {
                if (entry.state == State.WRITING) {
                    writeBytes -= held
                    if (writeBytes < 0L) writeBytes = 0L
                    entry.bytes = 0L
                }
                if (entries[entry.key] === entry && entry.state == State.WRITING) {
                    entries.remove(entry.key)
                }
                entry.detached = true
                if (output != null) files.add(output)
            }
        }
        recycleQuietly(bitmap)
        scheduleFileDeletes(files)
    }

    private fun enforceDiskBudgetLocked(files: MutableList<File>) {
        val discarded = ArrayList<Bitmap>()
        while (diskBytes > maxDiskBytes) {
            var victim: Entry? = null
            for (entry in entries.values) {
                if (entry.state == State.DISK && entry.pin == null && !entry.detached) {
                    victim = entry
                    break
                }
            }
            val evict = victim ?: break
            invalidateEntryLocked(evict, discarded, files)
        }
        recycleDistinct(discarded)
    }

    private fun runPrepare(job: CaptureJob, done: (PreparedCapture?, PrepareStatus) -> Unit) {
        val pinned = ArrayList<Entry>()
        val decoded = ArrayList<Bitmap>()
        var prepared: PreparedCapture? = null
        var failure = false
        var status = PrepareStatus.UNAVAILABLE
        var decodeBudget = 0L
        try {
            synchronized(lock) {
                if (job.cancelled) {
                    failure = true
                } else {
                    decodeBudget = (decodeBudgetBase() - job.reserveBytes)
                        .coerceAtLeast(0L)
                    var planned = 0L
                    for (key in job.keys) {
                        val entry = entries[key]
                        if (entry == null || entry.detached || entry.pin != null) {
                            failure = true
                            break
                        }
                        val available = when (entry.state) {
                            State.MEMORY -> entry.bitmap != null && !entry.bitmap!!.isRecycled
                            State.DISK -> entry.file != null && entry.file!!.isFile
                            else -> false
                        }
                        if (!available) {
                            failure = true
                            break
                        }
                        planned += maxOf(entry.bytes, entry.decodedBytes)
                        if (planned > decodeBudget) {
                            status = PrepareStatus.BUDGET_EXCEEDED
                            failure = true
                            break
                        }
                        entry.pin = job
                        pinned.add(entry)
                    }
                }
            }
            if (!failure) {
                val items = ArrayList<PreparedItem>(pinned.size)
                var actualDecoded = 0L
                for (entry in pinned) {
                    if (job.cancelled) {
                        status = PrepareStatus.UNAVAILABLE
                        failure = true
                        break
                    }
                    val state = synchronized(lock) {
                        if (entry.detached || entry.pin !== job) null else entry.state
                    }
                    val bitmap: Bitmap? = when (state) {
                        State.MEMORY -> synchronized(lock) {
                            if (entry.detached || entry.pin !== job) null
                            else entry.bitmap?.takeUnless { it.isRecycled }
                        }
                        State.DISK -> {
                            val path = synchronized(lock) {
                                if (entry.detached || entry.pin !== job) null
                                else entry.file?.path
                            }
                            if (path == null) null else decodeSnapshot(path)
                        }
                        else -> null
                    }
                    if (bitmap == null) {
                        failure = true
                        break
                    }
                    if (state == State.DISK) {
                        val actual = byteCount(bitmap)
                        if (actualDecoded + actual > decodeBudget) {
                            recycleQuietly(bitmap)
                            status = PrepareStatus.BUDGET_EXCEEDED
                            failure = true
                            break
                        }
                        actualDecoded += actual
                        decoded.add(bitmap)
                        items.add(PreparedItem(entry, bitmap, true))
                    } else {
                        items.add(PreparedItem(entry, bitmap, false))
                    }
                }
                if (!failure) {
                    synchronized(lock) {
                        if (job.cancelled) {
                            failure = true
                        } else {
                            val result = PreparedCapture(this, job, items)
                            job.prepared = result
                            prepared = result
                        }
                    }
                }
            }
        } catch (ignored: Throwable) {
            failure = true
        }
        val ready = prepared
        if (failure || ready == null) {
            abandonPrepare(job, pinned, decoded)
            try {
                done(null, status)
            } catch (ignored: Throwable) {
            }
        } else {
            try {
                done(ready, PrepareStatus.READY)
            } catch (ignored: Throwable) {
                ready.cancel()
            }
        }
    }

    private fun abandonPrepare(job: CaptureJob, pinned: List<Entry>, decoded: List<Bitmap>) {
        val discarded = ArrayList<Bitmap>(decoded)
        val files = ArrayList<File>()
        synchronized(lock) {
            jobs.remove(job)
            if (job.prepared?.job === job) job.prepared = null
            for (entry in pinned) {
                if (entry.pin === job) entry.pin = null
                if (entry.detached) {
                    if (entry.state == State.MEMORY && entry.bitmap != null) {
                        discarded.add(entry.bitmap!!)
                        entry.bitmap = null
                    } else if (entry.state == State.DISK && entry.file != null) {
                        files.add(entry.file!!)
                        entry.file = null
                    }
                }
            }
            enforceMemoryBudgetLocked()
        }
        recycleDistinct(discarded)
        scheduleFileDeletes(files)
    }

    private fun takePrepared(prepared: PreparedCapture): List<Bitmap>? {
        val result = ArrayList<Bitmap>(prepared.items.size)
        val files = ArrayList<File>()
        synchronized(lock) {
            if (prepared.finished || prepared.job.cancelled) return null
            for (item in prepared.items) {
                val entry = item.entry
                if (entry.detached || entry.pin !== prepared.job
                    || entries[entry.key] !== entry || item.bitmap.isRecycled
                ) {
                    return null
                }
            }
            for (item in prepared.items) {
                val entry = item.entry
                entries.remove(entry.key)
                entry.detached = true
                entry.pin = null
                when (entry.state) {
                    State.MEMORY -> {
                        memoryBytes -= entry.bytes
                        if (memoryBytes < 0L) memoryBytes = 0L
                        entry.bitmap = null
                    }
                    State.DISK -> {
                        diskBytes -= entry.bytes
                        if (diskBytes < 0L) diskBytes = 0L
                        entry.file?.let { files.add(it) }
                        entry.file = null
                    }
                    State.WRITING -> {
                    }
                }
                result.add(item.bitmap)
            }
            prepared.finished = true
            jobs.remove(prepared.job)
            if (prepared.job.prepared === prepared) prepared.job.prepared = null
        }
        scheduleFileDeletes(files)
        return result
    }

    private fun cancelPrepared(prepared: PreparedCapture) {
        val discarded = ArrayList<Bitmap>()
        val files = ArrayList<File>()
        synchronized(lock) {
            if (prepared.finished) return
            prepared.finished = true
            jobs.remove(prepared.job)
            if (prepared.job.prepared === prepared) prepared.job.prepared = null
            for (item in prepared.items) {
                val entry = item.entry
                if (entry.pin === prepared.job) entry.pin = null
                if (item.disposeOnCancel && !item.bitmap.isRecycled) {
                    discarded.add(item.bitmap)
                }
                if (entry.detached) {
                    if (entry.state == State.MEMORY && entry.bitmap != null) {
                        discarded.add(entry.bitmap!!)
                        entry.bitmap = null
                    } else if (entry.state == State.DISK && entry.file != null) {
                        files.add(entry.file!!)
                        entry.file = null
                    }
                }
            }
            enforceMemoryBudgetLocked()
        }
        recycleDistinct(discarded)
        scheduleFileDeletes(files)
    }

    private fun decodeSnapshot(path: String): Bitmap? {
        return try {
            BitmapFactory.decodeFile(path)
        } catch (ignored: Throwable) {
            null
        }
    }

    private fun ensureSpillDirectory(): File? {
        return try {
            val context = App.getAppContext() ?: App.resolveAppContext() ?: return null
            val dir = File(context.cacheDir, SPILL_DIR)
            if (dir.isDirectory) dir else if (dir.mkdirs() || dir.isDirectory) dir else null
        } catch (ignored: Throwable) {
            null
        }
    }

    private fun pruneStaleFiles(dir: File) {
        if (!pruneRequested.compareAndSet(true, false)) return
        try {
            val cutoff = System.currentTimeMillis() - STALE_FILE_MS
            val files = dir.listFiles() ?: return
            for (file in files) {
                if (file.isFile && file.name.startsWith(TEMP_PREFIX)
                    && file.lastModified() < cutoff
                ) {
                    file.delete()
                }
            }
        } catch (ignored: Throwable) {
        }
    }

    private fun scheduleFileDeletes(files: List<File>) {
        if (files.isEmpty()) return
        val copy = ArrayList<File>(files)
        try {
            executor.execute {
                for (file in copy) {
                    try {
                        file.delete()
                    } catch (ignored: Throwable) {
                    }
                }
            }
        } catch (ignored: Throwable) {
        }
    }

    private fun byteCount(bitmap: Bitmap): Long {
        return try {
            bitmap.allocationByteCount.toLong()
        } catch (ignored: Throwable) {
            try {
                bitmap.byteCount.toLong()
            } catch (ignoredAgain: Throwable) {
                0L
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_BYTES: Long = 32L * 1024L * 1024L

        const val DEFAULT_MAX_DISK_BYTES: Long = 128L * 1024L * 1024L

        private const val MAX_PREPARE_DECODE_BYTES: Long = 128L * 1024L * 1024L

        private const val SPILL_DIR = "heybox-screenshot-snapshots"
        private const val TEMP_PREFIX = "snapshot-"
        private const val TEMP_SUFFIX = ".png"
        private const val STALE_FILE_MS = 24L * 60L * 60L * 1000L

        private fun recycleQuietly(bitmap: Bitmap?) {
            if (bitmap == null) return
            try {
                if (!bitmap.isRecycled) bitmap.recycle()
            } catch (ignored: Throwable) {
            }
        }

        private fun recycleDistinct(bitmaps: Collection<Bitmap>) {
            if (bitmaps.isEmpty()) return
            val seen = IdentityHashMap<Bitmap, Boolean>()
            for (bitmap in bitmaps) {
                if (seen.put(bitmap, true) == null) recycleQuietly(bitmap)
            }
        }
    }
}
