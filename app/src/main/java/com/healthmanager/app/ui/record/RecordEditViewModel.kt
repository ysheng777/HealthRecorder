package com.healthmanager.app.ui.record

import android.app.Application
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.healthmanager.app.HealthApp
import com.healthmanager.app.data.HealthRepository
import com.healthmanager.app.data.db.DrugComboEntity
import com.healthmanager.app.data.db.DrugEntity
import com.healthmanager.app.data.db.FormEntity
import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.data.db.OptionEntity
import com.healthmanager.app.data.db.ProjectItemEntity
import com.healthmanager.app.data.db.RecordEntity
import com.healthmanager.app.domain.DrugLogic
import com.healthmanager.app.domain.DrugRowDraft
import com.healthmanager.app.domain.ExtensionKinds
import com.healthmanager.app.domain.ExtensionLimits
import com.healthmanager.app.domain.ExtensionLogic
import com.healthmanager.app.domain.ExtensionProjectConfig
import com.healthmanager.app.domain.ExtensionRowDraft
import com.healthmanager.app.domain.FieldRules
import com.healthmanager.app.domain.FieldValue
import com.healthmanager.app.domain.KeyTypes
import com.healthmanager.app.domain.QuantityState
import com.healthmanager.app.domain.RecordDraft
import com.healthmanager.app.domain.RecordFormat
import com.healthmanager.app.domain.RecordValidator
import com.healthmanager.app.domain.RecordValues
import com.healthmanager.app.domain.TimeUtils
import com.healthmanager.app.domain.ValidationError
import kotlinx.coroutines.launch

data class ComboUi(
    val combo: DrugComboEntity,
    val items: List<Pair<DrugEntity, Double>>,
) {
    val hasDisabled: Boolean get() = items.any { it.first.disabled }
    fun summary(): String = items.joinToString("、") { (drug, qty) ->
        val suffix = if (drug.disabled) "（已停用）" else ""
        "${drug.name} ${FieldRules.formatQuantity(qty)} ${drug.unit}$suffix"
    }
}

/** Outcome of a record-page quick add (option or dictionary item). */
sealed interface QuickAddResult {
    /** A saved option/item was written to project config. */
    data class Saved(val id: String) : QuickAddResult

    /** A temporary (仅本次) option/item is used by the current record only. */
    data class Temp(val label: String) : QuickAddResult

    /** Validation or repository failure; the caller keeps the input and shows the message. */
    data class Error(val message: String) : QuickAddResult
}

data class RecordEditUiState(
    val loading: Boolean = true,
    val form: FormEntity? = null,
    val keys: List<KeyEntity> = emptyList(),
    val options: List<OptionEntity> = emptyList(),
    val drugs: List<DrugEntity> = emptyList(),
    val combos: List<ComboUi> = emptyList(),
    /** 表单下全部扩展项目字典条目（按项目 + 顺序）。 */
    val items: List<ProjectItemEntity> = emptyList(),
    val draft: RecordDraft = RecordDraft(),
    val originalValues: Map<String, FieldValue>? = null,
    val isEdit: Boolean = false,
    val isCopy: Boolean = false,
    val copySourceMs: Long? = null,
    /** 复制时因引用已停用条目而整行跳过的扩展行数。 */
    val copySkippedRows: Int = 0,
    /** 项目级错误：基础项目、扩展项目级、以及回退的未知目标。 */
    val errors: Map<String, String> = emptyMap(),
    /** 药品明细行错误（行 ID -> 单条消息）。 */
    val rowErrors: Map<String, String> = emptyMap(),
    /** 扩展行全部错误（行 ID -> 消息列表，字段错误信息含字段名）。 */
    val extensionRowErrors: Map<String, List<String>> = emptyMap(),
    /** 扩展行字段错误（"rowId::fieldId" -> 消息），用于字段下方就地显示。 */
    val extensionFieldErrors: Map<String, String> = emptyMap(),
    val generalError: String? = null,
    /** 每次校验失败自增，用于触发保存后定位首个错误。 */
    val errorTick: Int = 0,
    val saving: Boolean = false,
    val snackbar: String? = null,
    val savedRecordId: String? = null,
    val dirty: Boolean = false,
    val timeKeyId: String? = null,
    val drugKeyId: String? = null,
    val missing: Boolean = false,
)

/** 基础单选/多选项目的记录时新增模式；不会返回 null（历史数据缺省视为 save）。 */
fun optionAddMode(key: KeyEntity): String {
    if (key.type != KeyTypes.SINGLE_SELECT && key.type != KeyTypes.MULTI_SELECT) return "forbid"
    return key.addMode.takeIf { it in ExtensionLimits.ADD_MODES } ?: "save"
}

/** 含字典字段扩展项目的记录时新增模式；无字典字段或无快照时返回 null（不提供新增入口）。 */
fun extensionAddMode(key: KeyEntity): String? {
    if (key.type != KeyTypes.EXTENSION) return null
    val snapshot = ExtensionLogic.snapshotOf(key) ?: return null
    if (!snapshot.hasDictionary) return null
    return key.addMode.takeIf { it in ExtensionLimits.ADD_MODES } ?: "save"
}

fun addModeLabel(mode: String): String = when (mode) {
    "temp" -> "仅本次"
    "forbid" -> "不允许"
    else -> "保存到表单"
}

fun optionModeHint(mode: String): String = when (mode) {
    "temp" -> "新增选项仅本次有效，不写入项目配置；详情与编辑会标注「仅本次」。"
    "forbid" -> "记录时不能新增选项；请先在项目编辑中维护。"
    else -> "新增选项将保存到表单，其他记录也可使用；取消本次记录不会撤销新增。"
}

fun itemModeHint(mode: String): String = when (mode) {
    "temp" -> "新增条目仅本次有效，不写入项目字典；详情与编辑会标注「仅本次」。"
    "forbid" -> "记录时不能新增条目；请先在项目编辑中维护。"
    else -> "新增条目将保存到项目字典，所有行与后续记录均可使用；取消本次记录不会撤销新增。"
}

fun RecordEditUiState.itemsFor(keyId: String): List<ProjectItemEntity> = items.filter { it.projectId == keyId }

fun RecordEditUiState.extensionRows(keyId: String): List<ExtensionRowDraft> =
    draft.extensionRows[keyId].orEmpty()

fun RecordEditUiState.extensionTempItems(keyId: String): List<String> =
    draft.extensionTempItems[keyId].orEmpty()

fun RecordEditUiState.extensionConfig(key: KeyEntity): ExtensionProjectConfig? =
    ExtensionLogic.configOf(key, items.filter { it.projectId == key.id })

class RecordEditViewModel(
    app: Application,
    private val formId: String,
    private val recordId: String?,
    private val copyFromId: String?,
) : AndroidViewModel(app) {
    private val repo: HealthRepository = HealthApp.instance.repository
    private val _state = mutableStateOf(RecordEditUiState())
    val state: State<RecordEditUiState> = _state

    private var isLoadingDictionary = false

    init {
        load()
    }

    private fun update(transform: (RecordEditUiState) -> RecordEditUiState) {
        _state.value = transform(_state.value)
    }

    private fun load() {
        viewModelScope.launch {
            runCatching { loadInternal() }
                .onFailure { e ->
                    update { it.copy(loading = false, missing = true, snackbar = e.message ?: "加载失败") }
                }
        }
    }

    private suspend fun loadInternal() {
        val form = repo.getForm(formId)
        if (form == null) {
            update { it.copy(loading = false, missing = true) }
            return
        }
        val keys = repo.getKeys(formId)
        val options = repo.getOptions(formId)
        val drugs = repo.getDrugs(formId)
        val combos = loadCombos(formId, drugs)
        val items = repo.getProjectItems(formId)
        val source = when {
            recordId != null -> repo.getRecord(recordId)
            copyFromId != null -> repo.getRecord(copyFromId)
            else -> null
        }
        if (recordId != null && source == null) {
            update { it.copy(loading = false, missing = true, form = form, snackbar = "记录不存在") }
            return
        }
        val isEdit = recordId != null
        val copyRequested = copyFromId != null && recordId == null
        val copySource = if (copyRequested) source else null
        val isCopy = copyRequested && copySource != null
        val copyMissing = copyRequested && copySource == null
        val timeKeyId = form.timeKeyId
        val drugKey = keys.firstOrNull { it.type == KeyTypes.DRUG_ITEMS }
        val effectiveSource = if (isEdit || isCopy) source else null
        val originalValues = if (isEdit && effectiveSource != null) {
            RecordValues.decode(effectiveSource.valuesJson, keys)
        } else {
            null
        }
        val built = buildDraft(
            keys = keys,
            options = options,
            drugs = drugs,
            items = items,
            source = effectiveSource,
            timeKeyId = timeKeyId,
            isCopy = isCopy,
        )
        val copySourceMs = if (isCopy && copySource != null) {
            RecordFormat.effectiveTimeMs(copySource, timeKeyId)
        } else {
            null
        }
        update {
            it.copy(
                loading = false,
                form = form,
                keys = keys,
                options = options,
                drugs = drugs,
                combos = combos,
                items = items,
                draft = built.draft,
                originalValues = originalValues,
                isEdit = isEdit,
                isCopy = isCopy,
                copySourceMs = copySourceMs,
                copySkippedRows = built.skippedCopyRows,
                timeKeyId = timeKeyId,
                drugKeyId = drugKey?.id,
                dirty = isCopy,
                missing = false,
                snackbar = if (copyMissing) "来源记录不存在，已按新增记录打开" else null,
            )
        }
    }

    private suspend fun loadCombos(formId: String, drugs: List<DrugEntity>): List<ComboUi> {
        val combos = repo.getCombos(formId)
        val items = repo.getComboItems(formId)
        val drugById = drugs.associateBy { it.id }
        return combos.sortedBy { it.position }.map { combo ->
            ComboUi(
                combo = combo,
                items = items.filter { it.comboId == combo.id }.sortedBy { it.position }
                    .mapNotNull { item -> drugById[item.drugId]?.let { it to item.quantity } },
            )
        }
    }

    private data class DraftBuild(val draft: RecordDraft, val skippedCopyRows: Int)

    /**
     * Builds the editable draft.
     * - Edit: keeps stored values (including disabled saved options/items and temp values) for validation against [originalValues].
     * - Copy: drops disabled saved options/items (extension rows referencing a disabled/missing item are skipped whole),
     *   keeps temp values as temp, preserves non-record-time dates, and resets the record-time project to now.
     * - New: initial rows follow the extension row rules (variable required = 1 blank row, fixed = 1 row).
     */
    private fun buildDraft(
        keys: List<KeyEntity>,
        options: List<OptionEntity>,
        drugs: List<DrugEntity>,
        items: List<ProjectItemEntity>,
        source: RecordEntity?,
        timeKeyId: String?,
        isCopy: Boolean,
    ): DraftBuild {
        val optionById = options.associateBy { it.id }
        val drugById = drugs.associateBy { it.id }
        val itemsByProject = items.groupBy { it.projectId }
        val numbers = linkedMapOf<String, String>()
        val texts = linkedMapOf<String, String>()
        val dateTimes = linkedMapOf<String, String?>()
        val singles = linkedMapOf<String, String>()
        val singleTemps = linkedMapOf<String, String>()
        val multis = linkedMapOf<String, Set<String>>()
        val multiTemps = linkedMapOf<String, List<String>>()
        val extensionRows = linkedMapOf<String, List<ExtensionRowDraft>>()
        val extensionTempItems = linkedMapOf<String, List<String>>()
        var drugRows: List<DrugRowDraft> = emptyList()
        var skippedCopyRows = 0
        val values = if (source != null) RecordValues.decode(source.valuesJson, keys) else emptyMap()

        keys.forEach { key ->
            when (key.type) {
                KeyTypes.NUMBER -> {
                    val v = values[key.id] as? FieldValue.Num
                    numbers[key.id] = if (v != null) FieldRules.formatNumber(v.value) else ""
                }

                KeyTypes.TEXT -> {
                    texts[key.id] = (values[key.id] as? FieldValue.Text)?.value.orEmpty()
                }

                KeyTypes.DATETIME -> {
                    val raw = (values[key.id] as? FieldValue.DateTime)?.value
                    dateTimes[key.id] = when {
                        key.id == timeKeyId && (source == null || isCopy) -> TimeUtils.nowIsoMinute()
                        else -> raw
                    }
                }

                KeyTypes.SINGLE_SELECT -> {
                    val value = values[key.id] as? FieldValue.Single ?: return@forEach
                    if (value.isTemp) {
                        val label = value.tempLabel?.trim().orEmpty()
                        if (label.isNotEmpty()) singleTemps[key.id] = label
                    } else {
                        val raw = value.optionId
                        // Copy: only existing, enabled options are copied. Edit: keep even disabled/missing so validator reports/keeps it.
                        val keep = if (isCopy) optionById[raw]?.disabled == false else raw.isNotEmpty()
                        if (keep) singles[key.id] = raw
                    }
                }

                KeyTypes.MULTI_SELECT -> {
                    val value = values[key.id] as? FieldValue.Multi ?: return@forEach
                    val ids = value.optionIds.filter { id ->
                        if (isCopy) optionById[id]?.disabled == false else true
                    }
                    if (ids.isNotEmpty()) multis[key.id] = LinkedHashSet(ids)
                    val temps = value.tempLabels.map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .distinctBy { it.lowercase() }
                    if (temps.isNotEmpty()) multiTemps[key.id] = temps
                }

                KeyTypes.DRUG_ITEMS -> {
                    val drugValues = (values[key.id] as? FieldValue.Drugs)?.items.orEmpty()
                    var rows = drugValues.map { item ->
                        DrugRowDraft(
                            drugId = item.drugId,
                            quantityText = FieldRules.formatQuantity(item.quantity),
                            state = QuantityState.MANUAL,
                        )
                    }
                    if (isCopy) rows = rows.filter { row -> drugById[row.drugId]?.disabled != true }
                    if (source == null) {
                        rows = if (key.required) listOf(DrugRowDraft()) else emptyList()
                    }
                    drugRows = rows
                }

                KeyTypes.EXTENSION -> {
                    val snapshot = ExtensionLogic.snapshotOf(key)
                    val projectItems = itemsByProject[key.id].orEmpty()
                    val itemById = projectItems.associateBy { it.id }
                    val srcRows = (values[key.id] as? FieldValue.Extension)?.rows.orEmpty()
                    val mapped = ArrayList<ExtensionRowDraft>()
                    srcRows.forEach { rowValue ->
                        if (ExtensionLogic.isBlankRow(rowValue)) return@forEach
                        var itemId = rowValue.itemId?.trim()?.takeIf { it.isNotEmpty() }
                        var itemName = rowValue.itemName?.trim()?.takeIf { it.isNotEmpty() }
                        if (isCopy) {
                            if (itemId != null) {
                                val item = itemById[itemId]
                                if (item == null || item.disabled) {
                                    skippedCopyRows++
                                    return@forEach
                                }
                                // A saved item wins over a stray temp name when copying.
                                itemName = null
                            }
                        }
                        val rowNumbers = linkedMapOf<String, String>()
                        val rowTexts = linkedMapOf<String, String>()
                        val rowDateTimes = linkedMapOf<String, String?>()
                        val rowSingles = linkedMapOf<String, String?>()
                        val rowMultis = linkedMapOf<String, Set<String>>()
                        snapshot?.fields?.forEach fieldLoop@{ field ->
                            val v = rowValue.values[field.id] ?: return@fieldLoop
                            when (field.kind) {
                                ExtensionKinds.NUMBER -> (v as? FieldValue.Num)?.let {
                                    rowNumbers[field.id] = FieldRules.formatNumber(it.value)
                                }
                                ExtensionKinds.TEXT -> (v as? FieldValue.Text)?.let {
                                    rowTexts[field.id] = it.value
                                }
                                ExtensionKinds.DATETIME -> (v as? FieldValue.DateTime)?.let {
                                    rowDateTimes[field.id] = it.value
                                }
                                ExtensionKinds.SINGLE_SELECT -> (v as? FieldValue.Single)?.let {
                                    rowSingles[field.id] = it.optionId
                                }
                                ExtensionKinds.MULTI_SELECT -> (v as? FieldValue.Multi)?.let {
                                    rowMultis[field.id] = LinkedHashSet(it.optionIds)
                                }
                                else -> Unit
                            }
                        }
                        mapped.add(
                            ExtensionRowDraft(
                                itemId = itemId,
                                itemName = itemName,
                                numbers = rowNumbers,
                                texts = rowTexts,
                                dateTimes = rowDateTimes,
                                singles = rowSingles,
                                multis = rowMultis,
                            )
                        )
                    }
                    val finalRows: List<ExtensionRowDraft> = when {
                        snapshot == null -> emptyList()
                        // Fixed-row mode always shows exactly one row (stored data is statically limited to 1).
                        !snapshot.variableRows -> if (mapped.isEmpty()) listOf(ExtensionRowDraft()) else listOf(mapped.first())
                        mapped.isEmpty() && key.required -> listOf(ExtensionRowDraft())
                        else -> mapped
                    }
                    if (snapshot != null) extensionRows[key.id] = finalRows
                    val temps = finalRows.mapNotNull { it.itemName?.trim()?.takeIf { n -> n.isNotEmpty() } }
                        .distinctBy { it.lowercase() }
                    if (temps.isNotEmpty()) extensionTempItems[key.id] = temps
                }
            }
        }
        return DraftBuild(
            draft = RecordDraft(
                numbers = numbers,
                texts = texts,
                dateTimes = dateTimes,
                singles = singles,
                multis = multis,
                drugRows = drugRows,
                drugKeyId = keys.firstOrNull { it.type == KeyTypes.DRUG_ITEMS }?.id,
                singleTemps = singleTemps,
                multiTemps = multiTemps,
                extensionRows = extensionRows,
                extensionTempItems = extensionTempItems,
            ),
            skippedCopyRows = skippedCopyRows,
        )
    }

    fun refreshDictionary() {
        if (isLoadingDictionary || _state.value.form == null) return
        isLoadingDictionary = true
        viewModelScope.launch {
            runCatching {
                val drugs = repo.getDrugs(formId)
                val options = repo.getOptions(formId)
                val combos = loadCombos(formId, drugs)
                val items = repo.getProjectItems(formId)
                update { it.copy(drugs = drugs, options = options, combos = combos, items = items) }
            }
            isLoadingDictionary = false
        }
    }

    fun dismissSnackbar() = update { it.copy(snackbar = null) }

    private fun mutateDraft(transform: (RecordDraft) -> RecordDraft, clearKey: String? = null, clearRow: String? = null) {
        update { st ->
            st.copy(
                draft = transform(st.draft),
                errors = if (clearKey != null) st.errors - clearKey else st.errors,
                rowErrors = if (clearRow != null) st.rowErrors - clearRow else st.rowErrors,
                generalError = null,
                dirty = true,
            )
        }
    }

    // ---------------------------------------------------------------------
    // Basic projects
    // ---------------------------------------------------------------------

    fun setNumber(keyId: String, text: String) =
        mutateDraft({ it.copy(numbers = it.numbers + (keyId to text)) }, clearKey = keyId)

    fun setText(keyId: String, text: String) =
        mutateDraft({ it.copy(texts = it.texts + (keyId to text)) }, clearKey = keyId)

    fun setDateTime(keyId: String, iso: String?) =
        mutateDraft({ it.copy(dateTimes = it.dateTimes + (keyId to iso)) }, clearKey = keyId)

    /** Select a saved option (clears any 仅本次 value of the same project). */
    fun setSingle(keyId: String, optionId: String?) = mutateDraft({
        it.copy(
            singles = if (optionId == null) it.singles - keyId else it.singles + (keyId to optionId),
            singleTemps = it.singleTemps - keyId,
        )
    }, clearKey = keyId)

    /** Select a 仅本次 option (clears any saved option of the same project). */
    fun setSingleTemp(keyId: String, label: String) {
        val clean = label.trim()
        if (clean.isEmpty()) return
        mutateDraft({
            it.copy(
                singles = it.singles - keyId,
                singleTemps = it.singleTemps + (keyId to clean),
            )
        }, clearKey = keyId)
    }

    /** Clear a selectable single option (only offered for optional projects). */
    fun clearSingle(keyId: String) = mutateDraft({
        it.copy(singles = it.singles - keyId, singleTemps = it.singleTemps - keyId)
    }, clearKey = keyId)

    /** Update selected saved options for multi-select; keeps 仅本次 values untouched. */
    fun setMulti(keyId: String, ids: Set<String>) = mutateDraft({
        it.copy(multis = if (ids.isEmpty()) it.multis - keyId else it.multis + (keyId to ids))
    }, clearKey = keyId)

    /** Update 仅本次 values for multi-select (in selection order); keeps saved selections untouched. */
    fun setMultiTemp(keyId: String, labels: List<String>) {
        val clean = cleanTempLabels(labels)
        mutateDraft({
            it.copy(multiTemps = if (clean.isEmpty()) it.multiTemps - keyId else it.multiTemps + (keyId to clean))
        }, clearKey = keyId)
    }

    /** Apply a whole multi-select picker session: saved selections + 仅本次 labels in selection order. */
    fun setMultiSelection(keyId: String, ids: Set<String>, tempLabels: List<String>) {
        val clean = cleanTempLabels(tempLabels)
        mutateDraft({
            it.copy(
                multis = if (ids.isEmpty()) it.multis - keyId else it.multis + (keyId to ids),
                multiTemps = if (clean.isEmpty()) it.multiTemps - keyId else it.multiTemps + (keyId to clean),
            )
        }, clearKey = keyId)
    }

    private fun cleanTempLabels(labels: List<String>): List<String> =
        labels.map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }

    // ---------------------------------------------------------------------
    // Drug rows (v1.2 behaviour preserved)
    // ---------------------------------------------------------------------

    fun selectDrug(rowId: String, drugId: String) {
        val st = _state.value
        val outcome = DrugLogic.selectDrug(st.draft.drugRows, rowId, drugId, st.drugs)
        update {
            it.copy(
                draft = it.draft.copy(drugRows = outcome.rows),
                snackbar = outcome.message ?: it.snackbar,
                rowErrors = it.rowErrors - rowId,
                errors = it.errors - (it.drugKeyId ?: ""),
                generalError = null,
                dirty = true,
            )
        }
    }

    fun setQuantity(rowId: String, text: String) {
        mutateDraft(
            { it.copy(drugRows = DrugLogic.updateQuantity(it.drugRows, rowId, text)) },
            clearKey = _state.value.drugKeyId,
            clearRow = rowId,
        )
    }

    fun applyPromptDefault(rowId: String) {
        mutateDraft({ it.copy(drugRows = DrugLogic.applyPromptDefault(it.drugRows, rowId)) }, clearRow = rowId)
    }

    fun dismissPrompt(rowId: String) {
        update { it.copy(draft = it.draft.copy(drugRows = DrugLogic.dismissPrompt(it.draft.drugRows, rowId))) }
    }

    fun addRow() {
        val st = _state.value
        if (st.draft.drugRows.size >= DrugLogic.MAX_RECORD_DRUG_ROWS) {
            update { it.copy(snackbar = "单次记录最多添加 30 种药品") }
            return
        }
        mutateDraft({ it.copy(drugRows = DrugLogic.addRow(it.drugRows)) })
    }

    fun removeRow(rowId: String) {
        mutateDraft(
            { it.copy(drugRows = DrugLogic.removeRow(it.drugRows, rowId)) },
            clearRow = rowId,
            clearKey = _state.value.drugKeyId,
        )
    }

    fun applyCombo(comboId: String) {
        val st = _state.value
        val ui = st.combos.firstOrNull { it.combo.id == comboId } ?: return
        val outcome = DrugLogic.applyCombo(
            rows = st.draft.drugRows,
            comboName = ui.combo.name,
            items = ui.items.map { it.first.id to it.second },
            drugs = st.drugs,
        )
        if (outcome.blocked) {
            update { it.copy(snackbar = outcome.message) }
            return
        }
        update {
            it.copy(
                draft = it.draft.copy(drugRows = outcome.rows),
                snackbar = outcome.message,
                rowErrors = emptyMap(),
                errors = it.errors - (it.drugKeyId ?: ""),
                generalError = null,
                dirty = it.dirty || outcome.applied > 0,
            )
        }
    }

    fun createDrugAndSelect(rowId: String, name: String, unit: String, defaultQtyText: String) {
        val defaultQty = if (defaultQtyText.isBlank()) null else FieldRules.parseQuantity(defaultQtyText)
        if (defaultQtyText.isNotBlank() && defaultQty == null) {
            update { it.copy(snackbar = "默认数量需在 0.01–9999 之间，最多 2 位小数") }
            return
        }
        viewModelScope.launch {
            runCatching { repo.saveDrug(formId, null, name, unit, defaultQty) }
                .onSuccess { newId ->
                    val drugs = repo.getDrugs(formId)
                    update { it.copy(drugs = drugs) }
                    selectDrug(rowId, newId)
                }
                .onFailure { e -> update { st -> st.copy(snackbar = e.message ?: "新增药品失败") } }
        }
    }

    // ---------------------------------------------------------------------
    // Extension rows
    // ---------------------------------------------------------------------

    private fun RecordEditUiState.clearedExtensionRowErrors(rowId: String, keyId: String): RecordEditUiState = copy(
        errors = errors - keyId,
        extensionRowErrors = extensionRowErrors - rowId,
        extensionFieldErrors = extensionFieldErrors.filterKeys { !it.startsWith("$rowId::") },
        generalError = null,
    )

    private fun mutateExtensionRow(
        keyId: String,
        rowId: String,
        transform: (ExtensionRowDraft) -> ExtensionRowDraft,
    ) {
        update { st ->
            val rows = st.draft.extensionRows[keyId].orEmpty()
            if (rows.none { it.id == rowId }) return@update st
            val newRows = rows.map { if (it.id == rowId) transform(it) else it }
            val cleared = st.clearedExtensionRowErrors(rowId, keyId)
            cleared.copy(
                draft = cleared.draft.copy(extensionRows = cleared.draft.extensionRows + (keyId to newRows)),
                dirty = true,
            )
        }
    }

    fun setExtensionNumber(keyId: String, rowId: String, fieldId: String, text: String) =
        mutateExtensionRow(keyId, rowId) { it.copy(numbers = it.numbers + (fieldId to text)) }

    fun setExtensionText(keyId: String, rowId: String, fieldId: String, text: String) =
        mutateExtensionRow(keyId, rowId) { it.copy(texts = it.texts + (fieldId to text)) }

    fun setExtensionDateTime(keyId: String, rowId: String, fieldId: String, iso: String?) =
        mutateExtensionRow(keyId, rowId) {
            it.copy(dateTimes = if (iso == null) it.dateTimes - fieldId else it.dateTimes + (fieldId to iso))
        }

    fun setExtensionSingle(keyId: String, rowId: String, fieldId: String, optionId: String?) =
        mutateExtensionRow(keyId, rowId) {
            it.copy(singles = if (optionId == null) it.singles - fieldId else it.singles + (fieldId to optionId))
        }

    fun setExtensionMulti(keyId: String, rowId: String, fieldId: String, ids: Set<String>) =
        mutateExtensionRow(keyId, rowId) {
            it.copy(multis = if (ids.isEmpty()) it.multis - fieldId else it.multis + (fieldId to ids))
        }

    /** Select a saved dictionary item for a row (clears any 仅本次 item name on that row). */
    fun selectExtensionItem(keyId: String, rowId: String, itemId: String) =
        mutateExtensionRow(keyId, rowId) { it.copy(itemId = itemId, itemName = null) }

    /** Select a 仅本次 dictionary item for a row (keeps it in the record-level temp draft for cross-row reuse). */
    fun selectExtensionTempItem(keyId: String, rowId: String, label: String) {
        val clean = label.trim()
        if (clean.isEmpty()) return
        update { st ->
            val rows = st.draft.extensionRows[keyId].orEmpty()
            if (rows.none { it.id == rowId }) return@update st
            val oldTemps = st.draft.extensionTempItems[keyId].orEmpty().toMutableList()
            val canonical = oldTemps.firstOrNull { it.trim().equals(clean, ignoreCase = true) } ?: clean
            if (oldTemps.none { it.trim().equals(canonical, ignoreCase = true) }) oldTemps.add(canonical)
            val newRows = rows.map {
                if (it.id == rowId) it.copy(itemId = null, itemName = canonical) else it
            }
            val cleared = st.clearedExtensionRowErrors(rowId, keyId)
            cleared.copy(
                draft = cleared.draft.copy(
                    extensionRows = cleared.draft.extensionRows + (keyId to newRows),
                    extensionTempItems = cleared.draft.extensionTempItems + (keyId to oldTemps),
                ),
                dirty = true,
            )
        }
    }

    fun clearExtensionItem(keyId: String, rowId: String) =
        mutateExtensionRow(keyId, rowId) { it.copy(itemId = null, itemName = null) }

    /** Append a blank 仅本次 row in variable-row mode; returns the new row ID (null when not allowed). */
    fun addExtensionRow(keyId: String): String? {
        val st = _state.value
        val key = st.keys.firstOrNull { it.id == keyId } ?: return null
        val snapshot = ExtensionLogic.snapshotOf(key) ?: return null
        if (!snapshot.variableRows) return null
        val rows = st.draft.extensionRows[keyId].orEmpty()
        if (rows.size >= ExtensionLimits.MAX_ROWS) {
            update { it.copy(snackbar = "最多添加 ${ExtensionLimits.MAX_ROWS} 行") }
            return null
        }
        val row = ExtensionRowDraft()
        update {
            it.copy(
                draft = it.draft.copy(extensionRows = it.draft.extensionRows + (keyId to (rows + row))),
                errors = it.errors - keyId,
                generalError = null,
                dirty = true,
            )
        }
        return row.id
    }

    /** Remove one row in variable-row mode; required projects keep at least one row. */
    fun removeExtensionRow(keyId: String, rowId: String) {
        val st = _state.value
        val key = st.keys.firstOrNull { it.id == keyId } ?: return
        val snapshot = ExtensionLogic.snapshotOf(key) ?: return
        if (!snapshot.variableRows) return
        val rows = st.draft.extensionRows[keyId].orEmpty()
        if (rows.none { it.id == rowId }) return
        if (key.required && rows.size <= 1) {
            update { it.copy(snackbar = "必填项目至少保留 1 行") }
            return
        }
        val newRows = rows.filterNot { it.id == rowId }
        update { st2 ->
            st2.copy(
                draft = st2.draft.copy(extensionRows = st2.draft.extensionRows + (keyId to newRows)),
                errors = st2.errors - keyId,
                extensionRowErrors = st2.extensionRowErrors - rowId,
                extensionFieldErrors = st2.extensionFieldErrors.filterKeys { !it.startsWith("$rowId::") },
                generalError = null,
                dirty = true,
            )
        }
    }

    // ---------------------------------------------------------------------
    // Quick add: basic options
    // ---------------------------------------------------------------------

    private fun validateNewOptionName(raw: String, options: List<OptionEntity>): String? {
        if (ExtensionLogic.hasControl(raw)) return "选项名称不能包含换行或控制字符"
        val clean = raw.trim()
        if (clean.isEmpty()) return "请输入选项名称"
        if (clean.length > ExtensionLimits.MAX_LABEL) return "选项名称最多 ${ExtensionLimits.MAX_LABEL} 个字符"
        val existing = options.firstOrNull { it.label.trim().equals(clean, ignoreCase = true) }
        return when {
            existing == null -> null
            existing.disabled -> "该选项已停用，请在项目编辑中恢复"
            else -> "已有同名选项，请直接选择"
        }
    }

    /**
     * Quick-add an option from the record page.
     *
     * - `save`: writes the new option to project config via repository; for single-select the draft is updated
     *   immediately (picker closes); for multi-select the picker applies the returned ID on 「完成」.
     * - `temp`: only template for the current record; single-select updates the draft and closes; multi-select
     *   returns [QuickAddResult.Temp] and the picker keeps it in its session list until 「完成」.
     * - `forbid`: rejected (no UI entry, guarded here as well).
     *
     * A temp name that matches an existing saved option (enabled/disabled) is always blocked per PRD 6.7;
     * `save` mode additionally blocks names that collide with an existing 仅本次 value/draft.
     */
    fun addOptionAndSelect(
        keyId: String,
        rawLabel: String,
        multi: Boolean,
        existingTempLabels: List<String> = emptyList(),
        onResult: (QuickAddResult) -> Unit = {},
    ) {
        val st = _state.value
        val key = st.keys.firstOrNull { it.id == keyId }
        if (key == null || (key.type != KeyTypes.SINGLE_SELECT && key.type != KeyTypes.MULTI_SELECT)) {
            onResult(QuickAddResult.Error("该项目不支持选项"))
            return
        }
        val mode = optionAddMode(key)
        if (mode == "forbid") {
            onResult(QuickAddResult.Error("当前设置为不允许记录时新增；请先在项目编辑中添加"))
            return
        }
        val keyOptions = st.options.filter { it.keyId == keyId }
        validateNewOptionName(rawLabel, keyOptions)?.let {
            onResult(QuickAddResult.Error(it))
            return
        }
        val clean = rawLabel.trim()
        val tempPool = LinkedHashMap<String, String>()
        fun putTemp(raw: String) {
            val c = raw.trim()
            if (c.isNotEmpty()) tempPool.putIfAbsent(c.lowercase(), c)
        }
        existingTempLabels.forEach(::putTemp)
        if (multi) st.draft.multiTemps[keyId].orEmpty().forEach(::putTemp) else st.draft.singleTemps[keyId]?.let(::putTemp)
        val tempMatch = tempPool[clean.lowercase()]

        if (mode == "temp") {
            val label = tempMatch ?: clean
            if (multi) {
                onResult(QuickAddResult.Temp(label))
            } else {
                applyTempSingle(keyId, label)
                onResult(QuickAddResult.Temp(label))
            }
            return
        }

        // Save mode: temp name collision is blocked (and never promoted to the config).
        if (tempMatch != null) {
            onResult(QuickAddResult.Error("已有仅本次同名项，请直接选择；如需保存到表单，请先在项目编辑中添加"))
            return
        }

        viewModelScope.launch {
            runCatching { repo.addOption(keyId, clean) }
                .onSuccess { optionId ->
                    val options = repo.getOptions(formId)
                    update { st2 ->
                        if (!multi) {
                            st2.copy(
                                options = options,
                                draft = st2.draft.copy(
                                    singles = st2.draft.singles + (keyId to optionId),
                                    singleTemps = st2.draft.singleTemps - keyId,
                                ),
                                errors = st2.errors - keyId,
                                generalError = null,
                                dirty = true,
                            )
                        } else {
                            st2.copy(
                                options = options,
                                errors = st2.errors - keyId,
                                generalError = null,
                            )
                        }
                    }
                    onResult(QuickAddResult.Saved(optionId))
                }
                .onFailure { e -> onResult(QuickAddResult.Error(e.message ?: "新增选项失败")) }
        }
    }

    private fun applyTempSingle(keyId: String, label: String) {
        update { st ->
            st.copy(
                draft = st.draft.copy(
                    singles = st.draft.singles - keyId,
                    singleTemps = st.draft.singleTemps + (keyId to label),
                ),
                errors = st.errors - keyId,
                generalError = null,
                dirty = true,
            )
        }
    }

    // ---------------------------------------------------------------------
    // Quick add: extension dictionary items
    // ---------------------------------------------------------------------

    private fun validateNewItemName(raw: String, items: List<ProjectItemEntity>): String? {
        if (ExtensionLogic.hasControl(raw)) return "条目名称不能包含换行或控制字符"
        val clean = raw.trim()
        if (clean.isEmpty()) return "请输入条目名称"
        if (clean.length > ExtensionLimits.MAX_LABEL) return "条目名称最多 ${ExtensionLimits.MAX_LABEL} 个字符"
        val existing = items.firstOrNull { it.name.trim().equals(clean, ignoreCase = true) }
        return when {
            existing == null -> null
            existing.disabled -> "该条目已停用，请在项目编辑中恢复"
            else -> "已有同名条目，请直接选择"
        }
    }

    /**
     * Quick-add a dictionary item from an extension row and select it on that row.
     *
     * - `save`: writes to project dictionary via repository, then selects the new item on the row.
     * - `temp`: adds/reuses a 仅本次 name in the record-level draft list and selects it on the row.
     * - `forbid`: rejected.
     */
    fun addExtensionItemAndSelect(
        keyId: String,
        rowId: String,
        rawName: String,
        onResult: (QuickAddResult) -> Unit = {},
    ) {
        val st = _state.value
        val key = st.keys.firstOrNull { it.id == keyId }
        if (key == null) {
            onResult(QuickAddResult.Error("项目不存在"))
            return
        }
        val config = ExtensionLogic.configOf(key, st.items.filter { it.projectId == keyId })
        if (config == null || !config.hasDictionary) {
            onResult(QuickAddResult.Error("该项目没有字典字段"))
            return
        }
        val rows = st.draft.extensionRows[keyId].orEmpty()
        if (rows.none { it.id == rowId }) {
            onResult(QuickAddResult.Error("该行已不存在，请重试"))
            return
        }
        val mode = extensionAddMode(key) ?: "forbid"
        if (mode == "forbid") {
            onResult(QuickAddResult.Error("当前设置为不允许记录时新增；请先在项目编辑中添加"))
            return
        }
        validateNewItemName(rawName, config.items)?.let {
            onResult(QuickAddResult.Error(it))
            return
        }
        val clean = rawName.trim()
        val tempPool = LinkedHashMap<String, String>()
        fun putTemp(raw: String) {
            val c = raw.trim()
            if (c.isNotEmpty()) tempPool.putIfAbsent(c.lowercase(), c)
        }
        st.draft.extensionTempItems[keyId].orEmpty().forEach(::putTemp)
        rows.forEach { r -> r.itemName?.let(::putTemp) }
        val tempMatch = tempPool[clean.lowercase()]

        if (mode == "temp") {
            val label = tempMatch ?: clean
            selectExtensionTempItem(keyId, rowId, label)
            onResult(QuickAddResult.Temp(label))
            return
        }

        if (tempMatch != null) {
            onResult(QuickAddResult.Error("已有仅本次同名项，请直接选择；如需保存到表单，请先在项目编辑中添加"))
            return
        }

        viewModelScope.launch {
            runCatching {
                val newId = repo.addExtensionItem(keyId, clean)
                val items = repo.getProjectItems(formId)
                newId to items
            }.onSuccess { (newId, items) ->
                update { st2 ->
                    val currentRows = st2.draft.extensionRows[keyId].orEmpty()
                    if (currentRows.none { it.id == rowId }) {
                        st2.copy(items = items)
                    } else {
                        val newRows = currentRows.map {
                            if (it.id == rowId) it.copy(itemId = newId, itemName = null) else it
                        }
                        val cleared = st2.clearedExtensionRowErrors(rowId, keyId)
                        cleared.copy(
                            items = items,
                            draft = cleared.draft.copy(
                                extensionRows = cleared.draft.extensionRows + (keyId to newRows),
                            ),
                            dirty = true,
                        )
                    }
                }
                onResult(QuickAddResult.Saved(newId))
            }.onFailure { e -> onResult(QuickAddResult.Error(e.message ?: "新增条目失败")) }
        }
    }

    // ---------------------------------------------------------------------
    // Save
    // ---------------------------------------------------------------------

    private data class ErrorMapping(
        val keyErrors: Map<String, String>,
        val drugRowErrors: Map<String, String>,
        val extensionRowErrors: Map<String, List<String>>,
        val extensionFieldErrors: Map<String, String>,
        val general: String?,
    )

    private fun mapErrors(st: RecordEditUiState, errors: List<ValidationError>): ErrorMapping {
        val drugRowIds = st.draft.drugRows.map { it.id }.toSet()
        val extensionKeyByRow = HashMap<String, KeyEntity>()
        st.keys.filter { it.type == KeyTypes.EXTENSION }.forEach { key ->
            st.draft.extensionRows[key.id].orEmpty().forEach { row -> extensionKeyByRow[row.id] = key }
        }
        val keyErrors = linkedMapOf<String, String>()
        val drugRowErrors = linkedMapOf<String, String>()
        val extensionRowErrors = linkedMapOf<String, MutableList<String>>()
        val extensionFieldErrors = linkedMapOf<String, String>()
        var general: String? = null
        val fieldLabelRegex = Regex("「([^」]+)」")
        errors.forEach { err ->
            when {
                err.targetId == RecordValidator.GENERAL_ERROR_TARGET -> {
                    if (general == null) general = err.message
                }
                extensionKeyByRow.containsKey(err.targetId) -> {
                    val key = extensionKeyByRow.getValue(err.targetId)
                    extensionRowErrors.getOrPut(err.targetId) { mutableListOf() }.add(err.message)
                    // Field errors carry the field name 「字段名」; map them to the field so they render in place.
                    val label = fieldLabelRegex.find(err.message)?.groupValues?.getOrNull(1)
                    val field = if (label != null) {
                        ExtensionLogic.snapshotOf(key)?.fields?.firstOrNull { it.label == label }
                    } else {
                        null
                    }
                    if (field != null) {
                        val fieldKey = "${err.targetId}::${field.id}"
                        if (!extensionFieldErrors.containsKey(fieldKey)) extensionFieldErrors[fieldKey] = err.message
                    }
                }
                err.targetId in drugRowIds -> {
                    if (!drugRowErrors.containsKey(err.targetId)) drugRowErrors[err.targetId] = err.message
                }
                else -> {
                    if (!keyErrors.containsKey(err.targetId)) keyErrors[err.targetId] = err.message
                }
            }
        }
        return ErrorMapping(
            keyErrors = keyErrors,
            drugRowErrors = drugRowErrors,
            extensionRowErrors = extensionRowErrors,
            extensionFieldErrors = extensionFieldErrors,
            general = general,
        )
    }

    fun save() {
        val st = _state.value
        val form = st.form ?: return
        if (st.saving) return
        val now = TimeUtils.nowMs()
        val result = RecordValidator.validateForForm(
            draft = st.draft,
            keys = st.keys,
            timeKeyId = form.timeKeyId,
            options = st.options,
            drugs = st.drugs,
            nowMs = now,
            original = if (st.isEdit) st.originalValues else null,
            items = st.items,
        )
        if (!result.isValid) {
            val mapping = mapErrors(st, result.errors)
            update {
                it.copy(
                    errors = mapping.keyErrors,
                    rowErrors = mapping.drugRowErrors,
                    extensionRowErrors = mapping.extensionRowErrors,
                    extensionFieldErrors = mapping.extensionFieldErrors,
                    generalError = mapping.general,
                    errorTick = it.errorTick + 1,
                    snackbar = "请检查填写内容",
                )
            }
            return
        }
        update {
            it.copy(
                saving = true,
                errors = emptyMap(),
                rowErrors = emptyMap(),
                extensionRowErrors = emptyMap(),
                extensionFieldErrors = emptyMap(),
                generalError = null,
            )
        }
        viewModelScope.launch {
            runCatching {
                repo.saveRecord(formId, recordId, result.values, now)
            }.onSuccess { id ->
                update { it.copy(saving = false, savedRecordId = id) }
            }.onFailure { e ->
                update { it.copy(saving = false, snackbar = e.message ?: "保存失败，请重试") }
            }
        }
    }
}
