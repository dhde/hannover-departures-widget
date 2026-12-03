package de.dhde.hannover.departures.widget.data

import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.*

val Context.cacheDataStore by preferencesDataStore(name = "departures_cache")

/** Fallback-Haltestelle (Hannover Hauptbahnhof), wenn noch keine Station gewählt wurde. */
const val DEFAULT_STATION_ID = "25000031"

/** Persistiert gecachte Abfahrtsdaten pro Station. */
class DeparturesCache(private val context: Context) {

    companion object {
        private val STATION_ID = stringPreferencesKey("station_id")
        private fun departuresKey(id: String) = stringPreferencesKey("deps_$id")
        private fun updatedKey(id: String) = stringPreferencesKey("upd_$id")

        /** Abfahrten anderer Stationen, die älter sind, sind ohnehin abgelaufen → aufräumen. */
        internal const val PRUNE_AFTER_MS = 6L * 60 * 60 * 1000

        /** Session-Keys, die früher hier lagen und jetzt in [sessionDataStore] leben. */
        private val LEGACY_SESSION_KEYS = setOf(
            "time_display_mode", "gps_mode", "is_refreshing", "refresh_ts", "error_state",
            "debug_mode", "picker_mode", "platform_picker_open", "picker_candidates_json",
            "picker_opened_at", "picker_filter_override", "picker_prev_filter",
            "picker_loc_lat", "picker_loc_lon", "last_gps_tick_ts", "last_tick_ts"
        )
    }

    suspend fun saveDepartures(stationId: String, json: String) {
        context.cacheDataStore.edit { prefs ->
            val now = System.currentTimeMillis()
            // Jeder edit{} schreibt die ganze Datei neu – daher hier gleich mit aufräumen,
            // sonst wächst sie mit jeder je besuchten Station (GPS!) unbegrenzt.
            prefs.asMap().keys.filter { isStaleKey(it.name, prefs, stationId, now) }.forEach { prefs.remove(it) }
            prefs[STATION_ID] = stationId
            prefs[departuresKey(stationId)] = json
            prefs[updatedKey(stationId)] = now.toString()
        }
    }

    private fun isStaleKey(name: String, prefs: Preferences, keepStationId: String, now: Long): Boolean = when {
        name in LEGACY_SESSION_KEYS -> true
        name.startsWith("deps_") || name.startsWith("upd_") -> {
            val id = name.substringAfter('_')
            val ts = prefs[updatedKey(id)]?.toLongOrNull()
            id != keepStationId && (ts == null || now - ts > PRUNE_AFTER_MS)
        }
        else -> false
    }

    suspend fun updateRefreshTime(stationId: String) {
        context.cacheDataStore.edit { prefs ->
            prefs[updatedKey(stationId)] = System.currentTimeMillis().toString()
        }
    }

    suspend fun getStationId(): String =
        context.cacheDataStore.data.map { it[STATION_ID] }.first() ?: DEFAULT_STATION_ID

    fun getStationIdFlow(): Flow<String> =
        context.cacheDataStore.data.map { it[STATION_ID] ?: DEFAULT_STATION_ID }

    suspend fun getDeparturesJson(stationId: String): String =
        context.cacheDataStore.data.map { it[departuresKey(stationId)] }.first() ?: "[]"

    fun getDeparturesJsonFlow(stationId: String): Flow<String> =
        context.cacheDataStore.data.map { it[departuresKey(stationId)] ?: "[]" }

    suspend fun getLastUpdated(stationId: String): String =
        context.cacheDataStore.data.map { it[updatedKey(stationId)] }.first() ?: ""

    fun getLastUpdatedFlow(stationId: String): Flow<String> =
        context.cacheDataStore.data.map { it[updatedKey(stationId)] ?: "" }
}
