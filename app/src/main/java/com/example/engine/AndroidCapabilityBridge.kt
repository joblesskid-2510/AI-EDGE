package com.example.engine

import com.example.system.InstalledAppInfo
import com.example.system.LiveNotificationItem
import com.example.system.ScreenSnapshot

data class ContactMatch(
    val id: String,
    val name: String,
    val phoneNumber: String
)

data class DeviceLocation(
    val latitude: Double,
    val longitude: Double,
    val areaLabel: String? = null
)

data class BatterySnapshot(
    val levelPercent: Int,
    val isCharging: Boolean
)

data class PermissionSnapshot(
    val hasMic: Boolean = false,
    val hasContacts: Boolean = false,
    val hasLocation: Boolean = false,
    val hasCamera: Boolean = false,
    val hasPostNotifications: Boolean = true,
    val hasNotificationListener: Boolean = false,
    val hasAccessibility: Boolean = false,
    val isNetworkOnline: Boolean = true
)

enum class DeviceSettingTarget {
    BLUETOOTH,
    WIFI,
    DARK_MODE,
    DISPLAY,
    SOUND,
    LOCATION,
    BATTERY,
    APPS,
    NOTIFICATIONS,
    ACCESSIBILITY,
    AIRPLANE,
    GENERAL
}

data class BridgeActionResult(
    val invoked: Boolean,
    val verifiedCompleted: Boolean,
    val openedForUser: Boolean,
    val message: String,
    val errorReason: String? = null
)

/**
 * Clean abstraction over real Android Intents, ContentResolvers, and System Services.
 * Implemented by RealAndroidCapabilityBridge in production and injectable for deterministic tests.
 */
interface AndroidCapabilityBridge {
    fun getPermissions(): PermissionSnapshot
    fun isPackageInstalled(packageName: String): Boolean
    fun findInstalledAppByName(query: String): InstalledAppInfo?
    fun listInstalledApps(filter: String? = null): List<InstalledAppInfo>
    fun lookupContacts(query: String): List<ContactMatch>
    fun getLastKnownLocation(): DeviceLocation?
    fun getBatteryStatus(): BatterySnapshot
    fun getCurrentVolumePercent(): Int

    fun openMapsNavigation(
        destination: String,
        origin: DeviceLocation? = null,
        mode: String? = null
    ): BridgeActionResult
    fun searchNearbyPlaces(placeQuery: String, location: DeviceLocation? = null): BridgeActionResult
    fun openWhatsAppMessage(phoneNumber: String?, recipientName: String, message: String): BridgeActionResult
    fun openSmsCompose(phoneNumber: String?, recipientName: String, message: String): BridgeActionResult
    fun openEmailCompose(to: String, subject: String, body: String): BridgeActionResult
    fun shareText(text: String, subject: String? = null): BridgeActionResult
    fun openPhoneDialer(phoneNumber: String, recipientName: String): BridgeActionResult
    fun setSystemAlarm(hour24: Int, minute: Int, label: String): BridgeActionResult
    fun setSystemTimer(seconds: Int, label: String): BridgeActionResult
    fun createCalendarEvent(title: String, startMs: Long, endMs: Long, location: String? = null): BridgeActionResult
    fun openChromeSearchOrUrl(queryOrUrl: String, isDirectUrl: Boolean): BridgeActionResult
    fun openYouTubeSearchOrPlay(query: String, preferPlay: Boolean): BridgeActionResult
    fun openSettingsScreen(target: DeviceSettingTarget): BridgeActionResult
    fun openCamera(videoMode: Boolean = false): BridgeActionResult
    fun setFlashlight(enable: Boolean?): BridgeActionResult
    fun setMediaVolume(percent: Int): BridgeActionResult
    fun adjustMediaVolume(deltaPercent: Int): BridgeActionResult
    fun launchInstalledApp(packageName: String, appLabel: String): BridgeActionResult
    fun scheduleLocalReminder(id: Long, title: String, triggerAtMs: Long): BridgeActionResult
    fun getLiveNotifications(): List<LiveNotificationItem>
    fun captureScreenSnapshot(): ScreenSnapshot?
}
