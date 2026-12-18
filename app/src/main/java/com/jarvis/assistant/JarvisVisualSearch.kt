package com.jarvis.assistant

import android.text.Html
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

internal data class JarvisVisualEntry(
    val title: String,
    val description: String,
    val imageUrl: String,
    val pageUrl: String,
    val source: String,
    val license: String = ""
)

internal data class JarvisVisualPayload(
    val query: String,
    val summary: String,
    val images: List<JarvisVisualEntry>,
    val articles: List<JarvisVisualEntry>
)

internal object JarvisVisualSearch {
    private const val MARKER = "\u001eJARVIS_VISUAL_V1\u001e"

    fun queryFromRequest(request: String): String? {
        val clean = request.trim().trimEnd('.', '?', '!')
        val match = Regex(
            """^(?:please\s+)?(?:(?:jarvis)[, ]+)?(?:show(?:\s+me)?|display|find(?:\s+me)?|search(?:\s+google)?(?:\s+images)?(?:\s+for)?|google\s+search(?:\s+for)?|google(?:\s+images)?(?:\s+for)?|look\s+up)\s+(.+)$""",
            RegexOption.IGNORE_CASE
        ).matchEntire(clean) ?: return null
        var query = match.groupValues[1].trim()
        query = query.replace(
            Regex("""^(?:(?:a|an|some|a few|the)\s+)?(?:pictures?|images?|photos?)\s+of\s+""", RegexOption.IGNORE_CASE),
            ""
        ).trim()
        query = query.replace(Regex("""^(?:a|an|some|the)\s+""", RegexOption.IGNORE_CASE), "").trim()
        query = query.replace(Regex("""^of\s+""", RegexOption.IGNORE_CASE), "").trim()
        query = query.replace(
            Regex("""\s+(?:and\s+(?:tell\s+me|explain)\s+(?:about\s+)?(?:them|it|the\s+results))$""", RegexOption.IGNORE_CASE),
            ""
        ).trim()
        if (query.length !in 2..140) return null
        val lower = query.lowercase()
        if (lower.startsWith("how to ") || lower.startsWith("how do i ") ||
            lower.startsWith("why ") || lower.startsWith("what is ") ||
            lower.startsWith("who is ") || lower.startsWith("when is ")) return null
        return query
    }

    suspend fun search(query: String): JarvisVisualPayload = coroutineScope {
        val imageJob = async(Dispatchers.IO) { runCatching { searchCommons(query) } }
        val articleJob = async(Dispatchers.IO) { runCatching { searchWikipedia(query) } }
        val images = imageJob.await().getOrDefault(emptyList())
        val articles = articleJob.await().getOrDefault(emptyList())
        val summary = when {
            images.isEmpty() && articles.isEmpty() ->
                "I couldn't retrieve visual search results for \"$query\". Check your internet connection and try again."
            else ->
                "I found ${images.size} images and ${articles.size} reference pages for \"$query\". Tap a card to open its source. Use the Google buttons for broader live Google results."
        }
        JarvisVisualPayload(query, summary, images, articles)
    }

    fun encode(payload: JarvisVisualPayload): String {
        fun entries(values: List<JarvisVisualEntry>) = JSONArray().apply {
            values.forEach { item ->
                put(JSONObject()
                    .put("title", item.title)
                    .put("description", item.description)
                    .put("imageUrl", item.imageUrl)
                    .put("pageUrl", item.pageUrl)
                    .put("source", item.source)
                    .put("license", item.license))
            }
        }
        return MARKER + JSONObject()
            .put("query", payload.query)
            .put("summary", payload.summary)
            .put("images", entries(payload.images))
            .put("articles", entries(payload.articles))
            .toString()
    }

    fun decode(reply: String): JarvisVisualPayload? {
        if (!reply.startsWith(MARKER)) return null
        return runCatching {
            val root = JSONObject(reply.removePrefix(MARKER))
            fun read(name: String): List<JarvisVisualEntry> {
                val array = root.optJSONArray(name) ?: JSONArray()
                return (0 until array.length()).mapNotNull { index ->
                    val item = array.optJSONObject(index) ?: return@mapNotNull null
                    val page = item.optString("pageUrl")
                    if (!page.startsWith("https://")) return@mapNotNull null
                    JarvisVisualEntry(
                        title = item.optString("title").take(120),
                        description = item.optString("description").take(500),
                        imageUrl = item.optString("imageUrl").takeIf { it.startsWith("https://") }.orEmpty(),
                        pageUrl = page,
                        source = item.optString("source").take(40),
                        license = item.optString("license").take(80)
                    )
                }
            }
            JarvisVisualPayload(
                query = root.optString("query").take(140),
                summary = root.optString("summary").take(400),
                images = read("images").take(8),
                articles = read("articles").take(6)
            )
        }.getOrNull()
    }

    private fun searchCommons(query: String): List<JarvisVisualEntry> {
        val url = "https://commons.wikimedia.org/w/api.php?action=query&generator=search&gsrsearch=" +
            enc(query) + "&gsrnamespace=6&gsrlimit=8&prop=imageinfo&iiprop=url%7Cextmetadata&iiurlwidth=440&format=json"
        val root = getJson(url)
        val pages = root.optJSONObject("query")?.optJSONObject("pages") ?: return emptyList()
        return pages.keys().asSequence().mapNotNull { key -> pages.optJSONObject(key) }
            .sortedBy { it.optInt("index", Int.MAX_VALUE) }
            .mapNotNull { page ->
                val info = page.optJSONArray("imageinfo")?.optJSONObject(0) ?: return@mapNotNull null
                val thumb = info.optString("thumburl")
                val pageUrl = info.optString("descriptionurl")
                if (!thumb.startsWith("https://") || !pageUrl.startsWith("https://")) return@mapNotNull null
                val meta = info.optJSONObject("extmetadata")
                val description = meta?.optJSONObject("ImageDescription")?.optString("value").orEmpty()
                val license = meta?.optJSONObject("LicenseShortName")?.optString("value").orEmpty()
                JarvisVisualEntry(
                    title = page.optString("title").removePrefix("File:").replace('_', ' ').take(100),
                    description = plainText(description).ifBlank { "Image from Wikimedia Commons." }.take(420),
                    imageUrl = thumb,
                    pageUrl = pageUrl,
                    source = "Wikimedia Commons",
                    license = plainText(license).take(70)
                )
            }.take(8).toList()
    }

    private fun searchWikipedia(query: String): List<JarvisVisualEntry> {
        val url = "https://en.wikipedia.org/w/api.php?action=query&generator=search&gsrsearch=" +
            enc(query) + "&gsrlimit=6&prop=extracts%7Cpageimages%7Cinfo&exintro=1&explaintext=1&piprop=thumbnail&pithumbsize=440&inprop=url&format=json"
        val root = getJson(url)
        val pages = root.optJSONObject("query")?.optJSONObject("pages") ?: return emptyList()
        return pages.keys().asSequence().mapNotNull { key -> pages.optJSONObject(key) }
            .sortedBy { it.optInt("index", Int.MAX_VALUE) }
            .map { page ->
                JarvisVisualEntry(
                    title = page.optString("title").take(120),
                    description = page.optString("extract").ifBlank { "Open the reference page for more information." }.take(480),
                    imageUrl = page.optJSONObject("thumbnail")?.optString("source").orEmpty(),
                    pageUrl = page.optString("fullurl").ifBlank {
                        "https://en.wikipedia.org/wiki/" + enc(page.optString("title").replace(' ', '_'))
                    },
                    source = "Wikipedia"
                )
            }.take(6).toList()
    }

    private fun getJson(address: String): JSONObject {
        val connection = URL(address).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 7000
            connection.readTimeout = 9000
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", "JARVIS-Android/0.18.2 (visual search)")
            val status = connection.responseCode
            if (status !in 200..299) throw IllegalStateException("Search service returned HTTP $status")
            val body = connection.inputStream.bufferedReader().use { reader ->
                val output = StringBuilder()
                val buffer = CharArray(8192)
                while (output.length < 1_000_000) {
                    val count = reader.read(buffer, 0, minOf(buffer.size, 1_000_000 - output.length))
                    if (count < 0) break
                    output.append(buffer, 0, count)
                }
                output.toString()
            }
            return JSONObject(body)
        } finally {
            connection.disconnect()
        }
    }

    private fun plainText(value: String): String =
        Html.fromHtml(value, Html.FROM_HTML_MODE_LEGACY).toString().replace(Regex("""\s+"""), " ").trim()

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")
}
