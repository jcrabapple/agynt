package us.snakepit.agynt

import android.Manifest
import android.content.Intent
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import android.content.pm.PackageManager
import android.provider.Settings
import android.net.Uri
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.service.AgyntNotifications
import us.snakepit.agynt.service.ShareIntentParser
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.ui.AgyntShellScreen
import us.snakepit.agynt.ui.AgyntTab
import us.snakepit.agynt.ui.AgyntViewModel
import us.snakepit.agynt.ui.OnboardingScreen
import us.snakepit.agynt.ui.ShareIntakeSheet
import us.snakepit.agynt.voice.VoiceRecoveryAction
import us.snakepit.agynt.voice.VoiceRecoveryMode

class MainActivity : ComponentActivity() {
    private val vm: AgyntViewModel by viewModels()
    private var pendingLaunchAction by mutableStateOf<String?>(null)
    private var pendingOpenConversationId by mutableStateOf<String?>(null)
    private var pendingAudioMode by mutableStateOf<VoiceRecoveryMode?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        handleIncomingIntent(intent)

        setContent {
            val bootstrapState by vm.bootstrapState.collectAsState()
            val authState by vm.authState.collectAsState()
            val bootstrapLogs by vm.bootstrapLogs.collectAsState()
            val sessionState by vm.sessionState.collectAsState()
            val disableSeccomp by vm.disableSeccomp.collectAsState()
            val themePreset by vm.themePreset.collectAsState()
            val currentTab by vm.currentTab.collectAsState()
            val conversations by vm.conversations.collectAsState()
            val projectConversations by vm.projectConversations.collectAsState()
            val remoteHosts by vm.remoteHosts.collectAsState()
            val pinnedProjects by vm.pinnedProjects.collectAsState()
            val activeConversationId by vm.activeConversationId.collectAsState()
            val activeConversationMode by vm.activeConversationMode.collectAsState()
            val activeHostLabel by vm.activeHostLabel.collectAsState()
            val activeWorkspacePath by vm.activeWorkspacePath.collectAsState()
            val activeAttachMode by vm.activeAttachMode.collectAsState()
            val isReconnecting by vm.isReconnecting.collectAsState()
            val activeDraft by vm.activeDraft.collectAsState()
            val activeAttachments by vm.activeAttachments.collectAsState()
            val composerNotice by vm.composerNotice.collectAsState()
            val runtimeAwake by vm.runtimeAwake.collectAsState()
            val memoryFiles by vm.memoryFiles.collectAsState()
            val memorySearchResults by vm.memorySearchResults.collectAsState()
            val statusMessage by vm.statusMessage.collectAsState()
            val keepaliveEnabled by vm.keepaliveEnabled.collectAsState()
            val idleTimeoutMinutes by vm.idleTimeoutMinutes.collectAsState()
            val enabledToolGroups by vm.enabledToolGroups.collectAsState()
            val permissionRules by vm.permissionRules.collectAsState()
            val pendingActionGuard by vm.pendingActionGuard.collectAsState()
            val pendingShare by vm.pendingShare.collectAsState()
            val probeInProgress by vm.probeInProgress.collectAsState()
            val lastProbeResult by vm.lastProbeResult.collectAsState()
            val pendingTofuFingerprint by vm.pendingTofuFingerprint.collectAsState()
            val browsingHost by vm.browsingHost.collectAsState()
            val browsingPath by vm.browsingPath.collectAsState()
            val browsingEntries by vm.browsingEntries.collectAsState()
            val browsingLoading by vm.browsingLoading.collectAsState()
            val browsingError by vm.browsingError.collectAsState()
            val remoteDiffText by vm.remoteDiffText.collectAsState()
            val remoteDiffLoading by vm.remoteDiffLoading.collectAsState()
            val remoteDiffError by vm.remoteDiffError.collectAsState()
            val remoteFiles by vm.remoteFiles.collectAsState()
            val remoteFilesLoading by vm.remoteFilesLoading.collectAsState()
            val voiceState by vm.voiceState.collectAsState()
            val voiceRecoveryBanner by vm.voiceRecoveryBanner.collectAsState()
            val routines by vm.routines.collectAsState()
            val runningRoutineIds by vm.runningRoutineIds.collectAsState()
            val inboxItems by vm.inboxItems.collectAsState()
            val unreadInboxCount by vm.unreadInboxCount.collectAsState()
            val quotaSnapshot by vm.quotaSnapshot.collectAsState()
            val quotaRefreshing by vm.quotaRefreshing.collectAsState()
            val ntfyEnabled by vm.ntfyEnabled.collectAsState()
            val ntfyServerUrl by vm.ntfyServerUrl.collectAsState()
            val ntfyTopic by vm.ntfyTopic.collectAsState()
            val ntfyConnected by vm.ntfyConnected.collectAsState()
            val hasNtfyToken by vm.hasNtfyToken.collectAsState()
            val upEndpoint by vm.upEndpoint.collectAsState()
            val upRegistrationError by vm.upRegistrationError.collectAsState()
            val detectedPushDistributor by vm.detectedPushDistributor.collectAsState()

            SideEffect {
                val barStyle = if (themePreset.isLight) {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                } else {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle,
                )
            }

            val notifPermissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission(),
            ) { }
            val audioPermissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission(),
            ) { granted ->
                val targetMode = pendingAudioMode ?: VoiceRecoveryMode.VOICE
                pendingAudioMode = null
                if (granted) {
                    if (targetMode == VoiceRecoveryMode.DICTATE) {
                        vm.startDictation()
                    } else {
                        vm.startVoiceMode()
                    }
                }
            }
            val startVoiceWithPermission: () -> Unit = {
                val granted = ContextCompat.checkSelfPermission(
                    this@MainActivity,
                    Manifest.permission.RECORD_AUDIO,
                ) == PackageManager.PERMISSION_GRANTED
                if (granted) {
                    vm.startVoiceMode()
                } else {
                    pendingAudioMode = VoiceRecoveryMode.VOICE
                    audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }
            val startDictationWithPermission: () -> Unit = {
                val granted = ContextCompat.checkSelfPermission(
                    this@MainActivity,
                    Manifest.permission.RECORD_AUDIO,
                ) == PackageManager.PERMISSION_GRANTED
                if (granted) {
                    vm.startDictation()
                } else {
                    pendingAudioMode = VoiceRecoveryMode.DICTATE
                    audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                }
            }

            LaunchedEffect(bootstrapState is BootstrapState.Ready) {
                if (
                    bootstrapState is BootstrapState.Ready &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    !AgyntNotifications.hasNotificationPermission(this@MainActivity) &&
                    !vm.hasPromptedNotifications
                ) {
                    vm.markNotificationsPrompted()
                    notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }

            LaunchedEffect(bootstrapState is BootstrapState.Ready, pendingLaunchAction, pendingOpenConversationId) {
                if (bootstrapState !is BootstrapState.Ready) return@LaunchedEffect
                val convId = pendingOpenConversationId
                if (!convId.isNullOrBlank()) {
                    pendingOpenConversationId = null
                    vm.selectTab(AgyntTab.CHAT)
                    vm.openConversation(convId)
                }
                val action = pendingLaunchAction
                if (!action.isNullOrBlank()) {
                    pendingLaunchAction = null
                    when (action) {
                        LAUNCH_ACTION_NEW_CHAT -> {
                            vm.selectTab(AgyntTab.CHAT)
                            vm.startNewConversation()
                        }
                        LAUNCH_ACTION_VOICE -> {
                            vm.selectTab(AgyntTab.CHAT)
                            startVoiceWithPermission()
                        }
                        LAUNCH_ACTION_INBOX -> {
                            vm.selectTab(AgyntTab.MIND)
                        }
                    }
                }
            }

            AgyntTheme(preset = themePreset) {
                if (bootstrapState is BootstrapState.Ready) {
                    AgyntShellScreen(
                        bootstrapState = bootstrapState as BootstrapState.Ready,
                        currentTab = currentTab,
                        activeConversationId = activeConversationId,
                        activeConversationMode = activeConversationMode,
                        activeHostLabel = activeHostLabel,
                        activeWorkspacePath = activeWorkspacePath,
                        activeAttachMode = activeAttachMode,
                        conversations = conversations,
                        projectConversations = projectConversations,
                        remoteHosts = remoteHosts,
                        pinnedProjects = pinnedProjects,
                        activeDraft = activeDraft,
                        activeAttachments = activeAttachments,
                        composerNotice = composerNotice,
                        sessionState = sessionState,
                        runtimeAwake = runtimeAwake,
                        isReconnecting = isReconnecting,
                        memoryFiles = memoryFiles,
                        memorySearchResults = memorySearchResults,
                        statusMessage = statusMessage,
                        bootstrapLogs = bootstrapLogs,
                        themePreset = themePreset,
                        keepaliveEnabled = keepaliveEnabled,
                        idleTimeoutMinutes = idleTimeoutMinutes,
                        mcpPort = vm.mcpPort,
                        enabledToolGroups = enabledToolGroups,
                        permissionRules = permissionRules,
                        pendingActionGuard = pendingActionGuard,
                        probeInProgress = probeInProgress,
                        lastProbeResult = lastProbeResult,
                        pendingTofuFingerprint = pendingTofuFingerprint,
                        browsingHost = browsingHost,
                        browsingPath = browsingPath,
                        browsingEntries = browsingEntries,
                        browsingLoading = browsingLoading,
                        browsingError = browsingError,
                        remoteDiffText = remoteDiffText,
                        remoteDiffLoading = remoteDiffLoading,
                        remoteDiffError = remoteDiffError,
                        remoteFiles = remoteFiles,
                        remoteFilesLoading = remoteFilesLoading,
                        voiceState = voiceState,
                        voiceRecoveryBanner = voiceRecoveryBanner,
                        routines = routines,
                        runningRoutineIds = runningRoutineIds,
                        inboxItems = inboxItems,
                        unreadInboxCount = unreadInboxCount,
                        quotaSnapshot = quotaSnapshot,
                        quotaRefreshing = quotaRefreshing,
                        ntfyEnabled = ntfyEnabled,
                        ntfyServerUrl = ntfyServerUrl,
                        ntfyTopic = ntfyTopic,
                        ntfyConnected = ntfyConnected,
                        hasNtfyToken = hasNtfyToken,
                        upEndpoint = upEndpoint,
                        upRegistrationError = upRegistrationError,
                        detectedPushDistributor = detectedPushDistributor,
                        onSelectTab = vm::selectTab,
                        onNewChat = { vm.startNewConversation() },
                        onStartWithPrompt = { prompt -> vm.startNewConversation(prompt) },
                        onOpenConversation = vm::openConversation,
                        onBackToHub = vm::backToHub,
                        onTogglePin = vm::togglePinConversation,
                        onRenameConversation = vm::renameConversation,
                        onDeleteConversation = vm::deleteConversation,
                        onDraftChange = vm::onDraftChange,
                        onStageAttachmentUris = vm::stageAttachmentUris,
                        onRemoveStagedAttachment = vm::removeStagedAttachment,
                        onClearComposerNotice = vm::clearComposerNotice,
                        onCreateQuickNote = vm::createQuickNote,
                        onSendPrompt = vm::sendPrompt,
                        onCancelTurn = vm::cancelTurn,
                        onReconnectRemote = vm::reconnectRemote,
                        onToggleAttachMode = vm::toggleAttachMode,
                        onFetchRemoteDiff = vm::fetchRemoteDiff,
                        onFetchRemoteFiles = vm::fetchRemoteFiles,
                        onSelectConfigOption = vm::selectConfigOption,
                        onResolvePermission = vm::resolvePermission,
                        onResolveQuestion = vm::resolveQuestion,
                        onResolveActionGuard = vm::resolveActionGuard,
                        onGenerateEd25519Key = vm::generateEd25519Keypair,
                        onVerifyAndSaveHost = vm::verifyAndSaveHost,
                        onConfirmTofuAndSave = vm::confirmTofuAndSave,
                        onDismissTofu = vm::dismissTofu,
                        onClearProbeState = vm::clearProbeState,
                        onReverifyHost = vm::reverifyHost,
                        onDeleteHost = vm::deleteHost,
                        onStartHostChat = { h, p, m -> vm.startHostChat(h, p, m) },
                        onStartCloudChat = { project -> vm.startCloudProjectChat(project) },
                        onPinCloudProject = vm::pinCloudProject,
                        onOpenPinnedProject = vm::openPinnedProject,
                        onStartVoiceMode = startVoiceWithPermission,
                        onStopVoiceMode = vm::stopVoiceMode,
                        onStartDictation = startDictationWithPermission,
                        onStopDictation = vm::stopDictation,
                        onToggleVoiceMicMuted = vm::toggleVoiceMicMuted,
                        onToggleVoiceAgentMuted = vm::toggleVoiceAgentMuted,
                        onCycleVoiceSpeed = vm::cycleVoiceSpeed,
                        onSetVoiceMinimized = vm::setVoiceMinimized,
                        onSetShowVoicePicker = vm::setShowVoicePicker,
                        onSelectVoice = vm::selectVoice,
                        onInterruptVoiceSpeaking = vm::interruptVoiceSpeaking,
                        onVoiceRecoveryAction = { action ->
                            val retryMode = voiceRecoveryBanner?.mode ?: VoiceRecoveryMode.VOICE
                            vm.dismissVoiceRecoveryBanner()
                            if (action == VoiceRecoveryAction.OPEN_SETTINGS) {
                                runCatching {
                                    startActivity(
                                        Intent(
                                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                            Uri.fromParts("package", packageName, null),
                                        ),
                                    )
                                }
                            } else if (retryMode == VoiceRecoveryMode.DICTATE) {
                                startDictationWithPermission()
                            } else {
                                startVoiceWithPermission()
                            }
                        },
                        onDismissVoiceRecoveryBanner = vm::dismissVoiceRecoveryBanner,
                        onSaveRoutine = vm::saveRoutine,
                        onToggleRoutineEnabled = vm::toggleRoutineEnabled,
                        onDeleteRoutine = vm::deleteRoutine,
                        onRunRoutineNow = vm::runRoutineNow,
                        onOpenInboxItem = vm::openInboxItem,
                        onMarkInboxRead = vm::markInboxRead,
                        onMarkAllInboxRead = vm::markAllInboxRead,
                        onDeleteInboxItem = vm::deleteInboxItem,
                        onSaveNtfyConfig = vm::saveNtfyConfig,
                        onSendTestNtfyAlert = vm::sendTestNtfyAlert,
                        onRefreshPushDistributor = vm::refreshPushDistributor,
                        onAutoConfigureNtfy = vm::autoConfigureWithNtfy,
                        onDisconnectUnifiedPush = vm::disconnectUnifiedPush,
                        onRefreshQuota = vm::refreshQuotaUsage,
                        onDeletePinnedProject = vm::deletePinnedProject,
                        onOpenFolderBrowser = vm::openFolderBrowser,
                        onNavigateFolder = vm::navigateFolder,
                        onCloseFolderBrowser = vm::closeFolderBrowser,
                        onPinAndOpenFolder = vm::pinAndOpenFolder,
                        onSearchMemory = vm::searchMemory,
                        onReadMemoryFile = vm::readMemoryFile,
                        onSaveMemoryFile = vm::saveMemoryFile,
                        onCreateNote = vm::createNote,
                        onDeleteMemoryFile = vm::deleteMemoryFile,
                        onExportMemoryZip = vm::exportMemoryZip,
                        onImportMemoryZip = vm::importMemoryZip,
                        onSelectTheme = vm::setThemePreset,
                        onToggleKeepalive = vm::setKeepaliveEnabled,
                        onSelectIdleTimeout = vm::setIdleTimeoutMinutes,
                        onToggleToolGroup = vm::setToolGroupEnabled,
                        onRevokePermissionRule = vm::revokePermissionRule,
                        onSleepRuntimeNow = vm::sleepRuntimeNow,
                        onUpdateAgy = vm::updateAgyCli,
                        onPruneBackups = vm::pruneOldBackups,
                        onCompactConversations = vm::compactConversations,
                        onSignOut = vm::signOut,
                        onClearStatusMessage = vm::clearStatusMessage,
                    )

                    pendingShare?.let { share ->
                        ShareIntakeSheet(
                            payload = share,
                            onAskAgynt = vm::askAgyntAboutShare,
                            onSaveToNotes = vm::saveShareToNotes,
                            onDismiss = vm::dismissPendingShare,
                        )
                    }
                } else {
                    OnboardingScreen(
                        bootstrapState = bootstrapState,
                        authState = authState,
                        bootstrapLogs = bootstrapLogs,
                        disableSeccomp = disableSeccomp,
                        onToggleDisableSeccomp = vm::setDisableSeccomp,
                        onBeginSetup = vm::startBootstrap,
                        onRetryBootstrap = vm::startBootstrap,
                        onStartSignIn = vm::startSignIn,
                        onSubmitAuthCode = vm::submitAuthCode,
                        onCancelSignIn = vm::cancelSignIn,
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val share = ShareIntentParser.extract(intent)
        if (share != null) {
            vm.handleIncomingShare(share)
            return
        }
        intent.getStringExtra(EXTRA_OPEN_CONVERSATION_ID)?.takeIf { it.isNotBlank() }?.let {
            pendingOpenConversationId = it
            intent.removeExtra(EXTRA_OPEN_CONVERSATION_ID)
        }
        intent.getStringExtra(EXTRA_LAUNCH_ACTION)?.takeIf { it.isNotBlank() }?.let {
            pendingLaunchAction = it
            intent.removeExtra(EXTRA_LAUNCH_ACTION)
        }
    }

    companion object {
        const val EXTRA_LAUNCH_ACTION = "us.snakepit.agynt.extra.LAUNCH_ACTION"
        const val EXTRA_OPEN_CONVERSATION_ID = "us.snakepit.agynt.extra.OPEN_CONVERSATION_ID"
        const val LAUNCH_ACTION_NEW_CHAT = "new_chat"
        const val LAUNCH_ACTION_VOICE = "voice"
        const val LAUNCH_ACTION_INBOX = "inbox"
    }
}
