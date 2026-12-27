package com.healthmanager.app.backup

import com.healthmanager.app.domain.ExtensionField
import com.healthmanager.app.domain.ExtensionItem
import com.healthmanager.app.domain.ExtensionKinds
import com.healthmanager.app.domain.ExtensionLimits
import com.healthmanager.app.domain.ExtensionOption
import com.healthmanager.app.domain.DrugItemValue
import com.healthmanager.app.domain.ExtensionRowValue
import com.healthmanager.app.domain.FieldValue
import com.healthmanager.app.domain.FormIcons
import com.healthmanager.app.domain.KeyTypes
import com.healthmanager.app.domain.Naming
import com.healthmanager.app.domain.OptionManagement
import com.healthmanager.app.domain.PresetTypes
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.math.BigDecimal

/**
 * JSON 备份 v2 解析与静态校验（PRD v1.3 第 11 章 / 附录 B、C）。
 *
 * 覆盖 11.6.5「静态必校」：
 * - 结构/类型/必填字段；ID 唯一性作用域（全局：表单/项目/顶层选项/项目字典条目/记录/提醒/药品/组合/扩展类型；
 *   容器内：类型库与项目快照的字段/子选项；引用：记录值仅引用所属项目的选项/字典条目/快照字段）；
 * - 名称/标签长度与唯一性（英文不区分大小写）、保留名；字典字段 ≤1；子选项 1–20；类型 ≤50；
 *   项目选项 0–200；项目字典条目 0–200；数字单位/范围；`addMode` 枚举与适用性；记录值类型；引用完整；
 *   数字全局范围与最多 2 位小数；日期时间 ISO 8601 带偏移；多选非空不重复并规整；
 *   药品行规则；扩展行结构/行数/固定行/`itemId` 与 `itemName` 互斥与引用/子字段值；
 *   空行忽略与空值省略；每表单最多 1 个药品明细项目；含记录表单至少 1 个非记录时间项目；
 *   `timeProjectId` 为日期时间基础项目且必填；无药品明细项目时 drugs/combos 为空。
 * - v1/v2 字段混用拒绝（v2 出现 keys/timeKeyId）；未知字段忽略；已知但不适用于当前对象/类型的非空值拒绝；
 *   显式 null 的可选字段视为未提供（但记录值/扩展行 values 不得为 null）。
 *
 * **不追溯动态规则**（11.6.5「动态不追溯」）：当前必填缺失、扩展必填行/必填字段缺失、字段 min/max、
 * 文本当前长度上限、记录时间项目是否晚于当前、`addMode` 是否允许已有临时值、已停用选项/条目引用、
 * 当前必填项目是否至少一行、记录是否至少有一个非记录时间项目值——均不校验。
 *
 * 错误信息带定位（表单/项目/行/字段/记录）并以中文「；」连接，通过 [BackupException] 抛出；
 * 校验失败时不写入任何数据。
 */
internal object BackupV2Validator {
    private const val MAX_ERRORS = 16

    private val ROOT_FIELDS = setOf(
        "format", "formatVersion", "scope", "includesData", "exportedAt", "appVersion",
        "extensionTypes", "forms", "records", "reminders",
    )
    private val FORM_FIELDS = setOf(
        "id", "name", "icon", "presetType", "timeProjectId", "createdAt", "updatedAt", "projects", "drugs", "combos",
    )
    private val PROJECT_FIELDS = setOf(
        "id", "name", "type", "required", "hint", "unit", "multiline", "min", "max", "options", "addMode", "extension",
    )
    private val TYPE_FIELDS = setOf("id", "name", "version", "variableRows", "fields", "createdAt", "updatedAt")
    private val EXTENSION_FIELDS = setOf("typeId", "typeName", "typeVersion", "variableRows", "fields", "items", "addMode")
    private val FIELD_FIELDS = setOf("id", "label", "kind", "required", "unit", "min", "max", "multiline", "options")
    private val CHILD_OPTION_FIELDS = setOf("id", "label")
    private val ITEM_FIELDS = setOf("id", "name", "disabled")
    private val OPTION_FIELDS = setOf("id", "label", "disabled")
    private val DRUG_FIELDS = setOf("id", "name", "unit", "defaultQuantity", "disabled")
    private val COMBO_FIELDS = setOf("id", "name", "items")
    private val COMBO_ITEM_FIELDS = setOf("drugId", "quantity")
    private val RECORD_FIELDS = setOf("id", "formId", "createdAt", "updatedAt", "values")
    private val DRUG_ITEM_FIELDS = setOf("drugId", "quantity", "drugName", "unit")
    private val EXT_ROW_FIELDS = setOf("itemId", "itemName", "values")
    private val TEMP_FIELDS = setOf("label")
    private val REMINDER_FIELDS = setOf(
        "id", "name", "formId", "times", "weekdays", "enabled", "createdAt", "updatedAt",
    )

    /** v1 旧字段：formatVersion=2 出现即按混用拒绝（不参与通用不适用字段检查）。 */
    private val V1_ONLY_FIELDS = setOf("keys", "timeKeyId")

    /**
     * 已知字段名并集：未知字段忽略；已知字段出现在不适用对象/类型上且为非空值时拒绝。
     * `comboId` 为明确不写入备份的保留字段；`keys`/`timeKeyId` 为 v1 旧字段（在 v2 中按混用拒绝）。
     */
    private val KNOWN_FIELDS: Set<String> =
        ROOT_FIELDS + FORM_FIELDS + PROJECT_FIELDS + TYPE_FIELDS + EXTENSION_FIELDS + FIELD_FIELDS +
            CHILD_OPTION_FIELDS + ITEM_FIELDS + OPTION_FIELDS + DRUG_FIELDS + COMBO_FIELDS + COMBO_ITEM_FIELDS +
            RECORD_FIELDS + DRUG_ITEM_FIELDS + EXT_ROW_FIELDS + TEMP_FIELDS + REMINDER_FIELDS +
            setOf("comboId", "keys", "timeKeyId")

    private val RESERVED_TYPE_NAMES_LOWER: Set<String> = ExtensionLimits.RESERVED_TYPE_NAMES.map { it.lowercase() }.toSet()

    private val HH_MM = Regex("""^([01]\d|2[0-3]):[0-5]\d$""")
    private val JSON_NUMBER = Regex("""-?(0|[1-9]\d*)(\.\d+)?([eE][+-]?\d+)?""")
    private val INTEGER_LITERAL = Regex("""-?(0|[1-9]\d*)""")

    // ------------------------------------------------------------------ root

    /** 校验已解析的 v2 顶层对象（format/formatVersion 已由 [BackupValidator] 校验）。 */
    fun validateRoot(root: JsonObject): BackupData {
        val rootCtx = Ctx()
        validateRootFields(root, rootCtx)
        if (rootCtx.errors.isNotEmpty()) throw BackupException(rootCtx.errors.joinToString("；"))

        val scope = root["scope"].stringLiteral()!!
        val includesData = root["includesData"]!!.boolLiteral()!!
        val exportedAt = root["exportedAt"].stringLiteral()!!
        val appVersion = root["appVersion"].stringLiteral()!!
        val extensionTypesArr = root["extensionTypes"] as JsonArray
        val formsArr = root["forms"] as JsonArray
        val recordsArr = root["records"] as JsonArray
        val remindersArr = root["reminders"] as JsonArray

        val ctx = Ctx()
        val extensionTypes = ArrayList<BackupExtensionType>()
        val typeNames = HashSet<String>()
        extensionTypesArr.forEachIndexed { index, el ->
            parseType(el, index, ctx, typeNames)?.let { extensionTypes.add(it) }
        }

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

        // 含记录的表单必须至少有 1 个非记录时间项目（扩展项目计入非记录时间项目）。
        val formIdsWithRecords = records.mapNotNull { r -> r.formId.takeIf { it in formsById } }.toSet()
        for (form in forms) {
            if (form.id !in formIdsWithRecords) continue
            val hasNonTimeProject = form.keys.any { it.id != form.timeKeyId }
            if (!hasNonTimeProject) {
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
            extensionTypes = extensionTypes,
            formatVersion = BACKUP_FORMAT_VERSION,
        )
    }

    /** 顶层必填/类型/范围约束（11.2 / 11.7.2 / 11.9）。 */
    private fun validateRootFields(root: JsonObject, ctx: Ctx) {
        // v1/v2 混用（顶层）：formatVersion=2 不得出现 keys/timeKeyId。
        if (root.containsKey("keys")) {
            ctx.add("备份文件格式错误：formatVersion 2 应使用 projects 字段，不能包含 v1 的 keys 字段")
        }
        if (root.containsKey("timeKeyId")) {
            ctx.add("备份文件格式错误：formatVersion 2 应使用 timeProjectId 字段，不能包含 v1 的 timeKeyId 字段")
        }
        // 顶层已知字段误用（非空值）拒绝；未知字段忽略。
        for ((key, value) in root) {
            if (key !in ROOT_FIELDS && key !in V1_ONLY_FIELDS && key in KNOWN_FIELDS && isNonEmptyValue(value)) {
                ctx.add("备份顶层的字段 $key 不适用于当前对象（应为空或省略）")
            }
        }

        var scope: String? = null
        when {
            !root.containsKey("scope") -> ctx.add("备份文件不完整：缺少 scope 字段")
            else -> {
                val s = root["scope"].stringLiteral()
                when {
                    s == null -> ctx.add("备份文件的 scope 必须为字符串（all 或 form）")
                    s == SCOPE_ALL || s == SCOPE_FORM -> scope = s
                    else -> ctx.add("备份文件的 scope 非法（必须为 all 或 form）")
                }
            }
        }

        var includesData: Boolean? = null
        when {
            !root.containsKey("includesData") -> ctx.add("备份文件不完整：缺少 includesData 字段")
            else -> {
                val b = root["includesData"].boolLiteral()
                if (b == null) ctx.add("备份文件的 includesData 必须为布尔值") else includesData = b
            }
        }

        var exportedAt: String? = null
        when {
            !root.containsKey("exportedAt") -> ctx.add("备份文件不完整：缺少 exportedAt 字段")
            else -> {
                val s = root["exportedAt"].stringLiteral()
                when {
                    s == null -> ctx.add("备份文件的 exportedAt 必须为 ISO 8601 时间字符串")
                    parseIsoStrict(s) == null -> ctx.add("备份文件的 exportedAt 不是合法的 ISO 8601 时间（需带时区偏移）")
                    else -> exportedAt = s
                }
            }
        }

        var appVersion: String? = null
        when {
            !root.containsKey("appVersion") -> ctx.add("备份文件不完整：缺少 appVersion 字段")
            else -> {
                val s = root["appVersion"].stringLiteral()
                if (s == null || s.isBlank()) ctx.add("备份文件的 appVersion 必须为非空字符串") else appVersion = s
            }
        }

        var extensionTypesArr: JsonArray? = null
        when (val e = root["extensionTypes"]) {
            null -> ctx.add("备份文件不完整：缺少 extensionTypes 数组")
            !is JsonArray -> ctx.add("备份文件的 extensionTypes 必须为数组")
            else -> extensionTypesArr = e
        }
        var formsArr: JsonArray? = null
        when (val e = root["forms"]) {
            null -> ctx.add("备份文件不完整：缺少 forms 数组")
            !is JsonArray -> ctx.add("备份文件的 forms 必须为数组")
            else -> formsArr = e
        }
        var recordsArr: JsonArray? = null
        when (val e = root["records"]) {
            null -> ctx.add("备份文件不完整：缺少 records 数组")
            !is JsonArray -> ctx.add("备份文件的 records 必须为数组")
            else -> recordsArr = e
        }
        var remindersArr: JsonArray? = null
        when (val e = root["reminders"]) {
            null -> ctx.add("备份文件不完整：缺少 reminders 数组")
            !is JsonArray -> ctx.add("备份文件的 reminders 必须为数组")
            else -> remindersArr = e
        }

        // 范围约束（11.2 / 11.7.2 / 11.9）。
        if (scope == SCOPE_ALL && includesData == false) {
            ctx.add("完整备份（scope=all）的 includesData 必须为 true")
        }
        if (includesData == false && recordsArr != null && recordsArr.isNotEmpty()) {
            ctx.add("includesData=false 的备份不得包含记录")
        }
        if (scope == SCOPE_FORM) {
            if (formsArr != null && formsArr.size != 1) {
                ctx.add("单表单备份（scope=form）必须恰好包含 1 个表单（当前 ${formsArr.size} 个）")
            }
            if (remindersArr != null && remindersArr.isNotEmpty()) {
                ctx.add("单表单备份（scope=form）的 reminders 必须为空数组")
            }
            if (extensionTypesArr != null && extensionTypesArr.isNotEmpty()) {
                ctx.add("单表单备份不得包含扩展类型库（extensionTypes 必须为空数组）")
            }
        }
        if (scope == SCOPE_ALL && extensionTypesArr != null && extensionTypesArr.size > ExtensionLimits.MAX_TYPES) {
            ctx.add("扩展类型数量超过上限：最多 ${ExtensionLimits.MAX_TYPES} 个（当前 ${extensionTypesArr.size} 个）")
        }
    }

    // ------------------------------------------------------------------ extension type library

    private fun parseType(
        el: JsonElement,
        index: Int,
        ctx: Ctx,
        typeNames: MutableSet<String>,
    ): BackupExtensionType? {
        val fallback = "扩展类型#${index + 1}"
        val obj = el as? JsonObject ?: run { ctx.add("$fallback 必须为对象"); return null }
        val id = parseGlobalId(obj, fallback, ctx) ?: return null

        var name: String? = null
        val nameRaw = reqString(obj, "name", fallback, ctx)
        if (nameRaw != null) {
            val trimmed = nameRaw.trim()
            when {
                Naming.hasControlChars(nameRaw) -> ctx.add("$fallback 的扩展类型名称不能包含换行或控制字符")
                trimmed.isEmpty() -> ctx.add("$fallback 的扩展类型名称不能为空")
                trimmed.length > ExtensionLimits.MAX_LABEL ->
                    ctx.add("$fallback 的扩展类型名称超过 ${ExtensionLimits.MAX_LABEL} 个字符")
                trimmed.lowercase() in RESERVED_TYPE_NAMES_LOWER ->
                    ctx.add("扩展类型名称『$trimmed』为保留名（药品明细、数字、文本、日期时间、单选、多选），请换一个名称")
                !typeNames.add(Naming.normalizeNameKey(trimmed)) ->
                    ctx.add("扩展类型名称『$trimmed』重复：类型库内名称必须唯一（英文不区分大小写）")
                else -> name = trimmed
            }
        }
        val loc = if (name != null) "扩展类型『$name』" else fallback
        checkInapplicable(obj, TYPE_FIELDS, loc, ctx)

        val version = reqPositiveInt(obj, "version", loc, ctx, "版本号")
        val variableRows = reqVariableRows(obj, loc, ctx) ?: false
        val fields = parseFields(obj, FieldOwner(loc), ctx)
        val createdAt = parseTimestampField(obj, "createdAt", loc, ctx)
        val updatedAt = parseTimestampField(obj, "updatedAt", loc, ctx)
        if (createdAt != null && updatedAt != null && updatedAt < createdAt) {
            ctx.add("$loc 的 updatedAt 不得早于 createdAt")
        }
        if (name == null) return null
        return BackupExtensionType(
            id = id,
            name = name,
            version = version ?: 1,
            variableRows = variableRows,
            fields = fields,
            createdAt = createdAt ?: 0L,
            updatedAt = updatedAt ?: createdAt ?: 0L,
        )
    }

    // ------------------------------------------------------------------ fields (type & snapshot shared)

    private class FieldOwner(val label: String) {
        val fieldIds = HashSet<String>()
        val fieldLabels = HashSet<String>()
        var dictionaryCount = 0
    }

    private fun parseFields(obj: JsonObject, owner: FieldOwner, ctx: Ctx): List<ExtensionField> {
        val out = ArrayList<ExtensionField>()
        when (val fieldsEl = obj["fields"]) {
            null -> {
                ctx.add("${owner.label} 缺少 fields 数组")
                return out
            }
            !is JsonArray -> {
                ctx.add("${owner.label} 的 fields 必须为数组")
                return out
            }
            else -> {
                if (fieldsEl.size !in 1..ExtensionLimits.MAX_FIELDS) {
                    ctx.add("${owner.label} 的字段数必须为 1–${ExtensionLimits.MAX_FIELDS}（当前 ${fieldsEl.size} 个）")
                }
                fieldsEl.forEachIndexed { index, el ->
                    parseField(el, index, owner, ctx)?.let { out.add(it) }
                }
                if (owner.dictionaryCount > ExtensionLimits.MAX_DICTIONARY_FIELDS) {
                    ctx.add("${owner.label} 的字典字段超过 ${ExtensionLimits.MAX_DICTIONARY_FIELDS} 个（每个类型/快照最多 1 个）")
                }
            }
        }
        return out
    }

    private fun parseField(el: JsonElement, index: Int, owner: FieldOwner, ctx: Ctx): ExtensionField? {
        val fallback = "${owner.label} 的第 ${index + 1} 个字段"
        val obj = el as? JsonObject ?: run { ctx.add("$fallback 必须为对象"); return null }

        // id（容器内唯一）
        var id: String? = null
        if (!obj.containsKey("id")) {
            ctx.add("$fallback 缺少 id 字段")
        } else {
            val raw = obj["id"].stringLiteral()
            when {
                raw == null -> ctx.add("$fallback 的 id 必须为非空字符串")
                raw.isEmpty() -> ctx.add("$fallback 的 id 不能为空")
                !owner.fieldIds.add(raw) ->
                    ctx.add("${owner.label} 的字段 ID『$raw』重复：同一类型/快照内字段 ID 必须唯一")
                else -> id = raw
            }
        }

        // label（1–20；去首尾空格后非空；无换行/控制字符；类型/快照内唯一，英文不区分大小写）
        var label: String? = null
        val labelRaw = reqString(obj, "label", fallback, ctx)
        if (labelRaw != null) {
            val trimmed = labelRaw.trim()
            when {
                Naming.hasControlChars(labelRaw) -> ctx.add("$fallback 的字段名称不能包含换行或控制字符")
                trimmed.isEmpty() -> ctx.add("$fallback 的字段名称不能为空")
                trimmed.length > ExtensionLimits.MAX_LABEL ->
                    ctx.add("$fallback 的字段名称超过 ${ExtensionLimits.MAX_LABEL} 个字符")
                !owner.fieldLabels.add(Naming.normalizeNameKey(trimmed)) ->
                    ctx.add("${owner.label} 的字段名称『$trimmed』重复：同一类型/快照内字段名称必须唯一（英文不区分大小写）")
                else -> label = trimmed
            }
        }
        val loc = if (label != null) "${owner.label} 的字段『$label』" else fallback
        checkInapplicable(obj, FIELD_FIELDS, loc, ctx)

        val kindRaw = reqString(obj, "kind", loc, ctx)
        val kind: String? = when {
            kindRaw == null -> null
            kindRaw !in ExtensionKinds.ALL -> {
                ctx.add("$loc 的字段类型（kind）非法：『$kindRaw』（应为 dictionary/number/text/datetime/single_select/multi_select 之一）")
                null
            }
            else -> kindRaw
        }
        if (kind == ExtensionKinds.DICTIONARY) owner.dictionaryCount++
        val required = reqBool(obj, "required", loc, ctx) ?: false

        if (kind == null) return null

        var unit: String? = null
        var min: Double? = null
        var max: Double? = null
        var multiline = false
        var options: List<ExtensionOption>? = null

        when (kind) {
            ExtensionKinds.DICTIONARY -> {
                // 字典字段无 unit/min/max/multiline/options；已知但不适用的非空值拒绝。
                rejectInapplicable(obj, "unit", loc, ctx, "数字字段")
                rejectInapplicable(obj, "min", loc, ctx, "数字字段")
                rejectInapplicable(obj, "max", loc, ctx, "数字字段")
                rejectInapplicable(obj, "multiline", loc, ctx, "文本字段")
                rejectInapplicable(obj, "options", loc, ctx, "单选/多选字段")
            }
            ExtensionKinds.NUMBER -> {
                val unitEl = obj["unit"]
                if (unitEl != null && unitEl !is JsonNull) {
                    val raw = unitEl.stringLiteral()
                    when {
                        raw == null -> ctx.add("$loc 的 unit 必须为字符串")
                        Naming.hasControlChars(raw) -> ctx.add("$loc 的 unit 不能包含换行或控制字符")
                        else -> {
                            val trimmed = raw.trim()
                            if (trimmed.length > ExtensionLimits.MAX_UNIT) {
                                ctx.add("$loc 的 unit 超过 ${ExtensionLimits.MAX_UNIT} 个字符")
                            } else if (trimmed.isNotEmpty()) {
                                unit = trimmed
                            }
                        }
                    }
                }
                min = parseOptionalDecimal(obj["min"], "min", loc, ctx, GLOBAL_MIN, GLOBAL_MAX, NUMBER_RANGE_TEXT)
                max = parseOptionalDecimal(obj["max"], "max", loc, ctx, GLOBAL_MIN, GLOBAL_MAX, NUMBER_RANGE_TEXT)
                if (min != null && max != null && min > max) ctx.add("$loc 的 min 不能大于 max")
                rejectInapplicable(obj, "multiline", loc, ctx, "文本字段")
                rejectInapplicable(obj, "options", loc, ctx, "单选/多选字段")
            }
            ExtensionKinds.TEXT -> {
                val multilineEl = obj["multiline"]
                if (multilineEl != null && multilineEl !is JsonNull) {
                    val b = multilineEl.boolLiteral()
                    if (b == null) ctx.add("$loc 的 multiline 必须为布尔值") else multiline = b
                }
                rejectInapplicable(obj, "unit", loc, ctx, "数字字段")
                rejectInapplicable(obj, "min", loc, ctx, "数字字段")
                rejectInapplicable(obj, "max", loc, ctx, "数字字段")
                rejectInapplicable(obj, "options", loc, ctx, "单选/多选字段")
            }
            ExtensionKinds.DATETIME -> {
                rejectInapplicable(obj, "unit", loc, ctx, "数字字段")
                rejectInapplicable(obj, "min", loc, ctx, "数字字段")
                rejectInapplicable(obj, "max", loc, ctx, "数字字段")
                rejectInapplicable(obj, "multiline", loc, ctx, "文本字段")
                rejectInapplicable(obj, "options", loc, ctx, "单选/多选字段")
            }
            ExtensionKinds.SINGLE_SELECT, ExtensionKinds.MULTI_SELECT -> {
                rejectInapplicable(obj, "unit", loc, ctx, "数字字段")
                rejectInapplicable(obj, "min", loc, ctx, "数字字段")
                rejectInapplicable(obj, "max", loc, ctx, "数字字段")
                rejectInapplicable(obj, "multiline", loc, ctx, "文本字段")
                val optionsEl = obj["options"]
                val parsed = ArrayList<ExtensionOption>()
                when {
                    optionsEl == null || optionsEl is JsonNull ->
                        ctx.add("$loc 缺少 options 数组（单选/多选字段必须提供 1–${ExtensionLimits.MAX_CHILD_OPTIONS} 个选项）")
                    optionsEl !is JsonArray -> ctx.add("$loc 的 options 必须为数组")
                    else -> {
                        if (optionsEl.size !in 1..ExtensionLimits.MAX_CHILD_OPTIONS) {
                            ctx.add("$loc 的子选项必须为 1–${ExtensionLimits.MAX_CHILD_OPTIONS} 个（当前 ${optionsEl.size} 个）")
                        }
                        parseChildOptions(optionsEl, loc, ctx, parsed)
                    }
                }
                options = parsed
            }
        }

        if (id == null || label == null) return null
        return when (kind) {
            ExtensionKinds.DICTIONARY -> ExtensionField(id = id, label = label, kind = kind, required = required)
            ExtensionKinds.NUMBER -> ExtensionField(
                id = id, label = label, kind = kind, required = required, unit = unit, min = min, max = max,
            )
            ExtensionKinds.TEXT -> ExtensionField(
                id = id, label = label, kind = kind, required = required, multiline = multiline,
            )
            ExtensionKinds.DATETIME -> ExtensionField(id = id, label = label, kind = kind, required = required)
            else -> ExtensionField(
                id = id, label = label, kind = kind, required = required, options = options ?: emptyList(),
            )
        }
    }

    private fun parseChildOptions(optionsEl: JsonArray, fieldLoc: String, ctx: Ctx, out: MutableList<ExtensionOption>) {
        val ids = HashSet<String>()
        val labels = HashSet<String>()
        optionsEl.forEachIndexed { index, el ->
            val fallback = "$fieldLoc 的第 ${index + 1} 个选项"
            val obj = el as? JsonObject ?: run { ctx.add("$fallback 必须为对象"); return@forEachIndexed }
            var oid: String? = null
            if (!obj.containsKey("id")) {
                ctx.add("$fallback 缺少 id 字段")
            } else {
                val raw = obj["id"].stringLiteral()
                when {
                    raw == null -> ctx.add("$fallback 的 id 必须为非空字符串")
                    raw.isEmpty() -> ctx.add("$fallback 的 id 不能为空")
                    !ids.add(raw) -> ctx.add("$fieldLoc 的选项 ID『$raw』重复：同一字段内子选项 ID 必须唯一")
                    else -> oid = raw
                }
            }
            var label: String? = null
            val rawLabel = reqString(obj, "label", fallback, ctx)
            if (rawLabel != null) {
                val trimmed = rawLabel.trim()
                when {
                    Naming.hasControlChars(rawLabel) -> ctx.add("$fallback 的选项名称不能包含换行或控制字符")
                    trimmed.isEmpty() -> ctx.add("$fallback 的选项名称不能为空")
                    trimmed.length > ExtensionLimits.MAX_LABEL ->
                        ctx.add("$fallback 的选项名称超过 ${ExtensionLimits.MAX_LABEL} 个字符")
                    !labels.add(Naming.normalizeNameKey(trimmed)) ->
                        ctx.add("$fieldLoc 的选项名称『$trimmed』重复：同一字段内选项名称必须唯一（英文不区分大小写）")
                    else -> label = trimmed
                }
            }
            val loc = if (label != null) "$fieldLoc 的选项『$label』" else fallback
            checkInapplicable(obj, CHILD_OPTION_FIELDS, loc, ctx)
            if (oid != null && label != null) out.add(ExtensionOption(id = oid, label = label))
        }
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
        val id = parseGlobalId(obj, fallback, ctx) ?: return null

        // v1/v2 混用（11.7.2 / 11.9）：formatVersion=2 的表单不得出现 keys/timeKeyId。
        if (obj.containsKey("keys")) {
            ctx.add("备份文件格式错误：formatVersion 2 应使用 projects 字段，不能包含 v1 的 keys 字段")
        }
        if (obj.containsKey("timeKeyId")) {
            ctx.add("备份文件格式错误：formatVersion 2 应使用 timeProjectId 字段，不能包含 v1 的 timeKeyId 字段")
        }

        var name: String? = null
        val nameRaw = reqString(obj, "name", fallback, ctx)
        if (nameRaw != null) {
            val trimmed = nameRaw.trim()
            when {
                Naming.hasControlChars(nameRaw) -> ctx.add("$fallback 的表单名称不能包含换行或控制字符")
                trimmed.isEmpty() -> ctx.add("$fallback 的表单名称不能为空")
                trimmed.length > 20 -> ctx.add("$fallback 的表单名称超过 20 个字符")
                !formNames.add(Naming.normalizeNameKey(trimmed)) ->
                    ctx.add("表单名称『$trimmed』重复：同一备份内表单名称必须唯一（去首尾空格、英文不区分大小写）")
                else -> name = trimmed
            }
        }
        val loc = if (name != null) "表单『$name』" else fallback
        checkInapplicable(obj, FORM_FIELDS, loc, ctx, skip = V1_ONLY_FIELDS)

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

        // timeProjectId：必填字段（可为 null；无记录时间项目时必须显式为 null）。
        var timeProjectId: String? = null
        when {
            !obj.containsKey("timeProjectId") ->
                ctx.add("备份文件不完整：$loc 缺少 timeProjectId 字段（无记录时间项目时应为 null）")
            else -> {
                val e = obj["timeProjectId"]
                if (e !is JsonNull) {
                    val s = e.stringLiteral()
                    when {
                        s == null -> ctx.add("$loc 的 timeProjectId 必须为字符串或 null")
                        s.isEmpty() -> ctx.add("$loc 的 timeProjectId 不能为空字符串（无记录时间项目时应为 null）")
                        else -> timeProjectId = s
                    }
                }
            }
        }

        val createdAt = parseTimestampField(obj, "createdAt", loc, ctx)
        val updatedAt = parseTimestampField(obj, "updatedAt", loc, ctx)
        if (createdAt != null && updatedAt != null && updatedAt < createdAt) {
            ctx.add("$loc 的 updatedAt 不得早于 createdAt")
        }

        // projects
        val projects = ArrayList<BackupKey>()
        val projectNames = HashSet<String>()
        when (val projectsEl = obj["projects"]) {
            null -> ctx.add("备份文件不完整：$loc 缺少 projects 数组")
            !is JsonArray -> ctx.add("$loc 的 projects 必须为数组")
            else -> projectsEl.forEachIndexed { i, pe ->
                parseProject(pe, i, loc, ctx, projectNames)?.let { projects.add(it) }
            }
        }

        // timeProjectId 引用校验：必须是本表单的日期时间基础项目且 required=true。
        if (timeProjectId != null) {
            val tp = projects.firstOrNull { it.id == timeProjectId }
            when {
                tp == null -> ctx.add("$loc 的 timeProjectId 指向不存在的项目『$timeProjectId』（必须为本表单的日期时间项目）")
                tp.type != KeyTypes.DATETIME ->
                    ctx.add("$loc 的 timeProjectId 指向的项目『${tp.name.ifEmpty { tp.id }}』不是日期时间项目（不得指向扩展项目或药品明细项目）")
                !tp.required -> ctx.add("$loc 的记录时间项目『${tp.name.ifEmpty { tp.id }}』必须为必填")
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
        val drugProjectCount = projects.count { it.type == KeyTypes.DRUG_ITEMS }
        if (drugProjectCount > 1) {
            ctx.add("$loc 包含 $drugProjectCount 个药品明细项目：每个表单最多 1 个药品明细项目")
        }
        if (drugProjectCount == 0) {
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
            timeKeyId = timeProjectId,
            createdAt = createdAt ?: 0L,
            updatedAt = updatedAt ?: createdAt ?: 0L,
            keys = projects,
            drugs = drugs,
            combos = combos,
        )
    }

    // ------------------------------------------------------------------ project

    private fun parseProject(
        el: JsonElement,
        index: Int,
        formLoc: String,
        ctx: Ctx,
        projectNames: MutableSet<String>,
    ): BackupKey? {
        val fallback = "$formLoc 的第 ${index + 1} 个项目"
        val obj = el as? JsonObject ?: run { ctx.add("$fallback 必须为对象"); return null }
        val id = parseGlobalId(obj, fallback, ctx) ?: return null

        // v1/v2 混用：项目对象内出现 v1 旧字段也拒绝。
        if (obj.containsKey("keys")) {
            ctx.add("备份文件格式错误：formatVersion 2 应使用 projects 字段，不能包含 v1 的 keys 字段")
        }
        if (obj.containsKey("timeKeyId")) {
            ctx.add("备份文件格式错误：formatVersion 2 应使用 timeProjectId 字段，不能包含 v1 的 timeKeyId 字段")
        }

        var name: String? = null
        val nameRaw = reqString(obj, "name", fallback, ctx)
        if (nameRaw != null) {
            val trimmed = nameRaw.trim()
            when {
                Naming.hasControlChars(nameRaw) -> ctx.add("$fallback 的项目名称不能包含换行或控制字符")
                trimmed.isEmpty() -> ctx.add("$fallback 的项目名称不能为空")
                trimmed.length > 20 -> ctx.add("$fallback 的项目名称超过 20 个字符")
                !projectNames.add(Naming.normalizeNameKey(trimmed)) ->
                    ctx.add("$formLoc 的项目名称『$trimmed』重复：同一表单内项目名称必须唯一（英文不区分大小写）")
                else -> name = trimmed
            }
        }
        val loc = if (name != null) "$formLoc 的项目『$name』" else fallback
        checkInapplicable(obj, PROJECT_FIELDS, loc, ctx, skip = V1_ONLY_FIELDS)

        val typeRaw = reqString(obj, "type", loc, ctx)
        val type: String? = when {
            typeRaw == null -> null
            typeRaw in KeyTypes.ALL -> typeRaw
            else -> {
                ctx.add("$loc 的 type 非法：『$typeRaw』（应为 number/text/datetime/single_select/multi_select/drug_items/extension 之一）")
                null
            }
        }
        val required = reqBool(obj, "required", loc, ctx) ?: false
        val hint = parseHint(obj, loc, ctx)

        var unit: String? = null
        var multiline = false
        var min: Double? = null
        var max: Double? = null
        val options = ArrayList<BackupOption>()
        var addMode: String? = null
        var extension: BackupExtension? = null

        if (type != null) {
            when (type) {
                KeyTypes.NUMBER -> {
                    val unitEl = obj["unit"]
                    if (unitEl != null && unitEl !is JsonNull) {
                        val raw = unitEl.stringLiteral()
                        when {
                            raw == null -> ctx.add("$loc 的 unit 必须为字符串")
                            Naming.hasControlChars(raw) -> ctx.add("$loc 的 unit 不能包含换行或控制字符")
                            else -> {
                                val trimmed = raw.trim()
                                if (trimmed.length > 16) {
                                    ctx.add("$loc 的 unit 超过 16 个字符")
                                } else if (trimmed.isNotEmpty()) {
                                    unit = trimmed
                                }
                            }
                        }
                    }
                    min = parseOptionalDecimal(obj["min"], "min", loc, ctx, GLOBAL_MIN, GLOBAL_MAX, NUMBER_RANGE_TEXT)
                    max = parseOptionalDecimal(obj["max"], "max", loc, ctx, GLOBAL_MIN, GLOBAL_MAX, NUMBER_RANGE_TEXT)
                    if (min != null && max != null && min > max) ctx.add("$loc 的 min 不能大于 max")
                    rejectInapplicable(obj, "multiline", loc, ctx, "文本项目")
                    rejectInapplicable(obj, "options", loc, ctx, "单选/多选项目")
                    rejectInapplicable(obj, "addMode", loc, ctx, "单选/多选项目")
                    rejectInapplicable(obj, "extension", loc, ctx, "扩展项目")
                }
                KeyTypes.TEXT -> {
                    val multilineEl = obj["multiline"]
                    if (multilineEl != null && multilineEl !is JsonNull) {
                        val b = multilineEl.boolLiteral()
                        if (b == null) ctx.add("$loc 的 multiline 必须为布尔值") else multiline = b
                    }
                    rejectInapplicable(obj, "unit", loc, ctx, "数字项目")
                    rejectInapplicable(obj, "min", loc, ctx, "数字项目")
                    rejectInapplicable(obj, "max", loc, ctx, "数字项目")
                    rejectInapplicable(obj, "options", loc, ctx, "单选/多选项目")
                    rejectInapplicable(obj, "addMode", loc, ctx, "单选/多选项目")
                    rejectInapplicable(obj, "extension", loc, ctx, "扩展项目")
                }
                KeyTypes.DATETIME -> {
                    rejectInapplicable(obj, "unit", loc, ctx, "数字项目")
                    rejectInapplicable(obj, "multiline", loc, ctx, "文本项目")
                    rejectInapplicable(obj, "min", loc, ctx, "数字项目")
                    rejectInapplicable(obj, "max", loc, ctx, "数字项目")
                    rejectInapplicable(obj, "options", loc, ctx, "单选/多选项目")
                    rejectInapplicable(obj, "addMode", loc, ctx, "单选/多选项目")
                    rejectInapplicable(obj, "extension", loc, ctx, "扩展项目")
                }
                KeyTypes.SINGLE_SELECT, KeyTypes.MULTI_SELECT -> {
                    rejectInapplicable(obj, "unit", loc, ctx, "数字项目")
                    rejectInapplicable(obj, "multiline", loc, ctx, "文本项目")
                    rejectInapplicable(obj, "min", loc, ctx, "数字项目")
                    rejectInapplicable(obj, "max", loc, ctx, "数字项目")
                    rejectInapplicable(obj, "extension", loc, ctx, "扩展项目")
                    parseProjectOptions(obj, loc, ctx, options)
                    addMode = parseAddMode(obj, loc, ctx)
                }
                KeyTypes.DRUG_ITEMS -> {
                    rejectInapplicable(obj, "unit", loc, ctx, "数字项目")
                    rejectInapplicable(obj, "multiline", loc, ctx, "文本项目")
                    rejectInapplicable(obj, "min", loc, ctx, "数字项目")
                    rejectInapplicable(obj, "max", loc, ctx, "数字项目")
                    rejectInapplicable(obj, "options", loc, ctx, "单选/多选项目")
                    rejectInapplicable(obj, "addMode", loc, ctx, "单选/多选项目")
                    rejectInapplicable(obj, "extension", loc, ctx, "扩展项目")
                }
                KeyTypes.EXTENSION -> {
                    rejectInapplicable(obj, "unit", loc, ctx, "数字项目")
                    rejectInapplicable(obj, "multiline", loc, ctx, "文本项目")
                    rejectInapplicable(obj, "min", loc, ctx, "数字项目")
                    rejectInapplicable(obj, "max", loc, ctx, "数字项目")
                    rejectInapplicable(obj, "options", loc, ctx, "单选/多选项目")
                    rejectInapplicable(obj, "addMode", loc, ctx, "单选/多选项目")
                    val extEl = obj["extension"]
                    when {
                        extEl == null || extEl is JsonNull ->
                            ctx.add("$loc 缺少 extension 对象（扩展项目必须提供快照）")
                        extEl !is JsonObject -> ctx.add("$loc 的 extension 必须为对象")
                        else -> extension = parseSnapshot(extEl, name ?: id, ctx)
                    }
                }
            }
        }

        if (name == null || type == null) return null
        return BackupKey(
            id = id,
            name = name,
            type = type,
            required = required,
            unit = unit,
            hint = hint,
            multiline = multiline,
            min = min,
            max = max,
            options = options,
            addMode = addMode,
            extension = extension,
        )
    }

    private fun parseHint(obj: JsonObject, loc: String, ctx: Ctx): String? {
        val e = obj["hint"]
        if (e == null || e is JsonNull) return null
        val raw = e.stringLiteral()
        if (raw == null) {
            ctx.add("$loc 的 hint 必须为字符串")
            return null
        }
        if (Naming.hasControlChars(raw)) {
            ctx.add("$loc 的 hint 不能包含换行或控制字符")
            return null
        }
        val trimmed = raw.trim()
        if (trimmed.length > 40) {
            ctx.add("$loc 的 hint 超过 40 个字符")
            return null
        }
        return trimmed.ifEmpty { null }
    }

    private fun parseProjectOptions(obj: JsonObject, loc: String, ctx: Ctx, out: MutableList<BackupOption>) {
        val ids = HashSet<String>()
        val labels = HashSet<String>()
        when (val el = obj["options"]) {
            null -> {
                ctx.add("$loc 缺少 options 数组（单选/多选项目必须提供，可为空数组）")
                return
            }
            is JsonNull -> {
                ctx.add("$loc 的 options 必须为数组（单选/多选项目必须提供，可为空数组）")
                return
            }
            !is JsonArray -> {
                ctx.add("$loc 的 options 必须为数组")
                return
            }
            else -> {
                if (el.size > OptionManagement.MAX_OPTIONS) {
                    ctx.add(
                        "$loc 的选项数量超过上限：每个项目最多 ${OptionManagement.MAX_OPTIONS} 个选项" +
                            "（当前 ${el.size} 个）",
                    )
                }
                el.forEachIndexed { index, oe ->
                    val fallback = "$loc 的第 ${index + 1} 个选项"
                    val o = oe as? JsonObject ?: run { ctx.add("$fallback 必须为对象"); return@forEachIndexed }
                    var oid: String? = null
                    if (!o.containsKey("id")) {
                        ctx.add("$fallback 缺少 id 字段")
                    } else {
                        val raw = o["id"].stringLiteral()
                        when {
                            raw == null -> ctx.add("$fallback 的 id 必须为非空字符串")
                            raw.isEmpty() -> ctx.add("$fallback 的 id 不能为空")
                            !ids.add(raw) -> ctx.add("$loc 的选项 ID『$raw』重复：同一项目内选项 ID 必须唯一")
                            !ctx.globalIds.add(raw) ->
                                ctx.add("ID 重复：『$raw』（$fallback）；同一备份内表单、项目、选项、项目字典条目、记录、提醒、药品、组合、扩展类型的 ID 必须全局唯一")
                            else -> oid = raw
                        }
                    }
                    var label: String? = null
                    val rawLabel = reqString(o, "label", fallback, ctx)
                    if (rawLabel != null) {
                        val trimmed = rawLabel.trim()
                        when {
                            Naming.hasControlChars(rawLabel) -> ctx.add("$fallback 的选项名称不能包含换行或控制字符")
                            trimmed.isEmpty() -> ctx.add("$fallback 的选项名称不能为空")
                            trimmed.length > 20 -> ctx.add("$fallback 的选项名称超过 20 个字符")
                            !labels.add(Naming.normalizeNameKey(trimmed)) ->
                                ctx.add("$loc 的选项名称『$trimmed』重复：同一项目内选项名称必须唯一（含已停用选项，英文不区分大小写）")
                            else -> label = trimmed
                        }
                    }
                    val oloc = if (label != null) "$loc 的选项『$label』" else fallback
                    checkInapplicable(o, OPTION_FIELDS, oloc, ctx)
                    val disabled = optBool(o, "disabled", oloc, ctx, default = false)
                    if (oid != null && label != null) out.add(BackupOption(id = oid, label = label, disabled = disabled))
                }
            }
        }
    }

    private fun parseAddMode(obj: JsonObject, loc: String, ctx: Ctx, default: String = "save"): String {
        val e = obj["addMode"]
        if (e == null || e is JsonNull) return default
        val raw = e.stringLiteral()
        if (raw == null) {
            ctx.add("$loc 的 addMode 必须为 save/temp/forbid 之一")
            return default
        }
        if (raw !in ExtensionLimits.ADD_MODES) {
            ctx.add("$loc 的 addMode 非法：『$raw』（应为 save/temp/forbid）")
            return default
        }
        return raw
    }

    // ------------------------------------------------------------------ extension snapshot

    private fun parseSnapshot(el: JsonObject, projectName: String, ctx: Ctx): BackupExtension? {
        val owner = "扩展项目『${projectName.ifEmpty { "?" }}』"

        var typeId: String? = null
        val tidRaw = reqString(el, "typeId", owner, ctx)
        if (tidRaw != null) {
            if (tidRaw.isEmpty()) ctx.add("$owner 的 typeId 不能为空") else typeId = tidRaw
        }

        var typeName: String? = null
        val tnRaw = reqString(el, "typeName", owner, ctx)
        if (tnRaw != null) {
            val trimmed = tnRaw.trim()
            when {
                Naming.hasControlChars(tnRaw) -> ctx.add("$owner 的 typeName 不能包含换行或控制字符")
                trimmed.isEmpty() -> ctx.add("$owner 的 typeName 不能为空")
                trimmed.length > ExtensionLimits.MAX_LABEL ->
                    ctx.add("$owner 的 typeName 超过 ${ExtensionLimits.MAX_LABEL} 个字符")
                else -> typeName = trimmed
            }
        }

        checkInapplicable(el, EXTENSION_FIELDS, owner, ctx)

        val typeVersion = reqPositiveInt(el, "typeVersion", owner, ctx, "类型版本")
        val variableRows = reqVariableRows(el, owner, ctx)
        val fields = parseFields(el, FieldOwner(owner), ctx)
        val hasDict = fields.any { it.kind == ExtensionKinds.DICTIONARY }

        // items：项目字典条目（全局 ID；项目内名称唯一；含已停用）
        val items = ArrayList<ExtensionItem>()
        val itemNames = HashSet<String>()
        when (val itemsEl = el["items"]) {
            null -> ctx.add("$owner 缺少 items 数组")
            !is JsonArray -> ctx.add("$owner 的 items 必须为数组")
            else -> {
                if (itemsEl.size > ExtensionLimits.MAX_ITEMS) {
                    ctx.add("$owner 的字典条目超过上限：最多 ${ExtensionLimits.MAX_ITEMS} 个（当前 ${itemsEl.size} 个）")
                }
                itemsEl.forEachIndexed { index, ie ->
                    parseItem(ie, index, owner, ctx, itemNames)?.let { items.add(it) }
                }
            }
        }

        // addMode：有字典字段时可选（缺省 save）；无字典字段时不得出现非空值。
        var addMode: String? = null
        if (hasDict) {
            addMode = parseAddMode(el, owner, ctx, default = "save")
        } else {
            val addModeEl = el["addMode"]
            if (addModeEl != null && addModeEl !is JsonNull && isNonEmptyValue(addModeEl)) {
                ctx.add("$owner 没有字典字段，不得设置 addMode")
            }
            if (items.isNotEmpty()) {
                ctx.add("$owner 没有字典字段，items 必须为空数组（不得包含字典条目）")
            }
        }

        if (typeId == null || typeName == null || typeVersion == null || variableRows == null) return null
        return BackupExtension(
            typeId = typeId,
            typeName = typeName,
            typeVersion = typeVersion,
            variableRows = variableRows,
            fields = fields,
            items = items,
            addMode = if (hasDict) (addMode ?: "save") else null,
        )
    }

    private fun parseItem(
        el: JsonElement,
        index: Int,
        owner: String,
        ctx: Ctx,
        itemNames: MutableSet<String>,
    ): ExtensionItem? {
        val fallback = "$owner 的第 ${index + 1} 个条目"
        val obj = el as? JsonObject ?: run { ctx.add("$fallback 必须为对象"); return null }
        val id = parseGlobalId(obj, fallback, ctx) ?: return null

        var name: String? = null
        val nameRaw = reqString(obj, "name", fallback, ctx)
        if (nameRaw != null) {
            val trimmed = nameRaw.trim()
            when {
                Naming.hasControlChars(nameRaw) -> ctx.add("$owner 的条目名称不能包含换行或控制字符")
                trimmed.isEmpty() -> ctx.add("$owner 的条目名称不能为空")
                trimmed.length > ExtensionLimits.MAX_LABEL ->
                    ctx.add("$owner 的条目名称超过 ${ExtensionLimits.MAX_LABEL} 个字符")
                !itemNames.add(Naming.normalizeNameKey(trimmed)) ->
                    ctx.add("$owner 的条目名称『$trimmed』重复：同一项目内条目名称必须唯一（含已停用条目，英文不区分大小写）")
                else -> name = trimmed
            }
        }
        val loc = if (name != null) "$owner 的条目『$name』" else fallback
        checkInapplicable(obj, ITEM_FIELDS, loc, ctx)
        val disabled = optBool(obj, "disabled", loc, ctx, default = false)
        if (name == null) return null
        return ExtensionItem(id = id, name = name, disabled = disabled)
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
        val id = parseGlobalId(obj, fallback, ctx) ?: return null

        var name: String? = null
        val nameRaw = reqString(obj, "name", fallback, ctx)
        if (nameRaw != null) {
            val trimmed = nameRaw.trim()
            when {
                Naming.hasControlChars(nameRaw) -> ctx.add("$fallback 的药品名称不能包含换行或控制字符")
                trimmed.isEmpty() -> ctx.add("$fallback 的药品名称不能为空")
                trimmed.length > 20 -> ctx.add("$fallback 的药品名称超过 20 个字符")
                !drugNames.add(Naming.normalizeNameKey(trimmed)) ->
                    ctx.add("$formLoc 的药品名称『$trimmed』重复：同一表单内药品名称必须唯一（含已停用药品，英文不区分大小写）")
                else -> name = trimmed
            }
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
                Naming.hasControlChars(unitRaw) -> ctx.add("$loc 的 unit 不能包含换行或控制字符")
                else -> unit = trimmed
            }
        }
        val defaultQuantity = parseOptionalDecimal(
            obj["defaultQuantity"], "defaultQuantity", loc, ctx, QUANTITY_MIN, QUANTITY_MAX, QUANTITY_RANGE_TEXT,
        )
        val disabled = optBool(obj, "disabled", loc, ctx, default = false)
        if (name == null) return null
        return BackupDrug(id = id, name = name, unit = unit, defaultQuantity = defaultQuantity, disabled = disabled)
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
        val id = parseGlobalId(obj, fallback, ctx) ?: return null

        var name: String? = null
        val nameRaw = reqString(obj, "name", fallback, ctx)
        if (nameRaw != null) {
            val trimmed = nameRaw.trim()
            when {
                Naming.hasControlChars(nameRaw) -> ctx.add("$fallback 的快捷组合名称不能包含换行或控制字符")
                trimmed.isEmpty() -> ctx.add("$fallback 的快捷组合名称不能为空")
                trimmed.length > 20 -> ctx.add("$fallback 的快捷组合名称超过 20 个字符")
                !comboNames.add(Naming.normalizeNameKey(trimmed)) ->
                    ctx.add("$formLoc 的快捷组合名称『$trimmed』重复：同一表单内快捷组合名称必须唯一（英文不区分大小写）")
                else -> name = trimmed
            }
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
        if (name == null) return null
        return BackupCombo(id = id, name = name, items = items)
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

    // ------------------------------------------------------------------ record / values

    private fun parseRecord(
        el: JsonElement,
        index: Int,
        ctx: Ctx,
        formsById: Map<String, BackupForm>,
    ): BackupRecord? {
        val fallback = "第 ${index + 1} 条记录"
        val obj = el as? JsonObject ?: run { ctx.add("$fallback 必须为对象"); return null }
        val id = parseGlobalId(obj, fallback, ctx) ?: return null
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
            is JsonNull -> ctx.add("$loc 的 values 不能为 null（未填写时应为空对象）")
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
        val projectsById = form.keys.associateBy { it.id }
        val drugsById = form.drugs.associateBy { it.id }
        val formLoc = "表单『${form.name.ifEmpty { form.id }}』"
        for ((projectId, valueEl) in valuesObj) {
            val project = projectsById[projectId]
            if (project == null) {
                ctx.add("$recordLoc 的 values 包含不属于$formLoc 的项目『$projectId』（记录不得包含未知项目或组合引用）")
                continue
            }
            val projectName = project.name.ifEmpty { projectId }
            val loc = "$recordLoc 的项目『$projectName』"
            if (valueEl is JsonNull) {
                ctx.add("$loc 的值不能为 null（未填写的值应省略该项目）")
                continue
            }
            when (project.type) {
                KeyTypes.NUMBER -> {
                    val raw = valueEl.numberLiteral()
                    if (raw == null) {
                        ctx.add("$loc 的值必须为数字")
                        continue
                    }
                    val bd = runCatching { BigDecimal(raw).stripTrailingZeros() }.getOrNull()
                    if (bd == null || bd.scale() > 2 || bd < GLOBAL_MIN || bd > GLOBAL_MAX) {
                        ctx.add("$loc 的数字值必须为 $NUMBER_RANGE_TEXT 之间、最多 2 位小数的数字")
                    } else {
                        out[projectId] = FieldValue.Num(bd.toDouble())
                    }
                }
                KeyTypes.TEXT -> {
                    val s = valueEl.stringLiteral()
                    if (s == null) {
                        ctx.add("$loc 的值必须为文本字符串")
                        continue
                    }
                    if (s.isNotEmpty()) out[projectId] = FieldValue.Text(s)
                }
                KeyTypes.DATETIME -> {
                    val s = valueEl.stringLiteral()
                    if (s == null) {
                        ctx.add("$loc 的值必须为带时区偏移的 ISO 8601 时间字符串")
                        continue
                    }
                    if (s.isEmpty()) continue
                    if (parseIsoStrict(s) == null) {
                        ctx.add("$loc 的日期时间值不是合法的 ISO 8601 时间（需带时区偏移）")
                        continue
                    }
                    out[projectId] = FieldValue.DateTime(s)
                }
                KeyTypes.SINGLE_SELECT -> {
                    val s = valueEl.stringLiteral()
                    if (s != null) {
                        if (s.isEmpty()) continue
                        if (project.options.none { it.id == s }) {
                            ctx.add("$loc 的单选值引用了不属于该项目的选项（optionId=『$s』）")
                            continue
                        }
                        out[projectId] = FieldValue.Single(s)
                    } else if (valueEl is JsonObject) {
                        val before = ctx.totalErrors
                        checkInapplicable(valueEl, TEMP_FIELDS, "$loc 的临时值", ctx)
                        val labelRaw = valueEl["label"]?.stringLiteral()
                        if (labelRaw == null) {
                            ctx.add("$loc 的临时值缺少 label 字段（仅本次值必须为 {\"label\":\"名称\"}）")
                            continue
                        }
                        val label = parseTempLabel(labelRaw, "$loc 的临时名称", ctx)
                        if (label != null && ctx.totalErrors == before) {
                            out[projectId] = FieldValue.Single("", label)
                        }
                    } else {
                        ctx.add("$loc 的单选值必须为选项 ID 字符串或 {\"label\":\"名称\"} 临时值对象")
                    }
                }
                KeyTypes.MULTI_SELECT -> {
                    if (valueEl !is JsonArray) {
                        ctx.add("$loc 的值必须为选项 ID 字符串或 {\"label\":\"名称\"} 临时值对象组成的数组")
                        continue
                    }
                    if (valueEl.isEmpty()) continue
                    val before = ctx.totalErrors
                    val optionIds = project.options.map { it.id }.toSet()
                    val chosen = LinkedHashSet<String>()
                    val temps = ArrayList<String>()
                    val tempKeys = HashSet<String>()
                    valueEl.forEachIndexed { i, e ->
                        val itemLoc = "$loc 的第 ${i + 1} 项"
                        if (e is JsonObject) {
                            checkInapplicable(e, TEMP_FIELDS, "$itemLoc 临时值", ctx)
                            val labelRaw = e["label"]?.stringLiteral()
                            if (labelRaw == null) {
                                ctx.add("$itemLoc 的临时值缺少 label 字段（仅本次值必须为 {\"label\":\"名称\"}）")
                            } else {
                                val label = parseTempLabel(labelRaw, "$itemLoc 的临时名称", ctx)
                                if (label != null) {
                                    if (tempKeys.add(Naming.normalizeNameKey(label))) {
                                        temps.add(label)
                                    } else {
                                        ctx.add("$loc 的临时名称『$label』重复")
                                    }
                                }
                            }
                        } else {
                            val s = e.stringLiteral()
                            when {
                                s == null -> ctx.add("$itemLoc 必须为选项 ID 字符串或 {\"label\":\"名称\"} 临时值对象")
                                s.isEmpty() || s !in optionIds -> ctx.add("$loc 的选项 ID『$s』不属于该项目")
                                !chosen.add(s) -> ctx.add("$loc 的选项 ID『$s』重复")
                            }
                        }
                    }
                    if (ctx.totalErrors == before) {
                        val ordered = project.options.map { it.id }.filter { it in chosen }
                        if (ordered.isNotEmpty() || temps.isNotEmpty()) {
                            out[projectId] = FieldValue.Multi(ordered, temps)
                        }
                    }
                }
                KeyTypes.DRUG_ITEMS -> parseDrugValue(valueEl, loc, form, drugsById, projectId, ctx, out)
                KeyTypes.EXTENSION -> {
                    val ext = project.extension
                    if (ext != null) {
                        parseExtensionValue(valueEl, formLoc, projectName, ext, recordLoc, projectId, ctx, out)
                    }
                }
            }
        }
    }

    private fun parseDrugValue(
        valueEl: JsonElement,
        loc: String,
        form: BackupForm,
        drugsById: Map<String, BackupDrug>,
        projectId: String,
        ctx: Ctx,
        out: MutableMap<String, FieldValue>,
    ) {
        if (valueEl !is JsonArray) {
            ctx.add("$loc 的值必须为药品行数组")
            return
        }
        if (valueEl.isEmpty()) return
        if (valueEl.size > 30) {
            ctx.add("$loc 的药品行超过上限：单条记录最多 30 行（当前 ${valueEl.size} 行）")
            return
        }
        val before = ctx.totalErrors
        val seen = HashSet<String>()
        val items = ArrayList<DrugItemValue>()
        valueEl.forEachIndexed { i, e ->
            val itemLoc = "$loc 的第 ${i + 1} 行"
            val o = e as? JsonObject
            if (o == null) {
                ctx.add("$itemLoc 必须为药品行对象")
                return@forEachIndexed
            }
            checkInapplicable(o, DRUG_ITEM_FIELDS, itemLoc, ctx)

            var drugId: String? = null
            var drugIdOk = false
            if (!o.containsKey("drugId")) {
                ctx.add("$itemLoc 缺少 drugId 字段")
            } else {
                val rawId = o["drugId"].stringLiteral()
                when {
                    rawId == null -> ctx.add("$itemLoc 的 drugId 必须为字符串")
                    rawId.isEmpty() -> ctx.add("$itemLoc 的 drugId 不能为空")
                    rawId !in drugsById -> ctx.add("$itemLoc 引用了本表单药品字典中不存在的药品（drugId=『$rawId』）")
                    else -> {
                        drugId = rawId
                        val drugName = drugsById.getValue(rawId).name.ifEmpty { rawId }
                        if (!seen.add(rawId)) {
                            ctx.add("$itemLoc 的药品『$drugName』重复：同一记录内同一药品只能出现一行")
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
                    null
                }
                qEl is JsonNull -> {
                    ctx.add("$itemLoc 的 quantity 不能为空")
                    null
                }
                else -> parseOptionalDecimal(qEl, "quantity", itemLoc, ctx, QUANTITY_MIN, QUANTITY_MAX, QUANTITY_RANGE_TEXT)
            }

            // drugName / unit 为导出展示值，可缺省/忽略（导入忽略并由字典解析）；若出现须为字符串（显式 null 视为未提供）。
            for (field in listOf("drugName", "unit")) {
                val x = o[field]
                if (x != null && x !is JsonNull && x.stringLiteral() == null) {
                    ctx.add("$itemLoc 的 $field 必须为字符串")
                }
            }

            if (drugIdOk && drugId != null && quantity != null) {
                items.add(DrugItemValue(drugId = drugId, quantity = quantity))
            }
        }
        if (ctx.totalErrors == before && items.size == valueEl.size && items.isNotEmpty()) {
            out[projectId] = FieldValue.Drugs(items)
        }
    }

    // ------------------------------------------------------------------ extension record values

    private fun parseExtensionValue(
        valueEl: JsonElement,
        formLoc: String,
        projectName: String,
        ext: BackupExtension,
        recordId: String,
        projectId: String,
        ctx: Ctx,
        out: MutableMap<String, FieldValue>,
    ) {
        val projectLoc = "$formLoc 的扩展项目『$projectName』"
        if (valueEl !is JsonArray) {
            ctx.add("$projectLoc 的值必须为扩展行数组")
            return
        }
        val before = ctx.totalErrors
        if (valueEl.size > ExtensionLimits.MAX_ROWS) {
            ctx.add("$projectLoc 行数超过 ${ExtensionLimits.MAX_ROWS}（当前 ${valueEl.size} 行）")
        }
        val fields = ext.fields
        val fieldById = fields.associateBy { it.id }
        val itemIds = ext.items.map { it.id }.toSet()
        val hasDict = ext.hasDictionary
        val rows = ArrayList<ExtensionRowValue>()
        var nonBlankCount = 0

        valueEl.forEachIndexed { index, rowEl ->
            val rowLoc = "$projectLoc 第 ${index + 1} 行"
            val rowBefore = ctx.totalErrors
            val row = rowEl as? JsonObject
            if (row == null) {
                ctx.add("$rowLoc 必须为扩展行对象")
                return@forEachIndexed
            }
            if (isRawNonBlankRow(row)) nonBlankCount++
            checkInapplicable(row, EXT_ROW_FIELDS, rowLoc, ctx)

            val itemIdRaw = row["itemId"]?.takeIf { it !is JsonNull }
            val itemNameRaw = row["itemName"]?.takeIf { it !is JsonNull }

            // 无字典字段时不得出现 itemId / itemName；二者不得同时存在。
            if (!hasDict && (itemIdRaw != null || itemNameRaw != null)) {
                ctx.add("$rowLoc 没有字典字段，不得出现 itemId 或 itemName")
            }
            if (itemIdRaw != null && itemNameRaw != null) {
                ctx.add("$rowLoc 的 itemId 与 itemName 不得同时存在（字典字段有值时恰有其一，未填时二者皆无）")
            }

            var itemId: String? = null
            var itemName: String? = null
            if (hasDict && !(itemIdRaw != null && itemNameRaw != null)) {
                if (itemIdRaw != null) {
                    val s = itemIdRaw.stringLiteral()
                    when {
                        s == null -> ctx.add("$rowLoc 的 itemId 必须为字符串")
                        s.isEmpty() -> ctx.add("$rowLoc 的 itemId 不能为空")
                        s !in itemIds -> ctx.add("$rowLoc 条目不存在（itemId=『$s』）")
                        else -> itemId = s
                    }
                }
                if (itemNameRaw != null) {
                    val s = itemNameRaw.stringLiteral()
                    if (s == null) {
                        ctx.add("$rowLoc 的 itemName 必须为字符串")
                    } else {
                        itemName = parseTempLabel(s, "$rowLoc 的 itemName", ctx)
                    }
                }
            }

            val rowValues = LinkedHashMap<String, FieldValue>()
            when (val valsEl = row["values"]) {
                null -> Unit
                is JsonNull -> ctx.add("$rowLoc 的 values 不得为 null（未填写时应省略）")
                !is JsonObject -> ctx.add("$rowLoc 的 values 必须为字段 ID 到值的对象")
                else -> {
                    for ((fieldId, fieldEl) in valsEl) {
                        val field = fieldById[fieldId]
                        if (field == null) {
                            ctx.add("$rowLoc 的 values 包含未知字段『$fieldId』")
                            continue
                        }
                        if (field.kind == ExtensionKinds.DICTIONARY) {
                            ctx.add("$rowLoc 的 values 不得包含字典字段『${field.label.ifEmpty { fieldId }}』（字典值应使用 itemId 或 itemName）")
                            continue
                        }
                        val fieldLoc = "$rowLoc 的字段『${field.label.ifEmpty { fieldId }}』"
                        if (fieldEl is JsonNull) {
                            ctx.add("$fieldLoc 的值不能为 null（未填写的值应省略）")
                            continue
                        }
                        val fieldBefore = ctx.totalErrors
                        val parsed = parseExtensionFieldValue(field, fieldEl, fieldLoc, ctx)
                        if (ctx.totalErrors == fieldBefore && parsed != null) {
                            rowValues[fieldId] = parsed
                        }
                    }
                }
            }

            val rowOk = ctx.totalErrors == rowBefore
            if (!rowOk) return@forEachIndexed
            if (itemId == null && itemName == null && rowValues.isEmpty()) return@forEachIndexed // 空行忽略
            rows.add(ExtensionRowValue(itemId = itemId, itemName = itemName, values = rowValues))
        }

        // 固定行：非空行最多 1；变量行：非空行 1–30（全空行时省略该值）。
        if (!ext.variableRows && nonBlankCount > 1) {
            ctx.add("$projectLoc 为固定行项目，记录『$recordId』包含多于 1 个非空行（固定行最多 1 个非空行）")
        }
        if (ctx.totalErrors == before && rows.isNotEmpty()) {
            out[projectId] = FieldValue.Extension(rows)
        }
    }

    /** 行内非字典字段值（PRD 11.6.4）：子字段单选/多选仅固定选项 ID，不得为 `{label}` 临时对象。 */
    private fun parseExtensionFieldValue(
        field: ExtensionField,
        el: JsonElement,
        loc: String,
        ctx: Ctx,
    ): FieldValue? = when (field.kind) {
        ExtensionKinds.NUMBER -> {
            val raw = el.numberLiteral()
            if (raw == null) {
                ctx.add("$loc 的值类型必须为数字")
                null
            } else {
                val bd = runCatching { BigDecimal(raw).stripTrailingZeros() }.getOrNull()
                if (bd == null || bd.scale() > 2 || bd < GLOBAL_MIN || bd > GLOBAL_MAX) {
                    ctx.add("$loc 的数字值必须为 $NUMBER_RANGE_TEXT 之间、最多 2 位小数的数字")
                    null
                } else {
                    FieldValue.Num(bd.toDouble())
                }
            }
        }
        ExtensionKinds.TEXT -> {
            val s = el.stringLiteral()
            when {
                s == null -> {
                    ctx.add("$loc 的值类型必须为文本字符串")
                    null
                }
                s.isEmpty() -> null // 空串视为未填并省略
                else -> FieldValue.Text(s)
            }
        }
        ExtensionKinds.DATETIME -> {
            val s = el.stringLiteral()
            when {
                s == null -> {
                    ctx.add("$loc 的值类型必须为带时区偏移的 ISO 8601 时间字符串")
                    null
                }
                s.isEmpty() -> null
                parseIsoStrict(s) == null -> {
                    ctx.add("$loc 的日期时间值不是合法的 ISO 8601 时间（需带时区偏移）")
                    null
                }
                else -> FieldValue.DateTime(s)
            }
        }
        ExtensionKinds.SINGLE_SELECT -> {
            val s = el.stringLiteral()
            when {
                s != null -> {
                    when {
                        s.isEmpty() -> null
                        field.options.orEmpty().none { it.id == s } -> {
                            ctx.add("$loc 的子字段选项不存在（optionId=『$s』）")
                            null
                        }
                        else -> FieldValue.Single(s)
                    }
                }
                el is JsonObject -> {
                    ctx.add("$loc 的子字段选项不支持仅本次值：必须为固定选项 ID 字符串，不得为 {\"label\":\"名称\"} 临时对象")
                    null
                }
                else -> {
                    ctx.add("$loc 的值类型必须为固定选项 ID 字符串")
                    null
                }
            }
        }
        ExtensionKinds.MULTI_SELECT -> {
            if (el !is JsonArray) {
                if (el is JsonObject) {
                    ctx.add("$loc 的子字段多选不得包含仅本次临时值：必须为固定选项 ID 数组")
                } else {
                    ctx.add("$loc 的值类型必须为固定选项 ID 数组")
                }
                null
            } else if (el.isEmpty()) {
                null
            } else {
                val optionIds = field.options.orEmpty().map { it.id }.toSet()
                val chosen = LinkedHashSet<String>()
                var ok = true
                el.forEachIndexed { i, e ->
                    if (e is JsonObject) {
                        ctx.add("$loc 的第 ${i + 1} 项不得为 {\"label\":\"名称\"} 临时对象（子字段选项不可记录时新增）")
                        ok = false
                        return@forEachIndexed
                    }
                    val s = e.stringLiteral()
                    when {
                        s == null -> {
                            ctx.add("$loc 的第 ${i + 1} 项必须为固定选项 ID 字符串")
                            ok = false
                        }
                        s.isEmpty() || s !in optionIds -> {
                            ctx.add("$loc 的子字段选项不存在（optionId=『$s』）")
                            ok = false
                        }
                        !chosen.add(s) -> {
                            ctx.add("$loc 的选项 ID『$s』重复")
                            ok = false
                        }
                    }
                }
                if (ok && chosen.isNotEmpty()) {
                    // 导入后按字段选项顺序规整。
                    val ordered = field.options.orEmpty().map { it.id }.filter { it in chosen }
                    if (ordered.isEmpty()) null else FieldValue.Multi(ordered, emptyList())
                } else {
                    null
                }
            }
        }
        else -> null
    }

    /** 行的「非空」原始判定（用于固定行/行数计数）：存在 itemId/itemName，或 values 中有非空值。 */
    private fun isRawNonBlankRow(row: JsonObject): Boolean {
        if (row["itemId"] != null && row["itemId"] !is JsonNull) return true
        if (row["itemName"] != null && row["itemName"] !is JsonNull) return true
        val vals = row["values"] as? JsonObject ?: return false
        return vals.values.any { isNonEmptyValue(it) }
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
        val id = parseGlobalId(obj, fallback, ctx) ?: return null

        var name: String? = null
        val nameRaw = reqString(obj, "name", fallback, ctx)
        if (nameRaw != null) {
            val trimmed = nameRaw.trim()
            when {
                Naming.hasControlChars(nameRaw) -> ctx.add("$fallback 的提醒名称不能包含换行或控制字符")
                trimmed.isEmpty() -> ctx.add("$fallback 的提醒名称不能为空")
                trimmed.length > 20 -> ctx.add("$fallback 的提醒名称超过 20 个字符")
                !reminderNames.add(Naming.normalizeNameKey(trimmed)) ->
                    ctx.add("提醒名称『$trimmed』重复：同一备份内提醒名称必须唯一（去首尾空格、英文不区分大小写）")
                else -> name = trimmed
            }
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
        if (name == null) return null
        return BackupReminder(
            id = id,
            name = name,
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
        val globalIds = HashSet<String>()
        var totalErrors = 0
            private set

        fun add(message: String) {
            totalErrors++
            if (errors.size < MAX_ERRORS) errors.add(message)
        }
    }

    /**
     * 全局唯一 ID：表单、项目、顶层选项、项目字典条目、记录、提醒、药品、组合、扩展类型。
     * 缺失/非字符串/空串报错；重复报错但继续解析（避免级联缺失错误）。
     */
    private fun parseGlobalId(obj: JsonObject, loc: String, ctx: Ctx): String? {
        if (!obj.containsKey("id")) {
            ctx.add("$loc 缺少 id 字段")
            return null
        }
        val raw = obj["id"].stringLiteral()
        if (raw == null) {
            ctx.add("$loc 的 id 必须为非空字符串")
            return null
        }
        if (raw.isEmpty()) {
            ctx.add("$loc 的 id 不能为空")
            return null
        }
        if (!ctx.globalIds.add(raw)) {
            ctx.add("ID 重复：『$raw』（$loc）；同一备份内表单、项目、选项、项目字典条目、记录、提醒、药品、组合、扩展类型的 ID 必须全局唯一")
        }
        return raw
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

    /** 必填正整数（≥1，仅接受整数字面量）：version / typeVersion。 */
    private fun reqPositiveInt(obj: JsonObject, field: String, loc: String, ctx: Ctx, what: String): Int? {
        if (!obj.containsKey(field)) {
            ctx.add("$loc 缺少 $field 字段")
            return null
        }
        val raw = obj[field].numberLiteral()
        if (raw == null || !INTEGER_LITERAL.matches(raw)) {
            ctx.add("$loc 的 $field（$what）非法：必须为 ≥1 的整数")
            return null
        }
        val n = runCatching { BigDecimal(raw).intValueExact() }.getOrNull()
        if (n == null || n < 1) {
            ctx.add("$loc 的 $field（$what）非法：必须为 ≥1 的整数")
            return null
        }
        return n
    }

    /** `variableRows`（数量可变）：必填布尔；错误信息同时给出中英文名称。 */
    private fun reqVariableRows(obj: JsonObject, loc: String, ctx: Ctx): Boolean? {
        if (!obj.containsKey("variableRows")) {
            ctx.add("$loc 缺少 variableRows（数量可变）字段")
            return null
        }
        val b = obj["variableRows"].boolLiteral()
        if (b == null) {
            ctx.add("$loc 的数量可变（variableRows）必须为布尔值")
            return null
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
     * 缺失、显式 null 返回 null（视为未提供）；类型/范围错误记录错误并返回 null。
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

    /** 临时值名称（仅本次 label / itemName）：1–20 字符；去首尾空格后非空；无换行/控制字符；返回 trim 后值。 */
    private fun parseTempLabel(raw: String, what: String, ctx: Ctx): String? {
        if (Naming.hasControlChars(raw)) {
            ctx.add("${what}不能包含换行或控制字符")
            return null
        }
        val trimmed = raw.trim()
        when {
            trimmed.isEmpty() -> {
                ctx.add("${what}不能为空")
                return null
            }
            trimmed.length > ExtensionLimits.MAX_TEMP_LABEL -> {
                ctx.add("${what}超过 ${ExtensionLimits.MAX_TEMP_LABEL} 个字符")
                return null
            }
        }
        return trimmed
    }

    /**
     * 已知但不适用于当前对象/类型的字段若为「非空值」则拒绝；返回是否产生错误。
     * null、false、空字符串、空数组、空对象视为空；true、非空字符串、任何数字、非空数组/对象视为非空。
     * 未知字段不在此处理（忽略）。
     */
    private fun checkInapplicable(
        obj: JsonObject,
        allowed: Set<String>,
        loc: String,
        ctx: Ctx,
        skip: Set<String> = emptySet(),
    ): Boolean {
        var bad = false
        for ((key, value) in obj) {
            if (key !in allowed && key !in skip && key in KNOWN_FIELDS && isNonEmptyValue(value)) {
                ctx.add("$loc 的字段 $key 不适用于当前对象（应为空或省略）")
                bad = true
            }
        }
        return bad
    }

    /** 已知字段中不适用于当前字段/项目类型的非空值拒绝。 */
    private fun rejectInapplicable(obj: JsonObject, field: String, loc: String, ctx: Ctx, target: String) {
        val e = obj[field] ?: return
        if (isNonEmptyValue(e)) {
            ctx.add("$loc 的 $field 仅适用于$target，当前类型不得设置")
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
