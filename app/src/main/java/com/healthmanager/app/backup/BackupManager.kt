package com.healthmanager.app.backup

import com.healthmanager.app.data.db.AppDatabase
import com.healthmanager.app.data.db.FormEntity
import com.healthmanager.app.domain.ExcelWriter
import com.healthmanager.app.domain.KeyTypes
import com.healthmanager.app.domain.Naming
import com.healthmanager.app.domain.TimeUtils
import com.healthmanager.app.domain.WorkbookSpec
import kotlinx.coroutines.CancellationException

/**
 * 备份/导出模块对外入口（PRD 5.7、附录 B/C/F）。
 *
 * 职责：
 * - [stats]：当前数据统计；
 * - [exportAllJson] / [exportFormJson]：JSON 备份（complete / 单表单含记录 / 单表单仅结构），UTF-8 无 BOM、紧凑格式，
 *   单文件不超过 50 MB；
 * - [exportFormExcel] / [exportAllExcel]：Excel 数据导出（普通表单 1 表；含药品明细键的表单主表 + 明细表）；
 * - [parseImport]：读取并校验 JSON 备份，返回带预览的 [ImportSession]（校验失败抛 [BackupException]，不改动数据）；
 * - [commitImport]：在单个数据库事务中执行完整覆盖或单表单导入；失败回滚并返回 `success=false`。
 *
 * 不处理 SAF/文件选择器/文件名选择、不负责提醒重新调度（导入成功后由调用方按需重排提醒）。
 * 导出文件命名：`健康管理_{表单名}_数据_{yyyyMMdd_HHmm}.xlsx`、
 * `健康管理_全部表单数据_{yyyyMMdd_HHmm}.xlsx`、
 * `健康管理_{表单名}_备份|结构_{yyyyMMdd_HHmm}.json`、`健康管理_全部备份_{yyyyMMdd_HHmm}.json`；
 * 表单名经 [Naming.sanitizeFileName] 清洗，时间戳为本地时间。
 *
 * @param db Room 数据库（生产环境由 HealthApp 提供）。
 * @param appVersion 写入 JSON `appVersion` 的应用版本。
 */
class BackupManager private constructor(
    private val store: BackupStore,
    private val appVersion: String,
    private val clock: () -> Long,
) {
    constructor(db: AppDatabase, appVersion: String = "1.1.0") : this(
        store = RoomBackupStore(db),
        appVersion = appVersion,
        clock = { TimeUtils.nowMs() },
    )

    internal companion object {
        /** 测试用：注入内存 Store 与可控时钟，避免依赖 Room/Robolectric。 */
        fun forStore(
            store: BackupStore,
            appVersion: String = "1.1.0",
            clock: () -> Long = { TimeUtils.nowMs() },
        ): BackupManager = BackupManager(store, appVersion, clock)
    }

    // ------------------------------------------------------------------ stats

    /** 当前数据统计：表单、记录、提醒、药品、快捷组合、扩展类型、扩展项目数量。 */
    suspend fun stats(): DataStats {
        val snapshot = store.snapshot()
        return DataStats(
            forms = snapshot.forms.size,
            records = snapshot.records.size,
            reminders = snapshot.reminders.size,
            drugs = snapshot.drugs.size,
            combos = snapshot.combos.size,
            extensionTypes = snapshot.extensionTypes.size,
            extensionProjects = snapshot.keys.count { it.type == KeyTypes.EXTENSION },
        )
    }

    // ------------------------------------------------------------------ JSON exports

    /**
     * 全部备份 JSON：`scope=all`、`includesData=true`，包含全部表单（加入顺序）、全部记录、全部提醒。
     * 文件超过 50 MB 时抛 [BackupException]；不生成任何文件。
     */
    suspend fun exportAllJson(): ExportFile {
        val index = SnapshotIndex(store.snapshot())
        val now = clock()
        val data = BackupMapper.buildAllBackup(index, exportedAt = isoMillisAt(now), appVersion = appVersion)
        val bytes = encodeBackupOrThrow(data)
        return ExportFile(
            fileName = "健康管理_全部备份_${fileStampAt(now)}.json",
            mimeType = MIME_JSON,
            bytes = bytes,
        )
    }

    /**
     * 单表单 JSON。
     *
     * @param includeRecords `true`：表单结构 + 全部记录（`includesData=true`，文件名 `_备份_`）；
     *   `false`：仅表单结构（`includesData=false`、`records=[]`，文件名 `_结构_`）。
     *   不含提醒（`reminders=[]`）。
     * @throws BackupException 表单不存在、导出超过 50 MB。
     */
    suspend fun exportFormJson(formId: String, includeRecords: Boolean): ExportFile {
        val index = SnapshotIndex(store.snapshot())
        val form = index.forms.firstOrNull { it.id == formId } ?: throw BackupException(ERR_FORM_NOT_FOUND)
        val now = clock()
        val data = BackupMapper.buildFormBackup(
            index = index,
            form = form,
            includeRecords = includeRecords,
            exportedAt = isoMillisAt(now),
            appVersion = appVersion,
        )
        val bytes = encodeBackupOrThrow(data)
        val safeName = Naming.sanitizeFileName(form.name)
        val kind = if (includeRecords) "备份" else "结构"
        return ExportFile(
            fileName = "健康管理_${safeName}_${kind}_${fileStampAt(now)}.json",
            mimeType = MIME_JSON,
            bytes = bytes,
        )
    }

    // ------------------------------------------------------------------ Excel exports

    /**
     * 单表单 Excel 数据导出。无记录时抛 [BackupException]（提示可导出 JSON 表单结构）；
     * 含药品明细键的表单输出 2 张工作表（主表在前、`{表单名}_药品明细` 紧随），否则 1 张。
     */
    suspend fun exportFormExcel(formId: String): ExportFile {
        val index = SnapshotIndex(store.snapshot())
        val form = index.forms.firstOrNull { it.id == formId } ?: throw BackupException(ERR_FORM_NOT_FOUND)
        if (index.records(form.id).isEmpty()) throw BackupException(ERR_NO_RECORD_SINGLE)
        val now = clock()
        val sheets = BackupExcel.buildSheets(index, listOf(form))
        val bytes = ExcelWriter.write(WorkbookSpec(sheets))
        return ExportFile(
            fileName = "健康管理_${Naming.sanitizeFileName(form.name)}_数据_${fileStampAt(now)}.xlsx",
            mimeType = MIME_XLSX,
            bytes = bytes,
        )
    }

    /**
     * 全部表单 Excel 数据导出：按表单加入顺序为「至少有一条记录」的表单输出工作表；
     * 含药品明细键的表单 2 张（主表 + 明细表），其余 1 张；无记录的表单跳过。
     * 所有表单均无记录时抛 [BackupException]，不生成空工作簿。
     */
    suspend fun exportAllExcel(): ExportFile {
        val index = SnapshotIndex(store.snapshot())
        val formsWithRecords = index.forms.filter { index.records(it.id).isNotEmpty() }
        if (formsWithRecords.isEmpty()) throw BackupException(ERR_NO_RECORD_ALL)
        val now = clock()
        val sheets = BackupExcel.buildSheets(index, formsWithRecords)
        val bytes = ExcelWriter.write(WorkbookSpec(sheets))
        return ExportFile(
            fileName = "健康管理_全部表单数据_${fileStampAt(now)}.xlsx",
            mimeType = MIME_XLSX,
            bytes = bytes,
        )
    }

    // ------------------------------------------------------------------ import

    /**
     * 读取并校验 JSON 备份，生成导入预览。
     *
     * 依次执行：大小上限（50 MB）→ UTF-8/JSON 语法 → format/formatVersion → 顶层必填/类型/范围 →
     * 结构、ID 全局唯一、名称唯一（英文大小写不敏感）、引用完整性、静态配置一致性、记录值静态格式、提醒格式。
     * 不追溯动态规则（当前必填/当前范围/文本上限/未来时间等）。
     *
     * @throws BackupException 任一校验失败（中文错误信息带定位）；不修改现有数据。
     */
    suspend fun parseImport(bytes: ByteArray): ImportSession {
        if (bytes.size.toLong() > MAX_BACKUP_BYTES) throw BackupException(ERR_FILE_TOO_LARGE)
        val parsed = BackupValidator.parseAndValidate(bytes)
        val existingForms = store.allForms()
        val preview = buildPreview(parsed, existingForms)
        return ImportSession(preview = preview, parsed = parsed)
    }

    /**
     * 执行导入（单事务）：
     * - 完整备份：清空当前全部表单/键/选项/药品/组合/组合项/记录/提醒，按 `forms` 数组顺序写回；保留表单、记录与提醒时间戳；
     * - 单表单：生成新 ID 并映射引用、重写记录/组合项中的药品 ID 与记录中的键/选项 ID；表单追加到加入顺序末尾；
     *   名称冲突按 `原名称 2、3…`（截断至 20 字符）重命名；本机已有相同 `presetType` 时置空；保留原时间戳；不改提醒。
     *
     * 写入异常时事务回滚，返回 [ImportResult] `success=false`，现有数据不变。
     */
    suspend fun commitImport(session: ImportSession): ImportResult {
        val data = session.parsed
        return try {
            if (data.scope == SCOPE_ALL) {
                val snapshot = BackupMapper.buildReplaceSnapshot(data)
                store.transaction {
                    store.clearForRestore()
                    store.insertAll(snapshot)
                }
                ImportResult(
                    success = true,
                    message = "已恢复全部备份：${data.forms.size} 个表单、${data.records.size} 条记录、${data.reminders.size} 条提醒",
                    newFormId = null,
                    fullReplace = true,
                )
            } else {
                var newFormId = ""
                var finalName = ""
                store.transaction {
                    val existing = store.allForms()
                    val backupForm = data.forms.single()
                    finalName = Naming.uniqueFormName(backupForm.name, existing.map { it.name }, 20)
                    val clearPreset = backupForm.presetType != null &&
                        existing.any { it.presetType == backupForm.presetType }
                    val position = (existing.maxOfOrNull { it.position } ?: -1) + 1
                    val plan = BackupMapper.buildSingleImport(
                        form = backupForm,
                        records = data.records,
                        finalName = finalName,
                        clearPreset = clearPreset,
                        position = position,
                    )
                    newFormId = plan.formId
                    store.insertAll(plan.snapshot)
                }
                ImportResult(
                    success = true,
                    message = if (data.includesData) {
                        "已导入表单「$finalName」：${data.records.size} 条记录"
                    } else {
                        "已导入表单结构「$finalName」"
                    },
                    newFormId = newFormId,
                    fullReplace = false,
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ImportResult(
                success = false,
                message = "导入失败，现有数据未修改，请重试",
                newFormId = null,
                fullReplace = false,
            )
        }
    }

    // ------------------------------------------------------------------ internals

    private fun encodeBackupOrThrow(data: BackupData): ByteArray {
        val bytes = BackupJson.encode(data).toByteArray(Charsets.UTF_8)
        if (bytes.size.toLong() > MAX_BACKUP_BYTES) throw BackupException(ERR_EXPORT_TOO_LARGE)
        return bytes
    }

    private fun buildPreview(data: BackupData, existingForms: List<FormEntity>): ImportPreview {
        val isForm = data.scope == SCOPE_FORM
        val single = data.forms.singleOrNull()
        val existingNames = existingForms.map { it.name }
        val existingPresets = existingForms.mapNotNull { it.presetType }.toSet()

        val finalName: String? = if (isForm && single != null) {
            Naming.uniqueFormName(single.name, existingNames, 20)
        } else {
            null
        }
        val presetCleared: Boolean = if (isForm && single?.presetType != null) {
            single.presetType in existingPresets
        } else {
            false
        }

        val isV1 = data.formatVersion == 1
        val extensionProjectCount = data.forms.sumOf { it.extensionKeyCount }
        val warnings = ArrayList<String>()
        // 旧版备份（formatVersion=1）：映射说明 + 9–16 字符单位的旧版兼容说明。
        if (isV1) {
            warnings.add(
                "旧版备份（formatVersion 1）：导入后将映射为当前格式；单选/多选项目的记录时新增统一为保存到表单；备份不含扩展类型库",
            )
            if (hasLongUnit(data)) {
                warnings.add("备份包含 9–16 字符的单位（旧版兼容）：1.0.0 旧版可能无法读取此类备份，1.0.1 可正常读取")
            }
        }

        if (isForm && single != null) {
            if (finalName != null && finalName != single.name) {
                warnings.add("本机已存在同名表单，导入后的表单名称将为「$finalName」")
            }
            if (presetCleared) {
                warnings.add("本机已存在相同预设类型的表单，导入表单将作为自定义表单导入（预设类型置空）")
            }
            if (!isV1) {
                warnings.add("单表单备份不导入扩展类型库；项目快照已包含类型定义；如需在其他表单复用，请在类型库中新建")
            }
            if (extensionProjectCount > 0) {
                warnings.add("包含 $extensionProjectCount 个扩展项目；类型定义随表单快照导入，不写入本机类型库；本机类型库不变")
            }
            if (!data.includesData) {
                warnings.add("该备份仅包含表单结构，不包含记录")
            } else if (data.records.isEmpty()) {
                warnings.add("备份中不包含记录，将创建空表单")
            }
        } else if (data.scope == SCOPE_ALL) {
            if (!isV1) {
                val typeIds = data.extensionTypes.map { it.id }.toSet()
                val missingSourceTypes = data.forms.sumOf { form ->
                    form.keys.count { key ->
                        key.type == KeyTypes.EXTENSION && key.extension?.typeId !in typeIds
                    }
                }
                if (missingSourceTypes > 0) {
                    warnings.add("$missingSourceTypes 个扩展项目的来源类型未包含在备份中，将按快照使用")
                }
            }
            if (data.forms.isEmpty()) {
                warnings.add("备份不包含任何表单，导入后将清空当前全部数据")
            }
            val enabledReminders = data.reminders.count { it.enabled }
            if (enabledReminders > 0) {
                warnings.add("备份包含 $enabledReminders 条启用中的提醒，导入后将按当前通知权限与精确闹钟设置重新调度")
            }
        }

        return ImportPreview(
            scope = data.scope,
            includesData = data.includesData,
            exportedAt = data.exportedAt,
            appVersion = data.appVersion,
            formCount = data.forms.size,
            recordCount = data.records.size,
            reminderCount = data.reminders.size,
            drugCount = data.forms.sumOf { it.drugs.size },
            comboCount = data.forms.sumOf { it.combos.size },
            singleFormOriginalName = if (isForm) single?.name else null,
            singleFormFinalName = finalName,
            singleFormPresetCleared = presetCleared,
            warnings = warnings,
            extensionTypeCount = data.extensionTypes.size,
            extensionProjectCount = extensionProjectCount,
            backupFormatVersion = data.formatVersion,
        )
    }

    /** v1 备份是否包含 9–16 字符单位（数字项目单位或药品单位）；用于旧版兼容提示。 */
    private fun hasLongUnit(data: BackupData): Boolean = data.forms.any { form ->
        form.keys.any { it.type == KeyTypes.NUMBER && (it.unit?.length ?: 0) > 8 } ||
            form.drugs.any { it.unit.length > 8 }
    }
}
