package com.ta2fga.rotiva.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ta2fga.rotiva.core.*
import com.ta2fga.rotiva.data.SpeedUnit
import com.ta2fga.rotiva.data.TempUnit
import com.ta2fga.rotiva.service.Engine
import com.ta2fga.rotiva.service.Mode
import com.ta2fga.rotiva.service.driveValues
import kotlinx.coroutines.launch
import org.json.JSONObject

val ALL_CATEGORIES = CATEGORIES + "Telefon"

// ---------------------------------------------------------------------------------------------- Panom
/**
 * Değer kutusu (Panom ve Sürüş ekranı). [text] verilirse sayı yerine gösterilir (ör. vites etiketi).
 * [neutralOk]: normal aralıktaki değer yeşil yerine düz yazı rengiyle (sürüş ekranındaki sabit kutular gibi).
 * [footer]: kutunun altına eklenen içerik (ör. düzenleme düğmeleri).
 */
@Composable
fun ValueCard(item: Item, v: Double?, su: SpeedUnit, tu: TempUnit, modifier: Modifier = Modifier,
              valueSize: TextUnit = 40.sp, text: String? = null, neutralOk: Boolean = false, stale: Boolean = false,
              centered: Boolean = false, onClick: (() -> Unit)? = null, unitSize: TextUnit = TextUnit.Unspecified,
              footer: (@Composable ColumnScope.() -> Unit)? = null) {
    val (num, unit) = formatValue(item, v, su, tu)
    val txt = text ?: num
    val st = statusOf(item, v)
    val col = (if (neutralOk && (st == Status.OK || st == Status.NONE)) MaterialTheme.colorScheme.onSurface else statusColor(st))
        .let { if (stale) it.copy(alpha = 0.45f) else it }   // gecikmiş: soluk
    AppCard(modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)) {
        // tek satır + "…": kelime sınırında kesilip yanıltıcı kısalmasın ("Arıza Lambası ile Mesafe" → "Arıza")
        Text(item.name, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
            softWrap = false, overflow = TextOverflow.Ellipsis)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom,
            horizontalArrangement = if (centered) Arrangement.Center else Arrangement.Start) {
            Text(txt, fontSize = valueSize, lineHeight = valueSize, fontWeight = FontWeight.Bold, color = col, maxLines = 1)
            if (unit.isNotEmpty()) {
                Spacer(Modifier.size(6.dp))
                Text(unit, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = if (unitSize != TextUnit.Unspecified) unitSize else if (valueSize.value >= 80) 24.sp else TextUnit.Unspecified,
                    maxLines = 1, softWrap = false,                    // dar kutuda "km/s" → "km/" + "s" kırılmasın
                    modifier = Modifier.padding(bottom = (valueSize.value / 7).dp))
            }
        }
        footer?.invoke(this)
    }
}

/** Aranabilir değer seçici (Panom ve Sürüş ekranı ortak): kategoriye göre gruplu, onay kutulu. */
@Composable
fun ValuePickerDialog(title: String, items: List<Item>, selected: List<String>, onToggle: (String) -> Unit, onDismiss: () -> Unit) {
    var q by remember { mutableStateOf("") }
    val shown = remember(q, items) {
        items.filter { q.isBlank() || it.name.contains(q, true) || it.category.contains(q, true) || it.key.contains(q, true) }
    }
    val cats = remember(items) { items.map { it.category }.distinct() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth().padding(bottom = 6.dp), singleLine = true,
                    placeholder = { Text("Ara...") }, leadingIcon = { Icon(Icons.Filled.Search, null) })
                LazyColumn {
                    cats.forEach { cat ->
                        val list = shown.filter { it.category == cat }
                        if (list.isNotEmpty()) {
                            item(key = "h_$cat") {
                                Text(cat, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))
                            }
                            items(list, key = { it.key }) { it2 ->
                                Row(Modifier.fillMaxWidth().clickable { onToggle(it2.key) }, verticalAlignment = Alignment.CenterVertically) {
                                    Checkbox(checked = it2.key in selected, onCheckedChange = { onToggle(it2.key) })
                                    Text(it2.name)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Tamam") } },
    )
}

@Composable
fun PagePanom() {
    val p = Engine.prefs
    val dash by p.dashboard.collectAsStateWithLifecycle()
    val values by Engine.values.collectAsStateWithLifecycle()
    val stale by Engine.stale.collectAsStateWithLifecycle()
    val su by p.speedUnit.collectAsStateWithLifecycle()
    val tu by p.tempUnit.collectAsStateWithLifecycle()
    var picking by remember { mutableStateOf(false) }
    val byKey = remember { Engine.catalog.associateBy { it.key } }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Panom", fontSize = 24.sp, fontWeight = FontWeight.Bold)
            OutlinedButton(onClick = { picking = true }) { Text("Değer seç") }
        }
        if (dash.isEmpty()) Text("Panoya değer eklemek için 'Değer seç' veya Değerler sayfasındaki yıldıza dokunun.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyVerticalGrid(GridCells.Adaptive(160.dp), verticalArrangement = Arrangement.spacedBy(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            gridItems(dash.mapNotNull { byKey[it] }, key = { it.key }) { it2 -> ValueCard(it2, values[it2.key], su, tu, stale = it2.key in stale) }
        }
    }
    if (picking) ValuePickerDialog("Panoda gösterilecek değerler", Engine.catalog, dash, { p.togglePin(it) }) { picking = false }
}

// ---------------------------------------------------------------------------------------------- Tüm Değerler
@Composable
fun PageValues() {
    val p = Engine.prefs
    val dash by p.dashboard.collectAsStateWithLifecycle()
    val values by Engine.values.collectAsStateWithLifecycle()
    val su by p.speedUnit.collectAsStateWithLifecycle()
    val tu by p.tempUnit.collectAsStateWithLifecycle()
    var q by remember { mutableStateOf("") }
    val ex = LocalExtra.current
    val items = remember(q) {
        Engine.catalog.filter { q.isBlank() || it.name.contains(q, true) || it.category.contains(q, true) || it.key.contains(q, true) }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth().padding(vertical = 8.dp), singleLine = true,
            placeholder = { Text("Ara...") }, leadingIcon = { Icon(Icons.Filled.Search, null) })
        LazyColumn(Modifier.fillMaxSize()) {
            ALL_CATEGORIES.forEach { cat ->
                val list = items.filter { it.category == cat }
                if (list.isNotEmpty()) {
                    item(key = "h_$cat") { SectionTitle(cat) }
                    items(list, key = { it.key }) { it2 ->
                        val (txt, unit) = formatValue(it2, values[it2.key], su, tu)
                        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) { Text(it2.name) }
                            Text("$txt $unit", fontWeight = FontWeight.Bold, color = statusColor(statusOf(it2, values[it2.key])))
                            IconButton(onClick = { p.togglePin(it2.key) }) {
                                Icon(Icons.Filled.Star, "Panoya sabitle", tint = if (it2.key in dash) MaterialTheme.colorScheme.primary else ex.border)
                            }
                        }
                        HorizontalDivider(color = ex.border.copy(alpha = 0.5f))
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------- Arıza kodları
object DtcDb {
    private var map: Map<String, String>? = null
    fun describe(ctx: Context, code: String): String {
        val m = map ?: load(ctx).also { map = it }
        return m[code] ?: "Açıklama bulunamadı (üretici özel kodu olabilir)"
    }
    private fun load(ctx: Context): Map<String, String> {
        val out = HashMap<String, String>()
        fun read(name: String, key: String?) = runCatching {
            val j = JSONObject(ctx.assets.open(name).bufferedReader(Charsets.UTF_8).use { it.readText() })
            val o = if (key != null) j.getJSONObject(key) else j
            o.keys().forEach { k -> out.putIfAbsent(k, o.getString(k)) }
        }
        read("dtc_generic.json", null)
        read("psa_data.json", "dtcs")
        return out
    }
}

@Composable
fun PageDtc() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val conn by Engine.conn.collectAsStateWithLifecycle()
    var result by remember { mutableStateOf<Map<Int, List<String>>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf(false) }
    val canUse = (conn.mode == Mode.OBD || conn.mode == Mode.DEMO) && conn.obdOk
    val ex = LocalExtra.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Arıza Kodları", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        Text("Standart OBD2 servisleri: 03 (kayıtlı), 07 (bekleyen), 0A (kalıcı).", color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (!canUse) Text("Arıza kodları için OBD adaptörüne (veya Demo'ya) bağlanın.", color = ex.warn)
        RowSpaced {
            Button(onClick = {
                busy = true; err = null
                scope.launch { try { result = Engine.readDtcs() } catch (e: Exception) { err = e.message } finally { busy = false } }
            }, enabled = canUse && !busy, modifier = Modifier.weight(1f)) { Text(if (busy) "Okunuyor..." else "Kodları oku") }
            Button(onClick = { confirm = true }, enabled = canUse && !busy,
                colors = ButtonDefaults.buttonColors(containerColor = ex.crit), modifier = Modifier.weight(1f)) { Text("Kodları sil") }
        }
        err?.let { Text(it, color = ex.crit) }
        result?.let { r ->
            listOf(0x03 to "Kayıtlı kodlar (03)", 0x07 to "Bekleyen kodlar (07)", 0x0A to "Kalıcı kodlar (0A)").forEach { (m, title) ->
                SectionTitle(title)
                val l = r[m].orEmpty()
                if (l.isEmpty()) Text("Kod yok", color = ex.ok)
                l.forEach { c ->
                    AppCard(Modifier.fillMaxWidth()) {
                        Text(c, fontWeight = FontWeight.Bold, fontSize = 18.sp, color = ex.warn)
                        Text(DtcDb.describe(ctx, c))
                    }
                }
            }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Arıza kodları silinsin mi?") },
            text = { Text("Tüm kayıtlı arıza kodları ve dondurulmuş veriler silinir, hazır durumu (readiness) sıfırlanır. Arıza sürüyorsa kodlar geri gelir. Bu işlem geri alınamaz.") },
            confirmButton = {
                TextButton(onClick = {
                    confirm = false; busy = true
                    scope.launch {
                        try { val ok = Engine.clearDtcs(); Engine.message.value = if (ok) "Arıza kodları silindi" else "ECU silmeyi onaylamadı"; result = Engine.readDtcs() }
                        catch (e: Exception) { err = e.message } finally { busy = false }
                    }
                }) { Text("Sil", color = ex.crit) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Vazgeç") } },
        )
    }
}

// ---------------------------------------------------------------------------------------------- Sürüş
@Composable
fun PageDrive(onOpenConnect: () -> Unit, fullscreen: Boolean = false, onFullscreen: (Boolean) -> Unit = {}) {
    val live by Engine.live.collectAsStateWithLifecycle()
    val trip by Engine.trip.collectAsStateWithLifecycle()
    val conn by Engine.conn.collectAsStateWithLifecycle()
    val p = Engine.prefs
    val su by p.speedUnit.collectAsStateWithLifecycle()
    val tu by p.tempUnit.collectAsStateWithLifecycle()
    val tiles by p.driveTiles.collectAsStateWithLifecycle()
    val tileSizes by p.driveTileSizes.collectAsStateWithLifecycle()
    val values by Engine.values.collectAsStateWithLifecycle()
    val stale by Engine.stale.collectAsStateWithLifecycle()
    var confirm by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    val byKey = remember { Engine.driveItems.associateBy { it.key } }
    val shown = tiles.mapNotNull { byKey[it] }                     // bilinmeyen anahtarlar sessizce atlanır
    // Düzenlemeler her zaman güncel kayıt üzerinden (art arda dokunuşlar kaybolmasın) ve yalnızca bilinen anahtarlarla
    fun edit(op: (List<String>) -> List<String>) = p.setDriveTiles(editTiles(p.driveTiles.value, byKey.keys, op))
    fun resize(key: String, size: TileSize) =
        p.setDriveTiles(editTiles(p.driveTiles.value, byKey.keys) { it }, setTileSize(p.driveTileSizes.value, key, size))
    val dv = driveValues(live, trip)
    fun valueOf(k: String): Double? = if (k in dv) dv[k] else values[k]
    val view = LocalView.current
    DisposableEffect(Unit) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
    val ex = LocalExtra.current

    if (fullscreen) {
        // Tam ekran: yalnızca sürüş bilgileri; geri hareketi uygulamadan/sayfadan değil tam ekrandan çıkar.
        // Düzenleme kapalıdır; süren kayıt etkilenmez (Engine'de devam eder).
        LaunchedEffect(Unit) { editing = false; picking = false; confirm = false }
        BackHandler { onFullscreen(false) }
        ImmersiveMode()
        DriveFullscreen(shown, shown.map { tileSize(it.key, tileSizes) }, ::valueOf, live.gearLabel, stale, su, tu, trip, onExit = { onFullscreen(false) })
        return
    }

    Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
            if (editing) {
                TextButton(onClick = { p.setDriveTiles(DEFAULT_DRIVE_TILES, emptyMap()) }) { Text("Varsayılan") }
                OutlinedButton(onClick = { picking = true }) { Text("Değer seç") }
                Button(onClick = { editing = false }) { Text("Bitti") }
            } else {
                TextButton(onClick = { editing = true }) { Icon(Icons.Filled.Edit, null); Spacer(Modifier.size(6.dp)); Text("Düzenle") }
                FilledTonalButton(onClick = { onFullscreen(true) }) { Icon(FullscreenIcon, null); Spacer(Modifier.size(6.dp)); Text("Tam ekran") }
            }
        }
        if (shown.isEmpty()) Text("Sürüş ekranına değer eklemek için 'Düzenle' > 'Değer seç'e dokunun.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        // Kutular kullanıcı sırasıyla 6 birimlik satırlara dizilir (Büyük 6, Orta 3, Küçük 2); eksik satır esnetilir.
        // Yazı boyu kutu boyuna göre (Büyük en büyük); Orta/Küçük, Büyük olmayan kutu sayısı azaldıkça büyür.
        val sizes = shown.map { tileSize(it.key, tileSizes) }
        val others = sizes.count { it != TileSize.L }
        val rows = packTileRows(sizes.map { it.units })
        val gap = 10.dp
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val full = maxWidth
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(gap)) {
                items(rows, key = { r -> r.joinToString("|") { shown[it].key } }) { r ->
                    val fr = rowFractions(r.map { sizes[it].units })
                    val avail = full - gap * (r.size - 1)
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
                        r.forEachIndexed { j, idx ->
                            val item = shown[idx]
                            DriveTileCard(item, valueOf(item.key), su, tu, sizes[idx], others, avail * fr[j],
                                text = if (item.key == DRIVE_GEAR) live.gearLabel else null,   // 1..n, N (boşta/debriyaj), — (bilinmiyor)
                                stale = item.key in stale, editing = editing, first = idx == 0, last = idx == shown.size - 1,
                                onMove = { d -> edit { moveTile(it, item.key, d) } },
                                onRemove = { edit { removeTile(it, item.key) } },
                                onResize = { resize(item.key, sizes[idx].next()) },
                                modifier = Modifier.weight(fr[j]).fillMaxHeight())
                        }
                    }
                }
            }
        }
        if (conn.mode != Mode.NONE) Text(
            buildString {
                append(if (live.hasAccel) (if (live.calibrated) "İvmeölçer kalibre" else "İvmeölçer kalibre ediliyor (düz yolda hızlanın/frenleyin)") else "İvmeölçer yok")
                append(" · "); append(if (live.hasBaro) "Barometre var" else "Barometre yok")
                live.gpsAcc?.let { append(" · GPS ±${it.toInt()} m") }
            }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        AppCard(Modifier.fillMaxWidth()) {
            if (trip.active) {
                Text(if (trip.paused) "Sürüş duraklatıldı (veri bekleniyor)" else "Sürüş kaydediliyor", fontWeight = FontWeight.SemiBold, color = if (trip.paused) ex.warn else ex.ok)
                Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    KeyValue("Mesafe", "${tr1(trip.distanceKm)} km")
                    KeyValue("Süre", "${(trip.durationS / 60).toInt()} dk")
                    KeyValue("Çıkış", "${trip.ascent.toInt()} m")
                    KeyValue("İniş", "${trip.descent.toInt()} m")
                    trip.score?.let { KeyValue("Puan", "$it") }
                }
            } else {
                Text(if (conn.mode == Mode.NONE) "Başlamak için bir kaynağa bağlanın." else if (Engine.prefs.autoStart.value) "Hız 5 km/s'yi aşınca sürüş otomatik başlar." else "Sürüşü başlatmak için düğmeye basın.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (conn.mode == Mode.NONE) {
            Button(onClick = onOpenConnect, Modifier.fillMaxWidth().height(64.dp)) { Text("Bağlan", fontSize = 20.sp) }
        } else if (trip.active) {
            Button(onClick = { confirm = true }, Modifier.fillMaxWidth().height(72.dp),
                colors = ButtonDefaults.buttonColors(containerColor = ex.crit, contentColor = Color.White)) { Text("Sürüşü bitir", fontSize = 22.sp, fontWeight = FontWeight.Bold) }
        } else {
            Button(onClick = { Engine.startTrip() }, Modifier.fillMaxWidth().height(72.dp)) { Text("Sürüşü başlat", fontSize = 22.sp, fontWeight = FontWeight.Bold) }
        }
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Sürüş bitirilsin mi?") },
            text = { Text("Kayıt durdurulur, rapor oluşturulur. Duruşlar (ışık, trafik) bu sürüşün parçasıdır; yalnızca yolculuk gerçekten bittiyse bitirin.") },
            confirmButton = { TextButton(onClick = { confirm = false; Engine.finishTrip() }) { Text("Bitir") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Devam et") } },
        )
    }
    if (picking) ValuePickerDialog("Sürüş ekranında gösterilecek değerler", Engine.driveItems, tiles,
        { k -> edit { toggleTile(it, k) } }) { picking = false }
}

/**
 * Sürüş ekranı kutusu: [width] genişliğinde; değer yazısı boyuna göre ([driveValueSize]) ve kutuya sığacak şekilde
 * (karakter sayısı değerin olası en uzun hâline göre: değer değiştikçe yazı boyu zıplamaz). Düzenlemede altta
 * ▲ ▼ ✕ ve boyut düğmesi (B/O/K, dokununca Büyük → Orta → Küçük); dar kutuda iki satır.
 */
@Composable
private fun DriveTileCard(item: Item, v: Double?, su: SpeedUnit, tu: TempUnit, size: TileSize, others: Int, width: Dp,
                          text: String?, stale: Boolean, editing: Boolean, first: Boolean, last: Boolean,
                          onMove: (Int) -> Unit, onRemove: () -> Unit, onResize: () -> Unit, modifier: Modifier) {
    val ex = LocalExtra.current
    val (num, unit) = formatValue(item, v, su, tu)
    val txt = text ?: num
    val ref = maxOf(txt.length, formatValue(item, item.vmax, su, tu).first.length, formatValue(item, item.vmin, su, tu).first.length)
    val inner = (width - 28.dp).value                                  // AppCard iç boşluğu 14 dp × 2
    val fit = driveTileText(size, others, inner, ref, unit.length, LocalDensity.current.fontScale)
    ValueCard(item, v, su, tu, modifier, valueSize = fit.valueSp.sp, unitSize = fit.unitSp.sp, text = text, neutralOk = item.category == DRIVE_CATEGORY,
        stale = stale, centered = size == TileSize.L,
        footer = if (!editing) null else { {
            val btn = driveEditButtonDp(inner).dp
            val oneRow = inner >= 4 * btn.value
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides btn) {
                val up: @Composable () -> Unit = {
                    IconButton(onClick = { onMove(-1) }, Modifier.size(btn), enabled = !first) { Icon(Icons.Filled.KeyboardArrowUp, "${item.name}: öne al") }
                }
                val down: @Composable () -> Unit = {
                    IconButton(onClick = { onMove(1) }, Modifier.size(btn), enabled = !last) { Icon(Icons.Filled.KeyboardArrowDown, "${item.name}: arkaya al") }
                }
                val resize: @Composable () -> Unit = {
                    IconButton(onClick = onResize, Modifier.size(btn).semantics { contentDescription = "${item.name}: boyut ${size.label}" }) {
                        Box(Modifier.size(24.dp).border(1.5.dp, MaterialTheme.colorScheme.primary, CircleShape).clearAndSetSemantics { },
                            contentAlignment = Alignment.Center) {
                            Text(size.label.take(1), fontSize = 12.sp, lineHeight = 12.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
                val remove: @Composable () -> Unit = {
                    IconButton(onClick = onRemove, Modifier.size(btn)) { Icon(Icons.Filled.Close, "${item.name}: kaldır", tint = ex.crit) }
                }
                if (oneRow) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { up(); down(); resize(); remove() }
                else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { up(); down() }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { resize(); remove() }
                }
            }
        } })
}

// ---------------------------------------------------------------------------------------------- Geçmiş
@Composable
fun PageHistory(onOpen: (String) -> Unit) {
    var trips by remember { mutableStateOf<List<JSONObject>>(emptyList()) }
    var del by remember { mutableStateOf<String?>(null) }
    val trip by Engine.trip.collectAsStateWithLifecycle()
    val rawShare = rememberRawShare()
    RawShareHost(rawShare)
    LaunchedEffect(trip.active, del) { trips = Engine.store.list() }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Text("Geçmiş", fontSize = 24.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 8.dp))
        if (trips.isEmpty()) Text("Henüz kayıtlı sürüş yok.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            items(trips, key = { it.optString("id") }) { j ->
                val m = j.optJSONObject("metrics")
                val score = if (j.isNull("total")) null else j.optInt("total")
                AppCard(Modifier.fillMaxWidth().clickable { onOpen(j.getString("id")) }) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(fmtDate(j.optDouble("start_ts")), fontWeight = FontWeight.SemiBold)
                            Text("${tr1(m?.optDouble("distance_km") ?: 0.0, 1)} km · ${fmtDuration(m?.optDouble("duration_s") ?: 0.0)}",
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (m?.optBoolean("has_altitude") == true)
                                Text("↑ ${tr1(m.optDouble("ascent"), 0)} m   ↓ ${tr1(m.optDouble("descent"), 0)} m", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(score?.toString() ?: "—", fontSize = 34.sp, fontWeight = FontWeight.Bold,
                            color = when { score == null -> LocalExtra.current.muted; score >= 80 -> LocalExtra.current.ok; score >= 60 -> LocalExtra.current.warn; else -> LocalExtra.current.crit })
                        Box {
                            var menu by remember { mutableStateOf(false) }
                            IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, contentDescription = "Seçenekler") }
                            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                DropdownMenuItem(text = { Text("Ham veriyi paylaş (CSV)") },
                                    onClick = { menu = false; rawShare.request(j.getString("id")) })
                                DropdownMenuItem(text = { Text("Sil") }, onClick = { menu = false; del = j.getString("id") })
                            }
                        }
                    }
                }
            }
        }
    }
    del?.let { id ->
        AlertDialog(
            onDismissRequest = { del = null },
            title = { Text("Sürüş silinsin mi?") },
            text = { Text("Bu sürüşün kaydı ve raporu kalıcı olarak silinir.") },
            confirmButton = { TextButton(onClick = { Engine.store.delete(id); del = null }) { Text("Sil") } },
            dismissButton = { TextButton(onClick = { del = null }) { Text("Vazgeç") } },
        )
    }
}

// ---------------------------------------------------------------------------------------------- Ayarlar
@Composable
fun PageSettings() {
    val p = Engine.prefs
    val theme by p.theme.collectAsStateWithLifecycle()
    val auto by p.autoStart.collectAsStateWithLifecycle()
    val su by p.speedUnit.collectAsStateWithLifecycle()
    val tu by p.tempUnit.collectAsStateWithLifecycle()
    val gearCount by p.gearCount.collectAsStateWithLifecycle()
    var resetGear by remember { mutableStateOf(false) }
    var askGears by remember { mutableStateOf<Int?>(null) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Ayarlar", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        SectionTitle("Tema")
        PALETTES.forEach { pal ->
            Row(Modifier.fillMaxWidth().clickable { p.setTheme(pal.name) }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.RadioButton(selected = theme == pal.name, onClick = { p.setTheme(pal.name) })
                Text(pal.name, modifier = Modifier.weight(1f))
                pal.series.take(4).forEach { c -> Box(Modifier.padding(2.dp).size(18.dp).background(Color(c), androidx.compose.foundation.shape.CircleShape)) }
            }
        }
        SectionTitle("Sürüş kaydı")
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Otomatik başlat")
                Text("Hız 5 km/s'yi aşınca sürüşü başlatır. Sürüş yalnızca 'Sürüşü bitir' ile sona erer.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(auto, { p.setAutoStart(it) })
        }
        SectionTitle("Birimler")
        Text("Hız", color = MaterialTheme.colorScheme.onSurfaceVariant)
        RowSpaced { SpeedUnit.values().forEach { u -> Chip(u.label, su == u, Modifier.weight(1f)) { p.setSpeedUnit(u) } } }
        Text("Sıcaklık", color = MaterialTheme.colorScheme.onSurfaceVariant)
        RowSpaced { TempUnit.values().forEach { u -> Chip(u.label, tu == u, Modifier.weight(1f)) { p.setTempUnit(u) } } }
        Text("Yakıt ray basıncı her zaman bar olarak gösterilir.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SectionTitle("Vites tahmini")
        Text("Vites sayısı (ileri)", color = MaterialTheme.colorScheme.onSurfaceVariant)
        RowSpaced { GEAR_COUNTS.forEach { k -> Chip("$k", gearCount == k, Modifier.weight(1f)) { if (k != gearCount) askGears = k } } }
        Text("Değiştirince vites öğrenmesi sıfırlanır.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Oranlar (km/s / 1000 d/dk): " + Engine.gearRatios().joinToString("  ") { tr1(it, 1) }, style = MaterialTheme.typography.bodyMedium)
        Text("Öğrenme sayacı: " + Engine.gearCounts().joinToString(" / "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = { resetGear = true }) { Text("Vites öğrenmesini sıfırla") }
        SectionTitle("Hakkında")
        Text("Rotiva - Android. Masaüstü uygulamanın mantığı (ELM327, vites tahmini, puanlama, koçluk) taşınmıştır.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (resetGear) AlertDialog(
        onDismissRequest = { resetGear = false }, title = { Text("Sıfırlansın mı?") },
        text = { Text("Öğrenilmiş vites oranları varsayılana döner.") },
        confirmButton = { TextButton(onClick = { Engine.resetGear(); resetGear = false }) { Text("Sıfırla") } },
        dismissButton = { TextButton(onClick = { resetGear = false }) { Text("Vazgeç") } })
    askGears?.let { k ->
        AlertDialog(
            onDismissRequest = { askGears = null }, title = { Text("Vites sayısı: $k") },
            text = { Text("Vites sayısı $k olarak değiştirilecek. Öğrenilmiş vites oranları silinir ve öğrenme baştan başlar.") },
            confirmButton = { TextButton(onClick = { Engine.setGearCount(k); askGears = null }) { Text("Değiştir") } },
            dismissButton = { TextButton(onClick = { askGears = null }) { Text("Vazgeç") } })
    }
}

@Composable
fun Chip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    if (selected) Button(onClick = onClick, modifier = modifier) { Text(label) }
    else OutlinedButton(onClick = onClick, modifier = modifier) { Text(label) }
}
