package us.snakepit.agynt

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.data.RemoteHostRecord
import us.snakepit.agynt.data.RemoteHostStore
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.memory.ProjectMemoryPromptAssembler
import us.snakepit.agynt.memory.SessionDistillationEngine
import java.io.File
import java.nio.file.Files

class ProjectMemoryAndDistillationTest {

    @Test
    fun compileMemoryBriefIncludesSelectedFilesEnforcesBudgetAndRedactsSecrets() {
        val dir = Files.createTempDirectory("agynt-brief").toFile()
        try {
            val mgr = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
            mgr.seedIfMissing()
            mgr.writeFile(
                "USER.md",
                "# User\n\nPrefer Kotlin coroutines and concise diffs.\nAPI_KEY=super_secret_123456\n",
            )
            mgr.writeFile(
                "MEMORY.md",
                "# Memory\n\n- Zero-gateway SSH architecture.\n- Token: ghp_1234567890abcdefghijklmno\n",
            )
            mgr.createNote("Kotlin Style", "# Kotlin Style\n\nUse StateFlow for UI state.\n")

            val brief = mgr.compileMemoryBrief(
                selectedRelativePaths = listOf("USER.md", "MEMORY.md", "notes/kotlin-style.md"),
                maxChars = 4_096,
            )
            assertEquals(listOf("USER.md", "MEMORY.md", "notes/kotlin-style.md"), brief.includedFiles)
            assertTrue(brief.markdown.contains("Prefer Kotlin coroutines"))
            assertTrue(brief.markdown.contains("Zero-gateway SSH architecture"))
            assertTrue(brief.markdown.contains("Use StateFlow for UI state"))
            assertFalse("Secret API key must be redacted", brief.markdown.contains("super_secret_123456"))
            assertFalse("GitHub token must be redacted", brief.markdown.contains("ghp_1234567890abcdefghijklmno"))
            assertTrue(brief.markdown.contains("[REDACTED"))
            assertFalse(brief.wasTruncated)

            // Enforce strict budget truncation
            val longNote = "# Large\n\n" + "a".repeat(2_000)
            mgr.createNote("Huge", longNote)
            val bounded = mgr.compileMemoryBrief(
                selectedRelativePaths = listOf("USER.md", "notes/huge.md"),
                maxChars = 400,
            )
            assertTrue("Brief must stay within strict char budget", bounded.charCount <= 400)
            assertTrue(bounded.wasTruncated)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun promptAssemblerInjectsOnlyOnFirstTurnWhenEnabledAndSendsRawWhenDisabled() {
        val dir = Files.createTempDirectory("agynt-asm").toFile()
        try {
            val mgr = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
            mgr.seedIfMissing()
            mgr.writeFile("USER.md", "# User\n\nAlways write JUnit4 tests.\n")
            mgr.writeFile("MEMORY.md", "# Memory\n\n- Target Android API 36.\n")
            val brief = mgr.compileMemoryBrief()
            val rawPrompt = "Switch the reconnect timer to exponential backoff"

            val firstTurnEnabled = ProjectMemoryPromptAssembler.prependBriefIfNeeded(
                rawPrompt = rawPrompt,
                brief = brief,
                isFirstTurn = true,
                sharingEnabled = true,
            )
            assertTrue(firstTurnEnabled.contains("<personal_memory_brief>"))
            assertTrue(firstTurnEnabled.contains("Always write JUnit4 tests."))
            assertTrue(firstTurnEnabled.contains("Target Android API 36."))
            assertTrue(firstTurnEnabled.endsWith(rawPrompt))

            val disabledPrompt = ProjectMemoryPromptAssembler.prependBriefIfNeeded(
                rawPrompt = rawPrompt,
                brief = brief,
                isFirstTurn = true,
                sharingEnabled = false,
            )
            assertEquals("Disabled sharing must send raw prompt only", rawPrompt, disabledPrompt)

            val secondTurnPrompt = ProjectMemoryPromptAssembler.prependBriefIfNeeded(
                rawPrompt = rawPrompt,
                brief = brief,
                isFirstTurn = false,
                sharingEnabled = true,
            )
            assertEquals("Subsequent turns must not re-inject memory brief", rawPrompt, secondTurnPrompt)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun appendDailyLogCreatesAndAppendsAndShowsInMindFileList() {
        val dir = Files.createTempDirectory("agynt-daily").toFile()
        try {
            val mgr = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
            mgr.seedIfMissing()

            val first = mgr.appendDailyLog(
                dateStr = "2026-12-29",
                heading = "14:10 · Refactor SSH transport (workstation · agynt)",
                bodyMarkdown = "- Switched reconnect loop to jittered exponential backoff.",
            )
            assertEquals("daily/2026-12-29.md", first.relativePath)
            assertEquals("daily", first.category)

            mgr.appendDailyLog(
                dateStr = "2026-12-29",
                heading = "16:30 · Cloud CI fix (Cloud · repo)",
                bodyMarkdown = "- Fixed flaky Robolectric setup.",
            )

            val content = mgr.readFile("daily/2026-12-29.md")
            assertTrue(content.contains("# Daily Log — 2026-12-29"))
            assertTrue(content.contains("14:10 · Refactor SSH transport"))
            assertTrue(content.contains("16:30 · Cloud CI fix"))

            val listed = mgr.listFiles()
            assertTrue(listed.any { it.relativePath == "daily/2026-12-29.md" && it.category == "daily" })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun appendFactToMemoryAppendsCleanlyWithoutOverwritingExistingContent() {
        val dir = Files.createTempDirectory("agynt-mem-append").toFile()
        try {
            val mgr = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
            mgr.seedIfMissing()
            mgr.writeFile("MEMORY.md", "# Memory\n\n- Existing preference.\n")

            mgr.appendFactToMemory("Use jittered exponential backoff for SSH reconnects.")

            val updated = mgr.readFile("MEMORY.md")
            assertTrue(updated.contains("- Existing preference."))
            assertTrue(updated.contains("- Use jittered exponential backoff for SSH reconnects."))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun sessionDistillationEngineRedactsTranscriptAndParsesJsonAndFallback() {
        val items = listOf(
            TimelineItem.UserMessage("u1", "Fix SSH reconnect using token sk-1234567890abcdefghij"),
            TimelineItem.AssistantMessage("a1", "Updated SshTransportClient.kt with exponential backoff."),
        )
        val prompt = SessionDistillationEngine.buildDistillationPrompt(
            title = "Refactor SSH transport",
            targetLabel = "workstation · agynt",
            items = items,
        )
        assertFalse(prompt.contains("sk-1234567890abcdefghij"))
        assertTrue(prompt.contains("[REDACTED_KEY]"))

        val cliJson = """
            {
              "status": "SUCCESS",
              "response": "{\"daily_summary\": \"- Switched SSH reconnect to jittered backoff.\", \"suggested_memory_facts\": [\"Prefer 1s base and 30s cap for reconnect timers.\"]}"
            }
        """.trimIndent()
        val parsed = SessionDistillationEngine.parseDistillationOutput(cliJson)
        assertNotNull(parsed)
        assertTrue(parsed!!.dailySummaryMarkdown.contains("jittered backoff"))
        assertEquals(listOf("Prefer 1s base and 30s cap for reconnect timers."), parsed.suggestedMemoryFacts)

        val fallback = SessionDistillationEngine.buildFallbackDistillation("Refactor SSH", items)
        assertTrue(fallback.dailySummaryMarkdown.contains("Goal:"))
        assertTrue(fallback.dailySummaryMarkdown.contains("Outcome:"))
        assertFalse(fallback.dailySummaryMarkdown.contains("sk-1234567890abcdefghij"))
    }
}

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class ProjectMemoryPersistenceTest {

    @Test
    fun persistsPerHostAndCloudMemorySharingDefaults() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val helper = AgyntDbHelper(context)
        val hostStore = RemoteHostStore(helper)
        val prefs = AgyntPreferences(context)
        try {
            val host = RemoteHostRecord(
                hostId = "h_mem_test",
                label = "Workstation",
                hostname = "ws.local",
                port = 22,
                username = "dev",
                authType = RemoteHostRecord.AUTH_TAILSCALE_SSH,
                shareMemoryByDefault = true,
                createdAt = "2026-12-29T12:00:00Z",
            )
            hostStore.upsertHost(host)
            assertTrue(hostStore.getHost("h_mem_test")!!.shareMemoryByDefault)

            hostStore.updateHostMemorySharing("h_mem_test", false)
            assertFalse(hostStore.getHost("h_mem_test")!!.shareMemoryByDefault)

            hostStore.updateHostMemorySharing("h_mem_test", true)
            assertTrue(hostStore.getHost("h_mem_test")!!.shareMemoryByDefault)

            assertTrue(prefs.cloudShareMemoryByDefault.value)
            prefs.setCloudShareMemoryByDefault(false)
            assertFalse(prefs.cloudShareMemoryByDefault.value)

            assertFalse(prefs.autoDistillProjectSessions.value)
            prefs.setAutoDistillProjectSessions(true)
            assertTrue(prefs.autoDistillProjectSessions.value)
        } finally {
            helper.close()
        }
    }
}
