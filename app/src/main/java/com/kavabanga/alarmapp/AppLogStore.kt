package com.kavabanga.alarmapp

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Persisted application event log shared by the service and the UI. */
object AppLogStore {
    private const val PREFS_NAME = "alarm_app_settings"
    private const val KEY_ENTRIES = "event_log_entries"
    private const val MAX_ENTRIES = 500
    private val lock = Any()

    fun add(context: Context, message: String) {
        synchronized(lock) {
            val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val entries = readEntries(preferences)
            val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
            val safeMessage = message.replace("\r", " ").replace("\n", " ").take(2000)
            entries.put("$timestamp — $safeMessage")
            while (entries.length() > MAX_ENTRIES) {
                entries.remove(0)
            }
            preferences.edit().putString(KEY_ENTRIES, entries.toString()).apply()
        }
    }

    fun getEntries(context: Context): List<String> = synchronized(lock) {
        val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val entries = readEntries(preferences)
        (0 until entries.length()).mapNotNull { index ->
            entries.optString(index).takeIf { it.isNotBlank() }
        }
    }

    fun clear(context: Context) {
        synchronized(lock) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_ENTRIES)
                .apply()
        }
    }

    private fun readEntries(preferences: SharedPreferences): JSONArray {
        val stored = preferences.getString(KEY_ENTRIES, null) ?: return JSONArray()
        return try {
            JSONArray(stored)
        } catch (_: Exception) {
            JSONArray()
        }
    }
}
