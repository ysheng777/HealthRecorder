package com.healthmanager.app.domain

import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.data.db.ProjectItemEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.math.BigDecimal
import java.util.UUID

/** 扩展类型/扩展项目相关常量（PRD v1.3 第 4 章）。 */
object ExtensionLimits {
    const val MAX_TYPES = 50
    const val MAX_FIELDS = 8
    const val MAX_DICTIONARY_FIELDS = 1
    const val MAX_CHILD_OPTIONS = 20
    const val MAX_ITEMS = 200
    const val MAX_ROWS = 30
    const val MAX_LABEL = 20
    const val MAX_UNIT = 16
    const val MAX_HINT = 40
    const val MAX_TEMP_LABEL = 20

    val RESERVED_TYPE_NAMES = setOf("药品明细", "数字", "文本", "日期时间", "单选", "多选")
    val ADD_MODES = setOf("save", "temp", "forbid")
}

/** 扩展字段类型（PRD 4.5.2）。 */
object ExtensionKinds {
    const val DICTIONARY = "dictionary"
    const val NUMBER = "number"
    const val TEXT = "text"
    const val DATETIME = "datetime"
    const val SINGLE_SELECT = "single_select"
    const val MULTI_SELECT = "multi_select"

    val ALL = listOf(DICTIONARY, NUMBER, TEXT, DATETIME, SINGLE_SELECT, MULTI_SELECT)
    val SELECTS = setOf(SINGLE_SELECT, MULTI_SELECT)

    fun label(kind: String): String = when (kind) {
        DICTIONARY -> "字典条目"
        NUMBER -> "数字"
        TEXT -> "文本"
        DATETIME -> "日期时间"
        SINGLE_SELECT -> "单选"
        MULTI_SELECT -> "多选"
        else -> kind
    }
}

@Serializable
data class ExtensionOption(
    val id: String,
    val label: String,
)

@Serializable
data class ExtensionField(
    val id: String,
    val label: String,
    val kind: String,
    val required: Boolean = false,
    val unit: String? = null,
    val min: Double? = null,
    val max: Double? = null,
    val multiline: Boolean? = null,
    val options: List<ExtensionOption>? = null,
)

/** 项目快照（typeVersion + fields）；项目字典条目独立存于 project_items。 */
@Serializable
data class ExtensionSnapshot(
    val typeId: String,
    val typeName: String,
    val typeVersion: Int,
    val variableRows: Boolean,
    val fields: List<ExtensionField>,
    val addMode: String? = null,
) {
    val dictionaryField: ExtensionField? get() = fields.firstOrNull { it.kind == ExtensionKinds.DICTIONARY }
    val hasDictionary: Boolean get() = dictionaryField != null
}

@Serializable
data class ExtensionItem(
    val id: String,
    val name: String,
    val disabled: Boolean = false,
)

/** 扩展项目快照 + 项目字典条目（用于校验、展示、导出）。 */
data class ExtensionProjectConfig(
    val snapshot: ExtensionSnapshot,
    val items: List<ProjectItemEntity>,
) {
    val dictionaryField: ExtensionField? get() = snapshot.dictionaryField
    val hasDictionary: Boolean get() = snapshot.hasDictionary
    val fieldById: Map<String, ExtensionField> get() = snapshot.fields.associateBy { it.id }
    val itemById: Map<String, ProjectItemEntity> get() = items.associateBy { it.id }

    fun effectiveAddMode(key: KeyEntity): String? {
        if (!hasDictionary) return null
        return key.addMode.takeIf { it in ExtensionLimits.ADD_MODES } ?: "save"
    }
}

/** 扩展类型库实体在领域层的视图。 */
data class ExtensionTypeDefinition(
    val id: String,
    val name: String,
    val version: Int,
    val variableRows: Boolean,
    val fields: List<ExtensionField>,
    val createdAt: Long,
    val updatedAt: Long,
)

data class ExtensionTypeUsage(
    val projectCount: Int = 0,
    val oldVersionCount: Int = 0,
    val upgradeableCount: Int = 0,
    val newerVersionCount: Int = 0,
)

data class ExtensionUpgradeInfo(
    val typeId: String,
    val typeName: String,
    val currentVersion: Int,
    val latestVersion: Int?,
    val sourceInstalled: Boolean,
    val recordCount: Int,
    val recordValueCount: Int,
    val canUpgrade: Boolean,
    val reason: String? = null,
)

/** 扩展类型/项目快照的编解码（DB 与类型库共用；备份由 BackupJson 单独输出契约字段）。 */
object ExtensionCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }
    private val fieldsSerializer = ListSerializer(ExtensionField.serializer())

    fun encodeFields(fields: List<ExtensionField>): String = json.encodeToString(fieldsSerializer, fields)

    fun decodeFields(raw: String?): List<ExtensionField> =
        raw?.let { runCatching { json.decodeFromString(fieldsSerializer, it) }.getOrNull() } ?: emptyList()

    fun encodeSnapshot(snapshot: ExtensionSnapshot): String =
        json.encodeToString(ExtensionSnapshot.serializer(), snapshot)

    fun decodeSnapshot(raw: String?): ExtensionSnapshot? =
        raw?.let { runCatching { json.decodeFromString(ExtensionSnapshot.serializer(), it) }.getOrNull() }

    fun encodeSnapshotForDb(snapshot: ExtensionSnapshot, addMode: String?): String =
        encodeSnapshot(if (snapshot.hasDictionary) snapshot.copy(addMode = addMode ?: "save") else snapshot.copy(addMode = null))
}

/** 扩展类型/项目/字典的纯领域规则；不依赖 Android。 */
object ExtensionLogic {
    private val numberRegex = Regex("""^-?\d+(\.\d{1,2})?$""")

    fun hasControl(raw: String): Boolean = Naming.hasControlChars(raw) || raw.contains('\n') || raw.contains('\r')

    fun isValidAddMode(mode: String?): Boolean = mode == null || mode in ExtensionLimits.ADD_MODES

    fun validateTypeName(
        raw: String,
        existingNames: List<String>,
        currentName: String? = null,
    ): String? {
        if (hasControl(raw)) return "扩展类型名称不能包含换行或控制字符"
        val name = raw.trim()
        if (name.isEmpty()) return "请输入扩展类型名称"
        if (name.length > ExtensionLimits.MAX_LABEL) return "扩展类型名称最多 ${ExtensionLimits.MAX_LABEL} 个字符"
        if (name in ExtensionLimits.RESERVED_TYPE_NAMES) return "该名称为保留名称，请换一个名称"
        val others = existingNames.filter { it.trim().lowercase() != currentName?.trim()?.lowercase() }
        if (others.any { it.trim().lowercase() == name.lowercase() }) return "已有同名扩展类型"
        return null
    }

    /** 校验字段列表（类型库设计与保存共用）；返回首个错误或 null。 */
    fun validateFields(fields: List<ExtensionField>): String? {
        if (fields.isEmpty()) return "请至少添加 1 个字段"
        if (fields.size > ExtensionLimits.MAX_FIELDS) return "最多添加 ${ExtensionLimits.MAX_FIELDS} 个字段"
        if (fields.map { it.id }.toSet().size != fields.size) return "字段 ID 重复"
        if (fields.any { it.id.isBlank() }) return "字段 ID 不能为空"
        val labels = HashSet<String>()
        var dictionaryCount = 0
        for (field in fields) {
            if (hasControl(field.label)) return "字段名称不能包含换行或控制字符"
            val label = field.label.trim()
            if (label.isEmpty()) return "请输入字段名称"
            if (label.length > ExtensionLimits.MAX_LABEL) return "字段名称最多 ${ExtensionLimits.MAX_LABEL} 个字符"
            if (!labels.add(label.lowercase())) return "已有同名字段"
            if (field.kind !in ExtensionKinds.ALL) return "字段类型不合法"
            when (field.kind) {
                ExtensionKinds.DICTIONARY -> {
                    dictionaryCount++
                    if (dictionaryCount > ExtensionLimits.MAX_DICTIONARY_FIELDS) return "每个扩展类型最多 1 个字典条目字段"
                    if (!field.unit.isNullOrBlank() || field.min != null || field.max != null ||
                        field.multiline == true || !field.options.isNullOrEmpty()
                    ) {
                        return "字典条目字段不能配置单位、范围、多行或选项"
                    }
                }
                ExtensionKinds.NUMBER -> {
                    val unit = field.unit?.trim().orEmpty()
                    if (unit.length > ExtensionLimits.MAX_UNIT) return "单位最多 ${ExtensionLimits.MAX_UNIT} 个字符"
                    if (hasControl(unit)) return "单位不能包含换行或控制字符"
                    if (field.min != null && !validNumberBound(field.min)) return "最小值需为 -999999 至 999999 之间、最多 2 位小数的数字"
                    if (field.max != null && !validNumberBound(field.max)) return "最大值需为 -999999 至 999999 之间、最多 2 位小数的数字"
                    if (field.min != null && field.max != null && field.min > field.max) return "最小值不能大于最大值"
                    if (field.multiline == true || !field.options.isNullOrEmpty()) return "数字字段不能配置多行或选项"
                }
                ExtensionKinds.TEXT -> {
                    if (!field.unit.isNullOrBlank() || field.min != null || field.max != null || !field.options.isNullOrEmpty()) {
                        return "文本字段不能配置单位、范围或选项"
                    }
                }
                ExtensionKinds.DATETIME -> {
                    if (!field.unit.isNullOrBlank() || field.min != null || field.max != null ||
                        field.multiline == true || !field.options.isNullOrEmpty()
                    ) {
                        return "日期时间字段不能配置单位、范围、多行或选项"
                    }
                }
                ExtensionKinds.SINGLE_SELECT, ExtensionKinds.MULTI_SELECT -> {
                    if (!field.unit.isNullOrBlank() || field.min != null || field.max != null || field.multiline == true) {
                        return "单选/多选字段不能配置单位、范围或多行"
                    }
                    val opts = field.options.orEmpty()
                    if (opts.isEmpty()) return "请至少添加 1 个选项"
                    if (opts.size > ExtensionLimits.MAX_CHILD_OPTIONS) return "最多添加 ${ExtensionLimits.MAX_CHILD_OPTIONS} 个选项"
                    if (opts.map { it.id }.toSet().size != opts.size || opts.any { it.id.isBlank() }) return "子选项 ID 不合法"
                    val optLabels = HashSet<String>()
                    for (opt in opts) {
                        if (hasControl(opt.label)) return "选项名称不能包含换行或控制字符"
                        val ol = opt.label.trim()
                        if (ol.isEmpty()) return "请输入选项名称"
                        if (ol.length > ExtensionLimits.MAX_LABEL) return "选项名称最多 ${ExtensionLimits.MAX_LABEL} 个字符"
                        if (!optLabels.add(ol.lowercase())) return "已有同名选项"
                    }
                }
            }
        }
        return null
    }

    private fun validNumberBound(v: Double): Boolean {
        if (!v.isFinite() || v < -999999.0 || v > 999999.0) return false
        return BigDecimal.valueOf(v).stripTrailingZeros().scale() <= 2
    }

    /** 规范化字段的不适用属性并补齐缺失 ID（设计器草稿 -> 存储）。 */
    fun normalizeFields(fields: List<ExtensionField>): List<ExtensionField> =
        fields.map { f ->
            val id = f.id.ifBlank { UUID.randomUUID().toString() }
            val label = f.label.trim()
            when (f.kind) {
                ExtensionKinds.DICTIONARY -> ExtensionField(id = id, label = label, kind = f.kind, required = f.required)
                ExtensionKinds.NUMBER -> ExtensionField(
                    id = id, label = label, kind = f.kind, required = f.required,
                    unit = f.unit?.trim()?.takeIf { it.isNotEmpty() },
                    min = f.min, max = f.max,
                )
                ExtensionKinds.TEXT -> ExtensionField(
                    id = id, label = label, kind = f.kind, required = f.required,
                    multiline = if (f.multiline == true) true else null,
                )
                ExtensionKinds.DATETIME -> ExtensionField(id = id, label = label, kind = f.kind, required = f.required)
                ExtensionKinds.SINGLE_SELECT, ExtensionKinds.MULTI_SELECT -> ExtensionField(
                    id = id, label = label, kind = f.kind, required = f.required,
                    options = f.options.orEmpty().map { o ->
                        o.copy(id = o.id.ifBlank { UUID.randomUUID().toString() }, label = o.label.trim())
                    },
                )
                else -> f.copy(id = id, label = label)
            }
        }

    /** 字段级校验（设计器弹层）；返回首个错误或 null。 */
    fun validateField(field: ExtensionField, siblings: List<ExtensionField>, editingId: String? = null): String? {
        val others = siblings.filter { it.id != (editingId ?: field.id) }
        if (field.id in others.map { it.id }) return "字段 ID 重复"
        return validateFields(others + field)
    }

    fun snapshotFromType(type: ExtensionTypeDefinition): ExtensionSnapshot = ExtensionSnapshot(
        typeId = type.id,
        typeName = type.name,
        typeVersion = type.version,
        variableRows = type.variableRows,
        fields = type.fields,
        addMode = null,
    )

    fun snapshotOf(key: KeyEntity): ExtensionSnapshot? {
        if (key.type != KeyTypes.EXTENSION) return null
        return ExtensionCodec.decodeSnapshot(key.extensionJson)
    }

    fun configOf(key: KeyEntity, items: List<ProjectItemEntity>): ExtensionProjectConfig? {
        val snapshot = snapshotOf(key) ?: return null
        return ExtensionProjectConfig(snapshot, items)
    }

    fun validateItemName(raw: String, existing: List<ProjectItemEntity>): String? {
        if (hasControl(raw)) return "条目名称不能包含换行或控制字符"
        val name = raw.trim()
        if (name.isEmpty()) return "请输入条目名称"
        if (name.length > ExtensionLimits.MAX_LABEL) return "条目名称最多 ${ExtensionLimits.MAX_LABEL} 个字符"
        val match = existing.firstOrNull { it.name.trim().lowercase() == name.lowercase() }
        if (match != null) {
            return if (match.disabled) "该条目已停用，请在项目编辑中恢复" else "已有同名条目"
        }
        return null
    }

    fun validateItems(items: List<ProjectItemEntity>): String? {
        if (items.size > ExtensionLimits.MAX_ITEMS) return "最多添加 ${ExtensionLimits.MAX_ITEMS} 条"
        if (items.map { it.id }.toSet().size != items.size) return "条目 ID 重复"
        if (items.any { it.id.isBlank() }) return "条目 ID 不能为空"
        val names = HashSet<String>()
        for (item in items) {
            if (hasControl(item.name)) return "条目名称不能包含换行或控制字符"
            val name = item.name.trim()
            if (name.isEmpty()) return "请输入条目名称"
            if (name.length > ExtensionLimits.MAX_LABEL) return "条目名称最多 ${ExtensionLimits.MAX_LABEL} 个字符"
            if (!names.add(name.lowercase())) return "已有同名条目"
        }
        return null
    }

    fun sameTypeContent(a: ExtensionTypeDefinition, b: ExtensionTypeDefinition): Boolean =
        a.name == b.name && a.variableRows == b.variableRows && a.fields == b.fields

    fun sameFields(a: List<ExtensionField>, b: List<ExtensionField>): Boolean = a == b

    /** 判断扩展行是否为空行（无字典值且无非空字段值）。 */
    fun isBlankRow(row: ExtensionRowValue): Boolean =
        row.itemId.isNullOrBlank() && row.itemName.isNullOrBlank() && row.values.values.all { isBlankValue(it) }

    fun isBlankValue(value: FieldValue?): Boolean = when (value) {
        null -> true
        is FieldValue.Num -> false
        is FieldValue.Text -> value.value.isEmpty()
        is FieldValue.DateTime -> value.value.isEmpty()
        is FieldValue.Single -> value.optionId.isEmpty() && value.tempLabel.isNullOrEmpty()
        is FieldValue.Multi -> value.optionIds.isEmpty() && value.tempLabels.isEmpty()
        is FieldValue.Drugs -> value.items.isEmpty()
        is FieldValue.Extension -> value.rows.all { isBlankRow(it) }
    }

    fun isBlankRowDraft(row: ExtensionRowDraft, fields: List<ExtensionField>): Boolean {
        if (!row.itemId.isNullOrBlank() || !row.itemName.isNullOrBlank()) return false
        for (f in fields) {
            if (f.kind == ExtensionKinds.DICTIONARY) continue
            val blank = when (f.kind) {
                ExtensionKinds.NUMBER -> row.numbers[f.id].isNullOrBlank()
                ExtensionKinds.TEXT -> row.texts[f.id].isNullOrBlank()
                ExtensionKinds.DATETIME -> row.dateTimes[f.id].isNullOrBlank()
                ExtensionKinds.SINGLE_SELECT -> row.singles[f.id].isNullOrBlank()
                ExtensionKinds.MULTI_SELECT -> row.multis[f.id].isNullOrEmpty()
                else -> true
            }
            if (!blank) return false
        }
        return true
    }

    /** 扩展项目在记录中是否有值（至少 1 个非空行）。 */
    fun hasExtensionValue(value: FieldValue?): Boolean =
        value is FieldValue.Extension && value.rows.any { !isBlankRow(it) }

    fun parseNumber(raw: String): Double? {
        val s = raw.trim()
        if (!numberRegex.matches(s)) return null
        return s.toDoubleOrNull()?.takeIf { it.isFinite() }
    }
}
