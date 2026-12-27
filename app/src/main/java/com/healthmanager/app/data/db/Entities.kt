package com.healthmanager.app.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "forms")
data class FormEntity(
    @PrimaryKey val id: String,
    val name: String,
    val icon: String,
    @ColumnInfo(name = "preset_type") val presetType: String?,
    @ColumnInfo(name = "time_project_id") val timeKeyId: String?,
    val position: Int,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

@Entity(
    tableName = "form_projects",
    foreignKeys = [
        ForeignKey(
            entity = FormEntity::class,
            parentColumns = ["id"],
            childColumns = ["form_id"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [Index("form_id")],
)
data class KeyEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "form_id") val formId: String,
    val name: String,
    val type: String,
    val unit: String? = null,
    val hint: String? = null,
    val required: Boolean = false,
    val multiline: Boolean = false,
    @ColumnInfo(name = "min_value") val minValue: Double? = null,
    @ColumnInfo(name = "max_value") val maxValue: Double? = null,
    val position: Int = 0,
    @ColumnInfo(name = "created_at") val createdAt: Long = 0,
    @ColumnInfo(name = "updated_at") val updatedAt: Long = 0,
    @ColumnInfo(name = "add_mode") val addMode: String = "save",
    @ColumnInfo(name = "extension_json") val extensionJson: String? = null,
)

@Entity(
    tableName = "project_options",
    foreignKeys = [
        ForeignKey(
            entity = KeyEntity::class,
            parentColumns = ["id"],
            childColumns = ["project_id"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [Index("project_id")],
)
data class OptionEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "project_id") val keyId: String,
    val label: String,
    val disabled: Boolean = false,
    val position: Int = 0,
)

@Entity(
    tableName = "project_items",
    foreignKeys = [
        ForeignKey(
            entity = KeyEntity::class,
            parentColumns = ["id"],
            childColumns = ["project_id"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [Index("project_id")],
)
data class ProjectItemEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "project_id") val projectId: String,
    val name: String,
    val disabled: Boolean = false,
    val position: Int = 0,
)

@Entity(tableName = "extension_types")
data class ExtensionTypeEntity(
    @PrimaryKey val id: String,
    val name: String,
    val version: Int,
    @ColumnInfo(name = "variable_rows") val variableRows: Boolean,
    @ColumnInfo(name = "fields_json") val fieldsJson: String,
    @ColumnInfo(name = "created_at") val createdAt: Long,
    @ColumnInfo(name = "updated_at") val updatedAt: Long,
)

@Entity(
    tableName = "drugs",
    foreignKeys = [
        ForeignKey(
            entity = FormEntity::class,
            parentColumns = ["id"],
            childColumns = ["formId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [Index("formId")],
)
data class DrugEntity(
    @PrimaryKey val id: String,
    val formId: String,
    val name: String,
    val unit: String,
    val defaultQuantity: Double? = null,
    val disabled: Boolean = false,
    val position: Int = 0,
)

@Entity(
    tableName = "drug_combos",
    foreignKeys = [
        ForeignKey(
            entity = FormEntity::class,
            parentColumns = ["id"],
            childColumns = ["formId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [Index("formId")],
)
data class DrugComboEntity(
    @PrimaryKey val id: String,
    val formId: String,
    val name: String,
    val position: Int = 0,
)

@Entity(
    tableName = "drug_combo_items",
    foreignKeys = [
        ForeignKey(
            entity = DrugComboEntity::class,
            parentColumns = ["id"],
            childColumns = ["comboId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [Index("comboId"), Index("drugId")],
)
data class DrugComboItemEntity(
    @PrimaryKey val id: String,
    val comboId: String,
    val drugId: String,
    val quantity: Double,
    val position: Int = 0,
)

@Entity(
    tableName = "records",
    foreignKeys = [
        ForeignKey(
            entity = FormEntity::class,
            parentColumns = ["id"],
            childColumns = ["formId"],
            onDelete = ForeignKey.CASCADE,
        )
    ],
    indices = [Index("formId")],
)
data class RecordEntity(
    @PrimaryKey val id: String,
    val formId: String,
    val valuesJson: String,
    val createdAt: Long,
    val updatedAt: Long,
)

@Entity(
    tableName = "reminders",
    foreignKeys = [
        ForeignKey(
            entity = FormEntity::class,
            parentColumns = ["id"],
            childColumns = ["formId"],
            onDelete = ForeignKey.SET_NULL,
        )
    ],
    indices = [Index("formId")],
)
data class ReminderEntity(
    @PrimaryKey val id: String,
    val name: String,
    val formId: String?,
    val timesJson: String,
    val weekdaysJson: String,
    val enabled: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
)
