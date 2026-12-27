package com.healthmanager.app.ui.types

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.healthmanager.app.HealthApp
import com.healthmanager.app.domain.ExtensionLimits
import com.healthmanager.app.ui.components.ConfirmDialog
import com.healthmanager.app.ui.components.EmptyState
import com.healthmanager.app.ui.components.OnResume
import com.healthmanager.app.ui.keys.AddModeSection
import com.healthmanager.app.ui.keys.AmberText
import com.healthmanager.app.ui.keys.InfoBanner
import com.healthmanager.app.ui.keys.KeysTopBar
import com.healthmanager.app.ui.keys.NeutralTagBg
import com.healthmanager.app.ui.keys.SectionCard
import com.healthmanager.app.ui.keys.SwitchRow
import com.healthmanager.app.ui.keys.Tag
import com.healthmanager.app.ui.keys.requiredLabel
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
// Screen
// ---------------------------------------------------------------------------

/**
 * 扩展项目编辑 / 创建页（PRD 第 5 章）。
 *
 * - Create: `keyId == null` + `typeId` → uses the type library's current latest version to
 *   freeze a snapshot, saves via `addExtensionProject`, then the caller replaces this entry
 *   with the edit page for the new project.
 * - Edit: `keyId != null` → basic info, read-only source snapshot, upgrade area, draft
 *   dictionary items, record-time add mode; save writes everything at once via
 *   `saveExtensionProject`.
 */
@Composable
fun ExtensionProjectEditScreen(
    formId: String,
    keyId: String?,
    typeId: String?,
    onBack: () -> Unit,
    onCreated: (keyId: String) -> Unit,
    onSaved: () -> Unit,
    onDeleted: () -> Unit,
) {
    val viewModelKey = rememberSaveable(formId, keyId, typeId) { "extension_project_edit_${UUID.randomUUID()}" }
    val vm: ExtensionProjectEditViewModel = viewModel(
        key = viewModelKey,
        factory = viewModelFactory {
            initializer { ExtensionProjectEditViewModel(HealthApp.instance, formId, keyId, typeId) }
        },
    )
    val state by vm.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val currentOnBack by rememberUpdatedState(onBack)
    val currentOnCreated by rememberUpdatedState(onCreated)
    val currentOnSaved by rememberUpdatedState(onSaved)
    val currentOnDeleted by rememberUpdatedState(onDeleted)
    var showDiscard by remember { mutableStateOf(false) }

    val busy = state.busy
    val isEdit = state.isEdit
    val requestBack: () -> Unit = {
        when {
            busy -> Unit
            state.loading || state.loadError != null -> currentOnBack()
            vm.hasUnsavedChanges() -> showDiscard = true
            else -> currentOnBack()
        }
    }

    OnResume { vm.refreshOnResume() }
    LaunchedEffect(Unit) {
        vm.messages.collect { message -> snackbarHostState.showSnackbar(message) }
    }
    LaunchedEffect(Unit) {
        vm.events.collect { event ->
            when (event) {
                is ExtensionProjectEditEvent.Created -> currentOnCreated(event.keyId)
                ExtensionProjectEditEvent.Saved -> currentOnSaved()
                ExtensionProjectEditEvent.Deleted -> currentOnDeleted()
            }
        }
    }
    BackHandler { requestBack() }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = PageBg,
        topBar = { KeysTopBar(title = state.title, onBack = requestBack) },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            if (!state.loading && state.loadError == null) {
                ProjectSaveBottomBar(
                    saving = state.saving,
                    upgrading = state.upgrading,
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
                val snapshot = state.snapshot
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
                    if (isEdit) {
                        InfoBanner(
                            text = "项目名称、必填、填写提示、记录时新增设置与字典条目可修改；字段、子字段选项与数量可变由来源类型决定，只能通过升级更新。",
                            background = PrimarySoft,
                            contentColor = PrimaryDark,
                        )
                    } else if (snapshot != null) {
                        InfoBanner(
                            text = "将按「${snapshot.typeName}」当前 v${snapshot.typeVersion} 生成项目快照；加入后类型更新不会自动影响本项目。",
                            background = PrimarySoft,
                            contentColor = PrimaryDark,
                        )
                    }

                    // 1. Basic info
                    BasicInfoSection(
                        state = state,
                        busy = busy,
                        onNameChange = vm::onNameChange,
                        onHintChange = vm::onHintChange,
                        onRequiredChange = vm::onRequiredChange,
                    )

                    // 2. Read-only source type + snapshot
                    if (snapshot != null) {
                        SnapshotSection(snapshot = snapshot, isNew = state.isNew)
                    }
                    if (!isEdit && state.hasDictionary) {
                        InfoBanner(
                            text = "字典条目：新建项目时为空；创建后可在本项目编辑页添加条目，或在记录时按「记录时新增条目」设置新增。",
                            background = PrimarySoft,
                            contentColor = PrimaryDark,
                        )
                    }

                    // 3. Upgrade area
                    if (isEdit) {
                        UpgradeSection(
                            state = state,
                            busy = busy,
                            onUpgrade = vm::requestUpgrade,
                        )
                    }

                    // 4. Dictionary items (edit only; new projects start with an empty dictionary)
                    if (isEdit && state.hasDictionary && snapshot != null) {
                        DictionarySection(
                            state = state,
                            busy = busy,
                            onAdd = vm::requestAddItem,
                            onEdit = vm::requestEditItem,
                            onDisable = vm::requestDisableItem,
                            onRestore = vm::restoreItem,
                        )
                    }

                    // 5. Record-time add mode (only when the type has a dictionary field)
                    if (state.hasDictionary) {
                        AddModeSection(
                            noun = "条目",
                            mode = state.addMode,
                            enabled = !busy,
                            onSelect = vm::onAddModeChange,
                        )
                    }

                    // 6. Delete (edit only)
                    if (isEdit) {
                        DeleteProjectSection(
                            state = state,
                            busy = busy,
                            onDelete = vm::requestDelete,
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

    state.itemEditor?.let { editor ->
        val isNewItem = editor.itemId == null
        AlertDialog(
            onDismissRequest = vm::dismissItemEditor,
            shape = RoundedCornerShape(20.dp),
            containerColor = CardBg,
            title = {
                Text(
                    text = if (isNewItem) "添加条目" else "编辑条目",
                    style = MaterialTheme.typography.titleLarge,
                    color = MainText,
                )
            },
            text = {
                Column {
                    OutlinedTextField(
                        value = editor.name,
                        onValueChange = vm::onItemEditorNameChange,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(requiredLabel("条目名称")) },
                        placeholder = { Text("如：番茄炒蛋") },
                        singleLine = true,
                        isError = editor.error != null,
                        supportingText = {
                            Text(
                                text = editor.error
                                    ?: "1–20 个字符；项目内不可重名（含已停用，英文不区分大小写）",
                                color = if (editor.error != null) Danger else SecondaryText,
                            )
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "条目属于本项目，不写入类型库；保存项目后生效。",
                        style = MaterialTheme.typography.bodySmall,
                        color = SecondaryText,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = vm::submitItemEditor) {
                    Text(
                        text = if (isNewItem) "添加" else "保存",
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = vm::dismissItemEditor) { Text("取消") }
            },
        )
    }

    state.itemRenameConfirm?.let { confirm ->
        ConfirmDialog(
            title = "修改条目名称？",
            message = "将条目「${confirm.oldLabel}」改为「${confirm.newLabel}」。已有 ${confirm.usage} 条记录使用该条目，修改名称后历史记录将显示新名称。",
            confirmText = "确认修改",
            dismissText = "取消",
            onConfirm = vm::confirmItemRename,
            onDismiss = vm::dismissItemRename,
        )
    }

    state.itemDisableConfirm?.let { confirm ->
        ConfirmDialog(
            title = "停用条目「${confirm.name}」？",
            message = "已有 ${confirm.usage} 条记录使用该条目，停用后新记录不再可选；已有记录仍会显示并标注「已停用」；可在「已停用条目」中恢复。",
            confirmText = "停用",
            dismissText = "取消",
            onConfirm = vm::confirmDisableItem,
            onDismiss = vm::dismissItemDisable,
        )
    }

    if (state.upgradeDirtyPrompt) {
        AlertDialog(
            onDismissRequest = vm::dismissUpgradeDirtyPrompt,
            shape = RoundedCornerShape(20.dp),
            containerColor = CardBg,
            title = {
                Text("有未保存的修改", style = MaterialTheme.typography.titleLarge, color = MainText)
            },
            text = {
                Text(
                    text = "升级前需要先保存或放弃当前修改，再确认升级。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MainText,
                )
            },
            confirmButton = {
                TextButton(onClick = vm::saveAndUpgrade) {
                    Text("保存并升级", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = vm::discardAndUpgrade) {
                        Text("放弃并升级", color = Danger)
                    }
                    TextButton(onClick = vm::dismissUpgradeDirtyPrompt) { Text("取消") }
                }
            },
        )
    }

    state.upgradeConfirm?.let { confirm ->
        AlertDialog(
            onDismissRequest = vm::dismissUpgradeConfirm,
            shape = RoundedCornerShape(20.dp),
            containerColor = CardBg,
            title = {
                Text(confirm.title, style = MaterialTheme.typography.titleLarge, color = MainText)
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = confirm.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MainText,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = vm::confirmUpgrade) {
                    Text("升级", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = vm::dismissUpgradeConfirm) { Text("取消") }
            },
        )
    }

    state.deleteDialog?.let { dialog ->
        ConfirmDialog(
            title = "删除项目「${dialog.info.keyName}」？",
            message = deleteProjectMessage(dialog),
            confirmText = "删除项目",
            dismissText = "取消",
            danger = true,
            onConfirm = vm::confirmDelete,
            onDismiss = vm::dismissDeleteDialog,
        )
    }
}

// ---------------------------------------------------------------------------
// Sections
// ---------------------------------------------------------------------------

@Composable
private fun BasicInfoSection(
    state: ExtensionProjectEditUiState,
    busy: Boolean,
    onNameChange: (String) -> Unit,
    onHintChange: (String) -> Unit,
    onRequiredChange: (Boolean) -> Unit,
) {
    SectionCard(title = "基本信息") {
        OutlinedTextField(
            value = state.name,
            onValueChange = onNameChange,
            modifier = Modifier.fillMaxWidth(),
            label = { Text(requiredLabel("项目名称")) },
            placeholder = { Text("如：午餐菜品") },
            singleLine = true,
            enabled = !busy,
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
            placeholder = { Text("如：按实际菜品填写") },
            singleLine = true,
            enabled = !busy,
            isError = state.hintError != null,
            supportingText = {
                Text(
                    text = state.hintError ?: "0–40 个字符；显示在项目下方",
                    color = if (state.hintError != null) Danger else SecondaryText,
                )
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
        )
        Spacer(Modifier.height(8.dp))
        SwitchRow(
            title = "必填",
            subtitle = "开启后，记录页扩展项目至少 1 个有效行；关闭时为选填，可为 0 行。",
            checked = state.required,
            enabled = !busy,
            onCheckedChange = onRequiredChange,
        )
    }
}

@Composable
private fun SnapshotSection(
    snapshot: com.healthmanager.app.domain.ExtensionSnapshot,
    isNew: Boolean,
) {
    val dictField = snapshot.dictionaryField
    SectionCard(title = "来源类型与快照") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "来源类型：${snapshot.typeName}",
                style = MaterialTheme.typography.titleSmall,
                color = MainText,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(6.dp))
            Tag("v${snapshot.typeVersion}", PrimaryDark, PrimarySoft)
            if (snapshot.hasDictionary) {
                Spacer(Modifier.width(4.dp))
                Tag("含字典", PrimaryDark, PrimarySoft)
            } else {
                Spacer(Modifier.width(4.dp))
                Tag("无字典", SecondaryText, NeutralTagBg)
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (snapshot.variableRows) {
                "数量可变：开启（每条记录可添加 1–30 行；必填项目至少 1 个有效行，选填项目可为 0 行）"
            } else {
                "数量可变：关闭（每条记录固定 1 行；必填项目须完成该行，选填项目可留空）"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MainText,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "字段（${snapshot.fields.size} 个）",
            style = MaterialTheme.typography.titleSmall,
            color = MainText,
        )
        Spacer(Modifier.height(4.dp))
        ExtensionFieldPreview(fields = snapshot.fields)
        Spacer(Modifier.height(8.dp))
        if (dictField != null) {
            Text(
                text = "字典字段：「${dictField.label}」；记录时每行从项目字典选择 1 个条目。",
                style = MaterialTheme.typography.bodySmall,
                color = SecondaryText,
            )
        } else {
            InfoBanner(
                text = "本类型没有字典字段，记录时不能新增条目。",
                background = PrimarySoft,
                contentColor = PrimaryDark,
            )
        }
        Spacer(Modifier.height(8.dp))
        InfoBanner(
            text = "字段与子字段选项由类型设计决定；如需修改，请在类型库编辑并保存新版本；本项目满足条件时可升级。",
            background = PrimarySoft,
            contentColor = PrimaryDark,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (isNew) {
                "加入后按当前 v${snapshot.typeVersion} 生成快照；之后类型更新不会自动影响本项目；本项目无记录值时可升级到最新版；有记录值后不可升级。"
            } else {
                "快照在当前项目创建/升级时冻结；之后类型更新不会自动影响本项目；本项目无记录值时可升级到最新版；有记录值后不可升级。"
            },
            style = MaterialTheme.typography.bodySmall,
            color = SecondaryText,
        )
    }
}

@Composable
private fun UpgradeSection(
    state: ExtensionProjectEditUiState,
    busy: Boolean,
    onUpgrade: () -> Unit,
) {
    val info = state.upgradeInfo ?: return
    val latest = info.latestVersion
    when {
        !info.sourceInstalled -> {
            SectionCard(title = "版本与升级") {
                Text(
                    text = "当前使用 v${info.currentVersion}",
                    style = MaterialTheme.typography.titleSmall,
                    color = MainText,
                )
                Spacer(Modifier.height(6.dp))
                InfoBanner(
                    text = info.reason ?: "来源类型未安装，仅按快照使用；如需新版本，请新建项目",
                    background = AmberSoft,
                    contentColor = AmberText,
                )
            }
        }

        latest != null && latest < info.currentVersion -> {
            SectionCard(title = "版本与升级") {
                Text(
                    text = "当前使用 v${info.currentVersion}，本机类型库为 v$latest",
                    style = MaterialTheme.typography.titleSmall,
                    color = MainText,
                )
                Spacer(Modifier.height(6.dp))
                InfoBanner(
                    text = info.reason ?: "来源版本 v${info.currentVersion} 高于本机类型库 v$latest，无法升级",
                    background = AmberSoft,
                    contentColor = AmberText,
                )
            }
        }

        latest != null && latest > info.currentVersion -> {
            SectionCard(title = "版本与升级") {
                Text(
                    text = "当前使用 v${info.currentVersion}，类型库最新为 v$latest",
                    style = MaterialTheme.typography.titleSmall,
                    color = MainText,
                )
                Spacer(Modifier.height(6.dp))
                if (info.canUpgrade) {
                    Text(
                        text = "本项目没有记录值，可升级到最新版。升级后快照与字段按新版生效；升级不可逆，不提供降级或回滚。",
                        style = MaterialTheme.typography.bodySmall,
                        color = SecondaryText,
                    )
                    Spacer(Modifier.height(8.dp))
                    Button(
                        onClick = onUpgrade,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        if (state.upgrading) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = Color.White,
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text("升级中…")
                        } else {
                            Text("升级到最新版 v$latest")
                        }
                    }
                } else {
                    Text(
                        text = info.reason
                            ?: "已有 ${info.recordValueCount} 条记录包含该项目的值，不能升级；可新建项目使用最新版 v$latest",
                        style = MaterialTheme.typography.bodySmall,
                        color = Danger,
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {},
                        enabled = false,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                    ) {
                        Text("升级到最新版 v$latest")
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = "如要使用最新版，可在管理项目中新建另一个项目；原项目继续按当前快照使用。",
                        style = MaterialTheme.typography.bodySmall,
                        color = SecondaryText,
                    )
                }
            }
        }

        else -> Unit // already on the latest version → no upgrade area (PRD 5.4.1)
    }
}

@Composable
private fun DictionarySection(
    state: ExtensionProjectEditUiState,
    busy: Boolean,
    onAdd: () -> Unit,
    onEdit: (String) -> Unit,
    onDisable: (String) -> Unit,
    onRestore: (String) -> Unit,
) {
    val enabledItems = state.items.filter { !it.disabled }
    val disabledItems = state.items.filter { it.disabled }
    val canAdd = state.items.size < ExtensionLimits.MAX_ITEMS
    SectionCard(title = "字典条目") {
        Text(
            text = "每个项目独立维护；最多 ${ExtensionLimits.MAX_ITEMS} 条；条目只能停用，不能永久删除。本页的添加、改名、停用与恢复在保存项目后生效。",
            style = MaterialTheme.typography.bodySmall,
            color = SecondaryText,
        )
        if (state.itemsError != null) {
            Spacer(Modifier.height(6.dp))
            Text(state.itemsError, style = MaterialTheme.typography.bodySmall, color = Danger)
        }
        Spacer(Modifier.height(8.dp))
        if (enabledItems.isEmpty() && disabledItems.isEmpty()) {
            Text(
                text = "还没有条目",
                style = MaterialTheme.typography.bodyMedium,
                color = SecondaryText,
                modifier = Modifier.padding(vertical = 6.dp),
            )
            Text(
                text = "可点击下方「添加条目」，或在记录时按「记录时新增条目」设置新增。",
                style = MaterialTheme.typography.bodySmall,
                color = SecondaryText,
            )
        } else {
            enabledItems.forEach { item ->
                DictionaryItemRow(
                    item = item,
                    usage = state.usageByItemId[item.id] ?: 0,
                    isNewDraft = !state.usageByItemId.containsKey(item.id),
                    busy = busy,
                    onEdit = { onEdit(item.id) },
                    onToggle = { onDisable(item.id) },
                )
                HorizontalDivider(color = DividerColor)
            }
        }
        Spacer(Modifier.height(4.dp))
        TextButton(
            onClick = onAdd,
            enabled = canAdd && !busy,
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text("添加条目", style = MaterialTheme.typography.labelLarge)
        }
        if (!canAdd) {
            Text(
                text = "最多添加 ${ExtensionLimits.MAX_ITEMS} 条",
                style = MaterialTheme.typography.bodySmall,
                color = Danger,
            )
        }
        if (disabledItems.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = "已停用条目（${disabledItems.size}）",
                style = MaterialTheme.typography.titleSmall,
                color = MainText,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "已停用条目不出现在新记录选择器中；历史记录仍会显示并标注「已停用」；恢复后回到原顺序位置。",
                style = MaterialTheme.typography.bodySmall,
                color = SecondaryText,
            )
            Spacer(Modifier.height(4.dp))
            disabledItems.forEach { item ->
                DictionaryItemRow(
                    item = item,
                    usage = state.usageByItemId[item.id] ?: 0,
                    isNewDraft = !state.usageByItemId.containsKey(item.id),
                    busy = busy,
                    onEdit = { onEdit(item.id) },
                    onToggle = { onRestore(item.id) },
                )
                HorizontalDivider(color = DividerColor)
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = "条目只能停用，不能永久删除；改名或停用已被记录使用的条目时会先确认并显示使用数，保存项目后生效。",
            style = MaterialTheme.typography.bodySmall,
            color = SecondaryText,
        )
    }
}

@Composable
private fun DictionaryItemRow(
    item: ExtensionItemDraft,
    usage: Int,
    isNewDraft: Boolean,
    busy: Boolean,
    onEdit: () -> Unit,
    onToggle: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = item.name,
                style = MaterialTheme.typography.bodyLarge,
                color = if (item.disabled) SecondaryText else MainText,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (item.disabled) {
                Spacer(Modifier.width(8.dp))
                Tag("已停用", SecondaryText, NeutralTagBg)
            }
        }
        Text(
            text = when {
                isNewDraft -> "保存后生效"
                usage > 0 -> "已有 $usage 条记录使用"
                else -> "暂无记录使用"
            },
            style = MaterialTheme.typography.bodySmall,
            color = SecondaryText,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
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
                    text = if (item.disabled) "恢复" else "停用",
                    color = if (item.disabled) PrimaryDark else SecondaryText,
                )
            }
        }
    }
}

@Composable
private fun DeleteProjectSection(
    state: ExtensionProjectEditUiState,
    busy: Boolean,
    onDelete: () -> Unit,
) {
    SectionCard(title = "删除项目") {
        Text(
            text = "删除后无法恢复：将移除该项目在所有记录中的内容，并删除项目配置与快照（含项目字典条目，如有）；来源类型不会被删除。建议先导出备份。",
            style = MaterialTheme.typography.bodySmall,
            color = SecondaryText,
        )
        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = onDelete,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Danger),
            border = BorderStroke(1.dp, Danger.copy(alpha = 0.6f)),
        ) {
            Text("删除项目")
        }
    }
}

@Composable
private fun ProjectSaveBottomBar(
    saving: Boolean,
    upgrading: Boolean,
    deleting: Boolean,
    onSave: () -> Unit,
) {
    val busy = saving || upgrading || deleting
    val label = when {
        saving -> "保存中…"
        upgrading -> "升级中…"
        deleting -> "处理中…"
        else -> "保存项目"
    }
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
                enabled = !busy,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(horizontal = 16.dp),
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = Color.White,
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(label, style = MaterialTheme.typography.titleSmall)
                } else {
                    Text(label, style = MaterialTheme.typography.titleSmall)
                }
            }
        }
    }
}

private fun deleteProjectMessage(dialog: DeleteProjectDialogState): String = buildString {
    val info = dialog.info
    append("将删除该项目配置与快照")
    if (info.itemCount > 0) append("、${info.itemCount} 条字典条目")
    if (info.recordCount > 0) {
        append("，并移除 ${info.recordCount} 条记录中的该项目内容")
    } else {
        append("；当前没有记录包含该项目内容")
    }
    append("；删除后无法恢复。建议先导出备份。")
    if (!dialog.sourceInstalled) {
        append("\n\n来源类型未安装，本项目按快照使用；删除本项目不影响类型库。")
    } else if (dialog.otherProjectUsingType > 0) {
        append("\n\n来源类型「${dialog.typeName ?: "扩展类型"}」仍被其他 ${dialog.otherProjectUsingType} 个项目使用，删除本项目不影响其他项目及来源类型。")
    } else {
        append("\n\n来源类型不会被删除；删除本项目后，如无其他项目使用该类型，可在类型库中删除。")
    }
}
