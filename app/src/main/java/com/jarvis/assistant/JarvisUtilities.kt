package com.jarvis.assistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.pow

/**
 * Small, deterministic utilities that work on-device without another AI request.
 * Task entries stay in this app's private SharedPreferences.
 */
internal class JarvisUtilities(context: Context) {
    private val prefs = context.getSharedPreferences("jarvis_personal_tasks", Context.MODE_PRIVATE)

    @Synchronized
    fun process(request: String): String? {
        val text = request.trim()
        val lower = text.lowercase(Locale.ROOT)

        if (lower.startsWith("add task:") || lower.startsWith("add a task:")) {
            val title = text.substringAfter(':').trim().take(180)
            if (title.isBlank()) return "Tell me the task after 'add task:'."
            val tasks = readTasks()
            if (tasks.length() >= 50) return "Your task list is full. Complete or remove a task first."
            tasks.put(JSONObject().put("title", title).put("done", false))
            saveTasks(tasks)
            return "Added to your JARVIS task list: $title"
        }
        if (lower in setOf("show tasks", "list tasks", "my tasks", "what are my tasks", "show my tasks")) {
            val tasks = readTasks()
            if (tasks.length() == 0) return "Your JARVIS task list is empty."
            return "YOUR TASKS\n" + (0 until tasks.length()).joinToString("\n") { index ->
                val item = tasks.optJSONObject(index) ?: JSONObject()
                "${index + 1}. [${if (item.optBoolean("done")) "x" else " "}] ${item.optString("title")}"
            }
        }
        val complete = Regex("""^(?:complete|finish|done with) task (\d+)$""", RegexOption.IGNORE_CASE).matchEntire(text)
        if (complete != null) return updateTask(complete.groupValues[1].toInt(), true)
        val remove = Regex("""^(?:remove|delete) task (\d+)$""", RegexOption.IGNORE_CASE).matchEntire(text)
        if (remove != null) {
            val tasks = readTasks()
            val index = remove.groupValues[1].toInt() - 1
            if (index !in 0 until tasks.length()) return "I couldn't find that task number."
            val title = tasks.optJSONObject(index)?.optString("title").orEmpty()
            tasks.remove(index)
            saveTasks(tasks)
            return "Removed task: $title"
        }
        if (lower in setOf("clear all tasks", "clear my task list")) {
            saveTasks(JSONArray())
            return "Cleared your JARVIS task list."
        }

        val conversion = parseConversion(text)
        if (conversion != null) return conversion

        val expression = extractExpression(text) ?: return null
        return runCatching {
            val value = ArithmeticParser(expression).parse()
            if (!value.isFinite()) "That calculation does not produce a finite result."
            else "Result: ${format(value)}"
        }.getOrElse { "I couldn't calculate that. Use numbers, +, -, *, /, parentheses, and ^." }
    }

    private fun updateTask(number: Int, done: Boolean): String {
        val tasks = readTasks()
        val index = number - 1
        if (index !in 0 until tasks.length()) return "I couldn't find that task number."
        val item = tasks.optJSONObject(index) ?: return "That task could not be read."
        item.put("done", done)
        saveTasks(tasks)
        return (if (done) "Completed: " else "Marked as not complete: ") + item.optString("title")
    }

    private fun readTasks(): JSONArray =
        runCatching { JSONArray(prefs.getString("tasks", "[]") ?: "[]") }.getOrElse { JSONArray() }

    private fun saveTasks(tasks: JSONArray) {
        prefs.edit().putString("tasks", tasks.toString()).apply()
    }

    private fun extractExpression(text: String): String? {
        val clean = text.trim().trimEnd('?', '.', '!')
        val percentOf = Regex("""^(?:what is |calculate )?(-?\d+(?:\.\d+)?)\s*%\s+of\s+(-?\d+(?:\.\d+)?)$""", RegexOption.IGNORE_CASE).matchEntire(clean)
        if (percentOf != null) {
            val a = percentOf.groupValues[1].toDouble()
            val b = percentOf.groupValues[2].toDouble()
            return "(${a}/100)*${b}"
        }
        val prefix = Regex("""^(?:calculate|solve|what is|what's)\s+(.+)$""", RegexOption.IGNORE_CASE).matchEntire(clean)
        val candidate = prefix?.groupValues?.get(1) ?: clean
        if (!candidate.matches(Regex("""[0-9+*/().^%\s-]{1,100}"""))) return null
        if (!candidate.any { it.isDigit() } || !candidate.any { it in "+-*/^%" }) return null
        return candidate
    }

    private fun parseConversion(text: String): String? {
        val match = Regex(
            """^(?:convert\s+|how many\s+|what is\s+)?(-?\d+(?:\.\d+)?)\s*(km|kilometers?|mi|miles?|m|meters?|cm|centimeters?|ft|feet|in|inches?|kg|kilograms?|lb|pounds?|g|grams?|c|°c|celsius|f|°f|fahrenheit|l|liters?|gal|gallons?)\s+(?:to|in)\s+(km|kilometers?|mi|miles?|m|meters?|cm|centimeters?|ft|feet|in|inches?|kg|kilograms?|lb|pounds?|g|grams?|c|°c|celsius|f|°f|fahrenheit|l|liters?|gal|gallons?)$""",
            RegexOption.IGNORE_CASE
        ).matchEntire(text.trim().trimEnd('?', '.', '!')) ?: return null
        val amount = match.groupValues[1].toDoubleOrNull() ?: return "That amount was not a valid number."
        val from = match.groupValues[2].lowercase(Locale.ROOT)
        val to = match.groupValues[3].lowercase(Locale.ROOT)
        fun unit(value: String): Pair<String, Double>? = when (value) {
            "km", "kilometer", "kilometers" -> "length" to 1000.0
            "mi", "mile", "miles" -> "length" to 1609.344
            "m", "meter", "meters" -> "length" to 1.0
            "cm", "centimeter", "centimeters" -> "length" to 0.01
            "ft", "feet" -> "length" to 0.3048
            "in", "inch", "inches" -> "length" to 0.0254
            "kg", "kilogram", "kilograms" -> "mass" to 1.0
            "lb", "pound", "pounds" -> "mass" to 0.45359237
            "g", "gram", "grams" -> "mass" to 0.001
            "l", "liter", "liters" -> "volume" to 1.0
            "gal", "gallon", "gallons" -> "volume" to 3.785411784
            "c", "°c", "celsius" -> "temperature" to 1.0
            "f", "°f", "fahrenheit" -> "temperature" to 2.0
            else -> null
        }
        val a = unit(from) ?: return null
        val b = unit(to) ?: return null
        if (a.first != b.first) return "Those units measure different things, so they cannot be converted directly."
        val result = when (a.first) {
            "temperature" -> {
                val celsius = if (from in setOf("f", "°f", "fahrenheit")) (amount - 32.0) * 5.0 / 9.0 else amount
                if (to in setOf("f", "°f", "fahrenheit")) celsius * 9.0 / 5.0 + 32.0 else celsius
            }
            else -> amount * a.second / b.second
        }
        return "$amount ${match.groupValues[2]} = ${format(result)} ${match.groupValues[3]}"
    }

    private fun format(value: Double): String =
        if (value % 1.0 == 0.0 && kotlin.math.abs(value) < 1.0e12) value.toLong().toString()
        else String.format(Locale.US, "%.6f", value).trimEnd('0').trimEnd('.')

    private class ArithmeticParser(private val source: String) {
        private var index = 0
        fun parse(): Double {
            val value = expression()
            skipSpaces()
            require(index == source.length) { "Unexpected input" }
            require(value.isFinite() && kotlin.math.abs(value) <= 1.0e100) { "Result is out of range" }
            return value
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
                    take('/') -> {
                        val divisor = power()
                        require(divisor != 0.0) { "Division by zero" }
                        value / divisor
                    }
                    take('%') -> {
                        val divisor = power()
                        require(divisor != 0.0) { "Division by zero" }
                        value % divisor
                    }
                    else -> return value
                }
            }
        }
        private fun power(): Double {
            var value = unary()
            skipSpaces()
            if (take('^')) value = value.pow(power())
            return value
        }
        private fun unary(): Double {
            skipSpaces()
            return when {
                take('+') -> unary()
                take('-') -> -unary()
                else -> atom()
            }
        }
        private fun atom(): Double {
            skipSpaces()
            if (take('(')) {
                val value = expression()
                skipSpaces()
                require(take(')')) { "Missing closing parenthesis" }
                return value
            }
            val start = index
            while (index < source.length && (source[index].isDigit() || source[index] == '.')) index++
            require(index > start) { "Expected a number" }
            return source.substring(start, index).toDouble().also { require(it.isFinite()) }
        }
        private fun take(char: Char): Boolean {
            if (index < source.length && source[index] == char) { index++; return true }
            return false
        }
        private fun skipSpaces() { while (index < source.length && source[index].isWhitespace()) index++ }
    }
}
