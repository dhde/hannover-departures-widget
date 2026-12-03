package de.dhde.hannover.departures.widget.widget

import de.dhde.hannover.departures.widget.data.hiddenMessagesByLine
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.first
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.ColorFilter
import androidx.glance.action.actionParametersOf
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.*
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.items
import androidx.glance.text.*
import androidx.glance.unit.ColorProvider
import androidx.glance.appwidget.cornerRadius
import androidx.glance.action.ActionParameters
import de.dhde.hannover.departures.widget.debug.DebugLog
import androidx.glance.appwidget.appWidgetBackground
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import de.dhde.hannover.departures.widget.api.DepartureItem
import de.dhde.hannover.departures.widget.api.FlatDeparture
import de.dhde.hannover.departures.widget.api.toFlatRows
import de.dhde.hannover.departures.widget.api.UestraApi
import de.dhde.hannover.departures.widget.data.PlatformOption
import de.dhde.hannover.departures.widget.data.availablePlatforms
import de.dhde.hannover.departures.widget.data.effectivePlatform
import de.dhde.hannover.departures.widget.data.platformMatches
import de.dhde.hannover.departures.widget.data.platformChipsFit
import de.dhde.hannover.departures.widget.data.lineColor
import de.dhde.hannover.departures.widget.data.PLATFORM_CHIP_GAP_DP
import de.dhde.hannover.departures.widget.data.PLATFORM_CHIP_PADDING_DP
import de.dhde.hannover.departures.widget.data.FavoriteStation
import de.dhde.hannover.departures.widget.data.FavoritesRepository
import de.dhde.hannover.departures.widget.data.DeparturesCache
import de.dhde.hannover.departures.widget.data.FilterStateStore
import de.dhde.hannover.departures.widget.data.WidgetSessionStore
import de.dhde.hannover.departures.widget.data.TransportFilter
import de.dhde.hannover.departures.widget.data.TimeFormat
import de.dhde.hannover.departures.widget.data.filterMessages
import de.dhde.hannover.departures.widget.api.LineMessages
import de.dhde.hannover.departures.widget.ui.UestraColors
import de.dhde.hannover.departures.widget.data.DEFAULT_STATION_ID
import de.dhde.hannover.departures.widget.widget.RefreshAction
import de.dhde.hannover.departures.widget.widget.ChangeTabAction
import de.dhde.hannover.departures.widget.widget.ToggleTimeDisplayAction
import de.dhde.hannover.departures.widget.widget.ChangeStationAction
import de.dhde.hannover.departures.widget.widget.ChangePlatformAction
import de.dhde.hannover.departures.widget.widget.OpenPlatformPickerAction
import de.dhde.hannover.departures.widget.widget.ClosePlatformPickerAction
import de.dhde.hannover.departures.widget.widget.PickPlatformAction
import de.dhde.hannover.departures.widget.widget.OpenPickerAction
import de.dhde.hannover.departures.widget.widget.PickCandidateAction
import de.dhde.hannover.departures.widget.widget.SetPickerFilterAction
import de.dhde.hannover.departures.widget.widget.ClosePickerAction
import de.dhde.hannover.departures.widget.widget.EnableAutoFollowAction
import de.dhde.hannover.departures.widget.data.StopCandidate
import java.time.Instant
import java.time.Duration
import de.dhde.hannover.departures.widget.R
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Intent
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.CircularProgressIndicator

/** Ergebnis des Abfahrts-Filters: gefilterte Abfahrten und die tatsächlich gezeigten Zeilen. */
/** Beschriftung des Listen-Buttons hinter den Steig-Chips. */
internal const val LIST_CHIP_LABEL = "▾"

internal data class VisibleDepartures(
    val filtered: List<FlatDeparture>,
    /** Hauptabfahrt + gruppierte Folgeabfahrten, chronologisch und auf maxRows begrenzt. */
    val rows: List<Pair<FlatDeparture, List<FlatDeparture>>>,
    /** Anwählbare Steige (nach Typ-/Tab-/Linienfilter, vor dem Steigfilter). */
    val platforms: List<PlatformOption> = emptyList(),
    /** Tatsächlich angewandter Steig (null = alle), siehe [effectivePlatform]. */
    val activePlatform: String? = null
)

/**
 * Filter (Verkehrsmittel, Linien-Favorit, Tab, Steig, Zeit), Gruppierung und
 * maxRows-Begrenzung der Widget-Liste. Wird auch für den Ticker genutzt, damit der
 * Takt sich an genau den sichtbaren Zeilen orientiert.
 */
internal fun visibleDepartures(
    flatDepartures: List<FlatDeparture>,
    transportFilters: Set<String>,
    favorites: List<FavoriteStation>,
    activeFavUniqueId: String?,
    gpsModeActive: Boolean,
    tabState: TransportFilter,
    platformState: String?,
    groupDepartures: Boolean,
    maxGroupedDepartures: Int,
    maxRows: Int
): VisibleDepartures {
    val prefiltered = flatDepartures.filter {
        val isAnyTypeExcluded = transportFilters.size < 5
        val globalTypeMatch = when {
            it.isFernbus -> "Fernbus" in transportFilters
            it.isDB -> "DB" in transportFilters
            it.isBus -> "Bus" in transportFilters
            it.isTram -> "Stadtbahn" in transportFilters
            it.isSBahn -> "S-Bahn" in transportFilters
            else -> !isAnyTypeExcluded
        }
        if (!globalTypeMatch) return@filter false

        // Stations-spezifischer Linien-Filter (nach uniqueId des aktiven Duplikats).
        // Im GPS-Modus bewusst ignorieren: der nächste Halt wird ungefiltert gezeigt,
        // auch wenn er zufällig als Favorit mit Linienfilter gespeichert ist.
        val currentFav = if (gpsModeActive) null else favorites.find { fav -> fav.safeUniqueId == activeFavUniqueId }
        val linesFilter = currentFav?.filteredLines
        if (linesFilter != null && it.lineShort !in linesFilter) return@filter false

        val typeMatch = when (tabState) {
            TransportFilter.BUS -> it.isBus
            TransportFilter.TRAM -> it.isTram
            else -> true
        }
        typeMatch
    }
    // Zeit-Filter: Abgefahrene Abfahrten ausblenden (wie in App-Vorschau)
    .filter { TimeFormat.isStillVisible(it.departureTime) }

    // Steig-Filter: nur Steige anbieten, die nach den übrigen Filtern noch vorkommen.
    val platforms = availablePlatforms(prefiltered)
    val activePlatform = effectivePlatform(platformState, platforms)
    val filtered = prefiltered.filter { platformMatches(it.platformId, activePlatform) }

    // Gruppieren der Abfahrten
    val groupedList = mutableListOf<Pair<FlatDeparture, List<FlatDeparture>>>()
    if (groupDepartures) {
        val groupedMap = mutableMapOf<String, MutableList<FlatDeparture>>()
        for (dep in filtered) {
            val key = "${dep.lineShort}|${dep.destination}"
            groupedMap.getOrPut(key) { mutableListOf() }.add(dep)
        }
        for (group in groupedMap.values) {
            val mainDep = group.first()
            val subDeps = group.drop(1).take(maxGroupedDepartures)
            groupedList.add(mainDep to subDeps)
        }
        // WICHTIG: Nach der Gruppierung wieder chronologisch sortieren!
        groupedList.sortBy { it.first.departureTime }
    } else {
        for (dep in filtered) {
            groupedList.add(dep to emptyList())
        }
    }

    val rows = if (maxRows >= 15) groupedList else groupedList.take(maxRows)
    return VisibleDepartures(filtered, rows, platforms, activePlatform)
}

object WidgetTicker {
    /** Nur für das Debug-Log: Wechsel zwischen Minuten- und 10-s-Takt melden, nicht jeden Tick. */
    @Volatile private var lastWasFast = false

    /**
     * Plant den nächsten Widget-Tick (RTC, ohne Wakeup).
     *
     * @param nextDepartureIso nächste sichtbare Abfahrt (erste gezeigte Zeile)
     * @param fastTick die Hauptzeit zeigt Sekunden (siehe [TimeFormat.showsSeconds])
     */
    fun scheduleNextTick(context: Context, nextDepartureIso: String?, fastTick: Boolean) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, DeparturesWidgetReceiver::class.java).apply {
            action = "de.dhde.hannover.departures.widget.TICK"
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context, 0, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val now = System.currentTimeMillis()
        val nextMinute = now + (60000L - (now % 60000L))

        var targetTime = nextMinute
        var isFast = false
        val depMillis = try {
            nextDepartureIso?.let { java.time.Instant.parse(it).toEpochMilli() }
        } catch (_: Exception) { null }
        if (depMillis != null) {
            if (fastTick) {
                // Smart Ticker: In den letzten 2 Minuten vor der nächsten Abfahrt (inkl. der
                // 10 s Nachlauf) alle 10 s neu zeichnen, damit die Sekundenanzeige stimmt.
                val diffSec = (depMillis - now) / 1000L
                if (diffSec in -10..120) {
                    targetTime = minOf(now + 10_000L, nextMinute)
                    isFast = true
                }
            } else {
                // Ohne Sekundenanzeige reicht der Minutentakt – außer die Abfahrt
                // verschwindet (10 s nach Abfahrt) vor der nächsten vollen Minute.
                val vanishAt = depMillis + 10_000L
                if (vanishAt in (now + 1)..<nextMinute) targetTime = vanishAt
            }
        }

        if (isFast != lastWasFast) {
            lastWasFast = isFast
            DebugLog.log("[ticker] fast mode ${if (isFast) "on" else "off"}")
        }
        alarmManager.setWindow(AlarmManager.RTC, targetTime, 1000L, pendingIntent)
    }
    fun cancelTick(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, DeparturesWidgetReceiver::class.java).apply {
            action = "de.dhde.hannover.departures.widget.TICK"
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context, 0, intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pendingIntent != null) alarmManager.cancel(pendingIntent)
    }
}

/**
 * Eigener One-Shot-Alarm für den Picker-Auto-Close. Unabhängig vom Minuten-Ticker,
 * der nur bei vorhandenen Departures läuft und dessen Kette reißen kann, wenn das
 * Widget zwischen Ticks nicht re-rendert.
 */
object PickerAutoCloseAlarm {
    const val ACTION = "de.dhde.hannover.departures.widget.PICKER_AUTOCLOSE"
    const val TIMEOUT_MS = 60_000L

    private fun pendingIntent(context: Context, flags: Int): PendingIntent? {
        val intent = Intent(context, DeparturesWidgetReceiver::class.java).apply {
            action = ACTION
        }
        return PendingIntent.getBroadcast(context, 1, intent, flags or PendingIntent.FLAG_IMMUTABLE)
    }

    fun schedule(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = pendingIntent(context, PendingIntent.FLAG_UPDATE_CURRENT) ?: return
        // Inexact: Android verzögert wegen app_standby um bis zu ~45s.
        // Fürs zuverlässige Schließen sorgt der PickerScreenOffCloser bei Screen-Off.
        alarmManager.setWindow(
            AlarmManager.RTC,
            System.currentTimeMillis() + TIMEOUT_MS,
            1000L,
            pi
        )
    }

    fun cancel(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = pendingIntent(context, PendingIntent.FLAG_NO_CREATE) ?: return
        alarmManager.cancel(pi)
    }
}

class DeparturesWidget : GlanceAppWidget() {
    companion object {
        private val gson = Gson()

        /** Anzahl aktiver Kompositionen (eine pro gerenderter Größe) in diesem Prozess. */
        private val activeCompositions = java.util.concurrent.atomic.AtomicInteger(0)

        /** true, solange eine Glance-Session läuft – dann reagiert sie selbst auf DataStore-Änderungen. */
        val isSessionActive: Boolean get() = activeCompositions.get() > 0

        /**
         * Neuzeichnen nur anstoßen, wenn KEINE Session läuft. In einer laufenden Session
         * recomposed Glance schon über die beobachteten Flows; ein zusätzliches updateAll()
         * schickte die RemoteViews ein zweites Mal an den Launcher (gemessen: 2 Updates pro Klick,
         * ~100–150 ms auseinander → sichtbares Hakeln).
         */
        suspend fun updateIfIdle(context: Context) {
            if (!isSessionActive) DeparturesWidget().updateAll(context)
        }
    }

    // Exact: LocalSize liefert die echte Widget-Breite (für die Steig-Chips, siehe FilterSegmentedRow).
    override val sizeMode = SizeMode.Exact

    // Wir verzichten komplett auf GlanceStateDefinition, um den 
    // Bug-behafteten updateAppWidgetState-Mechanismus zu umgehen.

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val cache = DeparturesCache(context)
        val filters = FilterStateStore(context)
        val session = WidgetSessionStore(context)
        val repo = FavoritesRepository(context)

        // Android 8–12: Context mit gewählter App-Sprache für alle getString-Aufrufe im Widget.
        val localized = de.dhde.hannover.departures.widget.data.AppLocale.wrap(context)

        // Startwerte VOR provideContent einmal lesen (DataStore hält sie danach im Speicher).
        // Sonst rendert die erste Komposition nach jedem Session-Start (= erster Klick nach
        // ein paar Sekunden Pause) mit Platzhaltern ("MIN", "[]", „Lädt…") und danach jeder
        // nachtröpfelnde echte Wert erneut → gemessen 3 RemoteViews-Updates / ~1,4 s pro Klick.
        val t0 = System.currentTimeMillis()
        val initStationId = repo.activeStationId.first() ?: DEFAULT_STATION_ID
        val initMaxFavorites = repo.maxFavoritesFlow.first()
        val initMaxFavRows = repo.maxFavRowsFlow.first()
        val initMaxRows = repo.maxRowsFlow.first()
        val initFavorites = repo.favoritesFlow.first()
        val initStationName = repo.effectiveStationName.first()
        val initActiveFavUniqueId = repo.activeFavoriteUniqueId.first()
        val initTabState = filters.getTabStateFlow(initStationId).first()
        val initPlatformState = filters.getPlatformStateFlow(initStationId).first()
        val initGpsMode = session.getGpsModeFlow().first()
        val initTimeDisplayMode = session.getTimeDisplayModeFlow().first()
        val initLastTickTs = session.lastTickTsFlow().first()
        val initCachedJson = cache.getDeparturesJsonFlow(initStationId).first()
        val initLastUpdated = cache.getLastUpdatedFlow(initStationId).first()
        val initErrorState = session.getErrorStateFlow().first()
        val initIsRefreshing = session.isRefreshingFlow().first()
        val initPickerMode = session.pickerModeFlow().first()
        val initPlatformPickerOpen = session.platformPickerOpenFlow().first()
        val initPickerCandidates = session.pickerCandidatesFlow().first()
        val initPickerFilterOverride = session.pickerFilterOverrideFlow().first()
        val initPickerPrevFilter = session.pickerPrevFilterFlow().first()
        val initTransportFilters = repo.transportTypesFlow.first()
        val initIgnoredMessages = repo.ignoredMessagesFlow.first()
        val initFavoritesHeight = repo.favoritesHeightFlow.first()
        val initFilterHeight = repo.filterHeightFlow.first()
        val initGroupDepartures = repo.groupDeparturesFlow.first()
        val initMaxGroupedDepartures = repo.maxGroupedDeparturesFlow.first()
        val initGroupedFontSize = repo.groupedFontSizeFlow.first()
        val initCountdownFormat = repo.countdownFormatFlow.first()
        val initClockFormat = repo.clockFormatFlow.first()
        DebugLog.log("[render] session start, initial state read in ${System.currentTimeMillis() - t0}ms")

        // Flows, die per Funktionsaufruf entstehen, nur einmal (bzw. pro Station) erzeugen –
        // ein neues Flow-Objekt pro Recomposition startet jeden Collector neu.
        val gpsModeFlow = session.getGpsModeFlow()
        val timeDisplayModeFlow = session.getTimeDisplayModeFlow()
        val lastTickTsFlow = session.lastTickTsFlow()
        val errorStateFlow = session.getErrorStateFlow()
        val isRefreshingFlow = session.isRefreshingFlow()
        val pickerModeFlow = session.pickerModeFlow()
        val platformPickerOpenFlow = session.platformPickerOpenFlow()
        val pickerCandidatesFlow = session.pickerCandidatesFlow()
        val pickerFilterOverrideFlow = session.pickerFilterOverrideFlow()
        val pickerPrevFilterFlow = session.pickerPrevFilterFlow()

        provideContent {
          androidx.compose.runtime.CompositionLocalProvider(LocalContext provides localized) {
            val stationIdState by repo.activeStationId.collectAsState(initial = initStationId)
            val stationId = stationIdState ?: DEFAULT_STATION_ID

            val maxFavorites by repo.maxFavoritesFlow.collectAsState(initial = initMaxFavorites)
            val maxFavRows by repo.maxFavRowsFlow.collectAsState(initial = initMaxFavRows)
            val maxRows by repo.maxRowsFlow.collectAsState(initial = initMaxRows)

            val favorites by repo.favoritesFlow.collectAsState(initial = initFavorites)

            val stationNameState by repo.effectiveStationName.collectAsState(initial = initStationName)
            val stationName = stationNameState
            val activeFavUniqueId by repo.activeFavoriteUniqueId.collectAsState(initial = initActiveFavUniqueId)

            val tabStateFlow = remember(stationId) { filters.getTabStateFlow(stationId) }
            val platformStateFlow = remember(stationId) { filters.getPlatformStateFlow(stationId) }
            val cachedJsonFlow = remember(stationId) { cache.getDeparturesJsonFlow(stationId) }
            val lastUpdatedFlow = remember(stationId) { cache.getLastUpdatedFlow(stationId) }

            val tabState by tabStateFlow.collectAsState(initial = initTabState)
            val platformState by platformStateFlow.collectAsState(initial = initPlatformState)
            val gpsModeActive by gpsModeFlow.collectAsState(initial = initGpsMode)
            val timeDisplayMode by timeDisplayModeFlow.collectAsState(initial = initTimeDisplayMode)
            val lastTickTs by lastTickTsFlow.collectAsState(initial = initLastTickTs)

            val cachedJson by cachedJsonFlow.collectAsState(initial = initCachedJson)
            val lastUpdated by lastUpdatedFlow.collectAsState(initial = initLastUpdated)

            val errorState by errorStateFlow.collectAsState(initial = initErrorState)
            val isRefreshing by isRefreshingFlow.collectAsState(initial = initIsRefreshing)

            val pickerMode by pickerModeFlow.collectAsState(initial = initPickerMode)
            val platformPickerOpen by platformPickerOpenFlow.collectAsState(initial = initPlatformPickerOpen)
            val pickerCandidatesJson by pickerCandidatesFlow.collectAsState(initial = initPickerCandidates)
            val pickerFilterOverride by pickerFilterOverrideFlow.collectAsState(initial = initPickerFilterOverride)
            val pickerPrevFilter by pickerPrevFilterFlow.collectAsState(initial = initPickerPrevFilter)
            val transportFilters by repo.transportTypesFlow.collectAsState(initial = initTransportFilters)
            val ignoredMessages by repo.ignoredMessagesFlow.collectAsState(initial = initIgnoredMessages)
            val favoritesHeight by repo.favoritesHeightFlow.collectAsState(initial = initFavoritesHeight)
            val filterHeight by repo.filterHeightFlow.collectAsState(initial = initFilterHeight)
            val groupDepartures by repo.groupDeparturesFlow.collectAsState(initial = initGroupDepartures)
            val maxGroupedDepartures by repo.maxGroupedDeparturesFlow.collectAsState(initial = initMaxGroupedDepartures)
            val groupedFontSize by repo.groupedFontSizeFlow.collectAsState(initial = initGroupedFontSize)
            val countdownFormat by repo.countdownFormatFlow.collectAsState(initial = initCountdownFormat)
            val clockFormat by repo.clockFormatFlow.collectAsState(initial = initClockFormat)

            // Nur neu parsen, wenn sich das JSON geändert hat (nicht bei jedem Tick/Toggle).
            val departures: List<DepartureItem> = remember(cachedJson) {
                try {
                    gson.fromJson<List<DepartureItem>>(cachedJson, TypeToken.getParameterized(List::class.java, DepartureItem::class.java).type)
                        ?: emptyList()
                } catch (e: Exception) {
                    emptyList()
                }
            }

            androidx.compose.runtime.DisposableEffect(Unit) {
                activeCompositions.incrementAndGet()
                onDispose { activeCompositions.decrementAndGet() }
            }

            // Alle Events aller Linien zu einzelnen Abfahrtszeilen aufkläppen und nach Echtzeit sortieren
            val flatDepartures: List<FlatDeparture> = departures
                .flatMap { it.toFlatRows() }
                .sortedBy { it.departureTime }

            val hasFutureDepartures = flatDepartures.isNotEmpty()

            val context = LocalContext.current
            // lastTickTs als Key: Jeder Tick ändert diesen State und erzwingt so die Recomposition
            // (Zeiten neu berechnen + nächsten Tick planen). GlanceAppWidget.update() allein
            // recomposed eine noch laufende Session nicht, wenn sich kein State geändert hat.
            key(lastTickTs) {
                SideEffect {
                    // Ticker läuft auch bei Refresh/Error, damit die 15-s-TTL des
                    // isRefreshing-Flags greifen kann und ein hängender Zustand
                    // beim nächsten Tick zurückgesetzt wird.
                    if (hasFutureDepartures || isRefreshing || errorState.isNotEmpty()) {
                        // Takt nach der ersten tatsächlich gezeigten Zeile (gleicher Filter wie
                        // WidgetContent) – sonst hält eine ausgefilterte oder längst vergangene
                        // Abfahrt aus dem Cache den 10-s-Takt am Laufen.
                        val nextIso = visibleDepartures(
                            flatDepartures, transportFilters, favorites, activeFavUniqueId, gpsModeActive,
                            tabState, platformState, groupDepartures, maxGroupedDepartures, maxRows
                        ).rows.firstOrNull()?.first?.departureTime
                        val fastTick = TimeFormat.showsSeconds(timeDisplayMode, countdownFormat)
                        WidgetTicker.scheduleNextTick(context, nextIso, fastTick)
                    } else {
                        WidgetTicker.cancelTick(context)
                    }
                }
            }

            WidgetContent(
                stationName     = stationName,
                stationId       = stationId,
                lastUpdated     = lastUpdated,
                departures      = departures,
                flatDepartures  = flatDepartures,
                favorites       = favorites,
                tabState        = tabState,
                platformState   = platformState,
                gpsModeActive   = gpsModeActive,
                timeDisplayMode = timeDisplayMode,
                status          = if (errorState.isNotEmpty()) "error" else "ok",
                errorMsg        = errorState,
                isRefreshing    = isRefreshing,
                maxFavorites    = maxFavorites,
                maxFavRows      = maxFavRows,
                maxRows         = maxRows,
                transportFilters = transportFilters,
                ignoredMessages  = ignoredMessages,
                favoritesHeight  = favoritesHeight,
                filterHeight     = filterHeight,
                groupDepartures  = groupDepartures,
                maxGroupedDepartures = maxGroupedDepartures,
                groupedFontSize  = groupedFontSize,
                countdownFormat  = countdownFormat,
                clockFormat      = clockFormat,
                activeFavUniqueId = activeFavUniqueId,
                pickerMode       = pickerMode,
                platformPickerOpen = platformPickerOpen,
                pickerCandidatesJson = pickerCandidatesJson,
                pickerFilterOverride = pickerFilterOverride,
                pickerPrevFilter = pickerPrevFilter
            )
          }
        }
    }

    @Composable
    private fun WidgetContent(
        stationName: String,
        stationId: String,
        lastUpdated: String,
        departures: List<DepartureItem>,
        flatDepartures: List<FlatDeparture>,
        favorites: List<FavoriteStation>,
        tabState: TransportFilter,
        platformState: String?,
        gpsModeActive: Boolean,
        timeDisplayMode: String,
        status: String,
        errorMsg: String,
        isRefreshing: Boolean,
        maxFavorites: Int,
        maxFavRows: Int,
        maxRows: Int,
        transportFilters: Set<String>,
        ignoredMessages: Set<String>,
        favoritesHeight: String,
        filterHeight: String,
        groupDepartures: Boolean,
        maxGroupedDepartures: Int,
        groupedFontSize: String = "STANDARD",
        countdownFormat: String = TimeFormat.DEFAULT_COUNTDOWN,
        clockFormat: String = TimeFormat.DEFAULT_CLOCK,
        activeFavUniqueId: String? = null,
        pickerMode: Boolean = false,
        platformPickerOpen: Boolean = false,
        pickerCandidatesJson: String? = null,
        pickerFilterOverride: String? = null,
        pickerPrevFilter: String? = null
    ) {
        val context = LocalContext.current
        val visible = visibleDepartures(
            flatDepartures, transportFilters, favorites, activeFavUniqueId, gpsModeActive,
            tabState, platformState, groupDepartures, maxGroupedDepartures, maxRows
        )
        Box(
            modifier = GlanceModifier
                .fillMaxSize()
                .appWidgetBackground()
                .background(ColorProvider(UestraColors.WidgetBackground))
        ) {
            if (pickerMode) {
                PickerLayout(
                    candidatesJson = pickerCandidatesJson,
                    filterOverride = pickerFilterOverride,
                    globalFilter = tabState,
                    prevFilter = pickerPrevFilter
                )
            } else if (platformPickerOpen && visible.platforms.size >= 2) {
                PlatformPickerLayout(visible.platforms, visible.activePlatform)
            } else {

            // --- Hintergrund-Icon (Subtil) ---
            BackgroundIcon(tabState)

            Column(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .padding(8.dp)
            ) {
            val filtered = visible.filtered

            // Meldungen nur aus den (per Tab/Steig) sichtbaren Abfahrten, ausgeblendete entfernt.
            val messagesDeps = filtered.map { dep ->
                dep.copy(messages = filterMessages(dep.messages, ignoredMessages))
            }.filter { it.messages.isNotEmpty() }
            val hasMessages = messagesDeps.isNotEmpty()
            val groupedMessagesList: List<LineMessages> = if (hasMessages) {
                messagesDeps.groupBy { it.lineShort }
                    .map { (line, deps) -> LineMessages(line, deps.flatMap { it.messages }.distinctBy { it.id }) }
            } else emptyList()
            val groupedMessages = groupedMessagesList
                .joinToString("\n\n") { lm ->
                    context.getString(R.string.common_line_colon, lm.line) + "\n" + lm.messages.joinToString("\n") { it.content }
                }
            val groupedMessagesJson = com.google.gson.Gson().toJson(groupedMessagesList)
            // Graues (i): ausgeblendete Meldungen der sichtbaren Linien (ggf. leer → „Keine Meldungen …“).
            val hiddenMessagesJson = if (hasMessages) "[]" else
                com.google.gson.Gson().toJson(hiddenMessagesByLine(filtered, ignoredMessages))

            Header(stationName, gpsModeActive, isRefreshing, hasMessages, groupedMessages, groupedMessagesJson, hiddenMessagesJson)
            
            FilterSegmentedRow(tabState, visible.platforms, visible.activePlatform, filterHeight)

            if (status == "error" && errorMsg.isNotEmpty()) {
                Text("⚠️ $errorMsg", style = TextStyle(color = ColorProvider(UestraColors.Warning), fontSize = 12.sp, fontWeight = FontWeight.Medium), modifier = GlanceModifier.padding(vertical = 4.dp))
            }

            val minutesSinceUpdate = if (lastUpdated.isNotEmpty()) {
                val lastTime = Instant.ofEpochMilli(lastUpdated.toLong())
                Duration.between(lastTime, Instant.now()).toMinutes()
            } else 0L

            val isStale = minutesSinceUpdate >= 5
            val isWarning = minutesSinceUpdate >= 10

            Box(modifier = GlanceModifier.fillMaxWidth().defaultWeight(), contentAlignment = Alignment.CenterEnd) {
                val limitedFiltered = visible.rows
                
                if (limitedFiltered.isEmpty()) {
                    Box(
                        modifier = GlanceModifier
                            .fillMaxSize()
                            .clickable(actionRunCallback<RefreshAction>(
                                actionParametersOf(RefreshAction.KEY_FORCE to true)
                            ), R.drawable.widget_press_instant),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Image(
                                provider = ImageProvider(android.R.drawable.ic_popup_sync),
                                contentDescription = context.getString(R.string.widget_empty_reload),
                                modifier = GlanceModifier.size(72.dp),
                                colorFilter = ColorFilter.tint(ColorProvider(Color.Gray))
                            )
                            Spacer(modifier = GlanceModifier.height(8.dp))
                            Text(
                                text = context.getString(R.string.widget_empty_no_departures),
                                style = TextStyle(color = ColorProvider(Color.Gray), fontSize = 14.sp)
                            )
                            Text(
                                text = context.getString(R.string.widget_empty_tap_to_reload),
                                style = TextStyle(color = ColorProvider(Color.Gray), fontSize = 11.sp)
                            )
                        }
                    }
                } else {
                    LazyColumn(modifier = GlanceModifier.fillMaxSize()) {
                        items(limitedFiltered) { (departure, subsequent) ->
                            FlatDepartureRow(departure, subsequent, timeDisplayMode, isWarning, groupedFontSize, countdownFormat, clockFormat)
                        }
                    }
                    
                    // Unsichtbare Box (ca. 1/4 der Breite) über den Abfahrtszeiten, 
                    // fängt alle Klicks ab und ändert das Zeit-Format
                    Box(
                        modifier = GlanceModifier
                            .fillMaxHeight()
                            .width(80.dp)
                            .clickable(actionRunCallback<ToggleTimeDisplayAction>(), R.drawable.widget_press_instant)
                    ) {}
                }
            }

            FavoritesRow(favorites, activeFavUniqueId ?: stationId, maxFavorites, maxFavRows, favoritesHeight)
            Footer(lastUpdated, isStale)
        }
            } // end else (not pickerMode)
    }
}

    @Composable
    private fun PickerLayout(
        candidatesJson: String?,
        filterOverride: String?,
        globalFilter: TransportFilter,
        prevFilter: String? = null
    ) {
        val context = LocalContext.current
        val candidates: List<StopCandidate> = if (candidatesJson.isNullOrBlank()) {
            emptyList()
        } else {
            runCatching {
                val type = com.google.gson.reflect.TypeToken.getParameterized(
                    List::class.java, StopCandidate::class.java
                ).type
                Gson().fromJson<List<StopCandidate>>(candidatesJson, type) ?: emptyList()
            }.getOrDefault(emptyList())
        }

        // effectiveFilter nur für Button-Highlight; die tatsächliche Filterung
        // passiert server-seitig in SetPickerFilterAction/OpenPickerAction.
        val effectiveFilter: TransportFilter = when (filterOverride) {
            "ALL"  -> TransportFilter.ALL
            "BUS"  -> TransportFilter.BUS
            "TRAM" -> TransportFilter.TRAM
            else   -> globalFilter
        }

        Column(modifier = GlanceModifier.fillMaxSize().padding(8.dp)) {
            // Header
            Row(
                modifier = GlanceModifier.fillMaxWidth().padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = context.getString(R.string.widget_picker_title),
                    modifier = GlanceModifier.defaultWeight(),
                    style = TextStyle(color = ColorProvider(UestraColors.TextMain), fontSize = 17.sp, fontWeight = FontWeight.Medium)
                )
                SegmentButton(
                    R.drawable.ic_widget_bus, null,
                    isActive = effectiveFilter == TransportFilter.BUS,
                    activeColor = UestraColors.AccentRed,
                    filterHeight = "STANDARD"
                ) {
                    val next = if (effectiveFilter == TransportFilter.BUS) "ALL" else "BUS"
                    actionRunCallback<SetPickerFilterAction>(
                        actionParametersOf(SetPickerFilterAction.KEY_FILTER to next)
                    )
                }
                Spacer(modifier = GlanceModifier.width(2.dp))
                SegmentButton(
                    R.drawable.ic_widget_tram, null,
                    isActive = effectiveFilter == TransportFilter.TRAM,
                    activeColor = UestraColors.LineBlue,
                    filterHeight = "STANDARD"
                ) {
                    val next = if (effectiveFilter == TransportFilter.TRAM) "ALL" else "TRAM"
                    actionRunCallback<SetPickerFilterAction>(
                        actionParametersOf(SetPickerFilterAction.KEY_FILTER to next)
                    )
                }
                Spacer(modifier = GlanceModifier.width(6.dp))
                Image(
                    provider = ImageProvider(R.drawable.ic_widget_close),
                    contentDescription = context.getString(R.string.widget_picker_close),
                    modifier = GlanceModifier.size(24.dp)
                        .clickable(actionRunCallback<ClosePickerAction>(), R.drawable.widget_press_instant),
                    colorFilter = ColorFilter.tint(ColorProvider(UestraColors.TextSub))
                )
            }

            // Hinweis: Der Bus/Bahn-Filter der aktiven Station gilt im Picker nicht mehr.
            // Nur solange „Alle" aktiv ist; Tipp schaltet den alten Filter wieder ein.
            if (effectiveFilter == TransportFilter.ALL && (prevFilter == "BUS" || prevFilter == "TRAM")) {
                Text(
                    text = context.getString(
                        if (prevFilter == "BUS") R.string.common_picker_filter_cleared_bus
                        else R.string.common_picker_filter_cleared_tram
                    ),
                    modifier = GlanceModifier.fillMaxWidth()
                        .padding(bottom = 2.dp)
                        .clickable(actionRunCallback<SetPickerFilterAction>(
                            actionParametersOf(SetPickerFilterAction.KEY_FILTER to prevFilter)
                        ), R.drawable.widget_press_instant),
                    style = TextStyle(color = ColorProvider(UestraColors.TextSub), fontSize = 12.sp),
                    maxLines = 1
                )
            }

            // Auto-Folgen-Row — immer sichtbar, auch bei leeren Kandidaten
            Row(
                modifier = GlanceModifier.fillMaxWidth()
                    .padding(vertical = 8.dp)
                    .clickable(actionRunCallback<EnableAutoFollowAction>(), R.drawable.widget_press_instant),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Image(
                    provider = ImageProvider(R.drawable.ic_widget_gps),
                    contentDescription = null,
                    modifier = GlanceModifier.size(18.dp).padding(end = 8.dp),
                    colorFilter = ColorFilter.tint(ColorProvider(UestraColors.GpsBlue))
                )
                Text(
                    text = context.getString(R.string.widget_picker_auto_follow),
                    modifier = GlanceModifier.defaultWeight(),
                    style = TextStyle(color = ColorProvider(UestraColors.GpsBlue), fontSize = 16.sp, fontWeight = FontWeight.Medium)
                )
            }

            // Content
            when {
                candidatesJson.isNullOrBlank() -> {
                    Text(
                        context.getString(R.string.widget_picker_no_location),
                        style = TextStyle(color = ColorProvider(UestraColors.TextSub), fontSize = 14.sp)
                    )
                }
                candidates.isEmpty() -> {
                    Text(
                        context.getString(R.string.widget_picker_no_stations),
                        style = TextStyle(color = ColorProvider(UestraColors.TextSub), fontSize = 14.sp)
                    )
                }
                else -> {
                    LazyColumn(modifier = GlanceModifier.fillMaxSize()) {
                        items(candidates) { c ->
                            Row(
                                modifier = GlanceModifier.fillMaxWidth()
                                    .padding(vertical = 6.dp)
                                    .clickable(
                                        actionRunCallback<PickCandidateAction>(
                                            actionParametersOf(
                                                PickCandidateAction.KEY_STOP_ID to c.stopId,
                                                PickCandidateAction.KEY_STOP_NAME to c.name,
                                                PickCandidateAction.KEY_STOP_TYPES to c.transportTypes.joinToString(",")
                                            )
                                        ), R.drawable.widget_press_instant),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = c.name,
                                    modifier = GlanceModifier.defaultWeight(),
                                    style = TextStyle(color = ColorProvider(UestraColors.TextMain), fontSize = 16.sp, fontWeight = FontWeight.Medium)
                                )
                                Text(
                                    text = context.getString(R.string.widget_picker_distance_m, c.distanceM),
                                    modifier = GlanceModifier.padding(end = 6.dp),
                                    style = TextStyle(color = ColorProvider(UestraColors.TextSub), fontSize = 13.sp)
                                )
                                if (c.transportTypes.contains("TRAM")) {
                                    Image(
                                        provider = ImageProvider(R.drawable.ic_widget_tram),
                                        contentDescription = null,
                                        modifier = GlanceModifier.size(20.dp).padding(end = 2.dp),
                                        colorFilter = ColorFilter.tint(ColorProvider(UestraColors.LineBlue))
                                    )
                                }
                                if (c.transportTypes.contains("BUS")) {
                                    Image(
                                        provider = ImageProvider(R.drawable.ic_widget_bus),
                                        contentDescription = null,
                                        modifier = GlanceModifier.size(20.dp),
                                        colorFilter = ColorFilter.tint(ColorProvider(UestraColors.AccentRed))
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun BackgroundIcon(tabState: TransportFilter) {
        if (tabState == TransportFilter.ALL) return // Nur bei spezifischer Wahl anzeigen

        val iconRes = when (tabState) {
            TransportFilter.BUS -> R.drawable.ic_widget_bus
            TransportFilter.TRAM -> R.drawable.ic_widget_tram
            else -> return
        }

        Box(
            modifier = GlanceModifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            Image(
                provider = ImageProvider(iconRes),
                contentDescription = null,
                modifier = GlanceModifier.size(130.dp), 
                colorFilter = ColorFilter.tint(ColorProvider(UestraColors.DarkGreenTint)) // Ganz dezentes Dunkelgrün
            )
        }
    }

    @Composable
    private fun Header(stationName: String, gpsModeActive: Boolean, isRefreshing: Boolean, hasMessages: Boolean = false, groupedMessages: String = "", groupedMessagesJson: String = "", hiddenMessagesJson: String = "[]") {
        val context = LocalContext.current
        Row(
            modifier = GlanceModifier.fillMaxWidth().padding(bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (hasMessages) {
                val intent = Intent(LocalContext.current, de.dhde.hannover.departures.widget.MainActivity::class.java).apply {
                    action = "de.dhde.hannover.departures.SHOW_INFO"
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra("info_title", context.getString(R.string.common_messages_title, stationName))
                    putExtra("info_msgs", groupedMessages)
                    putExtra("info_msgs_json", groupedMessagesJson)
                }
                Box(
                    modifier = GlanceModifier
                        .size(36.dp)
                        .clickable(actionStartActivity(intent), R.drawable.widget_press_instant),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        provider = ImageProvider(android.R.drawable.ic_dialog_info),
                        contentDescription = context.getString(R.string.common_messages),
                        modifier = GlanceModifier.size(20.dp),
                        colorFilter = ColorFilter.tint(ColorProvider(UestraColors.Amber))
                    )
                }
            } else {
                // Platz freihalten, damit der Name nicht springt. Tipp öffnet denselben Meldungsdialog
                // wie das gelbe (i), mit den ausgeblendeten Meldungen der sichtbaren Linien.
                val filterIntent = Intent(context, de.dhde.hannover.departures.widget.MainActivity::class.java).apply {
                    action = "de.dhde.hannover.departures.SHOW_INFO"
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra("info_title", context.getString(R.string.common_messages_title, stationName))
                    putExtra("info_msgs_json", hiddenMessagesJson)
                }
                // Graues (i) zeigt „keine Meldungen“ an.
                Box(
                    modifier = GlanceModifier
                        .size(36.dp)
                        .clickable(actionStartActivity(filterIntent), R.drawable.widget_press_instant),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        provider = ImageProvider(android.R.drawable.ic_dialog_info),
                        contentDescription = context.getString(R.string.common_no_messages),
                        modifier = GlanceModifier.size(20.dp),
                        colorFilter = ColorFilter.tint(ColorProvider(UestraColors.IconMuted))
                    )
                }
            }
            val cleanName = stationName
                .replace(Regex("\\b(Hannover|Landeshauptstadt)\\b", RegexOption.IGNORE_CASE), "")
                .replace(Regex("[,/()]+"), " ")
                .trim()
                .replace(Regex("\\s+"), " ")
                
            val displayName = if (gpsModeActive) "📍 $cleanName" else cleanName
            
            Text(
                text = displayName,
                style = TextStyle(
                    color = ColorProvider(Color.White),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                ),
                maxLines = 1,
                modifier = GlanceModifier.defaultWeight().clickable(actionRunCallback<ChangeStationAction>(), R.drawable.widget_press_instant)
            )
            
            val gpsIconColor = if (gpsModeActive) UestraColors.GpsBlue else Color.Gray

            Image(
                provider = ImageProvider(android.R.drawable.ic_menu_mylocation),
                contentDescription = context.getString(R.string.widget_header_gps_nearest),
                modifier = GlanceModifier.padding(end = 8.dp).clickable(actionRunCallback<OpenPickerAction>(), R.drawable.widget_press_instant),
                colorFilter = ColorFilter.tint(ColorProvider(gpsIconColor))
            )

            // Feste 40-dp-Box für Refresh-Symbol UND Spinner: sonst springt beim Wechsel
            // (Symbol in Eigengröße ↔ 40-dp-Spinner-Box) das Header-Layout.
            // Auch der Spinner bleibt klickbar: ein Force-Refresh bricht einen laufenden ab.
            Box(
                modifier = GlanceModifier
                    .size(40.dp)
                    .clickable(actionRunCallback<RefreshAction>(
                        actionParametersOf(RefreshAction.KEY_FORCE to true)
                    ), R.drawable.widget_press_instant),
                contentAlignment = Alignment.Center
            ) {
                if (isRefreshing) {
                    CircularProgressIndicator(
                        color = ColorProvider(UestraColors.GpsBlue),
                        modifier = GlanceModifier.size(24.dp)
                    )
                } else {
                    Image(
                        provider = ImageProvider(android.R.drawable.ic_popup_sync),
                        contentDescription = context.getString(R.string.widget_header_refresh),
                        colorFilter = ColorFilter.tint(ColorProvider(Color.Gray))
                    )
                }
            }
        }
    }

    @Composable
    private fun FavoritesRow(favorites: List<FavoriteStation>, currentStationId: String, maxFavorites: Int, maxFavRows: Int, favoritesHeight: String = "STANDARD") {
        if (favorites.isEmpty() || maxFavorites <= 0 || maxFavRows <= 0) return

        val (vertPadding, fontSize) = when (favoritesHeight) {
            "KOMPAKT" -> 1.dp to 10.sp
            "GROSS" -> 7.dp to 13.sp
            else -> 3.dp to 11.sp
        }

        Column(modifier = GlanceModifier.fillMaxWidth()) {
            val maxVisible = maxFavorites * maxFavRows
            val needsCycle = favorites.size > maxVisible
            val totalNormalButtons = if (needsCycle) maxVisible else favorites.size

            for (rowIndex in 0 until maxFavRows) {
                val startIndex = rowIndex * maxFavorites
                if (startIndex >= totalNormalButtons) break

                val endIndex = minOf(startIndex + maxFavorites, totalNormalButtons)

                Row(
                    modifier = GlanceModifier.fillMaxWidth().padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    for (i in startIndex until endIndex) {
                        val fav = favorites[i]
                        val label = fav.alias
                            ?: fav.name
                                .replace(Regex("\\bHannover\\b", RegexOption.IGNORE_CASE), "")
                                .replace(Regex("[,/()]+"), " ")
                                .trim()
                                .split(" ")
                                .firstOrNull() ?: fav.name
                        val shortLabel = if (label.length > 8) label.take(7) + "." else label
                        val isActive = fav.safeUniqueId == currentStationId
                        val bgColor = if (isActive) UestraColors.LineBlue else UestraColors.ChipInactive

                        Box(
                            modifier = GlanceModifier
                                .defaultWeight()
                                .padding(horizontal = 2.dp)
                                .cornerRadius(6.dp)
                                .background(ColorProvider(bgColor))
                                .clickable(actionRunCallback<ChangeStationAction>(
                                    actionParametersOf(ChangeStationAction.KEY_TARGET_INDEX to i)
                                ), R.drawable.widget_press_instant),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = shortLabel,
                                style = TextStyle(
                                    color = ColorProvider(Color.White),
                                    fontSize = fontSize,
                                    fontWeight = if (isActive) FontWeight.Bold else FontWeight.Normal
                                ),
                                maxLines = 1,
                                modifier = GlanceModifier.padding(vertical = vertPadding)
                            )
                        }
                    }

                    val isLastRow = rowIndex == maxFavRows - 1
                    if (isLastRow && needsCycle) {
                        val isRemainingActive = favorites.drop(maxVisible).any { it.safeUniqueId == currentStationId }
                        val bgColor = if (isRemainingActive) UestraColors.LineBlue else UestraColors.ChipInactive
                        Box(
                            modifier = GlanceModifier
                                .defaultWeight()
                                .padding(horizontal = 2.dp)
                                .cornerRadius(6.dp)
                                .background(ColorProvider(bgColor))
                                .clickable(actionRunCallback<ChangeStationAction>(
                                    actionParametersOf(ChangeStationAction.KEY_CYCLE_REMAINING to true)
                                ), R.drawable.widget_press_instant),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "▶",
                                style = TextStyle(color = ColorProvider(Color.White), fontSize = fontSize),
                                modifier = GlanceModifier.padding(vertical = vertPadding)
                            )
                        }
                    } else if (endIndex - startIndex < maxFavorites) {
                        val missing = maxFavorites - (endIndex - startIndex)
                        for (m in 0 until missing) {
                            Box(modifier = GlanceModifier.defaultWeight().padding(horizontal = 2.dp)) {}
                        }
                    }
                }
            }
        }
    }


    @Composable
    private fun FilterToggleButton(tabState: TransportFilter) {
        val context = LocalContext.current
        val (label, bgColor) = when (tabState) {
            TransportFilter.BUS -> context.getString(R.string.widget_filter_only_bus) to UestraColors.AccentRed
            TransportFilter.TRAM -> context.getString(R.string.widget_filter_only_tram) to UestraColors.Teal
            else -> context.getString(R.string.widget_filter_all_types) to UestraColors.ChipNeutral
        }
        
        Box(
            modifier = GlanceModifier
                .padding(horizontal = 4.dp, vertical = 2.dp)
                .background(ColorProvider(bgColor))
                .clickable(actionRunCallback<ChangeTabAction>(), R.drawable.widget_press_instant),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = label,
                style = TextStyle(
                    color = ColorProvider(Color.White),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                ),
                modifier = GlanceModifier.padding(horizontal = 8.dp, vertical = 4.dp)
            )
        }
    }

    @Composable
    private fun FlatDepartureRow(
        departure: FlatDeparture,
        subsequentDepartures: List<FlatDeparture>,
        timeDisplayMode: String,
        isWarning: Boolean,
        groupedFontSize: String = "STANDARD",
        countdownFormat: String = TimeFormat.DEFAULT_COUNTDOWN,
        clockFormat: String = TimeFormat.DEFAULT_CLOCK
    ) {
        val context = LocalContext.current
        Column(
            modifier = GlanceModifier
                .fillMaxWidth()
                .padding(vertical = 1.dp)
                .cornerRadius(6.dp)
                .padding(vertical = 2.dp, horizontal = 6.dp)
        ) {
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
            LineBadge(departure.lineShort, departure.isBus)
            Spacer(modifier = GlanceModifier.width(8.dp))
            Text(
                text = departure.destination ?: context.getString(R.string.common_unknown),
                style = TextStyle(color = ColorProvider(Color.White), fontSize = 14.sp),
                modifier = GlanceModifier.defaultWeight()
            )


            val timeText = TimeFormat.formatDepartureTime(
                timeDisplayMode, departure.departureTime, countdownFormat, clockFormat, isWarning,
                nowLabel = context.getString(R.string.common_time_now),
                goneLabel = context.getString(R.string.common_time_gone)
            )

            val hasDelay = (departure.delayMinutes ?: 0) > 0
            val delayText = if (hasDelay) " (+${departure.delayMinutes})" else ""

            var finalTimeText = timeText + delayText
            if (departure.isCancelled) {
                finalTimeText = finalTimeText.map { it + "\u0336" }.joinToString("")
            }

            val timeStyle = when {
                isWarning -> TextStyle(color = ColorProvider(Color.Gray), fontSize = 14.sp, fontStyle = FontStyle.Italic)
                departure.isCancelled -> TextStyle(color = ColorProvider(UestraColors.AccentRed), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                hasDelay -> TextStyle(color = ColorProvider(UestraColors.Warning), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                else -> TextStyle(color = ColorProvider(UestraColors.OkGreen), fontSize = 14.sp, fontWeight = FontWeight.Bold)
            }

            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = finalTimeText,
                    style = timeStyle
                )
                if (subsequentDepartures.isNotEmpty()) {
                    val subFontSize = when (groupedFontSize) {
                        "KLEIN"  -> 9.sp
                        "GROSS"  -> 13.sp
                        else     -> 10.sp
                    }
                    val subText = subsequentDepartures.joinToString(", ") { dep ->
                        // Keine Verspätung in der Gruppen-Kurzansicht
                        val t = TimeFormat.formatShortTime(timeDisplayMode, dep.departureTime)
                        var res = t
                        if (dep.isCancelled) res = res.map { it + "\u0336" }.joinToString("")
                        res
                    }
                    Text(
                        text = subText,
                        style = TextStyle(color = ColorProvider(UestraColors.TextSub), fontSize = subFontSize, fontWeight = FontWeight.Normal)
                    )
                }
            }
        }
        if (departure.isCancelled) {
            Row(
                modifier = GlanceModifier.fillMaxWidth().padding(start = 42.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = context.getString(R.string.widget_departure_cancelled),
                    style = TextStyle(color = ColorProvider(UestraColors.AccentRed), fontSize = 12.sp, fontWeight = FontWeight.Bold),
                    modifier = GlanceModifier.padding(end = 8.dp)
                )
            }
        }
        }
    }

    @Composable
    private fun LineBadge(line: String, isBus: Boolean) {
        // Gleiche Farbquelle wie die Steig-Chips (lineColor).
        val (bgColor, textColor) = UestraColors.lineColors(lineColor(line, isBus))

        val width = if (line.length >= 4) 42.dp else 34.dp
        Box(
            modifier = GlanceModifier
                .width(width).height(24.dp)
                .background(ColorProvider(bgColor)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = line,
                style = TextStyle(
                    color = ColorProvider(textColor),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold
                ),
                maxLines = 1,
                modifier = GlanceModifier.padding(horizontal = 2.dp)
            )
        }
    }

    @Composable
    private fun FilterSegmentedRow(
        tabState: TransportFilter,
        platforms: List<PlatformOption>,
        activePlatform: String?,
        filterHeight: String = "STANDARD"
    ) {
        val (vertPadding, iconSize) = segmentMetrics(filterHeight)
        // Steig-Chips sind mindestens so breit wie ein Bus/Bahn-Button. Zwischen den Buttons links
        // und den Chips bleibt mindestens ein halber Button frei. Passen nicht ALLE Chips
        // (Glance kann nicht horizontal scrollen), gibt es stattdessen den „Steig“-Button mit Auswahl.
        val buttonDp = iconSize.value.toInt() + 12               // Icon + 2×6 dp Padding
        val vehicleDp = 2 * buttonDp + 2
        val availableDp = LocalSize.current.width.value.toInt() - 16 - vehicleDp - buttonDp / 2
        // „▾“ am Ende öffnet die Steig-Liste (Linien + Ziele) und zählt wie ein Chip mit.
        val chipsFit = platformChipsFit(platforms.map { it.label } + LIST_CHIP_LABEL, availableDp, minChipDp = buttonDp)
        val chipHeight = iconSize + vertPadding * 2

        Row(
            modifier = GlanceModifier.fillMaxWidth().padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // --- Gruppe VEHICLE (Links-bündig) ---
            Row(verticalAlignment = Alignment.CenterVertically) {
                SegmentButton(R.drawable.ic_widget_bus, null, tabState == TransportFilter.BUS, UestraColors.AccentRed, filterHeight) {
                     actionRunCallback<ChangeTabAction>(actionParametersOf(ChangeTabAction.KEY_TAB to TransportFilter.BUS.storageValue))
                }
                Spacer(modifier = GlanceModifier.width(2.dp))
                SegmentButton(R.drawable.ic_widget_tram, null, tabState == TransportFilter.TRAM, UestraColors.LineBlue, filterHeight) {
                     actionRunCallback<ChangeTabAction>(actionParametersOf(ChangeTabAction.KEY_TAB to TransportFilter.TRAM.storageValue))
                }
            }

            // --- PLATZHALTER (drückt die nächste Gruppe nach rechts) ---
            Spacer(modifier = GlanceModifier.defaultWeight())

            // --- Gruppe STEIG (Rechts-bündig, dynamisch) ---
            if (chipsFit) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    // KEINE Spacer zwischen den Chips: Glance-Rows haben max. 10 Kinder und schneiden
                    // den Rest still ab (6 Chips + 5 Spacer = 11 → #6 fehlte am Kröpcke). Abstand als Padding.
                    platforms.forEachIndexed { index, p ->
                        Box(modifier = GlanceModifier.padding(start = if (index > 0) PLATFORM_CHIP_GAP_DP.dp else 0.dp)) {
                            PlatformChip(p, activePlatform == p.id, chipHeight, buttonDp.dp)
                        }
                    }
                    Box(modifier = GlanceModifier.padding(start = PLATFORM_CHIP_GAP_DP.dp)) {
                        PlatformListChip(chipHeight, buttonDp.dp)
                    }
                }
            } else if (platforms.size >= 2) {
                PlatformPickerButton(platforms.firstOrNull { it.id == activePlatform }, chipHeight)
            }
        }
    }

    /** Vertikales Padding und Icongröße der Filter-Buttons je Höheneinstellung. */
    private fun segmentMetrics(filterHeight: String) = when (filterHeight) {
        "KOMPAKT" -> 2.dp to 16.dp
        "GROSS" -> 7.dp to 24.dp
        else -> 4.dp to 20.dp
    }

    /**
     * Steig-Chip „#<Nr>" in der Linienfarbe der dort fahrenden Linien.
     * Aktiv: voll eingefärbt; inaktiv: gedimmt (Farbe mit 35 % Deckkraft), damit die Strecke erkennbar bleibt.
     */
    @Composable
    private fun PlatformChip(p: PlatformOption, isActive: Boolean, height: androidx.compose.ui.unit.Dp, minWidth: androidx.compose.ui.unit.Dp) {
        val (bg, fg) = UestraColors.lineColors(p.color)
        // Glance kennt kein widthIn: Mindestbreite über feste Breite, wenn der Text schmaler ist.
        val textDp = 2 * PLATFORM_CHIP_PADDING_DP + p.label.length * 7
        val widthMod = if (textDp <= minWidth.value) GlanceModifier.width(minWidth) else GlanceModifier
        Box(
            modifier = widthMod
                .height(height)
                .cornerRadius(6.dp)
                .background(ColorProvider(if (isActive) bg else bg.copy(alpha = 0.35f)))
                .clickable(actionRunCallback<ChangePlatformAction>(actionParametersOf(ChangePlatformAction.KEY_PLATFORM to p.id)), R.drawable.widget_press_instant)
                .padding(horizontal = PLATFORM_CHIP_PADDING_DP.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = p.label,
                style = TextStyle(color = ColorProvider(if (isActive) fg else Color.White), fontSize = 10.sp, fontWeight = FontWeight.Bold),
                maxLines = 1
            )
        }
    }

    /** Kleiner „▾“-Button hinter den Steig-Chips: öffnet die Steig-Liste mit Linien und Zielen. */
    @Composable
    private fun PlatformListChip(height: androidx.compose.ui.unit.Dp, width: androidx.compose.ui.unit.Dp) {
        val context = LocalContext.current
        Box(
            modifier = GlanceModifier
                .width(width)
                .height(height)
                .cornerRadius(6.dp)
                .background(ColorProvider(UestraColors.SegmentInactive))
                .clickable(actionRunCallback<OpenPlatformPickerAction>(), R.drawable.widget_press_instant),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = LIST_CHIP_LABEL,
                style = TextStyle(color = ColorProvider(Color.White), fontSize = 14.sp, fontWeight = FontWeight.Bold),
                maxLines = 1
            )
        }
    }

    /**
     * „Steig“-Button, wenn nicht alle Chips passen: zeigt die aktuelle Wahl („Steig ▾“ bzw. farbig „#3 ▾“)
     * und öffnet die vertikal scrollbare Steig-Auswahl.
     */
    @Composable
    private fun PlatformPickerButton(active: PlatformOption?, height: androidx.compose.ui.unit.Dp) {
        val context = LocalContext.current
        val (bg, fg) = active?.let { UestraColors.lineColors(it.color) } ?: (UestraColors.SegmentInactive to Color.White)
        Box(
            modifier = GlanceModifier
                .height(height)
                .cornerRadius(6.dp)
                .background(ColorProvider(bg))
                .clickable(actionRunCallback<OpenPlatformPickerAction>(), R.drawable.widget_press_instant)
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = (active?.label ?: context.getString(R.string.platform_button)) + " ▾",
                style = TextStyle(color = ColorProvider(fg), fontSize = 12.sp, fontWeight = FontWeight.Bold),
                maxLines = 1
            )
        }
    }

    /** Vertikal scrollbare Steig-Auswahl (ersetzt den Widget-Inhalt, wie die GPS-Haltestellenauswahl). */
    @Composable
    private fun PlatformPickerLayout(platforms: List<PlatformOption>, activePlatform: String?) {
        val context = LocalContext.current
        Column(modifier = GlanceModifier.fillMaxSize().padding(8.dp)) {
            Row(
                modifier = GlanceModifier.fillMaxWidth().padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = context.getString(R.string.platform_picker_title),
                    modifier = GlanceModifier.defaultWeight(),
                    style = TextStyle(color = ColorProvider(UestraColors.TextMain), fontSize = 17.sp, fontWeight = FontWeight.Medium)
                )
                Image(
                    provider = ImageProvider(R.drawable.ic_widget_close),
                    contentDescription = context.getString(R.string.widget_picker_close),
                    modifier = GlanceModifier.size(28.dp).padding(2.dp)
                        .clickable(actionRunCallback<ClosePlatformPickerAction>(), R.drawable.widget_press_instant),
                    colorFilter = ColorFilter.tint(ColorProvider(UestraColors.TextSub))
                )
            }
            LazyColumn(modifier = GlanceModifier.fillMaxSize()) {
                item {
                    PlatformPickerRow(
                        label = null, color = null,
                        title = context.getString(R.string.platform_all), subtitle = null,
                        isActive = activePlatform == null, platformId = ""
                    )
                }
                items(platforms, itemId = { it.id.hashCode().toLong() }) { p ->
                    PlatformPickerRow(
                        label = p.label, color = p.color,
                        title = p.lines.joinToString("  "),
                        subtitle = p.destinations.take(3).joinToString(", ").takeIf { it.isNotBlank() }?.let { "→ $it" },
                        isActive = activePlatform == p.id, platformId = p.id
                    )
                }
            }
        }
    }

    @Composable
    private fun PlatformPickerRow(
        label: String?,
        color: de.dhde.hannover.departures.widget.data.LineColor?,
        title: String,
        subtitle: String?,
        isActive: Boolean,
        platformId: String
    ) {
        Column(modifier = GlanceModifier.fillMaxWidth().padding(vertical = 2.dp)) {
            // Feste Zeilenhöhe: „Alle Steige“ (ohne Kästchen/Untertitel) soll genauso hoch sein wie die Steig-Zeilen.
            Row(
                modifier = GlanceModifier.fillMaxWidth()
                    .height(60.dp)
                    .cornerRadius(8.dp)
                    .background(ColorProvider(if (isActive) UestraColors.TealSurface else UestraColors.SegmentInactive))
                    .clickable(actionRunCallback<PickPlatformAction>(actionParametersOf(PickPlatformAction.KEY_PLATFORM to platformId)), R.drawable.widget_press_instant)
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (label != null && color != null) {
                    val (bg, fg) = UestraColors.lineColors(color)
                    Box(
                        modifier = GlanceModifier.width(40.dp).height(28.dp).cornerRadius(6.dp).background(ColorProvider(bg)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(label, style = TextStyle(color = ColorProvider(fg), fontSize = 13.sp, fontWeight = FontWeight.Bold), maxLines = 1)
                    }
                    Spacer(modifier = GlanceModifier.width(10.dp))
                }
                Column(modifier = GlanceModifier.defaultWeight()) {
                    Text(title, style = TextStyle(color = ColorProvider(Color.White), fontSize = 14.sp, fontWeight = FontWeight.Bold), maxLines = 1)
                    if (subtitle != null) {
                        Text(subtitle, style = TextStyle(color = ColorProvider(UestraColors.TextSub), fontSize = 12.sp), maxLines = 1)
                    }
                }
            }
        }
    }

    @Composable
    private fun SegmentButton(
        iconRes: Int?, 
        text: String?, 
        isActive: Boolean, 
        activeColor: Color,
        filterHeight: String = "STANDARD",
        onClick: () -> androidx.glance.action.Action
    ) {
        val bgColor = if (isActive) activeColor else UestraColors.SegmentInactive
        val contentColor = if (isActive) Color.White else Color.Gray

        val (vertPadding, iconSize) = segmentMetrics(filterHeight)

        Box(
            modifier = GlanceModifier
                .cornerRadius(6.dp)
                .background(ColorProvider(bgColor))
                .clickable(onClick(), R.drawable.widget_press_instant)
                .padding(horizontal = 6.dp, vertical = vertPadding),
            contentAlignment = Alignment.Center
        ) {
            if (iconRes != null) {
                Image(
                    provider = ImageProvider(iconRes),
                    contentDescription = text ?: "",
                    modifier = GlanceModifier.size(iconSize),
                    colorFilter = ColorFilter.tint(ColorProvider(contentColor))
                )
            } else if (text != null) {
                Text(
                    text = text,
                    style = TextStyle(color = ColorProvider(contentColor), fontSize = 10.sp, fontWeight = FontWeight.Bold),
                    modifier = GlanceModifier.padding(horizontal = 4.dp, vertical = 2.dp)
                )
            }
        }
    }

    @Composable
    private fun Footer(lastUpdated: String, isStale: Boolean) {
        val context = LocalContext.current
        val timeStr = if (lastUpdated.isNotEmpty()) {
            val instant = Instant.ofEpochMilli(lastUpdated.toLong())
            java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss").withZone(java.time.ZoneId.systemDefault()).format(instant)
        } else "--:--:--"

        val openAppIntent = Intent(LocalContext.current, de.dhde.hannover.departures.widget.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }

        Row(
            modifier = GlanceModifier.fillMaxWidth().padding(top = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val footerText = if (isStale) context.getString(R.string.widget_footer_updated_stale, timeStr) else context.getString(R.string.widget_footer_updated, timeStr)
            val footerColor = if (isStale) UestraColors.Warning else Color.Gray

            Text(
                text = footerText,
                style = TextStyle(color = ColorProvider(footerColor), fontSize = 10.sp),
                modifier = GlanceModifier.defaultWeight()
            )

            // „Inoffiziell ↗“ als EINE Tippfläche (vorher war nur der kleine Pfeil klickbar).
            Row(
                modifier = GlanceModifier
                    .cornerRadius(6.dp)
                    .clickable(actionStartActivity(openAppIntent), R.drawable.widget_press_instant)
                    .padding(start = 6.dp, end = 2.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = context.getString(R.string.widget_footer_unofficial),
                    style = TextStyle(color = ColorProvider(Color.Gray), fontSize = 10.sp)
                )
                Text(
                    text = "↗",
                    style = TextStyle(color = ColorProvider(UestraColors.Teal), fontSize = 14.sp, fontWeight = FontWeight.Bold),
                    modifier = GlanceModifier.padding(start = 6.dp)
                )
            }
        }
    }
}
