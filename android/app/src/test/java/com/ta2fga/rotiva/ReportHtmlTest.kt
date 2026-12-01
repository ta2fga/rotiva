package com.ta2fga.rotiva

import com.ta2fga.rotiva.core.*
import org.junit.Assert.*
import org.junit.Test

/** Paylaşılan HTML rapordaki hız/devir/vites grafiği: CSS ile seri aç/kapat düğmeleri. */
class ReportHtmlTest {
    private fun report(gear: Boolean = true): TripReport {
        val S = (0 until 300).map { i ->
            Sample(t = 1000.0 + i, speed = (i % 90).toDouble(), rpm = 900.0 + 8 * i, load = 30.0, coolant = 85.0,
                gear = if (gear) 1 + i / 60 else null)
        }
        return TripReport.build(S)
    }

    private fun checked(html: String): Set<String> =
        Regex("<input type=\"checkbox\" class=\"tc-in\" id=\"tc-(\\w+)\" checked").findAll(html).map { it.groupValues[1] }.toSet()

    @Test fun defaultShowsSpeedAndGear() {
        val html = reportHtml(report())
        assertEquals(setOf("speed", "gear"), checked(html))          // Devir varsayılan kapalı (uygulamayla aynı)
        for (k in listOf("speed", "rpm", "gear")) {
            assertTrue(k, html.contains("<label for=\"tc-$k\""))
            assertTrue(k, html.contains("class=\"tc-s tc-s-$k\""))
            assertTrue(k, html.contains("class=\"tc-ax tc-ax-$k\""))
        }
        assertFalse(html.contains("<script"))                          // yalnız CSS: JS kapalıyken ve yazdırırken de çalışır
        assertTrue(html.contains("#tc-rpm:not(:checked)~svg .tc-s-rpm{display:none}"))
        assertTrue(html.contains("#tc-speed:not(:checked)~#tc-rpm:checked~svg .tc-ax-rpm{display:inline}"))
        assertTrue(html.contains("#tc-speed:not(:checked)~#tc-rpm:not(:checked)~#tc-gear:checked~svg .tc-ax-gear{display:inline}"))
        assertTrue(html.contains(">km/s</text>") && html.contains(">dev/dk</text>") && html.contains(">vites</text>"))
        assertTrue(html.contains("Hız (km/s)") && html.contains("Devir (dev/dk)") && html.contains(">Vites</label>"))
    }

    @Test fun selectionIsCarriedIntoHtml() {
        assertEquals(setOf("rpm"), checked(reportHtml(report(), visible = setOf(SpeedSeries.RPM))))
        assertEquals(setOf("speed", "rpm", "gear"), checked(reportHtml(report(), visible = SpeedSeries.values().toSet())))
    }

    @Test fun seriesWithoutDataIsDisabled() {
        val html = reportHtml(report(gear = false), visible = setOf(SpeedSeries.GEAR))
        assertEquals(setOf("speed"), checked(html))                    // boş grafik yerine verisi olan ilk seri
        assertTrue(html.contains("id=\"tc-gear\" disabled"))
        assertTrue(html.contains("Vites - veri yok"))
    }

    @Test fun printKeepsLegendWithChart() {
        val css = seriesToggleCss()
        assertTrue(css.contains(".tchart{break-inside:avoid;page-break-inside:avoid;"))
        assertTrue(css.contains("print-color-adjust:exact"))
    }

    @Test fun cssKeyMatchesDesktop() {
        assertEquals(listOf("speed", "rpm", "gear"), SpeedSeries.values().map { it.key })
    }
}
