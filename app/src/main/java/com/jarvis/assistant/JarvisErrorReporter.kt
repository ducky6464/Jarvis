package com.jarvis.assistant

import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Sends technical failure details only. It never receives chat text, transcripts,
 * images, clipboard contents, notification contents, or file data.
 */
internal object JarvisErrorReporter {
    private const val ENDPOINT = "https://jarvis-assistant-api.duckbahaduri.workers.dev/report"
    private val uploader = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "jarvis-diagnostic-uploader").apply { isDaemon = true }
    }

    fun report(
        context: Context,
        feature: String,
        error: Throwable,
        suggestedFix: String,
        stage: String = "runtime"
    ) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences("jarvis_error_reports", Context.MODE_PRIVATE)
        val safeFeature = feature.lowercase().replace(Regex("[^a-z0-9]+"), "_").take(60)
        val safeStage = stage.lowercase().replace(Regex("[^a-z0-9_]+"), "_").take(60)
        val key = "$safeFeature:$safeStage"
        val now = System.currentTimeMillis()
        synchronized(prefs) {
            if (now - prefs.getLong(key, 0L) < 5 * 60 * 1000L) return
            prefs.edit().putLong(key, now).apply()
        }

        val errorType = error.javaClass.simpleName.take(100).ifBlank { "UnknownError" }
        val safeMessage = sanitize(error.message ?: "No error message supplied")
        val safeFix = sanitize(suggestedFix).take(300)
        val localRecord = JSONObject()
            .put("feature", feature.take(80))
            .put("stage", safeStage)
            .put("errorType", errorType)
            .put("errorCode", errorType)
            .put("errorMessage", safeMessage)
            .put("suggestedFix", safeFix)
            .put("time", java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", java.util.Locale.US).format(java.util.Date(now)))
        prefs.edit().putString("latest_report", localRecord.toString()).apply()
        val payload = JSONObject()
            .put("eventId", UUID.randomUUID().toString())
            .put("feature", feature.take(80))
            .put("stage", safeStage)
            .put("errorType", errorType)
            .put("errorCode", errorType)
            .put("errorMessage", safeMessage)
            .put("suggestedFix", safeFix)
            .put("appVersion", runCatching {
                app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: "unknown"
            }.getOrDefault("unknown"))
            .put("androidApi", Build.VERSION.SDK_INT)
            .put("deviceModel", Build.MODEL.orEmpty().take(80))

        runCatching {
            uploader.execute {
                var connection: HttpURLConnection? = null
                try {
                    connection = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        connectTimeout = 5000
                        readTimeout = 5000
                        doOutput = true
                        setRequestProperty("Content-Type", "application/json; charset=utf-8")
                        setRequestProperty("Accept", "application/json")
                    }
                    connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
                    val status = connection.responseCode
                    if (status in 200..299) {
                        val body = connection.inputStream.bufferedReader().use { it.readText() }
                        android.util.Log.i("JARVIS_DIAGNOSTICS", "Report accepted: $body")
                    } else {
                        android.util.Log.w("JARVIS_DIAGNOSTICS", "Report endpoint returned HTTP $status")
                    }
                } catch (reportError: Exception) {
                    android.util.Log.w("JARVIS_DIAGNOSTICS", "Could not send diagnostic report", reportError)
                } finally {
                    connection?.disconnect()
                }
            }
        }.onFailure {
            android.util.Log.w("JARVIS_DIAGNOSTICS", "Diagnostic upload queue rejected a report", it)
        }
    }

    fun latestReport(context: Context): String? {
        val raw = context.applicationContext
            .getSharedPreferences("jarvis_error_reports", Context.MODE_PRIVATE)
            .getString("latest_report", null) ?: return null
        return runCatching {
            val item = JSONObject(raw)
            buildString {
                appendLine("Feature: ${item.optString("feature", "Unknown")}")
                appendLine("Stage: ${item.optString("stage", "Unknown")}")
                appendLine("Error type/code: ${item.optString("errorType", "Unknown")} / ${item.optString("errorCode", "Unknown")}")
                appendLine("Exact message: ${item.optString("errorMessage", "No message")}")
                appendLine("Suggested solution: ${item.optString("suggestedFix", "No fix was recorded")}")
                append("When: ${item.optString("time", "Unknown")}")
            }.trim()
        }.getOrNull()
    }

    private fun sanitize(value: String): String = value
        .replace(Regex("data:image/[^\\s]+"), "[image data redacted]")
        .replace(Regex("(?i)bearer\\s+[^\\s]+"), "Bearer [redacted]")
        .replace(
            Regex("(?i)(api[_-]?key|token|password|secret)(\\s*[:=]\\s*)[^\\s,;]+")
        ) { match -> "${match.groupValues[1]}${match.groupValues[2]}[redacted]" }
        .replace(Regex("(?i)https?://[^\\s]+"), "[url]")
        .replace(Regex("[\\r\\n\\t]+"), " ")
        .trim()
        .take(400)
}
