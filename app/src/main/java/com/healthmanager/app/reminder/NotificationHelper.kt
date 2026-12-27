package com.healthmanager.app.reminder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.healthmanager.app.MainActivity
import com.healthmanager.app.R

/**
 * 一条提醒通知的全部内容。由 [ReminderReceiver] 在查询数据库/路由规则后构造；
 * 通知 ID 由 (reminderId, timeIndex) 稳定推导（见 [ReminderContract.notificationId]）。
 */
data class ReminderNotificationContent(
    val reminderId: String,
    val timeIndex: Int,
    /** 通知标题 = 提醒名称。 */
    val title: String,
    /** 通知正文：到时间记录『表单名』了 / 到时间记录健康数据了。 */
    val body: String,
    /** 点击通知或「去记录」后 MainActivity 读取的路由（见 [ReminderContract.routeFor]）。 */
    val route: String,
) {
    /** 稳定通知 ID：同一提醒同一时间点复用同一条通知，不同提醒/时间点互相独立。 */
    val notificationId: Int get() = ReminderContract.notificationId(reminderId, timeIndex)
}

/**
 * 提醒通知的渠道创建与构建（PRD 5.6.3 / 10.4.3）。
 *
 * - 渠道：id=[ReminderContract.CHANNEL_ID]（`health_reminders`），名称「健康提醒」，
 *   重要性 [NotificationManager.IMPORTANCE_HIGH]，使用系统默认提示音与振动；重复创建幂等。
 * - 通知：小图标 [R.drawable.ic_stat_reminder]；标题=提醒名称；正文=表单文案；
 *   操作按钮「去记录」；点击正文或按钮都启动 [MainActivity] 并携带
 *   [ReminderContract.EXTRA_ROUTE]；`autoCancel`、高优先级、类别 reminder。
 * - 权限降级：Android 13+ 未授予 `POST_NOTIFICATIONS` 或用户关闭通知时，[show] 安全跳过
 *   并返回 false；任何系统异常都被捕获，不影响调用方继续重排提醒。
 */
object NotificationHelper {
    private const val TAG = "NotificationHelper"

    /**
     * 创建/确保提醒通知渠道存在。应用启动、调度器与接收器都可调用；幂等：
     * 渠道已存在时再次创建不会重置用户对提示音/振动等的调整（仅名称/描述可被更新）。
     */
    fun ensureChannel(context: Context) {
        try {
            val appContext = context.applicationContext
            val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            // minSdk 26：直接使用 NotificationChannel；重要性创建后由用户控制，应用不可再改。
            val channel = NotificationChannel(
                ReminderContract.CHANNEL_ID,
                ReminderContract.CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = ReminderContract.CHANNEL_DESCRIPTION
                // 使用系统默认提示音（不设置自定义 sound/铃声）与系统默认振动。
                enableVibration(true)
                setShowBadge(true)
            }
            manager.createNotificationChannel(channel)
        } catch (t: Throwable) {
            Log.w(TAG, "ensureChannel failed", t)
        }
    }

    /**
     * 构建提醒通知（不负责发送）。内容 intent 与「去记录」action intent 都携带路由
     * extra；PendingIntent 使用 `FLAG_UPDATE_CURRENT | FLAG_IMMUTABLE`，并在每次触发时
     * 按最新路由更新（关联表单/键/路由可能在两次触发之间变化）。
     */
    fun buildNotification(context: Context, content: ReminderNotificationContent): Notification {
        val appContext = context.applicationContext
        val contentIntent = routePendingIntent(
            context = appContext,
            requestCode = ReminderContract.contentRequestCode(content.reminderId, content.timeIndex),
            route = content.route,
        )
        val actionIntent = routePendingIntent(
            context = appContext,
            requestCode = ReminderContract.actionRequestCode(content.reminderId, content.timeIndex),
            route = content.route,
        )
        return NotificationCompat.Builder(appContext, ReminderContract.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_reminder)
            .setContentTitle(content.title)
            .setContentText(content.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content.body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .addAction(0, ReminderContract.NOTIFICATION_ACTION_LABEL, actionIntent)
            .build()
    }

    /**
     * 展示提醒通知。Android 13+ 未授予通知权限时系统不会展示（这里通过
     * `areNotificationsEnabled()` 提前安全跳过）；`notify` 的异常全部捕获，返回是否已提交展示。
     */
    fun show(context: Context, content: ReminderNotificationContent): Boolean {
        val appContext = context.applicationContext
        return try {
            ensureChannel(appContext)
            val manager = NotificationManagerCompat.from(appContext)
            if (!manager.areNotificationsEnabled()) {
                Log.i(TAG, "notifications disabled; skip reminder=${content.reminderId} index=${content.timeIndex}")
                return false
            }
            manager.notify(content.notificationId, buildNotification(appContext, content))
            true
        } catch (t: Throwable) {
            // Android 13+ 未授予 POST_NOTIFICATIONS 时可能被系统忽略或抛出 SecurityException；
            // 通知失败不影响提醒链：接收器仍会重排下一次触发。
            Log.w(TAG, "show reminder notification failed", t)
            false
        }
    }

    /** 手动取消某条已展示的提醒通知（例如 UI 删除提醒后清理通知栏；失败安全）。 */
    fun cancel(context: Context, reminderId: String, timeIndex: Int) {
        try {
            NotificationManagerCompat.from(context.applicationContext)
                .cancel(ReminderContract.notificationId(reminderId, timeIndex))
        } catch (t: Throwable) {
            Log.w(TAG, "cancel notification failed", t)
        }
    }

    /**
     * 取消某提醒可能已展示的通知（时间点下标 0..5，最多 6 个时间点）；
     * 用于删除提醒时兜底清理。不存在的通知取消为无操作。
     */
    fun cancelAllForReminder(context: Context, reminderId: String) {
        for (timeIndex in 0 until MAX_TIME_POINTS) {
            cancel(context, reminderId, timeIndex)
        }
    }

    /** PRD 5.6.2：每个提醒最多 6 个时间点。 */
    private const val MAX_TIME_POINTS = 6

    /**
     * 构造启动 [MainActivity] 的路由 PendingIntent。
     * flags：NEW_TASK（从通知/接收器上下文启动 activity 必需）+ CLEAR_TOP + SINGLE_TOP，
     * 使已运行的应用通过 `onNewIntent` 接收新路由，未运行时 `onCreate` 读取。
     */
    private fun routePendingIntent(context: Context, requestCode: Int, route: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            action = ReminderContract.ACTION_OPEN_REMINDER
            putExtra(ReminderContract.EXTRA_ROUTE, route)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        return PendingIntent.getActivity(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
