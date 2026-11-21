package com.jarvis.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * JARVIS's on-device memory and user-taught skill notebook.
 * This is persistent storage and workflow recall, not a trained language model.
 */
class JarvisBrain(context: Context) {
    private val prefs = context.getSharedPreferences("jarvis_brain", Context.MODE_PRIVATE)

    data class Result(val handled: Boolean, val reply: String)

    @Synchronized
    fun process(message: String): Result {
        val text = message.trim()
        val lower = text.lowercase(Locale.ROOT)

        if (lower.startsWith("remember that ") || lower.startsWith("remember:")) {
            val fact = text.substringAfter(if (lower.startsWith("remember that ")) "remember that " else "remember:", "").trim()
            if (fact.isBlank()) return Result(true, "Tell me what you want me to remember.")
            val facts = readArray("facts")
            facts.put(JSONObject().put("text", fact.take(500)).put("savedAt", System.currentTimeMillis()))
            while (facts.length() > 100) facts.remove(0)
            prefs.edit().putString("facts", facts.toString()).apply()
            return Result(true, "Saved to JARVIS memory: $fact")
        }

        if (lower == "what do you remember" || lower == "show my memories" || lower == "list memories") {
            val facts = readArray("facts")
            if (facts.length() == 0) return Result(true, "I don't have any saved memories yet.")
            val lines = (0 until facts.length()).mapNotNull { i -> facts.optJSONObject(i)?.optString("text")?.takeIf { it.isNotBlank() } }
            return Result(true, "Here are the memories stored on this device:\n" + lines.mapIndexed { i, s -> "${i + 1}. $s" }.joinToString("\n"))
        }

        if (lower.startsWith("forget memory ") || lower.startsWith("forget that ")) {
            val target = text.substringAfter("memory ", text.substringAfter("that ")).trim()
            val facts = readArray("facts")
            val kept = JSONArray()
            for (i in 0 until facts.length()) {
                val item = facts.optJSONObject(i) ?: continue
                if (!item.optString("text").contains(target, ignoreCase = true)) kept.put(item)
            }
            prefs.edit().putString("facts", kept.toString()).apply()
            return Result(true, if (kept.length() < facts.length()) "Removed matching memories." else "I couldn't find a matching memory.")
        }

        if (lower.startsWith("teach jarvis a skill ") || lower.startsWith("save this skill ")) {
            val body = text.substringAfter("skill ", "").trim()
            val split = body.split(":", limit = 2)
            if (split.size != 2 || split[0].isBlank() || split[1].isBlank()) {
                return Result(true, "Use: teach JARVIS a skill [name]: [steps]. I'll save the instructions for review, not execute them automatically.")
            }
            val skills = readArray("skills")
            skills.put(JSONObject().put("name", split[0].take(80)).put("steps", split[1].take(2000)).put("savedAt", System.currentTimeMillis()).put("status", "user_taught_unverified"))
            while (skills.length() > 50) skills.remove(0)
            prefs.edit().putString("skills", skills.toString()).apply()
            return Result(true, "Saved skill '${split[0].take(80)}' as an unverified workflow. I haven't tested or learned to execute it yet.")
        }

        if (lower == "show my skills" || lower == "list skills" || lower == "what skills have you learned") {
            val skills = readArray("skills")
            if (skills.length() == 0) return Result(true, "No user-taught skills are saved yet.")
            val lines = (0 until skills.length()).mapNotNull { i -> skills.optJSONObject(i)?.let { "${i + 1}. ${it.optString("name")} [${it.optString("status")}]" } }
            return Result(true, "Saved skill notes:\n" + lines.joinToString("\n"))
        }

        if (lower == "what are you" || lower == "what can you do") {
            return Result(true, "I'm JARVIS. I have an on-device memory and skill notebook, plus Android command handling. My local reasoning is limited; I am not currently a ChatGPT-level trained language model. Online AI requires a configured provider.")
        }

        return Result(false, "")
    }

    private fun readArray(key: String): JSONArray = try {
        JSONArray(prefs.getString(key, "[]") ?: "[]")
    } catch (_: Exception) {
        JSONArray()
    }
}
