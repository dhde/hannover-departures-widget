package de.dhde.hannover.departures.widget.widget

import android.content.Context
import android.Manifest
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import androidx.core.content.ContextCompat
import androidx.glance.GlanceId
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionParametersOf
import androidx.glance.appwidget.action.ActionCallback
import com.google.gson.Gson
import de.dhde.hannover.departures.widget.R
import de.dhde.hannover.departures.widget.api.*
import de.dhde.hannover.departures.widget.data.DeparturesCache
import de.dhde.hannover.departures.widget.data.FavoritesRepository
import de.dhde.hannover.departures.widget.data.FilterStateStore
import de.dhde.hannover.departures.widget.data.NearestStationsFinder
import de.dhde.hannover.departures.widget.data.StopCandidate
import de.dhde.hannover.departures.widget.data.StopsRepository
import de.dhde.hannover.departures.widget.data.TimeFormat
import de.dhde.hannover.departures.widget.data.TrackedMessage
import de.dhde.hannover.departures.widget.data.TransportFilter
import de.dhde.hannover.departures.widget.data.shouldResetTabFilter
import de.dhde.hannover.departures.widget.data.WidgetSessionStore
import de.dhde.hannover.departures.widget.data.fetchDepartures
import java.time.Instant
import java.time.Duration
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.collect
import androidx.glance.appwidget.updateAll
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.Priority
import android.os.Looper
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

class RefreshAction : ActionCallback {
    companion object {
        val KEY_FORCE = ActionParameters.Key<Boolean>("force")

        /**
         * Laufender Refresh dieses Prozesses. Ersetzt den früheren reinen DataStore-Guard
         * (isRefreshing + 15-s-TTL): Der blockierte bis zu 15 s JEDEN neuen Refresh – auch
         * den Force-Tipp auf den Spinner und den Abruf nach Stations-/Steigwechsel.
         * Jetzt gilt: neuester Auftrag gewinnt, ein laufender wird abgebrochen.
         */
        private val refreshLock = Any()
        private var refreshJob: Job? = null
        private var refreshStationId: String? = null
        private val refreshGen = java.util.concurrent.atomic.AtomicLong()

        private fun runningRefresh(): Pair<Job, String?>? = synchronized(refreshLock) {
            refreshJob?.takeIf { it.isActive }?.let { it to refreshStationId }
        }

        /** Zentraler Auslöser für Updates, um Kaskaden zu vermeiden */
        suspend fun triggerUpdate(context: Context, isForce: Boolean = false) {
            val repo = FavoritesRepository(context)
            val cache = DeparturesCache(context)
            val session = WidgetSessionStore(context)

            // 1. WICHTIG: UI sofort updaten (z.B. für Tab-Wechsel)
            // Auch wenn wir danach den Netzwerkabruf überspringen,
            // ist die Klick-Aktion (wie Tab-Wechsel) dann schon sichtbar.
            DeparturesWidget.updateIfIdle(context)

            // Läuft schon ein Refresh für dieselbe Station und ist das kein Force → nichts tun
            // (Ticker/Screen-On sollen nicht spammen). Vor dem GPS-Fix prüfen, der kostet bis zu 4 s.
            if (!isForce) {
                val running = runningRefresh()
                if (running != null && running.second == repo.getActiveStationIdNow()) {
                    de.dhde.hannover.departures.widget.debug.DebugLog.log("refresh skipped: already running for ${running.second}")
                    return
                }
            }

            if (session.isGpsModeActive()) {
                findAndSetActiveNearestStation(context)
            }

            val stationId = repo.getActiveStationIdNow()
            val lastUpdatedStr = cache.getLastUpdated(stationId)
            val secondsOld = if (lastUpdatedStr.isNotEmpty()) {
                val lastTime = java.time.Instant.ofEpochMilli(lastUpdatedStr.toLong())
                java.time.Duration.between(lastTime, java.time.Instant.now()).seconds
            } else 999L

            // Drosselung: Nur alle 60s anfragen, außer bei manuellem Force
            de.dhde.hannover.departures.widget.debug.DebugLog.log("stationId=$stationId secondsOld=$secondsOld willFetch=${isForce || secondsOld >= 60}")
            if (!(isForce || secondsOld >= 60)) return

            // Ab hier wird geholt: einen evtl. noch laufenden (alten/anderen) Refresh abbrechen.
            runningRefresh()?.let { (job, oldStation) ->
                de.dhde.hannover.departures.widget.debug.DebugLog.log("refresh: cancel running refresh for $oldStation, start $stationId")
                job.cancel()
            }

            coroutineScope {
                val gen = refreshGen.incrementAndGet()
                val job = launch { fetchAndStore(context, stationId, gen) }
                synchronized(refreshLock) {
                    refreshJob = job
                    refreshStationId = stationId
                }
                job.join()
            }
        }

        private suspend fun fetchAndStore(context: Context, stationId: String, gen: Long) {
            val repo = FavoritesRepository(context)
            val cache = DeparturesCache(context)
            val session = WidgetSessionStore(context)
            val startMs = System.currentTimeMillis()
            // Alten Fehler sofort löschen (im selben Schreibvorgang wie das Flag): er wird
            // nur gesetzt, wenn DIESER neue Versuch tatsächlich scheitert.
            session.startRefreshing()
            cache.updateRefreshTime(stationId)
            DeparturesWidget.updateIfIdle(context)

            try {
                // Wir führen den Netzwerk-Check in einem begrenzten Zeitfenster aus
                val success = kotlinx.coroutines.withTimeoutOrNull(10000) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        // Gewählter Steig → zusätzliche Steig-Abfrage für die volle Abfahrtsliste (siehe fetchDepartures).
                        val platformId = FilterStateStore(context).getPlatformState(stationId)
                        de.dhde.hannover.departures.widget.debug.DebugLog.log("fetchDepartures stationId=$stationId platform=$platformId")
                        val departures = fetchDepartures(context, stationId, platformId)
                        de.dhde.hannover.departures.widget.debug.DebugLog.log("response received: departuresSize=${departures?.size}")
                        if (departures != null) {
                            cache.saveDepartures(stationId, Gson().toJson(departures))

                            // Extract and track messages (keyed by stable id)
                            val msgMap = mutableMapOf<String, TrackedMessage>()
                            departures.forEach { dep ->
                                val types = mutableSetOf<String>()
                                if (dep.isBus) types.add("Bus")
                                if (dep.isTram) types.add("Stadtbahn")
                                if (dep.isSBahn) types.add("S-Bahn")
                                if (dep.isDB) types.add("DB")
                                if (dep.isFernbus) types.add("Fernbus")

                                dep.messageItems.forEach { mi ->
                                    val existing = msgMap[mi.id]
                                    msgMap[mi.id] = TrackedMessage(
                                        id = mi.id,
                                        content = mi.content,
                                        startMillis = mi.startMillis,
                                        transportTypes = (existing?.transportTypes ?: emptySet()) + types
                                    )
                                }
                            }
                            if (msgMap.isNotEmpty()) {
                                repo.trackMessages(msgMap.values.toList())
                            }

                            true // Signal success
                        } else {
                            false
                        }
                    }
                }
                if (success == null && gen == refreshGen.get()) {
                    session.setErrorState(de.dhde.hannover.departures.widget.data.AppLocale.wrap(context).getString(R.string.widget_error_timeout)) // Timeout
                }
            } catch (e: CancellationException) {
                // Glance kann den ActionCallback-Scope bei Widget-Rerender killen.
                // Das ist KEIN Netzwerkfehler — nicht als solcher anzeigen, nur
                // Cancellation-Kontrakt einhalten und weiterreichen.
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                if (gen == refreshGen.get()) session.setErrorState(de.dhde.hannover.departures.widget.data.AppLocale.wrap(context).getString(R.string.widget_error_connection))
            } finally {
                // NonCancellable: wurde der Scope abgebrochen (Glance-Kill oder neuer Refresh),
                // würde jeder suspend-Aufruf hier sofort werfen → Flag bliebe hängen und der
                // Spinner drehte bis zur 15-s-TTL weiter.
                withContext(NonCancellable) {
                    // Nur der jüngste Refresh räumt das Flag ab – sonst würde ein abgebrochener
                    // alter Refresh den Spinner des neuen ausschalten.
                    if (gen == refreshGen.get()) {
                        session.setRefreshing(false)
                    }
                    de.dhde.hannover.departures.widget.debug.DebugLog.log(
                        "refresh done: stationId=$stationId gen=$gen ${System.currentTimeMillis() - startMs}ms"
                    )
                    DeparturesWidget.updateIfIdle(context)
                }
            }
        }
    }

    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters
    ) {
        val isForce = parameters[KEY_FORCE] ?: false
        triggerUpdate(context, isForce)
    }
}

class ChangeTabAction : ActionCallback {
    companion object {
        val KEY_TAB = ActionParameters.Key<String>("tab")
    }

    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters
    ) {
        val targetTab = TransportFilter.fromStorage(parameters[KEY_TAB])
        val filters = FilterStateStore(context)
        val repo = FavoritesRepository(context)
        val stationId = repo.getActiveStationIdNow()
        val uniqueId = repo.getActiveFavoriteUniqueIdNow()

        val currentTab = filters.getTabState(stationId)
        val newTab = if (currentTab == targetTab) TransportFilter.ALL else targetTab

        filters.setTabState(stationId, newTab)
        if (uniqueId != null) {
            repo.setFavoriteTransportFilter(uniqueId, newTab)
        }

        // triggerUpdate zeichnet als Erstes neu (sofortiges Feedback) und bestimmt im
        // GPS-Modus selbst die nächste Haltestelle – früher lief der GPS-Fix hier doppelt.
        RefreshAction.triggerUpdate(context)
    }
}

class ChangeStationAction : ActionCallback {
    companion object {
        val KEY_TARGET_INDEX = ActionParameters.Key<Int>("targetIndex")
        val KEY_CYCLE_REMAINING = ActionParameters.Key<Boolean>("cycleRemaining")
    }

    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters
    ) {
        val repo = FavoritesRepository(context)
        val currentId = repo.getActiveFavoriteUniqueIdNow() ?: repo.getActiveStationIdNow()
        val favorites = repo.getFavoritesNow()

        val targetIndex = parameters[KEY_TARGET_INDEX]
        val cycleRemaining = parameters[KEY_CYCLE_REMAINING] ?: false

        if (favorites.isNotEmpty()) {
            if (targetIndex != null && targetIndex in favorites.indices) {
                val fav = favorites[targetIndex]
                repo.setActiveStation(fav.safeUniqueId, fav.name)
            } else if (cycleRemaining) {
                val maxFavorites = repo.maxFavoritesFlow.first()
                val maxFavRows = repo.maxFavRowsFlow.first()
                val maxVisible = maxFavorites * maxFavRows
                if (favorites.size > maxVisible) {
                    var currentIndex = favorites.indexOfFirst { it.safeUniqueId == currentId }
                    if (currentIndex < maxVisible) {
                        currentIndex = maxVisible
                    } else {
                        currentIndex++
                        if (currentIndex >= favorites.size) currentIndex = maxVisible
                    }
                    val fav = favorites[currentIndex]
                    repo.setActiveStation(fav.safeUniqueId, fav.name)
                }
            } else {
                val currentIndex = favorites.indexOfFirst { it.safeUniqueId == currentId }
                val nextIndex = (currentIndex + 1) % favorites.size
                val nextFav = favorites[nextIndex]
                repo.setActiveStation(nextFav.safeUniqueId, nextFav.name)
            }

            WidgetSessionStore(context).setGpsMode(false)
            RefreshAction.triggerUpdate(context)
        }
    }
}

class ChangePlatformAction : ActionCallback {
    companion object {
        val KEY_PLATFORM = ActionParameters.Key<String>("platform")
    }

    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters
    ) {
        val targetPlatform = parameters[KEY_PLATFORM]?.takeIf { it.isNotBlank() }
        val filters = FilterStateStore(context)
        val repo = FavoritesRepository(context)
        val stationId = repo.getActiveStationIdNow()
        val uniqueId = repo.getActiveFavoriteUniqueIdNow()

        // Erneutes Tippen auf den aktiven Steig hebt den Filter auf.
        val currentPlatform = filters.getPlatformState(stationId)
        val newPlatform = if (currentPlatform == targetPlatform) null else targetPlatform

        filters.setPlatformState(stationId, newPlatform)
        if (uniqueId != null) {
            repo.setFavoritePlatformFilter(uniqueId, newPlatform)
        }

        // force: neuer Steig braucht die eigene Steig-Abfrage (volle Abfahrtsliste), nicht den 60-s-Cache.
        RefreshAction.triggerUpdate(context, isForce = true)
    }
}

/** Öffnet die Steig-Auswahl im Widget (wenn nicht alle Steig-Chips in die Breite passen). */
class OpenPlatformPickerAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        WidgetSessionStore(context).setPlatformPickerOpen(true)
        DeparturesWidget.updateIfIdle(context)
    }
}

class ClosePlatformPickerAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        WidgetSessionStore(context).setPlatformPickerOpen(false)
        DeparturesWidget.updateIfIdle(context)
    }
}

/** Wählt in der Steig-Auswahl einen Steig (leerer Wert = alle) und schließt die Auswahl. */
class PickPlatformAction : ActionCallback {
    companion object {
        val KEY_PLATFORM = ActionParameters.Key<String>("platform")
    }

    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val platform = parameters[KEY_PLATFORM]?.takeIf { it.isNotBlank() }
        val filters = FilterStateStore(context)
        val repo = FavoritesRepository(context)
        val stationId = repo.getActiveStationIdNow()
        filters.setPlatformState(stationId, platform)
        repo.getActiveFavoriteUniqueIdNow()?.let { repo.setFavoritePlatformFilter(it, platform) }
        WidgetSessionStore(context).setPlatformPickerOpen(false)
        // Neuer Steig → eigene Steig-Abfrage für die volle Abfahrtsliste.
        RefreshAction.triggerUpdate(context, isForce = true)
    }
}

class ToggleTimeDisplayAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters
    ) {
        val session = WidgetSessionStore(context)
        val current = session.getTimeDisplayMode()
        val nextMode = if (current == TimeFormat.MODE_MIN) TimeFormat.MODE_CLOCK else TimeFormat.MODE_MIN
        session.setTimeDisplayMode(nextMode)
        // Nur API-Refresh auslösen, wenn der Nutzer es aktiviert hat (Default: AUS)
        val autoRefresh = FavoritesRepository(context).getAutoRefreshOnInteractionNow()
        if (autoRefresh) {
            RefreshAction.triggerUpdate(context)
        } else {
            // Nur Widget-Redraw ohne API-Aufruf (laufende Session reagiert selbst auf den Flow)
            DeparturesWidget.updateIfIdle(context)
        }
    }
}

/**
 * Bestmögliche Position: fordert AKTIV einen frischen Fix via FusedLocationProviderClient an
 * (mit Timeout), fällt sonst auf den zuletzt bekannten Standort über mehrere Provider zurück.
 * Der bisherige getLastKnownLocation(PASSIVE_PROVIDER) lieferte oft null (PASSIVE ortet nie selbst).
 */
suspend fun getBestLocation(context: Context): Location? {
    val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
    if (!fine && !coarse) return null

    val fused = LocationServices.getFusedLocationProviderClient(context)
    val now = System.currentTimeMillis()
    val fastPathMaxAgeMs = 30_000L
    val maxAgeMs = 60_000L

    // 1) Fast-Path: Play-Services-Cache. Meist Millisekunden.
    val cached = try {
        suspendCancellableCoroutine<Location?> { cont ->
            fused.lastLocation
                .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                .addOnFailureListener { if (cont.isActive) cont.resume(null) }
                .addOnCanceledListener { if (cont.isActive) cont.resume(null) }
        }
    } catch (e: SecurityException) { null } catch (e: Exception) { null }
    de.dhde.hannover.departures.widget.debug.DebugLog.log(
        "getBestLocation cached: ${cached?.let { "age=${now - it.time}ms acc=${it.accuracy}m" } ?: "null"}"
    )
    if (cached != null && now - cached.time <= fastPathMaxAgeMs) return cached

    // 2) Aktiver One-Shot-Fix (getCurrentLocation ist die dafür gedachte Play-Services-API).
    // Immer HIGH_ACCURACY — bei nur COARSE-Berechtigung fällt Android intern automatisch
    // auf BALANCED zurück, sonst bekommen wir den bestmöglichen Fix.
    val active = try {
        withTimeoutOrNull(4000) {
            suspendCancellableCoroutine<Location?> { cont ->
                val token = com.google.android.gms.tasks.CancellationTokenSource()
                fused.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, token.token)
                    .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                    .addOnFailureListener { if (cont.isActive) cont.resume(null) }
                    .addOnCanceledListener { if (cont.isActive) cont.resume(null) }
                cont.invokeOnCancellation { token.cancel() }
            }
        }
    } catch (e: SecurityException) { null } catch (e: Exception) { null }
    de.dhde.hannover.departures.widget.debug.DebugLog.log(
        "getBestLocation active: ${active?.let { "age=${now - it.time}ms acc=${it.accuracy}m" } ?: "null (timeout/error)"}"
    )
    if (active != null && now - active.time <= maxAgeMs) return active

    // 3) Letzter Fallback: LocationManager-Provider (falls Play Services zickt).
    val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
    val lastKnown = providers.mapNotNull { p ->
        try { lm.getLastKnownLocation(p) } catch (e: SecurityException) { null }
    }.maxByOrNull { it.time }
    return listOfNotNull(active, lastKnown).maxByOrNull { it.time }
}

/** Gibt zurück, ob die aktive Station wirklich gewechselt wurde. */
suspend fun findAndSetActiveNearestStation(context: Context): Boolean {
    val lastLoc = getBestLocation(context) ?: return false

    val stopsRepo = StopsRepository(context)
    val allStops = stopsRepo.getAllStops()
    if (allStops.isEmpty()) return false

    val repo = FavoritesRepository(context)
    val currentStationId = repo.getActiveStationIdNow()
    val filters = FilterStateStore(context)
    val currentTabState = filters.getTabState(currentStationId)

    val stopsWithCoords = allStops.filter { stop ->
        if (stop.lat == null || stop.lon == null) return@filter false
        val platforms = stop.platforms
        when (currentTabState) {
            TransportFilter.BUS -> platforms.isNullOrEmpty() || platforms.any { it.isBus }
            TransportFilter.TRAM -> platforms.isNullOrEmpty() || platforms.any { it.isTram }
            else -> true
        }
    }

    var nearestStop: StationSearchResult? = null
    var minDistance = Float.MAX_VALUE
    val results = FloatArray(1)

    for (stop in stopsWithCoords) {
        Location.distanceBetween(lastLoc.latitude, lastLoc.longitude, stop.lat!!, stop.lon!!, results)
        if (results[0] < minDistance) {
            minDistance = results[0]
            nearestStop = stop
        }
    }

    // Nur bei echtem Stationswechsel umschalten (sonst setzt setActiveStation die
    // Filter bei jedem Refresh zurück). Den aktiven Verkehrsmittel-Filter aus dem
    // GPS-Modus auf den neuen Halt übernehmen: er hat ja gerade bestimmt, welcher
    // Halt überhaupt gewählt wurde (z.B. „Bahn" → nächste Bahn-Haltestelle).
    // setActiveStation hätte den Filter sonst auf den Favoriten-Default (meist ALL)
    // zurückgesetzt → Filter wäre bei jedem Refresh wieder rausgesprungen.
    // Steig wird beim Stationswechsel zurückgesetzt (halt-spezifisch).
    // Den Favoriten-Linienfilter blendet die Anzeige im GPS-Modus aus (siehe
    // gpsModeActive im Render).
    return if (nearestStop != null && nearestStop.id != currentStationId) {
        repo.setActiveStation(nearestStop.id, nearestStop.name)
        filters.setTabState(nearestStop.id, currentTabState)
        filters.setPlatformState(nearestStop.id, null)
        de.dhde.hannover.departures.widget.debug.DebugLog.log(
            "findAndSetActiveNearestStation: switched ${currentStationId} -> ${nearestStop.id} (${nearestStop.name}, ${minDistance.toInt()}m)"
        )
        true
    } else {
        de.dhde.hannover.departures.widget.debug.DebugLog.log(
            "findAndSetActiveNearestStation: no station change (nearest=${nearestStop?.name ?: "null"}, ${minDistance.toInt()}m)"
        )
        false
    }
}

class OpenPickerAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters
    ) {
        val session = WidgetSessionStore(context)
        val favRepo = FavoritesRepository(context)
        val stopsRepo = StopsRepository(context)
        val filters = FilterStateStore(context)
        val currentStationId = favRepo.getActiveStationIdNow()
        val globalFilter = filters.getTabState(currentStationId)

        de.dhde.hannover.departures.widget.debug.DebugLog.log(
            "[picker] open: nearestCount=? stationFilter=$globalFilter (Picker startet mit ALL) gpsActiveBefore=${session.isGpsModeActive()}"
        )

        val loc = getBestLocation(context)
        val count = favRepo.getNearestCountNow()
        de.dhde.hannover.departures.widget.debug.DebugLog.log(
            "[picker] fix: ${loc?.let { "age=${System.currentTimeMillis() - it.time}ms acc=${it.accuracy}m" } ?: "null (timeout/error)"}"
        )

        val candidates: List<StopCandidate> = if (loc != null) {
            val allStops = stopsRepo.getAllStops()
            de.dhde.hannover.departures.widget.debug.DebugLog.log(
                "[picker] finder: stopsInCache=${allStops.size} count=$count filter=ALL"
            )
            // Picker startet immer ungefiltert – der Tab-Filter der aktiven Station
            // (z. B. Tram) würde sonst reine Bushalte in der Umgebung verstecken.
            NearestStationsFinder.findNearestStops(
                stops = allStops,
                userLat = loc.latitude,
                userLon = loc.longitude,
                count = count,
                transportFilter = null
            )
        } else {
            emptyList()
        }

        de.dhde.hannover.departures.widget.debug.DebugLog.log(
            "[picker] candidates: n=${candidates.size} first=${candidates.firstOrNull()?.let { "${it.name}@${it.distanceM}m" } ?: "-"}"
        )

        val json = if (candidates.isEmpty()) null else Gson().toJson(candidates)
        session.openPicker(
            lat = loc?.latitude, lon = loc?.longitude,
            candidatesJson = json,
            filterOverride = "ALL",
            prevFilter = when (globalFilter) {
                TransportFilter.BUS -> "BUS"
                TransportFilter.TRAM -> "TRAM"
                else -> null
            },
            openedAt = System.currentTimeMillis()
        )

        PickerAutoCloseAlarm.schedule(context)
        PickerScreenOffCloser.arm(context)
        DeparturesWidget.updateIfIdle(context)
    }
}

class PickCandidateAction : ActionCallback {
    companion object {
        val KEY_STOP_ID = ActionParameters.Key<String>("stopId")
        val KEY_STOP_NAME = ActionParameters.Key<String>("stopName")
        /** Verkehrsmittel des Kandidaten, kommagetrennt ("BUS,TRAM"). */
        val KEY_STOP_TYPES = ActionParameters.Key<String>("stopTypes")
    }

    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters
    ) {
        val session = WidgetSessionStore(context)
        val favRepo = FavoritesRepository(context)
        val filters = FilterStateStore(context)

        val stopId = parameters[KEY_STOP_ID] ?: return
        val stopName = parameters[KEY_STOP_NAME] ?: stopId
        val types = parameters[KEY_STOP_TYPES].orEmpty().split(',').filter { it.isNotBlank() }
        val resetFilter = shouldResetTabFilter(filters.getTabState(stopId), types)

        de.dhde.hannover.departures.widget.debug.DebugLog.log(
            "[picker] pick: stopId=$stopId types=$types resetTabFilter=$resetFilter"
        )

        favRepo.setActiveStation(stopId, stopName)
        if (resetFilter) {
            filters.setTabState(stopId, TransportFilter.ALL)
        }
        filters.setPlatformState(stopId, null)
        session.setGpsMode(false)
        session.clearPickerState()
        PickerAutoCloseAlarm.cancel(context)
        PickerScreenOffCloser.disarm(context)

        RefreshAction.triggerUpdate(context)
    }
}


class SetPickerFilterAction : ActionCallback {
    companion object {
        val KEY_FILTER = ActionParameters.Key<String>("filter")
    }

    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters
    ) {
        val filter = parameters[KEY_FILTER] ?: "ALL"
        val session = WidgetSessionStore(context)
        val favRepo = FavoritesRepository(context)
        val filters = FilterStateStore(context)
        val stopsRepo = StopsRepository(context)

        de.dhde.hannover.departures.widget.debug.DebugLog.log(
            "[picker] setFilter: -> $filter"
        )
        session.setPickerFilterOverride(filter)

        // Kandidaten mit neuem effektiven Filter neu berechnen (KEIN neuer GPS-Fix)
        val loc = session.getPickerLocation()
        if (loc != null) {
            val stationId = favRepo.getActiveStationIdNow()
            val globalFilter = filters.getTabState(stationId)
            val effectiveFilter: TransportFilter? = when (filter) {
                "BUS"  -> TransportFilter.BUS
                "TRAM" -> TransportFilter.TRAM
                "ALL"  -> null
                else   -> if (globalFilter == TransportFilter.ALL) null else globalFilter
            }
            val count = favRepo.getNearestCountNow()
            val allStops = stopsRepo.getAllStops()
            val newCandidates = NearestStationsFinder.findNearestStops(
                stops = allStops,
                userLat = loc.first, userLon = loc.second,
                count = count, transportFilter = effectiveFilter
            )
            // Leeres Ergebnis als "[]" speichern (nicht null), damit der Picker
            // "Keine Stationen für diesen Filter" statt "Standort nicht verfügbar" zeigt.
            session.setPickerCandidatesJson(Gson().toJson(newCandidates))
            de.dhde.hannover.departures.widget.debug.DebugLog.log(
                "[picker] setFilter recomputed: n=${newCandidates.size} effectiveFilter=${effectiveFilter ?: "ALL"}"
            )
        }

        DeparturesWidget.updateIfIdle(context)
    }
}

class EnableAutoFollowAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters
    ) {
        val session = WidgetSessionStore(context)
        de.dhde.hannover.departures.widget.debug.DebugLog.log("[picker] enableAutoFollow")
        session.setGpsMode(true)
        session.clearPickerState()
        PickerAutoCloseAlarm.cancel(context)
        PickerScreenOffCloser.disarm(context)
        RefreshAction.triggerUpdate(context)
    }
}

class ClosePickerAction : ActionCallback {
    override suspend fun onAction(
        context: Context,
        glanceId: GlanceId,
        parameters: ActionParameters
    ) {
        de.dhde.hannover.departures.widget.debug.DebugLog.log("[picker] close (user)")
        WidgetSessionStore(context).clearPickerState()
        PickerAutoCloseAlarm.cancel(context)
        PickerScreenOffCloser.disarm(context)
        DeparturesWidget.updateIfIdle(context)
    }
}
