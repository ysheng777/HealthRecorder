package com.healthmanager.app.reminder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** PRD v1.3.1：写入手机闹钟的参数映射、边界与三态界面文案。 */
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
    fun buildSpecRejectsWeekdaysWhenAllInvalid() {
        assertNull(SystemAlarm.buildSpec("A", "08:00", setOf(0, 8, 99)))
        assertNull(SystemAlarm.buildSpec("A", "08:00", setOf(0)))
    }

    @Test
    fun buildSpecKeepsOnlyValidWeekdaysWhenMixed() {
        val mondayOnly = SystemAlarm.buildSpec("A", "08:00", setOf(0, 1))
        assertEquals(listOf(Calendar.MONDAY), mondayOnly!!.days)

        val sundayOnly = SystemAlarm.buildSpec("A", "08:00", setOf(7, 0, 8, 99))
        assertEquals(listOf(Calendar.SUNDAY), sundayOnly!!.days)
    }

    @Test
    fun messageForFallsBackWhenNameBlank() {
        assertEquals("健康管理提醒", SystemAlarm.messageFor(""))
        assertEquals("健康管理提醒", SystemAlarm.messageFor("   "))
        assertEquals("健康管理：午餐提醒", SystemAlarm.messageFor("午餐提醒"))
        assertEquals("健康管理：A", SystemAlarm.messageFor(" A "))
    }

    @Test
    fun copyForSavedEnabledReminderKeepsNotificationNoteWithCaveat() {
        assertEquals(
            "说明：应用内提醒仍会照常通知（受通知权限与系统设置影响）；" +
                "写入的系统闹钟由时钟 App 管理，之后修改或删除本应用提醒不会自动同步；" +
                "部分手机的时钟 App 可能不支持预填重复星期，请在时钟 App 中核对。",
            SystemAlarmCopy.dialogLimitation(saved = true, enabled = true),
        )
        assertEquals(
            "可把本提醒写入手机系统时钟，到点由时钟 App 响铃。" +
                "写入结果以时钟 App 显示为准（部分时钟 App 会自动写入，部分需确认保存）；" +
                "应用内提醒仍会照常通知（受通知权限与系统设置影响）；" +
                "修改或删除提醒不会自动同步系统闹钟。",
            SystemAlarmCopy.editSectionDescription(saved = true, enabled = true),
        )
    }

    @Test
    fun copyForSavedDisabledReminderDoesNotPromiseInAppNotification() {
        val dialog = SystemAlarmCopy.dialogLimitation(saved = true, enabled = false)
        assertEquals(
            "说明：该提醒已停用，应用内不会通知；写入系统闹钟不会启用应用内提醒；" +
                "写入的系统闹钟由时钟 App 管理，之后修改或删除本应用提醒不会自动同步；" +
                "部分手机的时钟 App 可能不支持预填重复星期，请在时钟 App 中核对。",
            dialog,
        )
        val edit = SystemAlarmCopy.editSectionDescription(saved = true, enabled = false)
        assertEquals(
            "可把本提醒写入手机系统时钟，到点由时钟 App 响铃。" +
                "写入结果以时钟 App 显示为准（部分时钟 App 会自动写入，部分需确认保存）；" +
                "该提醒已停用，应用内不会通知；写入系统闹钟不会启用应用内提醒；" +
                "修改或删除提醒不会自动同步系统闹钟。",
            edit,
        )
        assertFalse(dialog.contains("仍会照常通知"))
        assertFalse(dialog.contains("受通知权限与系统设置影响"))
        assertFalse(edit.contains("仍会照常通知"))
        assertFalse(edit.contains("受通知权限与系统设置影响"))
    }

    @Test
    fun copyForUnsavedDraftStatesWriteDoesNotSaveReminder() {
        val dialog = SystemAlarmCopy.dialogLimitation(saved = false, enabled = true)
        assertEquals(
            "说明：写入不会保存本提醒；保存后应用内才会按设置通知；" +
                "写入的系统闹钟由时钟 App 管理，之后修改或删除本应用提醒不会自动同步；" +
                "部分手机的时钟 App 可能不支持预填重复星期，请在时钟 App 中核对。",
            dialog,
        )
        val edit = SystemAlarmCopy.editSectionDescription(saved = false, enabled = true)
        assertEquals(
            "可把本提醒写入手机系统时钟，到点由时钟 App 响铃。" +
                "写入结果以时钟 App 显示为准（部分时钟 App 会自动写入，部分需确认保存）；" +
                "写入不会保存本提醒；保存后应用内才会按设置通知；" +
                "修改或删除提醒不会自动同步系统闹钟。",
            edit,
        )
        // 未保存草稿即使草稿开关为关闭，也仍未保存，不能宣称应用内会通知。
        assertEquals(
            SystemAlarmCopy.dialogLimitation(saved = false, enabled = true),
            SystemAlarmCopy.dialogLimitation(saved = false, enabled = false),
        )
        assertEquals(
            SystemAlarmCopy.editSectionDescription(saved = false, enabled = true),
            SystemAlarmCopy.editSectionDescription(saved = false, enabled = false),
        )
        assertFalse(dialog.contains("仍会照常通知"))
        assertFalse(edit.contains("仍会照常通知"))
    }

    @Test
    fun copyKeepsClockAppAndNoSyncLimitationsAcrossAllStates() {
        listOf(true to true, true to false, false to true, false to false).forEach { (saved, enabled) ->
            val dialog = SystemAlarmCopy.dialogLimitation(saved = saved, enabled = enabled)
            assertTrue(dialog.startsWith("说明："))
            assertTrue(dialog.contains("写入的系统闹钟由时钟 App 管理，之后修改或删除本应用提醒不会自动同步"))
            assertTrue(dialog.contains("部分手机的时钟 App 可能不支持预填重复星期，请在时钟 App 中核对。"))

            val edit = SystemAlarmCopy.editSectionDescription(saved = saved, enabled = enabled)
            assertTrue(edit.startsWith("可把本提醒写入手机系统时钟，到点由时钟 App 响铃。"))
            assertTrue(edit.contains("写入结果以时钟 App 显示为准（部分时钟 App 会自动写入，部分需确认保存）"))
            assertTrue(edit.contains("修改或删除提醒不会自动同步系统闹钟。"))
        }
    }
}
