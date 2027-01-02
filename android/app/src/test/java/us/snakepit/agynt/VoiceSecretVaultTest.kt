package us.snakepit.agynt

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import us.snakepit.agynt.security.EncryptedPayload
import us.snakepit.agynt.security.VaultCipherEngine
import us.snakepit.agynt.security.VoiceSecretVault
import java.io.File
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class VoiceSecretVaultTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class JvmAesGcmCipherEngine : VaultCipherEngine {
        private val secretKey: SecretKey = KeyGenerator.getInstance("AES").apply {
            init(256, SecureRandom())
        }.generateKey()

        override fun encrypt(plaintext: ByteArray): EncryptedPayload {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
            cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
            return EncryptedPayload(iv = iv, ciphertext = cipher.doFinal(plaintext))
        }

        override fun decrypt(payload: EncryptedPayload): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, payload.iv))
            return cipher.doFinal(payload.ciphertext)
        }
    }

    @Test
    fun encryptsAndDecryptsVoiceApiKeysWithoutPlaintextOnDisk() {
        val vaultFile = File(tempFolder.root, "voice_vault.json")
        val vault = VoiceSecretVault(vaultFile, JvmAesGcmCipherEngine())

        vault.storeApiKey("openai", "sk-proj-openai-voice-secret-123")
        vault.storeApiKey("elevenlabs", "xi-elevenlabs-secret-456")
        vault.storeApiKey("gemini", "AIzaSyGeminiVoiceSecret789")

        val raw = vaultFile.readText(Charsets.UTF_8)
        assertFalse("Vault must not contain plaintext OpenAI key", raw.contains("sk-proj-openai-voice-secret-123"))
        assertFalse("Vault must not contain plaintext ElevenLabs key", raw.contains("xi-elevenlabs-secret-456"))
        assertFalse("Vault must not contain plaintext Gemini key", raw.contains("AIzaSyGeminiVoiceSecret789"))

        assertEquals("sk-proj-openai-voice-secret-123", vault.loadApiKey("openai"))
        assertEquals("xi-elevenlabs-secret-456", vault.loadApiKey("elevenlabs"))
        assertEquals("AIzaSyGeminiVoiceSecret789", vault.loadApiKey("gemini"))
        assertEquals(setOf("openai", "elevenlabs", "gemini"), vault.configuredProviders())
        assertTrue(vault.hasApiKey("openai"))
        assertFalse(vault.hasApiKey("groq"))

        assertTrue(vault.deleteApiKey("elevenlabs"))
        assertNull(vault.loadApiKey("elevenlabs"))
        assertEquals(setOf("openai", "gemini"), vault.configuredProviders())
    }

    @Test
    fun usesFresh12ByteIvOnEveryWrite() {
        val vaultFile = File(tempFolder.root, "voice_vault.json")
        val vault = VoiceSecretVault(vaultFile, JvmAesGcmCipherEngine())
        val ivRegex = Regex("\"ivBase64\":\\s*\"([^\"]+)\"")

        vault.storeApiKey("openai", "sk-same-secret")
        val iv1Base64 = ivRegex.find(vaultFile.readText(Charsets.UTF_8))!!.groupValues[1]
        val iv1 = Base64.getDecoder().decode(iv1Base64)
        assertEquals(12, iv1.size)

        vault.storeApiKey("openai", "sk-same-secret")
        val iv2Base64 = ivRegex.find(vaultFile.readText(Charsets.UTF_8))!!.groupValues[1]
        val iv2 = Base64.getDecoder().decode(iv2Base64)
        assertEquals(12, iv2.size)
        assertNotEquals("Each write must use a fresh random IV", iv1Base64, iv2Base64)
    }

    @Test(expected = AEADBadTagException::class)
    fun tamperedCiphertextFailsGcmAuthentication() {
        val vaultFile = File(tempFolder.root, "voice_vault.json")
        val vault = VoiceSecretVault(vaultFile, JvmAesGcmCipherEngine())
        vault.storeApiKey("groq", "gsk_voice_secret_tamper")

        val raw = vaultFile.readText(Charsets.UTF_8)
        val regex = Regex("\"ciphertextBase64\":\\s*\"([^\"]+)\"")
        val match = regex.find(raw) ?: error("Missing ciphertextBase64")
        val bytes = Base64.getDecoder().decode(match.groupValues[1])
        bytes[0] = (bytes[0].toInt() xor 0xFF).toByte()
        val flipped = Base64.getEncoder().encodeToString(bytes)
        vaultFile.writeText(raw.replace(match.groupValues[1], flipped), Charsets.UTF_8)

        vault.loadApiKey("groq")
    }
}
