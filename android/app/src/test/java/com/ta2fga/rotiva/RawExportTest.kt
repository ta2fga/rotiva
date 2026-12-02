package com.ta2fga.rotiva

import com.ta2fga.rotiva.core.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipFile

class RawExportTest {
    @get:Rule val tmp = TemporaryFolder()

    private val meta = RawMeta("1.1.2 (4)", 6, listOf(7.5, 13.25, 20.0), listOf(10, 20, 30), 812.4,
        "Acme", "Phone X", "15", 35, 1_780_000_000.0)

    private fun csvFile(dir: File, id: String, body: String = FIELDS.joinToString(",") + "\n1.00,800.0,0.00\n"): File =
        File(dir, "$id.csv").apply { writeText(body) }

    @Test fun namingAndSubject() {
        assertEquals("rotiva-20261201_083015.zip", rawZipName("20261201_083015"))
        assertEquals("rotiva-a_b_c.zip", rawZipName("a/b c"))
        assertEquals("surus", safeTripId(""))
        assertEquals("Rotiva sürüş verisi", rawShareSubject(null))
        val ts = tripIdToTs("20261201_083015")!!
        assertEquals("Rotiva sürüş verisi 01.12.2026 08:30", rawShareSubject(ts))
        assertNull(tripIdToTs("unfinished"))
    }

    @Test fun readmeContainsMetadata() {
        val txt = rawReadmeText(meta, "20261201_083015", "20261201_083015.csv", "20261201_083015.json")
        assertTrue(txt.contains("Uygulama sürümü: 1.1.2 (4)"))
        assertTrue(txt.contains("Cihaz: Acme Phone X"))
        assertTrue(txt.contains("Android: 15 (API 35)"))
        assertTrue(txt.contains("Vites sayısı (ayar): 6"))
        assertTrue(txt.contains("7.50 13.25 20.00"))
        assertTrue(txt.contains("10 / 20 / 30"))
        assertTrue(txt.contains("Rölanti (öğrenilen): 812 d/dk"))
        assertTrue(txt.contains("20261201_083015.json"))
        assertTrue(txt.contains("gLong"))
        val noJson = rawReadmeText(meta.copy(idleRpm = null), "x", "x.csv", null)
        assertFalse(noJson.contains(".json -"))
        assertFalse(noJson.contains("Rölanti"))
    }

    @Test fun zipHasCsvJsonReadmeAndExtras() {
        val src = tmp.newFolder("trips")
        val id = "20261201_083015"
        val csv = csvFile(src, id)
        val json = File(src, "$id.json").apply { writeText("{\"id\":\"$id\"}") }
        val out = File(tmp.newFolder("share"), rawZipName(id))
        writeRawZip(out, id, csv, json, "README", mapOf("gear_state.json" to "{}"))
        assertTrue(out.isFile)
        assertFalse(File(out.parentFile, out.name + ".part").exists())
        ZipFile(out).use { z ->
            assertEquals(listOf("$id.csv", "$id.json", "README.txt", "gear_state.json"), z.entries().toList().map { it.name })
            fun read(n: String) = z.getInputStream(z.getEntry(n)).readBytes().toString(Charsets.UTF_8)
            assertEquals(csv.readText(), read("$id.csv"))
            assertEquals(json.readText(), read("$id.json"))
            assertEquals("README", read("README.txt"))
        }
    }

    @Test fun zipWithoutJsonStillWorks() {
        val src = tmp.newFolder("trips")
        val csv = csvFile(src, "a")
        val out = File(tmp.newFolder("share"), "o.zip")
        writeRawZip(out, "a", csv, File(src, "a.json"), "R")
        ZipFile(out).use { z -> assertEquals(listOf("a.csv", "README.txt"), z.entries().toList().map { it.name }) }
    }

    @Test fun missingOrCorruptCsvThrows() {
        val src = tmp.newFolder("trips")
        val share = tmp.newFolder("share")
        val out = File(share, "o.zip")
        fun fails(f: File) = try { writeRawZip(out, "a", f, null, "R"); false } catch (_: RawDataMissing) { true }
        assertTrue(fails(File(src, "yok.csv")))
        assertTrue(fails(File(src, "bos.csv").apply { writeText("") }))
        assertTrue(fails(File(src, "bozuk.csv").apply { writeText("\u0000\u0001garbage\n1,2\n") }))
        assertFalse(out.exists())
        assertEquals(0, share.listFiles()!!.size)
    }

    @Test fun cleanShareDirRemovesOnlyOldFiles() {
        val dir = tmp.newFolder("share")
        val now = 10_000_000L
        val old = File(dir, "old.zip").apply { writeText("x"); setLastModified(now - 2 * 3600_000L) }
        val keep = File(dir, "keep.zip").apply { writeText("x"); setLastModified(now - 2 * 3600_000L) }
        val fresh = File(dir, "fresh.zip").apply { writeText("x"); setLastModified(now - 60_000L) }
        assertEquals(1, cleanShareDir(dir, keep = keep, now = now))
        assertFalse(old.exists()); assertTrue(keep.exists()); assertTrue(fresh.exists())
        assertEquals(0, cleanShareDir(File(dir, "nope")))
    }

    @Test fun errorTextDistinguishesMissingData() {
        assertEquals("Ham veri bulunamadı", rawShareErrorText(RawDataMissing("x")))
        assertEquals("Ham veri paylaşılamadı", rawShareErrorText(java.io.IOException("disk dolu")))
        assertEquals("Ham veri paylaşılamadı", rawShareErrorText(IllegalArgumentException("root yok")))
    }

    @Test fun doubleTapStartsOnlyOneShare() {
        val st = com.ta2fga.rotiva.ui.RawShareState()
        st.request("a")
        assertEquals("a", st.begin())
        assertTrue(st.busy); assertNull(st.confirmId)
        assertNull(st.begin())                 // ikinci dokunuş
        st.request("b"); assertNull(st.confirmId)   // iş sürerken yeni istek yok
        st.busy = false
        assertNull(st.begin())                 // onay yokken başlamaz
    }
}
