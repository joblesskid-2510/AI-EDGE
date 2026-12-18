package com.example.engine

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
    NOTIFICATION_LISTENER,
    ACCESSIBILITY
}

sealed class RecoveryOption {
    abstract val label: String

    data class RequestPermission(
        val permission: PermissionRequestKey,
        override val label: String
    ) : RecoveryOption()

    data class RunAlternative(
        override val label: String,
        val toolName: String,
        val arguments: Map<String, Any?> = emptyMap()
    ) : RecoveryOption()

    data class OpenSettings(
        val target: DeviceSettingTarget,
        override val label: String
    ) : RecoveryOption()

    data object DownloadModel : RecoveryOption() {
        override val label: String = "Download offline AI"
    }
}

data class PendingConfirmation(
    val toolName: String,
    val arguments: Map<String, Any?>,
    val title: String,
    val detail: String,
    val confirmLabel: String = "Confirm"
)

sealed class PendingClarification {
    data class ChooseContact(
        val originalToolName: String,
        val originalArguments: Map<String, Any?>,
        val query: String,
        val candidates: List<ContactMatch>
    ) : PendingClarification()
}

data class AgentOutcome(
    val status: ExecutionStatus,
    val message: String,
    val spokenMessage: String = message,
    val statusLabel: String,
    val pendingConfirmation: PendingConfirmation? = null,
    val pendingClarification: PendingClarification? = null,
    val recoveryOptions: List<RecoveryOption> = emptyList()
)
