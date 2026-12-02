package com.hesaidshesaid.service

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat

/**
 * Restarts the background rolling recording service automatically after device reboot
 * or app update if microphone permission is granted and background recording was active.
 */
class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }

        val hasRecordPermission = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasRecordPermission) return

        // On app upgrade, only restart if recording was active before replacement.
        if (action == Intent.ACTION_MY_PACKAGE_REPLACED &&
            !BatteryOptimizationHelper.isRecordingDesired(context)
        ) {
            return
        }

        val serviceIntent = Intent(context, RollingAudioService::class.java).apply {
            this.action = RollingAudioService.ACTION_START
        }
        runCatching {
            ContextCompat.startForegroundService(context, serviceIntent)
        }
    }
}
