package us.snakepit.agynt.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.CalendarToday
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import us.snakepit.agynt.R
import us.snakepit.agynt.data.BuiltinPersonas
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.McpServerRecord
import us.snakepit.agynt.data.PersonaRecord
import us.snakepit.agynt.data.PersonaToolScope
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.data.RoutineRunRecord
import us.snakepit.agynt.memory.SkillEntry
import us.snakepit.agynt.service.NotificationTriggerFilter
import us.snakepit.agynt.service.RoutineSchedule
import us.snakepit.agynt.service.RoutineScheduleSpec
import us.snakepit.agynt.service.RoutineScheduler
import us.snakepit.agynt.service.RoutineTriggerDispatcher
import us.snakepit.agynt.theme.AgyntShapes
import us.snakepit.agynt.theme.AgyntTextStyles
import us.snakepit.agynt.theme.AgyntTheme
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

data class RoutineDraft(
    val routineId: String? = null,
    val title: String,
    val prompt: String,
    val schedule: String = "daily@07:30",
    val targetMode: String = ConversationRecord.MODE_ASSISTANT_LOCAL,
    val projectId: String? = null,
    val personaSlug: String = BuiltinPersonas.SLUG_AGYNT,
    val requireWifi: Boolean = false,
    val requireCharging: Boolean = false,
    val silentUnlessNotable: Boolean = false,
    val protectQuota: Boolean = true,
    val skillSlugs: List<String> = emptyList(),
    val triggerKind: String = RoutineRecord.TRIGGER_KIND_SCHEDULE,
    val triggerFilter: String = "",
    val constraintPolicy: String = RoutineRecord.CONSTRAINT_POLICY_WAIT_UNTIL_MET,
    val expiryMinutes: Int = RoutineRecord.DEFAULT_EXPIRY_MINUTES,
    val cooldownMinutes: Int = RoutineRecord.DEFAULT_COOLDOWN_MINUTES,
    val timezoneId: String? = null,
    val maxRuns: Int? = null,
    val deliveryTarget: String = RoutineRecord.DELIVERY_INBOX_NOTIFY,
    val deliveryConversationId: String? = null,
)

private val triggerKindOptions: List<Pair<String, String>> = listOf(
    RoutineRecord.TRIGGER_KIND_SCHEDULE to "Schedule",
    RoutineRecord.TRIGGER_KIND_PUSH_ALERT to "Push alert",
    RoutineRecord.TRIGGER_KIND_REMINDER_DUE to "Reminder",
    RoutineRecord.TRIGGER_KIND_DEVICE_STATE to "Device state",
    RoutineRecord.TRIGGER_KIND_NOTIFICATION to "Notification",
)

private val deviceStateFilterOptions: List<Pair<String, String>> = listOf(
    RoutineRecord.DEVICE_STATE_WIFI_CONNECTED to "Wi-Fi connected",
    RoutineRecord.DEVICE_STATE_CHARGING_CONNECTED to "Charging",
    RoutineRecord.DEVICE_STATE_WIFI_AND_CHARGING to "Wi-Fi + Charging",
)

private val cooldownMinuteOptions: List<Pair<Int, String>> = listOf(
    5 to "5m",
    15 to "15m",
    60 to "60m",
)

private val constraintExpiryOptions: List<Pair<Int, String>> = listOf(
    120 to "2h",
    360 to "6h",
    720 to "12h",
)

private enum class ScheduleFrequencyTab(val label: String) {
    DAILY("Daily"),
    WEEKDAYS("Weekdays"),
    CUSTOM_DAYS("Custom days"),
    EVERY_N_HOURS("Every N hrs"),
    ONE_SHOT("One-shot"),
    CRON("Cron"),
}

private data class DeliveryTargetOption(
    val key: String,
    val label: String,
)

private val deliveryTargetOptions: List<DeliveryTargetOption> = listOf(
    DeliveryTargetOption(RoutineRecord.DELIVERY_INBOX_NOTIFY, "Inbox & alert"),
    DeliveryTargetOption(RoutineRecord.DELIVERY_INBOX_SILENT, "Inbox only"),
    DeliveryTargetOption(RoutineRecord.DELIVERY_CONVERSATION, "Append to chat"),
    DeliveryTargetOption(RoutineRecord.DELIVERY_HISTORY_ONLY, "History only"),
)

private val weekdayShortLetters: List<Pair<DayOfWeek, String>> = listOf(
    DayOfWeek.MONDAY to "M",
    DayOfWeek.TUESDAY to "T",
    DayOfWeek.WEDNESDAY to "W",
    DayOfWeek.THURSDAY to "T",
    DayOfWeek.FRIDAY to "F",
    DayOfWeek.SATURDAY to "S",
    DayOfWeek.SUNDAY to "S",
)

private val runTimestampFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MMM d · HH:mm", Locale.US)

private val oneShotDateFormatter: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)

internal data class RoutineDraftValidation(
    val titleError: String? = null,
    val promptError: String? = null,
    val scheduleError: String? = null,
    val targetError: String? = null,
    val timezoneError: String? = null,
    val maxRunsError: String? = null,
    val deliveryError: String? = null,
) {
    val isValid: Boolean
        get() = titleError == null &&
            promptError == null &&
            scheduleError == null &&
            targetError == null &&
            timezoneError == null &&
            maxRunsError == null &&
            deliveryError == null
}

internal fun validateRoutineDraft(
    title: String,
    prompt: String,
    builtSchedule: String?,
    targetProjectMissing: Boolean,
    triggerKind: String = RoutineRecord.TRIGGER_KIND_SCHEDULE,
    timezoneId: String? = null,
    maxRuns: Int? = null,
    deliveryTarget: String = RoutineRecord.DELIVERY_INBOX_NOTIFY,
    deliveryConversationId: String? = null,
    deliveryConversationMissing: Boolean = false,
    nowMs: Long = System.currentTimeMillis(),
): RoutineDraftValidation {
    val titleError = if (title.trim().isEmpty()) "Enter a routine title." else null
    val promptError = if (prompt.trim().isEmpty()) "Enter instructions for this routine." else null
    val scheduleError = if (triggerKind == RoutineRecord.TRIGGER_KIND_SCHEDULE) {
        if (builtSchedule == null) {
            "Select at least one day of the week."
        } else {
            val syntaxError = RoutineSchedule.validate(builtSchedule)
            if (syntaxError != null) {
                syntaxError
            } else {
                val parsed = RoutineSchedule.parseOrNull(builtSchedule)
                if (parsed is RoutineScheduleSpec.OneShot && parsed.triggerAtEpochMs <= nowMs) {
                    "One-shot time must be in the future."
                } else {
                    null
                }
            }
        }
    } else {
        null
    }
    val targetError = if (targetProjectMissing) {
        "Select an available SSH/Cloud project or Local Assistant."
    } else {
        null
    }
    val timezoneError = timezoneId?.trim()?.takeIf { it.isNotEmpty() }?.let { tz ->
        if (runCatching { ZoneId.of(tz) }.isFailure) "Invalid timezone \"$tz\"." else null
    }
    val maxRunsError = if (maxRuns != null && maxRuns < 1) {
        "Repeat limit must be at least 1."
    } else {
        null
    }
    val deliveryError = when {
        deliveryTarget != RoutineRecord.DELIVERY_CONVERSATION -> null
        deliveryConversationMissing -> "Selected target conversation no longer exists. Pick another chat."
        deliveryConversationId.isNullOrBlank() -> "Select a target chat for Append to chat delivery."
        else -> null
    }
    return RoutineDraftValidation(
        titleError = titleError,
        promptError = promptError,
        scheduleError = scheduleError,
        targetError = targetError,
        timezoneError = timezoneError,
        maxRunsError = maxRunsError,
        deliveryError = deliveryError,
    )
}

/**
 * Formats the next scheduled run using [RoutineScheduler.computeNextTriggerMsOrNull]
 * so DST spring-forward gaps and fall-back overlaps match actual alarm scheduling.
 */
internal fun formatRoutineNextRunPreview(
    schedule: String,
    nowMs: Long = System.currentTimeMillis(),
    zoneId: ZoneId = ZoneId.systemDefault(),
    includeZoneAbbrev: Boolean = false,
): String? {
    val nextMs = RoutineScheduler.computeNextTriggerMsOrNull(schedule, nowMs, zoneId) ?: return null
    val zdt = ZonedDateTime.ofInstant(Instant.ofEpochMilli(nextMs), zoneId)
    val day = zdt.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.US)
    val base = String.format(Locale.US, "Next run: %s %02d:%02d", day, zdt.hour, zdt.minute)
    if (!includeZoneAbbrev) return base
    val tzAbbrev = DateTimeFormatter.ofPattern("zzz", Locale.US).format(zdt)
    return "$base $tzAbbrev"
}

private fun formatRunTimestamp(iso: String): String {
    return runCatching {
        Instant.parse(iso).atZone(ZoneId.systemDefault()).format(runTimestampFormatter)
    }.getOrElse { iso.take(16).replace('T', ' ') }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RoutineEditorSheet(
    editingRoutine: RoutineRecord?,
    runCount: Int,
    pinnedProjects: List<PinnedProjectRecord>,
    conversations: List<ConversationRecord> = emptyList(),
    onDismiss: () -> Unit,
    onOpenHistory: (RoutineRecord) -> Unit,
    onSave: (RoutineDraft) -> Unit,
    availableSkills: List<SkillEntry> = emptyList(),
    isSaving: Boolean = false,
    externalError: String? = null,
    personas: List<PersonaRecord> = emptyList(),
    externalMcpServers: List<McpServerRecord> = emptyList(),
    notificationAccessAppEnabled: Boolean = false,
    notificationListenerReady: Boolean = false,
    onEditPersona: ((PersonaRecord) -> Unit)? = null,
) {
    val colors = AgyntTheme.colors
    val context = LocalContext.current
    val draftKey = editingRoutine?.routineId ?: "__new__"
    val sshProjects = remember(pinnedProjects) {
        pinnedProjects.filter { it.targetType == PinnedProjectRecord.TARGET_REMOTE_SSH }
    }
    val cloudProjects = remember(pinnedProjects) {
        pinnedProjects.filter { it.targetType == PinnedProjectRecord.TARGET_CLOUD_REMOTE_AGENT }
    }
    val initialSpec = remember(editingRoutine) {
        editingRoutine?.cronOrSchedule?.let { RoutineSchedule.parseOrNull(it) }
            ?: RoutineScheduleSpec.Daily(7, 30)
    }

    val initialTitle = remember(editingRoutine) { editingRoutine?.title.orEmpty() }
    val initialPrompt = remember(editingRoutine) { editingRoutine?.prompt.orEmpty() }
    val initialFrequency = remember(editingRoutine, initialSpec) {
        when (initialSpec) {
            is RoutineScheduleSpec.Daily -> ScheduleFrequencyTab.DAILY
            is RoutineScheduleSpec.Weekdays -> ScheduleFrequencyTab.WEEKDAYS
            is RoutineScheduleSpec.CustomDays -> ScheduleFrequencyTab.CUSTOM_DAYS
            is RoutineScheduleSpec.EveryHours -> ScheduleFrequencyTab.EVERY_N_HOURS
            is RoutineScheduleSpec.OneShot -> ScheduleFrequencyTab.ONE_SHOT
            is RoutineScheduleSpec.Cron -> ScheduleFrequencyTab.CRON
        }
    }
    val initialTimezoneId = remember(editingRoutine) { editingRoutine?.timezoneId }
    val initialZone = remember(initialTimezoneId) { RoutineScheduler.resolveZoneId(initialTimezoneId) }
    val defaultOneShotMs = remember(editingRoutine, initialSpec) {
        when (initialSpec) {
            is RoutineScheduleSpec.OneShot -> initialSpec.triggerAtEpochMs
            else -> System.currentTimeMillis() + 3_600_000L
        }
    }
    val initialHour = remember(editingRoutine, initialSpec, initialZone) {
        when (initialSpec) {
            is RoutineScheduleSpec.Daily -> initialSpec.hour
            is RoutineScheduleSpec.Weekdays -> initialSpec.hour
            is RoutineScheduleSpec.CustomDays -> initialSpec.hour
            is RoutineScheduleSpec.OneShot ->
                ZonedDateTime.ofInstant(Instant.ofEpochMilli(initialSpec.triggerAtEpochMs), initialZone).hour
            is RoutineScheduleSpec.EveryHours, is RoutineScheduleSpec.Cron -> 8
        }
    }
    val initialMinute = remember(editingRoutine, initialSpec, initialZone) {
        when (initialSpec) {
            is RoutineScheduleSpec.Daily -> initialSpec.minute
            is RoutineScheduleSpec.Weekdays -> initialSpec.minute
            is RoutineScheduleSpec.CustomDays -> initialSpec.minute
            is RoutineScheduleSpec.OneShot ->
                ZonedDateTime.ofInstant(Instant.ofEpochMilli(initialSpec.triggerAtEpochMs), initialZone).minute
            is RoutineScheduleSpec.EveryHours, is RoutineScheduleSpec.Cron -> 30
        }
    }
    val initialDays = remember(editingRoutine, initialSpec) {
        when (initialSpec) {
            is RoutineScheduleSpec.CustomDays -> initialSpec.days
            else -> setOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY, DayOfWeek.FRIDAY)
        }
    }
    val initialIntervalHours = remember(editingRoutine, initialSpec) {
        when (initialSpec) {
            is RoutineScheduleSpec.EveryHours -> initialSpec.hours
            else -> 6
        }
    }
    val initialCronExpression = remember(editingRoutine, initialSpec) {
        when (initialSpec) {
            is RoutineScheduleSpec.Cron -> initialSpec.expression
            else -> "0 9 * * 1"
        }
    }
    val initialTargetMode = remember(editingRoutine) {
        editingRoutine?.targetMode ?: ConversationRecord.MODE_ASSISTANT_LOCAL
    }
    val initialProjectId = remember(editingRoutine) { editingRoutine?.projectId }
    val initialPersonaSlug = remember(editingRoutine) {
        editingRoutine?.personaSlug?.takeIf { it.isNotBlank() } ?: BuiltinPersonas.SLUG_AGYNT
    }
    val initialRequireWifi = remember(editingRoutine) { editingRoutine?.requireWifi ?: false }
    val initialRequireCharging = remember(editingRoutine) { editingRoutine?.requireCharging ?: false }
    val initialSilentUnlessNotable = remember(editingRoutine) { editingRoutine?.silentUnlessNotable ?: false }
    val initialProtectQuota = remember(editingRoutine) { editingRoutine?.protectsQuota ?: true }
    val initialSkillSlugs = remember(editingRoutine) { editingRoutine?.skillSlugs.orEmpty() }
    val enabledSkills = remember(availableSkills) { availableSkills.filter { it.enabled } }
    val initialTriggerKind = remember(editingRoutine) {
        editingRoutine?.triggerKind ?: RoutineRecord.TRIGGER_KIND_SCHEDULE
    }
    val initialKeywordFilter = remember(editingRoutine) {
        if (editingRoutine?.triggerKind == RoutineRecord.TRIGGER_KIND_PUSH_ALERT ||
            editingRoutine?.triggerKind == RoutineRecord.TRIGGER_KIND_REMINDER_DUE
        ) {
            editingRoutine.triggerFilter
        } else {
            ""
        }
    }
    val initialNotificationFilter = remember(editingRoutine) {
        if (editingRoutine?.triggerKind == RoutineRecord.TRIGGER_KIND_NOTIFICATION) {
            NotificationTriggerFilter.parse(editingRoutine.triggerFilter)
        } else {
            NotificationTriggerFilter()
        }
    }
    val initialNotificationApps = remember(initialNotificationFilter) { initialNotificationFilter.packages }
    val initialNotificationKeywords = remember(initialNotificationFilter) {
        initialNotificationFilter.keywords.joinToString(", ")
    }
    val initialDeviceStateFilter = remember(editingRoutine) {
        if (editingRoutine?.triggerKind == RoutineRecord.TRIGGER_KIND_DEVICE_STATE &&
            editingRoutine.triggerFilter.isNotBlank()
        ) {
            editingRoutine.triggerFilter
        } else {
            RoutineRecord.DEVICE_STATE_WIFI_CONNECTED
        }
    }
    val initialConstraintPolicy = remember(editingRoutine) {
        editingRoutine?.constraintPolicy ?: RoutineRecord.CONSTRAINT_POLICY_WAIT_UNTIL_MET
    }
    val initialExpiryMinutes = remember(editingRoutine) {
        editingRoutine?.expiryMinutes ?: RoutineRecord.DEFAULT_EXPIRY_MINUTES
    }
    val initialCooldownMinutes = remember(editingRoutine) {
        editingRoutine?.cooldownMinutes ?: RoutineRecord.DEFAULT_COOLDOWN_MINUTES
    }
    val initialMaxRuns = remember(editingRoutine) { editingRoutine?.maxRuns }
    val initialDeliveryTarget = remember(editingRoutine) {
        editingRoutine?.deliveryTarget ?: RoutineRecord.DELIVERY_INBOX_NOTIFY
    }
    val initialDeliveryConversationId = remember(editingRoutine) { editingRoutine?.deliveryConversationId }

    var title by rememberSaveable(draftKey) { mutableStateOf(initialTitle) }
    var prompt by rememberSaveable(draftKey) { mutableStateOf(initialPrompt) }
    var triggerKind by rememberSaveable(draftKey) { mutableStateOf(initialTriggerKind) }
    var keywordFilter by rememberSaveable(draftKey) { mutableStateOf(initialKeywordFilter) }
    var notificationAppsRaw by rememberSaveable(draftKey) {
        mutableStateOf(initialNotificationApps.joinToString("\n"))
    }
    val notificationApps = remember(notificationAppsRaw) {
        notificationAppsRaw.split('\n')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase(Locale.US) }
    }
    var notificationKeywords by rememberSaveable(draftKey) { mutableStateOf(initialNotificationKeywords) }
    var showAddWatchedAppDialog by rememberSaveable(draftKey) { mutableStateOf(false) }
    var addWatchedAppInput by rememberSaveable(draftKey) { mutableStateOf("") }
    var deviceStateFilter by rememberSaveable(draftKey) { mutableStateOf(initialDeviceStateFilter) }
    var constraintPolicy by rememberSaveable(draftKey) { mutableStateOf(initialConstraintPolicy) }
    var expiryMinutes by rememberSaveable(draftKey) { mutableIntStateOf(initialExpiryMinutes) }
    var cooldownMinutes by rememberSaveable(draftKey) { mutableIntStateOf(initialCooldownMinutes) }
    var frequencyName by rememberSaveable(draftKey) { mutableStateOf(initialFrequency.name) }
    val frequency = ScheduleFrequencyTab.entries.firstOrNull { it.name == frequencyName }
        ?: ScheduleFrequencyTab.DAILY
    var selectedHour by rememberSaveable(draftKey) { mutableIntStateOf(initialHour) }
    var selectedMinute by rememberSaveable(draftKey) { mutableIntStateOf(initialMinute) }
    var selectedDaysRaw by rememberSaveable(draftKey) {
        mutableStateOf(initialDays.joinToString(",") { it.name })
    }
    val selectedDays = remember(selectedDaysRaw) {
        selectedDaysRaw.split(",")
            .mapNotNull { token -> DayOfWeek.entries.firstOrNull { it.name == token } }
            .toSet()
    }
    var intervalHours by rememberSaveable(draftKey) { mutableIntStateOf(initialIntervalHours) }
    var cronExpression by rememberSaveable(draftKey) { mutableStateOf(initialCronExpression) }
    var oneShotEpochMs by rememberSaveable(draftKey) { mutableLongStateOf(defaultOneShotMs) }
    var selectedTimezoneId by rememberSaveable(draftKey) { mutableStateOf(initialTimezoneId) }
    var maxRuns by rememberSaveable(draftKey) { mutableStateOf(initialMaxRuns) }
    var deliveryTarget by rememberSaveable(draftKey) { mutableStateOf(initialDeliveryTarget) }
    var deliveryConversationId by rememberSaveable(draftKey) { mutableStateOf(initialDeliveryConversationId) }
    var targetMode by rememberSaveable(draftKey) { mutableStateOf(initialTargetMode) }
    var selectedProjectId by rememberSaveable(draftKey) { mutableStateOf(initialProjectId) }
    var selectedPersonaSlug by rememberSaveable(draftKey) { mutableStateOf(initialPersonaSlug) }
    var requireWifi by rememberSaveable(draftKey) { mutableStateOf(initialRequireWifi) }
    var requireCharging by rememberSaveable(draftKey) { mutableStateOf(initialRequireCharging) }
    var silentUnlessNotable by rememberSaveable(draftKey) { mutableStateOf(initialSilentUnlessNotable) }
    var protectQuota by rememberSaveable(draftKey) { mutableStateOf(initialProtectQuota) }
    var selectedSkillSlugsRaw by rememberSaveable(draftKey) {
        mutableStateOf(initialSkillSlugs.joinToString(","))
    }
    val selectedSkillSlugs = remember(selectedSkillSlugsRaw) {
        selectedSkillSlugsRaw
            .split(",")
            .map { it.trim().removePrefix("/") }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(SlashPromptBuilder.MAX_STACKED_SKILLS)
    }
    var showTimePicker by rememberSaveable(draftKey) { mutableStateOf(false) }
    var showDatePicker by rememberSaveable(draftKey) { mutableStateOf(false) }
    var showTimezonePicker by rememberSaveable(draftKey) { mutableStateOf(false) }
    var showRepeatLimitDialog by rememberSaveable(draftKey) { mutableStateOf(false) }
    var showConversationPicker by rememberSaveable(draftKey) { mutableStateOf(false) }
    var showDiscardDialog by rememberSaveable(draftKey) { mutableStateOf(false) }
    var attemptedSave by rememberSaveable(draftKey) { mutableStateOf(false) }
    var titleTouched by rememberSaveable(draftKey) { mutableStateOf(false) }
    var promptTouched by rememberSaveable(draftKey) { mutableStateOf(false) }

    val effectiveZone = remember(selectedTimezoneId) { RoutineScheduler.resolveZoneId(selectedTimezoneId) }

    val isDirty = title != initialTitle ||
        prompt != initialPrompt ||
        triggerKind != initialTriggerKind ||
        keywordFilter != initialKeywordFilter ||
        notificationApps != initialNotificationApps ||
        notificationKeywords != initialNotificationKeywords ||
        deviceStateFilter != initialDeviceStateFilter ||
        constraintPolicy != initialConstraintPolicy ||
        expiryMinutes != initialExpiryMinutes ||
        cooldownMinutes != initialCooldownMinutes ||
        frequency != initialFrequency ||
        selectedHour != initialHour ||
        selectedMinute != initialMinute ||
        selectedDays != initialDays ||
        intervalHours != initialIntervalHours ||
        cronExpression != initialCronExpression ||
        oneShotEpochMs != defaultOneShotMs ||
        selectedTimezoneId != initialTimezoneId ||
        maxRuns != initialMaxRuns ||
        deliveryTarget != initialDeliveryTarget ||
        deliveryConversationId != initialDeliveryConversationId ||
        targetMode != initialTargetMode ||
        selectedProjectId != initialProjectId ||
        selectedPersonaSlug != initialPersonaSlug ||
        requireWifi != initialRequireWifi ||
        requireCharging != initialRequireCharging ||
        silentUnlessNotable != initialSilentUnlessNotable ||
        protectQuota != initialProtectQuota ||
        selectedSkillSlugs != initialSkillSlugs
    val latestIsDirty by rememberUpdatedState(isDirty)
    val latestIsSaving by rememberUpdatedState(isSaving)

    val requestDismiss: () -> Unit = {
        if (!latestIsSaving) {
            if (latestIsDirty) {
                showDiscardDialog = true
            } else {
                onDismiss()
            }
        }
    }

    val builtSchedule: String? = remember(
        frequency,
        selectedHour,
        selectedMinute,
        selectedDays,
        intervalHours,
        cronExpression,
        oneShotEpochMs,
    ) {
        when (frequency) {
            ScheduleFrequencyTab.DAILY ->
                RoutineSchedule.toScheduleString(RoutineScheduleSpec.Daily(selectedHour, selectedMinute))
            ScheduleFrequencyTab.WEEKDAYS ->
                RoutineSchedule.toScheduleString(RoutineScheduleSpec.Weekdays(selectedHour, selectedMinute))
            ScheduleFrequencyTab.CUSTOM_DAYS ->
                if (selectedDays.isEmpty()) null
                else RoutineSchedule.toScheduleString(
                    RoutineScheduleSpec.CustomDays(selectedDays, selectedHour, selectedMinute),
                )
            ScheduleFrequencyTab.EVERY_N_HOURS ->
                RoutineSchedule.toScheduleString(RoutineScheduleSpec.EveryHours(intervalHours))
            ScheduleFrequencyTab.ONE_SHOT ->
                "once:${Instant.ofEpochMilli(oneShotEpochMs)}"
            ScheduleFrequencyTab.CRON ->
                "cron:${cronExpression.trim()}"
        }
    }
    val targetProjectMissing = when (targetMode) {
        ConversationRecord.MODE_PROJECT_SSH -> sshProjects.none { it.projectId == selectedProjectId }
        ConversationRecord.MODE_PROJECT_CLOUD -> cloudProjects.none { it.projectId == selectedProjectId }
        else -> false
    }
    val selectedDeliveryConversation = remember(conversations, deliveryConversationId) {
        deliveryConversationId?.let { id -> conversations.firstOrNull { it.conversationId == id } }
    }
    val deliveryConversationMissing = deliveryTarget == RoutineRecord.DELIVERY_CONVERSATION &&
        !deliveryConversationId.isNullOrBlank() &&
        selectedDeliveryConversation == null
    val effectiveMaxRuns = if (frequency == ScheduleFrequencyTab.ONE_SHOT) null else maxRuns
    val validation = remember(
        title,
        prompt,
        builtSchedule,
        targetProjectMissing,
        triggerKind,
        selectedTimezoneId,
        effectiveMaxRuns,
        deliveryTarget,
        deliveryConversationId,
        deliveryConversationMissing,
    ) {
        validateRoutineDraft(
            title = title,
            prompt = prompt,
            builtSchedule = builtSchedule,
            targetProjectMissing = targetProjectMissing,
            triggerKind = triggerKind,
            timezoneId = selectedTimezoneId,
            maxRuns = effectiveMaxRuns,
            deliveryTarget = deliveryTarget,
            deliveryConversationId = deliveryConversationId,
            deliveryConversationMissing = deliveryConversationMissing,
        )
    }
    val scheduleValidationError = validation.scheduleError
    val nextRunPreview = remember(builtSchedule, effectiveZone) {
        builtSchedule?.let {
            formatRoutineNextRunPreview(
                schedule = it,
                zoneId = effectiveZone,
                includeZoneAbbrev = true,
            )
        }
    }

    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        confirmValueChange = { target ->
            if (target == SheetValue.Hidden) {
                when {
                    latestIsSaving -> false
                    latestIsDirty -> {
                        showDiscardDialog = true
                        false
                    }
                    else -> true
                }
            } else {
                true
            }
        },
    )

    ModalBottomSheet(
        onDismissRequest = requestDismiss,
        sheetState = sheetState,
        containerColor = colors.stratumBase,
        shape = AgyntShapes.sheetTop,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding(),
        ) {
            // Header row
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (editingRoutine != null) "Edit Routine" else "New Proactive Routine",
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.inkPrimary,
                    modifier = Modifier.semantics { heading() },
                )
                if (editingRoutine != null) {
                    TextButton(
                        onClick = { onOpenHistory(editingRoutine) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.History,
                            contentDescription = null,
                            tint = colors.signalSky,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = if (runCount == 1) "History · 1 run" else "History · $runCount runs",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.signalSky,
                        )
                    }
                }
            }

            // Scrollable form body
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                // Trigger selector (Schedule / Push alert / Reminder / Device state)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Trigger",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.inkSecondary,
                        modifier = Modifier.semantics { heading() },
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        triggerKindOptions.forEach { (kind, label) ->
                            FilterChip(
                                selected = triggerKind == kind,
                                onClick = { triggerKind = kind },
                                label = { Text(label) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            )
                        }
                    }
                }

                // Quick templates for new scheduled routines
                if (editingRoutine == null && triggerKind == RoutineRecord.TRIGGER_KIND_SCHEDULE) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = title == "Morning Briefing",
                            onClick = {
                                title = "Morning Briefing"
                                prompt = "Summarize today's calendar events, reminders, and recent notes concisely."
                                frequencyName = ScheduleFrequencyTab.DAILY.name
                                selectedHour = 7
                                selectedMinute = 30
                                silentUnlessNotable = false
                            },
                            label = { Text("Morning Briefing") },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                        FilterChip(
                            selected = title == "Evening Tidy",
                            onClick = {
                                title = "Evening Tidy"
                                prompt = "Review unfinished tasks from today and suggest a calm plan for tomorrow."
                                frequencyName = ScheduleFrequencyTab.DAILY.name
                                selectedHour = 21
                                selectedMinute = 0
                                silentUnlessNotable = true
                            },
                            label = { Text("Evening Tidy") },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }

                // Title
                val showTitleError = (titleTouched || attemptedSave) && validation.titleError != null
                OutlinedTextField(
                    value = title,
                    onValueChange = {
                        title = it
                        titleTouched = true
                    },
                    label = { Text("Title") },
                    isError = showTitleError,
                    supportingText = validation.titleError?.takeIf { showTitleError }?.let { msg ->
                        { Text(msg, color = colors.signalCrimson) }
                    },
                    singleLine = true,
                    shape = AgyntShapes.compactRow,
                    modifier = Modifier.fillMaxWidth(),
                )

                // Trigger-specific configuration
                if (triggerKind == RoutineRecord.TRIGGER_KIND_PUSH_ALERT ||
                    triggerKind == RoutineRecord.TRIGGER_KIND_REMINDER_DUE
                ) {
                    val isPush = triggerKind == RoutineRecord.TRIGGER_KIND_PUSH_ALERT
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(
                            value = keywordFilter,
                            onValueChange = { keywordFilter = it },
                            label = { Text("Match keywords (optional)") },
                            placeholder = {
                                Text(if (isPush) "deploy, alert, error" else "standup, invoice, review")
                            },
                            singleLine = true,
                            shape = AgyntShapes.compactRow,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            text = if (isPush) {
                                "Runs on incoming UnifiedPush or ntfy alerts"
                            } else {
                                "Runs when a matching reminder becomes due"
                            },
                            style = AgyntTextStyles.monoMicro,
                            color = colors.signalEmerald,
                        )
                    }
                } else if (triggerKind == RoutineRecord.TRIGGER_KIND_NOTIFICATION) {
                    val notificationAccessActive = notificationAccessAppEnabled && notificationListenerReady
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        // Status strip (emerald active strip or amber warning banner with Open Settings)
                        if (notificationAccessActive) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(AgyntShapes.compactRow)
                                    .background(colors.signalEmeraldDim)
                                    .border(1.dp, colors.signalEmerald.copy(alpha = 0.30f), AgyntShapes.compactRow)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(colors.signalEmerald),
                                )
                                Icon(
                                    imageVector = Icons.Rounded.VerifiedUser,
                                    contentDescription = null,
                                    tint = colors.signalEmerald,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = "Notification access active · In-memory only, sensitive apps excluded",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.signalEmerald,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        } else {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(AgyntShapes.compactRow)
                                    .background(colors.signalAmberDim)
                                    .border(1.dp, colors.signalAmber.copy(alpha = 0.35f), AgyntShapes.compactRow)
                                    .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = if (!notificationAccessAppEnabled) {
                                        "Notification access is disabled. Enable Notification access in Mind → Tools and grant Android permission so this routine can trigger."
                                    } else {
                                        "Grant Agynt notification access in Android Settings so this routine can trigger."
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.signalAmber,
                                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                                )
                                TextButton(
                                    onClick = {
                                        runCatching {
                                            context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                                        }
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(stringResource(R.string.action_open_settings), color = colors.signalAmber)
                                }
                            }
                        }

                        // Apps to watch (optional)
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "Apps to watch (optional)",
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.inkSecondary,
                                modifier = Modifier.semantics { heading() },
                            )
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                notificationApps.forEach { appEntry ->
                                    Row(
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .clip(AgyntShapes.pill)
                                            .background(colors.stratumRaised)
                                            .border(1.dp, colors.hairline, AgyntShapes.pill)
                                            .padding(start = 14.dp, end = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Text(
                                            text = appEntry,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = colors.inkPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        IconButton(
                                            onClick = {
                                                notificationAppsRaw = notificationApps
                                                    .filterNot { it.equals(appEntry, ignoreCase = true) }
                                                    .joinToString("\n")
                                            },
                                            modifier = Modifier.size(36.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Close,
                                                contentDescription = "Remove $appEntry",
                                                tint = colors.inkSecondary,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    }
                                }
                                OutlinedButton(
                                    onClick = {
                                        addWatchedAppInput = ""
                                        showAddWatchedAppDialog = true
                                    },
                                    shape = AgyntShapes.pill,
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Add,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text("Add app")
                                }
                            }
                        }

                        // Match keywords (optional)
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            OutlinedTextField(
                                value = notificationKeywords,
                                onValueChange = { notificationKeywords = it },
                                label = { Text("Match keywords (optional)") },
                                placeholder = { Text("outage, sev1, alert, failed") },
                                singleLine = true,
                                shape = AgyntShapes.compactRow,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                text = "Runs on matching Android notifications · ${cooldownMinutes}m cooldown",
                                style = AgyntTextStyles.monoMicro,
                                color = colors.signalEmerald,
                            )
                        }
                    }
                } else if (triggerKind == RoutineRecord.TRIGGER_KIND_DEVICE_STATE) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Device state",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.inkSecondary,
                            modifier = Modifier.semantics { heading() },
                        )
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            deviceStateFilterOptions.forEach { (stateKey, label) ->
                                FilterChip(
                                    selected = deviceStateFilter == stateKey,
                                    onClick = { deviceStateFilter = stateKey },
                                    label = { Text(label) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }
                        Text(
                            text = "Runs when the device enters this state via WorkManager",
                            style = AgyntTextStyles.monoMicro,
                            color = colors.signalEmerald,
                        )
                    }
                }

                // Prompt
                val showPromptError = (promptTouched || attemptedSave) && validation.promptError != null
                OutlinedTextField(
                    value = prompt,
                    onValueChange = {
                        prompt = it
                        promptTouched = true
                    },
                    label = { Text("Prompt") },
                    isError = showPromptError,
                    supportingText = validation.promptError?.takeIf { showPromptError }?.let { msg ->
                        { Text(msg, color = colors.signalCrimson) }
                    },
                    minLines = 3,
                    shape = AgyntShapes.compactRow,
                    modifier = Modifier.fillMaxWidth(),
                )

                // Persona selector section
                if (personas.isNotEmpty()) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "Persona",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.inkSecondary,
                            modifier = Modifier.semantics { heading() },
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            personas.forEach { persona ->
                                val isSelected = persona.slug == selectedPersonaSlug
                                val visual = personaVisualStyle(persona.iconKey, colors)
                                Row(
                                    modifier = Modifier
                                        .heightIn(min = 58.dp)
                                        .clip(AgyntShapes.compactRow)
                                        .background(if (isSelected) colors.signalSkyDim else colors.stratumRaised)
                                        .border(
                                            width = if (isSelected) 1.5.dp else 1.dp,
                                            color = if (isSelected) colors.signalSky else colors.hairline,
                                            shape = AgyntShapes.compactRow,
                                        )
                                        .selectable(
                                            selected = isSelected,
                                            role = Role.RadioButton,
                                            onClick = { selectedPersonaSlug = persona.slug },
                                        )
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(32.dp)
                                            .clip(CircleShape)
                                            .background(visual.badgeBg),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            imageVector = visual.icon,
                                            contentDescription = null,
                                            tint = visual.iconTint,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                                        Text(
                                            text = persona.displayName,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = if (isSelected) colors.signalSky else colors.inkPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = persona.description.ifBlank { "@${persona.slug}" },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.inkSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Cooldown selector for event triggers
                if (triggerKind != RoutineRecord.TRIGGER_KIND_SCHEDULE) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Cooldown",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.inkSecondary,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            cooldownMinuteOptions.forEach { (mins, label) ->
                                FilterChip(
                                    selected = cooldownMinutes == mins,
                                    onClick = { cooldownMinutes = mins },
                                    label = { Text(label) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }
                    }
                }

                // Skills section
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Skills",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.inkSecondary,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text = "${selectedSkillSlugs.size}/${SlashPromptBuilder.MAX_STACKED_SKILLS} selected",
                            style = AgyntTextStyles.monoMicro,
                            color = colors.inkMuted,
                        )
                    }
                    val enabledSlugs = remember(enabledSkills) { enabledSkills.map { it.slug }.toSet() }
                    val unavailableSelectedSlugs = remember(selectedSkillSlugs, enabledSlugs) {
                        selectedSkillSlugs.filterNot { it in enabledSlugs }
                    }
                    if (enabledSkills.isEmpty() && unavailableSelectedSlugs.isEmpty()) {
                        Text(
                            text = "Create or enable personal skills in Mind → Memory to attach them to routines.",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.inkMuted,
                        )
                    } else {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            enabledSkills.forEach { skill ->
                                val isSelected = skill.slug in selectedSkillSlugs
                                val canAdd = isSelected || selectedSkillSlugs.size < SlashPromptBuilder.MAX_STACKED_SKILLS
                                FilterChip(
                                    selected = isSelected,
                                    enabled = canAdd,
                                    onClick = {
                                        val updated = if (isSelected) {
                                            selectedSkillSlugs.filterNot { it == skill.slug }
                                        } else if (selectedSkillSlugs.size < SlashPromptBuilder.MAX_STACKED_SKILLS) {
                                            selectedSkillSlugs + skill.slug
                                        } else {
                                            selectedSkillSlugs
                                        }
                                        selectedSkillSlugsRaw = updated.joinToString(",")
                                    },
                                    label = {
                                        Text(
                                            text = "/${skill.slug}",
                                            style = AgyntTextStyles.monoCode,
                                        )
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                            unavailableSelectedSlugs.forEach { missingSlug ->
                                FilterChip(
                                    selected = true,
                                    onClick = {
                                        selectedSkillSlugsRaw = selectedSkillSlugs
                                            .filterNot { it == missingSlug }
                                            .joinToString(",")
                                    },
                                    label = {
                                        Text(
                                            text = "/$missingSlug (unavailable ×)",
                                            style = AgyntTextStyles.monoCode,
                                            color = colors.signalAmber,
                                        )
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                )
                            }
                        }
                        Text(
                            text = "Redacted skill instructions are compiled and prepended automatically on each run.",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.inkMuted,
                        )
                    }
                }

                // Schedule section (only when triggerKind is schedule)
                if (triggerKind == RoutineRecord.TRIGGER_KIND_SCHEDULE) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = stringResource(R.string.routine_schedule_heading),
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.inkPrimary,
                        modifier = Modifier.semantics { heading() },
                    )
                    // 6 wrapping schedule mode chips (>= 48dp touch targets)
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ScheduleFrequencyTab.entries.forEach { tab ->
                            val selected = frequency == tab
                            AgyntSelectableTab(
                                selected = selected,
                                onClick = { frequencyName = tab.name },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .clip(AgyntShapes.pill)
                                    .background(if (selected) colors.signalSky else colors.stratumRaised)
                                    .border(
                                        width = 1.dp,
                                        color = if (selected) colors.signalSky else colors.hairline,
                                        shape = AgyntShapes.pill,
                                    ),
                                contentPadding = PaddingValues(horizontal = 16.dp),
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Text(
                                    text = tab.label,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (selected) colors.inkInverse else colors.inkSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    // 7 circular weekday chips for Custom days (>= 48dp touch target on all widths)
                    AnimatedVisibility(visible = frequency == ScheduleFrequencyTab.CUSTOM_DAYS) {
                        RoutineWeekdaySelectorRow(
                            selectedDays = selectedDays,
                            onToggleDay = { day, checked ->
                                val updated = if (checked) selectedDays + day else selectedDays - day
                                selectedDaysRaw = updated.joinToString(",") { it.name }
                            },
                        )
                    }

                    // Mode-specific schedule input
                    when (frequency) {
                        ScheduleFrequencyTab.CRON -> {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedTextField(
                                    value = cronExpression,
                                    onValueChange = { cronExpression = it },
                                    label = { Text("Cron expression") },
                                    placeholder = { Text("0 9 * * 1", style = AgyntTextStyles.monoCode) },
                                    textStyle = AgyntTextStyles.monoCode.copy(color = colors.inkPrimary),
                                    isError = scheduleValidationError != null,
                                    supportingText = scheduleValidationError?.let { msg ->
                                        { Text(msg, color = colors.signalCrimson) }
                                    },
                                    singleLine = true,
                                    shape = AgyntShapes.compactRow,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                if (nextRunPreview != null) {
                                    Text(
                                        text = nextRunPreview,
                                        style = AgyntTextStyles.monoMicro,
                                        color = colors.signalEmerald,
                                    )
                                }
                            }
                        }
                        ScheduleFrequencyTab.ONE_SHOT -> {
                            val oneShotZdt = remember(oneShotEpochMs, effectiveZone) {
                                ZonedDateTime.ofInstant(Instant.ofEpochMilli(oneShotEpochMs), effectiveZone)
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .clip(AgyntShapes.compactRow)
                                            .background(colors.stratumRaised)
                                            .border(1.dp, colors.controlOutline, AgyntShapes.compactRow)
                                            .clickable(role = Role.Button) { showDatePicker = true }
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.CalendarToday,
                                            contentDescription = null,
                                            tint = colors.signalSky,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Text(
                                            text = oneShotZdt.format(oneShotDateFormatter),
                                            style = AgyntTextStyles.monoCode,
                                            color = colors.inkPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                    Row(
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .clip(AgyntShapes.compactRow)
                                            .background(colors.stratumRaised)
                                            .border(1.dp, colors.controlOutline, AgyntShapes.compactRow)
                                            .clickable(role = Role.Button) {
                                                selectedHour = oneShotZdt.hour
                                                selectedMinute = oneShotZdt.minute
                                                showTimePicker = true
                                            }
                                            .padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Schedule,
                                            contentDescription = null,
                                            tint = colors.signalSky,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Text(
                                            text = String.format(Locale.US, "%02d:%02d", oneShotZdt.hour, oneShotZdt.minute),
                                            style = AgyntTextStyles.monoCode,
                                            color = colors.inkPrimary,
                                        )
                                    }
                                }
                                // Quick relative delay chips
                                FlowRow(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    val delayPresets = listOf(
                                        "+15m" to 15 * 60_000L,
                                        "+30m" to 30 * 60_000L,
                                        "+1h" to 60 * 60_000L,
                                        "+3h" to 3 * 60 * 60_000L,
                                    )
                                    delayPresets.forEach { (label, deltaMs) ->
                                        FilterChip(
                                            selected = false,
                                            onClick = {
                                                val targetMs = System.currentTimeMillis() + deltaMs
                                                oneShotEpochMs = targetMs
                                                val z = ZonedDateTime.ofInstant(Instant.ofEpochMilli(targetMs), effectiveZone)
                                                selectedHour = z.hour
                                                selectedMinute = z.minute
                                            },
                                            label = { Text(label) },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        )
                                    }
                                    FilterChip(
                                        selected = false,
                                        onClick = {
                                            val tomorrowMorning = ZonedDateTime.now(effectiveZone)
                                                .plusDays(1)
                                                .with(LocalTime.of(9, 0))
                                                .withSecond(0)
                                                .withNano(0)
                                            oneShotEpochMs = tomorrowMorning.toInstant().toEpochMilli()
                                            selectedHour = 9
                                            selectedMinute = 0
                                        },
                                        label = { Text("Tomorrow 09:00") },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    )
                                }
                                if (nextRunPreview != null) {
                                    Text(
                                        text = nextRunPreview,
                                        style = AgyntTextStyles.monoMicro,
                                        color = colors.signalEmerald,
                                    )
                                } else {
                                    Text(
                                        text = "Target time is in the past. Choose a future date or delay.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.signalCrimson,
                                    )
                                }
                            }
                        }
                        else -> {
                            // Time selector OR interval stepper + live Next run preview
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                if (frequency == ScheduleFrequencyTab.EVERY_N_HOURS) {
                                    Row(
                                        modifier = Modifier
                                            .clip(AgyntShapes.compactRow)
                                            .background(colors.stratumRaised)
                                            .border(1.dp, colors.hairline, AgyntShapes.compactRow),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        IconButton(
                                            onClick = { intervalHours = (intervalHours - 1).coerceAtLeast(1) },
                                            enabled = intervalHours > 1,
                                            modifier = Modifier.size(48.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Remove,
                                                contentDescription = "Decrease hours",
                                                tint = colors.inkPrimary,
                                            )
                                        }
                                        Text(
                                            text = if (intervalHours == 1) "1 hr" else "$intervalHours hrs",
                                            style = AgyntTextStyles.monoCode,
                                            color = colors.inkPrimary,
                                            modifier = Modifier.padding(horizontal = 6.dp),
                                        )
                                        IconButton(
                                            onClick = { intervalHours = (intervalHours + 1).coerceAtMost(24) },
                                            enabled = intervalHours < 24,
                                            modifier = Modifier.size(48.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Add,
                                                contentDescription = "Increase hours",
                                                tint = colors.inkPrimary,
                                            )
                                        }
                                    }
                                } else {
                                    val formattedTime = String.format(Locale.US, "%02d:%02d", selectedHour, selectedMinute)
                                    Row(
                                        modifier = Modifier
                                            .heightIn(min = 48.dp)
                                            .clip(AgyntShapes.compactRow)
                                            .background(colors.stratumRaised)
                                            .border(1.dp, colors.controlOutline, AgyntShapes.compactRow)
                                            .semantics(mergeDescendants = true) {
                                                role = Role.Button
                                                contentDescription = "Pick run time: $formattedTime"
                                            }
                                            .clickable(role = Role.Button) { showTimePicker = true }
                                            .padding(horizontal = 14.dp, vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.Schedule,
                                            contentDescription = null,
                                            tint = colors.signalSky,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Text(
                                            text = formattedTime,
                                            style = AgyntTextStyles.monoCode,
                                            color = colors.inkPrimary,
                                        )
                                    }
                                }

                                if (nextRunPreview != null) {
                                    Text(
                                        text = nextRunPreview,
                                        style = AgyntTextStyles.monoMicro,
                                        color = colors.signalEmerald,
                                    )
                                } else if (scheduleValidationError != null) {
                                    Text(
                                        text = scheduleValidationError,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.signalCrimson,
                                    )
                                }
                            }
                        }
                    }

                    // Two-column Timezone & Repeat limit cards
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 56.dp)
                                .clip(AgyntShapes.compactRow)
                                .background(colors.stratumRaised)
                                .border(1.dp, colors.hairline, AgyntShapes.compactRow)
                                .clickable(role = Role.Button) { showTimezonePicker = true }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "Timezone",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.inkSecondary,
                            )
                            Text(
                                text = selectedTimezoneId?.takeIf { it.isNotBlank() }
                                    ?: "Device (${ZoneId.systemDefault().id})",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.inkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        val isOneShotMode = frequency == ScheduleFrequencyTab.ONE_SHOT
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 56.dp)
                                .clip(AgyntShapes.compactRow)
                                .background(colors.stratumRaised)
                                .border(1.dp, colors.hairline, AgyntShapes.compactRow)
                                .clickable(enabled = !isOneShotMode, role = Role.Button) {
                                    showRepeatLimitDialog = true
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "Repeat limit",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.inkSecondary,
                            )
                            Text(
                                text = when {
                                    isOneShotMode -> "1 run (one-shot)"
                                    maxRuns == null -> "Unlimited"
                                    maxRuns == 1 -> "1 run"
                                    else -> "$maxRuns runs"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (isOneShotMode) colors.inkMuted else colors.inkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                // Delivery target section (2x2 grid + Target chat row)
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Delivery target",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.inkPrimary,
                        modifier = Modifier.semantics { heading() },
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        deliveryTargetOptions.chunked(2).forEach { rowItems ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                rowItems.forEach { opt ->
                                    val selected = deliveryTarget == opt.key
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .heightIn(min = 48.dp)
                                            .clip(AgyntShapes.compactRow)
                                            .background(if (selected) colors.signalSkyDim else colors.stratumRaised)
                                            .border(
                                                width = 1.dp,
                                                color = if (selected) colors.signalSky else colors.hairline,
                                                shape = AgyntShapes.compactRow,
                                            )
                                            .selectable(
                                                selected = selected,
                                                role = Role.RadioButton,
                                                onClick = { deliveryTarget = opt.key },
                                            )
                                            .padding(horizontal = 12.dp, vertical = 10.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = opt.label,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = if (selected) colors.inkPrimary else colors.inkSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    AnimatedVisibility(visible = deliveryTarget == RoutineRecord.DELIVERY_CONVERSATION) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clip(AgyntShapes.compactRow)
                                    .background(colors.stratumRaised)
                                    .border(
                                        width = 1.dp,
                                        color = if (deliveryConversationMissing) colors.signalCrimson else colors.hairline,
                                        shape = AgyntShapes.compactRow,
                                    )
                                    .clickable(role = Role.Button) { showConversationPicker = true }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                val chatLabel = when {
                                    selectedDeliveryConversation != null ->
                                        "Target chat: ${selectedDeliveryConversation.title.ifBlank { "Untitled chat" }}"
                                    deliveryConversationMissing ->
                                        "Target chat: Missing conversation"
                                    else ->
                                        "Target chat: Select a conversation"
                                }
                                Text(
                                    text = chatLabel,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (deliveryConversationMissing) colors.signalCrimson else colors.inkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Icon(
                                    imageVector = Icons.Rounded.ChevronRight,
                                    contentDescription = null,
                                    tint = colors.inkSecondary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            if (deliveryConversationMissing) {
                                Text(
                                    text = "Selected target conversation no longer exists. Pick another chat.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.signalCrimson,
                                )
                            } else if (conversations.isEmpty()) {
                                Text(
                                    text = "Start a conversation in the Chat tab first to append routine output to it.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.inkMuted,
                                )
                            }
                        }
                    }
                }
                }

                // Run target section
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.routine_run_target_heading),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.inkSecondary,
                        modifier = Modifier.semantics { heading() },
                    )
                    val targetEntries = remember(sshProjects, cloudProjects) {
                        buildList<PinnedProjectRecord?> {
                            add(null) // Local Assistant
                            addAll(sshProjects)
                            addAll(cloudProjects)
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        targetEntries.chunked(2).forEach { rowItems ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                rowItems.forEach { project ->
                                    val isLocal = project == null
                                    val isCloud = project?.targetType == PinnedProjectRecord.TARGET_CLOUD_REMOTE_AGENT
                                    val isSelected = when {
                                        isLocal -> targetMode == ConversationRecord.MODE_ASSISTANT_LOCAL
                                        isCloud -> targetMode == ConversationRecord.MODE_PROJECT_CLOUD &&
                                            selectedProjectId == project.projectId
                                        else -> targetMode == ConversationRecord.MODE_PROJECT_SSH &&
                                            selectedProjectId == project.projectId
                                    }
                                    val cardTitle = when {
                                        isLocal -> "Local Assistant"
                                        isCloud -> "Cloud Agent · ${project.label}"
                                        else -> "Remote SSH · ${project.label}"
                                    }
                                    val cardSubtitle = when {
                                        isLocal -> "On-device"
                                        isCloud -> "Cloud repository · ${project.workspacePath}"
                                        else -> project.workspacePath
                                    }
                                    val cardIcon = when {
                                        isLocal -> Icons.Rounded.Smartphone
                                        isCloud -> Icons.Rounded.Cloud
                                        else -> Icons.Rounded.Terminal
                                    }
                                    RoutineTargetCard(
                                        title = cardTitle,
                                        subtitle = cardSubtitle,
                                        icon = cardIcon,
                                        useMonoSubtitle = !isLocal && !isCloud,
                                        selected = isSelected,
                                        onClick = {
                                            when {
                                                isLocal -> {
                                                    targetMode = ConversationRecord.MODE_ASSISTANT_LOCAL
                                                    selectedProjectId = null
                                                }
                                                isCloud -> {
                                                    targetMode = ConversationRecord.MODE_PROJECT_CLOUD
                                                    selectedProjectId = project.projectId
                                                }
                                                else -> {
                                                    targetMode = ConversationRecord.MODE_PROJECT_SSH
                                                    selectedProjectId = project.projectId
                                                }
                                            }
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                    if (targetMode == ConversationRecord.MODE_PROJECT_SSH && !targetProjectMissing) {
                        Text(
                            text = "Runs non-interactively over SSH; remote tool approvals are auto-accepted.",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.inkMuted,
                        )
                    } else if (targetMode == ConversationRecord.MODE_PROJECT_CLOUD && !targetProjectMissing) {
                        Text(
                            text = "Runs via Cloud Agent using the selected persona's instructions and effort.",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.inkMuted,
                        )
                    }
                    if (targetProjectMissing) {
                        Text(
                            text = "Previously selected project is no longer pinned. Pick a target above.",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.signalCrimson,
                        )
                    } else if (sshProjects.isEmpty() && cloudProjects.isEmpty()) {
                        Text(
                            text = "Pin a remote SSH or Cloud repository in the Projects tab to run routines remotely.",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.inkMuted,
                        )
                    }
                }

                // Read-only mounted external MCP servers summary strip
                val selectedPersona = remember(personas, selectedPersonaSlug) {
                    personas.firstOrNull { it.slug == selectedPersonaSlug }
                }
                if (selectedPersona != null || externalMcpServers.isNotEmpty()) {
                    val globalEnabledCount = remember(externalMcpServers) {
                        externalMcpServers.count { it.enabled }
                    }
                    val mountedServers = remember(externalMcpServers, selectedPersona) {
                        PersonaToolScope.effectiveMcpServers(
                            globalServers = externalMcpServers,
                            allowedServerIds = selectedPersona?.allowedMcpServerIds ?: emptySet(),
                        )
                    }
                    val personaLabel = selectedPersona?.displayName ?: selectedPersonaSlug
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AgyntShapes.compactRow)
                            .background(colors.stratumRaised)
                            .border(1.dp, colors.hairline, AgyntShapes.compactRow)
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "Mounted external MCP servers",
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.inkPrimary,
                            )
                            Text(
                                text = "${mountedServers.size} of $globalEnabledCount global servers mounted for $personaLabel",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.inkSecondary,
                            )
                            if (mountedServers.isNotEmpty()) {
                                Text(
                                    text = mountedServers.joinToString(", ") { it.name },
                                    style = AgyntTextStyles.monoMicro,
                                    color = colors.signalSky,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (selectedPersona != null && onEditPersona != null) {
                            TextButton(
                                onClick = { onEditPersona(selectedPersona) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(
                                    text = "Edit persona",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = colors.signalSky,
                                )
                            }
                        }
                    }
                }

                // Delivery & constraints section
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.routine_constraints_heading),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.inkSecondary,
                        modifier = Modifier.semantics { heading() },
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = requireWifi,
                            onClick = { requireWifi = !requireWifi },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.Wifi,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            label = { Text("Require Wi-Fi") },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                        FilterChip(
                            selected = requireCharging,
                            onClick = { requireCharging = !requireCharging },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.BatteryChargingFull,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            label = { Text("Require charging") },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                    AnimatedVisibility(visible = requireWifi || requireCharging) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            AgyntSelectableTabBar(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(AgyntShapes.pill)
                                    .background(colors.stratumRaised)
                                    .border(1.dp, colors.hairline, AgyntShapes.pill)
                                    .padding(4.dp),
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                listOf(
                                    RoutineRecord.CONSTRAINT_POLICY_WAIT_UNTIL_MET to "Wait until met",
                                    RoutineRecord.CONSTRAINT_POLICY_SKIP_IF_UNMET to "Skip if unmet",
                                ).forEach { (policy, label) ->
                                    val selected = constraintPolicy == policy
                                    AgyntSelectableTab(
                                        selected = selected,
                                        onClick = { constraintPolicy = policy },
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(AgyntShapes.pill)
                                            .background(if (selected) colors.signalSky else colors.stratumRaised),
                                        contentPadding = PaddingValues(horizontal = 8.dp),
                                        horizontalArrangement = Arrangement.Center,
                                    ) {
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (selected) colors.inkInverse else colors.inkSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                            if (constraintPolicy == RoutineRecord.CONSTRAINT_POLICY_WAIT_UNTIL_MET) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = "Expires after",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = colors.inkSecondary,
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        constraintExpiryOptions.forEach { (mins, label) ->
                                            FilterChip(
                                                selected = expiryMinutes == mins,
                                                onClick = { expiryMinutes = mins },
                                                label = { Text(label) },
                                                modifier = Modifier.heightIn(min = 48.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    AgyntToggleRow(
                        checked = silentUnlessNotable,
                        onCheckedChange = { silentUnlessNotable = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AgyntShapes.compactRow)
                            .background(colors.stratumRaised)
                            .border(1.dp, colors.hairline, AgyntShapes.compactRow),
                        minHeight = 56.dp,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "Only notify on news",
                                style = MaterialTheme.typography.bodyLarge,
                                color = colors.inkPrimary,
                            )
                            Text(
                                text = "Skip alerts when nothing notable changed",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.inkSecondary,
                            )
                        }
                    }
                    AgyntToggleRow(
                        checked = protectQuota,
                        onCheckedChange = { protectQuota = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(AgyntShapes.compactRow)
                            .background(colors.stratumRaised)
                            .border(1.dp, colors.hairline, AgyntShapes.compactRow),
                        minHeight = 56.dp,
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "Protect 5h quota",
                                style = MaterialTheme.typography.bodyLarge,
                                color = colors.inkPrimary,
                            )
                            Text(
                                text = "Defer automatic runs until reset when 5h quota is under 15%",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.inkSecondary,
                            )
                        }
                    }
                }
            }

            // Sticky bottom primary CTA
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.stratumBase)
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val activeError = externalError ?: if (attemptedSave && !validation.isValid) {
                    validation.titleError
                        ?: validation.promptError
                        ?: validation.scheduleError
                        ?: validation.timezoneError
                        ?: validation.maxRunsError
                        ?: validation.deliveryError
                        ?: validation.targetError
                } else {
                    null
                }
                if (!activeError.isNullOrBlank()) {
                    Text(
                        text = activeError,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.signalCrimson,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = requestDismiss,
                        enabled = !isSaving,
                        shape = AgyntShapes.pill,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.action_cancel))
                    }
                    Button(
                        onClick = {
                            attemptedSave = true
                            if (!validation.isValid) return@Button
                            val finalSchedule = if (triggerKind == RoutineRecord.TRIGGER_KIND_SCHEDULE) {
                                builtSchedule ?: return@Button
                            } else {
                                builtSchedule ?: "daily@07:30"
                            }
                            val finalFilter = when (triggerKind) {
                                RoutineRecord.TRIGGER_KIND_DEVICE_STATE -> deviceStateFilter
                                RoutineRecord.TRIGGER_KIND_PUSH_ALERT,
                                RoutineRecord.TRIGGER_KIND_REMINDER_DUE,
                                -> keywordFilter.trim()
                                RoutineRecord.TRIGGER_KIND_NOTIFICATION -> NotificationTriggerFilter(
                                    packages = notificationApps,
                                    keywords = RoutineTriggerDispatcher.parseKeywords(notificationKeywords),
                                ).encode()
                                else -> ""
                            }
                            onSave(
                                RoutineDraft(
                                    routineId = editingRoutine?.routineId,
                                    title = title.trim(),
                                    prompt = prompt.trim(),
                                    schedule = finalSchedule,
                                    targetMode = targetMode,
                                    projectId = if (
                                        targetMode == ConversationRecord.MODE_PROJECT_SSH ||
                                        targetMode == ConversationRecord.MODE_PROJECT_CLOUD
                                    ) {
                                        selectedProjectId
                                    } else {
                                        null
                                    },
                                    personaSlug = selectedPersonaSlug,
                                    requireWifi = requireWifi,
                                    requireCharging = requireCharging,
                                    silentUnlessNotable = silentUnlessNotable,
                                    protectQuota = protectQuota,
                                    skillSlugs = selectedSkillSlugs,
                                    triggerKind = triggerKind,
                                    triggerFilter = finalFilter,
                                    constraintPolicy = constraintPolicy,
                                    expiryMinutes = expiryMinutes,
                                    cooldownMinutes = cooldownMinutes,
                                    timezoneId = selectedTimezoneId?.trim()?.takeIf { it.isNotEmpty() },
                                    maxRuns = effectiveMaxRuns,
                                    deliveryTarget = deliveryTarget,
                                    deliveryConversationId = if (deliveryTarget == RoutineRecord.DELIVERY_CONVERSATION) {
                                        deliveryConversationId
                                    } else {
                                        null
                                    },
                                ),
                            )
                        },
                        enabled = !isSaving,
                        shape = AgyntShapes.pill,
                        modifier = Modifier
                            .weight(1.4f)
                            .heightIn(min = 48.dp),
                    ) {
                        Text(
                            if (isSaving) stringResource(R.string.action_saving)
                            else stringResource(R.string.routine_save_action),
                        )
                    }
                }
            }
        }
    }

    if (showAddWatchedAppDialog) {
        AlertDialog(
            onDismissRequest = { showAddWatchedAppDialog = false },
            containerColor = colors.stratumRaised,
            title = { Text("Add app to watch", color = colors.inkPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Enter an app name (e.g. Slack, PagerDuty) or Android package name (e.g. com.Slack). Leave empty to watch all allowed apps.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.inkSecondary,
                    )
                    OutlinedTextField(
                        value = addWatchedAppInput,
                        onValueChange = { addWatchedAppInput = it },
                        label = { Text("App or package name") },
                        placeholder = { Text("com.Slack or Slack") },
                        singleLine = true,
                        shape = AgyntShapes.compactRow,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val clean = addWatchedAppInput.trim()
                        if (clean.isNotEmpty() && notificationApps.none { it.equals(clean, ignoreCase = true) }) {
                            notificationAppsRaw = (notificationApps + clean).joinToString("\n")
                        }
                        showAddWatchedAppDialog = false
                    },
                    enabled = addWatchedAppInput.trim().isNotEmpty(),
                ) {
                    Text("Add", color = colors.signalSky)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddWatchedAppDialog = false }) {
                    Text("Cancel", color = colors.inkSecondary)
                }
            },
        )
    }

    if (showDiscardDialog) {
        DiscardChangesDialog(
            onKeepEditing = { showDiscardDialog = false },
            onDiscard = {
                showDiscardDialog = false
                onDismiss()
            },
        )
    }

    if (showTimePicker) {
        val timePickerState = rememberTimePickerState(
            initialHour = selectedHour,
            initialMinute = selectedMinute,
            is24Hour = true,
        )
        AlertDialog(
            onDismissRequest = { showTimePicker = false },
            containerColor = colors.stratumRaised,
            title = { Text("Select run time", color = colors.inkPrimary) },
            text = { TimePicker(state = timePickerState) },
            confirmButton = {
                TextButton(
                    onClick = {
                        selectedHour = timePickerState.hour
                        selectedMinute = timePickerState.minute
                        if (frequency == ScheduleFrequencyTab.ONE_SHOT) {
                            val currentDate = ZonedDateTime
                                .ofInstant(Instant.ofEpochMilli(oneShotEpochMs), effectiveZone)
                                .toLocalDate()
                            oneShotEpochMs = ZonedDateTime
                                .of(currentDate, LocalTime.of(timePickerState.hour, timePickerState.minute), effectiveZone)
                                .toInstant()
                                .toEpochMilli()
                        }
                        showTimePicker = false
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_ok), color = colors.signalSky)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showTimePicker = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_cancel), color = colors.inkSecondary)
                }
            },
        )
    }

    if (showDatePicker) {
        val currentDate = ZonedDateTime.ofInstant(Instant.ofEpochMilli(oneShotEpochMs), effectiveZone).toLocalDate()
        val initialUtcMillis = currentDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val datePickerState = rememberDatePickerState(initialSelectedDateMillis = initialUtcMillis)
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        val pickedUtcMs = datePickerState.selectedDateMillis
                        if (pickedUtcMs != null) {
                            val pickedDate = Instant.ofEpochMilli(pickedUtcMs).atZone(ZoneOffset.UTC).toLocalDate()
                            val currentTime = ZonedDateTime
                                .ofInstant(Instant.ofEpochMilli(oneShotEpochMs), effectiveZone)
                                .toLocalTime()
                            oneShotEpochMs = ZonedDateTime.of(pickedDate, currentTime, effectiveZone)
                                .toInstant()
                                .toEpochMilli()
                        }
                        showDatePicker = false
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_ok), color = colors.signalSky)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showDatePicker = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_cancel), color = colors.inkSecondary)
                }
            },
        ) {
            DatePicker(state = datePickerState)
        }
    }

    if (showTimezonePicker) {
        var tzQuery by remember { mutableStateOf("") }
        val allZones = remember { ZoneId.getAvailableZoneIds().sorted() }
        val filteredZones = remember(tzQuery, allZones) {
            val q = tzQuery.trim()
            if (q.isEmpty()) {
                val common = listOf(
                    "UTC",
                    "America/New_York",
                    "America/Chicago",
                    "America/Denver",
                    "America/Los_Angeles",
                    "Europe/London",
                    "Europe/Berlin",
                    "Europe/Paris",
                    "Asia/Tokyo",
                    "Asia/Singapore",
                    "Australia/Sydney",
                ).filter { it in allZones }
                (common + allZones.filterNot { it in common }).take(80)
            } else {
                allZones.filter { it.contains(q, ignoreCase = true) }.take(80)
            }
        }
        AlertDialog(
            onDismissRequest = { showTimezonePicker = false },
            containerColor = colors.stratumRaised,
            title = { Text("Select timezone", color = colors.inkPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = tzQuery,
                        onValueChange = { tzQuery = it },
                        label = { Text("Search IANA timezone") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 300.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clip(AgyntShapes.compactRow)
                                .background(if (selectedTimezoneId == null) colors.signalSkyDim else colors.stratumBase)
                                .clickable(role = Role.RadioButton) {
                                    selectedTimezoneId = null
                                    showTimezonePicker = false
                                }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Device default (${ZoneId.systemDefault().id})",
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.inkPrimary,
                            )
                        }
                        filteredZones.forEach { zone ->
                            val isSelected = selectedTimezoneId == zone
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clip(AgyntShapes.compactRow)
                                    .background(if (isSelected) colors.signalSkyDim else colors.stratumBase)
                                    .clickable(role = Role.RadioButton) {
                                        selectedTimezoneId = zone
                                        showTimezonePicker = false
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = zone,
                                    style = AgyntTextStyles.monoCode,
                                    color = if (isSelected) colors.signalSky else colors.inkPrimary,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showTimezonePicker = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_cancel), color = colors.inkSecondary)
                }
            },
        )
    }

    if (showRepeatLimitDialog) {
        var unlimited by remember { mutableStateOf(maxRuns == null) }
        var limitText by remember { mutableStateOf((maxRuns ?: 5).toString()) }
        val parsedLimit = limitText.trim().toIntOrNull()
        val limitError = if (!unlimited && (parsedLimit == null || parsedLimit < 1)) {
            "Enter a number of 1 or more."
        } else {
            null
        }
        AlertDialog(
            onDismissRequest = { showRepeatLimitDialog = false },
            containerColor = colors.stratumRaised,
            title = { Text("Repeat limit", color = colors.inkPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    AgyntToggleRow(
                        checked = unlimited,
                        onCheckedChange = { unlimited = it },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Unlimited repeats", color = colors.inkPrimary)
                    }
                    if (!unlimited) {
                        OutlinedTextField(
                            value = limitText,
                            onValueChange = { limitText = it.filter { ch -> ch.isDigit() } },
                            label = { Text("Maximum runs") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            isError = limitError != null,
                            supportingText = limitError?.let { msg -> { Text(msg, color = colors.signalCrimson) } },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (unlimited) {
                            maxRuns = null
                            showRepeatLimitDialog = false
                        } else if (parsedLimit != null && parsedLimit >= 1) {
                            maxRuns = parsedLimit
                            showRepeatLimitDialog = false
                        }
                    },
                    enabled = unlimited || limitError == null,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_ok), color = colors.signalSky)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showRepeatLimitDialog = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_cancel), color = colors.inkSecondary)
                }
            },
        )
    }

    if (showConversationPicker) {
        AlertDialog(
            onDismissRequest = { showConversationPicker = false },
            containerColor = colors.stratumRaised,
            title = { Text("Select target chat", color = colors.inkPrimary) },
            text = {
                if (conversations.isEmpty()) {
                    Text(
                        text = "No conversations available yet. Start a chat first.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.inkSecondary,
                    )
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        conversations.forEach { conv ->
                            val isSelected = deliveryConversationId == conv.conversationId
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clip(AgyntShapes.compactRow)
                                    .background(if (isSelected) colors.signalSkyDim else colors.stratumBase)
                                    .border(
                                        width = 1.dp,
                                        color = if (isSelected) colors.signalSky else colors.hairline,
                                        shape = AgyntShapes.compactRow,
                                    )
                                    .clickable(role = Role.RadioButton) {
                                        deliveryConversationId = conv.conversationId
                                        showConversationPicker = false
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = conv.title.ifBlank { "Untitled chat" },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (isSelected) colors.signalSky else colors.inkPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (conv.preview.isNotBlank()) {
                                    Text(
                                        text = conv.preview,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.inkMuted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { showConversationPicker = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_cancel), color = colors.inkSecondary)
                }
            },
        )
    }
}

internal const val ROUTINE_WEEKDAY_MIN_TARGET_DP = 48

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RoutineWeekdaySelectorRow(
    selectedDays: Set<DayOfWeek>,
    onToggleDay: (DayOfWeek, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        weekdayShortLetters.forEach { (day, letter) ->
            val isSelected = day in selectedDays
            val dayLabel = day.name.lowercase(Locale.US).replaceFirstChar { it.uppercase(Locale.US) }
            Box(
                modifier = Modifier
                    .defaultMinSize(
                        minWidth = ROUTINE_WEEKDAY_MIN_TARGET_DP.dp,
                        minHeight = ROUTINE_WEEKDAY_MIN_TARGET_DP.dp,
                    )
                    .clip(CircleShape)
                    .semantics { contentDescription = dayLabel }
                    .toggleable(
                        value = isSelected,
                        role = Role.Checkbox,
                        onValueChange = { checked -> onToggleDay(day, checked) },
                    )
                    .padding(2.dp)
                    .clip(CircleShape)
                    .background(if (isSelected) colors.signalEmeraldDim else colors.stratumRaised)
                    .border(
                        width = 1.dp,
                        color = if (isSelected) colors.signalEmerald else colors.controlOutline,
                        shape = CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = letter,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (isSelected) colors.signalEmerald else colors.inkSecondary,
                )
            }
        }
    }
}

@Composable
private fun RoutineTargetCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    useMonoSubtitle: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AgyntTheme.colors
    Column(
        modifier = modifier
            .heightIn(min = 68.dp)
            .clip(AgyntShapes.compactRow)
            .background(if (selected) colors.signalSkyDim else colors.stratumRaised)
            .border(
                width = 1.dp,
                color = if (selected) colors.signalSky else colors.hairline,
                shape = AgyntShapes.compactRow,
            )
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(12.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (selected) colors.signalSky else colors.inkSecondary,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected) colors.signalSky else colors.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        Spacer(Modifier.height(2.dp))
        Text(
            text = subtitle,
            style = if (useMonoSubtitle) AgyntTextStyles.monoMicro else MaterialTheme.typography.labelSmall,
            color = colors.inkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 22.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RoutineHistorySheet(
    routine: RoutineRecord,
    runs: List<RoutineRunRecord>,
    onDismiss: () -> Unit,
    onOpenConversation: (String) -> Unit,
) {
    val colors = AgyntTheme.colors
    var expandedRunIds by remember(routine.routineId) { mutableStateOf(setOf<String>()) }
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
                .padding(horizontal = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = routine.title,
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = "Run History · ${runs.size} of 50 max",
                        style = AgyntTextStyles.monoMicro,
                        color = colors.inkSecondary,
                    )
                }
            }

            HorizontalDivider(color = colors.hairline)

            if (runs.isEmpty()) {
                Text(
                    text = "No runs recorded yet. Tap Run now on the routine card to execute it.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inkMuted,
                    modifier = Modifier.padding(vertical = 20.dp),
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 460.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    runs.forEach { run ->
                        val isExpanded = run.runId in expandedRunIds
                        val (badgeBg, badgeFg, statusLabel) = when (run.status) {
                            "ok" -> Triple(colors.signalEmeraldDim, colors.signalEmerald, "ok")
                            "silent" -> Triple(colors.signalSkyDim, colors.signalSky, "silent")
                            "queued_constraints" -> Triple(colors.signalAmberDim, colors.signalAmber, "queued_constraints")
                            "expired_constraints" -> Triple(colors.signalAmberDim, colors.signalAmber, "expired_constraints")
                            "cancelled" -> Triple(colors.signalAmberDim, colors.signalAmber, "cancelled")
                            "skipped_constraints" -> Triple(colors.signalAmberDim, colors.signalAmber, "skipped_constraints")
                            "deferred_quota" -> Triple(colors.signalAmberDim, colors.signalAmber, "deferred_quota")
                            else -> Triple(colors.signalCrimsonDim, colors.signalCrimson, run.status.ifBlank { "error" })
                        }
                        AgyntActionRow(
                            onClick = {
                                expandedRunIds = if (isExpanded) {
                                    expandedRunIds - run.runId
                                } else {
                                    expandedRunIds + run.runId
                                }
                            },
                            stateDescription = agyntExpandedStateDescription(isExpanded),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(AgyntShapes.compactRow)
                                .background(colors.stratumRaised)
                                .border(1.dp, colors.hairline, AgyntShapes.compactRow),
                            contentPadding = PaddingValues(12.dp),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .clip(AgyntShapes.pill)
                                                .background(badgeBg)
                                                .padding(horizontal = 8.dp, vertical = 2.dp),
                                        ) {
                                            Text(
                                                text = statusLabel,
                                                style = AgyntTextStyles.monoMicro,
                                                color = badgeFg,
                                            )
                                        }
                                        Text(
                                            text = formatRunTimestamp(run.runAt),
                                            style = AgyntTextStyles.monoMicro,
                                            color = colors.inkMuted,
                                        )
                                    }
                                    Icon(
                                        imageVector = if (isExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                        contentDescription = null,
                                        tint = colors.inkMuted,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                Text(
                                    text = run.summary.ifBlank { "No summary recorded." },
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (run.status == "error") colors.signalCrimson else colors.inkSecondary,
                                    maxLines = if (isExpanded) Int.MAX_VALUE else 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (!run.conversationId.isNullOrBlank()) {
                                    TextButton(
                                        onClick = { onOpenConversation(run.conversationId) },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                            contentDescription = null,
                                            tint = colors.signalSky,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text("Open conversation", color = colors.signalSky)
                                    }
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}
