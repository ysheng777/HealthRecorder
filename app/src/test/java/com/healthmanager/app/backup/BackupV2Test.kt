package com.healthmanager.app.backup

import com.healthmanager.app.data.db.ExtensionTypeEntity
import com.healthmanager.app.data.db.FormEntity
import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.data.db.OptionEntity
import com.healthmanager.app.data.db.ProjectItemEntity
import com.healthmanager.app.data.db.RecordEntity
import com.healthmanager.app.domain.ExtensionCodec
import com.healthmanager.app.domain.ExtensionField
import com.healthmanager.app.domain.ExtensionKinds
import com.healthmanager.app.domain.ExtensionRowValue
import com.healthmanager.app.domain.ExtensionSnapshot
import com.healthmanager.app.domain.FieldValue
import com.healthmanager.app.domain.KeyTypes
import com.healthmanager.app.domain.RecordValues
import com.healthmanager.app.domain.TimeUtils
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** PRD v1.3 备份 v2：扩展类型库/快照/项目字典/仅本次/扩展行、单表单重映射与 v1 导入。 */
class BackupV2Test {
    private val now = TimeUtils.parseIsoMillis("2026-12-26T13:00:00+08:00")!!
    private val createdForm = TimeUtils.parseIsoMillis("2026-12-26T10:05:00+08:00")!!
    private val typeCreated = TimeUtils.parseIsoMillis("2026-12-26T10:00:00+08:00")!!

    private fun fields() = listOf(
        ExtensionField("f-name", "名称", ExtensionKinds.DICTIONARY, required = true),
        ExtensionField("f-qty", "数量", ExtensionKinds.NUMBER, required = true),
        ExtensionField("f-unit", "单位", ExtensionKinds.TEXT),
        ExtensionField("f-note", "备注", ExtensionKinds.TEXT, multiline = true),
    )

    private fun typeEntity() = ExtensionTypeEntity(
        id = "type-dish-01", name = "菜品明细", version = 1, variableRows = true,
        fieldsJson = ExtensionCodec.encodeFields(fields()),
        createdAt = typeCreated, updatedAt = typeCreated,
    )

    private fun snapshot(): ExtensionSnapshot = ExtensionSnapshot(
        typeId = "type-dish-01", typeName = "菜品明细", typeVersion = 1,
        variableRows = true, fields = fields(), addMode = "temp",
    )

    private fun dietSnapshot(): StoreSnapshot {
        val form = FormEntity("form-diet-01", "饮食记录", "form", null, "proj-time", 0, createdForm, createdForm)
        val time = KeyEntity("proj-time", "form-diet-01", "记录时间", KeyTypes.DATETIME, required = true, createdAt = createdForm, updatedAt = createdForm)
        val meal = KeyEntity(
            "proj-meal", "form-diet-01", "餐次", KeyTypes.SINGLE_SELECT, required = true,
            addMode = "save", createdAt = createdForm, updatedAt = createdForm,
        )
        val taste = KeyEntity(
            "proj-taste", "form-diet-01", "口味", KeyTypes.MULTI_SELECT, required = false,
            addMode = "temp", createdAt = createdForm, updatedAt = createdForm,
        )
        val dish = KeyEntity(
            "proj-dish", "form-diet-01", "菜品明细", KeyTypes.EXTENSION, required = true,
            addMode = "temp", extensionJson = ExtensionCodec.encodeSnapshotForDb(snapshot(), "temp"),
            createdAt = createdForm, updatedAt = createdForm,
        )
        val note = KeyEntity("proj-note", "form-diet-01", "备注", KeyTypes.TEXT, multiline = true, createdAt = createdForm, updatedAt = createdForm)
        val options = listOf(
            OptionEntity("opt-breakfast", "proj-meal", "早餐", position = 0),
            OptionEntity("opt-lunch", "proj-meal", "午餐", position = 1),
            OptionEntity("opt-light", "proj-taste", "清淡", position = 0),
            OptionEntity("opt-less-oil", "proj-taste", "少油", position = 1),
        )
        val items = listOf(
            ProjectItemEntity("item-egg", "proj-dish", "番茄炒蛋", position = 0),
            ProjectItemEntity("item-rice", "proj-dish", "米饭", position = 1),
            ProjectItemEntity("item-soup", "proj-dish", "紫菜蛋花汤", disabled = true, position = 2),
        )
        val values = linkedMapOf(
            "proj-time" to FieldValue.DateTime("2026-12-26T12:30:00+08:00"),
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
        val record = RecordEntity(
            id = "rec-diet-01", formId = "form-diet-01",
            valuesJson = RecordValues.encode(values),
            createdAt = TimeUtils.parseIsoMillis("2026-12-26T12:31:00+08:00")!!,
            updatedAt = TimeUtils.parseIsoMillis("2026-12-26T12:31:00+08:00")!!,
        )
        return StoreSnapshot(
            forms = listOf(form),
            keys = listOf(time, meal, taste, dish, note),
            options = options,
            projectItems = items,
            extensionTypes = listOf(typeEntity()),
            records = listOf(record),
        )
    }

    private fun manager(store: FakeBackupStore) =
        BackupManager.forStore(store, appVersion = "1.1.0", clock = { now })

    @Test
    fun exportV2ContainsTypeLibrarySnapshotItemsAndTempValues() = runBlocking {
        val store = FakeBackupStore(dietSnapshot())
        val file = manager(store).exportAllJson()
        val obj = parseJsonObject(file.bytes)
        assertEquals("2", obj["formatVersion"]!!.jsonPrimitive.content)
        assertEquals(
            listOf("format", "formatVersion", "scope", "includesData", "exportedAt", "appVersion", "extensionTypes", "forms", "records", "reminders"),
            obj.keys.toList(),
        )
        val types = obj.arr("extensionTypes")
        assertEquals(1, types.size)
        val type = types[0].asObject()
        assertEquals("type-dish-01", type.str("id"))
        assertEquals("菜品明细", type.str("name"))
        assertEquals("1", type["version"]!!.jsonPrimitive.content)
        assertTrue(type.bool("variableRows"))
        assertEquals(4, type.arr("fields").size)
        assertFalse(type.containsKey("items"))
        assertFalse(type.containsKey("addMode"))

        val form = obj.arr("forms")[0].asObject()
        assertEquals("proj-time", form.str("timeProjectId"))
        val projects = form.arr("projects").map { it.asObject() }
        val dish = projects.first { it.str("id") == "proj-dish" }
        val ext = dish.obj("extension")
        assertEquals("type-dish-01", ext.str("typeId"))
        assertEquals("1", ext["typeVersion"]!!.jsonPrimitive.content)
        assertEquals("temp", ext.str("addMode"))
        assertEquals(3, ext.arr("items").size)
        assertTrue(ext.arr("items")[2].asObject().bool("disabled"))
        val meal = projects.first { it.str("id") == "proj-meal" }
        assertEquals("save", meal.str("addMode"))

        val values = obj.arr("records")[0].asObject().obj("values")
        assertEquals(listOf("opt-light", "少辣"), values.arr("proj-taste").map {
            if (it is JsonObject) it.str("label") else it.jsonPrimitive.content
        })
        val rows = values.arr("proj-dish").map { it.asObject() }
        assertEquals("item-egg", rows[0].str("itemId"))
        assertFalse(rows[0].containsKey("itemName"))
        assertEquals("清炒时蔬", rows[1].str("itemName"))
        assertFalse(rows[1].containsKey("itemId"))
        assertEquals("1", rows[0].obj("values")["f-qty"]!!.jsonPrimitive.content)
    }

    @Test
    fun fullBackupV2RoundTripPreservesEverything() = runBlocking {
        val source = FakeBackupStore(dietSnapshot())
        val file = manager(source).exportAllJson()
        val target = FakeBackupStore()
        val session = manager(target).parseImport(file.bytes)
        assertEquals(1, session.preview.extensionTypeCount)
        assertEquals(1, session.preview.extensionProjectCount)
        assertEquals(2, session.preview.backupFormatVersion)
        val result = manager(target).commitImport(session)
        assertTrue(result.message, result.success)
        assertTrue(result.fullReplace)
        val data = target.data
        assertEquals(1, data.extensionTypes.size)
        assertEquals(3, data.projectItems.size)
        assertEquals(1, data.forms.size)
        val dish = data.keys.first { it.id == "proj-dish" }
        assertEquals("temp", dish.addMode)
        assertEquals("type-dish-01", ExtensionCodec.decodeSnapshot(dish.extensionJson)!!.typeId)
        val decoded = RecordValues.decode(data.records.single().valuesJson, data.keys)
        val ext = decoded["proj-dish"] as FieldValue.Extension
        assertEquals(3, ext.rows.size)
        assertEquals("清炒时蔬", ext.rows[1].itemName)
        val taste = decoded["proj-taste"] as FieldValue.Multi
        assertEquals(listOf("少辣"), taste.tempLabels)
        // 再次导出应逐字节一致（稳定往返）。
        val again = manager(target).exportAllJson()
        assertEquals(file.bytes.toString(Charsets.UTF_8), again.bytes.toString(Charsets.UTF_8))
    }

    @Test
    fun singleFormV2ImportRemapsIdsAndKeepsLibraryAndTypeId() = runBlocking {
        val source = FakeBackupStore(dietSnapshot())
        val single = manager(source).exportFormJson("form-diet-01", includeRecords = true)
        val obj = parseJsonObject(single.bytes)
        assertEquals("form", obj.str("scope"))
        assertTrue(obj.arr("extensionTypes").isEmpty())
        val target0 = FakeBackupStore(StoreSnapshot(extensionTypes = listOf(typeEntity())))
        val target = target0
        val session = manager(target).parseImport(single.bytes)
        assertEquals(0, session.preview.extensionTypeCount)
        assertEquals(1, session.preview.extensionProjectCount)
        val result = manager(target).commitImport(session)
        assertTrue(result.message, result.success)
        val data = target.data
        assertEquals(1, data.extensionTypes.size) // 类型库不变
        assertEquals(1, data.forms.size)
        assertEquals(1, data.records.size)
        val newKey = data.keys.first { it.type == KeyTypes.EXTENSION }
        assertNotEquals("proj-dish", newKey.id)
        val snap = ExtensionCodec.decodeSnapshot(newKey.extensionJson)!!
        assertEquals("type-dish-01", snap.typeId)
        assertEquals("菜品明细", snap.typeName)
        val newItems = data.projectItems.sortedBy { it.position }
        assertEquals(3, newItems.size)
        assertFalse(newItems.any { it.id == "item-egg" })
        assertTrue(newItems.all { it.projectId == newKey.id })
        val decoded = RecordValues.decode(data.records.single().valuesJson, data.keys)
        val ext = decoded[newKey.id] as FieldValue.Extension
        assertEquals(3, ext.rows.size)
        assertEquals(newItems[0].id, ext.rows[0].itemId)
        assertEquals("清炒时蔬", ext.rows[1].itemName)
        val oldKeyIds = source.data.keys.map { it.id }.toSet()
        assertTrue(data.keys.none { it.id in oldKeyIds })
    }

    @Test
    fun v1BackupImportsWithSaveAddModeAndEmptyLibrary() = runBlocking {
        val v1 = """
            {"format":"health-manager-backup","formatVersion":1,"scope":"all","includesData":true,
             "exportedAt":"2026-12-26T10:30:00.000+08:00","appVersion":"1.0.1",
             "forms":[{"id":"form-old","name":"旧表单","icon":"form","timeKeyId":"key-time",
               "createdAt":"2026-12-20T09:00:00.000+08:00","updatedAt":"2026-12-20T09:00:00.000+08:00",
               "keys":[
                 {"id":"key-time","name":"记录时间","type":"datetime","required":true,"hint":"默认当前时间"},
                 {"id":"key-meal","name":"餐次","type":"single_select","required":false,"options":[{"id":"opt-lunch","label":"午餐"}]},
                 {"id":"key-tag","name":"标签","type":"multi_select","required":false,"options":[{"id":"opt-light","label":"清淡"}]},
                 {"id":"key-note","name":"备注","type":"text","required":false,"multiline":true}
               ],"drugs":[],"combos":[]}],
             "records":[{"id":"rec-old","formId":"form-old","createdAt":"2026-12-26T10:00:00.000+08:00","updatedAt":"2026-12-26T10:00:00.000+08:00",
               "values":{"key-time":"2026-12-26T10:00:00.000+08:00","key-meal":"opt-lunch","key-tag":["opt-light"],"key-note":"旧记录"}}],
             "reminders":[]}
        """.trimIndent()
        val store = FakeBackupStore()
        val session = manager(store).parseImport(v1.toByteArray(Charsets.UTF_8))
        assertEquals(1, session.preview.backupFormatVersion)
        assertEquals(0, session.preview.extensionTypeCount)
        val result = manager(store).commitImport(session)
        assertTrue(result.message, result.success)
        val data = store.data
        assertTrue(data.extensionTypes.isEmpty())
        assertTrue(data.projectItems.isEmpty())
        val meal = data.keys.first { it.id == "key-meal" }
        assertEquals("save", meal.addMode)
        val tag = data.keys.first { it.id == "key-tag" }
        assertEquals("save", tag.addMode)
        val decoded = RecordValues.decode(data.records.single().valuesJson, data.keys)
        assertEquals("opt-lunch", (decoded["key-meal"] as FieldValue.Single).optionId)
        assertEquals(listOf("opt-light"), (decoded["key-tag"] as FieldValue.Multi).optionIds)
    }

    @Test
    fun v2ValidationRejectsBrokenExtensionDataAndAllowsHistoricalTemp() = runBlocking {
        val base = parseJsonObject(manager(FakeBackupStore(dietSnapshot())).exportAllJson().bytes)

        // 类型库保留名 -> 拒绝
        val reserved = base.updateExtensionType(0) { it.with("name", jsonStr("药品明细")) }
        expectBackupError { BackupValidator.parseAndValidate(reserved.toBytes()) }

        // 项目字典条目重名 -> 拒绝
        val dupItem = base.updateExtensionProject { ext ->
            val items = ext.arr("items") + jObj("id" to jsonStr("item-egg-2"), "name" to jsonStr("番茄炒蛋"))
            ext.with("items", JsonArray(items))
        }
        expectBackupError { BackupValidator.parseAndValidate(dupItem.toBytes()) }

        // 行同时含 itemId 与 itemName -> 拒绝
        val both = base.updateRecordValue(0, "proj-dish", JsonArray(listOf(
            jObj("itemId" to jsonStr("item-egg"), "itemName" to jsonStr("番茄炒蛋"), "values" to jObj("f-qty" to jsonNum(1))),
        )))
        expectBackupError { BackupValidator.parseAndValidate(both.toBytes()) }

        // 固定行模式出现 2 个非空行 -> 拒绝
        val fixed = base
            .updateExtensionProject { ext -> ext.with("variableRows", jsonBool(false)) }
            .updateRecordValue(0, "proj-dish", JsonArray(listOf(
                jObj("itemId" to jsonStr("item-egg"), "values" to jObj("f-qty" to jsonNum(1))),
                jObj("itemId" to jsonStr("item-rice"), "values" to jObj("f-qty" to jsonNum(1))),
            )))
        expectBackupError { BackupValidator.parseAndValidate(fixed.toBytes()) }

        // 历史仅本次值不受 addMode 限制：把多选/扩展改成 forbid，仍应接受
        val forbid = base
            .updateKey(0, 2) { it.with("addMode", jsonStr("forbid")) }
            .updateExtensionProject { ext -> ext.with("addMode", jsonStr("forbid")) }
        val parsed = BackupValidator.parseAndValidate(forbid.toBytes())
        val record = parsed.records.single()
        assertEquals(listOf("少辣"), (record.values["proj-taste"] as FieldValue.Multi).tempLabels)
        assertEquals("清炒时蔬", (record.values["proj-dish"] as FieldValue.Extension).rows[1].itemName)

        // 单表单备份携带 extensionTypes -> 拒绝
        val singleWithTypes = base
            .with("scope", jsonStr("form"))
            .with("reminders", JsonArray(emptyList()))
        expectBackupError { BackupValidator.parseAndValidate(singleWithTypes.toBytes()) }
        Unit
    }

    // -- helpers ------------------------------------------------------------

    private fun JsonObject.updateExtensionType(index: Int, transform: (JsonObject) -> JsonObject): JsonObject {
        val list = arr("extensionTypes").mapIndexed { i, e -> if (i == index) transform(e.jsonObject) else e }
        return with("extensionTypes", JsonArray(list))
    }

    private fun jObj(vararg pairs: Pair<String, kotlinx.serialization.json.JsonElement>): JsonObject =
        JsonObject(linkedMapOf(*pairs))

    private fun JsonObject.updateExtensionProject(transform: (JsonObject) -> JsonObject): JsonObject =
        updateForm(0) { form ->
            val list = form.arr("projects").map { p ->
                val o = p.jsonObject
                if (o.str("id") == "proj-dish") o.with("extension", transform(o.obj("extension"))) else o
            }
            form.with("projects", JsonArray(list))
        }

    private fun JsonObject.updateKey(formIndex: Int, keyIndex: Int, transform: (JsonObject) -> JsonObject): JsonObject =
        updateForm(formIndex) { form ->
            val list = form.arr("projects").mapIndexed { i, e -> if (i == keyIndex) transform(e.jsonObject) else e }
            form.with("projects", JsonArray(list))
        }
}
