package com.hesaidshesaid

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.IBinder
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.hesaidshesaid.core.FileClipStorageRepository
import com.hesaidshesaid.core.WavCodec
import com.hesaidshesaid.service.RollingAudioService
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class HeSaidSheSaidInstrumentedE2ETest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    @Before
    fun setupCleanState() {
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext
        appContext.stopService(Intent(appContext, RollingAudioService::class.java))

        val clipsDir = File(appContext.filesDir, "clips")
        FileClipStorageRepository(clipsDir).deleteAll()
        val engine = AppEngineLocator.getOrCreateEngine(appContext)
        engine.stopListening()
        engine.clearBuffer()
        engine.refreshSavedClips()
        composeTestRule.waitForIdle()
    }

    @After
    fun tearDownService() {
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = AppEngineLocator.getOrCreateEngine(appContext)
        engine.stopListening()
        appContext.stopService(Intent(appContext, RollingAudioService::class.java))
    }

    @Test
    fun fullUiFlow_simulateAudio_saveClip_deleteClip_andLiveToggle() {
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = AppEngineLocator.getOrCreateEngine(appContext)

        composeTestRule.onNodeWithTag("status_badge").assertIsDisplayed()
        composeTestRule.onNodeWithTag("battery_optimization_chip").assertIsDisplayed()
        composeTestRule.onNodeWithTag("status_badge").assertTextContains("IDLE")
        composeTestRule.onNodeWithTag("buffered_duration_text")
            .assertTextContains("00:00 / 05:00")

        // 1. Empty save shows validation error message banner
        composeTestRule.onNodeWithTag("save_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("status_message_banner")
            .assertTextContains("No audio buffered yet", substring = true)

        // 2. Inject 30 seconds of synthetic audio and verify buffer display updates
        composeTestRule.onNodeWithTag("simulate_audio_button").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeTestRule.onNodeWithTag("buffered_duration_text")
                    .assertTextContains("00:30 / 05:00")
            }.isSuccess
        }

        // 3. Save clip directly without any speaker selector
        composeTestRule.onNodeWithTag("save_button").performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeTestRule.onNodeWithText("Saved Clips (1)").assertIsDisplayed()
            }.isSuccess
        }
        composeTestRule.onAllNodesWithText("00:30").assertCountEquals(2)
        composeTestRule.onAllNodesWithText("00:30").onLast().assertIsDisplayed()

        // Verify real WAV file on Android filesystem
        val savedClips = engine.uiState.value.savedClips
        assertEquals(1, savedClips.size)
        val savedClip = savedClips.first()
        val decoded = WavCodec.readWavFile(savedClip.file)
        assertEquals(30 * 16_000, decoded.samples.size)
        assertEquals(16_000, decoded.sampleRateHz)

        // 4. Clear rolling buffer without removing saved clip
        composeTestRule.onNodeWithTag("clear_buffer_button").performClick()
        composeTestRule.onNodeWithTag("buffered_duration_text")
            .assertTextContains("00:00 / 05:00")
        composeTestRule.onNodeWithText("00:30").assertIsDisplayed()
        composeTestRule.onNodeWithText("Saved Clips (1)").assertIsDisplayed()

        // 5. Delete the saved clip via UI and verify file is removed
        composeTestRule.onNodeWithTag("delete_clip_${savedClip.id}").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeTestRule.onNodeWithText("Saved Clips (0)").assertIsDisplayed()
            }.isSuccess
        }
        assertFalse(savedClip.file.exists())

        // 6. Toggle live listening service start & pause
        composeTestRule.onNodeWithTag("toggle_listen_button").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeTestRule.onNodeWithTag("status_badge").assertTextContains("LISTENING")
            }.isSuccess
        }
        composeTestRule.onNodeWithTag("toggle_listen_button").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeTestRule.onNodeWithTag("status_badge").assertTextContains("IDLE")
            }.isSuccess
        }
    }

    @Test
    fun headlessBackendService_recordsAndSavesViaIntentWithoutUi() {
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext
        val serviceRef = AtomicReference<RollingAudioService?>(null)
        val connectedLatch = CountDownLatch(1)

        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                val localBinder = binder as RollingAudioService.LocalBinder
                serviceRef.set(localBinder.getService())
                connectedLatch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                serviceRef.set(null)
            }
        }

        val bindIntent = Intent(appContext, RollingAudioService::class.java)
        assertTrue(appContext.bindService(bindIntent, connection, Context.BIND_AUTO_CREATE))

        try {
            assertTrue("Timed out binding to RollingAudioService", connectedLatch.await(5, TimeUnit.SECONDS))
            val service = serviceRef.get()
            assertNotNull(service)
            service!!

            // 1. Start backend recording via foreground service intent
            ContextCompat.startForegroundService(
                appContext,
                Intent(appContext, RollingAudioService::class.java).apply {
                    action = RollingAudioService.ACTION_START
                }
            )
            waitUntilCondition(timeoutMs = 5_000L) { service.uiState.value.isListening }

            // 2. Populate 10 seconds of audio in the backend rolling buffer
            service.injectDemoAudio(seconds = 10)
            waitUntilCondition(timeoutMs = 5_000L) {
                service.uiState.value.bufferedSamples >= 10 * 16_000
            }

            // 3. Trigger background save via notification/service Intent with custom label
            appContext.startService(
                Intent(appContext, RollingAudioService::class.java).apply {
                    action = RollingAudioService.ACTION_SAVE_CLIP
                    putExtra(RollingAudioService.EXTRA_CUSTOM_LABEL, "Background Save")
                }
            )

            waitUntilCondition(timeoutMs = 5_000L) {
                service.uiState.value.savedClips.size == 1
            }

            val clip = service.uiState.value.savedClips.first()
            assertEquals("Background Save", clip.label)
            assertTrue(clip.sampleCount >= 10 * 16_000)

            val decoded = WavCodec.readWavFile(clip.file)
            assertEquals(16_000, decoded.sampleRateHz)
            assertEquals(clip.sampleCount, decoded.samples.size)

            // 4. Pause via intent and verify buffered audio remains intact
            appContext.startService(
                Intent(appContext, RollingAudioService::class.java).apply {
                    action = RollingAudioService.ACTION_PAUSE
                }
            )
            waitUntilCondition(timeoutMs = 5_000L) { !service.uiState.value.isListening }
            assertTrue(service.uiState.value.bufferedSamples >= 10 * 16_000)

            // 5. Stop backend service via intent
            appContext.startService(
                Intent(appContext, RollingAudioService::class.java).apply {
                    action = RollingAudioService.ACTION_STOP
                }
            )
        } finally {
            runCatching { appContext.unbindService(connection) }
        }
    }

    @Test
    fun serviceBinding_switchesBetweenLowPowerBackgroundAndForegroundModes() {
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = AppEngineLocator.getOrCreateEngine(appContext)

        // With MainActivity resumed and bound, service runs in foreground UI mode.
        waitUntilCondition(timeoutMs = 5_000L) {
            engine.uiState.value.isUiVisible && !engine.uiState.value.isLowPowerBackgroundMode
        }

        // Start foreground recording service, then background MainActivity (calls onStop -> unbindService).
        ContextCompat.startForegroundService(
            appContext,
            Intent(appContext, RollingAudioService::class.java).apply {
                action = RollingAudioService.ACTION_START
            }
        )
        waitUntilCondition(timeoutMs = 5_000L) { engine.uiState.value.isListening }

        composeTestRule.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        waitUntilCondition(timeoutMs = 5_000L) {
            !engine.uiState.value.isUiVisible && engine.uiState.value.isLowPowerBackgroundMode
        }

        // Inject and save audio while unbound in low-power background mode
        val samples = ShortArray(16_000 * 3) { i -> ((i * 7) % 10_000).toShort() }
        engine.ingestSamples(samples)
        appContext.startService(
            Intent(appContext, RollingAudioService::class.java).apply {
                action = RollingAudioService.ACTION_SAVE_CLIP
                putExtra(RollingAudioService.EXTRA_CUSTOM_LABEL, "Doze Low Power Clip")
            }
        )
        waitUntilCondition(timeoutMs = 5_000L) { engine.uiState.value.savedClips.size == 1 }

        val clip = engine.uiState.value.savedClips.first()
        val decoded = WavCodec.readWavFile(clip.file)
        assertTrue(decoded.samples.size >= samples.size)
        assertEquals("Doze Low Power Clip", clip.label)

        // Bring MainActivity back to foreground (onStart -> rebind), restoring foreground UI mode
        composeTestRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        waitUntilCondition(timeoutMs = 5_000L) {
            engine.uiState.value.isUiVisible && !engine.uiState.value.isLowPowerBackgroundMode
        }
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeTestRule.onNodeWithText("Saved Clips (1)").assertIsDisplayed()
            }.isSuccess
        }
    }

    @Test
    fun clipPlayerActivity_displaysWaveform_controlsPlayback_andShowsSpeechToTextTranscript() {
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = AppEngineLocator.getOrCreateEngine(appContext)

        // Inject 30 seconds of demo audio and save clip via MainActivity UI
        composeTestRule.onNodeWithTag("simulate_audio_button").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeTestRule.onNodeWithTag("buffered_duration_text")
                    .assertTextContains("00:30 / 05:00")
            }.isSuccess
        }
        composeTestRule.onNodeWithTag("save_button").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            engine.uiState.value.savedClips.size == 1
        }
        val savedClip = engine.uiState.value.savedClips.first()

        // Tap Play on clip card -> launches dedicated ClipPlayerActivity
        composeTestRule.onNodeWithTag("play_clip_${savedClip.id}").performClick()

        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeTestRule.onNodeWithTag("player_waveform").assertIsDisplayed()
            }.isSuccess
        }
        composeTestRule.onNodeWithTag("player_time_text").assertIsDisplayed()
        composeTestRule.onNodeWithTag("player_play_pause_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("player_forward_10s").assertIsDisplayed()
        composeTestRule.onNodeWithTag("player_rewind_10s").assertIsDisplayed()
        composeTestRule.onNodeWithTag("player_speed_1.5x").assertIsDisplayed()
        composeTestRule.onNodeWithTag("player_transcript_box").assertIsDisplayed()

        // Wait for acoustic Speech-to-Text segment 0 to appear
        composeTestRule.waitUntil(timeoutMillis = 8_000L) {
            runCatching {
                composeTestRule.onNodeWithTag("transcript_segment_0").assertIsDisplayed()
            }.isSuccess
        }

        // Test transport controls: +10s forward, speed 1.5x, tap transcript segment to seek
        composeTestRule.onNodeWithTag("player_forward_10s").performClick()
        composeTestRule.onNodeWithTag("player_speed_1.5x").performClick()
        composeTestRule.onNodeWithTag("transcript_segment_0").performClick()
        composeTestRule.waitForIdle()

        // Navigate back to MainActivity
        composeTestRule.onNodeWithTag("player_back_button").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeTestRule.onNodeWithTag("save_button").assertIsDisplayed()
            }.isSuccess
        }
    }

    @Test
    fun clipPlayerActivity_renameClip_addTimelineTextNote_shareAndSurviveRotation() {
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext
        val engine = AppEngineLocator.getOrCreateEngine(appContext)

        composeTestRule.onNodeWithTag("simulate_audio_button").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeTestRule.onNodeWithTag("buffered_duration_text")
                    .assertTextContains("00:30 / 05:00")
            }.isSuccess
        }
        composeTestRule.onNodeWithTag("save_button").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            engine.uiState.value.savedClips.size == 1
        }
        val savedClip = engine.uiState.value.savedClips.first()

        // Launch ClipPlayerActivity
        composeTestRule.onNodeWithTag("play_clip_${savedClip.id}").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeTestRule.onNodeWithTag("player_waveform").assertIsDisplayed()
            }.isSuccess
        }

        // Select 1.5x speed and advance +10s
        composeTestRule.onNodeWithTag("player_speed_1.5x").performClick()
        composeTestRule.onNodeWithTag("player_forward_10s").performClick()

        // Rename clip via dialog
        composeTestRule.onNodeWithTag("player_rename_button").performClick()
        composeTestRule.onNodeWithTag("rename_clip_input").performTextClearance()
        composeTestRule.onNodeWithTag("rename_clip_input").performTextInput("Kitchen Discussion")
        composeTestRule.onNodeWithTag("rename_clip_confirm_button").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeTestRule.onNodeWithText("Kitchen Discussion").assertIsDisplayed()
            }.isSuccess
        }

        // Add timeline text note at current position
        composeTestRule.onNodeWithTag("player_add_note_button").performClick()
        composeTestRule.onNodeWithTag("add_note_input").performTextInput("Agreed on 6:30 PM dinner")
        composeTestRule.onNodeWithTag("add_note_confirm_button").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeTestRule.onNodeWithText("Agreed on 6:30 PM dinner").assertIsDisplayed()
            }.isSuccess
        }

        // Copy / Share timeline
        composeTestRule.onNodeWithTag("player_share_button").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeTestRule.onNodeWithTag("player_status_banner")
                    .assertTextContains("Copied timeline to clipboard")
            }.isSuccess
        }

        // Simulate screen rotation / Activity recreation on the foreground ClipPlayerActivity
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            val resumed = ActivityLifecycleMonitorRegistry.getInstance()
                .getActivitiesInStage(Stage.RESUMED)
            val playerActivity = resumed.filterIsInstance<ClipPlayerActivity>().firstOrNull()
            assertNotNull("Expected ClipPlayerActivity to be resumed", playerActivity)
            playerActivity!!.recreate()
        }

        composeTestRule.waitUntil(timeoutMillis = 8_000L) {
            runCatching {
                composeTestRule.onNodeWithText("Kitchen Discussion").assertIsDisplayed()
                composeTestRule.onNodeWithText("Agreed on 6:30 PM dinner").assertIsDisplayed()
                composeTestRule.onNodeWithText("Playing • 1.5x").assertIsDisplayed()
            }.isSuccess
        }

        // Return to MainActivity and verify updated label is shown on the card
        composeTestRule.onNodeWithTag("player_back_button").performClick()
        composeTestRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeTestRule.onNodeWithTag("save_button").assertIsDisplayed()
                composeTestRule.onNodeWithText("Kitchen Discussion").assertIsDisplayed()
            }.isSuccess
        }
    }

    private fun waitUntilCondition(timeoutMs: Long, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (predicate()) return
            Thread.sleep(50L)
        }
        assertTrue("Condition not satisfied within ${timeoutMs}ms", predicate())
    }

    companion object {
        @JvmStatic
        @BeforeClass
        fun configureTestEnvironment() {
            AppEngineLocator.autoStartServiceOnLaunch = false
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            val pkg = instrumentation.targetContext.packageName
            grantRuntimePermission(pkg, Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                grantRuntimePermission(pkg, Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        @JvmStatic
        @AfterClass
        fun restoreDefaults() {
            AppEngineLocator.autoStartServiceOnLaunch = true
        }

        private fun grantRuntimePermission(packageName: String, permission: String) {
            InstrumentationRegistry.getInstrumentation().uiAutomation
                .executeShellCommand("pm grant $packageName $permission")
                .close()
        }
    }
}
