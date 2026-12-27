package com.healthmanager.app.ui.record

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.healthmanager.app.HealthApp
import com.healthmanager.app.data.db.DrugEntity
import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.data.db.OptionEntity
import com.healthmanager.app.domain.DrugLogic
import com.healthmanager.app.domain.ExtensionKinds
import com.healthmanager.app.domain.ExtensionLogic
import com.healthmanager.app.domain.FieldRules
import com.healthmanager.app.domain.KeyTypes
import com.healthmanager.app.domain.TimeUtils
import com.healthmanager.app.ui.components.BackIconButton
import com.healthmanager.app.ui.components.ConfirmDialog
import com.healthmanager.app.ui.components.EmptyState
import com.healthmanager.app.ui.components.OnResume
import com.healthmanager.app.ui.components.showDateTimePicker
import com.healthmanager.app.ui.theme.Amber
import com.healthmanager.app.ui.theme.AmberSoft
import com.healthmanager.app.ui.theme.Coral
import com.healthmanager.app.ui.theme.Danger
import com.healthmanager.app.ui.theme.DangerSoft
import com.healthmanager.app.ui.theme.DividerColor
import com.healthmanager.app.ui.theme.MainText
import com.healthmanager.app.ui.theme.PageBg
import com.healthmanager.app.ui.theme.Primary
import com.healthmanager.app.ui.theme.PrimaryDark
import com.healthmanager.app.ui.theme.PrimarySoft
import com.healthmanager.app.ui.theme.SecondaryText
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private data class ErrorAnchor(val index: Int, val rowId: String? = null)

/**
 * One-shot request for the drug section to bring its first errored row into view after a failed
 * save: the error tick that triggered it plus the drug row ID to reveal.
 */
private data class DrugRevealRequest(val errorTick: Int, val rowId: String)

/**
 * Index (in LazyColumn order) of the first error to focus after a failed save, or null.
 * [ErrorAnchor.rowId] is set when the first error belongs to an extension row or a drug row, so
 * only that row reveals its first errored field after the list scrolls to the section.
 */
private fun firstErrorAnchor(state: RecordEditUiState, hasCopyBanner: Boolean): ErrorAnchor? {
    var index = 0
    if (hasCopyBanner) index++
    val generalIndex = if (state.generalError != null) index++ else -1
    var firstError: ErrorAnchor? = null
    state.keys.forEach { key ->
        if (key.type == KeyTypes.EXTENSION && ExtensionLogic.snapshotOf(key) != null) {
            val variableRows = ExtensionLogic.snapshotOf(key)?.variableRows == true
            val headerIndex = index++
            val rows = state.draft.extensionRows[key.id].orEmpty()
            var firstRowError: ErrorAnchor? = null
            rows.forEach { row ->
                val rowIndex = index++
                if (firstRowError == null && (
                        state.extensionRowErrors.containsKey(row.id) ||
                            state.extensionFieldErrors.keys.any { it.startsWith("${row.id}::") }
                        )
                ) {
                    firstRowError = ErrorAnchor(rowIndex, row.id)
                }
            }
            if (variableRows) index++ // section footer
            if (firstError == null) {
                firstError = when {
                    state.errors.containsKey(key.id) -> ErrorAnchor(headerIndex)
                    firstRowError != null -> firstRowError
                    else -> null
                }
            }
        } else {
            val keyIndex = index++
            if (firstError == null && (
                    state.errors.containsKey(key.id) ||
                        (key.type == KeyTypes.DRUG_ITEMS && state.rowErrors.isNotEmpty())
                    )
            ) {
                // Drug rows all live in one tall LazyColumn item; point at the first errored row so
                // the row itself can be brought into view after the section header scroll.
                val firstRowId = if (key.type == KeyTypes.DRUG_ITEMS) {
                    state.draft.drugRows.firstOrNull { state.rowErrors.containsKey(it.id) }?.id
                } else {
                    null
                }
                firstError = ErrorAnchor(keyIndex, firstRowId)
            }
        }
    }
    return firstError ?: generalIndex.takeIf { it >= 0 }?.let { ErrorAnchor(it) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordEditScreen(
    formId: String,
    recordId: String?,
    copyFromId: String?,
    onBack: () -> Unit,
    onSaved: (recordId: String, isNew: Boolean) -> Unit,
    onOpenDrugs: () -> Unit,
    onOpenProjectEdit: ((keyId: String) -> Unit)? = null,
) {
    val vm: RecordEditViewModel = viewModel(
        key = "record-edit-$formId-${recordId ?: "new"}-${copyFromId ?: ""}",
        factory = object : androidx.lifecycle.ViewModelProvider.Factory {
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                @Suppress("UNCHECKED_CAST")
                return RecordEditViewModel(HealthApp.instance, formId, recordId, copyFromId) as T
            }
        },
    )
    val state by vm.state
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    var showDiscard by remember { mutableStateOf(false) }
    var showDrugsDiscard by remember { mutableStateOf(false) }
    var pendingProjectEditKeyId by remember { mutableStateOf<String?>(null) }
    var showProjectEditTip by remember { mutableStateOf(false) }
    var pickerRowId by remember { mutableStateOf<String?>(null) }
    var comboDialog by remember { mutableStateOf(false) }
    var optionPickerKeyId by remember { mutableStateOf<String?>(null) }
    var extensionPicker by remember { mutableStateOf<ExtensionPickerTarget?>(null) }
    var fixedPicker by remember { mutableStateOf<FixedPickerTarget?>(null) }
    var savedHandled by remember { mutableStateOf(false) }
    // Set once the list has scrolled to the first errored section when that section is the drug
    // table, so the first errored drug row can reveal itself inside the tall section item.
    var drugRevealRequest by remember { mutableStateOf<DrugRevealRequest?>(null) }
    val copyBannerShown = state.isCopy && state.copySourceMs != null
    val errorAnchor = firstErrorAnchor(state, copyBannerShown)
    val revealRowId = errorAnchor?.rowId

    OnResume { vm.refreshDictionary() }

    LaunchedEffect(state.snackbar) {
        state.snackbar?.let {
            snackbar.showSnackbar(it)
            vm.dismissSnackbar()
        }
    }
    LaunchedEffect(state.savedRecordId) {
        val id = state.savedRecordId
        if (id != null && !savedHandled) {
            savedHandled = true
            // PRD v1.2 5.4.2: creating a record confirms the save just like editing does.
            Toast.makeText(context, "已保存", Toast.LENGTH_SHORT).show()
            onSaved(id, recordId == null)
        }
    }
    LaunchedEffect(state.errorTick) {
        if (state.errorTick == 0) return@LaunchedEffect
        val anchor = firstErrorAnchor(state, copyBannerShown) ?: return@LaunchedEffect
        listState.animateScrollToItem(anchor.index.coerceAtLeast(0))
        // Drug rows share one tall LazyColumn item: now that the section is on screen, let the first
        // errored row bring itself into view (row-level requester in DrugSection).
        val drugRowId = anchor.rowId?.takeIf { id -> state.draft.drugRows.any { it.id == id } }
        if (drugRowId != null) {
            drugRevealRequest = DrugRevealRequest(state.errorTick, drugRowId)
        }
    }

    // While a save is running (or has completed and navigation is pending), ignore back and
    // navigation entries so the save cannot race navigation or land on the wrong page.
    val requestBack: () -> Unit = {
        if (!state.saving && state.savedRecordId == null) {
            if (state.dirty) showDiscard = true else onBack()
        }
    }
    val openDrugs: () -> Unit = {
        if (!state.saving && state.savedRecordId == null) {
            if (state.dirty) showDrugsDiscard = true else onOpenDrugs()
        }
    }
    val openProjectEdit: (String) -> Unit = { keyId ->
        if (!state.saving && state.savedRecordId == null) {
            when {
                onOpenProjectEdit == null -> showProjectEditTip = true
                state.dirty -> pendingProjectEditKeyId = keyId
                else -> onOpenProjectEdit.invoke(keyId)
            }
        }
    }
    BackHandler(enabled = true) { requestBack() }

    if (state.missing) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(if (recordId == null) "新增记录" else "编辑记录") },
                    navigationIcon = { BackIconButton(onBack) },
                )
            },
        ) { padding ->
            EmptyState(
                title = "无法加载记录",
                message = "表单或记录可能已被删除。",
                buttonText = "返回",
                onButton = onBack,
                modifier = Modifier.padding(padding),
            )
        }
        return
    }

    if (!state.loading && state.keys.none { it.id != state.timeKeyId }) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(if (state.isEdit) "编辑记录" else "新增记录") },
                    navigationIcon = { BackIconButton(onBack) },
                )
            },
        ) { padding ->
            EmptyState(
                title = "该表单还没有可用于记录的项目",
                message = "请先返回表单详情，在「管理项目」中添加项目后再记录。",
                buttonText = "返回",
                onButton = onBack,
                modifier = Modifier.padding(padding),
            )
        }
        return
    }

    Scaffold(
        containerColor = PageBg,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFFF8FBFA), titleContentColor = MainText),
                navigationIcon = { BackIconButton(requestBack) },
                title = {
                    Text(
                        (if (state.isEdit) "编辑" else "新增") + (state.form?.name ?: "记录"),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
            )
        },
        bottomBar = {
            Surface(color = Color(0xFFF8FBFA), shadowElevation = 6.dp) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .imePadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Button(
                        onClick = vm::save,
                        enabled = !state.saving && !state.loading,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Primary),
                    ) {
                        Text(if (state.saving) "保存中…" else "保存记录", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        },
    ) { padding ->
        if (state.loading) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Text("加载中…", color = SecondaryText)
            }
            return@Scaffold
        }
        val timeKeyId = state.timeKeyId
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val copySourceMs = state.copySourceMs
            if (state.isCopy && copySourceMs != null) {
                item(key = "banner-copy") {
                    val hasDrug = state.keys.any { it.type == KeyTypes.DRUG_ITEMS }
                    val hasExtension = state.keys.any { it.type == KeyTypes.EXTENSION }
                    val hints = buildList {
                        if (hasDrug || hasExtension) add("更换条目/药品时请核对数量。")
                        if (state.copySkippedRows > 0) add("已跳过 ${state.copySkippedRows} 行含已停用内容的明细。")
                    }
                    Surface(color = PrimarySoft, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(
                            "已复制上一条记录（${TimeUtils.formatDisplay(copySourceMs)}）。" + hints.joinToString(""),
                            style = MaterialTheme.typography.bodySmall,
                            color = PrimaryDark,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        )
                    }
                }
            }
            state.generalError?.let { error ->
                item(key = "banner-general") {
                    Surface(color = DangerSoft, shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(error, color = Danger, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(10.dp))
                    }
                }
            }
            state.keys.forEach { key ->
                if (key.type == KeyTypes.EXTENSION) {
                    val snapshot = ExtensionLogic.snapshotOf(key)
                    if (snapshot == null) {
                        item(key = key.id) {
                            Surface(color = DangerSoft, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    FieldLabel(key)
                                    Text(
                                        state.errors[key.id] ?: "扩展项目配置异常，请重新添加项目",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Danger,
                                    )
                                }
                            }
                        }
                    } else {
                        val projectItems = state.itemsFor(key.id)
                        val config = ExtensionLogic.configOf(key, projectItems) ?: return@forEach
                        val rows = state.extensionRows(key.id)
                        item(key = "ext-head-${key.id}") {
                            ExtensionSectionHeader(
                                key = key,
                                snapshot = snapshot,
                                items = projectItems,
                                error = state.errors[key.id],
                                onQuickAdd = {
                                    val dictField = config.dictionaryField
                                    if (dictField != null) {
                                        val rowId = rows.firstOrNull()?.id ?: vm.addExtensionRow(key.id)
                                        if (rowId != null) {
                                            extensionPicker = ExtensionPickerTarget(key.id, rowId, dictField.id)
                                        }
                                    }
                                },
                                onOpenProjectEdit = { openProjectEdit(key.id) },
                            )
                        }
                        itemsIndexed(rows, key = { _, row -> "ext-row-${row.id}" }) { index, row ->
                            val fieldErrors = snapshot.fields.mapNotNull { f ->
                                state.extensionFieldErrors["${row.id}::${f.id}"]?.let { f.id to it }
                            }.toMap()
                            val mappedMessages = fieldErrors.values.toSet()
                            val generalErrors = state.extensionRowErrors[row.id].orEmpty().filter { it !in mappedMessages }
                            val rowHasError = fieldErrors.isNotEmpty() || state.extensionRowErrors.containsKey(row.id)
                            val deleteDisabled = snapshot.variableRows && key.required && rows.size <= 1
                            ExtensionRowCard(
                                snapshot = snapshot,
                                projectItems = projectItems,
                                row = row,
                                index = index,
                                rowError = rowHasError,
                                fieldErrors = fieldErrors,
                                generalErrors = generalErrors,
                                variableRows = snapshot.variableRows,
                                deleteDisabled = deleteDisabled,
                                deleteDisabledHint = if (deleteDisabled) "必填项目至少保留 1 行" else null,
                                revealError = row.id == revealRowId,
                                errorTick = state.errorTick,
                                onPickItem = { _ ->
                                    config.dictionaryField?.let { df ->
                                        extensionPicker = ExtensionPickerTarget(key.id, row.id, df.id)
                                    }
                                },
                                onEditNumber = { fieldId, text -> vm.setExtensionNumber(key.id, row.id, fieldId, text) },
                                onEditText = { fieldId, text -> vm.setExtensionText(key.id, row.id, fieldId, text) },
                                onPickDateTime = { fieldId ->
                                    showDateTimePicker(context, row.dateTimes[fieldId]) { iso ->
                                        vm.setExtensionDateTime(key.id, row.id, fieldId, iso)
                                    }
                                },
                                onClearDateTime = { fieldId -> vm.setExtensionDateTime(key.id, row.id, fieldId, null) },
                                onPickFixed = { fieldId -> fixedPicker = FixedPickerTarget(key.id, row.id, fieldId) },
                                onRemove = { vm.removeExtensionRow(key.id, row.id) },
                            )
                        }
                        if (snapshot.variableRows) {
                            item(key = "ext-foot-${key.id}") {
                                ExtensionSectionFooter(
                                    key = key,
                                    snapshot = snapshot,
                                    rowCount = rows.size,
                                    onAddRow = { vm.addExtensionRow(key.id) },
                                )
                            }
                        }
                    }
                } else {
                    item(key = key.id) {
                        when (key.type) {
                            KeyTypes.NUMBER -> NumberField(
                                key = key,
                                value = state.draft.numbers[key.id].orEmpty(),
                                error = state.errors[key.id],
                                onChange = { vm.setNumber(key.id, it) },
                            )

                            KeyTypes.TEXT -> TextFieldBlock(
                                key = key,
                                value = state.draft.texts[key.id].orEmpty(),
                                error = state.errors[key.id],
                                onChange = { vm.setText(key.id, it) },
                            )

                            KeyTypes.DATETIME -> DateTimeBlock(
                                key = key,
                                value = state.draft.dateTimes[key.id],
                                isTimeKey = key.id == timeKeyId,
                                error = state.errors[key.id],
                                onPick = {
                                    showDateTimePicker(context, state.draft.dateTimes[key.id]) { iso ->
                                        vm.setDateTime(key.id, iso)
                                    }
                                },
                                onClear = { vm.setDateTime(key.id, null) },
                            )

                            KeyTypes.SINGLE_SELECT -> BasicOptionSummaryBlock(
                                key = key,
                                options = state.options.filter { it.keyId == key.id },
                                selectedSingle = state.draft.singles[key.id],
                                selectedSingleTemp = state.draft.singleTemps[key.id],
                                selectedMulti = emptySet(),
                                selectedMultiTemps = emptyList(),
                                error = state.errors[key.id],
                                onClick = { optionPickerKeyId = key.id },
                            )

                            KeyTypes.MULTI_SELECT -> BasicOptionSummaryBlock(
                                key = key,
                                options = state.options.filter { it.keyId == key.id },
                                selectedSingle = null,
                                selectedSingleTemp = null,
                                selectedMulti = state.draft.multis[key.id].orEmpty(),
                                selectedMultiTemps = state.draft.multiTemps[key.id].orEmpty(),
                                error = state.errors[key.id],
                                onClick = { optionPickerKeyId = key.id },
                            )

                            KeyTypes.DRUG_ITEMS -> DrugSection(
                                key = key,
                                state = state,
                                revealRequest = drugRevealRequest,
                                onRevealHandled = { drugRevealRequest = null },
                                onUseCombo = { comboDialog = true },
                                onPickDrug = { rowId -> pickerRowId = rowId },
                                onQuantity = vm::setQuantity,
                                onRemove = vm::removeRow,
                                onAddRow = vm::addRow,
                                onApplyPrompt = vm::applyPromptDefault,
                                onDismissPrompt = vm::dismissPrompt,
                                onOpenDrugs = openDrugs,
                            )

                            else -> Unit
                        }
                    }
                }
            }
        }
    }

    if (showDiscard) {
        ConfirmDialog(
            title = "放弃未保存的内容？",
            message = "当前记录还没有保存，返回后将丢失已填写的内容。",
            confirmText = "放弃",
            dismissText = "继续编辑",
            danger = true,
            onConfirm = { showDiscard = false; onBack() },
            onDismiss = { showDiscard = false },
        )
    }
    if (showDrugsDiscard) {
        ConfirmDialog(
            title = "放弃未保存的内容？",
            message = "前往药品管理前，需要先放弃当前记录中未保存的内容；返回后将重新进入新增记录页，不保留草稿。",
            confirmText = "放弃并前往",
            dismissText = "继续编辑",
            danger = true,
            onConfirm = { showDrugsDiscard = false; onOpenDrugs() },
            onDismiss = { showDrugsDiscard = false },
        )
    }
    pendingProjectEditKeyId?.let { keyId ->
        ConfirmDialog(
            title = "前往项目编辑？",
            message = if (state.isEdit) {
                "前往项目编辑前，需要先放弃当前记录中未保存的内容；返回后需重新进入编辑页，并从已保存值恢复。"
            } else {
                "前往项目编辑前，需要先放弃当前记录中未保存的内容；返回后将重新进入新增记录页，不保留草稿。"
            },
            confirmText = "放弃并前往",
            dismissText = "继续编辑",
            danger = true,
            onConfirm = {
                pendingProjectEditKeyId = null
                if (!state.saving && state.savedRecordId == null) onOpenProjectEdit?.invoke(keyId)
            },
            onDismiss = { pendingProjectEditKeyId = null },
        )
    }
    if (showProjectEditTip) {
        AlertDialog(
            onDismissRequest = { showProjectEditTip = false },
            title = { Text("去项目编辑") },
            text = {
                Text("请先返回表单详情，在「管理项目」中编辑该项目（添加或恢复选项/条目），然后重新进入记录页。当前未保存的内容不会保留。")
            },
            confirmButton = {
                TextButton(onClick = { showProjectEditTip = false }) { Text("知道了") }
            },
        )
    }

    val row = state.draft.drugRows.firstOrNull { it.id == pickerRowId }
    if (pickerRowId != null && row != null) {
        DrugPickerDialog(
            drugs = state.drugs,
            currentDrugId = row.drugId,
            onDismiss = { pickerRowId = null },
            onPick = { drugId ->
                vm.selectDrug(row.id, drugId)
                pickerRowId = null
            },
            onCreate = { name, unit, defaultText ->
                vm.createDrugAndSelect(row.id, name, unit, defaultText)
                pickerRowId = null
            },
        )
    }

    val optionKey = state.keys.firstOrNull { it.id == optionPickerKeyId }
    if (optionKey != null) {
        val isMulti = optionKey.type == KeyTypes.MULTI_SELECT
        key(optionKey.id) {
            OptionPickerDialog(
                key = optionKey,
                options = state.options.filter { it.keyId == optionKey.id },
                selectedSingle = state.draft.singles[optionKey.id],
                selectedSingleTemp = state.draft.singleTemps[optionKey.id],
                selectedMulti = state.draft.multis[optionKey.id].orEmpty(),
                selectedMultiTemps = state.draft.multiTemps[optionKey.id].orEmpty(),
                onDismiss = { optionPickerKeyId = null },
                onPickSingle = { id ->
                    vm.setSingle(optionKey.id, id)
                    optionPickerKeyId = null
                },
                onPickSingleTemp = { label ->
                    vm.setSingleTemp(optionKey.id, label)
                    optionPickerKeyId = null
                },
                onClearSingle = {
                    vm.clearSingle(optionKey.id)
                    optionPickerKeyId = null
                },
                onApplyMulti = { ids, temps ->
                    vm.setMultiSelection(optionKey.id, ids, temps)
                    optionPickerKeyId = null
                },
                onAddOption = { label, existingTemps, onResult ->
                    vm.addOptionAndSelect(optionKey.id, label, isMulti, existingTemps) { result ->
                        if (result !is QuickAddResult.Error && !isMulti) optionPickerKeyId = null
                        onResult(result)
                    }
                },
                onOpenProjectEdit = {
                    optionPickerKeyId = null
                    openProjectEdit(optionKey.id)
                },
            )
        }
    }

    val fixedTarget = fixedPicker
    if (fixedTarget != null) {
        val fixedKey = state.keys.firstOrNull { it.id == fixedTarget.keyId }
        val fixedRows = fixedKey?.let { state.extensionRows(it.id) }.orEmpty()
        val fixedRow = fixedRows.firstOrNull { it.id == fixedTarget.rowId }
        val fixedField = fixedKey?.let { k ->
            ExtensionLogic.snapshotOf(k)?.fields?.firstOrNull {
                it.id == fixedTarget.fieldId &&
                    (it.kind == ExtensionKinds.SINGLE_SELECT || it.kind == ExtensionKinds.MULTI_SELECT)
            }
        }
        if (fixedKey != null && fixedRow != null && fixedField != null) {
            val rowIndex = fixedRows.indexOfFirst { it.id == fixedRow.id }.coerceAtLeast(0)
            key(fixedTarget.keyId, fixedTarget.rowId, fixedTarget.fieldId) {
                FixedOptionPickerDialog(
                    field = fixedField,
                    rowIndex = rowIndex,
                    selectedSingle = fixedRow.singles[fixedField.id],
                    selectedMulti = fixedRow.multis[fixedField.id].orEmpty(),
                    onDismiss = { fixedPicker = null },
                    onPickSingle = { id ->
                        vm.setExtensionSingle(fixedKey.id, fixedRow.id, fixedField.id, id)
                        fixedPicker = null
                    },
                    onApplyMulti = { ids ->
                        vm.setExtensionMulti(fixedKey.id, fixedRow.id, fixedField.id, ids)
                        fixedPicker = null
                    },
                )
            }
        }
    }

    val extTarget = extensionPicker
    if (extTarget != null) {
        val extKey = state.keys.firstOrNull { it.id == extTarget.keyId }
        val extRows = extKey?.let { state.extensionRows(it.id) }.orEmpty()
        val extRow = extRows.firstOrNull { it.id == extTarget.rowId }
        val extConfig = extKey?.let { ExtensionLogic.configOf(it, state.itemsFor(it.id)) }
        val extField = extConfig?.fieldById?.get(extTarget.fieldId)?.takeIf { it.kind == ExtensionKinds.DICTIONARY }
        if (extKey != null && extRow != null && extConfig != null && extField != null) {
            val mode = extensionAddMode(extKey) ?: "forbid"
            key(extTarget.keyId, extTarget.rowId, extTarget.fieldId) {
                ExtensionItemPickerDialog(
                    key = extKey,
                    field = extField,
                    config = extConfig,
                    row = extRow,
                    tempDraft = state.extensionTempItems(extKey.id),
                    mode = mode,
                    onDismiss = { extensionPicker = null },
                    onPickItem = { itemId ->
                        vm.selectExtensionItem(extKey.id, extRow.id, itemId)
                        extensionPicker = null
                    },
                    onPickTemp = { label ->
                        vm.selectExtensionTempItem(extKey.id, extRow.id, label)
                        extensionPicker = null
                    },
                    onClear = {
                        vm.clearExtensionItem(extKey.id, extRow.id)
                        extensionPicker = null
                    },
                    onAddItem = { label, onResult ->
                        vm.addExtensionItemAndSelect(extKey.id, extRow.id, label) { result ->
                            if (result !is QuickAddResult.Error) extensionPicker = null
                            onResult(result)
                        }
                    },
                    onOpenProjectEdit = {
                        extensionPicker = null
                        openProjectEdit(extKey.id)
                    },
                )
            }
        }
    }

    if (comboDialog) {
        AlertDialog(
            onDismissRequest = { comboDialog = false },
            title = { Text("使用组合") },
            text = {
                if (state.combos.isEmpty()) {
                    Text("还没有快捷组合，请到药品管理创建。")
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.heightIn(max = 380.dp)) {
                        items(state.combos, key = { it.combo.id }) { combo ->
                            Surface(
                                onClick = {
                                    comboDialog = false
                                    vm.applyCombo(combo.combo.id)
                                },
                                shape = RoundedCornerShape(12.dp),
                                color = Color.White,
                                border = BorderStroke(1.dp, DividerColor),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(Modifier.padding(10.dp)) {
                                    Text(combo.combo.name, style = MaterialTheme.typography.titleSmall, color = MainText)
                                    Spacer(Modifier.height(3.dp))
                                    Text(combo.summary(), style = MaterialTheme.typography.bodySmall, color = SecondaryText)
                                    if (combo.hasDisabled) {
                                        Text("含已停用药品，套用时将跳过", style = MaterialTheme.typography.labelSmall, color = Amber)
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { comboDialog = false }) { Text("关闭") } },
        )
    }
}

@Composable
private fun FieldLabel(key: KeyEntity, requiredOverride: Boolean? = null) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(key.name, style = MaterialTheme.typography.titleSmall, color = MainText)
        if (requiredOverride ?: key.required) {
            Text(" *", color = Coral, style = MaterialTheme.typography.titleSmall)
        }
        if (!key.unit.isNullOrBlank() && key.type == KeyTypes.NUMBER) {
            Text("（${key.unit}）", style = MaterialTheme.typography.labelSmall, color = SecondaryText)
        }
    }
    key.hint?.takeIf { it.isNotBlank() }?.let {
        Text(it, style = MaterialTheme.typography.bodySmall, color = SecondaryText, modifier = Modifier.padding(top = 2.dp))
    }
}

@Composable
private fun NumberField(key: KeyEntity, value: String, error: String?, onChange: (String) -> Unit) {
    val numberInput = remember { Regex("""^-?\d*(\.\d{0,2})?$""") }
    Column {
        FieldLabel(key)
        Spacer(Modifier.height(4.dp))
        OutlinedTextField(
            value = value,
            onValueChange = { new ->
                if (new.isEmpty() || numberInput.matches(new)) onChange(new)
            },
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    contentDescription = "${key.name}${if (key.required) "，必填" else ""}" +
                        (key.unit?.takeIf { it.isNotBlank() }?.let { "，单位 $it" } ?: "")
                },
            singleLine = true,
            isError = error != null,
            placeholder = { Text("请输入数字", color = SecondaryText) },
            suffix = if (!key.unit.isNullOrBlank()) ({ Text(key.unit!!, color = SecondaryText) }) else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            shape = RoundedCornerShape(12.dp),
            supportingText = error?.let { msg -> { Text(msg, color = Danger) } },
        )
    }
}

@Composable
private fun TextFieldBlock(key: KeyEntity, value: String, error: String?, onChange: (String) -> Unit) {
    val maxLen = if (key.multiline) 500 else 200
    Column {
        FieldLabel(key)
        Spacer(Modifier.height(4.dp))
        OutlinedTextField(
            value = value,
            onValueChange = { new ->
                // 达到长度上限后不再接受继续输入；已超长的历史数据仍允许删减回上限内。
                if (new.length <= maxLen || new.length < value.length) onChange(new)
            },
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = "${key.name}${if (key.required) "，必填" else ""}" },
            singleLine = !key.multiline,
            minLines = if (key.multiline) 3 else 1,
            maxLines = if (key.multiline) 8 else 1,
            isError = error != null,
            placeholder = { Text(if (key.multiline) "请输入内容" else "请输入", color = SecondaryText) },
            shape = RoundedCornerShape(12.dp),
            supportingText = error?.let { msg -> { Text(msg, color = Danger) } },
        )
    }
}

@Composable
private fun DateTimeBlock(
    key: KeyEntity,
    value: String?,
    isTimeKey: Boolean,
    error: String?,
    onPick: () -> Unit,
    onClear: () -> Unit,
) {
    val display = TimeUtils.parseIsoMillis(value)?.let { TimeUtils.formatDisplay(it) } ?: "请选择日期时间"
    Column {
        FieldLabel(key)
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(
                onClick = onPick,
                modifier = Modifier
                    .weight(1f)
                    .semantics {
                        contentDescription = "${key.name}${if (key.required) "，必填" else ""}，当前：${if (value == null) "未选择" else display}；点击选择日期时间"
                    },
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, if (error != null) Danger else DividerColor),
            ) {
                Icon(Icons.Filled.CalendarMonth, contentDescription = null, modifier = Modifier.size(17.dp), tint = SecondaryText)
                Spacer(Modifier.width(6.dp))
                Text(display, color = if (value == null) SecondaryText else MainText)
            }
            if (!isTimeKey && value != null) {
                IconButton(onClick = onClear) {
                    Icon(Icons.Filled.Close, contentDescription = "清除${key.name}", tint = SecondaryText)
                }
            }
        }
        if (error != null) {
            Text(error, color = Danger, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 4.dp, top = 3.dp))
        }
    }
}

/**
 * Summary button for a basic single/multi-select project. Shows the current saved options in option
 * order, followed by 仅本次 values in selection order, with 「已停用」/「仅本次」 markers.
 */
@Composable
private fun BasicOptionSummaryBlock(
    key: KeyEntity,
    options: List<OptionEntity>,
    selectedSingle: String?,
    selectedSingleTemp: String?,
    selectedMulti: Set<String>,
    selectedMultiTemps: List<String>,
    error: String?,
    onClick: () -> Unit,
) {
    val isMulti = key.type == KeyTypes.MULTI_SELECT
    val parts = ArrayList<String>()
    if (isMulti) {
        options.filter { it.id in selectedMulti }.forEach { opt ->
            parts.add(opt.label + if (opt.disabled) "（已停用）" else "")
        }
        selectedMulti.filter { id -> options.none { it.id == id } }.forEach { _ ->
            parts.add("未知选项（已不存在）")
        }
        selectedMultiTemps.map { it.trim() }.filter { it.isNotEmpty() }.forEach { label ->
            parts.add("$label（仅本次）")
        }
    } else {
        val temp = selectedSingleTemp?.trim()?.takeIf { it.isNotEmpty() }
        if (temp != null) {
            parts.add("$temp（仅本次）")
        } else if (selectedSingle != null) {
            val opt = options.firstOrNull { it.id == selectedSingle }
            parts.add(
                when {
                    opt == null -> "未知选项（已不存在）"
                    opt.disabled -> "${opt.label}（已停用）"
                    else -> opt.label
                }
            )
        }
    }
    val summary = parts.joinToString("、")
    Column {
        FieldLabel(key)
        Spacer(Modifier.height(4.dp))
        OutlinedButton(
            onClick = onClick,
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    contentDescription = "${key.name}${if (key.required) "，必填" else ""}，当前：${summary.ifEmpty { "未选择" }}；点击选择"
                },
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, if (error != null) Danger else DividerColor),
        ) {
            Text(
                summary.ifEmpty { "请选择" },
                modifier = Modifier.weight(1f),
                color = if (summary.isEmpty()) SecondaryText else MainText,
                textAlign = TextAlign.Start,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(Icons.Filled.Add, contentDescription = null, tint = SecondaryText, modifier = Modifier.size(16.dp))
        }
        if (error != null) {
            Text(error, color = Danger, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 4.dp, top = 3.dp))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DrugSection(
    key: KeyEntity,
    state: RecordEditUiState,
    revealRequest: DrugRevealRequest?,
    onRevealHandled: () -> Unit,
    onUseCombo: () -> Unit,
    onPickDrug: (String) -> Unit,
    onQuantity: (String, String) -> Unit,
    onRemove: (String) -> Unit,
    onAddRow: () -> Unit,
    onApplyPrompt: (String) -> Unit,
    onDismissPrompt: (String) -> Unit,
    onOpenDrugs: () -> Unit,
) {
    val drugById = state.drugs.associateBy { it.id }
    val rows = state.draft.drugRows
    val error = state.errors[key.id]
    // All drug rows live in one tall LazyColumn item. The first errored row owns a requester so it
    // can bring itself into view once the list has scrolled to this section (PRD v1.2 5.3 / v1.3
    // 7.3); the header summary below is the fallback when that row is still off screen.
    val firstErrorRowId = rows.firstOrNull { state.rowErrors.containsKey(it.id) }?.id
    val firstErrorRowNumber = rows.indexOfFirst { state.rowErrors.containsKey(it.id) }
    val revealRequester = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(revealRequest) {
        val request = revealRequest ?: return@LaunchedEffect
        // Consume the one-shot request first so scrolling the section away and back (which disposes
        // and recomposes this item) cannot repeat the reveal.
        onRevealHandled()
        if (request.errorTick != state.errorTick || request.rowId != firstErrorRowId) {
            return@LaunchedEffect
        }
        scope.launch {
            // The list-level scroll to the section has finished; let layout settle, then reveal the
            // exact errored row (retry once in case the first request landed before layout).
            delay(120)
            revealRequester.bringIntoView()
            delay(300)
            revealRequester.bringIntoView()
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(key.name, style = MaterialTheme.typography.titleSmall, color = MainText)
                    if (key.required) Text(" *", color = Coral, style = MaterialTheme.typography.titleSmall)
                    if (rows.isNotEmpty()) {
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "${rows.count { it.drugId != null }} 种",
                            style = MaterialTheme.typography.labelSmall,
                            color = SecondaryText,
                        )
                    }
                }
                key.hint?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = SecondaryText)
                }
            }
            if (state.combos.isNotEmpty()) {
                OutlinedButton(
                    onClick = onUseCombo,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("使用组合", style = MaterialTheme.typography.labelSmall)
                }
            }
        }
        if (state.rowErrors.isNotEmpty()) {
            Text(
                "有 ${state.rowErrors.size} 行需修正" +
                    if (firstErrorRowNumber >= 0) "，首错在第 ${firstErrorRowNumber + 1} 行" else "",
                style = MaterialTheme.typography.bodySmall,
                color = Danger,
            )
        }
        error?.let {
            Text(it, color = Danger, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 4.dp))
        }
        if (state.drugs.isEmpty()) {
            Surface(color = AmberSoft, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(10.dp)) {
                    Text("还没有药品；可在选药时新增，或到药品管理添加。", style = MaterialTheme.typography.bodySmall, color = MainText)
                    TextButton(onClick = onOpenDrugs, contentPadding = PaddingValues(0.dp)) { Text("去药品管理") }
                }
            }
        }
        rows.forEachIndexed { rowIndex, row ->
            val drug = row.drugId?.let { drugById[it] }
            val rowError = state.rowErrors[row.id]
            val isRevealTarget = row.id == firstErrorRowId
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = Color.White,
                border = BorderStroke(1.dp, if (rowError != null) Danger else DividerColor),
                modifier = if (isRevealTarget) {
                    Modifier.fillMaxWidth().bringIntoViewRequester(revealRequester)
                } else {
                    Modifier.fillMaxWidth()
                },
            ) {
                Column(Modifier.padding(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(
                            onClick = { onPickDrug(row.id) },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(11.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Text(
                                drug?.name ?: "选择药品",
                                color = if (drug == null) SecondaryText else MainText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                                textAlign = TextAlign.Start,
                            )
                            if (drug?.disabled == true) {
                                Text("已停用", style = MaterialTheme.typography.labelSmall, color = Amber)
                            } else {
                                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(14.dp), tint = SecondaryText)
                            }
                        }
                        Spacer(Modifier.width(6.dp))
                        OutlinedTextField(
                            value = row.quantityText,
                            onValueChange = { new ->
                                if (new.isEmpty() || Regex("""^\d*(\.\d{0,2})?$""").matches(new)) onQuantity(row.id, new)
                            },
                            modifier = Modifier.width(84.dp),
                            singleLine = true,
                            isError = rowError != null,
                            textStyle = TextStyle(textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold),
                            placeholder = { Text("数量", color = SecondaryText, style = MaterialTheme.typography.bodySmall) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            shape = RoundedCornerShape(11.dp),
                        )
                        if (drug != null && drug.unit.isNotBlank()) {
                            Text(
                                drug.unit,
                                style = MaterialTheme.typography.bodySmall,
                                color = SecondaryText,
                                modifier = Modifier.width(26.dp).padding(start = 4.dp),
                            )
                        }
                        IconButton(onClick = { onRemove(row.id) }, modifier = Modifier.size(34.dp)) {
                            Icon(
                                Icons.Filled.Delete,
                                contentDescription = "删除第 ${rowIndex + 1} 行药品",
                                tint = SecondaryText,
                                modifier = Modifier.size(17.dp),
                            )
                        }
                    }
                    rowError?.let {
                        Text(it, color = Danger, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 4.dp, top = 3.dp))
                    }
                    row.prompt?.let { prompt ->
                        Surface(
                            color = AmberSoft,
                            shape = RoundedCornerShape(9.dp),
                            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        ) {
                            Column(Modifier.padding(horizontal = 9.dp, vertical = 6.dp)) {
                                Text(prompt.message, style = MaterialTheme.typography.bodySmall, color = MainText)
                                if (prompt.applyDefaultText != null) {
                                    TextButton(
                                        onClick = { onApplyPrompt(row.id) },
                                        contentPadding = PaddingValues(0.dp),
                                    ) { Text(prompt.applyDefaultText, style = MaterialTheme.typography.labelMedium) }
                                } else {
                                    TextButton(
                                        onClick = { onDismissPrompt(row.id) },
                                        contentPadding = PaddingValues(0.dp),
                                    ) { Text("知道了", style = MaterialTheme.typography.labelMedium) }
                                }
                            }
                        }
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(
                onClick = onAddRow,
                enabled = rows.size < DrugLogic.MAX_RECORD_DRUG_ROWS,
            ) {
                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (rows.size >= DrugLogic.MAX_RECORD_DRUG_ROWS) "已达 30 行上限" else "添加药品")
            }
            Spacer(Modifier.weight(1f))
            Text("同一次记录同一种药仅一行", style = MaterialTheme.typography.labelSmall, color = SecondaryText)
        }
    }
}

@Composable
private fun DrugPickerDialog(
    drugs: List<DrugEntity>,
    currentDrugId: String?,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
    onCreate: (String, String, String) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var newUnit by remember { mutableStateOf("片") }
    var newDefault by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val list = drugs.filter { drug ->
        (drug.id == currentDrugId || !drug.disabled) &&
            (query.isBlank() || drug.name.contains(query.trim(), ignoreCase = true))
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("选择药品") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!adding) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text("搜索药品", color = SecondaryText) },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = SecondaryText) },
                        shape = RoundedCornerShape(11.dp),
                    )
                    if (list.isEmpty()) {
                        Text(
                            if (query.isNotBlank()) "没有找到『${query.trim()}』" else "还没有药品",
                            style = MaterialTheme.typography.bodySmall,
                            color = SecondaryText,
                        )
                    }
                    LazyColumn(modifier = Modifier.heightIn(max = 300.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(list, key = { it.id }) { drug ->
                            val selected = drug.id == currentDrugId
                            Surface(
                                onClick = { onPick(drug.id) },
                                shape = RoundedCornerShape(10.dp),
                                color = if (selected) PrimarySoft else Color.Transparent,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(Modifier.padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(selected = selected, onClick = { onPick(drug.id) })
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            drug.name + if (drug.disabled) "（已停用）" else "",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MainText,
                                        )
                                        Text(
                                            "单位 ${drug.unit}" + (drug.defaultQuantity?.let { " · 默认 ${FieldRules.formatQuantity(it)}" } ?: ""),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = SecondaryText,
                                        )
                                    }
                                }
                            }
                        }
                    }
                    TextButton(onClick = { adding = true; error = null; newName = query.trim() }) {
                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (query.isNotBlank()) "新增药品『${query.trim()}』" else "新增药品")
                    }
                } else {
                    Text("新增药品", style = MaterialTheme.typography.titleSmall)
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = { Text("药品名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(11.dp),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = newUnit,
                            onValueChange = { newUnit = it },
                            label = { Text("单位") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(11.dp),
                        )
                        OutlinedTextField(
                            value = newDefault,
                            onValueChange = { newDefault = it },
                            label = { Text("默认数量（选填）") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                            modifier = Modifier.weight(1.2f),
                            shape = RoundedCornerShape(11.dp),
                        )
                    }
                    error?.let { Text(it, color = Danger, style = MaterialTheme.typography.bodySmall) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { adding = false }, modifier = Modifier.weight(1f)) { Text("返回列表") }
                        Button(
                            onClick = {
                                val n = newName.trim()
                                val u = newUnit.trim()
                                when {
                                    n.isEmpty() -> error = "请输入药品名称"
                                    n.length > 20 -> error = "药品名称最多 20 个字符"
                                    u.isEmpty() -> error = "请输入单位"
                                    u.length > 16 -> error = "单位最多 16 个字符"
                                    newDefault.isNotBlank() && FieldRules.parseQuantity(newDefault) == null ->
                                        error = "默认数量需在 0.01–9999 之间，最多 2 位小数"
                                    else -> onCreate(n, u, newDefault.trim())
                                }
                            },
                            modifier = Modifier.weight(1f),
                        ) { Text("保存并选择") }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
