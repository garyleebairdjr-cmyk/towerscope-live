package io.towerscope.calc

import io.towerscope.data.AppMode
import io.towerscope.data.SettingsRepository
import io.towerscope.data.UnitSystem
import io.towerscope.data.VaultCodec
import io.towerscope.data.VaultEntry
import io.towerscope.model.WifiSecurity
import io.towerscope.platform.KeyValueStore
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WirelessTest {
    @Test fun channels() {
        assertEquals(1, WifiBands.channel(2412)); assertEquals(13, WifiBands.channel(2472)); assertEquals(14, WifiBands.channel(2484))
        assertEquals(36, WifiBands.channel(5180)); assertEquals(177, WifiBands.channel(5885))
        assertEquals(1, WifiBands.channel(5955)); assertEquals(2, WifiBands.channel(5935)); assertEquals(233, WifiBands.channel(7115))
        assertEquals("2.4 GHz", WifiBands.band(2437)); assertEquals("5 GHz", WifiBands.band(5180)); assertEquals("6 GHz", WifiBands.band(5955))
        assertNull(WifiBands.channel(900))
    }

    @Test fun security() {
        fun p(s: String) = WifiSecurityParser.parse(s)
        assertEquals(WifiSecurity.OPEN, p("[ESS]"))
        assertEquals(WifiSecurity.WEP, p("[WEP][ESS]"))
        assertEquals(WifiSecurity.WPA, p("[WPA-PSK-TKIP][ESS]"))
        assertEquals(WifiSecurity.WPA2, p("[WPA2-PSK-CCMP][RSN-PSK-CCMP][ESS][WPS]"))
        assertEquals(WifiSecurity.WPA2_WPA3, p("[WPA2-PSK-CCMP][RSN-PSK+SAE-CCMP][ESS][MFPC]"))
        assertEquals(WifiSecurity.WPA3, p("[RSN-SAE-CCMP][ESS][MFPR]"))
        assertEquals(WifiSecurity.ENTERPRISE, p("[WPA2-EAP/SHA1-CCMP][RSN-EAP/SHA1-CCMP][ESS]"))
        assertEquals(WifiSecurity.OWE, p("[RSN-OWE-CCMP][ESS]"))
    }

    @Test fun pathLoss() {
        assertEquals(1.0, PathLoss.distanceM(-40.0, -40.0, 3.0), 1e-9)
        assertEquals(10.0, PathLoss.distanceM(-70.0, -40.0, 3.0), 1e-9)
        assertEquals(0.1, PathLoss.distanceM(0.0, -40.0, 3.0), 1e-9)
        // Calibrating at 1 m makes that reading come out as 1 m, on any band.
        for (mhz in listOf(2437, 5180, 6115)) {
            val s = PathLossSettings(wifiRefDbm = PathLoss.calibrateWifi(-52.0, mhz))
            assertEquals(1.0, PathLoss.wifi(-52, mhz, s), 1e-6)
        }
        val b = PathLossSettings(btRefDbm = PathLoss.calibrateBt(-65.0, -7))
        assertEquals(-65.0, PathLoss.btRef(b, -7), 1e-9)
    }

    @Test fun shortDistances() {
        assertEquals("1.5 m", ShortRange.format(1.5, UnitSystem.METRIC)); assertEquals("12 m", ShortRange.format(12.0, UnitSystem.METRIC))
        assertEquals("4.9 ft", ShortRange.format(1.5, UnitSystem.IMPERIAL)); assertEquals("39 ft", ShortRange.format(12.0, UnitSystem.IMPERIAL))
    }

    @Test fun throttleAllowsFourPerTwoMinutes() {
        val t = ScanThrottle()
        repeat(4) { assertTrue(t.nextAllowed(1000L * it) <= 1000L * it); t.record(1000L * it) }
        assertEquals(0, t.remaining(4000)); assertEquals(120_000, t.nextAllowed(4000))
        assertEquals(1, t.remaining(120_000)); assertTrue(t.nextAllowed(120_000) <= 120_000)
        val r = ScanThrottle().apply { restore(t.encode()) }
        assertEquals(t.nextAllowed(120_001), r.nextAllowed(120_001))
        // A clock set back must not block scanning.
        assertEquals(4, ScanThrottle().apply { restore("900000,900001") }.remaining(10))
        assertEquals(40_000, ScanThrottle().apply { refused(10_000) }.nextAllowed(11_000))
    }

    @Test fun sweepFindsDirection() {
        val rnd = Random(1)
        for (target in listOf(0.0, 10.0, 95.0, 200.0, 355.0)) {
            val s = (0 until 360 step 8).map { SweepSample(it.toDouble(), -60 + 6 * cos((it - target) * PI / 180) + rnd.nextDouble(-2.0, 2.0)) }
            val r = assertNotNull(SweepAnalyzer.analyze(s))
            assertTrue(abs(Geo.angleDelta(target, r.headingDeg)) < 15, "target $target got ${r.headingDeg}")
            assertEquals(Confidence.HIGH, r.confidence)
        }
    }

    @Test fun sweepWithFourDirections() {
        val s = listOf(5.0, 95.0, 185.0, 275.0).map { SweepSample(it, -60 + 6 * cos((it - 120) * PI / 180)) }
        val r = assertNotNull(SweepAnalyzer.analyze(s))
        assertTrue(abs(Geo.angleDelta(120.0, r.headingDeg)) < 5)
        assertTrue(r.confidence != Confidence.HIGH)
    }

    @Test fun sweepAdmitsWhenItCannotTell() {
        assertNull(SweepAnalyzer.analyze(emptyList()))
        assertNull(SweepAnalyzer.analyze((0..90 step 5).map { SweepSample(it.toDouble(), -60.0 - it / 10.0) }), "only a quarter turn")
        val rnd = Random(2)
        val flat = SweepAnalyzer.analyze((0 until 360 step 8).map { SweepSample(it.toDouble(), -60 + rnd.nextDouble(-2.0, 2.0)) })
        assertEquals(Confidence.LOW, flat?.confidence)
        // Lingering in one direction doesn't drag the answer there.
        val linger = List(200) { SweepSample(270.0, -60.0) } + (0 until 360 step 8).map { SweepSample(it.toDouble(), -60 + 6 * cos((it - 90) * PI / 180)) }
        assertTrue(abs(Geo.angleDelta(90.0, SweepAnalyzer.analyze(linger)!!.headingDeg)) < 25)
    }

    @Test fun hotCold() {
        val h = HotCold()
        repeat(10) { h.add(-80.0) }
        assertEquals(Trend.STEADY, h.add(-80.0))
        assertEquals(Trend.HOTTER, h.add(-60.0))
        repeat(60) { h.add(-60.0) }
        assertEquals(Trend.COLDER, h.add(-80.0))
    }

    @Test fun wifiQr() {
        assertEquals(WifiQr("Home", "pass word", "WPA", false), WifiQr.parse("WIFI:S:Home;T:WPA;P:pass word;;"))
        assertEquals(WifiQr("a;b:c", "x\\y", "SAE", true), WifiQr.parse("WIFI:T:SAE;S:a\\;b\\:c;P:x\\\\y;H:true;;"))
        assertEquals("nopass", WifiQr.parse("wifi:S:Cafe;;")?.type)
        assertEquals("WPA", WifiQr.parse("WIFI:S:\"Quoted\";P:12345678;;")?.type)
        assertEquals("Quoted", WifiQr.parse("WIFI:S:\"Quoted\";P:12345678;;")?.ssid)
        assertNull(WifiQr.parse("https://example.com")); assertNull(WifiQr.parse("WIFI:T:WPA;P:x;;"))
        val q = WifiQr("We;ird:\\,\"", "p;a:s,s\\\"", "WPA", true)
        assertEquals(q, WifiQr.parse(q.encode()))
    }

    @Test fun vaultRoundTripAndNoLeaks() {
        val e = VaultEntry("1", "Net", "s3cret", "WPA", false)
        val back = VaultCodec.decode(VaultCodec.encode(listOf(e))).single()
        assertEquals("s3cret", back.password); assertEquals("Net", back.ssid)
        assertFalse("s3cret" in "$e"); assertFalse("Net" in "$e")
        assertFalse("s3cret" in "${e.toQr()}", "QR text must not print the password either")
        assertTrue(VaultCodec.decode(null).isEmpty())
    }

    @Test fun modeAndCalibrationPersist() {
        val m = mutableMapOf<String, String>()
        val store = object : KeyValueStore {
            override fun getString(key: String) = m[key]
            override fun putString(key: String, value: String?) { if (value == null) m.remove(key) else m[key] = value }
        }
        val repo = SettingsRepository(store)
        assertEquals(AppMode.CELLULAR, repo.load().mode)
        repo.save(repo.load().copy(mode = AppMode.WIRELESS, pathLoss = PathLossSettings(2.5, -45.0, -62.0)))
        assertEquals(AppMode.WIRELESS, repo.load().mode); assertEquals(PathLossSettings(2.5, -45.0, -62.0), repo.load().pathLoss)
    }

    @Test fun radioNamesAreSafeToShow() {
        assertEquals("Tag", io.towerscope.model.radioName("T\u0000a\u0007g\u0000"))
        assertEquals("abc", io.towerscope.model.radioName("\u202Eabc\u2066"))
        assertEquals("Ana’s ☕ 日本", io.towerscope.model.radioName("Ana’s ☕ 日本 "))
        assertEquals(null, io.towerscope.model.radioName("\u0000\u0000"))
        assertEquals(null, io.towerscope.model.radioName(null))
    }
}
