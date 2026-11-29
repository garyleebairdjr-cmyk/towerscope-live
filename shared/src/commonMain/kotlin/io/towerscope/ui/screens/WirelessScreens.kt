package io.towerscope.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Straighten
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiFind
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.towerscope.AppController
import io.towerscope.WirelessController
import io.towerscope.calc.Fmt
import io.towerscope.calc.PathLoss
import io.towerscope.calc.ShortRange
import io.towerscope.calc.WifiBands
import io.towerscope.calc.WirelessSignal
import io.towerscope.calc.fmt
import io.towerscope.model.BtDevice
import io.towerscope.model.FindTarget
import io.towerscope.model.WifiNetwork
import io.towerscope.model.WifiSecurity
import io.towerscope.ui.Navigator
import io.towerscope.ui.Route
import io.towerscope.ui.ScreenColumn
import io.towerscope.ui.Tab
import io.towerscope.ui.components.Divider
import io.towerscope.ui.components.GlassCard
import io.towerscope.ui.components.GradePill
import io.towerscope.ui.components.InfoNote
import io.towerscope.ui.components.KeyValueRow
import io.towerscope.ui.components.Pill
import io.towerscope.ui.components.ScanningLabel
import io.towerscope.ui.components.SectionHeader
import io.towerscope.ui.components.SignalBars
import io.towerscope.ui.theme.Mono
import io.towerscope.ui.theme.Palette
import io.towerscope.ui.theme.TextStyles
import kotlinx.coroutines.delay

/** Current time, ticking once a second while on screen. */
@Composable
internal fun rememberTick(w: WirelessController): Long {
    var t by remember { mutableLongStateOf(w.now()) }
    LaunchedEffect(Unit) { while (true) { delay(1000); t = w.now() } }
    return t
}

@Composable
internal fun PrimaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, icon: ImageVector? = null, onClick: () -> Unit) {
    Button(
        onClick = onClick, enabled = enabled, modifier = modifier,
        colors = ButtonDefaults.buttonColors(containerColor = Palette.Cyan, contentColor = Palette.Bg),
    ) {
        icon?.let { Icon(it, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)) }
        Text(text, fontWeight = FontWeight.SemiBold)
    }
}

// =============================================================================================
// Permissions and radio switches
// =============================================================================================

@Composable
private fun AskCard(icon: ImageVector, title: String, body: String, button: String, extra: @Composable (() -> Unit)? = null, onClick: () -> Unit) {
    GlassCard(Modifier.fillMaxWidth(), accent = Palette.Cyan) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, tint = Palette.Cyan, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(10.dp))
            Text(title, fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Palette.Text)
        }
        Spacer(Modifier.height(8.dp))
        Text(body, fontSize = 13.sp, color = Palette.TextDim, lineHeight = 18.sp)
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            PrimaryButton(button, onClick = onClick)
            extra?.invoke()
        }
    }
}

/** Shows what is missing for Wi-Fi, if anything. True when scanning can run. */
@Composable
internal fun wifiReady(w: WirelessController): Boolean {
    val a by w.services.access.collectAsState()
    when {
        !a.wifiGranted -> AskCard(
            Icons.Rounded.Wifi, "See nearby Wi-Fi",
            "Android only shows apps the list of nearby Wi-Fi networks when they have precise location. TowerScope uses it for the " +
                "list and signal strength, only while this screen is open. Network details stay on this phone and aren't saved.",
            "Continue",
            extra = if (a.wifiAsked) ({ OutlinedButton(onClick = { w.services.openAppSettings() }) { Text("Open settings") } }) else null,
        ) { w.services.requestWifi() }
        !a.locationOn -> AskCard(
            Icons.Rounded.Wifi, "Location is off", "Android returns no Wi-Fi networks while the phone's Location switch is off.", "Location settings",
        ) { w.services.openLocationSettings() }
        !a.wifiOn -> AskCard(Icons.Rounded.Wifi, "Wi-Fi is off", "Turn on Wi-Fi to see nearby networks.", "Wi-Fi settings") { w.services.openWifiSettings() }
        else -> return true
    }
    return false
}

@Composable
internal fun bluetoothReady(w: WirelessController): Boolean {
    val a by w.services.access.collectAsState()
    when {
        !a.hasBluetooth -> InfoNote("This phone has no Bluetooth.", icon = Icons.Rounded.Info)
        !a.bluetoothGranted -> AskCard(
            Icons.Rounded.Bluetooth, "See nearby Bluetooth devices",
            (if (a.bluetoothNeedsLocation) "On this version of Android, finding Bluetooth devices needs precise location. "
            else "Android calls this permission \"Nearby devices\". ") +
                "TowerScope uses it to list devices and their signal strength, only while this screen is open. It never connects to " +
                "them. Device details stay on this phone and aren't saved.",
            "Continue",
            extra = if (a.bluetoothAsked) ({ OutlinedButton(onClick = { w.services.openAppSettings() }) { Text("Open settings") } }) else null,
        ) { w.services.requestBluetooth() }
        a.bluetoothNeedsLocation && !a.locationOn -> AskCard(
            Icons.Rounded.Bluetooth, "Location is off", "This version of Android finds no Bluetooth devices while the Location switch is off.", "Location settings",
        ) { w.services.openLocationSettings() }
        !a.bluetoothOn -> AskCard(Icons.Rounded.Bluetooth, "Bluetooth is off", "Turn on Bluetooth to see nearby devices.", "Bluetooth settings") { w.services.openBluetoothSettings() }
        else -> return true
    }
    return false
}

/** Picks up radio switches flipped from the quick-settings panel, which doesn't pause the app. */
@Composable
internal fun WatchAccess(w: WirelessController) {
    val a by w.services.access.collectAsState()
    LaunchedEffect(Unit) { while (true) { delay(2000); w.services.refreshAccess() } }
    var first by remember { mutableStateOf(true) }
    LaunchedEffect(a) { if (first) first = false else w.onAccessChanged() }
}

// =============================================================================================
// Wi-Fi
// =============================================================================================

private enum class Band(val label: String) { ALL("All"), G24("2.4"), G5("5"), G6("6 GHz") }

@Composable
fun WifiScreen(controller: AppController, w: WirelessController, nav: Navigator) {
    val settings by controller.settings.collectAsState()
    val state by w.wifi.collectAsState()
    val conn by w.connection.collectAsState()
    val auto by w.autoScan.collectAsState()
    val now = rememberTick(w)
    var band by remember { mutableStateOf(Band.ALL) }
    WatchAccess(w)

    ScreenColumn {
        if (!wifiReady(w)) return@ScreenColumn

        GlassCard(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${state.networks.size} access points", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Palette.Text)
                    val hidden = state.networks.count { it.hidden }
                    Text(
                        listOfNotNull(
                            if (hidden > 0) "$hidden hidden" else null,
                            state.lastScanMs?.let { "heard " + Fmt.ago((now - it).coerceAtLeast(0)) },
                        ).joinToString(" · ").ifEmpty { "Waiting for the first scan" },
                        fontSize = 12.sp, color = Palette.TextDim,
                    )
                }
                if (state.scanning) ScanningLabel("Scanning…")
            }
            Spacer(Modifier.height(12.dp))
            val wait = ((state.nextScanMs - now + 999) / 1000).coerceAtLeast(0)
            Row(verticalAlignment = Alignment.CenterVertically) {
                PrimaryButton(if (wait > 0) "Next scan in ${wait}s" else "Scan now", enabled = wait == 0L && !state.scanning, icon = Icons.Rounded.Refresh) { w.scanWifi() }
                Spacer(Modifier.weight(1f))
                Text("Auto", fontSize = 13.sp, color = Palette.TextDim)
                Spacer(Modifier.width(8.dp))
                Switch(auto, { w.autoScan.value = it }, colors = SwitchDefaults.colors(checkedThumbColor = Palette.Cyan, checkedTrackColor = Palette.Cyan.copy(alpha = 0.3f)))
            }
            Spacer(Modifier.height(4.dp))
            Text(
                if (state.throttled) "Android allows 4 scans every 2 minutes · ${state.scansLeft} left"
                else "Scan throttling is off in developer options",
                fontSize = 11.sp, color = Palette.TextFaint,
            )
        }

        conn?.let { c ->
            GlassCard(Modifier.fillMaxWidth(), accent = Palette.Green, onClick = { nav.push(Route.Wifi(c.bssid)) }) {
                SectionHeader("Connected", subtitle = "Live signal, not limited by scans")
                SignalLine(
                    c.ssid ?: state.networks.firstOrNull { it.bssid == c.bssid }?.title ?: "This network",
                    listOfNotNull(WifiBands.band(c.frequencyMhz), WifiBands.channel(c.frequencyMhz)?.let { "ch $it" }, c.linkMbps?.let { "$it Mbps link" }).joinToString(" · "),
                    c.rssi.toDouble(), ShortRange.format(PathLoss.wifi(c.rssi, c.frequencyMhz, settings.pathLoss), settings.units),
                )
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Band.entries.forEach { b -> Chip(b.label, band == b) { band = b } }
        }
        val shown = state.networks.filter {
            when (band) {
                Band.ALL -> true
                Band.G24 -> WifiBands.band(it.frequencyMhz) == "2.4 GHz"
                Band.G5 -> WifiBands.band(it.frequencyMhz) == "5 GHz"
                Band.G6 -> WifiBands.band(it.frequencyMhz) == "6 GHz"
            }
        }
        if (shown.isEmpty()) InfoNote(if (state.networks.isEmpty()) "No networks heard yet." else "None heard on this band.", icon = Icons.Rounded.Info)
        shown.forEach { n ->
            GlassCard(Modifier.fillMaxWidth(), onClick = { nav.push(Route.Wifi(n.bssid)) }, accent = if (n.bssid == conn?.bssid) Palette.Green else null) {
                SignalLine(
                    n.title,
                    listOfNotNull(WifiBands.band(n.frequencyMhz), WifiBands.channel(n.frequencyMhz)?.let { "ch $it" }, n.vendor).joinToString(" · "),
                    n.rssi.toDouble(), ShortRange.format(PathLoss.wifi(n, settings.pathLoss), settings.units),
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(n.bssid, fontFamily = Mono, fontSize = 11.sp, color = Palette.TextFaint, modifier = Modifier.weight(1f))
                    if (n.hidden) Pill("HIDDEN", Palette.Violet)
                    Pill(n.security.label, securityColor(n.security))
                }
            }
        }
        EstimateNote()
    }
}

@Composable
internal fun Chip(label: String, selected: Boolean, onClick: () -> Unit) = androidx.compose.material3.FilterChip(
    selected = selected, onClick = onClick, label = { Text(label) },
    colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(selectedContainerColor = Palette.Cyan.copy(alpha = 0.18f), selectedLabelColor = Palette.Cyan),
)

private fun securityColor(s: WifiSecurity) = when (s) {
    WifiSecurity.OPEN, WifiSecurity.WEP -> Palette.Red
    WifiSecurity.WPA, WifiSecurity.UNKNOWN -> Palette.Amber
    else -> Palette.Green
}

/** Name, details, bars, dBm and an estimated distance. */
@Composable
internal fun SignalLine(title: String, subtitle: String, rssi: Double, distance: String) {
    val color = Palette.grade(WirelessSignal.grade(rssi))
    Row(verticalAlignment = Alignment.CenterVertically) {
        SignalBars(WirelessSignal.bars(rssi), color)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 15.sp, color = Palette.Text, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotEmpty()) Text(subtitle, fontSize = 12.sp, color = Palette.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text("${rssi.fmt(0)} dBm", fontFamily = Mono, fontSize = 13.sp, color = color)
            Text("~$distance est.", fontSize = 11.sp, color = Palette.TextDim)
        }
    }
}

@Composable
private fun EstimateNote() = InfoNote(
    "Distances are estimates from signal strength. Walls, bodies and transmit power can easily make them two or three times too long or short. " +
        "Calibrate them in Settings.",
    icon = Icons.Rounded.Straighten,
)

@Composable
fun WifiDetailScreen(controller: AppController, w: WirelessController, nav: Navigator, bssid: String) {
    val settings by controller.settings.collectAsState()
    val state by w.wifi.collectAsState()
    val conn by w.connection.collectAsState()
    val now = rememberTick(w)
    var last by remember { mutableStateOf<WifiNetwork?>(null) }
    val found = state.networks.firstOrNull { it.bssid == bssid }
    if (found != null) last = found
    val n = found ?: last
    val joined = conn?.takeIf { it.bssid == bssid }
    ScreenColumn {
        if (n == null && joined == null) {
            InfoNote("This network hasn't been heard recently.", icon = Icons.Rounded.Info)
            return@ScreenColumn
        }
        val rssi = (joined?.rssi ?: n!!.rssi).toDouble()
        val mhz = joined?.frequencyMhz ?: n!!.frequencyMhz
        val title = n?.title ?: joined?.ssid ?: "This network"
        DetailHeader(
            title, listOfNotNull(n?.vendor, bssid).joinToString(" · "), rssi,
            ShortRange.format(PathLoss.wifi(rssi.toInt(), mhz, settings.pathLoss), settings.units),
            if (joined != null) "CONNECTED" else if (n?.hidden == true) "HIDDEN" else null,
        )
        FindButton { w.selectTarget(FindTarget(true, bssid, title)); nav.select(Tab.FIND) }
        GlassCard(Modifier.fillMaxWidth()) {
            SectionHeader("Details")
            KeyValueRow("Name (SSID)", if (n?.hidden == true) "Hidden" else title, hint = if (n?.hidden == true) "The owner chose not to broadcast it" else null)
            Divider(); KeyValueRow("Address (BSSID)", bssid)
            Divider(); KeyValueRow("Maker", n?.vendor ?: "Unknown", hint = if (n?.vendor == null) privateAddressHint(bssid) else "From the address, using a list in the app")
            Divider(); KeyValueRow("Band", WifiBands.band(mhz), hint = "$mhz MHz")
            WifiBands.channel(mhz)?.let { Divider(); KeyValueRow("Channel", "$it", hint = n?.channelWidthMhz?.let { c -> "$c MHz wide" }) }
            n?.let { Divider(); KeyValueRow("Security", it.security.label) }
            joined?.linkMbps?.let { Divider(); KeyValueRow("Link speed", "$it Mbps") }
            n?.takeIf { joined == null }?.let { Divider(); KeyValueRow("Last heard", Fmt.ago((now - it.seenMs).coerceAtLeast(0))) }
        }
        CalibrateCard { controller.updateSettings { it.copy(pathLoss = it.pathLoss.copy(wifiRefDbm = kotlin.math.round(PathLoss.calibrateWifi(rssi, mhz)))) } }
    }
}

private fun privateAddressHint(mac: String): String {
    val first = mac.take(2).toIntOrNull(16) ?: return "Not in the list"
    return if (first and 2 != 0) "The address is made up by the device, so it names no maker" else "Not in the list"
}

@Composable
private fun DetailHeader(title: String, subtitle: String, rssi: Double, distance: String, pill: String?) {
    val grade = WirelessSignal.grade(rssi)
    GlassCard(Modifier.fillMaxWidth(), accent = Palette.grade(grade)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 22.sp, fontWeight = FontWeight.SemiBold, color = Palette.Text)
                Text(subtitle, fontSize = 12.sp, color = Palette.TextDim)
            }
            pill?.let { Pill(it, Palette.Green); Spacer(Modifier.width(8.dp)) }
            GradePill(grade)
        }
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f)) {
                Text("SIGNAL", style = TextStyles.overline)
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(rssi.fmt(0), style = TextStyles.metricLarge)
                    Text(" dBm", style = TextStyles.unit, modifier = Modifier.padding(bottom = 8.dp))
                }
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("DISTANCE · ESTIMATE", style = TextStyles.overline)
                Text("~$distance", style = TextStyles.metric, modifier = Modifier.padding(bottom = 8.dp))
            }
        }
    }
}

@Composable
private fun FindButton(onClick: () -> Unit) = PrimaryButton("Find it", Modifier.fillMaxWidth(), icon = Icons.Rounded.Explore, onClick = onClick)

@Composable
private fun CalibrateCard(onCalibrate: () -> Unit) {
    var done by remember { mutableStateOf(false) }
    GlassCard(Modifier.fillMaxWidth()) {
        SectionHeader("Calibrate distance")
        Text("Stand about 1 metre (3.3 ft) away with a clear view, then tap. This sets the one-metre signal for every estimate of this kind.", fontSize = 13.sp, color = Palette.TextDim, lineHeight = 18.sp)
        TextButton(onClick = { onCalibrate(); done = true }) { Text(if (done) "Calibrated. Tap to do it again" else "I'm 1 metre away: calibrate") }
    }
}

// =============================================================================================
// Bluetooth
// =============================================================================================

@Composable
fun BluetoothScreen(controller: AppController, w: WirelessController, nav: Navigator) {
    val settings by controller.settings.collectAsState()
    val devices by w.bluetooth.collectAsState()
    var namedOnly by remember { mutableStateOf(false) }
    WatchAccess(w)
    // Re-sort every few seconds, not on every reading, so rows don't jump under a finger.
    var order by remember { mutableStateOf<List<String>>(emptyList()) }
    val latest by androidx.compose.runtime.rememberUpdatedState(devices)
    LaunchedEffect(Unit) { while (true) { order = latest.values.sortedByDescending { it.rssi }.map { it.address }; delay(if (order.isEmpty()) 500 else 3000) } }

    ScreenColumn {
        if (!bluetoothReady(w)) return@ScreenColumn
        GlassCard(Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${devices.size} devices", fontSize = 20.sp, fontWeight = FontWeight.SemiBold, color = Palette.Text)
                    Text("${devices.values.count { !it.name.isNullOrBlank() }} with a name · heard in the last minute", fontSize = 12.sp, color = Palette.TextDim)
                }
                ScanningLabel("Scanning…")
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("All", !namedOnly) { namedOnly = false }
                Chip("Named only", namedOnly) { namedOnly = true }
            }
        }
        val shown = order.mapNotNull { devices[it] }.filter { !namedOnly || !it.name.isNullOrBlank() }
        if (shown.isEmpty()) InfoNote("No devices heard yet.", icon = Icons.Rounded.Info)
        shown.forEach { d ->
            GlassCard(Modifier.fillMaxWidth(), onClick = { nav.push(Route.Bluetooth(d.address)) }) {
                SignalLine(d.title, btSubtitle(d), d.rssi, ShortRange.format(PathLoss.bt(d, settings.pathLoss), settings.units))
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(d.address, fontFamily = Mono, fontSize = 11.sp, color = Palette.TextFaint, modifier = Modifier.weight(1f))
                    Pill(d.kind.label, Palette.Blue)
                }
            }
        }
        InfoNote(
            "Many phones and tags change their Bluetooth address every few minutes, so one device can show up more than once over time. " +
                "Some location beacons are left out, because TowerScope told Android it won't use Bluetooth to work out where you are.",
            icon = Icons.Rounded.Info,
        )
        EstimateNote()
    }
}

private fun btSubtitle(d: BtDevice) = listOfNotNull(d.category, d.vendor).joinToString(" · ")

@Composable
fun BluetoothDetailScreen(controller: AppController, w: WirelessController, nav: Navigator, address: String) {
    val settings by controller.settings.collectAsState()
    val devices by w.bluetooth.collectAsState()
    val now = rememberTick(w)
    var last by remember { mutableStateOf<BtDevice?>(null) }
    devices[address]?.let { last = it }
    val d = last
    ScreenColumn {
        if (d == null) {
            InfoNote("This device hasn't been heard recently.", icon = Icons.Rounded.Info)
            return@ScreenColumn
        }
        DetailHeader(d.title, btSubtitle(d).ifEmpty { d.address }, d.rssi, ShortRange.format(PathLoss.bt(d, settings.pathLoss), settings.units), null)
        FindButton { w.selectTarget(FindTarget(false, address, d.title)); nav.select(Tab.FIND) }
        GlassCard(Modifier.fillMaxWidth()) {
            SectionHeader("Details")
            KeyValueRow("Address", d.address)
            Divider(); KeyValueRow("Radio", d.kind.label)
            Divider(); KeyValueRow("Device type", d.category ?: "Not stated")
            Divider(); KeyValueRow("Maker", d.vendor ?: "Unknown")
            d.txPowerDbm?.let { Divider(); KeyValueRow("Transmit power", "$it dBm", hint = "Stated by the device; used in the estimate") }
            Divider(); KeyValueRow("Last heard", Fmt.ago((now - d.seenMs).coerceAtLeast(0)))
        }
        CalibrateCard { controller.updateSettings { it.copy(pathLoss = it.pathLoss.copy(btRefDbm = kotlin.math.round(PathLoss.calibrateBt(d.rssi, d.txPowerDbm)))) } }
    }
}
