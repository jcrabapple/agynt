package us.snakepit.agynt.ui.controllers

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import us.snakepit.agynt.acp.ChatErrorMapper
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.PinnedProjectRecord
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.data.RemoteHostStore
import us.snakepit.agynt.security.GeneratedSshKeypair
import us.snakepit.agynt.security.SshKeyVault
import us.snakepit.agynt.ssh.MissingSshCredentialsException
import us.snakepit.agynt.ssh.ProbeLegState
import us.snakepit.agynt.ssh.RemoteAttachMode
import us.snakepit.agynt.ssh.RemoteDirEntry
import us.snakepit.agynt.ssh.RemoteWorkspaceFileCache
import us.snakepit.agynt.ssh.SshAuthConfig
import us.snakepit.agynt.ssh.SshClientManager
import us.snakepit.agynt.ssh.SshProbeProgress
import us.snakepit.agynt.ssh.SshProbeResult
import us.snakepit.agynt.ui.DiffParser
import us.snakepit.agynt.ui.DiffUiState
import us.snakepit.agynt.ui.HostDraftRequest
import us.snakepit.agynt.ui.RemoteFilesFetchOutcome
import java.util.UUID

/**
 * Coordinates SSH host onboarding/TOFU verification, probe latency tracking,
 * SFTP folder browsing, pinned workspaces, remote git diffs, and `@file` lookups.
 */
class HostProjectsCoordinator(
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val sshClient: SshClientManager,
    private val remoteHostStore: RemoteHostStore,
    sshKeyVault: SshKeyVault? = null,
    private val remoteDiffFetcher: suspend (RemoteHostRecord, SshAuthConfig, String) -> String,
    private val remoteStageFile: suspend (RemoteHostRecord, SshAuthConfig, String, String) -> Unit = { host, auth, workspace, path ->
        sshClient.stageFile(host, auth, workspace, path)
    },
    private val remoteUnstageFile: suspend (RemoteHostRecord, SshAuthConfig, String, String) -> Unit = { host, auth, workspace, path ->
        sshClient.unstageFile(host, auth, workspace, path)
    },
    private val remoteRevertFile: suspend (RemoteHostRecord, SshAuthConfig, String, String) -> Unit = { host, auth, workspace, path ->
        sshClient.revertFile(host, auth, workspace, path)
    },
    private val activeHostIdProvider: () -> String?,
    private val activeWorkspaceProvider: () -> String?,
    private val onStartHostChat: (RemoteHostRecord, String, RemoteAttachMode, String?) -> Unit,
    private val onHostMemoryDefaultChanged: (hostId: String, enabled: Boolean) -> Unit,
    private val emitNotice: (NoticeScope, String, NoticeSeverity?) -> Unit,
    private val sshKeyVaultProvider: () -> SshKeyVault = {
        requireNotNull(sshKeyVault) { "sshKeyVault or sshKeyVaultProvider must be provided" }
    },
) {
    private val sshKeyVault: SshKeyVault
        get() = sshKeyVaultProvider()
    private val _remoteHosts = MutableStateFlow<List<RemoteHostRecord>>(emptyList())
    val remoteHosts: StateFlow<List<RemoteHostRecord>> = _remoteHosts.asStateFlow()

    private val _pinnedProjects = MutableStateFlow<List<PinnedProjectRecord>>(emptyList())
    val pinnedProjects: StateFlow<List<PinnedProjectRecord>> = _pinnedProjects.asStateFlow()

    private val _hostLatenciesMs = MutableStateFlow<Map<String, Long>>(emptyMap())
    val hostLatenciesMs: StateFlow<Map<String, Long>> = _hostLatenciesMs.asStateFlow()

    private val _probeInProgress = MutableStateFlow(false)
    val probeInProgress: StateFlow<Boolean> = _probeInProgress.asStateFlow()

    private val _probeProgress = MutableStateFlow(SshProbeProgress())
    val probeProgress: StateFlow<SshProbeProgress> = _probeProgress.asStateFlow()

    private val _lastProbeResult = MutableStateFlow<SshProbeResult?>(null)
    val lastProbeResult: StateFlow<SshProbeResult?> = _lastProbeResult.asStateFlow()

    private val _pendingTofuFingerprint = MutableStateFlow<Pair<String, String>?>(null)
    val pendingTofuFingerprint: StateFlow<Pair<String, String>?> = _pendingTofuFingerprint.asStateFlow()

    private val _pendingHostDraft = MutableStateFlow<HostDraftRequest?>(null)
    val pendingHostDraft: StateFlow<HostDraftRequest?> = _pendingHostDraft.asStateFlow()

    private val _generatedHostKeypair = MutableStateFlow<GeneratedSshKeypair?>(null)
    val generatedHostKeypair: StateFlow<GeneratedSshKeypair?> = _generatedHostKeypair.asStateFlow()

    private val _browsingHost = MutableStateFlow<RemoteHostRecord?>(null)
    val browsingHost: StateFlow<RemoteHostRecord?> = _browsingHost.asStateFlow()

    private val _browsingPath = MutableStateFlow("~")
    val browsingPath: StateFlow<String> = _browsingPath.asStateFlow()

    private val _browsingEntries = MutableStateFlow<List<RemoteDirEntry>>(emptyList())
    val browsingEntries: StateFlow<List<RemoteDirEntry>> = _browsingEntries.asStateFlow()

    private val _browsingLoading = MutableStateFlow(false)
    val browsingLoading: StateFlow<Boolean> = _browsingLoading.asStateFlow()

    private val _browsingError = MutableStateFlow<String?>(null)
    val browsingError: StateFlow<String?> = _browsingError.asStateFlow()

    private val _remoteDiffState = MutableStateFlow(DiffUiState())
    val remoteDiffState: StateFlow<DiffUiState> = _remoteDiffState.asStateFlow()

    private val _remoteDiffActionBusyPath = MutableStateFlow<String?>(null)
    val remoteDiffActionBusyPath: StateFlow<String?> = _remoteDiffActionBusyPath.asStateFlow()

    private val _remoteFiles = MutableStateFlow<List<String>>(emptyList())
    val remoteFiles: StateFlow<List<String>> = _remoteFiles.asStateFlow()

    private val _remoteFilesLoading = MutableStateFlow(false)
    val remoteFilesLoading: StateFlow<Boolean> = _remoteFilesLoading.asStateFlow()

    private val _remoteFilesError = MutableStateFlow<String?>(null)
    val remoteFilesError: StateFlow<String?> = _remoteFilesError.asStateFlow()

    private var navigateFolderJob: Job? = null
    private var remoteDiffJob: Job? = null

    private val remoteFilesCacheController = RemoteWorkspaceFileCache(
        scope = scope,
        fetchAllFiles = { hostId, workspace ->
            val host = withContext(ioDispatcher) { remoteHostStore.getHost(hostId) }
                ?: throw MissingSshCredentialsException("Host or SSH key unavailable.")
            sshClient.listWorkspaceFiles(
                host = host,
                authProvider = { loadAuthForHost(host) },
                workspacePath = workspace,
                query = "",
                maxResults = 400,
            )
        },
        onState = { files, loading, error ->
            if (loading) {
                _remoteFilesLoading.value = true
                _remoteFilesError.value = null
            } else if (error != null) {
                _remoteFiles.value = emptyList()
                _remoteFilesError.value = if (error is MissingSshCredentialsException) {
                    ChatErrorMapper.mapRemoteFilesError(rawMessage = "Host or SSH key unavailable.")
                } else {
                    ChatErrorMapper.mapRemoteFilesError(error)
                }
                _remoteFilesLoading.value = false
            } else {
                _remoteFiles.value = files
                _remoteFilesError.value = null
                _remoteFilesLoading.value = false
            }
        },
        isActiveTarget = { hostId, workspace ->
            activeHostIdProvider() == hostId && activeWorkspaceProvider() == workspace
        },
    )

    fun clearRemoteFilesError() {
        _remoteFilesError.value = null
    }

    fun refreshHostAndProjectListsSync() {
        _remoteHosts.value = remoteHostStore.listHosts()
        _pinnedProjects.value = remoteHostStore.listProjects()
        _hostLatenciesMs.value = sshClient.snapshotHostLatencies()
    }

    fun generateEd25519Keypair(): GeneratedSshKeypair =
        sshKeyVault.generateEd25519Keypair().also { kp ->
            _generatedHostKeypair.value = kp
        }

    fun clearProbeState() {
        _lastProbeResult.value = null
        _probeProgress.value = SshProbeProgress()
        _pendingTofuFingerprint.value = null
        _pendingHostDraft.value = null
        _generatedHostKeypair.value = null
        _probeInProgress.value = false
    }

    fun dismissTofu() {
        _pendingTofuFingerprint.value = null
        _pendingHostDraft.value = null
        _probeProgress.value = SshProbeProgress()
        _probeInProgress.value = false
    }

    fun confirmTofuAndSave(draft: HostDraftRequest, fingerprint: String) {
        _pendingTofuFingerprint.value = null
        verifyAndSaveHost(draft.copy(acceptFingerprint = fingerprint))
    }

    fun verifyAndSaveHost(draft: HostDraftRequest) {
        _pendingHostDraft.value = draft
        scope.launch {
            _probeInProgress.value = true
            _probeProgress.value = SshProbeProgress()
            _lastProbeResult.value = null
            val existingHost = draft.hostId?.let { id ->
                withContext(ioDispatcher) { remoteHostStore.getHost(id) }
            }
            val auth = resolveDraftAuth(draft, existingHost)
            if (auth == null) {
                _probeInProgress.value = false
                _probeProgress.value = SshProbeProgress(leg1 = ProbeLegState.FAILED)
                _lastProbeResult.value = SshProbeResult(false, errorLeg = 1, errorMessage = "Missing SSH key credentials.")
                return@launch
            }
            val endpointUnchanged = existingHost != null &&
                existingHost.hostname == draft.hostname &&
                existingHost.port == draft.port
            val tempHost = RemoteHostRecord(
                hostId = existingHost?.hostId ?: draft.hostId ?: "host_${UUID.randomUUID().toString().take(8)}",
                label = draft.label,
                hostname = draft.hostname,
                port = draft.port,
                username = draft.username,
                authType = draft.authType,
                vaultKeyRef = existingHost?.vaultKeyRef,
                hostKeySha256 = if (endpointUnchanged) existingHost.hostKeySha256 else null,
                defaultWorkspace = draft.defaultWorkspace,
                shareMemoryByDefault = draft.shareMemoryByDefault,
                createdAt = existingHost?.createdAt ?: ConversationStore.nowIso(),
            )
            val result = sshClient.verifyHost(tempHost, auth, draft.acceptFingerprint) { progress ->
                _probeProgress.value = progress
            }
            _hostLatenciesMs.value = sshClient.snapshotHostLatencies()
            _lastProbeResult.value = result
            _probeInProgress.value = false

            if (!result.leg1Ok && result.hostKeySha256 != null && result.errorMessage?.startsWith("Unverified") == true) {
                _pendingTofuFingerprint.value = result.hostKeySha256 to (result.hostKeyType ?: "ssh-host")
                return@launch
            }

            if (result.allOk) {
                withContext(ioDispatcher) {
                    var keyRef: String? = null
                    when (auth) {
                        is SshAuthConfig.KeyAuth -> {
                            val providedNewKey = draft.generatedKeypair != null || !draft.importedPrivateKeyPem.isNullOrBlank()
                            if (providedNewKey || existingHost?.vaultKeyRef == null) {
                                keyRef = "ssh_${tempHost.hostId}"
                                sshKeyVault.storeKey(
                                    keyRef = keyRef,
                                    privateKeyPem = auth.privateKeyPem,
                                    passphrase = auth.passphrase,
                                    publicKeyOpenSsh = draft.generatedKeypair?.publicKeyOpenSsh,
                                )
                            } else {
                                keyRef = existingHost.vaultKeyRef
                            }
                        }
                        SshAuthConfig.TailscaleSsh -> {
                            existingHost?.vaultKeyRef?.let { sshKeyVault.deleteKey(it) }
                        }
                    }
                    remoteHostStore.upsertHost(
                        tempHost.copy(
                            vaultKeyRef = keyRef,
                            hostKeySha256 = result.hostKeySha256,
                            agyBinPath = result.detectedAgyBin ?: tempHost.agyBinPath,
                            agyVersion = result.agyVersion,
                            lastVerifiedAt = ConversationStore.nowIso(),
                        ),
                    )
                    sshClient.invalidateHost(tempHost.hostId)
                    clearRemoteFilesCacheForHost(tempHost.hostId)
                    refreshHostAndProjectListsSync()
                }
                _pendingHostDraft.value = null
                _generatedHostKeypair.value = null
                val rttSuffix = sshClient.getHostLatencyMs(tempHost.hostId)?.let { " ($it ms)" }.orEmpty()
                emitNotice(NoticeScope.PROJECTS, "Verified & saved ${tempHost.label}$rttSuffix.", NoticeSeverity.SUCCESS)
            }
        }
    }

    fun reverifyHost(host: RemoteHostRecord) {
        scope.launch {
            val auth = loadAuthForHost(host) ?: run {
                emitNotice(NoticeScope.PROJECTS, "Missing stored key for ${host.label}.", NoticeSeverity.ERROR)
                return@launch
            }
            emitNotice(NoticeScope.PROJECTS, "Verifying ${host.label}...", NoticeSeverity.INFO)
            val res = sshClient.verifyHost(host, auth)
            _hostLatenciesMs.value = sshClient.snapshotHostLatencies()
            if (res.allOk) {
                withContext(ioDispatcher) {
                    remoteHostStore.updateHostVerification(
                        hostId = host.hostId,
                        hostKeySha256 = res.hostKeySha256,
                        agyBinPath = res.detectedAgyBin,
                        agyVersion = res.agyVersion,
                    )
                    sshClient.invalidateHost(host.hostId)
                    refreshHostAndProjectListsSync()
                }
                val rttSuffix = sshClient.getHostLatencyMs(host.hostId)?.let { " (${it} ms)" }.orEmpty()
                emitNotice(NoticeScope.PROJECTS, "${host.label} ready$rttSuffix.", NoticeSeverity.SUCCESS)
            } else {
                emitNotice(
                    NoticeScope.PROJECTS,
                    res.errorMessage ?: "Verification failed on step ${res.errorLeg}.",
                    NoticeSeverity.ERROR,
                )
            }
        }
    }

    fun deleteHost(host: RemoteHostRecord) {
        sshClient.invalidateHost(host.hostId)
        sshClient.clearHostLatency(host.hostId)
        clearRemoteFilesCacheForHost(host.hostId)
        scope.launch(ioDispatcher) {
            host.vaultKeyRef?.let { sshKeyVault.deleteKey(it) }
            remoteHostStore.deleteHost(host.hostId)
            refreshHostAndProjectListsSync()
            emitNotice(NoticeScope.PROJECTS, "Removed ${host.label}.", NoticeSeverity.SUCCESS)
        }
    }

    fun setHostShareMemoryDefault(hostId: String, enabled: Boolean) {
        scope.launch(ioDispatcher) {
            remoteHostStore.updateHostMemorySharing(hostId, enabled)
            refreshHostAndProjectListsSync()
            onHostMemoryDefaultChanged(hostId, enabled)
        }
    }

    fun openFolderBrowser(host: RemoteHostRecord, initialPath: String) {
        _browsingHost.value = host
        navigateFolder(initialPath)
    }

    fun navigateFolder(path: String) {
        val host = _browsingHost.value ?: return
        navigateFolderJob?.cancel()
        _browsingPath.value = path
        _browsingLoading.value = true
        _browsingError.value = null
        navigateFolderJob = scope.launch {
            try {
                val listing = sshClient.listDirectory(
                    host = host,
                    authProvider = { loadAuthForHost(host) },
                    path = path,
                )
                _browsingPath.value = listing.resolvedPath
                _browsingEntries.value = listing.entries
                _browsingLoading.value = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: MissingSshCredentialsException) {
                _browsingError.value = "Missing SSH key in vault."
                _browsingLoading.value = false
            } catch (t: Throwable) {
                _browsingError.value = t.message ?: "Failed to list directory."
                _browsingLoading.value = false
            }
        }
    }

    fun closeFolderBrowser() {
        navigateFolderJob?.cancel()
        navigateFolderJob = null
        _browsingHost.value = null
        _browsingEntries.value = emptyList()
        _browsingError.value = null
    }

    fun pinAndOpenFolder(host: RemoteHostRecord, label: String, path: String) {
        closeFolderBrowser()
        scope.launch(ioDispatcher) {
            val proj = PinnedProjectRecord(
                projectId = "proj_${UUID.randomUUID().toString().take(8)}",
                hostId = host.hostId,
                label = label,
                workspacePath = path,
                defaultAttachMode = PinnedProjectRecord.ATTACH_ACP_DIRECT,
                lastUsedAt = ConversationStore.nowIso(),
            )
            remoteHostStore.upsertProject(proj)
            refreshHostAndProjectListsSync()
            onStartHostChat(host, path, RemoteAttachMode.ACP_DIRECT, proj.projectId)
        }
    }

    fun deletePinnedProject(projectId: String) {
        scope.launch(ioDispatcher) {
            remoteHostStore.deleteProject(projectId)
            refreshHostAndProjectListsSync()
        }
    }

    fun pinCloudProject(label: String, projectName: String) {
        val cleanName = projectName.trim()
        val cleanLabel = label.trim().ifEmpty { cleanName }
        if (cleanLabel.isEmpty()) {
            emitNotice(NoticeScope.PROJECTS, "Enter a display label or remote project ID.", NoticeSeverity.ERROR)
            return
        }
        scope.launch(ioDispatcher) {
            runCatching {
                val proj = PinnedProjectRecord(
                    projectId = "cproj_${UUID.randomUUID().toString().take(8)}",
                    targetType = PinnedProjectRecord.TARGET_CLOUD_REMOTE_AGENT,
                    hostId = null,
                    label = cleanLabel,
                    workspacePath = cleanName,
                    defaultAttachMode = PinnedProjectRecord.ATTACH_ACP_DIRECT,
                    lastUsedAt = ConversationStore.nowIso(),
                )
                remoteHostStore.upsertProject(proj)
                refreshHostAndProjectListsSync()
                emitNotice(NoticeScope.PROJECTS, "Pinned cloud project $cleanLabel.", NoticeSeverity.SUCCESS)
            }.onFailure { t ->
                emitNotice(NoticeScope.PROJECTS, t.message ?: "Could not pin cloud project.", NoticeSeverity.ERROR)
            }
        }
    }

    fun fetchRemoteDiff() {
        val hostId = activeHostIdProvider() ?: return
        val workspace = activeWorkspaceProvider() ?: return
        remoteDiffJob?.cancel()
        _remoteDiffState.value = _remoteDiffState.value.copy(
            isLoading = true,
            errorMessage = null,
        )
        remoteDiffJob = scope.launch {
            val host = withContext(ioDispatcher) { remoteHostStore.getHost(hostId) }
            val auth = host?.let { loadAuthForHost(it) }
            if (host == null || auth == null) {
                _remoteDiffState.value = _remoteDiffState.value.copy(
                    isLoading = false,
                    errorMessage = "Host or SSH key unavailable.",
                )
                return@launch
            }
            runCatching { remoteDiffFetcher(host, auth, workspace) }
                .onSuccess { rawDiff ->
                    val parsed = withContext(defaultDispatcher) {
                        DiffParser.parseToState(rawDiff)
                    }
                    _remoteDiffState.value = DiffUiState(
                        parsed = parsed,
                        isLoading = false,
                        errorMessage = null,
                    )
                }
                .onFailure { t ->
                    if (t is CancellationException) throw t
                    _remoteDiffState.value = _remoteDiffState.value.copy(
                        isLoading = false,
                        errorMessage = if (t is MissingSshCredentialsException) {
                            "Host or SSH key unavailable."
                        } else {
                            t.message
                        },
                    )
                }
        }
    }

    fun stageRemoteFile(relativePath: String) {
        runRemoteGitFileAction(relativePath) { host, auth, workspace ->
            sshClient.stageFile(host, auth, workspace, relativePath)
        }
    }

    fun unstageRemoteFile(relativePath: String) {
        runRemoteGitFileAction(relativePath) { host, auth, workspace ->
            sshClient.unstageFile(host, auth, workspace, relativePath)
        }
    }

    fun revertRemoteFile(relativePath: String) {
        runRemoteGitFileAction(relativePath) { host, auth, workspace ->
            sshClient.revertFile(host, auth, workspace, relativePath)
        }
    }

    private fun runRemoteGitFileAction(
        relativePath: String,
        action: suspend (RemoteHostRecord, SshAuthConfig, String) -> Unit,
    ) {
        val hostId = activeHostIdProvider() ?: return
        val workspace = activeWorkspaceProvider() ?: return
        if (_remoteDiffActionBusyPath.value != null) return
        _remoteDiffActionBusyPath.value = relativePath
        _remoteDiffState.value = _remoteDiffState.value.copy(errorMessage = null)
        scope.launch {
            try {
                val host = withContext(ioDispatcher) { remoteHostStore.getHost(hostId) }
                val auth = host?.let { loadAuthForHost(it) }
                if (host == null || auth == null) {
                    _remoteDiffState.value = _remoteDiffState.value.copy(
                        errorMessage = "Host or SSH key unavailable.",
                    )
                    return@launch
                }
                runCatching {
                    action(host, auth, workspace)
                    remoteDiffFetcher(host, auth, workspace)
                }.onSuccess { refreshedDiff ->
                    val parsed = withContext(defaultDispatcher) {
                        DiffParser.parseToState(refreshedDiff)
                    }
                    _remoteDiffState.value = DiffUiState(
                        parsed = parsed,
                        isLoading = false,
                        errorMessage = null,
                    )
                }.onFailure { t ->
                    if (t is CancellationException) throw t
                    _remoteDiffState.value = _remoteDiffState.value.copy(
                        errorMessage = t.message ?: "Git action failed.",
                    )
                }
            } finally {
                _remoteDiffActionBusyPath.value = null
            }
        }
    }

    suspend fun fetchDiffForHost(
        hostId: String,
        workspacePath: String,
    ): Result<String> {
        val host = withContext(ioDispatcher) { remoteHostStore.getHost(hostId) }
        val auth = host?.let { loadAuthForHost(it) }
        if (host == null || auth == null) {
            return Result.failure(IllegalStateException("Host or SSH key unavailable."))
        }
        return runCatching { remoteDiffFetcher(host, auth, workspacePath) }
            .recoverCatching { t ->
                if (t is CancellationException) throw t
                if (t is MissingSshCredentialsException) {
                    throw IllegalStateException("Host or SSH key unavailable.", t)
                }
                throw t
            }
    }

    suspend fun stageFileForHost(
        hostId: String,
        workspacePath: String,
        relativePath: String,
    ): Result<String> = runGitFileActionForHost(hostId, workspacePath) { host, auth, workspace ->
        remoteStageFile(host, auth, workspace, relativePath)
    }

    suspend fun unstageFileForHost(
        hostId: String,
        workspacePath: String,
        relativePath: String,
    ): Result<String> = runGitFileActionForHost(hostId, workspacePath) { host, auth, workspace ->
        remoteUnstageFile(host, auth, workspace, relativePath)
    }

    suspend fun revertFileForHost(
        hostId: String,
        workspacePath: String,
        relativePath: String,
    ): Result<String> = runGitFileActionForHost(hostId, workspacePath) { host, auth, workspace ->
        remoteRevertFile(host, auth, workspace, relativePath)
    }

    private suspend fun runGitFileActionForHost(
        hostId: String,
        workspacePath: String,
        action: suspend (RemoteHostRecord, SshAuthConfig, String) -> Unit,
    ): Result<String> {
        val host = withContext(ioDispatcher) { remoteHostStore.getHost(hostId) }
        val auth = host?.let { loadAuthForHost(it) }
        if (host == null || auth == null) {
            return Result.failure(IllegalStateException("Host or SSH key unavailable."))
        }
        return runCatching {
            action(host, auth, workspacePath)
            remoteDiffFetcher(host, auth, workspacePath)
        }.recoverCatching { t ->
            if (t is CancellationException) throw t
            if (t is MissingSshCredentialsException) {
                throw IllegalStateException("Host or SSH key unavailable.", t)
            }
            throw t
        }
    }

    fun fetchRemoteFiles(query: String, forceRefresh: Boolean = false) {
        val hostId = activeHostIdProvider() ?: return
        val workspace = activeWorkspaceProvider() ?: return
        remoteFilesCacheController.query(
            hostId = hostId,
            workspacePath = workspace,
            query = query,
            forceRefresh = forceRefresh,
        )
    }

    fun clearRemoteFilesCacheForHost(hostId: String) {
        remoteFilesCacheController.invalidateHost(hostId)
    }

    suspend fun resolveDraftAuth(
        draft: HostDraftRequest,
        existingHost: RemoteHostRecord? = null,
    ): SshAuthConfig? = withContext(ioDispatcher) {
        val matchingHost = existingHost?.takeIf { it.authType == draft.authType }
        when (draft.authType) {
            RemoteHostRecord.AUTH_TAILSCALE_SSH -> SshAuthConfig.TailscaleSsh
            RemoteHostRecord.AUTH_ED25519_GENERATED ->
                draft.generatedKeypair?.let { SshAuthConfig.KeyAuth(it.privateKeyPem) }
                    ?: matchingHost?.let { loadAuthForHost(it) }
            RemoteHostRecord.AUTH_IMPORTED_KEY ->
                draft.importedPrivateKeyPem?.let { SshAuthConfig.KeyAuth(it, draft.importedPassphrase) }
                    ?: matchingHost?.let { loadAuthForHost(it) }
            else -> null
        }
    }

    suspend fun loadAuthForHost(host: RemoteHostRecord): SshAuthConfig? = withContext(ioDispatcher) {
        if (host.authType == RemoteHostRecord.AUTH_TAILSCALE_SSH) return@withContext SshAuthConfig.TailscaleSsh
        val ref = host.vaultKeyRef ?: return@withContext null
        val cred = sshKeyVault.loadKey(ref) ?: return@withContext null
        SshAuthConfig.KeyAuth(cred.privateKeyPem, cred.passphrase)
    }

    fun cancelOngoingWork() {
        navigateFolderJob?.cancel()
        remoteDiffJob?.cancel()
        remoteFilesCacheController.cancel()
    }
}
