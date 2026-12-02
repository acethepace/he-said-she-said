package com.hesaidshesaid.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hesaidshesaid.core.HeSaidSheSaidEngine
import kotlin.math.abs

private val PLAYER_SPEED_OPTIONS = floatArrayOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)

@Composable
internal fun WaveformPlayerCard(
    waveformBars: FloatArray,
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    playbackSpeed: Float,
    onPlayPauseClick: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onRewind10s: () -> Unit,
    onForward10s: () -> Unit,
    onSelectSpeed: (Float) -> Unit
) {
    val progressRatio = if (durationMs > 0L) {
        (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val activeBarColor = MaterialTheme.colorScheme.primary
    val inactiveBarColor = MaterialTheme.colorScheme.surfaceVariant

    ElevatedCard(
        colors = CardDefaults.elevatedCardColors(containerColor = Color(0xFF1D1B20)),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp),
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = "Tap waveform or drag slider to jump anywhere",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            WaveformScrubberCanvas(
                bars = waveformBars,
                progressRatio = progressRatio,
                durationMs = durationMs,
                activeColor = activeBarColor,
                inactiveColor = inactiveBarColor,
                onSeekTo = onSeekTo
            )

            Slider(
                value = if (durationMs > 0L) positionMs.toFloat().coerceIn(0f, durationMs.toFloat()) else 0f,
                onValueChange = { if (durationMs > 0L) onSeekTo(it.toLong()) },
                valueRange = 0f..maxOf(1f, durationMs.toFloat()),
                colors = SliderDefaults.colors(
                    thumbColor = MaterialTheme.colorScheme.primary,
                    activeTrackColor = MaterialTheme.colorScheme.primary,
                    inactiveTrackColor = MaterialTheme.colorScheme.surfaceVariant
                ),
                modifier = Modifier.fillMaxWidth().testTag("player_seek_slider")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${HeSaidSheSaidEngine.formatDurationMs(positionMs)} / ${HeSaidSheSaidEngine.formatDurationMs(durationMs)}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.testTag("player_time_text")
                )
                Text(
                    text = if (isPlaying) "Playing • ${playbackSpeed}x" else "Paused • ${playbackSpeed}x",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            TransportButtonsRow(
                isPlaying = isPlaying,
                onPlayPauseClick = onPlayPauseClick,
                onRewind10s = onRewind10s,
                onForward10s = onForward10s
            )

            SpeedSelectorRow(
                playbackSpeed = playbackSpeed,
                onSelectSpeed = onSelectSpeed
            )
        }
    }
}

@Composable
private fun WaveformScrubberCanvas(
    bars: FloatArray,
    progressRatio: Float,
    durationMs: Long,
    activeColor: Color,
    inactiveColor: Color,
    onSeekTo: (Long) -> Unit
) {
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(72.dp)
            .pointerInput(durationMs) {
                detectTapGestures { tapOffset ->
                    if (durationMs > 0L && size.width > 0) {
                        val fraction = (tapOffset.x / size.width.toFloat()).coerceIn(0f, 1f)
                        onSeekTo((fraction * durationMs).toLong())
                    }
                }
            }
            .testTag("player_waveform")
    ) {
        val count = maxOf(1, bars.size)
        val gapPx = 2.dp.toPx()
        val widthPx = ((size.width - gapPx * (count - 1)) / count).coerceAtLeast(1.5f)
        val activeThreshold = (progressRatio * count).toInt()
        for (idx in 0 until count) {
            val amp = bars[idx].coerceIn(0.05f, 1f)
            val barH = size.height * amp
            val xPos = idx * (widthPx + gapPx)
            val yPos = (size.height - barH) / 2f
            val barTint = if (progressRatio > 0f && idx <= activeThreshold) activeColor else inactiveColor
            drawRoundRect(
                color = barTint,
                topLeft = Offset(xPos, yPos),
                size = Size(widthPx, barH),
                cornerRadius = CornerRadius(widthPx / 2f, widthPx / 2f)
            )
        }
    }
}

@Composable
private fun TransportButtonsRow(
    isPlaying: Boolean,
    onPlayPauseClick: () -> Unit,
    onRewind10s: () -> Unit,
    onForward10s: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        FilledTonalButton(
            onClick = onRewind10s,
            shape = RoundedCornerShape(16.dp),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            modifier = Modifier.testTag("player_rewind_10s")
        ) {
            Icon(imageVector = MaterialVectorIcons.Replay10, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("-10s", maxLines = 1, softWrap = false)
        }

        FilledIconButton(
            onClick = onPlayPauseClick,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            ),
            modifier = Modifier.size(60.dp).testTag("player_play_pause_button")
        ) {
            Icon(
                imageVector = if (isPlaying) MaterialVectorIcons.Pause else Icons.Filled.PlayArrow,
                contentDescription = if (isPlaying) "Pause" else "Play",
                modifier = Modifier.size(30.dp)
            )
        }

        FilledTonalButton(
            onClick = onForward10s,
            shape = RoundedCornerShape(16.dp),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            modifier = Modifier.testTag("player_forward_10s")
        ) {
            Text("+10s", maxLines = 1, softWrap = false)
            Spacer(modifier = Modifier.width(6.dp))
            Icon(imageVector = MaterialVectorIcons.Forward10, contentDescription = null, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun SpeedSelectorRow(
    playbackSpeed: Float,
    onSelectSpeed: (Float) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        for (speed in PLAYER_SPEED_OPTIONS) {
            val selected = abs(playbackSpeed - speed) < 0.01f
            Surface(
                color = if (selected) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                },
                shape = RoundedCornerShape(10.dp),
                border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onSelectSpeed(speed) }
                    .semantics(mergeDescendants = true) {}
                    .testTag("player_speed_${speed}x")
            ) {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 6.dp)) {
                    Text(
                        text = "${speed}x",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }
        }
    }
}
