package com.healthmanager.app.ui.keys

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Medication
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.healthmanager.app.HealthApp
import com.healthmanager.app.data.KeyDeleteInfo
import com.healthmanager.app.domain.KeyTypes
import com.healthmanager.app.domain.OptionDraft
import com.healthmanager.app.domain.OptionManagement
import com.healthmanager.app.ui.components.ConfirmDialog
import com.healthmanager.app.ui.components.EmptyState
import com.healthmanager.app.ui.theme.AmberSoft
import com.healthmanager.app.ui.theme.CardBg
import com.healthmanager.app.ui.theme.Danger
import com.healthmanager.app.ui.theme.DividerColor
import com.healthmanager.app.ui.theme.MainText
import com.healthmanager.app.ui.theme.PageBg
import com.healthmanager.app.ui.theme.Primary
import com.healthmanager.app.ui.theme.PrimaryDark
import com.healthmanager.app.ui.theme.PrimarySoft
import com.healthmanager.app.ui.theme.SecondaryText
import java.util.UUID

// ---------------------------------------------------------------------------
// Public entry point
// ---------------------------------------------------------------------------

/**
 * 「添加项目 / 编辑项目」页（基础类型与内置药品明细）。
 *
 * 未保存修改保护（PRD 8.4）：加载完成后由 ViewModel 记录初始快照，名称、类型或选项草稿
 * （添加/改名/停用/恢复）与快照不一致时视为 dirty。顶栏返回与系统返回在 dirty 时先弹出
 * 「放弃未保存的内容？」（继续编辑 / 放弃）；保存成功、删除成功直接返回；保存或删除进行中
 * 忽略返回。选项改动在保存项目前始终只是草稿，原有「保存项目后生效」逻辑不变。
 *
 * @param keyId `null` to create a new key, otherwise the id of the key being edited.
 * @param initialType optional preset type when coming from the add-project type picker.
 * @param onManageDrugs invoked by 「管理药品与快捷组合」; only enabled for an existing drug-detail key.
 * @param onDone optional callback after a successful save/delete; defaults to [onBack].
 *   The app uses it to land on 「管理项目」 even when the editor was opened from the type picker.
 */
@Composable
fun KeyEditScreen(
    formId: String,
    keyId: String?,
    initialType: String? = null,
    onBack: () -> Unit,
    onManageDrugs: () -> Unit,
    onDone: (() -> Unit)? = null,
) {
    val viewModelKey = rememberSaveable(formId, keyId, initialType) { "key_edit_${UUID.randomUUID()}" }
    val vm: KeyEditViewModel = viewModel(
        key = viewModelKey,
        factory = viewModelFactory {
            initializer { KeyEditViewModel(HealthApp.instance, formId, keyId, initialType) }
        },
    )
    val state by vm.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val currentOnBack by rememberUpdatedState(onBack)
    val currentOnDone by rememberUpdatedState(onDone)
    var optionEditor by remember { mutableStateOf<OptionEditorState?>(null) }
    var showDiscard by remember { mutableStateOf(false) }

    val isEditing = keyId != null
    val busy = state.saving || state.deleting
    val showDeleteAction = isEditing && !state.loading && state.loadError == null

    // PRD 8.4: leaving with unsaved changes asks「放弃未保存的内容？」first. Save/delete
    // completions arrive through KeyEditEvent.CLOSE and call onBack directly (no prompt);
    // while a save/delete is running, back is ignored so the transaction is not cancelled.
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
        vm.events.collect { event ->
            if (event == KeyEditEvent.CLOSE) {
                val done = currentOnDone
                if (done != null) done() else currentOnBack()
            }
        }
    }
    // System back uses the same path as the top-bar back button (including the discard prompt).
    BackHandler { requestBack() }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = PageBg,
        topBar = {
            KeysTopBar(
                title = if (isEditing) "编辑项目" else "添加项目",
                onBack = requestBack,
                actions = {
                    if (showDeleteAction) {
                        TextButton(
                            onClick = { vm.requestDelete() },
                            enabled = !busy,
                        ) {
                            Text(
                                text = "删除项目",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (busy) Danger.copy(alpha = 0.4f) else Danger,
                            )
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (!state.loading && state.loadError == null) {
                KeyEditBottomBar(
                    saving = state.saving,
                    deleting = state.deleting,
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
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (state.formName.isNotBlank()) {
                        Text(
                            text = "表单：${state.formName}",
                            style = MaterialTheme.typography.bodySmall,
                            color = SecondaryText,
                            modifier = Modifier.padding(horizontal = 2.dp),
                        )
                    }
                    TypeSection(
                        state = state,
                        busy = busy,
                        onSelectType = vm::selectType,
                    )
                    BasicInfoSection(
                        state = state,
                        onNameChange = vm::onNameChange,
                        onHintChange = vm::onHintChange,
                        onRequiredChange = vm::onRequiredChange,
                    )
                    when (state.type) {
                        KeyTypes.NUMBER -> NumberSection(
                            state = state,
                            onUnitChange = vm::onUnitChange,
                            onMinChange = vm::onMinChange,
                            onMaxChange = vm::onMaxChange,
                        )

                        KeyTypes.TEXT -> TextSection(
                            state = state,
                            onMultilineChange = vm::onMultilineChange,
                        )

                        KeyTypes.SINGLE_SELECT, KeyTypes.MULTI_SELECT -> OptionsSection(
                            state = state,
                            busy = busy,
                            onAdd = { optionEditor = OptionEditorState() },
                            onEdit = { option ->
                                optionEditor = OptionEditorState(optionId = option.id, label = option.label)
                            },
                            onDisable = vm::requestDisableOption,
                            onRestore = vm::restoreOption,
                            onMoveUp = { optionId -> vm.moveOption(optionId, up = true) },
                            onMoveDown = { optionId -> vm.moveOption(optionId, up = false) },
                            onDelete = vm::requestDeleteOption,
                        )

                        KeyTypes.DRUG_ITEMS -> DrugSection(
                            state = state,
                            busy = busy,
                            onManageDrugs = onManageDrugs,
                        )

                        KeyTypes.DATETIME -> Unit
                    }
                    if (state.type == KeyTypes.SINGLE_SELECT || state.type == KeyTypes.MULTI_SELECT) {
                        AddModeSection(
                            noun = "选项",
                            mode = state.addMode,
                            enabled = !busy,
                            onSelect = vm::onAddModeChange,
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
    }

    // -----------------------------------------------------------------------
    // Dialogs
    // -----------------------------------------------------------------------

    state.saveConfirm?.let { confirm ->
        ConfirmDialog(
            title = confirm.title,
            message = confirm.message,
            confirmText = "确认保存",
            dismissText = "取消",
            onConfirm = vm::confirmSave,
            onDismiss = vm::dismissSaveConfirm,
        )
    }

    state.deleteDialog?.let { info ->
        ConfirmDialog(
            title = "删除项目「${info.keyName}」？",
            message = deleteMessage(info),
            confirmText = "删除项目",
            dismissText = "取消",
            danger = true,
            onConfirm = vm::confirmDelete,
            onDismiss = vm::dismissDeleteDialog,
        )
    }

    state.optionDisableConfirm?.let { confirm ->
        ConfirmDialog(
            title = "停用选项「${confirm.label}」？",
            message = "已有 ${confirm.usage} 条记录使用该选项。停用后，新记录不再可选；已有记录仍会显示该选项，可在『已停用选项』中恢复。",
            confirmText = "停用",
            dismissText = "取消",
            onConfirm = vm::confirmDisableOption,
            onDismiss = vm::dismissOptionDisable,
        )
    }

    state.optionRenameConfirm?.let { confirm ->
        ConfirmDialog(
            title = "修改选项名称？",
            message = "将选项「${confirm.oldLabel}」改为「${confirm.newLabel}」。已有 ${confirm.usage} 条记录使用该选项，修改名称后历史记录将显示新名称。",
            confirmText = "确认修改",
            dismissText = "取消",
            onConfirm = vm::confirmOptionRename,
            onDismiss = vm::dismissOptionRename,
        )
    }

    state.optionDeleteConfirm?.let { confirm ->
        when {
            confirm.usage <= 0 -> ConfirmDialog(
                title = "删除选项「${confirm.label}」？",
                message = "该选项未被任何记录使用。删除后保存项目生效；保存前可取消返回。",
                confirmText = "删除",
                dismissText = "取消",
                danger = true,
                onConfirm = vm::confirmOptionDelete,
                onDismiss = vm::dismissOptionDelete,
            )

            confirm.enabled -> ConfirmDialog(
                title = "无法删除选项「${confirm.label}」",
                message = "已有 ${confirm.usage} 条记录使用该选项。删除后历史记录将无法显示该选项；可改为停用：历史记录仍显示并标注「已停用」，之后可恢复。",
                confirmText = "改为停用",
                dismissText = "取消",
                onConfirm = vm::confirmOptionDelete,
                onDismiss = vm::dismissOptionDelete,
            )

            else -> ConfirmDialog(
                title = "无法删除选项「${confirm.label}」",
                message = "已有 ${confirm.usage} 条记录使用该选项，不能删除；该选项已停用，历史记录仍可正常显示。",
                confirmText = "知道了",
                dismissText = "关闭",
                onConfirm = vm::confirmOptionDelete,
                onDismiss = vm::dismissOptionDelete,
            )
        }
    }

    optionEditor?.let { editor ->
        OptionEditorDialog(
            editor = editor,
            onLabelChange = { label -> optionEditor = editor.copy(label = label, error = null) },
            onDismiss = { optionEditor = null },
            onConfirm = {
                val others = state.options.filter { it.id != editor.optionId }
                val error = validateOptionLabel(editor.label, others)
                if (error != null) {
                    optionEditor = editor.copy(error = error)
                } else {
                    if (editor.optionId == null) {
                        vm.addOption(editor.label)
                    } else {
                        vm.renameOption(editor.optionId, editor.label)
                    }
                    optionEditor = null
                }
            },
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
// Sections
// ---------------------------------------------------------------------------

@Composable
private fun TypeSection(
    state: KeyEditUiState,
    busy: Boolean,
    onSelectType: (String) -> Unit,
) {
    SectionCard(title = "项目类型") {
        if (state.keyId == null) {
            Text(
                text = "选择项目类型；类型创建后不可修改，如需更换请删除该项目后重新添加。",
                style = MaterialTheme.typography.bodySmall,
                color = SecondaryText,
            )
            Spacer(Modifier.height(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                KeyTypes.BASE_AND_DRUG.chunked(2).forEach { rowTypes ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        rowTypes.forEach { type ->
                            val blocked = type == KeyTypes.DRUG_ITEMS && state.otherDrugKeyExists
                            TypeOptionCard(
                                type = type,
                                selected = state.type == type,
                                enabled = !blocked,
                                blockedNote = if (blocked) "每个表单最多一个药品明细项目" else null,
                                onClick = { if (!busy) onSelectType(type) },
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight(),
                            )
                        }
                        if (rowTypes.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
            state.typeError?.let { error ->
                Spacer(Modifier.height(6.dp))
                Text(error, style = MaterialTheme.typography.bodySmall, color = Danger)
            }
            if (state.type == KeyTypes.DATETIME) {
                Spacer(Modifier.height(10.dp))
                if (state.willBeFirstDatetime) {
                    InfoBanner(
                        text = "这是本表单的第一个日期时间项目：保存后将自动设为记录时间项目并必填；可在编辑表单中修改。",
                        background = AmberSoft,
                        contentColor = AmberText,
                    )
                } else {
                    InfoBanner(
                        text = "本表单已有日期时间项目，新增的日期时间项目不会自动设为记录时间项目；如需指定，请在编辑表单中选择。",
                        background = PrimarySoft,
                        contentColor = PrimaryDark,
                    )
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Tag(KeyTypes.label(state.type), PrimaryDark, PrimarySoft)
                Spacer(Modifier.width(8.dp))
                Text(
                    text = keyTypeDescription(state.type),
                    style = MaterialTheme.typography.bodySmall,
                    color = SecondaryText,
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                text = "类型创建后不可修改；如需更换类型，请删除该项目后重新添加（注意会删除该项目及其记录内容）。",
                style = MaterialTheme.typography.bodySmall,
                color = SecondaryText,
            )
            if (state.type == KeyTypes.DATETIME) {
                Spacer(Modifier.height(10.dp))
                val message = when {
                    state.isCurrentTimeKey ->
                        "该项目当前是记录时间项目：必须必填且不可取消；记录列表排序、日期筛选、趋势与导出均使用该时间。可在编辑表单中更换或取消。"

                    state.formTimeKeyId == null ->
                        "本表单尚未指定记录时间项目；该项目不会自动设为记录时间项目，如需用于排序、筛选与趋势，请在编辑表单中选择。"

                    else ->
                        "该项目不是记录时间项目；如需用于排序、筛选与趋势，请在编辑表单中指定。"
                }
                val isTimeKey = state.isCurrentTimeKey
                InfoBanner(
                    text = message,
                    background = if (isTimeKey) AmberSoft else PrimarySoft,
                    contentColor = if (isTimeKey) AmberText else PrimaryDark,
                )
            }
        }
    }
}

@Composable
private fun TypeOptionCard(
    type: String,
    selected: Boolean,
    enabled: Boolean,
    blockedNote: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(14.dp)
    val background = when {
        selected && enabled -> PrimarySoft
        enabled -> CardBg
        else -> SoftCardBg
    }
    val borderColor = if (selected && enabled) Primary else DividerColor
    Column(
        modifier = modifier
            .clip(shape)
            .background(background)
            .border(if (selected && enabled) 1.5.dp else 1.dp, borderColor, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = KeyTypes.label(type),
                style = MaterialTheme.typography.titleSmall,
                color = when {
                    selected && enabled -> PrimaryDark
                    enabled -> MainText
                    else -> SecondaryText.copy(alpha = 0.7f)
                },
                modifier = Modifier.weight(1f),
            )
            if (selected && enabled) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = "已选择",
                    tint = Primary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = blockedNote ?: keyTypeDescription(type),
            style = MaterialTheme.typography.bodySmall,
            color = if (blockedNote != null) Danger.copy(alpha = 0.8f) else SecondaryText,
        )
    }
}

@Composable
private fun BasicInfoSection(
    state: KeyEditUiState,
    onNameChange: (String) -> Unit,
    onHintChange: (String) -> Unit,
    onRequiredChange: (Boolean) -> Unit,
) {
    val requiredSubtitle = when {
        state.isCurrentTimeKey -> "该项目是记录时间项目，必须必填且不可取消；可在编辑表单中更换或取消记录时间项目。"
        state.willBeFirstDatetime -> "保存后自动设为记录时间项目，必填且不可取消；可在编辑表单中修改。"
        else -> "开启后，保存记录时必须填写该项目；关闭时为选填。"
    }
    SectionCard(title = "基本信息") {
        OutlinedTextField(
            value = state.name,
            onValueChange = onNameChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(requiredLabel("项目名称")) },
            placeholder = { Text("如：高压值") },
            singleLine = true,
            isError = state.nameError != null,
            supportingText = {
                Text(
                    text = state.nameError ?: "1–20 个字符；表单内不可重名（英文不区分大小写）",
                    color = if (state.nameError != null) Danger else SecondaryText,
                )
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        )
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = state.hint,
            onValueChange = onHintChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("填写提示（选填）") },
            placeholder = { Text("如：静坐 5 分钟后测量") },
            singleLine = true,
            isError = state.hintError != null,
            supportingText = {
                Text(
                    text = state.hintError ?: "0–40 个字符；显示在输入框内或项目下方",
                    color = if (state.hintError != null) Danger else SecondaryText,
                )
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        )
        Spacer(Modifier.height(8.dp))
        SwitchRow(
            title = "必填",
            subtitle = requiredSubtitle,
            checked = state.effectiveRequired,
            enabled = !state.requiredLocked && !state.saving && !state.deleting,
            onCheckedChange = onRequiredChange,
        )
    }
}

@Composable
private fun NumberSection(
    state: KeyEditUiState,
    onUnitChange: (String) -> Unit,
    onMinChange: (String) -> Unit,
    onMaxChange: (String) -> Unit,
) {
    SectionCard(title = "数字设置") {
        OutlinedTextField(
            value = state.unit,
            onValueChange = onUnitChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("单位（选填）") },
            placeholder = { Text("如：mmHg") },
            singleLine = true,
            isError = state.unitError != null,
            supportingText = {
                Text(
                    text = state.unitError ?: "0–16 个字符；显示在输入框右侧、记录展示与导出中",
                    color = if (state.unitError != null) Danger else SecondaryText,
                )
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        )
        Spacer(Modifier.height(6.dp))
        BoundField(
            value = state.minText,
            onValueChange = onMinChange,
            label = "最小值（选填）",
            placeholder = "留空表示不限",
            error = state.minError,
        )
        Spacer(Modifier.height(6.dp))
        BoundField(
            value = state.maxText,
            onValueChange = onMaxChange,
            label = "最大值（选填）",
            placeholder = "留空表示不限",
            error = state.maxError,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "留空表示使用全局范围（-999999 至 999999）；最多 2 位小数；最小值不得大于最大值。可点击输入框右侧「±」切换正负号。",
            style = MaterialTheme.typography.bodySmall,
            color = SecondaryText,
        )
    }
}

@Composable
private fun BoundField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    error: String?,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        placeholder = { Text(placeholder) },
        singleLine = true,
        isError = error != null,
        supportingText = if (error != null) {
            { Text(text = error, color = Danger) }
        } else {
            null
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
private fun TextSection(
    state: KeyEditUiState,
    onMultilineChange: (Boolean) -> Unit,
) {
    SectionCard(title = "文本设置") {
        SwitchRow(
            title = "多行文本",
            subtitle = "关闭时单行最多 200 字符且不允许换行；开启后多行最多 500 字符并保留换行。切换不影响已有数据。",
            checked = state.multiline,
            enabled = !state.saving && !state.deleting,
            onCheckedChange = onMultilineChange,
        )
    }
}

@Composable
private fun OptionsSection(
    state: KeyEditUiState,
    busy: Boolean,
    onAdd: () -> Unit,
    onEdit: (OptionDraft) -> Unit,
    onDisable: (String) -> Unit,
    onRestore: (String) -> Unit,
    onMoveUp: (String) -> Unit,
    onMoveDown: (String) -> Unit,
    onDelete: (String) -> Unit,
) {
    val enabledOptions = state.options.filter { !it.disabled }
    val disabledOptions = state.options.filter { it.disabled }
    val limitReached = state.options.size >= OptionManagement.MAX_OPTIONS
    val canAdd = !busy && !limitReached

    SectionCard(title = "选项") {
        Text(
            text = "选项按当前顺序展示；同一项目内选项名称不可重复（含已停用，英文不区分大小写）。可用上移/下移调整启用选项顺序；未被记录使用的选项可删除，已被记录使用的选项只能停用/恢复。记录页选择器中也可按「记录时新增选项」设置新增选项。本页的添加、改名、停用、恢复、删除与排序在保存项目后生效。",
            style = MaterialTheme.typography.bodySmall,
            color = SecondaryText,
        )
        if (state.optionsError != null) {
            Spacer(Modifier.height(6.dp))
            Text(state.optionsError, style = MaterialTheme.typography.bodySmall, color = Danger)
        }
        Spacer(Modifier.height(8.dp))
        if (enabledOptions.isEmpty() && disabledOptions.isEmpty()) {
            Text(
                text = "还没有选项，添加后记录时即可选择。",
                style = MaterialTheme.typography.bodyMedium,
                color = SecondaryText,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        }
        enabledOptions.forEachIndexed { index, option ->
            OptionRow(
                option = option,
                isRestore = false,
                busy = busy,
                canMoveUp = !busy && index > 0,
                canMoveDown = !busy && index < enabledOptions.lastIndex,
                onEdit = { onEdit(option) },
                onToggle = { onDisable(option.id) },
                onMoveUp = { onMoveUp(option.id) },
                onMoveDown = { onMoveDown(option.id) },
                onDelete = { onDelete(option.id) },
            )
            HorizontalDivider(color = DividerColor)
        }
        Spacer(Modifier.height(2.dp))
        TextButton(
            onClick = onAdd,
            enabled = canAdd,
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text("添加选项", style = MaterialTheme.typography.labelLarge)
        }
        if (limitReached) {
            Text(
                text = "每个项目最多 ${OptionManagement.MAX_OPTIONS} 个选项。",
                style = MaterialTheme.typography.bodySmall,
                color = Danger,
            )
        }
        if (disabledOptions.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "已停用选项（${disabledOptions.size}）",
                style = MaterialTheme.typography.titleSmall,
                color = MainText,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "已停用选项不出现在新记录中；历史记录仍会显示并标注「已停用」；恢复后回到原顺序位置。",
                style = MaterialTheme.typography.bodySmall,
                color = SecondaryText,
            )
            Spacer(Modifier.height(4.dp))
            disabledOptions.forEach { option ->
                OptionRow(
                    option = option,
                    isRestore = true,
                    busy = busy,
                    canMoveUp = false,
                    canMoveDown = false,
                    onEdit = { onEdit(option) },
                    onToggle = { onRestore(option.id) },
                    onMoveUp = {},
                    onMoveDown = {},
                    onDelete = { onDelete(option.id) },
                )
                HorizontalDivider(color = DividerColor)
            }
        }
    }
}

@Composable
private fun OptionRow(
    option: OptionDraft,
    isRestore: Boolean,
    busy: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onEdit: () -> Unit,
    onToggle: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = option.label,
                style = MaterialTheme.typography.bodyLarge,
                color = if (option.disabled) SecondaryText else MainText,
                modifier = Modifier.weight(1f),
            )
            if (option.disabled) {
                Spacer(Modifier.width(8.dp))
                Tag("已停用", SecondaryText, NeutralTagBg)
            } else {
                IconButton(
                    onClick = onMoveUp,
                    enabled = !busy && canMoveUp,
                ) {
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowUp,
                        contentDescription = "上移选项「${option.label}」",
                        tint = if (!busy && canMoveUp) PrimaryDark else SecondaryText.copy(alpha = 0.35f),
                    )
                }
                IconButton(
                    onClick = onMoveDown,
                    enabled = !busy && canMoveDown,
                ) {
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowDown,
                        contentDescription = "下移选项「${option.label}」",
                        tint = if (!busy && canMoveDown) PrimaryDark else SecondaryText.copy(alpha = 0.35f),
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(
                onClick = onEdit,
                enabled = !busy,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text("编辑")
            }
            TextButton(
                onClick = onToggle,
                enabled = !busy,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text(
                    text = if (isRestore) "恢复" else "停用",
                    color = when {
                        busy -> if (isRestore) PrimaryDark.copy(alpha = 0.38f) else SecondaryText.copy(alpha = 0.38f)
                        isRestore -> PrimaryDark
                        else -> SecondaryText
                    },
                )
            }
            TextButton(
                onClick = onDelete,
                enabled = !busy,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text("删除", color = if (busy) Danger.copy(alpha = 0.38f) else Danger)
            }
        }
    }
}

@Composable
private fun DrugSection(
    state: KeyEditUiState,
    busy: Boolean,
    onManageDrugs: () -> Unit,
) {
    val isNew = state.keyId == null
    SectionCard(title = "药品与快捷组合") {
        Text(
            text = "药品字典与快捷组合在药品管理中维护",
            style = MaterialTheme.typography.bodyMedium,
            color = MainText,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "本项目只决定每条记录中的药品行（选药 + 数量），此处不配置选项或默认数量。",
            style = MaterialTheme.typography.bodySmall,
            color = SecondaryText,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "药品明细在记录时新增的药品始终保存到本表单药品字典，不提供「仅本次」或「不允许」。",
            style = MaterialTheme.typography.bodySmall,
            color = SecondaryText,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "删除本项目会同时删除本表单的药品字典与全部快捷组合，并移除所有记录中的药品行。",
            style = MaterialTheme.typography.bodySmall,
            color = SecondaryText,
        )
        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            onClick = onManageDrugs,
            enabled = !isNew && !busy,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Medication,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text("管理药品与快捷组合")
        }
        if (isNew) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "请先保存本项目，再管理药品与快捷组合。",
                style = MaterialTheme.typography.bodySmall,
                color = SecondaryText,
            )
        }
    }
}

@Composable
private fun KeyEditBottomBar(
    saving: Boolean,
    deleting: Boolean,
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
                enabled = !saving && !deleting,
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
                    Text("保存项目", style = MaterialTheme.typography.titleSmall)
                }
            }
        }
    }
}

@Composable
private fun OptionEditorDialog(
    editor: OptionEditorState,
    onLabelChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val isNew = editor.optionId == null
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(20.dp),
        containerColor = CardBg,
        title = {
            Text(
                text = if (isNew) "添加选项" else "编辑选项",
                style = MaterialTheme.typography.titleLarge,
                color = MainText,
            )
        },
        text = {
            OutlinedTextField(
                value = editor.label,
                onValueChange = onLabelChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text(requiredLabel("选项名称")) },
                placeholder = { Text("如：晨起") },
                singleLine = true,
                isError = editor.error != null,
                supportingText = {
                    Text(
                        text = editor.error ?: "1–20 个字符；项目内不可重名（含已停用，英文不区分大小写）",
                        color = if (editor.error != null) Danger else SecondaryText,
                    )
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    text = if (isNew) "添加" else "保存",
                    fontWeight = FontWeight.SemiBold,
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

private fun deleteMessage(info: KeyDeleteInfo): String = buildString {
    append("将删除该项目及所有记录中的对应内容，删除后无法恢复。")
    if (info.recordCount > 0) {
        append("\n\n已有 ${info.recordCount} 条记录包含该项目内容。")
    }
    if (info.isTimeKey) {
        append("\n\n该项目是记录时间项目，删除后排序与筛选将改用记录创建时间。")
    }
    if (info.isDrugKey) {
        append("\n\n将同时删除本表单的药品字典（${info.drugCount} 种药）与快捷组合（${info.comboCount} 个），并移除所有记录中的药品行。")
    }
}
