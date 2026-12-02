package com.hesaidshesaid.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Thrown (inside [Result.failure]) when a save is attempted while 0 audio samples are buffered.
 */
class EmptyAudioBufferException(message: String) : IllegalStateException(message)

/**
 * Observable UI/system state emitted by [HeSaidSheSaidEngine].
 */
data class EngineUiState(
    val isListening: Boolean = false,
    val isUiVisible: Boolean = true,
    val isLowPowerBackgroundMode: Boolean = false,
    val bufferedSamples: Int = 0,
    val capacitySamples: Int = AudioConfig.DEFAULT_SAMPLE_RATE_HZ * AudioConfig.DEFAULT_WINDOW_DURATION_SECONDS,
    val bufferedDurationMs: Long = 0L,
    val maxDurationMs: Long = AudioConfig.DEFAULT_WINDOW_DURATION_SECONDS * 1000L,
    val windowFillRatio: Float = 0f,
    val totalSamplesIngested: Long = 0L,
    val currentRmsLevel: Float = 0f,
    val currentPeakLevel: Float = 0f,
    val savedClips: List<SavedClip> = emptyList(),
    val isSaving: Boolean = false,
    val lastStatusMessage: String = "Ready — tap Listen to start",
    val lastErrorMessage: String? = null
)

/**
 * Core controller connecting [AudioCaptureSource], [SlidingWindowAudioBuffer], and [ClipStorageRepository].
 */
class HeSaidSheSaidEngine(
    val config: AudioConfig = AudioConfig(),
    private val captureSource: AudioCaptureSource,
    private val repository: ClipStorageRepository,
    private val clock: Clock = SystemClock,
    private val transcriber: SpeechToTextTranscriber = AcousticSpeechToTextTranscriber()
) {
    private val buffer = SlidingWindowAudioBuffer(config.maxWindowSamples)
    private val lifecycleLock = Any()
    private val saveLock = Any()

    @Volatile
    private var uiVisible: Boolean = true
    @Volatile
    private var lastPublishedBucket: Long = -1L
    @Volatile
    private var wasBufferFullPublished: Boolean = false

    private val _uiState = MutableStateFlow(
        EngineUiState(
            capacitySamples = config.maxWindowSamples,
            maxDurationMs = config.maxWindowDurationMs,
            savedClips = repository.listClips()
        )
    )
    val uiState: StateFlow<EngineUiState> = _uiState.asStateFlow()

    /**
     * Toggles foreground UI vs. low-power background mode.
     * In background mode: capture switches to coarser batches, RMS math is skipped,
     * and StateFlow allocations are throttled to coarse milestones without dropping samples.
     */
    fun setUiVisible(visible: Boolean) {
        uiVisible = visible
        captureSource.setLowPowerMode(!visible)
        val stats = buffer.stats()
        val durationMs = config.samplesToDurationMs(stats.currentSamples)
        if (!visible) {
            lastPublishedBucket = durationMs / config.notificationUpdateIntervalMs
            wasBufferFullPublished = stats.isFull
        } else {
            lastPublishedBucket = -1L
            wasBufferFullPublished = false
        }
        _uiState.update {
            it.copy(
                isUiVisible = visible,
                isLowPowerBackgroundMode = !visible,
                bufferedSamples = stats.currentSamples,
                bufferedDurationMs = durationMs,
                windowFillRatio = stats.fillRatio,
                totalSamplesIngested = stats.totalSamplesWritten,
                currentRmsLevel = if (visible) it.currentRmsLevel else 0f,
                currentPeakLevel = if (visible) it.currentPeakLevel else 0f
            )
        }
    }

    /**
     * Starts live audio capture into the rolling 5-minute sliding window. Idempotent.
     */
    fun startListening() {
        synchronized(lifecycleLock) {
            if (_uiState.value.isListening && captureSource.isCapturing) {
                return
            }
            _uiState.update {
                it.copy(
                    isListening = true,
                    lastErrorMessage = null,
                    lastStatusMessage = "Listening quietly — always keeping the last 5 minutes"
                )
            }
            try {
                captureSource.start(
                    onChunk = { chunk, length ->
                        ingestSamples(chunk, offset = 0, length = length)
                    },
                    onError = { err ->
                        handleCaptureError(err)
                    }
                )
            } catch (t: Throwable) {
                handleCaptureError(t)
            }
        }
    }

    /**
     * Pauses audio capture while preserving all buffered samples for emergency/post-pause save.
     */
    fun stopListening() {
        synchronized(lifecycleLock) {
            captureSource.stop()
            val stats = buffer.stats()
            _uiState.update {
                it.copy(
                    isListening = false,
                    currentRmsLevel = 0f,
                    currentPeakLevel = 0f,
                    bufferedSamples = stats.currentSamples,
                    bufferedDurationMs = config.samplesToDurationMs(stats.currentSamples),
                    windowFillRatio = stats.fillRatio,
                    totalSamplesIngested = stats.totalSamplesWritten,
                    lastStatusMessage = if (stats.currentSamples > 0) {
                        "Paused — ${formatDurationMs(config.samplesToDurationMs(stats.currentSamples))} ready to save"
                    } else {
                        "Listening paused"
                    }
                )
            }
        }
    }

    /**
     * Feeds [length] PCM samples from [samples] starting at [offset] into the rolling buffer.
     * Exposed publicly for deterministic testing and synthetic demo injection.
     */
    fun ingestSamples(samples: ShortArray, offset: Int = 0, length: Int = samples.size) {
        if (length <= 0) return
        buffer.write(samples, offset = offset, length = length)
        val stats = buffer.stats()
        val durationMs = config.samplesToDurationMs(stats.currentSamples)

        if (!uiVisible) {
            val bucket = durationMs / config.notificationUpdateIntervalMs
            val crossedFullBoundary = stats.isFull && !wasBufferFullPublished
            val crossedBucket = !stats.isFull && bucket != lastPublishedBucket
            if (!crossedFullBoundary && !crossedBucket) {
                return
            }
            lastPublishedBucket = bucket
            wasBufferFullPublished = stats.isFull
            _uiState.update {
                it.copy(
                    bufferedSamples = stats.currentSamples,
                    bufferedDurationMs = durationMs,
                    windowFillRatio = stats.fillRatio,
                    totalSamplesIngested = stats.totalSamplesWritten,
                    currentRmsLevel = 0f,
                    currentPeakLevel = 0f
                )
            }
            return
        }

        val metrics = AudioSignalMetrics.compute(samples, offset = offset, length = length)
        _uiState.update {
            it.copy(
                bufferedSamples = stats.currentSamples,
                bufferedDurationMs = durationMs,
                windowFillRatio = stats.fillRatio,
                totalSamplesIngested = stats.totalSamplesWritten,
                currentRmsLevel = metrics.rmsNormalized,
                currentPeakLevel = metrics.peakNormalized
            )
        }
    }

    /**
     * Captures an atomic chronological snapshot of the current rolling sliding window (up to 5 minutes)
     * and persists it as a WAV clip without interrupting ongoing recording.
     */
    fun saveLastWindow(
        customLabel: String = ""
    ): Result<SavedClip> = synchronized(saveLock) {
        val snapshot = buffer.snapshot()
        if (snapshot.isEmpty()) {
            val error = EmptyAudioBufferException("Cannot save clip: no audio buffered yet")
            _uiState.update {
                it.copy(
                    isSaving = false,
                    lastErrorMessage = "No audio buffered yet — tap Listen or Try Sample first."
                )
            }
            return@synchronized Result.failure(error)
        }

        _uiState.update { it.copy(isSaving = true, lastErrorMessage = null) }

        val result = repository.saveClip(
            samples = snapshot,
            sampleRateHz = config.sampleRateHz,
            label = customLabel
        )

        result.onSuccess { clip ->
            transcriber.transcribe(clip.id, snapshot, config.sampleRateHz).onSuccess { transcript ->
                repository.saveTranscript(clip.id, transcript)
            }
            val updatedClips = repository.listClips()
            val stats = buffer.stats()
            _uiState.update {
                it.copy(
                    isSaving = false,
                    savedClips = updatedClips,
                    bufferedSamples = stats.currentSamples,
                    bufferedDurationMs = config.samplesToDurationMs(stats.currentSamples),
                    windowFillRatio = stats.fillRatio,
                    totalSamplesIngested = stats.totalSamplesWritten,
                    lastErrorMessage = null,
                    lastStatusMessage = "Saved ${formatDurationMs(clip.durationMs)} clip at ${formatTime(clock.nowMillis())}"
                )
            }
        }.onFailure { err ->
            val stats = buffer.stats()
            _uiState.update {
                it.copy(
                    isSaving = false,
                    bufferedSamples = stats.currentSamples,
                    bufferedDurationMs = config.samplesToDurationMs(stats.currentSamples),
                    windowFillRatio = stats.fillRatio,
                    totalSamplesIngested = stats.totalSamplesWritten,
                    lastErrorMessage = err.message ?: "Failed to save audio clip"
                )
            }
        }

        return@synchronized result
    }

    /**
     * Clears the rolling window buffer without deleting already saved WAV clips.
     */
    fun clearBuffer() {
        buffer.clear()
        lastPublishedBucket = -1L
        wasBufferFullPublished = false
        _uiState.update {
            it.copy(
                bufferedSamples = 0,
                bufferedDurationMs = 0L,
                windowFillRatio = 0f,
                currentRmsLevel = 0f,
                currentPeakLevel = 0f,
                lastErrorMessage = null,
                lastStatusMessage = if (it.isListening) "Memory reset — listening for new audio" else "Audio memory reset"
            )
        }
    }

    fun deleteClip(clipId: String): Boolean {
        val deleted = repository.deleteClip(clipId)
        val refreshed = repository.listClips()
        _uiState.update {
            it.copy(
                savedClips = refreshed,
                lastStatusMessage = if (deleted) "Deleted clip" else it.lastStatusMessage
            )
        }
        return deleted
    }

    fun renameClip(clipId: String, newLabel: String): Result<SavedClip> {
        val result = repository.renameClip(clipId, newLabel)
        result.onSuccess { updated ->
            val refreshed = repository.listClips()
            _uiState.update {
                it.copy(
                    savedClips = refreshed,
                    lastStatusMessage = "Renamed clip to ${updated.label}"
                )
            }
        }
        return result
    }

    fun refreshSavedClips() {
        val refreshed = repository.listClips()
        _uiState.update { it.copy(savedClips = refreshed) }
    }

    fun getClipById(clipId: String): SavedClip? {
        return _uiState.value.savedClips.firstOrNull { it.id == clipId }
            ?: repository.getClipById(clipId)
    }

    fun getTranscript(clipId: String): ClipTranscript? {
        return repository.loadTranscript(clipId)
    }

    fun saveTranscript(clipId: String, transcript: ClipTranscript) {
        repository.saveTranscript(clipId, transcript)
    }

    /**
     * Reads the persisted WAV file for [clipId] and runs Speech-to-Text transcription,
     * saving the generated segments alongside the clip on disk.
     */
    fun transcribeClip(clipId: String): Result<ClipTranscript> {
        val clip = getClipById(clipId)
            ?: return Result.failure(IllegalArgumentException("Clip not found: $clipId"))
        return runCatching {
            val existingNotes = repository.loadTranscript(clip.id)
                ?.segments
                ?.filter { it.speaker == "Note" || it.speaker == "Voice Note" }
                .orEmpty()
            val decoded = WavCodec.readWavFile(clip.file)
            val fresh = transcriber.transcribe(clip.id, decoded.samples, decoded.sampleRateHz).getOrThrow()
            val finalTranscript = if (existingNotes.isEmpty()) {
                fresh
            } else {
                val mergedSegments = (fresh.segments + existingNotes).sortedBy { it.startTimeMs }
                ClipTranscript(
                    clipId = clip.id,
                    fullText = mergedSegments.joinToString("\n") { seg ->
                        "[${formatDurationMs(seg.startTimeMs)}] ${seg.speaker}: ${seg.text}"
                    },
                    segments = mergedSegments
                )
            }
            finalTranscript.also { repository.saveTranscript(clip.id, it) }
        }
    }

    /**
     * Generates [seconds] of clearly audible speech-cadence harmonic test audio into the buffer.
     * If existing buffered samples are solely muted virtual-mic noise (peak <= 64), clears the
     * silent prefix first so saved demo clips play immediately from 00:00.
     */
    fun injectDemoAudio(seconds: Int = 30) {
        val existing = buffer.snapshot()
        if (existing.isNotEmpty()) {
            var peak = 0
            for (sample in existing) {
                val absVal = abs(sample.toInt())
                if (absVal > peak) {
                    peak = absVal
                    if (peak > VIRTUAL_MIC_NOISE_FLOOR_PEAK) break
                }
            }
            if (peak <= VIRTUAL_MIC_NOISE_FLOOR_PEAK) {
                buffer.clear()
                lastPublishedBucket = -1L
                wasBufferFullPublished = false
            }
        }

        val rate = config.sampleRateHz
        val totalSamples = rate * seconds
        val samples = ShortArray(totalSamples)
        for (i in 0 until totalSamples) {
            val t = i.toDouble() / rate.toDouble()
            // Alternate warm (He: 220/440 Hz) and bright (She: 330/660 Hz) cadence every 1.5s.
            val isSecondSpeaker = ((t / 1.5).toInt() % 2) == 1
            val f1 = if (isSecondSpeaker) 330.0 else 220.0
            val f2 = f1 * 2.0
            val syllableEnvelope = 0.45 + 0.55 * abs(sin(PI * 1.333 * t))
            val wave = 0.65 * sin(2.0 * PI * f1 * t) + 0.35 * sin(2.0 * PI * f2 * t)
            samples[i] = (wave * 18_000.0 * syllableEnvelope).toInt()
                .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                .toShort()
        }
        ingestSamples(samples)
    }

    /**
     * Direct inspection accessor for diagnostics & unit/E2E verification.
     */
    fun currentBufferSnapshot(): ShortArray = buffer.snapshot()

    private fun handleCaptureError(error: Throwable) {
        runCatching { captureSource.stop() }
        val stats = buffer.stats()
        _uiState.update {
            it.copy(
                isListening = false,
                currentRmsLevel = 0f,
                currentPeakLevel = 0f,
                bufferedSamples = stats.currentSamples,
                bufferedDurationMs = config.samplesToDurationMs(stats.currentSamples),
                windowFillRatio = stats.fillRatio,
                lastErrorMessage = error.message ?: "Audio capture error",
                lastStatusMessage = if (stats.currentSamples > 0) {
                    "Capture interrupted - ${formatDurationMs(config.samplesToDurationMs(stats.currentSamples))} preserved for save"
                } else {
                    "Capture stopped due to error"
                }
            )
        }
    }

    companion object {
        private const val VIRTUAL_MIC_NOISE_FLOOR_PEAK = 64

        fun formatDurationMs(durationMs: Long): String {
            val totalSeconds = (durationMs / 1000L).coerceAtLeast(0L)
            val minutes = totalSeconds / 60L
            val seconds = totalSeconds % 60L
            return String.format(Locale.US, "%02d:%02d", minutes, seconds)
        }

        private fun formatSeconds(seconds: Int): String {
            return if (seconds % 60 == 0) "${seconds / 60}m" else "${seconds}s"
        }

        private fun formatTime(epochMillis: Long): String {
            return SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(epochMillis))
        }
    }
}
