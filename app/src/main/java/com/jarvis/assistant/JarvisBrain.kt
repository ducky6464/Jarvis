package com.jarvis.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * JARVIS's local memory, workflow notebook, and bounded arithmetic engine.
 * This is a deterministic on-device assistant subsystem, not a trained LLM.
 */
class JarvisBrain(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = context.getSharedPreferences("jarvis_brain", Context.MODE_PRIVATE)

    data class Result(val handled: Boolean, val reply: String)

    @Synchronized
    fun process(message: String): Result {
        val text = message.trim()
        val lower = text.lowercase(Locale.ROOT)
        if (text.isBlank()) return Result(false, "")

        if (lower.startsWith("remember that ") || lower.startsWith("remember:")) {
            val fact = text.substringAfter(if (lower.startsWith("remember that ")) "remember that " else "remember:", "").trim()
            if (fact.isBlank()) return Result(true, "Tell me what you want me to remember.")
            val facts = readArray("facts")
            facts.put(JSONObject().put("text", fact.take(500)).put("savedAt", System.currentTimeMillis()))
            while (facts.length() > 100) facts.remove(0)
            writeArray("facts", facts)
            return Result(true, "Saved to JARVIS memory: ${fact.take(500)}")
        }

        if (lower in setOf("forget all memories", "delete all memories", "clear all memories")) {
            writeArray("facts", JSONArray())
            return Result(true, "All saved memory entries on this device have been cleared.")
        }

        if (lower in setOf("what do you remember", "show my memories", "list memories")) {
            val facts = readArray("facts")
            if (facts.length() == 0) return Result(true, "I don't have any saved memories yet.")
            val lines = (0 until facts.length()).mapNotNull { i ->
                facts.optJSONObject(i)?.optString("text")?.takeIf { it.isNotBlank() }
            }
            return Result(true, "Here are the memories stored on this device:\n" +
                lines.mapIndexed { i, fact -> "${i + 1}. $fact" }.joinToString("\n"))
        }

        val memoryQuery = when {
            lower.startsWith("what do you remember about ") -> text.substringAfter("about ").trim()
            lower.startsWith("what did i tell you about ") -> text.substringAfter("about ").trim()
            lower.startsWith("find memory ") -> text.substringAfter("find memory ").trim()
            else -> ""
        }
        if (memoryQuery.isNotBlank()) {
            val matches = findMatches(readArray("facts"), memoryQuery, "text")
            return Result(true, if (matches.isEmpty()) "I couldn't find a saved memory matching '$memoryQuery'."
                else "Saved memories matching '$memoryQuery':\n" + matches.mapIndexed { i, value -> "${i + 1}. $value" }.joinToString("\n"))
        }

        if (lower.startsWith("forget memory ") || lower.startsWith("forget that ")) {
            val target = text.substringAfter("memory ", text.substringAfter("that ")).trim()
            if (target.isBlank()) return Result(true, "Tell me which memory to remove.")
            val facts = readArray("facts")
            val kept = JSONArray()
            for (i in 0 until facts.length()) {
                val item = facts.optJSONObject(i) ?: continue
                if (!item.optString("text").contains(target, ignoreCase = true)) kept.put(item)
            }
            writeArray("facts", kept)
            return Result(true, if (kept.length() < facts.length()) "Removed matching memories." else "I couldn't find a matching memory.")
        }

        if (lower.startsWith("teach jarvis a skill ") || lower.startsWith("save this skill ")) {
            val body = text.substringAfter("skill ", "").trim()
            val split = body.split(":", limit = 2)
            if (split.size != 2 || split[0].isBlank() || split[1].isBlank()) {
                return Result(true, "Use: teach JARVIS a skill [name]: open YouTube; search YouTube for news.")
            }
            val name = split[0].trim().take(80)
            val steps = split[1].split(Regex("""\s*;\s*|\s+then\s+""", RegexOption.IGNORE_CASE))
                .map { it.trim() }.filter { it.isNotBlank() }
            if (steps.isEmpty() || steps.size > 5 || steps.any { !isSafeShortcutCommand(it) }) {
                return Result(true, "I can make a skill executable only when it has up to 5 safe steps: open apps, search YouTube or the web, play a search, or check the time/date.")
            }
            val skills = readArray("skills")
            val updated = JSONArray()
            for (i in 0 until skills.length()) {
                val item = skills.optJSONObject(i) ?: continue
                if (!item.optString("name").equals(name, ignoreCase = true)) updated.put(item)
            }
            updated.put(JSONObject().put("name", name).put("steps", steps.joinToString("; "))
                .put("savedAt", System.currentTimeMillis()).put("status", "executable_safe"))
            while (updated.length() > 50) updated.remove(0)
            writeArray("skills", updated)
            return Result(true, "Saved '" + name + "' as a safe executable skill with " + steps.size + " steps. Run it with: run skill " + name)
        }

        if (lower in setOf("show my skills", "list skills", "what skills have you learned")) {
            val skills = readArray("skills")
            if (skills.length() == 0) return Result(true, "No user-taught skills are saved yet.")
            val lines = (0 until skills.length()).mapNotNull { i ->
                skills.optJSONObject(i)?.let { "${i + 1}. ${it.optString("name")} [${it.optString("status")}]" }
            }
            return Result(true, "Saved skills and their execution status:\n" + lines.joinToString("\n"))
        }

        if (lower.startsWith("show skill ") || lower.startsWith("open skill ")) {
            val name = text.substringAfter("skill ").trim()
            val skill = findSkill(name)
            return Result(true, skill?.let {
                "Skill note: ${it.optString("name")}\nStatus: ${it.optString("status")}\nSteps:\n${it.optString("steps")}"
            } ?: "I couldn't find a saved skill named '$name'.")
        }

        if (lower.startsWith("forget skill ") || lower.startsWith("delete skill ")) {
            val name = text.substringAfter("skill ").trim()
            if (name.isBlank()) return Result(true, "Tell me which saved skill to remove.")
            val skills = readArray("skills")
            val kept = JSONArray()
            for (i in 0 until skills.length()) {
                val item = skills.optJSONObject(i) ?: continue
                if (!item.optString("name").equals(name, ignoreCase = true)) kept.put(item)
            }
            writeArray("skills", kept)
            return Result(true, if (kept.length() < skills.length()) "Removed the saved skill note '$name'."
                else "I couldn't find a saved skill named '$name'.")
        }

        val calculationText = when {
            lower.startsWith("calculate ") -> text.substring(10).trim()
            lower.startsWith("what is ") && text.substring(8).trim().removeSuffix("?").matches(Regex("""[0-9+*/().\s^-]+""")) ->
                text.substring(8).trim().removeSuffix("?")
            lower.startsWith("what's ") && text.substring(7).trim().removeSuffix("?").matches(Regex("""[0-9+*/().\s^-]+""")) ->
                text.substring(7).trim().removeSuffix("?")
            else -> ""
        }
        if (calculationText.isNotBlank()) {
            if (calculationText.length > 160) return Result(true, "That expression is too long for the local calculator.")
            val answer = try {
                val value = ArithmeticParser(calculationText).parse()
                if (!value.isFinite()) return Result(true, "That calculation does not produce a finite result.")
                value.toLong().takeIf { value == it.toDouble() }?.toString()
                    ?: String.format(Locale.ROOT, "%.8f", value).trimEnd('0').trimEnd('.')
            } catch (_: Exception) {
                return Result(true, "I couldn't safely parse that calculation. Try a basic expression such as calculate (12 + 8) * 3.")
            }
            return Result(true, "$calculationText = $answer")
        }

        if (lower.startsWith("teach jarvis phrase ")) {
            val body = text.replaceFirst(Regex("""(?i)^teach jarvis phrase\s+"""), "").trim()
            val split = body.split(":", limit = 2)
            if (split.size != 2 || split[0].isBlank() || split[1].isBlank()) {
                return Result(true, "Use: teach JARVIS phrase [trigger]: [safe command].")
            }
            val trigger = split[0].trim().take(80)
            val command = split[1].trim().take(200)
            if (!isSafeShortcutCommand(command)) {
                return Result(true, "I can only learn harmless shortcuts for opening apps, opening Settings or YouTube, searching, or checking the time and date. Sensitive actions cannot be stored as automatic shortcuts.")
            }
            val shortcuts = readArray("shortcuts")
            val updated = JSONArray()
            for (i in 0 until shortcuts.length()) {
                val item = shortcuts.optJSONObject(i) ?: continue
                if (!item.optString("trigger").equals(trigger, ignoreCase = true)) updated.put(item)
            }
            updated.put(JSONObject().put("trigger", trigger).put("command", command).put("savedAt", System.currentTimeMillis()))
            while (updated.length() > 50) updated.remove(0)
            writeArray("shortcuts", updated)
            return Result(true, "Saved shortcut '$trigger'. It only maps to: $command")
        }

        if (lower in setOf("show my shortcuts", "list shortcuts", "what phrases have you learned")) {
            val shortcuts = readArray("shortcuts")
            if (shortcuts.length() == 0) return Result(true, "No custom phrase shortcuts are saved.")
            val lines = (0 until shortcuts.length()).mapNotNull { i ->
                shortcuts.optJSONObject(i)?.let { "${it.optString("trigger")} -> ${it.optString("command")}" }
            }
            return Result(true, "Saved phrase shortcuts:\n" + lines.joinToString("\n"))
        }

        if (lower.startsWith("forget phrase ") || lower.startsWith("delete shortcut ")) {
            val trigger = text.replaceFirst(Regex("""(?i)^(forget phrase|delete shortcut)\s+"""), "").trim()
            if (trigger.isBlank()) return Result(true, "Tell me which phrase shortcut to remove.")
            val shortcuts = readArray("shortcuts")
            val kept = JSONArray()
            for (i in 0 until shortcuts.length()) {
                val item = shortcuts.optJSONObject(i) ?: continue
                if (!item.optString("trigger").equals(trigger, ignoreCase = true)) kept.put(item)
            }
            writeArray("shortcuts", kept)
            return Result(true, if (kept.length() < shortcuts.length()) "Removed shortcut '$trigger'." else "I couldn't find that shortcut.")
        }

        if (lower in setOf(
                "what ai are you using", "which ai are you using", "what model are you using",
                "what model do you use", "what ai model are you", "who powers you",
                "are you using cloudflare ai", "are you using the old ai"
            )) {
            return Result(true, "Sir, my chat and image AI is xKiro using Qwen 3.8 Omni Flash (qwen/qwen3.8-omni-flash:free). Cloudflare Workers only hosts my backend. Voice transcription separately uses Cloudflare Workers AI Whisper, and spoken replies use the phone's local voice engine or Android voice fallback.")
        }

        if (lower in setOf("what are you", "what can you do", "help jarvis")) {
            return Result(true, "I'm JARVIS, an Android assistant with online AI chat through xKiro (Qwen 3.8 Omni Flash). I can also handle supported phone commands, remember facts stored on this device, keep workflow notes, learn safe phrase shortcuts, and calculate basic expressions. I don't have direct access to every app or your private accounts unless an integration is explicitly connected.")
        }

        return Result(false, "")
    }

    fun resolveSkill(message: String): List<String>? {
        val match = Regex("""(?i)^run skill\s+(.+)$""").matchEntire(message.trim()) ?: return null
        val skill = findSkill(match.groupValues[1].trim()) ?: return emptyList()
        if (skill.optString("status") != "executable_safe") return emptyList()
        val steps = skill.optString("steps").split(";").map { it.trim() }.filter { it.isNotBlank() }
        return steps.takeIf { it.size in 1..5 && it.all { step -> isSafeShortcutCommand(step) } } ?: emptyList()
    }

    fun resolveLearnedPhrase(message: String): String? {
        val normalized = message.trim()
        val shortcuts = readArray("shortcuts")
        for (i in shortcuts.length() - 1 downTo 0) {
            val item = shortcuts.optJSONObject(i) ?: continue
            if (item.optString("trigger").equals(normalized, ignoreCase = true)) {
                val command = item.optString("command")
                if (isSafeShortcutCommand(command)) return command
            }
        }
        return null
    }

    private fun isSafeShortcutCommand(command: String): Boolean {
        val value = command.trim()
        val lower = value.lowercase(Locale.ROOT)
        return lower in setOf("open settings", "open youtube", "what time is it", "what is the date", "what's the date") ||
            lower.matches(Regex("""(open|launch) [a-z0-9][a-z0-9 ._-]{0,50}""")) ||
            lower.startsWith("search for ") && value.length <= 160 ||
            lower.startsWith("search youtube for ") && value.length <= 160 ||
            lower.startsWith("play ") && value.length <= 160
    }

    private fun findSkill(name: String): JSONObject? {
        val skills = readArray("skills")
        for (i in skills.length() - 1 downTo 0) {
            val item = skills.optJSONObject(i) ?: continue
            if (item.optString("name").equals(name, ignoreCase = true)) return item
        }
        return null
    }

    private fun findMatches(array: JSONArray, query: String, field: String): List<String> {
        val terms = query.lowercase(Locale.ROOT).split(Regex("""[^\p{L}\p{N}]+"""))
            .filter { it.length >= 2 }.toSet()
        if (terms.isEmpty()) return emptyList()
        val scored = mutableListOf<Pair<Int, String>>()
        for (i in 0 until array.length()) {
            val value = array.optJSONObject(i)?.optString(field).orEmpty()
            if (value.isBlank()) continue
            val haystack = value.lowercase(Locale.ROOT)
            val score = terms.count { haystack.contains(it) }
            if (score > 0) scored.add(score to value)
        }
        return scored.sortedByDescending { it.first }.take(10).map { it.second }
    }

    private fun readArray(key: String): JSONArray {
        val encrypted = JarvisSecureMemory.read(appContext, key)
        if (!encrypted.isNullOrBlank()) {
            return runCatching { JSONArray(encrypted) }.getOrDefault(JSONArray())
        }
        val legacy = prefs.getString(key, null) ?: return JSONArray()
        val parsed = runCatching { JSONArray(legacy) }.getOrDefault(JSONArray())
        if (JarvisSecureMemory.write(appContext, key, parsed.toString())) {
            prefs.edit().remove(key).apply()
        }
        return parsed
    }

    private fun writeArray(key: String, value: JSONArray) {
        if (JarvisSecureMemory.write(appContext, key, value.toString())) {
            prefs.edit().remove(key).apply()
        } else {
            // Keep existing app-private memory if Android Keystore is temporarily unavailable.
            prefs.edit().putString(key, value.toString()).apply()
        }
    }
}

private class ArithmeticParser(private val input: String) {
    private var position = 0

    fun parse(): Double {
        val result = expression()
        skipSpaces()
        require(position == input.length) { "Unexpected input" }
        return result
    }

    private fun expression(): Double {
        var value = term()
        while (true) {
            skipSpaces()
            value = when {
                take('+') -> value + term()
                take('-') -> value - term()
                else -> return value
            }
        }
    }

    private fun term(): Double {
        var value = power()
        while (true) {
            skipSpaces()
            value = when {
                take('*') -> value * power()
                take('/') -> value / power()
                else -> return value
            }
        }
    }

    private fun power(): Double {
        var value = unary()
        skipSpaces()
        if (take('^')) value = Math.pow(value, power())
        return value
    }

    private fun unary(): Double {
        skipSpaces()
        if (take('+')) return unary()
        if (take('-')) return -unary()
        if (take('(')) {
            val value = expression()
            skipSpaces()
            require(take(')')) { "Missing closing parenthesis" }
            return value
        }
        val start = position
        while (position < input.length && (input[position].isDigit() || input[position] == '.')) position++
        require(position > start) { "Expected a number" }
        return input.substring(start, position).toDouble()
    }

    private fun take(char: Char): Boolean {
        if (position < input.length && input[position] == char) {
            position++
            return true
        }
        return false
    }

    private fun skipSpaces() {
        while (position < input.length && input[position].isWhitespace()) position++
    }
}
