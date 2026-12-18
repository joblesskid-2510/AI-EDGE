package com.example.system

import com.example.data.ProtectedAppClassifier
import com.example.data.db.AppConnectionCategory
import com.example.data.db.AppPolicyEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

data class LiveNotificationItem(
    val key: String,
    val packageName: String,
    val appName: String,
    val title: String,
    val text: String,
    val postTimeMs: Long
)

data class ScreenSnapshot(
    val packageName: String,
    val appName: String,
    val visibleSnippets: List<String>,
    val capturedAtMs: Long
)

/**
 * Thread-safe, memory-only runtime cache shared with NotificationListenerService
 * and AccessibilityService. Enforces Protected App boundaries and Privacy Lockdown
 * before any notification or screen content leaves the system service.
 */
object AegisPolicyCache {
    private val policies = ConcurrentHashMap<String, AppPolicyEntity>()

    @Volatile
    var isPrivacyLockdown: Boolean = false

    private val _liveNotifications = MutableStateFlow<List<LiveNotificationItem>>(emptyList())
    val liveNotifications: StateFlow<List<LiveNotificationItem>> = _liveNotifications.asStateFlow()

    private val _lastScreenSnapshot = MutableStateFlow<ScreenSnapshot?>(null)
    val lastScreenSnapshot: StateFlow<ScreenSnapshot?> = _lastScreenSnapshot.asStateFlow()

    private val _notificationServiceBound = MutableStateFlow(false)
    val notificationServiceBound: StateFlow<Boolean> = _notificationServiceBound.asStateFlow()

    private val _accessibilityServiceBound = MutableStateFlow(false)
    val accessibilityServiceBound: StateFlow<Boolean> = _accessibilityServiceBound.asStateFlow()

    fun updatePolicies(list: List<AppPolicyEntity>) {
        policies.clear()
        list.forEach { policies[it.packageName] = it }
        // Immediately purge notifications from apps that became Protected or disallowed
        val filtered = _liveNotifications.value.filter { isNotificationAllowed(it.packageName, it.appName) }
        _liveNotifications.value = filtered
        val snap = _lastScreenSnapshot.value
        if (snap != null && !isScreenInspectionAllowed(snap.packageName, snap.appName)) {
            _lastScreenSnapshot.value = null
        }
    }

    fun setLockdown(enabled: Boolean) {
        isPrivacyLockdown = enabled
        if (enabled) {
            wipeEphemeralBuffers()
        }
    }

    fun isProtected(packageName: String, appLabel: String = ""): Boolean {
        val policy = policies[packageName]
        if (policy != null) {
            return policy.category == AppConnectionCategory.PROTECTED.name
        }
        return ProtectedAppClassifier.isSensitiveApp(packageName, appLabel)
    }

    fun isNotificationAllowed(packageName: String, appLabel: String = ""): Boolean {
        if (isPrivacyLockdown) return false
        if (packageName == "com.aistudio.aegisvoice.vqkrmx" || packageName == "com.example") return false
        val policy = policies[packageName]
        if (policy != null) {
            return policy.category != AppConnectionCategory.PROTECTED.name && policy.canReadNotifications
        }
        // Fail closed for protected/unknown sensitive apps; fail closed by default until user connects
        return false
    }

    fun isScreenInspectionAllowed(packageName: String, appLabel: String = ""): Boolean {
        if (isPrivacyLockdown) return false
        val policy = policies[packageName]
        if (policy != null) {
            return policy.category != AppConnectionCategory.PROTECTED.name && policy.canInspectScreen
        }
        return false
    }

    fun getAppDisplayName(packageName: String): String {
        return policies[packageName]?.appName ?: packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() }
    }

    fun setLiveNotifications(items: List<LiveNotificationItem>) {
        if (isPrivacyLockdown) {
            _liveNotifications.value = emptyList()
            return
        }
        _liveNotifications.value = items
            .filter { isNotificationAllowed(it.packageName, it.appName) }
            .sortedByDescending { it.postTimeMs }
    }

    fun setLastScreenSnapshot(snapshot: ScreenSnapshot?) {
        if (isPrivacyLockdown || snapshot == null) {
            _lastScreenSnapshot.value = null
            return
        }
        if (isScreenInspectionAllowed(snapshot.packageName, snapshot.appName)) {
            _lastScreenSnapshot.value = snapshot
        } else {
            _lastScreenSnapshot.value = null
        }
    }

    fun setNotificationServiceBound(bound: Boolean) {
        _notificationServiceBound.value = bound
    }

    fun setAccessibilityServiceBound(bound: Boolean) {
        _accessibilityServiceBound.value = bound
    }

    fun wipeEphemeralBuffers() {
        _liveNotifications.value = emptyList()
        _lastScreenSnapshot.value = null
    }
}
