package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.runtime.AgyBackupPruner
import java.io.File
import java.nio.file.Files

class BackupPrunerTest {

    @Test
    fun prunesOldBackupsOnlyWhenCurrentAgyIsValid() {
        val dir = Files.createTempDirectory("agynt-prune").toFile()
        try {
            val current = File(dir, "agy").apply { writeText("binary") }
            val old1 = File(dir, "agy.1798515009016394919.old").apply { writeText("old1") }
            val old2 = File(dir, "agy.backup.old").apply { writeText("old2") }
            val unrelated = File(dir, "notes.txt").apply { writeText("keep") }

            // Safety rule: do nothing when current binary isn't verified valid.
            assertEquals(0, AgyBackupPruner.pruneOldAgyBackups(dir, currentAgyValid = false))
            assertTrue(old1.exists())
            assertTrue(old2.exists())

            // When verified valid, remove only agy.*.old files.
            assertEquals(2, AgyBackupPruner.pruneOldAgyBackups(dir, currentAgyValid = true))
            assertTrue(current.exists())
            assertFalse(old1.exists())
            assertFalse(old2.exists())
            assertTrue(unrelated.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun leavesBackupsAloneWhenCurrentAgyIsMissingOrEmpty() {
        val dir = Files.createTempDirectory("agynt-prune-empty").toFile()
        try {
            val old = File(dir, "agy.123.old").apply { writeText("old") }
            assertEquals(0, AgyBackupPruner.pruneOldAgyBackups(dir, currentAgyValid = true))
            assertTrue(old.exists())

            File(dir, "agy").writeBytes(ByteArray(0))
            assertEquals(0, AgyBackupPruner.pruneOldAgyBackups(dir, currentAgyValid = true))
            assertTrue(old.exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
