package com.lockmyfile.app

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.SecretKey

/** Portable full-vault backup encrypted and authenticated with AES-GCM. */
object VaultBackup {
    private val magic = "LMFBAK01".toByteArray(Charsets.US_ASCII)
    private const val SALT_SIZE = 16
    private const val VERIFIER_SIZE = 32
    private val safeName = Regex("[0-9a-fA-F-]{36}[.](data|meta)")

    fun export(directory: File, salt: ByteArray, verifier: ByteArray, key: SecretKey, output: OutputStream) {
        require(salt.size == SALT_SIZE && verifier.size == VERIFIER_SIZE)
        val plainZip = File.createTempFile("lmf-backup-", ".zip", directory)
        val encryptedZip = File.createTempFile("lmf-backup-", ".enc", directory)
        try {
            ZipOutputStream(FileOutputStream(plainZip).buffered()).use { zip ->
                directory.listFiles()?.filter { it.isFile && safeName.matches(it.name) }?.sortedBy { it.name }?.forEach { file ->
                    zip.putNextEntry(ZipEntry(file.name))
                    FileInputStream(file).buffered().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
            FileInputStream(plainZip).use { VaultCrypto.encryptFile(it, encryptedZip, key) }
            output.write(magic); output.write(salt); output.write(verifier)
            FileInputStream(encryptedZip).buffered().use { it.copyTo(output) }
            output.flush()
        } finally { plainZip.delete(); encryptedZip.delete() }
    }

    fun restore(input: InputStream, password: String, directory: File, beforeInstall: (ByteArray, ByteArray) -> Unit) {
        val header = ByteArray(magic.size + SALT_SIZE + VERIFIER_SIZE)
        readFully(input, header)
        require(header.copyOfRange(0, magic.size).contentEquals(magic)) { "ملف النسخة الاحتياطية غير معروف" }
        val salt = header.copyOfRange(magic.size, magic.size + SALT_SIZE)
        val verifier = header.copyOfRange(magic.size + SALT_SIZE, header.size)
        val key = VaultCrypto.deriveKey(password, salt)
        require(VaultCrypto.verify(key, verifier)) { "كلمة مرور النسخة الاحتياطية غير صحيحة" }
        val encrypted = File.createTempFile("lmf-restore-", ".enc", directory)
        val plainZip = File.createTempFile("lmf-restore-", ".zip", directory)
        val stage = File.createTempFile("lmf-stage-", "", directory).apply { delete(); mkdirs() }
        try {
            FileOutputStream(encrypted).use { input.copyTo(it) }
            VaultCrypto.decryptVerified(encrypted, plainZip, key)
            var count = 0
            ZipInputStream(FileInputStream(plainZip).buffered()).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    require(!entry.isDirectory && safeName.matches(entry.name)) { "محتوى النسخة الاحتياطية غير صالح" }
                    require(++count <= 100000) { "عدد ملفات النسخة يتجاوز الحد المسموح" }
                    FileOutputStream(File(stage, entry.name)).use { zip.copyTo(it) }
                    zip.closeEntry()
                }
            }
            require(count % 2 == 0) { "النسخة الاحتياطية ناقصة" }
            val metadataIds = stage.listFiles()?.filter { it.name.endsWith(".meta") }?.map { it.name.removeSuffix(".meta") }?.toSet() ?: emptySet()
            val dataIds = stage.listFiles()?.filter { it.name.endsWith(".data") }?.map { it.name.removeSuffix(".data") }?.toSet() ?: emptySet()
            require(metadataIds == dataIds) { "بعض ملفات النسخة الاحتياطية مفقودة" }
            metadataIds.forEach { id ->
                val json = org.json.JSONObject(String(VaultCrypto.decryptBytes(File(stage, "$id.meta").readBytes(), key), Charsets.UTF_8))
                require(json.optString("id") == id && File(stage, "$id.data").length() >= 28) { "ملف خزنة غير صالح" }
            }
            beforeInstall(salt, verifier)
            stage.listFiles()?.forEach { file ->
                val target = File(directory, file.name)
                if (target.exists()) target.delete()
                require(file.renameTo(target)) { "تعذر حفظ ملفات الاستعادة" }
            }
        } finally { encrypted.delete(); plainZip.delete(); stage.deleteRecursively() }
    }

    private fun readFully(input: InputStream, target: ByteArray) {
        var offset = 0
        while (offset < target.size) {
            val count = input.read(target, offset, target.size - offset)
            require(count >= 0) { "نسخة احتياطية مبتورة" }
            offset += count
        }
    }
}