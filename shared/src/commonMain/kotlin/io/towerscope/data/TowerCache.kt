package io.towerscope.data

import io.towerscope.calc.Geo
import io.towerscope.model.DatabaseTower
import io.towerscope.model.TowerLocation
import io.towerscope.model.TowerLookup

/** A small private text file. */
interface TextFile {
    fun read(): String?
    fun write(text: String)
    fun delete()
}

/** Towers found around one point. */
data class CachedArea(val lat: Double, val lon: Double, val fetchedMs: Long, val towers: List<DatabaseTower>)

/**
 * Answers from the tower database, so the same question isn't asked twice. Cells can be saved between runs
 * (see [encode]); areas are kept in memory only, because their centres are places the person has been.
 */
class TowerCache {
    private class Entry(val location: TowerLocation?, val fetchedMs: Long)

    private val cells = LinkedHashMap<String, Entry>()
    private val areas = ArrayDeque<CachedArea>()

    val cellCount: Int get() = cells.size

    /** Null when not known, or known too long ago. */
    fun cell(key: String, nowMs: Long): TowerLookup? {
        val e = cells[key] ?: return null
        // A clock set back must not keep an entry forever.
        if (nowMs - e.fetchedMs !in -DAY_MS..(if (e.location != null) FOUND_MS else MISSING_MS)) return null
        return e.location?.let { TowerLookup.Found(it) } ?: TowerLookup.NotFound
    }

    /** Remembers a definite answer; a failed lookup isn't one. Returns true when something was stored. */
    fun put(key: String, result: TowerLookup, nowMs: Long): Boolean {
        val loc = when (result) {
            is TowerLookup.Found -> result.location
            TowerLookup.NotFound -> null
            else -> return false
        }
        cells.remove(key) // re-insert, so the newest answers are last
        cells[key] = Entry(loc, nowMs)
        while (cells.size > MAX_CELLS) cells.remove(cells.keys.first())
        return true
    }

    fun forget(key: String) { cells.remove(key) }

    /** The nearest area searched within [withinM] of here. */
    fun area(lat: Double, lon: Double, withinM: Double, nowMs: Long): CachedArea? = areas
        .filter { nowMs - it.fetchedMs in -DAY_MS..AREA_MS }
        .map { it to Geo.distanceM(it.lat, it.lon, lat, lon) }
        .filter { it.second <= withinM }
        .minByOrNull { it.second }?.first

    /** Remembers an area search, and each tower in it as an answer of its own. */
    fun putArea(lat: Double, lon: Double, towers: List<DatabaseTower>, nowMs: Long) {
        areas.removeAll { Geo.distanceM(it.lat, it.lon, lat, lon) < 50 }
        areas.addLast(CachedArea(lat, lon, nowMs, towers))
        while (areas.size > MAX_AREAS) areas.removeFirst()
        towers.forEach { if (it.identity.isLookupable) put(it.identity.key, TowerLookup.Found(it.location), nowMs) }
    }

    fun clear() { cells.clear(); areas.clear() }

    /** Times are kept to the day: enough to expire entries, without noting when the person was near a tower. */
    fun encode(): String = cells.entries.joinToString("\n") { (k, e) ->
        val l = e.location
        listOf(
            k, e.fetchedMs / DAY_MS * DAY_MS, l?.lat ?: "", l?.lon ?: "", l?.rangeM ?: "", l?.samples ?: "",
            l?.updatedEpochSec ?: "", l?.source?.replace('\t', ' ')?.replace('\n', ' ') ?: "",
        ).joinToString("\t")
    }

    /** Adds saved entries that are still good, keeping anything learned meanwhile. */
    fun load(text: String, nowMs: Long) {
        val newer = LinkedHashMap(cells)
        cells.clear()
        text.lineSequence().filter { it.isNotBlank() }.forEach { line ->
            runCatching {
                val p = line.split('\t')
                val lat = p[2].toDoubleOrNull()
                val lon = p[3].toDoubleOrNull()
                // Half a position is a damaged line, not a "not found".
                require((lat == null) == (lon == null) && (lat != null || p[2].isEmpty() && p[3].isEmpty()))
                val loc = if (lat == null || lon == null) null
                else TowerLocation(lat, lon, p[4].toDoubleOrNull(), p[5].toIntOrNull(), p[7].ifEmpty { "OpenCelliD" }, p[6].toLongOrNull())
                cells[p[0]] = Entry(loc, p[1].toLong())
            }
        }
        cells.keys.filter { cell(it, nowMs) == null }.forEach { cells.remove(it) }
        newer.forEach { (k, e) -> cells.remove(k); cells[k] = e }
        while (cells.size > MAX_CELLS) cells.remove(cells.keys.first())
    }

    companion object {
        const val DAY_MS = 24L * 3600 * 1000
        /** Towers rarely move, but their positions improve as more people report them. */
        const val FOUND_MS = 30 * DAY_MS
        /** A missing tower may be added any day. */
        const val MISSING_MS = 3 * DAY_MS
        const val AREA_MS = 7 * DAY_MS
        const val MAX_CELLS = 2_000
        const val MAX_AREAS = 40
    }
}

/** How long to wait before repeating a search that failed: 1 minute, doubling up to 16. */
class RetryBackoff {
    private var failures = 0
    private var nextMs = 0L
    fun failed(nowMs: Long) { nextMs = nowMs + (60_000L shl failures.coerceAtMost(4)); failures++ }
    fun reset() { failures = 0; nextMs = 0 }
    fun ready(nowMs: Long): Boolean = nowMs >= nextMs
    val failing: Boolean get() = failures > 0
}
