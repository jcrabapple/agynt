package us.snakepit.agynt.runtime

/**
 * Single source of truth for official Antigravity CLI and Debian rootfs
 * distribution metadata, guest paths, and secret redaction rules.
 *
 * NOTE: Agynt NEVER bundles the proprietary `agy` binary in the APK or repo.
 * It downloads and runs Google's official installer at runtime inside proot.
 */
object AgyCliContract {
    const val AGY_INSTALLER_URL = "https://antigravity.google/cli/install.sh"
    const val GUEST_HOME = "/root"
    const val GUEST_LOCAL_BIN = "/root/.local/bin"
    const val GUEST_AGY_BIN = "/root/.local/bin/agy"
    const val GUEST_WORKSPACE = "/root/agynt"
    const val GUEST_AGENT_NAME = "agynt"
    const val GUEST_AGENT_FILE = "/root/.gemini/config/agents/agynt.md"
    const val GUEST_MCP_CONFIG_FILE = "/root/.gemini/config/mcp_config.json"
    const val GUEST_PATH =
        "/root/.local/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin"
    const val FALLBACK_DNS_PRIMARY = "1.1.1.1"
    const val FALLBACK_DNS_SECONDARY = "8.8.8.8"

    data class RootfsSpec(
        val abi: String,
        val distroName: String,
        val url: String,
        val sha256: String,
        val stripTopLevelDir: Boolean = true,
    )

    // Verified from termux/proot-distro v4.17.3 distro-plugins/debian.sh (v4.7.0 tarballs).
    private val DEBIAN_BOOKWORM_ARM64 = RootfsSpec(
        abi = "arm64-v8a",
        distroName = "Debian Bookworm (arm64)",
        url = "https://github.com/termux/proot-distro/releases/download/v4.7.0/debian-bookworm-aarch64-pd-v4.7.0.tar.xz",
        sha256 = "4baa32280cc70b67e2c650777c1d974349f0cdf23afaabc305ad3bc6182b8df8",
    )

    private val DEBIAN_BOOKWORM_X86_64 = RootfsSpec(
        abi = "x86_64",
        distroName = "Debian Bookworm (x86_64)",
        url = "https://github.com/termux/proot-distro/releases/download/v4.7.0/debian-bookworm-x86_64-pd-v4.7.0.tar.xz",
        sha256 = "164932ab77a0b94a8e355c9b68158a5b76d5abef89ada509488c44ff54655d61",
    )

    fun rootfsForAbis(supportedAbis: Array<String>): RootfsSpec? {
        for (abi in supportedAbis) {
            when (abi) {
                "arm64-v8a" -> return DEBIAN_BOOKWORM_ARM64
                "x86_64" -> return DEBIAN_BOOKWORM_X86_64
            }
        }
        return null
    }

    /**
     * Exact native binaries bundled in jniLibs/<abi>/ by scripts/fetch_proot_libs.sh.
     */
    val REQUIRED_NATIVE_LIBS = listOf(
        "libproot.so",
        "libproot-loader.so",
        "libtalloc.so",
        "libandroid-shmem.so",
    )

    /**
     * Versioned DT_NEEDED symlinks created in filesDir/proot-lib/ pointing into
     * nativeLibraryDir (Gradle ignores jniLibs entries not ending in `.so`).
     */
    val VERSIONED_LIB_SYMLINKS = mapOf(
        "libtalloc.so.2" to "libtalloc.so",
    )
}

object SecretRedactor {
    private val patterns = listOf(
        Regex("""-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----""") to "[REDACTED_PRIVATE_KEY]",
        Regex("""(?i)(Authorization:\s*Bearer\s+)[A-Za-z0-9._\-~+/]+=*""") to "$1[REDACTED]",
        Regex("""(?i)(Authorization:\s*Basic\s+)[A-Za-z0-9+/=]+""") to "$1[REDACTED]",
        Regex("""(?i)(Authorization:\s*AWS4-HMAC-SHA256\s+)[^\r\n]+""") to "$1[REDACTED]",
        Regex("""(?i)(AWS4-HMAC-SHA256\s+)Credential=[^\r\n]+""") to "$1[REDACTED]",
        Regex("""(?i)(Bearer\s+)[A-Za-z0-9._\-~+/]{16,}=*""") to "$1[REDACTED]",
        Regex("""(https?://)([^:/\s@]+):([^@/\s]+)@""") to "$1[REDACTED]:[REDACTED]@",
        Regex("""([?&](?:token|auth|password|passphrase|secret|api_key|apikey)=)[^&\s"']+""", RegexOption.IGNORE_CASE) to "$1[REDACTED]",
        Regex("""(?i)\b(X-Amz-(?:Credential|Signature|Security-Token)=)[^&\s"']+""") to "$1[REDACTED]",
        Regex("""\b(?:AKIA|ASIA|ABIA|ACCA)[0-9A-Z]{16}\b""") to "[REDACTED_AWS_KEY]",
        Regex("""AIza[0-9A-Za-z\-_]{20,}""") to "[REDACTED_API_KEY]",
        Regex("""ya29\.[0-9A-Za-z\-_]+""") to "[REDACTED_OAUTH_TOKEN]",
        Regex("""sk-[0-9A-Za-z\-_]{16,}""") to "[REDACTED_KEY]",
        Regex("""gh[pousr]_[A-Za-z0-9]{20,}""") to "[REDACTED_GITHUB_TOKEN]",
        Regex("""github_pat_[A-Za-z0-9_]{20,}""") to "[REDACTED_GITHUB_TOKEN]",
        Regex("""(?i)(refresh_token|access_token|client_secret|id_token|secretAccessKey|secret_access_key|accessKeyId|access_key_id)(["']?\s*[:=]\s*["']?)[^\s"',&}]+""") to "$1$2[REDACTED]",
        Regex("""([A-Z0-9_]*(?:_KEY|_TOKEN|_SECRET)=)[^\s]+""") to "$1[REDACTED]",
    )

    @Volatile
    internal var onRedactForTesting: ((String) -> Unit)? = null

    fun redact(text: String): String {
        onRedactForTesting?.invoke(text)
        var result = text
        for ((regex, replacement) in patterns) {
            result = regex.replace(result, replacement)
        }
        return result
    }
}
