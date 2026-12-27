package com.healthmanager.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface FormDao {
    @Query("SELECT * FROM forms ORDER BY position ASC, created_at ASC")
    fun observeAll(): Flow<List<FormEntity>>

    @Query("SELECT * FROM forms ORDER BY position ASC, created_at ASC")
    suspend fun getAll(): List<FormEntity>

    @Query("SELECT * FROM forms WHERE id = :id")
    suspend fun getById(id: String): FormEntity?

    @Query("SELECT * FROM forms WHERE id = :id")
    fun observeById(id: String): Flow<FormEntity?>

    @Query("SELECT COALESCE(MAX(position), -1) FROM forms")
    suspend fun maxPosition(): Int

    @Query("SELECT COUNT(*) FROM forms")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(form: FormEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(forms: List<FormEntity>)

    @Update
    suspend fun update(form: FormEntity)

    @Query("DELETE FROM forms WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM forms")
    suspend fun deleteAll()
}

@Dao
interface KeyDao {
    @Query("SELECT * FROM form_projects WHERE form_id = :formId ORDER BY position ASC, created_at ASC")
    fun observeByForm(formId: String): Flow<List<KeyEntity>>

    @Query("SELECT * FROM form_projects WHERE form_id = :formId ORDER BY position ASC, created_at ASC")
    suspend fun getByForm(formId: String): List<KeyEntity>

    @Query("SELECT * FROM form_projects ORDER BY position ASC, created_at ASC")
    suspend fun getAll(): List<KeyEntity>

    @Query("SELECT * FROM form_projects WHERE id = :id")
    suspend fun getById(id: String): KeyEntity?

    @Query("SELECT * FROM form_projects WHERE id = :id")
    fun observeById(id: String): Flow<KeyEntity?>

    @Query("SELECT COALESCE(MAX(position), -1) FROM form_projects WHERE form_id = :formId")
    suspend fun maxPosition(formId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(key: KeyEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(keys: List<KeyEntity>)

    @Update
    suspend fun update(key: KeyEntity)

    @Update
    suspend fun updateAll(keys: List<KeyEntity>)

    @Query("DELETE FROM form_projects WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM form_projects WHERE form_id = :formId")
    suspend fun deleteByForm(formId: String)
}

@Dao
interface OptionDao {
    @Query(
        "SELECT o.* FROM project_options o INNER JOIN form_projects p ON o.project_id = p.id " +
            "WHERE p.form_id = :formId ORDER BY o.position ASC"
    )
    fun observeByForm(formId: String): Flow<List<OptionEntity>>

    @Query(
        "SELECT o.* FROM project_options o INNER JOIN form_projects p ON o.project_id = p.id " +
            "WHERE p.form_id = :formId ORDER BY o.position ASC"
    )
    suspend fun getByForm(formId: String): List<OptionEntity>

    @Query("SELECT * FROM project_options WHERE project_id = :keyId ORDER BY position ASC")
    suspend fun getByKey(keyId: String): List<OptionEntity>

    @Query("SELECT * FROM project_options WHERE project_id = :keyId ORDER BY position ASC")
    fun observeByKey(keyId: String): Flow<List<OptionEntity>>

    @Query("SELECT * FROM project_options ORDER BY position ASC")
    suspend fun getAll(): List<OptionEntity>

    @Query("SELECT COALESCE(MAX(position), -1) FROM project_options WHERE project_id = :keyId")
    suspend fun maxPosition(keyId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(option: OptionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(options: List<OptionEntity>)

    @Update
    suspend fun update(option: OptionEntity)

    @Query("DELETE FROM project_options WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM project_options WHERE project_id = :keyId")
    suspend fun deleteByKey(keyId: String)
}

@Dao
interface DrugDao {
    @Query("SELECT * FROM drugs WHERE formId = :formId ORDER BY position ASC")
    fun observeByForm(formId: String): Flow<List<DrugEntity>>

    @Query("SELECT * FROM drugs WHERE formId = :formId ORDER BY position ASC")
    suspend fun getByForm(formId: String): List<DrugEntity>

    @Query("SELECT * FROM drugs ORDER BY position ASC")
    suspend fun getAll(): List<DrugEntity>

    @Query("SELECT * FROM drugs WHERE id = :id")
    suspend fun getById(id: String): DrugEntity?

    @Query("SELECT COALESCE(MAX(position), -1) FROM drugs WHERE formId = :formId")
    suspend fun maxPosition(formId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(drug: DrugEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(drugs: List<DrugEntity>)

    @Update
    suspend fun update(drug: DrugEntity)

    @Query("DELETE FROM drugs WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM drugs WHERE formId = :formId")
    suspend fun deleteByForm(formId: String)
}

@Dao
interface ComboDao {
    @Query("SELECT * FROM drug_combos WHERE formId = :formId ORDER BY position ASC")
    fun observeByForm(formId: String): Flow<List<DrugComboEntity>>

    @Query("SELECT * FROM drug_combos WHERE formId = :formId ORDER BY position ASC")
    suspend fun getByForm(formId: String): List<DrugComboEntity>

    @Query("SELECT * FROM drug_combos ORDER BY position ASC")
    suspend fun getAll(): List<DrugComboEntity>

    @Query("SELECT * FROM drug_combos WHERE id = :id")
    suspend fun getById(id: String): DrugComboEntity?

    @Query(
        "SELECT i.* FROM drug_combo_items i INNER JOIN drug_combos c ON i.comboId = c.id " +
            "WHERE c.formId = :formId ORDER BY c.position ASC, i.position ASC"
    )
    fun observeItemsByForm(formId: String): Flow<List<DrugComboItemEntity>>

    @Query(
        "SELECT i.* FROM drug_combo_items i INNER JOIN drug_combos c ON i.comboId = c.id " +
            "WHERE c.formId = :formId ORDER BY c.position ASC, i.position ASC"
    )
    suspend fun getItemsByForm(formId: String): List<DrugComboItemEntity>

    @Query("SELECT * FROM drug_combo_items WHERE comboId = :comboId ORDER BY position ASC")
    suspend fun getItemsByCombo(comboId: String): List<DrugComboItemEntity>

    @Query("SELECT * FROM drug_combo_items ORDER BY position ASC")
    suspend fun getAllItems(): List<DrugComboItemEntity>

    @Query("SELECT COALESCE(MAX(position), -1) FROM drug_combos WHERE formId = :formId")
    suspend fun maxPosition(formId: String): Int

    @Query("SELECT COALESCE(MAX(position), -1) FROM drug_combo_items WHERE comboId = :comboId")
    suspend fun maxItemPosition(comboId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(combo: DrugComboEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(combos: List<DrugComboEntity>)

    @Update
    suspend fun update(combo: DrugComboEntity)

    @Query("DELETE FROM drug_combos WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM drug_combos WHERE formId = :formId")
    suspend fun deleteByForm(formId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertItem(item: DrugComboItemEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertItems(items: List<DrugComboItemEntity>)

    @Query("DELETE FROM drug_combo_items WHERE comboId = :comboId")
    suspend fun deleteItemsByCombo(comboId: String)

    @Query("DELETE FROM drug_combo_items WHERE id = :id")
    suspend fun deleteItemById(id: String)
}

@Dao
interface RecordDao {
    @Query("SELECT * FROM records WHERE formId = :formId")
    fun observeByForm(formId: String): Flow<List<RecordEntity>>

    @Query("SELECT * FROM records WHERE formId = :formId")
    suspend fun getByForm(formId: String): List<RecordEntity>

    @Query("SELECT * FROM records ORDER BY createdAt ASC")
    suspend fun getAll(): List<RecordEntity>

    @Query("SELECT * FROM records WHERE id = :id")
    suspend fun getById(id: String): RecordEntity?

    @Query("SELECT * FROM records WHERE id = :id")
    fun observeById(id: String): Flow<RecordEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(record: RecordEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(records: List<RecordEntity>)

    @Update
    suspend fun update(record: RecordEntity)

    @Query("DELETE FROM records WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM records WHERE formId = :formId")
    suspend fun deleteByForm(formId: String)

    @Query("DELETE FROM records")
    suspend fun deleteAll()
}

@Dao
interface ReminderDao {
    @Query("SELECT * FROM reminders ORDER BY createdAt ASC")
    fun observeAll(): Flow<List<ReminderEntity>>

    @Query("SELECT * FROM reminders ORDER BY createdAt ASC")
    suspend fun getAll(): List<ReminderEntity>

    @Query("SELECT * FROM reminders WHERE id = :id")
    suspend fun getById(id: String): ReminderEntity?

    @Query("SELECT * FROM reminders WHERE id = :id")
    fun observeById(id: String): Flow<ReminderEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(reminder: ReminderEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(reminders: List<ReminderEntity>)

    @Update
    suspend fun update(reminder: ReminderEntity)

    @Query("UPDATE reminders SET formId = NULL WHERE formId = :formId")
    suspend fun clearFormReference(formId: String)

    @Query("DELETE FROM reminders WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM reminders")
    suspend fun deleteAll()
}

@Dao
interface ProjectItemDao {
    @Query(
        "SELECT i.* FROM project_items i INNER JOIN form_projects p ON i.project_id = p.id " +
            "WHERE p.form_id = :formId ORDER BY p.position ASC, i.position ASC"
    )
    fun observeByForm(formId: String): Flow<List<ProjectItemEntity>>

    @Query(
        "SELECT i.* FROM project_items i INNER JOIN form_projects p ON i.project_id = p.id " +
            "WHERE p.form_id = :formId ORDER BY p.position ASC, i.position ASC"
    )
    suspend fun getByForm(formId: String): List<ProjectItemEntity>

    @Query("SELECT * FROM project_items WHERE project_id = :projectId ORDER BY position ASC")
    suspend fun getByProject(projectId: String): List<ProjectItemEntity>

    @Query("SELECT * FROM project_items WHERE project_id = :projectId ORDER BY position ASC")
    fun observeByProject(projectId: String): Flow<List<ProjectItemEntity>>

    @Query("SELECT * FROM project_items ORDER BY project_id ASC, position ASC")
    suspend fun getAll(): List<ProjectItemEntity>

    @Query("SELECT COALESCE(MAX(position), -1) FROM project_items WHERE project_id = :projectId")
    suspend fun maxPosition(projectId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: ProjectItemEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<ProjectItemEntity>)

    @Update
    suspend fun update(item: ProjectItemEntity)

    @Query("DELETE FROM project_items WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM project_items WHERE project_id = :projectId")
    suspend fun deleteByProject(projectId: String)
}

@Dao
interface ExtensionTypeDao {
    @Query("SELECT * FROM extension_types ORDER BY created_at ASC, id ASC")
    fun observeAll(): Flow<List<ExtensionTypeEntity>>

    @Query("SELECT * FROM extension_types ORDER BY created_at ASC, id ASC")
    suspend fun getAll(): List<ExtensionTypeEntity>

    @Query("SELECT * FROM extension_types WHERE id = :id")
    suspend fun getById(id: String): ExtensionTypeEntity?

    @Query("SELECT * FROM extension_types WHERE id = :id")
    fun observeById(id: String): Flow<ExtensionTypeEntity?>

    @Query("SELECT COUNT(*) FROM extension_types")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(type: ExtensionTypeEntity)

    @Update
    suspend fun update(type: ExtensionTypeEntity)

    @Query("DELETE FROM extension_types WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM extension_types")
    suspend fun deleteAll()
}
