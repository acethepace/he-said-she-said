package com.hesaidshesaid.core

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.PI
import kotlin.math.sin

/**
 * Hardware-independent source of live 16-bit PCM audio frames.
 */
interface AudioCaptureSource {
    val isCapturing: Boolean

    fun start(
        onChunk: (samples: ShortArray, length: Int) -> Unit,
        onError: (Throwable) -> Unit
    )

    fun stop()

    /**
     * Enables larger batch reads when the UI is backgrounded to reduce CPU wakeups.
     */
    fun setLowPowerMode(enabled: Boolean) {}
}

/**
 * Generates deterministic, pleasant speech-cadence harmonic audio chunks in real time.
 * Useful on emulators without microphone hardware or for interactive UI demos.
 */
class SyntheticToneAudioSource(
    private val config: AudioConfig = AudioConfig(),
    private val chunkDurationMs: Long = 50L
) : AudioCaptureSource {

    private val capturing = AtomicBoolean(false)
    @Volatile
    private var workerThread: Thread? = null
    @Volatile
    private var lowPowerMode: Boolean = false

    override val isCapturing: Boolean
        get() = capturing.get()

    override fun setLowPowerMode(enabled: Boolean) {
        lowPowerMode = enabled
    }

    override fun start(
        onChunk: (samples: ShortArray, length: Int) -> Unit,
        onError: (Throwable) -> Unit
    ) {
        if (!capturing.compareAndSet(false, true)) return

        val normalChunkSize = maxOf(1, ((config.sampleRateHz * chunkDurationMs) / 1000L).toInt())
        val maxChunkSize = maxOf(normalChunkSize, config.backgroundChunkSamples)
        val thread = Thread({
            // Pre-allocate once outside loop for zero steady-state GC pressure.
            val chunkBuffer = ShortArray(maxChunkSize)
            var sampleCursor = 0L
            try {
                while (capturing.get()) {
                    val useLowPower = lowPowerMode
                    val chunkSize = if (useLowPower) config.backgroundChunkSamples else normalChunkSize
                    val targetPeriodMs = if (useLowPower) 250L else chunkDurationMs
                    val tStart = System.nanoTime()
                    for (i in 0 until chunkSize) {
                        val tSec = (sampleCursor + i).toDouble() / config.sampleRateHz.toDouble()
                        // Modulate between two conversational formants ("he" ~220Hz vs "she" ~440Hz).
                        val phraseEnvelope = 0.5 + 0.5 * sin(2.0 * PI * 0.4 * tSec)
                        val wave = 0.65 * sin(2.0 * PI * 220.0 * tSec) +
                            0.35 * sin(2.0 * PI * 440.0 * tSec)
                        val amplitude = 7500.0 * phraseEnvelope
                        chunkBuffer[i] = (wave * amplitude).toInt()
                            .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                            .toShort()
                    }
                    sampleCursor += chunkSize
                    if (capturing.get()) {
                        onChunk(chunkBuffer, chunkSize)
                    }

                    val elapsedMs = (System.nanoTime() - tStart) / 1_000_000L
                    val sleepMs = targetPeriodMs - elapsedMs
                    if (sleepMs > 0 && capturing.get()) {
                        Thread.sleep(sleepMs)
                    }
                }
            } catch (_: InterruptedException) {
                // Normal shutdown signal.
            } catch (t: Throwable) {
                if (capturing.getAndSet(false)) {
                    onError(t)
                }
            }
        }, "SyntheticToneAudioSource").apply {
            isDaemon = true
        }
        workerThread = thread
        thread.start()
    }

    override fun stop() {
        capturing.set(false)
        val thread = workerThread
        workerThread = null
        if (thread != null && Thread.currentThread() !== thread) {
            thread.interrupt()
            runCatching { thread.join(1_000L) }
        }
    }
}

/**
 * Production Android [AudioRecord] capture source operating on a dedicated thread
 * with a single pre-allocated read buffer.
 */
class AndroidAudioRecordSource(
    private val config: AudioConfig = AudioConfig(),
    private val hasRecordPermission: () -> Boolean = { true },
    private val fallbackSource: AudioCaptureSource? = null
) : AudioCaptureSource {

    private val capturing = AtomicBoolean(false)
    @Volatile
    private var workerThread: Thread? = null
    @Volatile
    private var activeFallback: AudioCaptureSource? = null
    @Volatile
    private var audioRecord: AudioRecord? = null
    @Volatile
    private var lowPowerMode: Boolean = false

    override val isCapturing: Boolean
        get() = capturing.get() || (activeFallback?.isCapturing == true)

    override fun setLowPowerMode(enabled: Boolean) {
        lowPowerMode = enabled
        activeFallback?.setLowPowerMode(enabled)
    }

    @SuppressLint("MissingPermission")
    override fun start(
        onChunk: (samples: ShortArray, length: Int) -> Unit,
        onError: (Throwable) -> Unit
    ) {
        if (!capturing.compareAndSet(false, true)) return

        if (!hasRecordPermission()) {
            capturing.set(false)
            onError(SecurityException("RECORD_AUDIO permission not granted"))
            return
        }

        val channelConfig = if (config.channels == 1) {
            AudioFormat.CHANNEL_IN_MONO
        } else {
            AudioFormat.CHANNEL_IN_STEREO
        }
        val minBufBytes = AudioRecord.getMinBufferSize(
            config.sampleRateHz,
            channelConfig,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val maxChunkSamples = config.backgroundChunkSamples
        val recordBufferBytes = maxOf(minBufBytes, maxChunkSamples * config.bytesPerSample * 4)

        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                config.sampleRateHz,
                channelConfig,
                AudioFormat.ENCODING_PCM_16BIT,
                recordBufferBytes
            )
        } catch (t: Throwable) {
            capturing.set(false)
            if (!tryStartFallback(onChunk, onError)) {
                onError(t)
            }
            return
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            capturing.set(false)
            if (!tryStartFallback(onChunk, onError)) {
                onError(IllegalStateException("AudioRecord failed to initialize (state=${recorder.state})"))
            }
            return
        }

        audioRecord = recorder
        val thread = Thread({
            val readBuffer = ShortArray(maxChunkSamples)
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
                recorder.startRecording()
                while (capturing.get()) {
                    val targetReadCount = if (lowPowerMode) {
                        config.backgroundChunkSamples
                    } else {
                        config.recommendedChunkSamples
                    }
                    val readCount = recorder.read(readBuffer, 0, targetReadCount)
                    when {
                        readCount > 0 -> onChunk(readBuffer, readCount)
                        readCount == 0 -> Thread.sleep(5L)
                        else -> {
                            throw IllegalStateException("AudioRecord.read failed with code $readCount")
                        }
                    }
                }
            } catch (_: InterruptedException) {
                // Normal shutdown signal.
            } catch (t: Throwable) {
                if (capturing.getAndSet(false)) {
                    onError(t)
                }
            } finally {
                runCatching {
                    if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        recorder.stop()
                    }
                }
                runCatching { recorder.release() }
                if (audioRecord === recorder) {
                    audioRecord = null
                }
            }
        }, "AndroidAudioRecordThread").apply {
            isDaemon = true
        }
        workerThread = thread
        thread.start()
    }

    override fun stop() {
        capturing.set(false)
        activeFallback?.stop()
        activeFallback = null
        runCatching {
            audioRecord?.let { rec ->
                if (rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    rec.stop()
                }
            }
        }
        val thread = workerThread
        workerThread = null
        if (thread != null && Thread.currentThread() !== thread) {
            thread.interrupt()
            runCatching { thread.join(1_000L) }
        }
        runCatching { audioRecord?.release() }
        audioRecord = null
    }

    private fun tryStartFallback(
        onChunk: (samples: ShortArray, length: Int) -> Unit,
        onError: (Throwable) -> Unit
    ): Boolean {
        val fallback = fallbackSource ?: return false
        activeFallback = fallback
        fallback.start(onChunk, onError)
        return true
    }
}
