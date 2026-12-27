package com.healthmanager.app.reminder

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.healthmanager.app.HealthApp
import com.healthmanager.app.data.db.AppDatabase
import com.healthmanager.app.data.db.ReminderEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.ZonedDateTime

/**
 * 本地提醒调度器（PRD 5.6.3 / 10.4.3）。
 *
 * 职责：
 * 1. 读取全部启用中的提醒，为每个提醒的每个时间点计算下一次触发；
 * 2. 先取消本应用此前调度的全部 alarm（用 SharedPreferences 记录已调度的请求码），
 *    再按当前数据重新调度，保证幂等：停用/删除/修改后不残留旧 alarm，重复调用不叠加；
 * 3. 精确/非精确降级：Android 12+ 用 [canScheduleExactAlarms] 判断，允许时使用
 *    `setExactAndAllowWhileIdle`；不允许时降级为 `setAndAllowWhileIdle`；Android 8–11
 *    直接使用精确闹钟；捕获 `SecurityException` 后再降级；
 * 4. 无启用提醒时仅取消旧调度（不残留）。
 *
 * 触发路径：alarm → [ReminderReceiver] 展示通知并调用 [scheduleAll] 重排下一次。
 * 调用时机（由 UI/启动/系统广播负责）：应用启动、保存/删除/开关提醒、备份导入后、
 * 开机完成、系统时间/时区变化、应用升级；[RescheduleReceiver] 已处理系统广播。
 *
 * 线程安全：同一进程内所有实例共享一把互斥锁，并发调用 [scheduleAll] 会串行执行，
 * 避免“取消旧的”与“写入新的”交错导致 alarm 丢失。数据库读取与 SharedPreferences
 * 提交均切到 IO 线程执行。
 */
class ReminderScheduler(private val context: Context, private val db: AppDatabase) {
    private val appContext: Context = context.applicationContext
    private val alarmManager: AlarmManager? =
        appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * 当前系统是否允许本应用调度精确闹钟：
     * - Android 8–11（API 26–30）：无精确闹钟权限概念，恒为 true；
     * - Android 12+（API 31+）：读取 `AlarmManager.canScheduleExactAlarms()`；
     *   未授予 `SCHEDULE_EXACT_ALARM` 时为 false，此时仍按非精确方式调度。
     *
     * UI 可用它显示“精确提醒未开启，提醒可能延迟”的提示（PRD 5.6.4）。
     */
    fun canScheduleExact(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return try {
            alarmManager?.canScheduleExactAlarms() == true
        } catch (t: Throwable) {
            Log.w(TAG, "canScheduleExactAlarms failed", t)
            false
        }
    }

    /**
     * 创建/确保「健康提醒」通知渠道存在（幂等）。启动、保存提醒或接收器均可调用；
     * [scheduleAll] 内部也会顺带调用，因此通常无需单独调用。
     */
    suspend fun ensureChannel() {
        withContext(Dispatchers.IO) { NotificationHelper.ensureChannel(appContext) }
    }

    /**
     * 按当前数据库内容全量重排启用中的提醒：
     * 1. 读取全部 `enabled = true` 的提醒（读取失败时保留旧调度并安全返回）；
     * 2. 取消 SharedPreferences 中记录的、之前由本应用调度的全部 alarm；
     * 3. 为每个启用提醒的每个时间点计算下一次触发并调度（精确/非精确自动降级）；
     * 4. 记录本次成功提交的请求码；即使部分失败也持久化已成功项，下次调用可幂等清理。
     *
     * 幂等：重复调用不会产生重复 alarm；提醒被停用/删除后，其旧 alarm 会被取消且不再重排；
     * 没有启用提醒时清空全部旧调度。异常安全：任何单条失败都不会崩溃，且不影响其他提醒。
     */
    suspend fun scheduleAll() {
        scheduleMutex.withLock {
            withContext(Dispatchers.IO) { scheduleAllLocked() }
        }
    }

    private suspend fun scheduleAllLocked() {
        // 1. 先读数据：若数据库暂不可用，保留现有 alarm，避免“先取消、后无数据可排”造成提醒全部丢失。
        val enabledReminders: List<ReminderEntity> = try {
            db.reminderDao().getAll().filter { it.enabled }
        } catch (t: Throwable) {
            Log.w(TAG, "load reminders failed; keep previously scheduled alarms", t)
            return
        }

        // 2. 取消之前由本应用调度的全部 alarm（无论对应提醒是否仍启用/存在）。
        val previouslyScheduledCodes = readScheduledCodes()
        for (requestCode in previouslyScheduledCodes) {
            cancelAlarmSafely(requestCode)
        }

        // 3. 重新计算并调度；成功提交的请求码写入 SharedPreferences。
        val scheduledCodes = mutableSetOf<String>()
        try {
            NotificationHelper.ensureChannel(appContext)
            val now = ZonedDateTime.now()
            for (reminder in enabledReminders) {
                val triggers = try {
                    ReminderTime.nextTriggers(reminder, now)
                } catch (t: Throwable) {
                    Log.w(TAG, "compute triggers failed reminder=${reminder.id}", t)
                    emptyList()
                }
                for (trigger in triggers) {
                    if (scheduleAlarm(reminder.id, trigger.timeIndex, trigger.triggerAtMillis)) {
                        scheduledCodes.add(ReminderContract.alarmRequestCode(reminder.id, trigger.timeIndex).toString())
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "reschedule failed", t)
        } finally {
            writeScheduledCodes(scheduledCodes)
        }
    }

    /**
     * 为单个（提醒, 时间点）调度 alarm。
     *
     * PendingIntent 的 requestCode 只由 (reminderId, timeIndex) 稳定决定，配合
     * `FLAG_UPDATE_CURRENT`：同一时间点重排时替换旧 alarm，不会叠加。
     * Intent 携带 reminderId / timeIndex / 计划触发时刻，供 [ReminderReceiver] 读取。
     */
    private fun scheduleAlarm(reminderId: String, timeIndex: Int, triggerAtMillis: Long): Boolean {
        val manager = alarmManager
        if (manager == null) {
            Log.w(TAG, "AlarmManager unavailable; cannot schedule reminder=$reminderId")
            return false
        }
        val requestCode = ReminderContract.alarmRequestCode(reminderId, timeIndex)
        val intent = Intent(appContext, ReminderReceiver::class.java).apply {
            action = ReminderContract.ACTION_REMINDER
            putExtra(ReminderContract.EXTRA_REMINDER_ID, reminderId)
            putExtra(ReminderContract.EXTRA_TIME_INDEX, timeIndex)
            putExtra(ReminderContract.EXTRA_SCHEDULED_AT, triggerAtMillis)
        }
        return try {
            val pendingIntent = PendingIntent.getBroadcast(
                appContext,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            if (canScheduleExact()) {
                try {
                    // RTC_WAKEUP：使用墙上时钟并唤醒设备；精确且可在 Doze 中触发（受系统配额限制）。
                    manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
                } catch (e: SecurityException) {
                    // 检查之后精确闹钟权限被撤销（或厂商限制）：降级为非精确，提醒仍会触发但可能延迟。
                    Log.w(TAG, "exact alarm denied; fallback to inexact reminder=$reminderId index=$timeIndex", e)
                    manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
                }
            } else {
                // Android 12+ 未允许精确闹钟：非精确降级（可能受省电/Doze 策略影响而延迟）。
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
            }
            true
        } catch (t: Throwable) {
            Log.w(TAG, "schedule alarm failed reminder=$reminderId index=$timeIndex", t)
            false
        }
    }

    /**
     * 取消一个已调度的 alarm。
     *
     * 取消时只需匹配 PendingIntent（requestCode + 组件 + action；extras 不参与匹配），
     * 因此用 `FLAG_NO_CREATE` 取回原 PendingIntent；取不到说明已不存在，直接忽略。
     */
    private fun cancelAlarmSafely(requestCode: Int) {
        val manager = alarmManager ?: return
        try {
            val intent = Intent(appContext, ReminderReceiver::class.java).apply {
                action = ReminderContract.ACTION_REMINDER
            }
            val pendingIntent = PendingIntent.getBroadcast(
                appContext,
                requestCode,
                intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
            ) ?: return
            manager.cancel(pendingIntent)
            pendingIntent.cancel()
        } catch (t: Throwable) {
            // 单个旧 alarm 取消失败不阻断其余重排；旧 alarm 触发时接收器会按最新数据兜底并重排。
            Log.w(TAG, "cancel alarm failed requestCode=$requestCode", t)
        }
    }

    private fun readScheduledCodes(): Set<Int> {
        val raw = prefs.getStringSet(KEY_SCHEDULED_REQUEST_CODES, emptySet()).orEmpty()
        return raw.mapNotNull { it.toIntOrNull() }.toSet()
    }

    private fun writeScheduledCodes(codes: Set<String>) {
        try {
            val committed = prefs.edit().putStringSet(KEY_SCHEDULED_REQUEST_CODES, codes).commit()
            if (!committed) Log.w(TAG, "persist scheduled alarm codes failed")
        } catch (t: Throwable) {
            Log.w(TAG, "persist scheduled alarm codes failed", t)
        }
    }

    companion object {
        private const val TAG = "ReminderScheduler"

        /** 记录“本应用已调度的 alarm 请求码”的 SharedPreferences 文件名。 */
        const val PREFS_NAME: String = "health_reminder_scheduler"

        /** 已调度请求码集合的 key（StringSet，元素为 Int 的十进制字符串）。 */
        const val KEY_SCHEDULED_REQUEST_CODES: String = "scheduled_alarm_request_codes"

        /**
         * 进程内串行化 [scheduleAll]：所有实例共享，避免应用启动/UI/接收器并发重排时
         * 相互取消对方刚写入的 alarm。
         */
        private val scheduleMutex = Mutex()
    }
}

/**
 * 安全获取应用数据库：优先使用 `applicationContext as HealthApp` 的 database，
 * 兜底使用 [HealthApp.instance].database；Application 尚未初始化时返回 null 而不是崩溃。
 * 供 [ReminderReceiver] 与 [RescheduleReceiver] 使用。
 */
internal fun healthDatabase(context: Context): AppDatabase? {
    val app = context.applicationContext as? HealthApp
    if (app != null) {
        val fromApp = runCatching { app.database }.getOrNull()
        if (fromApp != null) return fromApp
    }
    return runCatching { HealthApp.instance.database }.getOrNull()
}
