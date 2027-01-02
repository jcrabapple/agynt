package us.snakepit.agynt.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.AddToHomeScreen
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import us.snakepit.agynt.mcp.ActionGuardDecision
import us.snakepit.agynt.mcp.PendingActionGuard
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme

data class ActiveMicroAppSession(
    val appId: String,
    val title: String,
    val language: String,
    val sourceHtml: String,
    val isPinned: Boolean,
    val initialStorage: Map<String, String> = emptyMap(),
    val storageBytes: Long = 0L,
    val pendingGuard: PendingActionGuard? = null,
    val statusNotice: String? = null,
)

/**
 * Full-screen offline interactive micro-app runner matching the approved Obsidian / Warm Daylight
 * Stitch design mockup:
 * - Top bar with Back, Title + "Offline sandbox · Local state saved", and Pin / Pinned action pill
 * - Full-screen zero-network [InteractiveMicroAppWebView] with injected theme tokens
 * - Runaway-script watchdog pause banner with one-tap Reload
 * - Bottom docked Action Guard sheet naming the micro-app and requested tool
 */
@Composable
internal fun MicroAppRunnerScreen(
    session: ActiveMicroAppSession,
    onClose: () -> Unit,
    onTogglePin: () -> Unit,
    onAddHomeShortcut: () -> Unit,
    onBridgeMessage: suspend (String) -> String?,
    onResolveActionGuard: (requestId: String, decision: ActionGuardDecision) -> Unit,
) {
    val colors = AgyntTheme.colors
    var reloadToken by remember(session.appId) { mutableIntStateOf(0) }
    var isScriptPaused by remember(session.appId) { mutableStateOf(false) }

    BackHandler(onBack = onClose)

    val interactiveHtml = remember(session.appId, session.sourceHtml, session.language, colors, reloadToken) {
        SandboxedHtmlTemplates.buildInteractiveMicroAppHtml(
            source = session.sourceHtml,
            language = session.language,
            colors = colors,
            initialStorage = session.initialStorage,
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.stratumBase)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        // Top App Bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.stratumRaised)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier.size(AgyntTouchTargets.MinSize),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back",
                    tint = colors.inkSecondary,
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = session.title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                val subtitle = when {
                    isScriptPaused -> "Offline sandbox · Script paused"
                    session.storageBytes > 0L -> "Offline sandbox · Local state saved (${formatMicroAppBytes(session.storageBytes)})"
                    else -> "Offline sandbox · Local state saved"
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (isScriptPaused) colors.signalAmber else colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (session.isPinned) {
                IconButton(
                    onClick = onAddHomeShortcut,
                    modifier = Modifier.size(AgyntTouchTargets.MinSize),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.AddToHomeScreen,
                        contentDescription = "Add home screen shortcut",
                        tint = colors.signalSky,
                    )
                }
            }

            Button(
                onClick = onTogglePin,
                shape = AgyntShapes.pill,
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                colors = if (session.isPinned) {
                    ButtonDefaults.buttonColors(
                        containerColor = colors.signalSkyDim,
                        contentColor = colors.signalSky,
                    )
                } else {
                    ButtonDefaults.buttonColors(
                        containerColor = colors.signalSky,
                        contentColor = colors.inkInverse,
                    )
                },
                modifier = Modifier.heightIn(min = 36.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.PushPin,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = if (session.isPinned) "Pinned" else "Pin",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
        HorizontalDivider(color = colors.hairline)

        if (!session.statusNotice.isNullOrBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.signalSkyDim)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = session.statusNotice,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.signalSky,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        if (isScriptPaused) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.signalAmberDim)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Warning,
                    contentDescription = null,
                    tint = colors.signalAmber,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "Runaway script paused by watchdog.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkPrimary,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = {
                        isScriptPaused = false
                        reloadToken += 1
                    },
                    shape = AgyntShapes.pill,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    border = BorderStroke(1.dp, colors.signalAmber),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = colors.signalAmber,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Reload",
                        color = colors.signalAmber,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
            }
        }

        // Interactive Micro-App Canvas
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(colors.stratumBase),
        ) {
            InteractiveMicroAppWebView(
                html = interactiveHtml,
                reloadToken = reloadToken,
                onBridgeMessage = onBridgeMessage,
                onScriptPaused = { paused -> isScriptPaused = paused },
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Bottom Docked Action Guard Sheet
        session.pendingGuard?.let { guard ->
            MicroAppActionGuardSheet(
                guard = guard,
                onResolve = { decision -> onResolveActionGuard(guard.requestId, decision) },
            )
        }
    }
}

@Composable
internal fun MicroAppActionGuardSheet(
    guard: PendingActionGuard,
    onResolve: (ActionGuardDecision) -> Unit,
) {
    val colors = AgyntTheme.colors
    var showRaw by remember(guard.requestId) { mutableStateOf(false) }
    val accent = if (guard.isSensitive) colors.signalCrimson else colors.signalAmber
    val topRounded = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(topRounded)
            .background(colors.stratumElevated)
            .border(
                width = 1.5.dp,
                color = accent,
                shape = topRounded,
            )
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Shield,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = guard.headline,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = colors.inkPrimary,
                modifier = Modifier.semantics { heading() },
            )
        }

        Text(
            text = guard.summary,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.inkSecondary,
        )

        if (showRaw) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 100.dp)
                    .verticalScroll(rememberScrollState())
                    .clip(AgyntShapes.compactRow)
                    .background(colors.stratumWell)
                    .padding(10.dp),
            ) {
                Text(
                    text = guard.rawArgsJson,
                    style = AgyntTextStyles.monoCode,
                    color = colors.inkSecondary,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Button(
                onClick = { onResolve(ActionGuardDecision.ALLOW_ONCE) },
                shape = AgyntShapes.pill,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.signalSky,
                    contentColor = colors.inkInverse,
                ),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp),
            ) {
                Text(
                    text = "Allow once",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                )
            }

            if (guard.allowAlways && !guard.isSensitive) {
                OutlinedButton(
                    onClick = { onResolve(ActionGuardDecision.ALLOW_ALWAYS) },
                    shape = AgyntShapes.pill,
                    border = BorderStroke(1.dp, colors.hairlineStrong),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = colors.stratumRaised,
                        contentColor = colors.inkPrimary,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 44.dp),
                ) {
                    Text(
                        text = "Allow for app",
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                    )
                }
            }

            TextButton(
                onClick = { onResolve(ActionGuardDecision.DENY) },
                shape = AgyntShapes.pill,
                modifier = Modifier.heightIn(min = 44.dp),
            ) {
                Text(
                    text = "Deny",
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.inkSecondary,
                )
            }
        }

        TextButton(
            onClick = { showRaw = !showRaw },
            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
        ) {
            Text(
                text = if (showRaw) "Hide tool arguments" else "Inspect tool arguments",
                style = MaterialTheme.typography.labelSmall,
                color = colors.inkMuted,
            )
        }
    }
}

internal fun formatMicroAppBytes(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> String.format("%.1f KB", bytes / 1024.0)
    else -> String.format("%.2f MB", bytes / (1024.0 * 1024.0))
}
