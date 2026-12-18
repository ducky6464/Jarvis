package com.jarvis.assistant

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Small, local automation store. Routines only accept a conservative set of
 * non-sensitive commands and never send messages or change account settings.
 */
class JarvisAutomation(context: Context) {
    private val prefs = context.getSharedPreferences("jarvis_automation", Context.MODE_PRIVATE)
    private val appContext = context.applicationContext

    data class Result(val handled: Boolean, val reply: String, val steps: List<String> = emptyList())

    @Synchronized
    fun process(message: String): Result {
        val text = message.trim()
        val lower = text.lowercase(Locale.ROOT)
        val createPrefix = "create routine "
        if (lower.startsWith(createPrefix)) {
            val body = text.substring(createPrefix.length)
            val split = body.split(":", limit = 2)
            if (split.size != 2 || split[0].isBlank()) {
                return Result(true, "Use: create routine [name]: open YouTube; search YouTube for music.")
            }
            val name = split[0].trim().take(60)
            val steps = split[1].split(Regex("""\s*;\s*|\s+then\s+""", RegexOption.IGNORE_CASE))
                .map { it.trim() }.filter { it.isNotBlank() }
            if (steps.isEmpty() || steps.size > 5 || steps.any { !isAllowedStep(it) }) {
                return Result(true, "I can save up to 5 safe steps per routine. Supported steps: open an app, open Settings, search YouTube, search the web, or check the time/date.")
            }
            val all = readRoutines()
            val updated = JSONArray()
            for (i in 0 until all.length()) {
                val item = all.optJSONObject(i) ?: continue
                if (!item.optString("name").equals(name, true)) updated.put(item)
            }
            updated.put(JSONObject().put("name", name).put("steps", JSONArray(steps)))
            while (updated.length() > 30) updated.remove(0)
            prefs.edit().putString("routines", updated.toString()).apply()
            return Result(true, "Saved routine '$name' with ${steps.size} steps.")
        }
        if (lower in setOf("list routines", "show my routines", "what routines do you have")) {
            val routines = readRoutines()
            if (routines.length() == 0) return Result(true, "You haven't saved any routines yet.")
            val names = (0 until routines.length()).mapNotNull { routines.optJSONObject(it)?.optString("name")?.takeIf { it.isNotBlank() } }
            return Result(true, "Saved routines:\n" + names.joinToString("\n"))
        }
        if (lower.startsWith("delete routine ") || lower.startsWith("forget routine ")) {
            val name = text.substringAfter("routine ").trim()
            val old = readRoutines()
            val updated = JSONArray()
            for (i in 0 until old.length()) {
                val item = old.optJSONObject(i) ?: continue
                if (!item.optString("name").equals(name, true)) updated.put(item)
            }
            prefs.edit().putString("routines", updated.toString()).apply()
            return Result(true, if (updated.length() < old.length()) "Deleted routine '$name'." else "I couldn't find that routine.")
        }
        if (lower.startsWith("run routine ") || lower.startsWith("start routine ")) {
            val name = text.substringAfter("routine ").trim()
            val routine = findRoutine(name) ?: return Result(true, "I couldn't find a routine named '$name'.")
            val steps = routine.optJSONArray("steps") ?: JSONArray()
            val commands = (0 until steps.length()).map { steps.optString(it) }
            return Result(true, "Running routine '$name'.", commands)
        }
        val stepBody = text.replace(
            Regex("""^(?:do this|run these steps)\s*:\s*""", RegexOption.IGNORE_CASE),
            ""
        ).trim()
        val chain = stepBody.split(
            Regex("""\s*(?:;|\band then\b|\bafter that\b|\bthen\b|\bnext\b)\s*""", RegexOption.IGNORE_CASE)
        ).map { it.trim() }.filter { it.isNotBlank() }
        if (chain.size in 2..5 && chain.all(::isAllowedStep)) {
            return Result(true, "Command Orchestrator: running ${chain.size} approved steps in order.", chain)
        }
        return Result(false, "")
    }

    fun readClipboardOnRequest(): String {
        val manager = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        if (!manager.hasPrimaryClip()) return "Your clipboard is empty."
        val clip: ClipData = manager.primaryClip ?: return "Your clipboard is empty."
        val value = clip.getItemAt(0).coerceToText(appContext)?.toString().orEmpty()
        if (value.isBlank()) return "Your clipboard doesn't contain readable text."
        return "Clipboard text:\n" + value.take(3000)
    }

    private fun isAllowedStep(command: String): Boolean {
        val value = command.trim()
        val lower = value.lowercase(Locale.ROOT)
        return lower in setOf("open settings", "open youtube", "open a random app", "what time is it", "what is the date", "what's the date", "check the time", "check the date") ||
            lower.matches(Regex("""(?:open|launch|start) [a-z0-9][a-z0-9 ._-]{0,45}""")) ||
            lower.startsWith("search for ") && value.length <= 150 ||
            lower.startsWith("search youtube for ") && value.length <= 150 ||
            lower.startsWith("play ") && value.length <= 150
    }

    private fun readRoutines(): JSONArray = try { JSONArray(prefs.getString("routines", "[]") ?: "[]") } catch (_: Exception) { JSONArray() }

    private fun findRoutine(name: String): JSONObject? {
        val routines = readRoutines()
        for (i in routines.length() - 1 downTo 0) {
            val item = routines.optJSONObject(i) ?: continue
            if (item.optString("name").equals(name, true)) return item
        }
        return null
    }
}
