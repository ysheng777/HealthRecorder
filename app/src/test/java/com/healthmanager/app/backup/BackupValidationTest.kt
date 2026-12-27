package com.healthmanager.app.backup

import com.healthmanager.app.domain.FieldValue
import com.healthmanager.app.domain.KeyTypes
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 导入静态校验测试（附录 B / 5.7.4）：以应用自身导出的合法备份为基底做定点变异，
 * 验证合法备份通过、各类非法输入被拒绝且错误信息带定位，以及动态规则不追溯。
 */
class BackupValidationTest {
    private val base: JsonObject = runBlocking { parseJsonObject(Fixtures.sampleManager().exportAllJson().bytes) }

    // ---- helpers ---------------------------------------------------------

    private fun obj(vararg pairs: Pair<String, JsonElement>): JsonObject = JsonObject(linkedMapOf(*pairs))

    private fun accept(json: JsonObject): BackupData = BackupValidator.parseAndValidate(json.toBytes())

    private fun reject(json: JsonObject, vararg expected: String): BackupException {
        val err = expectBackupError { BackupValidator.parseAndValidate(json.toBytes()) }
        expected.forEach { part ->
            assertTrue("错误信息缺少「$part」：${err.message}", err.message!!.contains(part))
        }
        return err
    }

    private fun form(index: Int): JsonObject = base.arr("forms")[index].asObject()

    private fun keyOf(formIndex: Int, keyIndex: Int): JsonObject = form(formIndex).arr("projects")[keyIndex].asObject()

    private fun tagOptions(): JsonArray = keyOf(2, 2).arr("options")

    private fun mealOptions(): JsonArray = keyOf(2, 1).arr("options")

    private fun medDrug(index: Int): JsonObject = form(1).arr("drugs")[index].asObject()

    /** 单表单（含记录）合法备份：scope=form + 1 个表单 + 该表单记录 + 空提醒。 */
    private fun validFormScope(): JsonObject {
        val med = form(1)
        val medRecords = base.arr("records").filter { it.asObject().str("formId") == Fixtures.FORM_MED }
        return base
            .with("scope", jsonStr("form"))
            .with("includesData", jsonBool(true))
            .with("forms", JsonArray(listOf(med)))
            .with("records", JsonArray(medRecords))
            .with("reminders", JsonArray(emptyList()))
    }

    /** 仅含记录时间键的血压表单（其记录只有时间值）。 */
    private fun onlyTimeKeyForm(): JsonObject {
        val bp = form(0)
        val timeKey = keyOf(0, 0)
        val bpRecords = base.arr("records").filter { it.asObject().str("formId") == Fixtures.FORM_BP }.map { el ->
            val r = el.asObject()
            val timeValue = r.obj("values")[Fixtures.K_BP_TIME] ?: jsonNull()
            r.with("values", obj(Fixtures.K_BP_TIME to timeValue))
        }
        return base
            .with("scope", jsonStr("form"))
            .with("includesData", jsonBool(true))
            .with("forms", JsonArray(listOf(bp.with("projects", JsonArray(listOf(timeKey))).with("drugs", JsonArray(emptyList())).with("combos", JsonArray(emptyList())))))
            .with("records", JsonArray(bpRecords))
            .with("reminders", JsonArray(emptyList()))
    }

    // ---- valid backups ---------------------------------------------------

    @Test
    fun exportedBackupsParseIntoExpectedModel() {
        val data = accept(base)
        assertEquals("all", data.scope)
        assertTrue(data.includesData)
        assertEquals("1.0.0", data.appVersion)
        assertEquals(isoMillisAt(Fixtures.FIXED_NOW), data.exportedAt)

        // 表单/键/选项/药品/组合
        assertEquals(listOf(Fixtures.FORM_BP, Fixtures.FORM_MED, Fixtures.FORM_BG), data.forms.map { it.id })
        val bp = data.forms[0]
        assertEquals("血压记录", bp.name)
        assertEquals("blood_pressure", bp.presetType)
        assertEquals(Fixtures.K_BP_TIME, bp.timeKeyId)
        assertEquals(5, bp.keys.size)
        assertEquals("mmHg", bp.keys[1].unit)
        assertEquals(30.0, bp.keys[1].min!!, 0.0)
        assertEquals(300.0, bp.keys[1].max!!, 0.0)
        assertTrue(bp.keys[0].required)
        assertTrue(bp.keys[4].multiline)

        val med = data.forms[1]
        assertEquals(KeyTypes.DRUG_ITEMS, med.drugKey!!.type)
        assertEquals(1, med.drugKeyCount)
        assertEquals(listOf("氨氯地平", "阿司匹林", "二甲双胍"), med.drugs.map { it.name })
        assertEquals(listOf("片", "片", "粒"), med.drugs.map { it.unit })
        assertEquals(1.0, med.drugs[0].defaultQuantity!!, 0.0)
        assertEquals(1.0, med.drugs[1].defaultQuantity!!, 0.0)
        assertNull(med.drugs[2].defaultQuantity)
        assertTrue(med.drugs[2].disabled)
        assertFalse(med.drugs[0].disabled)
        assertEquals(listOf("早间组合", "晚间组合"), med.combos.map { it.name })
        assertEquals(listOf("d-aml", "d-asp"), med.combos[0].items.map { it.drugId })
        assertEquals(listOf(1.0, 1.0), med.combos[0].items.map { it.quantity })
        assertEquals(1.5, med.combos[1].items.single().quantity, 0.0)

        val bg = data.forms[2]
        assertNull(bg.presetType)
        assertNull(bg.timeKeyId)
        assertEquals(KeyTypes.SINGLE_SELECT, bg.keys[1].type)
        assertEquals(4, bg.keys[2].options.size)
        assertEquals(listOf("空腹", "运动后", "睡前", "旧标签"), bg.keys[2].options.map { it.label })
        assertTrue(bg.keys[2].options[3].disabled)
        assertFalse(bg.keys[2].options[0].disabled)

        // 记录：值类型与时间戳
        assertEquals(Fixtures.EXPECTED_RECORD_IDS, data.records.map { it.id })
        val med1 = data.records.first { it.id == Fixtures.R_MED_1 }
        assertEquals(Fixtures.ms("2026-12-25T08:05:00+08:00"), med1.createdAt)
        assertEquals(Fixtures.ms("2026-12-25T08:10:00+08:00"), med1.updatedAt)
        assertEquals(Fixtures.FORM_MED, med1.formId)
        assertEquals("2026-12-25T08:00:00+08:00", (med1.values[Fixtures.K_MED_TIME] as FieldValue.DateTime).value)
        assertEquals(200.0, (med1.values[Fixtures.K_MED_WATER] as FieldValue.Num).value, 0.0)
        assertEquals("早餐后服用", (med1.values[Fixtures.K_MED_NOTE] as FieldValue.Text).value)
        val drugs = med1.values[Fixtures.K_MED_DRUGS] as FieldValue.Drugs
        assertEquals(listOf(Fixtures.D_AML, Fixtures.D_ASP), drugs.items.map { it.drugId })
        assertEquals(listOf(1.0, 1.0), drugs.items.map { it.quantity })
        assertNull("内部模型不保留 drugName/unit 快照", drugs.items[0].drugName)

        val med3 = data.records.first { it.id == Fixtures.R_MED_3 }
        val med3Drugs = (med3.values[Fixtures.K_MED_DRUGS] as FieldValue.Drugs).items
        assertEquals(3, med3Drugs.size)
        assertEquals(Fixtures.D_MET, med3Drugs[2].drugId)
        assertEquals(0.5, med3Drugs[2].quantity, 0.0)
        assertFalse(med3.values.containsKey(Fixtures.K_MED_NOTE))

        val med4 = data.records.first { it.id == Fixtures.R_MED_4 }
        assertFalse("缺少时间键值不写回", med4.values.containsKey(Fixtures.K_MED_TIME))

        // 多选按选项顺序规整；空备注省略
        val bg1 = data.records.first { it.id == Fixtures.R_BG_1 }
        assertEquals(listOf(Fixtures.O_FASTING, Fixtures.O_EXERCISE), (bg1.values[Fixtures.K_BG_TAGS] as FieldValue.Multi).optionIds)
        assertEquals(Fixtures.O_BEFORE, (bg1.values[Fixtures.K_BG_MEAL] as FieldValue.Single).optionId)
        assertFalse(bg1.values.containsKey(Fixtures.K_BG_NOTE))

        // 提醒
        assertEquals(listOf(Fixtures.REM_1, Fixtures.REM_2), data.reminders.map { it.id })
        assertEquals("早晚降压药", data.reminders[0].name)
        assertEquals(Fixtures.FORM_BP, data.reminders[0].formId)
        assertEquals(listOf("08:00", "20:00"), data.reminders[0].times)
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7), data.reminders[0].weekdays)
        assertTrue(data.reminders[0].enabled)
        assertNull(data.reminders[1].formId)
        assertFalse(data.reminders[1].enabled)

        // 单表单（含记录）与仅结构
        val formData = accept(validFormScope())
        assertEquals("form", formData.scope)
        assertEquals(1, formData.forms.size)
        assertEquals(4, formData.records.size)
        assertTrue(formData.reminders.isEmpty())

        val structure = validFormScope()
            .with("includesData", jsonBool(false))
            .with("records", JsonArray(emptyList()))
        val s = accept(structure)
        assertFalse(s.includesData)
        assertTrue(s.records.isEmpty())
        // 仅结构仍含药品字典/组合
        assertEquals(3, s.forms.single().drugs.size)
        assertEquals(2, s.forms.single().combos.size)
    }

    @Test
    fun utf8BomAndUnknownRootFieldsAreTolerated() {
        val withBom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + base.toBytes()
        val parsed = BackupValidator.parseAndValidate(withBom)
        assertEquals(3, parsed.forms.size)
        val unknown = base
            .with("futureField", obj("a" to jsonNum(1)))
            .with("comment", jsonStr("ignored"))
            .with("futureNumber", jsonNum(2))
        assertTrue(accept(unknown).forms.isNotEmpty())
        // 未知字段不会污染模型
        assertEquals(base.arr("forms").size, accept(unknown).forms.size)
    }

    // ---- syntax / format / version / top-level ---------------------------

    @Test
    fun syntaxEncodingAndTopLevelFormatAreValidated() {
        fun check(bytes: ByteArray, vararg expected: String) {
            val err = expectBackupError { BackupValidator.parseAndValidate(bytes) }
            expected.forEach { assertTrue("错误信息缺少「$it」：${err.message}", err.message!!.contains(it)) }
        }

        check("{not json".toByteArray(), "JSON 语法错误")
        check("".toByteArray(), "空")
        check(byteArrayOf(0xC3.toByte(), 0x28), "UTF-8")
        check("[]".toByteArray(), "顶层", "对象")
        check("null".toByteArray(), "顶层", "对象")
        check("\"text\"".toByteArray(), "顶层", "对象")

        // 深度嵌套不崩溃（StackOverflow 被捕获为 BackupException）
        val deep = "{\"format\":\"health-manager-backup\",\"x\":" + "[".repeat(20000) + "0" + "]".repeat(20000) + "}"
        val deepErr = expectBackupError { BackupValidator.parseAndValidate(deep.toByteArray()) }
        assertTrue(deepErr.message!!.isNotBlank())

        check(base.without("format").toBytes(), "format")
        check(base.with("format", jsonStr("other")).toBytes(), "format", "health-manager-backup")
        check(base.with("format", jsonNum(1)).toBytes(), "format", "字符串")
        check(base.without("formatVersion").toBytes(), "formatVersion")
        check(base.with("formatVersion", jsonNum(3)).toBytes(), "版本过新", "升级")
        check(base.with("formatVersion", jsonNum(0)).toBytes(), "formatVersion", "1")
        check(base.with("formatVersion", jsonNum(-1)).toBytes(), "formatVersion")
        check(base.with("formatVersion", jsonStr("1")).toBytes(), "formatVersion", "整数")
        check(base.with("formatVersion", jsonNum(1.5)).toBytes(), "formatVersion", "整数")
        // 1.0 / 1e0 不是整数字面量：按「非整数」拒绝（仅接受 1）
        check(base.with("formatVersion", jsonNum(1.0)).toBytes(), "formatVersion", "整数")
        check(base.without("scope").toBytes(), "scope")
        check(base.with("scope", jsonStr("x")).toBytes(), "scope")
        check(base.without("includesData").toBytes(), "includesData")
        check(base.with("includesData", jsonStr("true")).toBytes(), "includesData", "布尔")
        check(base.without("exportedAt").toBytes(), "exportedAt")
        check(base.with("exportedAt", jsonNum(1)).toBytes(), "exportedAt")
        check(base.with("exportedAt", jsonStr("2026-12-26 10:30")).toBytes(), "exportedAt", "ISO 8601")
        check(base.with("exportedAt", jsonStr("2026-12-26T10:30:00")).toBytes(), "exportedAt")
        check(base.without("appVersion").toBytes(), "appVersion")
        check(base.with("appVersion", jsonStr("")).toBytes(), "appVersion")
        check(base.with("appVersion", jsonStr("   ")).toBytes(), "appVersion")
        check(base.with("forms", jsonStr("x")).toBytes(), "forms", "数组")
        check(base.without("forms").toBytes(), "forms")
        check(base.with("records", jsonStr("x")).toBytes(), "records", "数组")
        check(base.without("records").toBytes(), "records")
        check(base.with("reminders", jsonNum(1)).toBytes(), "reminders", "数组")
        check(base.without("reminders").toBytes(), "reminders")
        check(base.with("futureField", jsonStr("x")).toBytes().let { base.with("name", jsonStr("x")).toBytes() }, "name", "不适用于当前对象")
    }

    @Test
    fun scopeAndIncludesDataConstraintsAreEnforced() {
        val formScope = validFormScope()
        assertTrue(accept(formScope).records.isNotEmpty())

        // scope=all 必须包含数据
        reject(base.with("includesData", jsonBool(false)), "includesData", "true")
        // scope=form：恰好 1 个表单；includesData=false 时不得含记录；reminders 必须为空
        reject(formScope.with("forms", JsonArray(base.arr("forms"))), "scope=form", "1 个表单")
        reject(formScope.with("forms", JsonArray(emptyList())), "scope=form", "1 个表单")
        reject(formScope.with("includesData", jsonBool(false)), "includesData=false", "不得包含记录")
        reject(formScope.with("reminders", JsonArray(listOf(base.arr("reminders")[0]))), "reminders", "空数组")
        reject(formScope.updateRecord(0) { it.with("formId", jsonStr(Fixtures.FORM_BP)) }, "不存在的表单")
        // scope=form + includesData=false + 空记录 + 空提醒 → 合法
        accept(formScope.with("includesData", jsonBool(false)).with("records", JsonArray(emptyList())))
        // 缺少 includesData 时与其他顶层错误一并报告
        reject(formScope.without("includesData"), "includesData")
    }

    // ---- form config ------------------------------------------------------

    @Test
    fun formStaticConfigIsValidated() {
        reject(base.updateForm(0) { it.with("name", jsonStr("a".repeat(21))) }, "表单名称", "20")
        reject(base.updateForm(0) { it.with("name", jsonStr("   ")) }, "表单名称", "不能为空")
        reject(base.updateForm(0) { it.with("name", jsonStr("血\n压")) }, "表单名称", "控制字符")
        reject(base.updateForm(0) { it.with("name", jsonStr("血\t压")) }, "表单名称", "控制字符")
        reject(base.updateForm(1) { it.with("name", jsonStr("血压记录")) }, "表单名称", "重复")
        reject(base.updateForm(2) { it.with("name", jsonStr(" 血压记录 ")) }, "表单名称", "重复", "血压记录")
        reject(base.updateForm(0) { it.without("name") }, "name")
        reject(base.updateForm(0) { it.with("name", jsonNum(1)) }, "name", "字符串")
        reject(base.updateForm(0) { it.with("icon", jsonStr("star")) }, "icon")
        reject(base.updateForm(0) { it.without("icon") }, "icon")
        reject(base.updateForm(0) { it.with("presetType", jsonStr("other")) }, "presetType")
        reject(base.updateForm(2) { it.with("presetType", jsonStr("blood_pressure")) }, "presetType", "重复")
        reject(base.updateForm(2) { it.with("presetType", jsonStr("medication")) }, "presetType", "重复", "medication")
        reject(base.updateForm(0) { it.with("presetType", jsonStr("")) }, "presetType")
        // timeProjectId
        reject(base.updateForm(0) { it.with("timeProjectId", jsonStr("k-nope")) }, "timeProjectId", "不存在")
        reject(base.updateForm(0) { it.with("timeProjectId", jsonStr(Fixtures.K_BP_SYS)) }, "timeProjectId", "不是日期时间项目")
        reject(base.updateForm(0) { it.without("timeProjectId") }, "缺少 timeProjectId")
        reject(base.updateForm(0) { it.with("timeProjectId", jsonStr("")) }, "timeProjectId", "不能为空")
        reject(base.updateForm(0) { it.with("timeProjectId", jsonNum(1)) }, "timeProjectId", "字符串或 null")
        reject(base.updateKey(0, 0) { it.with("required", jsonBool(false)) }, "记录时间项目", "必须为必填")
        reject(base.updateKey(0, 0) { it.without("required") }, "required", "必须为必填")
        // 时间戳
        reject(base.updateForm(0) { it.with("updatedAt", jsonStr("2026-12-19T09:00:00+08:00")) }, "updatedAt", "不得早于 createdAt")
        reject(base.updateForm(0) { it.with("createdAt", jsonStr("2026-12-20 09:00")) }, "createdAt", "ISO 8601")
        reject(base.updateForm(0) { it.without("updatedAt") }, "updatedAt")
        // 数组字段
        reject(base.updateForm(0) { it.without("projects") }, "projects")
        reject(base.updateForm(0) { it.with("projects", jsonStr("x")) }, "projects", "数组")
        reject(base.updateForm(0) { it.without("drugs") }, "drugs")
        reject(base.updateForm(0) { it.with("drugs", jsonStr("x")) }, "drugs", "数组")
        reject(base.updateForm(0) { it.without("combos") }, "combos")
        reject(base.updateForm(0) { it.with("combos", jsonStr("x")) }, "combos", "数组")
        reject(base.with("forms", JsonArray(listOf(jsonStr("x")))), "表单", "对象")
        // 无药品明细键的表单：drugs/combos 必须为空
        reject(base.updateForm(0) { it.with("drugs", JsonArray(listOf(medDrug(0)))) }, "没有药品明细项目", "drugs")
        reject(base.updateForm(2) { it.with("combos", JsonArray(listOf(form(1).arr("combos")[0]))) }, "没有药品明细项目", "combos")
        // 每个表单最多 1 个药品明细键
        reject(base.updateKey(1, 2) { it.with("type", jsonStr(KeyTypes.DRUG_ITEMS)).without("unit") }, "药品明细项目", "最多 1 个")
        // 名称去首尾空格后存储；20 字符边界接受
        val trimmed = accept(
            base.updateForm(2) { it.with("name", jsonStr(" 血糖记录 ")) }
                .updateKey(2, 1) { it.with("name", jsonStr(" 餐前/餐后 ")) },
        )
        assertEquals("血糖记录", trimmed.forms[2].name)
        assertEquals("餐前/餐后", trimmed.forms[2].keys[1].name)
        val twenty = accept(base.updateForm(2) { it.with("name", jsonStr("一".repeat(20))) })
        assertEquals("一".repeat(20), twenty.forms[2].name)
    }

    // ---- key config -------------------------------------------------------

    @Test
    fun keyStaticConfigIsValidated() {
        // 名称
        reject(base.updateKey(0, 1) { it.with("name", jsonStr("低压值")) }, "项目名称", "重复")
        reject(base.updateKey(0, 0) { it.with("name", jsonStr("高压值")) }, "项目名称", "重复")
        reject(base.updateKey(0, 1) { it.with("name", jsonStr("A".repeat(21))) }, "项目名称", "20")
        reject(base.updateKey(0, 1) { it.with("name", jsonStr("  ")) }, "项目名称", "不能为空")
        reject(base.updateKey(0, 1) { it.with("name", jsonStr("高压\n值")) }, "项目名称", "控制字符")
        reject(base.updateKey(0, 1) { it.without("name") }, "name")
        reject(base.updateKey(0, 1) { it.with("id", jsonStr("")) }, "id", "不能为空")
        // 类型
        reject(base.updateKey(0, 1) { it.with("type", jsonStr("foo")) }, "type", "非法")
        reject(base.updateKey(0, 1) { it.without("type") }, "type")
        reject(base.updateKey(0, 1) { it.without("required") }, "required")
        reject(base.updateKey(0, 1) { it.with("required", jsonStr("true")) }, "required", "布尔")
        // unit：仅数字键，0–16 字符
        reject(base.updateKey(0, 1) { it.with("unit", jsonStr("12345678901234567")) }, "unit", "16")
        // 16 字符单位（去掉首尾空格后）合法
        assertEquals("1234567890123456", accept(base.updateKey(0, 1) { it.with("unit", jsonStr(" 1234567890123456 ")) }).forms[0].keys[1].unit)
        reject(base.updateKey(0, 4) { it.with("unit", jsonStr("mg")) }, "unit", "仅适用于数字项目")
        reject(base.updateKey(2, 1) { it.with("unit", jsonStr("x")) }, "unit", "仅适用于数字项目")
        reject(base.updateKey(0, 1) { it.with("unit", jsonNum(1)) }, "unit", "字符串")
        // multiline：仅文本键；false/空值不算设置
        reject(base.updateKey(0, 1) { it.with("multiline", jsonBool(true)) }, "multiline", "仅适用于文本项目")
        reject(base.updateKey(1, 0) { it.with("multiline", jsonBool(true)) }, "multiline", "仅适用于文本项目")
        reject(base.updateKey(2, 1) { it.with("multiline", jsonBool(true)) }, "multiline", "仅适用于文本项目")
        reject(base.updateKey(0, 4) { it.with("multiline", jsonStr("yes")) }, "multiline", "布尔")
        // min / max：仅数字键、范围、最多 2 位、min ≤ max
        reject(base.updateKey(0, 4) { it.with("min", jsonNum(0)) }, "min", "仅适用于数字项目")
        reject(base.updateKey(2, 1) { it.with("max", jsonNum(5)) }, "max", "仅适用于数字项目")
        reject(base.updateKey(0, 1) { it.with("min", jsonNum(1.234)) }, "min", "最多 2 位")
        reject(base.updateKey(0, 1) { it.with("max", jsonNum(1.234)) }, "max", "最多 2 位")
        reject(base.updateKey(0, 1) { it.with("min", jsonNum(1000000)) }, "min", "-999999–999999")
        reject(base.updateKey(0, 1) { it.with("max", jsonNum(-1000000)) }, "max", "-999999–999999")
        reject(base.updateKey(0, 1) { it.with("min", jsonStr("0")) }, "min", "必须为数字")
        reject(base.updateKey(0, 1) { it.with("min", jsonBool(true)) }, "min", "必须为数字")
        reject(base.updateKey(0, 1) { it.with("min", jsonNum(300)).with("max", jsonNum(30)) }, "min", "不能大于 max")
        // hint：0–40、不允许换行/控制字符；空串/null 视为未提供
        reject(base.updateKey(0, 1) { it.with("hint", jsonStr("a".repeat(41))) }, "hint", "40")
        reject(base.updateKey(0, 1) { it.with("hint", jsonStr("第一行\n第二行")) }, "hint", "控制字符")
        reject(base.updateKey(0, 1) { it.with("hint", jsonNum(1)) }, "hint", "字符串")
        // options：单选/多选必须提供数组；其他类型不得非空
        reject(base.updateKey(2, 1) { it.without("options") }, "options", "缺少", "单选/多选")
        reject(base.updateKey(2, 1) { it.with("options", jsonNull()) }, "options", "必须为数组")
        reject(base.updateKey(2, 1) { it.with("options", jsonStr("x")) }, "options", "必须为数组")
        reject(base.updateKey(0, 1) { it.with("options", JsonArray(listOf(obj("id" to jsonStr("o-x"), "label" to jsonStr("选项"))))) }, "options", "仅适用于单选/多选项目")
        reject(base.updateKey(0, 4) { it.with("options", JsonArray(listOf(obj("id" to jsonStr("o-x"), "label" to jsonStr("选项"))))) }, "options", "仅适用于单选/多选项目")
        reject(base.updateKey(1, 1) { it.with("options", JsonArray(listOf(obj("id" to jsonStr("o-x"), "label" to jsonStr("选项"))))) }, "options", "仅适用于单选/多选项目")

        // 选项校验
        reject(base.updateKey(2, 2) { it.with("options", JsonArray(tagOptions().toList() + obj("id" to jsonStr("o-new"), "label" to jsonStr(" 空腹 ")))) }, "选项名称", "重复", "空腹")
        reject(base.updateKey(2, 2) { it.with("options", JsonArray(tagOptions().toList() + obj("id" to jsonStr("o-new"), "label" to jsonStr("a".repeat(21))))) }, "选项名称", "20")
        reject(base.updateKey(2, 2) { it.with("options", JsonArray(tagOptions().toList() + obj("id" to jsonStr("o-new"), "label" to jsonStr("  ")))) }, "选项名称", "不能为空")
        reject(base.updateKey(2, 2) { it.with("options", JsonArray(tagOptions().toList() + obj("id" to jsonStr("o-new"), "label" to jsonStr("标\n签")))) }, "选项名称", "控制字符")
        reject(base.updateKey(2, 2) { it.with("options", JsonArray(tagOptions().toList() + obj("id" to jsonStr("o-fasting"), "label" to jsonStr("新选项")))) }, "选项 ID", "重复")
        reject(base.updateKey(2, 2) { it.with("options", JsonArray(tagOptions().toList() + obj("id" to jsonStr(""), "label" to jsonStr("新选项")))) }, "id", "不能为空")
        reject(base.updateKey(2, 2) { it.with("options", JsonArray(tagOptions().toList() + obj("id" to jsonStr("o-new"), "label" to jsonStr("新选项"), "disabled" to jsonStr("true")))) }, "disabled", "布尔")
        reject(base.updateKey(2, 2) { it.with("options", JsonArray(listOf(obj("label" to jsonStr("无 ID"))))) }, "id")
        reject(base.updateKey(2, 2) { it.with("options", JsonArray(listOf(jsonStr("x")))) }, "选项", "对象")
        // 选停用选项允许（标签唯一性含停用项）

        // 选项上的不适用已知字段（非空即拒绝）
        reject(
            base.updateKey(2, 2) { it.with("options", JsonArray(tagOptions().mapIndexed { i, e -> if (i == 0) e.asObject().with("unit", jsonStr("片")) else e })) },
            "选项", "字段 unit 不适用于当前对象",
        )
        reject(
            base.updateKey(2, 2) { it.with("options", JsonArray(tagOptions().mapIndexed { i, e -> if (i == 0) e.asObject().with("defaultQuantity", jsonNum(1)) else e })) },
            "字段 defaultQuantity 不适用于当前对象",
        )

        // 空值/默认值的不适用字段可接受：multiline=false、unit:null/""、options:[]、hint:""、min:null
        val accepted = accept(
            base.updateKey(0, 1) { it.with("multiline", jsonBool(false)).with("hint", jsonStr("")).with("min", jsonNull()) }
                .updateKey(0, 4) { it.with("unit", jsonStr("")).with("unit", jsonNull()).with("options", JsonArray(emptyList())) }
                .updateKey(2, 1) { it.with("multiline", jsonBool(false)).with("unit", jsonNull()) },
        )
        assertEquals(5, accepted.forms[0].keys.size)
        assertFalse(accepted.forms[0].keys[1].multiline)
        assertNull(accepted.forms[0].keys[1].hint)
        assertNull(accepted.forms[0].keys[1].min)
        assertNull(accepted.forms[0].keys[4].unit)
        assertNull(accepted.forms[2].keys[1].unit)
    }

    // ---- drugs / combos ---------------------------------------------------

    @Test
    fun drugDictionaryConfigIsValidated() {
        reject(base.updateDrug(1, 1) { it.with("name", jsonStr("氨氯地平")) }, "药品名称", "重复")
        reject(base.updateDrug(1, 1) { it.with("name", jsonStr(" 氨氯地平 ")) }, "药品名称", "重复")
        reject(base.updateDrug(1, 0) { it.with("name", jsonStr("a".repeat(21))) }, "药品名称", "20")
        reject(base.updateDrug(1, 0) { it.with("name", jsonStr("  ")) }, "药品名称", "不能为空")
        reject(base.updateDrug(1, 0) { it.with("name", jsonStr("药\n名")) }, "药品名称", "控制字符")
        reject(base.updateDrug(1, 0) { it.without("name") }, "name")
        reject(base.updateDrug(1, 0) { it.without("unit") }, "unit")
        reject(base.updateDrug(1, 0) { it.with("unit", jsonStr("  ")) }, "unit", "不能为空")
        reject(base.updateDrug(1, 0) { it.with("unit", jsonStr("12345678901234567")) }, "unit", "16")
        // 单位去除首尾空格后 16 字符 → 合法并存储 trim 后值
        val unit16 = accept(base.updateDrug(1, 0) { it.with("unit", jsonStr(" 1234567890123456 ")) })
        assertEquals("1234567890123456", unit16.forms[1].drugs[0].unit)
        // defaultQuantity 非法：字符串/0/负数/越界/3 位小数/布尔
        for (bad in listOf<JsonElement>(jsonStr("1"), jsonNum(0), jsonNum(-1), jsonNum(10000), jsonNum(1.234), jsonNum(0.001), jsonBool(true), jsonStr(""))) {
            reject(base.updateDrug(1, 0) { it.with("defaultQuantity", bad) }, "defaultQuantity")
        }
        reject(base.updateDrug(1, 0) { it.with("disabled", jsonStr("true")) }, "disabled", "布尔")
        // 边界：0.01、9999、1.5、显式 null
        val ok = accept(
            base.updateDrug(1, 0) { it.with("defaultQuantity", jsonNum(0.01)) }
                .updateDrug(1, 1) { it.with("defaultQuantity", jsonNum(9999)) },
        )
        assertEquals(0.01, ok.forms[1].drugs[0].defaultQuantity!!, 0.0)
        assertEquals(9999.0, ok.forms[1].drugs[1].defaultQuantity!!, 0.0)
        assertNull(accept(base.updateDrug(1, 2) { it.with("defaultQuantity", jsonNull()) }).forms[1].drugs[2].defaultQuantity)
        // 不适用字段：药品带 label/type/options 等非空值拒绝
        reject(base.updateDrug(1, 0) { it.with("label", jsonStr("x")) }, "药品", "字段 label 不适用于当前对象")
        reject(base.updateDrug(1, 0) { it.with("type", jsonStr("number")) }, "字段 type 不适用于当前对象")
        reject(base.updateDrug(1, 0) { it.with("options", JsonArray(listOf(jsonStr("x")))) }, "字段 options 不适用于当前对象")
        // 未知字段 position 忽略
        accept(base.updateDrug(1, 0) { it.with("position", jsonNum(0)).with("futureField", jsonStr("x")) })
        // 最多 200 种药
        val extra = (0 until 198).map { i ->
            obj("id" to jsonStr("d-extra-$i"), "name" to jsonStr("加药$i"), "unit" to jsonStr("片"))
        }
        val tooMany = base.updateForm(1) { f -> f.with("drugs", JsonArray(f.arr("drugs") + extra)) }
        reject(tooMany, "药品数量超过上限", "200")
        // 恰好 200 种接受
        val exactly200 = base.updateForm(1) { f -> f.with("drugs", JsonArray(f.arr("drugs") + extra.dropLast(1))) }
        assertEquals(200, accept(exactly200).forms[1].drugs.size)
    }

    @Test
    fun comboConfigIsValidated() {
        // 名称唯一 / 长度 / 控制字符
        reject(base.updateCombo(1, 1) { it.with("name", jsonStr("早间组合")) }, "快捷组合名称", "重复")
        reject(base.updateCombo(1, 1) { it.with("name", jsonStr(" 早间组合 ")) }, "快捷组合名称", "重复")
        reject(base.updateCombo(1, 0) { it.with("name", jsonStr("a".repeat(21))) }, "快捷组合名称", "20")
        reject(base.updateCombo(1, 0) { it.with("name", jsonStr("  ")) }, "快捷组合名称", "不能为空")
        reject(base.updateCombo(1, 0) { it.with("name", jsonStr("组\n合")) }, "快捷组合名称", "控制字符")
        reject(base.updateCombo(1, 0) { it.without("name") }, "name")
        // items 数量 1–30
        reject(base.updateCombo(1, 0) { it.with("items", JsonArray(emptyList())) }, "items 数量必须为 1–30", "0")
        val repeated = (0 until 31).map { obj("drugId" to jsonStr(Fixtures.D_AML), "quantity" to jsonNum(1)) }
        reject(base.updateCombo(1, 0) { it.with("items", JsonArray(repeated)) }, "items 数量必须为 1–30", "31")
        reject(base.updateCombo(1, 0) { it.without("items") }, "items")
        reject(base.updateCombo(1, 0) { it.with("items", jsonStr("x")) }, "items", "数组")
        // 药品引用：必须属于本表单药品字典
        reject(base.updateComboItem(1, 0, 0) { it.with("drugId", jsonStr("d-nope")) }, "快捷组合", "第 1 项", "不存在的药品", "d-nope")
        reject(base.updateComboItem(1, 0, 0) { it.with("drugId", jsonStr("")) }, "drugId", "不能为空")
        reject(base.updateComboItem(1, 0, 0) { it.without("drugId") }, "drugId")
        reject(base.updateComboItem(1, 0, 0) { it.with("drugId", jsonNum(1)) }, "drugId", "字符串")
        // 同一组合内同一药品只能出现一次
        reject(base.updateComboItem(1, 0, 1) { it.with("drugId", jsonStr(Fixtures.D_AML)) }, "第 2 项", "重复", "同一组合内同一药品只能出现一次")
        // 数量 0.01–9999、≤2 位小数
        for (bad in listOf<JsonElement>(jsonNum(0), jsonNum(-1), jsonNum(10000), jsonNum(1.234), jsonNum(0.001), jsonStr("1"), jsonBool(true))) {
            reject(base.updateComboItem(1, 0, 0) { it.with("quantity", bad) }, "quantity")
        }
        reject(base.updateComboItem(1, 0, 0) { it.without("quantity") }, "缺少 quantity 字段")
        reject(base.updateComboItem(1, 0, 0) { it.with("quantity", jsonNull()) }, "quantity", "不能为空")
        // 边界接受
        val ok = accept(
            base.updateComboItem(1, 0, 0) { it.with("quantity", jsonNum(0.01)) }
                .updateComboItem(1, 0, 1) { it.with("quantity", jsonNum(9999)) },
        )
        assertEquals(0.01, ok.forms[1].combos[0].items[0].quantity, 0.0)
        assertEquals(9999.0, ok.forms[1].combos[0].items[1].quantity, 0.0)
        // 不适用字段 / 未知字段
        reject(base.updateComboItem(1, 0, 0) { it.with("unit", jsonStr("片")) }, "第 1 项", "字段 unit 不适用于当前对象")
        reject(base.updateComboItem(1, 0, 0) { it.with("name", jsonStr("x")) }, "字段 name 不适用于当前对象")
        reject(base.updateCombo(1, 0) { it.with("label", jsonStr("x")) }, "快捷组合", "字段 label 不适用于当前对象")
        accept(base.updateComboItem(1, 0, 0) { it.with("futureField", jsonStr("x")).with("position", jsonNum(0)) })
        // 最多 20 个组合
        val extra = (0 until 19).map { i ->
            obj(
                "id" to jsonStr("c-extra-$i"),
                "name" to jsonStr("加组合$i"),
                "items" to JsonArray(listOf(obj("drugId" to jsonStr(Fixtures.D_AML), "quantity" to jsonNum(1)))),
            )
        }
        val tooMany = base.updateForm(1) { f -> f.with("combos", JsonArray(f.arr("combos") + extra)) }
        reject(tooMany, "快捷组合数量超过上限", "20")
        // 恰好 20 个接受
        val exactly20 = base.updateForm(1) { f -> f.with("combos", JsonArray(f.arr("combos") + extra.dropLast(1))) }
        assertEquals(20, accept(exactly20).forms[1].combos.size)
    }

    // ---- IDs / names ------------------------------------------------------

    @Test
    fun idsMustBeGloballyUniqueAndNonEmpty() {
        // 重复 ID：跨实体（键 ID 与其他表单的选项 ID 相同）
        reject(base.updateKey(0, 1) { it.with("id", jsonStr(Fixtures.O_BEFORE)) }, "ID 重复", Fixtures.O_BEFORE)
        // 表单 ID 与提醒 ID 相同
        reject(base.updateForm(0) { it.with("id", jsonStr(Fixtures.REM_1)) }, "ID 重复", Fixtures.REM_1)
        // 记录 ID 与表单 ID 相同
        reject(base.updateRecord(0) { it.with("id", jsonStr(Fixtures.FORM_MED)) }, "ID 重复", Fixtures.FORM_MED)
        // 同一实体类型内重复：两个键同 ID、两个选项同 ID、两条记录同 ID、两个提醒同 ID、两个药品同 ID、两个组合同 ID
        reject(base.updateKey(0, 1) { it.with("id", jsonStr(Fixtures.K_BP_TIME)) }, "ID 重复", Fixtures.K_BP_TIME)
        reject(base.updateKey(2, 2) { it.with("options", JsonArray(tagOptions().mapIndexed { i, e -> if (i == 1) e.asObject().with("id", jsonStr(Fixtures.O_FASTING)) else e })) }, "选项 ID", "重复", Fixtures.O_FASTING)
        reject(base.updateRecord(1) { it.with("id", jsonStr(Fixtures.R_MED_4)) }, "ID 重复", Fixtures.R_MED_4)
        reject(base.updateReminder(1) { it.with("id", jsonStr(Fixtures.REM_1)) }, "ID 重复", Fixtures.REM_1)
        reject(base.updateDrug(1, 1) { it.with("id", jsonStr(Fixtures.D_AML)) }, "ID 重复", Fixtures.D_AML)
        reject(base.updateCombo(1, 1) { it.with("id", jsonStr("c-morning")) }, "ID 重复", "c-morning")
        // 空/非法 ID
        reject(base.updateForm(0) { it.with("id", jsonStr("")) }, "id", "不能为空")
        reject(base.updateForm(0) { it.with("id", jsonNum(1)) }, "id", "非空字符串")
        reject(base.updateForm(0) { it.without("id") }, "缺少 id")
        reject(base.updateKey(0, 1) { it.with("id", jsonStr("")) }, "id", "不能为空")
        reject(base.updateDrug(1, 0) { it.with("id", jsonStr("")) }, "id", "不能为空")
        reject(base.updateOptionIdForTest(), "id", "不能为空")
        // 非空任意字符串 ID 可接受（含空格/斜杠/井号等不透明字符）；新增一个未被记录引用的键
        val customKey = obj(
            "id" to jsonStr("custom key / #1"),
            "name" to jsonStr("自定义键"),
            "type" to jsonStr(KeyTypes.TEXT),
            "required" to jsonBool(false),
        )
        val custom = accept(base.updateForm(2) { it.with("projects", JsonArray(it.arr("projects") + customKey)) })
        assertTrue(custom.forms[2].keys.any { it.id == "custom key / #1" })
    }

    /** 把 BG 单选的第一个选项 id 改成空串。 */
    private fun JsonObject.updateOptionIdForTest(): JsonObject =
        updateKey(2, 1) { key ->
            key.with("options", JsonArray(mealOptions().mapIndexed { i, e -> if (i == 0) e.asObject().with("id", jsonStr("")) else e }))
        }

    @Test
    fun namesAreTrimmedAndUniqueCaseInsensitively() {
        // 键名大小写不敏感
        reject(
            base.updateKey(0, 1) { it.with("name", jsonStr("ABC")) }
                .updateKey(0, 2) { it.with("name", jsonStr("abc")) },
            "项目名称", "重复",
        )
        // 选项标签大小写不敏感（含已停用选项：第 4 项 disabled=true 的「旧标签」改为 bed）
        val relabeled = tagOptions().mapIndexed { i, e ->
            when (i) {
                2 -> e.asObject().with("label", jsonStr("Bed"))
                3 -> e.asObject().with("label", jsonStr("bed"))
                else -> e
            }
        }
        reject(base.updateKey(2, 2) { it.with("options", JsonArray(relabeled)) }, "选项名称", "重复")
        // 药品名大小写不敏感
        reject(
            base.updateDrug(1, 0) { it.with("name", jsonStr("Aspirin")) }
                .updateDrug(1, 1) { it.with("name", jsonStr("aspirin")) },
            "药品名称", "重复",
        )
        // 组合名大小写不敏感
        reject(
            base.updateCombo(1, 0) { it.with("name", jsonStr("Morning")) }
                .updateCombo(1, 1) { it.with("name", jsonStr("morning")) },
            "快捷组合名称", "重复",
        )
        // 提醒名大小写不敏感 + 去空格
        reject(
            base.updateReminder(0) { it.with("name", jsonStr("Reminder A")) }
                .updateReminder(1) { it.with("name", jsonStr(" reminder a ")) },
            "提醒名称", "重复",
        )
        // 表单名大小写不敏感
        reject(base.updateForm(0) { it.with("name", jsonStr("ABC")) }.updateForm(2) { it.with("name", jsonStr("abc")) }, "表单名称", "重复")
        // 跨表单同名键合法：基础数据中「血压记录」与「血糖记录」都有「备注」键
        val cross = accept(base)
        assertTrue(cross.forms[0].keys.any { it.name == "备注" })
        assertTrue(cross.forms[2].keys.any { it.name == "备注" })
        // 不同键可以使用相同选项标签（只在同一键内唯一）
        accept(base)
    }

    // ---- record static format ---------------------------------------------

    @Test
    fun recordNumbersAreStaticallyValidated() {
        // rec-bp-1（index 8）字段：高压值
        reject(base.updateRecordValue(8, Fixtures.K_BP_SYS, jsonStr("128")), "高压值", "必须为数字")
        reject(base.updateRecordValue(8, Fixtures.K_BP_SYS, jsonBool(true)), "高压值", "必须为数字")
        reject(base.updateRecordValue(8, Fixtures.K_BP_SYS, jsonNum(1.234)), "高压值", "最多 2 位", "-999999–999999")
        reject(base.updateRecordValue(8, Fixtures.K_BP_SYS, jsonNum(1000000)), "高压值", "-999999–999999")
        reject(base.updateRecordValue(8, Fixtures.K_BP_SYS, jsonNum(-1000000)), "高压值", "-999999–999999")
        reject(base.updateRecordValue(8, Fixtures.K_BP_SYS, jsonNull()), "高压值", "不能为 null")
        // 全局边界接受（即使超出当前键 min/max 也不做动态校验）
        val low = accept(base.updateRecordValue(8, Fixtures.K_BP_SYS, jsonNum(-999999)).updateRecordValue(8, Fixtures.K_BP_DIA, jsonNum(999999)))
        val r = low.records.first { it.id == Fixtures.R_BP_1 }
        assertEquals(-999999.0, (r.values[Fixtures.K_BP_SYS] as FieldValue.Num).value, 0.0)
        assertEquals(999999.0, (r.values[Fixtures.K_BP_DIA] as FieldValue.Num).value, 0.0)
        // 历史值低于当前 min=30 接受（不追溯当前配置范围）
        val historic = accept(base.updateRecordValue(8, Fixtures.K_BP_SYS, jsonNum(10.5)))
        assertEquals(10.5, (historic.records.first { it.id == Fixtures.R_BP_1 }.values[Fixtures.K_BP_SYS] as FieldValue.Num).value, 0.0)
        // 2 位小数/整数边界接受，数值保留（1.50 -> 1.5）
        val dec = accept(base.updateRecordValue(8, Fixtures.K_BP_SYS, jsonNum(1.50)))
        assertEquals(1.5, (dec.records.first { it.id == Fixtures.R_BP_1 }.values[Fixtures.K_BP_SYS] as FieldValue.Num).value, 0.0)
    }

    @Test
    fun recordTextAndDateTimeValuesAreStaticallyValidated() {
        // 文本（rec-bp-1 备注）
        reject(base.updateRecordValue(8, Fixtures.K_BP_NOTE, jsonNum(1)), "备注", "文本字符串")
        reject(base.updateRecordValue(8, Fixtures.K_BP_NOTE, jsonArr(jsonStr("a"))), "备注", "文本字符串")
        // 空字符串视为未填写并省略；非空文本原样保留（不校验当前长度上限）
        val empty = accept(base.updateRecordValue(8, Fixtures.K_BP_NOTE, jsonStr("")))
        assertFalse(empty.records.first { it.id == Fixtures.R_BP_1 }.values.containsKey(Fixtures.K_BP_NOTE))
        val long = "长".repeat(800)
        val kept = accept(base.updateRecordValue(8, Fixtures.K_BP_NOTE, jsonStr(long)))
        assertEquals(long, (kept.records.first { it.id == Fixtures.R_BP_1 }.values[Fixtures.K_BP_NOTE] as FieldValue.Text).value)
        // 纯空白文本不是空字符串：原样保留
        val spaces = accept(base.updateRecordValue(8, Fixtures.K_BP_NOTE, jsonStr("   ")))
        assertEquals("   ", (spaces.records.first { it.id == Fixtures.R_BP_1 }.values[Fixtures.K_BP_NOTE] as FieldValue.Text).value)
        // 多行/控制字符文本原样保留（导入不限制换行；仅静态度量）
        val multi = accept(base.updateRecordValue(8, Fixtures.K_BP_NOTE, jsonStr("第一行\n第二行\t制表")))
        assertEquals("第一行\n第二行\t制表", (multi.records.first { it.id == Fixtures.R_BP_1 }.values[Fixtures.K_BP_NOTE] as FieldValue.Text).value)

        // 日期时间（rec-bp-1 测量时间）
        reject(base.updateRecordValue(8, Fixtures.K_BP_TIME, jsonNum(1)), "测量时间", "ISO 8601")
        reject(base.updateRecordValue(8, Fixtures.K_BP_TIME, jsonStr("2026-12-26 08:30")), "测量时间", "ISO 8601")
        reject(base.updateRecordValue(8, Fixtures.K_BP_TIME, jsonStr("2026-12-26T08:30:00")), "测量时间", "ISO 8601")
        reject(base.updateRecordValue(8, Fixtures.K_BP_TIME, jsonStr("2026-12-26T08:30:00+08:00 ")), "测量时间", "ISO 8601")
        reject(base.updateRecordValue(8, Fixtures.K_BP_TIME, jsonStr("2026-13-01T00:00:00+08:00")), "测量时间", "ISO 8601")
        reject(base.updateRecordValue(8, Fixtures.K_BP_TIME, jsonStr("2026-12-26")), "测量时间", "ISO 8601")
        // 空字符串视为未填写并省略；时间键值缺失仍合法（表单有非时间键）
        val noTime = accept(base.updateRecordValue(8, Fixtures.K_BP_TIME, jsonStr("")))
        assertFalse(noTime.records.first { it.id == Fixtures.R_BP_1 }.values.containsKey(Fixtures.K_BP_TIME))
        // 未来时间不追溯（动态规则）
        val future = accept(base.updateRecordValue(8, Fixtures.K_BP_TIME, jsonStr("2030-01-01T08:00:00+08:00")))
        assertEquals("2030-01-01T08:00:00+08:00", (future.records.first { it.id == Fixtures.R_BP_1 }.values[Fixtures.K_BP_TIME] as FieldValue.DateTime).value)
        // 秒/毫秒精度与 Z 偏移均接受，原值保留；其他偏移接受
        val precise = accept(base.updateRecordValue(8, Fixtures.K_BP_TIME, jsonStr("2026-12-26T00:30:00.500Z")))
        assertEquals("2026-12-26T00:30:00.500Z", (precise.records.first { it.id == Fixtures.R_BP_1 }.values[Fixtures.K_BP_TIME] as FieldValue.DateTime).value)
    }

    @Test
    fun recordSelectionValuesAreStaticallyValidatedAndNormalized() {
        // 单选（rec-bg-1，index 5；键 = 餐前/餐后）
        reject(base.updateRecordValue(5, Fixtures.K_BG_MEAL, jsonNum(1)), "餐前/餐后", "选项 ID 字符串")
        reject(base.updateRecordValue(5, Fixtures.K_BG_MEAL, jsonStr("o-nope")), "餐前/餐后", "不属于该项目", "o-nope")
        // 空字符串视为未填写
        val emptySingle = accept(base.updateRecordValue(5, Fixtures.K_BG_MEAL, jsonStr("")))
        assertFalse(emptySingle.records.first { it.id == Fixtures.R_BG_1 }.values.containsKey(Fixtures.K_BG_MEAL))
        // 已停用选项可被历史记录引用
        val withDisabledOption = base.updateKey(2, 1) {
            it.with("options", JsonArray(mealOptions().toList() + obj("id" to jsonStr("o-meal-old"), "label" to jsonStr("旧餐别"), "disabled" to jsonBool(true))))
        }
        val disabledRef = accept(withDisabledOption.updateRecordValue(5, Fixtures.K_BG_MEAL, jsonStr("o-meal-old")))
        assertEquals("o-meal-old", (disabledRef.records.first { it.id == Fixtures.R_BG_1 }.values[Fixtures.K_BG_MEAL] as FieldValue.Single).optionId)
        // 键的 options 为空数组时任何单选引用都非法
        reject(
            base.updateKey(2, 1) { it.with("options", JsonArray(emptyList())) }.updateRecordValue(5, Fixtures.K_BG_MEAL, jsonStr(Fixtures.O_BEFORE)),
            "餐前/餐后", "不属于该项目",
        )

        // 多选（标签）
        reject(base.updateRecordValue(5, Fixtures.K_BG_TAGS, jsonStr("o-fasting")), "标签", "选项 ID 字符串", "数组")
        reject(base.updateRecordValue(5, Fixtures.K_BG_TAGS, jsonArr(jsonNum(1))), "标签", "第 1 项", "选项 ID 字符串")
        reject(base.updateRecordValue(5, Fixtures.K_BG_TAGS, jsonArr(jsonStr("o-fasting"), jsonStr("o-nope"))), "标签", "不属于该项目", "o-nope")
        reject(base.updateRecordValue(5, Fixtures.K_BG_TAGS, jsonArr(jsonStr("o-fasting"), jsonStr("o-fasting"))), "标签", "重复", "o-fasting")
        reject(base.updateRecordValue(5, Fixtures.K_BG_TAGS, jsonArr(jsonStr(""))), "标签", "不属于该项目")
        // 空数组视为未填写并省略
        val emptyMulti = accept(base.updateRecordValue(5, Fixtures.K_BG_TAGS, JsonArray(emptyList())))
        assertFalse(emptyMulti.records.first { it.id == Fixtures.R_BG_1 }.values.containsKey(Fixtures.K_BG_TAGS))
        // 乱序输入按选项原顺序规整；重复检测基于输入
        val reordered = accept(base.updateRecordValue(5, Fixtures.K_BG_TAGS, jsonArr(jsonStr("o-old"), jsonStr("o-exercise"), jsonStr("o-fasting"))).let { it })
        // o-old 不在 meal 键，属于 tags 键（旧标签，已停用）→ 合法
        assertEquals(
            listOf(Fixtures.O_FASTING, Fixtures.O_EXERCISE, Fixtures.O_OLD),
            (reordered.records.first { it.id == Fixtures.R_BG_1 }.values[Fixtures.K_BG_TAGS] as FieldValue.Multi).optionIds,
        )
        // 停用选项被多选引用合法
        val multiDisabled = accept(base.updateRecordValue(6, Fixtures.K_BG_TAGS, jsonArr(jsonStr("o-old"), jsonStr("o-bed"))))
        assertEquals(
            listOf(Fixtures.O_BED, Fixtures.O_OLD),
            (multiDisabled.records.first { it.id == Fixtures.R_BG_2 }.values[Fixtures.K_BG_TAGS] as FieldValue.Multi).optionIds,
        )
    }

    @Test
    fun drugItemsAreStaticallyValidated() {
        // 类型
        reject(base.updateRecordValue(1, Fixtures.K_MED_DRUGS, jsonStr("d-aml")), "药品明细", "药品行数组")
        reject(base.updateRecordValue(1, Fixtures.K_MED_DRUGS, jsonArr(jsonStr("x"))), "药品明细", "第 1 行", "药品行对象")
        // 空数组视为未填写并省略（记录仍有其他非时间键）
        val emptyDrugs = accept(base.updateRecordValue(1, Fixtures.K_MED_DRUGS, JsonArray(emptyList())))
        assertFalse(emptyDrugs.records.first { it.id == Fixtures.R_MED_1 }.values.containsKey(Fixtures.K_MED_DRUGS))
        // 缺字段 / 类型
        reject(base.updateRecordValue(1, Fixtures.K_MED_DRUGS, jsonArr(obj("quantity" to jsonNum(1)))), "第 1 行", "缺少 drugId")
        reject(base.updateRecordValue(1, Fixtures.K_MED_DRUGS, jsonArr(obj("drugId" to jsonStr(""), "quantity" to jsonNum(1)))), "drugId", "不能为空")
        reject(base.updateRecordValue(1, Fixtures.K_MED_DRUGS, jsonArr(obj("drugId" to jsonNum(1), "quantity" to jsonNum(1)))), "drugId", "必须为字符串")
        reject(base.updateRecordValue(1, Fixtures.K_MED_DRUGS, jsonArr(obj("drugId" to jsonStr("d-aml")))), "第 1 行", "缺少 quantity")
        reject(base.updateRecordValue(1, Fixtures.K_MED_DRUGS, jsonArr(obj("drugId" to jsonStr("d-aml"), "quantity" to jsonNull()))), "quantity", "不能为空")
        // 药品引用必须属于本表单药品字典
        reject(base.updateRecordValue(1, Fixtures.K_MED_DRUGS, jsonArr(obj("drugId" to jsonStr("d-nope"), "quantity" to jsonNum(1)))), "第 1 行", "不存在的药品", "d-nope")
        // 数量 0.01–9999、≤2 位小数
        for (bad in listOf<JsonElement>(jsonNum(0), jsonNum(-1), jsonNum(10000), jsonNum(1.234), jsonNum(0.001), jsonStr("1"), jsonBool(true))) {
            reject(base.updateRecordValue(1, Fixtures.K_MED_DRUGS, jsonArr(obj("drugId" to jsonStr("d-aml"), "quantity" to bad))), "quantity")
        }
        // 同一记录内同一药品只能出现一行
        reject(
            base.updateRecordValue(1, Fixtures.K_MED_DRUGS, jsonArr(obj("drugId" to jsonStr("d-aml"), "quantity" to jsonNum(1)), obj("drugId" to jsonStr("d-aml"), "quantity" to jsonNum(2)))),
            "第 2 行", "重复", "同一记录内同一药品只能出现一行",
        )
        // drugName/unit 可缺省/忽略/类型须为字符串；与字典不一致不失败
        val ignored = accept(
            base.updateRecordValue(
                1, Fixtures.K_MED_DRUGS,
                jsonArr(
                    obj("drugId" to jsonStr("d-aml"), "quantity" to jsonNum(1), "drugName" to jsonStr("随便写的名字"), "unit" to jsonStr("盒")),
                    obj("drugId" to jsonStr("d-asp"), "quantity" to jsonNum(2), "drugName" to jsonNull(), "unit" to jsonNull()),
                ),
            ),
        )
        val items = (ignored.records.first { it.id == Fixtures.R_MED_1 }.values[Fixtures.K_MED_DRUGS] as FieldValue.Drugs).items
        assertEquals(listOf(Fixtures.D_AML, Fixtures.D_ASP), items.map { it.drugId })
        assertEquals(listOf(1.0, 2.0), items.map { it.quantity })
        assertNull("导入忽略 drugName 快照", items[0].drugName)
        reject(base.updateRecordValue(1, Fixtures.K_MED_DRUGS, jsonArr(obj("drugId" to jsonStr("d-aml"), "quantity" to jsonNum(1), "drugName" to jsonNum(1)))), "drugName", "必须为字符串")
        reject(base.updateRecordValue(1, Fixtures.K_MED_DRUGS, jsonArr(obj("drugId" to jsonStr("d-aml"), "quantity" to jsonNum(1), "unit" to jsonNum(1)))), "unit", "必须为字符串")
        // 药品行上不适用已知字段（id / comboId）非空拒绝；未知字段 position 忽略
        reject(base.updateRecordValue(1, Fixtures.K_MED_DRUGS, jsonArr(obj("drugId" to jsonStr("d-aml"), "quantity" to jsonNum(1), "id" to jsonStr("x")))), "第 1 行", "字段 id 不适用于当前对象")
        reject(base.updateRecordValue(1, Fixtures.K_MED_DRUGS, jsonArr(obj("drugId" to jsonStr("d-aml"), "quantity" to jsonNum(1), "comboId" to jsonStr("c-morning")))), "第 1 行", "字段 comboId 不适用于当前对象")
        accept(base.updateRecordValue(1, Fixtures.K_MED_DRUGS, jsonArr(obj("drugId" to jsonStr("d-aml"), "quantity" to jsonNum(1), "position" to jsonNum(1)))))
        // 数量边界接受：0.01、9999、1.5、0.25
        val bounds = accept(
            base.updateRecordValue(
                1, Fixtures.K_MED_DRUGS,
                jsonArr(
                    obj("drugId" to jsonStr("d-aml"), "quantity" to jsonNum(0.01)),
                    obj("drugId" to jsonStr("d-asp"), "quantity" to jsonNum(9999)),
                ),
            ),
        )
        assertEquals(listOf(0.01, 9999.0), (bounds.records.first { it.id == Fixtures.R_MED_1 }.values[Fixtures.K_MED_DRUGS] as FieldValue.Drugs).items.map { it.quantity })
        // 30 行边界接受；31 行拒绝
        val extraDrugs = (0 until 28).map { i -> obj("id" to jsonStr("d-x-$i"), "name" to jsonStr("加药$i"), "unit" to jsonStr("片")) }
        val withMoreDrugs = base.updateForm(1) { f -> f.with("drugs", JsonArray(f.arr("drugs") + extraDrugs)) }
        val drugs30 = withMoreDrugs.updateRecordValue(1, Fixtures.K_MED_DRUGS, JsonArray(listOf(
            obj("drugId" to jsonStr(Fixtures.D_AML), "quantity" to jsonNum(1)),
            obj("drugId" to jsonStr(Fixtures.D_ASP), "quantity" to jsonNum(1)),
            obj("drugId" to jsonStr(Fixtures.D_MET), "quantity" to jsonNum(1)),
        ) + (0 until 27).map { i -> obj("drugId" to jsonStr("d-x-$i"), "quantity" to jsonNum(1)) }))
        assertEquals(30, (accept(drugs30).records.first { it.id == Fixtures.R_MED_1 }.values[Fixtures.K_MED_DRUGS] as FieldValue.Drugs).items.size)
        val drugs31 = withMoreDrugs.updateRecordValue(1, Fixtures.K_MED_DRUGS, JsonArray(listOf(
            obj("drugId" to jsonStr(Fixtures.D_AML), "quantity" to jsonNum(1)),
            obj("drugId" to jsonStr(Fixtures.D_ASP), "quantity" to jsonNum(1)),
            obj("drugId" to jsonStr(Fixtures.D_MET), "quantity" to jsonNum(1)),
        ) + (0 until 28).map { i -> obj("drugId" to jsonStr("d-x-$i"), "quantity" to jsonNum(1)) }))
        reject(drugs31, "药品明细", "超过上限", "30")
    }

    @Test
    fun recordStructureAndReferencesAreValidated() {
        // values 结构
        reject(base.updateRecord(0) { it.without("values") }, "values")
        reject(base.updateRecord(0) { it.with("values", jsonArr(jsonNum(1))) }, "values", "对象")
        reject(base.updateRecordValue(1, "k-unknown", jsonNum(1)), "values", "不属于表单", "k-unknown")
        // 记录不得含组合引用：values 键不能是组合 ID
        reject(base.updateRecordValue(1, "c-morning", jsonNum(1)), "不属于表单", "c-morning")
        reject(base.updateRecordValue(1, Fixtures.K_MED_NOTE, jsonNull()), "备注", "不能为 null")
        // 记录 formId 引用
        reject(base.updateRecord(0) { it.with("formId", jsonStr("form-nope")) }, "不存在的表单", "form-nope")
        reject(base.updateRecord(0) { it.with("formId", jsonStr("")) }, "formId", "不能为空")
        reject(base.updateRecord(0) { it.without("formId") }, "formId")
        reject(base.updateRecord(0) { it.with("formId", jsonNum(1)) }, "formId", "字符串")
        // 记录 ID / 时间戳
        reject(base.updateRecord(0) { it.with("id", jsonStr("")) }, "id", "不能为空")
        reject(base.updateRecord(0) { it.without("id") }, "缺少 id")
        reject(base.updateRecord(0) { it.with("updatedAt", jsonStr("2026-12-23T09:00:00+08:00")) }, "updatedAt", "不得早于 createdAt")
        reject(base.updateRecord(0) { it.with("createdAt", jsonStr("2026-12-24 09:00")) }, "createdAt", "ISO 8601")
        reject(base.updateRecord(0) { it.without("createdAt") }, "createdAt")
        // 未知/不适用字段
        reject(base.updateRecord(0) { it.with("name", jsonStr("x")) }, "字段 name 不适用于当前对象")
        reject(base.updateRecord(0) { it.with("comboId", jsonStr("c-morning")) }, "字段 comboId 不适用于当前对象")
        accept(base.updateRecord(0) { it.with("futureField", jsonStr("x")).with("position", jsonNum(0)) })
        // 记录数组元素必须为对象
        reject(base.with("records", JsonArray(listOf(jsonStr("x")))), "记录", "必须为对象")
        // 空 values / 仅时间键值 / 缺必填均不追溯（表单至少有一个非时间键即可）
        accept(base.updateRecord(8) { it.with("values", obj()) }) // rec-bp-1：values={}
        accept(base.updateRecord(1) { it.with("values", obj()) }) // rec-med-1：values={}
        val onlyTime = obj(Fixtures.K_MED_TIME to jsonStr("2026-12-25T08:00:00+08:00"))
        accept(base.updateRecord(1) { it.with("values", onlyTime) })
        // 缺必填键值（高压值 required、药品明细 required）也接受：历史记录不追溯
        val partial = obj(
            Fixtures.K_BP_TIME to jsonStr("2026-12-26T08:30:00+08:00"),
            Fixtures.K_BP_NOTE to jsonStr("只填了备注"),
        )
        accept(base.updateRecord(8) { it.with("values", partial) })
    }

    @Test
    fun formsWithRecordsMustHaveAtLeastOneNonTimeKey() {
        // 仅含记录时间键的表单携带记录 → 拒绝
        val onlyTime = onlyTimeKeyForm()
        reject(onlyTime, "不得携带记录", "没有", "非记录时间项目")
        // 同一表单不携带记录（仅结构/空表单）→ 合法
        accept(onlyTime.with("includesData", jsonBool(false)).with("records", JsonArray(emptyList())))
        // 无键表单携带记录 → 拒绝
        val noKeys = onlyTime
            .updateForm(0) { it.with("projects", JsonArray(emptyList())).with("timeProjectId", jsonNull()) }
        reject(noKeys, "不得携带记录")
        // 仅含非记录时间键（timeKeyId=null 的日期时间键）的表单携带记录 → 合法
        val datetimeOnly = onlyTime.updateForm(0) { it.with("timeProjectId", jsonNull()) }
        val accepted = accept(datetimeOnly)
        assertEquals(3, accepted.records.size)
        // 含记录时间键 + 其他键 → 合法（原 sample 表单）
        accept(base)
        // 表单设了时间键但记录时间键值缺失、只有其他键值 → 合法（动态回退）
        val noTimeValue = obj(Fixtures.K_BP_NOTE to jsonStr("仅备注"))
        accept(base.updateRecord(8) { it.with("values", noTimeValue) })
    }

    // ---- reminders --------------------------------------------------------

    @Test
    fun remindersAreValidated() {
        reject(base.updateReminder(0) { it.with("name", jsonStr("周末提醒")) }, "提醒名称", "重复")
        reject(base.updateReminder(0) { it.with("name", jsonStr("a".repeat(21))) }, "提醒名称", "20")
        reject(base.updateReminder(0) { it.with("name", jsonStr("  ")) }, "提醒名称", "不能为空")
        reject(base.updateReminder(0) { it.with("name", jsonStr("提\n醒")) }, "提醒名称", "控制字符")
        reject(base.updateReminder(0) { it.without("name") }, "name")
        // formId
        reject(base.updateReminder(0) { it.with("formId", jsonStr("form-nope")) }, "关联了不存在的表单", "form-nope")
        reject(base.updateReminder(0) { it.with("formId", jsonStr("")) }, "formId", "不能为空")
        reject(base.updateReminder(0) { it.without("formId") }, "缺少 formId")
        reject(base.updateReminder(0) { it.with("formId", jsonNum(1)) }, "formId", "字符串或 null")
        accept(base.updateReminder(0) { it.with("formId", jsonNull()) })
        // times
        reject(base.updateReminder(0) { it.with("times", JsonArray(emptyList())) }, "times", "1–6")
        reject(base.updateReminder(0) { it.with("times", jsonArr(jsonStr("08:00"), jsonStr("09:00"), jsonStr("10:00"), jsonStr("11:00"), jsonStr("12:00"), jsonStr("13:00"), jsonStr("14:00"))) }, "times", "1–6", "7")
        for (bad in listOf("8:00", "24:00", "08:60", "08:00:00", "0800", "08:0", "ab:cd", " 08:00")) {
            reject(base.updateReminder(0) { it.with("times", jsonArr(jsonStr(bad))) }, "times", "HH:mm", bad)
        }
        reject(base.updateReminder(0) { it.with("times", jsonArr(jsonStr("08:00"), jsonStr("08:00"))) }, "times", "重复", "08:00")
        reject(base.updateReminder(0) { it.with("times", jsonArr(jsonNum(800))) }, "times", "HH:mm")
        reject(base.updateReminder(0) { it.with("times", jsonStr("08:00")) }, "times", "数组")
        reject(base.updateReminder(0) { it.without("times") }, "times")
        // weekdays
        reject(base.updateReminder(0) { it.with("weekdays", JsonArray(emptyList())) }, "weekdays", "不能为空")
        reject(base.updateReminder(0) { it.with("weekdays", jsonArr(jsonNum(0))) }, "weekdays", "1–7", "整数")
        reject(base.updateReminder(0) { it.with("weekdays", jsonArr(jsonNum(8))) }, "weekdays", "1–7")
        reject(base.updateReminder(0) { it.with("weekdays", jsonArr(jsonNum(1.5))) }, "weekdays", "1–7")
        // 整数字段仅接受整数字面量：1.0 按非整数拒绝
        reject(base.updateReminder(0) { it.with("weekdays", jsonArr(jsonNum(1.0))) }, "weekdays", "1–7", "整数")
        reject(base.updateReminder(0) { it.with("weekdays", jsonArr(jsonStr("1"))) }, "weekdays", "1–7")
        reject(base.updateReminder(0) { it.with("weekdays", jsonArr(jsonNum(1), jsonNum(1))) }, "weekdays", "重复", "1")
        reject(base.updateReminder(0) { it.with("weekdays", jsonArr(jsonNum(1), jsonNum(9))) }, "weekdays")
        reject(base.updateReminder(0) { it.with("weekdays", jsonStr("1,2")) }, "weekdays", "数组")
        reject(base.updateReminder(0) { it.without("weekdays") }, "weekdays")
        // enabled
        reject(base.updateReminder(0) { it.without("enabled") }, "enabled")
        reject(base.updateReminder(0) { it.with("enabled", jsonStr("true")) }, "enabled", "布尔")
        // 时间戳
        reject(base.updateReminder(0) { it.with("updatedAt", jsonStr("2026-12-19T09:10:00+08:00")) }, "updatedAt", "不得早于 createdAt")
        reject(base.updateReminder(0) { it.with("createdAt", jsonStr("2026-12-20 09:10")) }, "createdAt", "ISO 8601")
        // 不适用 / 未知字段
        reject(base.updateReminder(0) { it.with("icon", jsonStr("pill")) }, "提醒", "字段 icon 不适用于当前对象")
        accept(base.updateReminder(0) { it.with("futureField", jsonStr("x")) })
        // 边界接受：6 个时间、weekdays 7 项、原顺序保留
        val six = accept(
            base.updateReminder(0) {
                it.with("times", jsonArr(jsonStr("06:00"), jsonStr("08:00"), jsonStr("12:00"), jsonStr("14:00"), jsonStr("18:00"), jsonStr("22:00")))
                    .with("weekdays", jsonArr(jsonNum(7), jsonNum(1), jsonNum(3)))
            },
        )
        assertEquals(listOf("06:00", "08:00", "12:00", "14:00", "18:00", "22:00"), six.reminders[0].times)
        assertEquals(listOf(7, 1, 3), six.reminders[0].weekdays)
        // 提醒数组元素必须为对象
        reject(base.with("reminders", JsonArray(listOf(jsonStr("x")))), "提醒", "必须为对象")
    }

    // ---- unknown / inapplicable fields -----------------------------------

    @Test
    fun unknownFieldsAreIgnoredAndInapplicableKnownFieldsRejected() {
        // 各层级的未知字段应被忽略（不影响解析结果）
        val unknownEverywhere = base
            .with("futureRoot", obj("a" to jsonNum(1)))
            .updateForm(0) { it.with("futureForm", jsonStr("x")).with("position", jsonNum(0)) }
            .updateKey(0, 1) { it.with("futureKey", jsonStr("x")).with("position", jsonNum(1)) }
            .updateKey(2, 2) { it.with("options", JsonArray(tagOptions().mapIndexed { i, e -> if (i == 0) e.asObject().with("futureOption", jsonNum(1)) else e })) }
            .updateDrug(1, 0) { it.with("futureDrug", jsonNum(1)).with("position", jsonNum(0)) }
            .updateCombo(1, 0) { it.with("futureCombo", jsonNum(1)).with("position", jsonNum(0)) }
            .updateComboItem(1, 0, 0) { it.with("futureItem", jsonNum(1)).with("position", jsonNum(0)) }
            .updateRecord(1) { it.with("futureRecord", jsonNum(1)).with("position", jsonNum(0)) }
            .updateRecordValue(1, Fixtures.K_MED_DRUGS, jsonArr(
                obj("drugId" to jsonStr(Fixtures.D_AML), "quantity" to jsonNum(1), "position" to jsonNum(1), "futureDrugItem" to jsonStr("x")),
                obj("drugId" to jsonStr(Fixtures.D_ASP), "quantity" to jsonNum(1)),
            ))
            .updateReminder(0) { it.with("futureReminder", jsonNum(1)) }
        val parsed = accept(unknownEverywhere)
        assertEquals(base.arr("records").size, parsed.records.size)
        assertEquals(2, (parsed.records.first { it.id == Fixtures.R_MED_1 }.values[Fixtures.K_MED_DRUGS] as FieldValue.Drugs).items.size)

        // 已知但不适用于当前对象的非空值 → 拒绝
        reject(base.updateForm(0) { it.with("label", jsonStr("x")) }, "字段 label 不适用于当前对象")
        reject(base.updateForm(0) { it.with("values", obj("a" to jsonNum(1))) }, "字段 values 不适用于当前对象")
        reject(base.updateKey(0, 1) { it.with("disabled", jsonBool(true)) }, "字段 disabled 不适用于当前对象")
        reject(base.updateKey(0, 1) { it.with("label", jsonStr("x")) }, "字段 label 不适用于当前对象")
        reject(base.updateRecord(0) { it.with("name", jsonStr("x")) }, "字段 name 不适用于当前对象")
        reject(base.updateReminder(0) { it.with("times", jsonArr(jsonStr("08:00"))).with("icon", jsonStr("pill")) }, "字段 icon 不适用于当前对象")
        reject(base.updateRecordValue(1, Fixtures.K_MED_DRUGS, jsonArr(obj("drugId" to jsonStr(Fixtures.D_AML), "quantity" to jsonNum(1), "name" to jsonStr("x")))), "字段 name 不适用于当前对象")
        reject(base.updateComboItem(1, 0, 0) { it.with("unit", jsonStr("片")) }, "字段 unit 不适用于当前对象")
        // 已知但不适用字段的「空值」（null / false / "" / [] / {}）不视为设置 → 接受
        val empties = base
            .updateForm(0) { it.with("label", jsonStr("")).with("values", JsonArray(emptyList())).with("enabled", jsonBool(false)).with("disabled", jsonNull()) }
            .updateKey(0, 1) { it.with("disabled", jsonBool(false)).with("label", jsonNull()).with("icon", jsonStr("")) }
            .updateKey(0, 4) { it.with("unit", jsonStr("")) }
            .updateOptionWithEmptyFields()
            .updateDrug(1, 0) { it.with("type", jsonStr("")).with("required", jsonBool(false)) }
            .updateRecord(0) { it.with("comboId", jsonNull()).with("name", jsonStr("")) }
        accept(empties)
    }

    private fun JsonObject.updateOptionWithEmptyFields(): JsonObject =
        updateKey(2, 2) { key ->
            key.with("options", JsonArray(tagOptions().mapIndexed { i, e ->
                if (i == 0) e.asObject().with("unit", jsonNull()).with("defaultQuantity", jsonNull()).with("name", jsonStr("")) else e
            }))
        }

    // ---- record ordering / dynamic independence ---------------------------

    @Test
    fun recordArrayOrderDoesNotMatterAndImportKeepsValuesAsGiven() {
        // 倒序 records 仍能通过，且解析结果顺序=数组顺序（业务排序在导入后按有效时间重新计算，不依赖数组顺序）
        val reversed = base.arr("records").reversed()
        val parsed = accept(base.with("records", JsonArray(reversed)))
        assertEquals(Fixtures.EXPECTED_RECORD_IDS.reversed(), parsed.records.map { it.id })
        // 时间键值带秒/毫秒；导入保留原字符串（展示层截断至分钟），有效时间排序由调用方按 7.3 计算
        val withMillis = accept(base.updateRecordValue(8, Fixtures.K_BP_TIME, jsonStr("2026-12-26T08:30:45.123+08:00")))
        assertEquals("2026-12-26T08:30:45.123+08:00", (withMillis.records.first { it.id == Fixtures.R_BP_1 }.values[Fixtures.K_BP_TIME] as FieldValue.DateTime).value)
        // 数值历史值超出当前键范围、未来时间、文本超长等均通过（动态规则不追溯）——见其他用例
    }

    // ---- v1 legacy contract (M2) + option limit (M1) ----------------------

    /**
     * 最小合法 v1 备份：1 个表单 + 1 个单选项目（含 [optionCount] 个选项） + 可选额外项目/记录。
     * 用于验证 v1 契约（无类型库/扩展项目）与选项数量上限。
     */
    private fun validV1(
        optionCount: Int = 1,
        extraKeys: List<JsonObject> = emptyList(),
        recordValues: JsonObject? = null,
    ): JsonObject {
        val options = (0 until optionCount).map { i ->
            obj("id" to jsonStr("v1-opt-$i"), "label" to jsonStr("选项$i"))
        }
        val keys = ArrayList<JsonElement>()
        keys.add(
            obj(
                "id" to jsonStr("v1-key"),
                "name" to jsonStr("状态"),
                "type" to jsonStr(KeyTypes.SINGLE_SELECT),
                "required" to jsonBool(false),
                "options" to JsonArray(options),
            )
        )
        keys.addAll(extraKeys)
        val form = obj(
            "id" to jsonStr("v1-form"),
            "name" to jsonStr("旧表单"),
            "icon" to jsonStr("form"),
            "timeKeyId" to jsonNull(),
            "createdAt" to jsonStr("2026-12-20T09:00:00.000+08:00"),
            "updatedAt" to jsonStr("2026-12-20T09:00:00.000+08:00"),
            "keys" to JsonArray(keys),
            "drugs" to JsonArray(emptyList()),
            "combos" to JsonArray(emptyList()),
        )
        val records = if (recordValues == null) {
            JsonArray(emptyList())
        } else {
            JsonArray(
                listOf(
                    obj(
                        "id" to jsonStr("v1-rec"),
                        "formId" to jsonStr("v1-form"),
                        "createdAt" to jsonStr("2026-12-26T10:00:00.000+08:00"),
                        "updatedAt" to jsonStr("2026-12-26T10:00:00.000+08:00"),
                        "values" to recordValues,
                    )
                )
            )
        }
        return obj(
            "format" to jsonStr("health-manager-backup"),
            "formatVersion" to jsonNum(1),
            "scope" to jsonStr("all"),
            "includesData" to jsonBool(true),
            "exportedAt" to jsonStr("2026-12-26T10:30:00.000+08:00"),
            "appVersion" to jsonStr("1.0.1"),
            "forms" to JsonArray(listOf(form)),
            "records" to records,
            "reminders" to JsonArray(emptyList()),
        )
    }

    @Test
    fun v1BackupAcceptsOnlyBaseAndDrugTypesAndRejectsExtension() {
        // 合法 v1 基线仍通过（v1 契约：单选/多选统一 addMode=save，无类型库/扩展/临时值）。
        val baseline = accept(validV1())
        assertEquals(1, baseline.forms.size)
        assertEquals(KeyTypes.SINGLE_SELECT, baseline.forms.single().keys.single().type)
        assertEquals("save", baseline.forms.single().keys.single().addMode)
        assertTrue(baseline.extensionTypes.isEmpty())

        // M2：v1 契约无类型库/扩展项目 → type=extension 必须被拒绝，错误沿用 6 种基础/内置类型文案。
        val extKey = obj(
            "id" to jsonStr("v1-ext"),
            "name" to jsonStr("扩展项目"),
            "type" to jsonStr(KeyTypes.EXTENSION),
            "required" to jsonBool(false),
        )
        reject(
            validV1(extraKeys = listOf(extKey)),
            "type 非法",
            "extension",
            "number/text/datetime/single_select/multi_select/drug_items",
        )

        // 记录 values 引用该扩展项目：同样被拒（类型校验失败后不会进入映射）。
        val extReferenced = validV1(
            extraKeys = listOf(extKey),
            recordValues = obj("v1-ext" to JsonArray(emptyList())),
        )
        reject(extReferenced, "type 非法", "extension")

        // 拒绝时整份导入不写入任何数据（parseImport 抛错，Store 保持为空）。
        val store = FakeBackupStore()
        val manager = BackupManager.forStore(store, appVersion = "1.1.2", clock = { Fixtures.FIXED_NOW })
        expectBackupError { manager.parseImport(extReferenced.toBytes()) }
        assertTrue(store.data.forms.isEmpty())
        assertTrue(store.data.keys.isEmpty())
        assertTrue(store.data.options.isEmpty())
        assertTrue(store.data.records.isEmpty())
        assertEquals(0, store.insertCalls)
    }

    @Test
    fun optionCountLimitIsEnforcedForV1AndV2Backups() {
        // v1：每项目最多 200 个选项（含停用）；201 拒绝、200 通过。
        reject(validV1(optionCount = 201), "选项数量超过上限", "每个项目最多 200 个选项", "201")
        val v1Exactly200 = accept(validV1(optionCount = 200))
        assertEquals(200, v1Exactly200.forms.single().keys.single().options.size)

        // v2：保留原 4 个选项（记录仍有引用），再扩充到 200/201。
        fun tagOptionsWithCount(count: Int): JsonArray {
            val existing = tagOptions().toList()
            val extra = (existing.size until count).map { i ->
                obj("id" to jsonStr("o-extra-$i"), "label" to jsonStr("扩展$i"))
            }
            return JsonArray(existing + extra)
        }
        reject(
            base.updateKey(2, 2) { it.with("options", tagOptionsWithCount(201)) },
            "选项数量超过上限",
            "每个项目最多 200 个选项",
            "201",
        )
        val v2Exactly200 = accept(base.updateKey(2, 2) { it.with("options", tagOptionsWithCount(200)) })
        assertEquals(200, v2Exactly200.forms[2].keys[2].options.size)
    }
}
