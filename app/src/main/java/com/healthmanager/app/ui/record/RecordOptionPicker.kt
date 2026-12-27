package com.healthmanager.app.ui.record

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.data.db.OptionEntity
import com.healthmanager.app.domain.KeyTypes
import com.healthmanager.app.domain.OptionManagement

/**
 * Record-page picker for a basic single/multi-select project (PRD 6.3).
 *
 * - Saved enabled options are listed; disabled options only appear for a current value.
 * - 仅本次 values are shown with the 「仅本次」 tag; for multi-select a session draft list keeps
 *   unchecked temp names so they can be re-checked until 「完成」.
 * - New-add entry text/behaviour follows the project's `addMode` (save / temp / forbid).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OptionPickerDialog(
    key: KeyEntity,
    options: List<OptionEntity>,
    selectedSingle: String?,
    selectedSingleTemp: String?,
    selectedMulti: Set<String>,
    selectedMultiTemps: List<String>,
    onDismiss: () -> Unit,
    onPickSingle: (String) -> Unit,
    onPickSingleTemp: (String) -> Unit,
    onClearSingle: () -> Unit,
    onApplyMulti: (Set<String>, List<String>) -> Unit,
    onAddOption: (label: String, existingTempLabels: List<String>, onResult: (QuickAddResult) -> Unit) -> Unit,
    onOpenProjectEdit: () -> Unit,
) {
    val isMulti = key.type == KeyTypes.MULTI_SELECT
    val mode = optionAddMode(key)
    // M1：save 模式受每项目 200 个选项上限约束；temp 仅保存到当前记录、不写入项目配置，
    // 不受选项数上限限制；forbid 始终不允许新增。
    val saveLimitReached = mode == "save" && options.size >= OptionManagement.MAX_OPTIONS
    val canAdd = mode != "forbid" && !saveLimitReached
    val enabledOptions = remember(options) { options.filter { !it.disabled } }
    val currentTemp = selectedSingleTemp?.trim()?.takeIf { it.isNotEmpty() }
    val currentSavedOption = if (isMulti) null else selectedSingle?.let { id -> options.firstOrNull { it.id == id } }
    val currentUnknownId = if (isMulti) null else selectedSingle?.takeIf { id -> id.isNotBlank() && options.none { it.id == id } }
    val currentDisabled = currentSavedOption?.takeIf { it.disabled }
    val tempCount = if (isMulti) {
        selectedMultiTemps.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }.size
    } else {
        listOfNotNull(currentTemp).size
    }

    var query by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var newLabel by remember { mutableStateOf("") }
    var addError by remember { mutableStateOf<String?>(null) }
    var submitting by remember { mutableStateOf(false) }

    // Multi-select session state (applied only on 「完成」).
    var selectedSaved by remember { mutableStateOf(selectedMulti) }
    val initialTemps = remember {
        selectedMultiTemps.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
    }
    var sessionTemps by remember { mutableStateOf(initialTemps) }
    var selectedTemps by remember { mutableStateOf(initialTemps) }

    fun matches(text: String): Boolean = query.isBlank() || text.contains(query.trim(), ignoreCase = true)

    val hasQuery = query.isNotBlank()
    val disabledSelected = if (isMulti) options.filter { it.disabled && it.id in selectedSaved } else emptyList()
    val unknownSelected = if (isMulti) selectedSaved.filter { id -> id.isNotBlank() && options.none { it.id == id } } else emptyList()

    val shownCurrentDisabled = when {
        isMulti -> disabledSelected
        hasQuery -> emptyList()
        currentDisabled != null -> listOf(currentDisabled)
        else -> emptyList()
    }
    val shownUnknown: List<String> = if (isMulti) {
        if (hasQuery) emptyList() else unknownSelected
    } else {
        if (!hasQuery && currentUnknownId != null) listOf(currentUnknownId) else emptyList()
    }
    val shownSelectedTemps: List<String> = if (isMulti) selectedTemps.filter { matches(it) } else emptyList()
    val shownSingleTemp: String? = if (isMulti) null else currentTemp?.takeIf { matches(it) }
    val shownSessionUnselectedTemps = if (isMulti) {
        sessionTemps.filter { t -> selectedTemps.none { it.equals(t, ignoreCase = true) } && matches(t) }
    } else {
        emptyList()
    }
    val shownEnabled = enabledOptions.filter { matches(it.label) }

    val hasAnyShown = shownCurrentDisabled.isNotEmpty() || shownUnknown.isNotEmpty() ||
        shownSelectedTemps.isNotEmpty() || shownSingleTemp != null ||
        shownSessionUnselectedTemps.isNotEmpty() || shownEnabled.isNotEmpty()

    val emptyMessage: String? = when {
        hasAnyShown -> null
        hasQuery -> "没有找到『${query.trim()}』"
        enabledOptions.isEmpty() && options.isEmpty() ->
            if (mode == "forbid") "还没有选项，请先在项目编辑中添加" else "还没有选项，可直接新增选项"
        enabledOptions.isEmpty() ->
            if (mode == "forbid" || saveLimitReached) {
                "没有可选选项，请先在项目编辑中添加或恢复"
            } else {
                "没有可选选项，可直接新增选项"
            }
        else -> null
    }
    val showGoEdit = (mode == "forbid" || saveLimitReached) && enabledOptions.isEmpty()
    val canClearSingle = !isMulti && !key.required && (selectedSingle != null || currentTemp != null)
    val showSearch = options.size + tempCount > 5 || query.isNotBlank()
    val addButtonText = buildString {
        val q = query.trim()
        if (q.isEmpty()) {
            append(if (mode == "temp") "新增选项（仅本次）" else "新增选项")
        } else {
            append("新增『").append(q).append("』")
            if (mode == "temp") append("（仅本次）")
        }
    }

    fun toggleSaved(id: String, checked: Boolean) {
        selectedSaved = if (checked) selectedSaved + id else selectedSaved - id
    }

    fun toggleTemp(label: String, checked: Boolean) {
        selectedTemps = if (checked) {
            if (selectedTemps.any { it.equals(label, ignoreCase = true) }) selectedTemps else selectedTemps + label
        } else {
            selectedTemps.filterNot { it.equals(label, ignoreCase = true) }
        }
    }

    fun submitAdd() {
        if (submitting) return
        submitting = true
        addError = null
        val existingTemps = if (isMulti) sessionTemps else listOfNotNull(currentTemp)
        onAddOption(newLabel, existingTemps) { result ->
            submitting = false
            when (result) {
                is QuickAddResult.Error -> addError = result.message
                is QuickAddResult.Saved -> if (isMulti) {
                    if (selectedSaved.none { it == result.id }) selectedSaved = selectedSaved + result.id
                    adding = false
                    newLabel = ""
                    query = ""
                    addError = null
                } else {
                    adding = false
                }
                is QuickAddResult.Temp -> if (isMulti) {
                    if (sessionTemps.none { it.equals(result.label, ignoreCase = true) }) {
                        sessionTemps = sessionTemps + result.label
                    }
                    if (selectedTemps.none { it.equals(result.label, ignoreCase = true) }) {
                        selectedTemps = selectedTemps + result.label
                    }
                    adding = false
                    newLabel = ""
                    query = ""
                    addError = null
                } else {
                    adding = false
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(key.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!adding) {
                    if (showSearch) {
                        PickerSearchField(value = query, onValueChange = { query = it }, placeholder = "搜索选项")
                    }
                    if (emptyMessage != null) {
                        PickerEmptyHint(emptyMessage)
                    }
                    if (hasAnyShown) {
                        LazyColumn(
                            modifier = Modifier.heightIn(max = 300.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            if (isMulti) {
                                if (shownCurrentDisabled.isNotEmpty() || shownUnknown.isNotEmpty() || shownSelectedTemps.isNotEmpty()) {
                                    item(key = "hdr-current") { PickerSectionHeader("当前已选") }
                                    items(shownCurrentDisabled, key = { "cur-dis-${it.id}" }) { opt ->
                                        PickerChoiceRow(
                                            label = opt.label,
                                            selected = true,
                                            multi = true,
                                            badge = RecordBadge.DISABLED,
                                            note = "已停用项可保留或移除",
                                            onClick = { toggleSaved(opt.id, false) },
                                        )
                                    }
                                    items(shownUnknown, key = { "cur-unk-$it" }) { id ->
                                        PickerChoiceRow(
                                            label = "未知选项",
                                            selected = true,
                                            multi = true,
                                            badge = RecordBadge.MISSING,
                                            note = "该项已不存在，可取消选择",
                                            onClick = { toggleSaved(id, false) },
                                        )
                                    }
                                    items(shownSelectedTemps, key = { "cur-temp-$it" }) { label ->
                                        PickerChoiceRow(
                                            label = label,
                                            selected = true,
                                            multi = true,
                                            badge = RecordBadge.TEMP,
                                            note = "仅本次；可取消，取消后本次选择不再包含",
                                            onClick = { toggleTemp(label, false) },
                                        )
                                    }
                                }
                                if (shownSessionUnselectedTemps.isNotEmpty()) {
                                    item(key = "hdr-new-temp") { PickerSectionHeader("本次新增") }
                                    items(shownSessionUnselectedTemps, key = { "new-temp-$it" }) { label ->
                                        PickerChoiceRow(
                                            label = label,
                                            selected = false,
                                            multi = true,
                                            badge = RecordBadge.TEMP,
                                            onClick = { toggleTemp(label, true) },
                                        )
                                    }
                                }
                                if (shownEnabled.isNotEmpty()) {
                                    item(key = "hdr-enabled") { PickerSectionHeader("可选启用项") }
                                    items(shownEnabled, key = { "en-${it.id}" }) { opt ->
                                        val checked = opt.id in selectedSaved
                                        PickerChoiceRow(
                                            label = opt.label,
                                            selected = checked,
                                            multi = true,
                                            onClick = { toggleSaved(opt.id, !checked) },
                                        )
                                    }
                                }
                            } else {
                                if (shownCurrentDisabled.isNotEmpty() || shownUnknown.isNotEmpty() || shownSingleTemp != null) {
                                    item(key = "hdr-current") { PickerSectionHeader("当前已选") }
                                    shownCurrentDisabled.forEach { opt ->
                                        item(key = "cur-dis-${opt.id}") {
                                            PickerChoiceRow(
                                                label = opt.label,
                                                selected = true,
                                                multi = false,
                                                badge = RecordBadge.DISABLED,
                                                note = "当前停用项可保留或改选启用项",
                                                onClick = onDismiss,
                                            )
                                        }
                                    }
                                    if (shownUnknown.isNotEmpty()) {
                                        item(key = "cur-unk") {
                                            PickerChoiceRow(
                                                label = "未知选项",
                                                selected = true,
                                                multi = false,
                                                badge = RecordBadge.MISSING,
                                                note = "当前选项已不存在，请改选或清除",
                                                onClick = onDismiss,
                                            )
                                        }
                                    }
                                    if (shownSingleTemp != null) {
                                        item(key = "cur-temp") {
                                            PickerChoiceRow(
                                                label = shownSingleTemp,
                                                selected = true,
                                                multi = false,
                                                badge = RecordBadge.TEMP,
                                                note = "仅本次；可保留、清除或改选其他项",
                                                onClick = onDismiss,
                                            )
                                        }
                                    }
                                }
                                if (shownEnabled.isNotEmpty()) {
                                    item(key = "hdr-enabled") { PickerSectionHeader("可选启用项") }
                                    items(shownEnabled, key = { "en-${it.id}" }) { opt ->
                                        val checked = opt.id == currentSavedOption?.id
                                        PickerChoiceRow(
                                            label = opt.label,
                                            selected = checked,
                                            multi = false,
                                            onClick = { if (checked) onDismiss() else onPickSingle(opt.id) },
                                        )
                                    }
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
                                    newLabel = query.trim()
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
                        if (canClearSingle) {
                            TextButton(onClick = onClearSingle) { Text("清除选择") }
                        }
                    }
                    PickerModeHint(
                        if (saveLimitReached) {
                            "每个项目最多 ${OptionManagement.MAX_OPTIONS} 个选项；已达到上限，记录时不能新增，请先在项目编辑中调整。"
                        } else {
                            optionModeHint(mode)
                        },
                    )
                } else {
                    PickerAddPanel(
                        title = "新增选项",
                        hint = if (mode == "temp") {
                            "仅本次：不写入项目配置；取消本次记录后会丢弃。"
                        } else {
                            "保存到表单：立即写入项目配置，其他记录也可使用；取消本次记录不会撤销新增。"
                        },
                        nameLabel = "选项名称",
                        value = newLabel,
                        onValueChange = { newLabel = it },
                        error = addError,
                        submitting = submitting,
                        submitText = if (mode == "temp") "添加并选择" else "保存并选择",
                        onBack = {
                            adding = false
                            addError = null
                            newLabel = ""
                        },
                        onSubmit = { submitAdd() },
                    )
                }
            }
        },
        confirmButton = {
            if (isMulti && !adding) {
                TextButton(onClick = { onApplyMulti(selectedSaved, selectedTemps) }) { Text("完成") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
