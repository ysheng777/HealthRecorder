package com.healthmanager.app.backup

import com.healthmanager.app.domain.ExtensionField
import com.healthmanager.app.domain.ExtensionItem
import com.healthmanager.app.domain.FieldValue
import com.healthmanager.app.domain.KeyTypes

/**
 * 备份/导入过程中的用户可读错误（校验失败、无数据可导出、文件过大等）。
 * [message] 为中文提示，UI 可直接展示；不包含堆栈或英文技术信息。
 */
class BackupException(message: String) : Exception(message)

/** 导出结果：文件名、MIME 类型与完整字节内容。 */
data class ExportFile(
    val fileName: String,
    val mimeType: String,
    val bytes: ByteArray,
)

/**
 * 当前数据统计（用于设置页/导入预览展示当前数据量）。
 *
 * [extensionTypes] 为当前类型库中的用户扩展类型数量（不含内置药品明细）；
 * [extensionProjects] 为当前全部表单中 `type=extension` 的项目数量。
 * 两者带默认值，保持旧调用/旧断言兼容。
 */
data class DataStats(
    val forms: Int,
    val records: Int,
    val reminders: Int,
    val drugs: Int,
    val combos: Int,
    val extensionTypes: Int = 0,
    val extensionProjects: Int = 0,
) {
    /** 与 [ImportPreview.extensionTypeCount] 命名对齐的别名。 */
    val extensionTypeCount: Int get() = extensionTypes

    /** 与 [ImportPreview.extensionProjectCount] 命名对齐的别名。 */
    val extensionProjectCount: Int get() = extensionProjects
}

/**
 * 导入预览信息（[BackupManager.parseImport] 返回，[ImportSession.preview]）。
 *
 * - [scope]：`all`（完整备份）或 `form`（单表单备份）；[includesData] 是否包含记录；
 * - [exportedAt]/[appVersion]：备份中记录的导出时间（原始 ISO 8601 字符串）与应用版本；
 * - 计数均为备份内的数量；[singleFormOriginalName]/[singleFormFinalName] 仅单表单导入时非空：
 *   前者为备份中的原名称，后者为按本机现有表单重名算法计算出的最终名称；
 * - [singleFormPresetCleared]：单表单导入时是否因本机已存在相同 `presetType` 而将预置类型置空；
 * - [extensionTypeCount]：备份中的扩展类型数量（仅完整 v2 备份；v1 备份与单表单备份恒为 0）；
 * - [extensionProjectCount]：备份中 `type=extension` 的项目数量（含单表单；v1 备份恒为 0）；
 * - [backupFormatVersion]：备份格式版本（1 或 2；旧版备份为 1）；
 * - [warnings]：中文提示（旧版备份、重命名、预置类型置空、仅结构、扩展类型库不导入、
 *   来源类型未包含、启用提醒需重新调度、空备份将清空数据等）。
 */
data class ImportPreview(
    val scope: String,
    val includesData: Boolean,
    val exportedAt: String,
    val appVersion: String,
    val formCount: Int,
    val recordCount: Int,
    val reminderCount: Int,
    val drugCount: Int,
    val comboCount: Int,
    val singleFormOriginalName: String? = null,
    val singleFormFinalName: String? = null,
    val singleFormPresetCleared: Boolean = false,
    val warnings: List<String> = emptyList(),
    val extensionTypeCount: Int = 0,
    val extensionProjectCount: Int = 0,
    val backupFormatVersion: Int = 2,
) {
    /** 与 [DataStats.extensionTypes] 命名对齐的别名。 */
    val extensionTypes: Int get() = extensionTypeCount

    /** 与 [DataStats.extensionProjects] 命名对齐的别名。 */
    val extensionProjects: Int get() = extensionProjectCount
}

/**
 * 一次已通过校验的导入会话：持有预览与解析后的备份数据。
 * 由 [BackupManager.parseImport] 创建，传给 [BackupManager.commitImport] 执行写入。
 */
class ImportSession internal constructor(
    val preview: ImportPreview,
    internal val parsed: BackupData,
)

/**
 * 导入执行结果。[success]=false 时现有数据已回滚/未改动，[message] 可直接展示。
 * 完整备份成功时 [fullReplace]=true；单表单成功时 [newFormId] 为新表单 ID。
 */
data class ImportResult(
    val success: Boolean,
    val message: String,
    val newFormId: String? = null,
    val fullReplace: Boolean = false,
)

// ---------------------------------------------------------------------------
// 内部备份数据模型（v2 契约见 PRD 11 / 附录 B、C；v1 备份映射后复用同一模型）
// ---------------------------------------------------------------------------

/**
 * 解析后的备份数据。
 *
 * - [formatVersion]：来源备份格式版本（1 或 2）；v1 备份经校验器映射后同样落入本模型
 *   （`keys`→`keys` 内部沿用、`timeKeyId`→`timeKeyId` 内部沿用，`addMode=save`，`extensionTypes=[]`）；
 * - [extensionTypes]：仅完整 v2 备份使用；单表单 v2 与 v1 备份为空列表。
 */
internal data class BackupData(
    val scope: String,
    val includesData: Boolean,
    val exportedAt: String,
    val appVersion: String,
    val forms: List<BackupForm>,
    val records: List<BackupRecord>,
    val reminders: List<BackupReminder>,
    val extensionTypes: List<BackupExtensionType> = emptyList(),
    val formatVersion: Int = 2,
)

internal data class BackupForm(
    val id: String,
    val name: String,
    val icon: String,
    val presetType: String?,
    val timeKeyId: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val keys: List<BackupKey>,
    val drugs: List<BackupDrug>,
    val combos: List<BackupCombo>,
) {
    val drugKey: BackupKey? get() = keys.firstOrNull { it.type == KeyTypes.DRUG_ITEMS }
    val drugKeyCount: Int get() = keys.count { it.type == KeyTypes.DRUG_ITEMS }

    /** 扩展项目（`type=extension`）数量。 */
    val extensionKeyCount: Int get() = keys.count { it.type == KeyTypes.EXTENSION }
}

/**
 * 项目（v1 的 key；内部模型沿用 `keys`/`timeKeyId` 命名以复用 v1 校验与映射逻辑）。
 *
 * - [addMode]：仅基础单选/多选项目有值（`save`/`temp`/`forbid`；v1 导入固定 `save`）；
 *   其他类型为 null；
 * - [extension]：仅扩展项目非空（快照 + 项目字典条目 + addMode）。
 */
internal data class BackupKey(
    val id: String,
    val name: String,
    val type: String,
    val required: Boolean,
    val unit: String?,
    val hint: String?,
    val multiline: Boolean,
    val min: Double?,
    val max: Double?,
    val options: List<BackupOption>,
    val addMode: String? = null,
    val extension: BackupExtension? = null,
)

internal data class BackupOption(
    val id: String,
    val label: String,
    val disabled: Boolean,
)

internal data class BackupDrug(
    val id: String,
    val name: String,
    val unit: String,
    val defaultQuantity: Double?,
    val disabled: Boolean,
)

internal data class BackupCombo(
    val id: String,
    val name: String,
    val items: List<BackupComboItem>,
)

internal data class BackupComboItem(
    val drugId: String,
    val quantity: Double,
)

internal data class BackupRecord(
    val id: String,
    val formId: String,
    val createdAt: Long,
    val updatedAt: Long,
    val values: Map<String, FieldValue>,
)

internal data class BackupReminder(
    val id: String,
    val name: String,
    val formId: String?,
    val times: List<String>,
    val weekdays: List<Int>,
    val enabled: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
)

/**
 * 扩展类型库对象（`extensionTypes[]`，PRD 11.3）。不含项目字典条目与 addMode。
 */
internal data class BackupExtensionType(
    val id: String,
    val name: String,
    val version: Int,
    val variableRows: Boolean,
    val fields: List<ExtensionField>,
    val createdAt: Long,
    val updatedAt: Long,
)

/**
 * 扩展项目快照对象（`project.extension`，PRD 11.5.3）。
 *
 * 复用领域层的 [ExtensionField] / [ExtensionItem]；[addMode] 仅在有字典字段时非空
 * （无字典字段时为 null，且 items 必须为空）。
 */
internal data class BackupExtension(
    val typeId: String,
    val typeName: String,
    val typeVersion: Int,
    val variableRows: Boolean,
    val fields: List<ExtensionField>,
    val items: List<ExtensionItem> = emptyList(),
    val addMode: String? = null,
) {
    val dictionaryField: ExtensionField? get() = fields.firstOrNull { it.kind == com.healthmanager.app.domain.ExtensionKinds.DICTIONARY }
    val hasDictionary: Boolean get() = dictionaryField != null
}
