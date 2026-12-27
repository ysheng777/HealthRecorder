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
    fun validator_extensionTextMultilineAndControlRules() {
        val key = dietKey()
        val items = dishItems()

        fun validate(texts: Map<String, String>) = RecordValidator.validate(
            RecordDraft(
                extensionRows = mapOf(
                    key.id to listOf(
                        ExtensionRowDraft(
                            id = "r1", itemId = "item-egg",
                            numbers = mapOf("f-qty" to "1"), texts = texts,
                        ),
                    )
                )
            ),
            listOf(key), emptyList(), emptyList(), now, null, null, items,
        )

        // 多行文本保留换行并通过校验。
        val ok = validate(mapOf("f-unit" to "份", "f-note" to "少油\n少盐"))
        assertTrue(ok.errors.toString(), ok.isValid)
        val row = (ok.values[key.id] as FieldValue.Extension).rows.single()
        assertEquals(FieldValue.Text("少油\n少盐"), row.values["f-note"])
        assertEquals(FieldValue.Text("份"), row.values["f-unit"])

        // 单行文本含换行：提示「不能换行」，而非控制字符。
        val singleNewline = validate(mapOf("f-unit" to "份\n盒"))
        assertFalse(singleNewline.isValid)
        assertTrue(singleNewline.errors.any { it.targetId == "r1" && it.message.contains("「单位」不能换行") })
        assertFalse(singleNewline.errors.any { it.message.contains("不能包含控制字符") })

        // 单行/多行均拒绝 \t 等其他控制字符。
        val singleTab = validate(mapOf("f-unit" to "份\t盒"))
        assertFalse(singleTab.isValid)
        assertTrue(singleTab.errors.any { it.targetId == "r1" && it.message.contains("「单位」不能包含控制字符") })
        val multiTab = validate(mapOf("f-note" to "少油\t少盐"))
        assertFalse(multiTab.isValid)
        assertTrue(multiTab.errors.any { it.targetId == "r1" && it.message.contains("「备注」不能包含控制字符") })

        // 多行 500 字边界仍生效。
        val maxOk = validate(mapOf("f-note" to "x".repeat(500)))
        assertTrue(maxOk.errors.toString(), maxOk.isValid)
        val tooLong = validate(mapOf("f-note" to "x".repeat(501)))
        assertFalse(tooLong.isValid)
        assertTrue(tooLong.errors.any { it.targetId == "r1" && it.message.contains("「备注」最多 500 个字符") })

        // 单行 200 字边界仍生效。
        val singleMaxOk = validate(mapOf("f-unit" to "x".repeat(200)))
        assertTrue(singleMaxOk.errors.toString(), singleMaxOk.isValid)
        val singleTooLong = validate(mapOf("f-unit" to "x".repeat(201)))
        assertFalse(singleTooLong.isValid)
        assertTrue(singleTooLong.errors.any { it.targetId == "r1" && it.message.contains("「单位」最多 200 个字符") })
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
        assertFalse(search.contains("已停用"))
        assertFalse(search.contains("item-egg"))
        assertFalse(search.contains("item-soup"))
        assertFalse(search.contains("菜品明细"))
    }

    @Test
    fun recordFormat_extensionSearchOmitsUnitsMarkersAndIds() {
        val fields = listOf(
            ExtensionField("f-name", "名称", ExtensionKinds.DICTIONARY, required = true),
            ExtensionField("f-qty", "数量", ExtensionKinds.NUMBER, unit = "克", required = true),
            ExtensionField("f-note", "备注", ExtensionKinds.TEXT, multiline = true),
            ExtensionField(
                "f-state", "状态", ExtensionKinds.SINGLE_SELECT,
                options = listOf(ExtensionOption("s-fresh", "新鲜"), ExtensionOption("s-old", "过期")),
            ),
            ExtensionField(
                "f-tags", "标签", ExtensionKinds.MULTI_SELECT,
                options = listOf(ExtensionOption("t-oil", "少油"), ExtensionOption("t-salt", "少盐")),
            ),
        )
        val snapshot = ExtensionSnapshot(
            typeId = "type-meal-01",
            typeName = "备餐明细",
            typeVersion = 2,
            variableRows = true,
            fields = fields,
            addMode = "temp",
        )
        val key = KeyEntity(
            id = "k-meal",
            formId = "form-meal",
            name = "备餐明细",
            type = KeyTypes.EXTENSION,
            addMode = "temp",
            extensionJson = ExtensionCodec.encodeSnapshot(snapshot),
        )
        val items = listOf(
            ProjectItemEntity("item-egg", "k-meal", "番茄炒蛋", position = 0),
            ProjectItemEntity("item-soup", "k-meal", "紫菜蛋花汤", disabled = true, position = 1),
        )
        val values = mapOf(
            key.id to FieldValue.Extension(
                listOf(
                    ExtensionRowValue(
                        itemId = "item-egg",
                        values = linkedMapOf(
                            "f-qty" to FieldValue.Num(2.0),
                            "f-state" to FieldValue.Single("s-old"),
                            "f-tags" to FieldValue.Multi(listOf("t-salt", "t-oil")),
                        ),
                    ),
                    ExtensionRowValue(
                        itemName = "清炒时蔬",
                        values = linkedMapOf(
                            "f-qty" to FieldValue.Num(1.0),
                            "f-note" to FieldValue.Text("少油\n少盐"),
                        ),
                    ),
                    ExtensionRowValue(
                        itemId = "item-soup",
                        values = linkedMapOf("f-qty" to FieldValue.Num(1.0)),
                    ),
                )
            )
        )
        val record = RecordEntity("rec-meal", "form-meal", RecordValues.encode(values), now, now)
        val search = RecordFormat.searchText(record, listOf(key), null, emptyList(), emptyList(), items)

        // 字典名称：保存项、仅本次、已停用都按名称参与；不带停用/仅本次标记。
        assertTrue(search.contains("番茄炒蛋"))
        assertTrue(search.contains("清炒时蔬"))
        assertTrue(search.contains("紫菜蛋花汤"))
        assertFalse(search.contains("已停用"))
        assertFalse(search.contains("仅本次"))
        // 数字只按规范值匹配，单位不参与；文本保留换行片段；子选项按名称且按选项顺序。
        assertTrue(search.contains("2"))
        assertFalse(search.contains("克"))
        assertFalse(search.contains("2 克"))
        assertTrue(search.contains("少油\n少盐"))
        assertTrue(search.contains("少油、少盐"))
        assertTrue(search.contains("过期"))
        assertFalse(search.contains("新鲜"))
        // 内部 ID、字段/项目/类型名称不参与。
        assertFalse(search.contains("item-egg"))
        assertFalse(search.contains("item-soup"))
        assertFalse(search.contains("s-old"))
        assertFalse(search.contains("t-oil"))
        assertFalse(search.contains("f-qty"))
        assertFalse(search.contains("备餐明细"))
        assertFalse(search.contains("数量"))

        // 展示摘要口径不变：数字仍带单位、停用条目仍带标注。
        val rows = (RecordValues.decode(record.valuesJson, listOf(key))[key.id] as FieldValue.Extension).rows
        val summary = RecordFormat.formatExtensionSummary(key, rows, items, markDisabled = true)
        assertTrue(summary.contains("2 克"))
        assertTrue(summary.contains("紫菜蛋花汤（已停用）"))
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
        val options = listOf(
            OptionEntity("opt-light", "proj-taste", "清淡", position = 0),
        )
        val doc = RecordDocumentBuilder.build(form, record, keys, options, emptyList(), items)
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

    @Test
    fun recordDocumentBuilder_multiFollowsCurrentOptionsOrderFiltersUnknownAndKeepsTempsLast() {
        val form = FormEntity("form-multi", "多选记录", "form", null, "proj-time", 0, now, now)
        val time = KeyEntity("proj-time", "form-multi", "记录时间", KeyTypes.DATETIME, required = true)
        val taste = KeyEntity("proj-taste", "form-multi", "口味", KeyTypes.MULTI_SELECT, addMode = "temp")
        val other = KeyEntity("proj-other", "form-multi", "其他", KeyTypes.MULTI_SELECT)
        val gone = KeyEntity("proj-gone", "form-multi", "已删选项", KeyTypes.MULTI_SELECT)
        val keys = listOf(time, taste, other, gone)
        val options = listOf(
            OptionEntity("opt-light", "proj-taste", "清淡", position = 0),
            OptionEntity("opt-oil", "proj-taste", "少油", position = 1),
            OptionEntity("opt-spicy", "proj-taste", "微辣", position = 2),
        OptionEntity("opt-foreign", "proj-other", "其他项目选项", position = 0),
        )
        val values = linkedMapOf(
            time.id to FieldValue.DateTime("2026-12-26T12:30:00+08:00"),
        // 存储为旧顺序/乱序，并混入不存在 ID 与其他项目的选项 ID。
            taste.id to FieldValue.Multi(
                listOf("opt-spicy", "opt-foreign", "opt-missing", "opt-light"),
                listOf("少辣", "少盐"),
            ),
            other.id to FieldValue.Multi(listOf("opt-foreign")),
            gone.id to FieldValue.Multi(listOf("opt-gone")),
        )
        val record = RecordEntity("rec-multi", form.id, RecordValues.encode(values), now, now)
        val doc = RecordDocumentBuilder.build(form, record, keys, options, emptyList(), emptyList())
        val fields = doc["fields"]!!.jsonObject

        // 保存项按当前选项顺序规整，未知保存项被过滤，临时项按原顺序追加在后。
        val tasteValue = fields["proj-taste"]!!.jsonArray
        assertEquals(4, tasteValue.size)
        assertEquals("opt-light", tasteValue[0].jsonPrimitive.content)
        assertEquals("opt-spicy", tasteValue[1].jsonPrimitive.content)
        assertEquals("少辣", tasteValue[2].jsonObject["label"]!!.jsonPrimitive.content)
        assertEquals("少盐", tasteValue[3].jsonObject["label"]!!.jsonPrimitive.content)
        val tasteRaw = tasteValue.joinToString(",") { it.toString() }
        assertFalse(tasteRaw.contains("opt-missing"))
        assertFalse(tasteRaw.contains("opt-foreign"))

        // 属于本项目的选项 ID 正常保留。
        val otherValue = fields["proj-other"]!!.jsonArray
        assertEquals(1, otherValue.size)
        assertEquals("opt-foreign", otherValue[0].jsonPrimitive.content)

        // 规整后无有效值的多选项目与备份一致，不写入 fields。
        assertFalse(fields.containsKey("proj-gone"))
    }
}
