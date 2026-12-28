package com.healthmanager.app.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.Build
import com.healthmanager.app.BuildConfig
import java.io.File

/**
 * 安装前 APK 校验（PRD v1.4 4.4 / 6.1）。
 *
 * 依次校验（全部通过才返回 null）：
 * 1. `PackageManager.getPackageArchiveInfo` 能解析归档 → 否则「安装包无效或已损坏，已取消安装」；
 * 2. 归档包名 == `BuildConfig.APPLICATION_ID`；
 * 3. 归档 `versionCode` 必须大于当前应用的 `BuildConfig.VERSION_CODE`；
 * 4. 归档签名证书 SHA-256 集合与当前已安装应用的签名证书集合完全一致（顺序无关、非空）。
 *
 * Debug 与 Release 构建的包名/签名不同：归档包名与当前包名、当前应用实际签名分别比对，
 * 不读取 `BuildConfig.DEBUG` 做特判，也不硬编码任何证书值；不修改 APK。
 */
class ApkVerifier(context: Context) {
    private val appContext: Context = context.applicationContext ?: context

    /**
     * 校验 APK 是否可以作为当前应用的覆盖安装包。
     *
     * @return null 表示全部通过；否则返回 PRD 4.4 对应的用户可见错误文案。
     */
    fun verify(apkFile: File): String? = try {
        verifyInternal(apkFile)
    } catch (t: Throwable) {
        UpdateLogic.MSG_APK_INVALID
    }

    private fun verifyInternal(apkFile: File): String? {
        if (!apkFile.isFile) return UpdateLogic.MSG_APK_INVALID
        val packageManager = appContext.packageManager
        val flags = certificateFlags()
        val archive = try {
            @Suppress("DEPRECATION")
            packageManager.getPackageArchiveInfo(apkFile.absolutePath, flags)
        } catch (t: Throwable) {
            null
        } ?: return UpdateLogic.MSG_APK_INVALID
        val archivePackageName = archive.packageName
        if (archivePackageName.isNullOrBlank()) return UpdateLogic.MSG_APK_INVALID
        if (archivePackageName != BuildConfig.APPLICATION_ID) {
            return UpdateLogic.MSG_APK_PACKAGE_MISMATCH
        }
        if (archiveVersionCode(archive) <= BuildConfig.VERSION_CODE.toLong()) {
            return UpdateLogic.MSG_APK_VERSION_NOT_HIGHER
        }

        val archiveCertificates = extractCertificateDigests(archive)
        val installedInfo = try {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(appContext.packageName, flags)
        } catch (t: Throwable) {
            null
        }
        val installedCertificates = installedInfo?.let { extractCertificateDigests(it) }.orEmpty()
        if (!certificateSetsMatch(installedCertificates, archiveCertificates)) {
            return UpdateLogic.MSG_APK_SIGNATURE_MISMATCH
        }
        return null
    }

    /**
     * API 28+ 使用 `GET_SIGNING_CERTIFICATES`；API 26–27 使用旧的 `GET_SIGNATURES`。
     * API 28+ 同时带上旧 `GET_SIGNATURES` 作为兜底：个别 ROM 上 `signingInfo` 可能为空，
     * 此时仍可从 `signatures` 读取当前签名证书（两者描述同一签名者集合）。
     */
    private fun certificateFlags(): Int {
        @Suppress("DEPRECATION")
        val legacy = PackageManager.GET_SIGNATURES
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES or legacy
        } else {
            legacy
        }
    }

    private fun archiveVersionCode(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }

    /**
     * 读取签名证书原始字节并转为 SHA-256 小写十六进制集合。
     * API 28+ 读取 `SigningInfo.apkContentsSigners`（当前签名者，含多签名场景）；
     * `signingInfo` 为空时回退旧 `signatures` 字段。任何读取失败/空签名返回空集合，
     * 由 [certificateSetsMatch] 判定为不一致。
     */
    @Suppress("DEPRECATION")
    private fun extractCertificateDigests(info: PackageInfo): Set<String> {
        val signers: List<Signature> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo: SigningInfo? = info.signingInfo
            val current: Array<Signature>? = signingInfo?.apkContentsSigners
            if (current != null) {
                current.toList()
            } else {
                info.signatures?.toList().orEmpty()
            }
        } else {
            info.signatures?.toList().orEmpty()
        }
        if (signers.isEmpty()) return emptySet()
        return try {
            certificateSha256Set(signers.map { it.toByteArray() })
        } catch (t: Throwable) {
            emptySet()
        }
    }
}
