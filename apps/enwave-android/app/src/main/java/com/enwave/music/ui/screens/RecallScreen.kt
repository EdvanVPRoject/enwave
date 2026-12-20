package com.enwave.music.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enwave.music.data.RecallEngine
import com.enwave.music.data.RecallSummary
import com.enwave.music.data.RecallWindow
import com.enwave.music.ui.theme.EnwaveColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun RecallScreen(
    summary: RecallSummary,
    onBack: () -> Unit,
    onSelectWindow: (RecallWindow) -> Unit,
    onToggleRecording: (Boolean) -> Unit,
    onConfirmClearRecall: () -> Unit
) {
    var showClearConfirm by remember { mutableStateOf(false) }
    val dateFmt = remember { SimpleDateFormat("d MMM yyyy", Locale.forLanguageTag("id-ID")) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(EnwaveColors.Background),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Kembali", tint = EnwaveColors.TextPrimary)
                }
                Spacer(Modifier.width(4.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text("EnWave Recall", color = EnwaveColors.TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
                    val sinceText = summary.verifiedSinceEpochMs?.let {
                        "Data lokal terverifikasi sejak ${dateFmt.format(Date(it))}"
                    } ?: "Statistik lokal di perangkat ini"
                    Text(sinceText, color = EnwaveColors.TextSecondary, fontSize = 12.sp)
                }
            }
        }

        // Window Selector: 7 Hari | 30 Hari | Bulan Ini
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(EnwaveColors.Surface)
                    .border(1.dp, EnwaveColors.Border, RoundedCornerShape(12.dp))
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                RecallWindow.entries.forEach { w ->
                    val selected = summary.window == w
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .defaultMinSize(minHeight = 40.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (selected) EnwaveColors.Accent else Color.Transparent)
                            .clickable { onSelectWindow(w) }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = w.label,
                            color = if (selected) EnwaveColors.OnAccent else EnwaveColors.TextSecondary,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        )
                    }
                }
            }
        }

        // Legacy history honesty banner when older play_history rows exist without session timestamps
        if (summary.hasLegacyAggregateOnlyHistory) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(EnwaveColors.Surface)
                        .border(1.dp, EnwaveColors.Border, RoundedCornerShape(12.dp))
                        .padding(12.dp)
                ) {
                    Text(
                        text = "Riwayat lama hanya menyimpan jumlah putar tanpa distribusi jam atau genre, sehingga tidak ditampilkan sebagai statistik rinci.",
                        color = EnwaveColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
            }
        }

        // Summary KPI Cards (Pure Monochrome)
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                RecallMetricCard(
                    label = "Waktu Aktif",
                    value = RecallEngine.formatActiveDuration(summary.totalActiveMs),
                    sub = summary.monthOverMonthDeltaPct?.let { pct ->
                        val sign = if (pct >= 0) "+" else ""
                        String.format("%s%.1f%% vs bulan lalu", sign, pct)
                    },
                    modifier = Modifier.weight(1f)
                )
                RecallMetricCard(
                    label = "Pemutaran Valid",
                    value = summary.totalValidPlays.toString(),
                    sub = "${summary.totalReplays} putar ulang",
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Empty state
        if (summary.totalActiveMs == 0L && summary.totalValidPlays == 0) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(EnwaveColors.Surface)
                        .border(1.dp, EnwaveColors.Border, RoundedCornerShape(14.dp))
                        .padding(20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "Belum ada sesi dengar terverifikasi pada rentang ini.",
                        color = EnwaveColors.TextSecondary,
                        fontSize = 13.sp
                    )
                }
            }
        } else {
            // Pola Jam Dengar (00–23 local time monochrome bar strip)
            item {
                val maxHourMs = (summary.hourlyActiveMs.maxOrNull() ?: 1L).coerceAtLeast(1L)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(EnwaveColors.Surface)
                        .border(1.dp, EnwaveColors.Border, RoundedCornerShape(14.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("Pola Jam Dengar (Waktu Lokal)", color = EnwaveColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    Row(
                        modifier = Modifier.fillMaxWidth().height(72.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                        verticalAlignment = Alignment.Bottom
                    ) {
                        summary.hourlyActiveMs.forEach { ms ->
                            val frac = if (ms > 0L) (ms.toFloat() / maxHourMs.toFloat()).coerceIn(0.12f, 1f) else 0.06f
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .height((64f * frac).dp)
                                    .clip(RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp))
                                    .background(if (ms > 0L) EnwaveColors.Accent else EnwaveColors.SurfaceHigh)
                            )
                        }
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        listOf("00", "06", "12", "18", "23").forEach { lbl ->
                            Text(lbl, color = EnwaveColors.TextMuted, fontSize = 10.sp, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }

            // Artis Teratas
            if (summary.topArtists.isNotEmpty()) {
                item {
                    RecallListCard(title = "Artis Teratas") {
                        summary.topArtists.forEachIndexed { idx, a ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "${idx + 1}. ${a.artist}",
                                    color = EnwaveColors.TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = "${a.validPlays}x · ${RecallEngine.formatActiveDuration(a.activeMs)}",
                                    color = EnwaveColors.TextSecondary,
                                    fontSize = 12.sp,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }
                }
            }

            // Lagu Paling Sering Diputar Ulang
            if (summary.mostReplayedTracks.isNotEmpty()) {
                item {
                    RecallListCard(title = "Lagu Paling Sering Diputar Ulang") {
                        summary.mostReplayedTracks.forEach { tr ->
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(tr.title, color = EnwaveColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(tr.artist, color = EnwaveColors.TextSecondary, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                Text(
                                    text = "${tr.replays}x ulang",
                                    color = EnwaveColors.TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                        }
                    }
                }
            }

            // Genre yang Diketahui (UNKNOWN excluded)
            if (summary.knownGenres.isNotEmpty()) {
                item {
                    RecallListCard(title = "Genre yang Diketahui") {
                        val maxGenre = summary.knownGenres.maxOf { it.activeMs }.coerceAtLeast(1L)
                        summary.knownGenres.forEach { g ->
                            val frac = (g.activeMs.toFloat() / maxGenre.toFloat()).coerceIn(0.08f, 1f)
                            Column(modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(g.genre, color = EnwaveColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                    Text(RecallEngine.formatActiveDuration(g.activeMs), color = EnwaveColors.TextSecondary, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                                }
                                Spacer(Modifier.height(3.dp))
                                Box(modifier = Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)).background(EnwaveColors.SurfaceHigh)) {
                                    Box(modifier = Modifier.fillMaxWidth(frac).height(5.dp).clip(RoundedCornerShape(3.dp)).background(EnwaveColors.Accent))
                                }
                            }
                        }
                    }
                }
            }
        }

        // Privacy Controls: Pause recording & Clear Recall data (preserves favorites, playlists, downloads!)
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(EnwaveColors.Surface)
                    .border(1.dp, EnwaveColors.Border, RoundedCornerShape(14.dp))
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Privasi & Kontrol Recall", color = EnwaveColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("Catat statistik Recall baru", color = EnwaveColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "Menonaktifkan pencatatan menghentikan statistik baru dan mengurangi adaptasi personalisasi rekomendasi.",
                            color = EnwaveColors.TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                    Switch(
                        checked = summary.recordingEnabled,
                        onCheckedChange = onToggleRecording,
                        colors = SwitchDefaults.colors(checkedThumbColor = EnwaveColors.OnAccent, checkedTrackColor = EnwaveColors.Accent)
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(EnwaveColors.SurfaceElevated)
                        .border(1.dp, EnwaveColors.Border, RoundedCornerShape(10.dp))
                        .clickable { showClearConfirm = true }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = EnwaveColors.Rose, modifier = Modifier.size(18.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Hapus data Recall", color = EnwaveColors.Rose, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Text("Menghapus statistik sesi dengar saja. Favorit, playlist, dan unduhan tetap aman.", color = EnwaveColors.TextSecondary, fontSize = 11.sp)
                    }
                }
            }
        }
    }

    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            containerColor = EnwaveColors.Surface,
            titleContentColor = EnwaveColors.TextPrimary,
            textContentColor = EnwaveColors.TextSecondary,
            title = { Text("Hapus semua data Recall?", fontWeight = FontWeight.Bold) },
            text = {
                Text("Tindakan ini menghapus riwayat sesi statistik Recall di perangkat dan mereset basis waktu dengar personalisasi. Lagu Disukai, Playlist, dan Unduhan Offline TIDAK akan dihapus.")
            },
            confirmButton = {
                TextButton(onClick = {
                    showClearConfirm = false
                    onConfirmClearRecall()
                }) {
                    Text("Hapus Recall", color = EnwaveColors.Rose, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text("Batal", color = EnwaveColors.TextPrimary)
                }
            }
        )
    }
}

@Composable
private fun RecallMetricCard(label: String, value: String, sub: String?, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(EnwaveColors.Surface)
            .border(1.dp, EnwaveColors.Border, RoundedCornerShape(14.dp))
            .padding(14.dp)
    ) {
        Text(label, color = EnwaveColors.TextSecondary, fontSize = 12.sp)
        Spacer(Modifier.height(4.dp))
        Text(value, color = EnwaveColors.TextPrimary, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
        if (!sub.isNullOrBlank()) {
            Spacer(Modifier.height(2.dp))
            Text(sub, color = EnwaveColors.TextMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun RecallListCard(title: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(EnwaveColors.Surface)
            .border(1.dp, EnwaveColors.Border, RoundedCornerShape(14.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(title, color = EnwaveColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
        content()
    }
}
