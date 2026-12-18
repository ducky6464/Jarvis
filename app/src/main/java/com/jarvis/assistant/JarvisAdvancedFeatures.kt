package com.jarvis.assistant

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Learns only coarse command categories and time windows, not message contents. */
class JarvisPredictor(context: Context) {
    private val prefs = context.getSharedPreferences("jarvis_predictor", Context.MODE_PRIVATE)

    @Synchronized fun record(command: String) {
        val category = when {
            command.startsWith("open ") || command.startsWith("launch ") -> "open apps"
            command.contains("search") || command.contains("look up") -> "search the web"
            command.contains("youtube") || command.startsWith("play ") -> "watch or play videos"
            command.contains("remind") || command.contains("alarm") || command.contains("timer") -> "check reminders or timers"
            command.contains("weather") -> "check the weather"
            else -> return
        }
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val day = Calendar.getInstance().get(Calendar.DAY_OF_WEEK)
        val key = "$day:$hour:$category"
        val data = try { JSONObject(prefs.getString("patterns", "{}") ?: "{}") } catch (_: Exception) { JSONObject() }
        data.put(key, (data.optInt(key, 0) + 1).coerceAtMost(100))
        prefs.edit().putString("patterns", data.toString()).apply()
    }

    @Synchronized fun suggestion(): String {
        val data = try { JSONObject(prefs.getString("patterns", "{}") ?: "{}") } catch (_: Exception) { JSONObject() }
        val now = Calendar.getInstance()
        val day = now.get(Calendar.DAY_OF_WEEK)
        val hour = now.get(Calendar.HOUR_OF_DAY)
        var best = 0
        var bestLabel = ""
        for (offset in -1..1) {
            val h = (hour + offset + 24) % 24
            val keys = data.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val parts = key.split(":", limit = 3)
                if (parts.size != 3 || parts[0].toIntOrNull() != day || parts[1].toIntOrNull() != h) continue
                val count = data.optInt(key)
                if (count > best) { best = count; bestLabel = parts[2] }
            }
        }
        return if (best >= 2) "Based on your saved command patterns around this time, you often $bestLabel. Want me to help with that?" 
        else "I don't have enough repeated patterns around this time yet. Keep using JARVIS and it can learn broad routine patterns."
    }
}

/** Local checks only. This does not upload diagnostics or claim to repair the phone. */
object JarvisDiagnostics {
    fun report(context: Context, ttsReady: Boolean): String {
        val pm = context.packageManager
        val microphone = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val accessibility = runCatching { JarvisAccessibilityService.isEnabled() }.getOrDefault(false)
        val notifications = runCatching {
            android.provider.Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners")
                ?.contains(context.packageName) == true
        }.getOrDefault(false)
        val connectivity = runCatching {
            val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = manager.activeNetwork
            network != null && manager.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        }.getOrDefault(false)
        val speech = SpeechRecognizer.isRecognitionAvailable(context)
        val version = runCatching { pm.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "unknown"
        val checks = listOf(
            "App version: $version",
            "Internet network: " + if (connectivity) "available" else "not detected",
            "Speech recognition provider: " + if (speech) "available" else "unavailable",
            "Microphone permission: " + if (microphone) "granted" else "not granted",
            "Text-to-speech: " + if (ttsReady) "initialized" else "not initialized",
            "Screen accessibility: " + if (accessibility) "enabled" else "off",
            "Notification access: " + if (notifications) "enabled" else "off"
        )
        return "JARVIS SELF-DIAGNOSTIC\n" + checks.joinToString("\n") +
            "\n\nThese are local checks. They do not test Cloudflare AI, wake-word accuracy, or whether another app will allow control."
    }
}
