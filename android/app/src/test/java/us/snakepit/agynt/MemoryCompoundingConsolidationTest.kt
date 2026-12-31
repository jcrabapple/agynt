package us.snakepit.agynt

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import us.snakepit.agynt.acp.TimelineItem
import us.snakepit.agynt.data.AgyntDbHelper
import us.snakepit.agynt.data.ConversationRecord
import us.snakepit.agynt.data.ConversationStore
import us.snakepit.agynt.data.PhoneToolGroup
import us.snakepit.agynt.data.ReminderStore
import us.snakepit.agynt.data.RemoteHostStore
import us.snakepit.agynt.data.ShareInboxStore
import us.snakepit.agynt.mcp.ActionGuardBroker
import us.snakepit.agynt.mcp.AndroidPhoneToolBackend
import us.snakepit.agynt.mcp.PhoneToolBackend
import us.snakepit.agynt.mcp.PhoneToolRegistry
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.memory.DraftSkillCandidate
import us.snakepit.agynt.memory.MemoryConsolidationEngine
import us.snakepit.agynt.memory.MemoryConsolidationMerge
import us.snakepit.agynt.memory.MemoryConsolidationPrune
import us.snakepit.agynt.memory.ProjectMemoryPromptAssembler
import java.io.File
import java.nio.file.Files

class MemoryCompoundingConsolidationTest {

    @Test
    fun listSelectableBriefFilesIncludesUpToThreeMostRecentDailyLogsAndRedactsPreview() {
        val dir = Files.createTempDirectory("agynt-daily-brief-list").toFile()
        try {
            val mgr = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
            mgr.seedIfMissing()
            mgr.createNote("Deploy Notes", "# Deploy Notes\n\nAlways run tests.\n")
            mgr.appendDailyLog("2026-12-25", "09:00 · Oldest", "- Oldest entry.")
            mgr.appendDailyLog("2026-12-26", "09:00 · Older", "- Older entry.")
            mgr.appendDailyLog("2026-12-27", "09:00 · Day 1", "- Fixed Gradle caching.")
            mgr.appendDailyLog("2026-12-28", "10:00 · Day 2", "- Verified SSH reconnect.")
            mgr.appendDailyLog("2026-12-29", "14:00 · Day 3", "- Token ghp_1234567890abcdefghijklmno rotated.")

            val available = mgr.listSelectableBriefFiles()
            val dailyFiles = available.filter { it.relativePath.startsWith("daily/") }
            assertEquals(
                listOf("daily/2026-12-29.md", "daily/2026-12-28.md", "daily/2026-12-27.md"),
                dailyFiles.map { it.relativePath },
            )
            assertTrue(dailyFiles.none { it.isDefaultSelected })

            val preview = mgr.readRedactedPreview("daily/2026-12-29.md")
            assertFalse("Daily preview must redact secrets", preview.contains("ghp_1234567890abcdefghijklmno"))
            assertTrue(preview.contains("[REDACTED"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun compileMemoryBriefPrioritizesUserAndMemoryBeforeDailyLogsWithinBudget() {
        val dir = Files.createTempDirectory("agynt-daily-brief-compile").toFile()
        try {
            val mgr = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
            mgr.seedIfMissing()
            mgr.writeFile("USER.md", "# User\n\nPrefer concise Kotlin diffs.\n")
            mgr.writeFile("MEMORY.md", "# Memory\n\n- Keep zero-gateway SSH architecture.\n")
            mgr.appendDailyLog(
                dateStr = "2026-12-29",
                heading = "11:00 · On-Device",
                bodyMarkdown = "- Decided to use FTS5 search with key sk-1234567890abcdefghij.\n" + "x".repeat(600),
            )

            // Even if daily log is passed first in selection, USER.md and MEMORY.md must be prioritized.
            val brief = mgr.compileMemoryBrief(
                selectedRelativePaths = listOf("daily/2026-12-29.md", "MEMORY.md", "USER.md"),
                maxChars = 400,
            )
            assertEquals("USER.md", brief.includedFiles[0])
            assertEquals("MEMORY.md", brief.includedFiles[1])
            assertTrue(brief.markdown.contains("Prefer concise Kotlin diffs."))
            assertTrue(brief.markdown.contains("Keep zero-gateway SSH architecture."))
            assertTrue("Must enforce strict budget", brief.charCount <= 400)
            assertTrue(brief.wasTruncated)

            // Full 4 KB budget includes daily log inside <personal_memory_brief> with secrets redacted.
            val fullBrief = mgr.compileMemoryBrief(
                selectedRelativePaths = listOf("USER.md", "MEMORY.md", "daily/2026-12-29.md"),
                maxChars = AssistantWorkspaceManager.DEFAULT_MEMORY_BRIEF_MAX_CHARS,
            )
            assertEquals(listOf("USER.md", "MEMORY.md", "daily/2026-12-29.md"), fullBrief.includedFiles)
            val prompt = ProjectMemoryPromptAssembler.prependBriefIfNeeded(
                rawPrompt = "Continue today's work",
                brief = fullBrief,
                isFirstTurn = true,
                sharingEnabled = true,
            )
            assertTrue(prompt.contains("<personal_memory_brief>"))
            assertTrue(prompt.contains("### daily/2026-12-29.md"))
            assertFalse(prompt.contains("sk-1234567890abcdefghij"))
            assertTrue(prompt.contains("[REDACTED_KEY]"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun consolidationEngineRedactsPromptsParsesProposalsAndAppliesOnlyApprovedEdits() {
        val rawMemory = """
            # Memory

            - Prefer Compose previews before push
            - Always run unit tests before push
            - Temp staging host 10.0.4.12 (unused 45d)
            - Keep Android API 36 target
            - Secret API_KEY=super_secret_987654
        """.trimIndent()
        val dailyLogs = listOf(
            "daily/2026-12-29.md" to "## 14:00 · Deploy\n- Ran ./gradlew testDebugUnitTest with token ghp_1234567890abcdefghijklmno",
        )

        val prompt = MemoryConsolidationEngine.buildConsolidationPrompt(
            memoryMarkdown = rawMemory,
            dailyLogs = dailyLogs,
            existingSkillSlugs = setOf("skill-creator"),
        )
        assertFalse(prompt.contains("super_secret_987654"))
        assertFalse(prompt.contains("ghp_1234567890abcdefghijklmno"))
        assertTrue(prompt.contains("Do NOT edit or create any files yourself"))

        val cliOutput = """
            {
              "status": "SUCCESS",
              "response": "{\"merges\":[{\"section\":\"Preferences\",\"merged_bullet\":\"Prefer Compose previews and unit tests before push\",\"replaces_bullets\":[\"Prefer Compose previews before push\",\"Always run unit tests before push\"],\"rationale\":\"Combines 2 entries from daily/2026-12-29.md\"}],\"prunes\":[{\"target_bullet\":\"Temp staging host 10.0.4.12 (unused 45d)\",\"rationale\":\"Unused staging host\"}],\"skill_drafts\":[{\"slug\":\"deploy-staging\",\"name\":\"Deploy Staging\",\"description\":\"Run tests and deploy staging\",\"rationale\":\"Detected 3 times in recent SSH sessions\",\"instructions\":\"1. Run ./gradlew testDebugUnitTest\\n2. Tag release\\n3. Trigger staging deploy\"},{\"slug\":\"skill-creator\",\"name\":\"Duplicate\",\"description\":\"Should be filtered\",\"rationale\":\"Already exists\",\"instructions\":\"1. Duplicate\"}]}"
            }
        """.trimIndent()

        val proposal = MemoryConsolidationEngine.parseConsolidationOutput(
            rawStdout = cliOutput,
            sourceDailyFiles = listOf("daily/2026-12-29.md"),
            existingSkillSlugs = setOf("skill-creator"),
        )
        assertNotNull(proposal)
        assertEquals(1, proposal!!.merges.size)
        assertEquals(1, proposal.prunes.size)
        assertEquals("Existing skill slug must be filtered", 1, proposal.skillDrafts.size)
        assertEquals("deploy-staging", proposal.skillDrafts.first().slug)

        // Approving only the merge leaves the pruned item untouched.
        val mergeOnly = MemoryConsolidationEngine.applyApprovedEditsToMemory(
            existingMemoryMarkdown = rawMemory,
            approvedMerges = proposal.merges,
            approvedPrunes = emptyList(),
        )
        assertTrue(mergeOnly.contains("- Prefer Compose previews and unit tests before push"))
        assertFalse(mergeOnly.contains("- Prefer Compose previews before push"))
        assertFalse(mergeOnly.contains("- Always run unit tests before push"))
        assertTrue("Unapproved prune must remain", mergeOnly.contains("- Temp staging host 10.0.4.12 (unused 45d)"))
        assertTrue("Unrelated bullet must remain", mergeOnly.contains("- Keep Android API 36 target"))

        // Approving both merge and prune applies both cleanly.
        val bothApplied = MemoryConsolidationEngine.applyApprovedEditsToMemory(
            existingMemoryMarkdown = rawMemory,
            approvedMerges = proposal.merges,
            approvedPrunes = proposal.prunes,
        )
        assertFalse(bothApplied.contains("Temp staging host 10.0.4.12"))
        assertTrue(bothApplied.contains("- Prefer Compose previews and unit tests before push"))
        assertTrue(bothApplied.contains("- Keep Android API 36 target"))
    }

    @Test
    fun consolidationFallbackDetectsDuplicateBulletsWithoutEditingFiles() {
        val dupMemory = """
            # Memory

            - Use StateFlow for UI state
            - Keep diffs focused
            - use stateflow for ui state
        """.trimIndent()
        val fallback = MemoryConsolidationEngine.buildFallbackProposal(dupMemory, emptyList())
        assertEquals(1, fallback.merges.size)
        assertTrue(fallback.prunes.isEmpty())
        assertTrue(fallback.skillDrafts.isEmpty())
    }

    @Test
    fun conversationsSearchToolIsReadOnlyInDeviceAndNotesAndEnforcesPermissionsAndRedaction() = runBlocking {
        var enabledGroups = setOf(PhoneToolGroup.DEVICE_AND_NOTES)
        val backend = object : PhoneToolBackend {
            override fun deviceStatus() = ""
            override fun notesSearch(query: String) = ""
            override fun notesAppend(relativePath: String, content: String) = ""
            override fun conversationsSearch(query: String, mode: String?, limit: Int): String =
                "- [SSH · 2026-12-29] Build Fix (pconv_1): Fixed with token ghp_1234567890abcdefghijklmno (mode=$mode, limit=$limit)"
            override fun remindersList(includeFired: Boolean) = ""
            override fun remindersCreate(title: String, notes: String, triggerAtMs: Long) = ""
            override fun shareInboxList(limit: Int) = ""
            override fun clipboardRead() = ""
            override fun clipboardWrite(text: String) = ""
            override fun calendarListEvents(daysAhead: Int) = ""
            override fun calendarCreateEvent(title: String, startMs: Long, endMs: Long, description: String) = ""
            override fun openUrl(url: String) = ""
            override fun composeEmail(to: String, subject: String, body: String) = ""
            override fun composeSms(to: String, body: String) = ""
            override fun postNotification(title: String, body: String) = ""
            override fun remoteHostsList() = ""
            override fun screenReadTree(maxNodes: Int) = ""
            override fun screenDescribeNode(nodeId: String) = null
            override fun screenTap(nodeId: String) = ""
            override fun screenType(nodeId: String, text: String) = ""
            override fun screenScroll(direction: us.snakepit.agynt.accessibility.ScrollDirection) = ""
            override fun appLaunch(packageName: String) = ""
        }
        val registry = PhoneToolRegistry(
            backend = backend,
            enabledGroupsProvider = { enabledGroups },
            actionGuardBroker = ActionGuardBroker(
                hasAllowRule = { false },
                saveAllowRule = {},
                isInteractiveUiAvailable = { false },
            ),
        )

        val def = registry.definitions.firstOrNull { it.name == "conversations_search" }
        assertNotNull(def)
        assertEquals(PhoneToolGroup.DEVICE_AND_NOTES, def!!.group)
        assertFalse("conversations_search must be read-only (Tier 1)", def.isTier2)

        val result = registry.callTool(
            "conversations_search",
            buildJsonObject {
                put("query", "build fix")
                put("mode", "ssh")
                put("limit", 99) // clamped to 25
            },
        )
        assertFalse(result.isError)
        assertTrue(result.text.contains("limit=25"))
        assertFalse("Must redact tokens", result.text.contains("ghp_1234567890abcdefghijklmno"))
        assertTrue(result.text.contains("[REDACTED"))

        // Disabling DEVICE_AND_NOTES blocks access.
        enabledGroups = emptySet()
        val blocked = registry.callTool("conversations_search", buildJsonObject { put("query", "build") })
        assertTrue(blocked.isError)
    }
}

@RunWith(AgyntRobolectricTestRunner::class)
@Config(application = Application::class)
class MemoryCompoundingAndroidIntegrationTest {

    @Test
    fun androidPhoneToolBackendSearchesAcrossLocalSshCloudAndRoutineConversationsAndRedactsSecrets() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbHelper = AgyntDbHelper(context)
        val conversationStore = ConversationStore(dbHelper)
        val dir = Files.createTempDirectory("agynt-conv-search-mcp").toFile()
        try {
            val workspaceManager = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
            val backend = AndroidPhoneToolBackend(
                context = context,
                workspaceManager = workspaceManager,
                reminderStore = ReminderStore(dbHelper),
                shareInboxStore = ShareInboxStore(dbHelper),
                remoteHostStore = RemoteHostStore(dbHelper),
                onDispatchRemoteTask = { _, _, _, _, _ -> "" },
                conversationStore = conversationStore,
            )

            // Seed 4 conversations across Local, SSH, Cloud, and Routine modes.
            conversationStore.upsertConversation(
                ConversationRecord(
                    conversationId = "conv_local_1",
                    mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                    hostId = null,
                    projectId = null,
                    acpSessionId = null,
                    workspacePath = "/root/agynt",
                    title = "Local Gradle Triage",
                    preview = "Fixed gradlebuild failure on device",
                    status = "idle",
                    agentId = "agynt",
                    updatedAt = "2026-12-28T10:00:00Z",
                    createdAt = "2026-12-28T10:00:00Z",
                ),
            )
            conversationStore.replaceMessages(
                "conv_local_1",
                listOf(
                    TimelineItem.UserMessage("u1", "How did we fix gradlebuild failure?"),
                    TimelineItem.AssistantMessage("a1", "Fixed gradlebuild by clearing cache with key sk-1234567890abcdefghij."),
                ),
            )

            conversationStore.upsertConversation(
                ConversationRecord(
                    conversationId = "pconv_ssh_1",
                    mode = ConversationRecord.MODE_PROJECT_SSH,
                    hostId = null,
                    projectId = null,
                    acpSessionId = null,
                    workspacePath = "~/repo",
                    title = "SSH Gradle Build",
                    preview = "Fixed gradlebuild on workstation",
                    status = "idle",
                    agentId = null,
                    updatedAt = "2026-12-29T11:00:00Z",
                    createdAt = "2026-12-29T11:00:00Z",
                ),
            )
            conversationStore.replaceMessages(
                "pconv_ssh_1",
                listOf(TimelineItem.AssistantMessage("a2", "Resolved gradlebuild timeout on SSH workstation.")),
            )

            conversationStore.upsertConversation(
                ConversationRecord(
                    conversationId = "cconv_cloud_1",
                    mode = ConversationRecord.MODE_PROJECT_CLOUD,
                    hostId = null,
                    projectId = null,
                    acpSessionId = null,
                    workspacePath = "cloud-repo",
                    title = "Cloud CI Fix",
                    preview = "Cloud gradlebuild green",
                    status = "idle",
                    agentId = null,
                    updatedAt = "2026-12-29T12:00:00Z",
                    createdAt = "2026-12-29T12:00:00Z",
                ),
            )
            conversationStore.replaceMessages(
                "cconv_cloud_1",
                listOf(TimelineItem.AssistantMessage("a3", "Cloud gradlebuild passed after JDK bump.")),
            )

            conversationStore.upsertConversation(
                ConversationRecord(
                    conversationId = "rconv_routine_1",
                    mode = ConversationRecord.MODE_ASSISTANT_LOCAL,
                    hostId = null,
                    projectId = null,
                    acpSessionId = null,
                    workspacePath = "/root/agynt",
                    title = "Nightly Build Check",
                    preview = "Routine gradlebuild report",
                    status = "idle",
                    agentId = "agynt",
                    updatedAt = "2026-12-30T06:00:00Z",
                    createdAt = "2026-12-30T06:00:00Z",
                ),
            )
            conversationStore.replaceMessages(
                "rconv_routine_1",
                listOf(TimelineItem.AssistantMessage("a4", "Nightly gradlebuild succeeded with 0 errors.")),
            )

            val allResults = backend.conversationsSearch(query = "gradlebuild", mode = null, limit = 10)
            assertTrue(allResults.contains("[Local · 2026-12-28] Local Gradle Triage"))
            assertTrue(allResults.contains("[SSH · 2026-12-29] SSH Gradle Build"))
            assertTrue(allResults.contains("[Cloud · 2026-12-29] Cloud CI Fix"))
            assertTrue(allResults.contains("[Routine · 2026-12-30] Nightly Build Check"))
            assertFalse("Must redact API key in snippet", allResults.contains("sk-1234567890abcdefghij"))

            val sshOnly = backend.conversationsSearch(query = "gradlebuild", mode = "ssh", limit = 10)
            assertTrue(sshOnly.contains("SSH Gradle Build"))
            assertFalse(sshOnly.contains("Cloud CI Fix"))
            assertFalse(sshOnly.contains("Local Gradle Triage"))

            val routineOnly = backend.conversationsSearch(query = "gradlebuild", mode = "routine", limit = 10)
            assertTrue(routineOnly.contains("Nightly Build Check"))
            assertFalse(routineOnly.contains("SSH Gradle Build"))

            val limited = backend.conversationsSearch(query = "gradlebuild", mode = "all", limit = 2)
            assertEquals(2, limited.lines().size)
        } finally {
            dbHelper.close()
            dir.deleteRecursively()
        }
    }

    @Test
    fun consolidationReviewDeclineLeavesFilesUnchangedAndApproveWritesMemoryAndSkill() {
        val dir = Files.createTempDirectory("agynt-consolidation-apply").toFile()
        try {
            val mgr = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
            mgr.seedIfMissing()
            val originalMemory = """
                # Memory

                - Prefer Compose previews
                - Always run unit tests
                - Temp staging host 10.0.4.12
            """.trimIndent() + "\n"
            mgr.writeFile("MEMORY.md", originalMemory)

            val merge = MemoryConsolidationMerge(
                id = "merge_1",
                section = "Preferences",
                mergedBullet = "Prefer Compose previews and unit tests before push",
                replacesBullets = listOf("Prefer Compose previews", "Always run unit tests"),
                rationale = "Combines 2 entries",
            )
            val prune = MemoryConsolidationPrune(
                id = "prune_1",
                targetBullet = "Temp staging host 10.0.4.12",
                rationale = "Unused host",
            )
            val draftSkill = DraftSkillCandidate(
                id = "skill_1_deploy-staging",
                slug = "deploy-staging",
                name = "Deploy Staging",
                description = "Verify and deploy to staging",
                rationale = "Detected 3 times",
                instructionsPreview = "1. Run tests  2. Deploy",
                fullInstructions = "1. Run ./gradlew testDebugUnitTest\n2. Tag release\n3. Trigger staging deploy",
            )

            // Declining (empty approval sets) leaves MEMORY.md unchanged.
            val declined = MemoryConsolidationEngine.applyApprovedEditsToMemory(
                existingMemoryMarkdown = mgr.readFile("MEMORY.md"),
                approvedMerges = emptyList(),
                approvedPrunes = emptyList(),
            )
            assertEquals(originalMemory, declined)
            assertTrue(mgr.listSkills().none { it.slug == "deploy-staging" })

            // Approving writes MEMORY.md and creates the approved SKILL.md bundle.
            val approved = MemoryConsolidationEngine.applyApprovedEditsToMemory(
                existingMemoryMarkdown = mgr.readFile("MEMORY.md"),
                approvedMerges = listOf(merge),
                approvedPrunes = listOf(prune),
            )
            mgr.writeFile("MEMORY.md", approved)
            val createdSkill = mgr.createSkill(
                name = draftSkill.name,
                description = draftSkill.description,
                instructions = draftSkill.fullInstructions,
            )
            val savedMemory = mgr.readFile("MEMORY.md")
            assertTrue(savedMemory.contains("- Prefer Compose previews and unit tests before push"))
            assertFalse(savedMemory.contains("Temp staging host 10.0.4.12"))
            assertEquals("deploy-staging", createdSkill.slug)
            assertTrue(mgr.readSkill("deploy-staging").contains("./gradlew testDebugUnitTest"))
        } finally {
            dir.deleteRecursively()
        }
    }
}
