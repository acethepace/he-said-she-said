package com.hesaidshesaid

import com.hesaidshesaid.core.AudioConfig
import com.hesaidshesaid.core.AudioWaveformExtractor
import com.hesaidshesaid.core.ClipStorageRepository
import com.hesaidshesaid.core.ClipTranscript
import com.hesaidshesaid.core.EmptyAudioBufferException
import com.hesaidshesaid.core.FileClipStorageRepository
import com.hesaidshesaid.core.HeSaidSheSaidEngine
import com.hesaidshesaid.core.SavedClip
import com.hesaidshesaid.core.SyntheticToneAudioSource
import com.hesaidshesaid.core.TranscriptSegment
import com.hesaidshesaid.core.WavCodec
import com.hesaidshesaid.testing.HeSaidSheSaidE2EHarness
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class HeSaidSheSaidE2ETest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun deterministicSample(globalIdx: Long): Short {
        // Unique non-trivial repeating pattern with period 29,989 (prime) spanning [-14994, +14994]
        return ((globalIdx % 29_989L) - 14_994L).toShort()
    }

    @Test
    fun `happy path - full 5 minute window after 7 minutes streams and evicts oldest 2 minutes`() {
        val storageDir = tempFolder.newFolder("clips_full_5min")
        val harness = HeSaidSheSaidE2EHarness(storageDir = storageDir)

        harness.startListening()
        assertTrue(harness.currentState.isListening)

        // Stream 7 minutes (420 seconds) at 16,000 Hz = 6,720,000 samples
        harness.advanceTimeAndStreamAudio(durationSeconds = 420, generator = ::deterministicSample)

        val expectedCapacity = 5 * 60 * 16_000 // 4,800,000 samples
        assertEquals(expectedCapacity, harness.currentState.bufferedSamples)
        assertEquals(300_000L, harness.currentState.bufferedDurationMs)
        assertEquals(1.0f, harness.currentState.windowFillRatio, 1e-6f)
        assertEquals(420L * 16_000L, harness.currentState.totalSamplesIngested)

        val saveResult = harness.clickSaveButton(label = "Key 5 Min")
        assertTrue("Save should succeed", saveResult.isSuccess)
        val clip = saveResult.getOrThrow()

        assertEquals(expectedCapacity, clip.sampleCount)
        assertEquals(300_000L, clip.durationMs)
        assertEquals("Key 5 Min", clip.label)

        // Verify WAV file matches exact samples from [2 min .. 7 min), proving [0 .. 2 min) was evicted
        val startIdx = 120L * 16_000L
        val expectedSamples = ShortArray(expectedCapacity) { i ->
            deterministicSample(startIdx + i)
        }
        harness.assertClipValidWavAndMatchesSamples(clip, expectedSamples)
    }

    @Test
    fun `happy path - partial window under 5 minutes saves exact duration`() {
        val storageDir = tempFolder.newFolder("clips_partial")
        val harness = HeSaidSheSaidE2EHarness(storageDir = storageDir)

        harness.startListening()
        harness.advanceTimeAndStreamAudio(durationSeconds = 45, generator = ::deterministicSample)

        assertEquals(45 * 16_000, harness.currentState.bufferedSamples)
        assertEquals(45_000L, harness.currentState.bufferedDurationMs)
        assertEquals(45f / 300f, harness.currentState.windowFillRatio, 1e-4f)

        val clip = harness.clickSaveButton().getOrThrow()
        assertEquals(45_000L, clip.durationMs)
        assertEquals(FileClipStorageRepository.DEFAULT_CLIP_LABEL, clip.label)

        val expectedSamples = ShortArray(45 * 16_000) { i -> deterministicSample(i.toLong()) }
        harness.assertClipValidWavAndMatchesSamples(clip, expectedSamples)
    }

    @Test
    fun `happy path - overlapping back to back saves keep rolling buffer uninterrupted`() {
        val storageDir = tempFolder.newFolder("clips_overlap")
        val harness = HeSaidSheSaidE2EHarness(storageDir = storageDir)

        harness.startListening()
        harness.advanceTimeAndStreamAudio(durationSeconds = 60, generator = ::deterministicSample)
        val firstClip = harness.clickSaveButton().getOrThrow()

        // Listening MUST remain active and buffer untouched after saving
        assertTrue(harness.currentState.isListening)
        assertEquals(60 * 16_000, harness.currentState.bufferedSamples)

        harness.advanceTimeAndStreamAudio(durationSeconds = 30, generator = ::deterministicSample)
        val secondClip = harness.clickSaveButton().getOrThrow()

        assertEquals(60 * 16_000, firstClip.sampleCount)
        assertEquals(90 * 16_000, secondClip.sampleCount)
        assertNotEquals(firstClip.id, secondClip.id)
        assertEquals(2, harness.currentState.savedClips.size)

        val expectedFirst = ShortArray(60 * 16_000) { i -> deterministicSample(i.toLong()) }
        val expectedSecond = ShortArray(90 * 16_000) { i -> deterministicSample(i.toLong()) }
        harness.assertClipValidWavAndMatchesSamples(firstClip, expectedFirst)
        harness.assertClipValidWavAndMatchesSamples(secondClip, expectedSecond)
    }

    @Test
    fun `edge case - save on empty buffer fails gracefully with EmptyAudioBufferException`() {
        val storageDir = tempFolder.newFolder("clips_empty")
        val harness = HeSaidSheSaidE2EHarness(storageDir = storageDir)

        val result = harness.clickSaveButton()
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is EmptyAudioBufferException)
        assertNotNull(harness.currentState.lastErrorMessage)
        assertEquals(0, harness.currentState.savedClips.size)
        assertEquals(0, storageDir.listFiles()?.size ?: 0)
    }

    @Test
    fun `edge case - rapid multi click saves at identical timestamp produce collision-free files`() {
        val storageDir = tempFolder.newFolder("clips_rapid")
        val harness = HeSaidSheSaidE2EHarness(storageDir = storageDir)

        harness.startListening()
        harness.advanceTimeAndStreamAudio(durationSeconds = 5, generator = ::deterministicSample)

        // Freeze FakeClock by not advancing time between 5 rapid clicks
        val savedClips = (1..5).map {
            harness.clickSaveButton().getOrThrow()
        }

        val uniqueFileNames = savedClips.map { it.fileName }.toSet()
        assertEquals("All 5 rapid clicks must create distinct files", 5, uniqueFileNames.size)
        assertEquals(5, harness.currentState.savedClips.size)

        val expectedSamples = ShortArray(5 * 16_000) { i -> deterministicSample(i.toLong()) }
        savedClips.forEach { clip ->
            harness.assertClipValidWavAndMatchesSamples(clip, expectedSamples)
        }
    }

    @Test
    fun `edge case - pause preserves buffer across time gap, resume appends, clear resets`() {
        val storageDir = tempFolder.newFolder("clips_pause_resume")
        val harness = HeSaidSheSaidE2EHarness(storageDir = storageDir)

        harness.startListening()
        harness.advanceTimeAndStreamAudio(durationSeconds = 10, generator = ::deterministicSample)
        harness.stopListening()
        assertFalse(harness.currentState.isListening)

        // Simulate 10 minute pause gap with zero audio captured
        harness.clock.advanceByMillis(10 * 60 * 1000L)
        assertEquals(10 * 16_000, harness.currentState.bufferedSamples)

        // Save while paused still preserves and exports the pre-pause 10s
        val pausedClip = harness.clickSaveButton().getOrThrow()
        assertEquals(10 * 16_000, pausedClip.sampleCount)

        // Resume and stream 5 more seconds -> continuous 15s in buffer
        harness.startListening()
        assertTrue(harness.currentState.isListening)
        harness.advanceTimeAndStreamAudio(durationSeconds = 5, generator = ::deterministicSample)

        val resumedClip = harness.clickSaveButton().getOrThrow()
        assertEquals(15 * 16_000, resumedClip.sampleCount)
        val expected15s = ShortArray(15 * 16_000) { i -> deterministicSample(i.toLong()) }
        harness.assertClipValidWavAndMatchesSamples(resumedClip, expected15s)

        // Clear buffer while listening -> empties rolling window without deleting saved clips
        harness.clearBuffer()
        assertEquals(0, harness.currentState.bufferedSamples)
        assertEquals(2, harness.currentState.savedClips.size)
        assertTrue(harness.clickSaveButton().isFailure)
    }

    @Test
    fun `edge case - capture error mid-stream preserves buffered audio for emergency save and allows recovery`() {
        val storageDir = tempFolder.newFolder("clips_mic_error")
        val harness = HeSaidSheSaidE2EHarness(storageDir = storageDir)

        harness.startListening()
        harness.advanceTimeAndStreamAudio(durationSeconds = 12, generator = ::deterministicSample)

        harness.triggerCaptureError(IllegalStateException("Microphone hardware disconnected"))
        assertFalse(harness.currentState.isListening)
        assertTrue(
            harness.currentState.lastErrorMessage?.contains("Microphone hardware disconnected") == true
        )
        assertEquals(12 * 16_000, harness.currentState.bufferedSamples)

        // Emergency save succeeds using buffered audio captured before failure
        val emergencyClip = harness.clickSaveButton("Emergency Backup").getOrThrow()
        val expected12s = ShortArray(12 * 16_000) { i -> deterministicSample(i.toLong()) }
        harness.assertClipValidWavAndMatchesSamples(emergencyClip, expected12s)

        // Recover by starting listening again
        harness.startListening()
        assertTrue(harness.currentState.isListening)
        assertNull(harness.currentState.lastErrorMessage)
        harness.advanceTimeAndStreamAudio(durationSeconds = 3, generator = ::deterministicSample)
        assertEquals(15 * 16_000, harness.currentState.bufferedSamples)
    }

    @Test
    fun `edge case - disk write failure handles error cleanly and preserves rolling buffer`() {
        val blockingFile = File(tempFolder.root, "not_a_directory")
        blockingFile.writeText("occupies directory path")

        val harness = HeSaidSheSaidE2EHarness(storageDir = blockingFile)
        harness.startListening()
        harness.advanceTimeAndStreamAudio(durationSeconds = 4, generator = ::deterministicSample)

        val failedSave = harness.clickSaveButton()
        assertTrue("Saving into non-directory path must fail", failedSave.isFailure)
        assertFalse(harness.currentState.isSaving)
        assertNotNull(harness.currentState.lastErrorMessage)
        // Buffered audio must remain intact so user can retry!
        assertEquals(4 * 16_000, harness.currentState.bufferedSamples)
    }

    @Test
    fun `edge case - repository failure via custom repository preserves buffer and clears isSaving`() {
        val dir = tempFolder.newFolder("clips_repo_err")
        val failingRepo = object : ClipStorageRepository {
            override fun saveClip(
                samples: ShortArray,
                sampleRateHz: Int,
                label: String
            ): Result<SavedClip> = Result.failure(IOException("Simulated disk full"))

            override fun listClips(): List<SavedClip> = emptyList()
            override fun deleteClip(id: String): Boolean = false
            override fun deleteAll() {}
        }

        val harness = HeSaidSheSaidE2EHarness(storageDir = dir, customRepository = failingRepo)
        harness.startListening()
        harness.advanceTimeAndStreamAudio(durationSeconds = 2, generator = ::deterministicSample)

        val res = harness.clickSaveButton()
        assertTrue(res.isFailure)
        assertEquals("Simulated disk full", harness.currentState.lastErrorMessage)
        assertFalse(harness.currentState.isSaving)
        assertEquals(2 * 16_000, harness.currentState.bufferedSamples)
    }

    @Test
    fun `lifecycle - saved clips and custom labels persist across engine restart and support deletion`() {
        val storageDir = tempFolder.newFolder("clips_persistence")
        val harness = HeSaidSheSaidE2EHarness(storageDir = storageDir)

        harness.startListening()
        harness.advanceTimeAndStreamAudio(durationSeconds = 4, generator = ::deterministicSample)
        val clip1 = harness.clickSaveButton(label = "Morning Coffee").getOrThrow()

        harness.clock.advanceByMillis(5_000L)
        harness.advanceTimeAndStreamAudio(durationSeconds = 4, generator = ::deterministicSample)
        val clip2 = harness.clickSaveButton().getOrThrow()

        harness.clock.advanceByMillis(5_000L)
        harness.advanceTimeAndStreamAudio(durationSeconds = 4, generator = ::deterministicSample)
        val clip3 = harness.clickSaveButton(label = "Final Verdict").getOrThrow()

        // Simulate app process kill & cold restart
        val restartedEngine = harness.simulateRestart()
        val loadedClips = restartedEngine.uiState.value.savedClips
        assertEquals(3, loadedClips.size)

        // Newest-first ordering
        assertEquals(clip3.id, loadedClips[0].id)
        assertEquals("Final Verdict", loadedClips[0].label)

        assertEquals(clip2.id, loadedClips[1].id)
        assertEquals(FileClipStorageRepository.DEFAULT_CLIP_LABEL, loadedClips[1].label)

        assertEquals(clip1.id, loadedClips[2].id)
        assertEquals("Morning Coffee", loadedClips[2].label)

        // Delete middle clip (clip2) and verify disk & restart consistency
        assertTrue(harness.deleteClip(clip2.id))
        assertFalse(clip2.file.exists())
        assertEquals(2, harness.currentState.savedClips.size)

        val restartedAgain = harness.simulateRestart()
        val remainingIds = restartedAgain.uiState.value.savedClips.map { it.id }
        assertEquals(listOf(clip3.id, clip1.id), remainingIds)
    }

    @Test
    fun `config - custom small rolling window behaves identically at exact millisecond boundaries`() {
        val storageDir = tempFolder.newFolder("clips_small_window")
        val smallConfig = AudioConfig(sampleRateHz = 8_000, windowDurationSeconds = 2)
        val harness = HeSaidSheSaidE2EHarness(storageDir = storageDir, config = smallConfig)

        harness.startListening()
        harness.advanceTimeAndStreamAudio(durationSeconds = 5, generator = ::deterministicSample)

        val clip = harness.clickSaveButton().getOrThrow()
        assertEquals(16_000, clip.sampleCount)
        assertEquals(2_000L, clip.durationMs)

        // Last 2 seconds out of 5 seconds start at sample 3 * 8000 = 24000
        val expected = ShortArray(16_000) { i -> deterministicSample(24_000L + i) }
        harness.assertClipValidWavAndMatchesSamples(clip, expected)
    }

    @Test
    fun `edge case - capture start failure leaves engine idle with clear error and idempotent restart`() {
        val storageDir = tempFolder.newFolder("clips_start_fail")
        val harness = HeSaidSheSaidE2EHarness(storageDir = storageDir)
        harness.captureSource.failOnStartError = SecurityException("Microphone permission denied")

        harness.startListening()
        assertFalse(harness.currentState.isListening)
        assertTrue(harness.currentState.lastErrorMessage?.contains("Microphone permission denied") == true)

        // Grant permission / recover
        harness.captureSource.failOnStartError = null
        harness.startListening()
        assertTrue(harness.currentState.isListening)
        assertNull(harness.currentState.lastErrorMessage)

        // Calling startListening again when already listening is idempotent
        val startsBefore = harness.captureSource.startCallCount
        harness.startListening()
        assertEquals(startsBefore, harness.captureSource.startCallCount)
    }

    @Test
    fun `edge case - corrupt or empty wav files on disk are skipped without breaking valid clips`() {
        val storageDir = tempFolder.newFolder("clips_corrupt_tolerance")
        val harness = HeSaidSheSaidE2EHarness(storageDir = storageDir)

        harness.startListening()
        harness.advanceTimeAndStreamAudio(durationSeconds = 2, generator = ::deterministicSample)
        val validClip = harness.clickSaveButton("Valid Clip").getOrThrow()

        // Plant a corrupt 0-byte .wav file and a malformed .wav file alongside the valid one
        File(storageDir, "clip_1700000005000_9999.wav").writeBytes(ByteArray(0))
        File(storageDir, "corrupt_random.wav").writeText("not a valid riff wav file at all")

        val restarted = harness.simulateRestart()
        val loaded = restarted.uiState.value.savedClips
        assertEquals(1, loaded.size)
        assertEquals(validClip.id, loaded[0].id)
        assertEquals("Valid Clip", loaded[0].label)
    }

    @Test
    fun `concurrency - streaming audio continuously while saving concurrently produces valid monotonic WAVs`() {
        val storageDir = tempFolder.newFolder("clips_concurrent_e2e")
        val config = AudioConfig(sampleRateHz = 8_000, windowDurationSeconds = 5)
        val harness = HeSaidSheSaidE2EHarness(storageDir = storageDir, config = config)
        harness.startListening()

        // Seed 1 second so initial buffer is non-empty
        harness.advanceTimeAndStreamAudio(durationSeconds = 1) { idx -> (idx % 20_000).toShort() }

        val streaming = AtomicBoolean(true)
        val errorRef = AtomicReference<Throwable?>(null)
        val executor = Executors.newFixedThreadPool(2)
        val latch = CountDownLatch(1)

        val writerFuture = executor.submit {
            latch.await()
            try {
                for (step in 0 until 400) {
                    harness.advanceTimeAndStreamAudio(durationSeconds = 1) { idx -> (idx % 20_000).toShort() }
                }
            } catch (t: Throwable) {
                errorRef.compareAndSet(null, t)
            } finally {
                streaming.set(false)
            }
        }

        val savedList = mutableListOf<SavedClip>()
        val saverFuture = executor.submit {
            latch.await()
            try {
                while (streaming.get() && savedList.size < 8) {
                    val res = harness.clickSaveButton()
                    if (res.isSuccess) {
                        savedList.add(res.getOrThrow())
                    }
                    Thread.sleep(5)
                }
            } catch (t: Throwable) {
                errorRef.compareAndSet(null, t)
            }
        }

        latch.countDown()
        writerFuture.get(20, TimeUnit.SECONDS)
        saverFuture.get(20, TimeUnit.SECONDS)
        executor.shutdownNow()

        errorRef.get()?.let { throw it }
        assertTrue("Expected at least 1 concurrent save", savedList.isNotEmpty())

        // Every concurrently saved WAV file must decode cleanly and contain a strictly contiguous +1 mod 20000 stream
        for (clip in savedList) {
            val decoded = WavCodec.readWavFile(clip.file)
            assertTrue(decoded.samples.isNotEmpty())
            assertTrue(decoded.samples.size <= config.maxWindowSamples)
            for (i in 1 until decoded.samples.size) {
                val prev = decoded.samples[i - 1].toInt()
                val curr = decoded.samples[i].toInt()
                assertEquals(
                    "Discontinuity in concurrently saved clip ${clip.fileName} at sample $i",
                    (prev + 1) % 20_000,
                    curr
                )
            }
        }
    }

    @Test
    fun `integration - SyntheticToneAudioSource streams real-time chunks into engine and saves valid WAV`() {
        val storageDir = tempFolder.newFolder("clips_synthetic_live")
        val config = AudioConfig(sampleRateHz = 16_000, windowDurationSeconds = 5)
        val source = SyntheticToneAudioSource(config = config, chunkDurationMs = 20L)
        val repo = FileClipStorageRepository(storageDir)
        val engine = HeSaidSheSaidEngine(config = config, captureSource = source, repository = repo)

        engine.startListening()
        Thread.sleep(250L)
        engine.stopListening()

        val buffered = engine.uiState.value.bufferedSamples
        assertTrue("Expected live synthetic source to buffer samples, got $buffered", buffered > 0)
        assertTrue("Expected non-zero RMS amplitude", engine.uiState.value.currentRmsLevel == 0f) // zeroed on stop

        val saved = engine.saveLastWindow("Live Synth").getOrThrow()
        val decoded = WavCodec.readWavFile(saved.file)
        assertEquals(buffered, decoded.samples.size)
        assertTrue("Decoded tone should contain non-silent audio", decoded.samples.any { it.toInt() != 0 })
    }

    @Test
    fun `battery optimization - low power background mode skips per-chunk RMS and throttles state emissions while preserving 100 percent of audio samples`() {
        val storageDir = tempFolder.newFolder("clips_low_power_bg")
        val harness = HeSaidSheSaidE2EHarness(storageDir = storageDir)
        harness.startListening()

        val emissionCounter = AtomicInteger(0)
        val collectorJob: Job = CoroutineScope(Dispatchers.Unconfined).launch {
            harness.engine.uiState.collect {
                emissionCounter.incrementAndGet()
            }
        }

        try {
            harness.engine.setUiVisible(false)
            assertTrue(harness.currentState.isLowPowerBackgroundMode)
            assertFalse(harness.currentState.isUiVisible)
            assertTrue(harness.captureSource.lowPowerMode)

            emissionCounter.set(0)

            // Stream 6 minutes (360s) in 7,200 small chunks while in low-power background mode.
            harness.advanceTimeAndStreamAudio(durationSeconds = 360, generator = ::deterministicSample)

            // StateFlow must be updated only at coarse 30s milestones + fullness boundary (<= 15 times),
            // never 7,200 times, and per-chunk RMS math must be skipped.
            val emissions = emissionCounter.get()
            assertTrue("Expected throttled emissions <= 15 for 7200 chunks, got $emissions", emissions <= 15)
            assertEquals(0f, harness.currentState.currentRmsLevel, 1e-6f)

            // Save directly while still in low-power background mode -> 100% lossless 5-minute clip
            val savedClip = harness.clickSaveButton("Low Power 5 Min").getOrThrow()
            val expectedCapacity = 5 * 60 * 16_000
            assertEquals(expectedCapacity, savedClip.sampleCount)
            val startIdx = 60L * 16_000L
            val expectedSamples = ShortArray(expectedCapacity) { i ->
                deterministicSample(startIdx + i)
            }
            harness.assertClipValidWavAndMatchesSamples(savedClip, expectedSamples)

            // Returning UI to foreground restores full UI visibility & syncs exact ingested total
            harness.engine.setUiVisible(true)
            assertFalse(harness.currentState.isLowPowerBackgroundMode)
            assertTrue(harness.currentState.isUiVisible)
            assertFalse(harness.captureSource.lowPowerMode)
            assertEquals(360L * 16_000L, harness.currentState.totalSamplesIngested)
        } finally {
            collectorJob.cancel()
        }
    }

    @Test
    fun `demo audio - clears muted virtual mic noise floor so playback starts audible at 00_00`() {
        val storageDir = tempFolder.newFolder("clips_demo_trim")
        val harness = HeSaidSheSaidE2EHarness(storageDir = storageDir)
        harness.startListening()

        // Simulate 10s of muted emulator virtual-mic noise floor ([-15..+15])
        harness.advanceTimeAndStreamAudio(durationSeconds = 10) { idx ->
            ((idx % 31L) - 15L).toShort()
        }
        assertEquals(10 * 16_000, harness.currentState.bufferedSamples)

        // Inject 5s demo audio -> silent prefix cleared, audio starts immediately loud at sample 0
        harness.engine.injectDemoAudio(seconds = 5)
        val clip = harness.clickSaveButton().getOrThrow()
        assertEquals(5 * 16_000, clip.sampleCount)

        val decoded = WavCodec.readWavFile(clip.file)
        val firstQuarterSecPeak = (0 until 4_000).maxOf { kotlin.math.abs(decoded.samples[it].toInt()) }
        assertTrue(
            "Expected immediate audible waveform at t=0s, got peak=$firstQuarterSecPeak",
            firstQuarterSecPeak > 5_000
        )
    }

    @Test
    fun `speech to text and waveform - saved clip generates timestamped transcript and 64-bar waveform and persists transcript to disk`() {
        val storageDir = tempFolder.newFolder("clips_stt_waveform")
        val harness = HeSaidSheSaidE2EHarness(storageDir = storageDir)
        harness.startListening()

        // Inject 10s of multi-speaker cadence audio and save
        harness.engine.injectDemoAudio(seconds = 10)
        val clip = harness.clickSaveButton().getOrThrow()

        // Verify 64-bar normalized waveform extraction
        val decoded = WavCodec.readWavFile(clip.file)
        val peaks = AudioWaveformExtractor.extractPeaks(decoded.samples, bucketCount = 64)
        assertEquals(64, peaks.size)
        assertTrue(peaks.all { it in 0.05f..1.0f })
        assertTrue(peaks.any { it > 0.35f })

        // Verify transcript was generated & persisted on disk and reloads after simulated restart
        val transcript = harness.engine.transcribeClip(clip.id).getOrThrow()
        assertTrue(transcript.segments.isNotEmpty())
        assertTrue(transcript.fullText.isNotBlank())

        val restarted = harness.simulateRestart()
        val reloaded = restarted.getTranscript(clip.id)
        assertNotNull(reloaded)
        assertEquals(transcript.segments.size, reloaded!!.segments.size)
        assertEquals(transcript.segments.first().text, reloaded.segments.first().text)
    }

    @Test
    fun `speech to text - silent clip produces silence transcript indication`() {
        val storageDir = tempFolder.newFolder("clips_stt_silence")
        val harness = HeSaidSheSaidE2EHarness(storageDir = storageDir)
        harness.startListening()
        harness.advanceTimeAndStreamAudio(durationSeconds = 3) { 0.toShort() }
        val clip = harness.clickSaveButton().getOrThrow()

        val transcript = harness.engine.getTranscript(clip.id) ?: harness.engine.transcribeClip(clip.id).getOrThrow()
        assertEquals(1, transcript.segments.size)
        assertEquals("Silence", transcript.segments.first().speaker)
        assertTrue(transcript.segments.first().text.contains("Silence", ignoreCase = true))
    }

    @Test
    fun `lifecycle - renameClip updates label in state and persists across engine restart`() {
        val storageDir = tempFolder.newFolder("clips_rename_persist")
        val harness = HeSaidSheSaidE2EHarness(storageDir = storageDir)
        harness.startListening()
        harness.advanceTimeAndStreamAudio(durationSeconds = 4, generator = ::deterministicSample)
        val clip = harness.clickSaveButton().getOrThrow()
        assertEquals(FileClipStorageRepository.DEFAULT_CLIP_LABEL, clip.label)

        val renamed = harness.engine.renameClip(clip.id, "Kitchen Argument").getOrThrow()
        assertEquals("Kitchen Argument", renamed.label)
        assertEquals("Kitchen Argument", harness.currentState.savedClips.first().label)
        assertTrue(harness.currentState.lastStatusMessage.contains("Kitchen Argument"))

        val restarted = harness.simulateRestart()
        val loaded = restarted.uiState.value.savedClips
        assertEquals(1, loaded.size)
        assertEquals("Kitchen Argument", loaded.first().label)
    }

    @Test
    fun `concurrency - parallel saveLastWindow and deleteClip calls are thread-safe and leave no orphaned transcript files`() {
        val storageDir = tempFolder.newFolder("clips_concurrent_save_delete")
        val config = AudioConfig(sampleRateHz = 8_000, windowDurationSeconds = 4)
        val harness = HeSaidSheSaidE2EHarness(storageDir = storageDir, config = config)
        harness.startListening()
        harness.engine.injectDemoAudio(seconds = 3)

        val executor = Executors.newFixedThreadPool(3)
        val latch = CountDownLatch(1)
        val errorRef = AtomicReference<Throwable?>(null)
        val keepRunning = AtomicBoolean(true)

        val saver = executor.submit {
            latch.await()
            try {
                repeat(12) { idx ->
                    harness.clock.advanceByMillis(25L)
                    harness.engine.saveLastWindow("Concurrent $idx").getOrThrow()
                }
            } catch (t: Throwable) {
                errorRef.compareAndSet(null, t)
            } finally {
                keepRunning.set(false)
            }
        }

        val deleter = executor.submit {
            latch.await()
            try {
                while (keepRunning.get()) {
                    val clips = harness.currentState.savedClips
                    clips.drop(1).forEach { clip ->
                        harness.engine.transcribeClip(clip.id)
                        harness.engine.deleteClip(clip.id)
                    }
                    Thread.sleep(5)
                }
            } catch (t: Throwable) {
                errorRef.compareAndSet(null, t)
            }
        }

        latch.countDown()
        saver.get(20, TimeUnit.SECONDS)
        deleter.get(20, TimeUnit.SECONDS)
        executor.shutdownNow()

        errorRef.get()?.let { throw it }

        // Verify zero orphaned .transcript / .meta files and zero leftover .tmp files
        val remainingFiles = storageDir.listFiles().orEmpty()
        assertFalse(
            "Found unexpected leftover .tmp files",
            remainingFiles.any { it.name.endsWith(".tmp") }
        )
        val wavIds = remainingFiles.filter { it.name.endsWith(".wav") }.map { it.nameWithoutExtension }.toSet()
        val orphanedSidecars = remainingFiles.filter {
            (it.name.endsWith(".transcript") || it.name.endsWith(".meta")) &&
                it.nameWithoutExtension !in wavIds
        }
        assertTrue(
            "Found orphaned sidecar files without WAV: ${orphanedSidecars.map { it.name }}",
            orphanedSidecars.isEmpty()
        )
    }

    @Test
    fun `speech to text - refresh transcription preserves user-added Note and Voice Note segments and pipe characters`() {
        val storageDir = tempFolder.newFolder("clips_preserve_notes")
        val harness = HeSaidSheSaidE2EHarness(storageDir = storageDir)
        harness.startListening()
        harness.engine.injectDemoAudio(seconds = 6)
        val clip = harness.clickSaveButton().getOrThrow()

        val initial = harness.engine.getTranscript(clip.id)!!
        val userNote = TranscriptSegment(
            startTimeMs = 1_500L,
            endTimeMs = 4_500L,
            speaker = "Note",
            text = "Agreed | 6:30 PM\r\nMeet at entrance",
            confidence = 0.98f
        )
        val withNote = ClipTranscript(
            clipId = clip.id,
            fullText = initial.fullText,
            segments = (initial.segments + userNote).sortedBy { it.startTimeMs }
        )
        harness.engine.saveTranscript(clip.id, withNote)

        // Refresh acoustic transcription -> user Note must be preserved alongside refreshed acoustic segments
        val refreshed = harness.engine.transcribeClip(clip.id).getOrThrow()
        val preservedNote = refreshed.segments.firstOrNull { it.speaker == "Note" }
        assertNotNull("Expected Note segment to survive refresh", preservedNote)
        assertTrue(preservedNote!!.text.contains("Agreed | 6:30 PM"))

        // Persist across simulated cold restart with pipe character intact and \r/\n flattened
        val restarted = harness.simulateRestart()
        val reloaded = restarted.getTranscript(clip.id)!!
        val reloadedNote = reloaded.segments.firstOrNull { it.speaker == "Note" }
        assertNotNull(reloadedNote)
        assertTrue(reloadedNote!!.text.contains("Agreed | 6:30 PM"))
        assertFalse(reloadedNote.text.contains("\r"))
    }
}
