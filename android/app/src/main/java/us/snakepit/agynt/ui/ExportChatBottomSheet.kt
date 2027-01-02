package us.snakepit.agynt.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DataObject
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import us.snakepit.agynt.data.ExportFormat
import us.snakepit.agynt.data.ExportOptions
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTheme

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportChatBottomSheet(
    conversationTitle: String,
    onDismiss: () -> Unit,
    onSaveToDevice: (ExportOptions) -> Unit,
    onShareFile: (ExportOptions) -> Unit,
) {
    val colors = AgyntTheme.colors
    var selectedFormat by remember { mutableStateOf(ExportFormat.MARKDOWN) }
    var includeReasoningAndTools by remember { mutableStateOf(true) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.stratumBase,
        shape = AgyntShapes.sheetTop,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Export chat",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.inkPrimary,
                )
                Text(
                    text = conversationTitle.ifBlank { "Untitled Chat" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ExportFormatOptionRow(
                    icon = Icons.Rounded.Description,
                    title = ExportFormat.MARKDOWN.label,
                    subtitle = ExportFormat.MARKDOWN.description,
                    selected = selectedFormat == ExportFormat.MARKDOWN,
                    onClick = { selectedFormat = ExportFormat.MARKDOWN },
                )
                ExportFormatOptionRow(
                    icon = Icons.Rounded.DataObject,
                    title = ExportFormat.JSON.label,
                    subtitle = ExportFormat.JSON.description,
                    selected = selectedFormat == ExportFormat.JSON,
                    onClick = { selectedFormat = ExportFormat.JSON },
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(
                        value = includeReasoningAndTools,
                        role = Role.Switch,
                        onValueChange = { includeReasoningAndTools = it },
                    )
                    .padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Include reasoning & tool calls",
                    style = MaterialTheme.typography.bodyLarge,
                    color = colors.inkPrimary,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = includeReasoningAndTools,
                    onCheckedChange = null,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = colors.inkInverse,
                        checkedTrackColor = colors.signalSky,
                        uncheckedThumbColor = colors.inkSecondary,
                        uncheckedTrackColor = colors.stratumRaised,
                        uncheckedBorderColor = colors.hairlineStrong,
                    ),
                )
            }

            Spacer(Modifier.height(2.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        onSaveToDevice(
                            ExportOptions(
                                format = selectedFormat,
                                includeReasoningAndTools = includeReasoningAndTools,
                            ),
                        )
                    },
                    shape = AgyntShapes.pill,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = colors.stratumRaised,
                        contentColor = colors.inkPrimary,
                    ),
                ) {
                    Text(
                        text = "Save to device",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }

                Button(
                    onClick = {
                        onShareFile(
                            ExportOptions(
                                format = selectedFormat,
                                includeReasoningAndTools = includeReasoningAndTools,
                            ),
                        )
                    },
                    shape = AgyntShapes.pill,
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.signalSky,
                        contentColor = colors.inkInverse,
                    ),
                ) {
                    Text(
                        text = "Share file",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@Composable
private fun ExportFormatOptionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val containerColor = if (selected) colors.signalSkyDim else colors.stratumWell
    val borderColor = if (selected) colors.signalSky else colors.controlOutline

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clip(AgyntShapes.compactRow)
            .background(containerColor)
            .border(1.dp, borderColor, AgyntShapes.compactRow)
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) colors.signalSky else colors.inkSecondary,
            modifier = Modifier.size(22.dp),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = colors.inkPrimary,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = "Selected",
                tint = colors.signalSky,
                modifier = Modifier.size(22.dp),
            )
        } else {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .border(2.dp, colors.hairlineStrong, CircleShape),
            )
        }
    }
}
