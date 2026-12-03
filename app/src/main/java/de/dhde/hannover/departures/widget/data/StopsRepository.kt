package de.dhde.hannover.departures.widget.data

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import de.dhde.hannover.departures.widget.api.StationSearchResult
import de.dhde.hannover.departures.widget.api.UestraApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

class StopsRepository(context: Context) {
    private val fileName = "uestra_stops_v3.json" // v3: Platform.id/name mitgespeichert (Steig-Filter)
    private val file = File(context.cacheDir, fileName)
    private val CACHE_DURATION_MS = 7L * 24 * 60 * 60 * 1000 // 7 Tage
    private val gson = Gson()

    private companion object {
        /** Prozessweiter Cache der geparsten Datei (keyed by lastModified) – das Parsen der
         *  kompletten Stops-JSON kostete bei jedem Picker-/GPS-Klick spürbar Zeit. */
        @Volatile private var memCache: Pair<Long, List<StationSearchResult>>? = null
    }

    suspend fun getAllStops(): List<StationSearchResult> = withContext(Dispatchers.IO) {
        // Prüfen, ob Cache existiert und noch gütlig ist
        if (file.exists() && (System.currentTimeMillis() - file.lastModified() < CACHE_DURATION_MS)) {
            val modified = file.lastModified()
            memCache?.takeIf { it.first == modified }?.let { return@withContext it.second }
            try {
                val json = file.readText()
                val type = TypeToken.getParameterized(List::class.java, StationSearchResult::class.java).type
                val stops: List<StationSearchResult> = gson.fromJson(json, type)
                if (stops.isNotEmpty()) {
                    memCache = modified to stops
                    return@withContext stops
                }
            } catch (e: Exception) {
                android.util.Log.e("StopsRepo", "Failed to read stops from cache", e)
                // Bei Fehler im Cache (z.B. defekte Datei) weiter zum Network-Fallback
            }
        }

        // Von der API abrufen
        try {
            val api = UestraApi.create()
            val stops = api.getAllStops()
            if (stops.isNotEmpty()) {
                val json = gson.toJson(stops)
                file.writeText(json)
                memCache = file.lastModified() to stops
            }
            stops
        } catch (e: Exception) {
            android.util.Log.e("StopsRepo", "Failed to fetch stops", e)
            emptyList()
        }
    }

    /** Steig-ID → Anzeigename (z.B. "Bus 1") für einen Halt; leer, wenn unbekannt/offline. */
    suspend fun platformNames(stopId: String): Map<String, String> =
        getAllStops().firstOrNull { it.id == stopId }
            ?.platforms.orEmpty()
            .mapNotNull { p -> val id = p.id ?: return@mapNotNull null; val n = p.name ?: return@mapNotNull null; id to n }
            .toMap()
}

/** Reichert Abfahrten um den Steig-Namen an (Fallback-Label, wenn /stops den Steig nicht kennt). */
fun List<de.dhde.hannover.departures.widget.api.DepartureItem>.withPlatformNames(names: Map<String, String>): List<de.dhde.hannover.departures.widget.api.DepartureItem> {
    val labels = platformLabels(map { it.platformId }, names)
    return map { it.copy(platformName = it.platformId?.let(labels::get)) }
}
