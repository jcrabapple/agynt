package us.snakepit.agynt.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import us.snakepit.agynt.data.DailyUsageBucket
import us.snakepit.agynt.data.RankedUsageItem
import us.snakepit.agynt.data.UsageAnalyticsSnapshot
import us.snakepit.agynt.data.UsageAnalyticsStore
import us.snakepit.agynt.data.UsagePeriodTotals
import us.snakepit.agynt.data.UsageTimeRange
import us.snakepit.agynt.data.UsageTokenFormatter
import us.snakepit.agynt.theme.AgyntColors
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsageStatisticsSheet(
    snapshot: UsageAnalyticsSnapshot?,
    selectedRange: UsageTimeRange,
    isLoading: Boolean,
    onSelectRange: (UsageTimeRange) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.stratumBase,
        shape = AgyntShapes.sheetTop,
    ) {
        UsageStatisticsSheetContent(
            snapshot = snapshot,
            selectedRange = selectedRange,
            isLoading = isLoading,
            onSelectRange = onSelectRange,
            onDismiss = onDismiss,
        )
    }
}

@Composable
internal fun UsageStatisticsSheetContent(
    snapshot: UsageAnalyticsSnapshot?,
    selectedRange: UsageTimeRange,
    isLoading: Boolean,
    onSelectRange: (UsageTimeRange) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = AgyntTheme.colors
    val heatmapDays = snapshot?.heatmapDays.orEmpty()
    val defaultSelectedDate = remember(heatmapDays) {
        heatmapDays.lastOrNull { it.turnCount > 0 || it.totalTokens > 0L }?.localDate
            ?: heatmapDays.lastOrNull()?.localDate
    }
    var selectedDate by remember { mutableStateOf(defaultSelectedDate) }
    LaunchedEffect(defaultSelectedDate) {
        if (selectedDate == null || heatmapDays.none { it.localDate == selectedDate }) {
            selectedDate = defaultSelectedDate
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding(),
    ) {
        // Sheet Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 8.dp, top = 4.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Usage Statistics",
                style = MaterialTheme.typography.titleLarge,
                color = colors.inkPrimary,
                modifier = Modifier.semantics { heading() },
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Close Usage Statistics",
                    tint = colors.inkSecondary,
                )
            }
        }

        if (isLoading) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
                color = colors.signalSky,
                trackColor = colors.stratumRaised,
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(top = 4.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            // 1. Segmented Range Selector (7D, 30D, 90D, All)
            UsageRangeSegmentedBar(
                selectedRange = selectedRange,
                onSelectRange = onSelectRange,
            )

            if (snapshot == null && isLoading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(AgyntShapes.cardRow)
                        .background(colors.stratumRaised)
                        .border(1.dp, colors.hairline, AgyntShapes.cardRow)
                        .padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "Loading usage history...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkSecondary,
                    )
                }
            } else if (snapshot == null || !snapshot.hasAnyData) {
                UsageEmptyStateCard()
            } else {
                // 2. Summary Card
                UsageSummaryCard(
                    totals = snapshot.totals,
                    range = snapshot.range,
                )

                // 3. Activity Heatmap (12 weeks x 7 days)
                if (heatmapDays.isNotEmpty()) {
                    UsageActivityHeatmapSection(
                        days = heatmapDays,
                        selectedDate = selectedDate,
                        onSelectDate = { selectedDate = it },
                    )
                }

                // 4. Top Models
                UsageRankingSection(
                    title = "Top Models",
                    emptyMessage = "No model usage recorded in this period.",
                    items = snapshot.topModels,
                    barColor = colors.signalSky,
                )

                // 5. Top Personas
                UsageRankingSection(
                    title = "Top Personas",
                    emptyMessage = "No persona usage recorded in this period.",
                    items = snapshot.topPersonas,
                    barColor = colors.signalViolet,
                )
            }
        }
    }
}

@Composable
private fun UsageRangeSegmentedBar(
    selectedRange: UsageTimeRange,
    onSelectRange: (UsageTimeRange) -> Unit,
) {
    val colors = AgyntTheme.colors
    AgyntSelectableTabBar(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.compactRow)
            .background(colors.stratumWell)
            .border(1.dp, colors.hairline, AgyntShapes.compactRow)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        UsageTimeRange.entries.forEach { range ->
            val selected = range == selectedRange
            val shape = RoundedCornerShape(10.dp)
            AgyntSelectableTab(
                selected = selected,
                onClick = { onSelectRange(range) },
                modifier = Modifier
                    .weight(1f)
                    .clip(shape)
                    .background(if (selected) colors.signalSkyDim else Color.Transparent)
                    .border(
                        width = if (selected) 1.dp else 0.dp,
                        color = if (selected) colors.signalSky.copy(alpha = 0.5f) else Color.Transparent,
                        shape = shape,
                    )
                    .semantics {
                        contentDescription = range.accessibilityLabel
                    },
                contentPadding = PaddingValues(horizontal = 6.dp),
                horizontalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = range.label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (selected) colors.signalSky else colors.inkSecondary,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun UsageEmptyStateCard() {
    val colors = AgyntTheme.colors
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.cardRow)
            .background(colors.stratumRaised)
            .border(1.dp, colors.hairline, AgyntShapes.cardRow)
            .padding(horizontal = 24.dp, vertical = 28.dp)
            .semantics(mergeDescendants = true) {},
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(colors.signalSkyDim),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.BarChart,
                contentDescription = null,
                tint = colors.signalSky,
                modifier = Modifier.size(22.dp),
            )
        }
        Text(
            text = "No usage recorded yet",
            style = MaterialTheme.typography.titleMedium,
            color = colors.inkPrimary,
            textAlign = TextAlign.Center,
        )
        Text(
            text = "Completed chats and background routines will appear here with daily activity and model breakdowns.",
            style = MaterialTheme.typography.bodyMedium,
            color = colors.inkSecondary,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun UsageSummaryCard(
    totals: UsagePeriodTotals,
    range: UsageTimeRange,
) {
    val colors = AgyntTheme.colors
    val compactTotal = UsageTokenFormatter.formatCompact(totals.totalTokens)
    val splitLine = UsageTokenFormatter.formatSplitBreakdown(totals)
    val turnsLabel = if (totals.turnCount == 1) "1 turn" else "${totals.turnCount} turns"
    val daysLabel = if (totals.activeDays == 1) "1 active day" else "${totals.activeDays} active days"
    val summaryAnnouncement = buildString {
        append("${range.accessibilityLabel} summary: $compactTotal tokens")
        if (splitLine != null) {
            append(", $splitLine")
        }
        append(", $turnsLabel, $daysLabel")
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AgyntShapes.cardRow)
            .background(colors.stratumRaised)
            .border(1.dp, colors.hairline, AgyntShapes.cardRow)
            .padding(16.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = summaryAnnouncement
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "$compactTotal tokens",
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 22.sp,
                    lineHeight = 28.sp,
                    fontWeight = FontWeight.SemiBold,
                    fontFeatureSettings = "tnum",
                ),
                color = colors.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (splitLine != null) {
                Text(
                    text = splitLine,
                    style = AgyntTextStyles.monoMicro,
                    color = colors.inkSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Box(
            modifier = Modifier
                .width(1.dp)
                .height(40.dp)
                .background(colors.hairline),
        )
        Column(
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = turnsLabel,
                style = AgyntTextStyles.monoCode.copy(
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = colors.inkPrimary,
                maxLines = 1,
            )
            Text(
                text = daysLabel,
                style = MaterialTheme.typography.labelSmall,
                color = colors.inkSecondary,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun UsageActivityHeatmapSection(
    days: List<DailyUsageBucket>,
    selectedDate: String?,
    onSelectDate: (String) -> Unit,
) {
    val colors = AgyntTheme.colors
    val weeks = UsageAnalyticsStore.HEATMAP_WEEKS
    val rows = UsageAnalyticsStore.DAYS_PER_WEEK
    val selectedBucket = days.firstOrNull { it.localDate == selectedDate } ?: days.lastOrNull()

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = "Activity Heatmap",
            style = MaterialTheme.typography.titleMedium,
            color = colors.inkPrimary,
            modifier = Modifier.semantics { heading() },
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(AgyntShapes.cardRow)
                .background(colors.stratumRaised)
                .border(1.dp, colors.hairline, AgyntShapes.cardRow)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                for (week in 0 until weeks) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        for (day in 0 until rows) {
                            val idx = week * rows + day
                            val bucket = days.getOrNull(idx)
                            if (bucket != null) {
                                val isSelected = bucket.localDate == selectedBucket?.localDate
                                val cellShape = RoundedCornerShape(4.dp)
                                val cellColor = heatmapCellColor(bucket.intensityLevel, colors)
                                val dayLabel = UsageTokenFormatter.formatShortDayLabel(bucket.localDate)
                                val turnsWord = if (bucket.turnCount == 1) "turn" else "turns"
                                val tokCompact = UsageTokenFormatter.formatCompact(bucket.totalTokens)
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(1f)
                                        .clip(cellShape)
                                        .background(cellColor)
                                        .then(
                                            if (isSelected) {
                                                Modifier.border(1.5.dp, colors.signalSky, cellShape)
                                            } else {
                                                Modifier
                                            },
                                        )
                                        .clickable(
                                            role = Role.Button,
                                            onClick = { onSelectDate(bucket.localDate) },
                                        )
                                        .semantics {
                                            contentDescription = "$dayLabel, ${bucket.turnCount} $turnsWord, $tokCompact tokens"
                                            if (isSelected) {
                                                stateDescription = "Selected"
                                            }
                                        },
                                )
                            } else {
                                Spacer(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(1f),
                                )
                            }
                        }
                    }
                }
            }

            if (selectedBucket != null) {
                HorizontalDivider(color = colors.hairline)
                val dayLabel = UsageTokenFormatter.formatShortDayLabel(selectedBucket.localDate)
                val turnsLabel = if (selectedBucket.turnCount == 1) "1 turn" else "${selectedBucket.turnCount} turns"
                val tokensLabel = "${UsageTokenFormatter.formatCompact(selectedBucket.totalTokens)} tokens"
                val stripText = "$dayLabel · $turnsLabel · $tokensLabel"
                Text(
                    text = stripText,
                    style = AgyntTextStyles.monoCode,
                    color = colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics {
                        contentDescription = "Selected day: $dayLabel, $turnsLabel, $tokensLabel"
                    },
                )
            }
        }
    }
}

@Composable
private fun UsageRankingSection(
    title: String,
    emptyMessage: String,
    items: List<RankedUsageItem>,
    barColor: Color,
) {
    val colors = AgyntTheme.colors
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = colors.inkPrimary,
            modifier = Modifier.semantics { heading() },
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(AgyntShapes.cardRow)
                .background(colors.stratumRaised)
                .border(1.dp, colors.hairline, AgyntShapes.cardRow)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (items.isEmpty()) {
                Text(
                    text = emptyMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkMuted,
                )
            } else {
                items.forEach { item ->
                    val pct = (item.shareFraction * 100f).roundToInt().coerceIn(0, 100)
                    val compactTokens = UsageTokenFormatter.formatCompact(item.totalTokens)
                    val turnsWord = if (item.turnCount == 1) "turn" else "turns"
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics(mergeDescendants = true) {
                                contentDescription = "${item.displayLabel}, $compactTokens tokens, $pct percent, ${item.turnCount} $turnsWord"
                            },
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = item.displayLabel,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.inkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 12.dp),
                            )
                            Text(
                                text = "$compactTokens ($pct%)",
                                style = AgyntTextStyles.monoCode,
                                color = colors.inkSecondary,
                                maxLines = 1,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(AgyntShapes.pill)
                                .background(colors.stratumElevated),
                        ) {
                            val fillWidth = item.shareFraction.coerceIn(0f, 1f)
                            if (fillWidth > 0f) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(fillWidth.coerceAtLeast(0.02f))
                                        .fillMaxHeight()
                                        .clip(AgyntShapes.pill)
                                        .background(barColor),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun heatmapCellColor(level: Int, colors: AgyntColors): Color = when (level) {
    0 -> colors.stratumElevated
    1 -> colors.signalEmerald.copy(alpha = 0.28f)
    2 -> colors.signalEmerald.copy(alpha = 0.52f)
    3 -> colors.signalEmerald.copy(alpha = 0.78f)
    else -> colors.signalEmerald
}
