package com.akai.app.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.reminderDataStore: DataStore<Preferences> by preferencesDataStore(name = "ak_ai_reminders")

/** Reminders are stored on-device only, as JSON in DataStore. */
class ReminderStore(private val context: Context) {
    companion object {
        private val REMINDERS_JSON = stringPreferencesKey("reminders_json")
    }

    private val gson = Gson()

    val reminders: Flow<List<Reminder>> = context.reminderDataStore.data.map { prefs ->
        val json = prefs[REMINDERS_JSON] ?: return@map emptyList<Reminder>()
        runCatching {
            val type = object : TypeToken<List<Reminder>>() {}.type
            gson.fromJson<List<Reminder>>(json, type) ?: emptyList()
        }.getOrDefault(emptyList())
    }

    suspend fun add(reminder: Reminder) {
        val current = reminders.first().toMutableList()
        current.add(reminder)
        save(current)
    }

    suspend fun remove(id: Long) {
        save(reminders.first().filter { it.id != id })
    }

    suspend fun clear() = save(emptyList())

    private suspend fun save(list: List<Reminder>) {
        context.reminderDataStore.edit { it[REMINDERS_JSON] = gson.toJson(list) }
    }
}
