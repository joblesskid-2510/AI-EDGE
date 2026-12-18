package com.example.engine

import android.Manifest
import android.annotation.SuppressLint
import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.example.system.AegisAccessibilityService
import com.example.system.AegisPolicyCache
import com.example.system.DeviceController
import com.example.system.InstalledAppInfo
import com.example.system.LiveNotificationItem
import com.example.system.ScreenSnapshot
import java.net.URLEncoder
import java.util.Locale

class RealAndroidCapabilityBridge(
    private val context: Context,
    private val deviceController: DeviceController
) : AndroidCapabilityBridge {

    override fun getPermissions(): PermissionSnapshot {
        val status = deviceController.getSystemStatus()
        val hasContacts = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CONTACTS
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasFine = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasCamera = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED

        return PermissionSnapshot(
            hasMic = status.hasMicPermission,
            hasContacts = hasContacts,
            hasLocation = hasCoarse || hasFine,
            hasCamera = hasCamera,
            hasPostNotifications = status.hasNotificationPermission,
            hasNotificationListener = status.isNotificationListenerEnabled,
            hasAccessibility = status.isAccessibilityEnabled,
            isNetworkOnline = isNetworkAvailable()
        )
    }

    private fun isNetworkAvailable(): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    override fun isPackageInstalled(packageName: String): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(packageName, 0)
            }
            true
        }.getOrDefault(false)
    }

    override fun findInstalledAppByName(query: String): InstalledAppInfo? {
        val normalized = query.trim().lowercase(Locale.US)
        if (normalized.isBlank()) return null
        val apps = deviceController.discoverLaunchableApps()

        apps.firstOrNull { it.label.lowercase(Locale.US) == normalized }?.let { return it }
        apps.firstOrNull {
            it.label.lowercase(Locale.US).contains(normalized) ||
                it.packageName.lowercase(Locale.US).contains(normalized)
        }?.let { return it }

        // Fuzzy edit-distance fallback for typos like "wattsapp", "youtbe", "instgram"
        return apps.minByOrNull { app ->
            FuzzyMatcher.editDistance(normalized, app.label.lowercase(Locale.US))
        }?.takeIf { candidate ->
            val maxDist = if (normalized.length <= 5) 1 else 2
            FuzzyMatcher.editDistance(normalized, candidate.label.lowercase(Locale.US)) <= maxDist
        }
    }

    override fun listInstalledApps(filter: String?): List<InstalledAppInfo> {
        val apps = deviceController.discoverLaunchableApps()
        val f = filter?.trim()?.lowercase(Locale.US).orEmpty()
        return if (f.isBlank()) {
            apps
        } else {
            apps.filter {
                it.label.lowercase(Locale.US).contains(f) ||
                    it.packageName.lowercase(Locale.US).contains(f)
            }
        }
    }

    override fun getBatteryStatus(): BatterySnapshot {
        val intent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val pct = if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt().coerceIn(0, 100) else 100
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        return BatterySnapshot(levelPercent = pct, isCharging = charging)
    }

    override fun getCurrentVolumePercent(): Int = deviceController.readMediaVolumePercent()

    override fun lookupContacts(query: String): List<ContactMatch> {
        if (!getPermissions().hasContacts) return emptyList()
        val rawQuery = query.trim().lowercase(Locale.US)
        if (rawQuery.isBlank()) return emptyList()

        val searchTerms = RelationAliases.expand(rawQuery)
        val allContacts = mutableListOf<ContactMatch>()

        runCatching {
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER
            )
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                val numIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                while (cursor.moveToNext()) {
                    val id = if (idIdx >= 0) cursor.getString(idIdx).orEmpty() else ""
                    val name = if (nameIdx >= 0) cursor.getString(nameIdx)?.trim().orEmpty() else ""
                    val number = if (numIdx >= 0) cursor.getString(numIdx)?.trim().orEmpty() else ""
                    if (name.isNotBlank() && number.isNotBlank()) {
                        allContacts.add(ContactMatch(id = id, name = name, phoneNumber = number))
                    }
                }
            }
        }

        val unique = allContacts.distinctBy { "${it.name.lowercase(Locale.US)}|${normalizePhone(it.phoneNumber)}" }

        // 1. Exact or token match
        val directMatches = unique.filter { contact ->
            val nameLower = contact.name.lowercase(Locale.US)
            val tokens = nameLower.split(Regex("\\s+"))
            searchTerms.any { term ->
                nameLower == term ||
                    tokens.any { it == term } ||
                    nameLower.startsWith(term) ||
                    nameLower.contains(term)
            }
        }
        if (directMatches.isNotEmpty()) return directMatches.take(6)

        // 2. Fuzzy typo-tolerant fallback
        return unique.filter { contact ->
            val tokens = contact.name.lowercase(Locale.US).split(Regex("\\s+"))
            searchTerms.any { term ->
                val maxDist = if (term.length <= 4) 1 else 2
                tokens.any { token -> FuzzyMatcher.editDistance(term, token) <= maxDist }
            }
        }.take(6)
    }

    @SuppressLint("MissingPermission")
    override fun getLastKnownLocation(): DeviceLocation? {
        if (!getPermissions().hasLocation) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val providers = listOf(
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER,
            LocationManager.PASSIVE_PROVIDER
        )
        val best = providers.mapNotNull { provider ->
            runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
        }.maxByOrNull { it.time } ?: return null
        return DeviceLocation(latitude = best.latitude, longitude = best.longitude)
    }

    override fun openMapsNavigation(
        destination: String,
        origin: DeviceLocation?,
        mode: String?
    ): BridgeActionResult {
        val encoded = URLEncoder.encode(destination, "UTF-8")
        val mapsInstalled = isPackageInstalled(PKG_GOOGLE_MAPS)
        val navModeParam = when (mode?.lowercase(Locale.US)) {
            "walking", "walk" -> "&mode=w"
            "bicycling", "bike", "cycling" -> "&mode=b"
            "driving", "drive", "car" -> "&mode=d"
            else -> ""
        }
        val webModeParam = when (mode?.lowercase(Locale.US)) {
            "walking", "walk" -> "&travelmode=walking"
            "bicycling", "bike", "cycling" -> "&travelmode=bicycling"
            "transit", "public_transit", "bus", "train" -> "&travelmode=transit"
            "driving", "drive", "car" -> "&travelmode=driving"
            else -> ""
        }

        if (mapsInstalled && mode?.lowercase(Locale.US) !in setOf("transit", "public_transit", "bus", "train")) {
            val navIntent = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$encoded$navModeParam")).apply {
                setPackage(PKG_GOOGLE_MAPS)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStartActivity(navIntent)) {
                return BridgeActionResult(
                    invoked = true,
                    verifiedCompleted = true,
                    openedForUser = true,
                    message = "Opening Google Maps navigation to $destination."
                )
            }
        }

        if (webModeParam.isNotBlank()) {
            val dirUrl = "https://www.google.com/maps/dir/?api=1&destination=$encoded$webModeParam"
            val mapsDirIntent = Intent(Intent.ACTION_VIEW, Uri.parse(dirUrl)).apply {
                if (mapsInstalled) setPackage(PKG_GOOGLE_MAPS)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStartActivity(mapsDirIntent)) {
                return BridgeActionResult(
                    invoked = true,
                    verifiedCompleted = true,
                    openedForUser = true,
                    message = "Opened Maps directions to $destination ($mode)."
                )
            }
        }

        val geoIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$encoded")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(geoIntent)) {
            return BridgeActionResult(
                invoked = true,
                verifiedCompleted = true,
                openedForUser = true,
                message = "Opened Maps directions to $destination."
            )
        }

        val webIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://www.google.com/maps/dir/?api=1&destination=$encoded$webModeParam")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (tryStartActivity(webIntent)) {
            return BridgeActionResult(
                invoked = true,
                verifiedCompleted = true,
                openedForUser = true,
                message = "Google Maps app isn't installed, so I opened directions to $destination in your browser."
            )
        }

        return BridgeActionResult(
            invoked = false,
            verifiedCompleted = false,
            openedForUser = false,
            message = "I couldn't find a maps or browser app to open navigation to $destination.",
            errorReason = "No compatible navigation handler available"
        )
    }

    override fun searchNearbyPlaces(placeQuery: String, location: DeviceLocation?): BridgeActionResult {
        val encoded = URLEncoder.encode(placeQuery, "UTF-8")
        val geoUri = if (location != null) {
            Uri.parse("geo:${location.latitude},${location.longitude}?q=$encoded")
        } else {
            Uri.parse("geo:0,0?q=$encoded")
        }
        val mapsIntent = Intent(Intent.ACTION_VIEW, geoUri).apply {
            if (isPackageInstalled(PKG_GOOGLE_MAPS)) setPackage(PKG_GOOGLE_MAPS)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(mapsIntent)) {
            return BridgeActionResult(
                invoked = true,
                verifiedCompleted = true,
                openedForUser = true,
                message = "Opened Maps showing nearby $placeQuery."
            )
        }

        val webIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://www.google.com/maps/search/?api=1&query=$encoded")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (tryStartActivity(webIntent)) {
            return BridgeActionResult(
                invoked = true,
                verifiedCompleted = true,
                openedForUser = true,
                message = "Opened web search for nearby $placeQuery."
            )
        }

        return BridgeActionResult(
            invoked = false,
            verifiedCompleted = false,
            openedForUser = false,
            message = "Unable to open nearby search for $placeQuery.",
            errorReason = "No maps application available"
        )
    }

    override fun openWhatsAppMessage(
        phoneNumber: String?,
        recipientName: String,
        message: String
    ): BridgeActionResult {
        val whatsappPkg = when {
            isPackageInstalled(PKG_WHATSAPP) -> PKG_WHATSAPP
            isPackageInstalled(PKG_WHATSAPP_BUSINESS) -> PKG_WHATSAPP_BUSINESS
            else -> null
        }
        if (whatsappPkg == null) {
            return BridgeActionResult(
                invoked = false,
                verifiedCompleted = false,
                openedForUser = false,
                message = "WhatsApp is not installed on your phone.",
                errorReason = "WHATSAPP_NOT_INSTALLED"
            )
        }

        val encodedText = URLEncoder.encode(message, "UTF-8")
        val digits = phoneNumber?.let { normalizePhone(it) }.orEmpty()

        if (digits.isNotBlank()) {
            val waIntent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://wa.me/$digits?text=$encodedText")
            ).apply {
                setPackage(whatsappPkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStartActivity(waIntent)) {
                return BridgeActionResult(
                    invoked = true,
                    verifiedCompleted = false,
                    openedForUser = true,
                    message = "Opened WhatsApp chat with $recipientName with your message filled in. Tap send in WhatsApp to deliver it."
                )
            }
        }

        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            setPackage(whatsappPkg)
            putExtra(Intent.EXTRA_TEXT, message)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartActivity(sendIntent)) {
            return BridgeActionResult(
                invoked = true,
                verifiedCompleted = false,
                openedForUser = true,
                message = "Opened WhatsApp with your message ready. Select $recipientName and tap send."
            )
        }

        return BridgeActionResult(
            invoked = false,
            verifiedCompleted = false,
            openedForUser = false,
            message = "Could not open WhatsApp to compose your message.",
            errorReason = "Failed to launch WhatsApp intent"
        )
    }

    override fun openSmsCompose(
        phoneNumber: String?,
        recipientName: String,
        message: String
    ): BridgeActionResult {
        val target = phoneNumber?.let { normalizePhone(it) }.orEmpty()
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$target")).apply {
            putExtra("sms_body", message)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(intent)) {
            BridgeActionResult(
                invoked = true,
                verifiedCompleted = false,
                openedForUser = true,
                message = "Opened Messages to $recipientName with your text ready to send."
            )
        } else {
            BridgeActionResult(
                invoked = false,
                verifiedCompleted = false,
                openedForUser = false,
                message = "No SMS messaging app is available on this device.",
                errorReason = "SMS_UNAVAILABLE"
            )
        }
    }

    override fun openEmailCompose(to: String, subject: String, body: String): BridgeActionResult {
        val mailUri = Uri.parse(
            "mailto:${Uri.encode(to)}?subject=${Uri.encode(subject)}&body=${Uri.encode(body)}"
        )
        val intent = Intent(Intent.ACTION_SENDTO, mailUri).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(intent)) {
            BridgeActionResult(
                invoked = true,
                verifiedCompleted = false,
                openedForUser = true,
                message = "Opened your email app with a draft to $to."
            )
        } else {
            BridgeActionResult(
                invoked = false,
                verifiedCompleted = false,
                openedForUser = false,
                message = "No email app is available on this device.",
                errorReason = "EMAIL_UNAVAILABLE"
            )
        }
    }

    override fun shareText(text: String, subject: String?): BridgeActionResult {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            if (!subject.isNullOrBlank()) {
                putExtra(Intent.EXTRA_SUBJECT, subject)
            }
        }
        val chooser = Intent.createChooser(sendIntent, "Share via").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(chooser)) {
            BridgeActionResult(
                invoked = true,
                verifiedCompleted = false,
                openedForUser = true,
                message = "Opened the Android share sheet."
            )
        } else {
            BridgeActionResult(
                invoked = false,
                verifiedCompleted = false,
                openedForUser = false,
                message = "Could not open share options on this device.",
                errorReason = "SHARE_UNAVAILABLE"
            )
        }
    }

    override fun openPhoneDialer(phoneNumber: String, recipientName: String): BridgeActionResult {
        val cleaned = phoneNumber.trim()
        val dialTarget = normalizePhone(cleaned).ifBlank { cleaned }
        val intent = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$dialTarget")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(intent)) {
            BridgeActionResult(
                invoked = true,
                verifiedCompleted = false,
                openedForUser = true,
                message = "Opened the Phone dialer with $recipientName ($cleaned) ready to call."
            )
        } else {
            BridgeActionResult(
                invoked = false,
                verifiedCompleted = false,
                openedForUser = false,
                message = "No phone dialer app is available on this device.",
                errorReason = "DIALER_UNAVAILABLE"
            )
        }
    }

    override fun setSystemAlarm(hour24: Int, minute: Int, label: String): BridgeActionResult {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour24.coerceIn(0, 23))
            putExtra(AlarmClock.EXTRA_MINUTES, minute.coerceIn(0, 59))
            putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val timeDisplay = formatTime12Hour(hour24, minute)
        return if (tryStartActivity(intent)) {
            BridgeActionResult(
                invoked = true,
                verifiedCompleted = true,
                openedForUser = true,
                message = "Set an alarm for $timeDisplay in Clock."
            )
        } else {
            BridgeActionResult(
                invoked = false,
                verifiedCompleted = false,
                openedForUser = false,
                message = "No Clock app was found to set an alarm for $timeDisplay.",
                errorReason = "CLOCK_APP_UNAVAILABLE"
            )
        }
    }

    override fun setSystemTimer(seconds: Int, label: String): BridgeActionResult {
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds.coerceAtLeast(1))
            putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(intent)) {
            BridgeActionResult(
                invoked = true,
                verifiedCompleted = true,
                openedForUser = true,
                message = "Started a timer in Clock."
            )
        } else {
            BridgeActionResult(
                invoked = false,
                verifiedCompleted = false,
                openedForUser = false,
                message = "No Clock app was found to start a timer.",
                errorReason = "CLOCK_APP_UNAVAILABLE"
            )
        }
    }

    override fun createCalendarEvent(
        title: String,
        startMs: Long,
        endMs: Long,
        location: String?
    ): BridgeActionResult {
        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, title)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMs)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMs)
            if (!location.isNullOrBlank()) {
                putExtra(CalendarContract.Events.EVENT_LOCATION, location)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return if (tryStartActivity(intent)) {
            BridgeActionResult(
                invoked = true,
                verifiedCompleted = false,
                openedForUser = true,
                message = "Opened Calendar with \"$title\" pre-filled. Tap Save to confirm the event."
            )
        } else {
            BridgeActionResult(
                invoked = false,
                verifiedCompleted = false,
                openedForUser = false,
                message = "No Calendar app was found on this device.",
                errorReason = "CALENDAR_UNAVAILABLE"
            )
        }
    }

    override fun openChromeSearchOrUrl(queryOrUrl: String, isDirectUrl: Boolean): BridgeActionResult {
        val uri = if (isDirectUrl) {
            val normalized = if (queryOrUrl.startsWith("http://") || queryOrUrl.startsWith("https://")) {
                queryOrUrl
            } else {
                "https://$queryOrUrl"
            }
            Uri.parse(normalized)
        } else {
            Uri.parse("https://www.google.com/search?q=${URLEncoder.encode(queryOrUrl, "UTF-8")}")
        }

        val chromeInstalled = isPackageInstalled(PKG_CHROME)
        if (chromeInstalled) {
            val chromeIntent = Intent(Intent.ACTION_VIEW, uri).apply {
                setPackage(PKG_CHROME)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStartActivity(chromeIntent)) {
                val msg = if (isDirectUrl) "Opened $queryOrUrl in Chrome." else "Searching Chrome for \"$queryOrUrl\"."
                return BridgeActionResult(true, true, true, msg)
            }
        }

        val fallback = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (tryStartActivity(fallback)) {
            val msg = if (isDirectUrl) {
                "Opened $queryOrUrl in your browser."
            } else {
                "Chrome isn't installed, so I searched for \"$queryOrUrl\" in your default browser."
            }
            return BridgeActionResult(true, true, true, msg)
        }

        return BridgeActionResult(
            invoked = false,
            verifiedCompleted = false,
            openedForUser = false,
            message = "No web browser is available on this device.",
            errorReason = "BROWSER_UNAVAILABLE"
        )
    }

    override fun openYouTubeSearchOrPlay(query: String, preferPlay: Boolean): BridgeActionResult {
        val ytInstalled = isPackageInstalled(PKG_YOUTUBE)
        if (ytInstalled) {
            if (preferPlay) {
                val mediaPlayIntent = Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                    setPackage(PKG_YOUTUBE)
                    putExtra(SearchManager.QUERY, query)
                    putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (tryStartActivity(mediaPlayIntent)) {
                    return BridgeActionResult(
                        invoked = true,
                        verifiedCompleted = true,
                        openedForUser = true,
                        message = "Opened YouTube to play \"$query\"."
                    )
                }
            }

            val searchIntent = Intent(Intent.ACTION_SEARCH).apply {
                setPackage(PKG_YOUTUBE)
                putExtra(SearchManager.QUERY, query)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStartActivity(searchIntent)) {
                return BridgeActionResult(
                    invoked = true,
                    verifiedCompleted = true,
                    openedForUser = true,
                    message = "Opened YouTube search for \"$query\"."
                )
            }
        }

        val encoded = URLEncoder.encode(query, "UTF-8")
        val webYt = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://www.youtube.com/results?search_query=$encoded")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (tryStartActivity(webYt)) {
            return BridgeActionResult(
                invoked = true,
                verifiedCompleted = true,
                openedForUser = true,
                message = "Opened YouTube results for \"$query\"."
            )
        }

        return BridgeActionResult(
            invoked = false,
            verifiedCompleted = false,
            openedForUser = false,
            message = "Couldn't open YouTube or a browser to search for \"$query\".",
            errorReason = "YOUTUBE_UNAVAILABLE"
        )
    }

    override fun openSettingsScreen(target: DeviceSettingTarget): BridgeActionResult {
        val (intent, explanation) = when (target) {
            DeviceSettingTarget.BLUETOOTH -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS) to
                "Android does not allow apps to toggle Bluetooth directly. I've opened Bluetooth settings for you."
            DeviceSettingTarget.WIFI -> {
                val wifiIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
                } else {
                    Intent(Settings.ACTION_WIFI_SETTINGS)
                }
                wifiIntent to "Android does not allow apps to change Wi-Fi directly. I've opened Internet settings for you."
            }
            DeviceSettingTarget.DARK_MODE -> Intent(Settings.ACTION_DISPLAY_SETTINGS) to
                "Android does not allow apps to change system dark mode directly. I've opened Display settings for you."
            DeviceSettingTarget.DISPLAY -> Intent(Settings.ACTION_DISPLAY_SETTINGS) to
                "Opened Display settings."
            DeviceSettingTarget.SOUND -> Intent(Settings.ACTION_SOUND_SETTINGS) to
                "Opened Sound settings."
            DeviceSettingTarget.LOCATION -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS) to
                "Opened Location settings."
            DeviceSettingTarget.BATTERY -> Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS) to
                "Opened Battery settings."
            DeviceSettingTarget.APPS -> Intent(Settings.ACTION_APPLICATION_SETTINGS) to
                "Opened Apps settings."
            DeviceSettingTarget.NOTIFICATIONS -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS) to
                "Opened Notification Access settings."
            DeviceSettingTarget.ACCESSIBILITY -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS) to
                "Opened Accessibility settings."
            DeviceSettingTarget.AIRPLANE -> Intent(Settings.ACTION_AIRPLANE_MODE_SETTINGS) to
                "Android does not allow apps to toggle Airplane mode directly. I've opened Airplane mode settings for you."
            DeviceSettingTarget.GENERAL -> Intent(Settings.ACTION_SETTINGS) to
                "Opened Android Settings."
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (tryStartActivity(intent)) {
            BridgeActionResult(
                invoked = true,
                verifiedCompleted = false,
                openedForUser = true,
                message = explanation
            )
        } else {
            BridgeActionResult(
                invoked = false,
                verifiedCompleted = false,
                openedForUser = false,
                message = "Couldn't open that Android settings screen.",
                errorReason = "SETTINGS_UNAVAILABLE"
            )
        }
    }

    override fun openCamera(videoMode: Boolean): BridgeActionResult {
        val action = if (videoMode) {
            MediaStore.INTENT_ACTION_VIDEO_CAMERA
        } else {
            MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA
        }
        val intent = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (tryStartActivity(intent)) {
            BridgeActionResult(
                invoked = true,
                verifiedCompleted = true,
                openedForUser = true,
                message = if (videoMode) "Opened the video camera." else "Opened the camera."
            )
        } else {
            BridgeActionResult(
                invoked = false,
                verifiedCompleted = false,
                openedForUser = false,
                message = "No camera app is available on this device.",
                errorReason = "CAMERA_UNAVAILABLE"
            )
        }
    }

    override fun setFlashlight(enable: Boolean?): BridgeActionResult {
        return deviceController.setFlashlight(enable).fold(
            onSuccess = { isOn ->
                BridgeActionResult(
                    invoked = true,
                    verifiedCompleted = true,
                    openedForUser = false,
                    message = if (isOn) "Turned on the flashlight." else "Turned off the flashlight."
                )
            },
            onFailure = { err ->
                BridgeActionResult(
                    invoked = false,
                    verifiedCompleted = false,
                    openedForUser = false,
                    message = err.message ?: "Flashlight isn't available on this device.",
                    errorReason = "FLASHLIGHT_UNAVAILABLE"
                )
            }
        )
    }

    override fun setMediaVolume(percent: Int): BridgeActionResult {
        return deviceController.applyMediaVolumePercent(percent).fold(
            onSuccess = { actual ->
                BridgeActionResult(true, true, false, "Set media volume to $actual%.")
            },
            onFailure = { err ->
                BridgeActionResult(false, false, false, err.message ?: "Could not change volume.", "AUDIO_ERROR")
            }
        )
    }

    override fun adjustMediaVolume(deltaPercent: Int): BridgeActionResult {
        return deviceController.stepMediaVolume(deltaPercent).fold(
            onSuccess = { actual ->
                BridgeActionResult(true, true, false, "Adjusted media volume to $actual%.")
            },
            onFailure = { err ->
                BridgeActionResult(false, false, false, err.message ?: "Could not adjust volume.", "AUDIO_ERROR")
            }
        )
    }

    override fun launchInstalledApp(packageName: String, appLabel: String): BridgeActionResult {
        return deviceController.launchApp(packageName).fold(
            onSuccess = {
                BridgeActionResult(true, true, true, "Opened $appLabel.")
            },
            onFailure = { err ->
                BridgeActionResult(
                    invoked = false,
                    verifiedCompleted = false,
                    openedForUser = false,
                    message = "$appLabel is not installed on your phone.",
                    errorReason = err.message ?: "APP_NOT_INSTALLED"
                )
            }
        )
    }

    override fun scheduleLocalReminder(id: Long, title: String, triggerAtMs: Long): BridgeActionResult {
        val ok = deviceController.scheduleLocalReminder(id, title, triggerAtMs)
        return BridgeActionResult(
            invoked = ok,
            verifiedCompleted = true,
            openedForUser = false,
            message = "Reminder set for \"$title\"."
        )
    }

    override fun getLiveNotifications(): List<LiveNotificationItem> = AegisPolicyCache.liveNotifications.value

    override fun captureScreenSnapshot(): ScreenSnapshot? =
        AegisAccessibilityService.captureCurrentScreen()

    private fun tryStartActivity(intent: Intent): Boolean {
        return try {
            context.startActivity(intent)
            true
        } catch (_: android.content.ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        } catch (_: Throwable) {
            false
        }
    }

    private fun normalizePhone(raw: String): String {
        val trimmed = raw.trim()
        val hasPlus = trimmed.startsWith("+")
        val digits = trimmed.filter { it.isDigit() }
        return if (hasPlus && digits.isNotEmpty()) "+$digits" else digits
    }

    private fun formatTime12Hour(hour24: Int, minute: Int): String {
        val h12 = if (hour24 % 12 == 0) 12 else hour24 % 12
        val suffix = if (hour24 >= 12) "PM" else "AM"
        return if (minute == 0) "$h12 $suffix" else String.format(Locale.US, "%d:%02d %s", h12, minute, suffix)
    }

    companion object {
        const val PKG_WHATSAPP = "com.whatsapp"
        const val PKG_WHATSAPP_BUSINESS = "com.whatsapp.w4b"
        const val PKG_GOOGLE_MAPS = "com.google.android.apps.maps"
        const val PKG_CHROME = "com.android.chrome"
        const val PKG_YOUTUBE = "com.google.android.youtube"
    }
}

object RelationAliases {
    private val map = mapOf(
        "mother" to listOf("mother", "mom", "mum", "mummy", "ma", "maa", "amma", "ammi"),
        "mom" to listOf("mom", "mother", "mum", "mummy", "ma", "maa", "amma", "ammi"),
        "mum" to listOf("mum", "mom", "mother", "mummy"),
        "father" to listOf("father", "dad", "daddy", "papa", "baba", "abba", "appa"),
        "dad" to listOf("dad", "father", "daddy", "papa", "baba"),
        "brother" to listOf("brother", "bro", "bhaiya"),
        "sister" to listOf("sister", "sis", "didi")
    )

    fun expand(raw: String): List<String> {
        val cleaned = raw
            .lowercase(Locale.US)
            .replace(Regex("^(?:my|the)\\s+"), "")
            .trim()
        return map[cleaned] ?: listOf(cleaned)
    }
}

object FuzzyMatcher {
    fun editDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val prev = IntArray(b.length + 1) { it }
        val curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(
                    curr[j - 1] + 1,
                    prev[j] + 1,
                    prev[j - 1] + cost
                )
            }
            for (j in 0..b.length) prev[j] = curr[j]
        }
        return prev[b.length]
    }

    fun containsFuzzyKeyword(tokens: List<String>, keywords: List<String>): Boolean {
        return tokens.any { token ->
            keywords.any { kw ->
                token == kw || (token.length >= 4 && kw.length >= 4 && editDistance(token, kw) <= 1) ||
                    (token.length >= 6 && kw.length >= 6 && editDistance(token, kw) <= 2)
            }
        }
    }
}
