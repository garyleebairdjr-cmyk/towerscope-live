package io.towerscope.data

import io.towerscope.model.CellIdentity
import io.towerscope.model.DatabaseTower
import io.towerscope.model.RadioType
import io.towerscope.model.TowerLocation
import io.towerscope.model.TowerLookup
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TowerCacheTest {
    private val day = TowerCache.DAY_MS
    private val now = 1_800_000_000_000L
    private val here = TowerLocation(47.61, -122.34, 800.0, 12, "OpenCelliD", 1_700_000_000)
    private val found = TowerLookup.Found(here)

    @Test
    fun answersExpireAndFailuresAreNotKept() {
        val c = TowerCache()
        assertTrue(c.put("a", found, now))
        assertTrue(c.put("b", TowerLookup.NotFound, now))
        assertFalse(c.put("c", TowerLookup.Failed("offline"), now))
        assertEquals(found, c.cell("a", now + 29 * day))
        assertNull(c.cell("a", now + 31 * day))
        assertEquals(TowerLookup.NotFound, c.cell("b", now + 2 * day))
        assertNull(c.cell("b", now + 4 * day))
        assertNull(c.cell("c", now))
        assertNull(c.cell("a", now - 2 * day)) // clock set back
    }

    @Test
    fun savesAndLoadsKeepingNewerAnswers() {
        val c = TowerCache()
        c.put("a", found, now)
        c.put("b", TowerLookup.NotFound, now)
        val d = TowerCache()
        d.put("b", found, now)
        d.load(c.encode() + "\ngarbage\nx\t$now\t47.0\t\t\t\t\t\n", now)
        assertEquals(found, d.cell("a", now))
        assertEquals(found, d.cell("b", now))
        assertEquals(2, d.cellCount)
    }

    @Test
    fun loadDropsExpiredAndFileHoldsNoTimesOfDay() {
        val c = TowerCache()
        c.put("a", found, now)
        val text = c.encode()
        assertEquals(0L, text.split('\t')[1].toLong() % day)
        val d = TowerCache()
        d.load(text, now + 40 * day)
        assertEquals(0, d.cellCount)
    }

    @Test
    fun areaIsReusedCloseByAndSeedsItsTowers() {
        val c = TowerCache()
        val id = CellIdentity(RadioType.LTE, 310, 260, 11544, 21527043)
        c.putArea(47.6105, -122.3403, listOf(DatabaseTower(id, here)), now)
        assertNotNull(c.area(47.612, -122.34, 400.0, now)) // about 220 m
        assertNull(c.area(47.62, -122.34, 400.0, now)) // about 1.1 km
        assertNull(c.area(47.61, -122.34, 400.0, now + 8 * day))
        assertEquals(found, c.cell(id.key, now))
        assertFalse(c.encode().contains("-122.3403")) // only tower positions are saved, not where the search was made
    }

    @Test
    fun staysWithinItsLimits() {
        val c = TowerCache()
        repeat(TowerCache.MAX_CELLS + 10) { c.put("k$it", found, now) }
        assertEquals(TowerCache.MAX_CELLS, c.cellCount)
        assertNull(c.cell("k0", now))
        repeat(TowerCache.MAX_AREAS + 5) { c.putArea(10.0 + it, 0.0, emptyList(), now) }
        assertNull(c.area(10.0, 0.0, 400.0, now))
        c.clear()
        assertEquals(0, c.cellCount)
    }

    @Test
    fun backoffDoublesUpToSixteenMinutes() {
        val b = RetryBackoff()
        assertTrue(b.ready(now))
        b.failed(now)
        assertTrue(b.failing)
        assertFalse(b.ready(now + 59_000))
        assertTrue(b.ready(now + 60_000))
        b.failed(now)
        assertFalse(b.ready(now + 119_000))
        repeat(10) { b.failed(now) }
        assertTrue(b.ready(now + 16 * 60_000))
        b.reset()
        assertFalse(b.failing)
        assertTrue(b.ready(now))
    }
}
