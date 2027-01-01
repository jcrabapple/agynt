package us.snakepit.agynt.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.AddToHomeScreen
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import us.snakepit.agynt.data.PermissionRuleRecord
import us.snakepit.agynt.microapp.MicroAppRecord
import us.snakepit.agynt.microapp.MicroAppStore
import us.snakepit.agynt.microapp.MicroAppToolAllowlist
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme

/**
 * MindScreen -> Tools shelf displaying pinned offline micro-apps with actions to
 * open, add a home-screen shortcut, rename, inspect/revoke per-app permissions, or delete.
 */
@Composable
internal fun PinnedMicroAppsShelf(
    pinnedApps: List<MicroAppRecord>,
    permissionRules: List<PermissionRuleRecord>,
    onOpenApp: (String) -> Unit,
    onRenameApp: (appId: String, newTitle: String) -> Unit,
    onDeleteApp: (String) -> Unit,
    onPinToHomeScreen: (MicroAppRecord) -> Unit,
    onRevokePermissionRule: (String) -> Unit,
) {
    val colors = AgyntTheme.colors
    var renamingApp by remember { mutableStateOf<MicroAppRecord?>(null) }
    var renameDraft by remember { mutableStateOf("") }
    var inspectingPermsApp by remember { mutableStateOf<MicroAppRecord?>(null) }
    var deletingApp by remember { mutableStateOf<MicroAppRecord?>(null) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.cardExpressive)
            .background(colors.stratumBase)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Pinned Tools",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.inkPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = if (pinnedApps.isEmpty()) {
                        "Pin HTML or SVG micro-apps from chat to launch them offline"
                    } else {
                        "${pinnedApps.size} offline micro-app${if (pinnedApps.size == 1) "" else "s"} ready"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = if (pinnedApps.isEmpty()) colors.inkMuted else colors.signalSky,
                )
            }
            Icon(
                imageVector = Icons.Rounded.PushPin,
                contentDescription = null,
                tint = colors.signalSky,
                modifier = Modifier.size(18.dp),
            )
        }

        if (pinnedApps.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(AgyntShapes.compactRow)
                    .background(colors.stratumWell)
                    .border(1.dp, colors.hairline, AgyntShapes.compactRow)
                    .padding(12.dp),
            ) {
                Text(
                    text = "Tap Pin on any HTML/SVG card in chat to save it here with isolated local storage and one-tap home-screen launch.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.inkSecondary,
                )
            }
        } else {
            pinnedApps.forEach { app ->
                val appScope = MicroAppStore.permissionScopeFor(app.id)
                val appRules = permissionRules.filter { it.scope == appScope }
                var menuExpanded by remember(app.id) { mutableStateOf(false) }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.compactRow)
                        .background(colors.stratumRaised)
                        .border(1.dp, colors.hairline, AgyntShapes.compactRow)
                        .clickable(role = Role.Button) { onOpenApp(app.id) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(AgyntShapes.pill)
                            .background(colors.signalSkyDim),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = "Open ${app.title}",
                            tint = colors.signalSky,
                            modifier = Modifier.size(20.dp),
                        )
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = app.title,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            color = colors.inkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val metaLine = buildString {
                            append(app.language.uppercase())
                            append(" · ")
                            append(formatMicroAppBytes(app.storageBytes))
                            if (appRules.isNotEmpty()) {
                                append(" · ${appRules.size} tool${if (appRules.size == 1) "" else "s"} allowed")
                            }
                        }
                        Text(
                            text = metaLine,
                            style = AgyntTextStyles.monoMicro,
                            color = colors.inkMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Box {
                        IconButton(
                            onClick = { menuExpanded = true },
                            modifier = Modifier.size(36.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.MoreVert,
                                contentDescription = "More options for ${app.title}",
                                tint = colors.inkSecondary,
                            )
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("Open") },
                                leadingIcon = {
                                    Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                                },
                                onClick = {
                                    menuExpanded = false
                                    onOpenApp(app.id)
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Add to home screen") },
                                leadingIcon = {
                                    Icon(Icons.AutoMirrored.Rounded.AddToHomeScreen, contentDescription = null)
                                },
                                onClick = {
                                    menuExpanded = false
                                    onPinToHomeScreen(app)
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Rename") },
                                leadingIcon = {
                                    Icon(Icons.Rounded.Edit, contentDescription = null)
                                },
                                onClick = {
                                    menuExpanded = false
                                    renameDraft = app.title
                                    renamingApp = app
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Permissions (${appRules.size})") },
                                leadingIcon = {
                                    Icon(Icons.Rounded.Shield, contentDescription = null)
                                },
                                onClick = {
                                    menuExpanded = false
                                    inspectingPermsApp = app
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Delete", color = colors.signalCrimson) },
                                leadingIcon = {
                                    Icon(
                                        Icons.Rounded.Delete,
                                        contentDescription = null,
                                        tint = colors.signalCrimson,
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    deletingApp = app
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    // Rename Dialog
    renamingApp?.let { app ->
        AlertDialog(
            onDismissRequest = { renamingApp = null },
            title = { Text("Rename micro-app") },
            text = {
                OutlinedTextField(
                    value = renameDraft,
                    onValueChange = { renameDraft = it },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val trimmed = renameDraft.trim()
                        if (trimmed.isNotEmpty()) {
                            onRenameApp(app.id, trimmed)
                        }
                        renamingApp = null
                    },
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { renamingApp = null }) {
                    Text("Cancel")
                }
            },
        )
    }

    // Permissions Inspector Dialog
    inspectingPermsApp?.let { app ->
        val appScope = MicroAppStore.permissionScopeFor(app.id)
        val appRules = permissionRules.filter { it.scope == appScope }
        AlertDialog(
            onDismissRequest = { inspectingPermsApp = null },
            title = { Text("${app.title} permissions") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Runs strictly offline with isolated local storage (${formatMicroAppBytes(app.storageBytes)} / 1 MB). Network access, file access, accessibility, and SSH tools are always blocked.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkSecondary,
                    )
                    if (appRules.isEmpty()) {
                        Text(
                            text = "No saved phone tool approvals. Any allowed tool request will prompt via Action Guard.",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.inkMuted,
                        )
                    } else {
                        appRules.forEach { rule ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(AgyntShapes.compactRow)
                                    .background(colors.stratumWell)
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = MicroAppToolAllowlist.categoryLabel(rule.toolName),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = colors.inkPrimary,
                                    )
                                    Text(
                                        text = rule.toolName,
                                        style = AgyntTextStyles.monoMicro,
                                        color = colors.inkMuted,
                                    )
                                }
                                TextButton(onClick = { onRevokePermissionRule(rule.ruleId) }) {
                                    Text("Revoke", color = colors.signalCrimson)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { inspectingPermsApp = null }) {
                    Text("Done")
                }
            },
        )
    }

    // Delete Confirmation Dialog
    deletingApp?.let { app ->
        AlertDialog(
            onDismissRequest = { deletingApp = null },
            title = { Text("Delete ${app.title}?") },
            text = {
                Text("This removes the pinned micro-app, its isolated local storage, and its saved tool permissions.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onDeleteApp(app.id)
                        deletingApp = null
                    },
                ) {
                    Text("Delete", color = colors.signalCrimson)
                }
            },
            dismissButton = {
                TextButton(onClick = { deletingApp = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}
