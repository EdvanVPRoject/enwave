package com.enwave.music.ui.screens

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode as AnimRepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enwave.music.data.RemoteSyncSnapshot
import com.enwave.music.model.AudioQuality
import com.enwave.music.model.EQ_FREQUENCIES
import com.enwave.music.model.EQ_PRESETS
import com.enwave.music.model.EqSettings
import com.enwave.music.model.PlaybackState
import com.enwave.music.model.RepeatMode
import com.enwave.music.model.SleepTimerOption
import com.enwave.music.model.TrackItem
import com.enwave.music.ui.components.QualityBadgeChip
import com.enwave.music.ui.components.TrackArtwork
import com.enwave.music.ui.components.formatDurationMs
import com.enwave.music.ui.theme.EnwaveColors
import kotlin.math.abs
import kotlin.math.sin

@Composable
fun NowPlayingScreen(
    state: PlaybackState,
    preferredQuality: AudioQuality,
    isFavorite: Boolean,
    isDownloaded: Boolean,
    remoteSync: RemoteSyncSnapshot,
    onCollapse: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onSeek: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onToggleFavorite: (TrackItem) -> Unit,
    onDownloadTrack: (TrackItem) -> Unit,
    onOpenPlaylistPicker: (TrackItem) -> Unit,
    onMoreTrack: (TrackItem) -> Unit,
    onAdjustLyricOffset: (Long) -> Unit,
    onResetLyricOffset: () -> Unit,
    onJumpToQueueIndex: (Int) -> Unit,
    onRemoveFromQueue: (Int) -> Unit,
    onClearUpcoming: () -> Unit,
    onToggleAutoPlay: (Boolean) -> Unit,
    onSelectQuality: (AudioQuality) -> Unit,
    onApplyEq: (EqSettings) -> Unit,
    onSelectSleepTimer: (SleepTimerOption) -> Unit,
    onHandoffDevice: (String) -> Unit
) {
    val track = state.currentTrack
    var selectedTab by remember { mutableIntStateOf(0) } // 0 = Lirik, 1 = Berikutnya, 2 = EQ & Audio
    var isDraggingSlider by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }

    val duration = state.durationMs.coerceAtLeast(1L)
    val liveFraction = (state.positionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
    val displayPosMs = if (isDraggingSlider) (dragFraction * duration).toLong() else state.positionMs

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    listOf(Color(0xFF0A1D13), Color(0xFF050507), EnwaveColors.Background)
                )
            )
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // Top Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(onClick = onCollapse) {
                Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Tutup", tint = EnwaveColors.TextPrimary, modifier = Modifier.size(30.dp))
            }
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    text = "SEDANG DIPUTAR",
                    color = EnwaveColors.TextSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.2.sp
                )
                if (track != null) {
                    Spacer(Modifier.height(2.dp))
                    QualityBadgeChip(label = track.qualityBadgeLabel(), highlight = true)
                }
            }
            IconButton(onClick = { track?.let(onMoreTrack) }) {
                Icon(Icons.Rounded.MoreVert, contentDescription = "Opsi", tint = EnwaveColors.TextPrimary)
            }
        }

        if (track == null) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Belum ada lagu yang diputar", color = EnwaveColors.TextSecondary)
            }
            return
        }

        // Compact Top Player Card (keeps artwork, controls & tabs harmoniously balanced on phone)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Artwork + Track info compact header row when on Lyrics/Queue/EQ, larger hero art only if desired
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TrackArtwork(url = track.artworkUrl, size = 86.dp, cornerRadius = 18.dp)
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        color = EnwaveColors.TextPrimary,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 2,
                        lineHeight = 23.sp,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = track.artist,
                        color = EnwaveColors.TextSecondary,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { onToggleFavorite(track) }, modifier = Modifier.size(34.dp)) {
                            Icon(
                                imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                contentDescription = "Suka",
                                tint = if (isFavorite) EnwaveColors.Rose else EnwaveColors.TextSecondary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        if (isDownloaded) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = "Tersimpan Offline",
                                tint = EnwaveColors.Emerald,
                                modifier = Modifier.padding(horizontal = 6.dp).size(19.dp)
                            )
                        } else if (com.enwave.music.data.OfflineDownloadManager.isTrackDownloadable(track)) {
                            IconButton(onClick = { onDownloadTrack(track) }, modifier = Modifier.size(34.dp)) {
                                Icon(Icons.Rounded.Download, contentDescription = "Unduh ke Download/ENWave", tint = EnwaveColors.TextSecondary, modifier = Modifier.size(20.dp))
                            }
                        }
                        IconButton(onClick = { onOpenPlaylistPicker(track) }, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = "Playlist", tint = EnwaveColors.TextSecondary, modifier = Modifier.size(21.dp))
                        }
                    }
                }
            }

            // Seek Slider & Mono Timestamps
            Slider(
                value = if (isDraggingSlider) dragFraction else liveFraction,
                onValueChange = {
                    isDraggingSlider = true
                    dragFraction = it
                },
                onValueChangeFinished = {
                    isDraggingSlider = false
                    onSeek((dragFraction * duration).toLong())
                },
                enabled = !track.isLive && state.durationMs > 0L,
                colors = SliderDefaults.colors(
                    thumbColor = Color.White,
                    activeTrackColor = EnwaveColors.Accent,
                    inactiveTrackColor = EnwaveColors.SurfaceHigh
                ),
                modifier = Modifier.fillMaxWidth().height(28.dp)
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = formatDurationMs(displayPosMs).ifEmpty { "0:00" },
                    color = EnwaveColors.TextSecondary,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
                Text(
                    text = if (track.isLive) "LIVE" else formatDurationMs(state.durationMs).ifEmpty { "0:00" },
                    color = EnwaveColors.TextMuted,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace
                )
            }

            // Transport Controls
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                IconButton(onClick = onToggleShuffle) {
                    Icon(
                        imageVector = Icons.Rounded.Shuffle,
                        contentDescription = "Acak",
                        tint = if (state.shuffleEnabled) EnwaveColors.Emerald else EnwaveColors.TextMuted,
                        modifier = Modifier.size(22.dp)
                    )
                }
                IconButton(onClick = onPrev, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.SkipPrevious, contentDescription = "Sebelumnya", tint = EnwaveColors.TextPrimary, modifier = Modifier.size(34.dp))
                }
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(EnwaveColors.Accent)
                        .clickable(onClick = onTogglePlayPause),
                    contentAlignment = Alignment.Center
                ) {
                    if (state.isBuffering) {
                        CircularProgressIndicator(color = Color.Black, strokeWidth = 2.5.dp, modifier = Modifier.size(26.dp))
                    } else {
                        Icon(
                            imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (state.isPlaying) "Jeda" else "Putar",
                            tint = Color.Black,
                            modifier = Modifier.size(34.dp)
                        )
                    }
                }
                IconButton(onClick = onNext, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = "Berikutnya", tint = EnwaveColors.TextPrimary, modifier = Modifier.size(34.dp))
                }
                IconButton(onClick = onCycleRepeat) {
                    val icon = if (state.repeatMode == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat
                    val tint = if (state.repeatMode == RepeatMode.OFF) EnwaveColors.TextMuted else EnwaveColors.Emerald
                    Icon(icon, contentDescription = "Ulangi", tint = tint, modifier = Modifier.size(22.dp))
                }
            }

            // Optional Desktop Handoff Strip (ONLY shown when connected to LAN Desktop!)
            if (remoteSync.connected && remoteSync.devices.size > 1) {
                LazyRow(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(remoteSync.devices, key = { it.id }) { dev ->
                        val active = dev.id == remoteSync.activeOutputDeviceId
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .background(if (active) EnwaveColors.Accent.copy(alpha = 0.2f) else EnwaveColors.SurfaceElevated)
                                .border(1.dp, if (active) EnwaveColors.Accent else EnwaveColors.Border, RoundedCornerShape(16.dp))
                                .clickable { onHandoffDevice(dev.id) }
                                .padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(Icons.Rounded.Devices, contentDescription = null, tint = if (active) EnwaveColors.Emerald else EnwaveColors.TextSecondary, modifier = Modifier.size(14.dp))
                            Text(dev.name, color = if (active) EnwaveColors.Emerald else EnwaveColors.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }

            // 3 Segmented Tabs: Lirik | Berikutnya | EQ & Audio
            val tabs = listOf("Lirik", "Berikutnya", "EQ & Audio")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(EnwaveColors.Surface)
                    .border(1.dp, EnwaveColors.Border, RoundedCornerShape(12.dp))
                    .padding(3.dp)
            ) {
                tabs.forEachIndexed { idx, label ->
                    val selected = selectedTab == idx
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (selected) EnwaveColors.SurfaceHigh else Color.Transparent)
                            .clickable { selectedTab = idx }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            color = if (selected) EnwaveColors.TextPrimary else EnwaveColors.TextSecondary,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // Tab Panel Body
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 16.dp)
                .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                .background(EnwaveColors.Surface)
                .border(1.dp, EnwaveColors.Border, RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
        ) {
            when (selectedTab) {
                0 -> LyricsTabPanel(
                    state = state,
                    track = track,
                    onSeek = onSeek,
                    onAdjustOffset = onAdjustLyricOffset,
                    onResetOffset = onResetLyricOffset
                )
                1 -> QueueTabPanel(
                    state = state,
                    onJumpToIndex = onJumpToQueueIndex,
                    onRemoveIndex = onRemoveFromQueue,
                    onClearUpcoming = onClearUpcoming,
                    onToggleAutoPlay = onToggleAutoPlay
                )
                else -> EqAndAudioTabPanel(
                    state = state,
                    preferredQuality = preferredQuality,
                    onSelectQuality = onSelectQuality,
                    onApplyEq = onApplyEq,
                    onSelectSleepTimer = onSelectSleepTimer,
                    onToggleAutoPlay = onToggleAutoPlay
                )
            }
        }
    }
}

@Composable
private fun LyricsTabPanel(
    state: PlaybackState,
    track: TrackItem,
    onSeek: (Long) -> Unit,
    onAdjustOffset: (Long) -> Unit,
    onResetOffset: () -> Unit
) {
    val listState = rememberLazyListState()

    LaunchedEffect(state.activeLyricIndex) {
        if (state.activeLyricIndex >= 0 && state.lyricLines.isNotEmpty()) {
            val target = (state.activeLyricIndex - 2).coerceAtLeast(0)
            listState.animateScrollToItem(target)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Centered Song Title & Artist Header + Inline Sync Offset Adjuster
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = track.title,
                color = EnwaveColors.TextPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = track.artist,
                color = EnwaveColors.TextSecondary,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            if (state.lyricLines.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                val offsetSec = state.lyricOffsetMs / 1000.0
                val offsetLabel = if (state.lyricOffsetMs == 0L) "Sinkron"
                else String.format("%+.1fd", offsetSec)

                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(EnwaveColors.SurfaceElevated)
                        .border(1.dp, EnwaveColors.Border, RoundedCornerShape(18.dp))
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "-0.5d",
                        color = EnwaveColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onAdjustOffset(-500L) }
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                    Text(
                        text = offsetLabel,
                        color = if (state.lyricOffsetMs == 0L) EnwaveColors.Emerald else EnwaveColors.Amber,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .clickable(onClick = onResetOffset)
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                    Text(
                        text = "+0.5d",
                        color = EnwaveColors.TextSecondary,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onAdjustOffset(500L) }
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
        }

        when {
            state.lyricsLoading -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = EnwaveColors.Accent, modifier = Modifier.size(26.dp))
                }
            }
            state.lyricLines.isNotEmpty() -> {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    itemsIndexed(state.lyricLines, key = { idx, line -> "${idx}_${line.startMs}" }) { idx, line ->
                        val isActive = idx == state.activeLyricIndex
                        val isPast = idx < state.activeLyricIndex

                        if (isActive && line.words.isNotEmpty()) {
                            val activeWord = state.activeWordIndex.coerceIn(0, line.words.lastIndex)
                            val annotated = buildAnnotatedString {
                                line.words.forEachIndexed { wIdx, word ->
                                    val style = when {
                                        wIdx == activeWord -> SpanStyle(
                                            color = EnwaveColors.Emerald,
                                            fontWeight = FontWeight.ExtraBold
                                        )
                                        wIdx < activeWord -> SpanStyle(
                                            color = Color(0xFFE4E4E7),
                                            fontWeight = FontWeight.Bold
                                        )
                                        else -> SpanStyle(
                                            color = Color(0xFF9CA3AF),
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                    withStyle(style) { append(word.text) }
                                    if (wIdx < line.words.lastIndex) append(" ")
                                }
                            }
                            Text(
                                text = annotated,
                                fontSize = 21.sp,
                                lineHeight = 29.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { onSeek((line.startMs - state.lyricOffsetMs).coerceAtLeast(0L)) }
                                    .padding(vertical = 4.dp)
                            )
                        } else {
                            Text(
                                text = line.text,
                                color = if (isPast) EnwaveColors.TextMuted.copy(alpha = 0.72f) else EnwaveColors.TextSecondary.copy(alpha = 0.7f),
                                fontSize = 16.sp,
                                lineHeight = 23.sp,
                                fontWeight = FontWeight.Medium,
                                textAlign = TextAlign.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { onSeek((line.startMs - state.lyricOffsetMs).coerceAtLeast(0L)) }
                                    .padding(vertical = 3.dp)
                            )
                        }
                    }
                    item { Spacer(Modifier.height(64.dp)) }
                }
            }
            !state.plainLyrics.isNullOrBlank() -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(18.dp)
                ) {
                    item {
                        Text(
                            text = state.plainLyrics,
                            color = EnwaveColors.TextSecondary,
                            fontSize = 15.sp,
                            lineHeight = 24.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
            else -> {
                Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text(
                        text = if (track.isLive) "Lirik tidak tersedia untuk siaran radio langsung." else "Lirik belum tersedia untuk lagu ini.",
                        color = EnwaveColors.TextMuted,
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }
}

@Composable
private fun QueueTabPanel(
    state: PlaybackState,
    onJumpToIndex: (Int) -> Unit,
    onRemoveIndex: (Int) -> Unit,
    onClearUpcoming: () -> Unit,
    onToggleAutoPlay: (Boolean) -> Unit
) {
    val upcoming = state.upcomingTracks
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(EnwaveColors.SurfaceElevated)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = EnwaveColors.Emerald, modifier = Modifier.size(18.dp))
                    Column {
                        Text("Auto-Play Lagu Serupa", color = EnwaveColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Text(
                            if (state.isFetchingAutoPlay) "Menyiapkan lagu berikutnya…" else "Lanjut otomatis tanpa henti di latar belakang",
                            color = EnwaveColors.TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                }
                Switch(
                    checked = state.autoPlayEnabled,
                    onCheckedChange = onToggleAutoPlay,
                    colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = EnwaveColors.Accent)
                )
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Antrean Berikutnya (${upcoming.size})", color = EnwaveColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                if (upcoming.isNotEmpty()) {
                    Text(
                        text = "Kosongkan",
                        color = EnwaveColors.Rose,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onClearUpcoming)
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }

        if (upcoming.isEmpty()) {
            item {
                Box(modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp), contentAlignment = Alignment.Center) {
                    Text(
                        text = if (state.autoPlayEnabled) "Lagu serupa akan otomatis dimuat…" else "Antrean kosong",
                        color = EnwaveColors.TextMuted,
                        fontSize = 13.sp
                    )
                }
            }
        } else {
            itemsIndexed(upcoming, key = { relIdx, t -> "q_${relIdx}_${t.id}" }) { relIdx, t ->
                val absIdx = state.currentIndex + 1 + relIdx
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(EnwaveColors.SurfaceElevated)
                        .clickable { onJumpToIndex(absIdx) }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TrackArtwork(url = t.artworkUrl, size = 42.dp, cornerRadius = 8.dp)
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(t.title, color = EnwaveColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${t.artist} · ${t.qualityBadgeLabel()}", color = EnwaveColors.TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    IconButton(onClick = { onRemoveIndex(absIdx) }, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Rounded.Close, contentDescription = "Hapus", tint = EnwaveColors.TextMuted, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun EqAndAudioTabPanel(
    state: PlaybackState,
    preferredQuality: AudioQuality,
    onSelectQuality: (AudioQuality) -> Unit,
    onApplyEq: (EqSettings) -> Unit,
    onSelectSleepTimer: (SleepTimerOption) -> Unit,
    onToggleAutoPlay: (Boolean) -> Unit
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Live White Spectrum Visualizer
        item {
            LiveSpectrumVisualizer(isPlaying = state.isPlaying)
        }

        // 3-Tier Audio Quality Selector
        item {
            Text("Kualitas Audio", color = EnwaveColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AudioQuality.entries.forEach { q ->
                    val selected = preferredQuality == q
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) EnwaveColors.Accent.copy(alpha = 0.16f) else EnwaveColors.SurfaceElevated)
                            .border(1.dp, if (selected) EnwaveColors.Accent else EnwaveColors.Border, RoundedCornerShape(12.dp))
                            .clickable { onSelectQuality(q) }
                            .padding(vertical = 10.dp, horizontal = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = q.label,
                            color = if (selected) EnwaveColors.Emerald else EnwaveColors.TextPrimary,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = q.badge,
                            color = EnwaveColors.TextSecondary,
                            fontSize = 11.sp
                        )
                    }
                }
            }
        }

        // Sleep Timer
        item {
            val timerText = when {
                state.sleepTimerOption == SleepTimerOption.END_OF_TRACK -> "Berhenti di akhir lagu"
                state.sleepRemainingSec > 0 -> "Sisa ${state.sleepRemainingSec / 60}m ${state.sleepRemainingSec % 60}d"
                else -> "Nonaktif"
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Timer Tidur", color = EnwaveColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text(timerText, color = if (state.sleepTimerOption != SleepTimerOption.OFF) EnwaveColors.Emerald else EnwaveColors.TextMuted, fontSize = 12.sp)
            }
            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(SleepTimerOption.entries) { opt ->
                    val active = state.sleepTimerOption == opt
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (active) EnwaveColors.Accent else EnwaveColors.SurfaceElevated)
                            .border(1.dp, if (active) EnwaveColors.Accent else EnwaveColors.Border, RoundedCornerShape(18.dp))
                            .clickable { onSelectSleepTimer(opt) }
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                    ) {
                        Text(
                            text = opt.label,
                            color = if (active) Color.Black else EnwaveColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        // 10-Band Equalizer Presets & Sliders
        item {
            Text("Equalizer (${state.eqSettings.presetName})", color = EnwaveColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(EQ_PRESETS) { preset ->
                    val active = state.eqSettings.presetName == preset.name
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (active) EnwaveColors.Accent else EnwaveColors.SurfaceElevated)
                            .border(1.dp, if (active) EnwaveColors.Accent else EnwaveColors.Border, RoundedCornerShape(18.dp))
                            .clickable { onApplyEq(EqSettings(preset.name, preset.bandsDb)) }
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                    ) {
                        Text(
                            text = preset.name,
                            color = if (active) Color.Black else EnwaveColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                EQ_FREQUENCIES.forEachIndexed { idx, freq ->
                    val dbVal = state.eqSettings.bandsDb.getOrElse(idx) { 0f }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = freq,
                            color = EnwaveColors.TextSecondary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.width(34.dp)
                        )
                        Slider(
                            value = dbVal,
                            onValueChange = { newVal ->
                                val updated = state.eqSettings.bandsDb.toMutableList()
                                if (idx in updated.indices) updated[idx] = newVal
                                onApplyEq(EqSettings("Kustom", updated))
                            },
                            valueRange = -10f..10f,
                            colors = SliderDefaults.colors(
                                thumbColor = Color.White,
                                activeTrackColor = EnwaveColors.Accent,
                                inactiveTrackColor = EnwaveColors.SurfaceHigh
                            ),
                            modifier = Modifier.weight(1f).height(26.dp)
                        )
                        Text(
                            text = String.format("%+.0f", dbVal),
                            color = EnwaveColors.TextMuted,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            textAlign = TextAlign.End,
                            modifier = Modifier.width(28.dp)
                        )
                    }
                }
            }
        }

        // Auto-Play quick toggle
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Auto-Play Lagu Serupa", color = EnwaveColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Switch(
                    checked = state.autoPlayEnabled,
                    onCheckedChange = onToggleAutoPlay,
                    colors = SwitchDefaults.colors(checkedThumbColor = Color.Black, checkedTrackColor = EnwaveColors.Accent)
                )
            }
        }
    }
}

@Composable
private fun LiveSpectrumVisualizer(isPlaying: Boolean) {
    val phase = if (isPlaying) {
        val transition = rememberInfiniteTransition(label = "eqWave")
        val animated by transition.animateFloat(
            initialValue = 0f,
            targetValue = (Math.PI * 2).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1200, easing = LinearEasing),
                repeatMode = AnimRepeatMode.Restart
            ),
            label = "phase"
        )
        animated
    } else {
        0f
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(42.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(EnwaveColors.SurfaceElevated)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        val barCount = 18
        for (i in 0 until barCount) {
            val hFraction = if (isPlaying) {
                (0.25f + 0.75f * abs(sin(phase + i * 0.65f))).coerceIn(0.18f, 1f)
            } else {
                0.2f
            }
            Box(
                modifier = Modifier
                    .width(4.dp)
                    .height((26f * hFraction).dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(if (isPlaying) Color.White.copy(alpha = 0.9f) else EnwaveColors.TextMuted.copy(alpha = 0.5f))
            )
        }
    }
}
