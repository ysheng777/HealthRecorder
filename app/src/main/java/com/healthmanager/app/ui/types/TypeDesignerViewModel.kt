package com.healthmanager.app.ui.types

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.healthmanager.app.HealthApp
import com.healthmanager.app.domain.ExtensionField
import com.healthmanager.app.domain.ExtensionLimits
import com.healthmanager.app.domain.ExtensionLogic
import com.healthmanager.app.ui.keys.messageFor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Section the designer should scroll to when the first validation error is found. */
enum class DesignerFocusTarget { NAME, FIELDS }

/** Emitted once the type was written (or detected as unchanged). */
data class DesignerSavedResult(
    val typeId: String,
    val created: Boolean,
    val noChange: Boolean,
    val version: Int,
)

data class TypeDesignerUiState(
    val loading: Boolean = true,
    val loadError: String? = null,
    val isEditing: Boolean = false,
    val isCopy: Boolean = false,
    val typeId: String? = null,
    val copyFromId: String? = null,
    val formId: String? = null,
    val name: String = "",
    val variableRows: Boolean = true,
    val fields: List<ExtensionField> = emptyList(),
    val currentVersion: Int = 0,
    val usageCount: Int = 0,
    val existingNames: List<String> = emptyList(),
    val totalTypeCount: Int = 0,
    val sourceName: String? = null,
    val nameError: String? = null,
    val fieldsError: String? = null,
    val saving: Boolean = false,
) {
    val saveButtonLabel: String
        get() = if (isEditing) "保存为新版本（v${currentVersion + 1}）" else "保存类型"

    val canAddField: Boolean get() = fields.size < ExtensionLimits.MAX_FIELDS

    val atLimit: Boolean get() = !isEditing && totalTypeCount >= ExtensionLimits.MAX_TYPES
}

class TypeDesignerViewModel(
    application: Application,
    private val inputTypeId: String?,
    private val inputCopyFromId: String?,
    val formId: String?,
) : AndroidViewModel(application) {

    private val repository = HealthApp.instance.repository

    private val _uiState = MutableStateFlow(TypeDesignerUiState(formId = formId))
    val uiState: StateFlow<TypeDesignerUiState> = _uiState.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = _messages.receiveAsFlow()

    private val _saved = Channel<DesignerSavedResult>(Channel.BUFFERED)
    val saved: Flow<DesignerSavedResult> = _saved.receiveAsFlow()

    private val _focus = Channel<DesignerFocusTarget>(Channel.BUFFERED)
    val focusRequests: Flow<DesignerFocusTarget> = _focus.receiveAsFlow()

    private var originalName: String = ""
    private var originalVariableRows: Boolean = true
    private var originalFields: List<ExtensionField> = emptyList()
    private var originalVersion: Int = 0
    private var savedOnce: Boolean = false

    init {
        viewModelScope.launch { load() }
    }

    private suspend fun load() {
        try {
            val all = repository.getExtensionTypes().map { it.toDefinition() }
            when {
                inputTypeId != null -> {
                    val def = all.firstOrNull { it.id == inputTypeId }
                    if (def == null) {
                        _uiState.update {
                            it.copy(loading = false, loadError = "扩展类型不存在或已被删除")
                        }
                        return
                    }
                    val usage = repository.extensionTypeUsage(def.id)
                    originalName = def.name
                    originalVariableRows = def.variableRows
                    originalFields = def.fields
                    originalVersion = def.version
                    _uiState.update {
                        it.copy(
                            loading = false,
                            isEditing = true,
                            typeId = def.id,
                            name = def.name,
                            variableRows = def.variableRows,
                            fields = def.fields,
                            currentVersion = def.version,
                            usageCount = usage.projectCount,
                            existingNames = all.filter { type -> type.id != def.id }.map { type -> type.name },
                            totalTypeCount = all.size,
                        )
                    }
                }

                inputCopyFromId != null -> {
                    val source = all.firstOrNull { it.id == inputCopyFromId }
                    if (source == null) {
                        _uiState.update {
                            it.copy(loading = false, loadError = "来源扩展类型不存在或已被删除")
                        }
                        return
                    }
                    val copyName = uniqueCopyTypeName(source.name, all.map { it.name })
                    val copiedFields = copyFieldsForNewType(source.fields)
                    originalName = copyName
                    originalVariableRows = source.variableRows
                    originalFields = copiedFields
                    originalVersion = 0
                    _uiState.update {
                        it.copy(
                            loading = false,
                            isEditing = false,
                            isCopy = true,
                            copyFromId = source.id,
                            name = copyName,
                            variableRows = source.variableRows,
                            fields = copiedFields,
                            currentVersion = 0,
                            existingNames = all.map { type -> type.name },
                            totalTypeCount = all.size,
                            sourceName = source.name,
                        )
                    }
                }

                else -> {
                    originalName = ""
                    originalVariableRows = true
                    originalFields = emptyList()
                    originalVersion = 0
                    _uiState.update {
                        it.copy(
                            loading = false,
                            name = "",
                            variableRows = true,
                            fields = emptyList(),
                            existingNames = all.map { type -> type.name },
                            totalTypeCount = all.size,
                        )
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _uiState.update {
                it.copy(loading = false, loadError = messageFor(e, "加载失败，请重试"))
            }
        }
    }

    /** True when name, quantity mode or fields differ from the loaded/copied/blank baseline. */
    fun hasUnsavedChanges(): Boolean {
        val state = _uiState.value
        if (state.loading || state.loadError != null || savedOnce) return false
        return state.name.trim() != originalName.trim() ||
            state.variableRows != originalVariableRows ||
            state.fields != originalFields
    }

    fun onNameChange(value: String) {
        if (_uiState.value.saving) return
        _uiState.update { it.copy(name = value, nameError = null) }
    }

    fun onVariableRowsChange(checked: Boolean) {
        if (_uiState.value.saving) return
        _uiState.update { it.copy(variableRows = checked) }
    }

    /**
     * Applies the single quick template (PRD 4.6): 4 fields + quantity switch on.
     * When the name is empty, fills 「菜品明细」 (auto-numbered when occupied); otherwise
     * keeps the current name untouched.
     */
    fun applyTemplate() {
        val state = _uiState.value
        if (state.loading || state.saving || state.loadError != null) return
        val newName = if (state.name.trim().isEmpty()) {
            templateTypeName(state.existingNames)
        } else {
            state.name
        }
        _uiState.update {
            it.copy(
                name = newName,
                variableRows = true,
                fields = templateFields(),
                nameError = null,
                fieldsError = null,
            )
        }
    }

    // ------------------------------------------------------------------
    // Field list edits (draft only; persisted on save)
    // ------------------------------------------------------------------

    fun addField(field: ExtensionField) {
        val state = _uiState.value
        if (state.saving) return
        if (state.fields.size >= ExtensionLimits.MAX_FIELDS) {
            sendMessage("最多添加 ${ExtensionLimits.MAX_FIELDS} 个字段")
            return
        }
        _uiState.update {
            it.copy(fields = it.fields + field, fieldsError = null)
        }
    }

    fun updateField(field: ExtensionField) {
        val state = _uiState.value
        if (state.saving) return
        if (state.fields.none { it.id == field.id }) return
        _uiState.update { current ->
            current.copy(
                fields = current.fields.map { if (it.id == field.id) field else it },
                fieldsError = null,
            )
        }
    }

    fun deleteField(fieldId: String) {
        val state = _uiState.value
        if (state.saving) return
        if (state.fields.size <= 1) {
            sendMessage("至少保留 1 个字段")
            return
        }
        _uiState.update {
            it.copy(fields = it.fields.filterNot { field -> field.id == fieldId }, fieldsError = null)
        }
    }

    fun moveField(fieldId: String, up: Boolean) {
        val state = _uiState.value
        if (state.saving) return
        val index = state.fields.indexOfFirst { it.id == fieldId }
        if (index < 0) return
        val swapIndex = if (up) index - 1 else index + 1
        if (swapIndex !in state.fields.indices) return
        val list = state.fields.toMutableList()
        val current = list[index]
        list[index] = list[swapIndex]
        list[swapIndex] = current
        _uiState.update { it.copy(fields = list, fieldsError = null) }
    }

    // ------------------------------------------------------------------
    // Save
    // ------------------------------------------------------------------

    fun save() {
        val state = _uiState.value
        if (state.loading || state.saving || state.loadError != null) return
        if (!state.isEditing && state.totalTypeCount >= ExtensionLimits.MAX_TYPES) {
            val message = "最多创建 ${ExtensionLimits.MAX_TYPES} 个扩展类型"
            sendMessage(message)
            _focus.trySend(DesignerFocusTarget.NAME)
            return
        }
        val nameError = ExtensionLogic.validateTypeName(
            raw = state.name,
            existingNames = state.existingNames,
            currentName = null,
        )
        val normalized = ExtensionLogic.normalizeFields(state.fields)
        val fieldsError = when {
            normalized.isEmpty() -> "请至少添加 1 个字段"
            else -> ExtensionLogic.validateFields(normalized)
        }
        if (nameError != null || fieldsError != null) {
            _uiState.update { it.copy(nameError = nameError, fieldsError = fieldsError) }
            sendMessage(nameError ?: fieldsError ?: "请检查输入")
            _focus.trySend(if (nameError != null) DesignerFocusTarget.NAME else DesignerFocusTarget.FIELDS)
            return
        }
        if (normalized.any { it.id.isBlank() }) {
            // normalizeFields assigns UUIDs to blank IDs; guard defensively.
            _uiState.update { it.copy(fields = normalized) }
        }
        _uiState.update { it.copy(saving = true, nameError = null, fieldsError = null) }
        viewModelScope.launch {
            try {
                val returned = repository.saveExtensionType(
                    typeId = if (state.isEditing) state.typeId else null,
                    name = state.name.trim(),
                    variableRows = state.variableRows,
                    fields = normalized,
                )
                val created = !state.isEditing
                val noChange = state.isEditing && returned.version == state.currentVersion
                savedOnce = true
                _uiState.update { it.copy(saving = false) }
                _saved.trySend(
                    DesignerSavedResult(
                        typeId = returned.id,
                        created = created,
                        noChange = noChange,
                        version = returned.version,
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(saving = false) }
                val message = messageFor(e, "保存失败，请重试")
                sendMessage(message)
                when {
                    message.contains("名称") -> {
                        _uiState.update { it.copy(nameError = message) }
                        _focus.trySend(DesignerFocusTarget.NAME)
                    }
                    message.contains("字段") || message.contains("选项") || message.contains("字典") ||
                        message.contains("单位") || message.contains("范围") ||
                        message.contains("最小") || message.contains("最大") -> {
                        _uiState.update { it.copy(fieldsError = message) }
                        _focus.trySend(DesignerFocusTarget.FIELDS)
                    }
                }
            }
        }
    }

    private fun sendMessage(message: String) {
        _messages.trySend(message)
    }
}
