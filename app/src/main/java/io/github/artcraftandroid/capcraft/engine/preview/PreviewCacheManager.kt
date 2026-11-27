package io.github.artcraftandroid.capcraft.engine.preview

import android.app.ActivityManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.util.LruCache
import io.github.artcraftandroid.capcraft.core.Picture
import io.github.artcraftandroid.capcraft.diag.SimpulLogManager
import io.github.artcraftandroid.capcraft.engine.intoBitmap
import java.nio.ByteBuffer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Cache key identifying a decoded video frame or thumbnail within [PreviewCacheManager].
 *
 * @property mediaPath Absolute path or identifier of the source video clip.
 * @property timeUs Presentation timestamp in microseconds.
 * @property width Rendered frame width in pixels.
 * @property height Rendered frame height in pixels.
 * @property revision Edit revision token; bumping this invalidates post-effect frames.
 * @property isThumbnail True if this entry represents a timeline thumbnail or filmstrip.
 */
data class PreviewCacheKey(
    val mediaPath: String,
    val timeUs: Long,
    val width: Int,
    val height: Int,
    val revision: Long = 0L,
    val isThumbnail: Boolean = false,
)

/**
 * Live performance and memory telemetry snapshot for "Stats for Nerds" and diagnostic logging.
 *
 * Tracks how effectively the [BitmapPool] eliminates ART Large Object Space (LOS) GC pauses
 * (the `NativeAlloc concurrent mark compact GC freed 23MB AllocSpace bytes, 32(23MB) LOS objects` issue).
 */
data class CacheStatsSnapshot(
    val hitRate: Float,
    val hitRatePercent: String,
    val requests: Long,
    val hits: Long,
    val misses: Long,
    val evictionCount: Long,
    val pooledBitmaps: Int,
    val maxPoolCapacity: Int,
    val poolHits: Long,
    val poolMisses: Long,
    val losAllocationsSaved: Long,
    val estimatedLosSavedMb: Double,
    val usedBytes: Long,
    val maxBytes: Long,
    val formattedUsedMemory: String,
    val formattedMaxMemory: String,
    val lruEntriesCount: Int,
)

/**
 * High-performance, thread-safe preview memory manager inspired by Graden, DigitorAndroid,
 * and OpenCut multi-layer caching architectures.
 *
 * Key Responsibilities:
 * 1. **Reusable ARGB_8888 Bitmap Pool**:
 *    Provides 3–4 reusable double/triple-buffered mutable bitmaps matching target `(width, height)`.
 *    Eliminates per-frame 23 MB LOS allocations on mobile GPUs (Adreno/Mali), driving steady-state
 *    per-frame GC allocation overhead to 0 bytes.
 * 2. **Bounded Decoded Frame / Thumbnail LRU Cache**:
 *    Memory-bounded L2/L3 cache sized dynamically against [ActivityManager.memoryClass],
 *    safely caching decoded source frames, treated effect previews, and filmstrip thumbnails.
 * 3. **Automatic System Memory Trimming**:
 *    Listens to [ComponentCallbacks2.onTrimMemory] to drop unheld buffers and downsize
 *    caches under memory pressure (`TRIM_MEMORY_RUNNING_LOW`, `TRIM_MEMORY_UI_HIDDEN`, etc.).
 * 4. **Live Telemetry & Diagnostics**:
 *    Exposes real-time hit rates, memory consumption, and LOS-saved metrics for "Stats for Nerds"
 *    and [SimpulLogManager] diagnostics.
 */
class PreviewCacheManager private constructor(
    private val memoryBudgetBytes: Long,
    private val maxBitmapsPerBucket: Int = DEFAULT_MAX_BITMAPS_PER_BUCKET,
    private val maxTotalPooledBitmaps: Int = DEFAULT_MAX_TOTAL_POOLED_BITMAPS,
) {

    private val lock = Any()

    // -------------------------------------------------------------------------
    // Counters & Telemetry
    // -------------------------------------------------------------------------
    private val totalRequests = AtomicLong(0L)
    private val totalHits = AtomicLong(0L)
    private val totalMisses = AtomicLong(0L)
    private val totalEvictions = AtomicLong(0L)

    private val poolHits = AtomicLong(0L)
    private val poolMisses = AtomicLong(0L)
    private val losAllocationsSaved = AtomicLong(0L)

    // -------------------------------------------------------------------------
    // 1. Reusable ARGB_8888 Bitmap Pool (Zero LOS GC Allocations)
    // -------------------------------------------------------------------------
    /**
     * Map of "width x height" dimension key to a queue of reusable [Bitmap] instances.
     * We keep double/triple-buffered bitmaps (3–4 instances) for the active monitor dimension.
     */
    private val poolBuckets = ConcurrentHashMap<String, ConcurrentLinkedDeque<Bitmap>>()

    /** Total count of all bitmaps currently idle in the pool. */
    @Volatile
    private var totalPooledBitmapsCount: Int = 0

    /**
     * Acquires a reusable [Bitmap.Config.ARGB_8888] bitmap matching exact [width] and [height].
     *
     * If a pooled bitmap is available, it is dequeued and returned (0-byte allocation).
     * Otherwise, a fresh mutable bitmap is allocated.
     */
    fun acquireBitmap(width: Int, height: Int): Bitmap {
        val w = max(1, width)
        val h = max(1, height)
        val bucketKey = "${w}x${h}"
        val queue = poolBuckets[bucketKey]

        var recycled: Bitmap? = null
        if (queue != null) {
            while (true) {
                val candidate = queue.pollFirst() ?: break
                synchronized(lock) {
                    totalPooledBitmapsCount = max(0, totalPooledBitmapsCount - 1)
                }
                if (!candidate.isRecycled && candidate.isMutable && candidate.width == w && candidate.height == h) {
                    recycled = candidate
                    break
                } else {
                    candidate.recycle()
                }
            }
        }

        return if (recycled != null) {
            poolHits.incrementAndGet()
            losAllocationsSaved.incrementAndGet()
            publishStats()
            recycled
        } else {
            poolMisses.incrementAndGet()
            publishStats()
            Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        }
    }

    /**
     * Returns a no longer needed [Bitmap] to the reusable pool.
     *
     * Verifies mutability, configuration, and bounds. If the pool is at capacity for
     * this resolution bucket or total memory, the bitmap is explicitly recycled.
     */
    fun releaseBitmap(bitmap: Bitmap?) {
        if (bitmap == null || bitmap.isRecycled || !bitmap.isMutable) return
        if (bitmap.config != Bitmap.Config.ARGB_8888) {
            bitmap.recycle()
            return
        }

        val w = bitmap.width
        val h = bitmap.height
        val bucketKey = "${w}x${h}"
        val queue = poolBuckets.computeIfAbsent(bucketKey) { ConcurrentLinkedDeque() }

        var shouldAdd = false
        synchronized(lock) {
            if (queue.size < maxBitmapsPerBucket && totalPooledBitmapsCount < maxTotalPooledBitmaps) {
                totalPooledBitmapsCount++
                shouldAdd = true
            }
        }

        if (shouldAdd) {
            queue.offerLast(bitmap)
        } else {
            bitmap.recycle()
        }
        publishStats()
    }

    /**
     * Convenience method to render an engine [Picture] directly into a pooled ARGB_8888 [Bitmap].
     *
     * Reuses pixels with ZERO per-frame LOS allocations, avoiding Android ART concurrent mark compact GC pauses.
     */
    fun renderIntoPooledBitmap(picture: Picture, preferredBitmap: Bitmap? = null): Bitmap? {
        val w = picture.width.toInt()
        val h = picture.height.toInt()
        if (w <= 0 || h <= 0 || picture.rgba.size < w * h * 4) return null

        val target = if (preferredBitmap != null &&
            !preferredBitmap.isRecycled &&
            preferredBitmap.isMutable &&
            preferredBitmap.width == w &&
            preferredBitmap.height == h
        ) {
            preferredBitmap
        } else {
            acquireBitmap(w, h)
        }

        return try {
            target.copyPixelsFromBuffer(ByteBuffer.wrap(picture.rgba, 0, w * h * 4))
            target
        } catch (t: Throwable) {
            SimpulLogManager.w(TAG, "copyPixelsFromBuffer failed for picture ${w}x${h}", t)
            releaseBitmap(target)
            null
        }
    }

    // -------------------------------------------------------------------------
    // 2. Bounded Decoded Frame / Thumbnail LRU Cache
    // -------------------------------------------------------------------------
    private val lruCache = object : LruCache<PreviewCacheKey, Bitmap>(memoryBudgetBytes.toInt().coerceAtLeast(4 * 1024 * 1024)) {
        override fun sizeOf(key: PreviewCacheKey, value: Bitmap): Int {
            return if (!value.isRecycled) value.allocationByteCount else 0
        }

        override fun entryRemoved(evicted: Boolean, key: PreviewCacheKey, oldValue: Bitmap, newValue: Bitmap?) {
            super.entryRemoved(evicted, key, oldValue, newValue)
            if (evicted) {
                totalEvictions.incrementAndGet()
                // Offer evicted bitmap to the pool if still healthy, otherwise recycle
                releaseBitmap(oldValue)
            }
        }
    }

    /**
     * Looks up a cached decoded frame or thumbnail.
     */
    fun getFrame(key: PreviewCacheKey): Bitmap? {
        totalRequests.incrementAndGet()
        val cached = synchronized(lock) { lruCache.get(key) }
        return if (cached != null && !cached.isRecycled) {
            totalHits.incrementAndGet()
            publishStats()
            cached
        } else {
            totalMisses.incrementAndGet()
            publishStats()
            null
        }
    }

    /**
     * Stores a decoded frame or thumbnail into the bounded LRU cache.
     */
    fun putFrame(key: PreviewCacheKey, bitmap: Bitmap) {
        if (bitmap.isRecycled) return
        synchronized(lock) {
            lruCache.put(key, bitmap)
        }
        publishStats()
    }

    /**
     * Removes an entry from the cache.
     */
    fun removeFrame(key: PreviewCacheKey): Bitmap? {
        val removed = synchronized(lock) { lruCache.remove(key) }
        publishStats()
        return removed
    }

    /**
     * Clears all cached frames and timeline thumbnails.
     * When [sanitize] is true, zero-fills pixels in memory before eviction to prevent forensic RAM recovery.
     */
    fun clearFrameCache(sanitize: Boolean = false) {
        synchronized(lock) {
            if (sanitize) {
                for ((_, b) in lruCache.snapshot()) {
                    if (!b.isRecycled) {
                        runCatching { b.eraseColor(0) }
                        b.recycle()
                    }
                }
            }
            lruCache.evictAll()
        }
        publishStats()
    }

    /**
     * Invalidates and explicitly recycles all cached frames associated with [mediaPath].
     * Ensures private user video frames do not linger in memory after a clip is removed or project closed.
     */
    fun evictMediaPath(mediaPath: String, sanitize: Boolean = true) {
        synchronized(lock) {
            val snapshot = lruCache.snapshot()
            for ((key, bitmap) in snapshot) {
                if (key.mediaPath == mediaPath) {
                    lruCache.remove(key)
                    if (!bitmap.isRecycled) {
                        if (sanitize) {
                            runCatching { bitmap.eraseColor(0) }
                        }
                        bitmap.recycle()
                    }
                }
            }
        }
        publishStats()
    }

    // -------------------------------------------------------------------------
    // 3. System Memory Pressure & onTrimMemory
    // -------------------------------------------------------------------------
    /**
     * Responds to Android OS memory pressure callbacks ([ComponentCallbacks2.onTrimMemory]).
     */
    fun onTrimMemory(level: Int) {
        SimpulLogManager.event("preview-cache", "onTrimMemory level=$level invoked")
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> {
                // High memory pressure: evict all frames and drain the entire pool
                synchronized(lock) {
                    lruCache.evictAll()
                    drainPoolInternal(keepCount = 0)
                }
            }
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE ||
            level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                // Moderate pressure: trim cache to 50% and reduce pool to minimal triple-buffer
                synchronized(lock) {
                    lruCache.trimToSize((memoryBudgetBytes / 2).toInt().coerceAtLeast(1024 * 1024))
                    drainPoolInternal(keepCount = 2)
                }
            }
        }
        publishStats()
    }

    private fun drainPoolInternal(keepCount: Int) {
        for ((_, queue) in poolBuckets) {
            while (queue.size > keepCount) {
                val b = queue.pollFirst() ?: break
                totalPooledBitmapsCount = max(0, totalPooledBitmapsCount - 1)
                runCatching { b.eraseColor(0) }
                b.recycle()
            }
        }
    }

    /**
     * Completely purges both the LRU cache and the bitmap pool.
     * Explicitly sanitizes and recycles all pooled bitmaps and frame buffers.
     */
    fun releaseAll() {
        synchronized(lock) {
            for ((_, b) in lruCache.snapshot()) {
                if (!b.isRecycled) {
                    runCatching { b.eraseColor(0) }
                    b.recycle()
                }
            }
            lruCache.evictAll()
            drainPoolInternal(keepCount = 0)
            poolBuckets.clear()
        }
        publishStats()
    }

    // -------------------------------------------------------------------------
    // 4. Telemetry & Stats for Nerds
    // -------------------------------------------------------------------------
    fun snapshot(): CacheStatsSnapshot = createStatsSnapshot()

    private val _statsFlow: MutableStateFlow<CacheStatsSnapshot> by lazy {
        MutableStateFlow(createStatsSnapshot())
    }
    val statsFlow: StateFlow<CacheStatsSnapshot>
        get() = _statsFlow.asStateFlow()

    private fun publishStats() {
        _statsFlow.value = createStatsSnapshot()
    }

    private fun createStatsSnapshot(): CacheStatsSnapshot {
        val reqs = totalRequests.get()
        val h = totalHits.get()
        val m = totalMisses.get()
        val evictions = totalEvictions.get()

        val pHits = poolHits.get()
        val pMisses = poolMisses.get()
        val losSaved = losAllocationsSaved.get()

        val hitRate = if (reqs > 0) (h.toFloat() / reqs.toFloat()).coerceIn(0f, 1f) else 0f
        val hitRateStr = String.format(Locale.US, "%.1f%%", hitRate * 100f)

        var poolBytes = 0L
        var poolCount = 0
        val buckets: Map<String, ConcurrentLinkedDeque<Bitmap>>? = poolBuckets
        if (buckets != null) {
            for ((_, queue) in buckets) {
                for (b in queue) {
                    if (!b.isRecycled) {
                        poolBytes += b.allocationByteCount
                        poolCount++
                    }
                }
            }
        }

        val cache: LruCache<PreviewCacheKey, Bitmap>? = lruCache
        val lruBytes = if (cache != null) synchronized(lock) { cache.size().toLong() } else 0L
        val lruEntries = if (cache != null) synchronized(lock) { cache.snapshot().size } else 0
        val totalUsed = lruBytes + poolBytes

        // Approximate average 1080p frame size = ~4MB (or up to 8.3MB unscaled)
        val estimatedMbSaved = (losSaved * 4.15).coerceAtLeast(0.0)

        return CacheStatsSnapshot(
            hitRate = hitRate,
            hitRatePercent = hitRateStr,
            requests = reqs,
            hits = h,
            misses = m,
            evictionCount = evictions,
            pooledBitmaps = poolCount,
            maxPoolCapacity = maxTotalPooledBitmaps,
            poolHits = pHits,
            poolMisses = pMisses,
            losAllocationsSaved = losSaved,
            estimatedLosSavedMb = estimatedMbSaved,
            usedBytes = totalUsed,
            maxBytes = memoryBudgetBytes,
            formattedUsedMemory = formatBytes(totalUsed),
            formattedMaxMemory = formatBytes(memoryBudgetBytes),
            lruEntriesCount = lruEntries,
        )
    }

    companion object {
        private const val TAG = "PreviewCacheManager"
        const val DEFAULT_MAX_BITMAPS_PER_BUCKET = 4
        const val DEFAULT_MAX_TOTAL_POOLED_BITMAPS = 8

        @Volatile
        private var defaultInstance: PreviewCacheManager? = null

        /**
         * Initializes or retrieves the singleton [PreviewCacheManager] using device memory class.
         */
        fun getInstance(context: Context? = null): PreviewCacheManager {
            return defaultInstance ?: synchronized(this) {
                defaultInstance ?: run {
                    val budget = computeMemoryBudget(context)
                    PreviewCacheManager(budget).also { defaultInstance = it }
                }
            }
        }

        /**
         * Computes an optimal memory cache budget based on Android [ActivityManager.getMemoryClass].
         * Defaults to 32 MB if context is not yet available, clamped between 16 MB and 128 MB.
         */
        fun computeMemoryBudget(context: Context?): Long {
            if (context == null) return 32L * 1024L * 1024L

            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val memClassMb = am?.memoryClass ?: 192
            // Allocate 12.5% (1/8th) of memory class for preview frame caching
            val targetMb = (memClassMb / 8).coerceIn(16, 128)
            return targetMb.toLong() * 1024L * 1024L
        }

        private fun formatBytes(bytes: Long): String {
            val mb = bytes.toDouble() / (1024.0 * 1024.0)
            return String.format(Locale.US, "%.1f MB", mb)
        }
    }
}

/**
 * Extension helper to decode or copy an engine [Picture] into a pooled ARGB_8888 bitmap.
 */
fun Picture.intoPooledBitmap(cacheManager: PreviewCacheManager = PreviewCacheManager.getInstance()): Bitmap? {
    return cacheManager.renderIntoPooledBitmap(this, null)
}
