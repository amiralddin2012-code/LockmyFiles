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

data class VaultItem(val id: String, val name: String, val mime: String, val size: Long, val createdAt: Long)

class VaultRepository(context: Context) {
    private val app = context.applicationContext
    private val preferences = app.getSharedPreferences("vault_config", Context.MODE_PRIVATE)
    private val directory = File(app.filesDir, "encrypted_vault").apply { mkdirs() }

    fun isConfigured(): Boolean = preferences.contains("salt") && preferences.contains("verifier")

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
            val item = VaultItem(id, name, mime, size, System.currentTimeMillis())
            val json = JSONObject().put("id", item.id).put("name", item.name).put("mime", item.mime)
                .put("size", item.size).put("createdAt", item.createdAt).toString().toByteArray(Charsets.UTF_8)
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
                    json.optLong("createdAt", 0))
            }?.sortedByDescending { it.createdAt } ?: emptyList()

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

    fun delete(item: VaultItem) {
        File(directory, "${item.id}.data").delete()
        File(directory, "${item.id}.meta").delete()
    }
}
