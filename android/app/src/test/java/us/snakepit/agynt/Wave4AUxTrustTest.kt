package us.snakepit.agynt

import android.app.Application
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import java.util.concurrent.TimeUnit as JTimeUnit
import us.snakepit.agynt.backup.RemoteBackupEntry
import us.snakepit.agynt.backup.RestoreMode
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.data.McpTransport
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.mcp.McpConfigRegistrar
import us.snakepit.agynt.security.EncryptedPayload
import us.snakepit.agynt.security.SshKeyVault
import us.snakepit.agynt.security.VaultCipherEngine
import us.snakepit.agynt.ssh.SshProbeProgress
import java.io.File
import us.snakepit.agynt.theme.AgyntTheme
import us.snakepit.agynt.theme.AgyntThemePreset
import us.snakepit.agynt.ui.AddRemoteHostSheet
import us.snakepit.agynt.ui.AgyntViewModel
import us.snakepit.agynt.ui.BackupSyncCard
import us.snakepit.agynt.ui.BackupUiState
import us.snakepit.agynt.ui.CalendarPermissionLevel
import us.snakepit.agynt.ui.ChatComposerBar
import us.snakepit.agynt.ui.DEFAULT_RESTORE_MODE
import us.snakepit.agynt.ui.HostDraftRequest
import us.snakepit.agynt.ui.NtfyStatusTone
import us.snakepit.agynt.ui.PendingMindSave
import us.snakepit.agynt.ui.ProjectsScreen
import us.snakepit.agynt.ui.WebDavConnectionStatus
import us.snakepit.agynt.ui.WebDavStatusTone
import us.snakepit.agynt.ui.buildRemoteRestoreConfirmationCopy
import us.snakepit.agynt.ui.calendarPartialAccessMessage
import us.snakepit.agynt.ui.formatRoutineNextRunPreview
import us.snakepit.agynt.ui.isMindSaveSuccess
import us.snakepit.agynt.ui.launchAuthUrlWithFallback
import us.snakepit.agynt.ui.parseCommandArgsStrict
import us.snakepit.agynt.ui.resolveAccessibilityStatusBanner
import us.snakepit.agynt.ui.resolveCalendarPermissionLevel
import us.snakepit.agynt.ui.resolveNtfyStatusDisplay
import us.snakepit.agynt.ui.resolveWebDavStatusDisplay
import us.snakepit.agynt.ui.validateCloudProjectDraft
import us.snakepit.agynt.ui.validateHostDraft
import us.snakepit.agynt.ui.validateMcpServerDraft
import us.snakepit.agynt.ui.validateRoutineDraft
import us.snakepit.agynt.widget.AgyntWidgets
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class, sdk = [34])
class Wave4AUxTrustTest {

    private var app: AgyntApp? = null

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext<Application>() as? AgyntApp
    }

    @After
    fun tearDown() {
        AgyntWidgets.onRefreshAll = null
        app?.let { agyntApp ->
            runBlocking { agyntApp.mcpInitJob.join() }
            agyntApp.mcpServer.stop()
        }
    }

    private class PassthroughCipherEngine : VaultCipherEngine {
        override fun encrypt(plaintext: ByteArray): EncryptedPayload =
            EncryptedPayload(iv = ByteArray(12), ciphertext = plaintext)

        override fun decrypt(payload: EncryptedPayload): ByteArray = payload.ciphertext
    }

    private fun newViewModel(vaultOverride: SshKeyVault? = null): Pair<AgyntViewModel, ViewModelStore> {
        val agyntApp = requireNotNull(app)
        val store = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                AgyntViewModel(
                    application = agyntApp,
                    ioDispatcher = Dispatchers.IO,
                    sshKeyVaultOverride = vaultOverride,
                ) as T
        }
        val vm = ViewModelProvider(store, factory)[AgyntViewModel::class.java]
        return vm to store
    }

    private fun waitUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            Thread.sleep(15)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    // --- HIGH-20: Restore defaults to MERGE + confirmation copy ---

    @Test
    fun remoteRestoreDefaultsToMergeAndConfirmationCopyMentionsPreRestoreSnapshot() {
        assertEquals(RestoreMode.MERGE, DEFAULT_RESTORE_MODE)

        val entry = RemoteBackupEntry(
            name = "agynt-2026-12-29.agyntbak",
            href = "/agynt-backups/agynt-2026-12-29.agyntbak",
            sizeBytes = 2048L,
            lastModifiedMs = 1_798_600_000_000L,
        )
        val mergeCopy = buildRemoteRestoreConfirmationCopy(entry, RestoreMode.MERGE)
        assertTrue(mergeCopy.contains("agynt-2026-12-29.agyntbak"))
        assertTrue(mergeCopy.contains("Merge", ignoreCase = true))
        assertTrue(mergeCopy.contains("pre-restore snapshot", ignoreCase = true))

        val overwriteCopy = buildRemoteRestoreConfirmationCopy(entry, RestoreMode.OVERWRITE)
        assertTrue(overwriteCopy.contains("agynt-2026-12-29.agyntbak"))
        assertTrue(overwriteCopy.contains("Overwrite", ignoreCase = true))
        assertTrue(overwriteCopy.contains("pre-restore snapshot", ignoreCase = true))

        var restoreTriggered = false
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                BackupSyncCard(
                    state = BackupUiState(
                        webdavServerUrl = "https://dav.example.com",
                        webdavUsername = "alice",
                        hasWebdavPassword = true,
                        webdavConnectionStatus = WebDavConnectionStatus.CONFIGURED_UNTESTED,
                        remoteBackups = listOf(entry),
                    ),
                    onSaveWebDavConfig = { _, _, _, _, _, _, _ -> },
                    onTestWebDavConnection = { _, _, _, _ -> },
                    onBackupNow = {},
                    onRefreshRemoteBackups = {},
                    onRestoreFromWebDav = { _, _, _ -> restoreTriggered = true },
                    onExportEncryptedBackup = { _, _ -> },
                    onRestoreFromLocalUri = { _, _, _ -> },
                    onRollbackSnapshot = {},
                    onDismissSshNotice = {},
                )
            }
        }
        ShadowLooper.idleMainLooper()
        assertFalse("Remote restore must never fire automatically on render", restoreTriggered)
    }

    // --- HIGH-23: Blank preserves saved secrets, explicit Forget clears them ---

    @Test
    fun webDavAndNtfySecretsPreserveOnNullAndClearOnExplicitForget() {
        val initDone = CountDownLatch(1)
        AgyntWidgets.onRefreshAll = { initDone.countDown() }
        val agyntApp = requireNotNull(app)
        val tempVaultFile = File(agyntApp.filesDir, "test_wave4a_vault_${System.nanoTime()}.json")
        val testVault = SshKeyVault(tempVaultFile, PassthroughCipherEngine())
        val (vm, store) = newViewModel(vaultOverride = testVault)
        try {
            assertTrue(initDone.await(5, TimeUnit.SECONDS))

            // 1. Save initial WebDAV config with both password and passphrase.
            vm.saveWebDavConfig(
                serverUrl = "https://dav.example.com",
                remotePath = "/agynt-backups",
                username = "alice",
                password = "dav-secret-password",
                backupPassphrase = "backup-secret-passphrase",
                autoSyncEnabled = true,
                syncIntervalHours = 12,
            )
            waitUntil {
                vm.backupUiState.value.hasWebdavPassword &&
                    vm.backupUiState.value.hasSavedPassphrase &&
                    vm.backupUiState.value.webdavAutoSyncEnabled
            }
            assertTrue(
                testVault.loadKey(AgyntPreferences.WEBDAV_VAULT_KEY_REF)?.privateKeyPem
                    ?.contains("dav-secret-password") == true,
            )
            assertEquals(
                "backup-secret-passphrase",
                testVault.loadKey(AgyntPreferences.BACKUP_PASSPHRASE_VAULT_KEY_REF)?.privateKeyPem,
            )

            // 2. Save again with null password & null passphrase (blank form inputs -> keep existing).
            vm.saveWebDavConfig(
                serverUrl = "https://dav.example.com",
                remotePath = "/agynt-backups-v2",
                username = "alice",
                password = null,
                backupPassphrase = null,
                autoSyncEnabled = true,
                syncIntervalHours = 24,
            )
            waitUntil { vm.backupUiState.value.webdavRemotePath == "agynt-backups-v2" }
            assertTrue(vm.backupUiState.value.hasWebdavPassword)
            assertTrue(vm.backupUiState.value.hasSavedPassphrase)
            assertTrue(
                testVault.loadKey(AgyntPreferences.WEBDAV_VAULT_KEY_REF)?.privateKeyPem
                    ?.contains("dav-secret-password") == true,
            )
            assertEquals(
                "backup-secret-passphrase",
                testVault.loadKey(AgyntPreferences.BACKUP_PASSPHRASE_VAULT_KEY_REF)?.privateKeyPem,
            )

            // 3. Explicit Forget password (non-null empty string) clears password and disables auto-sync.
            vm.saveWebDavConfig(
                serverUrl = "https://dav.example.com",
                remotePath = "/agynt-backups-v2",
                username = "alice",
                password = "",
                backupPassphrase = null,
                autoSyncEnabled = true,
                syncIntervalHours = 24,
            )
            waitUntil { !vm.backupUiState.value.hasWebdavPassword }
            assertNull(testVault.loadKey(AgyntPreferences.WEBDAV_VAULT_KEY_REF))
            assertFalse(vm.backupUiState.value.webdavAutoSyncEnabled)
            assertTrue(vm.backupUiState.value.hasSavedPassphrase)

            // 4. Explicit Forget passphrase clears backup passphrase.
            vm.saveWebDavConfig(
                serverUrl = "https://dav.example.com",
                remotePath = "/agynt-backups-v2",
                username = "alice",
                password = null,
                backupPassphrase = "",
                autoSyncEnabled = false,
                syncIntervalHours = 24,
            )
            waitUntil { !vm.backupUiState.value.hasSavedPassphrase }
            assertNull(testVault.loadKey(AgyntPreferences.BACKUP_PASSPHRASE_VAULT_KEY_REF))

            // 5. Disconnect WebDAV (blank serverUrl) resets config & connection status to UNCONFIGURED.
            vm.saveWebDavConfig(
                serverUrl = "https://dav.example.com",
                remotePath = "/agynt-backups-v2",
                username = "alice",
                password = "dav-secret-password-2",
                backupPassphrase = "backup-secret-passphrase-2",
                autoSyncEnabled = true,
                syncIntervalHours = 12,
            )
            waitUntil { vm.backupUiState.value.hasWebdavPassword && vm.backupUiState.value.hasSavedPassphrase }
            vm.saveWebDavConfig(
                serverUrl = "",
                remotePath = "/agynt-backups-v2",
                username = "",
                password = "",
                backupPassphrase = "",
                autoSyncEnabled = false,
                syncIntervalHours = 24,
            )
            waitUntil {
                vm.backupUiState.value.webdavConnectionStatus == WebDavConnectionStatus.UNCONFIGURED &&
                    !vm.backupUiState.value.hasWebdavPassword &&
                    !vm.backupUiState.value.hasSavedPassphrase
            }
            assertEquals("", vm.backupUiState.value.webdavServerUrl)
            assertNull(testVault.loadKey(AgyntPreferences.WEBDAV_VAULT_KEY_REF))
            assertNull(testVault.loadKey(AgyntPreferences.BACKUP_PASSPHRASE_VAULT_KEY_REF))

            // 6. ntfy bearer token: save -> keep on null -> forget on "".
            vm.saveNtfyConfig(
                enabled = false,
                serverUrl = "https://ntfy.sh",
                topic = "agynt-test-topic",
                bearerToken = "tk_test_token_123",
            )
            waitUntil { vm.hasNtfyToken.value }
            vm.saveNtfyConfig(
                enabled = false,
                serverUrl = "https://ntfy.sh",
                topic = "agynt-test-topic-2",
                bearerToken = null,
            )
            waitUntil { agyntApp.preferences.ntfyTopic.value == "agynt-test-topic-2" }
            assertTrue("null bearerToken must keep saved ntfy token", vm.hasNtfyToken.value)
            assertEquals(
                "tk_test_token_123",
                testVault.loadKey(AgyntPreferences.NTFY_VAULT_KEY_REF)?.privateKeyPem,
            )

            vm.saveNtfyConfig(
                enabled = false,
                serverUrl = "https://ntfy.sh",
                topic = "agynt-test-topic-2",
                bearerToken = "",
            )
            waitUntil { !vm.hasNtfyToken.value }
            assertNull(testVault.loadKey(AgyntPreferences.NTFY_VAULT_KEY_REF))
        } finally {
            store.clear()
            tempVaultFile.delete()
        }
    }

    // --- HIGH-19: Accessibility status & revocation visible when OS enabled & app toggle off ---

    @Test
    fun accessibilityBannerStaysVisibleWithSettingsActionWhenOsEnabledAndAppToggleOff() {
        val osConnectedToggleOff = resolveAccessibilityStatusBanner(
            appToggleEnabled = false,
            accessibilityConnected = true,
            accessibilityEnabledInSettings = true,
        )
        assertTrue(osConnectedToggleOff.visible)
        assertFalse(osConnectedToggleOff.isReady)
        assertEquals("Open Settings", osConnectedToggleOff.actionLabel)
        assertTrue(osConnectedToggleOff.message.contains("off in Agynt", ignoreCase = true))
        assertTrue(osConnectedToggleOff.message.contains("Android Accessibility Service", ignoreCase = true))

        val osEnabledInSettingsToggleOff = resolveAccessibilityStatusBanner(
            appToggleEnabled = false,
            accessibilityConnected = false,
            accessibilityEnabledInSettings = true,
        )
        assertTrue(osEnabledInSettingsToggleOff.visible)
        assertFalse(osEnabledInSettingsToggleOff.isReady)
        assertEquals("Open Settings", osEnabledInSettingsToggleOff.actionLabel)

        val bothOff = resolveAccessibilityStatusBanner(
            appToggleEnabled = false,
            accessibilityConnected = false,
            accessibilityEnabledInSettings = false,
        )
        assertFalse(bothOff.visible)

        val bothOn = resolveAccessibilityStatusBanner(
            appToggleEnabled = true,
            accessibilityConnected = true,
            accessibilityEnabledInSettings = true,
        )
        assertTrue(bothOn.visible)
        assertTrue(bothOn.isReady)
    }

    // --- W1-N2: DST-safe local zone math in formatRoutineNextRunPreview ---

    @Test
    fun formatNextRunPreviewMatchesDstTransitions() {
        val ny = ZoneId.of("America/New_York")

        // Spring-forward: 2026-03-08 02:00 EST -> 03:00 EDT.
        val beforeSpringGap = ZonedDateTime.of(2026, 3, 8, 1, 0, 0, 0, ny).toInstant().toEpochMilli()
        assertEquals(
            "Next run: Sun 03:30",
            formatRoutineNextRunPreview("daily@02:30", beforeSpringGap, ny),
        )

        // Immediately after 03:30 EDT fire on spring-forward day, next run returns to 02:30 EDT on Monday.
        val afterSpringFire = ZonedDateTime.of(2026, 3, 8, 3, 30, 1, 0, ny).toInstant().toEpochMilli()
        assertEquals(
            "Next run: Mon 02:30",
            formatRoutineNextRunPreview("daily@02:30", afterSpringFire, ny),
        )

        // Fall-back: 2026-11-01 01:59:59 EDT (-04:00) -> 01:00:00 EST (-05:00).
        val beforeFallBack = ZonedDateTime.of(2026, 11, 1, 0, 30, 0, 0, ny).toInstant().toEpochMilli()
        assertEquals(
            "Next run: Sun 01:30",
            formatRoutineNextRunPreview("daily@01:30", beforeFallBack, ny),
        )

        // During second 01:15 (-05:00) after 01:30 EDT already fired, preview jumps to Monday (no double fire).
        val duringSecondOverlapHour = OffsetDateTime
            .of(2026, 11, 1, 1, 15, 0, 0, ZoneOffset.ofHours(-5))
            .toInstant()
            .toEpochMilli()
        assertEquals(
            "Next run: Mon 01:30",
            formatRoutineNextRunPreview("daily@01:30", duringSecondOverlapHour, ny),
        )

        // Every-hours across spring-forward adds exact elapsed hours (00:00 EST + 6h = 07:00 EDT).
        val midnightBeforeSpring = ZonedDateTime.of(2026, 3, 8, 0, 0, 0, 0, ny).toInstant().toEpochMilli()
        assertEquals(
            "Next run: Sun 07:00",
            formatRoutineNextRunPreview("every:6h", midnightBeforeSpring, ny),
        )
    }

    // --- UX-13: Inline validation helpers & strict argument parsing ---

    @Test
    fun mcpValidationAndArgsParserReportSpecificErrorsAndParseQuotes() {
        val parsedOk = parseCommandArgsStrict("""-y "@scope/pkg name" --dir '/tmp/my dir' plain\ arg""")
        assertNull(parsedOk.error)
        assertEquals(listOf("-y", "@scope/pkg name", "--dir", "/tmp/my dir", "plain arg"), parsedOk.args)

        val unclosedQuote = parseCommandArgsStrict("""-y "unclosed""")
        assertNotNull(unclosedQuote.error)
        assertTrue(unclosedQuote.error!!.contains("Unterminated double quote"))

        val trailingSlash = parseCommandArgsStrict("""-y pkg\""")
        assertEquals("Trailing backslash in arguments.", trailingSlash.error)

        val emptyName = validateMcpServerDraft(
            name = "   ",
            transport = McpTransport.SSE,
            endpointUrl = "https://mcp.example.com/sse",
            command = "",
            argsText = "",
        )
        assertFalse(emptyName.isValid)
        assertTrue(emptyName.isValidForTarget)
        assertNotNull(emptyName.nameError)

        val reservedName = validateMcpServerDraft(
            name = McpConfigRegistrar.SERVER_NAME,
            transport = McpTransport.SSE,
            endpointUrl = "https://mcp.example.com/sse",
            command = "",
            argsText = "",
        )
        assertFalse(reservedName.isValid)
        assertTrue(reservedName.nameError!!.contains("reserved"))

        val badScheme = validateMcpServerDraft(
            name = "Remote MCP",
            transport = McpTransport.STREAMABLE_HTTP,
            endpointUrl = "ftp://mcp.example.com/mcp",
            command = "",
            argsText = "",
        )
        assertFalse(badScheme.isValidForTarget)
        assertTrue(badScheme.endpointUrlError!!.contains("http:// or https://"))

        val spaceInCommand = validateMcpServerDraft(
            name = "Local MCP",
            transport = McpTransport.STDIO,
            endpointUrl = "",
            command = "npx -y pkg",
            argsText = "",
        )
        assertFalse(spaceInCommand.isValidForTarget)
        assertTrue(spaceInCommand.commandError!!.contains("executable name"))

        val validHttp = validateMcpServerDraft(
            name = "Remote MCP",
            transport = McpTransport.STREAMABLE_HTTP,
            endpointUrl = "https://api.example.com/mcp",
            command = "",
            argsText = "",
        )
        assertTrue(validHttp.isValid)
    }

    @Test
    fun hostRoutineAndCloudPinValidationHelpersRejectMalformedInputs() {
        val badHost = validateHostDraft(
            hostname = "bad host name",
            portStr = "70000",
            username = "",
            authType = RemoteHostRecord.AUTH_ED25519_GENERATED,
            hasGeneratedKey = false,
            hasImportedPem = false,
            hasReusableVaultKey = false,
        )
        assertFalse(badHost.isValid)
        assertNotNull(badHost.hostnameError)
        assertNotNull(badHost.portError)
        assertNotNull(badHost.usernameError)
        assertNotNull(badHost.authError)

        val validEditingHost = validateHostDraft(
            hostname = "workstation.tailnet.ts.net",
            portStr = "22",
            username = "jason",
            authType = RemoteHostRecord.AUTH_ED25519_GENERATED,
            hasGeneratedKey = false,
            hasImportedPem = false,
            hasReusableVaultKey = true,
        )
        assertTrue(validEditingHost.isValid)

        val badRoutine = validateRoutineDraft(
            title = "",
            prompt = "",
            builtSchedule = "every:99h",
            targetProjectMissing = true,
        )
        assertFalse(badRoutine.isValid)
        assertNotNull(badRoutine.titleError)
        assertNotNull(badRoutine.promptError)
        assertNotNull(badRoutine.scheduleError)
        assertNotNull(badRoutine.targetError)

        val okRoutine = validateRoutineDraft(
            title = "Morning Check",
            prompt = "Summarize open PRs",
            builtSchedule = "weekdays@08:30",
            targetProjectMissing = false,
        )
        assertTrue(okRoutine.isValid)

        assertNotNull(validateCloudProjectDraft("", ""))
        assertNull(validateCloudProjectDraft("Workspace", ""))
        assertNull(validateCloudProjectDraft("", "proj-123"))
    }

    // --- UX-20, HIGH-22, UX-11, UX-12 ---

    @Test
    fun honestConnectivityStatusesAndMindSaveOutcomeHelpers() {
        val unverified = resolveWebDavStatusDisplay(
            BackupUiState(
                webdavServerUrl = "https://dav.example.com",
                webdavUsername = "alice",
                hasWebdavPassword = true,
                webdavConnectionStatus = WebDavConnectionStatus.CONFIGURED_UNTESTED,
            ),
            nowMs = 1_000_000L,
        )
        assertEquals(WebDavStatusTone.WARNING, unverified.tone)
        assertTrue(unverified.text.contains("Not yet tested", ignoreCase = true))

        val failed = resolveWebDavStatusDisplay(
            BackupUiState(
                webdavServerUrl = "https://dav.example.com",
                webdavUsername = "alice",
                hasWebdavPassword = true,
                webdavConnectionStatus = WebDavConnectionStatus.FAILED,
                webdavConnectionMessage = "HTTP 401",
            ),
            nowMs = 1_000_000L,
        )
        assertEquals(WebDavStatusTone.ERROR, failed.tone)
        assertTrue(failed.text.contains("HTTP 401"))

        val ntfyMissingTopic = resolveNtfyStatusDisplay(
            activeUpEndpoint = null,
            distributorLabel = "ntfy",
            upRegistrationError = null,
            ntfyConnected = false,
            ntfyEnabled = true,
            ntfyTopic = "",
        )
        assertEquals(NtfyStatusTone.WARNING, ntfyMissingTopic.tone)
        assertTrue(ntfyMissingTopic.text.contains("without topic", ignoreCase = true))

        assertTrue(isMindSaveSuccess(PendingMindSave.SKILL_IMPORT, "Imported skill '/demo'."))
        assertFalse(isMindSaveSuccess(PendingMindSave.SKILL_IMPORT, "Could not download skill: HTTP 404"))
        assertTrue(isMindSaveSuccess(PendingMindSave.ROUTINE, "Scheduled \"Daily check\"."))
        assertFalse(isMindSaveSuccess(PendingMindSave.ROUTINE, "Select a pinned SSH project for remote routines."))

        assertEquals(CalendarPermissionLevel.READ_ONLY, resolveCalendarPermissionLevel(canRead = true, canWrite = false))
        assertTrue(calendarPartialAccessMessage(CalendarPermissionLevel.READ_ONLY)!!.contains("Write Calendar denied"))
        assertTrue(calendarPartialAccessMessage(CalendarPermissionLevel.WRITE_ONLY)!!.contains("Read Calendar denied"))
        assertNull(calendarPartialAccessMessage(CalendarPermissionLevel.FULL))

        var fallbackCalled = false
        val launchedViaFallback = launchAuthUrlWithFallback(
            customTabsLaunch = { error("No browser") },
            viewIntentLaunch = { fallbackCalled = true },
        )
        assertTrue(launchedViaFallback)
        assertTrue(fallbackCalled)

        val bothFailed = launchAuthUrlWithFallback(
            customTabsLaunch = { error("No custom tabs") },
            viewIntentLaunch = { error("No browser activity") },
        )
        assertFalse(bothFailed)
    }

    private fun findRootsForTest(group: ViewGroup, out: MutableList<RootForTest>) {
        for (i in 0 until group.childCount) {
            val child = group.getChildAt(i)
            if (child is RootForTest) out += child
            if (child is ViewGroup) findRootsForTest(child, out)
        }
    }

    private fun collectAllWindowSemanticsNodes(activity: ComponentActivity): List<SemanticsNode> {
        val roots = mutableListOf<RootForTest>()
        (activity.window.decorView as? ViewGroup)?.let { findRootsForTest(it, roots) }
        ShadowDialog.getShownDialogs().filter { it.isShowing }.forEach { dialog ->
            (dialog.window?.decorView as? ViewGroup)?.let { findRootsForTest(it, roots) }
        }
        return roots.distinct().flatMap {
            it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
        }
    }

    private fun SemanticsNode.textsAndDescs(): List<String> {
        val out = mutableListOf<String>()
        if (config.contains(SemanticsProperties.Text)) {
            config[SemanticsProperties.Text].forEach { out += it.text }
        }
        if (config.contains(SemanticsProperties.EditableText)) {
            out += config[SemanticsProperties.EditableText].text
        }
        if (config.contains(SemanticsProperties.ContentDescription)) {
            out += config[SemanticsProperties.ContentDescription]
        }
        return out
    }

    private fun pumpComposeFrames(steps: Int = 15) {
        repeat(steps) {
            ShadowLooper.idleMainLooper(50, JTimeUnit.MILLISECONDS)
        }
    }

    private fun clickNodeWithTextOrDesc(activity: ComponentActivity, label: String) {
        val nodes = collectAllWindowSemanticsNodes(activity)
        var target: SemanticsNode? = nodes.firstOrNull { node ->
            node.textsAndDescs().any { it == label }
        }
        while (target != null && !target.config.contains(SemanticsActions.OnClick)) {
            target = target.parent
        }
        assertNotNull("Expected clickable node for '$label'", target)
        target!!.config[SemanticsActions.OnClick].action?.invoke()
        pumpComposeFrames()
    }

    // --- HIGH-22: Quick Note async result + draft preservation & SSH ViewModel hoist ---

    @Test
    fun quickNoteAsyncResultKeepsDialogOpenOnErrorPreservesDraftAndClosesOnSuccess() {
        val initDone = CountDownLatch(1)
        AgyntWidgets.onRefreshAll = { initDone.countDown() }
        val (vm, store) = newViewModel()
        try {
            assertTrue(initDone.await(5, TimeUnit.SECONDS))

            // ViewModel createQuickNote reports failure immediately on blank body via onResult.
            var blankOk: Boolean? = null
            var blankErr: String? = null
            vm.createQuickNote("Empty", "   ") { ok, err ->
                blankOk = ok
                blankErr = err
            }
            assertEquals(false, blankOk)
            assertNotNull(blankErr)

            // ViewModel createQuickNote invokes onResult(true, null) after IO write completes.
            var writeOk: Boolean? = null
            var writeErr: String? = null
            vm.createQuickNote("Wave 4 Note", "Saved asynchronously") { ok, err ->
                writeOk = ok
                writeErr = err
            }
            waitUntil { writeOk != null }
            assertEquals(true, writeOk)
            assertNull(writeErr)
        } finally {
            store.clear()
        }

        // Compose UI: Quick Note stays open with inline error on failure, preserves draft across reopen,
        // and clears/closes only on success.
        var failNext = true
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                ChatComposerBar(
                    draftText = "",
                    isStreaming = false,
                    voiceActive = false,
                    onDraftChange = {},
                    onSendPrompt = {},
                    onCancelTurn = {},
                    onStartVoiceMode = {},
                    onStopVoiceMode = {},
                    onCreateQuickNote = { _, _, onResult ->
                        if (failNext) {
                            onResult(false, "Disk write error")
                        } else {
                            onResult(true, null)
                        }
                    },
                )
            }
        }
        ShadowLooper.idleMainLooper()

        clickNodeWithTextOrDesc(activity, "Attachments and actions")
        clickNodeWithTextOrDesc(activity, "Quick Note")

        val textFields = collectAllWindowSemanticsNodes(activity)
            .filter { it.config.contains(SemanticsActions.SetText) }
        assertTrue("Expected composer + Quick Note Title & Note fields, got ${textFields.size}", textFields.size >= 3)
        val dialogFields = textFields.takeLast(2)
        dialogFields[0].config[SemanticsActions.SetText].action?.invoke(AnnotatedString("Meeting Notes"))
        dialogFields[1].config[SemanticsActions.SetText].action?.invoke(AnnotatedString("Action item 1"))
        pumpComposeFrames()

        // Failure keeps dialog open with inline error and typed text intact.
        clickNodeWithTextOrDesc(activity, "Save note")
        val afterFailureTexts = collectAllWindowSemanticsNodes(activity).flatMap { it.textsAndDescs() }
        assertTrue("Quick Note dialog must stay open on failure", afterFailureTexts.contains("Quick Note"))
        assertTrue("Inline error must render inside dialog", afterFailureTexts.contains("Disk write error"))
        assertTrue("Typed body must remain after failure", afterFailureTexts.contains("Action item 1"))

        // Dismiss and reopen must preserve draft (not reset body).
        clickNodeWithTextOrDesc(activity, "Cancel")
        clickNodeWithTextOrDesc(activity, "Attachments and actions")
        clickNodeWithTextOrDesc(activity, "Quick Note")
        val reopenedTexts = collectAllWindowSemanticsNodes(activity).flatMap { it.textsAndDescs() }
        assertTrue("Reopening Quick Note must preserve title draft", reopenedTexts.contains("Meeting Notes"))
        assertTrue("Reopening Quick Note must preserve body draft", reopenedTexts.contains("Action item 1"))

        // Success clears draft and closes dialog.
        failNext = false
        clickNodeWithTextOrDesc(activity, "Save note")
        val afterSuccessTexts = collectAllWindowSemanticsNodes(activity).flatMap { it.textsAndDescs() }
        assertFalse("Quick Note dialog must close on success", afterSuccessTexts.contains("Save note"))

        clickNodeWithTextOrDesc(activity, "Attachments and actions")
        clickNodeWithTextOrDesc(activity, "Quick Note")
        val clearedTexts = collectAllWindowSemanticsNodes(activity).flatMap { it.textsAndDescs() }
        assertFalse("Draft body must clear after successful save", clearedTexts.contains("Action item 1"))
    }

    @Test
    fun sshHostDraftAndGeneratedKeypairPersistInViewModelAcrossActivityRecreation() {
        val initDone = CountDownLatch(1)
        AgyntWidgets.onRefreshAll = { initDone.countDown() }
        val (vm, store) = newViewModel()
        try {
            assertTrue(initDone.await(5, TimeUnit.SECONDS))

            val kp = vm.generateEd25519Keypair()
            assertEquals(kp, vm.generatedHostKeypair.value)

            val draft = HostDraftRequest(
                hostId = null,
                label = "Devbox",
                hostname = "devbox.tailnet.ts.net",
                port = 22,
                username = "jason",
                authType = RemoteHostRecord.AUTH_ED25519_GENERATED,
                defaultWorkspace = "~",
                generatedKeypair = kp,
                importedPrivateKeyPem = null,
                importedPassphrase = null,
            )

            // Render AddRemoteHostSheet with hoisted generatedKeypair: displays public key without regeneration.
            val hoistedKeypair = vm.generatedHostKeypair.value
            val activity1 = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
            activity1.setContent {
                AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                    AddRemoteHostSheet(
                        probeInProgress = false,
                        probeProgress = SshProbeProgress(),
                        lastProbeResult = null,
                        generatedKeypair = hoistedKeypair,
                        onGenerateEd25519Key = vm::generateEd25519Keypair,
                        onVerifyAndSave = {},
                        onDismiss = {},
                    )
                }
            }
            pumpComposeFrames()
            val sheetTexts = collectAllWindowSemanticsNodes(activity1).flatMap { it.textsAndDescs() }
            assertTrue(
                "AddRemoteHostSheet must display hoisted generated public key",
                sheetTexts.contains(kp.publicKeyOpenSsh),
            )

            // Recreate Activity (simulating rotation) with ViewModel-hoisted pendingHostDraft & TOFU state.
            var confirmedDraft: HostDraftRequest? = null
            var confirmedFp: String? = null
            val recreatedKeypair = vm.generatedHostKeypair.value
            val activity2 = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
            activity2.setContent {
                AgyntTheme(preset = AgyntThemePreset.OBSIDIAN) {
                    ProjectsScreen(
                        hosts = emptyList(),
                        pinnedProjects = emptyList(),
                        projectConversations = emptyList(),
                        probeInProgress = false,
                        probeProgress = SshProbeProgress(),
                        lastProbeResult = null,
                        pendingTofuFingerprint = "SHA256:test-host-fp" to "ssh-ed25519",
                        pendingHostDraft = draft,
                        generatedHostKeypair = recreatedKeypair,
                        browsingHost = null,
                        browsingPath = "~",
                        browsingEntries = emptyList(),
                        browsingLoading = false,
                        browsingError = null,
                        statusMessage = null,
                        onGenerateEd25519Key = vm::generateEd25519Keypair,
                        onVerifyAndSaveHost = {},
                        onConfirmTofuAndSave = { d, fp ->
                            confirmedDraft = d
                            confirmedFp = fp
                        },
                        onDismissTofu = vm::dismissTofu,
                        onClearProbeState = vm::clearProbeState,
                        onReverifyHost = {},
                        onDeleteHost = {},
                        onStartHostChat = { _, _, _ -> },
                        onStartCloudChat = {},
                        onPinCloudProject = { _, _ -> },
                        onOpenPinnedProject = {},
                        onDeletePinnedProject = {},
                        onOpenConversation = {},
                        onOpenFolderBrowser = { _, _ -> },
                        onNavigateFolder = {},
                        onCloseFolderBrowser = {},
                        onPinAndOpenFolder = { _, _, _ -> },
                        onClearStatusMessage = {},
                    )
                }
            }
            pumpComposeFrames()

            val tofuTexts = collectAllWindowSemanticsNodes(activity2).flatMap { it.textsAndDescs() }
            assertTrue("TOFU dialog must render after recreation", tofuTexts.contains("Trust SSH host key?"))
            clickNodeWithTextOrDesc(activity2, "Trust & Verify")
            assertEquals(draft, confirmedDraft)
            assertEquals("SHA256:test-host-fp", confirmedFp)

            vm.dismissTofu()
            assertNull(vm.pendingHostDraft.value)
            assertNull(vm.pendingTofuFingerprint.value)

            vm.clearProbeState()
            assertNull(vm.generatedHostKeypair.value)
            assertNull(vm.pendingHostDraft.value)
        } finally {
            store.clear()
        }
    }
}
