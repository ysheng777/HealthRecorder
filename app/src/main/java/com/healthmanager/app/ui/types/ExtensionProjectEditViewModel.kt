package com.healthmanager.app.ui.types

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.healthmanager.app.HealthApp
import com.healthmanager.app.data.HealthException
import com.healthmanager.app.data.KeyDeleteInfo
import com.healthmanager.app.data.db.ProjectItemEntity
import com.healthmanager.app.domain.ExtensionLimits
import com.healthmanager.app.domain.ExtensionLogic
import com.healthmanager.app.domain.ExtensionSnapshot
import com.healthmanager.app.domain.ExtensionUpgradeInfo
import com.healthmanager.app.domain.KeyTypes
import com.healthmanager.app.ui.keys.KeyChangeNotices
import com.healthmanager.app.ui.keys.messageFor
import com.healthmanager.app.ui.keys.normalizeAddMode
import com.healthmanager.app.ui.keys.validateProjectHint
import com.healthmanager.app.ui.keys.validateProjectName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

// ---------------------------------------------------------------------------
// State models
// ---------------------------------------------------------------------------

/** Draft dictionary item; new items get a fresh UUID and are persisted only on 「保存项目」. */
data class ExtensionItemDraft(
    val id: String,
    val name: String,
    val disabled: Boolean = false,
)

data class ItemEditorState(
    val itemId: String? = null,
    val name: String = "",
    val error: String? = null,
)

data class ItemRenameConfirm(
    val itemId: String,
    val oldLabel: String,
    val newLabel: String,
    val usage: Int,
)

data class ItemDisableConfirm(
    val itemId: String,
    val name: String,
    val usage: Int,
)

data class UpgradeConfirmState(
    val title: String,
    val message: String,
    val targetVersion: Int,
)

data class DeleteProjectDialogState(
    val info: KeyDeleteInfo,
    val otherProjectUsingType: Int,
    val typeName: String?,
    val sourceInstalled: Boolean = true,
)

sealed interface ExtensionProjectEditEvent {
    data class Created(val keyId: String) : ExtensionProjectEditEvent
    data object Saved : ExtensionProjectEditEvent
    data object Deleted : ExtensionProjectEditEvent
}

data class ExtensionProjectEditUiState(
    val loading: Boolean = true,
    val loadError: String? = null,
    val isNew: Boolean = false,
    val keyId: String? = null,
    val formId: String = "",
    val formName: String = "",
    val typeId: String? = null,
    val name: String = "",
    val required: Boolean = false,
    val hint: String = "",
    val addMode: String = "save",
    val snapshot: ExtensionSnapshot? = null,
    val items: List<ExtensionItemDraft> = emptyList(),
    val usageByItemId: Map<String, Int> = emptyMap(),
    val upgradeInfo: ExtensionUpgradeInfo? = null,
    val nameError: String? = null,
    val hintError: String? = null,
    val itemsError: String? = null,
    val saving: Boolean = false,
    val deleting: Boolean = false,
    val upgrading: Boolean = false,
    val itemEditor: ItemEditorState? = null,
    val itemRenameConfirm: ItemRenameConfirm? = null,
    val itemDisableConfirm: ItemDisableConfirm? = null,
    val upgradeDirtyPrompt: Boolean = false,
    val upgradeConfirm: UpgradeConfirmState? = null,
    val deleteDialog: DeleteProjectDialogState? = null,
) {
    val hasDictionary: Boolean get() = snapshot?.hasDictionary == true
    val isEdit: Boolean get() = keyId != null
    val busy: Boolean get() = saving || deleting || upgrading
    val title: String get() = if (isNew) "添加项目" else "编辑项目"
}

private data class ProjectBaseline(
    val name: String,
    val required: Boolean,
    val hint: String,
    val addMode: String,
    val items: List<ExtensionItemDraft>,
)

// ---------------------------------------------------------------------------
// ViewModel
// ---------------------------------------------------------------------------

class ExtensionProjectEditViewModel(
    application: Application,
    private val formId: String,
    private val inputKeyId: String?,
    private val inputTypeId: String?,
) : AndroidViewModel(application) {

    private val repository = HealthApp.instance.repository

    private val _uiState = MutableStateFlow(
        ExtensionProjectEditUiState(
            isNew = inputKeyId == null,
            keyId = inputKeyId,
            formId = formId,
            typeId = inputTypeId,
        )
    )
    val uiState: StateFlow<ExtensionProjectEditUiState> = _uiState.asStateFlow()

    private val _messages = Channel<String>(Channel.BUFFERED)
    val messages: Flow<String> = _messages.receiveAsFlow()

    private val _events = Channel<ExtensionProjectEditEvent>(Channel.BUFFERED)
    val events: Flow<ExtensionProjectEditEvent> = _events.receiveAsFlow()

    private var baseline: ProjectBaseline? = null
    private var otherNames: List<String> = emptyList()
    private var finished: Boolean = false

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
                fail("表单不存在或已删除")
                return
            }
            val keys = repository.getKeys(formId).sortedBy { it.position }
            if (inputKeyId != null) {
                val key = keys.firstOrNull { it.id == inputKeyId }
                if (key == null) {
                    fail("项目不存在或已被删除")
                    return
                }
                if (key.type != KeyTypes.EXTENSION) {
                    fail("该项目不是扩展项目")
                    return
                }
                val config = repository.extensionProjectConfig(key.id)
                if (config == null) {
                    fail("扩展项目配置异常，无法编辑")
                    return
                }
                val usage = repository.extensionTypeUsage(config.snapshot.typeId)
                val itemUsage = config.items.associate { it.id to repository.extensionItemUsage(key.id, it.id) }
                val upgradeInfo = repository.extensionUpgradeInfo(key.id)
                val addMode = normalizeAddMode(key.addMode)
                val items = config.items.map { ExtensionItemDraft(it.id, it.name, it.disabled) }
                otherNames = keys.filter { it.id != key.id }.map { it.name }
                baseline = ProjectBaseline(key.name, key.required, key.hint.orEmpty(), addMode, items)
                _uiState.value = ExtensionProjectEditUiState(
                    loading = false,
                    isNew = false,
                    keyId = key.id,
                    formId = formId,
                    formName = form.name,
                    typeId = config.snapshot.typeId,
                    name = key.name,
                    required = key.required,
                    hint = key.hint.orEmpty(),
                    addMode = addMode,
                    snapshot = config.snapshot,
                    items = items,
                    usageByItemId = itemUsage,
                    upgradeInfo = upgradeInfo,
                )
            } else {
                val tid = inputTypeId
                if (tid == null) {
                    fail("缺少扩展类型，无法添加项目")
                    return
                }
                val typeEntity = repository.getExtensionType(tid)
                if (typeEntity == null) {
                    fail("扩展类型不存在或已被删除")
                    return
                }
                val type = typeEntity.toDefinition()
                val fieldError = ExtensionLogic.validateFields(type.fields)
                if (fieldError != null) {
                    fail("扩展类型配置异常：$fieldError")
                    return
                }
                val snapshot = ExtensionLogic.snapshotFromType(type)
                val items = emptyList<ExtensionItemDraft>()
                otherNames = keys.map { it.name }
                baseline = ProjectBaseline(type.name, false, "", "save", items)
                val conflict = keys.any { it.name.trim().equals(type.name.trim(), ignoreCase = true) }
                _uiState.value = ExtensionProjectEditUiState(
                    loading = false,
                    isNew = true,
                    keyId = null,
                    formId = formId,
                    formName = form.name,
                    typeId = type.id,
                    name = type.name,
                    required = false,
                    hint = "",
                    addMode = "save",
                    snapshot = snapshot,
                    items = items,
                    usageByItemId = emptyMap(),
                    upgradeInfo = null,
                    nameError = if (conflict) "已有同名项目，请修改项目名称" else null,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fail(messageFor(e, "加载失败，请重试"))
        }
    }

    private fun fail(message: String) {
        _uiState.update { it.copy(loading = false, loadError = message) }
    }

    /** True when any editable configuration differs from the loaded/persisted baseline. */
    fun hasUnsavedChanges(): Boolean {
        val b = baseline ?: return false
        val state = _uiState.value
        if (state.loading || state.loadError != null || finished) return false
        return state.name.trim() != b.name.trim() ||
            state.required != b.required ||
            state.hint.trim() != b.hint.trim() ||
            state.addMode != b.addMode ||
            normalizedItems(state.items) != normalizedItems(b.items)
    }

    private fun normalizedItems(items: List<ExtensionItemDraft>): List<Triple<String, String, Boolean>> =
        items.map { Triple(it.id, it.name.trim(), it.disabled) }

    // ------------------------------------------------------------------
    // Basic info edits
    // ------------------------------------------------------------------

    fun onNameChange(value: String) {
        if (_uiState.value.busy) return
        _uiState.update { it.copy(name = value, nameError = null) }
    }

    fun onRequiredChange(checked: Boolean) {
        if (_uiState.value.busy) return
        _uiState.update { it.copy(required = checked) }
    }

    fun onHintChange(value: String) {
        if (_uiState.value.busy) return
        _uiState.update { it.copy(hint = value, hintError = null) }
    }

    fun onAddModeChange(mode: String) {
        val state = _uiState.value
        if (state.busy || !state.hasDictionary) return
        if (mode !in ExtensionLimits.ADD_MODES) return
        _uiState.update { it.copy(addMode = mode) }
    }

    // ------------------------------------------------------------------
    // Dictionary items (draft until 「保存项目」)
    // ------------------------------------------------------------------

    fun requestAddItem() {
        val state = _uiState.value
        if (state.busy) return
        if (!state.hasDictionary) return
        if (state.items.size >= ExtensionLimits.MAX_ITEMS) {
            sendMessage("最多添加 ${ExtensionLimits.MAX_ITEMS} 条")
            return
        }
        _uiState.update { it.copy(itemEditor = ItemEditorState(), itemsError = null) }
    }

    fun requestEditItem(itemId: String) {
        val state = _uiState.value
        if (state.busy) return
        val item = state.items.firstOrNull { it.id == itemId } ?: return
        _uiState.update { it.copy(itemEditor = ItemEditorState(itemId = item.id, name = item.name)) }
    }

    fun onItemEditorNameChange(value: String) {
        _uiState.update { state ->
            val editor = state.itemEditor ?: return@update state
            state.copy(itemEditor = editor.copy(name = value, error = null))
        }
    }

    fun dismissItemEditor() {
        _uiState.update { it.copy(itemEditor = null) }
    }

    fun submitItemEditor() {
        val state = _uiState.value
        val editor = state.itemEditor ?: return
        val others = state.items.filter { it.id != editor.itemId }
        val error = validateItemName(editor.name, others)
        if (error != null) {
            _uiState.update { it.copy(itemEditor = editor.copy(error = error)) }
            return
        }
        val clean = editor.name.trim()
        if (editor.itemId == null) {
            val newItem = ExtensionItemDraft(id = UUID.randomUUID().toString(), name = clean, disabled = false)
            _uiState.update {
                it.copy(items = it.items + newItem, itemEditor = null, itemsError = null)
            }
            return
        }
        val existing = state.items.firstOrNull { it.id == editor.itemId }
        if (existing == null) {
            _uiState.update { it.copy(itemEditor = null) }
            return
        }
        if (existing.name.trim() == clean) {
            _uiState.update { it.copy(itemEditor = null) }
            return
        }
        val usage = state.usageByItemId[existing.id] ?: 0
        if (usage > 0) {
            _uiState.update {
                it.copy(
                    itemEditor = null,
                    itemRenameConfirm = ItemRenameConfirm(
                        itemId = existing.id,
                        oldLabel = existing.name,
                        newLabel = clean,
                        usage = usage,
                    ),
                )
            }
        } else {
            applyItemRename(existing.id, clean)
            _uiState.update { it.copy(itemEditor = null) }
        }
    }

    private fun validateItemName(raw: String, others: List<ExtensionItemDraft>): String? {
        if (ExtensionLogic.hasControl(raw)) return "条目名称不能包含换行或控制字符"
        val name = raw.trim()
        if (name.isEmpty()) return "请输入条目名称"
        if (name.length > ExtensionLimits.MAX_LABEL) return "条目名称最多 ${ExtensionLimits.MAX_LABEL} 个字符"
        val match = others.firstOrNull { it.name.trim().equals(name, ignoreCase = true) }
        if (match != null) {
            return if (match.disabled) "该条目已停用，请在项目编辑中恢复" else "已有同名条目"
        }
        return null
    }

    private fun applyItemRename(itemId: String, newName: String) {
        _uiState.update { state ->
            state.copy(
                items = state.items.map { if (it.id == itemId) it.copy(name = newName) else it },
                itemsError = null,
            )
        }
    }

    fun confirmItemRename() {
        val confirm = _uiState.value.itemRenameConfirm ?: return
        applyItemRename(confirm.itemId, confirm.newLabel)
        _uiState.update { it.copy(itemRenameConfirm = null) }
    }

    fun dismissItemRename() {
        _uiState.update { it.copy(itemRenameConfirm = null) }
    }

    fun requestDisableItem(itemId: String) {
        val state = _uiState.value
        if (state.busy) return
        val item = state.items.firstOrNull { it.id == itemId } ?: return
        if (item.disabled) return
        _uiState.update {
            it.copy(
                itemDisableConfirm = ItemDisableConfirm(
                    itemId = item.id,
                    name = item.name,
                    usage = state.usageByItemId[item.id] ?: 0,
                )
            )
        }
    }

    fun confirmDisableItem() {
        val confirm = _uiState.value.itemDisableConfirm ?: return
        _uiState.update { state ->
            state.copy(
                itemDisableConfirm = null,
                items = state.items.map {
                    if (it.id == confirm.itemId) it.copy(disabled = true) else it
                },
                itemsError = null,
            )
        }
    }

    fun dismissItemDisable() {
        _uiState.update { it.copy(itemDisableConfirm = null) }
    }

    /** Restoring needs no confirmation; order is preserved, so it returns to its original slot. */
    fun restoreItem(itemId: String) {
        val state = _uiState.value
        if (state.busy) return
        _uiState.update {
            it.copy(
                items = it.items.map { item -> if (item.id == itemId) item.copy(disabled = false) else item },
                itemsError = null,
            )
        }
    }

    // ------------------------------------------------------------------
    // Validation + save
    // ------------------------------------------------------------------

    private fun validate(): Boolean {
        val state = _uiState.value
        val nameError = validateProjectName(state.name, otherNames)
        val hintError = validateProjectHint(state.hint)
        val itemsError = if (state.hasDictionary) {
            val entities = state.items.mapIndexed { index, item ->
                ProjectItemEntity(
                    id = item.id,
                    projectId = state.keyId ?: "",
                    name = item.name.trim(),
                    disabled = item.disabled,
                    position = index,
                )
            }
            ExtensionLogic.validateItems(entities)
        } else {
            null
        }
        _uiState.update {
            it.copy(nameError = nameError, hintError = hintError, itemsError = itemsError)
        }
        val first = listOfNotNull(nameError, hintError, itemsError).firstOrNull()
        if (first != null) {
            sendMessage(first)
            return false
        }
        return true
    }

    private fun itemEntities(state: ExtensionProjectEditUiState, keyId: String): List<ProjectItemEntity> =
        state.items.mapIndexed { index, item ->
            ProjectItemEntity(
                id = item.id,
                projectId = keyId,
                name = item.name.trim(),
                disabled = item.disabled,
                position = index,
            )
        }

    private fun applyBaselineFromCurrent() {
        val state = _uiState.value
        baseline = ProjectBaseline(
            name = state.name.trim(),
            required = state.required,
            hint = state.hint.trim(),
            addMode = state.addMode,
            items = state.items,
        )
        val known = state.usageByItemId
        _uiState.update { current ->
            current.copy(usageByItemId = current.items.associate { item -> item.id to (known[item.id] ?: 0) })
        }
    }

    private fun applySaveError(message: String) {
        sendMessage(message)
        when {
            message.contains("同名项目") || message.contains("项目名称") ||
                message.startsWith("请输入项目") || message.contains("项目最多") -> {
                _uiState.update { it.copy(nameError = message) }
            }
            message.contains("条目") -> {
                _uiState.update { it.copy(itemsError = message) }
            }
            message.contains("提示") -> {
                _uiState.update { it.copy(hintError = message) }
            }
        }
    }

    fun save() {
        val current = _uiState.value
        if (current.loading || current.loadError != null || current.busy) return
        if (!validate()) return
        val state = _uiState.value
        _uiState.update { it.copy(saving = true) }
        viewModelScope.launch {
            try {
                if (state.isNew) {
                    val typeId = state.typeId ?: throw HealthException("缺少扩展类型")
                    val newId = repository.addExtensionProject(
                        formId = formId,
                        name = state.name.trim(),
                        required = state.required,
                        hint = state.hint.trim().ifEmpty { null },
                        typeId = typeId,
                        addMode = if (state.hasDictionary) state.addMode else "save",
                    )
                    ExtensionUiNotices.clearPendingSelect()
                    KeyChangeNotices.post("已添加项目")
                    finished = true
                    _uiState.update { it.copy(saving = false) }
                    _events.send(ExtensionProjectEditEvent.Created(newId))
                } else {
                    val keyId = state.keyId ?: throw HealthException("项目不存在")
                    repository.saveExtensionProject(
                        keyId = keyId,
                        name = state.name.trim(),
                        required = state.required,
                        hint = state.hint.trim().ifEmpty { null },
                        addMode = if (state.hasDictionary) state.addMode else "save",
                        items = if (state.hasDictionary) itemEntities(state, keyId) else emptyList(),
                    )
                    KeyChangeNotices.post("已保存项目")
                    finished = true
                    _uiState.update { it.copy(saving = false) }
                    _events.send(ExtensionProjectEditEvent.Saved)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(saving = false) }
                applySaveError(messageFor(e, "保存失败，请重试"))
            }
        }
    }

    // ------------------------------------------------------------------
    // Delete project
    // ------------------------------------------------------------------

    fun requestDelete() {
        val state = _uiState.value
        val keyId = state.keyId ?: return
        if (state.loading || state.loadError != null || state.busy) return
        _uiState.update { it.copy(deleting = true) }
        viewModelScope.launch {
            try {
                val keys = repository.getKeys(formId)
                val records = repository.getRecords(formId)
                val form = repository.getForm(formId) ?: throw HealthException("表单不存在或已删除")
                val target = keys.firstOrNull { it.id == keyId }
                    ?: throw HealthException("项目不存在或已被删除")
                if (form.timeKeyId != target.id && records.isNotEmpty() &&
                    keys.none { it.id != target.id && it.id != form.timeKeyId }
                ) {
                    _uiState.update { it.copy(deleting = false) }
                    sendMessage("至少保留一个非记录时间项目；请先添加新项目后再删除")
                    return@launch
                }
                val info = repository.keyDeletionInfo(keyId)
                val typeId = info.extensionTypeId ?: state.snapshot?.typeId
                val otherCount = if (typeId != null) {
                    (repository.extensionTypeUsage(typeId).projectCount - 1).coerceAtLeast(0)
                } else {
                    0
                }
                _uiState.update {
                    it.copy(
                        deleting = false,
                        deleteDialog = DeleteProjectDialogState(
                            info = info,
                            otherProjectUsingType = otherCount,
                            typeName = info.extensionTypeName ?: state.snapshot?.typeName,
                            sourceInstalled = state.upgradeInfo?.sourceInstalled ?: true,
                        ),
                    )
                }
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
        val keyId = state.keyId ?: return
        if (state.deleteDialog == null || state.busy) return
        _uiState.update { it.copy(deleting = true, deleteDialog = null) }
        viewModelScope.launch {
            try {
                repository.deleteKey(keyId)
                KeyChangeNotices.post("已删除项目")
                finished = true
                _uiState.update { it.copy(deleting = false) }
                _events.send(ExtensionProjectEditEvent.Deleted)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(deleting = false) }
                sendMessage(messageFor(e, "删除失败，请重试"))
            }
        }
    }

    // ------------------------------------------------------------------
    // Resume refresh (upgrade eligibility + item usage)
    // ------------------------------------------------------------------

    fun refreshOnResume() {
        val state = _uiState.value
        val keyId = state.keyId ?: return
        if (state.loading || state.loadError != null || state.busy) return
        viewModelScope.launch {
            try {
                val info = repository.extensionUpgradeInfo(keyId)
                val savedIds = baseline?.items?.map { it.id }?.toSet().orEmpty()
                val usage = state.items
                    .filter { it.id in savedIds }
                    .associate { it.id to repository.extensionItemUsage(keyId, it.id) }
                _uiState.update { current ->
                    if (current.keyId != keyId) {
                        current
                    } else {
                        current.copy(upgradeInfo = info, usageByItemId = usage)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep the previously loaded upgrade info when refresh fails.
            }
        }
    }

    // ------------------------------------------------------------------
    // Upgrade
    // ------------------------------------------------------------------

    fun requestUpgrade() {
        val state = _uiState.value
        if (state.loading || state.loadError != null || state.busy || state.isNew) return
        if (hasUnsavedChanges()) {
            _uiState.update { it.copy(upgradeDirtyPrompt = true) }
            return
        }
        prepareUpgrade()
    }

    fun dismissUpgradeDirtyPrompt() {
        _uiState.update { it.copy(upgradeDirtyPrompt = false) }
    }

    /** 「放弃并升级」: reset draft to the persisted baseline, then continue to the confirm dialog. */
    fun discardAndUpgrade() {
        val b = baseline ?: return
        val state = _uiState.value
        if (state.busy) return
        _uiState.update {
            it.copy(
                upgradeDirtyPrompt = false,
                name = b.name,
                required = b.required,
                hint = b.hint,
                addMode = b.addMode,
                items = b.items,
                nameError = null,
                hintError = null,
                itemsError = null,
                itemEditor = null,
                itemRenameConfirm = null,
                itemDisableConfirm = null,
            )
        }
        prepareUpgrade()
    }

    /** 「保存并升级」: save basic info + items first, then show the upgrade confirm dialog. */
    fun saveAndUpgrade() {
        val state = _uiState.value
        if (state.busy || state.loading || state.loadError != null || state.isNew) return
        _uiState.update { it.copy(upgradeDirtyPrompt = false) }
        if (!validate()) return
        val snapshotState = _uiState.value
        val keyId = snapshotState.keyId ?: return
        _uiState.update { it.copy(saving = true) }
        viewModelScope.launch {
            try {
                repository.saveExtensionProject(
                    keyId = keyId,
                    name = snapshotState.name.trim(),
                    required = snapshotState.required,
                    hint = snapshotState.hint.trim().ifEmpty { null },
                    addMode = if (snapshotState.hasDictionary) snapshotState.addMode else "save",
                    items = if (snapshotState.hasDictionary) itemEntities(snapshotState, keyId) else emptyList(),
                )
                applyBaselineFromCurrent()
                _uiState.update { it.copy(saving = false) }
                prepareUpgrade()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(saving = false) }
                applySaveError(messageFor(e, "保存失败，请重试"))
            }
        }
    }

    private fun prepareUpgrade() {
        val state = _uiState.value
        val keyId = state.keyId ?: return
        if (state.busy) return
        viewModelScope.launch {
            try {
                val info = repository.extensionUpgradeInfo(keyId)
                _uiState.update { it.copy(upgradeInfo = info) }
                if (!info.canUpgrade) {
                    sendMessage(info.reason ?: "当前不可升级")
                    return@launch
                }
                val latestVersion = info.latestVersion ?: return@launch
                val typeEntity = repository.getExtensionType(info.typeId)
                    ?: throw HealthException("来源类型未安装")
                val newType = typeEntity.toDefinition()
                val oldSnapshot = state.snapshot ?: throw HealthException("扩展项目配置异常")
                val lines = buildUpgradeSummary(
                    old = oldSnapshot,
                    newName = newType.name,
                    newVersion = newType.version,
                    newVariableRows = newType.variableRows,
                    newFields = newType.fields,
                    itemCount = state.items.size,
                    currentAddMode = state.addMode,
                    existingRecordCount = info.recordCount,
                )
                _uiState.update {
                    it.copy(
                        upgradeConfirm = UpgradeConfirmState(
                            title = "升级「${state.name.trim().ifEmpty { oldSnapshot.typeName }}」到 v$latestVersion？",
                            message = lines.joinToString("\n\n"),
                            targetVersion = latestVersion,
                        )
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                sendMessage(messageFor(e, "升级失败，请重试"))
            }
        }
    }

    fun dismissUpgradeConfirm() {
        _uiState.update { it.copy(upgradeConfirm = null) }
    }

    fun confirmUpgrade() {
        val state = _uiState.value
        val keyId = state.keyId ?: return
        if (state.upgradeConfirm == null || state.busy) return
        _uiState.update { it.copy(upgradeConfirm = null, upgrading = true) }
        viewModelScope.launch {
            try {
                val newSnapshot = repository.upgradeExtensionProject(keyId)
                reloadAfterUpgrade(keyId)
                _uiState.update { it.copy(upgrading = false) }
                sendMessage("已升级到 v${newSnapshot.typeVersion}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(upgrading = false) }
                sendMessage(messageFor(e, "升级失败，请重试"))
                runCatching { repository.extensionUpgradeInfo(keyId) }
                    .onSuccess { info -> _uiState.update { it.copy(upgradeInfo = info) } }
            }
        }
    }

    private suspend fun reloadAfterUpgrade(keyId: String) {
        val key = repository.getKey(keyId)
        val config = repository.extensionProjectConfig(keyId)
        val info = repository.extensionUpgradeInfo(keyId)
        val items = config?.items.orEmpty().map { ExtensionItemDraft(it.id, it.name, it.disabled) }
        val usage = config?.items.orEmpty().associate { it.id to repository.extensionItemUsage(keyId, it.id) }
        val addMode = normalizeAddMode(key?.addMode)
        val current = _uiState.value
        baseline = ProjectBaseline(
            name = key?.name ?: current.name,
            required = key?.required ?: current.required,
            hint = key?.hint.orEmpty(),
            addMode = addMode,
            items = items,
        )
        _uiState.update { state ->
            state.copy(
                name = key?.name ?: state.name,
                required = key?.required ?: state.required,
                hint = key?.hint.orEmpty(),
                addMode = addMode,
                snapshot = config?.snapshot ?: state.snapshot,
                items = items,
                usageByItemId = usage,
                upgradeInfo = info,
                nameError = null,
                hintError = null,
                itemsError = null,
                itemEditor = null,
                itemRenameConfirm = null,
                itemDisableConfirm = null,
            )
        }
    }

    private fun sendMessage(message: String) {
        _messages.trySend(message)
    }
}
