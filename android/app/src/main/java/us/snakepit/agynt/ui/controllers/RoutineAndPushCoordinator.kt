package us.snakepit.agynt.ui.controllers

import android.app.Application
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import us.snakepit.agynt.AgyntApp
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.InboxItemRecord
import us.snakepit.agynt.data.PermissionRuleMatcher
import us.snakepit.agynt.data.PermissionRuleStore
import us.snakepit.agynt.data.RoutineRecord
import us.snakepit.agynt.data.RoutineRunRecord
import us.snakepit.agynt.data.RoutineStore
import us.snakepit.agynt.data.StagedActionClaimResult
import us.snakepit.agynt.data.StagedActionRecord
import us.snakepit.agynt.mcp.PhoneToolRegistry
import us.snakepit.agynt.runtime.AgyCliContract
import us.snakepit.agynt.runtime.AgyQuotaParser
import us.snakepit.agynt.runtime.AgyQuotaSnapshot
import us.snakepit.agynt.runtime.ProotRuntimeManager
import us.snakepit.agynt.security.SshKeyVault
import us.snakepit.agynt.service.NtfyPushSubscriber
import us.snakepit.agynt.service.QuotaSyncCoordinator
import us.snakepit.agynt.service.RoutineRunnerService
import us.snakepit.agynt.service.RoutineSchedule
import us.snakepit.agynt.service.RoutineScheduler
import us.snakepit.agynt.service.RoutineTriggerDispatcher
import us.snakepit.agynt.service.UnifiedPushDistributor
import us.snakepit.agynt.service.UnifiedPushManager
import us.snakepit.agynt.ui.PendingUndoAction
import us.snakepit.agynt.ui.RoutineDraft
import us.snakepit.agynt.widget.AgyntWidgets
import java.time.ZoneId
import java.util.UUID

/**
 * Coordinates scheduled routines, Inbox items/unread counts, ntfy/UnifiedPush
 * notifications, and local quota usage refresh.
 */
class RoutineAndPushCoordinator(
    private val app: Application,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val routineStore: RoutineStore,
    private val preferences: AgyntPreferences,
    sshKeyVault: SshKeyVault? = null,
    ntfySubscriber: NtfyPushSubscriber? = null,
    private val runtimeManager: ProotRuntimeManager,
    private val onNavigateToChatConversation: (String) -> Unit,
    private val onStartNewChatWithPrompt: (String) -> Unit,
    private val onWidgetsRefresh: () -> Unit = { AgyntWidgets.refreshAll(app) },
    private val onRoutineScheduleSync: (RoutineRecord, Boolean) -> Unit = { rec, enabled ->
        if (enabled) RoutineScheduler.scheduleRoutine(app, rec) else RoutineScheduler.cancelRoutine(app, rec.routineId)
    },
    private val onRoutineTriggerNow: (String) -> Unit = { routineId -> RoutineRunnerService.triggerNow(app, routineId) },
    private val onRoutineStop: (String) -> Unit = { routineId -> RoutineRunnerService.stopRoutine(app, routineId) },
    private val onPendingUndoAction: (PendingUndoAction) -> Unit = {},
    private val permissionRuleStore: PermissionRuleStore? = null,
    private val phoneToolRegistryProvider: (() -> PhoneToolRegistry)? = null,
    private val onPermissionRulesChanged: () -> Unit = {},
    private val stagedActionClockMs: () -> Long = { System.currentTimeMillis() },
    private val emitNotice: (NoticeScope, String, NoticeSeverity?) -> Unit,
    private val sshKeyVaultProvider: () -> SshKeyVault = {
        requireNotNull(sshKeyVault) { "sshKeyVault or sshKeyVaultProvider must be provided" }
    },
    private val ntfySubscriberProvider: () -> NtfyPushSubscriber = {
        requireNotNull(ntfySubscriber) { "ntfySubscriber or ntfySubscriberProvider must be provided" }
    },
) {
    private val sshKeyVault: SshKeyVault
        get() = sshKeyVaultProvider()

    private val ntfySubscriber: NtfyPushSubscriber
        get() = ntfySubscriberProvider()
    private val _routines = MutableStateFlow<List<RoutineRecord>>(emptyList())
    val routines: StateFlow<List<RoutineRecord>> = _routines.asStateFlow()

    private val _routineRunCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val routineRunCounts: StateFlow<Map<String, Int>> = _routineRunCounts.asStateFlow()

    private val _activeRoutineRuns = MutableStateFlow<List<RoutineRunRecord>>(emptyList())
    val activeRoutineRuns: StateFlow<List<RoutineRunRecord>> = _activeRoutineRuns.asStateFlow()

    @Volatile
    private var activeHistoryRoutineId: String? = null

    private val _runningRoutineIds = MutableStateFlow<Set<String>>(emptySet())
    val runningRoutineIds: StateFlow<Set<String>> = _runningRoutineIds.asStateFlow()

    private val _inboxItems = MutableStateFlow<List<InboxItemRecord>>(emptyList())
    val inboxItems: StateFlow<List<InboxItemRecord>> = _inboxItems.asStateFlow()

    private val _stagedActionsByInboxItem = MutableStateFlow<Map<String, List<StagedActionRecord>>>(emptyMap())
    val stagedActionsByInboxItem: StateFlow<Map<String, List<StagedActionRecord>>> = _stagedActionsByInboxItem.asStateFlow()

    private val _executingStagedActionIds = MutableStateFlow<Set<String>>(emptySet())
    val executingStagedActionIds: StateFlow<Set<String>> = _executingStagedActionIds.asStateFlow()

    private val _unreadInboxCount = MutableStateFlow(0)
    val unreadInboxCount: StateFlow<Int> = _unreadInboxCount.asStateFlow()

    private val _quotaSnapshot = MutableStateFlow<AgyQuotaSnapshot?>(null)
    val quotaSnapshot: StateFlow<AgyQuotaSnapshot?> = _quotaSnapshot.asStateFlow()

    private val _quotaRefreshing = MutableStateFlow(false)
    val quotaRefreshing: StateFlow<Boolean> = _quotaRefreshing.asStateFlow()

    private val _hasNtfyToken = MutableStateFlow(false)
    val hasNtfyToken: StateFlow<Boolean> = _hasNtfyToken.asStateFlow()

    private val _detectedPushDistributor = MutableStateFlow<UnifiedPushDistributor?>(null)
    val detectedPushDistributor: StateFlow<UnifiedPushDistributor?> = _detectedPushDistributor.asStateFlow()

    fun markRoutineFinished(routineId: String) {
        _runningRoutineIds.value = _runningRoutineIds.value - routineId
    }

    fun updateQuotaSnapshot(snapshot: AgyQuotaSnapshot?) {
        _quotaSnapshot.value = snapshot
    }

    fun refreshNtfyTokenStatusSync() {
        _hasNtfyToken.value = runCatching {
            !sshKeyVault.loadKey(AgyntPreferences.NTFY_VAULT_KEY_REF)?.privateKeyPem.isNullOrBlank()
        }.getOrDefault(false)
    }

    fun refreshRoutineDataSync(refreshWidgets: Boolean = true) {
        _routines.value = routineStore.listRoutines()
        _routineRunCounts.value = routineStore.listRoutineRunCounts()
        activeHistoryRoutineId?.let { id ->
            _activeRoutineRuns.value = routineStore.listRoutineRuns(id)
        }
        routineStore.expireStaleStagedActions(nowMs = stagedActionClockMs())
        val items = routineStore.listInboxItems(limit = 50)
        _inboxItems.value = items
        _stagedActionsByInboxItem.value = routineStore.listStagedActionsForInboxItems(items.map { it.itemId })
        _unreadInboxCount.value = routineStore.unreadCount()
        if (refreshWidgets) {
            onWidgetsRefresh()
        }
    }

    fun saveRoutine(
        draft: RoutineDraft,
        noticeScope: NoticeScope = NoticeScope.MIND,
    ) {
        val cleanTitle = draft.title.trim().ifEmpty {
            emitNotice(noticeScope, "Enter a routine title.", NoticeSeverity.ERROR)
            return
        }
        val cleanPrompt = draft.prompt.trim().ifEmpty {
            emitNotice(noticeScope, "Enter instructions for this routine.", NoticeSeverity.ERROR)
            return
        }
        val triggerKind = draft.triggerKind.trim().ifEmpty { RoutineRecord.TRIGGER_KIND_SCHEDULE }
        val cleanSchedule = if (triggerKind == RoutineRecord.TRIGGER_KIND_SCHEDULE) {
            val s = draft.schedule.trim()
            val validationError = RoutineSchedule.validate(s)
            if (validationError != null) {
                emitNotice(noticeScope, validationError, NoticeSeverity.ERROR)
                return
            }
            s
        } else {
            draft.schedule.trim().ifEmpty { "daily@07:30" }
        }
        val cleanTriggerFilter = when (triggerKind) {
            RoutineRecord.TRIGGER_KIND_DEVICE_STATE ->
                draft.triggerFilter.trim().ifEmpty { RoutineRecord.DEVICE_STATE_WIFI_CONNECTED }
            RoutineRecord.TRIGGER_KIND_REMOTE_TASK_FINISHED -> {
                val parsed = RoutineTriggerDispatcher.parseRemoteTaskFilter(draft.triggerFilter)
                RoutineTriggerDispatcher.serializeRemoteTaskFilter(parsed.outcome, parsed.targetFilter)
            }
            RoutineRecord.TRIGGER_KIND_PUSH_ALERT,
            RoutineRecord.TRIGGER_KIND_REMINDER_DUE,
            -> draft.triggerFilter.trim()
            else -> ""
        }
        val cleanConstraintPolicy = if (draft.constraintPolicy == RoutineRecord.CONSTRAINT_POLICY_SKIP_IF_UNMET) {
            RoutineRecord.CONSTRAINT_POLICY_SKIP_IF_UNMET
        } else {
            RoutineRecord.CONSTRAINT_POLICY_WAIT_UNTIL_MET
        }
        val cleanExpiryMinutes = draft.expiryMinutes.coerceIn(15, 24 * 60)
        val cleanCooldownMinutes = draft.cooldownMinutes.coerceIn(1, 24 * 60)
        val cleanProjectId = when (draft.targetMode) {
            ConversationRecord.MODE_PROJECT_SSH -> {
                draft.projectId?.trim()?.takeIf { it.isNotEmpty() } ?: run {
                    emitNotice(noticeScope, "Select a pinned SSH project for remote routines.", NoticeSeverity.ERROR)
                    return
                }
            }
            ConversationRecord.MODE_PROJECT_CLOUD -> {
                draft.projectId?.trim()?.takeIf { it.isNotEmpty() } ?: run {
                    emitNotice(noticeScope, "Select a pinned Cloud Agent project for cloud routines.", NoticeSeverity.ERROR)
                    return
                }
            }
            else -> null
        }
        val cleanPersonaSlug = draft.personaSlug.trim().ifEmpty { us.snakepit.agynt.data.BuiltinPersonas.SLUG_AGYNT }
        val cleanTimezoneId = draft.timezoneId?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanTimezoneId != null && runCatching { ZoneId.of(cleanTimezoneId) }.isFailure) {
            emitNotice(noticeScope, "Invalid IANA timezone \"$cleanTimezoneId\".", NoticeSeverity.ERROR)
            return
        }
        val cleanMaxRuns = draft.maxRuns
        if (cleanMaxRuns != null && cleanMaxRuns < 1) {
            emitNotice(noticeScope, "Repeat limit must be at least 1.", NoticeSeverity.ERROR)
            return
        }
        val cleanDeliveryTarget = when (draft.deliveryTarget) {
            RoutineRecord.DELIVERY_INBOX_NOTIFY,
            RoutineRecord.DELIVERY_INBOX_SILENT,
            RoutineRecord.DELIVERY_CONVERSATION,
            RoutineRecord.DELIVERY_HISTORY_ONLY,
            -> draft.deliveryTarget
            else -> RoutineRecord.DELIVERY_INBOX_NOTIFY
        }
        val cleanDeliveryConversationId = if (cleanDeliveryTarget == RoutineRecord.DELIVERY_CONVERSATION) {
            draft.deliveryConversationId?.trim()?.takeIf { it.isNotEmpty() } ?: run {
                emitNotice(noticeScope, "Select a target chat for \"Append to chat\" delivery.", NoticeSeverity.ERROR)
                return
            }
        } else {
            null
        }
        scope.launch(ioDispatcher) {
            runCatching {
                val existing = draft.routineId?.let { routineStore.getRoutine(it) }
                val rec = RoutineRecord(
                    routineId = existing?.routineId ?: "rt_${UUID.randomUUID().toString().take(8)}",
                    title = cleanTitle,
                    prompt = cleanPrompt,
                    targetMode = draft.targetMode,
                    projectId = cleanProjectId,
                    personaSlug = cleanPersonaSlug,
                    cronOrSchedule = cleanSchedule,
                    enabled = existing?.enabled ?: true,
                    requireWifi = draft.requireWifi,
                    requireCharging = draft.requireCharging,
                    silentUnlessNotable = draft.silentUnlessNotable,
                    skillSlugs = draft.skillSlugs
                        .map { it.trim().removePrefix("/") }
                        .filter { it.isNotEmpty() }
                        .distinct()
                        .take(RoutineStore.MAX_ROUTINE_SKILLS),
                    quotaPolicy = if (draft.protectQuota) {
                        RoutineRecord.QUOTA_POLICY_DEFER_CRITICAL
                    } else {
                        RoutineRecord.QUOTA_POLICY_ALWAYS_RUN
                    },
                    deferredUntilIso = existing?.deferredUntilIso,
                    lastRunAt = existing?.lastRunAt,
                    lastStatus = existing?.lastStatus,
                    lastSummary = existing?.lastSummary,
                    lastConversationId = existing?.lastConversationId,
                    createdAt = existing?.createdAt ?: ConversationStore.nowIso(),
                    triggerKind = triggerKind,
                    triggerFilter = cleanTriggerFilter,
                    constraintPolicy = cleanConstraintPolicy,
                    expiryMinutes = cleanExpiryMinutes,
                    cooldownMinutes = cleanCooldownMinutes,
                    queuedConstraintsUntilIso = existing?.queuedConstraintsUntilIso,
                    lastEventTriggeredAtMs = existing?.lastEventTriggeredAtMs,
                    timezoneId = cleanTimezoneId,
                    maxRuns = cleanMaxRuns,
                    completedRuns = existing?.completedRuns ?: 0,
                    deliveryTarget = cleanDeliveryTarget,
                    deliveryConversationId = cleanDeliveryConversationId,
                )
                routineStore.upsertRoutine(rec)
                onRoutineScheduleSync(rec, rec.enabled)
                refreshRoutineDataSync()
                val msg = when {
                    existing != null -> "Updated \"$cleanTitle\"."
                    triggerKind == RoutineRecord.TRIGGER_KIND_SCHEDULE -> "Scheduled \"$cleanTitle\"."
                    else -> "Saved \"$cleanTitle\"."
                }
                emitNotice(noticeScope, msg, NoticeSeverity.SUCCESS)
            }.onFailure { t ->
                emitNotice(noticeScope, t.message ?: "Could not save routine.", NoticeSeverity.ERROR)
            }
        }
    }

    fun loadRoutineRuns(routineId: String) {
        if (activeHistoryRoutineId != routineId) {
            _activeRoutineRuns.value = emptyList()
        }
        activeHistoryRoutineId = routineId
        scope.launch(ioDispatcher) {
            val runs = routineStore.listRoutineRuns(routineId)
            if (activeHistoryRoutineId == routineId) {
                _activeRoutineRuns.value = runs
            }
        }
    }

    fun clearRoutineRunsHistory() {
        activeHistoryRoutineId = null
        _activeRoutineRuns.value = emptyList()
    }

    fun toggleRoutineEnabled(routineId: String, enabled: Boolean) {
        scope.launch(ioDispatcher) {
            routineStore.setRoutineEnabled(routineId, enabled)
            val rec = routineStore.getRoutine(routineId)
            if (rec != null) {
                onRoutineScheduleSync(rec, enabled)
            }
            refreshRoutineDataSync()
        }
    }

    fun deleteRoutine(routineId: String) {
        scope.launch(ioDispatcher) {
            val existing = routineStore.getRoutine(routineId)
            onRoutineStop(routineId)
            _runningRoutineIds.value = _runningRoutineIds.value - routineId
            RoutineScheduler.cancelRoutine(app, routineId)
            val deleted = routineStore.deleteRoutine(routineId)
            refreshRoutineDataSync()
            if (deleted && existing != null) {
                onPendingUndoAction(PendingUndoAction.Routine(existing))
            }
        }
    }

    fun restoreDeletedRoutine(record: RoutineRecord) {
        routineStore.upsertRoutine(record)
        if (record.enabled) {
            onRoutineScheduleSync(record, true)
        }
        refreshRoutineDataSync()
        emitNotice(NoticeScope.MIND, "Restored ${record.title}", NoticeSeverity.SUCCESS)
    }

    fun runRoutineNow(routineId: String) {
        _runningRoutineIds.value = _runningRoutineIds.value + routineId
        val title = _routines.value.firstOrNull { it.routineId == routineId }?.title ?: "Routine"
        onRoutineTriggerNow(routineId)
        emitNotice(NoticeScope.MIND, "Running \"$title\" in background...", NoticeSeverity.INFO)
    }

    fun stopRoutine(routineId: String) {
        val title = _routines.value.firstOrNull { it.routineId == routineId }?.title ?: "Routine"
        _runningRoutineIds.value = _runningRoutineIds.value - routineId
        onRoutineStop(routineId)
        emitNotice(NoticeScope.MIND, "Stopping \"$title\"...", NoticeSeverity.INFO)
    }

    fun markInboxRead(itemId: String) {
        scope.launch(ioDispatcher) {
            routineStore.markInboxRead(itemId)
            refreshRoutineDataSync()
        }
    }

    fun approveStagedAction(actionId: String, saveScopedRule: Boolean = false) {
        scope.launch(ioDispatcher) {
            val nowMs = stagedActionClockMs()
            val claim = routineStore.claimStagedActionForExecution(actionId, nowMs = nowMs)
            val record = when (claim) {
                is StagedActionClaimResult.Claimed -> claim.record
                is StagedActionClaimResult.Expired -> {
                    refreshRoutineDataSync(refreshWidgets = false)
                    emitNotice(NoticeScope.MIND, "Action expired and cannot be executed.", NoticeSeverity.WARNING)
                    return@launch
                }
                is StagedActionClaimResult.AlreadyResolved -> {
                    refreshRoutineDataSync(refreshWidgets = false)
                    emitNotice(
                        NoticeScope.MIND,
                        "Action already ${claim.record.status}.",
                        NoticeSeverity.INFO,
                    )
                    return@launch
                }
                StagedActionClaimResult.NotFound -> {
                    refreshRoutineDataSync(refreshWidgets = false)
                    emitNotice(NoticeScope.MIND, "Staged action not found.", NoticeSeverity.ERROR)
                    return@launch
                }
            }

            _executingStagedActionIds.value = _executingStagedActionIds.value + actionId
            refreshRoutineDataSync(refreshWidgets = false)
            try {
                val registry = phoneToolRegistryProvider?.invoke()
                    ?: throw IllegalStateException("Phone tool registry is unavailable.")
                val argsObj: JsonObject = runCatching {
                    Json.parseToJsonElement(record.rawArgsJson).jsonObject
                }.getOrElse {
                    routineStore.completeStagedActionExecution(
                        actionId = actionId,
                        success = false,
                        resultMessage = "Invalid serialized tool arguments.",
                    )
                    refreshRoutineDataSync(refreshWidgets = false)
                    emitNotice(NoticeScope.MIND, "Could not run ${record.headline}: invalid arguments.", NoticeSeverity.ERROR)
                    return@launch
                }

                val toolResult = registry.callTool(
                    name = record.toolName,
                    args = argsObj,
                    preApproved = true,
                )
                routineStore.completeStagedActionExecution(
                    actionId = actionId,
                    success = !toolResult.isError,
                    resultMessage = toolResult.text.take(400),
                )

                var ruleSaved = false
                if (!toolResult.isError && saveScopedRule && record.allowSavedRule) {
                    val matcher = record.matcherJson
                        ?.takeIf { PermissionRuleMatcher.isScopedMatcher(it) }
                        ?: PermissionRuleMatcher.extractMatcherJson(record.toolName, record.rawArgsJson)
                    val ruleStore = permissionRuleStore
                    if (ruleStore != null && !matcher.isNullOrBlank()) {
                        runCatching {
                            ruleStore.upsertScopedAllowRule(
                                scope = AgyntApp.MCP_RULE_SCOPE,
                                toolName = record.toolName,
                                matcherJson = matcher,
                            )
                            onPermissionRulesChanged()
                            ruleSaved = true
                        }
                    }
                }

                refreshRoutineDataSync()
                if (toolResult.isError) {
                    emitNotice(
                        NoticeScope.MIND,
                        "${record.headline} failed: ${toolResult.text.take(160)}",
                        NoticeSeverity.ERROR,
                    )
                } else if (ruleSaved) {
                    emitNotice(
                        NoticeScope.MIND,
                        "Executed ${record.headline} and saved scoped allow rule.",
                        NoticeSeverity.SUCCESS,
                    )
                } else {
                    emitNotice(
                        NoticeScope.MIND,
                        "Executed ${record.headline}.",
                        NoticeSeverity.SUCCESS,
                    )
                }
            } catch (t: Throwable) {
                val err = t.message ?: t::class.java.simpleName
                routineStore.completeStagedActionExecution(
                    actionId = actionId,
                    success = false,
                    resultMessage = err.take(400),
                )
                refreshRoutineDataSync(refreshWidgets = false)
                emitNotice(NoticeScope.MIND, "${record.headline} failed: $err", NoticeSeverity.ERROR)
            } finally {
                _executingStagedActionIds.value = _executingStagedActionIds.value - actionId
            }
        }
    }

    fun dismissStagedAction(actionId: String) {
        scope.launch(ioDispatcher) {
            val dismissed = routineStore.dismissStagedAction(actionId)
            refreshRoutineDataSync(refreshWidgets = false)
            if (dismissed) {
                emitNotice(NoticeScope.MIND, "Proposal dismissed.", NoticeSeverity.INFO)
            }
        }
    }

    fun markAllInboxRead() {
        scope.launch(ioDispatcher) {
            routineStore.markAllInboxRead()
            refreshRoutineDataSync()
        }
    }

    fun deleteInboxItem(itemId: String) {
        scope.launch(ioDispatcher) {
            val existing = routineStore.getInboxItem(itemId)
            val deleted = routineStore.deleteInboxItem(itemId)
            refreshRoutineDataSync()
            if (deleted && existing != null) {
                onPendingUndoAction(PendingUndoAction.InboxItem(existing))
            }
        }
    }

    fun restoreDeletedInboxItem(record: InboxItemRecord) {
        routineStore.addInboxItem(record)
        refreshRoutineDataSync()
        emitNotice(NoticeScope.MIND, "Restored ${record.title}", NoticeSeverity.SUCCESS)
    }

    fun openInboxItem(item: InboxItemRecord) {
        scope.launch(ioDispatcher) {
            routineStore.markInboxRead(item.itemId)
            refreshRoutineDataSync()
        }
        if (!item.conversationId.isNullOrBlank()) {
            onNavigateToChatConversation(item.conversationId)
        } else {
            onStartNewChatWithPrompt("Follow up on this alert:\n\n**${item.title}**\n${item.summaryMarkdown}")
        }
    }

    fun saveNtfyConfig(enabled: Boolean, serverUrl: String, topic: String, bearerToken: String?) {
        scope.launch(ioDispatcher) {
            preferences.setNtfyConfig(enabled, serverUrl, topic)
            val forgotToken = bearerToken != null && bearerToken.trim().isEmpty()
            if (bearerToken != null) {
                val trimmed = bearerToken.trim()
                if (trimmed.isNotEmpty()) {
                    sshKeyVault.storeKey(AgyntPreferences.NTFY_VAULT_KEY_REF, trimmed)
                } else {
                    sshKeyVault.deleteKey(AgyntPreferences.NTFY_VAULT_KEY_REF)
                }
            }
            refreshNtfyTokenStatusSync()
            ntfySubscriber.syncWithPreferences()
            val msg = when {
                forgotToken -> "Forgot saved ntfy token."
                enabled -> "ntfy push alerts updated."
                else -> "ntfy push alerts disabled."
            }
            emitNotice(NoticeScope.MIND, msg, NoticeSeverity.SUCCESS)
        }
    }

    fun sendTestNtfyAlert() {
        scope.launch {
            val res = ntfySubscriber.sendTestAlert()
            res.onSuccess { msg ->
                emitNotice(NoticeScope.MIND, msg, NoticeSeverity.SUCCESS)
            }.onFailure { err ->
                emitNotice(NoticeScope.MIND, err.message ?: "Test alert failed.", NoticeSeverity.ERROR)
            }
        }
    }

    fun refreshPushDistributor() {
        scope.launch(ioDispatcher) {
            refreshPushDistributorSync()
        }
    }

    fun refreshPushDistributorSync() {
        _detectedPushDistributor.value = runCatching {
            UnifiedPushManager.detectDistributors(app).firstOrNull()
        }.getOrNull()
    }

    fun autoConfigureWithNtfy() {
        scope.launch(ioDispatcher) {
            val distributor = runCatching {
                UnifiedPushManager.detectDistributors(app).firstOrNull()
            }.getOrNull()
            _detectedPushDistributor.value = distributor
            if (distributor == null) {
                emitNotice(NoticeScope.MIND, "No ntfy or UnifiedPush app detected on this device.", NoticeSeverity.WARNING)
                return@launch
            }
            UnifiedPushManager.register(app, distributor.packageName, preferences)
            emitNotice(NoticeScope.MIND, "Requesting push topic from ${distributor.label}...", NoticeSeverity.INFO)
        }
    }

    fun disconnectUnifiedPush() {
        scope.launch(ioDispatcher) {
            UnifiedPushManager.unregister(app, preferences, dismissAutoConfig = true)
            ntfySubscriber.syncWithPreferences()
            emitNotice(NoticeScope.MIND, "Disconnected from UnifiedPush.", NoticeSeverity.SUCCESS)
        }
    }

    fun refreshQuotaUsage() {
        if (_quotaRefreshing.value) return
        _quotaRefreshing.value = true
        scope.launch(ioDispatcher) {
            try {
                val agyntApp = app as? AgyntApp
                if (agyntApp != null) {
                    val outcome = QuotaSyncCoordinator.refreshIfEligible(agyntApp, force = true)
                    if (outcome.snapshot != null) {
                        _quotaSnapshot.value = outcome.snapshot
                        onWidgetsRefresh()
                        emitNotice(NoticeScope.MIND, "Quota refreshed.", NoticeSeverity.SUCCESS)
                    } else {
                        emitNotice(
                            NoticeScope.MIND,
                            outcome.errorMessage ?: "Could not read quota usage.",
                            NoticeSeverity.ERROR,
                        )
                    }
                } else {
                    val res = runtimeManager.runProotOneShot(
                        command = listOf(AgyCliContract.GUEST_AGY_BIN, "usage", "--json"),
                        guestCwd = AgyCliContract.GUEST_WORKSPACE,
                        timeoutMs = 25_000L,
                    )
                    val nowIso = ConversationStore.nowIso()
                    val parsed = if (res.exitCode == 0) AgyQuotaParser.parse(res.stdout, nowIso) else null
                    if (parsed != null) {
                        preferences.saveQuotaSnapshot(res.stdout, nowIso)
                        _quotaSnapshot.value = parsed
                        onWidgetsRefresh()
                        emitNotice(NoticeScope.MIND, "Quota refreshed.", NoticeSeverity.SUCCESS)
                    } else {
                        val err = res.stderr.trim().take(160).ifBlank { "Could not read quota usage." }
                        emitNotice(NoticeScope.MIND, err, NoticeSeverity.ERROR)
                    }
                }
            } catch (t: Throwable) {
                emitNotice(NoticeScope.MIND, t.message ?: "Quota refresh failed.", NoticeSeverity.ERROR)
            } finally {
                _quotaRefreshing.value = false
            }
        }
    }
}
