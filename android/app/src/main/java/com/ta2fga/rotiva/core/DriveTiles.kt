package com.ta2fga.rotiva.core

/**
 * Sürüş ekranındaki kutucuklar: kullanıcı seçer ve sıralar (Panom'daki gibi). Seçim, sıralı anahtar listesi olarak
 * saklanır (virgülle ayrılmış). Sürüşe özgü değerler ("Sürüş" kategorisi) canlı durumdan hesaplanır; diğerleri
 * Panom kataloğundaki (standart PID'ler, akü, telefon sensörleri) değerlerdir.
 */
const val DRIVE_CATEGORY = "Sürüş"

/** Sürüş ekranının büyük hız kutusu (tam genişlik). */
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

/** Seçimi saklama biçimine çevirir. */
fun encodeTiles(tiles: List<String>): String = tiles.joinToString(",")

/**
 * Saklanan seçimi çözer. [raw] null ise (hiç kaydedilmemiş) varsayılan döner; boş metin = bilerek boşaltılmış liste.
 * Boşluklar/tekrarlar ayıklanır; [known] verilirse bilinmeyen (ör. eski sürümden kalan) anahtarlar atılır.
 */
fun decodeTiles(raw: String?, known: Set<String>? = null, default: List<String> = DEFAULT_DRIVE_TILES): List<String> {
    if (raw == null) return default
    return raw.split(",").map { it.trim() }.filter { it.isNotEmpty() && (known == null || it in known) }.distinct()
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
 * Tam ekran sürüş düzeni. [heroSide]: hız kutusu yatayda solda (yoksa dikeyde üstte, tam genişlik);
 * [columns]/[rows]: diğer kutuların ızgarası ([rows] = 0 → hız dışında kutu yok).
 */
data class FullscreenLayout(val heroSide: Boolean, val columns: Int, val rows: Int)

/**
 * Tam ekranda hız dışındaki [others] kutunun kaç sütuna dizileceği. Yatayda boş alan genişlikte olduğundan daha çok
 * sütun kullanılır; hız kutusu varsa yatayda sol yarıyı kaplar ve kalan kutular sağ tarafta dizilir.
 */
fun fullscreenLayout(others: Int, hasHero: Boolean, landscape: Boolean): FullscreenLayout {
    val n = others.coerceAtLeast(0)
    val cols = when {
        n == 0 -> 1
        !landscape -> when { n <= 3 -> 1; n <= 8 -> 2; else -> 3 }
        hasHero -> when { n <= 2 -> 1; n <= 6 -> 2; else -> 3 }
        else -> when { n <= 4 -> n; n <= 8 -> (n + 1) / 2; else -> 4 }
    }
    val rows = if (n == 0) 0 else (n + cols - 1) / cols
    return FullscreenLayout(heroSide = landscape && hasHero && n > 0, columns = cols, rows = rows)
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

/** Kayıt süresi: "m:ss" ya da bir saati aşınca "s:mm:ss". */
fun fmtElapsed(seconds: Double): String {
    val t = seconds.toLong().coerceAtLeast(0)
    val h = t / 3600; val m = (t % 3600) / 60; val s = t % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/**
 * Tam ekranda köşe düğmelerinin (kayıt göstergesi + çıkış) üstüne bindiği kutu: -1 → hız kutusu, 0.. → hız dışındaki
 * kutulardan o sıradaki, null → kutu yok. Hız kutusu varsa düğmeler hep onun sağ üst köşesindedir (dikeyde üstte tam
 * genişlik, yatayda sol yarı): büyük kutuda yer boldur, küçük kutuların başlığı örtülmez. Yoksa ızgaranın ilk
 * satırının son kutusu. Bu kutunun başlığı düğmelere yer bırakır.
 */
fun fullscreenCornerIndex(others: Int, hasHero: Boolean, landscape: Boolean): Int? {
    val n = others.coerceAtLeast(0)
    if (hasHero) return -1
    if (n == 0) return null
    return minOf(fullscreenLayout(n, false, landscape).columns, n) - 1
}
