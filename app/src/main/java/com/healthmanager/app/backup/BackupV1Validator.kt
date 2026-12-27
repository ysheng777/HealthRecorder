package com.healthmanager.app.backup

import com.healthmanager.app.domain.DrugItemValue
import com.healthmanager.app.domain.FieldValue
import com.healthmanager.app.domain.FormIcons
import com.healthmanager.app.domain.KeyTypes
import com.healthmanager.app.domain.Naming
import com.healthmanager.app.domain.OptionManagement
import com.healthmanager.app.domain.PresetTypes
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigDecimal
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

/**
 * 旧版（formatVersion=1，1.0.0/1.0.1）JSON 备份解析与静态校验（原 BackupValidator；PRD v1.3 11.7.2）。
 *
 * 逻辑与 v1.2 保持一致（单位 1–16 字符合法；1.0.0 旧备份 ≤8 自然合法）；入口 [BackupValidator]
 * 按 `formatVersion` 分派到本对象。v1 备份映射为内部 v2 模型：`keys`→项目、`timeKeyId`→记录时间项目、
 * 单选/多选 `addMode=save`、无类型库/扩展/临时值；用户可见文案统一使用「项目」。
 * v1 契约只接受基础类型与内置药品明细（`type=extension` 拒绝）；每个项目最多 200 个选项。
 *
 * 分阶段：顶层标识与必填/类型 → 结构、类型、唯一性、引用完整性、静态配置一致性、记录值静态格式、
 * 提醒格式。**不追溯动态业务规则**（当前必填、当前 min/max、文本长度上限、记录时间项目未来限制、
 * 当前药品默认用量等均不校验；历史记录允许空 values/部分项目值）。
 *
 * 错误信息带定位（表单/项目/药品/组合/记录/提醒名称或序号与字段名），以中文「；」连接后通过
 * [BackupException] 抛出；校验失败时不写入任何数据。
 */
internal object BackupV1Validator {
    private const val MAX_ERRORS = 16

    private val ROOT_FIELDS = setOf(
        "format", "formatVersion", "scope", "includesData", "exportedAt", "appVersion", "forms", "records", "reminders",
    )
    private val FORM_FIELDS = setOf(
        "id", "name", "icon", "presetType", "timeKeyId", "createdAt", "updatedAt", "keys", "drugs", "combos",
    )
    private val KEY_FIELDS = setOf("id", "name", "type", "required", "unit", "hint", "multiline", "min", "max", "options")
    private val OPTION_FIELDS = setOf("id", "label", "disabled")
    private val DRUG_FIELDS = setOf("id", "name", "unit", "defaultQuantity", "disabled")
    private val COMBO_FIELDS = setOf("id", "name", "items")
    private val COMBO_ITEM_FIELDS = setOf("drugId", "quantity")
    private val RECORD_FIELDS = setOf("id", "formId", "createdAt", "updatedAt", "values")
    private val DRUG_ITEM_FIELDS = setOf("drugId", "quantity", "drugName", "unit")
    private val REMINDER_FIELDS = setOf(
        "id", "name", "formId", "times", "weekdays", "enabled", "createdAt", "updatedAt",
    )

    /**
     * 备份格式中「已知字段名」的并集。未知字段一律忽略以保持向后兼容；
     * 已知字段出现在不适用对象/类型上且为非空值时拒绝（如数字项目带 multiline=true、文本项目带 unit、
     * 选项带 defaultQuantity/unit、无药品明细项目的表单带非空 drugs/combos）。
     * 另外 `comboId` 是明确不写入记录/备份的保留字段（记录只保存药品行，不得含组合引用），出现非空值即拒绝。
     */
    private val KNOWN_FIELDS: Set<String> =
        ROOT_FIELDS + FORM_FIELDS + KEY_FIELDS + OPTION_FIELDS + DRUG_FIELDS + COMBO_FIELDS +
            COMBO_ITEM_FIELDS + RECORD_FIELDS + DRUG_ITEM_FIELDS + REMINDER_FIELDS +
            setOf("comboId", "projects", "timeProjectId", "extensionTypes")

    /** v2 专属字段：formatVersion=1 备份出现时按「混用」拒绝（不参与通用不适用字段检查）。 */
    private val V2_ONLY_FIELDS = setOf("projects", "timeProjectId", "extensionTypes")

    private val HH_MM = Regex("""^([01]\d|2[0-3]):[0-5]\d$""")
    private val JSON_NUMBER = Regex("""-?(0|[1-9]\d*)(\.\d+)?([eE][+-]?\d+)?""")
    private val INTEGER_LITERAL = Regex("""-?(0|[1-9]\d*)""")

    /** 解析并校验 v1 备份字节；失败抛 [BackupException]。入口 [BackupValidator] 负责按版本分派。 */
    fun parseAndValidate(bytes: ByteArray): BackupData {
        if (bytes.size.toLong() > MAX_BACKUP_BYTES) throw BackupException(ERR_FILE_TOO_LARGE)
        val text = decodeUtf8(bytes)
        val src = if (text.isNotEmpty() && text[0] == '\uFEFF') text.substring(1) else text
        if (src.isBlank()) throw BackupException("$ERR_NOT_BACKUP：文件内容为空")
        val rootEl = parseJsonTree(src)
        val root = rootEl as? JsonObject ?: throw BackupException("$ERR_NOT_BACKUP：顶层必须为 JSON 对象")
        return validateRoot(root)
    }

    // ------------------------------------------------------------------ stage 0: bytes / syntax

    private fun decodeUtf8(bytes: ByteArray): String {
        if (bytes.isEmpty()) throw BackupException("$ERR_NOT_BACKUP：文件内容为空")
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            throw BackupException("$ERR_NOT_BACKUP：文件编码不是有效的 UTF-8")
        }
    }

    private fun parseJsonTree(src: String): JsonElement = try {
        Json.parseToJsonElement(src)
    } catch (e: StackOverflowError) {
        throw BackupException("$ERR_NOT_BACKUP：JSON 结构嵌套过深")
    } catch (e: Exception) {
        throw BackupException("$ERR_NOT_BACKUP：JSON 语法错误")
    }

    // ------------------------------------------------------------------ stage 1: root

    /** 校验已解析的顶层 JSON 对象（由 [BackupValidator] 解析后调用；不重复解码字节）。 */
    fun validateRoot(root: JsonObject): BackupData {
        // format：不是备份文件直接拒绝，避免后续大量无意义报错。
        if (!root.containsKey("format")) throw BackupException("$ERR_NOT_BACKUP：缺少 format 字段")
        val format = root["format"].stringLiteral()
            ?: throw BackupException("$ERR_NOT_BACKUP：format 必须为字符串")
        if (format != BACKUP_FORMAT) {
            throw BackupException("$ERR_NOT_BACKUP：format 必须为 $BACKUP_FORMAT")
        }

        // formatVersion：本校验器仅处理 1（入口已按版本分派）；保留范围校验以防御直接调用。
        if (!root.containsKey("formatVersion")) throw BackupException("$ERR_NOT_BACKUP：缺少 formatVersion 字段")
        val fvRaw = root["formatVersion"].numberLiteral()
            ?: throw BackupException(ERR_FORMAT_VERSION_INVALID)
        // 必须是整数字面量（1.0、1e0 等非整数字面量按非整数处理），大于 1 提示升级。
        if (!INTEGER_LITERAL.matches(fvRaw)) throw BackupException(ERR_FORMAT_VERSION_INVALID)
        val fv = runCatching { BigDecimal(fvRaw) }.getOrNull()
            ?: throw BackupException(ERR_FORMAT_VERSION_INVALID)
        val cmp = fv.compareTo(BigDecimal.ONE)
        if (cmp > 0) throw BackupException(ERR_VERSION_TOO_NEW)
        if (cmp < 0) throw BackupException(ERR_FORMAT_VERSION_INVALID)

        val ctx = Ctx()

        var scope: String? = null
        when {
            !root.containsKey("scope") -> ctx.add("$ERR_NOT_BACKUP：缺少 scope 字段")
            else -> {
                val s = root["scope"].stringLiteral()
                when {
                    s == null -> ctx.add("$ERR_NOT_BACKUP：scope 必须为字符串（all 或 form）")
                    s == SCOPE_ALL || s == SCOPE_FORM -> scope = s
                    else -> ctx.add("$ERR_NOT_BACKUP：scope 非法（必须为 all 或 form）")
                }
            }
        }

        var includesData: Boolean? = null
        when {
            !root.containsKey("includesData") -> ctx.add("$ERR_NOT_BACKUP：缺少 includesData 字段")
            else -> {
                val b = root["includesData"].boolLiteral()
                if (b == null) ctx.add("$ERR_NOT_BACKUP：includesData 必须为布尔值") else includesData = b
            }
        }

        var exportedAt: String? = null
        when {
            !root.containsKey("exportedAt") -> ctx.add("$ERR_NOT_BACKUP：缺少 exportedAt 字段")
            else -> {
                val s = root["exportedAt"].stringLiteral()
                when {
                    s == null -> ctx.add("$ERR_NOT_BACKUP：exportedAt 必须为 ISO 8601 时间字符串")
                    parseIsoStrict(s) == null ->
                        ctx.add("$ERR_NOT_BACKUP：exportedAt 不是合法的 ISO 8601 时间（需带时区偏移）")
                    else -> exportedAt = s
                }
            }
        }

        var appVersion: String? = null
        when {
            !root.containsKey("appVersion") -> ctx.add("$ERR_NOT_BACKUP：缺少 appVersion 字段")
            else -> {
                val s = root["appVersion"].stringLiteral()
                if (s == null || s.isBlank()) ctx.add("$ERR_NOT_BACKUP：appVersion 必须为非空字符串") else appVersion = s
            }
        }

        var formsArr: JsonArray? = null
        when (val e = root["forms"]) {
            null -> ctx.add("$ERR_NOT_BACKUP：缺少 forms 数组")
            !is JsonArray -> ctx.add("$ERR_NOT_BACKUP：forms 必须为数组")
            else -> formsArr = e
        }
        var recordsArr: JsonArray? = null
        when (val e = root["records"]) {
            null -> ctx.add("$ERR_NOT_BACKUP：缺少 records 数组")
            !is JsonArray -> ctx.add("$ERR_NOT_BACKUP：records 必须为数组")
            else -> recordsArr = e
        }
        var remindersArr: JsonArray? = null
        when (val e = root["reminders"]) {
            null -> ctx.add("$ERR_NOT_BACKUP：缺少 reminders 数组")
            !is JsonArray -> ctx.add("$ERR_NOT_BACKUP：reminders 必须为数组")
            else -> remindersArr = e
        }

        // 顶层已知字段误用（非空值）拒绝；未知字段忽略。
        for ((key, value) in root) {
            if (key !in ROOT_FIELDS && key !in V2_ONLY_FIELDS && key in KNOWN_FIELDS && isNonEmptyValue(value)) {
                ctx.add("备份顶层的字段 $key 不适用于当前对象（应为空或省略）")
            }
        }

        // v1/v2 混用（PRD 11.7.2 / 11.9）：formatVersion=1 出现 v2 字段即拒绝。
        if (root.containsKey("projects")) {
            ctx.add("备份文件格式错误：formatVersion 1 应使用 keys 字段，不能包含 v2 的 projects 字段")
        }
        if (root.containsKey("timeProjectId")) {
            ctx.add("备份文件格式错误：formatVersion 1 应使用 timeKeyId 字段，不能包含 v2 的 timeProjectId 字段")
        }
        if (root.containsKey("extensionTypes") && isNonEmptyValue(root["extensionTypes"]!!)) {
            ctx.add("备份文件格式错误：formatVersion 1 不得包含 v2 的 extensionTypes 字段（旧版备份不含扩展类型库）")
        }

        // 范围约束（B.9）。
        if (scope == SCOPE_ALL && includesData == false) {
            ctx.add("完整备份（scope=all）的 includesData 必须为 true")
        }
        if (scope == SCOPE_FORM) {
            if (formsArr != null && formsArr.size != 1) {
                ctx.add("单表单备份（scope=form）必须恰好包含 1 个表单（当前 ${formsArr.size} 个）")
            }
            if (includesData == false && recordsArr != null && recordsArr.isNotEmpty()) {
                ctx.add("includesData=false 的备份不得包含记录")
            }
            if (remindersArr != null && remindersArr.isNotEmpty()) {
                ctx.add("单表单备份（scope=form）的 reminders 必须为空数组")
            }
        }

        if (ctx.errors.isNotEmpty()) throw BackupException(ctx.errors.joinToString("；"))

        // 所有字段均通过顶层校验（非空由上面的错误保证）。
        return parseBody(scope!!, includesData!!, exportedAt!!, appVersion!!, formsArr!!, recordsArr!!, remindersArr!!)
    }

    // ------------------------------------------------------------------ stage 2: body

    private fun parseBody(
        scope: String,
        includesData: Boolean,
        exportedAt: String,
        appVersion: String,
        formsArr: JsonArray,
        recordsArr: JsonArray,
        remindersArr: JsonArray,
    ): BackupData {
        val ctx = Ctx()

        val forms = ArrayList<BackupForm>()
        val formsById = LinkedHashMap<String, BackupForm>()
        val formNames = HashSet<String>()
        val presetTypes = HashSet<String>()
        formsArr.forEachIndexed { index, el ->
            val form = parseForm(el, index, ctx, formNames, presetTypes)
            if (form != null) {
                forms.add(form)
                if (!formsById.containsKey(form.id)) formsById[form.id] = form
            }
        }

        val records = ArrayList<BackupRecord>()
        recordsArr.forEachIndexed { index, el ->
            parseRecord(el, index, ctx, formsById)?.let { records.add(it) }
        }

        val reminders = ArrayList<BackupReminder>()
        val reminderNames = HashSet<String>()
        remindersArr.forEachIndexed { index, el ->
            parseReminder(el, index, ctx, formsById, reminderNames)?.let { reminders.add(it) }
        }

        // 含记录的表单必须至少有 1 个非记录时间项目（无项目或仅有记录时间项目的表单不得携带记录）。
        val formIdsWithRecords = records.mapNotNull { r -> r.formId.takeIf { it in formsById } }.toSet()
        for (form in forms) {
            if (form.id !in formIdsWithRecords) continue
            val hasNonTimeKey = form.keys.any { it.id != form.timeKeyId }
            if (!hasNonTimeKey) {
                ctx.add("表单『${form.name.ifEmpty { form.id }}』包含记录，但没有任何非记录时间项目，不得携带记录")
            }
        }

        if (ctx.errors.isNotEmpty()) throw BackupException(ctx.errors.joinToString("；"))

        return BackupData(
            scope = scope,
            includesData = includesData,
            exportedAt = exportedAt,
            appVersion = appVersion,
            forms = forms,
            records = records,
            reminders = reminders,
            extensionTypes = emptyList(),
            formatVersion = BACKUP_FORMAT_VERSION_V1,
        )
    }

    // ------------------------------------------------------------------ form

    private fun parseForm(
        el: JsonElement,
        index: Int,
        ctx: Ctx,
        formNames: MutableSet<String>,
        presetTypes: MutableSet<String>,
    ): BackupForm? {
        val fallback = "表单#${index + 1}"
        val obj = el as? JsonObject ?: run { ctx.add("$fallback 必须为对象"); return null }
        val id = parseId(obj, fallback, ctx) ?: return null

        // v1/v2 混用（PRD 11.7.2）：formatVersion=1 的表单不得使用 v2 的 projects/timeProjectId。
        if (obj.containsKey("projects")) {
            ctx.add("备份文件格式错误：formatVersion 1 应使用 keys 字段，不能包含 v2 的 projects 字段")
        }
        if (obj.containsKey("timeProjectId")) {
            ctx.add("备份文件格式错误：formatVersion 1 应使用 timeKeyId 字段，不能包含 v2 的 timeProjectId 字段")
        }
        if (obj.containsKey("extensionTypes") && isNonEmptyValue(obj["extensionTypes"]!!)) {
            ctx.add("备份文件格式错误：formatVersion 1 不得包含 v2 的 extensionTypes 字段（旧版备份不含扩展类型库）")
        }

        val nameRaw = reqString(obj, "name", fallback, ctx)
        val name = parseName(nameRaw, "name", fallback, ctx)
        if (name != null && !formNames.add(Naming.normalizeNameKey(name))) {
            ctx.add("表单名称『$name』重复：同一备份内表单名称必须唯一（去首尾空格、英文不区分大小写）")
        }
        val loc = if (name != null) "表单『$name』" else fallback
        checkInapplicable(obj, FORM_FIELDS, loc, ctx, skip = V2_ONLY_FIELDS)

        val iconRaw = reqString(obj, "icon", loc, ctx)
        val icon: String = when {
            iconRaw == null -> "form"
            iconRaw in FormIcons.ALL -> iconRaw
            else -> {
                ctx.add("$loc 的 icon 非法：『$iconRaw』（应为 form/heart/pill/drop/thermo/activity 之一）")
                "form"
            }
        }

        val presetRaw = optString(obj, "presetType", loc, ctx)
        val presetType: String? = when {
            presetRaw == null -> null
            presetRaw == PresetTypes.BLOOD_PRESSURE || presetRaw == PresetTypes.MEDICATION -> {
                if (!presetTypes.add(presetRaw)) {
                    ctx.add("$loc 的 presetType『$presetRaw』重复：同一备份内 presetType 必须唯一")
                }
                presetRaw
            }
            else -> {
                ctx.add("$loc 的 presetType 非法：『$presetRaw』（应为 blood_pressure 或 medication）")
                null
            }
        }

        var timeKeyId: String? = null
        when {
            !obj.containsKey("timeKeyId") -> ctx.add("$loc 缺少 timeKeyId 字段（无记录时间项目时应为 null）")
            else -> {
                val e = obj["timeKeyId"]
                if (e !is JsonNull) {
                    val s = e.stringLiteral()
                    when {
                        s == null -> ctx.add("$loc 的 timeKeyId 必须为字符串或 null")
                        s.isEmpty() -> ctx.add("$loc 的 timeKeyId 不能为空字符串（无记录时间项目时应为 null）")
                        else -> timeKeyId = s
                    }
                }
            }
        }

        val createdAt = parseTimestampField(obj, "createdAt", loc, ctx)
        val updatedAt = parseTimestampField(obj, "updatedAt", loc, ctx)
        if (createdAt != null && updatedAt != null && updatedAt < createdAt) {
            ctx.add("$loc 的 updatedAt 不得早于 createdAt")
        }

        // keys
        val keys = ArrayList<BackupKey>()
        val keyNames = HashSet<String>()
        when (val keysEl = obj["keys"]) {
            null -> ctx.add("$loc 缺少 keys 数组")
            !is JsonArray -> ctx.add("$loc 的 keys 必须为数组")
            else -> keysEl.forEachIndexed { i, ke ->
                parseKey(ke, i, loc, ctx, keyNames)?.let { keys.add(it) }
            }
        }
        if (timeKeyId != null) {
            val tk = keys.firstOrNull { it.id == timeKeyId }
            when {
                tk == null -> ctx.add("$loc 的 timeKeyId 指向不存在的项目『$timeKeyId』（必须为本表单的日期时间项目）")
                tk.type != KeyTypes.DATETIME -> ctx.add("$loc 的 timeKeyId 指向的项目『${tk.name}』不是日期时间项目")
                !tk.required -> ctx.add("$loc 的记录时间项目『${tk.name}』必须为必填")
            }
        }

        // drugs
        val drugs = ArrayList<BackupDrug>()
        val drugNames = HashSet<String>()
        when (val drugsEl = obj["drugs"]) {
            null -> ctx.add("$loc 缺少 drugs 数组")
            !is JsonArray -> ctx.add("$loc 的 drugs 必须为数组")
            else -> drugsEl.forEachIndexed { i, de ->
                parseDrug(de, i, loc, ctx, drugNames)?.let { drugs.add(it) }
            }
        }

        // combos（依赖药品字典）
        val combos = ArrayList<BackupCombo>()
        val comboNames = HashSet<String>()
        val drugIdSet = drugs.map { it.id }.toSet()
        val drugNameById = drugs.associate { it.id to it.name }
        when (val combosEl = obj["combos"]) {
            null -> ctx.add("$loc 缺少 combos 数组")
            !is JsonArray -> ctx.add("$loc 的 combos 必须为数组")
            else -> combosEl.forEachIndexed { i, ce ->
                parseCombo(ce, i, loc, ctx, comboNames, drugIdSet, drugNameById)?.let { combos.add(it) }
            }
        }

        // 静态配置一致性
        val drugKeyCount = keys.count { it.type == KeyTypes.DRUG_ITEMS }
        if (drugKeyCount > 1) {
            ctx.add("$loc 包含 $drugKeyCount 个药品明细项目：每个表单最多一个药品明细项目")
        }
        if (drugKeyCount == 0) {
            if (drugs.isNotEmpty()) ctx.add("$loc 没有药品明细项目，drugs 必须为空数组")
            if (combos.isNotEmpty()) ctx.add("$loc 没有药品明细项目，combos 必须为空数组")
        } else {
            if (drugs.size > 200) ctx.add("$loc 的药品数量超过上限：每个表单最多 200 种药品（当前 ${drugs.size} 种）")
            if (combos.size > 20) ctx.add("$loc 的快捷组合数量超过上限：每个表单最多 20 个快捷组合（当前 ${combos.size} 个）")
        }

        return BackupForm(
            id = id,
            name = name ?: "",
            icon = icon,
            presetType = presetType,
            timeKeyId = timeKeyId,
            createdAt = createdAt ?: 0L,
            updatedAt = updatedAt ?: createdAt ?: 0L,
            keys = keys,
            drugs = drugs,
            combos = combos,
        )
    }

    // ------------------------------------------------------------------ key

    private fun parseKey(
        el: JsonElement,
        index: Int,
        formLoc: String,
        ctx: Ctx,
        keyNames: MutableSet<String>,
    ): BackupKey? {
        val fallback = "$formLoc 的第 ${index + 1} 个项目"
        val obj = el as? JsonObject ?: run { ctx.add("$fallback 必须为对象"); return null }
        val id = parseId(obj, fallback, ctx) ?: return null

        val nameRaw = reqString(obj, "name", fallback, ctx)
        val name = parseName(nameRaw, "name", fallback, ctx)
        if (name != null && !keyNames.add(Naming.normalizeNameKey(name))) {
            ctx.add("$formLoc 的项目名称『$name』重复：同一表单内项目名称必须唯一（英文不区分大小写）")
        }
        val loc = if (name != null) "$formLoc 的项目『$name』" else fallback
        checkInapplicable(obj, KEY_FIELDS, loc, ctx)

        val typeRaw = reqString(obj, "type", loc, ctx)
        val type: String = when {
            typeRaw == null -> ""
            // v1 契约无类型库/扩展项目：只接受基础类型与内置药品明细。
            typeRaw in KeyTypes.BASE_AND_DRUG -> typeRaw
            else -> {
                ctx.add("$loc 的 type 非法：『$typeRaw』（应为 number/text/datetime/single_select/multi_select/drug_items 之一）")
                ""
            }
        }

        val required = reqBool(obj, "required", loc, ctx) ?: false

        // unit：仅数字项目；0–16 字符；去首尾空格；其他类型不得出现非空值。
        var unit: String? = null
        val unitEl = obj["unit"]
        if (type == KeyTypes.NUMBER) {
            if (unitEl != null && unitEl !is JsonNull) {
                val raw = unitEl.stringLiteral()
                when {
                    raw == null -> ctx.add("$loc 的 unit 必须为字符串")
                    else -> {
                        val trimmed = raw.trim()
                        if (trimmed.length > 16) ctx.add("$loc 的 unit 超过 16 个字符")
                        else if (trimmed.isNotEmpty()) unit = trimmed
                    }
                }
            }
        } else if (unitEl != null && isNonEmptyValue(unitEl)) {
            ctx.add("$loc 的 unit 仅适用于数字项目，当前类型不得设置")
        }

        // hint：0–40 字符；不写换行/控制字符；空串/null 视为未提供。
        var hint: String? = null
        val hintEl = obj["hint"]
        if (hintEl != null && hintEl !is JsonNull) {
            val raw = hintEl.stringLiteral()
            when {
                raw == null -> ctx.add("$loc 的 hint 必须为字符串")
                Naming.hasControlChars(raw) -> ctx.add("$loc 的 hint 不能包含换行或控制字符")
                else -> {
                    val trimmed = raw.trim()
                    if (trimmed.length > 40) ctx.add("$loc 的 hint 超过 40 个字符")
                    else if (trimmed.isNotEmpty()) hint = trimmed
                }
            }
        }

        // multiline：仅文本项目；默认 false；其他类型不得为 true。
        var multiline = false
        val multilineEl = obj["multiline"]
        if (type == KeyTypes.TEXT) {
            if (multilineEl != null && multilineEl !is JsonNull) {
                val b = multilineEl.boolLiteral()
                if (b == null) ctx.add("$loc 的 multiline 必须为布尔值") else multiline = b
            }
        } else if (multilineEl != null && isNonEmptyValue(multilineEl)) {
            ctx.add("$loc 的 multiline 仅适用于文本项目，当前类型不得设置")
        }

        // min / max：仅数字项目；-999999–999999、最多 2 位小数；min ≤ max。
        var min: Double? = null
        var max: Double? = null
        if (type == KeyTypes.NUMBER) {
            min = parseOptionalDecimal(obj["min"], "min", loc, ctx, GLOBAL_MIN, GLOBAL_MAX, NUMBER_RANGE_TEXT)
            max = parseOptionalDecimal(obj["max"], "max", loc, ctx, GLOBAL_MIN, GLOBAL_MAX, NUMBER_RANGE_TEXT)
            if (min != null && max != null && min > max) ctx.add("$loc 的 min 不能大于 max")
        } else {
            for (field in listOf("min", "max")) {
                val e = obj[field]
                if (e != null && e !is JsonNull && isNonEmptyValue(e)) {
                    ctx.add("$loc 的 $field 仅适用于数字项目，当前类型不得设置")
                }
            }
        }

        // options：单选/多选必须提供数组（可为空）；其他类型省略或为空数组；非空即拒绝。
        val options = ArrayList<BackupOption>()
        val optionsEl = obj["options"]
        val isSelect = type == KeyTypes.SINGLE_SELECT || type == KeyTypes.MULTI_SELECT
        if (isSelect) {
            when {
                optionsEl == null || optionsEl is JsonNull ->
                    ctx.add("$loc 缺少 options 数组（单选/多选项目必须提供，可为空数组）")
                optionsEl !is JsonArray -> ctx.add("$loc 的 options 必须为数组")
                else -> {
                    if (optionsEl.size > OptionManagement.MAX_OPTIONS) {
                        ctx.add(
                            "$loc 的选项数量超过上限：每个项目最多 ${OptionManagement.MAX_OPTIONS} 个选项" +
                                "（当前 ${optionsEl.size} 个）",
                        )
                    }
                    val labels = HashSet<String>()
                    optionsEl.forEachIndexed { i, oe ->
                        parseOption(oe, i, loc, ctx, labels)?.let { options.add(it) }
                    }
                }
            }
        } else if (optionsEl != null && optionsEl !is JsonNull) {
            if (optionsEl is JsonArray) {
                if (optionsEl.isNotEmpty()) ctx.add("$loc 的 options 仅适用于单选/多选项目，当前类型不得设置")
            } else if (isNonEmptyValue(optionsEl)) {
                ctx.add("$loc 的 options 仅适用于单选/多选项目，当前类型不得设置")
            }
        }

        return BackupKey(
            id = id,
            name = name ?: "",
            type = type,
            required = required,
            unit = unit,
            hint = hint,
            multiline = multiline,
            min = min,
            max = max,
            options = options,
            // v1 无记录时新增设置：导入后单选/多选统一为保存到表单；无扩展/临时值。
            addMode = "save",
            extension = null,
        )
    }

    private fun parseOption(
        el: JsonElement,
        index: Int,
        keyLoc: String,
        ctx: Ctx,
        labels: MutableSet<String>,
    ): BackupOption? {
        val fallback = "$keyLoc 的第 ${index + 1} 个选项"
        val obj = el as? JsonObject ?: run { ctx.add("$fallback 必须为对象"); return null }
        val id = parseId(obj, fallback, ctx) ?: return null

        val labelRaw = reqString(obj, "label", fallback, ctx)
        val label = parseName(labelRaw, "label", fallback, ctx)
        if (label != null && !labels.add(Naming.normalizeNameKey(label))) {
            ctx.add("$keyLoc 的选项名称『$label』重复：同一项目内选项名称必须唯一（含已停用选项，英文不区分大小写）")
        }
        val loc = if (label != null) "$keyLoc 的选项『$label』" else fallback
        checkInapplicable(obj, OPTION_FIELDS, loc, ctx)
        val disabled = optBool(obj, "disabled", loc, ctx, default = false)
        return BackupOption(id = id, label = label ?: "", disabled = disabled)
    }

    // ------------------------------------------------------------------ drug / combo

    private fun parseDrug(
        el: JsonElement,
        index: Int,
        formLoc: String,
        ctx: Ctx,
        drugNames: MutableSet<String>,
    ): BackupDrug? {
        val fallback = "$formLoc 的第 ${index + 1} 种药品"
        val obj = el as? JsonObject ?: run { ctx.add("$fallback 必须为对象"); return null }
        val id = parseId(obj, fallback, ctx) ?: return null

        val nameRaw = reqString(obj, "name", fallback, ctx)
        val name = parseName(nameRaw, "name", fallback, ctx)
        if (name != null && !drugNames.add(Naming.normalizeNameKey(name))) {
            ctx.add("$formLoc 的药品名称『$name』重复：同一表单内药品名称必须唯一（含已停用药品，英文不区分大小写）")
        }
        val loc = if (name != null) "$formLoc 的药品『$name』" else fallback
        checkInapplicable(obj, DRUG_FIELDS, loc, ctx)

        val unitRaw = reqString(obj, "unit", loc, ctx)
        var unit = ""
        if (unitRaw != null) {
            val trimmed = unitRaw.trim()
            when {
                trimmed.isEmpty() -> ctx.add("$loc 的 unit 不能为空（1–16 个字符）")
                trimmed.length > 16 -> ctx.add("$loc 的 unit 超过 16 个字符")
                else -> unit = trimmed
            }
        }

        val defaultQuantity = parseOptionalDecimal(
            obj["defaultQuantity"], "defaultQuantity", loc, ctx, QUANTITY_MIN, QUANTITY_MAX, QUANTITY_RANGE_TEXT,
        )
        val disabled = optBool(obj, "disabled", loc, ctx, default = false)
        return BackupDrug(id = id, name = name ?: "", unit = unit, defaultQuantity = defaultQuantity, disabled = disabled)
    }

    private fun parseCombo(
        el: JsonElement,
        index: Int,
        formLoc: String,
        ctx: Ctx,
        comboNames: MutableSet<String>,
        drugIds: Set<String>,
        drugNameById: Map<String, String>,
    ): BackupCombo? {
        val fallback = "$formLoc 的第 ${index + 1} 个快捷组合"
        val obj = el as? JsonObject ?: run { ctx.add("$fallback 必须为对象"); return null }
        val id = parseId(obj, fallback, ctx) ?: return null

        val nameRaw = reqString(obj, "name", fallback, ctx)
        val name = parseName(nameRaw, "name", fallback, ctx)
        if (name != null && !comboNames.add(Naming.normalizeNameKey(name))) {
            ctx.add("$formLoc 的快捷组合名称『$name』重复：同一表单内快捷组合名称必须唯一（英文不区分大小写）")
        }
        val loc = if (name != null) "$formLoc 的快捷组合『$name』" else fallback
        checkInapplicable(obj, COMBO_FIELDS, loc, ctx)

        val items = ArrayList<BackupComboItem>()
        when (val itemsEl = obj["items"]) {
            null -> ctx.add("$loc 缺少 items 数组")
            !is JsonArray -> ctx.add("$loc 的 items 必须为数组")
            else -> {
                if (itemsEl.size !in 1..30) {
                    ctx.add("$loc 的 items 数量必须为 1–30 个（当前 ${itemsEl.size} 个）")
                }
                val seenDrugs = HashSet<String>()
                itemsEl.forEachIndexed { i, ie ->
                    parseComboItem(ie, i, loc, ctx, drugIds, drugNameById, seenDrugs)?.let { items.add(it) }
                }
            }
        }
        return BackupCombo(id = id, name = name ?: "", items = items)
    }

    private fun parseComboItem(
        el: JsonElement,
        index: Int,
        comboLoc: String,
        ctx: Ctx,
        drugIds: Set<String>,
        drugNameById: Map<String, String>,
        seenDrugs: MutableSet<String>,
    ): BackupComboItem? {
        val loc = "$comboLoc 的第 ${index + 1} 项"
        val obj = el as? JsonObject ?: run { ctx.add("$loc 必须为对象"); return null }
        checkInapplicable(obj, COMBO_ITEM_FIELDS, loc, ctx)

        val drugIdRaw = reqString(obj, "drugId", loc, ctx)
        var drugId: String? = null
        if (drugIdRaw != null) {
            when {
                drugIdRaw.isEmpty() -> ctx.add("$loc 的 drugId 不能为空")
                drugIdRaw !in drugIds -> ctx.add("$loc 引用了不存在的药品（drugId=『$drugIdRaw』）")
                else -> {
                    drugId = drugIdRaw
                    val drugName = drugNameById[drugIdRaw]?.ifEmpty { drugIdRaw } ?: drugIdRaw
                    if (!seenDrugs.add(drugIdRaw)) {
                        ctx.add("$loc 的药品『$drugName』重复：同一组合内同一药品只能出现一次")
                    }
                }
            }
        }

        val qEl = obj["quantity"]
        val quantity: Double? = when {
            qEl == null -> {
                ctx.add("$loc 缺少 quantity 字段")
                null
            }
            qEl is JsonNull -> {
                ctx.add("$loc 的 quantity 不能为空")
                null
            }
            else -> parseOptionalDecimal(qEl, "quantity", loc, ctx, QUANTITY_MIN, QUANTITY_MAX, QUANTITY_RANGE_TEXT)
        }
        if (drugId == null || quantity == null) return null
        return BackupComboItem(drugId = drugId, quantity = quantity)
    }

    // ------------------------------------------------------------------ record

    private fun parseRecord(
        el: JsonElement,
        index: Int,
        ctx: Ctx,
        formsById: Map<String, BackupForm>,
    ): BackupRecord? {
        val fallback = "第 ${index + 1} 条记录"
        val obj = el as? JsonObject ?: run { ctx.add("$fallback 必须为对象"); return null }
        val id = parseId(obj, fallback, ctx) ?: return null
        val loc = "记录『$id』"
        checkInapplicable(obj, RECORD_FIELDS, loc, ctx)

        val formIdRaw = reqString(obj, "formId", loc, ctx)
        var formId: String? = null
        if (formIdRaw != null) {
            when {
                formIdRaw.isEmpty() -> ctx.add("$loc 的 formId 不能为空")
                formIdRaw !in formsById -> ctx.add("$loc 引用了不存在的表单（formId=『$formIdRaw』）")
                else -> formId = formIdRaw
            }
        }

        val createdAt = parseTimestampField(obj, "createdAt", loc, ctx)
        val updatedAt = parseTimestampField(obj, "updatedAt", loc, ctx)
        if (createdAt != null && updatedAt != null && updatedAt < createdAt) {
            ctx.add("$loc 的 updatedAt 不得早于 createdAt")
        }

        val values = LinkedHashMap<String, FieldValue>()
        when (val valuesEl = obj["values"]) {
            null -> ctx.add("$loc 缺少 values 字段")
            !is JsonObject -> ctx.add("$loc 的 values 必须为项目 ID 到值的对象")
            else -> {
                val form = formId?.let { formsById[it] }
                if (form != null) parseValues(valuesEl, loc, form, ctx, values)
            }
        }

        return BackupRecord(
            id = id,
            formId = formId ?: "",
            createdAt = createdAt ?: 0L,
            updatedAt = updatedAt ?: createdAt ?: 0L,
            values = values,
        )
    }

    private fun parseValues(
        valuesObj: JsonObject,
        recordLoc: String,
        form: BackupForm,
        ctx: Ctx,
        out: MutableMap<String, FieldValue>,
    ) {
        val keysById = form.keys.associateBy { it.id }
        val drugsById = form.drugs.associateBy { it.id }
        for ((keyId, valueEl) in valuesObj) {
            val key = keysById[keyId]
            if (key == null) {
                ctx.add("$recordLoc 的 values 包含不属于表单『${form.name}』的项目『$keyId』（记录不得含组合引用或未知项目）")
                continue
            }
            val keyName = key.name.ifEmpty { keyId }
            val keyLoc = "$recordLoc 的项目『$keyName』"
            if (valueEl is JsonNull) {
                ctx.add("$keyLoc 的值不能为 null（未填写的值应省略该项目）")
                continue
            }
            when (key.type) {
                KeyTypes.NUMBER -> {
                    val raw = valueEl.numberLiteral()
                    if (raw == null) {
                        ctx.add("$keyLoc 的值必须为数字")
                        continue
                    }
                    val bd = runCatching { BigDecimal(raw).stripTrailingZeros() }.getOrNull()
                    if (bd == null || bd.scale() > 2 || bd < GLOBAL_MIN || bd > GLOBAL_MAX) {
                        ctx.add("$keyLoc 的数字值必须为 $NUMBER_RANGE_TEXT 之间、最多 2 位小数的数字")
                    } else {
                        out[keyId] = FieldValue.Num(bd.toDouble())
                    }
                }
                KeyTypes.TEXT -> {
                    val s = valueEl.stringLiteral()
                    if (s == null) {
                        ctx.add("$keyLoc 的值必须为文本字符串")
                        continue
                    }
                    // 空字符串视为未填写并省略；非空文本原样保留（不校验当前长度上限）。
                    if (s.isNotEmpty()) out[keyId] = FieldValue.Text(s)
                }
                KeyTypes.DATETIME -> {
                    val s = valueEl.stringLiteral()
                    if (s == null) {
                        ctx.add("$keyLoc 的值必须为带时区偏移的 ISO 8601 时间字符串")
                        continue
                    }
                    if (s.isEmpty()) continue
                    if (parseIsoStrict(s) == null) {
                        ctx.add("$keyLoc 的日期时间值不是合法的 ISO 8601 时间（需带时区偏移）")
                        continue
                    }
                    out[keyId] = FieldValue.DateTime(s)
                }
                KeyTypes.SINGLE_SELECT -> {
                    val s = valueEl.stringLiteral()
                    if (s == null) {
                        ctx.add("$keyLoc 的值必须为选项 ID 字符串")
                        continue
                    }
                    if (s.isEmpty()) continue
                    if (key.options.none { it.id == s }) {
                        ctx.add("$keyLoc 的单选值引用了不属于该项目的选项（optionId=『$s』）")
                        continue
                    }
                    out[keyId] = FieldValue.Single(s)
                }
                KeyTypes.MULTI_SELECT -> {
                    if (valueEl !is JsonArray) {
                        ctx.add("$keyLoc 的值必须为选项 ID 数组")
                        continue
                    }
                    if (valueEl.isEmpty()) continue
                    val optionIds = key.options.map { it.id }.toSet()
                    val chosen = LinkedHashSet<String>()
                    var ok = true
                    valueEl.forEachIndexed { i, e ->
                        val s = e.stringLiteral()
                        if (s == null) {
                            ctx.add("$keyLoc 的多选第 ${i + 1} 项必须为选项 ID 字符串")
                            ok = false
                            return@forEachIndexed
                        }
                        if (s.isEmpty() || s !in optionIds) {
                            ctx.add("$keyLoc 的选项 ID『$s』不属于该项目")
                            ok = false
                            return@forEachIndexed
                        }
                        if (!chosen.add(s)) {
                            ctx.add("$keyLoc 的选项 ID『$s』重复")
                            ok = false
                        }
                    }
                    if (ok) {
                        // 导入后按选项原顺序规整。
                        val ordered = key.options.map { it.id }.filter { it in chosen }
                        if (ordered.isNotEmpty()) out[keyId] = FieldValue.Multi(ordered)
                    }
                }
                KeyTypes.DRUG_ITEMS -> {
                    if (valueEl !is JsonArray) {
                        ctx.add("$keyLoc 的值必须为药品行数组")
                        continue
                    }
                    if (valueEl.isEmpty()) continue
                    if (valueEl.size > 30) {
                        ctx.add("$keyLoc 的药品行超过上限：单条记录最多 30 行（当前 ${valueEl.size} 行）")
                        continue
                    }
                    val seen = HashSet<String>()
                    val items = ArrayList<DrugItemValue>()
                    var ok = true
                    valueEl.forEachIndexed { i, e ->
                        val itemLoc = "$keyLoc 的第 ${i + 1} 行"
                        val o = e as? JsonObject
                        if (o == null) {
                            ctx.add("$itemLoc 必须为药品行对象")
                            ok = false
                            return@forEachIndexed
                        }
                        checkInapplicable(o, DRUG_ITEM_FIELDS, itemLoc, ctx)

                        var drugId: String? = null
                        var drugIdOk = false
                        if (!o.containsKey("drugId")) {
                            ctx.add("$itemLoc 缺少 drugId 字段")
                            ok = false
                        } else {
                            val rawId = o["drugId"].stringLiteral()
                            when {
                                rawId == null -> {
                                    ctx.add("$itemLoc 的 drugId 必须为字符串")
                                    ok = false
                                }
                                rawId.isEmpty() -> {
                                    ctx.add("$itemLoc 的 drugId 不能为空")
                                    ok = false
                                }
                                rawId !in drugsById -> {
                                    ctx.add("$itemLoc 引用了本表单药品字典中不存在的药品（drugId=『$rawId』）")
                                    ok = false
                                }
                                else -> {
                                    drugId = rawId
                                    val drugName = drugsById.getValue(rawId).name.ifEmpty { rawId }
                                    if (!seen.add(rawId)) {
                                        ctx.add("$itemLoc 的药品『$drugName』重复：同一记录内同一药品只能出现一行")
                                        ok = false
                                    } else {
                                        drugIdOk = true
                                    }
                                }
                            }
                        }

                        val qEl = o["quantity"]
                        val quantity: Double? = when {
                            qEl == null -> {
                                ctx.add("$itemLoc 缺少 quantity 字段")
                                ok = false
                                null
                            }
                            qEl is JsonNull -> {
                                ctx.add("$itemLoc 的 quantity 不能为空")
                                ok = false
                                null
                            }
                            else -> parseOptionalDecimal(
                                qEl, "quantity", itemLoc, ctx, QUANTITY_MIN, QUANTITY_MAX, QUANTITY_RANGE_TEXT,
                            )
                        }
                        if (quantity == null) ok = false

                        // drugName / unit 为导出展示值，可缺省/忽略；若出现须为字符串（显式 null 视为未提供）。
                        for (field in listOf("drugName", "unit")) {
                            val x = o[field]
                            if (x != null && x !is JsonNull && x.stringLiteral() == null) {
                                ctx.add("$itemLoc 的 $field 必须为字符串")
                                ok = false
                            }
                        }

                        if (drugIdOk && drugId != null && quantity != null) {
                            items.add(DrugItemValue(drugId = drugId, quantity = quantity))
                        }
                    }
                    if (ok && items.size == valueEl.size && items.isNotEmpty()) {
                        out[keyId] = FieldValue.Drugs(items)
                    }
                }
                else -> Unit // 项目类型非法时已报错，跳过值校验，避免错误级联。
            }
        }
    }

    // ------------------------------------------------------------------ reminder

    private fun parseReminder(
        el: JsonElement,
        index: Int,
        ctx: Ctx,
        formsById: Map<String, BackupForm>,
        reminderNames: MutableSet<String>,
    ): BackupReminder? {
        val fallback = "提醒#${index + 1}"
        val obj = el as? JsonObject ?: run { ctx.add("$fallback 必须为对象"); return null }
        val id = parseId(obj, fallback, ctx) ?: return null

        val nameRaw = reqString(obj, "name", fallback, ctx)
        val name = parseName(nameRaw, "name", fallback, ctx)
        if (name != null && !reminderNames.add(Naming.normalizeNameKey(name))) {
            ctx.add("提醒名称『$name』重复：同一备份内提醒名称必须唯一（去首尾空格、英文不区分大小写）")
        }
        val loc = if (name != null) "提醒『$name』" else fallback
        checkInapplicable(obj, REMINDER_FIELDS, loc, ctx)

        var formId: String? = null
        when {
            !obj.containsKey("formId") -> ctx.add("$loc 缺少 formId 字段（未关联表单时应为 null）")
            else -> {
                val e = obj["formId"]
                if (e !is JsonNull) {
                    val s = e.stringLiteral()
                    when {
                        s == null -> ctx.add("$loc 的 formId 必须为字符串或 null")
                        s.isEmpty() -> ctx.add("$loc 的 formId 不能为空字符串（未关联表单时应为 null）")
                        s !in formsById -> ctx.add("$loc 关联了不存在的表单（formId=『$s』）")
                        else -> formId = s
                    }
                }
            }
        }

        val times = ArrayList<String>()
        when (val timesEl = obj["times"]) {
            null -> ctx.add("$loc 缺少 times 数组")
            !is JsonArray -> ctx.add("$loc 的 times 必须为数组")
            else -> {
                if (timesEl.size !in 1..6) {
                    ctx.add("$loc 的 times 数量必须为 1–6 个（当前 ${timesEl.size} 个）")
                }
                val seen = HashSet<String>()
                timesEl.forEachIndexed { i, e ->
                    val s = e.stringLiteral()
                    if (s == null || !HH_MM.matches(s)) {
                        val shown = if (s != null) "（『$s』）" else ""
                        ctx.add("$loc 的 times 第 ${i + 1} 项不是合法的 HH:mm 时间$shown")
                        return@forEachIndexed
                    }
                    if (!seen.add(s)) {
                        ctx.add("$loc 的 times 中时间『$s』重复")
                        return@forEachIndexed
                    }
                    times.add(s)
                }
            }
        }

        val weekdays = ArrayList<Int>()
        when (val wdEl = obj["weekdays"]) {
            null -> ctx.add("$loc 缺少 weekdays 数组")
            !is JsonArray -> ctx.add("$loc 的 weekdays 必须为数组")
            else -> {
                if (wdEl.isEmpty()) ctx.add("$loc 的 weekdays 不能为空（至少选择一天）")
                val seen = HashSet<Int>()
                wdEl.forEachIndexed { i, e ->
                    val v = parseIntLiteral(e)
                    if (v == null || v !in 1..7) {
                        ctx.add("$loc 的 weekdays 第 ${i + 1} 项必须为 1–7 的整数")
                        return@forEachIndexed
                    }
                    if (!seen.add(v)) {
                        ctx.add("$loc 的 weekdays 中『$v』重复")
                        return@forEachIndexed
                    }
                    weekdays.add(v)
                }
            }
        }

        val enabled = reqBool(obj, "enabled", loc, ctx) ?: false
        val createdAt = parseTimestampField(obj, "createdAt", loc, ctx)
        val updatedAt = parseTimestampField(obj, "updatedAt", loc, ctx)
        if (createdAt != null && updatedAt != null && updatedAt < createdAt) {
            ctx.add("$loc 的 updatedAt 不得早于 createdAt")
        }

        return BackupReminder(
            id = id,
            name = name ?: "",
            formId = formId,
            times = times,
            weekdays = weekdays,
            enabled = enabled,
            createdAt = createdAt ?: 0L,
            updatedAt = updatedAt ?: createdAt ?: 0L,
        )
    }

    // ------------------------------------------------------------------ shared helpers

    private class Ctx {
        val errors = ArrayList<String>()
        val ids = HashSet<String>()

        fun add(message: String) {
            if (errors.size < MAX_ERRORS) errors.add(message)
        }
    }

    private fun parseId(obj: JsonObject, fallbackLoc: String, ctx: Ctx): String? {
        if (!obj.containsKey("id")) {
            ctx.add("$fallbackLoc 缺少 id 字段")
            return null
        }
        val raw = obj["id"].stringLiteral()
        if (raw == null) {
            ctx.add("$fallbackLoc 的 id 必须为非空字符串")
            return null
        }
        if (raw.isEmpty()) {
            ctx.add("$fallbackLoc 的 id 不能为空")
            return null
        }
        if (!ctx.ids.add(raw)) {
            ctx.add("ID 重复：『$raw』（$fallbackLoc）；同一备份内所有实体的 ID 必须全局唯一")
        }
        return raw
    }

    private fun parseName(raw: String?, what: String, loc: String, ctx: Ctx, maxLen: Int = 20): String? {
        if (raw == null) return null
        if (Naming.hasControlChars(raw)) {
            ctx.add("$loc 的 $what 不能包含换行或控制字符")
            return null
        }
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            ctx.add("$loc 的 $what 不能为空")
            return null
        }
        if (trimmed.length > maxLen) {
            ctx.add("$loc 的 $what 超过 $maxLen 个字符")
            return null
        }
        return trimmed
    }

    private fun reqString(obj: JsonObject, field: String, loc: String, ctx: Ctx): String? {
        if (!obj.containsKey(field)) {
            ctx.add("$loc 缺少 $field 字段")
            return null
        }
        val s = obj[field].stringLiteral()
        if (s == null) {
            ctx.add("$loc 的 $field 必须为字符串")
            return null
        }
        return s
    }

    private fun optString(obj: JsonObject, field: String, loc: String, ctx: Ctx): String? {
        if (!obj.containsKey(field)) return null
        val el = obj[field]
        if (el is JsonNull) return null
        val s = el.stringLiteral()
        if (s == null) {
            ctx.add("$loc 的 $field 必须为字符串")
            return null
        }
        return s
    }

    private fun reqBool(obj: JsonObject, field: String, loc: String, ctx: Ctx): Boolean? {
        if (!obj.containsKey(field)) {
            ctx.add("$loc 缺少 $field 字段")
            return null
        }
        val b = obj[field].boolLiteral()
        if (b == null) {
            ctx.add("$loc 的 $field 必须为布尔值")
            return null
        }
        return b
    }

    private fun optBool(obj: JsonObject, field: String, loc: String, ctx: Ctx, default: Boolean): Boolean {
        if (!obj.containsKey(field)) return default
        val el = obj[field]
        if (el is JsonNull) return default
        val b = el.boolLiteral()
        if (b == null) {
            ctx.add("$loc 的 $field 必须为布尔值")
            return default
        }
        return b
    }

    private fun parseTimestampField(obj: JsonObject, field: String, loc: String, ctx: Ctx): Long? {
        val raw = reqString(obj, field, loc, ctx) ?: return null
        val ms = parseIsoStrict(raw)
        if (ms == null) {
            ctx.add("$loc 的 $field 不是合法的 ISO 8601 时间（需带时区偏移，如 2026-12-26T08:30:00+08:00）")
            return null
        }
        return ms
    }

    /**
     * 可选数字字段：必须为 JSON number，有限、最多 2 位小数、落在 [min]..[max]。
     * 缺失、显式 null 或空值返回 null（是否必填由调用方决定）；类型/范围错误记录错误并返回 null。
     */
    private fun parseOptionalDecimal(
        el: JsonElement?,
        field: String,
        loc: String,
        ctx: Ctx,
        min: BigDecimal,
        max: BigDecimal,
        rangeText: String,
    ): Double? {
        if (el == null || el is JsonNull) return null
        val raw = el.numberLiteral()
        if (raw == null) {
            ctx.add("$loc 的 $field 必须为数字")
            return null
        }
        val bd = runCatching { BigDecimal(raw).stripTrailingZeros() }.getOrNull()
        if (bd == null || bd.scale() > 2 || bd < min || bd > max) {
            ctx.add("$loc 的 $field 必须为 $rangeText 之间、最多 2 位小数的数字")
            return null
        }
        return bd.toDouble()
    }

    private fun parseIntLiteral(el: JsonElement): Int? {
        val raw = el.numberLiteral() ?: return null
        // 整数类型字段仅接受整数字面量（1.0 / 1e0 按非整数处理）。
        if (!INTEGER_LITERAL.matches(raw)) return null
        val bd = runCatching { BigDecimal(raw) }.getOrNull() ?: return null
        return runCatching { bd.intValueExact() }.getOrNull()
    }

    /**
     * 已知但不适用于当前对象的字段若为「非空值」则拒绝：
     * null、false、空字符串、空数组、空对象视为空；true、非空字符串、任何数字、非空数组/对象视为非空。
     * 未知字段不在此处理（忽略）。
     */
    private fun checkInapplicable(
        obj: JsonObject,
        allowed: Set<String>,
        loc: String,
        ctx: Ctx,
        skip: Set<String> = emptySet(),
    ) {
        for ((key, value) in obj) {
            if (key !in allowed && key !in skip && key in KNOWN_FIELDS && isNonEmptyValue(value)) {
                ctx.add("$loc 的字段 $key 不适用于当前对象（应为空或省略）")
            }
        }
    }

    // ------------------------------------------------------------------ JSON literal helpers

    private fun JsonElement?.stringLiteral(): String? {
        val p = this as? JsonPrimitive ?: return null
        if (p is JsonNull || !p.isString) return null
        return p.content
    }

    private fun JsonElement?.numberLiteral(): String? {
        val p = this as? JsonPrimitive ?: return null
        if (p is JsonNull || p.isString) return null
        // 仅接受 JSON number 字面量；布尔值等非字符串 primitive 不是数字。
        return p.content.takeIf { JSON_NUMBER.matches(it) }
    }

    private fun JsonElement?.boolLiteral(): Boolean? {
        val p = this as? JsonPrimitive ?: return null
        if (p is JsonNull || p.isString) return null
        return when (p.content) {
            "true" -> true
            "false" -> false
            else -> null
        }
    }

    private fun isNonEmptyValue(el: JsonElement): Boolean = when (el) {
        is JsonNull -> false
        is JsonPrimitive -> if (el.isString) el.content.isNotEmpty() else el.content != "false"
        is JsonArray -> el.isNotEmpty()
        is JsonObject -> el.isNotEmpty()
    }
}
