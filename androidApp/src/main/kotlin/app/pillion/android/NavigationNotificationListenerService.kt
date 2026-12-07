package app.pillion.android

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import app.pillion.core.NavigationSnapshot
import app.pillion.core.NavigationState
import java.util.Calendar

class NavigationNotificationListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        runCatching {
            activeNotifications?.firstOrNull { it.packageName == MAPS_PACKAGE }?.let(::processNotification)
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        processNotification(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.packageName == MAPS_PACKAGE) {
            NavigationState.clear()
        }
    }

    private fun processNotification(sbn: StatusBarNotification) {
        if (sbn.packageName != MAPS_PACKAGE) return
        val notification = sbn.notification
        val isNavigating = notification.category == Notification.CATEGORY_NAVIGATION ||
            (notification.flags and Notification.FLAG_ONGOING_EVENT) != 0 ||
            (notification.flags and Notification.FLAG_FOREGROUND_SERVICE) != 0

        if (!isNavigating) {
            NavigationState.clear()
            return
        }

        val extras = notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()

        // Google Maps notification typically formats:
        //   title: "60 m" or "Turn left onto Cramer St"
        //   text:  "Cramer St" or "60 m · Cramer St"
        //   subText: "5 min · 2.1 km · 7:42 PM ETA"
        val combinedTurn = "$title $text".trim()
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
        val remMinutes = remMinMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0

        val etaMinutes = parseEtaMinutesAfterMidnight(subText, remMinutes)
        val icon = inferTurnIcon("$title $text")

        NavigationState.update(
            NavigationSnapshot(
                active = true,
                turnIcon = icon,
                nextTurnDistance = nextDist,
                nextTurnUnit = nextUnit,
                nextRoadName = roadCandidate,
                remainingDistance = remDist,
                remainingUnit = remUnit,
                remainingTimeMinutes = remMinutes,
                etaMinutesAfterMidnight = etaMinutes,
            ),
        )
    }

    private companion object {
        const val MAPS_PACKAGE = "com.google.android.apps.maps"
        val DISTANCE_REGEX = Regex("""(\d+(?:[.,]\d+)?)\s*(km|m|mi|ft|yd)\b""", RegexOption.IGNORE_CASE)
        val MINUTES_REGEX = Regex("""(\d+)\s*min\b""", RegexOption.IGNORE_CASE)
        val TIME_REGEX = Regex("""(\d{1,2}):(\d{2})\s*(am|pm)?""", RegexOption.IGNORE_CASE)

        fun parseEtaMinutesAfterMidnight(subText: String, remainingMinutes: Int): Int {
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

        fun inferTurnIcon(instruction: String): Byte {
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
