package com.hesaidshesaid.core

/**
 * Immutable configuration for the rolling audio capture and sliding window buffer.
 */
data class AudioConfig(
    val sampleRateHz: Int = DEFAULT_SAMPLE_RATE_HZ,
    val windowDurationSeconds: Int = DEFAULT_WINDOW_DURATION_SECONDS,
    val channels: Int = DEFAULT_CHANNELS,
    val bitsPerSample: Int = DEFAULT_BITS_PER_SAMPLE
) {
    init {
        require(sampleRateHz > 0) { "sampleRateHz must be positive, got $sampleRateHz" }
        require(windowDurationSeconds > 0) {
            "windowDurationSeconds must be positive, got $windowDurationSeconds"
        }
        require(channels == 1 || channels == 2) {
            "channels must be 1 (mono) or 2 (stereo), got $channels"
        }
        require(bitsPerSample == 16) {
            "Only 16-bit PCM is supported, got $bitsPerSample"
        }
        val totalSamplesLong = sampleRateHz.toLong() * windowDurationSeconds.toLong() * channels.toLong()
        require(totalSamplesLong <= Int.MAX_VALUE) {
            "Window sample count exceeds Int.MAX_VALUE: $totalSamplesLong"
        }
    }

    /** Total PCM sample slots in the sliding window (4,800,000 for 5 min @ 16 kHz mono). */
    val maxWindowSamples: Int = sampleRateHz * windowDurationSeconds * channels

    /** Maximum duration of the rolling window in milliseconds (300,000 ms = 5 minutes). */
    val maxWindowDurationMs: Long = windowDurationSeconds * 1000L

    /** Bytes per sample (2 for 16-bit PCM). */
    val bytesPerSample: Int = bitsPerSample / 8

    /** Target chunk size (~50 ms) for low-latency foreground reads and smooth UI meter. */
    val recommendedChunkSamples: Int = maxOf(1, (sampleRateHz / 20) * channels)

    /** Coarser chunk size (~250 ms) for low-power background batching (5x fewer wakeups). */
    val backgroundChunkSamples: Int = maxOf(recommendedChunkSamples, (sampleRateHz / 4) * channels)

    /** Coarse interval for updating the persistent foreground notification in background mode. */
    val notificationUpdateIntervalMs: Long = 30_000L

    /** Converts a sample count into its equivalent duration in milliseconds. */
    fun samplesToDurationMs(sampleCount: Int): Long {
        if (sampleCount <= 0) return 0L
        return (sampleCount.toLong() * 1000L) / (sampleRateHz.toLong() * channels.toLong())
    }

    companion object {
        const val DEFAULT_SAMPLE_RATE_HZ = 16_000
        const val DEFAULT_WINDOW_DURATION_SECONDS = 300 // 5 minutes
        const val DEFAULT_CHANNELS = 1
        const val DEFAULT_BITS_PER_SAMPLE = 16
    }
}
