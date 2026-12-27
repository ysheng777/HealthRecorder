package com.healthmanager.app.ui.reminders

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.healthmanager.app.HealthApp

/**
 * 提醒权限状态的读取与系统设置跳转（PRD 5.6.4 / M04 / M05）。
 *
 * 设计要点：
 * - “通知是否可用”统一用 [NotificationManagerCompat.areNotificationsEnabled] 判断：
 *   Android 13+ 未授予 `POST_NOTIFICATIONS`、或用户在系统设置关闭应用/渠道通知时为 false；
 *   Android 8–12 同样能感知“通知被系统关闭”，用于展示提示卡。
 * - “通知权限是否已授予”单独用 [isPostNotificationsGranted] 判断，只用于决定是否发起
 *   Android 13+ 的 `POST_NOTIFICATIONS` 运行时请求。
 * - `notif_requested` 标记持久化在独立 SharedPreferences 中，保证 Android 13+ 的
 *   通知权限只自动请求一次；保存提醒与打开启用开关共用该标记。
 * - 精确闹钟能力委托 [com.healthmanager.app.reminder.ReminderScheduler.canScheduleExact]；
 *   Android 8–11 恒为 true（不展示精确闹钟提示/说明）。
 */
internal class ReminderPermissions(context: Context) {
    private val hostContext: Context = context
    private val appContext: Context = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** 当前应用通知是否可用（权限 + 系统开关 + 渠道开关的综合结果）。 */
    fun areNotificationsEnabled(): Boolean = try {
        NotificationManagerCompat.from(appContext).areNotificationsEnabled()
    } catch (t: Throwable) {
        Log.w(TAG, "read notification enabled state failed", t)
        false
    }

    /** Android 13+ 是否已授予 `POST_NOTIFICATIONS`；Android 8–12 恒为 true（无运行时权限）。 */
    fun isPostNotificationsGranted(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return try {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } catch (t: Throwable) {
            Log.w(TAG, "check POST_NOTIFICATIONS failed", t)
            false
        }
    }

    /** 是否已经自动发起过 `POST_NOTIFICATIONS` 请求（持久化标记）。 */
    fun wasNotificationRequested(): Boolean = try {
        prefs.getBoolean(KEY_NOTIF_REQUESTED, false)
    } catch (t: Throwable) {
        Log.w(TAG, "read notif_requested failed", t)
        false
    }

    /** 记录已发起过通知权限请求；在拉起系统权限对话框之前调用。 */
    fun markNotificationRequested() {
        try {
            prefs.edit().putBoolean(KEY_NOTIF_REQUESTED, true).apply()
        } catch (t: Throwable) {
            Log.w(TAG, "persist notif_requested failed", t)
        }
    }

    /**
     * 保存启用提醒 / 打开启用开关时，是否应自动发起 Android 13+ 的首次通知权限请求：
     * 仅当系统为 13+、`POST_NOTIFICATIONS` 未授予、且此前从未请求过。
     */
    fun shouldAutoRequestNotificationOnSave(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !isPostNotificationsGranted() &&
            !wasNotificationRequested()

    /**
     * 提示卡「去开启」（通知）是否应发起系统权限请求（而不是跳设置）：
     * - Android 13+ 未授予且（从未请求过，或系统仍允许展示请求）→ true；
     * - 已拒绝且系统不再允许请求（含“不再询问”）→ false，跳应用通知设置；
     * - Android 8–12 无运行时权限 → false，直接跳通知设置。
     */
    fun canRequestNotificationFromSettingsEntry(activity: Activity?): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        if (isPostNotificationsGranted()) return false
        if (!wasNotificationRequested()) return true
        if (activity == null) return false
        return try {
            activity.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
        } catch (t: Throwable) {
            Log.w(TAG, "shouldShowRequestPermissionRationale failed", t)
            false
        }
    }

    /**
     * 是否满足展示精确闹钟说明的“通知权限已开启”前提：
     * Android 13+ 读取通知是否可用；Android 8–12 不涉及运行时通知权限，按 PRD 5.6.4
     * “或 Android <13”的约定视为满足，便于 Android 12 用户在通知被关闭时仍能了解精确提醒限制。
     */
    fun isNotificationReadyForExactExplanation(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU || areNotificationsEnabled()

    /** 当前系统是否允许本应用调度精确闹钟（Android 12+ 读系统能力，Android 8–11 恒为 true）。 */
    fun canScheduleExact(): Boolean = try {
        HealthApp.instance.scheduler.canScheduleExact()
    } catch (t: Throwable) {
        Log.w(TAG, "read exact alarm capability failed", t)
        false
    }

    /** Android 12+：跳转系统「闹钟和提醒」本应用授权页；失败时回退应用详情设置。 */
    fun openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val intent = Intent(
                Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                Uri.parse("package:${appContext.packageName}"),
            )
            if (launch(intent)) return
            Log.w(TAG, "exact alarm settings unavailable; fallback to app details")
        }
        openAppDetailsSettings()
    }

    /** 跳转应用通知设置（Android 8+）；失败时回退应用详情设置。 */
    fun openNotificationSettings() {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, appContext.packageName)
        }
        if (launch(intent)) return
        Log.w(TAG, "notification settings unavailable; fallback to app details")
        openAppDetailsSettings()
    }

    /** 跳转本应用系统详情设置。 */
    fun openAppDetailsSettings() {
        launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${appContext.packageName}")))
    }

    /**
     * 启动系统设置页。`hostContext` 为 Activity 时直接启动；否则加 `FLAG_ACTIVITY_NEW_TASK`。
     * 任何失败（ActivityNotFound / SecurityException 等）都返回 false，由调用方回退。
     */
    private fun launch(intent: Intent): Boolean = try {
        val toStart = if (hostContext is Activity) intent else Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        hostContext.startActivity(toStart)
        true
    } catch (t: Throwable) {
        Log.w(TAG, "launch system settings failed action=${intent.action}", t)
        false
    }

    companion object {
        private const val TAG = "ReminderPermissions"

        /** 提醒 UI 自己的权限标记文件；不依赖 AppPreferences/DataStore，读取同步。 */
        const val PREFS_NAME = "health_reminder_ui_prefs"
        const val KEY_NOTIF_REQUESTED = "notif_requested"
    }
}
