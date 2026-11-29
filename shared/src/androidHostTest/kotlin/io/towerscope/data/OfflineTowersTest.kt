package io.towerscope.data

import io.towerscope.calc.Geo
import io.towerscope.model.CellIdentity
import io.towerscope.model.RadioType
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream
import java.util.zip.Inflater
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Reads files made by the real packer, so the two sides can't drift apart. */
class OfflineTowersTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "scripts/build_towers.py").exists() }

    private class Bytes(val b: ByteArray) : PackFile {
        override fun read(offset: Int, length: Int) = b.copyOfRange(offset, offset + length).also { require(offset + length <= b.size) }
        override fun inflate(data: ByteArray, size: Int): ByteArray {
            val i = Inflater().apply { setInput(data) }
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (!i.finished()) { val n = i.inflate(buf); require(n > 0); out.write(buf, 0, n) }
            return out.toByteArray().also { require(it.size == size) }
        }
    }

    private fun pack(vararg rows: String): OfflineTowers {
        val dir = kotlin.io.path.createTempDirectory("towers").toFile()
        val csv = File(dir, "t.csv.gz")
        GZIPOutputStream(csv.outputStream()).use { it.write(rows.joinToString("\n").toByteArray()) }
        val out = File(dir, "t.tsp")
        val p = ProcessBuilder("python3", "-I", File(root, "scripts/build_towers.py").path, out.path, csv.path).redirectErrorStream(true).start()
        val log = p.inputStream.bufferedReader().readText()
        assertEquals(0, p.waitFor(), log)
        val b = out.readBytes()
        dir.deleteRecursively()
        return assertNotNull(OfflineTowers.open(Bytes(b)))
    }

    private fun row(radio: String, mcc: Int, net: Int, area: Int, cell: Long, lat: Double, lon: Double, samples: Int = 5) =
        "$radio,$mcc,$net,$area,$cell,0,$lon,$lat,1000,$samples,1,1500000000,1780000000,0"

    private val t = pack(
        "radio,mcc,net,area,cell,unit,lon,lat,range,samples,changeable,created,updated,averageSignal",
        row("LTE", 310, 260, 11544, 21527043, 47.6101, -122.3402, 30),
        row("LTE", 310, 260, 11544, 21527044, 47.6501, -122.3402),
        row("LTE", 310, 410, 9, 21527043, 47.6, -122.3),
        row("NR", 310, 260, 5, 68_000_000_000, 47.6102, -122.3403),
        row("UMTS", 310, 260, 7, 1234, 47.61, -122.34),
        row("GSM", 310, 260, 7, 1234, 47.4999, -122.5001), // the next tile down and left
        row("LTE", 310, 260, 1, 5, -33.9, 151.2),
        row("LTE", 310, 260, 1, 6, 52.0, 179.9),
        row("UMTS", 310, 260, 7, 777, 47.61, -122.34, samples = 1), // one report: left out
        row("LTE", 310, 410, 8, 888, 47.6, -122.3, samples = 1), // kept
        "broken,row",
        row("LTE", 310, 260, 1, 7, 0.0, 0.0),
    )

    private fun id(r: RadioType, net: Int, area: Long, cell: Long) = CellIdentity(r, 310, net, area, cell)

    @Test
    fun findsCellsByNetworkAndCell() {
        val a = t.around(47.61, -122.34)
        assertTrue(a.covered)
        val loc = assertNotNull(a.find(id(RadioType.LTE, 260, 11544, 21527043)))
        assertTrue(abs(loc.lat - 47.6101) < 0.00003 && abs(loc.lon + 122.3402) < 0.00003)
        assertEquals(30, loc.samples)
        assertEquals(1000.0, loc.rangeM)
        assertEquals(1780000000L / 86400 * 86400, loc.updatedEpochSec)
        assertNotNull(a.find(id(RadioType.NR, 260, 5, 68_000_000_000)))
        assertNotNull(a.find(id(RadioType.GSM, 260, 7, 1234))) // across the tile edge
        assertNull(a.find(id(RadioType.LTE, 260, 11544, 999)))
        assertNull(a.find(id(RadioType.LTE, 999, 11544, 21527043)))
        assertNull(a.find(CellIdentity(RadioType.LTE, pci = 3, channel = 850)))
    }

    @Test
    fun areaMayChangeOn4gButNotOn3g() {
        val a = t.around(47.61, -122.34)
        assertNotNull(a.find(id(RadioType.LTE, 260, 1, 21527043)))
        assertNotNull(a.find(id(RadioType.WCDMA, 260, 7, 1234)))
        assertNull(a.find(id(RadioType.WCDMA, 260, 8, 1234)))
        assertNull(a.find(id(RadioType.WCDMA, 260, 7, 777)))
        assertNotNull(a.find(id(RadioType.LTE, 410, 8, 888)))
    }

    @Test
    fun nearbyIsNearestFirstAndLimited() {
        val a = t.around(47.61, -122.34)
        val near = a.near(47.61, -122.34, 1200.0, 10)
        assertEquals(3, near.size)
        val d = near.map { Geo.distanceM(47.61, -122.34, it.location.lat, it.location.lon) }
        assertEquals(d.sorted(), d)
        assertEquals(2, a.near(47.61, -122.34, 1200.0, 2).size)
    }

    @Test
    fun coverageAndTileEdges() {
        assertFalse(t.around(10.0, 10.0).covered)
        assertTrue(t.around(-33.9, 151.2).covered)
        assertNotNull(t.around(52.0, -179.9).find(id(RadioType.LTE, 260, 1, 6))) // across the date line
        val a = t.around(47.61, -122.34)
        assertTrue(t.holds(a, 47.99, -122.01))
        assertFalse(t.holds(a, 48.01, -122.34))
    }

    @Test
    fun damagedFilesAreRefusedNotFatal() {
        assertNull(OfflineTowers.open(Bytes(ByteArray(0))))
        assertNull(OfflineTowers.open(Bytes("not a pack at all".toByteArray())))
        assertNull(OfflineTowers.open(Bytes("TSP1".toByteArray() + ByteArray(2) + byteArrayOf(127, 127) + ByteArray(40))))
    }

    /** The file that ships: every tile opens, and a sample of cells is found again from its own position. */
    @Test
    fun shippedFileIsReadable() {
        val f = File(root, "androidApp/src/main/assets/towers-us.tsp")
        val p = assertNotNull(OfflineTowers.open(Bytes(f.readBytes())))
        for ((lat, lon) in listOf(40.7128 to -74.0060, 34.0522 to -118.2437, 41.8781 to -87.6298, 21.3069 to -157.8583, 61.2181 to -149.9003)) {
            val start = System.nanoTime()
            val a = p.around(lat, lon)
            val near = a.near(lat, lon, 1200.0, 60)
            val ms = (System.nanoTime() - start) / 1_000_000
            println("tower pack at $lat,$lon: ${near.size} nearby, $ms ms")
            assertTrue(near.isNotEmpty(), "$lat,$lon")
            near.forEach { assertEquals(it.location, a.find(it.identity)) }
        }
        assertFalse(p.around(51.5, -0.12).covered)
    }
}
