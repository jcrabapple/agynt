package us.snakepit.agynt.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import us.snakepit.agynt.data.WebSearchProvider
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.ui.controllers.NoticeSeverity

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WebSearchConfigCard(
    activeProvider: WebSearchProvider,
    savedSearxngUrl: String,
    savedKeyProviders: Set<WebSearchProvider>,
    testInProgress: Boolean,
    testResult: WebSearchTestResult?,
    onSave: (provider: WebSearchProvider, apiKeyInput: String?, searxngUrl: String, clearApiKey: Boolean) -> Unit,
    onTestSearch: (provider: WebSearchProvider, apiKeyOverride: String?, searxngUrl: String) -> Unit,
    onClearTestResult: () -> Unit,
) {
    val colors = AgyntTheme.colors
    var selectedProvider by remember(activeProvider) { mutableStateOf(activeProvider) }
    var searxngUrlDraft by remember(savedSearxngUrl) { mutableStateOf(savedSearxngUrl) }
    val apiKeyState = remember { TextFieldState() }
    var showApiKey by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(selectedProvider) {
        apiKeyState.clearText()
        showApiKey = false
    }

    val hasSavedKeyForSelected = selectedProvider in savedKeyProviders
    val statusSubtitle = when {
        activeProvider == WebSearchProvider.DEFAULT_KEYLESS ->
            "Default (Keyless) · Works out of the box"
        activeProvider.requiresBaseUrl ->
            if (savedSearxngUrl.isNotBlank()) "${activeProvider.label} · Configured (falls back to keyless on error)"
            else "${activeProvider.label} · URL needed (currently using keyless fallback)"
        activeProvider in savedKeyProviders ->
            "${activeProvider.label} · Encrypted key saved (falls back to keyless on error)"
        else ->
            "${activeProvider.label} · API key needed (currently using keyless fallback)"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.cardExpressive)
            .background(colors.stratumBase)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = "Web Search",
                style = MaterialTheme.typography.titleMedium,
                color = colors.inkPrimary,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = statusSubtitle,
                style = MaterialTheme.typography.labelSmall,
                color = if (activeProvider == WebSearchProvider.DEFAULT_KEYLESS ||
                    (activeProvider.requiresApiKey && activeProvider in savedKeyProviders) ||
                    (activeProvider.requiresBaseUrl && savedSearxngUrl.isNotBlank())
                ) {
                    colors.signalEmerald
                } else {
                    colors.inkMuted
                },
            )
        }

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            WebSearchProvider.entries.forEach { provider ->
                AgyntPillFilterChip(
                    selected = selectedProvider == provider,
                    onClick = {
                        selectedProvider = provider
                        onClearTestResult()
                    },
                    label = provider.label,
                )
            }
        }

        if (!(selectedProvider == WebSearchProvider.DEFAULT_KEYLESS && activeProvider == WebSearchProvider.DEFAULT_KEYLESS)) {
            Text(
                text = selectedProvider.description,
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkSecondary,
            )
        }

        if (selectedProvider.requiresApiKey) {
            OutlinedSecureTextField(
                state = apiKeyState,
                label = { Text("${selectedProvider.label} API Key") },
                placeholder = {
                    Text(
                        if (hasSavedKeyForSelected) {
                            "Saved in encrypted vault (enter new key to replace)"
                        } else {
                            "Enter ${selectedProvider.label} API key"
                        },
                    )
                },
                textObfuscationMode = if (showApiKey) {
                    TextObfuscationMode.Visible
                } else {
                    TextObfuscationMode.RevealLastTyped
                },
                trailingIcon = {
                    IconButton(onClick = { showApiKey = !showApiKey }) {
                        Icon(
                            imageVector = if (showApiKey) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                            contentDescription = if (showApiKey) "Hide API key" else "Show API key",
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            )
            if (hasSavedKeyForSelected) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Stored with AES-256-GCM encryption",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.signalEmerald,
                    )
                    TextButton(
                        onClick = {
                            apiKeyState.clearText()
                            onSave(selectedProvider, null, searxngUrlDraft, true)
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text("Remove key", color = colors.signalCrimson)
                    }
                }
            }
        }

        if (selectedProvider.requiresBaseUrl) {
            OutlinedTextField(
                value = searxngUrlDraft,
                onValueChange = { searxngUrlDraft = it },
                label = { Text("SearXNG Instance URL") },
                placeholder = { Text("https://search.example.com") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = {
                    val enteredKey = apiKeyState.text.toString().trim().takeIf { it.isNotEmpty() }
                    onSave(selectedProvider, enteredKey, searxngUrlDraft, false)
                    apiKeyState.clearText()
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Save")
            }

            OutlinedButton(
                onClick = {
                    val enteredKey = apiKeyState.text.toString().trim().takeIf { it.isNotEmpty() }
                    onTestSearch(selectedProvider, enteredKey, searxngUrlDraft)
                },
                enabled = !testInProgress,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                if (testInProgress) {
                    val testingAnnouncement = rememberDebouncedStatusAnnouncement(
                        rawStatus = "Testing web search…",
                    )
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Testing…",
                        modifier = Modifier.statusLiveRegion(announcement = testingAnnouncement),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Test Search")
                }
            }
        }

        if (testResult != null) {
            AccessibleStatusBanner(
                severity = if (testResult.success) NoticeSeverity.SUCCESS else NoticeSeverity.ERROR,
                containerColor = if (testResult.success) colors.signalEmeraldDim else colors.signalCrimsonDim,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = testResult.message,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (testResult.success) colors.signalEmerald else colors.signalCrimson,
                )
            }
        }
    }
}
