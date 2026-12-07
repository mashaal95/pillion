package app.pillion.core

/**
 * Dash text. The bottom bar carries the trip summary ("807 km · 8 h 32 min · ETA 8:09am"); the
 * turn arrow, turn distance and [street] go to the dash's left-hand panel.
 */
object NavBanner {
    fun format(remainingDistance: String, remainingMinutes: Int, etaMinutesAfterMidnight: Int): String {
        val eta = clock(etaMinutesAfterMidnight)
        return listOf(clean(remainingDistance), duration(remainingMinutes), if (eta.isEmpty()) "" else "ETA $eta")
            .filter { it.isNotEmpty() }
            .joinToString(" · ")
    }

    /** The narrow left panel only has room for the street; the arrow already shows the manoeuvre. */
    fun street(instruction: String): String {
        val text = clean(instruction)
        return STREET.find(text)?.groupValues?.get(1)?.trim()?.ifEmpty { null } ?: text
    }

    private val STREET = Regex("""\b(?:onto|on to|on|towards?)\s+(.+)$""", RegexOption.IGNORE_CASE)

    private fun clean(s: String) = s.replace(' ', ' ').replace(' ', ' ').replace(Regex("""\s+"""), " ").trim()

    /** "min", not "m", so it can't be read as metres. */
    private fun duration(minutes: Int): String {
        if (minutes <= 0) return ""
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h == 0 -> "$m min"
            m == 0 -> "$h h"
            else -> "$h h $m min"
        }
    }

    private fun clock(minutesAfterMidnight: Int): String {
        if (minutesAfterMidnight !in 0 until 24 * 60) return ""
        val h24 = minutesAfterMidnight / 60
        val h12 = if (h24 % 12 == 0) 12 else h24 % 12
        val minute = (minutesAfterMidnight % 60).toString().padStart(2, '0')
        return "$h12:$minute${if (h24 >= 12) "pm" else "am"}"
    }
}
