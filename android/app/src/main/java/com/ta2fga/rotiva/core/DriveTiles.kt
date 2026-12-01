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
