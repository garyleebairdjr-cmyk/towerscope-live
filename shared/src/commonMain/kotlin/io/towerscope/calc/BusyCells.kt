package io.towerscope.calc

import io.towerscope.data.HistoryRecord
import io.towerscope.data.SignalRecord
import io.towerscope.data.SpeedRecord
import io.towerscope.model.RadioType

enum class BusyLevel(val label: String) {
    /** Plenty of tests, or fewer tests that the radio readings back up. */
    LIKELY("Likely busy"),
    POSSIBLE("Possibly busy"),
    /** Radio readings only; interference looks the same. */
    HINT("A hint"),
}

/** A part of the day when one cell tends to be slower than it is the rest of the day. */
data class BusyCell(
    val cellKey: String,
    val radio: RadioType,
    val period: DayPeriod,
    val level: BusyLevel,
    /** Typical download then, and the rest of the day; null when only the radio readings say so. */
    val busyMbps: Double?,
    val usualMbps: Double?,
    val busySessions: Int,
    val usualSessions: Int,
    /** How much worse the signal quality (RSRQ) is then, at the same signal strength. */
    val rsrqDropDb: Double?,
) {
    val dropPercent: Int? get() = if (busyMbps != null && usualMbps != null && usualMbps > 0) kotlin.math.round((1 - busyMbps / usualMbps) * 100).toInt() else null
}

/**
 * Finds cells that tend to be busy at certain times, from the history on the phone.
 *
 * Each cell is compared only with itself: sectors and bands differ in capacity, so mixing them would blame the tower for
 * the phone having moved to a smaller one. Tests run back to back count once, and each side needs several days, so one
 * bad evening isn't a pattern.
 */
object BusyCells {
    private const val SESSION_MS = 30 * 60_000L
    private const val JOIN_MS = 5 * 60_000L
    private const val MIN_SESSIONS = 6
    private const val MIN_DAYS = 3
    private const val SURE_SESSIONS = 8
    private const val SURE_DAYS = 5
    private const val MIN_DROP = 0.4
    /** Weaker signal than this in the slow period would explain the slowness by itself. */
    private const val SIGNAL_SLACK_DB = 3.0
    /** Share of slow-versus-usual pairs that must go the same way. */
    private const val AGREEMENT = 0.85
    /** With few tests, chance alone reaches the figure above too often (about 1 cell in 25). */
    private const val AGREEMENT_FEW = 0.92
    private const val MIN_RADIO_DAYS = 4
    private const val MIN_RADIO_READINGS = 40
    private const val MIN_RSRQ_DROP = 2.0

    fun find(history: List<HistoryRecord>, currentDevice: String? = null): List<BusyCell> {
        fun usable(r: HistoryRecord) = r.cellKey != null && (currentDevice == null || r.device == null || r.device == currentDevice)
        val signals = history.filterIsInstance<SignalRecord>()
            .filter { usable(it) && (it.radio == RadioType.LTE || it.radio == RadioType.NR) }.groupBy { it.cellKey!! }
        val tests = history.filterIsInstance<SpeedRecord>()
            .filter { usable(it) && it.cellular && it.downMbps != null }.groupBy { it.cellKey!! }
        return (signals.keys + tests.keys).mapNotNull { key ->
            val s = signals[key].orEmpty().sortedBy { it.timestampMs }
            val radio = s.firstOrNull()?.radio ?: tests[key]?.firstNotNullOfOrNull { it.radio } ?: return@mapNotNull null
            if (radio != RadioType.LTE && radio != RadioType.NR) return@mapNotNull null
            val sessions = sessions(tests[key].orEmpty(), s)
            val drops = rsrqDrops(s)
            fromSpeed(key, radio, sessions, drops) ?: fromRadio(key, radio, sessions, drops)
        }.sortedWith(compareBy<BusyCell> { it.level.ordinal }.thenByDescending { it.dropPercent ?: 0 }.thenByDescending { it.rsrqDropDb ?: 0.0 })
    }

    private class Session(val period: DayPeriod, val day: Long, val mbps: Double, val dbm: Double)

    /** Tests within half an hour of each other, as one; those with no known signal can't be compared and are left out. */
    private fun sessions(tests: List<SpeedRecord>, signals: List<SignalRecord>): List<Session> {
        val known = tests.mapNotNull { t ->
            val dbm = t.signalDbm ?: nearest(signals, t.timestampMs)?.signalDbm ?: return@mapNotNull null
            t to dbm.toDouble()
        }.sortedBy { it.first.timestampMs }
        val groups = mutableListOf<MutableList<Pair<SpeedRecord, Double>>>()
        for (k in known) {
            val g = groups.lastOrNull()
            val first = g?.first()?.first
            if (first != null && k.first.timestampMs - first.timestampMs <= SESSION_MS && DayPeriod.of(first.localHour) == DayPeriod.of(k.first.localHour)) g += k
            else groups += mutableListOf(k)
        }
        return groups.map { g ->
            val t = g.first().first
            Session(DayPeriod.of(t.localHour), localDay(t), Insights.median(g.map { it.first.downMbps!! })!!, Insights.median(g.map { it.second })!!)
        }
    }

    private fun nearest(sorted: List<SignalRecord>, t: Long): SignalRecord? {
        var lo = 0
        var hi = sorted.size
        while (lo < hi) { val m = (lo + hi) ushr 1; if (sorted[m].timestampMs < t) lo = m + 1 else hi = m }
        return listOfNotNull(sorted.getOrNull(lo - 1), sorted.getOrNull(lo))
            .minByOrNull { kotlin.math.abs(it.timestampMs - t) }?.takeIf { kotlin.math.abs(it.timestampMs - t) <= JOIN_MS }
    }

    private fun fromSpeed(key: String, radio: RadioType, all: List<Session>, drops: Map<DayPeriod, Double>): BusyCell? =
        DayPeriod.entries.mapNotNull { p ->
            val (busy, usual) = all.partition { it.period == p }
            fun days(s: List<Session>) = s.map { it.day }.distinct().size
            if (busy.size < MIN_SESSIONS || usual.size < MIN_SESSIONS || days(busy) < MIN_DAYS || days(usual) < MIN_DAYS) return@mapNotNull null
            val b = Insights.median(busy.map { it.mbps })!!
            val u = Insights.median(usual.map { it.mbps })!!
            if (u <= 0 || 1 - b / u < MIN_DROP) return@mapNotNull null
            if (Insights.median(busy.map { it.dbm })!! < Insights.median(usual.map { it.dbm })!! - SIGNAL_SLACK_DB) return@mapNotNull null
            val plenty = minOf(busy.size, usual.size) >= SURE_SESSIONS && minOf(days(busy), days(usual)) >= SURE_DAYS
            if (lowerShare(busy.map { it.mbps }, usual.map { it.mbps }) < if (plenty) AGREEMENT else AGREEMENT_FEW) return@mapNotNull null
            val sure = plenty || drops[p] != null
            BusyCell(key, radio, p, if (sure) BusyLevel.LIKELY else BusyLevel.POSSIBLE, b, u, busy.size, usual.size, drops[p])
        }.maxByOrNull { it.dropPercent ?: 0 }

    private fun fromRadio(key: String, radio: RadioType, all: List<Session>, drops: Map<DayPeriod, Double>): BusyCell? {
        val (p, drop) = drops.maxByOrNull { it.value } ?: return null
        val (busy, usual) = all.partition { it.period == p }
        // Enough tests that show no slowdown outweigh the hint.
        if (busy.size >= MIN_SESSIONS && usual.size >= MIN_SESSIONS) return null
        return BusyCell(key, radio, p, BusyLevel.HINT, null, null, busy.size, usual.size, drop)
    }

    /**
     * RSRQ falls as a cell fills up, but also as the signal weakens, so each reading is measured against what is normal
     * for this cell at that strength. Days are then compared, not readings: readings a minute apart say the same thing.
     */
    private fun rsrqDrops(signals: List<SignalRecord>): Map<DayPeriod, Double> {
        val rs = signals.filter { it.rsrqDb != null }
        if (rs.size < MIN_RADIO_READINGS * 2) return emptyMap()
        fun bin(r: SignalRecord) = r.signalDbm.floorDiv(5)
        val normal = rs.groupBy { bin(it) }.mapValues { (_, v) -> Insights.median(v.map { it.rsrqDb!!.toDouble() })!! }
        class Day(val period: DayPeriod, val count: Int, val off: Double)
        val days = rs.groupBy { DayPeriod.of(it.localHour) to localDay(it) }.map { (k, v) ->
            Day(k.first, v.size, Insights.median(v.map { it.rsrqDb!! - normal.getValue(bin(it)) })!!)
        }
        return DayPeriod.entries.mapNotNull { p ->
            val (busy, usual) = days.partition { it.period == p }
            if (busy.size < MIN_RADIO_DAYS || usual.size < MIN_RADIO_DAYS) return@mapNotNull null
            if (busy.sumOf { it.count } < MIN_RADIO_READINGS || usual.sumOf { it.count } < MIN_RADIO_READINGS) return@mapNotNull null
            val drop = Insights.median(usual.map { it.off })!! - Insights.median(busy.map { it.off })!!
            if (drop < MIN_RSRQ_DROP || lowerShare(busy.map { it.off }, usual.map { it.off }) < AGREEMENT) null else p to drop
        }.toMap()
    }

    /** How often a value from [a] is below one from [b]; ties count half. */
    internal fun lowerShare(a: List<Double>, b: List<Double>): Double {
        var n = 0.0
        for (x in a) for (y in b) n += if (x < y) 1.0 else if (x == y) 0.5 else 0.0
        return n / (a.size.toDouble() * b.size)
    }

    /** Day number in the phone's time zone when the record was made, worked out from its local hour. */
    internal fun localDay(r: HistoryRecord): Long {
        val utcHour = r.timestampMs.floorDiv(3_600_000L).mod(24L).toInt()
        var off = r.localHour - utcHour
        if (off > 12) off -= 24
        if (off < -11) off += 24
        return (r.timestampMs + off * 3_600_000L).floorDiv(86_400_000L)
    }

    /** One plain sentence or two. */
    fun message(b: BusyCell): String {
        val drop = b.dropPercent
        return if (drop != null) "Downloads are about $drop% slower in the ${b.period.label}: ${Fmt.speed(b.busyMbps!!)} against ${Fmt.speed(b.usualMbps!!)} " +
            "the rest of the day, with similar signal." + if (b.rsrqDropDb != null) " The radio readings agree." else ""
        else "The signal is noisier in the ${b.period.label} (RSRQ ${b.rsrqDropDb!!.fmt(1)} dB lower at the same strength). A busy cell does that, but so does " +
            "interference. Speed tests at different times would tell them apart."
    }
}
