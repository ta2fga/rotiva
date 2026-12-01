"""Vites tahmini (Android core/Gear.kt ile aynı algoritma).

Oran r = hız (km/s) / (devir/1000). Devir ve hız ECU'dan ayrı isteklerle okunduğu için örnekler zamanca
hizalanır (PairAligner: hız anına devir enterpolasyonu). Hizalı çiftler en yakın vites merkezine eşlenir.

Öğrenme (model v3): kararlı sürüş pencerelerinden gelen oran gözlemleri log ölçekli bir histogramda birikir
(~%1,5 genişlikte kutular, 4..70 km/s/1000 d/dk; toplam ağırlık sınırlı, eskiler orantılı söner). Her
`reestimate_n` yeni gözlemde merkezler yeniden kestirilir: düzleştirilmiş histogramın tepeleri bulunur, tepeler
"akla yatkın şanzıman" modeline göre vites numaralarına atanır (oranlar artan, ardışık adım 1,15..2,1;
varsayılan oranların ŞEKLİ tek bir ölçek s ∈ 0,6..1,6 ile ölçeklenir, verisi olan viteste gerçek tepe kullanılır,
verisi olmayan vites komşularının düzeltmesiyle şekilden doldurulur). Tüm atamalar denenir, en düşük maliyetli
seçilir. Böylece gerçek oranlar varsayılandan çok farklı olsa da (ör. ×1,25) vitesler doğru numaralanır.

Sınıflama toleransı komşu merkezler arasındaki (log) yarı aralığa göredir: merkezden yarı aralığın
`gap_frac` kadarına kadar kabul edilir, tam ortadaki dar bant (debriyaj kaydırma/geçiş) tutarsızdır.
Sonuç histerezisle yayınlanır: yeni vites ~0,5 sn ve en az 2 örnek (oranı kararlı) sürmeli; tutarsız
(debriyaj/geçiş) örneklerde son vites kısa süre korunur. Veri yoksa/eskiyse sonuç bilinmiyor (None).

Boşta / debriyaj (NEUTRAL) hemen (tek örnekle, histerezissiz) yayınlanır; vitese dönüş normal histerezisle. Kanıtlar:
 - duruyor (hız < stop_speed);
 - debriyaj basıldı: devir hızla düşerken oran (hız/devir) sıçrıyor, yani devir hızı izlemiyor. Ham devir akışında
   (push_rpm, son iki hız örneğinden hız kestirimiyle) hizalı çifti beklemeden yakalanır; düşüş sırasında oran
   3 -> 4 -> 5 merkezlerinden geçtiği için bu adımda vites adayı da oluşmaz;
 - rölanti bandında (öğrenilen rölanti + idle_band) hareket: oran hiçbir vitese uymuyor, ya da yüksek bir vitese
   (idle_gear_max üstü) uyuyor ama araç zaten o viteste değil ve devir hızı izlemiyor (rölantide 4./5. viteste gitmek akla
   yatkın değil; boşta kayarken hız düştükçe oran 5 -> 4 -> 3 merkezlerinden geçer), ya da pencerede hız değişirken devir
   sabit, ya da boştayken hız düşmeye devam ediyor.
Belirsizlikte (rölantide hız ve devir sabit) mevcut durum korunur: viteste giderken "N" ancak yukarıdaki olumlu kanıtla
verilir; boştan rölanti bandında yüksek vitese dönüş de olumlu kanıt ister: devir hızı izliyor (birlikte artıyor; ya da
devir rölantinin belirgin üstünde sabit/sönmüyor; ya da bantta başlayan aday >= 1 sn oranı kararlı, devir hızla birlikte
değişti). Kanıt beklenirken aday birikmeye devam eder (kanıt gelince yeniden başlamaz). Boştan dönüşte devir ve hız aday
boyunca birlikte arttıysa süre (hold_s) beklenmez; adayın ilk örneği debriyaj kayarken alındıysa (rölanti bandı dışında)
aday sıfırdan değil önceki örnekten yeniden başlar.
Rölanti devri, dururken ölçülen devirlerin medyanıyla izlenir (kayda yazılmaz; varsayılan idle_rpm; soğuk motor için
1200'e kadar).

İleri vites sayısı (4..7, ayar "Vites sayısı") GearEstimator(n=...) ile verilir; şekil default_ratios(n)'den gelir.
Kayıtlı modelin vites sayısı ayardan farklıysa öğrenme atılır ve sıfırdan başlar."""
from __future__ import annotations

import math
from collections import deque
from dataclasses import dataclass
from typing import Optional

# 2017 C-Elysée 1.6 HDi 92 hp, BE4 5 ileri: km/s per 1000 d/dk (yalnızca başlangıç ve ŞEKİL; gerçek oranlar
# veriden öğrenilir, araç bunlardan %60'a kadar farklı olabilir)
DEFAULT_RATIOS = [7.5, 14.0, 21.5, 29.0, 37.0]
GEAR_COUNTS = (4, 5, 6, 7)          # ayarda seçilebilen ileri vites sayıları
DEFAULT_GEAR_COUNT = 5
MODEL_VERSION = 3                   # v3 + isteğe bağlı "n" (yoksa 5): eski v3 kayıtları 5 vitesli yüklenir
NEUTRAL = 0

# Vites sayısına göre varsayılan oranlar (yalnızca başlangıç ve ŞEKİL; Gear.kt defaultRatios ile aynı). Tipik
# küçük otomobil: 1. ~7..8, en üst ~31..41; adımlar alçakta büyük (~1,6..1,9), üstte küçük (~1,2..1,3).
#   4 ileri: adımlar 1,87 1,57 1,41 · 6 ileri: 1,73 1,50 1,33 1,25 1,20 · 7 ileri: 1,64 1,43 1,33 1,27 1,21 1,21
_DEFAULTS = {
    4: [7.5, 14.0, 22.0, 31.0],
    5: DEFAULT_RATIOS,
    6: [7.5, 13.0, 19.5, 26.0, 32.5, 39.0],
    7: [7.0, 11.5, 16.5, 22.0, 28.0, 34.0, 41.0],
}


def clamp_gear_count(n) -> int:
    try:
        n = int(n)
    except (TypeError, ValueError):
        return DEFAULT_GEAR_COUNT
    return n if n in GEAR_COUNTS else DEFAULT_GEAR_COUNT


def default_ratios(n: int = DEFAULT_GEAR_COUNT) -> list:
    return list(_DEFAULTS[clamp_gear_count(n)])


_KER = [math.exp(-0.5 * (k / 1.3) ** 2) for k in range(-4, 5)]   # histogram düzleştirme çekirdeği

CFG = dict(
    # eşleme
    tol=0.10,             # uç vitesler (1. altı, en üst vitesin üstü) için oransal tolerans
    gap_frac=0.75,        # komşu merkeze doğru: log yarı aralığın bu kadarı kabul (ortadaki dar bant tutarsız)
    tol_min=0.05,         # komşu tarafında en az bu kadar tolerans
    tol_speed_q=0.5,      # + bu/hız (OBD hızı tam sayı km/s)
    min_rpm=450,          # altı: motor çalışmıyor -> bilinmiyor
    idle_rpm=830.0,       # varsayılan rölanti (dizel); dururken ölçülenlerin medyanıyla güncellenir
    idle_band=150.0,      # rölanti bandı: devir <= rölanti + bu
    idle_lo=600.0, idle_hi=1200.0,   # öğrenilen rölanti sınırları
    idle_n=31, idle_min_n=5,         # rölanti medyanı: son bu kadar duruş örneği, en az bu kadarla
    idle_gear_max=2,      # rölantide bu vitese kadar ağır akış olağan (1./2.); üstü ancak zaten o vitesteyken
    stop_speed=3.0,       # altı: duruyor -> boşta
    coast_speed=5.0,      # üstünde rölanti + uyumsuz oran -> boşta/debriyaj
    # zaman hizalama
    max_skew=0.35, max_bracket=1.5,
    # histerezis
    hold_s=0.5, hold_n=2, unknown_hold_s=2.0, stale_s=3.0,
    cand_tol=0.05,        # aday vites örnekleri arasında oran (log) en fazla bu kadar (+ 1/hız) değişebilir
    # debriyaj / boşta kayma kanıtı
    decl_rate=500.0,      # devir en az bu hızla düşüyor (d/dk/sn) ...
    decl_drop=0.15, decl_min=150.0,   # ... en az bu oranda ve bu kadar (d/dk) ...
    decl_jump=0.12,       # ... ve oran (log) en az bu kadar (+ tol_speed_q/hız) yükseliyor: debriyaj basılı
    decl_lag=0.3,         # sert frende hız okuması gecikebilir: pay = |hız değişimi/sn| * bu / hız
    coast_win_s=1.2, coast_min_s=0.5,   # rölantide "devir hızı izlemiyor" penceresi
    coast_dv=2.0, coast_rel=0.06,       # pencerede hız en az bu kadar (km/s) değişmeli, oran (log) en az bu kadar
    track_dv=1.0, track_rpm=40.0, track_tol=0.03,   # rölantide vites: pencerede hız ve devir birlikte bu kadar artmalı
    track_margin=60.0,    # ... ve devir rölantinin en az bu kadar üstünde olmalı (boşta rölanti gürültüsü vites sanılmasın)
    track_span_s=1.0, span_margin=60.0,   # ya da aday bu kadar süredir oranı kararlı, devir hızla birlikte (düşerek de)
                                          # değişti ve rölantinin bu kadar üstünde
    steady_margin=100.0, steady_drop=30.0,   # ya da hız/devir sabitken devir rölanti + bu kadar üstünde ve en çok bu kadar düşmüş
    # öğrenme
    window_s=1.5, min_learn_rpm=1100, min_learn_speed=8.0,
    max_dspeed=8.0, max_drpm=1000, max_spread=0.03,  # hizalı örneklerde ivmelenme de öğretir; ölçüt oran dağılımı
    learned_count=40,     # bu kadar gözlemli tepe: vites "öğrenildi"
    # histogram + yeniden kestirim
    hist_min=4.0, hist_max=70.0, hist_bin=0.015,   # log kutular (~%1,5)
    hist_cap=6000.0,      # toplam ağırlık üst sınırı (aşılınca orantılı sönüm -> uyum)
    reestimate_n=25,      # bu kadar yeni gözlemde bir merkezler yeniden kestirilir
    peak_min=8.0, peak_frac=0.012,   # tepe kütlesi en az max(peak_min, peak_frac*toplam)
    peak_merge=0.10,      # log uzaklığı bundan küçük tepeler birleştirilir
    max_peaks=7,          # en az n+2 kullanılır (6-7 vitesli şanzımanlar)
    shape_sigma=0.09,     # tepe ile ölçeklenmiş varsayılan şekil arası log sapma ölçeği
    drop_cost=4.0,        # atanmayan tepe cezası (sigma^2 biriminde)
    scale_min=0.6, scale_max=1.6, scale_sigma=0.3, scale_prior_w=1.0,
    step_min=1.15, step_max=2.1,     # ardışık vites oranı adımı (r[i+1]/r[i]) akla yatkın aralığı
    gap_reset_s=8.0,      # vites arası en fazla boşluk (kavrama/boşta)
)


def gear_label(state) -> str:
    return "—" if state is None else "N" if state == NEUTRAL else str(state)


@dataclass
class Shift:
    t: float
    from_gear: int
    to_gear: int
    rpm: float            # eski viteste son tepe devri

    @property
    def up(self) -> bool:
        return self.to_gear > self.from_gear


class ShiftTracker:
    """Vites dizisinden değişimleri ve değişim devrini çıkarır."""

    def __init__(self, gap_reset_s: float = CFG["gap_reset_s"]):
        self.gap = gap_reset_s
        self.last: Optional[int] = None
        self.last_t = 0.0
        self.recent: deque = deque(maxlen=12)
        self.shifts: list = []

    def update(self, t: float, rpm, gear: Optional[int]) -> Optional[Shift]:
        if gear is None:
            if self.last is not None and t - self.last_t > self.gap:
                self.last = None
                self.recent.clear()
            return None
        out = None
        if self.last is not None and gear != self.last and t - self.last_t <= self.gap:
            pk = [r for tt, r in self.recent if self.last_t - tt <= 1.5 and r is not None]
            out = Shift(t, self.last, gear, max(pk) if pk else (rpm or 0))
            self.shifts.append(out)
        if gear != self.last:
            self.recent.clear()
        self.recent.append((t, rpm))
        self.last, self.last_t = gear, t
        return out


def detect_shifts(seq) -> list:
    """seq: (t, rpm, gear) dizisi -> [Shift]"""
    tr = ShiftTracker()
    for t, rpm, g in seq:
        tr.update(t, rpm, g)
    return tr.shifts


class PairAligner:
    """Ayrı zamanlarda okunan devir ve hız örneklerinden zamanca hizalı (t, devir, hız) çiftleri üretir."""

    def __init__(self, max_skew: float = 0.35, max_bracket: float = 1.5):
        self.max_skew, self.max_bracket = max_skew, max_bracket
        self.rpm: deque = deque(maxlen=16)
        self.pend: deque = deque(maxlen=16)
        self.latest = 0.0

    def clear(self):
        self.rpm.clear()
        self.pend.clear()
        self.latest = 0.0

    def push_rpm(self, t: float, v: float) -> list:
        self.rpm.append((t, v))
        self.latest = max(self.latest, t)
        return self._resolve()

    def push_speed(self, t: float, v: float) -> list:
        self.pend.append((t, v))
        self.latest = max(self.latest, t)
        return self._resolve()

    def _nearest(self, t):
        if not self.rpm:
            return None
        n = min(self.rpm, key=lambda s: abs(s[0] - t))
        return n if abs(n[0] - t) <= self.max_skew else None

    def _resolve(self) -> list:
        out = []
        while self.pend:
            ts, sp = self.pend[0]
            before = next((s for s in reversed(self.rpm) if s[0] <= ts), None)
            after = next((s for s in self.rpm if s[0] >= ts), None)
            if before is not None and after is not None:
                self.pend.popleft()
                span = after[0] - before[0]
                if span <= 1e-9:
                    out.append((ts, before[1], sp))
                elif span <= self.max_bracket:
                    f = (ts - before[0]) / span
                    out.append((ts, before[1] + (after[1] - before[1]) * f, sp))
                else:
                    n = self._nearest(ts)
                    if n:
                        out.append((ts, n[1], sp))
            elif after is None:
                if self.latest - ts <= self.max_bracket:
                    break                      # sonraki devir örneğini bekle
                self.pend.popleft()
                n = self._nearest(ts)
                if n:
                    out.append((ts, n[1], sp))
            else:
                self.pend.popleft()
                n = self._nearest(ts)
                if n:
                    out.append((ts, n[1], sp))
        return out


class GearEstimator:
    def __init__(self, ratios=None, counts=None, cfg: dict = None, hist=None, n: int = DEFAULT_GEAR_COUNT):
        self.cfg = dict(CFG, **(cfg or {}))
        self.n = clamp_gear_count(n)                      # ileri vites sayısı; değiştirmek için set_gear_count
        self._ld = [math.log(x) for x in default_ratios(self.n)]   # varsayılan şekil (log)
        ok = self._valid(ratios)
        self.ratios = [float(r) for r in ratios] if ok else default_ratios(self.n)
        self.counts = [int(x) for x in counts] if ok and counts and len(counts) == self.n else [0] * self.n
        c = self.cfg
        self._lmin = math.log(c["hist_min"])
        self._bw = math.log(1 + c["hist_bin"])
        self._nb = int(math.ceil((math.log(c["hist_max"]) - self._lmin) / self._bw))
        self.hist = [0.0] * self._nb          # log oran histogramı (kararlı gözlem ağırlıkları)
        if hist and len(hist) == self._nb:
            self.hist = [max(0.0, float(x)) for x in hist]
        self.scale = 1.0                      # son kestirimde varsayılan şekle göre ölçek
        self._pending = 0                     # son kestirimden beri yeni gözlem
        self.fit_calls = 0                    # son kestirimde değerlendirilen atama sayısı
        self.win: deque = deque(maxlen=64)
        self.aligner = PairAligner(self.cfg["max_skew"], self.cfg["max_bracket"])
        self.state: Optional[int] = None       # 1..n, NEUTRAL, None (bilinmiyor)
        self._recent: deque = deque(maxlen=32)  # son hizalı çiftler (boşta kayma penceresi)
        self._speeds: deque = deque(maxlen=2)   # son ham hız örnekleri (push_speed)
        self._last_rpm = None                   # son ham devir örneği (push_rpm)
        self._idle: deque = deque(maxlen=self.cfg["idle_n"])   # dururken devirler
        self._cand = None
        self._cand_n = 0
        self._cand_t0 = 0.0
        self._cand_r = 0.0                    # adayın ilk örneğindeki log oran
        self._cand_rpm0 = 0.0                 # ... devir ve hız
        self._cand_v0 = 0.0
        self._cand_last = (0.0, 0.0, 0.0, 0.0)   # adayın son örneği (t, log oran, devir, hız)
        self._track = None                    # rölanti bandında devri hızla birlikte artan (izleyen) aday vites
        self._idle_cand = None                # rölanti bandında kanıtsız (boşta yayınlanan) ama birikmeye devam eden aday
        self._last_consistent = -1e9
        self.last_pair_t = -1e9
        self.tracker = ShiftTracker(self.cfg["gap_reset_s"])
        self.dirty = False
        # sıfırlamadan sonra bu ana kadar vites yayınlanmaz: kayıtta eski numaralı vitesten yeni numaralıya puanlamada
        # sahte "geçiş" sayılmasın diye gap_reset_s'den uzun (ShiftTracker zinciri kopar). Gear.kt muteUntil ile aynı.
        self._mute_until = -1e9

    def _valid(self, r) -> bool:
        """Akla yatkın şanzıman: aralık içinde, artan, ardışık adımlar makul (varsayılana bağlı DEĞİL)."""
        c = self.cfg
        if not r or len(r) != self.n:
            return False
        for i in range(self.n):
            x = r[i]
            if x is None or x != x or not c["hist_min"] <= x <= c["hist_max"]:
                return False
            if i and not (1.05 <= x / r[i - 1] <= 2.6):
                return False
        return True

    # --- durum
    @property
    def gear(self) -> Optional[int]:
        """Kayıt/puanlama için vites (boşta ve bilinmiyor = None)."""
        return self.state if self.state and self.state >= 1 and self.last_pair_t >= self._mute_until else None

    @property
    def neutral(self) -> bool:
        return self.state == NEUTRAL

    @property
    def idle_rpm(self) -> float:
        """Rölanti devri: dururken ölçülenlerin medyanı (yeterli örnek yoksa varsayılan), sınırlı."""
        c = self.cfg
        if len(self._idle) < c["idle_min_n"]:
            return c["idle_rpm"]
        v = sorted(self._idle)
        m = len(v) // 2
        med = v[m] if len(v) % 2 else (v[m - 1] + v[m]) / 2
        return min(c["idle_hi"], max(c["idle_lo"], med))

    def _at_idle(self, rpm: float) -> bool:
        return rpm <= self.idle_rpm + self.cfg["idle_band"]

    def state_at(self, now: float) -> Optional[int]:
        return None if now - self.last_pair_t > self.cfg["stale_s"] or now < self._mute_until else self.state

    def gear_at(self, now: float) -> Optional[int]:
        s = self.state_at(now)
        return s if s and s >= 1 else None

    def label(self, now: float) -> str:
        return gear_label(self.state_at(now))

    # --- kalıcılık
    def to_dict(self) -> dict:
        """Kompakt: histogram yalnızca dolu aralık (h0 = ilk kutu), 0,1 hassasiyetle."""
        nz = [i for i, x in enumerate(self.hist) if x >= 0.05]
        h0 = nz[0] if nz else 0
        h = [round(x, 1) for x in self.hist[h0:nz[-1] + 1]] if nz else []
        return {"v": MODEL_VERSION, "n": self.n, "ratios": [round(r, 3) for r in self.ratios], "counts": list(self.counts),
                "h0": h0, "h": [int(x) if x == int(x) else x for x in h]}

    @classmethod
    def from_dict(cls, d: Optional[dict], cfg: dict = None, n: int = DEFAULT_GEAR_COUNT) -> "GearEstimator":
        """n: ayardaki vites sayısı. Eski (varsayılana bağlı, v1/v2) öğrenme ve vites sayısı ayardan farklı model
        atılır (sıfırdan öğrenme). "n" alanı olmayan v3 kaydı 5 vitesli sayılır."""
        d = d or {}
        n = clamp_gear_count(n)
        if d.get("v", 1) != MODEL_VERSION or d.get("n", 5) != n:
            return cls(cfg=cfg, n=n)
        g = cls(d.get("ratios"), d.get("counts"), cfg, n=n)
        h, h0 = d.get("h") or [], int(d.get("h0") or 0)
        for i, x in enumerate(h):
            if 0 <= h0 + i < g._nb:
                g.hist[h0 + i] = max(0.0, float(x))
        return g

    def reset(self):
        self.ratios, self.counts = default_ratios(self.n), [0] * self.n
        self.hist = [0.0] * self._nb
        self.scale, self._pending = 1.0, 0
        self.win.clear()
        self.aligner.clear()
        self._recent.clear()
        self._speeds.clear()
        self._last_rpm = None
        self._track = None
        self.state, self._cand, self._cand_n = None, None, 0
        self._mute_until = self.last_pair_t + self.cfg["gap_reset_s"] + 0.5
        self.dirty = True

    def set_gear_count(self, n: int) -> bool:
        """Vites sayısını değiştirir: farklıysa öğrenme tamamen sıfırlanır (eski numaralama anlamsız); değiştiyse True."""
        k = clamp_gear_count(n)
        if k == self.n:
            return False
        self.n = k
        self._ld = [math.log(x) for x in default_ratios(k)]
        self.reset()
        self.tracker.last = None                 # eski numaralı vitesten yeni numaralıya "geçiş" sayılmasın
        return True

    def learned(self, gear: int) -> bool:
        """Bu vitesin merkezi doğrudan veriden (yeterli gözlemli tepe) mi geliyor?"""
        return 1 <= gear <= len(self.counts) and self.counts[gear - 1] >= self.cfg["learned_count"]

    @property
    def confident(self) -> bool:
        """En az 3 vites veriden öğrenildi: numaralama (hangi tepe kaçıncı vites) güvenilir."""
        return sum(1 for g in range(1, self.n + 1) if self.learned(g)) >= 3

    @property
    def shifts(self) -> list:
        return self.tracker.shifts

    # --- sınıflama
    def _nearest(self, r: float):
        """(en yakın merkez indeksi, log sapma)"""
        lr, rt = math.log(r), self.ratios
        i = min(range(len(rt)), key=lambda k: abs(lr - math.log(rt[k])))
        return i, lr - math.log(rt[i])

    def _tol(self, i: int, d: float) -> float:
        """i. merkezin d (log sapma) yönündeki toleransı: komşuya doğru yarı aralığın gap_frac kadarı."""
        c, rt = self.cfg, self.ratios
        j = i + (1 if d > 0 else -1)
        if j < 0 or j > len(rt) - 1:
            return math.log(1 + c["tol"])
        half = abs(math.log(rt[j] / rt[i])) / 2
        return max(math.log(1 + c["tol_min"]), c["gap_frac"] * half)

    def classify(self, rpm, speed) -> Optional[int]:
        """Tek hizalı örnek: 1..n, NEUTRAL ya da None (tutarsız/bilinmiyor)."""
        c = self.cfg
        if rpm is None or speed is None or rpm < c["min_rpm"]:
            return None
        if speed < c["stop_speed"]:
            return NEUTRAL
        i, d = self._nearest(speed / (rpm / 1000.0))
        if abs(d) <= self._tol(i, d) + c["tol_speed_q"] / speed:
            return i + 1
        if self._at_idle(rpm) and speed >= c["coast_speed"]:
            return NEUTRAL
        return None

    def _clutch(self, t: float, rpm: float, speed: float, raw, prev) -> bool:
        """Hizalı çiftte debriyaj/boşta kanıtı (sınıflama bir vites dese bile). prev: önceki hizalı çift."""
        c = self.cfg
        tr, self._track = self._track, None         # izleme yalnızca ardışık örneklerde sürer
        if rpm < c["min_rpm"] or speed < c["coast_speed"]:
            return False
        # devir hızla düşüyor, oran sıçrıyor (devir hızı izlemiyor): debriyaj basıldı. Zaten boştaysa gerekmez: geçişte
        # yeni vitese oturan ilk örnek (devir hâlâ düşerken) aday sayılabilsin.
        if self.state != NEUTRAL and prev is not None and 0 < t - prev[0] <= 1.0 and prev[2] > 0 and prev[1] >= c["min_rpm"]:
            if self._jump(t - prev[0], prev[1], rpm, prev[2], speed):
                return True
        if not self._at_idle(rpm):
            return False
        # rölantide yüksek vites: ancak araç zaten o viteste ise (devir hızla birlikte rölantiye indiyse) ya da devir
        # hızı izliyorsa (alçak devirde vites büyütüp hızlanma; boşta rölantide devir hızı izlemez)
        if raw is not None and raw > c["idle_gear_max"] and raw != self.state:
            if self._idle_track(t, rpm, speed, raw, tr):
                self._track = raw                   # izlemesi görülmüş aday: oran kararlı kaldıkça sürer
                return False
            self._idle_cand = raw                   # kanıt yok: boşta, ama aday (oranı kararlıysa) birikmeye devam eder
            return True
        old = next((p for p in self._recent if t - p[0] <= c["coast_win_s"]), None)
        if old is None or t - old[0] < c["coast_min_s"] or old[2] <= 0 or old[1] < c["min_rpm"]:
            return self.state == NEUTRAL            # henüz pencere yok: boştaysa boşta kalır
        # rölantide pencere boyunca hız değişiyor ama devir izlemiyor: boşta kayma (oran değişimi; uçlardaki tam sayı
        # hız yuvarlaması için + 1/hız pay). Örnek hâlâ mevcut vitese uyuyorsa (viteste rölantiye inildi) uygulanmaz.
        if (raw != self.state and abs(speed - old[2]) >= c["coast_dv"]
                and abs(math.log(speed / old[2]) - math.log(rpm / old[1])) >= c["coast_rel"] + 1.0 / speed):
            if self.state == NEUTRAL:
                self._idle_cand = raw               # zaten boşta: pencere eski (debriyaj) örnekleri içerebilir, aday sürer
            return True
        # boştayken rölantide hız düşmeye devam ediyor: vitese geçilmedi (viteste rölantide hız düşemez)
        return self.state == NEUTRAL and speed < old[2]

    def _idle_track(self, t: float, rpm: float, speed: float, raw: int, tr) -> bool:
        """Rölanti bandında raw vitesinin takılı olduğuna kanıt: devir hızı izliyor (boşta devir rölantide sabit kalır ya da
        rölantiye söner, hızı izlemez)."""
        c, idle = self.cfg, self.idle_rpm
        lr = math.log(speed / (rpm / 1000.0))
        # aday rölanti bandında başladı, uzun süredir oranı kararlı ve devir hızla aynı yönde, orantılı değişti (birlikte
        # artıyor ya da düşüyor). Bandın üstünde başlayan aday sayılmaz: boşta devir sönerken frenle oran kararlı görünebilir.
        if (raw == self._cand and t - self._cand_t0 >= c["track_span_s"] and rpm >= idle + c["span_margin"]
                and self._at_idle(self._cand_rpm0)
                and abs(speed - self._cand_v0) >= c["track_dv"] and abs(rpm - self._cand_rpm0) >= c["track_rpm"]
                and (speed > self._cand_v0) == (rpm > self._cand_rpm0)
                and abs(lr - self._cand_r) <= c["track_tol"] + 1.0 / speed):
            return True
        if rpm < idle + c["track_margin"]:
            return False
        # izleme ardışık örneklerde, oran kararlı kaldıkça sürer
        if raw == tr and raw == self._cand and abs(lr - self._cand_r) <= c["cand_tol"] + 1.0 / speed:
            return True
        return any(self._tracks(t, rpm, speed, p) for p in self._recent)

    def _tracks(self, t: float, rpm: float, speed: float, p) -> bool:
        """p (önceki hizalı çift) -> şimdi: devir hızı izliyor. Hız ve devir birlikte yükseliyor ya da ikisi de sabitken
        devir rölantinin belirgin üstünde ve sönmüyor (boşta devir rölantiye iner)."""
        c = self.cfg
        if not (c["coast_min_s"] <= t - p[0] <= c["coast_win_s"] and p[1] >= c["min_rpm"] and p[2] > 0):
            return False
        if abs(math.log(speed / p[2]) - math.log(rpm / p[1])) > c["track_tol"] + 1.0 / speed:
            return False
        if speed - p[2] >= c["track_dv"] and rpm - p[1] >= c["track_rpm"]:
            return True
        return (rpm >= self.idle_rpm + c["steady_margin"] and p[1] >= self.idle_rpm + c["steady_margin"]
                and rpm - p[1] >= -c["steady_drop"])

    def _jump(self, dt: float, rp: float, rpm: float, vp: float, v: float) -> bool:
        """dt sürede devir rp -> rpm hızla düşerken hız vp -> v aynı oranda düşmedi (oran sıçradı): debriyaj."""
        c = self.cfg
        if (rp - rpm) / dt < c["decl_rate"] or rp - rpm < max(c["decl_min"], c["decl_drop"] * rp):
            return False
        lag = abs(v - vp) / dt * c["decl_lag"] / v
        return math.log(v / rpm) - math.log(vp / rp) >= c["decl_jump"] + c["tol_speed_q"] / v + lag

    def _speed_at(self, x: float):
        """Son iki ham hız örneğinden x anındaki hız (doğrusal iç/dış kestirim, en fazla 0,6 sn dışarı)."""
        s = self._speeds
        if not s:
            return None
        t2, v2 = s[-1]
        if len(s) < 2 or not 0 < t2 - s[0][0] <= 1.5:
            return v2 if abs(x - t2) <= 0.6 else None
        t1, v1 = s[0]
        if x > t2 + 0.6 or x < t1 - 0.6:
            return None
        return v1 + (v2 - v1) * (x - t1) / (t2 - t1)

    def _declutch(self, t: float, rpm: float) -> bool:
        """Ham devir akışında debriyaj: devir hızla düşüyor, hız (kestirim) aynı oranda düşmüyor."""
        c, lr = self.cfg, self._last_rpm
        if self.state == NEUTRAL or lr is None or rpm < c["min_rpm"]:
            return False
        tp, rp = lr
        if not 0 < t - tp <= 1.0:
            return False
        vt, vp = self._speed_at(t), self._speed_at(tp)
        if vt is None or vp is None or vt < c["coast_speed"] or vp <= 0:
            return False
        return self._jump(t - tp, rp, rpm, vp, vt)

    # --- öğrenme
    def _learn(self, t: float):
        c = self.cfg
        while self.win and t - self.win[0][0] > c["window_s"]:
            self.win.popleft()
        w = list(self.win)
        if len(w) < 3 or w[-1][0] - w[0][0] < c["window_s"] * 0.6:
            return
        rp = [s[1] for s in w]
        sp = [s[2] for s in w]
        mr, ms = sum(rp) / len(rp), sum(sp) / len(sp)
        if mr < c["min_learn_rpm"] or ms < c["min_learn_speed"]:
            return
        if max(sp) - min(sp) > c["max_dspeed"] or max(rp) - min(rp) > c["max_drpm"]:
            return
        rs = [s[2] / (s[1] / 1000.0) for s in w]
        if (max(rs) - min(rs)) / (sum(rs) / len(rs)) > c["max_spread"] + 1.0 / ms:
            return
        self._update_cluster(ms / (mr / 1000.0))

    def _update_cluster(self, r: float):
        """Kararlı gözlemi log histograma ekler; her reestimate_n gözlemde merkezleri yeniden kestirir."""
        c = self.cfg
        x = (math.log(r) - self._lmin) / self._bw - 0.5
        if x < -0.5 or x > self._nb - 0.5:
            return
        i0 = int(math.floor(x))
        f = x - i0
        if 0 <= i0 < self._nb:
            self.hist[i0] += 1 - f
        if i0 + 1 < self._nb:
            self.hist[i0 + 1] += f
        tot = sum(self.hist)
        if tot > c["hist_cap"]:                          # orantılı sönüm: eski veri yavaşça unutulur
            k = c["hist_cap"] / tot
            self.hist = [h * k for h in self.hist]
        self._pending += 1
        self.dirty = True
        if self._pending >= c["reestimate_n"]:
            self.reestimate()

    # --- kestirim: tepe bulma + akla yatkın şanzıman ataması
    def _peaks(self) -> list:
        """Düzleştirilmiş histogram tepeleri: [(log merkez, kütle)] artan sırada."""
        c, h, n = self.cfg, self.hist, self._nb
        sm = [sum(_KER[k + 4] * h[i + k] for k in range(-4, 5) if 0 <= i + k < n) for i in range(n)]
        thr = max(c["peak_min"], c["peak_frac"] * sum(h))
        cand = []
        for i in range(n):
            left = sm[i - 1] if i > 0 else 0.0
            right = sm[i + 1] if i < n - 1 else 0.0
            if sm[i] > left and sm[i] >= right:
                m = sum(h[max(0, i - 3):min(n, i + 4)])
                if m >= thr:
                    cand.append((i, m))
        merge = c["peak_merge"] / self._bw              # çok yakın tepeler birleşir (büyük olan kalır)
        cand.sort(key=lambda p: (-p[1], p[0]))
        kept = []
        for p in cand:
            if all(abs(p[0] - q[0]) >= merge for q in kept):
                kept.append(p)
        kept = sorted(kept[:max(c["max_peaks"], self.n + 2)])     # 6-7 vites: yedek tepe payı
        out = []
        for k, (i, _) in enumerate(kept):              # merkez: komşu tepelerin ortasına kadar ağırlıklı ortalama
            lo = (kept[k - 1][0] + i) / 2 if k > 0 else -1e9
            hi = (kept[k + 1][0] + i) / 2 if k < len(kept) - 1 else 1e9
            js = [j for j in range(max(0, i - 4), min(n, i + 5)) if lo < j < hi]
            w = sum(h[j] for j in js)
            if w > 0:
                cj = sum(h[j] * j for j in js) / w
                out.append((self._lmin + (cj + 0.5) * self._bw, w))
        return out

    def _fit(self, peaks: list, assign: list):
        """assign[j]: tepe j'nin vites indeksi (0..n-1) ya da None (atanmadı).
        Dönüş (maliyet, oranlar, ölçek, vites kütleleri) ya da None (akla yatkın değil)."""
        c, n, _LD = self.cfg, self.n, self._ld
        w = [math.sqrt(m) for _, m in peaks]
        used = [j for j in range(len(peaks)) if assign[j] is not None]
        sw = sum(w[j] for j in used)
        ls = sum(w[j] * (peaks[j][0] - _LD[assign[j]]) for j in used) / (sw + c["scale_prior_w"])
        if not math.log(c["scale_min"]) <= ls <= math.log(c["scale_max"]):
            return None
        cost = c["scale_prior_w"] * (ls / c["scale_sigma"]) ** 2
        for j in range(len(peaks)):
            if assign[j] is None:
                cost += c["drop_cost"] * w[j]
            else:
                cost += w[j] * ((peaks[j][0] - _LD[assign[j]] - ls) / c["shape_sigma"]) ** 2
        # vites başına log düzeltme: veri varsa tepenin kendisi, yoksa komşu düzeltmelerinden (şekil korunur)
        corr = [None] * n
        mass = [0.0] * n
        for j in used:
            corr[assign[j]] = peaks[j][0] - _LD[assign[j]]
            mass[assign[j]] = peaks[j][1]
        known = [g for g in range(n) if corr[g] is not None]
        full = list(corr)
        for g in range(n):
            if full[g] is not None:
                continue
            lo = [k for k in known if k < g]
            hi = [k for k in known if k > g]
            if lo and hi:
                a, b = lo[-1], hi[0]
                full[g] = corr[a] + (corr[b] - corr[a]) * (g - a) / (b - a)
            else:
                full[g] = corr[lo[-1]] if lo else corr[hi[0]]
        r = [math.exp(_LD[g] + full[g]) for g in range(n)]
        for g in range(1, n):
            if not c["step_min"] <= r[g] / r[g - 1] <= c["step_max"]:
                return None
        return cost, r, math.exp(ls), mass

    def reestimate(self) -> bool:
        """Histogramdan n merkezi yeniden kestirir (tüm artan atamalar denenir); değiştiyse True.

        Budama: art arda atanan iki tepe (vites g1 < g2) arasındaki log oran (g2-g1)*ln(step_min)..(g2-g1)*ln(step_max)
        dışındaysa o dal _fit'in adım denetiminden zaten geçemez (aradaki adımların çarpımı tam o orandır); atlanır.
        Sonuç budamasız aramayla aynıdır, 6-7 vitesde de deneme sayısı küçük kalır (fit_calls)."""
        self._pending = 0
        peaks = self._peaks()
        if not peaks:
            return False
        c, n = self.cfg, self.n
        lmin, lmax = math.log(c["step_min"]), math.log(c["step_max"])
        best = None
        calls = 0
        assign = [None] * len(peaks)

        def rec(j: int, next_g: int, last_j: int):
            nonlocal best, calls
            if j == len(peaks):
                calls += 1
                if next_g > 0:
                    f = self._fit(peaks, assign)
                    if f and (best is None or f[0] < best[0]):
                        best = f
                return
            assign[j] = None
            rec(j + 1, next_g, last_j)
            for g in range(next_g, n):
                if last_j >= 0:
                    d, st = g - assign[last_j], peaks[j][0] - peaks[last_j][0]
                    if st < d * lmin - 1e-9 or st > d * lmax + 1e-9:
                        continue
                assign[j] = g
                rec(j + 1, g + 1, j)
            assign[j] = None
        rec(0, 0, -1)
        self.fit_calls = calls                    # son kestirimde değerlendirilen atama sayısı (test/izleme)
        if best is None:
            return False
        _, r, s, mass = best
        changed = len(self.ratios) != n or any(abs(a - b) / b > 1e-4 for a, b in zip(r, self.ratios))
        self.ratios, self.scale = r, s
        self.counts = [int(round(m)) for m in mass]
        self.dirty = True
        return changed

    def fit(self, pairs) -> list:
        """Toplu öğrenme: pairs=[(t, rpm, speed)] sırayla beslenir; ratios döner."""
        for t, rpm, spd in pairs:
            self.update(t, rpm, spd)
        return self.ratios

    # --- girişler
    def push_rpm(self, t: float, rpm: float) -> Optional[int]:
        for pt, r, s in self.aligner.push_rpm(t, rpm):
            self._step(pt, r, s)
        if self._declutch(t, rpm):              # hizalı çifti beklemeden: debriyaj -> hemen boşta
            self.state, self._cand, self._cand_n = NEUTRAL, None, 0
            self._last_consistent = t
        self._last_rpm = (t, rpm)
        return self.gear

    def push_speed(self, t: float, speed: float) -> Optional[int]:
        self._speeds.append((t, speed))
        for pt, r, s in self.aligner.push_speed(t, speed):
            self._step(pt, r, s)
        return self.gear

    def update(self, t: float, rpm, speed, skew: float = 0.0) -> Optional[int]:
        """Hizalanmış çift. skew: devir ve hız örnekleri arasındaki süre; max_skew'den büyükse yok sayılır."""
        if rpm is None or speed is None or abs(skew) > self.cfg["max_skew"]:
            return self.gear_at(t)
        self._step(t, rpm, speed)
        return self.gear

    def _step(self, t: float, rpm: float, speed: float):
        c = self.cfg
        self.last_pair_t = t
        if rpm >= c["min_rpm"] and speed > 0:
            self.win.append((t, rpm, speed))
            self._learn(t)
        else:
            self.win.clear()
        if speed < 1.0 and rpm >= c["min_rpm"]:
            self._idle.append(rpm)                   # duruyor: rölanti devri
        raw = self.classify(rpm, speed)
        prev = self._recent[-1] if self._recent else None
        self._idle_cand = None
        if raw != NEUTRAL and self._clutch(t, rpm, speed, raw, prev):
            raw = NEUTRAL
        self._recent.append((t, rpm, speed))
        while self._recent and t - self._recent[0][0] > c["coast_win_s"] + 0.5:
            self._recent.popleft()
        if raw is None:
            self._cand, self._cand_n = None, 0
            if self.state is not None and t - self._last_consistent > c["unknown_hold_s"]:
                self.state = None
        else:
            self._last_consistent = t
            if raw == NEUTRAL:                       # boşta/debriyaj: histerezissiz, hemen
                self.state = NEUTRAL
                if self._idle_cand is None:
                    self._cand, self._cand_n = None, 0
                else:                                # kanıt bekleyen aday birikir (yayınlanmaz)
                    self._push_cand(t, rpm, speed, self._idle_cand)
            elif raw == self.state:
                self._cand, self._cand_n = None, 0
            else:
                self._push_cand(t, rpm, speed, raw)
                # boştan: aday boyunca devir ve hız birlikte arttı (oran kararlı): vites takılı, süre beklenmez (boşta devir
                # ancak gaza basınca artar, hız artmaz; debriyaj kavrarken devir alttan yükselse de hız sabit kalır)
                rise = (self.state == NEUTRAL and speed - self._cand_v0 >= c["track_dv"]
                        and rpm - self._cand_rpm0 >= c["track_rpm"])
                if self._cand_n >= c["hold_n"] and (self.state is None or rise or t - self._cand_t0 >= c["hold_s"]):
                    self.state, self._cand, self._cand_n = raw, None, 0
        self.tracker.update(t, rpm, self.gear)

    def _push_cand(self, t: float, rpm: float, speed: float, g: int):
        """Aday vitese örnek ekler: yalnızca oranı kararlıysa birikir (debriyaj bırakılırken/devir sönerken geçici
        bantlar sayılmaz)."""
        lr = math.log(speed / (rpm / 1000.0))
        tol = self.cfg["cand_tol"] + 1.0 / speed
        if g == self._cand and abs(lr - self._cand_r) <= tol:
            self._cand_n += 1
        elif g == self._cand and abs(lr - self._cand_last[1]) <= tol and not self._at_idle(rpm):
            # ilk örnekten kaydı (ör. ilk örnek debriyaj kayarken): aday önceki örnekten yeniden başlar. Rölanti bandında
            # değil: boşta kayarken oran yavaşça kayar, aday onu adım adım izlememeli
            lt, llr, lrpm, lv = self._cand_last
            self._cand_n, self._cand_t0, self._cand_r, self._cand_rpm0, self._cand_v0 = 2, lt, llr, lrpm, lv
        else:
            self._cand, self._cand_n, self._cand_t0, self._cand_r = g, 1, t, lr
            self._cand_rpm0, self._cand_v0 = rpm, speed
        self._cand_last = (t, lr, rpm, speed)
