package io.towerscope.data

import io.towerscope.calc.Geo
import io.towerscope.model.RadioType

/**
 * Long-term history of signal readings and speed tests, kept only on the phone so the app can learn
 * where and when the connection is good. Each record carries the exact GPS position (when known), the
 * local hour, and the cell in use.
 */
sealed interface HistoryRecord {
    val timestampMs: Long
    /** Local hour of day (0–23) when recorded, so time-of-day patterns survive time-zone changes. */
    val localHour: Int
    val lat: Double?
    val lon: Double?
    /** Cell key (radio:mcc:mnc:area:cellId), or null when not on cellular / unknown. */
    val cellKey: String?
    /** Phone that took the reading (e.g. "samsung SM-A165M"). Radios differ, so trends compare like with like. */
    val device: String?
}

/** How much location to keep with each reading. */
enum class HistoryLocation(val label: String, val description: String) {
    EXACT("Exact", "GPS position as measured. Best for finding good spots, but it's a record of where you've been."),
    APPROXIMATE("Approximate", "Rounded to about 100 m. Enough to tell home from work, not which room."),
    NONE("None", "No location. Still learns which towers and times of day work best for you.");

    fun apply(lat: Double?, lon: Double?): Pair<Double?, Double?> = when (this) {
        EXACT -> lat to lon
        APPROXIMATE -> lat?.let { roundTo(it) } to lon?.let { roundTo(it) }
        NONE -> null to null
    }

    private fun roundTo(v: Double) = kotlin.math.round(v * 1000) / 1000 // 0.001° ≈ 110 m
}

data class SignalRecord(
    override val timestampMs: Long,
    override val localHour: Int,
    override val lat: Double?,
    override val lon: Double?,
    override val cellKey: String?,
    val radio: RadioType,
    /** RSRP for LTE/NR, RSCP for 3G, dBm otherwise. */
    val signalDbm: Int,
    val sinrDb: Double?,
    val rsrqDb: Int?,
    override val device: String? = null,
    /** Raw timing advance (LTE steps of about 78 m). Kept only with exact location, because it says how far away the tower is. */
    val timingAdvance: Int? = null,
    val timingAdvanceMicros: Int? = null,
    val channel: Int? = null,
    /** GPS accuracy of the position. Kept only with exact location. */
    val accuracyM: Int? = null,
) : HistoryRecord

data class SpeedRecord(
    override val timestampMs: Long,
    override val localHour: Int,
    override val lat: Double?,
    override val lon: Double?,
    override val cellKey: String?,
    val downMbps: Double?,
    val upMbps: Double?,
    val pingMs: Double?,
    /** False when the test ran over Wi-Fi or another non-cellular link. */
    val cellular: Boolean,
    override val device: String? = null,
    /** Signal when a cellular test finished, so good signal with slow speed can be told apart. */
    val radio: RadioType? = null,
    val signalDbm: Int? = null,
    val sinrDb: Double? = null,
    val rsrqDb: Int? = null,
    val accuracyM: Int? = null,
) : HistoryRecord

/** The phone had no usable cellular service here. */
data class NoServiceRecord(
    override val timestampMs: Long,
    override val localHour: Int,
    override val lat: Double?,
    override val lon: Double?,
    override val device: String? = null,
    val accuracyM: Int? = null,
) : HistoryRecord {
    override val cellKey: String? get() = null
}

/** Line-based storage the platform provides (a private file on Android). */
interface HistoryFile {
    fun readAll(): String?
    fun append(text: String)
    fun replace(text: String)
    fun clear()

    /** Whether the history goes into the phone's cloud backup (and so survives reinstalling or a new phone). */
    val backupSupported: Boolean get() = false
    val backedUp: Boolean get() = false
    fun setBackedUp(on: Boolean) {}
}

/** The same record with its position reduced to [level]. */
fun HistoryRecord.withLocation(level: HistoryLocation): HistoryRecord {
    val (la, lo) = level.apply(lat, lon)
    val exact = level == HistoryLocation.EXACT
    return when (this) {
        is SignalRecord -> copy(
            lat = la, lon = lo,
            timingAdvance = timingAdvance.takeIf { exact }, timingAdvanceMicros = timingAdvanceMicros.takeIf { exact },
            accuracyM = accuracyM.takeIf { exact },
        )
        is SpeedRecord -> copy(lat = la, lon = lo, accuracyM = accuracyM.takeIf { exact })
        is NoServiceRecord -> copy(lat = la, lon = lo, accuracyM = accuracyM.takeIf { exact })
    }
}

/**
 * Encodes records as tab-separated lines; tolerant of bad or future-format lines. New fields only ever go on the
 * end, so older lines still read and an older version of the app can read newer ones.
 */
object HistoryCodec {
    fun encode(r: HistoryRecord): String = when (r) {
        is SignalRecord -> listOf(
            "S", r.timestampMs, r.localHour, r.lat.c(), r.lon.c(), r.cellKey ?: "", r.radio.name,
            r.signalDbm, r.sinrDb?.toString() ?: "", r.rsrqDb?.toString() ?: "", clean(r.device),
            r.timingAdvance.s(), r.timingAdvanceMicros.s(), r.channel.s(), r.accuracyM.s(),
        ).joinToString("\t")
        is SpeedRecord -> listOf(
            "T", r.timestampMs, r.localHour, r.lat.c(), r.lon.c(), r.cellKey ?: "",
            r.downMbps?.toString() ?: "", r.upMbps?.toString() ?: "", r.pingMs?.toString() ?: "", if (r.cellular) "1" else "0",
            clean(r.device), r.radio?.name ?: "", r.signalDbm.s(), r.sinrDb?.toString() ?: "", r.rsrqDb.s(), r.accuracyM.s(),
        ).joinToString("\t")
        is NoServiceRecord -> listOf(
            "N", r.timestampMs, r.localHour, r.lat.c(), r.lon.c(), "", "", "", "", "", clean(r.device), r.accuracyM.s(),
        ).joinToString("\t")
    }

    fun decode(line: String): HistoryRecord? = runCatching {
        val p = line.split('\t')
        val t = p[1].toLong()
        val hour = p[2].toInt().coerceIn(0, 23)
        val lat = p[3].toDoubleOrNull()
        val lon = p[4].toDoubleOrNull()
        val cell = p[5].ifEmpty { null }
        val device = p.getOrNull(10)?.ifEmpty { null }
        fun int(i: Int) = p.getOrNull(i)?.toIntOrNull()
        when (p[0]) {
            "S" -> SignalRecord(
                t, hour, lat, lon, cell, RadioType.valueOf(p[6]), p[7].toInt(), p[8].toDoubleOrNull(), p[9].toIntOrNull(), device,
                int(11), int(12), int(13), int(14),
            )
            "T" -> SpeedRecord(
                t, hour, lat, lon, cell, p[6].toDoubleOrNull(), p[7].toDoubleOrNull(), p[8].toDoubleOrNull(), p[9] == "1", device,
                p.getOrNull(11)?.let { n -> RadioType.entries.firstOrNull { it.name == n } }, int(12), p.getOrNull(13)?.toDoubleOrNull(), int(14), int(15),
            )
            "N" -> NoServiceRecord(t, hour, lat, lon, device, int(11))
            else -> null
        }
    }.getOrNull()

    private fun Int?.s(): String = this?.toString() ?: ""

    private fun clean(s: String?) = s?.replace('\t', ' ')?.replace('\n', ' ')?.trim()?.take(60) ?: ""

    private fun Double?.c(): String = this?.let { ((it * 1e6).toLong() / 1e6).toString() } ?: ""
}

/** Loads, appends and prunes history. Holds everything in memory; the file is the durable copy. */
class HistoryStore(private val file: HistoryFile) {
    fun load(nowMs: Long): List<HistoryRecord> {
        val all = file.readAll()?.lineSequence()?.mapNotNull { if (it.isBlank()) null else HistoryCodec.decode(it) }?.toList().orEmpty()
        val kept = prune(all, nowMs)
        // Rewrite when pruning dropped anything, so the file doesn't grow without bound.
        if (kept.size != all.size) file.replace(kept.joinToString("\n", postfix = "\n") { HistoryCodec.encode(it) })
        return kept
    }

    fun append(r: HistoryRecord) = file.append(HistoryCodec.encode(r) + "\n")

    fun rewrite(all: List<HistoryRecord>) = file.replace(all.joinToString("\n", postfix = "\n") { HistoryCodec.encode(it) })

    fun clear() = file.clear()

    companion object {
        const val MAX_AGE_MS = 90L * 24 * 3600 * 1000
        const val MAX_RECORDS = 60_000

        fun prune(all: List<HistoryRecord>, nowMs: Long): List<HistoryRecord> =
            all.filter { nowMs - it.timestampMs <= MAX_AGE_MS }.takeLast(MAX_RECORDS)
    }
}

/**
 * Decides when a signal reading is worth keeping: about once a minute, or sooner when the phone moves
 * to another cell or about 50 m away. Keeps the history useful without filling the phone.
 */
class SignalSampler(
    private val minIntervalMs: Long = 60_000,
    private val minMoveM: Double = 50.0,
    private val minIntervalOnChangeMs: Long = 10_000,
) {
    private var last: SignalRecord? = null

    fun shouldRecord(r: SignalRecord): Boolean {
        val prev = last
        val record = when {
            prev == null -> true
            r.timestampMs - prev.timestampMs >= minIntervalMs -> true
            r.timestampMs - prev.timestampMs < minIntervalOnChangeMs -> false
            r.cellKey != prev.cellKey -> true
            moved(prev, r) -> true
            else -> false
        }
        if (record) last = r
        return record
    }

    private fun moved(a: SignalRecord, b: SignalRecord): Boolean {
        if (a.lat == null || a.lon == null || b.lat == null || b.lon == null) return false
        return Geo.distanceM(a.lat, a.lon, b.lat, b.lon) >= minMoveM
    }
}

/**
 * Decides when to note that there is no service. One odd report isn't enough: the phone has to say so twice in a row,
 * at least 15 s apart. After that it is noted about once a minute, or sooner after moving about 50 m.
 */
class NoServiceWatch {
    private var since: Long? = null
    private var lastSeen = 0L
    private var lastNoted: Long? = null
    private var lastLat: Double? = null
    private var lastLon: Double? = null

    fun shouldRecord(outOfService: Boolean, nowMs: Long, lat: Double?, lon: Double?): Boolean {
        if (!outOfService) { since = null; return false }
        val start = since
        // After a gap in the reports, start again instead of assuming nothing changed in between.
        if (start == null || nowMs - lastSeen > 90_000 || nowMs < lastSeen) {
            since = nowMs; lastSeen = nowMs
            return false
        }
        lastSeen = nowMs
        if (nowMs - start < 15_000) return false
        val noted = lastNoted
        val due = noted == null || nowMs < noted || nowMs - noted >= 60_000 ||
            nowMs - noted >= 10_000 && moved(lat, lon)
        if (due) { lastNoted = nowMs; lastLat = lat; lastLon = lon }
        return due
    }

    private fun moved(lat: Double?, lon: Double?): Boolean {
        val a = lastLat ?: return false
        val b = lastLon ?: return false
        return lat != null && lon != null && Geo.distanceM(a, b, lat, lon) >= 50
    }
}

/** Fallback storage in the key-value store, capped, for platforms without a file implementation. */
class KeyValueHistoryFile(private val store: io.towerscope.platform.KeyValueStore) : HistoryFile {
    override fun readAll(): String? = store.getString(KEY)
    override fun append(text: String) {
        val all = readAll().orEmpty() + text
        // Over the cap, drop the oldest lines (cut at a line break so no record is left half-written).
        replace(if (all.length <= MAX_CHARS) all else all.takeLast(MAX_CHARS).substringAfter('\n', ""))
    }
    override fun replace(text: String) = store.putString(KEY, text.ifEmpty { null })
    override fun clear() = store.putString(KEY, null)

    private companion object {
        const val KEY = "history_v1"
        const val MAX_CHARS = 400_000
    }
}

/** History as a CSV spreadsheet, for the person to share or save (open-source edition, on request only). */
object HistoryCsv {
    const val HEADER = "time_utc,local_hour,kind,latitude,longitude,cell,radio,signal_dbm,sinr_db,rsrq_db," +
        "download_mbps,upload_mbps,ping_ms,cellular,phone," +
        "timing_advance,timing_advance_us,channel,gps_accuracy_m"

    fun encode(records: List<HistoryRecord>): String = buildString {
        append(HEADER).append('\n')
        records.forEach { r ->
            val common = listOf(utcIso(r.timestampMs), r.localHour.toString())
            val rest = when (r) {
                is SignalRecord -> listOf(
                    "signal", r.lat.s(), r.lon.s(), r.cellKey.orEmpty(), r.radio.name, r.signalDbm.toString(),
                    r.sinrDb.s(), r.rsrqDb.s(), "", "", "", "", r.device.orEmpty(),
                    r.timingAdvance.s(), r.timingAdvanceMicros.s(), r.channel.s(), r.accuracyM.s(),
                )
                is SpeedRecord -> listOf(
                    "speed_test", r.lat.s(), r.lon.s(), r.cellKey.orEmpty(), r.radio?.name.orEmpty(), r.signalDbm.s(), r.sinrDb.s(), r.rsrqDb.s(),
                    r.downMbps.s(), r.upMbps.s(), r.pingMs.s(), if (r.cellular) "yes" else "no", r.device.orEmpty(),
                    "", "", "", r.accuracyM.s(),
                )
                is NoServiceRecord -> listOf(
                    "no_service", r.lat.s(), r.lon.s(), "", "", "", "", "", "", "", "", "", r.device.orEmpty(),
                    "", "", "", r.accuracyM.s(),
                )
            }
            (common + rest).joinTo(this, ",") { quote(it) }
            append('\n')
        }
    }

    private fun Number?.s(): String = this?.toString().orEmpty()

    private fun quote(v: String): String =
        if (v.any { it == ',' || it == '"' || it == '\n' }) "\"" + v.replace("\"", "\"\"") + "\"" else v

    /** "2026-11-27T20:15:03Z", without a date library. */
    fun utcIso(epochMs: Long): String {
        val secs = epochMs.floorDiv(1000)
        val days = secs.floorDiv(86_400)
        val sod = secs - days * 86_400
        // Civil date from days since 1970-01-01 (Howard Hinnant's algorithm).
        val z = days + 719_468
        val era = z.floorDiv(146_097)
        val doe = z - era * 146_097
        val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = doy - (153 * mp + 2) / 5 + 1
        val m = if (mp < 10) mp + 3 else mp - 9
        val y = yoe + era * 400 + if (m <= 2) 1 else 0
        fun p2(n: Long) = n.toString().padStart(2, '0')
        return "$y-${p2(m)}-${p2(d)}T${p2(sod / 3600)}:${p2(sod % 3600 / 60)}:${p2(sod % 60)}Z"
    }
}
