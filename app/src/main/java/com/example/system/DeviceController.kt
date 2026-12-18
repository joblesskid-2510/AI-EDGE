package com.example.system

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.app.SearchManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.biometric.BiometricManager
import androidx.core.content.ContextCompat
import java.net.URLEncoder
import kotlin.math.roundToInt

data class SystemServicesStatus(
    val hasMicPermission: Boolean = false,
    val hasNotificationPermission: Boolean = true,
    val isNotificationListenerEnabled: Boolean = false,
    val isAccessibilityEnabled: Boolean = false,
    val isFlashlightAvailable: Boolean = false,
    val isBiometricSupported: Boolean = false,
    val isDeviceOnline: Boolean = false,
    val currentVolumePercent: Int = 50
)

data class InstalledAppInfo(
    val packageName: String,
    val label: String
)

class DeviceController(private val context: Context) {

    private var isTorchOn: Boolean = false

    fun getSystemStatus(): SystemServicesStatus {
        val micGranted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        val notifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

        val biometricCheck = BiometricManager.from(context).canAuthenticate(
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        )

        return SystemServicesStatus(
            hasMicPermission = micGranted,
            hasNotificationPermission = notifGranted,
            isNotificationListenerEnabled = isNotificationListenerEnabled(),
            isAccessibilityEnabled = isAccessibilityServiceEnabled(),
            isFlashlightAvailable = resolveTorchCameraId() != null,
            isBiometricSupported = biometricCheck == BiometricManager.BIOMETRIC_SUCCESS,
            isDeviceOnline = hasActiveInternetCapability(),
            currentVolumePercent = readMediaVolumePercent()
        )
    }

    fun isNotificationListenerEnabled(): Boolean {
        val raw = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners"
        ) ?: return false
        val flat = ComponentName(context, AegisNotificationListener::class.java).flattenToString()
        return raw.split(':').any { token ->
            token.equals(flat, ignoreCase = true) || token.contains(AegisNotificationListener::class.java.simpleName)
        }
    }

    fun isAccessibilityServiceEnabled(): Boolean {
        val raw = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        val flat = ComponentName(context, AegisAccessibilityService::class.java).flattenToString()
        return raw.split(':').any { token ->
            token.equals(flat, ignoreCase = true) || token.contains(AegisAccessibilityService::class.java.simpleName)
        }
    }

    private fun hasActiveInternetCapability(): Boolean {
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val active = manager.activeNetwork ?: return false
        val caps = manager.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun discoverLaunchableApps(): List<InstalledAppInfo> {
        val pm = context.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val matches = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(launcherIntent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(launcherIntent, 0)
        }
        return matches.mapNotNull { entry ->
            val pkg = entry.activityInfo?.packageName ?: return@mapNotNull null
            if (pkg == context.packageName) return@mapNotNull null
            val display = entry.loadLabel(pm)?.toString()?.trim().takeUnless { it.isNullOrBlank() } ?: pkg
            InstalledAppInfo(packageName = pkg, label = display)
        }.distinctBy { it.packageName }.sortedBy { it.label.lowercase() }
    }

    private fun resolveTorchCameraId(): String? {
        val camMgr = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return null
        return runCatching {
            val ids = camMgr.cameraIdList
            ids.firstOrNull { id ->
                val info = camMgr.getCameraCharacteristics(id)
                info.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                    info.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: ids.firstOrNull { id ->
                camMgr.getCameraCharacteristics(id).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            }
        }.getOrNull()
    }

    fun setFlashlight(desiredState: Boolean?): Result<Boolean> {
        val camMgr = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return Result.failure(IllegalStateException("Camera service is unavailable."))
        val camId = resolveTorchCameraId()
            ?: return Result.failure(IllegalStateException("No flashlight hardware detected on this device."))
        val next = desiredState ?: !isTorchOn
        return runCatching {
            camMgr.setTorchMode(camId, next)
            isTorchOn = next
            next
        }
    }

    fun readMediaVolumePercent(): Int {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return 50
        val maxVol = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val curVol = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        return ((curVol.toFloat() / maxVol.toFloat()) * 100f).roundToInt().coerceIn(0, 100)
    }

    fun applyMediaVolumePercent(percent: Int): Result<Int> {
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return Result.failure(IllegalStateException("Audio manager unavailable."))
        val bounded = percent.coerceIn(0, 100)
        val maxVol = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val index = ((bounded / 100f) * maxVol).roundToInt().coerceIn(0, maxVol)
        return runCatching {
            audio.setStreamVolume(AudioManager.STREAM_MUSIC, index, AudioManager.FLAG_SHOW_UI)
            readMediaVolumePercent()
        }
    }

    fun stepMediaVolume(deltaPercent: Int): Result<Int> {
        return applyMediaVolumePercent(readMediaVolumePercent() + deltaPercent)
    }

    fun launchApp(packageName: String): Result<Unit> {
        val intent = context.packageManager.getLaunchIntentForPackage(packageName)
            ?: return Result.failure(IllegalStateException("App is not installed or cannot be launched directly."))
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(intent) }
    }

    fun launchAppSearch(packageName: String?, appLabel: String, query: String): Result<String> {
        val safeQuery = URLEncoder.encode(query, "UTF-8")
        val lower = appLabel.lowercase()
        val targetIntent = when {
            lower.contains("youtube") || packageName?.contains("youtube") == true -> {
                Intent(Intent.ACTION_SEARCH).apply {
                    setPackage(packageName ?: "com.google.android.youtube")
                    putExtra(SearchManager.QUERY, query)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            lower.contains("map") || packageName?.contains("maps") == true -> {
                Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$safeQuery")).apply {
                    if (packageName != null) setPackage(packageName)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            packageName != null -> {
                Intent(Intent.ACTION_SEARCH).apply {
                    setPackage(packageName)
                    putExtra(SearchManager.QUERY, query)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            else -> {
                Intent(Intent.ACTION_WEB_SEARCH).apply {
                    putExtra(SearchManager.QUERY, query)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
        }
        return runCatching {
            if (targetIntent.resolveActivity(context.packageManager) != null) {
                context.startActivity(targetIntent)
                "Opened $appLabel and searched for \"$query\"."
            } else if (lower.contains("youtube")) {
                val webFallback = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse("https://www.youtube.com/results?search_query=$safeQuery")
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(webFallback)
                "Opened YouTube search for \"$query\"."
            } else if (packageName != null) {
                launchApp(packageName).getOrThrow()
                "Opened $appLabel. Direct in-app search isn't exposed by this app."
            } else {
                throw IllegalStateException("No installed app supports searching \"$query\" in $appLabel.")
            }
        }
    }

    fun launchNavigation(preferredPackage: String, destination: String? = null): Result<String> {
        val uri = if (!destination.isNullOrBlank()) {
            Uri.parse("google.navigation:q=${URLEncoder.encode(destination, "UTF-8")}")
        } else {
            Uri.parse("geo:0,0?q=")
        }
        val specific = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage(preferredPackage)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            when {
                specific.resolveActivity(context.packageManager) != null -> {
                    context.startActivity(specific)
                    if (!destination.isNullOrBlank()) "Started navigation toward $destination." else "Opened your navigation app."
                }
                context.packageManager.getLaunchIntentForPackage(preferredPackage) != null -> {
                    val launch = context.packageManager.getLaunchIntentForPackage(preferredPackage)!!
                    launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(launch)
                    "Opened your preferred navigation app."
                }
                else -> {
                    val generic = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    if (generic.resolveActivity(context.packageManager) != null) {
                        context.startActivity(generic)
                        "Opened available maps app."
                    } else {
                        throw IllegalStateException("No navigation application was found on this device.")
                    }
                }
            }
        }
    }

    fun scheduleLocalReminder(id: Long, title: String, triggerAtMs: Long): Boolean {
        ReminderReceiver.ensureChannel(context)
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        val receiverIntent = Intent(context, ReminderReceiver::class.java).apply {
            putExtra(ReminderReceiver.EXTRA_ID, id)
            putExtra(ReminderReceiver.EXTRA_TITLE, title)
        }
        val pi = PendingIntent.getBroadcast(
            context,
            id.toInt(),
            receiverIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return runCatching {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMs, pi)
            true
        }.getOrDefault(false)
    }

    fun openNotificationAccessSettings() {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    fun openAccessibilitySettings() {
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    fun openAppSettings() {
        runCatching {
            context.startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null)
                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }
}
