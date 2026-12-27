package com.healthmanager.app.reminder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ReminderContract] 的契约测试：常量取值、通知路由/正文规则、以及稳定请求码/通知 ID
 * 的确定性、非负性与（在容量上限内的）唯一性。
 *
 * 路由本身由纯函数 [ReminderContract.routeFor] 计算，DB 查询在 [ReminderReceiver] 内完成；
 * 这里覆盖纯函数部分，避免让单元测试依赖 Android/Room。
 */
class ReminderContractTest {
    @Test
    fun constants_matchPrdAndUiExpectations() {
        // MainActivity 读取的 extra 键：顶层常量与对象成员必须完全一致
        assertEquals("com.healthmanager.app.extra.ROUTE", ReminderContract.EXTRA_ROUTE)
        assertEquals("com.healthmanager.app.extra.ROUTE", EXTRA_ROUTE)
        assertEquals(ReminderContract.EXTRA_ROUTE, EXTRA_ROUTE)

        // 通知渠道（PRD 5.6.3：名为「健康提醒」的高重要性渠道）
        assertEquals("health_reminders", ReminderContract.CHANNEL_ID)
        assertEquals("健康提醒", ReminderContract.CHANNEL_NAME)

        // 通知按钮与兜底文案
        assertEquals("去记录", ReminderContract.NOTIFICATION_ACTION_LABEL)
        assertEquals("到时间记录健康数据了", ReminderContract.NOTIFICATION_BODY_FALLBACK)

        // 路由值
        assertEquals("home", ReminderContract.ROUTE_HOME)
        assertEquals("record-edit/", ReminderContract.ROUTE_RECORD_EDIT_PREFIX)
        assertEquals("form/", ReminderContract.ROUTE_FORM_PREFIX)
    }

    @Test
    fun routeFor_coversAllNotificationJumpCases() {
        // 未关联表单 → 记录首页
        assertEquals("home", ReminderContract.routeFor(null, formExists = false, hasNonTimeKey = false))
        assertEquals("home", ReminderContract.routeFor(null, formExists = true, hasNonTimeKey = true))
        assertEquals("home", ReminderContract.routeFor("", formExists = true, hasNonTimeKey = true))
        // 关联表单已被删除 → 记录首页
        assertEquals("home", ReminderContract.routeFor("form-1", formExists = false, hasNonTimeKey = false))
        assertEquals("home", ReminderContract.routeFor("form-1", formExists = false, hasNonTimeKey = true))
        // 表单存在且至少一个非记录时间键 → 新增记录
        assertEquals("record-edit/form-1", ReminderContract.routeFor("form-1", formExists = true, hasNonTimeKey = true))
        // 表单存在但无可用键（无键或仅有记录时间键）→ 表单详情
        assertEquals("form/form-1", ReminderContract.routeFor("form-1", formExists = true, hasNonTimeKey = false))
        // 路由构造函数
        assertEquals("record-edit/form-1", ReminderContract.routeRecordEdit("form-1"))
        assertEquals("form/form-1", ReminderContract.routeForm("form-1"))
    }

    @Test
    fun bodyFor_usesFormNameWhenAvailable() {
        assertEquals("到时间记录『用药记录』了", ReminderContract.bodyFor("用药记录"))
        assertEquals("到时间记录『血压记录』了", ReminderContract.bodyFor(" 血压记录 "))
        assertEquals("到时间记录健康数据了", ReminderContract.bodyFor(null))
        assertEquals("到时间记录健康数据了", ReminderContract.bodyFor(""))
        assertEquals("到时间记录健康数据了", ReminderContract.bodyFor("   "))
    }

    @Test
    fun requestCodes_areStableForSameReminderAndTimeIndex() {
        // 同一输入多次调用（以及新建字符串实例）必须得到相同结果：跨重启稳定，不依赖进程内状态。
        val reminderId = "rem-stable-1"
        val index = 3
        assertEquals(ReminderContract.alarmRequestCode(reminderId, index), ReminderContract.alarmRequestCode(reminderId, index))
        assertEquals(
            ReminderContract.alarmRequestCode(reminderId, index),
            ReminderContract.alarmRequestCode(String("rem-stable-1".toCharArray()), 3),
        )
        assertEquals(ReminderContract.notificationId(reminderId, index), ReminderContract.notificationId(reminderId, index))
        assertEquals(ReminderContract.contentRequestCode(reminderId, index), ReminderContract.contentRequestCode(reminderId, index))
        assertEquals(ReminderContract.actionRequestCode(reminderId, index), ReminderContract.actionRequestCode(reminderId, index))
    }

    @Test
    fun requestCodes_areNonNegativeAndDistinctAcrossCategories() {
        val reminderId = "rem-2026-12-26"
        val index = 2
        val codes = listOf(
            ReminderContract.alarmRequestCode(reminderId, index),
            ReminderContract.contentRequestCode(reminderId, index),
            ReminderContract.actionRequestCode(reminderId, index),
            ReminderContract.notificationId(reminderId, index),
        )
        codes.forEach { code ->
            assertTrue("通知 ID/请求码必须非负：$code", code >= 0)
        }
        assertEquals("alarm/内容点击/按钮点击/通知 ID 四类稳定码不应互相碰撞", 4, codes.toSet().size)
    }

    @Test
    fun requestCodes_distinctForDifferentRemindersAndTimeIndices() {
        // 容量上限：50 条提醒 × 6 个时间点 = 300 个 (reminderId, timeIndex) 组合。
        // 每个组合的 alarm 请求码必须唯一（否则后调度者会覆盖前一个 alarm），通知 ID 同理。
        val alarmRequestCodes = mutableSetOf<Int>()
        val notificationIds = mutableSetOf<Int>()
        for (reminderIndex in 0 until 50) {
            val reminderId = "rem-$reminderIndex"
            for (timeIndex in 0 until 6) {
                val alarmCode = ReminderContract.alarmRequestCode(reminderId, timeIndex)
                val notificationId = ReminderContract.notificationId(reminderId, timeIndex)
                assertTrue(
                    "alarm 请求码碰撞：$reminderId / $timeIndex → $alarmCode",
                    alarmRequestCodes.add(alarmCode),
                )
                assertTrue(
                    "通知 ID 碰撞：$reminderId / $timeIndex → $notificationId",
                    notificationIds.add(notificationId),
                )
            }
        }
        assertEquals(300, alarmRequestCodes.size)
        assertEquals(300, notificationIds.size)
    }

    @Test
    fun requestCodes_changeWhenReminderOrTimeIndexChanges() {
        assertNotEquals(
            "同一提醒不同时间点应有不同 alarm 请求码",
            ReminderContract.alarmRequestCode("rem-1", 0),
            ReminderContract.alarmRequestCode("rem-1", 1),
        )
        assertNotEquals(
            "不同提醒同一时间点应有不同 alarm 请求码",
            ReminderContract.alarmRequestCode("rem-1", 0),
            ReminderContract.alarmRequestCode("rem-2", 0),
        )
        assertNotEquals(
            "同一提醒不同时间点应有不同通知 ID",
            ReminderContract.notificationId("rem-1", 0),
            ReminderContract.notificationId("rem-1", 1),
        )
        assertNotEquals(
            "不同提醒同一时间点应有不同通知 ID",
            ReminderContract.notificationId("rem-1", 0),
            ReminderContract.notificationId("rem-2", 0),
        )
    }
}
