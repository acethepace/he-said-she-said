package com.hesaidshesaid.testing

import com.hesaidshesaid.core.AudioCaptureSource
import com.hesaidshesaid.core.AudioConfig
import com.hesaidshesaid.core.ClipStorageRepository
import com.hesaidshesaid.core.Clock
import com.hesaidshesaid.core.EngineUiState
import com.hesaidshesaid.core.FileClipStorageRepository
import com.hesaidshesaid.core.HeSaidSheSaidEngine
import com.hesaidshesaid.core.SavedClip
import com.hesaidshesaid.core.WavCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * Deterministic controllable clock for end-to-end tests.
 */
class FakeClock(initialMillis: Long = 1_700_000_000_000L) : Clock {
    private val currentMillis = AtomicLong(initialMillis)

    override fun nowMillis(): Long = currentMillis.get()

    fun advanceByMillis(deltaMs: Long) {
        currentMillis.addAndGet(deltaMs)
    }

    fun setTimeMillis(epochMillis: Long) {
        currentMillis.set(epochMillis)
    }
}

/**
 * Deterministic test double for [AudioCaptureSource] allowing tests to push exact PCM chunks
 * or simulate hardware/permission errors at any moment.
 */
class ControllableAudioCaptureSource : AudioCaptureSource {
    @Volatile
    private var capturing = false

    @Volatile
    private var chunkHandler: ((ShortArray, Int) -> Unit)? = null

    @Volatile
    private var errorHandler: ((Throwable) -> Unit)? = null

    var startCallCount: Int = 0
        private set
    var stopCallCount: Int = 0
        private set
    var lowPowerMode: Boolean = false
        private set
    var failOnStartError: Throwable? = null

    override val isCapturing: Boolean
        get() = capturing

    override fun setLowPowerMode(enabled: Boolean) {
        lowPowerMode = enabled
    }

    override fun start(
        onChunk: (samples: ShortArray, length: Int) -> Unit,
        onError: (Throwable) -> Unit
    ) {
        startCallCount++
        val startErr = failOnStartError
        if (startErr != null) {
            capturing = false
            onError(startErr)
            return
        }
        chunkHandler = onChunk
        errorHandler = onError
        capturing = true
    }

    override fun stop() {
        stopCallCount++
        capturing = false
        chunkHandler = null
        errorHandler = null
    }

    fun emitChunk(samples: ShortArray, offset: Int = 0, length: Int = samples.size) {
        check(capturing) { "Cannot emit audio chunk while ControllableAudioCaptureSource is stopped" }
        val handler = chunkHandler ?: error("No active chunk handler")
        if (offset == 0) {
            handler(samples, length)
        } else {
            handler(samples.copyOfRange(offset, offset + length), length)
        }
    }

    fun triggerError(error: Throwable) {
        val handler = errorHandler
        capturing = false
        chunkHandler = null
        errorHandler = null
        handler?.invoke(error)
    }
}

/**
 * Reusable End-to-End Test Framework wiring fake time and controllable audio capture
 * to the real [HeSaidSheSaidEngine], real [SlidingWindowAudioBuffer], real [FileClipStorageRepository],
 * and real [WavCodec] disk persistence.
 */
class HeSaidSheSaidE2EHarness(
    val storageDir: File,
    val config: AudioConfig = AudioConfig(),
    initialClockMillis: Long = 1_700_000_000_000L,
    private val customRepository: ClipStorageRepository? = null
) {
    val clock = FakeClock(initialClockMillis)
    val captureSource = ControllableAudioCaptureSource()
    var repository: ClipStorageRepository = customRepository ?: FileClipStorageRepository(storageDir, clock)
        private set
    var engine: HeSaidSheSaidEngine = HeSaidSheSaidEngine(
        config = config,
        captureSource = captureSource,
        repository = repository,
        clock = clock
    )
        private set

    var globalSampleCursor: Long = 0L
        private set

    val currentState: EngineUiState
        get() = engine.uiState.value

    fun startListening() {
        engine.startListening()
    }

    fun stopListening() {
        engine.stopListening()
    }

    fun clearBuffer() {
        engine.clearBuffer()
    }

    fun deleteClip(clipId: String): Boolean = engine.deleteClip(clipId)

    fun triggerCaptureError(error: Throwable) {
        captureSource.triggerError(error)
    }

    /**
     * Streams [durationSeconds] of generated audio into the live capture source in realistic chunks,
     * advancing [clock] in lockstep.
     */
    fun advanceTimeAndStreamAudio(
        durationSeconds: Int,
        chunkSamples: Int = config.recommendedChunkSamples,
        generator: (sampleGlobalIndex: Long) -> Short
    ) {
        require(durationSeconds >= 0) { "durationSeconds must be non-negative" }
        val totalSamples = durationSeconds.toLong() * config.sampleRateHz.toLong() * config.channels.toLong()
        val chunkBuffer = ShortArray(chunkSamples)
        var remaining = totalSamples
        while (remaining > 0) {
            val count = minOf(chunkSamples.toLong(), remaining).toInt()
            for (i in 0 until count) {
                chunkBuffer[i] = generator(globalSampleCursor + i)
            }
            captureSource.emitChunk(chunkBuffer, offset = 0, length = count)
            globalSampleCursor += count
            remaining -= count
            val chunkMs = (count.toLong() * 1000L) / (config.sampleRateHz.toLong() * config.channels.toLong())
            clock.advanceByMillis(chunkMs)
        }
    }

    /**
     * Streams an exact pre-built array of samples through the active capture source.
     */
    fun streamSamples(samples: ShortArray, chunkSize: Int = config.recommendedChunkSamples) {
        var offset = 0
        while (offset < samples.size) {
            val len = minOf(chunkSize, samples.size - offset)
            captureSource.emitChunk(samples, offset = offset, length = len)
            globalSampleCursor += len
            offset += len
        }
        clock.advanceByMillis(config.samplesToDurationMs(samples.size))
    }

    fun clickSaveButton(
        label: String = ""
    ): Result<SavedClip> {
        return engine.saveLastWindow(customLabel = label)
    }

    /**
     * Reconstructs the repository and engine from scratch pointing to [storageDir],
     * verifying full disk persistence across app process restarts.
     */
    fun simulateRestart(): HeSaidSheSaidEngine {
        captureSource.stop()
        repository = customRepository ?: FileClipStorageRepository(storageDir, clock)
        engine = HeSaidSheSaidEngine(
            config = config,
            captureSource = captureSource,
            repository = repository,
            clock = clock
        )
        return engine
    }

    /**
     * Reads back the saved WAV file from disk, verifies RIFF/WAVE header fields, and asserts
     * sample-exact PCM equivalence against [expectedSamples].
     */
    fun assertClipValidWavAndMatchesSamples(clip: SavedClip, expectedSamples: ShortArray) {
        assertTrue("WAV file should exist on disk: ${clip.file.path}", clip.file.exists())
        assertEquals(
            "File byte length should match 44-byte header + 16-bit PCM payload",
            WavCodec.HEADER_SIZE_BYTES + expectedSamples.size * 2L,
            clip.file.length()
        )
        val decoded = WavCodec.readWavFile(clip.file)
        assertEquals(config.sampleRateHz, decoded.sampleRateHz)
        assertEquals(config.channels, decoded.channels)
        assertEquals(16, decoded.bitsPerSample)
        assertEquals(expectedSamples.size, decoded.samples.size)
        assertArrayEquals(expectedSamples, decoded.samples)
    }
}
