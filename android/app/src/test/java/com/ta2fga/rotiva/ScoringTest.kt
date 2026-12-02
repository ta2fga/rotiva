package com.ta2fga.rotiva

import com.ta2fga.rotiva.core.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.min

class ScoringTest {
    /** 2 Hz örnekler; hız fonksiyonu km/s, eğim % sabit. */
    private fun build(seconds: Int, gradePct: Double, speedAt: (Double) -> Double,
                      mod: (Sample, Double) -> Unit = { _, _ -> }): List<Sample> {
        val out = ArrayList<Sample>()
        var dist = 0.0
        var t = 0.0
        while (t <= seconds) {
            val v = speedAt(t)
            val s = Sample(t = 1000 + t, speed = v, rpm = 2000.0, load = 40.0, coolant = 85.0, gear = 3)
            s.alt = 300 + gradePct / 100 * dist
            mod(s, t)
            out.add(s)
            dist += v / 3.6 * 0.5
            t += 0.5
        }
        return out
    }

    // 3 sn'de 10 -> 40 km/s (2,8 m/s²) bir hızlanma, ardından sabit
    private val harshRamp: (Double) -> Double = { t ->
        when { t < 20 -> 10.0; t < 23 -> 10 + (t - 20) / 3 * 30; else -> 40.0 }
    }

    @Test fun shortInputGivesNoScore() {
        assertNull(analyze(listOf(Sample(0.0, speed = 10.0))).total)
    }

    @Test fun smoothDriveScoresHigh() {
        val r = analyze(build(240, 0.0, { 50.0 }))
        assertTrue("puan ${r.total}", r.total!! >= 90)
        assertTrue(r.events.isEmpty())
    }

    @Test fun harshAccelPenalisedLessOnSteepUphill() {
        val flat = analyze(build(120, 0.0, harshRamp))
        val hill = analyze(build(120, 8.0, harshRamp))
        assertEquals(1, flat.events.count { it.type == "harsh_accel" })
        assertEquals(1, hill.events.count { it.type == "harsh_accel" })
        assertTrue("düz ${flat.subs["Hızlanma"]} yokuş ${hill.subs["Hızlanma"]}",
            hill.subs.getValue("Hızlanma") > flat.subs.getValue("Hızlanma"))
        assertEquals(0.5, hill.events.first { it.type == "harsh_accel" }.weight, 1e-9)
    }

    @Test fun accelerometerMismatchHalvesWeight() {
        val noAcc = analyze(build(120, 0.0, harshRamp))
        val conf = analyze(build(120, 0.0, harshRamp) { s, t -> s.gLong = if (t in 20.0..23.0) 0.29 else 0.0 })
        val unconf = analyze(build(120, 0.0, harshRamp) { s, _ -> s.gLong = 0.0 })
        assertEquals(1.0, noAcc.events.first { it.type == "harsh_accel" }.weight, 1e-9)
        assertEquals(1.0, conf.events.first { it.type == "harsh_accel" }.weight, 1e-9)
        assertEquals(0.5, unconf.events.first { it.type == "harsh_accel" }.weight, 1e-9)
        assertTrue(conf.events.first { it.type == "harsh_accel" }.text.contains("doğrulandı"))
    }

    @Test fun harshBrakeDetected() {
        val brake: (Double) -> Double = { t -> if (t < 20) 80.0 else if (t < 23) 80 - (t - 20) / 3 * 50 else 30.0 }
        val r = analyze(build(120, 0.0, brake))
        assertEquals(1, r.events.count { it.type == "harsh_brake" })
        assertTrue(r.subs.getValue("Frenleme") < 100)
    }

    @Test fun luggingOnSteepUphillIsFlagged() {
        val steady: (Double) -> Double = { 45.0 }
        val mod: (Sample, Double) -> Unit = { s, _ -> s.gear = 4; s.rpm = 1250.0; s.load = 85.0 }
        val up = analyze(build(120, 6.0, steady, mod))
        val flat = analyze(build(120, 0.0, steady, mod))
        assertTrue(up.events.any { it.type == "lug_uphill" })
        assertFalse(flat.events.any { it.type == "lug_uphill" })
        assertTrue(flat.events.any { it.type == "lugging" })
        assertFalse(up.events.any { it.type == "lugging" })       // çift sayım yok
        assertTrue(up.subs.getValue("Eğim yönetimi") < 100)
        assertTrue(coachTips(up).any { it.text.contains("2. vitese") && it.text.contains("tırmanış") })
    }

    @Test fun ridingBrakesOnLongDescentIsFlagged() {
        // -5 % eğim, ~2,5 km: 4 sn'de 60 -> 40 km/s fren (-1,4 m/s²; fren gücü 1,4 + 0,5 = 1,9 m/s², motor freni
        // tek başına sağlayamaz), sonra 4 sn'de tekrar 60 (eski test anlık +20 km/s sıçrama kullanıyordu: fiziksel
        // değil, yeni hız türevi onu ölçüm hatası sayıp böler)
        val saw: (Double) -> Double = { t -> val p = t % 8; if (p < 4) 60 - p / 4 * 20 else 40 + (p - 4) / 4 * 20 }
        val r = analyze(build(220, -5.0, saw))
        val e = r.events.firstOrNull { it.type == "descent_brake" }
        assertNotNull(e)
        assertTrue(e!!.lenKm > 0.5)
        assertTrue(r.subs.getValue("Eğim yönetimi") <= 85)
        val tip = coachTips(r).first { it.text.contains("motor freni") }
        assertTrue(tip.text.contains("Uzun inişlerde"))
    }

    @Test fun steadyDescentWithEngineBrakingNotFlagged() {
        val r = analyze(build(220, -5.0, { 50.0 }))
        assertFalse(r.events.any { it.type == "descent_brake" })
        assertTrue(r.metrics.longestDescentKm > 0.5)
    }

    // ------------------------------------------------------------------ sert fren / iniş regresyonları
    // Kullanıcı bildirimi (dizel C-Elysée, gerçek sürüş): "hiç sert frenlemediğim hâlde inişlerde sert fren dedi ve
    // vites küçültün dedi". Kök neden: hız okuması takılınca (OBD zaman aşımı, GPS kesintisi) Engine son değeri
    // 2,5-4 sn tekrarlıyor, sonra yeni değer sıçramayla geliyordu; 1 sn'lik fark bunu -3..-5 m/s² gösteriyordu.

    private fun rnd(seed: Long) = java.util.Random(seed)

    /** Basit "1 sn geriye fark" (eski yöntem) en düşük değeri: testin gerçekten eski hatayı tetiklediğini gösterir. */
    private fun naiveMinAcc(S: List<Sample>): Double {
        var m = 0.0
        for (i in S.indices) {
            val j = (0 until i).lastOrNull { S[i].t - S[it].t >= 1.0 } ?: continue
            val a = S[i].speed ?: continue; val b = S[j].speed ?: continue
            m = min(m, (a - b) / 3.6 / (S[i].t - S[j].t))
        }
        return m
    }

    /** -1,5 m/s² ile 3 sn yavaşlama, sonra eski hıza dönüş (her 20 sn); OBD gibi tamsayı km/s. */
    private val moderate: (Double) -> Double = { t ->
        val p = t % 20
        when { p < 5 -> 60.0; p < 8 -> 60 - (p - 5) * 1.5 * 3.6; p < 12 -> 43.8; else -> 43.8 + (p - 12) / 8 * 16.2 }
    }

    @Test fun constantSpeedDescentWithNoisyAccelerometerHasNoHarshBrake() {
        val r0 = rnd(1)
        val r = analyze(build(300, -8.0, { Math.round(60.0 + r0.nextGaussian() * 0.4).toDouble() }) { s, _ ->
            s.gLong = -0.01 + r0.nextGaussian() * 0.04            // telefon: küçük sapma + titreşim
        })
        assertFalse(r.events.any { it.type == "harsh_brake" || it.type == "descent_brake" || it.type == "harsh_accel" })
        assertTrue(coachTips(r).none { "vites küçültüp" in it.text })
    }

    @Test fun moderateBrakingOnDescentIsNotHarsh() {
        for (peak in listOf(1.5, 2.0, 2.5, 3.0)) {
            val f: (Double) -> Double = { t ->
                val p = t % 20
                when { p < 5 -> 65.0; p < 8 -> 65 - (p - 5) * peak * 3.6; p < 12 -> 65 - 3 * peak * 3.6
                    else -> 65 - 3 * peak * 3.6 + (p - 12) / 8 * 3 * peak * 3.6 }
            }
            val r = analyze(build(200, -7.0, { t -> Math.round(f(t)).toDouble() }) { s, t ->
                val p = t % 20
                s.gLong = (if (p in 5.0..8.0) -peak else 0.0) / VehicleFrame.G
            })
            assertFalse("$peak m/s²", r.events.any { it.type == "harsh_brake" })
            assertTrue(coachTips(r).none { "İnişte" in it.text })
        }
    }

    @Test fun staleHeldSpeedThenJumpOnDescentIsNotHarsh() {
        // OBD okuması takılır: değer 2,5 sn aynı kalır, sonra yeni değer tek adımda gelir (gerçek -1,5 m/s²)
        val S = build(200, -6.0, { t -> Math.round(moderate(t)).toDouble() }) { s, t ->
            val p = t % 20
            if (p in 5.0..7.5) s.speed = 60.0                     // bayat tekrar
        }
        assertTrue("eski yöntem ${naiveMinAcc(S)}", naiveMinAcc(S) < -3.5)
        val r = analyze(S)
        assertFalse(r.events.any { it.type == "harsh_brake" })
        assertTrue(coachTips(r).none { "vites küçültüp" in it.text })
        // ivmeölçer de varsa (yumuşak gösteriyor) yine olay yok
        val r2 = analyze(build(200, -6.0, { t -> Math.round(moderate(t)).toDouble() }) { s, t ->
            val p = t % 20
            if (p in 5.0..7.5) s.speed = 60.0
            s.gLong = (if (p in 5.0..8.0) -1.5 else 0.0) / VehicleFrame.G
        })
        assertFalse(r2.events.any { it.type == "harsh_brake" })
    }

    @Test fun gpsSpeedGlitchAndDropoutOnDescentIsNotHarsh() {
        // telefon modu: hız = GPS hızı (1 Hz, her değer iki örnek), vadide 4 sn tutma + atlama, tek noktalık yansıma
        val S = build(200, -7.0, { 55.0 }) { s, t ->
            val sec = Math.floor(t)
            var v = moderate(sec)
            if (sec == 63.0) v += 12.0                            // çok yol yansıması: tek fix +12 km/s
            if (sec in 105.0..108.0) v = moderate(104.0)          // GPS kesintisi: son fix 4 sn tutulur
            s.speed = v; s.gpsSpeed = v
        }
        assertTrue("eski yöntem ${naiveMinAcc(S)}", naiveMinAcc(S) < -3.5)
        val r = analyze(S)
        assertFalse(r.events.any { it.type == "harsh_brake" })
    }

    @Test fun obdGpsSourceSwitchingIsNotHarsh() {
        // GPS hızı ~1 sn gecikmeli ve ~3 km/s yüksek; frenlerken OBD takılınca Engine GPS'e geçip geri döner
        val S = build(200, -6.0, { 50.0 }) { s, t ->
            s.gpsSpeed = moderate(t - 1.0) + 3.0 + 0.3 * Math.sin(t)
            val obdLost = (t % 20) in 6.0..7.5
            s.speed = if (obdLost) s.gpsSpeed else Math.round(moderate(t)).toDouble()
        }
        assertTrue("eski yöntem ${naiveMinAcc(S)}", naiveMinAcc(S) < -3.5)
        assertFalse(analyze(S).events.any { it.type == "harsh_brake" })
    }

    /** 70 km/s seyir, [t0]'da 1,5 sn -5 m/s² (27 km/s) sert fren, sonra sabit. */
    private fun hardBrake(t0: Double): (Double) -> Double = { t ->
        when { t < t0 -> 70.0; t < t0 + 1.5 -> 70 - (t - t0) * 5 * 3.6; else -> 43.0 }
    }

    @Test fun trueHardBrakeDetectedOnFlatAndDescentWithTagOnlyOnDescent() {
        val flat = analyze(build(150, 0.0, { t -> Math.round(hardBrake(60.0)(t)).toDouble() }))
        val down = analyze(build(150, -7.0, { t -> Math.round(hardBrake(60.0)(t)).toDouble() }))
        val fe = flat.events.filter { it.type == "harsh_brake" }
        val de = down.events.filter { it.type == "harsh_brake" }
        assertEquals(1, fe.size); assertEquals(1, de.size)
        assertTrue(fe[0].value <= -4.0); assertEquals(1.0, fe[0].weight, 1e-9)
        assertFalse(fe[0].text, "iniş" in fe[0].text)
        assertTrue(de[0].text, "iniş: motor freni" in de[0].text)
        assertTrue(coachTips(down).any { "İnişte 1 kez sert frenleme" in it.text })
        assertTrue(coachTips(flat).none { "İnişte" in it.text })
        assertTrue(coachTips(flat).any { "ani frenleme" in it.text })
        // ivmeölçer de aynı anda sert diyorsa doğrulanmış
        val conf = analyze(build(150, -7.0, { t -> Math.round(hardBrake(60.0)(t)).toDouble() }) { s, t ->
            s.gLong = (if (t > 60.0 && t <= 61.5) -4.6 else 0.0) / VehicleFrame.G
        })
        val ce = conf.events.single { it.type == "harsh_brake" }
        assertEquals(1.0, ce.weight, 1e-9)
        assertTrue(ce.text, "doğrulandı" in ce.text && "iniş" in ce.text)
    }

    @Test fun hardBrakeOnFlatWithNoisyGpsAltitudeIsNotTaggedDescent() {
        // GPS yüksekliği ±4 m dalgalanıyor (50 m pencereli eğim düzde %-10'a kadar gösterir)
        val r0 = rnd(7)
        var n = 0.0
        val r = analyze(build(150, 0.0, { t -> Math.round(hardBrake(60.0)(t)).toDouble() }) { s, t ->
            n = 0.8 * n + r0.nextGaussian() * 2.0
            s.alt = 300.0 + n + (if (t in 55.0..62.0) -(t - 55) * 0.6 else 0.0)   // olay çevresinde yerel çukur
        })
        val e = r.events.single { it.type == "harsh_brake" }
        assertFalse(e.text, "iniş" in e.text)
    }

    @Test fun trustedPhoneOverridesSpeedGlitch() {
        // telefon bu sürüşte hız türeviyle uyumlu (gerçek yavaşlamalarda aynı değeri gösteriyor); 100. sn'de hız
        // okuması 1,5 sn'de 32 km/s düşüyor, 4 sn kalıyor, yavaşça geri geliyor (hatalı hız) ama telefon yumuşak
        val glitch: (Double) -> Double? = { t ->
            when { t <= 100.5 || t >= 114.0 -> null; t <= 102.5 -> 60.0 - (t - 100.5) * 16; t <= 106.0 -> 28.0
                else -> 28.0 + (t - 106.0) * 4 }
        }
        val S = build(200, 0.0, { t -> glitch(t) ?: Math.round(moderate(t)).toDouble() }) { s, t ->
            val p = t % 20
            s.gLong = (if (t in 100.0..114.0) 0.0 else if (p in 5.0..8.0) -1.5 else if (p in 12.0..20.0) 0.56 else 0.0) /
                VehicleFrame.G
        }
        assertTrue(phoneTrust(S, accelerations(S), DoubleArray(S.size) { (S[it].gLong ?: Double.NaN) * VehicleFrame.G }) == true)
        assertFalse(analyze(S).events.any { it.type == "harsh_brake" })
        // aynı veri telefonsuz: hız türevi tek kaynak, olay tam ağırlıkla sayılır
        val noPhone = S.map { it.copy(gLong = null) }
        assertEquals(1.0, analyze(noPhone).events.single { it.type == "harsh_brake" }.weight, 1e-9)
    }

    // ------------------------------------------------------------------ QA: kaçırılan gerçek olaylar / kaynak çıkarımı
    /** OBD okuma anı tikten 0..0,45 sn geride (okuma döngüsü tikle hizalı değil); tamsayı km/s. */
    private fun jitteredObd(seconds: Int, f: (Double) -> Double): List<Sample> {
        val out = ArrayList<Sample>()
        var t = 0.0; var i = 0
        while (t <= seconds) {
            val age = if (i % 2 == 0) 0.0 else 0.45
            out.add(Sample(t = 1000 + t, speed = Math.round(f(t - age)).toDouble(), rpm = 2000.0, gear = 3))
            t += 0.5; i++
        }
        return out
    }

    @Test fun realHardBrakeWithJitteredObdTimingIsDetected() {
        // gerçek -6,5 m/s² / 2,3 sn fren; okuma zamanı kaydığından iki tik arası adım > 10 m/s²'ye çıkıyor. Bu adım
        // "fiziksel olmayan" sayılıp türev tam tepede bölünüyor ve fren kaçıyordu
        val v: (Double) -> Double = { t -> when { t < 60 -> 70.0; t < 62.3 -> 70 - (t - 60) * 6.5 * 3.6; else -> 70 - 2.3 * 6.5 * 3.6 } }
        val S = jitteredObd(120, v)
        assertTrue((1 until S.size).any { (S[it - 1].speed!! - S[it].speed!!) / 3.6 / 0.5 > 10.0 })
        val e = analyze(S).events.single { it.type == "harsh_brake" }
        assertTrue(e.value.toString(), e.value <= -5.0)
    }

    @Test fun lonelyDropAfterLongConstantRunIsNotHarsh() {
        // 30 sn sabit 60 km/s, tek örnek 40 (okuma hatası) ve 120. sn'de tek örnek 80: sıçrama atılmalı; bayat
        // aralığa yayılıp dönüşü sahte sert hızlanma / fren olmamalı
        val S = build(200, -6.0, { t -> if (t == 90.0) 40.0 else if (t == 120.0) 80.0 else 60.0 })
        val types = analyze(S).events.map { it.type }
        assertFalse(types.toString(), "harsh_accel" in types || "harsh_brake" in types)
    }

    @Test fun coincidentalIntegerGpsEqualityDoesNotSplitObd() {
        // kayıtlı CSV'de GPS hızı 2 basamak: seyirde ara sıra OBD tamsayısına birebir eşit çıkar (ör. 58,00); bu
        // kaynak geçişi sayılıp türev bölünmemeli (canlı analizle yeniden açılan rapor aynı sonucu vermeli)
        val S = (0..200).map { i ->
            val t = i * 0.5; val v = Math.round(50 + 10 * kotlin.math.sin(t / 10)).toDouble()
            Sample(t = 1000 + t, speed = v, rpm = 2000.0, gpsSpeed = if (i % 25 == 0) v else v - 0.63)
        }
        val acc = accelerations(S)
        assertTrue((3 until S.size).all { acc[it] != null })
    }

    @Test fun gpsValueHeldBeforeSourceSwitchIsNotHarshAccel() {
        // OBD 17 km/s'de takılır (10. sn), GPS de kesik (son fix 9,5. sn, 16,17 km/s tutuluyor). 12,5. sn'de OBD
        // bayatlayınca hız = tutulan GPS değeri; 13,5. sn'de yeni fix (gerçek: 11. sn'den beri 1,8 m/s² yumuşak
        // hızlanma). GPS değeri 9,5. sn'den beri tutuluyordu; segment başı "ilk görünüş" sanılırsa sahte sert hızlanma
        val v: (Double) -> Double = { t -> if (t < 11) 17.0 else 17 + (t - 11) * 1.8 * 3.6 }
        val S = (0..80).map { i ->
            val t = i * 0.5
            val fixT = if (t >= 9.5 && t < 13.5) 9.5 else kotlin.math.floor(t - 0.5) + 0.5
            val gps = if (fixT == 9.5) 16.17 else Math.round((v(fixT - 0.5) + 0.37 + ((fixT * 2).toInt() % 3) * 0.13) * 100) / 100.0
            val obd = if (t < 12.5) 17.0 else null
            Sample(t = 1000 + t, speed = obd ?: gps, rpm = if (obd != null) 1000.0 + i else null, gpsSpeed = gps)
        }
        assertFalse(analyze(S).events.any { it.type == "harsh_accel" })
    }

    @Test fun hardBrakeAcrossObdStallAndGpsSwitchIsDetected() {
        // OBD 29,5. sn'de takılır (70 tutulur), 32. sn'de bayatlar -> GPS; fren (-6 m/s², 70 -> 20 km/s) tam bu arada.
        // OBD türevi iki segment arasında yok: GPS hızının kendi türevi boşluğu doldurmalı
        val v: (Double) -> Double = { t -> when { t < 30 -> 70.0; t < 32.31 -> 70 - (t - 30) * 6 * 3.6; else -> 20.0 } }
        val S = (0..120).map { i ->
            val t = i * 0.5
            val gps = Math.round((v(kotlin.math.floor(t) - 0.5) + 0.37) * 100) / 100.0
            val obd = when { t < 29.5 -> Math.round(v(t)).toDouble(); t < 32.0 -> 70.0; t < 35.0 -> null; else -> Math.round(v(t)).toDouble() }
            Sample(t = 1000 + t, speed = obd ?: gps, rpm = 2000.0, gpsSpeed = gps)
        }
        assertTrue(analyze(S).events.any { it.type == "harsh_brake" })
    }

    @Test fun phoneTrustLagIsPhoneLeadingSpeed() {
        // hız türevi (GPS) telefonun 2 örnek gerisinde: güvenilirlik doğru yönde aranmalı (acc[i] ~ gl[i - 2])
        val r0 = rnd(7)
        val x = DoubleArray(200) { r0.nextGaussian() }
        val S = (0 until 200).map { Sample(t = 1000 + it * 0.5, speed = 50.0) }
        val acc = Array<Double?>(200) { if (it >= 2) x[it - 2] else null }
        assertTrue(phoneTrust(S, acc, x) == true)
    }

    @Test fun phoneTriggeredSpeedConfirmedBrakeShowsStrongerValue() {
        // hız türevi -3 m/s² (eşiğin 0,7 katından fazla, doğrular), telefon -4,5 m/s²: gösterilen değer eşik altı olmamalı
        val v: (Double) -> Double = { t -> when { t < 60 -> 70.0; t < 63 -> 70 - (t - 60) * 3 * 3.6; else -> 70 - 9 * 3.6 } }
        val S = build(120, 0.0, v) { s, t -> s.gLong = (if (t > 60.0 && t <= 63.0) -4.5 else 0.0) / VehicleFrame.G }
        val e = analyze(S).events.single { it.type == "harsh_brake" }
        assertTrue(e.value.toString(), e.value <= -3.5)
    }

    @Test fun engineBrakingOnDescentIsNotRidingBrakes() {
        // -5 % inişte motor freniyle hafif yavaşlama (-0,5 m/s²; fren gücü ~1 m/s²) ve sonra gazla geri alma
        val f: (Double) -> Double = { t -> val p = t % 12; if (p < 8) 60 - p * 0.5 * 3.6 else 45.6 + (p - 8) / 4 * 14.4 }
        val r = analyze(build(260, -5.0, f) { s, t -> s.gLong = (if (t % 12 < 8) -0.5 else 1.0) / VehicleFrame.G })
        assertFalse(r.events.any { it.type == "descent_brake" })
        assertTrue(r.metrics.longestDescentKm > 0.5)
        assertTrue(coachTips(r).any { "motor freni iyi kullanılmış" in it.text })
    }

    @Test fun harshCorneringDetected() {
        val r = analyze(build(120, 0.0, { 40.0 }) { s, t -> s.gLat = if (t in 50.0..52.0) 0.42 else 0.05 })
        assertEquals(1, r.events.count { it.type == "harsh_corner" })
        assertTrue(r.subs.getValue("Viraj") < 100)
        val mild = analyze(build(120, 0.0, { 40.0 }) { s, _ -> s.gLat = 0.30 })
        assertFalse(mild.events.any { it.type == "harsh_corner" })
    }

    @Test fun potholeSpikeIsPotholeNotCorner() {
        // tek örneklik büyük yanal sıçrama + büyük dikey darbe (çukur), düz yol (yön sabit)
        val r = analyze(build(120, 0.0, { 40.0 }) { s, t ->
            s.bearing = 90.0
            s.gVert = if (t == 50.0) 1.1 else 0.12
            s.gLat = if (t == 50.0) 0.62 else 0.04
        })
        assertFalse(r.events.any { it.type == "harsh_corner" })
        val p = r.events.filter { it.type == "pothole" }
        assertEquals(1, p.size)
        assertEquals("Çukur / bozuk yol", p[0].label)
        assertEquals(1.1, p[0].value, 1e-9)
        assertEquals(50.0, p[0].t, 1e-9)
        assertEquals(100, r.subs.getValue("Viraj"))
        assertEquals(analyze(build(120, 0.0, { 40.0 })).total, r.total)     // yol durumu puanı düşürmez
        assertEquals(1.1, r.metrics.maxVertG, 1e-9)
        assertTrue(coachTips(r).any { "çukur" in it.text })
    }

    @Test fun singleLateralSpikeWithoutJoltIsNotCorner() {
        val r = analyze(build(120, 0.0, { 40.0 }) { s, t -> s.gLat = if (t == 50.0) 0.5 else 0.05 })
        assertFalse(r.events.any { it.type == "harsh_corner" })
        assertFalse(r.events.any { it.type == "pothole" })   // gVert yok: çukur da yok
    }

    @Test fun joltsAlternatingWithLateralDoNotMergeIntoCorner() {
        // darbe sızıntısı tek tek örneklerde; aradaki maskeli örnekler birleştirmeyle viraj yapmamalı
        val r = analyze(build(120, 0.0, { 40.0 }) { s, t ->
            val hit = t == 50.0 || t == 51.0 || t == 52.0
            s.gVert = if (hit) 0.9 else 0.1
            s.gLat = if (hit) 0.5 else if (t == 50.5 || t == 51.5) 0.38 else 0.05
        })
        assertFalse(r.events.any { it.type == "harsh_corner" })
        assertEquals(1, r.events.count { it.type == "pothole" })      // 1 sn arayla darbeler birleşir
    }

    @Test fun sustainedLateralWithTurningIsCorner() {
        // 40 km/s'de 4 sn boyunca 0,42 g ve saniyede ~20° dönüş (merkezkaç ile tutarlı)
        val r = analyze(build(120, 0.0, { 40.0 }) { s, t ->
            s.bearing = when { t < 50 -> 0.0; t <= 54 -> (t - 50) * 20.0; else -> 80.0 }
            s.gLat = if (t in 50.0..54.0) 0.42 else 0.04
            s.gVert = 0.15
        })
        val c = r.events.filter { it.type == "harsh_corner" }
        assertEquals(1, c.size)
        assertTrue(c[0].text, "dönüş" in c[0].text)
        assertFalse(r.events.any { it.type == "pothole" })
        assertTrue(r.subs.getValue("Viraj") < 100)
    }

    @Test fun sustainedLateralWithoutHeadingChangeIsNotCorner() {
        // GPS yönü sabitken yanal ivme (ör. yanlış yönelim/titreşim) viraj sayılmaz
        val r = analyze(build(120, 0.0, { 40.0 }) { s, t ->
            s.bearing = 90.0 + if (t.toInt() % 2 == 0) 1.0 else -1.0
            s.gLat = if (t in 50.0..54.0) 0.42 else 0.04
        })
        assertFalse(r.events.any { it.type == "harsh_corner" })
    }

    @Test fun cornerOnRoughRoadStillDetected() {
        // bozuk yolda viraj: dikey titreşim yüksek ama yanal ivmeden küçük -> maskelenmez
        val r = analyze(build(120, 0.0, { 40.0 }) { s, t ->
            s.bearing = if (t < 50) 0.0 else if (t <= 54) (t - 50) * 20.0 else 80.0
            s.gLat = if (t in 50.0..54.0) 0.45 else 0.04
            s.gVert = if (t in 50.0..54.0) 0.42 else 0.1
        })
        assertEquals(1, r.events.count { it.type == "harsh_corner" })
    }

    @Test fun cornerOnVeryRoughRoadNotMaskedByVerticalPeaks() {
        // parke/bozuk yol: her aralıkta dikey TEPE yanal medyandan büyük (0,6..1,0 g); yalıtılmış darbe değil,
        // gerçek (dönüşlü) viraj maskelenmemeli. Aynı yolda tek bir çukur ise hâlâ viraj sayılmamalı.
        val r = analyze(build(120, 0.0, { 40.0 }) { s, t ->
            s.bearing = if (t < 50) 0.0 else if (t <= 54) (t - 50) * 20.0 else 80.0
            s.gLat = if (t in 50.0..54.0) 0.45 else 0.04
            s.gVert = if ((t * 2).toInt() % 2 == 0) 0.6 else 0.95
        })
        assertEquals(1, r.events.count { it.type == "harsh_corner" })
        val p = analyze(build(120, 0.0, { 40.0 }) { s, t ->
            s.gVert = if (t == 50.0 || t == 50.5) 1.4 else 0.15
            s.gLat = if (t == 50.0 || t == 50.5) 0.5 else 0.04
        })
        assertFalse(p.events.any { it.type == "harsh_corner" })
    }

    @Test fun separatePotholesAndSlowSpeedIgnored() {
        val r = analyze(build(120, 0.0, { t -> if (t < 80) 40.0 else 6.0 }) { s, t ->
            s.gVert = if (t == 30.0 || t == 40.0 || t == 100.0) 0.9 else 0.1
        })
        val p = r.events.filter { it.type == "pothole" }
        assertEquals(2, p.size)                         // 100. sn'deki darbe 6 km/s'de: sayılmaz
        assertEquals(listOf(30.0, 40.0), p.map { it.t })
    }

    @Test fun potholeEventHasReportPosition() {
        val S = build(120, 0.0, { 40.0 }) { s, t -> s.lat = 41.0 + t * 1e-5; s.lon = 29.0; s.gVert = if (t == 60.0) 1.0 else 0.1 }
        val rep = TripReport.build(S)
        val pos = rep.eventPositions.filter { it.event.type == "pothole" }
        assertEquals(1, pos.size)
        assertEquals(41.0 + 60 * 1e-5, pos[0].lat, 1e-9)
        assertTrue(reportHtml(rep).contains("Çukur / bozuk yol"))
    }

    @Test fun terrainMetrics() {
        val r = analyze(build(240, 4.0, { 54.0 }))
        val m = r.metrics
        assertTrue(m.hasAltitude)
        assertTrue("çıkış ${m.ascent}", m.ascent in 100.0..160.0)       // 54 km/s*240 s = 3,6 km * 4 % = 144 m
        assertEquals(4.0, m.maxUpGrade!!, 0.5)
        assertTrue(m.pctUp > 90)
    }

    @Test fun overRevAndColdEngine() {
        val r = analyze(build(120, 0.0, { 50.0 }, { s, t -> if (t in 30.0..33.0) { s.rpm = 3800.0 }; if (t < 10) { s.coolant = 30.0; s.rpm = 3000.0 } }))
        assertTrue(r.events.any { it.type == "over_rev" })
        assertTrue(r.events.any { it.type == "cold_abuse" })
    }
}
