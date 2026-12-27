package com.healthmanager.app.backup

import com.healthmanager.app.data.db.DrugEntity
import com.healthmanager.app.data.db.FormEntity
import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.data.db.OptionEntity
import com.healthmanager.app.data.db.ProjectItemEntity
import com.healthmanager.app.data.db.RecordEntity
import com.healthmanager.app.domain.Cell
import com.healthmanager.app.domain.ExtensionCodec
import com.healthmanager.app.domain.ExtensionField
import com.healthmanager.app.domain.ExtensionKinds
import com.healthmanager.app.domain.ExtensionRowValue
import com.healthmanager.app.domain.ExtensionSnapshot
import com.healthmanager.app.domain.FieldValue
import com.healthmanager.app.domain.KeyTypes
import com.healthmanager.app.domain.RecordValues
import com.healthmanager.app.domain.TimeUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExcelExtensionTest {
    private val t0 = TimeUtils.parseIsoMillis("2026-12-26T12:30:00+08:00")!!
    private val created = TimeUtils.parseIsoMillis("2026-12-26T12:31:00+08:00")!!

    private fun dishFields() = listOf(
        ExtensionField("f-name", "名称", ExtensionKinds.DICTIONARY, required = true),
        ExtensionField("f-qty", "数量", ExtensionKinds.NUMBER, required = true),
        ExtensionField("f-unit", "单位", ExtensionKinds.TEXT),
        ExtensionField("f-note", "备注", ExtensionKinds.TEXT, multiline = true),
    )

    private fun dishKey(snapshot: ExtensionSnapshot) = KeyEntity(
        id = "proj-dish", formId = "form-diet", name = "菜品明细", type = KeyTypes.EXTENSION,
        required = true, addMode = "temp", extensionJson = ExtensionCodec.encodeSnapshot(snapshot),
    )

    private fun dietStore(): StoreSnapshot {
        val form = FormEntity("form-diet", "饮食记录", "form", null, "proj-time", 0, t0, t0)
        val time = KeyEntity("proj-time", "form-diet", "记录时间", KeyTypes.DATETIME, required = true)
        val meal = KeyEntity("proj-meal", "form-diet", "餐次", KeyTypes.SINGLE_SELECT, required = true)
        val taste = KeyEntity("proj-taste", "form-diet", "口味", KeyTypes.MULTI_SELECT, addMode = "temp")
        val dish = dishKey(ExtensionSnapshot("type-dish", "菜品明细", 1, true, dishFields(), "temp"))
        val note = KeyEntity("proj-note", "form-diet", "备注", KeyTypes.TEXT)
        val options = listOf(
            OptionEntity("opt-breakfast", "proj-meal", "早餐", position = 0),
            OptionEntity("opt-lunch", "proj-meal", "午餐", position = 1),
            OptionEntity("opt-light", "proj-taste", "清淡", position = 0),
        )
        val items = listOf(
            ProjectItemEntity("item-egg", "proj-dish", "番茄炒蛋", position = 0),
            ProjectItemEntity("item-rice", "proj-dish", "米饭", position = 1),
            ProjectItemEntity("item-soup", "proj-dish", "紫菜蛋花汤", disabled = true, position = 2),
        )
        val values = linkedMapOf(
            "proj-time" to FieldValue.DateTime(TimeUtils.isoMillis(t0)),
            "proj-meal" to FieldValue.Single("opt-lunch"),
            "proj-taste" to FieldValue.Multi(listOf("opt-light"), listOf("少辣")),
            "proj-dish" to FieldValue.Extension(
                listOf(
                    ExtensionRowValue("item-egg", null, mapOf("f-qty" to FieldValue.Num(1.0), "f-unit" to FieldValue.Text("份"))),
                    ExtensionRowValue(null, "清炒时蔬", mapOf("f-qty" to FieldValue.Num(1.0), "f-unit" to FieldValue.Text("份"), "f-note" to FieldValue.Text("少油"))),
                    ExtensionRowValue("item-rice", null, mapOf("f-qty" to FieldValue.Num(1.0), "f-unit" to FieldValue.Text("碗"))),
                )
            ),
            "proj-note" to FieldValue.Text("午餐后散步"),
        )
        val record = RecordEntity("rec-1", "form-diet", RecordValues.encode(values), created, created)
        return StoreSnapshot(
            forms = listOf(form),
            keys = listOf(time, meal, taste, dish, note),
            options = options,
            projectItems = items,
            records = listOf(record),
        )
    }

    @Test
    fun extensionMainAndDetailSheetsFollowV13Layout() {
        val store = dietStore()
        val index = SnapshotIndex(store)
        val sheets = BackupExcel.buildSheets(index, store.forms)
        assertEquals(listOf("饮食记录", "饮食记录_菜品明细"), sheets.map { it.name })

        val main = sheets[0]
        assertEquals(listOf("记录时间", "餐次", "口味", "菜品明细", "备注"), main.headers)
        val row = main.rows.single()
        assertEquals("2026-12-26 12:30", (row[0] as Cell.Text).value)
        assertEquals("午餐", (row[1] as Cell.Text).value)
        assertEquals("清淡、少辣", (row[2] as Cell.Text).value)
        assertEquals("番茄炒蛋 1 份；清炒时蔬 1 份 少油；米饭 1 碗", (row[3] as Cell.Text).value)
        assertEquals("午餐后散步", (row[4] as Cell.Text).value)

        val detail = sheets[1]
        assertEquals(listOf("日期", "时间点", "名称", "数量", "单位", "备注"), detail.headers)
        assertEquals(3, detail.rows.size)
        assertEquals("2026-12-26", (detail.rows[0][0] as Cell.Text).value)
        assertEquals("12:30", (detail.rows[0][1] as Cell.Text).value)
        assertEquals("番茄炒蛋", (detail.rows[0][2] as Cell.Text).value)
        assertEquals(1.0, (detail.rows[0][3] as Cell.Number).value, 0.0)
        assertEquals("份", (detail.rows[0][4] as Cell.Text).value)
        assertEquals("清炒时蔬", (detail.rows[1][2] as Cell.Text).value)
        assertEquals("少油", (detail.rows[1][5] as Cell.Text).value)
        assertEquals("米饭", (detail.rows[2][2] as Cell.Text).value)
        assertEquals("碗", (detail.rows[2][4] as Cell.Text).value)
    }

    @Test
    fun extensionDetailSheetIsHeaderOnlyWhenNoRows() {
        val base = dietStore()
        val emptyRecord = RecordEntity("rec-empty", "form-diet", "{}", created, created)
        val store = base.copy(records = listOf(emptyRecord))
        val index = SnapshotIndex(store)
        val sheets = BackupExcel.buildSheets(index, store.forms)
        assertEquals(2, sheets.size)
        assertTrue(sheets[1].name.endsWith("_菜品明细"))
        assertEquals(0, sheets[1].rows.size)
        assertEquals(listOf("日期", "时间点", "名称", "数量", "单位", "备注"), sheets[1].headers)
    }

    @Test
    fun mainHeaderCollisionAndDetailFieldCollisionAreDeduplicated() {
        val form = FormEntity("form-x", "记录", "form", null, null, 0, t0, t0)
        val timeNamed = KeyEntity("p-time", "form-x", "记录时间", KeyTypes.TEXT)
        val extFields = listOf(
            ExtensionField("f-name", "日期", ExtensionKinds.DICTIONARY, required = false),
            ExtensionField("f-qty", "数量", ExtensionKinds.NUMBER, unit = "份"),
        )
        val ext = KeyEntity(
            id = "p-ext", formId = "form-x", name = "明细", type = KeyTypes.EXTENSION,
            required = false, addMode = "save",
            extensionJson = ExtensionCodec.encodeSnapshot(ExtensionSnapshot("t-x", "明细类型", 1, true, extFields, "save")),
        )
        val items = listOf(ProjectItemEntity("i1", "p-ext", "鸡蛋", position = 0))
        val values = mapOf(
            "p-time" to FieldValue.Text("x"),
            "p-ext" to FieldValue.Extension(
                listOf(ExtensionRowValue("i1", null, mapOf("f-qty" to FieldValue.Num(1.0))))
            ),
        )
        val record = RecordEntity("r1", "form-x", RecordValues.encode(values), t0, t0)
        val index = SnapshotIndex(
            StoreSnapshot(forms = listOf(form), keys = listOf(timeNamed, ext), projectItems = items, records = listOf(record))
        )
        val sheets = BackupExcel.buildSheets(index, listOf(form))
        assertEquals(listOf("记录时间", "记录时间（项目）", "明细"), sheets[0].headers)
        assertEquals(listOf("日期", "时间点", "日期（字段）", "数量（份）"), sheets[1].headers)
    }

    @Test
    fun drugAndExtensionSheetsFollowProjectOrder() {
        val form = FormEntity("form-mix", "混合记录", "form", null, "p-time", 0, t0, t0)
        val time = KeyEntity("p-time", "form-mix", "记录时间", KeyTypes.DATETIME, required = true)
        val drug = KeyEntity("p-drug", "form-mix", "药品明细", KeyTypes.DRUG_ITEMS, required = true)
        val ext = KeyEntity(
            id = "p-ext", formId = "form-mix", name = "菜品明细", type = KeyTypes.EXTENSION,
            required = false, addMode = "save",
            extensionJson = ExtensionCodec.encodeSnapshot(
                ExtensionSnapshot("t-dish", "菜品明细", 1, true, dishFields(), "save")
            ),
        )
        val drugs = listOf(DrugEntity("d1", "form-mix", "氨氯地平", "片", 1.0, false, 0))
        val items = listOf(ProjectItemEntity("item-egg", "p-ext", "番茄炒蛋", position = 0))
        val values = mapOf(
            "p-time" to FieldValue.DateTime(TimeUtils.isoMillis(t0)),
            "p-drug" to FieldValue.Drugs(listOf(com.healthmanager.app.domain.DrugItemValue("d1", 1.0))),
            "p-ext" to FieldValue.Extension(listOf(ExtensionRowValue("item-egg", null, mapOf("f-qty" to FieldValue.Num(1.0))))),
        )
        val record = RecordEntity("r1", "form-mix", RecordValues.encode(values), t0, t0)
        val index = SnapshotIndex(
            StoreSnapshot(
                forms = listOf(form), keys = listOf(time, drug, ext), projectItems = items,
                drugs = drugs, records = listOf(record),
            )
        )
        val sheets = BackupExcel.buildSheets(index, listOf(form))
        assertEquals(listOf("混合记录", "混合记录_药品明细", "混合记录_菜品明细"), sheets.map { it.name })
        assertEquals(listOf("日期", "时间点", "药品种类及用量", "菜品明细"), sheets[0].headers)
    }
}
