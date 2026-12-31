package com.lockmyfile.app

import android.app.AlertDialog
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import java.io.OutputStream
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var listContainer: LinearLayout
    private val repository by lazy { VaultRepository(this) }
    private var vaultKey: javax.crypto.SecretKey? = null
    private var pendingExport: VaultItem? = null

    private val importPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importFile(uri)
    }
    private val exportPicker = registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val item = pendingExport
        pendingExport = null
        if (uri != null && item != null) exportFile(item, uri)
    }

    private val backupExportPicker = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) exportFullBackup(uri)
    }
    private val backupImportPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) promptBackupPassword(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Blocks screenshots, screen recording and task-switcher previews for this window.
        window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        applyManagedUninstallProtection()
        buildUi()
        if (repository.isConfigured()) showUnlockDialog() else showSetupDialog()
    }

    private fun applyManagedUninstallProtection() {
        val dpm = getSystemService(DevicePolicyManager::class.java)
        if (dpm.isDeviceOwnerApp(packageName)) {
            try {
                dpm.setUninstallBlocked(ComponentName(this, VaultAdminReceiver::class.java), packageName, true)
            } catch (_: SecurityException) {
                // The platform/management policy may reject a policy update; never crash the vault.
            }
        }
    }

    override fun onDestroy() {
        vaultKey = null
        super.onDestroy()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(20))
            setBackgroundColor(0xFF0F172A.toInt())
        }
        root.addView(TextView(this).apply {
            text = "LockMyFile"; textSize = 28f; setTextColor(0xFFFFFFFF.toInt()); gravity = Gravity.CENTER
        }, matchWrap())
        root.addView(TextView(this).apply {
            text = "خزنة ملفات خاصة ومشفّرة"; textSize = 15f; gravity = Gravity.CENTER
            setTextColor(0xFF94A3B8.toInt()); setPadding(0, dp(8), 0, dp(18))
        }, matchWrap())
        status = TextView(this).apply {
            text = "الخزنة مقفلة"; textSize = 14f; setTextColor(0xFFFBBF24.toInt())
            setPadding(0, dp(8), 0, dp(12))
        }
        root.addView(status, matchWrap())
        root.addView(actionButton("استيراد ملفات إلى الخزنة") {
            if (requireUnlocked()) importPicker.launch(arrayOf("*/*"))
        })
        root.addView(actionButton("تصدير نسخة احتياطية مشفّرة كاملة") {
            if (requireUnlocked()) backupExportPicker.launch("LockMyFile-Backup.lmfbackup")
        })
        root.addView(actionButton("استيراد / استعادة نسخة خزنة مشفّرة") {
            backupImportPicker.launch(arrayOf("*/*"))
        })
        root.addView(actionButton("قفل الخزنة") { lockVault() })
        root.addView(actionButton("فتح الخزنة") {
            if (vaultKey == null) showUnlockDialog() else refreshItems()
        })
        root.addView(TextView(this).apply {
            text = "الملفات المحفوظة"; textSize = 18f; setTextColor(0xFFFFFFFF.toInt())
            setPadding(0, dp(22), 0, dp(10))
        }, matchWrap())
        listContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(listContainer) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        renderLocked()
    }

    private fun actionButton(label: String, action: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; setOnClickListener { action() }
    }

    private fun showSetupDialog() {
        val fields = passwordFields()
        AlertDialog.Builder(this).setTitle("إنشاء خزنة مشفّرة")
            .setMessage("أنشئ كلمة مرور قوية. لا يمكن استعادة الملفات إذا فُقدت كلمة المرور.")
            .setView(fields.first).setCancelable(false)
            .setPositiveButton("إنشاء") { _, _ ->
                val password = fields.second()
                if (password.length < 10 || password != fields.third()) {
                    toast("استخدم كلمة مرور من 10 أحرف على الأقل وتأكد من تطابقها.")
                    showSetupDialog()
                } else try {
                    vaultKey = repository.configure(password)
                    status.text = "الخزنة مفتوحة ومشفّرة"
                    refreshItems()
                } catch (e: Exception) { toast("تعذر إنشاء الخزنة: ${e.localizedMessage}") }
            }.setNegativeButton("استعادة نسخة احتياطية") { _, _ ->
                backupImportPicker.launch(arrayOf("*/*"))
            }.show()
    }

    private fun showUnlockDialog() {
        val input = android.widget.EditText(this).apply { hint = "كلمة المرور"; inputType = 129 }
        AlertDialog.Builder(this).setTitle("فتح الخزنة").setView(input).setCancelable(false)
            .setPositiveButton("فتح") { _, _ ->
                try {
                    vaultKey = repository.unlock(input.text.toString())
                    status.text = "الخزنة مفتوحة ومشفّرة"
                    refreshItems()
                } catch (_: Exception) {
                    toast("كلمة المرور غير صحيحة أو تعذر فتح الخزنة.")
                    showUnlockDialog()
                }
            }.setNegativeButton("إغلاق التطبيق") { _, _ -> finish() }.show()
    }

    private fun passwordFields(): Triple<LinearLayout, () -> String, () -> String> {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val first = android.widget.EditText(this).apply { hint = "كلمة مرور قوية"; inputType = 129 }
        val second = android.widget.EditText(this).apply { hint = "تأكيد كلمة المرور"; inputType = 129 }
        box.addView(first, matchWrap()); box.addView(second, matchWrap())
        return Triple(box, { first.text.toString() }, { second.text.toString() })
    }


    private fun promptBackupPassword(uri: Uri) {
        val input = android.widget.EditText(this).apply { hint = "كلمة مرور الخزنة الأصلية"; inputType = 129 }
        AlertDialog.Builder(this).setTitle("استعادة النسخة المشفّرة")
            .setMessage("أدخل كلمة مرور الخزنة التي أُنشئت منها النسخة. ستُستعاد الملفات المشفّرة.")
            .setView(input).setNegativeButton("إلغاء", null)
            .setPositiveButton("استعادة") { _, _ ->
                try {
                    contentResolver.openInputStream(uri)?.use { stream ->
                        vaultKey = repository.restoreBackup(stream, input.text.toString())
                    } ?: throw IllegalStateException("تعذر قراءة النسخة الاحتياطية")
                    status.text = "تمت استعادة الخزنة وفتحها"
                    refreshItems()
                    toast("تم التحقق من النسخة المشفّرة واستعادة ملفات الخزنة.")
                } catch (e: Exception) {
                    toast("فشلت الاستعادة: ${e.localizedMessage}")
                }
            }.show()
    }

    private fun exportFullBackup(uri: Uri) {
        val key = vaultKey ?: return
        try {
            contentResolver.openOutputStream(uri)?.use { output -> repository.backup(output, key) }
                ?: throw IllegalStateException("تعذر إنشاء ملف النسخة الاحتياطية")
            toast("تم تصدير نسخة خزنة كاملة ومشفّرة.")
        } catch (e: Exception) { toast("فشل تصدير النسخة: ${e.localizedMessage}") }
    }

    private fun importFile(uri: Uri) {
        val key = vaultKey ?: return
        try {
            val name = repository.displayName(uri)
            val mime = contentResolver.getType(uri) ?: "application/octet-stream"
            contentResolver.openInputStream(uri)?.use { repository.importFile(it, name, mime, key) }
                ?: throw IllegalStateException("تعذر قراءة الملف المحدد")
            toast("تم استيراد الملف وتشفيره داخل الخزنة.")
            refreshItems()
        } catch (e: Exception) { toast("فشل الاستيراد: ${e.localizedMessage}") }
    }

    private fun exportFile(item: VaultItem, uri: Uri) {
        val key = vaultKey ?: return
        try {
            contentResolver.openOutputStream(uri)?.use { output: OutputStream ->
                repository.export(item, output, key)
            } ?: throw IllegalStateException("تعذر إنشاء ملف التصدير")
            toast("تم فك تشفير الملف وتصديره إلى الموقع المحدد.")
        } catch (e: Exception) { toast("فشل التصدير: ${e.localizedMessage}") }
    }

    private fun refreshItems() {
        val key = vaultKey ?: return renderLocked()
        listContainer.removeAllViews()
        try {
            val items = repository.list(key)
            if (items.isEmpty()) listContainer.addView(TextView(this).apply {
                text = "الخزنة فارغة. استورد ملفاً للبدء."; setTextColor(0xFFCBD5E1.toInt())
                setPadding(0, dp(12), 0, dp(12))
            })
            items.forEach { item ->
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(10), dp(12), dp(10))
                    setBackgroundColor(0xFF1E293B.toInt())
                }
                card.addView(TextView(this).apply {
                    text = item.name; textSize = 16f; setTextColor(0xFFFFFFFF.toInt())
                }, matchWrap())
                card.addView(TextView(this).apply {
                    val sizeText = if (item.size >= 0) String.format(Locale.getDefault(), "%,d بايت", item.size) else "حجم غير معروف"
                    text = "$sizeText • ${item.mime}"; textSize = 12f; setTextColor(0xFF94A3B8.toInt())
                    setPadding(0, dp(4), 0, dp(4))
                }, matchWrap())
                val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                actions.addView(Button(this).apply {
                    text = "تصدير"; isAllCaps = false
                    setOnClickListener { pendingExport = item; exportPicker.launch(item.name) }
                }, LinearLayout.LayoutParams(0, dp(48), 1f))
                actions.addView(Button(this).apply {
                    text = "حذف"; isAllCaps = false
                    setOnClickListener {
                        AlertDialog.Builder(this@MainActivity).setTitle("حذف الملف")
                            .setMessage("سيتم حذف النسخة المشفّرة من الخزنة نهائياً.")
                            .setNegativeButton("إلغاء", null)
                            .setPositiveButton("حذف") { _, _ -> repository.delete(item); refreshItems() }.show()
                    }
                }, LinearLayout.LayoutParams(0, dp(48), 1f))
                card.addView(actions, matchWrap())
                listContainer.addView(card, matchWrap().apply { topMargin = dp(8) })
            }
        } catch (e: Exception) {
            toast("تعذر قراءة محتويات الخزنة: ${e.localizedMessage}")
            lockVault()
        }
    }

    private fun renderLocked() {
        listContainer.removeAllViews()
        listContainer.addView(TextView(this).apply {
            text = "افتح الخزنة لعرض الملفات. تبقى الملفات مشفّرة في مساحة التطبيق الخاصة."
            setTextColor(0xFFCBD5E1.toInt()); setPadding(0, dp(12), 0, dp(12))
        })
    }

    private fun requireUnlocked(): Boolean {
        if (vaultKey != null) return true
        showUnlockDialog(); return false
    }

    private fun lockVault() {
        vaultKey = null
        status.text = "الخزنة مقفلة"
        renderLocked()
    }

    private fun matchWrap() = LinearLayout.LayoutParams(-1, -2)
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()
}
