"""Hız / devir / vites grafiği: seri aç/kapat mantığı, HTML rapordaki CSS düğmeleri ve kalıcı ayar."""
import os
import re
import sys
import tempfile
import unittest

os.environ.setdefault("QT_QPA_PLATFORM", "offscreen")
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

from app import report                                       # noqa: E402
from app.chart import (DEFAULT_CHART_SERIES, axis_series, effective_series, nice_ticks, normalize_series,  # noqa: E402
                       series_scale, series_with_data, toggle_series)
from app.scoring import Sample                               # noqa: E402
from app.settings import Settings                            # noqa: E402


def samples(n=120, gear=True, rpm=True):
    return [Sample(t=1000.0 + i, speed=float(i % 90), rpm=(900.0 + 20 * i) if rpm else None,
                   gear=(1 + i // 30) if gear else None) for i in range(n)]


def checked(html):
    return {m for m in re.findall(r"<input type='checkbox' class='tc-in' id='tc-(\w+)' checked", html)}


class SeriesLogicTest(unittest.TestCase):
    def test_normalize(self):
        self.assertEqual(normalize_series(None), list(DEFAULT_CHART_SERIES))
        self.assertEqual(normalize_series([]), ["speed", "gear"])
        self.assertEqual(normalize_series(["gear", "x", "rpm"]), ["rpm", "gear"])
        self.assertEqual(normalize_series(5), ["speed", "gear"])

    def test_toggle_keeps_last(self):
        self.assertEqual(toggle_series(["speed", "gear"], "rpm"), ["speed", "rpm", "gear"])
        self.assertEqual(toggle_series(["speed", "gear"], "speed"), ["gear"])
        self.assertEqual(toggle_series(["gear"], "gear"), ["gear"])          # son seri kapanmaz

    def test_unavailable_series(self):
        S = samples(gear=False)
        self.assertEqual(series_with_data(S), {"speed", "rpm"})
        self.assertEqual(effective_series(["gear"], series_with_data(S)), ["speed"])   # boş grafik yok
        # verisi olmayan seçili seri korunur (sonraki vitesli sürüşte yine açık gelsin)
        self.assertEqual(toggle_series(["speed", "gear"], "rpm", {"speed", "rpm"}), ["speed", "rpm", "gear"])

    def test_axis_and_scale(self):
        self.assertEqual(axis_series(["rpm", "gear"]), "rpm")
        self.assertEqual(axis_series(["gear"]), "gear")
        top, ticks = series_scale("gear", samples())
        self.assertEqual(ticks, [0, 1, 2, 3, 4, 5, 6])
        self.assertEqual(top, 6)
        top, ticks = series_scale("rpm", samples())
        self.assertGreaterEqual(top, 900 + 20 * 119)
        self.assertEqual(ticks[0], 0)
        self.assertEqual(nice_ticks(0, 160, 4)[1], 50)


class HtmlChartTest(unittest.TestCase):
    def test_default_state(self):
        html = report._svg_chart(samples(), [])
        self.assertEqual(checked(html), {"speed", "gear"})                  # Devir varsayılan kapalı
        for k in ("speed", "rpm", "gear"):
            self.assertIn(f"<label for='tc-{k}'", html)
            self.assertIn(f"class='tc-s tc-s-{k}'", html)
            self.assertIn(f"class='tc-ax tc-ax-{k}'", html)
        self.assertNotIn("<script", html)                                    # yalnız CSS
        self.assertIn("#tc-rpm:not(:checked)~svg .tc-s-rpm{display:none}", html)
        self.assertIn("#tc-speed:not(:checked)~#tc-rpm:checked~svg .tc-ax-rpm{display:inline}", html)
        self.assertIn(">km/s</text>", html)
        self.assertIn(">d/dk</text>", html)

    def test_visible_param_and_no_data(self):
        html = report._svg_chart(samples(), [], visible=["rpm"])
        self.assertEqual(checked(html), {"rpm"})
        html = report._svg_chart(samples(gear=False), [], visible=["gear"])
        self.assertEqual(checked(html), {"speed"})
        self.assertIn("id='tc-gear' disabled", html)
        self.assertIn("Vites - veri yok", html)

    def test_trip_html(self):
        j = {"start_ts": 1000.0, "metrics": {}, "events": [{"t": 10, "type": "harsh_brake", "label": "Sert fren",
                                                             "text": "x"}]}
        html = report.build_trip_html(j, samples(), visible=["speed", "rpm"])
        self.assertEqual(checked(html), {"speed", "rpm"})
        self.assertIn("Sert fren", html)
        self.assertIn("Kesikli çizgi: olay", html)


    def test_print_keeps_legend_with_chart(self):
        # yazdırırken düğmeler (seçili durum) grafikten ayrı sayfaya düşmesin, renkleri korunsun
        css = report.toggle_css()
        self.assertIn(".tchart{break-inside:avoid;page-break-inside:avoid;", css)
        self.assertIn("print-color-adjust:exact", css)


class SettingsTest(unittest.TestCase):
    def test_persist(self):
        p = os.path.join(tempfile.mkdtemp(), "settings.json")
        s = Settings(p)
        self.assertEqual(s.chart_series, ["speed", "gear"])
        s.set_chart_series(["gear", "rpm"])
        self.assertEqual(Settings(p).chart_series, ["rpm", "gear"])
        s.set_chart_series([])
        self.assertEqual(Settings(p).chart_series, ["speed", "gear"])
        s.put("chart_series", "bozuk")
        self.assertEqual(Settings(p).chart_series, ["speed", "gear"])


class TripChartWidgetTest(unittest.TestCase):
    def test_toggles(self):
        from PySide6.QtWidgets import QApplication
        app = QApplication.instance() or QApplication([])
        from app.ui import theme
        theme.apply(theme.DEFAULT_THEME)
        from app.ui.page_drive import SeriesToggles, TripChart
        got = []
        t = SeriesToggles(["speed", "gear"], got.append)
        c = TripChart(["speed", "gear"])
        c.set_data(samples(), [])
        self.assertFalse(t.boxes["rpm"].isChecked())
        t.boxes["rpm"].setChecked(True)
        self.assertEqual(got[-1], ["speed", "rpm", "gear"])
        t.boxes["speed"].setChecked(False)
        t.boxes["gear"].setChecked(False)
        self.assertEqual(got[-1], ["rpm"])
        t.boxes["rpm"].setChecked(False)                                     # son seri kapanmaz
        self.assertTrue(t.boxes["rpm"].isChecked())
        self.assertEqual(got[-1], ["rpm"])
        t.set_available({"speed", "rpm"})
        self.assertFalse(t.boxes["gear"].isEnabled())
        c.set_visible(["gear"])
        c.set_data(samples(gear=False), [])
        self.assertEqual(c.shown(), ["speed"])
        c.resize(600, 260)
        c.grab()                                                             # çizim çökmez


if __name__ == "__main__":
    unittest.main()
