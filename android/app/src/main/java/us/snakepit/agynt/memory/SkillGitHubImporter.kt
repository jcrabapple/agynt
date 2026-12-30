package us.snakepit.agynt.memory

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import us.snakepit.agynt.data.SharedClients
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

data class ResolvedGitHubSkillUrl(
    val fetchUrl: String,
    val isZip: Boolean,
    val suggestedName: String?,
)

data class DownloadedGitHubSkill(
    val bytes: ByteArray,
    val isZip: Boolean,
    val suggestedName: String?,
)

data class DownloadedGitHubSkillFile(
    val file: File,
    val isZip: Boolean,
    val suggestedName: String?,
)

/**
 * Fetches portable `SKILL.md` files or `.zip` skill bundles from HTTPS GitHub URLs
 * with strict host allowlisting, redirect checks, timeouts, and size caps.
 */
class SkillGitHubImporter(
    private val client: OkHttpClient = defaultClient(),
) {
    fun downloadToTempFile(rawUrl: String): DownloadedGitHubSkillFile {
        val resolved = resolveGitHubSkillUrl(rawUrl)
        val maxBytes = if (resolved.isZip) {
            AssistantWorkspaceManager.MAX_ZIP_TOTAL_BYTES
        } else {
            AssistantWorkspaceManager.MAX_FILE_BYTES.toLong()
        }

        var currentUrl = resolved.fetchUrl
        var redirects = 0
        while (true) {
            val parsed = currentUrl.toHttpUrlOrNull()
                ?: throw IllegalArgumentException("Invalid GitHub URL.")
            validateAllowedGitHubHost(parsed.scheme, parsed.host, parsed.port, parsed.username, parsed.password)

            val request = Request.Builder()
                .url(parsed)
                .header("User-Agent", "Agynt-Android/1.0")
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                if (response.code in ALLOWED_REDIRECT_CODES) {
                    val location = response.header("Location")
                        ?: throw IOException("GitHub redirect missing Location header.")
                    if (++redirects > MAX_REDIRECTS) {
                        throw IOException("Too many redirects while fetching GitHub skill.")
                    }
                    val nextUrl = parsed.resolve(location)
                        ?: throw IOException("Invalid redirect target from GitHub.")
                    validateAllowedGitHubHost(nextUrl.scheme, nextUrl.host, nextUrl.port, nextUrl.username, nextUrl.password)
                    currentUrl = nextUrl.toString()
                    return@use
                }

                if (!response.isSuccessful) {
                    throw IOException("GitHub download failed (HTTP ${response.code}).")
                }

                val body = response.body
                val declaredLen = body.contentLength()
                if (declaredLen > maxBytes) {
                    throw IOException("Remote skill exceeds size limit (${maxBytes / (1024 * 1024)} MiB).")
                }

                val tempFile = File.createTempFile("agynt_gh_skill_", ".tmp")
                try {
                    val buf = ByteArray(16 * 1024)
                    val magic = ByteArray(4)
                    var magicLen = 0
                    var total = 0L
                    body.byteStream().use { input ->
                        tempFile.outputStream().use { out ->
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                total += n
                                if (total > maxBytes) {
                                    throw IOException("Remote skill exceeds size limit (${maxBytes / (1024 * 1024)} MiB).")
                                }
                                if (magicLen < 4) {
                                    val copyLen = minOf(4 - magicLen, n)
                                    System.arraycopy(buf, 0, magic, magicLen, copyLen)
                                    magicLen += copyLen
                                }
                                out.write(buf, 0, n)
                            }
                        }
                    }
                    val looksLikeZip = resolved.isZip || (magicLen == 4 && isZipMagic(magic))
                    return DownloadedGitHubSkillFile(
                        file = tempFile,
                        isZip = looksLikeZip,
                        suggestedName = resolved.suggestedName,
                    )
                } catch (t: Throwable) {
                    tempFile.delete()
                    throw t
                }
            }
        }
    }

    fun download(rawUrl: String): DownloadedGitHubSkill {
        val dl = downloadToTempFile(rawUrl)
        return try {
            DownloadedGitHubSkill(
                bytes = dl.file.readBytes(),
                isZip = dl.isZip,
                suggestedName = dl.suggestedName,
            )
        } finally {
            dl.file.delete()
        }
    }

    companion object {
        private const val MAX_REDIRECTS = 3
        private val ALLOWED_REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val ALLOWED_HOSTS = setOf(
            "github.com",
            "raw.githubusercontent.com",
            "codeload.github.com",
            "objects.githubusercontent.com",
        )

        fun defaultClient(): OkHttpClient = SharedClients.okHttp.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        fun resolveGitHubSkillUrl(rawUrl: String): ResolvedGitHubSkillUrl {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) {
                throw IllegalArgumentException("Enter a GitHub HTTPS URL.")
            }
            val parsed = trimmed.toHttpUrlOrNull()
                ?: throw IllegalArgumentException("Invalid URL format. Use an https://github.com/... URL.")

            validateAllowedGitHubHost(parsed.scheme, parsed.host, parsed.port, parsed.username, parsed.password)

            val host = parsed.host.lowercase(Locale.US)
            val segments = parsed.pathSegments.filter { it.isNotEmpty() }

            if (host == "raw.githubusercontent.com") {
                if (segments.size < 4) {
                    throw IllegalArgumentException("Raw GitHub URL must point to a file (owner/repo/branch/path).")
                }
                val last = segments.last()
                val isZip = last.endsWith(".zip", ignoreCase = true)
                val suggested = deriveSuggestedName(segments)
                return ResolvedGitHubSkillUrl(
                    fetchUrl = parsed.newBuilder().fragment(null).build().toString(),
                    isZip = isZip,
                    suggestedName = suggested,
                )
            }

            if (host == "github.com") {
                if (segments.size >= 5 && segments[2] == "blob") {
                    val owner = segments[0]
                    val repo = segments[1]
                    val branch = segments[3]
                    val fileSegments = segments.drop(4)
                    val fetchUrl = buildRawGitHubUrl(listOf(owner, repo, branch) + fileSegments)
                    val isZip = fileSegments.last().endsWith(".zip", ignoreCase = true)
                    return ResolvedGitHubSkillUrl(
                        fetchUrl = fetchUrl,
                        isZip = isZip,
                        suggestedName = deriveSuggestedName(fileSegments),
                    )
                }
                if (segments.size >= 4 && segments[2] == "tree") {
                    val owner = segments[0]
                    val repo = segments[1]
                    val branch = segments[3]
                    val dirSegments = segments.drop(4)
                    val fileSegments = if (dirSegments.lastOrNull()?.endsWith(".md", ignoreCase = true) == true) {
                        dirSegments
                    } else {
                        dirSegments + "SKILL.md"
                    }
                    val fetchUrl = buildRawGitHubUrl(listOf(owner, repo, branch) + fileSegments)
                    return ResolvedGitHubSkillUrl(
                        fetchUrl = fetchUrl,
                        isZip = false,
                        suggestedName = deriveSuggestedName(fileSegments),
                    )
                }
                if (segments.size >= 4 && segments[2] == "raw") {
                    val owner = segments[0]
                    val repo = segments[1]
                    val rest = segments.drop(3)
                    val isZip = rest.last().endsWith(".zip", ignoreCase = true)
                    val fetchUrl = buildRawGitHubUrl(listOf(owner, repo) + rest)
                    return ResolvedGitHubSkillUrl(
                        fetchUrl = fetchUrl,
                        isZip = isZip,
                        suggestedName = deriveSuggestedName(rest),
                    )
                }
                if (segments.size >= 2 && segments.last().endsWith(".zip", ignoreCase = true)) {
                    return ResolvedGitHubSkillUrl(
                        fetchUrl = parsed.newBuilder().fragment(null).build().toString(),
                        isZip = true,
                        suggestedName = segments[1],
                    )
                }
                throw IllegalArgumentException(
                    "Use a GitHub file or folder URL (e.g. https://github.com/owner/repo/blob/main/skills/my-skill/SKILL.md).",
                )
            }

            // codeload.github.com or objects.githubusercontent.com
            val isZip = parsed.encodedPath.endsWith(".zip", ignoreCase = true) ||
                (host == "codeload.github.com" && "zip" in segments)
            return ResolvedGitHubSkillUrl(
                fetchUrl = parsed.newBuilder().fragment(null).build().toString(),
                isZip = isZip,
                suggestedName = deriveSuggestedName(segments),
            )
        }

        private fun buildRawGitHubUrl(pathSegments: List<String>): String =
            HttpUrl.Builder()
                .scheme("https")
                .host("raw.githubusercontent.com")
                .apply { pathSegments.forEach { addPathSegment(it) } }
                .build()
                .toString()

        private fun validateAllowedGitHubHost(
            scheme: String,
            host: String,
            port: Int,
            username: String,
            password: String,
        ) {
            if (!scheme.equals("https", ignoreCase = true) || port != 443) {
                throw SecurityException("Only HTTPS (port 443) GitHub URLs are allowed.")
            }
            if (username.isNotEmpty() || password.isNotEmpty()) {
                throw SecurityException("Credentials in GitHub URLs are not allowed.")
            }
            val normalizedHost = host.lowercase(Locale.US)
            if (normalizedHost !in ALLOWED_HOSTS) {
                throw SecurityException("Only github.com and raw.githubusercontent.com URLs are supported.")
            }
        }

        private fun deriveSuggestedName(segments: List<String>): String? {
            if (segments.isEmpty()) return null
            val last = segments.last()
            return if (last.equals("SKILL.md", ignoreCase = true) && segments.size >= 2) {
                segments[segments.size - 2]
            } else {
                last.removeSuffix(".md").removeSuffix(".zip")
            }
        }

        fun isZipMagic(bytes: ByteArray): Boolean =
            bytes.size >= 4 &&
                bytes[0] == 0x50.toByte() &&
                bytes[1] == 0x4B.toByte() &&
                (bytes[2] == 0x03.toByte() || bytes[2] == 0x05.toByte()) &&
                (bytes[3] == 0x04.toByte() || bytes[3] == 0x06.toByte())
    }
}
