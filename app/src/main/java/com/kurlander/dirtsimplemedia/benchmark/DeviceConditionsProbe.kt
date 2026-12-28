package com.kurlander.dirtsimplemedia.benchmark

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import kotlin.math.roundToInt

data class BatteryTelemetry(
    val percent: Int,
    val isCharging: Boolean,
    val temperatureC: Double,
    val voltageMv: Int
)

/**
 * Read-only probe of current tablet battery, brightness, volume, radio, and power-saver state.
 * Never modifies device settings and requires zero extra Android permissions.
 */
object DeviceConditionsProbe {
    fun readBattery(context: Context, batteryIntent: Intent? = null): BatteryTelemetry {
        val intent = batteryIntent ?: context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100)?.coerceAtLeast(1) ?: 100
        val pct = if (level >= 0) ((level * 100f) / scale).roundToInt().coerceIn(0, 100) else 0
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val plugged = intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
        val isCharging = plugged != 0 ||
            status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val tempTenths = intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
        val voltageMv = intent?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0
        return BatteryTelemetry(
            percent = pct,
            isCharging = isCharging,
            temperatureC = tempTenths / 10.0,
            voltageMv = voltageMv
        )
    }

    fun readConditions(context: Context): BenchmarkConditions {
        val bat = readBattery(context)
        val resolver = context.contentResolver

        val rawBrightness = try {
            Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS)
        } catch (_: Exception) {
            -1
        }
        val brightnessPercent = if (rawBrightness >= 0) {
            ((rawBrightness.coerceIn(0, 255) * 100f) / 255f).roundToInt()
        } else null

        val adaptiveBrightness = try {
            Settings.System.getInt(resolver, Settings.System.SCREEN_BRIGHTNESS_MODE) ==
                Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
        } catch (_: Exception) {
            null
        }

        val audio = context.getSystemService(AudioManager::class.java)
        val volumePercent = if (audio != null) {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val cur = audio.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, max)
            ((cur * 100f) / max).roundToInt()
        } else 0

        val wifiEnabled = try {
            context.applicationContext.getSystemService(WifiManager::class.java)?.isWifiEnabled
        } catch (_: Exception) {
            null
        }

        val bluetoothEnabled = try {
            Settings.Global.getInt(resolver, Settings.Global.BLUETOOTH_ON) == 1
        } catch (_: Exception) {
            null
        }

        val powerManager = context.getSystemService(PowerManager::class.java)
        val batterySaverEnabled = powerManager?.isPowerSaveMode

        val model = listOf(Build.MANUFACTURER, Build.MODEL)
            .filter { !it.isNullOrBlank() }
            .distinct()
            .joinToString(" ")
            .ifEmpty { "Android Tablet" }

        return BenchmarkConditions(
            batteryPercent = bat.percent,
            isCharging = bat.isCharging,
            brightnessPercent = brightnessPercent,
            adaptiveBrightness = adaptiveBrightness,
            volumePercent = volumePercent,
            wifiEnabled = wifiEnabled,
            bluetoothEnabled = bluetoothEnabled,
            batterySaverEnabled = batterySaverEnabled,
            deviceModel = model,
            androidRelease = Build.VERSION.RELEASE ?: "?",
            sdkInt = Build.VERSION.SDK_INT
        )
    }
}
