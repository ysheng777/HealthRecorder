package com.healthmanager.app.backup

import androidx.room.withTransaction
import com.healthmanager.app.data.db.AppDatabase
import com.healthmanager.app.data.db.DrugComboEntity
import com.healthmanager.app.data.db.DrugComboItemEntity
import com.healthmanager.app.data.db.DrugEntity
import com.healthmanager.app.data.db.ExtensionTypeEntity
import com.healthmanager.app.data.db.FormEntity
import com.healthmanager.app.data.db.KeyEntity
import com.healthmanager.app.data.db.OptionEntity
import com.healthmanager.app.data.db.ProjectItemEntity
import com.healthmanager.app.data.db.RecordEntity
import com.healthmanager.app.data.db.ReminderEntity

/** 数据库中全部业务实体的只读快照（不保证顺序；由 [SnapshotIndex] 按业务规则排序/分组）。 */
internal data class StoreSnapshot(
    val forms: List<FormEntity> = emptyList(),
    val keys: List<KeyEntity> = emptyList(),
    val options: List<OptionEntity> = emptyList(),
    val projectItems: List<ProjectItemEntity> = emptyList(),
    val extensionTypes: List<ExtensionTypeEntity> = emptyList(),
    val drugs: List<DrugEntity> = emptyList(),
    val combos: List<DrugComboEntity> = emptyList(),
    val comboItems: List<DrugComboItemEntity> = emptyList(),
    val records: List<RecordEntity> = emptyList(),
    val reminders: List<ReminderEntity> = emptyList(),
)

/**
 * 备份模块的持久化抽象：生产实现为 [RoomBackupStore]；单元测试用内存替身实现，
 * 从而无需 Robolectric/Android 即可验证导入导出与事务行为。
 */
internal interface BackupStore {
    /** 在单个数据库事务中执行 [block]；抛异常时回滚。 */
    suspend fun <T> transaction(block: suspend () -> T): T

    /** 读取全部表。 */
    suspend fun snapshot(): StoreSnapshot

    /** 仅读取全部表单（用于导入预览/单表单导入计算重名与追加位置，避免加载全部记录）。 */
    suspend fun allForms(): List<FormEntity>

    /** 清空全部业务数据（提醒、记录、表单、扩展类型库；子表由外键级联或显式删除清理）。 */
    suspend fun clearForRestore()

    /** 按外键安全顺序写入快照中的全部实体（空列表跳过）。 */
    suspend fun insertAll(snapshot: StoreSnapshot)
}

internal class RoomBackupStore(private val db: AppDatabase) : BackupStore {
    override suspend fun <T> transaction(block: suspend () -> T): T = db.withTransaction { block() }

    override suspend fun snapshot(): StoreSnapshot = StoreSnapshot(
        forms = db.formDao().getAll(),
        keys = db.keyDao().getAll(),
        options = db.optionDao().getAll(),
        projectItems = db.projectItemDao().getAll(),
        extensionTypes = db.extensionTypeDao().getAll(),
        drugs = db.drugDao().getAll(),
        combos = db.comboDao().getAll(),
        comboItems = db.comboDao().getAllItems(),
        records = db.recordDao().getAll(),
        reminders = db.reminderDao().getAll(),
    )

    override suspend fun allForms(): List<FormEntity> = db.formDao().getAll()

    override suspend fun clearForRestore() {
        // 外键顺序：扩展类型（无外键）→ 提醒 → 记录 → 表单。
        // 表单删除级联 form_projects / project_options / project_items / drugs / drug_combos / drug_combo_items / records。
        // 单独删除提醒可避免 ON DELETE SET NULL 留下悬空提醒。
        db.extensionTypeDao().deleteAll()
        db.reminderDao().deleteAll()
        db.recordDao().deleteAll()
        db.formDao().deleteAll()
    }

    override suspend fun insertAll(snapshot: StoreSnapshot) {
        val formDao = db.formDao()
        val keyDao = db.keyDao()
        val optionDao = db.optionDao()
        val projectItemDao = db.projectItemDao()
        val extensionTypeDao = db.extensionTypeDao()
        val drugDao = db.drugDao()
        val comboDao = db.comboDao()
        val recordDao = db.recordDao()
        val reminderDao = db.reminderDao()

        // 外键顺序：扩展类型 → 表单 → 项目 → 选项 → 项目字典条目 → 药品 → 组合 → 组合项 → 记录 → 提醒。
        if (snapshot.extensionTypes.isNotEmpty()) {
            snapshot.extensionTypes.forEach { extensionTypeDao.insert(it) }
        }
        if (snapshot.forms.isNotEmpty()) formDao.insertAll(snapshot.forms)
        if (snapshot.keys.isNotEmpty()) keyDao.insertAll(snapshot.keys)
        if (snapshot.options.isNotEmpty()) optionDao.insertAll(snapshot.options)
        if (snapshot.projectItems.isNotEmpty()) projectItemDao.insertAll(snapshot.projectItems)
        if (snapshot.drugs.isNotEmpty()) drugDao.insertAll(snapshot.drugs)
        if (snapshot.combos.isNotEmpty()) comboDao.insertAll(snapshot.combos)
        if (snapshot.comboItems.isNotEmpty()) comboDao.insertItems(snapshot.comboItems)
        if (snapshot.records.isNotEmpty()) recordDao.insertAll(snapshot.records)
        if (snapshot.reminders.isNotEmpty()) reminderDao.insertAll(snapshot.reminders)
    }
}
