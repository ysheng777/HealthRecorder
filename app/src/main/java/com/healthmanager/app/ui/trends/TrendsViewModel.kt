package com.healthmanager.app.ui.trends

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.healthmanager.app.HealthApp
import com.healthmanager.app.data.db.DrugEntity
import com.healthmanager.app.data.db.FormEntity
import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.data.db.OptionEntity
import com.healthmanager.app.data.db.ProjectItemEntity
import com.healthmanager.app.data.db.RecordEntity
import com.healthmanager.app.domain.TrendCalculator
import com.healthmanager.app.domain.TrendChartType
import com.healthmanager.app.domain.TrendRange
import com.healthmanager.app.domain.TrendCalculator.DistributionChart
import com.healthmanager.app.domain.TrendCalculator.FrequencyChart
import com.healthmanager.app.domain.TrendCalculator.NumericTrend
import com.healthmanager.app.domain.TrendCalculator.TrendScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId

/**
 * Session memory of the Trends tab (PRD 5.5.1 memory matrix). This object lives only in
 * process memory - nothing is written to disk or Preferences, so a cold start / process
 * death resets it exactly as specified. It is kept outside the ViewModel so the memory
 * survives even if the screen's ViewModel is cleared while the process is still alive
 * (tab switches, secondary pages, configuration changes).
 */
internal data class TrendSelection(
    val formId: String? = null,
    val range: TrendRange = TrendRange.LAST_30,
    /**
     * Explicit user choices, remembered per form. Defaults are never written here: when a
     * memory entry is absent or has become invalid it is pruned and the default rule is
     * applied dynamically (so, e.g., blood pressure returns to 数值趋势 whenever a numeric
     * key exists again and the user has not chosen otherwise).
     */
    val chartByForm: Map<String, TrendChartType> = emptyMap(),
    /** User-selected numeric metric ids per form (only kept while valid for the current keys). */
    val numericByForm: Map<String, List<String>> = emptyMap(),
    /** User-selected distribution dimension key id per form (only kept while available). */
    val dimensionByForm: Map<String, String> = emptyMap(),
)

internal object TrendSessionStore {
    private var selection = TrendSelection()

    @Synchronized
    fun snapshot(): TrendSelection = selection

    @Synchronized
    fun save(selection: TrendSelection) {
        this.selection = selection
    }
}

/** Resolved UI state of the Trends tab. */
sealed interface TrendsUiState {
    data object Loading : TrendsUiState

    data object NoForms : TrendsUiState

    data class Content(
        val forms: List<FormEntity>,
        val form: FormEntity,
        val range: TrendRange,
        /** Top-right N: every record of the form inside the selected range. */
        val totalRecordCount: Int,
        /** Records of the form regardless of range (used for the "no records yet" empty state). */
        val allRecordCount: Int,
        /** Form has no keys, or only its record-time key. */
        val noUsableKeys: Boolean,
        val availableChartTypes: List<TrendChartType>,
        val chartType: TrendChartType,
        val numericKeys: List<KeyEntity>,
        val selectedNumericKeyIds: List<String>,
        val numericTrend: NumericTrend?,
        val frequencyChart: FrequencyChart?,
        val dimensionKeys: List<KeyEntity>,
        val selectedDimensionKeyId: String?,
        val distributionChart: DistributionChart?,
        /** True when the current range has no data for the active chart but "全部" does. */
        val canViewAll: Boolean,
    ) : TrendsUiState
}

private data class FormData(
    val form: FormEntity,
    val keys: List<KeyEntity>,
    val options: List<OptionEntity>,
    val drugs: List<DrugEntity>,
    val projectItems: List<ProjectItemEntity>,
    val records: List<RecordEntity>,
)

private data class RawData(
    val forms: List<FormEntity>,
    val dataByForm: Map<String, FormData>,
) {
    val recordCounts: Map<String, Int> get() = dataByForm.mapValues { it.value.records.size }
}

class TrendsViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = HealthApp.instance.repository

    /** In-memory selections (user choices + defaults written back on first entry). */
    private val selection = MutableStateFlow(TrendSessionStore.snapshot())

    /** Incremented on resume / time & timezone changes so "today" and local dates are recomputed. */
    private val clockTick = MutableStateFlow(0L)

    /**
     * Live raw data for every form. Each form combines its own keys/options/drugs/records
     * flows, so any add/edit/delete (records, keys, options, drugs, forms, imports) is
     * reflected automatically without any stale cache.
     */
    private val rawData: StateFlow<RawData?> = buildRawDataFlow()
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val uiState: StateFlow<TrendsUiState> = combine(rawData, selection, clockTick) { data, sel, _ ->
        if (data == null) TrendsUiState.Loading else buildUiState(data, sel)
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TrendsUiState.Loading)

    init {
        // Keep the remembered selections valid whenever data changes: pick the default form
        // on first entry, fall back when a form/key is deleted, and prune invalid chart type /
        // metric / dimension memories so they never come back after a key is re-created
        // (PRD 5.5.1 memory matrix, 5.5.5 "不保留无效选择").
        viewModelScope.launch {
            rawData.collect { data -> syncSelection(data) }
        }
    }

    // ------------------------------------------------------------------
    // User actions (all persist into the in-memory session store)
    // ------------------------------------------------------------------

    fun selectForm(formId: String) {
        val data = rawData.value ?: return
        if (data.forms.none { it.id == formId }) return
        updateSelection { it.copy(formId = formId) }
    }

    fun selectRange(range: TrendRange) {
        if (selection.value.range == range) return
        updateSelection { it.copy(range = range) }
    }

    fun selectChartType(chartType: TrendChartType) {
        val data = rawData.value ?: return
        val form = resolveCurrentForm(data, selection.value) ?: return
        val fd = data.dataByForm[form.id] ?: return
        val scope = fd.toScope(form)
        if (chartType !in TrendCalculator.availableChartTypes(scope, selection.value.range)) return
        updateSelection { it.copy(chartByForm = it.chartByForm + (form.id to chartType)) }
    }

    fun toggleNumericMetric(keyId: String) {
        val data = rawData.value ?: return
        val form = resolveCurrentForm(data, selection.value) ?: return
        val fd = data.dataByForm[form.id] ?: return
        val scope = fd.toScope(form)
        val remembered = selection.value.numericByForm[form.id]
        val current = TrendCalculator.resolveNumericKeyIds(remembered, form, scope)
        val next = TrendCalculator.toggleNumericKey(current, keyId, form, scope)
        // No effective change (e.g. a different-unit key was tapped while another unit is
        // selected, or the user tapped a non-numeric/missing key): keep any existing memory
        // untouched. Clearing the last metric produces an empty list, which is stored as an
        // explicit user choice (PRD v1.2.1: empty selection is valid and survives in-session).
        if (next == current) return
        updateSelection { it.copy(numericByForm = it.numericByForm + (form.id to next)) }
    }

    fun selectDimension(keyId: String) {
        val data = rawData.value ?: return
        val form = resolveCurrentForm(data, selection.value) ?: return
        val fd = data.dataByForm[form.id] ?: return
        val scope = fd.toScope(form)
        if (TrendCalculator.availableDistributionKeys(scope, selection.value.range).none { it.id == keyId }) return
        if (selection.value.dimensionByForm[form.id] == keyId) return
        updateSelection { it.copy(dimensionByForm = it.dimensionByForm + (form.id to keyId)) }
    }

    /** Recomputes local dates, "today" and the timezone-based grouping (resume / clock changes). */
    fun refreshClock() {
        clockTick.value = clockTick.value + 1
    }

    // ------------------------------------------------------------------
    // Internals
    // ------------------------------------------------------------------

    private fun updateSelection(transform: (TrendSelection) -> TrendSelection) {
        val next = transform(selection.value)
        selection.value = next
        TrendSessionStore.save(next)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun buildRawDataFlow(): Flow<RawData> = repository.forms.flatMapLatest { forms ->
        if (forms.isEmpty()) {
            flowOf(RawData(emptyList(), emptyMap()))
        } else {
            val perForm: List<Flow<FormData>> = forms.map { form ->
                combine(
                    repository.keys(form.id),
                    repository.options(form.id),
                    repository.drugs(form.id),
                    repository.projectItems(form.id),
                    repository.records(form.id),
                ) { keys, options, drugs, projectItems, records ->
                    FormData(
                        form = form,
                        keys = keys,
                        options = options,
                        drugs = drugs,
                        projectItems = projectItems,
                        records = records,
                    )
                }
            }
            combine(perForm) { array: Array<FormData> ->
                RawData(forms = forms, dataByForm = array.associateBy { it.form.id })
            }
        }
    }

    private fun syncSelection(data: RawData?) {
        if (data == null) return
        val current = selection.value
        val next = TrendSessionMemory.normalize(
            current = current,
            forms = data.forms,
            recordCounts = data.recordCounts,
            scopeFor = { form ->
                val fd = data.dataByForm[form.id]
                    ?: FormData(form, emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
                fd.toScope(form)
            },
        )
        if (next != current) {
            updateSelection { next }
        }
    }

    private fun resolveCurrentForm(data: RawData, sel: TrendSelection): FormEntity? =
        TrendCalculator.resolveForm(data.forms, data.recordCounts, sel.formId)

    private fun FormData.toScope(form: FormEntity): TrendScope {
        val zone = ZoneId.systemDefault()
        return TrendScope(
            records = records,
            keys = keys,
            options = options,
            drugs = drugs,
            timeKeyId = form.timeKeyId,
            zone = zone,
            today = LocalDate.now(zone),
            projectItems = projectItems,
        )
    }
}

/**
 * Pure state assembly: resolves defaults/fallbacks and computes only the active chart.
 * Runs on Dispatchers.Default (off the main thread) and is re-invoked whenever data,
 * selection or the clock tick changes.
 */
private fun buildUiState(data: RawData, selection: TrendSelection): TrendsUiState {
    if (data.forms.isEmpty()) return TrendsUiState.NoForms
    val form = TrendCalculator.resolveForm(data.forms, data.recordCounts, selection.formId)
        ?: return TrendsUiState.NoForms
    val fd = data.dataByForm[form.id]
        ?: FormData(form, emptyList(), emptyList(), emptyList(), emptyList(), emptyList())
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val scope = TrendScope(
        records = fd.records,
        keys = fd.keys,
        options = fd.options,
        drugs = fd.drugs,
        timeKeyId = form.timeKeyId,
        zone = zone,
        today = today,
        projectItems = fd.projectItems,
    )
    val range = selection.range
    val allRecords = fd.records.size
    val usable = TrendCalculator.hasUsableKeys(fd.keys, form.timeKeyId)

    if (!usable) {
        return TrendsUiState.Content(
            forms = data.forms,
            form = form,
            range = range,
            totalRecordCount = TrendCalculator.inRangeCount(range, scope),
            allRecordCount = allRecords,
            noUsableKeys = true,
            availableChartTypes = emptyList(),
            chartType = TrendChartType.FREQUENCY,
            numericKeys = emptyList(),
            selectedNumericKeyIds = emptyList(),
            numericTrend = null,
            frequencyChart = null,
            dimensionKeys = emptyList(),
            selectedDimensionKeyId = null,
            distributionChart = null,
            canViewAll = false,
        )
    }

    val available = TrendCalculator.availableChartTypes(scope, range)
    val chartType = TrendCalculator.resolveChartType(form, scope, range, selection.chartByForm[form.id])
    val numericKeys = TrendCalculator.numericKeys(scope)
    val selectedNumeric = TrendCalculator.resolveNumericKeyIds(selection.numericByForm[form.id], form, scope)
    val dimensions = TrendCalculator.availableDistributionKeys(scope, range)
    val selectedDimension = TrendCalculator.resolveDimensionKeyId(form, scope, range, selection.dimensionByForm[form.id])

    if (allRecords == 0) {
        return TrendsUiState.Content(
            forms = data.forms,
            form = form,
            range = range,
            totalRecordCount = 0,
            allRecordCount = 0,
            noUsableKeys = false,
            availableChartTypes = available,
            chartType = chartType,
            numericKeys = numericKeys,
            selectedNumericKeyIds = selectedNumeric,
            numericTrend = null,
            frequencyChart = null,
            dimensionKeys = dimensions,
            selectedDimensionKeyId = selectedDimension,
            distributionChart = null,
            canViewAll = false,
        )
    }

    var numeric: NumericTrend? = null
    var frequency: FrequencyChart? = null
    var distribution: DistributionChart? = null
    var totalInRange = 0
    var canViewAll = false

    when (chartType) {
        TrendChartType.NUMERIC -> {
            val trend = TrendCalculator.numericTrend(scope, range, selectedNumeric)
            numeric = trend
            totalInRange = trend.totalRecordCount
            if (!trend.hasData && range != TrendRange.ALL) {
                canViewAll = TrendCalculator.numericTrend(scope, TrendRange.ALL, selectedNumeric).hasData
            }
        }

        TrendChartType.FREQUENCY -> {
            val chart = TrendCalculator.frequency(scope, range)
            frequency = chart
            totalInRange = chart.totalRecords
            if (chart.totalRecords == 0 && range != TrendRange.ALL) {
                canViewAll = TrendCalculator.frequency(scope, TrendRange.ALL).totalRecords > 0
            }
        }

        TrendChartType.DISTRIBUTION -> {
            val dimensionId = selectedDimension
            if (dimensionId == null) {
                totalInRange = TrendCalculator.inRangeCount(range, scope)
            } else {
                val chart = TrendCalculator.distribution(scope, range, dimensionId)
                distribution = chart
                totalInRange = chart.totalRecordCount
                if (!chart.hasData && range != TrendRange.ALL) {
                    canViewAll = TrendCalculator.distribution(scope, TrendRange.ALL, dimensionId).hasData
                }
            }
        }
    }

    return TrendsUiState.Content(
        forms = data.forms,
        form = form,
        range = range,
        totalRecordCount = totalInRange,
        allRecordCount = allRecords,
        noUsableKeys = false,
        availableChartTypes = available,
        chartType = chartType,
        numericKeys = numericKeys,
        selectedNumericKeyIds = selectedNumeric,
        numericTrend = numeric,
        frequencyChart = frequency,
        dimensionKeys = dimensions,
        selectedDimensionKeyId = selectedDimension,
        distributionChart = distribution,
        canViewAll = canViewAll,
    )
}
