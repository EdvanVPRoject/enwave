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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enwave.music.model.CatalogDetail
import com.enwave.music.model.DownloadProgress
import com.enwave.music.model.OfflineTrackRecord
import com.enwave.music.model.PlayHistoryEntry
import com.enwave.music.model.PlaybackState
import com.enwave.music.model.PlaylistDetail
import com.enwave.music.model.PlaylistSummary
import com.enwave.music.model.TrackItem
import com.enwave.music.ui.components.LocalCoverImage
import com.enwave.music.ui.components.TrackArtwork
import com.enwave.music.ui.components.TrackRow
import com.enwave.music.ui.theme.EnwaveColors

@Composable
fun LibraryScreen(
    favoritesCount: Int,
    offlineCount: Int,
    historyCount: Int,
    playlists: List<PlaylistSummary>,
    onOpenFavorites: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenRecall: () -> Unit = {},
    onOpenPlaylist: (String) -> Unit,
    onCreatePlaylist: (String) -> Unit,
    onDeletePlaylist: (String) -> Unit
) {
    var showCreateDialog by remember { mutableStateOf(false) }
    var newPlaylistName by remember { mutableStateOf("") }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(EnwaveColors.Background),
        contentPadding = PaddingValues(bottom = 16.dp)
    ) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Pustaka", color = EnwaveColors.TextPrimary, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
                Button(
                    onClick = { showCreateDialog = true },
                    colors = ButtonDefaults.buttonColors(containerColor = EnwaveColors.SurfaceElevated, contentColor = EnwaveColors.TextPrimary),
                    shape = RoundedCornerShape(20.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(18.dp), tint = EnwaveColors.StatusHighlight)
                    Spacer(Modifier.width(4.dp))
                    Text("Playlist", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        item {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                LibrarySummaryRow(
                    icon = Icons.Rounded.Favorite,
                    accent = EnwaveColors.Rose,
                    title = "Lagu Disukai",
                    subtitle = "$favoritesCount lagu",
                    onClick = onOpenFavorites
                )
                LibrarySummaryRow(
                    icon = Icons.Rounded.DownloadDone,
                    accent = EnwaveColors.StatusHighlight,
                    title = "Unduhan Offline",
                    subtitle = "$offlineCount lagu tersimpan",
                    onClick = onOpenDownloads
                )
                LibrarySummaryRow(
                    icon = Icons.Rounded.History,
                    accent = EnwaveColors.TextPrimary,
                    title = "Terakhir Diputar",
                    subtitle = "$historyCount lagu di riwayat",
                    onClick = onOpenHistory
                )
                LibrarySummaryRow(
                    icon = Icons.Rounded.GraphicEq,
                    accent = EnwaveColors.TextPrimary,
                    title = "EnWave Recall",
                    subtitle = "Statistik dengar lokal (7 hari, 30 hari, bulanan)",
                    onClick = onOpenRecall
                )
            }
        }

        item {
            Spacer(Modifier.height(22.dp))
            Text(
                text = "Playlist Saya",
                color = EnwaveColors.TextPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
        }

        if (playlists.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 20.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(EnwaveColors.SurfaceElevated)
                        .border(1.dp, EnwaveColors.Border, RoundedCornerShape(14.dp))
                        .padding(20.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = null, tint = EnwaveColors.TextMuted, modifier = Modifier.size(32.dp))
                        Spacer(Modifier.height(8.dp))
                        Text("Belum ada playlist", color = EnwaveColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        Text("Ketuk + Playlist untuk membuat koleksi lagumu.", color = EnwaveColors.TextSecondary, fontSize = 12.sp)
                    }
                }
            }
        } else {
            items(playlists, key = { it.id }) { pl ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenPlaylist(pl.id) }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TrackArtwork(url = pl.coverUrl, size = 54.dp, cornerRadius = 12.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(pl.name, color = EnwaveColors.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${pl.trackCount} lagu", color = EnwaveColors.TextSecondary, fontSize = 13.sp)
                    }
                    IconButton(onClick = { onDeletePlaylist(pl.id) }) {
                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "Hapus", tint = EnwaveColors.TextMuted)
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            containerColor = EnwaveColors.SurfaceElevated,
            title = { Text("Buat Playlist Baru", color = EnwaveColors.TextPrimary, fontWeight = FontWeight.Bold) },
            text = {
                OutlinedTextField(
                    value = newPlaylistName,
                    onValueChange = { newPlaylistName = it },
                    placeholder = { Text("Contoh: Santai Malam", color = EnwaveColors.TextMuted) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = EnwaveColors.Accent,
                        unfocusedBorderColor = EnwaveColors.Border,
                        focusedTextColor = EnwaveColors.TextPrimary,
                        unfocusedTextColor = EnwaveColors.TextPrimary
                    )
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (newPlaylistName.isNotBlank()) {
                            onCreatePlaylist(newPlaylistName.trim())
                            newPlaylistName = ""
                            showCreateDialog = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = EnwaveColors.Accent, contentColor = EnwaveColors.OnAccent)
                ) {
                    Text("Buat", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateDialog = false }) {
                    Text("Batal", color = EnwaveColors.TextSecondary)
                }
            }
        )
    }
}

@Composable
private fun LibrarySummaryRow(
    icon: ImageVector,
    accent: Color,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(EnwaveColors.SurfaceElevated)
            .border(1.dp, EnwaveColors.Border, RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(accent.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(22.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = EnwaveColors.TextPrimary, fontSize = 15.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = EnwaveColors.TextSecondary, fontSize = 12.sp)
        }
    }
}

@Composable
fun CatalogDetailScreen(
    catalog: CatalogDetail?,
    loading: Boolean,
    currentTrackId: String?,
    isPlaying: Boolean,
    favoriteIds: Set<String>,
    downloadedIds: Set<String>,
    downloadsMap: Map<String, DownloadProgress>,
    onBack: () -> Unit,
    onPlayAll: (List<TrackItem>, Int, Boolean) -> Unit,
    onToggleFavorite: (TrackItem) -> Unit,
    onMoreTrack: (TrackItem) -> Unit,
    onAddToQueue: ((TrackItem) -> Unit)? = null
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(EnwaveColors.Background),
        contentPadding = PaddingValues(bottom = 16.dp)
    ) {
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(EnwaveColors.Surface)
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            ) {
                Column {
                    IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Kembali", tint = EnwaveColors.TextPrimary)
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(104.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .border(1.dp, EnwaveColors.Border, RoundedCornerShape(16.dp))
                        ) {
                            LocalCoverImage(
                                resName = catalog?.localCoverResName ?: "cover_viral_id",
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = catalog?.title ?: "Memuat…",
                                color = EnwaveColors.TextPrimary,
                                fontSize = 21.sp,
                                fontWeight = FontWeight.ExtraBold,
                                maxLines = 2
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = catalog?.subtitle.orEmpty(),
                                color = EnwaveColors.TextSecondary,
                                fontSize = 13.sp,
                                maxLines = 2
                            )
                            if (catalog != null && catalog.tracks.isNotEmpty()) {
                                Spacer(Modifier.height(6.dp))
                                Text("${catalog.tracks.size} lagu siap putar", color = EnwaveColors.StatusHighlight, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                    val tracks = catalog?.tracks.orEmpty()
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { if (tracks.isNotEmpty()) onPlayAll(tracks, 0, false) },
                            enabled = tracks.isNotEmpty(),
                            colors = ButtonDefaults.buttonColors(containerColor = EnwaveColors.Accent, contentColor = EnwaveColors.OnAccent),
                            shape = RoundedCornerShape(24.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("Putar Semua", fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = { if (tracks.isNotEmpty()) onPlayAll(tracks, 0, true) },
                            enabled = tracks.isNotEmpty(),
                            shape = RoundedCornerShape(24.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, EnwaveColors.Border),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.Shuffle, contentDescription = null, tint = EnwaveColors.TextPrimary, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Acak", color = EnwaveColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        if (loading) {
            item {
                Box(modifier = Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = EnwaveColors.Accent)
                }
            }
        } else {
            val tracks = catalog?.tracks.orEmpty()
            itemsIndexed(tracks, key = { idx, track -> "cat_${idx}_${track.id}" }) { idx, track ->
                TrackRow(
                    track = track,
                    isCurrentTrack = currentTrackId == track.id,
                    isPlaying = isPlaying,
                    isFavorite = track.id in favoriteIds,
                    isDownloaded = track.id in downloadedIds,
                    downloadProgress = downloadsMap[track.id],
                    onClick = { onPlayAll(tracks, idx, false) },
                    onFavoriteClick = { onToggleFavorite(track) },
                    onMoreClick = { onMoreTrack(track) },
                    onSwipeToQueue = onAddToQueue?.let { cb -> { cb(track) } }
                )
            }
        }
    }
}

@Composable
fun SimpleTrackCollectionScreen(
    title: String,
    subtitle: String,
    emptyMessage: String,
    tracks: List<TrackItem>,
    currentTrackId: String?,
    isPlaying: Boolean,
    favoriteIds: Set<String>,
    downloadedIds: Set<String>,
    downloadsMap: Map<String, DownloadProgress>,
    onBack: () -> Unit,
    onPlayAll: (List<TrackItem>, Int, Boolean) -> Unit,
    onToggleFavorite: (TrackItem) -> Unit,
    onMoreTrack: (TrackItem) -> Unit,
    onAddToQueue: ((TrackItem) -> Unit)? = null,
    extraTrailing: (@Composable (TrackItem) -> Unit)? = null
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(EnwaveColors.Background),
        contentPadding = PaddingValues(bottom = 16.dp)
    ) {
        item {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                IconButton(onClick = onBack, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Kembali", tint = EnwaveColors.TextPrimary)
                }
                Spacer(Modifier.height(8.dp))
                Text(title, color = EnwaveColors.TextPrimary, fontSize = 24.sp, fontWeight = FontWeight.ExtraBold)
                Text(subtitle, color = EnwaveColors.TextSecondary, fontSize = 13.sp)
                if (tracks.isNotEmpty()) {
                    Spacer(Modifier.height(14.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { onPlayAll(tracks, 0, false) },
                            colors = ButtonDefaults.buttonColors(containerColor = EnwaveColors.Accent, contentColor = EnwaveColors.OnAccent),
                            shape = RoundedCornerShape(24.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                            Spacer(Modifier.width(4.dp))
                            Text("Putar Semua", fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = { onPlayAll(tracks, 0, true) },
                            shape = RoundedCornerShape(24.dp),
                            border = androidx.compose.foundation.BorderStroke(1.dp, EnwaveColors.Border),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Rounded.Shuffle, contentDescription = null, tint = EnwaveColors.TextPrimary, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Acak", color = EnwaveColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        if (tracks.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 48.dp, horizontal = 24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(emptyMessage, color = EnwaveColors.TextSecondary, fontSize = 14.sp)
                }
            }
        } else {
            itemsIndexed(tracks, key = { idx, track -> "col_${idx}_${track.id}" }) { idx, track ->
                TrackRow(
                    track = track,
                    isCurrentTrack = currentTrackId == track.id,
                    isPlaying = isPlaying,
                    isFavorite = track.id in favoriteIds,
                    isDownloaded = track.id in downloadedIds,
                    downloadProgress = downloadsMap[track.id],
                    onClick = { onPlayAll(tracks, idx, false) },
                    onFavoriteClick = { onToggleFavorite(track) },
                    onMoreClick = { onMoreTrack(track) },
                    onSwipeToQueue = onAddToQueue?.let { cb -> { cb(track) } },
                    trailingExtra = extraTrailing?.let { { it(track) } }
                )
            }
        }
    }
}

@Composable
fun DownloadsDetailScreen(
    records: List<OfflineTrackRecord>,
    currentTrackId: String?,
    isPlaying: Boolean,
    favoriteIds: Set<String>,
    downloadsMap: Map<String, DownloadProgress>,
    onBack: () -> Unit,
    onPlayAll: (List<TrackItem>, Int, Boolean) -> Unit,
    onToggleFavorite: (TrackItem) -> Unit,
    onMoreTrack: (TrackItem) -> Unit,
    onDeleteOffline: (String) -> Unit,
    onAddToQueue: ((TrackItem) -> Unit)? = null
) {
    val totalMb = remember(records) {
        val bytes = records.sumOf { it.fileSizeBytes }
        String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    }
    val tracks = remember(records) { records.map { it.track } }
    val downloadedIds = remember(records) { records.map { it.track.id }.toSet() }

    SimpleTrackCollectionScreen(
        title = "Unduhan Offline",
        subtitle = "${records.size} lagu tersimpan · $totalMb",
        emptyMessage = "Belum ada lagu yang diunduh untuk diputar tanpa internet.",
        tracks = tracks,
        currentTrackId = currentTrackId,
        isPlaying = isPlaying,
        favoriteIds = favoriteIds,
        downloadedIds = downloadedIds,
        downloadsMap = downloadsMap,
        onBack = onBack,
        onPlayAll = onPlayAll,
        onToggleFavorite = onToggleFavorite,
        onMoreTrack = onMoreTrack,
        onAddToQueue = onAddToQueue,
        extraTrailing = { track ->
            IconButton(onClick = { onDeleteOffline(track.id) }, modifier = Modifier.size(34.dp)) {
                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Hapus Offline", tint = EnwaveColors.TextMuted, modifier = Modifier.size(19.dp))
            }
        }
    )
}

@Composable
fun PlaylistDetailScreen(
    playlist: PlaylistDetail?,
    currentTrackId: String?,
    isPlaying: Boolean,
    favoriteIds: Set<String>,
    downloadedIds: Set<String>,
    downloadsMap: Map<String, DownloadProgress>,
    onBack: () -> Unit,
    onPlayAll: (List<TrackItem>, Int, Boolean) -> Unit,
    onToggleFavorite: (TrackItem) -> Unit,
    onMoreTrack: (TrackItem) -> Unit,
    onRemoveFromPlaylist: (String, String) -> Unit,
    onAddToQueue: ((TrackItem) -> Unit)? = null
) {
    val pl = playlist
    SimpleTrackCollectionScreen(
        title = pl?.name ?: "Playlist",
        subtitle = "${pl?.tracks?.size ?: 0} lagu",
        emptyMessage = "Playlist ini masih kosong. Tambahkan lagu lewat menu titik tiga.",
        tracks = pl?.tracks.orEmpty(),
        currentTrackId = currentTrackId,
        isPlaying = isPlaying,
        favoriteIds = favoriteIds,
        downloadedIds = downloadedIds,
        downloadsMap = downloadsMap,
        onBack = onBack,
        onPlayAll = onPlayAll,
        onToggleFavorite = onToggleFavorite,
        onMoreTrack = onMoreTrack,
        onAddToQueue = onAddToQueue,
        extraTrailing = if (pl != null) {
            { track ->
                IconButton(onClick = { onRemoveFromPlaylist(pl.id, track.id) }, modifier = Modifier.size(34.dp)) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Keluarkan", tint = EnwaveColors.TextMuted, modifier = Modifier.size(19.dp))
                }
            }
        } else null
    )
}

@Composable
fun HistoryDetailScreen(
    entries: List<PlayHistoryEntry>,
    currentTrackId: String?,
    isPlaying: Boolean,
    favoriteIds: Set<String>,
    downloadedIds: Set<String>,
    downloadsMap: Map<String, DownloadProgress>,
    onBack: () -> Unit,
    onPlayAll: (List<TrackItem>, Int, Boolean) -> Unit,
    onToggleFavorite: (TrackItem) -> Unit,
    onMoreTrack: (TrackItem) -> Unit,
    onAddToQueue: ((TrackItem) -> Unit)? = null
) {
    val tracks = remember(entries) { entries.map { it.track } }
    SimpleTrackCollectionScreen(
        title = "Terakhir Diputar",
        subtitle = "${entries.size} lagu di riwayat",
        emptyMessage = "Belum ada lagu yang diputar.",
        tracks = tracks,
        currentTrackId = currentTrackId,
        isPlaying = isPlaying,
        favoriteIds = favoriteIds,
        downloadedIds = downloadedIds,
        downloadsMap = downloadsMap,
        onBack = onBack,
        onPlayAll = onPlayAll,
        onToggleFavorite = onToggleFavorite,
        onMoreTrack = onMoreTrack,
        onAddToQueue = onAddToQueue
    )
}
