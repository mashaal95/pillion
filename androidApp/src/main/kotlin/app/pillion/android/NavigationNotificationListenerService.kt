package app.pillion.android

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import app.pillion.core.NavBanner
import app.pillion.core.NavigationSnapshot
import app.pillion.core.NavigationState
import app.pillion.core.TurnApproach
import java.util.Calendar

class NavigationNotificationListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        connected = true
        Log.i(TAG, "nav listener: connected")
        runCatching { activeNotifications }.getOrNull()?.filter { it.packageName == MAPS_PACKAGE }?.forEach(::describe)
        refreshFromActiveNotifications()
    }

    override fun onListenerDisconnected() {
        connected = false
        Log.i(TAG, "nav listener: disconnected")
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName != MAPS_PACKAGE) return
        describe(sbn)
        if (isNavigationNotification(sbn.notification)) {
            applyNavigationNotification(sbn.notification)
        } else {
            // Another Maps notification (e.g. summary/traffic/sync) arrived; re-check active ones
            // rather than clearing an ongoing navigation session.
            refreshFromActiveNotifications()
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.packageName != MAPS_PACKAGE) return
        refreshFromActiveNotifications()
    }

    private fun refreshFromActiveNotifications() {
        val active = runCatching { activeNotifications }.getOrNull() ?: return
        val mapsNav = active
            .filter { it.packageName == MAPS_PACKAGE && isNavigationNotification(it.notification) }
            .sortedBy { (it.notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0 }
            .firstOrNull()

        if (mapsNav != null) {
            applyNavigationNotification(mapsNav.notification)
        } else if (NavigationState.active.value) {
            Log.i(TAG, "nav listener: no active Maps navigation notification; clearing")
            NavigationState.clear()
        }
    }

    /** Diagnostic: what Maps actually posted, including notifications we reject. */
    @Suppress("DEPRECATION")
    private fun describe(sbn: StatusBarNotification) {
        val n = sbn.notification
        val e = n.extras
        val line = "id=${sbn.id} flags=0x${n.flags.toString(16)} category=${n.category} " +
            "customView=${n.contentView != null || n.bigContentView != null} " +
            "title='${e.getCharSequence(Notification.EXTRA_TITLE)}' text='${e.getCharSequence(Notification.EXTRA_TEXT)}' " +
            "sub='${e.getCharSequence(Notification.EXTRA_SUB_TEXT)}' big='${e.getCharSequence(Notification.EXTRA_BIG_TEXT)}' " +
            "info='${e.getCharSequence(Notification.EXTRA_INFO_TEXT)}' summary='${e.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)}' " +
            "accepted=${isNavigationNotification(n)}"
        if (line != lastDescription) {
            lastDescription = line
            Log.i(TAG, "nav listener: maps $line")
        }
    }

    private var lastDescription = ""
    private val approach = TurnApproach()

    private fun isNavigationNotification(notification: Notification): Boolean {
        val isNavOrOngoing = notification.category == Notification.CATEGORY_NAVIGATION ||
            (notification.flags and Notification.FLAG_ONGOING_EVENT) != 0 ||
            (notification.flags and Notification.FLAG_FOREGROUND_SERVICE) != 0
        if (!isNavOrOngoing) return false
        val extras = notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        return title.isNotEmpty() || text.isNotEmpty()
    }

    private fun applyNavigationNotification(notification: Notification) {
        val extras = notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        // The trip summary ("12 min · 5.4 km · 8:22 am") is not in the same field on every Maps version.
        val subText = TRIP_FIELDS
            .mapNotNull { extras.getCharSequence(it)?.toString()?.trim() }
            .filter { it.isNotEmpty() && it != title && it != text }
            .distinct()
            .joinToString(" · ")

        val combinedTurn = if (title.equals(text, ignoreCase = true)) title else "$title $text".trim()
        // Placeholders with no turn in them; showing them blanked the panel to "0 m Rerouting...".
        if (TRANSIENT_REGEX.containsMatchIn(combinedTurn)) return
        val distMatch = DISTANCE_REGEX.find(title) ?: DISTANCE_REGEX.find(text)
        val nextDist = distMatch?.groupValues?.get(1)?.replace(",", ".")?.toFloatOrNull() ?: 0f
        val nextUnit = distMatch?.groupValues?.get(2)?.lowercase() ?: "m"

        val roadCandidate = when {
            DISTANCE_REGEX.matches(title) && text.isNotEmpty() -> text
            distMatch != null -> combinedTurn.replaceFirst(distMatch.value, "").trim(' ', '-', '·', '•', ',')
            else -> title.ifEmpty { text }
        }.ifEmpty { "Navigating" }

        val remDistMatch = DISTANCE_REGEX.find(subText)
        val remDist = remDistMatch?.groupValues?.get(1)?.replace(",", ".")?.toFloatOrNull() ?: nextDist
        val remUnit = remDistMatch?.groupValues?.get(2)?.lowercase() ?: nextUnit

        val remMinMatch = MINUTES_REGEX.find(subText)
        val remHrMatch = HOURS_REGEX.find(subText)
        val remHours = remHrMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val remMinsOnly = remMinMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val etaMinutes = parseEtaMinutesAfterMidnight(subText, remHours * 60 + remMinsOnly)
        // Maps may give only the arrival time; the time left then follows from it.
        val remMinutes = (remHours * 60 + remMinsOnly).takeIf { it > 0 || !TIME_REGEX.containsMatchIn(subText) }
            ?: minutesUntil(etaMinutes)
        val icon = inferTurnIcon("$title $text")
        // parseEtaMinutesAfterMidnight falls back to "now"; don't show that as an arrival time.
        val hasEta = remMinutes > 0 || TIME_REGEX.containsMatchIn(subText)
        val banner = NavBanner.format(
            remainingDistance = remDistMatch?.value.orEmpty(),
            remainingMinutes = remMinutes,
            etaMinutesAfterMidnight = if (hasEta) etaMinutes else -1,
        )

        val street = NavBanner.street(roadCandidate)
        val approach = approach.observe("$icon|$street", distMatch?.let { toMeters(nextDist, nextUnit) }, System.currentTimeMillis())
        val snapshot = NavigationSnapshot(
            active = true,
            turnIcon = icon,
            nextTurnDistance = approach?.meters ?: nextDist,
            nextTurnUnit = if (approach != null) "m" else nextUnit,
            countdownFromMs = approach?.atMs ?: 0L,
            approachMetersPerSecond = approach?.metersPerSecond ?: 0f,
            nextRoadName = street,
            remainingDistance = remDist,
            remainingUnit = remUnit,
            remainingTimeMinutes = remMinutes,
            etaMinutesAfterMidnight = etaMinutes,
            bannerText = banner,
        )
        if (snapshot != NavigationState.snapshot.value) {
            Log.i(TAG, "nav listener: active banner='$banner' road='$roadCandidate' dist=$nextDist$nextUnit icon=$icon etaMin=$etaMinutes")
            NavigationState.update(snapshot)
        }
    }

    companion object {
        /** True while Android has this listener bound; access can be granted and this still be false. */
        @Volatile var connected = false
            private set

        private const val TAG = "Pillion"
        private const val MAPS_PACKAGE = "com.google.android.apps.maps"
        private val DISTANCE_REGEX = Regex("""(\d+(?:[.,]\d+)?)\s*(km|m|mi|ft|yd)\b""", RegexOption.IGNORE_CASE)
        private val HOURS_REGEX = Regex("""(\d+)\s*(?:hr|h)\b""", RegexOption.IGNORE_CASE)
        private val MINUTES_REGEX = Regex("""(\d+)\s*min\b""", RegexOption.IGNORE_CASE)
        private val TIME_REGEX = Regex("""(\d{1,2}):(\d{2})\s*(am|pm)?""", RegexOption.IGNORE_CASE)

        private val TRANSIENT_REGEX = Regex("""^(Rerouting|Starting navigation)""", RegexOption.IGNORE_CASE)

        private fun toMeters(value: Float, unit: String): Float = when (unit.lowercase()) {
            "km" -> value * 1000f
            "mi" -> value * 1609.344f
            "ft" -> value * 0.3048f
            "yd" -> value * 0.9144f
            else -> value
        }

        @Suppress("DEPRECATION")
        private val TRIP_FIELDS = listOf(
            Notification.EXTRA_SUB_TEXT,
            Notification.EXTRA_BIG_TEXT,
            Notification.EXTRA_INFO_TEXT,
            Notification.EXTRA_SUMMARY_TEXT,
        )

        private fun minutesUntil(etaMinutesAfterMidnight: Int): Int {
            if (etaMinutesAfterMidnight !in 0 until 24 * 60) return 0
            val cal = Calendar.getInstance()
            val now = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
            return (etaMinutesAfterMidnight - now + 24 * 60) % (24 * 60)
        }

        private fun parseEtaMinutesAfterMidnight(subText: String, remainingMinutes: Int): Int {
            val m = TIME_REGEX.find(subText)
            if (m != null) {
                var hour = m.groupValues[1].toIntOrNull() ?: return -1
                val minute = m.groupValues[2].toIntOrNull() ?: return -1
                val ampm = m.groupValues[3].lowercase()
                if (ampm == "pm" && hour < 12) hour += 12
                else if (ampm == "am" && hour == 12) hour = 0
                if (hour in 0..23 && minute in 0..59) return hour * 60 + minute
            }
            val cal = Calendar.getInstance()
            cal.add(Calendar.MINUTE, remainingMinutes.coerceAtLeast(0))
            return cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        }

        private fun inferTurnIcon(instruction: String): Byte {
            val s = instruction.lowercase()
            return when {
                "u-turn" in s || "u turn" in s ->
                    if ("right" in s) NavigationSnapshot.TURN_ICON_UTURN_RIGHT else NavigationSnapshot.TURN_ICON_UTURN_LEFT
                "roundabout" in s || "traffic circle" in s -> NavigationSnapshot.TURN_ICON_ROUNDABOUT
                "sharp left" in s -> NavigationSnapshot.TURN_ICON_SHARP_LEFT
                "sharp right" in s -> NavigationSnapshot.TURN_ICON_SHARP_RIGHT
                "keep left" in s || "slight left" in s || "bear left" in s -> NavigationSnapshot.TURN_ICON_KEEP_LEFT
                "keep right" in s || "slight right" in s || "bear right" in s -> NavigationSnapshot.TURN_ICON_KEEP_RIGHT
                "exit left" in s -> NavigationSnapshot.TURN_ICON_EXIT_LEFT
                "exit right" in s || "exit" in s -> NavigationSnapshot.TURN_ICON_EXIT_RIGHT
                "left" in s -> NavigationSnapshot.TURN_ICON_LEFT
                "right" in s -> NavigationSnapshot.TURN_ICON_RIGHT
                "arrive" in s || "destination" in s -> NavigationSnapshot.TURN_ICON_ARRIVING
                else -> NavigationSnapshot.TURN_ICON_CONTINUE
            }
        }
    }
}
