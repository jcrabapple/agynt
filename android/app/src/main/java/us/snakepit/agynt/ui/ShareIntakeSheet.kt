package us.snakepit.agynt.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import us.snakepit.agynt.service.PendingSharePayload
import us.snakepit.agynt.service.ShareAttachmentIngestor
import us.snakepit.agynt.service.SharePromptFormatter
import us.snakepit.agynt.service.ShareQuickPrompt
import us.snakepit.agynt.service.SharedAttachment
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTheme
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShareIntakeSheet(
    payload: PendingSharePayload,
    workspaceDir: File,
    hasActiveLocalChat: Boolean,
    onAskAgynt: (PendingSharePayload, String, Boolean) -> Unit,
    onSaveToNotes: (PendingSharePayload) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val quickPrompts = remember(payload) { SharePromptFormatter.quickPromptsFor(payload) }
    var selectedChipLabel by remember(payload) { mutableStateOf<String?>(quickPrompts.firstOrNull()?.label) }
    var instruction by remember(payload) { mutableStateOf(SharePromptFormatter.defaultInstructionFor(payload)) }
    var useCurrentChat by remember(payload, hasActiveLocalChat) { mutableStateOf(false) }

    val formattedText = remember(payload) { payload.formattedText() }
    val hasSaveableContent = formattedText.isNotBlank() || payload.attachments.isNotEmpty()
    val hasAskableContent = hasSaveableContent

    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.stratumBase,
        shape = AgyntShapes.sheetTop,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = "Shared to Agynt",
                style = MaterialTheme.typography.titleLarge,
                color = colors.inkPrimary,
            )

            if (payload.ingestionWarnings.isNotEmpty()) {
                ShareWarningBanner(warnings = payload.ingestionWarnings)
            }

            // Attachment preview strip + clipped caption container
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.compactRow)
                    .background(colors.stratumWell)
                    .border(1.dp, colors.hairline, AgyntShapes.compactRow)
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (payload.attachments.isNotEmpty()) {
                    if (payload.attachments.size == 1) {
                        ShareAttachmentCard(
                            attachment = payload.attachments.first(),
                            workspaceDir = workspaceDir,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            payload.attachments.forEach { attachment ->
                                ShareAttachmentCard(
                                    attachment = attachment,
                                    workspaceDir = workspaceDir,
                                    modifier = Modifier.widthIn(min = 164.dp, max = 220.dp),
                                )
                            }
                        }
                    }
                }

                if (formattedText.isNotBlank()) {
                    Text(
                        text = formattedText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkSecondary,
                        maxLines = if (payload.attachments.isNotEmpty()) 3 else 5,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else if (payload.attachments.isEmpty()) {
                    Text(
                        text = "No readable text or files were imported from this share.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkMuted,
                    )
                }
            }

            // Content-aware quick-prompt chips
            QuickPromptChipRow(
                prompts = quickPrompts,
                selectedLabel = selectedChipLabel,
                onSelect = { chip ->
                    selectedChipLabel = chip.label
                    instruction = chip.prompt
                },
            )

            // Multi-line instruction input (2 to 4 lines)
            OutlinedTextField(
                value = instruction,
                onValueChange = { updated ->
                    instruction = updated
                    selectedChipLabel = quickPrompts.firstOrNull { it.prompt == updated }?.label
                },
                label = { Text("Instruction") },
                singleLine = false,
                minLines = 2,
                maxLines = 4,
                shape = AgyntShapes.compactRow,
                modifier = Modifier.fillMaxWidth(),
            )

            // Segmented destination toggle when a local chat is open
            if (hasActiveLocalChat) {
                ChatDestinationToggle(
                    useCurrentChat = useCurrentChat,
                    onSelectCurrentChat = { useCurrentChat = it },
                )
            }

            // Matching pill-shaped action buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = { onSaveToNotes(payload) },
                    enabled = hasSaveableContent,
                    shape = AgyntShapes.pill,
                    border = BorderStroke(1.dp, colors.hairlineStrong),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = colors.inkPrimary,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.BookmarkAdd,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Save to Notes", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Button(
                    onClick = { onAskAgynt(payload, instruction, useCurrentChat && hasActiveLocalChat) },
                    enabled = hasAskableContent,
                    shape = AgyntShapes.pill,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.signalSky,
                        contentColor = colors.inkInverse,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Ask Agynt", maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }

            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun ShareWarningBanner(warnings: List<String>) {
    val colors = AgyntTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.compactRow)
            .background(colors.signalAmberDim)
            .border(1.dp, colors.signalAmber.copy(alpha = 0.5f), AgyntShapes.compactRow)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(
            imageVector = Icons.Rounded.WarningAmber,
            contentDescription = null,
            tint = colors.signalAmber,
            modifier = Modifier
                .padding(top = 1.dp)
                .size(18.dp),
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = if (warnings.size == 1) "1 item could not be imported" else "${warnings.size} items could not be imported",
                style = MaterialTheme.typography.labelLarge,
                color = colors.signalAmber,
            )
            warnings.forEach { warning ->
                Text(
                    text = warning,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkPrimary,
                )
            }
        }
    }
}

@Composable
private fun ShareAttachmentCard(
    attachment: SharedAttachment,
    workspaceDir: File,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    val typeLabel = remember(attachment) {
        ShareAttachmentIngestor.shortTypeLabel(attachment.mimeType, attachment.fileName)
    }
    val sizeLabel = remember(attachment.sizeBytes) {
        ShareAttachmentIngestor.formatFileSize(attachment.sizeBytes)
    }

    Row(
        modifier = modifier
            .clip(AgyntShapes.compactRow)
            .background(colors.stratumBase)
            .border(1.dp, colors.hairlineStrong.copy(alpha = 0.6f), AgyntShapes.compactRow)
            .padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (attachment.isImage) {
            AttachmentImageThumbnail(
                file = File(workspaceDir, attachment.relativePath),
                contentDescription = attachment.displayName,
            )
        } else {
            val isPdf = attachment.isPdf
            val badgeBg = if (isPdf) colors.signalCrimsonDim else colors.signalSkyDim
            val badgeTint = if (isPdf) colors.signalCrimson else colors.signalSky
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(AgyntShapes.iconBox)
                    .background(badgeBg)
                    .border(1.dp, badgeTint.copy(alpha = 0.35f), AgyntShapes.iconBox),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (isPdf) Icons.Rounded.PictureAsPdf else Icons.Rounded.Description,
                    contentDescription = null,
                    tint = badgeTint,
                    modifier = Modifier.size(24.dp),
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = attachment.displayName,
                style = MaterialTheme.typography.labelLarge,
                color = colors.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "$typeLabel · $sizeLabel",
                style = MaterialTheme.typography.labelSmall,
                color = colors.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun AttachmentImageThumbnail(
    file: File,
    contentDescription: String,
) {
    val colors = AgyntTheme.colors
    val targetPx = with(LocalDensity.current) { 48.dp.roundToPx() }
    val thumbnail by produceState<ImageBitmap?>(initialValue = null, key1 = file.absolutePath, key2 = targetPx) {
        value = withContext(Dispatchers.IO) {
            decodeDownsampledBitmap(file, targetPx, targetPx)?.asImageBitmap()
        }
    }

    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(AgyntShapes.iconBox)
            .background(colors.stratumRaised)
            .border(1.dp, colors.hairline, AgyntShapes.iconBox),
        contentAlignment = Alignment.Center,
    ) {
        val img = thumbnail
        if (img != null) {
            Image(
                bitmap = img,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.Image,
                contentDescription = null,
                tint = colors.inkMuted,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Composable
private fun QuickPromptChipRow(
    prompts: List<ShareQuickPrompt>,
    selectedLabel: String?,
    onSelect: (ShareQuickPrompt) -> Unit,
) {
    val colors = AgyntTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        prompts.forEach { chip ->
            val selected = chip.label == selectedLabel
            Box(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clickable(role = Role.Button) { onSelect(chip) },
                contentAlignment = Alignment.Center,
            ) {
                Surface(
                    shape = AgyntShapes.pill,
                    color = if (selected) colors.signalSkyDim else colors.stratumWell,
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (selected) colors.signalSky.copy(alpha = 0.6f) else colors.hairline,
                    ),
                    modifier = Modifier.heightIn(min = 36.dp),
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = chip.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (selected) colors.signalSky else colors.inkSecondary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatDestinationToggle(
    useCurrentChat: Boolean,
    onSelectCurrentChat: (Boolean) -> Unit,
) {
    val colors = AgyntTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.pill)
            .background(colors.stratumWell)
            .border(1.dp, colors.hairline, AgyntShapes.pill)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        DestinationSegment(
            label = "Current chat",
            selected = useCurrentChat,
            onClick = { onSelectCurrentChat(true) },
            modifier = Modifier.weight(1f),
        )
        DestinationSegment(
            label = "New chat",
            selected = !useCurrentChat,
            onClick = { onSelectCurrentChat(false) },
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun DestinationSegment(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    val bg = if (selected) colors.stratumRaised else colors.stratumWell
    val borderColor = if (selected) colors.hairlineStrong else colors.stratumWell
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(AgyntShapes.pill)
            .background(bg)
            .border(1.dp, borderColor, AgyntShapes.pill)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) colors.inkPrimary else colors.inkSecondary,
            maxLines = 1,
        )
    }
}

internal fun decodeDownsampledBitmap(file: File, reqWidthPx: Int, reqHeightPx: Int): Bitmap? {
    if (!file.isFile) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

    var sampleSize = 1
    val safeReqW = reqWidthPx.coerceAtLeast(1)
    val safeReqH = reqHeightPx.coerceAtLeast(1)
    if (bounds.outHeight > safeReqH || bounds.outWidth > safeReqW) {
        val halfH = bounds.outHeight / 2
        val halfW = bounds.outWidth / 2
        while ((halfH / sampleSize) >= safeReqH && (halfW / sampleSize) >= safeReqW) {
            sampleSize *= 2
        }
    }

    val decodeOpts = BitmapFactory.Options().apply {
        inSampleSize = sampleSize
        inPreferredConfig = Bitmap.Config.RGB_565
    }
    return runCatching { BitmapFactory.decodeFile(file.absolutePath, decodeOpts) }.getOrNull()
}
