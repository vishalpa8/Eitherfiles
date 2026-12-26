package app.aetherfiles.core.database.preferences

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import app.aetherfiles.core.model.AppPreferences
import app.aetherfiles.core.model.SavedFolderFilter
import app.aetherfiles.core.model.SortDirection
import app.aetherfiles.core.model.SortField
import app.aetherfiles.core.model.ViewMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AppPreferencesRepository @Inject constructor(
    private val dataStore: DataStore<Preferences>,
) {
    private object Keys {
        val VIEW_MODE = stringPreferencesKey("default_view_mode")
        val SHOW_HIDDEN = booleanPreferencesKey("show_hidden_files")
        val SORT_FIELD = stringPreferencesKey("default_sort_field")
        val SORT_DIRECTION = stringPreferencesKey("default_sort_direction")
        val FOLDERS_FIRST = booleanPreferencesKey("folders_first")
        val RECENT_SEARCHES = stringPreferencesKey("recent_searches_joined")
        val SAVED_FOLDER_FILTERS = stringPreferencesKey("saved_folder_filters_v1")
        val STORAGE_ACCESS_PROMPTED = booleanPreferencesKey("storage_access_prompted")
    }

    private val safeData: Flow<Preferences> = dataStore.data.catch { error ->
        if (error is IOException) emit(emptyPreferences()) else throw error
    }

    val storageAccessPrompted: Flow<Boolean> = safeData.map { it[Keys.STORAGE_ACCESS_PROMPTED] ?: false }

    suspend fun markStorageAccessPrompted() {
        dataStore.edit { it[Keys.STORAGE_ACCESS_PROMPTED] = true }
    }

    val preferences: Flow<AppPreferences> = safeData.map { prefs ->
        AppPreferences(
            defaultViewMode = prefs[Keys.VIEW_MODE]
                ?.let { runCatching { ViewMode.valueOf(it) }.getOrNull() }
                ?: ViewMode.LIST,
            showHiddenFiles = prefs[Keys.SHOW_HIDDEN] ?: false,
            defaultSortField = prefs[Keys.SORT_FIELD]
                ?.let { runCatching { SortField.valueOf(it) }.getOrNull() }
                ?: SortField.MODIFIED,
            defaultSortDirection = prefs[Keys.SORT_DIRECTION]
                ?.let { runCatching { SortDirection.valueOf(it) }.getOrNull() }
                ?: SortDirection.DESCENDING,
            foldersFirst = prefs[Keys.FOLDERS_FIRST] ?: true,
        )
    }

    val savedFolderFilters: Flow<Map<String, SavedFolderFilter>> = safeData.map { prefs ->
        decodeFolderFilters(prefs[Keys.SAVED_FOLDER_FILTERS].orEmpty())
    }

    val recentSearches: Flow<List<String>> = safeData.map { prefs ->
        prefs[Keys.RECENT_SEARCHES]
            ?.split(SEARCH_DELIMITER)
            ?.map(::unescapeToken)
            ?.filter { it.isNotBlank() }
            .orEmpty()
    }

    suspend fun setDefaultViewMode(mode: ViewMode) {
        dataStore.edit { it[Keys.VIEW_MODE] = mode.name }
    }

    suspend fun setShowHiddenFiles(show: Boolean) {
        dataStore.edit { it[Keys.SHOW_HIDDEN] = show }
    }

    suspend fun setDefaultSort(field: SortField, direction: SortDirection) {
        dataStore.edit {
            it[Keys.SORT_FIELD] = field.name
            it[Keys.SORT_DIRECTION] = direction.name
        }
    }

    suspend fun setDefaultSortField(field: SortField) {
        dataStore.edit { it[Keys.SORT_FIELD] = field.name }
    }

    suspend fun setDefaultSortDirection(direction: SortDirection) {
        dataStore.edit { it[Keys.SORT_DIRECTION] = direction.name }
    }

    suspend fun setFoldersFirst(foldersFirst: Boolean) {
        dataStore.edit { it[Keys.FOLDERS_FIRST] = foldersFirst }
    }

    suspend fun recordSearchQuery(query: String) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        dataStore.edit { prefs ->
            val current = prefs[Keys.RECENT_SEARCHES]
                ?.split(SEARCH_DELIMITER)
                ?.map(::unescapeToken)
                ?.filter { it.isNotBlank() && !it.equals(trimmed, ignoreCase = true) }
                .orEmpty()
            val updated = (listOf(trimmed) + current).take(MAX_RECENT_SEARCHES)
            prefs[Keys.RECENT_SEARCHES] = updated.joinToString(SEARCH_DELIMITER, transform = ::escapeToken)
        }
    }

    suspend fun clearRecentSearches() {
        dataStore.edit { it.remove(Keys.RECENT_SEARCHES) }
    }

    suspend fun saveFolderFilter(filter: SavedFolderFilter) {
        dataStore.edit { prefs ->
            val current = decodeFolderFilters(prefs[Keys.SAVED_FOLDER_FILTERS].orEmpty()).toMutableMap()
            if (filter.isActive) {
                current[filter.folderKey] = filter
            } else {
                current.remove(filter.folderKey)
            }
            prefs[Keys.SAVED_FOLDER_FILTERS] = encodeFolderFilters(current)
        }
    }

    suspend fun removeFolderFilter(folderKey: String) {
        dataStore.edit { prefs ->
            val current = decodeFolderFilters(prefs[Keys.SAVED_FOLDER_FILTERS].orEmpty()).toMutableMap()
            if (current.remove(folderKey) != null) {
                prefs[Keys.SAVED_FOLDER_FILTERS] = encodeFolderFilters(current)
            }
        }
    }

    suspend fun pruneFolderFiltersNotMatching(keepPredicate: (String) -> Boolean) {
        dataStore.edit { prefs ->
            val current = decodeFolderFilters(prefs[Keys.SAVED_FOLDER_FILTERS].orEmpty())
            val filtered = current.filterKeys(keepPredicate)
            if (filtered.size != current.size) {
                prefs[Keys.SAVED_FOLDER_FILTERS] = encodeFolderFilters(filtered)
            }
        }
    }

    private fun encodeFolderFilters(map: Map<String, SavedFolderFilter>): String =
        map.values.joinToString(RECORD_DELIMITER) { f ->
            // Fields 2-4 are retired (category, extension, min size) but kept empty for format compatibility.
            listOf(
                f.folderKey,
                f.query,
                "",
                "",
                "",
                if (f.includeSubfolders) "1" else "0",
            ).joinToString(FIELD_DELIMITER, transform = ::escapeToken)
        }

    private fun decodeFolderFilters(raw: String): Map<String, SavedFolderFilter> {
        if (raw.isBlank()) return emptyMap()
        val result = LinkedHashMap<String, SavedFolderFilter>()
        raw.split(RECORD_DELIMITER).forEach { line ->
            val parts = line.split(FIELD_DELIMITER)
            if (parts.size < 6 || parts[0].isBlank()) return@forEach
            val key = unescapeToken(parts[0])
            if (key.isBlank()) return@forEach
            val filter = SavedFolderFilter(
                folderKey = key,
                query = unescapeToken(parts[1]),
                includeSubfolders = parts[5] != "0",
            )
            if (filter.isActive) result[key] = filter
        }
        return result
    }

    private fun escapeToken(value: String): String = buildString(value.length) {
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '\u001D' -> append("\\d")
                '\u001E' -> append("\\e")
                '\u001F' -> append("\\f")
                else -> append(ch)
            }
        }
    }

    private fun unescapeToken(value: String): String {
        if ('\\' !in value) return value
        return buildString(value.length) {
            var i = 0
            while (i < value.length) {
                val ch = value[i]
                if (ch == '\\' && i + 1 < value.length) {
                    when (value[i + 1]) {
                        '\\' -> { append('\\'); i += 2 }
                        'd' -> { append('\u001D'); i += 2 }
                        'e' -> { append('\u001E'); i += 2 }
                        'f' -> { append('\u001F'); i += 2 }
                        else -> { append(ch); i++ }
                    }
                } else {
                    append(ch)
                    i++
                }
            }
        }
    }

    private companion object {
        const val SEARCH_DELIMITER = "\u001F"
        const val RECORD_DELIMITER = "\u001E"
        const val FIELD_DELIMITER = "\u001D"
        const val MAX_RECENT_SEARCHES = 5
    }
}
