package com.healthmanager.app.backup

import com.healthmanager.app.domain.ExtensionField
import com.healthmanager.app.domain.ExtensionKinds
import com.healthmanager.app.domain.FieldValue
import com.healthmanager.app.domain.KeyTypes
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * 备份 JSON 编码器（PRD v1.3 第 11 章 / 附录 B、C；formatVersion 2）。
 *
 * 输出为紧凑格式（无多余空白、无 BOM），字段顺序按 11.2 与 11.3–11.5 的表/示例顺序：
 * 顶层固定为 `format, formatVersion, scope, includesData, exportedAt, appVersion,
 * extensionTypes, forms, records, reminders`；
 * 数值使用规范十进制（最多 2 位小数、无科学计数法、整数不带 `.0`）；
 * 空值/默认值省略（`required`、扩展 `fields[].multiline`、基础单/多选 `addMode` 始终写出；
 * `timeProjectId` 显式写 null；`presetType` 为 null 时省略；记录值中空字符串/空数组/空行/空值省略）；
 * 字符串严格转义（含控制字符、孤立代理项）。
 */
internal object BackupJson {
    fun encode(data: BackupData): String {
        val formsById = data.forms.associateBy { it.id }
        val root = JObj()
        root.addStr("format", BACKUP_FORMAT)
        root.addRaw("formatVersion", BACKUP_FORMAT_VERSION.toString())
        root.addStr("scope", data.scope)
        root.addBool("includesData", data.includesData)
        root.addStr("exportedAt", data.exportedAt)
        root.addStr("appVersion", data.appVersion)

        val typesArr = JArr()
        for (type in data.extensionTypes) typesArr.addObj(encodeExtensionType(type))
        root.addArr("extensionTypes", typesArr)

        val formsArr = JArr()
        for (form in data.forms) formsArr.addObj(encodeForm(form))
        root.addArr("forms", formsArr)

        val recordsArr = JArr()
        for (record in data.records) {
            val form = formsById[record.formId] ?: continue
            recordsArr.addObj(encodeRecord(record, form))
        }
        root.addArr("records", recordsArr)

        val remindersArr = JArr()
        for (reminder in data.reminders) remindersArr.addObj(encodeReminder(reminder))
        root.addArr("reminders", remindersArr)

        return root.build()
    }

    // ---------------------------------------------------------------- extension type library

    private fun encodeExtensionType(type: BackupExtensionType): JObj {
        val o = JObj()
        o.addStr("id", type.id)
        o.addStr("name", type.name)
        o.addRaw("version", type.version.toString())
        o.addBool("variableRows", type.variableRows)
        val fieldsArr = JArr()
        for (field in type.fields) fieldsArr.addObj(encodeExtensionField(field))
        o.addArr("fields", fieldsArr)
        o.addStr("createdAt", isoMillisAt(type.createdAt))
        o.addStr("updatedAt", isoMillisAt(type.updatedAt))
        return o
    }

    /** 字段对象（类型库与项目快照共用，PRD 11.4）：id,label,kind,required,[unit],[min],[max],[multiline],[options]。 */
    private fun encodeExtensionField(field: ExtensionField): JObj {
        val o = JObj()
        o.addStr("id", field.id)
        o.addStr("label", field.label)
        o.addStr("kind", field.kind)
        o.addBool("required", field.required)
        when (field.kind) {
            ExtensionKinds.NUMBER -> {
                field.unit?.let { o.addStr("unit", it) }
                field.min?.let { canonicalNumber(it) }?.let { o.addRaw("min", it) }
                field.max?.let { canonicalNumber(it) }?.let { o.addRaw("max", it) }
            }
            ExtensionKinds.TEXT -> o.addBool("multiline", field.multiline == true)
            ExtensionKinds.SINGLE_SELECT, ExtensionKinds.MULTI_SELECT -> {
                val opts = JArr()
                for (option in field.options.orEmpty()) {
                    val opt = JObj()
                    opt.addStr("id", option.id)
                    opt.addStr("label", option.label)
                    opts.addObj(opt)
                }
                o.addArr("options", opts)
            }
            else -> Unit // dictionary / datetime：无附加配置
        }
        return o
    }

    // ---------------------------------------------------------------- form / project

    private fun encodeForm(form: BackupForm): JObj {
        val o = JObj()
        o.addStr("id", form.id)
        o.addStr("name", form.name)
        o.addStr("icon", form.icon)
        form.presetType?.let { o.addStr("presetType", it) }
        if (form.timeKeyId != null) o.addStr("timeProjectId", form.timeKeyId) else o.addNull("timeProjectId")
        o.addStr("createdAt", isoMillisAt(form.createdAt))
        o.addStr("updatedAt", isoMillisAt(form.updatedAt))

        val projectsArr = JArr()
        for (project in form.keys) projectsArr.addObj(encodeProject(project))
        o.addArr("projects", projectsArr)

        val drugsArr = JArr()
        for (drug in form.drugs) {
            val d = JObj()
            d.addStr("id", drug.id)
            d.addStr("name", drug.name)
            d.addStr("unit", drug.unit)
            canonicalQuantity(drug.defaultQuantity ?: Double.NaN)?.let { d.addRaw("defaultQuantity", it) }
            if (drug.disabled) d.addBool("disabled", true)
            drugsArr.addObj(d)
        }
        o.addArr("drugs", drugsArr)

        val combosArr = JArr()
        for (combo in form.combos) {
            val c = JObj()
            c.addStr("id", combo.id)
            c.addStr("name", combo.name)
            val itemsArr = JArr()
            for (item in combo.items) {
                val q = canonicalQuantity(item.quantity) ?: continue
                val it = JObj()
                it.addStr("drugId", item.drugId)
                it.addRaw("quantity", q)
                itemsArr.addObj(it)
            }
            c.addArr("items", itemsArr)
            combosArr.addObj(c)
        }
        o.addArr("combos", combosArr)
        return o
    }

    /** 项目对象（PRD 11.5.2）：id,name,type,required,[hint],[unit],[multiline],[min],[max],[options],[addMode],[extension]。 */
    private fun encodeProject(project: BackupKey): JObj {
        val o = JObj()
        o.addStr("id", project.id)
        o.addStr("name", project.name)
        o.addStr("type", project.type)
        o.addBool("required", project.required)
        project.hint?.let { o.addStr("hint", it) }
        when (project.type) {
            KeyTypes.NUMBER -> {
                project.unit?.let { o.addStr("unit", it) }
                project.min?.let { canonicalNumber(it) }?.let { o.addRaw("min", it) }
                project.max?.let { canonicalNumber(it) }?.let { o.addRaw("max", it) }
            }
            KeyTypes.TEXT -> o.addBool("multiline", project.multiline)
            KeyTypes.SINGLE_SELECT, KeyTypes.MULTI_SELECT -> {
                val optionsArr = JArr()
                for (option in project.options) {
                    val opt = JObj()
                    opt.addStr("id", option.id)
                    opt.addStr("label", option.label)
                    if (option.disabled) opt.addBool("disabled", true)
                    optionsArr.addObj(opt)
                }
                o.addArr("options", optionsArr)
                // 导出始终写出 addMode（PRD 11.5.2）。
                o.addStr("addMode", project.addMode ?: "save")
            }
            KeyTypes.EXTENSION -> {
                project.extension?.let { o.addObj("extension", encodeExtension(it)) }
            }
            else -> Unit // datetime / drug_items：仅 required/hint
        }
        return o
    }

    /** 扩展项目快照（PRD 11.5.3）：typeId,typeName,typeVersion,variableRows,fields,items,[addMode]。 */
    private fun encodeExtension(ext: BackupExtension): JObj {
        val o = JObj()
        o.addStr("typeId", ext.typeId)
        o.addStr("typeName", ext.typeName)
        o.addRaw("typeVersion", ext.typeVersion.toString())
        o.addBool("variableRows", ext.variableRows)
        val fieldsArr = JArr()
        for (field in ext.fields) fieldsArr.addObj(encodeExtensionField(field))
        o.addArr("fields", fieldsArr)
        val itemsArr = JArr()
        for (item in ext.items) {
            val it = JObj()
            it.addStr("id", item.id)
            it.addStr("name", item.name)
            if (item.disabled) it.addBool("disabled", true)
            itemsArr.addObj(it)
        }
        o.addArr("items", itemsArr)
        if (ext.hasDictionary) o.addStr("addMode", ext.addMode ?: "save")
        return o
    }

    // ---------------------------------------------------------------- record / values

    private fun encodeRecord(record: BackupRecord, form: BackupForm): JObj {
        val o = JObj()
        o.addStr("id", record.id)
        o.addStr("formId", record.formId)
        o.addStr("createdAt", isoMillisAt(record.createdAt))
        o.addStr("updatedAt", isoMillisAt(record.updatedAt))
        val valuesObj = JObj()
        // 按项目顺序输出；记录中不属于当前表单/无有效值的项目省略。
        for (project in form.keys) {
            val value = record.values[project.id] ?: continue
            val encoded = encodeValue(value, project, form) ?: continue
            valuesObj.addRaw(project.id, encoded)
        }
        o.addObj("values", valuesObj)
        return o
    }

    /**
     * 记录值导出编码（PRD 11.6.3 / 11.6.4）；空值/空数组/全空行/无法解析的引用返回 null（省略该键）。
     * 导出前再次做一致性过滤，保证应用导出的备份可被自身导入。
     */
    private fun encodeValue(value: FieldValue, project: BackupKey, form: BackupForm): String? = when (value) {
        is FieldValue.Num -> canonicalNumber(value.value)
        is FieldValue.Text -> if (value.value.isEmpty()) null else quote(value.value)
        is FieldValue.DateTime -> if (value.value.isEmpty()) null else quote(value.value)
        is FieldValue.Single -> when {
            value.isTemp -> sanitizeTempLabel(value.tempLabel)?.let { tempLabelJson(it) }
            value.optionId.isNotEmpty() && project.options.any { it.id == value.optionId } -> quote(value.optionId)
            else -> null
        }
        is FieldValue.Multi -> {
            val chosen = value.optionIds.toSet()
            val savedIds = project.options.map { it.id }.filter { it in chosen }
            val tempLabels = LinkedHashSet<String>()
            val seenTemp = HashSet<String>()
            for (raw in value.tempLabels) {
                val label = sanitizeTempLabel(raw) ?: continue
                if (seenTemp.add(sanitizeTempKey(label))) tempLabels.add(label)
            }
            if (savedIds.isEmpty() && tempLabels.isEmpty()) {
                null
            } else {
                val arr = JArr()
                savedIds.forEach { arr.addStr(it) }
                tempLabels.forEach { arr.addRaw(tempLabelJson(it)) }
                arr.build()
            }
        }
        is FieldValue.Drugs -> {
            val arr = JArr()
            val seenDrugs = HashSet<String>()
            for (item in value.items) {
                if (arr.count >= 30) break
                if (!seenDrugs.add(item.drugId)) continue
                val drug = form.drugs.firstOrNull { it.id == item.drugId } ?: continue
                val q = canonicalQuantity(item.quantity) ?: continue
                val obj = JObj()
                obj.addStr("drugId", item.drugId)
                if (drug.name.isNotEmpty()) obj.addStr("drugName", drug.name)
                obj.addRaw("quantity", q)
                if (drug.unit.isNotEmpty()) obj.addStr("unit", drug.unit)
                arr.addObj(obj)
            }
            if (arr.isEmpty) null else arr.build()
        }
        is FieldValue.Extension -> {
            val ext = project.extension ?: return null
            encodeExtensionValue(value, ext)
        }
    }

    /** 扩展行数组编码（PRD 11.6.4）：行按顺序；空行/空值省略；固定行最多 1 个非空行；最多 30 行。 */
    private fun encodeExtensionValue(value: FieldValue.Extension, ext: BackupExtension): String? {
        val maxRows = if (ext.variableRows) 30 else 1
        val fields = ext.fields
        val fieldById = fields.associateBy { it.id }
        val itemIds = ext.items.map { it.id }.toSet()
        val arr = JArr()
        var nonBlank = 0
        for (row in value.rows) {
            if (nonBlank >= maxRows) break
            val rowObj = JObj()
            var hasContent = false
            if (ext.hasDictionary) {
                val itemId = row.itemId?.takeIf { it.isNotEmpty() && it in itemIds }
                val itemName = if (itemId == null) sanitizeTempLabel(row.itemName) else null
                if (itemId != null) {
                    rowObj.addStr("itemId", itemId)
                    hasContent = true
                } else if (itemName != null) {
                    rowObj.addStr("itemName", itemName)
                    hasContent = true
                }
            }
            val valuesObj = JObj()
            var hasValues = false
            for (field in fields) {
                if (field.kind == ExtensionKinds.DICTIONARY) continue
                val fieldValue = row.values[field.id] ?: continue
                val encoded = encodeExtensionFieldValue(field, fieldValue) ?: continue
                valuesObj.addRaw(field.id, encoded)
                hasValues = true
            }
            if (!hasContent && !hasValues) continue // 空行不导出
            if (hasValues) rowObj.addObj("values", valuesObj)
            arr.addRaw(rowObj.build())
            nonBlank++
        }
        if (arr.isEmpty) return null
        return arr.build()
    }

    /** 行内非字典字段值编码：子字段单选/多选只允许固定选项 ID（无临时值）。 */
    private fun encodeExtensionFieldValue(field: ExtensionField, value: FieldValue): String? = when (field.kind) {
        ExtensionKinds.NUMBER -> (value as? FieldValue.Num)?.let { canonicalNumber(it.value) }
        ExtensionKinds.TEXT -> (value as? FieldValue.Text)?.value?.takeIf { it.isNotEmpty() }?.let { quote(it) }
        ExtensionKinds.DATETIME -> (value as? FieldValue.DateTime)?.value
            ?.takeIf { it.isNotEmpty() && parseIsoStrict(it) != null }?.let { quote(it) }
        ExtensionKinds.SINGLE_SELECT -> {
            val id = (value as? FieldValue.Single)?.takeIf { !it.isTemp }?.optionId
            if (id != null && id.isNotEmpty() && field.options.orEmpty().any { it.id == id }) quote(id) else null
        }
        ExtensionKinds.MULTI_SELECT -> {
            val multi = value as? FieldValue.Multi ?: return null
            val ids = multi.optionIds.toSet()
            val ordered = field.options.orEmpty().map { it.id }.filter { it in ids }
            if (ordered.isEmpty()) null else JArr().also { a -> ordered.forEach { a.addStr(it) } }.build()
        }
        else -> null
    }

    private fun encodeReminder(reminder: BackupReminder): JObj {
        val o = JObj()
        o.addStr("id", reminder.id)
        o.addStr("name", reminder.name)
        if (reminder.formId != null) o.addStr("formId", reminder.formId) else o.addNull("formId")
        val timesArr = JArr()
        reminder.times.forEach { timesArr.addStr(it) }
        o.addArr("times", timesArr)
        val weekdaysArr = JArr()
        reminder.weekdays.forEach { weekdaysArr.addRaw(it.toString()) }
        o.addArr("weekdays", weekdaysArr)
        o.addBool("enabled", reminder.enabled)
        o.addStr("createdAt", isoMillisAt(reminder.createdAt))
        o.addStr("updatedAt", isoMillisAt(reminder.updatedAt))
        return o
    }

    // ---------------------------------------------------------------- helpers

    /** 临时值标签清理：去控制字符、去首尾空格、截断 20；空返回 null。 */
    internal fun sanitizeTempLabel(raw: String?): String? {
        if (raw == null) return null
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            val code = ch.code
            if (code < 0x20 || code == 0x7F) continue
            sb.append(ch)
        }
        val trimmed = sb.toString().trim().take(20)
        return trimmed.ifEmpty { null }
    }

    /** 临时标签比较键：去首尾空格、英文不区分大小写。 */
    internal fun sanitizeTempKey(label: String): String = label.trim().lowercase()

    private fun tempLabelJson(label: String): String = "{\"label\":" + quote(label) + "}"

    fun encodeStringArray(values: List<String>): String = JArr().also { arr -> values.forEach { arr.addStr(it) } }.build()

    fun encodeIntArray(values: List<Int>): String = JArr().also { arr -> values.forEach { arr.addRaw(it.toString()) } }.build()

    /** JSON 字符串字面量：转义 `"`、`\`、控制字符与孤立代理项；其余字符（含中文）原样输出。 */
    fun quote(raw: String): String {
        val sb = StringBuilder(raw.length + 2)
        sb.append('"')
        var i = 0
        while (i < raw.length) {
            val c = raw[i]
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c == '\b' -> sb.append("\\b")
                c == '\u000C' -> sb.append("\\f")
                c == '\n' -> sb.append("\\n")
                c == '\r' -> sb.append("\\r")
                c == '\t' -> sb.append("\\t")
                c.code < 0x20 -> sb.append("\\u").append(hex4(c.code))
                Character.isHighSurrogate(c) -> {
                    if (i + 1 < raw.length && Character.isLowSurrogate(raw[i + 1])) {
                        sb.append(c).append(raw[i + 1])
                        i++
                    } else {
                        sb.append("\\u").append(hex4(c.code))
                    }
                }
                Character.isLowSurrogate(c) -> sb.append("\\u").append(hex4(c.code))
                else -> sb.append(c)
            }
            i++
        }
        sb.append('"')
        return sb.toString()
    }

    private fun hex4(code: Int): String {
        val digits = "0123456789abcdef"
        return buildString(4) {
            append(digits[(code shr 12) and 0xF])
            append(digits[(code shr 8) and 0xF])
            append(digits[(code shr 4) and 0xF])
            append(digits[code and 0xF])
        }
    }

    // ---------------------------------------------------------------- tiny builders

    private class JObj {
        private val parts = ArrayList<String>(8)

        fun addRaw(key: String, rawJson: String) {
            parts.add(quote(key) + ":" + rawJson)
        }

        fun addStr(key: String, value: String) = addRaw(key, quote(value))
        fun addBool(key: String, value: Boolean) = addRaw(key, if (value) "true" else "false")
        fun addNull(key: String) = addRaw(key, "null")
        fun addObj(key: String, value: JObj) = addRaw(key, value.build())
        fun addArr(key: String, value: JArr) = addRaw(key, value.build())

        fun build(): String = parts.joinToString(separator = ",", prefix = "{", postfix = "}")
    }

    private class JArr {
        private val parts = ArrayList<String>(8)
        val isEmpty: Boolean get() = parts.isEmpty()
        val count: Int get() = parts.size

        fun addRaw(rawJson: String) {
            parts.add(rawJson)
        }

        fun addStr(value: String) = addRaw(quote(value))
        fun addObj(value: JObj) = addRaw(value.build())

        fun build(): String = parts.joinToString(separator = ",", prefix = "[", postfix = "]")
    }
}

/**
 * 提醒时间/星期列的存储编码：紧凑 JSON 数组（与 reminder 模块约定一致）。
 * 读取时容错逗号/空白分隔的旧格式。
 */
internal object ReminderCodec {
    private val json = Json { isLenient = false }

    fun encodeTimes(times: List<String>): String = BackupJson.encodeStringArray(times)

    fun encodeWeekdays(weekdays: List<Int>): String = BackupJson.encodeIntArray(weekdays)

    fun decodeTimes(raw: String): List<String> {
        val tree = runCatching { json.parseToJsonElement(raw) }.getOrNull()
        if (tree is JsonArray) {
            return tree.mapNotNull { el ->
                val p = el as? JsonPrimitive
                if (p != null && p !is JsonNull && p.isString) p.content else null
            }
        }
        return raw.split(',', ';', ' ', '\n', '\t').map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun decodeWeekdays(raw: String): List<Int> {
        val tree = runCatching { json.parseToJsonElement(raw) }.getOrNull()
        if (tree is JsonArray) {
            return tree.mapNotNull { el ->
                val p = el as? JsonPrimitive
                if (p == null || p is JsonNull || p.isString) null else p.content.trim().toIntOrNull()
            }
        }
        return raw.split(',', ';', ' ', '\n', '\t').mapNotNull { it.trim().toIntOrNull() }
    }
}
