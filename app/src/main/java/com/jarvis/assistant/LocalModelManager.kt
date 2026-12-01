package com.jarvis.assistant

import android.content.Context
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object LocalModelManager {
    const val MODEL_NAME = "qwen3_0.6b_nothink_q4_block32_ekv1280.litertlm"
    const val MODEL_SIZE_LABEL = "about 329 MiB"
    private const val MODEL_URL =
        "https://huggingface.co/litert-community/Qwen3-0.6B-int4/resolve/main/qwen3_0.6b_nothink_q4_block32_ekv1280.litertlm"

    fun modelFile(context: Context): File =
        File(File(context.filesDir, "models").apply { mkdirs() }, MODEL_NAME)

    suspend fun download(context: Context, onProgress: (Int) -> Unit): File =
        withContext(Dispatchers.IO) {
            val destination = modelFile(context)
            if (destination.isFile && destination.length() > 300_000_000L) {
                onProgress(100)
                return@withContext destination
            }
            val temporary = File(destination.parentFile, "$MODEL_NAME.part")
            temporary.delete()
            val connection = (URL(MODEL_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 20_000
                readTimeout = 120_000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "JARVIS-Android/0.9.9")
            }
            try {
                connection.connect()
                val status = connection.responseCode
                check(status in 200..299) { "Model download failed (HTTP $status)." }
                val total = connection.contentLengthLong
                BufferedInputStream(connection.inputStream).use { input ->
                    BufferedOutputStream(temporary.outputStream()).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var copied = 0L
                        var lastReported = -1
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            copied += count
                            if (total > 0L) {
                                val percent = ((copied * 100L) / total).toInt().coerceIn(0, 100)
                                if (percent != lastReported) {
                                    lastReported = percent
                                    onProgress(percent)
                                }
                            }
                        }
                        output.flush()
                    }
                }
                check(temporary.length() > 300_000_000L && (total <= 0L || temporary.length() == total)) {
                    "The downloaded model is incomplete (${temporary.length()} bytes). Check your connection and retry."
                }
                if (destination.exists()) destination.delete()
                check(temporary.renameTo(destination)) { "Couldn't move the downloaded model into JARVIS storage." }
                onProgress(100)
                destination
            } catch (error: Exception) {
                temporary.delete()
                throw error
            } finally {
                connection.disconnect()
            }
        }

    fun delete(context: Context): Boolean {
        val file = modelFile(context)
        return !file.exists() || file.delete()
    }
}
