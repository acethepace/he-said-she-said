package com.hesaidshesaid.service

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings

/**
 * Helpers for Android Doze exemption checks, persisted background recording intent,
 * and self-healing AlarmManager restart scheduling.
 */
object BatteryOptimizationHelper {
    private const val PREFS_NAME = "he_said_she_said_prefs"
    private const val KEY_RECORDING_DESIRED = "recording_desired"
    private const val REQUEST_CODE_SELF_HEAL = 4001

    fun isIgnoringBatteryOptimizations(context: Context): Boolean {
        val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            ?: return false
        return powerManager.isIgnoringBatteryOptimizations(context.packageName)
    }

    @SuppressLint("BatteryLife")
    fun createIgnoreBatteryOptimizationsIntent(context: Context): Intent {
        return Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:${context.packageName}")
        )
    }

    fun isRecordingDesired(context: Context): Boolean {
        return context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_RECORDING_DESIRED, false)
    }

    fun setRecordingDesired(context: Context, desired: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_RECORDING_DESIRED, desired)
            .apply()
    }

    fun scheduleSelfHealRestart(context: Context, delayMs: Long = 3_000L) {
        runCatching {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
                ?: return
            val serviceIntent = Intent(context, RollingAudioService::class.java).apply {
                action = RollingAudioService.ACTION_START
            }
            val pendingIntent = PendingIntent.getForegroundService(
                context,
                REQUEST_CODE_SELF_HEAL,
                serviceIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + delayMs,
                pendingIntent
            )
        }
    }
}
