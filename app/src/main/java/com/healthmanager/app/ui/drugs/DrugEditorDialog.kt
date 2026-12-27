package com.healthmanager.app.ui.drugs

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.healthmanager.app.data.DrugUsageSummary
import com.healthmanager.app.data.db.DrugEntity
import com.healthmanager.app.domain.DrugEditDraft
import com.healthmanager.app.domain.FieldRules
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Add/edit drug dialog.
 *
 * - Local validation blocks saving and focuses the first invalid field.
 * - Editing a drug whose name or unit changes first asks the repository for its
 *   usage; when it is referenced by records or combos, a second confirmation
 *   explains the impact before the instant save.
 * - Default quantity only affects future drug rows; the helper text says so.
 * - A failed save keeps the dialog (and the user's input) open and shows the
 *   [com.healthmanager.app.data.HealthException] message inline.
 */
@Composable
internal fun DrugEditorDialog(
    editing: DrugEntity?,
    allDrugs: List<DrugEntity>,
    onDismiss: () -> Unit,
    onSave: suspend (name: String, unit: String, defaultQuantity: Double?) -> Unit,
    onLoadUsage: suspend () -> DrugUsageSummary,
    onSaved: (String) -> Unit,
) {
    var draft by remember {
        mutableStateOf(
            DrugEditDraft(
                id = editing?.id,
                name = editing?.name ?: "",
                unit = editing?.unit ?: "片",
                defaultQuantityText = editing?.defaultQuantity?.let { FieldRules.formatQuantity(it) } ?: "",
            )
        )
    }
    var nameError by remember { mutableStateOf<String?>(null) }
    var unitError by remember { mutableStateOf<String?>(null) }
    var defaultError by remember { mutableStateOf<String?>(null) }
    var generalError by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var pendingUsage by remember { mutableStateOf<DrugUsageSummary?>(null) }
    val scope = rememberCoroutineScope()
    val scrollState = rememberScrollState()
    val nameFocus = remember { FocusRequester() }
    val unitFocus = remember { FocusRequester() }
    val defaultFocus = remember { FocusRequester() }

    fun launchSave() {
        if (saving) return
        val trimmedName = draft.name.trim()
        val trimmedUnit = draft.unit.trim()
        val defaultQuantity = draft.defaultQuantityText.trim()
            .takeIf { it.isNotEmpty() }
            ?.let { FieldRules.parseQuantity(it) }
        val editingNow = editing
        saving = true
        generalError = null
        scope.launch {
            try {
                onSave(trimmedName, trimmedUnit, defaultQuantity)
                onSaved(if (editingNow == null) "已添加药品『$trimmedName』" else "已保存药品『$trimmedName』")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                generalError = e.toUserMessage("保存药品失败，请重试")
            } finally {
                saving = false
            }
        }
    }

    fun requestSave() {
        if (saving) return
        generalError = null
        val existingDrugs = allDrugs.filter { it.id != editing?.id }
        val nameErr = DrugValidation.validateDrugName(draft.name, existingDrugs)
        val unitErr = DrugValidation.validateDrugUnit(draft.unit)
        val defaultErr = DrugValidation.validateDefaultQuantity(draft.defaultQuantityText)
        nameError = nameErr
        unitError = unitErr
        defaultError = defaultErr
        if (nameErr != null || unitErr != null || defaultErr != null) {
            when {
                nameErr != null -> runCatching { nameFocus.requestFocus() }
                unitErr != null -> runCatching { unitFocus.requestFocus() }
                defaultErr != null -> runCatching { defaultFocus.requestFocus() }
            }
            return
        }
        val editingNow = editing
        val nameOrUnitChanged = editingNow != null &&
            (draft.name.trim() != editingNow.name || draft.unit.trim() != editingNow.unit)
        if (editingNow != null && nameOrUnitChanged) {
            // Usage lookup is async; keep the dialog locked while it runs.
            saving = true
            scope.launch {
                try {
                    val usage = onLoadUsage()
                    saving = false
                    if (usage.recordCount > 0 || usage.comboCount > 0) {
                        pendingUsage = usage
                    } else {
                        launchSave()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    generalError = e.toUserMessage("保存药品失败，请重试")
                    saving = false
                }
            }
        } else {
            launchSave()
        }
    }

    AppAlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = {
            Text(
                text = if (editing == null) "添加药品" else "编辑药品",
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
                    label = { Text(requiredLabel("药品名称")) },
                    placeholder = { Text("如：氨氯地平") },
                    singleLine = true,
                    isError = nameError != null,
                    supportingText = nameError?.let { message -> { Text(message) } },
                    shape = RoundedCornerShape(10.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = draft.unit,
                    onValueChange = { value ->
                        draft = draft.copy(unit = value)
                        if (unitError != null) unitError = null
                        if (generalError != null) generalError = null
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(unitFocus),
                    enabled = !saving,
                    label = { Text(requiredLabel("单位")) },
                    placeholder = { Text("如：片、粒、ml") },
                    singleLine = true,
                    isError = unitError != null,
                    supportingText = {
                        Text(unitError ?: "默认「片」，可改为「粒」「袋」「ml」等，最多 $MAX_UNIT_LENGTH 个字符")
                    },
                    shape = RoundedCornerShape(10.dp),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = draft.defaultQuantityText,
                    onValueChange = { value ->
                        draft = draft.copy(defaultQuantityText = value)
                        if (defaultError != null) defaultError = null
                        if (generalError != null) generalError = null
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(defaultFocus),
                    enabled = !saving,
                    label = { Text("默认数量（选填）") },
                    placeholder = { Text("未设") },
                    singleLine = true,
                    isError = defaultError != null,
                    supportingText = {
                        Text(
                            defaultError
                                ?: "留空表示选药后不自动填入。修改只影响之后新增的药品行，不影响已保存记录与组合。",
                        )
                    },
                    shape = RoundedCornerShape(10.dp),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Decimal,
                        imeAction = ImeAction.Done,
                    ),
                )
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

    // Second confirmation: only when the edited drug is already referenced and
    // its name or unit actually changes.
    val usage = pendingUsage
    val old = editing
    if (usage != null && old != null) {
        val newName = draft.name.trim()
        val newUnit = draft.unit.trim()
        val changes = buildList {
            if (newName != old.name) add("名称：『${old.name}』→『$newName』")
            if (newUnit != old.unit) add("单位：『${old.unit}』→『$newUnit』")
        }
        val message = buildString {
            append("已有 ${usage.recordCount} 条记录、${usage.comboCount} 个组合使用该药品。")
            append("\n修改后，历史记录与组合将显示新的名称/单位，历史记录中的数量不变。")
            if (changes.isNotEmpty()) {
                append("\n\n")
                append(changes.joinToString("\n"))
            }
        }
        AppAlertDialog(
            onDismissRequest = { if (!saving) pendingUsage = null },
            title = {
                Text(
                    text = "修改已使用的药品？",
                    style = MaterialTheme.typography.titleLarge,
                )
            },
            text = {
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (!saving) {
                            pendingUsage = null
                            launchSave()
                        }
                    },
                    enabled = !saving,
                    colors = primaryTextButtonColors(),
                ) {
                    Text(text = "确认修改")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { if (!saving) pendingUsage = null },
                    enabled = !saving,
                    colors = primaryTextButtonColors(),
                ) {
                    Text(text = "取消")
                }
            },
        )
    }
}
