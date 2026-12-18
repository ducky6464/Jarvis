package com.jarvis.assistant

import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Sends technical failure details only. It never receives chat text, images,
 * clipboard contents, notification contents, or file data.
 */
internal object JarvisErrorReporter {
    private const val ENDPOINT = "https://jarvis-assistant-api.duckbahaduri.workers.dev/report"

    fun report(context: Context, feature: String, error: Throwable, suggestedFix: String) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences("jarvis_error_reports", Context.MODE_PRIVATE)
        val key = feature.lowercase().replace(Regex("[^a-z0-9]+"), "_").take(60)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(key, 0L) < 5 * 60 * 1000L) return
        prefs.edit().putLong(key, now).apply()

        val errorType = error.javaClass.simpleName.take(100).ifBlank { "UnknownError" }
        val errorMessage = (error.message ?: "No error message supplied")
            .replace(Regex("data:image/[^\\s]+"), "[image data redacted]")
            .replace(Regex("(?i)(token|password|secret)=\\S+"), "$1=[redacted]")
            .take(500)
        val payload = JSONObject()
            .put("feature", feature.take(80))
            .put("errorType", errorType)
            .put("errorMessage", errorMessage)
            .put("suggestedFix", suggestedFix.take(500))
            .put("appVersion", runCatching {
                app.packageManager.getPackageInfo(app.packageName, 0).versionName ?: "unknown"
            }.getOrDefault("unknown"))
            .put("androidApi", Build.VERSION.SDK_INT)

        Thread {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 7000
                    readTimeout = 7000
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
        }.start()
    }
}
