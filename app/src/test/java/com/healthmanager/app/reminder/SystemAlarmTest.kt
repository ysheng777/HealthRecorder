package com.healthmanager.app.reminder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Calendar

/** PRD v1.3.1：写入手机闹钟的参数映射与边界。 */
class SystemAlarmTest {
    @Test
    fun weekdayMappingUsesCalendarConstantsInMondayToSundayOrder() {
        assertEquals(
            listOf(
                Calendar.MONDAY,
                Calendar.TUESDAY,
                Calendar.WEDNESDAY,
                Calendar.THURSDAY,
                Calendar.FRIDAY,
                Calendar.SATURDAY,
                Calendar.SUNDAY,
            ),
            SystemAlarm.calendarDays(setOf(1, 2, 3, 4, 5, 6, 7)),
        )
        assertEquals(listOf(Calendar.MONDAY, Calendar.WEDNESDAY, Calendar.SUNDAY), SystemAlarm.calendarDays(setOf(7, 3, 1)))
        assertEquals(emptyList<Int>(), SystemAlarm.calendarDays(emptySet()))
        assertEquals(emptyList<Int>(), SystemAlarm.calendarDays(setOf(0, 8, 99)))
    }

    @Test
    fun buildSpecMapsTimeNameAndDays() {
        val spec = SystemAlarm.buildSpec(
            name = " 早晚降压药 ",
            time = "8:05",
            weekdays = setOf(1, 3, 5),
        )
        assertEquals(8, spec!!.hour)
        assertEquals(5, spec.minutes)
        assertEquals("健康管理：早晚降压药", spec.message)
        assertEquals(listOf(Calendar.MONDAY, Calendar.WEDNESDAY, Calendar.FRIDAY), spec.days)
    }

    @Test
    fun buildSpecRejectsInvalidTimeOrEmptyWeekdays() {
        assertNull(SystemAlarm.buildSpec("A", "24:00", setOf(1)))
        assertNull(SystemAlarm.buildSpec("A", "08:60", setOf(1)))
        assertNull(SystemAlarm.buildSpec("A", "8:5", setOf(1)))
        assertNull(SystemAlarm.buildSpec("A", "", setOf(1)))
        assertNull(SystemAlarm.buildSpec("A", "08:00", emptySet()))
    }

    @Test
    fun messageForFallsBackWhenNameBlank() {
        assertEquals("健康管理提醒", SystemAlarm.messageFor(""))
        assertEquals("健康管理提醒", SystemAlarm.messageFor("   "))
        assertEquals("健康管理：午餐提醒", SystemAlarm.messageFor("午餐提醒"))
        assertEquals("健康管理：A", SystemAlarm.messageFor(" A "))
    }
}
