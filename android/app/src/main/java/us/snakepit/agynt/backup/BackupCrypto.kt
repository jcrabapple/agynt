package us.snakepit.agynt.backup

import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.KeyParameter
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.Arrays

data class Argon2Params(
    val memoryKiB: Int = DEFAULT_MEMORY_KIB,
    val iterations: Int = DEFAULT_ITERATIONS,
    val parallelism: Int = DEFAULT_PARALLELISM,
) {
    init {
        require(memoryKiB in MIN_MEMORY_KIB..MAX_MEMORY_KIB) {
            "Argon2id memoryKiB out of safe bounds: $memoryKiB"
        }
        require(iterations in MIN_ITERATIONS..MAX_ITERATIONS) {
            "Argon2id iterations out of safe bounds: $iterations"
        }
        require(parallelism in MIN_PARALLELISM..MAX_PARALLELISM) {
            "Argon2id parallelism out of safe bounds: $parallelism"
        }
    }

    companion object {
        const val DEFAULT_MEMORY_KIB = 65_536 // 64 MiB
        const val DEFAULT_ITERATIONS = 3
        const val DEFAULT_PARALLELISM = 1

        const val MIN_MEMORY_KIB = 1_024
        const val MAX_MEMORY_KIB = 262_144 // 256 MiB safety cap
        const val MIN_ITERATIONS = 1
        const val MAX_ITERATIONS = 16
        const val MIN_PARALLELISM = 1
        const val MAX_PARALLELISM = 8
    }
}

/**
 * Encrypts and decrypts `.agyntbak` workspace archives using BouncyCastle
 * Argon2id key derivation and RFC 8439 ChaCha20-Poly1305 AEAD.
 *
 * Binary layout:
 * - [0..7]   Magic: "AGYNTBK1" (8 bytes)
 * - [8]      Envelope version: 1 (1 byte)
 * - [9..12]  Argon2id memoryKiB (uint32 BE)
 * - [13..16] Argon2id iterations (uint32 BE)
 * - [17..20] Argon2id parallelism (uint32 BE)
 * - [21..36] Salt (16 bytes)
 * - [37..48] ChaCha20-Poly1305 Nonce (12 bytes)
 * - [49..]   Ciphertext + 16-byte Poly1305 authentication tag
 *
 * The entire 49-byte header is authenticated as AAD.
 */
object BackupCrypto {
    private val MAGIC = "AGYNTBK1".toByteArray(Charsets.US_ASCII)
    private const val ENVELOPE_VERSION: Byte = 1
    private const val SALT_BYTES = 16
    private const val NONCE_BYTES = 12
    private const val KEY_BYTES = 32
    private const val TAG_BITS = 128
    const val HEADER_BYTES = 8 + 1 + 4 + 4 + 4 + SALT_BYTES + NONCE_BYTES // 49 bytes

    private val secureRandom = SecureRandom()

    fun isEncryptedBackup(data: ByteArray): Boolean {
        if (data.size < HEADER_BYTES + (TAG_BITS / 8)) return false
        for (i in MAGIC.indices) {
            if (data[i] != MAGIC[i]) return false
        }
        return true
    }

    fun isZipArchive(data: ByteArray): Boolean {
        if (data.size < 4) return false
        return data[0] == 0x50.toByte() &&
            data[1] == 0x4B.toByte() &&
            (data[2] == 0x03.toByte() || data[2] == 0x05.toByte() || data[2] == 0x07.toByte()) &&
            (data[3] == 0x04.toByte() || data[3] == 0x06.toByte() || data[3] == 0x08.toByte())
    }

    fun encrypt(
        plaintext: ByteArray,
        passphrase: String,
        params: Argon2Params = Argon2Params(),
    ): ByteArray {
        require(passphrase.isNotEmpty()) { "Backup passphrase must not be empty." }

        val salt = ByteArray(SALT_BYTES).also { secureRandom.nextBytes(it) }
        val nonce = ByteArray(NONCE_BYTES).also { secureRandom.nextBytes(it) }
        val header = ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.BIG_ENDIAN).apply {
            put(MAGIC)
            put(ENVELOPE_VERSION)
            putInt(params.memoryKiB)
            putInt(params.iterations)
            putInt(params.parallelism)
            put(salt)
            put(nonce)
        }.array()

        val key = deriveKey(passphrase, salt, params)
        try {
            val cipher = ChaCha20Poly1305()
            cipher.init(true, AEADParameters(KeyParameter(key), TAG_BITS, nonce, header))
            val output = ByteArray(cipher.getOutputSize(plaintext.size))
            var len = cipher.processBytes(plaintext, 0, plaintext.size, output, 0)
            len += cipher.doFinal(output, len)

            val result = ByteArrayOutputStream(HEADER_BYTES + len)
            result.write(header)
            result.write(output, 0, len)
            return result.toByteArray()
        } finally {
            Arrays.fill(key, 0.toByte())
        }
    }

    fun decrypt(
        encrypted: ByteArray,
        passphrase: String,
    ): ByteArray {
        if (passphrase.isEmpty()) {
            throw WrongPassphraseException("Please enter your backup passphrase.")
        }
        if (encrypted.size < HEADER_BYTES + (TAG_BITS / 8)) {
            throw BackupValidationException("Backup file is truncated or not a valid encrypted archive.")
        }
        for (i in MAGIC.indices) {
            if (encrypted[i] != MAGIC[i]) {
                throw BackupValidationException("Unrecognized backup file header.")
            }
        }

        val header = encrypted.copyOfRange(0, HEADER_BYTES)
        val buf = ByteBuffer.wrap(header).order(ByteOrder.BIG_ENDIAN)
        buf.position(MAGIC.size)
        val version = buf.get()
        if (version != ENVELOPE_VERSION) {
            throw BackupValidationException("Unsupported encrypted backup version: $version")
        }

        val memoryKiB = buf.int
        val iterations = buf.int
        val parallelism = buf.int
        val params = try {
            Argon2Params(memoryKiB = memoryKiB, iterations = iterations, parallelism = parallelism)
        } catch (e: IllegalArgumentException) {
            throw BackupValidationException("Invalid key derivation parameters in backup header.", e)
        }

        val salt = ByteArray(SALT_BYTES).also { buf.get(it) }
        val nonce = ByteArray(NONCE_BYTES).also { buf.get(it) }

        val key = deriveKey(passphrase, salt, params)
        try {
            val cipher = ChaCha20Poly1305()
            cipher.init(false, AEADParameters(KeyParameter(key), TAG_BITS, nonce, header))
            val ciphertextLen = encrypted.size - HEADER_BYTES
            val output = ByteArray(cipher.getOutputSize(ciphertextLen))
            var len = cipher.processBytes(encrypted, HEADER_BYTES, ciphertextLen, output, 0)
            len += cipher.doFinal(output, len)
            return if (len == output.size) output else output.copyOf(len)
        } catch (e: InvalidCipherTextException) {
            throw WrongPassphraseException("Incorrect backup passphrase or corrupted archive.", e)
        } finally {
            Arrays.fill(key, 0.toByte())
        }
    }

    private fun deriveKey(
        passphrase: String,
        salt: ByteArray,
        params: Argon2Params,
    ): ByteArray {
        val passBytes = passphrase.toByteArray(Charsets.UTF_8)
        try {
            val argonParams = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
                .withVersion(Argon2Parameters.ARGON2_VERSION_13)
                .withSalt(salt)
                .withMemoryAsKB(params.memoryKiB)
                .withIterations(params.iterations)
                .withParallelism(params.parallelism)
                .build()
            val generator = Argon2BytesGenerator()
            generator.init(argonParams)
            val key = ByteArray(KEY_BYTES)
            generator.generateBytes(passBytes, key)
            return key
        } finally {
            Arrays.fill(passBytes, 0.toByte())
        }
    }
}
