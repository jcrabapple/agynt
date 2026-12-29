package us.snakepit.agynt.ssh

enum class RemoteAttachMode(val storageValue: String) {
    ACP_DIRECT("acp_direct"),
    SERVER_DETACHED("server_detached"),
    ;

    companion object {
        fun fromStorage(raw: String?): RemoteAttachMode =
            entries.firstOrNull { it.storageValue == raw } ?: ACP_DIRECT
    }
}

sealed interface SshAuthConfig {
    data class KeyAuth(
        val privateKeyPem: String,
        val passphrase: String? = null,
    ) : SshAuthConfig

    data object TailscaleSsh : SshAuthConfig
}

class HostKeyUnverifiedException(
    val fingerprintSha256: String,
    val keyType: String,
) : SecurityException("Unverified SSH host key ($keyType): $fingerprintSha256")

class HostKeyMismatchException(
    val expectedSha256: String,
    val actualSha256: String,
    val keyType: String,
) : SecurityException("SSH host key MISMATCH ($keyType): expected $expectedSha256, got $actualSha256")

enum class ProbeLegState {
    PENDING,
    RUNNING,
    PASSED,
    FAILED,
}

data class SshProbeProgress(
    val leg1: ProbeLegState = ProbeLegState.PENDING,
    val leg2: ProbeLegState = ProbeLegState.PENDING,
    val leg3: ProbeLegState = ProbeLegState.PENDING,
)

data class SshProbeResult(
    val leg1Ok: Boolean,
    val leg2Ok: Boolean = false,
    val leg3Ok: Boolean = false,
    val hostKeySha256: String? = null,
    val hostKeyType: String? = null,
    val detectedAgyBin: String? = null,
    val agyVersion: String? = null,
    val agySignedIn: Boolean = false,
    val acpServerVersion: String? = null,
    val errorLeg: Int? = null,
    val errorMessage: String? = null,
    val technicalDetails: String? = null,
) {
    val allOk: Boolean
        get() = leg1Ok && leg2Ok && leg3Ok
}

data class RemoteDirEntry(
    val name: String,
    val fullPath: String,
    val isDirectory: Boolean,
)

data class SshExecResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean = false,
)

object SshShellEscaper {
    fun quote(value: String): String {
        require('\u0000' !in value) { "Shell argument must not contain NUL byte" }
        return "'" + value.replace("'", "'\"'\"'") + "'"
    }

    /**
     * Quotes a workspace path while preserving leading `~` or `~/` expansion on the remote host.
     */
    fun quoteRemotePath(path: String): String {
        val trimmed = path.trim().ifEmpty { "~" }
        return when {
            trimmed == "~" -> "\"\$HOME\""
            trimmed.startsWith("~/") -> "\"\$HOME/\"${quote(trimmed.removePrefix("~/"))}"
            else -> quote(trimmed)
        }
    }
}
