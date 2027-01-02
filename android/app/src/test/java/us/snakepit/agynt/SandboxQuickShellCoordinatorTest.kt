package us.snakepit.agynt

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.data.BuiltinPersonas
import us.snakepit.agynt.data.PersonaStore
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.memory.SandboxFileEntry
import us.snakepit.agynt.memory.SandboxFileType
import us.snakepit.agynt.runtime.ProcessResult
import us.snakepit.agynt.runtime.ProotRuntimeManager
import us.snakepit.agynt.ui.KeystrokeIoCoordinator
import us.snakepit.agynt.ui.PendingUndoAction
import us.snakepit.agynt.ui.RemoteFilesFetchOutcome
import us.snakepit.agynt.ui.controllers.MindMemoryCoordinator
import us.snakepit.agynt.ui.controllers.NoticeScope
import us.snakepit.agynt.ui.controllers.NoticeSeverity
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class, sdk = [34])
class SandboxQuickShellCoordinatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var app: AgyntApp
    private lateinit var testRoot: File
    private lateinit var scope: CoroutineScope
    private lateinit var dbHelper: AgyntDbHelper
    private lateinit var preferences: AgyntPreferences
    private lateinit var workspaceManager: AssistantWorkspaceManager
    private lateinit var personaStore: PersonaStore
    private lateinit var runtimeManager: ProotRuntimeManager
    private val notices = CopyOnWriteArrayList<Triple<NoticeScope, String, NoticeSeverity?>>()
    private val pendingUndos = CopyOnWriteArrayList<PendingUndoAction>()

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        app.deleteDatabase(AgyntDbHelper.DB_NAME)
        app.getSharedPreferences("agynt_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        testRoot = tempFolder.newFolder("sandbox_coord_test")
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        dbHelper = AgyntDbHelper(app)
        preferences = AgyntPreferences(app)
        workspaceManager = AssistantWorkspaceManager(
            workspaceDir = File(testRoot, "root/agynt"),
            agentFile = File(testRoot, "root/.gemini/config/agents/agynt.md"),
        )
        workspaceManager.seedIfMissing()
        personaStore = PersonaStore(dbHelper)
        personaStore.seedBuiltinsIfMissing()
        runtimeManager = ProotRuntimeManager(app)
        notices.clear()
        pendingUndos.clear()
    }

    @After
    fun tearDown() {
        scope.cancel()
        dbHelper.close()
        runBlocking { app.mcpInitJob.join() }
        app.mcpServer.stop()
    }

    private fun createCoordinator(): MindMemoryCoordinator {
        val keystroke = KeystrokeIoCoordinator(
            scope = scope,
            ioDispatcher = Dispatchers.IO,
            searchMemory = { q -> workspaceManager.search(q) },
            onMemorySearchResults = {},
            fetchRemoteFiles = { RemoteFilesFetchOutcome.Success(emptyList()) },
            onRemoteFilesLoading = {},
            onRemoteFilesResult = {},
            onRemoteFilesError = {},
            persistDraft = { _, _, _ -> },
            deleteDraft = {},
        )
        return MindMemoryCoordinator(
            app = app,
            scope = scope,
            ioDispatcher = Dispatchers.IO,
            workspaceManager = workspaceManager,
            personaStore = personaStore,
            runtimeManager = runtimeManager,
            preferences = preferences,
            keystrokeCoordinator = keystroke,
            queryUriDisplayName = { null },
            initialPersonaSlug = BuiltinPersonas.SLUG_AGYNT,
            onActivePersonaToolGroupsChanged = {},
            onActivePersonaSlugChanged = {},
            onSyncPersonasToWorkspace = {},
            onSwitchPersonaRequested = {},
            onEnsureLocalPersonaController = {},
            onSoulRestoredFromImport = {},
            onPersonalizationCompleted = {},
            activeSessionSnapshot = { Triple("Chat", "assistant_local", emptyList()) },
            activeConversationIdProvider = { "conv_1" },
            activeHostLabelProvider = { null },
            activeWorkspacePathProvider = { null },
            onPendingUndoAction = { pendingUndos.add(it) },
            emitNotice = { s, msg, sev -> notices.add(Triple(s, msg, sev)) },
        )
    }

    private fun waitUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!predicate() && System.currentTimeMillis() < deadline) {
            Thread.sleep(15)
        }
        assertTrue("Condition not met within ${timeoutMs}ms", predicate())
    }

    @Test
    fun quickShellRunsInActiveGuestCwdWithTimeoutRedactsSecretsAndTracksHistory() {
        File(testRoot, "root/agynt/reports").mkdirs()
        var capturedCmd: List<String>? = null
        var capturedCwd: String? = null
        var capturedTimeout: Long? = null

        runtimeManager.prootRunner = { cmd, cwd, timeoutMs ->
            capturedCmd = cmd
            capturedCwd = cwd
            capturedTimeout = timeoutMs
            ProcessResult(
                exitCode = 0,
                stdout = "token=sk-1234567890abcdef123456\nAuthorization: Bearer supersecretbearertoken123456\n",
                stderr = "GH_TOKEN=ghp_abcdefghijklmnopqrstuvwxyz123456\n",
            )
        }

        val coord = createCoordinator()
        coord.navigateSandboxDirectory("reports")
        waitUntil { coord.sandboxState.value.currentDir == "reports" && !coord.sandboxState.value.isLoading }

        coord.setQuickShellTimeout(60)
        coord.runQuickShellCommand("ls -la")
        waitUntil { !coord.sandboxState.value.shellRunning && coord.sandboxState.value.lastShellResult != null }

        assertEquals(listOf("/bin/sh", "-c", "ls -la"), capturedCmd)
        assertEquals("/root/agynt/reports", capturedCwd)
        assertEquals(60_000L, capturedTimeout)

        val res = coord.sandboxState.value.lastShellResult!!
        assertEquals(0, res.exitCode)
        assertTrue(res.durationMs >= 0L)
        assertFalse("Secret key must be redacted from stdout", res.stdout.contains("sk-1234567890abcdef123456"))
        assertFalse("Bearer token must be redacted from stdout", res.stdout.contains("supersecretbearertoken123456"))
        assertFalse("GitHub token must be redacted from stderr", res.stderr.contains("ghp_abcdefghijklmnopqrstuvwxyz123456"))
        assertTrue(res.stdout.contains("[REDACTED"))
        assertTrue(res.stderr.contains("[REDACTED"))
        assertEquals(listOf("ls -la"), coord.sandboxState.value.shellHistory)
    }

    @Test
    fun deleteSandboxEntryEmitsUndoAndExternalSymlinkPreviewFailsSafely() {
        val outside = File(testRoot, "outside.txt").apply { writeText("secret") }
        val wsFile = File(testRoot, "root/agynt/report.txt").apply { writeText("hello report") }
        Files.createSymbolicLink(File(testRoot, "root/agynt/badlink.txt").toPath(), outside.toPath())

        val coord = createCoordinator()
        coord.refreshSandboxDirectory("")
        waitUntil { !coord.sandboxState.value.isLoading && coord.sandboxState.value.entries.isNotEmpty() }

        // Tapping external symlink sets a clear user-facing preview error
        coord.openSandboxFilePreview(
            SandboxFileEntry(
                name = "badlink.txt",
                relativePath = "badlink.txt",
                isDirectory = false,
                sizeBytes = 0L,
                fileType = SandboxFileType.BINARY,
                typeLabel = "Symlink",
                isProtected = false,
                lastModifiedMs = 0L,
                isSymlink = true,
            ),
        )
        waitUntil { !coord.sandboxState.value.previewLoading && coord.sandboxState.value.previewError != null }
        assertTrue(coord.sandboxState.value.previewError!!.contains("symlink", ignoreCase = true))

        // Deleting non-core file emits PendingUndoAction.SandboxFile and can be restored
        coord.deleteSandboxEntry("report.txt")
        waitUntil { pendingUndos.isNotEmpty() }
        assertFalse(wsFile.exists())

        val undo = pendingUndos.first() as PendingUndoAction.SandboxFile
        assertNotNull(undo)
        assertEquals("report.txt", undo.relativePath)

        coord.restoreDeletedSandboxFile(undo.relativePath, undo.bytes)
        assertTrue(wsFile.exists())
        assertEquals("hello report", wsFile.readText())
    }
}
