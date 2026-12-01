"""Rotiva simgesi: tek geometriden (aşağıdaki sabitler) üretilir - masaüstü .ico/.png, SVG ve Android vektörleri.

İşaret: "R" harfinin kendisi kesik orta çizgili bir yoldur (gövde, göbek, bacak). Bacağın ucunda yol
bir firkete virajla R'nin sağından yukarı döner, kıvrılarak tırmanır ve perspektifle daralıp
sağ üstte kaybolur; tırmanan yolun iki yanında sade çam silüetleri (orman yolu).

Tüm şekiller dolgu çokgenleridir (çizgi/kesik çizgi yok), böylece Android VectorDrawable'a birebir aktarılır.
"""
import math
import re

# ---- renkler
BG1, BG2 = "#0B1220", "#0E2A26"        # gece laciverti -> koyu orman yeşili
ACC1, ACC2 = "#3B82F6", "#22D3EE"      # marka mavisi -> camgöbeği (yol yüzeyi)
DASH = "#F1F5F9"                       # orta şerit
PINE_NEAR, PINE_FAR = "#16A34A", "#4ADE80"
WARM = "#F97316"                       # yolun sonunda doğan güneş

ROAD_W = 9.5      # R kısmındaki yol genişliği (108 birimlik ızgarada)
TIP_W = 2.0       # kaybolma noktasındaki genişlik
STEP = 0.6        # örnekleme adımı
# yerleşim: işaret merkezlenir; daire -> yol bu yarıçapta, süs (ağaç/güneş) +2.5 içinde; kare -> yarı kenar
ADAPTIVE_R = 34.0      # Android ön plan (görünür maske r=36, güvenli bölge r=33)
SPLASH_R = 32.0        # açılış ekranı simgesi (daire maskesi)
STAT_R = 50.0          # bildirim simgesi (kare, yalnızca yol)
DESKTOP_R = 40.0       # masaüstü/README (kare, yuvarlatılmış köşeli zemin)


# ---------------------------------------------------------------- merkez çizgisi örnekleme
class _Center:
    def __init__(self, x, y):
        self.pts = [(x, y)]

    def line(self, x, y):
        x0, y0 = self.pts[-1]
        n = max(2, int(math.hypot(x - x0, y - y0) / 0.2))
        self.pts += [(x0 + (x - x0) * i / n, y0 + (y - y0) * i / n) for i in range(1, n + 1)]
        return self

    def cubic(self, x1, y1, x2, y2, x3, y3):
        x0, y0 = self.pts[-1]
        for i in range(1, 201):
            t = i / 200
            a, b, c, d = (1 - t) ** 3, 3 * (1 - t) ** 2 * t, 3 * (1 - t) * t * t, t ** 3
            self.pts.append((a * x0 + b * x1 + c * x2 + d * x3, a * y0 + b * y1 + c * y2 + d * y3))
        return self

    def arc(self, cx, cy, r, a0, a1):
        """Derece; ekran koordinatı (y aşağı), a0 -> a1."""
        n = max(8, int(abs(a1 - a0) * math.pi / 180 * r / 0.2))
        for i in range(1, n + 1):
            a = math.radians(a0 + (a1 - a0) * i / n)
            self.pts.append((cx + r * math.cos(a), cy + r * math.sin(a)))
        return self

    def resample(self, step=STEP):
        """Eşit aralıklı noktalar ve her noktanın yay uzunluğu."""
        src = self.pts
        cum = [0.0]
        for (x0, y0), (x1, y1) in zip(src, src[1:]):
            cum.append(cum[-1] + math.hypot(x1 - x0, y1 - y0))
        total = cum[-1]
        n = max(2, round(total / step))
        out, j = [], 0
        for i in range(n + 1):
            s = total * i / n
            while j < len(cum) - 2 and cum[j + 1] < s:
                j += 1
            seg = cum[j + 1] - cum[j] or 1
            t = (s - cum[j]) / seg
            out.append((src[j][0] + (src[j + 1][0] - src[j][0]) * t, src[j][1] + (src[j + 1][1] - src[j][1]) * t, s))
        return out, total


def _frames(samples):
    """(x, y, s, nx, ny): nokta + sol normal."""
    out = []
    for i, (x, y, s) in enumerate(samples):
        a = samples[max(0, i - 1)]
        b = samples[min(len(samples) - 1, i + 1)]
        tx, ty = b[0] - a[0], b[1] - a[1]
        ln = math.hypot(tx, ty) or 1
        out.append((x, y, s, ty / ln, -tx / ln))
    return out


def _fmt(v):
    return f"{v:.2f}".rstrip("0").rstrip(".")


def _poly(pts):
    return "M" + " L".join(f"{_fmt(x)},{_fmt(y)}" for x, y in pts) + "Z"


def _ribbon(center, width):
    """Merkez çizgisi + genişlik fonksiyonu -> dolgu çokgeni (düz uçlu)."""
    samples, total = center.resample()
    fr = _frames(samples)
    left = [(x + nx * width(s, total) / 2, y + ny * width(s, total) / 2) for x, y, s, nx, ny in fr]
    right = [(x - nx * width(s, total) / 2, y - ny * width(s, total) / 2) for x, y, s, nx, ny in fr]
    return _poly(left + right[::-1]), fr, total


def _dashes(fr, total, width, skip=(), ccw=False, start=3.0, end_gap=6.0):
    """Orta şerit parçaları; boyları yol genişliğiyle orantılı (perspektif). ccw=True -> ters yönlü (delik)."""
    polys = []
    s = start
    while True:
        w = width(s, total)
        ln, gap, th = w * 0.42, w * 0.40, max(0.35, w * 0.15)
        if s + ln > total - end_gap * w / ROAD_W:
            break
        if not any(a <= s <= b or a <= s + ln <= b for a, b in skip):
            seg = [f for f in fr if s <= f[2] <= s + ln]
            if len(seg) >= 2:
                l = [(x + nx * th / 2, y + ny * th / 2) for x, y, _, nx, ny in seg]
                r = [(x - nx * th / 2, y - ny * th / 2) for x, y, _, nx, ny in seg]
                pts = l + r[::-1]
                polys.append(_poly(pts[::-1] if ccw else pts))
        s += ln + gap
    return polys


def _pine(x, y, h):
    """Üç katlı çam silüeti; (x, y) gövde tabanı, h yükseklik."""
    k = [(0, -1), (.24, -.66), (.15, -.66), (.33, -.36), (.22, -.36), (.42, -.10), (.07, -.10), (.07, 0)]
    pts = [(x + a * h, y + b * h) for a, b in k] + [(x - a * h, y + b * h) for a, b in reversed(k)]
    return _poly(pts)


# ---------------------------------------------------------------- geometri (108x108, güvenli bölge merkezde r=33)
STEM_X = 35
_JUNCTION = (STEM_X, 54)


def _const(_s, _t):
    return ROAD_W


def _taper_from(s0):
    def w(s, total):
        if s <= s0:
            return ROAD_W
        u = min(1.0, (s - s0) / (total - s0))
        return TIP_W + (ROAD_W - TIP_W) * (1 - u) ** 1.1
    return w


def build():
    """Simgenin tüm şekilleri: {'road': [d...], 'dashes': [d...], 'dash_holes': {...}, 'pines': [(d, renk)], 'sun': (cx,cy,r)}."""
    # 1) gövde: alttan yukarı
    stem = _Center(STEM_X, 83).line(STEM_X, 40)
    # 2) göbek: gövdeden yukarı, yuvarlak köşe, sağa, yarım daire, gövdeye geri
    bowl = (_Center(STEM_X, 46).line(STEM_X, 36).arc(STEM_X + 7, 36, 7, 180, 270)
            .line(50, 29).arc(50, 41.5, 12.5, 270, 450).line(STEM_X + 2, 54))
    # 3) bacak -> firkete -> R'nin sağından yukarı kıvrılarak tırmanan orman yolu
    leg = (_Center(37, 54)
           .cubic(48, 57, 57, 67, 60, 75)           # bacak (çapraz aşağı)
           .cubic(62.5, 82, 72, 83, 74.5, 76)       # firkete viraj
           .cubic(76.5, 70, 71, 63, 73.5, 55)       # tırmanış, sola kıvrım
           .cubic(75.5, 48.5, 82, 45, 80.5, 38.5)   # sağa kıvrım
           .cubic(79.5, 34, 76.8, 31.5, 77.3, 28))  # uzakta kayboluş
    # bacağın ve firketenin yay uzunluğu (daralma firketeden sonra başlar)
    s_hair = _Center(37, 54).cubic(48, 57, 57, 67, 60, 75).cubic(62.5, 82, 72, 83, 74.5, 76).resample()[1]
    leg_w = _taper_from(s_hair - 2)

    road, holes, dashes = [], [], []
    for c, w, skip in ((stem, _const, [(26, 35)]), (bowl, _const, [(0, 9), (55, 99)]), (leg, leg_w, [(0, 7)])):
        d, fr, total = _ribbon(c, w)
        road.append(d)
        dashes += _dashes(fr, total, w, skip)
        holes.append(_dashes(fr, total, w, skip, ccw=True))
    pines = [
        (_pine(67.6, 75.5, 10.0), PINE_NEAR),   # firketenin içinde
        (_pine(85.2, 69.0, 12.5), PINE_NEAR),   # tırmanışın sağı, yakın
        (_pine(86.6, 53.5, 9.5), PINE_NEAR),
        (_pine(71.8, 46.0, 7.0), PINE_FAR),     # göbekle yol arasında
        (_pine(86.0, 39.5, 7.0), PINE_FAR),
        (_pine(71.6, 34.5, 5.2), PINE_FAR),     # kaybolma noktasının iki yanı
        (_pine(83.4, 32.5, 4.8), PINE_FAR),
    ]
    return {"road": road, "dashes": dashes, "holes": holes, "pines": pines, "sun": (77.6, 26.0, 3.6)}


def fit(g, radius, square=False, road_only=False):
    """İşareti merkeze alıp sığdıran (ölçek, tx, ty); dönüşüm: p -> k*(p-54)+54+t."""
    def pts_of(ds):
        return [(float(a), float(b)) for d in ds for a, b in re.findall(r"(-?[\d.]+),(-?[\d.]+)", d)]
    road = pts_of(g["road"])
    deco = [] if road_only else pts_of([d for d, _ in g["pines"]])
    if not road_only:
        cx, cy, r = g["sun"]
        deco += [(cx + r * math.cos(t / 8 * math.pi), cy + r * math.sin(t / 8 * math.pi)) for t in range(16)]
    allp = road + deco
    xs, ys = [p[0] for p in allp], [p[1] for p in allp]
    c = ((min(xs) + max(xs)) / 2, (min(ys) + max(ys)) / 2)
    if square:
        k = radius / (max(max(xs) - min(xs), max(ys) - min(ys)) / 2)
    else:
        far = lambda ps: max(math.hypot(x - c[0], y - c[1]) for x, y in ps)
        k = min(radius / far(road), (radius + 2.5) / far(deco)) if deco else radius / far(road)
    return round(k, 4), round(-k * (c[0] - 54), 3), round(-k * (c[1] - 54), 3)


# ---------------------------------------------------------------- SVG / Qt
def mark_svg(g=None, mono=None) -> str:
    """İşaretin SVG gövdesi (108 ızgarası). mono='#rrggbb' -> tek renk, şeritler delik."""
    g = g or build()
    if mono:
        out = [f'<circle cx="{g["sun"][0]}" cy="{g["sun"][1]}" r="{g["sun"][2]}" fill="{mono}" fill-opacity="0.45"/>']
        out += [f'<path d="{d}" fill="{mono}" fill-opacity="0.7"/>' for d, _ in g["pines"]]
        out += [f'<path d="{d}{"".join(h)}" fill="{mono}"/>' for d, h in zip(g["road"], g["holes"])]
        return "\n".join(out)
    out = [f'<circle cx="{g["sun"][0]}" cy="{g["sun"][1]}" r="{g["sun"][2]}" fill="{WARM}"/>']
    out += [f'<path d="{d}" fill="{c}"/>' for d, c in g["pines"]]
    out += [f'<path d="{d}" fill="url(#m)"/>' for d in g["road"]]
    out.append(f'<path d="{"".join(g["dashes"])}" fill="{DASH}"/>')
    return "\n".join(out)


def icon_svg(rounded: bool = True) -> str:
    """Tam simge SVG'si (masaüstü/README)."""
    rx = 24 if rounded else 0
    g = build()
    k, tx, ty = fit(g, DESKTOP_R, square=True)
    return f"""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108" width="512" height="512">
  <defs>
    <linearGradient id="bg" gradientUnits="userSpaceOnUse" x1="0" y1="0" x2="108" y2="108">
      <stop offset="0" stop-color="{BG1}"/><stop offset="1" stop-color="{BG2}"/></linearGradient>
    <linearGradient id="m" gradientUnits="userSpaceOnUse" x1="21" y1="21" x2="87" y2="87">
      <stop offset="0" stop-color="{ACC1}"/><stop offset="1" stop-color="{ACC2}"/></linearGradient>
    <clipPath id="c"><rect width="108" height="108" rx="{rx}"/></clipPath>
  </defs>
  <rect width="108" height="108" rx="{rx}" fill="url(#bg)"/>
  <g clip-path="url(#c)"><g transform="translate({54 + tx} {54 + ty}) scale({k}) translate(-54 -54)">
{mark_svg(g)}
  </g></g>
</svg>
"""


def make_pixmap(size: int = 256):
    from PySide6.QtCore import Qt, QRectF, QByteArray
    from PySide6.QtGui import QPixmap, QPainter
    from PySide6.QtSvg import QSvgRenderer
    pm = QPixmap(size, size)
    pm.fill(Qt.transparent)
    p = QPainter(pm)
    p.setRenderHint(QPainter.Antialiasing)
    QSvgRenderer(QByteArray(icon_svg().encode("utf-8"))).render(p, QRectF(0, 0, size, size))
    p.end()
    return pm


def app_icon():
    from PySide6.QtGui import QIcon
    ic = QIcon()
    for sz in (16, 32, 48, 64, 128, 256):
        ic.addPixmap(make_pixmap(sz))
    return ic


def write_ico(path: str):
    """PNG içeren çok boyutlu .ico dosyası yazar."""
    import struct
    from PySide6.QtCore import QBuffer, QByteArray
    sizes = (16, 32, 48, 64, 128, 256)
    blobs = []
    for sz in sizes:
        ba = QByteArray()
        buf = QBuffer(ba)
        buf.open(QBuffer.WriteOnly)
        make_pixmap(sz).save(buf, "PNG")
        blobs.append(bytes(ba))
    head = struct.pack("<HHH", 0, 1, len(sizes))
    off = 6 + 16 * len(sizes)
    entries = b""
    for sz, b in zip(sizes, blobs):
        entries += struct.pack("<BBBBHHII", sz % 256, sz % 256, 0, 0, 1, 32, len(b), off)
        off += len(b)
    with open(path, "wb") as f:
        f.write(head + entries + b"".join(blobs))
