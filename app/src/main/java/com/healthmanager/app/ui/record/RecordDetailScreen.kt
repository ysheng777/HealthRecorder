package com.healthmanager.app.ui.record

import android.app.Application
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.healthmanager.app.HealthApp
import com.healthmanager.app.data.HealthRepository
import com.healthmanager.app.data.db.DrugEntity
import com.healthmanager.app.data.db.FormEntity
import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.data.db.OptionEntity
import com.healthmanager.app.data.db.ProjectItemEntity
import com.healthmanager.app.data.db.RecordEntity
import com.healthmanager.app.domain.DrugItemValue
import com.healthmanager.app.domain.ExtensionField
import com.healthmanager.app.domain.ExtensionKinds
import com.healthmanager.app.domain.ExtensionLogic
import com.healthmanager.app.domain.ExtensionRowValue
import com.healthmanager.app.domain.FieldRules
import com.healthmanager.app.domain.FieldValue
import com.healthmanager.app.domain.KeyTypes
import com.healthmanager.app.domain.RecordFormat
import com.healthmanager.app.domain.RecordValues
import com.healthmanager.app.domain.TimeUtils
import com.healthmanager.app.ui.components.BackIconButton
import com.healthmanager.app.ui.components.ConfirmDialog
import com.healthmanager.app.ui.components.EmptyState
import com.healthmanager.app.ui.components.OnResume
import com.healthmanager.app.ui.theme.CardBg
import com.healthmanager.app.ui.theme.Danger
import com.healthmanager.app.ui.theme.DividerColor
import com.healthmanager.app.ui.theme.MainText
import com.healthmanager.app.ui.theme.PageBg
import com.healthmanager.app.ui.theme.Primary
import com.healthmanager.app.ui.theme.SecondaryText
import kotlinx.coroutines.launch

data class RecordDetailUiState(
    val loading: Boolean = true,
    val missing: Boolean = false,
    val record: RecordEntity? = null,
    val form: FormEntity? = null,
    val keys: List<KeyEntity> = emptyList(),
    val options: List<OptionEntity> = emptyList(),
    val drugs: List<DrugEntity> = emptyList(),
    val items: List<ProjectItemEntity> = emptyList(),
    val values: Map<String, FieldValue> = emptyMap(),
    val effectiveMs: Long = 0L,
    /** True while a delete request is in flight. */
    val deleting: Boolean = false,
    val snackbar: String? = null,
)

class RecordDetailViewModel(app: Application, private val recordId: String) : AndroidViewModel(app) {
    private val repo: HealthRepository = HealthApp.instance.repository
    private val _state = mutableStateOf(RecordDetailUiState())
    val state = _state

    init { refresh() }

    fun refresh() {
        viewModelScope.launch {
            runCatching {
                val record = repo.getRecord(recordId) ?: run {
                    _state.value = RecordDetailUiState(loading = false, missing = true)
                    return@launch
                }
                val form = repo.getForm(record.formId)
                val keys = form?.let { repo.getKeys(it.id) } ?: emptyList()
                val options = form?.let { repo.getOptions(it.id) } ?: emptyList()
                val drugs = form?.let { repo.getDrugs(it.id) } ?: emptyList()
                val items = form?.let { repo.getProjectItems(it.id) } ?: emptyList()
                val values = RecordValues.decode(record.valuesJson, keys)
                _state.value = RecordDetailUiState(
                    loading = false,
                    record = record,
                    form = form,
                    keys = keys,
                    options = options,
                    drugs = drugs,
                    items = items,
                    values = values,
                    effectiveMs = RecordFormat.effectiveTimeMs(record, form?.timeKeyId),
                )
            }.onFailure {
                _state.value = RecordDetailUiState(loading = false, missing = true)
            }
        }
    }

    fun delete(onDone: () -> Unit) {
        if (_state.value.deleting) return
        _state.value = _state.value.copy(deleting = true)
        viewModelScope.launch {
            runCatching { repo.deleteRecord(recordId) }
                .onSuccess {
                    _state.value = _state.value.copy(deleting = false)
                    onDone()
                }
                .onFailure { e ->
                    // L6: a failed delete must not silently restore the page; keep the record open
                    // and tell the user why it failed.
                    _state.value = _state.value.copy(
                        deleting = false,
                        missing = false,
                        snackbar = e.message?.takeIf { it.isNotBlank() } ?: "删除失败，请重试",
                    )
                }
        }
    }

    fun consumeSnackbar() {
        _state.value = _state.value.copy(snackbar = null)
    }
}

private data class DetailOptionItem(val name: String, val badge: RecordBadge? = null)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordDetailScreen(
    recordId: String,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onDeleted: () -> Unit,
) {
    val vm: RecordDetailViewModel = viewModel(
        key = "record-detail-$recordId",
        factory = object : androidx.lifecycle.ViewModelProvider.Factory {
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                @Suppress("UNCHECKED_CAST")
                return RecordDetailViewModel(HealthApp.instance, recordId) as T
            }
        },
    )
    val state by vm.state
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var confirmDelete by remember { mutableStateOf(false) }
    OnResume { vm.refresh() }

    LaunchedEffect(state.snackbar) {
        state.snackbar?.let {
            snackbar.showSnackbar(it)
            vm.consumeSnackbar()
        }
    }
    // Ignore back while a delete is running so its completion cannot pop a different page.
    val requestBack: () -> Unit = { if (!state.deleting) onBack() }
    BackHandler(enabled = true) { requestBack() }

    if (state.missing && !state.loading) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text("记录详情") },
                    navigationIcon = { BackIconButton(requestBack) },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFFF8FBFA)),
                )
            },
        ) { padding ->
            EmptyState(
                title = "记录不存在",
                message = "该记录可能已被删除。",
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
                title = { Text("记录详情") },
            )
        },
        bottomBar = {
            Surface(color = Color(0xFFF8FBFA), shadowElevation = 6.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = { confirmDelete = true },
                        enabled = !state.deleting,
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(13.dp),
                        border = BorderStroke(1.dp, Danger),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Danger),
                    ) {
                        Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.padding(end = 4.dp))
                        Text("删除")
                    }
                    Button(
                        onClick = onEdit,
                        enabled = !state.deleting,
                        modifier = Modifier.weight(1f).height(48.dp),
                        shape = RoundedCornerShape(13.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Primary),
                    ) {
                        Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.padding(end = 4.dp))
                        Text("编辑")
                    }
                }
            }
        },
    ) { padding ->
        if (state.loading) {
            Text("加载中…", color = SecondaryText, modifier = Modifier.padding(padding).padding(24.dp))
            return@Scaffold
        }
        val form = state.form
        val timeKeyId = form?.timeKeyId
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Column {
                    Text(
                        form?.name ?: "记录",
                        style = MaterialTheme.typography.bodySmall,
                        color = SecondaryText,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        TimeUtils.formatDisplay(state.effectiveMs),
                        style = MaterialTheme.typography.headlineSmall,
                        color = MainText,
                    )
                }
            }
            items(state.keys, key = { it.id }) { key ->
                val value = state.values[key.id]
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = CardBg,
                    border = BorderStroke(1.dp, DividerColor),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 11.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                key.name,
                                style = MaterialTheme.typography.labelMedium,
                                color = SecondaryText,
                                modifier = Modifier.weight(1f),
                            )
                            if (key.id == timeKeyId) {
                                Text("记录时间项目", style = MaterialTheme.typography.labelSmall, color = Primary)
                            }
                        }
                        Spacer(Modifier.height(4.dp))
                        if (key.type == KeyTypes.EXTENSION) {
                            ExtensionDetailBlock(
                                key = key,
                                value = value,
                                projectItems = state.items.filter { it.projectId == key.id },
                            )
                        } else {
                            BasicDetailContent(
                                key = key,
                                value = value,
                                options = state.options,
                                drugs = state.drugs,
                            )
                        }
                    }
                }
            }
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xFFF7FBFA),
                    border = BorderStroke(1.dp, DividerColor),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                        Text(
                            "创建时间：${TimeUtils.formatDisplay(state.record?.createdAt ?: 0L)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = SecondaryText,
                        )
                        Text(
                            "最后修改：${TimeUtils.formatDisplay(state.record?.updatedAt ?: 0L)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = SecondaryText,
                        )
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        ConfirmDialog(
            title = "删除这条记录？",
            message = "删除后无法恢复。记录时间：${TimeUtils.formatDisplay(state.effectiveMs)}",
            confirmText = "删除",
            danger = true,
            onConfirm = {
                confirmDelete = false
                vm.delete {
                    Toast.makeText(context, "已删除记录", Toast.LENGTH_SHORT).show()
                    onDeleted()
                }
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

@Composable
private fun EmptyDash() {
    Text("—", style = MaterialTheme.typography.bodyLarge, color = SecondaryText)
}

@Composable
private fun DetailText(text: String) {
    Text(text, style = MaterialTheme.typography.bodyLarge, color = MainText)
}

private fun singleDetailItems(value: FieldValue.Single, options: List<OptionEntity>): List<DetailOptionItem> {
    if (value.isTemp) {
        val label = value.tempLabel?.trim().orEmpty()
        return if (label.isEmpty()) emptyList() else listOf(DetailOptionItem(label, RecordBadge.TEMP))
    }
    val option = options.firstOrNull { it.id == value.optionId }
    return when {
        option == null -> listOf(DetailOptionItem("未知选项", RecordBadge.MISSING))
        option.disabled -> listOf(DetailOptionItem(option.label, RecordBadge.DISABLED))
        else -> listOf(DetailOptionItem(option.label))
    }
}

private fun multiDetailItems(value: FieldValue.Multi, options: List<OptionEntity>): List<DetailOptionItem> {
    val result = ArrayList<DetailOptionItem>()
    options.filter { it.id in value.optionIds }.forEach { option ->
        result.add(DetailOptionItem(option.label, if (option.disabled) RecordBadge.DISABLED else null))
    }
    value.optionIds.filter { id -> options.none { it.id == id } }.forEach { _ ->
        result.add(DetailOptionItem("未知选项", RecordBadge.MISSING))
    }
    value.tempLabels.map { it.trim() }.filter { it.isNotEmpty() }.forEach { label ->
        result.add(DetailOptionItem(label, RecordBadge.TEMP))
    }
    return result
}

/** Renders selected option/entry names joined with 「、」 and a status tag per item. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetailOptionItems(items: List<DetailOptionItem>) {
    if (items.isEmpty()) {
        EmptyDash()
        return
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        items.forEachIndexed { index, item ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(item.name, style = MaterialTheme.typography.bodyLarge, color = MainText)
                if (item.badge != null) {
                    Spacer(Modifier.width(4.dp))
                    RecordBadgeTag(item.badge)
                }
                if (index < items.lastIndex) {
                    Text("、", style = MaterialTheme.typography.bodyLarge, color = MainText)
                }
            }
        }
    }
}

@Composable
private fun BasicDetailContent(
    key: KeyEntity,
    value: FieldValue?,
    options: List<OptionEntity>,
    drugs: List<DrugEntity>,
) {
    when (value) {
        null -> EmptyDash()
        is FieldValue.Drugs -> DrugDetailRows(value.items, drugs)
        is FieldValue.Single -> DetailOptionItems(singleDetailItems(value, options))
        is FieldValue.Multi -> DetailOptionItems(multiDetailItems(value, options))
        is FieldValue.Text -> if (value.value.isBlank()) EmptyDash() else DetailText(value.value)
        else -> {
            val text = RecordFormat.formatValue(key, value, options, drugs, markDisabled = true)
            if (text.isBlank()) EmptyDash() else DetailText(text)
        }
    }
}

@Composable
private fun DrugDetailRows(items: List<DrugItemValue>, drugs: List<DrugEntity>) {
    if (items.isEmpty()) {
        EmptyDash()
        return
    }
    val byId = remember(drugs) { drugs.associateBy { it.id } }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        items.forEachIndexed { index, item ->
            val drug = byId[item.drugId]
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "${index + 1}.",
                    style = MaterialTheme.typography.bodySmall,
                    color = SecondaryText,
                    modifier = Modifier.width(22.dp),
                )
                Text(
                    buildString {
                        append(drug?.name ?: item.drugName ?: "未知药品")
                        append(" ")
                        append(FieldRules.formatQuantity(item.quantity))
                        val unit = drug?.unit ?: item.unit.orEmpty()
                        if (unit.isNotBlank()) append(" $unit")
                    },
                    style = MaterialTheme.typography.bodyLarge,
                    color = MainText,
                    modifier = Modifier.weight(1f),
                )
                if (drug?.disabled == true) {
                    RecordBadgeTag(RecordBadge.DISABLED)
                }
            }
        }
    }
}

/**
 * Extension project block on the detail page (PRD 8.2): each stored row is rendered as 「第 N 行」
 * followed by every field in type-definition order as 「字段名称：值」; empty optional fields show 「—」.
 * Dictionary entries are resolved against the current project dictionary and tagged 已停用/仅本次.
 */
@Composable
private fun ExtensionDetailBlock(
    key: KeyEntity,
    value: FieldValue?,
    projectItems: List<ProjectItemEntity>,
) {
    val snapshot = ExtensionLogic.snapshotOf(key)
    val rows = (value as? FieldValue.Extension)?.rows.orEmpty()
    if (snapshot == null || rows.isEmpty()) {
        EmptyDash()
        return
    }
    val itemById = remember(projectItems) { projectItems.associateBy { it.id } }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        rows.forEachIndexed { index, row ->
            if (index > 0) {
                HorizontalDivider(color = DividerColor)
            }
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(
                    "第 ${index + 1} 行",
                    style = MaterialTheme.typography.labelMedium,
                    color = SecondaryText,
                )
                snapshot.fields.forEach { field ->
                    ExtensionDetailField(field, row, itemById)
                }
            }
        }
    }
}

@Composable
private fun ExtensionDetailField(
    field: ExtensionField,
    row: ExtensionRowValue,
    itemById: Map<String, ProjectItemEntity>,
) {
    val label = "${field.label}："
    val content: @Composable () -> Unit = {
        when (field.kind) {
            ExtensionKinds.DICTIONARY -> {
                val entries = ArrayList<DetailOptionItem>()
                if (row.itemId != null) {
                    val item = itemById[row.itemId]
                    entries.add(
                        DetailOptionItem(
                            name = item?.name ?: "未知条目",
                            badge = when {
                                item == null -> RecordBadge.MISSING
                                item.disabled -> RecordBadge.DISABLED
                                else -> null
                            },
                        )
                    )
                }
                row.itemName?.trim()?.takeIf { it.isNotEmpty() }?.let { temp ->
                    entries.add(DetailOptionItem(temp, RecordBadge.TEMP))
                }
                if (entries.isEmpty()) EmptyDash() else DetailOptionItems(entries)
            }

            ExtensionKinds.NUMBER -> {
                val number = (row.values[field.id] as? FieldValue.Num)?.value
                if (number == null) {
                    EmptyDash()
                } else {
                    val unit = field.unit?.trim().orEmpty()
                    DetailText(FieldRules.formatNumber(number) + if (unit.isNotEmpty()) " $unit" else "")
                }
            }

            ExtensionKinds.TEXT -> {
                val text = (row.values[field.id] as? FieldValue.Text)?.value
                if (text.isNullOrBlank()) EmptyDash() else DetailText(text)
            }

            ExtensionKinds.DATETIME -> {
                val raw = (row.values[field.id] as? FieldValue.DateTime)?.value
                if (raw.isNullOrBlank()) {
                    EmptyDash()
                } else {
                    DetailText(TimeUtils.parseIsoMillis(raw)?.let { TimeUtils.formatDisplay(it) } ?: raw)
                }
            }

            ExtensionKinds.SINGLE_SELECT -> {
                val id = (row.values[field.id] as? FieldValue.Single)?.optionId
                if (id.isNullOrBlank()) {
                    EmptyDash()
                } else {
                    val option = field.options.orEmpty().firstOrNull { it.id == id }
                    DetailText(option?.label ?: "未知选项")
                }
            }

            ExtensionKinds.MULTI_SELECT -> {
                val ids = (row.values[field.id] as? FieldValue.Multi)?.optionIds?.toSet().orEmpty()
                val selected = field.options.orEmpty().filter { it.id in ids }
                if (selected.isEmpty()) EmptyDash() else DetailText(selected.joinToString("、") { it.label })
            }

            else -> EmptyDash()
        }
    }
    // Long field names stack above their value so 360dp / 1.3x font stays readable.
    if (field.label.length <= 8) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = SecondaryText)
            Box(Modifier.weight(1f)) { content() }
        }
    } else {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.bodyMedium, color = SecondaryText)
            content()
        }
    }
}
