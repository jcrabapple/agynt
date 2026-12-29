package us.snakepit.agynt.security

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Base64

@Serializable
data class StoredMcpSecret(
    val bearerToken: String? = null,
    val headers: Map<String, String> = emptyMap(),
    val env: Map<String, String> = emptyMap(),
) {
    fun isEmpty(): Boolean =
        bearerToken.isNullOrBlank() && headers.isEmpty() && env.isEmpty()
}

@Serializable
private data class McpVaultEntry(
    val ivBase64: String,
    val ciphertextBase64: String,
)

/**
 * Stores AES-256-GCM encrypted external MCP server credentials (bearer tokens,
 * custom HTTP headers, and STDIO environment secrets) in `filesDir/mcp_vault.json`.
 * Zero secrets are ever stored in SQLite.
 */
class McpSecretVault(
    private val vaultFile: File,
    private val cipherEngine: VaultCipherEngine = AndroidKeyStoreCipherEngine(keyAlias = MCP_KEY_ALIAS),
) {
    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    @Volatile
    internal var onVaultAccess: ((Thread) -> Unit)? = null

    fun storeSecret(keyRef: String, secret: StoredMcpSecret) = synchronized(lock) {
        onVaultAccess?.invoke(Thread.currentThread())
        val entries = readEntriesLocked().toMutableMap()
        val normalized = StoredMcpSecret(
            bearerToken = secret.bearerToken?.trim()?.ifEmpty { null },
            headers = secret.headers
                .mapKeys { it.key.trim() }
                .filterKeys { it.isNotEmpty() },
            env = secret.env
                .mapKeys { it.key.trim() }
                .filterKeys { it.isNotEmpty() },
        )
        if (normalized.isEmpty()) {
            if (entries.remove(keyRef) != null) {
                writeEntriesLocked(entries)
            }
            return@synchronized
        }
        val plaintext = json.encodeToString(normalized).toByteArray(Charsets.UTF_8)
        val encrypted = cipherEngine.encrypt(plaintext)
        val b64 = Base64.getEncoder()
        entries[keyRef] = McpVaultEntry(
            ivBase64 = b64.encodeToString(encrypted.iv),
            ciphertextBase64 = b64.encodeToString(encrypted.ciphertext),
        )
        writeEntriesLocked(entries)
    }

    fun loadSecret(keyRef: String): StoredMcpSecret? = synchronized(lock) {
        onVaultAccess?.invoke(Thread.currentThread())
        val entry = readEntriesLocked()[keyRef] ?: return@synchronized null
        val decoder = Base64.getDecoder()
        val payload = EncryptedPayload(
            iv = decoder.decode(entry.ivBase64),
            ciphertext = decoder.decode(entry.ciphertextBase64),
        )
        val plaintext = cipherEngine.decrypt(payload)
        json.decodeFromString<StoredMcpSecret>(String(plaintext, Charsets.UTF_8))
    }

    fun deleteSecret(keyRef: String): Boolean = synchronized(lock) {
        onVaultAccess?.invoke(Thread.currentThread())
        val entries = readEntriesLocked().toMutableMap()
        val removed = entries.remove(keyRef) != null
        if (removed) writeEntriesLocked(entries)
        removed
    }

    private fun readEntriesLocked(): Map<String, McpVaultEntry> {
        if (!vaultFile.isFile) return emptyMap()
        val raw = runCatching { vaultFile.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
        if (raw.isBlank()) return emptyMap()
        return json.decodeFromString<Map<String, McpVaultEntry>>(raw)
    }

    private fun writeEntriesLocked(entries: Map<String, McpVaultEntry>) {
        val parent = vaultFile.parentFile ?: throw IllegalStateException("Invalid MCP vault path")
        parent.mkdirs()
        val temp = File.createTempFile(".mcp_vault_", ".tmp", parent)
        try {
            temp.writeText(json.encodeToString(entries) + "\n", Charsets.UTF_8)
            if (!temp.renameTo(vaultFile)) {
                temp.copyTo(vaultFile, overwrite = true)
                temp.delete()
            }
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
    }

    companion object {
        const val MCP_KEY_ALIAS = "agynt_mcp_vault_v1"
        const val DEFAULT_VAULT_FILENAME = "mcp_vault.json"
    }
}
