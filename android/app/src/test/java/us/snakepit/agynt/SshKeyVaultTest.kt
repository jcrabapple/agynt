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
import us.snakepit.agynt.security.SshKeyVault
import us.snakepit.agynt.security.VaultCipherEngine
import java.io.File
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SshKeyVaultTest {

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
    fun generatesEd25519KeypairWithOpenSshPublicKeyAndSha256Fingerprint() {
        val vault = SshKeyVault(
            vaultFile = File(tempFolder.root, "vault.json"),
            cipherEngine = JvmAesGcmCipherEngine(),
        )
        val kp = vault.generateEd25519Keypair(comment = "agynt@test")

        assertTrue(kp.publicKeyOpenSsh.startsWith("ssh-ed25519 "))
        assertTrue(kp.publicKeyOpenSsh.endsWith(" agynt@test"))
        assertTrue(kp.fingerprintSha256.startsWith("SHA256:"))
        assertTrue(kp.privateKeyPem.contains("PRIVATE KEY"))
    }

    @Test
    fun storesLoadsAndDeletesEncryptedCredentialsWithoutPlaintextLeak() {
        val vaultFile = File(tempFolder.root, "vault.json")
        val vault = SshKeyVault(vaultFile, JvmAesGcmCipherEngine())
        val kp = vault.generateEd25519Keypair("agynt@unit")
        val passphrase = "super-secret-passphrase-123"

        assertNull(vault.loadKey("missing"))

        vault.storeKey(
            keyRef = "host_1",
            privateKeyPem = kp.privateKeyPem,
            passphrase = passphrase,
            publicKeyOpenSsh = kp.publicKeyOpenSsh,
        )

        val onDisk = vaultFile.readText(Charsets.UTF_8)
        assertFalse("vault.json must not contain plaintext passphrase", onDisk.contains(passphrase))
        assertFalse("vault.json must not contain plaintext private key", onDisk.contains("PRIVATE KEY"))

        val loaded = vault.loadKey("host_1")
        assertNotNull(loaded)
        assertEquals(kp.privateKeyPem, loaded!!.privateKeyPem)
        assertEquals(passphrase, loaded.passphrase)
        assertEquals(kp.publicKeyOpenSsh, loaded.publicKeyOpenSsh)

        assertTrue(vault.deleteKey("host_1"))
        assertFalse(vault.deleteKey("host_1"))
        assertNull(vault.loadKey("host_1"))
    }

    @Test(expected = AEADBadTagException::class)
    fun tamperedCiphertextFailsGcmAuthentication() {
        val vaultFile = File(tempFolder.root, "vault.json")
        val vault = SshKeyVault(vaultFile, JvmAesGcmCipherEngine())
        vault.storeKey("host_tamper", "fake-private-key-material", passphrase = "pw")

        val raw = vaultFile.readText(Charsets.UTF_8)
        val regex = Regex("\"ciphertextBase64\":\\s*\"([^\"]+)\"")
        val match = regex.find(raw) ?: error("Missing ciphertextBase64 in vault.json")
        val orig = java.util.Base64.getDecoder().decode(match.groupValues[1])
        orig[0] = (orig[0].toInt() xor 0xFF).toByte()
        val flipped = java.util.Base64.getEncoder().encodeToString(orig)
        vaultFile.writeText(raw.replace(match.groupValues[1], flipped), Charsets.UTF_8)

        vault.loadKey("host_tamper")
    }
}
