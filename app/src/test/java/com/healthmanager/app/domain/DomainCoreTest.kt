package com.healthmanager.app.domain

import com.healthmanager.app.data.db.DrugEntity
import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.data.db.OptionEntity
import com.healthmanager.app.data.db.RecordEntity
import com.healthmanager.app.domain.KeyTypes.DATETIME
import com.healthmanager.app.domain.KeyTypes.DRUG_ITEMS
import com.healthmanager.app.domain.KeyTypes.MULTI_SELECT
import com.healthmanager.app.domain.KeyTypes.NUMBER
import com.healthmanager.app.domain.KeyTypes.SINGLE_SELECT
import com.healthmanager.app.domain.KeyTypes.TEXT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

class DomainCoreTest {
    private val now = 1_790_000_000_000L
    private val nowIso = TimeUtils.isoSeconds(now)

    private fun key(
        id: String,
        type: String,
        name: String = id,
        required: Boolean = false,
        unit: String? = null,
        min: Double? = null,
        max: Double? = null,
        multiline: Boolean = false,
        formId: String = "f1",
    ) = KeyEntity(
        id = id, formId = formId, name = name, type = type, unit = unit, required = required,
        multiline = multiline, minValue = min, maxValue = max, createdAt = 1L, updatedAt = 1L,
    )

    private fun opt(id: String, keyId: String, label: String, disabled: Boolean = false) =
        OptionEntity(id = id, keyId = keyId, label = label, disabled = disabled, position = 0)

    private fun drug(id: String, name: String, unit: String = "片", default: Double? = 1.0, disabled: Boolean = false) =
        DrugEntity(id = id, formId = "f1", name = name, unit = unit, defaultQuantity = default, disabled = disabled, position = 0)

    // ---------------- FieldRules -----------------

    @Test
    fun fieldRules_parseAndFormat() {
        assertEquals(12.5, FieldRules.parseNumber("12.5")!!, 0.0)
        assertEquals(-3.0, FieldRules.parseNumber("-3")!!, 0.0)
        assertNull(FieldRules.parseNumber("1.234"))
        assertNull(FieldRules.parseNumber("abc"))
        assertNull(FieldRules.parseNumber(""))
        assertNull(FieldRules.parseNumber("+1"))
        assertNull(FieldRules.parseQuantity("0"))
        assertNull(FieldRules.parseQuantity("10000"))
        assertEquals(0.01, FieldRules.parseQuantity("0.01")!!, 0.0)
        assertEquals(9999.0, FieldRules.parseQuantity("9999")!!, 0.0)
        assertEquals("1", FieldRules.formatNumber(1.0))
        assertEquals("1.5", FieldRules.formatNumber(1.50))
        assertEquals("0", FieldRules.formatNumber(-0.0))
        assertTrue(FieldRules.isValidTimeHHmm("08:00"))
        assertTrue(FieldRules.isValidTimeHHmm("23:59"))
        assertFalse(FieldRules.isValidTimeHHmm("24:00"))
        assertFalse(FieldRules.isValidTimeHHmm("8:00"))
        assertEquals("23:00", FieldRules.defaultTimeAfterNow(LocalTime.of(23, 5)))
        assertEquals("09:00", FieldRules.defaultTimeAfterNow(LocalTime.of(8, 30)))
    }

    @Test
    fun fieldRules_textContentRules() {
        // 多行保留换行；单行换行报「不能换行」；其他控制字符（含制表符）一律拒绝。
        assertNull(FieldRules.textContentError("第一行\n第二行", 500, multiline = true))
        assertNull(FieldRules.textContentError("第一行\r\n第二行", 500, multiline = true))
        assertEquals("不能换行", FieldRules.textContentError("a\nb", 200, multiline = false))
        assertEquals("不能换行", FieldRules.textContentError("a\rb", 200, multiline = false))
        assertEquals("不能包含控制字符", FieldRules.textContentError("a\tb", 500, multiline = true))
        assertEquals("不能包含控制字符", FieldRules.textContentError("a\tb", 200, multiline = false))
        assertEquals("不能包含控制字符", FieldRules.textContentError("a\u0000b", 500, multiline = true))
        assertEquals("不能包含控制字符", FieldRules.textContentError("a\u007Fb", 500, multiline = true))
        assertEquals("最多 500 个字符", FieldRules.textContentError("x".repeat(501), 500, multiline = true))
        assertNull(FieldRules.textContentError("x".repeat(500), 500, multiline = true))

        // validateRequiredText 与文本字段校验保持一致（完整提示含 label）。
        assertNull(FieldRules.validateRequiredText("第一行\n第二行", 500, multiline = true, label = "备注"))
        assertEquals("备注不能换行", FieldRules.validateRequiredText("a\nb", 200, multiline = false, label = "备注"))
        assertEquals("备注不能包含控制字符", FieldRules.validateRequiredText("a\tb", 500, multiline = true, label = "备注"))
        assertEquals("备注最多 3 个字符", FieldRules.validateRequiredText("abcd", 3, multiline = true, label = "备注"))
        assertEquals("请填写备注", FieldRules.validateRequiredText(" \n ", 500, multiline = true, label = "备注"))

        // 名称类校验保持原口径：换行仍视为控制字符，不允许进入名称。
        assertTrue(Naming.hasControlChars("a\nb"))
        assertNotNull(FieldRules.validateUniqueName("a\nb", emptyList(), label = "名称"))
        assertNull(FieldRules.validateUniqueName("正常名称", emptyList(), label = "名称"))
    }

    // ---------------- Naming -----------------

    @Test
    fun naming_cleaningAndUniqueness() {
        assertEquals("A_B", Naming.sanitizeFileName(" A/B "))
        assertEquals("___", Naming.sanitizeSheetName("///"))
        assertEquals("用药_记录_早_", Naming.sanitizeSheetName("用药:记录[早]"))
        val names = Naming.uniqueSheetNames(listOf("A/B", "a_b", "血压记录", "血压记录"))
        assertEquals(listOf("A_B", "a_b (2)", "血压记录", "血压记录 (2)"), names)
        val long = "abcdefghijklmnopqrstuvwxyz0123456789"
        assertTrue(Naming.uniqueSheetNames(listOf(long, long))[1].length <= 31)
        assertEquals("血压记录", Naming.uniqueFormName("血压记录", listOf("其他")))
        assertEquals("血压记录 2", Naming.uniqueFormName("血压记录", listOf("血压记录")))
        assertEquals("血压记录 3", Naming.uniqueFormName("血压记录", listOf("血压记录", "血压记录 2")))
        val longName = "一二三四五六七八九十一二三四五六七八九十"
        val renamed = Naming.uniqueFormName(longName, listOf(longName))
        assertEquals(20, renamed.length)
        assertTrue(renamed.endsWith(" 2"))
    }

    // ---------------- DrugLogic -----------------

    @Test
    fun drugSelect_emptyRow_autofillsDefault() {
        val drugs = listOf(drug("d1", "氨氯地平", default = 2.0))
        val rows = listOf(DrugRowDraft(id = "r1"))
        val out = DrugLogic.selectDrug(rows, "r1", "d1", drugs)
        assertEquals("d1", out.rows[0].drugId)
        assertEquals("2", out.rows[0].quantityText)
        assertEquals(QuantityState.AUTO, out.rows[0].state)
        assertTrue(out.message!!.contains("已按默认用量填入"))
    }

    @Test
    fun drugSelect_autoThenChange_updatesOrClears() {
        val drugs = listOf(drug("d1", "A", default = 2.0), drug("d2", "B", default = null), drug("d3", "C", default = 1.0))
        var rows = listOf(DrugRowDraft(id = "r1"))
        rows = DrugLogic.selectDrug(rows, "r1", "d1", drugs).rows
        rows = DrugLogic.selectDrug(rows, "r1", "d3", drugs).rows
        assertEquals("1", rows[0].quantityText)
        assertEquals(QuantityState.AUTO, rows[0].state)
        rows = DrugLogic.selectDrug(rows, "r1", "d2", drugs).rows
        assertEquals("", rows[0].quantityText)
        assertEquals(QuantityState.EMPTY, rows[0].state)
    }

    @Test
    fun drugSelect_manual_keepsValueAndShowsPrompt_applySetsAuto() {
        val drugs = listOf(drug("d1", "A", default = 1.0), drug("d2", "B", default = 2.0))
        var rows = listOf(DrugRowDraft(id = "r1", drugId = "d1", quantityText = "1.5", state = QuantityState.MANUAL))
        val out = DrugLogic.selectDrug(rows, "r1", "d2", drugs)
        rows = out.rows
        assertEquals("1.5", rows[0].quantityText)
        assertEquals(QuantityState.MANUAL, rows[0].state)
        assertNotNull(rows[0].prompt)
        assertNotNull(rows[0].prompt!!.applyDefaultValue)
        rows = DrugLogic.applyPromptDefault(rows, "r1")
        assertEquals("2", rows[0].quantityText)
        assertEquals(QuantityState.AUTO, rows[0].state)
        assertNull(rows[0].prompt)
    }

    @Test
    fun drugSelect_handFilledQuantityBeforeSelectingDrug_staysManual() {
        val drugs = listOf(
            drug("d1", "氨氯地平", default = 2.0),
            drug("d2", "无默认药", default = null),
            drug("d3", "同值药", default = 5.0),
        )

        // 未选药但已手填 5，再选默认 2 的药：保持 5/手动，给出核对提示与「改用默认」，不自动覆盖。
        val filledRows = DrugLogic.updateQuantity(listOf(DrugRowDraft(id = "r1")), "r1", "5")
        assertEquals(QuantityState.MANUAL, filledRows[0].state)
        var out = DrugLogic.selectDrug(filledRows, "r1", "d1", drugs)
        var rows = out.rows
        assertEquals("d1", rows[0].drugId)
        assertEquals("5", rows[0].quantityText)
        assertEquals(QuantityState.MANUAL, rows[0].state)
        assertNull(out.message)
        assertNotNull(rows[0].prompt)
        assertTrue(rows[0].prompt!!.message.contains("当前数量为 5"))
        assertTrue(rows[0].prompt!!.message.contains("默认 2 片"))
        assertEquals(2.0, rows[0].prompt!!.applyDefaultValue!!, 0.0)
        assertTrue(rows[0].prompt!!.applyDefaultText!!.contains("改用默认 2 片"))
        rows = DrugLogic.applyPromptDefault(rows, "r1")
        assertEquals("2", rows[0].quantityText)
        assertEquals(QuantityState.AUTO, rows[0].state)
        assertNull(rows[0].prompt)

        // 未选药但已手填 5，选无默认用量的药：保持 5/手动，仅核对提示。
        out = DrugLogic.selectDrug(filledRows, "r1", "d2", drugs)
        rows = out.rows
        assertEquals("d2", rows[0].drugId)
        assertEquals("5", rows[0].quantityText)
        assertEquals(QuantityState.MANUAL, rows[0].state)
        assertNotNull(rows[0].prompt)
        assertNull(rows[0].prompt!!.applyDefaultValue)
        assertTrue(rows[0].prompt!!.message.contains("请核对"))

        // 未选药但已手填 5，选默认 5 的药：保持 5/手动，数值相同不提示。
        out = DrugLogic.selectDrug(filledRows, "r1", "d3", drugs)
        rows = out.rows
        assertEquals("d3", rows[0].drugId)
        assertEquals("5", rows[0].quantityText)
        assertEquals(QuantityState.MANUAL, rows[0].state)
        assertNull(rows[0].prompt)
        assertNull(out.message)

        // 非空数量即使状态字段旧为 EMPTY，也按手动值保留，不自动覆盖。
        val inconsistent = listOf(DrugRowDraft(id = "r1", quantityText = "5", state = QuantityState.EMPTY))
        val guarded = DrugLogic.selectDrug(inconsistent, "r1", "d1", drugs)
        assertEquals("5", guarded.rows[0].quantityText)
        assertEquals(QuantityState.MANUAL, guarded.rows[0].state)
        assertNotNull(guarded.rows[0].prompt)

        // 未选药却有数量时，即使状态标记错误地为 AUTO，也只能是手填值：保持 5/手动。
        val autoMarked = listOf(DrugRowDraft(id = "r1", quantityText = "5", state = QuantityState.AUTO))
        val guardedAuto = DrugLogic.selectDrug(autoMarked, "r1", "d1", drugs)
        assertEquals("5", guardedAuto.rows[0].quantityText)
        assertEquals(QuantityState.MANUAL, guardedAuto.rows[0].state)
        assertNotNull(guardedAuto.rows[0].prompt)
    }

    @Test
    fun drugSelect_existingDrugManualQuantity_changeNuances() {
        val drugs = listOf(
            drug("d1", "A", default = 1.0),
            drug("d2", "B", default = 2.0),
            drug("d3", "C", default = null),
        )
        val manual = listOf(DrugRowDraft(id = "r1", drugId = "d1", quantityText = "2", state = QuantityState.MANUAL))

        // 已有药换药且新默认与手填值相同：保持 2/手动，不提示。
        val same = DrugLogic.selectDrug(manual, "r1", "d2", drugs)
        assertEquals("d2", same.rows[0].drugId)
        assertEquals("2", same.rows[0].quantityText)
        assertEquals(QuantityState.MANUAL, same.rows[0].state)
        assertNull(same.rows[0].prompt)
        assertNull(same.message)

        // 已有药换到无默认用量的药：保持 2/手动，提示核对。
        val noDefault = DrugLogic.selectDrug(manual, "r1", "d3", drugs)
        assertEquals("d3", noDefault.rows[0].drugId)
        assertEquals("2", noDefault.rows[0].quantityText)
        assertEquals(QuantityState.MANUAL, noDefault.rows[0].state)
        assertNotNull(noDefault.rows[0].prompt)
        assertFalse(noDefault.rows[0].prompt!!.message.contains("改用默认"))
    }

    @Test
    fun drugSelect_duplicateBlocked() {
        val drugs = listOf(drug("d1", "A"), drug("d2", "B"))
        val rows = listOf(
            DrugRowDraft(id = "r1", drugId = "d1", quantityText = "1", state = QuantityState.MANUAL),
            DrugRowDraft(id = "r2"),
        )
        val out = DrugLogic.selectDrug(rows, "r2", "d1", drugs)
        assertTrue(out.blocked)
        assertEquals(rows, out.rows)
        assertTrue(out.message!!.contains("已在本次记录中"))
    }

    @Test
    fun drugRows_maxThirtyAndRemove() {
        var rows = emptyList<DrugRowDraft>()
        repeat(35) { rows = DrugLogic.addRow(rows) }
        assertEquals(30, rows.size)
        rows = DrugLogic.removeRow(rows, rows.first().id)
        assertEquals(29, rows.size)
        assertEquals(QuantityState.EMPTY, DrugLogic.updateQuantity(rows, rows.first().id, "").first().state)
        assertEquals(QuantityState.MANUAL, DrugLogic.updateQuantity(rows, rows.first().id, "2").first().state)
    }

    @Test
    fun comboApply_fillsBlankAppendsSkipsAndBlocksOverLimit() {
        val drugs = listOf(
            drug("d1", "A", default = 1.0),
            drug("d2", "B", default = 1.0),
            drug("d3", "C", default = 2.0, disabled = true),
            drug("d4", "D", default = 1.0),
        )
        val rows = listOf(
            DrugRowDraft(id = "r1", drugId = "d1", quantityText = "5", state = QuantityState.MANUAL),
            DrugRowDraft(id = "r2"),
        )
        val out = DrugLogic.applyCombo(
            rows, "早间组合",
            listOf("d1" to 1.0, "d2" to 1.0, "d3" to 2.0, "d4" to 1.0), drugs,
        )
        assertEquals(3, out.rows.size)
        assertEquals("d1", out.rows[0].drugId)
        assertEquals("5", out.rows[0].quantityText) // existing row not overwritten
        assertEquals("d2", out.rows[1].drugId)
        assertEquals("1", out.rows[1].quantityText)
        assertEquals("d4", out.rows[2].drugId)
        assertEquals(listOf("A"), out.skippedPresent)
        assertEquals(listOf("C"), out.skippedDisabled)
        assertEquals(2, out.applied)
        assertTrue(out.message.contains("跳过"))

        val fullRows = List(29) { index ->
            DrugRowDraft(id = "x$index", drugId = "other-$index", quantityText = "1", state = QuantityState.MANUAL)
        }
        val blocked = DrugLogic.applyCombo(fullRows, "大组合", listOf("d2" to 1.0, "d4" to 1.0), drugs)
        assertTrue(blocked.blocked)
        assertEquals(0, blocked.applied)
        assertEquals(fullRows, blocked.rows)
    }

    @Test
    fun comboApply_allSkippedNoChange() {
        val drugs = listOf(drug("d1", "A"), drug("d2", "B", disabled = true))
        val rows = listOf(DrugRowDraft(id = "r1", drugId = "d1", quantityText = "1", state = QuantityState.MANUAL))
        val out = DrugLogic.applyCombo(rows, "组合", listOf("d1" to 1.0, "d2" to 1.0), drugs)
        assertEquals(0, out.applied)
        assertEquals(rows, out.rows)
        assertTrue(out.message.contains("未添加药品"))
    }

    // ---------------- RecordValidator -----------------

    private val bpKeys = listOf(
        key("t", DATETIME, "测量时间", required = true),
        key("hi", NUMBER, "高压值", required = true, unit = "mmHg", min = 50.0, max = 300.0),
        key("lo", NUMBER, "低压值", required = true, unit = "mmHg", min = 30.0, max = 200.0),
        key("heart", NUMBER, "心率", unit = "次/分", min = 30.0, max = 250.0),
        key("note", TEXT, "备注", multiline = true),
    )

    private fun bpDraft(
        time: String? = nowIso,
        hi: String = "128",
        lo: String = "82",
        heart: String = "",
        note: String = "",
    ) = RecordDraft(
        numbers = mapOf("hi" to hi, "lo" to lo, "heart" to heart),
        texts = mapOf("note" to note),
        dateTimes = mapOf("t" to time),
    )

    @Test
    fun validator_validBPRecord() {
        val res = RecordValidator.validateForForm(bpDraft(), bpKeys, "t", emptyList(), emptyList(), now)
        assertTrue(res.errors.toString(), res.isValid)
        assertEquals(FieldValue.Num(128.0), res.values["hi"])
        assertEquals(FieldValue.Num(82.0), res.values["lo"])
        assertEquals(FieldValue.DateTime(nowIso), res.values["t"])
    }

    @Test
    fun validator_timeOnlyInvalid_andGeneralError() {
        val res = RecordValidator.validateForForm(
            RecordDraft(dateTimes = mapOf("t" to nowIso)),
            bpKeys, "t", emptyList(), emptyList(), now,
        )
        assertFalse(res.isValid)
        assertTrue(res.errors.any { it.targetId == "hi" })
        assertTrue(res.errors.none { it.targetId == "t" })
    }

    @Test
    fun validator_futureTimeKeyRejected_butFutureOtherDatetimeAllowed() {
        val future = TimeUtils.isoSeconds(now + 10 * 60_000)
        val res = RecordValidator.validateForForm(bpDraft(time = future), bpKeys, "t", emptyList(), emptyList(), now)
        assertTrue(res.errors.any { it.targetId == "t" && it.message.contains("不能晚于当前") })
        val keys2 = bpKeys + key("follow", DATETIME, "复诊时间")
        val draft = bpDraft().copy(dateTimes = mapOf("t" to nowIso, "follow" to future))
        val res2 = RecordValidator.validateForForm(draft, keys2, "t", emptyList(), emptyList(), now)
        assertTrue(res2.isValid)
        assertTrue(res2.values.containsKey("follow"))
    }

    @Test
    fun validator_numberRangeAndPrecision() {
        val res = RecordValidator.validateForForm(bpDraft(hi = "301"), bpKeys, "t", emptyList(), emptyList(), now)
        assertTrue(res.errors.any { it.targetId == "hi" && it.message.contains("不大于") })
        val res2 = RecordValidator.validateForForm(bpDraft(hi = "120.123"), bpKeys, "t", emptyList(), emptyList(), now)
        assertTrue(res2.errors.any { it.targetId == "hi" })
        val res3 = RecordValidator.validateForForm(bpDraft(hi = "-5"), bpKeys, "t", emptyList(), emptyList(), now)
        assertTrue(res3.errors.any { it.targetId == "hi" })
    }

    @Test
    fun validator_textRules() {
        val res = RecordValidator.validateForForm(bpDraft(note = "  正常  "), bpKeys, "t", emptyList(), emptyList(), now)
        assertEquals(FieldValue.Text("正常"), res.values["note"])

        // 多行文本保留换行（\n、\r\n 均允许），不再被控制字符校验拒绝。
        val multiline = RecordValidator.validateForForm(bpDraft(note = "第一行\n第二行"), bpKeys, "t", emptyList(), emptyList(), now)
        assertTrue(multiline.errors.toString(), multiline.isValid)
        assertEquals(FieldValue.Text("第一行\n第二行"), multiline.values["note"])
        val crlf = RecordValidator.validateForForm(bpDraft(note = "第一行\r\n第二行"), bpKeys, "t", emptyList(), emptyList(), now)
        assertTrue(crlf.errors.toString(), crlf.isValid)
        assertEquals(FieldValue.Text("第一行\r\n第二行"), crlf.values["note"])

        // 多行仍拒绝其他控制字符（如 \t）。
        val multiTab = RecordValidator.validateForForm(bpDraft(note = "第一行\t第二行"), bpKeys, "t", emptyList(), emptyList(), now)
        assertTrue(multiTab.errors.any { it.targetId == "note" && it.message.contains("不能包含控制字符") })

        // 单行含换行：提示「不能换行」而不是控制字符；单行其他控制字符仍提示控制字符。
        val keys2 = bpKeys.map { if (it.id == "note") it.copy(multiline = false) else it }
        val res2 = RecordValidator.validateForForm(bpDraft(note = "a\nb"), keys2, "t", emptyList(), emptyList(), now)
        assertTrue(res2.errors.any { it.targetId == "note" && it.message.contains("不能换行") })
        assertFalse(res2.errors.any { it.message.contains("不能包含控制字符") })
        val singleTab = RecordValidator.validateForForm(bpDraft(note = "a\tb"), keys2, "t", emptyList(), emptyList(), now)
        assertTrue(singleTab.errors.any { it.targetId == "note" && it.message.contains("不能包含控制字符") })

        // 500 字边界：500（含一个换行）通过并保留换行，501 拒绝。
        val res3 = RecordValidator.validateForForm(bpDraft(note = "x".repeat(501)), bpKeys, "t", emptyList(), emptyList(), now)
        assertTrue(res3.errors.any { it.targetId == "note" && it.message.contains("500") })
        val maxOk = RecordValidator.validateForForm(bpDraft(note = "x".repeat(500)), bpKeys, "t", emptyList(), emptyList(), now)
        assertTrue(maxOk.errors.toString(), maxOk.isValid)
        assertEquals("x".repeat(500), (maxOk.values["note"] as FieldValue.Text).value)
        val withBreak = "x".repeat(249) + "\n" + "y".repeat(250)
        val res4 = RecordValidator.validateForForm(bpDraft(note = withBreak), bpKeys, "t", emptyList(), emptyList(), now)
        assertTrue(res4.errors.toString(), res4.isValid)
        assertEquals(withBreak, (res4.values["note"] as FieldValue.Text).value)
    }

    @Test
    fun validator_singleAndMultiOptions() {
        val keys = listOf(
            key("t", DATETIME, required = true),
            key("s", SINGLE_SELECT, "单选", required = false),
            key("m", MULTI_SELECT, "多选", required = true),
        )
        val opts = listOf(
            opt("o1", "s", "A"), opt("o2", "s", "B", disabled = true),
            opt("m1", "m", "X"), opt("m2", "m", "Y", disabled = true),
        )
        val draft = RecordDraft(
            dateTimes = mapOf("t" to nowIso),
            singles = mapOf("s" to "o1"),
            multis = mapOf("m" to setOf("m1")),
        )
        val res = RecordValidator.validateForForm(draft, keys, "t", opts, emptyList(), now)
        assertTrue(res.errors.toString(), res.isValid)
        assertEquals(listOf("m1"), (res.values["m"] as FieldValue.Multi).optionIds)

        val disabledNew = draft.copy(singles = mapOf("s" to "o2"), multis = mapOf("m" to setOf("m1")))
        val res2 = RecordValidator.validateForForm(disabledNew, keys, "t", opts, emptyList(), now)
        assertTrue(res2.errors.any { it.targetId == "s" && it.message.contains("已停用") })

        val original = mapOf(
            "m" to FieldValue.Multi(listOf("m2", "m1")),
            "s" to FieldValue.Single("o2"),
        )
        val keepOld = draft.copy(singles = mapOf("s" to "o2"), multis = mapOf("m" to setOf("m1", "m2")))
        val res3 = RecordValidator.validateForForm(keepOld, keys, "t", opts, emptyList(), now, original)
        assertTrue(res3.isValid)
    }

    @Test
    fun validator_drugRows_rules() {
        val keys = listOf(
            key("t", DATETIME, required = true),
            key("drugs", DRUG_ITEMS, "药品明细", required = true),
            key("note", TEXT, "备注"),
        )
        val drugs = listOf(
            drug("d1", "氨氯地平", "片", 1.0),
            drug("d2", "阿司匹林", "片", 1.0),
            drug("d3", "停用药", "片", 1.0, disabled = true),
        )
        val valid = RecordDraft(
            dateTimes = mapOf("t" to nowIso),
            texts = mapOf("note" to ""),
            drugRows = listOf(
                DrugRowDraft(id = "r1", drugId = "d1", quantityText = "1", state = QuantityState.MANUAL),
                DrugRowDraft(id = "r2", drugId = "d2", quantityText = "0.5", state = QuantityState.MANUAL),
                DrugRowDraft(id = "r3"),
            ),
            drugKeyId = "drugs",
        )
        val res = RecordValidator.validateForForm(valid, keys, "t", emptyList(), drugs, now)
        assertTrue(res.errors.toString(), res.isValid)
        assertEquals(2, (res.values["drugs"] as FieldValue.Drugs).items.size)

        val missingQty = valid.copy(drugRows = listOf(DrugRowDraft(id = "r1", drugId = "d1", quantityText = "")).map { it.copy(state = QuantityState.EMPTY) })
        val res2 = RecordValidator.validateForForm(missingQty, keys, "t", emptyList(), drugs, now)
        assertTrue(res2.errors.any { it.targetId == "r1" && it.message.contains("请填写数量") })

        val duplicate = valid.copy(drugRows = listOf(
            DrugRowDraft(id = "r1", drugId = "d1", quantityText = "1", state = QuantityState.MANUAL),
            DrugRowDraft(id = "r2", drugId = "d1", quantityText = "2", state = QuantityState.MANUAL),
        ))
        val res3 = RecordValidator.validateForForm(duplicate, keys, "t", emptyList(), drugs, now)
        assertTrue(res3.errors.any { it.targetId == "r2" && it.message.contains("已在本次记录中") })

        val noRows = valid.copy(drugRows = emptyList())
        val res4 = RecordValidator.validateForForm(noRows, keys, "t", emptyList(), drugs, now)
        assertTrue(res4.errors.any { it.targetId == "drugs" && it.message.contains("至少添加一种药品") })

        val disabledNew = valid.copy(drugRows = listOf(DrugRowDraft(id = "r1", drugId = "d3", quantityText = "1", state = QuantityState.MANUAL)))
        val res5 = RecordValidator.validateForForm(disabledNew, keys, "t", emptyList(), drugs, now)
        assertTrue(res5.errors.any { it.targetId == "r1" && it.message.contains("已停用") })
        val original = mapOf("drugs" to FieldValue.Drugs(listOf(DrugItemValue("d3", 1.0))))
        val res6 = RecordValidator.validateForForm(disabledNew, keys, "t", emptyList(), drugs, now, original)
        assertTrue(res6.isValid)

        val over = valid.copy(drugRows = List(31) { i -> DrugRowDraft(id = "x$i", drugId = "d1", quantityText = "1", state = QuantityState.MANUAL) })
        val res7 = RecordValidator.validateForForm(over, keys, "t", emptyList(), drugs, now)
        assertTrue(res7.errors.any { it.message.contains("30 种药品") })
    }

    @Test
    fun validator_drugRowPartialInput() {
        val keys = listOf(key("t", DATETIME, required = true), key("drugs", DRUG_ITEMS, required = true))
        val drugs = listOf(drug("d1", "A"))
        val draft = RecordDraft(
            dateTimes = mapOf("t" to nowIso),
            drugRows = listOf(
                DrugRowDraft(id = "r1", quantityText = "1", state = QuantityState.MANUAL),
                DrugRowDraft(id = "r2", drugId = "d1", quantityText = "", state = QuantityState.EMPTY),
            ),
            drugKeyId = "drugs",
        )
        val res = RecordValidator.validateForForm(draft, keys, "t", emptyList(), drugs, now)
        assertTrue(res.errors.any { it.targetId == "r1" && it.message.contains("请选择药品") })
        assertTrue(res.errors.any { it.targetId == "r2" && it.message.contains("请填写数量") })
    }

    // ---------------- Values / formatting -----------------

    @Test
    fun recordValues_roundtripAndEnrich() {
        val keys = listOf(
            key("t", DATETIME),
            key("n", NUMBER),
            key("txt", TEXT),
            key("s", SINGLE_SELECT),
            key("m", MULTI_SELECT),
            key("drugs", DRUG_ITEMS),
        )
        val values = mapOf(
            "t" to FieldValue.DateTime(nowIso),
            "n" to FieldValue.Num(2.5),
            "txt" to FieldValue.Text("备注"),
            "s" to FieldValue.Single("o1"),
            "m" to FieldValue.Multi(listOf("m1", "m2")),
            "drugs" to FieldValue.Drugs(listOf(DrugItemValue("d1", 1.5), DrugItemValue("d2", 2.0))),
        )
        val json = RecordValues.encode(values)
        val decoded = RecordValues.decode(json, keys)
        assertEquals(FieldValue.Num(2.5), decoded["n"])
        assertEquals(FieldValue.Multi(listOf("m1", "m2")), decoded["m"])
        assertEquals(2, (decoded["drugs"] as FieldValue.Drugs).items.size)
        val drugs = listOf(drug("d1", "氨氯地平", "片", 1.0), drug("d2", "阿司匹林", "片", 1.0))
        val enriched = RecordValues.enrichForExport(json, keys, drugs)
        val arr = enriched["drugs"] as kotlinx.serialization.json.JsonArray
        val first = arr[0] as kotlinx.serialization.json.JsonObject
        assertEquals("氨氯地平", first["drugName"]!!.toString().trim('"'))
        assertEquals("片", first["unit"]!!.toString().trim('"'))
        assertEquals("1.5", first["quantity"].toString())
    }

    @Test
    fun recordFormat_effectiveTimeAndCardSummary() {
        val keys = listOf(
            key("t", DATETIME),
            key("hi", NUMBER, "高压值", unit = "mmHg"),
            key("drugs", DRUG_ITEMS, "药品明细"),
            key("note", TEXT, "备注"),
        )
        val drugs = listOf(drug("d1", "氨氯地平"), drug("d2", "阿司匹林"), drug("d3", "二甲双胍"))
        val json = RecordValues.encode(
            mapOf(
                "t" to FieldValue.DateTime(nowIso),
                "hi" to FieldValue.Num(128.0),
                "drugs" to FieldValue.Drugs(listOf(DrugItemValue("d1", 1.0), DrugItemValue("d2", 1.0), DrugItemValue("d3", 2.0))),
                "note" to FieldValue.Text("早餐后"),
            )
        )
        val record = RecordEntity("r1", "f1", json, now - 1000, now - 500)
        assertEquals(now, RecordFormat.effectiveTimeMs(record, "t"))
        assertEquals(now - 1000, RecordFormat.effectiveTimeMs(record.copy(valuesJson = "{}"), "t"))
        val items = RecordFormat.cardItems(record, keys, "t", emptyList(), drugs)
        assertEquals("高压值", items[0].first)
        assertEquals("128 mmHg", items[0].second)
        assertEquals("药品明细", items[1].first)
        assertTrue(items[1].second.contains("氨氯地平 1 片"))
        assertTrue(items[1].second.contains("等 3 种药"))
        val search = RecordFormat.searchText(record, keys, "t", emptyList(), drugs)
        assertTrue(search.contains("氨氯地平"))
        assertTrue(search.contains("128"))
        assertTrue(search.contains("早餐后"))
        val single = record.copy(valuesJson = RecordValues.encode(mapOf("t" to FieldValue.DateTime(nowIso))))
        assertTrue(RecordFormat.cardItems(single, keys, "t", emptyList(), drugs).isEmpty())
    }

    @Test
    fun recordFormat_searchText_omitsUnitsAndStatusMarkersButKeepsNames() {
        val keys = listOf(
            key("t", DATETIME, "记录时间"),
            key("hi", NUMBER, "不应命中项目名", unit = "mmHg"),
            key("meal", SINGLE_SELECT, "餐次"),
            key("taste", MULTI_SELECT, "口味"),
            key("snack", SINGLE_SELECT, "加餐"),
            key("drugs", DRUG_ITEMS, "药品明细"),
            key("note", TEXT, "备注", multiline = true),
        )
        val options = listOf(
            opt("o-lunch", "meal", "午餐", disabled = true),
            opt("o-light", "taste", "清淡"),
            opt("o-oil", "taste", "少油"),
        )
        val drugs = listOf(
            drug("d1", "氨氯地平", "片", default = null, disabled = true),
            drug("d2", "阿司匹林", "片", default = null),
        )
        val values = linkedMapOf(
            "t" to FieldValue.DateTime("2026-12-26T12:30:00+08:00"),
            "hi" to FieldValue.Num(128.0),
            "meal" to FieldValue.Single("o-lunch"),
            "taste" to FieldValue.Multi(listOf("o-missing", "o-oil", "o-light"), listOf("少辣")),
            "snack" to FieldValue.Single("", "加餐"),
            "drugs" to FieldValue.Drugs(listOf(DrugItemValue("d1", 2.0), DrugItemValue("d2", 1.0))),
            "note" to FieldValue.Text("第一行\n第二行"),
        )
        val record = RecordEntity("r1", "f1", RecordValues.encode(values), now - 1000, now - 500)
        val search = RecordFormat.searchText(record, keys, "t", options, drugs)

        // 数字：规范值可搜，单位不参与搜索。
        assertTrue(search.contains("128"))
        assertFalse(search.contains("mmhg"))
        assertFalse(search.contains("128 mmhg"))
        // 单/多选：停用选项与仅本次名称按名称命中，不带停用/仅本次标记，不匹配内部 ID（含已不存在 ID）。
        assertTrue(search.contains("午餐"))
        assertTrue(search.contains("清淡"))
        assertTrue(search.contains("少油"))
        assertTrue(search.contains("少辣"))
        assertTrue(search.contains("加餐"))
        assertFalse(search.contains("已停用"))
        assertFalse(search.contains("仅本次"))
        assertFalse(search.contains("o-lunch"))
        assertFalse(search.contains("o-light"))
        assertFalse(search.contains("o-missing"))
        // 药品：仍按「药品名 数量 单位」可搜，停用药品不带停用标记。
        assertTrue(search.contains("氨氯地平"))
        assertTrue(search.contains("氨氯地平 2 片"))
        assertTrue(search.contains("阿司匹林 1 片"))
        assertFalse(search.contains("d1"))
        // 文本保留换行片段；项目名与字段名不参与。
        assertTrue(search.contains("第一行"))
        assertTrue(search.contains("第二行"))
        assertFalse(search.contains("不应命中项目名"))
        assertFalse(search.contains("餐次"))
        assertFalse(search.contains("药品明细"))

        // 展示/卡片口径不变：数字仍带单位、停用选项/药品仍带「（已停用）」标记。
        val cards = RecordFormat.cardItems(record, keys, "t", options, drugs)
        val cardText = cards.joinToString(" | ") { "${it.first}=${it.second}" }
        assertTrue(cardText.contains("128 mmHg"))
        assertTrue(cardText.contains("午餐（已停用）"))
        assertTrue(cardText.contains("氨氯地平 2 片（已停用）"))
    }
}
