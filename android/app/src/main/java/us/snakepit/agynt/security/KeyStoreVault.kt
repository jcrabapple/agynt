package us.snakepit.agynt.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.jcraft.jsch.JSch
import com.jcraft.jsch.KeyPair
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Security
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class EncryptedPayload(
    val iv: ByteArray,
    val ciphertext: ByteArray,
)

interface VaultCipherEngine {
    fun encrypt(plaintext: ByteArray): EncryptedPayload
    fun decrypt(payload: EncryptedPayload): ByteArray
}

/**
 * AndroidKeyStore-backed AES-256-GCM cipher engine for SSH private keys and passphrases.
 * Uses KeyStore-generated random 12-byte IVs (setRandomizedEncryptionRequired(true)).
 */
class AndroidKeyStoreCipherEngine(
    private val keyAlias: String = DEFAULT_KEY_ALIAS,
) : VaultCipherEngine {

    override fun encrypt(plaintext: ByteArray): EncryptedPayload {
        val secretKey = getOrCreateSecretKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val ciphertext = cipher.doFinal(plaintext)
        val iv = cipher.iv
        check(iv != null && iv.size == GCM_IV_BYTES) {
            "Expected $GCM_IV_BYTES-byte GCM IV from KeyStore, got ${iv?.size}"
        }
        return EncryptedPayload(iv = iv, ciphertext = ciphertext)
    }

    override fun decrypt(payload: EncryptedPayload): ByteArray {
        require(payload.iv.size == GCM_IV_BYTES) {
            "Invalid GCM IV length: ${payload.iv.size}"
        }
        val secretKey = getOrCreateSecretKey()
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, payload.iv))
        return cipher.doFinal(payload.ciphertext)
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getKey(keyAlias, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE_PROVIDER,
        )
        val spec = KeyGenParameterSpec.Builder(
            keyAlias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(AES_KEY_BITS)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    companion object {
        const val ANDROID_KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val DEFAULT_KEY_ALIAS = "agynt_ssh_vault_v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val AES_KEY_BITS = 256
        const val GCM_IV_BYTES = 12
        const val GCM_TAG_BITS = 128
    }
}

/**
 * Ensures full BouncyCastle (`bcprov-jdk18on`) is registered before Ed25519 /
 * Curve25519 operations, replacing Android's stripped platform `BC` provider.
 */
object SshCryptoInit {
    @Volatile
    private var initialized = false

    @Synchronized
    fun ensureBouncyCastle() {
        if (initialized) return
        val existing = Security.getProvider(BouncyCastleProvider.PROVIDER_NAME)
        if (existing == null || existing.javaClass.name != BouncyCastleProvider::class.java.name) {
            Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
            Security.insertProviderAt(BouncyCastleProvider(), 1)
        }
        JSch.setConfig("keypairgen.eddsa", "com.jcraft.jsch.bc.KeyPairGenEdDSA")
        JSch.setConfig("keypairgen_fromprivate.eddsa", "com.jcraft.jsch.bc.KeyPairGenEdDSA")
        JSch.setConfig("ssh-ed25519", "com.jcraft.jsch.bc.SignatureEd25519")
        JSch.setConfig("ssh-ed448", "com.jcraft.jsch.bc.SignatureEd448")
        JSch.setConfig("xdh", "com.jcraft.jsch.bc.XDH")
        initialized = true
    }
}

@Serializable
data class StoredSshCredential(
    val privateKeyPem: String,
    val passphrase: String? = null,
    val publicKeyOpenSsh: String? = null,
)

data class GeneratedSshKeypair(
    val privateKeyPem: String,
    val publicKeyOpenSsh: String,
    val fingerprintSha256: String,
)

@Serializable
private data class VaultEntry(
    val ivBase64: String,
    val ciphertextBase64: String,
)

/**
 * Stores AES-GCM encrypted SSH credentials in `filesDir/vault.json` (never in SQLite).
 */
class SshKeyVault(
    private val vaultFile: File,
    private val cipherEngine: VaultCipherEngine = AndroidKeyStoreCipherEngine(),
) {
    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = true }

    fun storeKey(
        keyRef: String,
        privateKeyPem: String,
        passphrase: String? = null,
        publicKeyOpenSsh: String? = null,
    ) = synchronized(lock) {
        val entries = readEntriesLocked().toMutableMap()
        val cred = StoredSshCredential(
            privateKeyPem = privateKeyPem,
            passphrase = passphrase?.ifEmpty { null },
            publicKeyOpenSsh = publicKeyOpenSsh?.ifEmpty { null },
        )
        val plaintext = json.encodeToString(cred).toByteArray(Charsets.UTF_8)
        val encrypted = cipherEngine.encrypt(plaintext)
        val b64 = Base64.getEncoder()
        entries[keyRef] = VaultEntry(
            ivBase64 = b64.encodeToString(encrypted.iv),
            ciphertextBase64 = b64.encodeToString(encrypted.ciphertext),
        )
        writeEntriesLocked(entries)
    }

    @Volatile
    internal var onVaultAccess: ((Thread) -> Unit)? = null

    fun loadKey(keyRef: String): StoredSshCredential? = synchronized(lock) {
        onVaultAccess?.invoke(Thread.currentThread())
        val entry = readEntriesLocked()[keyRef] ?: return@synchronized null
        val decoder = Base64.getDecoder()
        val payload = EncryptedPayload(
            iv = decoder.decode(entry.ivBase64),
            ciphertext = decoder.decode(entry.ciphertextBase64),
        )
        val plaintext = cipherEngine.decrypt(payload)
        json.decodeFromString<StoredSshCredential>(String(plaintext, Charsets.UTF_8))
    }

    fun deleteKey(keyRef: String): Boolean = synchronized(lock) {
        val entries = readEntriesLocked().toMutableMap()
        val removed = entries.remove(keyRef) != null
        if (removed) writeEntriesLocked(entries)
        removed
    }

    fun generateEd25519Keypair(comment: String = "agynt@android"): GeneratedSshKeypair {
        SshCryptoInit.ensureBouncyCastle()
        val kp = KeyPair.genKeyPair(JSch(), KeyPair.ED25519)
        try {
            val privOut = ByteArrayOutputStream()
            val pubOut = ByteArrayOutputStream()
            kp.writeOpenSSHv1PrivateKey(privOut, null)
            kp.writePublicKey(pubOut, comment)
            val fingerprint = computeSha256Fingerprint(kp.publicKeyBlob)
            return GeneratedSshKeypair(
                privateKeyPem = privOut.toString(Charsets.UTF_8.name()),
                publicKeyOpenSsh = pubOut.toString(Charsets.UTF_8.name()).trim(),
                fingerprintSha256 = fingerprint,
            )
        } finally {
            kp.dispose()
        }
    }

    private fun readEntriesLocked(): Map<String, VaultEntry> {
        if (!vaultFile.isFile) return emptyMap()
        val raw = runCatching { vaultFile.readText(Charsets.UTF_8) }.getOrNull().orEmpty()
        if (raw.isBlank()) return emptyMap()
        return json.decodeFromString<Map<String, VaultEntry>>(raw)
    }

    private fun writeEntriesLocked(entries: Map<String, VaultEntry>) {
        val parent = vaultFile.parentFile ?: throw IllegalStateException("Invalid vault path")
        parent.mkdirs()
        val temp = File.createTempFile(".vault_", ".tmp", parent)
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
        fun computeSha256Fingerprint(publicKeyBlob: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(publicKeyBlob)
            val encoded = Base64.getEncoder().withoutPadding().encodeToString(digest)
            return "SHA256:$encoded"
        }
    }
}
