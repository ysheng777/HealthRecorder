package com.healthmanager.app.backup

import com.healthmanager.app.data.db.DrugComboEntity
import com.healthmanager.app.data.db.DrugComboItemEntity
import com.healthmanager.app.data.db.DrugEntity
import com.healthmanager.app.data.db.ExtensionTypeEntity
import com.healthmanager.app.data.db.FormEntity
import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.data.db.OptionEntity
import com.healthmanager.app.data.db.ProjectItemEntity
import com.healthmanager.app.data.db.RecordEntity
import com.healthmanager.app.data.db.ReminderEntity
import com.healthmanager.app.domain.DrugItemValue
import com.healthmanager.app.domain.ExtensionCodec
import com.healthmanager.app.domain.ExtensionItem
import com.healthmanager.app.domain.ExtensionKinds
import com.healthmanager.app.domain.ExtensionLimits
import com.healthmanager.app.domain.ExtensionOption
import com.healthmanager.app.domain.ExtensionRowValue
import com.healthmanager.app.domain.ExtensionSnapshot
import com.healthmanager.app.domain.FieldValue
import com.healthmanager.app.domain.FormIcons
import com.healthmanager.app.domain.KeyTypes
import com.healthmanager.app.domain.Naming
import com.healthmanager.app.domain.PresetTypes
import com.healthmanager.app.domain.RecordValues
import java.util.UUID

/**
 * 对数据库快照做业务排序与分组：
 * - 表单：`position` 升序（加入顺序），同位置再按 `createdAt`；
 * - 项目：表单内 `position` 升序、`createdAt`；
 * - 选项：项目内 `position`；
 * - 项目字典条目：扩展项目内 `position`，同位置按 ID；
 * - 扩展类型库：创建顺序（`createdAt` 升序，同时间按 ID 稳定排序）；
 * - 药品：表单内 `position`；
 * - 快捷组合：表单内 `position`；组合项：组合内 `position`；
 * - 记录：表单内保持读取顺序（导出时按有效时间等规则重排）。
 */
internal class SnapshotIndex(snapshot: StoreSnapshot) {
    val forms: List<FormEntity> = snapshot.forms.sortedWith(
        compareBy<FormEntity> { it.position }.thenBy { it.createdAt },
    )

    private val keysByForm: Map<String, List<KeyEntity>> = snapshot.keys.groupBy { it.formId }
        .mapValues { (_, list) -> list.sortedWith(compareBy<KeyEntity> { it.position }.thenBy { it.createdAt }) }
    private val optionsByKey: Map<String, List<OptionEntity>> = snapshot.options.groupBy { it.keyId }
        .mapValues { (_, list) -> list.sortedWith(compareBy<OptionEntity> { it.position }) }
    private val projectItemsByKey: Map<String, List<ProjectItemEntity>> = snapshot.projectItems.groupBy { it.projectId }
        .mapValues { (_, list) -> list.sortedWith(compareBy<ProjectItemEntity> { it.position }.thenBy { it.id }) }
    private val extensionTypesSorted: List<ExtensionTypeEntity> = snapshot.extensionTypes.sortedWith(
        compareBy<ExtensionTypeEntity> { it.createdAt }.thenBy { it.id },
    )
    private val extensionTypesById: Map<String, ExtensionTypeEntity> = extensionTypesSorted.associateBy { it.id }
    private val drugsByForm: Map<String, List<DrugEntity>> = snapshot.drugs.groupBy { it.formId }
        .mapValues { (_, list) -> list.sortedWith(compareBy<DrugEntity> { it.position }) }
    private val combosByForm: Map<String, List<DrugComboEntity>> = snapshot.combos.groupBy { it.formId }
        .mapValues { (_, list) -> list.sortedWith(compareBy<DrugComboEntity> { it.position }) }
    private val itemsByCombo: Map<String, List<DrugComboItemEntity>> = snapshot.comboItems.groupBy { it.comboId }
        .mapValues { (_, list) -> list.sortedWith(compareBy<DrugComboItemEntity> { it.position }) }
    private val recordsByForm: Map<String, List<RecordEntity>> = snapshot.records.groupBy { it.formId }

    /** 提醒保持数据库读取顺序（`createdAt` 升序；导入时按数组顺序写回）。 */
    val reminders: List<ReminderEntity> = snapshot.reminders

    fun keys(formId: String): List<KeyEntity> = keysByForm[formId].orEmpty()

    fun options(keyId: String): List<OptionEntity> = optionsByKey[keyId].orEmpty()

    /**
     * 某扩展项目的字典条目（按 `position` 升序；含已停用条目）。
     *
     * 稳定 API：Excel 明细/摘要、备份导出与单表单映射均通过该访问器读取；非扩展项目返回空列表。
     */
    fun projectItems(keyId: String): List<ProjectItemEntity> = projectItemsByKey[keyId].orEmpty()

    /** 用户扩展类型库（创建顺序；不含内置药品明细）。稳定 API，供 Excel/备份/预览使用。 */
    fun extensionTypes(): List<ExtensionTypeEntity> = extensionTypesSorted

    /** 按 ID 查用户扩展类型（未找到返回 null）。稳定 API。 */
    fun extensionType(id: String): ExtensionTypeEntity? = extensionTypesById[id]

    fun drugs(formId: String): List<DrugEntity> = drugsByForm[formId].orEmpty()

    fun combos(formId: String): List<DrugComboEntity> = combosByForm[formId].orEmpty()

    fun comboItems(comboId: String): List<DrugComboItemEntity> = itemsByCombo[comboId].orEmpty()

    fun records(formId: String): List<RecordEntity> = recordsByForm[formId].orEmpty()
}

/** 一条记录的导出投影：有效记录时间 + 清洗/解析后的项目值（只含当前项目、非空值）。 */
internal data class RecordProjection(
    val record: RecordEntity,
    val effectiveMillis: Long,
    val values: Map<String, FieldValue>,
)

/**
 * 记录投影与排序：
 * - 有效记录时间（7.3）：表单设置了记录时间项目且该项目值为合法 ISO 时取该值，否则回退 `createdAt`；
 * - JSON 与普通 Excel 行：有效时间升序 → `createdAt` 升序 → 记录 ID 升序；
 * - 含药品明细的主表/明细表：日期、时间点（分钟）升序 → `createdAt` 升序 → 记录 ID 升序。
 */
internal object RecordProjector {
    val JSON_ORDER: Comparator<RecordProjection> = compareBy<RecordProjection> { it.effectiveMillis }
        .thenBy { it.record.createdAt }
        .thenBy { it.record.id }

    val EXCEL_PLAIN_ORDER: Comparator<RecordProjection> = JSON_ORDER

    val EXCEL_DRUG_ORDER: Comparator<RecordProjection> = compareBy<RecordProjection> {
        Math.floorDiv(it.effectiveMillis, 60_000L)
    }.thenBy { it.record.createdAt }.thenBy { it.record.id }

    fun project(index: SnapshotIndex, form: FormEntity): List<RecordProjection> {
        val keys = index.keys(form.id)
        val optionsByKey = keys.associate { it.id to index.options(it.id) }
        val drugsById = index.drugs(form.id).associateBy { it.id }
        val timeKey = form.timeKeyId?.let { id -> keys.firstOrNull { it.id == id && it.type == KeyTypes.DATETIME } }
        return index.records(form.id).map { record ->
            val decoded = runCatching { RecordValues.decode(record.valuesJson, keys) }.getOrDefault(emptyMap())
            var effective = record.createdAt
            if (timeKey != null) {
                val raw = (decoded[timeKey.id] as? FieldValue.DateTime)?.value
                val ms = raw?.let { parseIsoStrict(it) }
                if (ms != null) effective = ms
            }
            val sanitized = LinkedHashMap<String, FieldValue>()
            for (key in keys) {
                val value = decoded[key.id] ?: continue
                val clean = sanitizeExportValue(index, key, value, optionsByKey[key.id].orEmpty(), drugsById)
                if (clean != null) sanitized[key.id] = clean
            }
            RecordProjection(record, effective, sanitized)
        }
    }

    /**
     * 导出前对内部值做一致性清洗（保证应用导出的备份可被自身导入）：
     * - 数字四舍五入到 2 位并落在全局范围；文本空串省略；日期时间须为合法 ISO；
     * - 单选/多选：保存项仅保留当前项目选项（多选按选项顺序、去重）；仅本次值清洗 label 并保留为临时值；
     *   空值省略；
     * - 药品行仅保留本表单药品、去重、数量合法、最多 30 行；
     * - 扩展行：仅保留当前快照的字段与项目字典条目；仅保留非空行（固定行最多 1 行、变量行最多 30 行）；
     *   固定选项子字段只保留固定选项 ID（无临时值）；空值/null 省略；
     * - 空值返回 null（省略该项目）。
     */
    private fun sanitizeExportValue(
        index: SnapshotIndex,
        key: KeyEntity,
        value: FieldValue,
        options: List<OptionEntity>,
        drugsById: Map<String, DrugEntity>,
    ): FieldValue? = when (value) {
        is FieldValue.Num -> {
            val rounded = round2(value.value)
            if (rounded != null && rounded >= -999999.0 && rounded <= 999999.0) FieldValue.Num(rounded) else null
        }
        is FieldValue.Text -> if (value.value.isEmpty()) null else FieldValue.Text(value.value)
        is FieldValue.DateTime -> if (value.value.isNotEmpty() && parseIsoStrict(value.value) != null) {
            FieldValue.DateTime(value.value)
        } else {
            null
        }
        is FieldValue.Single -> {
            if (value.isTemp) {
                BackupJson.sanitizeTempLabel(value.tempLabel)?.let { FieldValue.Single("", it) }
            } else if (options.any { it.id == value.optionId }) {
                FieldValue.Single(value.optionId)
            } else {
                null
            }
        }
        is FieldValue.Multi -> {
            val chosen = value.optionIds.toSet()
            val saved = options.map { it.id }.filter { it in chosen }
            val temps = ArrayList<String>()
            val seenTemp = HashSet<String>()
            for (raw in value.tempLabels) {
                val label = BackupJson.sanitizeTempLabel(raw) ?: continue
                if (seenTemp.add(BackupJson.sanitizeTempKey(label))) temps.add(label)
            }
            if (saved.isEmpty() && temps.isEmpty()) null else FieldValue.Multi(saved, temps)
        }
        is FieldValue.Drugs -> {
            val seen = HashSet<String>()
            val items = ArrayList<DrugItemValue>()
            for (item in value.items) {
                if (items.size >= 30) break
                if (!seen.add(item.drugId)) continue
                if (item.drugId !in drugsById) continue
                val qty = round2(item.quantity) ?: continue
                if (qty < 0.01 || qty > 9999.0) continue
                items.add(DrugItemValue(drugId = item.drugId, quantity = qty))
            }
            if (items.isEmpty()) null else FieldValue.Drugs(items)
        }
        is FieldValue.Extension -> sanitizeExtensionValue(index, key, value)
    }

    /** 扩展行清洗：与导出的快照（[ExtensionExport.forProject]）保持一致；仅保留非空行。 */
    private fun sanitizeExtensionValue(index: SnapshotIndex, key: KeyEntity, value: FieldValue.Extension): FieldValue.Extension? {
        val ext = ExtensionExport.forProject(index, key) ?: return null
        val itemIds = ext.items.map { it.id }.toSet()
        val maxRows = if (ext.variableRows) 30 else 1
        val rows = ArrayList<ExtensionRowValue>()
        for (row in value.rows) {
            if (rows.size >= maxRows) break
            var itemId: String? = null
            var itemName: String? = null
            if (ext.hasDictionary) {
                val rawId = row.itemId?.takeIf { it.isNotEmpty() && it in itemIds }
                if (rawId != null) {
                    itemId = rawId
                } else {
                    itemName = BackupJson.sanitizeTempLabel(row.itemName)
                }
            }
            val values = LinkedHashMap<String, FieldValue>()
            for (field in ext.fields) {
                if (field.kind == ExtensionKinds.DICTIONARY) continue
                val raw = row.values[field.id] ?: continue
                val clean = sanitizeExtensionFieldValue(field, raw) ?: continue
                values[field.id] = clean
            }
            if (itemId == null && itemName == null && values.isEmpty()) continue
            rows.add(ExtensionRowValue(itemId = itemId, itemName = itemName, values = values))
        }
        if (rows.isEmpty()) return null
        return FieldValue.Extension(rows)
    }

    /** 行内非字典字段值清洗（子字段单选/多选只保留固定选项 ID，不保留临时值）。 */
    private fun sanitizeExtensionFieldValue(field: com.healthmanager.app.domain.ExtensionField, value: FieldValue): FieldValue? =
        when (field.kind) {
            ExtensionKinds.NUMBER -> {
                val n = (value as? FieldValue.Num)?.value
                val rounded = n?.let { round2(it) }
                if (rounded != null && rounded >= -999999.0 && rounded <= 999999.0) FieldValue.Num(rounded) else null
            }
            ExtensionKinds.TEXT -> {
                val s = (value as? FieldValue.Text)?.value
                if (s.isNullOrEmpty()) null else FieldValue.Text(s)
            }
            ExtensionKinds.DATETIME -> {
                val s = (value as? FieldValue.DateTime)?.value
                if (s != null && parseIsoStrict(s) != null) FieldValue.DateTime(s) else null
            }
            ExtensionKinds.SINGLE_SELECT -> {
                val single = value as? FieldValue.Single
                val id = single?.takeIf { !it.isTemp }?.optionId
                if (id != null && field.options.orEmpty().any { it.id == id }) FieldValue.Single(id) else null
            }
            ExtensionKinds.MULTI_SELECT -> {
                val multi = value as? FieldValue.Multi ?: return null
                val chosen = multi.optionIds.toSet()
                val ordered = field.options.orEmpty().map { it.id }.filter { it in chosen }
                if (ordered.isEmpty()) null else FieldValue.Multi(ordered, emptyList())
            }
            else -> null
        }
}

internal data class SingleImportPlan(
    val formId: String,
    val snapshot: StoreSnapshot,
)

/**
 * 备份数据模型 ↔ 数据库实体/JSON 的映射与构造（PRD v1.3 11.7）。
 *
 * 导出：
 * - 完整备份：`extensionTypes` = 全部用户类型（创建顺序，不含内置药品明细）；表单用 `projects`/`timeProjectId`；
 *   扩展项目内嵌快照 + 项目字典条目 + addMode；基础单/多选写 addMode；记录含仅本次值与扩展行；
 * - 单表单备份：`extensionTypes=[]`；快照自包含；仅结构时 `records=[]`。
 *
 * 导入：
 * - 完整备份：保留所有 ID/时间戳/顺序，覆盖写回类型库、表单、项目、选项、项目字典、记录、提醒；
 * - 单表单：表单/项目/顶层选项/项目字典条目/记录/药品/组合全部新 ID，快照字段/子选项/条目新 ID，
 *   同步重写记录值引用与组合项 drugId；`typeId/typeName/typeVersion` 原样保留；类型库不变；
 * - v1 备份（校验器映射后 `addMode=save`、无扩展/临时值）走同一路径。
 */
internal object BackupMapper {
    private fun safeUpdated(createdAt: Long, updatedAt: Long): Long = if (updatedAt < createdAt) createdAt else updatedAt

    // ------------------------------------------------------------ export: build BackupData

    fun buildAllBackup(index: SnapshotIndex, exportedAt: String, appVersion: String): BackupData {
        val usedPresets = HashSet<String>()
        val usedFormNames = ArrayList<String>()
        val backupForms = index.forms.map { form ->
            val name = uniqueName(exportSafeName(form.name, NAME_FALLBACK_FORM), usedFormNames, 20)
            toBackupForm(index, form, usedPresets, name)
        }
        val formIds = index.forms.map { it.id }.toSet()

        val extensionTypes = ArrayList<BackupExtensionType>()
        val usedTypeNames = HashSet<String>()
        index.extensionTypes().take(ExtensionLimits.MAX_TYPES).forEachIndexed { i, type ->
            extensionTypes.add(ExtensionExport.forType(type, i, usedTypeNames))
        }

        data class Timed(val effective: Long, val createdAt: Long, val id: String, val formId: String, val record: RecordEntity, val values: Map<String, FieldValue>)

        val timed = ArrayList<Timed>()
        for (form in index.forms) {
            for (p in RecordProjector.project(index, form)) {
                timed.add(Timed(p.effectiveMillis, p.record.createdAt, p.record.id, form.id, p.record, p.values))
            }
        }
        timed.sortWith(compareBy<Timed> { it.effective }.thenBy { it.createdAt }.thenBy { it.id })
        val records = timed.map {
            BackupRecord(
                id = it.record.id,
                formId = it.formId,
                createdAt = it.record.createdAt,
                updatedAt = safeUpdated(it.record.createdAt, it.record.updatedAt),
                values = it.values,
            )
        }

        val reminders = ArrayList<BackupReminder>()
        val usedReminderNames = ArrayList<String>()
        for (r in index.reminders) {
            val reminder = toBackupReminder(r, formIds, usedReminderNames) ?: continue
            reminders.add(reminder)
        }
        return BackupData(
            scope = SCOPE_ALL,
            includesData = true,
            exportedAt = exportedAt,
            appVersion = appVersion,
            forms = backupForms,
            records = records,
            reminders = reminders,
            extensionTypes = extensionTypes,
            formatVersion = BACKUP_FORMAT_VERSION,
        )
    }

    fun buildFormBackup(
        index: SnapshotIndex,
        form: FormEntity,
        includeRecords: Boolean,
        exportedAt: String,
        appVersion: String,
    ): BackupData {
        val backupForm = toBackupForm(index, form, HashSet(), exportSafeName(form.name, NAME_FALLBACK_FORM))
        val records = if (includeRecords) {
            RecordProjector.project(index, form)
                .sortedWith(RecordProjector.JSON_ORDER)
                .map { p ->
                    BackupRecord(
                        id = p.record.id,
                        formId = form.id,
                        createdAt = p.record.createdAt,
                        updatedAt = safeUpdated(p.record.createdAt, p.record.updatedAt),
                        values = p.values,
                    )
                }
        } else {
            emptyList()
        }
        return BackupData(
            scope = SCOPE_FORM,
            includesData = includeRecords,
            exportedAt = exportedAt,
            appVersion = appVersion,
            forms = listOf(backupForm),
            records = records,
            reminders = emptyList(),
            extensionTypes = emptyList(),
            formatVersion = BACKUP_FORMAT_VERSION,
        )
    }

    private fun toBackupForm(
        index: SnapshotIndex,
        form: FormEntity,
        usedPresets: MutableSet<String>,
        exportName: String,
    ): BackupForm {
        val rawKeys = index.keys(form.id)
        val exportedKeyIds = rawKeys.map { it.id }.toSet()
        val timeKeyId = form.timeKeyId?.takeIf { id ->
            id in exportedKeyIds && rawKeys.first { it.id == id }.type == KeyTypes.DATETIME
        }
        val usedProjectNames = ArrayList<String>()
        val keys = rawKeys.map { toBackupKey(index, it, isTimeKey = it.id == timeKeyId, usedProjectNames) }
        val hasDrugKey = keys.any { it.type == KeyTypes.DRUG_ITEMS }

        val drugs: List<BackupDrug>
        val drugIds: Set<String>
        if (hasDrugKey) {
            val usedDrugNames = ArrayList<String>()
            drugs = index.drugs(form.id).map { d ->
                val unit = exportSafeText(d.unit, 16).ifEmpty { "片" }
                val name = uniqueName(exportSafeName(d.name, NAME_FALLBACK_DRUG), usedDrugNames, 20)
                val defaultQty = d.defaultQuantity?.let { q -> canonicalQuantity(q)?.toDouble() }
                BackupDrug(id = d.id, name = name, unit = unit, defaultQuantity = defaultQty, disabled = d.disabled)
            }
            drugIds = drugs.map { it.id }.toSet()
        } else {
            drugs = emptyList()
            drugIds = emptySet()
        }

        val combos: List<BackupCombo>
        if (hasDrugKey) {
            val usedComboNames = ArrayList<String>()
            val list = ArrayList<BackupCombo>()
            for (c in index.combos(form.id)) {
                val name = uniqueName(exportSafeName(c.name, NAME_FALLBACK_COMBO), usedComboNames, 20)
                val seenDrugs = HashSet<String>()
                val items = ArrayList<BackupComboItem>()
                for (item in index.comboItems(c.id)) {
                    if (items.size >= 30) break
                    if (item.drugId !in drugIds) continue
                    if (!seenDrugs.add(item.drugId)) continue
                    val qty = canonicalQuantity(item.quantity)?.toDouble() ?: continue
                    items.add(BackupComboItem(drugId = item.drugId, quantity = qty))
                }
                // 组合至少 1 行；异常数据（全部行无效）跳过该组合，避免导出无法导入的备份。
                if (items.isNotEmpty()) {
                    list.add(BackupCombo(id = c.id, name = name, items = items))
                }
            }
            combos = list.take(20)
        } else {
            combos = emptyList()
        }

        val presetType = form.presetType
            ?.takeIf { it == PresetTypes.BLOOD_PRESSURE || it == PresetTypes.MEDICATION }
            ?.takeIf { usedPresets.add(it) }

        return BackupForm(
            id = form.id,
            name = exportName,
            icon = if (form.icon in FormIcons.ALL) form.icon else "form",
            presetType = presetType,
            timeKeyId = timeKeyId,
            createdAt = form.createdAt,
            updatedAt = safeUpdated(form.createdAt, form.updatedAt),
            keys = keys,
            drugs = drugs,
            combos = combos,
        )
    }

    private fun toBackupKey(
        index: SnapshotIndex,
        key: KeyEntity,
        isTimeKey: Boolean,
        usedProjectNames: MutableList<String>,
    ): BackupKey {
        // 异常类型（非 7 种合法类型之一）导出为文本项目，保证导出物仍可被自身导入。
        val effectiveType = if (key.type in KeyTypes.ALL) key.type else KeyTypes.TEXT
        val isNumber = effectiveType == KeyTypes.NUMBER
        val isSelect = effectiveType == KeyTypes.SINGLE_SELECT || effectiveType == KeyTypes.MULTI_SELECT
        val isExtension = effectiveType == KeyTypes.EXTENSION
        val options = if (isSelect) {
            val usedOptionLabels = ArrayList<String>()
            index.options(key.id).map { o ->
                BackupOption(
                    id = o.id,
                    label = uniqueName(exportSafeName(o.label, NAME_FALLBACK_OPTION), usedOptionLabels, 20),
                    disabled = o.disabled,
                )
            }
        } else {
            emptyList()
        }
        var min: Double? = null
        var max: Double? = null
        if (isNumber) {
            min = key.minValue?.let { canonicalNumber(it)?.toDouble() }
            max = key.maxValue?.let { canonicalNumber(it)?.toDouble() }
            if (min != null && max != null && min > max) {
                min = null
                max = null
            }
        }
        val unit = if (isNumber) exportSafeText(key.unit, 16).ifEmpty { null } else null
        val hint = exportSafeText(key.hint, 40).ifEmpty { null }
        val addMode = if (isSelect) key.addMode.takeIf { it in ExtensionLimits.ADD_MODES } ?: "save" else null
        val extension = if (isExtension) ExtensionExport.forProject(index, key) else null
        return BackupKey(
            id = key.id,
            name = uniqueName(exportSafeName(key.name, NAME_FALLBACK_PROJECT), usedProjectNames, 20),
            type = effectiveType,
            required = if (isTimeKey) true else key.required,
            unit = unit,
            hint = hint,
            multiline = effectiveType == KeyTypes.TEXT && key.multiline,
            min = min,
            max = max,
            options = options,
            addMode = addMode,
            extension = extension,
        )
    }

    private fun toBackupReminder(r: ReminderEntity, formIds: Set<String>, usedNames: MutableList<String>): BackupReminder? {
        val times = ReminderCodec.decodeTimes(r.timesJson)
            .filter { isValidHhMm(it) }
            .distinct()
            .take(6)
        val weekdays = ReminderCodec.decodeWeekdays(r.weekdaysJson)
            .filter { it in 1..7 }
            .distinct()
            .take(7)
        if (times.isEmpty() || weekdays.isEmpty()) return null
        val name = uniqueName(exportSafeName(r.name, NAME_FALLBACK_REMINDER), usedNames, 20)
        val formId = r.formId?.takeIf { it in formIds }
        return BackupReminder(
            id = r.id,
            name = name,
            formId = formId,
            times = times,
            weekdays = weekdays,
            enabled = r.enabled,
            createdAt = r.createdAt,
            updatedAt = safeUpdated(r.createdAt, r.updatedAt),
        )
    }

    // ------------------------------------------------------------ import: full replace

    /**
     * 完整备份 → 覆盖写回的实体快照：
     * 保留所有 ID 与表单/记录/提醒时间戳；类型库按数组顺序；项目/选项/字典条目按数组顺序；
     * 扩展项目快照（typeId/typeName/typeVersion/variableRows/fields/addMode）写入 `extension_json`，
     * 项目字典条目写入 `project_items`；记录按原值（含仅本次/扩展行）编码。
     * 项目/选项/字典条目/药品/组合/组合项时间戳沿用所属表单时间戳（与 v1 一致）。
     */
    fun buildReplaceSnapshot(data: BackupData): StoreSnapshot {
        val forms = ArrayList<FormEntity>()
        val keys = ArrayList<KeyEntity>()
        val options = ArrayList<OptionEntity>()
        val projectItems = ArrayList<ProjectItemEntity>()
        val extensionTypes = ArrayList<ExtensionTypeEntity>()
        val drugs = ArrayList<DrugEntity>()
        val combos = ArrayList<DrugComboEntity>()
        val comboItems = ArrayList<DrugComboItemEntity>()
        val records = ArrayList<RecordEntity>()
        val reminders = ArrayList<ReminderEntity>()

        for (t in data.extensionTypes) {
            extensionTypes.add(
                ExtensionTypeEntity(
                    id = t.id,
                    name = t.name,
                    version = t.version,
                    variableRows = t.variableRows,
                    fieldsJson = ExtensionCodec.encodeFields(t.fields),
                    createdAt = t.createdAt,
                    updatedAt = t.updatedAt,
                ),
            )
        }

        data.forms.forEachIndexed { formIndex, f ->
            forms.add(
                FormEntity(
                    id = f.id,
                    name = f.name,
                    icon = f.icon,
                    presetType = f.presetType,
                    timeKeyId = f.timeKeyId,
                    position = formIndex,
                    createdAt = f.createdAt,
                    updatedAt = f.updatedAt,
                ),
            )
            f.keys.forEachIndexed { keyIndex, k ->
                val ext = k.extension
                val effectiveAddMode = effectiveAddModeFor(k)
                val snapshot = ext?.let { e ->
                    ExtensionSnapshot(
                        typeId = e.typeId,
                        typeName = e.typeName,
                        typeVersion = e.typeVersion,
                        variableRows = e.variableRows,
                        fields = e.fields,
                        addMode = if (e.hasDictionary) (e.addMode ?: "save") else null,
                    )
                }
                keys.add(
                    KeyEntity(
                        id = k.id,
                        formId = f.id,
                        name = k.name,
                        type = k.type,
                        unit = k.unit,
                        hint = k.hint,
                        required = k.required,
                        multiline = k.multiline,
                        minValue = k.min,
                        maxValue = k.max,
                        addMode = effectiveAddMode,
                        extensionJson = snapshot?.let { ExtensionCodec.encodeSnapshotForDb(it, effectiveAddMode) },
                        position = keyIndex,
                        createdAt = f.createdAt,
                        updatedAt = f.updatedAt,
                    ),
                )
                k.options.forEachIndexed { optionIndex, o ->
                    options.add(
                        OptionEntity(
                            id = o.id,
                            keyId = k.id,
                            label = o.label,
                            disabled = o.disabled,
                            position = optionIndex,
                        ),
                    )
                }
                if (ext != null) {
                    ext.items.forEachIndexed { itemIndex, item ->
                        projectItems.add(
                            ProjectItemEntity(
                                id = item.id,
                                projectId = k.id,
                                name = item.name,
                                disabled = item.disabled,
                                position = itemIndex,
                            ),
                        )
                    }
                }
            }
            f.drugs.forEachIndexed { drugIndex, d ->
                drugs.add(
                    DrugEntity(
                        id = d.id,
                        formId = f.id,
                        name = d.name,
                        unit = d.unit,
                        defaultQuantity = d.defaultQuantity,
                        disabled = d.disabled,
                        position = drugIndex,
                    ),
                )
            }
            f.combos.forEachIndexed { comboIndex, c ->
                combos.add(DrugComboEntity(id = c.id, formId = f.id, name = c.name, position = comboIndex))
                c.items.forEachIndexed { itemIndex, item ->
                    comboItems.add(
                        DrugComboItemEntity(
                            id = UUID.randomUUID().toString(),
                            comboId = c.id,
                            drugId = item.drugId,
                            quantity = item.quantity,
                            position = itemIndex,
                        ),
                    )
                }
            }
        }
        for (r in data.records) {
            records.add(
                RecordEntity(
                    id = r.id,
                    formId = r.formId,
                    valuesJson = RecordValues.encode(r.values),
                    createdAt = r.createdAt,
                    updatedAt = r.updatedAt,
                ),
            )
        }
        for (r in data.reminders) {
            reminders.add(
                ReminderEntity(
                    id = r.id,
                    name = r.name,
                    formId = r.formId,
                    timesJson = ReminderCodec.encodeTimes(r.times),
                    weekdaysJson = ReminderCodec.encodeWeekdays(r.weekdays),
                    enabled = r.enabled,
                    createdAt = r.createdAt,
                    updatedAt = r.updatedAt,
                ),
            )
        }
        return StoreSnapshot(
            forms = forms,
            keys = keys,
            options = options,
            projectItems = projectItems,
            extensionTypes = extensionTypes,
            drugs = drugs,
            combos = combos,
            comboItems = comboItems,
            records = records,
            reminders = reminders,
        )
    }

    // ------------------------------------------------------------ import: single form

    /** 单表单导入时某扩展项目的 ID 重映射计划（旧 ID → 新 ID；字段/子选项/条目仅在本项目内有效）。 */
    private class ExtensionRemap(
        val snapshot: ExtensionSnapshot,
        val fieldIdMap: Map<String, String>,
        val childOptionIdMap: Map<String, Map<String, String>>,
        val itemIdMap: Map<String, String>,
    )

    /**
     * 单表单导入：为表单/项目/顶层选项/项目字典条目/记录/药品/组合/组合项生成新 UUID；
     * 扩展快照的字段 ID、子选项 ID、字典条目 ID 重新生成并同步重写记录值引用；
     * `typeId/typeName/typeVersion` 原样保留；保留表单与记录的原时间戳；`presetType` 按冲突结果置空或保留；
     * 追加到 `position` 末尾；不写入任何类型库记录。
     */
    fun buildSingleImport(
        form: BackupForm,
        records: List<BackupRecord>,
        finalName: String,
        clearPreset: Boolean,
        position: Int,
    ): SingleImportPlan {
        val formId = UUID.randomUUID().toString()
        val keyIdMap = LinkedHashMap<String, String>()
        val optionIdMap = LinkedHashMap<String, String>()
        val drugIdMap = LinkedHashMap<String, String>()
        val extensionRemaps = HashMap<String, ExtensionRemap>()

        for (key in form.keys) {
            keyIdMap[key.id] = UUID.randomUUID().toString()
            if (key.type == KeyTypes.EXTENSION) {
                val ext = key.extension ?: continue
                val fieldIdMap = LinkedHashMap<String, String>()
                val childOptionIdMap = HashMap<String, Map<String, String>>()
                val newFields = ext.fields.map { field ->
                    val newFieldId = UUID.randomUUID().toString()
                    fieldIdMap[field.id] = newFieldId
                    val oldOptions = field.options
                    if (oldOptions != null) {
                        val optMap = LinkedHashMap<String, String>()
                        val newOptions = oldOptions.map { opt ->
                            val newOptId = UUID.randomUUID().toString()
                            optMap[opt.id] = newOptId
                            ExtensionOption(id = newOptId, label = opt.label)
                        }
                        if (optMap.isNotEmpty()) childOptionIdMap[field.id] = optMap
                        field.copy(id = newFieldId, options = newOptions)
                    } else {
                        field.copy(id = newFieldId)
                    }
                }
                val itemIdMap = LinkedHashMap<String, String>()
                val newItems = ext.items.map { item ->
                    val newItemId = UUID.randomUUID().toString()
                    itemIdMap[item.id] = newItemId
                    ExtensionItem(id = newItemId, name = item.name, disabled = item.disabled)
                }
                val hasDict = newFields.any { it.kind == ExtensionKinds.DICTIONARY }
                val snapshot = ExtensionSnapshot(
                    typeId = ext.typeId,
                    typeName = ext.typeName,
                    typeVersion = ext.typeVersion,
                    variableRows = ext.variableRows,
                    fields = newFields,
                    addMode = if (hasDict) (ext.addMode ?: "save") else null,
                )
                extensionRemaps[key.id] = ExtensionRemap(snapshot, fieldIdMap, childOptionIdMap, itemIdMap)
            } else {
                for (option in key.options) optionIdMap[option.id] = UUID.randomUUID().toString()
            }
        }
        for (drug in form.drugs) drugIdMap[drug.id] = UUID.randomUUID().toString()

        val formEntity = FormEntity(
            id = formId,
            name = finalName,
            icon = form.icon,
            presetType = if (clearPreset) null else form.presetType,
            timeKeyId = form.timeKeyId?.let { keyIdMap[it] },
            position = position,
            createdAt = form.createdAt,
            updatedAt = form.updatedAt,
        )

        val keyEntities = ArrayList<KeyEntity>()
        val optionEntities = ArrayList<OptionEntity>()
        val projectItemEntities = ArrayList<ProjectItemEntity>()
        form.keys.forEachIndexed { keyIndex, key ->
            val newKeyId = keyIdMap.getValue(key.id)
            val remap = extensionRemaps[key.id]
            val effectiveAddMode = when {
                key.type == KeyTypes.EXTENSION -> {
                    if (remap?.snapshot?.hasDictionary == true) remap.snapshot.addMode ?: "save" else "save"
                }
                key.type == KeyTypes.SINGLE_SELECT || key.type == KeyTypes.MULTI_SELECT ->
                    key.addMode?.takeIf { it in ExtensionLimits.ADD_MODES } ?: "save"
                else -> "save"
            }
            keyEntities.add(
                KeyEntity(
                    id = newKeyId,
                    formId = formId,
                    name = key.name,
                    type = key.type,
                    unit = key.unit,
                    hint = key.hint,
                    required = key.required,
                    multiline = key.multiline,
                    minValue = key.min,
                    maxValue = key.max,
                    addMode = effectiveAddMode,
                    extensionJson = remap?.snapshot?.let { ExtensionCodec.encodeSnapshotForDb(it, effectiveAddMode) },
                    position = keyIndex,
                    createdAt = form.createdAt,
                    updatedAt = form.updatedAt,
                ),
            )
            key.options.forEachIndexed { optionIndex, option ->
                optionEntities.add(
                    OptionEntity(
                        id = optionIdMap.getValue(option.id),
                        keyId = newKeyId,
                        label = option.label,
                        disabled = option.disabled,
                        position = optionIndex,
                    ),
                )
            }
            val ext = key.extension
            if (remap != null && ext != null) {
                ext.items.forEachIndexed { itemIndex, item ->
                    projectItemEntities.add(
                        ProjectItemEntity(
                            id = remap.itemIdMap.getValue(item.id),
                            projectId = newKeyId,
                            name = item.name,
                            disabled = item.disabled,
                            position = itemIndex,
                        ),
                    )
                }
            }
        }

        val drugEntities = form.drugs.mapIndexed { drugIndex, drug ->
            DrugEntity(
                id = drugIdMap.getValue(drug.id),
                formId = formId,
                name = drug.name,
                unit = drug.unit,
                defaultQuantity = drug.defaultQuantity,
                disabled = drug.disabled,
                position = drugIndex,
            )
        }

        val comboEntities = ArrayList<DrugComboEntity>()
        val comboItemEntities = ArrayList<DrugComboItemEntity>()
        form.combos.forEachIndexed { comboIndex, combo ->
            val newComboId = UUID.randomUUID().toString()
            comboEntities.add(DrugComboEntity(id = newComboId, formId = formId, name = combo.name, position = comboIndex))
            combo.items.forEachIndexed { itemIndex, item ->
                val newDrugId = drugIdMap[item.drugId] ?: return@forEachIndexed
                comboItemEntities.add(
                    DrugComboItemEntity(
                        id = UUID.randomUUID().toString(),
                        comboId = newComboId,
                        drugId = newDrugId,
                        quantity = item.quantity,
                        position = itemIndex,
                    ),
                )
            }
        }

        val recordEntities = records.map { record ->
            val mappedValues = LinkedHashMap<String, FieldValue>()
            for (key in form.keys) {
                val value = record.values[key.id] ?: continue
                val newKeyId = keyIdMap[key.id] ?: continue
                val mapped: FieldValue? = when (value) {
                    is FieldValue.Num -> value
                    is FieldValue.Text -> value
                    is FieldValue.DateTime -> value
                    is FieldValue.Single -> if (value.isTemp) {
                        value
                    } else {
                        optionIdMap[value.optionId]?.let { FieldValue.Single(it) }
                    }
                    is FieldValue.Multi -> {
                        val ids = value.optionIds.mapNotNull { optionIdMap[it] }
                        if (ids.isEmpty() && value.tempLabels.isEmpty()) null else FieldValue.Multi(ids, value.tempLabels)
                    }
                    is FieldValue.Drugs -> {
                        val items = value.items.mapNotNull { item ->
                            val newDrugId = drugIdMap[item.drugId] ?: return@mapNotNull null
                            DrugItemValue(drugId = newDrugId, quantity = item.quantity)
                        }
                        if (items.isEmpty()) null else FieldValue.Drugs(items)
                    }
                    is FieldValue.Extension -> {
                        val remap = extensionRemaps[key.id]
                        if (remap == null) null else remapExtensionValue(value, remap)
                    }
                }
                if (mapped != null) mappedValues[newKeyId] = mapped
            }
            RecordEntity(
                id = UUID.randomUUID().toString(),
                formId = formId,
                valuesJson = RecordValues.encode(mappedValues),
                createdAt = record.createdAt,
                updatedAt = record.updatedAt,
            )
        }

        val snapshot = StoreSnapshot(
            forms = listOf(formEntity),
            keys = keyEntities,
            options = optionEntities,
            projectItems = projectItemEntities,
            extensionTypes = emptyList(),
            drugs = drugEntities,
            combos = comboEntities,
            comboItems = comboItemEntities,
            records = recordEntities,
            reminders = emptyList(),
        )
        return SingleImportPlan(formId = formId, snapshot = snapshot)
    }

    /** 单表单导入：重写扩展行中的项目/字段/子选项/条目引用；临时 `itemName` 原样保留。 */
    private fun remapExtensionValue(value: FieldValue.Extension, remap: ExtensionRemap): FieldValue.Extension? {
        val newFieldById = remap.snapshot.fields.associateBy { it.id }
        val rows = ArrayList<ExtensionRowValue>()
        for (row in value.rows) {
            val newItemId = row.itemId?.let { remap.itemIdMap[it] }
            val itemName = if (newItemId == null && remap.snapshot.hasDictionary) row.itemName else null
            val values = LinkedHashMap<String, FieldValue>()
            for ((oldFieldId, fieldValue) in row.values) {
                val newFieldId = remap.fieldIdMap[oldFieldId] ?: continue
                val newField = newFieldById[newFieldId] ?: continue
                val mapped: FieldValue? = when (fieldValue) {
                    is FieldValue.Num -> fieldValue
                    is FieldValue.Text -> fieldValue
                    is FieldValue.DateTime -> fieldValue
                    is FieldValue.Single -> {
                        if (fieldValue.isTemp) {
                            null
                        } else {
                            val optMap = remap.childOptionIdMap[oldFieldId]
                            optMap?.get(fieldValue.optionId)?.let { FieldValue.Single(it) }
                        }
                    }
                    is FieldValue.Multi -> {
                        val optMap = remap.childOptionIdMap[oldFieldId].orEmpty()
                        val ids = fieldValue.optionIds.mapNotNull { optMap[it] }
                        if (ids.isEmpty()) null else FieldValue.Multi(ids, emptyList())
                    }
                    is FieldValue.Drugs -> null
                    is FieldValue.Extension -> null
                }
                if (mapped != null) values[newFieldId] = mapped
            }
            if (newItemId == null && itemName == null && values.isEmpty()) continue
            rows.add(ExtensionRowValue(itemId = newItemId, itemName = itemName, values = values))
        }
        if (rows.isEmpty()) return null
        return FieldValue.Extension(rows)
    }

    // ------------------------------------------------------------ shared

    /** 扩展项目写入 KeyEntity.add_mode 的有效值：有字典字段取快照 addMode（缺省 save）；无字典字段固定 save。 */
    private fun effectiveAddModeFor(key: BackupKey): String {
        if (key.type == KeyTypes.EXTENSION) {
            val ext = key.extension ?: return "save"
            return if (ext.hasDictionary) (ext.addMode?.takeIf { it in ExtensionLimits.ADD_MODES } ?: "save") else "save"
        }
        if (key.type == KeyTypes.SINGLE_SELECT || key.type == KeyTypes.MULTI_SELECT) {
            return key.addMode?.takeIf { it in ExtensionLimits.ADD_MODES } ?: "save"
        }
        return "save"
    }

    /** 在已用名称列表中生成唯一名称（`原名称 2`、`原名称 3`…，截断至 [maxLen]）。 */
    private fun uniqueName(baseRaw: String, used: MutableList<String>, maxLen: Int): String {
        val base = baseRaw.trim().ifBlank { "项" }.take(maxLen)
        val taken = used.map { it.trim().lowercase() }.toSet()
        if (base.lowercase() !in taken) {
            used.add(base)
            return base
        }
        var n = 2
        while (true) {
            val suffix = " $n"
            val cut = base.take((maxLen - suffix.length).coerceAtLeast(1))
            val candidate = (cut + suffix).take(maxLen)
            if (candidate.lowercase() !in taken) {
                used.add(candidate)
                return candidate
            }
            n++
        }
    }

    private fun isValidHhMm(value: String): Boolean {
        if (value.length != 5) return false
        val h = value.substring(0, 2).toIntOrNull() ?: return false
        val m = value.substring(3, 5).toIntOrNull() ?: return false
        if (value[2] != ':') return false
        if (value[0] !in '0'..'9' || value[1] !in '0'..'9' || value[3] !in '0'..'9' || value[4] !in '0'..'9') return false
        return h in 0..23 && m in 0..59
    }
}
