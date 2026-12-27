package com.healthmanager.app.ui.form

import android.app.Application
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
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
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.healthmanager.app.BuildConfig
import com.healthmanager.app.HealthApp
import com.healthmanager.app.backup.BackupException
import com.healthmanager.app.backup.BackupManager
import com.healthmanager.app.backup.ExportFile
import com.healthmanager.app.data.HealthRepository
import com.healthmanager.app.data.db.DrugEntity
import com.healthmanager.app.data.db.FormEntity
import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.data.db.OptionEntity
import com.healthmanager.app.data.db.ProjectItemEntity
import com.healthmanager.app.data.db.RecordEntity
import com.healthmanager.app.domain.KeyTypes
import com.healthmanager.app.domain.RecordFormat
import com.healthmanager.app.domain.TimeUtils
import com.healthmanager.app.ui.components.BackIconButton
import com.healthmanager.app.ui.components.ConfirmDialog
import com.healthmanager.app.ui.components.EmptyState
import com.healthmanager.app.ui.components.OnResume
import com.healthmanager.app.ui.components.showDatePicker
import com.healthmanager.app.ui.theme.CardBg
import com.healthmanager.app.ui.theme.Danger
import com.healthmanager.app.ui.theme.DividerColor
import com.healthmanager.app.ui.theme.MainText
import com.healthmanager.app.ui.theme.PageBg
import com.healthmanager.app.ui.theme.Primary
import com.healthmanager.app.ui.theme.PrimaryDark
import com.healthmanager.app.ui.theme.PrimarySoft
import com.healthmanager.app.ui.theme.SecondaryText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import java.time.LocalDate

/**
 * LazyColumn items rendered before the first record card when records are shown (PRD v1.2 5.4.2):
 * ① info bar (always) ② search box ③ date-filter chips ④ result count / copy row. Used to turn a
 * record index into a LazyColumn item index for highlight scrolling.
 */
private const val RECORD_LIST_PREFIX_ITEMS = 4

/** How long a pending highlight waits for the just-saved record to appear in the records flow. */
private const val HIGHLIGHT_LOAD_TIMEOUT_MS = 2_000L

enum class DateRangePreset { ALL, TODAY, DAYS_7, DAYS_30, CUSTOM }

data class FormFilter(
    val query: String = "",
    val preset: DateRangePreset = DateRangePreset.ALL,
    val customStart: Long? = null,
    val customEnd: Long? = null,
)

data class RecordCardUi(
    val record: RecordEntity,
    val effectiveMs: Long,
    val items: List<Pair<String, String>>,
    val hiddenCount: Int,
    val searchText: String,
)

data class FormDetailUiState(
    val loading: Boolean = true,
    val form: FormEntity? = null,
    val keys: List<KeyEntity> = emptyList(),
    val options: List<OptionEntity> = emptyList(),
    val drugs: List<DrugEntity> = emptyList(),
    val totalRecords: Int = 0,
    val visibleRecords: List<RecordCardUi> = emptyList(),
    /** IDs of every record in the form, ignoring the current search/date filter. */
    val allRecordIds: Set<String> = emptySet(),
    val filter: FormFilter = FormFilter(),
    val highlightId: String? = null,
    val error: String? = null,
) {
    val usableKeys: List<KeyEntity> get() = keys.filter { it.id != form?.timeKeyId }
    val hasUsableKeys: Boolean get() = usableKeys.isNotEmpty()
    val hasDrugKey: Boolean get() = keys.any { it.type == KeyTypes.DRUG_ITEMS }
    val filtered: Boolean get() = filter.query.isNotBlank() || filter.preset != DateRangePreset.ALL
}

class FormDetailViewModel(app: Application, private val formId: String) : AndroidViewModel(app) {
    private val repo: HealthRepository = HealthApp.instance.repository
    private val backup = BackupManager(HealthApp.instance.database, BuildConfig.VERSION_NAME)
    private val filterState = MutableStateFlow(FormFilter())
    private val highlightState = MutableStateFlow<String?>(null)
    private val _state = MutableStateFlow(FormDetailUiState())
    val state: StateFlow<FormDetailUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            combine(
                repo.form(formId),
                repo.keys(formId),
                repo.options(formId),
                repo.drugs(formId),
                repo.records(formId),
            ) { form, keys, options, drugs, records ->
                RawData(form, keys, options, drugs, records)
            }.combine(repo.projectItems(formId)) { data, items -> data.copy(items = items) }
                .combine(filterState) { data, filter -> data to filter }
                .combine(highlightState) { pair, highlight -> Triple(pair.first, pair.second, highlight) }
                .collect { (data, filter, highlight) ->
                    _state.value = buildState(data, filter, highlight)
                }
        }
    }

    private data class RawData(
        val form: FormEntity?,
        val keys: List<KeyEntity>,
        val options: List<OptionEntity>,
        val drugs: List<DrugEntity>,
        val records: List<RecordEntity>,
        val items: List<ProjectItemEntity> = emptyList(),
    )

    private fun buildState(data: RawData, filter: FormFilter, highlight: String?): FormDetailUiState {
        val form = data.form ?: return FormDetailUiState(
            loading = false,
            filter = filter,
            highlightId = highlight,
            error = "表单不存在",
        )
        val timeKeyId = form.timeKeyId
        val cards = data.records.map { record ->
            val allItems = RecordFormat.cardItems(record, data.keys, timeKeyId, data.options, data.drugs, data.items)
            val shown: List<Pair<String, String>>
            val hidden: Int
            if (allItems.size > 4) {
                shown = allItems.take(3)
                hidden = allItems.size - 3
            } else {
                shown = allItems
                hidden = 0
            }
            RecordCardUi(
                record = record,
                effectiveMs = RecordFormat.effectiveTimeMs(record, timeKeyId),
                items = shown,
                hiddenCount = hidden,
                searchText = RecordFormat.searchText(record, data.keys, timeKeyId, data.options, data.drugs, data.items),
            )
        }
        val filtered = cards.filter { card ->
            if (filter.query.isNotBlank() && !card.searchText.contains(filter.query.trim().lowercase())) false
            else inDateRange(card.effectiveMs, filter)
        }.sortedWith(
            compareByDescending<RecordCardUi> { it.effectiveMs }
                .thenByDescending { it.record.createdAt }
                .thenBy { it.record.id }
        )
        return FormDetailUiState(
            loading = false,
            form = form,
            keys = data.keys,
            options = data.options,
            drugs = data.drugs,
            totalRecords = data.records.size,
            visibleRecords = filtered,
            allRecordIds = data.records.mapTo(HashSet()) { it.id },
            filter = filter,
            highlightId = highlight,
        )
    }

    private fun inDateRange(ms: Long, filter: FormFilter): Boolean {
        val date = TimeUtils.localDate(ms)
        val today = LocalDate.now()
        return when (filter.preset) {
            DateRangePreset.ALL -> true
            DateRangePreset.TODAY -> date == today
            DateRangePreset.DAYS_7 -> !date.isBefore(today.minusDays(6)) && !date.isAfter(today)
            DateRangePreset.DAYS_30 -> !date.isBefore(today.minusDays(29)) && !date.isAfter(today)
            DateRangePreset.CUSTOM -> {
                val s = filter.customStart?.let { TimeUtils.localDate(it) }
                val e = filter.customEnd?.let { TimeUtils.localDate(it) }
                (s == null || !date.isBefore(s)) && (e == null || !date.isAfter(e))
            }
        }
    }

    fun setQuery(query: String) {
        filterState.value = filterState.value.copy(query = query)
    }

    fun setPreset(preset: DateRangePreset, customStart: Long? = null, customEnd: Long? = null) {
        filterState.value = filterState.value.copy(
            preset = preset,
            customStart = if (preset == DateRangePreset.CUSTOM) customStart else null,
            customEnd = if (preset == DateRangePreset.CUSTOM) customEnd else null,
        )
    }

    fun clearFilters() {
        filterState.value = FormFilter()
    }

    suspend fun exportExcel(): ExportFile = backup.exportFormExcel(formId)

    suspend fun exportJson(includeRecords: Boolean): ExportFile = backup.exportFormJson(formId, includeRecords)

    fun deleteForm(onDone: () -> Unit) {
        viewModelScope.launch {
            runCatching { repo.deleteForm(formId) }
                .onSuccess {
                    runCatching { HealthApp.instance.scheduler.scheduleAll() }
                    onDone()
                }
                .onFailure { _state.value = _state.value.copy(error = it.message ?: "删除失败，请重试") }
        }
    }

    fun consumeError() {
        _state.value = _state.value.copy(error = null)
    }

    /**
     * Requests highlight for a record that was just saved (PRD v1.2 5.4.2 / v1.3 7.5.2).
     *
     * A freshly opened form detail may still be on its first emission and the Room records flow can
     * deliver the just-saved row a moment after navigation returns, so wait until the form and the
     * record are loaded. Only when the record would be hidden by the current keyword/date filter
     * are the filters cleared (restoring 「全部」); otherwise they are kept.
     */
    fun applyHighlightIfNeeded(recordId: String) {
        viewModelScope.launch {
            val loaded = withTimeoutOrNull(HIGHLIGHT_LOAD_TIMEOUT_MS) {
                state.first { st ->
                    !st.loading && (st.form == null || st.allRecordIds.contains(recordId))
                }
                true
            } ?: false
            if (!loaded) return@launch
            val current = _state.value
            if (current.form == null) return@launch
            if (current.visibleRecords.none { it.record.id == recordId }) {
                // The new record is hidden by the current keyword/date filter: restore 「全部」.
                filterState.value = FormFilter()
            }
            highlightState.value = recordId
        }
    }

    fun clearHighlight() {
        highlightState.value = null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FormDetailScreen(
    formId: String,
    highlightRecordId: String?,
    onHighlightConsumed: () -> Unit,
    onBack: () -> Unit,
    onEditForm: () -> Unit,
    onManageKeys: () -> Unit,
    onManageDrugs: () -> Unit,
    onOpenRecord: (String) -> Unit,
    onEditRecord: (String) -> Unit,
    onAddRecord: () -> Unit,
    onCopyRecord: (String) -> Unit,
    onDeleted: () -> Unit,
) {
    val vm: FormDetailViewModel = viewModel(key = "form-$formId", factory = object : androidx.lifecycle.ViewModelProvider.Factory {
        override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
            @Suppress("UNCHECKED_CAST")
            return FormDetailViewModel(HealthApp.instance, formId) as T
        }
    })
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    var menuOpen by remember { mutableStateOf(false) }
    var showDeleteForm by remember { mutableStateOf(false) }
    var showJsonDialog by remember { mutableStateOf(false) }
    var showExcelWarning by remember { mutableStateOf(false) }
    var showCustomDate by remember { mutableStateOf(false) }
    var pendingExport by remember { mutableStateOf<ExportFile?>(null) }

    val xlsxLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")) { uri ->
        writeExport(context, uri, pendingExport) { msg -> scope.launch { snackbar.showSnackbar(msg) } }
        pendingExport = null
    }
    val jsonLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        writeExport(context, uri, pendingExport) { msg -> scope.launch { snackbar.showSnackbar(msg) } }
        pendingExport = null
    }

    OnResume {
        // Flows keep data fresh; nothing else needed here.
    }

    LaunchedEffect(highlightRecordId) {
        val id = highlightRecordId ?: return@LaunchedEffect
        // The view model owns the pending request (it waits for the form/record to load and clears
        // filters only if the record would be hidden), so the navigation target can be released now.
        vm.applyHighlightIfNeeded(id)
        onHighlightConsumed()
    }
    LaunchedEffect(state.highlightId, state.visibleRecords, state.hasUsableKeys) {
        val id = state.highlightId ?: return@LaunchedEffect
        if (!state.hasUsableKeys) {
            // Records are not rendered when the form has no usable project; don't keep a highlight
            // pending that would otherwise fire on a later visit.
            vm.clearHighlight()
            return@LaunchedEffect
        }
        val index = state.visibleRecords.indexOfFirst { it.record.id == id }
        if (index >= 0) {
            // Record cards follow the fixed prefix items; see RECORD_LIST_PREFIX_ITEMS.
            listState.animateScrollToItem(RECORD_LIST_PREFIX_ITEMS + index)
            delay(2200)
            vm.clearHighlight()
        }
    }
    LaunchedEffect(state.error) {
        state.error?.let {
            snackbar.showSnackbar(it)
            vm.consumeError()
        }
    }

    Scaffold(
        containerColor = PageBg,
        snackbarHost = { SnackbarHost(snackbar) },
        topBar = {
            TopAppBar(
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFFF8FBFA), titleContentColor = MainText),
                navigationIcon = { BackIconButton(onBack) },
                title = {
                    Text(
                        state.form?.name ?: "表单详情",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                actions = {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "更多", tint = MainText)
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(text = { Text("编辑表单") }, onClick = { menuOpen = false; onEditForm() })
            DropdownMenuItem(text = { Text("管理项目") }, onClick = { menuOpen = false; onManageKeys() })
                        if (state.hasDrugKey) {
                            DropdownMenuItem(text = { Text("药品管理") }, onClick = { menuOpen = false; onManageDrugs() })
                        }
                        DropdownMenuItem(
                            text = { Text("导出 Excel 数据") },
                            onClick = { menuOpen = false; showExcelWarning = true },
                        )
                        DropdownMenuItem(
                            text = { Text("导出 JSON 备份") },
                            onClick = { menuOpen = false; showJsonDialog = true },
                        )
                        DropdownMenuItem(
                            text = { Text("删除表单", color = Danger) },
                            onClick = { menuOpen = false; showDeleteForm = true },
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            if (state.hasUsableKeys && state.form != null) {
                ExtendedFloatingActionButton(
                    onClick = onAddRecord,
                    containerColor = Primary,
                    contentColor = Color.White,
                    icon = { Icon(Icons.Filled.Edit, contentDescription = null) },
                    text = { Text("记一笔", fontWeight = FontWeight.SemiBold) },
                )
            }
        },
    ) { padding ->
        val form = state.form
        if (form == null && !state.loading) {
            EmptyState(
                title = "表单不存在",
                message = "该表单可能已被删除。",
                buttonText = "返回首页",
                onButton = onBack,
                modifier = Modifier.padding(padding),
            )
            return@Scaffold
        }
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 100.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Surface(
                    color = PrimarySoft,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                "${state.keys.size} 个项目 · ${state.totalRecords} 条记录",
                            style = MaterialTheme.typography.bodySmall,
                            color = PrimaryDark,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = onManageKeys) {
                Text("管理项目", style = MaterialTheme.typography.labelMedium, color = PrimaryDark)
                        }
                    }
                }
            }
            if (!state.hasUsableKeys) {
                item {
                    EmptyState(
                        title = "还没有可用于记录的项目",
                        message = "请先添加至少一个非记录时间项目（如药品明细或备注），再开始记录。",
                        buttonText = "去添加项目",
                        onButton = onManageKeys,
                    )
                }
            } else {
                item {
                    OutlinedTextField(
                        value = state.filter.query,
                        onValueChange = vm::setQuery,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        placeholder = { Text("搜索记录内容（如 128、晨起）", color = SecondaryText) },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = SecondaryText) },
                    )
                }
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChipItem("全部", state.filter.preset == DateRangePreset.ALL) { vm.setPreset(DateRangePreset.ALL) }
                        FilterChipItem("今天", state.filter.preset == DateRangePreset.TODAY) { vm.setPreset(DateRangePreset.TODAY) }
                        FilterChipItem("近7天", state.filter.preset == DateRangePreset.DAYS_7) { vm.setPreset(DateRangePreset.DAYS_7) }
                        FilterChipItem("近30天", state.filter.preset == DateRangePreset.DAYS_30) { vm.setPreset(DateRangePreset.DAYS_30) }
                        val cs = state.filter.customStart
                        val ce = state.filter.customEnd
                        val customLabel = if (state.filter.preset == DateRangePreset.CUSTOM && cs != null && ce != null) {
                            val s = TimeUtils.localDate(cs)
                            val e = TimeUtils.localDate(ce)
                            val sameYear = s.year == e.year
                            val currentYear = LocalDate.now().year
                            fun fmt(d: LocalDate) = if (sameYear && s.year == currentYear) {
                                d.format(TimeUtils.DISPLAY_MD)
                            } else {
                                d.format(TimeUtils.DISPLAY_DATE)
                            }
                            "${fmt(s)}~${fmt(e)}"
                        } else "自定义"
                        FilterChipItem(customLabel, state.filter.preset == DateRangePreset.CUSTOM) { showCustomDate = true }
                    }
                }
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val countText = if (state.filtered) {
                            "筛选结果 ${state.visibleRecords.size} 条 / 共 ${state.totalRecords} 条"
                        } else {
                            "共 ${state.totalRecords} 条记录"
                        }
                        Text(countText, style = MaterialTheme.typography.bodySmall, color = SecondaryText, modifier = Modifier.weight(1f))
                        TextButton(
                            onClick = { state.visibleRecords.firstOrNull()?.let { onCopyRecord(it.record.id) } },
                            enabled = state.visibleRecords.isNotEmpty(),
                        ) {
                            Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(if (state.filtered) "复制当前列表上一条" else "复制上一条", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
                if (!state.loading && state.visibleRecords.isEmpty()) {
                    item {
                        EmptyState(
                            title = if (state.totalRecords == 0) "还没有记录" else "没有找到符合条件的记录",
                message = if (state.totalRecords == 0) "点击右下角「记一笔」，开始记录本次数据。" else "可以调整搜索词或日期筛选。",
                            buttonText = if (state.totalRecords == 0) "记一笔" else "清除筛选",
                            onButton = if (state.totalRecords == 0) onAddRecord else vm::clearFilters,
                        )
                    }
                }
                items(state.visibleRecords, key = { it.record.id }) { card ->
                    RecordCard(
                        card = card,
                        highlighted = state.highlightId == card.record.id,
                        onClick = { onOpenRecord(card.record.id) },
                        onEdit = { onEditRecord(card.record.id) },
                        onDelete = {
                            scope.launch {
                                runCatching { HealthApp.instance.repository.deleteRecord(card.record.id) }
                                    .onSuccess { snackbar.showSnackbar("已删除记录") }
                                    .onFailure { snackbar.showSnackbar(it.message ?: "删除失败，请重试") }
                            }
                        },
                    )
                }
            }
        }
    }

    if (showDeleteForm) {
        ConfirmDialog(
            title = "删除表单「${state.form?.name.orEmpty()}」？",
                message = "将删除该表单、全部项目、药品字典、快捷组合与 ${state.totalRecords} 条记录，删除后无法恢复。关联提醒将保留但不再关联此表单。",
            confirmText = "删除表单",
            danger = true,
            onConfirm = {
                showDeleteForm = false
                vm.deleteForm {
                    Toast.makeText(context, "已删除表单", Toast.LENGTH_SHORT).show()
                    onDeleted()
                }
            },
            onDismiss = { showDeleteForm = false },
        )
    }
    if (showJsonDialog) {
        AlertDialog(
            onDismissRequest = { showJsonDialog = false },
            title = { Text("导出 JSON 备份") },
            text = {
                Text(
                    "选择导出内容。导出文件为明文，包含健康数据，请妥善保管。\n\n" +
                        "保存到云盘/同步目录或分享后，文件可能离开本机，并由相应服务存储或同步。"
                )
            },
            confirmButton = {
                Button(onClick = {
                    showJsonDialog = false
                    scope.launch {
                        runCatching { vm.exportJson(true) }
                            .onSuccess { file -> pendingExport = file; jsonLauncher.launch(file.fileName) }
                            .onFailure { snackbar.showSnackbar(it.message ?: "导出失败") }
                    }
                }) { Text("结构 + 记录") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showJsonDialog = false
                    scope.launch {
                        runCatching { vm.exportJson(false) }
                            .onSuccess { file -> pendingExport = file; jsonLauncher.launch(file.fileName) }
                            .onFailure { snackbar.showSnackbar(it.message ?: "导出失败") }
                    }
                }) { Text("仅表单结构") }
            },
        )
    }
    if (showExcelWarning) {
        AlertDialog(
            onDismissRequest = { showExcelWarning = false },
            title = { Text("导出 Excel 数据") },
            text = {
                Text(
                    "导出文件为明文，包含健康数据，请妥善保管。\n\n" +
                        "保存到云盘/同步目录或分享后，文件可能离开本机，并由相应服务存储或同步。"
                )
            },
            confirmButton = {
                Button(onClick = {
                    showExcelWarning = false
                    scope.launch {
                        runCatching { vm.exportExcel() }
                            .onSuccess { file -> pendingExport = file; xlsxLauncher.launch(file.fileName) }
                            .onFailure { snackbar.showSnackbar(it.message ?: "导出失败") }
                    }
                }) { Text("继续导出") }
            },
            dismissButton = { TextButton(onClick = { showExcelWarning = false }) { Text("取消") } },
        )
    }
    if (showCustomDate) {
        CustomDateRangeDialog(
            initialStart = state.filter.customStart,
            initialEnd = state.filter.customEnd,
            onApply = { start, end ->
                showCustomDate = false
                vm.setPreset(DateRangePreset.CUSTOM, start, end)
            },
            onDismiss = { showCustomDate = false },
        )
    }
}

@Composable
private fun FilterChipItem(text: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = if (selected) Primary else Color.White,
        contentColor = if (selected) Color.White else MainText,
        border = BorderStroke(1.dp, if (selected) Primary else DividerColor),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
        )
    }
}

@Composable
private fun RecordCard(
    card: RecordCardUi,
    highlighted: Boolean,
    onClick: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    Card(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = CardBg),
        border = BorderStroke(if (highlighted) 1.5.dp else 1.dp, if (highlighted) Primary else DividerColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    TimeUtils.formatDisplay(card.effectiveMs),
                    style = MaterialTheme.typography.titleSmall,
                    color = MainText,
                    modifier = Modifier.weight(1f),
                )
                Box {
                    IconButton(onClick = { menu = true }, modifier = Modifier.size(34.dp)) {
                        Icon(Icons.Filled.MoreVert, contentDescription = "记录操作", tint = SecondaryText, modifier = Modifier.size(18.dp))
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("编辑") }, onClick = { menu = false; onEdit() })
                        DropdownMenuItem(text = { Text("删除", color = Danger) }, onClick = { menu = false; confirmDelete = true })
                    }
                }
            }
            Spacer(Modifier.height(4.dp))
            if (card.items.isEmpty() && card.hiddenCount == 0) {
                Text("仅记录时间", style = MaterialTheme.typography.bodySmall, color = SecondaryText)
            } else {
                card.items.forEach { (label, value) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            label,
                            style = MaterialTheme.typography.bodySmall,
                            color = SecondaryText,
                            modifier = Modifier.width(66.dp),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            value,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MainText,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (card.hiddenCount > 0) {
                    Text(
                        "还有 ${card.hiddenCount} 项",
                        style = MaterialTheme.typography.bodySmall,
                        color = PrimaryDark,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
    }
    if (confirmDelete) {
        ConfirmDialog(
            title = "删除这条记录？",
            message = "删除后无法恢复。记录时间：${TimeUtils.formatDisplay(card.effectiveMs)}",
            confirmText = "删除",
            danger = true,
            onConfirm = { confirmDelete = false; onDelete() },
            onDismiss = { confirmDelete = false },
        )
    }
}

@Composable
private fun CustomDateRangeDialog(
    initialStart: Long?,
    initialEnd: Long?,
    onApply: (Long, Long) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var start by remember { mutableStateOf(initialStart) }
    var end by remember { mutableStateOf(initialEnd) }
    var error by remember { mutableStateOf<String?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("自定义日期范围") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = { showDatePicker(context, start) { start = it } }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.CalendarMonth, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("开始日期：" + (start?.let { TimeUtils.formatDate(it) } ?: "请选择"))
                }
                OutlinedButton(onClick = { showDatePicker(context, end) { end = it } }, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.CalendarMonth, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("结束日期：" + (end?.let { TimeUtils.formatDate(it) } ?: "请选择"))
                }
                error?.let { Text(it, color = Danger, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                val s = start
                val e = end
                when {
                    s == null || e == null -> error = "请选择开始日期和结束日期"
                    s > e -> error = "开始日期不能晚于结束日期"
                    else -> onApply(s, e)
                }
            }) { Text("应用") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

private fun writeExport(
    context: Context,
    uri: android.net.Uri?,
    file: ExportFile?,
    onMessage: (String) -> Unit,
) {
    if (uri == null || file == null) {
        onMessage("已取消导出")
        return
    }
    try {
        context.contentResolver.openOutputStream(uri)?.use { out -> out.write(file.bytes) }
            ?: error("无法打开保存位置")
        onMessage("已导出：${file.fileName}")
    } catch (e: Exception) {
        onMessage("导出失败：${e.message ?: "请重试"}")
    }
}
