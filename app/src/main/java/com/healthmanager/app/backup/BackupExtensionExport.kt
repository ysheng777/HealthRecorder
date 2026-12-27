package com.healthmanager.app.backup

import com.healthmanager.app.data.db.ExtensionTypeEntity
import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.domain.ExtensionCodec
import com.healthmanager.app.domain.ExtensionField
import com.healthmanager.app.domain.ExtensionItem
import com.healthmanager.app.domain.ExtensionKinds
import com.healthmanager.app.domain.ExtensionLimits
import com.healthmanager.app.domain.ExtensionOption
import com.healthmanager.app.domain.ExtensionSnapshot

/**
 * 扩展类型库/项目快照的导出清洗（PRD 11.3–11.5、11.7.1）。
 *
 * 数据库中的类型/快照若因异常数据不满足 v2 静态约束，直接导出会生成自身无法导入的备份；
 * 本对象把字段/选项/标签/单位/范围/条目/名称清洗为合法值，保证「应用导出的备份一定能被自身导入」。
 * 正常数据不改变内容（仅去首尾空格/控制字符、原顺序、原 ID、原停用状态）。
 *
 * 同一项目快照的清洗结果被 `BackupMapper.toBackupKey`（写 `extension`）与 `RecordProjector`
 * （过滤记录行值）共用，因此记录行中的字段/条目引用与快照始终一致。
 */
internal object ExtensionExport {
    private val RESERVED_TYPE_NAMES = ExtensionLimits.RESERVED_TYPE_NAMES.map { it.lowercase() }.toSet()

    private fun stripControl(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            val code = ch.code
            if (code < 0x20 || code == 0x7F) continue
            sb.append(ch)
        }
        return sb.toString()
    }

    /** 名称/标签清洗：去控制字符、去首尾空格、截断、空回退。 */
    private fun cleanName(raw: String?, fallback: String, maxLen: Int = 20): String {
        if (raw == null) return fallback
        val cleaned = stripControl(raw).trim().take(maxLen)
        return cleaned.ifEmpty { fallback }
    }

    /** 在已用名称集合（规范化：trim+lowercase）中生成唯一名称；超长时截断并追加 ` 2`、` 3`…。 */
    private fun uniqueName(baseRaw: String, used: MutableSet<String>, maxLen: Int = 20): String {
        val base = baseRaw.trim().ifBlank { "项" }.take(maxLen)
        if (used.add(base.lowercase())) return base
        var n = 2
        while (true) {
            val suffix = " $n"
            val cut = base.take((maxLen - suffix.length).coerceAtLeast(1))
            val candidate = (cut + suffix).take(maxLen)
            if (used.add(candidate.lowercase())) return candidate
            n++
        }
    }

    /** 生成容器内唯一的 ID（原 ID 为空/重复时使用）；`prefix` 含项目/类型 ID，尽量降低与正常 ID 冲突的概率。 */
    private fun uniqueId(raw: String?, used: MutableSet<String>, prefix: String): String {
        if (!raw.isNullOrEmpty() && used.add(raw)) return raw
        var n = 0
        while (true) {
            val candidate = "__$prefix-$n"
            if (used.add(candidate)) return candidate
            n++
        }
    }

    private fun validBound(v: Double): Double? {
        if (!v.isFinite() || v < -999999.0 || v > 999999.0) return null
        return canonicalNumber(v)?.toDouble()
    }

    // ------------------------------------------------------------------ project snapshot

    /**
     * 某扩展项目的快照清洗结果（`project.extension`）。非扩展项目或无法解析的快照返回 null。
     * 对异常快照回退为单文本字段快照（保证仍可导出/导入）；正常快照原样保留。
     */
    fun forProject(index: SnapshotIndex, key: KeyEntity): BackupExtension? {
        if (key.type != "extension") return null
        val raw = ExtensionCodec.decodeSnapshot(key.extensionJson) ?: return fallbackProject(key)
        val hint = key.id.ifEmpty { "project" }
        val fields = sanitizeFields(raw.fields, hint)
        val hasDict = fields.any { it.kind == ExtensionKinds.DICTIONARY }
        val rawItems = index.projectItems(key.id).map { ExtensionItem(id = it.id, name = it.name, disabled = it.disabled) }
        val items = if (hasDict) sanitizeItems(rawItems, hint) else emptyList()
        val addMode = if (hasDict) raw.addMode?.takeIf { it in ExtensionLimits.ADD_MODES } ?: "save" else null
        val typeId = raw.typeId.takeIf { it.isNotEmpty() } ?: "missing-type"
        val typeName = cleanName(raw.typeName, "扩展")
        return BackupExtension(
            typeId = typeId,
            typeName = typeName,
            typeVersion = if (raw.typeVersion >= 1) raw.typeVersion else 1,
            variableRows = raw.variableRows,
            fields = fields,
            items = items,
            addMode = addMode,
        )
    }

    private fun fallbackProject(key: KeyEntity): BackupExtension = BackupExtension(
        typeId = "missing-type",
        typeName = cleanName(key.name, "扩展"),
        typeVersion = 1,
        variableRows = true,
        fields = listOf(fallbackTextField("__f-${key.id.ifEmpty { "project" }}-0")),
        items = emptyList(),
        addMode = null,
    )

    private fun fallbackTextField(id: String): ExtensionField =
        ExtensionField(id = id, label = "内容", kind = ExtensionKinds.TEXT, required = false, multiline = false)

    // ------------------------------------------------------------------ type library

    /**
     * 某用户扩展类型的清洗结果（`extensionTypes[]`）。
     *
     * @param [index] 在类型库中的序号（用于名称/ID 回退）
     * @param [usedNames] 已用类型名称（规范化 trim+lowercase），跨类型去重
     */
    fun forType(entity: ExtensionTypeEntity, index: Int, usedNames: MutableSet<String>): BackupExtensionType {
        val hint = entity.id.ifEmpty { "type-$index" }
        val fields = sanitizeFields(ExtensionCodec.decodeFields(entity.fieldsJson), hint)
        val rawName = cleanName(entity.name, NAME_FALLBACK_TYPE)
        // 保留名（药品明细、数字、文本、日期时间、单选、多选）不能作为用户类型名；导出时改名以保证可导入。
        val baseName = if (rawName.lowercase() in RESERVED_TYPE_NAMES) {
            cleanName("$rawName ${index + 2}", NAME_FALLBACK_TYPE)
        } else {
            rawName
        }
        val name = uniqueName(baseName, usedNames)
        val created = entity.createdAt
        val updated = if (entity.updatedAt < created) created else entity.updatedAt
        return BackupExtensionType(
            id = entity.id.ifEmpty { "__type-$index" },
            name = name,
            version = if (entity.version >= 1) entity.version else 1,
            variableRows = entity.variableRows,
            fields = fields,
            createdAt = created,
            updatedAt = updated,
        )
    }

    // ------------------------------------------------------------------ fields

    /** 清洗字段列表：1–8 个、字段 ID/标签容器内唯一、字典字段 ≤1、子选项 1–20、单位/范围/多行合法。 */
    private fun sanitizeFields(rawFields: List<ExtensionField>, hint: String): List<ExtensionField> {
        val fieldIds = HashSet<String>()
        val fieldLabels = HashSet<String>()
        val out = ArrayList<ExtensionField>(8)
        var seenDictionary = false
        for ((index, raw) in rawFields.take(ExtensionLimits.MAX_FIELDS).withIndex()) {
            val id = uniqueId(raw.id, fieldIds, "f-$hint-$index")
            val label = uniqueName(cleanName(raw.label, "字段${index + 1}"), fieldLabels)
            var kind = raw.kind
            if (kind !in ExtensionKinds.ALL) kind = ExtensionKinds.TEXT
            if (kind == ExtensionKinds.DICTIONARY && seenDictionary) kind = ExtensionKinds.TEXT
            val field: ExtensionField = when (kind) {
                ExtensionKinds.DICTIONARY -> {
                    seenDictionary = true
                    ExtensionField(id = id, label = label, kind = kind, required = raw.required)
                }
                ExtensionKinds.NUMBER -> {
                    var min = raw.min?.let { validBound(it) }
                    var max = raw.max?.let { validBound(it) }
                    if (min != null && max != null && min > max) {
                        min = null
                        max = null
                    }
                    ExtensionField(
                        id = id,
                        label = label,
                        kind = kind,
                        required = raw.required,
                        unit = cleanName(raw.unit, "", ExtensionLimits.MAX_UNIT).ifEmpty { null },
                        min = min,
                        max = max,
                    )
                }
                ExtensionKinds.TEXT -> ExtensionField(
                    id = id,
                    label = label,
                    kind = kind,
                    required = raw.required,
                    multiline = raw.multiline == true,
                )
                ExtensionKinds.DATETIME -> ExtensionField(id = id, label = label, kind = kind, required = raw.required)
                ExtensionKinds.SINGLE_SELECT, ExtensionKinds.MULTI_SELECT -> ExtensionField(
                    id = id,
                    label = label,
                    kind = kind,
                    required = raw.required,
                    options = sanitizeFieldOptions(raw.options.orEmpty(), "$hint-$index"),
                )
                else -> fallbackTextField(id)
            }
            out.add(field)
        }
        if (out.isEmpty()) {
            // 异常快照/类型无字段：回退为 1 个合法文本字段。
            out.add(fallbackTextField("__f-$hint-0"))
        }
        return out
    }

    /** 清洗子字段选项：1–20 个、ID 字段内唯一（为空/重复时生成）、标签唯一、无停用。 */
    private fun sanitizeFieldOptions(rawOptions: List<ExtensionOption>, hint: String): List<ExtensionOption> {
        val optionIds = HashSet<String>()
        val labels = HashSet<String>()
        val out = ArrayList<ExtensionOption>(ExtensionLimits.MAX_CHILD_OPTIONS)
        for ((index, raw) in rawOptions.take(ExtensionLimits.MAX_CHILD_OPTIONS).withIndex()) {
            val id = uniqueId(raw.id, optionIds, "o-$hint-$index")
            val label = uniqueName(cleanName(raw.label, "选项${index + 1}"), labels)
            out.add(ExtensionOption(id = id, label = label))
        }
        if (out.isEmpty()) {
            val fallbackId = uniqueId(null, optionIds, "o-$hint-0")
            out.add(ExtensionOption(id = fallbackId, label = "选项1"))
        }
        return out
    }

    // ------------------------------------------------------------------ project dictionary items

    /** 清洗项目字典条目：0–200 个、ID 唯一（为空/重复时生成）、名称唯一、保留停用状态。 */
    private fun sanitizeItems(rawItems: List<ExtensionItem>, hint: String): List<ExtensionItem> {
        val ids = HashSet<String>()
        val names = HashSet<String>()
        val out = ArrayList<ExtensionItem>(rawItems.size.coerceAtMost(ExtensionLimits.MAX_ITEMS))
        for ((index, raw) in rawItems.take(ExtensionLimits.MAX_ITEMS).withIndex()) {
            val id = uniqueId(raw.id, ids, "i-$hint-$index")
            val name = uniqueName(cleanName(raw.name, "条目${index + 1}"), names)
            out.add(ExtensionItem(id = id, name = name, disabled = raw.disabled))
        }
        return out
    }
}
