package com.ta2fga.rotiva.service

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.ta2fga.rotiva.ble.BleScanner
import com.ta2fga.rotiva.ble.BleTransport
import com.ta2fga.rotiva.core.*
import com.ta2fga.rotiva.data.Prefs
import com.ta2fga.rotiva.sensors.GpsFix
import com.ta2fga.rotiva.sensors.SensorHub
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max

enum class Mode(val label: String) { NONE("Bağlı değil"), OBD("OBD adaptörü"), DEMO("Demo"), PHONE("Telefon modu") }
enum class LinkState { IDLE, CONNECTING, CONNECTED, RECONNECTING }

data class Conn(val mode: Mode = Mode.NONE, val state: LinkState = LinkState.IDLE, val detail: String = "",
                val obdOk: Boolean = false, val gpsOk: Boolean = false)

/** Canlı değerler (2 Hz). */
data class Live(
    val speed: Double? = null, val rpm: Double? = null, val gear: Int? = null, val gearLabel: String = "—", val load: Double? = null,
    val coolant: Double? = null, val alt: Double? = null, val grade: Double? = null,
    val gLong: Double? = null, val gLat: Double? = null, val calibrated: Boolean = false,
    val gpsAcc: Double? = null, val hasBaro: Boolean = false, val hasAccel: Boolean = false,
)

data class TripUi(
    val active: Boolean = false, val paused: Boolean = false, val distanceKm: Double = 0.0, val durationS: Double = 0.0,
    val ascent: Double = 0.0, val descent: Double = 0.0, val score: Int? = null, val samples: Int = 0,
)

/**
 * Sürüş ekranına özgü kutucukların ([DRIVE_ITEMS]) değerleri; sürüş yokken sürüş değerleri null ("—").
 * Vites sayısaldır (metni [Live.gearLabel] verir).
 */
fun driveValues(l: Live, t: TripUi): Map<String, Double?> = mapOf(
    DRIVE_SPEED to l.speed, "drv_rpm" to l.rpm, DRIVE_GEAR to l.gear?.toDouble(), "drv_alt" to l.alt,
    "drv_grade" to l.grade, "drv_glong" to l.gLong, "drv_glat" to l.gLat,
    "trip_dist" to (if (t.active) t.distanceKm else null),
    "trip_time" to (if (t.active) Math.floor(t.durationS / 60) else null),
    "trip_score" to (if (t.active) t.score?.toDouble() else null),
)

/**
 * Uygulama motoru (süreç tekili): kaynaklar (OBD/Demo/Telefon) + sensörler + kayıt. Ön plan servisi
 * ([RecordingService]) süreci canlı tutar; ekran kapalıyken de kayıt sürer.
 */
object Engine {
    private lateinit var app: Context
    private var inited = false
    lateinit var prefs: Prefs; private set
    lateinit var recorder: TripRecorder; private set
    lateinit var store: TripStore; private set
    lateinit var scanner: BleScanner; private set

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val obdDispatcher = Executors.newSingleThreadExecutor { Thread(it, "obd-io") }.asCoroutineDispatcher()

    val conn = MutableStateFlow(Conn())
    val values = MutableStateFlow<Map<String, Double?>>(emptyMap())
    /** Son okuması gecikmiş (ama henüz silinmemiş) değerler: arayüzde soluk gösterilir. */
    val stale = MutableStateFlow<Set<String>>(emptySet())
    val live = MutableStateFlow(Live())
    val trip = MutableStateFlow(TripUi())
    val message = MutableStateFlow<String?>(null)
    val finishedTripId = MutableStateFlow<String?>(null)
    val unfinished = MutableStateFlow<TripRecorder.Unfinished?>(null)
    val catalog: List<Item> by lazy { buildCatalog(null) + PHONE_ITEMS }
    /** Sürüş ekranında seçilebilecek değerler: sürüşe özgü + Panom kataloğu. */
    val driveItems: List<Item> by lazy { driveCatalog(catalog) }
    /** UI'nin görmek istediği anahtarlar (Panom / Sürüş kutucukları / görünür liste). */
    val wanted = MutableStateFlow<Set<String>>(emptySet())
    val log = ArrayDeque<String>()

    private var mainJob: Job? = null
    private var obdJob: Job? = null
    private var tickJob: Job? = null
    private var hub: SensorHub? = null
    private var elm: Elm327? = null
    private var mode = Mode.NONE
    private var deviceAddress: String? = null
    private var gearEst = GearEstimator()

    private val frame = VehicleFrame()
    private val fuser = AltitudeFuser()
    private val demo = DemoWorld()
    private val obdVals = HashMap<String, Double?>()
    private val obdTs = HashMap<String, Double>()
    @Volatile private var obdSpeedTs = 0.0
    @Volatile private var lastFix: GpsFix? = null
    private var prevFix: GpsFix? = null
    private var elevTracker = ElevationTracker()
    private var tripDistM = 0.0
    private var lastTickT = 0.0
    private var altBuf = ArrayDeque<Pair<Double, Double>>()   // (mesafe m, yükseklik m)
    private var lastBearingRate = 0.0
    private var lastScoreT = 0.0
    private var lastScore: Int? = null
    private var tripStartMono = 0.0

    val PHONE_ITEMS = listOf(
        Item("gps_speed", "GPS Hızı", "km/s", "Telefon", 0.0, 200.0, decimals = 0),
        Item("alt", "Yükseklik (GPS+barometre)", "m", "Telefon", 0.0, 3000.0, decimals = 0),
        Item("grade", "Yol Eğimi", "%", "Telefon", -15.0, 15.0, decimals = 1),
        Item("g_long", "Boylamasına İvme", "g", "Telefon", -1.0, 1.0, decimals = 2),
        Item("g_lat", "Yanal İvme", "g", "Telefon", -1.0, 1.0, warnHi = 0.35, critHi = 0.6, decimals = 2),
        Item("g_vert", "Dikey Darbe", "g", "Telefon", 0.0, 2.0, warnHi = 0.4, critHi = DEFAULT_CFG.potholeG, decimals = 2),
        Item("asc", "Toplam Çıkış", "m", "Telefon", 0.0, 3000.0, decimals = 0),
        Item("desc", "Toplam İniş", "m", "Telefon", 0.0, 3000.0, decimals = 0),
    )

    fun init(ctx: Context) {
        if (inited) return
        inited = true
        app = ctx.applicationContext
        prefs = Prefs(app)
        store = TripStore(File(app.filesDir, "trips"))
        scanner = BleScanner(app)
        gearEst = GearEstimator.fromJson(prefs.gearJson, prefs.gearCount.value)   // vites sayısı farklıysa sıfırdan
        recorder = TripRecorder(store, TripCfg(autoStart = prefs.autoStart.value), gearEst)
        scope.launch { prefs.autoStart.collect { recorder.cfg.autoStart = it } }
        unfinished.value = recorder.findUnfinished()
    }

    private fun logLine(s: String) { synchronized(log) { log.addLast(s); while (log.size > 200) log.removeFirst() } }

    // ------------------------------------------------------------------ yaşam döngüsü
    fun running() = mode != Mode.NONE

    fun begin(newMode: Mode, address: String? = null): Boolean {
        if (running()) stop()
        mode = newMode
        deviceAddress = address
        conn.value = Conn(newMode, LinkState.CONNECTING, "Başlatılıyor")
        try {
            ContextCompat.startForegroundService(app, Intent(app, RecordingService::class.java))
        } catch (e: Exception) {
            mode = Mode.NONE
            conn.value = Conn()
            message.value = "Servis başlatılamadı: ${e.message}"
            return false
        }
        return true
    }

    /** Servis ön plana alınınca çağrılır. */
    fun onServiceStarted() {
        if (mainJob?.isActive == true) return
        mainJob = scope.launch { runSources() }
    }

    fun stop() {
        mainJob?.cancel(); obdJob?.cancel(); tickJob?.cancel()
        mainJob = null; obdJob = null; tickJob = null
        runCatching { elm?.disconnect() }
        elm = null
        hub?.stop(); hub = null
        savePrefsGear()
        if (recorder.active && !recorder.paused) recorder.pause()
        if (recorder.active) recorder.flush()
        mode = Mode.NONE
        conn.value = Conn()
        values.value = emptyMap()
        stale.value = emptySet()
        live.value = Live()
        app.stopService(Intent(app, RecordingService::class.java))
    }

    private fun savePrefsGear() { prefs.gearJson = gearEst.toJson() }

    private suspend fun runSources() = coroutineScope {
        obdVals.clear(); obdTs.clear(); lastFix = null; prevFix = null
        lastTickT = 0.0
        if (recorder.active) rebuildTripState(recorder.samples)
        when (mode) {
            Mode.DEMO -> { conn.value = Conn(Mode.DEMO, LinkState.CONNECTED, "Simülatör", obdOk = true, gpsOk = true); obdJob = launch(obdDispatcher) { demoObdLoop() } }
            Mode.OBD -> { startHub(); obdJob = launch(obdDispatcher) { obdLoop() } }
            Mode.PHONE -> { startHub(); conn.value = Conn(Mode.PHONE, LinkState.CONNECTED, "GPS hızı kullanılıyor") }
            else -> {}
        }
        tickJob = launch { tickLoop() }
    }

    private fun startHub() {
        val h = SensorHub(app, frame, fuser) { fix -> lastFix = fix }
        hub = h
        h.start()
    }

    // ------------------------------------------------------------------ OBD
    private val demoKeys = PIDS.map { it.key }

    private fun demoObdLoop() {
        // Demo: gerçek ELM istemcisi + simülatör taşıması (masaüstündeki gibi)
        val e = Elm327(SimTransport(), ::logLine)
        elm = e
        try {
            e.connect()
            pollLoop(e)
        } catch (ex: Exception) {
            if (mode == Mode.DEMO && obdJob?.isActive != false) message.value = "Demo hatası: ${ex.message}"
        }
    }

    private suspend fun obdLoop() {
        val btm = app.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        var first = true
        var fails = 0
        while (currentCoroutineContext().isActive) {
            conn.update { it.copy(state = if (first) LinkState.CONNECTING else LinkState.RECONNECTING, detail = if (first) "Bağlanıyor" else "Yeniden bağlanıyor", obdOk = false) }
            // Adres yoksa (otomatik bul) ya da doğrudan bağlantı üst üste başarısızsa: süzgeçli, ilk eşleşmede duran tarama
            if (deviceAddress == null || fails >= 2) {
                conn.update { it.copy(detail = "Adaptör aranıyor") }
                val d = scanner.findFirst(deviceAddress, if (deviceAddress == null) 12000 else 6000)
                if (d != null && deviceAddress == null) {
                    deviceAddress = d.address
                    prefs.lastDevice = d.address; prefs.lastDeviceName = d.name
                }
                if (deviceAddress == null) {
                    conn.update { it.copy(state = LinkState.RECONNECTING, detail = "OBD adaptörü bulunamadı, yeniden aranıyor") }
                    delay(2000); continue
                }
            }
            val addr = deviceAddress ?: return
            val e = try {
                @SuppressLint("MissingPermission")
                val dev = btm.adapter.getRemoteDevice(addr)    // tarama yok: bilinen adrese doğrudan bağlan
                Elm327(BleTransport(app, dev, ::logLine), ::logLine).also { elm = it }
            } catch (ex: Exception) { message.value = "Bluetooth hatası: ${ex.message}"; delay(3000); continue }
            val t0 = System.currentTimeMillis()
            try {
                // önbellek yalnızca ilk denemelerde: hızlı yol iki kez başarısızsa tam başlatma
                val hint = if (fails < 2) prefs.elmHint(addr) else null
                val info = withContext(NonCancellable) { e.connect(hint = hint) }
                logLine("bağlantı ${System.currentTimeMillis() - t0} ms" + if (info.fast) " (hızlı)" else "")
                if (info.ecuOk) prefs.setElmHint(addr, e.hint())
                first = false; fails = 0
                conn.update { it.copy(state = LinkState.CONNECTED, obdOk = true,
                    detail = info.version + (if (info.protocol.isNotEmpty()) " · ${info.protocol}" else "") + (if (!info.ecuOk) " · ECU yanıt vermiyor" else "")) }
                pollLoop(e)
            } catch (ex: CancellationException) { throw ex
            } catch (ex: Exception) {
                logLine("! ${ex.message}")
                fails++
            }
            runCatching { e.disconnect() }
            // Son değerler hemen silinmez (eskime ile "—" olur); sürüş kaydı GPS ile sürer, bağlantı gelince devam eder
            conn.update { it.copy(state = LinkState.RECONNECTING, obdOk = false, detail = "Bağlantı koptu, yeniden deneniyor") }
            first = false
            delay(if (fails <= 1) 500L else minOf(5000L, 1000L * fails))
        }
    }

    /** Okuma aralıkları (sn): devir/hız her turda; motor yükü vb. ~1 sn; sıcaklık/yakıt gibi yavaşlar ~5 sn. */
    private fun pollInterval(k: String): Double = when (k) {
        "rpm", "speed" -> 0.0
        "load", "map", "maf", "frp", "throttle" -> 1.0
        BATTERY_KEY -> 10.0
        else -> 5.0
    }

    private val nextDue = HashMap<String, Double>()
    private val noData = HashMap<String, Int>()
    private val disabledUntil = HashMap<String, Double>()

    /**
     * Sürekli okuma (tek iş parçacığı, sıralı komut kuyruğu): her turda devir + hız, ardından vadesi gelmiş en
     * fazla 2 yavaş değer. Tek NO DATA / zaman aşımı değeri silmez; üst üste 5 NO DATA veren PID 30 sn atlanır.
     * Yalnızca bağlantı kopması ya da adaptörün art arda yanıt vermemesi yeniden bağlanmaya yol açar.
     */
    private fun pollLoop(e: Elm327) {
        nextDue.clear(); noData.clear(); disabledUntil.clear()
        var consecutiveErr = 0
        val recording = listOf("load", "coolant", "map", "maf", "frp")
        while (e.connected && (obdJob?.isActive != false)) {
            val now0 = nowS()
            val sup = if (e.supported.isEmpty()) null else e.supported
            fun usable(k: String): Boolean {
                if ((disabledUntil[k] ?: 0.0) > now0) return false
                if (k == BATTERY_KEY) return true
                val p = BY_KEY[k] ?: return false
                return sup == null || p.pid in sup
            }
            val plan = ArrayList<String>()
            if (usable("rpm")) plan.add("rpm")
            if (usable("speed")) plan.add("speed")
            val want = wanted.value
            val others = (recording + want).distinct().filter { it != "rpm" && it != "speed" && usable(it) &&
                (it != BATTERY_KEY || it in want) }
            plan += others.filter { (nextDue[it] ?: 0.0) <= now0 }.sortedBy { nextDue[it] ?: 0.0 }.take(2)
            for (k in plan) {
                val ta = nowS()
                var v: Double? = null
                try {
                    v = if (k == BATTERY_KEY) e.voltage() else e.queryPid(BY_KEY.getValue(k))
                    consecutiveErr = 0; noData[k] = 0
                } catch (ex: LinkLost) { throw ex
                } catch (ex: NoData) {
                    val n = (noData[k] ?: 0) + 1; noData[k] = n
                    if (n >= 5) { disabledUntil[k] = nowS() + 30.0; noData[k] = 0; logLine("! $k yanıt vermiyor; 30 sn atlanıyor") }
                } catch (ex: NegativeResponse) {
                    disabledUntil[k] = nowS() + 300.0
                } catch (ex: ElmError) {
                    // zaman aşımı (yeniden denemeden sonra) ya da BUS BUSY/STOPPED gibi geçici hata
                    consecutiveErr++
                    if (consecutiveErr >= 6) throw ElmError("Adaptör art arda yanıt vermiyor: ${ex.message}")
                }
                val tb = nowS()
                nextDue[k] = tb + pollInterval(k)
                if (v != null) {
                    val tm = (ta + tb) / 2            // ölçüm anı: isteğin ortası (vites hizalaması için)
                    synchronized(obdVals) { obdVals[k] = v; obdTs[k] = tm }
                    if (k == "rpm") gearEst.pushRpm(tm, v)
                    if (k == "speed") { obdSpeedTs = tm; gearEst.pushSpeed(tm, v) }
                }
            }
            publishValues()
            if (plan.isEmpty()) Thread.sleep(100)
        }
        throw ElmError("Bağlantı kesildi")
    }

    private fun nowS() = System.currentTimeMillis() / 1000.0

    /** Son İYİ değer; [maxAge] saniyeden eskiyse null. */
    private fun fresh(k: String, now: Double, maxAge: Double = 4.0): Double? = synchronized(obdVals) {
        val ts = obdTs[k] ?: return null
        if (now - ts > maxAge) null else obdVals[k]
    }

    /** Değerler bu kadar eskiyince "—" olur (yavaş PID'ler için daha uzun). */
    private fun staleAfter(k: String) = if (pollInterval(k) >= 5.0) 15.0 else 5.0

    private var lastPublish = 0L
    private fun publishValues() {
        val nowMs = System.currentTimeMillis()
        if (nowMs - lastPublish < 150) return
        lastPublish = nowMs
        val now = nowMs / 1000.0
        val m = HashMap<String, Double?>()
        val st = HashSet<String>()
        synchronized(obdVals) {
            for ((k, ts) in obdTs) {
                val age = now - ts
                m[k] = if (age > staleAfter(k)) null else obdVals[k]
                if (age > 2.5 + pollInterval(k)) st.add(k)
            }
        }
        values.update { old -> old.filterKeys { it in PHONE_ITEMS.map { p -> p.key } } + m }
        if (stale.value != st) stale.value = st
    }

    // ------------------------------------------------------------------ DTC
    suspend fun readDtcs(): Map<Int, List<String>> = withContext(Dispatchers.IO) {
        val e = elm ?: throw ElmError("OBD bağlı değil")
        mapOf(0x03 to e.readDtcs(0x03), 0x07 to e.readDtcs(0x07), 0x0A to e.readDtcs(0x0A))
    }

    suspend fun clearDtcs(): Boolean = withContext(Dispatchers.IO) {
        val e = elm ?: throw ElmError("OBD bağlı değil")
        e.clearDtcs()
    }

    fun obdAvailable() = elm?.connected == true && (mode == Mode.OBD || mode == Mode.DEMO)

    // ------------------------------------------------------------------ örnekleme (2 Hz)
    private suspend fun tickLoop() {
        var demoT0 = System.currentTimeMillis() / 1000.0
        val cyc = DriveCycle()
        while (currentCoroutineContext().isActive) {
            delay(500)
            val now = System.currentTimeMillis() / 1000.0
            try { tick(now, if (mode == Mode.DEMO) now - demoT0 else 0.0, cyc) } catch (e: Exception) { logLine("tick: $e") }
        }
    }

    private fun tick(now: Double, demoT: Double, cyc: DriveCycle) {
        val dt = if (lastTickT == 0.0) 0.5 else (now - lastTickT).coerceIn(0.0, 3.0)
        lastTickT = now
        val s = Sample(now)
        var gpsOk = false
        var hasAccel = false
        var hasBaro = false
        var obdOk = false

        if (mode == Mode.DEMO) {
            val p = cyc.at(demoT)
            s.rpm = fresh("rpm", now) ?: p.rpm; s.speed = fresh("speed", now) ?: p.speed
            s.load = fresh("load", now); s.coolant = fresh("coolant", now); s.map = fresh("map", now)
            s.maf = fresh("maf", now); s.frp = fresh("frp", now)
            demo.step(demoT, s.speed ?: 0.0)
            s.lat = demo.lat; s.lon = demo.lon; s.gpsSpeed = s.speed; s.bearing = demo.bearing; s.alt = demo.alt
            s.acc = 4.0; s.gLong = demo.gLong; s.gLat = demo.gLat; s.gVert = demo.gVert
            gpsOk = true; obdOk = true; hasAccel = true
        } else {
            val fix = lastFix
            gpsOk = fix != null && now - fix.t < 4.0
            s.rpm = fresh("rpm", now); s.load = fresh("load", now); s.coolant = fresh("coolant", now)
            s.map = fresh("map", now); s.maf = fresh("maf", now); s.frp = fresh("frp", now)
            val obdSpeed = fresh("speed", now, 2.5)
            obdOk = obdSpeed != null || s.rpm != null
            if (gpsOk && fix != null) {
                s.lat = fix.lat; s.lon = fix.lon; s.gpsSpeed = fix.speedKmh?.let { if (it < 1.0) 0.0 else it }
                s.bearing = fix.bearing; s.acc = fix.accuracy
            }
            s.speed = obdSpeed ?: s.gpsSpeed
            hub?.let { h ->
                hasAccel = h.hasAccel; hasBaro = h.hasBaro
                synchronized(h.lock) {
                    fuser.alt?.let { s.alt = it }
                    s.baroAlt = fuser.baroAlt
                    // yanal: aralık medyanı (çukur darbesi sızıntısına dayanıklı); dikey: aralıktaki en büyük darbe
                    val tk = frame.takeTick()
                    s.gLong = tk.long; s.gLat = tk.lat; s.gVert = tk.vert
                }
            }
            if (s.gLat == null && gpsOk && fix != null) {
                // kalibrasyon yokken yanal ivme için GPS yön değişiminden tahmin
                val pf = prevFix
                if (pf != null && fix !== pf && fix.t > pf.t && fix.bearing != null && pf.bearing != null && fix.speedKmh != null) {
                    val rate = (((fix.bearing - pf.bearing + 540) % 360) - 180) / (fix.t - pf.t)
                    lastBearingRate = rate
                    s.gLat = lateralFromBearing(fix.speedKmh / 3.6, rate)
                }
                prevFix = fix
            }
            if (!gpsOk) { s.alt = null }
        }

        // vites tahmini: okuma döngüsünde zamanca hizalı devir/hız çiftleriyle beslenir (GPS hızı kullanılmaz)
        val gearLabel: String
        if (mode == Mode.PHONE) { s.gear = null; gearLabel = "—" }
        else { s.gear = gearEst.gearAt(now); gearLabel = gearEst.label(now) }

        // canlı eğim ve mesafe
        val v = s.speed ?: 0.0
        if (recorder.active || mode != Mode.NONE) tripDistM += v / 3.6 * dt
        var grade: Double? = null
        s.alt?.let { a ->
            altBuf.addLast(tripDistM to a)
            while (altBuf.size > 2 && tripDistM - altBuf.first().first > 150) altBuf.removeFirst()
            val ref = altBuf.firstOrNull { tripDistM - it.first >= 50 }
            if (ref != null) {
                val last = altBuf.last { tripDistM - it.first >= 50 }
                val dd = tripDistM - last.first
                if (dd >= 50) grade = ((a - last.second) / dd * 100).coerceIn(-30.0, 30.0)
            }
        }

        // kayıt
        val wasActive = recorder.active
        val hasData = s.speed != null || s.rpm != null
        if (hasData) {
            val ev = recorder.feed(s)
            if (ev == "started") { tripStartMono = now; rebuildTripState(recorder.samples) }
        } else if (recorder.stalled(now)) recorder.pause(now)
        if (!wasActive && recorder.active) { /* otomatik başladı */ }
        if (recorder.active) s.alt?.let { elevTracker.update(it) }

        // paylaşılan değerler
        val phone = HashMap<String, Double?>()
        phone["gps_speed"] = s.gpsSpeed; phone["alt"] = s.alt; phone["grade"] = grade
        phone["g_long"] = s.gLong; phone["g_lat"] = s.gLat; phone["g_vert"] = s.gVert
        phone["asc"] = if (recorder.active) elevTracker.ascent else null
        phone["desc"] = if (recorder.active) elevTracker.descent else null
        publishValues()
        values.update { it + phone }

        live.value = Live(s.speed, s.rpm, s.gear, gearLabel, s.load, s.coolant, s.alt, grade, s.gLong, s.gLat,
            frame.calibrated || mode == Mode.DEMO, s.acc, hasBaro, hasAccel)
        conn.update { c -> if (c.gpsOk != gpsOk) c.copy(gpsOk = gpsOk) else c }

        // gelişmiş skor (15 sn'de bir) ve durum
        if (recorder.active && now - lastScoreT > 15) {
            lastScoreT = now
            val snap = ArrayList(recorder.samples)
            scope.launch(Dispatchers.Default) { lastScore = runCatching { analyze(snap.map { it.copy() }).total }.getOrNull() }
        }
        val dur = if (recorder.samples.size >= 2) recorder.samples.last().t - recorder.samples.first().t else 0.0
        trip.value = TripUi(recorder.active, recorder.paused, tripDistM / 1000, dur, elevTracker.ascent, elevTracker.descent,
            lastScore, recorder.samples.size)
        if (gearEst.dirty && now.toLong() % 20 == 0L) { savePrefsGear(); gearEst.dirty = false }
    }

    private fun rebuildTripState(samples: List<Sample>) {
        elevTracker = ElevationTracker()
        samples.forEach { it.alt?.let { a -> elevTracker.update(a) } }
        tripDistM = distanceKm(samples) * 1000
        altBuf.clear(); lastScore = null
    }

    // ------------------------------------------------------------------ sürüş kontrolü
    fun startTrip() {
        if (recorder.active) return
        elevTracker = ElevationTracker(); tripDistM = 0.0; altBuf.clear(); lastScore = null
        recorder.start(System.currentTimeMillis() / 1000.0, withPrebuffer = false)
    }

    /** "Sürüşü bitir": kaydı kaydeder. */
    fun finishTrip() {
        scope.launch(Dispatchers.IO) {
            val sum = recorder.stop()
            savePrefsGear()
            elevTracker = ElevationTracker(); tripDistM = 0.0; altBuf.clear(); lastScore = null
            trip.value = TripUi()
            if (sum != null) finishedTripId.value = sum.getString("id")
            else message.value = "Sürüş çok kısa olduğu için kaydedilmedi"
        }
    }

    fun resumeUnfinished() {
        unfinished.value?.let { recorder.resumeUnfinished(it); rebuildTripState(recorder.samples) }
        unfinished.value = null
        message.value = "Yarım kalan sürüş açıldı; veri gelince devam eder"
    }

    fun finishUnfinished() {
        unfinished.value?.let { recorder.resumeUnfinished(it) }
        unfinished.value = null
        finishTrip()
    }

    fun discardUnfinished() { recorder.discardUnfinished(); unfinished.value = null }

    fun resetGear() { gearEst.reset(); savePrefsGear() }

    /**
     * Ayar "Vites sayısı": değişirse öğrenme sıfırlanır. Tahminci nesnesi aynı kalır (kaydedici de aynı nesneyi
     * kullanır); [GearEstimator.setGearCount] okuma döngüsüyle aynı kilitte çalıştığı için kayıt sırasında da güvenli.
     */
    fun setGearCount(n: Int) {
        val k = clampGearCount(n)
        if (gearEst.setGearCount(k)) { savePrefsGear(); gearEst.dirty = false }
        prefs.setGearCount(k)                         // en son: arayüz yeniden çizilince yeni oranları görür
    }
    fun gearRatios(): DoubleArray = gearEst.ratios
    fun gearCounts(): IntArray = gearEst.counts
    fun gearIdleRpm(): Double = gearEst.idleRpm
    fun gearStateJson(): String = gearEst.toJson().toString(1)

}
