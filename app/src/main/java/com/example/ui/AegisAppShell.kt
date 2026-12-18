package com.example.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.example.data.db.CommandSource
import com.example.engine.PermissionRequestKey
import com.example.engine.RecoveryOption
import com.example.ui.screens.MinimalAssistantScreen
import com.example.ui.screens.MinimalSettingsScreen
import com.example.ui.screens.OnboardingScreen

const val ROUTE_ONBOARDING = "onboarding"
const val ROUTE_ASSISTANT = "assistant"
const val ROUTE_SETTINGS = "settings"

@Composable
fun AegisAppShell(
    @Suppress("UNUSED_PARAMETER") activity: FragmentActivity,
    viewModel: AegisViewModel
) {
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }
    val lifecycleOwner = LocalLifecycleOwner.current

    val isSettingsLoaded by viewModel.isSettingsLoaded.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val permissions by viewModel.permissions.collectAsStateWithLifecycle()
    val turns by viewModel.turns.collectAsStateWithLifecycle()
    val liveStatusText by viewModel.liveStatusText.collectAsStateWithLifecycle()
    val isListening by viewModel.isListening.collectAsStateWithLifecycle()
    val isSpeaking by viewModel.isSpeaking.collectAsStateWithLifecycle()
    val partialTranscript by viewModel.partialTranscript.collectAsStateWithLifecycle()
    val micAmplitude by viewModel.micAmplitude.collectAsStateWithLifecycle()
    val reminders by viewModel.reminders.collectAsStateWithLifecycle()
    val snackbarMessage by viewModel.snackbarMessage.collectAsStateWithLifecycle()
    val modelRecommendation by viewModel.modelRecommendation.collectAsStateWithLifecycle()
    val activeModelSpec by viewModel.activeModelSpec.collectAsStateWithLifecycle()
    val installedModelIds by viewModel.installedModelIds.collectAsStateWithLifecycle()
    val downloadState by viewModel.downloadState.collectAsStateWithLifecycle()
    val isModelReady by viewModel.isModelReady.collectAsStateWithLifecycle()
    val isModelLoading by viewModel.isModelLoading.collectAsStateWithLifecycle()

    // Refresh real Android permissions whenever the user returns from system Settings or another app
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshPermissions()
                viewModel.refreshHardwareProfile()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(snackbarMessage) {
        val msg = snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.consumeSnackbar()
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.onPermissionResult(PermissionRequestKey.MICROPHONE, granted)
    }

    val contactsPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.onPermissionResult(PermissionRequestKey.CONTACTS, granted)
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val granted = result[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            result[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        viewModel.onPermissionResult(PermissionRequestKey.LOCATION, granted)
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.onPermissionResult(PermissionRequestKey.CAMERA, granted)
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.onPermissionResult(PermissionRequestKey.POST_NOTIFICATIONS, granted)
    }

    fun requestPermission(key: PermissionRequestKey) {
        when (key) {
            PermissionRequestKey.MICROPHONE -> {
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
            PermissionRequestKey.CONTACTS -> {
                contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
            }
            PermissionRequestKey.LOCATION -> {
                locationPermissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            }
            PermissionRequestKey.CAMERA -> {
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            }
            PermissionRequestKey.POST_NOTIFICATIONS -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    viewModel.onPermissionResult(PermissionRequestKey.POST_NOTIFICATIONS, true)
                }
            }
            PermissionRequestKey.NOTIFICATION_LISTENER -> {
                viewModel.deviceController.openNotificationAccessSettings()
            }
            PermissionRequestKey.ACCESSIBILITY -> {
                viewModel.deviceController.openAccessibilitySettings()
            }
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(innerPadding)
        ) {
            if (!isSettingsLoaded) {
                // Brief dark canvas while DataStore loads onboarding state
                return@Box
            }

            val startDest = if (settings.hasCompletedOnboarding) ROUTE_ASSISTANT else ROUTE_ONBOARDING

            NavHost(
                navController = navController,
                startDestination = startDest,
                modifier = Modifier.fillMaxSize()
            ) {
                composable(ROUTE_ONBOARDING) {
                    OnboardingScreen(
                        permissions = permissions,
                        recommendation = modelRecommendation,
                        activeModelSpec = activeModelSpec,
                        installedModelIds = installedModelIds,
                        downloadState = downloadState,
                        isModelReady = isModelReady,
                        onDownloadModel = { viewModel.startModelDownload(activeModelSpec) },
                        onCancelDownload = { viewModel.cancelModelDownload() },
                        onRequestPermission = { requestPermission(it) },
                        onFinish = {
                            viewModel.completeOnboarding()
                            navController.navigate(ROUTE_ASSISTANT) {
                                popUpTo(ROUTE_ONBOARDING) { inclusive = true }
                                launchSingleTop = true
                            }
                        }
                    )
                }

                composable(ROUTE_ASSISTANT) {
                    MinimalAssistantScreen(
                        turns = turns,
                        liveStatusText = liveStatusText,
                        isListening = isListening,
                        isSpeaking = isSpeaking,
                        partialTranscript = partialTranscript,
                        micAmplitude = micAmplitude,
                        activeModelSpec = activeModelSpec,
                        isActiveModelInstalled = installedModelIds.contains(activeModelSpec.id),
                        isModelReady = isModelReady,
                        isModelLoading = isModelLoading,
                        downloadState = downloadState,
                        onDownloadModel = { viewModel.startModelDownload(activeModelSpec) },
                        onCancelDownload = { viewModel.cancelModelDownload() },
                        onSubmitText = { text ->
                            viewModel.submitCommand(text, CommandSource.TEXT)
                        },
                        onMicToggle = {
                            if (isListening) {
                                viewModel.stopVoice()
                            } else if (!permissions.hasMic) {
                                requestPermission(PermissionRequestKey.MICROPHONE)
                            } else {
                                viewModel.toggleVoiceListening()
                            }
                        },
                        onStopVoice = { viewModel.stopVoice() },
                        onConfirmAction = { viewModel.confirmPendingAction() },
                        onCancelPending = { viewModel.cancelPendingAction() },
                        onSelectContact = { viewModel.selectContact(it) },
                        onRecoveryClick = { option ->
                            when (option) {
                                is RecoveryOption.RequestPermission -> {
                                    viewModel.markPendingRetryForPermission(option.permission)
                                    requestPermission(option.permission)
                                }
                                is RecoveryOption.RunAlternative -> {
                                    viewModel.executeAlternativeTool(option.toolName, option.arguments)
                                }
                                is RecoveryOption.OpenSettings -> {
                                    viewModel.openDeviceSettings(option.target)
                                }
                                RecoveryOption.DownloadModel -> {
                                    viewModel.startModelDownload(activeModelSpec)
                                }
                            }
                        },
                        onNewConversation = { viewModel.startNewConversation() },
                        onOpenSettings = {
                            navController.navigate(ROUTE_SETTINGS) {
                                launchSingleTop = true
                            }
                        }
                    )
                }

                composable(ROUTE_SETTINGS) {
                    MinimalSettingsScreen(
                        permissions = permissions,
                        settings = settings,
                        reminders = reminders,
                        recommendation = modelRecommendation,
                        activeModelSpec = activeModelSpec,
                        installedModelIds = installedModelIds,
                        downloadState = downloadState,
                        isModelReady = isModelReady,
                        isModelLoading = isModelLoading,
                        onSelectModel = { viewModel.selectModel(it) },
                        onDownloadModel = { viewModel.startModelDownload(it) },
                        onCancelDownload = { viewModel.cancelModelDownload() },
                        onDeleteModel = { viewModel.deleteModel(it) },
                        onBack = { navController.popBackStack() },
                        onRequestPermission = { requestPermission(it) },
                        onSetAutoSpeak = { viewModel.setAutoSpeak(it) },
                        onSetTtsRate = { viewModel.setTtsRate(it) },
                        onDeleteReminder = { viewModel.deleteReminder(it) },
                        onClearHistory = { viewModel.clearHistory() },
                        onOpenSetupGuide = {
                            navController.navigate(ROUTE_ONBOARDING) {
                                launchSingleTop = true
                            }
                        }
                    )
                }
            }
        }
    }
}
