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
import android.widget.ImageView
import android.widget.VideoView
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import java.io.OutputStream
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var status: TextView
    private lateinit var vaultTitle: TextView
    private lateinit var listContainer: LinearLayout
    private var activeVaultId: String = "default"
    private val repository: VaultRepository get() = VaultRepository(this, activeVaultId)
    private var vaultKey: javax.crypto.SecretKey? = null
    private var pendingExport: VaultItem? = null

    private var selectedCategory = "الكل"
    private val selectedItemIds = linkedSetOf<String>()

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
        VaultRegistry.ensureDefault(this)
        activeVaultId = VaultRegistry.activeId(this)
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
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(20), dp(24), dp(20), dp(20)); setBackgroundColor(0xFF0F172A.toInt()) }
        root.addView(TextView(this).apply { text = "lockmyfiles"; textSize = 30f; gravity = Gravity.CENTER; setTextColor(-1) }, matchWrap())
        status = TextView(this).apply { text = "الخزنة مقفلة"; gravity = Gravity.CENTER; setTextColor(0xFFFBBF24.toInt()) }
        root.addView(status, matchWrap())
        root.addView(actionButton("فتح الخزنة") { if (vaultKey == null) showUnlockDialog() else showVaultScreen() })
        root.addView(actionButton("إدارة الخزنات") { manageVaults() })
        root.addView(actionButton("الإعدادات") { showSettingsDialog() })
        setContentView(root)
    }

    private fun showVaultScreen() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(20), dp(18), dp(16)); setBackgroundColor(0xFF0F172A.toInt()) }
        vaultTitle = TextView(this).apply { text = repository.vaultName(); textSize = 23f; gravity = Gravity.CENTER; setTextColor(-1) }
        root.addView(vaultTitle, matchWrap())
        root.addView(actionButton("قفل الخزنة") { lockVault() })
        root.addView(actionButton("استيراد ملفات") { if (requireUnlocked()) importPicker.launch(arrayOf("*/*")) })
        root.addView(actionButton("نسخ احتياطي مشفر") { if (requireUnlocked()) backupExportPicker.launch("lockmyfiles-Backup.lmfbackup") })
        root.addView(actionButton("فرز وتصنيف الملفات") { showCategoryPicker() })
        root.addView(actionButton("تحديد الكل / إلغاء التحديد") {
            val all = repository.list(vaultKey ?: return@actionButton)
            if (all.isNotEmpty() && all.all { it.id in selectedItemIds }) selectedItemIds.clear() else selectedItemIds.addAll(all.map { it.id })
            refreshItems()
        })
        root.addView(actionButton("حذف المحدد") {
            val chosen = repository.list(vaultKey ?: return@actionButton).filter { it.id in selectedItemIds }
            if (chosen.isNotEmpty()) AlertDialog.Builder(this).setTitle("حذف المحدد").setMessage("حذف الملفات المحددة نهائياً؟").setNegativeButton("إلغاء", null).setPositiveButton("حذف") { _, _ -> chosen.forEach { repository.delete(it) }; selectedItemIds.clear(); refreshItems() }.show()
        })
        listContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply { addView(listContainer) }, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        refreshItems()
    }
    private fun actionButton(label: String, action: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false
        minHeight = dp(50)
        setTextColor(0xFFF8FAFC.toInt())
        backgroundTintList = android.content.res.ColorStateList.valueOf(0xFF155E75.toInt())
        setOnClickListener { action() }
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
                    showVaultScreen()
                } catch (e: Exception) { toast("تعذر إنشاء الخزنة: ${e.localizedMessage}") }
            }.setNegativeButton("استعادة نسخة احتياطية") { _, _ ->
                backupImportPicker.launch(arrayOf("*/*"))
            }.show()
    }

    private fun showUnlockDialog() {
        AlertDialog.Builder(this).setTitle("فتح الخزنة")
            .setMessage("اختر طريقة المصادقة المحددة في إعدادات قفل الحماية.")
            .setCancelable(false)
            .setPositiveButton("متابعة") { _, _ -> beginAuthentication() }
            .setNegativeButton("إغلاق التطبيق") { _, _ -> finish() }.show()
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
            items.filter { selectedCategory == "الكل" || it.category == selectedCategory }.forEach { item ->
                val card = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(10), dp(12), dp(10))
                    setBackgroundColor(0xFF1E293B.toInt())
                }
                card.addView(android.widget.CheckBox(this).apply {
                    text = item.name; textSize = 16f; setTextColor(0xFFFFFFFF.toInt())
                    isChecked = item.id in selectedItemIds
                    setOnCheckedChangeListener { _, checked -> if (checked) selectedItemIds.add(item.id) else selectedItemIds.remove(item.id) }
                }, matchWrap())
                card.addView(TextView(this).apply {
                    val sizeText = if (item.size >= 0) String.format(Locale.getDefault(), "%,d بايت", item.size) else "حجم غير معروف"
                    text = "${item.category} • $sizeText • ${item.mime}"; textSize = 12f; setTextColor(0xFF94A3B8.toInt())
                    setPadding(0, dp(4), 0, dp(4))
                }, matchWrap())
                val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                actions.addView(Button(this).apply {
                    text = "معاينة"; isAllCaps = false
                    setOnClickListener { previewItem(item) }
                }, LinearLayout.LayoutParams(0, dp(48), 1f))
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



    private fun beginAuthentication() {
        val methods = repository.authMethods().filter { it == "password" || (it == "pin" && repository.hasPin()) || (it == "biometric" && repository.hasBiometric()) }
        if (methods.isEmpty()) { toast("لا توجد وسيلة فتح مفعّلة."); return }
        if (repository.isDualProtection()) {
            if (methods.size < 2) { toast("الحماية المزدوجة تتطلب وسيلتين مفعّلتين."); return }
            authenticateSequence(methods.take(2), 0, null)
        } else {
            showAlternativeUnlock(methods)
        }
    }

    private fun showAlternativeUnlock(methods: List<String>) {
        val labels = methods.map { when (it) { "password" -> "كلمة المرور"; "pin" -> "رقم PIN"; else -> "بصمة الأصابع" } }.toTypedArray()
        AlertDialog.Builder(this).setTitle("اختر طريقة فتح الخزنة")
            .setItems(labels) { _, index -> authenticateSequence(listOf(methods[index]), 0, null) }
            .setNegativeButton("إغلاق التطبيق") { _, _ -> finish() }.show()
    }

    private fun authenticateSequence(methods: List<String>, index: Int, firstKey: javax.crypto.SecretKey?) {
        if (index >= methods.size) {
            vaultKey = firstKey
            showVaultScreen()
            return
        }
        val method = methods[index]
        when (method) {
            "password" -> {
                val field = android.widget.EditText(this).apply { hint = "كلمة المرور"; inputType = 129 }
                AlertDialog.Builder(this).setTitle(if (index == 0) "أدخل كلمة المرور" else "التحقق الثاني: كلمة المرور")
                    .setView(field).setCancelable(false).setNegativeButton("إلغاء", null)
                    .setPositiveButton("متابعة") { _, _ ->
                        try {
                            val key = repository.unlock(field.text.toString())
                            if (firstKey != null && !firstKey.encoded.contentEquals(key.encoded)) throw SecurityException("Factor mismatch")
                            authenticateSequence(methods, index + 1, key)
                        } catch (_: Exception) { toast("كلمة المرور غير صحيحة."); showUnlockDialog() }
                    }.show()
            }
            "pin" -> {
                val field = android.widget.EditText(this).apply { hint = "رقم PIN"; inputType = 2 }
                AlertDialog.Builder(this).setTitle(if (index == 0) "أدخل رقم PIN" else "التحقق الثاني: PIN")
                    .setView(field).setCancelable(false).setNegativeButton("إلغاء", null)
                    .setPositiveButton("متابعة") { _, _ ->
                        try {
                            val key = repository.unlockWithPin(field.text.toString())
                            if (firstKey != null && !firstKey.encoded.contentEquals(key.encoded)) throw SecurityException("Factor mismatch")
                            authenticateSequence(methods, index + 1, key)
                        } catch (_: Exception) { toast("رقم PIN غير صحيح."); showUnlockDialog() }
                    }.show()
            }
            "biometric" -> authenticateBiometricForUnlock { key ->
                if (firstKey != null && !firstKey.encoded.contentEquals(key.encoded)) {
                    toast("فشل التحقق المزدوج: بيانات الاعتماد لا تطابق الخزنة.")
                    showUnlockDialog()
                } else authenticateSequence(methods, index + 1, key)
            }
        }
    }

    private fun securitySettings() {
        val labels = arrayOf("كلمة المرور", "رقم PIN", "بصمة الأصابع")
        val keys = arrayOf("password", "pin", "biometric")
        val selected = repository.authMethods().toMutableSet()
        val checked = BooleanArray(3) { keys[it] in selected }
        AlertDialog.Builder(this).setTitle("طرق فتح القفل — يكفي أي خيار")
            .setMultiChoiceItems(labels, checked) { _, which, isChecked ->
                if (isChecked) selected.add(keys[which]) else selected.remove(keys[which])
            }.setPositiveButton("حفظ") { _, _ ->
                try {
                    require(selected.isNotEmpty()) { "يجب تفعيل طريقة واحدة على الأقل." }
                    repository.setAuthMethods(selected)
                    toast("تم حفظ طرق فتح القفل.")
                    showDualProtectionSetting()
                } catch (e: Exception) { toast(e.message ?: "تعذر حفظ الإعدادات.") }
            }.setNegativeButton("إلغاء", null).show()
    }

    private fun showDualProtectionSetting() {
        val enabled = android.widget.CheckBox(this).apply {
            text = "تفعيل الحماية المزدوجة (يتطلب عاملين متتاليين)"
            isChecked = repository.isDualProtection()
        }
        AlertDialog.Builder(this).setTitle("الحماية المزدوجة")
            .setMessage("عند التفعيل يجب اجتياز وسيلتين مختلفتين في كل مرة. عند الإيقاف تكفي أي وسيلة من الطرق المحددة.")
            .setView(enabled).setPositiveButton("حفظ") { _, _ ->
                try { repository.setDualProtection(enabled.isChecked); toast("تم تحديث سياسة الحماية.") }
                catch (e: Exception) { toast(e.message ?: "فعّل وسيلتين على الأقل أولاً.") }
            }.setNegativeButton("إلغاء", null).show()
    }

    private fun authenticateBiometricForUnlock(onSuccess: (javax.crypto.SecretKey) -> Unit) {
        try {
            val cipher = repository.biometricDecryptCipher()
            val prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    try {
                        val key = repository.unlockWithBiometric(result.cryptoObject?.cipher ?: return)
                        onSuccess(key)
                    } catch (_: Exception) { toast("تعذرت مصادقة البصمة."); showUnlockDialog() }
                }
                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    toast("فشلت المصادقة الحيوية: $errString")
                    showUnlockDialog()
                }
            })
            prompt.authenticate(BiometricPrompt.PromptInfo.Builder().setTitle("فتح lockmyfiles")
                .setSubtitle("استخدم بصمة الأصابع").setNegativeButtonText("إلغاء").build(),
                BiometricPrompt.CryptoObject(cipher))
        } catch (e: Exception) { toast("البصمة غير متاحة: " + e.localizedMessage); showUnlockDialog() }
    }

    private fun showPinUnlockDialog() {
        val pin = android.widget.EditText(this).apply { hint = "PIN"; inputType = 2 }
        AlertDialog.Builder(this).setTitle("فتح باستخدام PIN").setView(pin)
            .setNegativeButton("إلغاء", null).setPositiveButton("فتح") { _, _ ->
                try { vaultKey = repository.unlockWithPin(pin.text.toString()); status.text = "الخزنة مفتوحة"; refreshItems() }
                catch (_: Exception) { toast("رقم PIN غير صحيح.") }
            }.show()
    }


    private fun previewItem(item: VaultItem) {
        val key = vaultKey ?: return toast("افتح الخزنة أولاً.")
        val mime = item.mime.lowercase(Locale.ROOT)
        if (!mime.startsWith("image/") && !mime.startsWith("video/")) {
            toast("المعاينة داخل التطبيق متاحة حالياً للصور والفيديوهات.")
            return
        }
        try {
            val previewFile = java.io.File(cacheDir, "preview_\${item.id}")
            repository.decryptToFile(item, previewFile, key)
            val content = if (mime.startsWith("image/")) {
                ImageView(this).apply {
                    setImageURI(Uri.fromFile(previewFile))
                    adjustViewBounds = true
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setBackgroundColor(0xFF0B1220.toInt())
                }
            } else {
                VideoView(this).apply {
                    setVideoPath(previewFile.absolutePath)
                    setOnPreparedListener { player -> player.isLooping = false; start() }
                }
            }
            val dialog = AlertDialog.Builder(this).setTitle(item.name).setView(content)
                .setPositiveButton("إغلاق") { _, _ ->
                    if (content is VideoView) content.stopPlayback()
                    previewFile.delete()
                }.create()
            dialog.setOnDismissListener {
                if (content is VideoView) content.stopPlayback()
                previewFile.delete()
            }
            dialog.show()
            dialog.window?.setLayout(
                (resources.displayMetrics.widthPixels * 0.94).toInt(),
                (resources.displayMetrics.heightPixels * 0.78).toInt()
            )
        } catch (e: Exception) {
            toast("تعذرت معاينة الملف: \${e.localizedMessage}")
        }
    }

    private fun showCategoryPicker() {
        val categories = arrayOf("الكل", "صور", "فيديو", "صوتيات", "مستندات", "أرشيفات", "أخرى")
        AlertDialog.Builder(this).setTitle("تصنيف الملفات")
            .setSingleChoiceItems(categories, categories.indexOf(selectedCategory)) { dialog, which ->
                selectedCategory = categories[which]; dialog.dismiss(); refreshItems()
            }.setNegativeButton("إلغاء", null).show()
    }

    private fun showSettingsDialog() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(20), dp(18), dp(16)); setBackgroundColor(0xFF0F172A.toInt()) }
        root.addView(actionButton("رجوع") { if (vaultKey == null) buildUi() else showVaultScreen() })
        root.addView(TextView(this).apply { text = "إعدادات lockmyfiles"; textSize = 24f; gravity = Gravity.CENTER; setTextColor(-1) }, matchWrap())
        val options = arrayOf("طرق فتح القفل والحماية المزدوجة", "تسمية الخزنة", "إعداد PIN", "تفعيل البصمة", "تصدير نسخة مشفرة", "استعادة نسخة مشفرة", "اللغة", "الثيم", "مشاركة التطبيق", "تقييم التطبيق", "تبرع لنا", "حول التطبيق", "اتصل بنا")
        val actions: List<() -> Unit> = listOf(
            { securitySettings() }, { renameVault() }, { configurePin() },
            { if (vaultKey != null) authenticateBiometric(true) else toast("افتح الخزنة أولاً") },
            { if (requireUnlocked()) backupExportPicker.launch("lockmyfiles-backup.lmfbackup") },
            { backupImportPicker.launch(arrayOf("*/*")) }, { chooseLanguage() }, { chooseTheme() },
            { shareApp() }, { rateApp() },
            { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse("https://www.buymeacoffee.com/"))) },
            { AlertDialog.Builder(this).setTitle("حول lockmyfiles").setMessage("خزنة ملفات محلية بتشفير AES-256-GCM.").setPositiveButton("حسناً", null).show() },
            { startActivity(android.content.Intent(android.content.Intent.ACTION_SENDTO, Uri.parse("mailto:")).putExtra(android.content.Intent.EXTRA_SUBJECT, "lockmyfiles support")) }
        )
        options.forEachIndexed { index, label -> root.addView(actionButton(label) { actions[index]() }, matchWrap()) }
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun manageVaults() {
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(18), dp(20), dp(18), dp(16)); setBackgroundColor(0xFF0F172A.toInt()) }
        root.addView(actionButton("رجوع") { if (vaultKey == null) buildUi() else showVaultScreen() })
        root.addView(TextView(this).apply { text = "إدارة الخزنات"; textSize = 24f; gravity = Gravity.CENTER; setTextColor(-1) }, matchWrap())
        VaultRegistry.all(this).forEach { profile ->
            root.addView(actionButton((if (profile.id == activeVaultId) "✓ " else "") + profile.name) {
                if (profile.id != activeVaultId) {
                    lockVault(); activeVaultId = profile.id; VaultRegistry.setActive(this, profile.id)
                    selectedItemIds.clear(); selectedCategory = "الكل"; buildUi()
                    if (repository.isConfigured()) showUnlockDialog() else showSetupDialog()
                }
            }, matchWrap())
        }
        root.addView(actionButton("إنشاء خزنة جديدة") { createVaultDialog() })
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun createVaultDialog() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
        }
        val name = android.widget.EditText(this).apply { hint = "اسم الخزنة" }
        val password = android.widget.EditText(this).apply { hint = "كلمة مرور مستقلة لهذه الخزنة"; inputType = 129 }
        val confirm = android.widget.EditText(this).apply { hint = "تأكيد كلمة المرور"; inputType = 129 }
        box.addView(name, matchWrap())
        box.addView(password, matchWrap())
        box.addView(confirm, matchWrap())
        AlertDialog.Builder(this).setTitle("إنشاء خزنة مستقلة")
            .setMessage("ستحصل هذه الخزنة على مفتاح تشفير وكلمة مرور مستقلين عن بقية الخزنات.")
            .setView(box).setNegativeButton("إلغاء", null)
            .setPositiveButton("إنشاء") { _, _ ->
                val vaultName = name.text.toString().trim()
                val secret = password.text.toString()
                try {
                    require(vaultName.isNotBlank() && vaultName.length <= 40) { "أدخل اسماً من 1 إلى 40 حرفاً." }
                    require(secret.length >= 10 && secret == confirm.text.toString()) { "كلمة المرور يجب ألا تقل عن 10 أحرف ويجب أن تتطابق." }
                    val id = VaultRegistry.create(this, vaultName)
                    try {
                        val newRepository = VaultRepository(this, id)
                        val key = newRepository.configure(secret)
                        newRepository.setVaultName(vaultName)
                        activeVaultId = id
                        VaultRegistry.setActive(this, id)
                        vaultKey = key
                        selectedCategory = "الكل"
                        selectedItemIds.clear()
                        showVaultScreen()
                        toast("تم إنشاء خزنة مستقلة بكلمة مرور ومفتاح تشفير خاصين بها.")
                    } catch (error: Exception) {
                        VaultRegistry.delete(this, id)
                        throw error
                    }
                } catch (error: Exception) {
                    toast("تعذر إنشاء الخزنة: \${error.localizedMessage}")
                    createVaultDialog()
                }
            }.show()
    }

    private fun renameVault() {
        val field = android.widget.EditText(this).apply { setText(repository.vaultName()); hint = "اسم الخزنة" }
        AlertDialog.Builder(this).setTitle("تسمية الخزنة").setView(field).setNegativeButton("إلغاء", null)
            .setPositiveButton("حفظ") { _, _ ->
                try {
                    repository.setVaultName(field.text.toString())
                    VaultRegistry.rename(this, activeVaultId, field.text.toString())
                    vaultTitle.text = repository.vaultName()
                    toast("تم تحديث اسم الخزنة.")
                }
                catch (_: Exception) { toast("الاسم مطلوب، والحد الأقصى 40 حرفاً.") }
            }.show()
    }

    private fun configurePin() {
        val field = android.widget.EditText(this).apply { hint = "PIN من 6 أرقام على الأقل"; inputType = 2 }
        AlertDialog.Builder(this).setTitle("إعداد PIN").setView(field).setNegativeButton("إلغاء", null)
            .setPositiveButton("حفظ") { _, _ ->
                try { repository.setPin(field.text.toString(), vaultKey ?: error("locked")); toast("تم إعداد PIN.") }
                catch (e: Exception) { toast("تعذر إعداد PIN: " + e.localizedMessage) }
            }.show()
    }

    private fun authenticateBiometric(enrol: Boolean) {
        try {
            val cipher = if (enrol) repository.biometricEncryptCipher() else repository.biometricDecryptCipher()
            val prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val authenticated = result.cryptoObject?.cipher ?: return
                    try {
                        if (enrol) { repository.saveBiometricKey(authenticated, vaultKey ?: return); toast("تم تفعيل البصمة.") }
                        else { vaultKey = repository.unlockWithBiometric(authenticated); status.text = "الخزنة مفتوحة بالبصمة"; refreshItems() }
                    } catch (e: Exception) { toast("فشلت المصادقة: " + e.localizedMessage) }
                }
            })
            val info = BiometricPrompt.PromptInfo.Builder().setTitle("مصادقة lockmyfiles")
                .setSubtitle(if (enrol) "تفعيل فتح الخزنة بالبصمة" else "فتح الخزنة بالبصمة")
                .setNegativeButtonText("إلغاء").build()
            prompt.authenticate(info, BiometricPrompt.CryptoObject(cipher))
        } catch (e: Exception) { toast("البصمة غير متاحة: " + e.localizedMessage) }
    }

    private fun chooseLanguage() {
        AlertDialog.Builder(this).setTitle("لغة التطبيق").setItems(arrayOf("العربية", "English")) { _, i ->
            getSharedPreferences("ui_settings", MODE_PRIVATE).edit().putString("language", if (i == 0) "ar" else "en").apply()
            toast("حُفظ اختيار اللغة. استكمال الترجمة الكاملة ضمن تحديث الواجهة.")
        }.setNegativeButton("إغلاق", null).show()
    }

    private fun chooseTheme() {
        AlertDialog.Builder(this).setTitle("ثيم التطبيق").setItems(arrayOf("أزرق ليلي", "أسود فاخر", "فاتح")) { _, i ->
            getSharedPreferences("ui_settings", MODE_PRIVATE).edit().putInt("theme_choice", i).apply()
            toast("حُفظ الثيم؛ سيُطبّق عند إعادة التشغيل.")
        }.setNegativeButton("إغلاق", null).show()
    }

    private fun shareApp() {
        val intent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
            type = "text/plain"; putExtra(android.content.Intent.EXTRA_TEXT, "جرّب lockmyfiles لحماية ملفاتك وتشفيرها.")
        }
        startActivity(android.content.Intent.createChooser(intent, "مشاركة lockmyfiles"))
    }

    private fun rateApp() {
        try { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse("market://details?id=" + packageName))) }
        catch (_: Exception) { toast("التطبيق غير منشور على Google Play حالياً.") }
    }

    private fun renderLocked() = buildUi()

    private fun requireUnlocked(): Boolean {
        if (vaultKey != null) return true
        showUnlockDialog(); return false
    }

    private fun lockVault() {
        vaultKey = null
        selectedItemIds.clear()
        buildUi()
    }

    private fun matchWrap() = LinearLayout.LayoutParams(-1, -2)
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()
}
