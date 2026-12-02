"""Sürüş kaydı / vites tahmini / puanlama / koçluk birim testleri (Qt yok)."""
import json
import math
import os
import random
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
os.environ.setdefault("APPDATA", tempfile.mkdtemp())

from app import coach, scoring                              # noqa: E402
from app.gear import CFG, DEFAULT_RATIOS, GEAR_COUNTS, NEUTRAL, GearEstimator, default_ratios     # noqa: E402
CFG_GAP = CFG["gap_reset_s"]
from app.scoring import Sample                              # noqa: E402
from app.simulator import DriveCycle                        # noqa: E402
from app.trip import TripRecorder, list_trips, read_samples  # noqa: E402

T0 = 1_700_000_000.0


def run_cycle(loops=3, dt=0.3, seed=1, feed=None):
    """DriveCycle'dan ~3 Hz örnek üretir (hız tamsayı, devir 0.25 adım)."""
    c, rnd, t, out = DriveCycle(), random.Random(seed), 0.0, []
    while t < DriveCycle.LENGTH * loops:
        d = c.at(t)
        sp, rpm = round(d["speed"]), round(d["rpm"] * 4) / 4
        if feed:
            feed(T0 + t, rpm, sp, d)
        out.append((T0 + t, rpm, sp, d))
        t += dt + rnd.uniform(-0.05, 0.05)
    return out


def build_samples(loops=3):
    g = GearEstimator()
    S = []

    def feed(t, rpm, sp, d):
        S.append(Sample(t, rpm, sp, d["load"], round(d["coolant"]), None, None, g.update(t, rpm, sp)))
    run_cycle(loops, feed=feed)
    return S, g


class GearTest(unittest.TestCase):
    def test_recovers_five_ratios(self):
        S, g = build_samples(3)
        for got, true in zip(g.ratios, DriveCycle.TRUE_RATIOS):
            self.assertAlmostEqual(got / true, 1.0, delta=0.04, msg=(g.ratios, true))
        self.assertTrue(all(c > 0 for c in g.counts))
        self.assertEqual(sorted(g.ratios), g.ratios)

    def test_classify_and_none(self):
        g = GearEstimator()
        self.assertEqual(g.classify(2000, 58), 4)            # 29 km/s per 1000
        self.assertEqual(g.classify(2500, 19), 1)            # 7,6
        self.assertEqual(g.classify(850, 40), NEUTRAL)       # hareket hâlinde rölanti: boşta/debriyaj
        self.assertEqual(g.classify(900, 1), NEUTRAL)        # duruyor
        self.assertIsNone(g.classify(2000, 50))              # hiçbir merkeze uymuyor (25): geçiş/debriyaj
        self.assertIsNone(g.classify(None, 50))              # veri yok -> bilinmiyor
        self.assertIsNone(g.classify(0, 0))                  # motor kapalı -> bilinmiyor

    def test_hysteresis_and_unknown(self):
        g = GearEstimator()
        t = T0
        for _ in range(10):
            g.update(t, 2000, 43)                            # 3. vites
            t += 0.3
        self.assertEqual(g.gear, 3)
        g.update(t, 2000, 58)                                # tek sapan örnek vitesi değiştirmez
        t += 0.3
        self.assertEqual(g.gear, 3)
        for _ in range(3):                                   # kısa debriyaj (tutarsız) -> vites korunur
            g.update(t, 2000, 50)
            t += 0.3
        self.assertEqual(g.gear, 3)
        self.assertEqual(g.label(t), "3")
        self.assertEqual(g.label(t + 10), "—")               # veri eskidi -> bilinmiyor, "boş" değil
        self.assertIsNone(g.gear_at(t + 10))

    def test_alignment_rejects_stale_pairs(self):
        """Devir ve hız farklı anlarda okunuyor: hizalayıcı enterpolasyon yapar, skew büyükse çift atılır."""
        g = GearEstimator()
        t = T0
        # 2. viteste hızlanma: hız 20->40 km/s, devir = hız/14*1000 ; devir hızdan 0.4 sn önce okunuyor
        for i in range(40):
            sp = 20 + i * 0.5
            g.push_rpm(t, (sp - 0.2) / 14.0 * 1000)
            g.push_speed(t + 0.4, sp)
            t += 0.8
        self.assertEqual(g.gear, 2)
        g2 = GearEstimator()
        g2.update(T0, 2000, 43, skew=1.5)                    # çok eski devir: kullanılmaz
        self.assertIsNone(g2.state)

    def test_single_odd_peak_stays_plausible_and_old_model_discarded(self):
        """v3: öğrenme varsayılana bağlı değil; tek bir tuhaf tepe (32,8) bile akla yatkın bir şanzıman verir."""
        g = GearEstimator()
        t = T0
        for _ in range(400):
            g.update(t, 2000, 65.6)
            t += 0.3
        r = g.ratios
        self.assertTrue(all(1.15 - 1e-9 <= r[i + 1] / r[i] <= 2.1 + 1e-9 for i in range(4)), r)
        self.assertTrue(0.6 <= g.scale <= 1.6)
        self.assertIsNotNone(g.classify(2000, 65.6))          # öğrenilen tepe artık bir vites
        self.assertEqual(GearEstimator.from_dict({"ratios": [9, 16, 24, 31, 40], "counts": [1] * 5}).ratios,
                         DEFAULT_RATIOS)
        self.assertEqual(GearEstimator.from_dict({"v": 2, "ratios": [9, 16, 24, 31, 40]}).ratios, DEFAULT_RATIOS)

    def test_no_dead_gap_between_centers(self):
        g = GearEstimator()
        self.assertEqual(g.classify(2000, 32.2), 2)          # 16,1 = 2. merkezin %15 üstü: eski algoritmada boşluk
        self.assertEqual(g.classify(2000, 37.0), 3)          # 18,5
        self.assertIsNone(g.classify(2000, 34.7))            # 17,35 = 2-3 tam ortası: tutarsız (debriyaj)

    def test_shifts_detected(self):
        S, g = build_samples(1)
        ups = [s for s in g.shifts if s.up]
        self.assertGreaterEqual(len(ups), 3)
        late = [s for s in ups if (s.from_gear, s.to_gear) == (4, 5)]
        self.assertTrue(late and late[0].rpm > 3300, late)

    def test_persist(self):
        _, g = build_samples(1)
        g2 = GearEstimator.from_dict(json.loads(json.dumps(g.to_dict())))
        self.assertEqual(g2.ratios, [round(r, 3) for r in g.ratios])
        self.assertEqual(g2.counts, g.counts)
        self.assertLess(sum(abs(x - y) for x, y in zip(g.hist, g2.hist)), 0.05 * len(g.hist))
        g2.reestimate()                                      # kayıttan dönen histogram aynı oranları verir
        for x, y in zip(g.ratios, g2.ratios):
            self.assertAlmostEqual(x / y, 1.0, delta=0.005)


D = DEFAULT_RATIOS
CITY = [(4, 0, 0), (7, 14, 1), (12, 28, 2), (18, 42, 3), (30, 45, 3), (36, 55, 4), (56, 55, 4), (62, 40, 4),
        (66, 38, 3), (76, 35, 3), (80, 25, 2), (95, 25, 2), (100, 30, 2), (104, 40, 3), (110, 50, 4),
        (125, 52, 4), (128, 20, 4), (132, 0, 0), (136, 0, 0)]                 # şehir: 5. vites hiç yok
NO_FIRST = [(4, 0, 0), (6, 9, 1), (10, 26, 2), (15, 34, 2), (21, 46, 3), (27, 52, 4), (45, 52, 4), (49, 25, 4),
            (53, 0, 0), (58, 0, 0), (60, 9, 1), (63, 40, 2), (66, 58, 3), (71, 75, 4), (81, 106, 4),
            (85, 106, 5), (93, 112, 5, None, 9.0), (101, 112, 5, None, 9.0), (105, 60, 5), (111, 46, 5, 82),
            (117, 58, 5, 82), (127, 0, 0), (132, 0, 0)]                       # 1. vites yalnızca 0->9 km/s


def drive(ratios, segs=None, loops=4, seed=5):
    """Ayrı okunan devir/hız (0,15 sn kayma, gürültü, tamsayı hız) ile sürüş; son turda vites başına doğruluk."""
    cyc, g, rnd = DriveCycle(ratios, segs), GearEstimator(), random.Random(seed)
    t, ok, tot = 0.0, [0] * 5, [0] * 5
    while t < cyc.LENGTH * loops:
        d = cyc.at(t)
        g.push_rpm(T0 + t, round((d["rpm"] + rnd.gauss(0, 12)) * 4) / 4)
        d2 = cyc.at(t + 0.15)
        g.push_speed(T0 + t + 0.15, round(d2["speed"]))
        if t >= cyc.LENGTH * (loops - 1) and d2["gear"] and d2["speed"] >= 8:
            tot[d2["gear"] - 1] += 1
            ok[d2["gear"] - 1] += g.gear == d2["gear"]
        t += 0.3 + rnd.uniform(-0.05, 0.05)
    return g, [k / n if n else None for k, n in zip(ok, tot)]


class GearDiscoveryTest(unittest.TestCase):
    """Gerçek oranlar varsayılandan çok farklı araçlar: tepe bulma + şanzıman modeli doğru numaralamalı."""

    def check(self, true, segs=None, from_data=(1, 2, 3, 4, 5), tol=0.03):
        g, acc = drive(true, segs)
        for i in range(5):
            self.assertAlmostEqual(g.ratios[i] / true[i], 1.0, delta=tol if i + 1 in from_data else 0.06,
                                   msg=(i + 1, g.ratios, true))
            self.assertEqual(g.classify(2000, true[i] * 2), i + 1, (i + 1, g.ratios))   # her vites doğru
            self.assertEqual(g.counts[i] > 0, i + 1 in from_data, (i + 1, g.counts))   # veriden mi, şekilden mi
        for i, a in enumerate(acc):
            if a is not None and i + 1 in from_data:
                self.assertGreaterEqual(a, 0.6, (i + 1, acc))
        self.assertTrue(g.confident)
        return g, acc

    def test_scaled_up_125(self):                           # bildirilen C-Elysée durumu: 2. hiç, 3->4, 4->5
        g, acc = self.check([x * 1.25 for x in D])
        self.assertGreaterEqual(acc[1], 0.6)                 # 2. vites artık görünüyor

    def test_scaled_down_08(self):
        self.check([x * 0.8 for x in D])

    def test_non_uniform(self):
        self.check([8.2, 16.8, 24.0, 33.0, 40.0])

    def test_city_without_fifth(self):
        g, _ = self.check([x * 1.25 for x in D], CITY, from_data=(2, 3, 4))
        self.assertEqual(g.counts[4], 0)                     # 5. şekilden çıkarıldı

    def test_no_steady_first(self):
        g, _ = self.check([x * 1.25 for x in D], NO_FIRST, from_data=(2, 3, 4, 5))
        self.assertEqual(g.counts[0], 0)


def drive_n(true, loops=4, seed=5):
    """Genel profilli (DriveCycle.for_gearbox) sürüş, len(true) vitesli tahminciyle (Gear.kt driveN ile aynı)."""
    n = len(true)
    cyc, g, rnd = DriveCycle.for_gearbox(true), GearEstimator(n=n), random.Random(seed)
    t, ok, tot, calls = 0.0, [0] * n, [0] * n, 0
    while t < cyc.LENGTH * loops:
        d = cyc.at(t)
        g.push_rpm(T0 + t, round((d["rpm"] + rnd.gauss(0, 12)) * 4) / 4)
        d2 = cyc.at(t + 0.15)
        g.push_speed(T0 + t + 0.15, round(d2["speed"]))
        calls = max(calls, g.fit_calls)
        if t >= cyc.LENGTH * (loops - 1) and d2["gear"] and d2["speed"] >= 8:
            tot[d2["gear"] - 1] += 1
            ok[d2["gear"] - 1] += g.gear == d2["gear"]
        t += 0.3 + rnd.uniform(-0.05, 0.05)
    return g, [k / m if m else None for k, m in zip(ok, tot)], calls


class GearCountTest(unittest.TestCase):
    """Ayar "Vites sayısı" (4..7): aynı algoritma N vites için."""

    def check(self, true):
        n = len(true)
        g, acc, calls = drive_n(true)
        msg = (n, g.ratios, true, g.counts, acc, calls)
        self.assertEqual((g.n, len(g.ratios), len(g.counts)), (n, n, n))
        for i in range(n):
            self.assertAlmostEqual(g.ratios[i] / true[i], 1.0, delta=0.03, msg=msg)
            self.assertEqual(g.classify(2000, true[i] * 2), i + 1, msg)
            self.assertTrue(g.learned(i + 1), msg)
            self.assertGreaterEqual(acc[i], 0.75, msg)
        self.assertTrue(g.confident)
        self.assertTrue(1 <= calls <= 4000, msg)          # budanmış atama araması küçük kalır
        return g

    def test_defaults(self):
        self.assertEqual(default_ratios(5), DEFAULT_RATIOS)          # 5 ileri değişmedi
        for n in GEAR_COUNTS:
            r = default_ratios(n)
            self.assertEqual(len(r), n)
            self.assertTrue(all(1.15 <= r[i] / r[i - 1] <= 2.1 for i in range(1, n)), r)
            g = GearEstimator(n=n)
            self.assertEqual(g.ratios, r)
            for i in range(n):
                self.assertEqual(g.classify(2000, r[i] * 2), i + 1)
            self.assertIsNone(g.classify(2000, 2 * (r[0] * r[1]) ** 0.5))   # 1-2 tam ortası: tutarsız
        self.assertEqual(GearEstimator(n=3).n, 5)

    def test_four_speed(self):
        self.check([8.3, 15.2, 23.6, 33.5])

    def test_five_speed_generic_cycle(self):
        self.check(DriveCycle.TRUE_RATIOS)

    def test_six_speed(self):
        self.check([7.9, 13.8, 20.6, 27.4, 34.2, 41.5])

    def test_six_speed_scaled(self):
        self.check([x * 1.2 for x in default_ratios(6)])

    def test_seven_speed(self):
        self.check([7.4, 12.0, 17.3, 23.0, 29.2, 35.4, 42.6])

    def test_change_resets(self):
        g, _, _ = drive_n(DriveCycle.TRUE_RATIOS)
        self.assertTrue(g.confident)
        self.assertFalse(g.set_gear_count(5))
        self.assertTrue(g.set_gear_count(6))
        self.assertEqual((g.n, g.ratios, g.counts, sum(g.hist), g.state), (6, default_ratios(6), [0] * 6, 0.0, None))
        self.assertFalse(g.confident)
        true = [7.9, 13.8, 20.6, 27.4, 34.2, 41.5]
        cyc, t = DriveCycle.for_gearbox(true), 1000.0
        while t < 1000.0 + cyc.LENGTH * 3:
            d = cyc.at(t)
            g.update(T0 + t, d["rpm"], d["speed"])
            t += 0.25
        for a, b in zip(g.ratios, true):
            self.assertAlmostEqual(a / b, 1.0, delta=0.04, msg=g.ratios)
        d = json.loads(json.dumps(g.to_dict()))
        self.assertEqual(d["n"], 6)
        self.assertEqual(GearEstimator.from_dict(d, n=6).ratios, [round(r, 3) for r in g.ratios])
        other = GearEstimator.from_dict(d, n=5)                     # ayar farklı: öğrenme atılır
        self.assertEqual((other.n, other.ratios, sum(other.hist)), (5, DEFAULT_RATIOS, 0.0))

    def test_change_mid_trip_no_fake_shift(self):
        """Kayıt sırasında vites sayısı değişince eski numaralı vitesten yeni numaralıya sahte geçiş sayılmaz
        (puanlamada geç/erken vites büyütme cezası doğmasın); vites ~gap_reset_s sonra yeniden yayınlanır."""
        from app.gear import detect_shifts
        g, seq, t = GearEstimator(n=5), [], 0.0
        while t < 20:                                          # 5. vites (r=37): 74 km/s, 2000 d/dk
            seq.append((t, 2000.0, g.update(t, 2000.0, 74.0)))
            t += 0.25
        self.assertEqual(g.gear, 5)
        self.assertTrue(g.set_gear_count(6))                   # varsayılan 6 vites şeklinde r=37 -> 6. vites
        first = None
        while t < 40:
            x = g.update(t, 2000.0, 74.0)
            seq.append((t, 2000.0, x))
            if x is not None and first is None:
                first = t
            t += 0.25
        self.assertEqual(g.gear, 6)
        self.assertGreater(first, 20 + CFG_GAP)
        self.assertEqual(detect_shifts(seq), [])
        self.assertEqual(g.label(t), "6")

    def test_round_trip_and_old_v3(self):
        for n in GEAR_COUNTS:
            g, _, _ = drive_n([x * 1.1 for x in default_ratios(n)], loops=2)
            g2 = GearEstimator.from_dict(json.loads(json.dumps(g.to_dict())), n=n)
            self.assertEqual((g2.n, g2.counts), (n, g.counts))
            g2.reestimate()
            for x, y in zip(g.ratios, g2.ratios):
                self.assertAlmostEqual(x / y, 1.0, delta=0.005)
        old = {"v": 3, "ratios": [9.2, 17.5, 26.9, 36.2, 46.3], "counts": [50, 60, 70, 80, 90], "h0": 0, "h": []}
        g5 = GearEstimator.from_dict(old)                           # "n" yok: 5 vitesli yüklenir
        self.assertEqual((g5.n, g5.ratios, g5.counts), (5, old["ratios"], old["counts"]))
        self.assertEqual(GearEstimator.from_dict(old, n=6).ratios, default_ratios(6))

    def test_parity_with_kotlin_cycle(self):
        """segs_for, Simulator.kt segsFor ile aynı profili üretir (4 vites örneği)."""
        s = DriveCycle.segs_for([8.0, 15.0, 23.0, 32.0])
        self.assertEqual(s[0], (4.0, 0.0, 0))
        self.assertEqual(s[1], (7.0, 20.0, 1))
        self.assertEqual(s[-1][0], 4 + 8 * 4 + 12 + 6 * 2 + 8)


# --- boşa alma (debriyaj + boşta kayma): ayrı zamanlı devir/hız okumaları (Gear.kt GearTest ile aynı senaryolar)
X125 = [x * 1.25 for x in D]
BE4 = [7.73, 14.29, 23.11, 32.50, 40.47]
IDLE = 830.0


class Car:
    """10 ms adımlı basit araç: tl=[(t, devir, hız)], ev=evre başlangıçları. Evreler: ('stop', s), ('acc', vites, v, a)
    (1. viteste kalkışta kavrama kaydırır), ('cruise', s), ('egdec', v, a) viteste motor freni, ('shift', yeni, debriyaj_s)
    (debriyaj basılıyken devir rölantiye söner), ('neutral', v, a) debriyaj + boşta kayma (devir rölantiye söner).
    marks: tüm evre başlangıçları sırayla [(tür, t)]; idle: rölanti devri (soğuk motor için yüksek)."""

    def __init__(self, ratios, phases, tau=0.25, idle=IDLE):
        self.tl, self.ev, self.marks = [], {}, []
        IDLE = idle
        v, rpm, g, t, dt = 0.0, IDLE, 0, 0.0, 0.01
        for ph in phases:
            k = ph[0]
            self.ev[k] = t                                      # evrenin (son) başlangıcı
            self.marks.append((k, t))
            n = 0
            while True:
                if k == "stop":
                    if n * dt >= ph[1]:
                        break
                    v, g = 0.0, 0
                    rpm += (IDLE - rpm) * dt / tau
                elif k == "acc":
                    if v >= ph[2]:
                        break
                    g, v = ph[1], min(ph[2], v + ph[3] * 3.6 * dt)
                    rpm = max(v / ratios[g - 1] * 1000, 1150.0 if g == 1 else 0.0)
                elif k == "cruise":
                    if n * dt >= ph[1]:
                        break
                    rpm = v / ratios[g - 1] * 1000
                elif k == "egdec":
                    if v <= ph[1]:
                        break
                    v = max(ph[1], v - ph[2] * 3.6 * dt)
                    rpm = v / ratios[g - 1] * 1000
                elif k == "shift":
                    if n * dt >= ph[2] + 0.2:
                        g = ph[1]
                        break
                    if n * dt < ph[2]:
                        v -= 0.3 * 3.6 * dt
                        rpm += (IDLE - rpm) * dt / tau
                    else:                                       # kavrama bırakılıyor: devir yeni vitese
                        rpm += (v / ratios[ph[1] - 1] * 1000 - rpm) * min(1.0, dt / 0.06)
                elif k == "neutral":
                    if v <= ph[1]:
                        self.ev["stopped"] = t
                        break
                    g, v = 0, max(ph[1], v - ph[2] * 3.6 * dt)
                    rpm += (IDLE - rpm) * dt / tau
                self.tl.append((t, rpm, v))
                t += dt
                n += 1
        self.T = t

    def at(self, t):
        return self.tl[max(0, min(len(self.tl) - 1, int(round(t / 0.01))))]


def upto(ratios, top, v_end):
    """Duruştan top vitese kadar ~2400 d/dk'da vites değiştirerek hızlanma; son viteste v_end."""
    ph = [("stop", 5.0)]
    for g in range(1, top + 1):
        ph.append(("acc", g, v_end if g == top else ratios[g - 1] * 2.4, 1.6))
        if g < top:
            ph.append(("shift", g + 1, 0.45))
    return ph


def poll(car, g, seed=1):
    """Engine.pollLoop gibi: devir, hız (her istek 0,08..0,2 sn), ara sıra bir başka PID.
    [(t, durum, hist toplamı, devir ölçüm anı ya da None)]"""
    rnd, t, pub = random.Random(seed), 1.0, []
    while t < car.T - 0.3:
        for kind in ("rpm", "speed"):
            d = rnd.uniform(0.08, 0.2)
            _, rpm, v = car.at(t + d / 2)
            if kind == "rpm":
                g.push_rpm(t + d / 2, round((rpm + rnd.gauss(0, 15)) * 4) / 4)
            else:
                g.push_speed(t + d / 2, float(round(v)))
            t += d
            pub.append((t, g.state_at(t), sum(g.hist), t - d / 2 if kind == "rpm" else None))
        t += rnd.choice([0, 0, 0, 1]) * rnd.uniform(0.08, 0.2)
    return pub


def learned(ratios):
    """Oranları öğrenilmiş (sabit) tahminci."""
    return GearEstimator(list(ratios), [100] * 5, cfg={"reestimate_n": 10 ** 9})


class NeutralTest(unittest.TestCase):
    def test_declutch_coast_to_red_light_is_neutral_at_once(self):
        """Viteste giderken debriyaj + boşta kayarak kırmızıya: N, debriyajdan >= 0,15 sn sonraki ilk devir okumasıyla
        (gecikme yalnızca devir okuma aralığına bağlı, <= 0,6 sn), sahte 4./5. ya da geçiş yok."""
        worst = 0.0
        for ratios in (X125, BE4):
            for gear, v0 in ((3, 50), (3, 60), (4, 65), (5, 80)):
                for a in (0.5, 1.0, 2.0):
                    for seed in (1, 2, 3):
                        c = Car(ratios, upto(ratios, gear, v0) + [("cruise", 4.0), ("neutral", 0.0, a), ("stop", 2.0)])
                        g = learned(ratios)
                        pub = poll(c, g, seed)
                        td, ts = c.ev["neutral"], c.ev["stopped"]
                        msg = (ratios, gear, v0, a, seed)
                        before = [s for t, s, _, _ in pub if td - 1.0 <= t < td]
                        self.assertTrue(before and all(s == gear for s in before), (msg, before))
                        tn = next(t for t, s, _, _ in pub if t >= td and s == NEUTRAL)
                        first = next(t for t, _, _, tm in pub if tm is not None and tm >= td + 0.15)
                        worst = max(worst, tn - td)
                        self.assertLessEqual(tn, first + 1e-9, msg)
                        self.assertLessEqual(tn - td, 0.6, msg)
                        after = [s for t, s, _, _ in pub if tn <= t <= ts + 1.0]
                        self.assertTrue(all(s == NEUTRAL for s in after), (msg, sorted(set(after), key=str)))
                        self.assertEqual([s for s in g.shifts if s.t >= td], [], msg)
                        h = [hs for t, _, hs, _ in pub if td <= t <= ts]
                        self.assertEqual(h[0], h[-1], msg)            # boşta kayma öğrenmeye girmez
        self.assertGreater(worst, 0.0)

    def test_engine_braking_in_gear_stays_in_gear(self):
        """Viteste motor freni (devir hızı izliyor), sert fren dahil: vites korunur, N yok."""
        for ratios in (X125, BE4):
            for a in (1.2, 4.5):
                for seed in (1, 2, 3):
                    c = Car(ratios, upto(ratios, 4, 70) + [("cruise", 3.0), ("egdec", ratios[3] * 1.15, a), ("cruise", 2.0)])
                    g = learned(ratios)
                    pub = poll(c, g, seed)
                    seg = [s for t, s, _, _ in pub if t >= c.ev["egdec"] - 2.0]
                    self.assertTrue(seg and all(s == 4 for s in seg), ((ratios, a, seed), seg))

    def test_upshifts_still_detected_and_slow_clutch_gives_no_fake_fifth(self):
        for ratios in (X125, BE4):
            for seed in (1, 2, 3):
                c = Car(ratios, upto(ratios, 4, ratios[3] * 2.2) + [("cruise", 3.0)])
                g = learned(ratios)
                pub = poll(c, g, seed)
                self.assertEqual([(s.from_gear, s.to_gear) for s in g.shifts], [(1, 2), (2, 3), (3, 4)], seed)
                self.assertNotIn(5, [s for _, s, _, _ in pub])
                # 3 -> 4 geçişinde debriyaj 1 sn basılı (devir rölantiye yaklaşır): sahte 5. yok
                ph = upto(ratios, 3, ratios[2] * 2.0) + [("shift", 4, 1.0), ("acc", 4, ratios[3] * 2.0, 1.0), ("cruise", 4.0)]
                c = Car(ratios, ph)
                g = learned(ratios)
                pub = poll(c, g, seed)
                self.assertNotIn(5, [s for _, s, _, _ in pub], seed)
                self.assertIn((3, 4), [(s.from_gear, s.to_gear) for s in g.shifts])
                self.assertEqual(pub[-1][1], 4)

    def test_fifth_low_rpm_cruise_and_first_gear_crawl(self):
        for ratios in (X125, BE4):
            for seed in (1, 2, 3):
                ph = upto(ratios, 5, ratios[4] * 1.4) + [("egdec", ratios[4] * 1.15, 0.5), ("cruise", 15.0)]  # ~1150 d/dk
                c = Car(ratios, ph)
                g = learned(ratios)
                seg = [s for t, s, _, _ in poll(c, g, seed) if t > c.ev["cruise"] + 1.0]
                self.assertTrue(seg and all(s == 5 for s in seg), seed)
                c = Car(ratios, [("stop", 4.0), ("acc", 1, ratios[0] * IDLE / 1000, 1.0), ("cruise", 10.0)])  # 1. rölantide
                g = learned(ratios)
                seg = [s for t, s, _, _ in poll(c, g, seed) if t > c.T - 5.0]
                self.assertTrue(seg and all(s == 1 for s in seg), seed)

    def test_idle_rpm_learned_when_stopped(self):
        g = GearEstimator()
        self.assertEqual(g.idle_rpm, CFG["idle_rpm"])
        t = T0
        for i in range(20):
            g.update(t, 760 + (i % 3) * 5, 0)
            t += 0.3
        self.assertAlmostEqual(g.idle_rpm, 765, delta=6)
        self.assertEqual(g.classify(900, 40), NEUTRAL)       # 900 <= 765 + 150
        self.assertIsNone(g.classify(940, 31))               # 33: 4.-5. arası, öğrenilen rölanti bandı (915) dışında
        self.assertEqual(GearEstimator().classify(940, 31), NEUTRAL)   # varsayılan rölantiyle (980) bandın içinde
        for _ in range(40):
            g.update(t, 1300, 0)                             # soğuk motor / gaz: sınırlı
            t += 0.3
        self.assertEqual(g.idle_rpm, CFG["idle_hi"])

    @staticmethod
    def _eco_upshift(g, t, v0=19.0, acc_kmh_s=0.9):
        """2. viteste hızlanma, 0,4 sn debriyaj, rölanti bandında 3.'ye oturup yavaşça hızlanma (devir/hız tam)."""
        r2, r3 = DEFAULT_RATIOS[1], DEFAULT_RATIOS[2]
        out = []
        for i in range(15):                                   # 2. vites, ~1100 -> ~1350 d/dk
            v = 16 + i * 0.2
            g.update(t, v / r2 * 1000, float(round(v)))
            t += 0.2
        rp = v / r2 * 1000
        for k in (1, 2):                                      # debriyaj: devir hızla düşer, hız sabit
            g.update(t, rp - k * 230, float(round(v0)))
            t += 0.2
        v = v0
        while v / r3 * 1000 < g.idle_rpm + CFG["idle_band"]:  # 3. vites, devir rölanti bandında hızla birlikte artıyor
            g.update(t, v / r3 * 1000, float(round(v)))
            out.append(g.state)
            t += 0.2
            v += acc_kmh_s * 0.2
        return out

    def test_low_rpm_upshift_into_third_is_shown_while_accelerating(self):
        """Ekonomik sürüş: 2 -> 3 geçişi rölanti bandına (~890-980 d/dk) iniyor; devir hızla birlikte arttığı için
        3. vites bant içinde de gösterilir (N'de takılmaz; yavaş hızlanmada 'zorlanma' puanı da kaybolmaz)."""
        g = GearEstimator(list(DEFAULT_RATIOS), [100] * 5, cfg=dict(CFG, reestimate_n=10 ** 9))
        seq = self._eco_upshift(g, T0)
        self.assertIn(NEUTRAL, seq[:2])                       # debriyaj bırakılırken N
        self.assertEqual(seq[-1], 3, seq)
        self.assertNotIn(4, seq)
        self.assertNotIn(5, seq)

    def test_neutral_idle_noise_with_rising_speed_shows_no_gear(self):
        """Boşta yokuş aşağı (hız artıyor), rölanti devri gürültülü: 3./4. vites sanılmaz."""
        g = GearEstimator(list(DEFAULT_RATIOS), [100] * 5, cfg=dict(CFG, reestimate_n=10 ** 9))
        t = T0
        for i in range(10):
            g.update(t, 2000, 40.0)                           # 4. vites ~2000 d/dk (40/21,5 değil: 4. 29)
            t += 0.2
        noise = (0, 40, -25, 45, -10, 50, -30, 35, 5, 55)
        seen = []
        for i in range(60):
            g.update(t, 830 + noise[i % len(noise)], float(round(22 + i * 0.25)))
            seen.append(g.state)
            t += 0.2
        self.assertEqual(seen[-1], NEUTRAL)
        self.assertFalse([s for s in seen[5:] if s is not None and s >= 1], seen)

    def test_engine_off_sample_in_window_does_not_crash(self):
        """Pencerede devri 0 olan örnek (yuvarlanırken motor stop/okuma 0): log(0) bölme hatası yok."""
        g = GearEstimator()
        g.update(T0, 0.0, 14.0)
        self.assertIsNone(g.update(T0 + 0.6, 900.0, 12.0))
        self.assertEqual(g.update(T0 + 1.2, 905.0, 12.0), 2)

    def test_slow_third_near_idle_is_kept_not_neutral(self):
        """2 -> 3 geçişi rölanti bandına (rölanti + ~70) iniyor, sonra 3. viteste hafif gazla yavaşça hızlanma (pencere
        kuralına göre yavaş: 0,7 km/s/sn), sabit gidiş ve yavaşça rölanti + 70'e inerek gidiş: geçişteki kısa N'den sonra
        devir hızla birlikte artınca (adayın en düşük devirli örneğinden beri) 3. vites gösterilir ve hep korunur
        (belirsizlikte vites tutulur). Gazsız sabit gidiş tek başına kanıt değildir (boşta klimalı rölanti de öyle görünür)."""
        for ratios in (X125, BE4):
            v3 = ratios[2] * (IDLE + 70) / 1000
            for seed in (1, 2, 3):
                ph = upto(ratios, 1, ratios[0] * 2.0) + [("shift", 2, 0.4), ("acc", 2, v3 + 0.6, 1.0), ("shift", 3, 0.4),
                                                         ("acc", 3, v3 + 2.5, 0.2), ("cruise", 2.0),
                                                         ("egdec", ratios[2] * (IDLE + 70) / 1000, 0.15), ("cruise", 8.0)]
                c = Car(ratios, ph)
                g = learned(ratios)
                pub = poll(c, g, seed)
                t3 = c.ev["shift"] + 0.6                      # debriyaj bırakıldı (0,4 + 0,2 sn)
                seg = [s for t, s, _, _ in pub if t >= t3 + 4.0]
                self.assertTrue(seg and all(s == 3 for s in seg), (seed, sorted(set(seg), key=str)))
                self.assertIn((2, 3), [(s.from_gear, s.to_gear) for s in g.shifts])

    def test_slow_rise_from_lowest_candidate_sample_is_gear(self):
        """Boştan 3. vitese: adayın ilk örneği debriyaj kayarken (devir sonrakilerden yüksek), sonra devir ve hız yavaşça
        (pencere kuralının eşiğinin altında) birlikte artıyor: adayın en düşük devirli örneğinden beri artış vites kanıtıdır."""
        g = learned(BE4)
        for i in range(10):
            g.update(i * 0.3, 830.0, 0.0)                     # duruş: rölanti 830 öğrenilir, N
        t = 6.0
        g.update(t, 935.0, 21.0)                              # kavrama kayarken ilk örnek
        self.assertEqual(g.state, NEUTRAL)
        shown = []
        for k in range(12):
            rpm = 878.0 + 8.0 * k
            t += 0.3
            g.update(t, rpm, float(round(rpm * BE4[2] / 1000)))
            shown.append((rpm, g.state))
        self.assertEqual({s for rpm, s in shown if rpm < 918}, {NEUTRAL}, shown)
        self.assertEqual({s for rpm, s in shown if rpm >= 918}, {3}, shown)

    def test_coast_with_raised_idle_no_fake_gears(self):
        """Boşa alıp kırmızıya kayarken klima/elektrik yükü rölantiyi +110 d/dk yükseltiyor (öğrenilen rölanti 830): hız
        hafif düşerken devir rölanti + 110'da sabit. Oran 5./4./3. merkezlerinden geçse de sahte vites ve geçiş yok (sabit
        yüksek rölanti vites kanıtı değildir)."""
        for ratios in (X125, BE4):
            for seed in (1, 2, 3):
                c = Car(ratios, upto(ratios, 4, ratios[3] * 1.6) + [("cruise", 3.0), ("neutral", ratios[2] * 0.85, 0.12),
                                                                    ("neutral", 0.0, 1.5), ("stop", 2.0)])
                td = next(t for k, t in c.marks if k == "neutral")
                c.tl = [(t, rpm + (110.0 * (1 - math.exp(-(t - td) / 0.3)) if td <= t < c.ev["stopped"] else 0.0), v)
                        for t, rpm, v in c.tl]
                g = learned(ratios)
                pub = poll(c, g, seed)
                ts = c.ev["stopped"]
                msg = (ratios[0], seed)
                self.assertTrue(all(s == 4 for t, s, _, _ in pub if td - 1.0 <= t < td), msg)
                tn = next(t for t, s, _, _ in pub if t >= td and s == NEUTRAL)
                self.assertLessEqual(tn - td, 0.6, msg)
                self.assertEqual({s for t, s, _, _ in pub if tn <= t <= ts + 1.0}, {NEUTRAL}, msg)
                self.assertEqual([s for s in g.shifts if s.t >= td], [], msg)

    def test_eco_upshifts_reacquire_new_gear_quickly(self):
        """Ekonomik sürüş (1600 d/dk'da vites büyütme): her geçişte yeni vites debriyaj bırakıldıktan sonra hızla
        gösterilir (<= 1,4 sn; okuma aralığı ~0,2-0,4 sn), tüm geçişler kaydedilir, sonra N yok."""
        for ratios in (X125, BE4):
            for seed in (1, 2, 3):
                ph = [("stop", 4.0)]
                for gg in (1, 2, 3):
                    ph += [("acc", gg, ratios[gg - 1] * 1.6, 1.0), ("shift", gg + 1, 0.35)]
                ph += [("acc", 4, ratios[3] * 1.5, 0.6), ("cruise", 3.0)]
                c = Car(ratios, ph)
                g = learned(ratios)
                pub = poll(c, g, seed)
                self.assertEqual([(s.from_gear, s.to_gear) for s in g.shifts], [(1, 2), (2, 3), (3, 4)], seed)
                ends = [t + 0.55 for k, t in c.marks if k == "shift"]
                for gg, te in zip((2, 3, 4), ends):
                    shown = next(t for t, s, _, _ in pub if t >= te and s == gg)
                    self.assertLessEqual(shown - te, 1.4, (seed, gg))
                    nxt = [t for k, t in c.marks if k == "shift" and t > te] + [c.T]
                    self.assertNotIn(NEUTRAL, [s for t, s, _, _ in pub if shown <= t < nxt[0]], (seed, gg))

    def test_cold_idle_above_1000_is_learned_and_coast_is_neutral(self):
        """Soğuk motor rölantisi 1060 d/dk (eski üst sınır 1000'in üstünde): öğrenilir; viteste vites, boşa alıp kırmızıya
        kayarken hemen N, sahte vites/geçiş yok."""
        for ratios in (X125, BE4):
            for gear, v0 in ((3, 45), (4, 60)):
                for seed in (1, 2, 3):
                    c = Car(ratios, upto(ratios, gear, v0) + [("cruise", 4.0), ("neutral", 0.0, 1.0), ("stop", 2.0)], idle=1060.0)
                    g = learned(ratios)
                    pub = poll(c, g, seed)
                    self.assertAlmostEqual(g.idle_rpm, 1060, delta=15)
                    td, ts = c.ev["neutral"], c.ev["stopped"]
                    msg = (gear, v0, seed)
                    self.assertTrue(all(s == gear for t, s, _, _ in pub if td - 1.0 <= t < td), msg)
                    tn = next(t for t, s, _, _ in pub if t >= td and s == NEUTRAL)
                    self.assertLessEqual(tn - td, 0.6, msg)
                    self.assertEqual({s for t, s, _, _ in pub if tn <= t <= ts + 1.0}, {NEUTRAL}, msg)
                    self.assertEqual([s for s in g.shifts if s.t >= td], [], msg)

    def test_short_first_gear_launch_is_shown(self):
        """Kısa 1. vites kalkışı (kavrama ~1150 d/dk'da, ~1 sn sonra 1600'de 2.'ye): 1. vites gösterilir ve 1 -> 2 geçişi
        kaydedilir."""
        for ratios in (X125, BE4):
            for seed in (1, 2, 3, 4, 5):
                c = Car(ratios, [("stop", 4.0), ("acc", 1, ratios[0] * 1.6, 1.2), ("shift", 2, 0.3),
                                 ("acc", 2, ratios[1] * 1.6, 1.0), ("cruise", 2.0)])
                g = learned(ratios)
                pub = poll(c, g, seed)
                self.assertIn(1, [s for _, s, _, _ in pub], seed)
                self.assertEqual([(s.from_gear, s.to_gear) for s in g.shifts], [(1, 2)], seed)


class ScoringTest(unittest.TestCase):
    def test_cycle_events(self):
        S, _ = build_samples(1)
        r = scoring.analyze(S)
        types = {e["type"] for e in r["events"]}
        for want in ("harsh_accel", "harsh_brake", "over_rev", "lugging", "late_upshift", "unstable_speed",
                     "cold_abuse"):
            self.assertIn(want, types)
        self.assertTrue(all("t" in e and "ts" in e for e in r["events"]))
        self.assertTrue(0 <= r["total"] < 80)
        self.assertEqual(set(r["subs"]), set(scoring.SUBS))

    def test_calm_drive_scores_high(self):
        S, v = [], 0.0
        for i in range(600):                                 # 3 dk, yumuşak
            t = T0 + i * 0.3
            v = min(60.0, i * 0.1)
            S.append(Sample(t, max(850, v / 30.0 * 1000), round(v), 30, 85, None, None, 4 if v > 40 else None))
        r = scoring.analyze(S)
        self.assertGreaterEqual(r["total"], 85, r["subs"])
        self.assertFalse(r["events"], r["events"])

    def test_long_idle_and_traffic_stop_counts_as_idle(self):
        S = [Sample(T0 + i * 0.5, 800, 0, 20, 85, None, None, None) for i in range(300)]   # 150 sn
        r = scoring.analyze(S)
        self.assertIn("long_idle", [e["type"] for e in r["events"]])
        self.assertGreater(r["metrics"]["idle_share"], 0.9)
        self.assertLess(r["subs"]["Rölanti"], 60)

    @staticmethod
    def _moderate(t):
        """-1,5 m/s² ile 3 sn yavaşlama, sonra eski hıza dönüş (her 20 sn)."""
        p = t % 20
        if p < 5:
            return 60.0
        if p < 8:
            return 60 - (p - 5) * 1.5 * 3.6
        if p < 12:
            return 43.8
        return 43.8 + (p - 12) / 8 * 16.2

    def _samples(self, f, seconds=200, hz=2.0):
        out, t = [], 0.0
        while t <= seconds:
            v = f(t)
            out.append(Sample(T0 + t, 2000, None if v is None else float(round(v)), 40, 85, None, None, 3))
            t += 1 / hz
        return out

    def test_stale_speed_then_jump_is_not_harsh_brake(self):
        """Okuma döngüsü takılınca hız 2,5 sn aynı kalıp tek adımda gelir (gerçek -1,5 m/s²): sert fren değil
        (Android ScoringTest.staleHeldSpeedThenJumpOnDescentIsNotHarsh ile aynı)."""
        S = self._samples(lambda t: 60.0 if 5.0 <= t % 20 <= 7.5 else self._moderate(t))
        naive = scoring.CONFIG["harsh_brake_ms2"]
        self.assertTrue(any(b.speed - a.speed < naive * 3.6 for a, b in zip(S, S[2:])))   # eski 1 sn farkı tetiklenirdi
        self.assertNotIn("harsh_brake", [e["type"] for e in scoring.analyze(S)["events"]])

    def test_moderate_braking_not_harsh_and_true_hard_brake_detected(self):
        for peak in (1.5, 2.5, 3.0):
            def f(t, peak=peak):
                p = t % 20
                if p < 5:
                    return 65.0
                if p < 8:
                    return 65 - (p - 5) * peak * 3.6
                return 65 - 3 * peak * 3.6 if p < 12 else 65 - 3 * peak * 3.6 + (p - 12) / 8 * 3 * peak * 3.6
            self.assertNotIn("harsh_brake", [e["type"] for e in scoring.analyze(self._samples(f))["events"]], peak)
        hard = self._samples(lambda t: 70.0 if t < 60 else (70 - (t - 60) * 18 if t < 61.5 else 43.0), 150)
        ev = [e for e in scoring.analyze(hard)["events"] if e["type"] == "harsh_brake"]
        self.assertEqual(len(ev), 1)
        self.assertLessEqual(ev[0]["value"], -4.0)

    def test_single_sample_speed_spike_is_not_harsh(self):
        S = self._samples(lambda t: 50.0 + (14.0 if t == 80.0 else 0.0), 150)
        types = [e["type"] for e in scoring.analyze(S)["events"]]
        self.assertNotIn("harsh_brake", types)
        self.assertNotIn("harsh_accel", types)

    def test_real_hard_brake_with_jittered_obd_timing_detected(self):
        """OBD okuma anı tikten 0..0,45 sn geride: gerçek -6,5 m/s² frende iki örnek arası adım > 10 m/s²'ye çıkar;
        "fiziksel olmayan" sayılıp türev tepede bölünmemeli (Android realHardBrakeWithJitteredObdTimingIsDetected)."""
        def v(t):
            return 70.0 if t < 60 else (70 - (t - 60) * 6.5 * 3.6 if t < 62.3 else 70 - 2.3 * 6.5 * 3.6)
        S = [Sample(T0 + i * 0.5, 2000, float(round(v(i * 0.5 - (0.45 if i % 2 else 0.0)))), 40, 85, None, None, 3)
             for i in range(241)]
        self.assertTrue(any((a.speed - b.speed) / 3.6 / 0.5 > 10 for a, b in zip(S, S[1:])))
        ev = [e for e in scoring.analyze(S)["events"] if e["type"] == "harsh_brake"]
        self.assertEqual(len(ev), 1)
        self.assertLessEqual(ev[0]["value"], -5.0)

    def test_lonely_drop_after_long_constant_run_is_not_harsh(self):
        """Uzun sabit hızdan sonra tek örneklik okuma hatası (40 / 80 km/s): sıçrama atılır, bayat aralığa yayılıp
        dönüşü sahte olay olmaz (Android lonelyDropAfterLongConstantRunIsNotHarsh)."""
        S = self._samples(lambda t: 40.0 if t == 90.0 else (80.0 if t == 120.0 else 60.0))
        types = [e["type"] for e in scoring.analyze(S)["events"]]
        self.assertNotIn("harsh_brake", types)
        self.assertNotIn("harsh_accel", types)

    def test_thresholds_in_config(self):
        cfg = dict(scoring.CONFIG, over_rev_rpm=9000, harsh_accel_ms2=99, harsh_brake_ms2=-99)
        S, _ = build_samples(1)
        types = {e["type"] for e in scoring.analyze(S, cfg)["events"]}
        self.assertFalse({"over_rev", "harsh_accel", "harsh_brake"} & types)

    def test_coach(self):
        S, _ = build_samples(1)
        tips = coach.tips(scoring.analyze(S))
        self.assertTrue(3 <= len(tips) <= 5)
        self.assertEqual(tips[0]["kind"], "warn")
        self.assertIn("d/dk", " ".join(t["text"] for t in tips))


class TripTest(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.mkdtemp()

    def rec(self, **cfg):
        return TripRecorder(cfg, base=self.dir)

    def test_auto_start_and_no_auto_stop(self):
        r = self.rec()
        for i in range(20):
            self.assertIsNone(r.feed(T0 + i, 800, 0))
        self.assertFalse(r.active)
        self.assertEqual(r.feed(T0 + 20, 1500, 12), "started")
        self.assertTrue(r.active)
        self.assertGreaterEqual(len(r.samples), 10)           # ön tampon dahil
        for i in range(1, 700):                                # 11+ dk duruş: sürüş SÜRER
            r.feed(T0 + 20 + i, 800, 0)
        self.assertTrue(r.active and not r.paused)
        self.assertFalse(r.stalled(T0 + 719))

    def test_auto_start_setting_off(self):
        r = self.rec(auto_start=False)
        for i in range(30):
            r.feed(T0 + i, 2000, 50)
        self.assertFalse(r.active)
        r.start(T0 + 31)
        self.assertTrue(r.active)

    def test_pause_resume_same_trip(self):
        r = self.rec(auto_start=False)
        r.start(T0)
        for i in range(30):
            r.feed(T0 + i * 0.3, 2000, 50)
        r.pause(T0 + 10)
        self.assertTrue(r.paused and r.active)
        n = len(r.samples)
        self.assertEqual(r.feed(T0 + 300, 2000, 50), "resumed")      # 5 dk sonra aynı sürüşe devam
        self.assertEqual(len(r.samples), n + 1)
        self.assertEqual(len(r.pauses), 1)
        self.assertTrue(r.active and not r.paused)

    def test_stalled_detection(self):
        r = self.rec(auto_start=False)
        r.start(T0)
        r.feed(T0 + 1, 2000, 50)
        self.assertFalse(r.stalled(T0 + 5))
        self.assertTrue(r.stalled(T0 + 20))

    def test_stop_saves_csv_json(self):
        r = self.rec()
        S = run_cycle(1, feed=lambda t, rpm, sp, d: r.feed(t, rpm, sp, d["load"], d["coolant"]))
        self.assertTrue(r.active)
        sm = r.stop(S[-1][0])
        self.assertIsNotNone(sm)
        self.assertFalse(r.active)
        lst = list_trips(self.dir)
        self.assertEqual(len(lst), 1)
        self.assertEqual(lst[0]["total"], sm["total"])
        self.assertGreater(len(read_samples(os.path.join(self.dir, sm["csv"]))), 100)
        self.assertTrue(sm["tips"])
        self.assertTrue(sm["metrics"]["distance_km"] > 1)
        self.assertFalse(os.path.exists(os.path.join(self.dir, "unfinished.csv")))

    def test_autosave_and_recovery(self):
        r = self.rec(autosave_s=30)
        t = T0
        for i in range(400):                                   # ~2 dk
            t = T0 + i * 0.3
            r.feed(t, 2000, 50 if i > 5 else 0)
        self.assertTrue(os.path.exists(os.path.join(self.dir, "unfinished.csv")))
        r2 = self.rec()                                        # "çökme" sonrası yeni oturum
        data = r2.find_unfinished()
        self.assertIsNotNone(data)
        self.assertGreater(data["n"], 100)
        r2.resume_unfinished(data)
        self.assertTrue(r2.active and r2.paused)
        n = len(r2.samples)
        self.assertEqual(r2.feed(t + 120, 2000, 50), "resumed")
        self.assertEqual(len(r2.samples), n + 1)
        self.assertIsNotNone(r2.stop(t + 130))
        self.assertIsNone(self.rec().find_unfinished())

    def test_too_short_not_saved(self):
        r = self.rec(auto_start=False)
        r.start(T0)
        r.feed(T0 + 1, 800, 0)
        self.assertIsNone(r.stop(T0 + 2))
        self.assertEqual(list_trips(self.dir), [])


if __name__ == "__main__":
    unittest.main(verbosity=2)
