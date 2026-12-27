package com.healthmanager.app.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 系统广播重排接收器（Manifest 声明为 `.reminder.RescheduleReceiver`）。
 *
 * 监听（与 AndroidManifest 的 intent-filter 一致）：
 * - `BOOT_COMPLETED`：开机完成后按当前数据重排下一次触发（关机期间错过的提醒不补发）；
 * - `TIME_SET`（`Intent.ACTION_TIME_CHANGED`）：手动修改系统时间后重算；
 * - `TIMEZONE_CHANGED`：时区变化后按新的本地时间重排；
 * - `MY_PACKAGE_REPLACED`：应用升级覆盖安装后重排。
 *
 * 处理方式：`goAsync()` + IO 协程调用 [ReminderScheduler.scheduleAll]（幂等：先取消旧
 * alarm 再按当前启用提醒重排）；任何异常均被捕获并最终 `finish()`，不阻塞主线程、不崩溃。
 */
class RescheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action
        if (action !in HANDLED_ACTIONS) {
            // 接收器 exported=true：忽略非预期 action，避免被外部显式广播触发无意义重排。
            Log.i(TAG, "ignore unexpected action=$action")
            return
        }
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        try {
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                try {
                    val db = healthDatabase(appContext)
                    if (db == null) {
                        Log.w(TAG, "database unavailable; skip reschedule action=$action")
                    } else {
                        ReminderScheduler(appContext, db).scheduleAll()
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "reschedule failed action=$action", t)
                } finally {
                    runCatching { pendingResult.finish() }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "start reschedule failed action=$action", t)
            runCatching { pendingResult.finish() }
        }
    }

    companion object {
        private const val TAG = "RescheduleReceiver"

        /** 与 Manifest intent-filter 对应的四个系统广播 action。 */
        private val HANDLED_ACTIONS: Set<String> = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_TIME_CHANGED, // "android.intent.action.TIME_SET"
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
        )
    }
}
