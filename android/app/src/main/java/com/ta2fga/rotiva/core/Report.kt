package com.ta2fga.rotiva.core

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Rapor verisi: puan, olaylar, ipuçları ve grafik serileri (uygulama içi çizim ve HTML dışa aktarım ortak kullanır). */
class TripReport(
    val samples: List<Sample>, val result: ScoreResult, val tips: List<Tip>,
    val startTs: Double, val endTs: Double,
) {
    val m get() = result.metrics
    /** (mesafe km, yükseklik m) */
    val altProfile: List<Pair<Double, Double>> by lazy {
        thin(samples.filter { it.alt != null }.map { it.dist / 1000 to it.alt!! }, 400)
    }
    val track: List<TrackPoint> by lazy {
        val t0 = samples.firstOrNull()?.t ?: 0.0
        thin(samples, 600).mapIndexed { i, s ->
            TrackPoint(i, s.t - t0, s.dist / 1000, s.alt, s.grade, s.lat, s.lon, s.speed, s.rpm, s.gear)
        }
    }

    /** Olay + konum (en yakın örneğin enlem/boylamı). */
    class EventPos(val event: Event, val lat: Double, val lon: Double)
    val eventPositions: List<EventPos> by lazy {
        val ts = samples.map { it.t }
        result.events.mapNotNull { e ->
            val s = samples.getOrNull(nearestIndex(ts, e.ts))
            if (s?.lat != null && s.lon != null) EventPos(e, s.lat!!, s.lon!!) else null
        }
    }

    val route: List<Pair<Double, Double>> by lazy {
        thin(samples.filter { it.lat != null && it.lon != null }.map { it.lat!! to it.lon!! }, 400)
    }

    fun osmLink(): String? = route.firstOrNull()?.let { "https://www.openstreetmap.org/?mlat=${"%.5f".format(Locale.US, it.first)}&mlon=${"%.5f".format(Locale.US, it.second)}#map=14/${"%.5f".format(Locale.US, it.first)}/${"%.5f".format(Locale.US, it.second)}" }

    companion object {
        fun build(samples: List<Sample>, cfg: ScoreCfg = DEFAULT_CFG): TripReport {
            val S = samples.filter { it.speed != null || it.rpm != null }
            val res = analyze(S, cfg)
            return TripReport(S, res, coachTips(res, cfg), S.firstOrNull()?.t ?: 0.0, S.lastOrNull()?.t ?: 0.0)
        }
    }
}

fun <T> thin(l: List<T>, max: Int): List<T> {
    if (l.size <= max) return l
    val step = l.size.toDouble() / max
    return List(max) { l[(it * step).toInt()] }
}

fun fmtDuration(s: Double): String {
    val t = s.roundToInt(); val h = t / 3600; val mi = (t % 3600) / 60; val sec = t % 60
    return if (h > 0) "%d sa %02d dk".format(h, mi) else "%d dk %02d sn".format(mi, sec)
}

fun fmtDate(ts: Double): String = SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.forLanguageTag("tr-TR")).format(Date((ts * 1000).toLong()))

private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
private fun f(d: Double) = "%.1f".format(Locale.US, d)

private fun polyline(pts: List<Pair<Double, Double>>, w: Double, h: Double, color: String, fill: Boolean = false,
                     xr: Pair<Double, Double>? = null, yr: Pair<Double, Double>? = null): String {
    if (pts.size < 2) return ""
    val x0 = xr?.first ?: pts.minOf { it.first }; val x1 = xr?.second ?: pts.maxOf { it.first }
    val y0 = yr?.first ?: pts.minOf { it.second }; val y1 = yr?.second ?: pts.maxOf { it.second }
    val dx = max(x1 - x0, 1e-9); val dy = max(y1 - y0, 1e-9)
    val p = pts.joinToString(" ") { "${f((it.first - x0) / dx * w)},${f(h - (it.second - y0) / dy * h)}" }
    return if (fill) "<polygon points=\"0,$h $p $w,$h\" fill=\"$color\" fill-opacity=\"0.25\" stroke=\"$color\" stroke-width=\"2\"/>"
    else "<polyline points=\"$p\" fill=\"none\" stroke=\"$color\" stroke-width=\"2\"/>"
}

/** HTML/CSS kimliklerinde kullanılan seri anahtarı (masaüstü app/chart.py ile aynı: speed / rpm / gear). */
val SpeedSeries.key: String get() = name.lowercase(Locale.US)

private val HTML_SERIES_COLOR = mapOf(SpeedSeries.SPEED to "#3b82f6", SpeedSeries.RPM to "#f97316", SpeedSeries.GEAR to "#22c55e")

/**
 * Yalnız CSS ile seri aç/kapat (JS gerekmez; yazdırma/PDF o anki seçimi gösterir). Gizli onay kutuları grafikten
 * önce gelir; '~' kardeş seçicisiyle seriler ve eksen gösterilir/gizlenir. Sol eksen ilk görünen serinindir
 * (Hız > Devir > Vites). Masaüstü app/report.py toggle_css ile aynı yapı.
 */
fun seriesToggleCss(prefix: String = "tc"): String {
    val i = SpeedSeries.values().associateWith { "#$prefix-${it.key}" }
    val sb = StringBuilder()
    sb.append(".tc-in{position:absolute;opacity:0;width:1px;height:1px;margin:0;pointer-events:none}")
    sb.append(".tc-legend{display:flex;flex-wrap:wrap;gap:8px;align-items:center;margin:8px 0}.tc-cap{font-size:13px;opacity:.75}")
    sb.append(".tc-l{display:inline-flex;align-items:center;gap:6px;padding:5px 12px;border:1.5px solid var(--c);border-radius:16px;cursor:pointer;font-size:13px;font-weight:600;opacity:.6;user-select:none;-webkit-user-select:none}")
    sb.append(".tc-l::before{content:'';display:inline-block;width:14px;height:14px;line-height:12px;text-align:center;font-size:11px;border:2px solid var(--c);border-radius:4px;box-sizing:border-box;color:#fff}")
    sb.append(".tc-l.tc-off{opacity:.35;cursor:default;border-style:dashed}.tc-ev{font-size:12px;opacity:.75}.tc-ax,.tc-none{display:none}")
    sb.append(".tchart{break-inside:avoid;page-break-inside:avoid;-webkit-print-color-adjust:exact;print-color-adjust:exact}")   // yazdırırken düğmeler grafikten ayrılmasın
    for (s in SpeedSeries.values()) {
        val k = s.key; val id = i.getValue(s)
        sb.append("$id:checked~.tc-legend .tc-l-$k{opacity:1;color:var(--c)}")
        sb.append("$id:checked~.tc-legend .tc-l-$k::before{content:'\\2713';background:var(--c)}")
        sb.append("$id:focus-visible~.tc-legend .tc-l-$k{outline:2px solid var(--c);outline-offset:2px}")
        sb.append("$id:not(:checked)~svg .tc-s-$k{display:none}")
    }
    val sp = i.getValue(SpeedSeries.SPEED); val rp = i.getValue(SpeedSeries.RPM); val gr = i.getValue(SpeedSeries.GEAR)
    sb.append("$sp:checked~svg .tc-ax-speed{display:inline}")
    sb.append("$sp:not(:checked)~$rp:checked~svg .tc-ax-rpm{display:inline}")
    sb.append("$sp:not(:checked)~$rp:not(:checked)~$gr:checked~svg .tc-ax-gear{display:inline}")
    sb.append("$sp:not(:checked)~$rp:not(:checked)~$gr:not(:checked)~svg .tc-none{display:inline}")
    return sb.toString()
}

/**
 * Hız / devir / vites zaman grafiği (SVG) ve üstünde seri aç/kapat düğmeleri. [visible] başlangıçta açık seriler
 * (uygulamadaki son seçim; varsayılan Hız + Vites); verisi olmayan seri devre dışıdır. Her seri kendi 0..tavan
 * ölçeğinde çizilir (bkz. [seriesTicks]).
 */
fun speedChartHtml(r: TripReport, visible: Set<SpeedSeries> = DEFAULT_SPEED_SERIES, prefix: String = "tc"): String {
    val pts = r.track.filter { it.speed != null || it.rpm != null }
    if (pts.size < 2) return ""
    val avail = seriesWithData(pts)
    val shown = effectiveSeries(visible, avail)
    val w = 600.0; val h = 250.0; val l = 44.0; val t = 22.0; val rr = 10.0; val b = 22.0
    val pw = w - l - rr; val ph = h - t - b
    val tMax = max(pts.last().t, 1.0)
    fun x(tt: Double) = l + pw * tt / tMax
    fun y(v: Double, top: Double) = t + ph - ph * (v / top).coerceIn(0.0, 1.0)
    val sb = StringBuilder("<div class=\"tchart\"><style>${seriesToggleCss(prefix)}</style>")
    for (s in SpeedSeries.values()) {
        sb.append("<input type=\"checkbox\" class=\"tc-in\" id=\"$prefix-${s.key}\"${if (s in shown) " checked" else ""}")
        sb.append("${if (s in avail) "" else " disabled"} aria-label=\"${s.label}\">")
    }
    sb.append("<div class=\"tc-legend\"><span class=\"tc-cap\">Göster:</span>")
    for (s in SpeedSeries.values()) {
        val has = s in avail
        sb.append("<label for=\"$prefix-${s.key}\" class=\"tc-l tc-l-${s.key}${if (has) "" else " tc-off"}\" style=\"--c:${HTML_SERIES_COLOR[s]}\">")
        sb.append("${s.caption}${if (has) "" else " - veri yok"}</label>")
    }
    sb.append("<span class=\"tc-ev\" style=\"color:#ef4444\">| olay</span></div>")
    sb.append("<svg viewBox=\"0 0 ${w.toInt()} ${h.toInt()}\">")
    for (s in SpeedSeries.values()) {
        val tk = seriesTicks(s, pts)
        sb.append("<g class=\"tc-ax tc-ax-${s.key}\">")
        for (v in tk.values) {
            val yy = y(v, tk.niceMax)
            sb.append("<line x1=\"${f(l)}\" x2=\"${f(l + pw)}\" y1=\"${f(yy)}\" y2=\"${f(yy)}\" stroke=\"#263140\"/>")
            sb.append("<text x=\"${f(l - 5)}\" y=\"${f(yy + 4)}\" text-anchor=\"end\" font-size=\"11\" fill=\"#8b95a5\">${Math.round(v)}</text>")
        }
        sb.append("<text x=\"${f(l - 5)}\" y=\"${f(t - 8)}\" text-anchor=\"end\" font-size=\"11\" font-weight=\"600\" fill=\"${HTML_SERIES_COLOR[s]}\">${s.unit}</text></g>")
    }
    for (s in listOf(SpeedSeries.RPM, SpeedSeries.SPEED, SpeedSeries.GEAR)) {
        val top = seriesTicks(s, pts).niceMax
        val segs = ArrayList<List<String>>(); var cur = ArrayList<String>(); var lastY: Double? = null
        for (p in pts) {
            val v = seriesValue(s, p)
            if (v == null) { if (cur.size > 1) segs.add(cur); cur = ArrayList(); lastY = null; continue }
            val xx = x(p.t); val yy = y(v, top)
            if (s == SpeedSeries.GEAR && lastY != null) cur.add("${f(xx)},${f(lastY)}")
            cur.add("${f(xx)},${f(yy)}"); lastY = yy
        }
        if (cur.size > 1) segs.add(cur)
        sb.append("<g class=\"tc-s tc-s-${s.key}\">")
        segs.forEach { sb.append("<polyline points=\"${it.joinToString(" ")}\" fill=\"none\" stroke=\"${HTML_SERIES_COLOR[s]}\" stroke-width=\"${if (s == SpeedSeries.SPEED) 2.2 else 1.6}\" stroke-linejoin=\"round\"/>") }
        sb.append("</g>")
    }
    val t0 = r.samples.firstOrNull()?.t ?: 0.0
    for (e in r.result.events) {
        val xx = x(e.ts - t0)
        if (xx < l || xx > l + pw) continue
        sb.append("<line x1=\"${f(xx)}\" y1=\"${f(t)}\" x2=\"${f(xx)}\" y2=\"${f(t + ph)}\" stroke=\"#ef4444\" stroke-opacity=\"0.55\"><title>${esc(e.label)}</title></line>")
    }
    sb.append("<text class=\"tc-none\" x=\"${f(l + pw / 2)}\" y=\"${f(t + ph / 2)}\" text-anchor=\"middle\" font-size=\"13\" fill=\"#8b95a5\">Göstermek için yukarıdan bir değer seçin</text>")
    sb.append("<text x=\"${f(l)}\" y=\"${f(h - 6)}\" font-size=\"11\" fill=\"#8b95a5\">0</text>")
    sb.append("<text x=\"${f(w - rr)}\" y=\"${f(h - 6)}\" text-anchor=\"end\" font-size=\"11\" fill=\"#8b95a5\">${Math.round(tMax / 60)} dk</text>")
    sb.append("</svg></div><div class=\"k\">Değerleri yukarıdaki düğmelerle açıp kapatabilirsiniz; her değer kendi ölçeğinde çizilir, ")
    sb.append("sol eksen ilk açık değerin (Hız &gt; Devir &gt; Vites) ölçeğidir. Kırmızı çizgiler: olaylar.</div>")
    return sb.toString()
}

/**
 * Kendi içinde tam (harici kaynaksız, betiksiz) HTML rapor. [visible]: hız grafiğinde başlangıçta açık seriler
 * (paylaşırken uygulamadaki son seçim); okuyucu düğmelerle açıp kapatabilir.
 */
fun reportHtml(r: TripReport, title: String = "Sürüş Raporu", visible: Set<SpeedSeries> = DEFAULT_SPEED_SERIES): String {
    val m = r.m
    val sb = StringBuilder()
    sb.append("<!doctype html><html lang=\"tr\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
    sb.append("<title>${esc(title)}</title><style>body{font-family:system-ui,sans-serif;background:#0f1419;color:#e6ebf2;margin:0;padding:16px;max-width:820px;margin:auto}")
    sb.append("h1{font-size:22px}h2{font-size:16px;margin-top:24px}.card{background:#1b232d;border-radius:12px;padding:12px;margin:8px 0}")
    sb.append(".grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(150px,1fr));gap:8px}.k{color:#8b95a5;font-size:12px}.v{font-size:20px;font-weight:700}")
    sb.append(".warn{border-left:4px solid #f59e0b}.good{border-left:4px solid #22c55e}svg{width:100%;height:auto;background:#161c24;border-radius:8px}")
    sb.append("table{width:100%;border-collapse:collapse}td{padding:4px 6px;border-bottom:1px solid #263140;font-size:14px}a{color:#5393f7}</style></head><body>")
    sb.append("<h1>${esc(title)}</h1><div class=\"k\">${fmtDate(r.startTs)} - ${fmtDate(r.endTs)}</div>")
    sb.append("<div class=\"card\"><div class=\"k\">Sürüş puanı</div><div class=\"v\" style=\"font-size:40px\">${r.result.total ?: "-"}</div></div>")
    sb.append("<div class=\"grid\">")
    fun stat(k: String, v: String) { sb.append("<div class=\"card\"><div class=\"k\">$k</div><div class=\"v\">$v</div></div>") }
    stat("Mesafe", "${tr1(m.distanceKm, 2)} km"); stat("Süre", fmtDuration(m.durationS))
    stat("Ort. hız", "${tr1(m.avgSpeed, 0)} km/s"); stat("En yüksek hız", "${tr1(m.maxSpeed, 0)} km/s")
    if (m.hasAltitude) {
        stat("Toplam çıkış", "${tr1(m.ascent, 0)} m"); stat("Toplam iniş", "${tr1(m.descent, 0)} m")
        stat("En yüksek / düşük", "${tr1(m.maxAlt ?: 0.0, 0)} / ${tr1(m.minAlt ?: 0.0, 0)} m")
        stat("En dik yokuş / iniş", "%${tr1(m.maxUpGrade ?: 0.0, 1)} / %${tr1(m.maxDownGrade ?: 0.0, 1)}")
        stat("Yokuş / düz / iniş", "%${tr1(m.pctUp, 0)} / %${tr1(m.pctFlat, 0)} / %${tr1(m.pctDown, 0)}")
    }
    sb.append("</div><h2>Alt puanlar</h2><div class=\"card\"><table>")
    r.result.subs.forEach { (k, v) -> sb.append("<tr><td>${esc(k)}</td><td><b>$v</b></td></tr>") }
    sb.append("</table></div><h2>Koçluk</h2>")
    r.tips.forEach { sb.append("<div class=\"card ${it.kind}\">${esc(it.text)}</div>") }
    val ap = r.altProfile
    if (ap.size >= 2) {
        sb.append("<h2>Yükseklik profili (mesafeye göre)</h2><svg viewBox=\"0 0 600 200\">${polyline(ap, 600.0, 190.0, "#22c55e", true)}</svg>")
        sb.append("<div class=\"k\">0 - ${tr1(ap.last().first, 1)} km; ${tr1(ap.minOf { it.second }, 0)} - ${tr1(ap.maxOf { it.second }, 0)} m</div>")
    }
    val chart = speedChartHtml(r, visible)
    if (chart.isNotEmpty()) sb.append("<h2>Hız, devir ve vites (zamana göre)</h2>").append(chart)
    val rt = r.route
    if (rt.size >= 2) {
        val lat0 = rt.map { it.first }.average()
        val pts = rt.map { (it.second * cos(Math.toRadians(lat0))) to it.first }
        val xs = pts.map { it.first }; val ys = pts.map { it.second }
        val span = max(xs.max() - xs.min(), ys.max() - ys.min()).coerceAtLeast(1e-9)
        val sq = pts.map { ((it.first - xs.min()) / span * 280 + 10) to ((it.second - ys.min()) / span * 280 + 10) }
        val p = sq.joinToString(" ") { "${f(it.first)},${f(300 - it.second)}" }
        sb.append("<h2>Rota</h2><svg viewBox=\"0 0 300 300\"><polyline points=\"$p\" fill=\"none\" stroke=\"#f59e0b\" stroke-width=\"3\"/></svg>")
        r.osmLink()?.let { sb.append("<div><a href=\"$it\">OpenStreetMap'te başlangıcı göster</a></div>") }
    }
    sb.append("<h2>Olaylar</h2><div class=\"card\"><table>")
    if (r.result.events.isEmpty()) sb.append("<tr><td>Olay yok</td></tr>")
    r.result.events.forEach { sb.append("<tr><td>${fmtDuration(it.t)}</td><td>${esc(it.label)}</td><td>${esc(it.text)}</td></tr>") }
    sb.append("</table></div><div class=\"k\" style=\"margin-top:16px\">Rotiva - Android</div></body></html>")
    return sb.toString()
}
