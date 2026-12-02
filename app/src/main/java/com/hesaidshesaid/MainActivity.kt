package com.hesaidshesaid

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.hesaidshesaid.core.HeSaidSheSaidEngine
import com.hesaidshesaid.service.BatteryOptimizationHelper
import com.hesaidshesaid.service.RollingAudioService
import com.hesaidshesaid.ui.HeSaidSheSaidScreen
import com.hesaidshesaid.ui.HeSaidSheSaidTheme
import com.hesaidshesaid.ui.WavClipPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

class MainActivity : ComponentActivity() {

    private lateinit var engine: HeSaidSheSaidEngine
    private val clipPlayer = WavClipPlayer()
    private var isBatteryOptimizationIgnored by mutableStateOf(false)
    private val isSaveInFlight = AtomicBoolean(false)
    private val isSimulateInFlight = AtomicBoolean(false)
    private var lastPlayerLaunchElapsedMs: Long = -400L
    private var userExplicitlyPaused: Boolean = false

    @Volatile
    private var boundService: RollingAudioService? = null
    private var isBound: Boolean = false

    private val serviceConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? RollingAudioService.LocalBinder
            boundService = binder?.getService()
            isBound = boundService != null
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            boundService = null
            isBound = false
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val recordGranted = grants[Manifest.permission.RECORD_AUDIO] == true || hasRecordPermission()
        if (recordGranted) {
            startRollingService()
        } else {
            engine.startListening()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        engine = AppEngineLocator.getOrCreateEngine(applicationContext)
        isBatteryOptimizationIgnored = BatteryOptimizationHelper.isIgnoringBatteryOptimizations(this)
        userExplicitlyPaused = savedInstanceState?.getBoolean(STATE_USER_PAUSED, false) ?: false

        setContent {
            val uiState by engine.uiState.collectAsState()
            val playingClipId by clipPlayer.playingClipId.collectAsState()
            val playbackPositionMs by clipPlayer.playbackPositionMs.collectAsState()
            val playbackProgress by clipPlayer.playbackProgress.collectAsState()

            HeSaidSheSaidTheme {
                HeSaidSheSaidScreen(
                    uiState = uiState,
                    playingClipId = playingClipId,
                    playbackPositionMs = playbackPositionMs,
                    playbackProgress = playbackProgress,
                    onToggleListening = {
                        if (uiState.isListening) {
                            userExplicitlyPaused = true
                            pauseRollingService()
                        } else {
                            userExplicitlyPaused = false
                            requestPermissionsAndStart()
                        }
                    },
                    onSaveClick = {
                        if (isSaveInFlight.compareAndSet(false, true)) {
                            lifecycleScope.launch(Dispatchers.IO) {
                                try {
                                    boundService?.saveLastFiveMinutes() ?: engine.saveLastWindow()
                                } finally {
                                    isSaveInFlight.set(false)
                                }
                            }
                        }
                    },
                    onSimulateAudioClick = {
                        if (isSimulateInFlight.compareAndSet(false, true)) {
                            lifecycleScope.launch(Dispatchers.Default) {
                                try {
                                    boundService?.injectDemoAudio(seconds = 30)
                                        ?: engine.injectDemoAudio(seconds = 30)
                                } finally {
                                    isSimulateInFlight.set(false)
                                }
                            }
                        }
                    },
                    onClearBufferClick = {
                        boundService?.clearRollingBuffer() ?: engine.clearBuffer()
                    },
                    onPlayClipClick = { clip ->
                        val nowElapsed = SystemClock.elapsedRealtime()
                        if (nowElapsed - lastPlayerLaunchElapsedMs >= 400L) {
                            lastPlayerLaunchElapsedMs = nowElapsed
                            clipPlayer.stop()
                            startActivity(
                                Intent(this, ClipPlayerActivity::class.java).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                    putExtra(ClipPlayerActivity.EXTRA_CLIP_ID, clip.id)
                                }
                            )
                        }
                    },
                    onDeleteClipClick = { clip ->
                        if (playingClipId == clip.id) {
                            clipPlayer.stop()
                        }
                        lifecycleScope.launch(Dispatchers.IO) {
                            boundService?.deleteSavedClip(clip.id) ?: engine.deleteClip(clip.id)
                        }
                    },
                    isBatteryOptimizationIgnored = isBatteryOptimizationIgnored,
                    onRequestBatteryOptimizationExemption = {
                        runCatching {
                            startActivity(
                                BatteryOptimizationHelper.createIgnoreBatteryOptimizationsIntent(this)
                            )
                        }
                    }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        isBatteryOptimizationIgnored = BatteryOptimizationHelper.isIgnoringBatteryOptimizations(this)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(STATE_USER_PAUSED, userExplicitlyPaused)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        val bindIntent = Intent(this, RollingAudioService::class.java)
        isBound = bindService(bindIntent, serviceConnection, Context.BIND_AUTO_CREATE)

        if (AppEngineLocator.autoStartServiceOnLaunch &&
            !userExplicitlyPaused &&
            hasRecordPermission() &&
            !engine.uiState.value.isListening
        ) {
            startRollingService()
        }
    }

    override fun onStop() {
        // Unbind from UI without stopping the background recording service.
        if (isBound) {
            runCatching { unbindService(serviceConnection) }
            isBound = false
            boundService = null
        }
        super.onStop()
    }

    override fun onDestroy() {
        clipPlayer.release()
        super.onDestroy()
    }

    private fun requestPermissionsAndStart() {
        val needed = mutableListOf<String>()
        if (!hasRecordPermission()) {
            needed += Manifest.permission.RECORD_AUDIO
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val notifGranted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!notifGranted) {
                needed += Manifest.permission.POST_NOTIFICATIONS
            }
        }
        if (needed.isEmpty()) {
            startRollingService()
        } else {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    private fun hasRecordPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun startRollingService() {
        val intent = Intent(this, RollingAudioService::class.java).apply {
            action = RollingAudioService.ACTION_START
        }
        runCatching {
            ContextCompat.startForegroundService(this, intent)
        }.onFailure {
            boundService?.startBackendRecording() ?: engine.startListening()
        }
    }

    private fun pauseRollingService() {
        val service = boundService
        if (service != null) {
            service.pauseBackendRecording()
        } else {
            val intent = Intent(this, RollingAudioService::class.java).apply {
                action = RollingAudioService.ACTION_PAUSE
            }
            runCatching { startService(intent) }
            engine.stopListening()
        }
    }

    companion object {
        private const val STATE_USER_PAUSED = "state_user_paused"
    }
}
