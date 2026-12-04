package com.kavabanga.alarmapp

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Persisted application event log shared by the service and the UI. */
object AppLogStore {
    private const val PREFS_NAME = "alarm_app_settings"
    private const val KEY_MESSAGE_ENTRIES = "event_log_messages"
    private const val KEY_ERROR_ENTRIES = "event_log_errors"
    private const val LEGACY_KEY_ENTRIES = "event_log_entries"
    private const val MAX_ENTRIES = 500
    private val lock = Any()

    fun add(context: Context, message: String) {
        addMessage(context, message)
    }

    fun addMessage(context: Context, message: String) {
        addEntry(context, KEY_MESSAGE_ENTRIES, message)
    }

    fun addError(context: Context, message: String) {
        addEntry(context, KEY_ERROR_ENTRIES, message)
    }

    fun getEntries(context: Context): List<String> = getMessages(context)

    fun getMessages(context: Context): List<String> = synchronized(lock) {
        migrateLegacyEntries(context)
        val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        readEntryStrings(preferences, KEY_MESSAGE_ENTRIES)
    }

    fun getErrors(context: Context): List<String> = synchronized(lock) {
        val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        readEntryStrings(preferences, KEY_ERROR_ENTRIES)
    }

    fun clear(context: Context) {
        clearMessages(context)
    }

    fun clearMessages(context: Context) {
        synchronized(lock) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_MESSAGE_ENTRIES)
                .apply()
        }
    }

    fun clearErrors(context: Context) {
        synchronized(lock) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_ERROR_ENTRIES)
                .apply()
        }
    }

    private fun addEntry(context: Context, key: String, message: String) {
        synchronized(lock) {
            val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val entries = readEntries(preferences, key)
            val timestamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date())
            val safeMessage = message.replace("\r", " ").replace("\n", " ").take(2000)
            entries.put("$timestamp — $safeMessage")
            while (entries.length() > MAX_ENTRIES) {
                entries.remove(0)
            }
            preferences.edit().putString(key, entries.toString()).apply()
        }
    }

    private fun readEntryStrings(preferences: SharedPreferences, key: String): List<String> {
        val entries = readEntries(preferences, key)
        return (0 until entries.length()).mapNotNull { index ->
            entries.optString(index).takeIf { it.isNotBlank() }
        }
    }

    private fun migrateLegacyEntries(context: Context) {
        val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val legacy = preferences.getString(LEGACY_KEY_ENTRIES, null) ?: return
        val editor = preferences.edit()
        if (!preferences.contains(KEY_MESSAGE_ENTRIES)) {
            editor.putString(KEY_MESSAGE_ENTRIES, legacy)
        }
        editor.remove(LEGACY_KEY_ENTRIES).apply()
    }

    private fun readEntries(preferences: SharedPreferences, key: String): JSONArray {
        val stored = preferences.getString(key, null) ?: return JSONArray()
        return try {
            JSONArray(stored)
        } catch (_: Exception) {
            JSONArray()
        }
    }
}
