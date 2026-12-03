package de.dhde.hannover.departures.widget.data

import android.content.Context
import androidx.datastore.core.DataMigration
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.*

/**
 * Eigene, kleine DataStore-Datei für Session-State und Anzeige-Optionen.
 * Früher lag das alles in [cacheDataStore] neben den Abfahrts-JSONs aller Stationen –
 * jedes edit{} (z.B. Uhrzeit/Minuten-Toggle, Refresh-Flag, Picker) schrieb dann die
 * komplette große Datei neu. Die Migration übernimmt die drei dauerhaften Einstellungen.
 */
val Context.sessionDataStore by preferencesDataStore(
    name = "widget_session",
    produceMigrations = { ctx -> listOf(SessionFromCacheMigration(ctx)) }
)

private val MIGRATED_KEYS = listOf(
    stringPreferencesKey("time_display_mode"),
    booleanPreferencesKey("gps_mode"),
    booleanPreferencesKey("debug_mode")
)
private val MIGRATION_DONE = booleanPreferencesKey("migrated_from_cache_v1")

private class SessionFromCacheMigration(private val context: Context) : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences): Boolean = currentData[MIGRATION_DONE] != true

    override suspend fun migrate(currentData: Preferences): Preferences {
        val old = context.cacheDataStore.data.first()
        val next = currentData.toMutablePreferences()
        @Suppress("UNCHECKED_CAST")
        MIGRATED_KEYS.forEach { key ->
            val v = old[key] ?: return@forEach
            next[key as Preferences.Key<Any>] = v
        }
        next[MIGRATION_DONE] = true
        return next.toPreferences()
    }

    // Alte Keys bleiben im Cache liegen und werden beim nächsten saveDepartures aufgeräumt.
    override suspend fun cleanUp() {}
}

/** Persistiert Anzeige-Optionen (Zeitformat, GPS) und transienten Session-State (Refresh, Fehler). */
class WidgetSessionStore(private val context: Context) {

    companion object {
        private val TIME_DISPLAY_MODE = stringPreferencesKey("time_display_mode")
        private val GPS_MODE = booleanPreferencesKey("gps_mode")
        private val IS_REFRESHING = booleanPreferencesKey("is_refreshing")
        private val REFRESH_TS = longPreferencesKey("refresh_ts")
        private val ERROR_STATE = stringPreferencesKey("error_state")
        private val DEBUG_MODE = booleanPreferencesKey("debug_mode")
        private val PICKER_MODE = booleanPreferencesKey("picker_mode")
        private val PLATFORM_PICKER_OPEN = booleanPreferencesKey("platform_picker_open")
        private val PICKER_CANDIDATES = stringPreferencesKey("picker_candidates_json")
        private val PICKER_OPENED_AT = longPreferencesKey("picker_opened_at")
        private val PICKER_FILTER_OVERRIDE = stringPreferencesKey("picker_filter_override")
        /** Bus/Tram-Filter der aktiven Station beim Picker-Öffnen (für die Hinweiszeile), sonst leer. */
        private val PICKER_PREV_FILTER = stringPreferencesKey("picker_prev_filter")
        private val PICKER_LOC_LAT = doublePreferencesKey("picker_loc_lat")
        private val PICKER_LOC_LON = doublePreferencesKey("picker_loc_lon")
        private val LAST_GPS_TICK_TS = longPreferencesKey("last_gps_tick_ts")
        private val LAST_TICK_TS = longPreferencesKey("last_tick_ts")
    }

    fun debugModeFlow(): Flow<Boolean> =
        context.sessionDataStore.data.map { it[DEBUG_MODE] ?: false }

    suspend fun isDebugMode(): Boolean =
        context.sessionDataStore.data.map { it[DEBUG_MODE] }.first() ?: false

    suspend fun setDebugMode(enabled: Boolean) {
        context.sessionDataStore.edit { it[DEBUG_MODE] = enabled }
    }

    fun getTimeDisplayModeFlow(): Flow<String> =
        context.sessionDataStore.data.map { TimeFormat.normalizeMode(it[TIME_DISPLAY_MODE]) }

    suspend fun getTimeDisplayMode(): String =
        TimeFormat.normalizeMode(context.sessionDataStore.data.map { it[TIME_DISPLAY_MODE] }.first())

    suspend fun setTimeDisplayMode(mode: String) {
        context.sessionDataStore.edit { it[TIME_DISPLAY_MODE] = mode }
    }

    fun getGpsModeFlow(): Flow<Boolean> =
        context.sessionDataStore.data.map { it[GPS_MODE] ?: false }

    suspend fun isGpsModeActive(): Boolean =
        context.sessionDataStore.data.map { it[GPS_MODE] }.first() ?: false

    suspend fun setGpsMode(active: Boolean) {
        context.sessionDataStore.edit { it[GPS_MODE] = active }
    }

    fun isRefreshingFlow(): Flow<Boolean> =
        context.sessionDataStore.data.map {
            isRefreshFresh(it[IS_REFRESHING] ?: false, it[REFRESH_TS] ?: 0L, System.currentTimeMillis())
        }

    suspend fun isRefreshing(): Boolean {
        val prefs = context.sessionDataStore.data.first()
        return isRefreshFresh(prefs[IS_REFRESHING] ?: false, prefs[REFRESH_TS] ?: 0L, System.currentTimeMillis())
    }

    /** Refresh-Start: Flag setzen und alten Fehler löschen in EINEM Schreibvorgang. */
    suspend fun startRefreshing() {
        context.sessionDataStore.edit { prefs ->
            prefs[IS_REFRESHING] = true
            prefs[REFRESH_TS] = System.currentTimeMillis()
            prefs[ERROR_STATE] = ""
        }
    }

    suspend fun setRefreshing(refreshing: Boolean) {
        context.sessionDataStore.edit { prefs ->
            prefs[IS_REFRESHING] = refreshing
            if (refreshing) prefs[REFRESH_TS] = System.currentTimeMillis()
        }
    }

    suspend fun setErrorState(error: String) {
        context.sessionDataStore.edit { it[ERROR_STATE] = error }
    }

    suspend fun getErrorState(): String =
        context.sessionDataStore.data.map { it[ERROR_STATE] }.first() ?: ""

    fun getErrorStateFlow(): Flow<String> =
        context.sessionDataStore.data.map { it[ERROR_STATE] ?: "" }

    // --- Steig-Auswahl (Widget) ---

    fun platformPickerOpenFlow(): Flow<Boolean> =
        context.sessionDataStore.data.map { it[PLATFORM_PICKER_OPEN] ?: false }

    suspend fun setPlatformPickerOpen(open: Boolean) {
        context.sessionDataStore.edit { it[PLATFORM_PICKER_OPEN] = open }
    }

    // --- Picker-State ---

    fun pickerModeFlow(): Flow<Boolean> =
        context.sessionDataStore.data.map { it[PICKER_MODE] ?: false }

    suspend fun isPickerModeActive(): Boolean =
        context.sessionDataStore.data.map { it[PICKER_MODE] }.first() ?: false

    suspend fun setPickerMode(active: Boolean) {
        context.sessionDataStore.edit { it[PICKER_MODE] = active }
    }

    fun pickerCandidatesFlow(): Flow<String?> =
        context.sessionDataStore.data.map { it[PICKER_CANDIDATES] }

    suspend fun getPickerCandidatesJson(): String? =
        context.sessionDataStore.data.map { it[PICKER_CANDIDATES] }.first()

    suspend fun setPickerCandidatesJson(json: String?) {
        context.sessionDataStore.edit { prefs ->
            if (json == null) prefs.remove(PICKER_CANDIDATES) else prefs[PICKER_CANDIDATES] = json
        }
    }

    suspend fun getPickerOpenedAt(): Long =
        context.sessionDataStore.data.map { it[PICKER_OPENED_AT] }.first() ?: 0L

    suspend fun setPickerOpenedAt(ts: Long) {
        context.sessionDataStore.edit { it[PICKER_OPENED_AT] = ts }
    }

    fun pickerFilterOverrideFlow(): Flow<String?> =
        context.sessionDataStore.data.map { it[PICKER_FILTER_OVERRIDE] }

    suspend fun getPickerFilterOverride(): String? =
        context.sessionDataStore.data.map { it[PICKER_FILTER_OVERRIDE] }.first()

    suspend fun setPickerFilterOverride(value: String?) {
        context.sessionDataStore.edit { prefs ->
            if (value == null) prefs.remove(PICKER_FILTER_OVERRIDE) else prefs[PICKER_FILTER_OVERRIDE] = value
        }
    }

    fun pickerPrevFilterFlow(): Flow<String?> =
        context.sessionDataStore.data.map { it[PICKER_PREV_FILTER] }

    suspend fun setPickerPrevFilter(value: String?) {
        context.sessionDataStore.edit { prefs ->
            if (value == null) prefs.remove(PICKER_PREV_FILTER) else prefs[PICKER_PREV_FILTER] = value
        }
    }

    suspend fun setPickerLocation(lat: Double?, lon: Double?) {
        context.sessionDataStore.edit { prefs ->
            if (lat == null || lon == null) {
                prefs.remove(PICKER_LOC_LAT); prefs.remove(PICKER_LOC_LON)
            } else {
                prefs[PICKER_LOC_LAT] = lat; prefs[PICKER_LOC_LON] = lon
            }
        }
    }

    suspend fun getPickerLocation(): Pair<Double, Double>? {
        val prefs = context.sessionDataStore.data.first()
        val lat = prefs[PICKER_LOC_LAT]; val lon = prefs[PICKER_LOC_LON]
        return if (lat != null && lon != null) lat to lon else null
    }

    /** Zeitpunkt des letzten Ticks – vom Widget beobachtet, um das Neuzeichnen zu erzwingen. */
    fun lastTickTsFlow(): Flow<Long> =
        context.sessionDataStore.data.map { it[LAST_TICK_TS] ?: 0L }

    suspend fun setLastTickTs(ts: Long) {
        context.sessionDataStore.edit { it[LAST_TICK_TS] = ts }
    }

    suspend fun getLastGpsTickTs(): Long =
        context.sessionDataStore.data.map { it[LAST_GPS_TICK_TS] }.first() ?: 0L

    suspend fun setLastGpsTickTs(ts: Long) {
        context.sessionDataStore.edit { it[LAST_GPS_TICK_TS] = ts }
    }

    /** Picker öffnen: alle Picker-Felder in EINEM Schreibvorgang setzen. */
    suspend fun openPicker(
        lat: Double?, lon: Double?, candidatesJson: String?,
        filterOverride: String?, prevFilter: String?, openedAt: Long
    ) {
        context.sessionDataStore.edit { prefs ->
            if (lat == null || lon == null) {
                prefs.remove(PICKER_LOC_LAT); prefs.remove(PICKER_LOC_LON)
            } else {
                prefs[PICKER_LOC_LAT] = lat; prefs[PICKER_LOC_LON] = lon
            }
            if (candidatesJson == null) prefs.remove(PICKER_CANDIDATES) else prefs[PICKER_CANDIDATES] = candidatesJson
            if (filterOverride == null) prefs.remove(PICKER_FILTER_OVERRIDE) else prefs[PICKER_FILTER_OVERRIDE] = filterOverride
            if (prevFilter == null) prefs.remove(PICKER_PREV_FILTER) else prefs[PICKER_PREV_FILTER] = prevFilter
            prefs[PICKER_OPENED_AT] = openedAt
            prefs[PICKER_MODE] = true
        }
    }

    suspend fun clearPickerState() {
        context.sessionDataStore.edit { prefs ->
            prefs[PICKER_MODE] = false
            prefs.remove(PICKER_CANDIDATES)
            prefs.remove(PICKER_FILTER_OVERRIDE)
            prefs.remove(PICKER_PREV_FILTER)
            prefs.remove(PICKER_LOC_LAT); prefs.remove(PICKER_LOC_LON)
            // PICKER_OPENED_AT bleibt drin, aber picker_mode=false verhindert Wirkung
        }
    }
}
