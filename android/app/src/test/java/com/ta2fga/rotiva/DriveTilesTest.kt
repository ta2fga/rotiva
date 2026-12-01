package com.ta2fga.rotiva

import com.ta2fga.rotiva.core.DEFAULT_DRIVE_TILES
import com.ta2fga.rotiva.core.DRIVE_CATEGORY
import com.ta2fga.rotiva.core.DRIVE_ITEMS
import com.ta2fga.rotiva.core.DRIVE_SPEED
import com.ta2fga.rotiva.core.Item
import com.ta2fga.rotiva.core.Status
import com.ta2fga.rotiva.core.buildCatalog
import com.ta2fga.rotiva.core.GRID_UNITS
import com.ta2fga.rotiva.core.TileSize
import com.ta2fga.rotiva.core.decodeTileSizes
import com.ta2fga.rotiva.core.driveEditButtonDp
import com.ta2fga.rotiva.core.driveTileText
import com.ta2fga.rotiva.core.decodeTiles
import com.ta2fga.rotiva.core.defaultTileSize
import com.ta2fga.rotiva.core.driveValueSize
import com.ta2fga.rotiva.core.fitWidth
import com.ta2fga.rotiva.core.packTileRows
import com.ta2fga.rotiva.core.packTileRowsBalanced
import com.ta2fga.rotiva.core.pruneTileSizes
import com.ta2fga.rotiva.core.rowFractions
import com.ta2fga.rotiva.core.setTileSize
import com.ta2fga.rotiva.core.tileSize
import com.ta2fga.rotiva.core.driveCatalog
import com.ta2fga.rotiva.core.editTiles
import com.ta2fga.rotiva.core.encodeTiles
import com.ta2fga.rotiva.core.moveTile
import com.ta2fga.rotiva.core.removeTile
import com.ta2fga.rotiva.core.statusOf
import com.ta2fga.rotiva.core.toggleTile
import com.ta2fga.rotiva.service.Live
import com.ta2fga.rotiva.service.TripUi
import com.ta2fga.rotiva.service.driveValues
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class DriveTilesTest {
    private val phone = listOf(Item("g_vert", "Dikey Darbe", "g", "Telefon", 0.0, 2.0), Item("alt", "Yükseklik", "m", "Telefon", 0.0, 3000.0))
    private val catalog = driveCatalog(buildCatalog(null) + phone)
    private val known = catalog.map { it.key }.toSet()

    @Test fun defaultIsOldFixedDriveScreen() {
        assertEquals(listOf("drv_speed", "drv_rpm", "drv_gear", "drv_alt", "drv_grade", "drv_glong", "drv_glat"), DEFAULT_DRIVE_TILES)
        assertTrue(DEFAULT_DRIVE_TILES.all { it in known })
        assertEquals(DEFAULT_DRIVE_TILES, decodeTiles(null))
        assertEquals(DEFAULT_DRIVE_TILES, decodeTiles(null, known))
    }

    @Test fun encodeDecodeRoundTrip() {
        val l = listOf("drv_speed", "coolant", "g_vert", "trip_score")
        assertEquals(l, decodeTiles(encodeTiles(l), known))
        assertEquals("", encodeTiles(emptyList()))
        assertEquals(emptyList<String>(), decodeTiles(""))        // bilerek boşaltılmış liste varsayılana dönmez
    }

    @Test fun decodeIsRobust() {
        assertEquals(listOf("rpm", "load"), decodeTiles(" rpm, ,load,rpm,,", known))
        assertEquals(listOf("rpm"), decodeTiles("eski_anahtar,rpm,psa_yok", known))
        assertEquals(listOf("eski_anahtar", "rpm"), decodeTiles("eski_anahtar,rpm"))   // known yoksa süzme yok
    }

    @Test fun toggleAddsAtEndAndRemoves() {
        val a = toggleTile(listOf("a", "b"), "c")
        assertEquals(listOf("a", "b", "c"), a)
        assertEquals(listOf("a", "c"), toggleTile(a, "b"))
        assertEquals(listOf("b"), removeTile(listOf("a", "b"), "a"))
        assertEquals(listOf("a", "b"), removeTile(listOf("a", "b"), "x"))
    }

    @Test fun editIgnoresUnknownStoredKeys() {
        // Kayıtta eski sürümden kalmış bilinmeyen anahtar: son görünür kutu "arkaya al" ile görünmez anahtarla yer değiştirmemeli
        val stored = decodeTiles("drv_speed,eski_anahtar,drv_rpm,psa_yok")
        assertEquals(listOf("drv_rpm", "drv_speed"), editTiles(stored, known) { moveTile(it, "drv_speed", 1) })
        assertEquals(listOf("drv_speed", "drv_rpm"), editTiles(stored, known) { moveTile(it, "drv_rpm", 1) })
        assertEquals(listOf("drv_speed", "drv_rpm", "coolant"), editTiles(stored, known) { toggleTile(it, "coolant") })
        assertEquals(listOf("drv_speed"), editTiles(stored, known) { removeTile(it, "drv_rpm") })
    }

    @Test fun moveUpDownAndBounds() {
        val l = listOf("a", "b", "c")
        assertEquals(listOf("b", "a", "c"), moveTile(l, "b", -1))
        assertEquals(listOf("a", "c", "b"), moveTile(l, "b", 1))
        assertSame(l, moveTile(l, "a", -1))
        assertSame(l, moveTile(l, "c", 1))
        assertSame(l, moveTile(l, "zz", 1))
        assertEquals(listOf("c", "a", "b"), moveTile(l, "c", -5))
    }

    @Test fun catalogHasDriveItemsFirstThenPanomValues() {
        assertEquals(DRIVE_ITEMS.map { it.key }, catalog.take(DRIVE_ITEMS.size).map { it.key })
        assertTrue(DRIVE_ITEMS.all { it.category == DRIVE_CATEGORY })
        listOf("rpm", "speed", "load", "coolant", "atrv", "g_vert", "alt").forEach { assertTrue(it, it in known) }
        assertEquals(catalog.size, known.size)                       // anahtarlar tekil
        listOf("trip_dist", "trip_time", "trip_score").forEach { assertTrue(it in known) }
    }

    @Test fun driveValuesFromLiveAndTrip() {
        val live = Live(speed = 72.0, rpm = 2100.0, gear = 4, gearLabel = "4", alt = 812.0, grade = 3.5, gLong = 0.1, gLat = -0.2)
        val idle = driveValues(live, TripUi())
        assertEquals(72.0, idle[DRIVE_SPEED]!!, 0.0)
        assertEquals(4.0, idle["drv_gear"]!!, 0.0)
        assertEquals(-0.2, idle["drv_glat"]!!, 0.0)
        assertNull(idle["trip_dist"]); assertNull(idle["trip_score"])
        val on = driveValues(live, TripUi(active = true, distanceKm = 12.3, durationS = 125.0, score = 88))
        assertEquals(12.3, on["trip_dist"]!!, 0.0)
        assertEquals(2.0, on["trip_time"]!!, 0.0)
        assertEquals(88.0, on["trip_score"]!!, 0.0)
        assertTrue(driveValues(Live(), TripUi()).filterKeys { it != "drv_gear" }.values.all { it == null })
    }

    @Test fun thresholdsMatchOldDriveScreen() {
        val by = DRIVE_ITEMS.associateBy { it.key }
        assertEquals(Status.OK, statusOf(by.getValue("drv_rpm"), 3000.0))
        assertEquals(Status.CRIT, statusOf(by.getValue("drv_rpm"), 3600.0))
        assertEquals(Status.CRIT, statusOf(by.getValue("drv_glat"), -0.4))
        assertEquals(Status.CRIT, statusOf(by.getValue("drv_glat"), 0.4))
        assertEquals(Status.OK, statusOf(by.getValue("drv_glat"), 0.2))
        assertEquals(Status.NONE, statusOf(by.getValue("drv_alt"), null))
        assertEquals(Status.WARN, statusOf(by.getValue("trip_score"), 70.0))
        assertEquals(Status.CRIT, statusOf(by.getValue("trip_score"), 50.0))
        assertEquals(Status.OK, statusOf(by.getValue("trip_score"), 80.0))
    }

    // ------------------------------------------------------------------ kutu boyları
    @Test fun defaultSizesReproduceOldLayout() {
        // eski ekran: hız tam genişlik, diğerleri 2 sütun
        assertEquals(TileSize.L, defaultTileSize(DRIVE_SPEED))
        assertTrue(DEFAULT_DRIVE_TILES.drop(1).all { defaultTileSize(it) == TileSize.M })
        val units = DEFAULT_DRIVE_TILES.map { tileSize(it, emptyMap()).units }
        assertEquals(listOf(listOf(0), listOf(1, 2), listOf(3, 4), listOf(5, 6)), packTileRows(units))
        // eski yazı boyları: hız 120, 6 diğer kutu → 40; 2 → 56; 4 → 48; 7+ → 34
        assertEquals(120f, driveValueSize(TileSize.L, 6), 0f)
        assertEquals(40f, driveValueSize(TileSize.M, 6), 0f)
        assertEquals(56f, driveValueSize(TileSize.M, 2), 0f)
        assertEquals(48f, driveValueSize(TileSize.M, 4), 0f)
        assertEquals(34f, driveValueSize(TileSize.M, 9), 0f)
        assertTrue(driveValueSize(TileSize.S, 6) < driveValueSize(TileSize.M, 6))
    }

    @Test fun oldEncodingDecodesToDefaultSizes() {
        val raw = "drv_speed,drv_rpm,drv_gear"                       // eski sürümün kaydı
        assertEquals(listOf("drv_speed", "drv_rpm", "drv_gear"), decodeTiles(raw, known))
        assertEquals(emptyMap<String, TileSize>(), decodeTileSizes(raw, known))
        assertEquals(emptyMap<String, TileSize>(), decodeTileSizes(null))
        // boy seçilmemişse yeni kayıt eskisiyle birebir aynı
        assertEquals(raw, encodeTiles(decodeTiles(raw, known), decodeTileSizes(raw, known)))
        assertEquals(encodeTiles(DEFAULT_DRIVE_TILES), encodeTiles(DEFAULT_DRIVE_TILES, emptyMap()))
    }

    @Test fun sizesRoundTrip() {
        val tiles = listOf("drv_rpm", "drv_speed", "coolant", "drv_gear")
        val sizes = mapOf("drv_rpm" to TileSize.L, "drv_speed" to TileSize.S, "drv_gear" to TileSize.S)
        val raw = encodeTiles(tiles, sizes)
        assertEquals("drv_rpm:L,drv_speed:S,coolant,drv_gear:S", raw)
        assertEquals(tiles, decodeTiles(raw, known))
        assertEquals(sizes, decodeTileSizes(raw, known))
        // varsayılana eşit boy yazılmaz
        assertEquals("drv_speed,drv_rpm", encodeTiles(listOf("drv_speed", "drv_rpm"), mapOf("drv_speed" to TileSize.L, "drv_rpm" to TileSize.M)))
    }

    @Test fun decodeSizesIsRobust() {
        val raw = " drv_rpm : s ,drv_gear:X,drv_alt:,eski:L,drv_rpm:L,drv_glat:M:L,drv_speed:l,,"
        assertEquals(listOf("drv_rpm", "drv_gear", "drv_alt", "drv_glat", "drv_speed"), decodeTiles(raw, known))
        // küçük harf kabul; bozuk/boş ek → varsayılan; tekrarda ilki; bilinmeyen anahtar atılır; varsayılana eşitler tutulmaz
        assertEquals(mapOf("drv_rpm" to TileSize.S), decodeTileSizes(raw, known))
        assertEquals(mapOf("drv_rpm" to TileSize.S, "eski" to TileSize.L), decodeTileSizes(raw))
        assertNull(TileSize.ofCode("x")); assertEquals(TileSize.M, TileSize.ofCode(" m "))
    }

    @Test fun setAndPruneSizes() {
        var s = setTileSize(emptyMap(), "drv_rpm", TileSize.S)
        assertEquals(mapOf("drv_rpm" to TileSize.S), s)
        s = setTileSize(s, "drv_speed", TileSize.M)
        assertEquals(TileSize.M, tileSize("drv_speed", s))
        s = setTileSize(s, "drv_rpm", TileSize.M)                    // varsayılana dönünce kayıttan düşer
        assertEquals(mapOf("drv_speed" to TileSize.M), s)
        // listeden çıkan kutunun boyu unutulur
        assertEquals(emptyMap<String, TileSize>(), pruneTileSizes(listOf("drv_rpm"), s))
        assertEquals(mapOf("drv_speed" to TileSize.M), pruneTileSizes(listOf("drv_speed"), s + ("drv_rpm" to TileSize.M)))
        // döngü: Büyük → Orta → Küçük → Büyük
        assertEquals(TileSize.M, TileSize.L.next()); assertEquals(TileSize.S, TileSize.M.next()); assertEquals(TileSize.L, TileSize.S.next())
        assertEquals(listOf(6, 3, 2), TileSize.entries.map { it.units })
        assertEquals(listOf("Büyük", "Orta", "Küçük"), TileSize.entries.map { it.label })
    }

    @Test fun greedyRowPacking() {
        assertEquals(emptyList<List<Int>>(), packTileRows(emptyList()))
        assertEquals(listOf(listOf(0, 1, 2), listOf(3)), packTileRows(listOf(2, 2, 2, 2)))       // 3 küçük bir satır
        assertEquals(listOf(listOf(0, 1), listOf(2)), packTileRows(listOf(3, 2, 3)))            // O+K, sonraki O sığmaz
        assertEquals(listOf(listOf(0), listOf(1), listOf(2, 3)), packTileRows(listOf(3, 6, 2, 2)))
        assertEquals(listOf(listOf(0), listOf(1)), packTileRows(listOf(9, 0)))                  // taşan/sıfır birim sıkıştırılır
        // her satır sığar, sıra korunur
        val u = listOf(2, 3, 6, 2, 2, 2, 3, 3, 6, 2)
        val rows = packTileRows(u)
        assertEquals(u.indices.toList(), rows.flatten())
        rows.forEach { r -> assertTrue(r.sumOf { u[it] } <= GRID_UNITS) }
    }

    @Test fun incompleteRowIsStretchedWithoutGaps() {
        assertEquals(listOf(1f), rowFractions(listOf(3)))                  // tek orta kutu tam genişliğe
        assertEquals(listOf(0.5f, 0.5f), rowFractions(listOf(2, 2)))
        assertEquals(listOf(0.6f, 0.4f), rowFractions(listOf(3, 2)))       // oran korunur
        assertEquals(listOf(0.5f, 0.5f), rowFractions(listOf(3, 3)))       // tam satır değişmez
        listOf(listOf(2), listOf(2, 3), listOf(2, 2, 2), listOf(6)).forEach { assertEquals(1f, rowFractions(it).sum(), 1e-5f) }
    }

    @Test fun balancedPackingKeepsRowCount() {
        assertEquals(listOf(listOf(0, 1), listOf(2, 3)), packTileRowsBalanced(listOf(2, 2, 2, 2), 6))
        assertEquals(listOf(listOf(0, 1, 2), listOf(3, 4, 5)), packTileRowsBalanced(List(6) { 3 }, 12))
        assertEquals(listOf(listOf(0), listOf(1, 2)), packTileRowsBalanced(listOf(6, 3, 3), 6))
        assertEquals(emptyList<List<Int>>(), packTileRowsBalanced(emptyList(), 6))
    }

    @Test fun fitWidthShrinksLongText() {
        assertEquals(40f, fitWidth(40f, 300f, 4f), 0f)
        assertEquals(100f / (4 * 0.6f), fitWidth(120f, 100f, 4f), 1e-4f)
        assertEquals(14f, fitWidth(40f, 10f, 4f), 0f)
        assertEquals(14f, fitWidth(40f, -5f, 4f), 0f)
    }

    // Hata: sığdırma dp ile yapılıp sp olarak kullanılıyordu; sistem yazı ölçeği 1,3 iken Küçük kutuda değer + birim
    // taşıyor, birim iki satıra kırılıyordu ("d/" + "dk"). 320 dp telefonda Küçük kutuda birim kesiliyordu ("d/c").
    @Test fun valueAndUnitFitWithFontScale() {
        for (fs in listOf(1f, 1.3f, 2f)) for (inner in listOf(64f, 94f, 150f, 330f)) for (sz in TileSize.entries)
            for ((ref, uc) in listOf(4 to 4, 5 to 2, 3 to 4, 1 to 0)) {
                val t = driveTileText(sz, 6, inner, refChars = ref, unitChars = uc, fontScale = fs)
                val valueDp = t.valueSp * fs
                val unitDp = if (uc == 0) 0f else 8f + uc * t.unitSp * fs * 0.6f
                if (valueDp > 12f * fs + 1e-3f) assertTrue("fs=$fs inner=$inner $sz $ref/$uc $t", valueDp * 0.6f * ref + unitDp <= inner + 1e-3f)
                assertTrue(t.valueSp <= (if (sz == TileSize.L) 120f else 56f) + 1e-3f)
            }
        // 320 dp telefon, Küçük kutu (iç ~64 dp): "4850 d/dk" sığar (küçük birimle)
        val t = driveTileText(TileSize.S, 9, 64f, 4, 4)
        assertEquals(12f, t.unitSp, 0f)
        assertTrue("$t", t.valueSp * 0.6f * 4 + 6f + 4 * 12f * 0.6f <= 64f)       // 2 dp pay hariç sığar (alt sınır 12)
        // geniş kutuda yazı ölçeği hedef boyu değiştirmez (sp aynı, ekranda ölçekle büyür)
        assertEquals(120f, driveTileText(TileSize.L, 6, 1000f, 3, 4, 1.3f).valueSp, 1e-3f)
        assertEquals(24f, driveTileText(TileSize.L, 6, 1000f, 3, 4, 1.3f).unitSp, 0f)
    }

    // Hata: 320 dp telefonda Küçük kutunun iç genişliği (~64 dp) iki 36 dp düğmeye yetmiyor, ikinci düğme 28 dp'ye
    // eziliyordu.
    @Test fun editButtonsNeverSqueezed() {
        for (inner in listOf(40f, 64f, 72f, 100f, 159f, 160f, 192f, 400f)) {
            val b = driveEditButtonDp(inner)
            assertTrue("inner=$inner b=$b", if (inner >= 4 * b) true else 2 * b <= inner + 1e-3f)
            assertTrue(b <= 48f)
        }
        assertEquals(48f, driveEditButtonDp(200f), 0f)
        assertEquals(36f, driveEditButtonDp(100f), 0f)
        assertEquals(32f, driveEditButtonDp(64f), 0f)
    }
}
