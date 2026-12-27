package com.healthmanager.app.data.db

import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/**
 * Room v1 → v2 迁移：表单字段/项目/选项改用项目语义命名，新增记录时新增与扩展快照/项目字典/类型库。
 * 现有数据无损；不重写 records.valuesJson。
 */
val MIGRATION_1_2: Migration = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        // 先改名旧表，避免与目标表名冲突。
        db.execSQL("ALTER TABLE forms RENAME TO forms_v1")
        db.execSQL("ALTER TABLE form_keys RENAME TO form_keys_v1")
        db.execSQL("ALTER TABLE key_options RENAME TO key_options_v1")

        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `forms` (
                `id` TEXT NOT NULL,
                `name` TEXT NOT NULL,
                `icon` TEXT NOT NULL,
                `preset_type` TEXT,
                `time_project_id` TEXT,
                `position` INTEGER NOT NULL,
                `created_at` INTEGER NOT NULL,
                `updated_at` INTEGER NOT NULL,
                PRIMARY KEY(`id`)
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `form_projects` (
                `id` TEXT NOT NULL,
                `form_id` TEXT NOT NULL,
                `name` TEXT NOT NULL,
                `type` TEXT NOT NULL,
                `unit` TEXT,
                `hint` TEXT,
                `required` INTEGER NOT NULL,
                `multiline` INTEGER NOT NULL,
                `min_value` REAL,
                `max_value` REAL,
                `add_mode` TEXT NOT NULL,
                `extension_json` TEXT,
                `position` INTEGER NOT NULL,
                `created_at` INTEGER NOT NULL,
                `updated_at` INTEGER NOT NULL,
                PRIMARY KEY(`id`),
                FOREIGN KEY(`form_id`) REFERENCES `forms`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_form_projects_form_id` ON `form_projects` (`form_id`)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `project_options` (
                `id` TEXT NOT NULL,
                `project_id` TEXT NOT NULL,
                `label` TEXT NOT NULL,
                `disabled` INTEGER NOT NULL,
                `position` INTEGER NOT NULL,
                PRIMARY KEY(`id`),
                FOREIGN KEY(`project_id`) REFERENCES `form_projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_project_options_project_id` ON `project_options` (`project_id`)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `project_items` (
                `id` TEXT NOT NULL,
                `project_id` TEXT NOT NULL,
                `name` TEXT NOT NULL,
                `disabled` INTEGER NOT NULL,
                `position` INTEGER NOT NULL,
                PRIMARY KEY(`id`),
                FOREIGN KEY(`project_id`) REFERENCES `form_projects`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS `index_project_items_project_id` ON `project_items` (`project_id`)")
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `extension_types` (
                `id` TEXT NOT NULL,
                `name` TEXT NOT NULL,
                `version` INTEGER NOT NULL,
                `variable_rows` INTEGER NOT NULL,
                `fields_json` TEXT NOT NULL,
                `created_at` INTEGER NOT NULL,
                `updated_at` INTEGER NOT NULL,
                PRIMARY KEY(`id`)
            )
            """.trimIndent()
        )

        // 复制表单/项目/选项；项目新增 add_mode='save' 与 extension_json=NULL。
        db.execSQL(
            "INSERT INTO forms (id,name,icon,preset_type,time_project_id,position,created_at,updated_at) " +
                "SELECT id,name,icon,presetType,timeKeyId,position,createdAt,updatedAt FROM forms_v1"
        )
        db.execSQL(
            "INSERT INTO form_projects (id,form_id,name,type,unit,hint,required,multiline,min_value,max_value,add_mode,extension_json,position,created_at,updated_at) " +
                "SELECT id,formId,name,type,unit,hint,required,multiline,minValue,maxValue,'save',NULL,position,createdAt,updatedAt FROM form_keys_v1"
        )
        db.execSQL(
            "INSERT INTO project_options (id,project_id,label,disabled,position) " +
                "SELECT id,keyId,label,disabled,position FROM key_options_v1"
        )

        // 清理旧表（先子表后父表）。
        db.execSQL("DROP TABLE IF EXISTS key_options_v1")
        db.execSQL("DROP TABLE IF EXISTS form_keys_v1")
        db.execSQL("DROP TABLE IF EXISTS forms_v1")
    }
}
