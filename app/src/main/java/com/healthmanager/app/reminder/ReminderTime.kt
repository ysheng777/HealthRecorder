package com.healthmanager.app.reminder

import com.healthmanager.app.data.db.ReminderEntity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/**
 * 提醒触发时间的纯 Kotlin 计算（不依赖 Android 框架，可在 JVM 单元测试中直接验证）。
 *
 * 规则（PRD 5.6.3 / 7.7 / 10.4.3）：
 * - 每个提醒包含 1–6 个本地时间点 `HH:mm` 与非空的重复星期集合（1=周一 … 7=周日）；
 * - 对每个时间点：若“今天”是被选中的星期且今天的该时刻晚于 [now]，则取今天；
 *   否则向后寻找最近的选中星期（最多跨 7 天），构造该日的本地时间；
 * - 本地时间通过 [ZonedDateTime] 按 [now] 所在时区解释：夏令时缺失的本地时间按系统
 *   规则顺延（如 02:30 → 03:30），重叠的本地时间取较早的偏移、只触发一次；
 * - 所有时间点各自独立计算；[nextTriggerAt] 取其中最早的触发瞬间；
 * - 非法时间点（格式错误/越界）被跳过，不影响同一提醒的其他时间点；
 * - 没有选中星期、没有时间点、或全部时间点非法时返回空/null。
 *
 * `timesJson` / `weekdaysJson` 约定为 JSON 数组字符串，如 `["08:00","20:00"]`、
 * `[1,2,3,4,5,6,7]`（UI/仓库写入数据库时使用 [encodeTimes] / [encodeWeekdays] 即可）；
 * 解析同时容忍空白与逗号分隔的宽松写法。
 */
object ReminderTime {
    /** 某个提醒的某个时间点的下一次触发。 */
    data class NextTrigger(
        /** 该时间点在提醒时间列表中的下标（t[0] → 0）；调度/通知的稳定 ID 与之一一对应。 */
        val timeIndex: Int,
        /** 规范化后的时间点（`HH:mm`）。 */
        val time: String,
        /** 触发瞬间（epoch millis，UTC）。 */
        val triggerAtMillis: Long,
        /** 触发瞬间在 [now] 所在时区下的本地时间表示。 */
        val triggerAt: ZonedDateTime,
    )

    private const val HOURS_PER_DAY = 24
    private const val DAYS_PER_WEEK = 7
    private val TIME_PATTERN = Regex("""^(\d{1,2}):(\d{2})$""")
    private val WEEKDAY_LABELS = arrayOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

    // ---------------------------------------------------------------------
    // 时间点解析/格式化
    // ---------------------------------------------------------------------

    /**
     * 解析 `HH:mm`（24 小时制）为 [LocalTime]；容忍一位小时（如 `8:05`）与首尾空白，
     * 非法输入返回 null。秒与小数秒不被接受（提醒时间以分钟为精度）。
     */
    fun parseTime(raw: String): LocalTime? {
        val match = TIME_PATTERN.matchEntire(raw.trim()) ?: return null
        val hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: return null
        if (hour !in 0 until HOURS_PER_DAY || minute !in 0..59) return null
        return LocalTime.of(hour, minute)
    }

    /** 将 [LocalTime] 格式化为两位的 `HH:mm`。 */
    fun formatTime(time: LocalTime): String = pad2(time.hour) + ":" + pad2(time.minute)

    /** 解析并规范化时间点；非法返回 null。 */
    fun normalizeTime(raw: String): String? = parseTime(raw)?.let(::formatTime)

    // ---------------------------------------------------------------------
    // 核心：下一次触发
    // ---------------------------------------------------------------------

    /**
     * 计算 [times] 中每个时间点的下一次触发（按原列表顺序返回，保留各时间点的原始下标）。
     *
     * 纯函数：[now] 的时区决定“今天/本地时间”的解释；不读取系统时钟、不检查提醒的
     * `enabled` 状态（由调用方过滤）。
     *
     * @param times 本地时间点列表（`HH:mm`）；非法项被跳过。
     * @param weekdays 重复星期集合（1=周一 … 7=周日）；空集合返回空列表。
     * @param now 计算基准时刻（含时区）。
     */
    fun nextTriggers(times: List<String>, weekdays: Set<Int>, now: ZonedDateTime): List<NextTrigger> {
        val selectedDays = weekdays.filter { it in 1..7 }.toSet()
        if (selectedDays.isEmpty() || times.isEmpty()) return emptyList()
        return times.mapIndexedNotNull { index, raw ->
            val time = parseTime(raw) ?: return@mapIndexedNotNull null
            val triggerAt = nextTriggerFor(time, selectedDays, now) ?: return@mapIndexedNotNull null
            NextTrigger(
                timeIndex = index,
                time = formatTime(time),
                triggerAtMillis = triggerAt.toInstant().toEpochMilli(),
                triggerAt = triggerAt,
            )
        }
    }

    /**
     * 所有时间点中最早的下一次触发（epoch millis）；无有效触发时返回 null。
     *
     * 注意：底层重载不检查 `enabled`；[ReminderEntity] 重载会先判断 `enabled`。
     */
    fun nextTriggerAt(times: List<String>, weekdays: Set<Int>, now: ZonedDateTime): Long? =
        nextTriggers(times, weekdays, now).minOfOrNull { it.triggerAtMillis }

    /**
     * JSON 字段版本：[timesJson] 形如 `["08:00","20:00"]`，[weekdaysJson] 形如 `[1,2,3]`。
     * 不检查提醒的 `enabled` 状态（JSON 中不包含该信息）。
     */
    fun nextTriggers(
        timesJson: String,
        weekdaysJson: String,
        now: ZonedDateTime = ZonedDateTime.now(),
    ): List<NextTrigger> = nextTriggers(parseTimesJson(timesJson), parseWeekdaysJson(weekdaysJson), now)

    /** JSON 字段版本的最早下一次触发；不检查 `enabled`。 */
    fun nextTriggerAt(
        timesJson: String,
        weekdaysJson: String,
        now: ZonedDateTime = ZonedDateTime.now(),
    ): Long? = nextTriggerAt(parseTimesJson(timesJson), parseWeekdaysJson(weekdaysJson), now)

    /**
     * 针对 [ReminderEntity] 的便捷重载：**停用（`enabled = false`）的提醒没有“下一次触发”，
     * 返回空列表/null**；启用中的提醒按其 `timesJson`/`weekdaysJson` 计算。
     *
     * 调度器只处理启用中的提醒，UI 排序/展示“下次提醒时间”时只对启用中的提醒调用即可。
     */
    fun nextTriggers(reminder: ReminderEntity, now: ZonedDateTime = ZonedDateTime.now()): List<NextTrigger> {
        if (!reminder.enabled) return emptyList()
        return nextTriggers(parseTimesJson(reminder.timesJson), parseWeekdaysJson(reminder.weekdaysJson), now)
    }

    /** 针对 [ReminderEntity] 的最早下一次触发；停用返回 null（见 [nextTriggers] 说明）。 */
    fun nextTriggerAt(reminder: ReminderEntity, now: ZonedDateTime = ZonedDateTime.now()): Long? =
        nextTriggers(reminder, now).minOfOrNull { it.triggerAtMillis }

    /**
     * 计算单个时间点的下一次触发：从今天起最多向后找 7 天（0..7）：
     * - 今天被选中且今天该时刻晚于 now → 今天；
     * - 否则找到最近的选中星期（若是今天但已过，则取 7 天后的同一星期）；
     * - 每天的候选时刻用 `LocalDate.atTime(time).atZone(zone)` 解释，自动处理夏令时
     *   缺失（顺延）与重叠（取较早偏移）。
     *
     * 用 [ZonedDateTime.toInstant] 比较，避免不同偏移下直接比较本地时间。
     */
    private fun nextTriggerFor(time: LocalTime, selectedDays: Set<Int>, now: ZonedDateTime): ZonedDateTime? {
        val zone: ZoneId = now.zone
        val nowInstant: Instant = now.toInstant()
        val today: LocalDate = now.toLocalDate()
        for (offset in 0..DAYS_PER_WEEK) {
            val date = today.plusDays(offset.toLong())
            if (date.dayOfWeek.value !in selectedDays) continue
            val candidate = date.atTime(time).atZone(zone)
            if (candidate.toInstant().isAfter(nowInstant)) return candidate
        }
        return null
    }

    // ---------------------------------------------------------------------
    // 展示辅助（PRD 7.7 / 5.6.2；均为纯函数，供 UI 复用，可选）
    // ---------------------------------------------------------------------

    /**
     * 把触发瞬间格式化为 PRD 7.7 的“下次提醒”文案（按 [now] 的时区显示）：
     * - 今天 → `今天 HH:mm`
     * - 明天 → `明天 HH:mm`
     * - 未来 7 天内（2–7 天）→ `周X HH:mm`
     * - 更远 → `yyyy-MM-dd HH:mm`
     */
    fun formatNextTrigger(triggerAtMillis: Long, now: ZonedDateTime = ZonedDateTime.now()): String {
        val trigger = Instant.ofEpochMilli(triggerAtMillis).atZone(now.zone)
        val days = ChronoUnit.DAYS.between(now.toLocalDate(), trigger.toLocalDate())
        val time = formatTime(trigger.toLocalTime())
        return when {
            days <= 0L -> "今天 $time"
            days == 1L -> "明天 $time"
            days <= 7L -> "${weekdayLabel(trigger.dayOfWeek.value)} $time"
            else -> "${trigger.year}-${pad2(trigger.monthValue)}-${pad2(trigger.dayOfMonth)} $time"
        }
    }

    /**
     * 重复摘要（PRD 5.6.2）：全部 7 天 →「每天」；周一至周五 →「工作日」；
     * 周六、周日 →「周末」；其他 →「周一、周三、周五」形式；空集合 →「未选择」。
     */
    fun repeatSummary(weekdays: Set<Int>): String {
        val days = weekdays.filter { it in 1..7 }.toSet()
        return when {
            days.isEmpty() -> "未选择"
            days.size == 7 -> "每天"
            days == setOf(1, 2, 3, 4, 5) -> "工作日"
            days == setOf(6, 7) -> "周末"
            else -> days.sorted().joinToString("、") { weekdayLabel(it) }
        }
    }

    /** 最早的时间点（`HH:mm`）；无有效时间点返回 null。用于停用提醒的「最早时间」展示。 */
    fun earliestTime(times: List<String>): String? =
        times.mapNotNull { parseTime(it) }.minOrNull()?.let(::formatTime)

    /** 最早的时间点（`HH:mm`），读取提醒的 `timesJson`；无有效时间点返回 null。 */
    fun earliestTime(reminder: ReminderEntity): String? = earliestTime(parseTimesJson(reminder.timesJson))

    /** 1=周一 … 7=周日 的中文短标签；非法值原样返回。 */
    fun weekdayLabel(dayValue: Int): String =
        WEEKDAY_LABELS.getOrNull(dayValue - 1) ?: dayValue.toString()

    /** 星期枚举转 1..7 的编号（周一=1，周日=7）。 */
    fun weekdayNumber(dayOfWeek: DayOfWeek): Int = dayOfWeek.value

    // ---------------------------------------------------------------------
    // JSON 编解码（timesJson / weekdaysJson）
    // ---------------------------------------------------------------------

    /** 解析 `timesJson` 为规范化后的 `HH:mm` 列表；非法项被丢弃，保持原顺序。 */
    fun parseTimesJson(timesJson: String): List<String> =
        parseStringArray(timesJson).mapNotNull { normalizeTime(it) }

    /** 解析 `weekdaysJson` 为 1..7 的集合；范围外/非法项被丢弃。 */
    fun parseWeekdaysJson(weekdaysJson: String): Set<Int> {
        val trimmed = weekdaysJson.trim()
        if (trimmed.isEmpty()) return emptySet()
        val parsed: List<Int>? = runCatching {
            val element = Json.parseToJsonElement(trimmed)
            (element as? JsonArray)?.mapNotNull { item ->
                val primitive = item as? JsonPrimitive ?: return@mapNotNull null
                primitive.intOrNull ?: primitive.contentOrNull?.trim()?.toIntOrNull()
            }
        }.getOrNull()
        val values = parsed ?: trimmed.trim('[', ']')
            .split(',', ';', ' ', '\n', '\r', '\t')
            .mapNotNull { it.trim().trim('"', '\'').toIntOrNull() }
        return values.filter { it in 1..7 }.toSet()
    }

    /** 编码时间点列表为 `timesJson`（如 `["08:00","20:00"]`）。 */
    fun encodeTimes(times: List<String>): String =
        JsonArray(times.map { JsonPrimitive(it) }).toString()

    /** 编码星期集合为 `weekdaysJson`（升序的 `[1,2,3]`）。 */
    fun encodeWeekdays(weekdays: Set<Int>): String =
        JsonArray(weekdays.filter { it in 1..7 }.sorted().map { JsonPrimitive(it) }).toString()

    /**
     * 读取 JSON 字符串数组；解析失败时降级为逗号/空白/分号分隔的宽松解析，
     * 使历史/手工写入的 `"08:00,20:00"` 格式也能工作。
     */
    private fun parseStringArray(raw: String): List<String> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return emptyList()
        val parsed: List<String>? = runCatching {
            val element = Json.parseToJsonElement(trimmed)
            (element as? JsonArray)?.mapNotNull { item ->
                (item as? JsonPrimitive)?.contentOrNull
            }
        }.getOrNull()
        if (parsed != null) return parsed
        return trimmed.trim('[', ']')
            .split(',', ';', ' ', '\n', '\r', '\t')
            .map { it.trim().trim('"', '\'') }
            .filter { it.isNotEmpty() }
    }

    private fun pad2(value: Int): String = value.toString().padStart(2, '0')
}
