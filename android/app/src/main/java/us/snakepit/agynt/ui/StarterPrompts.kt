package us.snakepit.agynt.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTheme

internal val STARTER_PROMPTS = listOf(
    "Summarize what's in my memory files",
    "Help me plan a focused afternoon",
    "Draft a quick note about today's priorities",
)

@Composable
internal fun StarterPromptChips(
    onSelectPrompt: (String) -> Unit,
    modifier: Modifier = Modifier,
    prompts: List<String> = STARTER_PROMPTS,
) {
    val colors = AgyntTheme.colors
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        prompts.forEach { prompt ->
            Surface(
                onClick = { onSelectPrompt(prompt) },
                shape = AgyntShapes.cardRow,
                color = colors.stratumBase,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .border(1.dp, colors.hairline, AgyntShapes.cardRow),
            ) {
                Box(
                    contentAlignment = Alignment.CenterStart,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    Text(
                        text = prompt,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkPrimary,
                    )
                }
            }
        }
    }
}
