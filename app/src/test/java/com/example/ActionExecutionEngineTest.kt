package com.example

import com.example.engine.ActionExecutionEngine
import com.example.engine.AndroidCapabilityBridge
import com.example.engine.AssistantAction
import com.example.engine.BridgeActionResult
import com.example.engine.ContactMatch
import com.example.engine.ConversationContext
import com.example.engine.DeviceLocation
import com.example.engine.DeviceSettingTarget
import com.example.engine.ExecutionStatus
import com.example.engine.PermissionRequestKey
import com.example.engine.PermissionSnapshot
import com.example.engine.RealAndroidCapabilityBridge
import com.example.engine.RecoveryOption
import com.example.system.InstalledAppInfo
import com.example.system.LiveNotificationItem
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * End-to-end deterministic verification of AegisVoice's NLU + ActionExecutionEngine
 * across all 11 critical reliability categories using a recording capability bridge.
 */
class ActionExecutionEngineTest {

    private class RecordingBridge(
        var permissionState: PermissionSnapshot = PermissionSnapshot(
            hasMic = true,
            hasContacts = true,
            hasLocation = true,
            hasCamera = true,
            hasPostNotifications = true,
            hasNotificationListener = true,
            hasAccessibility = false,
            isNetworkOnline = true
        ),
        var installedPackages: MutableSet<String> = mutableSetOf(
            RealAndroidCapabilityBridge.PKG_WHATSAPP,
            RealAndroidCapabilityBridge.PKG_GOOGLE_MAPS,
            RealAndroidCapabilityBridge.PKG_CHROME,
            RealAndroidCapabilityBridge.PKG_YOUTUBE,
            "com.instagram.android",
            "com.hdfc.banking"
        ),
        var installedApps: MutableList<InstalledAppInfo> = mutableListOf(
            InstalledAppInfo("com.whatsapp", "WhatsApp"),
            InstalledAppInfo("com.google.android.apps.maps", "Maps"),
            InstalledAppInfo("com.android.chrome", "Chrome"),
            InstalledAppInfo("com.google.android.youtube", "YouTube"),
            InstalledAppInfo("com.instagram.android", "Instagram"),
            InstalledAppInfo("com.hdfc.banking", "HDFC Bank")
        ),
        var contacts: MutableList<ContactMatch> = mutableListOf(
            ContactMatch("1", "Mom", "+919800000001"),
            ContactMatch("2", "Rahul Sharma", "+919800000002"),
            ContactMatch("3", "Friend Alex", "+919800000003")
        ),
        var notifications: MutableList<LiveNotificationItem> = mutableListOf(),
        var forceFailure: Boolean = false
    ) : AndroidCapabilityBridge {

        val calls = mutableListOf<String>()

        override fun getPermissions(): PermissionSnapshot = permissionState

        override fun isPackageInstalled(packageName: String): Boolean =
            installedPackages.contains(packageName)

        override fun findInstalledAppByName(query: String): InstalledAppInfo? {
            val q = query.lowercase()
            return installedApps.firstOrNull {
                it.label.lowercase() == q || it.label.lowercase().contains(q)
            }
        }

        override fun lookupContacts(query: String): List<ContactMatch> {
            val q = query.lowercase().trim()
            val aliases = when (q) {
                "mother", "my mother", "mom", "my mom", "mum" -> listOf("mom", "mother", "mum")
                "my friend", "friend" -> listOf("friend")
                else -> listOf(q)
            }
            return contacts.filter { c ->
                val name = c.name.lowercase()
                aliases.any { a -> name.contains(a) }
            }
        }

        override fun getLastKnownLocation(): DeviceLocation =
            DeviceLocation(19.0760, 72.8777, "Mumbai")

        override fun openMapsNavigation(destination: String, origin: DeviceLocation?): BridgeActionResult {
            calls.add("MAPS_NAV:$destination")
            if (forceFailure) {
                return BridgeActionResult(false, false, false, "Could not launch Maps.", "no_activity")
            }
            return BridgeActionResult(true, false, true, "Opening Google Maps navigation to $destination.")
        }

        override fun searchNearbyPlaces(placeQuery: String, location: DeviceLocation?): BridgeActionResult {
            calls.add("MAPS_NEARBY:$placeQuery")
            if (forceFailure) {
                return BridgeActionResult(false, false, false, "Could not launch Maps search.", "no_activity")
            }
            return BridgeActionResult(true, false, true, "Showing nearby $placeQuery in Google Maps.")
        }

        override fun openWhatsAppMessage(phoneNumber: String?, recipientName: String, message: String): BridgeActionResult {
            calls.add("WHATSAPP:$phoneNumber|$recipientName|$message")
            if (forceFailure) {
                return BridgeActionResult(false, false, false, "Could not open WhatsApp.", "no_activity")
            }
            return BridgeActionResult(true, false, true, "Opened WhatsApp chat with $recipientName pre-filled with \"$message\". Tap Send to deliver.")
        }

        override fun openSmsCompose(phoneNumber: String?, recipientName: String, message: String): BridgeActionResult {
            calls.add("SMS:$phoneNumber|$recipientName|$message")
            if (forceFailure) {
                return BridgeActionResult(false, false, false, "Could not open Messages.", "no_activity")
            }
            return BridgeActionResult(true, false, true, "Opened Messages for $recipientName with \"$message\". Tap Send to deliver.")
        }

        override fun openPhoneDialer(phoneNumber: String, recipientName: String): BridgeActionResult {
            calls.add("DIAL:$phoneNumber|$recipientName")
            if (forceFailure) {
                return BridgeActionResult(false, false, false, "Could not open Phone dialer.", "no_activity")
            }
            return BridgeActionResult(true, false, true, "Opened the phone dialer for $recipientName ($phoneNumber). Tap Call to start the call.")
        }

        override fun setSystemAlarm(hour24: Int, minute: Int, label: String): BridgeActionResult {
            calls.add("ALARM:$hour24:$minute|$label")
            if (forceFailure) {
                return BridgeActionResult(false, false, false, "Clock app unavailable.", "no_clock")
            }
            return BridgeActionResult(true, true, false, "Alarm set for $hour24:${minute.toString().padStart(2, '0')}.")
        }

        override fun setSystemTimer(seconds: Int, label: String): BridgeActionResult {
            calls.add("TIMER:$seconds|$label")
            return BridgeActionResult(true, true, false, "Timer started for $seconds seconds.")
        }

        override fun createCalendarEvent(title: String, startMs: Long, endMs: Long, location: String?): BridgeActionResult {
            calls.add("CALENDAR:$title")
            return BridgeActionResult(true, false, true, "Opened Calendar to create \"$title\".")
        }

        override fun openChromeSearchOrUrl(queryOrUrl: String, isDirectUrl: Boolean): BridgeActionResult {
            calls.add("CHROME:${if (isDirectUrl) "URL" else "SEARCH"}:$queryOrUrl")
            return BridgeActionResult(true, true, false, "Opened Chrome for $queryOrUrl.")
        }

        override fun openYouTubeSearchOrPlay(query: String, preferPlay: Boolean): BridgeActionResult {
            calls.add("YOUTUBE:${if (preferPlay) "PLAY" else "SEARCH"}:$query")
            return BridgeActionResult(true, true, false, "Opened YouTube for $query.")
        }

        override fun openSettingsScreen(target: DeviceSettingTarget): BridgeActionResult {
            calls.add("SETTINGS:${target.name}")
            return BridgeActionResult(
                invoked = true,
                verifiedCompleted = false,
                openedForUser = true,
                message = "Android doesn't allow apps to toggle ${target.name.lowercase()} silently, so I opened the settings screen for you."
            )
        }

        override fun openCamera(videoMode: Boolean): BridgeActionResult {
            calls.add("CAMERA:${if (videoMode) "VIDEO" else "PHOTO"}")
            return BridgeActionResult(true, false, true, "Opened Camera.")
        }

        override fun setFlashlight(enable: Boolean?): BridgeActionResult {
            calls.add("FLASHLIGHT:$enable")
            return BridgeActionResult(true, true, false, "Flashlight updated.")
        }

        override fun setMediaVolume(percent: Int): BridgeActionResult {
            calls.add("VOLUME_SET:$percent")
            return BridgeActionResult(true, true, false, "Volume set to $percent%.")
        }

        override fun adjustMediaVolume(deltaPercent: Int): BridgeActionResult {
            calls.add("VOLUME_DELTA:$deltaPercent")
            return BridgeActionResult(true, true, false, "Volume adjusted.")
        }

        override fun launchInstalledApp(packageName: String, appLabel: String): BridgeActionResult {
            calls.add("LAUNCH_APP:$packageName")
            return BridgeActionResult(true, true, false, "Opened $appLabel.")
        }

        override fun scheduleLocalReminder(id: Long, title: String, triggerAtMs: Long): BridgeActionResult {
            calls.add("REMINDER:$title")
            return BridgeActionResult(true, true, false, "Reminder scheduled.")
        }

        override fun getLiveNotifications(): List<LiveNotificationItem> = notifications
    }

    // -------------------------------------------------------------------------
    // 1. Different phrasings, casual language, and spelling mistakes
    // -------------------------------------------------------------------------
    @Test
    fun `varied phrasings and typos map to identical Maps navigation execution`() = runBlocking {
        val phrases = listOf(
            "Take me to Mumbai",
            "I want to go to Mumbai",
            "Navigate to Mumbai",
            "Open Maps and show me the route to Mumbai",
            "Drive me to Mumbai",
            "Open Maps and drive me to Mumbai",
            "driv me to mumbai"
        )
        for (phrase in phrases) {
            val bridge = RecordingBridge()
            val engine = ActionExecutionEngine(bridge)
            val outcome = engine.handleUserInput(phrase, ConversationContext())
            assertEquals("Failed for phrase: $phrase", ExecutionStatus.OPENED_FOR_USER, outcome.status)
            assertTrue(
                "Expected MAPS_NAV:Mumbai for \"$phrase\", got ${bridge.calls}",
                bridge.calls.any { it.equals("MAPS_NAV:Mumbai", ignoreCase = true) }
            )
        }
    }

    @Test
    fun `typos in alarms, WhatsApp, and nearby places still execute correctly`() = runBlocking {
        val bridge = RecordingBridge()
        val engine = ActionExecutionEngine(bridge)

        val alarmOutcome = engine.handleUserInput("set an alaram for 7 am", ConversationContext())
        assertEquals(ExecutionStatus.COMPLETED, alarmOutcome.status)
        assertTrue(bridge.calls.contains("ALARM:7:0|Alarm"))

        val hospitalOutcome = engine.handleUserInput("find nearest hospitl", ConversationContext())
        assertEquals(ExecutionStatus.OPENED_FOR_USER, hospitalOutcome.status)
        assertTrue(bridge.calls.any { it.startsWith("MAPS_NEARBY:") && it.contains("hospital", ignoreCase = true) })

        val waOutcome = engine.handleUserInput("wattsapp rahul saying I am outside", ConversationContext())
        assertEquals(ExecutionStatus.AWAITING_CONFIRMATION, waOutcome.status)
        val confirmed = engine.executeConfirmedAction(waOutcome.updatedContext)
        assertEquals(ExecutionStatus.OPENED_FOR_USER, confirmed.status)
        assertTrue(bridge.calls.any { it.startsWith("WHATSAPP:+919800000002|Rahul Sharma|") })
    }

    // -------------------------------------------------------------------------
    // 2. Voice transcript and typed command use the identical execution pathway
    // -------------------------------------------------------------------------
    @Test
    fun `voice and typed inputs produce identical deterministic execution`() = runBlocking {
        val typedBridge = RecordingBridge()
        val voiceBridge = RecordingBridge()
        val typedEngine = ActionExecutionEngine(typedBridge)
        val voiceEngine = ActionExecutionEngine(voiceBridge)

        val typedOut = typedEngine.handleUserInput("Open Chrome and search for the latest AI news", ConversationContext())
        val voiceOut = voiceEngine.handleUserInput("open chrome and search for the latest ai news", ConversationContext())

        assertEquals(typedOut.status, voiceOut.status)
        assertEquals(ExecutionStatus.COMPLETED, typedOut.status)
        assertEquals(typedBridge.calls.map { it.lowercase() }, voiceBridge.calls.map { it.lowercase() })
        assertTrue(typedBridge.calls.first().contains("latest AI news", ignoreCase = true))
    }

    // -------------------------------------------------------------------------
    // 3. Missing parameters prompt clearly and complete on follow-up
    // -------------------------------------------------------------------------
    @Test
    fun `missing parameters ask clarifying questions and complete on follow-up`() = runBlocking {
        val bridge = RecordingBridge()
        val engine = ActionExecutionEngine(bridge)

        // Missing alarm time
        val step1 = engine.handleUserInput("Set an alarm", ConversationContext())
        assertEquals(ExecutionStatus.NEEDS_CLARIFICATION, step1.status)
        assertNotNull(step1.pendingClarification)

        val step2 = engine.handleUserInput("7:30 AM", step1.updatedContext)
        assertEquals(ExecutionStatus.COMPLETED, step2.status)
        assertTrue(bridge.calls.contains("ALARM:7:30|Alarm"))

        // Missing call recipient
        val call1 = engine.handleUserInput("Call", ConversationContext())
        assertEquals(ExecutionStatus.NEEDS_CLARIFICATION, call1.status)

        val call2 = engine.handleUserInput("my mother", call1.updatedContext)
        assertEquals(ExecutionStatus.AWAITING_CONFIRMATION, call2.status)
        assertTrue(call2.message.contains("Mom"))

        val call3 = engine.executeConfirmedAction(call2.updatedContext)
        assertEquals(ExecutionStatus.OPENED_FOR_USER, call3.status)
        assertTrue(bridge.calls.contains("DIAL:+919800000001|Mom"))
    }

    // -------------------------------------------------------------------------
    // 4. Ambiguous contacts trigger disambiguation, then confirmation, then launch
    // -------------------------------------------------------------------------
    @Test
    fun `ambiguous contacts ask user to choose and execute chosen contact after confirmation`() = runBlocking {
        val bridge = RecordingBridge(
            contacts = mutableListOf(
                ContactMatch("10", "Rahul Sharma", "+919811111111"),
                ContactMatch("11", "Rahul Verma", "+919822222222")
            )
        )
        val engine = ActionExecutionEngine(bridge)

        val step1 = engine.handleUserInput("Send a WhatsApp message to Rahul saying I'll be late", ConversationContext())
        assertEquals(ExecutionStatus.NEEDS_CLARIFICATION, step1.status)
        assertTrue(step1.message.contains("Two contacts named", ignoreCase = true))

        // Select second contact naturally via text ("the second one")
        val step2 = engine.handleUserInput("the second one", step1.updatedContext)
        assertEquals(ExecutionStatus.AWAITING_CONFIRMATION, step2.status)
        assertTrue(step2.message.contains("Rahul Verma"))

        // Confirm execution
        val step3 = engine.handleUserInput("yes", step2.updatedContext)
        assertEquals(ExecutionStatus.OPENED_FOR_USER, step3.status)
        assertTrue(bridge.calls.any { it.contains("+919822222222") && it.contains("Rahul Verma") && it.contains("late") })
    }

    // -------------------------------------------------------------------------
    // 5. Missing permissions explain clearly and expose permission recovery action
    // -------------------------------------------------------------------------
    @Test
    fun `missing permissions fail honestly with recovery permission buttons`() = runBlocking {
        val bridge = RecordingBridge(
            permissionState = PermissionSnapshot(
                hasMic = true,
                hasContacts = false,
                hasLocation = false,
                hasCamera = false,
                hasPostNotifications = true,
                hasNotificationListener = false,
                isNetworkOnline = true
            )
        )
        val engine = ActionExecutionEngine(bridge)

        val locOut = engine.handleUserInput("Find the nearest petrol pump", ConversationContext())
        assertEquals(ExecutionStatus.FAILED, locOut.status)
        assertTrue(locOut.message.contains("Location permission", ignoreCase = true))
        assertTrue(locOut.recoveryOptions.any {
            it is RecoveryOption.RequestPermission && it.permission == PermissionRequestKey.LOCATION
        })

        val contactOut = engine.handleUserInput("Call my mother", ConversationContext())
        assertEquals(ExecutionStatus.FAILED, contactOut.status)
        assertTrue(contactOut.message.contains("Contacts permission", ignoreCase = true))
        assertTrue(contactOut.recoveryOptions.any {
            it is RecoveryOption.RequestPermission && it.permission == PermissionRequestKey.CONTACTS
        })

        val notifOut = engine.handleUserInput("Read my notifications", ConversationContext())
        assertEquals(ExecutionStatus.FAILED, notifOut.status)
        assertTrue(notifOut.recoveryOptions.any {
            it is RecoveryOption.RequestPermission && it.permission == PermissionRequestKey.NOTIFICATION_LISTENER
        })
    }

    // -------------------------------------------------------------------------
    // 6. Uninstalled apps report clearly and offer alternatives (WhatsApp -> SMS)
    // -------------------------------------------------------------------------
    @Test
    fun `uninstalled WhatsApp offers SMS alternative that executes cleanly`() = runBlocking {
        val bridge = RecordingBridge(
            installedPackages = mutableSetOf(RealAndroidCapabilityBridge.PKG_GOOGLE_MAPS)
        )
        val engine = ActionExecutionEngine(bridge)

        val outcome = engine.handleUserInput(
            "Send a WhatsApp message to Rahul saying I'll be late",
            ConversationContext()
        )
        assertEquals(ExecutionStatus.FAILED, outcome.status)
        assertTrue(outcome.message.contains("WhatsApp is not installed", ignoreCase = true))

        val smsRecovery = outcome.recoveryOptions.filterIsInstance<RecoveryOption.RunAlternative>().firstOrNull()
        assertNotNull("Expected SMS alternative recovery option", smsRecovery)

        val smsConfirm = engine.executeDirectAction(smsRecovery!!.action, outcome.updatedContext)
        assertEquals(ExecutionStatus.AWAITING_CONFIRMATION, smsConfirm.status)

        val smsSent = engine.executeConfirmedAction(smsConfirm.updatedContext)
        assertEquals(ExecutionStatus.OPENED_FOR_USER, smsSent.status)
        assertTrue(bridge.calls.any { it.startsWith("SMS:+919800000002|Rahul Sharma|") })
    }

    // -------------------------------------------------------------------------
    // 7. Network failures fail gracefully with Internet Settings recovery
    // -------------------------------------------------------------------------
    @Test
    fun `offline network fails honestly for online actions with settings recovery`() = runBlocking {
        val bridge = RecordingBridge(
            permissionState = PermissionSnapshot(
                hasMic = true,
                hasContacts = true,
                hasLocation = true,
                hasPostNotifications = true,
                isNetworkOnline = false
            )
        )
        val engine = ActionExecutionEngine(bridge)

        val chromeOut = engine.handleUserInput("Open Chrome and search for the latest AI news", ConversationContext())
        assertEquals(ExecutionStatus.FAILED, chromeOut.status)
        assertTrue(chromeOut.message.contains("offline", ignoreCase = true))
        assertTrue(chromeOut.recoveryOptions.any { it is RecoveryOption.OpenSettings })

        val ytOut = engine.handleUserInput("Open YouTube and play my favourite music", ConversationContext())
        assertEquals(ExecutionStatus.FAILED, ytOut.status)
        assertTrue(ytOut.message.contains("offline", ignoreCase = true))

        val mapsOut = engine.handleUserInput("Navigate me to the nearest hospital", ConversationContext())
        assertEquals(ExecutionStatus.FAILED, mapsOut.status)
        assertTrue(mapsOut.message.contains("offline", ignoreCase = true))
    }

    // -------------------------------------------------------------------------
    // 8. Unsupported Android settings open Settings honestly (never fake silent toggle)
    // -------------------------------------------------------------------------
    @Test
    fun `Bluetooth, Wi-Fi, and Dark Mode open exact Android settings screens honestly`() = runBlocking {
        val bridge = RecordingBridge()
        val engine = ActionExecutionEngine(bridge)

        val bt = engine.handleUserInput("Turn on Bluetooth", ConversationContext())
        assertEquals(ExecutionStatus.OPENED_FOR_USER, bt.status)
        assertTrue(bridge.calls.contains("SETTINGS:BLUETOOTH"))

        val dark = engine.handleUserInput("Open settings and turn on dark mode", ConversationContext())
        assertEquals(ExecutionStatus.OPENED_FOR_USER, dark.status)
        assertTrue(bridge.calls.contains("SETTINGS:DARK_MODE"))

        val wifi = engine.handleUserInput("Turn off Wi-Fi", ConversationContext())
        assertEquals(ExecutionStatus.OPENED_FOR_USER, wifi.status)
        assertTrue(bridge.calls.contains("SETTINGS:WIFI"))
    }

    // -------------------------------------------------------------------------
    // 9. Multi-step and compound everyday commands
    // -------------------------------------------------------------------------
    @Test
    fun `compound and multi-step commands execute all steps accurately`() = runBlocking {
        val bridge = RecordingBridge()
        var savedReminderTitle: String? = null
        val engine = ActionExecutionEngine(
            bridge = bridge,
            onPersistReminder = { title, _ ->
                savedReminderTitle = title
                42L
            }
        )

        // Compound 2-step command
        val multi = engine.handleUserInput("Set an alarm for 7 AM and turn on Bluetooth", ConversationContext())
        assertTrue(bridge.calls.contains("ALARM:7:0|Alarm"))
        assertTrue(bridge.calls.contains("SETTINGS:BLUETOOTH"))
        assertEquals(ExecutionStatus.OPENED_FOR_USER, multi.status)

        // YouTube compound command
        val yt = engine.handleUserInput("Open YouTube and play my favourite music", ConversationContext())
        assertEquals(ExecutionStatus.COMPLETED, yt.status)
        assertTrue(bridge.calls.any { it.startsWith("YOUTUBE:PLAY:") })

        // WhatsApp compound command
        val wa = engine.handleUserInput("Open WhatsApp and send my friend a message saying hi", ConversationContext())
        assertEquals(ExecutionStatus.AWAITING_CONFIRMATION, wa.status)
        val waConfirmed = engine.executeConfirmedAction(wa.updatedContext)
        assertEquals(ExecutionStatus.OPENED_FOR_USER, waConfirmed.status)
        assertTrue(bridge.calls.any { it.startsWith("WHATSAPP:+919800000003|Friend Alex|hi") })

        // Reminder with time
        val rem = engine.handleUserInput("Remind me to take my medicine at 9 PM", ConversationContext())
        assertEquals(ExecutionStatus.COMPLETED, rem.status)
        assertEquals("Take my medicine", savedReminderTitle)
        assertTrue(bridge.calls.contains("REMINDER:Take my medicine"))
    }

    // -------------------------------------------------------------------------
    // 10. Conversational context & follow-up commands
    // -------------------------------------------------------------------------
    @Test
    fun `conversational follow-ups remember previous place results and previous contact`() = runBlocking {
        val bridge = RecordingBridge()
        val engine = ActionExecutionEngine(bridge)

        // Follow-up A: Nearby places -> Navigate to the second one
        val near = engine.handleUserInput("Find a good restaurant nearby", ConversationContext())
        assertEquals(ExecutionStatus.OPENED_FOR_USER, near.status)
        assertTrue(near.updatedContext.lastNearbyResults.size >= 2)

        val navSecond = engine.handleUserInput("Navigate to the second one", near.updatedContext)
        assertEquals(ExecutionStatus.OPENED_FOR_USER, navSecond.status)
        assertTrue(bridge.calls.any { it.startsWith("MAPS_NAV:") && it.contains("restaurant", ignoreCase = true) })

        // Follow-up B: Message Rahul -> Tell him I'll reach in 10 minutes -> Confirm
        val msgStart = engine.handleUserInput("Message Rahul", ConversationContext())
        assertEquals(ExecutionStatus.NEEDS_CLARIFICATION, msgStart.status)

        val msgBody = engine.handleUserInput("Tell him I'll reach in 10 minutes", msgStart.updatedContext)
        assertEquals(ExecutionStatus.AWAITING_CONFIRMATION, msgBody.status)
        assertTrue(msgBody.message.contains("I'll reach in 10 minutes"))

        val msgDone = engine.executeConfirmedAction(msgBody.updatedContext)
        assertEquals(ExecutionStatus.OPENED_FOR_USER, msgDone.status)
        assertTrue(bridge.calls.any { it == "WHATSAPP:+919800000002|Rahul Sharma|I'll reach in 10 minutes" })
    }

    // -------------------------------------------------------------------------
    // 11. Failed actions, cancellation, and protected banking app safety
    // -------------------------------------------------------------------------
    @Test
    fun `failed bridge execution, pending cancellation, and protected banking apps are handled safely`() = runBlocking {
        // Bridge failure
        val failingBridge = RecordingBridge(forceFailure = true)
        val failEngine = ActionExecutionEngine(failingBridge)
        val failOut = failEngine.handleUserInput("Navigate to Mumbai", ConversationContext())
        assertEquals(ExecutionStatus.FAILED, failOut.status)

        // Pending confirmation cancellation
        val bridge = RecordingBridge()
        val engine = ActionExecutionEngine(bridge)
        val pending = engine.handleUserInput("Call my mother", ConversationContext())
        assertEquals(ExecutionStatus.AWAITING_CONFIRMATION, pending.status)
        val canceled = engine.handleUserInput("cancel", pending.updatedContext)
        assertEquals(ExecutionStatus.COMPLETED, canceled.status)
        assertTrue(canceled.message.contains("canceled", ignoreCase = true))
        assertTrue(bridge.calls.none { it.startsWith("DIAL:") })

        // Protected banking app is blocked
        val bankOut = engine.handleUserInput("Open HDFC Bank", ConversationContext())
        assertEquals(ExecutionStatus.FAILED, bankOut.status)
        assertTrue(bankOut.message.contains("protected", ignoreCase = true))
        assertTrue(bridge.calls.none { it.contains("hdfc") })
    }
}
