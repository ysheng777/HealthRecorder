package com.healthmanager.app.ui.record

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.data.db.ProjectItemEntity
import com.healthmanager.app.domain.ExtensionField
import com.healthmanager.app.domain.ExtensionKinds
import com.healthmanager.app.domain.ExtensionLimits
import com.healthmanager.app.domain.ExtensionProjectConfig
import com.healthmanager.app.domain.ExtensionRowDraft
import com.healthmanager.app.domain.ExtensionSnapshot
import com.healthmanager.app.domain.FieldRules
import com.healthmanager.app.domain.TimeUtils
import com.healthmanager.app.ui.theme.Amber
import com.healthmanager.app.ui.theme.AmberSoft
import com.healthmanager.app.ui.theme.Coral
import com.healthmanager.app.ui.theme.Danger
import com.healthmanager.app.ui.theme.DividerColor
import com.healthmanager.app.ui.theme.MainText
import com.healthmanager.app.ui.theme.Primary
import com.healthmanager.app.ui.theme.PrimarySoft
import com.healthmanager.app.ui.theme.SecondaryText
import kotlinx.coroutines.delay

/** Identifies the row + dictionary field whose item picker is open. */
data class ExtensionPickerTarget(val keyId: String, val rowId: String, val fieldId: String)

/** Identifies the row + fixed-option field whose picker is open. */
data class FixedPickerTarget(val keyId: String, val rowId: String, val fieldId: String)

@Composable
fun ExtensionSectionHeader(
    key: KeyEntity,
    snapshot: ExtensionSnapshot,
    items: List<ProjectItemEntity>,
    error: String?,
    onQuickAdd: () -> Unit,
    onOpenProjectEdit: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(key.name, style = MaterialTheme.typography.titleSmall, color = MainText)
            if (key.required) Text(" *", color = Coral, style = MaterialTheme.typography.titleSmall)
        }
        key.hint?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = SecondaryText)
        }
        if (snapshot.hasDictionary && items.isEmpty()) {
            val mode = extensionAddMode(key) ?: "forbid"
            Surface(
                color = if (mode == "forbid") AmberSoft else PrimarySoft,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text(
                        if (mode == "forbid") "还没有条目，请先在项目编辑中添加" else "还没有条目，可直接新增条目",
                        style = MaterialTheme.typography.bodySmall,
                        color = MainText,
                    )
                    if (mode == "forbid") {
                        TextButton(onClick = onOpenProjectEdit, contentPadding = PaddingValues(0.dp)) {
                            Text("去项目编辑")
                        }
                    } else {
                        TextButton(onClick = onQuickAdd, contentPadding = PaddingValues(0.dp)) {
                            Text("新增条目")
                        }
                    }
                }
            }
        }
        if (error != null) {
            Text(error, color = Danger, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
fun ExtensionSectionFooter(
    key: KeyEntity,
    snapshot: ExtensionSnapshot,
    rowCount: Int,
    onAddRow: () -> Unit,
) {
    if (!snapshot.variableRows) return
    val atLimit = rowCount >= ExtensionLimits.MAX_ROWS
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(
            onClick = onAddRow,
            enabled = !atLimit,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
        ) {
            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(4.dp))
            Text(if (atLimit) "已达 30 行上限" else "添加一行")
        }
        Spacer(Modifier.weight(1f))
        Text(
            if (atLimit) "最多添加 30 行" else "共 $rowCount 行 / 最多 30 行",
            style = MaterialTheme.typography.labelSmall,
            color = SecondaryText,
            modifier = Modifier.padding(start = 6.dp),
        )
    }
}

/**
 * One extension row card: 「第 N 行」 header + delete action (variable-row projects only) + fields
 * in type-definition order + in-place errors ("字段名" included in each validator message).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ExtensionRowCard(
    snapshot: ExtensionSnapshot,
    projectItems: List<ProjectItemEntity>,
    row: ExtensionRowDraft,
    index: Int,
    rowError: Boolean,
    fieldErrors: Map<String, String>,
    generalErrors: List<String>,
    variableRows: Boolean,
    deleteDisabled: Boolean,
    deleteDisabledHint: String?,
    revealError: Boolean = false,
    errorTick: Int = 0,
    onPickItem: (String) -> Unit,
    onEditNumber: (String, String) -> Unit,
    onEditText: (String, String) -> Unit,
    onPickDateTime: (String) -> Unit,
    onClearDateTime: (String) -> Unit,
    onPickFixed: (String) -> Unit,
    onRemove: () -> Unit,
) {
    val itemById = remember(projectItems) { projectItems.associateBy { it.id } }
    // After the list scrolls to this row, reveal the first errored field inside it (tall rows can exceed one screen).
    val firstErrorFieldId = snapshot.fields.firstOrNull { fieldErrors[it.id] != null }?.id
    val firstErrorKey = firstErrorFieldId?.let { fieldErrors[it] } ?: generalErrors.firstOrNull()
    val revealRequester = remember { BringIntoViewRequester() }
    LaunchedEffect(firstErrorKey, errorTick, revealError) {
        if (revealError && firstErrorKey != null) {
            // Let the list-level scroll reach this row first, then reveal the exact errored field.
            delay(450)
            revealRequester.bringIntoView()
            delay(300)
            revealRequester.bringIntoView()
        }
    }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = Color.White,
        border = BorderStroke(1.dp, if (rowError) Danger else DividerColor),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("第 ${index + 1} 行", style = MaterialTheme.typography.titleSmall, color = MainText)
                if (deleteDisabled && deleteDisabledHint != null) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        deleteDisabledHint,
                        style = MaterialTheme.typography.labelSmall,
                        color = SecondaryText,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                if (variableRows) {
                    IconButton(
                        onClick = onRemove,
                        enabled = !deleteDisabled,
                        modifier = Modifier.size(34.dp),
                    ) {
                        Icon(
                            Icons.Filled.Delete,
                            contentDescription = if (deleteDisabled) {
                                "删除第 ${index + 1} 行（${deleteDisabledHint ?: "不可删除"}）"
                            } else {
                                "删除第 ${index + 1} 行"
                            },
                            tint = if (deleteDisabled) DividerColor else SecondaryText,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
            snapshot.fields.forEach { field ->
                val revealModifier = if (field.id == firstErrorFieldId) {
                    Modifier.bringIntoViewRequester(revealRequester)
                } else {
                    Modifier
                }
                Box(revealModifier) {
                    when (field.kind) {
                    ExtensionKinds.DICTIONARY -> ExtensionDictionaryField(
                        field = field,
                        row = row,
                        itemById = itemById,
                        rowIndex = index,
                        error = fieldErrors[field.id],
                        onClick = { onPickItem(field.id) },
                    )

                    ExtensionKinds.NUMBER -> ExtensionNumberField(
                        field = field,
                        rowIndex = index,
                        value = row.numbers[field.id].orEmpty(),
                        error = fieldErrors[field.id],
                        onChange = { onEditNumber(field.id, it) },
                    )

                    ExtensionKinds.TEXT -> ExtensionTextField(
                        field = field,
                        rowIndex = index,
                        value = row.texts[field.id].orEmpty(),
                        error = fieldErrors[field.id],
                        onChange = { onEditText(field.id, it) },
                    )

                    ExtensionKinds.DATETIME -> ExtensionDateTimeField(
                        field = field,
                        rowIndex = index,
                        value = row.dateTimes[field.id],
                        error = fieldErrors[field.id],
                        onPick = { onPickDateTime(field.id) },
                        onClear = { onClearDateTime(field.id) },
                    )

                    ExtensionKinds.SINGLE_SELECT -> ExtensionFixedOptionField(
                        field = field,
                        rowIndex = index,
                        isMulti = false,
                        selectedSingle = row.singles[field.id],
                        selectedMulti = emptySet(),
                        error = fieldErrors[field.id],
                        onClick = { onPickFixed(field.id) },
                    )

                    ExtensionKinds.MULTI_SELECT -> ExtensionFixedOptionField(
                        field = field,
                        rowIndex = index,
                        isMulti = true,
                        selectedSingle = null,
                        selectedMulti = row.multis[field.id].orEmpty(),
                        error = fieldErrors[field.id],
                        onClick = { onPickFixed(field.id) },
                    )

                        else -> Unit
                    }
                }
            }
            generalErrors.forEach { message ->
                Text(
                    message,
                    color = Danger,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = if (firstErrorFieldId == null && message == firstErrorKey) {
                        Modifier.bringIntoViewRequester(revealRequester)
                    } else {
                        Modifier
                    },
                )
            }
        }
    }
}

@Composable
private fun ExtensionFieldLabel(field: ExtensionField) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(field.label, style = MaterialTheme.typography.titleSmall, color = MainText)
        if (field.required) Text(" *", color = Coral, style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
private fun FieldErrorText(error: String?) {
    if (error != null) {
        Text(
            error,
            color = Danger,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(start = 4.dp, top = 3.dp),
        )
    }
}

@Composable
private fun ExtensionDictionaryField(
    field: ExtensionField,
    row: ExtensionRowDraft,
    itemById: Map<String, ProjectItemEntity>,
    rowIndex: Int,
    error: String?,
    onClick: () -> Unit,
) {
    val item = row.itemId?.let { itemById[it] }
    val temp = row.itemName?.trim()?.takeIf { it.isNotEmpty() }
    val parts = ArrayList<String>()
    if (row.itemId != null) {
        parts.add(item?.let { it.name + if (it.disabled) "（已停用）" else "" } ?: "条目已不存在")
    }
    if (temp != null) parts.add("$temp（仅本次）")
    val summary = parts.joinToString("、").takeIf { it.isNotEmpty() }
    Column {
        ExtensionFieldLabel(field)
        Spacer(Modifier.height(4.dp))
        OutlinedButton(
            onClick = onClick,
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    contentDescription = "第 ${rowIndex + 1} 行，${field.label}${if (field.required) "，必填" else ""}，当前：${summary ?: "未选择"}；点击选择条目"
                },
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, if (error != null) Danger else DividerColor),
        ) {
            Text(
                summary ?: "选择条目",
                modifier = Modifier.weight(1f),
                color = if (summary == null) SecondaryText else MainText,
                textAlign = TextAlign.Start,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(Icons.Filled.Add, contentDescription = null, tint = SecondaryText, modifier = Modifier.size(16.dp))
        }
        FieldErrorText(error)
    }
}

@Composable
private fun ExtensionNumberField(
    field: ExtensionField,
    rowIndex: Int,
    value: String,
    error: String?,
    onChange: (String) -> Unit,
) {
    val numberInput = remember { Regex("""^-?\d*(\.\d{0,2})?$""") }
    val unit = field.unit?.trim().orEmpty()
    val rangeHint = when {
        field.min != null && field.max != null ->
            "范围 ${FieldRules.formatNumber(field.min)}–${FieldRules.formatNumber(field.max)}"
        field.min != null -> "不小于 ${FieldRules.formatNumber(field.min)}"
        field.max != null -> "不大于 ${FieldRules.formatNumber(field.max)}"
        else -> null
    }
    val supporting: (@Composable () -> Unit)? = when {
        error != null -> { { Text(error, color = Danger) } }
        rangeHint != null -> { { Text(rangeHint, color = SecondaryText) } }
        else -> null
    }
    Column {
        ExtensionFieldLabel(field)
        Spacer(Modifier.height(4.dp))
        OutlinedTextField(
            value = value,
            onValueChange = { new ->
                if (new.isEmpty() || numberInput.matches(new)) onChange(new)
            },
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    contentDescription = "第 ${rowIndex + 1} 行，${field.label}${if (field.required) "，必填" else ""}" +
                        if (unit.isNotEmpty()) "，单位 $unit" else ""
                },
            singleLine = true,
            isError = error != null,
            placeholder = { Text("请输入数字", color = SecondaryText) },
            suffix = if (unit.isNotEmpty()) ({ Text(unit, color = SecondaryText) }) else null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            shape = RoundedCornerShape(12.dp),
            supportingText = supporting,
        )
    }
}

@Composable
private fun ExtensionTextField(
    field: ExtensionField,
    rowIndex: Int,
    value: String,
    error: String?,
    onChange: (String) -> Unit,
) {
    val multiline = field.multiline == true
    val maxLen = if (multiline) 500 else 200
    Column {
        ExtensionFieldLabel(field)
        Spacer(Modifier.height(4.dp))
        OutlinedTextField(
            value = value,
            onValueChange = { new ->
                // Stop accepting input past the limit; allow deleting historical over-limit text back into range.
                if (new.length <= maxLen || new.length < value.length) onChange(new)
            },
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    contentDescription = "第 ${rowIndex + 1} 行，${field.label}${if (field.required) "，必填" else ""}"
                },
            singleLine = !multiline,
            minLines = if (multiline) 3 else 1,
            maxLines = if (multiline) 8 else 1,
            isError = error != null,
            placeholder = { Text(if (multiline) "请输入内容" else "请输入", color = SecondaryText) },
            shape = RoundedCornerShape(12.dp),
            supportingText = error?.let { msg -> { Text(msg, color = Danger) } },
        )
    }
}

@Composable
private fun ExtensionDateTimeField(
    field: ExtensionField,
    rowIndex: Int,
    value: String?,
    error: String?,
    onPick: () -> Unit,
    onClear: () -> Unit,
) {
    val display = TimeUtils.parseIsoMillis(value)?.let { TimeUtils.formatDisplay(it) } ?: "请选择日期时间"
    Column {
        ExtensionFieldLabel(field)
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(
                onClick = onPick,
                modifier = Modifier
                    .weight(1f)
                    .semantics {
                        contentDescription = "第 ${rowIndex + 1} 行，${field.label}${if (field.required) "，必填" else ""}，" +
                            "当前：${if (value == null) "未选择" else display}；点击选择日期时间"
                    },
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, if (error != null) Danger else DividerColor),
            ) {
                Icon(Icons.Filled.CalendarMonth, contentDescription = null, modifier = Modifier.size(17.dp), tint = SecondaryText)
                Spacer(Modifier.width(6.dp))
                Text(display, color = if (value == null) SecondaryText else MainText)
            }
            if (!field.required && value != null) {
                IconButton(onClick = onClear) {
                    Icon(Icons.Filled.Close, contentDescription = "清除${field.label}", tint = SecondaryText)
                }
            }
        }
        FieldErrorText(error)
    }
}

@Composable
private fun ExtensionFixedOptionField(
    field: ExtensionField,
    rowIndex: Int,
    isMulti: Boolean,
    selectedSingle: String?,
    selectedMulti: Set<String>,
    error: String?,
    onClick: () -> Unit,
) {
    val options = field.options.orEmpty()
    val text: String
    val chosen: Boolean
    if (isMulti) {
        val selected = options.filter { it.id in selectedMulti }.map { it.label }
        chosen = selected.isNotEmpty()
        text = if (chosen) selected.joinToString("、") else "请选择"
    } else {
        val selected = options.firstOrNull { it.id == selectedSingle }
        chosen = selected != null
        text = selected?.label ?: "请选择"
    }
    Column {
        ExtensionFieldLabel(field)
        Spacer(Modifier.height(4.dp))
        OutlinedButton(
            onClick = onClick,
            modifier = Modifier
                .fillMaxWidth()
                .semantics {
                    contentDescription = "第 ${rowIndex + 1} 行，${field.label}${if (field.required) "，必填" else ""}，" +
                        "当前：${if (chosen) text else "未选择"}；点击选择"
                },
            shape = RoundedCornerShape(12.dp),
            border = BorderStroke(1.dp, if (error != null) Danger else DividerColor),
        ) {
            Text(
                text,
                modifier = Modifier.weight(1f),
                color = if (chosen) MainText else SecondaryText,
                textAlign = TextAlign.Start,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(Icons.Filled.Add, contentDescription = null, tint = SecondaryText, modifier = Modifier.size(16.dp))
        }
        FieldErrorText(error)
    }
}

/**
 * Dictionary item picker for one extension row (PRD 6.3 / 7.4).
 *
 * Groups: 当前已选 (disabled/unknown saved item or current 仅本次 item), 本次新增 (other record-level
 * temp draft items usable across rows), 可选启用项 (enabled saved items). Search matches enabled items
 * and temp items/drafts only (never disabled items). Add entry follows the project's addMode.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExtensionItemPickerDialog(
    key: KeyEntity,
    field: ExtensionField,
    config: ExtensionProjectConfig,
    row: ExtensionRowDraft,
    tempDraft: List<String>,
    mode: String,
    onDismiss: () -> Unit,
    onPickItem: (String) -> Unit,
    onPickTemp: (String) -> Unit,
    onClear: () -> Unit,
    onAddItem: (label: String, onResult: (QuickAddResult) -> Unit) -> Unit,
    onOpenProjectEdit: () -> Unit,
) {
    val items = config.items
    val canAdd = mode != "forbid"
    val enabledItems = remember(items) { items.filter { !it.disabled } }
    val currentItemId = row.itemId?.takeIf { it.isNotBlank() }
    val currentItem = currentItemId?.let { id -> items.firstOrNull { it.id == id } }
    val currentTemp = row.itemName?.trim()?.takeIf { it.isNotEmpty() }
    val currentUnknown = currentItemId != null && currentItem == null
    val currentDisabled = currentItem?.takeIf { it.disabled }
    val effectiveTemps = remember(tempDraft, currentTemp) {
        (tempDraft + listOfNotNull(currentTemp)).map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
    }

    var query by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var addError by remember { mutableStateOf<String?>(null) }
    var submitting by remember { mutableStateOf(false) }

    fun matches(text: String): Boolean = query.isBlank() || text.contains(query.trim(), ignoreCase = true)

    val hasQuery = query.isNotBlank()
    val shownCurrentDisabled = if (!hasQuery && currentDisabled != null) listOf(currentDisabled) else emptyList()
    val shownCurrentUnknown = !hasQuery && currentUnknown
    val shownCurrentTemp = currentTemp?.takeIf { matches(it) }
    val shownDraftTemps = effectiveTemps.filter { t ->
        currentTemp == null || !t.equals(currentTemp, ignoreCase = true)
    }.filter { matches(it) }
    val shownEnabled = enabledItems.filter { matches(it.name) }
    val hasShown = shownCurrentDisabled.isNotEmpty() || shownCurrentUnknown || shownCurrentTemp != null ||
        shownDraftTemps.isNotEmpty() || shownEnabled.isNotEmpty()

    val emptyMessage: String? = when {
        hasShown -> null
        hasQuery -> "没有找到『${query.trim()}』"
        enabledItems.isEmpty() && items.isEmpty() ->
            if (mode == "forbid") "还没有条目，请先在项目编辑中添加" else "还没有条目，可直接新增条目"
        enabledItems.isEmpty() ->
            if (mode == "forbid") "没有可选条目，请先在项目编辑中添加或恢复" else "没有可选条目，可直接新增条目"
        else -> null
    }
    val showGoEdit = mode == "forbid" && enabledItems.isEmpty()
    val canClear = !field.required && (currentItemId != null || currentTemp != null)
    val showSearch = items.size + effectiveTemps.size > 5 || query.isNotBlank()
    val addButtonText = buildString {
        val q = query.trim()
        if (q.isEmpty()) {
            append(if (mode == "temp") "新增条目（仅本次）" else "新增条目")
        } else {
            append("新增『").append(q).append("』")
            if (mode == "temp") append("（仅本次）")
        }
    }

    fun submitAdd() {
        if (submitting) return
        submitting = true
        addError = null
        onAddItem(newName) { result ->
            submitting = false
            when (result) {
                is QuickAddResult.Error -> addError = result.message
                else -> {
                    // Single-select: the screen closes the picker after the row is updated.
                    adding = false
                    newName = ""
                    addError = null
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(field.label) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!adding) {
                    if (showSearch) {
                        PickerSearchField(value = query, onValueChange = { query = it }, placeholder = "搜索条目")
                    }
                    if (emptyMessage != null) {
                        PickerEmptyHint(emptyMessage)
                    }
                    if (hasShown) {
                        LazyColumn(
                            modifier = Modifier.heightIn(max = 300.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            if (shownCurrentDisabled.isNotEmpty() || shownCurrentUnknown || shownCurrentTemp != null) {
                                item(key = "hdr-current") { PickerSectionHeader("当前已选") }
                                items(shownCurrentDisabled, key = { "cur-dis-${it.id}" }) { item ->
                                    PickerChoiceRow(
                                        label = item.name,
                                        selected = true,
                                        multi = false,
                                        badge = RecordBadge.DISABLED,
                                        note = "当前停用项可保留或改选启用项",
                                        onClick = onDismiss,
                                    )
                                }
                                if (shownCurrentUnknown) {
                                    item(key = "cur-unk") {
                                        PickerChoiceRow(
                                            label = "条目已不存在",
                                            selected = true,
                                            multi = false,
                                            badge = RecordBadge.MISSING,
                                            note = "当前条目已不存在，请改选或清除",
                                            onClick = onDismiss,
                                        )
                                    }
                                }
                                shownCurrentTemp?.let { label ->
                                    item(key = "cur-temp") {
                                        PickerChoiceRow(
                                            label = label,
                                            selected = true,
                                            multi = false,
                                            badge = RecordBadge.TEMP,
                                            note = if (currentItemId != null) {
                                                "仅本次；点击可清空当前保存条目并保留该仅本次条目"
                                            } else {
                                                "仅本次；可保留、清除或改选其他项"
                                            },
                                            onClick = {
                                                if (currentItemId != null) onPickTemp(label) else onDismiss()
                                            },
                                        )
                                    }
                                }
                            }
                            if (shownDraftTemps.isNotEmpty()) {
                                item(key = "hdr-new-temp") { PickerSectionHeader("本次新增") }
                                items(shownDraftTemps, key = { "new-temp-$it" }) { label ->
                                    PickerChoiceRow(
                                        label = label,
                                        selected = false,
                                        multi = false,
                                        badge = RecordBadge.TEMP,
                                        onClick = { onPickTemp(label) },
                                    )
                                }
                            }
                            if (shownEnabled.isNotEmpty()) {
                                item(key = "hdr-enabled") { PickerSectionHeader("可选启用项") }
                                items(shownEnabled, key = { "en-${it.id}" }) { item ->
                                    val checked = currentItem == item
                                    PickerChoiceRow(
                                        label = item.name,
                                        selected = checked,
                                        multi = false,
                                        onClick = {
                                            if (checked && currentTemp == null && !currentUnknown) onDismiss() else onPickItem(item.id)
                                        },
                                    )
                                }
                            }
                        }
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        if (canAdd) {
                            TextButton(
                                onClick = {
                                    adding = true
                                    newName = query.trim()
                                    addError = null
                                },
                            ) {
                                Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(addButtonText)
                            }
                        }
                        if (showGoEdit) {
                            TextButton(onClick = onOpenProjectEdit) { Text("去项目编辑") }
                        }
                        if (canClear) {
                            TextButton(onClick = onClear) { Text("清除选择") }
                        }
                    }
                    PickerModeHint(itemModeHint(mode))
                } else {
                    PickerAddPanel(
                        title = "新增条目",
                        hint = if (mode == "temp") {
                            "仅本次：不写入项目字典；取消本次记录后会丢弃。"
                        } else {
                            "保存到表单：立即写入项目字典，所有行与后续记录均可使用；取消本次记录不会撤销新增。"
                        },
                        nameLabel = "条目名称",
                        value = newName,
                        onValueChange = { newName = it },
                        error = addError,
                        submitting = submitting,
                        submitText = if (mode == "temp") "添加并选择" else "保存并选择",
                        onBack = {
                            adding = false
                            addError = null
                            newName = ""
                        },
                        onSubmit = { submitAdd() },
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/**
 * Picker for a fixed-option (single/multi) extension field (PRD v1.3 4.5.3 / 7.3). Options cannot be
 * added, disabled or reordered here.
 *
 * - More than 5 fixed options show a search field that matches only this field's option labels
 *   (English case-insensitive); a multi-select session is still applied only on 「完成」.
 * - The current value (single [selectedSingle], or selected/staged IDs for multi) always stays
 *   visible: when it does not match the search it is listed under 「当前已选」 so it can be kept.
 * - An empty option list cannot be produced by the type designer (1–20 options); if a stale
 *   snapshot ever has none, the hint points at the type design rather than project editing.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FixedOptionPickerDialog(
    field: ExtensionField,
    rowIndex: Int,
    selectedSingle: String?,
    selectedMulti: Set<String>,
    onDismiss: () -> Unit,
    onPickSingle: (String?) -> Unit,
    onApplyMulti: (Set<String>) -> Unit,
) {
    val isMulti = field.kind == ExtensionKinds.MULTI_SELECT
    val options = remember(field) { field.options.orEmpty() }
    // Drop any stale IDs that no longer belong to this field's fixed options.
    val initialSelected = remember(selectedMulti, options) {
        selectedMulti.filter { id -> options.any { it.id == id } }.toSet()
    }
    var selected by remember { mutableStateOf(initialSelected) }
    var query by remember { mutableStateOf("") }

    val hasQuery = query.isNotBlank()
    fun matches(label: String): Boolean = !hasQuery || label.contains(query.trim(), ignoreCase = true)

    val filtered = options.filter { matches(it.label) }
    // Keep the current value visible even when it does not match the search: the value stored when
    // the picker opened plus any session selection for multi-select.
    val currentIds: Set<String> = if (isMulti) selected + initialSelected else setOfNotNull(selectedSingle)
    val nonMatchingCurrent = if (hasQuery) {
        options.filter { it.id in currentIds && !matches(it.label) }
    } else {
        emptyList()
    }
    val unknownSingle = !isMulti && selectedSingle != null && options.none { it.id == selectedSingle }
    val showSearch = options.size > 5 || hasQuery
    val noMatch = hasQuery && filtered.isEmpty()
    val canClearSingle = !isMulti && !field.required && selectedSingle != null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${field.label}（第 ${rowIndex + 1} 行）") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (options.isEmpty()) {
                    // Fixed options are configured in the type designer (1–20); an empty list means
                    // an inconsistent type/project snapshot, not something to fix in project edit.
                    PickerEmptyHint("该字段没有可用选项，请检查类型设计")
                } else {
                    if (showSearch) {
                        PickerSearchField(value = query, onValueChange = { query = it }, placeholder = "搜索选项")
                    }
                    if (nonMatchingCurrent.isNotEmpty() || unknownSingle || filtered.isNotEmpty()) {
                        LazyColumn(
                            modifier = Modifier.heightIn(max = 300.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            if (nonMatchingCurrent.isNotEmpty() || unknownSingle) {
                                item(key = "hdr-current") { PickerSectionHeader("当前已选") }
                                items(nonMatchingCurrent, key = { "cur-${it.id}" }) { opt ->
                                    PickerChoiceRow(
                                        label = opt.label,
                                        selected = if (isMulti) opt.id in selected else true,
                                        multi = isMulti,
                                        note = if (isMulti) {
                                            if (opt.id in selected) {
                                                "当前已选；可取消勾选后点「完成」"
                                            } else {
                                                "本次已取消；勾选可恢复，点「完成」生效"
                                            }
                                        } else {
                                            "当前值；点按保留"
                                        },
                                        onClick = {
                                            if (isMulti) {
                                                selected = if (opt.id in selected) selected - opt.id else selected + opt.id
                                            } else {
                                                onDismiss()
                                            }
                                        },
                                    )
                                }
                                if (unknownSingle) {
                                    item(key = "cur-unknown") {
                                        PickerChoiceRow(
                                            label = "当前选项已不存在",
                                            selected = true,
                                            multi = false,
                                            badge = RecordBadge.MISSING,
                                            note = "请改选或清除",
                                            onClick = onDismiss,
                                        )
                                    }
                                }
                            }
                            if (filtered.isNotEmpty()) {
                                item(key = "hdr-options") {
                                    PickerSectionHeader(if (hasQuery) "匹配选项" else "选项")
                                }
                                items(filtered, key = { "opt-${it.id}" }) { opt ->
                                    val checked = if (isMulti) opt.id in selected else opt.id == selectedSingle
                                    PickerChoiceRow(
                                        label = opt.label,
                                        selected = checked,
                                        multi = isMulti,
                                        onClick = {
                                            if (isMulti) {
                                                selected = if (checked) selected - opt.id else selected + opt.id
                                            } else {
                                                onPickSingle(opt.id)
                                            }
                                        },
                                    )
                                }
                            }
                        }
                    }
                    // Shown below any 「当前已选」 rows so a non-matching current value stays visible
                    // while the empty state still explains that the search matched no other option.
                    if (noMatch) {
                        PickerEmptyHint("没有找到『${query.trim()}』")
                    }
                }
                if ((options.isNotEmpty() && hasQuery) || canClearSingle) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        if (options.isNotEmpty() && hasQuery) {
                            TextButton(onClick = { query = "" }) { Text("清除搜索") }
                        }
                        if (canClearSingle) {
                            TextButton(onClick = { onPickSingle(null) }) { Text("清除选择") }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (isMulti) {
                TextButton(onClick = { onApplyMulti(selected) }) { Text("完成") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
