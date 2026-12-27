package com.healthmanager.app

import android.app.Application
import com.healthmanager.app.data.db.AppDatabase
import com.healthmanager.app.data.AppPreferences
import com.healthmanager.app.data.HealthRepository
import com.healthmanager.app.reminder.NotificationHelper
import com.healthmanager.app.reminder.ReminderScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class HealthApp : Application() {
    lateinit var database: AppDatabase
        private set
    lateinit var preferences: AppPreferences
        private set
    lateinit var repository: HealthRepository
        private set
    lateinit var scheduler: ReminderScheduler
        private set
    lateinit var navigationBus: NavigationBus
        private set

    val applicationScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        instance = this
        database = AppDatabase.create(this)
        preferences = AppPreferences(this)
        repository = HealthRepository(database, preferences)
        scheduler = ReminderScheduler(this, database)
        navigationBus = NavigationBus()
        NotificationHelper.ensureChannel(this)
        applicationScope.launch {
            runCatching { repository.seedPresetsIfNeeded() }
            runCatching { scheduler.scheduleAll() }
        }
    }

    companion object {
        lateinit var instance: HealthApp
            private set
    }
}
