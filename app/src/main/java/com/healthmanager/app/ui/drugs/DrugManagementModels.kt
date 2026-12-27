package com.healthmanager.app.ui.drugs

import com.healthmanager.app.data.DrugUsageSummary
import com.healthmanager.app.data.db.DrugEntity
import com.healthmanager.app.domain.FieldRules

/** One resolved quick-combo item (drug name/unit come from the form's drug dictionary). */
internal data class ComboItemUi(
    val drugId: String,
    val drugName: String,
    val unit: String,
    val quantity: Double,
    val drugDisabled: Boolean,
)

/** One quick combo, ready to render in the list and the editor. */
internal data class ComboUi(
    val id: String,
    val name: String,
    val items: List<ComboItemUi>,
    val hasDisabledDrug: Boolean,
) {
    /** e.g. "氨氯地平 1 片、阿司匹林 1 片". */
    val compositionText: String
        get() = items.joinToString("、") { item ->
            val quantity = FieldRules.formatQuantity(item.quantity)
            val unit = item.unit.trim()
            if (unit.isEmpty()) {
                "${item.drugName} $quantity"
            } else {
                "${item.drugName} $quantity $unit"
            }
        }
}

/** State rendered by [DrugManagementScreen]. */
internal data class DrugManagementUiState(
    val isLoading: Boolean = true,
    val formName: String = "",
    val drugs: List<DrugEntity> = emptyList(),
    val combos: List<ComboUi> = emptyList(),
)

/** Open drug "add" (editing == null) or "edit" dialog request. */
internal data class DrugEditorRequest(val editing: DrugEntity?)

/** Result of the usage lookup performed before asking to disable a drug. */
internal data class DisableDrugRequest(
    val drug: DrugEntity,
    val usage: DrugUsageSummary,
)

/** Open combo "new" (editing == null) or "edit" dialog request. */
internal data class ComboEditorRequest(val editing: ComboUi?)

/** Focus/scroll request targeting one combo row; [tick] re-triggers it for the same row. */
internal data class RowFocusRequest(
    val rowId: String,
    val tick: Int,
)
