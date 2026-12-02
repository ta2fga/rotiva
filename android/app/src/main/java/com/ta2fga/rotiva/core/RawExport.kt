package com.ta2fga.rotiva.core

import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Ham sürüş verisini analiz için paylaşma (CSV + JSON özeti + README.txt, tek ZIP). Android'e bağlı değildir;
 * cihaz/uygulama bilgileri [RawMeta] ile dışarıdan verilir (birim testleri için).
 */
data class RawMeta(
    val appVersion: String,
    val gearCount: Int,
    val ratios: List<Double>,
    val gearCounts: List<Int>,
    val idleRpm: Double?,
    val manufacturer: String,
    val model: String,
    val androidRelease: String,
    val sdkInt: Int,
    val createdTs: Double,
)

/** Ham veri bulunamadı / okunamadı (CSV yok, boş ya da başlığı bozuk). */
class RawDataMissing(msg: String) : IOException(msg)

/** Paylaşım hatası için kullanıcı bildirimi: CSV yoksa "bulunamadı", diğer hatalar (disk, izin, seçici) ayrı. */
fun rawShareErrorText(e: Throwable): String =
    if (e is RawDataMissing) "Ham veri bulunamadı" else "Ham veri paylaşılamadı"

/** Sürüş kimliğini dosya adında güvenli hâle getirir (yalnızca harf, rakam, _ ve -). */
fun safeTripId(id: String): String = id.replace(Regex("[^A-Za-z0-9_-]"), "_").ifEmpty { "surus" }

fun rawZipName(id: String) = "rotiva-${safeTripId(id)}.zip"

fun rawShareSubject(startTs: Double?): String =
    if (startTs == null || startTs <= 0.0 || startTs.isNaN()) "Rotiva sürüş verisi" else "Rotiva sürüş verisi " + fmtDate(startTs)

/** Sürüş kimliğinden (yyyyMMdd_HHmmss) başlangıç zamanı (sn); çözülemezse null. */
fun tripIdToTs(id: String): Double? = runCatching {
    SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).apply { isLenient = false }.parse(id)!!.time / 1000.0
}.getOrNull()

/** CSV'nin kullanılabilir olduğunu doğrular: dosya var, boş değil, ilk satır "t" sütunlu bir başlık. */
fun checkRawCsv(csv: File) {
    if (!csv.isFile || csv.length() == 0L) throw RawDataMissing("CSV yok: ${csv.name}")
    val head = csv.bufferedReader().use { it.readLine() }?.trim().orEmpty()
    if ("t" !in head.split(",")) throw RawDataMissing("CSV başlığı bozuk: ${csv.name}")
}

fun rawReadmeText(meta: RawMeta, id: String, csvName: String, jsonName: String?): String = buildString {
    fun f(d: Double, n: Int) = "%.${n}f".format(Locale.US, d)
    appendLine("Rotiva - ham sürüş verisi")
    appendLine("=========================")
    appendLine("Sürüş: $id")
    tripIdToTs(id)?.let { appendLine("Başlangıç: ${fmtDate(it)}") }
    appendLine("Oluşturma: ${fmtDate(meta.createdTs)}")
    appendLine()
    appendLine("Uygulama sürümü: ${meta.appVersion}")
    appendLine("Cihaz: ${meta.manufacturer} ${meta.model}".trimEnd())
    appendLine("Android: ${meta.androidRelease} (API ${meta.sdkInt})")
    appendLine()
    appendLine("Vites sayısı (ayar): ${meta.gearCount}")
    appendLine("Öğrenilmiş oranlar (km/s / 1000 d/dk): " + meta.ratios.joinToString(" ") { f(it, 2) })
    appendLine("Öğrenme sayacı: " + meta.gearCounts.joinToString(" / "))
    meta.idleRpm?.let { appendLine("Rölanti (öğrenilen): ${f(it, 0)} d/dk") }
    appendLine()
    appendLine("Dosyalar:")
    appendLine("  $csvName  - örnek başına ham kayıt (virgülle ayrılmış, ondalık nokta)")
    if (jsonName != null) appendLine("  $jsonName - sürüş özeti (puan, olaylar, metrikler)")
    appendLine("  README.txt - bu dosya")
    appendLine()
    appendLine("CSV sütunları: t = unix zamanı (sn); rpm; speed (km/s; OBD varsa OBD, yoksa GPS); load (%); coolant (°C);")
    appendLine("  map (kPa); maf (g/s); frp (bar); gear (tahmin); lat/lon (GPS); gpsSpeed (km/s); bearing (°); alt (GPS, m);")
    appendLine("  acc (GPS doğruluğu, m); baroAlt (m); gLong/gLat/gVert (g; araç eksenleri, gLong + = hızlanma).")
    appendLine("Boş hücre = o anda değer yok. Eski kayıtlarda bazı sütunlar olmayabilir.")
    appendLine()
    appendLine("Not: CSV konum (GPS) bilgisi içerir.")
}

/**
 * [out] dosyasına ZIP yazar: `<id>.csv`, varsa `<id>.json`, `README.txt` ve isteğe bağlı ek metin dosyaları.
 * Önce geçici dosyaya yazılıp sonra yerine taşınır (yarım ZIP paylaşılmaz). CSV kullanılamazsa [RawDataMissing].
 */
fun writeRawZip(out: File, id: String, csv: File, json: File?, readme: String, extra: Map<String, String> = emptyMap()): File {
    checkRawCsv(csv)
    val sid = safeTripId(id)
    out.parentFile?.mkdirs()
    val tmp = File(out.parentFile, out.name + ".part")
    try {
        ZipOutputStream(tmp.outputStream().buffered()).use { z ->
            fun put(name: String, src: File) {
                z.putNextEntry(ZipEntry(name).apply { time = src.lastModified() })
                src.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
            fun putText(name: String, text: String) {
                z.putNextEntry(ZipEntry(name)); z.write(text.toByteArray(Charsets.UTF_8)); z.closeEntry()
            }
            put("$sid.csv", csv)
            if (json != null && json.isFile && json.length() > 0) put("$sid.json", json)
            putText("README.txt", readme)
            extra.forEach { (k, v) -> putText(k, v) }
        }
        if (out.exists()) out.delete()
        if (!tmp.renameTo(out)) throw IOException("ZIP taşınamadı: ${out.name}")
        return out
    } finally {
        tmp.delete()
    }
}

/** Paylaşım klasöründeki eski kopyaları siler ([keep] hariç, [maxAgeMs]'den eski olanlar). Silinen sayısı. */
fun cleanShareDir(dir: File, keep: File? = null, maxAgeMs: Long = 60 * 60 * 1000L, now: Long = System.currentTimeMillis()): Int =
    (dir.listFiles() ?: emptyArray()).count { f ->
        f.isFile && f.absolutePath != keep?.absolutePath && now - f.lastModified() > maxAgeMs && f.delete()
    }
