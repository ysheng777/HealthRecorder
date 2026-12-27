package com.healthmanager.app.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.healthDataStore by preferencesDataStore(name = "health_prefs")

class AppPreferences(private val context: Context) {
    private val keyPresetSeeded = booleanPreferencesKey("preset_seeded")
    private val keyExactAlarmExplained = booleanPreferencesKey("exact_alarm_explained")

    val presetSeeded: Flow<Boolean> =
        context.healthDataStore.data.map { it[keyPresetSeeded] ?: false }

    val exactAlarmExplained: Flow<Boolean> =
        context.healthDataStore.data.map { it[keyExactAlarmExplained] ?: false }

    suspend fun isPresetSeeded(): Boolean = context.healthDataStore.data.first()[keyPresetSeeded] ?: false

    suspend fun setPresetSeeded(value: Boolean = true) {
        context.healthDataStore.edit { it[keyPresetSeeded] = value }
    }

    suspend fun isExactAlarmExplained(): Boolean =
        context.healthDataStore.data.first()[keyExactAlarmExplained] ?: false

    suspend fun setExactAlarmExplained(value: Boolean = true) {
        context.healthDataStore.edit { it[keyExactAlarmExplained] = value }
    }
}
