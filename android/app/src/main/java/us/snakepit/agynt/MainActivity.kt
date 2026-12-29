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
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.service.AgyntNotifications
import us.snakepit.agynt.service.ShareIntentParser
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.ui.AgyntShellScreen
import us.snakepit.agynt.ui.AgyntViewModel
import us.snakepit.agynt.ui.OnboardingScreen
import us.snakepit.agynt.ui.ShareIntakeSheet

class MainActivity : ComponentActivity() {
    private val vm: AgyntViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        handleShareIntent(intent)

        setContent {
            val bootstrapState by vm.bootstrapState.collectAsState()
            val authState by vm.authState.collectAsState()
            val bootstrapLogs by vm.bootstrapLogs.collectAsState()
            val sessionState by vm.sessionState.collectAsState()
            val disableSeccomp by vm.disableSeccomp.collectAsState()
            val themePreset by vm.themePreset.collectAsState()
            val currentTab by vm.currentTab.collectAsState()
            val conversations by vm.conversations.collectAsState()
            val activeConversationId by vm.activeConversationId.collectAsState()
            val activeDraft by vm.activeDraft.collectAsState()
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

            AgyntTheme(preset = themePreset) {
                if (bootstrapState is BootstrapState.Ready) {
                    AgyntShellScreen(
                        bootstrapState = bootstrapState as BootstrapState.Ready,
                        currentTab = currentTab,
                        activeConversationId = activeConversationId,
                        conversations = conversations,
                        activeDraft = activeDraft,
                        sessionState = sessionState,
                        runtimeAwake = runtimeAwake,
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
                        onSelectTab = vm::selectTab,
                        onNewChat = { vm.startNewConversation() },
                        onStartWithPrompt = { prompt -> vm.startNewConversation(prompt) },
                        onOpenConversation = vm::openConversation,
                        onBackToHub = vm::backToHub,
                        onTogglePin = vm::togglePinConversation,
                        onRenameConversation = vm::renameConversation,
                        onDeleteConversation = vm::deleteConversation,
                        onDraftChange = vm::onDraftChange,
                        onSendPrompt = vm::sendPrompt,
                        onCancelTurn = vm::cancelTurn,
                        onSelectConfigOption = vm::selectConfigOption,
                        onResolvePermission = vm::resolvePermission,
                        onResolveQuestion = vm::resolveQuestion,
                        onResolveActionGuard = vm::resolveActionGuard,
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
        handleShareIntent(intent)
    }

    private fun handleShareIntent(intent: Intent?) {
        val payload = ShareIntentParser.extract(intent) ?: return
        vm.handleIncomingShare(payload)
    }
}
