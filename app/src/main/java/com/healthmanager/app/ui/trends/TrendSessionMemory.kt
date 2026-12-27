package com.healthmanager.app.ui.trends

import com.healthmanager.app.data.db.FormEntity
import com.healthmanager.app.domain.TrendCalculator
import com.healthmanager.app.domain.TrendCalculator.TrendScope
import com.healthmanager.app.domain.TrendRange

/**
 * Pure session-memory rules for the Trends tab (PRD 5.5.1 memory matrix, T01/T05).
 *
 * The session store remembers only *user choices* (current form, time range, and per-form
 * chart type / numeric metrics / distribution dimension). Defaults are never stored: when a
 * memory entry is missing or invalid, the corresponding default rule in [TrendCalculator]
 * applies dynamically. On every data change this function:
 *
 *  - picks the remembered form while it exists and falls back to the default form rule when
 *    the remembered form was deleted (or on first entry when nothing is remembered);
 *  - drops form-scoped memories of deleted forms;
 *  - drops a remembered chart type / metric selection / dimension that is no longer valid
 *    (deleted project, changed type, removed options / dictionary / drug dictionary, mixed
 *    units, >2 metrics), so an invalid choice never resurfaces after projects/options are
 *    re-created; an explicit empty metric selection (the user cleared every metric) is a
 *    valid choice and is kept (PRD v1.2.1);
 *  - validity is checked against the "全部" range, the superset of every selectable range:
 *    a dimension that only exists because of 仅本次 values in some history stays remembered
 *    while the user temporarily switches to a narrower range with no temp values, and
 *    [TrendCalculator.resolveChartType] / [TrendCalculator.resolveDimensionKeyId] apply the
 *    range-specific fallback while keeping the memory (PRD 9.4.1 "范围变化时回退");
 *  - keeps the time range, and clears all form-scoped memories (but keeps the range) when
 *    there are no forms at all.
 */
internal object TrendSessionMemory {

    fun normalize(
        current: TrendSelection,
        forms: List<FormEntity>,
        recordCounts: Map<String, Int>,
        scopeFor: (FormEntity) -> TrendScope,
    ): TrendSelection {
        if (forms.isEmpty()) {
            val nothingToClear = current.formId == null &&
                current.chartByForm.isEmpty() &&
                current.numericByForm.isEmpty() &&
                current.dimensionByForm.isEmpty()
            return if (nothingToClear) current else TrendSelection(range = current.range)
        }

        val validFormIds = forms.map { it.id }.toSet()
        var next = current.copy(
            chartByForm = current.chartByForm.filterKeys { it in validFormIds },
            numericByForm = current.numericByForm.filterKeys { it in validFormIds },
            dimensionByForm = current.dimensionByForm.filterKeys { it in validFormIds },
        )

        val form = TrendCalculator.resolveForm(forms, recordCounts, next.formId) ?: return next
        next = next.copy(formId = form.id)

        // Validate the memories of every form that still has any (not just the selected one):
        // an invalid choice must not resurface later when that form is selected again.
        forms.forEach { candidate ->
            val rememberedChart = next.chartByForm[candidate.id]
            val rememberedNumeric = next.numericByForm[candidate.id]
            val rememberedDimension = next.dimensionByForm[candidate.id]
            if (rememberedChart == null && rememberedNumeric == null && rememberedDimension == null) {
                return@forEach
            }
            val scope = scopeFor(candidate)
            if (rememberedChart != null && rememberedChart !in TrendCalculator.availableChartTypes(scope, TrendRange.ALL)) {
                next = next.copy(chartByForm = next.chartByForm - candidate.id)
            }
            if (rememberedNumeric != null &&
                TrendCalculator.resolveNumericKeyIds(rememberedNumeric, candidate, scope) != rememberedNumeric
            ) {
                next = next.copy(numericByForm = next.numericByForm - candidate.id)
            }
            if (rememberedDimension != null &&
                TrendCalculator.availableDistributionKeys(scope, TrendRange.ALL).none { it.id == rememberedDimension }
            ) {
                next = next.copy(dimensionByForm = next.dimensionByForm - candidate.id)
            }
        }

        return next
    }
}
