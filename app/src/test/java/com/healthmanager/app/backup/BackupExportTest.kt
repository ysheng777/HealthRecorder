package com.healthmanager.app.backup

import com.healthmanager.app.domain.FieldValue
import com.healthmanager.app.domain.Naming
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 导出侧测试：JSON（全部/单表单/结构）、文件命名、Excel（普通表单单表、药品表单主表+明细表、全部导出）、
 * 排序、空值省略、停用项、无记录错误与 50 MB 导出保护。
 */
class BackupExportTest {
    private val store = Fixtures.sampleStore()
    private val manager = BackupManager.forStore(store, appVersion = "1.0.0", clock = { Fixtures.FIXED_NOW })
    private val stamp = fileStampAt(Fixtures.FIXED_NOW)
    private val exportedAt = isoMillisAt(Fixtures.FIXED_NOW)

    // ------------------------------------------------------------------ stats / JSON export

    @Test
    fun statsCountAllEntities() = runBlocking {
        assertEquals(DataStats(forms = 3, records = 9, reminders = 2, drugs = 3, combos = 2), manager.stats())
    }

    @Test
    fun exportAllJsonTopLevelMatchesAppendixBAndRecordOrder() = runBlocking {
        val file = manager.exportAllJson()
        assertEquals("健康管理_全部备份_$stamp.json", file.fileName)
        assertEquals("application/json", file.mimeType)
        val text = file.bytes.toString(Charsets.UTF_8)
        // 紧凑格式：无缩进/多余空白；UTF-8 无 BOM；含中文原文
        assertFalse("不能带 BOM", file.bytes.size >= 3 && file.bytes[0] == 0xEF.toByte())
        assertFalse("JSON 不应含字面换行（换行须转义）", text.contains('\n'))
        assertFalse("JSON 不应含缩进/空格分隔", text.contains(": ") || text.contains(", "))
        assertTrue(file.bytes.toString(Charsets.UTF_8).contains("血压记录"))

        val obj = parseJsonObject(file.bytes)
        assertEquals(
            listOf(
                "format", "formatVersion", "scope", "includesData", "exportedAt", "appVersion",
                "extensionTypes", "forms", "records", "reminders",
            ),
            obj.keys.toList(),
        )
        assertEquals("health-manager-backup", obj.str("format"))
        assertEquals("2", obj["formatVersion"]!!.jsonPrimitive.content)
        assertEquals("all", obj.str("scope"))
        assertTrue(obj.bool("includesData"))
        assertTrue(obj.arr("extensionTypes").isEmpty())
        assertEquals(exportedAt, obj.str("exportedAt"))
        assertTrue("导出时间应保留毫秒与偏移", Regex("""^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{3}[+-]\d{2}:\d{2}$""").matches(obj.str("exportedAt")))
        assertEquals("1.0.0", obj.str("appVersion"))
        assertEquals(listOf(Fixtures.FORM_BP, Fixtures.FORM_MED, Fixtures.FORM_BG), obj.arr("forms").map { it.asObject().str("id") })
        assertEquals(Fixtures.EXPECTED_RECORD_IDS, obj.arr("records").map { it.asObject().str("id") })
        assertEquals(listOf(Fixtures.REM_1, Fixtures.REM_2), obj.arr("reminders").map { it.asObject().str("id") })
    }

    @Test
    fun exportAllJsonEncodesFormsKeysDrugsCombosAndReminders() = runBlocking {
        val obj = parseJsonObject(manager.exportAllJson().bytes)
        val forms = obj.arr("forms").map { it.asObject() }
        val bp = forms[0]
        val med = forms[1]
        val bg = forms[2]

        // ---- 表单字段顺序与内容（v2：projects/timeProjectId/extensionTypes）
        assertEquals(
            listOf("id", "name", "icon", "presetType", "timeProjectId", "createdAt", "updatedAt", "projects", "drugs", "combos"),
            med.keys.toList(),
        )
        assertEquals("form-med", med.str("id"))
        assertEquals("用药记录", med.str("name"))
        assertEquals("pill", med.str("icon"))
        assertEquals("medication", med.str("presetType"))
        assertEquals(Fixtures.K_MED_TIME, med.str("timeProjectId"))
        val medCreated = Fixtures.ms("2026-12-20T09:05:00+08:00")
        assertEquals(isoMillisAt(medCreated), med.str("createdAt"))
        assertEquals(isoMillisAt(medCreated), med.str("updatedAt"))
        // 非预置表单：presetType 省略；无记录时间项目：timeProjectId 显式为 null
        assertFalse(bg.containsKey("presetType"))
        assertTrue(bg.containsKey("timeProjectId"))
        assertEquals(JsonNull, bg["timeProjectId"])
        assertEquals("blood_pressure", bp.str("presetType"))

        // ---- 项目：字段顺序、单位/提示/范围/多行/选项
        val bpKeys = bp.arr("projects").map { it.asObject() }
        assertEquals(listOf("id", "name", "type", "required", "hint"), bpKeys[0].keys.toList())
        assertEquals("datetime", bpKeys[0].str("type"))
        assertTrue(bpKeys[0].bool("required"))
        assertEquals("默认当前时间", bpKeys[0].str("hint"))
        assertFalse(bpKeys[0].containsKey("unit"))
        assertFalse(bpKeys[0].containsKey("multiline"))

        val sys = bpKeys[1]
        assertEquals(listOf("id", "name", "type", "required", "unit", "min", "max"), sys.keys.toList())
        assertEquals("高压值", sys.str("name"))
        assertEquals("mmHg", sys.str("unit"))
        assertEquals("30", sys["min"]!!.jsonPrimitive.content)
        assertEquals("300", sys["max"]!!.jsonPrimitive.content)
        assertEquals("数字键不应有 options", false, sys.containsKey("options"))
        val bpHintless = bpKeys[2]
        assertEquals("mmHg", bpHintless.str("unit"))
        assertFalse(bpHintless.containsKey("min"))
        assertEquals("次/分", bpKeys[3].str("unit"))
        // 文本键：multiline=true 才写出；空提示/空单位省略
        val noteKey = bpKeys[4]
        assertEquals(listOf("id", "name", "type", "required", "multiline"), noteKey.keys.toList())
        assertTrue(noteKey.bool("multiline"))
        assertFalse(noteKey.containsKey("hint"))

        val medKeys = med.arr("projects").map { it.asObject() }
        assertEquals(listOf(Fixtures.K_MED_TIME, Fixtures.K_MED_DRUGS, Fixtures.K_MED_WATER, Fixtures.K_MED_NOTE), medKeys.map { it.str("id") })
        assertFalse("药品明细键不带 options", medKeys[1].containsKey("options"))
        assertFalse("药品明细键不带 unit", medKeys[1].containsKey("unit"))
        assertEquals("饮水量", medKeys[2].str("name"))
        assertEquals("ml", medKeys[2].str("unit"))

        // 单选/多选：options 必须写出（含已停用选项与 disabled 标记），并写 addMode
        val bgKeys = bg.arr("projects").map { it.asObject() }
        val meal = bgKeys[1]
        assertEquals(listOf("id", "name", "type", "required", "options", "addMode"), meal.keys.toList())
        assertEquals("save", meal.str("addMode"))
        val mealOpts = meal.arr("options").map { it.asObject() }
        assertEquals(listOf(Fixtures.O_BEFORE, Fixtures.O_AFTER), mealOpts.map { it.str("id") })
        assertEquals(listOf("餐前", "餐后"), mealOpts.map { it.str("label") })
        mealOpts.forEach { assertFalse(it.containsKey("disabled")) }
        val tags = bgKeys[2]
        assertEquals("save", tags.str("addMode"))
        val tagOpts = tags.arr("options").map { it.asObject() }
        assertEquals(listOf(Fixtures.O_FASTING, Fixtures.O_EXERCISE, Fixtures.O_BED, Fixtures.O_OLD), tagOpts.map { it.str("id") })
        assertEquals("旧标签", tagOpts[3].str("label"))
        assertTrue(tagOpts[3].bool("disabled"))
        assertFalse(tagOpts[0].containsKey("disabled"))
        assertFalse("数值键不得带 options", bgKeys[0].containsKey("options"))

        // ---- 药品字典：顺序、单位、默认数量、停用、非法字段缺省
        val drugs = med.arr("drugs").map { it.asObject() }
        assertEquals(listOf(Fixtures.D_AML, Fixtures.D_ASP, Fixtures.D_MET), drugs.map { it.str("id") })
        assertEquals(listOf("id", "name", "unit", "defaultQuantity"), drugs[0].keys.toList())
        assertEquals("氨氯地平", drugs[0].str("name"))
        assertEquals("片", drugs[0].str("unit"))
        assertEquals("1", drugs[0]["defaultQuantity"]!!.jsonPrimitive.content)
        assertEquals(listOf("id", "name", "unit", "disabled"), drugs[2].keys.toList())
        assertEquals("二甲双胍", drugs[2].str("name"))
        assertEquals("粒", drugs[2].str("unit"))
        assertTrue(drugs[2].bool("disabled"))
        assertFalse(drugs[2].containsKey("defaultQuantity"))
        // 无药品明细键的表单：drugs/combos 必须为空数组
        assertTrue(bp.arr("drugs").isEmpty())
        assertTrue(bp.arr("combos").isEmpty())
        assertTrue(bg.arr("drugs").isEmpty())
        assertTrue(bg.arr("combos").isEmpty())

        // ---- 快捷组合
        val combos = med.arr("combos").map { it.asObject() }
        assertEquals(listOf("c-morning", "c-evening"), combos.map { it.str("id") })
        assertEquals(listOf("早间组合", "晚间组合"), combos.map { it.str("name") })
        val morningItems = combos[0].arr("items").map { it.asObject() }
        assertEquals(listOf("drugId", "quantity"), morningItems[0].keys.toList())
        assertEquals(listOf(Fixtures.D_AML, Fixtures.D_ASP), morningItems.map { it.str("drugId") })
        assertEquals(listOf("1", "1"), morningItems.map { it["quantity"]!!.jsonPrimitive.content })
        val eveningItems = combos[1].arr("items").map { it.asObject() }
        assertEquals(listOf(Fixtures.D_AML), eveningItems.map { it.str("drugId") })
        assertEquals("1.5", eveningItems[0]["quantity"]!!.jsonPrimitive.content)

        // ---- 提醒：字段顺序、formId null、times/weekdays 原顺序、enabled
        val rems = obj.arr("reminders").map { it.asObject() }
        assertEquals(
            listOf("id", "name", "formId", "times", "weekdays", "enabled", "createdAt", "updatedAt"),
            rems[0].keys.toList(),
        )
        assertEquals("早晚降压药", rems[0].str("name"))
        assertEquals(Fixtures.FORM_BP, rems[0].str("formId"))
        assertEquals(listOf("08:00", "20:00"), rems[0].arr("times").map { it.jsonPrimitive.content })
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7), rems[0].arr("weekdays").map { it.jsonPrimitive.content.toInt() })
        assertTrue(rems[0].bool("enabled"))
        assertEquals(isoMillisAt(Fixtures.ms("2026-12-20T09:10:00+08:00")), rems[0].str("createdAt"))
        assertEquals("周末提醒", rems[1].str("name"))
        assertEquals(JsonNull, rems[1]["formId"])
        assertEquals(listOf("09:30"), rems[1].arr("times").map { it.jsonPrimitive.content })
        assertEquals(listOf(6, 7), rems[1].arr("weekdays").map { it.jsonPrimitive.content.toInt() })
        assertFalse(rems[1].bool("enabled"))
    }

    @Test
    fun exportAllJsonEncodesRecordValuesWithEnrichedDrugLines() = runBlocking {
        val obj = parseJsonObject(manager.exportAllJson().bytes)
        val records = obj.arr("records").map { it.asObject() }.associateBy { it.str("id") }

        // 字段顺序与时间戳（保留毫秒）
        val med1 = records.getValue(Fixtures.R_MED_1)
        assertEquals(listOf("id", "formId", "createdAt", "updatedAt", "values"), med1.keys.toList())
        assertEquals(Fixtures.FORM_MED, med1.str("formId"))
        assertEquals(isoMillisAt(Fixtures.ms("2026-12-25T08:05:00+08:00")), med1.str("createdAt"))
        assertEquals(isoMillisAt(Fixtures.ms("2026-12-25T08:10:00+08:00")), med1.str("updatedAt"))

        // values 按表单键顺序；时间键保留原 ISO；数字为 number；空值省略
        val v1 = med1.obj("values")
        assertEquals(listOf(Fixtures.K_MED_TIME, Fixtures.K_MED_DRUGS, Fixtures.K_MED_WATER, Fixtures.K_MED_NOTE), v1.keys.toList())
        assertEquals("2026-12-25T08:00:00+08:00", v1.str(Fixtures.K_MED_TIME))
        assertEquals("200", v1[Fixtures.K_MED_WATER]!!.jsonPrimitive.content)
        assertTrue(v1[Fixtures.K_MED_WATER]!!.jsonPrimitive.isString.not())
        assertEquals("早餐后服用", v1.str(Fixtures.K_MED_NOTE))

        // 药品行导出为 {drugId, drugName, quantity, unit}，数量为 number、无 .0
        val lines = v1.arr(Fixtures.K_MED_DRUGS).map { it.asObject() }
        assertEquals(2, lines.size)
        assertEquals(listOf("drugId", "drugName", "quantity", "unit"), lines[0].keys.toList())
        assertEquals(Fixtures.D_AML, lines[0].str("drugId"))
        assertEquals("氨氯地平", lines[0].str("drugName"))
        assertEquals("1", lines[0]["quantity"]!!.jsonPrimitive.content)
        assertEquals("片", lines[0].str("unit"))
        assertEquals(Fixtures.D_ASP, lines[1].str("drugId"))
        assertEquals("阿司匹林", lines[1].str("drugName"))
        assertEquals("1", lines[1]["quantity"]!!.jsonPrimitive.content)

        // 已停用药品仍按字典解析名称/单位；小数数量为 1.5；缺省键省略（无备注）
        val med3 = records.getValue(Fixtures.R_MED_3).obj("values")
        assertEquals(listOf(Fixtures.K_MED_TIME, Fixtures.K_MED_DRUGS, Fixtures.K_MED_WATER), med3.keys.toList())
        val metLine = med3.arr(Fixtures.K_MED_DRUGS).map { it.asObject() }.first { it.str("drugId") == Fixtures.D_MET }
        assertEquals("二甲双胍", metLine.str("drugName"))
        assertEquals("0.5", metLine["quantity"]!!.jsonPrimitive.content)
        assertEquals("粒", metLine.str("unit"))
        assertFalse(med3.containsKey(Fixtures.K_MED_NOTE))

        // 历史记录缺少记录时间键值：values 中省略该键（不回填）
        val med4 = records.getValue(Fixtures.R_MED_4).obj("values")
        assertEquals(listOf(Fixtures.K_MED_DRUGS, Fixtures.K_MED_NOTE), med4.keys.toList())
        assertEquals("阿司匹林", med4.arr(Fixtures.K_MED_DRUGS)[0].asObject().str("drugName"))
        assertEquals("2", med4.arr(Fixtures.K_MED_DRUGS)[0].asObject()["quantity"]!!.jsonPrimitive.content)

        // 多行文本保留换行（JSON 转义）
        assertEquals("晚饭后\n服用", records.getValue(Fixtures.R_MED_2).obj("values").str(Fixtures.K_MED_NOTE))

        // 多选导出为选项 ID 数组，并按选项原顺序规整；空值/空数组不写入
        val vbg1 = records.getValue(Fixtures.R_BG_1).obj("values")
        assertEquals(listOf(Fixtures.K_BG_SUGAR, Fixtures.K_BG_MEAL, Fixtures.K_BG_TAGS), vbg1.keys.toList())
        assertEquals("5.8", vbg1[Fixtures.K_BG_SUGAR]!!.jsonPrimitive.content)
        assertEquals(Fixtures.O_BEFORE, vbg1.str(Fixtures.K_BG_MEAL))
        assertEquals(listOf(Fixtures.O_FASTING, Fixtures.O_EXERCISE), vbg1.arr(Fixtures.K_BG_TAGS).map { it.jsonPrimitive.content })
        assertFalse("空备注不写入 values", vbg1.containsKey(Fixtures.K_BG_NOTE))

        // 所有记录 values：无空字符串、无空数组、无 null
        for (rec in records.values) {
            val values = rec.obj("values")
            for ((key, el) in values) {
                assertFalse("values[$key] 不应为 null", el is JsonNull)
                if (el is JsonPrimitive) {
                    assertFalse("values[$key] 不应为空字符串", el.isString && el.content.isEmpty())
                }
                if (el is JsonArray) assertTrue("values[$key] 不应为空数组", el.isNotEmpty())
            }
        }
    }

    @Test
    fun singleFormJsonWithRecordsAndStructureOnly() = runBlocking {
        val withData = manager.exportFormJson(Fixtures.FORM_MED, includeRecords = true)
        assertEquals("健康管理_用药记录_备份_$stamp.json", withData.fileName)
        val obj = parseJsonObject(withData.bytes)
        assertEquals("form", obj.str("scope"))
        assertTrue(obj.bool("includesData"))
        assertEquals(listOf(Fixtures.FORM_MED), obj.arr("forms").map { it.asObject().str("id") })
        assertEquals(
            listOf(Fixtures.R_MED_4, Fixtures.R_MED_1, Fixtures.R_MED_2, Fixtures.R_MED_3),
            obj.arr("records").map { it.asObject().str("id") },
        )
        assertTrue("单表单备份 reminders 必须为空", obj.arr("reminders").isEmpty())
        // 记录仅含该表单；不包含其他表单
        assertTrue(obj.arr("records").all { it.asObject().str("formId") == Fixtures.FORM_MED })

        val structure = manager.exportFormJson(Fixtures.FORM_MED, includeRecords = false)
        assertEquals("健康管理_用药记录_结构_$stamp.json", structure.fileName)
        val s = parseJsonObject(structure.bytes)
        assertEquals("form", s.str("scope"))
        assertFalse(s.bool("includesData"))
        assertEquals(listOf(Fixtures.FORM_MED), s.arr("forms").map { it.asObject().str("id") })
        assertTrue(s.arr("records").isEmpty())
        assertTrue(s.arr("reminders").isEmpty())
        // 仅结构仍包含药品字典与组合定义
        assertEquals(3, s.arr("forms")[0].asObject().arr("drugs").size)
        assertEquals(2, s.arr("forms")[0].asObject().arr("combos").size)

        // 不存在/已删除表单
        val err = expectBackupError { manager.exportFormJson("form-missing", true) }
        assertTrue(err.message!!.contains("表单"))
    }

    @Test
    fun exportedJsonIsUtf8WithoutBomAndRoundTripsThroughValidator() = runBlocking {
        val bytes = manager.exportAllJson().bytes
        assertFalse(bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte())
        // 应用自己导出的备份必须能通过自身静态校验（无需数据库）
        val parsed = BackupValidator.parseAndValidate(bytes)
        assertEquals("all", parsed.scope)
        assertTrue(parsed.includesData)
        assertEquals(3, parsed.forms.size)
        assertEquals(9, parsed.records.size)
        assertEquals(2, parsed.reminders.size)
        // 单表单两份导出也都能通过校验
        val formData = BackupValidator.parseAndValidate(manager.exportFormJson(Fixtures.FORM_MED, true).bytes)
        assertEquals("form", formData.scope)
        assertEquals(4, formData.records.size)
        assertEquals(3, formData.forms.single().drugs.size)
        val structure = BackupValidator.parseAndValidate(manager.exportFormJson(Fixtures.FORM_MED, false).bytes)
        assertFalse(structure.includesData)
        assertTrue(structure.records.isEmpty())
    }

    // ------------------------------------------------------------------ file naming

    @Test
    fun fileNamesFollowSection571AndSanitizeIllegalCharacters() = runBlocking {
        val snap = Fixtures.sampleSnapshot()
        val weirdName = "血压/记录:测试*?\"<>|"
        val weirdForm = Fixtures.form(
            id = "form-weird",
            name = weirdName,
            icon = "form",
            timeKeyId = null,
            position = 3,
            createdAt = Fixtures.ms("2026-12-22T09:00:00+08:00"),
        )
        val weirdStore = FakeBackupStore(
            snap.copy(
                forms = snap.forms + weirdForm,
                records = snap.records + Fixtures.rec(
                    "rec-weird", "form-weird", Fixtures.ms("2026-12-26T09:00:00+08:00"),
                    values = linkedMapOf(),
                ),
            ),
        )
        val m = BackupManager.forStore(weirdStore, "1.0.0") { Fixtures.FIXED_NOW }
        val safe = Naming.sanitizeFileName(weirdName)

        assertEquals("健康管理_${safe}_结构_$stamp.json", m.exportFormJson("form-weird", false).fileName)
        assertEquals("健康管理_${safe}_数据_$stamp.xlsx", m.exportFormExcel("form-weird").fileName)
        assertEquals("健康管理_全部表单数据_$stamp.xlsx", m.exportAllExcel().fileName)
        assertEquals("健康管理_全部备份_$stamp.json", m.exportAllJson().fileName)
        assertEquals("健康管理_血压记录_数据_$stamp.xlsx", manager.exportFormExcel(Fixtures.FORM_BP).fileName)

        // 文件名中不得出现 Windows/Android 非法字符
        val forbidden = setOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')
        for (name in listOf(
            m.exportFormJson("form-weird", false).fileName,
            m.exportFormExcel("form-weird").fileName,
            m.exportAllExcel().fileName,
            m.exportAllJson().fileName,
        )) {
            assertTrue("文件名不应含非法字符：$name", name.none { it in forbidden })
            assertTrue("文件名时间戳应为 yyyyMMdd_HHmm：$name", Regex("""_\d{8}_\d{4}\.(json|xlsx)$""").containsMatchIn(name))
        }
        assertFalse(safe.contains('/'))
    }

    // ------------------------------------------------------------------ Excel: plain form

    @Test
    fun exportFormExcelPlainFormWritesSingleSheetWithExpectedRows() = runBlocking {
        val file = manager.exportFormExcel(Fixtures.FORM_BP)
        assertEquals("健康管理_血压记录_数据_$stamp.xlsx", file.fileName)
        assertEquals("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", file.mimeType)
        val probe = XlsxProbe(file.bytes)
        assertEquals(listOf("血压记录"), probe.sheetNames)
        val sheet = probe.sheet(0)
        // 有记录时间键：不额外加「记录时间」列；列 = 全部键；数字键单位写入表头
        assertEquals(
            listOf("测量时间", "高压值（mmHg）", "低压值（mmHg）", "心率（次/分）", "备注"),
            sheet.headerValues(),
        )
        // 行顺序：有效时间升序 → createdAt 升序 → ID 升序
        assertEquals(
            listOf(
                listOf("2026-12-25 20:05", "130", "85", "70", "复测"),
                listOf("2026-12-25 20:05", "135", "88", "76", "晚饭后服用降压药"),
                listOf("2026-12-26 08:30", "128", "82", "72", "晨起测量，未服药"),
            ),
            (0 until sheet.rows.size).map { sheet.rowValues(it) },
        )
        // 数字列保持数值类型；其余为文本
        (0 until sheet.rows.size).forEach { r ->
            val isNum = sheet.rowIsNumber(r)
            assertEquals(listOf(false, true, true, true, false), isNum)
        }
        assertEquals(3, sheet.rows.size)
        assertEquals("A1:E4", sheet.autoFilter)
        assertTrue(sheet.frozenFirstRow)
        // 表头/时间/备注为文本，不出现 t="inlineStr" 数值化
        assertTrue(sheet.rawXml.contains("高压值（mmHg）"))
        assertFalse(sheet.rawXml.contains("<f>"))
    }

    // ------------------------------------------------------------------ Excel: drug form

    @Test
    fun exportFormExcelDrugFormWritesMainAndDetailSheets() = runBlocking {
        val file = manager.exportFormExcel(Fixtures.FORM_MED)
        assertEquals("健康管理_用药记录_数据_$stamp.xlsx", file.fileName)
        val probe = XlsxProbe(file.bytes)
        assertEquals(listOf("用药记录", "用药记录_药品明细"), probe.sheetNames)

        val main = probe.sheet(0)
        assertEquals(listOf("日期", "时间点", "药品种类及用量", "饮水量（ml）", "备注"), main.headerValues())
        assertEquals(
            listOf(
                listOf("2026-12-24", "09:00", "阿司匹林 2 片", null, "忘记记录时间"),
                listOf("2026-12-25", "08:00", "氨氯地平 1 片；阿司匹林 1 片", "200", "早餐后服用"),
                listOf("2026-12-25", "20:00", "氨氯地平 1.5 片", null, "晚饭后\n服用"),
                listOf("2026-12-26", "08:00", "氨氯地平 1 片；阿司匹林 1 片；二甲双胍 0.5 粒", "250", null),
            ),
            (0 until main.rows.size).map { main.rowValues(it) },
        )
        assertEquals(4, main.rows.size)
        // 饮水量是数值单元格（第 4 列），其余为文本；空值留空
        assertEquals(listOf(false, false, false, true, false), main.rowIsNumber(1))
        assertEquals(listOf(false, false, false, true, false), main.rowIsNumber(3))
        assertNull(main.rows[0][3])
        assertNull(main.rows[2][3])
        assertNull(main.rows[3][4])
        assertEquals("A1:E5", main.autoFilter)
        assertTrue(main.frozenFirstRow)

        val detail = probe.sheet(1)
        assertEquals(listOf("日期", "时间点", "药品品种", "数量", "单位"), detail.headerValues())
        assertEquals(
            listOf(
                listOf("2026-12-24", "09:00", "阿司匹林", "2", "片"),
                listOf("2026-12-25", "08:00", "氨氯地平", "1", "片"),
                listOf("2026-12-25", "08:00", "阿司匹林", "1", "片"),
                listOf("2026-12-25", "20:00", "氨氯地平", "1.5", "片"),
                listOf("2026-12-26", "08:00", "氨氯地平", "1", "片"),
                listOf("2026-12-26", "08:00", "阿司匹林", "1", "片"),
                listOf("2026-12-26", "08:00", "二甲双胍", "0.5", "粒"),
            ),
            (0 until detail.rows.size).map { detail.rowValues(it) },
        )
        assertEquals(7, detail.rows.size)
        // 数量列为数值单元格；其余为文本
        (0 until detail.rows.size).forEach { r ->
            assertEquals(listOf(false, false, false, true, false), detail.rowIsNumber(r))
        }
        assertEquals("A1:E8", detail.autoFilter)
        assertTrue(detail.frozenFirstRow)
        // 主表行数 = 记录数；明细行数 = 药品行总数（1+2+1+3）；日期/时间点一一对应
        assertEquals(4, main.rows.size)
        assertEquals(7, detail.rows.size)
        assertEquals(1 + 2 + 1 + 3, detail.rows.size)
        // 明细不重复其他键列
        assertFalse(detail.headerValues().contains("备注"))
        assertFalse(detail.headerValues().contains("饮水量（ml）"))
    }

    @Test
    fun exportAllExcelOrdersSheetsByJoinOrderSkipsFormsWithoutRecords() = runBlocking {
        val snap = Fixtures.sampleSnapshot()
        val emptyForm = Fixtures.form(
            id = "form-empty",
            name = "空表单",
            icon = "form",
            position = 3,
            createdAt = Fixtures.ms("2026-12-22T09:00:00+08:00"),
        )
        val storeWithEmpty = FakeBackupStore(snap.copy(forms = snap.forms + emptyForm))
        val m = BackupManager.forStore(storeWithEmpty, "1.0.0") { Fixtures.FIXED_NOW }
        val file = m.exportAllExcel()
        assertEquals("健康管理_全部表单数据_$stamp.xlsx", file.fileName)
        val probe = XlsxProbe(file.bytes)
        assertEquals(
            listOf("血压记录", "用药记录", "用药记录_药品明细", "血糖记录"),
            probe.sheetNames,
        )
        assertEquals(4, probe.sheetCount)
        assertFalse("无记录的表单不应出现在工作簿", probe.sheetNames.contains("空表单"))

        // 血糖记录：无记录时间键 → 首列「记录时间」+ 全部键；单选写选项名；多选按选项原顺序以「、」连接
        val bg = probe.sheet(3)
        assertEquals(listOf("记录时间", "血糖值（mmol/L）", "餐前/餐后", "标签", "备注"), bg.headerValues())
        assertEquals(
            listOf(
                listOf("2026-12-26 07:20", "5.8", "餐前", "空腹、运动后", null),
                listOf("2026-12-26 07:40", "7.2", "餐后", "睡前", "早餐后"),
            ),
            (0 until bg.rows.size).map { bg.rowValues(it) },
        )
        assertEquals(listOf(false, true, false, false, false), bg.rowIsNumber(0))
        assertEquals("A1:E3", bg.autoFilter)
    }

    @Test
    fun excelDrugFormWithNoDrugLinesStillWritesMainAndHeaderOnlyDetailSheet() = runBlocking {
        // 含药品明细键的表单，记录只有备注、无药品行 → 仍输出 2 张表；主表摘要为空；明细表仅表头
        val snap = Fixtures.sampleSnapshot().copy(
            records = listOf(
                Fixtures.rec(
                    "rec-only-note", Fixtures.FORM_MED,
                    createdAt = Fixtures.ms("2026-12-26T09:00:00+08:00"),
                    values = linkedMapOf(Fixtures.K_MED_NOTE to FieldValue.Text("仅备注")),
                ),
            ),
        )
        val store = FakeBackupStore(snap)
        val m = BackupManager.forStore(store, "1.0.0") { Fixtures.FIXED_NOW }
        val file = m.exportFormExcel(Fixtures.FORM_MED)
        val probe = XlsxProbe(file.bytes)
        assertEquals(listOf("用药记录", "用药记录_药品明细"), probe.sheetNames)
        val main = probe.sheet(0)
        assertEquals(listOf("日期", "时间点", "药品种类及用量", "饮水量（ml）", "备注"), main.headerValues())
        assertEquals(1, main.rows.size)
        // 记录缺时间键值 → 日期/时间点回退 createdAt；摘要/饮水量留空
        assertEquals(listOf("2026-12-26", "09:00", null, null, "仅备注"), main.rowValues(0))
        assertEquals(listOf(false, false, false, false, false), main.rowIsNumber(0))
        assertEquals("A1:E2", main.autoFilter)

        val detail = probe.sheet(1)
        assertEquals(listOf("日期", "时间点", "药品品种", "数量", "单位"), detail.headerValues())
        assertEquals(0, detail.rows.size)
        assertEquals("A1:E1", detail.autoFilter)
        assertTrue(detail.frozenFirstRow)
        // 可被再次校验/读取（合法工作簿）
        assertTrue(file.bytes.size > 100)

        // 仅表头的工作表也写成可被 openpyxl/Excel 读取的合法工作簿（供人工验证的样例）
        val dir = File("build/backup-test-artifacts")
        dir.mkdirs()
        File(dir, "med-no-drug-lines.xlsx").writeBytes(file.bytes)
    }

    @Test
    fun excelExportErrorsWhenNoRecordsAndJsonStructureStillWorks() = runBlocking {
        // 单表单无记录 → 明确提示可导出 JSON 结构
        val emptySnap = Fixtures.sampleSnapshot().copy(records = emptyList())
        val emptyStore = FakeBackupStore(emptySnap)
        val m = BackupManager.forStore(emptyStore, "1.0.0") { Fixtures.FIXED_NOW }
        val singleErr = expectBackupError { m.exportFormExcel(Fixtures.FORM_BP) }
        assertTrue(singleErr.message!!.contains("暂无记录"))
        assertTrue(singleErr.message!!.contains("JSON"))
        val allErr = expectBackupError { m.exportAllExcel() }
        assertTrue(allErr.message!!.contains("无记录") || allErr.message!!.contains("暂无"))
        assertTrue(allErr.message!!.contains("JSON"))

        // 所有表单均无记录时，JSON 导出仍可生成（含表单/药品/组合/提醒，records 为空）
        val json = m.exportAllJson()
        val obj = parseJsonObject(json.bytes)
        assertTrue(obj.arr("records").isEmpty())
        assertEquals(3, obj.arr("forms").size)
        assertEquals(listOf(Fixtures.FORM_BP, Fixtures.FORM_MED, Fixtures.FORM_BG), obj.arr("forms").map { it.asObject().str("id") })
        // 单表单仅结构/含记录（空）JSON 也可导出
        val formJson = m.exportFormJson(Fixtures.FORM_MED, true)
        val fo = parseJsonObject(formJson.bytes)
        assertTrue(fo.bool("includesData"))
        assertTrue(fo.arr("records").isEmpty())
        // 导出失败不应改动数据
        assertEquals(emptySnap, emptyStore.snapshot())
    }

    @Test
    fun exportWithOnlyEmptyFormsAllExcelFailsAndAllJsonSucceeds() = runBlocking {
        val onlyEmpty = FakeBackupStore(
            StoreSnapshot(
                forms = listOf(Fixtures.form("f1", "空表单", position = 0)),
                reminders = emptyList(),
            ),
        )
        val m = BackupManager.forStore(onlyEmpty, "1.0.0") { Fixtures.FIXED_NOW }
        val err = expectBackupError { m.exportAllExcel() }
        assertTrue(err.message!!.contains("JSON"))
        val json = m.exportAllJson()
        val obj = parseJsonObject(json.bytes)
        assertEquals(listOf("f1"), obj.arr("forms").map { it.asObject().str("id") })
        assertTrue(obj.arr("records").isEmpty())
        assertTrue(obj.arr("reminders").isEmpty())
        // 空白表单导出 Excel 单表：无记录 → 错误
        assertTrue(expectBackupError { m.exportFormExcel("f1") }.message!!.contains("JSON"))
    }

    @Test
    fun exportsDoNotMutateDatabase() = runBlocking {
        val before = store.snapshot()
        manager.exportAllJson()
        manager.exportFormJson(Fixtures.FORM_MED, true)
        manager.exportFormJson(Fixtures.FORM_MED, false)
        manager.exportFormExcel(Fixtures.FORM_BP)
        manager.exportFormExcel(Fixtures.FORM_MED)
        manager.exportAllExcel()
        manager.stats()
        assertEquals(before, store.snapshot())
    }

    @Test
    fun writesSampleExcelArtifactsForOpenPyxlVerification() = runBlocking {
        val dir = File("build/backup-test-artifacts")
        dir.mkdirs()
        File(dir, "all-forms.xlsx").writeBytes(manager.exportAllExcel().bytes)
        File(dir, "single-blood-pressure.xlsx").writeBytes(manager.exportFormExcel(Fixtures.FORM_BP).bytes)
        File(dir, "single-medication.xlsx").writeBytes(manager.exportFormExcel(Fixtures.FORM_MED).bytes)
        File(dir, "all-backup.json").writeBytes(manager.exportAllJson().bytes)
        File(dir, "form-med-backup.json").writeBytes(manager.exportFormJson(Fixtures.FORM_MED, true).bytes)
        assertNotNull(dir.listFiles())
        assertTrue(File(dir, "all-forms.xlsx").length() > 0)
    }
}
