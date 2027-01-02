package us.snakepit.agynt.security

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.Base64

@Serializable
private data class StoredVoiceApiKey(
    val apiKey: String,
)

@Serializable
private data class VoiceVaultEntry(
    val ivBase64: String,
    val ciphertextBase64: String,
)

/**
 * Stores AES-256-GCM encrypted cloud voice provider API keys in `filesDir/voice_vault.json`.
 * Uses [AndroidKeyStoreCipherEngine] with random 12-byte GCM IVs and atomic file writes.
 * Zero voice API keys are ever stored in SQLite, SharedPreferences, logs, or preference backups.
 */
class VoiceSecretVault(
    private val vaultFile: File,
    private val cipherEngine: VaultCipherEngine = AndroidKeyStoreCipherEngine(keyAlias = VOICE_KEY_ALIAS),
) {
    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    @Volatile
    internal var onVaultAccess: ((Thread) -> Unit)? = null

    fun storeApiKey(providerKey: String, apiKey: String) = synchronized(lock) {
        onVaultAccess?.invoke(Thread.currentThread())
        val normalizedProvider = providerKey.trim().lowercase(java.util.Locale.US)
        require(normalizedProvider.isNotEmpty()) { "Voice provider key must not be blank" }
        val trimmedKey = apiKey.trim()
        val entries = readEntriesLocked().toMutableMap()
        if (trimmedKey.isEmpty()) {
            if (entries.remove(normalizedProvider) != null) {
                writeEntriesLocked(entries)
            }
            return@synchronized
        }
        val plaintext = json.encodeToString(StoredVoiceApiKey(apiKey = trimmedKey)).toByteArray(Charsets.UTF_8)
        val encrypted = cipherEngine.encrypt(plaintext)
        val b64 = Base64.getEncoder()
        entries[normalizedProvider] = VoiceVaultEntry(
            ivBase64 = b64.encodeToString(encrypted.iv),
            ciphertextBase64 = b64.encodeToString(encrypted.ciphertext),
        )
        writeEntriesLocked(entries)
    }

    fun loadApiKey(providerKey: String): String? = synchronized(lock) {
        onVaultAccess?.invoke(Thread.currentThread())
        val normalizedProvider = providerKey.trim().lowercase(java.util.Locale.US)
        if (normalizedProvider.isEmpty()) return@synchronized null
        val entry = readEntriesLocked()[normalizedProvider] ?: return@synchronized null
        val decoder = Base64.getDecoder()
        val payload = EncryptedPayload(
            iv = decoder.decode(entry.ivBase64),
            ciphertext = decoder.decode(entry.ciphertextBase64),
        )
        val plaintext = cipherEngine.decrypt(payload)
        json.decodeFromString<StoredVoiceApiKey>(String(plaintext, Charsets.UTF_8))
            .apiKey
            .trim()
            .takeIf { it.isNotEmpty() }
    }

    fun hasApiKey(providerKey: String): Boolean = synchronized(lock) {
        onVaultAccess?.invoke(Thread.currentThread())
        val normalizedProvider = providerKey.trim().lowercase(java.util.Locale.US)
        if (normalizedProvider.isEmpty()) return@synchronized false
        readEntriesLocked().containsKey(normalizedProvider)
    }

    fun configuredProviders(): Set<String> = synchronized(lock) {
        onVaultAccess?.invoke(Thread.currentThread())
        readEntriesLocked().keys.toSet()
    }

    fun deleteApiKey(providerKey: String): Boolean = synchronized(lock) {
        onVaultAccess?.invoke(Thread.currentThread())
        val normalizedProvider = providerKey.trim().lowercase(java.util.Locale.US)
        if (normalizedProvider.isEmpty()) return@synchronized false
        val entries = readEntriesLocked().toMutableMap()
        val removed = entries.remove(normalizedProvider) != null
        if (removed) writeEntriesLocked(entries)
        removed
    }

    private fun readEntriesLocked(): Map<String, VoiceVaultEntry> {
        if (!vaultFile.isFile) return emptyMap()
        val raw = runCatching { vaultFile.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
        if (raw.isBlank()) return emptyMap()
        return json.decodeFromString<Map<String, VoiceVaultEntry>>(raw)
    }

    private fun writeEntriesLocked(entries: Map<String, VoiceVaultEntry>) {
        val parent = vaultFile.parentFile ?: throw IllegalStateException("Invalid voice vault path")
        parent.mkdirs()
        val temp = File.createTempFile(".voice_vault_", ".tmp", parent)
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
        const val VOICE_KEY_ALIAS = "agynt_voice_vault_v1"
        const val DEFAULT_VAULT_FILENAME = "voice_vault.json"
    }
}
