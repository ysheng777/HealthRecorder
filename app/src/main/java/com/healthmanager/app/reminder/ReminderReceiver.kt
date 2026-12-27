package com.healthmanager.app.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.healthmanager.app.data.db.AppDatabase
import com.healthmanager.app.data.db.ReminderEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 提醒触发接收器（Manifest 声明为 `.reminder.ReminderReceiver`，非导出）。
 *
 * 由 [ReminderScheduler] 调度的 alarm 触发，Intent 携带：
 * [ReminderContract.EXTRA_REMINDER_ID]、[ReminderContract.EXTRA_TIME_INDEX]、
 * [ReminderContract.EXTRA_SCHEDULED_AT]。
 *
 * 流程（PRD 5.6.3 / 9.5 M03）：
 * 1. `goAsync()` + IO 协程执行，避免阻塞主线程；
 * 2. 读取提醒：已删除/已停用时**不再通知**，但仍重排（清理旧调度）；
 * 3. 查询关联表单与键：
 *    - 表单存在且至少一个非记录时间键 → 路由 `record-edit/{formId}`（新增记录）；
 *    - 表单存在但无可用键 → 路由 `form/{formId}`（表单详情，引导添加键）；
 *    - 未关联/表单已删除 → 路由 `home`；
 *    正文：关联有效表单 → 「到时间记录『表单名』了」，否则「到时间记录健康数据了」；
 * 4. 通过 [NotificationHelper] 展示通知（标题=提醒名称；按钮「去记录」；点击自动取消）；
 * 5. **无论通知是否成功展示**，随后调用 [ReminderScheduler.scheduleAll] 计算并调度下一次触发；
 * 6. 所有异常均被捕获，最后 `pendingResult.finish()`。
 */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        try {
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                try {
                    handleReminder(appContext, intent)
                } catch (t: Throwable) {
                    Log.w(TAG, "handle reminder failed", t)
                } finally {
                    runCatching { pendingResult.finish() }
                }
            }
        } catch (t: Throwable) {
            // 极端情况下连协程都无法启动：记录并尽快结束，不让系统等待超时。
            Log.w(TAG, "start reminder handling failed", t)
            runCatching { pendingResult.finish() }
        }
    }

    private suspend fun handleReminder(context: Context, intent: Intent?) {
        val reminderId = intent?.getStringExtra(ReminderContract.EXTRA_REMINDER_ID)
        val timeIndex = (intent?.getIntExtra(ReminderContract.EXTRA_TIME_INDEX, 0) ?: 0).coerceAtLeast(0)
        val db = healthDatabase(context)
        if (db == null) {
            Log.w(TAG, "database unavailable; reminder=$reminderId timeIndex=$timeIndex ignored")
            return
        }
        val scheduler = ReminderScheduler(context, db)
        try {
            val reminder = if (reminderId != null) loadReminder(db, reminderId) else null
            if (reminder != null && reminder.enabled) {
                showReminderNotification(context, db, reminder, timeIndex)
            } else {
                // 提醒不存在或已停用：不再通知（旧 alarm 可能残留到本次触发），稍后重排会清理。
                Log.i(TAG, "reminder=$reminderId missing or disabled; skip notification")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "notify failed reminder=$reminderId timeIndex=$timeIndex", t)
        } finally {
            // 触发后重排下一次；通知失败/提醒已删除也重排，保证其余提醒与清理不被中断。
            try {
                scheduler.scheduleAll()
            } catch (t: Throwable) {
                Log.w(TAG, "reschedule after reminder failed", t)
            }
        }
    }

    private suspend fun loadReminder(db: AppDatabase, reminderId: String): ReminderEntity? =
        try {
            db.reminderDao().getById(reminderId)
        } catch (t: Throwable) {
            Log.w(TAG, "load reminder failed id=$reminderId", t)
            null
        }

    /**
     * 展示本次提醒通知。查询失败按“未关联/无可用键”降级，不阻止通知展示与重排：
     * 表单查询失败 → 未关联文案 + home；键查询失败 → form/{formId}（比 record-edit 更安全）。
     */
    private suspend fun showReminderNotification(
        context: Context,
        db: AppDatabase,
        reminder: ReminderEntity,
        timeIndex: Int,
    ) {
        // 防御编辑竞态：旧 alarm 的 timeIndex 在当前提醒中已不存在（时间点被删减）时不再通知，只重排。
        val currentTimes = ReminderTime.parseTimesJson(reminder.timesJson)
        if (timeIndex !in currentTimes.indices) {
            Log.i(TAG, "stale alarm reminder=${reminder.id} timeIndex=$timeIndex; skip notification")
            return
        }

        val resolved = resolveRoute(db, reminder)
        val content = ReminderNotificationContent(
            reminderId = reminder.id,
            timeIndex = timeIndex,
            title = reminder.name,
            body = ReminderContract.bodyFor(resolved.formName),
            route = resolved.route,
        )
        NotificationHelper.show(context, content)
    }

    private data class ResolvedRoute(val route: String, val formName: String?)

    /**
     * 按 PRD 5.6.3 解析路由与表单名：
     * “非记录时间键”= 表单中除 `FormEntity.timeKeyId` 指定键之外的任意键
     * （普通日期时间键如复诊日期也属于可用于记录的键）。
     */
    private suspend fun resolveRoute(db: AppDatabase, reminder: ReminderEntity): ResolvedRoute {
        val formId = reminder.formId ?: return ResolvedRoute(ReminderContract.ROUTE_HOME, null)
        val form = try {
            db.formDao().getById(formId)
        } catch (t: Throwable) {
            Log.w(TAG, "load form failed id=$formId", t)
            null
        }
        if (form == null) {
            // 未关联表单或关联表单已被删除：回记录首页，正文使用未关联文案。
            return ResolvedRoute(ReminderContract.ROUTE_HOME, null)
        }
        val hasNonTimeKey = try {
            db.keyDao().getByForm(form.id).any { it.id != form.timeKeyId }
        } catch (t: Throwable) {
            Log.w(TAG, "load keys failed formId=${form.id}", t)
            false
        }
        return ResolvedRoute(
            route = ReminderContract.routeFor(formId, formExists = true, hasNonTimeKey = hasNonTimeKey),
            formName = form.name,
        )
    }

    companion object {
        private const val TAG = "ReminderReceiver"
    }
}
