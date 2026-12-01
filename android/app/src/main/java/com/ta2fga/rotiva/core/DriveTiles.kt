package com.ta2fga.rotiva.core

/**
 * Sürüş ekranındaki kutucuklar: kullanıcı seçer ve sıralar (Panom'daki gibi). Seçim, sıralı anahtar listesi olarak
 * saklanır (virgülle ayrılmış). Sürüşe özgü değerler ("Sürüş" kategorisi) canlı durumdan hesaplanır; diğerleri
 * Panom kataloğundaki (standart PID'ler, akü, telefon sensörleri) değerlerdir.
 */
const val DRIVE_CATEGORY = "Sürüş"

/** Hız kutusu (varsayılan boyu Büyük: tam genişlik). */
const val DRIVE_SPEED = "drv_speed"
/** Vites: sayı değil etiket (1..n, N, —). */
const val DRIVE_GEAR = "drv_gear"

/** Sürüşe özgü değerler. Eşikler eski sabit sürüş ekranındaki renklendirmeyle aynıdır. */
val DRIVE_ITEMS: List<Item> = listOf(
    Item(DRIVE_SPEED, "Hız", "km/s", DRIVE_CATEGORY, 0.0, 200.0, decimals = 0),
    Item("drv_rpm", "Devir", "d/dk", DRIVE_CATEGORY, 0.0, 5000.0, critHi = 3500.0, decimals = 0),
    Item(DRIVE_GEAR, "Vites", "", DRIVE_CATEGORY, 0.0, 7.0, decimals = 0),
    Item("drv_alt", "Yükseklik", "m", DRIVE_CATEGORY, 0.0, 3000.0, decimals = 0),
    Item("drv_grade", "Eğim", "%", DRIVE_CATEGORY, -15.0, 15.0, decimals = 1),
    Item("drv_glong", "Boyuna", "g", DRIVE_CATEGORY, -1.0, 1.0, decimals = 2),
    Item("drv_glat", "Yanal", "g", DRIVE_CATEGORY, -1.0, 1.0, critHi = 0.35, critLo = -0.35, decimals = 2),
    Item("trip_dist", "Sürüş Mesafesi", "km", DRIVE_CATEGORY, 0.0, 2000.0, decimals = 1),
    Item("trip_time", "Sürüş Süresi", "dk", DRIVE_CATEGORY, 0.0, 1440.0, decimals = 0),
    Item("trip_score", "Sürüş Puanı", "", DRIVE_CATEGORY, 0.0, 100.0, warnLo = 79.0, critLo = 59.0, decimals = 0),
)

/** Varsayılan = önceki sabit sürüş ekranı (hız, devir, vites, yükseklik, eğim, boyuna, yanal). */
val DEFAULT_DRIVE_TILES: List<String> =
    listOf(DRIVE_SPEED, "drv_rpm", DRIVE_GEAR, "drv_alt", "drv_grade", "drv_glong", "drv_glat")

/**
 * Kutu boyu (6 birimlik ızgarada genişlik): Büyük = tam genişlik (hız kutusu gibi), Orta = yarım, Küçük = üçte bir.
 * [code] kayıtta kullanılır ("drv_rpm:S"); [label] arayüzde.
 */
enum class TileSize(val units: Int, val code: Char, val label: String) {
    L(6, 'L', "Büyük"), M(3, 'M', "Orta"), S(2, 'S', "Küçük");

    /** Düzenlemedeki boyut düğmesi: Büyük → Orta → Küçük → Büyük. */
    fun next(): TileSize = when (this) { L -> M; M -> S; S -> L }

    companion object {
        fun ofCode(c: String): TileSize? = entries.firstOrNull { it.code.toString().equals(c.trim(), ignoreCase = true) }
    }
}

/** Izgara genişliği (birim): Büyük 6, Orta 3, Küçük 2. */
const val GRID_UNITS = 6

/** Varsayılan boy = önceki görünüm: hız Büyük (tam genişlik), diğerleri Orta (iki sütun). */
fun defaultTileSize(key: String): TileSize = if (key == DRIVE_SPEED) TileSize.L else TileSize.M

/** [key]'in boyu: kullanıcı seçtiyse o, yoksa varsayılan. */
fun tileSize(key: String, sizes: Map<String, TileSize>): TileSize = sizes[key] ?: defaultTileSize(key)

/** Boy seçimini günceller; varsayılana eşitse kayıttan düşer (kayıt metni gereksiz yere değişmesin). */
fun setTileSize(sizes: Map<String, TileSize>, key: String, size: TileSize): Map<String, TileSize> =
    if (size == defaultTileSize(key)) sizes - key else sizes + (key to size)

/** Yalnızca [tiles] içindeki ve varsayılandan farklı boyları tutar (kaldırılan kutunun boyu unutulur). */
fun pruneTileSizes(tiles: List<String>, sizes: Map<String, TileSize>): Map<String, TileSize> =
    sizes.filter { (k, v) -> k in tiles && v != defaultTileSize(k) }

/**
 * Seçimi saklama biçimine çevirir: "drv_speed,drv_rpm:S". Boy yalnızca varsayılandan farklıysa yazılır; böylece boy
 * seçmemiş kullanıcının kaydı eski biçimle birebir aynıdır.
 */
fun encodeTiles(tiles: List<String>, sizes: Map<String, TileSize> = emptyMap()): String =
    tiles.joinToString(",") { k -> sizes[k]?.takeIf { it != defaultTileSize(k) }?.let { "$k:${it.code}" } ?: k }

private fun splitEntry(e: String): Pair<String, String?> {
    val i = e.indexOf(':')
    return if (i < 0) e.trim() to null else e.substring(0, i).trim() to e.substring(i + 1).trim()
}

/**
 * Saklanan seçimi çözer. [raw] null ise (hiç kaydedilmemiş) varsayılan döner; boş metin = bilerek boşaltılmış liste.
 * Boşluklar/tekrarlar ayıklanır; [known] verilirse bilinmeyen (ör. eski sürümden kalan) anahtarlar atılır.
 * Boy eki (":L/:M/:S") yok sayılır; bkz. [decodeTileSizes].
 */
fun decodeTiles(raw: String?, known: Set<String>? = null, default: List<String> = DEFAULT_DRIVE_TILES): List<String> {
    if (raw == null) return default
    return raw.split(",").map { splitEntry(it).first }.filter { it.isNotEmpty() && (known == null || it in known) }.distinct()
}

/**
 * Saklanan seçimdeki boyları çözer (yalnızca varsayılandan farklı olanlar). Eki olmayan (eski biçim) ya da bozuk ekli
 * kutu varsayılan boyda kalır; aynı anahtar birden çok kez geçerse ilki geçerlidir (bkz. [decodeTiles]).
 */
fun decodeTileSizes(raw: String?, known: Set<String>? = null): Map<String, TileSize> {
    if (raw == null) return emptyMap()
    val out = LinkedHashMap<String, TileSize>()
    val seen = HashSet<String>()
    for (e in raw.split(",")) {
        val (k, c) = splitEntry(e)
        if (k.isEmpty() || (known != null && k !in known) || !seen.add(k)) continue
        val sz = c?.let { TileSize.ofCode(it) } ?: continue
        if (sz != defaultTileSize(k)) out[k] = sz
    }
    return out
}

/**
 * Düzenleme işlemini ([toggleTile]/[moveTile]/[removeTile]) yalnızca [known] anahtarlar üzerinde uygular: kayıtta kalmış
 * bilinmeyen/bozuk anahtarlar temizlenir; böylece görünür bir kutu görünmeyen bir anahtarla yer değiştirmez.
 */
fun editTiles(tiles: List<String>, known: Set<String>, op: (List<String>) -> List<String>): List<String> =
    op(tiles.filter { it in known }.distinct())

/** Seçiliyse çıkarır, değilse sona ekler. */
fun toggleTile(tiles: List<String>, key: String): List<String> = if (key in tiles) tiles - key else tiles + key

fun removeTile(tiles: List<String>, key: String): List<String> = tiles.filter { it != key }

/** [key]'i [delta] kadar kaydırır (-1: öne, +1: arkaya); sınırda ya da yoksa liste aynen döner. */
fun moveTile(tiles: List<String>, key: String, delta: Int): List<String> {
    val i = tiles.indexOf(key)
    if (i < 0) return tiles
    val j = (i + delta).coerceIn(0, tiles.size - 1)
    if (j == i) return tiles
    val out = tiles.toMutableList()
    out.removeAt(i)
    out.add(j, key)
    return out
}

/** Sürüş ekranı kataloğu: önce sürüşe özgü değerler, sonra Panom kataloğu (anahtar çakışırsa ilk kazanır). */
fun driveCatalog(panom: List<Item>): List<Item> = (DRIVE_ITEMS + panom).distinctBy { it.key }

/**
 * Kutuları sırayla satırlara yerleştirir (açgözlü): sığdığı sürece aynı satıra, sığmazsa yeni satıra. [units] her
 * kutunun genişliği (birim), [capacity] satır genişliği. Dönen satırlar kutu indeksleridir. Eksik satırdaki kutular
 * genişliklerine oranla esnetilir ([rowFractions]), böylece boşluk kalmaz.
 */
fun packTileRows(units: List<Int>, capacity: Int = GRID_UNITS): List<List<Int>> {
    val rows = mutableListOf<MutableList<Int>>()
    var used = 0
    units.forEachIndexed { i, u0 ->
        val u = u0.coerceIn(1, capacity)
        if (rows.isEmpty() || used + u > capacity) { rows += mutableListOf(i); used = u } else { rows.last() += i; used += u }
    }
    return rows
}

/**
 * [packTileRows] ile aynı satır sayısını veren en dar satır genişliğiyle dizer: kutular satırlara dengeli dağılır
 * (ör. yatayda 6 orta kutu 4+2 değil 3+3). Tam ekranda kullanılır; sıra korunur.
 */
fun packTileRowsBalanced(units: List<Int>, capacity: Int): List<List<Int>> {
    if (units.isEmpty()) return emptyList()
    val target = packTileRows(units, capacity).size
    val lo = units.maxOf { it.coerceIn(1, capacity) }
    for (c in lo until capacity) packTileRows(units, c).let { if (it.size == target) return it }
    return packTileRows(units, capacity)
}

/** Satırdaki kutuların genişlik payı (toplam 1): birimlerine oranla, eksik satır esnetilerek doldurulur. */
fun rowFractions(units: List<Int>): List<Float> {
    val sum = units.sumOf { it.coerceAtLeast(1) }.toFloat()
    return units.map { it.coerceAtLeast(1) / sum }
}

/** Tam ekranda satırın yükseklik ağırlığı: Büyük kutu içeren satır 2, diğerleri 1. */
fun rowWeight(sizes: List<TileSize>): Float = if (TileSize.L in sizes) 2f else 1f

/**
 * Tam ekran düzeni (indeksler kutu listesine göre). [side]: yatayda sol yarıda alt alta dizilen Büyük kutular (yoksa
 * boş); [rows]: kalan alanı dolduran satırlar; [corner]: köşe düğmelerinin (kayıt göstergesi + çıkış) sağ üst
 * köşesine bindiği kutu (null → kutu yok). Köşedeki kutunun başlığı düğmelere yer bırakır.
 */
data class FullscreenPlan(val side: List<Int>, val rows: List<List<Int>>, val corner: Int?)

/**
 * Boylara göre tam ekran düzeni.
 * - Dikey: tüm kutular kullanıcı sırasıyla 6 birimlik satırlara (Büyük tam genişlik); satır yükseklikleri [rowWeight].
 * - Yatay, Büyük ve diğer kutular birlikte: Büyükler sol yarıda alt alta (eski hız düzeni), diğerleri sağ yarıda
 *   6 birimlik satırlarda.
 * - Yatay, yalnızca Büyük ya da hiç Büyük yok: ekran geniş olduğundan 12 birimlik satırlar (yan yana daha çok kutu).
 * Satırlar dengelenir ([packTileRowsBalanced]). Köşe: yatayda soldaki ilk Büyük kutu, yoksa ilk satırın son kutusu
 * (ekranın sağ üst köşesi; ilk satır Büyük ise o kutu).
 */
fun fullscreenPlan(sizes: List<TileSize>, landscape: Boolean): FullscreenPlan {
    if (sizes.isEmpty()) return FullscreenPlan(emptyList(), emptyList(), null)
    val bigs = sizes.indices.filter { sizes[it] == TileSize.L }
    val rest = sizes.indices.filter { sizes[it] != TileSize.L }
    if (landscape && bigs.isNotEmpty() && rest.isNotEmpty()) {
        val rows = packTileRowsBalanced(rest.map { sizes[it].units }, GRID_UNITS).map { r -> r.map { rest[it] } }
        return FullscreenPlan(bigs, rows, bigs.first())
    }
    val rows = packTileRowsBalanced(sizes.map { it.units }, if (landscape) 2 * GRID_UNITS else GRID_UNITS)
    return FullscreenPlan(emptyList(), rows, rows.first().last())
}

/**
 * Normal sürüş ekranında değer yazısının hedef boyu (sp): Büyük 120; Orta, Büyük olmayan kutu sayısı ([others])
 * azaldıkça büyür (eski ekranla aynı: ≤2 → 56, ≤4 → 48, ≤6 → 40, fazlası 34); Küçük, Ortanın ~%75'i.
 * Arayüz ayrıca kutu genişliğine sığdırır ([fitWidth]).
 */
fun driveValueSize(size: TileSize, others: Int): Float {
    val m = when { others <= 2 -> 56f; others <= 4 -> 48f; others <= 6 -> 40f; else -> 34f }
    return when (size) { TileSize.L -> 120f; TileSize.M -> m; TileSize.S -> kotlin.math.round(m * 0.75f) }
}

/** [target] yazı boyunu (dp), [chars] karakterlik metnin [widthDp] genişliğe sığacağı boya indirir (rakam ≈ 0,6 × boy). */
fun fitWidth(target: Float, widthDp: Float, chars: Float, min: Float = 14f): Float {
    if (widthDp <= 0f) return min
    return minOf(target, widthDp / (chars.coerceAtLeast(1f) * 0.6f)).coerceAtLeast(min)
}

/** Normal sürüş kutusundaki yazı boyları (sp): değer ve birim. */
data class DriveTileText(val valueSp: Float, val unitSp: Float)

/**
 * Normal sürüş ekranı kutusunda değer ve birim yazı boyları. [innerDp] kutunun iç genişliği; [refChars] değerin olası
 * en uzun hâlinin karakter sayısı; [unitChars] birim metninin uzunluğu (birim tek satırda, değerin sağında: ~0,6 × yazı
 * boyu/karakter, 6 dp ara + 2 dp pay; Büyük kutuda 24 sp, diğerlerinde 16 sp, dar kutuda değere yer kalmıyorsa 12 sp).
 * [fontScale] sistem yazı ölçeği: sp yazılar bu kadar büyür; sığdırma dp ile yapılıp sp'ye çevrilir (aksi hâlde büyük
 * yazı ayarında taşıyor, birim iki satıra kırılıyordu).
 */
fun driveTileText(size: TileSize, others: Int, innerDp: Float, refChars: Int, unitChars: Int, fontScale: Float = 1f): DriveTileText {
    val fs = fontScale.coerceAtLeast(0.5f)
    val target = driveValueSize(size, others)
    fun fit(unitSp: Float, min: Float): Float {
        val unitDp = if (unitChars <= 0) 0f else 8f + unitChars * unitSp * fs * 0.6f   // 6 dp ara + pay; "m" geniş harf
        return fitWidth(target * fs, innerDp - unitDp, refChars.toFloat(), min) / fs
    }
    if (target >= 80f) fit(24f, 14f).let { if (it >= 80f || unitChars <= 0) return DriveTileText(it, 24f) }
    val v = fit(16f, 14f)
    if (unitChars <= 0 || v * fs >= 20f) return DriveTileText(v, 16f)
    return DriveTileText(fit(12f, 12f), 12f)                            // dar kutu: küçük birim, değere yer
}

/**
 * Düzenleme düğmelerinin boyu (dp): 4'ü tek satıra sığıyorsa 48/40, yoksa iki satırda ikişer; dar kutuda (ör. 320 dp
 * telefonda Küçük) iki düğme yan yana sığacak kadar küçülür, birbirinin üstüne binmez.
 */
fun driveEditButtonDp(innerDp: Float): Float = when {
    innerDp >= 4 * 48f -> 48f
    innerDp >= 4 * 40f -> 40f
    else -> minOf(36f, innerDp / 2f).coerceAtLeast(0f)
}

/**
 * Tam ekran kutusunda değer yazısının boyu (dp): kutunun yüksekliğine ve [chars] karakterlik metnin genişliğe
 * sığmasına göre; [min]..[max] aralığına sıkıştırılır. Rakam genişliği ≈ 0,62 × yazı boyu varsayılır.
 */
fun fitValueSize(widthDp: Float, heightDp: Float, chars: Float, min: Float = 18f, max: Float = 200f): Float {
    if (widthDp <= 0f || heightDp <= 0f) return min
    val byHeight = heightDp * 0.8f
    val byWidth = widthDp / (chars.coerceAtLeast(1f) * 0.62f)
    return minOf(byHeight, byWidth).coerceIn(min, max)
}

/**
 * Tam ekran kutusunda değer + birim satırının sığacağı değer yazı boyu (dp). Birim değerin %30'u boyundadır ama en az
 * 12 dp ([fitValueSize]'ın yaklaşık hesabı bunu bilmez: dar, ör. Küçük kutuda birim kesiliyordu: "km/s" → "km/").
 * Genişlik ≈ değer 0,62 × boy/karakter + 6 dp ara + birim 0,55 × birim boyu/karakter; yükseklik 0,8 × kutu.
 * Alt sınır [min] (birim yine de sığmazsa en fazla birim kırpılır), üst sınır [max].
 */
fun fullscreenValueSize(widthDp: Float, heightDp: Float, valueChars: Int, unitChars: Int, min: Float = 14f, max: Float = 200f): Float {
    if (widthDp <= 0f || heightDp <= 0f) return min
    val n = valueChars.coerceAtLeast(1) * 0.62f
    val byWidth = if (unitChars <= 0) widthDp / n else {
        val u = unitChars * 0.55f
        val big = (widthDp - 6f) / (n + 0.3f * u)                        // birim = 0,3 × boy (boy ≥ 40 iken)
        if (big >= 40f) big else (widthDp - 6f - 12f * u) / n            // birim en az 12 dp
    }
    return minOf(heightDp * 0.8f, byWidth).coerceIn(min, max)
}

/**
 * Köşe düğmeleri (kayıt göstergesi + çıkış) bu genişlikten dar bir kutudaysa kayıt göstergesi yalnızca nokta olur:
 * aksi hâlde düğmeler kutudan geniş olup çıkış düğmesi kutunun/ekranın dışına itiliyordu (ör. 320 dp telefonda
 * Küçük köşe kutusu).
 */
const val CORNER_COMPACT_BELOW_DP = 170f

/** Kayıt süresi: "m:ss" ya da bir saati aşınca "s:mm:ss". */
fun fmtElapsed(seconds: Double): String {
    val t = seconds.toLong().coerceAtLeast(0)
    val h = t / 3600; val m = (t % 3600) / 60; val s = t % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
