package com.healthmanager.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** PRD v1.3.1：基础单/多选选项的上移/下移与删除保护规则。 */
class OptionManagementTest {
    private fun o(id: String, label: String, disabled: Boolean = false) =
        OptionDraft(id = id, label = label, disabled = disabled)

    @Test
    fun moveEnabledSwapsWithNearestEnabledNeighborAndSkipsDisabled() {
        val list = listOf(o("a", "A"), o("d", "D", disabled = true), o("b", "B"), o("c", "C"))

        // B 上移：跳过已停用的 D，与 A 交换；D 保持原位（索引 1）。
        val movedUp = OptionManagement.moveEnabled(list, "b", up = true)
        assertEquals(listOf("b", "d", "a", "c"), movedUp.map { it.id })

        // C 上移：与 B 交换。
        val movedUp2 = OptionManagement.moveEnabled(list, "c", up = true)
        assertEquals(listOf("a", "d", "c", "b"), movedUp2.map { it.id })

        // B 下移：与 C 交换。
        val movedDown = OptionManagement.moveEnabled(list, "b", up = false)
        assertEquals(listOf("a", "d", "c", "b"), movedDown.map { it.id })
    }

    @Test
    fun moveEnabledAtBoundariesOrForDisabledIsNoOp() {
        val list = listOf(o("a", "A"), o("d", "D", disabled = true), o("b", "B"))
        assertEquals(list, OptionManagement.moveEnabled(list, "a", up = true))
        assertEquals(list, OptionManagement.moveEnabled(list, "b", up = false))
        assertEquals(list, OptionManagement.moveEnabled(list, "d", up = true))
        assertEquals(list, OptionManagement.moveEnabled(list, "missing", up = true))
    }

    @Test
    fun moveEnabledOnlyPermutesEnabledOptionsWithinTheirOrder() {
        val list = listOf(
            o("a", "A"),
            o("b", "B"),
            o("x", "X", disabled = true),
            o("c", "C"),
        )
        val before = list.filter { !it.disabled }.map { it.id }
        val after = OptionManagement.moveEnabled(list, "c", up = true)
        assertEquals(listOf("a", "c", "b"), after.filter { !it.disabled }.map { it.id })
        assertEquals(before, list.filter { !it.disabled }.map { it.id })
        // 已停用项位置不变。
        assertEquals("x", after[2].id)
        assertTrue(after[2].disabled)
    }

    @Test
    fun deleteEligibilityDependsOnUsage() {
        assertTrue(OptionManagement.canDeleteOption(0))
        assertFalse(OptionManagement.canDeleteOption(1))
        assertFalse(OptionManagement.canDeleteOption(12))
        assertNull(OptionManagement.deleteBlockedMessage("A", 0))
        assertEquals(
            "选项「A」已被 3 条记录使用，不能删除；可改为停用",
            OptionManagement.deleteBlockedMessage("A", 3),
        )
    }

    @Test
    fun countUsageSingleSelectionCountsRecordsAndIgnoresTempObjects() {
        val records = listOf(
            """{"k1":"o1"}""",
            """{"k1":"o1"}""",
            """{"k1":{"label":"临时"}}""",
            """{"k1":"o2","k2":"o1"}""",
            """{}""",
            """not-json""",
        )
        val usage = OptionManagement.countUsage(records, "k1", KeyTypes.SINGLE_SELECT)
        assertEquals(mapOf("o1" to 2, "o2" to 1), usage)
    }

    @Test
    fun countUsageMultiSelectionDedupesPerRecordAndCountsTempObjectsAsZero() {
        val records = listOf(
            """{"k1":["o1","o2","o1"]}""",
            """{"k1":["o2",{"label":"临时"}]}""",
            """{"k1":["o1"]}""",
            """{"k1":[]}""",
            """{"k1":"o1"}""",
        )
        val usage = OptionManagement.countUsage(records, "k1", KeyTypes.MULTI_SELECT)
        assertEquals(mapOf("o1" to 2, "o2" to 2), usage)
        // 非单/多选类型不统计。
        assertTrue(OptionManagement.countUsage(records, "k1", KeyTypes.NUMBER).isEmpty())
    }
}
