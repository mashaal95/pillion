package app.pillion.android

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import app.pillion.core.NavigationSnapshot
import app.pillion.core.NavigationState
import java.util.Calendar

class NavigationNotificationListenerService : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        Log.i(TAG, "nav listener: connected")
        refreshFromActiveNotifications()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName != MAPS_PACKAGE) return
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
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()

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
        val remHrMatch = HOURS_REGEX.find(subText)
        val remHours = remHrMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val remMinsOnly = remMinMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val remMinutes = remHours * 60 + remMinsOnly

        val etaMinutes = parseEtaMinutesAfterMidnight(subText, remMinutes)
        val icon = inferTurnIcon("$title $text")
        val banner = formatBottomBanner(title, text, nextDist, nextUnit, remHours, remMinsOnly, etaMinutes)

        val snapshot = NavigationSnapshot(
            active = true,
            turnIcon = icon,
            nextTurnDistance = nextDist,
            nextTurnUnit = nextUnit,
            nextRoadName = roadCandidate,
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

    private companion object {
        const val TAG = "Pillion"
        const val MAPS_PACKAGE = "com.google.android.apps.maps"
        val DISTANCE_REGEX = Regex("""(\d+(?:[.,]\d+)?)\s*(km|m|mi|ft|yd)\b""", RegexOption.IGNORE_CASE)
        val HOURS_REGEX = Regex("""(\d+)\s*(?:hr|h)\b""", RegexOption.IGNORE_CASE)
        val MINUTES_REGEX = Regex("""(\d+)\s*min\b""", RegexOption.IGNORE_CASE)
        val TIME_REGEX = Regex("""(\d{1,2}):(\d{2})\s*(am|pm)?""", RegexOption.IGNORE_CASE)

        fun formatBottomBanner(
            title: String,
            text: String,
            nextDist: Float,
            nextUnit: String,
            remHours: Int,
            remMinsOnly: Int,
            etaMinutes: Int,
        ): String {
            val turnPart = when {
                title.isNotEmpty() && text.isNotEmpty() && !title.equals(text, ignoreCase = true) -> {
                    if (DISTANCE_REGEX.matches(title)) "$text ($title)"
                    else "$title $text"
                }
                title.isNotEmpty() -> title
                else -> text
            }.replace(Regex("""\s+"""), " ").trim()

            val durPart = when {
                remHours > 0 && remMinsOnly > 0 -> "${remHours}h${remMinsOnly}m"
                remHours > 0 -> "${remHours}h"
                remMinsOnly > 0 -> "${remMinsOnly}m"
                else -> ""
            }
            val etaPart = if (etaMinutes in 0 until 24 * 60) {
                val h24 = etaMinutes / 60
                val m = etaMinutes % 60
                val h12 = when {
                    h24 == 0 -> 12
                    h24 > 12 -> h24 - 12
                    else -> h24
                }
                val suffix = if (h24 >= 12) "pm" else "am"
                "$h12:${m.toString().padStart(2, '0')}$suffix"
            } else {
                ""
            }
            val destPart = listOf(durPart, etaPart).filter { it.isNotEmpty() }.joinToString(" ")
            val combined = if (destPart.isNotEmpty() && turnPart.isNotEmpty()) {
                "$turnPart / $destPart"
            } else {
                turnPart.ifEmpty { destPart }
            }
            return if (combined.length <= 58) combined else {
                val maxTurn = (58 - destPart.length - 4).coerceAtLeast(12)
                if (destPart.isNotEmpty()) "${turnPart.take(maxTurn).trimEnd()}… / $destPart"
                else combined.take(58)
            }
        }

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
