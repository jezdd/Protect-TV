package io.github.jezdd.protecttv

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import androidx.core.content.FileProvider
import java.io.File
import java.util.UUID

/**
 * The Android side of app updates. It reads package information and opens the system installer;
 * it never installs anything itself.
 *
 * Signing certificates: from Android 9 (API 28) the package's current signers come from
 * signingInfo (GET_SIGNING_CERTIFICATES); on Android 8 and 8.1 (API 26, 27) there is only the
 * older signatures list (GET_SIGNATURES). Both are the DER certificates, compared by SHA-256.
 */
class AndroidUpdatePlatform(context: Context) : UpdatePlatform {
    private val app = context.applicationContext
    private val pm: PackageManager get() = app.packageManager

    override val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O

    override val packageName: String get() = app.packageName

    private val signatureFlags: Int
        @Suppress("DEPRECATION")
        get() = when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> PackageManager.GET_SIGNING_CERTIFICATES
            // Android 9 only collects an archive's certificates when GET_SIGNATURES is set.
            Build.VERSION.SDK_INT == Build.VERSION_CODES.P -> PackageManager.GET_SIGNATURES or PackageManager.GET_SIGNING_CERTIFICATES
            else -> PackageManager.GET_SIGNATURES
        }

    private fun own(flags: Int): PackageInfo? = runCatching { pm.getPackageInfo(app.packageName, flags) }.getOrNull()

    override val installedVersionName: String get() = own(0)?.versionName.orEmpty()

    override val installedVersionCode: Long get() = own(0)?.let { versionCode(it) } ?: 0L

    @Suppress("DEPRECATION")
    private fun versionCode(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()

    /**
     * The certificates that sign the package's contents now. Past certificates of a rotated key
     * are deliberately not included: the update must be signed with the current one.
     */
    @Suppress("DEPRECATION")
    private fun signers(info: PackageInfo?): List<ByteArray> {
        if (info == null) return emptyList()
        val modern: List<Signature>? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.signingInfo?.apkContentsSigners?.toList() else null
        return UpdateLogic.pickSigners(
            Build.VERSION.SDK_INT,
            modern?.map { it.toByteArray() },
            info.signatures?.map { it.toByteArray() },
        )
    }

    override fun installedSigners(): List<ByteArray> = signers(own(signatureFlags))

    @Suppress("DEPRECATION")
    override fun inspect(apk: File): ApkInfo? {
        val info = runCatching { pm.getPackageArchiveInfo(apk.absolutePath, signatureFlags) }.getOrNull() ?: return null
        val name = info.packageName ?: return null
        return ApkInfo(name, info.versionName, versionCode(info), signers(info))
    }

    private fun dir(): File = File(app.cacheDir, DIR)

    /** A fresh name every time: a file handed to the installer is never rewritten. */
    override fun downloadFile(): File = File(dir().apply { mkdirs() }, "update-${UUID.randomUUID()}.apk")

    override fun clearDownloads(keep: File?) {
        dir().listFiles()?.forEach { f -> if (keep == null || f.name != keep.name) runCatching { f.delete() } }
    }

    override fun canRequestInstall(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || runCatching { pm.canRequestPackageInstalls() }.getOrDefault(false)

    @Suppress("DEPRECATION")
    override fun openInstaller(apk: File): Boolean {
        val uri = runCatching { FileProvider.getUriForFile(app, app.packageName + AUTHORITY_SUFFIX, apk) }.getOrNull() ?: return false
        // The read grant covers this one file, for the installer that receives the intent.
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK
        val attempts = listOf(
            Intent(Intent.ACTION_INSTALL_PACKAGE).setData(uri).addFlags(flags),
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, APK_TYPE).addFlags(flags),
        )
        return attempts.any { intent -> runCatching { app.startActivity(intent) }.isSuccess }
    }

    private companion object {
        const val DIR = "updates"
        const val AUTHORITY_SUFFIX = ".updates"
        const val APK_TYPE = "application/vnd.android.package-archive"
    }
}
