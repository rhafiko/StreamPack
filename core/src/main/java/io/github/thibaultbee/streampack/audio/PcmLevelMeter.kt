package io.github.thibaultbee.streampack.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/** Levels in dBFS, with -120 as the silence floor. */
data class AudioLevels(val left: Double, val right: Double, val peakLeft: Double, val peakRight: Double)

/** Accumulates PCM16 without changing the encoder buffer position or bytes. */
internal class PcmLevelMeter(intervalMs: Int) {
    private val intervalNanos = intervalMs.coerceIn(30, 1000).toLong() * 1_000_000L
    private var windowStart: Long? = null
    private var count = 0L
    private var sumL = 0.0
    private var sumR = 0.0
    private var peakL = 0.0
    private var peakR = 0.0

    fun offer(buffer: ByteBuffer, size: Int, channels: Int, blocked: Boolean, now: Long): AudioLevels? {
        val start = windowStart ?: now.also { windowStart = it }
        if (blocked || channels !in 1..2) {
            // Never report samples from a muted or unverified route.
            clear()
        } else {
            val frameBytes = channels * 2
            val limit = size.coerceIn(0, buffer.capacity())
            val input = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN)
            input.clear()
            input.limit(limit - (limit % frameBytes))
            while (input.remaining() >= frameBytes) {
                val left = input.short / 32768.0
                val right = if (channels == 2) input.short / 32768.0 else left
                sumL += left * left
                sumR += right * right
                peakL = maxOf(peakL, abs(left))
                peakR = maxOf(peakR, abs(right))
                count++
            }
        }
        if (now - start < intervalNanos) return null
        val result = if (count == 0L) AudioLevels(-120.0,-120.0,-120.0,-120.0) else AudioLevels(
            db(sqrt(sumL / count)), db(sqrt(sumR / count)), db(peakL), db(peakR)
        )
        windowStart = now
        clear()
        return result
    }

    fun reset() {
        windowStart = null
        clear()
    }

    private fun clear() {
        count = 0
        sumL = 0.0
        sumR = 0.0
        peakL = 0.0
        peakR = 0.0
    }

    private fun db(amplitude: Double) = if (amplitude <= 0) -120.0
        else (20.0 * log10(amplitude)).coerceIn(-120.0, 0.0)
}
