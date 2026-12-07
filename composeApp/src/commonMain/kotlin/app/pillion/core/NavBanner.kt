package app.pillion.core

/**
 * Text for the dash's bottom (road name) bar, e.g. "30 m Turn left onto High St / 10 min 9:45pm".
 * The turn distance comes first and only the instruction is shortened, so neither the distance nor
 * the destination time is lost on long road names.
 */
object NavBanner {
    const val MAX_CHARS = 58

    fun format(turnDistance: String, instruction: String, remainingMinutes: Int, etaMinutesAfterMidnight: Int): String {
        val head = clean(turnDistance)
        val body = clean(instruction)
        val tail = listOf(duration(remainingMinutes), clock(etaMinutesAfterMidnight))
            .filter { it.isNotEmpty() }
            .joinToString(" ")
        val suffix = if (tail.isEmpty()) "" else " / $tail"
        val prefix = if (head.isEmpty() || body.isEmpty()) head else "$head "
        val room = (MAX_CHARS - prefix.length - suffix.length).coerceAtLeast(0)
        val shortened = if (body.length <= room) body else body.take((room - 1).coerceAtLeast(0)).trimEnd() + "…"
        return if (head.isEmpty() && body.isEmpty()) tail else prefix + shortened + suffix
    }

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
