package com.healthmanager.app.ui.types

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.healthmanager.app.HealthApp
import com.healthmanager.app.domain.ExtensionField
import com.healthmanager.app.domain.ExtensionKinds
import com.healthmanager.app.domain.ExtensionLimits
import com.healthmanager.app.ui.components.ConfirmDialog
import com.healthmanager.app.ui.components.EmptyState
import com.healthmanager.app.ui.keys.AmberText
import com.healthmanager.app.ui.keys.InfoBanner
import com.healthmanager.app.ui.keys.KeysTopBar
import com.healthmanager.app.ui.keys.SectionCard
import com.healthmanager.app.ui.keys.SoftCardBg
import com.healthmanager.app.ui.keys.SwitchRow
import com.healthmanager.app.ui.keys.Tag
import com.healthmanager.app.ui.keys.requiredLabel
import com.healthmanager.app.ui.keys.toggleSign
import com.healthmanager.app.ui.theme.AmberSoft
import com.healthmanager.app.ui.theme.CardBg
import com.healthmanager.app.ui.theme.Danger
import com.healthmanager.app.ui.theme.DangerSoft
import com.healthmanager.app.ui.theme.DividerColor
import com.healthmanager.app.ui.theme.MainText
import com.healthmanager.app.ui.theme.PageBg
import com.healthmanager.app.ui.theme.Primary
import com.healthmanager.app.ui.theme.PrimaryDark
import com.healthmanager.app.ui.theme.PrimarySoft
import com.healthmanager.app.ui.theme.SecondaryText
import java.util.UUID

// ---------------------------------------------------------------------------
// Screen
// ---------------------------------------------------------------------------

/**
 * 扩展类型设计器（PRD 第 4 章）。
 *
 * @param typeId edit an existing type (saves a new version when content changed).
 * @param copyFromId open the new-type page prefilled from an existing type (copy; new IDs).
 * @param formId when opened from the add-project type picker, saving navigates straight to
 *   the extension project add page for the new/updated type.
 * @param onSaved invoked with the saved type id; the caller decides navigation (pop to the
 *   type library, or navigate to the extension project add page when [formId] is set).
 */
@Composable
fun TypeDesignerScreen(
    typeId: String?,
    copyFromId: String?,
    formId: String?,
    onBack: () -> Unit,
    onSaved: (typeId: String) -> Unit,
) {
    val viewModelKey = rememberSaveable(typeId, copyFromId, formId) { "type_designer_${UUID.randomUUID()}" }
    val vm: TypeDesignerViewModel = viewModel(
        key = viewModelKey,
        factory = viewModelFactory {
            initializer { TypeDesignerViewModel(HealthApp.instance, typeId, copyFromId, formId) }
        },
    )
    val state by vm.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val currentOnBack by rememberUpdatedState(onBack)
    val currentOnSaved by rememberUpdatedState(onSaved)
    val scrollState = rememberScrollState()
    var nameY by remember { mutableStateOf(0) }
    var fieldsY by remember { mutableStateOf(0) }
    var fieldEditor by remember { mutableStateOf<FieldEditorState?>(null) }
    var pendingDeleteField by remember { mutableStateOf<ExtensionField?>(null) }
    var showTemplateConfirm by remember { mutableStateOf(false) }
    var showDiscard by remember { mutableStateOf(false) }

    val isEditing = state.isEditing
    val busy = state.saving
    val requestBack: () -> Unit = {
        when {
            busy -> Unit
            state.loading || state.loadError != null -> currentOnBack()
            vm.hasUnsavedChanges() -> showDiscard = true
            else -> currentOnBack()
        }
    }

    LaunchedEffect(Unit) {
        vm.messages.collect { message -> snackbarHostState.showSnackbar(message) }
    }
    LaunchedEffect(Unit) {
        vm.saved.collect { result ->
            if (formId != null) {
                ExtensionUiNotices.requestSelectType(result.typeId)
            } else {
                val message = when {
                    result.noChange -> "未发现修改"
                    result.created -> "已创建扩展类型"
                    else -> "已保存为 v${result.version}；已加入的项目仍使用原版本"
                }
                ExtensionUiNotices.postTypeMessage(message)
            }
            currentOnSaved(result.typeId)
        }
    }
    LaunchedEffect(Unit) {
        vm.focusRequests.collect { target ->
            val y = when (target) {
                DesignerFocusTarget.NAME -> nameY
                DesignerFocusTarget.FIELDS -> fieldsY
            }
            scrollState.animateScrollTo(y.coerceAtLeast(0))
        }
    }
    BackHandler { requestBack() }

    val openFieldEditor: (ExtensionField?) -> Unit = { field ->
        if (!busy) {
            fieldEditor = FieldEditorState(
                draft = if (field == null) blankFieldDraft() else fieldEditorDraftFrom(field),
            )
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = PageBg,
        topBar = {
            KeysTopBar(
                title = if (isEditing) "编辑扩展类型" else "新建扩展类型",
                onBack = requestBack,
                actions = {
                    if (!state.loading && state.loadError == null) {
                        TextButton(onClick = { vm.save() }, enabled = !busy) {
                            Text(
                                text = if (busy) "保存中…" else "保存",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (busy) SecondaryText.copy(alpha = 0.5f) else PrimaryDark,
                            )
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (!state.loading && state.loadError == null) {
                DesignerBottomBar(
                    saving = busy,
                    label = state.saveButtonLabel,
                    onSave = { vm.save() },
                )
            }
        },
    ) { innerPadding ->
        when {
            state.loading -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(color = Primary)
                }
            }

            state.loadError != null -> {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    EmptyState(
                        title = state.loadError.orEmpty(),
                        message = "请返回重试。",
                        buttonText = "返回",
                        onButton = requestBack,
                    )
                }
            }

            else -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .verticalScroll(scrollState)
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (state.isCopy && state.sourceName != null) {
                        InfoBanner(
                            text = "复制自「${state.sourceName}」：已预填名称、字段与数量可变设置；保存后生成新类型 v1，与原类型互不影响。",
                            background = PrimarySoft,
                            contentColor = PrimaryDark,
                        )
                    }
                    if (isEditing) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Tag("当前版本 v${state.currentVersion}", PrimaryDark, PrimarySoft)
                            if (state.usageCount > 0) {
                                Spacer(Modifier.width(6.dp))
                                Tag("${state.usageCount} 个项目使用", MainText, SoftCardBg)
                            }
                        }
                        if (state.usageCount > 0) {
                            InfoBanner(
                                text = "已有 ${state.usageCount} 个项目使用该类型；保存后将生成 v${state.currentVersion + 1}，不会改变现有项目。",
                                background = AmberSoft,
                                contentColor = AmberText,
                            )
                        } else {
                            InfoBanner(
                                text = "当前版本 v${state.currentVersion}；修改并保存后将生成 v${state.currentVersion + 1}。",
                                background = PrimarySoft,
                                contentColor = PrimaryDark,
                            )
                        }
                    }
                    if (state.atLimit) {
                        InfoBanner(
                            text = "已达到 ${ExtensionLimits.MAX_TYPES} 个类型上限；删除未使用的类型后可继续新建。",
                            background = AmberSoft,
                            contentColor = AmberText,
                        )
                    }

                    // Basic info (name) — also the scroll anchor for name errors.
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onGloballyPositioned { coordinates ->
                                nameY = coordinates.positionInParent().y.toInt()
                            },
                    ) {
                        SectionCard(title = "基本信息") {
                            OutlinedTextField(
                                value = state.name,
                                onValueChange = vm::onNameChange,
                                modifier = Modifier.fillMaxWidth(),
                                label = { Text(requiredLabel("扩展类型名称")) },
                                placeholder = { Text("如：菜品明细") },
                                singleLine = true,
                                enabled = !busy,
                                isError = state.nameError != null,
                                supportingText = {
                                    Text(
                                        text = state.nameError
                                            ?: "1–20 个字符；类型库内唯一；不可与基础类型或药品明细同名",
                                        color = if (state.nameError != null) Danger else SecondaryText,
                                    )
                                },
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                            )
                        }
                    }

                    SectionCard(title = "数量可变与快捷模板") {
                        SwitchRow(
                            title = "数量可变",
                            subtitle = "开启：每条记录可添加 1–30 行；关闭：每条记录固定 1 行。",
                            checked = state.variableRows,
                            enabled = !busy,
                            onCheckedChange = vm::onVariableRowsChange,
                        )
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = {
                                if (state.fields.isNotEmpty()) {
                                    showTemplateConfirm = true
                                } else {
                                    vm.applyTemplate()
                                }
                            },
                            enabled = !busy,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Text("使用快捷模板（名称 + 数量 + 单位 + 备注）")
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "模板生成 4 个字段：名称（字典条目，必填）、数量（数字，必填）、单位（文本，选填）、备注（文本，多行，选填），并开启数量可变。模板仅辅助设计，不写入条目或记录。",
                            style = MaterialTheme.typography.bodySmall,
                            color = SecondaryText,
                        )
                    }

                    // Fields — scroll anchor for field errors.
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onGloballyPositioned { coordinates ->
                                fieldsY = coordinates.positionInParent().y.toInt()
                            },
                    ) {
                        SectionCard(title = "字段（${state.fields.size}/${ExtensionLimits.MAX_FIELDS}）") {
                            Text(
                                text = "字段按顺序组成一行；点击字段可编辑，使用字段下方按钮上移、下移或删除。至少 1 个、最多 ${ExtensionLimits.MAX_FIELDS} 个字段；最多 1 个字典条目字段。",
                                style = MaterialTheme.typography.bodySmall,
                                color = SecondaryText,
                            )
                            if (state.fieldsError != null) {
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = state.fieldsError.orEmpty(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Danger,
                                )
                            }
                            Spacer(Modifier.height(8.dp))
                            if (state.fields.isEmpty()) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(SoftCardBg)
                                        .padding(horizontal = 12.dp, vertical = 14.dp),
                                ) {
                                    Text(
                                        text = "还没有字段。点击下方「添加字段」开始设计；至少需要 1 个字段才能保存类型。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = SecondaryText,
                                    )
                                }
                            } else {
                                state.fields.forEachIndexed { index, field ->
                                    DesignerFieldCard(
                                        field = field,
                                        index = index,
                                        lastIndex = state.fields.lastIndex,
                                        busy = busy,
                                        onEdit = { openFieldEditor(field) },
                                        onMoveUp = { vm.moveField(field.id, up = true) },
                                        onMoveDown = { vm.moveField(field.id, up = false) },
                                        onDelete = { pendingDeleteField = field },
                                    )
                                    if (index != state.fields.lastIndex) Spacer(Modifier.height(8.dp))
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                            OutlinedButton(
                                onClick = { openFieldEditor(null) },
                                enabled = state.canAddField && !busy,
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Add,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text("添加字段")
                            }
                            if (!state.canAddField) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "最多添加 ${ExtensionLimits.MAX_FIELDS} 个字段",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Danger,
                                )
                            }
                            if (state.fields.size == 1) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "至少保留 1 个字段；仅剩 1 个字段时删除按钮不可用。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = SecondaryText,
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "保存时会校验类型名称与全部字段；发现错误会定位到对应位置并保留当前输入。",
                                style = MaterialTheme.typography.bodySmall,
                                color = SecondaryText,
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
    }

    // -----------------------------------------------------------------------
    // Dialogs
    // -----------------------------------------------------------------------

    fieldEditor?.let { editor ->
        val siblings = state.fields
        FieldEditorDialog(
            draft = editor.draft,
            errors = editor.errors,
            siblings = siblings,
            onDraftChange = { draft ->
                fieldEditor = editor.copy(draft = draft, errors = FieldDraftErrors())
            },
            onDismiss = { fieldEditor = null },
            onConfirm = {
                val result = validateAndBuildField(editor.draft, siblings, editor.draft.id)
                val built = result.field
                if (result.errors.hasAny || built == null) {
                    fieldEditor = editor.copy(errors = result.errors)
                } else {
                    if (editor.draft.id == null) {
                        vm.addField(built)
                    } else {
                        vm.updateField(built)
                    }
                    fieldEditor = null
                }
            },
        )
    }

    pendingDeleteField?.let { field ->
        ConfirmDialog(
            title = "删除字段「${field.label}」？",
            message = if (state.usageCount > 0) {
                "保存后生成新版本，现有项目不受影响。"
            } else {
                "保存后生效；当前没有项目使用该类型，不会影响已有记录。"
            },
            confirmText = "删除",
            dismissText = "取消",
            danger = true,
            onConfirm = {
                pendingDeleteField = null
                vm.deleteField(field.id)
            },
            onDismiss = { pendingDeleteField = null },
        )
    }

    if (showTemplateConfirm) {
        ConfirmDialog(
            title = "使用快捷模板？",
            message = "将替换当前字段与数量可变设置，是否继续？",
            confirmText = "继续",
            dismissText = "取消",
            onConfirm = {
                showTemplateConfirm = false
                vm.applyTemplate()
            },
            onDismiss = { showTemplateConfirm = false },
        )
    }

    if (showDiscard) {
        ConfirmDialog(
            title = "放弃未保存的内容？",
            message = "当前修改尚未保存，返回后将丢失。",
            confirmText = "放弃",
            dismissText = "继续编辑",
            danger = true,
            onConfirm = {
                showDiscard = false
                currentOnBack()
            },
            onDismiss = { showDiscard = false },
        )
    }
}

// ---------------------------------------------------------------------------
// Field card
// ---------------------------------------------------------------------------

@Composable
private fun DesignerFieldCard(
    field: ExtensionField,
    index: Int,
    lastIndex: Int,
    busy: Boolean,
    onEdit: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDelete: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(SoftCardBg)
            .border(1.dp, DividerColor, shape)
            .clickable(enabled = !busy, onClick = onEdit)
            .padding(start = 12.dp, end = 8.dp, top = 10.dp, bottom = 2.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "${index + 1}. ${field.label}",
                style = MaterialTheme.typography.titleSmall,
                color = MainText,
                modifier = Modifier.weight(1f, fill = false),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.width(6.dp))
            Tag(ExtensionKinds.label(field.kind), PrimaryDark, PrimarySoft)
            if (field.required) {
                Spacer(Modifier.width(4.dp))
                Tag("必填", Danger, DangerSoft)
            }
        }
        Spacer(Modifier.height(3.dp))
        Text(
            text = fieldSummary(field),
            style = MaterialTheme.typography.bodySmall,
            color = SecondaryText,
        )
        if (field.kind in ExtensionKinds.SELECTS) {
            val labels = fieldOptionLabels(field)
            if (labels.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "选项：$labels",
                    style = MaterialTheme.typography.bodySmall,
                    color = SecondaryText,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onMoveUp, enabled = index > 0 && !busy) {
                Icon(
                    imageVector = Icons.Filled.KeyboardArrowUp,
                    contentDescription = "上移字段「${field.label}」",
                    modifier = Modifier.size(20.dp),
                )
            }
            IconButton(onClick = onMoveDown, enabled = index < lastIndex && !busy) {
                Icon(
                    imageVector = Icons.Filled.KeyboardArrowDown,
                    contentDescription = "下移字段「${field.label}」",
                    modifier = Modifier.size(20.dp),
                )
            }
            IconButton(onClick = onDelete, enabled = !busy && lastIndex > 0) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription = "删除字段「${field.label}」",
                    tint = if (lastIndex > 0 && !busy) Danger else SecondaryText.copy(alpha = 0.4f),
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Field editor dialog
// ---------------------------------------------------------------------------

private data class FieldEditorState(
    val draft: FieldEditorDraft,
    val errors: FieldDraftErrors = FieldDraftErrors(),
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FieldEditorDialog(
    draft: FieldEditorDraft,
    errors: FieldDraftErrors,
    siblings: List<ExtensionField>,
    onDraftChange: (FieldEditorDraft) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    val isNew = draft.id == null
    val others = siblings.filter { it.id != draft.id }
    val dictionaryBlocked = others.any { it.kind == ExtensionKinds.DICTIONARY }
    val canAddOption = draft.options.size < ExtensionLimits.MAX_CHILD_OPTIONS

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(20.dp),
        containerColor = CardBg,
        title = {
            Text(
                text = if (isNew) "添加字段" else "编辑字段",
                style = MaterialTheme.typography.titleLarge,
                color = MainText,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = draft.label,
                    onValueChange = { onDraftChange(draft.copy(label = it)) },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(requiredLabel("字段名称")) },
                    placeholder = { Text("如：数量") },
                    singleLine = true,
                    isError = errors.name != null,
                    supportingText = {
                        Text(
                            text = errors.name
                                ?: "1–20 个字符；同一类型内不可重名（英文不区分大小写）",
                            color = if (errors.name != null) Danger else SecondaryText,
                        )
                    },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                )

                Text(
                    text = "字段类型",
                    style = MaterialTheme.typography.labelMedium,
                    color = SecondaryText,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    ExtensionKinds.ALL.forEach { kind ->
                        val blocked = kind == ExtensionKinds.DICTIONARY &&
                            dictionaryBlocked && draft.kind != ExtensionKinds.DICTIONARY
                        FilterChip(
                            selected = draft.kind == kind,
                            onClick = { onDraftChange(draft.withKind(kind)) },
                            enabled = !blocked,
                            label = { Text(ExtensionKinds.label(kind)) },
                        )
                    }
                }
                if (dictionaryBlocked) {
                    Text(
                        text = "每个扩展类型最多 1 个字典条目字段",
                        style = MaterialTheme.typography.bodySmall,
                        color = Danger,
                    )
                }

                SwitchRow(
                    title = "必填",
                    subtitle = "开启后，记录页该字段必须有值；非空行中必填字段须填写。",
                    checked = draft.required,
                    enabled = true,
                    onCheckedChange = { onDraftChange(draft.copy(required = it)) },
                )

                when (draft.kind) {
                    ExtensionKinds.DICTIONARY -> {
                        Text(
                            text = "条目由各项目独立维护，每个项目最多 200 条。记录时每行从项目字典选择 1 个条目，可按项目设置新增。",
                            style = MaterialTheme.typography.bodySmall,
                            color = SecondaryText,
                        )
                    }

                    ExtensionKinds.NUMBER -> {
                        OutlinedTextField(
                            value = draft.unit,
                            onValueChange = { onDraftChange(draft.copy(unit = it)) },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("单位（选填）") },
                            placeholder = { Text("如：份") },
                            singleLine = true,
                            isError = errors.unit != null,
                            supportingText = {
                                Text(
                                    text = errors.unit ?: "0–16 个字符；显示在输入框右侧与导出中",
                                    color = if (errors.unit != null) Danger else SecondaryText,
                                )
                            },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                        )
                        SignedNumberField(
                            value = draft.minText,
                            onValueChange = { onDraftChange(draft.copy(minText = it)) },
                            label = "最小值（选填）",
                            placeholder = "留空表示不限",
                            error = errors.min,
                            hint = "留空表示不限；-999999 至 999999，最多 2 位小数",
                            signDescription = "切换最小值正负号",
                        )
                        SignedNumberField(
                            value = draft.maxText,
                            onValueChange = { onDraftChange(draft.copy(maxText = it)) },
                            label = "最大值（选填）",
                            placeholder = "留空表示不限",
                            error = errors.max,
                            hint = "留空表示不限；-999999 至 999999，最多 2 位小数",
                            signDescription = "切换最大值正负号",
                        )
                        Text(
                            text = "留空表示使用全局范围（-999999 至 999999）；最多 2 位小数；最小值不得大于最大值。",
                            style = MaterialTheme.typography.bodySmall,
                            color = SecondaryText,
                        )
                    }

                    ExtensionKinds.TEXT -> {
                        SwitchRow(
                            title = "多行文本",
                            subtitle = "关闭时单行最多 200 字符且不允许换行；开启后多行最多 500 字符并保留换行。",
                            checked = draft.multiline,
                            enabled = true,
                            onCheckedChange = { onDraftChange(draft.copy(multiline = it)) },
                        )
                    }

                    ExtensionKinds.DATETIME -> {
                        Text(
                            text = "记录时使用日期选择器 + 时间选择器；分钟精度；允许未来时间。",
                            style = MaterialTheme.typography.bodySmall,
                            color = SecondaryText,
                        )
                    }

                    ExtensionKinds.SINGLE_SELECT, ExtensionKinds.MULTI_SELECT -> {
                        Text(
                            text = "选项（${draft.options.size}/${ExtensionLimits.MAX_CHILD_OPTIONS}）",
                            style = MaterialTheme.typography.titleSmall,
                            color = MainText,
                        )
                        Text(
                            text = "选项在设计时固定：记录时不可新增、改名或停用；顺序即设计顺序；至少 1 个、最多 ${ExtensionLimits.MAX_CHILD_OPTIONS} 个。",
                            style = MaterialTheme.typography.bodySmall,
                            color = SecondaryText,
                        )
                        draft.options.forEachIndexed { index, option ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                OutlinedTextField(
                                    value = option.label,
                                    onValueChange = { newLabel ->
                                        onDraftChange(
                                            draft.copy(
                                                options = draft.options.map { opt ->
                                                    if (opt.id == option.id) opt.copy(label = newLabel) else opt
                                                },
                                            )
                                        )
                                    },
                                    modifier = Modifier.weight(1f),
                                    label = { Text("选项 ${index + 1}") },
                                    placeholder = { Text("选项名称") },
                                    singleLine = true,
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                                )
                                IconButton(
                                    onClick = {
                                        onDraftChange(
                                            draft.copy(
                                                options = draft.options.filterNot { it.id == option.id },
                                            )
                                        )
                                    },
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Delete,
                                        contentDescription = "删除选项 ${index + 1}",
                                        tint = Danger,
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                        }
                        TextButton(
                            onClick = {
                                onDraftChange(draft.copy(options = draft.options + newOptionDraft()))
                            },
                            enabled = canAddOption,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Add,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("添加选项")
                        }
                        if (!canAddOption) {
                            Text(
                                text = "最多添加 ${ExtensionLimits.MAX_CHILD_OPTIONS} 个选项",
                                style = MaterialTheme.typography.bodySmall,
                                color = Danger,
                            )
                        }
                        if (errors.options != null) {
                            Text(
                                text = errors.options.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = Danger,
                            )
                        }
                    }

                    else -> Unit
                }

                if (errors.general != null) {
                    Text(
                        text = errors.general.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = Danger,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("完成", fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun SignedNumberField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    error: String?,
    hint: String,
    signDescription: String,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        placeholder = { Text(placeholder) },
        singleLine = true,
        isError = error != null,
        supportingText = {
            Text(
                text = error ?: hint,
                color = if (error != null) Danger else SecondaryText,
            )
        },
        trailingIcon = {
            IconButton(onClick = { onValueChange(toggleSign(value)) }) {
                Text(
                    text = "±",
                    style = MaterialTheme.typography.titleMedium,
                    color = PrimaryDark,
                )
            }
        },
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Decimal,
            imeAction = ImeAction.Next,
        ),
    )
}

@Composable
private fun DesignerBottomBar(
    saving: Boolean,
    label: String,
    onSave: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = CardBg,
        shadowElevation = 8.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
        ) {
            Button(
                onClick = onSave,
                enabled = !saving,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(horizontal = 16.dp),
            ) {
                if (saving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = Color.White,
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text("保存中…", style = MaterialTheme.typography.titleSmall)
                } else {
                    Text(label, style = MaterialTheme.typography.titleSmall)
                }
            }
        }
    }
}
