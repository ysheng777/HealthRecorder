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
     * 构造系统闹钟参数；时间非法、未选择重复星期或星期集合全部非法时返回 null
     * （不写入系统时钟）。星期集合中的非法值（如 0、8、99）被忽略，至少保留一个
     * 合法星期（1=周一…7=周日）才会构造。
     * 不校验提醒名称长度（时钟 App 标签可截断）；名称为空时使用 [DEFAULT_MESSAGE]。
     */
    fun buildSpec(name: String, time: String, weekdays: Set<Int>): Spec? {
        val parsed = ReminderTime.parseTime(time) ?: return null
        val days = calendarDays(weekdays)
        if (days.isEmpty()) return null
        return Spec(
            hour = parsed.hour,
            minutes = parsed.minute,
            message = messageFor(name),
            days = days,
        )
    }
}

/**
 * 「写入手机闹钟」界面文案（纯逻辑，便于单元测试）。
 *
 * 应用内通知只对已保存且启用的提醒按调度发送；停用提醒与未保存草稿不会收到应用内通知。
 * 因此弹窗限制说明与编辑页区块说明必须按 `saved` / `enabled` 分三态，不能对停用提醒
 * 或未保存草稿承诺「应用内仍会照常通知」：
 * - 已保存且启用：说明会通知，并保留受通知权限与系统设置影响的限制；
 * - 已保存但停用：明确不会通知，且写入系统闹钟不会启用应用内提醒；
 * - 未保存草稿：明确写入不会保存本提醒，保存后才会按设置通知。
 *
 * 时间/重复/标签写入结果与是否自动保存均由时钟 App 决定，文案统一保留「写入结果以
 * 时钟 App 显示为准」「部分时钟 App 会自动写入，部分需确认保存」与不自动同步的限制。
 */
object SystemAlarmCopy {
    const val NOTE_SAVED_ENABLED: String =
        "应用内提醒仍会照常通知（受通知权限与系统设置影响）；"
    const val NOTE_SAVED_DISABLED: String =
        "该提醒已停用，应用内不会通知；写入系统闹钟不会启用应用内提醒；"
    const val NOTE_UNSAVED: String =
        "写入不会保存本提醒；保存后应用内才会按设置通知；"

    private const val DIALOG_PREFIX = "说明："
    private const val DIALOG_SUFFIX =
        "写入的系统闹钟由时钟 App 管理，之后修改或删除本应用提醒不会自动同步；" +
            "部分手机的时钟 App 可能不支持预填重复星期，请在时钟 App 中核对。"
    private const val EDIT_PREFIX =
        "可把本提醒写入手机系统时钟，到点由时钟 App 响铃。" +
            "写入结果以时钟 App 显示为准（部分时钟 App 会自动写入，部分需确认保存）；"
    private const val EDIT_SUFFIX = "修改或删除提醒不会自动同步系统闹钟。"

    /**
     * 当前状态对应的应用内通知说明。
     *
     * `!saved` 优先于 `enabled`：未保存草稿无论开关如何都尚未生效，统一说明保存后才会
     * 按设置通知；已保存提醒在草稿中关闭启用也按停用文案（不承诺通知）。
     */
    fun statusNote(saved: Boolean, enabled: Boolean): String = when {
        !saved -> NOTE_UNSAVED
        !enabled -> NOTE_SAVED_DISABLED
        else -> NOTE_SAVED_ENABLED
    }

    /** 弹窗「限制说明」全文：保留说明前缀、时钟管理/不自动同步/重复星期核对限制，中间按状态插入通知说明。 */
    fun dialogLimitation(saved: Boolean, enabled: Boolean): String =
        DIALOG_PREFIX + statusNote(saved, enabled) + DIALOG_SUFFIX

    /** 编辑页「手机闹钟」区块说明全文：引导 + 写入结果以时钟 App 为准 + 状态说明 + 不自动同步限制。 */
    fun editSectionDescription(saved: Boolean, enabled: Boolean): String =
        EDIT_PREFIX + statusNote(saved, enabled) + EDIT_SUFFIX
}
