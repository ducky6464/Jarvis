package com.jarvis.assistant

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import java.util.Locale

/** Read-only device health snapshot. No special permissions or background monitoring required. */
object JarvisSystemIntelligence {
    fun snapshot(context: Context): String {
        val app = context.applicationContext
        val activityManager = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val memory = ActivityManager.MemoryInfo()
        activityManager.getMemoryInfo(memory)
        val totalRam = memory.totalMem.coerceAtLeast(1L)
        val freeRam = memory.availMem.coerceAtLeast(0L)
        val usedRam = (totalRam - freeRam).coerceAtLeast(0L)

        val storage = StatFs(Environment.getDataDirectory().absolutePath)
        val totalStorage = storage.totalBytes.coerceAtLeast(1L)
        val freeStorage = storage.availableBytes.coerceAtLeast(0L)

        val battery = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val batteryPercent = if (level >= 0 && scale > 0) (level * 100 / scale) else -1
        val temperatureTenths = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
        val chargingStatus = battery?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = chargingStatus == BatteryManager.BATTERY_STATUS_CHARGING ||
            chargingStatus == BatteryManager.BATTERY_STATUS_FULL

        val connectivity = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = connectivity.activeNetwork
        val capabilities = network?.let { connectivity.getNetworkCapabilities(it) }
        val networkName = when {
            capabilities == null -> "Offline"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile data"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) -> "Bluetooth"
            else -> "Connected (type unknown)"
        }

        val warnings = mutableListOf<String>()
        if (freeRam.toDouble() / totalRam < 0.15) warnings.add("Available RAM is low; closing unused apps may help.")
        if (freeStorage.toDouble() / totalStorage < 0.10) warnings.add("Free storage is below 10%; review large files or unused apps.")
        if (batteryPercent in 0..15 && !charging) warnings.add("Battery is low.")
        if (warnings.isEmpty()) warnings.add("No basic resource warning detected.")

        return buildString {
            appendLine("JARVIS DEVICE STATUS")
            appendLine("Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            appendLine("RAM: ${formatBytes(usedRam)} used / ${formatBytes(totalRam)} total (${formatBytes(freeRam)} available)")
            appendLine("Storage: ${formatBytes(totalStorage - freeStorage)} used / ${formatBytes(totalStorage)} total (${formatBytes(freeStorage)} free)")
            appendLine("Battery: ${if (batteryPercent >= 0) "$batteryPercent%" else "Unavailable"}${if (charging) " (charging)" else ""}")
            if (temperatureTenths >= 0) appendLine("Battery temperature: ${String.format(Locale.US, "%.1f", temperatureTenths / 10.0)}°C")
            appendLine("Network: $networkName")
            appendLine("Status: ${warnings.joinToString(" ")}")
            append("Note: Android reports available memory, not a guaranteed amount that can be reclaimed.")
        }
    }

    private fun formatBytes(value: Long): String {
        val mb = value / (1024.0 * 1024.0)
        return if (mb >= 1024.0) String.format(Locale.US, "%.2f GB", mb / 1024.0)
        else String.format(Locale.US, "%.0f MB", mb)
    }
}
