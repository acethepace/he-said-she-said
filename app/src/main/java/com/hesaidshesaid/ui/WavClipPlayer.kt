package com.hesaidshesaid.ui

import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.PlaybackParams
import com.hesaidshesaid.core.SavedClip
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Single-clip WAV player wrapped around [MediaPlayer] with explicit speech/media
 * [AudioAttributes], seek/skip controls, playback speed adjustment, and live progress tracking.
 */
class WavClipPlayer {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var mediaPlayer: MediaPlayer? = null
    private var progressJob: Job? = null

    private val _playingClipId = MutableStateFlow<String?>(null)
    val playingClipId: StateFlow<String?> = _playingClipId.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    private val _playbackPositionMs = MutableStateFlow(0L)
    val playbackPositionMs: StateFlow<Long> = _playbackPositionMs.asStateFlow()

    private val _playbackProgress = MutableStateFlow(0f)
    val playbackProgress: StateFlow<Float> = _playbackProgress.asStateFlow()

    private val _playbackSpeed = MutableStateFlow(1.0f)
    val playbackSpeed: StateFlow<Float> = _playbackSpeed.asStateFlow()

    fun loadAndPlay(
        clip: SavedClip,
        autoPlay: Boolean = true,
        initialPositionMs: Long = 0L,
        initialSpeed: Float = _playbackSpeed.value,
        onError: (String) -> Unit = {}
    ) {
        stop()

        if (!clip.file.exists()) {
            onError("Audio file no longer exists on disk")
            return
        }

        try {
            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(clip.file.absolutePath)
                setOnCompletionListener {
                    progressJob?.cancel()
                    progressJob = null
                    _isPlaying.value = false
                    _playbackPositionMs.value = 0L
                    _playbackProgress.value = 0f
                    runCatching { seekTo(0) }
                }
                setOnErrorListener { _, _, _ ->
                    stop()
                    onError("Unable to play clip ${clip.fileName}")
                    true
                }
                prepare()
                setVolume(1.0f, 1.0f)
            }

            val totalDurationMs = maxOf(
                1L,
                player.duration.toLong().takeIf { it > 0L } ?: clip.durationMs
            )
            val normalizedSpeed = initialSpeed.coerceIn(0.5f, 2.5f)
            val startPosMs = initialPositionMs.coerceIn(0L, totalDurationMs)
            if (startPosMs > 0L) {
                runCatching { player.seekTo(startPosMs.toInt()) }
            }

            mediaPlayer = player
            _playingClipId.value = clip.id
            _durationMs.value = totalDurationMs
            _playbackSpeed.value = normalizedSpeed
            _playbackPositionMs.value = startPosMs
            _playbackProgress.value = (startPosMs.toFloat() / totalDurationMs.toFloat()).coerceIn(0f, 1f)

            if (autoPlay) {
                applySpeedToPlayer(player, normalizedSpeed, preservePausedState = false)
                player.start()
                _isPlaying.value = true
                startProgressTicker(player, totalDurationMs)
            } else {
                applySpeedToPlayer(player, normalizedSpeed, preservePausedState = true)
                _isPlaying.value = false
            }
        } catch (t: Throwable) {
            stop()
            onError(t.message ?: "Playback error")
        }
    }

    fun pause() {
        val player = mediaPlayer ?: return
        runCatching {
            if (player.isPlaying) {
                player.pause()
            }
        }
        progressJob?.cancel()
        progressJob = null
        _isPlaying.value = false
    }

    fun togglePlayPause(clip: SavedClip, onError: (String) -> Unit = {}) {
        val player = mediaPlayer
        if (_playingClipId.value != clip.id || player == null) {
            loadAndPlay(clip, autoPlay = true, onError = onError)
            return
        }

        runCatching {
            if (player.isPlaying) {
                player.pause()
                _isPlaying.value = false
                progressJob?.cancel()
                progressJob = null
            } else {
                applySpeedToPlayer(player, _playbackSpeed.value, preservePausedState = false)
                player.start()
                _isPlaying.value = true
                startProgressTicker(player, _durationMs.value.coerceAtLeast(1L))
            }
        }.onFailure { err ->
            stop()
            onError(err.message ?: "Playback error")
        }
    }

    fun togglePlay(clip: SavedClip, onError: (String) -> Unit = {}) {
        if (_playingClipId.value == clip.id && _isPlaying.value) {
            stop()
        } else {
            loadAndPlay(clip, autoPlay = true, onError = onError)
        }
    }

    fun seekTo(positionMs: Long) {
        val duration = _durationMs.value.coerceAtLeast(1L)
        val clamped = positionMs.coerceIn(0L, duration)
        _playbackPositionMs.value = clamped
        _playbackProgress.value = (clamped.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
        runCatching {
            mediaPlayer?.seekTo(clamped.toInt())
        }
    }

    fun skipBy(deltaMs: Long) {
        val target = _playbackPositionMs.value + deltaMs
        seekTo(target)
    }

    fun setSpeed(speed: Float) {
        val normalizedSpeed = speed.coerceIn(0.5f, 2.5f)
        _playbackSpeed.value = normalizedSpeed
        val player = mediaPlayer ?: return
        val wasPlaying = runCatching { player.isPlaying }.getOrDefault(false)
        applySpeedToPlayer(player, normalizedSpeed, preservePausedState = !wasPlaying)
    }

    fun stop() {
        progressJob?.cancel()
        progressJob = null
        runCatching {
            mediaPlayer?.let { player ->
                if (player.isPlaying) {
                    player.stop()
                }
                player.release()
            }
        }
        mediaPlayer = null
        _playingClipId.value = null
        _isPlaying.value = false
        _durationMs.value = 0L
        _playbackPositionMs.value = 0L
        _playbackProgress.value = 0f
    }

    fun release() {
        stop()
        scope.cancel()
    }

    private fun startProgressTicker(player: MediaPlayer, totalDurationMs: Long) {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (isActive && mediaPlayer === player && _isPlaying.value) {
                val posMs = runCatching {
                    if (player.isPlaying) player.currentPosition.toLong() else _playbackPositionMs.value
                }.getOrDefault(_playbackPositionMs.value)
                _playbackPositionMs.value = posMs
                _playbackProgress.value = (posMs.toFloat() / totalDurationMs.toFloat()).coerceIn(0f, 1f)
                delay(80L)
            }
        }
    }

    private fun applySpeedToPlayer(
        player: MediaPlayer,
        speed: Float,
        preservePausedState: Boolean
    ) {
        runCatching {
            val params: PlaybackParams = player.playbackParams
            params.speed = speed
            player.playbackParams = params
            // Setting playbackParams on MediaPlayer can automatically start playback on some API levels.
            if (preservePausedState && player.isPlaying) {
                player.pause()
            }
        }
    }
}
