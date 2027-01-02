package us.snakepit.agynt.ui

import android.provider.Settings
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeOff
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import us.snakepit.agynt.R
import us.snakepit.agynt.accessibility.AmbientScreenContextFormatter
import us.snakepit.agynt.accessibility.PriorScreenSnapshot
import us.snakepit.agynt.acp.ComposerAttachment
import us.snakepit.agynt.data.AttachmentStagingManager
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.ui.controllers.NoticeSeverity
import us.snakepit.agynt.voice.VoiceActiveSessionItem
import us.snakepit.agynt.voice.VoiceApprovalQueueItem
import us.snakepit.agynt.voice.VoiceModePhase
import us.snakepit.agynt.voice.VoiceModeUiState
import us.snakepit.agynt.voice.VoiceOption
import us.snakepit.agynt.voice.VoiceRecoveryBannerState
import us.snakepit.agynt.voice.VoiceSessionScope
import java.util.Locale

@Composable
fun VoiceRecoveryBanner(
    banner: VoiceRecoveryBannerState,
    onAction: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    AccessibleStatusBanner(
        severity = NoticeSeverity.ERROR,
        containerColor = colors.signalCrimsonDim,
        borderColor = colors.signalCrimson.copy(alpha = 0.45f),
        contentPadding = PaddingValues(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        modifier = modifier.padding(horizontal = 12.dp, vertical = 6.dp),
        leading = {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = colors.signalCrimson,
                modifier = Modifier.size(18.dp),
            )
        },
        trailing = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(
                    onClick = onAction,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(banner.actionLabel, color = colors.signalCrimson)
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.action_dismiss),
                        tint = colors.inkSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        },
    ) {
        Text(
            text = banner.message,
            style = MaterialTheme.typography.labelSmall,
            color = colors.inkPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun VoiceSessionScopeBadge(
    scope: VoiceSessionScope,
    label: String,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    val accent = when (scope) {
        VoiceSessionScope.LOCAL_ISOLATED -> colors.signalEmerald
        VoiceSessionScope.LOCAL -> colors.signalSky
        VoiceSessionScope.REMOTE_SSH -> colors.signalAmber
        VoiceSessionScope.CLOUD -> colors.signalViolet
    }
    val container = when (scope) {
        VoiceSessionScope.LOCAL_ISOLATED -> colors.signalEmeraldDim
        VoiceSessionScope.LOCAL -> colors.signalSkyDim
        VoiceSessionScope.REMOTE_SSH -> colors.signalAmberDim
        VoiceSessionScope.CLOUD -> colors.signalVioletDim
    }
    Row(
        modifier = modifier
            .clip(AgyntShapes.pill)
            .background(container)
            .border(1.dp, accent.copy(alpha = 0.35f), AgyntShapes.pill)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(accent),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = accent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

internal var onVoiceModeCallPanelComposedForTest: (() -> Unit)? = null
internal var onVoiceEqualizerBarHeightsForTest: ((List<Float>) -> Unit)? = null

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun VoiceModeCallPanel(
    voiceState: VoiceModeUiState,
    voiceRmsLevelFlow: StateFlow<Float> = MutableStateFlow(0f),
    onToggleMicMuted: () -> Unit,
    onToggleAgentMuted: () -> Unit,
    onCycleSpeed: () -> Unit,
    onOpenVoicePicker: () -> Unit,
    onToggleMinimized: () -> Unit,
    onInterruptSpeaking: () -> Unit,
    onRetryListening: () -> Unit = {},
    onMarkBriefingRead: () -> Unit = {},
    onSkipBriefing: () -> Unit = {},
    onFollowUpBriefing: () -> Unit = {},
    onDismissPriorScreenContext: () -> Unit = {},
    onToggleScreenOffCockpit: (Boolean) -> Unit = {},
    onResolveQueuedApproval: (VoiceApprovalQueueItem, Boolean) -> Unit = { _, _ -> },
    onSkipQueuedApproval: () -> Unit = {},
    onSwitchSessionFocus: (String) -> Unit = {},
    stagedAttachments: List<ComposerAttachment> = emptyList(),
    onSnapPhoto: () -> Unit = {},
    onRemoveStagedAttachment: (String) -> Unit = {},
    onEndCall: () -> Unit,
    modifier: Modifier = Modifier,
) {
    onVoiceModeCallPanelComposedForTest?.invoke()
    val colors = AgyntTheme.colors
    var showPriorScreenInspectSheet by remember { mutableStateOf(false) }
    var inspectedPhoto by remember { mutableStateOf<ComposerAttachment?>(null) }
    val attachedPriorScreen = voiceState.attachedPriorScreen
    val stagedPhotos = remember(stagedAttachments) { stagedAttachments.filter { it.isImage } }
    LaunchedEffect(attachedPriorScreen) {
        if (attachedPriorScreen == null) {
            showPriorScreenInspectSheet = false
        }
    }
    LaunchedEffect(stagedPhotos) {
        val current = inspectedPhoto
        if (current != null && stagedPhotos.none { it.id == current.id }) {
            inspectedPhoto = null
        }
    }
    val briefingQueue = voiceState.briefingQueue
    val activeBriefing = briefingQueue?.currentItem
    val activeApproval = voiceState.approvalQueue.firstOrNull()
    val secondarySession = voiceState.activeSessions.firstOrNull { !it.isFocused }
    val isUserTurn = voiceState.phase == VoiceModePhase.LISTENING && voiceState.partialTranscript.isNotBlank()
    val speakerLabel = when {
        activeBriefing != null -> "Agynt · Briefing ${briefingQueue.displayPosition} of ${briefingQueue.totalCount}"
        isUserTurn -> "You"
        else -> "Agynt"
    }
    val speakerAccent = when {
        activeBriefing != null && voiceState.phase == VoiceModePhase.SPEAKING -> colors.signalSky
        voiceState.micMuted && !voiceState.isPlaybackOnly -> colors.signalCrimson
        voiceState.phase == VoiceModePhase.LISTENING -> colors.signalEmerald
        voiceState.phase == VoiceModePhase.SPEAKING -> colors.signalSky
        else -> colors.signalViolet
    }

    val context = LocalContext.current
    val reduceMotion = remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            )
        }.getOrDefault(1f) <= 0f
    }
    var motionPaused by remember { mutableStateOf(false) }
    val motionDisabled = reduceMotion || motionPaused

    val shouldPulse = !voiceState.minimized &&
        !motionDisabled &&
        (voiceState.phase == VoiceModePhase.SPEAKING || voiceState.phase == VoiceModePhase.PROCESSING)
    val idleWave = if (shouldPulse) {
        val pulseTransition = rememberInfiniteTransition(label = "voice_pulse")
        val wave by pulseTransition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(720), RepeatMode.Reverse),
            label = "voice_wave",
        )
        wave
    } else {
        0.35f
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clip(AgyntShapes.cardExpressive)
            .background(colors.stratumBase)
            .border(1.dp, colors.hairline, AgyntShapes.cardExpressive),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val interruptLabel = stringResource(R.string.voice_tap_to_interrupt)
            val isSpeaking = voiceState.phase == VoiceModePhase.SPEAKING
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .semantics(mergeDescendants = true) {}
                    .then(
                        if (isSpeaking) {
                            Modifier.clickable(
                                role = Role.Button,
                                onClickLabel = interruptLabel,
                                onClick = onInterruptSpeaking,
                            )
                        } else {
                            Modifier
                        },
                    )
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(modifier = Modifier.size(36.dp)) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(speakerAccent.copy(alpha = 0.18f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = when {
                                voiceState.micMuted && !voiceState.isPlaybackOnly -> Icons.Rounded.MicOff
                                activeBriefing != null -> Icons.Rounded.GraphicEq
                                else -> Icons.Rounded.Mic
                            },
                            contentDescription = null,
                            tint = speakerAccent,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .align(Alignment.TopEnd)
                            .clip(CircleShape)
                            .background(speakerAccent),
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val voiceStatusLabel = resolveVoiceStatusLabel(voiceState)
                    val isAlertStatus = voiceState.errorMessage != null ||
                        (voiceState.micMuted && !voiceState.isPlaybackOnly) ||
                        voiceState.isRetryPaused
                    val headerPrimary = when {
                        activeBriefing != null -> speakerLabel
                        voiceState.minimized -> "${formatVoiceElapsed(voiceState.elapsedSeconds)} · $voiceStatusLabel"
                        else -> "$voiceStatusLabel · ${formatVoiceElapsed(voiceState.elapsedSeconds)}"
                    }
                    Text(
                        text = headerPrimary,
                        style = if (activeBriefing != null) MaterialTheme.typography.labelLarge else AgyntTextStyles.monoCode,
                        color = if (isAlertStatus) colors.signalCrimson else colors.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = if (voiceState.isBluetoothRoute || voiceState.audioRouteLabel == "Headphones") {
                                Icons.Rounded.Headphones
                            } else {
                                Icons.Rounded.PhoneAndroid
                            },
                            contentDescription = null,
                            tint = if (voiceState.isBluetoothRoute) colors.signalEmerald else colors.inkSecondary,
                            modifier = Modifier.size(13.dp),
                        )
                        Text(
                            text = if (activeBriefing != null) {
                                "${voiceState.audioRouteLabel} · ${formatVoiceElapsed(voiceState.elapsedSeconds)}"
                            } else {
                                voiceState.audioRouteLabel
                            },
                            style = AgyntTextStyles.monoMicro,
                            color = colors.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            if (voiceState.minimized && !voiceState.isPlaybackOnly) {
                VoiceControlCircle(
                    icon = if (voiceState.micMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                    contentDescription = stringResource(
                        if (voiceState.micMuted) R.string.voice_unmute_mic else R.string.voice_mute_mic,
                    ),
                    tint = if (voiceState.micMuted) colors.inkInverse else colors.inkPrimary,
                    containerColor = if (voiceState.micMuted) colors.signalCrimson else colors.stratumRaised,
                    onClick = onToggleMicMuted,
                )
            }

            VoiceControlCircle(
                icon = if (voiceState.minimized) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                contentDescription = if (voiceState.minimized) "Expand voice panel" else "Minimize voice panel",
                tint = colors.inkSecondary,
                containerColor = colors.stratumRaised,
                onClick = onToggleMinimized,
            )

            val endCallLabel = stringResource(R.string.voice_end_call)
            Box(
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .semantics(mergeDescendants = true) {
                        contentDescription = endCallLabel
                    }
                    .clickable(role = Role.Button, onClick = onEndCall),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    modifier = Modifier
                        .height(36.dp)
                        .clip(AgyntShapes.pill)
                        .background(colors.signalCrimson)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CallEnd,
                        contentDescription = null,
                        tint = colors.inkInverse,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.voice_end_short),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.inkInverse,
                    )
                }
            }
        }

        if (voiceState.minimized) {
            if (voiceState.phase == VoiceModePhase.SPEAKING) {
                HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                VoiceInterruptButton(
                    onClick = onInterruptSpeaking,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            } else if (voiceState.isRetryPaused) {
                HorizontalDivider(thickness = 1.dp, color = colors.hairline)
                VoiceInlineRetryRow(
                    errorMessage = voiceState.errorMessage ?: "Voice recognition paused.",
                    onRetry = onRetryListening,
                )
            }
        }

        if (!voiceState.minimized) {
            HorizontalDivider(thickness = 1.dp, color = colors.hairline)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (activeBriefing != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(colors.signalAmber),
                            )
                            Text(
                                text = activeBriefing.title,
                                style = MaterialTheme.typography.labelMedium,
                                color = colors.signalAmber,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        VoiceSessionScopeBadge(
                            scope = voiceState.sessionScope,
                            label = voiceState.sessionScopeLabel,
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        VoiceEqualizerBars(
                            phase = voiceState.phase,
                            micMuted = voiceState.micMuted,
                            idleWave = idleWave,
                            rmsLevelFlow = voiceRmsLevelFlow,
                            accent = if (voiceState.phase == VoiceModePhase.SPEAKING) colors.signalSky else speakerAccent,
                            motionDisabled = motionDisabled,
                        )
                        val briefingSummaryText = activeBriefing.spokenSummary.ifBlank {
                            voiceState.lastSpokenReply.ifBlank { voiceState.statusHint }
                        }
                        val debouncedBriefingStatus = rememberDebouncedStatusAnnouncement(
                            rawStatus = "$speakerLabel. ${activeBriefing.title}. $briefingSummaryText",
                            debounceMs = TRANSCRIPT_STATUS_DEBOUNCE_MS,
                        )
                        Text(
                            text = briefingSummaryText,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkPrimary,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .statusLiveRegion(announcement = debouncedBriefingStatus),
                        )
                    }

                    Text(
                        text = voiceState.errorMessage ?: if (voiceState.isPlaybackOnly) {
                            "Tap \"Mark read\", \"Skip\", or \"Follow up\"."
                        } else {
                            "Say \"next\", \"mark read\", or \"follow up\"."
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (voiceState.errorMessage != null) colors.signalCrimson else colors.inkMuted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = if (voiceState.errorMessage != null) Modifier.alertLiveRegion() else Modifier,
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BriefingTriageButton(
                            label = "Mark read",
                            contentColor = colors.signalSky,
                            containerColor = colors.signalSkyDim,
                            borderColor = colors.signalSky.copy(alpha = 0.45f),
                            onClick = onMarkBriefingRead,
                            modifier = Modifier.weight(1f),
                        )
                        BriefingTriageButton(
                            label = "Skip",
                            contentColor = colors.inkPrimary,
                            containerColor = colors.stratumRaised,
                            borderColor = colors.hairline,
                            onClick = onSkipBriefing,
                            modifier = Modifier.weight(1f),
                        )
                        BriefingTriageButton(
                            label = "Follow up",
                            contentColor = colors.signalAmber,
                            containerColor = colors.signalAmberDim,
                            borderColor = colors.signalAmber.copy(alpha = 0.35f),
                            onClick = onFollowUpBriefing,
                            modifier = Modifier.weight(1f),
                        )
                    }

                    if (voiceState.phase == VoiceModePhase.SPEAKING) {
                        VoiceInterruptButton(onClick = onInterruptSpeaking)
                    } else if (voiceState.isRetryPaused) {
                        VoiceInlineRetryButton(onClick = onRetryListening)
                    }
                } else {
                    if (attachedPriorScreen != null || stagedPhotos.isNotEmpty()) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (attachedPriorScreen != null) {
                                PriorScreenContextChip(
                                    snapshot = attachedPriorScreen,
                                    ageSeconds = voiceState.attachedPriorScreenAgeSeconds,
                                    onInspect = { showPriorScreenInspectSheet = true },
                                    onDismiss = onDismissPriorScreenContext,
                                )
                            }
                            stagedPhotos.forEach { photo ->
                                StagedPhotoContextChip(
                                    attachment = photo,
                                    onInspect = { inspectedPhoto = photo },
                                    onDismiss = { onRemoveStagedAttachment(photo.id) },
                                )
                            }
                        }
                    }

                    VoiceScreenOffCockpitRow(
                        enabled = voiceState.screenOffCockpitEnabled,
                        onToggle = onToggleScreenOffCockpit,
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            VoiceEqualizerBars(
                                phase = voiceState.phase,
                                micMuted = voiceState.micMuted,
                                idleWave = idleWave,
                                rmsLevelFlow = voiceRmsLevelFlow,
                                accent = speakerAccent,
                                motionDisabled = motionDisabled,
                            )

                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                val primaryLine = when {
                                    voiceState.errorMessage != null -> voiceState.errorMessage
                                    voiceState.partialTranscript.isNotBlank() -> "\"${voiceState.partialTranscript}\""
                                    voiceState.phase == VoiceModePhase.SPEAKING && voiceState.lastSpokenReply.isNotBlank() ->
                                        voiceState.lastSpokenReply
                                    else -> voiceState.statusHint
                                }
                                val hasError = voiceState.errorMessage != null
                                val debouncedPrimaryLine = rememberDebouncedStatusAnnouncement(
                                    rawStatus = primaryLine,
                                    debounceMs = TRANSCRIPT_STATUS_DEBOUNCE_MS,
                                    immediatePredicate = { hasError },
                                )
                                Text(
                                    text = primaryLine,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (hasError) colors.signalCrimson else colors.inkPrimary,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.noticeLiveRegion(
                                        severity = if (hasError) NoticeSeverity.ERROR else NoticeSeverity.INFO,
                                        announcement = debouncedPrimaryLine,
                                    ),
                                )
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            VoiceSessionScopeBadge(
                                scope = voiceState.sessionScope,
                                label = voiceState.sessionScopeLabel,
                            )
                            if (voiceState.phase != VoiceModePhase.SPEAKING && !voiceState.isRetryPaused) {
                                val hintSub = when {
                                    voiceState.errorMessage != null -> voiceState.statusHint
                                    activeApproval != null -> "Say \"allow once\", \"deny\", or \"next\""
                                    voiceState.phase == VoiceModePhase.PROCESSING ->
                                        "Say \"stop\" · \"what is running\""
                                    attachedPriorScreen != null ->
                                        "Passwords redacted · Say 'bye' to end"
                                    else -> "Say \"what is running\" · \"bye\""
                                }
                                Text(
                                    text = hintSub,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.inkMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(start = 8.dp),
                                )
                            }
                        }
                    }

                    if (activeApproval != null) {
                        VoiceApprovalQueueCard(
                            item = activeApproval,
                            queueSize = voiceState.approvalQueue.size,
                            onDeny = { onResolveQueuedApproval(activeApproval, false) },
                            onAllowOnce = { onResolveQueuedApproval(activeApproval, true) },
                            onNext = onSkipQueuedApproval,
                        )
                    }

                    if (secondarySession != null) {
                        VoiceSecondarySessionRow(
                            session = secondarySession,
                            onSwitchFocus = { onSwitchSessionFocus(secondarySession.conversationId) },
                        )
                    }

                    if (voiceState.phase == VoiceModePhase.SPEAKING) {
                        VoiceInterruptButton(onClick = onInterruptSpeaking)
                    } else if (voiceState.isRetryPaused) {
                        VoiceInlineRetryButton(onClick = onRetryListening)
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.hairline)

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    if (!voiceState.isPlaybackOnly) {
                        VoiceControlCircle(
                            icon = if (voiceState.micMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                            contentDescription = stringResource(
                                if (voiceState.micMuted) R.string.voice_unmute_mic else R.string.voice_mute_mic,
                            ),
                            tint = if (voiceState.micMuted) colors.inkInverse else colors.inkPrimary,
                            containerColor = if (voiceState.micMuted) colors.signalCrimson else colors.stratumRaised,
                            onClick = onToggleMicMuted,
                        )
                    }

                    VoiceControlCircle(
                        icon = if (voiceState.agentMuted) Icons.AutoMirrored.Rounded.VolumeOff else Icons.AutoMirrored.Rounded.VolumeUp,
                        contentDescription = stringResource(
                            if (voiceState.agentMuted) R.string.voice_unmute_agent else R.string.voice_mute_agent,
                        ),
                        tint = if (voiceState.agentMuted) colors.signalAmber else colors.inkPrimary,
                        containerColor = if (voiceState.agentMuted) colors.signalAmberDim else colors.stratumRaised,
                        onClick = onToggleAgentMuted,
                    )

                    val speedLabel = String.format(Locale.US, "%.2gx", voiceState.speed)
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics(mergeDescendants = true) {
                                contentDescription = "Speech speed $speedLabel. Tap to change."
                                role = Role.Button
                            }
                            .clickable(role = Role.Button, onClick = onCycleSpeed),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .height(34.dp)
                                .clip(AgyntShapes.pill)
                                .background(colors.stratumRaised)
                                .border(1.dp, colors.signalSky.copy(alpha = 0.35f), AgyntShapes.pill)
                                .padding(horizontal = 12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = speedLabel,
                                style = AgyntTextStyles.monoMicro,
                                color = colors.signalSky,
                            )
                        }
                    }

                    if (!voiceState.isPlaybackOnly) {
                        VoiceControlCircle(
                            icon = Icons.Rounded.PhotoCamera,
                            contentDescription = stringResource(R.string.voice_snap_photo),
                            tint = colors.signalSky,
                            containerColor = colors.signalSkyDim,
                            borderColor = colors.signalSky.copy(alpha = 0.45f),
                            onClick = onSnapPhoto,
                            modifier = Modifier.testTag("voice_snap_photo_button"),
                        )
                    }

                    VoiceControlCircle(
                        icon = Icons.Rounded.RecordVoiceOver,
                        contentDescription = stringResource(R.string.voice_choose_voice),
                        tint = colors.inkSecondary,
                        containerColor = colors.stratumRaised,
                        onClick = onOpenVoicePicker,
                    )

                    if (!reduceMotion) {
                        VoiceControlCircle(
                            icon = if (motionPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                            contentDescription = stringResource(
                                if (motionPaused) R.string.voice_resume_animation else R.string.voice_pause_animation,
                            ),
                            tint = if (motionPaused) colors.signalSky else colors.inkSecondary,
                            containerColor = if (motionPaused) colors.signalSkyDim else colors.stratumRaised,
                            onClick = { motionPaused = !motionPaused },
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.voice_earbud_hint),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.inkMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
        }
    }

    if (showPriorScreenInspectSheet && attachedPriorScreen != null) {
        PriorScreenContextInspectSheet(
            snapshot = attachedPriorScreen,
            ageSeconds = voiceState.attachedPriorScreenAgeSeconds,
            onRemove = {
                showPriorScreenInspectSheet = false
                onDismissPriorScreenContext()
            },
            onDismiss = { showPriorScreenInspectSheet = false },
        )
    }

    inspectedPhoto?.let { photo ->
        StagedPhotoInspectSheet(
            attachment = photo,
            onRemove = {
                inspectedPhoto = null
                onRemoveStagedAttachment(photo.id)
            },
            onDismiss = { inspectedPhoto = null },
        )
    }
}

@Composable
fun StagedPhotoContextChip(
    attachment: ComposerAttachment,
    onInspect: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    val thumb by produceState<ImageBitmap?>(initialValue = null, attachment.localPath) {
        value = withContext(Dispatchers.IO) { decodeSmallThumbnail(attachment.localPath, 96) }
    }
    val label = if (attachment.displayName.startsWith("capture_")) {
        "Photo · Just now"
    } else {
        "Photo · ${attachment.displayName}"
    }
    Row(
        modifier = modifier
            .testTag("voice_staged_photo_chip")
            .clip(AgyntShapes.pill)
            .background(colors.stratumRaised)
            .border(1.dp, colors.hairline, AgyntShapes.pill)
            .padding(start = 6.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val bitmap = thumb
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .border(1.dp, colors.hairline, RoundedCornerShape(8.dp)),
            )
        } else {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.signalSkyDim)
                    .border(1.dp, colors.signalSky.copy(alpha = 0.35f), RoundedCornerShape(8.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Image,
                    contentDescription = null,
                    tint = colors.signalSky,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = colors.inkPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 140.dp),
        )
        Box(
            modifier = Modifier
                .testTag("voice_staged_photo_inspect")
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .clip(AgyntShapes.pill)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = "Inspect attached photo ${attachment.displayName}"
                }
                .clickable(role = Role.Button, onClick = onInspect)
                .padding(horizontal = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "Inspect",
                style = MaterialTheme.typography.labelSmall,
                color = colors.signalSky,
                maxLines = 1,
            )
        }
        Box(
            modifier = Modifier
                .testTag("voice_staged_photo_dismiss")
                .size(48.dp)
                .clip(CircleShape)
                .semantics(mergeDescendants = true) {
                    role = Role.Button
                    contentDescription = "Remove photo ${attachment.displayName}"
                }
                .clickable(role = Role.Button, onClick = onDismiss),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(colors.stratumElevated),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = null,
                    tint = colors.inkSecondary,
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StagedPhotoInspectSheet(
    attachment: ComposerAttachment,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    val preview by produceState<ImageBitmap?>(initialValue = null, attachment.localPath) {
        value = withContext(Dispatchers.IO) { decodeSmallThumbnail(attachment.localPath, 1024) }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.stratumBase,
        contentColor = colors.inkPrimary,
        shape = AgyntShapes.sheetTop,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Attached photo",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.inkPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = "${attachment.displayName} · ${AttachmentStagingManager.formatFileSize(attachment.sizeBytes)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.inkSecondary,
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 160.dp, max = 360.dp)
                    .clip(AgyntShapes.compactRow)
                    .background(colors.stratumRaised)
                    .border(1.dp, colors.hairline, AgyntShapes.compactRow),
                contentAlignment = Alignment.Center,
            ) {
                val bitmap = preview
                if (bitmap != null) {
                    Image(
                        bitmap = bitmap,
                        contentDescription = attachment.displayName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Image,
                        contentDescription = null,
                        tint = colors.inkMuted,
                        modifier = Modifier.size(48.dp),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onRemove,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Remove photo", color = colors.signalCrimson)
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Close", color = colors.signalSky)
                }
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
fun PriorScreenContextChip(
    snapshot: PriorScreenSnapshot,
    ageSeconds: Long,
    onInspect: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    val ageLabel = AmbientScreenContextFormatter.formatAgeLabel(ageSeconds)
    Row(
        modifier = modifier
            .testTag("prior_screen_context_chip")
            .clip(AgyntShapes.pill)
            .background(colors.stratumRaised)
            .border(1.dp, colors.hairline, AgyntShapes.pill)
            .padding(start = 10.dp, end = 4.dp, top = 3.dp, bottom = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Smartphone,
            contentDescription = null,
            tint = colors.inkSecondary,
            modifier = Modifier.size(14.dp),
        )
        Text(
            text = "${snapshot.appLabel} · $ageLabel",
            style = MaterialTheme.typography.labelSmall,
            color = colors.inkPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = "Inspect",
            style = MaterialTheme.typography.labelSmall,
            color = colors.signalSky,
            maxLines = 1,
            modifier = Modifier
                .testTag("prior_screen_context_inspect")
                .clip(AgyntShapes.pill)
                .semantics {
                    role = Role.Button
                    contentDescription = "Inspect screen context from ${snapshot.appLabel}"
                }
                .clickable(role = Role.Button, onClick = onInspect)
                .padding(horizontal = 6.dp, vertical = 2.dp),
        )
        Box(
            modifier = Modifier
                .testTag("prior_screen_context_dismiss")
                .size(24.dp)
                .clip(CircleShape)
                .semantics {
                    role = Role.Button
                    contentDescription = "Dismiss screen context"
                }
                .clickable(role = Role.Button, onClick = onDismiss),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = null,
                tint = colors.inkSecondary,
                modifier = Modifier.size(14.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PriorScreenContextInspectSheet(
    snapshot: PriorScreenSnapshot,
    ageSeconds: Long,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    val ageLabel = AmbientScreenContextFormatter.formatAgeLabel(ageSeconds)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.stratumBase,
        contentColor = colors.inkPrimary,
        shape = AgyntShapes.sheetTop,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "${snapshot.appLabel} screen context",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.inkPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = "${snapshot.packageName} · Captured $ageLabel · Passwords & secrets redacted",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.inkSecondary,
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp, max = 300.dp)
                    .clip(AgyntShapes.compactRow)
                    .background(colors.stratumRaised)
                    .border(1.dp, colors.hairline, AgyntShapes.compactRow)
                    .verticalScroll(rememberScrollState())
                    .padding(12.dp),
            ) {
                Text(
                    text = snapshot.formattedTree,
                    style = AgyntTextStyles.monoMicro,
                    color = colors.inkPrimary,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onRemove,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Remove context", color = colors.signalCrimson)
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Close", color = colors.signalSky)
                }
            }
            Spacer(Modifier.height(10.dp))
        }
    }
}

@Composable
private fun VoiceScreenOffCockpitRow(
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    AgyntToggleRow(
        checked = enabled,
        onCheckedChange = onToggle,
        modifier = modifier
            .fillMaxWidth()
            .clip(AgyntShapes.compactRow)
            .background(colors.stratumRaised)
            .border(1.dp, colors.hairline, AgyntShapes.compactRow),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        switchColors = SwitchDefaults.colors(
            checkedThumbColor = colors.inkInverse,
            checkedTrackColor = colors.signalEmerald,
            uncheckedThumbColor = colors.inkSecondary,
            uncheckedTrackColor = colors.stratumBase,
            uncheckedBorderColor = colors.hairline,
        ),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = stringResource(R.string.voice_screen_off_cockpit_title),
                style = MaterialTheme.typography.labelLarge,
                color = colors.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.voice_screen_off_cockpit_subtitle),
                style = MaterialTheme.typography.labelSmall,
                color = colors.inkSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun VoiceApprovalQueueCard(
    item: VoiceApprovalQueueItem,
    queueSize: Int,
    onDeny: () -> Unit,
    onAllowOnce: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    val badgeColor = if (item.requiresOnScreenConfirmation) colors.signalAmber else colors.signalCrimson
    val badgeBg = if (item.requiresOnScreenConfirmation) colors.signalAmberDim else colors.signalCrimsonDim
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(AgyntShapes.compactRow)
            .background(colors.stratumRaised)
            .border(1.dp, colors.hairline, AgyntShapes.compactRow)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = item.sessionLabel,
                style = MaterialTheme.typography.labelLarge,
                color = colors.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Box(
                modifier = Modifier
                    .clip(AgyntShapes.pill)
                    .background(badgeBg)
                    .border(1.dp, badgeColor.copy(alpha = 0.4f), AgyntShapes.pill)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Text(
                    text = stringResource(
                        if (item.requiresOnScreenConfirmation) {
                            R.string.voice_on_screen_only
                        } else {
                            R.string.voice_needs_approval
                        },
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = badgeColor,
                    maxLines = 1,
                )
            }
            if (queueSize > 1) {
                TextButton(
                    onClick = onNext,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = "${stringResource(R.string.voice_next_queued)} (1/$queueSize)",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.signalSky,
                    )
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(AgyntShapes.compactRow)
                .background(colors.stratumBase)
                .border(1.dp, colors.hairline, AgyntShapes.compactRow)
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            Text(
                text = item.commandPreview,
                style = AgyntTextStyles.monoMicro,
                color = colors.inkPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BriefingTriageButton(
                label = stringResource(R.string.permission_deny),
                contentColor = colors.inkPrimary,
                containerColor = colors.stratumBase,
                borderColor = colors.hairline,
                onClick = onDeny,
                modifier = Modifier.weight(1f),
            )
            BriefingTriageButton(
                label = stringResource(R.string.permission_allow_once),
                contentColor = colors.inkInverse,
                containerColor = colors.signalSky,
                borderColor = colors.signalSky,
                onClick = onAllowOnce,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun VoiceSecondarySessionRow(
    session: VoiceActiveSessionItem,
    onSwitchFocus: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(AgyntShapes.compactRow)
            .background(colors.stratumRaised)
            .border(1.dp, colors.hairline, AgyntShapes.compactRow)
            .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = session.label,
                style = MaterialTheme.typography.labelLarge,
                color = colors.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = session.statusSummary,
                style = MaterialTheme.typography.labelSmall,
                color = colors.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TextButton(
            onClick = onSwitchFocus,
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(
                text = stringResource(R.string.voice_switch_focus),
                style = MaterialTheme.typography.labelMedium,
                color = colors.signalSky,
            )
        }
    }
}

@Composable
private fun VoiceEqualizerBars(
    phase: VoiceModePhase,
    micMuted: Boolean,
    idleWave: Float,
    rmsLevelFlow: StateFlow<Float>,
    accent: Color,
    motionDisabled: Boolean = false,
) {
    val energy = if (motionDisabled) {
        when (phase) {
            VoiceModePhase.SPEAKING -> 0.5f
            VoiceModePhase.LISTENING -> if (micMuted) 0.15f else 0.4f
            VoiceModePhase.PROCESSING -> 0.35f
            else -> 0.2f
        }
    } else {
        val rmsLevel by rmsLevelFlow.collectAsState()
        val smoothRms by animateFloatAsState(
            targetValue = rmsLevel.coerceIn(0f, 1f),
            animationSpec = tween(110),
            label = "voice_rms",
        )
        when (phase) {
            VoiceModePhase.SPEAKING -> idleWave
            VoiceModePhase.LISTENING -> if (micMuted) 0.15f else maxOf(0.25f, smoothRms)
            VoiceModePhase.PROCESSING -> idleWave * 0.6f
            else -> 0.2f
        }
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.height(30.dp),
    ) {
        val multipliers = listOf(0.55f, 0.9f, 1.0f, 0.8f, 0.5f)
        val barHeightsDp = multipliers.map { mult -> 6f + 22f * energy * mult }
        onVoiceEqualizerBarHeightsForTest?.invoke(barHeightsDp)
        barHeightsDp.forEach { barHeight ->
            Box(
                modifier = Modifier
                    .width(3.dp)
                    .height(barHeight.dp)
                    .clip(AgyntShapes.pill)
                    .background(accent),
            )
        }
    }
}

@Composable
private fun BriefingTriageButton(
    label: String,
    contentColor: Color,
    containerColor: Color,
    borderColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(AgyntShapes.pill)
            .background(containerColor)
            .border(1.dp, borderColor, AgyntShapes.pill)
            .semantics(mergeDescendants = true) {}
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun VoiceInterruptButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(AgyntShapes.pill)
            .background(colors.signalSkyDim)
            .border(1.dp, colors.signalSky.copy(alpha = 0.35f), AgyntShapes.pill)
            .semantics(mergeDescendants = true) {}
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.voice_tap_to_interrupt),
            style = MaterialTheme.typography.labelLarge,
            color = colors.signalSky,
        )
    }
}

@Composable
private fun VoiceInlineRetryButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(AgyntShapes.pill)
            .background(colors.signalCrimsonDim)
            .border(1.dp, colors.signalCrimson.copy(alpha = 0.45f), AgyntShapes.pill)
            .semantics(mergeDescendants = true) {}
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.action_retry),
            style = MaterialTheme.typography.labelLarge,
            color = colors.signalCrimson,
        )
    }
}

@Composable
private fun VoiceInlineRetryRow(
    errorMessage: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 8.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = errorMessage,
            style = MaterialTheme.typography.labelSmall,
            color = colors.signalCrimson,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        TextButton(
            onClick = onRetry,
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(stringResource(R.string.action_retry), color = colors.signalCrimson)
        }
    }
}

@Composable
private fun VoiceControlCircle(
    icon: ImageVector,
    contentDescription: String,
    tint: Color,
    containerColor: Color,
    onClick: () -> Unit,
    borderColor: Color? = null,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(48.dp)
            .clip(CircleShape)
            .semantics(mergeDescendants = true) {
                this.contentDescription = contentDescription
            }
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(containerColor)
                .then(
                    if (borderColor != null) {
                        Modifier.border(1.dp, borderColor, CircleShape)
                    } else {
                        Modifier
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = tint,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VoicePickerSheet(
    voices: List<VoiceOption>,
    selectedVoiceId: String?,
    onSelectVoice: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.stratumBase,
        contentColor = colors.inkPrimary,
        shape = AgyntShapes.sheetTop,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.voice_sheet_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.inkPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = "Tap a voice to preview and apply immediately.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                )
            }

            if (voices.isEmpty()) {
                Text(
                    text = "Using system default speech voice.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkMuted,
                    modifier = Modifier.padding(vertical = 12.dp),
                )
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(260.dp)
                        .selectableGroup(),
                ) {
                    items(voices, key = { it.id }) { opt ->
                        val selected = opt.id == selectedVoiceId
                        AgyntRadioRow(
                            selected = selected,
                            onClick = { onSelectVoice(opt.id) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(AgyntShapes.compactRow)
                                .background(if (selected) colors.signalSkyDim else colors.stratumRaised)
                                .border(
                                    1.dp,
                                    if (selected) colors.signalSky else colors.hairline,
                                    AgyntShapes.compactRow,
                                ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = opt.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (selected) colors.signalSky else colors.inkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = opt.localeTag,
                                    style = AgyntTextStyles.monoMicro,
                                    color = colors.inkMuted,
                                )
                            }
                            if (selected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = colors.signalSky,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
        }
    }
}

internal fun formatVoiceElapsed(totalSeconds: Long): String {
    val mins = totalSeconds / 60L
    val secs = totalSeconds % 60L
    return String.format(Locale.US, "%02d:%02d", mins, secs)
}

internal fun resolveVoiceStatusLabel(voiceState: VoiceModeUiState): String = when {
    voiceState.errorMessage != null -> "Error"
    voiceState.isPausedForCamera -> "Camera"
    voiceState.isRetryPaused -> "Paused"
    voiceState.micMuted && !voiceState.isPlaybackOnly -> "Muted"
    voiceState.phase == VoiceModePhase.CONNECTING -> "Connecting"
    voiceState.phase == VoiceModePhase.SPEAKING -> "Speaking"
    voiceState.phase == VoiceModePhase.PROCESSING -> "Thinking"
    voiceState.isPlaybackOnly -> "Ready"
    voiceState.phase == VoiceModePhase.LISTENING && voiceState.partialTranscript.isNotBlank() -> "Hearing you"
    voiceState.phase == VoiceModePhase.LISTENING -> "Listening"
    else -> "Ready"
}
