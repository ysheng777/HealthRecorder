package com.healthmanager.app.domain

import com.healthmanager.app.data.db.DrugEntity
import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.data.db.OptionEntity
import com.healthmanager.app.data.db.ProjectItemEntity
import java.math.BigDecimal

object RecordValidator {
    const val GENERAL_ERROR_TARGET = "__general"
    private const val FUTURE_TOLERANCE_MS = 60_000L

    fun validate(
        draft: RecordDraft,
        keys: List<KeyEntity>,
        options: List<OptionEntity>,
        drugs: List<DrugEntity>,
        nowMs: Long,
        timeKeyId: String? = null,
        original: Map<String, FieldValue>? = null,
        items: List<ProjectItemEntity> = emptyList(),
    ): ValidationResult {
        val errors = mutableListOf<ValidationError>()
        val values = linkedMapOf<String, FieldValue>()
        val optionById = options.associateBy { it.id }
        val drugById = drugs.associateBy { it.id }
        val itemsByKey = items.groupBy { it.projectId }
        val originalSingle = mutableMapOf<String, String>()
        val originalMulti = mutableMapOf<String, Set<String>>()
        val originalDrugs = mutableSetOf<String>()
        val originalExtensionItems = mutableMapOf<String, Set<String>>()
        original?.forEach { (keyId, value) ->
            when (value) {
                is FieldValue.Single -> originalSingle[keyId] = value.optionId
                is FieldValue.Multi -> originalMulti[keyId] = value.optionIds.toSet()
                is FieldValue.Drugs -> originalDrugs.addAll(value.items.map { it.drugId })
                is FieldValue.Extension -> originalExtensionItems[keyId] =
                    value.rows.mapNotNull { it.itemId }.toSet()
                else -> Unit
            }
        }

        val drugKey = keys.firstOrNull { it.type == KeyTypes.DRUG_ITEMS }

        keys.forEach { key ->
            when (key.type) {
                KeyTypes.NUMBER -> validateNumberDraft(
                    key, draft.numbers[key.id], errors, values,
                )

                KeyTypes.TEXT -> validateTextDraft(
                    key, draft.texts[key.id], errors, values,
                )

                KeyTypes.DATETIME -> validateDateTimeDraft(
                    key, draft.dateTimes[key.id], key.id == timeKeyId, nowMs, errors, values,
                )

                KeyTypes.SINGLE_SELECT -> {
                    val temp = draft.singleTemps[key.id]?.trim()?.takeIf { it.isNotEmpty() }
                    val selected = draft.singles[key.id]
                    if (temp != null) {
                        val err = validateTempLabel(temp, "选项")
                        if (err != null) errors.add(ValidationError(key.id, err))
                        else values[key.id] = FieldValue.Single("", temp)
                    } else if (selected == null) {
                        if (key.required) errors.add(ValidationError(key.id, "请选择「${key.name}」"))
                    } else {
                        val option = optionById[selected]
                        when {
                            option == null -> errors.add(ValidationError(key.id, "所选选项已不存在，请重新选择"))
                            option.disabled && originalSingle[key.id] != selected ->
                                errors.add(ValidationError(key.id, "该选项已停用，请重新选择"))
                            else -> values[key.id] = FieldValue.Single(selected)
                        }
                    }
                }

                KeyTypes.MULTI_SELECT -> {
                    val selected = draft.multis[key.id].orEmpty()
                    val temps = draft.multiTemps[key.id].orEmpty()
                        .map { it.trim() }.filter { it.isNotEmpty() }
                    if (selected.isEmpty() && temps.isEmpty()) {
                        if (key.required) errors.add(ValidationError(key.id, "请至少选择一项「${key.name}」"))
                    } else {
                        val allowedOriginal = originalMulti[key.id].orEmpty()
                        val invalid = selected.filter { id ->
                            val option = optionById[id]
                            option == null || (option.disabled && id !in allowedOriginal)
                        }
                        if (invalid.isNotEmpty()) {
                            errors.add(ValidationError(key.id, "所选选项已停用或不存在，请重新选择"))
                        }
                        val tempError = validateTempLabels(temps, "选项")
                        if (tempError != null) errors.add(ValidationError(key.id, tempError))
                        if (invalid.isEmpty() && tempError == null) {
                            val ordered = options.filter { it.keyId == key.id && it.id in selected }.map { it.id }
                            values[key.id] = FieldValue.Multi(ordered, temps)
                        }
                    }
                }

                KeyTypes.DRUG_ITEMS -> {
                    if (drugKey == null || drugKey.id != key.id) {
                        errors.add(ValidationError(key.id, "每个表单只允许一个药品明细项目"))
                        return@forEach
                    }
                    val seen = mutableSetOf<String>()
                    val itemsOut = mutableListOf<DrugItemValue>()
                    if (draft.drugRows.size > DrugLogic.MAX_RECORD_DRUG_ROWS) {
                        errors.add(ValidationError(key.id, "单次记录最多添加 ${DrugLogic.MAX_RECORD_DRUG_ROWS} 种药品"))
                    }
                    draft.drugRows.forEach { row ->
                        if (DrugLogic.isBlank(row)) return@forEach
                        val drugId = row.drugId
                        val qtyText = row.quantityText.trim()
                        when {
                            drugId == null -> errors.add(ValidationError(row.id, "请选择药品或删除该行"))
                            else -> {
                                val drug = drugById[drugId]
                                when {
                                    drug == null -> errors.add(ValidationError(row.id, "该药品已不存在，请重新选择"))
                                    drug.disabled && drugId !in originalDrugs ->
                                        errors.add(ValidationError(row.id, "该药品已停用，请重新选择"))
                                    qtyText.isEmpty() -> errors.add(ValidationError(row.id, "请填写数量"))
                                    seen.contains(drugId) ->
                                        errors.add(ValidationError(row.id, "该药品已在本次记录中，请直接修改数量"))
                                    else -> {
                                        val qty = FieldRules.parseQuantity(qtyText)
                                        if (qty == null) {
                                            errors.add(ValidationError(row.id, "请输入 0.01–9999 之间的数量（最多 2 位小数）"))
                                        } else {
                                            seen.add(drugId)
                                            itemsOut.add(
                                                DrugItemValue(
                                                    drugId = drugId,
                                                    quantity = qty,
                                                    drugName = drug.name,
                                                    unit = drug.unit,
                                                )
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (key.required && itemsOut.isEmpty()) {
                        errors.add(ValidationError(key.id, "请至少添加一种药品"))
                    }
                    if (itemsOut.isNotEmpty()) {
                        values[key.id] = FieldValue.Drugs(itemsOut)
                    }
                }

                KeyTypes.EXTENSION -> {
                    validateExtensionDraft(
                        key = key,
                        rows = draft.extensionRows[key.id].orEmpty(),
                        projectItems = itemsByKey[key.id].orEmpty(),
                        originalItemIds = originalExtensionItems[key.id].orEmpty(),
                        errors = errors,
                        values = values,
                    )
                }
            }
        }

        val hasNonTimeValue = values.keys.any { it != timeKeyId }
        if (!hasNonTimeValue) {
            errors.add(ValidationError(GENERAL_ERROR_TARGET, "请至少填写一项内容（记录时间不计入）"))
        }
        return ValidationResult(errors, values)
    }

    private fun validateNumberDraft(
        key: KeyEntity,
        rawText: String?,
        errors: MutableList<ValidationError>,
        values: MutableMap<String, FieldValue>,
    ) {
        val text = rawText?.trim().orEmpty()
        if (text.isEmpty()) {
            if (key.required) errors.add(ValidationError(key.id, "请填写「${key.name}」"))
            return
        }
        val parsed = FieldRules.parseNumber(text)
        when {
            parsed == null -> errors.add(ValidationError(key.id, "请输入数字（最多 2 位小数）"))
            !FieldRules.inGlobalNumberRange(parsed) ->
                errors.add(ValidationError(key.id, "请输入 -999999 至 999999 之间的数字"))
            key.minValue != null && parsed < key.minValue ->
                errors.add(ValidationError(key.id, "请输入不小于 ${FieldRules.formatNumber(key.minValue)} 的数字"))
            key.maxValue != null && parsed > key.maxValue ->
                errors.add(ValidationError(key.id, "请输入不大于 ${FieldRules.formatNumber(key.maxValue)} 的数字"))
            else -> values[key.id] = FieldValue.Num(parsed)
        }
    }

    private fun validateTextDraft(
        key: KeyEntity,
        raw: String?,
        errors: MutableList<ValidationError>,
        values: MutableMap<String, FieldValue>,
    ) {
        val text = raw.orEmpty()
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            if (key.required) errors.add(ValidationError(key.id, "请填写「${key.name}」"))
            return
        }
        val maxLen = if (key.multiline) 500 else 200
        val message = when {
            Naming.hasControlChars(text) -> "不能包含控制字符"
            !key.multiline && (text.contains('\n') || text.contains('\r')) -> "不能换行"
            trimmed.length > maxLen -> "最多 $maxLen 个字符"
            else -> null
        }
        if (message != null) errors.add(ValidationError(key.id, "「${key.name}」$message"))
        else values[key.id] = FieldValue.Text(trimmed)
    }

    private fun validateDateTimeDraft(
        key: KeyEntity,
        rawValue: String?,
        isTimeKey: Boolean,
        nowMs: Long,
        errors: MutableList<ValidationError>,
        values: MutableMap<String, FieldValue>,
    ) {
        val value = rawValue?.trim().orEmpty()
        if (value.isEmpty()) {
            if (key.required) errors.add(ValidationError(key.id, "请选择「${key.name}」"))
            return
        }
        val instant = TimeUtils.parseIso(value)
        when {
            instant == null -> errors.add(ValidationError(key.id, "日期时间格式无效"))
            instant.year !in 2000..2099 ->
                errors.add(ValidationError(key.id, "日期时间需在 2000-01-01 00:00 至 2099-12-31 23:59 之间"))
            isTimeKey && instant.toInstant().toEpochMilli() > nowMs + FUTURE_TOLERANCE_MS ->
                errors.add(ValidationError(key.id, "记录时间不能晚于当前时间"))
            else -> values[key.id] = FieldValue.DateTime(value)
        }
    }

    private fun validateExtensionDraft(
        key: KeyEntity,
        rows: List<ExtensionRowDraft>,
        projectItems: List<ProjectItemEntity>,
        originalItemIds: Set<String>,
        errors: MutableList<ValidationError>,
        values: MutableMap<String, FieldValue>,
    ) {
        val snapshot = ExtensionLogic.snapshotOf(key)
        if (snapshot == null) {
            errors.add(ValidationError(key.id, "扩展项目配置异常，请重新添加项目"))
            return
        }
        if (rows.size > ExtensionLimits.MAX_ROWS) {
            errors.add(ValidationError(key.id, "最多添加 ${ExtensionLimits.MAX_ROWS} 行"))
        }
        val fieldById = snapshot.fields.associateBy { it.id }
        val itemById = projectItems.associateBy { it.id }
        val outRows = ArrayList<ExtensionRowValue>()
        var nonEmptyCount = 0
        rows.forEach { row ->
            if (ExtensionLogic.isBlankRowDraft(row, snapshot.fields)) return@forEach
            nonEmptyCount++
            val rowValues = linkedMapOf<String, FieldValue>()
            var dictionaryId: String? = null
            var dictionaryName: String? = null
            var rowHasError = false
            for (field in snapshot.fields) {
                when (field.kind) {
                    ExtensionKinds.DICTIONARY -> {
                        val rawId = row.itemId?.trim()?.takeIf { it.isNotEmpty() }
                        val rawName = row.itemName?.trim()?.takeIf { it.isNotEmpty() }
                        when {
                            rawId != null && rawName != null -> {
                                errors.add(ValidationError(row.id, "「${field.label}」只能选择保存条目或仅本次条目之一"))
                                rowHasError = true
                            }
                            rawId != null -> {
                                val item = itemById[rawId]
                                when {
                                    item == null -> {
                                        errors.add(ValidationError(row.id, "「${field.label}」所选条目已不存在，请重新选择"))
                                        rowHasError = true
                                    }
                                    item.disabled && rawId !in originalItemIds -> {
                                        errors.add(ValidationError(row.id, "「${field.label}」该条目已停用，请重新选择"))
                                        rowHasError = true
                                    }
                                    else -> dictionaryId = rawId
                                }
                            }
                            rawName != null -> {
                                val err = validateTempLabel(rawName, "条目")
                                if (err != null) {
                                    errors.add(ValidationError(row.id, "「${field.label}」$err"))
                                    rowHasError = true
                                } else {
                                    dictionaryName = rawName
                                }
                            }
                            field.required -> {
                                errors.add(ValidationError(row.id, "请选择「${field.label}」"))
                                rowHasError = true
                            }
                        }
                    }
                    ExtensionKinds.NUMBER -> {
                        val text = row.numbers[field.id]?.trim().orEmpty()
                        if (text.isEmpty()) {
                            if (field.required) {
                                errors.add(ValidationError(row.id, "请填写「${field.label}」"))
                                rowHasError = true
                            }
                        } else {
                            val parsed = FieldRules.parseNumber(text)
                            when {
                                parsed == null -> {
                                    errors.add(ValidationError(row.id, "「${field.label}」请输入数字（最多 2 位小数）"))
                                    rowHasError = true
                                }
                                !FieldRules.inGlobalNumberRange(parsed) -> {
                                    errors.add(ValidationError(row.id, "「${field.label}」请输入 -999999 至 999999 之间的数字"))
                                    rowHasError = true
                                }
                                field.min != null && parsed < field.min -> {
                                    errors.add(ValidationError(row.id, "「${field.label}」请输入不小于 ${FieldRules.formatNumber(field.min)} 的数字"))
                                    rowHasError = true
                                }
                                field.max != null && parsed > field.max -> {
                                    errors.add(ValidationError(row.id, "「${field.label}」请输入不大于 ${FieldRules.formatNumber(field.max)} 的数字"))
                                    rowHasError = true
                                }
                                else -> rowValues[field.id] = FieldValue.Num(parsed)
                            }
                        }
                    }
                    ExtensionKinds.TEXT -> {
                        val raw = row.texts[field.id].orEmpty()
                        val trimmed = raw.trim()
                        if (trimmed.isEmpty()) {
                            if (field.required) {
                                errors.add(ValidationError(row.id, "请填写「${field.label}」"))
                                rowHasError = true
                            }
                        } else {
                            val maxLen = if (field.multiline == true) 500 else 200
                            val msg = when {
                                Naming.hasControlChars(raw) -> "不能包含控制字符"
                                field.multiline != true && (raw.contains('\n') || raw.contains('\r')) -> "不能换行"
                                trimmed.length > maxLen -> "最多 $maxLen 个字符"
                                else -> null
                            }
                            if (msg != null) {
                                errors.add(ValidationError(row.id, "「${field.label}」$msg"))
                                rowHasError = true
                            } else {
                                rowValues[field.id] = FieldValue.Text(trimmed)
                            }
                        }
                    }
                    ExtensionKinds.DATETIME -> {
                        val value = row.dateTimes[field.id]?.trim().orEmpty()
                        if (value.isEmpty()) {
                            if (field.required) {
                                errors.add(ValidationError(row.id, "请选择「${field.label}」"))
                                rowHasError = true
                            }
                        } else {
                            val instant = TimeUtils.parseIso(value)
                            when {
                                instant == null -> {
                                    errors.add(ValidationError(row.id, "「${field.label}」日期时间格式无效"))
                                    rowHasError = true
                                }
                                instant.year !in 2000..2099 -> {
                                    errors.add(ValidationError(row.id, "「${field.label}」日期时间需在 2000-01-01 00:00 至 2099-12-31 23:59 之间"))
                                    rowHasError = true
                                }
                                else -> rowValues[field.id] = FieldValue.DateTime(value)
                            }
                        }
                    }
                    ExtensionKinds.SINGLE_SELECT -> {
                        val id = row.singles[field.id]
                        if (id.isNullOrBlank()) {
                            if (field.required) {
                                errors.add(ValidationError(row.id, "请选择「${field.label}」"))
                                rowHasError = true
                            }
                        } else if (field.options.orEmpty().none { it.id == id }) {
                            errors.add(ValidationError(row.id, "「${field.label}」所选选项不存在，请重新选择"))
                            rowHasError = true
                        } else {
                            rowValues[field.id] = FieldValue.Single(id)
                        }
                    }
                    ExtensionKinds.MULTI_SELECT -> {
                        val selected = row.multis[field.id].orEmpty()
                        if (selected.isEmpty()) {
                            if (field.required) {
                                errors.add(ValidationError(row.id, "请至少选择一项「${field.label}」"))
                                rowHasError = true
                            }
                        } else {
                            val opts = field.options.orEmpty()
                            val valid = selected.all { id -> opts.any { it.id == id } }
                            if (!valid) {
                                errors.add(ValidationError(row.id, "「${field.label}」所选选项已停用或不存在，请重新选择"))
                                rowHasError = true
                            } else {
                                val ordered = opts.filter { it.id in selected }.map { it.id }
                                rowValues[field.id] = FieldValue.Multi(ordered)
                            }
                        }
                    }
                }
            }
            if (!rowHasError) {
                outRows.add(
                    ExtensionRowValue(
                        itemId = dictionaryId,
                        itemName = dictionaryName,
                        values = rowValues,
                    )
                )
            }
        }

        if (snapshot.variableRows) {
            if (nonEmptyCount > ExtensionLimits.MAX_ROWS) {
                // 已在行数检查中报错；避免重复提示。
            }
        } else if (nonEmptyCount > 1) {
            errors.add(ValidationError(key.id, "该项目固定 1 行，请只保留 1 行有效内容"))
        }

        if (key.required && nonEmptyCount == 0) {
            errors.add(ValidationError(key.id, "请至少填写一行「${key.name}」"))
        }
        if (outRows.isNotEmpty() && errors.none { it.targetId == key.id && it.message.contains("固定 1 行") }) {
            // 固定行模式超过 1 行时仍写入首行值，但不影响保存失败；错误信息已给出。
            values[key.id] = FieldValue.Extension(if (!snapshot.variableRows) outRows.take(1) else outRows)
        }
    }

    private fun validateTempLabel(raw: String, label: String): String? {
        if (ExtensionLogic.hasControl(raw)) return "${label}名称不能包含换行或控制字符"
        val clean = raw.trim()
        if (clean.isEmpty()) return "请输入${label}名称"
        if (clean.length > ExtensionLimits.MAX_TEMP_LABEL) return "${label}名称最多 ${ExtensionLimits.MAX_TEMP_LABEL} 个字符"
        return null
    }

    private fun validateTempLabels(labels: List<String>, label: String): String? {
        val seen = HashSet<String>()
        for (raw in labels) {
            validateTempLabel(raw, label)?.let { return it }
            if (!seen.add(raw.trim().lowercase())) return "仅本次${label}名称不能重复"
        }
        return null
    }

    /**
     * Validate with explicit time-key awareness (future check applies only to the
     * form's record time key).
     */
    fun validateForForm(
        draft: RecordDraft,
        keys: List<KeyEntity>,
        timeKeyId: String?,
        options: List<OptionEntity>,
        drugs: List<DrugEntity>,
        nowMs: Long,
        original: Map<String, FieldValue>? = null,
        items: List<ProjectItemEntity> = emptyList(),
    ): ValidationResult = validate(draft, keys, options, drugs, nowMs, timeKeyId, original, items)
}
