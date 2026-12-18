package com.example.agent.tools

import com.example.engine.BridgeActionResult
import com.example.engine.DeviceSettingTarget
import com.example.engine.PendingClarification
import com.example.engine.PendingConfirmation
import com.example.engine.PermissionRequestKey
import com.example.engine.RealAndroidCapabilityBridge
import com.example.engine.RecoveryOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object DefaultAndroidTools {

    fun createRegistry(): ToolRegistry {
        return ToolRegistry().apply {
            registerAll(allTools())
        }
    }

    fun allTools(): List<AgentTool> = listOf(
        GetDeviceContextTool(),
        NavigateTool(),
        LookupContactsTool(),
        CallContactTool(),
        SendMessageTool(),
        SetAlarmTool(),
        SetTimerTool(),
        ManageRemindersTool(),
        CreateCalendarEventTool(),
        OpenWebTool(),
        OpenYouTubeTool(),
        OpenAppTool(),
        ListAppsTool(),
        DeviceControlTool(),
        ReadNotificationsTool(),
        ReadScreenTool(),
        ManageNotesTool(),
        ShareTextTool()
    )
}

private fun fromBridge(
    res: BridgeActionResult,
    recoveryOptions: List<RecoveryOption> = emptyList(),
    memoryUpdates: Map<String, String> = emptyMap(),
    data: Map<String, Any?> = emptyMap()
): ToolResult {
    return ToolResult(
        success = res.invoked,
        verifiedCompleted = res.verifiedCompleted,
        openedForUser = res.openedForUser,
        summary = res.message,
        data = data,
        errorCode = res.errorReason,
        recoveryOptions = recoveryOptions,
        memoryUpdates = memoryUpdates
    )
}

private class GetDeviceContextTool : AgentTool {
    override val name = "get_device_context"
    override val description = "Get current date, time, timezone, battery, volume, online status, and permissions."
    override val parametersJson = """{"type":"object","properties":{}}"""
    override val sensitivity = ToolSensitivity.READ_ONLY

    override fun statusMessage(args: Map<String, Any?>) = "Checking device status…"

    override suspend fun execute(args: Map<String, Any?>, ctx: ToolExecutionContext): ToolResult {
        val now = ctx.nowMs()
        val perms = ctx.bridge.getPermissions()
        val battery = ctx.bridge.getBatteryStatus()
        val vol = ctx.bridge.getCurrentVolumePercent()
        val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm (EEEE)", Locale.US)
        return ToolResult(
            success = true,
            verifiedCompleted = true,
            openedForUser = false,
            summary = "Time: ${dateFmt.format(Date(now))}, Battery: ${battery.levelPercent}%${if (battery.isCharging) " (charging)" else ""}, Volume: $vol%, Online: ${perms.isNetworkOnline}",
            data = mapOf(
                "local_time" to dateFmt.format(Date(now)),
                "timezone" to TimeZone.getDefault().id,
                "battery_percent" to battery.levelPercent,
                "is_charging" to battery.isCharging,
                "volume_percent" to vol,
                "is_online" to perms.isNetworkOnline,
                "has_contacts" to perms.hasContacts,
                "has_location" to perms.hasLocation,
                "has_notifications" to perms.hasNotificationListener,
                "has_accessibility" to perms.hasAccessibility
            )
        )
    }
}

private class NavigateTool : AgentTool {
    override val name = "navigate"
    override val description = "Open Maps directions to a place/address or search nearby places."
    override val parametersJson = """{"type":"object","properties":{"destination":{"type":"string","description":"Place, address, or nearby category"},"mode":{"type":"string","enum":["driving","walking","bicycling","transit"]},"nearby":{"type":"boolean","description":"True to search nearby places"}},"required":["destination"]}"""
    override val sensitivity = ToolSensitivity.SAFE_ACTION

    override fun statusMessage(args: Map<String, Any?>): String {
        val dest = args.argString("destination") ?: "destination"
        return if (args.argBoolean("nearby") == true) "Finding nearby $dest…" else "Opening Maps…"
    }

    override suspend fun execute(args: Map<String, Any?>, ctx: ToolExecutionContext): ToolResult {
        val dest = args.argString("destination")
            ?: return ToolResult(false, false, false, "Destination is required.", errorCode = "MISSING_DESTINATION")
        val nearby = args.argBoolean("nearby") == true
        val mode = args.argString("mode")
        val perms = ctx.bridge.getPermissions()

        if (nearby && !perms.hasLocation) {
            return ToolResult(
                success = false,
                verifiedCompleted = false,
                openedForUser = false,
                summary = "Location permission is required to find nearby $dest.",
                errorCode = "MISSING_LOCATION_PERMISSION",
                recoveryOptions = listOf(
                    RecoveryOption.RequestPermission(PermissionRequestKey.LOCATION, "Allow Location"),
                    RecoveryOption.RunAlternative(
                        label = "Search \"$dest\" in Maps anyway",
                        toolName = "navigate",
                        arguments = mapOf("destination" to dest, "nearby" to false)
                    )
                ),
                memoryUpdates = mapOf("last_destination" to dest)
            )
        }

        if (!perms.isNetworkOnline) {
            return ToolResult(
                success = false,
                verifiedCompleted = false,
                openedForUser = false,
                summary = "You appear to be offline. Live navigation to $dest needs an internet connection unless offline maps are saved.",
                errorCode = "OFFLINE",
                recoveryOptions = listOf(
                    RecoveryOption.OpenSettings(DeviceSettingTarget.WIFI, "Open Internet settings")
                ),
                memoryUpdates = mapOf("last_destination" to dest)
            )
        }

        val loc = if (perms.hasLocation) ctx.bridge.getLastKnownLocation() else null
        val res = if (nearby) {
            ctx.bridge.searchNearbyPlaces(dest, loc)
        } else {
            ctx.bridge.openMapsNavigation(dest, loc, mode)
        }
        return fromBridge(
            res = res,
            memoryUpdates = mapOf(
                "last_destination" to dest,
                "last_action_summary" to res.message
            )
        )
    }
}

private class LookupContactsTool : AgentTool {
    override val name = "lookup_contacts"
    override val description = "Search saved contacts by name or relation (e.g. mom, dad) to get phone numbers."
    override val parametersJson = """{"type":"object","properties":{"query":{"type":"string","description":"Name or relation"}},"required":["query"]}"""
    override val sensitivity = ToolSensitivity.READ_ONLY
    override val requiredPermissions = listOf(PermissionRequestKey.CONTACTS)

    override fun statusMessage(args: Map<String, Any?>) = "Looking up contacts…"

    override suspend fun execute(args: Map<String, Any?>, ctx: ToolExecutionContext): ToolResult {
        val query = args.argString("query")
            ?: return ToolResult(false, false, false, "Contact name is required.", errorCode = "MISSING_QUERY")
        val matches = ctx.bridge.lookupContacts(query)
        if (matches.isEmpty()) {
            return ToolResult(
                success = false,
                verifiedCompleted = false,
                openedForUser = false,
                summary = "No contact matching \"$query\" was found.",
                errorCode = "CONTACT_NOT_FOUND",
                data = mapOf("matches" to emptyList<Any>())
            )
        }
        val matchMaps = matches.map { mapOf("name" to it.name, "phone" to it.phoneNumber) }
        val mem = if (matches.size == 1) {
            mapOf(
                "last_contact_name" to matches.first().name,
                "last_contact_phone" to matches.first().phoneNumber
            )
        } else {
            emptyMap()
        }
        return ToolResult(
            success = true,
            verifiedCompleted = true,
            openedForUser = false,
            summary = "Found ${matches.size} contact(s) for \"$query\".",
            data = mapOf("matches" to matchMaps),
            memoryUpdates = mem
        )
    }
}

private class CallContactTool : AgentTool {
    override val name = "call_contact"
    override val description = "Open phone dialer for a phone number or contact name."
    override val parametersJson = """{"type":"object","properties":{"phone_number":{"type":"string","description":"Phone number to dial"},"name":{"type":"string","description":"Contact name"}},"required":["phone_number"]}"""
    override val sensitivity = ToolSensitivity.REQUIRES_CONFIRMATION

    override fun statusMessage(args: Map<String, Any?>) = "Opening Phone dialer…"

    override fun confirmationPrompt(args: Map<String, Any?>): PendingConfirmation? {
        val rawTarget = args.argString("phone_number") ?: args.argString("name") ?: return null
        val display = args.argString("name") ?: rawTarget
        return PendingConfirmation(
            toolName = name,
            arguments = args,
            title = "Call $display?",
            detail = "Phone: $rawTarget",
            confirmLabel = "Open Dialer"
        )
    }

    override suspend fun execute(args: Map<String, Any?>, ctx: ToolExecutionContext): ToolResult {
        val rawNumber = args.argString("phone_number")
        val rawName = args.argString("name")
        val query = rawNumber ?: rawName
            ?: return ToolResult(false, false, false, "Phone number or contact name is required.", errorCode = "MISSING_TARGET")

        val isDirectNumber = query.count { it.isDigit() } >= 3 && !query.any { it.isLetter() }
        val resolved = if (isDirectNumber) {
            com.example.engine.ContactMatch("dial", rawName ?: query, query)
        } else {
            if (!ctx.bridge.getPermissions().hasContacts) {
                return ToolResult(
                    success = false,
                    verifiedCompleted = false,
                    openedForUser = false,
                    summary = "Contacts permission is required to look up $query.",
                    errorCode = "MISSING_CONTACTS_PERMISSION",
                    recoveryOptions = listOf(
                        RecoveryOption.RequestPermission(PermissionRequestKey.CONTACTS, "Allow Contacts")
                    )
                )
            }
            val matches = ctx.bridge.lookupContacts(query)
            when (matches.size) {
                0 -> return ToolResult(
                    success = false,
                    verifiedCompleted = false,
                    openedForUser = false,
                    summary = "I couldn't find \"$query\" in your contacts.",
                    errorCode = "CONTACT_NOT_FOUND"
                )
                1 -> matches.first()
                else -> return ToolResult(
                    success = false,
                    verifiedCompleted = false,
                    openedForUser = false,
                    summary = "Multiple contacts match \"$query\". Please choose one.",
                    errorCode = "AMBIGUOUS_CONTACT",
                    pendingClarification = PendingClarification.ChooseContact(
                        originalToolName = name,
                        originalArguments = args,
                        query = query,
                        candidates = matches
                    )
                )
            }
        }

        val res = ctx.bridge.openPhoneDialer(resolved.phoneNumber, resolved.name)
        return fromBridge(
            res = res,
            memoryUpdates = mapOf(
                "last_contact_name" to resolved.name,
                "last_contact_phone" to resolved.phoneNumber,
                "last_action_summary" to res.message
            )
        )
    }
}

private class SendMessageTool : AgentTool {
    override val name = "send_message"
    override val description = "Compose a WhatsApp, SMS, or email message to a recipient."
    override val parametersJson = """{"type":"object","properties":{"channel":{"type":"string","enum":["whatsapp","sms","email"]},"recipient":{"type":"string","description":"Recipient name"},"target":{"type":"string","description":"Phone number or email address"},"message":{"type":"string","description":"Message body"},"subject":{"type":"string","description":"Email subject"}},"required":["channel","recipient","target","message"]}"""
    override val sensitivity = ToolSensitivity.REQUIRES_CONFIRMATION

    override fun statusMessage(args: Map<String, Any?>): String {
        val ch = args.argString("channel")?.lowercase(Locale.US) ?: "message"
        return "Preparing $ch…"
    }

    override fun confirmationPrompt(args: Map<String, Any?>): PendingConfirmation? {
        val channel = args.argString("channel")?.lowercase(Locale.US) ?: "whatsapp"
        val recipient = args.argString("recipient") ?: args.argString("target") ?: return null
        val target = args.argString("target") ?: ""
        val message = args.argString("message") ?: return null
        val chLabel = when (channel) {
            "whatsapp" -> "WhatsApp"
            "sms" -> "Messages"
            "email" -> "Email"
            else -> channel
        }
        return PendingConfirmation(
            toolName = name,
            arguments = args,
            title = "Send via $chLabel to $recipient?",
            detail = "“$message”${if (target.isNotBlank()) " ($target)" else ""}",
            confirmLabel = "Open $chLabel"
        )
    }

    override suspend fun execute(args: Map<String, Any?>, ctx: ToolExecutionContext): ToolResult {
        val channel = args.argString("channel")?.lowercase(Locale.US) ?: "whatsapp"
        val recipient = args.argString("recipient") ?: args.argString("target")
            ?: return ToolResult(false, false, false, "Recipient is required.", errorCode = "MISSING_RECIPIENT")
        val target = args.argString("target") ?: recipient
        val message = args.argString("message")
            ?: return ToolResult(false, false, false, "Message body is required.", errorCode = "MISSING_MESSAGE")
        val subject = args.argString("subject") ?: ""

        if (channel == "whatsapp" &&
            !ctx.bridge.isPackageInstalled(RealAndroidCapabilityBridge.PKG_WHATSAPP) &&
            !ctx.bridge.isPackageInstalled(RealAndroidCapabilityBridge.PKG_WHATSAPP_BUSINESS)
        ) {
            return ToolResult(
                success = false,
                verifiedCompleted = false,
                openedForUser = false,
                summary = "WhatsApp is not installed on this device.",
                errorCode = "WHATSAPP_NOT_INSTALLED",
                recoveryOptions = listOf(
                    RecoveryOption.RunAlternative(
                        label = "Send via SMS instead",
                        toolName = "send_message",
                        arguments = args + ("channel" to "sms")
                    )
                )
            )
        }

        if (channel == "email") {
            val res = ctx.bridge.openEmailCompose(target, subject, message)
            return fromBridge(
                res = res,
                memoryUpdates = mapOf(
                    "last_contact_name" to recipient,
                    "last_action_summary" to res.message
                )
            )
        }

        val isDirectNumber = target.count { it.isDigit() } >= 3 && !target.any { it.isLetter() }
        val resolvedPhone: String?
        val resolvedName: String
        if (isDirectNumber) {
            resolvedPhone = target
            resolvedName = recipient
        } else {
            if (!ctx.bridge.getPermissions().hasContacts) {
                return ToolResult(
                    success = false,
                    verifiedCompleted = false,
                    openedForUser = false,
                    summary = "Contacts permission is needed to find $recipient's phone number.",
                    errorCode = "MISSING_CONTACTS_PERMISSION",
                    recoveryOptions = listOf(
                        RecoveryOption.RequestPermission(PermissionRequestKey.CONTACTS, "Allow Contacts")
                    )
                )
            }
            val matches = ctx.bridge.lookupContacts(target)
            when (matches.size) {
                0 -> return ToolResult(
                    success = false,
                    verifiedCompleted = false,
                    openedForUser = false,
                    summary = "I couldn't find \"$target\" in your contacts.",
                    errorCode = "CONTACT_NOT_FOUND"
                )
                1 -> {
                    resolvedPhone = matches.first().phoneNumber
                    resolvedName = matches.first().name
                }
                else -> return ToolResult(
                    success = false,
                    verifiedCompleted = false,
                    openedForUser = false,
                    summary = "Multiple contacts match \"$target\". Please choose one.",
                    errorCode = "AMBIGUOUS_CONTACT",
                    pendingClarification = PendingClarification.ChooseContact(
                        originalToolName = name,
                        originalArguments = args,
                        query = target,
                        candidates = matches
                    )
                )
            }
        }

        val res = if (channel == "sms") {
            ctx.bridge.openSmsCompose(resolvedPhone, resolvedName, message)
        } else {
            ctx.bridge.openWhatsAppMessage(resolvedPhone, resolvedName, message)
        }

        return fromBridge(
            res = res,
            memoryUpdates = buildMap {
                put("last_contact_name", resolvedName)
                if (!resolvedPhone.isNullOrBlank()) put("last_contact_phone", resolvedPhone)
                put("last_action_summary", res.message)
            }
        )
    }
}

private class SetAlarmTool : AgentTool {
    override val name = "set_alarm"
    override val description = "Set an alarm in the Clock app."
    override val parametersJson = """{"type":"object","properties":{"hour_24":{"type":"integer","description":"Hour 0-23"},"minute":{"type":"integer","description":"Minute 0-59"},"label":{"type":"string","description":"Alarm label"}},"required":["hour_24","minute"]}"""
    override val sensitivity = ToolSensitivity.SAFE_ACTION

    override fun statusMessage(args: Map<String, Any?>) = "Setting alarm…"

    override suspend fun execute(args: Map<String, Any?>, ctx: ToolExecutionContext): ToolResult {
        val hour = args.argInt("hour_24")
            ?: return ToolResult(false, false, false, "Alarm hour is required.", errorCode = "MISSING_HOUR")
        val minute = args.argInt("minute") ?: 0
        val label = args.argString("label") ?: "Alarm"
        return fromBridge(ctx.bridge.setSystemAlarm(hour, minute, label))
    }
}

private class SetTimerTool : AgentTool {
    override val name = "set_timer"
    override val description = "Start a countdown timer in the Clock app."
    override val parametersJson = """{"type":"object","properties":{"seconds":{"type":"integer","description":"Duration in seconds"},"label":{"type":"string","description":"Timer label"}},"required":["seconds"]}"""
    override val sensitivity = ToolSensitivity.SAFE_ACTION

    override fun statusMessage(args: Map<String, Any?>) = "Starting timer…"

    override suspend fun execute(args: Map<String, Any?>, ctx: ToolExecutionContext): ToolResult {
        val seconds = args.argInt("seconds")?.takeIf { it > 0 }
            ?: return ToolResult(false, false, false, "Positive timer duration in seconds is required.", errorCode = "INVALID_DURATION")
        val label = args.argString("label") ?: "Timer"
        return fromBridge(ctx.bridge.setSystemTimer(seconds, label))
    }
}

private class ManageRemindersTool : AgentTool {
    override val name = "manage_reminders"
    override val description = "Create a local reminder or list active reminders."
    override val parametersJson = """{"type":"object","properties":{"action":{"type":"string","enum":["create","list"]},"title":{"type":"string","description":"Reminder text"},"delay_minutes":{"type":"integer","description":"Minutes from now"},"trigger_iso":{"type":"string","description":"ISO-8601 local date-time yyyy-MM-ddTHH:mm"}},"required":["action"]}"""
    override val sensitivity = ToolSensitivity.SAFE_ACTION

    override fun statusMessage(args: Map<String, Any?>): String =
        if (args.argString("action") == "list") "Checking reminders…" else "Saving reminder…"

    override suspend fun execute(args: Map<String, Any?>, ctx: ToolExecutionContext): ToolResult {
        val action = args.argString("action")?.lowercase(Locale.US) ?: "create"
        if (action == "list") {
            val active = ctx.onListReminders()
            val fmt = SimpleDateFormat("MMM d h:mm a", Locale.getDefault())
            val items = active.map { (title, ms) -> mapOf("title" to title, "time" to fmt.format(Date(ms))) }
            val summary = if (active.isEmpty()) {
                "You have no active reminders."
            } else {
                "Active reminders: " + items.joinToString("; ") { "${it["title"]} (${it["time"]})" }
            }
            return ToolResult(true, true, false, summary, data = mapOf("reminders" to items))
        }

        val title = args.argString("title")
            ?: return ToolResult(false, false, false, "Reminder title is required.", errorCode = "MISSING_TITLE")
        val now = ctx.nowMs()
        val delayMin = args.argInt("delay_minutes")
        val triggerIso = args.argString("trigger_iso")
        val triggerMs = when {
            delayMin != null && delayMin > 0 -> now + delayMin * 60_000L
            triggerIso != null -> parseIsoLocalTime(triggerIso) ?: (now + 3600_000L)
            else -> now + 3600_000L
        }

        val id = ctx.onPersistReminder(title, triggerMs)
        val sched = ctx.bridge.scheduleLocalReminder(id, title, triggerMs)
        val perms = ctx.bridge.getPermissions()
        val recovery = if (!perms.hasPostNotifications) {
            listOf(RecoveryOption.RequestPermission(PermissionRequestKey.POST_NOTIFICATIONS, "Enable Notifications"))
        } else {
            emptyList()
        }
        val fmt = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())
        return ToolResult(
            success = sched.invoked,
            verifiedCompleted = sched.verifiedCompleted,
            openedForUser = false,
            summary = "Reminder set: \"$title\" for ${fmt.format(Date(triggerMs))}.",
            recoveryOptions = recovery,
            memoryUpdates = mapOf("last_action_summary" to "Set reminder: $title")
        )
    }
}

private class CreateCalendarEventTool : AgentTool {
    override val name = "create_calendar_event"
    override val description = "Open Calendar pre-filled with a new event."
    override val parametersJson = """{"type":"object","properties":{"title":{"type":"string"},"start_iso":{"type":"string","description":"ISO-8601 yyyy-MM-ddTHH:mm"},"duration_minutes":{"type":"integer"},"location":{"type":"string"}},"required":["title"]}"""
    override val sensitivity = ToolSensitivity.SAFE_ACTION

    override fun statusMessage(args: Map<String, Any?>) = "Opening Calendar…"

    override suspend fun execute(args: Map<String, Any?>, ctx: ToolExecutionContext): ToolResult {
        val title = args.argString("title") ?: "New Event"
        val startMs = args.argString("start_iso")?.let { parseIsoLocalTime(it) }
            ?: (ctx.nowMs() + 3600_000L)
        val durationMin = (args.argInt("duration_minutes") ?: 60).coerceAtLeast(5)
        val endMs = startMs + durationMin * 60_000L
        val location = args.argString("location")
        return fromBridge(ctx.bridge.createCalendarEvent(title, startMs, endMs, location))
    }
}

private class OpenWebTool : AgentTool {
    override val name = "open_web"
    override val description = "Search the web or open a URL in Chrome/browser."
    override val parametersJson = """{"type":"object","properties":{"query_or_url":{"type":"string"},"is_url":{"type":"boolean"}},"required":["query_or_url"]}"""
    override val sensitivity = ToolSensitivity.SAFE_ACTION
    override val requiresNetwork = true

    override fun statusMessage(args: Map<String, Any?>) = "Opening browser…"

    override suspend fun execute(args: Map<String, Any?>, ctx: ToolExecutionContext): ToolResult {
        val query = args.argString("query_or_url")
            ?: return ToolResult(false, false, false, "Query or URL is required.", errorCode = "MISSING_QUERY")
        val isUrl = args.argBoolean("is_url")
            ?: (query.startsWith("http://") || query.startsWith("https://") ||
                (!query.contains(" ") && query.contains(".")))
        return fromBridge(
            res = ctx.bridge.openChromeSearchOrUrl(query, isUrl),
            memoryUpdates = mapOf("last_search_query" to query)
        )
    }
}

private class OpenYouTubeTool : AgentTool {
    override val name = "open_youtube"
    override val description = "Search or play music/videos on YouTube."
    override val parametersJson = """{"type":"object","properties":{"query":{"type":"string"},"play":{"type":"boolean","description":"True to auto-play"}},"required":["query"]}"""
    override val sensitivity = ToolSensitivity.SAFE_ACTION
    override val requiresNetwork = true

    override fun statusMessage(args: Map<String, Any?>) = "Opening YouTube…"

    override suspend fun execute(args: Map<String, Any?>, ctx: ToolExecutionContext): ToolResult {
        val query = args.argString("query") ?: "music"
        val play = args.argBoolean("play") ?: false
        return fromBridge(
            res = ctx.bridge.openYouTubeSearchOrPlay(query, play),
            memoryUpdates = mapOf("last_search_query" to query)
        )
    }
}

private class OpenAppTool : AgentTool {
    override val name = "open_app"
    override val description = "Launch an installed Android app by name."
    override val parametersJson = """{"type":"object","properties":{"app_name":{"type":"string"}},"required":["app_name"]}"""
    override val sensitivity = ToolSensitivity.SAFE_ACTION

    override fun statusMessage(args: Map<String, Any?>) =
        "Opening ${args.argString("app_name") ?: "app"}…"

    override suspend fun execute(args: Map<String, Any?>, ctx: ToolExecutionContext): ToolResult {
        val appName = args.argString("app_name")
            ?: return ToolResult(false, false, false, "App name is required.", errorCode = "MISSING_APP")
        val resolved = ctx.bridge.findInstalledAppByName(appName)
            ?: return ToolResult(
                success = false,
                verifiedCompleted = false,
                openedForUser = false,
                summary = "$appName is not installed on this phone.",
                errorCode = "APP_NOT_INSTALLED"
            )
        if (ctx.isProtectedPackage(resolved.packageName, resolved.label)) {
            return ToolResult(
                success = false,
                verifiedCompleted = false,
                openedForUser = false,
                summary = "${resolved.label} is a protected app, so I won't open or automate it automatically. Please open it directly.",
                errorCode = "PROTECTED_APP"
            )
        }
        return fromBridge(ctx.bridge.launchInstalledApp(resolved.packageName, resolved.label))
    }
}

private class ListAppsTool : AgentTool {
    override val name = "list_apps"
    override val description = "List installed launchable apps, optionally filtered by keyword."
    override val parametersJson = """{"type":"object","properties":{"filter":{"type":"string"}}}"""
    override val sensitivity = ToolSensitivity.READ_ONLY

    override fun statusMessage(args: Map<String, Any?>) = "Checking installed apps…"

    override suspend fun execute(args: Map<String, Any?>, ctx: ToolExecutionContext): ToolResult {
        val apps = ctx.bridge.listInstalledApps(args.argString("filter")).take(30)
        val names = apps.map { it.label }
        return ToolResult(
            success = true,
            verifiedCompleted = true,
            openedForUser = false,
            summary = if (names.isEmpty()) "No matching apps found." else "Found ${names.size} app(s): ${names.joinToString(", ")}.",
            data = mapOf("apps" to names)
        )
    }
}

private class DeviceControlTool : AgentTool {
    override val name = "device_control"
    override val description = "Control flashlight, media volume, camera, or open an Android settings screen."
    override val parametersJson = """{"type":"object","properties":{"action":{"type":"string","enum":["flashlight","volume","settings","camera"]},"enable":{"type":"boolean"},"volume_percent":{"type":"integer"},"volume_delta":{"type":"integer"},"setting_target":{"type":"string","enum":["bluetooth","wifi","dark_mode","display","sound","location","battery","apps","notifications","accessibility","airplane","general"]},"video":{"type":"boolean"}},"required":["action"]}"""
    override val sensitivity = ToolSensitivity.SAFE_ACTION

    override fun statusMessage(args: Map<String, Any?>): String = when (args.argString("action")) {
        "flashlight" -> "Updating flashlight…"
        "volume" -> "Adjusting volume…"
        "camera" -> "Opening Camera…"
        else -> "Opening settings…"
    }

    override suspend fun execute(args: Map<String, Any?>, ctx: ToolExecutionContext): ToolResult {
        return when (args.argString("action")?.lowercase(Locale.US)) {
            "flashlight" -> fromBridge(ctx.bridge.setFlashlight(args.argBoolean("enable")))
            "volume" -> {
                val pct = args.argInt("volume_percent")
                val delta = args.argInt("volume_delta")
                when {
                    pct != null -> fromBridge(ctx.bridge.setMediaVolume(pct))
                    delta != null -> fromBridge(ctx.bridge.adjustMediaVolume(delta))
                    else -> ToolResult(false, false, false, "Specify volume_percent or volume_delta.", errorCode = "MISSING_VOLUME")
                }
            }
            "camera" -> fromBridge(ctx.bridge.openCamera(args.argBoolean("video") == true))
            "settings" -> {
                val target = when (args.argString("setting_target")?.lowercase(Locale.US)) {
                    "bluetooth" -> DeviceSettingTarget.BLUETOOTH
                    "wifi", "wi-fi", "internet" -> DeviceSettingTarget.WIFI
                    "dark_mode", "dark" -> DeviceSettingTarget.DARK_MODE
                    "display" -> DeviceSettingTarget.DISPLAY
                    "sound" -> DeviceSettingTarget.SOUND
                    "location" -> DeviceSettingTarget.LOCATION
                    "battery" -> DeviceSettingTarget.BATTERY
                    "apps" -> DeviceSettingTarget.APPS
                    "notifications" -> DeviceSettingTarget.NOTIFICATIONS
                    "accessibility" -> DeviceSettingTarget.ACCESSIBILITY
                    "airplane" -> DeviceSettingTarget.AIRPLANE
                    else -> DeviceSettingTarget.GENERAL
                }
                fromBridge(ctx.bridge.openSettingsScreen(target))
            }
            else -> ToolResult(false, false, false, "Unsupported device_control action.", errorCode = "INVALID_ACTION")
        }
    }
}

private class ReadNotificationsTool : AgentTool {
    override val name = "read_notifications"
    override val description = "Read recent incoming notifications from permitted apps."
    override val parametersJson = """{"type":"object","properties":{"app_filter":{"type":"string"}}}"""
    override val sensitivity = ToolSensitivity.READ_ONLY
    override val scope = ToolTierScope.EXTENDED
    override val requiredPermissions = listOf(PermissionRequestKey.NOTIFICATION_LISTENER)

    override fun statusMessage(args: Map<String, Any?>) = "Checking notifications…"

    override suspend fun execute(args: Map<String, Any?>, ctx: ToolExecutionContext): ToolResult {
        val filter = args.argString("app_filter")?.lowercase(Locale.US)
        val items = ctx.bridge.getLiveNotifications()
            .filter { filter == null || it.appName.lowercase(Locale.US).contains(filter) }
            .take(8)
        val formatted = items.map { mapOf("app" to it.appName, "title" to it.title, "text" to it.text) }
        val summary = if (items.isEmpty()) {
            "You have no new notifications."
        } else {
            "${items.size} notification(s): " + items.take(4).joinToString("; ") { "${it.appName}: ${it.title} ${it.text}".trim() }
        }
        return ToolResult(true, true, false, summary, data = mapOf("notifications" to formatted))
    }
}

private class ReadScreenTool : AgentTool {
    override val name = "read_screen"
    override val description = "Read visible text on the current screen for permitted apps."
    override val parametersJson = """{"type":"object","properties":{}}"""
    override val sensitivity = ToolSensitivity.READ_ONLY
    override val scope = ToolTierScope.EXTENDED
    override val requiredPermissions = listOf(PermissionRequestKey.ACCESSIBILITY)

    override fun statusMessage(args: Map<String, Any?>) = "Reading current screen…"

    override suspend fun execute(args: Map<String, Any?>, ctx: ToolExecutionContext): ToolResult {
        val snap = ctx.bridge.captureScreenSnapshot()
            ?: return ToolResult(
                success = false,
                verifiedCompleted = false,
                openedForUser = false,
                summary = "No readable screen content is available right now (or the active app is protected).",
                errorCode = "NO_SCREEN_CONTENT"
            )
        return ToolResult(
            success = true,
            verifiedCompleted = true,
            openedForUser = false,
            summary = "Screen (${snap.appName}): ${snap.visibleSnippets.joinToString(" | ")}",
            data = mapOf("app" to snap.appName, "snippets" to snap.visibleSnippets)
        )
    }
}

private class ManageNotesTool : AgentTool {
    override val name = "manage_notes"
    override val description = "Save, list, or search encrypted local private notes."
    override val parametersJson = """{"type":"object","properties":{"action":{"type":"string","enum":["save","list","search"]},"title":{"type":"string"},"body":{"type":"string"},"query":{"type":"string"}},"required":["action"]}"""
    override val sensitivity = ToolSensitivity.SAFE_ACTION
    override val scope = ToolTierScope.EXTENDED

    override fun statusMessage(args: Map<String, Any?>) = "Accessing local notes…"

    override suspend fun execute(args: Map<String, Any?>, ctx: ToolExecutionContext): ToolResult {
        return when (args.argString("action")?.lowercase(Locale.US)) {
            "save" -> {
                val body = args.argString("body")
                    ?: return ToolResult(false, false, false, "Note text is required.", errorCode = "MISSING_BODY")
                val title = args.argString("title") ?: body.take(36)
                ctx.onSaveNote(title, body)
                ToolResult(true, true, false, "Saved note \"$title\" securely on this device.")
            }
            "list", "search" -> {
                val q = args.argString("query")
                val notes = ctx.onSearchNotes(q).take(10)
                val list = notes.map { mapOf("title" to it.first, "body" to it.second) }
                ToolResult(
                    success = true,
                    verifiedCompleted = true,
                    openedForUser = false,
                    summary = if (notes.isEmpty()) "No matching local notes found." else "Found ${notes.size} note(s).",
                    data = mapOf("notes" to list)
                )
            }
            else -> ToolResult(false, false, false, "Unknown notes action.", errorCode = "INVALID_ACTION")
        }
    }
}

private class ShareTextTool : AgentTool {
    override val name = "share_text"
    override val description = "Open Android share sheet to share text with another app."
    override val parametersJson = """{"type":"object","properties":{"text":{"type":"string"},"subject":{"type":"string"}},"required":["text"]}"""
    override val sensitivity = ToolSensitivity.REQUIRES_CONFIRMATION
    override val scope = ToolTierScope.EXTENDED

    override fun statusMessage(args: Map<String, Any?>) = "Opening share sheet…"

    override fun confirmationPrompt(args: Map<String, Any?>): PendingConfirmation? {
        val text = args.argString("text") ?: return null
        return PendingConfirmation(
            toolName = name,
            arguments = args,
            title = "Share text?",
            detail = "“${text.take(120)}”",
            confirmLabel = "Share"
        )
    }

    override suspend fun execute(args: Map<String, Any?>, ctx: ToolExecutionContext): ToolResult {
        val text = args.argString("text")
            ?: return ToolResult(false, false, false, "Text to share is required.", errorCode = "MISSING_TEXT")
        return fromBridge(ctx.bridge.shareText(text, args.argString("subject")))
    }
}

private fun parseIsoLocalTime(raw: String): Long? {
    val patterns = listOf("yyyy-MM-dd'T'HH:mm:ss", "yyyy-MM-dd'T'HH:mm", "yyyy-MM-dd HH:mm")
    for (pattern in patterns) {
        val parsed = runCatching {
            SimpleDateFormat(pattern, Locale.US).apply { isLenient = false }.parse(raw.trim())
        }.getOrNull()
        if (parsed != null) return parsed.time
    }
    return null
}
