package us.snakepit.agynt

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import us.snakepit.agynt.backup.Argon2Params
import us.snakepit.agynt.backup.BackupCrypto
import us.snakepit.agynt.backup.BackupValidationException
import us.snakepit.agynt.backup.WrongPassphraseException

class BackupCryptoTest {
    private val fastParams = Argon2Params(memoryKiB = 1024, iterations = 1, parallelism = 1)

    @Test
    fun encryptDecryptRoundtripSucceeds() {
        val plaintext = "Agynt full workspace archive payload 1234567890".repeat(200).toByteArray(Charsets.UTF_8)
        val encrypted = BackupCrypto.encrypt(plaintext, "correct-horse-battery-staple", fastParams)

        assertTrue(BackupCrypto.isEncryptedBackup(encrypted))
        assertFalse(BackupCrypto.isZipArchive(encrypted))
        assertTrue(encrypted.size > BackupCrypto.HEADER_BYTES + plaintext.size)

        val decrypted = BackupCrypto.decrypt(encrypted, "correct-horse-battery-staple")
        assertArrayEquals(plaintext, decrypted)
    }

    @Test(expected = WrongPassphraseException::class)
    fun wrongPassphraseThrowsWrongPassphraseException() {
        val plaintext = "secret workspace data".toByteArray(Charsets.UTF_8)
        val encrypted = BackupCrypto.encrypt(plaintext, "right-passphrase", fastParams)
        BackupCrypto.decrypt(encrypted, "wrong-passphrase")
    }

    @Test(expected = WrongPassphraseException::class)
    fun tamperedCiphertextFailsAuthentication() {
        val plaintext = "important data".toByteArray(Charsets.UTF_8)
        val encrypted = BackupCrypto.encrypt(plaintext, "pass123", fastParams)
        val tampered = encrypted.copyOf()
        tampered[tampered.lastIndex] = (tampered[tampered.lastIndex].toInt() xor 0xFF).toByte()
        BackupCrypto.decrypt(tampered, "pass123")
    }

    @Test(expected = WrongPassphraseException::class)
    fun tamperedHeaderAadFailsAuthentication() {
        val plaintext = "aad protected data".toByteArray(Charsets.UTF_8)
        val encrypted = BackupCrypto.encrypt(plaintext, "pass123", fastParams)
        val tampered = encrypted.copyOf()
        // Flip a bit in the nonce (part of the authenticated header AAD)
        tampered[BackupCrypto.HEADER_BYTES - 1] = (tampered[BackupCrypto.HEADER_BYTES - 1].toInt() xor 0x01).toByte()
        BackupCrypto.decrypt(tampered, "pass123")
    }

    @Test(expected = BackupValidationException::class)
    fun invalidMagicThrowsValidationException() {
        val bogus = ByteArray(100) { 0x42 }
        BackupCrypto.decrypt(bogus, "pass123")
    }

    @Test
    fun detectsZipVsEncryptedHeaders() {
        val zipHeader = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00)
        assertTrue(BackupCrypto.isZipArchive(zipHeader))
        assertFalse(BackupCrypto.isEncryptedBackup(zipHeader))

        val encrypted = BackupCrypto.encrypt("hi".toByteArray(), "pw", fastParams)
        assertEquals(true, BackupCrypto.isEncryptedBackup(encrypted))
        assertEquals(false, BackupCrypto.isZipArchive(encrypted))
    }
}
