package us.snakepit.agynt.ui

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedSecureTextField
import us.snakepit.agynt.R
import us.snakepit.agynt.backup.CloudBackupConfig
import us.snakepit.agynt.backup.CloudBackupProviderType
import us.snakepit.agynt.backup.PortablePreferences
import us.snakepit.agynt.backup.RemoteBackupEntry
import us.snakepit.agynt.backup.RestoreMode
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.memory.AssistantTone
import us.snakepit.agynt.memory.PersonalizationRules
import us.snakepit.agynt.runtime.AuthUiState
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.runtime.DoctorReport
import us.snakepit.agynt.security.GeneratedSshKeypair
import us.snakepit.agynt.service.AgyntNotifications
import us.snakepit.agynt.ssh.SshProbeProgress
import us.snakepit.agynt.ssh.SshProbeResult
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.ui.controllers.NoticeSeverity
import us.snakepit.agynt.ui.controllers.ScopedNoticeChannel

internal enum class CalendarPermissionLevel {
    NONE,
    READ_ONLY,
    WRITE_ONLY,
    FULL,
}

internal fun resolveCalendarPermissionLevel(
    canRead: Boolean,
    canWrite: Boolean,
): CalendarPermissionLevel = when {
    canRead && canWrite -> CalendarPermissionLevel.FULL
    canRead -> CalendarPermissionLevel.READ_ONLY
    canWrite -> CalendarPermissionLevel.WRITE_ONLY
    else -> CalendarPermissionLevel.NONE
}

internal fun checkCalendarPermissionLevel(context: Context): CalendarPermissionLevel {
    val canRead = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.READ_CALENDAR,
    ) == PackageManager.PERMISSION_GRANTED
    val canWrite = ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.WRITE_CALENDAR,
    ) == PackageManager.PERMISSION_GRANTED
    return resolveCalendarPermissionLevel(canRead, canWrite)
}

internal fun calendarPartialAccessMessage(level: CalendarPermissionLevel): String? = when (level) {
    CalendarPermissionLevel.FULL -> null
    CalendarPermissionLevel.READ_ONLY ->
        "Partial access: Read Calendar granted, Write Calendar denied (creating events will fail)."
    CalendarPermissionLevel.WRITE_ONLY ->
        "Partial access: Write Calendar granted, Read Calendar denied (listing events will fail)."
    CalendarPermissionLevel.NONE ->
        "Calendar permissions are denied in Android Settings."
}

internal fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

internal fun openAppNotificationSettings(context: Context) {
    val notifIntent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(notifIntent) }.onFailure {
        openAppDetailsSettings(context)
    }
}

internal fun openAppDetailsSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null),
    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

internal fun launchAuthUrlWithFallback(
    customTabsLaunch: () -> Unit,
    viewIntentLaunch: () -> Unit,
): Boolean {
    if (runCatching { customTabsLaunch() }.isSuccess) return true
    return runCatching { viewIntentLaunch() }.isSuccess
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun OnboardingScreen(
    bootstrapState: BootstrapState,
    authState: AuthUiState,
    bootstrapLogs: List<String>,
    doctorReport: DoctorReport?,
    doctorRunning: Boolean,
    disableSeccomp: Boolean,
    enabledToolGroups: Set<PhoneToolGroup>,
    backupSoulRestoreCount: Int,
    remoteHostCount: Int,
    statusMessage: String?,
    noticeSeverity: NoticeSeverity? = null,
    probeInProgress: Boolean,
    probeProgress: SshProbeProgress = SshProbeProgress(),
    lastProbeResult: SshProbeResult?,
    pendingTofuFingerprint: Pair<String, String>?,
    pendingHostDraft: HostDraftRequest? = null,
    generatedHostKeypair: GeneratedSshKeypair? = null,
    onToggleDisableSeccomp: (Boolean) -> Unit,
    onBeginSetup: () -> Unit,
    onRetryBootstrap: () -> Unit,
    onStartSignIn: () -> Unit,
    onSubmitAuthCode: (String) -> Unit,
    onCancelSignIn: () -> Unit,
    onRunSystemDoctor: () -> Unit = {},
    onBuildRedactedBundle: () -> String = { "" },
    onToggleToolGroup: (PhoneToolGroup, Boolean) -> Unit,
    onImportMemoryZip: (Uri) -> Unit,
    externalImportState: ExternalImportUiState = ExternalImportUiState(),
    onOpenExternalImportWizard: () -> Unit = {},
    onInspectExternalImportUri: (Uri) -> Unit = {},
    onCommitExternalImport: (us.snakepit.agynt.backup.ExternalImportSelection) -> Unit = {},
    onBackToExternalImportPicker: () -> Unit = {},
    onDismissExternalImport: () -> Unit = {},
    onGenerateEd25519Key: () -> GeneratedSshKeypair,
    onVerifyAndSaveHost: (HostDraftRequest) -> Unit,
    onConfirmTofuAndSave: (HostDraftRequest, String) -> Unit,
    onDismissTofu: () -> Unit,
    onClearProbeState: () -> Unit,
    onApplyPersonalization: (String, AssistantTone, Boolean) -> Unit,
    onCompletePersonalization: () -> Unit,
    backupUiState: BackupUiState = BackupUiState(),
    onRestoreFromLocalUri: (Uri, String?, RestoreMode) -> Unit = { _, _, _ -> },
    onListRemoteBackupsForConfig: (CloudBackupConfig) -> Unit = {},
    onRestoreFromRemoteConfig: (CloudBackupConfig, RemoteBackupEntry, String, RestoreMode) -> Unit = { _, _, _, _ -> },
    onDismissRestoredSshNotice: () -> Unit = {},
) {
    if (bootstrapState is BootstrapState.Ready) {
        MakeItYoursStep(
            enabledToolGroups = enabledToolGroups,
            backupSoulRestoreCount = backupSoulRestoreCount,
            remoteHostCount = remoteHostCount,
            statusMessage = statusMessage,
            noticeSeverity = noticeSeverity,
            probeInProgress = probeInProgress,
            probeProgress = probeProgress,
            lastProbeResult = lastProbeResult,
            pendingTofuFingerprint = pendingTofuFingerprint,
            pendingHostDraft = pendingHostDraft,
            generatedHostKeypair = generatedHostKeypair,
            onToggleToolGroup = onToggleToolGroup,
            onImportMemoryZip = onImportMemoryZip,
            externalImportState = externalImportState,
            onOpenExternalImportWizard = onOpenExternalImportWizard,
            onInspectExternalImportUri = onInspectExternalImportUri,
            onCommitExternalImport = onCommitExternalImport,
            onBackToExternalImportPicker = onBackToExternalImportPicker,
            onDismissExternalImport = onDismissExternalImport,
            onGenerateEd25519Key = onGenerateEd25519Key,
            onVerifyAndSaveHost = onVerifyAndSaveHost,
            onConfirmTofuAndSave = onConfirmTofuAndSave,
            onDismissTofu = onDismissTofu,
            onClearProbeState = onClearProbeState,
            onApplyPersonalization = onApplyPersonalization,
            onSkip = onCompletePersonalization,
            backupUiState = backupUiState,
            onRestoreFromLocalUri = onRestoreFromLocalUri,
            onListRemoteBackupsForConfig = onListRemoteBackupsForConfig,
            onRestoreFromRemoteConfig = onRestoreFromRemoteConfig,
            onDismissRestoredSshNotice = onDismissRestoredSshNotice,
        )
        return
    }

    val colors = AgyntTheme.colors
    val context = LocalContext.current
    var showDiagnostics by rememberSaveable { mutableStateOf(false) }
    var showDoctorSheet by rememberSaveable { mutableStateOf(false) }
    var authCode by rememberSaveable { mutableStateOf("") }
    var lastOpenedUrl by rememberSaveable { mutableStateOf<String?>(null) }
    var browserLaunchFailed by rememberSaveable { mutableStateOf(false) }
    var copiedAuthUrl by remember { mutableStateOf(false) }

    LaunchedEffect(copiedAuthUrl) {
        if (copiedAuthUrl) {
            delay(2000L)
            copiedAuthUrl = false
        }
    }

    LaunchedEffect(authState) {
        if (authState is AuthUiState.AwaitingCode && authState.authUrl != lastOpenedUrl) {
            lastOpenedUrl = authState.authUrl
            browserLaunchFailed = !openAuthUrl(context, authState.authUrl)
        } else if (authState !is AuthUiState.AwaitingCode) {
            browserLaunchFailed = false
        }
    }

    val rootfsDone = bootstrapState is BootstrapState.InstallingAgy ||
        bootstrapState is BootstrapState.SeedingWorkspace ||
        bootstrapState is BootstrapState.AwaitingSignIn ||
        bootstrapState is BootstrapState.Ready
    val agyDone = bootstrapState is BootstrapState.SeedingWorkspace ||
        bootstrapState is BootstrapState.AwaitingSignIn ||
        bootstrapState is BootstrapState.Ready
    val workspaceDone = bootstrapState is BootstrapState.AwaitingSignIn ||
        bootstrapState is BootstrapState.Ready

    val isBusy = bootstrapState is BootstrapState.Checking ||
        bootstrapState is BootstrapState.DownloadingRootfs ||
        bootstrapState is BootstrapState.ExtractingRootfs ||
        bootstrapState is BootstrapState.InstallingAgy ||
        bootstrapState is BootstrapState.SeedingWorkspace

    val isWelcomeConsent = bootstrapState is BootstrapState.AwaitingConsent ||
        bootstrapState is BootstrapState.NotStarted
    val isPartialInstall = (bootstrapState as? BootstrapState.AwaitingConsent)?.isPartialInstall == true

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.chassisVoid)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Spacer(Modifier.height(12.dp))

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (isBusy || authState is AuthUiState.Starting || authState is AuthUiState.Submitting) {
                LoadingIndicator(
                    modifier = Modifier.size(36.dp),
                    color = colors.signalSky,
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(colors.signalSkyDim),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "A",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.signalSky,
                    )
                }
            }
            Column {
                Text(
                    text = if (isWelcomeConsent) "Welcome to Agynt" else "Agynt",
                    style = MaterialTheme.typography.headlineMedium,
                    color = colors.inkPrimary,
                )
                Text(
                    text = if (isWelcomeConsent) {
                        "Personal AI assistant powered by Google Antigravity"
                    } else {
                        "On-device Antigravity assistant"
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                )
            }
        }

        if (isWelcomeConsent) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.cardExpressive)
                    .background(colors.stratumBase)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(
                    text = "What setup will do",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.inkPrimary,
                )
                SetupInfoRow(
                    icon = Icons.Rounded.Terminal,
                    title = "Private on-device environment (~35 MB)",
                    description = "Sets up a self-contained assistant workspace in private app storage. No root access or desktop server needed.",
                )
                SetupInfoRow(
                    icon = Icons.Rounded.CloudDownload,
                    title = "Official Google Antigravity engine (~360 MB)",
                    description = "Downloads Google's official assistant engine directly from antigravity.google during setup.",
                )
                SetupInfoRow(
                    icon = Icons.Rounded.Lock,
                    title = "Private Google Sign-In",
                    description = "You'll sign in directly through Google in your browser. Agynt never sees, copies, or stores your sign-in credentials.",
                )
                SetupInfoRow(
                    icon = Icons.Rounded.FolderOpen,
                    title = "Storage & Wi-Fi (~700–800 MB total)",
                    description = "Creates your editable personal memory and notes on this device. First-time setup downloads ~400 MB over Wi-Fi in 1–2 minutes.",
                )
            }

            if (isPartialInstall) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.cardRow)
                        .background(colors.signalAmberDim)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Text(
                        text = "Previous setup didn't finish — tapping below will resume where it left off.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.signalAmber,
                    )
                }
            }

            Button(
                onClick = onBeginSetup,
                shape = AgyntShapes.pill,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.signalSky,
                    contentColor = colors.inkInverse,
                ),
            ) {
                Text(
                    text = if (isPartialInstall) "Resume Setup" else "Begin Setup",
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.cardExpressive)
                    .background(colors.stratumBase)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                LegRow(
                    title = "Preparing on-device environment",
                    subtitle = when (bootstrapState) {
                        is BootstrapState.DownloadingRootfs -> "Downloading environment (${(bootstrapState.progress * 100).toInt()}%)"
                        is BootstrapState.ExtractingRootfs -> "Unpacking environment (${(bootstrapState.progress * 100).toInt()}%)"
                        else -> if (rootfsDone) "Verified and ready" else "Stored privately on your phone"
                    },
                    done = rootfsDone,
                    active = bootstrapState is BootstrapState.DownloadingRootfs || bootstrapState is BootstrapState.ExtractingRootfs,
                    progress = when (bootstrapState) {
                        is BootstrapState.DownloadingRootfs -> bootstrapState.progress
                        is BootstrapState.ExtractingRootfs -> bootstrapState.progress
                        else -> null
                    },
                )
                LegRow(
                    title = "Downloading Antigravity engine",
                    subtitle = when (bootstrapState) {
                        is BootstrapState.InstallingAgy -> "Installing Antigravity..."
                        else -> if (agyDone) "Installed from Google" else "Downloaded directly from antigravity.google"
                    },
                    done = agyDone,
                    active = bootstrapState is BootstrapState.InstallingAgy,
                )
                LegRow(
                    title = "Setting up personal workspace & memory",
                    subtitle = if (workspaceDone) "Personal memory and notes ready" else "Editable notes stored privately on your phone",
                    done = workspaceDone,
                    active = bootstrapState is BootstrapState.SeedingWorkspace,
                )
                LegRow(
                    title = "Signing in with Google",
                    subtitle = when (authState) {
                        is AuthUiState.AwaitingCode -> "Complete sign-in in browser and paste the code below"
                        is AuthUiState.Submitting -> "Verifying authorization code..."
                        is AuthUiState.Authenticated -> "Signed in"
                        else -> if (bootstrapState is BootstrapState.AwaitingSignIn) "Sign in through your browser" else "Waiting for setup to finish"
                    },
                    done = authState is AuthUiState.Authenticated,
                    active = bootstrapState is BootstrapState.AwaitingSignIn,
                )
            }
        }

        if (bootstrapState is BootstrapState.Failed) {
            AccessibleStatusBanner(
                severity = NoticeSeverity.ERROR,
                containerColor = colors.signalCrimsonDim,
                shape = AgyntShapes.cardExpressive,
                contentPadding = PaddingValues(18.dp),
                content = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = colors.signalCrimson,
                            )
                            Text(
                                text = "Setup stopped at ${bootstrapState.step}",
                                style = MaterialTheme.typography.titleMedium,
                                color = colors.signalCrimson,
                            )
                        }
                        Text(
                            text = bootstrapState.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkPrimary,
                        )
                    }
                },
                bottomContent = {
                    Button(
                        onClick = onRetryBootstrap,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.signalSky,
                            contentColor = colors.inkInverse,
                        ),
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Retry setup")
                    }
                },
            )
        }

        if (bootstrapState is BootstrapState.AwaitingSignIn) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.cardExpressive)
                    .background(colors.stratumBase)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Sign in to Antigravity",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.inkPrimary,
                )
                Text(
                    text = "Sign in directly through Google in your browser. Your credentials stay private on your device.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                )

                when (authState) {
                    is AuthUiState.Idle, is AuthUiState.Failed -> {
                        if (authState is AuthUiState.Failed) {
                            Text(
                                text = authState.message,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.signalCrimson,
                            )
                        }
                        Button(
                            onClick = {
                                lastOpenedUrl = null
                                authCode = ""
                                onStartSignIn()
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = colors.signalSky,
                                contentColor = colors.inkInverse,
                            ),
                        ) {
                            Icon(Icons.Rounded.OpenInBrowser, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Sign in with Google")
                        }
                    }

                    is AuthUiState.Starting -> {
                        Text(
                            text = "Opening Google sign-in...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkSecondary,
                        )
                        TextButton(onClick = onCancelSignIn) {
                            Text("Cancel")
                        }
                    }

                    is AuthUiState.AwaitingCode -> {
                        if (browserLaunchFailed) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(AgyntShapes.compactRow)
                                    .background(colors.signalAmberDim)
                                    .padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.onboarding_browser_open_failed_title),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.signalAmber,
                                )
                                Text(
                                    text = stringResource(R.string.onboarding_browser_open_failed_body),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.inkPrimary,
                                )
                            }
                        }
                        OutlinedButton(
                            onClick = {
                                browserLaunchFailed = !openAuthUrl(context, authState.authUrl)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) {
                            Icon(Icons.Rounded.OpenInBrowser, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Re-open Google Sign-In")
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(AgyntShapes.compactRow)
                                .background(colors.stratumWell)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = authState.authUrl,
                                style = AgyntTextStyles.monoMicro,
                                color = colors.inkSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            TextButton(
                                onClick = {
                                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                    cm?.setPrimaryClip(ClipData.newPlainText("Google Sign-In URL", authState.authUrl))
                                    copiedAuthUrl = true
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(
                                    imageVector = if (copiedAuthUrl) Icons.Rounded.Check else Icons.Rounded.ContentCopy,
                                    contentDescription = null,
                                    tint = if (copiedAuthUrl) colors.signalEmerald else colors.signalSky,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                val copiedLabel = stringResource(R.string.onboarding_copied_signin_link)
                                Text(
                                    text = stringResource(
                                        if (copiedAuthUrl) R.string.onboarding_copied_signin_link else R.string.onboarding_copy_signin_link,
                                    ),
                                    color = if (copiedAuthUrl) colors.signalEmerald else colors.signalSky,
                                    modifier = Modifier.copyFeedbackLiveRegion(
                                        copied = copiedAuthUrl,
                                        copiedAnnouncement = copiedLabel,
                                    ),
                                )
                            }
                        }
                        OutlinedTextField(
                            value = authCode,
                            onValueChange = { authCode = it },
                            label = { Text("Authorization code") },
                            placeholder = { Text("Paste the code shown by Google") },
                            singleLine = true,
                            trailingIcon = {
                                TextButton(
                                    onClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                                        val clipText = cm?.primaryClip
                                            ?.takeIf { it.itemCount > 0 }
                                            ?.getItemAt(0)
                                            ?.coerceToText(context)
                                            ?.toString()
                                            ?.trim()
                                        if (!clipText.isNullOrEmpty()) {
                                            authCode = clipText
                                        }
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.ContentPaste,
                                        contentDescription = null,
                                        tint = colors.signalSky,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text("Paste", color = colors.signalSky)
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = colors.signalSky,
                                unfocusedBorderColor = colors.hairlineStrong,
                                focusedTextColor = colors.inkPrimary,
                                unfocusedTextColor = colors.inkPrimary,
                            ),
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            TextButton(
                                onClick = onCancelSignIn,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("Cancel")
                            }
                            Button(
                                onClick = { onSubmitAuthCode(authCode) },
                                enabled = authCode.isNotBlank(),
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = colors.signalSky,
                                    contentColor = colors.inkInverse,
                                ),
                            ) {
                                Text("Submit code")
                            }
                        }
                    }

                    is AuthUiState.Submitting -> {
                        Text(
                            text = "Verifying your sign-in code...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkSecondary,
                        )
                    }

                    is AuthUiState.Authenticated -> {
                        Text(
                            text = "Signed in! Starting your assistant...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.signalEmerald,
                        )
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(AgyntShapes.cardRow)
                .background(colors.stratumBase)
                .border(1.dp, colors.hairline, AgyntShapes.cardRow),
        ) {
            AgyntActionRow(
                onClick = { showDiagnostics = !showDiagnostics },
                stateDescription = agyntExpandedStateDescription(showDiagnostics),
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Bootstrap diagnostics",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.inkSecondary,
                )
                Icon(
                    imageVector = if (showDiagnostics) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = null,
                    tint = colors.inkMuted,
                )
            }
            AnimatedVisibility(visible = showDiagnostics) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    AgyntToggleRow(
                        checked = disableSeccomp,
                        onCheckedChange = onToggleDisableSeccomp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "PROOT_NO_SECCOMP",
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.inkPrimary,
                            )
                            Text(
                                text = "Recommended on Android devices with restrictive seccomp",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.inkMuted,
                            )
                        }
                    }
                    OutlinedButton(
                        onClick = {
                            showDoctorSheet = true
                            onRunSystemDoctor()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.Rounded.Build, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Run System Doctor")
                    }
                    RedactedLogBox(
                        title = "Bootstrap log (redacted)",
                        logLines = bootstrapLogs.takeLast(24),
                        emptyMessage = "No log output yet.",
                        shareBundleProvider = onBuildRedactedBundle,
                    )
                }
            }
        }
    }

    if (showDoctorSheet) {
        ModalBottomSheet(
            onDismissRequest = { showDoctorSheet = false },
            containerColor = colors.stratumBase,
            shape = AgyntShapes.sheetTop,
        ) {
            SystemDoctorSheet(
                report = doctorReport,
                isRunning = doctorRunning,
                logLines = bootstrapLogs.takeLast(24),
                onRunDoctor = onRunSystemDoctor,
                onBuildRedactedBundle = onBuildRedactedBundle,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun MakeItYoursStep(
    enabledToolGroups: Set<PhoneToolGroup>,
    backupSoulRestoreCount: Int,
    remoteHostCount: Int,
    statusMessage: String?,
    noticeSeverity: NoticeSeverity? = null,
    probeInProgress: Boolean,
    probeProgress: SshProbeProgress = SshProbeProgress(),
    lastProbeResult: SshProbeResult?,
    pendingTofuFingerprint: Pair<String, String>?,
    pendingHostDraft: HostDraftRequest? = null,
    generatedHostKeypair: GeneratedSshKeypair? = null,
    onToggleToolGroup: (PhoneToolGroup, Boolean) -> Unit,
    onImportMemoryZip: (Uri) -> Unit,
    externalImportState: ExternalImportUiState = ExternalImportUiState(),
    onOpenExternalImportWizard: () -> Unit = {},
    onInspectExternalImportUri: (Uri) -> Unit = {},
    onCommitExternalImport: (us.snakepit.agynt.backup.ExternalImportSelection) -> Unit = {},
    onBackToExternalImportPicker: () -> Unit = {},
    onDismissExternalImport: () -> Unit = {},
    onGenerateEd25519Key: () -> GeneratedSshKeypair,
    onVerifyAndSaveHost: (HostDraftRequest) -> Unit,
    onConfirmTofuAndSave: (HostDraftRequest, String) -> Unit,
    onDismissTofu: () -> Unit,
    onClearProbeState: () -> Unit,
    onApplyPersonalization: (String, AssistantTone, Boolean) -> Unit,
    onSkip: () -> Unit,
    backupUiState: BackupUiState = BackupUiState(),
    onRestoreFromLocalUri: (Uri, String?, RestoreMode) -> Unit = { _, _, _ -> },
    onListRemoteBackupsForConfig: (CloudBackupConfig) -> Unit = {},
    onRestoreFromRemoteConfig: (CloudBackupConfig, RemoteBackupEntry, String, RestoreMode) -> Unit = { _, _, _, _ -> },
    onDismissRestoredSshNotice: () -> Unit = {},
) {
    val colors = AgyntTheme.colors
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var assistantName by rememberSaveable { mutableStateOf("Agynt") }
    var selectedToneName by rememberSaveable { mutableStateOf(AssistantTone.CALM_CONCISE.name) }
    val selectedTone = AssistantTone.entries.firstOrNull { it.name == selectedToneName }
        ?: AssistantTone.CALM_CONCISE
    var hasEditedPersonaAfterRestore by rememberSaveable { mutableStateOf(false) }
    var showAddHostSheet by rememberSaveable { mutableStateOf(false) }
    var showRestoreSheet by rememberSaveable { mutableStateOf(false) }
    var pendingLocalRestoreUri by remember { mutableStateOf<Uri?>(null) }
    var pendingLocalRestoreMode by remember { mutableStateOf(DEFAULT_RESTORE_MODE) }
    var calendarLevel by remember { mutableStateOf(checkCalendarPermissionLevel(context)) }
    var calendarDeniedNotice by rememberSaveable { mutableStateOf(false) }
    var notificationsGranted by remember { mutableStateOf(AgyntNotifications.hasNotificationPermission(context)) }
    var notificationsPermanentlyDenied by rememberSaveable { mutableStateOf(false) }

    DisposableEffect(lifecycleOwner, context) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                calendarLevel = checkCalendarPermissionLevel(context)
                val nowNotif = AgyntNotifications.hasNotificationPermission(context)
                notificationsGranted = nowNotif
                if (nowNotif) notificationsPermanentlyDenied = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(backupSoulRestoreCount) {
        if (backupSoulRestoreCount > 0) {
            hasEditedPersonaAfterRestore = false
        }
    }

    val preserveRestoredSoul = PersonalizationRules.shouldPreserveRestoredSoul(
        backupSoulRestoreCount = backupSoulRestoreCount,
        hasEditedPersonaAfterRestore = hasEditedPersonaAfterRestore,
    )
    val restoreInProgress = isOnboardingRestoreInProgress(backupUiState)

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            pendingLocalRestoreUri = uri
        }
    }

    val calendarPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        val canRead = grants[Manifest.permission.READ_CALENDAR] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
        val canWrite = grants[Manifest.permission.WRITE_CALENDAR] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED
        val level = resolveCalendarPermissionLevel(canRead, canWrite)
        calendarLevel = level
        calendarDeniedNotice = level == CalendarPermissionLevel.NONE
        onToggleToolGroup(PhoneToolGroup.CALENDAR, level != CalendarPermissionLevel.NONE)
    }

    val notifPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        notificationsGranted = AgyntNotifications.hasNotificationPermission(context)
        if (!granted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val activity = context.findActivity()
            val showRationale = activity?.let {
                ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.POST_NOTIFICATIONS)
            } ?: false
            if (!showRationale) notificationsPermanentlyDenied = true
        }
    }

    LaunchedEffect(showAddHostSheet, lastProbeResult?.allOk, probeInProgress) {
        if (showAddHostSheet && lastProbeResult?.allOk == true && !probeInProgress) {
            showAddHostSheet = false
            onClearProbeState()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.chassisVoid)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        // Top App Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(colors.signalSky),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "A",
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.inkInverse,
                    )
                }
                Text(
                    text = "Agynt",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.inkPrimary,
                )
            }
            TextButton(
                onClick = onSkip,
                enabled = !restoreInProgress,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    text = "Skip",
                    style = MaterialTheme.typography.labelLarge,
                    color = if (restoreInProgress) colors.inkMuted else colors.inkSecondary,
                )
            }
        }

        // Scrollable Step 3 Content
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(
                modifier = Modifier.padding(top = 4.dp, bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "Make It Yours",
                    style = MaterialTheme.typography.headlineLarge,
                    color = colors.inkPrimary,
                )
                Text(
                    text = "Step 3 of 3 · Personalize your assistant",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                )
            }

            if (!statusMessage.isNullOrBlank()) {
                val resolvedSeverity = noticeSeverity ?: ScopedNoticeChannel.inferSeverity(statusMessage)
                AccessibleStatusBanner(
                    severity = resolvedSeverity,
                    containerColor = colors.signalSkyDim,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = statusMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.signalSky,
                    )
                }
            }

            // Card 1: Assistant Persona
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.cardExpressive)
                    .background(colors.stratumBase)
                    .border(1.dp, colors.hairline, AgyntShapes.cardExpressive)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = "Assistant Persona",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.inkPrimary,
                )

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Assistant name",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.inkSecondary,
                    )
                    OutlinedTextField(
                        value = assistantName,
                        onValueChange = {
                            assistantName = it
                            hasEditedPersonaAfterRestore = true
                        },
                        singleLine = true,
                        shape = AgyntShapes.compactRow,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = colors.stratumWell,
                            unfocusedContainerColor = colors.stratumWell,
                            focusedBorderColor = colors.signalSky,
                            unfocusedBorderColor = colors.hairlineStrong,
                            focusedTextColor = colors.inkPrimary,
                            unfocusedTextColor = colors.inkPrimary,
                        ),
                    )
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AssistantTone.entries.forEach { tone ->
                        val isSelected = tone == selectedTone
                        Surface(
                            onClick = {
                                selectedToneName = tone.name
                                hasEditedPersonaAfterRestore = true
                            },
                            shape = AgyntShapes.pill,
                            color = if (isSelected) colors.signalSkyDim else colors.stratumRaised,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .border(
                                    width = 1.dp,
                                    color = if (isSelected) colors.signalSky else colors.hairlineStrong,
                                    shape = AgyntShapes.pill,
                                ),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                            ) {
                                Text(
                                    text = tone.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (isSelected) colors.signalSky else colors.inkSecondary,
                                )
                            }
                        }
                    }
                }
            }

            // Card 2: Phone Tools
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.cardExpressive)
                    .background(colors.stratumBase)
                    .border(1.dp, colors.hairline, AgyntShapes.cardExpressive)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Phone Tools",
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.inkPrimary,
                    )
                    Text(
                        text = "Choose what your assistant can access on this device.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkSecondary,
                    )
                }

                PhoneToolGroup.entries.filter { it != PhoneToolGroup.ACCESSIBILITY }.forEach { group ->
                    val checked = group in enabledToolGroups
                    AgyntToggleRow(
                        checked = checked,
                        onCheckedChange = { wantEnable ->
                            if (group == PhoneToolGroup.CALENDAR && wantEnable) {
                                calendarDeniedNotice = false
                                calendarPermLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.READ_CALENDAR,
                                        Manifest.permission.WRITE_CALENDAR,
                                    ),
                                )
                            } else {
                                if (group == PhoneToolGroup.CALENDAR) calendarDeniedNotice = false
                                onToggleToolGroup(group, wantEnable)
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = group.label,
                            style = MaterialTheme.typography.bodyLarge,
                            color = colors.inkPrimary,
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp),
                        )
                    }
                    if (group == PhoneToolGroup.CALENDAR &&
                        ((checked && calendarLevel != CalendarPermissionLevel.FULL) || calendarDeniedNotice)
                    ) {
                        val partialMsg = calendarPartialAccessMessage(calendarLevel)
                        if (partialMsg != null) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(AgyntShapes.compactRow)
                                    .background(colors.signalAmberDim)
                                    .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = partialMsg,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.signalAmber,
                                    modifier = Modifier.weight(1f).padding(end = 6.dp),
                                )
                                TextButton(
                                    onClick = { openAppDetailsSettings(context) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.action_open_settings), color = colors.signalAmber)
                                }
                            }
                        }
                    }
                }
                if (!notificationsGranted) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AgyntShapes.compactRow)
                            .background(colors.signalAmberDim)
                            .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f).padding(end = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.NotificationsActive,
                                contentDescription = null,
                                tint = colors.signalAmber,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = if (notificationsPermanentlyDenied || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                                    "Notifications blocked — open Settings to enable routine & alert notifications."
                                } else {
                                    "Notifications disabled — enable for routine & keepalive alerts."
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.signalAmber,
                            )
                        }
                        TextButton(
                            onClick = {
                                if (!notificationsPermanentlyDenied && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                } else {
                                    openAppNotificationSettings(context)
                                }
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(
                                text = if (!notificationsPermanentlyDenied && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    "Enable"
                                } else {
                                    "Open Settings"
                                },
                                color = colors.signalAmber,
                            )
                        }
                    }
                }
            }

            // Card 3: Restore & Remote
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.cardExpressive)
                    .background(colors.stratumBase)
                    .border(1.dp, colors.hairline, AgyntShapes.cardExpressive)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Restore & Remote",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.inkPrimary,
                )

                if (backupUiState.busy) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AgyntShapes.compactRow)
                            .background(colors.signalSkyDim)
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = colors.signalSky,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = backupUiState.busyLabel ?: "Working...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.signalSky,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                SetupActionRow(
                    icon = Icons.Rounded.FolderZip,
                    title = "Import from Other Apps",
                    subtitle = "Chatbox, Cherry Studio, ChatGPT, Claude, OpenClaw, Claude Code",
                    highlightSubtitle = false,
                    onClick = onOpenExternalImportWizard,
                )

                SetupActionRow(
                    icon = Icons.Rounded.FolderZip,
                    title = "Restore workspace",
                    subtitle = if (preserveRestoredSoul) {
                        "Workspace restored · SOUL.md preserved"
                    } else {
                        "Restore local .agyntbak, legacy .zip, or cloud backup"
                    },
                    highlightSubtitle = preserveRestoredSoul,
                    enabled = !restoreInProgress,
                    onClick = { showRestoreSheet = true },
                )

                SetupActionRow(
                    icon = Icons.Rounded.Terminal,
                    title = "Add SSH Host",
                    subtitle = if (remoteHostCount > 0) {
                        "$remoteHostCount workstation${if (remoteHostCount == 1) "" else "s"} configured"
                    } else {
                        "Optional · Connect a workstation for Project Mode"
                    },
                    highlightSubtitle = remoteHostCount > 0,
                    onClick = { showAddHostSheet = true },
                )
            }

            Spacer(Modifier.height(12.dp))
        }

        // Bottom Action Bar
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.chassisVoid)
                .padding(horizontal = 20.dp, vertical = 14.dp),
        ) {
            Button(
                onClick = {
                    onApplyPersonalization(assistantName, selectedTone, preserveRestoredSoul)
                },
                enabled = !restoreInProgress,
                shape = AgyntShapes.pill,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.signalSky,
                    contentColor = colors.inkInverse,
                ),
            ) {
                if (backupUiState.busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = LocalContentColor.current,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = backupUiState.busyLabel ?: "Working...",
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Text(
                        text = "Finish Setup",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }

    ImportFromOtherAppsWizardDialog(
        state = externalImportState,
        onSelectFileUri = onInspectExternalImportUri,
        onCommitImport = onCommitExternalImport,
        onOpenNativeBackupRestore = { uri ->
            onDismissExternalImport()
            pendingLocalRestoreUri = uri
        },
        onBackToPicker = onBackToExternalImportPicker,
        onDismiss = onDismissExternalImport,
    )

    if (showRestoreSheet) {
        OnboardingRestoreSheet(
            backupUiState = backupUiState,
            onPickLocalFile = { mode ->
                pendingLocalRestoreMode = mode
                showRestoreSheet = false
                importLauncher.launch(arrayOf("application/octet-stream", "application/zip", "*/*"))
            },
            onListRemoteBackups = onListRemoteBackupsForConfig,
            onRestoreRemote = { config, entry, passphrase, mode ->
                showRestoreSheet = false
                onRestoreFromRemoteConfig(config, entry, passphrase, mode)
            },
            onDismiss = { showRestoreSheet = false },
        )
    }

    pendingLocalRestoreUri?.let { localUri ->
        PassphrasePromptDialog(
            title = "Restore Local Backup",
            description = "Enter the backup passphrase for encrypted .agyntbak archives, or leave blank for legacy unencrypted .zip memory backups.",
            requireConfirmation = false,
            confirmLabel = "Restore",
            allowBlank = true,
            onConfirm = { passphrase ->
                pendingLocalRestoreUri = null
                onRestoreFromLocalUri(localUri, passphrase.ifBlank { null }, pendingLocalRestoreMode)
            },
            onDismiss = { pendingLocalRestoreUri = null },
        )
    }

    backupUiState.pendingSecurityReview?.let { review ->
        RestoreSecurityReviewDialog(review = review)
    }

    if (backupUiState.hostsNeedingSshKeys.isNotEmpty()) {
        AlertDialog(
            onDismissRequest = onDismissRestoredSshNotice,
            containerColor = colors.stratumRaised,
            title = { Text("Re-import SSH Private Keys", color = colors.inkPrimary) },
            text = {
                Text(
                    text = "SSH host profiles were restored, but private keys are never included in backups. Re-import keys for: ${backupUiState.hostsNeedingSshKeys.joinToString(", ")}.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = onDismissRestoredSshNotice,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("OK", color = colors.signalSky)
                }
            },
        )
    }

    if (showAddHostSheet) {
        AddRemoteHostSheet(
            probeInProgress = probeInProgress,
            probeProgress = probeProgress,
            lastProbeResult = lastProbeResult,
            generatedKeypair = generatedHostKeypair,
            onGenerateEd25519Key = onGenerateEd25519Key,
            onVerifyAndSave = { draft ->
                onVerifyAndSaveHost(draft)
            },
            onDismiss = {
                showAddHostSheet = false
                onClearProbeState()
            },
        )
    }

    if (pendingTofuFingerprint != null && pendingHostDraft != null) {
        val (fp, keyType) = pendingTofuFingerprint
        val draft = pendingHostDraft
        AlertDialog(
            onDismissRequest = onDismissTofu,
            containerColor = colors.stratumRaised,
            title = { Text("Trust SSH host key?", color = colors.inkPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "First time connecting to ${draft.username}@${draft.hostname}:${draft.port}. Verify this SHA-256 fingerprint before pinning it:",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkSecondary,
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AgyntShapes.compactRow)
                            .background(colors.stratumWell)
                            .padding(10.dp),
                    ) {
                        Text("$keyType\n$fp", style = AgyntTextStyles.monoMicro, color = colors.signalAmber)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { onConfirmTofuAndSave(draft, fp) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Trust & Verify", color = colors.signalSky)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = onDismissTofu,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Cancel", color = colors.inkSecondary)
                }
            },
        )
    }
}

internal fun isOnboardingRestoreInProgress(backupUiState: BackupUiState): Boolean =
    backupUiState.busy || backupUiState.pendingSecurityReview != null

@Composable
private fun SetupActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    highlightSubtitle: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = AgyntTheme.colors
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = AgyntShapes.compactRow,
        color = colors.stratumWell,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .border(1.dp, colors.hairline, AgyntShapes.compactRow),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(if (enabled) 1f else 0.55f)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(colors.stratumRaised),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = colors.signalSky,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPrimary,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (highlightSubtitle) colors.signalEmerald else colors.inkSecondary,
                )
            }
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = colors.inkMuted,
            )
        }
    }
}

@Composable
private fun SetupInfoRow(
    icon: ImageVector,
    title: String,
    description: String,
) {
    val colors = AgyntTheme.colors
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(AgyntShapes.iconBox)
                .background(colors.stratumRaised),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.inkPrimary,
                modifier = Modifier.size(18.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = colors.inkPrimary,
            )
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.inkSecondary,
            )
        }
    }
}

@Composable
private fun LegRow(
    title: String,
    subtitle: String,
    done: Boolean,
    active: Boolean,
    progress: Float? = null,
) {
    val colors = AgyntTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (done) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = "Complete",
                    tint = colors.signalEmerald,
                    modifier = Modifier.size(20.dp),
                )
            } else {
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(if (active) colors.signalSkyDim else colors.stratumRaised),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (active) colors.signalSky else colors.inkMuted),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (done || active) colors.inkPrimary else colors.inkMuted,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (active) colors.signalSky else colors.inkMuted,
                    maxLines = 2,
                )
            }
        }
        if (active && progress != null && progress > 0f) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 32.dp)
                    .height(4.dp)
                    .clip(AgyntShapes.pill),
                color = colors.signalSky,
                trackColor = colors.stratumRaised,
            )
        }
    }
}

private fun openAuthUrl(context: Context, url: String): Boolean {
    val uri = Uri.parse(url)
    return launchAuthUrlWithFallback(
        customTabsLaunch = { CustomTabsIntent.Builder().build().launchUrl(context, uri) },
        viewIntentLaunch = {
            val fallback = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(fallback)
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OnboardingRestoreSheet(
    backupUiState: BackupUiState,
    onPickLocalFile: (RestoreMode) -> Unit,
    onListRemoteBackups: (CloudBackupConfig) -> Unit,
    onRestoreRemote: (CloudBackupConfig, RemoteBackupEntry, String, RestoreMode) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    var restoreMode by rememberSaveable { mutableStateOf(DEFAULT_RESTORE_MODE) }
    var selectedProviderName by rememberSaveable { mutableStateOf(backupUiState.backupProvider.name) }
    val selectedProvider = CloudBackupProviderType.entries.firstOrNull { it.name == selectedProviderName }
        ?: CloudBackupProviderType.WEBDAV

    // WebDAV fields
    var serverUrl by rememberSaveable { mutableStateOf(backupUiState.webdavServerUrl) }
    var remotePath by rememberSaveable { mutableStateOf(backupUiState.webdavRemotePath.ifBlank { PortablePreferences.DEFAULT_WEBDAV_REMOTE_PATH }) }
    var username by rememberSaveable { mutableStateOf(backupUiState.webdavUsername) }
    val passwordState = rememberTextFieldState("")

    // S3 fields
    var s3EndpointUrl by rememberSaveable { mutableStateOf(backupUiState.s3EndpointUrl) }
    var s3Bucket by rememberSaveable { mutableStateOf(backupUiState.s3Bucket) }
    var s3Region by rememberSaveable { mutableStateOf(backupUiState.s3Region.ifBlank { PortablePreferences.DEFAULT_S3_REGION }) }
    var s3Prefix by rememberSaveable { mutableStateOf(backupUiState.s3Prefix.ifBlank { PortablePreferences.DEFAULT_S3_PREFIX }) }
    val s3AccessKeyState = rememberTextFieldState("")
    val s3SecretKeyState = rememberTextFieldState("")

    val isLoading = backupUiState.busy || backupUiState.remoteBackupsLoading

    var showSecrets by remember { mutableStateOf(false) }
    var validationError by remember { mutableStateOf<String?>(null) }
    var activeRemoteConfig by remember { mutableStateOf<CloudBackupConfig?>(null) }
    var pendingRemoteEntry by remember { mutableStateOf<RemoteBackupEntry?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.stratumBase,
        shape = AgyntShapes.sheetTop,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Restore Workspace",
                style = MaterialTheme.typography.titleLarge,
                color = colors.inkPrimary,
            )
            Text(
                text = "Restore a full encrypted .agyntbak workspace, a legacy .zip memory archive, or pull from WebDAV or S3-compatible storage.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkSecondary,
            )

            // Restore mode selector
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = restoreMode == RestoreMode.MERGE,
                    onClick = { restoreMode = RestoreMode.MERGE },
                    label = { Text("Merge (keep newer)") },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
                FilterChip(
                    selected = restoreMode == RestoreMode.OVERWRITE,
                    onClick = { restoreMode = RestoreMode.OVERWRITE },
                    label = { Text("Overwrite") },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }

            // Section 1: Local archive
            OutlinedButton(
                onClick = { onPickLocalFile(restoreMode) },
                enabled = !isLoading,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Icon(Icons.Rounded.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Choose local .agyntbak or legacy .zip")
            }

            HorizontalDivider(color = colors.hairline)

            // Section 2: Cloud restore
            Text(
                text = "Restore from Cloud Storage",
                style = MaterialTheme.typography.titleMedium,
                color = colors.inkPrimary,
            )

            CloudProviderSegmentedToggle(
                selected = selectedProvider,
                onSelect = {
                    selectedProviderName = it.name
                    validationError = null
                },
            )

            if (selectedProvider == CloudBackupProviderType.WEBDAV) {
                OutlinedTextField(
                    value = serverUrl,
                    onValueChange = { serverUrl = it },
                    label = { Text("WebDAV Server URL") },
                    placeholder = { Text("https://cloud.example.org/remote.php/dav/files/user") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = remotePath,
                    onValueChange = { remotePath = it },
                    label = { Text("Remote Folder") },
                    placeholder = { Text("agynt-backups") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("Username") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedSecureTextField(
                    state = passwordState,
                    label = { Text("Password") },
                    textObfuscationMode = if (showSecrets) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
                    trailingIcon = {
                        IconButton(
                            onClick = { showSecrets = !showSecrets },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                if (showSecrets) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = "Toggle password visibility",
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            } else {
                OutlinedTextField(
                    value = s3EndpointUrl,
                    onValueChange = { s3EndpointUrl = it },
                    label = { Text("Endpoint URL") },
                    placeholder = { Text("https://account.r2.cloudflarestorage.com") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedTextField(
                        value = s3Bucket,
                        onValueChange = { s3Bucket = it },
                        label = { Text("Bucket") },
                        placeholder = { Text("agynt-backups") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    OutlinedTextField(
                        value = s3Region,
                        onValueChange = { s3Region = it },
                        label = { Text("Region") },
                        placeholder = { Text("auto") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                }
                OutlinedTextField(
                    value = s3Prefix,
                    onValueChange = { s3Prefix = it },
                    label = { Text("Key Prefix") },
                    placeholder = { Text("agynt-backups/") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedSecureTextField(
                    state = s3AccessKeyState,
                    label = { Text("Access Key ID") },
                    textObfuscationMode = if (showSecrets) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedSecureTextField(
                    state = s3SecretKeyState,
                    label = { Text("Secret Access Key") },
                    textObfuscationMode = if (showSecrets) TextObfuscationMode.Visible else TextObfuscationMode.Hidden,
                    trailingIcon = {
                        IconButton(
                            onClick = { showSecrets = !showSecrets },
                            modifier = Modifier.size(48.dp),
                        ) {
                            Icon(
                                if (showSecrets) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                                contentDescription = "Toggle Secret Access Key visibility",
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            validationError?.takeIf { it.isNotBlank() }?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.signalCrimson,
                    modifier = Modifier.alertLiveRegion(),
                )
            }

            Button(
                onClick = {
                    val cfg = if (selectedProvider == CloudBackupProviderType.WEBDAV) {
                        val u = serverUrl.trim()
                        val usr = username.trim()
                        val pwd = passwordState.text.toString()
                        if (u.isBlank() || usr.isBlank() || pwd.isBlank()) {
                            validationError = "Enter WebDAV server URL, username, and password."
                            return@Button
                        }
                        CloudBackupConfig.WebDav(
                            serverUrl = u,
                            remotePath = remotePath.trim().ifBlank { "agynt-backups" },
                            username = usr,
                            password = pwd,
                        )
                    } else {
                        val ep = s3EndpointUrl.trim()
                        val b = s3Bucket.trim()
                        val ak = s3AccessKeyState.text.toString().trim()
                        val sk = s3SecretKeyState.text.toString()
                        if (ep.isBlank() || b.isBlank() || ak.isBlank() || sk.isBlank()) {
                            validationError = "Enter S3 endpoint URL, bucket, access key ID, and secret access key."
                            return@Button
                        }
                        CloudBackupConfig.S3(
                            endpointUrl = ep,
                            bucket = b,
                            region = s3Region.trim().ifBlank { PortablePreferences.DEFAULT_S3_REGION },
                            prefix = s3Prefix.trim(),
                            accessKeyId = ak,
                            secretAccessKey = sk,
                        )
                    }
                    validationError = null
                    activeRemoteConfig = cfg
                    onListRemoteBackups(cfg)
                },
                enabled = !isLoading,
                shape = AgyntShapes.pill,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Icon(Icons.Rounded.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (isLoading) "Loading backups…" else "Load Remote Backups")
            }

            if (isLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            backupUiState.remoteBackupsError?.takeIf { it.isNotBlank() }?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.signalCrimson,
                    modifier = Modifier.alertLiveRegion(),
                )
            }

            if (activeRemoteConfig != null) {
                if (backupUiState.remoteBackups.isEmpty() && !isLoading && backupUiState.remoteBackupsError == null) {
                    Text(
                        text = "No .agyntbak backups found at this location.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkMuted,
                    )
                } else {
                    backupUiState.remoteBackups.forEach { entry ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(AgyntShapes.compactRow)
                                .background(colors.stratumWell)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = entry.name,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.inkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${formatSnapshotTimestamp(entry.lastModifiedMs)} · ${formatArchiveSize(entry.sizeBytes)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.inkMuted,
                                )
                            }
                            TextButton(
                                onClick = { pendingRemoteEntry = entry },
                                enabled = !isLoading,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("Restore", color = colors.signalSky)
                            }
                        }
                    }
                }
            }
        }
    }

    val entryToRestore = pendingRemoteEntry
    val cfgToUse = activeRemoteConfig
    if (entryToRestore != null && cfgToUse != null) {
        PassphrasePromptDialog(
            title = "Restore ${entryToRestore.name}",
            description = "${buildRemoteRestoreConfirmationCopy(entryToRestore, restoreMode)} Enter the backup passphrase to decrypt.",
            requireConfirmation = false,
            confirmLabel = "Restore",
            allowBlank = false,
            onConfirm = { passphrase ->
                pendingRemoteEntry = null
                onRestoreRemote(cfgToUse, entryToRestore, passphrase, restoreMode)
            },
            onDismiss = { pendingRemoteEntry = null },
        )
    }
}
