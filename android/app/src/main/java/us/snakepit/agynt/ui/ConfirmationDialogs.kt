package us.snakepit.agynt.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import us.snakepit.agynt.theme.AgyntTheme

/**
 * Shared discard-draft confirmation dialog used when dismissing a dirty editor sheet or dialog.
 */
@Composable
fun DiscardChangesDialog(
    onKeepEditing: () -> Unit,
    onDiscard: () -> Unit,
) {
    val colors = AgyntTheme.colors
    AlertDialog(
        onDismissRequest = onKeepEditing,
        containerColor = colors.stratumRaised,
        title = { Text("Discard unsaved changes?", color = colors.inkPrimary) },
        text = {
            Text(
                text = "Your edits haven't been saved yet. Discard them or keep editing?",
                color = colors.inkSecondary,
            )
        },
        confirmButton = {
            TextButton(
                onClick = onDiscard,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Discard", color = colors.signalCrimson)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onKeepEditing,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Keep editing", color = colors.signalSky)
            }
        },
    )
}

/**
 * Shared sign-out confirmation dialog wired to both Mind and Chat Diagnostics.
 */
@Composable
fun SignOutConfirmDialog(
    onDismiss: () -> Unit,
    onConfirmSignOut: () -> Unit,
) {
    val colors = AgyntTheme.colors
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = colors.stratumRaised,
        title = { Text("Sign out?", color = colors.inkPrimary) },
        text = {
            Text(
                text = "Active local and remote sessions will close, and you'll need to sign in again to continue using Agynt.",
                color = colors.inkSecondary,
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirmSignOut,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Sign out", color = colors.signalCrimson)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text("Cancel", color = colors.inkSecondary)
            }
        },
    )
}
