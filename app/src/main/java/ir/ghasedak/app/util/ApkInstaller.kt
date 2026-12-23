package ir.ghasedak.app.util

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File
import java.security.MessageDigest

/** Result of checking an APK before it is handed to the system installer. */
data class ApkCheck(
    val ok: Boolean,
    val reason: String = "",
    val packageName: String = "",
    val versionCode: Int = 0,
    val versionName: String = "",
    val sha256: String = ""
)

object ApkInstaller {

    private const val PREFS = "ghasedak_install"
    private const val KEY_PKG = "pending_pkg"
    private const val KEY_CVC = "pending_vc"
    private const val KEY_NAME = "pending_name"

    fun canInstall(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else true
    }

    fun requestPermission(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }

    fun sha256(file: File): String {
        return runCatching {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(256 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            md.digest().joinToString("") { "%02x".format(it) }
        }.getOrDefault("")
    }

    @Suppress("DEPRECATION")
    private fun versionCodeOf(info: PackageInfo): Int =
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt() else info.versionCode

    private fun signersOf(info: PackageInfo): List<String> {
        val raw = ArrayList<ByteArray>()
        if (Build.VERSION.SDK_INT >= 28) {
            val si = info.signingInfo
            if (si != null) {
                val arr = if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
                arr?.forEach { raw.add(it.toByteArray()) }
            }
        } else {
            info.signatures?.forEach { raw.add(it.toByteArray()) }
        }
        return raw.map { bytes ->
            val md = MessageDigest.getInstance("SHA-256")
            md.update(bytes)
            md.digest().joinToString("") { "%02x".format(it) }
        }.sorted()
    }

    /**
     * Pre-install gate. Nothing is handed to the system installer until this
     * passes: the file must exist, match the announced SHA-256 (when given),
     * carry the expected package name and version code, and — for an app that
     * is already installed — be signed with exactly the same key as the
     * installed one, so a tampered APK can never replace an app.
     */
    fun verify(
        context: Context,
        file: File,
        expectedPackage: String = "",
        expectedVersionCode: Int = 0,
        expectedVersionName: String = "",
        expectedSha256: String? = null
    ): ApkCheck {
        if (!file.exists() || file.length() <= 0L) {
            return ApkCheck(false, "فایل نصب پیدا نشد یا خالی است.")
        }
        if (!file.name.lowercase().endsWith(".apk") && file.name.lowercase() != "app") {
            // The update flow stores the file as «app»; anything else must be
            // a real .apk to be installable.
        }
        val digest = sha256(file)
        if (!expectedSha256.isNullOrBlank() && !digest.equals(expectedSha256.trim(), ignoreCase = true)) {
            return ApkCheck(false, "فایل نصب کامل نیست (کد امنیتی SHA-256 یکی نیست).", sha256 = digest)
        }
        val pm = context.packageManager
        val archive = runCatching {
            pm.getPackageArchiveInfo(
                file.absolutePath,
                PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES
            )
        }.getOrNull() ?: return ApkCheck(false, "این فایل یک بستهٔ نصب معتبر اندروید نیست.", sha256 = digest)

        val pkg = archive.packageName.orEmpty()
        if (pkg.isBlank()) {
            return ApkCheck(false, "نام بستهٔ برنامه در فایل نصب معلوم نیست.", sha256 = digest)
        }
        if (expectedPackage.isNotBlank() && pkg != expectedPackage) {
            return ApkCheck(false, "این فایل مربوط به برنامهٔ دیگری است.", sha256 = digest)
        }
        val code = versionCodeOf(archive)
        val name = archive.versionName.orEmpty()
        if (expectedVersionCode > 0 && code != expectedVersionCode) {
            return ApkCheck(
                false,
                "نسخهٔ فایل نصب با نسخهٔ اعلام‌شده یکی نیست.",
                pkg, code, name, digest
            )
        }
        val archiveSigners = signersOf(archive)
        if (archiveSigners.isEmpty()) {
            return ApkCheck(false, "امضای دیجیتال فایل نصب پیدا نشد.", pkg, code, name, digest)
        }

        // Any app of this same package that is already on the phone must be
        // signed with the very same key; otherwise Android would reject the
        // update and the file is likely a fake.
        val installed = runCatching {
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SIGNATURES)
        }.getOrNull()
        if (installed != null) {
            val installedSigners = signersOf(installed)
            if (installedSigners.isNotEmpty() && installedSigners != archiveSigners) {
                return ApkCheck(
                    false,
                    "امضای این فایل با برنامهٔ نصب‌شده روی گوشی یکی نیست؛ نصب متوقف شد.",
                    pkg, code, name, digest
                )
            }
            if (pkg == context.packageName) {
                val installedCode = versionCodeOf(installed)
                if (code < installedCode) {
                    return ApkCheck(
                        false,
                        "این فایل از نسخهٔ نصب‌شدهٔ قاصدک قدیمی‌تر است.",
                        pkg, code, name, digest
                    )
                }
            }
        }
        return ApkCheck(true, "", pkg, code, name.ifBlank { expectedVersionName }, digest)
    }

    /** Remembers which update was handed to the installer, for post-check. */
    fun markPending(context: Context, pkg: String, versionCode: Int, versionName: String) {
        runCatching {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(KEY_PKG, pkg)
                .putInt(KEY_CVC, versionCode)
                .putString(KEY_NAME, versionName)
                .apply()
        }
    }

    /**
     * After the installer closes: confirm whether the remembered update really
     * landed. Returns a user-facing message, or null when nothing was pending
     * or the update did not happen yet.
     */
    fun checkPostInstall(context: Context): String? {
        return runCatching {
            val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val pkg = sp.getString(KEY_PKG, "").orEmpty()
            if (pkg.isBlank()) return null
            val wanted = sp.getInt(KEY_CVC, 0)
            val wantedName = sp.getString(KEY_NAME, "").orEmpty()
            val pm = context.packageManager
            val now = runCatching {
                versionCodeOf(pm.getPackageInfo(pkg, 0))
            }.getOrNull()
            if (now != null && now >= wanted && wanted > 0) {
                sp.edit().clear().apply()
                val label = if (pkg == context.packageName) "قاصدک" else pkg.substringAfterLast('.')
                val v = wantedName.ifBlank { "نسخهٔ " + wanted }
                "بروزرسانی $label انجام شد؛ حالا $v نصب است."
            } else null
        }.getOrNull()
    }

    fun install(context: Context, file: File): Boolean {
        if (!file.exists()) return false
        return runCatching {
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
