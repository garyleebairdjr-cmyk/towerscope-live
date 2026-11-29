package io.towerscope.platform

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult as LeScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import io.towerscope.calc.WifiSecurityParser
import io.towerscope.model.BtKind
import io.towerscope.model.BtSighting
import io.towerscope.model.WifiConnection
import io.towerscope.model.WifiNetwork
import io.towerscope.model.radioName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Wi-Fi, Bluetooth and vault access for Wireless mode. Scans only run while a screen collects them. */
class AndroidWireless(private val app: Context) : WirelessServices {
    private val wifiManager = app.getSystemService(WifiManager::class.java)
    private val btAdapter get() = app.getSystemService(BluetoothManager::class.java)?.adapter
    private val vendors = OuiLookup(app)

    private val _access = MutableStateFlow(WirelessAccess())
    override val access: StateFlow<WirelessAccess> = _access

    /** Set by the activity, which owns the permission dialogs. */
    var wifiRequester: (() -> Unit)? = null
    var bluetoothRequester: (() -> Unit)? = null
    private var wifiAsked = false
    private var bluetoothAsked = false

    override val vault = AndroidVault(app)

    private fun granted(p: String) = ContextCompat.checkSelfPermission(app, p) == PackageManager.PERMISSION_GRANTED

    override fun refreshAccess() {
        val fine = granted(Manifest.permission.ACCESS_FINE_LOCATION)
        val s = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        val lm = app.getSystemService(LocationManager::class.java)
        _access.value = WirelessAccess(
            // Android ties Wi-Fi scan results to precise location on every version.
            wifiGranted = fine,
            wifiAsked = wifiAsked,
            bluetoothGranted = if (s) granted(Manifest.permission.BLUETOOTH_SCAN) && granted(Manifest.permission.BLUETOOTH_CONNECT) else fine,
            bluetoothAsked = bluetoothAsked,
            wifiOn = wifiManager != null && (wifiManager.isWifiEnabled || @Suppress("DEPRECATION") wifiManager.isScanAlwaysAvailable),
            bluetoothOn = runCatching { btAdapter?.isEnabled == true }.getOrDefault(false),
            hasBluetooth = btAdapter != null,
            locationOn = lm?.isLocationEnabled ?: true,
            bluetoothNeedsLocation = !s,
        )
    }

    override fun requestWifi() { wifiAsked = true; wifiRequester?.invoke() }
    override fun requestBluetooth() { bluetoothAsked = true; bluetoothRequester?.invoke() }

    private fun open(action: String, data: Uri? = null) {
        runCatching { app.startActivity(Intent(action, data).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
    override fun openAppSettings() = open(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.packageName, null))
    override fun openWifiSettings() = open(Settings.ACTION_WIFI_SETTINGS)
    override fun openBluetoothSettings() = open(Settings.ACTION_BLUETOOTH_SETTINGS)
    override fun openLocationSettings() = open(Settings.ACTION_LOCATION_SOURCE_SETTINGS)

    // ---- Wi-Fi ------------------------------------------------------------------------------

    override val wifi: WifiScanner = object : WifiScanner {
        @SuppressLint("MissingPermission")
        override fun results(): Flow<List<WifiNetwork>> = callbackFlow {
            fun push() {
                val list = runCatching { wifiManager.scanResults }.getOrNull() ?: return
                trySend(list.filter { it.BSSID != null }.map { it.toNetwork() }.distinctBy { it.bssid })
            }
            val r = object : BroadcastReceiver() {
                override fun onReceive(c: Context?, i: Intent?) = push()
            }
            // The system sends this, and only system apps may send it, so the receiver stays unexported.
            ContextCompat.registerReceiver(app, r, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
            push()
            awaitClose { app.unregisterReceiver(r) }
        }.flowOn(Dispatchers.Default)

        @Suppress("DEPRECATION") // The only way to ask for a scan; there is no replacement.
        override fun startScan(): Boolean = runCatching { wifiManager.startScan() }.getOrDefault(false)

        override fun throttleEnabled(): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) runCatching { wifiManager.isScanThrottleEnabled }.getOrDefault(true) else true

        @Suppress("DEPRECATION") // Polling is what we want here; the callback replacement only fires on change.
        override fun connection(): Flow<WifiConnection?> = flow {
            while (true) {
                val i = runCatching { wifiManager.connectionInfo }.getOrNull()
                val bssid = i?.bssid?.uppercase()
                emit(
                    if (i == null || bssid == null || i.networkId == -1 && i.rssi <= -127 || bssid == "02:00:00:00:00:00" || bssid == "00:00:00:00:00:00") null
                    else WifiConnection(radioName(i.ssid?.removeSurrounding("\"")?.takeIf { it != "<unknown ssid>" }), bssid, i.rssi, i.frequency, i.linkSpeed.takeIf { it > 0 }),
                )
                delay(1000)
            }
        }.flowOn(Dispatchers.Default)
    }

    @Suppress("DEPRECATION") // SSID still works on every supported version.
    private fun ScanResult.toNetwork(): WifiNetwork {
        val bssid = BSSID.uppercase()
        val ageMs = (SystemClock.elapsedRealtime() - timestamp / 1000).coerceAtLeast(0)
        return WifiNetwork(
            // Hidden networks broadcast an empty name or a run of NULs.
            ssid = radioName(SSID?.takeIf { it != "<unknown ssid>" }).orEmpty(),
            bssid = bssid, rssi = level, frequencyMhz = frequency,
            channelWidthMhz = when (channelWidth) {
                ScanResult.CHANNEL_WIDTH_20MHZ -> 20
                ScanResult.CHANNEL_WIDTH_40MHZ -> 40
                ScanResult.CHANNEL_WIDTH_80MHZ -> 80
                ScanResult.CHANNEL_WIDTH_160MHZ, ScanResult.CHANNEL_WIDTH_80MHZ_PLUS_MHZ -> 160
                5 -> 320 // CHANNEL_WIDTH_320MHZ, API 33
                else -> null
            },
            security = WifiSecurityParser.parse(capabilities.orEmpty()),
            vendor = vendors.vendor(bssid),
            seenMs = System.currentTimeMillis() - ageMs,
        )
    }

    // ---- Bluetooth --------------------------------------------------------------------------

    override val bluetooth: BluetoothScanner = object : BluetoothScanner {
        @SuppressLint("MissingPermission")
        override fun sightings(includeClassic: Boolean, includeLe: Boolean): Flow<BtSighting> = callbackFlow {
            val adapter = btAdapter?.takeIf { it.isEnabled }
            if (adapter == null) {
                awaitClose { }
                return@callbackFlow
            }
            val le = object : ScanCallback() {
                override fun onScanResult(type: Int, r: LeScanResult) { trySend(r.toSighting()) }
                override fun onBatchScanResults(rs: MutableList<LeScanResult>) { rs.forEach { trySend(it.toSighting()) } }
            }
            val scanner = if (includeLe) adapter.bluetoothLeScanner else null
            runCatching {
                scanner?.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), le)
            }
            var receiver: BroadcastReceiver? = null
            if (includeClassic) {
                receiver = object : BroadcastReceiver() {
                    override fun onReceive(c: Context?, i: Intent?) { if (i?.action == BluetoothDevice.ACTION_FOUND) i.toSighting()?.let { trySend(it) } }
                }
                // Sent by the Bluetooth process, which counts as the system here.
                ContextCompat.registerReceiver(app, receiver, IntentFilter(BluetoothDevice.ACTION_FOUND), ContextCompat.RECEIVER_EXPORTED)
                launch {
                    while (isActive) {
                        if (runCatching { adapter.isDiscovering }.getOrDefault(true).not()) runCatching { adapter.startDiscovery() }
                        delay(2_000)
                    }
                }
            }
            awaitClose {
                runCatching { scanner?.stopScan(le) }
                receiver?.let { r ->
                    runCatching { adapter.cancelDiscovery() }
                    app.unregisterReceiver(r)
                }
            }
        }.buffer(256).flowOn(Dispatchers.Default)
    }

    @SuppressLint("MissingPermission")
    private fun LeScanResult.toSighting(): BtSighting {
        val rec = scanRecord
        val maker = rec?.manufacturerSpecificData?.takeIf { it.size() > 0 }?.keyAt(0)?.let { COMPANY[it] }
        return BtSighting(
            name = radioName(rec?.deviceName) ?: radioName(runCatching { device.name }.getOrNull()),
            address = device.address, rssi = rssi,
            kind = if (runCatching { device.type }.getOrNull() == BluetoothDevice.DEVICE_TYPE_DUAL) BtKind.DUAL else BtKind.LE,
            category = rec?.bytes?.let { appearance(it) } ?: category(runCatching { device.bluetoothClass }.getOrNull()),
            // BLE addresses are usually random, so the hardware prefix only means something when Android says it's public.
            vendor = maker ?: if (isPublic(device)) vendors.vendor(device.address) else null,
            txPowerDbm = rec?.txPowerLevel?.takeIf { it in -60..20 } ?: txPower.takeIf { it in -60..20 },
            seenMs = System.currentTimeMillis(),
        )
    }

    private fun isPublic(d: BluetoothDevice) =
        Build.VERSION.SDK_INT >= 35 && runCatching { d.addressType == BluetoothDevice.ADDRESS_TYPE_PUBLIC }.getOrDefault(false)

    @Suppress("DEPRECATION")
    @SuppressLint("MissingPermission")
    private fun Intent.toSighting(): BtSighting? {
        val d: BluetoothDevice = getParcelableExtra(BluetoothDevice.EXTRA_DEVICE) ?: return null
        val rssi = getShortExtra(BluetoothDevice.EXTRA_RSSI, Short.MIN_VALUE).takeIf { it != Short.MIN_VALUE } ?: return null
        val type = runCatching { d.type }.getOrNull()
        return BtSighting(
            name = radioName(getStringExtra(BluetoothDevice.EXTRA_NAME)) ?: radioName(runCatching { d.name }.getOrNull()),
            address = d.address, rssi = rssi.toInt(),
            // Discovery also reports BLE-only devices it happens to hear.
            kind = when (type) { BluetoothDevice.DEVICE_TYPE_LE -> BtKind.LE; BluetoothDevice.DEVICE_TYPE_DUAL -> BtKind.DUAL; else -> BtKind.CLASSIC },
            category = category(getParcelableExtra(BluetoothDevice.EXTRA_CLASS)),
            vendor = if (type != BluetoothDevice.DEVICE_TYPE_LE) vendors.vendor(d.address) else null,
            txPowerDbm = null, seenMs = System.currentTimeMillis(),
        )
    }

    private fun category(c: BluetoothClass?): String? = when (c?.deviceClass) {
        null -> null
        BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES, BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET -> "Headphones"
        BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER, BluetoothClass.Device.AUDIO_VIDEO_PORTABLE_AUDIO, BluetoothClass.Device.AUDIO_VIDEO_HIFI_AUDIO -> "Speaker"
        BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO, BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE -> "Car or hands-free"
        BluetoothClass.Device.AUDIO_VIDEO_VIDEO_DISPLAY_AND_LOUDSPEAKER, BluetoothClass.Device.AUDIO_VIDEO_VIDEO_MONITOR -> "TV or display"
        BluetoothClass.Device.WEARABLE_WRIST_WATCH -> "Watch"
        else -> when (c.majorDeviceClass) {
            BluetoothClass.Device.Major.PHONE -> "Phone"
            BluetoothClass.Device.Major.COMPUTER -> "Computer"
            BluetoothClass.Device.Major.AUDIO_VIDEO -> "Audio or video"
            BluetoothClass.Device.Major.PERIPHERAL -> "Keyboard, mouse or controller"
            BluetoothClass.Device.Major.IMAGING -> "Printer or camera"
            BluetoothClass.Device.Major.WEARABLE -> "Wearable"
            BluetoothClass.Device.Major.HEALTH -> "Health device"
            BluetoothClass.Device.Major.NETWORKING -> "Network device"
            BluetoothClass.Device.Major.TOY -> "Toy"
            else -> null
        }
    }

    /** BLE "appearance" (advertising type 0x19): a 16-bit category, in the top ten bits. */
    private fun appearance(b: ByteArray): String? {
        var i = 0
        while (i < b.size) {
            val len = b[i].toInt() and 0xFF
            if (len == 0 || i + len >= b.size) return null
            if (b[i + 1].toInt() and 0xFF == 0x19 && len >= 3) {
                val v = (b[i + 2].toInt() and 0xFF) or ((b[i + 3].toInt() and 0xFF) shl 8)
                return APPEARANCE[v shr 6]
            }
            i += len + 1
        }
        return null
    }

    private companion object {
        val APPEARANCE = mapOf(
            1 to "Phone", 2 to "Computer", 3 to "Watch", 4 to "Clock", 5 to "TV or display", 6 to "Remote control", 7 to "Glasses",
            8 to "Tag", 9 to "Keyring", 10 to "Media player", 12 to "Thermometer", 13 to "Heart-rate sensor", 14 to "Blood-pressure monitor",
            15 to "Keyboard, mouse or controller", 16 to "Glucose meter", 17 to "Running sensor", 18 to "Cycling sensor", 21 to "Sensor",
            22 to "Light", 31 to "Light", 33 to "Speaker", 34 to "Speaker", 37 to "Headphones", 41 to "Hearing aid", 49 to "Pulse oximeter",
            50 to "Scale",
        )
        // Bluetooth SIG company identifiers, for the most common makers.
        val COMPANY = mapOf(
            0x004C to "Apple", 0x0006 to "Microsoft", 0x0075 to "Samsung", 0x00E0 to "Google", 0x0087 to "Garmin", 0x009E to "Bose",
            0x012D to "Sony", 0x0057 to "Harman", 0x0171 to "Amazon", 0x0157 to "Huami", 0x038F to "Xiaomi", 0x027D to "Huawei",
            0x0059 to "Nordic Semiconductor", 0x000D to "Texas Instruments", 0x02E5 to "Espressif", 0x0499 to "Ruuvi", 0x0067 to "Jabra",
        )
    }
}

/** Hardware maker from a MAC address, using the IEEE list bundled in the app. Never goes online. */
class OuiLookup(private val app: Context) {
    private val table: Map<String, String> by lazy {
        runCatching {
            buildMap(60_000) {
                app.assets.open("oui.txt").bufferedReader().useLines { lines ->
                    lines.forEach { l ->
                        val tab = l.indexOf('\t')
                        if (tab > 0) { val v = l.substring(0, tab); l.substring(tab + 1).split(',').forEach { put(it, v) } }
                    }
                }
            }
        }.getOrDefault(emptyMap())
    }

    fun vendor(mac: String): String? {
        val hex = mac.filter { it != ':' && it != '-' }.uppercase()
        val first = hex.take(2).toIntOrNull(16) ?: return null
        // Locally administered: made up by the device, so it names no maker.
        if (hex.length != 12 || first and 0x02 != 0) return null
        return table[hex.take(9)] ?: table[hex.take(7)] ?: table[hex.take(6)]
    }
}
