package com.example.engine

sealed class AssistantAction {
    data class NavigateTo(
        val destination: String,
        val viaMaps: Boolean = true
    ) : AssistantAction()

    data class FindNearby(
        val placeQuery: String,
        val autoNavigateNearest: Boolean = false
    ) : AssistantAction()

    data class SendWhatsApp(
        val recipientQuery: String?,
        val message: String?,
        val resolvedContact: ContactMatch? = null
    ) : AssistantAction()

    data class SendSms(
        val recipientQuery: String?,
        val message: String?,
        val resolvedContact: ContactMatch? = null
    ) : AssistantAction()

    data class CallContact(
        val recipientQuery: String?,
        val resolvedContact: ContactMatch? = null
    ) : AssistantAction()

    data class SetAlarm(
        val hour24: Int?,
        val minute: Int?,
        val label: String = "Alarm"
    ) : AssistantAction()

    data class SetTimer(
        val seconds: Int?,
        val label: String = "Timer"
    ) : AssistantAction()

    data class CreateCalendarEvent(
        val title: String?,
        val startMs: Long?,
        val durationMinutes: Int = 60,
        val location: String? = null
    ) : AssistantAction()

    data class CreateReminder(
        val title: String?,
        val triggerAtMs: Long?,
        val timeLabel: String?
    ) : AssistantAction()

    data class OpenYouTube(
        val query: String?,
        val preferPlay: Boolean = false
    ) : AssistantAction()

    data class OpenChrome(
        val queryOrUrl: String?,
        val isDirectUrl: Boolean = false
    ) : AssistantAction()

    data class ChangeDeviceSetting(
        val target: DeviceSettingTarget,
        val desiredEnable: Boolean? = null
    ) : AssistantAction()

    data class ToggleFlashlight(val enable: Boolean?) : AssistantAction()
    data class SetVolume(val percent: Int) : AssistantAction()
    data class AdjustVolume(val deltaPercent: Int) : AssistantAction()
    data class OpenCamera(val videoMode: Boolean = false) : AssistantAction()
    data class CheckNotifications(val filterApp: String? = null) : AssistantAction()
    data class OpenApp(val appName: String) : AssistantAction()
    data object ConfirmPending : AssistantAction()
    data object CancelPending : AssistantAction()
    data class Unrecognized(val rawText: String) : AssistantAction()
}

enum class ExecutionStatus {
    COMPLETED,
    OPENED_FOR_USER,
    IN_PROGRESS,
    AWAITING_CONFIRMATION,
    NEEDS_CLARIFICATION,
    FAILED
}

enum class PermissionRequestKey {
    MICROPHONE,
    CONTACTS,
    LOCATION,
    CAMERA,
    POST_NOTIFICATIONS,
    NOTIFICATION_LISTENER
}

sealed class RecoveryOption {
    abstract val label: String

    data class RequestPermission(
        val permission: PermissionRequestKey,
        override val label: String
    ) : RecoveryOption()

    data class RunAlternative(
        override val label: String,
        val action: AssistantAction
    ) : RecoveryOption()

    data class OpenSettings(
        val target: DeviceSettingTarget,
        override val label: String
    ) : RecoveryOption()
}

data class PendingConfirmation(
    val action: AssistantAction,
    val title: String,
    val detail: String,
    val confirmLabel: String = "Confirm"
)

sealed class PendingClarification {
    data class ChooseContact(
        val action: AssistantAction,
        val query: String,
        val candidates: List<ContactMatch>
    ) : PendingClarification()

    data class ProvideMissingSlot(
        val action: AssistantAction,
        val slotKey: String,
        val prompt: String
    ) : PendingClarification()
}

data class NearbyPlaceCandidate(
    val index: Int,
    val name: String,
    val query: String
)

data class ConversationContext(
    val lastContact: ContactMatch? = null,
    val lastDestination: String? = null,
    val lastNearbyQuery: String? = null,
    val lastNearbyResults: List<NearbyPlaceCandidate> = emptyList(),
    val lastAction: AssistantAction? = null,
    val pendingConfirmation: PendingConfirmation? = null,
    val pendingClarification: PendingClarification? = null
)

data class InterpretedPlan(
    val originalText: String,
    val actions: List<AssistantAction>,
    val statusHint: String
)

data class ActionOutcome(
    val status: ExecutionStatus,
    val message: String,
    val spokenMessage: String = message,
    val statusLabel: String,
    val pendingConfirmation: PendingConfirmation? = null,
    val pendingClarification: PendingClarification? = null,
    val recoveryOptions: List<RecoveryOption> = emptyList(),
    val updatedContext: ConversationContext
)
