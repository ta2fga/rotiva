package com.ta2fga.rotiva.core

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Vites tahmini (desktop app/gear.py ile aynı algoritma).
 *
 * Oran r = hız (km/s) / (devir/1000). Devir ve hız ECU'dan AYRI isteklerle okunur; aralarındaki zaman farkı
 * ivmelenirken oranı bozduğu için [pushRpm]/[pushSpeed] örnekleri zamanca hizalar (hız anına devir
 * enterpolasyonu). Hizalanmış çiftler en yakın vites merkezine eşlenir.
 *
 * Öğrenme (model v3): kararlı sürüş pencerelerinden gelen oran gözlemleri log ölçekli bir histogramda birikir
 * (~%1,5 kutular, 4..70 km/s/1000 d/dk; toplam ağırlık sınırlı, eskiler orantılı söner). Her
 * [GearCfg.reestimateN] yeni gözlemde merkezler yeniden kestirilir: düzleştirilmiş histogramın tepeleri bulunur
 * ve "akla yatkın şanzıman" modeline göre vites numaralarına atanır (oranlar artan, ardışık adım 1,15..2,1;
 * varsayılan oranların ŞEKLİ tek bir ölçek s ∈ 0,6..1,6 ile ölçeklenir; verisi olan viteste gerçek tepe,
 * verisi olmayanda komşu düzeltmeleriyle şekilden doldurma). Tüm artan atamalar denenir, en düşük maliyetli
 * seçilir; böylece gerçek oranlar varsayılandan çok farklı olsa da (ör. ×1,25) vitesler doğru numaralanır.
 *
 * Sınıflama toleransı komşu merkezler arası log yarı aralığa göredir ([GearCfg.gapFrac]); tam ortadaki dar
 * bant (debriyaj kaydırma) tutarsızdır. Sonuç histerezisle
 * yayınlanır: yeni vites ~0,5 sn ve en az 2 örnek (oranı kararlı) sürmeli; tutarsız (debriyaj/geçiş) örneklerde son
 * vites kısa süre korunur. Veri yoksa/eskiyse sonuç "bilinmiyor"dur.
 *
 * Boşta / debriyaj ([NEUTRAL]) hemen (tek örnekle, histerezissiz) yayınlanır; vitese dönüş normal histerezisle. Kanıtlar:
 *  - duruyor (hız < stopSpeed);
 *  - debriyaj basıldı: devir hızla düşerken oran (hız/devir) sıçrıyor, yani devir hızı izlemiyor. Ham devir akışında
 *    ([pushRpm], son iki hız örneğinden hız kestirimiyle) hizalı çifti beklemeden yakalanır; düşüş sırasında oran
 *    3 -> 4 -> 5 merkezlerinden geçtiği için bu adımda vites adayı da oluşmaz;
 *  - rölanti bandında (öğrenilen rölanti + idleBand) hareket: oran hiçbir vitese uymuyor, ya da yüksek bir vitese
 *    (idleGearMax üstü) uyuyor ama araç zaten o viteste değil ve devir hızı izlemiyor (rölantide 4./5. viteste gitmek akla
 *    yatkın değil; boşta kayarken hız düştükçe oran 5 -> 4 -> 3 merkezlerinden geçer), ya da pencerede hız değişirken devir
 *    sabit, ya da boştayken hız düşmeye devam ediyor.
 * Belirsizlikte (rölantide hız ve devir sabit) mevcut durum korunur: viteste giderken "N" ancak yukarıdaki olumlu kanıtla
 * verilir; boştan rölanti bandında yüksek vitese dönüş de olumlu kanıt ister: devir hızı izliyor (birlikte artıyor; ya da
 * devir rölantinin belirgin üstünde sabit/sönmüyor; ya da bantta başlayan aday >= 1 sn oranı kararlı, devir hızla birlikte
 * değişti). Kanıt beklenirken aday birikmeye devam eder (kanıt gelince yeniden başlamaz). Boştan dönüşte devir ve hız aday
 * boyunca birlikte arttıysa süre (holdS) beklenmez; adayın ilk örneği debriyaj kayarken alındıysa (rölanti bandı dışında)
 * aday sıfırdan değil önceki örnekten yeniden başlar.
 * Rölanti devri, dururken ölçülen devirlerin medyanıyla izlenir (kayda yazılmaz; varsayılan idleRpm; soğuk motor için
 * 1200'e kadar).
 *
 * Vites sayısı (4..7, kullanıcı ayarı "Vites sayısı") [GearEstimator.n] ile verilir; şekil [defaultRatios]
 * dizisinden gelir. Kayıtlı modelin vites sayısı ayardan farklıysa öğrenme atılır ve sıfırdan başlar.
 */

/**
 * 2017 C-Elysée 1.6 HDi 92 hp, BE4 5 ileri: km/s per 1000 d/dk. Yalnızca başlangıç ve ŞEKİL; gerçek oranlar
 * veriden öğrenilir (araç bunlardan %60'a kadar farklı olabilir).
 */
val DEFAULT_RATIOS = doubleArrayOf(7.5, 14.0, 21.5, 29.0, 37.0)
/** Ayarda seçilebilen ileri vites sayıları ve varsayılan. */
val GEAR_COUNTS = listOf(4, 5, 6, 7)
const val DEFAULT_GEAR_COUNT = 5
/** Model biçimi: v3 + isteğe bağlı "n" (vites sayısı; yoksa 5). Eski v3 kayıtları 5 vitesli olarak yüklenir. */
const val GEAR_MODEL_VERSION = 3
const val NEUTRAL = 0

/**
 * Vites sayısına göre varsayılan oranlar (km/s per 1000 d/dk; yalnızca başlangıç ve ŞEKİL, gerçek oranlar veriden
 * öğrenilir). Tipik küçük otomobil şanzımanları: 1. vites ~7..8, en üst ~31..41; adımlar alçak viteslerde büyük
 * (~1,6..1,9), üstte küçük (~1,2..1,3). 5 ileri mevcut C-Elysée değerleridir (değişmedi).
 *  - 4 ileri (eski/küçük şehir aracı, kısa son vites): 7,5 14 22 31             adımlar 1,87 1,57 1,41
 *  - 6 ileri (modern dizel/benzinli):                  7,5 13 19,5 26 32,5 39    adımlar 1,73 1,50 1,33 1,25 1,20
 *  - 7 ileri (uzun ekonomi vitesli):                   7 11,5 16,5 22 28 34 41   adımlar 1,64 1,43 1,33 1,27 1,21 1,21
 * Tüm adımlar akla yatkınlık aralığında (1,15..2,1).
 */
fun defaultRatios(n: Int): DoubleArray = when (n) {
    4 -> doubleArrayOf(7.5, 14.0, 22.0, 31.0)
    6 -> doubleArrayOf(7.5, 13.0, 19.5, 26.0, 32.5, 39.0)
    7 -> doubleArrayOf(7.0, 11.5, 16.5, 22.0, 28.0, 34.0, 41.0)
    else -> DEFAULT_RATIOS.copyOf()
}

/** Geçersiz değerleri varsayılana çeker. */
fun clampGearCount(n: Int): Int = if (n in GEAR_COUNTS) n else DEFAULT_GEAR_COUNT
private val KER = DoubleArray(9) { val k = it - 4; exp(-0.5 * (k / 1.3) * (k / 1.3)) }   // düzleştirme çekirdeği

data class GearCfg(
    // eşleme
    val tol: Double = 0.10,            // uç vitesler (1. altı, en üst vitesin üstü) için oransal tolerans
    val gapFrac: Double = 0.75,        // komşu merkeze doğru: log yarı aralığın bu kadarı kabul (orta bant tutarsız)
    val tolMin: Double = 0.05,         // komşu tarafında en az bu kadar tolerans
    val tolSpeedQ: Double = 0.5,       // + tolSpeedQ/hız (OBD hızı tam sayı km/s)
    val minRpm: Double = 450.0,        // altı: motor çalışmıyor -> bilinmiyor
    val idleRpm: Double = 830.0,       // varsayılan rölanti (dizel); dururken ölçülenlerin medyanıyla güncellenir
    val idleBand: Double = 150.0,      // rölanti bandı: devir <= rölanti + bu
    val idleLo: Double = 600.0, val idleHi: Double = 1200.0,   // öğrenilen rölanti sınırları
    val idleN: Int = 31, val idleMinN: Int = 5,                // rölanti medyanı: son bu kadar duruş örneği, en az bu kadarla
    val idleGearMax: Int = 2,          // rölantide bu vitese kadar ağır akış olağan (1./2.); üstü ancak zaten o vitesteyken
    val stopSpeed: Double = 3.0,       // altı: duruyor -> boşta
    val coastSpeed: Double = 5.0,      // üstünde rölanti + uyumsuz oran -> boşta/debriyaj
    // zaman hizalama
    val maxSkew: Double = 0.35,        // en yakın devir örneği en fazla bu kadar uzak olabilir (sn)
    val maxBracket: Double = 1.5,      // enterpolasyon için iki devir örneği arası en fazla (sn)
    // histerezis
    val holdS: Double = 0.5, val holdN: Int = 2,
    val candTol: Double = 0.05,        // aday vites örnekleri arasında oran (log) en fazla bu kadar (+ 1/hız) değişebilir
    val unknownHoldS: Double = 2.0,    // tutarsız örneklerde son durumu koruma süresi
    val staleS: Double = 3.0,          // bu süre hizalı örnek gelmezse bilinmiyor
    // debriyaj / boşta kayma kanıtı
    val declRate: Double = 500.0,      // devir en az bu hızla düşüyor (d/dk/sn) ...
    val declDrop: Double = 0.15, val declMin: Double = 150.0,   // ... en az bu oranda ve bu kadar (d/dk) ...
    val declJump: Double = 0.12,       // ... ve oran (log) en az bu kadar (+ tolSpeedQ/hız) yükseliyor: debriyaj basılı
    val declLag: Double = 0.3,         // sert frende hız okuması gecikebilir: pay = |hız değişimi/sn| * bu / hız
    val coastWinS: Double = 1.2, val coastMinS: Double = 0.5,  // rölantide "devir hızı izlemiyor" penceresi
    val coastDv: Double = 2.0, val coastRel: Double = 0.06,    // pencerede hız en az bu kadar (km/s), oran (log) en az bu kadar değişmeli
    val trackDv: Double = 1.0, val trackRpm: Double = 40.0, val trackTol: Double = 0.03,   // rölantide vites: pencerede hız ve devir birlikte bu kadar artmalı
    val trackMargin: Double = 60.0,    // ... ve devir rölantinin en az bu kadar üstünde (boşta rölanti gürültüsü vites sanılmasın)
    // ya da aday bu kadar süredir oranı kararlı, devir hızla birlikte (düşerek de) değişti ve rölantinin bu kadar üstünde
    val trackSpanS: Double = 1.0, val spanMargin: Double = 60.0,
    // ya da hız/devir sabitken devir rölanti + bu kadar üstünde ve en çok bu kadar düşmüş
    val steadyMargin: Double = 100.0, val steadyDrop: Double = 30.0,
    // öğrenme
    val windowS: Double = 1.5, val minLearnRpm: Double = 1100.0, val minLearnSpeed: Double = 8.0,
    val maxDSpeed: Double = 8.0, val maxDRpm: Double = 1000.0, val maxSpread: Double = 0.03,
    val learnedCount: Int = 40,        // bu kadar gözlemli tepe: vites "öğrenildi"
    // histogram + yeniden kestirim
    val histMin: Double = 4.0, val histMax: Double = 70.0, val histBin: Double = 0.015,   // log kutular (~%1,5)
    val histCap: Double = 6000.0,      // toplam ağırlık üst sınırı (aşılınca orantılı sönüm -> uyum)
    val reestimateN: Int = 25,         // bu kadar yeni gözlemde bir merkezler yeniden kestirilir
    val peakMin: Double = 8.0, val peakFrac: Double = 0.012,   // tepe kütlesi en az max(peakMin, peakFrac*toplam)
    val peakMerge: Double = 0.10,      // log uzaklığı bundan küçük tepeler birleştirilir
    val maxPeaks: Int = 7,             // en az n+2 kullanılır (6-7 vitesli şanzımanlar)
    val shapeSigma: Double = 0.09,     // tepe ile ölçeklenmiş varsayılan şekil arası log sapma ölçeği
    val dropCost: Double = 4.0,        // atanmayan tepe cezası (sigma^2 biriminde)
    val scaleMin: Double = 0.6, val scaleMax: Double = 1.6, val scaleSigma: Double = 0.3, val scalePriorW: Double = 1.0,
    val stepMin: Double = 1.15, val stepMax: Double = 2.1,      // ardışık vites adımı (r[i+1]/r[i]) akla yatkın aralığı
    val gapResetS: Double = 8.0,
)

data class Shift(val t: Double, val fromGear: Int, val toGear: Int, val rpm: Double) {
    val up get() = toGear > fromGear
}

class ShiftTracker(private val gap: Double = GearCfg().gapResetS) {
    var last: Int? = null
    var lastT = 0.0
    private val recent = ArrayDeque<Pair<Double, Double?>>()
    val shifts = ArrayList<Shift>()

    fun update(t: Double, rpm: Double?, gear: Int?): Shift? {
        if (gear == null) {
            if (last != null && t - lastT > gap) { last = null; recent.clear() }
            return null
        }
        var out: Shift? = null
        val l = last
        if (l != null && gear != l && t - lastT <= gap) {
            val pk = recent.filter { lastT - it.first <= 1.5 && it.second != null }.map { it.second!! }
            out = Shift(t, l, gear, if (pk.isNotEmpty()) pk.max() else (rpm ?: 0.0))
            shifts.add(out)
        }
        if (gear != l) recent.clear()
        recent.addLast(t to rpm)
        while (recent.size > 12) recent.removeFirst()
        last = gear; lastT = t
        return out
    }
}

fun detectShifts(seq: List<Triple<Double, Double?, Int?>>): List<Shift> {
    val tr = ShiftTracker()
    for ((t, rpm, g) in seq) tr.update(t, rpm, g)
    return tr.shifts
}

/** Ayrı zamanlarda okunan devir ve hız örneklerinden zamanca hizalı (t, devir, hız) çiftleri üretir. */
class PairAligner(private val maxSkew: Double = 0.35, private val maxBracket: Double = 1.5) {
    private val rpm = ArrayDeque<Pair<Double, Double>>()
    private val pend = ArrayDeque<Pair<Double, Double>>()
    private var latest = 0.0

    fun clear() { rpm.clear(); pend.clear(); latest = 0.0 }

    fun pushRpm(t: Double, v: Double): List<Triple<Double, Double, Double>> {
        rpm.addLast(t to v); while (rpm.size > 16) rpm.removeFirst()
        latest = maxOf(latest, t)
        return resolve()
    }

    fun pushSpeed(t: Double, v: Double): List<Triple<Double, Double, Double>> {
        pend.addLast(t to v); while (pend.size > 16) pend.removeFirst()
        latest = maxOf(latest, t)
        return resolve()
    }

    private fun nearest(t: Double): Pair<Double, Double>? =
        rpm.minByOrNull { abs(it.first - t) }?.takeIf { abs(it.first - t) <= maxSkew }

    private fun resolve(): List<Triple<Double, Double, Double>> {
        val out = ArrayList<Triple<Double, Double, Double>>()
        while (pend.isNotEmpty()) {
            val (ts, sp) = pend.first()
            val before = rpm.lastOrNull { it.first <= ts }
            val after = rpm.firstOrNull { it.first >= ts }
            when {
                before != null && after != null -> {
                    pend.removeFirst()
                    val span = after.first - before.first
                    if (span <= 1e-9) out.add(Triple(ts, before.second, sp))
                    else if (span <= maxBracket) {
                        val f = (ts - before.first) / span
                        out.add(Triple(ts, before.second + (after.second - before.second) * f, sp))
                    } else nearest(ts)?.let { out.add(Triple(ts, it.second, sp)) }
                }
                after == null -> {
                    // sonraki devir örneği henüz gelmedi: bekle; çok gecikirse en yakınla eşle ya da at
                    if (latest - ts <= maxBracket) break
                    pend.removeFirst()
                    nearest(ts)?.let { out.add(Triple(ts, it.second, sp)) }
                }
                else -> { pend.removeFirst(); nearest(ts)?.let { out.add(Triple(ts, it.second, sp)) } }
            }
        }
        return out
    }
}

class GearEstimator(
    ratios: DoubleArray? = null, counts: IntArray? = null, val cfg: GearCfg = GearCfg(), nGears: Int = DEFAULT_GEAR_COUNT,
) {
    /** İleri vites sayısı (4..7). Değiştirmek için [setGearCount] (öğrenme sıfırlanır). */
    @Volatile var n: Int = clampGearCount(nGears)
        private set
    /** Varsayılan şekil (log), [n]'e göre. */
    private var ld = DoubleArray(n) { ln(defaultRatios(n)[it]) }
    @Volatile var ratios: DoubleArray = if (validRatios(ratios)) ratios!!.copyOf() else defaultRatios(n)
    @Volatile var counts: IntArray = if (validRatios(ratios) && counts != null && counts.size == n) counts.copyOf() else IntArray(n)
    private val lmin = ln(cfg.histMin)
    private val bw = ln(1 + cfg.histBin)
    private val nb = ceil((ln(cfg.histMax) - lmin) / bw).toInt()
    /** Log oran histogramı (kararlı gözlem ağırlıkları). */
    var hist = DoubleArray(nb)
        private set
    /** Son kestirimde varsayılan şekle göre ölçek. */
    var scale = 1.0
        private set
    private var pending = 0
    private val win = ArrayDeque<Triple<Double, Double, Double>>()
    private val aligner = PairAligner(cfg.maxSkew, cfg.maxBracket)

    /** Yayınlanan durum: 1..n vites, [NEUTRAL] boşta/debriyaj, null bilinmiyor. */
    var state: Int? = null
        private set
    private var cand: Int? = null
    private var candN = 0
    private var candT0 = 0.0
    private var candR = 0.0                          // adayın ilk örneğindeki log oran
    private var candRpm0 = 0.0                       // ... devir ve hız
    private var candV0 = 0.0
    private var candLast = doubleArrayOf(0.0, 0.0, 0.0, 0.0)   // adayın son örneği (t, log oran, devir, hız)
    private var track: Int? = null                   // rölanti bandında devri hızla birlikte artan (izleyen) aday vites
    private var idleCand: Int? = null                // rölanti bandında kanıtsız (boşta yayınlanan) ama birikmeye devam eden aday
    private val recent = ArrayDeque<Triple<Double, Double, Double>>()   // son hizalı çiftler (boşta kayma penceresi)
    private val speeds = ArrayDeque<Pair<Double, Double>>()             // son iki ham hız örneği ([pushSpeed])
    private var lastRpm: Pair<Double, Double>? = null                   // son ham devir örneği ([pushRpm])
    private val idleBuf = ArrayDeque<Double>()                          // dururken devirler
    private var lastConsistentT = -1e9
    var lastPairT = -1e9
        private set
    val tracker = ShiftTracker(cfg.gapResetS)
    var dirty = false
    /**
     * Sıfırlamadan sonra bu ana kadar vites yayınlanmaz (bilinmiyor). Kayıttaki eski numaralı vitesten yeni numaralıya
     * puanlamada sahte "geçiş" sayılmasın diye [GearCfg.gapResetS]'den uzun tutulur (ShiftTracker zinciri kopar).
     */
    private var muteUntil = -1e9

    /** Kayıt/puanlama için vites (boşta ve bilinmiyor = null). */
    val gear: Int? get() = state?.takeIf { it >= 1 && lastPairT >= muteUntil }
    val neutral: Boolean get() = state == NEUTRAL

    /** Rölanti devri: dururken ölçülenlerin medyanı (yeterli örnek yoksa varsayılan), sınırlı. */
    val idleRpm: Double @Synchronized get() {
        if (idleBuf.size < cfg.idleMinN) return cfg.idleRpm
        val v = idleBuf.sorted()
        val m = v.size / 2
        val med = if (v.size % 2 == 1) v[m] else (v[m - 1] + v[m]) / 2
        return minOf(cfg.idleHi, maxOf(cfg.idleLo, med))
    }

    private fun atIdle(rpm: Double) = rpm <= idleRpm + cfg.idleBand
    val shifts get() = tracker.shifts

    /** Akla yatkın şanzıman: aralık içinde, artan, ardışık adımlar makul (varsayılana bağlı DEĞİL). */
    private fun validRatios(r: DoubleArray?): Boolean {
        if (r == null || r.size != n) return false
        for (i in 0 until n) {
            if (r[i].isNaN() || r[i] < cfg.histMin || r[i] > cfg.histMax) return false
            if (i > 0 && (r[i] / r[i - 1] < 1.05 || r[i] / r[i - 1] > 2.6)) return false
        }
        return true
    }

    /** Kompakt: histogram yalnızca dolu aralık ("h0" = ilk kutu), 0,1 hassasiyetle. */
    @Synchronized fun toJson(): JSONObject {
        val nz = hist.indices.filter { hist[it] >= 0.05 }
        val h0 = nz.firstOrNull() ?: 0
        val h = JSONArray()
        if (nz.isNotEmpty()) for (i in h0..nz.last()) {
            val x = Math.round(hist[i] * 10) / 10.0
            if (x == floor(x)) h.put(x.toLong()) else h.put(x)
        }
        return JSONObject()
            .put("v", GEAR_MODEL_VERSION).put("n", n)
            .put("ratios", JSONArray(ratios.map { Math.round(it * 1000) / 1000.0 }))
            .put("counts", JSONArray(counts.toList()))
            .put("h0", h0).put("h", h)
    }

    @Synchronized fun reset() {
        ratios = defaultRatios(n); counts = IntArray(n); dirty = true
        hist = DoubleArray(nb); scale = 1.0; pending = 0
        win.clear(); aligner.clear(); state = null; cand = null; candN = 0
        recent.clear(); speeds.clear(); lastRpm = null; track = null
        muteUntil = lastPairT + cfg.gapResetS + 0.5
    }

    /**
     * Vites sayısını değiştirir: farklıysa öğrenme tamamen sıfırlanır (eski numaralama anlamsız). Kayıt sırasında
     * da güvenle çağrılabilir (okuma döngüsüyle aynı kilit); değiştiyse true.
     */
    @Synchronized fun setGearCount(nGears: Int): Boolean {
        val k = clampGearCount(nGears)
        if (k == n) return false
        n = k
        ld = DoubleArray(k) { ln(defaultRatios(k)[it]) }
        reset()
        tracker.last = null                          // eski numaralı vitesten yeni numaralıya "geçiş" sayılmasın
        return true
    }

    /** Oranlar ve sayaçlar tek kilitte (aynı uzunlukta; [setGearCount] başka iş parçacığından çağrılabilir). */
    @Synchronized fun snapshot(): Pair<DoubleArray, IntArray> = ratios.copyOf() to counts.copyOf()

    /** Bu vitesin merkezi doğrudan veriden (yeterli gözlemli tepe) mi geliyor? */
    fun learned(g: Int) = counts.getOrNull(g - 1)?.let { it >= cfg.learnedCount } ?: false

    /** En az 3 vites veriden öğrenildi: numaralama (hangi tepe kaçıncı vites) güvenilir. */
    val confident: Boolean get() = (1..n).count { learned(it) } >= 3

    /** (en yakın merkez indeksi, log sapma) */
    private fun nearest(r: Double): Pair<Int, Double> {
        val lr = ln(r)
        val rt = ratios
        var bi = 0; var be = Double.MAX_VALUE
        for (k in rt.indices) {
            val e = abs(lr - ln(rt[k]))
            if (e < be) { be = e; bi = k }
        }
        return bi to (lr - ln(rt[bi]))
    }

    /** i. merkezin d (log sapma) yönündeki toleransı: komşuya doğru yarı aralığın [GearCfg.gapFrac] kadarı. */
    private fun tolAt(i: Int, d: Double): Double {
        val rt = ratios
        val j = i + if (d > 0) 1 else -1
        if (j < 0 || j > rt.size - 1) return ln(1 + cfg.tol)
        val half = abs(ln(rt[j] / rt[i])) / 2
        return maxOf(ln(1 + cfg.tolMin), cfg.gapFrac * half)
    }

    /** Tek (hizalı) örnek: 1..n, [NEUTRAL] ya da null (tutarsız/bilinmiyor). */
    fun classify(rpm: Double?, speed: Double?): Int? {
        if (rpm == null || speed == null || rpm < cfg.minRpm) return null
        if (speed < cfg.stopSpeed) return NEUTRAL
        val (i, d) = nearest(speed / (rpm / 1000.0))
        if (abs(d) <= tolAt(i, d) + cfg.tolSpeedQ / speed) return i + 1
        if (atIdle(rpm) && speed >= cfg.coastSpeed) return NEUTRAL
        return null
    }

    /** Hizalı çiftte debriyaj/boşta kanıtı (sınıflama bir vites dese bile). [prev]: önceki hizalı çift. */
    private fun clutch(t: Double, rpm: Double, speed: Double, raw: Int?, prev: Triple<Double, Double, Double>?): Boolean {
        val tr = track; track = null                 // izleme yalnızca ardışık örneklerde sürer
        if (rpm < cfg.minRpm || speed < cfg.coastSpeed) return false
        // devir hızla düşüyor, oran sıçrıyor (devir hızı izlemiyor): debriyaj basıldı. Zaten boştaysa gerekmez: geçişte
        // yeni vitese oturan ilk örnek (devir hâlâ düşerken) aday sayılabilsin.
        if (state != NEUTRAL && prev != null && t - prev.first > 0 && t - prev.first <= 1.0 && prev.third > 0 &&
            prev.second >= cfg.minRpm && jump(t - prev.first, prev.second, rpm, prev.third, speed)) return true
        if (!atIdle(rpm)) return false
        // rölantide yüksek vites: ancak araç zaten o viteste ise (devir hızla birlikte rölantiye indiyse) ya da devir
        // hızı izliyorsa (alçak devirde vites büyütüp hızlanma; boşta rölantide devir hızı izlemez)
        if (raw != null && raw > cfg.idleGearMax && raw != state) {
            if (idleTrack(t, rpm, speed, raw, tr)) { track = raw; return false }   // izlemesi görülmüş aday: oran kararlı kaldıkça sürer
            idleCand = raw                           // kanıt yok: boşta, ama aday (oranı kararlıysa) birikmeye devam eder
            return true
        }
        val old = recent.firstOrNull { t - it.first <= cfg.coastWinS }
        if (old == null || t - old.first < cfg.coastMinS || old.third <= 0 || old.second < cfg.minRpm)
            return state == NEUTRAL   // pencere yok: boştaysa boşta kalır
        // rölantide pencere boyunca hız değişiyor ama devir izlemiyor: boşta kayma (oran değişimi; uçlardaki tam sayı
        // hız yuvarlaması için + 1/hız pay). Örnek hâlâ mevcut vitese uyuyorsa (viteste rölantiye inildi) uygulanmaz.
        if (raw != state && abs(speed - old.third) >= cfg.coastDv &&
            abs(ln(speed / old.third) - ln(rpm / old.second)) >= cfg.coastRel + 1.0 / speed) {
            if (state == NEUTRAL) idleCand = raw     // zaten boşta: pencere eski (debriyaj) örnekleri içerebilir, aday sürer
            return true
        }
        // boştayken rölantide hız düşmeye devam ediyor: vitese geçilmedi (viteste rölantide hız düşemez)
        return state == NEUTRAL && speed < old.third
    }

    /**
     * Rölanti bandında [raw] vitesinin takılı olduğuna kanıt: devir hızı izliyor (boşta devir rölantide sabit kalır ya da
     * rölantiye söner, hızı izlemez).
     */
    private fun idleTrack(t: Double, rpm: Double, speed: Double, raw: Int, tr: Int?): Boolean {
        val idle = idleRpm
        val lr = ln(speed / (rpm / 1000.0))
        // aday rölanti bandında başladı, uzun süredir oranı kararlı ve devir hızla aynı yönde, orantılı değişti (birlikte
        // artıyor ya da düşüyor). Bandın üstünde başlayan aday sayılmaz: boşta devir sönerken frenle oran kararlı görünebilir.
        if (raw == cand && t - candT0 >= cfg.trackSpanS && rpm >= idle + cfg.spanMargin && atIdle(candRpm0) &&
            abs(speed - candV0) >= cfg.trackDv && abs(rpm - candRpm0) >= cfg.trackRpm &&
            (speed > candV0) == (rpm > candRpm0) && abs(lr - candR) <= cfg.trackTol + 1.0 / speed) return true
        if (rpm < idle + cfg.trackMargin) return false
        // izleme ardışık örneklerde, oran kararlı kaldıkça sürer
        if (raw == tr && raw == cand && abs(lr - candR) <= cfg.candTol + 1.0 / speed) return true
        return recent.any { tracks(t, rpm, speed, it) }
    }

    /**
     * [p] (önceki hizalı çift) -> şimdi: devir hızı izliyor. Hız ve devir birlikte yükseliyor ya da ikisi de sabitken
     * devir rölantinin belirgin üstünde ve sönmüyor (boşta devir rölantiye iner).
     */
    private fun tracks(t: Double, rpm: Double, speed: Double, p: Triple<Double, Double, Double>): Boolean {
        if (!(t - p.first >= cfg.coastMinS && t - p.first <= cfg.coastWinS && p.second >= cfg.minRpm && p.third > 0)) return false
        if (abs(ln(speed / p.third) - ln(rpm / p.second)) > cfg.trackTol + 1.0 / speed) return false
        if (speed - p.third >= cfg.trackDv && rpm - p.second >= cfg.trackRpm) return true
        return rpm >= idleRpm + cfg.steadyMargin && p.second >= idleRpm + cfg.steadyMargin && rpm - p.second >= -cfg.steadyDrop
    }

    /** dt sürede devir rp -> rpm hızla düşerken hız vp -> v aynı oranda düşmedi (oran sıçradı): debriyaj. */
    private fun jump(dt: Double, rp: Double, rpm: Double, vp: Double, v: Double): Boolean {
        if ((rp - rpm) / dt < cfg.declRate || rp - rpm < maxOf(cfg.declMin, cfg.declDrop * rp)) return false
        val lag = abs(v - vp) / dt * cfg.declLag / v
        return ln(v / rpm) - ln(vp / rp) >= cfg.declJump + cfg.tolSpeedQ / v + lag
    }

    /** Son iki ham hız örneğinden [x] anındaki hız (doğrusal iç/dış kestirim, en fazla 0,6 sn dışarı). */
    private fun speedAt(x: Double): Double? {
        val (t2, v2) = speeds.lastOrNull() ?: return null
        val (t1, v1) = speeds.first()
        if (speeds.size < 2 || !(t2 - t1 > 0 && t2 - t1 <= 1.5)) return if (abs(x - t2) <= 0.6) v2 else null
        if (x > t2 + 0.6 || x < t1 - 0.6) return null
        return v1 + (v2 - v1) * (x - t1) / (t2 - t1)
    }

    /** Ham devir akışında debriyaj: devir hızla düşüyor, hız (kestirim) aynı oranda düşmüyor. */
    private fun declutch(t: Double, rpm: Double): Boolean {
        val (tp, rp) = lastRpm ?: return false
        if (state == NEUTRAL || rpm < cfg.minRpm || !(t - tp > 0 && t - tp <= 1.0)) return false
        val vt = speedAt(t) ?: return false
        val vp = speedAt(tp) ?: return false
        if (vt < cfg.coastSpeed || vp <= 0) return false
        return jump(t - tp, rp, rpm, vp, vt)
    }

    private fun learn(t: Double) {
        while (win.isNotEmpty() && t - win.first().first > cfg.windowS) win.removeFirst()
        val w = win.toList()
        if (w.size < 3 || w.last().first - w.first().first < cfg.windowS * 0.6) return
        val rp = w.map { it.second }
        val sp = w.map { it.third }
        val mr = rp.average(); val ms = sp.average()
        if (mr < cfg.minLearnRpm || ms < cfg.minLearnSpeed) return
        if (sp.max() - sp.min() > cfg.maxDSpeed || rp.max() - rp.min() > cfg.maxDRpm) return
        val rs = w.map { it.third / (it.second / 1000.0) }
        if ((rs.max() - rs.min()) / rs.average() > cfg.maxSpread + 1.0 / ms) return
        updateCluster(ms / (mr / 1000.0))
    }

    /** Kararlı gözlemi log histograma ekler; her [GearCfg.reestimateN] gözlemde merkezleri yeniden kestirir. */
    private fun updateCluster(r: Double) {
        val x = (ln(r) - lmin) / bw - 0.5
        if (x < -0.5 || x > nb - 0.5) return
        val i0 = floor(x).toInt()
        val f = x - i0
        if (i0 in 0 until nb) hist[i0] += 1 - f
        if (i0 + 1 < nb) hist[i0 + 1] += f
        val tot = hist.sum()
        if (tot > cfg.histCap) {                       // orantılı sönüm: eski veri yavaşça unutulur
            val k = cfg.histCap / tot
            for (i in hist.indices) hist[i] *= k
        }
        pending++
        dirty = true
        if (pending >= cfg.reestimateN) reestimate()
    }

    /** Düzleştirilmiş histogram tepeleri: (log merkez, kütle) artan sırada. */
    private fun peaks(): List<Pair<Double, Double>> {
        val h = hist; val n = nb
        val sm = DoubleArray(n) { i -> var a = 0.0; for (k in -4..4) if (i + k in 0 until n) a += KER[k + 4] * h[i + k]; a }
        val thr = maxOf(cfg.peakMin, cfg.peakFrac * h.sum())
        val cand = ArrayList<Pair<Int, Double>>()
        for (i in 0 until n) {
            val left = if (i > 0) sm[i - 1] else 0.0
            val right = if (i < n - 1) sm[i + 1] else 0.0
            if (sm[i] > left && sm[i] >= right) {
                var m = 0.0
                for (j in maxOf(0, i - 3) until minOf(n, i + 4)) m += h[j]
                if (m >= thr) cand.add(i to m)
            }
        }
        val merge = cfg.peakMerge / bw                  // çok yakın tepeler birleşir (büyük olan kalır)
        val kept = ArrayList<Pair<Int, Double>>()
        for (p in cand.sortedWith(compareBy({ -it.second }, { it.first }))) {
            if (kept.all { abs(p.first - it.first) >= merge }) kept.add(p)
        }
        val ks = kept.take(maxOf(cfg.maxPeaks, this.n + 2)).sortedBy { it.first }   // 6-7 vites: yedek tepe payı
        val out = ArrayList<Pair<Double, Double>>()
        for ((k, p) in ks.withIndex()) {               // merkez: komşu tepelerin ortasına kadar ağırlıklı ortalama
            val i = p.first
            val lo = if (k > 0) (ks[k - 1].first + i) / 2.0 else -1e9
            val hi = if (k < ks.size - 1) (ks[k + 1].first + i) / 2.0 else 1e9
            var w = 0.0; var wj = 0.0
            for (j in maxOf(0, i - 4) until minOf(n, i + 5)) if (j > lo && j < hi) { w += h[j]; wj += h[j] * j }
            if (w > 0) out.add(lmin + (wj / w + 0.5) * bw to w)
        }
        return out
    }

    private class Fit(val cost: Double, val ratios: DoubleArray, val scale: Double, val mass: DoubleArray)

    /** assign[j]: tepe j'nin vites indeksi (0..n-1) ya da -1 (atanmadı). Akla yatkın değilse null. */
    private fun fit(pk: List<Pair<Double, Double>>, assign: IntArray): Fit? {
        val n = n; val LD = ld
        val w = DoubleArray(pk.size) { sqrt(pk[it].second) }
        var sw = 0.0; var sd = 0.0
        for (j in pk.indices) if (assign[j] >= 0) { sw += w[j]; sd += w[j] * (pk[j].first - LD[assign[j]]) }
        val ls = sd / (sw + cfg.scalePriorW)
        if (ls < ln(cfg.scaleMin) || ls > ln(cfg.scaleMax)) return null
        var cost = cfg.scalePriorW * (ls / cfg.scaleSigma) * (ls / cfg.scaleSigma)
        for (j in pk.indices) {
            if (assign[j] < 0) cost += cfg.dropCost * w[j]
            else { val e = (pk[j].first - LD[assign[j]] - ls) / cfg.shapeSigma; cost += w[j] * e * e }
        }
        // vites başına log düzeltme: veri varsa tepenin kendisi, yoksa komşu düzeltmelerinden (şekil korunur)
        val corr = DoubleArray(n) { Double.NaN }
        val mass = DoubleArray(n)
        for (j in pk.indices) if (assign[j] >= 0) { corr[assign[j]] = pk[j].first - LD[assign[j]]; mass[assign[j]] = pk[j].second }
        val known = (0 until n).filter { !corr[it].isNaN() }
        val full = corr.copyOf()
        for (g in 0 until n) {
            if (!full[g].isNaN()) continue
            val lo = known.lastOrNull { it < g }
            val hi = known.firstOrNull { it > g }
            full[g] = when {
                lo != null && hi != null -> corr[lo] + (corr[hi] - corr[lo]) * (g - lo) / (hi - lo)
                lo != null -> corr[lo]
                else -> corr[hi!!]
            }
        }
        val r = DoubleArray(n) { exp(LD[it] + full[it]) }
        for (g in 1 until n) { val st = r[g] / r[g - 1]; if (st < cfg.stepMin || st > cfg.stepMax) return null }
        return Fit(cost, r, exp(ls), mass)
    }

    /** Son kestirimde değerlendirilen (budanmamış) atama sayısı (test/izleme). */
    var fitCalls = 0
        private set

    /**
     * Histogramdan n merkezi yeniden kestirir (tüm artan atamalar denenir); değiştiyse true.
     *
     * Budama: art arda atanan iki tepe (vites g1 < g2) arasındaki log oran (g2-g1)·ln(stepMin)..(g2-g1)·ln(stepMax)
     * dışındaysa o dal [fit]'in adım denetiminden zaten geçemez (aradaki adımların çarpımı tam o orandır); atlanır.
     * Sonuç budamasız aramayla aynıdır, ama 7 tepe x 7 vites için C(14,7)=3432 yerine çok daha az atama denenir.
     */
    @Synchronized fun reestimate(): Boolean {
        pending = 0
        val pk = peaks()
        if (pk.isEmpty()) return false
        val n = n
        var best: Fit? = null
        val assign = IntArray(pk.size) { -1 }
        val lMin = ln(cfg.stepMin); val lMax = ln(cfg.stepMax)
        var calls = 0
        fun rec(j: Int, nextG: Int, lastJ: Int) {
            if (j == pk.size) {
                calls++
                if (nextG > 0) fit(pk, assign)?.let { f -> if (best == null || f.cost < best!!.cost) best = f }
                return
            }
            assign[j] = -1
            rec(j + 1, nextG, lastJ)
            for (g in nextG until n) {
                if (lastJ >= 0) {
                    val d = g - assign[lastJ]; val st = pk[j].first - pk[lastJ].first
                    if (st < d * lMin - 1e-9 || st > d * lMax + 1e-9) continue
                }
                assign[j] = g; rec(j + 1, g + 1, j)
            }
            assign[j] = -1
        }
        rec(0, 0, -1)
        fitCalls = calls
        val b = best ?: return false
        val old = ratios
        val changed = old.size != n || (0 until n).any { abs(b.ratios[it] - old[it]) / old[it] > 1e-4 }
        ratios = b.ratios; scale = b.scale
        counts = IntArray(n) { b.mass[it].roundToInt() }
        dirty = true
        return changed
    }

    /** Zaman damgalı devir örneği (ayrı okunan hız ile hizalanır). */
    @Synchronized fun pushRpm(t: Double, rpm: Double): Int? {
        for ((pt, r, s) in aligner.pushRpm(t, rpm)) step(pt, r, s)
        if (declutch(t, rpm)) {                      // hizalı çifti beklemeden: debriyaj -> hemen boşta
            state = NEUTRAL; cand = null; candN = 0
            lastConsistentT = t
        }
        lastRpm = t to rpm
        return gear
    }

    /** Zaman damgalı hız örneği. */
    @Synchronized fun pushSpeed(t: Double, speed: Double): Int? {
        speeds.addLast(t to speed); while (speeds.size > 2) speeds.removeFirst()
        for ((pt, r, s) in aligner.pushSpeed(t, speed)) step(pt, r, s)
        return gear
    }

    /** Hizalanmış çift. [skew]: devir ve hız örnekleri arasındaki süre (bilinirse); çok büyükse yok sayılır. */
    @Synchronized fun update(t: Double, rpm: Double?, speed: Double?, skew: Double = 0.0): Int? {
        if (rpm == null || speed == null || abs(skew) > cfg.maxSkew) return gearAt(t)
        step(t, rpm, speed)
        return gear
    }

    private fun step(t: Double, rpm: Double, speed: Double) {
        lastPairT = t
        if (rpm >= cfg.minRpm && speed > 0) {
            win.addLast(Triple(t, rpm, speed))
            while (win.size > 64) win.removeFirst()
            learn(t)
        } else win.clear()
        if (speed < 1.0 && rpm >= cfg.minRpm) {     // duruyor: rölanti devri
            idleBuf.addLast(rpm); while (idleBuf.size > cfg.idleN) idleBuf.removeFirst()
        }
        var raw = classify(rpm, speed)
        idleCand = null
        if (raw != NEUTRAL && clutch(t, rpm, speed, raw, recent.lastOrNull())) raw = NEUTRAL
        recent.addLast(Triple(t, rpm, speed))
        while (recent.size > 32 || (recent.isNotEmpty() && t - recent.first().first > cfg.coastWinS + 0.5)) recent.removeFirst()
        if (raw == null) {
            cand = null; candN = 0
            if (state != null && t - lastConsistentT > cfg.unknownHoldS) state = null
        } else {
            lastConsistentT = t
            if (raw == NEUTRAL) {                    // boşta/debriyaj: histerezissiz, hemen
                state = NEUTRAL
                val ic = idleCand
                if (ic == null) { cand = null; candN = 0 }
                else pushCand(t, rpm, speed, ic)     // kanıt bekleyen aday birikir (yayınlanmaz)
            } else if (raw == state) { cand = null; candN = 0 }
            else {
                pushCand(t, rpm, speed, raw)
                // boştan: aday boyunca devir ve hız birlikte arttı (oran kararlı): vites takılı, süre beklenmez (boşta devir
                // ancak gaza basınca artar, hız artmaz; debriyaj kavrarken devir alttan yükselse de hız sabit kalır)
                val rise = state == NEUTRAL && speed - candV0 >= cfg.trackDv && rpm - candRpm0 >= cfg.trackRpm
                if (candN >= cfg.holdN && (state == null || rise || t - candT0 >= cfg.holdS)) { state = raw; cand = null; candN = 0 }
            }
        }
        tracker.update(t, rpm, gear)
    }

    /**
     * Aday vitese örnek ekler: yalnızca oranı kararlıysa birikir (debriyaj bırakılırken/devir sönerken geçici bantlar
     * sayılmaz).
     */
    private fun pushCand(t: Double, rpm: Double, speed: Double, g: Int) {
        val lr = ln(speed / (rpm / 1000.0))
        val tol = cfg.candTol + 1.0 / speed
        if (g == cand && abs(lr - candR) <= tol) candN++
        else if (g == cand && abs(lr - candLast[1]) <= tol && !atIdle(rpm)) {
            // ilk örnekten kaydı (ör. ilk örnek debriyaj kayarken): aday önceki örnekten yeniden başlar. Rölanti bandında
            // değil: boşta kayarken oran yavaşça kayar, aday onu adım adım izlememeli
            candN = 2; candT0 = candLast[0]; candR = candLast[1]; candRpm0 = candLast[2]; candV0 = candLast[3]
        } else { cand = g; candN = 1; candT0 = t; candR = lr; candRpm0 = rpm; candV0 = speed }
        candLast = doubleArrayOf(t, lr, rpm, speed)
    }

    /** [now] anındaki yayınlanabilir durum (hizalı veri eskiyse null = bilinmiyor). */
    @Synchronized fun stateAt(now: Double): Int? = if (now - lastPairT > cfg.staleS || now < muteUntil) null else state
    fun gearAt(now: Double): Int? = stateAt(now)?.takeIf { it >= 1 }

    /** Gösterim: "1".."n", "N" (boşta/debriyaj) ya da "—" (bilinmiyor). */
    fun label(now: Double): String = gearLabel(stateAt(now))

    companion object {
        /**
         * [nGears]: ayardaki vites sayısı. Eski (varsayılana bağlı, v1/v2) öğrenme ve vites sayısı ayardan farklı
         * model atılır (sıfırdan öğrenme). "n" alanı olmayan v3 kaydı 5 vitesli sayılır.
         */
        fun fromJson(j: JSONObject?, nGears: Int = DEFAULT_GEAR_COUNT): GearEstimator {
            val n = clampGearCount(nGears)
            if (j == null || j.optInt("v", 1) != GEAR_MODEL_VERSION || j.optInt("n", 5) != n) return GearEstimator(nGears = n)
            val r = j.optJSONArray("ratios")?.let { a -> DoubleArray(a.length()) { a.getDouble(it) } }
            val c = j.optJSONArray("counts")?.let { a -> IntArray(a.length()) { a.getInt(it) } }
            val g = GearEstimator(r, c, nGears = n)
            val h0 = j.optInt("h0", 0)
            j.optJSONArray("h")?.let { a ->
                for (i in 0 until a.length()) if (h0 + i in g.hist.indices) g.hist[h0 + i] = maxOf(0.0, a.optDouble(i, 0.0))
            }
            return g
        }
    }
}

fun gearLabel(state: Int?): String = when (state) { null -> "—"; NEUTRAL -> "N"; else -> state.toString() }
