package com.ta2fga.rotiva.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.ta2fga.rotiva.BuildConfig
import com.ta2fga.rotiva.core.RawMeta
import com.ta2fga.rotiva.core.cleanShareDir
import com.ta2fga.rotiva.core.rawShareErrorText
import com.ta2fga.rotiva.core.rawReadmeText
import com.ta2fga.rotiva.core.rawShareSubject
import com.ta2fga.rotiva.core.rawZipName
import com.ta2fga.rotiva.core.safeTripId
import com.ta2fga.rotiva.core.tripIdToTs
import com.ta2fga.rotiva.core.writeRawZip
import com.ta2fga.rotiva.service.Engine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Ham veri paylaşımı: onay -> (IO'da) ZIP -> paylaşım seçicisi. Hem rapor ekranı hem geçmiş listesi kullanır. */
@Stable
class RawShareState {
    var confirmId by mutableStateOf<String?>(null)
    var busy by mutableStateOf(false)
    var showProgress by mutableStateOf(false)
    fun request(id: String) { if (!busy) confirmId = id }
    /** Onaydan sonra işi başlatır; zaten sürüyorsa (çift dokunuş) null döner. */
    fun begin(): String? {
        if (busy) return null
        val id = confirmId ?: return null
        confirmId = null; busy = true
        return id
    }
}

@Composable
fun rememberRawShare(): RawShareState = remember { RawShareState() }

/** Onay ve ilerleme diyaloglarını çizer; paylaşım bu bileşenin kapsamında yürür. */
@Composable
fun RawShareHost(st: RawShareState) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    st.confirmId?.let { _ ->
        AlertDialog(
            onDismissRequest = { st.confirmId = null },
            title = { Text("Ham veriyi paylaş") },
            text = { Text("Ham veri konum (GPS) bilgisi içerir. Paylaşılsın mı?") },
            confirmButton = {
                TextButton(onClick = {
                    val id = st.begin() ?: return@TextButton      // çift dokunuşta ikinci ZIP başlatılmaz
                    scope.launch {
                        val progress = launch { delay(1000); st.showProgress = true }   // kısa işlerde gösterme
                        try {
                            val zip = withContext(Dispatchers.IO) { runCatching { buildRawZip(ctx, id) } }
                            // paylaşım başlatılamazsa (FileProvider/etkinlik hatası) uygulama çökmesin
                            val err = zip.exceptionOrNull()
                                ?: runCatching { launchRawShare(ctx, zip.getOrThrow(), rawShareSubject(tripIdToTs(id))) }.exceptionOrNull()
                            if (err != null) Toast.makeText(ctx, rawShareErrorText(err), Toast.LENGTH_SHORT).show()
                        } finally {
                            progress.cancel(); st.showProgress = false; st.busy = false
                        }
                    }
                }) { Text("Paylaş") }
            },
            dismissButton = { TextButton(onClick = { st.confirmId = null }) { Text("Vazgeç") } },
        )
    }
    if (st.showProgress) AlertDialog(
        onDismissRequest = {},
        confirmButton = {},
        text = {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(28.dp))
                Text("Ham veri hazırlanıyor…")
            }
        },
    )
}

private fun rawMeta(): RawMeta = RawMeta(
    appVersion = BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")",
    gearCount = runCatching { Engine.prefs.gearCount.value }.getOrDefault(0),
    ratios = runCatching { Engine.gearRatios().toList() }.getOrDefault(emptyList()),
    gearCounts = runCatching { Engine.gearCounts().toList() }.getOrDefault(emptyList()),
    idleRpm = runCatching { Engine.gearIdleRpm() }.getOrNull(),
    manufacturer = Build.MANUFACTURER.orEmpty(), model = Build.MODEL.orEmpty(),
    androidRelease = Build.VERSION.RELEASE.orEmpty(), sdkInt = Build.VERSION.SDK_INT,
    createdTs = System.currentTimeMillis() / 1000.0,
)

/** cache/share/rotiva-<id>.zip yazar (eski kopyaları temizler). CSV yok/bozuksa RawDataMissing fırlatır. */
fun buildRawZip(ctx: Context, id: String): File {
    val dir = File(ctx.cacheDir, "share").apply { mkdirs() }
    val out = File(dir, rawZipName(id))
    cleanShareDir(dir, keep = null)
    val sid = safeTripId(id)
    val csv = Engine.store.csv(id)
    val json = Engine.store.json(id)
    val readme = rawReadmeText(rawMeta(), id, "$sid.csv", if (json.isFile) "$sid.json" else null)
    val extra = runCatching { mapOf("gear_state.json" to Engine.gearStateJson()) }.getOrDefault(emptyMap())
    return writeRawZip(out, id, csv, json, readme, extra)
}

fun launchRawShare(ctx: Context, zip: File, subject: String) {
    val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", zip)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "application/zip"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_TEXT, "$subject (${zip.name}: CSV + özet + README)")
        clipData = ClipData.newRawUri(zip.name, uri)          // seçici üzerinden okuma izni geçsin
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    ctx.startActivity(Intent.createChooser(send, "Ham veriyi paylaş").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
