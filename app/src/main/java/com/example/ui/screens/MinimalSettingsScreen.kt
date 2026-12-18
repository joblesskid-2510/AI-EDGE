package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ai.LocalModelSpec
import com.example.ai.ModelCatalog
import com.example.ai.ModelRecommendation
import com.example.data.db.ReminderEntity
import com.example.data.prefs.AegisSettings
import com.example.engine.PermissionRequestKey
import com.example.engine.PermissionSnapshot
import com.example.system.ModelDownloadState
import com.example.ui.theme.LocalAegisColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun MinimalSettingsScreen(
    permissions: PermissionSnapshot,
    settings: AegisSettings,
    reminders: List<ReminderEntity>,
    recommendation: ModelRecommendation,
    activeModelSpec: LocalModelSpec,
    installedModelIds: Set<String>,
    downloadState: ModelDownloadState,
    isModelReady: Boolean,
    isModelLoading: Boolean,
    onSelectModel: (LocalModelSpec) -> Unit,
    onDownloadModel: (LocalModelSpec) -> Unit,
    onCancelDownload: () -> Unit,
    onDeleteModel: (LocalModelSpec) -> Unit,
    onBack: () -> Unit,
    onRequestPermission: (PermissionRequestKey) -> Unit,
    onSetAutoSpeak: (Boolean) -> Unit,
    onSetTtsRate: (Float) -> Unit,
    onDeleteReminder: (Long) -> Unit,
    onClearHistory: () -> Unit,
    onOpenSetupGuide: () -> Unit,
    modifier: Modifier = Modifier
) {
    val aegisColors = LocalAegisColors.current

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 640.dp)
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            // Top bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.testTag("settings_back_btn")
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = stringResource(R.string.back_cd),
                        tint = MaterialTheme.colorScheme.onBackground
                    )
                }
                Text(
                    text = "Settings",
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                // On-Device AI Model section
                item {
                    SettingsSectionLabel("ASSISTANT MODEL")
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, aegisColors.cardBorder)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            val isDownloadingActive = downloadState is ModelDownloadState.Downloading &&
                                downloadState.modelId == activeModelSpec.id
                            val isActiveInstalled = installedModelIds.contains(activeModelSpec.id)
                            val statusText = when {
                                isDownloadingActive -> "Downloading ${activeModelSpec.tier.displayName}…"
                                isModelLoading -> "Preparing ${activeModelSpec.tier.displayName}…"
                                isModelReady -> "Ready · ${activeModelSpec.tier.displayName} · Offline"
                                isActiveInstalled -> "Installed · ${activeModelSpec.tier.displayName}"
                                else -> "Not downloaded"
                            }
                            Text(
                                text = statusText,
                                style = MaterialTheme.typography.titleMedium,
                                color = if (isModelReady) aegisColors.emerald else MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = recommendation.reason,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(12.dp))

                            ModelCatalog.specs.forEachIndexed { idx, spec ->
                                if (idx > 0) HorizontalDivider(color = aegisColors.cardBorder)
                                val isSelected = spec.id == activeModelSpec.id
                                val isInstalled = installedModelIds.contains(spec.id)
                                val isRecommended = spec.id == recommendation.recommended.id
                                val isRowDownloading = downloadState is ModelDownloadState.Downloading &&
                                    downloadState.modelId == spec.id

                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onSelectModel(spec) }
                                        .padding(vertical = 10.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        RadioButton(
                                            selected = isSelected,
                                            onClick = { onSelectModel(spec) }
                                        )
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = buildString {
                                                    append(spec.tier.displayName)
                                                    append(" · ")
                                                    append(ModelCatalog.formatSize(spec.sizeBytes))
                                                    if (isRecommended) append(" · Recommended")
                                                },
                                                style = MaterialTheme.typography.titleMedium
                                            )
                                            Text(
                                                text = spec.tier.subtitle,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        when {
                                            isRowDownloading -> {
                                                TextButton(onClick = onCancelDownload) {
                                                    Text("Cancel")
                                                }
                                            }
                                            isInstalled -> {
                                                TextButton(onClick = { onDeleteModel(spec) }) {
                                                    Text("Remove", color = aegisColors.crimson)
                                                }
                                            }
                                            else -> {
                                                TextButton(onClick = { onDownloadModel(spec) }) {
                                                    Text("Download")
                                                }
                                            }
                                        }
                                    }

                                    if (isRowDownloading) {
                                        val dl = downloadState as ModelDownloadState.Downloading
                                        val progress = if (dl.totalBytes > 0L) {
                                            (dl.bytesDownloaded.toFloat() / dl.totalBytes.toFloat()).coerceIn(0f, 1f)
                                        } else 0f
                                        LinearProgressIndicator(
                                            progress = { progress },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = 12.dp, top = 6.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Permissions section
                item {
                    SettingsSectionLabel("PERMISSIONS")
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, aegisColors.cardBorder)
                    ) {
                        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                            SettingsPermissionRow(
                                title = "Microphone",
                                detail = "Voice commands",
                                granted = permissions.hasMic,
                                onAction = { onRequestPermission(PermissionRequestKey.MICROPHONE) }
                            )
                            HorizontalDivider(color = aegisColors.cardBorder)
                            SettingsPermissionRow(
                                title = "Contacts",
                                detail = "Calling and messaging people by name",
                                granted = permissions.hasContacts,
                                onAction = { onRequestPermission(PermissionRequestKey.CONTACTS) }
                            )
                            HorizontalDivider(color = aegisColors.cardBorder)
                            SettingsPermissionRow(
                                title = "Location",
                                detail = "Nearby places and navigation",
                                granted = permissions.hasLocation,
                                onAction = { onRequestPermission(PermissionRequestKey.LOCATION) }
                            )
                            HorizontalDivider(color = aegisColors.cardBorder)
                            SettingsPermissionRow(
                                title = "Notifications",
                                detail = "Local reminder alerts",
                                granted = permissions.hasPostNotifications,
                                onAction = { onRequestPermission(PermissionRequestKey.POST_NOTIFICATIONS) }
                            )
                            HorizontalDivider(color = aegisColors.cardBorder)
                            SettingsPermissionRow(
                                title = "Notification Reader",
                                detail = "Read incoming app notifications aloud",
                                granted = permissions.hasNotificationListener,
                                onAction = { onRequestPermission(PermissionRequestKey.NOTIFICATION_LISTENER) }
                            )
                            HorizontalDivider(color = aegisColors.cardBorder)
                            SettingsPermissionRow(
                                title = "Screen Assistant",
                                detail = "Optional reading of permitted apps on screen",
                                granted = permissions.hasAccessibility,
                                onAction = { onRequestPermission(PermissionRequestKey.ACCESSIBILITY) }
                            )
                        }
                    }
                }

                // Voice section
                item {
                    SettingsSectionLabel("VOICE")
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, aegisColors.cardBorder)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Spoken responses", style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        text = "Read short replies aloud after executing",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Switch(
                                    checked = settings.autoSpeakResponses,
                                    onCheckedChange = onSetAutoSpeak
                                )
                            }
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = "Voice speed (${String.format(Locale.US, "%.1fx", settings.ttsSpeechRate)})",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Slider(
                                value = settings.ttsSpeechRate,
                                onValueChange = onSetTtsRate,
                                valueRange = 0.7f..1.5f
                            )
                        }
                    }
                }

                // Saved Reminders
                if (reminders.isNotEmpty()) {
                    item {
                        SettingsSectionLabel("REMINDERS")
                    }
                    items(reminders, key = { "set_rem_${it.id}" }) { reminder ->
                        val fmt = SimpleDateFormat("MMM d • h:mm a", Locale.getDefault())
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, aegisColors.cardBorder)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(reminder.title, style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        text = fmt.format(Date(reminder.triggerAtMs)),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                IconButton(onClick = { onDeleteReminder(reminder.id) }) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteOutline,
                                        contentDescription = "Delete reminder",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                // General / Privacy
                item {
                    SettingsSectionLabel("PRIVACY & SETUP")
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, aegisColors.cardBorder)
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "Your AI assistant, conversation memory, and device actions run locally on your phone with no cloud AI APIs. Banking, payment, and password apps are automatically protected.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                OutlinedButton(
                                    onClick = onOpenSetupGuide,
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, aegisColors.cardBorder),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text("Setup Guide")
                                }
                                TextButton(
                                    onClick = onClearHistory,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("settings_clear_history_btn")
                                ) {
                                    Text("Clear Memory & History", color = aegisColors.crimson)
                                }
                            }
                        }
                    }
                }

                item { Spacer(modifier = Modifier.height(20.dp)) }
            }
        }
    }
}

@Composable
private fun SettingsSectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 4.dp)
    )
}

@Composable
private fun SettingsPermissionRow(
    title: String,
    detail: String,
    granted: Boolean,
    onAction: () -> Unit
) {
    val aegisColors = LocalAegisColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (granted) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = aegisColors.emerald,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "Allowed",
                    style = MaterialTheme.typography.bodySmall,
                    color = aegisColors.emerald
                )
            }
        } else {
            TextButton(onClick = onAction) {
                Text("Allow")
            }
        }
    }
}
