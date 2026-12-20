package com.jarvis.assistant

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.security.KeyStore
import java.util.Locale
import java.util.zip.ZipInputStream
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Private, encrypted local index of a user-selected ChatGPT data export.
 * The archive is never uploaded. Only matching excerpts are returned to the
 * assistant when the user asks a question that needs past ChatGPT context.
 */
internal object ChatGPTArchiveStore {
    private const val FILE_NAME = "chatgpt_history.enc"
    private const val KEY_ALIAS = "jarvis_chatgpt_history_v1"
    private const val MAX_IMPORT_BYTES = 60 * 1024 * 1024
    private const val MAX_STORED_CHARS = 24 * 1024 * 1024
    private const val MAX_CONVERSATIONS = 2500
    private const val MAX_MESSAGES_PER_CONVERSATION = 250

    data class ImportResult(val conversations: Int, val messages: Int)

    @Synchronized
    fun importArchive(context: Context, uri: Uri): ImportResult {
        val raw = context.contentResolver.openInputStream(uri)?.use { input ->
            readBounded(input, MAX_IMPORT_BYTES)
        } ?: throw IllegalArgumentException("The selected ChatGPT export could not be opened.")

        val jsonBytes = if (raw.size >= 4 && raw[0] == 'P'.code.toByte() && raw[1] == 'K'.code.toByte()) {
            ZipInputStream(raw.inputStream()).use { zip ->
                var found: ByteArray? = null
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (!entry.isDirectory && entry.name.substringAfterLast('/') == "conversations.json") {
                        found = readBounded(zip, MAX_IMPORT_BYTES)
                        break
                    }
                }
                found ?: throw IllegalArgumentException("The ZIP does not contain conversations.json. Choose the ChatGPT data-export ZIP.")
            }
        } else raw

        val root = JSONArray(String(jsonBytes, Charsets.UTF_8))
        require(root.length() > 0) { "The ChatGPT export contains no conversations." }
        val stored = JSONArray()
        var totalMessages = 0
        var totalChars = 0

        for (i in 0 until minOf(root.length(), MAX_CONVERSATIONS)) {
            val conversation = root.optJSONObject(i) ?: continue
            val mapping = conversation.optJSONObject("mapping") ?: continue
            val messages = mutableListOf<Pair<Double, JSONObject>>()
            val keys = mapping.keys()
            while (keys.hasNext()) {
                val node = mapping.optJSONObject(keys.next()) ?: continue
                val message = node.optJSONObject("message") ?: continue
                val role = message.optJSONObject("author")?.optString("role").orEmpty()
                if (role != "user" && role != "assistant") continue
                val text = extractText(message.optJSONObject("content") ?: continue).trim()
                if (text.isBlank()) continue
                val timestamp = message.optDouble("create_time", 0.0).takeIf { it.isFinite() } ?: 0.0
                messages.add(timestamp to JSONObject().put("role", role).put("text", text.take(5000)).put("time", timestamp))
            }
            val ordered = messages.sortedBy { it.first }.takeLast(MAX_MESSAGES_PER_CONVERSATION)
            if (ordered.isEmpty()) continue
            val messageArray = JSONArray()
            ordered.forEach { messageArray.put(message.second) }
            val item = JSONObject()
                .put("id", conversation.optString("conversation_id", ""))
                .put("title", conversation.optString("title", "Untitled conversation").take(240))
                .put("created", conversation.optDouble("create_time", 0.0))
                .put("messages", messageArray)
            val size = item.toString().length
            if (totalChars + size > MAX_STORED_CHARS) break
            stored.put(item)
            totalChars += size
            totalMessages += ordered.size
        }

        require(stored.length() > 0) { "No readable user/assistant messages were found in the ChatGPT export." }
        val encrypted = encrypt(stored.toString().toByteArray(Charsets.UTF_8))
        val target = java.io.File(context.filesDir, FILE_NAME)
        val temp = java.io.File(context.filesDir, "$FILE_NAME.tmp")
        temp.writeBytes(encrypted)
        if (target.exists() && !target.delete()) {
            temp.delete()
            throw IllegalStateException("The previous ChatGPT history index could not be replaced.")
        }
        if (!temp.renameTo(target)) {
            temp.delete()
            throw IllegalStateException("The encrypted ChatGPT history index could not be saved.")
        }
        context.getSharedPreferences("jarvis_chatgpt_history", Context.MODE_PRIVATE).edit()
            .putInt("conversation_count", stored.length())
            .putInt("message_count", totalMessages)
            .putLong("imported_at", System.currentTimeMillis())
            .apply()
        return ImportResult(stored.length(), totalMessages)
    }

    @Synchronized
    fun search(context: Context, query: String): String {
        val file = java.io.File(context.filesDir, FILE_NAME)
        if (!file.exists()) return "No ChatGPT history export has been imported yet. Import your ChatGPT data export in JARVIS Settings > Privacy."
        val terms = query.lowercase(Locale.ROOT).split(Regex("""[^\p{L}\p{N}]+""")).filter { it.length >= 2 }.distinct()
        if (terms.isEmpty()) return "Give me a more specific topic or phrase to search in your imported ChatGPT history."
        val archive = JSONArray(String(decrypt(file.readBytes()), Charsets.UTF_8))
        data class Match(val score: Int, val title: String, val excerpts: List<String>, val created: Double)
        val matches = mutableListOf<Match>()
        for (i in 0 until archive.length()) {
            val conversation = archive.optJSONObject(i) ?: continue
            val messages = conversation.optJSONArray("messages") ?: continue
            val scored = mutableListOf<Pair<Int, String>>()
            for (j in 0 until messages.length()) {
                val message = messages.optJSONObject(j) ?: continue
                val text = message.optString("text")
                val lower = text.lowercase(Locale.ROOT)
                val score = terms.count { lower.contains(it) }
                if (score > 0) scored.add(score to (message.optString("role") + ": " + text))
            }
            val total = scored.sumOf { it.first }
            if (total > 0) {
                matches.add(Match(total, conversation.optString("title", "Untitled conversation"), scored.sortedByDescending { it.first }.take(3).map { it.second }, conversation.optDouble("created", 0.0)))
            }
        }
        if (matches.isEmpty()) return "I couldn't find a matching conversation in the imported ChatGPT history."
        val best = matches.sortedByDescending { it.score }.take(5)
        return "Matching imported ChatGPT conversations (local encrypted archive):\\n" + best.joinToString("\\n\\n") { match ->
            val date = if (match.created > 0) java.text.SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(java.util.Date((match.created * 1000).toLong())) else "date unavailable"
            "Title: ${match.title} ($date)\\n" + match.excerpts.joinToString("\\n")
        }.take(12000)
    }

    fun status(context: Context): String {
        val prefs = context.getSharedPreferences("jarvis_chatgpt_history", Context.MODE_PRIVATE)
        val count = prefs.getInt("conversation_count", 0)
        val messages = prefs.getInt("message_count", 0)
        return if (count == 0) "No ChatGPT archive imported." else "Imported $count ChatGPT conversations and $messages messages. Stored encrypted on this phone."
    }

    @Synchronized
    fun clear(context: Context): Boolean {
        val deleted = java.io.File(context.filesDir, FILE_NAME).let { !it.exists() || it.delete() }
        if (deleted) context.getSharedPreferences("jarvis_chatgpt_history", Context.MODE_PRIVATE).edit().clear().apply()
        return deleted
    }

    private fun extractText(content: JSONObject): String {
        val parts = content.optJSONArray("parts")
        if (parts != null) {
            return (0 until parts.length()).mapNotNull { index ->
                when (val part = parts.opt(index)) {
                    is String -> part
                    is JSONObject -> part.optString("text").takeIf { it.isNotBlank() }
                    else -> null
                }
            }.joinToString("\\n")
        }
        return content.optString("text", "")
    }

    private fun readBounded(input: java.io.InputStream, limit: Int): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            require(output.size() + read <= limit) { "The ChatGPT export is larger than the 60 MB import limit." }
            output.write(buffer, 0, read)
        }
        return output.toByteArray()
    }

    private fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return cipher.iv + cipher.doFinal(plain)
    }

    private fun decrypt(value: ByteArray): ByteArray {
        require(value.size > 12) { "The encrypted ChatGPT history file is invalid." }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, value.copyOfRange(0, 12)))
        return cipher.doFinal(value.copyOfRange(12, value.size))
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        ).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .build())
        return generator.generateKey()
    }
}
