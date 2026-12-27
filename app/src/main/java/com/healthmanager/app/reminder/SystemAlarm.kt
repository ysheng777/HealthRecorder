package com.healthmanager.app.reminder

import java.util.Calendar

/**
 * 「写入手机闹钟」纯逻辑（PRD v1.3.1 增补）：把本应用提醒的时间、重复星期与名称
 * 映射为系统时钟 App 的 `AlarmClock.ACTION_SET_ALARM` 参数。
 *
 * - 仅做一次性映射，不读写应用数据库，也不修改应用内提醒；
 * - 系统闹钟由手机时钟 App 管理，应用内修改/删除提醒不会自动同步；
 * - 重复星期：应用内 1=周一…7=周日，系统时钟 `AlarmClock.EXTRA_DAYS` 使用
 *   `Calendar.MONDAY`…`Calendar.SUNDAY` 常量；是否支持预填重复星期取决于厂商时钟 App。
 */
object SystemAlarm {
    const val DEFAULT_MESSAGE: String = "健康管理提醒"
    const val MESSAGE_PREFIX: String = "健康管理："

    /** 传给系统时钟 App 的闹钟参数。 */
    data class Spec(
        val hour: Int,
        val minutes: Int,
        val message: String,
        /** `Calendar` 星期常量列表，按周一…周日顺序；空表示未指定。 */
        val days: List<Int>,
    )

    /** 时钟闹钟标签：优先使用提醒名称；名称为空时使用默认文案。 */
    fun messageFor(name: String): String {
        val clean = name.trim()
        return if (clean.isEmpty()) DEFAULT_MESSAGE else MESSAGE_PREFIX + clean
    }

    /**
     * 应用内星期（1=周一…7=周日）→ `Calendar` 常量（周一=2…周六=7、周日=1）。
     * 仅输出被选中的星期，保持周一到周日的顺序。
     */
    fun calendarDays(isoWeekdays: Set<Int>): List<Int> {
        val mapping = listOf(
            1 to Calendar.MONDAY,
            2 to Calendar.TUESDAY,
            3 to Calendar.WEDNESDAY,
            4 to Calendar.THURSDAY,
            5 to Calendar.FRIDAY,
            6 to Calendar.SATURDAY,
            7 to Calendar.SUNDAY,
        )
        return mapping.filter { (iso, _) -> iso in isoWeekdays }.map { it.second }
    }

    /**
     * 构造系统闹钟参数；时间非法或未选择重复星期时返回 null（不写入系统时钟）。
     * 不校验提醒名称长度（时钟 App 标签可截断）；名称为空时使用 [DEFAULT_MESSAGE]。
     */
    fun buildSpec(name: String, time: String, weekdays: Set<Int>): Spec? {
        val parsed = ReminderTime.parseTime(time) ?: return null
        if (weekdays.isEmpty()) return null
        return Spec(
            hour = parsed.hour,
            minutes = parsed.minute,
            message = messageFor(name),
            days = calendarDays(weekdays),
        )
    }
}
