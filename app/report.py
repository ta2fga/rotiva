"""HTML / PDF tanı raporu."""
from __future__ import annotations

from datetime import datetime
from html import escape

from . import APP_NAME, APP_VERSION, APP_VEHICLE
from .chart import (CHART_SERIES, SERIES_LABEL, SERIES_UNIT, effective_series, fmt_tick, normalize_series,
                    series_caption, series_scale, series_value, series_with_data)

CSS = """body{font-family:Segoe UI,Arial,sans-serif;color:#1d2433;margin:24px}
h1{color:#1f6feb;margin-bottom:0}h2{border-bottom:2px solid #1f6feb;padding-bottom:4px;margin-top:26px;color:#1d2433}
table{border-collapse:collapse;width:100%}th,td{border:1px solid #c9d1de;padding:6px 8px;text-align:left;font-size:13px}
th{background:#eaf1fd}.muted{color:#6b7587;font-size:12px}.ok{color:#1a7f37}.crit{color:#cf222e}"""


def _table(headers, rows):
    if not rows:
        return "<p class='muted'>Kayıt yok.</p>"
    h = "".join(f"<th>{escape(x)}</th>" for x in headers)
    b = "".join("<tr>" + "".join(f"<td>{escape(str(c))}</td>" for c in r) + "</tr>" for r in rows)
    return f"<table><tr>{h}</tr>{b}</table>"


def build_html(info: dict, dtcs: list, snapshot: list, meta: dict, notes: str = "") -> str:
    """dtcs: [(kod, tür, ecu, açıklama)], snapshot: [(ad, değer, birim)]"""
    meta_rows = [(k, v) for k, v in meta.items() if v]
    crit = "<p class='crit'><b>%d arıza kodu bulundu.</b></p>" % len(dtcs) if dtcs else \
        "<p class='ok'><b>Kayıtlı arıza kodu bulunamadı.</b></p>"
    return f"""<html><head><meta charset="utf-8"><style>{CSS}</style></head><body>
<h1>{escape(APP_NAME)} - Tanı Raporu</h1>
<p class="muted">{escape(APP_VEHICLE)} &middot; {datetime.now():%d.%m.%Y %H:%M} &middot; Sürüm {APP_VERSION}</p>
<h2>Araç / Müşteri</h2>{_table(["Alan", "Değer"], meta_rows)}
<h2>Araç Bilgisi</h2>{_table(["Alan", "Değer"], list(info.items()))}
<h2>Arıza Kodları</h2>{crit}{_table(["Kod", "Tür", "ECU", "Açıklama"], dtcs)}
<h2>Canlı Veri Anlık Görüntüsü</h2>{_table(["Değer", "Ölçüm", "Birim"], snapshot)}
<h2>Notlar</h2><p>{escape(notes).replace(chr(10), "<br>") or "-"}</p>
<p class="muted">Bu rapor otomatik üretilmiştir; teşhis niyetine yetkili servis değerlendirmesi gerekir.</p>
</body></html>"""


SERIES_COLORS = {"speed": "#1f6feb", "rpm": "#e8710a", "gear": "#1a7f37"}


def toggle_css(prefix: str = "tc") -> str:
    """Yalnız CSS ile seri aç/kapat (JS gerekmez; yazdırma/PDF o anki seçimi gösterir).
    Gizli onay kutuları grafikten önce gelir; '~' kardeş seçicisiyle seriler ve eksen gösterilir/gizlenir.
    Y ekseni görünen ilk serinin (Hız > Devir > Vites) ölçeğidir. Android core/Report.kt ile aynı yapı."""
    i = {k: f"#{prefix}-{k}" for k in CHART_SERIES}
    rules = [
        ".tc-in{position:absolute;opacity:0;width:1px;height:1px;margin:0;pointer-events:none}",
        ".tc-legend{display:flex;flex-wrap:wrap;gap:8px;align-items:center;margin:8px 0}",
        ".tc-cap{font-size:13px;opacity:.75}",
        ".tc-l{display:inline-flex;align-items:center;gap:6px;padding:5px 12px;border:1.5px solid var(--c);"
        "border-radius:16px;cursor:pointer;font-size:13px;font-weight:600;opacity:.6;user-select:none;"
        "-webkit-user-select:none}",
        ".tc-l::before{content:'';display:inline-block;width:14px;height:14px;line-height:12px;text-align:center;"
        "font-size:11px;border:2px solid var(--c);border-radius:4px;box-sizing:border-box;color:#fff}",
        ".tc-l.tc-off{opacity:.35;cursor:default;border-style:dashed}",
        ".tc-ev{font-size:12px;opacity:.75}",
        ".tc-ax,.tc-none{display:none}",
        ".tchart{break-inside:avoid;page-break-inside:avoid;-webkit-print-color-adjust:exact;print-color-adjust:exact}",
    ]
    for k in CHART_SERIES:
        rules += [
            f"{i[k]}:checked~.tc-legend .tc-l-{k}{{opacity:1;color:var(--c)}}",
            f"{i[k]}:checked~.tc-legend .tc-l-{k}::before{{content:'\\2713';background:var(--c)}}",
            f"{i[k]}:focus-visible~.tc-legend .tc-l-{k}{{outline:2px solid var(--c);outline-offset:2px}}",
            f"{i[k]}:not(:checked)~svg .tc-s-{k}{{display:none}}",
        ]
    sp, rp, gr = i["speed"], i["rpm"], i["gear"]
    rules += [
        f"{sp}:checked~svg .tc-ax-speed{{display:inline}}",
        f"{sp}:not(:checked)~{rp}:checked~svg .tc-ax-rpm{{display:inline}}",
        f"{sp}:not(:checked)~{rp}:not(:checked)~{gr}:checked~svg .tc-ax-gear{{display:inline}}",
        f"{sp}:not(:checked)~{rp}:not(:checked)~{gr}:not(:checked)~svg .tc-none{{display:inline}}",
    ]
    return "".join(rules)


def _svg_chart(samples, events, w=860, h=260, visible=None, prefix="tc") -> str:
    """Hız / devir / vites (basamaklı) + olay çizgileri; bağımsız SVG ve üstünde seri aç/kapat düğmeleri.
    visible: başlangıçta açık seriler (varsayılan Hız + Vites); verisi olmayan seri devre dışıdır."""
    if len(samples) < 2:
        return "<p class='muted'>Grafik verisi yok.</p>"
    avail = series_with_data(samples)
    shown = effective_series(normalize_series(visible), avail)
    t0, span = samples[0].t, max(samples[-1].t - samples[0].t, 1.0)
    L, T, R, B = 46, 22, 12, 24
    pw, ph = w - L - R, h - T - B
    X = lambda t: L + pw * (t - t0) / span                       # noqa: E731
    Y = lambda v, m: T + ph - ph * max(0.0, min(1.0, v / m))     # noqa: E731
    scale = {k: series_scale(k, samples) for k in CHART_SERIES}

    def line(key, step=False):
        vmax = scale[key][0]
        segs, pts, last = [], [], None
        for s in samples:
            v = series_value(key, s)
            if v is None:
                if len(pts) > 1:
                    segs.append(pts)
                pts, last = [], None
                continue
            x, y = X(s.t), Y(v, vmax)
            if step and last is not None:
                pts.append(f"{x:.1f},{last:.1f}")
            pts.append(f"{x:.1f},{y:.1f}")
            last = y
        if len(pts) > 1:
            segs.append(pts)
        wd = "2" if key == "speed" else "1.6"
        return (f"<g class='tc-s tc-s-{key}'>" + "".join(
            f"<polyline fill='none' stroke='{SERIES_COLORS[key]}' stroke-width='{wd}' stroke-linejoin='round' "
            f"points='{' '.join(p)}'/>" for p in segs) + "</g>")

    def axis(key):
        top, ticks = scale[key]
        out = [f"<g class='tc-ax tc-ax-{key}'>"]
        for v in ticks:
            y = Y(v, top)
            out.append(f"<line x1='{L}' x2='{L + pw}' y1='{y:.1f}' y2='{y:.1f}' stroke='#dde3ec'/>"
                       f"<text x='{L - 5}' y='{y + 4:.1f}' text-anchor='end' font-size='11' fill='#6b7587'>"
                       f"{fmt_tick(v)}</text>")
        out.append(f"<text x='{L - 5}' y='{T - 8}' text-anchor='end' font-size='11' font-weight='600' "
                   f"fill='{SERIES_COLORS[key]}'>{SERIES_UNIT[key]}</text></g>")
        return "".join(out)
    ev = "".join(
        f"<line x1='{X(t0 + e['t']):.1f}' x2='{X(t0 + e['t']):.1f}' y1='{T}' y2='{T + ph}' stroke='"
        f"{'#cf222e' if e['type'] in ('harsh_accel', 'harsh_brake', 'over_rev', 'cold_abuse') else '#b45309'}' "
        f"stroke-dasharray='3 3'><title>{escape(e['label'])}: {escape(e['text'])}</title></line>" for e in events)
    inputs = "".join(
        f"<input type='checkbox' class='tc-in' id='{prefix}-{k}'{' checked' if k in shown else ''}"
        f"{'' if k in avail else ' disabled'} aria-label='{SERIES_LABEL[k]}'>" for k in CHART_SERIES)
    labels = "".join(
        f"<label for='{prefix}-{k}' class='tc-l tc-l-{k}{'' if k in avail else ' tc-off'}' "
        f"style='--c:{SERIES_COLORS[k]}'>{series_caption(k)}{'' if k in avail else ' - veri yok'}"
        "</label>" for k in CHART_SERIES)
    return (f"<div class='tchart'><style>{toggle_css(prefix)}</style>{inputs}"
            f"<div class='tc-legend'><span class='tc-cap'>Göster:</span>{labels}"
            "<span class='tc-ev'>Kesikli çizgi: olay</span></div>"
            f"<svg xmlns='http://www.w3.org/2000/svg' width='{w}' height='{h}' viewBox='0 0 {w} {h}' "
            "style='background:#f5f7fa;max-width:100%;height:auto'>"
            + "".join(axis(k) for k in CHART_SERIES)
            + f"<rect x='{L}' y='{T}' width='{pw}' height='{ph}' fill='none' stroke='#c9d1de'/>"
            + line("rpm") + line("speed") + line("gear", True) + ev
            + f"<text class='tc-none' x='{L + pw / 2:.0f}' y='{T + ph / 2:.0f}' text-anchor='middle' font-size='13' "
            "fill='#6b7587'>Göstermek için yukarıdan bir değer seçin</text>"
            f"<text x='{L}' y='{h - 6}' font-size='11' fill='#6b7587'>0</text>"
            f"<text x='{w - R}' y='{h - 6}' text-anchor='end' font-size='11' fill='#6b7587'>{int(span // 60)} dk</text>"
            "</svg></div>"
            "<p class='muted'>Değerleri yukarıdaki düğmelerle açıp kapatabilirsiniz; her değer kendi ölçeğinde "
            "çizilir, sol eksen ilk açık değerin (Hız &gt; Devir &gt; Vites) ölçeğidir. Vites tahminidir.</p>")


def build_trip_html(j: dict, samples: list, visible=None) -> str:
    """Sürüş raporu. j: trip özet sözlüğü (puan, alt puanlar, olaylar, ipuçları).
    visible: grafikte başlangıçta açık seriler (uygulamadaki son seçim; varsayılan Hız + Vites)."""
    m = j.get("metrics", {})
    subs = [(k, v) for k, v in j.get("subs", {}).items()]
    tips = "".join(f"<li class='{'ok' if t['kind'] == 'good' else ''}'>{escape(t['text'])}</li>"
                   for t in j.get("tips", []))
    ev = [(f"{e['t']:.0f} sn", e["label"], e["text"]) for e in j.get("events", [])]
    when = datetime.fromtimestamp(j["start_ts"])
    rt = j.get("ratios") or []
    cnt = j.get("gear_counts") or []          # uzunluğu oranlarla aynı olmayabilir (eski/yarışlı kayıt): eksik = tahmin
    ratios = ", ".join(f"{i + 1}. vites {r:.1f}{'' if i < len(cnt) and cnt[i] >= 40 else ' (tahmin)'}"
                       for i, r in enumerate(rt))
    return f"""<html><head><meta charset="utf-8"><style>{CSS}</style></head><body>
<h1>{escape(APP_NAME)} - Sürüş Raporu</h1>
<p class="muted">{escape(APP_VEHICLE)} &middot; {when:%d.%m.%Y %H:%M} &middot; Sürüm {APP_VERSION}</p>
<h2>Özet</h2>
{_table(["Puan", "Süre", "Mesafe", "Ort. hız", "En yüksek hız", "Rölanti payı"],
        [(j.get("total", "-"), f"{m.get('duration_s', 0) / 60:.0f} dk", f"{m.get('distance_km', 0):.1f} km",
          f"{m.get('avg_speed', 0):.0f} km/s", f"{m.get('max_speed', 0):.0f} km/s",
          f"%{m.get('idle_share', 0) * 100:.0f}")])}
<h2>Alt puanlar</h2>{_table(["Başlık", "Puan"], subs)}
<h2>Koçluk ipuçları</h2><ul>{tips or "<li>-</li>"}</ul>
<h2>Grafik</h2>{_svg_chart(samples, j.get("events", []), visible=visible)}
<h2>Olaylar</h2>{_table(["Zaman", "Olay", "Ayrıntı"], ev)}
<p class="muted">Vites oranları (km/s / 1000 d/dk): {escape(ratios)}. Vites bilgisi araçtan okunmaz; devir/hız oranından tahmin edilir.</p>
<p class="muted">Bu rapor otomatik üretilmiştir. Sürüş sırasında uygulamayı kullanmayın.</p>
</body></html>"""


def save_html(path: str, html: str):
    with open(path, "w", encoding="utf-8") as f:
        f.write(html)


def save_pdf(path: str, html: str):
    from PySide6.QtGui import QTextDocument, QPdfWriter, QPageSize
    doc = QTextDocument()
    doc.setHtml(html)
    w = QPdfWriter(path)
    w.setPageSize(QPageSize(QPageSize.A4))
    doc.print_(w)
