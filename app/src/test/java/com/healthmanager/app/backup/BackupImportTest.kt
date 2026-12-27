package com.healthmanager.app.backup

import com.healthmanager.app.data.db.RecordEntity
import com.healthmanager.app.data.db.ReminderEntity
import com.healthmanager.app.domain.FieldValue
import com.healthmanager.app.domain.KeyTypes
import com.healthmanager.app.domain.Naming
import com.healthmanager.app.domain.RecordValues
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 导入执行测试（5.7.4 / B.9）：完整备份覆盖、单表单新增（ID 映射、重写引用、名称算法、presetType 冲突、追加末尾、
 * 保留时间戳、不改提醒）、预览、空备份清空、事务回滚与动态规则不追溯。
 */
class BackupImportTest {
    private fun mgr(store: FakeBackupStore) = BackupManager.forStore(store, "1.0.0") { Fixtures.FIXED_NOW }

    private fun obj(vararg pairs: Pair<String, kotlinx.serialization.json.JsonElement>): JsonObject = JsonObject(linkedMapOf(*pairs))

    // ------------------------------------------------------------------ full replace

    @Test
    fun fullBackupImportReplacesExistingDataAndPreservesIdsAndTimestamps() = runBlocking {
        val bytes = mgr(Fixtures.sampleStore()).exportAllJson().bytes

        // 目标库：旧数据（含旧表单/键/记录/提醒）
        val stale = StoreSnapshot(
            forms = listOf(Fixtures.form("stale-form", "旧表单", position = 0, createdAt = Fixtures.ms("2026-01-01T00:00:00+08:00"))),
            keys = listOf(Fixtures.key("stale-key", "stale-form", "旧键", KeyTypes.TEXT)),
            records = listOf(
                Fixtures.rec(
                    "stale-rec", "stale-form", Fixtures.ms("2026-01-01T00:00:00+08:00"),
                    values = linkedMapOf("stale-key" to FieldValue.Text("旧值")),
                ),
            ),
            reminders = listOf(Fixtures.reminder("stale-rem", "旧提醒", "stale-form", listOf("07:00"), listOf(1), true)),
        )
        val target = FakeBackupStore(stale)
        val manager = mgr(target)

        val session = manager.parseImport(bytes)
        // 预览
        val p = session.preview
        assertEquals("all", p.scope)
        assertTrue(p.includesData)
        assertEquals("1.0.0", p.appVersion)
        assertEquals(isoMillisAt(Fixtures.FIXED_NOW), p.exportedAt)
        assertEquals(3, p.formCount)
        assertEquals(9, p.recordCount)
        assertEquals(2, p.reminderCount)
        assertEquals(3, p.drugCount)
        assertEquals(2, p.comboCount)
        assertNull(p.singleFormOriginalName)
        assertNull(p.singleFormFinalName)
        assertFalse(p.singleFormPresetCleared)
        assertEquals(1, p.warnings.count { it.contains("启用中的提醒") })
        assertTrue(p.warnings.single().contains("1 条启用中的提醒"))
        // 解析阶段不改数据
        assertEquals(stale, target.snapshot())

        val result = manager.commitImport(session)
        assertTrue(result.message, result.success)
        assertTrue(result.fullReplace)
        assertNull(result.newFormId)
        assertTrue(result.message.contains("3 个表单"))
        assertTrue(result.message.contains("9 条记录"))
        assertTrue(result.message.contains("2 条提醒"))

        val snap = target.snapshot()
        // 旧数据全部清除；表单按备份数组顺序还原并重建 position
        assertEquals(listOf(Fixtures.FORM_BP, Fixtures.FORM_MED, Fixtures.FORM_BG), snap.forms.map { it.id })
        assertEquals(listOf(0, 1, 2), snap.forms.map { it.position })
        assertEquals(listOf("血压记录", "用药记录", "血糖记录"), snap.forms.map { it.name })
        assertEquals(listOf("blood_pressure", "medication", null), snap.forms.map { it.presetType })
        assertTrue(snap.forms.none { it.id == "stale-form" })
        assertTrue(snap.reminders.none { it.id == "stale-rem" })
        assertTrue(snap.records.none { it.id == "stale-rec" })
        assertTrue(snap.keys.none { it.id == "stale-key" })

        // 实体数量
        assertEquals(13, snap.keys.size) // 5 + 4 + 4
        assertEquals(6, snap.options.size) // 2 + 4
        assertEquals(3, snap.drugs.size)
        assertEquals(2, snap.combos.size)
        assertEquals(3, snap.comboItems.size)
        assertEquals(9, snap.records.size)
        assertEquals(2, snap.reminders.size)

        // 表单/键/选项/药品/组合：保留 ID、顺序、配置；键等时间戳取所属表单时间戳
        val bpCreated = Fixtures.ms("2026-12-20T09:00:00+08:00")
        val medCreated = Fixtures.ms("2026-12-20T09:05:00+08:00")
        val bgCreated = Fixtures.ms("2026-12-21T09:00:00+08:00")
        assertEquals(bpCreated, snap.forms[0].createdAt)
        assertEquals(bpCreated, snap.forms[0].updatedAt)
        assertEquals(medCreated, snap.forms[1].createdAt)
        assertEquals(bgCreated, snap.forms[2].createdAt)

        val bpTime = snap.keys.first { it.id == Fixtures.K_BP_TIME }
        assertEquals(Fixtures.FORM_BP, bpTime.formId)
        assertEquals("测量时间", bpTime.name)
        assertEquals(KeyTypes.DATETIME, bpTime.type)
        assertEquals("默认当前时间", bpTime.hint)
        assertTrue(bpTime.required)
        assertEquals(0, bpTime.position)
        assertEquals(bpCreated, bpTime.createdAt)
        assertEquals(bpCreated, bpTime.updatedAt)

        val sys = snap.keys.first { it.id == Fixtures.K_BP_SYS }
        assertEquals("mmHg", sys.unit)
        assertEquals(30.0, sys.minValue!!, 0.0)
        assertEquals(300.0, sys.maxValue!!, 0.0)
        assertEquals(1, sys.position)
        assertFalse(sys.multiline)

        val note = snap.keys.first { it.id == Fixtures.K_BP_NOTE }
        assertTrue(note.multiline)
        assertNull(note.unit)

        // 选项：保留 disabled 与顺序
        assertEquals(
            listOf(Fixtures.O_BEFORE, Fixtures.O_AFTER, Fixtures.O_FASTING, Fixtures.O_EXERCISE, Fixtures.O_BED, Fixtures.O_OLD),
            snap.options.map { it.id },
        )
        val oldOpt = snap.options.first { it.id == Fixtures.O_OLD }
        assertEquals("旧标签", oldOpt.label)
        assertTrue(oldOpt.disabled)
        assertEquals(3, oldOpt.position)
        assertEquals(Fixtures.K_BG_TAGS, oldOpt.keyId)
        assertFalse(snap.options.first { it.id == Fixtures.O_FASTING }.disabled)

        // 药品：顺序、单位、默认数量、停用
        assertEquals(listOf(Fixtures.D_AML, Fixtures.D_ASP, Fixtures.D_MET), snap.drugs.map { it.id })
        assertEquals(listOf("氨氯地平", "阿司匹林", "二甲双胍"), snap.drugs.map { it.name })
        assertEquals(listOf("片", "片", "粒"), snap.drugs.map { it.unit })
        assertEquals(listOf(1.0, 1.0, null), snap.drugs.map { it.defaultQuantity })
        assertEquals(listOf(false, false, true), snap.drugs.map { it.disabled })
        assertEquals(listOf(0, 1, 2), snap.drugs.map { it.position })
        assertTrue(snap.drugs.all { it.formId == Fixtures.FORM_MED })

        // 快捷组合：顺序与项、数量、新组合项 ID
        assertEquals(listOf("c-morning", "c-evening"), snap.combos.map { it.id })
        assertEquals(listOf("早间组合", "晚间组合"), snap.combos.map { it.name })
        assertEquals(listOf(0, 1), snap.combos.map { it.position })
        val morningItems = snap.comboItems.filter { it.comboId == "c-morning" }
        assertEquals(listOf(Fixtures.D_AML, Fixtures.D_ASP), morningItems.map { it.drugId })
        assertEquals(listOf(1.0, 1.0), morningItems.map { it.quantity })
        assertEquals(listOf(0, 1), morningItems.map { it.position })
        val eveningItems = snap.comboItems.filter { it.comboId == "c-evening" }
        assertEquals(listOf(Fixtures.D_AML), eveningItems.map { it.drugId })
        assertEquals(listOf(1.5), eveningItems.map { it.quantity })
        // 组合项在 JSON 中无 ID：导入生成新的唯一 ID，不复用旧测试夹具 ID
        val itemIds = snap.comboItems.map { it.id }
        assertEquals(3, itemIds.toSet().size)
        assertTrue(itemIds.none { it.startsWith("ci-") })

        // 记录：保留 ID/顺序/时间戳；valuesJson 存内部格式
        assertEquals(Fixtures.EXPECTED_RECORD_IDS, snap.records.map { it.id })
        val keysGrouped = snap.keys.groupBy { it.formId }
        fun decoded(recordId: String): Map<String, FieldValue> {
            val rec = snap.records.first { it.id == recordId }
            return RecordValues.decode(rec.valuesJson, keysGrouped.getValue(rec.formId))
        }

        val med1Raw = parseJsonObject(snap.records.first { it.id == Fixtures.R_MED_1 }.valuesJson)
        assertEquals(
            listOf(Fixtures.K_MED_TIME, Fixtures.K_MED_DRUGS, Fixtures.K_MED_WATER, Fixtures.K_MED_NOTE),
            med1Raw.keys.toList(),
        )
        val med1Lines = med1Raw.arr(Fixtures.K_MED_DRUGS).map { it.asObject() }
        // 内部格式：每行仅 {drugId, quantity}（无 drugName/unit 快照）
        assertEquals(listOf("drugId", "quantity"), med1Lines[0].keys.toList())
        assertEquals(Fixtures.D_AML, med1Lines[0].str("drugId"))
        assertEquals(1.0, med1Lines[0]["quantity"]!!.jsonPrimitive.double, 0.0)
        assertEquals(Fixtures.D_ASP, med1Lines[1].str("drugId"))
        // 数字为 JSON number；文本/日期为 string；多选为 string array
        assertEquals(200.0, med1Raw[Fixtures.K_MED_WATER]!!.jsonPrimitive.double, 0.0)
        assertTrue(med1Raw[Fixtures.K_MED_WATER]!!.jsonPrimitive.isString.not())
        assertEquals("2026-12-25T08:00:00+08:00", med1Raw.str(Fixtures.K_MED_TIME))
        assertEquals("早餐后服用", med1Raw.str(Fixtures.K_MED_NOTE))

        val med1Decoded = decoded(Fixtures.R_MED_1)
        assertEquals(Fixtures.ms("2026-12-25T08:05:00+08:00"), snap.records.first { it.id == Fixtures.R_MED_1 }.createdAt)
        assertEquals(Fixtures.ms("2026-12-25T08:10:00+08:00"), snap.records.first { it.id == Fixtures.R_MED_1 }.updatedAt)
        assertEquals(200.0, (med1Decoded[Fixtures.K_MED_WATER] as FieldValue.Num).value, 0.0)
        // 缺省键不写入
        assertEquals(listOf(Fixtures.K_MED_TIME, Fixtures.K_MED_DRUGS, Fixtures.K_MED_WATER, Fixtures.K_MED_NOTE), med1Decoded.keys.toList())
        assertFalse(parseJsonObject(snap.records.first { it.id == Fixtures.R_MED_4 }.valuesJson).containsKey(Fixtures.K_MED_TIME))
        assertFalse(parseJsonObject(snap.records.first { it.id == Fixtures.R_MED_3 }.valuesJson).containsKey(Fixtures.K_MED_NOTE))
        // 多选按选项顺序存储；单选存 ID
        val bg1Raw = parseJsonObject(snap.records.first { it.id == Fixtures.R_BG_1 }.valuesJson)
        assertEquals(listOf(Fixtures.O_FASTING, Fixtures.O_EXERCISE), bg1Raw.arr(Fixtures.K_BG_TAGS).map { it.jsonPrimitive.content })
        assertEquals(Fixtures.O_BEFORE, bg1Raw.str(Fixtures.K_BG_MEAL))

        // 提醒：原 ID/名称/关联/时间/星期/启用状态/时间戳；timesJson/weekdaysJson 为紧凑 JSON 数组
        val rem1 = snap.reminders.first { it.id == Fixtures.REM_1 }
        assertEquals("早晚降压药", rem1.name)
        assertEquals(Fixtures.FORM_BP, rem1.formId)
        assertEquals("""["08:00","20:00"]""", rem1.timesJson)
        assertEquals("[1,2,3,4,5,6,7]", rem1.weekdaysJson)
        assertTrue(rem1.enabled)
        assertEquals(Fixtures.ms("2026-12-20T09:10:00+08:00"), rem1.createdAt)
        assertEquals(Fixtures.ms("2026-12-20T09:10:00+08:00"), rem1.updatedAt)
        val rem2 = snap.reminders.first { it.id == Fixtures.REM_2 }
        assertEquals("周末提醒", rem2.name)
        assertNull(rem2.formId)
        assertEquals("""["09:30"]""", rem2.timesJson)
        assertEquals("[6,7]", rem2.weekdaysJson)
        assertFalse(rem2.enabled)

        // 覆盖后再导出应与原备份逐字节一致（相同固定时钟/版本；证明 ID、顺序、时间戳、值完整保留）
        val again = manager.exportAllJson()
        assertEquals(bytes.toString(Charsets.UTF_8), again.bytes.toString(Charsets.UTF_8))
    }

    @Test
    fun fullImportOfEmptyBackupClearsEverythingAndPreviewWarns() = runBlocking {
        val emptyBytes = mgr(FakeBackupStore()).exportAllJson().bytes
        val target = Fixtures.sampleStore()
        val manager = mgr(target)
        val session = manager.parseImport(emptyBytes)
        val p = session.preview
        assertEquals("all", p.scope)
        assertEquals(0, p.formCount)
        assertEquals(0, p.recordCount)
        assertEquals(0, p.reminderCount)
        assertEquals(0, p.drugCount)
        assertEquals(0, p.comboCount)
        assertTrue(p.warnings.any { it.contains("不包含任何表单") && it.contains("清空") })
        assertEquals(0, p.warnings.count { it.contains("启用中的提醒") })

        val r = manager.commitImport(session)
        assertTrue(r.success)
        assertTrue(r.fullReplace)
        assertTrue(r.message.contains("0 个表单"))
        val snap = target.snapshot()
        assertTrue(snap.forms.isEmpty() && snap.keys.isEmpty() && snap.options.isEmpty() && snap.drugs.isEmpty())
        assertTrue(snap.combos.isEmpty() && snap.comboItems.isEmpty() && snap.records.isEmpty() && snap.reminders.isEmpty())
    }

    @Test
    fun fullImportAcceptsHistoricValuesBeyondCurrentDynamicRules() = runBlocking {
        val base = parseJsonObject(mgr(Fixtures.sampleStore()).exportAllJson().bytes)
        val longNote = "历史长文本".repeat(120) // 600 字，超过当前单行/多行上限
        // rec-bp-1（记录索引 8）：历史值低于当前 min=30、未来时间、长文本、缺可选键；不走动态校验
        val mutated = base.updateRecord(8) { rec ->
            rec.with(
                "values",
                obj(
                    Fixtures.K_BP_TIME to jsonStr("2030-01-01T08:00:00+08:00"),
                    Fixtures.K_BP_SYS to jsonNum(12.5),
                    Fixtures.K_BP_NOTE to jsonStr(longNote),
                ),
            )
        }
        val target = FakeBackupStore()
        val manager = mgr(target)
        val session = manager.parseImport(mutated.toBytes())
        assertEquals("all", session.preview.scope)
        val r = manager.commitImport(session)
        assertTrue(r.message, r.success)

        val snap = target.snapshot()
        val rec = snap.records.first { it.id == Fixtures.R_BP_1 }
        val keys = snap.keys.filter { it.formId == Fixtures.FORM_BP }
        val decoded = RecordValues.decode(rec.valuesJson, keys)
        assertEquals(12.5, (decoded[Fixtures.K_BP_SYS] as FieldValue.Num).value, 0.0)
        assertEquals("2030-01-01T08:00:00+08:00", (decoded[Fixtures.K_BP_TIME] as FieldValue.DateTime).value)
        assertEquals(longNote, (decoded[Fixtures.K_BP_NOTE] as FieldValue.Text).value)
        assertFalse(decoded.containsKey(Fixtures.K_BP_DIA))
        assertFalse(decoded.containsKey(Fixtures.K_BP_PULSE))

        // 再导出仍可被自身校验，历史值保持
        val reparsed = BackupValidator.parseAndValidate(manager.exportAllJson().bytes)
        val reRec = reparsed.records.first { it.id == Fixtures.R_BP_1 }
        assertEquals(12.5, (reRec.values[Fixtures.K_BP_SYS] as FieldValue.Num).value, 0.0)
        assertEquals("2030-01-01T08:00:00+08:00", (reRec.values[Fixtures.K_BP_TIME] as FieldValue.DateTime).value)
        assertEquals(longNote, (reRec.values[Fixtures.K_BP_NOTE] as FieldValue.Text).value)
    }

    // ------------------------------------------------------------------ single form import

    @Test
    fun singleFormImportCreatesNewIdsMapsDrugRefsAndAppendsToEnd() = runBlocking {
        val source = Fixtures.sampleStore()
        val bytes = mgr(source).exportFormJson(Fixtures.FORM_MED, true).bytes

        val target = Fixtures.sampleStore()
        val before = target.snapshot()
        val manager = mgr(target)

        val session = manager.parseImport(bytes)
        val p = session.preview
        assertEquals("form", p.scope)
        assertTrue(p.includesData)
        assertEquals("1.0.0", p.appVersion)
        assertEquals(isoMillisAt(Fixtures.FIXED_NOW), p.exportedAt)
        assertEquals(1, p.formCount)
        assertEquals(4, p.recordCount)
        assertEquals(0, p.reminderCount)
        assertEquals(3, p.drugCount)
        assertEquals(2, p.comboCount)
        assertEquals("用药记录", p.singleFormOriginalName)
        assertEquals("用药记录 2", p.singleFormFinalName)
        assertTrue("本机已有 medication 预置表单 → presetType 置空", p.singleFormPresetCleared)
        assertTrue(p.warnings.any { it.contains("用药记录 2") })
        assertTrue(p.warnings.any { it.contains("预置类型置空") || it.contains("预设类型置空") })
        // 解析不改数据
        assertEquals(before, target.snapshot())

        val result = manager.commitImport(session)
        assertTrue(result.message, result.success)
        assertFalse(result.fullReplace)
        val newFormId = result.newFormId
        assertNotNull(newFormId)
        val newFormIdValue = newFormId!!
        assertTrue(result.message.contains("用药记录 2"))
        assertTrue(result.message.contains("4 条记录"))

        val after = target.snapshot()
        // 现有数据完全不变；新表单追加到末尾（position=3）
        assertEquals(4, after.forms.size)
        assertEquals(before.forms, after.forms.take(3))
        assertEquals(before.records, after.records.take(before.records.size))
        assertEquals(before.reminders, after.reminders)
        assertEquals(before.keys, after.keys.take(before.keys.size))
        assertEquals(before.options, after.options.take(before.options.size))
        assertEquals(before.drugs, after.drugs.take(before.drugs.size))
        assertEquals(before.combos, after.combos.take(before.combos.size))
        assertEquals(before.comboItems, after.comboItems.take(before.comboItems.size))

        val newForm = after.forms.first { it.id == newFormId }
        assertEquals("用药记录 2", newForm.name)
        assertEquals("pill", newForm.icon)
        assertNull("本机已有 medication → 导入表单 presetType 置空", newForm.presetType)
        assertEquals(3, newForm.position)
        assertEquals(Fixtures.ms("2026-12-20T09:05:00+08:00"), newForm.createdAt)
        assertEquals(Fixtures.ms("2026-12-20T09:05:00+08:00"), newForm.updatedAt)

        // 键：全部新 ID；映射内容/顺序；timeKeyId 重写为新键 ID
        val oldMedKeys = before.keys.filter { it.formId == Fixtures.FORM_MED }
        val oldIds = before.forms.map { it.id } + before.keys.map { it.id } + before.options.map { it.id } +
            before.drugs.map { it.id } + before.combos.map { it.id } + before.records.map { it.id } + before.reminders.map { it.id }
        val newKeys = after.keys.filter { it.formId == newFormId }
        assertEquals(4, newKeys.size)
        assertEquals(listOf("服药时间", "药品明细", "饮水量", "备注"), newKeys.map { it.name })
        assertEquals(listOf(0, 1, 2, 3), newKeys.map { it.position })
        assertTrue(newKeys.none { it.id in oldIds })
        assertEquals(4, newKeys.map { it.id }.toSet().size)
        assertEquals(newKeys[0].id, newForm.timeKeyId)
        assertEquals(KeyTypes.DATETIME, newKeys[0].type)
        assertTrue(newKeys[0].required)
        assertEquals("默认当前时间，可修改为过去时间", newKeys[0].hint)
        assertEquals(KeyTypes.DRUG_ITEMS, newKeys[1].type)
        assertEquals("ml", newKeys[2].unit)
        assertTrue(newKeys[3].multiline)
        newKeys.forEach {
            assertEquals(Fixtures.ms("2026-12-20T09:05:00+08:00"), it.createdAt)
            assertEquals(Fixtures.ms("2026-12-20T09:05:00+08:00"), it.updatedAt)
        }
        val keyIdByOld = oldMedKeys.zip(newKeys).associate { (o, n) -> o.id to n.id }

        // 药品：全部新 ID；名称/单位/默认数量/停用/顺序保留
        val newDrugs = after.drugs.filter { it.formId == newFormId }
        assertEquals(3, newDrugs.size)
        assertEquals(listOf("氨氯地平", "阿司匹林", "二甲双胍"), newDrugs.map { it.name })
        assertEquals(listOf("片", "片", "粒"), newDrugs.map { it.unit })
        assertEquals(listOf(1.0, 1.0, null), newDrugs.map { it.defaultQuantity })
        assertEquals(listOf(false, false, true), newDrugs.map { it.disabled })
        assertEquals(listOf(0, 1, 2), newDrugs.map { it.position })
        assertTrue(newDrugs.none { it.id in oldIds })
        assertEquals(3, newDrugs.map { it.id }.toSet().size)
        val newDrugIdByName = newDrugs.associate { it.name to it.id }

        // 组合：全部新 ID；项引用新药品 ID、顺序/数量保留
        val newCombos = after.combos.filter { it.formId == newFormId }
        assertEquals(listOf("早间组合", "晚间组合"), newCombos.map { it.name })
        assertEquals(listOf(0, 1), newCombos.map { it.position })
        assertTrue(newCombos.none { it.id in oldIds })
        val newItems = after.comboItems.filter { it.comboId in newCombos.map { it.id }.toSet() }
        assertEquals(3, newItems.size)
        assertTrue(newItems.none { it.id in oldIds })
        val morning = newCombos.first { it.name == "早间组合" }
        val evening = newCombos.first { it.name == "晚间组合" }
        val mItems = newItems.filter { it.comboId == morning.id }
        assertEquals(listOf(newDrugIdByName.getValue("氨氯地平"), newDrugIdByName.getValue("阿司匹林")), mItems.map { it.drugId })
        assertEquals(listOf(1.0, 1.0), mItems.map { it.quantity })
        assertEquals(listOf(0, 1), mItems.map { it.position })
        val eItems = newItems.filter { it.comboId == evening.id }
        assertEquals(listOf(newDrugIdByName.getValue("氨氯地平")), eItems.map { it.drugId })
        assertEquals(listOf(1.5), eItems.map { it.quantity })
        assertTrue(newItems.all { it.drugId in newDrugs.map { d -> d.id }.toSet() })

        // 记录：新 ID、新 formId、时间戳保留、valuesJson 重写键/选项/药品引用
        val newRecords = after.records.filter { it.formId == newFormId }
        assertEquals(4, newRecords.size)
        // 备份内记录顺序（有效时间升序）：med-4, med-1, med-2, med-3
        assertTrue(newRecords.map { it.id }.none { it in oldIds })
        assertEquals(4, newRecords.map { it.id }.toSet().size)
        val oldMedRecords = before.records.filter { it.formId == Fixtures.FORM_MED }.associateBy { it.id }
        // 记录顺序与备份一致（与来源记录按 id 对齐）
        val recOrder = listOf(Fixtures.R_MED_4, Fixtures.R_MED_1, Fixtures.R_MED_2, Fixtures.R_MED_3)
        recOrder.forEachIndexed { i, oldId ->
            assertEquals(oldMedRecords.getValue(oldId).createdAt, newRecords[i].createdAt)
            assertEquals(oldMedRecords.getValue(oldId).updatedAt, newRecords[i].updatedAt)
        }
        val timeKeyNew = keyIdByOld.getValue(Fixtures.K_MED_TIME)
        val drugsKeyNew = keyIdByOld.getValue(Fixtures.K_MED_DRUGS)
        val waterKeyNew = keyIdByOld.getValue(Fixtures.K_MED_WATER)
        val noteKeyNew = keyIdByOld.getValue(Fixtures.K_MED_NOTE)

        val v1 = parseJsonObject(newRecords[1].valuesJson) // R_MED_1
        assertEquals(listOf(timeKeyNew, drugsKeyNew, waterKeyNew, noteKeyNew), v1.keys.toList())
        assertEquals("2026-12-25T08:00:00+08:00", v1.str(timeKeyNew))
        assertEquals(200.0, v1[waterKeyNew]!!.jsonPrimitive.double, 0.0)
        assertEquals("早餐后服用", v1.str(noteKeyNew))
        val d1 = v1.arr(drugsKeyNew).map { it.asObject() }
        assertEquals(
            listOf(newDrugIdByName.getValue("氨氯地平"), newDrugIdByName.getValue("阿司匹林")),
            d1.map { it.str("drugId") },
        )
        assertEquals(listOf("drugId", "quantity"), d1[0].keys.toList())
        assertEquals(1.0, d1[0]["quantity"]!!.jsonPrimitive.double, 0.0)
        // 旧键/旧药品 ID 不得出现在新记录中
        oldMedKeys.forEach { old -> assertFalse(v1.containsKey(old.id)) }
        oldMedKeys.forEach { old -> assertFalse(v1.keys.any { it == old.id }) }
        assertTrue(d1.none { it.str("drugId") in before.drugs.map { d -> d.id } })

        // 三药记录：顺序（含停用药品）与数量保持
        val v3 = parseJsonObject(newRecords[3].valuesJson) // R_MED_3
        val d3 = v3.arr(drugsKeyNew).map { it.asObject() }
        assertEquals(
            listOf(
                newDrugIdByName.getValue("氨氯地平"),
                newDrugIdByName.getValue("阿司匹林"),
                newDrugIdByName.getValue("二甲双胍"),
            ),
            d3.map { it.str("drugId") },
        )
        assertEquals(listOf(1.0, 1.0, 0.5), d3.map { it["quantity"]!!.jsonPrimitive.double })
        // 缺省键不写入；无时间键的记录保持无时间键
        val v4 = parseJsonObject(newRecords[0].valuesJson) // R_MED_4
        assertFalse(v4.containsKey(timeKeyNew))
        assertEquals("忘记记录时间", v4.str(noteKeyNew))
        assertFalse(parseJsonObject(newRecords[3].valuesJson).containsKey(noteKeyNew))

        // 新表单可再次导出并通过校验（名称/置空后的 preset/记录）
        val reparsed = BackupValidator.parseAndValidate(manager.exportFormJson(newFormIdValue, true).bytes)
        assertEquals("用药记录 2", reparsed.forms.single().name)
        assertNull(reparsed.forms.single().presetType)
        assertEquals(4, reparsed.records.size)
        assertEquals(listOf("氨氯地平", "阿司匹林", "二甲双胍"), reparsed.forms.single().drugs.map { it.name })
    }

    @Test
    fun singleFormImportMapsOptionIdsAndNormalizesMultiSelectOrder() = runBlocking {
        val bytes = mgr(Fixtures.sampleStore()).exportFormJson(Fixtures.FORM_BG, true).bytes
        val target = Fixtures.sampleStore()
        val before = target.snapshot()
        val manager = mgr(target)

        val session = manager.parseImport(bytes)
        assertEquals("血糖记录", session.preview.singleFormOriginalName)
        assertEquals("血糖记录 2", session.preview.singleFormFinalName)
        assertFalse("本机无相同 presetType 冲突", session.preview.singleFormPresetCleared)
        assertTrue(session.preview.warnings.any { it.contains("血糖记录 2") })
        assertFalse(session.preview.warnings.any { it.contains("置空") })

        val result = manager.commitImport(session)
        assertTrue(result.message, result.success)
        val newFormId = result.newFormId!!
        val after = target.snapshot()
        val newForm = after.forms.first { it.id == newFormId }
        assertEquals("血糖记录 2", newForm.name)
        assertNull(newForm.presetType)
        assertEquals(3, newForm.position)
        assertEquals(Fixtures.ms("2026-12-21T09:00:00+08:00"), newForm.createdAt)

        val oldKeys = before.keys.filter { it.formId == Fixtures.FORM_BG }
        val newKeys = after.keys.filter { it.formId == newFormId }
        assertEquals(listOf("血糖值", "餐前/餐后", "标签", "备注"), newKeys.map { it.name })
        val oldToNewKey = oldKeys.zip(newKeys).associate { (o, n) -> o.id to n.id }
        val oldOptions = before.options.filter { it.keyId in oldKeys.map { k -> k.id }.toSet() }
        val newOptionIds = after.options.filter { it.keyId in newKeys.map { k -> k.id }.toSet() }.map { it.id }
        assertTrue(newOptionIds.none { it in oldOptions.map { o -> o.id } })
        assertEquals(6, newOptionIds.size)

        val oldMealKey = oldKeys.first { it.name == "餐前/餐后" }
        val oldTagsKey = oldKeys.first { it.name == "标签" }
        val newMealKey = newKeys.first { it.name == "餐前/餐后" }
        val newTagsKey = newKeys.first { it.name == "标签" }
        fun mappedOption(oldOptionId: String): String {
            val oldOpt = oldOptions.first { it.id == oldOptionId }
            val oldKey = oldKeys.first { it.id == oldOpt.keyId }
            val newKey = newKeys.first { it.name == oldKey.name }
            return after.options.filter { it.keyId == newKey.id }[oldOpt.position].id
        }
        // 单选项引用重写为同标签/同顺序的新选项 ID（不复用旧 ID）
        assertFalse(mappedOption(Fixtures.O_BEFORE) in oldOptions.map { it.id })

        val newRecords = after.records.filter { it.formId == newFormId }
        assertEquals(2, newRecords.size)
        val v1 = parseJsonObject(newRecords[0].valuesJson) // R_BG_1
        assertEquals(
            listOf(oldToNewKey.getValue(Fixtures.K_BG_SUGAR), oldToNewKey.getValue(Fixtures.K_BG_MEAL), oldToNewKey.getValue(Fixtures.K_BG_TAGS)),
            v1.keys.toList(),
        )
        assertEquals(5.8, v1[oldToNewKey.getValue(Fixtures.K_BG_SUGAR)]!!.jsonPrimitive.double, 0.0)
        assertEquals(mappedOption(Fixtures.O_BEFORE), v1.str(oldToNewKey.getValue(Fixtures.K_BG_MEAL)))
        // 多选：全部 ID 映射且按选项原顺序规整
        assertEquals(
            listOf(mappedOption(Fixtures.O_FASTING), mappedOption(Fixtures.O_EXERCISE)),
            v1.arr(oldToNewKey.getValue(Fixtures.K_BG_TAGS)).map { it.jsonPrimitive.content },
        )
        // 空备注不写入
        assertFalse(v1.containsKey(oldToNewKey.getValue(Fixtures.K_BG_NOTE)))
        // 新记录中不出现旧键/旧选项 ID
        oldKeys.forEach { k -> assertFalse(v1.containsKey(k.id)) }
        oldOptions.forEach { o -> assertFalse(v1.toString().contains(o.id)) }

        val v2 = parseJsonObject(newRecords[1].valuesJson) // R_BG_2
        assertEquals(mappedOption(Fixtures.O_AFTER), v2.str(oldToNewKey.getValue(Fixtures.K_BG_MEAL)))
        assertEquals(listOf(mappedOption(Fixtures.O_BED)), v2.arr(oldToNewKey.getValue(Fixtures.K_BG_TAGS)).map { it.jsonPrimitive.content })
        assertEquals("早餐后", v2.str(oldToNewKey.getValue(Fixtures.K_BG_NOTE)))

        // 现有表单/记录/提醒未改动
        assertEquals(before.forms, after.forms.take(3))
        assertEquals(before.records, after.records.take(before.records.size))
        assertEquals(before.reminders, after.reminders)
        // 选中的新选项确实归属新键
        assertTrue(after.options.any { it.id == mappedOption(Fixtures.O_BEFORE) && it.keyId == newMealKey.id })
        assertTrue(after.options.any { it.id == mappedOption(Fixtures.O_FASTING) && it.keyId == newTagsKey.id })
    }

    @Test
    fun singleFormImportRenamesWithSequenceAndTruncatesToTwentyChars() = runBlocking {
        val bytes = mgr(Fixtures.sampleStore()).exportFormJson(Fixtures.FORM_BP, true).bytes
        val target = Fixtures.sampleStore() // 已有「血压记录」+ blood_pressure
        val manager = mgr(target)

        // 第一次：血压记录 → 血压记录 2；presetType 冲突置空
        val s1 = manager.parseImport(bytes)
        assertEquals("血压记录", s1.preview.singleFormOriginalName)
        assertEquals("血压记录 2", s1.preview.singleFormFinalName)
        assertTrue(s1.preview.singleFormPresetCleared)
        val r1 = manager.commitImport(s1)
        assertTrue(r1.message, r1.success)
        val f1 = target.snapshot().forms.first { it.id == r1.newFormId }
        assertEquals("血压记录 2", f1.name)
        assertNull(f1.presetType)
        assertEquals(3, f1.position)

        // 第二次：血压记录 2 已占用 → 血压记录 3
        val s2 = manager.parseImport(bytes)
        assertEquals("血压记录 3", s2.preview.singleFormFinalName)
        assertTrue(s2.preview.singleFormPresetCleared)
        val r2 = manager.commitImport(s2)
        assertTrue(r2.message, r2.success)
        val f2 = target.snapshot().forms.first { it.id == r2.newFormId }
        assertEquals("血压记录 3", f2.name)
        assertEquals(4, f2.position)

        val snap = target.snapshot()
        assertEquals(5, snap.forms.size)
        assertEquals(listOf("血压记录", "用药记录", "血糖记录", "血压记录 2", "血压记录 3"), snap.forms.map { it.name })
        // 原「血压记录」未被修改
        val original = snap.forms.first { it.id == Fixtures.FORM_BP }
        assertEquals("血压记录", original.name)
        assertEquals("blood_pressure", original.presetType)
        assertEquals(0, original.position)
        // 每次导入都生成不同的新表单与记录 ID
        assertNotEquals(r1.newFormId, r2.newFormId)
        assertTrue(r1.newFormId != null && r2.newFormId != null)
        val importedFormIds = setOfNotNull(r1.newFormId, r2.newFormId)
        assertTrue(snap.records.filter { it.formId in importedFormIds }.map { it.id }.toSet().size == 6)

        // 20 字符名称：第二次导入 → 截断原名 + " 2"（总长 20）
        val longName = "一二三四五六七八九十一二三四五六七八九十"
        assertEquals(20, longName.length)
        val baseSnap = Fixtures.sampleSnapshot()
        val longForm = Fixtures.form("form-long", longName, position = 3, createdAt = Fixtures.ms("2026-12-22T09:00:00+08:00"))
        val longSource = FakeBackupStore(baseSnap.copy(forms = baseSnap.forms + longForm))
        val longBytes = mgr(longSource).exportFormJson("form-long", false).bytes

        val emptyTarget = FakeBackupStore()
        val lm = mgr(emptyTarget)
        val ls1 = lm.parseImport(longBytes)
        assertEquals(longName, ls1.preview.singleFormFinalName)
        assertFalse(ls1.preview.singleFormPresetCleared)
        val lr1 = lm.commitImport(ls1)
        assertTrue(lr1.success)

        val ls2 = lm.parseImport(longBytes)
        val expected = Naming.uniqueFormName(longName, listOf(longName), 20)
        assertEquals(expected, ls2.preview.singleFormFinalName)
        assertEquals(20, expected.length)
        assertEquals(longName.take(18) + " 2", expected)
        val lr2 = lm.commitImport(ls2)
        assertTrue(lr2.success)
        val out = emptyTarget.snapshot()
        assertEquals(listOf(longName, expected), out.forms.map { it.name })
        assertEquals(listOf(0, 1), out.forms.map { it.position })
        assertEquals(listOf(lr1.newFormId, lr2.newFormId), out.forms.map { it.id })
        assertTrue(out.forms.all { it.name.length <= 20 })
    }

    @Test
    fun singleFormImportPreservesPresetWithoutConflictAndHandlesStructureOnly() = runBlocking {
        val source = Fixtures.sampleStore()
        val sm = mgr(source)

        // 空目标 + 仅结构：名称不变、preset 保留、无记录
        val empty = FakeBackupStore()
        val m = mgr(empty)
        val structureBytes = sm.exportFormJson(Fixtures.FORM_BP, false).bytes
        val s = m.parseImport(structureBytes)
        assertEquals("form", s.preview.scope)
        assertFalse(s.preview.includesData)
        assertEquals(0, s.preview.recordCount)
        assertEquals("血压记录", s.preview.singleFormOriginalName)
        assertEquals("血压记录", s.preview.singleFormFinalName)
        assertFalse(s.preview.singleFormPresetCleared)
        assertTrue(s.preview.warnings.any { it.contains("仅包含表单结构") })
        val r = m.commitImport(s)
        assertTrue(r.message, r.success)
        assertFalse(r.fullReplace)
        assertTrue(r.message.contains("表单结构"))
        assertTrue(r.message.contains("血压记录"))
        val snap = empty.snapshot()
        assertEquals(1, snap.forms.size)
        val f = snap.forms.single()
        assertEquals(r.newFormId, f.id)
        assertEquals("血压记录", f.name)
        assertEquals("blood_pressure", f.presetType)
        assertEquals(0, f.position)
        assertEquals(5, snap.keys.size)
        assertEquals(5, snap.keys.map { it.id }.toSet().size)
        assertEquals(snap.keys.first { it.name == "测量时间" }.id, f.timeKeyId)
        assertTrue(snap.records.isEmpty())
        assertTrue(snap.reminders.isEmpty())
        assertTrue(snap.drugs.isEmpty() && snap.combos.isEmpty() && snap.options.isEmpty())

        // 同名但本机无同 presetType：仅重命名，preset 保留
        val target2 = FakeBackupStore(
            StoreSnapshot(forms = listOf(Fixtures.form("other", "血压记录", icon = "form", position = 0))),
        )
        val m2 = mgr(target2)
        val s2 = m2.parseImport(sm.exportFormJson(Fixtures.FORM_BP, true).bytes)
        assertEquals("血压记录 2", s2.preview.singleFormFinalName)
        assertFalse(s2.preview.singleFormPresetCleared)
        val r2 = m2.commitImport(s2)
        assertTrue(r2.success)
        val nf2 = target2.snapshot().forms.first { it.id == r2.newFormId }
        assertEquals("血压记录 2", nf2.name)
        assertEquals("blood_pressure", nf2.presetType)
        assertEquals(1, nf2.position)
        assertEquals(3, target2.snapshot().records.count { it.formId == r2.newFormId })

        // 名称不冲突但本机已有相同 presetType：名称不变、preset 置空
        val target3 = FakeBackupStore(
            StoreSnapshot(
                forms = listOf(Fixtures.form("old-bp", "旧血压", icon = "form", presetType = "blood_pressure", position = 0)),
            ),
        )
        val m3 = mgr(target3)
        val s3 = m3.parseImport(sm.exportFormJson(Fixtures.FORM_BP, true).bytes)
        assertEquals("血压记录", s3.preview.singleFormFinalName)
        assertTrue(s3.preview.singleFormPresetCleared)
        assertTrue(s3.preview.warnings.any { it.contains("预置类型置空") || it.contains("预设类型置空") })
        val r3 = m3.commitImport(s3)
        assertTrue(r3.success)
        val nf3 = target3.snapshot().forms.first { it.id == r3.newFormId }
        assertEquals("血压记录", nf3.name)
        assertNull(nf3.presetType)
        assertEquals(1, nf3.position)
        assertEquals(listOf("旧血压", "血压记录"), target3.snapshot().forms.map { it.name })
    }

    @Test
    fun singleFormWithNoRecordsStillImportsAsEmptyForm() = runBlocking {
        val emptyRecordsSnap = Fixtures.sampleSnapshot().copy(records = emptyList())
        val src = FakeBackupStore(emptyRecordsSnap)
        val bytes = mgr(src).exportFormJson(Fixtures.FORM_MED, true).bytes

        val target = FakeBackupStore()
        val m = mgr(target)
        val s = m.parseImport(bytes)
        assertTrue(s.preview.includesData)
        assertEquals(0, s.preview.recordCount)
        assertEquals("用药记录", s.preview.singleFormFinalName)
        assertTrue(s.preview.warnings.any { it.contains("不包含记录") })
        val r = m.commitImport(s)
        assertTrue(r.message, r.success)
        assertTrue(r.message.contains("0 条记录"))
        val snap = target.snapshot()
        assertEquals(1, snap.forms.size)
        assertTrue(snap.records.isEmpty())
        assertEquals(4, snap.keys.size) // 服药时间、药品明细、饮水量、备注
        assertEquals(3, snap.drugs.size)
        assertEquals(2, snap.combos.size)
        assertEquals(3, snap.comboItems.size)
    }

    @Test
    fun commitRecomputesNameAgainstCurrentDatabaseWhenPreviewIsStale() = runBlocking {
        val bytes = mgr(Fixtures.sampleStore()).exportFormJson(Fixtures.FORM_BP, true).bytes
        val target = Fixtures.sampleStore()
        val manager = mgr(target)
        val session = manager.parseImport(bytes)
        assertEquals("血压记录 2", session.preview.singleFormFinalName)
        // 预览后、提交前本机又出现占用名「血压记录 2」
        target.insertAll(
            StoreSnapshot(forms = listOf(Fixtures.form("late-form", "血压记录 2", position = 3))),
        )
        val r = manager.commitImport(session)
        assertTrue(r.message, r.success)
        val newForm = target.snapshot().forms.first { it.id == r.newFormId }
        assertEquals("预览过期时以提交时的本机状态重新计算名称", "血压记录 3", newForm.name)
        assertEquals(4, newForm.position)
    }

    // ------------------------------------------------------------------ rollback / misc

    @Test
    fun commitFailureRollsBackAndReturnsFailureResult() = runBlocking {
        val source = mgr(Fixtures.sampleStore())
        val fullBytes = source.exportAllJson().bytes
        val singleBytes = source.exportFormJson(Fixtures.FORM_MED, true).bytes

        // 完整覆盖：清空后 insertAll 直接失败 → 回滚
        val target = Fixtures.sampleStore()
        val before = target.snapshot()
        val manager = mgr(target)
        val fullSession = manager.parseImport(fullBytes)
        target.failNextInsert = true
        val r1 = manager.commitImport(fullSession)
        assertFalse(r1.success)
        assertFalse(r1.fullReplace)
        assertNull(r1.newFormId)
        assertTrue(r1.message.contains("失败") || r1.message.contains("未修改"))
        assertEquals("失败后现有数据必须完整保留", before, target.snapshot())

        // 部分写入后失败 → 仍回滚
        target.failHalfwayNextInsert = true
        val r2 = manager.commitImport(fullSession)
        assertFalse(r2.success)
        assertEquals(before, target.snapshot())

        // 故障恢复后可正常导入
        val r3 = manager.commitImport(fullSession)
        assertTrue(r3.message, r3.success)
        assertTrue(r3.fullReplace)
        assertEquals(3, target.snapshot().forms.size)
        assertEquals(9, target.snapshot().records.size)

        // 单表单：失败回滚且不产生半成品表单/记录；重试成功
        val target2 = Fixtures.sampleStore()
        val before2 = target2.snapshot()
        val m2 = mgr(target2)
        val singleSession = m2.parseImport(singleBytes)
        target2.failHalfwayNextInsert = true
        val s1 = m2.commitImport(singleSession)
        assertFalse(s1.success)
        assertFalse(s1.fullReplace)
        assertNull(s1.newFormId)
        assertEquals(before2, target2.snapshot())
        val s2 = m2.commitImport(singleSession)
        assertTrue(s2.message, s2.success)
        assertNotNull(s2.newFormId)
        assertEquals(4, target2.snapshot().forms.size)
        assertEquals(4, target2.snapshot().records.count { it.formId == s2.newFormId })
        assertEquals(before2.reminders, target2.snapshot().reminders)
        assertEquals(before2.forms, target2.snapshot().forms.take(3))
    }

    @Test
    fun legacyCommaSeparatedReminderColumnsExportAsJsonArraysAndImportBack() = runBlocking {
        val snap = Fixtures.sampleSnapshot()
        val legacy = ReminderEntity(
            id = "rem-legacy",
            name = "旧格式提醒",
            formId = null,
            timesJson = "07:15,21:45",
            weekdaysJson = "1, 3, 5",
            enabled = true,
            createdAt = Fixtures.ms("2026-12-20T09:20:00+08:00"),
            updatedAt = Fixtures.ms("2026-12-20T09:20:00+08:00"),
        )
        val src = FakeBackupStore(snap.copy(reminders = listOf(legacy)))
        val sm = mgr(src)
        val json = parseJsonObject(sm.exportAllJson().bytes)
        val rem = json.arr("reminders").single().asObject()
        assertEquals("""["07:15","21:45"]""", rem.arr("times").toString())
        assertEquals("[1,3,5]", rem.arr("weekdays").toString())

        // 导入后按约定写回紧凑 JSON 数组
        val target = FakeBackupStore()
        val tm = mgr(target)
        val session = tm.parseImport(sm.exportAllJson().bytes)
        val r = tm.commitImport(session)
        assertTrue(r.message, r.success)
        val saved = target.snapshot().reminders.single()
        assertEquals("""["07:15","21:45"]""", saved.timesJson)
        assertEquals("[1,3,5]", saved.weekdaysJson)
        assertTrue(saved.enabled)
        assertNull(saved.formId)
    }
}
