package com.hesaidshesaid

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.hesaidshesaid.core.AndroidAudioRecordSource
import com.hesaidshesaid.core.AudioConfig
import com.hesaidshesaid.core.FileClipStorageRepository
import com.hesaidshesaid.core.HeSaidSheSaidEngine
import com.hesaidshesaid.core.SyntheticToneAudioSource
import java.io.File

/**
 * Shared locator ensuring [RollingAudioService] and [MainActivity] operate on the same
 * single [HeSaidSheSaidEngine] instance and rolling 5-minute buffer.
 */
object AppEngineLocator {
    @Volatile
    private var engineInstance: HeSaidSheSaidEngine? = null
    private val lock = Any()

    /**
     * When true, launching [MainActivity] with RECORD_AUDIO already granted automatically
     * starts the background [com.hesaidshesaid.service.RollingAudioService].
     */
    @Volatile
    var autoStartServiceOnLaunch: Boolean = true

    fun getOrCreateEngine(context: Context): HeSaidSheSaidEngine {
        engineInstance?.let { return it }
        return synchronized(lock) {
            engineInstance ?: createDefaultEngine(context.applicationContext).also {
                engineInstance = it
            }
        }
    }

    fun setEngineForTesting(engine: HeSaidSheSaidEngine?) {
        synchronized(lock) {
            engineInstance = engine
        }
    }

    private fun createDefaultEngine(appContext: Context): HeSaidSheSaidEngine {
        val config = AudioConfig()
        val clipsDir = File(appContext.filesDir, "clips")
        val repository = FileClipStorageRepository(clipsDir)
        val captureSource = AndroidAudioRecordSource(
            config = config,
            hasRecordPermission = {
                ContextCompat.checkSelfPermission(
                    appContext,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
            },
            fallbackSource = SyntheticToneAudioSource(config)
        )
        return HeSaidSheSaidEngine(
            config = config,
            captureSource = captureSource,
            repository = repository
        )
    }
}
