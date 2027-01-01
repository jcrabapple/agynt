package us.snakepit.agynt.memory

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import us.snakepit.agynt.data.SharedClients
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.TimeUnit

data class GitHubFolderBundleDescriptor(
    val owner: String,
    val repo: String,
    val ref: String,
    val folderPath: String,
    val fallbackSkillMdUrl: String,
)

data class ResolvedGitHubSkillUrl(
    val fetchUrl: String,
    val isZip: Boolean,
    val suggestedName: String?,
    val folderBundle: GitHubFolderBundleDescriptor? = null,
) {
    val isFolderBundle: Boolean get() = folderBundle != null
}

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

sealed class DownloadedGitHubSkillBundle {
    data class SingleFile(
        val file: File,
        val isZip: Boolean,
        val suggestedName: String?,
    ) : DownloadedGitHubSkillBundle()

    data class DirectoryBundle(
        val directory: File,
        val suggestedName: String?,
        val fileCount: Int,
    ) : DownloadedGitHubSkillBundle()
}

class GitHubRateLimitException(message: String) : IOException(message)

/**
 * Fetches portable `SKILL.md` files, `.zip` skill archives, or full GitHub directory skill bundles
 * from HTTPS GitHub URLs with strict host allowlisting, redirect checks, timeouts, and size caps.
 */
class SkillGitHubImporter(
    private val client: OkHttpClient = defaultClient(),
) {
    fun downloadBundle(rawUrl: String): DownloadedGitHubSkillBundle {
        val resolved = resolveGitHubSkillUrl(rawUrl)
        val folder = resolved.folderBundle
        if (folder == null) {
            val dl = downloadSingleResolvedToTempFile(resolved)
            return DownloadedGitHubSkillBundle.SingleFile(
                file = dl.file,
                isZip = dl.isZip,
                suggestedName = dl.suggestedName,
            )
        }
        return downloadFolderBundle(folder, resolved.suggestedName)
    }

    fun downloadToTempFile(rawUrl: String): DownloadedGitHubSkillFile {
        val resolved = resolveGitHubSkillUrl(rawUrl)
        return downloadSingleResolvedToTempFile(resolved)
    }

    private fun downloadSingleResolvedToTempFile(resolved: ResolvedGitHubSkillUrl): DownloadedGitHubSkillFile {
        val maxBytes = if (resolved.isZip) {
            AssistantWorkspaceManager.MAX_ZIP_TOTAL_BYTES
        } else {
            AssistantWorkspaceManager.MAX_FILE_BYTES.toLong()
        }

        val tempFile = File.createTempFile("agynt_gh_skill_", ".tmp")
        try {
            val result = streamUrlToFile(
                initialUrl = resolved.fetchUrl,
                destFile = tempFile,
                maxFileBytes = maxBytes,
                remainingBundleBytes = maxBytes,
                isApiRequest = false,
            )
            val looksLikeZip = resolved.isZip || (result.magicLen == 4 && isZipMagic(result.magic))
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

    private data class RemoteBundleEntry(
        val relativePath: String,
        val fullRepoPath: String,
        val declaredSizeBytes: Long?,
    )

    private fun downloadFolderBundle(
        folder: GitHubFolderBundleDescriptor,
        suggestedName: String?,
    ): DownloadedGitHubSkillBundle.DirectoryBundle {
        val entries = fetchFolderEntries(folder)
        if (entries.none { it.relativePath == AssistantWorkspaceManager.SKILL_FILENAME }) {
            throw IllegalArgumentException(
                "GitHub folder does not contain a ${AssistantWorkspaceManager.SKILL_FILENAME} file.",
            )
        }
        if (entries.size > AssistantWorkspaceManager.MAX_ZIP_ENTRIES) {
            throw IOException(
                "GitHub skill bundle exceeds entry limit (${AssistantWorkspaceManager.MAX_ZIP_ENTRIES} files).",
            )
        }

        var declaredTotal = 0L
        for (entry in entries) {
            val declared = entry.declaredSizeBytes ?: continue
            if (declared > AssistantWorkspaceManager.MAX_FILE_BYTES) {
                throw IOException(
                    "Remote skill file '${entry.relativePath}' exceeds 2 MiB size limit.",
                )
            }
            declaredTotal += declared
            if (declaredTotal > AssistantWorkspaceManager.MAX_ZIP_TOTAL_BYTES) {
                throw IOException(
                    "Remote skill bundle exceeds 20 MiB total size limit.",
                )
            }
        }

        val stagingDir = Files.createTempDirectory("agynt-gh-bundle-").toFile()
        val stagingCanonical = stagingDir.canonicalFile.toPath().normalize()
        try {
            var totalDownloadedBytes = 0L
            for (entry in entries) {
                val safeRel = validateAndNormalizeBundleRelativePath(entry.relativePath)
                val destPath = stagingCanonical.resolve(safeRel).normalize()
                if (!destPath.startsWith(stagingCanonical)) {
                    throw SecurityException("Path traversal rejected in GitHub skill bundle: ${entry.relativePath}")
                }
                val destFile = destPath.toFile()
                destFile.parentFile?.mkdirs()

                val rawSegments = listOf(folder.owner, folder.repo, folder.ref) +
                    entry.fullRepoPath.split('/').filter { it.isNotEmpty() }
                val fileUrl = buildRawGitHubUrl(rawSegments)
                val remainingBudget = AssistantWorkspaceManager.MAX_ZIP_TOTAL_BYTES - totalDownloadedBytes
                if (remainingBudget < 0L) {
                    throw IOException("Remote skill bundle exceeds 20 MiB total size limit.")
                }

                val streamed = streamUrlToFile(
                    initialUrl = fileUrl,
                    destFile = destFile,
                    maxFileBytes = AssistantWorkspaceManager.MAX_FILE_BYTES.toLong(),
                    remainingBundleBytes = remainingBudget,
                    isApiRequest = false,
                )
                totalDownloadedBytes += streamed.bytesWritten
                if (totalDownloadedBytes > AssistantWorkspaceManager.MAX_ZIP_TOTAL_BYTES) {
                    throw IOException("Remote skill bundle exceeds 20 MiB total size limit.")
                }
            }
            return DownloadedGitHubSkillBundle.DirectoryBundle(
                directory = stagingDir,
                suggestedName = suggestedName,
                fileCount = entries.size,
            )
        } catch (t: Throwable) {
            stagingDir.deleteRecursively()
            throw t
        }
    }

    private fun fetchFolderEntries(folder: GitHubFolderBundleDescriptor): List<RemoteBundleEntry> {
        val treeUrl = HttpUrl.Builder()
            .scheme("https")
            .host("api.github.com")
            .addPathSegment("repos")
            .addPathSegment(folder.owner)
            .addPathSegment(folder.repo)
            .addPathSegment("git")
            .addPathSegment("trees")
            .addPathSegment(folder.ref)
            .addQueryParameter("recursive", "1")
            .build()
            .toString()

        val bodyText = fetchApiJsonString(treeUrl)
        val rootObj = runCatching { JSON.parseToJsonElement(bodyText).jsonObject }.getOrNull()
            ?: throw IOException("Unexpected response from GitHub Trees API.")

        val truncated = rootObj["truncated"]?.jsonPrimitive?.booleanOrNull == true
        if (truncated) {
            return fetchFolderEntriesViaContentsApi(folder)
        }

        val treeArray = rootObj["tree"] as? JsonArray
            ?: throw IOException("GitHub Trees API response missing 'tree' entries.")

        val prefix = if (folder.folderPath.isEmpty()) "" else "${folder.folderPath.trimEnd('/')}/"
        val results = mutableListOf<RemoteBundleEntry>()
        val seenPaths = mutableSetOf<String>()

        for (element in treeArray) {
            val item = element as? JsonObject ?: continue
            val itemPath = item["path"]?.jsonPrimitive?.contentOrNull ?: continue
            val relativePath = when {
                prefix.isEmpty() -> itemPath
                itemPath.startsWith(prefix) -> itemPath.removePrefix(prefix)
                else -> continue
            }
            if (relativePath.isEmpty()) continue

            val mode = item["mode"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val type = item["type"]?.jsonPrimitive?.contentOrNull.orEmpty()

            if (mode == GIT_MODE_SYMLINK || type == "symlink") {
                throw SecurityException("Symlink entry rejected in GitHub skill bundle: $relativePath")
            }
            if (mode == GIT_MODE_SUBMODULE || type == "commit" || type == "submodule") {
                throw SecurityException("Submodule entry rejected in GitHub skill bundle: $relativePath")
            }
            if (type == "tree" || mode == GIT_MODE_TREE) {
                continue
            }
            if (type != "blob") {
                throw SecurityException("Unsupported git entry type '$type' in GitHub skill bundle: $relativePath")
            }

            if (isIgnoredBundleMetadata(relativePath)) continue
            val normalizedRel = validateAndNormalizeBundleRelativePath(relativePath)
            if (!seenPaths.add(normalizedRel)) continue

            if (results.size >= AssistantWorkspaceManager.MAX_ZIP_ENTRIES) {
                throw IOException(
                    "GitHub skill bundle exceeds entry limit (${AssistantWorkspaceManager.MAX_ZIP_ENTRIES} files).",
                )
            }
            val size = item["size"]?.jsonPrimitive?.longOrNull
            results.add(
                RemoteBundleEntry(
                    relativePath = normalizedRel,
                    fullRepoPath = itemPath,
                    declaredSizeBytes = size,
                ),
            )
        }
        return results
    }

    private fun fetchFolderEntriesViaContentsApi(folder: GitHubFolderBundleDescriptor): List<RemoteBundleEntry> {
        val results = mutableListOf<RemoteBundleEntry>()
        val seenPaths = mutableSetOf<String>()
        val basePrefix = if (folder.folderPath.isEmpty()) "" else "${folder.folderPath.trimEnd('/')}/"

        fun walkDir(repoPath: String, depth: Int) {
            if (depth > MAX_CONTENTS_DEPTH) {
                throw IOException("GitHub skill bundle directory nesting exceeds safety limit.")
            }
            val urlBuilder = HttpUrl.Builder()
                .scheme("https")
                .host("api.github.com")
                .addPathSegment("repos")
                .addPathSegment(folder.owner)
                .addPathSegment(folder.repo)
                .addPathSegment("contents")
            if (repoPath.isNotEmpty()) {
                repoPath.split('/').filter { it.isNotEmpty() }.forEach { seg ->
                    urlBuilder.addPathSegment(seg)
                }
            }
            urlBuilder.addQueryParameter("ref", folder.ref)

            val jsonText = fetchApiJsonString(urlBuilder.build().toString())
            val element = runCatching { JSON.parseToJsonElement(jsonText) }.getOrNull()
                ?: throw IOException("Unexpected response from GitHub Contents API.")
            val arr = element as? JsonArray
                ?: throw IllegalArgumentException("GitHub URL does not point to a directory.")

            for (entryEl in arr) {
                val obj = entryEl as? JsonObject ?: continue
                val type = obj["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val itemPath = obj["path"]?.jsonPrimitive?.contentOrNull ?: continue
                val relativePath = if (basePrefix.isEmpty()) itemPath else itemPath.removePrefix(basePrefix)

                when (type) {
                    "symlink" -> throw SecurityException("Symlink entry rejected in GitHub skill bundle: $relativePath")
                    "submodule" -> throw SecurityException("Submodule entry rejected in GitHub skill bundle: $relativePath")
                    "dir" -> walkDir(itemPath, depth + 1)
                    "file" -> {
                        if (isIgnoredBundleMetadata(relativePath)) continue
                        val normalizedRel = validateAndNormalizeBundleRelativePath(relativePath)
                        if (!seenPaths.add(normalizedRel)) continue
                        if (results.size >= AssistantWorkspaceManager.MAX_ZIP_ENTRIES) {
                            throw IOException(
                                "GitHub skill bundle exceeds entry limit (${AssistantWorkspaceManager.MAX_ZIP_ENTRIES} files).",
                            )
                        }
                        results.add(
                            RemoteBundleEntry(
                                relativePath = normalizedRel,
                                fullRepoPath = itemPath,
                                declaredSizeBytes = obj["size"]?.jsonPrimitive?.longOrNull,
                            ),
                        )
                    }
                    else -> throw SecurityException("Unsupported GitHub entry type '$type': $relativePath")
                }
            }
        }

        walkDir(folder.folderPath, depth = 0)
        return results
    }

    private fun fetchApiJsonString(initialUrl: String): String {
        val tempFile = File.createTempFile("agynt_gh_api_", ".json")
        try {
            streamUrlToFile(
                initialUrl = initialUrl,
                destFile = tempFile,
                maxFileBytes = MAX_API_RESPONSE_BYTES,
                remainingBundleBytes = MAX_API_RESPONSE_BYTES,
                isApiRequest = true,
            )
            return tempFile.readText(Charsets.UTF_8)
        } finally {
            tempFile.delete()
        }
    }

    private data class StreamResult(
        val bytesWritten: Long,
        val magic: ByteArray,
        val magicLen: Int,
    )

    private fun streamUrlToFile(
        initialUrl: String,
        destFile: File,
        maxFileBytes: Long,
        remainingBundleBytes: Long,
        isApiRequest: Boolean,
    ): StreamResult {
        var currentUrl = initialUrl
        var redirects = 0
        while (true) {
            val parsed = currentUrl.toHttpUrlOrNull()
                ?: throw IllegalArgumentException("Invalid GitHub URL.")
            validateAllowedGitHubHost(parsed.scheme, parsed.host, parsed.port, parsed.username, parsed.password)

            val requestBuilder = Request.Builder()
                .url(parsed)
                .header("User-Agent", "Agynt-Android/1.0")
                .get()
            if (isApiRequest || parsed.host.equals("api.github.com", ignoreCase = true)) {
                requestBuilder
                    .header("Accept", "application/vnd.github+json")
                    .header("X-GitHub-Api-Version", "2022-11-28")
            }

            client.newCall(requestBuilder.build()).execute().use { response ->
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
                    throw mapHttpError(response, isApiRequest)
                }

                val body = response.body
                val effectiveLimit = minOf(maxFileBytes, remainingBundleBytes)
                val declaredLen = body.contentLength()
                if (declaredLen > maxFileBytes) {
                    throw IOException("Remote skill exceeds size limit (${maxFileBytes / (1024 * 1024)} MiB).")
                }
                if (declaredLen > remainingBundleBytes) {
                    throw IOException("Remote skill bundle exceeds 20 MiB total size limit.")
                }

                val buf = ByteArray(16 * 1024)
                val magic = ByteArray(4)
                var magicLen = 0
                var total = 0L
                body.byteStream().use { input ->
                    destFile.outputStream().use { out ->
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            total += n
                            if (total > maxFileBytes) {
                                throw IOException("Remote skill exceeds size limit (${maxFileBytes / (1024 * 1024)} MiB).")
                            }
                            if (total > effectiveLimit) {
                                throw IOException("Remote skill bundle exceeds 20 MiB total size limit.")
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
                return StreamResult(bytesWritten = total, magic = magic, magicLen = magicLen)
            }
        }
    }

    private fun mapHttpError(response: Response, isApiRequest: Boolean): IOException {
        val code = response.code
        val remaining = response.header("X-RateLimit-Remaining")?.trim()
        val retryAfter = response.header("Retry-After")?.trim()
        val errorSnippet = runCatching { response.body.string().take(512) }.getOrDefault("")
        val looksLikeRateLimit = code == 429 ||
            remaining == "0" ||
            !retryAfter.isNullOrEmpty() ||
            errorSnippet.contains("rate limit", ignoreCase = true) ||
            (isApiRequest && code == 403)

        if (looksLikeRateLimit) {
            val retryHint = retryAfter?.let { " Retry after ${it}s," } ?: ""
            return GitHubRateLimitException(
                "GitHub API rate limit reached (HTTP $code).$retryHint Wait a few minutes or import a .zip archive or direct SKILL.md link instead.",
            )
        }
        if (isApiRequest && code == 404) {
            return IOException(
                "GitHub folder or branch not found (HTTP 404). Verify the repository, branch, and folder path.",
            )
        }
        return IOException("GitHub download failed (HTTP $code).")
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
        private const val MAX_CONTENTS_DEPTH = 16
        private const val MAX_API_RESPONSE_BYTES = 10L * 1024 * 1024
        private const val GIT_MODE_SYMLINK = "120000"
        private const val GIT_MODE_SUBMODULE = "160000"
        private const val GIT_MODE_TREE = "040000"
        private val JSON = Json { ignoreUnknownKeys = true }
        private val ALLOWED_REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        private val ALLOWED_HOSTS = setOf(
            "github.com",
            "api.github.com",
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

            if (host == "api.github.com") {
                throw IllegalArgumentException(
                    "Use a github.com folder or file URL (e.g. https://github.com/owner/repo/tree/main/skills/my-skill).",
                )
            }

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
                    val pointsToMarkdown = dirSegments.lastOrNull()?.endsWith(".md", ignoreCase = true) == true
                    val fileSegments = if (pointsToMarkdown) {
                        dirSegments
                    } else {
                        dirSegments + AssistantWorkspaceManager.SKILL_FILENAME
                    }
                    val fetchUrl = buildRawGitHubUrl(listOf(owner, repo, branch) + fileSegments)
                    val suggested = if (dirSegments.isEmpty()) repo else deriveSuggestedName(fileSegments)
                    val descriptor = if (pointsToMarkdown) {
                        null
                    } else {
                        val normalizedFolder = if (dirSegments.isEmpty()) {
                            ""
                        } else {
                            validateAndNormalizeBundleRelativePath(dirSegments.joinToString("/"))
                        }
                        GitHubFolderBundleDescriptor(
                            owner = owner,
                            repo = repo,
                            ref = branch,
                            folderPath = normalizedFolder,
                            fallbackSkillMdUrl = fetchUrl,
                        )
                    }
                    return ResolvedGitHubSkillUrl(
                        fetchUrl = fetchUrl,
                        isZip = false,
                        suggestedName = suggested,
                        folderBundle = descriptor,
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
                    "Use a GitHub file or folder URL (e.g. https://github.com/owner/repo/tree/main/skills/my-skill).",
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

        internal fun validateAndNormalizeBundleRelativePath(rawPath: String): String {
            if (rawPath.contains('\u0000') || rawPath.contains('\\')) {
                throw SecurityException("Invalid path in GitHub skill bundle: $rawPath")
            }
            val trimmed = rawPath.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("/")) {
                throw SecurityException("Absolute or empty path rejected in GitHub skill bundle: $rawPath")
            }
            val parts = trimmed.split('/')
            if (parts.any { it.isEmpty() || it == "." || it == ".." }) {
                throw SecurityException("Path traversal rejected in GitHub skill bundle: $rawPath")
            }
            return parts.joinToString("/")
        }

        private fun isIgnoredBundleMetadata(rawPath: String): Boolean {
            val cleaned = rawPath.trimStart('/')
            return cleaned.isEmpty() ||
                cleaned.startsWith("__MACOSX/") ||
                cleaned == "__MACOSX" ||
                cleaned.substringAfterLast('/') == ".DS_Store"
        }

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
                throw SecurityException("Only github.com, api.github.com, and raw.githubusercontent.com URLs are supported.")
            }
        }

        private fun deriveSuggestedName(segments: List<String>): String? {
            if (segments.isEmpty()) return null
            val last = segments.last()
            return if (last.equals(AssistantWorkspaceManager.SKILL_FILENAME, ignoreCase = true) && segments.size >= 2) {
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
