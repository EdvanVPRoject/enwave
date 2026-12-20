package com.enwave.music.ui.components

import android.content.Intent
import android.provider.Settings
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PersonOff
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueuePlayNext
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.ThumbDownOffAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enwave.music.ui.screens.NowPlayingLogic
import kotlin.math.abs
import kotlin.math.roundToInt
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import com.enwave.music.R
import com.enwave.music.data.RemoteSyncSnapshot
import com.enwave.music.model.AppSettings
import com.enwave.music.model.AudioQuality
import com.enwave.music.model.DownloadProgress
import com.enwave.music.model.DownloadStatus
import com.enwave.music.model.PlaybackState
import com.enwave.music.model.PlaylistSummary
import com.enwave.music.model.TrackItem
import com.enwave.music.ui.theme.EnwaveColors

fun formatDurationMs(ms: Long?): String {
    if (ms == null || ms <= 0L) return ""
    val totalSec = ms / 1000L
    val hr = totalSec / 3600L
    val min = (totalSec % 3600L) / 60L
    val sec = totalSec % 60L
    return if (hr > 0L) String.format("%d:%02d:%02d", hr, min, sec)
    else String.format("%d:%02d", min, sec)
}

@DrawableRes
fun catalogCoverDrawable(resName: String): Int = when (resName) {
    "cover_viral_id" -> R.drawable.cover_viral_id
    "cover_viral_global" -> R.drawable.cover_viral_global
    "cover_viral_social" -> R.drawable.cover_viral_social
    "cover_indie_id" -> R.drawable.cover_indie_id
    else -> R.drawable.cover_viral_id
}

@Composable
fun TrackArtwork(
    url: String?,
    size: Dp,
    cornerRadius: Dp = 10.dp,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(cornerRadius)
    val fallback = @Composable {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.linearGradient(
                        listOf(Color(0xFF1B1B1F), Color(0xFF0D0D10))
                    )
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = EnwaveColors.StatusHighlight.copy(alpha = 0.85f),
                modifier = Modifier.size((size.value * 0.44f).coerceIn(18f, 64f).dp)
            )
        }
    }

    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(EnwaveColors.SurfaceElevated)
    ) {
        if (url.isNullOrBlank()) {
            fallback()
        } else {
            SubcomposeAsyncImage(
                model = ImageRequest.Builder(LocalContext.current)
                    .data(url)
                    .crossfade(true)
                    .build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                loading = { fallback() },
                error = { fallback() }
            )
        }
    }
}

@Composable
fun LocalCoverImage(
    resName: String,
    modifier: Modifier = Modifier
) {
    Image(
        painter = painterResource(id = catalogCoverDrawable(resName)),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = modifier
    )
}

@Composable
fun QualityBadgeChip(
    label: String,
    highlight: Boolean = false
) {
    val isLossless = label.contains("FLAC", ignoreCase = true) || label.contains("Offline", ignoreCase = true)
    val bg = when {
        isLossless -> EnwaveColors.Accent.copy(alpha = 0.16f)
        highlight -> EnwaveColors.SurfaceHigh
        else -> EnwaveColors.SurfaceElevated
    }
    val fg = when {
        isLossless -> EnwaveColors.StatusHighlight
        else -> EnwaveColors.TextSecondary
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(bg)
            .padding(horizontal = 6.dp, vertical = 2.dp)
    ) {
        Text(
            text = label,
            color = fg,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
fun TrackRow(
    track: TrackItem,
    isCurrentTrack: Boolean,
    isPlaying: Boolean,
    isFavorite: Boolean,
    isDownloaded: Boolean,
    downloadProgress: DownloadProgress? = null,
    onClick: () -> Unit,
    onFavoriteClick: () -> Unit,
    onMoreClick: () -> Unit,
    onSwipeToQueue: (() -> Unit)? = null,
    trailingExtra: (@Composable () -> Unit)? = null
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    var dragOffsetPx by remember(track.id) { mutableFloatStateOf(0f) }
    val maxVisualOffsetPx = with(density) { 64.dp.toPx() }

    val swipeModifier = if (onSwipeToQueue != null) {
        Modifier.pointerInput(track.id, onSwipeToQueue) {
            var totalDx = 0f
            var startXFraction = 0.5f
            detectHorizontalDragGestures(
                onDragStart = { offset ->
                    totalDx = 0f
                    startXFraction = if (size.width > 0) offset.x / size.width.toFloat() else 0.5f
                },
                onHorizontalDrag = { _, dragAmount ->
                    totalDx += dragAmount
                    dragOffsetPx = totalDx.coerceIn(-maxVisualOffsetPx, maxVisualOffsetPx)
                },
                onDragCancel = {
                    totalDx = 0f
                    dragOffsetPx = 0f
                },
                onDragEnd = {
                    val triggered = NowPlayingLogic.shouldTriggerTrackRowSwipeToQueue(
                        dragDxPx = totalDx,
                        dragDyPx = 0f,
                        density = density.density,
                        startXFraction = startXFraction
                    )
                    totalDx = 0f
                    dragOffsetPx = 0f
                    if (triggered) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onSwipeToQueue()
                    }
                }
            )
        }
    } else {
        Modifier
    }

    Box(modifier = Modifier.fillMaxWidth()) {
        if (onSwipeToQueue != null && abs(dragOffsetPx) > 8f) {
            Row(
                modifier = Modifier
                    .matchParentSize()
                    .background(EnwaveColors.SurfaceElevated)
                    .padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (dragOffsetPx >= 0f) Arrangement.Start else Arrangement.End
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.QueueMusic,
                    contentDescription = null,
                    tint = EnwaveColors.TextPrimary,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "Antrean",
                    color = EnwaveColors.TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .offset { IntOffset(dragOffsetPx.roundToInt(), 0) }
                .then(swipeModifier)
                .clickable(onClick = onClick)
                .background(if (isCurrentTrack) EnwaveColors.Accent.copy(alpha = 0.08f) else EnwaveColors.Background)
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
        Box {
            TrackArtwork(url = track.artworkUrl, size = 50.dp, cornerRadius = 10.dp)
            if (isCurrentTrack) {
                Box(
                    modifier = Modifier
                        .size(50.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.Black.copy(alpha = 0.55f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Rounded.GraphicEq else Icons.Rounded.Pause,
                        contentDescription = null,
                        tint = EnwaveColors.StatusHighlight,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }

        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = track.title,
                color = if (isCurrentTrack) EnwaveColors.StatusHighlight else EnwaveColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = if (isCurrentTrack) FontWeight.Bold else FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(3.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (isDownloaded) {
                    Icon(
                        imageVector = Icons.Rounded.CheckCircle,
                        contentDescription = "Offline",
                        tint = EnwaveColors.StatusHighlight,
                        modifier = Modifier.size(13.dp)
                    )
                }
                Text(
                    text = track.artist,
                    color = EnwaveColors.TextSecondary,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                QualityBadgeChip(label = track.qualityBadgeLabel())
                val dur = formatDurationMs(track.durationMs)
                if (dur.isNotEmpty()) {
                    Text(
                        text = dur,
                        color = EnwaveColors.TextMuted,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
            if (downloadProgress != null && downloadProgress.status == DownloadStatus.DOWNLOADING) {
                Spacer(Modifier.height(4.dp))
                LinearProgressIndicator(
                    progress = { downloadProgress.fraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp)),
                    color = EnwaveColors.StatusHighlight,
                    trackColor = EnwaveColors.SurfaceHigh
                )
            }
        }

        trailingExtra?.invoke()

        IconButton(onClick = onFavoriteClick, modifier = Modifier.size(48.dp)) {
            Icon(
                imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                contentDescription = "Suka",
                tint = if (isFavorite) EnwaveColors.Rose else EnwaveColors.TextMuted,
                modifier = Modifier.size(20.dp)
            )
        }
        IconButton(onClick = onMoreClick, modifier = Modifier.size(48.dp)) {
            Icon(
                imageVector = Icons.Rounded.MoreVert,
                contentDescription = "Opsi",
                tint = EnwaveColors.TextSecondary,
                modifier = Modifier.size(20.dp)
            )
        }
        }
    }
}

@Composable
fun MiniPlayerBar(
    state: PlaybackState,
    isFavorite: Boolean,
    onExpand: () -> Unit,
    onToggleFavorite: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier
) {
    val track = state.currentTrack ?: return
    val progress = if (state.durationMs > 0L) {
        (state.positionMs.toFloat() / state.durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f

    val activeLyric = state.lyricLines.getOrNull(state.activeLyricIndex)?.text
    val subLine = if (state.isPlaying && !activeLyric.isNullOrBlank()) activeLyric else track.artist

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(EnwaveColors.SurfaceElevated)
            .border(1.dp, EnwaveColors.Border, RoundedCornerShape(16.dp))
            .clickable(onClick = onExpand)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            TrackArtwork(url = track.artworkUrl, size = 44.dp, cornerRadius = 10.dp)
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    color = EnwaveColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = listOfNotNull(state.playbackQuality, subLine).joinToString(" · "),
                    color = if (state.isPlaying && !activeLyric.isNullOrBlank()) EnwaveColors.StatusHighlight else EnwaveColors.TextSecondary,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onToggleFavorite, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                    contentDescription = "Suka",
                    tint = if (isFavorite) EnwaveColors.Rose else EnwaveColors.TextSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
            IconButton(
                onClick = onPlayPause,
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(EnwaveColors.Accent)
            ) {
                if (state.isBuffering) {
                    CircularProgressIndicator(
                        color = EnwaveColors.OnAccent,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(20.dp)
                    )
                } else {
                    Icon(
                        imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (state.isPlaying) "Jeda" else "Putar",
                        tint = EnwaveColors.OnAccent,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
            IconButton(onClick = onNext, modifier = Modifier.size(48.dp)) {
                Icon(
                    imageVector = Icons.Rounded.SkipNext,
                    contentDescription = "Berikutnya",
                    tint = EnwaveColors.TextPrimary,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier
                .fillMaxWidth()
                .height(2.5.dp),
            color = if (state.isPlaying) EnwaveColors.Accent else EnwaveColors.Amber,
            trackColor = EnwaveColors.SurfaceHigh
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrackActionSheet(
    track: TrackItem,
    isFavorite: Boolean,
    isDownloaded: Boolean,
    onDismiss: () -> Unit,
    onPlayNext: () -> Unit,
    onAddToQueue: () -> Unit,
    onToggleFavorite: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onDownloadOrDelete: () -> Unit,
    onStartTrackRadio: (() -> Unit)? = null,
    onStartArtistRadio: (() -> Unit)? = null,
    onLessLikeThis: (() -> Unit)? = null,
    onLessArtist: (() -> Unit)? = null,
    onBlockTrack: (() -> Unit)? = null
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = EnwaveColors.Surface,
        contentColor = EnwaveColors.TextPrimary
    ) {
        Column(modifier = Modifier.padding(bottom = 28.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TrackArtwork(url = track.artworkUrl, size = 52.dp, cornerRadius = 10.dp)
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(track.title, color = EnwaveColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${track.artist} · ${track.qualityBadgeLabel()}", color = EnwaveColors.TextSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            HorizontalDivider(color = EnwaveColors.Border, modifier = Modifier.padding(vertical = 8.dp))

            ActionSheetItem(Icons.Rounded.QueuePlayNext, "Putar Berikutnya") {
                onPlayNext(); onDismiss()
            }
            ActionSheetItem(Icons.AutoMirrored.Rounded.QueueMusic, "Tambah ke Antrean") {
                onAddToQueue(); onDismiss()
            }
            if (!track.isLive && onStartTrackRadio != null) {
                ActionSheetItem(Icons.Rounded.Radio, "Radio Lagu") {
                    onStartTrackRadio(); onDismiss()
                }
            }
            if (!track.isLive && onStartArtistRadio != null) {
                ActionSheetItem(Icons.Rounded.GraphicEq, "Radio Artis · ${track.artist}") {
                    onStartArtistRadio(); onDismiss()
                }
            }
            ActionSheetItem(
                if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                if (isFavorite) "Hapus dari Lagu Disukai" else "Tambahkan ke Lagu Disukai",
                tint = if (isFavorite) EnwaveColors.Rose else EnwaveColors.TextPrimary
            ) {
                onToggleFavorite(); onDismiss()
            }
            ActionSheetItem(Icons.AutoMirrored.Rounded.PlaylistAdd, "Tambahkan ke Playlist") {
                onAddToPlaylist()
            }
            if (isDownloaded) {
                ActionSheetItem(Icons.Rounded.DeleteOutline, "Hapus Unduhan Offline", tint = EnwaveColors.Rose) {
                    onDownloadOrDelete(); onDismiss()
                }
            } else if (com.enwave.music.data.OfflineDownloadManager.isTrackDownloadable(track)) {
                ActionSheetItem(Icons.Rounded.Download, "Unduh ke Download/ENWave", tint = EnwaveColors.StatusHighlight) {
                    onDownloadOrDelete(); onDismiss()
                }
            }
            if (onLessLikeThis != null && !track.isLive) {
                ActionSheetItem(Icons.Rounded.ThumbDownOffAlt, "Kurangi lagu seperti ini", tint = EnwaveColors.TextSecondary) {
                    onLessLikeThis(); onDismiss()
                }
            }
            if (onLessArtist != null && !track.isLive) {
                ActionSheetItem(Icons.Rounded.PersonOff, "Kurangi artis ini", tint = EnwaveColors.TextSecondary) {
                    onLessArtist(); onDismiss()
                }
            }
            if (onBlockTrack != null) {
                ActionSheetItem(Icons.Rounded.Block, "Jangan putar lagi", tint = EnwaveColors.Rose) {
                    onBlockTrack(); onDismiss()
                }
            }
        }
    }
}

@Composable
private fun ActionSheetItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color = EnwaveColors.TextPrimary,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(16.dp))
        Text(label, color = tint, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun PlaylistPickerDialog(
    track: TrackItem,
    playlists: List<PlaylistSummary>,
    onDismiss: () -> Unit,
    onSelectPlaylist: (String) -> Unit,
    onCreateAndAdd: (String) -> Unit
) {
    var newName by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = EnwaveColors.SurfaceElevated,
        title = {
            Text("Tambahkan ke Playlist", color = EnwaveColors.TextPrimary, fontWeight = FontWeight.Bold)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(track.title, color = EnwaveColors.TextSecondary, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        placeholder = { Text("Nama playlist baru", color = EnwaveColors.TextMuted, fontSize = 13.sp) },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = EnwaveColors.Accent,
                            unfocusedBorderColor = EnwaveColors.Border,
                            focusedTextColor = EnwaveColors.TextPrimary,
                            unfocusedTextColor = EnwaveColors.TextPrimary
                        )
                    )
                    Button(
                        onClick = {
                            if (newName.isNotBlank()) {
                                onCreateAndAdd(newName.trim())
                                onDismiss()
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = EnwaveColors.Accent, contentColor = EnwaveColors.OnAccent)
                    ) {
                        Text("Buat", fontWeight = FontWeight.Bold)
                    }
                }
                if (playlists.isNotEmpty()) {
                    HorizontalDivider(color = EnwaveColors.Border)
                    LazyColumn(modifier = Modifier.height(180.dp)) {
                        items(playlists, key = { it.id }) { pl ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onSelectPlaylist(pl.id)
                                        onDismiss()
                                    }
                                    .padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                TrackArtwork(url = pl.coverUrl, size = 38.dp, cornerRadius = 8.dp)
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    Text(pl.name, color = EnwaveColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                    Text("${pl.trackCount} lagu", color = EnwaveColors.TextSecondary, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Tutup", color = EnwaveColors.TextSecondary)
            }
        }
    )
}

@Composable
fun SettingsDialog(
    settings: AppSettings,
    remoteSync: RemoteSyncSnapshot,
    temporaryCacheBytes: Long = 0L,
    onDismiss: () -> Unit,
    onSave: (AppSettings) -> Unit,
    onHandoff: (String) -> Unit,
    onClearTemporaryCache: () -> Unit = {},
    onExportLibraryJson: ((String) -> Unit) -> Unit = {},
    onImportLibraryJson: (String, (String) -> Unit) -> Unit = { _, _ -> }
) {
    val context = LocalContext.current
    var deviceName by remember(settings) { mutableStateOf(settings.deviceName) }
    var quality by remember(settings) { mutableStateOf(settings.preferredQuality) }
    var syncUrl by remember(settings) { mutableStateOf(settings.desktopSyncUrl) }
    var autoPlay by remember(settings) { mutableStateOf(settings.autoPlayEnabled) }
    var showImportField by remember { mutableStateOf(false) }
    var importJsonText by remember { mutableStateOf("") }
    var backupStatusText by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = EnwaveColors.SurfaceElevated,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Pengaturan", color = EnwaveColors.TextPrimary, fontWeight = FontWeight.Bold)
                IconButton(onClick = onDismiss, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = "Tutup", tint = EnwaveColors.TextSecondary)
                }
            }
        },
        text = {
            LazyColumn(
                modifier = Modifier.height(430.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item {
                    Text("Kualitas Audio Default", color = EnwaveColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Spacer(Modifier.height(6.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        AudioQuality.entries.forEach { q ->
                            val selected = quality == q
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) EnwaveColors.Accent.copy(alpha = 0.16f) else EnwaveColors.Surface)
                                    .border(
                                        1.dp,
                                        if (selected) EnwaveColors.Accent else EnwaveColors.Border,
                                        RoundedCornerShape(10.dp)
                                    )
                                    .clickable { quality = q }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        q.label,
                                        color = if (selected) EnwaveColors.StatusHighlight else EnwaveColors.TextPrimary,
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 14.sp
                                    )
                                    Text(q.subtitle, color = EnwaveColors.TextSecondary, fontSize = 11.sp)
                                }
                                if (selected) {
                                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = EnwaveColors.StatusHighlight, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }

                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Auto-Play Lagu Serupa", color = EnwaveColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                            Text("Lanjut otomatis lagu senada di latar belakang", color = EnwaveColors.TextSecondary, fontSize = 12.sp)
                        }
                        Switch(
                            checked = autoPlay,
                            onCheckedChange = { autoPlay = it },
                            colors = SwitchDefaults.colors(checkedThumbColor = EnwaveColors.OnAccent, checkedTrackColor = EnwaveColors.Accent)
                        )
                    }
                }

                item {
                    Text("Nama Perangkat", color = EnwaveColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Spacer(Modifier.height(4.dp))
                    OutlinedTextField(
                        value = deviceName,
                        onValueChange = { deviceName = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = EnwaveColors.Accent,
                            unfocusedBorderColor = EnwaveColors.Border,
                            focusedTextColor = EnwaveColors.TextPrimary,
                            unfocusedTextColor = EnwaveColors.TextPrimary
                        )
                    )
                }

                item {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.Devices, contentDescription = null, tint = if (remoteSync.connected) EnwaveColors.StatusHighlight else EnwaveColors.TextSecondary, modifier = Modifier.size(18.dp))
                        Text(
                            if (remoteSync.connected) "Terhubung ke Desktop" else "Sinkronisasi Desktop (LAN)",
                            color = if (remoteSync.connected) EnwaveColors.StatusHighlight else EnwaveColors.TextPrimary,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    OutlinedTextField(
                        value = syncUrl,
                        onValueChange = { syncUrl = it },
                        placeholder = { Text("Contoh: http://192.168.1.10:8787", color = EnwaveColors.TextMuted, fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = EnwaveColors.Accent,
                            unfocusedBorderColor = EnwaveColors.Border,
                            focusedTextColor = EnwaveColors.TextPrimary,
                            unfocusedTextColor = EnwaveColors.TextPrimary
                        )
                    )
                    if (remoteSync.connected && remoteSync.devices.size > 1) {
                        Spacer(Modifier.height(8.dp))
                        remoteSync.devices.forEach { dev ->
                            val isActive = dev.id == remoteSync.activeOutputDeviceId
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (isActive) EnwaveColors.Accent.copy(alpha = 0.14f) else EnwaveColors.Surface)
                                    .clickable { onHandoff(dev.id) }
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(dev.name, color = EnwaveColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                Text(
                                    if (isActive) "Aktif" else "Pindahkan",
                                    color = if (isActive) EnwaveColors.StatusHighlight else EnwaveColors.TextSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                        }
                    }
                }

                item {
                    // B6: Bounded Temporary Cache Controls (never deletes explicit offline downloads)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(EnwaveColors.Surface)
                            .border(1.dp, EnwaveColors.Border, RoundedCornerShape(10.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Cache Sementara", color = EnwaveColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                Text(
                                    "${com.enwave.music.data.BoundedCacheManager.formatBytesShort(temporaryCacheBytes)} • Unduhan offline tidak dihapus",
                                    color = EnwaveColors.TextSecondary,
                                    fontSize = 11.sp
                                )
                            }
                            TextButton(onClick = onClearTemporaryCache) {
                                Text("Bersihkan", color = EnwaveColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                            }
                        }
                    }
                }

                item {
                    // B6: Versioned JSON Library Export & Transactional Import
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(EnwaveColors.Surface)
                            .border(1.dp, EnwaveColors.Border, RoundedCornerShape(10.dp))
                            .padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Cadangan Pustaka (JSON v1)", color = EnwaveColors.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text(
                            "Ekspor playlist, favorit & preferensi tanpa token atau path lokal. Impor dijalankan transaksional.",
                            color = EnwaveColors.TextSecondary,
                            fontSize = 11.sp
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    onExportLibraryJson { json ->
                                        val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                        cm?.setPrimaryClip(android.content.ClipData.newPlainText("ENWave Library Backup v1", json))
                                        backupStatusText = "JSON v1 disalin (${json.length} karakter)"
                                    }
                                },
                                modifier = Modifier.weight(1f),
                                border = androidx.compose.foundation.BorderStroke(1.dp, EnwaveColors.Border)
                            ) {
                                Text("Ekspor JSON", color = EnwaveColors.TextPrimary, fontSize = 12.sp)
                            }
                            OutlinedButton(
                                onClick = { showImportField = !showImportField },
                                modifier = Modifier.weight(1f),
                                border = androidx.compose.foundation.BorderStroke(1.dp, EnwaveColors.Border)
                            ) {
                                Text(if (showImportField) "Tutup Impor" else "Impor JSON", color = EnwaveColors.TextPrimary, fontSize = 12.sp)
                            }
                        }
                        if (showImportField) {
                            OutlinedTextField(
                                value = importJsonText,
                                onValueChange = { importJsonText = it },
                                placeholder = { Text("Tempel JSON cadangan v1 di sini…", color = EnwaveColors.TextMuted, fontSize = 11.sp) },
                                maxLines = 4,
                                modifier = Modifier.fillMaxWidth(),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = EnwaveColors.Accent,
                                    unfocusedBorderColor = EnwaveColors.Border,
                                    focusedTextColor = EnwaveColors.TextPrimary,
                                    unfocusedTextColor = EnwaveColors.TextPrimary
                                )
                            )
                            Button(
                                onClick = {
                                    onImportLibraryJson(importJsonText) { status ->
                                        backupStatusText = status
                                        if (!status.startsWith("Impor dibatalkan")) {
                                            importJsonText = ""
                                            showImportField = false
                                        }
                                    }
                                },
                                enabled = importJsonText.isNotBlank(),
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.buttonColors(containerColor = EnwaveColors.Accent, contentColor = EnwaveColors.OnAccent)
                            ) {
                                Text("Validasi & Gabungkan", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                            }
                        }
                        backupStatusText?.let { msg ->
                            Text(msg, color = EnwaveColors.TextSecondary, fontSize = 11.sp)
                        }
                    }
                }

                item {
                    OutlinedButton(
                        onClick = {
                            try {
                                context.startActivity(
                                    Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            } catch (_: Throwable) {}
                        },
                        modifier = Modifier.fillMaxWidth(),
                        border = androidx.compose.foundation.BorderStroke(1.dp, EnwaveColors.Border)
                    ) {
                        Icon(Icons.Rounded.BatteryChargingFull, contentDescription = null, tint = EnwaveColors.StatusHighlight, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Izin Latar Belakang (Baterai)", color = EnwaveColors.TextPrimary, fontSize = 13.sp)
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        settings.copy(
                            deviceName = deviceName.trim().ifBlank { "ENWave Android" },
                            preferredQuality = quality,
                            desktopSyncUrl = syncUrl.trim(),
                            autoPlayEnabled = autoPlay
                        )
                    )
                    onDismiss()
                },
                colors = ButtonDefaults.buttonColors(containerColor = EnwaveColors.Accent, contentColor = EnwaveColors.OnAccent)
            ) {
                Text("Simpan", fontWeight = FontWeight.Bold)
            }
        }
    )
}
