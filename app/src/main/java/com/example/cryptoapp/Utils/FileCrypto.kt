package com.example.cryptoapp

import com.example.cryptoapp.L10n
import com.example.cryptoapp.R

import com.example.cryptoapp.Utils.MessageDigestUtils
import org.bouncycastle.jce.provider.BouncyCastleProvider
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.InterruptedIOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.KeyFactory
import java.security.SecureRandom
import java.security.Security
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Streaming file encryption and decryption.
 *
 * Symmetric algorithms derive keys from passwords; RSA/SM2 wrap only the random session key. File content still uses
 * authenticated AES/SM4-GCM streaming, supporting large files and detecting tampering or incorrect keys.
 * V1 AES-GCM files and older AES/ECB files remain decryptable.
 */
class FileCrypto(
    private val secret: String,
    private val algorithm: Algorithm = Algorithm.AES_GCM
) {
    enum class Algorithm(private val titleProvider: () -> String, val asymmetric: Boolean) {
        AES_GCM({ "AES-256-GCM" }, false),
        SM4_GCM({ "SM4-GCM" }, false),
        RSA_OAEP({ L10n.textOr(R.string.l10n_rsa_2048_oaep_hybrid_encryption, "RSA-2048 OAEP (hybrid encryption)") }, true),
        SM2({ L10n.textOr(R.string.l10n_sm2_hybrid_encryption, "SM2 (hybrid encryption)") }, true);

        val title: String get() = titleProvider()
    }

    private val random = SecureRandom()

    fun encrypt(inputPath: String, outputPath: String) = encrypt(File(inputPath), File(outputPath))
    fun decrypt(inputPath: String, outputPath: String) = decrypt(File(inputPath), File(outputPath))

    fun encrypt(inputFile: File, outputFile: File): Boolean =
        transformFile(inputFile, outputFile, ::encrypt)

    fun decrypt(inputFile: File, outputFile: File): Boolean =
        transformFile(inputFile, outputFile, ::decrypt)

    private fun transformFile(input: File, output: File,
                              transform: (FileInputStream, FileOutputStream) -> Boolean): Boolean = runCatching {
        val destination = output.canonicalFile
        require(input.canonicalFile != destination)
        require(!destination.exists() || !Files.isSameFile(input.toPath(), destination.toPath()))
        val staged = Files.createTempFile(destination.parentFile!!.toPath(), ".toolbox-", ".tmp").toFile()
        try {
            val success = FileInputStream(input).use { from ->
                FileOutputStream(staged).use { to -> transform(from, to) }
            }
            if (!success || Thread.currentThread().isInterrupted) false
            else {
                Files.move(staged.toPath(), destination.toPath(),
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                true
            }
        } finally {
            staged.delete()
        }
    }.getOrDefault(false)

    /** Stream callers must stage output privately until this method returns true. */
    fun encrypt(input: FileInputStream, output: FileOutputStream): Boolean = runCatching {
        require(secret.isNotBlank()) { if (algorithm.asymmetric) L10n.textOr(R.string.l10n_paste_the_public_key, "Paste the public key") else L10n.textOr(R.string.l10n_password_cannot_be_empty, "Password cannot be empty") }
        ensureBc()
        val salt = if (algorithm.asymmetric) byteArrayOf() else randomBytes(SALT_SIZE)
        val iv = randomBytes(IV_SIZE)
        val contentKey = when (algorithm) {
            Algorithm.AES_GCM -> deriveKey(secret, salt, 32, "AES")
            Algorithm.SM4_GCM -> deriveKey(secret, salt, 16, "SM4")
            Algorithm.RSA_OAEP -> SecretKeySpec(randomBytes(32), "AES")
            Algorithm.SM2 -> SecretKeySpec(randomBytes(16), "SM4")
        }
        val wrappedKey = when (algorithm) {
            Algorithm.RSA_OAEP -> wrapKey(contentKey.encoded, "RSA/ECB/OAEPWithSHA-256AndMGF1Padding", "RSA", null)
            Algorithm.SM2 -> wrapKey(contentKey.encoded, "SM2", "EC", BouncyCastleProvider.PROVIDER_NAME)
            else -> byteArrayOf()
        }

        DataOutputStream(output).apply {
            write(MAGIC_V2)
            writeByte(algorithm.ordinal)
            writeByte(salt.size)
            writeByte(iv.size)
            writeInt(wrappedKey.size)
            write(salt)
            write(iv)
            write(wrappedKey)
            flush()
        }
        val cipher = contentCipher(algorithm, Cipher.ENCRYPT_MODE, contentKey, iv)
        transformStream(input, output, cipher)
    }.isSuccess

    fun decrypt(input: FileInputStream, output: FileOutputStream): Boolean = runCatching {
        require(secret.isNotBlank()) { L10n.textOr(R.string.l10n_password_or_private_key_cannot_be_empty, "Password or private key cannot be empty") }
        ensureBc()
        val buffered = BufferedInputStream(input)
        buffered.mark(MAX_HEADER_SIZE)
        val magic = ByteArray(MAGIC_V2.size)
        require(buffered.read(magic) == magic.size) { L10n.textOr(R.string.l10n_file_is_empty_or_has_an_incomplete_header, "File is empty or has an incomplete header") }
        when {
            magic.contentEquals(MAGIC_V2) -> decryptV2(buffered, output)
            magic.contentEquals(MAGIC_V1) -> decryptV1(buffered, output)
            else -> {
                buffered.reset()
                decryptLegacy(buffered, output)
            }
        }
    }.isSuccess

    private fun decryptV2(input: BufferedInputStream, output: FileOutputStream) {
        val data = DataInputStream(input)
        val storedAlgorithm = Algorithm.values().getOrNull(data.readUnsignedByte())
            ?: error(L10n.textOr(R.string.l10n_unsupported_file_encryption_algorithm, "Unsupported file encryption algorithm"))
        val saltSize = data.readUnsignedByte()
        val ivSize = data.readUnsignedByte()
        val wrappedSize = data.readInt()
        require(saltSize <= 64 && ivSize in 8..32 && wrappedSize in 0..16_384) { L10n.textOr(R.string.l10n_invalid_file_header_parameters, "Invalid file header parameters") }
        val salt = ByteArray(saltSize).also(data::readFully)
        val iv = ByteArray(ivSize).also(data::readFully)
        val wrapped = ByteArray(wrappedSize).also(data::readFully)
        val contentKey = when (storedAlgorithm) {
            Algorithm.AES_GCM -> deriveKey(secret, salt, 32, "AES")
            Algorithm.SM4_GCM -> deriveKey(secret, salt, 16, "SM4")
            Algorithm.RSA_OAEP -> SecretKeySpec(
                unwrapKey(wrapped, "RSA/ECB/OAEPWithSHA-256AndMGF1Padding", "RSA", null), "AES"
            )
            Algorithm.SM2 -> SecretKeySpec(
                unwrapKey(wrapped, "SM2", "EC", BouncyCastleProvider.PROVIDER_NAME), "SM4"
            )
        }
        val cipher = contentCipher(storedAlgorithm, Cipher.DECRYPT_MODE, contentKey, iv)
        transformStream(input, output, cipher)
    }

    private fun decryptV1(input: BufferedInputStream, output: FileOutputStream) {
        val salt = ByteArray(SALT_SIZE)
        val iv = ByteArray(IV_SIZE)
        require(input.read(salt) == salt.size && input.read(iv) == iv.size) { L10n.textOr(R.string.l10n_incomplete_file_header, "Incomplete file header") }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, deriveKey(secret, salt, 32, "AES"), GCMParameterSpec(128, iv))
        transformStream(input, output, cipher)
    }

    private fun contentCipher(type: Algorithm, mode: Int, key: SecretKeySpec, iv: ByteArray): Cipher {
        val keyAlgorithm = if (type == Algorithm.SM4_GCM || type == Algorithm.SM2) "SM4" else "AES"
        val cipher = if (keyAlgorithm == "SM4") Cipher.getInstance("SM4/GCM/NoPadding", "BC")
        else Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(mode, key, GCMParameterSpec(128, iv), random)
        return cipher
    }

    private fun wrapKey(bytes: ByteArray, transformation: String, keyAlgorithm: String, provider: String?): ByteArray {
        val factory = if (provider == null) KeyFactory.getInstance(keyAlgorithm) else KeyFactory.getInstance(keyAlgorithm, provider)
        val key = factory.generatePublic(X509EncodedKeySpec(fromPem(secret)))
        val cipher = if (provider == null) Cipher.getInstance(transformation) else Cipher.getInstance(transformation, provider)
        cipher.init(Cipher.ENCRYPT_MODE, key, random)
        return cipher.doFinal(bytes)
    }

    private fun unwrapKey(bytes: ByteArray, transformation: String, keyAlgorithm: String, provider: String?): ByteArray {
        val factory = if (provider == null) KeyFactory.getInstance(keyAlgorithm) else KeyFactory.getInstance(keyAlgorithm, provider)
        val key = factory.generatePrivate(PKCS8EncodedKeySpec(fromPem(secret)))
        val cipher = if (provider == null) Cipher.getInstance(transformation) else Cipher.getInstance(transformation, provider)
        cipher.init(Cipher.DECRYPT_MODE, key)
        return cipher.doFinal(bytes)
    }

    private fun deriveKey(password: String, salt: ByteArray, size: Int, name: String): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, 120_000, size * 8)
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        spec.clearPassword()
        return SecretKeySpec(key, name)
    }

    private fun decryptLegacy(input: BufferedInputStream, output: FileOutputStream) {
        val legacyKey = SecretKeySpec(MessageDigestUtils.md5(secret), "AES")
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, legacyKey)
        transformStream(input, output, cipher)
    }

    private fun transformStream(input: InputStream, output: OutputStream, cipher: Cipher) {
        val buffer = ByteArray(BUFFER_SIZE)
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            val count = input.read(buffer)
            if (count < 0) break
            cipher.update(buffer, 0, count)?.let(output::write)
        }
        // Explicit finalization propagates AEAD tag and padding failures to the caller.
        output.write(cipher.doFinal())
        output.flush()
    }

    private fun fromPem(value: String): ByteArray {
        val content = value.replace(Regex("-----BEGIN [^-]+-----"), "")
            .replace(Regex("-----END [^-]+-----"), "")
            .replace(Regex("\\s"), "")
        return Base64.getDecoder().decode(content)
    }

    private fun randomBytes(size: Int) = ByteArray(size).also(random::nextBytes)

    private fun ensureBc() {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) !is BouncyCastleProvider) {
            Security.removeProvider(BouncyCastleProvider.PROVIDER_NAME)
            Security.insertProviderAt(BouncyCastleProvider(), 1)
        }
    }

    companion object {
        private val MAGIC_V2 = "TBXFILE2".toByteArray(Charsets.US_ASCII)
        private val MAGIC_V1 = "TBXFILE1".toByteArray(Charsets.US_ASCII)
        private const val SALT_SIZE = 16
        private const val IV_SIZE = 12
        private const val MAX_HEADER_SIZE = 20_000
        private const val BUFFER_SIZE = 64 * 1024
    }
}

/** For compatibility with the existing image preview format only. */
class BytesCrypto(password: String, useMD5: Boolean = true, @Suppress("UNUSED_PARAMETER") useUrlSafe: Boolean = true) {
    private val key = SecretKeySpec(if (useMD5) MessageDigestUtils.md5(password) else password.toByteArray(), "AES")

    fun encrypt(inputBytes: ByteArray): ByteArray = Cipher.getInstance("AES/ECB/PKCS5Padding").run {
        init(Cipher.ENCRYPT_MODE, key)
        doFinal(inputBytes)
    }

    fun decrypt(inputBytes: ByteArray): ByteArray = Cipher.getInstance("AES/ECB/PKCS5Padding").run {
        init(Cipher.DECRYPT_MODE, key)
        doFinal(inputBytes)
    }
}
