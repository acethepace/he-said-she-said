package com.hesaidshesaid

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.hesaidshesaid.core.AudioWaveformExtractor
import com.hesaidshesaid.core.ClipTranscript
import com.hesaidshesaid.core.HeSaidSheSaidEngine
import com.hesaidshesaid.core.SavedClip
import com.hesaidshesaid.core.TranscriptSegment
import com.hesaidshesaid.core.WavCodec
import com.hesaidshesaid.ui.ClipPlayerScreen
import com.hesaidshesaid.ui.HeSaidSheSaidTheme
import com.hesaidshesaid.ui.WavClipPlayer
import com.hesaidshesaid.ui.formatClipTimestamp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class ClipPlayerActivity : ComponentActivity() {

    private lateinit var engine: HeSaidSheSaidEngine
    private val clipPlayer = WavClipPlayer()

    private var activeClip by mutableStateOf<SavedClip?>(null)
    private var waveformBars by mutableStateOf(FloatArray(64) { 0.1f })
    private var transcriptState by mutableStateOf<ClipTranscript?>(null)
    private var isTranscribing by mutableStateOf(false)
    private var statusMessage by mutableStateOf<String?>(null)

    private var loadJob: Job? = null
    private var transcribeJob: Job? = null
    private val isDeleting = AtomicBoolean(false)

    private val speechDictationLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val matches = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
            val dictated = matches?.firstOrNull()?.trim()
            if (!dictated.isNullOrEmpty()) {
                appendTimelineNote(speaker = "Voice Note", text = dictated)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        engine = AppEngineLocator.getOrCreateEngine(applicationContext)

        val clipId = savedInstanceState?.getString(STATE_CLIP_ID)
            ?: intent.getStringExtra(EXTRA_CLIP_ID)
        val restoredPosMs = savedInstanceState?.getLong(STATE_POSITION_MS, 0L) ?: 0L
        val restoredSpeed = savedInstanceState?.getFloat(STATE_PLAYBACK_SPEED, 1.0f) ?: 1.0f
        val restoredIsPlaying = savedInstanceState?.getBoolean(STATE_IS_PLAYING, true) ?: true

        val clip = resolveClip(clipId)
        activeClip = clip
        clipPlayer.setSpeed(restoredSpeed)

        if (clip != null) {
            loadClipDetails(
                clip = clip,
                initialPositionMs = restoredPosMs,
                initialSpeed = restoredSpeed,
                autoPlay = restoredIsPlaying
            )
        }

        setContent {
            val isPlaying by clipPlayer.isPlaying.collectAsState()
            val positionMs by clipPlayer.playbackPositionMs.collectAsState()
            val durationMs by clipPlayer.durationMs.collectAsState()
            val playbackSpeed by clipPlayer.playbackSpeed.collectAsState()

            HeSaidSheSaidTheme {
                ClipPlayerScreen(
                    clip = activeClip,
                    waveformBars = waveformBars,
                    isPlaying = isPlaying,
                    positionMs = positionMs,
                    durationMs = durationMs,
                    playbackSpeed = playbackSpeed,
                    transcript = transcriptState,
                    isTranscribing = isTranscribing,
                    statusMessage = statusMessage,
                    onBackClick = { finish() },
                    onDeleteClick = {
                        val target = activeClip ?: return@ClipPlayerScreen
                        if (!isDeleting.compareAndSet(false, true)) return@ClipPlayerScreen
                        loadJob?.cancel()
                        transcribeJob?.cancel()
                        clipPlayer.stop()
                        lifecycleScope.launch(Dispatchers.IO) {
                            engine.deleteClip(target.id)
                            withContext(Dispatchers.Main) { finish() }
                        }
                    },
                    onPlayPauseClick = {
                        val target = activeClip ?: return@ClipPlayerScreen
                        clipPlayer.togglePlayPause(target) { err ->
                            statusMessage = err
                        }
                    },
                    onSeekTo = { posMs -> clipPlayer.seekTo(posMs) },
                    onRewind10s = { clipPlayer.skipBy(-10_000L) },
                    onForward10s = { clipPlayer.skipBy(10_000L) },
                    onSelectSpeed = { speed -> clipPlayer.setSpeed(speed) },
                    onReTranscribeClick = {
                        val target = activeClip ?: return@ClipPlayerScreen
                        runTranscription(target)
                    },
                    onLiveDictateClick = { launchSystemSpeechRecognizer() },
                    onRenameClip = { newLabel ->
                        val target = activeClip ?: return@ClipPlayerScreen
                        lifecycleScope.launch(Dispatchers.IO) {
                            val result = engine.renameClip(target.id, newLabel)
                            withContext(Dispatchers.Main) {
                                result.onSuccess { updated ->
                                    activeClip = updated
                                    statusMessage = "Renamed to ${updated.label}"
                                }.onFailure { err ->
                                    statusMessage = err.message ?: "Could not rename clip"
                                }
                            }
                        }
                    },
                    onAddTextNote = { atPosMs, note ->
                        appendTimelineNote(speaker = "Note", text = note, atPositionMs = atPosMs)
                    },
                    onShareClick = {
                        copyTimelineToClipboard()
                    }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent == null) return
        setIntent(intent)
        val newClipId = intent.getStringExtra(EXTRA_CLIP_ID)
        if (newClipId != null && newClipId != activeClip?.id) {
            transcribeJob?.cancel()
            statusMessage = null
            val nextClip = resolveClip(newClipId)
            activeClip = nextClip
            if (nextClip != null) {
                loadClipDetails(
                    clip = nextClip,
                    initialPositionMs = 0L,
                    initialSpeed = clipPlayer.playbackSpeed.value,
                    autoPlay = true
                )
            } else {
                clipPlayer.stop()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        activeClip?.let { outState.putString(STATE_CLIP_ID, it.id) }
        outState.putLong(STATE_POSITION_MS, clipPlayer.playbackPositionMs.value)
        outState.putFloat(STATE_PLAYBACK_SPEED, clipPlayer.playbackSpeed.value)
        outState.putBoolean(STATE_IS_PLAYING, clipPlayer.isPlaying.value)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        loadJob?.cancel()
        transcribeJob?.cancel()
        clipPlayer.release()
        super.onDestroy()
    }

    private fun resolveClip(clipId: String?): SavedClip? {
        return if (clipId != null) {
            engine.getClipById(clipId)
        } else {
            engine.uiState.value.savedClips.firstOrNull()
        }
    }

    private fun loadClipDetails(
        clip: SavedClip,
        initialPositionMs: Long = 0L,
        initialSpeed: Float = 1.0f,
        autoPlay: Boolean = true
    ) {
        loadJob?.cancel()
        isTranscribing = true
        loadJob = lifecycleScope.launch(Dispatchers.IO) {
            val decoded = runCatching { WavCodec.readWavFile(clip.file) }.getOrNull()
            val bars = if (decoded != null) {
                AudioWaveformExtractor.extractPeaks(decoded.samples, bucketCount = 64)
            } else {
                FloatArray(64) { 0.05f }
            }
            val transcript = engine.getTranscript(clip.id)
                ?: engine.transcribeClip(clip.id).getOrNull()

            withContext(Dispatchers.Main) {
                if (isDeleting.get() || isDestroyed || isFinishing) return@withContext
                waveformBars = bars
                transcriptState = transcript
                isTranscribing = false
                clipPlayer.loadAndPlay(
                    clip = clip,
                    autoPlay = autoPlay,
                    initialPositionMs = initialPositionMs,
                    initialSpeed = initialSpeed
                ) { err ->
                    statusMessage = err
                }
            }
        }
    }

    private fun runTranscription(clip: SavedClip) {
        if (isDeleting.get()) return
        transcribeJob?.cancel()
        isTranscribing = true
        statusMessage = null
        transcribeJob = lifecycleScope.launch(Dispatchers.IO) {
            val result = engine.transcribeClip(clip.id)
            withContext(Dispatchers.Main) {
                if (isDeleting.get() || isDestroyed || isFinishing) return@withContext
                isTranscribing = false
                result.onSuccess {
                    transcriptState = it
                    statusMessage = "Voice timeline refreshed"
                }.onFailure { err ->
                    statusMessage = err.message ?: "Transcription failed"
                }
            }
        }
    }

    private fun appendTimelineNote(
        speaker: String,
        text: String,
        atPositionMs: Long = clipPlayer.playbackPositionMs.value
    ) {
        val clip = activeClip ?: return
        val cleanText = text.trim()
        if (cleanText.isEmpty()) return

        val existingSegments = transcriptState?.segments.orEmpty()
        val newSeg = TranscriptSegment(
            startTimeMs = atPositionMs,
            endTimeMs = minOf(maxOf(clip.durationMs, atPositionMs + 1_000L), atPositionMs + 5_000L),
            speaker = speaker,
            text = cleanText,
            confidence = 0.98f
        )
        val updatedSegments = (existingSegments + newSeg).sortedBy { it.startTimeMs }
        val updatedTranscript = ClipTranscript(
            clipId = clip.id,
            fullText = updatedSegments.joinToString("\n") { seg ->
                "[${HeSaidSheSaidEngine.formatDurationMs(seg.startTimeMs)}] ${seg.speaker}: ${seg.text}"
            },
            segments = updatedSegments
        )
        transcriptState = updatedTranscript
        lifecycleScope.launch(Dispatchers.IO) {
            withContext(NonCancellable) {
                if (!isDeleting.get()) {
                    engine.saveTranscript(clip.id, updatedTranscript)
                }
            }
        }
        statusMessage = "Added note to the timeline"
    }

    private fun copyTimelineToClipboard() {
        val clip = activeClip ?: return
        val header = "${clip.label} (${formatClipTimestamp(clip.createdAtMillis)} • ${HeSaidSheSaidEngine.formatDurationMs(clip.durationMs)})"
        val body = transcriptState?.fullText?.takeIf { it.isNotBlank() } ?: "No timeline notes recorded yet."
        val summary = "$header\n\n$body"
        runCatching {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Voice Timeline", summary))
            statusMessage = "Copied timeline to clipboard"
        }.onFailure {
            statusMessage = "Unable to copy timeline"
        }
    }

    private fun launchSystemSpeechRecognizer() {
        clipPlayer.pause()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Speak to add a voice note")
        }
        runCatching {
            speechDictationLauncher.launch(intent)
        }.onFailure {
            statusMessage = "Voice dictation isn't available on this device — showing your audio timeline below."
        }
    }

    companion object {
        const val EXTRA_CLIP_ID = "extra_clip_id"
        private const val STATE_CLIP_ID = "state_clip_id"
        private const val STATE_POSITION_MS = "state_position_ms"
        private const val STATE_PLAYBACK_SPEED = "state_playback_speed"
        private const val STATE_IS_PLAYING = "state_is_playing"
    }
}
