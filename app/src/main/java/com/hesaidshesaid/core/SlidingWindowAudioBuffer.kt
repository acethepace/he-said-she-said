package com.hesaidshesaid.core

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Snapshot of lightweight buffer occupancy statistics.
 */
data class BufferStats(
    val currentSamples: Int,
    val capacitySamples: Int,
    val totalSamplesWritten: Long,
    val isFull: Boolean,
    val fillRatio: Float
)

/**
 * Lock-protected, pre-allocated circular ring buffer implementing a rolling sliding window
 * over 16-bit PCM audio samples.
 *
 * Design highlights:
 * - Zero heap allocations during steady-state [write] calls (backed by a single pre-allocated [ShortArray]).
 * - O(N) bulk native copies via [System.arraycopy] (at most 2 arraycopy calls per write or snapshot).
 * - Thread-safe concurrent recording ([write]) and saving ([snapshot] / [snapshotLast]).
 */
class SlidingWindowAudioBuffer(
    val capacitySamples: Int
) {
    init {
        require(capacitySamples > 0) {
            "capacitySamples must be positive, got $capacitySamples"
        }
    }

    private val buffer = ShortArray(capacitySamples)
    private val lock = Any()

    private var writePos: Int = 0
    private var size: Int = 0
    private var totalSamplesWritten: Long = 0L

    /**
     * Appends [length] samples from [samples] starting at [offset] into the rolling window.
     * When capacity is exceeded, the oldest samples are deterministically overwritten.
     */
    fun write(samples: ShortArray, offset: Int = 0, length: Int = samples.size) {
        require(offset >= 0) { "offset must be non-negative, got $offset" }
        require(length >= 0) { "length must be non-negative, got $length" }
        require(offset <= samples.size - length) {
            "Range [$offset, ${offset.toLong() + length}) out of bounds for array size ${samples.size}"
        }
        if (length == 0) return

        synchronized(lock) {
            totalSamplesWritten += length.toLong()

            if (length >= capacitySamples) {
                // Only the final capacitySamples survive in the sliding window.
                val startOffset = offset + (length - capacitySamples)
                System.arraycopy(samples, startOffset, buffer, 0, capacitySamples)
                writePos = 0
                size = capacitySamples
                return
            }

            val firstPart = minOf(length, capacitySamples - writePos)
            System.arraycopy(samples, offset, buffer, writePos, firstPart)

            val remaining = length - firstPart
            if (remaining > 0) {
                System.arraycopy(samples, offset + firstPart, buffer, 0, remaining)
            }

            writePos = (writePos + length) % capacitySamples
            size = minOf(capacitySamples, size + length)
        }
    }

    /**
     * Atomically extracts all currently buffered samples in chronological order (oldest -> newest).
     */
    fun snapshot(): ShortArray {
        synchronized(lock) {
            if (size == 0) return ShortArray(0)
            val output = ShortArray(size)
            copyTailLocked(output, size)
            return output
        }
    }

    /**
     * Atomically extracts up to [maxSamples] most recent samples in chronological order.
     */
    fun snapshotLast(maxSamples: Int): ShortArray {
        require(maxSamples >= 0) { "maxSamples must be non-negative, got $maxSamples" }
        synchronized(lock) {
            val count = minOf(size, maxSamples)
            if (count == 0) return ShortArray(0)
            val output = ShortArray(count)
            copyTailLocked(output, count)
            return output
        }
    }

    /**
     * Resets the logical window position and sample count without releasing the pre-allocated array.
     */
    fun clear() {
        synchronized(lock) {
            writePos = 0
            size = 0
        }
    }

    fun currentSize(): Int = synchronized(lock) { size }

    fun totalWritten(): Long = synchronized(lock) { totalSamplesWritten }

    fun isFull(): Boolean = synchronized(lock) { size == capacitySamples }

    fun fillRatio(): Float = synchronized(lock) { size.toFloat() / capacitySamples.toFloat() }

    fun stats(): BufferStats = synchronized(lock) {
        BufferStats(
            currentSamples = size,
            capacitySamples = capacitySamples,
            totalSamplesWritten = totalSamplesWritten,
            isFull = size == capacitySamples,
            fillRatio = size.toFloat() / capacitySamples.toFloat()
        )
    }

    private fun copyTailLocked(destination: ShortArray, count: Int) {
        // Because count <= size <= capacitySamples, (writePos - count + capacitySamples) is always >= 0.
        val startIdx = (writePos - count + capacitySamples) % capacitySamples
        val firstPart = minOf(count, capacitySamples - startIdx)
        System.arraycopy(buffer, startIdx, destination, 0, firstPart)

        val remaining = count - firstPart
        if (remaining > 0) {
            System.arraycopy(buffer, 0, destination, firstPart, remaining)
        }
    }
}

/**
 * Signal level metrics computed without integer overflow on [Short.MIN_VALUE].
 */
object AudioSignalMetrics {
    data class Metrics(
        val rmsNormalized: Float,
        val peakNormalized: Float
    )

    private const val FULL_SCALE = 32768.0

    fun compute(samples: ShortArray, offset: Int = 0, length: Int = samples.size): Metrics {
        require(offset >= 0) { "offset must be non-negative, got $offset" }
        require(length >= 0) { "length must be non-negative, got $length" }
        require(offset <= samples.size - length) {
            "Range [$offset, ${offset.toLong() + length}) out of bounds for array size ${samples.size}"
        }
        if (length == 0) return Metrics(0f, 0f)

        var sumSquares = 0.0
        var maxAbs = 0
        val end = offset + length
        for (i in offset until end) {
            // Promote to Int before abs() so Short.MIN_VALUE (-32768) does not overflow.
            val sampleInt = samples[i].toInt()
            sumSquares += sampleInt.toDouble() * sampleInt.toDouble()
            val absVal = abs(sampleInt)
            if (absVal > maxAbs) {
                maxAbs = absVal
            }
        }

        val rms = (sqrt(sumSquares / length.toDouble()) / FULL_SCALE).toFloat().coerceIn(0f, 1f)
        val peak = (maxAbs.toDouble() / FULL_SCALE).toFloat().coerceIn(0f, 1f)
        return Metrics(rmsNormalized = rms, peakNormalized = peak)
    }
}
