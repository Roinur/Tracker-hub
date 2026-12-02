package com.roinur.trackerhub.settings

import android.content.Context
import android.content.SharedPreferences
import com.roinur.trackerhub.backup.TrackerBackupQueue
import com.roinur.trackerhub.backup.drive.DriveBackupSync
import com.roinur.trackerhub.counter.CounterBackupCodec
import com.roinur.trackerhub.overview.OverviewMetricId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

enum class AppLanguage(val storageKey: String) {
    SYSTEM("SYSTEM"),
    SV("SV"),
    EN("EN");

    fun label(@Suppress("UNUSED_PARAMETER") isSwedish: Boolean): String = when (this) {
        SYSTEM -> "System"
        SV -> "Svenska"
        EN -> "English"
    }

    companion object {
        fun fromStorageKey(value: String?): AppLanguage {
            return entries.firstOrNull { it.storageKey.equals(value, ignoreCase = true) } ?: SYSTEM
        }

        fun isSwedish(language: AppLanguage, systemLocale: Locale = Locale.getDefault()): Boolean = when (language) {
            SV -> true
            EN -> false
            SYSTEM -> systemLocale.language.equals("sv", ignoreCase = true)
        }
    }
}

enum class ThemeMode(val storageKey: String, val labelSv: String, val labelEn: String) {
    SYSTEM("SYSTEM", "System", "System"),
    LIGHT("LIGHT", "Ljust", "Light"),
    DARK("DARK", "Mörkt", "Dark");

    fun label(isSwedish: Boolean): String = if (isSwedish) labelSv else labelEn

    companion object {
        fun fromStorageKey(value: String?): ThemeMode {
            return entries.firstOrNull { it.storageKey.equals(value, ignoreCase = true) } ?: SYSTEM
        }
    }
}

enum class AccentMode(val storageKey: String, val labelSv: String, val labelEn: String) {
    AUTO("AUTO", "Bakgrund", "Wallpaper"),
    TEAL("TEAL", "Turkos", "Teal"),
    BLUE("BLUE", "Blå", "Blue"),
    AMBER("AMBER", "Bärnsten", "Amber"),
    GREEN("GREEN", "Grön", "Green"),
    INDIGO("INDIGO", "Indigo", "Indigo"),
    ORANGE("ORANGE", "Orange", "Orange"),
    RED("RED", "Röd", "Red"),
    PINK("PINK", "Rosa", "Pink");

    fun label(isSwedish: Boolean): String = if (isSwedish) labelSv else labelEn

    companion object {
        fun fromStorageKey(value: String?): AccentMode {
            return entries.firstOrNull { it.storageKey.equals(value, ignoreCase = true) } ?: AUTO
        }
    }
}

enum class StartTab(val storageKey: String, val labelSv: String, val labelEn: String) {
    OVERVIEW("OVERVIEW", "Översikt", "Overview"),
    APPS("APPS", "Appar", "Apps"),
    COUNTERS("COUNTERS", "Räknare", "Counters");

    fun label(isSwedish: Boolean): String = if (isSwedish) labelSv else labelEn

    companion object {
        fun fromStorageKey(value: String?): StartTab {
            return entries.firstOrNull { it.storageKey.equals(value, ignoreCase = true) } ?: APPS
        }
    }
}

data class TrackerHubSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val accentMode: AccentMode = AccentMode.AUTO,
    val extraDark: Boolean = false,
    val startTab: StartTab = StartTab.APPS,
    val language: AppLanguage = AppLanguage.SYSTEM,
    val lastExportEpochMillis: Long? = null,
    val lastImportEpochMillis: Long? = null,
    val overviewEnabledMetrics: Set<String> = OverviewMetricId.defaultKeys,
    val overviewPinnedCounterIds: Set<String> = emptySet(),
    val overviewBackupTreeUri: String? = null,
    val overviewSavedRelations: List<String> = emptyList(),
    val overviewRelationWindow: String = "DAYS_90",
    val sauceTrackerEnabled: Boolean = false
) {
    fun toOverviewBackupPreferences(): CounterBackupCodec.OverviewBackupPreferences =
        CounterBackupCodec.OverviewBackupPreferences(
            enabledMetrics = overviewEnabledMetrics,
            pinnedCounterIds = overviewPinnedCounterIds,
            savedRelations = overviewSavedRelations,
            relationWindow = overviewRelationWindow
        )
}

class TrackerHubSettingsRepository(
    private val prefs: SharedPreferences,
    private val onOverviewPreferencesChanged: (() -> Unit)? = null
) {
    private val lock = Any()
    private val _state = MutableStateFlow(loadFromPrefs())
    val state: StateFlow<TrackerHubSettings> = _state.asStateFlow()

    fun current(): TrackerHubSettings = synchronized(lock) { _state.value }

    fun setThemeMode(mode: ThemeMode) = update { it.copy(themeMode = mode) }

    fun setAccentMode(mode: AccentMode) = update { it.copy(accentMode = mode) }

    fun setExtraDark(enabled: Boolean) = update { it.copy(extraDark = enabled) }

    fun setStartTab(tab: StartTab) = update { it.copy(startTab = tab) }

    fun setLanguage(language: AppLanguage) = update { it.copy(language = language) }

    fun setOverviewEnabledMetrics(keys: Set<String>) {
        if (update { it.copy(overviewEnabledMetrics = keys) }) onOverviewPreferencesChanged?.invoke()
    }

    fun setOverviewPinnedCounterIds(ids: Set<String>) {
        if (update { it.copy(overviewPinnedCounterIds = ids) }) onOverviewPreferencesChanged?.invoke()
    }

    fun setOverviewBackupTreeUri(uriString: String?) = update {
        it.copy(overviewBackupTreeUri = uriString?.takeIf { s -> s.isNotBlank() })
    }

    fun setOverviewSavedRelations(pairs: List<String>) {
        if (update { it.copy(overviewSavedRelations = pairs.distinct()) }) onOverviewPreferencesChanged?.invoke()
    }

    fun setOverviewRelationWindow(windowKey: String) {
        if (update { it.copy(overviewRelationWindow = windowKey) }) onOverviewPreferencesChanged?.invoke()
    }

    fun applyOverviewBackupPreferences(
        imported: CounterBackupCodec.OverviewBackupPreferences,
        merge: Boolean
    ) {
        update { current ->
            if (merge) {
                current.copy(
                    overviewEnabledMetrics = current.overviewEnabledMetrics + imported.enabledMetrics,
                    overviewPinnedCounterIds = current.overviewPinnedCounterIds + imported.pinnedCounterIds,
                    overviewSavedRelations = (current.overviewSavedRelations + imported.savedRelations).distinct()
                )
            } else {
                current.copy(
                    overviewEnabledMetrics = imported.enabledMetrics,
                    overviewPinnedCounterIds = imported.pinnedCounterIds,
                    overviewSavedRelations = imported.savedRelations.distinct(),
                    overviewRelationWindow = imported.relationWindow.takeIf { it.isNotBlank() } ?: current.overviewRelationWindow
                )
            }
        }
    }

    fun setSauceTrackerEnabled(enabled: Boolean) = update {
        it.copy(sauceTrackerEnabled = enabled)
    }

    fun recordExportSuccess(epochMillis: Long = System.currentTimeMillis()) = update {
        it.copy(lastExportEpochMillis = epochMillis)
    }

    fun recordImportSuccess(epochMillis: Long = System.currentTimeMillis()) = update {
        it.copy(lastImportEpochMillis = epochMillis)
    }

    private fun update(transform: (TrackerHubSettings) -> TrackerHubSettings): Boolean {
        synchronized(lock) {
            val next = transform(_state.value)
            if (next == _state.value) return false
            persistLocked(next)
            _state.value = next
            return true
        }
    }

    private fun loadFromPrefs(): TrackerHubSettings {
        val lastExport = prefs.getLong(KEY_LAST_EXPORT_MS, -1L).takeIf { it > 0L }
        val lastImport = prefs.getLong(KEY_LAST_IMPORT_MS, -1L).takeIf { it > 0L }
        val rawStoredMetrics = prefs.getStringSet(KEY_OVERVIEW_METRICS, null)?.toSet()
        val storedMetrics = if (rawStoredMetrics == null) {
            OverviewMetricId.defaultKeys
        } else if (!prefs.getBoolean(KEY_OVERVIEW_SAUCE_V2_MIGRATED, false)) {
            val migrated = rawStoredMetrics + setOf(
                OverviewMetricId.SAUCE_BOORU_LIKED.storageKey,
                OverviewMetricId.SAUCE_MANGA_PAGES.storageKey
            )
            prefs.edit()
                .putStringSet(KEY_OVERVIEW_METRICS, migrated)
                .putBoolean(KEY_OVERVIEW_SAUCE_V2_MIGRATED, true)
                .apply()
            migrated
        } else {
            rawStoredMetrics
        }
        val storedPinned = prefs.getStringSet(KEY_OVERVIEW_PINNED_COUNTERS, null)?.toSet()
            ?: emptySet()
        val storedTreeUri = prefs.getString(KEY_OVERVIEW_BACKUP_TREE_URI, null)?.takeIf { it.isNotBlank() }
        val storedRelations = prefs.getString(KEY_OVERVIEW_SAVED_RELATIONS, null)
            ?.split('\n')
            ?.map { it.trim() }
            ?.filter { it.contains('|') }
            ?.distinct()
            ?: emptyList()
        val storedRelWindow = prefs.getString(KEY_OVERVIEW_RELATION_WINDOW, null)
            ?.takeIf { it.isNotBlank() }
            ?: "DAYS_90"
        val sauceEnabled = prefs.getBoolean(KEY_SAUCE_TRACKER_ENABLED, false)
        return TrackerHubSettings(
            themeMode = ThemeMode.fromStorageKey(prefs.getString(KEY_THEME_MODE, null)),
            accentMode = AccentMode.fromStorageKey(prefs.getString(KEY_ACCENT_MODE, null)),
            extraDark = prefs.getBoolean(KEY_EXTRA_DARK, false),
            startTab = StartTab.fromStorageKey(prefs.getString(KEY_START_TAB, null)),
            language = AppLanguage.fromStorageKey(prefs.getString(KEY_LANGUAGE, null)),
            lastExportEpochMillis = lastExport,
            lastImportEpochMillis = lastImport,
            overviewEnabledMetrics = storedMetrics,
            overviewPinnedCounterIds = storedPinned,
            overviewBackupTreeUri = storedTreeUri,
            overviewSavedRelations = storedRelations,
            overviewRelationWindow = storedRelWindow,
            sauceTrackerEnabled = sauceEnabled
        )
    }

    private fun persistLocked(settings: TrackerHubSettings) {
        prefs.edit()
            .putString(KEY_THEME_MODE, settings.themeMode.storageKey)
            .putString(KEY_ACCENT_MODE, settings.accentMode.storageKey)
            .putBoolean(KEY_EXTRA_DARK, settings.extraDark)
            .putString(KEY_START_TAB, settings.startTab.storageKey)
            .putString(KEY_LANGUAGE, settings.language.storageKey)
            .putStringSet(KEY_OVERVIEW_METRICS, settings.overviewEnabledMetrics.toSet())
            .putStringSet(KEY_OVERVIEW_PINNED_COUNTERS, settings.overviewPinnedCounterIds.toSet())
            .putString(KEY_OVERVIEW_SAVED_RELATIONS, settings.overviewSavedRelations.joinToString("\n"))
            .putString(KEY_OVERVIEW_RELATION_WINDOW, settings.overviewRelationWindow)
            .putBoolean(KEY_SAUCE_TRACKER_ENABLED, settings.sauceTrackerEnabled)
            .apply {
                if (settings.overviewBackupTreeUri != null) {
                    putString(KEY_OVERVIEW_BACKUP_TREE_URI, settings.overviewBackupTreeUri)
                } else {
                    remove(KEY_OVERVIEW_BACKUP_TREE_URI)
                }
                if (settings.lastExportEpochMillis != null) {
                    putLong(KEY_LAST_EXPORT_MS, settings.lastExportEpochMillis)
                } else {
                    remove(KEY_LAST_EXPORT_MS)
                }
                if (settings.lastImportEpochMillis != null) {
                    putLong(KEY_LAST_IMPORT_MS, settings.lastImportEpochMillis)
                } else {
                    remove(KEY_LAST_IMPORT_MS)
                }
            }
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "trackerhub_settings_v1"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_ACCENT_MODE = "accent_mode"
        private const val KEY_EXTRA_DARK = "extra_dark"
        private const val KEY_START_TAB = "start_tab"
        private const val KEY_LANGUAGE = "app_language"
        private const val KEY_LAST_EXPORT_MS = "last_export_ms"
        private const val KEY_LAST_IMPORT_MS = "last_import_ms"
        private const val KEY_OVERVIEW_METRICS = "overview_metrics"
        private const val KEY_OVERVIEW_PINNED_COUNTERS = "overview_pinned_counters"
        private const val KEY_OVERVIEW_BACKUP_TREE_URI = "overview_backup_tree_uri"
        private const val KEY_OVERVIEW_SAVED_RELATIONS = "overview_saved_relations"
        private const val KEY_OVERVIEW_RELATION_WINDOW = "overview_relation_window"
        private const val KEY_OVERVIEW_SAUCE_V2_MIGRATED = "overview_sauce_v2_migrated"
        private const val KEY_SAUCE_TRACKER_ENABLED = "sauce_tracker_enabled"

        @Volatile
        private var instance: TrackerHubSettingsRepository? = null

        fun getInstance(context: Context): TrackerHubSettingsRepository {
            return instance ?: synchronized(this) {
                val app = context.applicationContext
                instance ?: TrackerHubSettingsRepository(
                    prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
                    onOverviewPreferencesChanged = {
                        TrackerBackupQueue.request(app)
                        DriveBackupSync.enqueue(app)
                    }
                ).also { instance = it }
            }
        }
    }
}
