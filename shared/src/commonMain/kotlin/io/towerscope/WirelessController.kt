package io.towerscope

import io.towerscope.calc.HotCold
import io.towerscope.calc.ScanThrottle
import io.towerscope.calc.SweepAnalyzer
import io.towerscope.calc.SweepResult
import io.towerscope.calc.SweepSample
import io.towerscope.calc.Trend
import io.towerscope.calc.WifiQr
import io.towerscope.data.AppSettings
import io.towerscope.data.VaultCodec
import io.towerscope.data.VaultEntry
import io.towerscope.model.BtDevice
import io.towerscope.model.BtKind
import io.towerscope.model.FindTarget
import io.towerscope.model.WifiConnection
import io.towerscope.model.WifiNetwork
import io.towerscope.platform.PlatformServices
import io.towerscope.platform.QrRead
import io.towerscope.platform.UnlockResult
import io.towerscope.platform.VaultException
import io.towerscope.platform.WirelessServices
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class WifiState(
    val networks: List<WifiNetwork> = emptyList(),
    val scanning: Boolean = false,
    val lastScanMs: Long? = null,
    /** Epoch ms when Android will accept the next scan. */
    val nextScanMs: Long = 0,
    val scansLeft: Int = 4,
    val throttled: Boolean = true,
)

data class FindState(
    val target: FindTarget,
    /** True when readings arrive continuously, so a turning sweep works. False: measure one direction at a time. */
    val live: Boolean,
    /** Smoothed, for the meter. */
    val rssi: Double? = null,
    /** The latest single reading. */
    val rawRssi: Double? = null,
    val trend: Trend = Trend.STEADY,
    val lastHeardMs: Long? = null,
    /** Wi-Fi channel frequency or Bluetooth TX power, for the distance estimate. */
    val frequencyMhz: Int? = null,
    val txPowerDbm: Int? = null,
    val sweeping: Boolean = false,
    val samples: List<SweepSample> = emptyList(),
    /** Waiting for one slow reading in the direction the person is facing. */
    val measuring: Boolean = false,
    val measureNote: String? = null,
    val result: SweepResult? = null,
    /** The sweep ended without enough readings to give a direction. */
    val inconclusive: Boolean = false,
)

sealed interface VaultState {
    data object Locked : VaultState
    data object Unlocking : VaultState
    class Unlocked(val entries: List<VaultEntry>) : VaultState
    /** The screen lock was removed at some point, which destroyed the key. */
    data object KeyLost : VaultState
}

/** Screens that need a radio running. Nothing scans unless one of these is showing. */
enum class WirelessUse { NONE, WIFI, BLUETOOTH, FIND }

class WirelessController(
    val services: WirelessServices,
    private val platform: PlatformServices,
    private val settings: StateFlow<AppSettings>,
    private val heading: StateFlow<Float?>,
    private val scope: CoroutineScope,
) {
    private val throttle = ScanThrottle().apply { restore(platform.store.getString(K_SCANS)) }

    private val _wifi = MutableStateFlow(WifiState())
    val wifi: StateFlow<WifiState> = _wifi.asStateFlow()

    private val _connection = MutableStateFlow<WifiConnection?>(null)
    val connection: StateFlow<WifiConnection?> = _connection.asStateFlow()

    private val _bluetooth = MutableStateFlow<Map<String, BtDevice>>(emptyMap())
    val bluetooth: StateFlow<Map<String, BtDevice>> = _bluetooth.asStateFlow()

    private val _find = MutableStateFlow<FindState?>(null)
    val find: StateFlow<FindState?> = _find.asStateFlow()

    private val _vault = MutableStateFlow<VaultState>(VaultState.Locked)
    val vault: StateFlow<VaultState> = _vault.asStateFlow()
    private val _vaultNote = MutableStateFlow<String?>(null)
    val vaultNote: StateFlow<String?> = _vaultNote.asStateFlow()

    val autoScan = MutableStateFlow(true)

    private var foreground = false
    private var use = WirelessUse.NONE
    private val jobs = mutableListOf<Job>()
    private var hotCold = HotCold()
    private var measureJob: Job? = null
    private var vaultTimer: Job? = null

    /** Read from a QR code, waiting to be checked and saved. Choosing a picture leaves the app, which locks the vault. */
    private val _pendingQr = MutableStateFlow<WifiQr?>(null)
    val pendingQr: StateFlow<WifiQr?> = _pendingQr.asStateFlow()

    fun now() = platform.nowMs()

    // ---- Lifecycle --------------------------------------------------------------------------

    fun onForeground(on: Boolean) {
        foreground = on
        if (on) services.refreshAccess() else {
            lockVault()
            cancelMeasure()
            _find.update { it?.copy(sweeping = false) }
        }
        restart()
    }

    /** The visible screen declares what it needs; leaving it stops the radios. */
    fun setUse(u: WirelessUse) {
        if (use == u) return
        use = u
        restart()
    }

    fun onAccessChanged() = restart()

    private fun restart() {
        jobs.forEach { it.cancel() }
        jobs.clear()
        _wifi.update { it.copy(scanning = false) }
        if (!foreground || use == WirelessUse.NONE) return
        services.refreshAccess()
        val a = services.access.value
        when (use) {
            WirelessUse.WIFI -> if (a.wifiGranted) runWifi()
            WirelessUse.BLUETOOTH -> if (a.bluetoothGranted) runBluetooth(classic = true, le = true)
            WirelessUse.FIND -> {
                val t = _find.value?.target ?: return
                if (t.isWifi) {
                    if (a.wifiGranted) runWifi()
                } else if (a.bluetoothGranted) {
                    val kind = _bluetooth.value[t.id]?.kind ?: BtKind.LE
                    // Only the radio that hears this device, so its readings come as often as possible.
                    runBluetooth(classic = kind == BtKind.CLASSIC, le = kind != BtKind.CLASSIC)
                }
            }
            WirelessUse.NONE -> {}
        }
    }

    private fun runWifi() {
        jobs += scope.launch {
            services.wifi.results().catch { }.collect { list ->
                val newest = list.maxOfOrNull { it.seenMs }
                _wifi.update { it.copy(networks = list.sortedByDescending { n -> n.rssi }, scanning = false, lastScanMs = newest ?: it.lastScanMs) }
                refreshScanBudget()
                _find.value?.target?.takeIf { it.isWifi }?.let { t ->
                    val hit = list.firstOrNull { it.bssid == t.id }
                    // While joined, the connection's own readings are fresher.
                    if (hit != null && _connection.value?.bssid != t.id) onFindReading(hit.rssi.toDouble(), hit.seenMs, hit.frequencyMhz, null)
                }
            }
        }
        jobs += scope.launch {
            services.wifi.connection().catch { }.collect { c ->
                _connection.value = c
                val f = _find.value ?: return@collect
                if (f.target.isWifi) {
                    val joined = c?.bssid == f.target.id
                    val live = joined || !_wifi.value.throttled
                    if (live != f.live) _find.update { it?.copy(live = live, sweeping = it.sweeping && live) }
                    if (c != null && joined) onFindReading(c.rssi.toDouble(), now(), c.frequencyMhz, null)
                }
            }
        }
        jobs += scope.launch {
            var lastAuto = 0L
            while (isActive) {
                refreshScanBudget()
                val s = _wifi.value
                val finding = use == WirelessUse.FIND
                // Find mode keeps the scan budget for the person's own measurements, unless scans are unlimited.
                val every = if (!s.throttled) 3_000L else AUTO_SCAN_MS
                val want = if (finding) !s.throttled && _connection.value?.bssid != _find.value?.target?.id else autoScan.value
                if (want && now() - lastAuto >= every && now() >= s.nextScanMs) {
                    lastAuto = now()
                    scanWifi()
                }
                delay(1000)
            }
        }
    }

    private fun refreshScanBudget() {
        val t = now()
        val throttled = services.wifi.throttleEnabled()
        _wifi.update {
            it.copy(
                throttled = throttled,
                nextScanMs = if (throttled) throttle.nextAllowed(t) else 0,
                scansLeft = throttle.remaining(t),
                scanning = it.scanning && t - lastScanStart < 15_000,
            )
        }
    }

    private var lastScanStart = 0L

    /** Starts a scan if Android would allow it. */
    fun scanWifi(): Boolean {
        val t = now()
        val throttled = services.wifi.throttleEnabled()
        if (throttled && throttle.nextAllowed(t) > t) return false
        val ok = services.wifi.startScan()
        if (ok) {
            lastScanStart = t
            throttle.record(t)
            platform.store.putString(K_SCANS, throttle.encode())
        } else throttle.refused(t)
        _wifi.update { it.copy(scanning = ok) }
        refreshScanBudget()
        return ok
    }

    private fun runBluetooth(classic: Boolean, le: Boolean) {
        jobs += scope.launch {
            services.bluetooth.sightings(classic, le).catch { }.collect { s ->
                _bluetooth.update { m -> m + (s.address to (m[s.address]?.merge(s) ?: BtDevice.of(s))) }
                _find.value?.target?.takeIf { !it.isWifi && it.id == s.address }?.let {
                    onFindReading(s.rssi.toDouble(), s.seenMs, null, s.txPowerDbm)
                }
            }
        }
        jobs += scope.launch {
            while (isActive) {
                delay(5_000)
                val cutoff = now() - BT_KEEP_MS
                _bluetooth.update { m -> m.filterValues { it.seenMs >= cutoff || it.address == _find.value?.target?.id } }
            }
        }
    }

    // ---- Find mode --------------------------------------------------------------------------

    fun selectTarget(t: FindTarget) {
        cancelMeasure()
        hotCold = HotCold()
        val live = if (t.isWifi) _connection.value?.bssid == t.id || !services.wifi.throttleEnabled()
        else _bluetooth.value[t.id]?.kind != BtKind.CLASSIC
        val wifi = _wifi.value.networks.firstOrNull { it.bssid == t.id }
        _find.value = FindState(t, live, frequencyMhz = wifi?.frequencyMhz, txPowerDbm = _bluetooth.value[t.id]?.txPowerDbm)
        if (use == WirelessUse.FIND) restart()
    }

    fun clearTarget() {
        cancelMeasure()
        _find.value = null
        if (use == WirelessUse.FIND) restart()
    }

    private fun onFindReading(rssi: Double, seenMs: Long, freq: Int?, tx: Int?) {
        val f = _find.value ?: return
        // The same scan result can be delivered more than once.
        if (f.lastHeardMs != null && seenMs <= f.lastHeardMs) return
        val trend = hotCold.add(rssi)
        val h = heading.value
        val next = f.copy(
            rssi = hotCold.level, rawRssi = rssi, trend = trend, lastHeardMs = seenMs,
            frequencyMhz = freq ?: f.frequencyMhz, txPowerDbm = tx ?: f.txPowerDbm,
            samples = if (f.sweeping && f.live && h != null) f.samples + SweepSample(h.toDouble(), rssi) else f.samples,
        )
        _find.value = next
        if (next.sweeping && next.live && SweepAnalyzer.coverage(next.samples) >= FULL_SWEEP) finishSweep()
    }

    fun startSweep() {
        cancelMeasure()
        _find.update { it?.copy(sweeping = true, samples = emptyList(), result = null, inconclusive = false, measureNote = null) }
    }

    fun finishSweep() {
        cancelMeasure()
        _find.update { f ->
            f?.let {
                val r = SweepAnalyzer.analyze(it.samples)
                it.copy(sweeping = false, result = r, inconclusive = r == null)
            }
        }
    }

    /** Slow targets: one fresh reading while the person holds still facing one way. */
    fun measureHere() {
        val f = _find.value ?: return
        val start = heading.value ?: return
        if (measureJob?.isActive == true) return
        if (f.target.isWifi && !scanWifi()) {
            _find.update { it?.copy(measureNote = "Android won't allow another Wi-Fi scan yet. Wait for the timer.") }
            return
        }
        val since = now()
        _find.update { it?.copy(measuring = true, measureNote = null) }
        measureJob = scope.launch {
            val headings = mutableListOf(start.toDouble())
            val limit = if (f.target.isWifi) 12_000L else 28_000L
            var got: Double? = null
            while (now() - since < limit) {
                delay(250)
                heading.value?.let { headings += it.toDouble() }
                val cur = _find.value ?: return@launch
                if ((cur.lastHeardMs ?: 0) > since) { got = cur.rawRssi; break }
            }
            val mean = SweepAnalyzer.meanHeading(headings)
            val moved = headings.maxOf { kotlin.math.abs(io.towerscope.calc.Geo.angleDelta(mean, it)) } > 30
            _find.update {
                it?.copy(
                    measuring = false,
                    samples = if (got != null && !moved) it.samples + SweepSample(mean, got) else it.samples,
                    measureNote = when {
                        got == null -> "Didn't hear it facing this way. Try again, or turn and measure there."
                        moved -> "You turned while measuring. Hold still until it finishes."
                        else -> null
                    },
                )
            }
        }
    }

    private fun cancelMeasure() {
        measureJob?.cancel(); measureJob = null
        _find.update { it?.copy(measuring = false) }
    }

    // ---- Vault ------------------------------------------------------------------------------

    fun unlockVault() {
        if (_vault.value != VaultState.Locked) return
        _vault.value = VaultState.Unlocking
        _vaultNote.value = null
        services.vault.unlock { r ->
            when (r) {
                UnlockResult.UNLOCKED -> openVault()
                UnlockResult.CANCELLED -> _vault.value = VaultState.Locked
                UnlockResult.NO_SCREEN_LOCK -> { _vault.value = VaultState.Locked; _vaultNote.value = "Set a screen lock in Android settings first." }
                UnlockResult.FAILED -> { _vault.value = VaultState.Locked; _vaultNote.value = "Couldn't unlock. Please try again." }
            }
        }
    }

    private fun openVault() {
        try {
            services.vault.setSecureScreen(true)
            _vault.value = VaultState.Unlocked(VaultCodec.decode(services.vault.read()))
            vaultTimer?.cancel()
            vaultTimer = scope.launch { delay(VAULT_OPEN_MS); lockVault() }
        } catch (e: VaultException) {
            services.vault.setSecureScreen(false)
            _vault.value = if (e.keyLost) VaultState.KeyLost else VaultState.Locked
            if (!e.keyLost) _vaultNote.value = "Couldn't open the vault. Please try again."
        } catch (e: IllegalArgumentException) {
            services.vault.setSecureScreen(false)
            _vault.value = VaultState.KeyLost // decrypted to something unreadable
        }
    }

    fun lockVault() {
        vaultTimer?.cancel(); vaultTimer = null
        if (_vault.value is VaultState.Unlocked || _vault.value == VaultState.Unlocking) _vault.value = VaultState.Locked
        services.vault.setSecureScreen(false)
    }

    /** Adds or replaces an entry. Returns false when it couldn't be saved. */
    fun saveEntry(e: VaultEntry): Boolean = change { list -> list.filter { it.id != e.id } + e }

    fun deleteEntry(id: String): Boolean = change { list -> list.filter { it.id != id } }

    private fun change(f: (List<VaultEntry>) -> List<VaultEntry>): Boolean {
        val cur = _vault.value as? VaultState.Unlocked ?: return false
        val next = f(cur.entries).sortedBy { it.ssid.lowercase() }
        return try {
            services.vault.write(VaultCodec.encode(next))
            _vault.value = VaultState.Unlocked(next)
            true
        } catch (e: VaultException) {
            lockVault()
            _vaultNote.value = "Not saved. Unlock the vault and try again."
            false
        }
    }

    fun importQr(camera: Boolean) {
        _vaultNote.value = null
        val done: (QrRead) -> Unit = { r ->
            when (r) {
                is QrRead.Text -> importText(r.value)
                QrRead.NotFound -> _vaultNote.value = "No QR code found in that picture."
                QrRead.Unavailable -> _vaultNote.value = "Couldn't open that. Try another way to import."
                QrRead.Cancelled -> {}
            }
        }
        if (camera) services.vault.photographQr(done) else services.vault.pickQrImage(done)
    }

    fun importText(text: String) {
        val q = WifiQr.parse(text)
        if (q == null) { _vaultNote.value = "That isn't a Wi-Fi QR code."; return }
        _pendingQr.value = q
        if (_vault.value == VaultState.Locked) unlockVault()
    }

    fun clearPendingQr() { _pendingQr.value = null }

    fun eraseVault() {
        services.vault.erase()
        _vault.value = VaultState.Locked
        _vaultNote.value = null
    }

    fun newId(): String = now().toString(36) + kotlin.random.Random.nextInt(1 shl 20).toString(36)

    fun fromQr(q: WifiQr) = VaultEntry(newId(), q.ssid, q.password, q.type, q.hidden)

    private companion object {
        const val K_SCANS = "wifi_scan_times"
        const val AUTO_SCAN_MS = 30_000L
        const val BT_KEEP_MS = 60_000L
        const val FULL_SWEEP = 0.9
        // Under the key's own 5-minute limit, so a save never fails while the vault looks open.
        const val VAULT_OPEN_MS = 4 * 60_000L
    }
}
