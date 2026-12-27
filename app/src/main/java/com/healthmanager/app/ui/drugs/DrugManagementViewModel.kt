package com.healthmanager.app.ui.drugs

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.healthmanager.app.HealthApp
import com.healthmanager.app.data.DrugUsageSummary
import com.healthmanager.app.data.HealthException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext

/**
 * Holds the live "drug dictionary + quick combos" view state for one form and
 * exposes the repository writes used by the dialogs. All writes are instant-save
 * (the caller shows the success snackbar / error message).
 */
internal class DrugManagementViewModel(
    application: Application,
    private val formId: String,
) : AndroidViewModel(application) {

    private val repository = (application as HealthApp).repository

    val uiState: StateFlow<DrugManagementUiState> = combine(
        repository.form(formId),
        repository.drugs(formId),
        repository.combos(formId),
        repository.comboItems(formId),
    ) { form, drugs, combos, comboItems ->
        val drugById = drugs.associateBy { it.id }
        val itemsByCombo = comboItems.groupBy { it.comboId }
        val comboUis = combos.map { combo ->
            val items = itemsByCombo[combo.id].orEmpty().map { item ->
                val drug = drugById[item.drugId]
                ComboItemUi(
                    drugId = item.drugId,
                    drugName = drug?.name ?: "未知药品",
                    unit = drug?.unit.orEmpty(),
                    quantity = item.quantity,
                    drugDisabled = drug == null || drug.disabled,
                )
            }
            ComboUi(
                id = combo.id,
                name = combo.name,
                items = items,
                hasDisabledDrug = items.any { it.drugDisabled },
            )
        }
        DrugManagementUiState(
            isLoading = false,
            formName = form?.name.orEmpty(),
            drugs = drugs,
            combos = comboUis,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000L),
        initialValue = DrugManagementUiState(),
    )

    suspend fun getDrugUsage(drugId: String): DrugUsageSummary = withContext(Dispatchers.IO) {
        repository.getDrugUsage(formId, drugId)
    }

    /**
     * The repository does not enforce the 200-drug-per-form limit, so this page
     * enforces it here as well as in the UI (button disabled + hint at 200).
     */
    suspend fun saveDrug(
        drugId: String?,
        name: String,
        unit: String,
        defaultQuantity: Double?,
    ): String = withContext(Dispatchers.IO) {
        if (drugId == null && repository.getDrugs(formId).size >= MAX_DRUGS) {
            throw HealthException("每个表单最多添加 $MAX_DRUGS 种药品")
        }
        repository.saveDrug(formId, drugId, name, unit, defaultQuantity)
    }

    suspend fun setDrugDisabled(drugId: String, disabled: Boolean) = withContext(Dispatchers.IO) {
        repository.setDrugDisabled(drugId, disabled)
    }

    suspend fun saveCombo(
        comboId: String?,
        name: String,
        items: List<Pair<String, Double>>,
    ): String = withContext(Dispatchers.IO) {
        if (comboId == null && repository.getCombos(formId).size >= MAX_COMBOS) {
            throw HealthException("最多添加 $MAX_COMBOS 个快捷组合")
        }
        repository.saveCombo(formId, comboId, name, items)
    }

    suspend fun deleteCombo(comboId: String) = withContext(Dispatchers.IO) {
        repository.deleteCombo(comboId)
    }
}
