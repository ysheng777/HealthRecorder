package com.healthmanager.app.ui.drugs

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.healthmanager.app.data.db.DrugEntity
import com.healthmanager.app.domain.ComboEditDraft
import com.healthmanager.app.domain.ComboItemDraft
import com.healthmanager.app.domain.FieldRules
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * New/edit quick-combo dialog.
 *
 * Rows:
 * - only enabled drugs of this form can be newly selected (picker never lists
 *   disabled drugs; a disabled drug already present on an old combo row is kept,
 *   tagged "已停用", and can be kept / removed / replaced by an enabled drug);
 * - picking a drug prefills the row with that drug's dictionary default quantity
 *   (or leaves it blank when there is none); the user may edit it afterwards;
 * - the unit is read-only and follows the selected drug;
 * - the same drug cannot be used by two rows (picker marks "已在组合中"); fully
 *   blank rows are ignored on save, but at least one complete row is required.
 */
@Composable
internal fun ComboEditorDialog(
    editing: ComboUi?,
    drugs: List<DrugEntity>,
    otherComboNames: List<String>,
    onDismiss: () -> Unit,
    onSave: suspend (name: String, items: List<Pair<String, Double>>) -> Unit,
    onSaved: (String) -> Unit,
) {
    val initialItems = remember {
        editing?.items?.map { item ->
            ComboItemDraft(
                drugId = item.drugId,
                quantityText = FieldRules.formatQuantity(item.quantity),
            )
        } ?: listOf(ComboItemDraft())
    }
    var draft by remember {
        mutableStateOf(
            ComboEditDraft(
                id = editing?.id,
                name = editing?.name ?: "",
                items = initialItems,
            )
        )
    }
    var nameError by remember { mutableStateOf<String?>(null) }
    var rowErrors by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var listError by remember { mutableStateOf<String?>(null) }
    var generalError by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var pickerRowId by remember { mutableStateOf<String?>(null) }
    var focusRequest by remember { mutableStateOf<RowFocusRequest?>(null) }
    var scrollToBottomTick by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    val nameFocus = remember { FocusRequester() }
    val drugById = remember(drugs) { drugs.associateBy { it.id } }

    fun performSave() {
        if (saving) return
        val items = draft.items.mapNotNull { row ->
            val drugId = row.drugId ?: return@mapNotNull null
            val quantity = FieldRules.parseQuantity(row.quantityText) ?: return@mapNotNull null
            drugId to quantity
        }
        if (items.isEmpty()) {
            listError = "请至少添加一种药品"
            return
        }
        val trimmedName = draft.name.trim()
        saving = true
        generalError = null
        scope.launch {
            try {
                onSave(trimmedName, items)
                onSaved(
                    if (editing == null) {
                        "已新建快捷组合『$trimmedName』"
                    } else {
                        "已保存快捷组合『$trimmedName』"
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                generalError = e.toUserMessage("保存快捷组合失败，请重试")
                saving = false
                scrollState.animateScrollTo(0)
            } finally {
                saving = false
            }
        }
    }

    fun requestSave() {
        if (saving) return
        generalError = null
        val nameErr = DrugValidation.validateComboName(draft.name, otherComboNames)
        val newRowErrors = linkedMapOf<String, String>()
        val seenDrugIds = mutableSetOf<String>()
        var hasAnyContent = false
        var validRows = 0
        draft.items.forEach { row ->
            val drugId = row.drugId
            if (drugId == null) {
                if (row.quantityText.isNotBlank()) {
                    hasAnyContent = true
                    newRowErrors[row.id] = "请选择药品或删除该行"
                }
                return@forEach
            }
            hasAnyContent = true
            val drug = drugById[drugId]
            if (drug == null) {
                newRowErrors[row.id] = "药品不存在，请重新选择或删除该行"
                return@forEach
            }
            if (!seenDrugIds.add(drugId)) {
                newRowErrors[row.id] = "该药品已在组合中，请直接修改数量"
                return@forEach
            }
            val quantityErr = DrugValidation.validateComboQuantity(row.quantityText)
            if (quantityErr != null) {
                newRowErrors[row.id] = quantityErr
            } else {
                validRows += 1
            }
        }
        val listErr: String? = when {
            draft.items.size > MAX_COMBO_ITEMS -> "组合最多 $MAX_COMBO_ITEMS 种药品"
            !hasAnyContent -> "请至少添加一种药品"
            validRows == 0 && newRowErrors.isEmpty() -> "请至少添加一种药品"
            else -> null
        }
        nameError = nameErr
        rowErrors = newRowErrors
        listError = listErr
        if (nameErr != null) {
            runCatching { nameFocus.requestFocus() }
            scope.launch { scrollState.animateScrollTo(0) }
            return
        }
        val firstErrorRow = draft.items.firstOrNull { newRowErrors.containsKey(it.id) }
        if (firstErrorRow != null) {
            focusRequest = RowFocusRequest(
                rowId = firstErrorRow.id,
                tick = (focusRequest?.tick ?: 0) + 1,
            )
            return
        }
        if (listErr != null) return
        performSave()
    }

    fun addRow() {
        if (saving || draft.items.size >= MAX_COMBO_ITEMS) return
        draft = draft.copy(items = draft.items + ComboItemDraft())
        listError = null
        generalError = null
        scrollToBottomTick += 1
    }

    // After appending a row, make sure the new row (and the add button) is visible.
    LaunchedEffect(scrollToBottomTick) {
        if (scrollToBottomTick > 0) {
            withFrameNanos { }
            scrollState.animateScrollTo(scrollState.maxValue)
        }
    }

    AppAlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = {
            Text(
                text = if (editing == null) "新建组合" else "编辑组合",
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState),
            ) {
                generalError?.let { message ->
                    GeneralErrorBox(message = message)
                    Spacer(Modifier.height(10.dp))
                }
                OutlinedTextField(
                    value = draft.name,
                    onValueChange = { value ->
                        draft = draft.copy(name = value)
                        if (nameError != null) nameError = null
                        if (generalError != null) generalError = null
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(nameFocus),
                    enabled = !saving,
                    label = { Text(requiredLabel("组合名称")) },
                    placeholder = { Text("如：早间组合") },
                    singleLine = true,
                    isError = nameError != null,
                    supportingText = nameError?.let { message -> { Text(message) } },
                    shape = RoundedCornerShape(10.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = "药品与用量",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "最多 $MAX_COMBO_ITEMS 行；同一药品仅一行。选药后按字典默认数量预填，可修改；单位随药品带出。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                if (draft.items.isEmpty()) {
                    Text(
                        text = "还没有药品行，点击下方「添加药品」添加。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 6.dp),
                    )
                }
                draft.items.forEachIndexed { index, row ->
                    key(row.id) {
                        ComboItemRow(
                            index = index,
                            row = row,
                            drug = row.drugId?.let { drugById[it] },
                            error = rowErrors[row.id],
                            focusRequest = focusRequest,
                            enabled = !saving,
                            onOpenPicker = { pickerRowId = row.id },
                            onQuantityChange = { value ->
                                draft = draft.copy(
                                    items = draft.items.map { item ->
                                        if (item.id == row.id) item.copy(quantityText = value) else item
                                    },
                                )
                                if (rowErrors.containsKey(row.id)) rowErrors = rowErrors - row.id
                                if (listError != null) listError = null
                                if (generalError != null) generalError = null
                            },
                            onRemove = {
                                draft = draft.copy(items = draft.items.filterNot { it.id == row.id })
                                if (rowErrors.containsKey(row.id)) rowErrors = rowErrors - row.id
                                if (listError != null) listError = null
                                if (generalError != null) generalError = null
                            },
                        )
                        Spacer(Modifier.height(8.dp))
                    }
                }
                listError?.let { message ->
                    ErrorText(text = message, modifier = Modifier.padding(bottom = 2.dp))
                }
                val atLimit = draft.items.size >= MAX_COMBO_ITEMS
                TextButton(
                    onClick = { addRow() },
                    enabled = !atLimit && !saving,
                    colors = primaryTextButtonColors(),
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 4.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(text = "添加药品", style = MaterialTheme.typography.labelLarge)
                }
                if (atLimit) {
                    HelperText(
                        text = "已达 $MAX_COMBO_ITEMS 行上限，每个组合最多 $MAX_COMBO_ITEMS 种药品",
                        color = AmberText,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { requestSave() },
                enabled = !saving,
                colors = primaryTextButtonColors(),
            ) {
                if (saving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = MaterialTheme.colorScheme.primary,
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(text = "保存中", color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    Text(text = "保存")
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = { if (!saving) onDismiss() },
                enabled = !saving,
                colors = primaryTextButtonColors(),
            ) {
                Text(text = "取消")
            }
        },
    )

    // Drug picker for one row. It is a separate dialog so only enabled drugs are
    // offered and the used-drug prompt has room to breathe.
    val pickerRow = pickerRowId?.let { id -> draft.items.firstOrNull { it.id == id } }
    if (pickerRow != null) {
        key(pickerRow.id) {
            DrugPickerDialog(
                drugs = drugs,
                usedDrugIds = draft.items
                    .filter { it.id != pickerRow.id }
                    .mapNotNull { it.drugId }
                    .toSet(),
                currentDrugId = pickerRow.drugId,
                onDismiss = { pickerRowId = null },
                onSelect = { drugId ->
                    val current = draft.items.firstOrNull { it.id == pickerRow.id }
                    val drug = drugs.firstOrNull { it.id == drugId }
                    if (current != null && drug != null && !drug.disabled && current.drugId != drugId) {
                        // New drug: prefill from the dictionary default (blank when
                        // there is no default), keep it editable afterwards.
                        val prefill = drug.defaultQuantity
                            ?.let { FieldRules.formatQuantity(it) }
                            ?: ""
                        draft = draft.copy(
                            items = draft.items.map { item ->
                                if (item.id == pickerRow.id) {
                                    item.copy(drugId = drugId, quantityText = prefill)
                                } else {
                                    item
                                }
                            },
                        )
                        if (rowErrors.containsKey(pickerRow.id)) {
                            rowErrors = rowErrors - pickerRow.id
                        }
                        listError = null
                        generalError = null
                    }
                    pickerRowId = null
                },
            )
        }
    }
}

/**
 * One editable combo row: drug selector (opens the picker), read-only unit shown
 * as the quantity field suffix, quantity input and row removal.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ComboItemRow(
    index: Int,
    row: ComboItemDraft,
    drug: DrugEntity?,
    error: String?,
    focusRequest: RowFocusRequest?,
    enabled: Boolean,
    onOpenPicker: () -> Unit,
    onQuantityChange: (String) -> Unit,
    onRemove: () -> Unit,
) {
    val quantityFocus = remember { FocusRequester() }
    val bringIntoView = remember { BringIntoViewRequester() }
    val showQuantity = row.drugId != null
    val drugDisabled = drug?.disabled == true
    val drugMissing = row.drugId != null && drug == null

    LaunchedEffect(focusRequest) {
        if (focusRequest != null && focusRequest.rowId == row.id) {
            withFrameNanos { }
            if (showQuantity && enabled) {
                try {
                    quantityFocus.requestFocus()
                } catch (_: IllegalStateException) {
                    // Field not attached yet; the scroll below still locates the row.
                }
            }
            try {
                bringIntoView.bringIntoView()
            } catch (_: IllegalStateException) {
                // Row not attached; nothing to scroll to.
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .bringIntoViewRequester(bringIntoView)
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surface)
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp))
                    .clickable(enabled = enabled, onClickLabel = "选择药品") { onOpenPicker() }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = drug?.name ?: if (row.drugId != null) "未知药品" else "选择药品",
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (drug != null) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (drugDisabled) {
                    Spacer(Modifier.width(4.dp))
                    StatusTag(text = "已停用")
                }
                Spacer(Modifier.width(2.dp))
                Icon(
                    imageVector = Icons.Outlined.ArrowDropDown,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(2.dp))
            IconButton(onClick = onRemove, enabled = enabled) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = "删除第 ${index + 1} 行",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (drugDisabled || drugMissing) {
            Spacer(Modifier.height(4.dp))
            HelperText(
                text = if (drugMissing) {
                    "药品不存在，请重新选择或删除该行"
                } else {
                    "该药品已停用，可保留、删除或改选其他药品"
                },
                color = AmberText,
            )
        }
        if (showQuantity) {
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = row.quantityText,
                onValueChange = onQuantityChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(quantityFocus),
                enabled = enabled,
                label = { Text("数量") },
                placeholder = { Text("如 1") },
                suffix = if (drug != null && drug.unit.isNotBlank()) {
                    {
                        Text(
                            text = drug.unit,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    null
                },
                singleLine = true,
                isError = error != null,
                supportingText = error?.let { message -> { Text(message) } },
                shape = RoundedCornerShape(10.dp),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Decimal,
                    imeAction = ImeAction.Done,
                ),
            )
        } else if (error != null) {
            Spacer(Modifier.height(4.dp))
            ErrorText(text = error)
        }
    }
}

/**
 * Drug picker for a combo row: only enabled drugs of this form, searchable.
 * Disabled drugs never appear (not even in search results). Drugs already used by
 * other rows stay visible but marked "已在组合中"; tapping them shows the PRD
 * prompt "该药品已在组合中，请直接修改数量" instead of selecting.
 */
@Composable
private fun DrugPickerDialog(
    drugs: List<DrugEntity>,
    usedDrugIds: Set<String>,
    currentDrugId: String?,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    val enabledDrugs = remember(drugs) { drugs.filter { !it.disabled } }
    val filtered = remember(enabledDrugs, query) {
        val keyword = query.trim()
        if (keyword.isEmpty()) {
            enabledDrugs
        } else {
            enabledDrugs.filter { it.name.contains(keyword, ignoreCase = true) }
        }
    }
    val focusManager = LocalFocusManager.current
    AppAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(text = "选择药品", style = MaterialTheme.typography.titleLarge)
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { value ->
                        query = value
                        message = null
                    },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("搜索药品名称") },
                    leadingIcon = {
                        Icon(imageVector = Icons.Outlined.Search, contentDescription = null)
                    },
                    trailingIcon = if (query.isNotEmpty()) {
                        {
                            IconButton(
                                onClick = {
                                    query = ""
                                    message = null
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Clear,
                                    contentDescription = "清除搜索",
                                )
                            }
                        }
                    } else {
                        null
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
                )
                message?.let { text ->
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Spacer(Modifier.height(8.dp))
                when {
                    enabledDrugs.isEmpty() -> PickerEmptyHint("还没有启用的药品，请先添加或恢复药品后再选择")
                    filtered.isEmpty() -> PickerEmptyHint("没有匹配的药品")
                    else -> {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 280.dp),
                        ) {
                            items(items = filtered, key = { it.id }) { drug ->
                                val isCurrent = drug.id == currentDrugId
                                val isUsed = drug.id in usedDrugIds
                                PickerDrugRow(
                                    drug = drug,
                                    isCurrent = isCurrent,
                                    isUsed = isUsed,
                                    onClick = {
                                        if (isUsed && !isCurrent) {
                                            message = "该药品已在组合中，请直接修改数量"
                                        } else {
                                            focusManager.clearFocus()
                                            onSelect(drug.id)
                                        }
                                    },
                                )
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, colors = primaryTextButtonColors()) {
                Text(text = "取消")
            }
        },
    )
}

@Composable
private fun PickerDrugRow(
    drug: DrugEntity,
    isCurrent: Boolean,
    isUsed: Boolean,
    onClick: () -> Unit,
) {
    val muted = isUsed && !isCurrent
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(
                onClickLabel = if (muted) "该药品已在组合中" else "选择${drug.name}",
            ) { onClick() }
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = drug.name,
                style = MaterialTheme.typography.bodyLarge,
                color = if (muted) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "单位 ${drug.unit} · 默认 " +
                    (drug.defaultQuantity?.let { FieldRules.formatQuantity(it) } ?: "未设"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (isCurrent) {
            Spacer(Modifier.width(6.dp))
            StatusTag(
                text = "当前",
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        } else if (muted) {
            Spacer(Modifier.width(6.dp))
            StatusTag(
                text = "已在组合中",
                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PickerEmptyHint(text: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
