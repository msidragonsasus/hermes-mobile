package com.m57.hermescontrol.botscreen

import org.junit.Assert.assertEquals
import org.junit.Test

class BotScreenThumbnailTest {
    @Test
    fun largeFramesDecodeAtTheNearestSupportedPreviewSize() {
        assertEquals(4, thumbnailSampleSize(1920, 1080, 360, 192))
        assertEquals(2, thumbnailSampleSize(1920, 1080, 960, 540))
        assertEquals(4, thumbnailSampleSize(1920, 480, 400, 576))
        assertEquals(1, thumbnailSampleSize(300, 168, 360, 192))
        assertEquals(1, thumbnailSampleSize(1920, 1080, 0, 0))
    }
}
