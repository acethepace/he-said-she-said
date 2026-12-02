package com.hesaidshesaid.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import com.hesaidshesaid.core.ClipTranscript
import com.hesaidshesaid.core.FileClipStorageRepository
import com.hesaidshesaid.core.HeSaidSheSaidEngine
import com.hesaidshesaid.core.SavedClip
import com.hesaidshesaid.core.TranscriptSegment
import java.io.File
import kotlin.math.abs
import kotlin.math.sin

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClipPlayerScreen(
    clip: SavedClip?,
    waveformBars: FloatArray,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    playbackSpeed: Float,
    transcript: ClipTranscript?,
    isTranscribing: Boolean,
    statusMessage: String?,
    onBackClick: () -> Unit,
    onDeleteClick: () -> Unit,
    onPlayPauseClick: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onRewind10s: () -> Unit,
    onForward10s: () -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onReTranscribeClick: () -> Unit,
    onLiveDictateClick: () -> Unit,
    onRenameClip: (String) -> Unit = {},
    onAddTextNote: (Long, String) -> Unit = { _, _ -> },
    onShareClick: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val totalDurationMs = maxOf(durationMs, clip?.durationMs ?: 0L)
    var showRenameDialog by rememberSaveable { mutableStateOf(false) }
    var renameText by rememberSaveable(clip?.id, clip?.label) { mutableStateOf(clip?.label.orEmpty()) }
    var showAddNoteDialog by rememberSaveable { mutableStateOf(false) }
    var noteTimestampMs by rememberSaveable { mutableStateOf(0L) }
    var noteText by rememberSaveable { mutableStateOf("") }

    val titleText = clip?.label
        ?.takeIf { it.isNotBlank() && it != FileClipStorageRepository.DEFAULT_CLIP_LABEL }
        ?: "Saved Recording"

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.smallTopAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background,
                    titleContentColor = MaterialTheme.colorScheme.onBackground
                ),
                navigationIcon = {
                    IconButton(
                        onClick = onBackClick,
                        modifier = Modifier.testTag("player_back_button")
                    ) {
                        Icon(imageVector = MaterialVectorIcons.ArrowBack, contentDescription = "Back")
                    }
                },
                title = {
                    Column {
                        Text(
                            text = titleText,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (clip != null) {
                            Text(
                                text = "${formatClipTimestamp(clip.createdAtMillis)} • ${HeSaidSheSaidEngine.formatDurationMs(totalDurationMs)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                actions = {
                    if (clip != null) {
                        IconButton(
                            onClick = {
                                renameText = if (clip.label == FileClipStorageRepository.DEFAULT_CLIP_LABEL) {
                                    ""
                                } else {
                                    clip.label
                                }
                                showRenameDialog = true
                            },
                            modifier = Modifier.testTag("player_rename_button")
                        ) {
                            Icon(
                                imageVector = MaterialVectorIcons.Edit,
                                contentDescription = "Rename clip",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = onShareClick,
                            modifier = Modifier.testTag("player_share_button")
                        ) {
                            Icon(
                                imageVector = MaterialVectorIcons.Share,
                                contentDescription = "Copy timeline",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = onDeleteClick,
                            modifier = Modifier.testTag("player_delete_button")
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Delete,
                                contentDescription = "Delete clip",
                                tint = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        if (clip == null) {
            Box(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                contentAlignment = Alignment.Center
            ) {
                Text("Clip not found", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@Scaffold
        }

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp)
        ) {
            val isLandscape = maxWidth > maxHeight
            if (isLandscape) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .verticalScroll(rememberScrollState())
                            .padding(bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        WaveformPlayerCard(
                            waveformBars = waveformBars,
                            isPlaying = isPlaying,
                            positionMs = positionMs,
                            durationMs = totalDurationMs,
                            playbackSpeed = playbackSpeed,
                            onPlayPauseClick = onPlayPauseClick,
                            onSeekTo = onSeekTo,
                            onRewind10s = onRewind10s,
                            onForward10s = onForward10s,
                            onSelectSpeed = onSelectSpeed
                        )
                        PlayerStatusBanner(statusMessage = statusMessage)
                    }

                    TranscriptPanel(
                        transcript = transcript,
                        positionMs = positionMs,
                        isTranscribing = isTranscribing,
                        onReTranscribeClick = onReTranscribeClick,
                        onLiveDictateClick = onLiveDictateClick,
                        onAddTextNoteClick = {
                            noteTimestampMs = positionMs
                            noteText = ""
                            showAddNoteDialog = true
                        },
                        onSegmentClick = { onSeekTo(it.startTimeMs) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .padding(bottom = 8.dp)
                    )
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    WaveformPlayerCard(
                        waveformBars = waveformBars,
                        isPlaying = isPlaying,
                        positionMs = positionMs,
                        durationMs = totalDurationMs,
                        playbackSpeed = playbackSpeed,
                        onPlayPauseClick = onPlayPauseClick,
                        onSeekTo = onSeekTo,
                        onRewind10s = onRewind10s,
                        onForward10s = onForward10s,
                        onSelectSpeed = onSelectSpeed
                    )

                    PlayerStatusBanner(statusMessage = statusMessage)

                    TranscriptPanel(
                        transcript = transcript,
                        positionMs = positionMs,
                        isTranscribing = isTranscribing,
                        onReTranscribeClick = onReTranscribeClick,
                        onLiveDictateClick = onLiveDictateClick,
                        onAddTextNoteClick = {
                            noteTimestampMs = positionMs
                            noteText = ""
                            showAddNoteDialog = true
                        },
                        onSegmentClick = { onSeekTo(it.startTimeMs) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(bottom = 12.dp)
                    )
                }
            }
        }
    }

    if (showRenameDialog) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            containerColor = Color(0xFF1D1B20),
            title = { Text("Rename Recording") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("Clip title") },
                    placeholder = { Text("e.g., Kitchen Discussion") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("rename_clip_input")
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onRenameClip(renameText)
                        showRenameDialog = false
                    },
                    modifier = Modifier.testTag("rename_clip_confirm_button")
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showAddNoteDialog) {
        AlertDialog(
            onDismissRequest = { showAddNoteDialog = false },
            containerColor = Color(0xFF1D1B20),
            title = { Text("Add Note at ${HeSaidSheSaidEngine.formatDurationMs(noteTimestampMs)}") },
            text = {
                OutlinedTextField(
                    value = noteText,
                    onValueChange = { noteText = it },
                    label = { Text("Conversation note") },
                    placeholder = { Text("Type what was said at this moment...") },
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth().testTag("add_note_input")
                )
            },
            confirmButton = {
                TextButton(
                    enabled = noteText.isNotBlank(),
                    onClick = {
                        val trimmed = noteText.trim()
                        if (trimmed.isNotEmpty()) {
                            onAddTextNote(noteTimestampMs, trimmed)
                            noteText = ""
                            showAddNoteDialog = false
                        }
                    },
                    modifier = Modifier.testTag("add_note_confirm_button")
                ) {
                    Text("Add Note")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddNoteDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun PlayerStatusBanner(statusMessage: String?) {
    if (statusMessage.isNullOrBlank()) return
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .testTag("player_status_banner")
    ) {
        Text(
            text = statusMessage,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
        )
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
fun ClipPlayerScreenPreview() {
    val sampleClip = SavedClip(
        id = "clip_1700000090000_0001",
        file = File("clip_1700000090000_0001.wav"),
        fileName = "clip_1700000090000_0001.wav",
        createdAtMillis = 1_700_000_090_000L,
        durationMs = 45_000L,
        sampleCount = 45 * 16_000,
        sampleRateHz = 16_000,
        label = "Saved Clip",
        fileSizeBytes = 1_440_044L
    )
    val bars = FloatArray(64) { i ->
        (0.18f + 0.72f * abs(sin(i * 0.35)).toFloat()).coerceIn(0.08f, 1f)
    }
    val transcript = ClipTranscript(
        clipId = sampleClip.id,
        fullText = "Sample transcript",
        segments = listOf(
            TranscriptSegment(
                startTimeMs = 0L,
                endTimeMs = 9_000L,
                speaker = "Speaker 1",
                text = "Clear, expressive speech captured in this part of the conversation.",
                confidence = 0.91f
            ),
            TranscriptSegment(
                startTimeMs = 9_000L,
                endTimeMs = 21_000L,
                speaker = "Speaker 2",
                text = "Back-and-forth discussion continues — tap to listen or add a voice note.",
                confidence = 0.87f
            ),
            TranscriptSegment(
                startTimeMs = 22_500L,
                endTimeMs = 34_000L,
                speaker = "Voice Note",
                text = "Picked up dinner ingredients and agreed to meet at 6:30 PM.",
                confidence = 0.96f
            )
        )
    )

    HeSaidSheSaidTheme(useDynamicColor = false) {
        ClipPlayerScreen(
            clip = sampleClip,
            waveformBars = bars,
            isPlaying = true,
            positionMs = 12_000L,
            durationMs = 45_000L,
            playbackSpeed = 1.25f,
            transcript = transcript,
            isTranscribing = false,
            statusMessage = null,
            onBackClick = {},
            onDeleteClick = {},
            onPlayPauseClick = {},
            onSeekTo = {},
            onRewind10s = {},
            onForward10s = {},
            onSelectSpeed = {},
            onReTranscribeClick = {},
            onLiveDictateClick = {}
        )
    }
}
