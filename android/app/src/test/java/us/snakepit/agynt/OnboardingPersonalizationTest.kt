package us.snakepit.agynt

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.backup.RestoreMode
import us.snakepit.agynt.data.AgyntPreferences
import us.snakepit.agynt.memory.AssistantTone
import us.snakepit.agynt.memory.AssistantWorkspaceManager
import us.snakepit.agynt.memory.PersonalizationRules
import us.snakepit.agynt.ui.BackupUiState
import us.snakepit.agynt.ui.RestoreSecurityReview
import us.snakepit.agynt.ui.STARTER_PROMPTS
import us.snakepit.agynt.ui.isOnboardingRestoreInProgress
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class OnboardingPersonalizationTest {

    @Test
    fun personalizationPreferenceDefaultsFalseAndPersistsTrue() {
        val fakePrefs = InMemorySharedPreferences()
        val prefs = AgyntPreferences(fakePrefs)

        assertFalse(prefs.hasCompletedPersonalization.value)

        prefs.setPersonalizationCompleted(true)
        assertTrue(prefs.hasCompletedPersonalization.value)

        // New instance backed by same storage observes persisted completion.
        val reloaded = AgyntPreferences(fakePrefs)
        assertTrue(reloaded.hasCompletedPersonalization.value)
    }

    @Test
    fun returningUserMigrationAutoCompletesWhenConversationsOrModifiedSoulExist() {
        assertFalse(
            PersonalizationRules.shouldAutoCompleteForReturningUser(
                alreadyCompleted = false,
                hasSavedConversations = false,
                hasModifiedSoul = false,
            ),
        )
        assertTrue(
            PersonalizationRules.shouldAutoCompleteForReturningUser(
                alreadyCompleted = false,
                hasSavedConversations = true,
                hasModifiedSoul = false,
            ),
        )
        assertTrue(
            PersonalizationRules.shouldAutoCompleteForReturningUser(
                alreadyCompleted = false,
                hasSavedConversations = false,
                hasModifiedSoul = true,
            ),
        )
        assertFalse(
            PersonalizationRules.shouldAutoCompleteForReturningUser(
                alreadyCompleted = true,
                hasSavedConversations = true,
                hasModifiedSoul = true,
            ),
        )
    }

    @Test
    fun backupRestorePreservesImportedSoulUnlessEditedAfterward() {
        val dir = Files.createTempDirectory("agynt-onboard-restore").toFile()
        try {
            val mgr = AssistantWorkspaceManager(File(dir, "agynt"), File(dir, "agents/agynt.md"))
            mgr.seedIfMissing()

            val restoredSoul = "# Restored Companion\n\nKeep my exact voice.\n"
            val zipBytes = ByteArrayOutputStream().apply {
                ZipOutputStream(this).use { zos ->
                    zos.putNextEntry(ZipEntry("SOUL.md"))
                    zos.write(restoredSoul.toByteArray(Charsets.UTF_8))
                    zos.closeEntry()
                }
            }.toByteArray()

            val importResult = mgr.importZipDetailed(ByteArrayInputStream(zipBytes))
            val restoreCount = if (importResult.includesSoul) 1 else 0

            // User did not edit name/tone after restoring: preserve imported SOUL.md.
            assertTrue(
                PersonalizationRules.shouldPreserveRestoredSoul(
                    backupSoulRestoreCount = restoreCount,
                    hasEditedPersonaAfterRestore = false,
                ),
            )
            assertEquals(restoredSoul, mgr.readFile("SOUL.md"))

            // User edited name/tone after restoring: allow writing updated SOUL.md.
            assertFalse(
                PersonalizationRules.shouldPreserveRestoredSoul(
                    backupSoulRestoreCount = restoreCount,
                    hasEditedPersonaAfterRestore = true,
                ),
            )
            val updatedSoul = AssistantWorkspaceManager.buildSoulMarkdown("Atlas", AssistantTone.WARM_FRIENDLY)
            mgr.writeFile("SOUL.md", updatedSoul)
            assertEquals(updatedSoul, mgr.readFile("SOUL.md"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun starterPromptsExposeThreeNonBlankPrompts() {
        assertEquals(3, STARTER_PROMPTS.size)
        assertTrue(STARTER_PROMPTS.all { it.isNotBlank() })
    }

    @Test
    fun onboardingRestoreInProgressTracksBusyAndPendingSecurityReview() {
        assertFalse(isOnboardingRestoreInProgress(BackupUiState()))
        assertTrue(
            isOnboardingRestoreInProgress(
                BackupUiState(busy = true, busyLabel = "Restoring backup.agyntbak..."),
            ),
        )
        val review = RestoreSecurityReview(
            sourceLabel = "backup.agyntbak",
            mode = RestoreMode.MERGE,
            addedAllowRules = listOf("screen_tap"),
            addedToolGroups = emptyList(),
            addedMcpServers = emptyList(),
            changedEndpoints = emptyList(),
            onConfirmKeepLocal = {},
            onConfirmApplySecurity = {},
            onCancel = {},
        )
        assertTrue(isOnboardingRestoreInProgress(BackupUiState(busy = false, pendingSecurityReview = review)))
        assertTrue(isOnboardingRestoreInProgress(BackupUiState(busy = true, pendingSecurityReview = review)))
    }

    private class InMemorySharedPreferences : SharedPreferences {
        private val data = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = data.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            (data[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val staged = linkedMapOf<String, Any?>()
            private val removals = linkedSetOf<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?) = apply { if (key != null) staged[key] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply {
                if (key != null) staged[key] = values?.toSet()
            }
            override fun putInt(key: String?, value: Int) = apply { if (key != null) staged[key] = value }
            override fun putLong(key: String?, value: Long) = apply { if (key != null) staged[key] = value }
            override fun putFloat(key: String?, value: Float) = apply { if (key != null) staged[key] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) staged[key] = value }
            override fun remove(key: String?) = apply { if (key != null) removals.add(key) }
            override fun clear() = apply { clearAll = true }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) data.clear()
                removals.forEach { data.remove(it) }
                staged.forEach { (k, v) ->
                    if (v == null) data.remove(k) else data[k] = v
                }
            }
        }
    }
}
