package com.kurlander.simplemedialauncher.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.Size
import android.widget.ImageView
import com.kurlander.simplemedialauncher.R
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * Bounded two-tier thumbnail cache (RAM LruCache + bounded disk cache) designed for 2 GB RAM devices.
 * Performs downsampled background decoding with per-view cancellation and graceful failure on corrupt media.
 */
class ThumbnailCache private constructor(context: Context) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newFixedThreadPool(2)
    private val diskDir = File(appContext.cacheDir, "media_thumbs").apply { mkdirs() }
    private val activeTasks = ConcurrentHashMap<Int, Pair<Future<*>, CancellationSignal>>()
    private val failedKeys = ConcurrentHashMap.newKeySet<String>()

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

    fun clearFailureCache() {
        failedKeys.clear()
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

    private fun decodeAndSave(entry: MediaEntry, key: String, signal: CancellationSignal): Bitmap? {
        val uri = Uri.parse(entry.contentUriString)
        val bitmap = when (entry.kind) {
            MediaKind.IMAGE -> decodeImageThumbnail(uri)
            MediaKind.VIDEO -> decodeVideoThumbnail(uri, signal)
            MediaKind.AUDIO -> decodeAudioThumbnail(uri)
        } ?: return null

        saveToDisk(key, bitmap)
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

    private fun decodeImageThumbnail(uri: Uri): Bitmap? = try {
        val source = ImageDecoder.createSource(appContext.contentResolver, uri)
        ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val srcW = info.size.width.coerceAtLeast(1)
            val srcH = info.size.height.coerceAtLeast(1)
            val scale = maxOf(srcW.toFloat() / THUMB_W, srcH.toFloat() / THUMB_H, 1f)
            decoder.setTargetSize((srcW / scale).toInt().coerceAtLeast(1), (srcH / scale).toInt().coerceAtLeast(1))
        }
    } catch (_: Exception) {
        null
    }

    private fun decodeVideoThumbnail(uri: Uri, signal: CancellationSignal): Bitmap? {
        try {
            return appContext.contentResolver.loadThumbnail(uri, Size(THUMB_W, THUMB_H), signal)
        } catch (_: Exception) {
            // Fall through to MediaMetadataRetriever for SAF or OEM providers without loadThumbnail support.
        }
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(appContext, uri)
            val frame = retriever.getScaledFrameAtTime(
                1_000_000L,
                MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                THUMB_W,
                THUMB_H
            ) ?: retriever.frameAtTime
            frame
        } catch (_: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun saveToDisk(key: String, bitmap: Bitmap) {
        try {
            val tmp = File(diskDir, "$key.tmp")
            val dest = File(diskDir, "$key.jpg")
            FileOutputStream(tmp).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 82, out)
            }
            if (!tmp.renameTo(dest)) {
                tmp.delete()
            }
            enforceDiskBudget()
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
        private const val MAX_DISK_BYTES = 48L * 1024L * 1024L

        @Volatile
        private var instance: ThumbnailCache? = null

        fun get(context: Context): ThumbnailCache =
            instance ?: synchronized(this) {
                instance ?: ThumbnailCache(context).also { instance = it }
            }
    }
}
