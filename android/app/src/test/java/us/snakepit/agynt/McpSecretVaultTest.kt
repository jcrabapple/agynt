package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import us.snakepit.agynt.security.EncryptedPayload
import us.snakepit.agynt.security.McpSecretVault
import us.snakepit.agynt.security.StoredMcpSecret
import us.snakepit.agynt.security.VaultCipherEngine
import java.io.File
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class McpSecretVaultTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class JvmAesGcmCipherEngine : VaultCipherEngine {
        private val secretKey: SecretKey = KeyGenerator.getInstance("AES").apply {
            init(256, SecureRandom())
        }.generateKey()

        override fun encrypt(plaintext: ByteArray): EncryptedPayload {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            return EncryptedPayload(iv = cipher.iv, ciphertext = cipher.doFinal(plaintext))
        }

        override fun decrypt(payload: EncryptedPayload): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, payload.iv))
            return cipher.doFinal(payload.ciphertext)
        }
    }

    @Test
    fun encryptsAndDecryptsMcpSecretsWithoutPlaintextLeakOnDisk() {
        val vaultFile = File(tempFolder.root, "mcp_vault.json")
        val vault = McpSecretVault(vaultFile, JvmAesGcmCipherEngine())

        val secret = StoredMcpSecret(
            bearerToken = "ghp_super_secret_token_999",
            headers = mapOf("X-Api-Key" to "api_secret_header_value"),
            env = mapOf("DATABASE_URL" to "postgres://user:pass@localhost/db"),
        )
        vault.storeSecret("mcp_vault_1", secret)

        val raw = vaultFile.readText(Charsets.UTF_8)
        assertFalse("Vault file must not contain plaintext bearer token", raw.contains("ghp_super_secret_token_999"))
        assertFalse("Vault file must not contain plaintext header value", raw.contains("api_secret_header_value"))
        assertFalse("Vault file must not contain plaintext env value", raw.contains("postgres://user:pass@localhost/db"))

        val loaded = vault.loadSecret("mcp_vault_1")
        assertNotNull(loaded)
        assertEquals("ghp_super_secret_token_999", loaded!!.bearerToken)
        assertEquals("api_secret_header_value", loaded.headers["X-Api-Key"])
        assertEquals("postgres://user:pass@localhost/db", loaded.env["DATABASE_URL"])

        assertTrue(vault.deleteSecret("mcp_vault_1"))
        assertNull(vault.loadSecret("mcp_vault_1"))
    }

    @Test(expected = AEADBadTagException::class)
    fun tamperedVaultCiphertextFailsGcmAuthentication() {
        val vaultFile = File(tempFolder.root, "mcp_vault.json")
        val vault = McpSecretVault(vaultFile, JvmAesGcmCipherEngine())
        vault.storeSecret("mcp_tamper", StoredMcpSecret(bearerToken = "secret_tok"))

        val raw = vaultFile.readText(Charsets.UTF_8)
        val regex = Regex("\"ciphertextBase64\":\\s*\"([^\"]+)\"")
        val match = regex.find(raw) ?: error("Missing ciphertextBase64")
        val bytes = java.util.Base64.getDecoder().decode(match.groupValues[1])
        bytes[0] = (bytes[0].toInt() xor 0xFF).toByte()
        val flipped = java.util.Base64.getEncoder().encodeToString(bytes)
        vaultFile.writeText(raw.replace(match.groupValues[1], flipped), Charsets.UTF_8)

        vault.loadSecret("mcp_tamper")
    }
}
