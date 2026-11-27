package com.akai.app.engine

/**
 * Turns spoken numbers into digits, e.g.
 * "zero three double zero seven" -> "03007",
 * "triple five" -> "555", "plus nine two" -> "+92".
 * Only English number words are mapped; digit characters pass through.
 */
object NumberParser {

    private val WORD_DIGITS = mapOf(
        "zero" to "0", "oh" to "0", "o" to "0",
        "one" to "1", "two" to "2", "three" to "3", "four" to "4",
        "five" to "5", "six" to "6", "seven" to "7", "eight" to "8",
        "nine" to "9"
    )

    /** Parses a spoken phone number out of [text]. Returns null if no usable digits. */
    fun parseSpokenNumber(text: String): String? {
        val tokens = text.lowercase()
            .replace("+", " plus ")
            .split(Regex("[\\s\\-()]+"))
            .filter { it.isNotBlank() }
        val out = StringBuilder()
        var i = 0
        var sawDigit = false
        while (i < tokens.size) {
            val token = tokens[i]
            when {
                token == "plus" -> {
                    if (out.isEmpty()) out.append("+")
                    i++
                }
                token == "double" && i + 1 < tokens.size -> {
                    val d = WORD_DIGITS[tokens[i + 1]] ?: tokens[i + 1].takeIf { it.all(Char::isDigit) }
                    if (d != null && d.length == 1) {
                        out.append(d).append(d)
                        sawDigit = true
                    }
                    i += 2
                }
                token == "triple" && i + 1 < tokens.size -> {
                    val d = WORD_DIGITS[tokens[i + 1]] ?: tokens[i + 1].takeIf { it.all(Char::isDigit) }
                    if (d != null && d.length == 1) {
                        out.append(d).append(d).append(d)
                        sawDigit = true
                    }
                    i += 2
                }
                WORD_DIGITS.containsKey(token) -> {
                    out.append(WORD_DIGITS[token])
                    sawDigit = true
                    i++
                }
                token.all(Char::isDigit) -> {
                    out.append(token)
                    sawDigit = true
                    i++
                }
                else -> i++
            }
        }
        val digits = out.toString().filter(Char::isDigit)
        if (!sawDigit || digits.length < 7) return null
        return out.toString()
    }

    /** Parses "7 am", "7:30 pm", "19:30", "7 in the morning" -> (hour 0-23, minute). */
    fun parseTime(text: String): Pair<Int, Int>? {
        val lower = text.lowercase()
        val match = Regex("(\\d{1,2})(?::(\\d{2}))?\\s*(am|pm)?").find(lower) ?: return null
        var hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: 0
        val ampm = match.groupValues[3]
        if (minute !in 0..59) return null
        when {
            ampm == "pm" && hour < 12 -> hour += 12
            ampm == "am" && hour == 12 -> hour = 0
            ampm.isEmpty() && lower.contains("evening") && hour < 12 -> hour += 12
            ampm.isEmpty() && lower.contains("afternoon") && hour < 12 -> hour += 12
            ampm.isEmpty() && hour > 23 -> return null
        }
        if (hour !in 0..23) return null
        return hour to minute
    }

    /** Parses "10 minutes", "1 hour", "2 hours 30 minutes" -> total minutes. */
    fun parseDurationMinutes(text: String): Int? {
        val lower = text.lowercase()
        val hours = Regex("(\\d+)\\s*hours?").find(lower)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val minutes = Regex("(\\d+)\\s*minutes?").find(lower)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val seconds = Regex("(\\d+)\\s*seconds?").find(lower)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val total = hours * 60 + minutes + seconds / 60
        return if (total > 0) total else null
    }

    /** "7 am" -> "7:00 AM", (19, 30) -> "7:30 PM" for speaking back. */
    fun formatTime(hour: Int, minute: Int): String {
        val ampm = if (hour < 12) "AM" else "PM"
        val h12 = when {
            hour == 0 -> 12
            hour > 12 -> hour - 12
            else -> hour
        }
        return "%d:%02d %s".format(h12, minute, ampm)
    }
}
