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

internal data class JarvisLiveTranslation(
    val sourceText: String,
    val sourceLanguageCode: String,
    val sourceLanguageName: String,
    val translation: String
)

internal data class JarvisAiToolCall(val id: String, val name: String, val arguments: String)

internal data class JarvisAiToolResponse(
    val reply: String,
    val toolCalls: List<JarvisAiToolCall>,
    val assistantToolMessage: JSONObject?
)

internal object CloudAiClient {
    private const val BASE_URL = "https://jarvis-assistant-api.duckbahaduri.workers.dev"
    private const val ENDPOINT = "$BASE_URL/command"
    private const val VOICE_ENDPOINT = "$BASE_URL/voice/transcribe"
    private const val LIVE_TRANSLATION_ENDPOINT = "$BASE_URL/voice/translate"
    private const val SPEECH_ENDPOINT = "$BASE_URL/voice/speak"
    private const val IMAGE_ENDPOINT = "$BASE_URL/image/generate"
    private const val IMAGE_EDIT_ENDPOINT = "$BASE_URL/image/edit"

    suspend fun transcribeWav(
        audioWav: ByteArray,
        languageCode: String? = "en",
        dialect: String? = null
    ): String = withContext(Dispatchers.IO) {
        require(audioWav.size in 48..1_500_000) { "The voice recording is empty or too large." }
        val connection = (URL(VOICE_ENDPOINT).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 8_000
            readTimeout = 30_000
            doOutput = true
            setRequestProperty("Content-Type", "audio/wav")
            languageCode?.takeIf { it.isNotBlank() }?.let { setRequestProperty("X-Jarvis-Language", it.take(8)) }
            if (!dialect.isNullOrBlank()) setRequestProperty("X-Jarvis-Dialect", dialect.take(32))
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "JARVIS-Android/0.30.0")
        }
        try {
            connection.outputStream.use { it.write(audioWav) }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val raw = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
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

    suspend fun translateVoiceTurn(audioWav: ByteArray, partnerLanguage: String): JarvisLiveTranslation =
        withContext(Dispatchers.IO) {
            require(audioWav.size in 48..1_500_000) { "The voice recording is empty or too large." }
            val partner = partnerLanguage.trim().take(80).ifBlank { "Afghan Dari" }
            val connection = (URL(LIVE_TRANSLATION_ENDPOINT).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8_000
                readTimeout = 45_000
                doOutput = true
                setRequestProperty("Content-Type", "audio/wav")
                setRequestProperty("X-Jarvis-Partner-Language", partner)
                setRequestProperty("Accept", "application/json")
                setRequestProperty("User-Agent", "JARVIS-Android/0.30.0")
            }
            try {
                connection.outputStream.use { it.write(audioWav) }
                val status = connection.responseCode
                val stream = if (status in 200..299) connection.inputStream else connection.errorStream
                val raw = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                val result = JSONObject(raw)
                if (status !in 200..299) {
                    throw IllegalStateException(
                        result.optString("error").ifBlank { "Live translation failed (HTTP $status)." }
                    )
                }
                val spoken = result.optString("source_text").trim()
                val languageCode = result.optString("source_language_code").trim().lowercase()
                val languageName = result.optString("source_language_name").trim()
                val translation = result.optString("translation").trim()
                require(spoken.isNotBlank() && languageCode.matches(Regex("^[a-z]{2,3}$")) && translation.isNotBlank()) {
                    "JARVIS received an incomplete live-translation result. Please repeat that sentence."
                }
                JarvisLiveTranslation(
                    sourceText = spoken.take(2500),
                    sourceLanguageCode = languageCode,
                    sourceLanguageName = languageName.ifBlank { languageCode }.take(60),
                    translation = translation.take(2500)
                )
            } finally {
                connection.disconnect()
            }
        }

    suspend fun synthesizeSpeech(text: String): ByteArray =
        withContext(Dispatchers.IO) {
            val cleanText = text.trim().take(2_500)
            require(cleanText.isNotEmpty()) { "There is no text to speak." }
            val connection = (URL(SPEECH_ENDPOINT).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 8_000
                readTimeout = 45_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Accept", "audio/mpeg, application/json")
                setRequestProperty("User-Agent", "JARVIS-Android/0.30.0")
            }
            try {
                // Leave provider-side speed unset so xKiro can send audio chunks as it generates them.
                val payload = JSONObject().put("text", cleanText)
                OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
                val status = connection.responseCode
                val contentType = connection.contentType.orEmpty()
                if (status !in 200..299) {
                    val raw = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    val result = runCatching { JSONObject(raw) }.getOrNull()
                    val code = result?.optString("code").orEmpty()
                    val message = result?.optString("error").orEmpty()
                    val detail = listOf(code, message).filter { it.isNotBlank() }.joinToString(": ")
                    throw IllegalStateException(detail.ifBlank { "JARVIS voice generation failed (HTTP $status)." })
                }
                if (!contentType.startsWith("audio/", ignoreCase = true)) {
                    throw IllegalStateException("The voice service returned an invalid audio format.")
                }
                val audio = connection.inputStream.use { it.readBytes() }
                require(audio.size in 128..6_000_000) {
                    "The voice service returned empty or oversized audio."
                }
                audio
            } finally {
                connection.disconnect()
            }
        }

    suspend fun reply(
        message: String,
        history: List<Pair<String, String>>,
        ageGroup: String,
        imageData: String? = null,
        documentMode: Boolean = false,
        responseMode: String? = null
    ): String = withContext(Dispatchers.IO) {
        val connection = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 8_000
            readTimeout = 35_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "JARVIS-Android/0.30.0")
        }
        try {
            val turns = JSONArray()
            history.takeLast(6).forEach { (user, assistant) ->
                turns.put(JSONObject().put("user", user.take(900)).put("assistant", assistant.take(1200)))
            }
            val payload = JSONObject()
                .put("message", message.take(if (documentMode) 24_000 else 3_000))
                .put("history", turns)
                .put("ageGroup", if (ageGroup == "adult") "adult" else "under18")
            if (documentMode) payload.put("document", true)
            if (!responseMode.isNullOrBlank()) payload.put("responseMode", responseMode)
            if (!imageData.isNullOrBlank()) payload.put("image", imageData)
            OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }

            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val raw = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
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


    suspend fun translateText(
        text: String,
        targetLanguage: String,
        sourceLanguage: String? = null,
        ageGroup: String = "under18"
    ): String {
        val sourceText = text.trim()
        val target = targetLanguage.trim()
        require(sourceText.isNotBlank() && sourceText.length <= 2_500) {
            "Translation text must contain 1 to 2,500 characters."
        }
        require(target.isNotBlank() && target.length <= 100) {
            "Choose a target language before translating."
        }
        val source = sourceLanguage?.trim()?.takeIf { it.isNotBlank() }?.take(100)
        val instruction = buildString {
            append("Translate the exact source text below into ")
            append(target)
            append(". ")
            if (source != null) {
                append("The source language is ")
                append(source)
                append(". ")
            } else {
                append("Detect the source language automatically. ")
            }
            append("Preserve the original meaning, names, numbers, tone, and formatting. ")
            append("For Farsi or Afghan Dari, use Persian/Arabic script, not Latin transliteration. ")
            append("Return only the translation. Do not answer the source text or add explanations.\n\n")
            append("SOURCE TEXT:\n")
            append(sourceText)
        }
        return reply(instruction, emptyList(), ageGroup, responseMode = "translation")
            .trim()
            .also { require(it.isNotBlank()) { "The translation service returned an empty result." } }
    }

    suspend fun replyWithTools(
        message: String,
        history: List<Pair<String, String>>,
        ageGroup: String,
        toolMessages: JSONArray,
        allowTools: Boolean = true,
        imageData: String? = null,
        responseMode: String? = null
    ): JarvisAiToolResponse = withContext(Dispatchers.IO) {
        val connection = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 8_000
            readTimeout = 45_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "JARVIS-Android/0.30.0")
        }
        try {
            val turns = JSONArray()
            history.takeLast(6).forEach { (user, assistant) ->
                turns.put(JSONObject().put("user", user.take(900)).put("assistant", assistant.take(1200)))
            }
            val payload = JSONObject()
                .put("message", message.take(3_000))
                .put("history", turns)
                .put("ageGroup", if (ageGroup == "adult") "adult" else "under18")
                .put("allowTools", allowTools)
                .put("toolMessages", toolMessages)
            if (!responseMode.isNullOrBlank()) payload.put("responseMode", responseMode)
            if (!imageData.isNullOrBlank()) payload.put("image", imageData)
            OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }

            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val raw = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val result = JSONObject(raw)
            if (status !in 200..299) {
                throw IllegalStateException(result.optString("error").ifBlank { "AI request failed (HTTP $status)." })
            }
            val callsJson = result.optJSONArray("toolCalls") ?: JSONArray()
            val calls = (0 until callsJson.length()).mapNotNull { index ->
                val call = callsJson.optJSONObject(index) ?: return@mapNotNull null
                val id = call.optString("id").trim()
                val name = call.optString("name").trim()
                val arguments = call.optString("arguments", "{}")
                if (id.isBlank() || name.isBlank()) null
                else JarvisAiToolCall(id, name, arguments)
            }
            val assistantToolMessage = result.optJSONObject("assistantToolMessage")
            if (calls.isNotEmpty() && assistantToolMessage == null) {
                throw IllegalStateException("JARVIS received tool calls without their assistant message.")
            }
            JarvisAiToolResponse(
                reply = result.optString("reply").trim(),
                toolCalls = calls,
                assistantToolMessage = assistantToolMessage
            )
        } finally {
            connection.disconnect()
        }
    }

    suspend fun generateImage(prompt: String): ByteArray =
        requestImage(IMAGE_ENDPOINT, prompt, null)

    suspend fun editImage(prompt: String, imageData: String): ByteArray =
        requestImage(IMAGE_EDIT_ENDPOINT, prompt, imageData)

    private suspend fun requestImage(
        endpoint: String,
        prompt: String,
        imageData: String?
    ): ByteArray = withContext(Dispatchers.IO) {
        require(prompt.isNotBlank() && prompt.length <= 2_048) {
            "Image prompts must be between 1 and 2,048 characters."
        }
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 8_000
            readTimeout = 90_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("Accept", "image/jpeg, application/json")
            setRequestProperty("User-Agent", "JARVIS-Android/0.30.0")
        }
        try {
            val payload = JSONObject().put("prompt", prompt.trim())
            if (!imageData.isNullOrBlank()) payload.put("image", imageData)
            OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
            val status = connection.responseCode
            val contentType = connection.contentType.orEmpty()
            if (status !in 200..299) {
                val raw = connection.errorStream?.bufferedReader()?.use { it.readText() }.orEmpty()
                val result = runCatching { JSONObject(raw) }.getOrNull()
                val code = result?.optString("code").orEmpty()
                val diagnosticId = result?.optString("diagnosticId").orEmpty()
                val message = result?.optString("error").orEmpty()
                val detail = listOf(
                    code.takeIf { it.isNotBlank() },
                    message.takeIf { it.isNotBlank() },
                    diagnosticId.takeIf { it.isNotBlank() }?.let { "diagnostic $it" }
                ).filterNotNull().joinToString(": ")
                throw IllegalStateException(detail.ifBlank { "Image request failed (HTTP $status)." })
            }
            if (!contentType.startsWith("image/", ignoreCase = true)) {
                val raw = connection.inputStream.bufferedReader().use { it.readText() }
                val message = runCatching { JSONObject(raw).optString("error") }.getOrNull()
                throw IllegalStateException(message?.takeIf { it.isNotBlank() } ?: "The image service returned an invalid response.")
            }
            val bytes = connection.inputStream.use { it.readBytes() }
            require(bytes.size in 4_096..8_000_000) {
                "The image service returned an empty or oversized image."
            }
            bytes
        } finally {
            connection.disconnect()
        }
    }
}
