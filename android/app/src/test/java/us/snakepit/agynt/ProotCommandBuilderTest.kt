package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.runtime.AgyCliContract
import us.snakepit.agynt.runtime.ProotCommandBuilder
import us.snakepit.agynt.runtime.ProotLaunchConfig
import us.snakepit.agynt.runtime.ProotPaths
import java.io.File

class ProotCommandBuilderTest {

    private val paths = ProotPaths(
        nativeLibDir = File("/data/app/us.snakepit.agynt/lib/arm64"),
        prootLibDir = File("/data/user/0/us.snakepit.agynt/files/proot-lib"),
        rootfsDir = File("/data/user/0/us.snakepit.agynt/files/rootfs"),
        homeDir = File("/data/user/0/us.snakepit.agynt/files/home"),
        tmpDir = File("/data/user/0/us.snakepit.agynt/cache/tmp"),
    )

    @Test
    fun buildCommandIncludesBindsAndCleanGuestEnv() {
        val cmd = ProotCommandBuilder.buildCommand(
            paths = paths,
            config = ProotLaunchConfig(
                guestCommand = listOf(AgyCliContract.GUEST_AGY_BIN, "acp", "--stdio"),
                guestCwd = "/root/agynt",
                extraGuestEnv = mapOf("AGYNT_TEST" to "1"),
            ),
        )

        assertEquals("/data/app/us.snakepit.agynt/lib/arm64/libproot.so", cmd[0])
        assertTrue(cmd.contains("--kill-on-exit"))
        assertTrue(cmd.contains("--link2symlink"))
        assertTrue(cmd.contains("-0"))
        assertTrue(cmd.contains("/dev"))
        assertTrue(cmd.contains("/proc"))
        assertTrue(cmd.contains("/data/user/0/us.snakepit.agynt/files/home:/root"))
        assertTrue(cmd.contains("/data/user/0/us.snakepit.agynt/cache/tmp:/tmp"))
        assertTrue(cmd.contains("/usr/bin/env"))
        assertTrue(cmd.contains("-i"))
        assertTrue(cmd.contains("HOME=/root"))
        assertTrue(cmd.contains("AGYNT_TEST=1"))
        assertEquals(listOf("/root/.local/bin/agy", "acp", "--stdio"), cmd.takeLast(3))
    }

    @Test
    fun buildHostEnvSetsLoaderLibraryPathAndSeccompToggle() {
        val envWithSeccompOff = ProotCommandBuilder.buildHostEnv(paths, disableSeccomp = true)
        assertEquals(
            "/data/app/us.snakepit.agynt/lib/arm64/libproot-loader.so",
            envWithSeccompOff["PROOT_LOADER"],
        )
        assertEquals(
            "/data/user/0/us.snakepit.agynt/files/proot-lib:/data/app/us.snakepit.agynt/lib/arm64",
            envWithSeccompOff["LD_LIBRARY_PATH"],
        )
        assertEquals("1", envWithSeccompOff["PROOT_NO_SECCOMP"])
        assertFalse(envWithSeccompOff.containsKey("LD_PRELOAD"))

        val envWithSeccompOn = ProotCommandBuilder.buildHostEnv(paths, disableSeccomp = false)
        assertFalse(envWithSeccompOn.containsKey("PROOT_NO_SECCOMP"))
    }

    @Test
    fun createProcessBuilderStripsInheritedHostSecretsAndLdPreload() {
        val pb = ProotCommandBuilder.createProcessBuilder(
            paths = paths,
            config = ProotLaunchConfig(guestCommand = listOf("/bin/sh", "-c", "true")),
        )
        val env = pb.environment()
        assertFalse(env.containsKey("LD_PRELOAD"))
        assertFalse(env.containsKey("AWS_SECRET_ACCESS_KEY"))
        assertFalse(env.containsKey("OPENAI_API_KEY"))
        assertEquals(setOf("PROOT_LOADER", "PROOT_TMP_DIR", "LD_LIBRARY_PATH", "TMPDIR", "PROOT_NO_SECCOMP"), env.keys)
    }
}
