package de.dhde.hannover.departures.widget

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.zIndex
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.ui.graphics.asImageBitmap
import de.dhde.hannover.departures.widget.api.StationSearchResult
import de.dhde.hannover.departures.widget.api.UestraApi
import de.dhde.hannover.departures.widget.api.FlatDeparture
import de.dhde.hannover.departures.widget.api.toFlatRows
import de.dhde.hannover.departures.widget.api.LineMessages
import de.dhde.hannover.departures.widget.api.MsgItem
import de.dhde.hannover.departures.widget.data.PlatformOption
import de.dhde.hannover.departures.widget.data.availablePlatforms
import de.dhde.hannover.departures.widget.data.effectivePlatform
import de.dhde.hannover.departures.widget.data.platformMatches
import de.dhde.hannover.departures.widget.data.FavoritesRepository
import de.dhde.hannover.departures.widget.data.TransportFilter
import de.dhde.hannover.departures.widget.data.NearestStationsFinder
import de.dhde.hannover.departures.widget.data.StopCandidate
import de.dhde.hannover.departures.widget.data.StopsRepository
import de.dhde.hannover.departures.widget.data.FilterStateStore
import de.dhde.hannover.departures.widget.data.TimeFormat
import de.dhde.hannover.departures.widget.widget.WidgetTickerWorker
import de.dhde.hannover.departures.widget.ui.UestraColors
import de.dhde.hannover.departures.widget.data.dataStore
import de.dhde.hannover.departures.widget.widget.DeparturesWidget
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import androidx.glance.appwidget.updateAll
import kotlin.math.roundToInt
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import de.dhde.hannover.departures.widget.ui.transportTypeLabel

import android.content.Intent

data class InfoDialogData(val title: String, val msgs: String? = null, val groupedMsgs: List<LineMessages>? = null)

class MainActivity : ComponentActivity() {

    private var infoDialogState by mutableStateOf<InfoDialogData?>(null)
    private var openMessageFilter by mutableStateOf(false)

    companion object {
        /** Widget: freie Fläche vor dem Haltestellennamen → Meldungsfilter in den Optionen. */
        const val ACTION_OPEN_MESSAGE_FILTER = "de.dhde.hannover.departures.OPEN_MESSAGE_FILTER"
    }

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { /* permission result handled silently */ }

    // Android 8–12: gewählte App-Sprache anwenden (ab 13 macht das System das selbst).
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(de.dhde.hannover.departures.widget.data.AppLocale.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        handleIntent(intent)

        if (ContextCompat.checkSelfPermission(
                this, Manifest.permission.ACCESS_FINE_LOCATION
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }

        val repo = FavoritesRepository(this)

        // Periodischen Widget-Ticker starten (alle 15 Min, kein API-Call)
        WidgetTickerWorker.schedule(this)

        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary        = UestraColors.Teal,
                    secondary      = UestraColors.AccentRed,
                    background     = UestraColors.DarkBg,
                    surface        = UestraColors.CardBg,
                    onBackground   = UestraColors.TextMain,
                    onSurface      = UestraColors.TextMain,
                )
            ) {
                val scope = rememberCoroutineScope()
                val ignoredMessages by repo.ignoredMessagesFlow.collectAsState(initial = emptySet())

                // Widget neu zeichnen, sobald sich Optionen oder Favoriten ändern
                // (alle liegen im favorites_prefs-DataStore). Kurz entprellt, damit
                // Slider & Co. nicht pro Zwischenschritt ein Update auslösen.
                LaunchedEffect(Unit) {
                    @OptIn(FlowPreview::class)
                    dataStore.data
                        .drop(1)
                        .distinctUntilChanged()
                        .debounce(300)
                        .collect { DeparturesWidget().updateAll(this@MainActivity) }
                }
                
                ConfigurationScreen(
                    repo,
                    onInfoClick = { infoDialogState = it },
                    openMessageFilter = openMessageFilter,
                    onMessageFilterOpened = { openMessageFilter = false }
                )
                
                infoDialogState?.let { data ->
                    Dialog(
                        onDismissRequest = { infoDialogState = null },
                        properties = DialogProperties(usePlatformDefaultWidth = false)
                    ) {
                        Card(
                            modifier = Modifier
                                .fillMaxWidth(0.9f)
                                .fillMaxHeight(0.8f)
                                .padding(16.dp),
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = UestraColors.CardBg)
                        ) {
                            Column(
                                modifier = Modifier.fillMaxSize().padding(24.dp)
                            ) {
                                Text(
                                    text = data.title,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 20.sp,
                                    color = Color.White
                                )
                                Spacer(modifier = Modifier.height(16.dp))
                                
                                val scrollState = rememberScrollState()
                                Column(
                                    modifier = Modifier.weight(1f).verticalScroll(scrollState)
                                ) {
                                    if (data.msgs != null) {
                                        Text(
                                            text = data.msgs,
                                            color = UestraColors.TextMain,
                                            fontSize = 16.sp,
                                            lineHeight = 24.sp
                                        )
                                    } else if (data.groupedMsgs.isNullOrEmpty()) {
                                        Text(
                                            text = stringResource(R.string.common_no_messages_lines),
                                            color = UestraColors.TextSub,
                                            fontSize = 16.sp
                                        )
                                    } else {
                                        data.groupedMsgs.forEach { (line, lineMsgs) ->
                                            Text(
                                                text = stringResource(R.string.common_line_colon, line),
                                                color = Color.White,
                                                fontWeight = FontWeight.Bold,
                                                modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
                                            )
                                            lineMsgs.forEach { msg ->
                                                val isIgnored = msg.id in ignoredMessages
                                                Row(
                                                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                                                    verticalAlignment = Alignment.Top
                                                ) {
                                                    Text(
                                                        text = msg.content,
                                                        color = if (isIgnored) Color.Gray else UestraColors.TextMain,
                                                        fontSize = 14.sp,
                                                        lineHeight = 20.sp,
                                                        modifier = Modifier.weight(1f).padding(top = 10.dp)
                                                    )
                                                    run {
                                                        Checkbox(
                                                            checked = isIgnored,
                                                            onCheckedChange = { checked ->
                                                                scope.launch {
                                                                    val newSet = if (checked) ignoredMessages + msg.id else ignoredMessages - msg.id
                                                                    repo.setIgnoredMessages(newSet)
                                                                }
                                                            },
                                                            colors = CheckboxDefaults.colors(checkedColor = UestraColors.Teal, uncheckedColor = UestraColors.TextSub)
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                
                                Spacer(modifier = Modifier.height(24.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    TextButton(onClick = { infoDialogState = null }) {
                                        Text(stringResource(R.string.main_messages_to_app), color = UestraColors.TextSub, fontWeight = FontWeight.Bold)
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Button(
                                        onClick = { 
                                            infoDialogState = null
                                            this@MainActivity.finishAffinity()
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = UestraColors.AccentRed)
                                    ) {
                                        Text(stringResource(R.string.main_messages_leave), color = Color.White, fontWeight = FontWeight.Bold)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent?.action == ACTION_OPEN_MESSAGE_FILTER) {
            openMessageFilter = true
            return
        }
        if (intent?.action == "de.dhde.hannover.departures.SHOW_INFO") {
            val title = intent.getStringExtra("info_title") ?: getString(R.string.common_messages)
            val msgsJson = intent.getStringExtra("info_msgs_json")
            if (msgsJson != null) {
                // Structured JSON: List<LineMessages> = [{line, messages:[{id,content,startMillis}]}, ...]
                try {
                    val type = com.google.gson.reflect.TypeToken.getParameterized(List::class.java, LineMessages::class.java).type
                    val parsed: List<LineMessages> = com.google.gson.Gson().fromJson(msgsJson, type)
                    infoDialogState = InfoDialogData(title = title, groupedMsgs = parsed)
                } catch (e: Exception) {
                    val fallback = intent.getStringExtra("info_msgs") ?: ""
                    infoDialogState = InfoDialogData(title = title, msgs = fallback)
                }
            } else {
                val msgs = intent.getStringExtra("info_msgs") ?: ""
                if (msgs.isNotEmpty()) {
                    infoDialogState = InfoDialogData(title = title, msgs = msgs)
                }
            }
        }
    }
}

// ── Screen ───────────────────────────────────────────────────────────────────

enum class AppScreen(val labelRes: Int, val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    DASHBOARD(R.string.main_nav_dashboard, Icons.Default.Dashboard),
    SEARCH(R.string.main_nav_search, Icons.Default.Search),
    FAVORITES(R.string.main_nav_favorites, Icons.Default.Star),
    OPTIONS(R.string.main_nav_options, Icons.Default.Settings),
    HELP(R.string.main_nav_help, Icons.Default.Info),
    DEBUG(R.string.main_nav_debug, Icons.Default.BugReport)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConfigurationScreen(
    repo: FavoritesRepository,
    onInfoClick: (InfoDialogData) -> Unit = {},
    openMessageFilter: Boolean = false,
    onMessageFilterOpened: () -> Unit = {}
) {
    var currentScreen by remember { mutableStateOf(AppScreen.DASHBOARD) }
    if (openMessageFilter && currentScreen != AppScreen.OPTIONS) currentScreen = AppScreen.OPTIONS
    val activeStationName by repo.effectiveStationName.collectAsState(initial = stringResource(R.string.main_loading))
    val context = LocalContext.current
    val sessionStore = remember { de.dhde.hannover.departures.widget.data.WidgetSessionStore(context) }
    val debugMode by sessionStore.debugModeFlow().collectAsState(initial = false)
    val visibleScreens = AppScreen.values().filter { it != AppScreen.DEBUG || debugMode }
    if (currentScreen == AppScreen.DEBUG && !debugMode) currentScreen = AppScreen.HELP

    Scaffold(
        containerColor = UestraColors.DarkBg,
        topBar = {
            TopAppBar(
                title = {
                Column {
                    Text(
                        stringResource(R.string.app_name),
                        fontWeight = FontWeight.Bold,
                        fontSize   = 18.sp,
                        color      = UestraColors.TextMain
                    )
                    Text(
                        text = if (currentScreen == AppScreen.DASHBOARD) stringResource(R.string.main_topbar_preview_station, activeStationName) else stringResource(R.string.main_topbar_active_station, activeStationName),
                        fontSize = 12.sp,
                        color    = if (currentScreen == AppScreen.DASHBOARD) UestraColors.Amber else UestraColors.Teal,
                        fontWeight = FontWeight.Medium
                    )
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = UestraColors.CardBg)
            )
        },
        bottomBar = {
            NavigationBar(containerColor = UestraColors.CardBg) {
                visibleScreens.forEach { screen ->
                    NavigationBarItem(
                        icon = { Icon(screen.icon, contentDescription = stringResource(screen.labelRes)) },
                        label = { Text(stringResource(screen.labelRes)) },
                        selected = currentScreen == screen,
                        onClick = { currentScreen = screen },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = UestraColors.Teal,
                            selectedTextColor = UestraColors.Teal,
                            unselectedIconColor = UestraColors.TextSub,
                            unselectedTextColor = UestraColors.TextSub,
                            indicatorColor = UestraColors.Teal.copy(alpha = 0.2f)
                        )
                    )
                }
            }
        }
    ) { padding ->
        Box(modifier = Modifier.padding(padding).fillMaxSize()) {
            when (currentScreen) {
                AppScreen.DASHBOARD -> DashboardScreen(repo, onInfoClick = onInfoClick)
                AppScreen.SEARCH -> SearchScreen(repo)
                AppScreen.OPTIONS -> OptionsScreen(repo, openMessageFilter, onMessageFilterOpened)
                AppScreen.FAVORITES -> FavoritesScreen(repo)
                AppScreen.HELP -> HelpScreen()
                AppScreen.DEBUG -> de.dhde.hannover.departures.widget.debug.DebugScreen()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(repo: FavoritesRepository, onInfoClick: (InfoDialogData) -> Unit = {}) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // Konfigurationsbewusst (Sprachwechsel): Ressourcen über LocalResources statt LocalContext.
    val resources = androidx.compose.ui.platform.LocalResources.current
    val session = remember { de.dhde.hannover.departures.widget.data.WidgetSessionStore(context) }

    var showPickerSheet by remember { mutableStateOf(false) }
    var pickerCandidates by remember { mutableStateOf<List<StopCandidate>>(emptyList()) }
    var pickerLoading by remember { mutableStateOf(false) }
    var pickerFilterOverride by remember { mutableStateOf(true) } // true = „Alle“ (Standard)
    var pickerError by remember { mutableStateOf<String?>(null) }
    var pickerLocation by remember { mutableStateOf<Pair<Double, Double>?>(null) }
    val pickerSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    // Compose-seitiger Permission-Launcher für den App-Picker (Spec §2.6)
    val pickerPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val granted = results[android.Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                results[android.Manifest.permission.ACCESS_COARSE_LOCATION] == true
        de.dhde.hannover.departures.widget.debug.DebugLog.log(
            "[picker] app permission-result: granted=$granted"
        )
        if (granted) {
            scope.launch {
                pickerLoading = true
                pickerError = null
                pickerCandidates = emptyList()
                val loc = de.dhde.hannover.departures.widget.widget.getBestLocation(context)
                if (loc == null) {
                    pickerLocation = null
                    pickerError = resources.getString(R.string.main_picker_location_unavailable)
                } else {
                    pickerLocation = loc.latitude to loc.longitude
                    val count = repo.getNearestCountNow()
                    // Picker startet ungefiltert (Tab-Filter der Station würde z. B. Bushalte verstecken).
                    val stops = StopsRepository(context).getAllStops()
                    pickerCandidates = NearestStationsFinder.findNearestStops(
                        stops = stops, userLat = loc.latitude, userLon = loc.longitude,
                        count = count, transportFilter = null
                    )
                    if (pickerCandidates.isEmpty()) pickerError = resources.getString(R.string.main_picker_no_stations_nearby)
                }
                pickerLoading = false
            }
        } else {
            pickerError = resources.getString(R.string.main_picker_permission_denied)
            pickerLoading = false
        }
    }

    val gpsModeActive by session.getGpsModeFlow().collectAsState(initial = false)

    val activeStationId by repo.activeStationId.collectAsState(initial = null)
    val activeFavoriteUniqueId by repo.activeFavoriteUniqueId.collectAsState(initial = null)
    val activeStationName by repo.effectiveStationName.collectAsState(initial = stringResource(R.string.main_loading))
    val favorites by repo.favoritesFlow.collectAsState(initial = emptyList())
    
    val maxFavorites by repo.maxFavoritesFlow.collectAsState(initial = 3)
    val maxFavRows by repo.maxFavRowsFlow.collectAsState(initial = 1)
    val maxRows by repo.maxRowsFlow.collectAsState(initial = 10)
    val transportFilters by repo.transportTypesFlow.collectAsState(initial = setOf("Stadtbahn", "Bus", "S-Bahn"))
    val ignoredMessages by repo.ignoredMessagesFlow.collectAsState(initial = emptySet())
    val favoritesHeight by repo.favoritesHeightFlow.collectAsState(initial = "STANDARD")
    val filterHeight by repo.filterHeightFlow.collectAsState(initial = "STANDARD")
    
    val groupDepartures by repo.groupDeparturesFlow.collectAsState(initial = true)
    val maxGroupedDepartures by repo.maxGroupedDeparturesFlow.collectAsState(initial = 2)
    val groupedFontSize by repo.groupedFontSizeFlow.collectAsState(initial = "STANDARD")
    val countdownFormat by repo.countdownFormatFlow.collectAsState(initial = TimeFormat.DEFAULT_COUNTDOWN)
    val clockFormat by repo.clockFormatFlow.collectAsState(initial = TimeFormat.DEFAULT_CLOCK)
    
    var departures by remember { mutableStateOf<List<FlatDeparture>>(emptyList()) }
    var rawDepartures by remember { mutableStateOf<List<de.dhde.hannover.departures.widget.api.DepartureItem>>(emptyList()) }
    var isLoading by remember { mutableStateOf(false) }
    var lastUpdate by remember { mutableStateOf<java.time.Instant?>(null) }
    
    // States matching the widget
    var tabState by remember { mutableStateOf(TransportFilter.ALL) }
    var platformState by remember { mutableStateOf<String?>(null) }
    var timeDisplayMode by remember { mutableStateOf(TimeFormat.MODE_MIN) }

    // Sekundengenauer Countdown in der Vorschau: "jetzt" jede Sekunde neu bestimmen.
    var now by remember { mutableStateOf(java.time.Instant.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1000)
            now = java.time.Instant.now()
        }
    }

    // Im GPS-Modus zählt der Halt nicht als Favorit → keine Favoriten-Filter (alle Linien/Steige).
    val currentFav = if (gpsModeActive) null else favorites.find { fav -> fav.safeUniqueId == activeFavoriteUniqueId }

    LaunchedEffect(currentFav) {
        if (currentFav != null) {
            tabState = TransportFilter.fromStorage(currentFav.transportFilter)
            platformState = currentFav.platformFilter
        }
    }
    // GPS aktiviert → ungefiltert zeigen (alle Linien/Steige), nicht die Favoriten-Filter übernehmen.
    LaunchedEffect(gpsModeActive) {
        if (gpsModeActive) {
            tabState = TransportFilter.ALL
            platformState = null
        }
    }

    fun loadData(stationId: String) {
        if (isLoading) return
        scope.launch {
            isLoading = true
            try {
                // Gewählter Steig → zusätzliche Steig-Abfrage für die volle Abfahrtsliste (wie im Widget).
                rawDepartures = de.dhde.hannover.departures.widget.data.fetchDepartures(context, stationId, platformState)
                    ?: emptyList()
                departures = rawDepartures.flatMap { it.toFlatRows() }.sortedBy { it.departureTime }
                lastUpdate = java.time.Instant.now()
            } catch (e: Exception) {
                // Ignore for now, keep old data
            } finally {
                isLoading = false
            }
        }
    }

    // Auch beim Steigwechsel neu laden: der gewählte Steig bekommt eine eigene Abfrage (volle Liste).
    LaunchedEffect(activeStationId, platformState) {
        activeStationId?.let { loadData(it) }
    }

    LaunchedEffect(activeStationId, lastUpdate) {
        if (activeStationId != null && !isLoading) {
            delay(30000)
            loadData(activeStationId!!)
        }
    }

    // Filter logic
    val prefiltered = departures.filter {
        // Tab-Filter: wenn aktiv, übersteuert er den globalen Typ-Filter für den gewählten Typ
        val tabOverride = (tabState == TransportFilter.BUS && it.isBus) || (tabState == TransportFilter.TRAM && it.isTram)

        val isAnyTypeExcluded = transportFilters.size < 5 // 5 types total
        val globalTypeMatch = when {
            it.isFernbus -> "Fernbus" in transportFilters
            it.isDB -> "DB" in transportFilters
            it.isBus -> "Bus" in transportFilters
            it.isTram -> "Stadtbahn" in transportFilters
            it.isSBahn -> "S-Bahn" in transportFilters
            // Unbekannter Typ (z.B. unbekannte Züge): nur anzeigen wenn kein Filter aktiv
            else -> !isAnyTypeExcluded
        }
        if (!tabOverride && !globalTypeMatch) return@filter false

        // Favoriten-Linienfilter – im GPS-Modus ignorieren (ungefilterter nächster Halt).
        val currentFav = if (gpsModeActive) null else favorites.find { fav -> fav.safeUniqueId == activeFavoriteUniqueId }
        val linesFilter = currentFav?.filteredLines
        if (linesFilter != null && it.lineShort !in linesFilter) return@filter false

        val typeMatch = when (tabState) {
            TransportFilter.BUS -> it.isBus
            TransportFilter.TRAM -> it.isTram
            else -> true
        }
        typeMatch
    }
    // Zeit-Filter: Abfahrten bis 10 s nach Abfahrt noch zeigen (wie im Widget)
    .filter { TimeFormat.isStillVisible(it.departureTime, now) }

    // Steig-Filter (wie im Widget): nur Steige anbieten, die nach den übrigen Filtern vorkommen.
    val platforms = availablePlatforms(prefiltered)
    val activePlatform = effectivePlatform(platformState, platforms)
    val filtered = prefiltered.filter { platformMatches(it.platformId, activePlatform) }

    val messagesDeps = filtered.map { dep ->
        dep.copy(messages = de.dhde.hannover.departures.widget.data.filterMessages(dep.messages, ignoredMessages))
    }.filter { it.messages.isNotEmpty() }
    val hasMessages = messagesDeps.isNotEmpty()
    
    val groupedMessagesList = if (hasMessages) {
        messagesDeps.groupBy { it.lineShort }
            .map { (line, deps) -> LineMessages(line, deps.flatMap { it.messages }.distinctBy { it.id }) }
    } else emptyList()
    // Für das graue (i): ausgeblendete Meldungen der sichtbaren Linien.
    val hiddenMessagesList = if (hasMessages) emptyList()
        else de.dhde.hannover.departures.widget.data.hiddenMessagesByLine(filtered, ignoredMessages)

    Column(
        modifier = Modifier.fillMaxSize().background(UestraColors.DarkBg)
    ) {
        // "Widget Vorschau" label
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(UestraColors.CardBg)
                .padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                stringResource(R.string.main_preview_label),
                color = UestraColors.TextSub,
                fontSize = 10.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 1.sp
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(UestraColors.WidgetBackground) // Widget Bg
                .padding(12.dp)
        ) {
            // Background Icon
            if (tabState != TransportFilter.ALL) {
                val iconRes = if (tabState == TransportFilter.BUS) R.drawable.ic_widget_bus else R.drawable.ic_widget_tram
                Icon(
                    androidx.compose.ui.res.painterResource(iconRes),
                    contentDescription = null,
                    tint = UestraColors.DarkGreenTint, // Subtle dark green
                    modifier = Modifier.fillMaxSize().padding(32.dp)
                )
            }

        Column(modifier = Modifier.fillMaxSize()) {
            // Header
            WidgetHeader(
                stationName = activeStationName,
                isRefreshing = isLoading,
                hasMessages = hasMessages,
                gpsActive = gpsModeActive,
                onInfoClick = {
                    onInfoClick(InfoDialogData(
                        title = resources.getString(R.string.common_messages_title, activeStationName),
                        groupedMsgs = if (hasMessages) groupedMessagesList else hiddenMessagesList
                    ))
                },
                onGps = {
                    scope.launch {
                        showPickerSheet = true
                        pickerLoading = true
                        pickerError = null
                        pickerCandidates = emptyList()
                        pickerFilterOverride = true // = „Alle“

                        val fine = ContextCompat.checkSelfPermission(context, android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                        val coarse = ContextCompat.checkSelfPermission(context, android.Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                        if (!fine && !coarse) {
                            pickerError = resources.getString(R.string.main_picker_permission_missing)
                            pickerLoading = false
                        } else {
                            val loc = de.dhde.hannover.departures.widget.widget.getBestLocation(context)
                            if (loc == null) {
                                pickerLocation = null
                                pickerError = resources.getString(R.string.main_picker_location_unavailable)
                            } else {
                                pickerLocation = loc.latitude to loc.longitude
                                val count = repo.getNearestCountNow()
                                // Picker startet ungefiltert (Tab-Filter der Station würde z. B. Bushalte verstecken).
                                val stops = StopsRepository(context).getAllStops()
                                pickerCandidates = NearestStationsFinder.findNearestStops(
                                    stops = stops, userLat = loc.latitude, userLon = loc.longitude,
                                    count = count, transportFilter = null
                                )
                                if (pickerCandidates.isEmpty()) pickerError = resources.getString(R.string.main_picker_no_stations_nearby)
                            }
                            pickerLoading = false
                        }
                        de.dhde.hannover.departures.widget.debug.DebugLog.log(
                            "[picker] app open: err=$pickerError count=${pickerCandidates.size}"
                        )
                    }
                },
                onRefresh = { activeStationId?.let { loadData(it) } }
            )
            
            // Filter Segmented Row
            WidgetFilterRow(
                tabState = tabState,
                platforms = platforms,
                activePlatform = activePlatform,
                filterHeight = filterHeight,
                onTabChange = { newTab ->
                    tabState = newTab
                    activeFavoriteUniqueId?.let { id ->
                        scope.launch { repo.setFavoriteTransportFilter(id, newTab) }
                    }
                },
                onPlatformChange = { newPlatform ->
                    platformState = newPlatform
                    activeFavoriteUniqueId?.let { id ->
                        scope.launch { repo.setFavoritePlatformFilter(id, newPlatform) }
                    }
                }
            )

            val minutesSinceUpdate = lastUpdate?.let { java.time.Duration.between(it, java.time.Instant.now()).toMinutes() } ?: 0
            val isWarning = minutesSinceUpdate >= 10

            // Gruppieren der Abfahrten (wie im Widget)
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
                groupedList.sortBy { it.first.departureTime }
            } else {
                for (dep in filtered) {
                    groupedList.add(dep to emptyList())
                }
            }

            val limitedFiltered = if (maxRows >= 15) groupedList else groupedList.take(maxRows)

            // List
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(limitedFiltered) { (dep, subDeps) ->
                        WidgetFlatDepartureRow(dep, subDeps, timeDisplayMode, isWarning, groupedFontSize, countdownFormat, clockFormat, now = now, onInfoClick = onInfoClick)
                    }
                }
                // Invisible box to toggle time display mode
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .width(80.dp)
                        .align(Alignment.CenterEnd)
                        .clickable(
                            interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                            indication = null
                        ) {
                            timeDisplayMode = if (timeDisplayMode == TimeFormat.MODE_MIN) TimeFormat.MODE_CLOCK else TimeFormat.MODE_MIN
                        }
                )
            }

            // Favorites Row
            WidgetFavoritesRow(
                favorites = favorites,
                currentStationId = activeFavoriteUniqueId,
                maxFavorites = maxFavorites,
                maxFavRows = maxFavRows,
                favoritesHeight = favoritesHeight,
                onSelect = { scope.launch { repo.setActiveStation(it.safeUniqueId, it.name) } }
            )

            // Footer
            if (lastUpdate != null) {
                val formatter = java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss").withZone(java.time.ZoneId.systemDefault())
                Text(
                    text = stringResource(R.string.main_preview_last_update, formatter.format(lastUpdate)),
                    color = Color.Gray,
                    fontSize = 10.sp,
                    modifier = Modifier.padding(top = 4.dp).align(Alignment.End)
                )
            }
        }
    }

    if (showPickerSheet) {
        ModalBottomSheet(
            onDismissRequest = { showPickerSheet = false },
            sheetState = pickerSheetState,
            containerColor = UestraColors.CardBg
        ) {
            val filterState = FilterStateStore(context)
            val currentGlobalFilter = remember { mutableStateOf(TransportFilter.ALL) }
            LaunchedEffect(Unit) {
                currentGlobalFilter.value = filterState.getTabState(repo.getActiveStationIdNow())
            }
            val effectiveFilter = if (pickerFilterOverride) TransportFilter.ALL else currentGlobalFilter.value
            val visible = pickerCandidates.filter { c ->
                when (effectiveFilter) {
                    TransportFilter.BUS -> c.transportTypes.contains("BUS") || c.transportTypes.isEmpty()
                    TransportFilter.TRAM -> c.transportTypes.contains("TRAM") || c.transportTypes.isEmpty()
                    else -> true
                }
            }
            Column(modifier = Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.main_picker_title), color = UestraColors.TextMain, fontSize = 16.sp,
                        modifier = Modifier.weight(1f))
                }
                // Unter dem Titel: Hinweis bzw. „Alle anzeigen“ (nur wenn die Station einen Filter hat).
                Row {
                    if (currentGlobalFilter.value != TransportFilter.ALL) {
                        TextButton(onClick = {
                            val nextOverride = !pickerFilterOverride
                            pickerFilterOverride = nextOverride
                            val loc = pickerLocation
                            if (loc != null) {
                                scope.launch {
                                    val count = repo.getNearestCountNow()
                                    val stationId = repo.getActiveStationIdNow()
                                    val globalFilter = filterState.getTabState(stationId)
                                    val effectiveFilter = if (nextOverride) null else globalFilter
                                    val stops = StopsRepository(context).getAllStops()
                                    pickerCandidates = NearestStationsFinder.findNearestStops(
                                        stops = stops, userLat = loc.first, userLon = loc.second,
                                        count = count, transportFilter = effectiveFilter
                                    )
                                    de.dhde.hannover.departures.widget.debug.DebugLog.log(
                                        "[picker] app toggleFilter recomputed: n=${pickerCandidates.size} effectiveFilter=${effectiveFilter ?: "ALL"}"
                                    )
                                }
                            }
                        }) {
                            // „Alle“ aktiv → Hinweis, dass der Stationsfilter aufgehoben ist (Tipp = wieder filtern).
                            val label = when {
                                !pickerFilterOverride -> stringResource(R.string.main_picker_show_all)
                                currentGlobalFilter.value == TransportFilter.BUS -> stringResource(R.string.common_picker_filter_cleared_bus)
                                else -> stringResource(R.string.common_picker_filter_cleared_tram)
                            }
                            Text(label, fontSize = if (pickerFilterOverride) 12.sp else 14.sp,
                                color = if (pickerFilterOverride) UestraColors.TextSub else UestraColors.Teal)
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))

                // Auto-Folgen-Row — immer sichtbar
                Row(
                    modifier = Modifier.fillMaxWidth()
                        .clickable {
                            scope.launch {
                                de.dhde.hannover.departures.widget.debug.DebugLog.log("[picker] app enableAutoFollow")
                                de.dhde.hannover.departures.widget.data.WidgetSessionStore(context).setGpsMode(true)
                                de.dhde.hannover.departures.widget.widget.findAndSetActiveNearestStation(context)
                                de.dhde.hannover.departures.widget.widget.DeparturesWidget().updateAll(context)
                                showPickerSheet = false
                            }
                        }
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        painterResource(R.drawable.ic_widget_gps),
                        contentDescription = null,
                        tint = UestraColors.GpsBlue,
                        modifier = Modifier.size(18.dp).padding(end = 8.dp)
                    )
                    Text(stringResource(R.string.main_picker_auto_follow), color = UestraColors.GpsBlue,
                        fontSize = 16.sp, fontWeight = FontWeight.Medium,
                        modifier = Modifier.weight(1f))
                }
                HorizontalDivider(color = UestraColors.TextSub.copy(alpha = 0.2f))
                Spacer(Modifier.height(8.dp))

                val permissionMissingText = stringResource(R.string.main_picker_permission_missing)
                when {
                    pickerLoading -> CircularProgressIndicator(color = UestraColors.Teal)
                    pickerError == permissionMissingText -> {
                        Column {
                            Text(pickerError!!, color = UestraColors.TextSub)
                            Spacer(Modifier.height(8.dp))
                            TextButton(onClick = {
                                de.dhde.hannover.departures.widget.debug.DebugLog.log(
                                    "[picker] app permission-requested"
                                )
                                pickerPermissionLauncher.launch(
                                    arrayOf(
                                        android.Manifest.permission.ACCESS_FINE_LOCATION,
                                        android.Manifest.permission.ACCESS_COARSE_LOCATION
                                    )
                                )
                            }) {
                                Text(stringResource(R.string.main_picker_request_permission), color = UestraColors.Teal)
                            }
                        }
                    }
                    pickerError != null -> Text(pickerError!!, color = UestraColors.TextSub)
                    visible.isEmpty() -> Text(stringResource(R.string.main_picker_no_stations_filter), color = UestraColors.TextSub)
                    else -> LazyColumn {
                        items(visible) { c ->
                            Row(
                                modifier = Modifier.fillMaxWidth().clickable {
                                    scope.launch {
                                        repo.setActiveStation(c.stopId, c.name)
                                        if (de.dhde.hannover.departures.widget.data.shouldResetTabFilter(filterState.getTabState(c.stopId), c.transportTypes)) {
                                            filterState.setTabState(c.stopId, TransportFilter.ALL)
                                        }
                                        de.dhde.hannover.departures.widget.data.WidgetSessionStore(context).setGpsMode(false)
                                        de.dhde.hannover.departures.widget.debug.DebugLog.log(
                                            "[picker] app pick: stopId=${c.stopId} overrideFilter=$pickerFilterOverride"
                                        )
                                        de.dhde.hannover.departures.widget.widget.DeparturesWidget().updateAll(context)
                                        showPickerSheet = false
                                    }
                                }.padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(c.name, color = UestraColors.TextMain, modifier = Modifier.weight(1f))
                                Text("${c.distanceM} m", color = UestraColors.TextSub, fontSize = 12.sp,
                                    modifier = Modifier.padding(end = 8.dp))
                                if (c.transportTypes.contains("TRAM"))
                                    Icon(painterResource(R.drawable.ic_widget_tram), null,
                                        tint = UestraColors.LineBlue, modifier = Modifier.size(16.dp))
                                if (c.transportTypes.contains("BUS"))
                                    Icon(painterResource(R.drawable.ic_widget_bus), null,
                                        tint = UestraColors.AccentRed, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}
}

// ---------------- UI COMPONENTS ----------------

@Composable
fun WidgetHeader(stationName: String, isRefreshing: Boolean, hasMessages: Boolean = false, gpsActive: Boolean = false, onInfoClick: () -> Unit = {}, onGps: () -> Unit = {}, onRefresh: () -> Unit) {
    val cleanName = stationName
        .replace(Regex("\\b(Hannover|Landeshauptstadt)\\b", RegexOption.IGNORE_CASE), "")
        .replace(Regex("[,/()]+"), " ")
        .trim()
        .replace(Regex("\\s+"), " ")

    Row(
        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (hasMessages) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clickable { onInfoClick() },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    androidx.compose.ui.res.painterResource(android.R.drawable.ic_dialog_info),
                    contentDescription = stringResource(R.string.main_preview_info),
                    tint = UestraColors.Amber,
                    modifier = Modifier.size(20.dp)
                )
            }
        } else {
            // Graues (i) = keine eingeblendeten Meldungen; Tipp zeigt die ausgeblendeten (wie im Widget).
            Box(modifier = Modifier.size(36.dp).clickable { onInfoClick() }, contentAlignment = Alignment.Center) {
                Icon(
                    androidx.compose.ui.res.painterResource(android.R.drawable.ic_dialog_info),
                    contentDescription = stringResource(R.string.common_no_messages),
                    tint = UestraColors.IconMuted,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
        Text(
            text = cleanName,
            color = Color.White,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        // Framework-Drawables (wie im Widget) über Drawable->Bitmap laden:
        // Compose painterResource() unterstützt android.R.drawable.* NICHT.
        val headerCtx = LocalContext.current
        val gpsBitmap = remember {
            ContextCompat.getDrawable(headerCtx, android.R.drawable.ic_menu_mylocation)!!.toBitmap().asImageBitmap()
        }
        Icon(
            bitmap = gpsBitmap,
            contentDescription = stringResource(R.string.main_preview_gps),
            tint = if (gpsActive) UestraColors.GpsBlue else Color.Gray,
            modifier = Modifier.padding(end = 8.dp).size(20.dp).clickable { onGps() }
        )
        if (isRefreshing) {
            CircularProgressIndicator(modifier = Modifier.size(20.dp), color = UestraColors.GpsBlue, strokeWidth = 2.dp)
        } else {
            val syncBitmap = remember {
                ContextCompat.getDrawable(headerCtx, android.R.drawable.ic_popup_sync)!!.toBitmap().asImageBitmap()
            }
            Icon(
                bitmap = syncBitmap,
                contentDescription = stringResource(R.string.main_preview_refresh),
                tint = Color.Gray,
                modifier = Modifier.size(20.dp).clickable { onRefresh() }
            )
        }
    }
}

@Composable
fun WidgetFilterRow(
    tabState: TransportFilter,
    platforms: List<PlatformOption>,
    activePlatform: String?,
    filterHeight: String = "STANDARD",
    onTabChange: (TransportFilter) -> Unit,
    onPlatformChange: (String?) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Vehicle Type Filters
        Row(verticalAlignment = Alignment.CenterVertically) {
            WidgetSegmentButton(R.drawable.ic_widget_bus, tabState == TransportFilter.BUS, UestraColors.AccentRed, filterHeight) { onTabChange(if (tabState == TransportFilter.BUS) TransportFilter.ALL else TransportFilter.BUS) }
            Spacer(modifier = Modifier.width(4.dp))
            WidgetSegmentButton(R.drawable.ic_widget_tram, tabState == TransportFilter.TRAM, UestraColors.LineBlue, filterHeight) { onTabChange(if (tabState == TransportFilter.TRAM) TransportFilter.ALL else TransportFilter.TRAM) }
        }

        // Steig-Filter wie im Widget: Chips mindestens so breit wie ein Bus/Bahn-Button,
        // mindestens ein halber Button Abstand nach links. Passen nicht alle → „Steig ▾“ mit Auswahl.
        val buttonWidth = filterSegmentSize(filterHeight).first
        val gap = buttonWidth / 2
        Spacer(modifier = Modifier.width(gap))
        if (platforms.size >= 2) {
            BoxWithConstraints(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                // Wie im Widget: „▾“ hinter den Chips öffnet die Steig-Liste und zählt als Chip mit.
                val fits = de.dhde.hannover.departures.widget.data.platformChipsFit(
                    platforms.map { it.label } + "▾", maxWidth.value.toInt(), minChipDp = buttonWidth.value.toInt()
                )
                if (fits) {
                    Row(horizontalArrangement = Arrangement.spacedBy(de.dhde.hannover.departures.widget.data.PLATFORM_CHIP_GAP_DP.dp)) {
                        platforms.forEach { p ->
                            PlatformChip(p, activePlatform == p.id, filterHeight) {
                                onPlatformChange(if (activePlatform == p.id) null else p.id)
                            }
                        }
                        PlatformPickerButton(platforms, activePlatform, filterHeight, onPlatformChange, compact = true)
                    }
                } else {
                    PlatformPickerButton(platforms, activePlatform, filterHeight, onPlatformChange)
                }
            }
        }
    }
}

fun filterSegmentSize(mode: String): Triple<androidx.compose.ui.unit.Dp, androidx.compose.ui.unit.Dp, androidx.compose.ui.unit.Dp> = when (mode) {
    "KOMPAKT" -> Triple(28.dp, 20.dp, 12.dp)
    "GROSS"   -> Triple(40.dp, 30.dp, 20.dp)
    else      -> Triple(34.dp, 24.dp, 16.dp)
}
fun favoritesButtonSize(mode: String): Pair<androidx.compose.ui.unit.Dp, androidx.compose.ui.unit.TextUnit> = when (mode) {
    "KOMPAKT" -> 2.dp to 10.sp
    "GROSS"   -> 10.dp to 13.sp
    else      -> 6.dp to 11.sp
}
fun groupedSubFontSize(mode: String): androidx.compose.ui.unit.TextUnit = when (mode) {
    "KLEIN" -> 9.sp
    "GROSS" -> 13.sp
    else    -> 10.sp
}

@Composable
fun SegmentButtonVisual(iconRes: Int, isActive: Boolean, activeColor: Color, mode: String) {
    val bgColor = if (isActive) activeColor else UestraColors.ChipInactive
    val (width, height, iconSize) = filterSegmentSize(mode)
    Box(
        modifier = Modifier.size(width, height).clip(RoundedCornerShape(6.dp)).background(bgColor),
        contentAlignment = Alignment.Center
    ) {
        Icon(androidx.compose.ui.res.painterResource(iconRes), contentDescription = null, tint = Color.White, modifier = Modifier.size(iconSize))
    }
}

@Composable
fun PlatformChip(p: PlatformOption, isActive: Boolean, mode: String, onClick: () -> Unit) {
    val (width, height, _) = filterSegmentSize(mode)
    // Wie im Widget: Linienfarbe des Steigs, inaktiv gedimmt; mindestens so breit wie ein Bus/Bahn-Button.
    val (bg, fg) = UestraColors.lineColors(p.color)
    Box(
        modifier = Modifier
            .widthIn(min = width)
            .height(height)
            .clip(RoundedCornerShape(6.dp))
            .background(if (isActive) bg else bg.copy(alpha = 0.35f))
            .clickable { onClick() }
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(p.label, color = if (isActive) fg else Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

/** „Steig ▾“-Button mit Auswahlmenü (Linien + Ziele je Steig), wenn nicht alle Chips passen. */
@Composable
fun PlatformPickerButton(
    platforms: List<PlatformOption>,
    activePlatform: String?,
    mode: String,
    onPlatformChange: (String?) -> Unit,
    /** true: nur „▾“ in Chip-Größe (hinter den Chips), false: „Steig ▾“ bzw. „#3 ▾“. */
    compact: Boolean = false
) {
    var open by remember { mutableStateOf(false) }
    val (width, height, _) = filterSegmentSize(mode)
    val active = platforms.firstOrNull { it.id == activePlatform }.takeIf { !compact }
    val (bg, fg) = active?.let { UestraColors.lineColors(it.color) } ?: (UestraColors.ChipInactive to Color.White)
    Box {
        Box(
            modifier = Modifier
                .then(if (compact) Modifier.width(width) else Modifier)
                .height(height)
                .clip(RoundedCornerShape(6.dp))
                .background(bg)
                .clickable { open = true }
                .padding(horizontal = if (compact) 0.dp else 12.dp),
            contentAlignment = Alignment.Center
        ) {
            val label = if (compact) "▾" else (active?.label ?: stringResource(R.string.platform_button)) + " ▾"
            Text(label, color = fg, fontSize = if (compact) 14.sp else 12.sp, fontWeight = FontWeight.Bold, maxLines = 1)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, containerColor = UestraColors.CardBg) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.platform_all), color = if (activePlatform == null) UestraColors.Teal else Color.White, fontWeight = FontWeight.Bold) },
                onClick = { open = false; onPlatformChange(null) }
            )
            platforms.forEach { p ->
                val (pbg, pfg) = UestraColors.lineColors(p.color)
                DropdownMenuItem(
                    leadingIcon = {
                        Box(
                            modifier = Modifier.size(40.dp, 28.dp).clip(RoundedCornerShape(6.dp)).background(pbg),
                            contentAlignment = Alignment.Center
                        ) { Text(p.label, color = pfg, fontSize = 13.sp, fontWeight = FontWeight.Bold) }
                    },
                    text = {
                        Column {
                            Text(p.lines.joinToString("  "), color = if (activePlatform == p.id) UestraColors.Teal else Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1)
                            p.destinations.take(3).joinToString(", ").takeIf { it.isNotBlank() }?.let {
                                Text("→ $it", color = UestraColors.TextSub, fontSize = 12.sp, maxLines = 1)
                            }
                        }
                    },
                    onClick = { open = false; onPlatformChange(p.id) }
                )
            }
        }
    }
}

@Composable
fun WidgetSegmentButton(iconRes: Int, isActive: Boolean, activeColor: Color, filterHeight: String = "STANDARD", onClick: () -> Unit) {
    Box(modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable { onClick() }) {
        SegmentButtonVisual(iconRes, isActive, activeColor, filterHeight)
    }
}

@Composable
fun WidgetFlatDepartureRow(
    dep: FlatDeparture, 
    subsequentDepartures: List<FlatDeparture> = emptyList(),
    timeDisplayMode: String, 
    isWarning: Boolean, 
    groupedFontSize: String = "STANDARD",
    countdownFormat: String = TimeFormat.DEFAULT_COUNTDOWN,
    clockFormat: String = TimeFormat.DEFAULT_CLOCK,
    now: java.time.Instant = java.time.Instant.now(),
    onInfoClick: (InfoDialogData) -> Unit = {}
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 1.dp)
            .clip(RoundedCornerShape(6.dp))
            .padding(vertical = 4.dp, horizontal = 6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            WidgetLineBadge(dep.lineShort, dep.isBus)
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = dep.destination ?: stringResource(R.string.common_unknown),
                color = Color.White,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )

            val timeText = TimeFormat.formatDepartureTime(
                timeDisplayMode, dep.departureTime, countdownFormat, clockFormat, isWarning, now = now,
                nowLabel = stringResource(R.string.common_time_now),
                goneLabel = stringResource(R.string.common_time_gone)
            )

            val hasDelay = (dep.delayMinutes ?: 0) > 0
            val delayText = if (hasDelay) " (+${dep.delayMinutes})" else ""

            var finalTimeText = timeText + delayText
            if (dep.isCancelled) {
                finalTimeText = finalTimeText.map { it + "\u0336" }.joinToString("")
            }

            val timeColor = when {
                isWarning -> Color.Gray
                dep.isCancelled -> UestraColors.AccentRed
                hasDelay -> UestraColors.Warning
                else -> UestraColors.OkGreen
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(
                    text = finalTimeText,
                    color = timeColor,
                    fontSize = 14.sp,
                    fontWeight = if (isWarning) FontWeight.Normal else FontWeight.Bold,
                    fontStyle = if (isWarning) androidx.compose.ui.text.font.FontStyle.Italic else androidx.compose.ui.text.font.FontStyle.Normal
                )

                if (subsequentDepartures.isNotEmpty()) {
                    val subFontSize = groupedSubFontSize(groupedFontSize)
                    val subText = subsequentDepartures.joinToString(", ") { subDep ->
                        var t = TimeFormat.formatShortTime(timeDisplayMode, subDep.departureTime, now = now)
                        if (subDep.isCancelled) t = t.map { it + "\u0336" }.joinToString("")
                        t
                    }
                    Text(
                        text = subText,
                        color = UestraColors.TextSub,
                        fontSize = subFontSize,
                        fontWeight = FontWeight.Normal
                    )
                }
            }
        }

        if (dep.isCancelled) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 42.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.main_preview_cancelled),
                    color = UestraColors.AccentRed,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(end = 8.dp)
                )
            }
        }
    }
}

@Composable
fun DuplicateBlob(name: String, modifier: Modifier = Modifier) {
    val hash = name.hashCode()
    // Generate a vibrant color from the hash
    val color = Color(
        red = ((hash shr 16) and 0xFF) / 255f * 0.6f + 0.4f,
        green = ((hash shr 8) and 0xFF) / 255f * 0.6f + 0.4f,
        blue = (hash and 0xFF) / 255f * 0.6f + 0.4f
    )
    
    // Generate a pseudo-random shape based on the hash
    val random = java.util.Random(hash.toLong())
    
    Canvas(
        modifier = modifier
            .padding(end = 12.dp)
            .size(16.dp)
    ) {
        val width = size.width
        val height = size.height
        
        // Base radius is slightly smaller to allow for "blobbiness"
        val radius = minOf(width, height) / 2f * 0.8f
        val center = androidx.compose.ui.geometry.Offset(width / 2f, height / 2f)
        
        val numPoints = 6
        val points = mutableListOf<androidx.compose.ui.geometry.Offset>()
        
        for (i in 0 until numPoints) {
            val angle = (i.toFloat() / numPoints) * 2f * Math.PI
            // Vary the radius by up to +/- 20%
            val variance = (random.nextFloat() * 0.4f - 0.2f)
            val r = radius * (1f + variance)
            
            val x = center.x + r * kotlin.math.cos(angle).toFloat()
            val y = center.y + r * kotlin.math.sin(angle).toFloat()
            points.add(androidx.compose.ui.geometry.Offset(x, y))
        }
        
        val path = Path()
        path.moveTo(points[0].x, points[0].y)
        
        for (i in 0 until numPoints) {
            val p0 = points[(i - 1 + numPoints) % numPoints]
            val p1 = points[i]
            val p2 = points[(i + 1) % numPoints]
            val p3 = points[(i + 2) % numPoints]
            
            // Catmull-Rom to Bezier conversion for smooth curves
            val tension = 0.2f
            
            val cp1x = p1.x + (p2.x - p0.x) * tension
            val cp1y = p1.y + (p2.y - p0.y) * tension
            
            val cp2x = p2.x - (p3.x - p1.x) * tension
            val cp2y = p2.y - (p3.y - p1.y) * tension
            
            path.cubicTo(cp1x, cp1y, cp2x, cp2y, p2.x, p2.y)
        }
        
        path.close()
        
        drawPath(
            path = path,
            color = color
        )
        
        // Draw 2-4 small splatters around the blob
        val numSplatters = 2 + random.nextInt(3)
        for (i in 0 until numSplatters) {
            val splatterAngle = random.nextFloat() * 2f * Math.PI.toFloat()
            // Distance from center, outside the main blob (1.2 to 2.0 times the radius)
            val splatterDist = radius * (1.2f + random.nextFloat() * 0.8f)
            val sx = center.x + splatterDist * kotlin.math.cos(splatterAngle)
            val sy = center.y + splatterDist * kotlin.math.sin(splatterAngle)
            // Splatter radius (10% to 25% of the main radius)
            val sr = radius * (0.1f + random.nextFloat() * 0.15f)
            
            drawCircle(
                color = color,
                radius = sr,
                center = androidx.compose.ui.geometry.Offset(sx, sy)
            )
        }
    }
}

@Composable
fun WidgetLineBadge(line: String, isBus: Boolean) {
    // Gleiche Farbquelle wie die Steig-Chips (lineColor).
    val (bgColor, textColor) = UestraColors.lineColors(de.dhde.hannover.departures.widget.data.lineColor(line, isBus))

    val width = if (line.length >= 4) 42.dp else 34.dp
    Box(
        modifier = Modifier
            .size(width, 24.dp)
            .background(bgColor, RoundedCornerShape(2.dp)),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = line,
            color = textColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Visible
        )
    }
}

@Composable
fun FavoriteButtonVisual(label: String, isSelected: Boolean, mode: String, modifier: Modifier = Modifier) {
    val (vertPadding, fontSize) = favoritesButtonSize(mode)
    val bgColor = if (isSelected) UestraColors.LineBlue else UestraColors.ChipInactive
    Box(
        modifier = modifier.clip(RoundedCornerShape(6.dp)).background(bgColor).padding(vertical = vertPadding),
        contentAlignment = Alignment.Center
    ) {
        Text(text = label, color = Color.White, fontSize = fontSize, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal, maxLines = 1)
    }
}

@Composable
fun WidgetFavoritesRow(
    favorites: List<de.dhde.hannover.departures.widget.data.FavoriteStation>,
    currentStationId: String?,
    maxFavorites: Int,
    maxFavRows: Int,
    favoritesHeight: String = "STANDARD",
    onSelect: (de.dhde.hannover.departures.widget.data.FavoriteStation) -> Unit
) {
    if (favorites.isEmpty() || maxFavorites <= 0 || maxFavRows <= 0) return

    Column(modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
        val visibleFavs = favorites.take(maxFavorites * maxFavRows)
        visibleFavs.chunked(maxFavorites).forEach { chunk ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                chunk.forEach { fav ->
                    val label = fav.alias ?: fav.name.replace(Regex("\\bHannover\\b", RegexOption.IGNORE_CASE), "").replace(Regex("[,/()]+"), " ").trim().split(" ").firstOrNull() ?: fav.name
                    val shortLabel = if (label.length > 8) label.take(7) + "." else label
                    val isSelected = fav.safeUniqueId == currentStationId

                    Box(modifier = Modifier.weight(1f).clickable { onSelect(fav) }) {
                        FavoriteButtonVisual(shortLabel, isSelected, favoritesHeight, Modifier.fillMaxWidth())
                    }
                }

                // Fill remaining space if chunk is smaller than maxFavorites
                val missing = maxFavorites - chunk.size
                repeat(missing) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
fun SearchScreen(repo: FavoritesRepository) {
    val scope      = rememberCoroutineScope()
    var query      by remember { mutableStateOf("") }
    var results    by remember { mutableStateOf<List<Pair<StationSearchResult, Float?>>>(emptyList()) }
    var isSearching by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }

    val favorites        by repo.favoritesFlow.collectAsState(initial = emptyList())
    val activeStationId  by repo.activeStationId.collectAsState(initial = null)

    val context = LocalContext.current
    // Konfigurationsbewusst (Sprachwechsel): Ressourcen über LocalResources statt LocalContext.
    val resources = androidx.compose.ui.platform.LocalResources.current
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val stopsRepo = remember { de.dhde.hannover.departures.widget.data.StopsRepository(context) }

    val lastLocation = remember {
        val hasPermission = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (hasPermission) {
            val locationManager = context.getSystemService(android.content.Context.LOCATION_SERVICE) as android.location.LocationManager
            try {
                locationManager.getLastKnownLocation(android.location.LocationManager.PASSIVE_PROVIDER)
                    ?: locationManager.getLastKnownLocation(android.location.LocationManager.NETWORK_PROVIDER)
            } catch (e: SecurityException) { null }
        } else null
    }

    // Debounced search
    LaunchedEffect(query) {
        delay(400)
        isSearching = true
        searchError = null
        try {
            val allStops = stopsRepo.getAllStops()
            
            val filteredStops = if (query.isBlank()) {
                allStops
            } else {
                allStops.filter { de.dhde.hannover.departures.widget.data.stopNameMatches(it.name, query) }
            }

            val stopsWithDistances = filteredStops.map { stop ->
                var dist: Float? = null
                if (lastLocation != null && stop.lat != null && stop.lon != null) {
                    val resultsArr = FloatArray(1)
                    android.location.Location.distanceBetween(
                        lastLocation.latitude, lastLocation.longitude,
                        stop.lat, stop.lon,
                        resultsArr
                    )
                    dist = resultsArr[0]
                }
                stop to dist
            }

            results = stopsWithDistances.sortedWith(compareBy({ it.second ?: Float.MAX_VALUE }, { it.first.name })).take(5)
        } catch (e: Exception) {
            searchError = resources.getString(R.string.main_search_failed, e.message?.take(40))
        } finally {
            isSearching = false
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(UestraColors.DarkBg),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            SectionLabel(stringResource(R.string.main_search_section))
            OutlinedTextField(
                value         = query,
                onValueChange = { query = it },
                placeholder   = { Text(stringResource(R.string.main_search_placeholder), color = UestraColors.TextSub) },
                leadingIcon   = {
                    if (isSearching)
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), color = UestraColors.Teal, strokeWidth = 2.dp)
                    else
                        Icon(Icons.Default.Search, null, tint = UestraColors.TextSub)
                },
                singleLine  = true,
                colors      = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor   = UestraColors.Teal,
                    unfocusedBorderColor = UestraColors.BorderSubtle,
                    focusedTextColor     = UestraColors.TextMain,
                    unfocusedTextColor   = UestraColors.TextMain,
                    cursorColor          = UestraColors.Teal
                ),
                modifier = Modifier.fillMaxWidth(),
                shape    = RoundedCornerShape(12.dp)
            )

            searchError?.let {
                Text(it, color = UestraColors.AccentRed, fontSize = 11.sp, modifier = Modifier.padding(top = 4.dp))
            }
        }

        if (results.isNotEmpty()) {
            item { SectionLabel(stringResource(R.string.main_search_results)) }
            items(results) { item ->
                val location = item.first
                val dist = item.second
                val isFav   = favorites.any { it.id == location.id }
                val isActive = location.id == activeStationId

                val distText = dist?.let {
                    if (it >= 1000) {
                        String.format(locale, "%.1f km", it / 1000f)
                    } else {
                        "${it.toInt()} m"
                    }
                }

                SearchResultRow(
                    location = location,
                    distanceText = distText,
                    isFav    = isFav,
                    isActive = isActive,
                    onToggleFav = {
                        scope.launch {
                            if (isFav) repo.removeAllFavoritesByStationId(location.id)
                            else       repo.addFavorite(location.id, location.name)
                        }
                    }
                )
            }
        }
    }
}

@Composable
fun FavoritesScreen(repo: FavoritesRepository) {
    val scope = rememberCoroutineScope()
    val favoritesFromRepo by repo.favoritesFlow.collectAsState(initial = emptyList())
    val activeFavoriteUniqueId by repo.activeFavoriteUniqueId.collectAsState(initial = null)
    val allowDuplicates by repo.allowDuplicatesFlow.collectAsState(initial = false)

    // Lokaler State für die Reihenfolge
    var listState by remember { mutableStateOf(favoritesFromRepo) }
    val itemHeights = remember { mutableStateMapOf<String, Float>() }
    var filterDialogFav by remember { mutableStateOf<de.dhde.hannover.departures.widget.data.FavoriteStation?>(null) }
    
    if (filterDialogFav != null) {
        LineFilterDialog(
            fav = filterDialogFav!!,
            repo = repo,
            onDismiss = { filterDialogFav = null }
        )
    }
    
    // Sync mit Repository
    LaunchedEffect(favoritesFromRepo) {
        val currentIds = listState.map { it.safeUniqueId }.toSet()
        val repoIds = favoritesFromRepo.map { it.safeUniqueId }.toSet()
        
        if (currentIds != repoIds) {
            // Elemente wurden hinzugefügt oder entfernt -> kompletter Reset
            listState = favoritesFromRepo
        } else {
            // Die Elemente sind gleich. Wir updaten die Eigenschaften (Alias, Filter), 
            // behalten aber die lokale Reihenfolge von listState, um Drag&Drop nicht zu stören.
            val repoMap = favoritesFromRepo.associateBy { it.safeUniqueId }
            listState = listState.mapNotNull { localFav ->
                repoMap[localFav.safeUniqueId]
            }
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(UestraColors.DarkBg),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { SectionLabel(stringResource(R.string.main_fav_section)) }

        if (listState.isEmpty()) {
            item {
                Text(stringResource(R.string.main_fav_empty), color = UestraColors.TextSub, fontSize = 13.sp)
            }
        } else {
            itemsIndexed(listState, key = { _, it -> it.safeUniqueId }) { index, fav ->
                FavoriteRow(
                    fav      = fav,
                    isActive = fav.safeUniqueId == activeFavoriteUniqueId,
                    onSelect = { scope.launch { repo.setActiveStation(fav.safeUniqueId, fav.name) } },
                    onDelete = { scope.launch { repo.removeFavoriteByUniqueId(fav.safeUniqueId)         } },
                    onAlias  = { alias -> scope.launch { repo.setFavoriteAlias(fav.safeUniqueId, alias) } },
                    onFilter = { filterDialogFav = fav },
                    onDuplicate = { scope.launch { repo.duplicateFavorite(fav.safeUniqueId) } },
                    onMove   = { from, to ->
                        if (from != to && from in listState.indices && to in listState.indices) {
                            val newList = listState.toMutableList()
                            val item = newList.removeAt(from)
                            newList.add(to, item)
                            listState = newList
                            scope.launch { repo.updateFavoritesOrder(newList) }
                        }
                    },
                    getHeight = { targetIndex ->
                        if (targetIndex in listState.indices) {
                            itemHeights[listState[targetIndex].safeUniqueId] ?: 0f
                        } else 0f
                    },
                    onHeightMeasured = { height ->
                        itemHeights[fav.safeUniqueId] = height
                    },
                    allowDuplicates = allowDuplicates,
                    index = index,
                    totalCount = listState.size
                )
            }
        }
    }
}

@Composable
fun HelpScreen() {
    val context = LocalContext.current
    // Konfigurationsbewusst (Sprachwechsel): Ressourcen über LocalResources statt LocalContext.
    val resources = androidx.compose.ui.platform.LocalResources.current
    val scope = rememberCoroutineScope()
    val sessionStore = remember { de.dhde.hannover.departures.widget.data.WidgetSessionStore(context) }
    val debugMode by sessionStore.debugModeFlow().collectAsState(initial = false)
    val versionName = remember {
        try { context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?" }
        catch (_: Exception) { "?" }
    }
    var tapCount by remember { mutableStateOf(0) }
    var lastTapMs by remember { mutableStateOf(0L) }
    LazyColumn(
        modifier = Modifier.fillMaxSize().background(UestraColors.DarkBg),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item { SectionLabel(stringResource(R.string.main_help_support_section)) }
        item {
            val context = LocalContext.current
            val intentHandler = { url: String ->
                val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
                context.startActivity(intent)
            }
            Column(modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = { intentHandler("https://www.buymeacoffee.com/dhde") },
                    colors = ButtonDefaults.buttonColors(containerColor = UestraColors.ButtonYellow),
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Icon(Icons.Default.Favorite, contentDescription = null, tint = Color.Black)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.main_help_donate), color = Color.Black, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { intentHandler("https://github.com/dhde/hannover-departures-widget") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(8.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, UestraColors.TextSub)
                ) {
                    Icon(Icons.Default.Search, contentDescription = null, tint = UestraColors.TextMain)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.main_help_source_github), color = UestraColors.TextMain)
                }
            }
        }
        
        item { SectionLabel(stringResource(R.string.main_help_features_section)) }
        item { WidgetFeaturesCard() }
        
        item { SectionLabel(stringResource(R.string.main_help_interaction_section)) }
        item { InteractionCard() }
        
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = UestraColors.CardBg.copy(alpha = 0.5f)),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        stringResource(R.string.main_help_legal_title),
                        color = UestraColors.AccentRed,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        stringResource(R.string.main_help_legal_text),
                        color = UestraColors.TextSub,
                        fontSize = 11.sp,
                        lineHeight = 16.sp
                    )
                }
            }
        }
        item {
            Text(
                text = stringResource(R.string.main_help_version, versionName),
                color = UestraColors.TextSub,
                fontSize = 11.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp, bottom = 8.dp)
                    .clickable {
                        val now = System.currentTimeMillis()
                        tapCount = if (now - lastTapMs > 2000L) 1 else tapCount + 1
                        lastTapMs = now
                        if (tapCount >= 7) {
                            tapCount = 0
                            scope.launch {
                                val newState = !debugMode
                                sessionStore.setDebugMode(newState)
                                android.widget.Toast.makeText(
                                    context,
                                    if (newState) resources.getString(R.string.main_help_debug_enabled) else resources.getString(R.string.main_help_debug_disabled),
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                    .padding(vertical = 8.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
        }
    }
}

@Composable
private fun HelpItem(icon: @Composable () -> Unit, title: String, description: String) {
    Row(verticalAlignment = Alignment.Top, modifier = Modifier.fillMaxWidth()) {
        Box(modifier = Modifier.width(36.dp), contentAlignment = Alignment.CenterStart) {
            icon()
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = UestraColors.TextMain, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            Spacer(Modifier.height(4.dp))
            Text(description, color = UestraColors.TextSub, fontSize = 12.sp, lineHeight = 18.sp)
        }
    }
}

@Composable
private fun WidgetFeaturesCard() {
    Card(
        colors = CardDefaults.cardColors(containerColor = UestraColors.CardBg),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            HelpItem(
                icon = {
                    Icon(androidx.compose.ui.res.painterResource(android.R.drawable.ic_dialog_info), null, tint = UestraColors.Amber, modifier = Modifier.size(20.dp))
                },
                title = stringResource(R.string.main_help_messages_title),
                description = stringResource(R.string.main_help_messages_desc)
            )
            HorizontalDivider(color = UestraColors.Divider, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
            HelpItem(
                icon = {
                    Text("1", color = UestraColors.Teal, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                },
                title = stringResource(R.string.main_help_quick_title),
                description = stringResource(R.string.main_help_quick_desc)
            )
            HorizontalDivider(color = UestraColors.Divider, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
            HelpItem(
                icon = {
                    Text("#1", color = UestraColors.LineBlue, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                },
                title = stringResource(R.string.main_help_platforms_title),
                description = stringResource(R.string.main_help_platforms_desc)
            )
            HorizontalDivider(color = UestraColors.Divider, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
            HelpItem(
                icon = {
                    Icon(Icons.Default.Settings, null, tint = UestraColors.Teal, modifier = Modifier.size(20.dp))
                },
                title = stringResource(R.string.main_help_size_title),
                description = stringResource(R.string.main_help_size_desc)
            )
        }
    }
}

@Composable
private fun InteractionCard() {
    Card(
        colors = CardDefaults.cardColors(containerColor = UestraColors.CardBg),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            HelpItem(
                icon = {
                    Text("5", color = UestraColors.Teal, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                },
                title = stringResource(R.string.main_help_time_title),
                description = stringResource(R.string.main_help_time_desc)
            )
            HorizontalDivider(color = UestraColors.Divider, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
            HelpItem(
                icon = {
                    Icon(Icons.Default.Refresh, null, tint = UestraColors.Teal, modifier = Modifier.size(20.dp))
                },
                title = stringResource(R.string.main_help_refresh_title),
                description = stringResource(R.string.main_help_refresh_desc)
            )
            HorizontalDivider(color = UestraColors.Divider, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
            HelpItem(
                icon = {
                    Icon(Icons.Default.LocationOn, null, tint = UestraColors.Teal, modifier = Modifier.size(20.dp))
                },
                title = stringResource(R.string.main_help_gps_title),
                description = stringResource(R.string.main_help_gps_desc)
            )
        }
    }
}

// ── Composable Helpers ───────────────────────────────────────────────────────

@Composable
fun SectionLabel(text: String) {
    Text(
        text     = text.uppercase(),
        color    = UestraColors.TextSub,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 1.2.sp,
        modifier = Modifier.padding(bottom = 6.dp)
    )
}

@Composable
private fun SearchResultRow(
    location: StationSearchResult,
    distanceText: String?,
    isFav: Boolean,
    isActive: Boolean,
    onToggleFav: () -> Unit
) {
    Card(
        colors  = CardDefaults.cardColors(
            containerColor = if (isActive) UestraColors.TealSurface else UestraColors.CardBg
        ),
        shape   = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onToggleFav() }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                val displayName = location.name.substringAfter(", ").ifBlank { location.name }
                Text(
                    displayName,
                    color      = if (isActive) UestraColors.Teal else UestraColors.TextMain,
                    fontWeight = FontWeight.SemiBold,
                    fontSize   = 14.sp
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (displayName != location.name) {
                        Text(location.name, color = UestraColors.TextSub, fontSize = 11.sp)
                    }
                    if (distanceText != null) {
                        if (displayName != location.name) {
                            Text(" • ", color = UestraColors.TextSub, fontSize = 11.sp)
                        }
                        Text(distanceText, color = UestraColors.TextSub, fontSize = 11.sp)
                    }
                }
            }
            if (isActive) {
                Text(stringResource(R.string.main_search_active), color = UestraColors.Teal, fontWeight = FontWeight.Bold, fontSize = 10.sp, 
                    modifier = Modifier.background(UestraColors.Teal.copy(0.1f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp, vertical = 2.dp))
                Spacer(Modifier.width(8.dp))
            }
            IconButton(onClick = onToggleFav) {
                Icon(
                    if (isFav) Icons.Filled.Star else Icons.Outlined.Star,
                    contentDescription = if (isFav) stringResource(R.string.main_search_fav_remove) else stringResource(R.string.main_search_fav_add),
                    tint = if (isFav) UestraColors.FavoriteGold else UestraColors.TextSub
                )
            }
        }
    }
}

@Composable
private fun FavoriteRow(
    fav: de.dhde.hannover.departures.widget.data.FavoriteStation,
    isActive: Boolean,
    onSelect: () -> Unit,
    onDelete: () -> Unit,
    onAlias: (String?) -> Unit,
    onFilter: () -> Unit,
    onDuplicate: () -> Unit,
    onMove: (Int, Int) -> Unit,
    getHeight: (Int) -> Float,
    onHeightMeasured: (Float) -> Unit,
    allowDuplicates: Boolean,
    index: Int,
    totalCount: Int
) {
    val currentIndex by rememberUpdatedState(index)
    var showAliasDialog by remember { mutableStateOf(false) }
    var aliasText by remember { mutableStateOf(fav.alias ?: "") }

    if (showAliasDialog) {
        AlertDialog(
            onDismissRequest = { showAliasDialog = false },
            title   = { Text(stringResource(R.string.main_fav_alias_title, fav.name)) },
            text    = {
                OutlinedTextField(
                    value = aliasText,
                    onValueChange = { aliasText = it },
                    placeholder = { Text(stringResource(R.string.main_fav_alias_placeholder)) },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    onAlias(aliasText)
                    showAliasDialog = false
                }) { Text(stringResource(R.string.main_save)) }
            },
            dismissButton = {
                TextButton(onClick = { showAliasDialog = false }) { Text(stringResource(R.string.main_cancel)) }
            }
        )
    }

    val density = LocalDensity.current
    var dragOffset by remember { mutableStateOf(0f) }
    var rowHeightPx by remember { mutableStateOf(0) }

    Card(
        colors  = CardDefaults.cardColors(
            containerColor = if (isActive) UestraColors.TealSurface else UestraColors.CardBg
        ),
        shape   = RoundedCornerShape(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .offset(y = dragOffset.dp)
            .zIndex(if (dragOffset != 0f) 1f else 0f)
            .onGloballyPositioned { 
                val h = it.size.height.toFloat() / density.density
                if (rowHeightPx != it.size.height) {
                    rowHeightPx = it.size.height
                    onHeightMeasured(h)
                }
            }
            .clickable { onSelect() }
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Real Drag Handle
            Icon(
                Icons.Default.DragHandle,
                contentDescription = stringResource(R.string.main_fav_move),
                tint = if (dragOffset != 0f) UestraColors.Teal else UestraColors.TextSub,
                modifier = Modifier
                    .size(32.dp)
                    .padding(end = 8.dp)
                    .pointerInput(fav.id) {
                        detectDragGesturesAfterLongPress(
                            onDragStart = { /* optional feedback */ },
                            onDrag = { change, dragAmount ->
                                change.consume()
                                val deltaDp = with(density) { dragAmount.y.toDp() }.value
                                dragOffset += deltaDp
                                
                                val myHeight = if (rowHeightPx > 0) rowHeightPx / density.density else 50f
                                
                                if (dragOffset > 0 && currentIndex < totalCount - 1) {
                                    val targetHeight = getHeight(currentIndex + 1).takeIf { it > 0 } ?: 50f
                                    val distanceBetweenCenters = (myHeight / 2f) + 12f + (targetHeight / 2f)
                                    val threshold = distanceBetweenCenters / 2f
                                    
                                    if (dragOffset > threshold) {
                                        onMove(currentIndex, currentIndex + 1)
                                        dragOffset -= (targetHeight + 12f)
                                    }
                                } else if (dragOffset < 0 && currentIndex > 0) {
                                    val targetHeight = getHeight(currentIndex - 1).takeIf { it > 0 } ?: 50f
                                    val distanceBetweenCenters = (myHeight / 2f) + 12f + (targetHeight / 2f)
                                    val threshold = distanceBetweenCenters / 2f
                                    
                                    if (dragOffset < -threshold) {
                                        onMove(currentIndex, currentIndex - 1)
                                        dragOffset += (targetHeight + 12f)
                                    }
                                }
                            },
                            onDragEnd = { dragOffset = 0f },
                            onDragCancel = { dragOffset = 0f }
                        )
                    }
            )
            
            if (allowDuplicates) {
                DuplicateBlob(name = fav.name)
            }
            
            Column(Modifier.weight(1f)) {
                // Remove "Hannover " prefix if there is no alias, to save space
                val cleanName = fav.name.removePrefix("Hannover ").trim()
                val displayName = fav.alias ?: cleanName.substringAfter(", ").ifBlank { cleanName }
                
                Text(
                    text       = displayName,
                    color      = if (isActive) UestraColors.Teal else UestraColors.TextMain,
                    fontWeight = FontWeight.SemiBold,
                    fontSize   = 14.sp,
                    maxLines   = 1,
                    overflow   = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                )
                
                // Only show the official name as subtitle if an alias is actively used
                if (!fav.alias.isNullOrBlank()) {
                    Text(
                        text     = fav.name, 
                        color    = UestraColors.TextSub,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
                    )
                }
            }

            if (allowDuplicates) {
                Column(horizontalAlignment = Alignment.End) {
                    Row {
                        IconButton(onClick = { showAliasDialog = true }, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Default.Edit, stringResource(R.string.main_fav_edit_alias), tint = UestraColors.Teal, modifier = Modifier.size(20.dp))
                        }
                        IconButton(onClick = onFilter, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Default.FilterList, stringResource(R.string.main_fav_filter_lines), tint = if (fav.filteredLines != null) UestraColors.FavoriteGold else UestraColors.Teal, modifier = Modifier.size(20.dp))
                        }
                    }
                    Row {
                        IconButton(onClick = onDuplicate, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Default.Add, stringResource(R.string.main_fav_duplicate), tint = UestraColors.Teal, modifier = Modifier.size(20.dp))
                        }
                        IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                            Icon(Icons.Default.Delete, stringResource(R.string.main_fav_delete), tint = UestraColors.AccentRed, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            } else {
                Row(horizontalArrangement = Arrangement.End) {
                    IconButton(onClick = { showAliasDialog = true }, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Default.Edit, stringResource(R.string.main_fav_edit_alias), tint = UestraColors.Teal, modifier = Modifier.size(20.dp))
                    }
                    IconButton(onClick = onFilter, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Default.FilterList, stringResource(R.string.main_fav_filter_lines), tint = if (fav.filteredLines != null) UestraColors.FavoriteGold else UestraColors.Teal, modifier = Modifier.size(20.dp))
                    }
                    IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.Default.Delete, stringResource(R.string.main_fav_delete), tint = UestraColors.AccentRed, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun HelpCard() {
    Card(
        colors = CardDefaults.cardColors(containerColor = UestraColors.CardBg),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            HelpItem(
                icon = { 
                    Text("1", color = UestraColors.Teal, fontWeight = FontWeight.Bold, fontSize = 18.sp) 
                },
                title = stringResource(R.string.main_help_quick_title),
                description = stringResource(R.string.main_help_quick_desc)
            )
            HorizontalDivider(color = UestraColors.Divider, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
            HelpItem(
                icon = { 
                    Text("#1", color = UestraColors.LineBlue, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                },
                title = stringResource(R.string.main_help_platforms_title),
                description = stringResource(R.string.main_help_platforms_desc)
            )
            HorizontalDivider(color = UestraColors.Divider, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
            HelpItem(
                icon = { 
                    Text("5", color = UestraColors.Teal, fontWeight = FontWeight.Bold, fontSize = 18.sp) 
                },
                title = stringResource(R.string.main_help_time_title),
                description = stringResource(R.string.main_help_time_desc_short)
            )
            HorizontalDivider(color = UestraColors.Divider, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
            HelpItem(
                icon = { 
                    Icon(Icons.Default.Refresh, null, tint = UestraColors.Teal, modifier = Modifier.size(20.dp))
                },
                title = stringResource(R.string.main_help_refresh_title),
                description = stringResource(R.string.main_help_refresh_desc_legacy)
            )
            HorizontalDivider(color = UestraColors.Divider, thickness = 1.dp, modifier = Modifier.padding(vertical = 12.dp))
            HelpItem(
                icon = { 
                    Icon(Icons.Default.LocationOn, null, tint = UestraColors.Teal, modifier = Modifier.size(20.dp))
                },
                title = stringResource(R.string.main_help_gps_title),
                description = stringResource(R.string.main_help_gps_desc)
            )
        }
    }
}


@Composable
fun LineFilterDialog(
    fav: de.dhde.hannover.departures.widget.data.FavoriteStation,
    repo: FavoritesRepository,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var isLoading by remember { mutableStateOf(true) }
    // Linien gruppiert nach Verkehrsmittel: (Typ-Name -> sortierte Linien). Nur global aktive Typen.
    var groups by remember { mutableStateOf<List<Pair<String, List<String>>>>(emptyList()) }
    var selectedLines by remember { mutableStateOf<Set<String>>(fav.filteredLines ?: emptySet()) }
    var hasLoaded by remember { mutableStateOf(false) }
    // Nur Linien anbieten, deren Verkehrsmittel global aktiv ist (Optionen-Häkchen).
    val activeTypes by repo.transportTypesFlow.collectAsState(initial = setOf("Stadtbahn", "Bus", "S-Bahn", "DB"))

    LaunchedEffect(fav.id, activeTypes) {
        isLoading = true
        try {
            val response = de.dhde.hannover.departures.widget.api.UestraApi.create().getDepartures(fav.id, de.dhde.hannover.departures.widget.api.UestraApi.DEFAULT_DEP_SEQUENCE)
            val deps = response.departures ?: emptyList()
            // Jede Linie genau einem Verkehrsmittel zuordnen (gleiche Klassifikation wie sonst).
            val lineType = mutableMapOf<String, String>()
            deps.forEach { d ->
                val t = when {
                    d.isFernbus -> "Fernbus"
                    d.isDB -> "DB"
                    d.isSBahn -> "S-Bahn"
                    d.isTram -> "Stadtbahn"
                    d.isBus -> "Bus"
                    else -> null
                }
                if (t != null) lineType.putIfAbsent(d.lineShort, t)
            }
            // Anzeige-Reihenfolge der Gruppen; nur global aktive Typen, nur nicht-leere Gruppen.
            val typeOrder = listOf("Stadtbahn", "S-Bahn", "Bus", "DB", "Fernbus")
            val lineSort = compareBy<String>({ it.toIntOrNull() ?: Int.MAX_VALUE }, { it })
            groups = typeOrder
                .filter { it in activeTypes }
                .map { type -> type to lineType.filterValues { it == type }.keys.sortedWith(lineSort) }
                .filter { it.second.isNotEmpty() }
            val available = groups.flatMap { it.second }.toSet()
            selectedLines = fav.filteredLines ?: available
        } catch (e: Exception) {
            // Ignoriere Fehler, zeige leere Liste
        } finally {
            isLoading = false
            hasLoaded = true
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { 
            val titleName = fav.alias ?: fav.name.substringBefore(",")
            Text(stringResource(R.string.main_line_filter_title, titleName), color = UestraColors.Teal, fontSize = 18.sp, fontWeight = FontWeight.Bold) 
        },
        text = {
            if (isLoading) {
                Box(modifier = Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = UestraColors.Teal)
                }
            } else if (groups.isEmpty()) {
                Text(stringResource(R.string.main_line_filter_empty), color = UestraColors.TextSub)
            } else {
                LazyColumn {
                    groups.forEach { (type, lines) ->
                        // Gruppen-Kopf pro Verkehrsmittel = „Alle an/ab" für genau diese Gruppe.
                        item(key = "header_$type") {
                            val allInGroup = lines.all { it in selectedLines }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth().clickable {
                                    selectedLines = if (allInGroup) selectedLines - lines.toSet() else selectedLines + lines
                                }.padding(top = 12.dp, bottom = 4.dp)
                            ) {
                                Checkbox(
                                    checked = allInGroup,
                                    onCheckedChange = null,
                                    colors = CheckboxDefaults.colors(checkedColor = UestraColors.Teal, uncheckedColor = UestraColors.TextSub)
                                )
                                Spacer(Modifier.width(12.dp))
                                Text(transportTypeLabel(type)?.let { stringResource(it) } ?: type, color = UestraColors.Teal, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        items(lines, key = { "line_$it" }) { line ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth().clickable {
                                    selectedLines = if (line in selectedLines) selectedLines - line else selectedLines + line
                                }.padding(start = 24.dp, top = 6.dp, bottom = 6.dp)
                            ) {
                                Checkbox(
                                    checked = line in selectedLines,
                                    onCheckedChange = null,
                                    colors = CheckboxDefaults.colors(checkedColor = UestraColors.Teal, uncheckedColor = UestraColors.TextSub)
                                )
                                Spacer(Modifier.width(12.dp))
                                Text(stringResource(R.string.main_line_label, line), color = UestraColors.TextMain, fontSize = 16.sp)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    scope.launch {
                        // Speichere null, falls alle verfügbaren Linien markiert sind (kein Filter)
                        val available = groups.flatMap { it.second }.toSet()
                        val filterToSave = if (selectedLines.containsAll(available)) null else selectedLines
                        repo.setFavoriteLineFilter(fav.safeUniqueId, filterToSave)
                        onDismiss()
                    }
                },
                enabled = hasLoaded
            ) { Text(stringResource(R.string.main_save), color = UestraColors.Teal) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.main_cancel), color = UestraColors.TextSub) }
        },
        containerColor = UestraColors.CardBg,
        titleContentColor = UestraColors.Teal,
        textContentColor = UestraColors.TextMain
    )
}

