package us.snakepit.agynt.runtime

import java.io.File

data class ProotPaths(
    val nativeLibDir: File,
    val prootLibDir: File,
    val rootfsDir: File,
    val homeDir: File,
    val tmpDir: File,
)

data class ProotLaunchConfig(
    val guestCommand: List<String>,
    val guestCwd: String = AgyCliContract.GUEST_WORKSPACE,
    val disableSeccomp: Boolean = true,
    val extraGuestEnv: Map<String, String> = emptyMap(),
    val extraBindMounts: List<Pair<File, String>> = emptyList(),
)

/**
 * Pure JVM builder for unprivileged proot invocations on Android.
 * Strips host environment variables (including LD_PRELOAD and secrets) and
 * supplies only minimal allowlisted vars inside both the host proot process
 * and the guest `/usr/bin/env -i` environment.
 */
object ProotCommandBuilder {

    fun buildCommand(paths: ProotPaths, config: ProotLaunchConfig): List<String> {
        require(config.guestCommand.isNotEmpty()) { "guestCommand must not be empty" }
        val prootBin = File(paths.nativeLibDir, "libproot.so").absolutePath
        val args = mutableListOf(
            prootBin,
            "--kill-on-exit",
            "--link2symlink",
            "-0",
            "-r", paths.rootfsDir.absolutePath,
            "-b", "/dev",
            "-b", "/proc",
            "-b", "${paths.homeDir.absolutePath}:${AgyCliContract.GUEST_HOME}",
            "-b", "${paths.tmpDir.absolutePath}:/tmp",
        )
        for ((hostFile, guestPath) in config.extraBindMounts) {
            args.add("-b")
            args.add("${hostFile.absolutePath}:$guestPath")
        }
        args.addAll(
            listOf(
                "-w", config.guestCwd,
                "/usr/bin/env",
                "-i",
                "HOME=${AgyCliContract.GUEST_HOME}",
                "PATH=${AgyCliContract.GUEST_PATH}",
                "LANG=C.UTF-8",
                "TERM=xterm-256color",
                "TMPDIR=/tmp",
            ),
        )
        for ((k, v) in config.extraGuestEnv) {
            args.add("$k=$v")
        }
        args.addAll(config.guestCommand)
        return args
    }

    fun buildHostEnv(paths: ProotPaths, disableSeccomp: Boolean): Map<String, String> {
        val env = linkedMapOf(
            "PROOT_LOADER" to File(paths.nativeLibDir, "libproot-loader.so").absolutePath,
            "PROOT_TMP_DIR" to paths.tmpDir.absolutePath,
            "LD_LIBRARY_PATH" to "${paths.prootLibDir.absolutePath}:${paths.nativeLibDir.absolutePath}",
            "TMPDIR" to paths.tmpDir.absolutePath,
        )
        if (disableSeccomp) {
            env["PROOT_NO_SECCOMP"] = "1"
        }
        return env
    }

    fun createProcessBuilder(
        paths: ProotPaths,
        config: ProotLaunchConfig,
        workingDir: File = paths.rootfsDir,
    ): ProcessBuilder {
        val pb = ProcessBuilder(buildCommand(paths, config))
        pb.directory(workingDir)
        val env = pb.environment()
        env.clear()
        env.putAll(buildHostEnv(paths, config.disableSeccomp))
        return pb
    }
}
