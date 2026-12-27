package com.healthmanager.app.domain

import com.healthmanager.app.data.db.DrugEntity
import java.util.UUID

object DrugLogic {
    const val MAX_RECORD_DRUG_ROWS = 30

    data class SelectOutcome(
        val rows: List<DrugRowDraft>,
        val message: String? = null,
        val blocked: Boolean = false,
    )

    data class ComboApplyOutcome(
        val rows: List<DrugRowDraft>,
        val applied: Int,
        val skippedPresent: List<String>,
        val skippedDisabled: List<String>,
        val message: String,
        val blocked: Boolean = false,
    )

    fun isBlank(row: DrugRowDraft): Boolean =
        row.drugId == null && row.quantityText.isBlank()

    fun addRow(rows: List<DrugRowDraft>): List<DrugRowDraft> {
        if (rows.size >= MAX_RECORD_DRUG_ROWS) return rows
        return rows + DrugRowDraft()
    }

    fun removeRow(rows: List<DrugRowDraft>, rowId: String): List<DrugRowDraft> =
        rows.filterNot { it.id == rowId }

    fun updateQuantity(rows: List<DrugRowDraft>, rowId: String, text: String): List<DrugRowDraft> =
        rows.map { row ->
            if (row.id != rowId) row
            else row.copy(
                quantityText = text,
                state = if (text.isBlank()) QuantityState.EMPTY else QuantityState.MANUAL,
                prompt = null,
            )
        }

    fun applyPromptDefault(rows: List<DrugRowDraft>, rowId: String): List<DrugRowDraft> =
        rows.map { row ->
            if (row.id != rowId) row
            else {
                val def = row.prompt?.applyDefaultValue
                if (def == null) row
                else row.copy(
                    quantityText = FieldRules.formatQuantity(def),
                    state = QuantityState.AUTO,
                    prompt = null,
                )
            }
        }

    fun dismissPrompt(rows: List<DrugRowDraft>, rowId: String): List<DrugRowDraft> =
        rows.map { if (it.id == rowId) it.copy(prompt = null) else it }

    /**
     * Select/change the drug of one row, applying PRD 7.4.2 default-quantity rules.
     * A drug already used by another row is rejected (same record, one row per drug).
     */
    fun selectDrug(
        rows: List<DrugRowDraft>,
        rowId: String,
        newDrugId: String,
        drugs: List<DrugEntity>,
    ): SelectOutcome {
        val row = rows.firstOrNull { it.id == rowId } ?: return SelectOutcome(rows)
        val newDrug = drugs.firstOrNull { it.id == newDrugId }
            ?: return SelectOutcome(rows, "药品不存在，请刷新后重试", blocked = true)
        if (row.drugId == newDrugId) {
            return SelectOutcome(rows.map { if (it.id == rowId) it.copy(prompt = null) else it })
        }
        val duplicate = rows.firstOrNull { it.id != rowId && it.drugId == newDrugId }
        if (duplicate != null) {
            return SelectOutcome(rows, "该药品已在本次记录中，请直接修改数量", blocked = true)
        }
        val default = newDrug.defaultQuantity
        val unitSuffix = newDrug.unit.takeIf { it.isNotBlank() }?.let { " $it" } ?: ""
        val currentText = row.quantityText.trim()
        val currentValue = FieldRules.parseNumber(currentText)
        // 有效状态由数量文本与用户是否手动输入共同决定：
        // 数量为空即「空」；未选药却有数量、或用户手填/既有值均为「手动」；
        // 只有已选药且数量确由默认用量填入时才是「自动」。
        val currentState = when {
            currentText.isEmpty() -> QuantityState.EMPTY
            row.drugId == null -> QuantityState.MANUAL
            row.state == QuantityState.AUTO -> QuantityState.AUTO
            else -> QuantityState.MANUAL
        }

        val updated: DrugRowDraft
        val message: String?
        when (currentState) {
            QuantityState.EMPTY -> {
                if (default != null) {
                    updated = row.copy(
                        drugId = newDrugId,
                        quantityText = FieldRules.formatQuantity(default),
                        state = QuantityState.AUTO,
                        prompt = null,
                    )
                    message = "已按默认用量填入 ${FieldRules.formatQuantity(default)}$unitSuffix"
                } else {
                    updated = row.copy(
                        drugId = newDrugId,
                        quantityText = "",
                        state = QuantityState.EMPTY,
                        prompt = null,
                    )
                    message = "已选择『${newDrug.name}』，请填写数量"
                }
            }
            QuantityState.AUTO -> {
                if (default != null) {
                    updated = row.copy(
                        drugId = newDrugId,
                        quantityText = FieldRules.formatQuantity(default),
                        state = QuantityState.AUTO,
                        prompt = null,
                    )
                    message = "已按默认用量填入 ${FieldRules.formatQuantity(default)}$unitSuffix"
                } else {
                    updated = row.copy(
                        drugId = newDrugId,
                        quantityText = "",
                        state = QuantityState.EMPTY,
                        prompt = null,
                    )
                    message = "『${newDrug.name}』没有默认用量，请填写数量"
                }
            }
            QuantityState.MANUAL -> {
                val sameAsDefault = default != null && currentValue != null &&
                    FieldRules.formatNumber(currentValue) == FieldRules.formatNumber(default)
                updated = when {
                    default != null && !sameAsDefault -> row.copy(
                        drugId = newDrugId,
                        state = QuantityState.MANUAL,
                        prompt = RowPrompt(
                            message = "当前数量为 $currentText，『${newDrug.name}』默认 ${FieldRules.formatQuantity(default)}$unitSuffix，是否改用默认？",
                            applyDefaultText = "改用默认 ${FieldRules.formatQuantity(default)}$unitSuffix",
                            applyDefaultValue = default,
                        ),
                    )
                    default == null -> row.copy(
                        drugId = newDrugId,
                        state = QuantityState.MANUAL,
                        prompt = RowPrompt("已更换药品，当前数量仍为 $currentText，请核对"),
                    )
                    // 新默认与当前手填值相同：不覆盖、不提示（PRD v1.2 7.4.2）。
                    else -> row.copy(drugId = newDrugId, state = QuantityState.MANUAL, prompt = null)
                }
                message = null
            }
        }
        return SelectOutcome(rows.map { if (it.id == rowId) updated else it }, message)
    }

    /**
     * Apply a quick combo. Existing rows are never overwritten; blank rows are
     * filled first, then new rows are appended. Disabled drugs and drugs already
     * present are skipped. If the result would exceed 30 rows the whole apply is
     * rejected and rows stay unchanged.
     */
    fun applyCombo(
        rows: List<DrugRowDraft>,
        comboName: String,
        items: List<Pair<String, Double>>,
        drugs: List<DrugEntity>,
        maxRows: Int = MAX_RECORD_DRUG_ROWS,
    ): ComboApplyOutcome {
        val drugById = drugs.associateBy { it.id }
        val presentIds = rows.mapNotNull { it.drugId }.toMutableSet()
        val toAdd = mutableListOf<Pair<DrugEntity, Double>>()
        val skippedPresent = mutableListOf<String>()
        val skippedDisabled = mutableListOf<String>()

        items.forEach { (drugId, quantity) ->
            val drug = drugById[drugId]
            when {
                drug == null || drug.disabled -> {
                    skippedDisabled.add(drug?.name ?: "未知药品")
                }
                presentIds.contains(drugId) -> {
                    skippedPresent.add(drug.name)
                }
                else -> {
                    presentIds.add(drugId)
                    toAdd.add(drug to quantity)
                }
            }
        }

        if (toAdd.isEmpty()) {
            val parts = mutableListOf<String>()
            if (skippedPresent.isNotEmpty()) parts.add("已在记录中：${skippedPresent.joinToString("、")}")
            if (skippedDisabled.isNotEmpty()) parts.add("已停用：${skippedDisabled.joinToString("、")}")
            val msg = if (parts.isEmpty()) {
                "快捷组合『$comboName』没有可带入的药品"
            } else {
                "快捷组合『$comboName』未添加药品（${parts.joinToString("；")}）"
            }
            return ComboApplyOutcome(rows, 0, skippedPresent, skippedDisabled, msg)
        }

        val blankRowIds = rows.filter { isBlank(it) }.map { it.id }
        val additionalRows = (toAdd.size - blankRowIds.size).coerceAtLeast(0)
        if (rows.size + additionalRows > maxRows) {
            return ComboApplyOutcome(
                rows = rows,
                applied = 0,
                skippedPresent = skippedPresent,
                skippedDisabled = skippedDisabled,
                message = "套用后将超过 $maxRows 行上限，请减少组合药品或删除已有行",
                blocked = true,
            )
        }

        val mutableRows = rows.toMutableList()
        var applied = 0
        toAdd.forEachIndexed { index, (drug, quantity) ->
            val qtyText = FieldRules.formatQuantity(quantity)
            if (index < blankRowIds.size) {
                val rowId = blankRowIds[index]
                val idx = mutableRows.indexOfFirst { it.id == rowId }
                if (idx >= 0) {
                    mutableRows[idx] = mutableRows[idx].copy(
                        drugId = drug.id,
                        quantityText = qtyText,
                        state = QuantityState.MANUAL,
                        prompt = null,
                    )
                    applied++
                }
            } else {
                mutableRows.add(
                    DrugRowDraft(
                        id = UUID.randomUUID().toString(),
                        drugId = drug.id,
                        quantityText = qtyText,
                        state = QuantityState.MANUAL,
                        prompt = null,
                    )
                )
                applied++
            }
        }

        val parts = mutableListOf("已套用『$comboName』：添加 $applied 种药")
        val skippedParts = mutableListOf<String>()
        if (skippedPresent.isNotEmpty()) skippedParts.add("已在记录中：${skippedPresent.joinToString("、")}")
        if (skippedDisabled.isNotEmpty()) skippedParts.add("已停用：${skippedDisabled.joinToString("、")}")
        if (skippedParts.isNotEmpty()) parts.add("跳过 ${skippedParts.joinToString("；")}")
        return ComboApplyOutcome(
            rows = mutableRows,
            applied = applied,
            skippedPresent = skippedPresent,
            skippedDisabled = skippedDisabled,
            message = parts.joinToString("；"),
        )
    }
}
