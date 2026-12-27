package org.vita3k.emulator.data

import android.content.Context
import java.io.File

internal object AppStorage {
    private const val PREFS_NAME = "vita3k_app"
    private const val KEY_INITIAL_SETUP_COMPLETED = "initial_setup_completed"
    private const val KEY_APPS_VIEW_MODE = "apps_view_mode"
    private const val KEY_APPS_SORT = "apps_sort"
    private const val KEY_AUTO_BACKUP = "auto_backup"
    private const val KEY_AUTO_BACKUP_TIME = "auto_backup_time"
    private const val DEFAULT_STORAGE_DIR_NAME = "vita"

    fun storageRootPath(context: Context): String {
        return (context.getExternalFilesDir(null) ?: context.filesDir ?: File(context.cacheDir, "files")).absolutePath
    }

    fun defaultStoragePath(context: Context): String {
        val baseDir = File(storageRootPath(context))
        return File(baseDir, DEFAULT_STORAGE_DIR_NAME).absolutePath
    }

    fun isInitialSetupCompleted(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_INITIAL_SETUP_COMPLETED, false)

    fun setInitialSetupCompleted(context: Context, completed: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_INITIAL_SETUP_COMPLETED, completed)
            .apply()
    }

    fun appsViewMode(context: Context): ViewMode =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_APPS_VIEW_MODE, null)
            ?.let { name -> runCatching { ViewMode.valueOf(name) }.getOrNull() }
            ?: ViewMode.LIVE

    fun setAppsViewMode(context: Context, mode: ViewMode) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_APPS_VIEW_MODE, mode.name)
            .apply()
    }

    fun appsSort(context: Context): SortOption =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_APPS_SORT, null)
            ?.let { name -> runCatching { SortOption.valueOf(name) }.getOrNull() }
            ?: SortOption.TITLE

    fun setAppsSort(context: Context, option: SortOption) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_APPS_SORT, option.name)
            .apply()
    }

    /** Automatic saves-only backup at the start of the app (on by default). */
    fun autoBackup(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_AUTO_BACKUP, true)

    fun setAutoBackup(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putBoolean(KEY_AUTO_BACKUP, enabled).apply()
    }

    fun lastAutoBackup(context: Context): Long =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getLong(KEY_AUTO_BACKUP_TIME, 0L)

    fun setLastAutoBackup(context: Context, time: Long) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().putLong(KEY_AUTO_BACKUP_TIME, time).apply()
    }
}
