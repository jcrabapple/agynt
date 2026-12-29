package us.snakepit.agynt

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.viewmodel.compose.viewModel
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.ui.AgyntShellScreen
import us.snakepit.agynt.ui.AgyntViewModel
import us.snakepit.agynt.ui.OnboardingScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)

        setContent {
            val vm: AgyntViewModel = viewModel()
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
                        onSleepRuntimeNow = vm::sleepRuntimeNow,
                        onUpdateAgy = vm::updateAgyCli,
                        onPruneBackups = vm::pruneOldBackups,
                        onCompactConversations = vm::compactConversations,
                        onSignOut = vm::signOut,
                        onClearStatusMessage = vm::clearStatusMessage,
                    )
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
}
