package com.example.system

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * Real NotificationListenerService that mirrors ONLY user-permitted, non-protected
 * active notifications into memory for local spoken summaries.
 * Protected apps (banking, UPI, password managers, authenticators) are dropped immediately.
 */
class AegisNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        AegisPolicyCache.setNotificationServiceBound(true)
        refreshSnapshot()
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        AegisPolicyCache.setNotificationServiceBound(false)
        AegisPolicyCache.setLiveNotifications(emptyList())
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        super.onNotificationPosted(sbn)
        refreshSnapshot()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        super.onNotificationRemoved(sbn)
        refreshSnapshot()
    }

    private fun refreshSnapshot() {
        if (AegisPolicyCache.isPrivacyLockdown) {
            AegisPolicyCache.setLiveNotifications(emptyList())
            return
        }
        val active = runCatching { activeNotifications }.getOrNull().orEmpty()
        val allowedItems = active.mapNotNull { sbn ->
            val pkg = sbn.packageName ?: return@mapNotNull null
            val appName = AegisPolicyCache.getAppDisplayName(pkg)
            if (!AegisPolicyCache.isNotificationAllowed(pkg, appName)) {
                return@mapNotNull null
            }
            val notification = sbn.notification ?: return@mapNotNull null
            if (notification.visibility == Notification.VISIBILITY_SECRET) {
                return@mapNotNull null
            }
            // Skip silent ongoing system notifications
            if ((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) {
                return@mapNotNull null
            }
            val extras = notification.extras ?: return@mapNotNull null
            val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
            val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()
                ?: extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
            if (title.isBlank() && text.isBlank()) return@mapNotNull null

            LiveNotificationItem(
                key = sbn.key,
                packageName = pkg,
                appName = appName,
                title = title.take(100),
                text = text.take(180),
                postTimeMs = sbn.postTime
            )
        }
        AegisPolicyCache.setLiveNotifications(allowedItems)
    }
}
