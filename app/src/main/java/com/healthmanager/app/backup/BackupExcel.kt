package com.healthmanager.app.backup

import com.healthmanager.app.data.db.DrugEntity
import com.healthmanager.app.data.db.FormEntity
import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.data.db.OptionEntity
import com.healthmanager.app.data.db.ProjectItemEntity
import com.healthmanager.app.domain.Cell
import com.healthmanager.app.domain.ExtensionField
import com.healthmanager.app.domain.ExtensionKinds
import com.healthmanager.app.domain.ExtensionLogic
import com.healthmanager.app.domain.FieldRules
import com.healthmanager.app.domain.FieldValue
import com.healthmanager.app.domain.KeyTypes
import com.healthmanager.app.domain.RecordFormat
import com.healthmanager.app.domain.SheetSpec
import com.healthmanager.app.domain.TimeUtils

/**
 * 按 PRD v1.3 第 10 章 / 附录 E 把数据库快照投影为 Excel 工作表描述。
 *
 * - 主表：普通表单按项目列；含药品明细的表单固定「日期/时间点/药品种类及用量」+ 其他项目；
 * - 扩展项目：主表摘要列 + 每个扩展项目一张 `{表单名}_{项目名}` 明细表（日期、时间点 + 字段列）；
 * - 工作表顺序：主表 → 按项目顺序输出药品明细表/扩展明细表；
 * - 表头去重：固定列优先，项目列追加「（项目）」、字段列追加「（字段）」并按需加序号；
 * - 临时/停用只写名称；数字保持数值单元格；数字字段单位进表头。
 */
internal object BackupExcel {
    private const val HEADER_DATE = "日期"
    private const val HEADER_TIME = "时间点"
    private const val HEADER_DRUG_SUMMARY = "药品种类及用量"
    private const val HEADER_DRUG_NAME = "药品品种"
    private const val HEADER_QUANTITY = "数量"
    private const val HEADER_UNIT = "单位"
    private const val HEADER_RECORD_TIME = "记录时间"
    private const val DETAIL_SHEET_SUFFIX = "_药品明细"

    fun buildSheets(index: SnapshotIndex, forms: List<FormEntity>): List<SheetSpec> {
        val sheets = ArrayList<SheetSpec>()
        for (form in forms) {
            val projections = RecordProjector.project(index, form)
            if (projections.isEmpty()) continue
            val keys = index.keys(form.id)
            val optionsByKey = keys.associate { it.id to index.options(it.id) }
            val itemsByKey = keys.associate { it.id to index.projectItems(it.id) }
            val drugKey = keys.firstOrNull { it.type == KeyTypes.DRUG_ITEMS }
            val sorted = if (drugKey != null) {
                projections.sortedWith(RecordProjector.EXCEL_DRUG_ORDER)
            } else {
                projections.sortedWith(RecordProjector.EXCEL_PLAIN_ORDER)
            }
            if (drugKey == null) {
                sheets.add(buildPlainSheet(form, keys, optionsByKey, itemsByKey, sorted))
            } else {
                val drugs = index.drugs(form.id)
                sheets.add(buildDrugMainSheet(form, keys, drugKey, optionsByKey, itemsByKey, drugs, sorted))
            }
            // 主表之后按项目顺序输出所有明细表（药品明细 + 每个扩展项目）。
            for (key in keys) {
                when (key.type) {
                    KeyTypes.DRUG_ITEMS -> {
                        val drugs = index.drugs(form.id)
                        sheets.add(buildDrugDetailSheet(form, key, drugs, sorted))
                    }
                    KeyTypes.EXTENSION -> {
                        sheets.add(
                            buildExtensionDetailSheet(
                                form = form,
                                key = key,
                                items = itemsByKey[key.id].orEmpty(),
                                sorted = sorted,
                            )
                        )
                    }
                }
            }
        }
        return sheets
    }

    // ---------------------------------------------------------------- plain form

    private fun buildPlainSheet(
        form: FormEntity,
        keys: List<KeyEntity>,
        optionsByKey: Map<String, List<OptionEntity>>,
        itemsByKey: Map<String, List<ProjectItemEntity>>,
        projections: List<RecordProjection>,
    ): SheetSpec {
        val timeKey = keys.firstOrNull { it.id == form.timeKeyId && it.type == KeyTypes.DATETIME }
        val rawHeaders = ArrayList<String>()
        if (timeKey == null) rawHeaders.add(HEADER_RECORD_TIME)
        keys.forEach { rawHeaders.add(projectHeader(it)) }
        val headers = dedupHeaders(rawHeaders, fixedCount = if (timeKey == null) 1 else 0, suffix = "项目")

        val rows = projections.map { p ->
            val cells = ArrayList<Cell>(headers.size)
            if (timeKey == null) cells.add(Cell.Text(TimeUtils.formatDisplay(p.record.createdAt)))
            for (key in keys) {
                cells.add(valueCell(key, p.values[key.id], optionsByKey[key.id].orEmpty(), itemsByKey[key.id].orEmpty()))
            }
            cells
        }
        return SheetSpec(name = form.name, headers = headers, rows = rows)
    }

    // ---------------------------------------------------------------- drug form

    private fun buildDrugMainSheet(
        form: FormEntity,
        keys: List<KeyEntity>,
        drugKey: KeyEntity,
        optionsByKey: Map<String, List<OptionEntity>>,
        itemsByKey: Map<String, List<ProjectItemEntity>>,
        drugs: List<DrugEntity>,
        sorted: List<RecordProjection>,
    ): SheetSpec {
        val drugsById = drugs.associateBy { it.id }
        val otherKeys = keys.filter { it.id != form.timeKeyId && it.id != drugKey.id }
        val rawHeaders = ArrayList<String>(3 + otherKeys.size)
        rawHeaders.add(HEADER_DATE)
        rawHeaders.add(HEADER_TIME)
        rawHeaders.add(HEADER_DRUG_SUMMARY)
        otherKeys.forEach { rawHeaders.add(projectHeader(it)) }
        val headers = dedupHeaders(rawHeaders, fixedCount = 3, suffix = "项目")

        val rows = sorted.map { p ->
            val cells = ArrayList<Cell>(headers.size)
            cells.add(Cell.Text(TimeUtils.formatDate(p.effectiveMillis)))
            cells.add(Cell.Text(TimeUtils.formatTime(p.effectiveMillis)))
            cells.add(drugSummaryCell(p.values[drugKey.id], drugsById))
            for (key in otherKeys) {
                cells.add(valueCell(key, p.values[key.id], optionsByKey[key.id].orEmpty(), itemsByKey[key.id].orEmpty()))
            }
            cells
        }
        return SheetSpec(name = form.name, headers = headers, rows = rows)
    }

    private fun buildDrugDetailSheet(
        form: FormEntity,
        drugKey: KeyEntity,
        drugs: List<DrugEntity>,
        sorted: List<RecordProjection>,
    ): SheetSpec {
        val drugsById = drugs.associateBy { it.id }
        val rows = ArrayList<List<Cell>>()
        for (p in sorted) {
            val drugValue = p.values[drugKey.id] as? FieldValue.Drugs ?: continue
            val date = TimeUtils.formatDate(p.effectiveMillis)
            val time = TimeUtils.formatTime(p.effectiveMillis)
            for (item in drugValue.items) {
                val drug = drugsById[item.drugId] ?: continue
                val qty = canonicalQuantity(item.quantity) ?: continue
                val unit = drug.unit.trim()
                rows.add(
                    listOf(
                        Cell.Text(date),
                        Cell.Text(time),
                        Cell.Text(drug.name),
                        Cell.Number(qty.toDouble()),
                        if (unit.isNotEmpty()) Cell.Text(unit) else Cell.Empty,
                    ),
                )
            }
        }
        return SheetSpec(
            name = form.name + DETAIL_SHEET_SUFFIX,
            headers = listOf(HEADER_DATE, HEADER_TIME, HEADER_DRUG_NAME, HEADER_QUANTITY, HEADER_UNIT),
            rows = rows,
        )
    }

    // ---------------------------------------------------------------- extension detail

    private fun buildExtensionDetailSheet(
        form: FormEntity,
        key: KeyEntity,
        items: List<ProjectItemEntity>,
        sorted: List<RecordProjection>,
    ): SheetSpec {
        val snapshot = ExtensionLogic.snapshotOf(key) ?: return SheetSpec(
            name = "${form.name}_${key.name}",
            headers = listOf(HEADER_DATE, HEADER_TIME),
            rows = emptyList(),
        )
        val itemById = items.associateBy { it.id }
        val rawHeaders = ArrayList<String>(2 + snapshot.fields.size)
        rawHeaders.add(HEADER_DATE)
        rawHeaders.add(HEADER_TIME)
        snapshot.fields.forEach { rawHeaders.add(fieldHeader(it)) }
        val headers = dedupHeaders(rawHeaders, fixedCount = 2, suffix = "字段")

        val rows = ArrayList<List<Cell>>()
        for (p in sorted) {
            val ext = p.values[key.id] as? FieldValue.Extension ?: continue
            val date = TimeUtils.formatDate(p.effectiveMillis)
            val time = TimeUtils.formatTime(p.effectiveMillis)
            for (row in ext.rows) {
                if (ExtensionLogic.isBlankRow(row)) continue
                val cells = ArrayList<Cell>(headers.size)
                cells.add(Cell.Text(date))
                cells.add(Cell.Text(time))
                for (field in snapshot.fields) {
                    cells.add(extensionFieldCell(field, row, itemById))
                }
                rows.add(cells)
            }
        }
        return SheetSpec(
            name = "${form.name}_${key.name}",
            headers = headers,
            rows = rows,
        )
    }

    // ---------------------------------------------------------------- header helpers

    /** 主表项目列表头：数字带单位；扩展/其他用项目名。 */
    private fun projectHeader(key: KeyEntity): String {
        val unit = key.unit?.trim().orEmpty()
        return if (key.type == KeyTypes.NUMBER && unit.isNotEmpty()) "${key.name}（$unit）" else key.name
    }

    /** 扩展明细表字段列头：数字带单位；其他用字段标签。 */
    private fun fieldHeader(field: ExtensionField): String {
        val unit = field.unit?.trim().orEmpty()
        return if (field.kind == ExtensionKinds.NUMBER && unit.isNotEmpty()) "${field.label}（$unit）" else field.label
    }

    /**
     * 表头唯一化：前 [fixedCount] 个固定列优先保留原名；后续列与已用表头重名时
     * 追加「（项目）」/「（字段）」；仍重名则追加 2、3…（如 `日期（项目2）`）。
     */
    private fun dedupHeaders(raw: List<String>, fixedCount: Int, suffix: String): List<String> {
        val used = HashSet<String>()
        val result = ArrayList<String>(raw.size)
        raw.forEachIndexed { index, header ->
            if (index < fixedCount) {
                used.add(header.trim().lowercase())
                result.add(header)
                return@forEachIndexed
            }
            var candidate = header
            var n = 0
            while (!used.add(candidate.trim().lowercase())) {
                n++
                candidate = if (n == 1) "${header}（$suffix）" else "${header}（$suffix$n）"
            }
            result.add(candidate)
        }
        return result
    }

    // ---------------------------------------------------------------- cell helpers

    private fun valueCell(
        key: KeyEntity,
        value: FieldValue?,
        options: List<OptionEntity>,
        items: List<ProjectItemEntity>,
    ): Cell = when (key.type) {
        KeyTypes.NUMBER -> {
            val n = (value as? FieldValue.Num)?.value
            val canonical = n?.let { canonicalNumber(it) }
            if (canonical != null) Cell.Number(canonical.toDouble()) else Cell.Empty
        }
        KeyTypes.TEXT -> {
            val text = (value as? FieldValue.Text)?.value.orEmpty()
            if (text.isEmpty()) Cell.Empty else Cell.Text(text)
        }
        KeyTypes.DATETIME -> {
            val raw = (value as? FieldValue.DateTime)?.value
            val ms = raw?.let { parseIsoStrict(it) }
            if (ms != null) Cell.Text(TimeUtils.formatDisplay(ms)) else Cell.Empty
        }
        KeyTypes.SINGLE_SELECT -> {
            val single = value as? FieldValue.Single
            val label = when {
                single == null -> null
                single.isTemp -> single.tempLabel
                else -> options.firstOrNull { it.id == single.optionId }?.label
            }
            if (label != null) Cell.Text(label) else Cell.Empty
        }
        KeyTypes.MULTI_SELECT -> {
            val multi = value as? FieldValue.Multi
            val saved = multi?.optionIds?.toSet().orEmpty()
            val labels = options.filter { it.id in saved }.map { it.label } + multi?.tempLabels.orEmpty()
            if (labels.isEmpty()) Cell.Empty else Cell.Text(labels.joinToString("、"))
        }
        KeyTypes.EXTENSION -> {
            val rows = (value as? FieldValue.Extension)?.rows.orEmpty()
            val text = RecordFormat.formatExtensionSummary(key, rows, items, markDisabled = false)
            if (text.isEmpty()) Cell.Empty else Cell.Text(text)
        }
        KeyTypes.DRUG_ITEMS -> Cell.Empty
        else -> Cell.Empty
    }

    private fun extensionFieldCell(
        field: ExtensionField,
        row: com.healthmanager.app.domain.ExtensionRowValue,
        itemById: Map<String, ProjectItemEntity>,
    ): Cell = when (field.kind) {
        ExtensionKinds.DICTIONARY -> {
            val name = row.itemId?.let { itemById[it]?.name } ?: row.itemName
            if (name.isNullOrEmpty()) Cell.Empty else Cell.Text(name)
        }
        ExtensionKinds.NUMBER -> {
            val n = (row.values[field.id] as? FieldValue.Num)?.value
            val canonical = n?.let { canonicalNumber(it) }
            if (canonical != null) Cell.Number(canonical.toDouble()) else Cell.Empty
        }
        ExtensionKinds.TEXT -> {
            val text = (row.values[field.id] as? FieldValue.Text)?.value.orEmpty()
            if (text.isEmpty()) Cell.Empty else Cell.Text(text)
        }
        ExtensionKinds.DATETIME -> {
            val raw = (row.values[field.id] as? FieldValue.DateTime)?.value
            val ms = raw?.let { parseIsoStrict(it) }
            if (ms != null) Cell.Text(TimeUtils.formatDisplay(ms)) else Cell.Empty
        }
        ExtensionKinds.SINGLE_SELECT -> {
            val id = (row.values[field.id] as? FieldValue.Single)?.optionId
            val label = field.options.orEmpty().firstOrNull { it.id == id }?.label
            if (label != null) Cell.Text(label) else Cell.Empty
        }
        ExtensionKinds.MULTI_SELECT -> {
            val ids = (row.values[field.id] as? FieldValue.Multi)?.optionIds?.toSet().orEmpty()
            val labels = field.options.orEmpty().filter { it.id in ids }.map { it.label }
            if (labels.isEmpty()) Cell.Empty else Cell.Text(labels.joinToString("、"))
        }
        else -> Cell.Empty
    }

    private fun drugSummaryCell(value: FieldValue?, drugsById: Map<String, DrugEntity>): Cell {
        val items = (value as? FieldValue.Drugs)?.items.orEmpty()
        val parts = ArrayList<String>(items.size)
        for (item in items) {
            val drug = drugsById[item.drugId] ?: continue
            val qty = canonicalQuantity(item.quantity) ?: continue
            val unit = drug.unit.trim()
            parts.add(if (unit.isEmpty()) "${drug.name} $qty" else "${drug.name} $qty $unit")
        }
        return if (parts.isEmpty()) Cell.Empty else Cell.Text(parts.joinToString("；"))
    }
}
