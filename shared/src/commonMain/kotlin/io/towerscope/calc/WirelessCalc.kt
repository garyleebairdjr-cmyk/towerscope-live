package io.towerscope.calc

import io.towerscope.data.UnitSystem
import io.towerscope.model.BtDevice
import io.towerscope.model.WifiNetwork
import io.towerscope.model.WifiSecurity
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

object WifiBands {
    fun band(mhz: Int): String = when (mhz) {
        in 2400..2500 -> "2.4 GHz"
        in 4900..5924 -> "5 GHz"
        in 5925..7125 -> "6 GHz"
        in 57000..71000 -> "60 GHz"
        else -> "$mhz MHz"
    }

    fun channel(mhz: Int): Int? = when (mhz) {
        2484 -> 14
        in 2412..2472 -> (mhz - 2407) / 5
        in 4900..5924 -> (mhz - 5000) / 5
        5935 -> 2 // the one 6 GHz channel off the 5950 grid
        in 5950..7125 -> (mhz - 5950) / 5
        in 58320..70200 -> (mhz - 56160) / 2160
        else -> null
    }?.takeIf { it > 0 }
}

object WifiSecurityParser {
    /** Reads Android's capability string, e.g. "[WPA2-PSK-CCMP][RSN-SAE-CCMP][ESS]". */
    fun parse(capabilities: String): WifiSecurity {
        val c = capabilities.uppercase()
        val sae = "SAE" in c
        val psk = "PSK" in c
        return when {
            "EAP" in c || "SUITE_B" in c -> WifiSecurity.ENTERPRISE
            sae && psk -> WifiSecurity.WPA2_WPA3
            sae -> WifiSecurity.WPA3
            psk && ("RSN" in c || "WPA2" in c) -> WifiSecurity.WPA2
            psk || "[WPA" in c -> WifiSecurity.WPA
            "OWE" in c -> WifiSecurity.OWE
            "WEP" in c -> WifiSecurity.WEP
            "RSN" in c -> WifiSecurity.UNKNOWN
            else -> WifiSecurity.OPEN
        }
    }
}

object WirelessSignal {
    fun grade(rssi: Double): Grade = when {
        rssi >= -50 -> Grade.EXCELLENT
        rssi >= -60 -> Grade.GOOD
        rssi >= -70 -> Grade.FAIR
        rssi >= -80 -> Grade.POOR
        else -> Grade.BAD
    }

    /** 0..4, for the five-bar indicator. */
    fun bars(rssi: Double): Int = when {
        rssi >= -50 -> 4
        rssi >= -60 -> 3
        rssi >= -70 -> 2
        rssi >= -80 -> 1
        else -> 0
    }
}

/** User-adjustable inputs to the distance estimate. */
data class PathLossSettings(
    /** Path-loss exponent: 2 is open air, 3 is a typical home, 4 or more is many walls. */
    val exponent: Double = 3.0,
    /** RSSI one metre from a 2.4 GHz access point. */
    val wifiRefDbm: Double = -40.0,
    /** RSSI one metre from a Bluetooth device transmitting at 0 dBm. */
    val btRefDbm: Double = -59.0,
)

/** Log-distance path loss: RSSI = ref − 10·n·log10(d). Rough indoors; walls and bodies shift it easily. */
object PathLoss {
    private const val REF_MHZ = 2437.0
    private const val MAX_M = 500.0

    fun distanceM(rssi: Double, refDbm: Double, exponent: Double): Double =
        10.0.pow((refDbm - rssi) / (10 * exponent)).coerceIn(0.1, MAX_M)

    /** Higher bands lose more over the first metre, so shift the 2.4 GHz reference. */
    fun wifiRef(s: PathLossSettings, mhz: Int): Double = s.wifiRefDbm - 20 * log10(mhz.coerceAtLeast(2400) / REF_MHZ)

    fun btRef(s: PathLossSettings, txPowerDbm: Int?): Double = s.btRefDbm + (txPowerDbm?.coerceIn(-20, 10) ?: 0)

    fun wifi(n: WifiNetwork, s: PathLossSettings) = distanceM(n.rssi.toDouble(), wifiRef(s, n.frequencyMhz), s.exponent)
    fun wifi(rssi: Int, mhz: Int, s: PathLossSettings) = distanceM(rssi.toDouble(), wifiRef(s, mhz), s.exponent)
    fun bt(d: BtDevice, s: PathLossSettings) = distanceM(d.rssi, btRef(s, d.txPowerDbm), s.exponent)

    /** The setting that makes a reading taken one metre from this access point come out as one metre. */
    fun calibrateWifi(rssi: Double, mhz: Int): Double = rssi + 20 * log10(mhz.coerceAtLeast(2400) / REF_MHZ)
    fun calibrateBt(rssi: Double, txPowerDbm: Int?): Double = rssi - (txPowerDbm?.coerceIn(-20, 10) ?: 0)
}

object ShortRange {
    /** Room-scale distances: one decimal under 10 m / 10 ft, whole numbers above. */
    fun format(m: Double, units: UnitSystem): String = when (units) {
        UnitSystem.METRIC -> if (m < 10) "${m.fmt(1)} m" else Fmt.distance(m, units)
        UnitSystem.IMPERIAL -> {
            val ft = m * 3.28084
            if (ft < 10) "${ft.fmt(1)} ft" else Fmt.distance(m, units)
        }
    }
}

/**
 * Android lets a foreground app start four Wi-Fi scans per two minutes. Tracks our own starts so the app
 * never asks when it would be refused, and can say when the next one is possible.
 */
class ScanThrottle(private val max: Int = 4, private val windowMs: Long = 120_000) {
    private val starts = ArrayDeque<Long>()
    private var blockedUntil = 0L

    private fun prune(now: Long) {
        // A clock that moved backwards would otherwise block scanning for a long time.
        while (starts.isNotEmpty() && (now - starts.first() >= windowMs || starts.first() > now)) starts.removeFirst()
    }

    fun record(now: Long) { prune(now); starts.addLast(now) }

    /** The system said no even though our count allowed it (e.g. a restart lost our count). */
    fun refused(now: Long) { blockedUntil = now + windowMs / max }

    fun remaining(now: Long): Int { prune(now); return (max - starts.size).coerceAtLeast(0) }

    /** Epoch ms when a scan may start, or 0 when one may start now. */
    fun nextAllowed(now: Long): Long {
        prune(now)
        val byCount = if (starts.size < max) 0L else starts[starts.size - max] + windowMs
        return maxOf(byCount, if (blockedUntil <= now || blockedUntil > now + windowMs) 0L else blockedUntil)
    }

    fun encode(): String = starts.joinToString(",")
    fun restore(s: String?) {
        starts.clear()
        s?.split(',')?.mapNotNull { it.toLongOrNull() }?.sorted()?.takeLast(max)?.let { starts.addAll(it) }
    }
}

data class SweepSample(val headingDeg: Double, val rssi: Double)

data class SweepResult(
    /** Strongest heading, degrees clockwise from north. */
    val headingDeg: Double,
    /** Difference between the strongest and weakest directions, dB. */
    val spreadDb: Double,
    val confidence: Confidence,
)

/** Finds the direction the signal was strongest while the person turned in a circle. */
object SweepAnalyzer {
    const val BINS = 24
    private const val WIDTH = 360.0 / BINS

    fun bin(heading: Double): Int = ((((heading % 360) + 360) % 360) / WIDTH).toInt().coerceIn(0, BINS - 1)

    /** Mean RSSI per heading slice; null where nothing was heard. */
    fun bins(samples: List<SweepSample>): List<Double?> {
        val sum = DoubleArray(BINS)
        val n = IntArray(BINS)
        samples.forEach { val b = bin(it.headingDeg); sum[b] += it.rssi; n[b]++ }
        return List(BINS) { if (n[it] == 0) null else sum[it] / n[it] }
    }

    fun coverage(samples: List<SweepSample>): Double = bins(samples).count { it != null } / BINS.toDouble()

    /**
     * Fits one cosine lobe (signal = a + b·cos h + c·sin h) to the samples. The person's body shades the
     * phone from behind, which gives roughly that shape, and a fit rides out noise better than the single
     * loudest reading. Null when the readings don't go far enough round to say.
     */
    fun analyze(samples: List<SweepSample>): SweepResult? {
        // One point per slice, so lingering in one direction doesn't count for more.
        val pts = bins(samples).mapIndexedNotNull { i, v ->
            if (v == null) null else {
                val inBin = samples.filter { bin(it.headingDeg) == i }
                meanHeading(inBin.map { it.headingDeg }) to v
            }
        }
        if (pts.size < 3 || largestGap(pts.map { it.first }) > 150) return null
        // Least squares on [1, cos, sin].
        val m = Array(3) { DoubleArray(4) }
        for ((h, v) in pts) {
            val r = h * PI / 180
            val row = doubleArrayOf(1.0, cos(r), sin(r))
            for (i in 0..2) {
                for (j in 0..2) m[i][j] += row[i] * row[j]
                m[i][3] += row[i] * v
            }
        }
        val x = solve(m) ?: return null
        val heading = (atan2(x[2], x[1]) * 180 / PI + 360) % 360
        val amp = kotlin.math.sqrt(x[1] * x[1] + x[2] * x[2])
        val residual = kotlin.math.sqrt(
            pts.sumOf { (h, v) -> val r = h * PI / 180; (v - x[0] - x[1] * cos(r) - x[2] * sin(r)).let { it * it } } / pts.size,
        )
        val confidence = when {
            amp < 2.0 || amp < residual * 0.7 -> Confidence.LOW
            amp >= 4.0 && amp >= residual * 1.5 && pts.size >= 8 -> Confidence.HIGH
            else -> Confidence.MEDIUM
        }
        return SweepResult(heading, 2 * amp, confidence)
    }

    fun meanHeading(h: List<Double>): Double {
        val s = h.sumOf { sin(it * PI / 180) }
        val c = h.sumOf { cos(it * PI / 180) }
        return (atan2(s, c) * 180 / PI + 360) % 360
    }

    private fun largestGap(h: List<Double>): Double {
        val s = h.sorted()
        return s.indices.maxOf { i -> if (i == s.lastIndex) s.first() + 360 - s.last() else s[i + 1] - s[i] }
    }

    private fun solve(m: Array<DoubleArray>): DoubleArray? {
        for (c in 0..2) {
            val p = (c..2).maxBy { kotlin.math.abs(m[it][c]) }
            if (kotlin.math.abs(m[p][c]) < 1e-9) return null
            val t = m[c]; m[c] = m[p]; m[p] = t
            for (r in 0..2) if (r != c) {
                val f = m[r][c] / m[c][c]
                for (k in c..3) m[r][k] -= f * m[c][k]
            }
        }
        return DoubleArray(3) { m[it][3] / m[it][it] }
    }
}

enum class Trend(val label: String) { HOTTER("Hotter"), COLDER("Colder"), STEADY("Steady") }

/** Compares a quick average of the signal with a slow one to say whether the person is getting closer. */
class HotCold {
    private var fast: Double? = null
    private var slow: Double? = null
    val level: Double? get() = fast
    fun add(rssi: Double): Trend {
        fast = fast?.let { it * 0.6 + rssi * 0.4 } ?: rssi
        slow = slow?.let { it * 0.9 + rssi * 0.1 } ?: rssi
        val d = fast!! - slow!!
        return when { d > 2 -> Trend.HOTTER; d < -2 -> Trend.COLDER; else -> Trend.STEADY }
    }
}

/** Contents of a Wi-Fi QR code: WIFI:S:name;T:WPA;P:password;H:true;; */
data class WifiQr(val ssid: String, val password: String, val type: String, val hidden: Boolean) {
    /** Keeps the password out of anything that prints this. */
    override fun toString() = "WifiQr"

    fun encode(): String = buildString {
        append("WIFI:T:").append(type.ifBlank { "nopass" }).append(";S:").append(esc(ssid)).append(';')
        if (password.isNotEmpty()) append("P:").append(esc(password)).append(';')
        if (hidden) append("H:true;")
        append(';')
    }

    companion object {
        private fun esc(s: String) = s.map { if (it in "\\;,:\"") "\\$it" else "$it" }.joinToString("")

        fun parse(text: String): WifiQr? {
            val t = text.trim()
            if (!t.startsWith("WIFI:", ignoreCase = true)) return null
            val fields = mutableMapOf<String, String>()
            val cur = StringBuilder()
            var key: String? = null
            var i = 5
            while (i < t.length) {
                val c = t[i]
                when {
                    c == '\\' && i + 1 < t.length -> { cur.append(t[++i]) }
                    c == ':' && key == null -> { key = cur.toString().uppercase(); cur.clear() }
                    c == ';' -> { key?.let { if (it !in fields) fields[it] = cur.toString() }; key = null; cur.clear() }
                    else -> cur.append(c)
                }
                i++
            }
            key?.let { if (it !in fields) fields[it] = cur.toString() }
            val ssid = unquote(fields["S"] ?: return null)
            if (ssid.isEmpty()) return null
            val pass = unquote(fields["P"].orEmpty())
            val type = fields["T"]?.takeIf { it.isNotBlank() } ?: if (pass.isEmpty()) "nopass" else "WPA"
            return WifiQr(ssid, pass, if (type.equals("nopass", true)) "nopass" else type.uppercase(), fields["H"].equals("true", true))
        }

        private fun unquote(s: String) = if (s.length >= 2 && s.first() == '"' && s.last() == '"') s.substring(1, s.length - 1) else s
    }
}
