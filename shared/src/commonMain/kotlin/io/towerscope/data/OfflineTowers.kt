package io.towerscope.data

import io.towerscope.calc.Geo
import io.towerscope.model.CellIdentity
import io.towerscope.model.DatabaseTower
import io.towerscope.model.RadioType
import io.towerscope.model.TowerLocation
import kotlin.math.floor

/** A read-only file that ships with the app. */
interface PackFile {
    fun read(offset: Int, length: Int): ByteArray
    /** Undoes zlib compression; [size] is the length of the result. */
    fun inflate(data: ByteArray, size: Int): ByteArray
}

/**
 * Tower positions that come with the app, packed by scripts/build_towers.py (which describes the layout) from
 * OpenCelliD, CC BY-SA 4.0. Split into half-degree tiles, so only the area around the phone is ever read.
 */
class OfflineTowers private constructor(private val file: PackFile, private val nets: List<Net>, private val tiles: Map<Pair<Int, Int>, Tile>, private val bodyAt: Int, val newestDay: Int) {
    internal class Net(val radio: RadioType, val mcc: Int, val mnc: Int)
    private class Tile(val offset: Int, val length: Int, val size: Int)

    /** The towers around one place. */
    class Area internal constructor(val row: Int, val column: Int, private val pages: List<Page>, private val nets: List<Net>) {
        /** The pack has towers here, so a missing one is really missing from it. */
        val covered: Boolean get() = pages.isNotEmpty()

        /**
         * A 4G or 5G cell ID is unique within its network, so it still matches after the network renumbers its areas;
         * older networks reuse cell IDs, so there the area has to match too.
         */
        fun find(id: CellIdentity): TowerLocation? {
            if (!id.isLookupable) return null
            val net = nets.indexOfFirst { it.radio == id.radio && it.mcc == id.mcc && it.mnc == id.mnc }
            if (net < 0) return null
            val anyArea = id.radio == RadioType.LTE || id.radio == RadioType.NR
            var best: Pair<Page, Int>? = null
            for (p in pages) {
                var i = p.firstAtOrAfter(net, id.cellId!!)
                while (i < p.size && p.net[i] == net && p.cell[i] == id.cellId) {
                    val exact = p.area[i] == id.area!!.toInt()
                    if (exact) return p.location(i)
                    if (anyArea && (best == null || p.samples[i] > best.first.samples[best.second])) best = p to i
                    i++
                }
            }
            return best?.let { (p, i) -> p.location(i) }
        }

        /** Nearest first. */
        fun near(lat: Double, lon: Double, withinM: Double, limit: Int): List<DatabaseTower> = pages.flatMap { p ->
            (0 until p.size).mapNotNull { i ->
                val d = Geo.distanceM(lat, lon, p.lat(i), p.lon(i))
                if (d > withinM) null else Triple(d, p, i)
            }
        }.sortedBy { it.first }.take(limit).map { (_, p, i) ->
            val n = nets[p.net[i]]
            DatabaseTower(CellIdentity(n.radio, n.mcc, n.mnc, p.area[i].toLong(), p.cell[i]), p.location(i))
        }
    }

    internal class Page(val net: IntArray, val cell: LongArray, val area: IntArray, private val y: IntArray, private val x: IntArray, private val range: IntArray, val samples: IntArray, private val day: IntArray) {
        val size get() = net.size
        fun lat(i: Int) = y[i] / UNIT
        fun lon(i: Int) = x[i] / UNIT
        fun location(i: Int) = TowerLocation(lat(i), lon(i), range[i] * 50.0, samples[i], SOURCE, (day[i] + DAY_2000) * 86_400L)

        fun firstAtOrAfter(n: Int, c: Long): Int {
            var lo = 0
            var hi = size
            while (lo < hi) {
                val m = (lo + hi) ushr 1
                if (net[m] < n || net[m] == n && cell[m] < c) lo = m + 1 else hi = m
            }
            return lo
        }
    }

    /** True when [area] is still the right one for this position. */
    fun holds(area: Area, lat: Double, lon: Double) = area.row == tileOf(lat) && area.column == tileOf(lon)

    /** Reads the tile here and those around it; a tower across the edge may be the one in use. */
    fun around(lat: Double, lon: Double): Area {
        val row = tileOf(lat)
        val col = tileOf(lon)
        val pages = (row - 1..row + 1).flatMap { r ->
            (col - 1..col + 1).mapNotNull { c -> tiles[r to wrap(c)]?.let { runCatching { page(it) }.getOrNull() } }
        }
        return Area(row, col, pages, nets)
    }

    private fun wrap(c: Int) = if (c < -360) c + 720 else if (c >= 360) c - 720 else c

    private fun page(t: Tile): Page {
        val r = Reader(file.inflate(file.read(bodyAt + t.offset, t.length), t.size))
        val n = r.int()
        require(n in 0..t.size) // every cell takes several bytes
        val net = IntArray(n)
        var v = 0
        for (i in 0 until n) { v += r.int(); net[i] = v; require(v < nets.size) }
        val cell = LongArray(n)
        var c = 0L
        for (i in 0 until n) { if (i > 0 && net[i] != net[i - 1]) c = 0; c += r.long(); cell[i] = c }
        return Page(net, cell, r.steps(n), r.steps(n), r.steps(n), r.ints(n), r.ints(n), r.ints(n))
    }

    private class Reader(private val b: ByteArray) {
        var at = 0
        fun u8() = b[at++].toInt() and 0xFF
        fun u16() = (u8() shl 8) or u8()
        fun s16() = u16().toShort().toInt()
        fun u32() = ((u16().toLong() shl 16) or u16().toLong()).also { require(it <= Int.MAX_VALUE) }.toInt()
        fun long(): Long {
            var x = 0L
            var s = 0
            while (true) {
                val v = u8()
                x = x or ((v and 127).toLong() shl s)
                if (v < 128) return x
                s += 7
                require(s < 63)
            }
        }
        fun int(): Int = long().also { require(it <= Int.MAX_VALUE) }.toInt()
        fun ints(n: Int) = IntArray(n) { int() }
        fun steps(n: Int): IntArray {
            var v = 0L
            return IntArray(n) { val z = long(); v += (z ushr 1) xor -(z and 1); v.toInt() }
        }
    }

    companion object {
        const val SOURCE = "OpenCelliD (in the app)"
        private const val UNIT = 20_000.0
        private const val DAY_2000 = 10_957
        private val RADIOS = listOf(RadioType.GSM, RadioType.CDMA, RadioType.WCDMA, RadioType.LTE, RadioType.NR)

        private fun tileOf(deg: Double) = floor(deg / 0.5).toInt()

        /** Null when the file is missing or damaged; the app then works as it does without one. */
        fun open(file: PackFile): OfflineTowers? = runCatching {
            val start = Reader(file.read(0, 8))
            require(listOf('T', 'S', 'P', '1').all { start.u8() == it.code })
            val day = start.u16()
            val netCount = start.u16()
            val r = Reader(file.read(8, netCount * 5 + 2))
            val nets = List(netCount) { Net(RADIOS[r.u8()], r.u16(), r.u16()) }
            val tileCount = r.u16()
            val indexAt = 8 + netCount * 5 + 2
            val ix = Reader(file.read(indexAt, tileCount * 16))
            val tiles = HashMap<Pair<Int, Int>, Tile>(tileCount * 2)
            repeat(tileCount) { tiles[ix.s16() to ix.s16()] = Tile(ix.u32(), ix.u32(), ix.u32()) }
            OfflineTowers(file, nets, tiles, indexAt + tileCount * 16, day)
        }.getOrNull()
    }
}
