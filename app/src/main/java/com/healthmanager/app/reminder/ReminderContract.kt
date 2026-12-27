package com.healthmanager.app.reminder

/**
 * 本地提醒模块的公共契约：通知渠道、通知/请求码、Intent extra、跳转路由与通知文案规则。
 *
 * 除 [ReminderTime] 外，本包中的类都只依赖 Android 框架与工程内已有的 Room 实体/DAO；
 * 不修改 Manifest（接收器由 Manifest 声明为 `.reminder.ReminderReceiver` 与
 * `.reminder.RescheduleReceiver`）。
 */

/**
 * MainActivity 读取的导航路由 extra 键（与 [ReminderContract.EXTRA_ROUTE] 完全等值）。
 *
 * 同时提供顶层常量与对象成员两个入口，方便调用方按 `import ...reminder.EXTRA_ROUTE`
 * 或 `ReminderContract.EXTRA_ROUTE` 任一方式引用。
 */
const val EXTRA_ROUTE: String = "com.healthmanager.app.extra.ROUTE"

object ReminderContract {
    /** MainActivity 读取的导航路由 extra 键（值同顶层 [EXTRA_ROUTE]）。 */
    const val EXTRA_ROUTE: String = "com.healthmanager.app.extra.ROUTE"

    // ---- 通知渠道（PRD 5.6.3 / 10.4.3） ----
    /** 提醒通知渠道 id。 */
    const val CHANNEL_ID: String = "health_reminders"

    /** 通知渠道展示名称。 */
    const val CHANNEL_NAME: String = "健康提醒"

    /** 通知渠道说明。 */
    const val CHANNEL_DESCRIPTION: String = "健康管理的本地提醒通知"

    // ---- Intent action / extra ----
    /** 调度器发给 [ReminderReceiver] 的 action；每次触发携带提醒 id 与时间点下标。 */
    const val ACTION_REMINDER: String = "com.healthmanager.app.action.REMINDER"

    /** 通知点击/「去记录」按钮启动 MainActivity 时使用的 action。 */
    const val ACTION_OPEN_REMINDER: String = "com.healthmanager.app.action.OPEN_REMINDER"

    /** 提醒 id（String）。 */
    const val EXTRA_REMINDER_ID: String = "com.healthmanager.app.extra.REMINDER_ID"

    /** 提醒时间点下标（Int，对应 timesJson 数组下标）。 */
    const val EXTRA_TIME_INDEX: String = "com.healthmanager.app.extra.TIME_INDEX"

    /** 本次 alarm 计划触发时刻（Long，epoch millis），仅用于调试/校验。 */
    const val EXTRA_SCHEDULED_AT: String = "com.healthmanager.app.extra.SCHEDULED_AT"

    // ---- 路由（MainActivity 读取 EXTRA_ROUTE 后导航） ----
    /** 记录首页。 */
    const val ROUTE_HOME: String = "home"

    /** 表单「新增记录」页路由前缀，完整值为 `record-edit/{formId}`。 */
    const val ROUTE_RECORD_EDIT_PREFIX: String = "record-edit/"

    /** 表单详情页路由前缀，完整值为 `form/{formId}`。 */
    const val ROUTE_FORM_PREFIX: String = "form/"

    /** 通知操作按钮文案。 */
    const val NOTIFICATION_ACTION_LABEL: String = "去记录"

    /** 未关联有效表单时的通知正文。 */
    const val NOTIFICATION_BODY_FALLBACK: String = "到时间记录健康数据了"

    /** 构造「新增记录」路由：`record-edit/{formId}`。 */
    fun routeRecordEdit(formId: String): String = ROUTE_RECORD_EDIT_PREFIX + formId

    /** 构造表单详情路由：`form/{formId}`。 */
    fun routeForm(formId: String): String = ROUTE_FORM_PREFIX + formId

    /**
     * 按 PRD 5.6.3 计算通知点击后的跳转路由（纯函数，便于单测）：
     * - 未关联表单（[formId] 为空）或关联表单已不存在（[formExists] = false）→ [ROUTE_HOME]；
     * - 关联表单存在且至少有一个非记录时间键（[hasNonTimeKey] = true）→ `record-edit/{formId}`；
     * - 关联表单存在但没有非记录时间键 → `form/{formId}`。
     *
     * “非记录时间键”由调用方按 `keys.any { it.id != form.timeKeyId }` 判断
     * （记录时间键由 `FormEntity.timeKeyId` 指定，其余键——含普通日期时间键——都可用于录入）。
     */
    fun routeFor(formId: String?, formExists: Boolean, hasNonTimeKey: Boolean): String = when {
        formId.isNullOrBlank() || !formExists -> ROUTE_HOME
        hasNonTimeKey -> routeRecordEdit(formId)
        else -> routeForm(formId)
    }

    /**
     * 按 PRD 5.6.3 计算通知正文：
     * 关联有效表单 → 「到时间记录『{formName}』了」；否则 → 「到时间记录健康数据了」。
     */
    fun bodyFor(formName: String?): String {
        val name = formName?.trim().orEmpty()
        return if (name.isEmpty()) NOTIFICATION_BODY_FALLBACK else "到时间记录『$name』了"
    }

    // ---- 稳定通知 ID / 请求码 ----
    /**
     * 某个提醒某个时间点对应的 alarm PendingIntent 请求码。
     *
     * 仅由 (reminderId, timeIndex) 决定，跨进程/重启稳定；同一提醒同一时间点重排时复用同一
     * 请求码，从而 `FLAG_UPDATE_CURRENT` 替换旧 alarm 而不是叠加重复 alarm。
     */
    fun alarmRequestCode(reminderId: String, timeIndex: Int): Int =
        stableCode("alarm", reminderId, timeIndex)

    /** 通知点击（正文）PendingIntent 请求码；每个提醒的每个时间点唯一。 */
    fun contentRequestCode(reminderId: String, timeIndex: Int): Int =
        stableCode("open-content", reminderId, timeIndex)

    /** 「去记录」操作按钮 PendingIntent 请求码；每个提醒的每个时间点唯一。 */
    fun actionRequestCode(reminderId: String, timeIndex: Int): Int =
        stableCode("open-action", reminderId, timeIndex)

    /**
     * 通知 ID：同一提醒同一时间点稳定复用（重复触发替换旧通知，不堆叠），
     * 不同提醒/不同时间点相互独立（PRD 5.6.3：同一分钟触发的多条提醒各自显示独立通知）。
     */
    fun notificationId(reminderId: String, timeIndex: Int): Int =
        stableCode("notification", reminderId, timeIndex)

    /**
     * 对 `"$scope|$reminderId|$timeIndex"` 做 FNV-1a 32 位哈希 + 末尾混淆，取非负 31 位。
     *
     * 不用 `String.hashCode()` 直接截断，分布更均匀；结果只依赖入参，跨版本/跨进程稳定。
     */
    private fun stableCode(scope: String, reminderId: String, timeIndex: Int): Int {
        val input = "$scope|$reminderId|$timeIndex"
        var hash = 0x811C9DC5.toInt()
        for (byte in input.toByteArray(Charsets.UTF_8)) {
            hash = hash xor (byte.toInt() and 0xFF)
            hash *= 0x01000193
        }
        hash = hash xor (hash ushr 16)
        hash *= 0x85EBCA6B.toInt()
        hash = hash xor (hash ushr 13)
        hash *= 0xC2B2AE35.toInt()
        hash = hash xor (hash ushr 16)
        return hash and 0x7FFFFFFF
    }
}
