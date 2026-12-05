package io.arcorescan

import com.google.ar.core.exceptions.NotYetAvailableException
import org.junit.Assert.*
import org.junit.Test

class FrameImagesTest {
    private fun missing(): Long = throw NotYetAvailableException()

    @Test fun rgbSurvivesDepthWarmupAndDenseArrivesIndependently() {
        val waits = mutableListOf<String>()
        val warmup = readFrameImages({ 137L }, ::missing, ::missing, ::missing, waits::add)
        assertEquals(FrameImages(137L, null, null, null), warmup)
        assertEquals(listOf("raw", "confidence", "dense"), waits)
        val dense = readFrameImages({ 147L }, ::missing, ::missing, { 530L }, waits::add)
        assertEquals(FrameImages(147L, null, null, 530L), dense)
    }

    @Test fun preservesIndependentSourceTimestamps() {
        val frame = readFrameImages({ 11L }, { 220L }, { 225L }, ::missing) { }
        assertEquals(FrameImages(11L, 220L, 225L, null), frame)
    }

    @Test fun missingRgbDoesNotCreateAFrame() {
        val waits = mutableListOf<String>()
        assertNull(readFrameImages(::missing, { error("unexpected") }, ::missing, ::missing, waits::add))
        assertEquals(listOf("RGB"), waits)
    }
}
