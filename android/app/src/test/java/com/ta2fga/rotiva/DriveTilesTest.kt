package com.ta2fga.rotiva

import com.ta2fga.rotiva.core.DEFAULT_DRIVE_TILES
import com.ta2fga.rotiva.core.DRIVE_CATEGORY
import com.ta2fga.rotiva.core.DRIVE_ITEMS
import com.ta2fga.rotiva.core.DRIVE_SPEED
import com.ta2fga.rotiva.core.Item
import com.ta2fga.rotiva.core.Status
import com.ta2fga.rotiva.core.buildCatalog
import com.ta2fga.rotiva.core.decodeTiles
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
}
