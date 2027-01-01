package us.snakepit.agynt.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import us.snakepit.agynt.R
import us.snakepit.agynt.accessibility.AmbientScreenContextFormatter
import us.snakepit.agynt.accessibility.PriorScreenSnapshot
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme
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
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clip(AgyntShapes.compactRow)
            .background(colors.signalCrimsonDim)
            .border(1.dp, colors.signalCrimson.copy(alpha = 0.45f), AgyntShapes.compactRow)
            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.ErrorOutline,
            contentDescription = null,
            tint = colors.signalCrimson,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = banner.message,
            style = MaterialTheme.typography.labelSmall,
            color = colors.inkPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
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
    onEndCall: () -> Unit,
    modifier: Modifier = Modifier,
) {
    onVoiceModeCallPanelComposedForTest?.invoke()
    val colors = AgyntTheme.colors
    var showPriorScreenInspectSheet by remember { mutableStateOf(false) }
    val attachedPriorScreen = voiceState.attachedPriorScreen
    LaunchedEffect(attachedPriorScreen) {
        if (attachedPriorScreen == null) {
            showPriorScreenInspectSheet = false
        }
    }
    val briefingQueue = voiceState.briefingQueue
    val activeBriefing = briefingQueue?.currentItem
    val isUserTurn = voiceState.phase == VoiceModePhase.LISTENING && voiceState.partialTranscript.isNotBlank()
    val speakerLabel = when {
        activeBriefing != null -> "Agynt · Briefing ${briefingQueue.displayPosition} of ${briefingQueue.totalCount}"
        isUserTurn -> "You"
        else -> "Agynt"
    }
    val speakerAccent = when {
        activeBriefing != null && voiceState.phase == VoiceModePhase.SPEAKING -> colors.signalSky
        voiceState.micMuted && !voiceState.isPlaybackOnly -> colors.signalCrimson
        isUserTurn -> colors.signalEmerald
        voiceState.phase == VoiceModePhase.SPEAKING -> colors.signalSky
        else -> colors.signalViolet
    }

    val shouldPulse = !voiceState.minimized &&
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
                .padding(horizontal = 8.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 48.dp)
                    .clickable {
                        if (voiceState.phase == VoiceModePhase.SPEAKING) onInterruptSpeaking()
                    }
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(speakerAccent.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isUserTurn) Icons.Rounded.Mic else Icons.Rounded.GraphicEq,
                        contentDescription = null,
                        tint = speakerAccent,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Column {
                    val voiceStatusLabel = resolveVoiceStatusLabel(voiceState)
                    val isAlertStatus = voiceState.errorMessage != null ||
                        (voiceState.micMuted && !voiceState.isPlaybackOnly) ||
                        voiceState.isRetryPaused
                    Text(
                        text = speakerLabel,
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${formatVoiceElapsed(voiceState.elapsedSeconds)} · $voiceStatusLabel",
                        style = AgyntTextStyles.monoMicro,
                        color = if (isAlertStatus) colors.signalCrimson else colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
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
                        role = Role.Button
                        contentDescription = endCallLabel
                    }
                    .clickable(onClick = onEndCall),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .height(34.dp)
                        .clip(AgyntShapes.pill)
                        .background(colors.signalCrimson)
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CallEnd,
                        contentDescription = null,
                        tint = colors.inkInverse,
                        modifier = Modifier.size(16.dp),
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
                    .padding(horizontal = 16.dp, vertical = 10.dp),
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
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = voiceState.phase == VoiceModePhase.SPEAKING) {
                                onInterruptSpeaking()
                            },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        VoiceEqualizerBars(
                            phase = voiceState.phase,
                            micMuted = voiceState.micMuted,
                            idleWave = idleWave,
                            rmsLevelFlow = voiceRmsLevelFlow,
                            accent = if (voiceState.phase == VoiceModePhase.SPEAKING) colors.signalSky else speakerAccent,
                        )
                        Text(
                            text = activeBriefing.spokenSummary.ifBlank {
                                voiceState.lastSpokenReply.ifBlank { voiceState.statusHint }
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkPrimary,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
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

                    if (voiceState.isRetryPaused) {
                        VoiceInlineRetryButton(onClick = onRetryListening)
                    }
                } else {
                    if (attachedPriorScreen != null) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            PriorScreenContextChip(
                                snapshot = attachedPriorScreen,
                                ageSeconds = voiceState.attachedPriorScreenAgeSeconds,
                                onInspect = { showPriorScreenInspectSheet = true },
                                onDismiss = onDismissPriorScreenContext,
                            )
                            VoiceSessionScopeBadge(
                                scope = voiceState.sessionScope,
                                label = voiceState.sessionScopeLabel,
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.End,
                        ) {
                            VoiceSessionScopeBadge(
                                scope = voiceState.sessionScope,
                                label = voiceState.sessionScopeLabel,
                            )
                        }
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
                            accent = speakerAccent,
                        )

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            val primaryLine = when {
                                voiceState.errorMessage != null -> voiceState.errorMessage
                                voiceState.partialTranscript.isNotBlank() -> voiceState.partialTranscript
                                voiceState.phase == VoiceModePhase.SPEAKING && voiceState.lastSpokenReply.isNotBlank() ->
                                    voiceState.lastSpokenReply
                                else -> voiceState.statusHint
                            }
                            Text(
                                text = primaryLine,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (voiceState.errorMessage != null) colors.signalCrimson else colors.inkPrimary,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (voiceState.phase != VoiceModePhase.SPEAKING && !voiceState.isRetryPaused) {
                                val hintSub = when {
                                    voiceState.errorMessage != null -> voiceState.statusHint
                                    voiceState.phase == VoiceModePhase.PROCESSING &&
                                        voiceState.statusHint.contains("approval", ignoreCase = true) ->
                                        "Say \"allow\", \"deny\", or \"stop\""
                                    voiceState.phase == VoiceModePhase.PROCESSING ->
                                        "Say \"stop\" to cancel · \"bye\" to end"
                                    attachedPriorScreen != null ->
                                        "Passwords redacted · Say 'bye' to end"
                                    else -> "Say \"read my inbox\" · \"bye\" to end"
                                }
                                Text(
                                    text = hintSub,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.inkMuted,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    if (voiceState.phase == VoiceModePhase.SPEAKING) {
                        VoiceInterruptButton(onClick = onInterruptSpeaking)
                    } else if (voiceState.isRetryPaused) {
                        VoiceInlineRetryButton(onClick = onRetryListening)
                    }
                }
            }

            HorizontalDivider(thickness = 1.dp, color = colors.hairline)

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 2.dp),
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
                        .clickable(onClick = onCycleSpeed),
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

                VoiceControlCircle(
                    icon = Icons.Rounded.RecordVoiceOver,
                    contentDescription = stringResource(R.string.voice_choose_voice),
                    tint = colors.inkSecondary,
                    containerColor = colors.stratumRaised,
                    onClick = onOpenVoicePicker,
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
                .clickable(onClick = onInspect)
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
                .clickable(onClick = onDismiss),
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
private fun VoiceEqualizerBars(
    phase: VoiceModePhase,
    micMuted: Boolean,
    idleWave: Float,
    rmsLevelFlow: StateFlow<Float>,
    accent: Color,
) {
    val rmsLevel by rmsLevelFlow.collectAsState()
    val smoothRms by animateFloatAsState(
        targetValue = rmsLevel.coerceIn(0f, 1f),
        animationSpec = tween(110),
        label = "voice_rms",
    )
    Row(
        horizontalArrangement = Arrangement.spacedBy(3.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.height(30.dp),
    ) {
        val multipliers = listOf(0.55f, 0.9f, 1.0f, 0.8f, 0.5f)
        val energy = when (phase) {
            VoiceModePhase.SPEAKING -> idleWave
            VoiceModePhase.LISTENING -> if (micMuted) 0.15f else maxOf(0.25f, smoothRms)
            VoiceModePhase.PROCESSING -> idleWave * 0.6f
            else -> 0.2f
        }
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
            .semantics(mergeDescendants = true) {
                role = Role.Button
            }
            .clickable(onClick = onClick)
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
            .semantics(mergeDescendants = true) {
                role = Role.Button
            }
            .clickable(onClick = onClick)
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
            .semantics(mergeDescendants = true) {
                role = Role.Button
            }
            .clickable(onClick = onClick)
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
) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                this.contentDescription = contentDescription
            }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(containerColor),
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
                    modifier = Modifier.fillMaxWidth().height(260.dp),
                ) {
                    items(voices, key = { it.id }) { opt ->
                        val selected = opt.id == selectedVoiceId
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .clip(AgyntShapes.compactRow)
                                .background(if (selected) colors.signalSkyDim else colors.stratumRaised)
                                .border(
                                    1.dp,
                                    if (selected) colors.signalSky else colors.hairline,
                                    AgyntShapes.compactRow,
                                )
                                .semantics(mergeDescendants = true) {
                                    this.selected = selected
                                }
                                .clickable { onSelectVoice(opt.id) }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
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
