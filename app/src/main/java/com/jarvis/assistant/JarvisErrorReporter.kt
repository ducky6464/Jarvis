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
        val installationId = synchronized(prefs) {
            prefs.getString("installation_id", null) ?: UUID.randomUUID().toString().also { id ->
                prefs.edit().putString("installation_id", id).apply()
            }
        }
        val eventId = UUID.randomUUID().toString()
        val safeFeature = feature.lowercase().replace(Regex("[^a-z0-9]+"), "_").take(60)
        val safeStage = stage.lowercase().replace(Regex("[^a-z0-9_]+"), "_").take(60)
        val key = "$safeFeature:$safeStage"
        val now = System.currentTimeMillis()
        val errorType = error.javaClass.simpleName.take(100).ifBlank { "UnknownError" }
        val safeMessage = sanitize(error.message ?: "No error message supplied")
        val safeFix = sanitize(diagnose(error, suggestedFix)).take(500)
        val localRecord = JSONObject()
            .put("eventId", eventId)
            .put("installationId", installationId)
            .put("feature", feature.take(80))
            .put("stage", safeStage)
            .put("errorType", errorType)
            .put("errorCode", errorType)
            .put("errorMessage", safeMessage)
            .put("suggestedFix", safeFix)
            .put("uploadStatus", "queued")
            .put("time", java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", java.util.Locale.US).format(java.util.Date(now)))
        prefs.edit().putString("latest_report", localRecord.toString()).apply()
        synchronized(prefs) {
            if (now - prefs.getLong(key, 0L) < 5 * 60 * 1000L) {
                localRecord.put("uploadStatus", "not uploaded: duplicate error suppressed for 5 minutes")
                prefs.edit().putString("latest_report", localRecord.toString()).apply()
                return
            }
            prefs.edit().putLong(key, now).apply()
        }
        val payload = JSONObject()
            .put("eventId", eventId)
            .put("installationId", installationId)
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

        fun updateUploadStatus(statusText: String) {
            synchronized(prefs) {
                val current = prefs.getString("latest_report", null) ?: return
                runCatching {
                    val item = JSONObject(current)
                    if (item.optString("eventId") == eventId) {
                        item.put("uploadStatus", statusText)
                        prefs.edit().putString("latest_report", item.toString()).apply()
                    }
                }
            }
        }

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
                        val response = JSONObject(body)
                        if (response.optBoolean("ok") && response.optBoolean("stored")) {
                            val reportId = response.optString("reportId").take(64)
                            updateUploadStatus("stored remotely (report $reportId)")
                            android.util.Log.i("JARVIS_DIAGNOSTICS", "Diagnostic report stored remotely: $reportId")
                        } else {
                            updateUploadStatus("rejected: server did not confirm durable storage")
                            android.util.Log.e("JARVIS_DIAGNOSTICS", "Report endpoint did not confirm durable storage.")
                        }
                    } else {
                        updateUploadStatus("upload failed (HTTP $status)")
                        android.util.Log.e("JARVIS_DIAGNOSTICS", "Report endpoint returned HTTP $status")
                    }
                } catch (reportError: Exception) {
                    updateUploadStatus("upload failed (" + reportError.javaClass.simpleName + ")")
                    android.util.Log.e("JARVIS_DIAGNOSTICS", "Could not store diagnostic report remotely", reportError)
                } finally {
                    connection?.disconnect()
                }
            }
        }.onFailure {
            updateUploadStatus("upload queue failed (" + it.javaClass.simpleName + ")")
            android.util.Log.e("JARVIS_DIAGNOSTICS", "Diagnostic upload queue rejected a report", it)
        }
    }

    private fun diagnose(error: Throwable, original: String): String {
        val message = (error.message ?: "").lowercase()
        val specific = when {
            error is java.net.UnknownHostException ->
                "DNS could not resolve the service host. Check Wi-Fi/mobile data, disable any DNS filter temporarily, and retry."
            error is java.net.SocketTimeoutException ->
                "The service did not respond before the timeout. Retry once on a stable connection; if it repeats, check the Worker and provider status."
            error is javax.net.ssl.SSLException ->
                "The secure connection failed. Check the phone's date and time, update Android system components, and retry on another network."
            error is java.net.ConnectException ->
                "The server refused or could not accept the connection. Check that the Worker is deployed and the provider is reachable."
            error is SecurityException ->
                "Android blocked this action because a permission or system access setting is missing. Review the permission for this feature in Android Settings."
            error is org.json.JSONException ->
                "The service response was not valid JSON in the format JARVIS expected. This likely needs a response-format or API compatibility fix in the app or Worker."
            message.contains("401") || message.contains("unauthorized") ->
                "The provider rejected authentication. Verify the server-side API secret is present and valid; never put the key in the Android app."
            message.contains("403") || message.contains("forbidden") ->
                "The provider denied access. Check the account's model access and Worker permissions."
            message.contains("404") || message.contains("not found") ->
                "The requested API route or model was not found. Check the endpoint path and model name in the Worker."
            message.contains("429") || message.contains("rate limit") || message.contains("quota") ->
                "The service rate limit or free quota was reached. Wait for its reset window and retry; JARVIS should not switch to a paid model."
            message.contains("500") || message.contains("502") || message.contains("503") || message.contains("504") ->
                "The server or upstream provider returned an error. Check Worker logs and provider status, then retry after the service recovers."
            else -> ""
        }
        return if (specific.isBlank()) original else "$specific Original guidance: $original"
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
                appendLine("Upload status: ${item.optString("uploadStatus", "unknown")}")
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
