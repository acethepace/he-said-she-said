package com.hesaidshesaid.ui

import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hesaidshesaid.core.EngineUiState
import com.hesaidshesaid.core.HeSaidSheSaidEngine
import com.hesaidshesaid.core.SavedClip
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Material3DarkColorScheme = darkColorScheme(
    primary = Color(0xFFD0BCFF),
    onPrimary = Color(0xFF381E72),
    primaryContainer = Color(0xFF4F378B),
    onPrimaryContainer = Color(0xFFEADDFF),
    secondary = Color(0xFFCCC2DC),
    onSecondary = Color(0xFF332D41),
    secondaryContainer = Color(0xFF4A4458),
    onSecondaryContainer = Color(0xFFE8DEF8),
    tertiary = Color(0xFFEFB8C8),
    onTertiary = Color(0xFF492532),
    tertiaryContainer = Color(0xFF633B48),
    onTertiaryContainer = Color(0xFFFFD8E4),
    background = Color(0xFF141218),
    onBackground = Color(0xFFE6E0E9),
    surface = Color(0xFF141218),
    onSurface = Color(0xFFE6E0E9),
    surfaceVariant = Color(0xFF49454F),
    onSurfaceVariant = Color(0xFFCAC4D0),
    outline = Color(0xFF938F99),
    outlineVariant = Color(0xFF49454F),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF8C1D18),
    onErrorContainer = Color(0xFFF9DEDC)
)

@Composable
fun HeSaidSheSaidTheme(
    useDynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = if (useDynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        dynamicDarkColorScheme(context)
    } else {
        Material3DarkColorScheme
    }
    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HeSaidSheSaidScreen(
    uiState: EngineUiState,
    playingClipId: String?,
    onToggleListening: () -> Unit,
    onSaveClick: () -> Unit,
    onSimulateAudioClick: () -> Unit,
    onClearBufferClick: () -> Unit,
    onPlayClipClick: (SavedClip) -> Unit,
    onDeleteClipClick: (SavedClip) -> Unit,
    playbackPositionMs: Long = 0L,
    playbackProgress: Float = 0f,
    isBatteryOptimizationIgnored: Boolean = false,
    onRequestBatteryOptimizationExemption: () -> Unit = {},
    modifier: Modifier = Modifier
) {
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
                    AppBrandLogo(
                        isListening = uiState.isListening,
                        modifier = Modifier
                            .padding(start = 12.dp, end = 6.dp)
                            .size(42.dp)
                    )
                },
                title = {
                    Column {
                        Text(
                            text = "He Said, She Said",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "Keeps the last 5 minutes of audio",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1
                        )
                    }
                },
                actions = {
                    ListeningStatusPill(
                        isListening = uiState.isListening,
                        modifier = Modifier.padding(end = 12.dp)
                    )
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            BatteryExemptionBanner(
                isBatteryOptimizationIgnored = isBatteryOptimizationIgnored,
                onClick = onRequestBatteryOptimizationExemption
            )

            RollingBufferHeroCard(uiState = uiState)

            Button(
                onClick = onSaveClick,
                enabled = !uiState.isSaving,
                shape = RoundedCornerShape(20.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                ),
                elevation = ButtonDefaults.buttonElevation(defaultElevation = 3.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(54.dp)
                    .testTag("save_button")
            ) {
                Icon(
                    imageVector = MaterialVectorIcons.HistorySave,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (uiState.isSaving) "Saving Clip..." else "Save Last 5 Minutes",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
            }

            SecondaryControlsRow(
                isListening = uiState.isListening,
                hasBufferedAudio = uiState.bufferedSamples > 0,
                onToggleListening = onToggleListening,
                onSimulateAudioClick = onSimulateAudioClick,
                onClearBufferClick = onClearBufferClick
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Saved Clips (${uiState.savedClips.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                if (uiState.savedClips.isNotEmpty()) {
                    Text(
                        text = "Tap any clip to listen",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (uiState.savedClips.isEmpty()) {
                ElevatedCard(
                    colors = CardDefaults.elevatedCardColors(
                        containerColor = Color(0xFF1D1B20)
                    ),
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(bottom = 12.dp)
                        .testTag("saved_clips_list")
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = CircleShape,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = MaterialVectorIcons.GraphicEq,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.size(24.dp)
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = "No saved moments yet",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "Tap Save Last 5 Minutes anytime to keep a conversation, or tap Try Sample to test it out.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .testTag("saved_clips_list"),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 14.dp)
                ) {
                    items(uiState.savedClips, key = { it.id }) { clip ->
                        val isClipPlaying = playingClipId == clip.id
                        MaterialSavedClipCard(
                            clip = clip,
                            isPlaying = isClipPlaying,
                            playbackPositionMs = if (isClipPlaying) playbackPositionMs else 0L,
                            playbackProgress = if (isClipPlaying) playbackProgress else 0f,
                            onPlayClick = { onPlayClipClick(clip) },
                            onDeleteClick = { onDeleteClipClick(clip) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ListeningStatusPill(
    isListening: Boolean,
    modifier: Modifier = Modifier
) {
    val containerColor = if (isListening) {
        Color(0xFF1B5E20).copy(alpha = 0.45f)
    } else {
        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
    }
    val contentColor = if (isListening) {
        Color(0xFF81C784)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        color = containerColor,
        shape = RoundedCornerShape(999.dp),
        modifier = modifier
            .semantics(mergeDescendants = true) {}
            .testTag("status_badge")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(contentColor)
            )
            Text(
                text = if (isListening) "LISTENING" else "IDLE",
                color = contentColor,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
private fun BatteryExemptionBanner(
    isBatteryOptimizationIgnored: Boolean,
    onClick: () -> Unit
) {
    val containerColor = if (isBatteryOptimizationIgnored) {
        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)
    } else {
        MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.65f)
    }
    val contentColor = if (isBatteryOptimizationIgnored) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onTertiaryContainer
    }
    val text = if (isBatteryOptimizationIgnored) {
        "Always-on background listening is active"
    } else {
        "Keep listening when screen is off • Tap to enable"
    }

    Surface(
        color = containerColor,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = !isBatteryOptimizationIgnored, onClick = onClick)
            .semantics(mergeDescendants = true) {}
            .testTag("battery_optimization_chip")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = MaterialVectorIcons.ShieldBolt,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = text,
                color = contentColor,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun RollingBufferHeroCard(uiState: EngineUiState) {
    val progress = uiState.windowFillRatio.coerceIn(0f, 1f)
    val bufferedStr = HeSaidSheSaidEngine.formatDurationMs(uiState.bufferedDurationMs)
    val maxStr = HeSaidSheSaidEngine.formatDurationMs(uiState.maxDurationMs)
    val primaryColor = MaterialTheme.colorScheme.primary
    val trackColor = MaterialTheme.colorScheme.surfaceVariant
    val secondaryColor = MaterialTheme.colorScheme.tertiary

    ElevatedCard(
        colors = CardDefaults.elevatedCardColors(
            containerColor = Color(0xFF1D1B20)
        ),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp),
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(104.dp)
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val strokePx = 10.dp.toPx()
                        val inset = strokePx / 2f
                        val arcSize = Size(size.width - strokePx, size.height - strokePx)
                        drawArc(
                            color = trackColor,
                            startAngle = -90f,
                            sweepAngle = 360f,
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = strokePx, cap = StrokeCap.Round)
                        )
                        if (progress > 0f) {
                            drawArc(
                                color = primaryColor,
                                startAngle = -90f,
                                sweepAngle = 360f * progress,
                                useCenter = false,
                                topLeft = Offset(inset, inset),
                                size = arcSize,
                                style = Stroke(width = strokePx, cap = StrokeCap.Round)
                            )
                        }
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = bufferedStr,
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = if (uiState.bufferedSamples > 0) "READY" else "IDLE",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "Recent Audio Memory",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "$bufferedStr / $maxStr",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.testTag("buffered_duration_text")
                    )

                    LinearProgressIndicator(
                        progress = progress,
                        color = primaryColor,
                        trackColor = trackColor,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .testTag("window_progress_bar")
                    )

                    // Equalizer bar visualization + measurable LinearProgressIndicator for Audio Level
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val level = (uiState.currentRmsLevel * 3f).coerceIn(0f, 1f)
                        Text(
                            text = "Mic",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        AudioLevelBars(
                            level = level,
                            activeColor = secondaryColor,
                            inactiveColor = trackColor,
                            modifier = Modifier.size(width = 36.dp, height = 16.dp)
                        )
                        LinearProgressIndicator(
                            progress = level,
                            color = secondaryColor,
                            trackColor = trackColor,
                            modifier = Modifier
                                .weight(1f)
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .testTag("amplitude_meter")
                        )
                    }
                }
            }

            // Embedded status/error banner
            val error = uiState.lastErrorMessage
            val isError = !error.isNullOrBlank()
            val message = if (isError) error!! else uiState.lastStatusMessage
            Surface(
                color = if (isError) {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics(mergeDescendants = true) {}
                    .testTag("status_message_banner")
            ) {
                Text(
                    text = message,
                    color = if (isError) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun AudioLevelBars(
    level: Float,
    activeColor: Color,
    inactiveColor: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val barCount = 6
        val spacing = 2.dp.toPx()
        val barWidth = (size.width - spacing * (barCount - 1)) / barCount
        val weights = floatArrayOf(0.45f, 0.8f, 1.0f, 0.7f, 0.9f, 0.55f)
        for (i in 0 until barCount) {
            val threshold = (i + 1).toFloat() / barCount.toFloat()
            val isActive = level >= threshold * 0.65f && level > 0.02f
            val h = size.height * if (isActive) (0.35f + 0.65f * weights[i] * level).coerceAtMost(1f) else 0.25f
            val x = i * (barWidth + spacing)
            val y = (size.height - h) / 2f
            drawRoundRect(
                color = if (isActive) activeColor else inactiveColor,
                topLeft = Offset(x, y),
                size = Size(barWidth, h),
                cornerRadius = CornerRadius(barWidth / 2f, barWidth / 2f)
            )
        }
    }
}

@Composable
private fun SecondaryControlsRow(
    isListening: Boolean,
    hasBufferedAudio: Boolean,
    onToggleListening: () -> Unit,
    onSimulateAudioClick: () -> Unit,
    onClearBufferClick: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        FilledTonalButton(
            onClick = onToggleListening,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .weight(1f)
                .height(42.dp)
                .testTag("toggle_listen_button")
        ) {
            Icon(
                imageVector = if (isListening) MaterialVectorIcons.Pause else MaterialVectorIcons.Mic,
                contentDescription = null,
                modifier = Modifier.size(17.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = if (isListening) "Pause" else "Listen",
                maxLines = 1,
                softWrap = false
            )
        }

        FilledTonalButton(
            onClick = onSimulateAudioClick,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .weight(1.3f)
                .height(42.dp)
                .testTag("simulate_audio_button")
        ) {
            Icon(
                imageVector = MaterialVectorIcons.GraphicEq,
                contentDescription = null,
                modifier = Modifier.size(17.dp)
            )
            Spacer(modifier = Modifier.width(5.dp))
            Text(
                text = "Try Sample",
                maxLines = 1,
                softWrap = false
            )
        }

        OutlinedButton(
            onClick = onClearBufferClick,
            enabled = hasBufferedAudio,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier
                .weight(0.95f)
                .height(42.dp)
                .testTag("clear_buffer_button")
        ) {
            Icon(
                imageVector = Icons.Filled.Clear,
                contentDescription = null,
                modifier = Modifier.size(17.dp)
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = "Reset",
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun MaterialSavedClipCard(
    clip: SavedClip,
    isPlaying: Boolean,
    playbackPositionMs: Long,
    playbackProgress: Float,
    onPlayClick: () -> Unit,
    onDeleteClick: () -> Unit
) {
    val badgeBg = MaterialTheme.colorScheme.primaryContainer
    val badgeFg = MaterialTheme.colorScheme.onPrimaryContainer

    ElevatedCard(
        colors = CardDefaults.elevatedCardColors(
            containerColor = Color(0xFF1D1B20)
        ),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .clickable(onClick = onPlayClick)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    color = badgeBg,
                    shape = CircleShape,
                    modifier = Modifier.size(42.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = MaterialVectorIcons.GraphicEq,
                            contentDescription = null,
                            tint = badgeFg,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            color = badgeBg,
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.weight(1f, fill = false)
                        ) {
                            Text(
                                text = clip.label,
                                color = badgeFg,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                        Text(
                            text = HeSaidSheSaidEngine.formatDurationMs(clip.durationMs),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            softWrap = false
                        )
                    }

                    Text(
                        text = "${formatFriendlyTimestamp(clip.createdAtMillis)} • Audio & notes",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    FilledIconButton(
                        onClick = onPlayClick,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = if (isPlaying) {
                                MaterialTheme.colorScheme.tertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.primaryContainer
                            },
                            contentColor = if (isPlaying) {
                                MaterialTheme.colorScheme.onTertiaryContainer
                            } else {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            }
                        ),
                        modifier = Modifier
                            .size(38.dp)
                            .testTag("play_clip_${clip.id}")
                    ) {
                        Icon(
                            imageVector = if (isPlaying) MaterialVectorIcons.Stop else Icons.Filled.PlayArrow,
                            contentDescription = if (isPlaying) "Stop playback" else "Play clip",
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    IconButton(
                        onClick = onDeleteClick,
                        modifier = Modifier
                            .size(38.dp)
                            .testTag("delete_clip_${clip.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Delete,
                            contentDescription = "Delete clip",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            if (isPlaying) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    LinearProgressIndicator(
                        progress = playbackProgress.coerceIn(0f, 1f),
                        color = MaterialTheme.colorScheme.tertiary,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .weight(1f)
                            .height(5.dp)
                            .clip(RoundedCornerShape(3.dp))
                    )
                    Text(
                        text = "${HeSaidSheSaidEngine.formatDurationMs(playbackPositionMs)} / ${HeSaidSheSaidEngine.formatDurationMs(clip.durationMs)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
            }
        }
    }
}

/**
 * Standard 24dp Material Symbols vector paths built directly with Compose vector primitives
 * so no extra `material-icons-extended` dependency is required.
 */
internal object MaterialVectorIcons {
    val Mic: ImageVector by lazy {
        materialIcon("Mic", "M12,14c1.66,0 3,-1.34 3,-3V5c0,-1.66 -1.34,-3 -3,-3S9,3.34 9,5v6c0,1.66 1.34,3 3,3zM17,11c0,2.76 -2.24,5 -5,5s-5,-2.24 -5,-5H5c0,3.53 2.61,6.43 6,6.92V21h2v-3.08c3.39,-0.49 6,-3.39 6,-6.92h-2z")
    }

    val GraphicEq: ImageVector by lazy {
        materialIcon("GraphicEq", "M7,18h2V6H7v12zM11,22h2V2h-2v20zM3,14h2v-4H3v4zM15,18h2V6h-2v12zM19,10v4h2v-4h-2z")
    }

    val Pause: ImageVector by lazy {
        materialIcon("Pause", "M6,19h4V5H6v14zM14,5v14h4V5h-4z")
    }

    val Stop: ImageVector by lazy {
        materialIcon("Stop", "M6,6h12v12H6z")
    }

    val HistorySave: ImageVector by lazy {
        materialIcon("HistorySave", "M17,3H5c-1.11,0 -2,0.9 -2,2v14c0,1.1 0.89,2 2,2h14c1.1,0 2,-0.9 2,-2V7l-4,-4zM12,19c-1.66,0 -3,-1.34 -3,-3s1.34,-3 3,-3 3,1.34 3,3 -1.34,3 -3,3zM15,9H5V5h10v4z")
    }

    val ShieldBolt: ImageVector by lazy {
        materialIcon("ShieldBolt", "M12,1L3,5v6c0,5.55 3.84,10.74 9,12 5.16,-1.26 9,-6.45 9,-12V5l-9,-4zM11,17v-4H8l5,-7v4h3l-5,7z")
    }

    val ArrowBack: ImageVector by lazy {
        materialIcon("ArrowBack", "M20,11H7.83l5.59,-5.59L12,4l-8,8 8,8 1.41,-1.41L7.83,13H20v-2z")
    }

    val Replay10: ImageVector by lazy {
        materialIcon("Replay10", "M11.99,5V1l-5,5 5,5V7c3.31,0 6,2.69 6,6s-2.69,6 -6,6 -6,-2.69 -6,-6h-2c0,4.42 3.58,8 8,8s8,-3.58 8,-8 -3.58,-8 -8,-8z")
    }

    val Forward10: ImageVector by lazy {
        materialIcon("Forward10", "M18,13c0,3.31 -2.69,6 -6,6s-6,-2.69 -6,-6 2.69,-6 6,-6v4l5,-5 -5,-5v4c-4.42,0 -8,3.58 -8,8s3.58,8 8,8 8,-3.58 8,-8h-2z")
    }

    val RecordVoiceOver: ImageVector by lazy {
        materialIcon("RecordVoiceOver", "M9,13c2.21,0 4,-1.79 4,-4s-1.79,-4 -4,-4 -4,1.79 -4,4 1.79,4 4,4zM9,15c-2.67,0 -8,1.34 -8,4v2h16v-2c0,-2.66 -5.33,-4 -8,-4zM16.76,5.36l-1.68,1.69c0.84,1.18 0.84,2.71 0,3.89l1.68,1.69c2.02,-2.02 2.02,-5.07 0,-7.27zM20.07,2l-1.63,1.63c2.77,3.02 2.77,7.56 0,10.74L20.07,16c3.9,-3.89 3.91,-9.95 0,-14z")
    }

    val Edit: ImageVector by lazy {
        materialIcon("Edit", "M3,17.25V21h3.75L17.81,9.94l-3.75,-3.75L3,17.25zM20.71,7.04c0.39,-0.39 0.39,-1.02 0,-1.41l-2.34,-2.34c-0.39,-0.39 -1.02,-0.39 -1.41,0l-1.83,1.83 3.75,3.75 1.83,-1.83z")
    }

    val Share: ImageVector by lazy {
        materialIcon("Share", "M18,16.08c-0.76,0 -1.44,0.3 -1.96,0.77L8.91,12.7c0.05,-0.23 0.09,-0.46 0.09,-0.7s-0.04,-0.47 -0.09,-0.7l7.05,-4.11c0.54,0.5 1.25,0.81 2.04,0.81 1.66,0 3,-1.34 3,-3s-1.34,-3 -3,-3 -3,1.34 -3,3c0,0.24 0.04,0.47 0.09,0.7L8.04,9.81C7.5,9.31 6.79,9 6,9c-1.66,0 -3,1.34 -3,3s1.34,3 3,3c0.79,0 1.5,-0.31 2.04,-0.81l7.12,4.16c-0.05,0.21 -0.08,0.43 -0.08,0.65 0,1.61 1.31,2.92 2.92,2.92 1.61,0 2.92,-1.31 2.92,-2.92s-1.31,-2.92 -2.92,-2.92z")
    }

    val Refresh: ImageVector by lazy {
        materialIcon("Refresh", "M17.65,6.35C16.2,4.9 14.21,4 12,4c-4.42,0 -7.99,3.58 -7.99,8s3.57,8 7.99,8c3.73,0 6.84,-2.55 7.73,-6h-2.08c-0.82,2.33 -3.04,4 -5.65,4 -3.31,0 -6,-2.69 -6,-6s2.69,-6 6,-6c1.66,0 3.14,0.69 4.22,1.78L13,11h7V4l-2.35,2.35z")
    }

    val NoteAdd: ImageVector by lazy {
        materialIcon("NoteAdd", "M19,13h-6v6h-2v-6H5v-2h6V5h2v6h6v2z")
    }

    private fun materialIcon(name: String, pathData: String): ImageVector {
        return ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        ).addPath(
            pathData = addPathNodes(pathData),
            fill = SolidColor(Color.Black)
        ).build()
    }
}

@Composable
private fun AppBrandLogo(
    isListening: Boolean,
    modifier: Modifier = Modifier
) {
    val bgColor = if (isListening) Color(0xFF35235B) else Color(0xFF282432)
    val arcColor = if (isListening) Color(0xFFD0BCFF) else Color(0xFF9E94B8)
    val barColor = if (isListening) Color(0xFFEFB8C8) else Color(0xFF8A7A86)
    val micColor = Color(0xFFF5EEFF)

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            drawCircle(color = Color(0xFF1E1633))
            drawCircle(color = bgColor, radius = w * 0.42f)

            val arcStroke = (w * 0.08f).coerceAtLeast(2.dp.toPx())
            val arcInset = w * 0.16f
            val arcSize = Size(w - arcInset * 2f, h - arcInset * 2f)
            drawArc(
                color = arcColor,
                startAngle = 140f,
                sweepAngle = -280f,
                useCenter = false,
                topLeft = Offset(arcInset, arcInset),
                size = arcSize,
                style = Stroke(width = arcStroke, cap = StrokeCap.Round)
            )

            val tipX = w * 0.24f
            val tipY = h * 0.28f
            val arrowPath = Path().apply {
                moveTo(tipX - w * 0.01f, tipY - h * 0.12f)
                lineTo(tipX, tipY)
                lineTo(tipX + w * 0.12f, tipY + h * 0.01f)
            }
            drawPath(
                path = arrowPath,
                color = arcColor,
                style = Stroke(width = arcStroke, cap = StrokeCap.Round, join = StrokeJoin.Round)
            )

            val tickStroke = (w * 0.055f).coerceAtLeast(1.5.dp.toPx())
            drawLine(
                color = barColor,
                start = Offset(w * 0.30f, h * 0.43f),
                end = Offset(w * 0.30f, h * 0.57f),
                strokeWidth = tickStroke,
                cap = StrokeCap.Round
            )
            drawLine(
                color = barColor,
                start = Offset(w * 0.70f, h * 0.43f),
                end = Offset(w * 0.70f, h * 0.57f),
                strokeWidth = tickStroke,
                cap = StrokeCap.Round
            )
        }
        Icon(
            imageVector = MaterialVectorIcons.Mic,
            contentDescription = null,
            tint = micColor,
            modifier = Modifier.size(18.dp)
        )
    }
}

private fun formatFriendlyTimestamp(epochMillis: Long): String {
    return SimpleDateFormat("MMM d, h:mm a", Locale.US).format(Date(epochMillis))
}

internal fun formatClipTimestamp(epochMillis: Long): String = formatFriendlyTimestamp(epochMillis)

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
fun HeSaidSheSaidListeningPreview() {
    val sampleClips = listOf(
        SavedClip(
            id = "clip_1700000225000_0002",
            file = File("clip_1700000225000_0002.wav"),
            fileName = "clip_1700000225000_0002.wav",
            createdAtMillis = 1_700_000_225_000L,
            durationMs = 300_000L,
            sampleCount = 300 * 16_000,
            sampleRateHz = 16_000,
            label = "Saved Clip",
            fileSizeBytes = 9_600_044L
        ),
        SavedClip(
            id = "clip_1700000090000_0001",
            file = File("clip_1700000090000_0001.wav"),
            fileName = "clip_1700000090000_0001.wav",
            createdAtMillis = 1_700_000_090_000L,
            durationMs = 90_000L,
            sampleCount = 90 * 16_000,
            sampleRateHz = 16_000,
            label = "Saved Clip",
            fileSizeBytes = 2_880_044L
        )
    )
    HeSaidSheSaidTheme(useDynamicColor = false) {
        HeSaidSheSaidScreen(
            uiState = EngineUiState(
                isListening = true,
                bufferedSamples = 225 * 16_000,
                bufferedDurationMs = 225_000L,
                windowFillRatio = 0.75f,
                currentRmsLevel = 0.22f,
                savedClips = sampleClips,
                lastStatusMessage = "Listening quietly — always keeping the last 5 minutes"
            ),
            playingClipId = sampleClips.first().id,
            playbackPositionMs = 126_000L,
            playbackProgress = 0.42f,
            onToggleListening = {},
            onSaveClick = {},
            onSimulateAudioClick = {},
            onClearBufferClick = {},
            onPlayClipClick = {},
            onDeleteClipClick = {},
            isBatteryOptimizationIgnored = true
        )
    }
}

@Preview(showBackground = true, widthDp = 390, heightDp = 844)
@Composable
fun HeSaidSheSaidIdleEmptyPreview() {
    HeSaidSheSaidTheme(useDynamicColor = false) {
        HeSaidSheSaidScreen(
            uiState = EngineUiState(
                isListening = false,
                bufferedDurationMs = 0L,
                savedClips = emptyList(),
                lastStatusMessage = "Ready — tap Listen to start"
            ),
            playingClipId = null,
            onToggleListening = {},
            onSaveClick = {},
            onSimulateAudioClick = {},
            onClearBufferClick = {},
            onPlayClipClick = {},
            onDeleteClipClick = {},
            isBatteryOptimizationIgnored = false
        )
    }
}
