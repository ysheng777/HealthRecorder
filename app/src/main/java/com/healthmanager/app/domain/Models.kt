package com.healthmanager.app.domain

import java.util.UUID

object KeyTypes {
    const val NUMBER = "number"
    const val TEXT = "text"
    const val DATETIME = "datetime"
    const val SINGLE_SELECT = "single_select"
    const val MULTI_SELECT = "multi_select"
    const val DRUG_ITEMS = "drug_items"
    const val EXTENSION = "extension"

    /** 基础类型：数字、文本、日期时间、单选、多选。 */
    val BASE = listOf(NUMBER, TEXT, DATETIME, SINGLE_SELECT, MULTI_SELECT)

    /** 可在基础项目编辑页直接创建的类型（基础 + 内置药品明细）。 */
    val BASE_AND_DRUG = BASE + DRUG_ITEMS

    /** 全部项目类型（含用户扩展类型）。 */
    val ALL = BASE + listOf(DRUG_ITEMS, EXTENSION)

    fun label(type: String): String = when (type) {
        NUMBER -> "数字"
        TEXT -> "文本"
        DATETIME -> "日期时间"
        SINGLE_SELECT -> "单选"
        MULTI_SELECT -> "多选"
        DRUG_ITEMS -> "药品明细"
        EXTENSION -> "扩展"
        else -> type
    }
}

object PresetTypes {
    const val BLOOD_PRESSURE = "blood_pressure"
    const val MEDICATION = "medication"
}

object FormIcons {
    val ALL = listOf("form", "heart", "pill", "drop", "thermo", "activity")

    fun label(id: String): String = when (id) {
        "heart" -> "血压/心电"
        "pill" -> "药物"
        "drop" -> "血糖/水滴"
        "thermo" -> "体温"
        "activity" -> "运动"
        else -> "通用表单"
    }
}

data class DrugItemValue(
    val drugId: String,
    val quantity: Double,
    val drugName: String? = null,
    val unit: String? = null,
)

data class ExtensionRowValue(
    val itemId: String? = null,
    val itemName: String? = null,
    val values: Map<String, FieldValue> = emptyMap(),
)

data class ExtensionRowDraft(
    val id: String = UUID.randomUUID().toString(),
    val itemId: String? = null,
    val itemName: String? = null,
    val numbers: Map<String, String> = emptyMap(),
    val texts: Map<String, String> = emptyMap(),
    val dateTimes: Map<String, String?> = emptyMap(),
    val singles: Map<String, String?> = emptyMap(),
    val multis: Map<String, Set<String>> = emptyMap(),
)

sealed interface FieldValue {
    data class Num(val value: Double) : FieldValue
    data class Text(val value: String) : FieldValue
    data class DateTime(val value: String) : FieldValue
    /** 保存项：optionId 非空、tempLabel 为空；仅本次：optionId 为空、tempLabel 非空。 */
    data class Single(val optionId: String, val tempLabel: String? = null) : FieldValue {
        val isTemp: Boolean get() = !tempLabel.isNullOrEmpty()
    }
    /** 保存项 optionIds 与仅本次 tempLabels 分开保存；展示/导出顺序为保存项按选项顺序在前、临时项按选择顺序在后。 */
    data class Multi(val optionIds: List<String>, val tempLabels: List<String> = emptyList()) : FieldValue {
        val isTemp: Boolean get() = tempLabels.isNotEmpty()
    }
    data class Drugs(val items: List<DrugItemValue>) : FieldValue
    data class Extension(val rows: List<ExtensionRowValue>) : FieldValue
}

enum class QuantityState { EMPTY, AUTO, MANUAL }

data class RowPrompt(
    val message: String,
    val applyDefaultText: String? = null,
    val applyDefaultValue: Double? = null,
)

data class DrugRowDraft(
    val id: String = UUID.randomUUID().toString(),
    val drugId: String? = null,
    val quantityText: String = "",
    val state: QuantityState = QuantityState.EMPTY,
    val prompt: RowPrompt? = null,
)

/**
 * The editable state of one record. Maps are keyed by key ID; the single
 * drug-detail key (if present) is represented by [drugRows].
 */
data class RecordDraft(
    val numbers: Map<String, String> = emptyMap(),
    val texts: Map<String, String> = emptyMap(),
    val dateTimes: Map<String, String?> = emptyMap(),
    val singles: Map<String, String?> = emptyMap(),
    val multis: Map<String, Set<String>> = emptyMap(),
    val drugRows: List<DrugRowDraft> = emptyList(),
    val drugKeyId: String? = null,
    /** 基础单选/多选仅本次值：选择仅本次时写入；与 singles/multis 的保存项互斥。 */
    val singleTemps: Map<String, String> = emptyMap(),
    val multiTemps: Map<String, List<String>> = emptyMap(),
    /** 扩展项目行草稿：项目 ID -> 行列表；空行可保留在草稿中，保存时忽略。 */
    val extensionRows: Map<String, List<ExtensionRowDraft>> = emptyMap(),
    /** 扩展项目本次新增条目草稿（项目 ID -> 临时条目标签，按添加顺序）。 */
    val extensionTempItems: Map<String, List<String>> = emptyMap(),
)

data class ValidationError(
    val targetId: String,
    val message: String,
)

data class ValidationResult(
    val errors: List<ValidationError>,
    val values: Map<String, FieldValue>,
) {
    val isValid: Boolean get() = errors.isEmpty()
}

data class KeyEditDraft(
    val id: String? = null,
    val name: String = "",
    val type: String = KeyTypes.NUMBER,
    val unit: String = "",
    val hint: String = "",
    val required: Boolean = false,
    val multiline: Boolean = false,
    val minText: String = "",
    val maxText: String = "",
    val options: List<OptionDraft> = emptyList(),
    val addMode: String = "save",
)

data class OptionDraft(
    val id: String = UUID.randomUUID().toString(),
    val label: String = "",
    val disabled: Boolean = false,
)

data class DrugEditDraft(
    val id: String? = null,
    val name: String = "",
    val unit: String = "片",
    val defaultQuantityText: String = "",
)

data class ComboItemDraft(
    val id: String = UUID.randomUUID().toString(),
    val drugId: String? = null,
    val quantityText: String = "",
)

data class ComboEditDraft(
    val id: String? = null,
    val name: String = "",
    val items: List<ComboItemDraft> = emptyList(),
)
