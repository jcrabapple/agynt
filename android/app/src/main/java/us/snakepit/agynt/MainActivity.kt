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
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.provider.Settings
import android.net.Uri
import java.io.File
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
import us.snakepit.agynt.ui.LaunchScreen
import us.snakepit.agynt.ui.LaunchSplashScreen
import us.snakepit.agynt.ui.OnboardingRoute
import us.snakepit.agynt.ui.ShareIntakeRoute
import us.snakepit.agynt.voice.VoiceRecoveryAction
import us.snakepit.agynt.voice.VoiceRecoveryMode

class MainActivity : ComponentActivity() {
    private val vm: AgyntViewModel by viewModels()
    internal var pendingLaunchAction by mutableStateOf<String?>(null)
    private var pendingLaunchMicroAppId by mutableStateOf<String?>(null)
    private var pendingVoiceIsolated by mutableStateOf(false)
    private var pendingOpenConversationId by mutableStateOf<String?>(null)
    private var pendingReminderTitle by mutableStateOf<String?>(null)
    private var pendingReminderNotes by mutableStateOf<String?>(null)
    private var pendingSaveExport by mutableStateOf<Pair<String, ExportOptions>?>(null)
    private var pendingAudioMode by mutableStateOf<VoiceRecoveryMode?>(null)
    private var pendingAudioIsolated by mutableStateOf(false)
    private var pendingAudioAttachPriorScreen by mutableStateOf(false)
    private var pendingRoutedShare by mutableStateOf<PendingRoutedShare?>(null)
    internal var pendingCameraPath by mutableStateOf<String?>(null)
    internal var pendingCameraResumeVoice by mutableStateOf(false)
    internal var pendingStartVoiceAfterReady by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        splashScreen.setKeepOnScreenCondition { !vm.isPreferencesLoaded.value || vm.keepSplashOnScreen.value }
        if (savedInstanceState != null) {
            restorePendingIntentState(savedInstanceState)
        } else {
            handleIncomingIntent(intent)
        }

        setContent {
            val bootstrapState by vm.bootstrapState.collectAsState()
            val themePreset by vm.themePreset.collectAsState()
            val launchScreen by vm.launchScreen.collectAsState()
            val splashTimedOut by vm.splashTimedOut.collectAsState()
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

            val isAppReady = launchScreen == LaunchScreen.SHELL && bootstrapState is BootstrapState.Ready

            val takePictureLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.TakePicture(),
            ) { success ->
                val capturedPath = pendingCameraPath
                val resumeVoice = pendingCameraResumeVoice
                pendingCameraPath = null
                pendingCameraResumeVoice = false
                if (capturedPath != null) {
                    val file = File(capturedPath)
                    if (success && file.isFile && file.length() > 0L) {
                        runCatching {
                            FileProvider.getUriForFile(
                                this@MainActivity,
                                "$packageName.fileprovider",
                                file,
                            )
                        }.onSuccess { uri ->
                            vm.stageAttachmentUris(
                                uris = listOf(uri),
                                ensureConversationIfMissing = true,
                            ) { addedCount ->
                                val attached = addedCount > 0
                                if (vm.voiceState.value.isActive) {
                                    vm.completeVoiceCameraCapture(photoAttached = attached)
                                } else {
                                    vm.completeVoiceCameraCapture(photoAttached = false)
                                    if (resumeVoice && attached) {
                                        if (isAppReady) {
                                            startVoiceWithPermission(false, false)
                                        } else {
                                            pendingStartVoiceAfterReady = true
                                        }
                                    }
                                }
                            }
                        }.onFailure {
                            runCatching { file.delete() }
                            vm.completeVoiceCameraCapture(photoAttached = false)
                        }
                    } else {
                        runCatching { file.delete() }
                        vm.completeVoiceCameraCapture(photoAttached = false)
                    }
                } else {
                    vm.completeVoiceCameraCapture(photoAttached = false)
                }
            }

            val launchVoiceCameraCapture: (Boolean) -> Unit = remember(takePictureLauncher, vm) {
                { resumeVoiceIfInactive ->
                    var photoFile: File? = null
                    try {
                        val cameraDir = File(cacheDir, "camera").apply { mkdirs() }
                        photoFile = File(cameraDir, "capture_${System.currentTimeMillis()}.jpg")
                        val uri = FileProvider.getUriForFile(
                            this@MainActivity,
                            "$packageName.fileprovider",
                            photoFile,
                        )
                        pendingCameraPath = photoFile.absolutePath
                        pendingCameraResumeVoice = resumeVoiceIfInactive
                        vm.beginVoiceCameraCapture()
                        takePictureLauncher.launch(uri)
                    } catch (_: ActivityNotFoundException) {
                        photoFile?.let { runCatching { it.delete() } }
                        pendingCameraPath = null
                        pendingCameraResumeVoice = false
                        vm.completeVoiceCameraCapture(photoAttached = false)
                    } catch (_: Throwable) {
                        photoFile?.let { runCatching { it.delete() } }
                        pendingCameraPath = null
                        pendingCameraResumeVoice = false
                        vm.completeVoiceCameraCapture(photoAttached = false)
                    }
                }
            }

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

            LaunchedEffect(
                isAppReady,
                pendingLaunchAction,
                pendingLaunchMicroAppId,
                pendingOpenConversationId,
                pendingReminderTitle,
                pendingRoutedShare,
                pendingStartVoiceAfterReady,
            ) {
                if (!isAppReady) return@LaunchedEffect
                if (pendingStartVoiceAfterReady) {
                    pendingStartVoiceAfterReady = false
                    startVoiceWithPermission(false, false)
                }
                val launchMicroAppId = pendingLaunchMicroAppId
                if (!launchMicroAppId.isNullOrBlank()) {
                    pendingLaunchMicroAppId = null
                    vm.openPinnedMicroApp(launchMicroAppId)
                }
                val routedShare = pendingRoutedShare
                if (routedShare != null) {
                    pendingRoutedShare = null
                    vm.dispatchRoutedShare(
                        shareId = routedShare.shareId,
                        prompt = routedShare.prompt,
                        projectId = routedShare.projectId,
                        useCurrentChat = routedShare.useCurrentChat,
                    )
                }
                val convId = pendingOpenConversationId
                if (!convId.isNullOrBlank()) {
                    pendingOpenConversationId = null
                    pendingReminderTitle = null
                    pendingReminderNotes = null
                    vm.selectTab(AgyntTab.CHAT)
                    vm.openConversation(convId)
                } else {
                    val remTitle = pendingReminderTitle
                    if (!remTitle.isNullOrBlank()) {
                        val remNotes = pendingReminderNotes.orEmpty()
                        pendingReminderTitle = null
                        pendingReminderNotes = null
                        vm.selectTab(AgyntTab.CHAT)
                        vm.startNewConversation(
                            initialPrompt = buildReminderFollowupPrompt(remTitle, remNotes),
                            initialTitle = "Reminder: $remTitle".take(80),
                        )
                    }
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
                        LAUNCH_ACTION_SNAP_ASK -> {
                            pendingVoiceIsolated = false
                            vm.selectTab(AgyntTab.CHAT)
                            vm.startNewConversation()
                            launchVoiceCameraCapture(true)
                        }
                        LAUNCH_ACTION_INBOX -> {
                            vm.openMindSection(us.snakepit.agynt.ui.MindSection.INBOX)
                        }
                    }
                }
            }

            AgyntTheme(preset = themePreset) {
                when {
                    launchScreen == LaunchScreen.SPLASH -> {
                        LaunchSplashScreen(showSlowStartIndicator = splashTimedOut)
                    }
                    isAppReady -> {
                        AgyntShellRoute(
                            bootstrapState = bootstrapState as BootstrapState.Ready,
                            vm = vm,
                            onStartVoiceMode = { startVoiceWithPermission(false, false) },
                            onStartDictation = startDictationWithPermission,
                            onVoiceRecoveryAction = onVoiceRecoveryAction,
                            onPlayBriefings = { startBriefingsPlayback(null) },
                            onPlayBriefingItem = startBriefingsPlayback,
                            onSnapPhotoFromVoice = { launchVoiceCameraCapture(true) },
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
                    }
                    else -> {
                        OnboardingRoute(
                            bootstrapState = bootstrapState,
                            vm = vm,
                        )
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingLaunchAction?.let { outState.putString(STATE_PENDING_LAUNCH_ACTION, it) }
        pendingLaunchMicroAppId?.let { outState.putString(STATE_PENDING_LAUNCH_MICROAPP_ID, it) }
        pendingOpenConversationId?.let { outState.putString(STATE_PENDING_OPEN_CONVERSATION_ID, it) }
        pendingReminderTitle?.let { outState.putString(STATE_PENDING_REMINDER_TITLE, it) }
        pendingReminderNotes?.let { outState.putString(STATE_PENDING_REMINDER_NOTES, it) }
        pendingSaveExport?.let { (convId, options) ->
            outState.putString(STATE_PENDING_EXPORT_CONV_ID, convId)
            outState.putString(STATE_PENDING_EXPORT_FORMAT, options.format.name)
            outState.putBoolean(STATE_PENDING_EXPORT_REASONING, options.includeReasoningAndTools)
        }
        pendingAudioMode?.let { outState.putString(STATE_PENDING_AUDIO_MODE, it.name) }
        outState.putBoolean(STATE_PENDING_AUDIO_ATTACH_PRIOR_SCREEN, pendingAudioAttachPriorScreen)
        pendingRoutedShare?.let { routed ->
            routed.shareId?.let { outState.putString(STATE_PENDING_SHARE_ROUTE_ID, it) }
            outState.putString(STATE_PENDING_SHARE_ROUTE_PROMPT, routed.prompt)
            routed.projectId?.let { outState.putString(STATE_PENDING_SHARE_ROUTE_PROJECT_ID, it) }
            outState.putBoolean(STATE_PENDING_SHARE_ROUTE_USE_CURRENT_CHAT, routed.useCurrentChat)
        }
        pendingCameraPath?.let { outState.putString(STATE_PENDING_CAMERA_PATH, it) }
        outState.putBoolean(STATE_PENDING_CAMERA_RESUME_VOICE, pendingCameraResumeVoice)
        outState.putBoolean(STATE_PENDING_START_VOICE_AFTER_READY, pendingStartVoiceAfterReady)
    }

    internal fun restorePendingIntentState(savedInstanceState: Bundle) {
        pendingLaunchAction = savedInstanceState.getString(STATE_PENDING_LAUNCH_ACTION)
        pendingLaunchMicroAppId = savedInstanceState.getString(STATE_PENDING_LAUNCH_MICROAPP_ID)
        pendingOpenConversationId = savedInstanceState.getString(STATE_PENDING_OPEN_CONVERSATION_ID)
        pendingReminderTitle = savedInstanceState.getString(STATE_PENDING_REMINDER_TITLE)
        pendingReminderNotes = savedInstanceState.getString(STATE_PENDING_REMINDER_NOTES)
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
        val routedPrompt = savedInstanceState.getString(STATE_PENDING_SHARE_ROUTE_PROMPT)
        if (!routedPrompt.isNullOrBlank()) {
            pendingRoutedShare = PendingRoutedShare(
                shareId = savedInstanceState.getString(STATE_PENDING_SHARE_ROUTE_ID),
                prompt = routedPrompt,
                projectId = savedInstanceState.getString(STATE_PENDING_SHARE_ROUTE_PROJECT_ID),
                useCurrentChat = savedInstanceState.getBoolean(STATE_PENDING_SHARE_ROUTE_USE_CURRENT_CHAT, false),
            )
        }
        pendingCameraPath = savedInstanceState.getString(STATE_PENDING_CAMERA_PATH)
        pendingCameraResumeVoice = savedInstanceState.getBoolean(STATE_PENDING_CAMERA_RESUME_VOICE, false)
        pendingStartVoiceAfterReady = savedInstanceState.getBoolean(STATE_PENDING_START_VOICE_AFTER_READY, false)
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

    internal fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        // Always strip spoofed/legacy raw reminder extras from external callers.
        intent.removeExtra(EXTRA_REMINDER_ID)
        intent.removeExtra(EXTRA_REMINDER_TITLE)
        intent.removeExtra(EXTRA_REMINDER_NOTES)
        if (intent.hasExtra(EXTRA_SHARE_ROUTE_TOKEN)) {
            val routedToken = intent.getStringExtra(EXTRA_SHARE_ROUTE_TOKEN)
            intent.removeExtra(EXTRA_SHARE_ROUTE_TOKEN)
            val routed = RoutedShareHandoffStore.consume(routedToken)
            if (routed != null && routed.prompt.isNotBlank()) {
                pendingRoutedShare = routed
            }
            return
        }
        if (intent.hasExtra(EXTRA_REMINDER_HANDOFF_TOKEN)) {
            val reminderToken = intent.getStringExtra(EXTRA_REMINDER_HANDOFF_TOKEN)
            intent.removeExtra(EXTRA_REMINDER_HANDOFF_TOKEN)
            val handoff = ReminderHandoffStore.consume(reminderToken)
            if (handoff != null) {
                if (!handoff.conversationId.isNullOrBlank()) {
                    pendingOpenConversationId = handoff.conversationId
                    pendingReminderTitle = null
                    pendingReminderNotes = null
                } else if (!handoff.title.isNullOrBlank()) {
                    pendingReminderTitle = handoff.title
                    pendingReminderNotes = handoff.notes.orEmpty()
                }
            }
            return
        }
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
        intent.getStringExtra(EXTRA_LAUNCH_MICROAPP_ID)?.takeIf { it.isNotBlank() }?.let {
            pendingLaunchMicroAppId = it
            intent.removeExtra(EXTRA_LAUNCH_MICROAPP_ID)
        }
        intent.getStringExtra(EXTRA_LAUNCH_ACTION)?.takeIf { it.isNotBlank() }?.let {
            pendingLaunchAction = it
            intent.removeExtra(EXTRA_LAUNCH_ACTION)
        }
    }

    companion object {
        const val EXTRA_LAUNCH_ACTION = "us.snakepit.agynt.extra.LAUNCH_ACTION"
        const val EXTRA_LAUNCH_MICROAPP_ID = "us.snakepit.agynt.extra.LAUNCH_MICROAPP_ID"
        const val EXTRA_ISOLATE_VOICE_SESSION = "us.snakepit.agynt.extra.ISOLATE_VOICE_SESSION"
        const val EXTRA_OPEN_CONVERSATION_ID = "us.snakepit.agynt.extra.OPEN_CONVERSATION_ID"
        internal const val EXTRA_SHARE_ROUTE_TOKEN = "us.snakepit.agynt.extra.SHARE_ROUTE_TOKEN"
        internal const val EXTRA_REMINDER_HANDOFF_TOKEN = "us.snakepit.agynt.extra.REMINDER_HANDOFF_TOKEN"
        const val EXTRA_REMINDER_ID = "us.snakepit.agynt.extra.REMINDER_ID"
        const val EXTRA_REMINDER_TITLE = "us.snakepit.agynt.extra.REMINDER_TITLE"
        const val EXTRA_REMINDER_NOTES = "us.snakepit.agynt.extra.REMINDER_NOTES"
        const val LAUNCH_ACTION_NEW_CHAT = "new_chat"
        const val LAUNCH_ACTION_VOICE = "voice"
        const val LAUNCH_ACTION_AMBIENT_VOICE = "ambient_voice"
        const val LAUNCH_ACTION_SNAP_ASK = "snap_ask"
        const val LAUNCH_ACTION_INBOX = "inbox"

        internal const val STATE_PENDING_LAUNCH_ACTION = "agynt_pending_launch_action"
        internal const val STATE_PENDING_LAUNCH_MICROAPP_ID = "agynt_pending_launch_microapp_id"
        internal const val STATE_PENDING_OPEN_CONVERSATION_ID = "agynt_pending_open_conversation_id"
        internal const val STATE_PENDING_REMINDER_TITLE = "agynt_pending_reminder_title"
        internal const val STATE_PENDING_REMINDER_NOTES = "agynt_pending_reminder_notes"

        internal fun buildReminderFollowupPrompt(title: String, notes: String): String = buildString {
            append("Help me follow up on this reminder:\n\n**")
            append(title.trim())
            append("**")
            if (notes.isNotBlank()) {
                append('\n')
                append(notes.trim())
            }
        }
        internal const val STATE_PENDING_EXPORT_CONV_ID = "agynt_pending_export_conv_id"
        internal const val STATE_PENDING_EXPORT_FORMAT = "agynt_pending_export_format"
        internal const val STATE_PENDING_EXPORT_REASONING = "agynt_pending_export_reasoning"
        internal const val STATE_PENDING_AUDIO_MODE = "agynt_pending_audio_mode"
        internal const val STATE_PENDING_AUDIO_ATTACH_PRIOR_SCREEN = "agynt_pending_audio_attach_prior_screen"
        internal const val STATE_PENDING_SHARE_ROUTE_ID = "agynt_pending_share_route_id"
        internal const val STATE_PENDING_SHARE_ROUTE_PROMPT = "agynt_pending_share_route_prompt"
        internal const val STATE_PENDING_SHARE_ROUTE_PROJECT_ID = "agynt_pending_share_route_project_id"
        internal const val STATE_PENDING_SHARE_ROUTE_USE_CURRENT_CHAT = "agynt_pending_share_route_use_current_chat"
        internal const val STATE_PENDING_CAMERA_PATH = "agynt_pending_camera_path"
        internal const val STATE_PENDING_CAMERA_RESUME_VOICE = "agynt_pending_camera_resume_voice"
        internal const val STATE_PENDING_START_VOICE_AFTER_READY = "agynt_pending_start_voice_after_ready"

        fun createRoutedShareIntent(
            context: android.content.Context,
            shareId: String?,
            prompt: String,
            projectId: String? = null,
            useCurrentChat: Boolean = false,
        ): Intent = Intent(context, MainActivity::class.java).apply {
            val normalizedPrompt = prompt.takeIf { it.isNotBlank() }
            if (normalizedPrompt != null) {
                val token = RoutedShareHandoffStore.register(
                    PendingRoutedShare(
                        shareId = shareId?.takeIf { it.isNotBlank() },
                        prompt = normalizedPrompt,
                        projectId = projectId?.takeIf { it.isNotBlank() },
                        useCurrentChat = useCurrentChat,
                    ),
                )
                putExtra(EXTRA_SHARE_ROUTE_TOKEN, token)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }

        internal fun createReminderHandoffIntent(
            context: android.content.Context,
            handoff: PendingReminderHandoff?,
        ): Intent = Intent(context, MainActivity::class.java).apply {
            if (handoff != null && (!handoff.conversationId.isNullOrBlank() || !handoff.title.isNullOrBlank())) {
                val token = ReminderHandoffStore.register(handoff)
                putExtra(EXTRA_REMINDER_HANDOFF_TOKEN, token)
            }
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
    }
}
