package us.snakepit.agynt.ui.controllers

import android.os.Build
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import us.snakepit.agynt.AgyntApp
import us.snakepit.agynt.BuildConfig
import us.snakepit.agynt.acp.SessionUiState
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.McpServerRecord
import us.snakepit.agynt.data.McpServerStore
import us.snakepit.agynt.data.McpTransport
import us.snakepit.agynt.data.PermissionRuleRecord
import us.snakepit.agynt.data.PermissionRuleStore
import us.snakepit.agynt.mcp.ManagedMcpServerConfig
import us.snakepit.agynt.mcp.McpConfigRegistrar
import us.snakepit.agynt.mcp.McpConnectionTester
import us.snakepit.agynt.mcp.McpTestResult
import us.snakepit.agynt.mcp.ParsedMcpServer
import us.snakepit.agynt.runtime.BootstrapState
import us.snakepit.agynt.runtime.DoctorReport
import us.snakepit.agynt.runtime.ProotRuntimeManager
import us.snakepit.agynt.runtime.SystemDoctor
import us.snakepit.agynt.security.McpSecretVault
import us.snakepit.agynt.security.StoredMcpSecret
import us.snakepit.agynt.ui.McpServerDraft
import java.util.UUID

/**
 * Coordinates external MCP server configuration/testing, phone-tool permission rule
 * revocation, System Doctor diagnostics, storage metrics, and local runtime maintenance.
 */
class McpAndDiagnosticsCoordinator(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mcpServerStore: McpServerStore,
    mcpSecretVault: McpSecretVault? = null,
    private val permissionRuleStore: PermissionRuleStore,
    private val mcpConnectionTester: McpConnectionTester,
    private val runtimeManager: ProotRuntimeManager,
    systemDoctor: SystemDoctor? = null,
    private val awaitMcpInit: suspend () -> Unit,
    private val syncMcpConfig: (removedNames: Set<String>) -> Unit,
    private val isRuntimeAwake: () -> Boolean,
    private val disconnectLocalRuntime: suspend () -> Unit,
    private val sessionStateProvider: () -> SessionUiState,
    private val bootstrapStateProvider: () -> BootstrapState,
    private val bootstrapLogsProvider: () -> List<String>,
    private val emitNotice: (NoticeScope, String, NoticeSeverity?) -> Unit,
    private val mcpSecretVaultProvider: () -> McpSecretVault = {
        requireNotNull(mcpSecretVault) { "mcpSecretVault or mcpSecretVaultProvider must be provided" }
    },
    private val systemDoctorProvider: () -> SystemDoctor = {
        requireNotNull(systemDoctor) { "systemDoctor or systemDoctorProvider must be provided" }
    },
) {
    private val mcpSecretVault: McpSecretVault
        get() = mcpSecretVaultProvider()

    private val systemDoctor: SystemDoctor
        get() = systemDoctorProvider()
    private val _permissionRules = MutableStateFlow<List<PermissionRuleRecord>>(emptyList())
    val permissionRules: StateFlow<List<PermissionRuleRecord>> = _permissionRules.asStateFlow()

    private val _mcpServers = MutableStateFlow<List<McpServerRecord>>(emptyList())
    val mcpServers: StateFlow<List<McpServerRecord>> = _mcpServers.asStateFlow()

    private val _mcpConfigDirty = MutableStateFlow(false)
    val mcpConfigDirty: StateFlow<Boolean> = _mcpConfigDirty.asStateFlow()

    private val _mcpTestInProgress = MutableStateFlow(false)
    val mcpTestInProgress: StateFlow<Boolean> = _mcpTestInProgress.asStateFlow()

    private val _mcpTestResult = MutableStateFlow<McpTestResult?>(null)
    val mcpTestResult: StateFlow<McpTestResult?> = _mcpTestResult.asStateFlow()

    private val _doctorReport = MutableStateFlow<DoctorReport?>(null)
    val doctorReport: StateFlow<DoctorReport?> = _doctorReport.asStateFlow()

    private val _doctorRunning = MutableStateFlow(false)
    val doctorRunning: StateFlow<Boolean> = _doctorRunning.asStateFlow()

    private val _updatingAgyCli = MutableStateFlow(false)
    val updatingAgyCli: StateFlow<Boolean> = _updatingAgyCli.asStateFlow()

    private val _pruningBackups = MutableStateFlow(false)
    val pruningBackups: StateFlow<Boolean> = _pruningBackups.asStateFlow()

    private val _compactingConversations = MutableStateFlow(false)
    val compactingConversations: StateFlow<Boolean> = _compactingConversations.asStateFlow()

    private var doctorJob: Job? = null
    private var storageRefreshJob: Job? = null

    fun setMcpConfigDirty(dirty: Boolean) {
        _mcpConfigDirty.value = dirty
    }

    fun refreshMcpServersSync() {
        _mcpServers.value = mcpServerStore.listServers()
    }

    fun refreshPermissionRulesSync() {
        _permissionRules.value = permissionRuleStore.listRules(AgyntApp.MCP_RULE_SCOPE)
    }

    fun revokePermissionRule(ruleId: String) {
        scope.launch(ioDispatcher) {
            permissionRuleStore.deleteRule(ruleId)
            refreshPermissionRulesSync()
            emitNotice(NoticeScope.MIND, "Permission rule revoked.", NoticeSeverity.SUCCESS)
        }
    }

    fun sleepRuntimeNow() {
        scope.launch {
            disconnectLocalRuntime()
            _mcpConfigDirty.value = false
            emitNotice(NoticeScope.MIND, "Local runtime put to sleep.", NoticeSeverity.SUCCESS)
        }
    }

    fun reloadRuntimeForMcp() {
        scope.launch {
            disconnectLocalRuntime()
            _mcpConfigDirty.value = false
            emitNotice(NoticeScope.MIND, "Runtime reloaded. Next turn will apply updated MCP servers.", NoticeSeverity.SUCCESS)
        }
    }

    suspend fun loadMcpServerSecret(serverId: String): StoredMcpSecret = withContext(ioDispatcher) {
        val record = mcpServerStore.getServer(serverId) ?: return@withContext StoredMcpSecret()
        val keyRef = record.vaultKeyRef ?: return@withContext StoredMcpSecret()
        runCatching { mcpSecretVault.loadSecret(keyRef) }.getOrNull() ?: StoredMcpSecret()
    }

    fun saveMcpServer(draft: McpServerDraft) {
        val cleanName = draft.name.trim()
        if (cleanName.isEmpty()) {
            emitNotice(NoticeScope.MIND, "Server name is required.", NoticeSeverity.ERROR)
            return
        }
        if (McpConfigRegistrar.isReservedServerName(cleanName)) {
            emitNotice(NoticeScope.MIND, "'${McpConfigRegistrar.SERVER_NAME}' is reserved for built-in Phone Tools.", NoticeSeverity.ERROR)
            return
        }
        scope.launch(ioDispatcher) {
            runCatching {
                val existing = draft.serverId?.let { mcpServerStore.getServer(it) }
                val conflicting = mcpServerStore.getServerByName(cleanName)
                if (conflicting != null && conflicting.serverId != existing?.serverId) {
                    emitNotice(NoticeScope.MIND, "An MCP server named '$cleanName' already exists.", NoticeSeverity.ERROR)
                    return@runCatching
                }

                val now = ConversationStore.nowIso()
                val serverId = existing?.serverId ?: "mcp_${UUID.randomUUID().toString().take(8)}"
                val vaultKeyRef = existing?.vaultKeyRef ?: "mcp_vault_$serverId"

                val cleanedHeaders = draft.headers
                    .mapKeys { it.key.trim() }
                    .filterKeys { it.isNotEmpty() }
                val cleanedEnv = draft.env
                    .mapKeys { it.key.trim() }
                    .filterKeys { it.isNotEmpty() }
                val cleanBearer = draft.bearerToken.trim().ifEmpty { null }

                val secret = StoredMcpSecret(
                    bearerToken = if (draft.transport == McpTransport.STDIO) null else cleanBearer,
                    headers = if (draft.transport == McpTransport.STDIO) emptyMap() else cleanedHeaders,
                    env = if (draft.transport == McpTransport.STDIO) cleanedEnv else emptyMap(),
                )
                val storedVaultRef = if (secret.isEmpty()) {
                    mcpSecretVault.deleteSecret(vaultKeyRef)
                    null
                } else {
                    mcpSecretVault.storeSecret(vaultKeyRef, secret)
                    vaultKeyRef
                }

                val testResult = draft.lastTestResult
                val resolvedDiscoveredTools = when {
                    testResult != null && testResult.success && testResult.toolCount != null -> testResult.discoveredTools
                    draft.discoveredTools.isNotEmpty() -> draft.discoveredTools
                    else -> existing?.discoveredTools.orEmpty()
                }
                val resolvedToolCount = when {
                    resolvedDiscoveredTools.isNotEmpty() -> resolvedDiscoveredTools.size
                    testResult != null -> testResult.toolCount
                    else -> existing?.toolCount
                }
                val record = McpServerRecord(
                    serverId = serverId,
                    name = cleanName,
                    transport = draft.transport,
                    endpointUrl = if (draft.transport == McpTransport.STDIO) null else draft.endpointUrl.trim(),
                    command = if (draft.transport == McpTransport.STDIO) draft.command.trim() else null,
                    args = if (draft.transport == McpTransport.STDIO) draft.args else emptyList(),
                    headerKeys = if (draft.transport == McpTransport.STDIO) emptyList() else cleanedHeaders.keys.toList(),
                    envKeys = if (draft.transport == McpTransport.STDIO) cleanedEnv.keys.toList() else emptyList(),
                    vaultKeyRef = storedVaultRef,
                    enabled = draft.enabled,
                    lastTestStatus = when {
                        testResult != null -> if (testResult.success) McpServerRecord.TEST_STATUS_OK else McpServerRecord.TEST_STATUS_ERROR
                        else -> existing?.lastTestStatus
                    },
                    lastTestMessage = testResult?.message ?: existing?.lastTestMessage,
                    toolCount = resolvedToolCount,
                    discoveredTools = resolvedDiscoveredTools,
                    disabledTools = draft.disabledTools,
                    lastTestedAt = if (testResult != null) now else existing?.lastTestedAt,
                    createdAt = existing?.createdAt ?: now,
                    updatedAt = now,
                )

                val removedNames = if (existing != null && !existing.name.equals(cleanName, ignoreCase = true)) {
                    setOf(existing.name)
                } else {
                    emptySet()
                }
                mcpServerStore.upsertServer(record)
                syncMcpConfig(removedNames)
                refreshMcpServersSync()
                if (isRuntimeAwake()) {
                    _mcpConfigDirty.value = true
                }
                val msg = if (existing == null) "Added MCP server '$cleanName'." else "Updated MCP server '$cleanName'."
                emitNotice(NoticeScope.MIND, msg, NoticeSeverity.SUCCESS)
            }.onFailure { t ->
                emitNotice(NoticeScope.MIND, t.message ?: "Could not save MCP server.", NoticeSeverity.ERROR)
            }
        }
    }

    fun toggleMcpServerEnabled(serverId: String, enabled: Boolean) {
        scope.launch(ioDispatcher) {
            val existing = mcpServerStore.getServer(serverId) ?: return@launch
            mcpServerStore.setEnabled(serverId, enabled)
            syncMcpConfig(emptySet())
            refreshMcpServersSync()
            if (isRuntimeAwake()) {
                _mcpConfigDirty.value = true
            }
            val msg = if (enabled) "Enabled '${existing.name}'." else "Disabled '${existing.name}'."
            emitNotice(NoticeScope.MIND, msg, NoticeSeverity.SUCCESS)
        }
    }

    fun toggleMcpServerTool(serverId: String, toolName: String, enabled: Boolean) {
        val cleanTool = toolName.trim()
        if (cleanTool.isEmpty()) return
        scope.launch(ioDispatcher) {
            val existing = mcpServerStore.getServer(serverId) ?: return@launch
            val updatedDisabled = if (enabled) {
                existing.disabledTools.filterNot { it == cleanTool }
            } else {
                (existing.disabledTools + cleanTool).distinct()
            }
            mcpServerStore.updateDisabledTools(serverId, updatedDisabled)
            syncMcpConfig(emptySet())
            refreshMcpServersSync()
            if (isRuntimeAwake()) {
                _mcpConfigDirty.value = true
            }
        }
    }

    fun setAllMcpServerToolsEnabled(serverId: String, enabled: Boolean) {
        scope.launch(ioDispatcher) {
            val existing = mcpServerStore.getServer(serverId) ?: return@launch
            val updatedDisabled = if (enabled) {
                emptyList()
            } else {
                existing.discoveredTools.map { it.name }.distinct()
            }
            mcpServerStore.updateDisabledTools(serverId, updatedDisabled)
            syncMcpConfig(emptySet())
            refreshMcpServersSync()
            if (isRuntimeAwake()) {
                _mcpConfigDirty.value = true
            }
        }
    }

    fun deleteMcpServer(serverId: String) {
        scope.launch(ioDispatcher) {
            val existing = mcpServerStore.getServer(serverId) ?: return@launch
            existing.vaultKeyRef?.let { mcpSecretVault.deleteSecret(it) }
            mcpServerStore.deleteServer(serverId)
            syncMcpConfig(setOf(existing.name))
            refreshMcpServersSync()
            if (isRuntimeAwake()) {
                _mcpConfigDirty.value = true
            }
            emitNotice(NoticeScope.MIND, "Removed MCP server '${existing.name}'.", NoticeSeverity.SUCCESS)
        }
    }

    fun testMcpServerConnection(draft: McpServerDraft) {
        scope.launch(ioDispatcher) {
            _mcpTestInProgress.value = true
            _mcpTestResult.value = null
            val config = ManagedMcpServerConfig(
                name = draft.name.trim().ifEmpty { "test" },
                transport = draft.transport,
                enabled = true,
                endpointUrl = draft.endpointUrl.trim().ifEmpty { null },
                command = draft.command.trim().ifEmpty { null },
                args = draft.args,
                bearerToken = draft.bearerToken.trim().ifEmpty { null },
                headers = draft.headers,
                env = draft.env,
            )
            val result = mcpConnectionTester.test(config)
            _mcpTestResult.value = result
            _mcpTestInProgress.value = false

            val existingId = draft.serverId
            if (existingId != null && mcpServerStore.getServer(existingId) != null) {
                mcpServerStore.updateTestResult(
                    serverId = existingId,
                    status = if (result.success) McpServerRecord.TEST_STATUS_OK else McpServerRecord.TEST_STATUS_ERROR,
                    message = result.message,
                    toolCount = result.toolCount,
                    discoveredTools = if (result.success && result.toolCount != null) result.discoveredTools else null,
                )
                refreshMcpServersSync()
            }
        }
    }

    fun clearMcpTestResult() {
        _mcpTestResult.value = null
    }

    fun importMcpServers(parsedServers: List<ParsedMcpServer>) {
        if (parsedServers.isEmpty()) return
        scope.launch(ioDispatcher) {
            var importedCount = 0
            val now = ConversationStore.nowIso()
            for (parsed in parsedServers) {
                val cleanName = parsed.name.trim()
                if (cleanName.isEmpty() || McpConfigRegistrar.isReservedServerName(cleanName)) continue
                val existing = mcpServerStore.getServerByName(cleanName)
                val serverId = existing?.serverId ?: "mcp_${UUID.randomUUID().toString().take(8)}"
                val vaultKeyRef = existing?.vaultKeyRef ?: "mcp_vault_$serverId"

                val secret = StoredMcpSecret(
                    bearerToken = if (parsed.transport == McpTransport.STDIO) null else parsed.bearerToken,
                    headers = if (parsed.transport == McpTransport.STDIO) emptyMap() else parsed.headers,
                    env = if (parsed.transport == McpTransport.STDIO) parsed.env else emptyMap(),
                )
                val storedVaultRef = if (secret.isEmpty()) {
                    mcpSecretVault.deleteSecret(vaultKeyRef)
                    null
                } else {
                    mcpSecretVault.storeSecret(vaultKeyRef, secret)
                    vaultKeyRef
                }

                val record = McpServerRecord(
                    serverId = serverId,
                    name = cleanName,
                    transport = parsed.transport,
                    endpointUrl = parsed.endpointUrl,
                    command = parsed.command,
                    args = parsed.args,
                    headerKeys = parsed.headers.keys.toList(),
                    envKeys = parsed.env.keys.toList(),
                    vaultKeyRef = storedVaultRef,
                    enabled = existing?.enabled ?: true,
                    lastTestStatus = existing?.lastTestStatus,
                    lastTestMessage = existing?.lastTestMessage,
                    toolCount = existing?.toolCount,
                    discoveredTools = existing?.discoveredTools.orEmpty(),
                    disabledTools = existing?.disabledTools.orEmpty(),
                    lastTestedAt = existing?.lastTestedAt,
                    createdAt = existing?.createdAt ?: now,
                    updatedAt = now,
                )
                mcpServerStore.upsertServer(record)
                importedCount++
            }
            syncMcpConfig(emptySet())
            refreshMcpServersSync()
            if (importedCount > 0 && isRuntimeAwake()) {
                _mcpConfigDirty.value = true
            }
            emitNotice(
                NoticeScope.MIND,
                "Imported $importedCount MCP server(s) with Keystore-encrypted credentials.",
                NoticeSeverity.SUCCESS,
            )
        }
    }

    fun refreshStorageUsageIfNeeded(force: Boolean = false) {
        if (!force && storageRefreshJob?.isActive == true) return
        if (force) {
            storageRefreshJob?.cancel()
        }
        storageRefreshJob = scope.launch(ioDispatcher) {
            runtimeManager.refreshStorageUsage(force = force)
        }
    }

    fun updateAgyCli() {
        if (_updatingAgyCli.value) return
        _updatingAgyCli.value = true
        scope.launch {
            try {
                emitNotice(NoticeScope.MIND, "Updating Antigravity CLI...", NoticeSeverity.INFO)
                disconnectLocalRuntime()
                val res = runtimeManager.updateAgyCli()
                refreshStorageUsageIfNeeded(force = true)
                val ok = res.exitCode == 0
                emitNotice(
                    NoticeScope.MIND,
                    if (ok) "Antigravity CLI updated." else "Update exited ${res.exitCode}.",
                    if (ok) NoticeSeverity.SUCCESS else NoticeSeverity.ERROR,
                )
            } finally {
                _updatingAgyCli.value = false
            }
        }
    }

    fun pruneOldBackups() {
        if (_pruningBackups.value) return
        _pruningBackups.value = true
        scope.launch {
            try {
                val removed = runtimeManager.pruneOldBackups()
                refreshStorageUsageIfNeeded(force = true)
                emitNotice(NoticeScope.MIND, "Pruned $removed old backup file(s).", NoticeSeverity.SUCCESS)
            } finally {
                _pruningBackups.value = false
            }
        }
    }

    fun runSystemDoctor() {
        if (_doctorRunning.value) return
        doctorJob?.cancel()
        doctorJob = scope.launch {
            _doctorRunning.value = true
            try {
                awaitMcpInit()
                _doctorReport.value = systemDoctor.runChecks()
            } finally {
                _doctorRunning.value = false
            }
        }
    }

    fun buildRedactedDiagnosticsBundle(): String {
        val bState = bootstrapStateProvider()
        val sState = sessionStateProvider()
        val agyVer = (bState as? BootstrapState.Ready)?.agyVersion ?: _doctorReport.value?.agyVersion
        val stateSummary = when (bState) {
            is BootstrapState.Ready -> "Ready (agy ${bState.agyVersion})"
            is BootstrapState.Failed -> "Failed at ${bState.step}: ${bState.message}"
            is BootstrapState.AwaitingConsent -> if (bState.isPartialInstall) "AwaitingConsent (partial)" else "AwaitingConsent (fresh)"
            else -> bState::class.java.simpleName
        }
        return SystemDoctor.buildRedactedBundle(
            report = _doctorReport.value,
            bootstrapStateSummary = stateSummary,
            agyVersion = agyVer,
            acpServerVersion = sState.agyServerVersion,
            stderrTail = sState.stderrTail,
            bootstrapLogs = bootstrapLogsProvider(),
            appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
            deviceSummary = "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT}, ABIs: ${Build.SUPPORTED_ABIS.joinToString()})",
        )
    }

    fun compactConversations() {
        if (_compactingConversations.value) return
        _compactingConversations.value = true
        scope.launch {
            try {
                val res = runCatching { runtimeManager.compactConversations() }
                res.onSuccess {
                    refreshStorageUsageIfNeeded(force = true)
                    val ok = it.exitCode == 0
                    emitNotice(
                        NoticeScope.MIND,
                        if (ok) "Conversations compacted." else "Compaction exited ${it.exitCode}.",
                        if (ok) NoticeSeverity.SUCCESS else NoticeSeverity.ERROR,
                    )
                }.onFailure { err ->
                    emitNotice(NoticeScope.MIND, "Compaction failed: ${err.message ?: "unknown error"}", NoticeSeverity.ERROR)
                }
            } finally {
                _compactingConversations.value = false
            }
        }
    }
}
