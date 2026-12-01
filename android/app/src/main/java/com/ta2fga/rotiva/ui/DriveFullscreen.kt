package com.ta2fga.rotiva.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ta2fga.rotiva.core.DRIVE_CATEGORY
import com.ta2fga.rotiva.core.DRIVE_GEAR
import com.ta2fga.rotiva.core.Item
import com.ta2fga.rotiva.core.Status
import com.ta2fga.rotiva.core.TileSize
import com.ta2fga.rotiva.core.fullscreenPlan
import com.ta2fga.rotiva.core.rowFractions
import com.ta2fga.rotiva.core.rowWeight
import com.ta2fga.rotiva.core.CORNER_COMPACT_BELOW_DP
import com.ta2fga.rotiva.core.fullscreenValueSize
import com.ta2fga.rotiva.core.fmtElapsed
import com.ta2fga.rotiva.core.statusOf
import com.ta2fga.rotiva.data.SpeedUnit
import com.ta2fga.rotiva.data.TempUnit
import com.ta2fga.rotiva.service.TripUi

// Material "fullscreen" / "fullscreen_exit" simgeleri (material-icons-core'da yok; extended bağımlılığı gereksiz).
private fun icon(name: String, path: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
    .addPath(addPathNodes(path), fill = SolidColor(Color.Black), pathFillType = PathFillType.NonZero).build()

val FullscreenIcon: ImageVector by lazy {
    icon("Fullscreen", "M7,14H5v5h5v-2H7v-3zM5,10h2V7h3V5H5v5zM17,17h-3v2h5v-5h-2v3zM14,5v2h3v3h2V5h-5z")
}
val FullscreenExitIcon: ImageVector by lazy {
    icon("FullscreenExit", "M5,16h3v3h2v-5H5v2zM8,8H5v2h5V5H8v3zM14,19h2v-3h3v-2h-5v5zM16,8V5h-2v5h5V8h-3z")
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * Bu composable ekrandayken durum ve gezinme çubukları gizlenir (kenardan kaydırınca geçici görünür) ve ekran açık
 * tutulur; ekrandan çıkınca (tam ekrandan çıkış, sayfa değişimi) eski hâline döner.
 */
@Composable
fun ImmersiveMode() {
    val view = LocalView.current
    val owner = LocalLifecycleOwner.current
    DisposableEffect(view, owner) {
        val window = view.context.findActivity()?.window
        val ctrl = window?.let { WindowCompat.getInsetsController(it, view) }
        fun apply() {
            ctrl?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            ctrl?.hide(WindowInsetsCompat.Type.systemBars())
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        apply()
        // arka plandan dönünce (özellikle eski Android sürümlerinde sistem çubukları geri gelebilir) yeniden uygula
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) apply() }
        owner.lifecycle.addObserver(obs)
        onDispose {
            owner.lifecycle.removeObserver(obs)
            ctrl?.show(WindowInsetsCompat.Type.systemBars())
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }
}

/**
 * Tam ekran sürüş görünümü: yalnızca kutular (boş alanı dolduracak şekilde büyütülmüş), küçük bir kayıt göstergesi ve
 * yarı saydam çıkış düğmesi. Düzenleme, sensör satırı, sürüş kartı ve başlat/bitir düğmeleri gösterilmez.
 */
@Composable
fun DriveFullscreen(shown: List<Item>, sizes: List<TileSize>, valueOf: (String) -> Double?, gearLabel: String, stale: Set<String>,
                    su: SpeedUnit, tu: TempUnit, trip: TripUi, onExit: () -> Unit) {
    val gap = 8.dp
    val density = LocalDensity.current
    var corner by remember { mutableStateOf(DpSize.Zero) }       // köşe düğmelerinin boyu (ölçülür)
    // köşe düğmeleri: kayıt göstergesi + çıkış (yarı saydam, küçük); altında kalan kutunun köşesinden 4 dp içeride
    @Composable
    fun cornerControls(modifier: Modifier, compact: Boolean) {
        Row(modifier.padding(4.dp).onSizeChanged { with(density) { corner = DpSize(it.width.toDp(), it.height.toDp()) } },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val scrim = MaterialTheme.colorScheme.background.copy(alpha = 0.55f)
            val fg = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.7f)
            if (trip.active) {
                val ex = LocalExtra.current
                val elapsed = fmtElapsed(trip.durationS)
                Row(Modifier.background(scrim, RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 4.dp)
                    .clearAndSetSemantics { contentDescription = (if (trip.paused) "Kayıt duraklatıldı, süre " else "Kayıt sürüyor, süre ") + elapsed },
                    verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).background(if (trip.paused) ex.warn else ex.crit, CircleShape))
                    if (!compact) {                                  // dar köşe kutusu: yalnızca nokta (çıkış sığsın)
                        Spacer(Modifier.size(6.dp))
                        Text(elapsed, fontSize = 13.sp, color = fg, maxLines = 1, softWrap = false)
                    }
                }
            }
            IconButton(onClick = onExit, modifier = Modifier.size(40.dp).background(scrim, CircleShape)) {
                Icon(FullscreenExitIcon, "Tam ekrandan çık", tint = fg)
            }
        }
    }

    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        BoxWithConstraints(Modifier.fillMaxSize().padding(gap)) {
            val landscape = maxWidth > maxHeight
            // Boylara göre düzen (bkz. fullscreenPlan): dikeyde sırayla satırlar (Büyük tam genişlik, iki kat yükseklik);
            // yatayda Büyükler sol yarıda, diğerleri sağda. Köşe düğmeleri köşedeki kutunun sağ üstünde; başlığı yer bırakır.
            val plan = fullscreenPlan(sizes, landscape)
            @Composable
            fun tile(i: Int, modifier: Modifier) {
                val item = shown[i]
                if (i == plan.corner) BoxWithConstraints(modifier) {
                    FullscreenTile(item, valueOf(item.key), su, tu, text = if (item.key == DRIVE_GEAR) gearLabel else null,
                        stale = item.key in stale, modifier = Modifier.fillMaxSize(), reserveTopEnd = corner)
                    cornerControls(Modifier.align(Alignment.TopEnd), compact = maxWidth.value < CORNER_COMPACT_BELOW_DP)
                } else FullscreenTile(item, valueOf(item.key), su, tu, text = if (item.key == DRIVE_GEAR) gearLabel else null,
                    stale = item.key in stale, modifier = modifier)
            }
            @Composable
            fun rows(modifier: Modifier) {
                Column(modifier, verticalArrangement = Arrangement.spacedBy(gap)) {
                    plan.rows.forEach { row ->
                        Row(Modifier.fillMaxWidth().weight(rowWeight(row.map { sizes[it] })), horizontalArrangement = Arrangement.spacedBy(gap)) {
                            val fr = rowFractions(row.map { sizes[it].units })
                            row.forEachIndexed { j, i -> tile(i, Modifier.weight(fr[j]).fillMaxHeight()) }
                        }
                    }
                }
            }
            when {
                shown.isEmpty() -> Text("Gösterilecek değer yok. Tam ekrandan çıkıp 'Düzenle' ile değer ekleyin.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center).padding(horizontal = 24.dp))
                plan.side.isEmpty() -> rows(Modifier.fillMaxSize())
                else -> Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    // yatay: Büyük kutular sol yarıda alt alta (köşe düğmeleri ilkinin köşesinde), diğerleri sağ yarıda
                    Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(gap)) {
                        plan.side.forEach { tile(it, Modifier.fillMaxWidth().weight(1f)) }
                    }
                    rows(Modifier.weight(1f).fillMaxHeight())
                }
            }
        }
    }
}

/** Tam ekran kutusu: ad üstte, değer kalan alanı dolduracak boyda ortada. */
@Composable
fun FullscreenTile(item: Item, v: Double?, su: SpeedUnit, tu: TempUnit, modifier: Modifier = Modifier,
                   text: String? = null, stale: Boolean = false, reserveTopEnd: DpSize = DpSize.Zero) {
    val ex = LocalExtra.current
    val (num, unit) = formatValue(item, v, su, tu)
    val txt = text ?: num
    val st = statusOf(item, v)
    val neutral = item.category == DRIVE_CATEGORY && (st == Status.OK || st == Status.NONE)
    val col = (if (neutral) MaterialTheme.colorScheme.onSurface else statusColor(st)).let { if (stale) it.copy(alpha = 0.45f) else it }
    Card(modifier, shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = ex.card),
        border = BorderStroke(ex.borderWidth.dp, ex.border)) {
      BoxWithConstraints(Modifier.fillMaxSize()) {
        // dar köşe kutusunda başlığa düğmelerin yanında yer kalmıyorsa (ad hiç görünmüyordu) başlık düğmelerin altına iner
        val below = reserveTopEnd.width > 0.dp && maxWidth - 24.dp - reserveTopEnd.width < 56.dp
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp)) {
            // köşe düğmelerinin altındaki kutuda başlık sağda düğmelere yer bırakır, değer düğmelerin altından başlar.
            // Uzun ad kelime sınırında kesilip yanıltıcı kısalmasın ("Sürüş Mesafesi" → "Sürüş"): tek satır + "…".
            Text(item.name, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                modifier = if (below) Modifier.padding(top = (reserveTopEnd.height - 4.dp).coerceAtLeast(0.dp))
                    else Modifier.padding(end = reserveTopEnd.width).heightIn(min = (reserveTopEnd.height - 4.dp).coerceAtLeast(0.dp)))
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                val density = LocalDensity.current
                // birim değerin ~%30'u boyunda (en az 12 dp); değer + birim kutu genişliğine sığar (bkz. fullscreenValueSize)
                val sizeDp = fullscreenValueSize(maxWidth.value, maxHeight.value, txt.length, unit.length)
                val valueSize = with(density) { sizeDp.dp.toSp() }
                val unitSize = with(density) { (sizeDp * 0.3f).coerceAtLeast(12f).dp.toSp() }
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(txt, fontSize = valueSize, lineHeight = valueSize, fontWeight = FontWeight.Bold, color = col, maxLines = 1, softWrap = false)
                    if (unit.isNotEmpty()) unitText(unit, unitSize, (sizeDp / 8).dp)
                }
            }
        }
      }
    }
}

@Composable
private fun RowScope.unitText(unit: String, size: androidx.compose.ui.unit.TextUnit, bottom: androidx.compose.ui.unit.Dp) {
    Spacer(Modifier.size(6.dp))
    Text(unit, fontSize = size, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false,
        modifier = Modifier.padding(bottom = bottom))
}
