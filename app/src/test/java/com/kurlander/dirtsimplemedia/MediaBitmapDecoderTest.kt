package com.kurlander.dirtsimplemedia

import com.kurlander.dirtsimplemedia.media.MediaBitmapDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaBitmapDecoderTest {

    @Test
    fun computeTargetSize_scales24MpHeicIntoThumbnailPreservingAspect() {
        val (w, h) = MediaBitmapDecoder.computeTargetSize(5712, 4284, 320, 200)
        assertEquals(266, w)
        assertEquals(200, h)
    }

    @Test
    fun computeTargetSize_doesNotUpscaleSmallImage() {
        val (w, h) = MediaBitmapDecoder.computeTargetSize(160, 120, 320, 200)
        assertEquals(160, w)
        assertEquals(120, h)
    }

    @Test
    fun computeTargetSize_handlesPortraitAndInvalidDimsSafely() {
        val (w, h) = MediaBitmapDecoder.computeTargetSize(3024, 4032, 1280, 800)
        assertEquals(600, w)
        assertEquals(800, h)

        val (minW, minH) = MediaBitmapDecoder.computeTargetSize(0, -5, 320, 200)
        assertEquals(1, minW)
        assertEquals(1, minH)
    }

    @Test
    fun computePowerOfTwoSampleSize_boundsLarge24MpDecodeMemory() {
        assertEquals(16, MediaBitmapDecoder.computePowerOfTwoSampleSize(5712, 4284, 320, 200))
        assertEquals(4, MediaBitmapDecoder.computePowerOfTwoSampleSize(5712, 4284, 1280, 800))
        assertEquals(1, MediaBitmapDecoder.computePowerOfTwoSampleSize(640, 480, 1280, 800))
    }

    @Test
    fun fallbackVideoMime_mapsDolbyVisionToHevcBaseLayer() {
        assertEquals("video/hevc", MediaBitmapDecoder.fallbackVideoMime("video/dolby-vision"))
        assertEquals("video/hevc", MediaBitmapDecoder.fallbackVideoMime("VIDEO/DOLBY-VISION"))
        assertEquals("video/hevc", MediaBitmapDecoder.fallbackVideoMime("video/hevc"))
        assertEquals("video/avc", MediaBitmapDecoder.fallbackVideoMime("video/avc"))
    }

    @Test
    fun yuvToArgb_convertsBlackWhiteAndChromaWithinValidRange() {
        val black = MediaBitmapDecoder.yuvToArgb(16, 128, 128)
        assertEquals(0xFF000000.toInt(), black)

        val white = MediaBitmapDecoder.yuvToArgb(235, 128, 128)
        assertEquals(0xFFFFFFFF.toInt(), white)

        val reddish = MediaBitmapDecoder.yuvToArgb(81, 90, 240)
        val r = (reddish ushr 16) and 0xFF
        val g = (reddish ushr 8) and 0xFF
        val b = reddish and 0xFF
        assertTrue("Expected red-dominant pixel, got ($r,$g,$b)", r > 200 && g < 30 && b < 30)
    }
}
