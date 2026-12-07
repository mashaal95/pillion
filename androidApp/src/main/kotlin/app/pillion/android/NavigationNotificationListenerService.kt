package app.pillion.android

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import app.pillion.core.NavigationState

class NavigationNotificationListenerService : NotificationListenerService() {
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        processNotification(sbn)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if (sbn.packageName == "com.google.android.apps.maps") {
            NavigationState.active.value = false
        }
    }

    private fun processNotification(sbn: StatusBarNotification) {
        if (sbn.packageName != "com.google.android.apps.maps") return
        val notification = sbn.notification
        val category = notification.category
        val isNavigating = category == Notification.CATEGORY_NAVIGATION ||
            (notification.flags and Notification.FLAG_FOREGROUND_SERVICE) != 0

        NavigationState.active.value = isNavigating
        
        if (isNavigating) {
            val title = notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
            val text = notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
            // Simple heuristic to extract text
            NavigationState.turnText.value = title.ifEmpty { text }
        }
    }
}
