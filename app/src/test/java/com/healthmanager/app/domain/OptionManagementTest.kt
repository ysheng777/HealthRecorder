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

    @Test
    fun countUsageUsesExactNonEmptyIdsIncludingWhitespaceOnlyAndPaddedIds() {
        // L4：保留任意非空 ID；仅空字符串忽略；" " 与 " o1 " 等按原值精确统计，不 trim、不合并。
        val singleRecords = listOf(
            """{"k1":" "}""",
            """{"k1":" o1 "}""",
            """{"k1":"o1"}""",
            """{"k1":""}""",
            """{"k1":{"label":"仅本次"}}""",
        )
        val single = OptionManagement.countUsage(singleRecords, "k1", KeyTypes.SINGLE_SELECT)
        assertEquals(mapOf(" " to 1, " o1 " to 1, "o1" to 1), single)

        val multiRecords = listOf(
            """{"k1":[" ", " o1 ", "", " "] }""",
            """{"k1":["  "," "]}""",
        )
        val multi = OptionManagement.countUsage(multiRecords, "k1", KeyTypes.MULTI_SELECT)
        assertEquals(mapOf(" " to 2, " o1 " to 1, "  " to 1), multi)
        // 多选同一条记录内重复的同一非空 ID 只计一次（含空白-only ID）。
        assertEquals(mapOf(" " to 1), OptionManagement.countUsage(listOf("""{"k1":[" "," "]}"""), "k1", KeyTypes.MULTI_SELECT))
    }

    @Test
    fun maxOptionsConstantAndCountErrorAreConsistent() {
        assertEquals(200, OptionManagement.MAX_OPTIONS)
        assertNull(OptionManagement.optionCountError(0))
        assertNull(OptionManagement.optionCountError(199))
        assertNull(OptionManagement.optionCountError(OptionManagement.MAX_OPTIONS))
        assertEquals("每个项目最多 200 个选项", OptionManagement.optionCountError(OptionManagement.MAX_OPTIONS + 1))
        assertEquals("每个项目最多 200 个选项", OptionManagement.optionCountError(500))
    }

    @Test
    fun validateOptionNameChecksEmptyLengthAndControlChars() {
        assertEquals("请输入选项名称", OptionManagement.validateOptionName(""))
        assertEquals("请输入选项名称", OptionManagement.validateOptionName("   "))
        assertEquals("选项名称最多 20 个字符", OptionManagement.validateOptionName("a".repeat(21)))
        assertEquals("选项名称不能包含换行或控制字符", OptionManagement.validateOptionName("选\n项"))
        assertEquals("选项名称不能包含换行或控制字符", OptionManagement.validateOptionName("选\t项"))
        assertNull(OptionManagement.validateOptionName(" 晨起 "))
        assertNull(OptionManagement.validateOptionName("a".repeat(20)))
    }

    @Test
    fun optionNameConflictPrefersDisabledHintOverGenericDuplicate() {
        val existing = listOf(
            o("a", "晨起"),
            o("b", "旧标签", disabled = true),
            o("c", "同名", disabled = false),
            o("d", "同名", disabled = true),
        )
        // 停用同名：提示去项目编辑恢复（L9；旧实现被 validateUniqueName 抢先报「已有同名选项」）。
        assertEquals("该选项已停用，请在项目编辑中恢复", OptionManagement.optionNameConflict(" 旧标签 ", existing))
        // 启用同名：通用重名提示。
        assertEquals("已有同名选项", OptionManagement.optionNameConflict("晨起", existing))
        // 历史数据同时存在启用/停用同名项：停用提示优先。
        assertEquals("该选项已停用，请在项目编辑中恢复", OptionManagement.optionNameConflict("同名", existing))
        // 英文大小写不敏感。
        assertEquals("已有同名选项", OptionManagement.optionNameConflict("OLD", listOf(o("e", "old"))))
        assertNull(OptionManagement.optionNameConflict("新选项", existing))
        assertNull(OptionManagement.optionNameConflict("  ", existing))
    }

    @Test
    fun validateOptionIdsEnforcesUniquenessOwnershipAndWhitespaceRules() {
        // 正常 UI 路径：旧 ID 保留 + 新 UUID。
        assertNull(OptionManagement.validateOptionIds(listOf("old-1", "new-uuid"), setOf("old-1"), setOf("other-1")))
        // 空字符串由仓库生成新 UUID：不算重复，也不与其他项目冲突。
        assertNull(OptionManagement.validateOptionIds(listOf("", ""), emptySet(), setOf("other-1")))
        // 重复非空 ID。
        assertEquals("选项数据异常，请重试", OptionManagement.validateOptionIds(listOf("a", "a"), emptySet(), emptySet()))
        // 非空 ID 已存在于其他项目（即使同时是本项目旧 ID 也拒绝，避免全局唯一 ID 被抢占）。
        assertEquals("选项数据异常，请重试", OptionManagement.validateOptionIds(listOf("other-1"), emptySet(), setOf("other-1")))
        assertEquals("选项数据异常，请重试", OptionManagement.validateOptionIds(listOf("dup"), setOf("dup"), setOf("dup")))
        // 仅空白 ID：只允许作为本项目旧 ID 保留（兼容旧数据/导入）。
        assertNull(OptionManagement.validateOptionIds(listOf(" "), setOf(" "), emptySet()))
        assertEquals("选项数据异常，请重试", OptionManagement.validateOptionIds(listOf(" "), emptySet(), emptySet()))
        assertEquals("选项数据异常，请重试", OptionManagement.validateOptionIds(listOf(" ", " "), setOf(" "), emptySet()))
        // 带首尾空格的任意非空 ID 按原值保留，不 trim；与另一个不同的 ID 不视为冲突。
        assertNull(OptionManagement.validateOptionIds(listOf(" o1 "), emptySet(), setOf("o1")))
        assertNull(OptionManagement.validateOptionIds(listOf(" o1 "), setOf(" o1 "), emptySet()))
        // 字符串 "old" 与 " old " 是两个不同 ID；新 ID 为带空格形式时可保留（导入契约）。
        assertNull(OptionManagement.validateOptionIds(listOf("old", " old "), emptySet(), emptySet()))
    }
}
