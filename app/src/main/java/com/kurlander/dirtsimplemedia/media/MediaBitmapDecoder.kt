package com.kurlander.dirtsimplemedia.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import android.util.Log
import android.util.Size

/**
 * Multi-stage offline bitmap decoder for still images and video thumbnails.
 *
 * Keeps the fast primary Android path first (zero overhead on standard media), and falls back
 * gracefully for modern iPhone HDR formats:
 * - iOS 18+ 24 MP HEIC with ISO 21496-1 gain maps (tmap/heix) via ImageDecoder sample-size,
 *   BitmapFactory + EXIF orientation, and MediaStore loadThumbnail fallbacks.
 * - Dolby Vision Profile 8.4 .MOV videos via separated MediaMetadataRetriever attempts and a
 *   MediaExtractor + MediaCodec fallback targeting the compatible video/hevc base layer.
 */
object MediaBitmapDecoder {
    private const val TAG = "MediaBitmapDecoder"
    private const val YCBCR_P010_FORMAT = 54 // ImageFormat.YCBCR_P010 (API 33+)
    private const val CODEC_DECODE_TIMEOUT_MS = 3_000L
    private const val MAX_INPUT_PACKETS = 45
    private const val MAX_DEQUEUE_ATTEMPTS = 90

    fun decodeImage(
        context: Context,
        uri: Uri,
        maxW: Int,
        maxH: Int,
        requireSoftware: Boolean,
        signal: CancellationSignal? = null,
        preferLoadThumbnail: Boolean = false
    ): Bitmap? {
        val resolver = context.contentResolver
        val safeMaxW = maxW.coerceAtLeast(1)
        val safeMaxH = maxH.coerceAtLeast(1)

        // Stage 0 (thumbnails only): MediaStore loadThumbnail reads embedded EXIF/HEIC thumbnails
        // directly — 5-10x faster and far lighter on RAM than full 12-24 MP HEVC decoding.
        if (preferLoadThumbnail) {
            try {
                val thumb = resolver.loadThumbnail(uri, Size(safeMaxW, safeMaxH), signal)
                return downscaleIfNeeded(ensureSoftwareIfRequired(thumb, requireSoftware), safeMaxW, safeMaxH)
            } catch (_: Exception) {
                // Fall through to full ImageDecoder / BitmapFactory pipeline (e.g. SAF URIs).
            }
            if (signal?.isCanceled == true) return null
        }

        // Stage 1: Fast primary ImageDecoder (low-RAM + partial-image tolerant).
        try {
            val source = ImageDecoder.createSource(resolver, uri)
            val bmp = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = if (requireSoftware) {
                    ImageDecoder.ALLOCATOR_SOFTWARE
                } else {
                    ImageDecoder.ALLOCATOR_DEFAULT
                }
                decoder.memorySizePolicy = ImageDecoder.MEMORY_POLICY_LOW_RAM
                decoder.setOnPartialImageListener { true }
                val (tw, th) = computeTargetSize(info.size.width, info.size.height, safeMaxW, safeMaxH)
                decoder.setTargetSize(tw, th)
            }
            return ensureSoftwareIfRequired(bmp, requireSoftware)
        } catch (e: Exception) {
            Log.w(TAG, "ImageDecoder stage 1 failed for $uri: ${e.javaClass.simpleName}: ${e.message}")
        }

        if (signal?.isCanceled == true) return null

        // Stage 2: ImageDecoder with default allocator + power-of-2 sample size (avoids
        // ALLOCATOR_SOFTWARE and fractional setTargetSize failures on tiled heix/tmap HEIC).
        try {
            val source = ImageDecoder.createSource(resolver, uri)
            val bmp = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_DEFAULT
                decoder.setOnPartialImageListener { true }
                val sample = computePowerOfTwoSampleSize(info.size.width, info.size.height, safeMaxW, safeMaxH)
                if (sample > 1) {
                    decoder.setTargetSampleSize(sample)
                }
            }
            val prepared = ensureSoftwareIfRequired(bmp, requireSoftware)
            return downscaleIfNeeded(prepared, safeMaxW, safeMaxH)
        } catch (e: Exception) {
            Log.w(TAG, "ImageDecoder stage 2 failed for $uri: ${e.javaClass.simpleName}: ${e.message}")
        }

        if (signal?.isCanceled == true) return null

        // Stage 3: BitmapFactory + EXIF orientation (bypasses ImageDecoder's HDR gain-map pipeline).
        try {
            decodeViaBitmapFactory(context, uri, safeMaxW, safeMaxH)?.let { return it }
        } catch (e: Exception) {
            Log.w(TAG, "BitmapFactory stage 3 failed for $uri: ${e.javaClass.simpleName}: ${e.message}")
        }

        if (signal?.isCanceled == true) return null

        // Stage 4: MediaStore loadThumbnail rescue (skipped if already attempted in Stage 0).
        if (!preferLoadThumbnail) {
            try {
                val thumb = resolver.loadThumbnail(uri, Size(safeMaxW, safeMaxH), signal)
                return ensureSoftwareIfRequired(thumb, requireSoftware)
            } catch (e: Exception) {
                Log.w(TAG, "loadThumbnail stage 4 failed for $uri: ${e.javaClass.simpleName}: ${e.message}")
            }
        }

        return null
    }

    fun decodeVideoThumbnail(
        context: Context,
        uri: Uri,
        thumbW: Int,
        thumbH: Int,
        signal: CancellationSignal? = null
    ): Bitmap? {
        val safeW = thumbW.coerceAtLeast(1)
        val safeH = thumbH.coerceAtLeast(1)

        // Stage 1: Fast primary MediaStore thumbnail.
        try {
            val thumb = context.contentResolver.loadThumbnail(uri, Size(safeW, safeH), signal)
            return ensureSoftwareIfRequired(thumb, requireSoftware = true)
        } catch (_: Exception) {
            // Fall through for SAF URIs or HDR/Dolby Vision videos unsupported by MediaProvider.
        }

        if (signal?.isCanceled == true) return null

        // Stage 2: MediaMetadataRetriever with independent try blocks so a failure in
        // getScaledFrameAtTime does not prevent trying ARGB_8888 BitmapParams or getFrameAtTime.
        decodeViaMediaMetadataRetriever(context, uri, safeW, safeH)?.let { return it }

        if (signal?.isCanceled == true) return null

        // Stage 3: MediaExtractor + MediaCodec targeting the compatible video/hevc base layer
        // (rescues iPhone Dolby Vision Profile 8.4 .MOV files that MediaMetadataRetriever rejects).
        return try {
            decodeVideoKeyframeViaCodec(context, uri, safeW, safeH, signal)
        } catch (e: Exception) {
            Log.w(TAG, "MediaCodec keyframe fallback failed for $uri: ${e.javaClass.simpleName}: ${e.message}")
            null
        }
    }

    private fun decodeViaBitmapFactory(
        context: Context,
        uri: Uri,
        maxW: Int,
        maxH: Int
    ): Bitmap? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, bounds)
        } ?: return null

        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = computePowerOfTwoSampleSize(bounds.outWidth, bounds.outHeight, maxW, maxH)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = resolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOpts)
        } ?: return null

        val orientation = readExifOrientation(context, uri)
        val oriented = applyExifOrientation(raw, orientation)
        return downscaleIfNeeded(oriented, maxW, maxH)
    }

    private fun readExifOrientation(context: Context, uri: Uri): Int = try {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            ExifInterface(stream).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        } ?: ExifInterface.ORIENTATION_NORMAL
    } catch (_: Exception) {
        ExifInterface.ORIENTATION_NORMAL
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                matrix.setRotate(180f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(270f)
            else -> return bitmap
        }
        return try {
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (rotated !== bitmap) bitmap.recycle()
            rotated
        } catch (_: Exception) {
            bitmap
        }
    }

    private fun decodeViaMediaMetadataRetriever(
        context: Context,
        uri: Uri,
        thumbW: Int,
        thumbH: Int
    ): Bitmap? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            try {
                retriever.getScaledFrameAtTime(
                    1_000_000L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    thumbW,
                    thumbH
                )?.let { return ensureSoftwareIfRequired(it, requireSoftware = true) }
            } catch (_: Exception) {
            }

            if (Build.VERSION.SDK_INT >= 30) {
                try {
                    val params = MediaMetadataRetriever.BitmapParams().apply {
                        preferredConfig = Bitmap.Config.ARGB_8888
                    }
                    retriever.getScaledFrameAtTime(
                        1_000_000L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        thumbW,
                        thumbH,
                        params
                    )?.let { return ensureSoftwareIfRequired(it, requireSoftware = true) }
                } catch (_: Exception) {
                }
            }

            try {
                val frame = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: retriever.frameAtTime
                frame?.let {
                    downscaleIfNeeded(ensureSoftwareIfRequired(it, requireSoftware = true), thumbW, thumbH)
                }
            } catch (_: Exception) {
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun decodeVideoKeyframeViaCodec(
        context: Context,
        uri: Uri,
        thumbW: Int,
        thumbH: Int,
        signal: CancellationSignal?
    ): Bitmap? {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(context, uri, null)
            var trackIndex = -1
            var trackFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) {
                    trackIndex = i
                    trackFormat = fmt
                    break
                }
            }
            if (trackIndex < 0 || trackFormat == null) return null

            val rawMime = trackFormat.getString(MediaFormat.KEY_MIME).orEmpty()
            val targetMime = fallbackVideoMime(rawMime)
            val width = if (trackFormat.containsKey(MediaFormat.KEY_WIDTH)) {
                trackFormat.getInteger(MediaFormat.KEY_WIDTH)
            } else 1920
            val height = if (trackFormat.containsKey(MediaFormat.KEY_HEIGHT)) {
                trackFormat.getInteger(MediaFormat.KEY_HEIGHT)
            } else 1080
            val rotation = if (trackFormat.containsKey(MediaFormat.KEY_ROTATION)) {
                trackFormat.getInteger(MediaFormat.KEY_ROTATION)
            } else 0

            // Build a clean MediaFormat so Dolby Vision KEY_PROFILE (256), KEY_LEVEL, and csd-2
            // never cause HEVC decoders to reject configuration. Let the decoder select its native
            // 8-bit YUV_420_888 or 10-bit YCBCR_P010 output format from csd-0.
            val cleanFormat = MediaFormat.createVideoFormat(targetMime, width, height)
            for (csdKey in listOf("csd-0", "csd-1")) {
                if (trackFormat.containsKey(csdKey)) {
                    trackFormat.getByteBuffer(csdKey)?.let { buf ->
                        val copy = buf.duplicate()
                        copy.rewind()
                        cleanFormat.setByteBuffer(csdKey, copy)
                    }
                }
            }
            if (trackFormat.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
                cleanFormat.setInteger(
                    MediaFormat.KEY_MAX_INPUT_SIZE,
                    trackFormat.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
                )
            }

            extractor.selectTrack(trackIndex)

            // Prefer software decoder first for 10-bit / Dolby Vision fallback to avoid hardware
            // decoder rejections without a Surface, then fall back to hardware/default decoders.
            val candidateCodecs = findDecoderNames(targetMime)
            for (codecName in candidateCodecs) {
                if (signal?.isCanceled == true) return null
                // Rewind csd buffers for each candidate codec attempt.
                for (csdKey in listOf("csd-0", "csd-1")) {
                    if (cleanFormat.containsKey(csdKey)) {
                        cleanFormat.getByteBuffer(csdKey)?.rewind()
                    }
                }
                extractor.seekTo(1_000_000L, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                val decoded = decodeSingleFrameWithCodec(
                    extractor = extractor,
                    format = cleanFormat,
                    codecName = codecName,
                    rotation = rotation,
                    thumbW = thumbW,
                    thumbH = thumbH,
                    signal = signal
                )
                if (decoded != null) return decoded
            }
            return null
        } finally {
            try {
                extractor.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun findDecoderNames(mime: String): List<String?> {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        val software = mutableListOf<String>()
        val hardware = mutableListOf<String>()
        for (info in list) {
            if (info.isEncoder) continue
            if (!info.supportedTypes.any { it.equals(mime, ignoreCase = true) }) continue
            val name = info.name
            val isSw = if (Build.VERSION.SDK_INT >= 29) {
                info.isSoftwareOnly
            } else {
                name.startsWith("OMX.google.", ignoreCase = true) ||
                    name.startsWith("c2.android.", ignoreCase = true)
            }
            if (isSw) software.add(name) else hardware.add(name)
        }
        // Try software decoder first (guaranteed YUV ByteBuffer/Image output for 10-bit HEVC),
        // then hardware decoders, then default createDecoderByType (null).
        val ordered = mutableListOf<String?>()
        ordered.addAll(software)
        ordered.addAll(hardware)
        if (ordered.isEmpty()) ordered.add(null)
        return ordered.take(3)
    }

    private fun decodeSingleFrameWithCodec(
        extractor: MediaExtractor,
        format: MediaFormat,
        codecName: String?,
        rotation: Int,
        thumbW: Int,
        thumbH: Int,
        signal: CancellationSignal?
    ): Bitmap? {
        var codec: MediaCodec? = null
        return try {
            codec = if (codecName != null) {
                MediaCodec.createByCodecName(codecName)
            } else {
                MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            }
            codec.configure(format, null, null, 0)
            codec.start()

            val bufferInfo = MediaCodec.BufferInfo()
            var inputDone = false
            var packetsSent = 0
            var attempts = 0
            val deadlineMs = SystemClock.elapsedRealtime() + CODEC_DECODE_TIMEOUT_MS

            while (attempts < MAX_DEQUEUE_ATTEMPTS && SystemClock.elapsedRealtime() < deadlineMs) {
                if (signal?.isCanceled == true) return null
                attempts++

                if (!inputDone) {
                    val inIdx = codec.dequeueInputBuffer(20_000L)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null && packetsSent < MAX_INPUT_PACKETS) {
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                val pts = extractor.sampleTime.coerceAtLeast(0L)
                                val flags = if ((extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
                                    MediaCodec.BUFFER_FLAG_KEY_FRAME
                                } else {
                                    0
                                }
                                codec.queueInputBuffer(inIdx, 0, sampleSize, pts, flags)
                                extractor.advance()
                                packetsSent++
                            }
                        } else {
                            codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 25_000L)
                if (outIdx >= 0) {
                    val hasData = bufferInfo.size > 0
                    val bitmap = if (hasData) {
                        val image = try {
                            codec.getOutputImage(outIdx)
                        } catch (_: Exception) {
                            null
                        }
                        try {
                            image?.let { yuvImageToScaledBitmap(it, thumbW, thumbH, rotation) }
                        } finally {
                            image?.close()
                        }
                    } else null
                    codec.releaseOutputBuffer(outIdx, false)
                    if (bitmap != null) return bitmap
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                }
            }
            null
        } catch (e: Exception) {
            Log.w(TAG, "Codec $codecName failed keyframe decode: ${e.javaClass.simpleName}: ${e.message}")
            null
        } finally {
            try {
                codec?.stop()
            } catch (_: Exception) {
            }
            try {
                codec?.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun yuvImageToScaledBitmap(
        image: Image,
        maxW: Int,
        maxH: Int,
        rotationDegrees: Int
    ): Bitmap? {
        val fmt = image.format
        val is10BitP010 = fmt == YCBCR_P010_FORMAT
        if (fmt != ImageFormat.YUV_420_888 && !is10BitP010) return null
        val planes = image.planes
        if (planes.size < 3) return null

        val crop = image.cropRect
        val srcW = crop.width().coerceAtLeast(1)
        val srcH = crop.height().coerceAtLeast(1)
        val swapDims = rotationDegrees == 90 || rotationDegrees == 270
        val (rawOutW, rawOutH) = if (swapDims) {
            computeTargetSize(srcH, srcW, maxW, maxH)
        } else {
            computeTargetSize(srcW, srcH, maxW, maxH)
        }
        val unrotatedW = if (swapDims) rawOutH else rawOutW
        val unrotatedH = if (swapDims) rawOutW else rawOutH

        val yPlane = planes[0]
        val uPlane = planes[1]
        val vPlane = planes[2]
        val yBuf = yPlane.buffer
        val uBuf = uPlane.buffer
        val vBuf = vPlane.buffer
        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride
        val uRowStride = uPlane.rowStride
        val uPixelStride = uPlane.pixelStride
        val vRowStride = vPlane.rowStride
        val vPixelStride = vPlane.pixelStride
        val yLimit = yBuf.limit()
        val uLimit = uBuf.limit()
        val vLimit = vBuf.limit()

        val pixels = IntArray(unrotatedW * unrotatedH)
        for (dy in 0 until unrotatedH) {
            val sy = crop.top + ((dy.toLong() * srcH) / unrotatedH).toInt().coerceIn(0, srcH - 1)
            val uvRow = sy / 2
            val yRowOffset = sy * yRowStride
            val uRowOffset = uvRow * uRowStride
            val vRowOffset = uvRow * vRowStride
            val dstRowOffset = dy * unrotatedW

            for (dx in 0 until unrotatedW) {
                val sx = crop.left + ((dx.toLong() * srcW) / unrotatedW).toInt().coerceIn(0, srcW - 1)
                val uvCol = sx / 2
                val yIdx = yRowOffset + sx * yPixelStride
                val uIdx = uRowOffset + uvCol * uPixelStride
                val vIdx = vRowOffset + uvCol * vPixelStride

                val yVal = if (is10BitP010) {
                    if (yIdx + 1 < yLimit) yBuf.get(yIdx + 1).toInt() and 0xFF else 16
                } else {
                    if (yIdx < yLimit) yBuf.get(yIdx).toInt() and 0xFF else 16
                }
                val uVal = if (is10BitP010) {
                    if (uIdx + 1 < uLimit) uBuf.get(uIdx + 1).toInt() and 0xFF else 128
                } else {
                    if (uIdx < uLimit) uBuf.get(uIdx).toInt() and 0xFF else 128
                }
                val vVal = if (is10BitP010) {
                    if (vIdx + 1 < vLimit) vBuf.get(vIdx + 1).toInt() and 0xFF else 128
                } else {
                    if (vIdx < vLimit) vBuf.get(vIdx).toInt() and 0xFF else 128
                }
                pixels[dstRowOffset + dx] = yuvToArgb(yVal, uVal, vVal)
            }
        }

        val bitmap = Bitmap.createBitmap(pixels, unrotatedW, unrotatedH, Bitmap.Config.ARGB_8888)
        val normRot = ((rotationDegrees % 360) + 360) % 360
        if (normRot == 0) return bitmap

        val matrix = Matrix().apply { setRotate(normRot.toFloat()) }
        return try {
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (rotated !== bitmap) bitmap.recycle()
            rotated
        } catch (_: Exception) {
            bitmap
        }
    }

    private fun ensureSoftwareIfRequired(bitmap: Bitmap, requireSoftware: Boolean): Bitmap {
        if (!requireSoftware) return bitmap
        if (bitmap.config != Bitmap.Config.HARDWARE) return bitmap
        val copy = bitmap.copy(Bitmap.Config.ARGB_8888, false)
        if (copy != null) {
            bitmap.recycle()
            return copy
        }
        return bitmap
    }

    private fun downscaleIfNeeded(bitmap: Bitmap, maxW: Int, maxH: Int): Bitmap {
        if (bitmap.width <= maxW && bitmap.height <= maxH) return bitmap
        val (tw, th) = computeTargetSize(bitmap.width, bitmap.height, maxW, maxH)
        if (tw == bitmap.width && th == bitmap.height) return bitmap
        return try {
            val scaled = Bitmap.createScaledBitmap(bitmap, tw, th, true)
            if (scaled !== bitmap) bitmap.recycle()
            scaled
        } catch (_: Exception) {
            bitmap
        }
    }

    /** Pure JVM helper: target dimensions fitting within [maxW] x [maxH] while preserving aspect ratio. */
    fun computeTargetSize(srcW: Int, srcH: Int, maxW: Int, maxH: Int): Pair<Int, Int> {
        val w = srcW.coerceAtLeast(1)
        val h = srcH.coerceAtLeast(1)
        val limitW = maxW.coerceAtLeast(1)
        val limitH = maxH.coerceAtLeast(1)
        val scale = maxOf(w.toFloat() / limitW, h.toFloat() / limitH, 1f)
        return (w / scale).toInt().coerceAtLeast(1) to (h / scale).toInt().coerceAtLeast(1)
    }

    /** Pure JVM helper: largest power-of-two sample size keeping decoded dimensions >= target. */
    fun computePowerOfTwoSampleSize(srcW: Int, srcH: Int, reqW: Int, reqH: Int): Int {
        val w = srcW.coerceAtLeast(1)
        val h = srcH.coerceAtLeast(1)
        val targetW = reqW.coerceAtLeast(1)
        val targetH = reqH.coerceAtLeast(1)
        var sample = 1
        while ((w / (sample * 2)) >= targetW && (h / (sample * 2)) >= targetH) {
            sample *= 2
        }
        return sample
    }

    /** Pure JVM helper: maps Dolby Vision tracks to the compatible HEVC base layer for decoding. */
    fun fallbackVideoMime(mime: String): String =
        if (mime.equals(MediaFormat.MIMETYPE_VIDEO_DOLBY_VISION, ignoreCase = true)) {
            MediaFormat.MIMETYPE_VIDEO_HEVC
        } else {
            mime
        }

    /**
     * Pure JVM helper: chooses (columns, rows) for a composite folder thumbnail of up to 12 items.
     */
    fun computeCollageGrid(itemCount: Int): Pair<Int, Int> = when {
        itemCount <= 1 -> 1 to 1
        itemCount == 2 -> 2 to 1
        itemCount <= 4 -> 2 to 2
        itemCount <= 6 -> 3 to 2
        itemCount <= 9 -> 3 to 3
        else -> 4 to 3
    }

    /**
     * Pure JVM helper: chooses a bounded background pre-cache worker count based on CPU cores
     * and device RAM so at least half the CPU and ample RAM remain free for UI and playback.
     */
    fun computePrecacheWorkerCount(cpuCores: Int, totalRamMb: Long): Int {
        val byCpu = (cpuCores / 2).coerceIn(1, 3)
        val byRam = when {
            totalRamMb <= 0L -> 2
            totalRamMb <= 1536L -> 1
            totalRamMb <= 2600L -> 2
            else -> 3
        }
        return minOf(byCpu, byRam).coerceAtLeast(1)
    }

    /** Pure JVM helper: BT.601/limited-range YUV (8-bit) to packed ARGB_8888 pixel. */
    fun yuvToArgb(y8: Int, u8: Int, v8: Int): Int {
        val c = (y8 - 16).coerceAtLeast(0)
        val d = u8 - 128
        val e = v8 - 128
        val r = ((298 * c + 409 * e + 128) shr 8).coerceIn(0, 255)
        val g = ((298 * c - 100 * d - 208 * e + 128) shr 8).coerceIn(0, 255)
        val b = ((298 * c + 516 * d + 128) shr 8).coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }
}
