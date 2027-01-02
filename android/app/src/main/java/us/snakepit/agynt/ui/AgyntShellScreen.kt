package us.snakepit.agynt.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import us.snakepit.agynt.R
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonElement
import us.snakepit.agynt.acp.ChatRecoveryAction
import us.snakepit.agynt.acp.ChatRecoveryState
import us.snakepit.agynt.acp.PermissionDecision
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.ChatModeFilter
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationSearchHit
import us.snakepit.agynt.data.ExportOptions
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.data.McpServerRecord
import us.snakepit.agynt.data.PermissionRuleRecord
import us.snakepit.agynt.data.PersonaRecord
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.mcp.ActionGuardDecision
import us.snakepit.agynt.mcp.McpTestResult
import us.snakepit.agynt.mcp.ParsedMcpServer
import us.snakepit.agynt.mcp.PendingActionGuard
import us.snakepit.agynt.memory.MemoryFileEntry
import us.snakepit.agynt.memory.MemorySearchHit
import us.snakepit.agynt.memory.SkillEntry
import us.snakepit.agynt.runtime.AgyQuotaSnapshot
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.runtime.DoctorReport
import us.snakepit.agynt.security.GeneratedSshKeypair
import us.snakepit.agynt.security.StoredMcpSecret
import us.snakepit.agynt.service.UnifiedPushDistributor
import us.snakepit.agynt.ssh.RemoteAttachMode
import us.snakepit.agynt.ssh.RemoteDirEntry
import us.snakepit.agynt.ssh.SshProbeProgress
import us.snakepit.agynt.ssh.SshProbeResult
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.voice.VoiceModeUiState
import us.snakepit.agynt.voice.VoiceRecoveryAction
import us.snakepit.agynt.voice.VoiceRecoveryBannerState

enum class AgyntTab(val label: String) {
    CHAT("Chat"),
    PROJECTS("Projects"),
    MIND("Mind"),
}

@Composable
fun ShareIntakeRoute(
    share: us.snakepit.agynt.service.PendingSharePayload,
    vm: AgyntViewModel,
) {
    val activeConversationId by vm.activeConversationId.collectAsState()
    val activeConversationMode by vm.activeConversationMode.collectAsState()
    val pinnedProjects by vm.pinnedProjects.collectAsState()
    val hasActiveLocalChat = activeConversationId != null &&
        activeConversationMode == ConversationRecord.MODE_ASSISTANT_LOCAL
    ShareIntakeSheet(
        payload = share,
        workspaceDir = vm.workspaceDir,
        pinnedProjects = pinnedProjects,
        hasActiveLocalChat = hasActiveLocalChat,
        onSend = { payload, instruction, destination, useCurrentChat ->
            vm.askAgyntAboutShare(
                payload = payload,
                instruction = instruction,
                useCurrentChat = useCurrentChat,
                projectId = destination.projectId,
            )
        },
        onQueueForLater = vm::queuePendingShare,
        onSaveToNotes = vm::saveShareToNotes,
        onDismiss = vm::dismissPendingShare,
    )
}

@Composable
fun OnboardingRoute(
    bootstrapState: BootstrapState,
    vm: AgyntViewModel,
) {
    val authState by vm.authState.collectAsState()
    val bootstrapLogs by vm.bootstrapLogs.collectAsState()
    val disableSeccomp by vm.disableSeccomp.collectAsState()
    val doctorReport by vm.doctorReport.collectAsState()
    val doctorRunning by vm.doctorRunning.collectAsState()

    if (bootstrapState is BootstrapState.Ready) {
        val enabledToolGroups by vm.enabledToolGroups.collectAsState()
        val backupSoulRestoreCount by vm.backupSoulRestoreCount.collectAsState()
        val backupUiState by vm.backupUiState.collectAsState()
        val remoteHosts by vm.remoteHosts.collectAsState()
        val statusMessage by vm.statusMessage.collectAsState()
        val probeInProgress by vm.probeInProgress.collectAsState()
        val probeProgress by vm.probeProgress.collectAsState()
        val lastProbeResult by vm.lastProbeResult.collectAsState()
        val pendingTofuFingerprint by vm.pendingTofuFingerprint.collectAsState()
        val pendingHostDraft by vm.pendingHostDraft.collectAsState()
        val generatedHostKeypair by vm.generatedHostKeypair.collectAsState()
        val externalImportState by vm.externalImportState.collectAsState()

        OnboardingScreen(
            bootstrapState = bootstrapState,
            authState = authState,
            bootstrapLogs = bootstrapLogs,
            doctorReport = doctorReport,
            doctorRunning = doctorRunning,
            disableSeccomp = disableSeccomp,
            enabledToolGroups = enabledToolGroups,
            backupSoulRestoreCount = backupSoulRestoreCount,
            remoteHostCount = remoteHosts.size,
            statusMessage = statusMessage,
            probeInProgress = probeInProgress,
            probeProgress = probeProgress,
            lastProbeResult = lastProbeResult,
            pendingTofuFingerprint = pendingTofuFingerprint,
            pendingHostDraft = pendingHostDraft,
            generatedHostKeypair = generatedHostKeypair,
            onToggleDisableSeccomp = vm::setDisableSeccomp,
            onBeginSetup = vm::startBootstrap,
            onRetryBootstrap = vm::startBootstrap,
            onStartSignIn = vm::startSignIn,
            onSubmitAuthCode = vm::submitAuthCode,
            onCancelSignIn = vm::cancelSignIn,
            onRunSystemDoctor = vm::runSystemDoctor,
            onBuildRedactedBundle = vm::buildRedactedDiagnosticsBundle,
            onToggleToolGroup = vm::setToolGroupEnabled,
            onImportMemoryZip = vm::importMemoryZip,
            externalImportState = externalImportState,
            onOpenExternalImportWizard = vm::openExternalImportWizard,
            onInspectExternalImportUri = vm::inspectExternalImportUri,
            onCommitExternalImport = vm::commitExternalImport,
            onBackToExternalImportPicker = vm::resetExternalImportToPicker,
            onDismissExternalImport = vm::dismissExternalImport,
            onGenerateEd25519Key = vm::generateEd25519Keypair,
            onVerifyAndSaveHost = vm::verifyAndSaveHost,
            onConfirmTofuAndSave = vm::confirmTofuAndSave,
            onDismissTofu = vm::dismissTofu,
            onClearProbeState = vm::clearProbeState,
            onApplyPersonalization = vm::applyPersonalization,
            onCompletePersonalization = vm::completePersonalization,
            backupUiState = backupUiState,
            onRestoreFromLocalUri = vm::restoreFromLocalUri,
            onListRemoteBackupsForConfig = vm::listRemoteBackupsForConfig,
            onRestoreFromRemoteConfig = vm::restoreFromRemoteConfig,
            onDismissRestoredSshNotice = vm::dismissRestoredSshNotice,
        )
    } else {
        OnboardingScreen(
            bootstrapState = bootstrapState,
            authState = authState,
            bootstrapLogs = bootstrapLogs,
            doctorReport = doctorReport,
            doctorRunning = doctorRunning,
            disableSeccomp = disableSeccomp,
            enabledToolGroups = emptySet(),
            backupSoulRestoreCount = 0,
            remoteHostCount = 0,
            statusMessage = null,
            probeInProgress = false,
            lastProbeResult = null,
            pendingTofuFingerprint = null,
            onToggleDisableSeccomp = vm::setDisableSeccomp,
            onBeginSetup = vm::startBootstrap,
            onRetryBootstrap = vm::startBootstrap,
            onStartSignIn = vm::startSignIn,
            onSubmitAuthCode = vm::submitAuthCode,
            onCancelSignIn = vm::cancelSignIn,
            onRunSystemDoctor = vm::runSystemDoctor,
            onBuildRedactedBundle = vm::buildRedactedDiagnosticsBundle,
            onToggleToolGroup = vm::setToolGroupEnabled,
            onImportMemoryZip = vm::importMemoryZip,
            onGenerateEd25519Key = vm::generateEd25519Keypair,
            onVerifyAndSaveHost = vm::verifyAndSaveHost,
            onConfirmTofuAndSave = vm::confirmTofuAndSave,
            onDismissTofu = vm::dismissTofu,
            onClearProbeState = vm::clearProbeState,
            onApplyPersonalization = vm::applyPersonalization,
            onCompletePersonalization = vm::completePersonalization,
        )
    }
}

@Composable
fun ExportChatRoute(
    vm: AgyntViewModel,
    onSaveToDevice: (conversationId: String, title: String, options: ExportOptions) -> Unit,
    onShareFile: (conversationId: String, title: String, options: ExportOptions) -> Unit,
) {
    val exportTarget by vm.exportTargetConversation.collectAsState()
    exportTarget?.let { convo ->
        ExportChatBottomSheet(
            conversationTitle = convo.title,
            onDismiss = vm::dismissExportSheet,
            onSaveToDevice = { options ->
                vm.dismissExportSheet()
                onSaveToDevice(convo.conversationId, convo.title, options)
            },
            onShareFile = { options ->
                onShareFile(convo.conversationId, convo.title, options)
            },
        )
    }
}

internal val TABLET_RAIL_MIN_WIDTH_DP = 600.dp
internal val TABLET_CONTENT_MAX_WIDTH_DP = 840.dp
internal val TABLET_LIST_PANE_MIN_WIDTH_DP = 300.dp
internal val TABLET_LIST_PANE_MAX_WIDTH_DP = 360.dp

internal fun shouldUseNavigationRail(maxWidthDp: Float): Boolean =
    maxWidthDp >= TABLET_RAIL_MIN_WIDTH_DP.value

internal fun computeTabletListPaneWidth(availableWidthDp: Float): Dp =
    (availableWidthDp * 0.38f).dp.coerceIn(TABLET_LIST_PANE_MIN_WIDTH_DP, TABLET_LIST_PANE_MAX_WIDTH_DP)

@Composable
fun AgyntShellRoute(
    bootstrapState: BootstrapState.Ready,
    vm: AgyntViewModel,
    onStartVoiceMode: () -> Unit,
    onStartDictation: () -> Unit = {},
    onVoiceRecoveryAction: (VoiceRecoveryAction) -> Unit,
    onPlayBriefings: () -> Unit = { vm.playUnreadBriefings(isolateLocalSession = true) },
    onPlayBriefingItem: (InboxItemRecord) -> Unit = { item ->
        vm.playUnreadBriefings(startItemId = item.itemId, fallbackItem = item, isolateLocalSession = true)
    },
) {
    val colors = AgyntTheme.colors
    val activeConversationId by vm.activeConversationId.collectAsState()
    val activeMicroApp by vm.activeMicroApp.collectAsState()
    val pinnedMicroApps by vm.pinnedMicroApps.collectAsState()
    val currentTab by vm.currentTab.collectAsState()
    val unreadInboxCount by vm.unreadInboxCount.collectAsState()
    val resolvedConversationId = activeConversationId
    val tabStateHolder = rememberSaveableStateHolder()

    val microAppActions = remember(vm, pinnedMicroApps) {
        MicroAppCardActions(
            onRunMicroApp = vm::openMicroAppFromChat,
            onPinMicroApp = vm::pinMicroAppFromChat,
            isMicroAppPinned = vm::isMicroAppPinned,
        )
    }

    val currentMicroApp = activeMicroApp
    if (currentMicroApp != null) {
        MicroAppRunnerScreen(
            session = currentMicroApp,
            onClose = vm::closeMicroAppRunner,
            onTogglePin = vm::togglePinActiveMicroApp,
            onAddHomeShortcut = vm::pinActiveMicroAppToHomeScreen,
            onBridgeMessage = vm::handleMicroAppBridgeMessage,
            onResolveActionGuard = vm::resolveMicroAppActionGuard,
        )
        return
    }

    CompositionLocalProvider(LocalMicroAppActions provides microAppActions) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.chassisVoid),
    ) {
        val useRail = shouldUseNavigationRail(maxWidth.value)

        if (!useRail) {
            // Phone (< 600.dp): preserve full-screen chat push and 3-tab floating pill bottom bar
            BackHandler(enabled = currentTab == AgyntTab.CHAT && resolvedConversationId != null) {
                vm.backToHub()
            }
            BackHandler(enabled = currentTab != AgyntTab.CHAT) {
                vm.selectTab(AgyntTab.CHAT)
            }

            if (currentTab == AgyntTab.CHAT && resolvedConversationId != null) {
                Box(modifier = Modifier.fillMaxSize()) {
                    ChatConsoleRoute(
                        bootstrapState = bootstrapState,
                        activeConversationId = resolvedConversationId,
                        vm = vm,
                        showBackButton = true,
                        onStartVoiceMode = onStartVoiceMode,
                        onStartDictation = onStartDictation,
                        onVoiceRecoveryAction = onVoiceRecoveryAction,
                    )
                }
            } else {
                AgyntAdaptiveTabsScaffold(
                    currentTab = currentTab,
                    unreadInboxCount = unreadInboxCount,
                    onSelectTab = vm::selectTab,
                ) {
                    when (currentTab) {
                        AgyntTab.CHAT -> ChatsHubRoute(
                            vm = vm,
                            onStartVoiceMode = onStartVoiceMode,
                            onVoiceRecoveryAction = onVoiceRecoveryAction,
                        )
                        AgyntTab.PROJECTS -> ProjectsRoute(vm = vm)
                        AgyntTab.MIND -> MindRoute(
                            bootstrapState = bootstrapState,
                            vm = vm,
                            onPlayBriefings = onPlayBriefings,
                            onPlayBriefingItem = onPlayBriefingItem,
                        )
                    }
                }
            }
        } else {
            // Tablet / Foldable (>= 600.dp): keep NavigationRail persistent across tabs and active chats
            BackHandler(enabled = currentTab == AgyntTab.CHAT && resolvedConversationId != null) {
                vm.backToHub()
            }
            BackHandler(enabled = currentTab != AgyntTab.CHAT) {
                vm.selectTab(AgyntTab.CHAT)
            }

            AgyntAdaptiveTabsScaffold(
                currentTab = currentTab,
                unreadInboxCount = unreadInboxCount,
                onSelectTab = vm::selectTab,
                constrainContentWidth = currentTab != AgyntTab.CHAT,
            ) {
                tabStateHolder.SaveableStateProvider(currentTab) {
                    when (currentTab) {
                        AgyntTab.CHAT -> TabletChatTwoPaneContent(
                            bootstrapState = bootstrapState,
                            activeConversationId = resolvedConversationId,
                            listPaneWidth = computeTabletListPaneWidth(maxWidth.value - TABLET_RAIL_WIDTH_ESTIMATE_DP),
                            vm = vm,
                            onStartVoiceMode = onStartVoiceMode,
                            onStartDictation = onStartDictation,
                            onVoiceRecoveryAction = onVoiceRecoveryAction,
                        )
                        AgyntTab.PROJECTS -> ProjectsRoute(vm = vm)
                        AgyntTab.MIND -> MindRoute(
                            bootstrapState = bootstrapState,
                            vm = vm,
                            onPlayBriefings = onPlayBriefings,
                            onPlayBriefingItem = onPlayBriefingItem,
                        )
                    }
                }
            }
        }
    }
    }
}

private const val TABLET_RAIL_WIDTH_ESTIMATE_DP = 81f

@Composable
private fun TabletChatTwoPaneContent(
    bootstrapState: BootstrapState.Ready,
    activeConversationId: String?,
    listPaneWidth: Dp,
    vm: AgyntViewModel,
    onStartVoiceMode: () -> Unit,
    onStartDictation: () -> Unit,
    onVoiceRecoveryAction: (VoiceRecoveryAction) -> Unit,
) {
    val colors = AgyntTheme.colors
    val onNewChat = remember(vm) { { vm.startNewConversation() } }
    val onStartWithPrompt: (String) -> Unit = remember(vm) { { prompt -> vm.startNewConversation(prompt) } }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .testTag("tablet_chat_two_pane"),
    ) {
        Box(
            modifier = Modifier
                .width(listPaneWidth)
                .fillMaxHeight()
                .testTag("tablet_chat_list_pane"),
        ) {
            ChatsHubRoute(
                vm = vm,
                selectedConversationId = activeConversationId,
                isTwoPane = true,
                onStartVoiceMode = onStartVoiceMode,
                onVoiceRecoveryAction = onVoiceRecoveryAction,
            )
        }
        Box(
            modifier = Modifier
                .width(1.dp)
                .fillMaxHeight()
                .background(colors.hairline),
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .testTag("tablet_chat_detail_pane"),
        ) {
            if (activeConversationId != null) {
                key(activeConversationId) {
                    ChatConsoleRoute(
                        bootstrapState = bootstrapState,
                        activeConversationId = activeConversationId,
                        vm = vm,
                        showBackButton = false,
                        onStartVoiceMode = onStartVoiceMode,
                        onStartDictation = onStartDictation,
                        onVoiceRecoveryAction = onVoiceRecoveryAction,
                    )
                }
            } else {
                TabletChatEmptyDetailPane(
                    onStartWithPrompt = onStartWithPrompt,
                    onNewChat = onNewChat,
                )
            }
        }
    }
}

@Composable
private fun TabletChatEmptyDetailPane(
    onStartWithPrompt: (String) -> Unit,
    onNewChat: () -> Unit,
) {
    val colors = AgyntTheme.colors
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.chassisVoid)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 32.dp, vertical = 24.dp)
            .testTag("tablet_chat_empty_detail"),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = stringResource(R.string.chat_welcome_title),
                style = MaterialTheme.typography.displaySmall,
                color = colors.inkPrimary,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(R.string.chat_welcome_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.inkMuted,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(24.dp))
            StarterPromptChips(onSelectPrompt = onStartWithPrompt)
            Spacer(Modifier.height(20.dp))
            Button(
                onClick = onNewChat,
                shape = AgyntShapes.pill,
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.signalSky,
                    contentColor = colors.inkInverse,
                ),
            ) {
                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "New Chat",
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
internal fun AgyntAdaptiveTabsScaffold(
    currentTab: AgyntTab,
    unreadInboxCount: Int,
    onSelectTab: (AgyntTab) -> Unit,
    modifier: Modifier = Modifier,
    constrainContentWidth: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colors = AgyntTheme.colors
    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(colors.chassisVoid),
    ) {
        val useRail = shouldUseNavigationRail(maxWidth.value)
        if (useRail) {
            Row(modifier = Modifier.fillMaxSize()) {
                NavigationRail(
                    containerColor = colors.stratumBase,
                    contentColor = colors.inkPrimary,
                    modifier = Modifier
                        .fillMaxHeight()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .testTag("tablet_navigation_rail"),
                ) {
                    AgyntTabRailItem(
                        icon = Icons.Rounded.ChatBubbleOutline,
                        label = AgyntTab.CHAT.label,
                        selected = currentTab == AgyntTab.CHAT,
                        onClick = { onSelectTab(AgyntTab.CHAT) },
                    )
                    AgyntTabRailItem(
                        icon = Icons.Rounded.Terminal,
                        label = AgyntTab.PROJECTS.label,
                        selected = currentTab == AgyntTab.PROJECTS,
                        onClick = { onSelectTab(AgyntTab.PROJECTS) },
                    )
                    AgyntTabRailItem(
                        icon = Icons.Rounded.AutoAwesome,
                        label = AgyntTab.MIND.label,
                        selected = currentTab == AgyntTab.MIND,
                        badgeCount = unreadInboxCount,
                        onClick = { onSelectTab(AgyntTab.MIND) },
                    )
                }
                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .fillMaxHeight()
                        .background(colors.hairline),
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    Box(
                        modifier = if (constrainContentWidth) {
                            Modifier
                                .fillMaxHeight()
                                .widthIn(max = TABLET_CONTENT_MAX_WIDTH_DP)
                        } else {
                            Modifier.fillMaxSize()
                        },
                    ) {
                        content()
                    }
                }
            }
        } else {
            Box(modifier = Modifier.fillMaxSize()) {
                content()

                // Detached 3-tab floating pill bottom navigation bar
                AgyntSelectableTabBar(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = 14.dp)
                        .clip(AgyntShapes.dock)
                        .background(colors.stratumBase)
                        .border(1.dp, colors.hairline, AgyntShapes.dock)
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                        .testTag("phone_bottom_nav_bar"),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FloatingNavPillItem(
                        icon = Icons.Rounded.ChatBubbleOutline,
                        label = AgyntTab.CHAT.label,
                        selected = currentTab == AgyntTab.CHAT,
                        onClick = { onSelectTab(AgyntTab.CHAT) },
                    )
                    FloatingNavPillItem(
                        icon = Icons.Rounded.Terminal,
                        label = AgyntTab.PROJECTS.label,
                        selected = currentTab == AgyntTab.PROJECTS,
                        onClick = { onSelectTab(AgyntTab.PROJECTS) },
                    )
                    FloatingNavPillItem(
                        icon = Icons.Rounded.AutoAwesome,
                        label = AgyntTab.MIND.label,
                        selected = currentTab == AgyntTab.MIND,
                        badgeCount = unreadInboxCount,
                        onClick = { onSelectTab(AgyntTab.MIND) },
                    )
                }
            }
        }
    }
}

@Composable
private fun AgyntTabRailItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    badgeCount: Int = 0,
    onClick: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val badgeText = formatUnreadBadgeText(badgeCount)
    val itemDescription = navItemContentDescription(label, badgeCount)
    NavigationRailItem(
        selected = selected,
        onClick = onClick,
        modifier = Modifier.semantics(mergeDescendants = true) {
            contentDescription = itemDescription
        },
        icon = {
            if (badgeText != null) {
                BadgedBox(
                    badge = {
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
                                .clip(CircleShape)
                                .background(colors.signalAmber)
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = badgeText,
                                style = AgyntTextStyles.monoMicro.copy(fontWeight = FontWeight.Bold),
                                color = colors.inkInverse,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    },
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                }
            } else {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                )
            }
        },
        label = {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                softWrap = false,
            )
        },
        colors = NavigationRailItemDefaults.colors(
            selectedIconColor = colors.signalSky,
            selectedTextColor = colors.signalSky,
            indicatorColor = colors.signalSkyDim,
            unselectedIconColor = colors.inkSecondary,
            unselectedTextColor = colors.inkSecondary,
        ),
    )
}

@Composable
private fun ChatConsoleRoute(
    bootstrapState: BootstrapState.Ready,
    activeConversationId: String,
    vm: AgyntViewModel,
    showBackButton: Boolean = true,
    onStartVoiceMode: () -> Unit,
    onStartDictation: () -> Unit,
    onVoiceRecoveryAction: (VoiceRecoveryAction) -> Unit,
) {
    val sessionState by vm.sessionState.collectAsState()
    val activeConversationMode by vm.activeConversationMode.collectAsState()
    val activeHostLabel by vm.activeHostLabel.collectAsState()
    val activeWorkspacePath by vm.activeWorkspacePath.collectAsState()
    val activeAttachMode by vm.activeAttachMode.collectAsState()
    val isReconnecting by vm.isReconnecting.collectAsState()
    val isWaitingForNetwork by vm.isWaitingForNetwork.collectAsState()
    val networkStatus by vm.networkStatus.collectAsState()
    val activeOfflineQueuedPrompts by vm.activeOfflineQueuedPrompts.collectAsState()
    val activeQuotaQueuedPrompts by vm.activeQuotaQueuedPrompts.collectAsState()
    val editingOfflineQueuedPromptId by vm.editingOfflineQueuedPromptId.collectAsState()
    val runtimeAwake by vm.runtimeAwake.collectAsState()
    val bootstrapLogs by vm.bootstrapLogs.collectAsState()
    val pendingActionGuard by vm.pendingActionGuard.collectAsState()
    val remoteDiffState by vm.remoteDiffState.collectAsState()
    val remoteDiffActionBusyPath by vm.remoteDiffActionBusyPath.collectAsState()
    val remoteFiles by vm.remoteFiles.collectAsState()
    val remoteFilesLoading by vm.remoteFilesLoading.collectAsState()
    val remoteFilesError by vm.remoteFilesError.collectAsState()
    val chatRecoveryState by vm.chatRecoveryState.collectAsState()
    val voiceState by vm.voiceState.collectAsState()
    val voiceRecoveryBanner by vm.voiceRecoveryBanner.collectAsState()
    val chatNotice by vm.chatNotice.collectAsState()
    val statusMessage = chatNotice?.message
    val doctorReport by vm.doctorReport.collectAsState()
    val doctorRunning by vm.doctorRunning.collectAsState()
    val storageMetrics by vm.storageMetrics.collectAsState()
    val personas by vm.personas.collectAsState()
    val activePersonaSlug by vm.activePersonaSlug.collectAsState()
    val enabledToolGroups by vm.enabledToolGroups.collectAsState()
    val mcpServers by vm.mcpServers.collectAsState()
    val modelCatalog by vm.modelCatalog.collectAsState()
    val personaModelWarning by vm.personaModelWarning.collectAsState()
    val promptSnippets by vm.promptSnippets.collectAsState()
    val pendingScrollToMessageSeq by vm.pendingScrollToMessageSeq.collectAsState()
    val pendingInitialFindQuery by vm.pendingInitialFindQuery.collectAsState()
    val activeParentConversationId by vm.activeParentConversationId.collectAsState()
    val activeParentConversationTitle by vm.activeParentConversationTitle.collectAsState()
    val projectMemoryEnabled by vm.projectMemoryEnabled.collectAsState()
    val projectMemoryAvailableFiles by vm.projectMemoryAvailableFiles.collectAsState()
    val projectMemorySelectedFiles by vm.projectMemorySelectedFiles.collectAsState()
    val projectMemoryBrief by vm.projectMemoryBrief.collectAsState()
    val autoDistillProjectSessions by vm.autoDistillProjectSessions.collectAsState()
    val isDistillingSession by vm.isDistillingSession.collectAsState()
    val pendingMemoryFacts by vm.pendingMemoryFacts.collectAsState()
    val preFlightQuotaGuard by vm.preFlightQuotaGuard.collectAsState()
    val pendingHandoffFollowUp by vm.pendingHandoffFollowUp.collectAsState()
    val remoteHosts by vm.remoteHosts.collectAsState()
    val pinnedProjects by vm.pinnedProjects.collectAsState()
    val orchestrationBatches by vm.orchestrationBatches.collectAsState()
    val activeConversationReceipts by vm.activeConversationReceipts.collectAsState()
    val activeConversationCheckpoints by vm.activeConversationCheckpoints.collectAsState()

    val onNewChat = remember(vm) { { vm.startNewConversation() } }
    val onOpenMind = remember(vm) {
        {
            vm.selectTab(AgyntTab.MIND)
        }
    }
    val onOpenProjects = remember(vm) {
        {
            vm.selectTab(AgyntTab.PROJECTS)
        }
    }
    val onOpenConversation: (String) -> Unit = remember(vm) { { id -> vm.openConversation(id) } }
    val onRefreshStorage: () -> Unit = remember(vm) { { vm.refreshStorageUsageIfNeeded(force = false) } }
    val onExportChat: () -> Unit = remember(vm, activeConversationId) {
        { vm.requestExportConversation(activeConversationId) }
    }
    val onAppendFileMention: (String) -> Unit = remember(vm) {
        { filePath ->
            val current = vm.activeDraft.value
            val prefix = if (current.isEmpty() || current.endsWith(" ")) "" else " "
            vm.onDraftChange("$current$prefix@$filePath ")
        }
    }
    val onFollowUpHandoff: (TimelineItem.HandoffCard) -> Unit = remember(vm) {
        { card -> vm.attachHandoffFollowUp(card) }
    }

    ChatConsoleScreenContent(
        bootstrapState = bootstrapState,
        sessionState = sessionState,
        isProjectMode = activeConversationMode == ConversationRecord.MODE_PROJECT_SSH,
        isCloudMode = activeConversationMode == ConversationRecord.MODE_PROJECT_CLOUD,
        projectHostLabel = activeHostLabel,
        projectWorkspacePath = activeWorkspacePath,
        projectAttachMode = activeAttachMode,
        parentConversationId = activeParentConversationId,
        parentConversationTitle = activeParentConversationTitle,
        isReconnecting = isReconnecting,
        isOffline = !networkStatus.isOnline,
        isWaitingForNetwork = isWaitingForNetwork,
        offlineQueuedPrompts = activeOfflineQueuedPrompts,
        editingOfflineQueuedPromptId = editingOfflineQueuedPromptId,
        onEditOfflineQueuedPrompt = vm::startEditingOfflineQueuedPrompt,
        onSaveEditedOfflineQueuedPrompt = vm::saveEditedOfflineQueuedPrompt,
        onCancelEditOfflineQueuedPrompt = vm::cancelEditingOfflineQueuedPrompt,
        onSendOfflineQueuedPromptNow = vm::sendOfflineQueuedPromptNow,
        onCancelOfflineQueuedPrompt = vm::cancelOfflineQueuedPrompt,
        runtimeAwake = runtimeAwake,
        bootstrapLogs = bootstrapLogs,
        doctorReport = doctorReport,
        doctorRunning = doctorRunning,
        storageMetrics = storageMetrics,
        personas = personas,
        activePersonaSlug = activePersonaSlug,
        enabledToolGroups = enabledToolGroups,
        externalMcpServers = mcpServers,
        modelCatalog = modelCatalog,
        personaModelWarning = personaModelWarning,
        onDismissPersonaModelWarning = vm::dismissPersonaModelWarning,
        promptSnippets = promptSnippets,
        onSavePromptSnippet = vm::savePromptSnippet,
        onTogglePromptSnippetEnabled = vm::togglePromptSnippetEnabled,
        onDeletePromptSnippet = vm::deletePromptSnippet,
        pendingActionGuard = pendingActionGuard,
        remoteDiffState = remoteDiffState,
        remoteDiffActionBusyPath = remoteDiffActionBusyPath,
        remoteFiles = remoteFiles,
        remoteFilesLoading = remoteFilesLoading,
        remoteFilesError = remoteFilesError,
        chatRecoveryState = chatRecoveryState,
        onChatRecoveryAction = vm::handleChatRecoveryAction,
        onDismissChatRecovery = vm::dismissChatRecovery,
        voiceState = voiceState,
        voiceRmsLevelFlow = vm.voiceRmsLevel,
        voiceRecoveryBanner = voiceRecoveryBanner,
        conversationId = activeConversationId,
        statusMessage = statusMessage,
        noticeSeverity = chatNotice?.severity,
        pendingScrollToMessageSeq = pendingScrollToMessageSeq,
        pendingInitialFindQuery = pendingInitialFindQuery,
        onConsumePendingScrollTarget = vm::consumePendingScrollTarget,
        onExportChat = onExportChat,
        showBackButton = showBackButton,
        onBack = vm::backToHub,
        onGetCurrentDraft = remember(vm) { { vm.activeDraft.value } },
        onDraftChange = vm::onDraftChange,
        onSendPrompt = vm::sendPrompt,
        onAppendFileMention = onAppendFileMention,
        onEditAndResend = vm::editAndResendMessage,
        onRegenerateMessage = vm::regenerateAssistantMessage,
        onSwitchAssistantVersion = vm::switchAssistantVersion,
        conversationReceipts = activeConversationReceipts,
        conversationCheckpoints = activeConversationCheckpoints,
        onUndoToolReceipt = vm::undoToolReceipt,
        onForkAtMessage = vm::forkConversationAtMessage,
        onDeleteMessage = vm::deleteMessage,
        onSaveToMemory = vm::saveMessageToMemory,
        onSaveAsNote = vm::saveMessageAsNote,
        onReadAloudMessage = vm::readAloudMessage,
        onStopReadAloud = vm::stopReadAloud,
        onClearStatusMessage = vm::clearChatNotice,
        onNewChat = onNewChat,
        onOpenConversation = onOpenConversation,
        onReconnectRemote = vm::reconnectRemote,
        onToggleAttachMode = vm::toggleAttachMode,
        onFetchRemoteDiff = vm::fetchRemoteDiff,
        onStageRemoteFile = vm::stageRemoteFile,
        onUnstageRemoteFile = vm::unstageRemoteFile,
        onRevertRemoteFile = vm::revertRemoteFile,
        onFetchRemoteFiles = vm::fetchRemoteFiles,
        onRefreshRemoteFiles = { query -> vm.fetchRemoteFiles(query = query, forceRefresh = true) },
        onSelectConfigOption = vm::selectConfigOption,
        onResolvePermission = vm::resolvePermission,
        onResolveHandoffPermission = vm::resolveHandoffPermission,
        onReconnectHandoff = vm::reconnectHandoffConversation,
        onFollowUpHandoff = onFollowUpHandoff,
        orchestrationBatches = orchestrationBatches,
        onToggleBatchAutoSynthesize = vm::setBatchAutoSynthesize,
        onSynthesizeBatchNow = vm::synthesizeBatchNow,
        onResolveQuestion = vm::resolveQuestion,
        onResolveActionGuard = vm::resolveActionGuard,
        onStopVoiceMode = vm::stopVoiceMode,
        onToggleVoiceMicMuted = vm::toggleVoiceMicMuted,
        onToggleVoiceAgentMuted = vm::toggleVoiceAgentMuted,
        onCycleVoiceSpeed = vm::cycleVoiceSpeed,
        onSetVoiceMinimized = vm::setVoiceMinimized,
        onSetShowVoicePicker = vm::setShowVoicePicker,
        onSelectVoice = vm::selectVoice,
        onSelectTtsProvider = vm::setTtsProvider,
        onOpenVoiceEnginesSettings = vm::openVoiceEnginesSettings,
        onInterruptVoiceSpeaking = vm::interruptVoiceSpeaking,
        onRetryVoiceListening = vm::retryVoiceListening,
        onMarkBriefingRead = vm::markCurrentBriefingRead,
        onSkipBriefing = vm::skipBriefing,
        onFollowUpBriefing = vm::followUpCurrentBriefing,
        onDismissPriorScreenContext = vm::dismissAttachedPriorScreen,
        onToggleVoiceScreenOffCockpit = vm::setVoiceScreenOffCockpitEnabled,
        onResolveVoiceQueuedApproval = vm::resolveVoiceApprovalOnScreen,
        onSkipVoiceQueuedApproval = vm::skipToNextVoiceApproval,
        onSwitchVoiceSessionFocus = vm::switchVoiceSessionFocus,
        onVoiceRecoveryAction = onVoiceRecoveryAction,
        onDismissVoiceRecoveryBanner = vm::dismissVoiceRecoveryBanner,
        onRunSystemDoctor = vm::runSystemDoctor,
        onRefreshStorage = onRefreshStorage,
        onBuildRedactedBundle = vm::buildRedactedDiagnosticsBundle,
        onPruneBackups = vm::pruneOldBackups,
        onSignOut = vm::signOut,
        onOpenMind = onOpenMind,
        onSwitchPersona = vm::switchPersona,
        onSavePersona = vm::savePersona,
        projectMemoryEnabled = projectMemoryEnabled,
        projectMemoryAvailableFiles = projectMemoryAvailableFiles,
        projectMemorySelectedFiles = projectMemorySelectedFiles,
        projectMemoryBrief = projectMemoryBrief,
        autoDistillProjectSessions = autoDistillProjectSessions,
        isDistillingSession = isDistillingSession,
        pendingMemoryFacts = pendingMemoryFacts,
        onSetProjectMemoryEnabled = vm::setProjectMemoryEnabled,
        onToggleProjectMemoryFile = vm::toggleProjectMemoryFile,
        onRefreshProjectMemoryBrief = vm::refreshProjectMemoryBrief,
        onReadRedactedMemoryPreview = vm::readRedactedMemoryPreview,
        onDistillSessionToDailyLog = remember(vm) { { vm.distillActiveSessionToDailyLog(silent = false) } },
        onSetAutoDistillProjectSessions = vm::setAutoDistillProjectSessions,
        onApprovePendingMemoryFact = vm::approvePendingMemoryFact,
        onDismissPendingMemoryFact = vm::dismissPendingMemoryFact,
        onDismissAllPendingMemoryFacts = vm::dismissAllPendingMemoryFacts,
        preFlightQuotaGuard = preFlightQuotaGuard,
        onDismissPreFlightQuotaGuard = vm::dismissPreFlightQuotaGuard,
        onSwitchQuotaBucket = vm::switchToSiblingQuotaBucket,
        onQueuePromptForReset = vm::queuePromptForQuotaReset,
        onSendPromptAnyway = vm::sendPromptBypassingQuotaGuard,
        queuedPrompts = activeQuotaQueuedPrompts,
        onRunQueuedPromptNow = vm::runQueuedPromptNow,
        onEditQueuedPromptInComposer = vm::editQueuedPromptInComposer,
        onCancelQueuedPrompt = vm::cancelQueuedPrompt,
        pendingHandoffFollowUp = pendingHandoffFollowUp,
        onClearHandoffFollowUp = vm::clearPendingHandoffFollowUp,
        remoteHosts = remoteHosts,
        pinnedProjects = pinnedProjects,
        onHandOffToProject = vm::handOffActiveChatToProject,
        onHandOffToCloud = vm::handOffActiveChatToCloud,
        onSwitchWorkspace = vm::openPinnedProject,
        onSwitchToHostWorkspace = remember(vm) {
            { host, path -> vm.startHostChat(host, path, RemoteAttachMode.ACP_DIRECT) }
        },
        onOpenProjects = onOpenProjects,
        composer = { isStreaming, voiceActive, isEditing, onOpenRemoteFilePicker, onSubmitDraft ->
            ChatComposerRoute(
                vm = vm,
                isProjectMode = activeConversationMode == ConversationRecord.MODE_PROJECT_SSH,
                isCloudMode = activeConversationMode == ConversationRecord.MODE_PROJECT_CLOUD,
                isStreaming = isStreaming,
                voiceActive = voiceActive,
                isEditing = isEditing,
                isOffline = !networkStatus.isOnline,
                hasQueuedPrompts = activeOfflineQueuedPrompts.isNotEmpty(),
                onSubmitDraft = onSubmitDraft,
                onStartVoiceMode = onStartVoiceMode,
                onStartDictation = onStartDictation,
                onOpenRemoteFilePicker = onOpenRemoteFilePicker,
                onOpenMind = onOpenMind,
            )
        },
    )
}

@Composable
private fun ChatComposerRoute(
    vm: AgyntViewModel,
    isProjectMode: Boolean,
    isCloudMode: Boolean,
    isStreaming: Boolean,
    voiceActive: Boolean,
    isEditing: Boolean,
    isOffline: Boolean = false,
    hasQueuedPrompts: Boolean = false,
    onSubmitDraft: (String) -> Unit,
    onStartVoiceMode: () -> Unit,
    onStartDictation: () -> Unit,
    onOpenRemoteFilePicker: () -> Unit,
    onOpenMind: () -> Unit,
) {
    val activeDraft by vm.activeDraft.collectAsState()
    val stagedAttachments by vm.activeAttachments.collectAsState()
    val composerNotice by vm.composerNotice.collectAsState()
    val skills by vm.skills.collectAsState()
    val stackedSkills by vm.stackedSkills.collectAsState()
    val promptSnippets by vm.promptSnippets.collectAsState()
    val activePersonaSlug by vm.activePersonaSlug.collectAsState()
    val initialIsDictating = remember(vm) { vm.voiceState.value.isDictating }
    val voiceDictatingFlow = remember(vm) { vm.voiceState.map { it.isDictating }.distinctUntilChanged() }
    val isDictating by voiceDictatingFlow.collectAsState(initial = initialIsDictating)
    val initialAvailableCommands = remember(vm) { vm.sessionState.value.availableCommands }
    val availableCommandsFlow = remember(vm) { vm.sessionState.map { it.availableCommands }.distinctUntilChanged() }
    val availableCommands by availableCommandsFlow.collectAsState(initial = initialAvailableCommands)

    ChatComposerBar(
        draftText = activeDraft,
        stagedAttachments = stagedAttachments,
        composerNotice = composerNotice,
        skills = skills,
        stackedSkills = stackedSkills,
        availableCommands = availableCommands,
        promptSnippets = promptSnippets,
        activePersonaSlug = activePersonaSlug,
        isProjectMode = isProjectMode,
        isCloudMode = isCloudMode,
        isStreaming = isStreaming,
        voiceActive = voiceActive,
        isDictating = isDictating,
        isEditing = isEditing,
        isOffline = isOffline,
        hasQueuedPrompts = hasQueuedPrompts,
        onDraftChange = vm::onDraftChange,
        onSendPrompt = onSubmitDraft,
        onCancelTurn = vm::cancelTurn,
        onStartVoiceMode = onStartVoiceMode,
        onStopVoiceMode = vm::stopVoiceMode,
        onStartDictation = onStartDictation,
        onStopDictation = vm::stopDictation,
        onStageAttachmentUris = vm::stageAttachmentUris,
        onRemoveStagedAttachment = vm::removeStagedAttachment,
        onClearComposerNotice = vm::clearComposerNotice,
        onCreateQuickNote = vm::createQuickNote,
        onOpenRemoteFilePicker = onOpenRemoteFilePicker,
        onAddStackedSkill = vm::addStackedSkill,
        onRemoveStackedSkill = vm::removeStackedSkill,
        onTogglePromptSnippetEnabled = vm::togglePromptSnippetEnabled,
        onOpenMind = onOpenMind,
    )
}

internal var onChatsHubRouteComposedForTest: (() -> Unit)? = null

@Composable
internal fun ChatsHubRoute(
    vm: AgyntViewModel,
    selectedConversationId: String? = null,
    isTwoPane: Boolean = false,
    onStartVoiceMode: () -> Unit,
    onVoiceRecoveryAction: (VoiceRecoveryAction) -> Unit,
) {
    onChatsHubRouteComposedForTest?.invoke()
    val runtimeAwake by vm.runtimeAwake.collectAsState()
    val conversations by vm.conversations.collectAsState()
    val projectConversations by vm.projectConversations.collectAsState()
    val personas by vm.personas.collectAsState()
    val chatModeFilter by vm.chatModeFilter.collectAsState()
    val chatSearchQuery by vm.chatSearchQuery.collectAsState()
    val chatSearchResults by vm.chatSearchResults.collectAsState()
    val unreadInboxCount by vm.unreadInboxCount.collectAsState()
    val chatNotice by vm.chatNotice.collectAsState()
    val statusMessage = chatNotice?.message
    val initialVoiceActive = remember(vm) { vm.voiceState.value.isActive }
    val voiceActiveFlow = remember(vm) { vm.voiceState.map { it.isActive }.distinctUntilChanged() }
    val voiceActive by voiceActiveFlow.collectAsState(initial = initialVoiceActive)
    val voiceRecoveryBanner by vm.voiceRecoveryBanner.collectAsState()

    val onNewChat = remember(vm) { { vm.startNewConversation() } }
    val onStartWithPrompt: (String) -> Unit = remember(vm) { { prompt -> vm.startNewConversation(prompt) } }
    val onOpenInbox = remember(vm) { { vm.openMindSection(MindSection.INBOX) } }
    val onOpenConversation: (String) -> Unit = remember(vm) { { id -> vm.openConversation(id) } }
    val onOpenSearchResult: (ConversationSearchHit) -> Unit = remember(vm) {
        { hit ->
            vm.openConversation(
                conversationId = hit.conversation.conversationId,
                targetMessageSeq = hit.matchedMessageSeq,
                initialFindQuery = vm.chatSearchQuery.value,
            )
        }
    }

    ChatsHubScreen(
        runtimeAwake = runtimeAwake,
        conversations = conversations,
        projectConversations = projectConversations,
        personas = personas,
        selectedConversationId = selectedConversationId,
        isTwoPane = isTwoPane,
        modeFilter = chatModeFilter,
        searchQuery = chatSearchQuery,
        searchResults = chatSearchResults,
        unreadInboxCount = unreadInboxCount,
        statusMessage = statusMessage,
        noticeSeverity = chatNotice?.severity,
        voiceRecoveryBanner = if (!voiceActive) voiceRecoveryBanner else null,
        onVoiceRecoveryAction = onVoiceRecoveryAction,
        onDismissVoiceRecoveryBanner = vm::dismissVoiceRecoveryBanner,
        onNewChat = onNewChat,
        onStartVoiceMode = onStartVoiceMode,
        onOpenInbox = onOpenInbox,
        onMarkAllInboxRead = vm::markAllInboxRead,
        onStartWithPrompt = onStartWithPrompt,
        onSelectModeFilter = vm::setChatModeFilter,
        onSearchQueryChange = vm::setChatSearchQuery,
        onOpenConversation = onOpenConversation,
        onOpenSearchResult = onOpenSearchResult,
        onTogglePin = vm::togglePinConversation,
        onRenameConversation = vm::renameConversation,
        onExportConversation = vm::requestExportConversation,
        onDeleteConversation = vm::deleteConversation,
        onClearStatusMessage = vm::clearChatNotice,
    )
}

@Composable
private fun ProjectsRoute(
    vm: AgyntViewModel,
) {
    val remoteHosts by vm.remoteHosts.collectAsState()
    val pinnedProjects by vm.pinnedProjects.collectAsState()
    val projectConversations by vm.projectConversations.collectAsState()
    val probeInProgress by vm.probeInProgress.collectAsState()
    val probeProgress by vm.probeProgress.collectAsState()
    val lastProbeResult by vm.lastProbeResult.collectAsState()
    val pendingTofuFingerprint by vm.pendingTofuFingerprint.collectAsState()
    val pendingHostDraft by vm.pendingHostDraft.collectAsState()
    val generatedHostKeypair by vm.generatedHostKeypair.collectAsState()
    val browsingHost by vm.browsingHost.collectAsState()
    val browsingPath by vm.browsingPath.collectAsState()
    val browsingEntries by vm.browsingEntries.collectAsState()
    val browsingLoading by vm.browsingLoading.collectAsState()
    val browsingError by vm.browsingError.collectAsState()
    val projectsNotice by vm.projectsNotice.collectAsState()
    val statusMessage = projectsNotice?.message
    val cloudShareMemoryByDefault by vm.cloudShareMemoryByDefault.collectAsState()
    val runningCloudConversationId by vm.runningCloudConversationId.collectAsState()
    val hostLatenciesMs by vm.hostLatenciesMs.collectAsState()

    val onStartHostChat: (RemoteHostRecord, String, RemoteAttachMode) -> Unit = remember(vm) {
        { h, p, m ->
            vm.selectTab(AgyntTab.CHAT)
            vm.startHostChat(h, p, m)
        }
    }
    val onStartCloudChat: (String?) -> Unit = remember(vm) {
        { project ->
            vm.selectTab(AgyntTab.CHAT)
            vm.startCloudProjectChat(project)
        }
    }
    val onOpenPinnedProject: (PinnedProjectRecord) -> Unit = remember(vm) {
        { project ->
            vm.selectTab(AgyntTab.CHAT)
            vm.openPinnedProject(project)
        }
    }
    val onOpenConversation: (String) -> Unit = remember(vm) {
        { id ->
            vm.selectTab(AgyntTab.CHAT)
            vm.openConversation(id)
        }
    }
    val onPinAndOpenFolder: (RemoteHostRecord, String, String) -> Unit = remember(vm) {
        { host, label, path ->
            vm.selectTab(AgyntTab.CHAT)
            vm.pinAndOpenFolder(host, label, path)
        }
    }

    ProjectsScreen(
        hosts = remoteHosts,
        pinnedProjects = pinnedProjects,
        projectConversations = projectConversations,
        probeInProgress = probeInProgress,
        probeProgress = probeProgress,
        lastProbeResult = lastProbeResult,
        pendingTofuFingerprint = pendingTofuFingerprint,
        pendingHostDraft = pendingHostDraft,
        generatedHostKeypair = generatedHostKeypair,
        browsingHost = browsingHost,
        browsingPath = browsingPath,
        browsingEntries = browsingEntries,
        browsingLoading = browsingLoading,
        browsingError = browsingError,
        statusMessage = statusMessage,
        noticeSeverity = projectsNotice?.severity,
        onGenerateEd25519Key = vm::generateEd25519Keypair,
        onVerifyAndSaveHost = vm::verifyAndSaveHost,
        onConfirmTofuAndSave = vm::confirmTofuAndSave,
        onDismissTofu = vm::dismissTofu,
        onClearProbeState = vm::clearProbeState,
        onReverifyHost = vm::reverifyHost,
        onDeleteHost = vm::deleteHost,
        onStartHostChat = onStartHostChat,
        onStartCloudChat = onStartCloudChat,
        onPinCloudProject = vm::pinCloudProject,
        onOpenPinnedProject = onOpenPinnedProject,
        onDeletePinnedProject = vm::deletePinnedProject,
        onOpenConversation = onOpenConversation,
        onOpenFolderBrowser = vm::openFolderBrowser,
        onNavigateFolder = vm::navigateFolder,
        onCloseFolderBrowser = vm::closeFolderBrowser,
        onPinAndOpenFolder = onPinAndOpenFolder,
        onClearStatusMessage = vm::clearProjectsNotice,
        cloudShareMemoryByDefault = cloudShareMemoryByDefault,
        onSetHostShareMemoryDefault = vm::setHostShareMemoryDefault,
        onSetCloudShareMemoryDefault = vm::setCloudShareMemoryDefault,
        runningCloudConversationId = runningCloudConversationId,
        hostLatenciesMs = hostLatenciesMs,
    )
}

@Composable
private fun MindRoute(
    bootstrapState: BootstrapState.Ready,
    vm: AgyntViewModel,
    onPlayBriefings: () -> Unit,
    onPlayBriefingItem: (InboxItemRecord) -> Unit,
) {
    val selectedMindSection by vm.selectedMindSection.collectAsState()
    val updatingAgyCli by vm.updatingAgyCli.collectAsState()
    val pruningBackups by vm.pruningBackups.collectAsState()
    val compactingConversations by vm.compactingConversations.collectAsState()
    val runtimeAwake by vm.runtimeAwake.collectAsState()
    val memoryFiles by vm.memoryFiles.collectAsState()
    val memorySearchResults by vm.memorySearchResults.collectAsState()
    val memoryEditorState by vm.memoryEditorState.collectAsState()
    val zipImportPreviewState by vm.zipImportPreviewState.collectAsState()
    val consolidationState by vm.consolidationState.collectAsState()
    val memoryZipExporting by vm.memoryZipExporting.collectAsState()
    val memoryZipImporting by vm.memoryZipImporting.collectAsState()
    val pendingUndoAction by vm.pendingUndoAction.collectAsState()
    val skills by vm.skills.collectAsState()
    val skillImporting by vm.skillImporting.collectAsState()
    val personas by vm.personas.collectAsState()
    val activePersonaSlug by vm.activePersonaSlug.collectAsState()
    val modelCatalog by vm.modelCatalog.collectAsState()
    val promptSnippets by vm.promptSnippets.collectAsState()
    val mindNotice by vm.mindNotice.collectAsState()
    val statusMessage = mindNotice?.message
    val bootstrapLogs by vm.bootstrapLogs.collectAsState()
    val doctorReport by vm.doctorReport.collectAsState()
    val doctorRunning by vm.doctorRunning.collectAsState()
    val storageMetrics by vm.storageMetrics.collectAsState()
    val initialStderrTail = remember(vm) { vm.sessionState.value.stderrTail }
    val stderrTailFlow = remember(vm) { vm.sessionState.map { it.stderrTail }.distinctUntilChanged() }
    val stderrTail by stderrTailFlow.collectAsState(initial = initialStderrTail)
    val themePreset by vm.themePreset.collectAsState()
    val keepaliveEnabled by vm.keepaliveEnabled.collectAsState()
    val idleTimeoutMinutes by vm.idleTimeoutMinutes.collectAsState()
    val enabledToolGroups by vm.enabledToolGroups.collectAsState()
    val ambientScreenCaptureEnabled by vm.ambientScreenCaptureEnabled.collectAsState()
    val ambientExcludedPackages by vm.ambientExcludedPackages.collectAsState()
    val webSearchProvider by vm.webSearchProvider.collectAsState()
    val webSearchSearxngUrl by vm.webSearchSearxngUrl.collectAsState()
    val webSearchSavedKeyProviders by vm.webSearchSavedKeyProviders.collectAsState()
    val webSearchTestInProgress by vm.webSearchTestInProgress.collectAsState()
    val webSearchTestResult by vm.webSearchTestResult.collectAsState()
    LaunchedEffect(selectedMindSection) {
        if (selectedMindSection == MindSection.TOOLS) {
            vm.refreshWebSearchSavedKeys()
            vm.refreshPinnedMicroApps()
        }
    }
    val pinnedMicroApps by vm.pinnedMicroApps.collectAsState()
    val permissionRules by vm.permissionRules.collectAsState()
    val mcpServers by vm.mcpServers.collectAsState()
    val mcpConfigDirty by vm.mcpConfigDirty.collectAsState()
    val mcpTestInProgress by vm.mcpTestInProgress.collectAsState()
    val mcpTestResult by vm.mcpTestResult.collectAsState()
    val routines by vm.routines.collectAsState()
    val routineRunCounts by vm.routineRunCounts.collectAsState()
    val activeRoutineRuns by vm.activeRoutineRuns.collectAsState()
    val runningRoutineIds by vm.runningRoutineIds.collectAsState()
    val pinnedProjects by vm.pinnedProjects.collectAsState()
    val conversations by vm.conversations.collectAsState()
    val inboxItems by vm.inboxItems.collectAsState()
    val stagedActionsByInboxItem by vm.stagedActionsByInboxItem.collectAsState()
    val executingStagedActionIds by vm.executingStagedActionIds.collectAsState()
    val unreadInboxCount by vm.unreadInboxCount.collectAsState()
    val quotaSnapshot by vm.quotaSnapshot.collectAsState()
    val quotaRefreshing by vm.quotaRefreshing.collectAsState()
    val quotaAutoSyncEnabled by vm.quotaAutoSyncEnabled.collectAsState()
    val nextQuotaResetWakeupMs by vm.nextQuotaResetWakeupMs.collectAsState()
    val queuedPrompts by vm.queuedPrompts.collectAsState()
    val ntfyEnabled by vm.ntfyEnabled.collectAsState()
    val ntfyServerUrl by vm.ntfyServerUrl.collectAsState()
    val ntfyTopic by vm.ntfyTopic.collectAsState()
    val ntfyConnected by vm.ntfyConnected.collectAsState()
    val hasNtfyToken by vm.hasNtfyToken.collectAsState()
    val upEndpoint by vm.upEndpoint.collectAsState()
    val upRegistrationError by vm.upRegistrationError.collectAsState()
    val detectedPushDistributor by vm.detectedPushDistributor.collectAsState()
    val backupUiState by vm.backupUiState.collectAsState()
    val externalImportState by vm.externalImportState.collectAsState()
    val uiRecipes by vm.uiRecipes.collectAsState()
    val isRecordingUiRecipe by vm.isRecordingUiRecipe.collectAsState()
    val recordedUiRecipeStepCount by vm.recordedUiRecipeStepCount.collectAsState()
    val editingUiRecipe by vm.editingUiRecipe.collectAsState()
    val ttsProvider by vm.ttsProvider.collectAsState()
    val ttsModel by vm.ttsModel.collectAsState()
    val ttsCustomBaseUrl by vm.ttsCustomBaseUrl.collectAsState()
    val sttProvider by vm.sttProvider.collectAsState()
    val sttModel by vm.sttModel.collectAsState()
    val sttCustomBaseUrl by vm.sttCustomBaseUrl.collectAsState()
    val voiceSystemFallbackEnabled by vm.voiceSystemFallbackEnabled.collectAsState()
    val configuredVoiceKeyProviders by vm.configuredVoiceKeyProviders.collectAsState()
    val voiceState by vm.voiceState.collectAsState()
    val selectedVoiceDisplayName = remember(voiceState.selectedVoiceId, voiceState.availableVoices, ttsProvider) {
        voiceState.availableVoices
            .firstOrNull { it.id == voiceState.selectedVoiceId }
            ?.displayName
            ?: voiceState.selectedVoiceId?.takeIf { it.isNotBlank() }
            ?: if (ttsProvider == us.snakepit.agynt.voice.TtsProvider.SYSTEM) "System default" else ttsProvider.defaultVoiceId()?.ifBlank { "Default" } ?: "Default"
    }

    MindScreen(
        selectedSection = selectedMindSection,
        onSelectSection = vm::selectMindSection,
        memoryState = MindMemoryUiState(
            memoryFiles = memoryFiles,
            memorySearchResults = memorySearchResults,
            memoryEditorState = memoryEditorState,
            zipImportPreviewState = zipImportPreviewState,
            consolidationState = consolidationState,
            memoryZipExporting = memoryZipExporting,
            memoryZipImporting = memoryZipImporting,
            skills = skills,
            skillImporting = skillImporting,
            personas = personas,
            activePersonaSlug = activePersonaSlug,
            modelCatalog = modelCatalog,
            promptSnippets = promptSnippets,
        ),
        memoryActions = MindMemoryActions(
            onSearchMemory = vm::searchMemory,
            onReadMemoryFile = vm::readMemoryFile,
            onOpenMemoryEditor = vm::openMemoryEditor,
            onRetryMemoryEditor = vm::retryMemoryEditor,
            onCloseMemoryEditor = vm::closeMemoryEditor,
            onSaveMemoryFile = vm::saveMemoryFile,
            onCreateNote = vm::createNote,
            onDeleteMemoryFile = vm::deleteMemoryFile,
            onExportMemoryZip = vm::exportMemoryZip,
            onInspectMemoryZip = vm::inspectMemoryZip,
            onConfirmMemoryZipImport = vm::confirmMemoryZipImport,
            onDismissMemoryZipPreview = vm::dismissMemoryZipPreview,
            onStartMemoryConsolidation = vm::startMemoryConsolidation,
            onDismissMemoryConsolidation = vm::dismissMemoryConsolidation,
            onApplyMemoryConsolidation = vm::applyMemoryConsolidation,
            onReadPersonaInstructions = vm::readPersonaInstructions,
            onSavePersona = vm::savePersona,
            onDuplicatePersona = vm::duplicatePersona,
            onDeletePersona = vm::deletePersona,
            onStartChatWithPersona = { slug ->
                vm.selectTab(AgyntTab.CHAT)
                vm.startNewConversation(personaSlug = slug)
            },
            onSavePromptSnippet = vm::savePromptSnippet,
            onTogglePromptSnippetEnabled = vm::togglePromptSnippetEnabled,
            onDeletePromptSnippet = vm::deletePromptSnippet,
            onReadSkill = vm::readSkill,
            onReadSkillBundleFile = vm::readSkillBundleFile,
            onCreateSkill = vm::createSkill,
            onSaveSkill = vm::saveSkill,
            onToggleSkillEnabled = vm::setSkillEnabled,
            onDeleteSkill = vm::deleteSkill,
            onImportSkillMarkdown = vm::importSkillMarkdown,
            onImportSkillFile = vm::importSkillFile,
            onImportSkillFromGitHub = vm::importSkillFromGitHub,
        ),
        inboxState = MindInboxUiState(
            inboxItems = inboxItems,
            stagedActionsByInboxItem = stagedActionsByInboxItem,
            executingStagedActionIds = executingStagedActionIds,
            unreadInboxCount = unreadInboxCount,
            routines = routines,
            routineRunCounts = routineRunCounts,
            activeRoutineRuns = activeRoutineRuns,
            runningRoutineIds = runningRoutineIds,
            pinnedProjects = pinnedProjects,
            conversations = conversations,
        ),
        inboxActions = MindInboxActions(
            onOpenConversation = remember(vm) {
                { convId: String ->
                    vm.selectTab(AgyntTab.CHAT)
                    vm.openConversation(convId)
                }
            },
            onOpenInboxItem = vm::openInboxItem,
            onPlayBriefings = onPlayBriefings,
            onPlayBriefingItem = onPlayBriefingItem,
            onMarkInboxRead = vm::markInboxRead,
            onApproveStagedAction = vm::approveStagedAction,
            onAlwaysAllowStagedAction = vm::alwaysAllowStagedAction,
            onDismissStagedAction = vm::dismissStagedAction,
            onMarkAllInboxRead = vm::markAllInboxRead,
            onDeleteInboxItem = vm::deleteInboxItem,
            onSaveRoutine = vm::saveRoutine,
            onLoadRoutineRuns = vm::loadRoutineRuns,
            onClearRoutineRunsHistory = vm::clearRoutineRunsHistory,
            onToggleRoutineEnabled = vm::toggleRoutineEnabled,
            onDeleteRoutine = vm::deleteRoutine,
            onRunRoutineNow = vm::runRoutineNow,
            onStopRoutine = vm::stopRoutine,
        ),
        toolsState = MindToolsUiState(
            runtimeAwake = runtimeAwake,
            mcpPort = vm.mcpPort,
            enabledToolGroups = enabledToolGroups,
            ambientScreenCaptureEnabled = ambientScreenCaptureEnabled,
            ambientExcludedPackages = ambientExcludedPackages,
            uiRecipes = uiRecipes,
            isRecordingUiRecipe = isRecordingUiRecipe,
            recordedUiRecipeStepCount = recordedUiRecipeStepCount,
            editingUiRecipe = editingUiRecipe,
            webSearchProvider = webSearchProvider,
            webSearchSearxngUrl = webSearchSearxngUrl,
            webSearchSavedKeyProviders = webSearchSavedKeyProviders,
            webSearchTestInProgress = webSearchTestInProgress,
            webSearchTestResult = webSearchTestResult,
            permissionRules = permissionRules,
            pinnedMicroApps = pinnedMicroApps,
            mcpServers = mcpServers,
            mcpConfigDirty = mcpConfigDirty,
            mcpTestInProgress = mcpTestInProgress,
            mcpTestResult = mcpTestResult,
        ),
        toolsActions = MindToolsActions(
            onToggleToolGroup = vm::setToolGroupEnabled,
            onToggleAmbientScreenCapture = vm::setAmbientScreenCaptureEnabled,
            onAddAmbientExcludedPackage = vm::addAmbientExcludedPackage,
            onRemoveAmbientExcludedPackage = vm::removeAmbientExcludedPackage,
            onStartUiRecipeRecording = vm::startUiRecipeRecording,
            onStopUiRecipeRecording = vm::stopUiRecipeRecording,
            onEditUiRecipe = vm::openUiRecipeEditor,
            onDismissUiRecipeEditor = vm::dismissUiRecipeEditor,
            onSaveUiRecipe = vm::saveUiRecipe,
            onDeleteUiRecipe = vm::deleteUiRecipe,
            onSaveWebSearchConfig = vm::saveWebSearchConfig,
            onTestWebSearchConnection = vm::testWebSearchConnection,
            onClearWebSearchTestResult = vm::clearWebSearchTestResult,
            onRevokePermissionRule = vm::revokePermissionRule,
            onOpenMicroApp = vm::openPinnedMicroApp,
            onRenameMicroApp = vm::renameMicroApp,
            onDeleteMicroApp = vm::deleteMicroApp,
            onPinMicroAppToHomeScreen = vm::pinMicroAppToHomeScreen,
            onLoadMcpServerSecret = vm::loadMcpServerSecret,
            onSaveMcpServer = vm::saveMcpServer,
            onToggleMcpServerEnabled = vm::toggleMcpServerEnabled,
            onDeleteMcpServer = vm::deleteMcpServer,
            onTestMcpServerConnection = vm::testMcpServerConnection,
            onClearMcpTestResult = vm::clearMcpTestResult,
            onImportMcpServers = vm::importMcpServers,
            onReloadRuntimeForMcp = vm::reloadRuntimeForMcp,
        ),
        settingsState = MindSettingsUiState(
            bootstrapState = bootstrapState,
            runtimeAwake = runtimeAwake,
            themePreset = themePreset,
            keepaliveEnabled = keepaliveEnabled,
            idleTimeoutMinutes = idleTimeoutMinutes,
            backupUiState = backupUiState,
            externalImportState = externalImportState,
            ntfyEnabled = ntfyEnabled,
            ntfyServerUrl = ntfyServerUrl,
            ntfyTopic = ntfyTopic,
            ntfyConnected = ntfyConnected,
            hasNtfyToken = hasNtfyToken,
            upEndpoint = upEndpoint,
            upRegistrationError = upRegistrationError,
            detectedPushDistributor = detectedPushDistributor,
            updatingAgyCli = updatingAgyCli,
            pruningBackups = pruningBackups,
            compactingConversations = compactingConversations,
            storageMetrics = storageMetrics,
            bootstrapLogs = bootstrapLogs,
            stderrTail = stderrTail,
            doctorReport = doctorReport,
            doctorRunning = doctorRunning,
            quotaSnapshot = quotaSnapshot,
            quotaRefreshing = quotaRefreshing,
            quotaAutoSyncEnabled = quotaAutoSyncEnabled,
            nextQuotaResetWakeupMs = nextQuotaResetWakeupMs,
            queuedPrompts = queuedPrompts,
            ttsProvider = ttsProvider,
            ttsModel = ttsModel,
            ttsCustomBaseUrl = ttsCustomBaseUrl,
            sttProvider = sttProvider,
            sttModel = sttModel,
            sttCustomBaseUrl = sttCustomBaseUrl,
            voiceSystemFallbackEnabled = voiceSystemFallbackEnabled,
            configuredVoiceKeyProviders = configuredVoiceKeyProviders,
            selectedVoiceDisplayName = selectedVoiceDisplayName,
        ),
        settingsActions = MindSettingsActions(
            onSelectTheme = vm::setThemePreset,
            onToggleKeepalive = vm::setKeepaliveEnabled,
            onSelectIdleTimeout = vm::setIdleTimeoutMinutes,
            onSleepRuntimeNow = vm::sleepRuntimeNow,
            onSaveWebDavConfig = vm::saveWebDavConfig,
            onTestWebDavConnection = vm::testWebDavConnection,
            onSaveS3Config = vm::saveS3Config,
            onTestS3Connection = vm::testS3Connection,
            onBackupNow = vm::backupNowToWebDav,
            onRefreshRemoteBackups = vm::refreshRemoteBackups,
            onRestoreFromWebDav = vm::restoreFromWebDav,
            onExportEncryptedBackup = vm::exportEncryptedBackup,
            onRestoreFromLocalUri = vm::restoreFromLocalUri,
            onRollbackSnapshot = vm::rollbackToSnapshot,
            onDismissRestoredSshNotice = vm::dismissRestoredSshNotice,
            onOpenExternalImportWizard = vm::openExternalImportWizard,
            onInspectExternalImportUri = vm::inspectExternalImportUri,
            onCommitExternalImport = vm::commitExternalImport,
            onBackToExternalImportPicker = vm::resetExternalImportToPicker,
            onDismissExternalImport = vm::dismissExternalImport,
            onSaveNtfyConfig = vm::saveNtfyConfig,
            onSendTestNtfyAlert = vm::sendTestNtfyAlert,
            onRefreshPushDistributor = vm::refreshPushDistributor,
            onAutoConfigureNtfy = vm::autoConfigureWithNtfy,
            onDisconnectUnifiedPush = vm::disconnectUnifiedPush,
            onUpdateAgy = vm::updateAgyCli,
            onPruneBackups = vm::pruneOldBackups,
            onRunSystemDoctor = vm::runSystemDoctor,
            onBuildRedactedBundle = vm::buildRedactedDiagnosticsBundle,
            onCompactConversations = vm::compactConversations,
            onSignOut = vm::signOut,
            onRefreshQuota = vm::refreshQuotaUsage,
            onToggleQuotaAutoSync = vm::setQuotaAutoSyncEnabled,
            onRunQueuedPromptNow = vm::runQueuedPromptNow,
            onCancelQueuedPrompt = vm::cancelQueuedPrompt,
            onSelectTtsProvider = vm::setTtsProvider,
            onSelectTtsModel = vm::setTtsModel,
            onSaveTtsCustomBaseUrl = vm::setTtsCustomBaseUrl,
            onSelectSttProvider = vm::setSttProvider,
            onSelectSttModel = vm::setSttModel,
            onSaveSttCustomBaseUrl = vm::setSttCustomBaseUrl,
            onToggleVoiceSystemFallback = vm::setVoiceSystemFallbackEnabled,
            onSaveVoiceProviderApiKey = vm::saveVoiceProviderApiKey,
            onDeleteVoiceProviderApiKey = vm::deleteVoiceProviderApiKey,
            onTestVoicePlayback = vm::testVoicePlayback,
            onOpenVoicePicker = { vm.setShowVoicePicker(true) },
            onRefreshVoiceVaultStatus = vm::refreshVoiceVaultStatus,
        ),
        feedbackState = MindFeedbackUiState(
            statusMessage = statusMessage,
            noticeSeverity = mindNotice?.severity,
            pendingUndoAction = pendingUndoAction,
        ),
        feedbackActions = MindFeedbackActions(
            onClearStatusMessage = vm::clearMindNotice,
            onUndoPendingDeletion = vm::undoPendingDeletion,
            onClearPendingUndo = vm::clearPendingUndo,
        ),
    )

    if (voiceState.showVoicePicker) {
        VoicePickerSheet(
            voices = voiceState.availableVoices,
            selectedVoiceId = voiceState.selectedVoiceId,
            activeTtsProvider = voiceState.ttsProvider,
            onSelectTtsProvider = vm::setTtsProvider,
            ttsProviderMissingKey = voiceState.ttsProviderMissingKey,
            onOpenVoiceSettings = vm::openVoiceEnginesSettings,
            onSelectVoice = vm::selectVoice,
            onDismiss = { vm.setShowVoicePicker(false) },
        )
    }
}

internal fun formatUnreadBadgeText(unreadCount: Int): String? = when {
    unreadCount <= 0 -> null
    unreadCount > 99 -> "99+"
    else -> unreadCount.toString()
}

internal fun navItemContentDescription(label: String, badgeCount: Int): String {
    val badgeText = formatUnreadBadgeText(badgeCount) ?: return label
    return if (badgeCount == 1) {
        "$label, 1 unread alert"
    } else {
        "$label, $badgeText unread alerts"
    }
}

@Composable
private fun FloatingNavPillItem(
    icon: ImageVector,
    label: String,
    selected: Boolean,
    badgeCount: Int = 0,
    onClick: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val badgeText = formatUnreadBadgeText(badgeCount)
    val itemDescription = navItemContentDescription(label, badgeCount)
    AgyntSelectableTab(
        selected = selected,
        onClick = onClick,
        contentDescription = itemDescription,
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier
            .clip(AgyntShapes.pill)
            .background(if (selected) colors.signalSkyDim else colors.stratumBase),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) colors.signalSky else colors.inkSecondary,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) colors.signalSky else colors.inkSecondary,
            maxLines = 1,
            softWrap = false,
        )
        if (badgeText != null) {
            Box(
                modifier = Modifier
                    .defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
                    .clip(CircleShape)
                    .background(colors.signalAmber)
                    .padding(horizontal = 5.dp, vertical = 1.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = badgeText,
                    style = AgyntTextStyles.monoMicro.copy(fontWeight = FontWeight.Bold),
                    color = colors.inkInverse,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}
