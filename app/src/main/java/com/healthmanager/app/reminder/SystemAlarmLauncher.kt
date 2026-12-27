package com.healthmanager.app.reminder

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import android.util.Log

/**
 * 打开系统时钟 App 并预填闹钟（`AlarmClock.ACTION_SET_ALARM`，`EXTRA_SKIP_UI=false`）。
 *
 * `EXTRA_SKIP_UI=false` 表示打开时钟 App 界面而非静默写入；是否自动保存或需用户确认、
 * 是否采用预填的重复星期/标签，均由时钟 App 决定：AOSP DeskClock 实测为自动保存并打开
 * 闹钟列表；厂商时钟 App 的兼容性未验证，结果以时钟 App 显示为准。应用不感知用户在
 * 时钟 App 中是保存还是取消。
 *
 * 启动失败（无时钟 App / 系统限制）返回 false，由界面提示，不崩溃。
 */
object SystemAlarmLauncher {
    private const val TAG = "SystemAlarmLauncher"

    fun buildIntent(spec: SystemAlarm.Spec): Intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
        putExtra(AlarmClock.EXTRA_HOUR, spec.hour)
        putExtra(AlarmClock.EXTRA_MINUTES, spec.minutes)
        putExtra(AlarmClock.EXTRA_MESSAGE, spec.message)
        putExtra(AlarmClock.EXTRA_DAYS, ArrayList(spec.days))
        putExtra(AlarmClock.EXTRA_SKIP_UI, false)
    }

    /** 尝试打开系统时钟；成功返回 true，失败返回 false。 */
    fun launch(context: Context, spec: SystemAlarm.Spec): Boolean = try {
        val intent = buildIntent(spec)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        true
    } catch (t: Throwable) {
        Log.w(TAG, "open system clock failed", t)
        false
    }
}
