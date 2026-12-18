package com.example.engine

import com.example.data.ProtectedAppClassifier
import java.util.Locale

/**
 * Deterministic Android Action Execution Engine.
 * Validates parameters, enforces permissions and confirmation gates for sensitive actions,
 * executes real Android capabilities via AndroidCapabilityBridge, verifies outcomes honestly,
 * and maintains conversational context across turns.
 */
class ActionExecutionEngine(
    private val bridge: AndroidCapabilityBridge,
    private val interpreter: IntentInterpreter = IntelligentLocalInterpreter(),
    private val onPersistReminder: suspend (title: String, triggerAtMs: Long) -> Long = { _, _ -> System.currentTimeMillis() },
    private val isProtectedPackage: suspend (packageName: String, appLabel: String) -> Boolean = { pkg, label ->
        ProtectedAppClassifier.isSensitiveApp(pkg, label)
    }
) {

    suspend fun handleUserInput(
        input: String,
        context: ConversationContext,
        onStatusUpdate: (String) -> Unit = {}
    ): ActionOutcome {
        onStatusUpdate("Understanding…")
        val plan = interpreter.interpret(input, context)
        if (plan.actions.isEmpty()) {
            return ActionOutcome(
                status = ExecutionStatus.FAILED,
                message = "I didn't receive a request. Tell me what you'd like to do.",
                statusLabel = "Needs input",
                updatedContext = context
            )
        }

        var workingContext = context
        val messages = mutableListOf<String>()
        var lastOutcome: ActionOutcome? = null

        for (action in plan.actions) {
            val outcome = executeAction(
                action = action,
                context = workingContext,
                confirmed = false,
                onStatusUpdate = onStatusUpdate
            )
            workingContext = outcome.updatedContext
            lastOutcome = outcome
            messages.add(outcome.message)

            // Pause multi-step chain immediately if user confirmation or clarification is required
            if (outcome.status == ExecutionStatus.AWAITING_CONFIRMATION ||
                outcome.status == ExecutionStatus.NEEDS_CLARIFICATION
            ) {
                return outcome.copy(
                    message = messages.joinToString(" "),
                    spokenMessage = outcome.spokenMessage
                )
            }
        }

        val finalOutcome = lastOutcome ?: return ActionOutcome(
            status = ExecutionStatus.FAILED,
            message = "I couldn't process that request.",
            statusLabel = "Failed",
            updatedContext = workingContext
        )

        val combinedMsg = messages.joinToString(" ")
        return finalOutcome.copy(
            message = combinedMsg,
            spokenMessage = combinedMsg,
            updatedContext = workingContext
        )
    }

    suspend fun executeConfirmedAction(
        context: ConversationContext,
        onStatusUpdate: (String) -> Unit = {}
    ): ActionOutcome {
        val pending = context.pendingConfirmation ?: return ActionOutcome(
            status = ExecutionStatus.FAILED,
            message = "There is no action waiting for confirmation.",
            statusLabel = "Nothing to confirm",
            updatedContext = context
        )
        return executeAction(
            action = pending.action,
            context = context.copy(pendingConfirmation = null),
            confirmed = true,
            onStatusUpdate = onStatusUpdate
        )
    }

    suspend fun resolveSelectedContact(
        contact: ContactMatch,
        context: ConversationContext,
        onStatusUpdate: (String) -> Unit = {}
    ): ActionOutcome {
        val clarification = context.pendingClarification as? PendingClarification.ChooseContact
            ?: return ActionOutcome(
                status = ExecutionStatus.FAILED,
                message = "No contact selection is pending.",
                statusLabel = "Ready",
                updatedContext = context
            )
        val updatedAction = when (val act = clarification.action) {
            is AssistantAction.SendWhatsApp -> act.copy(recipientQuery = contact.name, resolvedContact = contact)
            is AssistantAction.SendSms -> act.copy(recipientQuery = contact.name, resolvedContact = contact)
            is AssistantAction.CallContact -> act.copy(recipientQuery = contact.name, resolvedContact = contact)
            else -> act
        }
        return executeAction(
            action = updatedAction,
            context = context.copy(
                pendingClarification = null,
                lastContact = contact
            ),
            confirmed = false,
            onStatusUpdate = onStatusUpdate
        )
    }

    fun cancelPending(context: ConversationContext): ActionOutcome {
        return ActionOutcome(
            status = ExecutionStatus.COMPLETED,
            message = "Okay, canceled.",
            statusLabel = "Canceled",
            updatedContext = context.copy(
                pendingConfirmation = null,
                pendingClarification = null
            )
        )
    }

    suspend fun executeDirectAction(
        action: AssistantAction,
        context: ConversationContext,
        confirmed: Boolean = false,
        onStatusUpdate: (String) -> Unit = {}
    ): ActionOutcome = executeAction(action, context, confirmed, onStatusUpdate)

    private suspend fun executeAction(
        action: AssistantAction,
        context: ConversationContext,
        confirmed: Boolean,
        onStatusUpdate: (String) -> Unit
    ): ActionOutcome {
        val perms = bridge.getPermissions()

        return when (action) {
            AssistantAction.ConfirmPending -> executeConfirmedAction(context, onStatusUpdate)
            AssistantAction.CancelPending -> cancelPending(context)

            is AssistantAction.NavigateTo -> {
                if (action.destination.isBlank()) {
                    return askForMissingSlot(
                        action = action,
                        slotKey = "destination",
                        prompt = "Where would you like to navigate to?",
                        context = context
                    )
                }
                if (!perms.isNetworkOnline) {
                    return ActionOutcome(
                        status = ExecutionStatus.FAILED,
                        message = "You appear to be offline. Live navigation to ${action.destination} requires an internet connection unless you have offline maps saved.",
                        statusLabel = "Offline",
                        recoveryOptions = listOf(
                            RecoveryOption.OpenSettings(DeviceSettingTarget.WIFI, "Open Internet settings"),
                            RecoveryOption.RunAlternative("Open Maps anyway", action)
                        ),
                        updatedContext = context.copy(lastDestination = action.destination)
                    )
                }
                onStatusUpdate("Opening Maps…")
                val loc = if (perms.hasLocation) bridge.getLastKnownLocation() else null
                val res = bridge.openMapsNavigation(action.destination, loc)
                fromBridgeResult(
                    res = res,
                    successStatus = if (res.verifiedCompleted) ExecutionStatus.COMPLETED else ExecutionStatus.OPENED_FOR_USER,
                    statusLabel = if (res.invoked) "Opened Maps" else "Could not open Maps",
                    updatedContext = context.copy(
                        lastDestination = action.destination,
                        lastAction = action,
                        pendingConfirmation = null,
                        pendingClarification = null
                    )
                )
            }

            is AssistantAction.FindNearby -> {
                if (!perms.hasLocation) {
                    return ActionOutcome(
                        status = ExecutionStatus.FAILED,
                        message = "Location permission is required to find nearby ${action.placeQuery}.",
                        statusLabel = "Location needed",
                        recoveryOptions = listOf(
                            RecoveryOption.RequestPermission(PermissionRequestKey.LOCATION, "Allow Location"),
                            RecoveryOption.RunAlternative(
                                label = "Search \"${action.placeQuery}\" in Maps anyway",
                                action = AssistantAction.NavigateTo(action.placeQuery)
                            )
                        ),
                        updatedContext = context.copy(lastNearbyQuery = action.placeQuery)
                    )
                }
                if (!perms.isNetworkOnline) {
                    return ActionOutcome(
                        status = ExecutionStatus.FAILED,
                        message = "You appear to be offline. Searching for nearby ${action.placeQuery} needs an internet connection.",
                        statusLabel = "Offline",
                        recoveryOptions = listOf(
                            RecoveryOption.OpenSettings(DeviceSettingTarget.WIFI, "Open Internet settings")
                        ),
                        updatedContext = context.copy(lastNearbyQuery = action.placeQuery)
                    )
                }
                onStatusUpdate("Finding nearby ${action.placeQuery}…")
                val location = bridge.getLastKnownLocation()
                val res = if (action.autoNavigateNearest) {
                    bridge.openMapsNavigation("nearest ${action.placeQuery}", location)
                } else {
                    bridge.searchNearbyPlaces(action.placeQuery, location)
                }

                // Store contextual nearby choices so "Navigate to the second one" works naturally
                val contextualOptions = listOf(
                    NearbyPlaceCandidate(1, "Nearest ${action.placeQuery}", "nearest ${action.placeQuery}"),
                    NearbyPlaceCandidate(2, "Top-rated ${action.placeQuery} nearby", "best ${action.placeQuery} nearby"),
                    NearbyPlaceCandidate(3, "Closest open ${action.placeQuery}", "open ${action.placeQuery} nearby")
                )

                val extraHint = if (!action.autoNavigateNearest && res.invoked) {
                    " You can also say \"Navigate to the first one\" or name a specific place."
                } else ""

                fromBridgeResult(
                    res = res.copy(message = res.message + extraHint),
                    successStatus = if (res.invoked) ExecutionStatus.OPENED_FOR_USER else ExecutionStatus.FAILED,
                    statusLabel = if (res.invoked) "Opened Maps" else "Search failed",
                    updatedContext = context.copy(
                        lastNearbyQuery = action.placeQuery,
                        lastDestination = action.placeQuery,
                        lastNearbyResults = contextualOptions,
                        lastAction = action,
                        pendingConfirmation = null,
                        pendingClarification = null
                    )
                )
            }

            is AssistantAction.SendWhatsApp -> {
                handleMessagingAction(
                    isWhatsApp = true,
                    recipientQuery = action.recipientQuery,
                    message = action.message,
                    resolvedContact = action.resolvedContact,
                    originalAction = action,
                    perms = perms,
                    confirmed = confirmed,
                    context = context,
                    onStatusUpdate = onStatusUpdate
                )
            }

            is AssistantAction.SendSms -> {
                handleMessagingAction(
                    isWhatsApp = false,
                    recipientQuery = action.recipientQuery,
                    message = action.message,
                    resolvedContact = action.resolvedContact,
                    originalAction = action,
                    perms = perms,
                    confirmed = confirmed,
                    context = context,
                    onStatusUpdate = onStatusUpdate
                )
            }

            is AssistantAction.CallContact -> {
                if (action.recipientQuery.isNullOrBlank() && action.resolvedContact == null) {
                    return askForMissingSlot(
                        action = action,
                        slotKey = "recipient",
                        prompt = "Who would you like to call?",
                        context = context
                    )
                }

                // Direct phone number spoken/typed
                val directNumber = action.recipientQuery?.takeIf { isPhoneNumber(it) }
                val contact = when {
                    action.resolvedContact != null -> action.resolvedContact
                    directNumber != null -> ContactMatch(id = "dial", name = directNumber, phoneNumber = directNumber)
                    else -> {
                        if (!perms.hasContacts) {
                            return ActionOutcome(
                                status = ExecutionStatus.FAILED,
                                message = "Contacts permission is needed to find ${action.recipientQuery}'s phone number.",
                                statusLabel = "Contacts needed",
                                recoveryOptions = listOf(
                                    RecoveryOption.RequestPermission(PermissionRequestKey.CONTACTS, "Allow Contacts")
                                ),
                                updatedContext = context
                            )
                        }
                        onStatusUpdate("Looking up contacts…")
                        val matches = bridge.lookupContacts(action.recipientQuery.orEmpty())
                        when (matches.size) {
                            0 -> return ActionOutcome(
                                status = ExecutionStatus.FAILED,
                                message = "I couldn't find \"${action.recipientQuery}\" in your contacts. Try their full name or say the phone number directly.",
                                statusLabel = "Contact not found",
                                updatedContext = context
                            )
                            1 -> matches.first()
                            else -> return ActionOutcome(
                                status = ExecutionStatus.NEEDS_CLARIFICATION,
                                message = "${numberWord(matches.size)} contacts named ${action.recipientQuery} were found. Please choose the correct person.",
                                statusLabel = "Choose contact",
                                pendingClarification = PendingClarification.ChooseContact(
                                    action = action,
                                    query = action.recipientQuery.orEmpty(),
                                    candidates = matches
                                ),
                                updatedContext = context.copy(
                                    pendingClarification = PendingClarification.ChooseContact(
                                        action = action,
                                        query = action.recipientQuery.orEmpty(),
                                        candidates = matches
                                    )
                                )
                            )
                        }
                    }
                }

                val resolvedAction = action.copy(recipientQuery = contact.name, resolvedContact = contact)
                if (!confirmed) {
                    val confirm = PendingConfirmation(
                        action = resolvedAction,
                        title = "Call ${contact.name}?",
                        detail = "Phone: ${contact.phoneNumber}",
                        confirmLabel = "Open Dialer"
                    )
                    return ActionOutcome(
                        status = ExecutionStatus.AWAITING_CONFIRMATION,
                        message = "Ready to call ${contact.name} (${contact.phoneNumber}). Please confirm to open the dialer.",
                        statusLabel = "Waiting for confirmation…",
                        pendingConfirmation = confirm,
                        updatedContext = context.copy(
                            lastContact = contact,
                            lastAction = resolvedAction,
                            pendingConfirmation = confirm,
                            pendingClarification = null
                        )
                    )
                }

                onStatusUpdate("Opening Phone dialer…")
                val res = bridge.openPhoneDialer(contact.phoneNumber, contact.name)
                fromBridgeResult(
                    res = res,
                    successStatus = if (res.invoked) ExecutionStatus.OPENED_FOR_USER else ExecutionStatus.FAILED,
                    statusLabel = if (res.invoked) "Opened Dialer" else "Call failed",
                    updatedContext = context.copy(
                        lastContact = contact,
                        lastAction = resolvedAction,
                        pendingConfirmation = null,
                        pendingClarification = null
                    )
                )
            }

            is AssistantAction.SetAlarm -> {
                if (action.hour24 == null || action.minute == null) {
                    return askForMissingSlot(
                        action = action,
                        slotKey = "alarm_time",
                        prompt = "What time should I set the alarm for?",
                        context = context
                    )
                }
                onStatusUpdate("Setting alarm…")
                val res = bridge.setSystemAlarm(action.hour24, action.minute, action.label)
                fromBridgeResult(
                    res = res,
                    successStatus = if (res.invoked) ExecutionStatus.COMPLETED else ExecutionStatus.FAILED,
                    statusLabel = if (res.invoked) "Completed." else "Alarm failed",
                    updatedContext = context.copy(
                        lastAction = action,
                        pendingConfirmation = null,
                        pendingClarification = null
                    )
                )
            }

            is AssistantAction.SetTimer -> {
                val secs = action.seconds ?: return askForMissingSlot(
                    action = action,
                    slotKey = "timer_duration",
                    prompt = "How long should I set the timer for?",
                    context = context
                )
                onStatusUpdate("Starting timer…")
                val res = bridge.setSystemTimer(secs, action.label)
                fromBridgeResult(
                    res = res,
                    successStatus = if (res.invoked) ExecutionStatus.COMPLETED else ExecutionStatus.FAILED,
                    statusLabel = if (res.invoked) "Completed." else "Timer failed",
                    updatedContext = context.copy(lastAction = action)
                )
            }

            is AssistantAction.CreateCalendarEvent -> {
                val title = action.title?.takeIf { it.isNotBlank() } ?: "New Event"
                val start = action.startMs ?: (System.currentTimeMillis() + 3600_000L)
                val end = start + action.durationMinutes * 60_000L
                onStatusUpdate("Opening Calendar…")
                val res = bridge.createCalendarEvent(title, start, end, action.location)
                fromBridgeResult(
                    res = res,
                    successStatus = if (res.invoked) ExecutionStatus.OPENED_FOR_USER else ExecutionStatus.FAILED,
                    statusLabel = if (res.invoked) "Opened Calendar" else "Calendar unavailable",
                    updatedContext = context.copy(lastAction = action)
                )
            }

            is AssistantAction.CreateReminder -> {
                val title = action.title?.takeIf { it.isNotBlank() }
                    ?: return askForMissingSlot(
                        action = action,
                        slotKey = "reminder_title",
                        prompt = "What would you like me to remind you about?",
                        context = context
                    )
                val triggerAt = action.triggerAtMs ?: (System.currentTimeMillis() + 3600_000L)
                val timeLabel = action.timeLabel ?: "in 1 hour"
                onStatusUpdate("Saving reminder…")
                val id = onPersistReminder(title, triggerAt)
                bridge.scheduleLocalReminder(id, title, triggerAt)
                val notifNote = if (!perms.hasPostNotifications) {
                    " Note: enable Notifications permission so the alert appears on screen."
                } else ""
                ActionOutcome(
                    status = ExecutionStatus.COMPLETED,
                    message = "Reminder set: \"$title\" $timeLabel.$notifNote",
                    statusLabel = "Completed.",
                    recoveryOptions = if (!perms.hasPostNotifications) {
                        listOf(RecoveryOption.RequestPermission(PermissionRequestKey.POST_NOTIFICATIONS, "Enable Notifications"))
                    } else emptyList(),
                    updatedContext = context.copy(
                        lastAction = action,
                        pendingConfirmation = null,
                        pendingClarification = null
                    )
                )
            }

            is AssistantAction.OpenYouTube -> {
                val query = action.query?.takeIf { it.isNotBlank() } ?: "music"
                if (!perms.isNetworkOnline) {
                    return ActionOutcome(
                        status = ExecutionStatus.FAILED,
                        message = "You appear to be offline. YouTube requires an internet connection to search or play \"$query\".",
                        statusLabel = "Offline",
                        recoveryOptions = listOf(
                            RecoveryOption.OpenSettings(DeviceSettingTarget.WIFI, "Open Internet settings")
                        ),
                        updatedContext = context
                    )
                }
                onStatusUpdate("Opening YouTube…")
                val res = bridge.openYouTubeSearchOrPlay(query, action.preferPlay)
                fromBridgeResult(
                    res = res,
                    successStatus = if (res.invoked) ExecutionStatus.COMPLETED else ExecutionStatus.FAILED,
                    statusLabel = if (res.invoked) "Opened YouTube" else "YouTube unavailable",
                    updatedContext = context.copy(lastAction = action)
                )
            }

            is AssistantAction.OpenChrome -> {
                val query = action.queryOrUrl?.takeIf { it.isNotBlank() }
                    ?: return executeAction(AssistantAction.OpenApp("Chrome"), context, confirmed, onStatusUpdate)
                if (!perms.isNetworkOnline) {
                    return ActionOutcome(
                        status = ExecutionStatus.FAILED,
                        message = "You appear to be offline. Searching for \"$query\" requires an internet connection.",
                        statusLabel = "Offline",
                        recoveryOptions = listOf(
                            RecoveryOption.OpenSettings(DeviceSettingTarget.WIFI, "Open Internet settings")
                        ),
                        updatedContext = context
                    )
                }
                onStatusUpdate("Opening Chrome…")
                val res = bridge.openChromeSearchOrUrl(query, action.isDirectUrl)
                fromBridgeResult(
                    res = res,
                    successStatus = if (res.invoked) ExecutionStatus.COMPLETED else ExecutionStatus.FAILED,
                    statusLabel = if (res.invoked) "Opened Chrome" else "Browser unavailable",
                    updatedContext = context.copy(lastAction = action)
                )
            }

            is AssistantAction.ChangeDeviceSetting -> {
                onStatusUpdate("Opening settings…")
                val res = bridge.openSettingsScreen(action.target)
                fromBridgeResult(
                    res = res,
                    successStatus = if (res.invoked) ExecutionStatus.OPENED_FOR_USER else ExecutionStatus.FAILED,
                    statusLabel = if (res.invoked) "Opened Settings" else "Settings unavailable",
                    updatedContext = context.copy(lastAction = action)
                )
            }

            is AssistantAction.ToggleFlashlight -> {
                onStatusUpdate("Updating flashlight…")
                val res = bridge.setFlashlight(action.enable)
                fromBridgeResult(
                    res = res,
                    successStatus = if (res.verifiedCompleted) ExecutionStatus.COMPLETED else ExecutionStatus.FAILED,
                    statusLabel = if (res.verifiedCompleted) "Completed." else "Unavailable",
                    updatedContext = context.copy(lastAction = action)
                )
            }

            is AssistantAction.SetVolume -> {
                onStatusUpdate("Adjusting volume…")
                val res = bridge.setMediaVolume(action.percent)
                fromBridgeResult(
                    res = res,
                    successStatus = if (res.verifiedCompleted) ExecutionStatus.COMPLETED else ExecutionStatus.FAILED,
                    statusLabel = if (res.verifiedCompleted) "Completed." else "Failed",
                    updatedContext = context.copy(lastAction = action)
                )
            }

            is AssistantAction.AdjustVolume -> {
                onStatusUpdate("Adjusting volume…")
                val res = bridge.adjustMediaVolume(action.deltaPercent)
                fromBridgeResult(
                    res = res,
                    successStatus = if (res.verifiedCompleted) ExecutionStatus.COMPLETED else ExecutionStatus.FAILED,
                    statusLabel = if (res.verifiedCompleted) "Completed." else "Failed",
                    updatedContext = context.copy(lastAction = action)
                )
            }

            is AssistantAction.OpenCamera -> {
                onStatusUpdate("Opening Camera…")
                val res = bridge.openCamera(action.videoMode)
                fromBridgeResult(
                    res = res,
                    successStatus = if (res.invoked) ExecutionStatus.OPENED_FOR_USER else ExecutionStatus.FAILED,
                    statusLabel = if (res.invoked) "Opened Camera" else "Camera unavailable",
                    updatedContext = context.copy(lastAction = action)
                )
            }

            is AssistantAction.CheckNotifications -> {
                if (!perms.hasNotificationListener) {
                    return ActionOutcome(
                        status = ExecutionStatus.FAILED,
                        message = "Notification access is required to read your notifications.",
                        statusLabel = "Permission needed",
                        recoveryOptions = listOf(
                            RecoveryOption.RequestPermission(
                                PermissionRequestKey.NOTIFICATION_LISTENER,
                                "Enable Notification Access"
                            )
                        ),
                        updatedContext = context
                    )
                }
                onStatusUpdate("Checking notifications…")
                val list = bridge.getLiveNotifications()
                val msg = if (list.isEmpty()) {
                    "You don't have any new notifications right now."
                } else {
                    val preview = list.take(4).joinToString(". ") { "${it.appName}: ${it.title} ${it.text}".trim() }
                    "You have ${list.size} notification${if (list.size == 1) "" else "s"}. $preview"
                }
                ActionOutcome(
                    status = ExecutionStatus.COMPLETED,
                    message = msg,
                    statusLabel = "Completed.",
                    updatedContext = context.copy(lastAction = action)
                )
            }

            is AssistantAction.OpenApp -> {
                onStatusUpdate("Opening ${action.appName}…")
                val resolved = bridge.findInstalledAppByName(action.appName)
                if (resolved == null) {
                    return ActionOutcome(
                        status = ExecutionStatus.FAILED,
                        message = "${action.appName} is not installed on your phone.",
                        statusLabel = "App not found",
                        updatedContext = context
                    )
                }
                if (isProtectedPackage(resolved.packageName, resolved.label)) {
                    return ActionOutcome(
                        status = ExecutionStatus.FAILED,
                        message = "${resolved.label} is a protected app, so I won't open or automate it automatically. Please open it directly for your security.",
                        statusLabel = "Protected app",
                        updatedContext = context
                    )
                }
                val res = bridge.launchInstalledApp(resolved.packageName, resolved.label)
                fromBridgeResult(
                    res = res,
                    successStatus = if (res.invoked) ExecutionStatus.COMPLETED else ExecutionStatus.FAILED,
                    statusLabel = if (res.invoked) "Opened ${resolved.label}" else "Could not open app",
                    updatedContext = context.copy(lastAction = action)
                )
            }

            is AssistantAction.Unrecognized -> {
                ActionOutcome(
                    status = ExecutionStatus.FAILED,
                    message = "I'm not sure how to do \"${action.rawText}\" yet. Try asking me to navigate somewhere, call or message a contact, set an alarm or reminder, search Chrome or YouTube, or open device settings.",
                    statusLabel = "Not understood",
                    updatedContext = context
                )
            }
        }
    }

    private suspend fun handleMessagingAction(
        isWhatsApp: Boolean,
        recipientQuery: String?,
        message: String?,
        resolvedContact: ContactMatch?,
        originalAction: AssistantAction,
        perms: PermissionSnapshot,
        confirmed: Boolean,
        context: ConversationContext,
        onStatusUpdate: (String) -> Unit
    ): ActionOutcome {
        val channelName = if (isWhatsApp) "WhatsApp" else "Messages"

        // Check WhatsApp installation upfront with helpful SMS alternative
        if (isWhatsApp &&
            !bridge.isPackageInstalled(RealAndroidCapabilityBridge.PKG_WHATSAPP) &&
            !bridge.isPackageInstalled(RealAndroidCapabilityBridge.PKG_WHATSAPP_BUSINESS)
        ) {
            return ActionOutcome(
                status = ExecutionStatus.FAILED,
                message = "WhatsApp is not installed on your phone.",
                statusLabel = "WhatsApp not installed",
                recoveryOptions = listOf(
                    RecoveryOption.RunAlternative(
                        label = "Send via SMS instead",
                        action = AssistantAction.SendSms(recipientQuery, message, resolvedContact)
                    )
                ),
                updatedContext = context
            )
        }

        // Step 1: Ensure we have a recipient
        if (recipientQuery.isNullOrBlank() && resolvedContact == null) {
            return askForMissingSlot(
                action = originalAction,
                slotKey = "recipient",
                prompt = "Who would you like to message on $channelName?",
                context = context
            )
        }

        // Step 2: Resolve recipient via Contacts
        val contact: ContactMatch? = when {
            resolvedContact != null -> resolvedContact
            recipientQuery != null && isPhoneNumber(recipientQuery) -> ContactMatch("direct", recipientQuery, recipientQuery)
            else -> {
                if (!perms.hasContacts) {
                    return ActionOutcome(
                        status = ExecutionStatus.FAILED,
                        message = "Contacts permission is required to find ${recipientQuery}.",
                        statusLabel = "Contacts needed",
                        recoveryOptions = listOf(
                            RecoveryOption.RequestPermission(PermissionRequestKey.CONTACTS, "Allow Contacts")
                        ),
                        updatedContext = context
                    )
                }
                onStatusUpdate("Looking up contacts…")
                val matches = bridge.lookupContacts(recipientQuery.orEmpty())
                when (matches.size) {
                    0 -> {
                        return ActionOutcome(
                            status = ExecutionStatus.FAILED,
                            message = "I couldn't find \"$recipientQuery\" in your contacts. Try their exact saved name or phone number.",
                            statusLabel = "Contact not found",
                            updatedContext = context
                        )
                    }
                    1 -> matches.first()
                    else -> {
                        val clar = PendingClarification.ChooseContact(
                            action = originalAction,
                            query = recipientQuery.orEmpty(),
                            candidates = matches
                        )
                        return ActionOutcome(
                            status = ExecutionStatus.NEEDS_CLARIFICATION,
                            message = "${numberWord(matches.size)} contacts named $recipientQuery were found. Please choose the correct person.",
                            statusLabel = "Choose contact",
                            pendingClarification = clar,
                            updatedContext = context.copy(pendingClarification = clar)
                        )
                    }
                }
            }
        }

        val effectiveContact = contact ?: return ActionOutcome(
            status = ExecutionStatus.FAILED,
            message = "Could not resolve recipient.",
            statusLabel = "Failed",
            updatedContext = context
        )

        val actionWithContact = if (isWhatsApp) {
            AssistantAction.SendWhatsApp(effectiveContact.name, message, effectiveContact)
        } else {
            AssistantAction.SendSms(effectiveContact.name, message, effectiveContact)
        }

        // Step 3: Ensure we have a message body
        if (message.isNullOrBlank()) {
            val clar = PendingClarification.ProvideMissingSlot(
                action = actionWithContact,
                slotKey = "message",
                prompt = "What message would you like to send to ${effectiveContact.name}?"
            )
            return ActionOutcome(
                status = ExecutionStatus.NEEDS_CLARIFICATION,
                message = clar.prompt,
                statusLabel = "Need message",
                pendingClarification = clar,
                updatedContext = context.copy(
                    lastContact = effectiveContact,
                    lastAction = actionWithContact,
                    pendingClarification = clar
                )
            )
        }

        // Step 4: Require confirmation before composing/sending
        if (!confirmed) {
            val confirm = PendingConfirmation(
                action = actionWithContact,
                title = "Send via $channelName to ${effectiveContact.name}?",
                detail = "“$message” (${effectiveContact.phoneNumber})",
                confirmLabel = "Open $channelName"
            )
            return ActionOutcome(
                status = ExecutionStatus.AWAITING_CONFIRMATION,
                message = "Ready to send \"$message\" to ${effectiveContact.name} on $channelName. Confirm to open $channelName.",
                statusLabel = "Waiting for confirmation…",
                pendingConfirmation = confirm,
                updatedContext = context.copy(
                    lastContact = effectiveContact,
                    lastAction = actionWithContact,
                    pendingConfirmation = confirm,
                    pendingClarification = null
                )
            )
        }

        // Step 5: Execute via real Android intent
        onStatusUpdate("Preparing message…")
        val res = if (isWhatsApp) {
            bridge.openWhatsAppMessage(effectiveContact.phoneNumber, effectiveContact.name, message)
        } else {
            bridge.openSmsCompose(effectiveContact.phoneNumber, effectiveContact.name, message)
        }
        return fromBridgeResult(
            res = res,
            successStatus = if (res.invoked) ExecutionStatus.OPENED_FOR_USER else ExecutionStatus.FAILED,
            statusLabel = if (res.invoked) "Opened $channelName" else "Message failed",
            updatedContext = context.copy(
                lastContact = effectiveContact,
                lastAction = actionWithContact,
                pendingConfirmation = null,
                pendingClarification = null
            )
        )
    }

    private fun askForMissingSlot(
        action: AssistantAction,
        slotKey: String,
        prompt: String,
        context: ConversationContext
    ): ActionOutcome {
        val clar = PendingClarification.ProvideMissingSlot(action, slotKey, prompt)
        return ActionOutcome(
            status = ExecutionStatus.NEEDS_CLARIFICATION,
            message = prompt,
            statusLabel = "Need details",
            pendingClarification = clar,
            updatedContext = context.copy(pendingClarification = clar)
        )
    }

    private fun fromBridgeResult(
        res: BridgeActionResult,
        successStatus: ExecutionStatus,
        statusLabel: String,
        updatedContext: ConversationContext
    ): ActionOutcome {
        return ActionOutcome(
            status = if (res.invoked) successStatus else ExecutionStatus.FAILED,
            message = res.message,
            statusLabel = statusLabel,
            updatedContext = updatedContext
        )
    }

    private fun isPhoneNumber(text: String): Boolean {
        val digits = text.filter { it.isDigit() }
        return digits.length >= 7 && text.all { it.isDigit() || it in "+-() " }
    }

    private fun numberWord(count: Int): String = when (count) {
        2 -> "Two"
        3 -> "Three"
        4 -> "Four"
        5 -> "Five"
        else -> count.toString()
    }
}
