package cn.musicpilgrimage.app.update

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.security.MessageDigest

internal sealed interface ApkVerificationResult {
    data object Valid : ApkVerificationResult
    data class Failed(val message: String, val signatureMismatch: Boolean = false) : ApkVerificationResult
}

internal object AppUpdateInstaller {
    fun canRequestPackageInstalls(context: Context): Boolean =
        context.packageManager.canRequestPackageInstalls()

    fun createUnknownSourcesSettingsIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun createInstallIntent(context: Context, apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.files",
            apkFile,
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun verifyDownloadedApk(
        context: Context,
        apkFile: File,
        expectedManifest: AppUpdateManifest,
        currentVersionCode: Int,
    ): ApkVerificationResult {
        if (!apkFile.isFile) {
            return ApkVerificationResult.Failed("安装包文件不存在，请重新下载")
        }
        val pm = context.packageManager
        val archiveInfo = readArchivePackageInfo(pm, apkFile.absolutePath)
            ?: return ApkVerificationResult.Failed("无法解析安装包，请重新下载或使用浏览器安装")

        if (archiveInfo.packageName != context.packageName) {
            return ApkVerificationResult.Failed(
                message = "安装包标识与当前应用不一致，请使用浏览器下载对应版本",
                signatureMismatch = true,
            )
        }

        val archiveVersionCode = PackageInfoCompat.getLongVersionCode(archiveInfo)
        if (archiveVersionCode < expectedManifest.versionCode.toLong() || archiveVersionCode <= currentVersionCode.toLong()) {
            return ApkVerificationResult.Failed("安装包版本与清单不匹配，请稍后重试")
        }

        val installedInfo = readInstalledPackageInfo(pm, context.packageName)
        if (installedInfo != null) {
            val installedDigests = signingDigests(installedInfo)
            val archiveDigests = signingDigests(archiveInfo)
            if (installedDigests.isNotEmpty() && archiveDigests.isNotEmpty() && installedDigests != archiveDigests) {
                return ApkVerificationResult.Failed(
                    message = "当前安装的是调试版或不同签名版本，系统不允许直接覆盖更新。请先卸载当前版本，或用浏览器下载正式版安装。",
                    signatureMismatch = true,
                )
            }
        }

        return ApkVerificationResult.Valid
    }

    @Suppress("DEPRECATION")
    private fun readArchivePackageInfo(pm: PackageManager, archivePath: String): PackageInfo? =
        runCatching {
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                PackageManager.GET_SIGNATURES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(archivePath, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                pm.getPackageArchiveInfo(archivePath, flags)
            }
        }.getOrNull()

    @Suppress("DEPRECATION")
    private fun readInstalledPackageInfo(pm: PackageManager, packageName: String): PackageInfo? =
        runCatching {
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                PackageManager.GET_SIGNATURES
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                pm.getPackageInfo(packageName, flags)
            }
        }.getOrNull()

    @Suppress("DEPRECATION")
    private fun signingDigests(info: PackageInfo): Set<String> {
        val signatures: Array<Signature> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = info.signingInfo ?: return emptySet()
            if (signingInfo.hasMultipleSigners()) {
                signingInfo.apkContentsSigners
            } else {
                signingInfo.signingCertificateHistory
            }
        } else {
            info.signatures ?: return emptySet()
        }
        return signatures.map { sig ->
            val digest = MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
            digest.joinToString("") { "%02x".format(it) }
        }.toSet()
    }
}
