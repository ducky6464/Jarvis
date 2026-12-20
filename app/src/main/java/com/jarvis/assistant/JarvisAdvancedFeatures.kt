package com.jarvis.assistant

import android.Manifest
import android.app.role.RoleManager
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

/** Detailed local checks. Cloud services are clearly marked as untested unless an actual request is made. */
object JarvisDiagnostics {
    private data class Check(
        val name: String,
        val status: String,
        val finding: String,
        val solution: String
    )

    fun report(context: Context, ttsReady: Boolean): String {
        val app = context.applicationContext
        val pm = app.packageManager
        val checks = mutableListOf<Check>()
        fun add(name: String, status: String, finding: String, solution: String = "No action needed.") {
            checks += Check(name, status, finding, solution)
        }

        val version = runCatching {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(app.packageName, 0).versionName
        }.getOrNull() ?: "unknown"
        add("App installation", "PASS", "JARVIS version $version is installed.")

        val microphone = ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (microphone) add("Microphone permission", "PASS", "Android has granted microphone access.")
        else add("Microphone permission", "PROBLEM", "JARVIS does not have permission to record audio.",
            "Open Android Settings > Apps > JARVIS > Permissions > Microphone, then allow it. Reopen JARVIS and try voice input again.")

        val wakePrefs = app.getSharedPreferences("jarvis_settings", Context.MODE_PRIVATE)
        val wakeEnabled = wakePrefs.getBoolean("wake_enabled", false)
        val wakeStatus = wakePrefs.getString("wake_status", "No wake-listener status has been recorded.") ?: "No wake-listener status has been recorded."
        val wakeUpdatedAt = wakePrefs.getLong("wake_status_updated_at", 0L)
        val wakeHeartbeatFresh = wakeUpdatedAt > 0L && System.currentTimeMillis() - wakeUpdatedAt <= 25_000L
        when {
            !microphone -> add("Hey JARVIS wake listener", "PROBLEM", wakeStatus,
                "Grant microphone permission, enable Hey JARVIS again, and run diagnostics.")
            wakeStatus.startsWith("Error:", ignoreCase = true) ->
                add("Hey JARVIS wake listener", "PROBLEM", wakeStatus,
                    "Turn Hey JARVIS off and on once. If the same error returns, share the latest recorded error report.")
            !wakeEnabled ->
                add("Hey JARVIS wake listener", "OPTIONAL OFF", wakeStatus,
                    "Open JARVIS voice settings and enable Hey JARVIS. Keep the app's microphone permission enabled.")
            wakeStatus.equals("Listening for Hey JARVIS", ignoreCase = true) && wakeHeartbeatFresh ->
                add("Hey JARVIS wake listener", "PASS", "The microphone listener has sent a fresh heartbeat recently.")
            wakeStatus.equals("Listening for Hey JARVIS", ignoreCase = true) && !wakeHeartbeatFresh ->
                add("Hey JARVIS wake listener", "PROBLEM", "The saved Listening status is stale. The microphone detector may have stopped.",
                    "Restart Hey JARVIS and check the newest error report. The listener must refresh its heartbeat while it is truly recording.")
            wakeStatus.contains("Paused for an active voice session", ignoreCase = true) ->
                add("Hey JARVIS wake listener", "PASS", "Wake listening is temporarily paused during a voice session and should resume afterward.")
            else ->
                add("Hey JARVIS wake listener", "PROBLEM", wakeStatus,
                    "Open JARVIS, turn Hey JARVIS off and on, then run diagnostics again. Check the most recent recorded error below.")
        }

        val assistantRoleHeld = runCatching {
            app.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true
        }.getOrDefault(false)
        if (assistantRoleHeld) {
            add("Android default assistant", "PASS", "JARVIS is selected as the phone's default digital assistant.")
        } else {
            add("Android default assistant", "PROBLEM", "JARVIS is not selected as the Android default assistant. The wake listener may hear you but cannot open the assistant session directly.",
                "Open JARVIS Settings > Android > Set as default assistant, then select JARVIS in Android's system prompt.")
        }

        val connectivity = runCatching {
            val manager = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val network = manager.activeNetwork
            val caps = network?.let { manager.getNetworkCapabilities(it) }
            caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        }.getOrDefault(false)
        if (connectivity) add("Network connection", "PASS", "Android reports an active network with internet capability.")
        else add("Network connection", "PROBLEM", "No active network with internet capability was detected.",
            "Connect to working Wi-Fi or mobile data. Open a webpage in the browser to confirm the connection actually works, then retry.")

        val speech = runCatching { SpeechRecognizer.isRecognitionAvailable(app) }.getOrDefault(false)
        if (speech) add("Speech recognition", "PASS", "Android reports that a speech-recognition provider is installed.")
        else add("Speech recognition", "PROBLEM", "Android could not find an available speech-recognition provider.",
            "Install or enable a speech-recognition service supported by Android, then check its microphone permission and retry.")

        if (ttsReady) add("Text-to-speech", "PASS", "The Android text-to-speech fallback initialized.")
        else add("Text-to-speech", "PROBLEM", "The Android text-to-speech fallback did not initialize.",
            "Open Android Settings > Accessibility or Text-to-speech output. Select an installed speech engine, install its voice data if needed, then reopen JARVIS.")

        val accessibility = runCatching { JarvisAccessibilityService.isEnabled() }.getOrDefault(false)
        if (accessibility) add("Screen-control access", "PASS", "JARVIS Accessibility Service is enabled.")
        else add("Screen-control access", "OPTIONAL OFF", "Screen reading and control are unavailable because the optional Accessibility Service is off.",
            "If you want screen-control features, open Android Settings > Accessibility > JARVIS and enable the service. Leave it off if you do not use those features.")

        val notifications = runCatching {
            android.provider.Settings.Secure.getString(app.contentResolver, "enabled_notification_listeners")
                ?.split(":")
                ?.any { android.content.ComponentName.unflattenFromString(it)?.packageName == app.packageName } == true
        }.getOrDefault(false)
        if (notifications) add("Notification access", "PASS", "JARVIS can read notifications permitted by Android.")
        else add("Notification access", "OPTIONAL OFF", "Notification summaries and notification-based music details are unavailable.",
            "If you want those features, open Android Settings > Notifications > Notification access and enable JARVIS. This access can expose notification contents to the app.")

        val camera = ContextCompat.checkSelfPermission(app, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        if (camera) add("Camera permission", "PASS", "Camera permission is granted.")
        else add("Camera permission", "OPTIONAL OFF", "Live camera vision cannot start until camera permission is granted.",
            "When using Live Vision, allow camera access in the Android permission prompt or under Settings > Apps > JARVIS > Permissions.")

        val calendar = ContextCompat.checkSelfPermission(app, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
        if (calendar) add("Calendar permission", "PASS", "Calendar read permission is granted.")
        else add("Calendar permission", "OPTIONAL OFF", "Daily briefings cannot read calendar events.",
            "If you want calendar events in daily briefings, allow Calendar access in Settings > Apps > JARVIS > Permissions.")

        val canWriteSettings = runCatching { android.provider.Settings.System.canWrite(app) }.getOrDefault(false)
        if (canWriteSettings) add("System settings access", "PASS", "Android allows JARVIS to change supported system settings.")
        else add("System settings access", "OPTIONAL OFF", "Brightness changes that require special settings access may not work.",
            "If you want JARVIS to change brightness, open Settings > Apps > Special app access > Modify system settings > JARVIS and allow it.")

        val problems = checks.count { it.status == "PROBLEM" }
        val optional = checks.count { it.status == "OPTIONAL OFF" }
        val passed = checks.count { it.status == "PASS" }
        return buildString {
            appendLine("JARVIS FULL LOCAL DIAGNOSTIC")
            appendLine("App: $version | Android: ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}) | Device: ${android.os.Build.MODEL}")
            appendLine("Results: $passed passed, $problems problems, $optional optional features off.")
            appendLine()
            checks.forEachIndexed { index, check ->
                appendLine("${index + 1}. [${check.status}] ${check.name}")
                appendLine("   Finding: ${check.finding}")
                if (check.status != "PASS") appendLine("   Solution: ${check.solution}")
                appendLine()
            }
            appendLine("WAKE-WORD STATUS IS READ FROM THE LOCAL SERVICE")
            appendLine("Hey JARVIS status: $wakeStatus")
            appendLine()
            appendLine("CLOUD FEATURES NOT TESTED BY THIS LOCAL SCAN")
            appendLine("- xKiro chat and voice, Cloudflare Whisper, image generation, Worker availability, and external app connections.")
            appendLine("- To test them, run one real task in that feature. A successful internet check alone does not prove a provider or API is working.")
            appendLine()
            val lastError = JarvisErrorReporter.latestReport(app)
            if (lastError != null) {
                appendLine("MOST RECENT RECORDED JARVIS ERROR")
                appendLine(lastError)
            } else {
                appendLine("MOST RECENT RECORDED JARVIS ERROR")
                appendLine("No app error has been recorded on this installation.")
            }
            append("Privacy: this scan runs on the phone. It does not upload chat messages, transcripts, images, clipboard contents, or notification text.")
        }
    }
}
