package com.example.agent

import com.example.agent.memory.ConversationMemoryStore
import com.example.agent.tools.AgentTool
import com.example.agent.tools.ToolExecutionContext
import com.example.agent.tools.ToolRegistry
import com.example.agent.tools.ToolResult
import com.example.agent.tools.ToolSensitivity
import com.example.agent.tools.argsToCompactJson
import com.example.ai.ContextWindowFullException
import com.example.ai.LlmHistoryMessage
import com.example.ai.LlmResponse
import com.example.ai.LlmToolCall
import com.example.ai.LlmToolResponse
import com.example.ai.LocalLlmRuntime
import com.example.ai.LocalLlmSession
import com.example.engine.AgentOutcome
import com.example.engine.ContactMatch
import com.example.engine.DeviceSettingTarget
import com.example.engine.ExecutionStatus
import com.example.engine.PendingClarification
import com.example.engine.PendingConfirmation
import com.example.engine.PermissionRequestKey
import com.example.engine.RecoveryOption
import kotlinx.coroutines.CancellationException
import java.util.Locale

class AutonomousAgent(
    private val runtime: LocalLlmRuntime,
    private val registry: ToolRegistry,
    private val memory: ConversationMemoryStore,
    private val execContext: ToolExecutionContext,
    private val maxContextTokensProvider: () -> Int = { 4096 },
    private val isPrivacyLockdown: () -> Boolean = { false },
    private val shouldSaveHistory: () -> Boolean = { true }
) {
    private var activeSession: LocalLlmSession? = null
    private var sessionModelId: String? = null
    private var pendingBatch: PendingToolBatch? = null
    private var pendingClarification: PendingClarification? = null

    private data class PendingToolBatch(
        val pausedCall: LlmToolCall,
        val remainingCalls: List<LlmToolCall>,
        val priorResponses: List<LlmToolResponse>,
        val state: LoopTracker,
        val resumeLlmAfter: Boolean = true
    )

    private data class LoopTracker(
        var stepCount: Int = 0,
        var anyToolAttempted: Boolean = false,
        var anyToolSucceeded: Boolean = false,
        var anyToolVerifiedCompleted: Boolean = false,
        var anyOpenedExternalApp: Boolean = false,
        val recoveryOptions: MutableList<RecoveryOption> = mutableListOf()
    )

    suspend fun handleUserMessage(
        userText: String,
        onStatusUpdate: (String) -> Unit = {}
    ): AgentOutcome {
        val clean = userText.trim()
        if (clean.isBlank()) {
            return AgentOutcome(
                status = ExecutionStatus.FAILED,
                message = "Tell me what you'd like me to help with.",
                statusLabel = "Needs input"
            )
        }

        val lower = clean.lowercase(Locale.US)
        if (pendingBatch != null) {
            if (isAffirmative(lower)) {
                return confirmPending(onStatusUpdate)
            }
            if (isNegative(lower)) {
                return cancelPending()
            }
            // User pivoted to a new topic — clear the stale confirmation and reset session cleanly
            pendingBatch = null
            resetSession()
        }

        val clarification = pendingClarification
        if (clarification != null) {
            if (isNegative(lower)) {
                pendingClarification = null
                return AgentOutcome(
                    status = ExecutionStatus.COMPLETED,
                    message = "Okay, canceled.",
                    statusLabel = "Canceled"
                )
            }
            resolveOrdinalChoice(lower, clarification)?.let { chosen ->
                pendingClarification = null
                return selectContact(chosen, onStatusUpdate)
            }
            pendingClarification = null
        }

        if (!runtime.isLoaded) {
            return AgentOutcome(
                status = ExecutionStatus.FAILED,
                message = "Your offline AI assistant model isn't set up yet. Download it once to run everything privately on your phone.",
                statusLabel = "Setup needed",
                recoveryOptions = listOf(RecoveryOption.DownloadModel)
            )
        }

        if (shouldSaveHistory()) {
            memory.appendMessage(role = "user", content = clean)
        }

        val enableThinking = shouldEnableThinking(clean)
        val tracker = LoopTracker()

        return try {
            onStatusUpdate("Thinking…")
            val firstResponse = sendWithContextRecovery(clean, enableThinking)
            runAgentLoop(firstResponse, tracker, onStatusUpdate)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            AgentOutcome(
                status = ExecutionStatus.FAILED,
                message = "I ran into an issue while processing that: ${t.message ?: "unexpected error"}.",
                statusLabel = "Error"
            )
        }
    }

    suspend fun confirmPending(onStatusUpdate: (String) -> Unit = {}): AgentOutcome {
        val batch = pendingBatch ?: return AgentOutcome(
            status = ExecutionStatus.FAILED,
            message = "There is no action waiting for confirmation.",
            statusLabel = "Nothing to confirm"
        )
        pendingBatch = null

        val tracker = batch.state
        val responses = batch.priorResponses.toMutableList()
        val confirmedExec = executeSingleTool(batch.pausedCall, bypassConfirmation = true, tracker = tracker, onStatusUpdate = onStatusUpdate)
        if (confirmedExec.pausedOutcome != null) {
            return confirmedExec.pausedOutcome
        }
        responses.add(confirmedExec.toolResponse!!)

        if (!batch.resumeLlmAfter) {
            return buildFinalOutcome(
                text = confirmedExec.lastResult?.summary ?: "Done.",
                tracker = tracker
            )
        }

        // Execute any remaining tool calls from the same turn
        val rest = batch.remainingCalls
        for (i in rest.indices) {
            val outcome = executeSingleTool(rest[i], bypassConfirmation = false, tracker = tracker, onStatusUpdate = onStatusUpdate)
            if (outcome.pausedOutcome != null) {
                if (outcome.awaitingConfirmation != null) {
                    pendingBatch = PendingToolBatch(
                        pausedCall = rest[i],
                        remainingCalls = rest.drop(i + 1),
                        priorResponses = responses.toList(),
                        state = tracker,
                        resumeLlmAfter = true
                    )
                }
                return outcome.pausedOutcome
            }
            responses.add(outcome.toolResponse!!)
        }

        return try {
            onStatusUpdate("Finishing up…")
            val session = ensureSession(historyLimit = 12)
            val nextReply = session.sendToolResponses(responses, enableThinking = false)
            runAgentLoop(nextReply, tracker, onStatusUpdate)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: ContextWindowFullException) {
            resetSession()
            val fallbackMsg = if (tracker.anyToolSucceeded) {
                "Done."
            } else {
                "The action could not be completed."
            }
            buildFinalOutcome(fallbackMsg, tracker)
        } catch (t: Throwable) {
            buildFinalOutcome("Action executed, though summarizing the final message failed: ${t.message}", tracker)
        }
    }

    suspend fun cancelPending(): AgentOutcome {
        pendingBatch = null
        pendingClarification = null
        // Reset session so no dangling unresponded tool call stays in KV cache
        resetSession()
        return AgentOutcome(
            status = ExecutionStatus.COMPLETED,
            message = "Okay, canceled.",
            statusLabel = "Canceled"
        )
    }

    suspend fun selectContact(
        contact: ContactMatch,
        onStatusUpdate: (String) -> Unit = {}
    ): AgentOutcome {
        resetSession()
        memory.setFacts(
            mapOf(
                "last_contact_name" to contact.name,
                "last_contact_phone" to contact.phoneNumber
            )
        )
        return handleUserMessage(
            userText = "I mean ${contact.name} (${contact.phoneNumber}). Please continue.",
            onStatusUpdate = onStatusUpdate
        )
    }

    suspend fun executeRecoveryTool(
        toolName: String,
        arguments: Map<String, Any?>,
        onStatusUpdate: (String) -> Unit = {}
    ): AgentOutcome {
        registry.get(toolName) ?: return AgentOutcome(
            status = ExecutionStatus.FAILED,
            message = "That option is unavailable.",
            statusLabel = "Unavailable"
        )
        val tracker = LoopTracker()
        val call = LlmToolCall(toolName, arguments)
        val step = executeSingleTool(call, bypassConfirmation = false, tracker = tracker, onStatusUpdate = onStatusUpdate)
        if (step.pausedOutcome != null) {
            if (step.awaitingConfirmation != null) {
                pendingBatch = PendingToolBatch(
                    pausedCall = call,
                    remainingCalls = emptyList(),
                    priorResponses = emptyList(),
                    state = tracker,
                    resumeLlmAfter = false
                )
            }
            return step.pausedOutcome
        }
        return buildFinalOutcome(step.lastResult?.summary ?: "Done.", tracker)
    }

    fun cancelActive() {
        runCatching { activeSession?.cancelCurrent() }
    }

    fun resetSession() {
        runCatching { activeSession?.close() }
        activeSession = null
        sessionModelId = null
        pendingBatch = null
        pendingClarification = null
    }

    private suspend fun sendWithContextRecovery(
        userText: String,
        enableThinking: Boolean
    ): LlmResponse {
        val session = ensureSession(historyLimit = 12, excludeTrailingUserText = userText)
        return try {
            session.sendUserMessage(userText, enableThinking = enableThinking)
        } catch (_: ContextWindowFullException) {
            resetSession()
            val fresh = ensureSession(historyLimit = 4, excludeTrailingUserText = userText)
            fresh.sendUserMessage(userText, enableThinking = false)
        }
    }

    private suspend fun ensureSession(
        historyLimit: Int,
        excludeTrailingUserText: String? = null
    ): LocalLlmSession {
        val currentModel = runtime.loadedModelId
        val existing = activeSession
        if (existing != null && sessionModelId == currentModel) {
            return existing
        }
        runCatching { existing?.close() }

        val perms = execContext.bridge.getPermissions()
        val memorySummary = memory.buildPromptSummary()
        val systemPrompt = AgentSystemPrompt.build(
            nowMs = execContext.nowMs(),
            isOnline = perms.isNetworkOnline,
            memorySummary = memorySummary
        )
        val includeExtended = maxContextTokensProvider() >= 4096
        val toolDefs = registry.toLlmDefinitions(includeExtended = includeExtended)
        val recent = memory.getRecentMessages(historyLimit)
        val trimmedRecent = if (
            excludeTrailingUserText != null &&
            recent.lastOrNull()?.let { it.role == "user" && it.content == excludeTrailingUserText } == true
        ) {
            recent.dropLast(1)
        } else {
            recent
        }
        val history = trimmedRecent.map {
            LlmHistoryMessage(isUser = it.role == "user", text = it.content)
        }

        val created = runtime.createSession(
            systemInstruction = systemPrompt,
            tools = toolDefs,
            initialHistory = history,
            maxOutputTokens = 512
        )
        activeSession = created
        sessionModelId = currentModel
        return created
    }

    private suspend fun runAgentLoop(
        initialResponse: LlmResponse,
        tracker: LoopTracker,
        onStatusUpdate: (String) -> Unit
    ): AgentOutcome {
        var currentResponse = initialResponse

        while (tracker.stepCount < MAX_STEPS) {
            val parsed = ToolCallFallbackParser.parse(currentResponse.text, currentResponse.toolCalls)
            if (parsed.toolCalls.isEmpty()) {
                val reply = parsed.cleanText.ifBlank {
                    if (tracker.anyToolSucceeded) "Done." else "I couldn't complete that request."
                }
                return buildFinalOutcome(reply, tracker)
            }

            tracker.stepCount++
            val toolResponses = mutableListOf<LlmToolResponse>()
            var anyFailedThisRound = false

            for (i in parsed.toolCalls.indices) {
                val call = parsed.toolCalls[i]
                val exec = executeSingleTool(
                    call = call,
                    bypassConfirmation = false,
                    tracker = tracker,
                    onStatusUpdate = onStatusUpdate
                )
                if (exec.pausedOutcome != null) {
                    if (exec.awaitingConfirmation != null) {
                        pendingBatch = PendingToolBatch(
                            pausedCall = call,
                            remainingCalls = parsed.toolCalls.drop(i + 1),
                            priorResponses = toolResponses.toList(),
                            state = tracker
                        )
                    }
                    return exec.pausedOutcome
                }
                val resp = exec.toolResponse!!
                toolResponses.add(resp)
                if (exec.lastResult?.success == false) {
                    anyFailedThisRound = true
                }
            }

            onStatusUpdate("Thinking…")
            currentResponse = try {
                ensureSession(historyLimit = 12).sendToolResponses(
                    responses = toolResponses,
                    enableThinking = anyFailedThisRound
                )
            } catch (_: ContextWindowFullException) {
                resetSession()
                return buildFinalOutcome(
                    text = "I completed the steps so far, though the conversation reached its memory limit. Start a new chat if you'd like to continue cleanly.",
                    tracker = tracker
                )
            }
        }

        return buildFinalOutcome(
            text = "I stopped after $MAX_STEPS steps to avoid looping. Let me know what you'd like me to try next.",
            tracker = tracker
        )
    }

    private data class SingleToolExec(
        val toolResponse: LlmToolResponse? = null,
        val lastResult: ToolResult? = null,
        val pausedOutcome: AgentOutcome? = null,
        val awaitingConfirmation: PendingConfirmation? = null
    )

    private suspend fun executeSingleTool(
        call: LlmToolCall,
        bypassConfirmation: Boolean,
        tracker: LoopTracker,
        onStatusUpdate: (String) -> Unit
    ): SingleToolExec {
        tracker.anyToolAttempted = true
        val tool = registry.get(call.name)
            ?: return SingleToolExec(
                toolResponse = LlmToolResponse(
                    call.name,
                    ToolResult(false, false, false, "Unknown tool: ${call.name}", errorCode = "UNKNOWN_TOOL").toJsonString()
                )
            )

        if (isPrivacyLockdown() && tool.sensitivity != ToolSensitivity.READ_ONLY) {
            val blocked = ToolResult(
                success = false,
                verifiedCompleted = false,
                openedForUser = false,
                summary = "Privacy Lockdown is active. Automation actions are paused until you disable it in Settings.",
                errorCode = "PRIVACY_LOCKDOWN"
            )
            return SingleToolExec(toolResponse = LlmToolResponse(call.name, blocked.toJsonString()), lastResult = blocked)
        }

        // Check permissions upfront
        val perms = execContext.bridge.getPermissions()
        val missingPerm = tool.requiredPermissions.firstOrNull { key ->
            when (key) {
                PermissionRequestKey.MICROPHONE -> !perms.hasMic
                PermissionRequestKey.CONTACTS -> !perms.hasContacts
                PermissionRequestKey.LOCATION -> !perms.hasLocation
                PermissionRequestKey.CAMERA -> !perms.hasCamera
                PermissionRequestKey.POST_NOTIFICATIONS -> !perms.hasPostNotifications
                PermissionRequestKey.NOTIFICATION_LISTENER -> !perms.hasNotificationListener
                PermissionRequestKey.ACCESSIBILITY -> !perms.hasAccessibility
            }
        }
        if (missingPerm != null) {
            val recovery = RecoveryOption.RequestPermission(missingPerm, permissionButtonLabel(missingPerm))
            tracker.recoveryOptions.add(recovery)
            val res = ToolResult(
                success = false,
                verifiedCompleted = false,
                openedForUser = false,
                summary = "${permissionFriendlyName(missingPerm)} permission is required for this action.",
                errorCode = "MISSING_PERMISSION_${missingPerm.name}",
                recoveryOptions = listOf(recovery)
            )
            return SingleToolExec(toolResponse = LlmToolResponse(call.name, res.toJsonString()), lastResult = res)
        }

        if (tool.requiresNetwork && !perms.isNetworkOnline) {
            val recovery = RecoveryOption.OpenSettings(DeviceSettingTarget.WIFI, "Open Internet settings")
            tracker.recoveryOptions.add(recovery)
            val res = ToolResult(
                success = false,
                verifiedCompleted = false,
                openedForUser = false,
                summary = "You appear to be offline. This action requires an internet connection.",
                errorCode = "OFFLINE",
                recoveryOptions = listOf(recovery)
            )
            return SingleToolExec(toolResponse = LlmToolResponse(call.name, res.toJsonString()), lastResult = res)
        }

        if (!bypassConfirmation && tool.sensitivity == ToolSensitivity.REQUIRES_CONFIRMATION) {
            val prompt = tool.confirmationPrompt(call.arguments)
            if (prompt != null) {
                val outcome = AgentOutcome(
                    status = ExecutionStatus.AWAITING_CONFIRMATION,
                    message = "${prompt.title} ${prompt.detail}".trim(),
                    spokenMessage = "${prompt.title} Please confirm.",
                    statusLabel = "Waiting for confirmation…",
                    pendingConfirmation = prompt
                )
                return SingleToolExec(pausedOutcome = outcome, awaitingConfirmation = prompt)
            }
        }

        onStatusUpdate(tool.statusMessage(call.arguments))
        val result = runCatching { tool.execute(call.arguments, execContext) }
            .getOrElse { err ->
                ToolResult(
                    success = false,
                    verifiedCompleted = false,
                    openedForUser = false,
                    summary = err.message ?: "Tool execution failed.",
                    errorCode = "EXCEPTION"
                )
            }

        tracker.recoveryOptions.addAll(result.recoveryOptions)
        if (result.success) {
            tracker.anyToolSucceeded = true
            if (result.verifiedCompleted) tracker.anyToolVerifiedCompleted = true
            if (result.openedForUser) tracker.anyOpenedExternalApp = true
            val factUpdates = result.memoryUpdates.toMutableMap()
            factUpdates["last_tool_name"] = call.name
            factUpdates["last_tool_args_json"] = argsToCompactJson(call.arguments)
            if (!factUpdates.containsKey("last_action_summary")) {
                factUpdates["last_action_summary"] = result.summary.take(180)
            }
            memory.setFacts(factUpdates)
        }

        if (result.pendingClarification != null) {
            pendingClarification = result.pendingClarification
            val outcome = AgentOutcome(
                status = ExecutionStatus.NEEDS_CLARIFICATION,
                message = result.summary,
                statusLabel = "Choose contact",
                pendingClarification = result.pendingClarification,
                recoveryOptions = tracker.recoveryOptions.distinctBy { it.label }
            )
            return SingleToolExec(pausedOutcome = outcome, lastResult = result)
        }

        return SingleToolExec(
            toolResponse = LlmToolResponse(call.name, result.toJsonString()),
            lastResult = result
        )
    }

    private suspend fun buildFinalOutcome(
        text: String,
        tracker: LoopTracker
    ): AgentOutcome {
        val status = when {
            tracker.anyOpenedExternalApp -> ExecutionStatus.OPENED_FOR_USER
            tracker.anyToolSucceeded -> ExecutionStatus.COMPLETED
            tracker.anyToolAttempted && !tracker.anyToolSucceeded -> ExecutionStatus.FAILED
            else -> ExecutionStatus.COMPLETED
        }
        val statusLabel = when (status) {
            ExecutionStatus.OPENED_FOR_USER -> "Opened for you"
            ExecutionStatus.COMPLETED -> "Completed."
            ExecutionStatus.FAILED -> "Could not complete"
            else -> "Ready"
        }

        if (shouldSaveHistory()) {
            memory.appendMessage(
                role = "assistant",
                content = text,
                status = status.name,
                statusLabel = statusLabel
            )
        }

        return AgentOutcome(
            status = status,
            message = text,
            spokenMessage = text,
            statusLabel = statusLabel,
            recoveryOptions = tracker.recoveryOptions.distinctBy { it.label }
        )
    }

    private fun shouldEnableThinking(text: String): Boolean {
        val words = text.split(Regex("\\s+")).filter { it.isNotBlank() }.size
        val lower = text.lowercase(Locale.US)
        val hasMultiStepCue = lower.contains(" and ") || lower.contains(" then ") ||
            lower.contains("because") || lower.contains("compare") ||
            lower.contains("plan") || lower.contains("before") ||
            lower.contains("after")
        return words >= 12 || hasMultiStepCue
    }

    private fun isAffirmative(lower: String): Boolean =
        lower in setOf("yes", "y", "yeah", "yep", "sure", "ok", "okay", "confirm", "do it", "go ahead", "proceed", "send", "send it")

    private fun isNegative(lower: String): Boolean =
        lower in setOf("no", "n", "nope", "cancel", "stop", "abort", "never mind", "nevermind", "don't", "dont")

    private fun resolveOrdinalChoice(
        lower: String,
        clarification: PendingClarification
    ): ContactMatch? {
        if (clarification !is PendingClarification.ChooseContact) return null
        val idx = when {
            Regex("""\b(first|1st|#1)\b""").containsMatchIn(lower) || lower == "1" || lower == "one" -> 0
            Regex("""\b(second|2nd|#2)\b""").containsMatchIn(lower) || lower == "2" || lower == "two" -> 1
            Regex("""\b(third|3rd|#3)\b""").containsMatchIn(lower) || lower == "3" || lower == "three" -> 2
            Regex("""\b(fourth|4th|#4)\b""").containsMatchIn(lower) || lower == "4" || lower == "four" -> 3
            else -> null
        }
        if (idx != null) return clarification.candidates.getOrNull(idx)
        return clarification.candidates.firstOrNull { candidate ->
            val cLower = candidate.name.lowercase(Locale.US)
            cLower.contains(lower) || lower.contains(cLower)
        }
    }

    private fun permissionButtonLabel(key: PermissionRequestKey): String = when (key) {
        PermissionRequestKey.MICROPHONE -> "Allow Microphone"
        PermissionRequestKey.CONTACTS -> "Allow Contacts"
        PermissionRequestKey.LOCATION -> "Allow Location"
        PermissionRequestKey.CAMERA -> "Allow Camera"
        PermissionRequestKey.POST_NOTIFICATIONS -> "Enable Notifications"
        PermissionRequestKey.NOTIFICATION_LISTENER -> "Enable Notification Access"
        PermissionRequestKey.ACCESSIBILITY -> "Enable Screen Assistant"
    }

    private fun permissionFriendlyName(key: PermissionRequestKey): String = when (key) {
        PermissionRequestKey.MICROPHONE -> "Microphone"
        PermissionRequestKey.CONTACTS -> "Contacts"
        PermissionRequestKey.LOCATION -> "Location"
        PermissionRequestKey.CAMERA -> "Camera"
        PermissionRequestKey.POST_NOTIFICATIONS -> "Notifications"
        PermissionRequestKey.NOTIFICATION_LISTENER -> "Notification Reader"
        PermissionRequestKey.ACCESSIBILITY -> "Screen Assistant"
    }

    companion object {
        const val MAX_STEPS = 8
    }
}
