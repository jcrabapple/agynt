package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Test
import us.snakepit.agynt.runtime.InstallProbeResult
import us.snakepit.agynt.runtime.RuntimeInstallProbe
import java.io.File
import java.nio.file.Files

class RuntimeInstallProbeTest {

    @Test
    fun returnsFreshWhenNeitherRootfsNorAgyExists() {
        val dir = Files.createTempDirectory("agynt-probe-fresh").toFile()
        try {
            val result = RuntimeInstallProbe.evaluate(
                rootfsMarker = File(dir, ".rootfs_ready"),
                agyBinary = File(dir, "agy"),
            )
            assertEquals(InstallProbeResult.FRESH, result)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun returnsPartialWhenOnlyOneComponentExistsOrAgyIsEmpty() {
        val dir = Files.createTempDirectory("agynt-probe-partial").toFile()
        try {
            val marker = File(dir, ".rootfs_ready")
            val agy = File(dir, "agy")

            // Rootfs only
            marker.writeText("ok")
            assertEquals(InstallProbeResult.PARTIAL, RuntimeInstallProbe.evaluate(marker, agy))

            // Rootfs + 0-byte agy
            agy.writeBytes(ByteArray(0))
            assertEquals(InstallProbeResult.PARTIAL, RuntimeInstallProbe.evaluate(marker, agy))

            // Non-empty agy only
            marker.delete()
            agy.writeText("binary")
            assertEquals(InstallProbeResult.PARTIAL, RuntimeInstallProbe.evaluate(marker, agy))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun returnsReadyToResumeWhenRootfsAndNonEmptyAgyExist() {
        val dir = Files.createTempDirectory("agynt-probe-ready").toFile()
        try {
            val marker = File(dir, ".rootfs_ready").apply { writeText("ok") }
            val agy = File(dir, "agy").apply { writeText("binary") }
            assertEquals(InstallProbeResult.READY_TO_RESUME, RuntimeInstallProbe.evaluate(marker, agy))
        } finally {
            dir.deleteRecursively()
        }
    }
}
