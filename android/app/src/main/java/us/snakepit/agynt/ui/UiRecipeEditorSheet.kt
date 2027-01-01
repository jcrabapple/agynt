package us.snakepit.agynt.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import us.snakepit.agynt.accessibility.UiRecipe
import us.snakepit.agynt.accessibility.UiRecipeActionType
import us.snakepit.agynt.accessibility.UiRecipeSanitizer
import us.snakepit.agynt.accessibility.UiRecipeStep
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme

/**
 * MindScreen → Tools card for starting/stopping teach-by-demonstration recording
 * and managing saved UI recipes.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UiRecipesCard(
    recipes: List<UiRecipe>,
    accessibilityReady: Boolean,
    isRecording: Boolean,
    recordedStepCount: Int,
    onStartRecording: () -> Unit,
    onStopRecording: () -> Unit,
    onEditRecipe: (UiRecipe) -> Unit,
    onDeleteRecipe: (String) -> Unit,
) {
    val colors = AgyntTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.cardExpressive)
            .background(colors.stratumBase)
            .border(1.dp, colors.hairline, AgyntShapes.cardExpressive)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    text = "UI Recipes",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = "Record repeatable multi-step app workflows with one upfront batch approval.",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.inkMuted,
                )
            }
            if (isRecording) {
                Button(
                    onClick = onStopRecording,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.signalCrimson,
                        contentColor = colors.inkInverse,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Stop,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Stop ($recordedStepCount)")
                }
            } else {
                Button(
                    onClick = onStartRecording,
                    enabled = accessibilityReady,
                    modifier = Modifier.heightIn(min = 48.dp),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.signalSky,
                        contentColor = colors.inkInverse,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.FiberManualRecord,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Start recording")
                }
            }
        }

        if (!accessibilityReady && !isRecording) {
            Text(
                text = "Enable Screen Automation above and turn on Agynt in Android Accessibility Settings to record UI recipes.",
                style = MaterialTheme.typography.labelSmall,
                color = colors.signalAmber,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.compactRow)
                    .background(colors.signalAmberDim)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }

        if (recipes.isEmpty()) {
            Text(
                text = "No saved UI recipes yet. Tap Start recording, perform a routine in any app, then tap Stop on the floating recorder pill.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.inkSecondary,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.compactRow)
                    .background(colors.stratumWell)
                    .padding(12.dp),
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                recipes.forEach { recipe ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AgyntShapes.compactRow)
                            .background(colors.stratumWell)
                            .border(1.dp, colors.hairline, AgyntShapes.compactRow)
                            .clickable(role = Role.Button) { onEditRecipe(recipe) }
                            .padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = recipe.name,
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.inkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(colors.signalEmerald),
                                )
                                Text(
                                    text = buildString {
                                        if (recipe.targetAppLabel.isNotBlank()) {
                                            append(recipe.targetAppLabel)
                                            append(" · ")
                                        }
                                        append("${recipe.steps.size} ${if (recipe.steps.size == 1) "step" else "steps"}")
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.inkSecondary,
                                )
                            }
                            if (recipe.parameters.isNotEmpty()) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    recipe.parameters.forEach { param ->
                                        Text(
                                            text = "{{${param.name}}}",
                                            style = AgyntTextStyles.monoCode,
                                            color = colors.signalSky,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(colors.signalSkyDim)
                                                .padding(horizontal = 6.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { onEditRecipe(recipe) },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Edit,
                                    contentDescription = "Edit ${recipe.name}",
                                    tint = colors.inkSecondary,
                                )
                            }
                            IconButton(
                                onClick = { onDeleteRecipe(recipe.recipeId) },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = "Delete ${recipe.name}",
                                    tint = colors.signalCrimson,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Full-screen dialog wrapper for [UiRecipeEditorScreen].
 */
@Composable
fun UiRecipeEditorDialog(
    recipe: UiRecipe,
    onDismiss: () -> Unit,
    onRecordAgain: () -> Unit,
    onSave: (UiRecipe) -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnClickOutside = false,
        ),
    ) {
        UiRecipeEditorScreen(
            recipe = recipe,
            onBack = onDismiss,
            onRecordAgain = onRecordAgain,
            onDiscard = onDismiss,
            onSave = onSave,
        )
    }
}

/**
 * Obsidian-styled UI Recipe Editor faithfully adapted from the approved Stitch design:
 * - Top bar with Back, "Edit UI Recipe", and "Record again"
 * - Header card with editable recipe name, emerald app dot, step count & semantic locators subtitle
 * - Recessed dark well ("RECORDED STEPS" / "Drag to reorder") with numbered step cards,
 *   drag-to-reorder handles, interactive {{parameter}} chip & Parameter/Static text toggle,
 *   crimson auto-pause accent border + pill for sensitive steps, and remove (X) buttons
 * - Pinned bottom Discard / Save recipe pill buttons
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UiRecipeEditorScreen(
    recipe: UiRecipe,
    onBack: () -> Unit,
    onRecordAgain: () -> Unit,
    onDiscard: () -> Unit,
    onSave: (UiRecipe) -> Unit,
) {
    val colors = AgyntTheme.colors
    var recipeName by remember(recipe.recipeId) { mutableStateOf(recipe.name) }
    var steps by remember(recipe.recipeId) { mutableStateOf(recipe.steps) }
    var editingParamStepIndex by remember(recipe.recipeId) { mutableStateOf<Int?>(null) }

    val appLabel = recipe.targetAppLabel.ifBlank {
        recipe.targetPackage.ifBlank { "Third-party app" }
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = colors.chassisVoid,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // TopAppBar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.stratumBase)
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Go back",
                            tint = colors.inkPrimary,
                        )
                    }
                    Text(
                        text = "Edit UI Recipe",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = colors.inkPrimary,
                        modifier = Modifier.semantics { heading() },
                    )
                }
                TextButton(
                    onClick = onRecordAgain,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = "Record again",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.signalSky,
                    )
                }
            }

            // Scrollable Main Content
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                // Header Card
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(colors.stratumBase)
                        .border(1.dp, colors.hairline, RoundedCornerShape(12.dp))
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Recipe name",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.inkSecondary,
                    )
                    OutlinedTextField(
                        value = recipeName,
                        onValueChange = { recipeName = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        textStyle = MaterialTheme.typography.titleMedium.copy(color = colors.inkPrimary),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedContainerColor = colors.stratumWell,
                            unfocusedContainerColor = colors.stratumWell,
                            focusedBorderColor = colors.signalSky,
                            unfocusedBorderColor = colors.hairline,
                            focusedTextColor = colors.inkPrimary,
                            unfocusedTextColor = colors.inkPrimary,
                        ),
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(colors.signalEmerald),
                        )
                        Text(
                            text = appLabel,
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.inkPrimary,
                        )
                        Text(
                            text = "·",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkSecondary,
                        )
                        Text(
                            text = "${steps.size} recorded ${if (steps.size == 1) "step" else "steps"} · semantic locators",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.inkSecondary,
                        )
                    }
                }

                // Recorded Steps Section
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "RECORDED STEPS",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.inkSecondary,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text = "Drag to reorder",
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.inkSecondary,
                        )
                    }

                    // Recessed Dark Well
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.stratumWell)
                            .border(1.dp, colors.hairline, RoundedCornerShape(12.dp))
                            .padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (steps.isEmpty()) {
                            Text(
                                text = "All steps removed. Tap Record again to capture new steps.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.inkSecondary,
                                modifier = Modifier.padding(12.dp),
                            )
                        } else {
                            steps.forEachIndexed { index, step ->
                                RecipeEditorStepRow(
                                    stepIndex = index,
                                    totalSteps = steps.size,
                                    step = step,
                                    onMoveStep = { from, to ->
                                        if (from in steps.indices && to in steps.indices && from != to) {
                                            val mutable = steps.toMutableList()
                                            val moved = mutable.removeAt(from)
                                            mutable.add(to, moved)
                                            steps = mutable
                                        }
                                    },
                                    onToggleParameter = {
                                        val isSecret = step.redactedSecret || step.locator?.password == true
                                        if (!isSecret && step.action == UiRecipeActionType.TYPE) {
                                            val mutable = steps.toMutableList()
                                            val currentlyParam = !step.parameterName.isNullOrBlank()
                                            mutable[index] = if (currentlyParam) {
                                                step.copy(parameterName = null)
                                            } else {
                                                val suggested = suggestParameterName(step)
                                                step.copy(parameterName = suggested)
                                            }
                                            steps = mutable
                                        }
                                    },
                                    onEditParameterOrText = {
                                        editingParamStepIndex = index
                                    },
                                    onRemove = {
                                        val mutable = steps.toMutableList()
                                        mutable.removeAt(index)
                                        steps = mutable
                                    },
                                )
                            }
                        }
                    }
                }
            }

            // Pinned Bottom Action Bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.stratumBase)
                    .border(1.dp, colors.hairline)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = onDiscard,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                    shape = CircleShape,
                ) {
                    Text(
                        text = "Discard",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.inkPrimary,
                    )
                }
                Button(
                    onClick = {
                        val updated = UiRecipeSanitizer.sanitize(
                            recipe.copy(
                                name = recipeName.trim().ifBlank { recipe.name },
                                steps = steps,
                            ),
                        )
                        onSave(updated)
                    },
                    enabled = steps.isNotEmpty(),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.signalSky,
                        contentColor = colors.inkInverse,
                    ),
                ) {
                    Text(
                        text = "Save recipe",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }

    val editIdx = editingParamStepIndex
    if (editIdx != null && editIdx in steps.indices) {
        val targetStep = steps[editIdx]
        val isParamMode = !targetStep.parameterName.isNullOrBlank()
        var draftValue by remember(editIdx, isParamMode) {
            mutableStateOf(if (isParamMode) targetStep.parameterName.orEmpty() else targetStep.textValue)
        }
        AlertDialog(
            onDismissRequest = { editingParamStepIndex = null },
            containerColor = colors.stratumBase,
            title = {
                Text(
                    text = if (isParamMode) "Parameter name" else "Static text value",
                    color = colors.inkPrimary,
                )
            },
            text = {
                OutlinedTextField(
                    value = draftValue,
                    onValueChange = { draftValue = it },
                    singleLine = true,
                    label = {
                        Text(if (isParamMode) "e.g. roast_name" else "Text to type")
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val mutable = steps.toMutableList()
                        mutable[editIdx] = if (isParamMode) {
                            targetStep.copy(parameterName = UiRecipeSanitizer.sanitizeParameterName(draftValue))
                        } else {
                            UiRecipeSanitizer.sanitizeStep(targetStep.copy(textValue = draftValue))
                        }
                        steps = mutable
                        editingParamStepIndex = null
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Apply", color = colors.signalSky)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { editingParamStepIndex = null },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Cancel", color = colors.inkSecondary)
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RecipeEditorStepRow(
    stepIndex: Int,
    totalSteps: Int,
    step: UiRecipeStep,
    onMoveStep: (from: Int, to: Int) -> Unit,
    onToggleParameter: () -> Unit,
    onEditParameterOrText: () -> Unit,
    onRemove: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val autoPause = remember(step) { step.autoPauseReason() }
    val isSensitive = autoPause != null
    val isParamActive = !step.parameterName.isNullOrBlank()
    val stepNumberLabel = (stepIndex + 1).toString().padStart(2, '0')
    var dragAccumulatedPx by remember(step.stepId) { mutableFloatStateOf(0f) }

    val rowShape = RoundedCornerShape(12.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(rowShape)
            .background(colors.stratumBase)
            .border(1.dp, colors.hairline, rowShape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isSensitive) {
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .fillMaxHeight()
                    .background(colors.signalCrimson),
            )
        }

        // Drag handle (supports long-press drag reorder AND tap to cycle up/down)
        Box(
            modifier = Modifier
                .size(width = 40.dp, height = 48.dp)
                .semantics { contentDescription = "Reorder step ${stepIndex + 1}" }
                .pointerInput(step.stepId, stepIndex, totalSteps) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { dragAccumulatedPx = 0f },
                        onDragEnd = { dragAccumulatedPx = 0f },
                        onDragCancel = { dragAccumulatedPx = 0f },
                        onDrag = { change, dragAmount ->
                            change.consume()
                            dragAccumulatedPx += dragAmount.y
                            val threshold = 64f
                            if (dragAccumulatedPx > threshold && stepIndex < totalSteps - 1) {
                                onMoveStep(stepIndex, stepIndex + 1)
                                dragAccumulatedPx = 0f
                            } else if (dragAccumulatedPx < -threshold && stepIndex > 0) {
                                onMoveStep(stepIndex, stepIndex - 1)
                                dragAccumulatedPx = 0f
                            }
                        },
                    )
                }
                .clickable(enabled = totalSteps > 1, role = Role.Button) {
                    val target = if (stepIndex > 0) stepIndex - 1 else 1
                    onMoveStep(stepIndex, target)
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.DragIndicator,
                contentDescription = null,
                tint = colors.inkMuted,
                modifier = Modifier.size(20.dp),
            )
        }

        // Monospace Step Number
        Text(
            text = stepNumberLabel,
            style = AgyntTextStyles.monoCode,
            fontWeight = FontWeight.SemiBold,
            color = when {
                isSensitive -> colors.signalCrimson
                isParamActive -> colors.signalSky
                else -> colors.inkSecondary
            },
            modifier = Modifier.padding(end = 10.dp),
        )

        // Step Details Column
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = step.action.displayTitle(),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.inkPrimary,
                )
                Text(
                    text = "— ${step.label}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                )
            }

            if (step.action == UiRecipeActionType.TYPE) {
                val chipText = when {
                    isParamActive -> "{{${step.parameterName}}}"
                    step.textValue.isNotBlank() -> "\"${step.textValue.take(40)}\""
                    else -> "(empty)"
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    // Parameter / value chip
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(colors.signalSkyDim)
                            .border(1.dp, colors.signalSky, RoundedCornerShape(8.dp))
                            .clickable(role = Role.Button, onClick = onEditParameterOrText)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = chipText,
                            style = AgyntTextStyles.monoCode.copy(
                                textDecoration = if (isParamActive) TextDecoration.None else TextDecoration.None,
                            ),
                            color = colors.signalSky,
                        )
                    }

                    // Parameter vs Static text toggle pill
                    val isSecret = step.redactedSecret || step.locator?.password == true
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(if (isParamActive) colors.stratumRaised else colors.stratumWell)
                            .border(
                                1.dp,
                                if (isParamActive) colors.signalSky else colors.hairline,
                                CircleShape,
                            )
                            .clickable(enabled = !isSecret, role = Role.Button, onClick = onToggleParameter)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(if (isParamActive) colors.signalSky else colors.inkMuted),
                        )
                        Text(
                            text = if (isParamActive) "Parameter" else "Static text",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isParamActive) colors.signalSky else colors.inkSecondary,
                        )
                    }
                }
            }

            if (isSensitive) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.signalCrimsonDim)
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(colors.signalCrimson),
                    )
                    Text(
                        text = "Auto-pause: $autoPause",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.signalCrimson,
                    )
                }
            } else if (step.matchHint.isNotBlank()) {
                Text(
                    text = step.matchHint,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.inkSecondary,
                )
            }
        }

        // Remove Step X button (48dp touch target)
        IconButton(
            onClick = onRemove,
            modifier = Modifier.size(48.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "Remove step ${stepIndex + 1}",
                tint = colors.inkSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

private fun suggestParameterName(step: UiRecipeStep): String {
    val rawHint = step.locator?.contentDescription?.takeIf { it.isNotBlank() }
        ?: step.locator?.viewIdResourceName?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        ?: step.label.removePrefix("field ").trim('"', ' ')
    return UiRecipeSanitizer.sanitizeParameterName(rawHint)
}
