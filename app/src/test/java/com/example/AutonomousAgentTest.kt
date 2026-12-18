package com.example

import com.example.agent.AutonomousAgent
import com.example.agent.ToolCallFallbackParser
import com.example.agent.memory.InMemoryConversationMemoryStore
import com.example.agent.tools.DefaultAndroidTools
import com.example.agent.tools.ToolExecutionContext
import com.example.ai.ContextWindowFullException
import com.example.ai.LlmHistoryMessage
import com.example.ai.LlmResponse
import com.example.ai.LlmToolCall
import com.example.ai.LlmToolDefinition
import com.example.ai.LlmToolResponse
import com.example.ai.LocalLlmRuntime
import com.example.ai.LocalLlmSession
import com.example.ai.LocalModelSpec
import com.example.ai.ModelCatalog
import com.example.data.ProtectedAppClassifier
import com.example.engine.AndroidCapabilityBridge
import com.example.engine.BatterySnapshot
import com.example.engine.BridgeActionResult
import com.example.engine.ContactMatch
import com.example.engine.DeviceLocation
import com.example.engine.DeviceSettingTarget
import com.example.engine.ExecutionStatus
import com.example.engine.PermissionRequestKey
import com.example.engine.PermissionSnapshot
import com.example.engine.RealAndroidCapabilityBridge
import com.example.engine.RecoveryOption
import com.example.system.InstalledAppInfo
import com.example.system.LiveNotificationItem
import com.example.system.ScreenSnapshot
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AutonomousAgentTest {

    private class RecordingBridge(
        var permissionState: PermissionSnapshot = PermissionSnapshot(
            hasMic = true,
            hasContacts = true,
            hasLocation = true,
            hasCamera = true,
            hasPostNotifications = true,
            hasNotificationListener = true,
            hasAccessibility = true,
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
            InstalledAppInfo("com.android.youtube", "YouTube"),
            InstalledAppInfo("com.instagram.android", "Instagram"),
            InstalledAppInfo("com.hdfc.banking", "HDFC Bank")
        ),
        var contacts: MutableList<ContactMatch> = mutableListOf(
            ContactMatch("1", "Mom", "+919800000001"),
            ContactMatch("2", "Rahul Sharma", "+919800000002"),
            ContactMatch("3", "Rahul Verma", "+919800000003")
        ),
        var notifications: MutableList<LiveNotificationItem> = mutableListOf(),
        var screenSnapshot: ScreenSnapshot? = null
    ) : AndroidCapabilityBridge {
        val calls = mutableListOf<String>()

        override fun getPermissions(): PermissionSnapshot = permissionState
        override fun isPackageInstalled(packageName: String): Boolean = installedPackages.contains(packageName)
        override fun findInstalledAppByName(query: String): InstalledAppInfo? =
            installedApps.firstOrNull { it.label.equals(query, ignoreCase = true) || it.label.lowercase().contains(query.lowercase()) }
        override fun listInstalledApps(filter: String?): List<InstalledAppInfo> =
            if (filter.isNullOrBlank()) installedApps else installedApps.filter { it.label.contains(filter, ignoreCase = true) }
        override fun lookupContacts(query: String): List<ContactMatch> {
            val q = query.lowercase()
            return contacts.filter { it.name.lowercase().contains(q) }
        }
        override fun getLastKnownLocation(): DeviceLocation = DeviceLocation(19.0760, 72.8777, "Mumbai")
        override fun getBatteryStatus(): BatterySnapshot = BatterySnapshot(82, false)
        override fun getCurrentVolumePercent(): Int = 60
        override fun openMapsNavigation(destination: String, origin: DeviceLocation?, mode: String?): BridgeActionResult {
            calls.add("MAPS_NAV:$destination:${mode ?: "default"}")
            return BridgeActionResult(true, true, true, "Opening Google Maps navigation to $destination.")
        }
        override fun searchNearbyPlaces(placeQuery: String, location: DeviceLocation?): BridgeActionResult {
            calls.add("MAPS_NEARBY:$placeQuery")
            return BridgeActionResult(true, true, true, "Opened Maps showing nearby $placeQuery.")
        }
        override fun openWhatsAppMessage(phoneNumber: String?, recipientName: String, message: String): BridgeActionResult {
            calls.add("WHATSAPP:$phoneNumber|$recipientName|$message")
            return BridgeActionResult(true, false, true, "Opened WhatsApp chat with $recipientName.")
        }
        override fun openSmsCompose(phoneNumber: String?, recipientName: String, message: String): BridgeActionResult {
            calls.add("SMS:$phoneNumber|$recipientName|$message")
            return BridgeActionResult(true, false, true, "Opened Messages to $recipientName.")
        }
        override fun openEmailCompose(to: String, subject: String, body: String): BridgeActionResult {
            calls.add("EMAIL:$to|$subject|$body")
            return BridgeActionResult(true, false, true, "Opened Email to $to.")
        }
        override fun shareText(text: String, subject: String?): BridgeActionResult {
            calls.add("SHARE:$text")
            return BridgeActionResult(true, false, true, "Opened share sheet.")
        }
        override fun openPhoneDialer(phoneNumber: String, recipientName: String): BridgeActionResult {
            calls.add("DIAL:$phoneNumber|$recipientName")
            return BridgeActionResult(true, false, true, "Opened dialer for $recipientName.")
        }
        override fun setSystemAlarm(hour24: Int, minute: Int, label: String): BridgeActionResult {
            calls.add("ALARM:$hour24:$minute|$label")
            return BridgeActionResult(true, true, false, "Set alarm for $hour24:$minute.")
        }
        override fun setSystemTimer(seconds: Int, label: String): BridgeActionResult {
            calls.add("TIMER:$seconds|$label")
            return BridgeActionResult(true, true, false, "Started timer.")
        }
        override fun createCalendarEvent(title: String, startMs: Long, endMs: Long, location: String?): BridgeActionResult {
            calls.add("CALENDAR:$title")
            return BridgeActionResult(true, false, true, "Opened Calendar.")
        }
        override fun openChromeSearchOrUrl(queryOrUrl: String, isDirectUrl: Boolean): BridgeActionResult {
            calls.add("CHROME:$queryOrUrl")
            return BridgeActionResult(true, true, true, "Opened Chrome.")
        }
        override fun openYouTubeSearchOrPlay(query: String, preferPlay: Boolean): BridgeActionResult {
            calls.add("YOUTUBE:$query|$preferPlay")
            return BridgeActionResult(true, true, true, "Opened YouTube.")
        }
        override fun openSettingsScreen(target: DeviceSettingTarget): BridgeActionResult {
            calls.add("SETTINGS:${target.name}")
            return BridgeActionResult(true, false, true, "Opened settings.")
        }
        override fun openCamera(videoMode: Boolean): BridgeActionResult {
            calls.add("CAMERA:$videoMode")
            return BridgeActionResult(true, true, true, "Opened Camera.")
        }
        override fun setFlashlight(enable: Boolean?): BridgeActionResult {
            calls.add("FLASHLIGHT:$enable")
            return BridgeActionResult(true, true, false, "Flashlight updated.")
        }
        override fun setMediaVolume(percent: Int): BridgeActionResult {
            calls.add("VOLUME:$percent")
            return BridgeActionResult(true, true, false, "Volume set to $percent%.")
        }
        override fun adjustMediaVolume(deltaPercent: Int): BridgeActionResult {
            calls.add("VOLUME_DELTA:$deltaPercent")
            return BridgeActionResult(true, true, false, "Volume adjusted.")
        }
        override fun launchInstalledApp(packageName: String, appLabel: String): BridgeActionResult {
            calls.add("LAUNCH_APP:$packageName")
            return BridgeActionResult(true, true, true, "Opened $appLabel.")
        }
        override fun scheduleLocalReminder(id: Long, title: String, triggerAtMs: Long): BridgeActionResult {
            calls.add("REMINDER:$title")
            return BridgeActionResult(true, true, false, "Reminder scheduled.")
        }
        override fun getLiveNotifications(): List<LiveNotificationItem> = notifications
        override fun captureScreenSnapshot(): ScreenSnapshot? = screenSnapshot
    }

    private class ScriptedRuntime(
        private val loaded: Boolean = true,
        private val script: (callIndex: Int, input: String, toolResponses: List<LlmToolResponse>?) -> LlmResponse
    ) : LocalLlmRuntime {
        var sessionCount = 0
        var lastToolResponses: List<LlmToolResponse> = emptyList()
        private var turnCounter = 0

        override val isLoaded: Boolean get() = loaded
        override val loadedModelId: String? get() = if (loaded) "test_model" else null
        override val activeBackendLabel: String? get() = if (loaded) "CPU" else null

        override suspend fun loadModel(spec: LocalModelSpec, modelFilePath: String, preferCpuOnly: Boolean) = Unit
        override fun unload() = Unit
        override fun close() = Unit

        override suspend fun createSession(
            systemInstruction: String,
            tools: List<LlmToolDefinition>,
            initialHistory: List<LlmHistoryMessage>,
            maxOutputTokens: Int
        ): LocalLlmSession {
            sessionCount++
            return object : LocalLlmSession {
                override suspend fun sendUserMessage(text: String, enableThinking: Boolean): LlmResponse {
                    return script(turnCounter++, text, null)
                }
                override suspend fun sendToolResponses(responses: List<LlmToolResponse>, enableThinking: Boolean): LlmResponse {
                    lastToolResponses = responses
                    return script(turnCounter++, "", responses)
                }
                override fun cancelCurrent() = Unit
                override fun close() = Unit
            }
        }
    }

    private fun makeAgent(
        runtime: LocalLlmRuntime,
        bridge: RecordingBridge = RecordingBridge(),
        memory: InMemoryConversationMemoryStore = InMemoryConversationMemoryStore(),
        privacyLockdown: () -> Boolean = { false }
    ): AutonomousAgent {
        val ctx = ToolExecutionContext(
            bridge = bridge,
            onPersistReminder = { _, _ -> 101L },
            onListReminders = { emptyList() },
            onSaveNote = { _, _ -> },
            onSearchNotes = { emptyList() },
            isProtectedPackage = { pkg, lbl -> ProtectedAppClassifier.isSensitiveApp(pkg, lbl) }
        )
        return AutonomousAgent(
            runtime = runtime,
            registry = DefaultAndroidTools.createRegistry(),
            memory = memory,
            execContext = ctx,
            isPrivacyLockdown = privacyLockdown
        )
    }

    @Test
    fun `unloaded model returns honest setup needed status without faking execution`() = runBlocking {
        val bridge = RecordingBridge()
        val agent = makeAgent(ScriptedRuntime(loaded = false) { _, _, _ -> LlmResponse("unused") }, bridge)
        val out = agent.handleUserMessage("Take me to Mumbai")
        assertEquals(ExecutionStatus.FAILED, out.status)
        assertTrue(out.recoveryOptions.any { it is RecoveryOption.DownloadModel })
        assertTrue(bridge.calls.isEmpty())
    }

    @Test
    fun `multi-step plan-act-observe loop looks up contact pauses for confirmation and executes on confirm`() = runBlocking {
        val bridge = RecordingBridge()
        val memory = InMemoryConversationMemoryStore()
        val runtime = ScriptedRuntime { idx, _, responses ->
            when (idx) {
                0 -> LlmResponse("", listOf(LlmToolCall("lookup_contacts", mapOf("query" to "Mom"))))
                1 -> {
                    assertTrue(responses!!.first().responseJson.contains("+919800000001"))
                    LlmResponse(
                        "",
                        listOf(
                            LlmToolCall(
                                "send_message",
                                mapOf(
                                    "channel" to "whatsapp",
                                    "recipient" to "Mom",
                                    "target" to "+919800000001",
                                    "message" to "I reached safely"
                                )
                            )
                        )
                    )
                }
                else -> LlmResponse("I opened WhatsApp with your message to Mom ready to send.")
            }
        }
        val agent = makeAgent(runtime, bridge, memory)

        val step1 = agent.handleUserMessage("Tell my mother I reached safely")
        assertEquals(ExecutionStatus.AWAITING_CONFIRMATION, step1.status)
        assertNotNull(step1.pendingConfirmation)
        assertTrue(bridge.calls.isEmpty())

        val step2 = agent.confirmPending()
        assertEquals(ExecutionStatus.OPENED_FOR_USER, step2.status)
        assertTrue(bridge.calls.contains("WHATSAPP:+919800000001|Mom|I reached safely"))
        assertEquals("Mom", memory.getFacts()["last_contact_name"])
        assertEquals("send_message", memory.getFacts()["last_tool_name"])
    }

    @Test
    fun `canceling pending sensitive tool resets session and never executes bridge call`() = runBlocking {
        val bridge = RecordingBridge()
        val runtime = ScriptedRuntime { idx, _, _ ->
            if (idx == 0) {
                LlmResponse("", listOf(LlmToolCall("call_contact", mapOf("phone_number" to "+919800000001", "name" to "Mom"))))
            } else {
                LlmResponse("Done")
            }
        }
        val agent = makeAgent(runtime, bridge)
        val pending = agent.handleUserMessage("Call Mom")
        assertEquals(ExecutionStatus.AWAITING_CONFIRMATION, pending.status)

        val canceled = agent.handleUserMessage("cancel")
        assertEquals(ExecutionStatus.COMPLETED, canceled.status)
        assertTrue(canceled.message.contains("canceled", ignoreCase = true))
        assertTrue(bridge.calls.isEmpty())
    }

    @Test
    fun `autonomous recovery switches to SMS when WhatsApp is not installed`() = runBlocking {
        val bridge = RecordingBridge(
            installedPackages = mutableSetOf(RealAndroidCapabilityBridge.PKG_GOOGLE_MAPS)
        )
        val runtime = ScriptedRuntime { idx, _, responses ->
            when (idx) {
                0 -> LlmResponse(
                    "",
                    listOf(
                        LlmToolCall(
                            "send_message",
                            mapOf(
                                "channel" to "whatsapp",
                                "recipient" to "Mom",
                                "target" to "+919800000001",
                                "message" to "On my way"
                            )
                        )
                    )
                )
                1 -> {
                    assertTrue(responses!!.first().responseJson.contains("WHATSAPP_NOT_INSTALLED"))
                    LlmResponse(
                        "",
                        listOf(
                            LlmToolCall(
                                "send_message",
                                mapOf(
                                    "channel" to "sms",
                                    "recipient" to "Mom",
                                    "target" to "+919800000001",
                                    "message" to "On my way"
                                )
                            )
                        )
                    )
                }
                else -> LlmResponse("WhatsApp isn't installed, so I opened SMS instead.")
            }
        }
        val agent = makeAgent(runtime, bridge)
        val waConfirm = agent.handleUserMessage("WhatsApp Mom On my way")
        assertEquals(ExecutionStatus.AWAITING_CONFIRMATION, waConfirm.status)

        val smsConfirm = agent.confirmPending()
        assertEquals(ExecutionStatus.AWAITING_CONFIRMATION, smsConfirm.status)
        assertEquals("Send via Messages to Mom?", smsConfirm.pendingConfirmation?.title)

        val finalOut = agent.confirmPending()
        assertEquals(ExecutionStatus.OPENED_FOR_USER, finalOut.status)
        assertTrue(bridge.calls.contains("SMS:+919800000001|Mom|On my way"))
    }

    @Test
    fun `missing permission and protected app are reported honestly with recovery options`() = runBlocking {
        val bridge = RecordingBridge(
            permissionState = PermissionSnapshot(hasContacts = false, hasLocation = true, isNetworkOnline = true)
        )
        val runtime = ScriptedRuntime { idx, _, responses ->
            when (idx) {
                0 -> LlmResponse("", listOf(LlmToolCall("lookup_contacts", mapOf("query" to "Mom"))))
                1 -> {
                    assertTrue(responses!!.first().responseJson.contains("MISSING_PERMISSION_CONTACTS"))
                    LlmResponse("Please allow Contacts permission so I can find Mom's number.")
                }
                2 -> LlmResponse("", listOf(LlmToolCall("open_app", mapOf("app_name" to "HDFC Bank"))))
                else -> {
                    assertTrue(responses!!.first().responseJson.contains("PROTECTED_APP"))
                    LlmResponse("HDFC Bank is a protected app, so please open it yourself.")
                }
            }
        }
        val agent = makeAgent(runtime, bridge)

        val permOut = agent.handleUserMessage("Find Mom's number")
        assertEquals(ExecutionStatus.FAILED, permOut.status)
        assertTrue(permOut.recoveryOptions.any {
            it is RecoveryOption.RequestPermission && it.permission == PermissionRequestKey.CONTACTS
        })

        val bankOut = agent.handleUserMessage("Open HDFC Bank")
        assertEquals(ExecutionStatus.FAILED, bankOut.status)
        assertFalse(bridge.calls.any { it.contains("hdfc") })
    }

    @Test
    fun `privacy lockdown blocks non-read-only tools`() = runBlocking {
        val bridge = RecordingBridge()
        val runtime = ScriptedRuntime { idx, _, responses ->
            if (idx == 0) {
                LlmResponse("", listOf(LlmToolCall("set_alarm", mapOf("hour_24" to 7.0, "minute" to 0.0))))
            } else {
                assertTrue(responses!!.first().responseJson.contains("PRIVACY_LOCKDOWN"))
                LlmResponse("Privacy Lockdown is active.")
            }
        }
        val agent = makeAgent(runtime, bridge, privacyLockdown = { true })
        val out = agent.handleUserMessage("Set alarm for 7 AM")
        assertEquals(ExecutionStatus.FAILED, out.status)
        assertTrue(bridge.calls.isEmpty())
    }

    @Test
    fun `context window full resets session and retries cleanly`() = runBlocking {
        val bridge = RecordingBridge()
        var attempts = 0
        val runtime = object : LocalLlmRuntime {
            override val isLoaded = true
            override val loadedModelId = "m1"
            override val activeBackendLabel = "CPU"
            override suspend fun loadModel(spec: LocalModelSpec, modelFilePath: String, preferCpuOnly: Boolean) = Unit
            override fun unload() = Unit
            override fun close() = Unit
            override suspend fun createSession(
                systemInstruction: String,
                tools: List<LlmToolDefinition>,
                initialHistory: List<LlmHistoryMessage>,
                maxOutputTokens: Int
            ): LocalLlmSession = object : LocalLlmSession {
                override suspend fun sendUserMessage(text: String, enableThinking: Boolean): LlmResponse {
                    attempts++
                    if (attempts == 1) throw ContextWindowFullException("KV full")
                    return LlmResponse("", listOf(LlmToolCall("navigate", mapOf("destination" to "Mumbai"))))
                }
                override suspend fun sendToolResponses(responses: List<LlmToolResponse>, enableThinking: Boolean): LlmResponse {
                    return LlmResponse("Opened Maps navigation to Mumbai.")
                }
                override fun cancelCurrent() = Unit
                override fun close() = Unit
            }
        }
        val agent = makeAgent(runtime, bridge)
        val out = agent.handleUserMessage("Take me to Mumbai")
        assertEquals(2, attempts)
        assertEquals(ExecutionStatus.OPENED_FOR_USER, out.status)
        assertTrue(bridge.calls.contains("MAPS_NAV:Mumbai:default"))
    }

    @Test
    fun `max step guard prevents infinite tool loops`() = runBlocking {
        val bridge = RecordingBridge()
        val runtime = ScriptedRuntime { _, _, _ ->
            LlmResponse("", listOf(LlmToolCall("get_device_context", emptyMap())))
        }
        val agent = makeAgent(runtime, bridge)
        val out = agent.handleUserMessage("Keep checking status")
        assertTrue(out.message.contains("8 steps"))
    }

    @Test
    fun `fallback parser extracts tool_call tags and strips think blocks`() {
        val raw = """
            <think>User wants an alarm at 7:30 AM.</think>
            <tool_call>{"name":"set_alarm","arguments":{"hour_24":7,"minute":30,"label":"Wake up"}}</tool_call>
        """.trimIndent()
        val parsed = ToolCallFallbackParser.parse(raw, emptyList())
        assertEquals(1, parsed.toolCalls.size)
        assertEquals("set_alarm", parsed.toolCalls.first().name)
        assertEquals(7, (parsed.toolCalls.first().arguments["hour_24"] as Number).toInt())
        assertFalse(parsed.cleanText.contains("<think>"))
    }
}
