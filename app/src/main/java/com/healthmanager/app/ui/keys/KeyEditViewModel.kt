package com.healthmanager.app.ui.keys

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.healthmanager.app.HealthApp
import com.healthmanager.app.data.HealthException
import com.healthmanager.app.data.KeyDeleteInfo
import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.data.db.OptionEntity
import com.healthmanager.app.data.db.RecordEntity
import com.healthmanager.app.domain.FieldRules
import com.healthmanager.app.domain.KeyTypes
import com.healthmanager.app.domain.Naming
import com.healthmanager.app.domain.OptionDraft
import com.healthmanager.app.domain.OptionManagement
import com.healthmanager.app.domain.RecordValues
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** One-shot events emitted by [KeyEditViewModel] and consumed by the screen. */
enum class KeyEditEvent { CLOSE }

/** Confirmation shown before saving when an existing unit or option name is changed. */
data class SaveConfirmState(
    val title: String,
    val message: String,
)

/** Confirmation shown before disabling an option, including how many records use it. */
data class OptionDisableConfirm(
    val optionId: String,
    val label: String,
    val usage: Int,
)

/** Confirmation shown before renaming an option that historical records reference. */
data class OptionRenameConfirm(
    val optionId: String,
    val oldLabel: String,
    val newLabel: String,
    val usage: Int,
)

/**
 * 删除选项确认（PRD v1.3.1）：
 * - usage == 0：可删除（保存项目后生效）；
 * - usage > 0：不可删除；若该选项仍启用，可在此直接改为停用。
 */
data class OptionDeleteConfirm(
    val optionId: String,
    val label: String,
    val usage: Int,
    val enabled: Boolean,
)

/**
 * Snapshot of the editable key configuration taken right after loading finishes.
 * The draft is dirty whenever the current fields/options differ from this snapshot
 * (used for the 「放弃未保存的内容？」 confirmation on back).
 */
private data class KeyEditSnapshot(
    val type: String,
    val name: String,
    val hint: String,
    val unit: String,
    val required: Boolean,
    val multiline: Boolean,
    val minText: String,
    val maxText: String,
    val options: List<OptionDraft>,
    val addMode: String,
)

data class KeyEditUiState(
    val loading: Boolean = true,
    val loadError: String? = null,
    val keyId: String? = null,
    val formName: String = "",
    val type: String = KeyTypes.NUMBER,
    val name: String = "",
    val hint: String = "",
    val unit: String = "",
    val required: Boolean = false,
    val multiline: Boolean = false,
    val minText: String = "",
    val maxText: String = "",
    val options: List<OptionDraft> = emptyList(),
    val addMode: String = ADD_MODE_SAVE,
    val formTimeKeyId: String? = null,
    val hasAnyDatetimeKey: Boolean = false,
    val otherDrugKeyExists: Boolean = false,
    val saving: Boolean = false,
    val deleting: Boolean = false,
    val typeError: String? = null,
    val nameError: String? = null,
    val hintError: String? = null,
    val unitError: String? = null,
    val minError: String? = null,
    val maxError: String? = null,
    val optionsError: String? = null,
    val saveConfirm: SaveConfirmState? = null,
    val deleteDialog: KeyDeleteInfo? = null,
    val optionDisableConfirm: OptionDisableConfirm? = null,
    val optionRenameConfirm: OptionRenameConfirm? = null,
    val optionDeleteConfirm: OptionDeleteConfirm? = null,
) {
    val isNew: Boolean get() = keyId == null

    /** Editing the form's current record-time key. */
    val isCurrentTimeKey: Boolean
        get() = keyId != null && formTimeKeyId == keyId && type == KeyTypes.DATETIME

    /** A brand-new datetime key whose form has no datetime key yet: repository makes it the time key. */
    val willBeFirstDatetime: Boolean
        get() = keyId == null && type == KeyTypes.DATETIME && !hasAnyDatetimeKey

    /** Record-time keys are required and the switch cannot be turned off. */
    val requiredLocked: Boolean get() = isCurrentTimeKey || willBeFirstDatetime

    val effectiveRequired: Boolean get() = required || requiredLocked

    /** Drug-detail type is unavailable once the form already has one. */
    val drugTypeBlocked: Boolean get() = otherDrugKeyExists
}

class KeyEditViewModel(
    application: Application,
    private val formId: String,
    private val keyId: String?,
    private val initialType: String? = null,
) : AndroidViewModel(application) {

    private val repository = HealthApp.instance.repository

    private val _uiState = MutableStateFlow(KeyEditUiState(keyId = keyId))
    val uiState: StateFlow<KeyEditUiState> = _uiState.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = _messages.receiveAsFlow()

    private val _events = Channel<KeyEditEvent>(Channel.BUFFERED)
    val events: Flow<KeyEditEvent> = _events.receiveAsFlow()

    // Snapshot data used for uniqueness and change confirmations.
    private var otherKeyNames: List<String> = emptyList()
    private var originalOptions: Map<String, String> = emptyMap()
    private var optionUsage: Map<String, Int> = emptyMap()
    private var keyUsageRecords: Int = 0
    private var originalUnit: String = ""
    private var initialSnapshot: KeyEditSnapshot? = null

    init {
        viewModelScope.launch { load() }
    }

    // ------------------------------------------------------------------
    // Loading
    // ------------------------------------------------------------------

    private suspend fun load() {
        try {
            val form = repository.getForm(formId)
            if (form == null) {
                _uiState.update { it.copy(loading = false, loadError = "表单不存在或已删除") }
                return
            }
            val keys = repository.getKeys(formId)
            if (keyId == null) {
                otherKeyNames = keys.map { it.name }
                originalOptions = emptyMap()
                optionUsage = emptyMap()
                keyUsageRecords = 0
                originalUnit = ""
                val otherDrugExists = keys.any { key -> key.type == KeyTypes.DRUG_ITEMS }
                val preferredType = initialType?.takeIf { it in KeyTypes.BASE_AND_DRUG } ?: KeyTypes.NUMBER
                val startType = if (preferredType == KeyTypes.DRUG_ITEMS && otherDrugExists) {
                    KeyTypes.NUMBER
                } else {
                    preferredType
                }
                _uiState.update {
                    it.copy(
                        loading = false,
                        formName = form.name,
                        keyId = null,
                        type = startType,
                        name = "",
                        hint = "",
                        unit = "",
                        required = false,
                        multiline = false,
                        minText = "",
                        maxText = "",
                        options = emptyList(),
                        addMode = ADD_MODE_SAVE,
                        formTimeKeyId = form.timeKeyId,
                        hasAnyDatetimeKey = keys.any { key -> key.type == KeyTypes.DATETIME },
                        otherDrugKeyExists = otherDrugExists,
                    )
                }
                initialSnapshot = snapshotOf(_uiState.value)
                return
            }
            val key = keys.firstOrNull { it.id == keyId }
            if (key == null) {
                _uiState.update { it.copy(loading = false, loadError = "项目不存在或已被删除") }
                return
            }
            val allOptions = repository.getOptions(formId)
            val keyOptions = allOptions.filter { it.keyId == key.id }.sortedBy { it.position }
            val records = repository.getRecords(formId)
            otherKeyNames = keys.filter { it.id != key.id }.map { it.name }
            originalOptions = keyOptions.associate { it.id to it.label }
            optionUsage = computeOptionUsage(records, key)
            keyUsageRecords = records.count { record ->
                RecordValues.rawObject(record.valuesJson)?.containsKey(key.id) == true
            }
            originalUnit = key.unit.orEmpty()
            val isSelectType = key.type == KeyTypes.SINGLE_SELECT || key.type == KeyTypes.MULTI_SELECT
            _uiState.update {
                it.copy(
                    loading = false,
                    formName = form.name,
                    keyId = key.id,
                    type = key.type,
                    name = key.name,
                    hint = key.hint.orEmpty(),
                    unit = key.unit.orEmpty(),
                    required = key.required,
                    multiline = key.multiline,
                    minText = key.minValue?.let { value -> FieldRules.formatNumber(value) }.orEmpty(),
                    maxText = key.maxValue?.let { value -> FieldRules.formatNumber(value) }.orEmpty(),
                    options = keyOptions.map { option ->
                        OptionDraft(id = option.id, label = option.label, disabled = option.disabled)
                    },
                    addMode = if (isSelectType) normalizeAddMode(key.addMode) else ADD_MODE_SAVE,
                    formTimeKeyId = form.timeKeyId,
                    hasAnyDatetimeKey = keys.any { item -> item.type == KeyTypes.DATETIME },
                    otherDrugKeyExists = keys.any { item ->
                        item.type == KeyTypes.DRUG_ITEMS && item.id != key.id
                    },
                )
            }
            initialSnapshot = snapshotOf(_uiState.value)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _uiState.update { it.copy(loading = false, loadError = messageFor(e, "加载失败，请重试")) }
        }
    }

    private fun snapshotOf(state: KeyEditUiState): KeyEditSnapshot = KeyEditSnapshot(
        type = state.type,
        name = state.name,
        hint = state.hint,
        unit = state.unit,
        required = state.required,
        multiline = state.multiline,
        minText = state.minText,
        maxText = state.maxText,
        options = state.options,
        addMode = state.addMode,
    )

    /**
     * True when any editable configuration (fields, type or the draft option list) differs
     * from the snapshot taken after loading. Option add/rename/disable/restore and numeric
     * text edits count as drafts even though they are only persisted by saveKey().
     */
    fun hasUnsavedChanges(): Boolean {
        val snapshot = initialSnapshot ?: return false
        return snapshot != snapshotOf(_uiState.value)
    }

    private fun computeOptionUsage(records: List<RecordEntity>, key: KeyEntity): Map<String, Int> {
        return OptionManagement.countUsage(
            valuesJsonList = records.map { it.valuesJson },
            keyId = key.id,
            keyType = key.type,
        )
    }

    // ------------------------------------------------------------------
    // Field edits
    // ------------------------------------------------------------------

    fun onNameChange(value: String) {
        _uiState.update { it.copy(name = value, nameError = null) }
    }

    fun onHintChange(value: String) {
        _uiState.update { it.copy(hint = value, hintError = null) }
    }

    fun onUnitChange(value: String) {
        _uiState.update { it.copy(unit = value, unitError = null) }
    }

    fun onMinChange(value: String) {
        _uiState.update { it.copy(minText = value, minError = null) }
    }

    fun onMaxChange(value: String) {
        _uiState.update { it.copy(maxText = value, maxError = null) }
    }

    fun onRequiredChange(checked: Boolean) {
        val state = _uiState.value
        if (state.requiredLocked || state.saving || state.deleting) return
        _uiState.update { it.copy(required = checked) }
    }

    fun onMultilineChange(checked: Boolean) {
        val state = _uiState.value
        if (state.saving || state.deleting) return
        _uiState.update { it.copy(multiline = checked) }
    }

    /** Record-time option add mode; only meaningful for single/multi select projects. */
    fun onAddModeChange(mode: String) {
        val state = _uiState.value
        if (state.saving || state.deleting) return
        if (state.type != KeyTypes.SINGLE_SELECT && state.type != KeyTypes.MULTI_SELECT) return
        if (mode !in ADD_MODE_OPTIONS.map { it.value }) return
        _uiState.update { it.copy(addMode = mode) }
    }

    /** Selecting a type is only possible while creating; editing keeps the original type readonly. */
    fun selectType(type: String) {
        val state = _uiState.value
        if (state.keyId != null || state.loading || state.saving || state.deleting) return
        if (type !in KeyTypes.BASE_AND_DRUG) return
        if (type == KeyTypes.DRUG_ITEMS && state.otherDrugKeyExists) {
            sendMessage("每个表单最多一个药品明细项目")
            return
        }
        if (type == state.type) return
        _uiState.update {
            it.copy(
                type = type,
                addMode = ADD_MODE_SAVE,
                typeError = null,
                unitError = null,
                minError = null,
                maxError = null,
                optionsError = null,
            )
        }
    }

    // ------------------------------------------------------------------
    // Options (draft edits are persisted only when the key is saved)
    // ------------------------------------------------------------------

    fun addOption(raw: String) {
        val state = _uiState.value
        if (state.saving || state.deleting) return
        if (state.options.size >= OptionManagement.MAX_OPTIONS) {
            sendMessage("每个项目最多 ${OptionManagement.MAX_OPTIONS} 个选项")
            return
        }
        val error = validateOptionLabel(raw, state.options)
        if (error != null) {
            sendMessage(error)
            return
        }
        _uiState.update {
            it.copy(
                options = it.options + OptionDraft(label = raw.trim()),
                optionsError = null,
            )
        }
    }

    fun renameOption(optionId: String, raw: String) {
        val state = _uiState.value
        if (state.saving || state.deleting) return
        val index = state.options.indexOfFirst { it.id == optionId }
        if (index < 0) return
        val current = state.options[index]
        val newLabel = raw.trim()
        if (current.label.trim() == newLabel) return
        val others = state.options.filterIndexed { i, _ -> i != index }
        val error = validateOptionLabel(raw, others)
        if (error != null) {
            sendMessage(error)
            return
        }
        val usage = optionUsage[current.id] ?: 0
        if (originalOptions.containsKey(current.id) && usage > 0) {
            _uiState.update {
                it.copy(
                    optionRenameConfirm = OptionRenameConfirm(
                        optionId = current.id,
                        oldLabel = current.label,
                        newLabel = newLabel,
                        usage = usage,
                    )
                )
            }
        } else {
            applyRename(current.id, newLabel)
        }
    }

    private fun applyRename(optionId: String, newLabel: String) {
        _uiState.update { state ->
            state.copy(
                options = state.options.map { option ->
                    if (option.id == optionId) option.copy(label = newLabel) else option
                },
                optionsError = null,
            )
        }
    }

    fun confirmOptionRename() {
        val state = _uiState.value
        if (state.saving || state.deleting) return
        val confirm = state.optionRenameConfirm ?: return
        _uiState.update { it.copy(optionRenameConfirm = null) }
        applyRename(confirm.optionId, confirm.newLabel)
    }

    fun dismissOptionRename() {
        _uiState.update { it.copy(optionRenameConfirm = null) }
    }

    /** Asks for confirmation (including historical usage) before disabling an option. */
    fun requestDisableOption(optionId: String) {
        val state = _uiState.value
        if (state.saving || state.deleting) return
        val option = state.options.firstOrNull { it.id == optionId } ?: return
        if (option.disabled) return
        val usage = optionUsage[option.id] ?: 0
        _uiState.update {
            it.copy(
                optionDisableConfirm = OptionDisableConfirm(
                    optionId = option.id,
                    label = option.label,
                    usage = usage,
                )
            )
        }
    }

    fun confirmDisableOption() {
        val state = _uiState.value
        if (state.saving || state.deleting) return
        val confirm = state.optionDisableConfirm ?: return
        _uiState.update { current ->
            current.copy(
                optionDisableConfirm = null,
                options = current.options.map { option ->
                    if (option.id == confirm.optionId) option.copy(disabled = true) else option
                },
                optionsError = null,
            )
        }
    }

    fun dismissOptionDisable() {
        _uiState.update { it.copy(optionDisableConfirm = null) }
    }

    /** Restoring an option needs no confirmation. */
    fun restoreOption(optionId: String) {
        val state = _uiState.value
        if (state.saving || state.deleting) return
        _uiState.update { current ->
            current.copy(
                options = current.options.map { option ->
                    if (option.id == optionId) option.copy(disabled = false) else option
                },
                optionsError = null,
            )
        }
    }

    /**
     * 上移/下移启用选项（一次一位，跳过已停用选项；已停用选项保持原位）。
     * 仅修改草稿顺序，保存项目后生效。
     */
    fun moveOption(optionId: String, up: Boolean) {
        val state = _uiState.value
        if (state.saving || state.deleting) return
        val moved = OptionManagement.moveEnabled(state.options, optionId, up)
        if (moved == state.options) return
        _uiState.update { it.copy(options = moved, optionsError = null) }
    }

    /**
     * 请求删除选项：未被历史记录使用时确认删除；已被使用时说明原因，并可改为停用。
     * 删除/停用同样只改草稿，保存项目后生效。
     */
    fun requestDeleteOption(optionId: String) {
        val state = _uiState.value
        if (state.saving || state.deleting) return
        val option = state.options.firstOrNull { it.id == optionId } ?: return
        val usage = optionUsage[option.id] ?: 0
        _uiState.update {
            it.copy(
                optionDeleteConfirm = OptionDeleteConfirm(
                    optionId = option.id,
                    label = option.label,
                    usage = usage,
                    enabled = !option.disabled,
                ),
            )
        }
    }

    fun confirmOptionDelete() {
        val state = _uiState.value
        if (state.saving || state.deleting) return
        val confirm = state.optionDeleteConfirm ?: return
        _uiState.update { current ->
            val updatedOptions = when {
                confirm.usage > 0 -> {
                    // 被历史记录引用：不可删除；若仍启用则改为停用，保留历史可读。
                    if (confirm.enabled) {
                        current.options.map { option ->
                            if (option.id == confirm.optionId) option.copy(disabled = true) else option
                        }
                    } else {
                        current.options
                    }
                }
                else -> current.options.filterNot { it.id == confirm.optionId }
            }
            current.copy(
                optionDeleteConfirm = null,
                options = updatedOptions,
                optionsError = null,
            )
        }
    }

    fun dismissOptionDelete() {
        _uiState.update { it.copy(optionDeleteConfirm = null) }
    }

    // ------------------------------------------------------------------
    // Validation + save
    // ------------------------------------------------------------------

    fun save() {
        val state = _uiState.value
        if (state.loading || state.saving || state.deleting || state.loadError != null) return
        if (!validate()) return
        val confirm = buildSaveConfirm()
        if (confirm != null) {
            _uiState.update { it.copy(saveConfirm = confirm) }
            return
        }
        performSave()
    }

    fun confirmSave() {
        val state = _uiState.value
        if (state.saving || state.deleting) return
        _uiState.update { it.copy(saveConfirm = null) }
        if (!validate()) return
        performSave()
    }

    fun dismissSaveConfirm() {
        _uiState.update { it.copy(saveConfirm = null) }
    }

    /** Validates every field, stores inline errors and reports the first error via snackbar. */
    private fun validate(): Boolean {
        val state = _uiState.value
        val type = state.type
        var typeError: String? = null
        var nameError: String? = null
        var hintError: String? = null
        var unitError: String? = null
        var minError: String? = null
        var maxError: String? = null
        var optionsError: String? = null

        if (state.keyId == null && type !in KeyTypes.BASE_AND_DRUG) {
            typeError = "不支持的项目类型"
        }
        if (typeError == null && state.keyId == null && type == KeyTypes.DRUG_ITEMS && state.otherDrugKeyExists) {
            typeError = "每个表单最多一个药品明细项目"
        }
        if (typeError == null) {
            nameError = validateProjectName(state.name, otherKeyNames)
            hintError = validateHintInput(state.hint)
            if (type == KeyTypes.NUMBER) {
                unitError = validateUnitInput(state.unit)
                val minRaw = state.minText.trim()
                val maxRaw = state.maxText.trim()
                var minValue: Double? = null
                var maxValue: Double? = null
                if (minRaw.isNotEmpty()) {
                    val parsed = FieldRules.parseNumber(minRaw)
                    when {
                        parsed == null -> minError = "请输入数字（最多 2 位小数）"
                        !FieldRules.inGlobalNumberRange(parsed) -> minError = "最小值需在 -999999 至 999999 之间"
                        else -> minValue = parsed
                    }
                }
                if (maxRaw.isNotEmpty()) {
                    val parsed = FieldRules.parseNumber(maxRaw)
                    when {
                        parsed == null -> maxError = "请输入数字（最多 2 位小数）"
                        !FieldRules.inGlobalNumberRange(parsed) -> maxError = "最大值需在 -999999 至 999999 之间"
                        else -> maxValue = parsed
                    }
                }
                if (minError == null && maxError == null && minValue != null && maxValue != null && minValue > maxValue) {
                    minError = "最小值不能大于最大值"
                }
            }
            if (type == KeyTypes.SINGLE_SELECT || type == KeyTypes.MULTI_SELECT) {
                optionsError = validateOptions(state.options)
            }
        }

        _uiState.update {
            it.copy(
                typeError = typeError,
                nameError = nameError,
                hintError = hintError,
                unitError = unitError,
                minError = minError,
                maxError = maxError,
                optionsError = optionsError,
            )
        }
        val firstError = listOfNotNull(typeError, nameError, hintError, unitError, minError, maxError, optionsError)
            .firstOrNull()
        if (firstError != null) {
            sendMessage(firstError)
            return false
        }
        return true
    }

    private fun validateHintInput(raw: String): String? {
        return validateProjectHint(raw)
    }

    private fun validateUnitInput(raw: String): String? {
        return validateProjectUnit(raw)
    }

    private fun validateOptions(options: List<OptionDraft>): String? {
        OptionManagement.optionCountError(options.size)?.let { return it }
        val labels = options.map { it.label.trim() }
        if (labels.any { it.isEmpty() }) return "请输入选项名称"
        if (labels.any { it.length > 20 }) return "选项名称最多 20 个字符"
        if (options.any { option ->
                option.label.contains('\n') || option.label.contains('\r') || Naming.hasControlChars(option.label)
            }
        ) {
            return "选项名称不能包含换行或控制字符"
        }
        if (labels.map { it.lowercase() }.toSet().size != labels.size) return "已有同名选项"
        return null
    }

    /**
     * Builds a confirmation when an existing numeric key's unit changes or when an existing
     * option that is referenced by records is renamed. Messages follow PRD 5.3.2 / 5.3.3.
     */
    private fun buildSaveConfirm(): SaveConfirmState? {
        val state = _uiState.value
        if (state.keyId == null) return null
        var unitMessage: String? = null
        if (state.type == KeyTypes.NUMBER) {
            val newUnit = state.unit.trim()
            val oldUnit = originalUnit.trim()
            if (newUnit != oldUnit && keyUsageRecords > 0) {
                unitMessage = "已有 $keyUsageRecords 条记录使用该项目，修改单位后历史数据将按新单位显示。"
            }
        }
        val renameMessages = mutableListOf<String>()
        state.options.forEach { option ->
            val originalLabel = originalOptions[option.id] ?: return@forEach
            val newLabel = option.label.trim()
            if (newLabel != originalLabel.trim()) {
                val usage = optionUsage[option.id] ?: 0
                if (usage > 0) {
                    renameMessages.add(
                        "选项「$originalLabel」→「$newLabel」：已有 $usage 条记录使用该选项，修改名称后历史记录将显示新名称。"
                    )
                }
            }
        }
        if (unitMessage == null && renameMessages.isEmpty()) return null
        val title = when {
            unitMessage != null && renameMessages.isEmpty() -> "修改单位？"
            unitMessage == null && renameMessages.isNotEmpty() -> "修改选项名称？"
            else -> "确认保存？"
        }
        val lines = buildList {
            unitMessage?.let { add(it) }
            addAll(renameMessages)
        }
        return SaveConfirmState(title = title, message = lines.joinToString("\n\n"))
    }

    private fun performSave() {
        val state = _uiState.value
        if (state.saving || state.deleting) return
        _uiState.update { it.copy(saving = true) }
        viewModelScope.launch {
            try {
                val type = state.type
                val minValue = if (type == KeyTypes.NUMBER) FieldRules.parseNumber(state.minText) else null
                val maxValue = if (type == KeyTypes.NUMBER) FieldRules.parseNumber(state.maxText) else null
                val optionEntities = if (type == KeyTypes.SINGLE_SELECT || type == KeyTypes.MULTI_SELECT) {
                    state.options.mapIndexed { index, option ->
                        OptionEntity(
                            id = option.id,
                            keyId = state.keyId ?: "",
                            label = option.label.trim(),
                            disabled = option.disabled,
                            position = index,
                        )
                    }
                } else {
                    emptyList()
                }
                val savedId = repository.saveKey(
                    formId = formId,
                    keyId = state.keyId,
                    name = state.name.trim(),
                    type = type,
                    unit = if (type == KeyTypes.NUMBER) state.unit.trim().ifEmpty { null } else null,
                    hint = state.hint.trim().ifEmpty { null },
                    required = state.effectiveRequired,
                    multiline = type == KeyTypes.TEXT && state.multiline,
                    minValue = minValue,
                    maxValue = maxValue,
                    options = optionEntities,
                    addMode = if (type == KeyTypes.SINGLE_SELECT || type == KeyTypes.MULTI_SELECT) {
                        state.addMode
                    } else {
                        ADD_MODE_SAVE
                    },
                )
                val form = repository.getForm(formId)
                val created = state.keyId == null
                val autoTimeKey = created && form?.timeKeyId == savedId
                KeyChangeNotices.post(
                    when {
                        autoTimeKey -> "已添加项目，已设为记录时间项目，可在编辑表单中修改"
                        created -> "已添加项目"
                        else -> "已保存项目"
                    }
                )
                _events.send(KeyEditEvent.CLOSE)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(saving = false) }
                sendMessage(messageFor(e, "保存失败，请重试"))
            }
        }
    }

    // ------------------------------------------------------------------
    // Delete
    // ------------------------------------------------------------------

    /**
     * Pre-checks the "keep at least one non-time key" rule before showing the confirmation.
     * The repository repeats the same check (and its HealthException is caught below).
     */
    fun requestDelete() {
        val state = _uiState.value
        val targetId = state.keyId ?: return
        if (state.loading || state.saving || state.deleting || state.loadError != null) return
        _uiState.update { it.copy(deleting = true) }
        viewModelScope.launch {
            try {
                val keys = repository.getKeys(formId)
                val records = repository.getRecords(formId)
                val form = repository.getForm(formId) ?: throw HealthException("表单不存在")
                val target = keys.firstOrNull { it.id == targetId }
                    ?: throw HealthException("项目不存在或已被删除")
                val isTimeKey = form.timeKeyId == target.id
                if (!isTimeKey && records.isNotEmpty() &&
                    keys.none { it.id != target.id && it.id != form.timeKeyId }
                ) {
                    _uiState.update { it.copy(deleting = false) }
                    sendMessage("至少保留一个非记录时间项目；请先添加新项目后再删除")
                    return@launch
                }
                val info = repository.keyDeletionInfo(target.id)
                _uiState.update { it.copy(deleting = false, deleteDialog = info) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(deleting = false) }
                sendMessage(messageFor(e, "删除失败，请重试"))
            }
        }
    }

    fun dismissDeleteDialog() {
        _uiState.update { it.copy(deleteDialog = null) }
    }

    fun confirmDelete() {
        val state = _uiState.value
        val targetId = state.keyId ?: return
        if (state.deleteDialog == null || state.saving || state.deleting) return
        _uiState.update { it.copy(deleting = true, deleteDialog = null) }
        viewModelScope.launch {
            try {
                repository.deleteKey(targetId)
                KeyChangeNotices.post("已删除项目")
                _events.send(KeyEditEvent.CLOSE)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(deleting = false) }
                sendMessage(messageFor(e, "删除失败，请重试"))
            }
        }
    }

    private fun sendMessage(message: String) {
        _messages.trySend(message)
    }
}
