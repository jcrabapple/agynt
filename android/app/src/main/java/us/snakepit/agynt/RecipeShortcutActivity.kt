package us.snakepit.agynt

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import us.snakepit.agynt.accessibility.AgyntAccessibilityService
import us.snakepit.agynt.accessibility.UiRecipe
import us.snakepit.agynt.accessibility.UiRecipeParameter
import us.snakepit.agynt.accessibility.UiRecipeShortcutHelper
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.mcp.ActionGuardDecision
import us.snakepit.agynt.mcp.PendingActionGuard
import us.snakepit.agynt.mcp.UiRecipeRunResult
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.AgyntOverlayScrim

/**
 * Translucent overlay activity launched from pinned Android home-screen shortcuts
 * or direct "Run" buttons in Mind → Tools / Edit UI Recipe.
 *
 * Executes saved UI recipes directly via [AgyntApp.uiRecipeRunner] with zero LLM calls,
 * preserving the single upfront Action Guard batch approval card, sensitive-step checkpoints,
 * and rendering extracted values in a compact result sheet with Copy and Send to Chat actions.
 */
class RecipeShortcutActivity : ComponentActivity() {
    private var themePreset by mutableStateOf(AgyntThemePreset.OBSIDIAN)
    private var loadedRecipe by mutableStateOf<UiRecipe?>(null)
    private var missingParams by mutableStateOf<List<UiRecipeParameter>>(emptyList())
    private var isLoading by mutableStateOf(true)
    private var isRunning by mutableStateOf(false)
    private var runResult by mutableStateOf<UiRecipeRunResult?>(null)
    private var loadError by mutableStateOf<String?>(null)
    private var copiedNotice by mutableStateOf(false)
    private var activeRunJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val app = application as? AgyntApp
        if (app == null) {
            finish()
            return
        }

        val recipeId = intent?.getStringExtra(UiRecipeShortcutHelper.EXTRA_RECIPE_ID)?.trim().orEmpty()
        if (recipeId.isEmpty()) {
            finish()
            return
        }

        setContent {
            val currentPreset = themePreset
            val pendingGuard by app.actionGuardBroker.pendingGuard.collectAsState()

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
                AgyntOverlayScrim(
                    onDismiss = {
                        if (!isRunning) {
                            finishOverlay()
                        }
                    },
                    dismissLabel = stringResource(R.string.action_dismiss),
                    scrimColor = colors.chassisVoid.copy(alpha = 0.65f),
                ) {
                    Surface(
                        shape = AgyntShapes.sheetTop,
                        color = colors.stratumBase.copy(alpha = 0.96f),
                        border = BorderStroke(1.dp, colors.hairline),
                        shadowElevation = 16.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        val recipe = loadedRecipe
                        val result = runResult
                        val error = loadError
                        val guard = pendingGuard

                        when {
                            guard != null && isRunning -> {
                                ShortcutActionGuardSheetContent(
                                    guard = guard,
                                    onApprove = {
                                        app.actionGuardBroker.resolve(guard.requestId, ActionGuardDecision.ALLOW_ONCE)
                                    },
                                    onDeny = {
                                        app.actionGuardBroker.resolve(guard.requestId, ActionGuardDecision.DENY)
                                    },
                                )
                            }

                            result != null && recipe != null -> {
                                RecipeRunResultSheetContent(
                                    recipe = recipe,
                                    result = result,
                                    copied = copiedNotice,
                                    onCopy = { copyResultToClipboard(recipe, result) },
                                    onSendToChat = { sendResultToChat(recipe, result) },
                                    onDone = { finishOverlay() },
                                )
                            }

                            error != null -> {
                                RecipeShortcutErrorSheetContent(
                                    message = error,
                                    showAccessibilitySettings = error.contains("Accessibility", ignoreCase = true),
                                    onOpenSettings = {
                                        runCatching {
                                            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                                        }
                                    },
                                    onDismiss = { finishOverlay() },
                                )
                            }

                            isLoading -> {
                                RecipeShortcutProgressSheetContent(
                                    title = "Loading recipe…",
                                    subtitle = "Preparing direct run",
                                    onCancel = { finishOverlay() },
                                )
                            }

                            isRunning && recipe != null -> {
                                RecipeShortcutProgressSheetContent(
                                    title = "Running ${recipe.name}…",
                                    subtitle = recipe.targetAppLabel.ifBlank { recipe.targetPackage },
                                    onCancel = {
                                        activeRunJob?.cancel()
                                        app.actionGuardBroker.cancelAll()
                                        finishOverlay()
                                    },
                                )
                            }

                            recipe != null && missingParams.isNotEmpty() -> {
                                RecipeParameterPromptSheetContent(
                                    recipe = recipe,
                                    missingParameters = missingParams,
                                    onCancel = { finishOverlay() },
                                    onRun = { supplied ->
                                        missingParams = emptyList()
                                        launchRecipeRun(app, recipe, supplied)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        loadAndStartRecipe(app, recipeId)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val app = application as? AgyntApp ?: return
        val newRecipeId = intent.getStringExtra(UiRecipeShortcutHelper.EXTRA_RECIPE_ID)?.trim().orEmpty()
        if (newRecipeId.isNotEmpty() && !isRunning && newRecipeId != loadedRecipe?.recipeId) {
            loadAndStartRecipe(app, newRecipeId)
        }
    }

    override fun onDestroy() {
        (application as? AgyntApp)?.isDirectRecipeRunActive = false
        super.onDestroy()
    }

    private fun loadAndStartRecipe(app: AgyntApp, recipeId: String) {
        isLoading = true
        loadError = null
        runResult = null
        copiedNotice = false
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val preset = app.preferences.themePreset.value
                val recipe = app.uiRecipeStore.getRecipe(recipeId)
                val groupEnabled = PhoneToolGroup.ACCESSIBILITY in app.preferences.enabledToolGroups.value
                Triple(preset, recipe, groupEnabled)
            }
            themePreset = loaded.first
            val recipe = loaded.second
            val groupEnabled = loaded.third
            isLoading = false

            if (recipe == null) {
                loadError = "Saved UI recipe was not found. It may have been deleted."
                return@launch
            }
            loadedRecipe = recipe

            if (!groupEnabled || !AgyntAccessibilityService.isConnected.value) {
                loadError = "Screen Automation is off. Enable Screen Automation in Mind → Tools and turn on Agynt in Android Accessibility Settings to run this recipe."
                return@launch
            }

            val missing = recipe.missingRequiredParameters()
            if (missing.isNotEmpty()) {
                missingParams = missing
            } else {
                launchRecipeRun(app, recipe, emptyMap())
            }
        }
    }

    private fun launchRecipeRun(
        app: AgyntApp,
        recipe: UiRecipe,
        providedParams: Map<String, String>,
    ) {
        if (isRunning) return
        isRunning = true
        runResult = null
        copiedNotice = false
        activeRunJob = lifecycleScope.launch {
            app.isDirectRecipeRunActive = true
            try {
                val result = withContext(Dispatchers.IO) {
                    app.uiRecipeRunner.runRecipe(
                        recipe = recipe,
                        providedParams = providedParams,
                    )
                }
                runResult = result
                bringSelfToForeground()
            } finally {
                app.isDirectRecipeRunActive = false
                isRunning = false
            }
        }
    }

    private fun bringSelfToForeground() {
        runCatching {
            val intent = Intent(this, RecipeShortcutActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
                )
            }
            startActivity(intent)
        }
    }

    private fun copyResultToClipboard(recipe: UiRecipe, result: UiRecipeRunResult) {
        val text = formatCopyText(recipe, result)
        val cm = getSystemService(ClipboardManager::class.java)
        cm?.setPrimaryClip(ClipData.newPlainText(recipe.name, text))
        copiedNotice = true
    }

    private fun sendResultToChat(recipe: UiRecipe, result: UiRecipeRunResult) {
        val prompt = formatChatPrompt(recipe, result)
        val routeIntent = MainActivity.createRoutedShareIntent(
            context = this,
            shareId = null,
            prompt = prompt,
            projectId = null,
            useCurrentChat = false,
        )
        startActivity(routeIntent)
        finishOverlay()
    }

    private fun finishOverlay() {
        finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    companion object {
        internal fun formatCopyText(recipe: UiRecipe, result: UiRecipeRunResult): String =
            if (result.extractedValues.isNotEmpty()) {
                result.extractedValues.entries.joinToString("\n") { (k, v) -> "$k: $v" }
            } else {
                result.summaryText
            }

        internal fun formatChatPrompt(recipe: UiRecipe, result: UiRecipeRunResult): String = buildString {
            appendLine("UI Recipe \"${recipe.name}\" result:")
            if (result.extractedValues.isNotEmpty()) {
                result.extractedValues.forEach { (k, v) ->
                    appendLine("- $k: $v")
                }
            } else {
                appendLine(result.summaryText)
            }
        }.trimEnd()
    }
}

@Composable
internal fun RecipeParameterPromptSheetContent(
    recipe: UiRecipe,
    missingParameters: List<UiRecipeParameter>,
    onCancel: () -> Unit,
    onRun: (Map<String, String>) -> Unit,
) {
    val colors = AgyntTheme.colors
    val values = remember(recipe.recipeId) {
        mutableStateMapOf<String, String>().apply {
            missingParameters.forEach { put(it.name, it.defaultValue) }
        }
    }
    val allFilled = missingParameters.all { !values[it.name].isNullOrBlank() }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(20.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = recipe.name,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = colors.inkPrimary,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = "Enter required parameters before running this recipe.",
            style = MaterialTheme.typography.bodyMedium,
            color = colors.inkSecondary,
        )

        missingParameters.forEach { param ->
            OutlinedTextField(
                value = values[param.name].orEmpty(),
                onValueChange = { values[param.name] = it },
                singleLine = true,
                label = { Text(param.name) },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = colors.stratumWell,
                    unfocusedContainerColor = colors.stratumWell,
                    focusedBorderColor = colors.signalSky,
                    unfocusedBorderColor = colors.hairline,
                    focusedTextColor = colors.inkPrimary,
                    unfocusedTextColor = colors.inkPrimary,
                ),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(
                onClick = onCancel,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                shape = CircleShape,
            ) {
                Text("Cancel", color = colors.inkPrimary)
            }
            Button(
                onClick = { onRun(values.toMap()) },
                enabled = allFilled,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.signalSky,
                    contentColor = colors.inkInverse,
                ),
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text("Run now", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
internal fun ShortcutActionGuardSheetContent(
    guard: PendingActionGuard,
    onApprove: () -> Unit,
    onDeny: () -> Unit,
) {
    val colors = AgyntTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(20.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Shield,
                contentDescription = null,
                tint = if (guard.isSensitive) colors.signalCrimson else colors.signalSky,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = if (guard.isBatchApproval) "Action Guard · Batch approval" else "Action Guard",
                style = MaterialTheme.typography.labelLarge,
                color = if (guard.isSensitive) colors.signalCrimson else colors.signalSky,
            )
        }
        Text(
            text = guard.headline,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = colors.inkPrimary,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            text = guard.summary,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.inkSecondary,
        )

        if (guard.batchSteps.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.stratumWell)
                    .border(1.dp, colors.hairline, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                guard.batchSteps.forEach { step ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "${step.stepNumber}.",
                            style = AgyntTextStyles.monoCode,
                            color = if (step.isSensitive) colors.signalCrimson else colors.inkSecondary,
                        )
                        Text(
                            text = step.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.inkPrimary,
                            modifier = Modifier.weight(1f),
                        )
                        if (step.isSensitive) {
                            Text(
                                text = "Auto-pause",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.signalCrimson,
                            )
                        }
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedButton(
                onClick = onDeny,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                shape = CircleShape,
            ) {
                Text("Deny", color = colors.inkPrimary)
            }
            Button(
                onClick = onApprove,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.signalSky,
                    contentColor = colors.inkInverse,
                ),
            ) {
                Text(
                    text = if (guard.isBatchApproval) "Approve batch" else "Allow once",
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
internal fun RecipeRunResultSheetContent(
    recipe: UiRecipe,
    result: UiRecipeRunResult,
    copied: Boolean,
    onCopy: () -> Unit,
    onSendToChat: () -> Unit,
    onDone: () -> Unit,
) {
    val colors = AgyntTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(20.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = if (result.success) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = if (result.success) colors.signalEmerald else colors.signalCrimson,
                modifier = Modifier.size(24.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = recipe.name,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = if (result.success) "Recipe completed" else "Recipe stopped",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (result.success) colors.signalEmerald else colors.signalCrimson,
                )
            }
        }

        if (result.extractedValues.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.stratumWell)
                    .border(1.dp, colors.signalEmerald.copy(alpha = 0.35f), RoundedCornerShape(12.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "EXTRACTED VALUES",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.inkSecondary,
                )
                result.extractedValues.forEach { (key, value) ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = key,
                            style = AgyntTextStyles.monoCode,
                            color = colors.signalEmerald,
                        )
                        Text(
                            text = value.ifBlank { "(empty)" },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.inkPrimary,
                        )
                    }
                }
            }
        } else {
            Text(
                text = result.summaryText,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.inkSecondary,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.stratumWell)
                    .border(1.dp, colors.hairline, RoundedCornerShape(12.dp))
                    .padding(14.dp),
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedButton(
                onClick = onCopy,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                shape = CircleShape,
            ) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(if (copied) "Copied" else "Copy", color = colors.inkPrimary)
            }
            Button(
                onClick = onSendToChat,
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.signalSky,
                    contentColor = colors.inkInverse,
                ),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Send,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text("Send to Chat", fontWeight = FontWeight.SemiBold)
            }
        }

        TextButton(
            onClick = onDone,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
        ) {
            Text("Done", color = colors.inkSecondary)
        }
    }
}

@Composable
private fun RecipeShortcutProgressSheetContent(
    title: String,
    subtitle: String,
    onCancel: () -> Unit,
) {
    val colors = AgyntTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CircularProgressIndicator(
                color = colors.signalSky,
                strokeWidth = 2.5.dp,
                modifier = Modifier.size(22.dp),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPrimary,
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkSecondary,
                    )
                }
            }
        }
        OutlinedButton(
            onClick = onCancel,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            shape = CircleShape,
        ) {
            Text("Cancel", color = colors.inkPrimary)
        }
    }
}

@Composable
private fun RecipeShortcutErrorSheetContent(
    message: String,
    showAccessibilitySettings: Boolean,
    onOpenSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.ErrorOutline,
                contentDescription = null,
                tint = colors.signalCrimson,
                modifier = Modifier.size(22.dp),
            )
            Text(
                text = "Cannot run UI recipe",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = colors.inkPrimary,
            )
        }
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.inkSecondary,
        )
        if (showAccessibilitySettings) {
            Button(
                onClick = onOpenSettings,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.signalSky,
                    contentColor = colors.inkInverse,
                ),
            ) {
                Text("Open Accessibility Settings", fontWeight = FontWeight.SemiBold)
            }
        }
        OutlinedButton(
            onClick = onDismiss,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            shape = CircleShape,
        ) {
            Text("Dismiss", color = colors.inkPrimary)
        }
    }
}
