package com.kurlander.dirtsimplemedia.media

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.LruCache
import android.widget.ImageView
import com.kurlander.dirtsimplemedia.Collection
import com.kurlander.dirtsimplemedia.R
import com.kurlander.dirtsimplemedia.policy.DeviceComfortPrefs
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicInteger

data class PrecacheState(
    val running: Boolean = false,
    val scanning: Boolean = false,
    val pausedForPlayback: Boolean = false,
    val noMedia: Boolean = false,
    val canceled: Boolean = false,
    val completed: Boolean = false,
    val workerCount: Int = 1,
    val total: Int = 0,
    val processed: Int = 0,
    val alreadyCached: Int = 0,
    val newlyCached: Int = 0,
    val skipped: Int = 0
)

/**
 * Bounded two-tier thumbnail cache (RAM LruCache + bounded disk cache) designed for 2 GB RAM devices.
 * Performs downsampled background decoding with per-view cancellation, graceful failure on corrupt media,
 * and an optional app-wide adaptive multi-core background pre-cache runner that yields to UI and pauses
 * during active video playback.
 */
class ThumbnailCache private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newFixedThreadPool(2)
    private val diskDir = File(appContext.cacheDir, "media_thumbs").apply { mkdirs() }
    private val activeTasks = ConcurrentHashMap<Int, Pair<Future<*>, CancellationSignal>>()
    private val failedKeys = ConcurrentHashMap.newKeySet<String>()

    private val precacheLock = Any()
    private val playbackPauseMonitor = Object()
    @Volatile private var playbackActive: Boolean = false
    @Volatile private var precacheSignal: CancellationSignal? = null
    @Volatile private var precacheState: PrecacheState = PrecacheState()
    @Volatile private var precacheListener: ((PrecacheState) -> Unit)? = null

    private val memoryCache: LruCache<String, Bitmap> = run {
        val maxKb = ((Runtime.getRuntime().maxMemory() / 1024L) / 12L)
            .coerceIn(4 * 1024L, 16 * 1024L)
            .toInt()
        object : LruCache<String, Bitmap>(maxKb) {
            override fun sizeOf(key: String, value: Bitmap): Int = (value.byteCount / 1024).coerceAtLeast(1)
        }
    }

    fun bindThumbnail(imageView: ImageView, entry: MediaEntry?, placeholderRes: Int) {
        val viewKey = System.identityHashCode(imageView)
        cancelForView(viewKey)

        if (entry == null) {
            imageView.tag = null
            imageView.setImageResource(placeholderRes)
            return
        }

        val cacheKey = cacheKeyFor(entry)
        imageView.tag = cacheKey

        memoryCache.get(cacheKey)?.let { cached ->
            imageView.setImageBitmap(cached)
            return
        }

        imageView.setImageResource(placeholderRes)
        if (failedKeys.contains(cacheKey)) {
            imageView.setImageResource(
                if (entry.kind == MediaKind.AUDIO) R.drawable.ic_audio else R.drawable.ic_broken_media
            )
            return
        }

        val signal = CancellationSignal()
        val future = executor.submit {
            val bitmap = loadFromDisk(cacheKey) ?: decodeAndSave(entry, cacheKey, signal)
            if (signal.isCanceled) return@submit
            if (bitmap != null) {
                memoryCache.put(cacheKey, bitmap)
                mainHandler.post {
                    if (imageView.tag == cacheKey) {
                        imageView.setImageBitmap(bitmap)
                    }
                }
            } else {
                failedKeys.add(cacheKey)
                mainHandler.post {
                    if (imageView.tag == cacheKey) {
                        imageView.setImageResource(
                            if (entry.kind == MediaKind.AUDIO) R.drawable.ic_audio else R.drawable.ic_broken_media
                        )
                    }
                }
            }
        }
        activeTasks[viewKey] = future to signal
    }

    /**
     * Binds an auto-sizing composite collage thumbnail (up to 12 items in folder sort order)
     * for choice-board folders. Uses FIT_CENTER inside each cell on a clean light backdrop so
     * logos and icons are never cropped and transparent PNGs stay legible.
     */
    fun bindCompositeThumbnail(
        imageView: ImageView,
        entries: List<MediaEntry>,
        placeholderRes: Int,
        lightBackdrop: Boolean = true
    ) {
        val capped = entries.take(MediaCatalog.MAX_COMPOSITE_COVER_ITEMS)
        if (capped.isEmpty()) {
            bindThumbnail(imageView, null, placeholderRes)
            return
        }
        if (capped.size == 1) {
            bindThumbnail(imageView, capped.first(), placeholderRes)
            return
        }

        val viewKey = System.identityHashCode(imageView)
        cancelForView(viewKey)

        val cacheKey = collageCacheKeyFor(capped, lightBackdrop)
        imageView.tag = cacheKey

        memoryCache.get(cacheKey)?.let { cached ->
            imageView.setImageBitmap(cached)
            return
        }

        imageView.setImageResource(placeholderRes)
        if (failedKeys.contains(cacheKey)) {
            imageView.setImageResource(placeholderRes)
            return
        }

        val signal = CancellationSignal()
        val future = executor.submit {
            val bitmap = loadFromDisk(cacheKey) ?: buildAndSaveCollage(capped, cacheKey, lightBackdrop, signal)
            if (signal.isCanceled) return@submit
            if (bitmap != null) {
                memoryCache.put(cacheKey, bitmap)
                mainHandler.post {
                    if (imageView.tag == cacheKey) {
                        imageView.setImageBitmap(bitmap)
                    }
                }
            } else {
                failedKeys.add(cacheKey)
                mainHandler.post {
                    if (imageView.tag == cacheKey) {
                        imageView.setImageResource(placeholderRes)
                    }
                }
            }
        }
        activeTasks[viewKey] = future to signal
    }

    fun clearFailureCache() {
        failedKeys.clear()
    }

    /** Returns true if a thumbnail JPEG for [entry] is already stored on disk. */
    fun isCachedOnDisk(entry: MediaEntry): Boolean =
        File(diskDir, "${cacheKeyFor(entry)}.jpg").exists()

    /**
     * Generates and persists a thumbnail on disk only if not already cached.
     * Deliberately skips the RAM LruCache so bulk pre-caching never thrashes memory.
     * Returns true if a new thumbnail was generated and saved; false if already cached or failed.
     */
    fun cacheIfMissing(entry: MediaEntry, signal: CancellationSignal): Boolean {
        if (signal.isCanceled) return false
        val key = cacheKeyFor(entry)
        val file = File(diskDir, "$key.jpg")
        if (file.exists()) return false
        val bitmap = decodeAndSave(entry, key, signal, enforceBudget = false)
        if (bitmap != null) {
            failedKeys.remove(key)
            if (!bitmap.isRecycled) bitmap.recycle()
            return true
        }
        return false
    }

    /** Enforces the bounded disk cache cap (called once after a bulk pre-cache pass). */
    fun trimDiskCacheToBudget() {
        enforceDiskBudget()
    }

    /**
     * Pauses background pre-cache workers while active video playback is running so hardware
     * decoders and microSD read bandwidth stay 100% dedicated to playback on budget tablets.
     */
    fun setPlaybackActive(active: Boolean) {
        synchronized(playbackPauseMonitor) {
            if (playbackActive == active) return
            playbackActive = active
            if (!active) {
                playbackPauseMonitor.notifyAll()
            }
        }
        val current = precacheState
        if (current.running) {
            publishPrecacheState(current.copy(pausedForPlayback = active))
        }
    }

    fun currentPrecacheState(): PrecacheState = precacheState

    fun setPrecacheListener(listener: ((PrecacheState) -> Unit)?) {
        precacheListener = listener
        if (listener != null) {
            val snap = precacheState
            mainHandler.post { precacheListener?.invoke(snap) }
        }
    }

    /**
     * Starts an app-wide, hardware-adaptive background pre-cache of all uncached thumbnails
     * across Movies, Pictures, and YouTube. Continues cleanly even if the caregiver leaves
     * Caregiver Settings to browse or use the app, and pauses automatically during video playback.
     */
    fun startBackgroundPrecache() {
        val signal: CancellationSignal
        val workers: Int
        synchronized(precacheLock) {
            if (precacheState.running) return
            signal = CancellationSignal()
            precacheSignal = signal
            workers = detectAdaptiveWorkerCount()
            publishPrecacheState(
                PrecacheState(
                    running = true,
                    scanning = true,
                    pausedForPlayback = playbackActive,
                    workerCount = workers
                )
            )
        }

        val coordinator = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            runBackgroundPrecache(signal, workers)
        }, "thumb-precache-coord")
        coordinator.isDaemon = true
        coordinator.start()
    }

    fun cancelBackgroundPrecache() {
        synchronized(precacheLock) {
            precacheSignal?.cancel()
        }
        synchronized(playbackPauseMonitor) {
            playbackPauseMonitor.notifyAll()
        }
    }

    private fun detectAdaptiveWorkerCount(): Int {
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val totalRamMb = try {
            val am = appContext.getSystemService(ActivityManager::class.java)
            val memInfo = ActivityManager.MemoryInfo()
            am?.getMemoryInfo(memInfo)
            memInfo.totalMem / (1024L * 1024L)
        } catch (_: Exception) {
            0L
        }
        return MediaBitmapDecoder.computePrecacheWorkerCount(cores, totalRamMb)
    }

    private fun runBackgroundPrecache(signal: CancellationSignal, workerCount: Int) {
        if (!Collection.entries.all { StoragePermissions.hasFullAccessFor(appContext, it) }) {
            StoragePermissions.tryAutoGrantAsDeviceOwner(appContext)
        }
        val repo = MediaRepository(appContext)
        val comfortPrefs = DeviceComfortPrefs(appContext)
        val tiles = LibraryTileResolver.resolveTiles(
            configuredFolders = comfortPrefs.folderConfigs(),
            discoveredFolders = repo.discoverRemovableTopFolders(),
            globalPictureCaptionMode = comfortPrefs.pictureCaptionMode()
        )
        val allEntries = LinkedHashMap<String, MediaEntry>()
        for (tile in tiles) {
            if (signal.isCanceled) break
            val snap = repo.loadTile(tile)
            if (snap.status == LibraryStatus.READY) {
                for (entry in snap.items) {
                    allEntries.putIfAbsent(entry.stableId, entry)
                }
            }
        }

        val entries = allEntries.values.toList()
        if (entries.isEmpty()) {
            finishPrecache(
                PrecacheState(
                    running = false,
                    noMedia = true,
                    canceled = signal.isCanceled,
                    workerCount = workerCount
                )
            )
            return
        }

        clearFailureCache()
        val uncached = mutableListOf<MediaEntry>()
        var alreadyCount = 0
        for (entry in entries) {
            if (signal.isCanceled) break
            if (isCachedOnDisk(entry)) {
                alreadyCount++
            } else {
                uncached.add(entry)
            }
        }

        val total = entries.size
        val processed = AtomicInteger(alreadyCount)
        val newlyCached = AtomicInteger(0)
        val skipped = AtomicInteger(0)
        val nextIndex = AtomicInteger(0)

        publishPrecacheState(
            PrecacheState(
                running = true,
                scanning = false,
                pausedForPlayback = playbackActive,
                workerCount = workerCount,
                total = total,
                processed = alreadyCount,
                alreadyCached = alreadyCount
            )
        )

        if (!signal.isCanceled && uncached.isNotEmpty()) {
            val actualWorkers = workerCount.coerceAtMost(uncached.size)
            val latch = CountDownLatch(actualWorkers)
            for (w in 0 until actualWorkers) {
                val worker = Thread({
                    Process.setThreadPriority(Process.THREAD_PRIORITY_LOWEST)
                    try {
                        while (!signal.isCanceled) {
                            awaitIfPlaybackActive(signal)
                            if (signal.isCanceled) break
                            val idx = nextIndex.getAndIncrement()
                            if (idx >= uncached.size) break
                            val entry = uncached[idx]
                            val ok = cacheIfMissing(entry, signal)
                            if (signal.isCanceled) break
                            if (ok) newlyCached.incrementAndGet() else skipped.incrementAndGet()
                            val done = processed.incrementAndGet()
                            if (done % 4 == 0 || done == total) {
                                publishPrecacheState(
                                    PrecacheState(
                                        running = true,
                                        scanning = false,
                                        pausedForPlayback = playbackActive,
                                        workerCount = workerCount,
                                        total = total,
                                        processed = done,
                                        alreadyCached = alreadyCount,
                                        newlyCached = newlyCached.get(),
                                        skipped = skipped.get()
                                    )
                                )
                            }
                        }
                    } finally {
                        latch.countDown()
                    }
                }, "thumb-precache-$w")
                worker.isDaemon = true
                worker.start()
            }
            try {
                latch.await()
            } catch (_: InterruptedException) {
                signal.cancel()
            }
        }

        trimDiskCacheToBudget()
        finishPrecache(
            PrecacheState(
                running = false,
                scanning = false,
                pausedForPlayback = false,
                canceled = signal.isCanceled,
                completed = !signal.isCanceled,
                workerCount = workerCount,
                total = total,
                processed = processed.get(),
                alreadyCached = alreadyCount,
                newlyCached = newlyCached.get(),
                skipped = skipped.get()
            )
        )
    }

    private fun awaitIfPlaybackActive(signal: CancellationSignal) {
        synchronized(playbackPauseMonitor) {
            while (playbackActive && !signal.isCanceled) {
                try {
                    playbackPauseMonitor.wait(500L)
                } catch (_: InterruptedException) {
                    return
                }
            }
        }
    }

    private fun finishPrecache(finalState: PrecacheState) {
        synchronized(precacheLock) {
            precacheSignal = null
            publishPrecacheState(finalState)
        }
    }

    private fun publishPrecacheState(state: PrecacheState) {
        precacheState = state
        val listener = precacheListener ?: return
        mainHandler.post { listener.invoke(state) }
    }

    private fun cancelForView(viewKey: Int) {
        activeTasks.remove(viewKey)?.let { (future, signal) ->
            signal.cancel()
            future.cancel(true)
        }
    }

    private fun cacheKeyFor(entry: MediaEntry): String {
        val raw = "${entry.stableId}|${entry.sizeBytes}|${entry.dateModifiedSec}"
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
        return digest.take(16).joinToString("") { "%02x".format(it) }
    }

    private fun collageCacheKeyFor(entries: List<MediaEntry>, lightBackdrop: Boolean): String {
        val raw = buildString {
            append("collage_v1|")
            append(if (lightBackdrop) "L|" else "D|")
            entries.forEach { entry ->
                append(entry.stableId).append(':').append(entry.sizeBytes).append(':').append(entry.dateModifiedSec).append(';')
            }
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray())
        return digest.take(16).joinToString("") { "%02x".format(it) }
    }

    private fun buildAndSaveCollage(
        entries: List<MediaEntry>,
        cacheKey: String,
        lightBackdrop: Boolean,
        signal: CancellationSignal
    ): Bitmap? {
        val (cols, rows) = MediaBitmapDecoder.computeCollageGrid(entries.size)
        val outW = COLLAGE_W
        val outH = COLLAGE_H
        val gap = 4f
        val cellW = (outW - gap * (cols + 1)) / cols.toFloat()
        val cellH = (outH - gap * (rows + 1)) / rows.toFloat()

        val collage = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(collage)
        val dividerColor = if (lightBackdrop) Color.rgb(214, 224, 236) else Color.rgb(16, 28, 44)
        val cellBgColor = if (lightBackdrop) Color.rgb(248, 250, 253) else Color.rgb(26, 44, 68)
        canvas.drawColor(dividerColor)

        val cellBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = cellBgColor
            style = Paint.Style.FILL
        }
        val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

        var drawnAny = false
        for (i in entries.indices) {
            if (signal.isCanceled) {
                collage.recycle()
                return null
            }
            val col = i % cols
            val row = i / cols
            val left = gap + col * (cellW + gap)
            val top = gap + row * (cellH + gap)
            val cellRect = RectF(left, top, left + cellW, top + cellH)
            canvas.drawRoundRect(cellRect, 4f, 4f, cellBgPaint)

            val entry = entries[i]
            val itemKey = cacheKeyFor(entry)
            val cellBmp = loadFromDisk(itemKey) ?: decodeAndSave(entry, itemKey, signal)
            if (cellBmp != null && !cellBmp.isRecycled) {
                val pad = 3f
                val availW = (cellW - pad * 2f).coerceAtLeast(1f)
                val availH = (cellH - pad * 2f).coerceAtLeast(1f)
                val scale = minOf(availW / cellBmp.width.coerceAtLeast(1), availH / cellBmp.height.coerceAtLeast(1))
                val dw = cellBmp.width * scale
                val dh = cellBmp.height * scale
                val dl = left + (cellW - dw) / 2f
                val dt = top + (cellH - dh) / 2f
                canvas.drawBitmap(
                    cellBmp,
                    Rect(0, 0, cellBmp.width, cellBmp.height),
                    RectF(dl, dt, dl + dw, dt + dh),
                    bitmapPaint
                )
                if (memoryCache.get(itemKey) == null) {
                    cellBmp.recycle()
                }
                drawnAny = true
            }
        }

        if (!drawnAny) {
            collage.recycle()
            return null
        }
        saveToDisk(cacheKey, collage)
        return collage
    }

    private fun loadFromDisk(key: String): Bitmap? {
        val file = File(diskDir, "$key.jpg")
        if (!file.exists()) return null
        return try {
            file.setLastModified(System.currentTimeMillis())
            BitmapFactory.decodeFile(file.absolutePath)
        } catch (_: Exception) {
            file.delete()
            null
        }
    }

    private fun decodeAndSave(
        entry: MediaEntry,
        key: String,
        signal: CancellationSignal,
        enforceBudget: Boolean = true
    ): Bitmap? {
        val uri = Uri.parse(entry.contentUriString)
        val bitmap = when (entry.kind) {
            MediaKind.IMAGE -> MediaBitmapDecoder.decodeImage(
                context = appContext,
                uri = uri,
                maxW = THUMB_W,
                maxH = THUMB_H,
                requireSoftware = true,
                signal = signal,
                preferLoadThumbnail = true
            )
            MediaKind.VIDEO -> MediaBitmapDecoder.decodeVideoThumbnail(
                context = appContext,
                uri = uri,
                thumbW = THUMB_W,
                thumbH = THUMB_H,
                signal = signal
            )
            MediaKind.AUDIO -> decodeAudioThumbnail(uri)
        } ?: return null

        saveToDisk(key, bitmap, enforceBudget)
        return bitmap
    }

    private fun decodeAudioThumbnail(uri: Uri): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(appContext, uri)
            val art = retriever.embeddedPicture ?: return null
            BitmapFactory.decodeByteArray(art, 0, art.size)
        } catch (_: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun saveToDisk(key: String, bitmap: Bitmap, enforceBudget: Boolean = true) {
        try {
            val tmp = File(diskDir, "$key.tmp")
            val dest = File(diskDir, "$key.jpg")
            FileOutputStream(tmp).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
            }
            if (!tmp.renameTo(dest)) {
                tmp.delete()
            }
            if (enforceBudget) {
                enforceDiskBudget()
            }
        } catch (_: Exception) {
            // Disk cache is best-effort; ignore storage pressure.
        }
    }

    private fun enforceDiskBudget() {
        val files = diskDir.listFiles() ?: return
        var total = files.sumOf { it.length() }
        if (total <= MAX_DISK_BYTES) return
        val oldestFirst = files.sortedBy { it.lastModified() }
        for (file in oldestFirst) {
            if (total <= MAX_DISK_BYTES * 3 / 4) break
            val len = file.length()
            if (file.delete()) total -= len
        }
    }

    companion object {
        private const val THUMB_W = 320
        private const val THUMB_H = 200
        private const val COLLAGE_W = 480
        private const val COLLAGE_H = 300
        private const val MAX_DISK_BYTES = 128L * 1024L * 1024L

        @Volatile
        private var instance: ThumbnailCache? = null

        fun get(context: Context): ThumbnailCache =
            instance ?: synchronized(this) {
                instance ?: ThumbnailCache(context).also { instance = it }
            }
    }
}
