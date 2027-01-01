package com.lockmyfile.app

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import org.json.JSONObject
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import javax.crypto.SecretKey

data class VaultItem(val id: String, val name: String, val mime: String, val size: Long, val createdAt: Long, val category: String = "أخرى")

class VaultRepository(context: Context, private val vaultId: String = "default") {
    private val app = context.applicationContext
    private val preferences = app.getSharedPreferences(if (vaultId == "default") "vault_config" else "vault_config_$vaultId", Context.MODE_PRIVATE)
    private val directory = File(app.filesDir, if (vaultId == "default") "encrypted_vault" else "encrypted_vault_$vaultId").apply { mkdirs() }
    private val biometricAlias = if (vaultId == "default") "lockmyfiles_biometric" else "lockmyfiles_biometric_$vaultId"

    fun isConfigured(): Boolean = preferences.contains("salt") && preferences.contains("verifier")

    fun vaultName(): String = preferences.getString("vault_name", "خزنتي") ?: "خزنتي"
    fun setVaultName(name: String) {
        require(name.isNotBlank() && name.length <= 40)
        check(preferences.edit().putString("vault_name", name.trim()).commit())
    }

    fun setPin(pin: String, key: SecretKey) {
        require(pin.length >= 6 && pin.all { it.isDigit() }) { "PIN must contain at least 6 digits" }
        val salt = VaultCrypto.newSalt()
        val wrappingKey = VaultCrypto.deriveKey(pin, salt)
        val wrapped = VaultCrypto.encryptBytes(key.encoded, wrappingKey)
        check(preferences.edit().putString("pin_salt", VaultCrypto.encode(salt))
            .putString("pin_wrapped_key", VaultCrypto.encode(wrapped)).commit())
    }

    fun hasPin(): Boolean = preferences.contains("pin_wrapped_key")
    fun unlockWithPin(pin: String): SecretKey {
        require(hasPin()) { "PIN is not configured" }
        val salt = VaultCrypto.decode(preferences.getString("pin_salt", null) ?: error("PIN salt missing"))
        val wrapped = VaultCrypto.decode(preferences.getString("pin_wrapped_key", null) ?: error("PIN key missing"))
        val wrappingKey = VaultCrypto.deriveKey(pin, salt)
        return javax.crypto.spec.SecretKeySpec(VaultCrypto.decryptBytes(wrapped, wrappingKey), "AES")
    }

    fun clearPin() { preferences.edit().remove("pin_salt").remove("pin_wrapped_key").apply() }

    private fun biometricKey(): javax.crypto.SecretKey {
        val store = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(biometricAlias, null) as? javax.crypto.SecretKey)?.let { return it }
        val generator = javax.crypto.KeyGenerator.getInstance(android.security.keystore.KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        val builder = android.security.keystore.KeyGenParameterSpec.Builder(
            biometricAlias,
            android.security.keystore.KeyProperties.PURPOSE_ENCRYPT or android.security.keystore.KeyProperties.PURPOSE_DECRYPT
        ).setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true)
            .setUserAuthenticationRequired(true)
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            builder.setUserAuthenticationParameters(0, android.security.keystore.KeyProperties.AUTH_BIOMETRIC_STRONG)
        } else {
            @Suppress("DEPRECATION")
            builder.setUserAuthenticationValidityDurationSeconds(-1)
        }
        generator.init(builder.build())
        return generator.generateKey()
    }

    fun biometricEncryptCipher(): javax.crypto.Cipher {
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.ENCRYPT_MODE, biometricKey())
        return cipher
    }

    fun saveBiometricKey(cipher: javax.crypto.Cipher, key: SecretKey) {
        val wrapped = cipher.doFinal(key.encoded)
        check(preferences.edit().putString("bio_iv", VaultCrypto.encode(cipher.iv))
            .putString("bio_wrapped_key", VaultCrypto.encode(wrapped)).commit())
    }

    fun biometricDecryptCipher(): javax.crypto.Cipher {
        val iv = VaultCrypto.decode(preferences.getString("bio_iv", null) ?: error("Biometric setup missing"))
        val cipher = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(javax.crypto.Cipher.DECRYPT_MODE, biometricKey(), javax.crypto.spec.GCMParameterSpec(128, iv))
        return cipher
    }

    fun hasBiometric(): Boolean = preferences.contains("bio_wrapped_key")
    fun unlockWithBiometric(cipher: javax.crypto.Cipher): SecretKey {
        val wrapped = VaultCrypto.decode(preferences.getString("bio_wrapped_key", null) ?: error("Biometric key missing"))
        return javax.crypto.spec.SecretKeySpec(cipher.doFinal(wrapped), "AES")
    }
    fun clearBiometric() { preferences.edit().remove("bio_iv").remove("bio_wrapped_key").apply() }

    fun configure(password: String): SecretKey {
        check(!isConfigured()) { "Vault already configured" }
        val salt = VaultCrypto.newSalt()
        val key = VaultCrypto.deriveKey(password, salt)
        check(preferences.edit().putString("salt", VaultCrypto.encode(salt))
            .putString("verifier", VaultCrypto.encode(VaultCrypto.verifier(key))).commit()) {
            "Could not save vault configuration"
        }
        return key
    }

    fun unlock(password: String): SecretKey {
        val salt = preferences.getString("salt", null)?.let(VaultCrypto::decode)
            ?: throw IllegalStateException("Vault is not configured")
        val expected = preferences.getString("verifier", null)?.let(VaultCrypto::decode)
            ?: throw IllegalStateException("Vault verifier is missing")
        val key = VaultCrypto.deriveKey(password, salt)
        if (!VaultCrypto.verify(key, expected)) throw SecurityException("Incorrect password")
        return key
    }


    fun backup(output: OutputStream, key: SecretKey) {
        val salt = preferences.getString("salt", null)?.let(VaultCrypto::decode)
            ?: throw IllegalStateException("Vault salt missing")
        val verifier = preferences.getString("verifier", null)?.let(VaultCrypto::decode)
            ?: throw IllegalStateException("Vault verifier missing")
        VaultBackup.export(directory, salt, verifier, key, output)
    }

    fun restoreBackup(input: InputStream, password: String): SecretKey {
        var restoredKey: SecretKey? = null
        VaultBackup.restore(input, password, directory) { salt, verifier ->
            val candidate = VaultCrypto.deriveKey(password, salt)
            if (isConfigured()) {
                val currentSalt = preferences.getString("salt", null)?.let(VaultCrypto::decode)
                val currentVerifier = preferences.getString("verifier", null)?.let(VaultCrypto::decode)
                require(currentSalt?.contentEquals(salt) == true && currentVerifier?.contentEquals(verifier) == true) {
                    "هذه النسخة تخص خزنة أخرى. استعدها على تثبيت جديد أو خزنة فارغة."
                }
            } else {
                check(preferences.edit().putString("salt", VaultCrypto.encode(salt))
                    .putString("verifier", VaultCrypto.encode(verifier)).commit()) {
                    "تعذر حفظ إعدادات الخزنة المستعادة"
                }
            }
            restoredKey = candidate
        }
        return restoredKey ?: throw IllegalStateException("Restore did not complete")
    }

    fun displayName(uri: Uri): String {
        var name: String? = null
        app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) name = cursor.getString(0)
        }
        return name?.takeIf { it.isNotBlank() } ?: "imported_file"
    }

    fun importFile(input: InputStream, name: String, mime: String, key: SecretKey): VaultItem {
        val id = UUID.randomUUID().toString()
        val dataFile = File(directory, "$id.data")
        val metaFile = File(directory, "$id.meta")
        var size = 0L
        val countedInput = object : FilterInputStream(input) {
            override fun read(): Int {
                val value = super.read()
                if (value >= 0) size++
                return value
            }
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                val count = super.read(buffer, offset, length)
                if (count > 0) size += count
                return count
            }
        }
        try {
            VaultCrypto.encryptFile(countedInput, dataFile, key)
            val item = VaultItem(id, name, mime, size, System.currentTimeMillis(), categoryFor(mime))
            val json = JSONObject().put("id", item.id).put("name", item.name).put("mime", item.mime)
                .put("size", item.size).put("createdAt", item.createdAt).put("category", item.category).toString().toByteArray(Charsets.UTF_8)
            metaFile.writeBytes(VaultCrypto.encryptBytes(json, key))
            return item
        } catch (error: Exception) {
            dataFile.delete()
            metaFile.delete()
            throw error
        }
    }

    fun list(key: SecretKey): List<VaultItem> =
        directory.listFiles { file -> file.isFile && file.name.endsWith(".meta") }
            ?.map { file ->
                val json = JSONObject(String(VaultCrypto.decryptBytes(file.readBytes(), key), Charsets.UTF_8))
                VaultItem(json.getString("id"), json.getString("name"),
                    json.optString("mime", "application/octet-stream"), json.optLong("size", -1),
                    json.optLong("createdAt", 0), json.optString("category", categoryFor(json.optString("mime", ""))))
            }?.sortedByDescending { it.createdAt } ?: emptyList()

    fun decryptToFile(item: VaultItem, destination: File, key: SecretKey) {
        val encrypted = File(directory, "${item.id}.data")
        require(encrypted.isFile) { "Encrypted file is missing" }
        VaultCrypto.decryptVerified(encrypted, destination, key)
    }

    fun export(item: VaultItem, output: OutputStream, key: SecretKey) {
        val encrypted = File(directory, "${item.id}.data")
        require(encrypted.isFile) { "Encrypted file is missing" }
        val temporary = File(directory, "${item.id}.export.tmp")
        try {
            VaultCrypto.decryptVerified(encrypted, temporary, key)
            temporary.inputStream().buffered().use { it.copyTo(output) }
            output.flush()
        } finally {
            temporary.delete()
        }
    }

    private fun categoryFor(mime: String): String = when {
        mime.startsWith("image/") -> "صور"
        mime.startsWith("video/") -> "فيديو"
        mime.startsWith("audio/") -> "صوتيات"
        mime.contains("pdf") || mime.contains("document") || mime.contains("text") -> "مستندات"
        mime.contains("zip") || mime.contains("rar") || mime.contains("7z") || mime.contains("archive") -> "أرشيفات"
        else -> "أخرى"
    }

    fun authMethods(): Set<String> = preferences.getStringSet("auth_methods", setOf("password"))?.toSet() ?: setOf("password")
    fun setAuthMethods(methods: Set<String>) {
        require(methods.isNotEmpty())
        require(methods.all { it in setOf("password", "pin", "biometric") })
        require("pin" !in methods || hasPin())
        require("biometric" !in methods || hasBiometric())
        preferences.edit().putStringSet("auth_methods", methods).apply()
    }
    fun isDualProtection(): Boolean = preferences.getBoolean("dual_protection", false)
    fun setDualProtection(enabled: Boolean) {
        if (enabled) require(authMethods().size >= 2) { "Select at least two unlock methods first" }
        preferences.edit().putBoolean("dual_protection", enabled).apply()
    }

    fun delete(item: VaultItem) {
        File(directory, "${item.id}.data").delete()
        File(directory, "${item.id}.meta").delete()
    }
}
