package com.healthmanager.app.data

import androidx.room.withTransaction
import com.healthmanager.app.data.db.AppDatabase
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
import com.healthmanager.app.domain.ExtensionField
import com.healthmanager.app.domain.ExtensionKinds
import com.healthmanager.app.domain.ExtensionLimits
import com.healthmanager.app.domain.ExtensionLogic
import com.healthmanager.app.domain.ExtensionProjectConfig
import com.healthmanager.app.domain.ExtensionSnapshot
import com.healthmanager.app.domain.ExtensionTypeDefinition
import com.healthmanager.app.domain.ExtensionTypeUsage
import com.healthmanager.app.domain.ExtensionUpgradeInfo
import com.healthmanager.app.domain.FieldRules
import com.healthmanager.app.domain.FieldValue
import com.healthmanager.app.domain.FormIcons
import com.healthmanager.app.domain.KeyTypes
import com.healthmanager.app.domain.Naming
import com.healthmanager.app.domain.OptionDraft
import com.healthmanager.app.domain.OptionManagement
import com.healthmanager.app.domain.PresetTypes
import com.healthmanager.app.domain.RecordValues
import com.healthmanager.app.domain.TimeUtils
import com.healthmanager.app.reminder.ReminderTime
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.UUID

class HealthException(message: String) : Exception(message)

data class RestorePresetResult(
    val created: List<String>,
    val skipped: List<Pair<String, String>>,
)

data class KeyDeleteInfo(
    val keyName: String,
    val recordCount: Int,
    val isTimeKey: Boolean,
    val isDrugKey: Boolean,
    val drugCount: Int = 0,
    val comboCount: Int = 0,
    val itemCount: Int = 0,
    val extensionTypeName: String? = null,
    val extensionTypeId: String? = null,
)

data class DrugUsageSummary(
    val recordCount: Int,
    val comboCount: Int,
)

class HealthRepository(
    private val db: AppDatabase,
    private val preferences: AppPreferences,
) {
    private val formDao = db.formDao()
    private val keyDao = db.keyDao()
    private val optionDao = db.optionDao()
    private val projectItemDao = db.projectItemDao()
    private val extensionTypeDao = db.extensionTypeDao()
    private val drugDao = db.drugDao()
    private val comboDao = db.comboDao()
    private val recordDao = db.recordDao()
    private val reminderDao = db.reminderDao()

    val forms: Flow<List<FormEntity>> = formDao.observeAll()
    val reminders: Flow<List<ReminderEntity>> = reminderDao.observeAll()

    fun form(formId: String): Flow<FormEntity?> = formDao.observeById(formId)
    fun keys(formId: String): Flow<List<KeyEntity>> = keyDao.observeByForm(formId)
    fun options(formId: String): Flow<List<OptionEntity>> = optionDao.observeByForm(formId)
    fun projectItems(formId: String): Flow<List<ProjectItemEntity>> = projectItemDao.observeByForm(formId)
    fun extensionTypes(): Flow<List<ExtensionTypeEntity>> = extensionTypeDao.observeAll()
    fun drugs(formId: String): Flow<List<DrugEntity>> = drugDao.observeByForm(formId)
    fun combos(formId: String): Flow<List<DrugComboEntity>> = comboDao.observeByForm(formId)
    fun comboItems(formId: String): Flow<List<DrugComboItemEntity>> = comboDao.observeItemsByForm(formId)
    fun records(formId: String): Flow<List<RecordEntity>> = recordDao.observeByForm(formId)
    fun reminder(reminderId: String): Flow<ReminderEntity?> = reminderDao.observeById(reminderId)
    fun key(keyId: String): Flow<KeyEntity?> = keyDao.observeById(keyId)
    fun extensionType(typeId: String): Flow<ExtensionTypeEntity?> = extensionTypeDao.observeById(typeId)
    fun record(recordId: String): Flow<RecordEntity?> = recordDao.observeById(recordId)

    suspend fun getAllForms(): List<FormEntity> = formDao.getAll()
    suspend fun getForm(formId: String): FormEntity? = formDao.getById(formId)
    suspend fun getKeys(formId: String): List<KeyEntity> = keyDao.getByForm(formId)
    suspend fun getOptions(formId: String): List<OptionEntity> = optionDao.getByForm(formId)
    suspend fun getProjectItems(formId: String): List<ProjectItemEntity> = projectItemDao.getByForm(formId)
    suspend fun getItemsForProject(projectId: String): List<ProjectItemEntity> = projectItemDao.getByProject(projectId)
    suspend fun getExtensionTypes(): List<ExtensionTypeEntity> = extensionTypeDao.getAll()
    suspend fun getExtensionType(typeId: String): ExtensionTypeEntity? = extensionTypeDao.getById(typeId)
    suspend fun getDrugs(formId: String): List<DrugEntity> = drugDao.getByForm(formId)
    suspend fun getCombos(formId: String): List<DrugComboEntity> = comboDao.getByForm(formId)
    suspend fun getComboItems(formId: String): List<DrugComboItemEntity> = comboDao.getItemsByForm(formId)
    suspend fun getRecords(formId: String): List<RecordEntity> = recordDao.getByForm(formId)
    suspend fun getAllRecords(): List<RecordEntity> = recordDao.getAll()
    suspend fun getRecord(recordId: String): RecordEntity? = recordDao.getById(recordId)
    suspend fun getKey(keyId: String): KeyEntity? = keyDao.getById(keyId)
    suspend fun getDrug(drugId: String): DrugEntity? = drugDao.getById(drugId)
    suspend fun getCombo(comboId: String): DrugComboEntity? = comboDao.getById(comboId)
    suspend fun getComboItemsFor(comboId: String): List<DrugComboItemEntity> = comboDao.getItemsByCombo(comboId)
    suspend fun getReminder(reminderId: String): ReminderEntity? = reminderDao.getById(reminderId)
    suspend fun getAllReminders(): List<ReminderEntity> = reminderDao.getAll()

    private fun validateName(raw: String, existing: List<String>, label: String, max: Int = 20) {
        val error = FieldRules.validateUniqueName(raw, existing, max, label)
        if (error != null) throw HealthException(error)
    }

    private fun validateHint(hint: String?) {
        if (hint == null) return
        if (hint.length > 40) throw HealthException("填写提示最多 40 个字符")
        if (Naming.hasControlChars(hint) || hint.contains('\n') || hint.contains('\r')) {
            throw HealthException("填写提示不能包含换行或控制字符")
        }
    }

    // ---------------------------------------------------------------------
    // Presets & forms
    // ---------------------------------------------------------------------

    suspend fun seedPresetsIfNeeded() {
        if (preferences.isPresetSeeded()) return
        db.withTransaction {
            if (formDao.count() == 0) {
                val now = TimeUtils.nowMs()
                createPresetInternal(PresetTypes.BLOOD_PRESSURE, 0, now)
                createPresetInternal(PresetTypes.MEDICATION, 1, now)
            }
        }
        preferences.setPresetSeeded(true)
    }

    suspend fun restorePresets(): RestorePresetResult {
        val created = mutableListOf<String>()
        val skipped = mutableListOf<Pair<String, String>>()
        db.withTransaction {
            var pos = formDao.maxPosition()
            val existing = formDao.getAll()
            val now = TimeUtils.nowMs()
            listOf(
                PresetTypes.BLOOD_PRESSURE to "血压记录",
                PresetTypes.MEDICATION to "用药记录",
            ).forEach { (type, name) ->
                when {
                    existing.any { it.presetType == type } ->
                        skipped.add(name to "已存在预置模板")
                    existing.any { it.name.trim().lowercase() == name.lowercase() } ->
                        skipped.add(name to "已有同名表单")
                    else -> {
                        pos += 1
                        createPresetInternal(type, pos, now)
                        created.add(name)
                    }
                }
            }
            if (created.isNotEmpty()) preferences.setPresetSeeded(true)
        }
        return RestorePresetResult(created, skipped)
    }

    private suspend fun createPresetInternal(type: String, position: Int, now: Long): String {
        val formId = UUID.randomUUID().toString()
        val isBp = type == PresetTypes.BLOOD_PRESSURE
        val name = if (isBp) "血压记录" else "用药记录"
        val icon = if (isBp) "heart" else "pill"
        val timeKeyId = UUID.randomUUID().toString()
        formDao.insert(FormEntity(formId, name, icon, type, timeKeyId, position, now, now))
        val keys = mutableListOf<KeyEntity>()
        if (isBp) {
            keys.add(
                KeyEntity(
                    id = timeKeyId, formId = formId, name = "测量时间", type = KeyTypes.DATETIME,
                    hint = "默认当前时间，可修改为过去时间", required = true, position = 0,
                    createdAt = now, updatedAt = now,
                )
            )
            keys.add(
                KeyEntity(
                    id = UUID.randomUUID().toString(), formId = formId, name = "高压值", type = KeyTypes.NUMBER,
                    unit = "mmHg", required = true, minValue = 50.0, maxValue = 300.0, position = 1,
                    createdAt = now, updatedAt = now,
                )
            )
            keys.add(
                KeyEntity(
                    id = UUID.randomUUID().toString(), formId = formId, name = "低压值", type = KeyTypes.NUMBER,
                    unit = "mmHg", required = true, minValue = 30.0, maxValue = 200.0, position = 2,
                    createdAt = now, updatedAt = now,
                )
            )
            keys.add(
                KeyEntity(
                    id = UUID.randomUUID().toString(), formId = formId, name = "心率", type = KeyTypes.NUMBER,
                    unit = "次/分", required = false, minValue = 30.0, maxValue = 250.0, position = 3,
                    createdAt = now, updatedAt = now,
                )
            )
            keys.add(
                KeyEntity(
                    id = UUID.randomUUID().toString(), formId = formId, name = "备注", type = KeyTypes.TEXT,
                    multiline = true, position = 4, createdAt = now, updatedAt = now,
                )
            )
        } else {
            keys.add(
                KeyEntity(
                    id = timeKeyId, formId = formId, name = "服药时间", type = KeyTypes.DATETIME,
                    hint = "默认当前时间，可修改为过去时间", required = true, position = 0,
                    createdAt = now, updatedAt = now,
                )
            )
            keys.add(
                KeyEntity(
                    id = UUID.randomUUID().toString(), formId = formId, name = "药品明细", type = KeyTypes.DRUG_ITEMS,
                    hint = "从药品字典选药，或使用快捷组合；一次服药可添加多种药品", required = true, position = 1,
                    createdAt = now, updatedAt = now,
                )
            )
            keys.add(
                KeyEntity(
                    id = UUID.randomUUID().toString(), formId = formId, name = "备注", type = KeyTypes.TEXT,
                    multiline = true, position = 2, createdAt = now, updatedAt = now,
                )
            )
        }
        keyDao.insertAll(keys)
        return formId
    }

    suspend fun createForm(name: String, icon: String): String {
        validateName(name, formDao.getAll().map { it.name }, "表单")
        if (icon !in FormIcons.ALL) throw HealthException("请选择表单图标")
        val id = UUID.randomUUID().toString()
        val now = TimeUtils.nowMs()
        db.withTransaction {
            formDao.insert(FormEntity(id, name.trim(), icon, null, null, formDao.maxPosition() + 1, now, now))
        }
        return id
    }

    suspend fun updateForm(formId: String, name: String, icon: String, timeKeyId: String?) {
        val form = formDao.getById(formId) ?: throw HealthException("表单不存在")
        validateName(name, formDao.getAll().filter { it.id != formId }.map { it.name }, "表单")
        if (icon !in FormIcons.ALL) throw HealthException("请选择表单图标")
        val keys = keyDao.getByForm(formId)
        val newTimeKey = timeKeyId?.let { id ->
            keys.firstOrNull { it.id == id && it.type == KeyTypes.DATETIME }
                ?: throw HealthException("记录时间项目必须是本表单的日期时间项目")
        }
        val now = TimeUtils.nowMs()
        db.withTransaction {
            val oldTimeKeyId = form.timeKeyId
            if (oldTimeKeyId != null && oldTimeKeyId != newTimeKey?.id) {
                keys.firstOrNull { it.id == oldTimeKeyId }?.let { old ->
                    keyDao.update(old.copy(required = false, updatedAt = now))
                }
            }
            if (newTimeKey != null) {
                if (!newTimeKey.required) keyDao.update(newTimeKey.copy(required = true, updatedAt = now))
            }
            formDao.update(
                form.copy(
                    name = name.trim(),
                    icon = icon,
                    timeKeyId = newTimeKey?.id,
                    updatedAt = now,
                )
            )
        }
    }

    suspend fun deleteForm(formId: String) {
        db.withTransaction {
            reminderDao.clearFormReference(formId)
            formDao.deleteById(formId)
        }
    }

    suspend fun formDeletionStats(formId: String): Pair<Int, Int> {
        val recordCount = recordDao.getByForm(formId).size
        return recordCount to keyDao.getByForm(formId).size
    }

    // ---------------------------------------------------------------------
    // Keys & options
    // ---------------------------------------------------------------------

    private fun validateKeyDraft(
        formId: String,
        keyId: String?,
        name: String,
        type: String,
        unit: String?,
        hint: String?,
        multiline: Boolean,
        minValue: Double?,
        maxValue: Double?,
        options: List<OptionEntity>,
        existingKeys: List<KeyEntity>,
        addMode: String,
    ) {
        if (type !in KeyTypes.BASE_AND_DRUG) throw HealthException("不支持的项目类型")
        val existing = existingKeys.firstOrNull { it.id == keyId }
        if (keyId != null && existing == null) throw HealthException("项目不存在")
        if (existing != null && existing.type != type) throw HealthException("项目类型创建后不可修改")
        validateName(name, existingKeys.filter { it.id != keyId }.map { it.name }, "项目")
        validateHint(hint)
        if (!ExtensionLogic.isValidAddMode(addMode)) throw HealthException("记录时新增设置不合法")
        if (type == KeyTypes.NUMBER) {
            if (!unit.isNullOrBlank() && unit.trim().length > 16) throw HealthException("单位最多 16 个字符")
            if (minValue != null && !FieldRules.inGlobalNumberRange(minValue)) throw HealthException("最小值超出范围")
            if (maxValue != null && !FieldRules.inGlobalNumberRange(maxValue)) throw HealthException("最大值超出范围")
            if (minValue != null && maxValue != null && minValue > maxValue) throw HealthException("最小值不能大于最大值")
            if (minValue != null && BigDecimal.valueOf(minValue).stripTrailingZeros().scale() > 2) {
                throw HealthException("最小值最多 2 位小数")
            }
            if (maxValue != null && BigDecimal.valueOf(maxValue).stripTrailingZeros().scale() > 2) {
                throw HealthException("最大值最多 2 位小数")
            }
        } else if (!unit.isNullOrBlank()) {
            // Unit only meaningful for number keys; ignore silently for others.
        }
        if (type == KeyTypes.SINGLE_SELECT || type == KeyTypes.MULTI_SELECT) {
            OptionManagement.optionCountError(options.size)?.let { throw HealthException(it) }
            val labels = options.map { it.label.trim() }
            if (labels.any { it.isEmpty() }) throw HealthException("请输入选项名称")
            if (labels.any { it.length > 20 }) throw HealthException("选项名称最多 20 个字符")
            if (labels.any { Naming.hasControlChars(it) || it.contains('\n') || it.contains('\r') }) {
                throw HealthException("选项名称不能包含换行或控制字符")
            }
            if (labels.map { it.lowercase() }.toSet().size != labels.size) throw HealthException("已有同名选项")
        }
        if (keyId == null && type == KeyTypes.DRUG_ITEMS && existingKeys.any { it.type == KeyTypes.DRUG_ITEMS }) {
            throw HealthException("每个表单最多一个药品明细项目")
        }
    }

    suspend fun saveKey(
        formId: String,
        keyId: String?,
        name: String,
        type: String,
        unit: String? = null,
        hint: String? = null,
        required: Boolean = false,
        multiline: Boolean = false,
        minValue: Double? = null,
        maxValue: Double? = null,
        options: List<OptionEntity> = emptyList(),
        addMode: String = "save",
    ): String = db.withTransaction {
        // L1：旧选项读取、传入选项 ID 校验、删除引用校验与写入全部放在同一事务内，
        // 避免校验与写入之间出现悬空引用或并发覆盖。
        val form = formDao.getById(formId) ?: throw HealthException("表单不存在")
        val existingKeys = keyDao.getByForm(formId)
        validateKeyDraft(formId, keyId, name, type, unit, hint, multiline, minValue, maxValue, options, existingKeys, addMode)

        val isSelect = type == KeyTypes.SINGLE_SELECT || type == KeyTypes.MULTI_SELECT
        val previousOptions = if (keyId != null && isSelect) optionDao.getByKey(keyId) else emptyList()
        if (isSelect) {
            // 传入选项 ID 语义与 L4 统一：空串由仓库生成新 UUID；非空唯一；不得占用其他项目的选项 ID；
            // 仅空白 ID 只允许作为本项目旧 ID 保留（兼容旧数据/导入）。
            val otherKeyIds = optionDao.getAll()
                .filter { it.keyId != keyId }
                .map { it.id }
                .toSet()
            OptionManagement.validateOptionIds(
                requestedIds = options.map { it.id },
                previousIds = previousOptions.map { it.id }.toSet(),
                otherKeyIds = otherKeyIds,
            )?.let { throw HealthException(it) }
        }

        // 基础单/多选：删除选项前校验历史记录引用（PRD v1.3.1）。被引用的选项不可永久删除，
        // 只能停用；未使用的选项可随保存移除。UI 已在删除前提示，这里做最终一致性保护。
        if (keyId != null && isSelect) {
            val keptIds = options.map { it.id }.toSet()
            val removed = previousOptions.filter { it.id !in keptIds }
            if (removed.isNotEmpty()) {
                val records = recordDao.getByForm(formId)
                val usage = OptionManagement.countUsage(
                    valuesJsonList = records.map { it.valuesJson },
                    keyId = keyId,
                    keyType = type,
                )
                val blocked = removed.firstOrNull { (usage[it.id] ?: 0) > 0 }
                if (blocked != null) {
                    val blockedUsage = usage[blocked.id] ?: 0
                    throw HealthException(
                        OptionManagement.deleteBlockedMessage(blocked.label, blockedUsage)
                            ?: "该选项已被历史记录使用，不能删除；可改为停用",
                    )
                }
            }
        }

        val now = TimeUtils.nowMs()
        val existing = existingKeys.firstOrNull { it.id == keyId }
        val isNewFirstDatetime = keyId == null && type == KeyTypes.DATETIME &&
            existingKeys.none { it.type == KeyTypes.DATETIME }
        val isTimeKey = keyId != null && form.timeKeyId == keyId
        val effectiveRequired = when {
            isTimeKey -> true
            isNewFirstDatetime -> true
            type == KeyTypes.DATETIME && existing?.required == true && form.timeKeyId == keyId -> true
            else -> required
        }
        val newId = keyId ?: UUID.randomUUID().toString()
        val cleanUnit = unit?.trim()?.takeIf { it.isNotEmpty() }
        val cleanHint = hint?.trim()?.takeIf { it.isNotEmpty() }
        val cleanMin = if (type == KeyTypes.NUMBER) minValue else null
        val cleanMax = if (type == KeyTypes.NUMBER) maxValue else null
        val cleanMultiline = type == KeyTypes.TEXT && multiline
        val position = existing?.position ?: (keyDao.maxPosition(formId) + 1)
        val entity = KeyEntity(
            id = newId,
            formId = formId,
            name = name.trim(),
            type = type,
            unit = if (type == KeyTypes.NUMBER) cleanUnit else null,
            hint = cleanHint,
            required = effectiveRequired,
            multiline = cleanMultiline,
            minValue = cleanMin,
            maxValue = cleanMax,
            addMode = if (isSelect) addMode else "save",
            extensionJson = null,
            position = position,
            createdAt = existing?.createdAt ?: now,
            updatedAt = now,
        )
        keyDao.insert(entity)
        if (isSelect) {
            optionDao.deleteByKey(newId)
            val items = options.mapIndexed { index, option ->
                OptionEntity(
                    // L4：仅空字符串生成新 UUID；任意非空 ID（含空白-only 旧 ID、带空白 ID）原样保留。
                    id = option.id.ifEmpty { UUID.randomUUID().toString() },
                    keyId = newId,
                    label = option.label.trim(),
                    disabled = option.disabled,
                    position = index,
                )
            }
            if (items.isNotEmpty()) optionDao.insertAll(items)
        } else {
            optionDao.deleteByKey(newId)
        }
        if (isNewFirstDatetime) {
            formDao.update(form.copy(timeKeyId = newId, updatedAt = now))
        } else {
            formDao.update(form.copy(updatedAt = now))
        }
        newId
    }

    suspend fun moveKey(keyId: String, up: Boolean) {
        val key = keyDao.getById(keyId) ?: throw HealthException("项目不存在")
        val keys = keyDao.getByForm(key.formId).sortedBy { it.position }
        val index = keys.indexOfFirst { it.id == keyId }
        if (index < 0) return
        val swapIndex = if (up) index - 1 else index + 1
        if (swapIndex !in keys.indices) return
        val other = keys[swapIndex]
        db.withTransaction {
            keyDao.update(key.copy(position = other.position))
            keyDao.update(other.copy(position = key.position))
        }
    }

    /**
     * Quick-add an option from the record page（仅 addMode=save 路径）. Returns the new option ID.
     *
     * 项目读取、名称校验、重名/停用判定、200 上限检查与插入在同一事务内完成（M1/L9），
     * 避免并发新增突破每项目 200 个选项的上限。
     */
    suspend fun addOption(keyId: String, label: String): String = db.withTransaction {
        val key = keyDao.getById(keyId) ?: throw HealthException("项目不存在")
        if (key.type != KeyTypes.SINGLE_SELECT && key.type != KeyTypes.MULTI_SELECT) {
            throw HealthException("该项目不支持选项")
        }
        if (key.addMode == "forbid") {
            throw HealthException("当前设置为不允许记录时新增；请先在项目编辑中添加")
        }
        if (key.addMode == "temp") {
            throw HealthException("当前设置为仅本次新增，不能保存到表单")
        }
        val clean = label.trim()
        // L9：先做名称基本校验，再区分「同名已停用」与「同名启用」，最后检查数量上限。
        OptionManagement.validateOptionName(label)?.let { throw HealthException(it) }
        val existing = optionDao.getByKey(keyId)
        OptionManagement.optionNameConflict(
            rawLabel = clean,
            existing = existing.map { OptionDraft(id = it.id, label = it.label, disabled = it.disabled) },
        )?.let { throw HealthException(it) }
        // 插入后数量不能超过上限：已有 200 个时再新增 1 个（=201）必须拒绝。
        OptionManagement.optionCountError(existing.size + 1)?.let { throw HealthException(it) }
        val id = UUID.randomUUID().toString()
        optionDao.insert(
            OptionEntity(
                id = id,
                keyId = keyId,
                label = clean,
                disabled = false,
                position = (existing.maxOfOrNull { it.position } ?: -1) + 1,
            )
        )
        id
    }

    suspend fun keyDeletionInfo(keyId: String): KeyDeleteInfo {
        val key = keyDao.getById(keyId) ?: throw HealthException("项目不存在")
        val form = formDao.getById(key.formId) ?: throw HealthException("表单不存在")
        val records = recordDao.getByForm(key.formId)
        val recordCount = records.count { recordsContainsKey(it, key.id) }
        val isDrug = key.type == KeyTypes.DRUG_ITEMS
        val snapshot = ExtensionLogic.snapshotOf(key)
        return KeyDeleteInfo(
            keyName = key.name,
            recordCount = recordCount,
            isTimeKey = form.timeKeyId == key.id,
            isDrugKey = isDrug,
            drugCount = if (isDrug) drugDao.getByForm(key.formId).size else 0,
            comboCount = if (isDrug) comboDao.getByForm(key.formId).size else 0,
            itemCount = if (key.type == KeyTypes.EXTENSION) projectItemDao.getByProject(key.id).size else 0,
            extensionTypeName = snapshot?.typeName,
            extensionTypeId = snapshot?.typeId,
        )
    }

    private fun recordsContainsKey(record: RecordEntity, keyId: String): Boolean =
        RecordValues.rawObject(record.valuesJson)?.containsKey(keyId) == true

    suspend fun deleteKey(keyId: String) {
        val key = keyDao.getById(keyId) ?: throw HealthException("项目不存在")
        val form = formDao.getById(key.formId) ?: throw HealthException("表单不存在")
        val keys = keyDao.getByForm(key.formId)
        val records = recordDao.getByForm(key.formId)
        val isTimeKey = form.timeKeyId == key.id
        if (!isTimeKey && records.isNotEmpty() && keys.none { it.id != key.id && it.id != form.timeKeyId }) {
            throw HealthException("至少保留一个非记录时间项目；请先添加新项目后再删除")
        }
        val now = TimeUtils.nowMs()
        db.withTransaction {
            if (key.type == KeyTypes.DRUG_ITEMS) {
                comboDao.deleteByForm(key.formId)
                drugDao.deleteByForm(key.formId)
            }
            records.forEach { record ->
                val raw = RecordValues.rawObject(record.valuesJson) ?: return@forEach
                if (!raw.containsKey(key.id)) return@forEach
                val mutable = raw.toMutableMap()
                mutable.remove(key.id)
                recordDao.update(record.copy(valuesJson = JsonObject(mutable).toString()))
            }
            keyDao.deleteById(key.id)
            formDao.update(
                form.copy(
                    timeKeyId = if (isTimeKey) null else form.timeKeyId,
                    updatedAt = now,
                )
            )
        }
    }

    // ---------------------------------------------------------------------
    // Extension type library & extension projects (PRD v1.3)
    // ---------------------------------------------------------------------

    private fun typeDefinition(entity: ExtensionTypeEntity): ExtensionTypeDefinition =
        ExtensionTypeDefinition(
            id = entity.id,
            name = entity.name,
            version = entity.version,
            variableRows = entity.variableRows,
            fields = ExtensionCodec.decodeFields(entity.fieldsJson),
            createdAt = entity.createdAt,
            updatedAt = entity.updatedAt,
        )

    private fun snapshotFor(key: KeyEntity): ExtensionSnapshot? = ExtensionLogic.snapshotOf(key)

    /**
     * 新建或更新扩展类型。内容有差异才生成新版本；不触碰已有项目快照。
     * 新字段/选项可带 ID；空 ID 由 [ExtensionLogic.normalizeFields] 补齐。
     */
    suspend fun saveExtensionType(
        typeId: String?,
        name: String,
        variableRows: Boolean,
        fields: List<ExtensionField>,
    ): ExtensionTypeEntity {
        val existing = typeId?.let { extensionTypeDao.getById(it) }
        if (typeId != null && existing == null) throw HealthException("扩展类型不存在")
        val all = extensionTypeDao.getAll()
        val nameError = ExtensionLogic.validateTypeName(
            name,
            existingNames = all.filter { it.id != typeId }.map { it.name },
            currentName = existing?.name,
        )
        if (nameError != null) throw HealthException(nameError)
        if (existing == null && all.size >= ExtensionLimits.MAX_TYPES) {
            throw HealthException("最多创建 ${ExtensionLimits.MAX_TYPES} 个扩展类型")
        }
        val normalized = ExtensionLogic.normalizeFields(fields)
        val fieldError = ExtensionLogic.validateFields(normalized)
        if (fieldError != null) throw HealthException(fieldError)
        val now = TimeUtils.nowMs()
        if (existing != null) {
            val oldDef = typeDefinition(existing)
            val candidate = oldDef.copy(
                name = name.trim(),
                variableRows = variableRows,
                fields = normalized,
                updatedAt = now,
            )
            if (ExtensionLogic.sameTypeContent(oldDef, candidate)) return existing
            val updated = existing.copy(
                name = candidate.name,
                version = existing.version + 1,
                variableRows = variableRows,
                fieldsJson = ExtensionCodec.encodeFields(normalized),
                updatedAt = now,
            )
            extensionTypeDao.insert(updated)
            return updated
        }
        val created = ExtensionTypeEntity(
            id = UUID.randomUUID().toString(),
            name = name.trim(),
            version = 1,
            variableRows = variableRows,
            fieldsJson = ExtensionCodec.encodeFields(normalized),
            createdAt = now,
            updatedAt = now,
        )
        extensionTypeDao.insert(created)
        return created
    }

    /** 使用数：按项目计数；M=旧版本项目数；R=可升级项目数；较新版本单列。 */
    suspend fun extensionTypeUsageMap(): Map<String, ExtensionTypeUsage> {
        val types = extensionTypeDao.getAll()
        if (types.isEmpty()) return emptyMap()
        val typeById = types.associateBy { it.id }
        val extensionKeys = keyDao.getAll().filter { it.type == KeyTypes.EXTENSION }
        val recordsByForm = if (extensionKeys.isEmpty()) emptyMap() else
            recordDao.getAll().groupBy { it.formId }
        val counts = types.associate { it.id to MutableUsage() }
        extensionKeys.forEach { key ->
            val snapshot = snapshotFor(key) ?: return@forEach
            val type = typeById[snapshot.typeId] ?: return@forEach
            val count = counts[type.id] ?: return@forEach
            count.projectCount++
            when {
                snapshot.typeVersion < type.version -> {
                    count.oldVersionCount++
                    if (countRecordValue(key, recordsByForm[key.formId].orEmpty()) == 0) {
                        count.upgradeableCount++
                    }
                }
                snapshot.typeVersion > type.version -> count.newerVersionCount++
            }
        }
        return counts.mapValues { (_, v) ->
            ExtensionTypeUsage(
                projectCount = v.projectCount,
                oldVersionCount = v.oldVersionCount,
                upgradeableCount = v.upgradeableCount,
                newerVersionCount = v.newerVersionCount,
            )
        }
    }

    private data class MutableUsage(
        var projectCount: Int = 0,
        var oldVersionCount: Int = 0,
        var upgradeableCount: Int = 0,
        var newerVersionCount: Int = 0,
    )

    suspend fun extensionTypeUsage(typeId: String): ExtensionTypeUsage =
        extensionTypeUsageMap()[typeId] ?: ExtensionTypeUsage()

    suspend fun deleteExtensionType(typeId: String) {
        val type = extensionTypeDao.getById(typeId) ?: throw HealthException("扩展类型不存在")
        val usage = extensionTypeUsage(typeId)
        if (usage.projectCount > 0) {
            throw HealthException("该类型已被 ${usage.projectCount} 个项目使用，无法删除；请先删除相关项目")
        }
        extensionTypeDao.deleteById(type.id)
    }

    /** 添加扩展项目：采用类型库当前最新版快照；项目字典初始为空。 */
    suspend fun addExtensionProject(
        formId: String,
        name: String,
        required: Boolean,
        hint: String?,
        typeId: String,
        addMode: String = "save",
    ): String {
        val form = formDao.getById(formId) ?: throw HealthException("表单不存在")
        val type = extensionTypeDao.getById(typeId) ?: throw HealthException("扩展类型不存在")
        val fields = ExtensionCodec.decodeFields(type.fieldsJson)
        val fieldError = ExtensionLogic.validateFields(fields)
        if (fieldError != null) throw HealthException("扩展类型配置异常：$fieldError")
        val keys = keyDao.getByForm(formId)
        validateName(name, keys.map { it.name }, "项目")
        validateHint(hint)
        if (!ExtensionLogic.isValidAddMode(addMode)) throw HealthException("记录时新增设置不合法")
        val hasDict = fields.any { it.kind == ExtensionKinds.DICTIONARY }
        if (hasDict && addMode !in ExtensionLimits.ADD_MODES) throw HealthException("记录时新增设置不合法")
        val effectiveAddMode = if (hasDict) addMode else "save"
        val snapshot = ExtensionSnapshot(
            typeId = type.id,
            typeName = type.name,
            typeVersion = type.version,
            variableRows = type.variableRows,
            fields = fields,
            addMode = if (hasDict) effectiveAddMode else null,
        )
        val now = TimeUtils.nowMs()
        val id = UUID.randomUUID().toString()
        db.withTransaction {
            keyDao.insert(
                KeyEntity(
                    id = id,
                    formId = formId,
                    name = name.trim(),
                    type = KeyTypes.EXTENSION,
                    unit = null,
                    hint = hint?.trim()?.takeIf { it.isNotEmpty() },
                    required = required,
                    multiline = false,
                    minValue = null,
                    maxValue = null,
                    addMode = effectiveAddMode,
                    extensionJson = ExtensionCodec.encodeSnapshotForDb(snapshot, effectiveAddMode),
                    position = keyDao.maxPosition(formId) + 1,
                    createdAt = now,
                    updatedAt = now,
                )
            )
            formDao.update(form.copy(updatedAt = now))
        }
        return id
    }

    /** 保存扩展项目的基本信息、记录时新增设置与项目字典条目（整表替换，仅由项目编辑调用）。 */
    suspend fun saveExtensionProject(
        keyId: String,
        name: String,
        required: Boolean,
        hint: String?,
        addMode: String,
        items: List<ProjectItemEntity>,
    ) {
        val key = keyDao.getById(keyId) ?: throw HealthException("项目不存在")
        if (key.type != KeyTypes.EXTENSION) throw HealthException("该项目不是扩展项目")
        val form = formDao.getById(key.formId) ?: throw HealthException("表单不存在")
        val snapshot = snapshotFor(key) ?: throw HealthException("扩展项目配置异常")
        val keys = keyDao.getByForm(key.formId)
        validateName(name, keys.filter { it.id != keyId }.map { it.name }, "项目")
        validateHint(hint)
        if (!ExtensionLogic.isValidAddMode(addMode)) throw HealthException("记录时新增设置不合法")
        val hasDict = snapshot.hasDictionary
        val effectiveAddMode = if (hasDict) addMode else "save"
        if (hasDict && effectiveAddMode !in ExtensionLimits.ADD_MODES) throw HealthException("记录时新增设置不合法")
        val cleanItems = items.mapIndexed { index, item ->
            item.copy(
                id = item.id.ifBlank { UUID.randomUUID().toString() },
                name = item.name.trim(),
                position = index,
            )
        }
        if (hasDict) {
            ExtensionLogic.validateItems(cleanItems)?.let { throw HealthException(it) }
        } else if (cleanItems.isNotEmpty()) {
            throw HealthException("该项目没有字典字段，不能包含字典条目")
        }
        val now = TimeUtils.nowMs()
        val newSnapshot = snapshot.copy(addMode = if (hasDict) effectiveAddMode else null)
        db.withTransaction {
            keyDao.update(
                key.copy(
                    name = name.trim(),
                    required = required,
                    hint = hint?.trim()?.takeIf { it.isNotEmpty() },
                    addMode = effectiveAddMode,
                    extensionJson = ExtensionCodec.encodeSnapshotForDb(newSnapshot, effectiveAddMode),
                    updatedAt = now,
                )
            )
            projectItemDao.deleteByProject(keyId)
            if (cleanItems.isNotEmpty()) projectItemDao.insertAll(cleanItems)
            formDao.update(form.copy(updatedAt = now))
        }
    }

    /** 记录页「保存到表单」新增条目：立即写入项目字典；返回新条目 ID。 */
    suspend fun addExtensionItem(projectId: String, rawName: String): String {
        val key = keyDao.getById(projectId) ?: throw HealthException("项目不存在")
        if (key.type != KeyTypes.EXTENSION) throw HealthException("该项目不是扩展项目")
        val snapshot = snapshotFor(key) ?: throw HealthException("扩展项目配置异常")
        if (!snapshot.hasDictionary) throw HealthException("该项目没有字典字段")
        when (key.addMode) {
            "forbid" -> throw HealthException("当前设置为不允许记录时新增；请先在项目编辑中添加")
            "temp" -> throw HealthException("当前设置为仅本次新增，不能保存到表单")
        }
        val existing = projectItemDao.getByProject(projectId)
        if (existing.size >= ExtensionLimits.MAX_ITEMS) {
            throw HealthException("最多添加 ${ExtensionLimits.MAX_ITEMS} 条")
        }
        val err = ExtensionLogic.validateItemName(rawName, existing)
        if (err != null) throw HealthException(err)
        val name = rawName.trim()
        val id = UUID.randomUUID().toString()
        val now = TimeUtils.nowMs()
        db.withTransaction {
            projectItemDao.insert(
                ProjectItemEntity(
                    id = id,
                    projectId = projectId,
                    name = name,
                    disabled = false,
                    position = (existing.maxOfOrNull { it.position } ?: -1) + 1,
                )
            )
            keyDao.update(key.copy(updatedAt = now))
        }
        return id
    }

    private fun countRecordValue(key: KeyEntity, records: List<RecordEntity>): Int =
        records.count { record ->
            val decoded = RecordValues.decode(record.valuesJson, listOf(key))[key.id]
            ExtensionLogic.hasExtensionValue(decoded)
        }

    suspend fun extensionUpgradeInfo(keyId: String): ExtensionUpgradeInfo {
        val key = keyDao.getById(keyId) ?: throw HealthException("项目不存在")
        if (key.type != KeyTypes.EXTENSION) throw HealthException("该项目不是扩展项目")
        val snapshot = snapshotFor(key) ?: throw HealthException("扩展项目配置异常")
        val type = extensionTypeDao.getById(snapshot.typeId)
        val records = recordDao.getByForm(key.formId)
        val valueCount = countRecordValue(key, records)
        val latest = type?.version
        val canUpgrade = type != null && latest != null && latest > snapshot.typeVersion && valueCount == 0
        val reason = when {
            type == null -> "来源类型未安装，仅按快照使用；如需新版本，请新建项目"
            latest != null && latest < snapshot.typeVersion ->
                "来源版本 v${snapshot.typeVersion} 高于本机类型库 v$latest，无法升级"
            valueCount > 0 ->
                "已有 $valueCount 条记录包含该项目的值，不能升级；可新建项目使用最新版 v${latest ?: snapshot.typeVersion}"
            latest != null && latest == snapshot.typeVersion -> null
            else -> null
        }
        return ExtensionUpgradeInfo(
            typeId = snapshot.typeId,
            typeName = snapshot.typeName,
            currentVersion = snapshot.typeVersion,
            latestVersion = latest,
            sourceInstalled = type != null,
            recordCount = records.size,
            recordValueCount = valueCount,
            canUpgrade = canUpgrade,
            reason = reason,
        )
    }

    /** 升级扩展项目到本机最新版；要求无记录值。返回升级后的快照。 */
    suspend fun upgradeExtensionProject(keyId: String): ExtensionSnapshot {
        val key = keyDao.getById(keyId) ?: throw HealthException("项目不存在")
        if (key.type != KeyTypes.EXTENSION) throw HealthException("该项目不是扩展项目")
        val info = extensionUpgradeInfo(keyId)
        if (!info.canUpgrade) throw HealthException(info.reason ?: "当前不可升级")
        val type = extensionTypeDao.getById(info.typeId) ?: throw HealthException("来源类型未安装")
        val oldSnapshot = snapshotFor(key) ?: throw HealthException("扩展项目配置异常")
        val newFields = ExtensionCodec.decodeFields(type.fieldsJson)
        val fieldError = ExtensionLogic.validateFields(newFields)
        if (fieldError != null) throw HealthException("扩展类型配置异常：$fieldError")
        val oldHasDict = oldSnapshot.hasDictionary
        val newHasDict = newFields.any { it.kind == ExtensionKinds.DICTIONARY }
        val existingItems = projectItemDao.getByProject(keyId)
        val effectiveAddMode = when {
            newHasDict && oldHasDict -> key.addMode
            newHasDict -> "save"
            else -> "save"
        }
        val newSnapshot = ExtensionSnapshot(
            typeId = type.id,
            typeName = type.name,
            typeVersion = type.version,
            variableRows = type.variableRows,
            fields = newFields,
            addMode = if (newHasDict) effectiveAddMode else null,
        )
        val now = TimeUtils.nowMs()
        db.withTransaction {
            if (!newHasDict) projectItemDao.deleteByProject(keyId)
            keyDao.update(
                key.copy(
                    addMode = effectiveAddMode,
                    extensionJson = ExtensionCodec.encodeSnapshotForDb(newSnapshot, effectiveAddMode),
                    updatedAt = now,
                )
            )
        }
        return newSnapshot
    }

    suspend fun extensionProjectConfig(keyId: String): ExtensionProjectConfig? {
        val key = keyDao.getById(keyId) ?: return null
        val snapshot = snapshotFor(key) ?: return null
        return ExtensionProjectConfig(snapshot, projectItemDao.getByProject(keyId))
    }

    /** 某字典条目被多少条记录使用（按记录计数，不按行）。 */
    suspend fun extensionItemUsage(keyId: String, itemId: String): Int {
        val key = keyDao.getById(keyId) ?: return 0
        if (key.type != KeyTypes.EXTENSION) return 0
        return recordDao.getByForm(key.formId).count { record ->
            val decoded = RecordValues.decode(record.valuesJson, listOf(key))[key.id]
            (decoded as? FieldValue.Extension)?.rows?.any { it.itemId == itemId } == true
        }
    }

    // ---------------------------------------------------------------------
    // Drugs & quick combos
    // ---------------------------------------------------------------------

    suspend fun saveDrug(
        formId: String,
        drugId: String?,
        name: String,
        unit: String,
        defaultQuantity: Double?,
    ): String {
        formDao.getById(formId) ?: throw HealthException("表单不存在")
        if (keyDao.getByForm(formId).none { it.type == KeyTypes.DRUG_ITEMS }) {
            throw HealthException("请先添加药品明细项目")
        }
        val existing = drugDao.getByForm(formId)
        validateName(name, existing.filter { it.id != drugId }.map { it.name }, "药品")
        if (drugId == null && existing.size >= 200) {
            throw HealthException("每个表单最多添加 200 种药品")
        }
        val cleanName = name.trim()
        val cleanUnit = unit.trim()
        if (cleanUnit.isEmpty()) throw HealthException("请输入单位（如片、粒、ml）")
        if (cleanUnit.length > 16) throw HealthException("单位最多 16 个字符")
        if (Naming.hasControlChars(cleanUnit) || cleanUnit.contains('\n') || cleanUnit.contains('\r')) {
            throw HealthException("单位不能包含换行或控制字符")
        }
        if (defaultQuantity != null) {
            if (!defaultQuantity.isFinite() || defaultQuantity < 0.01 || defaultQuantity > 9999.0) {
                throw HealthException("默认数量需在 0.01–9999 之间")
            }
            if (BigDecimal.valueOf(defaultQuantity).stripTrailingZeros().scale() > 2) {
                throw HealthException("默认数量最多 2 位小数")
            }
        }
        val existingDrug = existing.firstOrNull { it.id == drugId }
        val id = drugId ?: UUID.randomUUID().toString()
        val pos = existingDrug?.position ?: (drugDao.maxPosition(formId) + 1)
        drugDao.insert(
            DrugEntity(
                id = id,
                formId = formId,
                name = cleanName,
                unit = cleanUnit,
                defaultQuantity = defaultQuantity,
                disabled = existingDrug?.disabled ?: false,
                position = pos,
            )
        )
        return id
    }

    suspend fun setDrugDisabled(drugId: String, disabled: Boolean) {
        val drug = drugDao.getById(drugId) ?: throw HealthException("药品不存在")
        drugDao.update(drug.copy(disabled = disabled))
    }

    suspend fun getDrugUsage(formId: String, drugId: String): DrugUsageSummary {
        val records = recordDao.getByForm(formId)
        val key = keyDao.getByForm(formId).firstOrNull { it.type == KeyTypes.DRUG_ITEMS }
        val recordCount = if (key == null) 0 else records.count { record ->
            RecordValues.rawObject(record.valuesJson)
                ?.get(key.id)
                ?.toString()
                ?.contains("\"drugId\":\"$drugId\"") == true
        }
        val comboCount = comboDao.getItemsByForm(formId).count { it.drugId == drugId }
        return DrugUsageSummary(recordCount, comboCount)
    }

    suspend fun saveCombo(
        formId: String,
        comboId: String?,
        name: String,
        items: List<Pair<String, Double>>,
    ): String {
        formDao.getById(formId) ?: throw HealthException("表单不存在")
        if (keyDao.getByForm(formId).none { it.type == KeyTypes.DRUG_ITEMS }) {
            throw HealthException("请先添加药品明细项目")
        }
        val existingCombos = comboDao.getByForm(formId)
        validateName(name, existingCombos.filter { it.id != comboId }.map { it.name }, "快捷组合")
        if (items.isEmpty()) throw HealthException("请至少添加一种药品")
        if (items.size > 30) throw HealthException("组合最多 30 种药品")
        val drugById = drugDao.getByForm(formId).associateBy { it.id }
        val seen = mutableSetOf<String>()
        items.forEach { (drugId, quantity) ->
            if (!drugById.containsKey(drugId)) throw HealthException("组合中包含不存在的药品")
            if (!seen.add(drugId)) throw HealthException("同一组合内同一药品仅一行")
            if (!quantity.isFinite() || quantity < 0.01 || quantity > 9999.0) {
                throw HealthException("数量需在 0.01–9999 之间")
            }
            if (BigDecimal.valueOf(quantity).stripTrailingZeros().scale() > 2) {
                throw HealthException("数量最多 2 位小数")
            }
        }
        val existing = existingCombos.firstOrNull { it.id == comboId }
        if (existing == null && existingCombos.size >= 20) throw HealthException("最多添加 20 个快捷组合")
        val id = comboId ?: UUID.randomUUID().toString()
        val nowPos = existing?.position ?: (comboDao.maxPosition(formId) + 1)
        db.withTransaction {
            comboDao.insert(DrugComboEntity(id, formId, name.trim(), nowPos))
            comboDao.deleteItemsByCombo(id)
            val entities = items.mapIndexed { idx, (drugId, quantity) ->
                DrugComboItemEntity(
                    id = UUID.randomUUID().toString(),
                    comboId = id,
                    drugId = drugId,
                    quantity = quantity,
                    position = idx,
                )
            }
            if (entities.isNotEmpty()) comboDao.insertItems(entities)
        }
        return id
    }

    suspend fun deleteCombo(comboId: String) {
        db.withTransaction { comboDao.deleteById(comboId) }
    }

    // ---------------------------------------------------------------------
    // Records
    // ---------------------------------------------------------------------

    suspend fun saveRecord(
        formId: String,
        recordId: String?,
        values: Map<String, FieldValue>,
        now: Long = TimeUtils.nowMs(),
    ): String {
        formDao.getById(formId) ?: throw HealthException("表单不存在")
        val json = RecordValues.encode(values)
        return if (recordId == null) {
            val id = UUID.randomUUID().toString()
            recordDao.insert(RecordEntity(id, formId, json, now, now))
            id
        } else {
            val existing = recordDao.getById(recordId) ?: throw HealthException("记录不存在")
            recordDao.update(existing.copy(valuesJson = json, updatedAt = now))
            recordId
        }
    }

    suspend fun deleteRecord(recordId: String) {
        recordDao.deleteById(recordId)
    }

    // ---------------------------------------------------------------------
    // Reminders
    // ---------------------------------------------------------------------

    suspend fun saveReminder(
        reminderId: String?,
        name: String,
        formId: String?,
        times: List<String>,
        weekdays: Set<Int>,
        enabled: Boolean,
    ): String {
        val existing = reminderDao.getAll()
        validateName(name, existing.filter { it.id != reminderId }.map { it.name }, "提醒")
        val cleanTimes = times.map { it.trim() }.distinct()
        if (cleanTimes.isEmpty()) throw HealthException("至少保留一个提醒时间")
        if (cleanTimes.size > 6) throw HealthException("最多添加 6 个时间点")
        if (cleanTimes.any { !FieldRules.isValidTimeHHmm(it) }) throw HealthException("提醒时间格式应为 HH:mm")
        if (weekdays.isEmpty()) throw HealthException("请至少选择一天")
        if (weekdays.any { it !in 1..7 }) throw HealthException("重复星期不合法")
        if (formId != null && formDao.getById(formId) == null) throw HealthException("关联表单不存在")
        val old = reminderId?.let { reminderDao.getById(it) }
        val id = reminderId ?: UUID.randomUUID().toString()
        val now = TimeUtils.nowMs()
        reminderDao.insert(
            ReminderEntity(
                id = id,
                name = name.trim(),
                formId = formId,
                timesJson = ReminderTime.encodeTimes(cleanTimes),
                weekdaysJson = ReminderTime.encodeWeekdays(weekdays),
                enabled = enabled,
                createdAt = old?.createdAt ?: now,
                updatedAt = now,
            )
        )
        return id
    }

    suspend fun deleteReminder(reminderId: String) {
        reminderDao.deleteById(reminderId)
    }

    suspend fun setReminderEnabled(reminderId: String, enabled: Boolean) {
        val reminder = reminderDao.getById(reminderId) ?: return
        reminderDao.update(reminder.copy(enabled = enabled, updatedAt = TimeUtils.nowMs()))
    }

    suspend fun reminderUsageCount(formId: String): Int =
        reminderDao.getAll().count { it.formId == formId }
}
