package com.healthmanager.app.ui.drugs

import com.healthmanager.app.data.db.DrugEntity
import com.healthmanager.app.domain.FieldRules
import com.healthmanager.app.domain.Naming

internal const val MAX_DRUGS = 200
internal const val MAX_COMBOS = 20
internal const val MAX_COMBO_ITEMS = 30
internal const val MAX_NAME_LENGTH = 20
internal const val MAX_UNIT_LENGTH = 16

/**
 * Local field-level validation for the drug dictionary and quick-combo dialogs.
 *
 * The repository re-validates everything before writing; validating here as well
 * lets the dialogs point at the exact field/row that needs fixing and keeps the
 * wording aligned with PRD 7.6.
 */
internal object DrugValidation {
    private val quantityRegex = Regex("""^\d+(\.\d{1,2})?$""")

    /**
     * Drug names are unique per form including disabled drugs. When the clashing
     * drug is disabled, point the user at restoring it (PRD 7.6:
     * "该药品已停用，请恢复") instead of only saying the name is taken.
     */
    fun validateDrugName(raw: String, existingDrugs: List<DrugEntity>): String? {
        validateNameBasics(raw, requiredMessage = "请输入药品名称", label = "药品名称")?.let { return it }
        val name = raw.trim()
        val duplicate = existingDrugs.firstOrNull { it.name.trim().lowercase() == name.lowercase() }
            ?: return null
        return if (duplicate.disabled) "该药品已停用，请恢复" else "已有同名药品"
    }

    fun validateDrugUnit(raw: String): String? {
        val unit = raw.trim()
        if (unit.isEmpty()) return "请输入单位（如片、粒、ml）"
        if (unit.length > MAX_UNIT_LENGTH) return "单位最多 $MAX_UNIT_LENGTH 个字符"
        if (Naming.hasControlChars(raw) || raw.contains('\n') || raw.contains('\r')) {
            return "单位不能包含换行或控制字符"
        }
        return null
    }

    /** Blank means "no default quantity" and is valid. */
    fun validateDefaultQuantity(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        return validateQuantity(text, label = "默认数量")
    }

    fun validateComboName(raw: String, existingNames: List<String>): String? {
        validateNameBasics(raw, requiredMessage = "请输入组合名称", label = "组合名称")?.let { return it }
        val name = raw.trim()
        if (existingNames.any { it.trim().lowercase() == name.lowercase() }) return "已有同名快捷组合"
        return null
    }

    /** A combo row quantity is required; the caller only passes rows with a selected drug. */
    fun validateComboQuantity(raw: String): String? {
        val text = raw.trim()
        if (text.isEmpty()) return "请填写「数量」"
        return validateQuantity(text, label = "数量")
    }

    /** Parses a validated quantity/default quantity; returns null for blank/invalid input. */
    fun parseQuantity(raw: String): Double? = FieldRules.parseQuantity(raw)

    private fun validateQuantity(text: String, label: String): String? {
        if (!quantityRegex.matches(text)) return "请输入数字（最多 2 位小数）"
        val value = text.toDoubleOrNull()
        if (value == null || !value.isFinite()) return "请输入数字（最多 2 位小数）"
        if (value < 0.01 || value > 9999.0) return "${label}需在 0.01–9999 之间"
        return null
    }

    private fun validateNameBasics(
        raw: String,
        requiredMessage: String,
        label: String,
    ): String? {
        val name = raw.trim()
        if (name.isEmpty()) return requiredMessage
        if (name.length > MAX_NAME_LENGTH) return "${label}最多 $MAX_NAME_LENGTH 个字符"
        if (Naming.hasControlChars(raw) || raw.contains('\n') || raw.contains('\r')) {
            return "${label}不能包含换行或控制字符"
        }
        return null
    }
}
