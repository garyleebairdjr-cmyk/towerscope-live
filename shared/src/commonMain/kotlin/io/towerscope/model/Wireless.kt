package io.towerscope.model

/** One Wi-Fi access point from a scan. Kept in memory only while it is on screen. */
data class WifiNetwork(
    /** Blank for hidden networks. */
    val ssid: String,
    val bssid: String,
    val rssi: Int,
    val frequencyMhz: Int,
    val channelWidthMhz: Int?,
    val security: WifiSecurity,
    val vendor: String?,
    /** When the radio last heard it (epoch ms). */
    val seenMs: Long,
) {
    val hidden: Boolean get() = ssid.isBlank()
    val title: String get() = if (hidden) "Hidden network" else ssid
}

enum class WifiSecurity(val label: String) {
    OPEN("Open"), OWE("Enhanced Open"), WEP("WEP"), WPA("WPA"), WPA2("WPA2"), WPA2_WPA3("WPA2/WPA3"),
    WPA3("WPA3"), ENTERPRISE("Enterprise"), UNKNOWN("Unknown"),
}

/** The network the phone is joined to. Its RSSI isn't limited by scan throttling. */
data class WifiConnection(val ssid: String?, val bssid: String, val rssi: Int, val frequencyMhz: Int, val linkMbps: Int?)

enum class BtKind(val label: String) { CLASSIC("Classic"), LE("BLE"), DUAL("Classic + BLE") }

/** One received Bluetooth advertisement or inquiry response. */
data class BtSighting(
    val name: String?,
    val address: String,
    val rssi: Int,
    val kind: BtKind,
    /** e.g. "Headphones" or "Phone", when the device says. */
    val category: String?,
    val vendor: String?,
    /** Advertised transmit power, when the device includes it. */
    val txPowerDbm: Int?,
    val seenMs: Long,
)

data class BtDevice(
    val name: String?,
    val address: String,
    /** Smoothed over recent sightings. */
    val rssi: Double,
    val kind: BtKind,
    val category: String?,
    val vendor: String?,
    val txPowerDbm: Int?,
    val seenMs: Long,
) {
    val title: String get() = name?.takeIf { it.isNotBlank() } ?: "Unnamed device"

    fun merge(s: BtSighting) = copy(
        name = s.name?.takeIf { it.isNotBlank() } ?: name,
        rssi = if (s.seenMs - seenMs > 15_000) s.rssi.toDouble() else rssi * 0.7 + s.rssi * 0.3,
        // Heard both ways means it is a dual-mode device.
        kind = if (kind == s.kind) kind else BtKind.DUAL,
        category = s.category ?: category,
        vendor = s.vendor ?: vendor,
        txPowerDbm = s.txPowerDbm ?: txPowerDbm,
        seenMs = s.seenMs,
    )

    companion object {
        fun of(s: BtSighting) = BtDevice(s.name, s.address, s.rssi.toDouble(), s.kind, s.category, s.vendor, s.txPowerDbm, s.seenMs)
    }
}

/** What Find mode is pointing at. */
data class FindTarget(val isWifi: Boolean, val id: String, val title: String)

/** A name heard over the air, without control or text-direction characters. Null when nothing is left to show. */
fun radioName(raw: String?): String? = raw
    ?.filterNot { it.isISOControl() || it.category == CharCategory.FORMAT && it != '\u200D' }
    ?.trim()?.takeIf { it.isNotEmpty() }
