package com.healthmanager.app.backup

import com.healthmanager.app.data.db.DrugComboEntity
import com.healthmanager.app.data.db.DrugComboItemEntity
import com.healthmanager.app.data.db.DrugEntity
import com.healthmanager.app.data.db.FormEntity
import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.data.db.OptionEntity
import com.healthmanager.app.data.db.RecordEntity
import com.healthmanager.app.data.db.ReminderEntity
import com.healthmanager.app.domain.DrugItemValue
import com.healthmanager.app.domain.FieldValue
import com.healthmanager.app.domain.KeyTypes
import com.healthmanager.app.domain.RecordValues
import com.healthmanager.app.domain.TimeUtils
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

/** 测试数据与纯内存 Store：覆盖普通表单、单选/多选、无记录时间键、含药品明细（主表+明细表）、停用项、提醒。 */
internal object Fixtures {
    /** 固定“当前时间”：2026-12-26T10:30:00+08:00。 */
    val FIXED_NOW: Long = TimeUtils.parseIsoMillis("2026-12-26T10:30:00+08:00")!!

    const val FORM_BP = "form-bp"
    const val FORM_MED = "form-med"
    const val FORM_BG = "form-bg"

    const val K_BP_TIME = "k-bp-time"
    const val K_BP_SYS = "k-bp-sys"
    const val K_BP_DIA = "k-bp-dia"
    const val K_BP_PULSE = "k-bp-pulse"
    const val K_BP_NOTE = "k-bp-note"

    const val K_MED_TIME = "k-med-time"
    const val K_MED_DRUGS = "k-med-drugs"
    const val K_MED_WATER = "k-med-water"
    const val K_MED_NOTE = "k-med-note"

    const val K_BG_SUGAR = "k-bg-sugar"
    const val K_BG_MEAL = "k-bg-meal"
    const val K_BG_TAGS = "k-bg-tags"
    const val K_BG_NOTE = "k-bg-note"

    const val D_AML = "d-aml"
    const val D_ASP = "d-asp"
    const val D_MET = "d-met"

    const val O_BEFORE = "o-before"
    const val O_AFTER = "o-after"
    const val O_FASTING = "o-fasting"
    const val O_EXERCISE = "o-exercise"
    const val O_BED = "o-bed"
    const val O_OLD = "o-old"

    const val R_BP_1 = "rec-bp-1"
    const val R_BP_2 = "rec-bp-2"
    const val R_BP_0 = "rec-bp-0"
    const val R_MED_1 = "rec-med-1"
    const val R_MED_2 = "rec-med-2"
    const val R_MED_3 = "rec-med-3"
    const val R_MED_4 = "rec-med-4"
    const val R_BG_1 = "rec-bg-1"
    const val R_BG_2 = "rec-bg-2"

    const val REM_1 = "rem-1"
    const val REM_2 = "rem-2"

    /** 有效时间升序 → createdAt 升序 → ID 升序（附录 B.1）。 */
    val EXPECTED_RECORD_IDS = listOf(
        R_MED_4, // 2026-12-24 09:00（时间键缺失，回退 createdAt）
        R_MED_1, // 2026-12-25 08:00
        R_MED_2, // 2026-12-25 20:00
        R_BP_0, // 2026-12-25 20:05（createdAt 20:06，ID 较小）
        R_BP_2, // 2026-12-25 20:05（createdAt 20:06）
        R_BG_1, // 2026-12-26 07:20（无时间键，回退 createdAt）
        R_BG_2, // 2026-12-26 07:40
        R_MED_3, // 2026-12-26 08:00
        R_BP_1, // 2026-12-26 08:30
    )

    fun ms(iso: String): Long = TimeUtils.parseIsoMillis(iso) ?: error("非法测试时间：$iso")

    fun form(
        id: String,
        name: String,
        icon: String = "form",
        presetType: String? = null,
        timeKeyId: String? = null,
        position: Int = 0,
        createdAt: Long = ms("2026-12-20T09:00:00+08:00"),
        updatedAt: Long = createdAt,
    ) = FormEntity(id, name, icon, presetType, timeKeyId, position, createdAt, updatedAt)

    fun key(
        id: String,
        formId: String,
        name: String,
        type: String,
        unit: String? = null,
        hint: String? = null,
        required: Boolean = false,
        multiline: Boolean = false,
        minValue: Double? = null,
        maxValue: Double? = null,
        position: Int = 0,
        createdAt: Long = ms("2026-12-20T09:00:00+08:00"),
        updatedAt: Long = createdAt,
    ) = KeyEntity(id, formId, name, type, unit, hint, required, multiline, minValue, maxValue, position, createdAt, updatedAt)

    fun option(id: String, keyId: String, label: String, disabled: Boolean = false, position: Int = 0) =
        OptionEntity(id, keyId, label, disabled, position)

    fun drug(
        id: String,
        formId: String,
        name: String,
        unit: String,
        defaultQuantity: Double? = null,
        disabled: Boolean = false,
        position: Int = 0,
    ) = DrugEntity(id, formId, name, unit, defaultQuantity, disabled, position)

    fun combo(id: String, formId: String, name: String, position: Int = 0) = DrugComboEntity(id, formId, name, position)

    fun comboItem(id: String, comboId: String, drugId: String, quantity: Double, position: Int = 0) =
        DrugComboItemEntity(id, comboId, drugId, quantity, position)

    fun reminder(
        id: String,
        name: String,
        formId: String?,
        times: List<String>,
        weekdays: List<Int>,
        enabled: Boolean,
        createdAt: Long = ms("2026-12-20T09:10:00+08:00"),
        updatedAt: Long = createdAt,
    ) = ReminderEntity(
        id = id,
        name = name,
        formId = formId,
        timesJson = ReminderCodec.encodeTimes(times),
        weekdaysJson = ReminderCodec.encodeWeekdays(weekdays),
        enabled = enabled,
        createdAt = createdAt,
        updatedAt = updatedAt,
    )

    fun rec(
        id: String,
        formId: String,
        createdAt: Long,
        updatedAt: Long = createdAt,
        values: Map<String, FieldValue> = emptyMap(),
    ) = RecordEntity(id, formId, RecordValues.encode(values), createdAt, updatedAt)

    fun drugs(vararg pairs: Pair<String, Double>): FieldValue.Drugs =
        FieldValue.Drugs(pairs.map { DrugItemValue(it.first, it.second) })

    /** 基础数据：3 个表单 + 9 条记录 + 2 条提醒。 */
    fun sampleStore(): FakeBackupStore = FakeBackupStore(sampleSnapshot())

    fun sampleSnapshot(): StoreSnapshot {
        val bpCreated = ms("2026-12-20T09:00:00+08:00")
        val medCreated = ms("2026-12-20T09:05:00+08:00")
        val bgCreated = ms("2026-12-21T09:00:00+08:00")

        val forms = listOf(
            form(FORM_BP, "血压记录", icon = "heart", presetType = "blood_pressure", timeKeyId = K_BP_TIME, position = 0, createdAt = bpCreated),
            form(FORM_MED, "用药记录", icon = "pill", presetType = "medication", timeKeyId = K_MED_TIME, position = 1, createdAt = medCreated),
            form(FORM_BG, "血糖记录", icon = "drop", presetType = null, timeKeyId = null, position = 2, createdAt = bgCreated),
        )

        val keys = listOf(
            key(K_BP_TIME, FORM_BP, "测量时间", KeyTypes.DATETIME, hint = "默认当前时间", required = true, position = 0, createdAt = bpCreated),
            key(K_BP_SYS, FORM_BP, "高压值", KeyTypes.NUMBER, unit = "mmHg", required = true, minValue = 30.0, maxValue = 300.0, position = 1, createdAt = bpCreated),
            key(K_BP_DIA, FORM_BP, "低压值", KeyTypes.NUMBER, unit = "mmHg", position = 2, createdAt = bpCreated),
            key(K_BP_PULSE, FORM_BP, "心率", KeyTypes.NUMBER, unit = "次/分", position = 3, createdAt = bpCreated),
            key(K_BP_NOTE, FORM_BP, "备注", KeyTypes.TEXT, multiline = true, position = 4, createdAt = bpCreated),
            key(K_MED_TIME, FORM_MED, "服药时间", KeyTypes.DATETIME, hint = "默认当前时间，可修改为过去时间", required = true, position = 0, createdAt = medCreated),
            key(K_MED_DRUGS, FORM_MED, "药品明细", KeyTypes.DRUG_ITEMS, hint = "从药品字典选药，或使用快捷组合", required = true, position = 1, createdAt = medCreated),
            key(K_MED_WATER, FORM_MED, "饮水量", KeyTypes.NUMBER, unit = "ml", position = 2, createdAt = medCreated),
            key(K_MED_NOTE, FORM_MED, "备注", KeyTypes.TEXT, multiline = true, position = 3, createdAt = medCreated),
            key(K_BG_SUGAR, FORM_BG, "血糖值", KeyTypes.NUMBER, unit = "mmol/L", required = true, position = 0, createdAt = bgCreated),
            key(K_BG_MEAL, FORM_BG, "餐前/餐后", KeyTypes.SINGLE_SELECT, position = 1, createdAt = bgCreated),
            key(K_BG_TAGS, FORM_BG, "标签", KeyTypes.MULTI_SELECT, position = 2, createdAt = bgCreated),
            key(K_BG_NOTE, FORM_BG, "备注", KeyTypes.TEXT, position = 3, createdAt = bgCreated),
        )

        val options = listOf(
            option(O_BEFORE, K_BG_MEAL, "餐前", position = 0),
            option(O_AFTER, K_BG_MEAL, "餐后", position = 1),
            option(O_FASTING, K_BG_TAGS, "空腹", position = 0),
            option(O_EXERCISE, K_BG_TAGS, "运动后", position = 1),
            option(O_BED, K_BG_TAGS, "睡前", position = 2),
            option(O_OLD, K_BG_TAGS, "旧标签", disabled = true, position = 3),
        )

        val drugs = listOf(
            drug(D_AML, FORM_MED, "氨氯地平", "片", defaultQuantity = 1.0, position = 0),
            drug(D_ASP, FORM_MED, "阿司匹林", "片", defaultQuantity = 1.0, position = 1),
            drug(D_MET, FORM_MED, "二甲双胍", "粒", defaultQuantity = null, disabled = true, position = 2),
        )

        val combos = listOf(
            combo("c-morning", FORM_MED, "早间组合", position = 0),
            combo("c-evening", FORM_MED, "晚间组合", position = 1),
        )
        val comboItems = listOf(
            comboItem("ci-1", "c-morning", D_AML, 1.0, position = 0),
            comboItem("ci-2", "c-morning", D_ASP, 1.0, position = 1),
            comboItem("ci-3", "c-evening", D_AML, 1.5, position = 0),
        )

        val records = listOf(
            // 血压（插入顺序故意打乱，用于验证排序）
            rec(
                R_BP_1, FORM_BP,
                createdAt = ms("2026-12-26T08:31:00+08:00"),
                values = linkedMapOf(
                    K_BP_TIME to FieldValue.DateTime("2026-12-26T08:30:00+08:00"),
                    K_BP_SYS to FieldValue.Num(128.0),
                    K_BP_DIA to FieldValue.Num(82.0),
                    K_BP_PULSE to FieldValue.Num(72.0),
                    K_BP_NOTE to FieldValue.Text("晨起测量，未服药"),
                ),
            ),
            rec(
                R_BP_2, FORM_BP,
                createdAt = ms("2026-12-25T20:06:00+08:00"),
                values = linkedMapOf(
                    K_BP_TIME to FieldValue.DateTime("2026-12-25T20:05:00+08:00"),
                    K_BP_SYS to FieldValue.Num(135.0),
                    K_BP_DIA to FieldValue.Num(88.0),
                    K_BP_PULSE to FieldValue.Num(76.0),
                    K_BP_NOTE to FieldValue.Text("晚饭后服用降压药"),
                ),
            ),
            // 与 rec-bp-2 同有效时间、同 createdAt；ID 更小 → 排前
            rec(
                R_BP_0, FORM_BP,
                createdAt = ms("2026-12-25T20:06:00+08:00"),
                values = linkedMapOf(
                    K_BP_TIME to FieldValue.DateTime("2026-12-25T20:05:00+08:00"),
                    K_BP_SYS to FieldValue.Num(130.0),
                    K_BP_DIA to FieldValue.Num(85.0),
                    K_BP_PULSE to FieldValue.Num(70.0),
                    K_BP_NOTE to FieldValue.Text("复测"),
                ),
            ),
            // 用药
            rec(
                R_MED_1, FORM_MED,
                createdAt = ms("2026-12-25T08:05:00+08:00"),
                updatedAt = ms("2026-12-25T08:10:00+08:00"),
                values = linkedMapOf(
                    K_MED_TIME to FieldValue.DateTime("2026-12-25T08:00:00+08:00"),
                    K_MED_DRUGS to drugs(D_AML to 1.0, D_ASP to 1.0),
                    K_MED_WATER to FieldValue.Num(200.0),
                    K_MED_NOTE to FieldValue.Text("早餐后服用"),
                ),
            ),
            rec(
                R_MED_2, FORM_MED,
                createdAt = ms("2026-12-25T20:01:00+08:00"),
                values = linkedMapOf(
                    K_MED_TIME to FieldValue.DateTime("2026-12-25T20:00:00+08:00"),
                    K_MED_DRUGS to drugs(D_AML to 1.5),
                    K_MED_NOTE to FieldValue.Text("晚饭后\n服用"),
                ),
            ),
            rec(
                R_MED_3, FORM_MED,
                createdAt = ms("2026-12-26T07:59:00+08:00"),
                updatedAt = ms("2026-12-26T08:02:00+08:00"),
                values = linkedMapOf(
                    K_MED_TIME to FieldValue.DateTime("2026-12-26T08:00:00+08:00"),
                    K_MED_DRUGS to drugs(D_AML to 1.0, D_ASP to 1.0, D_MET to 0.5),
                    K_MED_WATER to FieldValue.Num(250.0),
                ),
            ),
            // 时间键值缺失 → 有效时间回退 createdAt
            rec(
                R_MED_4, FORM_MED,
                createdAt = ms("2026-12-24T09:00:00+08:00"),
                values = linkedMapOf(
                    K_MED_DRUGS to drugs(D_ASP to 2.0),
                    K_MED_NOTE to FieldValue.Text("忘记记录时间"),
                ),
            ),
            // 血糖（无记录时间键；标签内部存储顺序故意与选项顺序不同）
            rec(
                R_BG_1, FORM_BG,
                createdAt = ms("2026-12-26T07:20:00+08:00"),
                values = linkedMapOf(
                    K_BG_SUGAR to FieldValue.Num(5.8),
                    K_BG_MEAL to FieldValue.Single(O_BEFORE),
                    K_BG_TAGS to FieldValue.Multi(listOf(O_EXERCISE, O_FASTING)),
                ),
            ),
            rec(
                R_BG_2, FORM_BG,
                createdAt = ms("2026-12-26T07:40:00+08:00"),
                values = linkedMapOf(
                    K_BG_SUGAR to FieldValue.Num(7.2),
                    K_BG_MEAL to FieldValue.Single(O_AFTER),
                    K_BG_TAGS to FieldValue.Multi(listOf(O_BED)),
                    K_BG_NOTE to FieldValue.Text("早餐后"),
                ),
            ),
        )

        val reminders = listOf(
            reminder(
                REM_1, "早晚降压药", FORM_BP, listOf("08:00", "20:00"), listOf(1, 2, 3, 4, 5, 6, 7), enabled = true,
                createdAt = ms("2026-12-20T09:10:00+08:00"),
            ),
            reminder(
                REM_2, "周末提醒", null, listOf("09:30"), listOf(6, 7), enabled = false,
                createdAt = ms("2026-12-20T09:11:00+08:00"),
            ),
        )

        return StoreSnapshot(
            forms = forms,
            keys = keys,
            options = options,
            drugs = drugs,
            combos = combos,
            comboItems = comboItems,
            records = records,
            reminders = reminders,
        )
    }

    fun sampleManager(store: FakeBackupStore = sampleStore()): BackupManager =
        BackupManager.forStore(store, appVersion = "1.0.0", clock = { FIXED_NOW })
}

/**
 * 内存 Store：事务通过快照回滚模拟；不实现外键级联（clearForRestore 直接清空全部，与完整备份覆盖路径一致）。
 * 可注入写入失败以验证回滚。
 */
internal class FakeBackupStore(initial: StoreSnapshot = StoreSnapshot()) : BackupStore {
    var data: StoreSnapshot = initial
        private set

    /** 置为 true 后下一次 insertAll 抛异常（一次性）。 */
    var failNextInsert: Boolean = false

    /** 置为 true 后下一次 insertAll 在写入部分数据后抛异常（验证事务回滚）。 */
    var failHalfwayNextInsert: Boolean = false

    var insertCalls: Int = 0
        private set

    override suspend fun <T> transaction(block: suspend () -> T): T {
        val backup = data
        try {
            return block()
        } catch (e: Throwable) {
            data = backup
            throw e
        }
    }

    override suspend fun snapshot(): StoreSnapshot = data

    override suspend fun allForms(): List<FormEntity> = data.forms

    override suspend fun clearForRestore() {
        data = StoreSnapshot()
    }

    override suspend fun insertAll(snapshot: StoreSnapshot) {
        insertCalls++
        if (failNextInsert) {
            failNextInsert = false
            throw IllegalStateException("simulated insert failure")
        }
        if (failHalfwayNextInsert) {
            failHalfwayNextInsert = false
            // 模拟写了一半后失败：事务应回滚到调用前快照。
            data = StoreSnapshot(forms = data.forms + snapshot.forms, keys = data.keys + snapshot.keys)
            throw IllegalStateException("simulated partial write failure")
        }
        data = StoreSnapshot(
            forms = data.forms + snapshot.forms,
            keys = data.keys + snapshot.keys,
            options = data.options + snapshot.options,
            projectItems = data.projectItems + snapshot.projectItems,
            extensionTypes = data.extensionTypes + snapshot.extensionTypes,
            drugs = data.drugs + snapshot.drugs,
            combos = data.combos + snapshot.combos,
            comboItems = data.comboItems + snapshot.comboItems,
            records = data.records + snapshot.records,
            reminders = data.reminders + snapshot.reminders,
        )
    }
}

// ---------------------------------------------------------------------------
// 测试用 JSON 辅助
// ---------------------------------------------------------------------------

internal fun parseJsonObject(bytes: ByteArray): JsonObject =
    Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject

internal fun parseJsonObject(text: String): JsonObject =
    Json.parseToJsonElement(text).jsonObject

internal fun JsonObject.toBytes(): ByteArray = toString().toByteArray(Charsets.UTF_8)

internal fun JsonElement.asObject(): JsonObject = this as JsonObject

internal fun JsonObject.obj(key: String): JsonObject = this[key]!!.jsonObject

internal fun JsonObject.arr(key: String): JsonArray = this[key]!!.jsonArray

internal fun JsonObject.str(key: String): String = this[key]!!.jsonPrimitive.content

internal fun JsonObject.bool(key: String): Boolean = this[key]!!.jsonPrimitive.booleanOrNull!!

internal fun JsonObject.int(key: String): Int = this[key]!!.jsonPrimitive.content.toInt()

internal fun JsonObject.with(key: String, value: JsonElement?): JsonObject {
    val map = LinkedHashMap<String, JsonElement>(this)
    if (value == null) map.remove(key) else map[key] = value
    return JsonObject(map)
}

internal fun JsonObject.without(key: String): JsonObject = with(key, null)

internal fun jsonStr(value: String): JsonPrimitive = JsonPrimitive(value)
internal fun jsonNum(value: Number): JsonPrimitive = JsonPrimitive(value)
internal fun jsonBool(value: Boolean): JsonPrimitive = JsonPrimitive(value)
internal fun jsonNull(): JsonElement = JsonNull
internal fun jsonArr(vararg items: JsonElement): JsonArray = JsonArray(items.toList())

/** 修改 forms[index]。 */
internal fun JsonObject.updateForm(index: Int, transform: (JsonObject) -> JsonObject): JsonObject {
    val list = arr("forms").mapIndexed { i, e -> if (i == index) transform(e.jsonObject) else e }
    return with("forms", JsonArray(list))
}

/** 修改 forms[formIndex].projects[keyIndex]（v2 JSON 字段名；内部模型仍叫 keys）。 */
internal fun JsonObject.updateKey(formIndex: Int, keyIndex: Int, transform: (JsonObject) -> JsonObject): JsonObject =
    updateForm(formIndex) { form ->
        val list = form.arr("projects").mapIndexed { i, e -> if (i == keyIndex) transform(e.jsonObject) else e }
        form.with("projects", JsonArray(list))
    }

/** 修改 forms[formIndex].drugs[drugIndex]。 */
internal fun JsonObject.updateDrug(formIndex: Int, drugIndex: Int, transform: (JsonObject) -> JsonObject): JsonObject =
    updateForm(formIndex) { form ->
        val list = form.arr("drugs").mapIndexed { i, e -> if (i == drugIndex) transform(e.jsonObject) else e }
        form.with("drugs", JsonArray(list))
    }

/** 修改 forms[formIndex].combos[comboIndex]。 */
internal fun JsonObject.updateCombo(formIndex: Int, comboIndex: Int, transform: (JsonObject) -> JsonObject): JsonObject =
    updateForm(formIndex) { form ->
        val list = form.arr("combos").mapIndexed { i, e -> if (i == comboIndex) transform(e.jsonObject) else e }
        form.with("combos", JsonArray(list))
    }

/** 修改 forms[formIndex].combos[comboIndex].items[itemIndex]。 */
internal fun JsonObject.updateComboItem(formIndex: Int, comboIndex: Int, itemIndex: Int, transform: (JsonObject) -> JsonObject): JsonObject =
    updateCombo(formIndex, comboIndex) { combo ->
        val list = combo.arr("items").mapIndexed { i, e -> if (i == itemIndex) transform(e.jsonObject) else e }
        combo.with("items", JsonArray(list))
    }

/** 修改 records[index]。 */
internal fun JsonObject.updateRecord(index: Int, transform: (JsonObject) -> JsonObject): JsonObject {
    val list = arr("records").mapIndexed { i, e -> if (i == index) transform(e.jsonObject) else e }
    return with("records", JsonArray(list))
}

/** 修改 records[index].values[keyId]。 */
internal fun JsonObject.updateRecordValue(index: Int, keyId: String, value: JsonElement?): JsonObject =
    updateRecord(index) { rec -> rec.with("values", rec.obj("values").with(keyId, value)) }

/** 修改 reminders[index]。 */
internal fun JsonObject.updateReminder(index: Int, transform: (JsonObject) -> JsonObject): JsonObject {
    val list = arr("reminders").mapIndexed { i, e -> if (i == index) transform(e.jsonObject) else e }
    return with("reminders", JsonArray(list))
}

/** 期望某 suspend 调用抛出 [BackupException]，并返回该异常（便于断言中文 message 含定位/关键词）。 */
internal fun expectBackupError(block: suspend () -> Unit): BackupException {
    try {
        kotlinx.coroutines.runBlocking { block() }
    } catch (e: BackupException) {
        return e
    }
    org.junit.Assert.fail("预期抛出 BackupException，但调用成功")
    throw AssertionError("unreachable")
}

/** 测试期望的本地 ISO 毫秒时间戳文本。 */
internal fun expectedIsoMs(ms: Long): String = TimeUtils.offsetAtMillis(ms)
    .format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSXXX"))
