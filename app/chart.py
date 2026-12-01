"""Hız / devir / vites zaman grafiğinin ortak (Qt'siz) mantığı: seri seçimi, ölçek ve eksen işaretleri.

Masaüstü sürüş grafiği (ui/page_drive.TripChart) ve HTML rapor (report._svg_chart) birlikte kullanır;
Android tarafındaki karşılığı core/Chart.kt (SpeedSeries, effectiveSeries, seriesTicks).
"""
from __future__ import annotations

import math

# sıra önemli: Y ekseni görünen ilk serinin (Hız > Devir > Vites) ölçeğini gösterir
CHART_SERIES = ("speed", "rpm", "gear")
SERIES_LABEL = {"speed": "Hız", "rpm": "Devir", "gear": "Vites"}
SERIES_UNIT = {"speed": "km/s", "rpm": "d/dk", "gear": "vites"}
# varsayılan: Hız + Vites (devir ayrı ölçekte çizildiği için en çok kalabalık yapan seri o)
DEFAULT_CHART_SERIES = ("speed", "gear")


def series_caption(key: str) -> str:
    """Düğme/lejant metni: 'Hız (km/s)', 'Devir (d/dk)', 'Vites'."""
    return SERIES_LABEL[key] if key == "gear" else f"{SERIES_LABEL[key]} ({SERIES_UNIT[key]})"


def normalize_series(sel) -> list:
    """Geçerli anahtarlar, sabit sırada; boş/bozuk değer varsayılana döner."""
    try:
        s = {str(k) for k in (sel or [])}
    except TypeError:
        s = set()
    v = [k for k in CHART_SERIES if k in s]
    return v or list(DEFAULT_CHART_SERIES)


def series_value(key: str, s):
    return getattr(s, key, None)


def series_with_data(samples) -> set:
    """En az bir değeri olan seriler (ör. vites tahmini yoksa 'gear' yoktur)."""
    return {k for k in CHART_SERIES if any(series_value(k, s) is not None for s in samples)}


def effective_series(selected, available) -> list:
    """Çizilecek seriler: seçimin verisi olan kısmı; hiçbiri yoksa verisi olan ilk seri (boş grafik olmaz)."""
    v = [k for k in CHART_SERIES if k in set(selected) and k in available]
    if v:
        return v
    first = next((k for k in CHART_SERIES if k in available), None)
    return [first] if first else normalize_series(selected)


def toggle_series(selected, key: str, available=None) -> list:
    """Seri aç/kapat. Görünen son seri kapatılamaz; bu sürüşte verisi olmayan ama seçili seriler korunur."""
    avail = set(CHART_SERIES) if available is None else set(available)
    cur = effective_series(selected, avail)
    if key in cur:
        nxt = [k for k in cur if k != key] if len(cur) > 1 else cur
    else:
        nxt = cur + [key]
    keep = [k for k in selected if k not in avail]
    return normalize_series(set(nxt) | set(keep))


def nice_ticks(lo: float, hi: float, target: int = 5):
    """[lo, hi] için adımı 1/2/5 x 10^n olan işaretler: (değerler, adım, yuvarlak üst sınır)."""
    if hi - lo < 1e-9:
        lo, hi = lo - 0.5, hi + 0.5
    raw = (hi - lo) / max(1, target)
    mag = 10 ** math.floor(math.log10(raw))
    norm = raw / mag
    step = mag * (1 if norm <= 1 else 2 if norm <= 2 else 5 if norm <= 5 else 10)
    top = math.ceil(hi / step - 1e-9) * step
    first = math.ceil(lo / step - 1e-9) * step
    vals, v = [], first
    while v <= top + step * 1e-9:
        vals.append(round(v / step) * step)
        v += step
    return vals, step, top


def series_top(key: str, samples) -> float:
    vals = [series_value(key, s) for s in samples]
    vals = [v for v in vals if v is not None]
    if key == "speed":
        return max(60.0, max(vals, default=0.0))
    if key == "rpm":
        return max(4000.0, max(vals, default=0.0))
    return max(6.0, max(vals, default=0) + 1.0)          # 4..7 vites


def series_scale(key: str, samples):
    """(üst sınır, işaretler): her seri kendi 0..üst ölçeğinde çizilir; eksen ilk görünen serininkidir."""
    top = series_top(key, samples)
    vals, _step, nice_top = nice_ticks(0.0, top, int(top) if key == "gear" else 4)
    return nice_top, vals


def axis_series(visible) -> str:
    return next((k for k in CHART_SERIES if k in set(visible)), "speed")


def fmt_tick(v: float) -> str:
    return f"{v:.0f}" if abs(v - round(v)) < 1e-6 else f"{v:.1f}"
