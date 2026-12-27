package com.healthmanager.app.ui.types

import com.healthmanager.app.data.db.ExtensionTypeEntity
import com.healthmanager.app.domain.ExtensionCodec
import com.healthmanager.app.domain.ExtensionField
import com.healthmanager.app.domain.ExtensionKinds
import com.healthmanager.app.domain.ExtensionLimits
import com.healthmanager.app.domain.ExtensionLogic
import com.healthmanager.app.domain.ExtensionOption
import com.healthmanager.app.domain.ExtensionSnapshot
import com.healthmanager.app.domain.ExtensionTypeDefinition
import com.healthmanager.app.domain.FieldRules
import com.healthmanager.app.ui.keys.addModeLabel
import java.util.UUID

// ---------------------------------------------------------------------------
// Mapping / naming helpers
// ---------------------------------------------------------------------------

internal fun ExtensionTypeEntity.toDefinition(): ExtensionTypeDefinition = ExtensionTypeDefinition(
    id = id,
    name = name,
    version = version,
    variableRows = variableRows,
    fields = ExtensionCodec.decodeFields(fieldsJson),
    createdAt = createdAt,
    updatedAt = updatedAt,
)

/**
 * Copy name rule (PRD 4.9): `{原名} 副本`, then `{原名} 副本 2`, `{原名} 副本 3`…
 * Total length never exceeds 20, truncating the original name first.
 */
internal fun uniqueCopyTypeName(baseRaw: String, existingNames: List<String>): String {
    val base = baseRaw.trim()
    val occupied = existingNames.map { it.trim().lowercase() }.toSet()
    var n = 1
    while (n <= 999) {
        val suffix = if (n == 1) " 副本" else " 副本 $n"
        val room = (ExtensionLimits.MAX_LABEL - suffix.length).coerceAtLeast(0)
        val prefix = base.take(room).trimEnd()
        val candidate = (prefix + suffix).take(ExtensionLimits.MAX_LABEL)
        if (candidate.isNotBlank() && candidate.trim().lowercase() !in occupied) return candidate
        n++
    }
    return "副本".take(ExtensionLimits.MAX_LABEL)
}

/**
 * Template name rule (PRD 4.6.1): when the type name is empty, prefer 「菜品明细」 and
 * fall back to 「菜品明细 2」「菜品明细 3」… until unique (≤20 chars).
 */
internal fun templateTypeName(existingNames: List<String>): String {
    val occupied = existingNames.map { it.trim().lowercase() }.toSet()
    val base = "菜品明细"
    if (base.lowercase() !in occupied) return base
    var n = 2
    while (n <= 999) {
        val suffix = " $n"
        val candidate = (base.take(ExtensionLimits.MAX_LABEL - suffix.length) + suffix)
        if (candidate.lowercase() !in occupied) return candidate
        n++
    }
    return base
}

/** The single quick template (PRD 4.6.1): 名称(字典,必填), 数量(数字,必填), 单位(文本), 备注(文本,多行). */
internal fun templateFields(): List<ExtensionField> = listOf(
    ExtensionField(
        id = UUID.randomUUID().toString(),
        label = "名称",
        kind = ExtensionKinds.DICTIONARY,
        required = true,
    ),
    ExtensionField(
        id = UUID.randomUUID().toString(),
        label = "数量",
        kind = ExtensionKinds.NUMBER,
        required = true,
    ),
    ExtensionField(
        id = UUID.randomUUID().toString(),
        label = "单位",
        kind = ExtensionKinds.TEXT,
        required = false,
    ),
    ExtensionField(
        id = UUID.randomUUID().toString(),
        label = "备注",
        kind = ExtensionKinds.TEXT,
        required = false,
        multiline = true,
    ),
)

/** Copies fields and child options with fresh IDs (used when copying a type; PRD 4.9). */
internal fun copyFieldsForNewType(fields: List<ExtensionField>): List<ExtensionField> =
    fields.map { field ->
        field.copy(
            id = UUID.randomUUID().toString(),
            options = field.options?.map { option -> option.copy(id = UUID.randomUUID().toString()) },
        )
    }

/** Short read-only summary shown on field cards, picker previews and snapshot summaries. */
internal fun fieldSummary(field: ExtensionField): String = when (field.kind) {
    ExtensionKinds.DICTIONARY -> "从项目字典选择条目（每行 1 个）"
    ExtensionKinds.NUMBER -> {
        val parts = mutableListOf<String>()
        field.unit?.takeIf { it.isNotBlank() }?.let { parts.add("单位：$it") }
        val min = field.min
        val max = field.max
        when {
            min != null && max != null ->
                parts.add("范围：${FieldRules.formatNumber(min)}–${FieldRules.formatNumber(max)}")
            min != null -> parts.add("范围：不小于 ${FieldRules.formatNumber(min)}")
            max != null -> parts.add("范围：不大于 ${FieldRules.formatNumber(max)}")
        }
        if (parts.isEmpty()) "无单位与范围限制" else parts.joinToString(" · ")
    }
    ExtensionKinds.TEXT ->
        if (field.multiline == true) "多行文本（最多 500 字符）" else "单行文本（最多 200 字符）"
    ExtensionKinds.DATETIME -> "日期时间（分钟精度，允许未来时间）"
    ExtensionKinds.SINGLE_SELECT -> "固定选项 ${field.options.orEmpty().size} 个（单选）"
    ExtensionKinds.MULTI_SELECT -> "固定选项 ${field.options.orEmpty().size} 个（多选）"
    else -> ""
}

internal fun fieldOptionLabels(field: ExtensionField): String =
    field.options.orEmpty().joinToString("、") { it.label }

internal fun fieldRequiredLabel(field: ExtensionField): String = if (field.required) "必填" else "选填"

// ---------------------------------------------------------------------------
// Field editor draft + validation
// ---------------------------------------------------------------------------

/** Local editable draft inside the field editor dialog. */
internal data class FieldEditorDraft(
    val id: String? = null,
    val label: String = "",
    val kind: String = ExtensionKinds.TEXT,
    val required: Boolean = false,
    val unit: String = "",
    val minText: String = "",
    val maxText: String = "",
    val multiline: Boolean = false,
    val options: List<ExtensionOption> = emptyList(),
) {
    val isNew: Boolean get() = id == null

    fun withKind(newKind: String): FieldEditorDraft {
        if (newKind == kind) return this
        return when (newKind) {
            ExtensionKinds.NUMBER -> copy(
                kind = newKind,
                multiline = false,
                options = emptyList(),
            )
            ExtensionKinds.TEXT -> copy(
                kind = newKind,
                unit = "",
                minText = "",
                maxText = "",
                options = emptyList(),
            )
            ExtensionKinds.DATETIME -> copy(
                kind = newKind,
                unit = "",
                minText = "",
                maxText = "",
                multiline = false,
                options = emptyList(),
            )
            ExtensionKinds.DICTIONARY -> copy(
                kind = newKind,
                unit = "",
                minText = "",
                maxText = "",
                multiline = false,
                options = emptyList(),
            )
            ExtensionKinds.SINGLE_SELECT, ExtensionKinds.MULTI_SELECT -> copy(
                kind = newKind,
                unit = "",
                minText = "",
                maxText = "",
                multiline = false,
                options = if (options.isEmpty()) listOf(newOptionDraft()) else options,
            )
            else -> this
        }
    }
}

internal fun newOptionDraft(label: String = ""): ExtensionOption =
    ExtensionOption(id = UUID.randomUUID().toString(), label = label)

internal fun blankFieldDraft(): FieldEditorDraft = FieldEditorDraft(kind = ExtensionKinds.TEXT)

internal fun fieldEditorDraftFrom(field: ExtensionField): FieldEditorDraft = FieldEditorDraft(
    id = field.id,
    label = field.label,
    kind = field.kind,
    required = field.required,
    unit = field.unit.orEmpty(),
    minText = field.min?.let { FieldRules.formatNumber(it) }.orEmpty(),
    maxText = field.max?.let { FieldRules.formatNumber(it) }.orEmpty(),
    multiline = field.multiline == true,
    options = field.options.orEmpty(),
)

/** Inline errors for the field editor; `general` is the catch-all from domain validation. */
internal data class FieldDraftErrors(
    val name: String? = null,
    val unit: String? = null,
    val min: String? = null,
    val max: String? = null,
    val options: String? = null,
    val general: String? = null,
) {
    val hasAny: Boolean
        get() = listOfNotNull(name, unit, min, max, options, general).isNotEmpty()

    val first: String?
        get() = listOfNotNull(name, unit, min, max, options, general).firstOrNull()
}

internal data class FieldDraftResult(
    val errors: FieldDraftErrors,
    val field: ExtensionField?,
)

/**
 * Validates the field editor draft and builds a normalized [ExtensionField].
 * Granular errors are shown next to the matching input; [ExtensionLogic.validateField]
 * runs last as the authoritative domain guard.
 */
internal fun validateAndBuildField(
    draft: FieldEditorDraft,
    siblings: List<ExtensionField>,
    editingId: String?,
): FieldDraftResult {
    val others = siblings.filter { it.id != editingId }
    var nameError: String? = null
    var unitError: String? = null
    var minError: String? = null
    var maxError: String? = null
    var optionsError: String? = null
    var generalError: String? = null

    val rawLabel = draft.label
    val label = rawLabel.trim()
    when {
        ExtensionLogic.hasControl(rawLabel) -> nameError = "字段名称不能包含换行或控制字符"
        label.isEmpty() -> nameError = "请输入字段名称"
        label.length > ExtensionLimits.MAX_LABEL ->
            nameError = "字段名称最多 ${ExtensionLimits.MAX_LABEL} 个字符"
        others.any { it.label.trim().equals(label, ignoreCase = true) } -> nameError = "已有同名字段"
    }

    if (draft.kind !in ExtensionKinds.ALL) {
        generalError = "字段类型不合法"
    }
    if (draft.kind == ExtensionKinds.DICTIONARY && others.any { it.kind == ExtensionKinds.DICTIONARY }) {
        generalError = "每个扩展类型最多 1 个字典条目字段"
    }

    var unit: String? = null
    var min: Double? = null
    var max: Double? = null
    var multiline: Boolean? = null
    var options: List<ExtensionOption>? = null

    when (draft.kind) {
        ExtensionKinds.NUMBER -> {
            val rawUnit = draft.unit
            val cleanUnit = rawUnit.trim()
            when {
                ExtensionLogic.hasControl(rawUnit) -> unitError = "单位不能包含换行或控制字符"
                cleanUnit.length > ExtensionLimits.MAX_UNIT ->
                    unitError = "单位最多 ${ExtensionLimits.MAX_UNIT} 个字符"
                else -> unit = cleanUnit.takeIf { it.isNotEmpty() }
            }
            val minRaw = draft.minText.trim()
            val maxRaw = draft.maxText.trim()
            if (minRaw.isNotEmpty()) {
                val parsed = ExtensionLogic.parseNumber(minRaw)
                when {
                    parsed == null -> minError = "请输入合法数字（最多 2 位小数）"
                    parsed < -999999.0 || parsed > 999999.0 ->
                        minError = "最小值需为 -999999 至 999999 之间、最多 2 位小数的数字"
                    else -> min = parsed
                }
            }
            if (maxRaw.isNotEmpty()) {
                val parsed = ExtensionLogic.parseNumber(maxRaw)
                when {
                    parsed == null -> maxError = "请输入合法数字（最多 2 位小数）"
                    parsed < -999999.0 || parsed > 999999.0 ->
                        maxError = "最大值需为 -999999 至 999999 之间、最多 2 位小数的数字"
                    else -> max = parsed
                }
            }
            if (minError == null && maxError == null && min != null && max != null && min > max) {
                minError = "最小值不能大于最大值"
            }
        }

        ExtensionKinds.TEXT -> multiline = if (draft.multiline) true else null

        ExtensionKinds.SINGLE_SELECT, ExtensionKinds.MULTI_SELECT -> {
            val opts = draft.options
            when {
                opts.isEmpty() -> optionsError = "请至少添加 1 个选项"
                opts.size > ExtensionLimits.MAX_CHILD_OPTIONS ->
                    optionsError = "最多添加 ${ExtensionLimits.MAX_CHILD_OPTIONS} 个选项"
            }
            if (optionsError == null) {
                val seen = HashSet<String>()
                for (opt in opts) {
                    val rawOpt = opt.label
                    val optLabel = rawOpt.trim()
                    when {
                        ExtensionLogic.hasControl(rawOpt) -> {
                            optionsError = "选项名称不能包含换行或控制字符"
                            break
                        }
                        optLabel.isEmpty() -> {
                            optionsError = "请输入选项名称"
                            break
                        }
                        optLabel.length > ExtensionLimits.MAX_LABEL -> {
                            optionsError = "选项名称最多 ${ExtensionLimits.MAX_LABEL} 个字符"
                            break
                        }
                        !seen.add(optLabel.lowercase()) -> {
                            optionsError = "已有同名选项"
                            break
                        }
                    }
                }
            }
            if (optionsError == null) {
                options = opts.map { opt ->
                    ExtensionOption(
                        id = opt.id.ifBlank { UUID.randomUUID().toString() },
                        label = opt.label.trim(),
                    )
                }
            }
        }

        else -> Unit
    }

    val errors = FieldDraftErrors(
        name = nameError,
        unit = unitError,
        min = minError,
        max = maxError,
        options = optionsError,
        general = generalError,
    )

    // Granular errors take priority; only build the candidate when they are all clear.
    if (errors.hasAny) return FieldDraftResult(errors, null)

    val candidate = ExtensionField(
        id = draft.id ?: "",
        label = label,
        kind = draft.kind,
        required = draft.required,
        unit = unit,
        min = min,
        max = max,
        multiline = multiline,
        options = options,
    )
    val normalized = ExtensionLogic.normalizeFields(listOf(candidate)).first()
    val domainError = ExtensionLogic.validateField(normalized, siblings, editingId = draft.id)
    if (domainError != null) {
        return FieldDraftResult(FieldDraftErrors(general = domainError), null)
    }
    return FieldDraftResult(FieldDraftErrors(), normalized)
}

// ---------------------------------------------------------------------------
// Upgrade confirmation summary (PRD 5.5.1 / 5.5.3)
// ---------------------------------------------------------------------------

private fun formatFieldList(fields: List<ExtensionField>): String =
    fields.joinToString("、") { "${it.label}（${ExtensionKinds.label(it.kind)}）" }

private fun optionChangeSummary(old: ExtensionField, new: ExtensionField): String? {
    val oldOpts = old.options.orEmpty()
    val newOpts = new.options.orEmpty()
    if (oldOpts == newOpts) return null
    val oldById = oldOpts.associateBy { it.id }
    val newById = newOpts.associateBy { it.id }
    val added = newOpts.filter { it.id !in oldById }
    val removed = oldOpts.filter { it.id !in newById }
    val renamed = newOpts.mapNotNull { n ->
        val o = oldById[n.id] ?: return@mapNotNull null
        if (o.label != n.label) "${o.label}→${n.label}" else null
    }
    val orderChanged = oldOpts.map { it.id }.filter { it in newById } !=
        newOpts.map { it.id }.filter { it in oldById }
    val parts = mutableListOf<String>()
    if (added.isNotEmpty()) parts.add("新增 ${added.size} 个（${added.joinToString("、") { it.label }}）")
    if (removed.isNotEmpty()) parts.add("删除 ${removed.size} 个（${removed.joinToString("、") { it.label }}）")
    if (renamed.isNotEmpty()) parts.add("改名：${renamed.joinToString("、")}")
    if (orderChanged) parts.add("顺序调整")
    return if (parts.isEmpty()) "选项变化" else parts.joinToString("；")
}

private fun fieldAttrChangeSummary(old: ExtensionField, new: ExtensionField): List<String> {
    val parts = mutableListOf<String>()
    if (old.required != new.required) {
        parts.add("必填：${if (old.required) "是" else "否"} → ${if (new.required) "是" else "否"}")
    }
    if (old.unit != new.unit) {
        parts.add("单位：${old.unit ?: "无"} → ${new.unit ?: "无"}")
    }
    if (old.min != new.min || old.max != new.max) {
        fun rangeOf(f: ExtensionField): String {
            val lo = f.min?.let { FieldRules.formatNumber(it) } ?: "不限"
            val hi = f.max?.let { FieldRules.formatNumber(it) } ?: "不限"
            return "$lo–$hi"
        }
        parts.add("范围：${rangeOf(old)} → ${rangeOf(new)}")
    }
    if ((old.multiline == true) != (new.multiline == true)) {
        parts.add("文本：${if (old.multiline == true) "多行" else "单行"} → ${if (new.multiline == true) "多行" else "单行"}")
    }
    return parts
}

/**
 * Builds the confirmation body for upgrading an extension project to the latest type version.
 * Covers field changes (add/remove/rename/type/options/order), quantity switch, dictionary
 * handling and record-time add-mode handling per PRD 5.5.1 / 5.5.3.
 */
internal fun buildUpgradeSummary(
    old: ExtensionSnapshot,
    newName: String,
    newVersion: Int,
    newVariableRows: Boolean,
    newFields: List<ExtensionField>,
    itemCount: Int,
    currentAddMode: String?,
    existingRecordCount: Int = 0,
): List<String> {
    val lines = mutableListOf<String>()

    val versionLine = buildString {
        append("版本：v${old.typeVersion} → v$newVersion")
        append("；来源类型：")
        if (old.typeName != newName) {
            append("「${old.typeName}」将更新为「$newName」")
        } else {
            append("「$newName」")
        }
    }
    lines.add(versionLine)

    val oldById = old.fields.associateBy { it.id }
    val newById = newFields.associateBy { it.id }
    val added = newFields.filter { it.id !in oldById }
    val removed = old.fields.filter { it.id !in newById }
    val commonOldOrder = old.fields.map { it.id }.filter { it in newById }
    val commonNewOrder = newFields.map { it.id }.filter { it in oldById }
    val orderChanged = commonOldOrder != commonNewOrder

    val fieldLines = mutableListOf<String>()
    if (added.isNotEmpty()) fieldLines.add("新增字段：${formatFieldList(added)}")
    if (removed.isNotEmpty()) fieldLines.add("删除字段：${formatFieldList(removed)}")
    for (newField in newFields) {
        val oldField = oldById[newField.id] ?: continue
        if (oldField.label != newField.label) {
            fieldLines.add("字段改名：「${oldField.label}」→「${newField.label}」")
        }
        if (oldField.kind != newField.kind) {
            fieldLines.add(
                "字段类型变更：${newField.label}（${ExtensionKinds.label(oldField.kind)} → ${ExtensionKinds.label(newField.kind)}）"
            )
        } else {
            val attr = fieldAttrChangeSummary(oldField, newField)
            if (attr.isNotEmpty()) fieldLines.add("字段属性变化：${newField.label}（${attr.joinToString("；")}）")
            optionChangeSummary(oldField, newField)?.let { fieldLines.add("子字段选项变化：${newField.label}（$it）") }
        }
    }
    if (orderChanged) fieldLines.add("字段顺序调整")
    if (old.variableRows != newVariableRows) {
        fieldLines.add("数量可变：${if (old.variableRows) "开启" else "关闭"} → ${if (newVariableRows) "开启" else "关闭"}")
    }
    if (fieldLines.isEmpty()) {
        lines.add("字段与选项：无变化")
    } else {
        lines.add("字段与选项变化：\n" + fieldLines.joinToString("\n") { "· $it" })
    }

    val oldHasDict = old.hasDictionary
    val newHasDict = newFields.any { it.kind == ExtensionKinds.DICTIONARY }
    when {
        oldHasDict && newHasDict -> {
            lines.add("字典条目：保留现有 $itemCount 条字典条目（即使字段名称或位置变化）")
            lines.add("记录时新增：保留当前设置（${addModeLabel(currentAddMode)}）")
        }
        !oldHasDict && newHasDict -> {
            lines.add("字典条目：新版新增字典字段，字典条目初始为空")
            lines.add("记录时新增：默认「保存到表单」")
        }
        oldHasDict && !newHasDict -> {
            lines.add("字典条目：新版移除字典字段，现有 $itemCount 条字典条目将被删除")
            lines.add("记录时新增设置随字典字段移除")
        }
    }

    if (existingRecordCount > 0) {
        lines.add("记录影响：已有 $existingRecordCount 条记录，均未包含该项目值；升级不修改这些记录的内容与时间戳。升级后新建/编辑记录按新字段规则。")
    } else {
        lines.add("记录影响：本项目没有任何记录值，升级不会修改现有记录；升级后新建/编辑记录按新字段规则。")
    }
    lines.add("升级后不可降级或回滚。")
    return lines
}

/** Human-readable add-mode label re-exported for summaries. */
internal fun addModeText(mode: String?): String = addModeLabel(mode)
