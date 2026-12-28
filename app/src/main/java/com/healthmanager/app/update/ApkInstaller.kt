package com.healthmanager.app.update

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import java.io.File

/**
 * 系统安装器、安装未知应用设置与发布页浏览器入口（PRD v1.4 5.3 / 6.2）。
 *
 * 只负责「打开系统界面」：不静默安装、不绕过系统确认、不修改 APK、不使用 WebView；
 * 所有启动失败均转为布尔值或用户可见错误文案返回，不抛异常、不崩溃。
 */
class ApkInstaller(context: Context) {
    private val appContext: Context = context.applicationContext ?: context

    /** 是否已允许本应用安装未知应用（Android 8+ 特殊应用访问权限）。 */
    fun canRequestPackageInstalls(): Boolean = try {
        appContext.packageManager.canRequestPackageInstalls()
    } catch (t: Throwable) {
        false
    }

    /**
     * 打开本应用的「安装未知应用」授权页；优先 `ACTION_MANAGE_UNKNOWN_APP_SOURCES`，
     * 不可用时回退应用详情设置。返回 true 表示已成功启动系统界面。
     */
    fun openInstallPermissionSettings(): Boolean {
        val packageUri = Uri.parse("package:${appContext.packageName}")
        val unknownSources = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, packageUri)
        if (startSettings(unknownSources)) return true
        val appDetails = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, packageUri)
        return startSettings(appDetails)
    }

    /**
     * 通过 FileProvider 只读 URI 打开系统安装器。
     *
     * @return null 表示已成功启动系统安装器；否则返回用户可见错误文案。
     */
    fun launchInstaller(apkFile: File): String? {
        if (!apkFile.isFile) return MSG_APK_FILE_MISSING
        return try {
            val uri = FileProvider.getUriForFile(
                appContext,
                "${appContext.packageName}.fileprovider",
                apkFile,
            )
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, APK_MIME_TYPE)
                // 同时放入 ClipData：部分 ROM 的安装器只从 ClipData 读取 URI 授权。
                clipData = ClipData.newRawUri("update-apk", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
            null
        } catch (e: ActivityNotFoundException) {
            UpdateLogic.MSG_INSTALLER_FAILED
        } catch (t: Throwable) {
            UpdateLogic.MSG_INSTALLER_FAILED
        }
    }

    /**
     * 用系统浏览器打开发布页。只允许 `UpdateLogic.validateReleasePageUrl` 通过（或回退）的
     * GitHub Releases 地址；打开失败返回 false，不使用 WebView、不打开任意 URL。
     */
    fun openReleasePage(url: String): Boolean {
        val validated = UpdateLogic.validateReleasePageUrl(url)
        val safeUrl = if (isAllowedHttpsUpdateUrl(validated)) {
            validated
        } else {
            UpdateConstants.RELEASES_LATEST_URL
        }
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(intent)
            true
        } catch (t: Throwable) {
            false
        }
    }

    private fun startSettings(intent: Intent): Boolean = try {
        val toStart = Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        appContext.startActivity(toStart)
        true
    } catch (t: Throwable) {
        false
    }

    companion object {
        const val APK_MIME_TYPE = "application/vnd.android.package-archive"
    }
}
