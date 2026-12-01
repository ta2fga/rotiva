package com.ta2fga.rotiva

import com.ta2fga.rotiva.core.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GearTest {
    @Test fun classifyUsesNearestRatio() {
        val g = GearEstimator()
        assertEquals(3, g.classify(2000.0, 43.0))           // 21,5
        assertEquals(1, g.classify(2000.0, 15.0))           // 7,5
        assertEquals(5, g.classify(2000.0, 74.0))           // 37
        assertEquals(NEUTRAL, g.classify(850.0, 40.0))      // hareket hâlinde rölanti: boşta/debriyaj
        assertEquals(NEUTRAL, g.classify(900.0, 1.0))       // duruyor
        assertNull(g.classify(2000.0, 50.0))                // 25: hiçbir merkeze uymuyor -> tutarsız, boşta DEĞİL
        assertNull(g.classify(null, 50.0))
        assertNull(g.classify(0.0, 0.0))                    // motor kapalı
    }

    @Test fun learnsTrueRatiosFromDriveCycle() {
        val cyc = DriveCycle()
        val g = GearEstimator()
        var t = 0.0
        while (t < 131.0 * 3) { val p = cyc.at(t); g.update(t, p.rpm, p.speed); t += 0.2 }
        for (i in 0 until 5) {
            val truth = DriveCycle.TRUE_RATIOS[i]
            assertEquals("vites ${i + 1}", truth, g.ratios[i], truth * 0.05)
            assertTrue("vites ${i + 1} öğrenildi", g.counts[i] > 0)
        }
        assertTrue(g.shifts.isNotEmpty())
        assertTrue(g.shifts.any { it.up })
    }

    @Test fun debounceAndShiftDetection() {
        val g = GearEstimator()
        var t = 0.0
        repeat(10) { g.update(t, 3000.0, 42.0); t += 0.2 }   // 2. vites (14)
        assertEquals(2, g.gear)
        repeat(10) { g.update(t, 2000.0, 43.0); t += 0.2 }   // 3. vites (21,5)
        assertEquals(3, g.gear)
        val sh = g.shifts.last()
        assertEquals(2, sh.fromGear); assertEquals(3, sh.toGear)
        assertEquals(3000.0, sh.rpm, 1.0)
    }

    @Test fun hysteresisHoldsGearThroughClutchAndGoesUnknownWhenStale() {
        val g = GearEstimator()
        var t = 0.0
        repeat(10) { g.update(t, 2000.0, 43.0); t += 0.3 }
        assertEquals(3, g.gear)
        g.update(t, 2000.0, 58.0); t += 0.3                  // tek sapan örnek (4.) vitesi değiştirmez
        assertEquals(3, g.gear)
        repeat(3) { g.update(t, 2000.0, 50.0); t += 0.3 }    // kısa tutarsızlık (debriyaj) -> korunur
        assertEquals(3, g.gear)
        assertEquals("3", g.label(t))
        assertEquals("—", g.label(t + 10))                   // veri eski: bilinmiyor, "boş" değil
        repeat(10) { g.update(t, 2000.0, 50.0); t += 0.3 }   // uzun tutarsızlık -> bilinmiyor
        assertNull(g.stateAt(t))
        repeat(6) { g.update(t, 820.0, 45.0); t += 0.3 }     // rölantide 45 km/s: boşta (N)
        assertEquals("N", g.label(t))
        assertNull(g.gear)
    }

    @Test fun alignerInterpolatesSeparateRpmAndSpeedReads() {
        val g = GearEstimator()
        var t = 0.0
        // 2. viteste hızlanma; devir hızdan 0,4 sn önce okunuyor (gerçek BLE sırası)
        for (i in 0 until 40) {
            val sp = 20 + i * 0.5
            g.pushRpm(t, (sp - 0.25) / 14.0 * 1000)
            g.pushSpeed(t + 0.4, sp)
            t += 0.8
        }
        assertEquals(2, g.gear)
        // çok farklı anlarda okunmuş çift yok sayılır
        val g2 = GearEstimator()
        g2.update(0.0, 2000.0, 43.0, skew = 1.5)
        assertNull(g2.stateAt(0.0))
        // hizalayıcı: köşeli iki devir arasında doğrusal enterpolasyon
        val a = PairAligner()
        assertTrue(a.pushRpm(0.0, 1000.0).isEmpty())
        assertTrue(a.pushSpeed(0.5, 20.0).isEmpty())         // sonraki devir bekleniyor
        val p = a.pushRpm(1.0, 2000.0).single()
        assertEquals(1500.0, p.second, 1e-6)
    }

    /** v3: öğrenme varsayılana bağlı değil (eski ±%18 sınırı kalktı); tek bir tuhaf tepe bile akla yatkın şanzıman verir. */
    @Test fun singleOddPeakStaysPlausibleAndOldModelDiscarded() {
        val g = GearEstimator()
        var t = 0.0
        repeat(400) { g.update(t, 2000.0, 65.6); t += 0.3 }  // 32,8: varsayılan 4. ile 5. arası
        for (i in 0 until 4) { val st = g.ratios[i + 1] / g.ratios[i]; assertTrue("adım $st", st >= 1.15 - 1e-9 && st <= 2.1 + 1e-9) }
        assertTrue(g.scale in 0.6..1.6)
        assertNotNull(g.classify(2000.0, 65.6))              // öğrenilen tepe artık bir vites
        val old = JSONObject().put("ratios", JSONArray(listOf(9.0, 16.0, 24.0, 31.0, 40.0))).put("counts", JSONArray(listOf(1, 1, 1, 1, 1)))
        assertArrayEquals(DEFAULT_RATIOS, GearEstimator.fromJson(old).ratios, 1e-9)
        assertArrayEquals(DEFAULT_RATIOS, GearEstimator.fromJson(JSONObject(old.toString()).put("v", 2)).ratios, 1e-9)
    }

    @Test fun noDeadGapBetweenCenters() {
        val g = GearEstimator()
        assertEquals(2, g.classify(2000.0, 32.2))           // 16,1 = 2. merkezin %15 üstü: eski algoritmada boşluk
        assertEquals(3, g.classify(2000.0, 37.0))           // 18,5
        assertNull(g.classify(2000.0, 34.7))                // 17,35 = 2-3 tam ortası: tutarsız (debriyaj)
    }

    @Test fun persistenceRoundTrip() {
        val g = GearEstimator(doubleArrayOf(7.9, 14.8, 21.9, 29.5, 38.1), intArrayOf(5, 6, 7, 8, 9))
        val g2 = GearEstimator.fromJson(g.toJson())
        assertArrayEquals(g.ratios, g2.ratios, 1e-6)
        assertArrayEquals(g.counts, g2.counts)
        // histogramla: kayıttan dönen model aynı oranları yeniden kestirir
        val (g3, _) = drive(scaled(1.25))
        val g4 = GearEstimator.fromJson(JSONObject(g3.toJson().toString()))
        assertArrayEquals(g3.ratios, g4.ratios, 1e-3)
        assertArrayEquals(g3.counts, g4.counts)
        var diff = 0.0
        for (i in g3.hist.indices) diff += Math.abs(g3.hist[i] - g4.hist[i])
        assertTrue(diff < 0.05 * g3.hist.size)
        g4.reestimate()
        for (i in 0 until 5) assertEquals(g3.ratios[i], g4.ratios[i], g3.ratios[i] * 0.005)
    }

    // --- gerçek oranları varsayılandan çok farklı araçlar: tepe bulma + şanzıman modeli doğru numaralamalı

    private fun scaled(k: Double) = DoubleArray(5) { DEFAULT_RATIOS[it] * k }

    /** Ayrı okunan devir/hız (0,15 sn kayma, gürültü, tamsayı hız) ile sürüş; son turda vites başına doğruluk. */
    private fun drive(ratios: DoubleArray, segs: List<DriveCycle.Seg> = DriveCycle.SEGS, loops: Int = 4, seed: Long = 5):
        Pair<GearEstimator, Array<Double?>> {
        val cyc = DriveCycle(ratios, segs)
        val g = GearEstimator()
        val rnd = java.util.Random(seed)
        val ok = IntArray(5); val tot = IntArray(5)
        var t = 0.0
        while (t < cyc.length * loops) {
            val p = cyc.at(t)
            g.pushRpm(t, Math.round((p.rpm + rnd.nextGaussian() * 12) * 4) / 4.0)
            val p2 = cyc.at(t + 0.15)
            g.pushSpeed(t + 0.15, Math.round(p2.speed).toDouble())
            val tg = p2.gear
            if (t >= cyc.length * (loops - 1) && tg != null && p2.speed >= 8) {
                tot[tg - 1]++
                if (g.gear == tg) ok[tg - 1]++
            }
            t += 0.3 + (rnd.nextDouble() - 0.5) * 0.1
        }
        return g to Array(5) { if (tot[it] > 0) ok[it].toDouble() / tot[it] else null }
    }

    private fun check(truth: DoubleArray, segs: List<DriveCycle.Seg> = DriveCycle.SEGS, fromData: Set<Int> = setOf(1, 2, 3, 4, 5)):
        Pair<GearEstimator, Array<Double?>> {
        val (g, acc) = drive(truth, segs)
        val msg = "oranlar=${g.ratios.joinToString()} gerçek=${truth.joinToString()} sayaç=${g.counts.joinToString()} doğruluk=${acc.joinToString()}"
        for (i in 0 until 5) {
            val gear = i + 1
            assertEquals("vites $gear $msg", truth[i], g.ratios[i], truth[i] * (if (gear in fromData) 0.03 else 0.06))
            assertEquals("vites $gear $msg", gear, g.classify(2000.0, truth[i] * 2))      // her vites doğru sınıflanır
            assertEquals("vites $gear veriden mi $msg", gear in fromData, g.counts[i] > 0)
            val a = acc[i]
            if (a != null && gear in fromData) assertTrue("vites $gear doğruluk $msg", a >= 0.6)
        }
        assertTrue(msg, g.confident)
        return g to acc
    }

    private val CITY = listOf(                                 // şehir: 5. vites hiç yok
        DriveCycle.Seg(4.0, 0.0, 0), DriveCycle.Seg(7.0, 14.0, 1), DriveCycle.Seg(12.0, 28.0, 2), DriveCycle.Seg(18.0, 42.0, 3),
        DriveCycle.Seg(30.0, 45.0, 3), DriveCycle.Seg(36.0, 55.0, 4), DriveCycle.Seg(56.0, 55.0, 4), DriveCycle.Seg(62.0, 40.0, 4),
        DriveCycle.Seg(66.0, 38.0, 3), DriveCycle.Seg(76.0, 35.0, 3), DriveCycle.Seg(80.0, 25.0, 2), DriveCycle.Seg(95.0, 25.0, 2),
        DriveCycle.Seg(100.0, 30.0, 2), DriveCycle.Seg(104.0, 40.0, 3), DriveCycle.Seg(110.0, 50.0, 4), DriveCycle.Seg(125.0, 52.0, 4),
        DriveCycle.Seg(128.0, 20.0, 4), DriveCycle.Seg(132.0, 0.0, 0), DriveCycle.Seg(136.0, 0.0, 0),
    )
    private val NO_FIRST = listOf(                             // 1. vites yalnızca 0->9 km/s (kararlı 1. yok)
        DriveCycle.Seg(4.0, 0.0, 0), DriveCycle.Seg(6.0, 9.0, 1), DriveCycle.Seg(10.0, 26.0, 2), DriveCycle.Seg(15.0, 34.0, 2),
        DriveCycle.Seg(21.0, 46.0, 3), DriveCycle.Seg(27.0, 52.0, 4), DriveCycle.Seg(45.0, 52.0, 4), DriveCycle.Seg(49.0, 25.0, 4),
        DriveCycle.Seg(53.0, 0.0, 0), DriveCycle.Seg(58.0, 0.0, 0), DriveCycle.Seg(60.0, 9.0, 1), DriveCycle.Seg(63.0, 40.0, 2),
        DriveCycle.Seg(66.0, 58.0, 3), DriveCycle.Seg(71.0, 75.0, 4), DriveCycle.Seg(81.0, 106.0, 4), DriveCycle.Seg(85.0, 106.0, 5),
        DriveCycle.Seg(93.0, 112.0, 5, null, 9.0), DriveCycle.Seg(101.0, 112.0, 5, null, 9.0), DriveCycle.Seg(105.0, 60.0, 5),
        DriveCycle.Seg(111.0, 46.0, 5, 82.0), DriveCycle.Seg(117.0, 58.0, 5, 82.0), DriveCycle.Seg(127.0, 0.0, 0), DriveCycle.Seg(132.0, 0.0, 0),
    )

    /** Bildirilen C-Elysée durumu (gerçek ≈ varsayılan × 1,25): eskiden 2. hiç görünmüyor, 3 -> 4, 4 -> 5 idi. */
    @Test fun discoversGearboxScaledUp125() {
        val (_, acc) = check(scaled(1.25))
        assertTrue(acc[1]!! >= 0.6)                          // 2. vites artık görünüyor
    }

    @Test fun discoversGearboxScaledDown08() { check(scaled(0.8)) }

    @Test fun discoversNonUniformGearbox() { check(doubleArrayOf(8.2, 16.8, 24.0, 33.0, 40.0)) }

    @Test fun cityDriveWithoutFifthInfersFifthFromShape() {
        val (g, _) = check(scaled(1.25), CITY, setOf(2, 3, 4))
        assertEquals(0, g.counts[4])
        assertFalse(g.learned(5))
    }

    @Test fun driveWithoutSteadyFirstInfersFirstFromShape() {
        val (g, _) = check(scaled(1.25), NO_FIRST, setOf(2, 3, 4, 5))
        assertEquals(0, g.counts[0])
    }

    // --- vites sayısı ayarı (4..7)

    /** Genel profilli (DriveCycle.forGearbox) sürüş, n vitesli tahminciyle; son turda vites başına doğruluk. */
    private fun driveN(truth: DoubleArray, loops: Int = 4, seed: Long = 5): Triple<GearEstimator, Array<Double?>, Int> {
        val n = truth.size
        val cyc = DriveCycle.forGearbox(truth)
        val g = GearEstimator(nGears = n)
        val rnd = java.util.Random(seed)
        val ok = IntArray(n); val tot = IntArray(n)
        var maxCalls = 0
        var t = 0.0
        while (t < cyc.length * loops) {
            val p = cyc.at(t)
            g.pushRpm(t, Math.round((p.rpm + rnd.nextGaussian() * 12) * 4) / 4.0)
            val p2 = cyc.at(t + 0.15)
            g.pushSpeed(t + 0.15, Math.round(p2.speed).toDouble())
            maxCalls = maxOf(maxCalls, g.fitCalls)
            val tg = p2.gear
            if (t >= cyc.length * (loops - 1) && tg != null && p2.speed >= 8) {
                tot[tg - 1]++
                if (g.gear == tg) ok[tg - 1]++
            }
            t += 0.3 + (rnd.nextDouble() - 0.5) * 0.1
        }
        return Triple(g, Array(n) { if (tot[it] > 0) ok[it].toDouble() / tot[it] else null }, maxCalls)
    }

    private fun checkN(truth: DoubleArray): Triple<GearEstimator, Array<Double?>, Int> {
        val res = driveN(truth)
        val (g, acc, calls) = res
        val n = truth.size
        val msg = "n=$n oranlar=${g.ratios.joinToString()} gerçek=${truth.joinToString()} sayaç=${g.counts.joinToString()} " +
            "doğruluk=${acc.joinToString()} atama=$calls"
        assertEquals(msg, n, g.n)
        assertEquals(msg, n, g.ratios.size)
        assertEquals(msg, n, g.counts.size)
        for (i in 0 until n) {
            val gear = i + 1
            assertEquals("vites $gear $msg", truth[i], g.ratios[i], truth[i] * 0.03)
            assertEquals("vites $gear $msg", gear, g.classify(2000.0, truth[i] * 2))
            assertTrue("vites $gear öğrenildi $msg", g.learned(gear))
            assertTrue("vites $gear doğruluk $msg", acc[i]!! >= 0.75)
        }
        assertTrue(msg, g.confident)
        assertTrue(msg, calls in 1..4000)                     // budanmış atama araması küçük kalır
        return res
    }

    @Test fun defaultsPerGearCountArePlausible() {
        assertArrayEquals(DEFAULT_RATIOS, defaultRatios(5), 0.0)   // 5 ileri değişmedi
        for (n in GEAR_COUNTS) {
            val r = defaultRatios(n)
            assertEquals(n, r.size)
            for (i in 1 until n) { val st = r[i] / r[i - 1]; assertTrue("n=$n adım $st", st in 1.15..2.1) }
            val g = GearEstimator(nGears = n)
            assertArrayEquals(r, g.ratios, 0.0)
            for (i in 0 until n) assertEquals("n=$n", i + 1, g.classify(2000.0, r[i] * 2))
            assertNull(g.classify(2000.0, 2 * kotlin.math.sqrt(r[0] * r[1])))   // 1-2 tam ortası: tutarsız
        }
        assertEquals(DEFAULT_GEAR_COUNT, GearEstimator(nGears = 3).n)          // desteklenmeyen -> 5
        assertEquals(5, GearEstimator(nGears = 9).ratios.size)
    }

    @Test fun learnsFourSpeed() { checkN(doubleArrayOf(8.3, 15.2, 23.6, 33.5)) }

    @Test fun learnsFiveSpeedGenericCycle() { checkN(DriveCycle.TRUE_RATIOS) }

    @Test fun learnsSixSpeed() { checkN(doubleArrayOf(7.9, 13.8, 20.6, 27.4, 34.2, 41.5)) }

    @Test fun learnsSixSpeedScaled() { checkN(DoubleArray(6) { defaultRatios(6)[it] * 1.2 }) }

    @Test fun learnsSevenSpeed() {
        val t0 = System.nanoTime()
        checkN(doubleArrayOf(7.4, 12.0, 17.3, 23.0, 29.2, 35.4, 42.6))
        assertTrue("süre", (System.nanoTime() - t0) / 1e9 < 5.0)
    }

    @Test fun changingGearCountResetsLearning() {
        val (g, _, _) = driveN(DriveCycle.TRUE_RATIOS)
        assertTrue(g.confident)
        assertFalse(g.setGearCount(5))                       // aynı sayı: dokunulmaz
        assertTrue(g.confident)
        assertTrue(g.setGearCount(6))
        assertEquals(6, g.n)
        assertArrayEquals(defaultRatios(6), g.ratios, 0.0)
        assertArrayEquals(IntArray(6), g.counts)
        assertEquals(0.0, g.hist.sum(), 0.0)
        assertNull(g.state)
        assertFalse(g.confident)
        assertTrue(g.dirty)
        // sıfırdan 6 vitesli öğrenir (aynı nesne: kayıt sırasında değiştirme)
        val truth = doubleArrayOf(7.9, 13.8, 20.6, 27.4, 34.2, 41.5)
        val cyc = DriveCycle.forGearbox(truth)
        var t = 1000.0
        while (t < 1000.0 + cyc.length * 3) { val p = cyc.at(t); g.update(t, p.rpm, p.speed); t += 0.25 }
        for (i in 0 until 6) assertEquals("vites ${i + 1} ${g.ratios.joinToString()}", truth[i], g.ratios[i], truth[i] * 0.04)
        // kayıtlı 6 vitesli model: ayar 6 ise yüklenir, farklıysa atılır
        val j = JSONObject(g.toJson().toString())
        assertEquals(6, j.getInt("n"))
        val same = GearEstimator.fromJson(j, 6)
        assertArrayEquals(g.ratios, same.ratios, 1e-3)
        assertArrayEquals(g.counts, same.counts)
        val other = GearEstimator.fromJson(j, 5)
        assertEquals(5, other.n)
        assertArrayEquals(DEFAULT_RATIOS, other.ratios, 0.0)
        assertEquals(0.0, other.hist.sum(), 0.0)
        assertArrayEquals(defaultRatios(4), GearEstimator.fromJson(j, 4).ratios, 0.0)
    }

    /** Kayıt sırasında vites sayısı değişince eski numaralı vitesten yeni numaralıya sahte geçiş sayılmaz. */
    @Test fun changingGearCountMidTripDoesNotFakeShift() {
        val g = GearEstimator()
        val seq = ArrayList<Triple<Double, Double?, Int?>>()
        var t = 0.0
        while (t < 20) { seq.add(Triple(t, 2000.0, g.update(t, 2000.0, 74.0))); t += 0.25 }   // 5. vites (r=37)
        assertEquals(5, g.gear)
        assertTrue(g.setGearCount(6))                          // varsayılan 6 vites şeklinde r=37 -> 6. vites
        var first: Double? = null
        while (t < 40) {
            val x = g.update(t, 2000.0, 74.0); seq.add(Triple(t, 2000.0, x))
            if (x != null && first == null) first = t
            t += 0.25
        }
        assertEquals(6, g.gear)
        assertTrue("ilk vites $first", first!! > 20 + GearCfg().gapResetS)
        assertTrue(detectShifts(seq).isEmpty())
        assertEquals("6", g.label(t))
        val (r, c) = g.snapshot()
        assertEquals(6, r.size); assertEquals(6, c.size)
    }

    @Test fun jsonRoundTripWithGearCountAndOldV3LoadsAsFive() {
        for (n in GEAR_COUNTS) {
            val (g, _, _) = driveN(DoubleArray(n) { defaultRatios(n)[it] * 1.1 }, loops = 2)
            val g2 = GearEstimator.fromJson(JSONObject(g.toJson().toString()), n)
            assertEquals(n, g2.n)
            assertArrayEquals("n=$n", g.ratios, g2.ratios, 1e-3)
            assertArrayEquals("n=$n", g.counts, g2.counts)
            g2.reestimate()
            for (i in 0 until n) assertEquals("n=$n", g.ratios[i], g2.ratios[i], g.ratios[i] * 0.005)
        }
        // "n" alanı olmayan eski v3 kaydı (gear learning v3) 5 vitesli olarak yüklenir
        val old = JSONObject().put("v", 3).put("ratios", JSONArray(listOf(9.2, 17.5, 26.9, 36.2, 46.3)))
            .put("counts", JSONArray(listOf(50, 60, 70, 80, 90))).put("h0", 0).put("h", JSONArray())
        val g5 = GearEstimator.fromJson(old)
        assertEquals(5, g5.n)
        assertArrayEquals(doubleArrayOf(9.2, 17.5, 26.9, 36.2, 46.3), g5.ratios, 1e-9)
        assertArrayEquals(intArrayOf(50, 60, 70, 80, 90), g5.counts)
        assertArrayEquals(defaultRatios(6), GearEstimator.fromJson(old, 6).ratios, 0.0)   // ayar 6: sıfırdan
        // vites sayısıyla uyuşmayan oran dizisi geçersiz sayılır
        assertArrayEquals(defaultRatios(6), GearEstimator(doubleArrayOf(9.2, 17.5, 26.9, 36.2, 46.3), nGears = 6).ratios, 0.0)
    }

    // --- boşa alma (debriyaj + boşta kayma): ayrı zamanlı devir/hız okumaları (tests/test_trip.py NeutralTest ile aynı)

    private val X125 = scaled(1.25)
    private val BE4 = doubleArrayOf(7.73, 14.29, 23.11, 32.50, 40.47)
    private val IDLE = 830.0

    /** Evre: tür ve parametreler (bkz. [Car]). */
    private class Ph(val k: String, val a: Double = 0.0, val b: Double = 0.0, val c: Double = 0.0)

    /**
     * 10 ms adımlı basit araç: tl = (t, devir, hız), ev = evre başlangıçları. Evreler: stop(s), acc(vites, v, a) (1. viteste
     * kalkışta kavrama kaydırır), cruise(s), egdec(v, a) viteste motor freni, shift(yeni, debriyaj_s) (debriyaj basılıyken
     * devir rölantiye söner), neutral(v, a) debriyaj + boşta kayma (devir rölantiye söner).
     * marks: tüm evre başlangıçları sırayla; idle: rölanti devri (soğuk motor için yüksek).
     */
    private inner class Car(ratios: DoubleArray, phases: List<Ph>, tau: Double = 0.25, idle: Double = this@GearTest.IDLE) {
        val tl = ArrayList<Triple<Double, Double, Double>>()
        val ev = HashMap<String, Double>()
        val marks = ArrayList<Pair<String, Double>>()
        val T: Double
        init {
            val IDLE = idle
            var v = 0.0; var rpm = IDLE; var g = 0; var t = 0.0; val dt = 0.01
            for (ph in phases) {
                ev[ph.k] = t
                marks.add(ph.k to t)
                var n = 0
                while (true) {
                    when (ph.k) {
                        "stop" -> { if (n * dt >= ph.a) break; v = 0.0; g = 0; rpm += (IDLE - rpm) * dt / tau }
                        "acc" -> {
                            if (v >= ph.b) break
                            g = ph.a.toInt(); v = minOf(ph.b, v + ph.c * 3.6 * dt)
                            rpm = maxOf(v / ratios[g - 1] * 1000, if (g == 1) 1150.0 else 0.0)
                        }
                        "cruise" -> { if (n * dt >= ph.a) break; rpm = v / ratios[g - 1] * 1000 }
                        "egdec" -> { if (v <= ph.a) break; v = maxOf(ph.a, v - ph.b * 3.6 * dt); rpm = v / ratios[g - 1] * 1000 }
                        "shift" -> {
                            if (n * dt >= ph.b + 0.2) { g = ph.a.toInt(); break }
                            if (n * dt < ph.b) { v -= 0.3 * 3.6 * dt; rpm += (IDLE - rpm) * dt / tau }
                            else rpm += (v / ratios[ph.a.toInt() - 1] * 1000 - rpm) * minOf(1.0, dt / 0.06)   // kavrama bırakılıyor
                        }
                        "neutral" -> {
                            if (v <= ph.a) { ev["stopped"] = t; break }
                            g = 0; v = maxOf(ph.a, v - ph.b * 3.6 * dt); rpm += (IDLE - rpm) * dt / tau
                        }
                    }
                    tl.add(Triple(t, rpm, v)); t += dt; n++
                }
            }
            T = t
        }
        fun at(t: Double) = tl[Math.round(t / 0.01).toInt().coerceIn(0, tl.size - 1)]
    }

    /** Duruştan top vitese kadar ~2400 d/dk'da vites değiştirerek hızlanma; son viteste vEnd. */
    private fun upto(ratios: DoubleArray, top: Int, vEnd: Double): List<Ph> {
        val ph = arrayListOf(Ph("stop", 5.0))
        for (g in 1..top) {
            ph.add(Ph("acc", g.toDouble(), if (g == top) vEnd else ratios[g - 1] * 2.4, 1.6))
            if (g < top) ph.add(Ph("shift", g + 1.0, 0.45))
        }
        return ph
    }

    /** (t, durum, hist toplamı, devir ölçüm anı ya da null) */
    private data class Pub(val t: Double, val s: Int?, val h: Double, val tm: Double?)

    /** Engine.pollLoop gibi: devir, hız (her istek 0,08..0,2 sn), ara sıra bir başka PID. */
    private fun poll(car: Car, g: GearEstimator, seed: Long = 1): List<Pub> {
        val rnd = java.util.Random(seed)
        fun u() = 0.08 + rnd.nextDouble() * 0.12
        var t = 1.0
        val pub = ArrayList<Pub>()
        while (t < car.T - 0.3) {
            for (kind in 0..1) {
                val d = u()
                val (_, rpm, v) = car.at(t + d / 2)
                if (kind == 0) g.pushRpm(t + d / 2, Math.round((rpm + rnd.nextGaussian() * 15) * 4) / 4.0)
                else g.pushSpeed(t + d / 2, Math.round(v).toDouble())
                t += d
                pub.add(Pub(t, g.stateAt(t), g.hist.sum(), if (kind == 0) t - d / 2 else null))
            }
            if (rnd.nextInt(4) == 0) t += u()
        }
        return pub
    }

    /** Oranları öğrenilmiş (sabit) tahminci. */
    private fun learnedEst(ratios: DoubleArray) = GearEstimator(ratios, IntArray(5) { 100 }, GearCfg(reestimateN = Int.MAX_VALUE))

    /** Viteste giderken debriyaj + boşta kayarak kırmızıya: N, debriyajdan >= 0,15 sn sonraki ilk devir okumasıyla
     *  (gecikme yalnızca devir okuma aralığına bağlı, <= 0,6 sn), sahte 4./5. ya da geçiş yok. */
    @Test fun declutchCoastToRedLightIsNeutralAtOnce() {
        var worst = 0.0
        for (ratios in listOf(X125, BE4)) for ((gear, v0) in listOf(3 to 50.0, 3 to 60.0, 4 to 65.0, 5 to 80.0))
            for (a in listOf(0.5, 1.0, 2.0)) for (seed in 1L..3L) {
                val c = Car(ratios, upto(ratios, gear, v0) + listOf(Ph("cruise", 4.0), Ph("neutral", 0.0, a), Ph("stop", 2.0)))
                val g = learnedEst(ratios)
                val pub = poll(c, g, seed)
                val td = c.ev["neutral"]!!; val ts = c.ev["stopped"]!!
                val msg = "${ratios.joinToString()} $gear $v0 $a $seed"
                val before = pub.filter { it.t >= td - 1.0 && it.t < td }.map { it.s }
                assertTrue("$msg $before", before.isNotEmpty() && before.all { it == gear })
                val tn = pub.first { it.t >= td && it.s == NEUTRAL }.t
                val first = pub.first { it.tm != null && it.tm >= td + 0.15 }.t
                worst = maxOf(worst, tn - td)
                assertTrue("$msg ${tn - td}", tn <= first + 1e-9 && tn - td <= 0.6)
                val after = pub.filter { it.t >= tn && it.t <= ts + 1.0 }.map { it.s }.toSet()
                assertEquals(msg, setOf<Int?>(NEUTRAL), after)
                assertEquals(msg, emptyList<Shift>(), g.shifts.filter { it.t >= td })
                val h = pub.filter { it.t >= td && it.t <= ts }.map { it.h }
                assertEquals(msg, h.first(), h.last(), 0.0)          // boşta kayma öğrenmeye girmez
            }
        assertTrue(worst > 0.0)
    }

    /** Viteste motor freni (devir hızı izliyor), sert fren dahil: vites korunur, N yok. */
    @Test fun engineBrakingInGearStaysInGear() {
        for (ratios in listOf(X125, BE4)) for (a in listOf(1.2, 4.5)) for (seed in 1L..3L) {
            val c = Car(ratios, upto(ratios, 4, 70.0) + listOf(Ph("cruise", 3.0), Ph("egdec", ratios[3] * 1.15, a), Ph("cruise", 2.0)))
            val g = learnedEst(ratios)
            val seg = poll(c, g, seed).filter { it.t >= c.ev["egdec"]!! - 2.0 }.map { it.s }
            assertTrue("$a $seed $seg", seg.isNotEmpty() && seg.all { it == 4 })
        }
    }

    @Test fun upshiftsStillDetectedAndSlowClutchGivesNoFakeFifth() {
        for (ratios in listOf(X125, BE4)) for (seed in 1L..3L) {
            var c = Car(ratios, upto(ratios, 4, ratios[3] * 2.2) + listOf(Ph("cruise", 3.0)))
            var g = learnedEst(ratios)
            var pub = poll(c, g, seed)
            assertEquals("$seed", listOf(1 to 2, 2 to 3, 3 to 4), g.shifts.map { it.fromGear to it.toGear })
            assertFalse(pub.any { it.s == 5 })
            // 3 -> 4 geçişinde debriyaj 1 sn basılı (devir rölantiye yaklaşır): sahte 5. yok
            c = Car(ratios, upto(ratios, 3, ratios[2] * 2.0) + listOf(Ph("shift", 4.0, 1.0), Ph("acc", 4.0, ratios[3] * 2.0, 1.0), Ph("cruise", 4.0)))
            g = learnedEst(ratios)
            pub = poll(c, g, seed)
            assertFalse("$seed", pub.any { it.s == 5 })
            assertTrue((3 to 4) in g.shifts.map { it.fromGear to it.toGear })
            assertEquals(4, pub.last().s)
        }
    }

    @Test fun fifthLowRpmCruiseAndFirstGearCrawl() {
        for (ratios in listOf(X125, BE4)) for (seed in 1L..3L) {
            var c = Car(ratios, upto(ratios, 5, ratios[4] * 1.4) + listOf(Ph("egdec", ratios[4] * 1.15, 0.5), Ph("cruise", 15.0)))  // ~1150 d/dk
            var seg = poll(c, learnedEst(ratios), seed).filter { it.t > c.ev["cruise"]!! + 1.0 }.map { it.s }
            assertTrue("$seed $seg", seg.isNotEmpty() && seg.all { it == 5 })
            c = Car(ratios, listOf(Ph("stop", 4.0), Ph("acc", 1.0, ratios[0] * IDLE / 1000, 1.0), Ph("cruise", 10.0)))   // 1. rölantide
            seg = poll(c, learnedEst(ratios), seed).filter { it.t > c.T - 5.0 }.map { it.s }
            assertTrue("$seed $seg", seg.isNotEmpty() && seg.all { it == 1 })
        }
    }

    @Test fun idleRpmLearnedWhenStopped() {
        val g = GearEstimator()
        assertEquals(GearCfg().idleRpm, g.idleRpm, 0.0)
        var t = 0.0
        for (i in 0 until 20) { g.update(t, 760.0 + (i % 3) * 5, 0.0); t += 0.3 }
        assertEquals(765.0, g.idleRpm, 6.0)
        assertEquals(NEUTRAL, g.classify(900.0, 40.0))                 // 900 <= 765 + 150
        assertNull(g.classify(940.0, 31.0))                            // 33: 4.-5. arası, öğrenilen rölanti bandı (915) dışında
        assertEquals(NEUTRAL, GearEstimator().classify(940.0, 31.0))   // varsayılan rölantiyle (980) bandın içinde
        repeat(40) { g.update(t, 1300.0, 0.0); t += 0.3 }              // soğuk motor / gaz: sınırlı
        assertEquals(GearCfg().idleHi, g.idleRpm, 0.0)
    }

    /** 2. viteste hızlanma, 0,4 sn debriyaj, rölanti bandında 3.'ye oturup yavaşça hızlanma (Python _eco_upshift ile aynı). */
    private fun ecoUpshift(g: GearEstimator, t0: Double, v0: Double = 19.0, acc: Double = 0.9): List<Int?> {
        val r2 = DEFAULT_RATIOS[1]; val r3 = DEFAULT_RATIOS[2]
        val out = ArrayList<Int?>()
        var t = t0
        var v = 0.0
        for (i in 0 until 15) { v = 16 + i * 0.2; g.update(t, v / r2 * 1000, kotlin.math.round(v)); t += 0.2 }
        val rp = v / r2 * 1000
        for (k in 1..2) { g.update(t, rp - k * 230, kotlin.math.round(v0)); t += 0.2 }
        v = v0
        while (v / r3 * 1000 < g.idleRpm + GearCfg().idleBand) {
            g.update(t, v / r3 * 1000, kotlin.math.round(v)); out.add(g.state)
            t += 0.2; v += acc * 0.2
        }
        return out
    }

    @Test fun lowRpmUpshiftIntoThirdIsShownWhileAccelerating() {
        val g = GearEstimator(DEFAULT_RATIOS.copyOf(), IntArray(5) { 100 }, GearCfg(reestimateN = Int.MAX_VALUE))
        val seq = ecoUpshift(g, 1_700_000_000.0)
        assertTrue(seq.toString(), NEUTRAL in seq.take(2))              // debriyaj bırakılırken N
        assertEquals(seq.toString(), 3, seq.last())                     // bant içinde de 3. (N'de takılmaz)
        assertFalse(4 in seq || 5 in seq)
    }

    @Test fun neutralIdleNoiseWithRisingSpeedShowsNoGear() {
        val g = GearEstimator(DEFAULT_RATIOS.copyOf(), IntArray(5) { 100 }, GearCfg(reestimateN = Int.MAX_VALUE))
        var t = 1_700_000_000.0
        repeat(10) { g.update(t, 2000.0, 40.0); t += 0.2 }
        val noise = intArrayOf(0, 40, -25, 45, -10, 50, -30, 35, 5, 55)
        val seen = ArrayList<Int?>()
        for (i in 0 until 60) {
            g.update(t, 830.0 + noise[i % noise.size], kotlin.math.round(22 + i * 0.25)); seen.add(g.state); t += 0.2
        }
        assertEquals(NEUTRAL, seen.last())
        assertTrue(seen.toString(), seen.drop(5).none { it != null && it >= 1 })
    }

    /** 2 -> 3 geçişi rölanti bandına (rölanti + ~70) iniyor, sonra 3. viteste hafif gazla yavaşça hızlanma (pencere kuralına
     *  göre yavaş: 0,7 km/s/sn), sabit gidiş ve yavaşça rölanti + 70'e inerek gidiş: geçişteki kısa N'den sonra devir hızla
     *  birlikte artınca (adayın en düşük devirli örneğinden beri) 3. vites gösterilir ve hep korunur (belirsizlikte vites
     *  tutulur). Gazsız sabit gidiş tek başına kanıt değildir (boşta klimalı rölanti de öyle görünür). */
    @Test fun slowThirdNearIdleIsKeptNotNeutral() {
        for (ratios in listOf(X125, BE4)) {
            val v3 = ratios[2] * (IDLE + 70) / 1000
            for (seed in 1L..3L) {
                val ph = upto(ratios, 1, ratios[0] * 2.0) + listOf(Ph("shift", 2.0, 0.4), Ph("acc", 2.0, v3 + 0.6, 1.0),
                    Ph("shift", 3.0, 0.4), Ph("acc", 3.0, v3 + 2.5, 0.2), Ph("cruise", 2.0),
                    Ph("egdec", ratios[2] * (IDLE + 70) / 1000, 0.15), Ph("cruise", 8.0))
                val c = Car(ratios, ph)
                val g = learnedEst(ratios)
                val pub = poll(c, g, seed)
                val t3 = c.ev["shift"]!! + 0.6                 // debriyaj bırakıldı (0,4 + 0,2 sn)
                val seg = pub.filter { it.t >= t3 + 4.0 }.map { it.s }
                assertTrue("$seed ${seg.toSet()}", seg.isNotEmpty() && seg.all { it == 3 })
                assertTrue((2 to 3) in g.shifts.map { it.fromGear to it.toGear })
            }
        }
    }

    /** Boştan 3. vitese: adayın ilk örneği debriyaj kayarken (devir sonrakilerden yüksek), sonra devir ve hız yavaşça
     *  (pencere kuralının eşiğinin altında) birlikte artıyor: adayın en düşük devirli örneğinden beri artış vites kanıtıdır. */
    @Test fun slowRiseFromLowestCandidateSampleIsGear() {
        val g = learnedEst(BE4)
        for (i in 0 until 10) g.update(i * 0.3, 830.0, 0.0)  // duruş: rölanti 830 öğrenilir, N
        var t = 6.0
        g.update(t, 935.0, 21.0)                              // kavrama kayarken ilk örnek
        assertEquals(NEUTRAL, g.stateAt(t))
        val shown = ArrayList<Pair<Double, Int?>>()
        for (k in 0 until 12) {
            val rpm = 878.0 + 8.0 * k
            t += 0.3
            g.update(t, rpm, Math.round(rpm * BE4[2] / 1000).toDouble())
            shown.add(rpm to g.stateAt(t))
        }
        assertEquals("$shown", setOf<Int?>(NEUTRAL), shown.filter { it.first < 918 }.map { it.second }.toSet())
        assertEquals("$shown", setOf<Int?>(3), shown.filter { it.first >= 918 }.map { it.second }.toSet())
    }

    /** Boşa alıp kırmızıya kayarken klima/elektrik yükü rölantiyi +110 d/dk yükseltiyor (öğrenilen rölanti 830): hız hafif
     *  düşerken devir rölanti + 110'da sabit. Oran 5./4./3. merkezlerinden geçse de sahte vites ve geçiş yok (sabit yüksek
     *  rölanti vites kanıtı değildir). */
    @Test fun coastWithRaisedIdleNoFakeGears() {
        for (ratios in listOf(X125, BE4)) for (seed in 1L..3L) {
            val c = Car(ratios, upto(ratios, 4, ratios[3] * 1.6) + listOf(Ph("cruise", 3.0), Ph("neutral", ratios[2] * 0.85, 0.12),
                Ph("neutral", 0.0, 1.5), Ph("stop", 2.0)))
            val td = c.marks.first { it.first == "neutral" }.second
            val ts = c.ev["stopped"]!!
            for (i in c.tl.indices) {
                val (t, rpm, v) = c.tl[i]
                if (t >= td && t < ts) c.tl[i] = Triple(t, rpm + 110.0 * (1 - Math.exp(-(t - td) / 0.3)), v)
            }
            val g = learnedEst(ratios)
            val pub = poll(c, g, seed)
            val msg = "${ratios[0]} $seed"
            assertTrue(msg, pub.filter { it.t >= td - 1.0 && it.t < td }.all { it.s == 4 })
            val tn = pub.first { it.t >= td && it.s == NEUTRAL }.t
            assertTrue("$msg ${tn - td}", tn - td <= 0.6)
            assertEquals(msg, setOf<Int?>(NEUTRAL), pub.filter { it.t >= tn && it.t <= ts + 1.0 }.map { it.s }.toSet())
            assertEquals(msg, emptyList<Shift>(), g.shifts.filter { it.t >= td })
        }
    }

    /** Ekonomik sürüş (1600 d/dk'da vites büyütme): her geçişte yeni vites debriyaj bırakıldıktan sonra hızla gösterilir
     *  (<= 1,4 sn; okuma aralığı ~0,2-0,4 sn), tüm geçişler kaydedilir, sonra N yok. */
    @Test fun ecoUpshiftsReacquireNewGearQuickly() {
        for (ratios in listOf(X125, BE4)) for (seed in 1L..3L) {
            val ph = arrayListOf(Ph("stop", 4.0))
            for (gg in 1..3) { ph.add(Ph("acc", gg.toDouble(), ratios[gg - 1] * 1.6, 1.0)); ph.add(Ph("shift", gg + 1.0, 0.35)) }
            ph.add(Ph("acc", 4.0, ratios[3] * 1.5, 0.6)); ph.add(Ph("cruise", 3.0))
            val c = Car(ratios, ph)
            val g = learnedEst(ratios)
            val pub = poll(c, g, seed)
            assertEquals("$seed", listOf(1 to 2, 2 to 3, 3 to 4), g.shifts.map { it.fromGear to it.toGear })
            val starts = c.marks.filter { it.first == "shift" }.map { it.second }
            for ((i, gg) in (2..4).withIndex()) {
                val te = starts[i] + 0.55
                val shown = pub.first { it.t >= te && it.s == gg }.t
                assertTrue("$seed $gg ${shown - te}", shown - te <= 1.4)
                val nxt = starts.getOrElse(i + 1) { c.T }
                assertFalse("$seed $gg", pub.any { it.t >= shown && it.t < nxt && it.s == NEUTRAL })
            }
        }
    }

    /** Soğuk motor rölantisi 1060 d/dk (eski üst sınır 1000'in üstünde): öğrenilir; viteste vites, boşa alıp kırmızıya
     *  kayarken hemen N, sahte vites/geçiş yok. */
    @Test fun coldIdleAbove1000IsLearnedAndCoastIsNeutral() {
        for (ratios in listOf(X125, BE4)) for ((gear, v0) in listOf(3 to 45.0, 4 to 60.0)) for (seed in 1L..3L) {
            val c = Car(ratios, upto(ratios, gear, v0) + listOf(Ph("cruise", 4.0), Ph("neutral", 0.0, 1.0), Ph("stop", 2.0)), idle = 1060.0)
            val g = learnedEst(ratios)
            val pub = poll(c, g, seed)
            assertEquals(1060.0, g.idleRpm, 15.0)
            val td = c.ev["neutral"]!!; val ts = c.ev["stopped"]!!
            val msg = "$gear $v0 $seed"
            assertTrue(msg, pub.filter { it.t >= td - 1.0 && it.t < td }.all { it.s == gear })
            val tn = pub.first { it.t >= td && it.s == NEUTRAL }.t
            assertTrue("$msg ${tn - td}", tn - td <= 0.6)
            assertEquals(msg, setOf<Int?>(NEUTRAL), pub.filter { it.t >= tn && it.t <= ts + 1.0 }.map { it.s }.toSet())
            assertEquals(msg, emptyList<Shift>(), g.shifts.filter { it.t >= td })
        }
    }

    /** Kısa 1. vites kalkışı (kavrama ~1150 d/dk'da, ~1 sn sonra 1600'de 2.'ye): 1. vites gösterilir ve 1 -> 2 geçişi
     *  kaydedilir. */
    @Test fun shortFirstGearLaunchIsShown() {
        for (ratios in listOf(X125, BE4)) for (seed in 1L..5L) {
            val c = Car(ratios, listOf(Ph("stop", 4.0), Ph("acc", 1.0, ratios[0] * 1.6, 1.2), Ph("shift", 2.0, 0.3),
                Ph("acc", 2.0, ratios[1] * 1.6, 1.0), Ph("cruise", 2.0)))
            val g = learnedEst(ratios)
            val pub = poll(c, g, seed)
            assertTrue("$seed", pub.any { it.s == 1 })
            assertEquals("$seed", listOf(1 to 2), g.shifts.map { it.fromGear to it.toGear })
        }
    }

    @Test fun engineOffSampleInWindowGivesSameResultAsPython() {
        val g = GearEstimator()
        g.update(1_700_000_000.0, 0.0, 14.0)
        assertNull(g.update(1_700_000_000.6, 900.0, 12.0))
        assertEquals(2, g.update(1_700_000_001.2, 905.0, 12.0))
    }
}
