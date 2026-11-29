package io.towerscope.calc

import io.towerscope.data.HistoryRecord
import io.towerscope.data.NoServiceRecord
import io.towerscope.data.SignalRecord
import io.towerscope.data.SpeedRecord
import io.towerscope.model.CellIdentity
import io.towerscope.model.CellObservation
import io.towerscope.model.ConnectionRole
import io.towerscope.model.NetworkStatus
import io.towerscope.model.RadioType
import io.towerscope.model.SignalMetrics
import io.towerscope.model.Transport
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BusyCellsTest {
    private val start = 1_799_971_200_000L // midnight UTC
    private val hourMs = 3_600_000L
    private val cell = "LTE:310:260:11544:21527043"
    private val phone = "samsung SM-A165M"

    private fun at(day: Int, hour: Int, min: Int = 0) = start + day * 24 * hourMs + hour * hourMs + min * 60_000L

    private fun test(day: Int, hour: Int, mbps: Double, dbm: Int? = -90, key: String = cell, device: String = phone, min: Int = 0, cellular: Boolean = true) =
        SpeedRecord(at(day, hour, min), hour, null, null, key, mbps, 5.0, 30.0, cellular, device, RadioType.LTE, dbm)

    private fun sig(day: Int, hour: Int, min: Int, dbm: Int, rsrq: Int, key: String = cell) =
        SignalRecord(at(day, hour, min), hour, null, null, key, RadioType.LTE, dbm, null, rsrq, phone)

    /** [n] days with a morning and an evening test each. */
    private fun days(n: Int, morning: (Int) -> Double, evening: (Int) -> Double, eveDbm: Int = -90): List<HistoryRecord> =
        (0 until n).flatMap { d -> listOf(test(d, 9, morning(d)), test(d, 20, evening(d), eveDbm)) }

    private fun find(h: List<HistoryRecord>) = BusyCells.find(h, phone)

    @Test
    fun findsASlowEvening() {
        val b = find(days(9, { 60.0 + it }, { 15.0 + it })).single()
        assertEquals(DayPeriod.EVENING, b.period)
        assertEquals(BusyLevel.LIKELY, b.level)
        assertEquals(70, b.dropPercent)
        assertTrue(BusyCells.message(b).contains("evening"))
    }

    @Test
    fun fewerTestsAreOnlyPossible() {
        assertEquals(BusyLevel.POSSIBLE, find(days(6, { 60.0 + it }, { 15.0 + it })).single().level)
        assertTrue(find(days(5, { 60.0 }, { 15.0 })).isEmpty())
    }

    @Test
    fun oneBadEveningIsNotAPattern() {
        val h = (0 until 8).map { test(it, 9, 60.0) } + (0 until 8).map { test(3, 18 + it % 6, 5.0, min = it) }
        assertTrue(find(h).isEmpty())
    }

    @Test
    fun repeatedTestsCountOnce() {
        val h = (0 until 4).flatMap { d -> (0 until 5).flatMap { i -> listOf(test(d, 9, 60.0, min = i * 2), test(d, 20, 10.0, min = i * 2)) } }
        assertTrue(find(h).isEmpty()) // 40 tests, but only 4 sessions a side
    }

    @Test
    fun weakerSignalIsNotBlamedOnTheTower() {
        assertTrue(find(days(10, { 60.0 }, { 15.0 }, eveDbm = -108)).isEmpty())
        assertEquals(1, find(days(10, { 60.0 }, { 15.0 }, eveDbm = -92)).size)
    }

    @Test
    fun cellsAreNotMixed() {
        val h = (0 until 10).flatMap { listOf(test(it, 9, 60.0), test(it, 20, 10.0, key = "LTE:310:260:11544:21527044")) }
        assertTrue(find(h).isEmpty())
    }

    @Test
    fun noisySpeedsAreNotAFinding() {
        // Half the evenings are as good as the mornings.
        assertTrue(find(days(12, { 60.0 }, { if (it % 2 == 0) 70.0 else 5.0 })).isEmpty())
    }

    @Test
    fun wifiTestsOtherPhonesAndUnknownSignalAreLeftOut() {
        val wifi = (0 until 10).flatMap { listOf(test(it, 9, 60.0, cellular = false), test(it, 20, 10.0, cellular = false)) }
        val other = (0 until 10).flatMap { listOf(test(it, 9, 60.0, device = "Google Pixel"), test(it, 20, 10.0, device = "Google Pixel")) }
        val unknown = (0 until 10).flatMap { listOf(test(it, 9, 60.0, dbm = null), test(it, 20, 10.0, dbm = null)) }
        assertTrue(find(wifi + other).isEmpty())
        assertTrue(find(unknown).isEmpty())
        assertTrue(BusyCells.find(emptyList()).isEmpty())
        assertTrue(find(listOf(NoServiceRecord(start, 0, null, null, phone))).isEmpty())
    }

    @Test
    fun olderTestsUseTheNearestReading() {
        val h = (0 until 10).flatMap { d ->
            listOf(test(d, 9, 60.0, dbm = null), sig(d, 9, 2, -90, -10), test(d, 20, 10.0, dbm = null), sig(d, 20, 2, -91, -10))
        }
        assertEquals(1, find(h).size)
    }

    private fun radio(days: Int, dbm: (Int, Int) -> Int, rsrq: (Int, Int) -> Int) = (0 until days).flatMap { d ->
        listOf(9, 20).flatMap { hr -> (0 until 20).map { m -> sig(d, hr, m, dbm(hr, m), rsrq(hr, m)) } }
    }

    @Test
    fun radioAloneIsOnlyAHint() {
        val h = radio(6, { _, m -> -90 - m % 3 }, { hr, _ -> if (hr == 20) -14 else -10 })
        val b = find(h).single()
        assertEquals(BusyLevel.HINT, b.level)
        assertNull(b.dropPercent)
        assertEquals(DayPeriod.EVENING, b.period)
        assertTrue(BusyCells.message(b).contains("interference"))
    }

    @Test
    fun radioBacksUpFewerTests() {
        val h = radio(6, { _, _ -> -90 }, { hr, _ -> if (hr == 20) -14 else -10 }) + days(6, { 60.0 }, { 15.0 })
        val b = find(h).single()
        assertEquals(BusyLevel.LIKELY, b.level)
        assertNotNull(b.rsrqDropDb)
    }

    @Test
    fun lowerQualityFromWeakerSignalIsNotAHint() {
        // Evenings are 20 dB weaker, and RSRQ follows the signal.
        assertTrue(find(radio(8, { hr, _ -> if (hr == 20) -110 else -90 }, { hr, _ -> if (hr == 20) -15 else -10 })).isEmpty())
    }

    @Test
    fun goodTestsOutweighTheRadioHint() {
        assertTrue(find(radio(6, { _, _ -> -90 }, { hr, _ -> if (hr == 20) -14 else -10 }) + days(8, { 60.0 }, { 60.0 })).isEmpty())
    }

    @Test
    fun localDayFollowsThePhonesClock() {
        // 03:00 UTC is 20:00 the evening before in Phoenix (UTC-7).
        val r = test(5, 3, 1.0).copy(localHour = 20)
        assertEquals(BusyCells.localDay(test(4, 3, 1.0)), BusyCells.localDay(r))
        // 20:00 UTC is 09:00 the next day in UTC+13: ambiguous with UTC-11, which is the nearer reading of the two.
        assertEquals(BusyCells.localDay(test(6, 5, 1.0)), BusyCells.localDay(test(5, 20, 1.0).copy(localHour = 5))) // UTC+9
    }

    /** Random speeds with no pattern must almost never produce a finding. */
    @Test
    fun falseAlarmsAreRare() {
        val rnd = Random(42)
        var alarms = 0
        val runs = 400
        repeat(runs) {
            val h = (0 until 12).flatMap { d ->
                listOf(2, 9, 14, 20).map { hr -> test(d, hr, 5.0 + rnd.nextDouble() * 80, dbm = -85 - rnd.nextInt(15)) }
            }
            if (find(h).isNotEmpty()) alarms++
        }
        assertTrue(alarms <= runs / 100, "$alarms of $runs")
    }

    @Test
    fun falseAlarmsStayRareWithTheLeastData() {
        val rnd = Random(7)
        var alarms = 0
        val runs = 1000
        repeat(runs) {
            val h = days(6, { 5.0 + rnd.nextDouble() * 80 }, { 5.0 + rnd.nextDouble() * 80 })
            if (find(h).isNotEmpty()) alarms++
        }
        println("busy cells: false alarms with the least data: $alarms of $runs")
        assertTrue(alarms <= runs * 2 / 100, "$alarms of $runs")
        var eight = 0
        repeat(runs) { if (find(days(8, { 5.0 + rnd.nextDouble() * 80 }, { 5.0 + rnd.nextDouble() * 80 })).isNotEmpty()) eight++ }
        println("busy cells: false alarms with eight tests a side: $eight of $runs")
        assertTrue(eight <= runs * 2 / 100, "$eight of $runs")
        // Uneven speeds, as real ones are, and a real slowdown to a third: most must still be found.
        var found = 0
        repeat(runs) { if (find(days(8, { 40.0 + rnd.nextDouble() * 50 }, { 10.0 + rnd.nextDouble() * 25 })).isNotEmpty()) found++ }
        println("busy cells: real slowdowns found: $found of $runs")
        assertTrue(found >= runs * 9 / 10, "$found of $runs")

    }

    @Test
    fun adviceOnlyOffWifi() {
        val b = find(days(9, { 60.0 }, { 15.0 })).single()
        val serving = CellObservation(CellIdentity(RadioType.LTE, 310, 260, 11544, 21527043), SignalMetrics(rsrp = -85), ConnectionRole.PRIMARY, 0)
        fun ids(t: Transport, busy: BusyCell?) = Diagnostics.evaluate(
            DiagnosticInput(serving, null, NetworkStatus(transport = t), DeviceConditions(), null, emptyList(), start, busy),
        ).map { it.id }
        assertTrue("busytime" in ids(Transport.CELLULAR, b))
        assertTrue("busytime" !in ids(Transport.WIFI, b))
        assertTrue("busytime" !in ids(Transport.CELLULAR, null))
    }

    /** The history's limit is 60,000 records; this runs in the background, but must not hog the phone. */
    @Test
    fun fullHistoryIsQuick() {
        val h = (0 until 58_000).map { i -> sig(i / 650, (i / 28) % 24, i % 60, -85 - i % 20, -10 - i % 4, "LTE:310:260:1:${i % 40}") } +
            (0 until 1_000).map { i -> test(i % 89, i % 24, 20.0 + i % 50, key = "LTE:310:260:1:${i % 40}") }
        BusyCells.find(h, phone)
        val t = kotlin.time.measureTime { BusyCells.find(h, phone) }
        val r = kotlin.time.measureTime { Insights.report(h, 40.0, -74.0, start, phone) }
        println("busy cells: 59,000 records in ${t.inWholeMilliseconds} ms; existing report ${r.inWholeMilliseconds} ms")
        assertTrue(t.inWholeMilliseconds < 2_000)
    }
}
