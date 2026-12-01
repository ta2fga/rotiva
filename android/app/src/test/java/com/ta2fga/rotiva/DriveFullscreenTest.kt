package com.ta2fga.rotiva

import com.ta2fga.rotiva.core.FullscreenLayout
import com.ta2fga.rotiva.core.fitValueSize
import com.ta2fga.rotiva.core.fmtElapsed
import com.ta2fga.rotiva.core.fullscreenLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveFullscreenTest {
    @Test fun portraitDefaultTilesTwoColumnsHeroOnTop() {
        // varsayılan: hız + 6 kutu
        assertEquals(FullscreenLayout(heroSide = false, columns = 2, rows = 3), fullscreenLayout(6, hasHero = true, landscape = false))
    }

    @Test fun landscapeDefaultTilesHeroOnSide() {
        assertEquals(FullscreenLayout(heroSide = true, columns = 2, rows = 3), fullscreenLayout(6, hasHero = true, landscape = true))
    }

    @Test fun landscapeUsesMoreColumnsThanPortrait() {
        for (n in 1..12) {
            val p = fullscreenLayout(n, hasHero = false, landscape = false)
            val l = fullscreenLayout(n, hasHero = false, landscape = true)
            assertTrue("n=$n", l.columns >= p.columns)
            assertTrue("n=$n", l.rows <= p.rows)
        }
    }

    @Test fun rowsCoverAllTiles() {
        for (n in 0..15) for (hero in listOf(true, false)) for (land in listOf(true, false)) {
            val l = fullscreenLayout(n, hero, land)
            assertTrue(l.columns >= 1)
            assertTrue("n=$n", l.rows * l.columns >= n)
            if (n > 0) assertTrue("n=$n gereksiz satır", (l.rows - 1) * l.columns < n) else assertEquals(0, l.rows)
        }
    }

    @Test fun fewTilesSingleColumnPortrait() {
        assertEquals(1, fullscreenLayout(2, hasHero = true, landscape = false).columns)
        assertEquals(1, fullscreenLayout(3, hasHero = false, landscape = false).columns)
    }

    @Test fun heroOnlyNotSide() {
        assertFalse(fullscreenLayout(0, hasHero = true, landscape = true).heroSide)
        assertEquals(0, fullscreenLayout(0, hasHero = true, landscape = true).rows)
        assertEquals(0, fullscreenLayout(-3, hasHero = false, landscape = false).rows)
    }

    @Test fun landscapeWithoutHeroSpreadsWide() {
        assertEquals(4, fullscreenLayout(4, hasHero = false, landscape = true).columns)
        assertEquals(3, fullscreenLayout(6, hasHero = false, landscape = true).columns)
        assertEquals(4, fullscreenLayout(10, hasHero = false, landscape = true).columns)
    }

    @Test fun fitValueSizeLimitedByHeightOrWidth() {
        assertEquals(80f, fitValueSize(1000f, 100f, 2f), 0.01f)          // yükseklik sınırlar
        assertEquals(100f / (5 * 0.62f), fitValueSize(100f, 1000f, 5f), 0.01f)  // genişlik sınırlar
        assertEquals(200f, fitValueSize(5000f, 5000f, 1f), 0.01f)        // üst sınır
        assertEquals(18f, fitValueSize(10f, 10f, 3f), 0.01f)             // alt sınır
        assertEquals(18f, fitValueSize(0f, 100f, 3f), 0.01f)
    }

    @Test fun longerTextSmaller() {
        assertTrue(fitValueSize(300f, 300f, 5f) < fitValueSize(300f, 300f, 2f))
    }

    @Test fun elapsedFormat() {
        assertEquals("0:00", fmtElapsed(0.0))
        assertEquals("0:00", fmtElapsed(-5.0))
        assertEquals("1:05", fmtElapsed(65.9))
        assertEquals("59:59", fmtElapsed(3599.0))
        assertEquals("1:00:00", fmtElapsed(3600.0))
        assertEquals("2:03:04", fmtElapsed(7384.0))
    }
}
