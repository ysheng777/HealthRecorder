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
        val keys2 = bpKeys.map { if (it.id == "note") it.copy(multiline = false) else it }
        val res2 = RecordValidator.validateForForm(bpDraft(note = "a\nb"), keys2, "t", emptyList(), emptyList(), now)
        assertTrue(res2.errors.any { it.targetId == "note" })
        val res3 = RecordValidator.validateForForm(bpDraft(note = "x".repeat(501)), bpKeys, "t", emptyList(), emptyList(), now)
        assertTrue(res3.errors.any { it.targetId == "note" && it.message.contains("500") })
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
}
