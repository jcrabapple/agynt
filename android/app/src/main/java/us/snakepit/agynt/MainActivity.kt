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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import android.content.pm.PackageManager
import android.provider.Settings
import android.net.Uri
import us.snakepit.agynt.data.ConversationExporter
import us.snakepit.agynt.data.ExportFormat
import us.snakepit.agynt.data.ExportOptions
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.service.AgyntNotifications
import us.snakepit.agynt.service.ShareIntentParser
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.ui.AgyntShellRoute
import us.snakepit.agynt.ui.AgyntTab
import us.snakepit.agynt.ui.AgyntViewModel
import us.snakepit.agynt.ui.ExportChatRoute
import us.snakepit.agynt.ui.OnboardingRoute
import us.snakepit.agynt.ui.ShareIntakeRoute
import us.snakepit.agynt.voice.VoiceRecoveryAction
import us.snakepit.agynt.voice.VoiceRecoveryMode

class MainActivity : ComponentActivity() {
    private val vm: AgyntViewModel by viewModels()
    private var pendingLaunchAction by mutableStateOf<String?>(null)
    private var pendingVoiceIsolated by mutableStateOf(false)
    private var pendingOpenConversationId by mutableStateOf<String?>(null)
    private var pendingSaveExport by mutableStateOf<Pair<String, ExportOptions>?>(null)
    private var pendingAudioMode by mutableStateOf<VoiceRecoveryMode?>(null)
    private var pendingAudioIsolated by mutableStateOf(false)
    private var pendingAudioAttachPriorScreen by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) {
            restorePendingIntentState(savedInstanceState)
        } else {
            handleIncomingIntent(intent)
        }

        setContent {
            val bootstrapState by vm.bootstrapState.collectAsState()
            val themePreset by vm.themePreset.collectAsState()
            val hasCompletedPersonalization by vm.hasCompletedPersonalization.collectAsState()
            val pendingShare by vm.pendingShare.collectAsState()

            LaunchedEffect(themePreset.isLight) {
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
                val isolateSession = pendingAudioIsolated
                val attachPriorScreen = pendingAudioAttachPriorScreen
                pendingAudioMode = null
                pendingAudioIsolated = false
                pendingAudioAttachPriorScreen = false
                if (granted) {
                    if (targetMode == VoiceRecoveryMode.DICTATE) {
                        vm.startDictation()
                    } else {
                        vm.startVoiceMode(
                            isolateLocalSession = isolateSession,
                            attachPriorScreenContext = attachPriorScreen,
                        )
                    }
                } else {
                    val showRationale = ActivityCompat.shouldShowRequestPermissionRationale(
                        this@MainActivity,
                        Manifest.permission.RECORD_AUDIO,
                    )
                    vm.onAudioPermissionDenied(permanentlyDenied = !showRationale, mode = targetMode)
                }
            }
            val saveMarkdownExportLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.CreateDocument(ExportFormat.MARKDOWN.mimeType),
            ) { uri ->
                val pending = pendingSaveExport
                pendingSaveExport = null
                if (uri != null && pending != null) {
                    vm.exportConversationToUri(pending.first, pending.second, uri)
                }
            }
            val saveJsonExportLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.CreateDocument(ExportFormat.JSON.mimeType),
            ) { uri ->
                val pending = pendingSaveExport
                pendingSaveExport = null
                if (uri != null && pending != null) {
                    vm.exportConversationToUri(pending.first, pending.second, uri)
                }
            }
            val startVoiceWithPermission: (Boolean, Boolean) -> Unit = remember(audioPermissionLauncher, vm) {
                { isolateLocalSession, attachPriorScreenContext ->
                    val granted = ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.RECORD_AUDIO,
                    ) == PackageManager.PERMISSION_GRANTED
                    if (granted) {
                        vm.startVoiceMode(
                            isolateLocalSession = isolateLocalSession,
                            attachPriorScreenContext = attachPriorScreenContext,
                        )
                    } else {
                        pendingAudioMode = VoiceRecoveryMode.VOICE
                        pendingAudioIsolated = isolateLocalSession
                        pendingAudioAttachPriorScreen = attachPriorScreenContext
                        audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    }
                }
            }
            val startBriefingsPlayback: (InboxItemRecord?) -> Unit = remember(vm) {
                { item ->
                    val hasAudio = ContextCompat.checkSelfPermission(
                        this@MainActivity,
                        Manifest.permission.RECORD_AUDIO,
                    ) == PackageManager.PERMISSION_GRANTED
                    vm.playUnreadBriefings(
                        startItemId = item?.itemId,
                        fallbackItem = item,
                        isolateLocalSession = true,
                        forcePlaybackOnly = !hasAudio,
                    )
                }
            }
            val startDictationWithPermission: () -> Unit = remember(audioPermissionLauncher, vm) {
                {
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
            }
            val onVoiceRecoveryAction: (VoiceRecoveryAction) -> Unit = remember(startVoiceWithPermission, startDictationWithPermission, vm) {
                { action ->
                    val mode = vm.voiceRecoveryBanner.value?.mode ?: VoiceRecoveryMode.VOICE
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
                    } else if (mode == VoiceRecoveryMode.DICTATE) {
                        startDictationWithPermission()
                    } else {
                        startVoiceWithPermission(false, false)
                    }
                }
            }

            val isAppReady = bootstrapState is BootstrapState.Ready && hasCompletedPersonalization

            LaunchedEffect(isAppReady) {
                if (
                    isAppReady &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    !AgyntNotifications.hasNotificationPermission(this@MainActivity) &&
                    !vm.hasPromptedNotifications
                ) {
                    vm.markNotificationsPrompted()
                    notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }

            LaunchedEffect(isAppReady, pendingLaunchAction, pendingOpenConversationId) {
                if (!isAppReady) return@LaunchedEffect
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
                        LAUNCH_ACTION_VOICE,
                        LAUNCH_ACTION_AMBIENT_VOICE -> {
                            pendingVoiceIsolated = false
                            vm.selectTab(AgyntTab.CHAT)
                            startVoiceWithPermission(true, action == LAUNCH_ACTION_AMBIENT_VOICE)
                        }
                        LAUNCH_ACTION_INBOX -> {
                            vm.openMindSection(us.snakepit.agynt.ui.MindSection.INBOX)
                        }
                    }
                }
            }

            AgyntTheme(preset = themePreset) {
                if (isAppReady) {
                    AgyntShellRoute(
                        bootstrapState = bootstrapState as BootstrapState.Ready,
                        vm = vm,
                        onStartVoiceMode = { startVoiceWithPermission(false, false) },
                        onStartDictation = startDictationWithPermission,
                        onVoiceRecoveryAction = onVoiceRecoveryAction,
                        onPlayBriefings = { startBriefingsPlayback(null) },
                        onPlayBriefingItem = startBriefingsPlayback,
                    )

                    pendingShare?.let { share ->
                        ShareIntakeRoute(share = share, vm = vm)
                    }

                    ExportChatRoute(
                        vm = vm,
                        onSaveToDevice = { convoId, convoTitle, options ->
                            pendingSaveExport = convoId to options
                            val suggested = ConversationExporter.suggestFilename(convoTitle, options.format)
                            when (options.format) {
                                ExportFormat.MARKDOWN -> saveMarkdownExportLauncher.launch(suggested)
                                ExportFormat.JSON -> saveJsonExportLauncher.launch(suggested)
                            }
                        },
                        onShareFile = { convoId, convoTitle, options ->
                            vm.prepareConversationShareFile(convoId, options) { file, format ->
                                val uri = FileProvider.getUriForFile(
                                    this@MainActivity,
                                    "$packageName.fileprovider",
                                    file,
                                )
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = format.mimeType
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    putExtra(Intent.EXTRA_SUBJECT, convoTitle)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                startActivity(Intent.createChooser(shareIntent, "Share chat"))
                            }
                        },
                    )
                } else {
                    OnboardingRoute(
                        bootstrapState = bootstrapState,
                        vm = vm,
                    )
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingLaunchAction?.let { outState.putString(STATE_PENDING_LAUNCH_ACTION, it) }
        pendingOpenConversationId?.let { outState.putString(STATE_PENDING_OPEN_CONVERSATION_ID, it) }
        pendingSaveExport?.let { (convId, options) ->
            outState.putString(STATE_PENDING_EXPORT_CONV_ID, convId)
            outState.putString(STATE_PENDING_EXPORT_FORMAT, options.format.name)
            outState.putBoolean(STATE_PENDING_EXPORT_REASONING, options.includeReasoningAndTools)
        }
        pendingAudioMode?.let { outState.putString(STATE_PENDING_AUDIO_MODE, it.name) }
        outState.putBoolean(STATE_PENDING_AUDIO_ATTACH_PRIOR_SCREEN, pendingAudioAttachPriorScreen)
    }

    private fun restorePendingIntentState(savedInstanceState: Bundle) {
        pendingLaunchAction = savedInstanceState.getString(STATE_PENDING_LAUNCH_ACTION)
        pendingOpenConversationId = savedInstanceState.getString(STATE_PENDING_OPEN_CONVERSATION_ID)
        val exportConvId = savedInstanceState.getString(STATE_PENDING_EXPORT_CONV_ID)
        if (!exportConvId.isNullOrBlank()) {
            val formatName = savedInstanceState.getString(STATE_PENDING_EXPORT_FORMAT)
            val format = ExportFormat.entries.firstOrNull { it.name == formatName } ?: ExportFormat.MARKDOWN
            val includeReasoning = savedInstanceState.getBoolean(STATE_PENDING_EXPORT_REASONING, true)
            pendingSaveExport = exportConvId to ExportOptions(
                format = format,
                includeReasoningAndTools = includeReasoning,
            )
        }
        val audioModeName = savedInstanceState.getString(STATE_PENDING_AUDIO_MODE)
        if (!audioModeName.isNullOrBlank()) {
            pendingAudioMode = VoiceRecoveryMode.entries.firstOrNull { it.name == audioModeName }
        }
        pendingAudioAttachPriorScreen = savedInstanceState.getBoolean(STATE_PENDING_AUDIO_ATTACH_PRIOR_SCREEN, false)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            vm.onAppBackgrounded()
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        val share = ShareIntentParser.extract(intent, ownAuthority = "$packageName.fileprovider")
        if (share != null) {
            vm.handleIncomingShare(share)
            return
        }
        intent.getStringExtra(EXTRA_OPEN_CONVERSATION_ID)?.takeIf { it.isNotBlank() }?.let {
            pendingOpenConversationId = it
            intent.removeExtra(EXTRA_OPEN_CONVERSATION_ID)
        }
        if (intent.hasExtra(EXTRA_ISOLATE_VOICE_SESSION)) {
            pendingVoiceIsolated = intent.getBooleanExtra(EXTRA_ISOLATE_VOICE_SESSION, false)
            intent.removeExtra(EXTRA_ISOLATE_VOICE_SESSION)
        }
        intent.getStringExtra(EXTRA_LAUNCH_ACTION)?.takeIf { it.isNotBlank() }?.let {
            pendingLaunchAction = it
            intent.removeExtra(EXTRA_LAUNCH_ACTION)
        }
    }

    companion object {
        const val EXTRA_LAUNCH_ACTION = "us.snakepit.agynt.extra.LAUNCH_ACTION"
        const val EXTRA_ISOLATE_VOICE_SESSION = "us.snakepit.agynt.extra.ISOLATE_VOICE_SESSION"
        const val EXTRA_OPEN_CONVERSATION_ID = "us.snakepit.agynt.extra.OPEN_CONVERSATION_ID"
        const val LAUNCH_ACTION_NEW_CHAT = "new_chat"
        const val LAUNCH_ACTION_VOICE = "voice"
        const val LAUNCH_ACTION_AMBIENT_VOICE = "ambient_voice"
        const val LAUNCH_ACTION_INBOX = "inbox"

        internal const val STATE_PENDING_LAUNCH_ACTION = "agynt_pending_launch_action"
        internal const val STATE_PENDING_OPEN_CONVERSATION_ID = "agynt_pending_open_conversation_id"
        internal const val STATE_PENDING_EXPORT_CONV_ID = "agynt_pending_export_conv_id"
        internal const val STATE_PENDING_EXPORT_FORMAT = "agynt_pending_export_format"
        internal const val STATE_PENDING_EXPORT_REASONING = "agynt_pending_export_reasoning"
        internal const val STATE_PENDING_AUDIO_MODE = "agynt_pending_audio_mode"
        internal const val STATE_PENDING_AUDIO_ATTACH_PRIOR_SCREEN = "agynt_pending_audio_attach_prior_screen"
    }
}
