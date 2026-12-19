package com.jarvis.assistant

import android.content.Context
import android.Manifest
import android.content.ContentUris
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import android.net.Uri
import android.content.ContentResolver
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Handler
import android.os.Looper
import android.util.Base64
import org.json.JSONObject
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.zip.ZipInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper

/** Optional integrations. Secrets are encrypted with a key held in Android Keystore. */
class JarvisConnections(private val context: Context) {
    private val prefs = context.getSharedPreferences("jarvis_connections", Context.MODE_PRIVATE)
    private val alias = "jarvis_connections_key"

    fun saveHomeAssistant(url: String, token: String) {
        val clean = validateBaseUrl(url)
        require(token.isNotBlank() && token.length <= 4096)
        prefs.edit().putString("ha_url", clean).putString("ha_token", encrypt(token)).apply()
    }

    fun savePcCompanion(url: String, token: String) {
        val clean = validateBaseUrl(url)
        require(token.length in 20..256)
        prefs.edit().putString("pc_url", clean).putString("pc_token", encrypt(token)).apply()
    }

    fun saveEmergencyNumber(number: String) {
        val clean = number.trim()
        require(clean.matches(Regex("""\+?[0-9*#]{3,20}""")))
        prefs.edit().putString("emergency_number", encrypt(clean)).apply()
    }

    fun emergencyNumber(): String? = decrypt(prefs.getString("emergency_number", null))


    fun saveDeveloperGitHubToken(token: String) {
        val clean = token.trim()
        require(clean.length in 20..300 && clean.matches(Regex("[A-Za-z0-9_]+"))) {
            "Enter a valid GitHub personal access token."
        }
        prefs.edit().putString("developer_github_token", encrypt(clean)).apply()
    }

    fun developerGitHubToken(): String? = decrypt(prefs.getString("developer_github_token", null))
    fun clearDeveloperGitHubToken() { prefs.edit().remove("developer_github_token").apply() }

    fun saveDeveloperCloudflareToken(token: String) {
        val clean = token.trim()
        require(clean.length in 20..512 && clean.matches(Regex("[A-Za-z0-9_-]+"))) {
            "Enter a valid Cloudflare API token."
        }
        prefs.edit().putString("developer_cloudflare_token", encrypt(clean)).apply()
    }

    fun developerCloudflareToken(): String? = decrypt(prefs.getString("developer_cloudflare_token", null))

    fun saveDeveloperCloudflareAccountId(accountId: String) {
        val clean = accountId.trim()
        require(clean.matches(Regex("[A-Fa-f0-9]{32}"))) {
            "Cloudflare Account IDs contain exactly 32 hexadecimal characters."
        }
        prefs.edit().putString("developer_cloudflare_account_id", clean).apply()
    }

    fun developerCloudflareAccountId(): String? =
        prefs.getString("developer_cloudflare_account_id", null)


    fun clearDeveloperCloudflareToken() {
        prefs.edit().remove("developer_cloudflare_token").remove("developer_cloudflare_account_id").apply()
    }

    fun connectionStatus(): String {
        val home = if (!prefs.getString("ha_url", null).isNullOrBlank()) "Home Assistant: configured" else "Home Assistant: not configured"
        val pc = if (!prefs.getString("pc_url", null).isNullOrBlank()) "PC companion: configured" else "PC companion: not configured"
        return "$home\n$pc"
    }

    suspend fun homeAssistant(service: String, entityId: String): String = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val base = prefs.getString("ha_url", null) ?: return@withContext "Home Assistant is not connected. Add its local URL and long-lived access token in JARVIS settings."
        val token = decrypt(prefs.getString("ha_token", null)) ?: return@withContext "Home Assistant token is missing. Reconnect it in JARVIS settings."
        if (service !in setOf("light/turn_on", "light/turn_off", "switch/turn_on", "switch/turn_off", "scene/turn_on")) return@withContext "That Home Assistant action is not allowed."
        if (!entityId.matches(Regex("""[a-z_]+\.[a-zA-Z0-9_]+"""))) return@withContext "Use a Home Assistant entity ID such as light.kitchen."
        try {
            val body = JSONObject().put("entity_id", entityId).toString()
            val result = request("$base/api/services/$service", "POST", body, mapOf("Authorization" to "Bearer $token"))
            if (result.first in 200..299) "Home Assistant accepted the $service request for $entityId."
            else "Home Assistant returned HTTP ${result.first}. Check its URL, token, and entity ID."
        } catch (_: Exception) { "Couldn't reach Home Assistant. Check that its server is online and reachable on this network." }
    }

    suspend fun pcCommand(command: String): String = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val base = prefs.getString("pc_url", null) ?: return@withContext "PC companion is not connected. Set its local network address and shared token in JARVIS settings."
        val token = decrypt(prefs.getString("pc_token", null)) ?: return@withContext "PC companion token is missing."
        val openUrl = command.startsWith("open_url:")
        val url = if (openUrl) command.removePrefix("open_url:") else ""
        if (command !in setOf("lock", "volume_up", "volume_down", "mute", "unmute", "show_status") &&
            (!openUrl || url.length > 2000 || !url.startsWith("https://", true) || Uri.parse(url).host.isNullOrBlank())) {
            return@withContext "That PC command is not on the safe command list. Website opening only accepts HTTPS links."
        }
        try {
            val body = if (openUrl) JSONObject().put("command", "open_url").put("url", url)
                else JSONObject().put("command", command)
            val result = request("$base/jarvis/command", "POST", body.toString(), mapOf("X-Jarvis-Token" to token))
            if (result.first in 200..299) JSONObject(result.second).optString("message").ifBlank { "PC companion completed the request." }
            else "PC companion returned HTTP ${result.first}. Check that it is running on the same network."
        } catch (_: Exception) { "Couldn't reach the PC companion. Check its address, firewall, and that it is running." }
    }

    suspend fun weather(city: String): String = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val place = city.trim()
        if (place.isBlank() || place.length > 100) return@withContext "Tell me a city, for example: weather in Phoenix."
        try {
            val geo = getJson("https://geocoding-api.open-meteo.com/v1/search?name=" + enc(place) + "&count=1&language=en&format=json")
            val first = geo.optJSONArray("results")?.optJSONObject(0) ?: return@withContext "I couldn't find that city."
            val lat = first.optDouble("latitude")
            val lon = first.optDouble("longitude")
            val name = first.optString("name")
            val country = first.optString("country")
            val forecast = getJson("https://api.open-meteo.com/v1/forecast?latitude=$lat&longitude=$lon&current=temperature_2m,relative_humidity_2m,apparent_temperature,weather_code,wind_speed_10m&temperature_unit=fahrenheit&wind_speed_unit=mph")
            val current = forecast.optJSONObject("current") ?: return@withContext "Weather data was unavailable."
            val code = current.optInt("weather_code")
            val condition = when (code) {
                0 -> "clear"; 1,2 -> "mostly clear"; 3 -> "cloudy"; 45,48 -> "foggy"
                51,53,55,56,57 -> "drizzle"; 61,63,65,66,67,80,81,82 -> "rain"
                71,73,75,77,85,86 -> "snow"; 95,96,99 -> "thunderstorms"; else -> "changeable"
            }
            "Current weather in $name, $country: ${current.optDouble("temperature_2m").toInt()}°F, $condition. Feels like ${current.optDouble("apparent_temperature").toInt()}°F, humidity ${current.optInt("relative_humidity_2m")}%, wind ${current.optDouble("wind_speed_10m").toInt()} mph."
        } catch (_: Exception) { "I couldn't retrieve the weather. Check your internet connection and try again." }
    }

    suspend fun dailyBriefing(notifications: List<String>): String = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val date = SimpleDateFormat("EEEE, MMMM d", Locale.getDefault()).format(Date(now))
        val time = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(now))
        val events = if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED) {
            try {
                val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
                ContentUris.appendId(builder, now)
                ContentUris.appendId(builder, now + 24L * 60L * 60L * 1000L)
                val projection = arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.EVENT_LOCATION, CalendarContract.Instances.ALL_DAY)
                context.contentResolver.query(builder.build(), projection, null, null, CalendarContract.Instances.BEGIN + " ASC")?.use { cursor ->
                    val titleIndex = cursor.getColumnIndex(CalendarContract.Instances.TITLE)
                    val beginIndex = cursor.getColumnIndex(CalendarContract.Instances.BEGIN)
                    val locationIndex = cursor.getColumnIndex(CalendarContract.Instances.EVENT_LOCATION)
                    val allDayIndex = cursor.getColumnIndex(CalendarContract.Instances.ALL_DAY)
                    buildList {
                        while (cursor.moveToNext() && size < 12) {
                            val title = cursor.getString(titleIndex).orEmpty().ifBlank { "Untitled event" }
                            val begin = cursor.getLong(beginIndex)
                            val allDay = cursor.getInt(allDayIndex) == 1
                            val start = if (allDay) "All day" else SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(begin))
                            val location = cursor.getString(locationIndex).orEmpty()
                            add("$start: $title" + if (location.isBlank()) "" else " ($location)")
                        }
                    }
                }.orEmpty()
            } catch (_: Exception) { emptyList() }
        } else emptyList()
        val calendarText = if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED)
            "Calendar access is off. Enable it in JARVIS settings to include your next 24 hours."
        else events.takeIf { it.isNotEmpty() }?.joinToString("\n") ?: "No upcoming calendar events in the next 24 hours."
        val noticeText = notifications.take(5).joinToString("\n").ifBlank { "No recent notifications." }
        "Daily briefing for $date. Current time: $time.\nCalendar:\n$calendarText\nRecent notifications:\n$noticeText"
    }

    suspend fun searchAndSummarize(query: String, ai: suspend (String) -> String): String {
        val q = query.trim()
        if (q.isBlank() || q.length > 180) return "Tell me what to search for."
        return try {
            val url = "https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch=" + enc(q) + "&srlimit=5&format=json&utf8=1"
            val json = getJson(url)
            val results = json.optJSONObject("query")?.optJSONArray("search")
            if (results == null || results.length() == 0) return "I couldn't find useful search results for '$q'."
            val snippets = (0 until results.length()).mapNotNull { i ->
                results.optJSONObject(i)?.let { "${it.optString("title")}: ${android.text.Html.fromHtml(it.optString("snippet"), android.text.Html.FROM_HTML_MODE_LEGACY).toString()}" }
            }
            ai("Answer the user's search question using only these search snippets. State if the snippets do not fully answer it. Query: $q\n\n" + snippets.joinToString("\n"))
        } catch (_: Exception) { "Live search failed. Check your internet connection and try again." }
    }

    /** Searches Wikipedia's public API and gives traceable source links to the research workflow. */
    suspend fun researchAndSummarize(query: String, ai: suspend (String) -> String): String {
        val q = query.trim()
        if (q.isBlank() || q.length > 180) return "Tell me what topic to research."
        return try {
            val url = "https://en.wikipedia.org/w/api.php?action=query&list=search&srsearch=" + enc(q) + "&srlimit=7&format=json&utf8=1"
            val json = getJson(url)
            val results = json.optJSONObject("query")?.optJSONArray("search")
            if (results == null || results.length() == 0) return "No research sources found for: $q"
            val sources = (0 until results.length()).mapNotNull { i ->
                results.optJSONObject(i)?.let { item ->
                    val title = item.optString("title")
                    val snippet = android.text.Html.fromHtml(item.optString("snippet"), android.text.Html.FROM_HTML_MODE_LEGACY).toString()
                    val page = "https://en.wikipedia.org/wiki/" + URLEncoder.encode(title.replace(" ", "_"), "UTF-8").replace("%2F", "/")
                    "Source: $title\nURL: $page\nSearch excerpt: $snippet"
                }
            }
            ai("Research question: $q\nUse only the source excerpts below. Provide key findings, source links, evidence limits, and unanswered questions. Do not claim you read full articles; these are search excerpts.\n\n" + sources.joinToString("\n\n"))
        } catch (_: Exception) { "Research search failed. Check your internet connection and try again." }
    }

    fun readTextDocument(resolver: ContentResolver, uri: Uri): String {
        val mime = resolver.getType(uri).orEmpty().lowercase()
        val name = uri.lastPathSegment.orEmpty().lowercase()
        val input = resolver.openInputStream(uri) ?: throw IllegalArgumentException("Couldn't open that file.")
        val text = input.use { stream ->
            when {
                mime == "application/pdf" || name.endsWith(".pdf") -> {
                    val pdfBytes = stream.readBytes()
                    require(pdfBytes.size <= 20 * 1024 * 1024) {
                        "PDF files must be 20 MB or smaller."
                    }
                    PDFBoxResourceLoader.init(context)
                    PDDocument.load(ByteArrayInputStream(pdfBytes)).use { document ->
                        PDFTextStripper().getText(document).take(24000)
                    }
                }
                mime.contains("wordprocessingml") || name.endsWith(".docx") -> {
                    val xml = ZipInputStream(stream).use { zip ->
                        var found = ""
                        while (true) {
                            val entry = zip.nextEntry ?: break
                            if (entry.name == "word/document.xml") {
                                found = zip.bufferedReader(Charsets.UTF_8).readText()
                                break
                            }
                        }
                        found
                    }
                    android.text.Html.fromHtml(xml.replace(Regex("""</w:p>"""), "<br/>").replace(Regex("""<[^>]+>"""), " "), android.text.Html.FROM_HTML_MODE_LEGACY).toString()
                }
                mime.startsWith("text/") || mime.contains("json") || mime.contains("xml") || mime.contains("csv") ||
                    name.endsWith(".txt") || name.endsWith(".md") || name.endsWith(".csv") || name.endsWith(".json") || name.endsWith(".xml") || name.endsWith(".html") ->
                    BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
                else -> throw IllegalArgumentException("This version can read PDF, text, Markdown, CSV, JSON, HTML, XML, and DOCX files.")
            }
        }
        return text.replace(Regex("""\s+"""), " ").trim().take(24000)
    }

    private fun validateBaseUrl(value: String): String {
        val uri = Uri.parse(value.trim().trimEnd('/'))
        val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        require((scheme == "http" || scheme == "https") && host.isNotBlank() && uri.encodedAuthority?.contains("@") != true)
        if (scheme == "http") {
            val privateIpv4 = host.startsWith("10.") || host.startsWith("192.168.") ||
                host == "127.0.0.1" || host.startsWith("127.") ||
                Regex("""^172\.(1[6-9]|2[0-9]|3[0-1])\.""").containsMatchIn(host)
            require(privateIpv4 || host == "localhost" || host.endsWith(".local")) {
                "Plain HTTP is only allowed for local network devices. Use HTTPS for remote servers."
            }
        }
        return uri.toString()
    }

    private fun enc(value: String) = java.net.URLEncoder.encode(value, "UTF-8")

    private fun getJson(url: String): JSONObject {
        val result = request(url, "GET", null, mapOf("User-Agent" to "JARVIS-Android/0.18.2 (personal assistant)"))
        if (result.first !in 200..299) throw IllegalStateException("HTTP ${result.first}")
        return JSONObject(result.second)
    }

    private fun request(url: String, method: String, body: String?, headers: Map<String, String>): Pair<Int, String> {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 9000
            connection.readTimeout = 14000
            connection.setRequestProperty("Accept", "application/json")
            headers.forEach { (key, value) -> connection.setRequestProperty(key, value) }
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            val stream = if (status in 200..299) connection.inputStream else connection.errorStream
            val response = stream?.bufferedReader()?.use { it.readText() }.orEmpty().take(100000)
            return status to response
        } finally { connection.disconnect() }
    }

    private fun key(): SecretKey {
        val store = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = store.getKey(alias, null) as? SecretKey
        if (existing != null) return existing
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        return generator.generateKey()
    }

    private fun encrypt(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(cipher.iv + encrypted, Base64.NO_WRAP)
    }

    private fun decrypt(value: String?): String? {
        if (value.isNullOrBlank()) return null
        return try {
            val bytes = Base64.decode(value, Base64.NO_WRAP)
            val iv = bytes.copyOfRange(0, 12)
            val data = bytes.copyOfRange(12, bytes.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv))
            String(cipher.doFinal(data), Charsets.UTF_8)
        } catch (_: Exception) { null }
    }
}

object JarvisPhoneFinder {
    private var ringtone: Ringtone? = null
    private val handler = Handler(Looper.getMainLooper())
    fun start(context: Context): String {
        stop()
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: return "No ringtone is set on this phone."
        ringtone = RingtoneManager.getRingtone(context.applicationContext, uri)
        val active = ringtone ?: return "Couldn't start the phone finder sound."
        active.play()
        handler.postDelayed({ stop() }, 20000)
        return "Playing your ringtone for up to 20 seconds. Say 'stop phone finder' to stop it."
    }
    fun stop(): String {
        handler.removeCallbacksAndMessages(null)
        runCatching { ringtone?.stop() }
        ringtone = null
        return "Phone finder sound stopped."
    }
}
