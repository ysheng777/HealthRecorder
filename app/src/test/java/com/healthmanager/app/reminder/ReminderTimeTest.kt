package com.healthmanager.app.reminder

import com.healthmanager.app.data.db.ReminderEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

/**
 * [ReminderTime] 纯函数单元测试（JVM，不依赖 Android 框架）。
 *
 * 覆盖：当天未到、当天已过、整点边界、跨天、跨周、单日/全部星期、多时间点取最早、
 * 23:59、跨月、跨年、无星期、空/非法时间、星期编号映射、时区、夏令时（Europe/Berlin
 * 春季缺失与秋季重叠）、实体重载（enabled/JSON 字段）、格式化/重复摘要/编码辅助。
 *
 * 参考日历：2026-12-26 为周六，2026-12-27 周日，2026-12-28 周一，2026-12-30 周三，
 * 2027-01-02 周六，2027-01-04 周一，2027-01-05 周二。
 */
class ReminderTimeTest {
    private val shanghai: ZoneId = ZoneId.of("Asia/Shanghai")
    private val berlin: ZoneId = ZoneId.of("Europe/Berlin")
    private val allDays: Set<Int> = setOf(1, 2, 3, 4, 5, 6, 7)

    private fun at(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        second: Int = 0,
        zone: ZoneId = shanghai,
    ): ZonedDateTime = ZonedDateTime.of(year, month, day, hour, minute, second, 0, zone)

    private fun millisOf(zdt: ZonedDateTime): Long = zdt.toInstant().toEpochMilli()

    /** 把触发毫秒值转成指定时区的 [ZonedDateTime]；为 null 时让测试失败。 */
    private fun zonedOf(triggerMillis: Long?, zone: ZoneId = shanghai): ZonedDateTime =
        Instant.ofEpochMilli(requireNotNull(triggerMillis) { "expected a non-null trigger" })
            .atZone(zone)

    /** 把触发毫秒值转成指定时区的本地时间；为 null 时让测试失败。 */
    private fun localOf(triggerMillis: Long?, zone: ZoneId = shanghai): LocalDateTime =
        zonedOf(triggerMillis, zone).toLocalDateTime()

    private fun reminder(
        id: String = "rem-1",
        name: String = "提醒",
        times: String = """["08:00"]""",
        weekdays: String = "[1,2,3,4,5,6,7]",
        enabled: Boolean = true,
    ): ReminderEntity = ReminderEntity(
        id = id,
        name = name,
        formId = null,
        timesJson = times,
        weekdaysJson = weekdays,
        enabled = enabled,
        createdAt = 0L,
        updatedAt = 0L,
    )

    // ---------------------------------------------------------------------
    // 当天 / 跨天
    // ---------------------------------------------------------------------

    @Test
    fun todayNotYet_returnsToday() {
        val now = at(2026, 12, 26, 7, 0)
        val trigger = ReminderTime.nextTriggerAt(listOf("08:00"), allDays, now)
        assertEquals(millisOf(at(2026, 12, 26, 8, 0)), trigger)
    }

    @Test
    fun todayAlreadyPassed_returnsNextDay() {
        val now = at(2026, 12, 26, 9, 0)
        val trigger = ReminderTime.nextTriggerAt(listOf("08:00"), allDays, now)
        assertEquals(millisOf(at(2026, 12, 27, 8, 0)), trigger)
    }

    @Test
    fun exactTriggerTime_isTreatedAsPassed_butOneSecondBeforeIsToday() {
        val times = listOf("08:00")
        // 07:59:59 仍未到 08:00 → 今天
        assertEquals(
            millisOf(at(2026, 12, 26, 8, 0)),
            ReminderTime.nextTriggerAt(times, allDays, at(2026, 12, 26, 7, 59, 59)),
        )
        // 恰好 08:00:00（如闹钟触发后重排）视为已过 → 下一次
        assertEquals(
            millisOf(at(2026, 12, 27, 8, 0)),
            ReminderTime.nextTriggerAt(times, allDays, at(2026, 12, 26, 8, 0)),
        )
        // 08:00:00.001 同样已过
        assertEquals(
            millisOf(at(2026, 12, 27, 8, 0)),
            ReminderTime.nextTriggerAt(times, allDays, at(2026, 12, 26, 8, 0, second = 1)),
        )
    }

    @Test
    fun allWeekdays_eveningRollsToTomorrow() {
        val now = at(2026, 12, 26, 21, 0) // 周六晚
        val trigger = ReminderTime.nextTriggerAt(listOf("08:00"), allDays, now)
        assertEquals(millisOf(at(2026, 12, 27, 8, 0)), trigger) // 周日
    }

    @Test
    fun crossMonth_rollsToFirstDayOfNextMonth() {
        val now = at(2026, 1, 31, 23, 50)
        val trigger = ReminderTime.nextTriggerAt(listOf("00:10"), allDays, now)
        assertEquals(millisOf(at(2026, 2, 1, 0, 10)), trigger)
    }

    @Test
    fun crossYear_rollsToNextYear() {
        val now = at(2026, 12, 31, 23, 30)
        val trigger = ReminderTime.nextTriggerAt(listOf("00:30"), allDays, now)
        assertEquals(millisOf(at(2027, 1, 1, 0, 30)), trigger)
    }

    // ---------------------------------------------------------------------
    // 星期选择：跨周 / 单日 / 全部星期 / 编号映射
    // ---------------------------------------------------------------------

    @Test
    fun crossWeek_singleWeekday_returnsNextMonday() {
        val now = at(2026, 12, 26, 10, 0) // 周六
        val trigger = ReminderTime.nextTriggerAt(listOf("08:00"), setOf(1), now)
        assertEquals(millisOf(at(2026, 12, 28, 8, 0)), trigger) // 周一
        assertEquals(LocalDateTime.of(2026, 12, 28, 8, 0), localOf(trigger))
    }

    @Test
    fun singleWeekday_selectedTodayButPassed_rollsToNextWeek() {
        val now = at(2026, 12, 28, 9, 0) // 周一 09:00
        val trigger = ReminderTime.nextTriggerAt(listOf("08:00"), setOf(1), now)
        assertEquals(millisOf(at(2027, 1, 4, 8, 0)), trigger) // 下周一
    }

    @Test
    fun singleWeekday_selectedTodayNotYet_staysToday() {
        val now = at(2026, 12, 30, 7, 0) // 周三 07:00
        val trigger = ReminderTime.nextTriggerAt(listOf("08:00"), setOf(3), now)
        assertEquals(millisOf(at(2026, 12, 30, 8, 0)), trigger)
    }

    @Test
    fun singleWeekday_severalDaysAhead_returnsThatWeekday() {
        val now = at(2026, 12, 26, 10, 0) // 周六
        val trigger = ReminderTime.nextTriggerAt(listOf("09:30"), setOf(3), now) // 周三
        assertEquals(millisOf(at(2026, 12, 30, 9, 30)), trigger)
    }

    @Test
    fun weekdayNumbers_mapMondayToOneAndSundayToSeven() {
        val now = at(2026, 12, 26, 10, 0) // 周六
        assertEquals(
            "7 表示周日（下一次为明天 2026-12-27）",
            millisOf(at(2026, 12, 27, 8, 0)),
            ReminderTime.nextTriggerAt(listOf("08:00"), setOf(7), now),
        )
        assertEquals(
            "6 表示周六（今天 08:00 已过 → 下周六 2027-01-02）",
            millisOf(at(2027, 1, 2, 8, 0)),
            ReminderTime.nextTriggerAt(listOf("08:00"), setOf(6), now),
        )
        assertEquals(
            "5 表示周五（2027-01-01）",
            millisOf(at(2027, 1, 1, 8, 0)),
            ReminderTime.nextTriggerAt(listOf("08:00"), setOf(5), now),
        )
        assertEquals(
            "1 表示周一（2026-12-28）",
            millisOf(at(2026, 12, 28, 8, 0)),
            ReminderTime.nextTriggerAt(listOf("08:00"), setOf(1), now),
        )
    }

    // ---------------------------------------------------------------------
    // 多时间点
    // ---------------------------------------------------------------------

    @Test
    fun multipleTimes_returnsEarliestAndPerTimeTriggers() {
        val now = at(2026, 12, 26, 7, 0)
        val times = listOf("20:00", "08:00", "12:00") // 故意不按时间排序
        val triggers = ReminderTime.nextTriggers(times, allDays, now)

        assertEquals(3, triggers.size)
        assertEquals(listOf(0, 1, 2), triggers.map { it.timeIndex })
        assertEquals(listOf("20:00", "08:00", "12:00"), triggers.map { it.time })
        // 每个时间点各自的下一次触发（保留原始下标）
        assertEquals(millisOf(at(2026, 12, 26, 20, 0)), triggers[0].triggerAtMillis)
        assertEquals(millisOf(at(2026, 12, 26, 8, 0)), triggers[1].triggerAtMillis)
        assertEquals(millisOf(at(2026, 12, 26, 12, 0)), triggers[2].triggerAtMillis)
        // 最早的是 08:00（下标 1）
        assertEquals(millisOf(at(2026, 12, 26, 8, 0)), ReminderTime.nextTriggerAt(times, allDays, now))
    }

    @Test
    fun multipleTimes_somePassed_earliestFutureWins() {
        val now = at(2026, 12, 26, 9, 0)
        val times = listOf("08:00", "20:00")
        val triggers = ReminderTime.nextTriggers(times, allDays, now)

        assertEquals(2, triggers.size)
        assertEquals(millisOf(at(2026, 12, 27, 8, 0)), triggers[0].triggerAtMillis) // 已过 → 明天
        assertEquals(millisOf(at(2026, 12, 26, 20, 0)), triggers[1].triggerAtMillis) // 今天
        assertEquals(millisOf(at(2026, 12, 26, 20, 0)), ReminderTime.nextTriggerAt(times, allDays, now))
    }

    @Test
    fun multipleTimes_allPassed_earliestFallsOnNextDay() {
        val now = at(2026, 12, 26, 21, 0)
        val times = listOf("08:00", "20:00")
        val triggers = ReminderTime.nextTriggers(times, allDays, now)

        assertEquals(2, triggers.size)
        assertEquals(millisOf(at(2026, 12, 27, 8, 0)), triggers[0].triggerAtMillis)
        assertEquals(millisOf(at(2026, 12, 27, 20, 0)), triggers[1].triggerAtMillis)
        assertEquals(millisOf(at(2026, 12, 27, 8, 0)), ReminderTime.nextTriggerAt(times, allDays, now))
    }

    @Test
    fun multipleTimes_withSelectedWeekdays_usesNextSelectedDayForEach() {
        val now = at(2026, 12, 26, 10, 0) // 周六
        val triggers = ReminderTime.nextTriggers(listOf("08:00", "20:00"), setOf(1), now) // 仅周一
        assertEquals(2, triggers.size)
        assertEquals(millisOf(at(2026, 12, 28, 8, 0)), triggers[0].triggerAtMillis)
        assertEquals(millisOf(at(2026, 12, 28, 20, 0)), triggers[1].triggerAtMillis)
        assertEquals(millisOf(at(2026, 12, 28, 8, 0)), ReminderTime.nextTriggerAt(listOf("08:00", "20:00"), setOf(1), now))
    }

    // ---------------------------------------------------------------------
    // 23:59 / 午夜边界
    // ---------------------------------------------------------------------

    @Test
    fun lateNight_2359_todayAndRollOver() {
        val times = listOf("23:59")

        // 23:58 → 今天 23:59
        assertEquals(
            millisOf(at(2026, 12, 26, 23, 59)),
            ReminderTime.nextTriggerAt(times, allDays, at(2026, 12, 26, 23, 58)),
        )
        // 23:59:00 恰好到点 → 视为已过 → 明天 23:59
        assertEquals(
            millisOf(at(2026, 12, 27, 23, 59)),
            ReminderTime.nextTriggerAt(times, allDays, at(2026, 12, 26, 23, 59)),
        )
        // 23:59:30 → 明天 23:59
        assertEquals(
            millisOf(at(2026, 12, 27, 23, 59)),
            ReminderTime.nextTriggerAt(times, allDays, at(2026, 12, 26, 23, 59, second = 30)),
        )
        // 仅周六：周六 23:59:30 已过 → 下周六 2027-01-02 23:59
        assertEquals(
            millisOf(at(2027, 1, 2, 23, 59)),
            ReminderTime.nextTriggerAt(times, setOf(6), at(2026, 12, 26, 23, 59, second = 30)),
        )
    }

    @Test
    fun midnightTime_0000_rollsToNextSelectedDay() {
        val times = listOf("00:00")
        // 周六 10:00，仅周日 → 2026-12-27 00:00（次日）
        assertEquals(
            millisOf(at(2026, 12, 27, 0, 0)),
            ReminderTime.nextTriggerAt(times, setOf(7), at(2026, 12, 26, 10, 0)),
        )
        // 周六 00:00 恰好到点 → 已过 → 下周六 2027-01-02 00:00
        assertEquals(
            millisOf(at(2027, 1, 2, 0, 0)),
            ReminderTime.nextTriggerAt(times, setOf(6), at(2026, 12, 26, 0, 0)),
        )
    }

    // ---------------------------------------------------------------------
    // 空 / 非法输入
    // ---------------------------------------------------------------------

    @Test
    fun noSelectedWeekdays_returnsNull() {
        val now = at(2026, 12, 26, 7, 0)
        assertNull(ReminderTime.nextTriggerAt(listOf("08:00"), emptySet(), now))
        assertTrue(ReminderTime.nextTriggers(listOf("08:00"), emptySet(), now).isEmpty())
        assertNull(ReminderTime.nextTriggerAt(listOf("08:00"), setOf(0, 8, -3), now))
        assertNull(ReminderTime.nextTriggerAt(reminder(weekdays = "[]"), now))
        assertTrue(ReminderTime.nextTriggers(reminder(weekdays = "[]"), now).isEmpty())
    }

    @Test
    fun emptyOrInvalidTimes_returnNullOrEmpty() {
        val now = at(2026, 12, 26, 7, 0)
        assertNull(ReminderTime.nextTriggerAt(emptyList(), allDays, now))
        assertTrue(ReminderTime.nextTriggers(emptyList(), allDays, now).isEmpty())
        assertNull(ReminderTime.nextTriggerAt(listOf("25:00", "08:60", "abc", ""), allDays, now))
        assertNull(ReminderTime.nextTriggerAt(reminder(times = "[]"), now))
        assertNull(ReminderTime.nextTriggerAt(reminder(times = """["24:00"]"""), now))
    }

    @Test
    fun invalidTime_isSkippedAndValidIndexPreserved() {
        val now = at(2026, 12, 26, 7, 0)
        val triggers = ReminderTime.nextTriggers(
            listOf("25:00", "08:00", "not-a-time", "8:05"),
            allDays,
            now,
        )
        assertEquals(2, triggers.size)
        assertEquals(1, triggers[0].timeIndex)
        assertEquals("08:00", triggers[0].time)
        assertEquals(millisOf(at(2026, 12, 26, 8, 0)), triggers[0].triggerAtMillis)
        assertEquals(3, triggers[1].timeIndex)
        assertEquals("08:05", triggers[1].time)
        assertEquals(millisOf(at(2026, 12, 26, 8, 5)), triggers[1].triggerAtMillis)
        assertEquals(millisOf(at(2026, 12, 26, 8, 0)), ReminderTime.nextTriggerAt(listOf("25:00", "08:00", "not-a-time", "8:05"), allDays, now))
    }

    // ---------------------------------------------------------------------
    // 时区与夏令时
    // ---------------------------------------------------------------------

    @Test
    fun sameInstant_differentZone_usesProvidedZone() {
        // 同一瞬间：上海 2026-12-26 07:00（UTC 2026-12-25T23:00Z）＝ 柏林 2026-12-26 00:00 CET
        val instant = Instant.parse("2026-12-25T23:00:00Z")
        val shanghaiNow = instant.atZone(shanghai)
        val berlinNow = instant.atZone(berlin)
        assertEquals(LocalDateTime.of(2026, 12, 26, 7, 0), shanghaiNow.toLocalDateTime())
        assertEquals(LocalDateTime.of(2026, 12, 26, 0, 0), berlinNow.toLocalDateTime())

        // 上海 08:00 = 00:00Z；柏林 08:00 CET = 07:00Z
        val shTrigger = ReminderTime.nextTriggerAt(listOf("08:00"), allDays, shanghaiNow)
        val berlinTrigger = ReminderTime.nextTriggerAt(listOf("08:00"), allDays, berlinNow)
        assertEquals(Instant.parse("2026-12-26T00:00:00Z").toEpochMilli(), shTrigger)
        assertEquals(Instant.parse("2026-12-26T07:00:00Z").toEpochMilli(), berlinTrigger)
        // 上海本地 08:00、柏林本地 08:00
        assertEquals(LocalTime.of(8, 0), localOf(shTrigger, shanghai).toLocalTime())
        assertEquals(LocalTime.of(8, 0), localOf(berlinTrigger, berlin).toLocalTime())
    }

    @Test
    fun dst_springForward_nonexistentLocalTime_shiftsForward() {
        // 欧洲/柏林 2026-03-29 02:00 → 03:00（02:30 不存在，按系统规则顺延到 03:30 CEST）
        val now = at(2026, 3, 29, 1, 0, zone = berlin) // 01:00 CET (+01:00)
        val trigger = ReminderTime.nextTriggerAt(listOf("02:30"), allDays, now)

        // 03:30 CEST (+02:00) == 01:30Z
        assertEquals(Instant.parse("2026-03-29T01:30:00Z").toEpochMilli(), trigger)
        val zoned = zonedOf(trigger, berlin)
        assertEquals(LocalDateTime.of(2026, 3, 29, 3, 30), zoned.toLocalDateTime())
        assertEquals(ZoneOffset.ofHours(2), zoned.offset)
        assertTrue("触发瞬间必须晚于 now", requireNotNull(trigger) > millisOf(now))
    }

    @Test
    fun dst_fallBack_overlapUsesEarlierOffsetAndFiresOnlyOnce() {
        // 欧洲/柏林 2026-10-25 03:00 → 02:00（02:30 出现两次，取较早的 +02:00，只触发一次）
        val beforeOverlap = at(2026, 10, 25, 1, 0, zone = berlin)
        val firstTrigger = ReminderTime.nextTriggerAt(listOf("02:30"), allDays, beforeOverlap)
        assertEquals(Instant.parse("2026-10-25T00:30:00Z").toEpochMilli(), firstTrigger) // 02:30+02:00
        val firstZoned = zonedOf(firstTrigger, berlin)
        assertEquals(LocalDateTime.of(2026, 10, 25, 2, 30), firstZoned.toLocalDateTime())
        assertEquals(ZoneOffset.ofHours(2), firstZoned.offset)

        // 重叠时段内（第一次 02:30 已过、时钟回拨到 02:45+02:00）：不再触发今天的 02:30，顺延到次日
        val afterFirst = at(2026, 10, 25, 2, 45, zone = berlin)
        assertEquals(ZoneOffset.ofHours(2), afterFirst.offset) // 确认取较早偏移
        val nextTrigger = ReminderTime.nextTriggerAt(listOf("02:30"), allDays, afterFirst)
        assertEquals(Instant.parse("2026-10-26T01:30:00Z").toEpochMilli(), nextTrigger) // 次日 02:30+01:00
        val nextZoned = zonedOf(nextTrigger, berlin)
        assertEquals(LocalDateTime.of(2026, 10, 26, 2, 30), nextZoned.toLocalDateTime())
        assertEquals(ZoneOffset.ofHours(1), nextZoned.offset)
        assertTrue(requireNotNull(nextTrigger) > millisOf(afterFirst))
    }

    // ---------------------------------------------------------------------
    // ReminderEntity 重载（JSON 字段 + enabled）
    // ---------------------------------------------------------------------

    @Test
    fun entityOverload_usesJsonFieldsAndEarliestTime() {
        val now = at(2026, 12, 26, 7, 0)
        val entity = reminder(
            id = "rem-entity",
            times = """["20:00", "08:00"]""",
            weekdays = "[1,2,3,4,5,6,7]",
            enabled = true,
        )
        val triggers = ReminderTime.nextTriggers(entity, now)
        assertEquals(2, triggers.size)
        assertEquals(0, triggers[0].timeIndex)
        assertEquals("20:00", triggers[0].time)
        assertEquals(millisOf(at(2026, 12, 26, 20, 0)), triggers[0].triggerAtMillis)
        assertEquals(1, triggers[1].timeIndex)
        assertEquals("08:00", triggers[1].time)
        assertEquals(millisOf(at(2026, 12, 26, 8, 0)), triggers[1].triggerAtMillis)
        assertEquals(millisOf(at(2026, 12, 26, 8, 0)), ReminderTime.nextTriggerAt(entity, now))
    }

    @Test
    fun entityOverload_disabledReminderHasNoNextTrigger() {
        val now = at(2026, 12, 26, 7, 0)
        val disabled = reminder(times = """["08:00"]""", weekdays = "[1,2,3,4,5,6,7]", enabled = false)
        assertNull(ReminderTime.nextTriggerAt(disabled, now))
        assertTrue(ReminderTime.nextTriggers(disabled, now).isEmpty())

        // 底层纯函数不涉及 enabled，仍可计算（调用方自行过滤）
        assertEquals(
            millisOf(at(2026, 12, 26, 8, 0)),
            ReminderTime.nextTriggerAt(listOf("08:00"), allDays, now),
        )
        // 启用后即可得到下一次触发
        assertEquals(
            millisOf(at(2026, 12, 26, 8, 0)),
            ReminderTime.nextTriggerAt(disabled.copy(enabled = true), now),
        )
    }

    // ---------------------------------------------------------------------
    // 解析/格式化/展示辅助
    // ---------------------------------------------------------------------

    @Test
    fun parseTime_andFormatTime_handleValidAndInvalidInput() {
        assertEquals(LocalTime.of(8, 0), ReminderTime.parseTime("08:00"))
        assertEquals(LocalTime.of(23, 59), ReminderTime.parseTime(" 23:59 "))
        assertEquals(LocalTime.of(8, 5), ReminderTime.parseTime("8:05"))
        assertEquals(LocalTime.MIDNIGHT, ReminderTime.parseTime("00:00"))

        assertNull(ReminderTime.parseTime("24:00"))
        assertNull(ReminderTime.parseTime("08:60"))
        assertNull(ReminderTime.parseTime("08:00:00"))
        assertNull(ReminderTime.parseTime("8:5"))
        assertNull(ReminderTime.parseTime(""))
        assertNull(ReminderTime.parseTime("abc"))

        assertEquals("08:05", ReminderTime.formatTime(LocalTime.of(8, 5)))
        assertEquals("00:00", ReminderTime.formatTime(LocalTime.MIDNIGHT))
        assertEquals("23:59", ReminderTime.formatTime(LocalTime.of(23, 59)))
    }

    @Test
    fun formatNextTrigger_followsPrdDisplayRules() {
        val now = at(2026, 12, 26, 10, 0) // 周六 10:00
        assertEquals("今天 20:00", ReminderTime.formatNextTrigger(millisOf(at(2026, 12, 26, 20, 0)), now))
        assertEquals("明天 08:00", ReminderTime.formatNextTrigger(millisOf(at(2026, 12, 27, 8, 0)), now))
        assertEquals("周一 07:30", ReminderTime.formatNextTrigger(millisOf(at(2026, 12, 28, 7, 30)), now))
        // 7 天后仍属“未来 7 天内”→ 周X
        assertEquals("周六 07:30", ReminderTime.formatNextTrigger(millisOf(at(2027, 1, 2, 7, 30)), now))
        // 超过 7 天 → 完整日期
        assertEquals("2027-01-05 07:30", ReminderTime.formatNextTrigger(millisOf(at(2027, 1, 5, 7, 30)), now))
    }

    @Test
    fun repeatSummary_matchesPrdExamples() {
        assertEquals("每天", ReminderTime.repeatSummary(allDays))
        assertEquals("工作日", ReminderTime.repeatSummary(setOf(1, 2, 3, 4, 5)))
        assertEquals("周末", ReminderTime.repeatSummary(setOf(6, 7)))
        assertEquals("周一、周三、周五", ReminderTime.repeatSummary(setOf(1, 3, 5)))
        assertEquals("周二", ReminderTime.repeatSummary(setOf(2)))
        assertEquals("未选择", ReminderTime.repeatSummary(emptySet()))
    }

    @Test
    fun earliestTime_returnsMinimumValidTime() {
        assertEquals("08:00", ReminderTime.earliestTime(listOf("20:00", "08:00", "8:05")))
        assertEquals("00:05", ReminderTime.earliestTime(listOf("23:59", "00:05")))
        assertNull(ReminderTime.earliestTime(emptyList()))
        assertNull(ReminderTime.earliestTime(listOf("bad", "25:00")))
        assertEquals("08:00", ReminderTime.earliestTime(reminder(times = """["20:00", "08:00"]""")))
    }

    @Test
    fun jsonCodec_roundTripsAndParsesLenientInput() {
        assertEquals("""["08:00","20:00"]""", ReminderTime.encodeTimes(listOf("08:00", "20:00")))
        assertEquals("[1,2,3,4,5]", ReminderTime.encodeWeekdays(setOf(5, 3, 1, 2, 4)))
        assertEquals("[]", ReminderTime.encodeTimes(emptyList()))
        assertEquals("[]", ReminderTime.encodeWeekdays(emptySet()))

        assertEquals(listOf("08:00", "20:00"), ReminderTime.parseTimesJson("""["08:00", "20:00"]"""))
        assertEquals(listOf("08:00", "20:00"), ReminderTime.parseTimesJson(ReminderTime.encodeTimes(listOf("08:00", "20:00"))))
        assertEquals(listOf("08:00", "20:00"), ReminderTime.parseTimesJson("08:00,20:00"))
        assertEquals(listOf("08:00"), ReminderTime.parseTimesJson("""["25:00", "08:00", "bad"]"""))
        assertTrue(ReminderTime.parseTimesJson("").isEmpty())
        assertTrue(ReminderTime.parseTimesJson("[]").isEmpty())

        assertEquals(setOf(1, 3, 7), ReminderTime.parseWeekdaysJson("[1, 3, 7]"))
        assertEquals(setOf(1, 2, 3), ReminderTime.parseWeekdaysJson("1,2,3"))
        assertEquals(setOf(1, 2), ReminderTime.parseWeekdaysJson("[1,2,2,0,8]"))
        assertEquals(setOf(1, 2, 3, 4, 5, 6, 7), ReminderTime.parseWeekdaysJson(ReminderTime.encodeWeekdays(allDays)))
        assertTrue(ReminderTime.parseWeekdaysJson("").isEmpty())
        assertTrue(ReminderTime.parseWeekdaysJson("  ").isEmpty())
        assertTrue(ReminderTime.parseWeekdaysJson("[]").isEmpty())
    }
}
