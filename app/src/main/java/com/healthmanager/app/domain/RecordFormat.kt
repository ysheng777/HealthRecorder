package com.healthmanager.app.domain

import com.healthmanager.app.data.db.DrugEntity
import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.data.db.OptionEntity
import com.healthmanager.app.data.db.ProjectItemEntity
import com.healthmanager.app.data.db.RecordEntity

object RecordFormat {
    fun effectiveTimeMs(record: RecordEntity, timeKeyId: String?): Long {
        if (timeKeyId != null) {
            val raw = RecordValues.rawObject(record.valuesJson)?.get(timeKeyId)
                ?: return record.createdAt
            val iso = (raw as? kotlinx.serialization.json.JsonPrimitive)?.content
            TimeUtils.parseIsoMillis(iso)?.let { return it }
        }
        return record.createdAt
    }

    fun timeKeyIso(record: RecordEntity, timeKeyId: String?): String? {
        if (timeKeyId == null) return null
        val raw = RecordValues.rawObject(record.valuesJson)?.get(timeKeyId) ?: return null
        return (raw as? kotlinx.serialization.json.JsonPrimitive)?.content
    }

    fun formatDrugItems(
        items: List<DrugItemValue>,
        drugs: List<DrugEntity>,
        markDisabled: Boolean = true,
        maxItems: Int? = null,
    ): String {
        val byId = drugs.associateBy { it.id }
        val shown = if (maxItems != null) items.take(maxItems) else items
        val text = shown.joinToString("、") { item ->
            val drug = byId[item.drugId]
            val name = drug?.name ?: item.drugName ?: "未知药品"
            val unit = drug?.unit ?: item.unit.orEmpty()
            val suffix = if (markDisabled && drug?.disabled == true) "（已停用）" else ""
            "$name ${FieldRules.formatQuantity(item.quantity)}${if (unit.isNotBlank()) " $unit" else ""}$suffix"
        }
        val extra = if (maxItems != null && items.size > maxItems) " 等 ${items.size} 种药" else ""
        return text + extra
    }

    fun formatValue(
        key: KeyEntity,
        value: FieldValue?,
        options: List<OptionEntity>,
        drugs: List<DrugEntity>,
        markDisabled: Boolean = true,
        items: List<ProjectItemEntity> = emptyList(),
    ): String {
        if (value == null) return ""
        val optionById = options.associateBy { it.id }
        fun optionLabel(id: String): String {
            val option = optionById[id]
            val label = option?.label ?: "未知选项"
            return if (markDisabled && option?.disabled == true) "$label（已停用）" else label
        }
        return when (value) {
            is FieldValue.Num -> {
                val unit = key.unit?.takeIf { it.isNotBlank() }?.let { " $it" } ?: ""
                FieldRules.formatNumber(value.value) + unit
            }
            is FieldValue.Text -> value.value
            is FieldValue.DateTime -> TimeUtils.parseIsoMillis(value.value)?.let { TimeUtils.formatDisplay(it) } ?: value.value
            is FieldValue.Single -> if (value.isTemp) value.tempLabel.orEmpty() else optionLabel(value.optionId)
            is FieldValue.Multi -> {
                val ordered = options.map { it.id }.filter { it in value.optionIds }
                val saved = ordered.map { optionLabel(it) }
                (saved + value.tempLabels).filter { it.isNotEmpty() }.joinToString("、")
            }
            is FieldValue.Drugs -> formatDrugItems(value.items, drugs, markDisabled)
            is FieldValue.Extension -> formatExtensionSummary(key, value.rows, items, markDisabled = markDisabled)
        }
    }

    /** 扩展行文本：字段按定义顺序用空格连接；字典型由 itemId/临时名解析；空字段跳过。 */
    fun extensionRowText(
        row: ExtensionRowValue,
        fields: List<ExtensionField>,
        items: List<ProjectItemEntity>,
        markDisabled: Boolean = false,
    ): String {
        val itemById = items.associateBy { it.id }
        val parts = ArrayList<String>()
        for (field in fields) {
            if (field.kind == ExtensionKinds.DICTIONARY) {
                val name = row.itemId?.let { itemById[it]?.name }
                    ?: row.itemName?.takeIf { it.isNotBlank() }
                    ?: continue
                val disabled = row.itemId?.let { itemById[it]?.disabled } == true
                parts.add(if (markDisabled && disabled) "$name（已停用）" else name)
            } else {
                val value = row.values[field.id] ?: continue
                val text = extensionFieldValueText(field, value)
                if (text.isNotBlank()) parts.add(text)
            }
        }
        return parts.joinToString(" ")
    }

    fun formatExtensionSummary(
        key: KeyEntity,
        rows: List<ExtensionRowValue>,
        items: List<ProjectItemEntity>,
        markDisabled: Boolean = false,
        maxRows: Int? = null,
    ): String {
        val snapshot = ExtensionLogic.snapshotOf(key) ?: return ""
        val nonEmpty = rows.filterNot { ExtensionLogic.isBlankRow(it) }
        if (nonEmpty.isEmpty()) return ""
        val shown = if (maxRows != null) nonEmpty.take(maxRows) else nonEmpty
        val parts = shown.map { extensionRowText(it, snapshot.fields, items, markDisabled) }.filter { it.isNotBlank() }
        if (parts.isEmpty()) return ""
        var text = parts.joinToString("；")
        if (maxRows != null && nonEmpty.size > maxRows) text += "；等 ${nonEmpty.size} 行"
        return text
    }

    private fun extensionFieldValueText(field: ExtensionField, value: FieldValue): String = when (field.kind) {
        ExtensionKinds.NUMBER -> {
            val n = (value as? FieldValue.Num)?.value ?: return ""
            val unit = field.unit?.trim().orEmpty()
            FieldRules.formatNumber(n) + if (unit.isNotEmpty()) " $unit" else ""
        }
        ExtensionKinds.TEXT -> (value as? FieldValue.Text)?.value.orEmpty().replace('\n', ' ').replace('\r', ' ')
        ExtensionKinds.DATETIME -> (value as? FieldValue.DateTime)?.value?.let {
            TimeUtils.parseIsoMillis(it)?.let { ms -> TimeUtils.formatDisplay(ms) } ?: it
        }.orEmpty()
        ExtensionKinds.SINGLE_SELECT -> {
            val id = (value as? FieldValue.Single)?.optionId ?: return ""
            field.options.orEmpty().firstOrNull { it.id == id }?.label.orEmpty()
        }
        ExtensionKinds.MULTI_SELECT -> {
            val ids = (value as? FieldValue.Multi)?.optionIds?.toSet().orEmpty()
            field.options.orEmpty().filter { it.id in ids }.joinToString("、") { it.label }
        }
        else -> ""
    }

    /** Builds up to 4 key/value summary items for list cards. */
    fun cardItems(
        record: RecordEntity,
        keys: List<KeyEntity>,
        timeKeyId: String?,
        options: List<OptionEntity>,
        drugs: List<DrugEntity>,
        items: List<ProjectItemEntity> = emptyList(),
    ): List<Pair<String, String>> {
        val values = RecordValues.decode(record.valuesJson, keys)
        val result = mutableListOf<Pair<String, String>>()
        keys.forEach { key ->
            if (key.id == timeKeyId) return@forEach
            val value = values[key.id] ?: return@forEach
            if (value is FieldValue.Drugs) {
                val text = formatDrugItems(value.items, drugs, markDisabled = true, maxItems = 2)
                if (text.isNotBlank()) result.add(key.name to text)
            } else if (value is FieldValue.Extension) {
                val text = formatExtensionSummary(key, value.rows, items, markDisabled = true, maxRows = 2)
                if (text.isNotBlank()) result.add(key.name to text)
            } else {
                val text = formatValue(key, value, options, drugs, markDisabled = true, items = items)
                if (text.isNotBlank()) result.add(key.name to text)
            }
        }
        return result
    }

    /**
     * 搜索文本（PRD v1.3 8.3）：独立于展示格式化构造，卡片/详情仍保留单位与「（已停用）」标注。
     * - 数字只放规范显示值、不带单位；日期时间按 yyyy-MM-dd HH:mm；
     * - 单/多选只放选项名称（含仅本次临时名称），不含内部 ID 与停用标记；
     * - 药品按「药品名 数量 单位」可读文本匹配（v1.2 口径），不带停用标记；
     * - 扩展：字典条目名称（保存项当前名称/仅本次名称，含已停用）、数字（不带单位）、
     *   文本（保留换行）、日期时间、子选项显示名称；
     * - 不匹配项目名、字段名、类型名、状态标记；外层统一 lowercase，英文不区分大小写。
     */
    fun searchText(
        record: RecordEntity,
        keys: List<KeyEntity>,
        timeKeyId: String?,
        options: List<OptionEntity>,
        drugs: List<DrugEntity>,
        items: List<ProjectItemEntity> = emptyList(),
    ): String {
        val values = RecordValues.decode(record.valuesJson, keys)
        val parts = mutableListOf<String>()
        values.forEach { (keyId, value) ->
            val key = keys.firstOrNull { it.id == keyId } ?: return@forEach
            if (keyId == timeKeyId) {
                val iso = (value as? FieldValue.DateTime)?.value ?: return@forEach
                parts.add(TimeUtils.parseIsoMillis(iso)?.let { TimeUtils.formatDisplay(it) } ?: iso)
            } else {
                parts.add(searchValueText(key, value, options, drugs, items))
            }
        }
        // Always allow searching by effective/created time.
        TimeUtils.parseIsoMillis(timeKeyIso(record, timeKeyId))?.let { parts.add(TimeUtils.formatDisplay(it)) }
        parts.add(TimeUtils.formatDisplay(record.createdAt))
        return parts.joinToString(" ").lowercase()
    }

    private fun searchValueText(
        key: KeyEntity,
        value: FieldValue,
        options: List<OptionEntity>,
        drugs: List<DrugEntity>,
        items: List<ProjectItemEntity>,
    ): String = when (value) {
        is FieldValue.Num -> FieldRules.formatNumber(value.value)
        is FieldValue.Text -> value.value
        is FieldValue.DateTime ->
            TimeUtils.parseIsoMillis(value.value)?.let { TimeUtils.formatDisplay(it) } ?: value.value
        is FieldValue.Single -> if (value.isTemp) {
            value.tempLabel.orEmpty()
        } else {
            options.firstOrNull { it.keyId == key.id && it.id == value.optionId }?.label.orEmpty()
        }
        is FieldValue.Multi -> {
            val chosen = value.optionIds.toSet()
            val saved = options.filter { it.keyId == key.id && it.id in chosen }.map { it.label }
            (saved + value.tempLabels).filter { it.isNotBlank() }.joinToString("、")
        }
        is FieldValue.Drugs -> drugItemsSearchText(value.items, drugs)
        is FieldValue.Extension -> extensionSearchText(key, value.rows, items)
    }

    /** 药品搜索文本：药品名 + 数量 + 单位；不附加「（已停用）」标记。 */
    private fun drugItemsSearchText(items: List<DrugItemValue>, drugs: List<DrugEntity>): String {
        val byId = drugs.associateBy { it.id }
        return items.joinToString("、") { item ->
            val drug = byId[item.drugId]
            val name = drug?.name?.takeIf { it.isNotBlank() } ?: item.drugName.orEmpty()
            val unit = drug?.unit ?: item.unit.orEmpty()
            val qty = FieldRules.formatQuantity(item.quantity)
            listOf(name, qty, unit).filter { it.isNotBlank() }.joinToString(" ")
        }
    }

    private fun extensionSearchText(key: KeyEntity, rows: List<ExtensionRowValue>, items: List<ProjectItemEntity>): String {
        val snapshot = ExtensionLogic.snapshotOf(key) ?: return ""
        val itemById = items.associateBy { it.id }
        val parts = ArrayList<String>()
        rows.forEach { row ->
            row.itemId?.let { itemById[it]?.name }?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
            row.itemName?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
            snapshot.fields.forEach { field ->
                if (field.kind == ExtensionKinds.DICTIONARY) return@forEach
                val value = row.values[field.id] ?: return@forEach
                parts.add(extensionFieldSearchText(field, value))
            }
        }
        return parts.joinToString(" ")
    }

    /** 扩展非字典字段的搜索文本：数字不带单位、文本保留换行、子选项只取显示名称。 */
    private fun extensionFieldSearchText(field: ExtensionField, value: FieldValue): String = when (field.kind) {
        ExtensionKinds.NUMBER -> (value as? FieldValue.Num)?.value?.let { FieldRules.formatNumber(it) }.orEmpty()
        ExtensionKinds.TEXT -> (value as? FieldValue.Text)?.value.orEmpty()
        ExtensionKinds.DATETIME -> (value as? FieldValue.DateTime)?.value?.let {
            TimeUtils.parseIsoMillis(it)?.let { ms -> TimeUtils.formatDisplay(ms) } ?: it
        }.orEmpty()
        ExtensionKinds.SINGLE_SELECT -> {
            val id = (value as? FieldValue.Single)?.optionId ?: return ""
            field.options.orEmpty().firstOrNull { it.id == id }?.label.orEmpty()
        }
        ExtensionKinds.MULTI_SELECT -> {
            val ids = (value as? FieldValue.Multi)?.optionIds?.toSet().orEmpty()
            field.options.orEmpty().filter { it.id in ids }.joinToString("、") { it.label }
        }
        else -> ""
    }
}
