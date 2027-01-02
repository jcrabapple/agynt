package us.snakepit.agynt

import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.testing.SynchronousExecutor
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.testing.WorkManagerTestInitHelper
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
import org.robolectric.annotation.Config
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.memory.MemoryConsolidationEngine
import us.snakepit.agynt.memory.MemoryConsolidationMerge
import us.snakepit.agynt.memory.MemoryConsolidationProposal
import us.snakepit.agynt.memory.MemoryConsolidationPrune
import us.snakepit.agynt.memory.ProjectMemoryPromptAssembler
import us.snakepit.agynt.runtime.AgyQuotaSnapshot
import us.snakepit.agynt.runtime.QuotaBucketSnapshot
import us.snakepit.agynt.runtime.QuotaTier
import us.snakepit.agynt.service.IdleMemoryConsolidationScheduler
import us.snakepit.agynt.service.IdleMemoryConsolidationWorker
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = AgyntApp::class)
class LayeredProjectMemoryAndIdleConsolidationTest {

    private lateinit var app: AgyntApp

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        val wmConfig = Configuration.Builder()
            .setMinimumLoggingLevel(Log.DEBUG)
            .setExecutor(SynchronousExecutor())
            .build()
        WorkManagerTestInitHelper.initializeTestWorkManager(app, wmConfig)
        IdleMemoryConsolidationScheduler.resetForTesting()
    }

    @After
    fun tearDown() {
        IdleMemoryConsolidationScheduler.resetForTesting()
        runBlocking { app.mcpInitJob.join() }
        app.onTerminate()
        app.dbHelper.close()
    }

    @Test
    fun resolveProjectSlugDeterministicallyHandlesSshCloudAndFallbackInputs() {
        assertEquals(
            "repo-a",
            AssistantWorkspaceManager.resolveProjectSlug(
                workspacePath = "/home/dev/work/repo-a/",
                hostLabel = "dev-box",
            ),
        )
        assertEquals(
            "agynt",
            AssistantWorkspaceManager.resolveProjectSlug(
                workspacePath = "cloud://jcrabapple/agynt.git",
                hostLabel = "cloud",
            ),
        )
        assertEquals(
            "api-service",
            AssistantWorkspaceManager.resolveProjectSlug(
                cloudProjectName = "org/API_Service",
            ),
        )
        assertEquals(
            "macbook-pro",
            AssistantWorkspaceManager.resolveProjectSlug(
                workspacePath = "~",
                hostLabel = "MacBook Pro",
            ),
        )
        assertEquals(
            "prod-host",
            AssistantWorkspaceManager.resolveProjectSlug(
                workspacePath = "default",
                hostLabel = "prod-host",
            ),
        )
        assertNull(
            AssistantWorkspaceManager.resolveProjectSlug(
                workspacePath = "   ",
                hostLabel = "",
                cloudProjectName = null,
            ),
        )
        assertEquals(
            "projects/repo-a/MEMORY.md",
            AssistantWorkspaceManager.projectMemoryPath("Repo A"),
        )
    }

    @Test
    fun compileMemoryBriefIsolatesProjectMemoriesAndReservesBoundedSlices() {
        val dir = Files.createTempDirectory("agynt-layered-brief").toFile()
        try {
            val mgr = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
            mgr.seedIfMissing()
            mgr.writeFile("USER.md", "# User\n\nPrefer minimal diffs and strict typing.\n")
            mgr.writeFile(
                "MEMORY.md",
                "# Memory\n\n- Global rule: always run gradle tests.\n" + "g".repeat(3500),
            )
            mgr.writeFile(
                "projects/repo-a/MEMORY.md",
                "# Project Memory: repo-a\n\n- Repo A uses Compose Material 3 and Room.\n",
            )
            mgr.writeFile(
                "projects/repo-b/MEMORY.md",
                "# Project Memory: repo-b\n\n- Repo B secret deployment note ONLY_FOR_REPO_B.\n",
            )

            // Even if repo-b is mistakenly present in selectedRelativePaths, repo-a must never see it.
            val brief = mgr.compileMemoryBrief(
                selectedRelativePaths = listOf(
                    "USER.md",
                    "MEMORY.md",
                    "projects/repo-b/MEMORY.md",
                ),
                maxChars = AssistantWorkspaceManager.DEFAULT_MEMORY_BRIEF_MAX_CHARS,
                projectSlug = "repo-a",
            )

            assertTrue(brief.markdown.contains("Prefer minimal diffs and strict typing."))
            assertTrue(brief.markdown.contains("Global rule: always run gradle tests."))
            assertTrue(brief.markdown.contains("Repo A uses Compose Material 3 and Room."))
            assertFalse("Cross-project leakage detected", brief.markdown.contains("ONLY_FOR_REPO_B"))
            assertFalse(brief.includedFiles.contains("projects/repo-b/MEMORY.md"))
            assertTrue(brief.includedFiles.contains("projects/repo-a/MEMORY.md"))
            assertTrue(
                "Brief exceeded budget: ${brief.markdown.length}",
                brief.markdown.length <= AssistantWorkspaceManager.DEFAULT_MEMORY_BRIEF_MAX_CHARS,
            )

            // Verify ProjectMemoryPromptAssembler forwards projectSlug cleanly.
            val assembled = ProjectMemoryPromptAssembler.prependBriefIfNeeded(
                rawPrompt = "Fix the build",
                brief = brief,
                isFirstTurn = true,
                sharingEnabled = true,
                projectSlug = "repo-a",
            )
            assertTrue(assembled.contains("""<personal_memory_brief project="repo-a">"""))
            assertTrue(assembled.contains("Repo A uses Compose Material 3 and Room."))
            assertFalse(assembled.contains("ONLY_FOR_REPO_B"))
            assertTrue(assembled.endsWith("Fix the build"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun appendFactToMemoryRoutesProjectScopeAndGlobalScopeWithRedaction() {
        val dir = Files.createTempDirectory("agynt-scoped-facts").toFile()
        try {
            val mgr = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
            mgr.seedIfMissing()

            mgr.appendFactToMemory(
                factLine = "Repo A builds with token ghp_1234567890abcdefghijklmno",
                projectSlug = "repo-a",
            )

            val projectText = mgr.readFile("projects/repo-a/MEMORY.md")
            val globalTextBefore = mgr.readFile("MEMORY.md")
            assertTrue(projectText.contains("Repo A builds with token"))
            assertFalse(projectText.contains("ghp_1234567890abcdefghijklmno"))
            assertTrue(projectText.contains("[REDACTED"))
            assertFalse(
                "Project-scoped fact must not leak into global MEMORY.md",
                globalTextBefore.contains("Repo A builds with token"),
            )

            mgr.appendFactToMemory(
                factLine = "Global preference: use 4-space indentation",
                projectSlug = null,
            )
            assertTrue(mgr.readFile("MEMORY.md").contains("Global preference: use 4-space indentation"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun multiTargetConsolidationParsesSanitizesAndRoundTripsProposalJson() {
        val rawOutput = """
            ```json
            {
              "merges": [
                {
                  "id": "m1",
                  "target_path": "projects/repo-a/MEMORY.md",
                  "section": "Build",
                  "merged_bullet": "- Run ./gradlew :app:testDebugUnitTest before PRs.",
                  "replaces_bullets": [],
                  "rationale": "Captured from recent repo-a session."
                },
                {
                  "id": "m2",
                  "target_path": "projects/../../etc/passwd",
                  "section": "General",
                  "merged_bullet": "- Traversal target must fail closed to MEMORY.md.",
                  "replaces_bullets": [],
                  "rationale": "Security check."
                }
              ],
              "prunes": [
                {
                  "id": "p1",
                  "target_path": "projects/repo-a/MEMORY.md",
                  "target_bullet": "- Old deprecated flag",
                  "rationale": "No longer used."
                }
              ],
              "skill_drafts": []
            }
            ```
        """.trimIndent()

        val parsed = MemoryConsolidationEngine.parseConsolidationOutput(
            rawStdout = rawOutput,
            sourceDailyFiles = listOf("daily/2026-12-30.md"),
            existingSkillSlugs = emptySet(),
        )
        assertNotNull(parsed)
        assertEquals(2, parsed!!.merges.size)
        assertEquals("projects/repo-a/MEMORY.md", parsed.merges[0].targetPath)
        assertEquals("MEMORY.md", parsed.merges[1].targetPath)
        assertEquals(1, parsed.prunes.size)
        assertEquals("projects/repo-a/MEMORY.md", parsed.prunes[0].targetPath)

        val stamped = parsed.copy(stagedAtMs = 1_700_000_000_000L, source = MemoryConsolidationEngine.SOURCE_IDLE)
        val encoded = MemoryConsolidationEngine.encodeProposal(stamped)
        val decoded = MemoryConsolidationEngine.decodeProposal(encoded)
        assertNotNull(decoded)
        assertEquals(stamped, decoded)
    }

    @Test
    fun zipExportImportIncludesProjectsAndBlocksPathTraversalAndSymlinks() {
        val dir = Files.createTempDirectory("agynt-zip-projects").toFile()
        try {
            val sourceMgr = AssistantWorkspaceManager(File(dir, "src"), File(dir, "agents/src.md"))
            sourceMgr.seedIfMissing()
            sourceMgr.writeFile("projects/repo-a/MEMORY.md", "# Project Memory: repo-a\n\n- Keep exports clean.\n")
            sourceMgr.saveStagedConsolidationProposal(
                MemoryConsolidationProposal(
                    sourceDailyFiles = listOf("daily/2026-12-30.md"),
                    merges = listOf(
                        MemoryConsolidationMerge(
                            id = "m1",
                            section = "Notes",
                            mergedBullet = "- Transient staged item",
                            replacesBullets = emptyList(),
                            rationale = "Should not be exported in ZIP",
                            targetPath = "projects/repo-a/MEMORY.md",
                        ),
                    ),
                    prunes = emptyList(),
                    skillDrafts = emptyList(),
                    stagedAtMs = 1234L,
                    source = MemoryConsolidationEngine.SOURCE_IDLE,
                ),
            )

            val exportedBytes = ByteArrayOutputStream().use { baos ->
                sourceMgr.exportZip(baos)
                baos.toByteArray()
            }
            val targetMgr = AssistantWorkspaceManager(File(dir, "dst"), File(dir, "agents/dst.md"))
            targetMgr.seedIfMissing()
            val importedCount = targetMgr.importZip(ByteArrayInputStream(exportedBytes))
            assertTrue(importedCount > 0)
            assertTrue(targetMgr.readFile("projects/repo-a/MEMORY.md").contains("Keep exports clean."))
            assertNull(
                "Transient staged proposal JSON must not be included in ZIP export",
                targetMgr.loadStagedConsolidationProposal(),
            )

            // Build malicious ZIP with path traversal inside projects/
            val maliciousZip = ByteArrayOutputStream().use { baos ->
                ZipOutputStream(baos).use { zos ->
                    zos.putNextEntry(ZipEntry("projects/../../escaped.md"))
                    zos.write("# Escaped".toByteArray())
                    zos.closeEntry()
                }
                baos.toByteArray()
            }
            val thrown = runCatching { targetMgr.importZip(ByteArrayInputStream(maliciousZip)) }.exceptionOrNull()
            assertTrue("Path traversal ZIP must be rejected with SecurityException", thrown is SecurityException)
            assertFalse("Path traversal file must not be written", File(dir, "escaped.md").exists())

            val safeProjectZip = ByteArrayOutputStream().use { baos ->
                ZipOutputStream(baos).use { zos ->
                    zos.putNextEntry(ZipEntry("projects/repo-safe/MEMORY.md"))
                    zos.write("# Safe\n\n- Allowed.\n".toByteArray())
                    zos.closeEntry()
                }
                baos.toByteArray()
            }
            targetMgr.importZip(ByteArrayInputStream(safeProjectZip))
            assertTrue(targetMgr.readFile("projects/repo-safe/MEMORY.md").contains("Allowed."))

            // Verify symlink inside projects/ is blocked on list
            val externalSecret = File(dir, "outside.md").apply { writeText("TOP SECRET") }
            val symlinkDir = File(dir, "dst/projects/evil-link").apply { mkdirs() }
            val symlinkFile = File(symlinkDir, "MEMORY.md")
            Files.createSymbolicLink(symlinkFile.toPath(), externalSecret.toPath())
            val listedPaths = targetMgr.listFiles().map { it.relativePath }
            assertFalse("Symlinked project memory must not be listed", listedPaths.contains("projects/evil-link/MEMORY.md"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun idleConsolidationConstraintsRequireUnmeteredWifiAndCharging() {
        val constraints = IdleMemoryConsolidationScheduler.buildIdleConstraints()
        assertEquals(NetworkType.UNMETERED, constraints.requiredNetworkType)
        assertTrue(constraints.requiresCharging())
    }

    @Test
    fun idleConsolidationWorkerDefersWhenFiveHourQuotaIsCritical() = runBlocking {
        app.preferences.setAutoConsolidateIdle(true)
        app.workspaceManager.appendDailyLog("2026-12-30", "10:00 · Session", "- Learned something durable.")

        var runnerCalled = false
        IdleMemoryConsolidationScheduler.clockMs = { 1_700_000_000_000L }
        IdleMemoryConsolidationScheduler.quotaSnapshotProvider = {
            AgyQuotaSnapshot(
                geminiFiveHour = QuotaBucketSnapshot(
                    id = "gemini_5h",
                    name = "Gemini 5h",
                    window = "5h",
                    remainingPercent = 5.0,
                    resetTimeIso = null,
                    tier = QuotaTier.CRITICAL,
                ),
                geminiWeekly = null,
                thirdPartyFiveHour = null,
                thirdPartyWeekly = null,
                fetchedAtIso = null,
            )
        }
        IdleMemoryConsolidationScheduler.consolidationRunner = { _, _, _, _, _ ->
            runnerCalled = true
            null
        }

        val worker = TestListenableWorkerBuilder<IdleMemoryConsolidationWorker>(app).build()
        val result = worker.doWork()
        assertEquals(ListenableWorker.Result.retry(), result)
        assertFalse("Runner must not execute when quota is CRITICAL", runnerCalled)
        assertNull(app.workspaceManager.loadStagedConsolidationProposal())
    }

    @Test
    fun idleConsolidationWorkerSkipsWhenNoNewDailyLogEntriesExist() = runBlocking {
        app.preferences.setAutoConsolidateIdle(true)
        app.workspaceManager.appendDailyLog("2026-12-30", "10:00 · Session", "- Durable fact.")
        val logs = app.workspaceManager.listRecentDailyLogContents(limit = 7)
        val watermark = MemoryConsolidationEngine.computeDailyLogsWatermark(logs)
        app.preferences.setLastIdleConsolidationWatermark(watermark)

        var runnerCalled = false
        IdleMemoryConsolidationScheduler.quotaSnapshotProvider = { null }
        IdleMemoryConsolidationScheduler.consolidationRunner = { _, _, _, _, _ ->
            runnerCalled = true
            null
        }

        val worker = TestListenableWorkerBuilder<IdleMemoryConsolidationWorker>(app).build()
        val result = worker.doWork()
        assertEquals(ListenableWorker.Result.success(), result)
        assertFalse("Worker must skip when daily log watermark has not changed", runnerCalled)
    }

    @Test
    fun idleConsolidationWorkerStagesProposalWithoutModifyingMemoryFiles() = runBlocking {
        app.preferences.setAutoConsolidateIdle(true)
        app.preferences.setLastIdleConsolidationWatermark("")
        app.workspaceManager.writeFile("MEMORY.md", "# Memory\n\n- Original global entry.\n")
        app.workspaceManager.writeFile("projects/repo-a/MEMORY.md", "# Project Memory: repo-a\n\n- Original repo-a entry.\n")
        app.workspaceManager.appendDailyLog("2026-12-30", "11:00 · Repo A", "- Repo A uses Compose Material 3.")

        val globalBefore = app.workspaceManager.readFile("MEMORY.md")
        val projectBefore = app.workspaceManager.readFile("projects/repo-a/MEMORY.md")

        var callbackInvoked = false
        app.onStagedConsolidationChanged = { callbackInvoked = true }
        IdleMemoryConsolidationScheduler.clockMs = { 1_700_000_123_000L }
        IdleMemoryConsolidationScheduler.quotaSnapshotProvider = {
            AgyQuotaSnapshot(
                geminiFiveHour = QuotaBucketSnapshot(
                    id = "gemini_5h",
                    name = "Gemini 5h",
                    window = "5h",
                    remainingPercent = 85.0,
                    resetTimeIso = null,
                    tier = QuotaTier.HEALTHY,
                ),
                geminiWeekly = null,
                thirdPartyFiveHour = null,
                thirdPartyWeekly = null,
                fetchedAtIso = null,
            )
        }
        IdleMemoryConsolidationScheduler.consolidationRunner = { _, _, _, _, _ ->
            MemoryConsolidationProposal(
                sourceDailyFiles = listOf("daily/2026-12-30.md"),
                merges = listOf(
                    MemoryConsolidationMerge(
                        id = "m1",
                        section = "Architecture",
                        mergedBullet = "- Repo A uses Compose Material 3.",
                        replacesBullets = emptyList(),
                        rationale = "Distilled from daily log.",
                        targetPath = "projects/repo-a/MEMORY.md",
                    ),
                ),
                prunes = emptyList(),
                skillDrafts = emptyList(),
            )
        }

        val worker = TestListenableWorkerBuilder<IdleMemoryConsolidationWorker>(app).build()
        val result = worker.doWork()
        assertEquals(ListenableWorker.Result.success(), result)
        assertTrue(callbackInvoked)

        // Guardrail: background worker must NEVER write directly to MEMORY.md or projects/*/MEMORY.md.
        assertEquals(globalBefore, app.workspaceManager.readFile("MEMORY.md"))
        assertEquals(projectBefore, app.workspaceManager.readFile("projects/repo-a/MEMORY.md"))

        val staged = app.workspaceManager.loadStagedConsolidationProposal()
        assertNotNull(staged)
        assertEquals(MemoryConsolidationEngine.SOURCE_IDLE, staged!!.source)
        assertEquals(1_700_000_123_000L, staged.stagedAtMs)
        assertEquals(1, staged.merges.size)
        assertEquals("projects/repo-a/MEMORY.md", staged.merges.first().targetPath)
    }

    @Test
    fun idleConsolidationSchedulerEnqueuesAndCancelsUniquePeriodicWork() {
        val workManager = WorkManager.getInstance(app)
        IdleMemoryConsolidationScheduler.sync(app, enabled = true)
        val enqueued = workManager.getWorkInfosForUniqueWork(IdleMemoryConsolidationScheduler.UNIQUE_WORK_NAME).get()
        assertTrue(enqueued.isNotEmpty())
        assertEquals(WorkInfo.State.ENQUEUED, enqueued.first().state)

        IdleMemoryConsolidationScheduler.sync(app, enabled = false)
        val cancelled = workManager.getWorkInfosForUniqueWork(IdleMemoryConsolidationScheduler.UNIQUE_WORK_NAME).get()
        assertTrue(cancelled.isEmpty() || cancelled.all { it.state == WorkInfo.State.CANCELLED })
    }
}
