package us.snakepit.agynt

import android.content.ClipData
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.data.ShareInboxStore
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.runtime.InstallProbeResult
import us.snakepit.agynt.service.PendingSharePayload
import us.snakepit.agynt.service.ShareAttachmentIngestor
import us.snakepit.agynt.service.ShareIntentParser
import us.snakepit.agynt.service.SharePromptFormatter
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.AccessibleStatusBanner
import us.snakepit.agynt.ui.ShareDestination
import us.snakepit.agynt.ui.ShareIntakeSheetContent
import us.snakepit.agynt.ui.controllers.NoticeSeverity
import java.io.File

/**
 * Translucent share capture overlay activity (`excludeFromRecents="true"`).
 * Renders a compact bottom sheet over the source app so engineers can:
 * - Queue items quietly for routine triage (`consumed = 0`) and return in one tap
 * - Save a clipping to local Mind notes and return to the source app
 * - Route a shared link, stack trace, or text directly to Local Chat or a pinned SSH/Cloud project
 */
class ShareOverlayActivity : ComponentActivity() {
    private var pendingPayload by mutableStateOf<PendingSharePayload?>(null)
    private var pinnedProjects by mutableStateOf<List<PinnedProjectRecord>>(emptyList())
    private var themePreset by mutableStateOf(AgyntThemePreset.OBSIDIAN)
    private var workspaceDir by mutableStateOf<File?>(null)
    private var isSubmitting by mutableStateOf(false)
    private var confirmationMessage by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val ownAuthority = "$packageName.fileprovider"
        val extracted = ShareIntentParser.extract(intent, ownAuthority = ownAuthority)
        if (extracted == null) {
            finish()
            return
        }

        val app = application as? AgyntApp
        if (app == null) {
            finish()
            return
        }

        setContent {
            val currentPreset = themePreset
            LaunchedEffect(currentPreset.isLight) {
                val barStyle = if (currentPreset.isLight) {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                } else {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                }
                enableEdgeToEdge(
                    statusBarStyle = barStyle,
                    navigationBarStyle = barStyle,
                )
            }

            AgyntTheme(preset = currentPreset) {
                val colors = AgyntTheme.colors
                val scrimInteraction = remember { MutableInteractionSource() }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(colors.chassisVoid.copy(alpha = 0.62f))
                        .clickable(
                            interactionSource = scrimInteraction,
                            indication = null,
                        ) { finishOverlay() },
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    val payload = pendingPayload
                    val wsDir = workspaceDir
                    val activeConfirmation = confirmationMessage
                    if (payload != null && wsDir != null) {
                        val sheetInteraction = remember { MutableInteractionSource() }
                        Surface(
                            shape = AgyntShapes.sheetTop,
                            color = colors.stratumBase.copy(alpha = 0.94f),
                            border = BorderStroke(1.dp, colors.hairline),
                            shadowElevation = 16.dp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(
                                    interactionSource = sheetInteraction,
                                    indication = null,
                                ) { /* Consume taps inside sheet */ },
                        ) {
                            if (activeConfirmation != null) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .navigationBarsPadding()
                                        .padding(20.dp),
                                ) {
                                    AccessibleStatusBanner(
                                        severity = NoticeSeverity.SUCCESS,
                                        containerColor = colors.signalEmeraldDim,
                                        shape = AgyntShapes.compactRow,
                                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
                                        leading = {
                                            Icon(
                                                imageVector = Icons.Rounded.CheckCircle,
                                                contentDescription = null,
                                                tint = colors.signalEmerald,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        },
                                        content = {
                                            Text(
                                                text = activeConfirmation,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = colors.signalEmerald,
                                            )
                                        },
                                    )
                                }
                            } else {
                                ShareIntakeSheetContent(
                                    payload = payload,
                                    workspaceDir = wsDir,
                                    pinnedProjects = pinnedProjects,
                                    hasActiveLocalChat = false,
                                    showDragHandle = true,
                                    enabled = !isSubmitting,
                                    onSend = { shared, instruction, destination, useCurrentChat ->
                                        handleSend(shared, instruction, destination, useCurrentChat)
                                    },
                                    onQueueForLater = { handleQueueForLater() },
                                    onSaveToNotes = { shared -> handleSaveToNotes(app, shared) },
                                )
                            }
                        }
                    }
                }
            }
        }

        lifecycleScope.launch {
            val ready = withContext(Dispatchers.IO) { isReadyForOverlay(app) }
            if (!ready) {
                handOffToMainActivity(extracted, intent)
                return@launch
            }

            val loaded = withContext(Dispatchers.IO) {
                app.workspaceManager.seedIfMissing()
                val shareId = ShareInboxStore.newShareId()
                val ingestor = ShareAttachmentIngestor(
                    workspaceDir = app.workspaceManager.workspaceDir,
                    ownAuthority = ownAuthority,
                )
                val result = ingestor.ingest(
                    contentResolver = contentResolver,
                    shareId = shareId,
                    uris = extracted.uris,
                    fallbackMimeType = extracted.mimeType,
                )
                val saved = app.shareInboxStore.addShare(
                    shareId = shareId,
                    subject = extracted.subject,
                    textContent = extracted.text,
                    mimeType = extracted.mimeType,
                    sourceUri = null,
                    attachments = result.attachments,
                )
                val persistedPayload = extracted.copy(
                    shareId = saved.shareId,
                    attachments = result.attachments,
                    ingestionWarnings = result.warnings,
                )
                val projects = app.remoteHostStore.listProjects()
                val preset = app.preferences.themePreset.value
                OverlayLoadResult(
                    payload = persistedPayload,
                    projects = projects,
                    preset = preset,
                    workspaceDir = app.workspaceManager.workspaceDir,
                )
            }

            workspaceDir = loaded.workspaceDir
            themePreset = loaded.preset
            pinnedProjects = loaded.projects
            pendingPayload = loaded.payload
        }
    }

    private fun handleQueueForLater() {
        if (isSubmitting) return
        isSubmitting = true
        showAccessibleConfirmationAndFinish("Queued for later")
    }

    private fun handleSaveToNotes(app: AgyntApp, payload: PendingSharePayload) {
        if (isSubmitting) return
        isSubmitting = true
        lifecycleScope.launch {
            val notePath = withContext(Dispatchers.IO) {
                val title = SharePromptFormatter.noteTitleFor(payload)
                val body = SharePromptFormatter.buildNoteMarkdown(payload)
                val created = app.workspaceManager.createNote(title, body)
                payload.shareId?.let { app.shareInboxStore.markSavedToNote(it, created.relativePath) }
                created.relativePath
            }
            showAccessibleConfirmationAndFinish("Saved to $notePath")
        }
    }

    private fun showAccessibleConfirmationAndFinish(message: String) {
        confirmationMessage = message
        val a11yManager = getSystemService(AccessibilityManager::class.java)
        val holdMs = if (a11yManager?.isEnabled == true || a11yManager?.isTouchExplorationEnabled == true) {
            A11Y_CONFIRMATION_HOLD_MS
        } else {
            VISUAL_CONFIRMATION_HOLD_MS
        }
        lifecycleScope.launch {
            delay(holdMs)
            finishOverlay()
        }
    }

    private fun handleSend(
        payload: PendingSharePayload,
        instruction: String,
        destination: ShareDestination,
        useCurrentChat: Boolean,
    ) {
        if (isSubmitting) return
        val prompt = SharePromptFormatter.buildAskPrompt(payload, instruction)
        if (prompt.isBlank()) return
        isSubmitting = true

        val routeIntent = MainActivity.createRoutedShareIntent(
            context = this,
            shareId = payload.shareId,
            prompt = prompt,
            projectId = destination.projectId,
            useCurrentChat = useCurrentChat,
        )
        startActivity(routeIntent)
        finishOverlay()
    }

    private fun handOffToMainActivity(payload: PendingSharePayload, sourceIntent: Intent?) {
        val handoffIntent = buildIncompleteOnboardingHandoffIntent(
            context = this,
            payload = payload,
            sourceAction = sourceIntent?.action ?: Intent.ACTION_SEND,
            sourceType = sourceIntent?.type,
        )
        startActivity(handoffIntent)
        finishOverlay()
    }

    private fun finishOverlay() {
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    private data class OverlayLoadResult(
        val payload: PendingSharePayload,
        val projects: List<PinnedProjectRecord>,
        val preset: AgyntThemePreset,
        val workspaceDir: File,
    )

    companion object {
        private const val A11Y_CONFIRMATION_HOLD_MS = 1600L
        private const val VISUAL_CONFIRMATION_HOLD_MS = 650L

        internal fun isReadyForOverlay(app: AgyntApp): Boolean {
            if (!app.preferences.hasCompletedPersonalization.value) return false
            if (app.runtimeManager.probeInstallState() != InstallProbeResult.READY_TO_RESUME) return false
            return when (app.runtimeManager.state.value) {
                is BootstrapState.AwaitingConsent,
                is BootstrapState.AwaitingSignIn,
                is BootstrapState.Failed,
                -> false
                else -> true
            }
        }

        internal fun buildIncompleteOnboardingHandoffIntent(
            context: android.content.Context,
            payload: PendingSharePayload,
            sourceAction: String,
            sourceType: String?,
        ): Intent {
            val action = if (sourceAction == Intent.ACTION_SEND_MULTIPLE) {
                Intent.ACTION_SEND_MULTIPLE
            } else {
                Intent.ACTION_SEND
            }
            val safeUris = payload.uris.filter {
                ShareIntentParser.isAllowedSharedUri(it, ownAuthority = "${context.packageName}.fileprovider")
            }
            return Intent(context, MainActivity::class.java).apply {
                this.action = action
                type = sourceType ?: payload.mimeType ?: "text/plain"
                if (payload.text.isNotBlank()) {
                    putExtra(Intent.EXTRA_TEXT, payload.text)
                }
                payload.subject?.takeIf { it.isNotBlank() }?.let {
                    putExtra(Intent.EXTRA_SUBJECT, it)
                }
                if (safeUris.isNotEmpty()) {
                    if (action == Intent.ACTION_SEND_MULTIPLE) {
                        putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(safeUris))
                    } else {
                        putExtra(Intent.EXTRA_STREAM, safeUris.first())
                    }
                    val clip = ClipData.newRawUri("shared", safeUris.first())
                    safeUris.drop(1).forEach { clip.addItem(ClipData.Item(it)) }
                    clipData = clip
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        }
    }
}
