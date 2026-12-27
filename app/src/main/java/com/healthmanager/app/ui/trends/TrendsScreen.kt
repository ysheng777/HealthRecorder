package com.healthmanager.app.ui.trends

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.healthmanager.app.data.db.FormEntity
import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.domain.TrendCalculator
import com.healthmanager.app.domain.TrendChartType
import com.healthmanager.app.domain.TrendRange
import com.healthmanager.app.ui.components.EmptyState
import com.healthmanager.app.ui.components.FormIconBadge
import com.healthmanager.app.ui.theme.Blue
import com.healthmanager.app.ui.theme.CardBg
import com.healthmanager.app.ui.theme.Coral
import com.healthmanager.app.ui.theme.DividerColor
import com.healthmanager.app.ui.theme.MainText
import com.healthmanager.app.ui.theme.PageBg
import com.healthmanager.app.ui.theme.Primary
import com.healthmanager.app.ui.theme.PrimaryDark
import com.healthmanager.app.ui.theme.PrimarySoft
import com.healthmanager.app.ui.theme.SecondaryText
import kotlinx.coroutines.launch

/**
 * 趋势 Tab (PRD 5.5).
 *
 * Self-contained root tab screen: owns its Scaffold + TopAppBar (status-bar inset) and its
 * bottom padding. The app shell only supplies the bottom navigation bar and its padding.
 * All chart data comes from [TrendsViewModel] (built on the pure `TrendCalculator`); this
 * composable only renders controls/charts and handles taps.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrendsScreen() {
    val viewModel: TrendsViewModel = viewModel()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    fun showHint(message: String) {
        coroutineScope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message = message, duration = SnackbarDuration.Short)
        }
    }

    // Recompute "today" / local dates when coming back to the tab.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refreshClock()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // Recompute when the device clock / timezone / date changes while the tab is visible.
    val appContext = context.applicationContext
    DisposableEffect(appContext) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                viewModel.refreshClock()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_DATE_CHANGED)
        }
        val registered = runCatching {
            ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }.isSuccess
        onDispose {
            if (registered) runCatching { appContext.unregisterReceiver(receiver) }
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = PageBg,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "趋势",
                        style = MaterialTheme.typography.headlineMedium.copy(fontSize = 26.sp, fontWeight = FontWeight.Bold),
                        color = MainText,
                    )
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = PageBg,
                    scrolledContainerColor = PageBg,
                    titleContentColor = MainText,
                ),
            )
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            when (val current = state) {
                TrendsUiState.Loading -> Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(32.dp),
                        color = Primary,
                        strokeWidth = 3.dp,
                    )
                }

                TrendsUiState.NoForms -> NoFormsContent(
                    onAddForm = { showHint("请切换到「记录」Tab 添加表单，或到「设置」恢复预置模板") },
                )

                is TrendsUiState.Content -> TrendsContent(
                    state = current,
                    viewModel = viewModel,
                    hint = { message -> showHint(message) },
                )
            }
        }
    }
}

@Composable
private fun NoFormsContent(onAddForm: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        EmptyState(
            title = "还没有表单",
            message = "请先在「记录」Tab 添加表单，或到「设置」恢复预置模板，再回来查看趋势。",
            buttonText = "去添加表单",
            onButton = onAddForm,
            modifier = Modifier.padding(top = 16.dp),
        )
    }
}

@Composable
private fun TrendsContent(
    state: TrendsUiState.Content,
    viewModel: TrendsViewModel,
    hint: (String) -> Unit,
) {
    val showControls = !state.noUsableKeys && state.allRecordCount > 0
    val hintText: String? = when {
        !showControls -> null
        state.chartType == TrendChartType.NUMERIC && state.numericTrend?.hasData == true ->
            "轻点数据点，查看具体数值与测量时间"
        state.chartType == TrendChartType.FREQUENCY && (state.frequencyChart?.totalRecords ?: 0) > 0 -> {
            val count = state.frequencyChart?.buckets?.size ?: 0
            if (count > 10) "左右滑动查看全部 $count 个分桶；轻点柱体查看分桶时间范围与条数"
            else "轻点柱体查看分桶时间范围与条数"
        }
        state.chartType == TrendChartType.DISTRIBUTION && state.distributionChart?.hasData == true -> {
            val chart = state.distributionChart
            val count = chart?.entries?.size ?: 0
            val noun = when {
                chart?.isDrug == true -> "药品"
                chart?.isExtension == true -> "条目"
                else -> "选项"
            }
            if (count > 10) "轻点${noun}可查看完整名称；上下滑动查看全部${noun}" else "轻点${noun}可查看完整名称"
        }
        else -> null
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 6.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(key = "header") {
            ContentHeader(state = state, viewModel = viewModel, showControls = showControls)
        }
        item(key = "body") {
            when {
                state.noUsableKeys -> EmptyState(
                    title = "该表单还没有可用于记录的项目",
                    message = "请先添加项目：到「记录」Tab 打开该表单，点「管理项目」添加至少一个可用项目（仅有记录时间项目时无法记录，也无法查看趋势）。",
                    buttonText = "去添加项目",
                    onButton = { hint("请到「记录」Tab 打开该表单，点「管理项目」添加项目") },
                )

                state.allRecordCount == 0 -> EmptyState(
                    title = "还没有记录",
                    message = "该表单还没有记录。添加记录后，这里会展示数值趋势、记录频次与选项分布。",
                    buttonText = "去记录",
                    onButton = { hint("请切换到「记录」Tab 添加记录") },
                )

                state.chartType == TrendChartType.NUMERIC -> state.numericTrend?.let { trend ->
                    val metricNames = state.selectedNumericKeyIds.mapNotNull { id ->
                        state.numericKeys.firstOrNull { it.id == id }?.name
                    }
                    NumericTrendCard(
                        form = state.form,
                        range = state.range,
                        trend = trend,
                        selectedMetricNames = metricNames,
                        canViewAll = state.canViewAll,
                        onViewAll = { viewModel.selectRange(TrendRange.ALL) },
                        onGoRecord = { hint("请切换到「记录」Tab 添加或修改包含所选指标的记录") },
                    )
                }

                state.chartType == TrendChartType.FREQUENCY -> state.frequencyChart?.let { chart ->
                    FrequencyCard(
                        form = state.form,
                        range = state.range,
                        chart = chart,
                        canViewAll = state.canViewAll,
                        onViewAll = { viewModel.selectRange(TrendRange.ALL) },
                        onGoRecord = { hint("请切换到「记录」Tab 添加记录") },
                    )
                }

                state.chartType == TrendChartType.DISTRIBUTION -> state.distributionChart?.let { chart ->
                    DistributionCard(
                        chart = chart,
                        canViewAll = state.canViewAll,
                        onViewAll = { viewModel.selectRange(TrendRange.ALL) },
                        onGoRecord = { hint("请切换到「记录」Tab 添加记录") },
                    )
                }
            }
        }
        if (hintText != null) {
            item(key = "hint") {
                Text(
                    text = hintText,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                    color = SecondaryText,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                )
            }
        }
    }
}

@Composable
private fun ContentHeader(
    state: TrendsUiState.Content,
    viewModel: TrendsViewModel,
    showControls: Boolean,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FormSelector(
                form = state.form,
                forms = state.forms,
                onSelect = viewModel::selectForm,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (!state.noUsableKeys) {
                Text(
                    text = "${state.range.label} · ${state.totalRecordCount} 条记录",
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                    color = SecondaryText,
                    maxLines = 1,
                )
            }
        }
        if (showControls) {
            Spacer(Modifier.height(10.dp))
            RangeChips(selected = state.range, onSelect = viewModel::selectRange)
            if (state.availableChartTypes.size >= 2) {
                Spacer(Modifier.height(10.dp))
                ChartTypeTabs(
                    types = state.availableChartTypes,
                    selected = state.chartType,
                    onSelect = viewModel::selectChartType,
                )
            }
            if (state.chartType == TrendChartType.NUMERIC && state.numericKeys.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                NumericMetricChips(
                    numericKeys = state.numericKeys,
                    selectedIds = state.selectedNumericKeyIds,
                    onToggle = viewModel::toggleNumericMetric,
                )
            } else if (state.chartType == TrendChartType.DISTRIBUTION && state.dimensionKeys.size >= 2) {
                Spacer(Modifier.height(8.dp))
                DimensionChips(
                    dimensionKeys = state.dimensionKeys,
                    selectedId = state.selectedDimensionKeyId,
                    onSelect = viewModel::selectDimension,
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Form selector + range chips + chart type tabs + metric / dimension chips
// ---------------------------------------------------------------------------

@Composable
private fun FormSelector(
    form: FormEntity,
    forms: List<FormEntity>,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(14.dp)
    Box(modifier = modifier) {
        Row(
            modifier = Modifier
                .heightIn(min = 48.dp)
                .clip(shape)
                .background(CardBg)
                .border(1.dp, DividerColor, shape)
                .clickable(role = Role.Button, onClickLabel = "选择表单") { expanded = true }
                .padding(horizontal = 8.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FormIconBadge(icon = form.icon, size = 30)
            Spacer(Modifier.width(8.dp))
            Text(
                text = form.name,
                style = MaterialTheme.typography.titleSmall.copy(fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
                color = MainText,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Icon(
                imageVector = Icons.Filled.ArrowDropDown,
                contentDescription = null,
                tint = SecondaryText,
                modifier = Modifier.size(22.dp),
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.widthIn(min = 200.dp, max = 320.dp),
        ) {
            forms.forEach { item ->
                DropdownMenuItem(
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            FormIconBadge(icon = item.icon, size = 26)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = item.name,
                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                                color = if (item.id == form.id) PrimaryDark else MainText,
                                fontWeight = if (item.id == form.id) FontWeight.SemiBold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    trailingIcon = {
                        if (item.id == form.id) {
                            Icon(
                                imageVector = Icons.Filled.Check,
                                contentDescription = "当前表单",
                                tint = Primary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    },
                    onClick = {
                        expanded = false
                        onSelect(item.id)
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                )
            }
        }
    }
}

@Composable
private fun RangeChips(selected: TrendRange, onSelect: (TrendRange) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TrendRange.entries.forEach { range ->
            val isSelected = range == selected
            val shape = RoundedCornerShape(50)
            Box(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .selectable(selected = isSelected, role = Role.RadioButton, onClick = { onSelect(range) }),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .height(36.dp)
                        .background(if (isSelected) Primary else CardBg, shape)
                        .then(if (isSelected) Modifier else Modifier.border(1.dp, DividerColor, shape))
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = range.label,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontSize = 13.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = if (isSelected) Color.White else MainText,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun ChartTypeTabs(
    types: List<TrendChartType>,
    selected: TrendChartType,
    onSelect: (TrendChartType) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(PrimarySoft.copy(alpha = 0.85f)),
    ) {
        types.forEach { type ->
            val isSelected = type == selected
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .selectable(selected = isSelected, role = Role.Tab, onClick = { onSelect(type) }),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 6.dp)
                        .height(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (isSelected) CardBg else Color.Transparent),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = type.label,
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontSize = 13.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = if (isSelected) MainText else SecondaryText,
                        maxLines = 1,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
private fun NumericMetricChips(
    numericKeys: List<KeyEntity>,
    selectedIds: List<String>,
    onToggle: (String) -> Unit,
) {
    val orderedKeys = remember(numericKeys) { TrendCalculator.orderedKeys(numericKeys) }
    val selectedOrder = selectedIds.filter { id -> orderedKeys.any { it.id == id } }
    val selectedCount = selectedOrder.size
    val selectedUnit = selectedOrder.firstOrNull()
        ?.let { id -> orderedKeys.firstOrNull { it.id == id } }
        ?.let { TrendCalculator.normalizedUnit(it) }
    val unselected = orderedKeys.filter { it.id !in selectedOrder }
    val hasOtherUnit = selectedUnit != null && unselected.any { TrendCalculator.normalizedUnit(it) != selectedUnit }
    val atLimit = selectedCount >= 2
    val hintText: String? = when {
        selectedCount == 0 -> "请选择 1–2 项指标（同一单位）；未选指标时不会绘图"
        hasOtherUnit && atLimit -> "同一单位的数字项目最多选 2 项；取消全部指标后可改选其他单位"
        hasOtherUnit -> "仅可选择与已选指标相同单位的数字项目；取消全部指标后可改选其他单位"
        atLimit && unselected.isNotEmpty() -> "最多选择 2 项指标"
        else -> null
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "指标",
                style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
                color = SecondaryText,
                modifier = Modifier.width(34.dp),
            )
            Row(
                modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                orderedKeys.forEach { key ->
                    val order = selectedOrder.indexOf(key.id)
                    val isSelected = order >= 0
                    // 已选指标始终可取消（含最后一项）；清空后所有指标恢复可选（PRD v1.2.1）。
                    val enabled = isSelected ||
                        (!atLimit && (selectedUnit == null || TrendCalculator.normalizedUnit(key) == selectedUnit))
                    MetricChip(
                        name = key.name,
                        selected = isSelected,
                        colorIndex = order,
                        enabled = enabled,
                        onClick = { onToggle(key.id) },
                    )
                }
            }
        }
        if (hintText != null) {
            Text(
                text = hintText,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp),
                color = SecondaryText,
                modifier = Modifier.padding(start = 34.dp, top = 2.dp),
            )
        }
    }
}

@Composable
private fun MetricChip(
    name: String,
    selected: Boolean,
    colorIndex: Int,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val color = if (colorIndex == 1) Blue else Coral
    val shape = RoundedCornerShape(50)
    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .toggleable(
                value = selected,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = { onClick() },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .height(34.dp)
                .background(if (selected) CardBg else Color.Transparent, shape)
                .then(
                    when {
                        selected -> Modifier.border(1.dp, color.copy(alpha = 0.7f), shape)
                        enabled -> Modifier.dashedBorder(Primary.copy(alpha = 0.55f))
                        else -> Modifier.dashedBorder(DividerColor)
                    }
                )
                .padding(horizontal = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when {
                selected -> {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(color))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = name,
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
                        color = MainText,
                        maxLines = 1,
                    )
                }

                enabled -> {
                    Icon(
                        imageVector = Icons.Filled.Add,
                        contentDescription = null,
                        tint = Primary,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(2.dp))
                    Text(
                        text = name,
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium),
                        color = MainText,
                        maxLines = 1,
                    )
                }

                else -> {
                    Text(
                        text = name,
                        style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium),
                        color = SecondaryText.copy(alpha = 0.8f),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun DimensionChips(
    dimensionKeys: List<KeyEntity>,
    selectedId: String?,
    onSelect: (String) -> Unit,
) {
    val ordered = remember(dimensionKeys) { TrendCalculator.orderedKeys(dimensionKeys) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "维度",
            style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.sp),
            color = SecondaryText,
            modifier = Modifier.width(34.dp),
        )
        Row(
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ordered.forEach { key ->
                val isSelected = key.id == selectedId
                val shape = RoundedCornerShape(50)
                Box(
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .selectable(selected = isSelected, role = Role.RadioButton, onClick = { onSelect(key.id) }),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .height(34.dp)
                            .background(if (isSelected) PrimarySoft else CardBg, shape)
                            .border(1.dp, if (isSelected) Primary.copy(alpha = 0.7f) else DividerColor, shape)
                            .padding(horizontal = 12.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = key.name,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontSize = 13.sp,
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = if (isSelected) PrimaryDark else MainText,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

private fun Modifier.dashedBorder(color: Color, strokeWidth: Dp = 1.dp): Modifier = drawBehind {
    val stroke = strokeWidth.toPx()
    drawRoundRect(
        color = color,
        topLeft = Offset(stroke / 2f, stroke / 2f),
        size = Size(size.width - stroke, size.height - stroke),
        cornerRadius = CornerRadius(size.height / 2f, size.height / 2f),
        style = Stroke(
            width = stroke,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx()), 0f),
        ),
    )
}
