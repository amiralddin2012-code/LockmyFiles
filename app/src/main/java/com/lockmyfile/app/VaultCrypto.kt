package com.lockmyfile.app

import android.util.Base64
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

object VaultCrypto {
    private const val ITERATIONS = 240_000
    private const val KEY_BITS = 256
    private const val IV_BYTES = 12
    private const val TAG_BYTES = 16
    private const val TAG_BITS = 128
    private val random = SecureRandom()
    private val verifierText = "LockMyFile vault password verifier v1".toByteArray(Charsets.UTF_8)

    fun newSalt(): ByteArray = ByteArray(16).also(random::nextBytes)

    fun deriveKey(password: String, salt: ByteArray): SecretKey {
        require(password.isNotEmpty()) { "Password is empty" }
        val spec = PBEKeySpec(password.toCharArray(), salt, ITERATIONS, KEY_BITS)
        return try {
            SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded, "AES")
        } finally { spec.clearPassword() }
    }

    fun verifier(key: SecretKey): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key.encoded, "HmacSHA256"))
        return mac.doFinal(verifierText)
    }

    fun verify(key: SecretKey, expected: ByteArray): Boolean = MessageDigest.isEqual(verifier(key), expected)

    fun encryptFile(input: java.io.InputStream, destination: File, key: SecretKey) {
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        FileOutputStream(destination).use { output ->
            output.write(iv)
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                val encrypted = cipher.update(buffer, 0, count)
                if (encrypted != null) output.write(encrypted)
            }
            output.write(cipher.doFinal())
            output.fd.sync()
        }
    }

    // Plaintext is written to a private temporary file and is not released to the caller
    // until GCM authentication (including the tag) has succeeded.
    fun decryptVerified(encryptedFile: File, temporaryPlaintext: File, key: SecretKey) {
        require(encryptedFile.length() >= (IV_BYTES + TAG_BYTES).toLong()) { "Invalid encrypted file" }
        FileInputStream(encryptedFile).use { input ->
            val iv = ByteArray(IV_BYTES)
            var offset = 0
            while (offset < iv.size) {
                val count = input.read(iv, offset, iv.size - offset)
                if (count < 0) throw IllegalArgumentException("Invalid encrypted file")
                offset += count
            }
            val ciphertextLength = encryptedFile.length() - IV_BYTES - TAG_BYTES
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            FileOutputStream(temporaryPlaintext).use { output ->
                var remaining = ciphertextLength
                val buffer = ByteArray(64 * 1024)
                while (remaining > 0) {
                    val wanted = minOf(buffer.size.toLong(), remaining).toInt()
                    val count = input.read(buffer, 0, wanted)
                    if (count < 0) throw IllegalArgumentException("Truncated encrypted file")
                    val plain = cipher.update(buffer, 0, count)
                    if (plain != null) output.write(plain)
                    remaining -= count
                }
                val tag = ByteArray(TAG_BYTES)
                var tagOffset = 0
                while (tagOffset < tag.size) {
                    val count = input.read(tag, tagOffset, tag.size - tagOffset)
                    if (count < 0) throw IllegalArgumentException("Missing authentication tag")
                    tagOffset += count
                }
                output.write(cipher.doFinal(tag))
                output.fd.sync()
            }
        }
    }

    fun encryptBytes(data: ByteArray, key: SecretKey): ByteArray {
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        return iv + cipher.doFinal(data)
    }

    fun decryptBytes(data: ByteArray, key: SecretKey): ByteArray {
        require(data.size >= IV_BYTES + TAG_BYTES) { "Invalid encrypted metadata" }
        val iv = data.copyOfRange(0, IV_BYTES)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        return cipher.doFinal(data, IV_BYTES, data.size - IV_BYTES)
    }

    fun encode(data: ByteArray): String = Base64.encodeToString(data, Base64.NO_WRAP)
    fun decode(value: String): ByteArray = Base64.decode(value, Base64.DEFAULT)
}
