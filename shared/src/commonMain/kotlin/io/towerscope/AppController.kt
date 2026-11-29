package io.towerscope

import io.towerscope.calc.Analyzer
import io.towerscope.calc.BusyCell
import io.towerscope.calc.BusyCells
import io.towerscope.calc.BusyLevel
import io.towerscope.calc.CellAnalysis
import io.towerscope.calc.DayPeriod
import io.towerscope.calc.Advice
import io.towerscope.calc.DeviceConditions
import io.towerscope.calc.DiagnosticInput
import io.towerscope.calc.Diagnostics
import io.towerscope.calc.Geo
import io.towerscope.calc.NeighborWatch
import io.towerscope.calc.SettingsTarget
import io.towerscope.calc.SinrSanity
import io.towerscope.calc.InsightReport
import io.towerscope.calc.Insights
import io.towerscope.data.HistoryLocation
import io.towerscope.data.HistoryRecord
import io.towerscope.data.withLocation
import io.towerscope.data.HistoryStore
import io.towerscope.data.SavedSpot
import io.towerscope.data.SignalRecord
import io.towerscope.data.SignalSampler
import io.towerscope.data.SpeedRecord
import io.towerscope.data.SpotStore
import io.towerscope.model.RadioType
import io.towerscope.data.AppSettings
import io.towerscope.data.SettingsRepository
import io.towerscope.data.SpeedPhase
import io.towerscope.data.SpeedResult
import io.towerscope.data.SpeedTestState
import io.towerscope.data.UnitSystem
import io.towerscope.data.SpeedTester
import io.towerscope.data.NoServiceRecord
import io.towerscope.data.NoServiceWatch
import io.towerscope.data.OfflineTowers
import io.towerscope.data.RetryBackoff
import io.towerscope.data.TextFile
import io.towerscope.data.TowerCache
import io.towerscope.data.TowerDatabase
import io.towerscope.model.CellObservation
import io.towerscope.model.DatabaseTower
import io.towerscope.model.GeoFix
import io.towerscope.model.RadioSnapshot
import io.towerscope.model.SignalSample
import io.towerscope.model.TowerLookup
import io.towerscope.platform.FeatureFlags
import io.towerscope.platform.PlatformServices
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/** Long-lived application state holder shared by both platforms. */
class AppController(val platform: PlatformServices) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val settingsRepo = SettingsRepository(platform.store, UnitSystem.defaultFor(platform.regionCode))
    private val http by lazy { platform.createHttpClient() }
    private val towerDb by lazy { TowerDatabase(http) }
    private val speedTester by lazy { SpeedTester(http) }

    private val _settings = MutableStateFlow(settingsRepo.load())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _snapshot = MutableStateFlow<RadioSnapshot?>(null)
    val snapshot: StateFlow<RadioSnapshot?> = _snapshot.asStateFlow()

    private val _fix = MutableStateFlow<GeoFix?>(null)
    val fix: StateFlow<GeoFix?> = _fix.asStateFlow()

    private val _heading = MutableStateFlow<Float?>(null)
    val heading: StateFlow<Float?> = _heading.asStateFlow()

    private val _declination = MutableStateFlow<Float?>(null)
    /** Magnetic declination (east positive) once known; while null, [heading] is magnetic. */
    val declination: StateFlow<Float?> = _declination.asStateFlow()

    private val _history = MutableStateFlow<List<SignalSample>>(emptyList())
    val history: StateFlow<List<SignalSample>> = _history.asStateFlow()

    private val _lookups = MutableStateFlow<Map<String, TowerLookup>>(emptyMap())
    val lookups: StateFlow<Map<String, TowerLookup>> = _lookups.asStateFlow()

    private val _nearby = MutableStateFlow<NearbyState>(NearbyState())
    val nearby: StateFlow<NearbyState> = _nearby.asStateFlow()

    private val _speed = MutableStateFlow(SpeedTestState())
    val speed: StateFlow<SpeedTestState> = _speed.asStateFlow()

    private val _speedHistory = MutableStateFlow<List<SpeedResult>>(emptyList())
    val speedHistory: StateFlow<List<SpeedResult>> = _speedHistory.asStateFlow()

    private val _radioError = MutableStateFlow<String?>(null)
    val radioError: StateFlow<String?> = _radioError.asStateFlow()

    val permissions = platform.permissions.state

    private val _conditions = MutableStateFlow(DeviceConditions())
    val conditions: StateFlow<DeviceConditions> = _conditions.asStateFlow()

    private val _advice = MutableStateFlow<List<Advice>>(emptyList())
    /** Current diagnostic findings, most important first. */
    val advice: StateFlow<List<Advice>> = _advice.asStateFlow()

    private val spotStore = SpotStore(platform.store)
    private val _spots = MutableStateFlow(spotStore.load())
    val spots: StateFlow<List<SavedSpot>> = _spots.asStateFlow()

    /** True when the modem's LTE SINR is a constant 0 dB placeholder (hidden from the UI and models). */
    private val _sinrUnreported = MutableStateFlow(false)
    val sinrUnreported: StateFlow<Boolean> = _sinrUnreported.asStateFlow()

    private val historyStore = HistoryStore(platform.historyFile)
    private val signalSampler = SignalSampler()
    private val noServiceWatch = NoServiceWatch()
    private val _longHistory = MutableStateFlow<List<HistoryRecord>>(emptyList())
    /** On-phone history of signal readings and speed tests (up to 90 days), oldest first. */
    val longHistory: StateFlow<List<HistoryRecord>> = _longHistory.asStateFlow()
    private val _busyCells = MutableStateFlow<List<BusyCell>>(emptyList())
    /** Cells that tend to be busy at certain times, learned from the history on this phone. */
    val busyCells: StateFlow<List<BusyCell>> = _busyCells.asStateFlow()
    private var historyLoaded = false
    private val _historyBackedUp = MutableStateFlow(platform.historyFile.backedUp)
    /** True when history is included in the phone's cloud backup. */
    val historyBackedUp: StateFlow<Boolean> = _historyBackedUp.asStateFlow()
    val historyBackupSupported: Boolean get() = platform.historyFile.backupSupported
    /** Identifies the phone on each reading, e.g. "samsung SM-A165M". */
    val deviceLabel: String = "${platform.device.manufacturer} ${platform.device.model}".trim()
    private val pendingHistory = mutableListOf<HistoryRecord>()

    private val neighborWatch = NeighborWatch()
    private var neighborCandidate: io.towerscope.calc.NeighborCandidate? = null
    private val rawSinr = ArrayDeque<Pair<Double?, Int?>>()
    private var fastRadio = false

    private var radioJob: Job? = null
    private var locationJob: Job? = null
    private var headingJob: Job? = null
    private var speedJob: Job? = null
    private var started = false
    /** The open-source edition's background recorder is running (the app may be closed). */
    private var backgroundActive = false
    private val _backgroundRecording = MutableStateFlow(false)
    /** True while recording continues with the app closed. */
    val backgroundRecording: StateFlow<Boolean> = _backgroundRecording.asStateFlow()

    /** Long-term history is allowed in this edition and turned on by the person. */
    private val recording: Boolean get() = FeatureFlags.current.allowHistoryLogging && _settings.value.recordHistory

    /** Wi-Fi and Bluetooth mode, or null where the OS doesn't allow it. */
    val wireless: WirelessController? = platform.wireless?.let { WirelessController(it, platform, settings, heading, scope) }

    private val _permissionsDeferred = MutableStateFlow(false)
    /** The person tapped "Not now" on the permission explanation; show a smaller reminder instead. */
    val permissionsDeferred: StateFlow<Boolean> = _permissionsDeferred.asStateFlow()
    fun deferPermissions(deferred: Boolean = true) { _permissionsDeferred.value = deferred }

    /** Store edition unlock (Google Play or App Store), or null where the app is free. */
    val license: io.towerscope.license.LicenseManager? get() = platform.license
    private var lastNearbyFix: GeoFix? = null

    init {
        if (FeatureFlags.current.allowHistoryLogging) scope.launch {
            val loaded = kotlinx.coroutines.withContext(Dispatchers.Default) { historyStore.load(platform.nowMs()) }
            _longHistory.value = loaded + pendingHistory
            pendingHistory.clear()
            historyLoaded = true
            // Looked for again as history grows, but at most once a minute and off the main thread.
            _longHistory.collect { h ->
                val found = withContext(Dispatchers.Default) { BusyCells.find(h, deviceLabel) }
                // History may have been deleted meanwhile; then this is about records that no longer exist.
                if (_longHistory.value.isNotEmpty()) _busyCells.value = found
                delay(60_000)
            }
        }
        scope.launch { loadTowerCache() }
        scope.launch { openOfflineTowers() }
        scope.launch {
            permissions.map { it.coreGranted }.distinctUntilChanged().collect { granted ->
                if (granted && (started || backgroundActive)) startSensors()
            }
        }
    }

    /** Call when the UI becomes visible. */
    fun start() {
        started = true
        wireless?.onForeground(true)
        // Coming back from background recording: switch the radio back to the normal refresh rate.
        if (backgroundActive) restartRadio()
        if (permissions.value.coreGranted) startSensors()
        // Background recording was on when the app was last closed; resume it now that we're in front.
        if (backgroundAllowed && _settings.value.backgroundRecording && !backgroundActive) platform.backgroundRecorder?.start()
        if (headingJob == null) {
            headingJob = scope.launch {
                platform.headings().catch { }.collect {
                    _declination.value = platform.declinationDeg
                    _heading.value = it
                }
            }
        }
    }

    /** Call when the UI is hidden; stops radio and GPS to save battery (a running speed test continues). */
    fun stop() {
        started = false
        wireless?.onForeground(false) // never scans, or stays unlocked, in the background
        headingJob?.cancel(); headingJob = null
        if (backgroundActive) {
            restartRadio() // keep going, at the slower background rate
            return
        }
        radioJob?.cancel(); radioJob = null
        locationJob?.cancel(); locationJob = null
    }

    private val backgroundAllowed: Boolean
        get() = FeatureFlags.current.allowBackgroundLocation && platform.backgroundRecorder != null && recording

    /** Turns recording with the app closed on or off (open-source edition only). */
    fun setBackgroundRecording(on: Boolean) {
        val rec = platform.backgroundRecorder ?: return
        val want = on && backgroundAllowed
        updateSettings { it.copy(backgroundRecording = want) }
        if (want) rec.start() else rec.stop()
    }

    /** Called by the platform once its background recorder is running. */
    fun onBackgroundRecordingStarted() {
        backgroundActive = true
        _backgroundRecording.value = true
        if (permissions.value.coreGranted) startSensors()
    }

    /** Called by the platform when its background recorder stops, for any reason. */
    fun onBackgroundRecordingStopped() {
        backgroundActive = false
        _backgroundRecording.value = false
        if (!started) {
            radioJob?.cancel(); radioJob = null
            locationJob?.cancel(); locationJob = null
        } else restartRadio()
    }

    /** Turns long-term history on or off; turning it off also stops background recording. */
    fun setRecordHistory(on: Boolean) {
        updateSettings { it.copy(recordHistory = on) }
        if (!on && _settings.value.backgroundRecording) setBackgroundRecording(false)
    }

    /** Offers the history as a CSV file to share or save. Returns false if there's nothing to export or no way to. */
    fun exportHistory(): Boolean {
        if (!FeatureFlags.current.allowHistoryExport) return false
        val all = _longHistory.value
        if (all.isEmpty()) return false
        return platform.shareFile("towerscope-history.csv", "text/csv", io.towerscope.data.HistoryCsv.encode(all))
    }

    private fun startSensors() {
        if (radioJob == null) {
            radioJob = scope.launch {
                val interval = when {
                    fastRadio -> FAST_INTERVAL_MS
                    !started -> BACKGROUND_INTERVAL_MS // app closed, background recording only
                    else -> _settings.value.refreshSeconds * 1000L
                }
                platform.radioSnapshots(interval)
                    .catch { e -> _radioError.value = e.message ?: "Radio unavailable" }
                    .collect { onSnapshot(it) }
            }
        }
        if (locationJob == null) {
            locationJob = scope.launch {
                // With the app closed (background recording), a fix every 30 s is plenty for once-a-minute history.
                val interval = if (started) FOREGROUND_LOCATION_MS else BACKGROUND_INTERVAL_MS + 10_000L
                platform.locationFixes(interval).catch { }.collect { onFix(it) }
            }
        }
    }

    private fun restartRadio() {
        radioJob?.cancel(); radioJob = null
        locationJob?.cancel(); locationJob = null
        if ((started || backgroundActive) && permissions.value.coreGranted) startSensors()
    }

    private fun onSnapshot(incoming: RadioSnapshot) {
        _radioError.value = null
        // Some modems (e.g. Samsung) intermittently return an empty cell list between real reports.
        // Hold the last good cells briefly so the UI doesn't collapse to "scanning" and lose scroll position.
        val prev = _snapshot.value
        val s = if (incoming.serving == null && prev?.serving != null &&
            incoming.timestampMs - prev.timestampMs < STALE_HOLD_MS
        ) {
            incoming.copy(cells = prev.cells, timestampMs = prev.timestampMs)
        } else incoming
        val isHeld = s !== incoming
        if (isHeld) {
            _snapshot.value = s
            return
        }
        // Detect a placeholder SINR on the serving LTE cell and strip it so nothing treats it as real.
        val rawServing = s.serving
        if (rawServing != null && rawServing.identity.radio == RadioType.LTE) {
            rawSinr.addLast(rawServing.signal.sinr to rawServing.signal.rsrp)
            while (rawSinr.size > 12) rawSinr.removeFirst()
            _sinrUnreported.value = SinrSanity.isPlaceholder(rawSinr.toList())
        }
        val cleaned = if (_sinrUnreported.value) s.copy(
            cells = s.cells.map { c ->
                if (c.identity.radio == RadioType.LTE && c.signal.sinr == 0.0) c.copy(signal = c.signal.copy(sinr = null)) else c
            },
        ) else s
        _snapshot.value = cleaned
        neighborCandidate = neighborWatch.update(cleaned.serving, cleaned.neighbors, platform.nowMs())
        _conditions.value = runCatching { platform.deviceConditions() }.getOrDefault(DeviceConditions())
        recomputeAdvice()
        onCleanSnapshot(cleaned)
    }

    private fun onCleanSnapshot(s: RadioSnapshot) {
        s.serving?.let { cell ->
            val sample = SignalSample(
                timestampMs = s.timestampMs,
                cellKey = cell.key,
                radio = cell.identity.radio,
                dbm = cell.signal.dbm,
                rsrp = cell.signal.rsrp ?: cell.signal.rscp,
                rsrq = cell.signal.rsrq,
                sinr = cell.signal.sinr,
                rssi = cell.signal.rssi,
                cqi = cell.signal.cqi,
                timingAdvance = cell.signal.timingAdvance,
            )
            _history.update { (it + sample).takeLast(MAX_HISTORY) }
            val dbm = cell.signal.rsrp ?: cell.signal.rscp ?: cell.signal.dbm
            if (recording && dbm != null) {
                val f = freshFix()
                val (la, lo) = _settings.value.historyLocation.apply(f?.lat, f?.lon)
                val rec = SignalRecord(
                    s.timestampMs, platform.localHour(s.timestampMs), la, lo,
                    cell.identity.key.takeIf { cell.identity.isLookupable }, cell.identity.radio,
                    dbm, cell.signal.sinr, cell.signal.rsrq, deviceLabel,
                    cell.signal.timingAdvance, cell.signal.timingAdvanceMicros, cell.identity.channel, f?.accuracyM?.roundToInt(),
                ).withLocation(_settings.value.historyLocation) as SignalRecord
                if (signalSampler.shouldRecord(rec)) addHistory(rec)
            }
        }
        if (recording) {
            val f = freshFix()
            // A registered cell means there is service, whatever the summary says.
            val out = s.network.outOfService == true && s.serving == null
            if (noServiceWatch.shouldRecord(out, s.timestampMs, f?.lat, f?.lon)) addHistory(
                NoServiceRecord(
                    s.timestampMs, platform.localHour(s.timestampMs), f?.lat, f?.lon, deviceLabel, f?.accuracyM?.roundToInt(),
                ).withLocation(_settings.value.historyLocation),
            )
        }
        // Resolve tower positions for serving cells and complete neighbor identities.
        resolveTowers(s)
    }

    private val towerCache = TowerCache()
    private val cacheFile: TextFile? get() = platform.towerCacheFile?.takeIf { FeatureFlags.current.allowTowerCacheFile }
    private val cacheLock = Mutex()
    private var cacheLoaded = false
    private var cacheSaveJob: Job? = null
    private val _rememberedTowers = MutableStateFlow(0)
    /** How many cells the app holds an answer for. */
    val rememberedTowers: StateFlow<Int> = _rememberedTowers.asStateFlow()
    val canRememberTowers: Boolean get() = cacheFile != null

    private var offline: OfflineTowers? = null
    private var offlineReady = false
    private var offlineArea: OfflineTowers.Area? = null
    private var offlineJob: Job? = null
    private var firstLookupMs: Long? = null
    private val _offlineHere = MutableStateFlow(false)
    /** The towers that come with the app cover this place, so no key is needed. */
    val offlineHere: StateFlow<Boolean> = _offlineHere.asStateFlow()
    private val _offlineDay = MutableStateFlow<Int?>(null)
    /** How new the towers that come with the app are, in days since 1970. */
    val offlineDay: StateFlow<Int?> = _offlineDay.asStateFlow()

    private suspend fun openOfflineTowers() {
        offline = withContext(Dispatchers.Default) { platform.openTowerPack()?.let { OfflineTowers.open(it) } }
        offlineReady = true
        _offlineDay.value = offline?.newestDay
        _fix.value?.let { loadOfflineArea(it) }
        _snapshot.value?.let { resolveTowers(it) }
    }

    private fun loadOfflineArea(f: GeoFix) {
        val pack = offline ?: return
        if (offlineArea?.let { pack.holds(it, f.lat, f.lon) } == true || offlineJob?.isActive == true) return
        offlineJob = scope.launch {
            val area = withContext(Dispatchers.Default) { pack.around(f.lat, f.lon) }
            offlineArea = area
            _offlineHere.value = area.covered
            // Answers given without it ("add a key", "not found") may now be better ones.
            _lookups.update { m -> m.filterValues { it is TowerLookup.Found || it == TowerLookup.Loading } }
            lastNearbyFix = null
            searchNearby(f, force = false)
            _snapshot.value?.let { resolveTowers(it) }
        }
    }

    /** True while it's worth holding a lookup back: the towers in the app may answer it once the position is known. */
    private fun waitForOffline(): Boolean {
        if (!offlineReady || offlineJob?.isActive == true) return true
        if (offline == null || offlineArea != null) return false
        val now = platform.nowMs()
        val first = firstLookupMs ?: now.also { firstLookupMs = it }
        return now - first < OFFLINE_WAIT_MS
    }

    private suspend fun loadTowerCache() {
        val file = cacheFile
        if (file != null) {
            val keep = _settings.value.rememberTowers
            val text = withContext(Dispatchers.Default) { cacheLock.withLock { if (keep) file.read() else { file.delete(); null } } }
            // It may have been turned off while the file was being read.
            if (_settings.value.rememberTowers) text?.let { towerCache.load(it, platform.nowMs()) }
        }
        cacheLoaded = true
        if (towerCache.cellCount > 0) towerCacheChanged()
        _snapshot.value?.let { resolveTowers(it) }
    }

    /** Saves shortly after the last change, so a burst of lookups is one write. */
    private fun towerCacheChanged() {
        _rememberedTowers.value = towerCache.cellCount
        val file = cacheFile ?: return
        if (!cacheLoaded || !_settings.value.rememberTowers) return // never write over a file not read yet
        cacheSaveJob?.cancel()
        cacheSaveJob = scope.launch {
            delay(3_000)
            val text = towerCache.encode()
            withContext(Dispatchers.Default) { cacheLock.withLock { file.write(text) } }
        }
    }

    /** Forgets every stored tower position. Towers in use are looked up again as needed. */
    fun clearTowerCache() {
        towerCache.clear()
        _rememberedTowers.value = 0
        val pending = cacheSaveJob
        cacheSaveJob = null
        val file = cacheFile ?: return
        scope.launch {
            // Let a write that has begun finish first, so it can't bring the file back.
            pending?.cancelAndJoin()
            withContext(Dispatchers.Default) { cacheLock.withLock { file.delete() } }
        }
    }

    fun setRememberTowers(on: Boolean) {
        updateSettings { it.copy(rememberTowers = on) }
        if (on) towerCacheChanged() else clearTowerCache()
    }

    private fun resolveTowers(s: RadioSnapshot) {
        s.cells.filter { it.identity.isLookupable }
            .sortedByDescending { it.isServing }
            .take(6)
            .forEach { ensureLookup(it) }
    }

    private fun ensureLookup(cell: CellObservation) {
        val key = cell.identity.key
        val existing = _lookups.value[key]
        val apiKey = _settings.value.openCellIdKey
        if (existing == TowerLookup.Loading || waitForOffline()) return
        // What comes with the app shows at once. With a key, the latest answer then replaces it.
        val included = offlineArea?.find(cell.identity)?.let { TowerLookup.Found(it) }
        if (included != null && existing !is TowerLookup.Found) _lookups.update { it + (key to included) }
        if (apiKey.isBlank()) {
            if (included != null) return
            val none = if (offlineArea?.covered == true) TowerLookup.NotFound else TowerLookup.NoApiKey
            if (existing == null || existing is TowerLookup.Failed || existing == TowerLookup.NoApiKey) _lookups.update { it + (key to none) }
            return
        }
        if (!cacheLoaded) return // a moment after start; the saved answers are on their way
        val now = platform.nowMs()
        towerCache.cell(key, now)?.let { known ->
            val best = if (known is TowerLookup.Found) known else included ?: known
            if (best != existing) _lookups.update { it + (key to best) }
            return
        }
        if (failedRecently(key) || !lookupsInFlight.add(key)) return
        // An answer already on screen stays there while it is checked again.
        if (included == null && existing !is TowerLookup.Found && existing != TowerLookup.NotFound) _lookups.update { it + (key to TowerLookup.Loading) }
        scope.launch {
            try {
                val result = towerDb.lookup(cell.identity, apiKey)
                // The key was changed or removed meanwhile; this answer belongs to the old one.
                if (_settings.value.openCellIdKey != apiKey) return@launch
                if (result is TowerLookup.Failed) failureTimes[key] = platform.nowMs()
                if (towerCache.put(key, result, platform.nowMs())) towerCacheChanged()
                val shown = _lookups.value[key]
                val keepOld = result is TowerLookup.Failed && shown is TowerLookup.Found ||
                    result == TowerLookup.NotFound && included != null
                if (!keepOld) _lookups.update { it + (key to result) }
            } finally {
                lookupsInFlight.remove(key)
            }
        }
    }

    private val lookupsInFlight = mutableSetOf<String>()
    private val failureTimes = mutableMapOf<String, Long>()
    private fun failedRecently(key: String) = (failureTimes[key] ?: 0L) > platform.nowMs() - 60_000

    private val nearbyBackoff = RetryBackoff()
    private var nearbyJob: Job? = null

    private fun onFix(f: GeoFix) {
        _fix.value = f
        loadOfflineArea(f)
        if (offlineJob?.isActive == true || !offlineReady) return
        if (_nearby.value.loading || !nearbyBackoff.ready(platform.nowMs())) return
        val last = lastNearbyFix
        if (nearbyBackoff.failing || last == null || Geo.distanceM(last.lat, last.lon, f.lat, f.lon) > NEARBY_MOVE_M) searchNearby(f, force = false)
    }

    /** Asks the database again, whatever is already known. */
    fun refreshNearby(f: GeoFix? = _fix.value) {
        f ?: return
        searchNearby(f, force = true)
    }

    private fun searchNearby(f: GeoFix, force: Boolean) {
        val key = _settings.value.openCellIdKey
        val area = offlineArea
        val included = if (area?.covered == true && offline?.holds(area, f.lat, f.lon) == true) area.near(f.lat, f.lon, OFFLINE_NEAR_M, OFFLINE_NEAR_MAX) else null
        if (key.isBlank() && included != null) {
            lastNearbyFix = f
            nearbyBackoff.reset()
            _nearby.value = NearbyState(towers = included, centerLat = f.lat, centerLon = f.lon)
            return
        }
        if (key.isBlank()) {
            _nearby.value = NearbyState(error = null, needsKey = true)
            return
        }
        if (!force) towerCache.area(f.lat, f.lon, NEARBY_MOVE_M, platform.nowMs())?.let { a ->
            lastNearbyFix = f.copy(lat = a.lat, lon = a.lon)
            nearbyBackoff.reset()
            _nearby.value = NearbyState(towers = a.towers, centerLat = a.lat, centerLon = a.lon)
            return
        }
        lastNearbyFix = f
        // Until the search answers, what comes with the app; a list already fetched for here stays.
        _nearby.update { it.copy(towers = if (force && it.towers.isNotEmpty()) it.towers else included ?: it.towers, loading = true, needsKey = false) }
        nearbyJob?.cancel()
        nearbyJob = scope.launch {
            val found = towerDb.nearby(f.lat, f.lon, key)
            val now = platform.nowMs()
            found.fold(
                onSuccess = { towers ->
                    nearbyBackoff.reset()
                    towerCache.putArea(f.lat, f.lon, towers, now)
                    towerCacheChanged()
                    _nearby.value = NearbyState(towers = towers, centerLat = f.lat, centerLon = f.lon)
                    // Some of these may be cells the phone is using now.
                    _snapshot.value?.let { resolveTowers(it) }
                },
                onFailure = { e ->
                    nearbyBackoff.failed(now)
                    _nearby.update { it.copy(loading = false, error = e.message ?: "Lookup failed") }
                },
            )
        }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val old = _settings.value
        val new = transform(old)
        if (new == old) return
        _settings.value = new
        settingsRepo.save(new)
        if (new.openCellIdKey != old.openCellIdKey) {
            _lookups.value = emptyMap()
            failureTimes.clear()
            lastNearbyFix = null
            nearbyBackoff.reset()
            nearbyJob?.cancel()
            if (new.openCellIdKey.isBlank()) clearTowerCache()
            _snapshot.value?.let { onSnapshot(it) }
            refreshNearby()
        }
        if (new.refreshSeconds != old.refreshSeconds) restartRadio()
    }

    fun retryLookup(cell: CellObservation) {
        failureTimes.remove(cell.identity.key)
        towerCache.forget(cell.identity.key)
        _lookups.update { it - cell.identity.key }
        ensureLookup(cell)
    }

    private var lastCompletedSpeed: SpeedTestState? = null

    fun startSpeedTest() {
        if (_speed.value.running) return
        val previous = _speed.value
        if (previous.phase == SpeedPhase.DONE) lastCompletedSpeed = previous
        speedJob = scope.launch {
            speedTester.run()
                .flowOn(Dispatchers.Default)
                .collect { st ->
                    _speed.value = st
                    if (st.phase == SpeedPhase.DONE) {
                        val net = _snapshot.value?.network
                        val label = when (net?.transport) {
                            io.towerscope.model.Transport.CELLULAR -> listOfNotNull(net.operatorName, net.networkTypeLabel).joinToString(" · ")
                            null -> "Unknown"
                            else -> net.transport.label
                        }
                        val serving = _snapshot.value?.serving
                        val nr = _snapshot.value?.cells?.firstOrNull { it.isServing && it.identity.radio == RadioType.NR && it !== serving }
                        val predicted = Analyzer.combinedThroughput(serving?.let { analyze(it) }, nr?.let { analyze(it) })?.first
                        _speedHistory.update {
                            val r = SpeedResult(
                                platform.nowMs(), st.pingMs, st.jitterMs, st.downMbps, st.upMbps, label,
                                transport = net?.transport, predictedDownMbps = predicted,
                                rsrp = serving?.signal?.let { it.rsrp ?: it.rscp ?: it.dbm },
                            )
                            (listOf(r) + it).take(20)
                        }
                        if (recording) {
                            val now = platform.nowMs()
                            val f = freshFix()
                            val (la, lo) = _settings.value.historyLocation.apply(f?.lat, f?.lon)
                            val cellular = net?.transport == io.towerscope.model.Transport.CELLULAR
                            // Only a reading from around the end of the test, and only when the test used this radio.
                            val near = serving?.takeIf { cellular && now - it.timestampMs < 30_000 }
                            addHistory(
                                SpeedRecord(
                                    now, platform.localHour(now), la, lo,
                                    serving?.identity?.takeIf { cellular && it.isLookupable }?.key,
                                    st.downMbps, st.upMbps, st.pingMs, cellular, deviceLabel,
                                    near?.identity?.radio, near?.signal?.let { it.rsrp ?: it.rscp ?: it.dbm }, near?.signal?.sinr, near?.signal?.rsrq,
                                    f?.accuracyM?.roundToInt(),
                                ).withLocation(_settings.value.historyLocation),
                            )
                        }
                        recomputeAdvice()
                    }
                }
        }
    }

    fun cancelSpeedTest() {
        speedJob?.cancel()
        // Restore the last completed result instead of leaving a half-finished run on screen.
        _speed.value = lastCompletedSpeed ?: SpeedTestState()
    }

    private fun recomputeAdvice() {
        val snap = _snapshot.value
        val serving = snap?.serving
        val nrLeg = when {
            serving?.identity?.radio == RadioType.NR -> serving
            else -> snap?.cells?.firstOrNull { it.isServing && it.identity.radio == RadioType.NR }
        }
        _advice.value = Diagnostics.evaluate(
            DiagnosticInput(
                serving = serving,
                nrLeg = nrLeg,
                network = snap?.network,
                conditions = _conditions.value,
                neighbor = neighborCandidate,
                recentSpeeds = _speedHistory.value,
                nowMs = platform.nowMs(),
                busyNow = _busyCells.value.firstOrNull {
                    it.cellKey == serving?.identity?.key && it.level != BusyLevel.HINT &&
                        it.period == DayPeriod.of(platform.localHour(platform.nowMs()))
                },
            ),
        )
    }

    fun openSystemSettings(target: SettingsTarget) = platform.openSystemSettings(target)

    /** Faster radio polling while the spot finder is open. */
    fun setFastRadio(on: Boolean) {
        if (fastRadio == on) return
        fastRadio = on
        restartRadio()
    }

    fun saveSpot(spot: SavedSpot) {
        _spots.update { (it + spot).sortedByDescending { s -> s.signalDbm } }
        spotStore.save(_spots.value)
    }

    fun deleteSpot(spot: SavedSpot) {
        _spots.update { it - spot }
        spotStore.save(_spots.value)
    }

    fun clearSpots() {
        _spots.value = emptyList()
        spotStore.save(emptyList())
    }

    /** GPS fix if it's recent; a stale position would file readings under the wrong place. */
    private fun freshFix(): GeoFix? = _fix.value?.takeIf { platform.nowMs() - it.timestampMs < 120_000 }

    private fun addHistory(r: HistoryRecord) {
        if (!historyLoaded) pendingHistory += r
        else _longHistory.update { HistoryStore.prune(it + r, r.timestampMs) }
        scope.launch(Dispatchers.Default) { historyStore.append(r) }
    }

    /** Patterns in the on-phone history, relative to the current position. */
    fun insights(): InsightReport =
        Insights.report(_longHistory.value, freshFix()?.lat, freshFix()?.lon, platform.nowMs(), currentDevice = deviceLabel)

    /**
     * Changes how much location is kept. Going to a less precise level also rounds or removes the
     * position on readings already saved, so the choice applies to the whole history.
     */
    fun setHistoryLocation(level: HistoryLocation) {
        val old = _settings.value.historyLocation
        updateSettings { it.copy(historyLocation = level) }
        if (level.ordinal > old.ordinal) {
            val reduced = _longHistory.value.map { it.withLocation(level) }
            _longHistory.value = reduced
            scope.launch(Dispatchers.Default) { historyStore.rewrite(reduced) }
        }
    }

    /** Puts the history into, or takes it out of, the phone's cloud backup. */
    fun setHistoryBackedUp(on: Boolean) {
        scope.launch(Dispatchers.Default) {
            platform.historyFile.setBackedUp(on)
            _historyBackedUp.value = platform.historyFile.backedUp
        }
    }

    /** Deletes all stored signal and speed history from the phone. */
    fun clearHistory() {
        pendingHistory.clear()
        _longHistory.value = emptyList()
        _busyCells.value = emptyList()
        scope.launch(Dispatchers.Default) { historyStore.clear() }
    }

    private var analysisInputs: List<Any?> = emptyList()
    private val analysisMemo = HashMap<CellObservation, CellAnalysis>()

    /** Several screens ask for the same cell, so the result is kept until something it depends on changes. Main thread only. */
    fun analyze(cell: CellObservation): CellAnalysis {
        val inputs = listOf(_lookups.value, _fix.value, _settings.value, _snapshot.value?.network, _nearby.value.towers)
        if (inputs.size != analysisInputs.size || inputs.indices.any { inputs[it] !== analysisInputs[it] }) {
            analysisInputs = inputs
            analysisMemo.clear()
        }
        return analysisMemo.getOrPut(cell) {
            Analyzer.analyze(cell, _lookups.value[cell.identity.key], _fix.value, _settings.value, _snapshot.value?.network, _nearby.value.towers)
        }
    }

    fun openUrl(url: String) = platform.openUrl(url)

    private companion object {
        const val MAX_HISTORY = 600
        /** A search covers about 1 km each way, so it holds until the person has moved this far. */
        const val NEARBY_MOVE_M = 400.0
        /** Matches the online search: its square reaches 1 km each way, 1.4 km at the corners. */
        const val OFFLINE_NEAR_M = 1_200.0
        const val OFFLINE_NEAR_MAX = 60
        /** How long to wait for a position before asking online instead. */
        const val OFFLINE_WAIT_MS = 20_000L
        const val STALE_HOLD_MS = 15_000L
        const val FAST_INTERVAL_MS = 1_000L
        /** History keeps about one reading a minute, so the radio needn't be read often with the app closed. */
        const val BACKGROUND_INTERVAL_MS = 20_000L
        const val FOREGROUND_LOCATION_MS = 2_000L
    }
}

data class NearbyState(
    val towers: List<DatabaseTower> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val needsKey: Boolean = false,
    val centerLat: Double? = null,
    val centerLon: Double? = null,
)
