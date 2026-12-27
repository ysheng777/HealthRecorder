package com.healthmanager.app.domain

import com.healthmanager.app.data.db.FormEntity
import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.data.db.OptionEntity
import com.healthmanager.app.data.db.ProjectItemEntity
import com.healthmanager.app.data.db.RecordEntity
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionCoreTest {
    private val now = TimeUtils.parseIsoMillis("2026-12-26T13:00:00+08:00")!!

    private fun dietFields(): List<ExtensionField> = listOf(
        ExtensionField("f-name", "名称", ExtensionKinds.DICTIONARY, required = true),
        ExtensionField("f-qty", "数量", ExtensionKinds.NUMBER, required = true),
        ExtensionField("f-unit", "单位", ExtensionKinds.TEXT),
        ExtensionField("f-note", "备注", ExtensionKinds.TEXT, multiline = true),
    )

    private fun dietSnapshot(variableRows: Boolean = true, addMode: String = "temp") = ExtensionSnapshot(
        typeId = "type-dish-01",
        typeName = "菜品明细",
        typeVersion = 1,
        variableRows = variableRows,
        fields = dietFields(),
        addMode = addMode,
    )

    private fun dietKey(
        id: String = "k-dish",
        required: Boolean = true,
        addMode: String = "temp",
        snapshot: ExtensionSnapshot = dietSnapshot(addMode = addMode),
    ) = KeyEntity(
        id = id,
        formId = "form-diet",
        name = "菜品明细",
        type = KeyTypes.EXTENSION,
        required = required,
        addMode = addMode,
        extensionJson = ExtensionCodec.encodeSnapshot(snapshot),
    )

    private fun dishItems(projectId: String = "k-dish") = listOf(
        ProjectItemEntity("item-egg", projectId, "番茄炒蛋", position = 0),
        ProjectItemEntity("item-rice", projectId, "米饭", position = 1),
        ProjectItemEntity("item-soup", projectId, "紫菜蛋花汤", disabled = true, position = 2),
    )

    @Test
    fun typeValidation_acceptsTemplateAndRejectsInvalid() {
        assertNull(ExtensionLogic.validateTypeName("菜品明细", emptyList()))
        assertNotNull(ExtensionLogic.validateTypeName("药品明细", emptyList()))
        assertNotNull(ExtensionLogic.validateTypeName("  ", emptyList()))
        assertNotNull(ExtensionLogic.validateTypeName("菜品明细", listOf("菜品明细")))
        assertNull(ExtensionLogic.validateFields(dietFields()))
        assertNotNull(ExtensionLogic.validateFields(emptyList()))
        assertNotNull(
            ExtensionLogic.validateFields(
                dietFields() + ExtensionField("f-dict2", "第二个字典", ExtensionKinds.DICTIONARY),
            )
        )
        assertNotNull(
            ExtensionLogic.validateFields(
                listOf(
                    ExtensionField("f1", "名称", ExtensionKinds.DICTIONARY),
                    ExtensionField("f2", "名称", ExtensionKinds.TEXT),
                )
            )
        )
        assertNotNull(
            ExtensionLogic.validateFields(
                listOf(ExtensionField("f1", "口味", ExtensionKinds.SINGLE_SELECT, options = emptyList())),
            )
        )
        assertNotNull(
            ExtensionLogic.validateFields(
                listOf(
                    ExtensionField(
                        "f1", "口味", ExtensionKinds.SINGLE_SELECT,
                        options = listOf(ExtensionOption("o1", "清淡"), ExtensionOption("o2", "清淡")),
                    )
                )
            )
        )
        assertNotNull(
            ExtensionLogic.validateFields(
                listOf(ExtensionField("f1", "数量", ExtensionKinds.NUMBER, min = 10.0, max = 1.0)),
            )
        )
    }

    @Test
    fun snapshotCodec_roundTripsFieldsAndOptions() {
        val fields = dietFields() + ExtensionField(
            "f-taste", "口味", ExtensionKinds.MULTI_SELECT,
            options = listOf(ExtensionOption("o-light", "清淡"), ExtensionOption("o-spicy", "微辣")),
        )
        val snapshot = dietSnapshot().copy(fields = fields)
        val json = ExtensionCodec.encodeSnapshot(snapshot)
        val decoded = ExtensionCodec.decodeSnapshot(json)
        assertEquals(snapshot, decoded)
        assertTrue(decoded!!.hasDictionary)
        assertEquals("f-name", decoded.dictionaryField?.id)
    }

    @Test
    fun recordValues_roundTripTempAndExtension() {
        val singleKey = KeyEntity("k-single", "f", "餐次", KeyTypes.SINGLE_SELECT, addMode = "temp")
        val multiKey = KeyEntity("k-multi", "f", "口味", KeyTypes.MULTI_SELECT, addMode = "temp")
        val extensionKey = dietKey()
        val keys = listOf(singleKey, multiKey, extensionKey)
        val values = linkedMapOf(
            singleKey.id to FieldValue.Single("", "加餐"),
            multiKey.id to FieldValue.Multi(listOf("o-light"), listOf("少辣", "少盐")),
            extensionKey.id to FieldValue.Extension(
                listOf(
                    ExtensionRowValue("item-egg", null, mapOf("f-qty" to FieldValue.Num(1.0), "f-unit" to FieldValue.Text("份"))),
                    ExtensionRowValue(null, "清炒时蔬", mapOf("f-qty" to FieldValue.Num(1.0), "f-note" to FieldValue.Text("少油"))),
                )
            ),
        )
        val encoded = RecordValues.encode(values)
        val decoded = RecordValues.decode(encoded, keys)
        assertEquals(FieldValue.Single("", "加餐"), decoded[singleKey.id])
        assertEquals(FieldValue.Multi(listOf("o-light"), listOf("少辣", "少盐")), decoded[multiKey.id])
        val ext = decoded[extensionKey.id] as FieldValue.Extension
        assertEquals(2, ext.rows.size)
        assertEquals("item-egg", ext.rows[0].itemId)
        assertEquals("清炒时蔬", ext.rows[1].itemName)
        assertEquals("少油", (ext.rows[1].values["f-note"] as FieldValue.Text).value)
    }

    @Test
    fun validator_extensionRows_acceptsSavedAndTempRows() {
        val key = dietKey()
        val items = dishItems()
        val draft = RecordDraft(
            extensionRows = mapOf(
                key.id to listOf(
                    ExtensionRowDraft(
                        id = "row1", itemId = "item-egg",
                        numbers = mapOf("f-qty" to "1"), texts = mapOf("f-unit" to "份"),
                    ),
                    ExtensionRowDraft(
                        id = "row2", itemName = "清炒时蔬",
                        numbers = mapOf("f-qty" to "1"), texts = mapOf("f-unit" to "份", "f-note" to "少油"),
                    ),
                )
            )
        )
        val result = RecordValidator.validate(draft, listOf(key), emptyList(), emptyList(), now, null, null, items)
        assertTrue(result.errors.toString(), result.isValid)
        val value = result.values[key.id] as FieldValue.Extension
        assertEquals(2, value.rows.size)
        assertEquals("item-egg", value.rows[0].itemId)
        assertNull(value.rows[1].itemId)
        assertEquals("清炒时蔬", value.rows[1].itemName)
    }

    @Test
    fun validator_extensionRequiredAndFieldErrors() {
        val key = dietKey()
        val items = dishItems()
        // Empty required project: top-level error.
        val empty = RecordValidator.validate(RecordDraft(extensionRows = mapOf(key.id to listOf(ExtensionRowDraft(id = "r")))), listOf(key), emptyList(), emptyList(), now, null, null, items)
        assertFalse(empty.isValid)
        assertTrue(empty.errors.any { it.targetId == key.id && it.message.contains("请至少填写一行") })

        // Non-empty row missing required quantity and with invalid number.
        val bad = RecordValidator.validate(
            RecordDraft(
                extensionRows = mapOf(
                    key.id to listOf(
                        ExtensionRowDraft(id = "r1", itemId = "item-egg", numbers = mapOf("f-qty" to "")),
                        ExtensionRowDraft(id = "r2", itemId = "item-rice", numbers = mapOf("f-qty" to "abc")),
                    )
                )
            ),
            listOf(key), emptyList(), emptyList(), now, null, null, items,
        )
        assertFalse(bad.isValid)
        assertTrue(bad.errors.any { it.targetId == "r1" && it.message.contains("请填写「数量」") })
        assertTrue(bad.errors.any { it.targetId == "r2" && it.message.contains("请输入数字") })
    }

    @Test
    fun validator_extensionDisabledItemOnlyAllowedForOriginalRow() {
        val key = dietKey()
        val items = dishItems()
        val draft = RecordDraft(
            extensionRows = mapOf(
                key.id to listOf(
                    ExtensionRowDraft(id = "r1", itemId = "item-soup", numbers = mapOf("f-qty" to "1")),
                )
            )
        )
        val rejected = RecordValidator.validate(draft, listOf(key), emptyList(), emptyList(), now, null, null, items)
        assertFalse(rejected.isValid)
        assertTrue(rejected.errors.any { it.message.contains("已停用") })

        val original = mapOf(
            key.id to FieldValue.Extension(
                listOf(ExtensionRowValue(itemId = "item-soup", values = mapOf("f-qty" to FieldValue.Num(1.0))))
            )
        )
        val accepted = RecordValidator.validate(draft, listOf(key), emptyList(), emptyList(), now, null, original, items)
        assertTrue(accepted.errors.toString(), accepted.isValid)
    }

    @Test
    fun validator_fixedRowRejectsMoreThanOneNonEmptyRow() {
        val key = dietKey(snapshot = dietSnapshot(variableRows = false))
        val items = dishItems()
        val draft = RecordDraft(
            extensionRows = mapOf(
                key.id to listOf(
                    ExtensionRowDraft(id = "r1", itemId = "item-egg", numbers = mapOf("f-qty" to "1")),
                    ExtensionRowDraft(id = "r2", itemId = "item-rice", numbers = mapOf("f-qty" to "1")),
                )
            )
        )
        val result = RecordValidator.validate(draft, listOf(key), emptyList(), emptyList(), now, null, null, items)
        assertFalse(result.isValid)
        assertTrue(result.errors.any { it.message.contains("固定 1 行") })
    }

    @Test
    fun validator_baseSingleAndMultiTempValues() {
        val single = KeyEntity("k-single", "f", "餐次", KeyTypes.SINGLE_SELECT, addMode = "temp")
        val multi = KeyEntity("k-multi", "f", "口味", KeyTypes.MULTI_SELECT, addMode = "temp")
        val options = listOf(
            OptionEntity("o-light", "k-multi", "清淡", position = 0),
            OptionEntity("o-oil", "k-multi", "少油", position = 1),
        )
        val draft = RecordDraft(
            singles = mapOf(single.id to null),
            singleTemps = mapOf(single.id to "加餐"),
            multis = mapOf(multi.id to setOf("o-oil", "o-light")),
            multiTemps = mapOf(multi.id to listOf("少辣")),
        )
        val result = RecordValidator.validate(draft, listOf(single, multi), options, emptyList(), now)
        assertTrue(result.errors.toString(), result.isValid)
        assertEquals(FieldValue.Single("", "加餐"), result.values[single.id])
        assertEquals(FieldValue.Multi(listOf("o-light", "o-oil"), listOf("少辣")), result.values[multi.id])
    }

    @Test
    fun recordFormat_extensionCardAndSearch() {
        val key = dietKey()
        val items = dishItems()
        val values = mapOf(
            key.id to FieldValue.Extension(
                listOf(
                    ExtensionRowValue("item-egg", null, mapOf("f-qty" to FieldValue.Num(1.0), "f-unit" to FieldValue.Text("份"))),
                    ExtensionRowValue(null, "清炒时蔬", mapOf("f-qty" to FieldValue.Num(1.0), "f-unit" to FieldValue.Text("份"), "f-note" to FieldValue.Text("少油"))),
                    ExtensionRowValue("item-soup", null, mapOf("f-qty" to FieldValue.Num(1.0))),
                )
            )
        )
        val record = RecordEntity("rec-1", "form-diet", RecordValues.encode(values), now, now)
        val cards = RecordFormat.cardItems(record, listOf(key), null, emptyList(), emptyList(), items)
        assertEquals(1, cards.size)
        assertEquals("菜品明细", cards[0].first)
        val summary = cards[0].second
        assertTrue(summary.contains("番茄炒蛋 1 份"))
        assertTrue(summary.contains("清炒时蔬"))
        assertTrue(summary.contains("等 3 行"))
        assertFalse(summary.contains("紫菜蛋花汤"))
        val full = RecordFormat.formatExtensionSummary(
            key,
            (RecordValues.decode(record.valuesJson, listOf(key))[key.id] as FieldValue.Extension).rows,
            items,
            markDisabled = true,
        )
        assertTrue(full.contains("紫菜蛋花汤（已停用）"))

        val search = RecordFormat.searchText(record, listOf(key), null, emptyList(), emptyList(), items)
        assertTrue(search.contains("清炒时蔬"))
        assertTrue(search.contains("少油"))
        assertTrue(search.contains("紫菜蛋花汤"))
        assertFalse(search.contains("菜品明细"))
    }

    @Test
    fun recordDocumentBuilder_emitsExtensionDetailsAndExcludesFromFields() {
        val form = FormEntity("form-diet", "饮食记录", "form", null, "proj-time", 0, now, now)
        val time = KeyEntity("proj-time", "form-diet", "记录时间", KeyTypes.DATETIME, required = true)
        val meal = KeyEntity("proj-meal", "form-diet", "餐次", KeyTypes.SINGLE_SELECT, required = true)
        val taste = KeyEntity("proj-taste", "form-diet", "口味", KeyTypes.MULTI_SELECT, addMode = "temp")
        val dish = dietKey(id = "proj-dish")
        val note = KeyEntity("proj-note", "form-diet", "备注", KeyTypes.TEXT)
        val keys = listOf(time, meal, taste, dish, note)
        val items = dishItems(projectId = "proj-dish")
        val values = linkedMapOf(
            time.id to FieldValue.DateTime("2026-12-26T12:30:00+08:00"),
            meal.id to FieldValue.Single("opt-lunch"),
            taste.id to FieldValue.Multi(listOf("opt-light"), listOf("少辣")),
            dish.id to FieldValue.Extension(
                listOf(
                    ExtensionRowValue("item-egg", null, mapOf("f-qty" to FieldValue.Num(1.0), "f-unit" to FieldValue.Text("份"))),
                    ExtensionRowValue(null, "清炒时蔬", mapOf("f-qty" to FieldValue.Num(1.0), "f-note" to FieldValue.Text("少油"))),
                )
            ),
            note.id to FieldValue.Text("午餐后散步"),
        )
        val record = RecordEntity("rec-1", form.id, RecordValues.encode(values), now, now)
        val doc = RecordDocumentBuilder.build(form, record, keys, emptyList(), emptyList(), items)
        assertEquals("rec-1", doc["recordId"]!!.jsonPrimitive.content)
        assertEquals("form-diet", doc["formId"]!!.jsonPrimitive.content)
        assertTrue(doc["drugDetailProjectId"] is kotlinx.serialization.json.JsonNull)
        assertEquals(0, doc["drugItems"]!!.jsonArray.size)
        val fields = doc["fields"]!!.jsonObject
        assertTrue(fields.containsKey("proj-time"))
        assertTrue(fields.containsKey("proj-meal"))
        assertTrue(fields.containsKey("proj-taste"))
        assertTrue(fields.containsKey("proj-note"))
        assertFalse(fields.containsKey("proj-dish"))
        val details = doc["extensionDetails"]!!.jsonArray
        assertEquals(1, details.size)
        val detail = details[0].jsonObject
        assertEquals("proj-dish", detail["projectId"]!!.jsonPrimitive.content)
        assertEquals(1, detail["typeVersion"]!!.jsonPrimitive.content.toInt())
        val fieldsDef = detail["fields"]!!.jsonArray
        assertEquals(4, fieldsDef.size)
        val rows = detail["rows"]!!.jsonArray
        assertEquals(2, rows.size)
        assertEquals("番茄炒蛋", rows[0].jsonObject["itemName"]!!.jsonPrimitive.content)
        assertEquals("false", rows[0].jsonObject["temp"]!!.jsonPrimitive.content)
        assertEquals("清炒时蔬", rows[1].jsonObject["itemName"]!!.jsonPrimitive.content)
        assertEquals("true", rows[1].jsonObject["temp"]!!.jsonPrimitive.content)
        val tasteValue = fields["proj-taste"]!!.jsonArray
        assertEquals("opt-light", tasteValue[0].jsonPrimitive.content)
        assertEquals("少辣", tasteValue[1].jsonObject["label"]!!.jsonPrimitive.content)
    }
}
