package com.jarvis.assistant

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

internal object CloudAiClient {
    private const val ENDPOINT = "https://jarvis-assistant-api.duckbahaduri.workers.dev/command"
    private const val VOICE_ENDPOINT = "https://jarvis-assistant-api.duckbahaduri.workers.dev/voice/transcribe"

    suspend fun transcribeWav(audioWav: ByteArray, languageCode: String = "en", dialect: String? = null): String = withContext(Dispatchers.IO) {
        require(audioWav.size in 48..1_500_000) { "The voice recording is empty or too large." }
        val connection = (URL(VOICE_ENDPOINT).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 8_000
            readTimeout = 30_000
            doOutput = true
            setRequestProperty("Content-Type", "audio/wav")
            setRequestProperty("X-Jarvis-Language", languageCode.take(8))
            if (!dialect.isNullOrBlank()) setRequestProperty("X-Jarvis-Dialect", dialect.take(32))
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "JARVIS-Android/0.19.0")
        }
        try {
            connection.outputStream.use { it.write(audioWav) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val raw = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            val result = JSONObject(raw)
            if (status !in 200..299) {
                throw IllegalStateException(result.optString("error").ifBlank { "Voice transcription failed (HTTP $status)." })
            }
            result.optString("text").trim().takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("No speech was recognized. Please try again.")
        } finally {
            connection.disconnect()
        }
    }

    suspend fun reply(message: String, history: List<Pair<String, String>>, ageGroup: String, imageData: String? = null, documentMode: Boolean = false): String =
        withContext(Dispatchers.IO) {
            val connection = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8_000
                readTimeout = 35_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "JARVIS-Android/0.19.0")
            }
            try {
                val turns = JSONArray()
                history.takeLast(6).forEach { (user, assistant) ->
                    turns.put(JSONObject().put("user", user.take(900)).put("assistant", assistant.take(1200)))
                }
                val payload = JSONObject().put("message", message.take(if (documentMode) 24000 else 3000)).put("history", turns).put("ageGroup", if (ageGroup == "adult") "adult" else "under18")
                if (documentMode) payload.put("document", true)
                if (!imageData.isNullOrBlank()) payload.put("image", imageData)
                OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }

                val status = connection.responseCode
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                val raw = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
                val result = JSONObject(raw)
                if (status !in 200..299) {
                    throw IllegalStateException(result.optString("error").ifBlank { "AI request failed (HTTP $status)." })
                }
                result.optString("reply").takeIf { it.isNotBlank() }
                    ?: throw IllegalStateException("JARVIS received an empty AI response.")
            } finally {
                connection.disconnect()
            }
        }
}