package io.github.thibaultbee.streampack.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class PcmLevelMeterTest {
    private fun pcm(vararg samples: Int) = ByteBuffer.allocateDirect(samples.size * 2)
        .order(ByteOrder.LITTLE_ENDIAN).apply { samples.forEach { putShort(it.toShort()) }; rewind() }

    @Test fun stereoChannelsRemainIndependent() {
        val source = pcm(32767, 0, -32768, 0)
        val meter = PcmLevelMeter(66)
        meter.offer(source, 8, 2, false, 0L)
        val levels = meter.offer(source, 8, 2, false, 66_000_000L)!!
        assertEquals(0.0, levels.peakLeft, 0.001)
        assertEquals(-120.0, levels.peakRight, 0.0)
        assertEquals(-120.0, levels.right, 0.0)
        assertEquals(0, source.position())
    }

    @Test fun monoDuplicatesMeasuredChannelAndThrottlesEvents() {
        val source = pcm(16384, -16384)
        val meter = PcmLevelMeter(66)
        assertNull(meter.offer(source, 4, 1, false, 0L))
        assertNull(meter.offer(source, 4, 1, false, 33_000_000L))
        val levels = meter.offer(source, 4, 1, false, 66_000_000L)!!
        assertEquals(-6.0206, levels.left, 0.001)
        assertEquals(levels.left, levels.right, 0.0)
    }

    @Test fun mutedOrBlockedFrameDoesNotLeakItsSamples() {
        val source = pcm(32767, 32767)
        val meter = PcmLevelMeter(66)
        meter.offer(source, 4, 2, false, 0L)
        val level = meter.offer(source, 4, 2, true, 66_000_000L)!!
        assertEquals(-120.0, level.peakLeft, 0.0)
        assertEquals(-120.0, level.peakRight, 0.0)
    }

    @Test fun handoffDiscardsPreviousCaptureWindow() {
        val meter = PcmLevelMeter(66)
        meter.offer(pcm(32767, 32767), 4, 2, false, 0L)
        meter.reset()
        assertNull(meter.offer(pcm(0, 0), 4, 2, false, 66_000_000L))
        val level = meter.offer(pcm(0, 0), 4, 2, false, 132_000_000L)!!
        assertEquals(-120.0, level.peakLeft, 0.0)
    }

    @Test fun incompleteFramesAreIgnoredAndOutputIsFinite() {
        val meter = PcmLevelMeter(50)
        val source = pcm(0, 0, 32767)
        meter.offer(source, 6, 2, false, 0L)
        val level = meter.offer(source, 6, 2, false, 50_000_000L)!!
        assertEquals(-120.0, level.peakLeft, 0.0)
        assertTrue(level.left.isFinite())
    }
}
