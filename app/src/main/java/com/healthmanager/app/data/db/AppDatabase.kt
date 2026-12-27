package com.healthmanager.app.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        FormEntity::class,
        KeyEntity::class,
        OptionEntity::class,
        ProjectItemEntity::class,
        ExtensionTypeEntity::class,
        DrugEntity::class,
        DrugComboEntity::class,
        DrugComboItemEntity::class,
        RecordEntity::class,
        ReminderEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun formDao(): FormDao
    abstract fun keyDao(): KeyDao
    abstract fun optionDao(): OptionDao
    abstract fun projectItemDao(): ProjectItemDao
    abstract fun extensionTypeDao(): ExtensionTypeDao
    abstract fun drugDao(): DrugDao
    abstract fun comboDao(): ComboDao
    abstract fun recordDao(): RecordDao
    abstract fun reminderDao(): ReminderDao

    companion object {
        fun create(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "health_manager.db")
                .addMigrations(MIGRATION_1_2)
                .build()
    }
}
