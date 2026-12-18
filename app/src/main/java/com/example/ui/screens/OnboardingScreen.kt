package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ai.LocalModelSpec
import com.example.ai.ModelCatalog
import com.example.ai.ModelRecommendation
import com.example.engine.PermissionRequestKey
import com.example.engine.PermissionSnapshot
import com.example.system.ModelDownloadState
import com.example.ui.theme.LocalAegisColors

@Composable
fun OnboardingScreen(
    permissions: PermissionSnapshot,
    recommendation: ModelRecommendation,
    activeModelSpec: LocalModelSpec,
    installedModelIds: Set<String>,
    downloadState: ModelDownloadState,
    isModelReady: Boolean,
    onDownloadModel: () -> Unit,
    onCancelDownload: () -> Unit,
    onRequestPermission: (PermissionRequestKey) -> Unit,
    onFinish: () -> Unit,
    modifier: Modifier = Modifier
) {
    val aegisColors = LocalAegisColors.current
    val isInstalled = installedModelIds.contains(activeModelSpec.id)
    val isDownloading = downloadState is ModelDownloadState.Downloading && downloadState.modelId == activeModelSpec.id
    val isVerifying = downloadState is ModelDownloadState.Verifying && downloadState.modelId == activeModelSpec.id
    val downloadError = (downloadState as? ModelDownloadState.Error)?.takeIf { it.modelId == activeModelSpec.id }?.message

    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 20.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 540.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Spacer(modifier = Modifier.height(24.dp))
                Text(
                    text = stringResource(R.string.onboarding_title),
                    style = MaterialTheme.typography.displaySmall,
                    color = MaterialTheme.colorScheme.onBackground
                )
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = stringResource(R.string.onboarding_subtitle),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(modifier = Modifier.height(24.dp))

                Text(
                    text = "ON-DEVICE AI",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))

                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, aegisColors.cardBorder)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = if (isInstalled || isModelReady) aegisColors.emerald else MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(24.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${activeModelSpec.tier.displayName} · ${ModelCatalog.formatSize(activeModelSpec.sizeBytes)}",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Text(
                                    text = "Runs privately offline on your phone — no account or API key needed.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (isInstalled || isModelReady) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = "Ready for offline use",
                                    tint = aegisColors.emerald,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }

                        if (!recommendation.hasEnoughStorage && !isInstalled) {
                            Text(
                                text = recommendation.reason,
                                style = MaterialTheme.typography.bodySmall,
                                color = aegisColors.amber
                            )
                        }
                        if (recommendation.lowMemoryWarning != null) {
                            Text(
                                text = recommendation.lowMemoryWarning,
                                style = MaterialTheme.typography.bodySmall,
                                color = aegisColors.amber
                            )
                        }
                        if (downloadError != null) {
                            Text(
                                text = downloadError,
                                style = MaterialTheme.typography.bodySmall,
                                color = aegisColors.crimson
                            )
                        }

                        when {
                            isDownloading -> {
                                val dl = downloadState as ModelDownloadState.Downloading
                                val progress = if (dl.totalBytes > 0L) {
                                    (dl.bytesDownloaded.toFloat() / dl.totalBytes.toFloat()).coerceIn(0f, 1f)
                                } else {
                                    0f
                                }
                                LinearProgressIndicator(
                                    progress = { progress },
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "Downloading… ${ModelCatalog.formatSize(dl.bytesDownloaded)} / ${ModelCatalog.formatSize(dl.totalBytes)}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    TextButton(onClick = onCancelDownload) {
                                        Text("Cancel", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                            isVerifying -> {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                Text(
                                    text = "Preparing offline assistant…",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            isInstalled || isModelReady -> {
                                Text(
                                    text = "Ready for offline use",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = aegisColors.emerald
                                )
                            }
                            else -> {
                                OutlinedButton(
                                    onClick = onDownloadModel,
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("onboarding_download_model_btn")
                                ) {
                                    Text("Download (${ModelCatalog.formatSize(activeModelSpec.sizeBytes)})")
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))

                Text(
                    text = "OPTIONAL PERMISSIONS",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(8.dp))

                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, aegisColors.cardBorder)
                ) {
                    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                        OnboardingPermissionRow(
                            icon = Icons.Rounded.Mic,
                            title = "Microphone",
                            reason = "Speak commands naturally instead of typing",
                            granted = permissions.hasMic,
                            onAllow = { onRequestPermission(PermissionRequestKey.MICROPHONE) },
                            testTag = "onboarding_allow_mic"
                        )
                        HorizontalDivider(color = aegisColors.cardBorder)
                        OnboardingPermissionRow(
                            icon = Icons.Rounded.Contacts,
                            title = "Contacts",
                            reason = "Find people by name when calling or messaging",
                            granted = permissions.hasContacts,
                            onAllow = { onRequestPermission(PermissionRequestKey.CONTACTS) },
                            testTag = "onboarding_allow_contacts"
                        )
                        HorizontalDivider(color = aegisColors.cardBorder)
                        OnboardingPermissionRow(
                            icon = Icons.Rounded.LocationOn,
                            title = "Location",
                            reason = "Find nearby places like petrol pumps or hospitals",
                            granted = permissions.hasLocation,
                            onAllow = { onRequestPermission(PermissionRequestKey.LOCATION) },
                            testTag = "onboarding_allow_location"
                        )
                        HorizontalDivider(color = aegisColors.cardBorder)
                        OnboardingPermissionRow(
                            icon = Icons.Rounded.Notifications,
                            title = "Notifications",
                            reason = "Deliver reminders you create on time",
                            granted = permissions.hasPostNotifications,
                            onAllow = { onRequestPermission(PermissionRequestKey.POST_NOTIFICATIONS) },
                            testTag = "onboarding_allow_notifications"
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                Text(
                    text = "You can change any permission or download the offline model anytime in Settings.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 28.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Button(
                    onClick = onFinish,
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = Color.White
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp)
                        .testTag("onboarding_continue_btn")
                ) {
                    Text(
                        text = stringResource(R.string.onboarding_continue),
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                TextButton(
                    onClick = onFinish,
                    modifier = Modifier.testTag("onboarding_skip_btn")
                ) {
                    Text(
                        text = stringResource(R.string.onboarding_skip),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun OnboardingPermissionRow(
    icon: ImageVector,
    title: String,
    reason: String,
    granted: Boolean,
    onAllow: () -> Unit,
    testTag: String
) {
    val aegisColors = LocalAegisColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (granted) aegisColors.emerald else MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(22.dp)
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            Text(
                text = reason,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (granted) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = "$title allowed",
                tint = aegisColors.emerald,
                modifier = Modifier.size(22.dp)
            )
        } else {
            OutlinedButton(
                onClick = onAllow,
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, aegisColors.cardBorder),
                modifier = Modifier.testTag(testTag)
            ) {
                Text("Allow", style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}
