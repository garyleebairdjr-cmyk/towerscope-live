package io.towerscope.data

import io.towerscope.calc.DayPeriod
import io.towerscope.calc.Insights
import io.towerscope.calc.TrendKind
import io.towerscope.model.RadioType
import io.towerscope.platform.KeyValueStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HistoryTest {
    private val day = 24L * 3600 * 1000
    private val now = 1_800_000_000_000L
    private val home = 47.6100 to -122.3400
    private val work = 47.6500 to -122.3000 // ~5 km away
    private val phone = "samsung SM-A165M"

    private fun sig(t: Long, dbm: Int, at: Pair<Double, Double>? = home, hour: Int = 12, cell: String? = "LTE:310:260:11544:21527043", device: String? = phone) =
        SignalRecord(t, hour, at?.first, at?.second, cell, RadioType.LTE, dbm, 10.0, -11, device)

    private fun spd(t: Long, down: Double, at: Pair<Double, Double>? = home, hour: Int = 12, device: String? = phone) =
        SpeedRecord(t, hour, at?.first, at?.second, "LTE:310:260:11544:21527043", down, 10.0, 30.0, cellular = true, device = device)

    private class MemFile : HistoryFile {
        var text = ""
        override fun readAll() = text.ifEmpty { null }
        override fun append(text: String) { this.text += text }
        override fun replace(text: String) { this.text = text }
        override fun clear() { text = "" }
    }

    @Test
    fun codecRoundTripsBothKindsIncludingDevice() {
        val a = sig(now, -95)
        val b = spd(now, 42.5)
        assertEquals(a, HistoryCodec.decode(HistoryCodec.encode(a)))
        assertEquals(b, HistoryCodec.decode(HistoryCodec.encode(b)))
    }

    @Test
    fun codecToleratesMissingLocationDeviceAndJunk() {
        val r = sig(now, -100, at = null, device = null)
        assertEquals(r, HistoryCodec.decode(HistoryCodec.encode(r)))
        assertNull(HistoryCodec.decode("garbage"))
        assertNull(HistoryCodec.decode("X\t1\t2"))
    }

    @Test
    fun storeDropsRecordsOlderThan90Days() {
        val f = MemFile()
        val store = HistoryStore(f)
        store.append(sig(now - 100 * day, -90))
        store.append(sig(now - day, -91))
        val loaded = store.load(now)
        assertEquals(listOf(-91), loaded.map { (it as SignalRecord).signalDbm })
        assertEquals(1, f.text.trim().lines().size) // the file was rewritten without the old record
    }

    @Test
    fun samplerKeepsAboutOnePerMinuteUnlessCellOrPlaceChanges() {
        val s = SignalSampler()
        assertTrue(s.shouldRecord(sig(now, -90)))
        assertFalse(s.shouldRecord(sig(now + 20_000, -91)))
        assertTrue(s.shouldRecord(sig(now + 25_000, -91, cell = "LTE:310:260:11544:999"))) // new cell
        assertFalse(s.shouldRecord(sig(now + 30_000, -91, cell = "LTE:310:260:11544:999"))) // too soon after
        assertTrue(s.shouldRecord(sig(now + 45_000, -91, at = 47.6110 to -122.3400, cell = "LTE:310:260:11544:999"))) // moved ~110 m
        assertTrue(s.shouldRecord(sig(now + 110_000, -91, at = 47.6110 to -122.3400, cell = "LTE:310:260:11544:999"))) // a minute later
    }

    @Test
    fun locationLevels() {
        assertEquals(47.611234 to -122.345678, HistoryLocation.EXACT.apply(47.611234, -122.345678))
        assertEquals(47.611 to -122.346, HistoryLocation.APPROXIMATE.apply(47.611234, -122.345678))
        assertEquals(null to null, HistoryLocation.NONE.apply(47.611234, -122.345678))
        val r = sig(now, -90).withLocation(HistoryLocation.NONE)
        assertNull(r.lat)
    }

    @Test
    fun keyValueFallbackKeepsWholeLinesWhenCapped() {
        val map = mutableMapOf<String, String>()
        val f = KeyValueHistoryFile(object : KeyValueStore {
            override fun getString(key: String) = map[key]
            override fun putString(key: String, value: String?) { if (value == null) map.remove(key) else map[key] = value }
        })
        repeat(6000) { f.append(HistoryCodec.encode(sig(now + it, -90)) + "\n") }
        val lines = f.readAll()!!.trim().lines()
        assertTrue(lines.size in 1000..5999)
        assertTrue(lines.all { HistoryCodec.decode(it) != null })
    }

    @Test
    fun placesRankBestSignalFirstAndMarkHere() {
        val h = List(12) { sig(now - it * 60_000L, -110) } + List(12) { sig(now - it * 60_000L, -85, at = work) }
        val places = Insights.report(h, home.first, home.second, now).places
        assertEquals(2, places.size)
        assertEquals(-85.0, places[0].medianSignalDbm)
        assertFalse(places[0].isHere)
        assertTrue(places[1].isHere)
    }

    @Test
    fun timeOfDayFindsEveningSlowdown() {
        val h = List(4) { spd(now - it * day, 80.0, hour = 9) } + List(4) { spd(now - it * day, 20.0, hour = 20) }
        val t = Insights.report(h, home.first, home.second, now).timeOfDay
        assertNotNull(t)
        assertTrue(t.local)
        assertTrue(t.finding!!.contains("75% lower in the ${DayPeriod.EVENING.label}"), t.finding)
    }

    @Test
    fun noFindingFromTooLittleData() {
        val h = listOf(spd(now, 80.0, hour = 9), spd(now, 10.0, hour = 20))
        val r = Insights.report(h, home.first, home.second, now)
        assertNull(r.timeOfDay)
        assertTrue(r.alerts.isEmpty())
    }

    @Test
    fun towersNeedEnoughReadings() {
        val h = List(5) { sig(now - it, -90) } + List(3) { sig(now - it, -80, cell = "LTE:310:260:1:2") }
        val towers = Insights.report(h, null, null, now).towers
        assertEquals(1, towers.size)
        assertEquals(5, towers[0].signalSamples)
    }

    @Test
    fun alertWhenThisWeekIsClearlyWorse() {
        val usual = List(40) { sig(now - (10 + it % 60) * day, -88) }
        val recent = List(25) { sig(now - (it % 6) * day, -98) }
        val alerts = Insights.report(usual + recent, home.first, home.second, now, currentDevice = phone).alerts
        assertEquals(TrendKind.SIGNAL, alerts.single().kind)
        assertTrue(alerts.single().local)
    }

    @Test
    fun anotherPhonesReadingsDontTriggerAlerts() {
        val usual = List(40) { sig(now - (10 + it % 60) * day, -88, device = "Google Pixel 8") }
        val recent = List(25) { sig(now - (it % 6) * day, -98) }
        val r = Insights.report(usual + recent, home.first, home.second, now, currentDevice = phone)
        assertTrue(r.alerts.isEmpty())
        assertEquals(listOf("Google Pixel 8" to 40, phone to 25), r.devices)
    }

    @Test
    fun csvHasHeaderOneRowPerRecordAndQuotesCommas() {
        val csv = HistoryCsv.encode(listOf(sig(now, -95), spd(now, 42.5, device = "Acme, Inc. Phone")))
        val lines = csv.trim().lines()
        assertEquals(HistoryCsv.HEADER, lines[0])
        assertEquals(3, lines.size)
        assertTrue(lines[1].startsWith("2027-01-15T08:00:00Z,12,signal,47.61,-122.34,"), lines[1])
        assertTrue(lines[2].endsWith(",42.5,10.0,30.0,yes,\"Acme, Inc. Phone\",,,,"), lines[2])
    }

    @Test
    fun codecRoundTripsNewFieldsAndNoService() {
        val a = sig(now, -95).copy(timingAdvance = 3, timingAdvanceMicros = 12, channel = 850, accuracyM = 8)
        val b = spd(now, 42.5).copy(radio = RadioType.LTE, signalDbm = -97, sinrDb = 4.5, rsrqDb = -12, accuracyM = 9)
        val c = NoServiceRecord(now, 12, home.first, home.second, phone, 20)
        listOf(a, b, c).forEach { assertEquals(it, HistoryCodec.decode(HistoryCodec.encode(it))) }
    }

    @Test
    fun codecReadsLinesFromOlderVersions() {
        val s = HistoryCodec.decode("S\t$now\t12\t47.61\t-122.34\tLTE:1:2:3:4\tLTE\t-95\t10.0\t-11\t$phone") as SignalRecord
        assertEquals(phone, s.device)
        assertNull(s.timingAdvance)
        val t = HistoryCodec.decode("T\t$now\t12\t47.61\t-122.34\tLTE:1:2:3:4\t42.5\t10.0\t30.0\t1\t$phone") as SpeedRecord
        assertEquals(42.5, t.downMbps)
        assertNull(t.signalDbm)
    }

    @Test
    fun lessPreciseLocationAlsoDropsDistanceToTower() {
        val r = sig(now, -90).copy(timingAdvance = 3, timingAdvanceMicros = 12, channel = 850, accuracyM = 8)
        val approx = r.withLocation(HistoryLocation.APPROXIMATE) as SignalRecord
        assertNull(approx.timingAdvance)
        assertNull(approx.timingAdvanceMicros)
        assertNull(approx.accuracyM)
        assertEquals(850, approx.channel)
        assertEquals(r, r.withLocation(HistoryLocation.EXACT))
    }

    @Test
    fun csvRowsAllMatchTheHeader() {
        val rows = HistoryCsv.encode(listOf(sig(now, -95), spd(now, 42.5), NoServiceRecord(now, 12, null, null, phone))).trim().lines()
        assertEquals(setOf(19), rows.map { it.split(',').size }.toSet())
        assertTrue(rows[3].contains(",no_service,"))
    }

    @Test
    fun noServiceNeedsTwoReportsThenAboutOneAMinute() {
        val w = NoServiceWatch()
        fun out(t: Long, lat: Double = home.first) = w.shouldRecord(true, now + t, lat, home.second)
        assertFalse(out(0))
        assertFalse(out(3_000))
        assertTrue(out(20_000))
        assertFalse(out(40_000))
        assertTrue(out(41_000, home.first + 0.001)) // moved about 110 m
        assertTrue(out(101_000, home.first + 0.001))
        assertFalse(w.shouldRecord(false, now + 104_000, null, null)) // service is back
        assertFalse(out(107_000))
        assertFalse(out(300_000)) // a long gap starts again
    }

    @Test
    fun noServiceAloneIsNotAnEmptyHistory() {
        val r = Insights.report(listOf(NoServiceRecord(now, 12, home.first, home.second, phone)), null, null, now)
        assertFalse(r.isEmpty)
        assertEquals(1, r.noServiceCount)
        assertTrue(r.places.isEmpty())
    }

    @Test
    fun utcIsoFormatsKnownDates() {
        assertEquals("1970-01-01T00:00:00Z", HistoryCsv.utcIso(0))
        assertEquals("2000-02-29T23:59:59Z", HistoryCsv.utcIso(951_868_799_000))
    }
}
