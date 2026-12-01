package com.ta2fga.rotiva

import com.ta2fga.rotiva.core.DEFAULT_DRIVE_TILES
import com.ta2fga.rotiva.core.FullscreenPlan
import com.ta2fga.rotiva.core.TileSize
import com.ta2fga.rotiva.core.defaultTileSize
import com.ta2fga.rotiva.core.fitValueSize
import com.ta2fga.rotiva.core.fullscreenValueSize
import com.ta2fga.rotiva.core.fmtElapsed
import com.ta2fga.rotiva.core.fullscreenPlan
import com.ta2fga.rotiva.core.rowWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveFullscreenTest {
    private val L = TileSize.L
    private val M = TileSize.M
    private val S = TileSize.S
    private val defaults = DEFAULT_DRIVE_TILES.map { defaultTileSize(it) }   // hız Büyük + 6 Orta

    @Test fun portraitDefaultTilesHeroOnTopThenTwoColumns() {
        // eski düzen: hız üstte tam genişlik (~2 satır), altında 2 sütun × 3 satır
        val p = fullscreenPlan(defaults, landscape = false)
        assertEquals(FullscreenPlan(emptyList(), listOf(listOf(0), listOf(1, 2), listOf(3, 4), listOf(5, 6)), 0), p)
        assertEquals(listOf(2f, 1f, 1f, 1f), p.rows.map { r -> rowWeight(r.map { defaults[it] }) })
    }

    @Test fun landscapeDefaultTilesHeroOnSide() {
        // eski düzen: hız sol yarıda, diğerleri sağda 2 sütun × 3 satır; köşe düğmeleri hız kutusunda
        assertEquals(FullscreenPlan(listOf(0), listOf(listOf(1, 2), listOf(3, 4), listOf(5, 6)), 0),
            fullscreenPlan(defaults, landscape = true))
    }

    @Test fun landscapeWithoutLargeSpreadsWideAndBalanced() {
        // eski yatay düzenle aynı sütun sayıları: 4 → tek satır, 6 → 3+3, 7 → 4+3, 10 → 4+4+2
        fun shape(n: Int) = fullscreenPlan(List(n) { M }, landscape = true).rows.map { it.size }
        assertEquals(listOf(4), shape(4))
        assertEquals(listOf(3, 2), shape(5))
        assertEquals(listOf(3, 3), shape(6))
        assertEquals(listOf(4, 3), shape(7))
        assertEquals(listOf(4, 4), shape(8))
        assertEquals(listOf(4, 4, 2), shape(10))
        // küçük kutular yatayda satırda 6'ya kadar
        assertEquals(listOf(6), fullscreenPlan(List(6) { S }, landscape = true).rows.map { it.size })
    }

    @Test fun portraitRespectsOrderAndSizes() {
        // Büyük her yerde olabilir; sıra korunur, Büyük satırı iki kat yükseklikte
        val sz = listOf(M, M, L, S, S, S, M)
        val p = fullscreenPlan(sz, landscape = false)
        assertEquals(listOf(listOf(0, 1), listOf(2), listOf(3, 4, 5), listOf(6)), p.rows)
        assertEquals(listOf(1f, 2f, 1f, 1f), p.rows.map { r -> rowWeight(r.map { sz[it] }) })
        assertEquals(1, p.corner)                                       // ekranın sağ üstü: ilk satırın son kutusu
        assertTrue(p.side.isEmpty())
    }

    @Test fun landscapeLargeOnLeftOthersRight() {
        val sz = listOf(M, L, S, L, M, S)
        val p = fullscreenPlan(sz, landscape = true)
        assertEquals(listOf(1, 3), p.side)
        assertEquals(listOf(listOf(0, 2), listOf(4, 5)), p.rows)
        assertEquals(1, p.corner)                                       // ilk Büyük kutu (sol üst)
        // yalnızca Büyük: yan yana
        assertEquals(FullscreenPlan(emptyList(), listOf(listOf(0, 1)), 1), fullscreenPlan(listOf(L, L), landscape = true))
        assertEquals(FullscreenPlan(emptyList(), listOf(listOf(0)), 0), fullscreenPlan(listOf(L), landscape = true))
    }

    @Test fun planCoversEveryTileOnceAndCornerIsValid() {
        val all = listOf(L, M, S)
        val rnd = java.util.Random(7)
        repeat(500) {
            val n = rnd.nextInt(16)
            val sz = List(n) { all[rnd.nextInt(3)] }
            for (land in listOf(true, false)) {
                val p = fullscreenPlan(sz, land)
                val used = p.side + p.rows.flatten()
                assertEquals("$sz", (0 until n).toSet(), used.toSet())
                assertEquals("$sz", n, used.size)
                if (n == 0) assertNull(p.corner) else assertTrue(p.corner!! in used)
                // yan sütun yalnızca yatayda ve yalnızca Büyüklerle; satırlar sırayı korur
                assertTrue(p.side.all { sz[it] == L } && (p.side.isEmpty() || land))
                assertEquals(p.rows.flatten().sorted(), p.rows.flatten())
                val cap = if (land && p.side.isEmpty()) 12 else 6
                p.rows.forEach { r -> assertTrue("$sz", r.sumOf { sz[it].units } <= cap) }
            }
        }
    }

    @Test fun emptyPlan() {
        assertEquals(FullscreenPlan(emptyList(), emptyList(), null), fullscreenPlan(emptyList(), landscape = true))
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

    // Hata: birimin 12 dp alt sınırı hesaba katılmadığından dar (Küçük) kutuda birim kesiliyordu ("km/s" → "km/").
    @Test fun fullscreenValueAndUnitFitWidth() {
        for (w in listOf(72f, 96f, 140f, 300f, 600f)) for ((n, u) in listOf(3 to 4, 6 to 2, 5 to 2, 1 to 0, 4 to 4)) {
            val s = fullscreenValueSize(w, 1000f, n, u)
            val need = n * 0.62f * s + if (u == 0) 0f else 6f + u * 0.55f * maxOf(12f, 0.3f * s)
            if (s > 14f + 1e-3f) assertTrue("w=$w n=$n u=$u s=$s need=$need", need <= w + 1e-2f)
        }
        assertEquals(80f, fullscreenValueSize(1000f, 100f, 2, 2), 0.01f)       // yükseklik sınırlar
        assertEquals(14f, fullscreenValueSize(0f, 100f, 3, 2), 0.01f)
        assertEquals(200f, fullscreenValueSize(5000f, 5000f, 1, 0), 0.01f)
    }
}
