package us.snakepit.agynt.ui

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import us.snakepit.agynt.runtime.AuthUiState
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun OnboardingScreen(
    bootstrapState: BootstrapState,
    authState: AuthUiState,
    bootstrapLogs: List<String>,
    disableSeccomp: Boolean,
    onToggleDisableSeccomp: (Boolean) -> Unit,
    onBeginSetup: () -> Unit,
    onRetryBootstrap: () -> Unit,
    onStartSignIn: () -> Unit,
    onSubmitAuthCode: (String) -> Unit,
    onCancelSignIn: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val context = LocalContext.current
    var showDiagnostics by rememberSaveable { mutableStateOf(false) }
    var authCode by rememberSaveable { mutableStateOf("") }
    var lastOpenedUrl by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(authState) {
        if (authState is AuthUiState.AwaitingCode && authState.authUrl != lastOpenedUrl) {
            lastOpenedUrl = authState.authUrl
            openAuthUrl(context, authState.authUrl)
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
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.cardExpressive)
                    .background(colors.signalCrimsonDim)
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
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
            }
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
                        OutlinedButton(
                            onClick = { openAuthUrl(context, authState.authUrl) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp),
                        ) {
                            Icon(Icons.Rounded.OpenInBrowser, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Re-open Google Sign-In")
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
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable { showDiagnostics = !showDiagnostics }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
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
                        Switch(
                            checked = disableSeccomp,
                            onCheckedChange = onToggleDisableSeccomp,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AgyntShapes.compactRow)
                            .background(colors.stratumWell)
                            .padding(12.dp),
                    ) {
                        Text(
                            text = bootstrapLogs.takeLast(24).joinToString("\n").ifBlank { "No log output yet." },
                            style = AgyntTextStyles.monoCode,
                            color = colors.inkSecondary,
                        )
                    }
                }
            }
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

private fun openAuthUrl(context: Context, url: String) {
    val uri = Uri.parse(url)
    runCatching {
        CustomTabsIntent.Builder().build().launchUrl(context, uri)
    }.onFailure {
        runCatching {
            val fallback = Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(fallback)
        }
    }
}
