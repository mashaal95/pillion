package app.pillion.core

/**
 * Google Maps stops giving a distance for roughly the last 50 m before a turn ("60 m · Turn right
 * onto X" becomes "Turn right onto X"). This remembers how fast the distance was falling so the
 * dash can keep counting down instead of jumping to 0 m.
 */
class TurnApproach {
    data class Countdown(val meters: Float, val atMs: Long, val metersPerSecond: Float)

    private var key: String? = null
    private var lastMeters = 0f
    private var lastAtMs = 0L
    private var speed = 0f
    private var countdown: Countdown? = null

    /** [meters] is null when Maps gave no distance. Returns the countdown to use, or null. */
    fun observe(key: String, meters: Float?, nowMs: Long): Countdown? {
        if (key != this.key) {
            this.key = key
            lastMeters = 0f
            lastAtMs = 0L
            speed = 0f
            countdown = null
        }
        if (meters == null) {
            if (lastAtMs == 0L) return null
            return countdown ?: Countdown(lastMeters, lastAtMs, if (speed > 0f) speed else DEFAULT_SPEED)
                .also { countdown = it }
        }
        if (lastAtMs != 0L && meters < lastMeters && nowMs > lastAtMs) {
            val sample = ((lastMeters - meters) * 1000f / (nowMs - lastAtMs)).coerceIn(MIN_SPEED, MAX_SPEED)
            speed = if (speed == 0f) sample else (speed + sample) / 2f
        }
        lastMeters = meters
        lastAtMs = nowMs
        countdown = null
        return null
    }

    private companion object {
        const val DEFAULT_SPEED = 8f // ~30 km/h, typical when slowing for a turn
        const val MIN_SPEED = 1f
        const val MAX_SPEED = 40f
    }
}
