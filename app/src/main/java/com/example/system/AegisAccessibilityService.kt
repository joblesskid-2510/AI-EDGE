package com.example.system

import android.accessibilityservice.AccessibilityService
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * Real AccessibilityService for cross-application assistance on explicitly permitted apps.
 * Never inspects Protected apps, password fields, or during Privacy Lockdown.
 */
class AegisAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        AegisPolicyCache.setAccessibilityServiceBound(true)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (instance === this) {
            instance = null
        }
        AegisPolicyCache.setAccessibilityServiceBound(false)
        AegisPolicyCache.setLastScreenSnapshot(null)
    }

    override fun onInterrupt() {
        AegisPolicyCache.setLastScreenSnapshot(null)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (AegisPolicyCache.isPrivacyLockdown) {
            AegisPolicyCache.setLastScreenSnapshot(null)
            return
        }
        val pkg = event?.packageName?.toString() ?: return
        val appName = AegisPolicyCache.getAppDisplayName(pkg)
        if (!AegisPolicyCache.isScreenInspectionAllowed(pkg, appName)) {
            return
        }
        captureWindowInternal(pkg, appName)?.let { snapshot ->
            AegisPolicyCache.setLastScreenSnapshot(snapshot)
        }
    }

    fun capturePermittedWindow(expectedPackage: String? = null): ScreenSnapshot? {
        if (AegisPolicyCache.isPrivacyLockdown) return null
        val root = rootInActiveWindow ?: return null
        val pkg = root.packageName?.toString() ?: return null
        if (expectedPackage != null && pkg != expectedPackage) {
            // Active window is not the expected package yet
            return AegisPolicyCache.lastScreenSnapshot.value?.takeIf { it.packageName == expectedPackage }
        }
        val appName = AegisPolicyCache.getAppDisplayName(pkg)
        if (!AegisPolicyCache.isScreenInspectionAllowed(pkg, appName)) {
            return null
        }
        return captureWindowInternal(pkg, appName)
    }

    private fun captureWindowInternal(pkg: String, appName: String): ScreenSnapshot? {
        val root = rootInActiveWindow ?: return null
        val snippets = LinkedHashSet<String>()
        collectSafeTextNodes(root, snippets, maxNodes = 80, maxSnippets = 10)
        return if (snippets.isEmpty()) {
            null
        } else {
            ScreenSnapshot(
                packageName = pkg,
                appName = appName,
                visibleSnippets = snippets.toList(),
                capturedAtMs = System.currentTimeMillis()
            )
        }
    }

    private fun collectSafeTextNodes(
        node: AccessibilityNodeInfo?,
        output: MutableSet<String>,
        maxNodes: Int,
        maxSnippets: Int
    ) {
        if (node == null || output.size >= maxSnippets) return
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(node)
        var visited = 0
        while (queue.isNotEmpty() && visited < maxNodes && output.size < maxSnippets) {
            val current = queue.removeFirst()
            visited++
            // Never inspect password inputs or invisible nodes
            if (current.isPassword || !current.isVisibleToUser) continue
            val text = current.text?.toString()?.trim()
            val desc = current.contentDescription?.toString()?.trim()
            val candidate = when {
                !text.isNullOrBlank() && text.length in 3..120 -> text
                !desc.isNullOrBlank() && desc.length in 3..120 -> desc
                else -> null
            }
            if (candidate != null && !looksSensitive(candidate)) {
                output.add(candidate)
            }
            for (i in 0 until current.childCount) {
                current.getChild(i)?.let { queue.add(it) }
            }
        }
    }

    private fun looksSensitive(text: String): Boolean {
        val lower = text.lowercase()
        return lower.contains("otp") ||
            lower.contains("cvv") ||
            lower.contains("password") ||
            lower.contains("passcode") ||
            lower.contains("pin code") ||
            lower.contains("verification code")
    }

    companion object {
        @Volatile
        private var instance: AegisAccessibilityService? = null

        fun captureCurrentScreen(expectedPackage: String? = null): ScreenSnapshot? {
            return instance?.capturePermittedWindow(expectedPackage)
        }
    }
}
