package com.hesaidshesaid.core

import kotlin.math.abs

/**
 * Extracts normalized peak waveform buckets from 16-bit PCM samples in a single O(N) pass.
 */
object AudioWaveformExtractor {
    private const val MIN_BAR_HEIGHT = 0.05f
    private const val FULL_SCALE = 32768f

    fun extractPeaks(samples: ShortArray, bucketCount: Int = 64): FloatArray {
        require(bucketCount > 0) { "bucketCount must be positive, got $bucketCount" }
        if (samples.isEmpty()) {
            return FloatArray(bucketCount) { MIN_BAR_HEIGHT }
        }

        val peaks = FloatArray(bucketCount)
        val total = samples.size
        for (bucket in 0 until bucketCount) {
            val start = ((bucket.toLong() * total) / bucketCount).toInt()
            val rawEnd = (((bucket + 1).toLong() * total) / bucketCount).toInt()
            val end = rawEnd.coerceAtLeast(start + 1).coerceAtMost(total)

            var maxAbs = 0
            for (i in start until end) {
                val absVal = abs(samples[i].toInt())
                if (absVal > maxAbs) {
                    maxAbs = absVal
                }
            }
            peaks[bucket] = (maxAbs.toFloat() / FULL_SCALE).coerceIn(MIN_BAR_HEIGHT, 1.0f)
        }
        return peaks
    }
}
