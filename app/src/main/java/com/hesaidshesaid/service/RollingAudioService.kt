package com.hesaidshesaid.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.hesaidshesaid.AppEngineLocator
import com.hesaidshesaid.MainActivity
import com.hesaidshesaid.core.EngineUiState
import com.hesaidshesaid.core.HeSaidSheSaidEngine
import com.hesaidshesaid.core.SavedClip
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/**
 * Always-on background recording foreground service that owns the rolling 5-minute
 * audio capture lifecycle, partial CPU WakeLock, LocalBinder IPC, low-power background
 * batching transitions, and throttled notification updates.
 */
class RollingAudioService : Service() {

    inner class LocalBinder : Binder() {
        fun getService(): RollingAudioService = this@RollingAudioService
    }

    private data class NotificationKey(
        val isListening: Boolean,
        val milestoneBucket: Long,
        val isFull: Boolean,
        val savedClipCount: Int
    )

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val boundClientCount = AtomicInteger(0)

    lateinit var engine: HeSaidSheSaidEngine
        private set

    val uiState: StateFlow<EngineUiState>
        get() = engine.uiState

    private var wakeLock: PowerManager.WakeLock? = null
    @Volatile
    private var isForegroundStarted: Boolean = false

    override fun onCreate() {
        super.onCreate()
        engine = AppEngineLocator.getOrCreateEngine(applicationContext)
        ensureNotificationChannel()

        val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            WAKELOCK_TAG
        ).apply {
            setReferenceCounted(false)
        }

        // Throttle notification IPC updates to coarse 30-second milestones, fullness transitions, and clip saves.
        serviceScope.launch {
            val intervalMs = engine.config.notificationUpdateIntervalMs
            engine.uiState
                .map { state ->
                    NotificationKey(
                        isListening = state.isListening,
                        milestoneBucket = state.bufferedDurationMs / intervalMs,
                        isFull = state.bufferedSamples >= state.capacitySamples,
                        savedClipCount = state.savedClips.size
                    )
                }
                .distinctUntilChanged()
                .collect {
                    if (isForegroundStarted) {
                        updateNotification()
                    }
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action ?: ACTION_START
        if (action == ACTION_STOP) {
            stopBackendService()
            return START_NOT_STICKY
        }

        if (!isForegroundStarted) {
            startForegroundCompat()
        }

        when (action) {
            ACTION_START -> startBackendRecording()
            ACTION_PAUSE -> pauseBackendRecording()
            ACTION_SAVE_CLIP -> {
                val customLabel = intent?.getStringExtra(EXTRA_CUSTOM_LABEL).orEmpty()
                serviceScope.launch {
                    saveLastFiveMinutes(customLabel = customLabel)
                }
            }
            ACTION_CLEAR_BUFFER -> clearRollingBuffer()
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder {
        if (boundClientCount.incrementAndGet() > 0) {
            engine.setUiVisible(true)
        }
        return binder
    }

    override fun onUnbind(intent: Intent?): Boolean {
        val remaining = boundClientCount.decrementAndGet()
        if (remaining <= 0) {
            boundClientCount.set(0)
            engine.setUiVisible(false)
        }
        // Return true so re-opening the UI invokes onRebind and restores foreground UI precision.
        return true
    }

    override fun onRebind(intent: Intent?) {
        if (boundClientCount.incrementAndGet() > 0) {
            engine.setUiVisible(true)
        }
        super.onRebind(intent)
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (engine.uiState.value.isListening) {
            BatteryOptimizationHelper.scheduleSelfHealRestart(applicationContext, delayMs = 3_000L)
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        releaseWakeLock()
        isForegroundStarted = false
        serviceScope.cancel()
        super.onDestroy()
    }

    fun startBackendRecording() {
        if (!isForegroundStarted) {
            startForegroundCompat()
        }
        BatteryOptimizationHelper.setRecordingDesired(applicationContext, true)
        acquireWakeLock()
        engine.startListening()
        updateNotification()
    }

    fun pauseBackendRecording() {
        BatteryOptimizationHelper.setRecordingDesired(applicationContext, false)
        engine.stopListening()
        releaseWakeLock()
        if (isForegroundStarted) {
            updateNotification()
        }
    }

    fun stopBackendService() {
        BatteryOptimizationHelper.setRecordingDesired(applicationContext, false)
        engine.stopListening()
        releaseWakeLock()
        stopForegroundCompat()
        stopSelf()
    }

    fun saveLastFiveMinutes(
        customLabel: String = ""
    ): Result<SavedClip> {
        val result = engine.saveLastWindow(customLabel = customLabel)
        if (isForegroundStarted) {
            updateNotification()
        }
        return result
    }

    fun clearRollingBuffer() {
        engine.clearBuffer()
        if (isForegroundStarted) {
            updateNotification()
        }
    }

    fun deleteSavedClip(clipId: String): Boolean {
        val deleted = engine.deleteClip(clipId)
        if (isForegroundStarted) {
            updateNotification()
        }
        return deleted
    }

    fun renameSavedClip(clipId: String, newLabel: String): Result<SavedClip> {
        val result = engine.renameClip(clipId, newLabel)
        if (isForegroundStarted) {
            updateNotification()
        }
        return result
    }

    fun injectDemoAudio(seconds: Int = 30) {
        engine.injectDemoAudio(seconds)
    }

    private fun acquireWakeLock() {
        runCatching {
            wakeLock?.let { wl ->
                if (!wl.isHeld) {
                    wl.acquire(MAX_WAKELOCK_HOLD_MS)
                }
            }
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            wakeLock?.let { wl ->
                if (wl.isHeld) {
                    wl.release()
                }
            }
        }
    }

    private fun startForegroundCompat() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        isForegroundStarted = true
    }

    private fun stopForegroundCompat() {
        isForegroundStarted = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun updateNotification() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.notify(NOTIFICATION_ID, buildNotification())
    }

    private fun buildNotification(): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val saveClipIntent = PendingIntent.getService(
            this,
            101,
            Intent(this, RollingAudioService::class.java).apply {
                action = ACTION_SAVE_CLIP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = PendingIntent.getService(
            this,
            103,
            Intent(this, RollingAudioService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val state = engine.uiState.value
        val bufferedStr = HeSaidSheSaidEngine.formatDurationMs(state.bufferedDurationMs)
        val modeLabel = if (state.isListening) "Listening" else "Paused"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("He Said, She Said • $modeLabel")
            .setContentText("Last $bufferedStr ready to save • ${state.savedClips.size} saved")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent)
            .addAction(0, "Save Last 5 Min", saveClipIntent)
            .addAction(0, "Stop", stopIntent)
            .build()
    }

    private fun ensureNotificationChannel() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val existing = manager.getNotificationChannel(CHANNEL_ID)
        if (existing == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Rolling Audio Capture",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps the 5-minute rolling audio window active in the background"
            }
            manager.createNotificationChannel(channel)
        }
    }

    companion object {
        const val CHANNEL_ID = "rolling_audio_channel"
        const val NOTIFICATION_ID = 1001
        private const val WAKELOCK_TAG = "HeSaidSheSaid::RollingAudioWakeLock"
        private const val MAX_WAKELOCK_HOLD_MS = 24L * 60L * 60L * 1000L

        const val ACTION_START = "com.hesaidshesaid.action.START"
        const val ACTION_PAUSE = "com.hesaidshesaid.action.PAUSE"
        const val ACTION_STOP = "com.hesaidshesaid.action.STOP"
        const val ACTION_SAVE_CLIP = "com.hesaidshesaid.action.SAVE_CLIP"
        const val ACTION_CLEAR_BUFFER = "com.hesaidshesaid.action.CLEAR_BUFFER"

        const val EXTRA_CUSTOM_LABEL = "extra_custom_label"
    }
}
