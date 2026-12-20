package com.enwave.music.ui.screens

import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.DragInteraction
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
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.CenterFocusStrong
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
import androidx.compose.material.icons.rounded.Refresh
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enwave.music.data.RemoteSyncSnapshot
import com.enwave.music.model.AudioQuality
import com.enwave.music.model.EQ_FREQUENCIES
import com.enwave.music.model.EQ_PRESETS
import com.enwave.music.model.EqSettings
import com.enwave.music.model.NowPlayingMode
import com.enwave.music.model.PlaybackState
import com.enwave.music.model.QueueEntry
import com.enwave.music.model.QueueOrigin
import com.enwave.music.model.RecommendationMode
import com.enwave.music.model.RepeatMode
import com.enwave.music.model.ShuffleMode
import com.enwave.music.model.SleepTimerOption
import com.enwave.music.model.TrackItem
import com.enwave.music.ui.components.QualityBadgeChip
import com.enwave.music.ui.components.TrackArtwork
import com.enwave.music.ui.components.formatDurationMs
import com.enwave.music.ui.theme.EnwaveColors
import kotlinx.coroutines.launch

@Composable
fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        try {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            ) == 0f
        } catch (_: Throwable) {
            false
        }
    }
}

@Composable
fun NowPlayingScreen(
    state: PlaybackState,
    mode: NowPlayingMode,
    onSelectMode: (NowPlayingMode) -> Unit,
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
    onRemoveQueueEntry: (String) -> Unit,
    onClearUpcoming: () -> Unit,
    onToggleAutoPlay: (Boolean) -> Unit,
    onToggleCrossfade: (Boolean) -> Unit,
    onSelectCrossfadeSec: (Int) -> Unit = {},
    onToggleVolumeNormalization: (Boolean) -> Unit,
    onSelectRecommendationMode: (RecommendationMode) -> Unit,
    onReplaceAutoPlayEntry: (String) -> Unit,
    onSelectQuality: (AudioQuality) -> Unit,
    onApplyEq: (EqSettings) -> Unit,
    onSelectSleepTimer: (SleepTimerOption) -> Unit,
    onHandoffDevice: (String) -> Unit
) {
    val track = state.currentTrack
    var selectedTab by remember { mutableIntStateOf(1) } // 0 = Lirik, 1 = Berikutnya, 2 = EQ & Audio
    var isDraggingSlider by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }

    val reducedMotion = rememberReducedMotion()
    val transitionMs = NowPlayingLogic.transitionDurationMs(reducedMotion)
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current

    val duration = state.durationMs.coerceAtLeast(1L)
    val liveFraction = (state.positionMs.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
    val displayPosMs = if (isDraggingSlider) (dragFraction * duration).toLong() else state.positionMs

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(EnwaveColors.Background)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        if (track == null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onCollapse, modifier = Modifier.size(48.dp)) {
                    Icon(
                        Icons.Rounded.KeyboardArrowDown,
                        contentDescription = "Tutup pemutar",
                        tint = EnwaveColors.TextPrimary,
                        modifier = Modifier.size(30.dp)
                    )
                }
            }
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("Belum ada lagu yang diputar", color = EnwaveColors.TextSecondary)
            }
            return
        }

        // Top Bar: drag-down handle (never steals lyrics scroll or seek bar) + Mode switcher
        if (mode == NowPlayingMode.FOCUS) {
            FocusModeHeader(
                onExitFocus = { onSelectMode(NowPlayingMode.CLASSIC) },
                onCollapse = onCollapse,
                onMore = { onMoreTrack(track) }
            )
        } else {
            ClassicOrLyricsHeader(
                mode = mode,
                track = track,
                density = density.density,
                onSelectMode = onSelectMode,
                onCollapse = onCollapse,
                onMore = { onMoreTrack(track) }
            )
        }

        AnimatedContent(
            targetState = mode,
            transitionSpec = {
                fadeIn(animationSpec = tween(durationMillis = transitionMs)) togetherWith
                    fadeOut(animationSpec = tween(durationMillis = transitionMs))
            },
            label = "nowPlayingMode",
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) { activeMode ->
            when (activeMode) {
                NowPlayingMode.FOCUS -> {
                    FocusModeBody(
                        state = state,
                        track = track,
                        isFavorite = isFavorite,
                        screenWidthDp = screenWidthDp,
                        density = density.density,
                        isDraggingSlider = isDraggingSlider,
                        dragFraction = dragFraction,
                        liveFraction = liveFraction,
                        displayPosMs = displayPosMs,
                        duration = duration,
                        onDragStartOrChange = { frac ->
                            isDraggingSlider = true
                            dragFraction = frac
                        },
                        onDragEnd = {
                            isDraggingSlider = false
                            onSeek((dragFraction * duration).toLong())
                        },
                        onTogglePlayPause = onTogglePlayPause,
                        onPrev = onPrev,
                        onNext = onNext,
                        onCollapse = onCollapse,
                        onToggleFavorite = { onToggleFavorite(track) },
                        onMoreTrack = { onMoreTrack(track) },
                        onSelectLyricsMode = { onSelectMode(NowPlayingMode.LYRICS) },
                        onHaptic = { type -> haptic.performHapticFeedback(type) }
                    )
                }

                NowPlayingMode.LYRICS -> {
                    LyricsFullModeBody(
                        state = state,
                        track = track,
                        isFavorite = isFavorite,
                        isDraggingSlider = isDraggingSlider,
                        dragFraction = dragFraction,
                        liveFraction = liveFraction,
                        displayPosMs = displayPosMs,
                        duration = duration,
                        reducedMotion = reducedMotion,
                        onDragStartOrChange = { frac ->
                            isDraggingSlider = true
                            dragFraction = frac
                        },
                        onDragEnd = {
                            isDraggingSlider = false
                            onSeek((dragFraction * duration).toLong())
                        },
                        onSeek = onSeek,
                        onAdjustLyricOffset = onAdjustLyricOffset,
                        onResetLyricOffset = onResetLyricOffset,
                        onTogglePlayPause = onTogglePlayPause,
                        onPrev = onPrev,
                        onNext = onNext,
                        onToggleFavorite = { onToggleFavorite(track) }
                    )
                }

                NowPlayingMode.CLASSIC -> {
                    ClassicModeBody(
                        state = state,
                        track = track,
                        preferredQuality = preferredQuality,
                        isFavorite = isFavorite,
                        isDownloaded = isDownloaded,
                        remoteSync = remoteSync,
                        screenWidthDp = screenWidthDp,
                        density = density.density,
                        reducedMotion = reducedMotion,
                        selectedTab = selectedTab,
                        onSelectTab = { selectedTab = it },
                        isDraggingSlider = isDraggingSlider,
                        dragFraction = dragFraction,
                        liveFraction = liveFraction,
                        displayPosMs = displayPosMs,
                        duration = duration,
                        onDragStartOrChange = { frac ->
                            isDraggingSlider = true
                            dragFraction = frac
                        },
                        onDragEnd = {
                            isDraggingSlider = false
                            onSeek((dragFraction * duration).toLong())
                        },
                        onCollapse = onCollapse,
                        onTogglePlayPause = onTogglePlayPause,
                        onPrev = onPrev,
                        onNext = onNext,
                        onSeek = onSeek,
                        onToggleShuffle = onToggleShuffle,
                        onCycleRepeat = onCycleRepeat,
                        onToggleFavorite = onToggleFavorite,
                        onDownloadTrack = onDownloadTrack,
                        onOpenPlaylistPicker = onOpenPlaylistPicker,
                        onMoreTrack = onMoreTrack,
                        onAdjustLyricOffset = onAdjustLyricOffset,
                        onResetLyricOffset = onResetLyricOffset,
                        onJumpToQueueIndex = onJumpToQueueIndex,
                        onRemoveFromQueue = onRemoveFromQueue,
                        onRemoveQueueEntry = onRemoveQueueEntry,
                        onClearUpcoming = onClearUpcoming,
                        onToggleAutoPlay = onToggleAutoPlay,
                        onToggleCrossfade = onToggleCrossfade,
                        onSelectCrossfadeSec = onSelectCrossfadeSec,
                        onToggleVolumeNormalization = onToggleVolumeNormalization,
                        onSelectRecommendationMode = onSelectRecommendationMode,
                        onReplaceAutoPlayEntry = onReplaceAutoPlayEntry,
                        onSelectQuality = onSelectQuality,
                        onApplyEq = onApplyEq,
                        onSelectSleepTimer = onSelectSleepTimer,
                        onHandoffDevice = onHandoffDevice,
                        onHaptic = { type -> haptic.performHapticFeedback(type) }
                    )
                }
            }
        }
    }
}

@Composable
private fun ClassicOrLyricsHeader(
    mode: NowPlayingMode,
    track: TrackItem,
    density: Float,
    onSelectMode: (NowPlayingMode) -> Unit,
    onCollapse: () -> Unit,
    onMore: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .pointerInput(density, onCollapse) {
                var totalDy = 0f
                detectVerticalDragGestures(
                    onDragStart = { totalDy = 0f },
                    onVerticalDrag = { _, dragAmount -> totalDy += dragAmount },
                    onDragCancel = { totalDy = 0f },
                    onDragEnd = {
                        if (NowPlayingLogic.shouldCollapseFromHeaderDrag(0f, totalDy, density)) {
                            onCollapse()
                        }
                        totalDy = 0f
                    }
                )
            }
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Subtle drag handle bar
        Box(
            modifier = Modifier
                .padding(top = 4.dp, bottom = 2.dp)
                .width(36.dp)
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(EnwaveColors.Border)
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            IconButton(onClick = onCollapse, modifier = Modifier.size(48.dp)) {
                Icon(
                    Icons.Rounded.KeyboardArrowDown,
                    contentDescription = "Tutup pemutar",
                    tint = EnwaveColors.TextPrimary,
                    modifier = Modifier.size(28.dp)
                )
            }

            NowPlayingModeSwitcher(
                activeMode = mode,
                onSelectMode = onSelectMode,
                modifier = Modifier.weight(1f).padding(horizontal = 4.dp)
            )

            IconButton(onClick = onMore, modifier = Modifier.size(48.dp)) {
                Icon(
                    Icons.Rounded.MoreVert,
                    contentDescription = "Opsi lagu ${track.title}",
                    tint = EnwaveColors.TextPrimary
                )
            }
        }
    }
}

@Composable
private fun FocusModeHeader(
    onExitFocus: () -> Unit,
    onCollapse: () -> Unit,
    onMore: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier
                .defaultMinSize(minHeight = 48.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(EnwaveColors.SurfaceElevated)
                .border(1.dp, EnwaveColors.Border, RoundedCornerShape(24.dp))
                .clickable(onClick = onExitFocus)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                Icons.Rounded.Close,
                contentDescription = null,
                tint = EnwaveColors.TextPrimary,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = "Keluar Fokus",
                color = EnwaveColors.TextPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onCollapse, modifier = Modifier.size(48.dp)) {
                Icon(
                    Icons.Rounded.KeyboardArrowDown,
                    contentDescription = "Tutup pemutar",
                    tint = EnwaveColors.TextSecondary,
                    modifier = Modifier.size(26.dp)
                )
            }
            IconButton(onClick = onMore, modifier = Modifier.size(48.dp)) {
                Icon(
                    Icons.Rounded.MoreVert,
                    contentDescription = "Opsi lagu",
                    tint = EnwaveColors.TextSecondary
                )
            }
        }
    }
}

@Composable
private fun NowPlayingModeSwitcher(
    activeMode: NowPlayingMode,
    onSelectMode: (NowPlayingMode) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .background(EnwaveColors.Surface)
            .border(1.dp, EnwaveColors.Border, RoundedCornerShape(14.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        NowPlayingMode.entries.forEach { m ->
            val selected = activeMode == m
            Box(
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (selected) EnwaveColors.Accent else Color.Transparent)
                    .clickable { onSelectMode(m) }
                    .semantics { contentDescription = "Mode ${m.label}" }
                    .padding(horizontal = 6.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = m.label,
                    color = if (selected) EnwaveColors.OnAccent else EnwaveColors.TextSecondary,
                    fontSize = 12.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun GestureArtworkBox(
    track: TrackItem,
    artworkSize: Dp,
    cornerRadius: Dp,
    density: Float,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onCollapse: () -> Unit,
    onDoubleTapLike: () -> Unit,
    onLongPressMore: () -> Unit,
    onHaptic: (HapticFeedbackType) -> Unit
) {
    Box(
        modifier = Modifier
            .size(artworkSize)
            .semantics {
                contentDescription = "Sampul ${track.title} oleh ${track.artist}. Ketuk ganda untuk menyukai, tahan untuk opsi."
            }
            .pointerInput(track.id, onDoubleTapLike, onLongPressMore) {
                detectTapGestures(
                    onDoubleTap = {
                        onHaptic(HapticFeedbackType.LongPress)
                        onDoubleTapLike()
                    },
                    onLongPress = {
                        onHaptic(HapticFeedbackType.LongPress)
                        onLongPressMore()
                    }
                )
            }
            .pointerInput(track.id, density, onPrev, onNext, onCollapse) {
                var totalDx = 0f
                var totalDy = 0f
                var startXFraction = 0.5f
                detectDragGestures(
                    onDragStart = { offset ->
                        totalDx = 0f
                        totalDy = 0f
                        startXFraction = if (size.width > 0) offset.x / size.width.toFloat() else 0.5f
                    },
                    onDrag = { _, dragAmount ->
                        totalDx += dragAmount.x
                        totalDy += dragAmount.y
                    },
                    onDragCancel = {
                        totalDx = 0f
                        totalDy = 0f
                    },
                    onDragEnd = {
                        when (NowPlayingLogic.classifyArtworkGesture(totalDx, totalDy, density, startXFraction)) {
                            ArtworkGestureAction.NEXT_TRACK -> {
                                onHaptic(HapticFeedbackType.TextHandleMove)
                                onNext()
                            }
                            ArtworkGestureAction.PREV_TRACK -> {
                                onHaptic(HapticFeedbackType.TextHandleMove)
                                onPrev()
                            }
                            ArtworkGestureAction.COLLAPSE_PLAYER -> {
                                onHaptic(HapticFeedbackType.TextHandleMove)
                                onCollapse()
                            }
                            ArtworkGestureAction.NONE -> Unit
                        }
                        totalDx = 0f
                        totalDy = 0f
                    }
                )
            }
    ) {
        TrackArtwork(url = track.artworkUrl, size = artworkSize, cornerRadius = cornerRadius)
    }
}

@Composable
private fun FocusModeBody(
    state: PlaybackState,
    track: TrackItem,
    isFavorite: Boolean,
    screenWidthDp: Int,
    density: Float,
    isDraggingSlider: Boolean,
    dragFraction: Float,
    liveFraction: Float,
    displayPosMs: Long,
    duration: Long,
    onDragStartOrChange: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onCollapse: () -> Unit,
    onToggleFavorite: () -> Unit,
    onMoreTrack: () -> Unit,
    onSelectLyricsMode: () -> Unit,
    onHaptic: (HapticFeedbackType) -> Unit
) {
    val focusArtSize = when {
        screenWidthDp <= 330 -> 200.dp
        screenWidthDp <= 380 -> 240.dp
        else -> 276.dp
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(EnwaveColors.Background)
            .padding(horizontal = 24.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Spacer(Modifier.height(4.dp))

        GestureArtworkBox(
            track = track,
            artworkSize = focusArtSize,
            cornerRadius = 20.dp,
            density = density,
            onPrev = onPrev,
            onNext = onNext,
            onCollapse = onCollapse,
            onDoubleTapLike = onToggleFavorite,
            onLongPressMore = onMoreTrack,
            onHaptic = onHaptic
        )

        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = track.title,
                color = EnwaveColors.TextPrimary,
                fontSize = 22.sp,
                lineHeight = 28.sp,
                fontWeight = FontWeight.ExtraBold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = track.artist,
                color = EnwaveColors.TextSecondary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(6.dp))
            QualityBadgeChip(label = state.playbackQuality ?: track.qualityBadgeLabel(), highlight = true)
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            Slider(
                value = if (isDraggingSlider) dragFraction else liveFraction,
                onValueChange = onDragStartOrChange,
                onValueChangeFinished = onDragEnd,
                enabled = !track.isLive && state.durationMs > 0L,
                colors = SliderDefaults.colors(
                    thumbColor = EnwaveColors.Accent,
                    activeTrackColor = EnwaveColors.Accent,
                    inactiveTrackColor = EnwaveColors.SurfaceHigh
                ),
                modifier = Modifier.fillMaxWidth().height(32.dp)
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

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                IconButton(onClick = onToggleFavorite, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = if (isFavorite) "Hapus dari disukai" else "Sukai lagu",
                        tint = if (isFavorite) EnwaveColors.Rose else EnwaveColors.TextSecondary,
                        modifier = Modifier.size(24.dp)
                    )
                }
                IconButton(onClick = onPrev, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.SkipPrevious, contentDescription = "Sebelumnya", tint = EnwaveColors.TextPrimary, modifier = Modifier.size(34.dp))
                }
                Box(
                    modifier = Modifier
                        .size(66.dp)
                        .clip(CircleShape)
                        .background(EnwaveColors.Accent)
                        .clickable(onClick = onTogglePlayPause),
                    contentAlignment = Alignment.Center
                ) {
                    if (state.isBuffering) {
                        CircularProgressIndicator(color = EnwaveColors.OnAccent, strokeWidth = 2.5.dp, modifier = Modifier.size(26.dp))
                    } else {
                        Icon(
                            imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (state.isPlaying) "Jeda" else "Putar",
                            tint = EnwaveColors.OnAccent,
                            modifier = Modifier.size(34.dp)
                        )
                    }
                }
                IconButton(onClick = onNext, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = "Berikutnya", tint = EnwaveColors.TextPrimary, modifier = Modifier.size(34.dp))
                }
                IconButton(onClick = onSelectLyricsMode, modifier = Modifier.size(48.dp)) {
                    Icon(
                        Icons.Rounded.CenterFocusStrong,
                        contentDescription = "Buka mode Lirik",
                        tint = EnwaveColors.TextSecondary,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun LyricsFullModeBody(
    state: PlaybackState,
    track: TrackItem,
    isFavorite: Boolean,
    isDraggingSlider: Boolean,
    dragFraction: Float,
    liveFraction: Float,
    displayPosMs: Long,
    duration: Long,
    reducedMotion: Boolean,
    onDragStartOrChange: (Float) -> Unit,
    onDragEnd: () -> Unit,
    onSeek: (Long) -> Unit,
    onAdjustLyricOffset: (Long) -> Unit,
    onResetLyricOffset: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onToggleFavorite: () -> Unit
) {
    Column(modifier = Modifier.fillMaxSize()) {
        // Lyrics occupy the full main area
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 12.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(EnwaveColors.Surface)
                .border(1.dp, EnwaveColors.Border, RoundedCornerShape(18.dp))
        ) {
            LyricsTabPanel(
                state = state,
                track = track,
                reducedMotion = reducedMotion,
                largeTypography = true,
                onSeek = onSeek,
                onAdjustOffset = onAdjustLyricOffset,
                onResetOffset = onResetLyricOffset
            )
        }

        // Compact bottom seek & transport
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 10.dp)
        ) {
            Slider(
                value = if (isDraggingSlider) dragFraction else liveFraction,
                onValueChange = onDragStartOrChange,
                onValueChangeFinished = onDragEnd,
                enabled = !track.isLive && state.durationMs > 0L,
                colors = SliderDefaults.colors(
                    thumbColor = EnwaveColors.Accent,
                    activeTrackColor = EnwaveColors.Accent,
                    inactiveTrackColor = EnwaveColors.SurfaceHigh
                ),
                modifier = Modifier.fillMaxWidth().height(26.dp)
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
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                IconButton(onClick = onToggleFavorite, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = if (isFavorite) "Hapus dari disukai" else "Sukai",
                        tint = if (isFavorite) EnwaveColors.Rose else EnwaveColors.TextSecondary,
                        modifier = Modifier.size(22.dp)
                    )
                }
                IconButton(onClick = onPrev, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.SkipPrevious, contentDescription = "Sebelumnya", tint = EnwaveColors.TextPrimary, modifier = Modifier.size(30.dp))
                }
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(CircleShape)
                        .background(EnwaveColors.Accent)
                        .clickable(onClick = onTogglePlayPause),
                    contentAlignment = Alignment.Center
                ) {
                    if (state.isBuffering) {
                        CircularProgressIndicator(color = EnwaveColors.OnAccent, strokeWidth = 2.dp, modifier = Modifier.size(22.dp))
                    } else {
                        Icon(
                            imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (state.isPlaying) "Jeda" else "Putar",
                            tint = EnwaveColors.OnAccent,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                }
                IconButton(onClick = onNext, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = "Berikutnya", tint = EnwaveColors.TextPrimary, modifier = Modifier.size(30.dp))
                }
                Spacer(Modifier.size(48.dp))
            }
        }
    }
}

@Composable
private fun ClassicModeBody(
    state: PlaybackState,
    track: TrackItem,
    preferredQuality: AudioQuality,
    isFavorite: Boolean,
    isDownloaded: Boolean,
    remoteSync: RemoteSyncSnapshot,
    screenWidthDp: Int,
    density: Float,
    reducedMotion: Boolean,
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    isDraggingSlider: Boolean,
    dragFraction: Float,
    liveFraction: Float,
    displayPosMs: Long,
    duration: Long,
    onDragStartOrChange: (Float) -> Unit,
    onDragEnd: () -> Unit,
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
    onRemoveQueueEntry: (String) -> Unit,
    onClearUpcoming: () -> Unit,
    onToggleAutoPlay: (Boolean) -> Unit,
    onToggleCrossfade: (Boolean) -> Unit,
    onSelectCrossfadeSec: (Int) -> Unit = {},
    onToggleVolumeNormalization: (Boolean) -> Unit,
    onSelectRecommendationMode: (RecommendationMode) -> Unit,
    onReplaceAutoPlayEntry: (String) -> Unit,
    onSelectQuality: (AudioQuality) -> Unit,
    onApplyEq: (EqSettings) -> Unit,
    onSelectSleepTimer: (SleepTimerOption) -> Unit,
    onHandoffDevice: (String) -> Unit,
    onHaptic: (HapticFeedbackType) -> Unit
) {
    val classicArtSize = if (screenWidthDp <= 340) 96.dp else 116.dp

    Column(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Artwork (swipe left/right for next/prev, double tap to like, long press for options) + Track info
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                GestureArtworkBox(
                    track = track,
                    artworkSize = classicArtSize,
                    cornerRadius = 16.dp,
                    density = density,
                    onPrev = onPrev,
                    onNext = onNext,
                    onCollapse = onCollapse,
                    onDoubleTapLike = { onToggleFavorite(track) },
                    onLongPressMore = { onMoreTrack(track) },
                    onHaptic = onHaptic
                )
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
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(4.dp))
                    QualityBadgeChip(label = state.playbackQuality ?: track.qualityBadgeLabel(), highlight = true)
                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { onToggleFavorite(track) }, modifier = Modifier.size(48.dp)) {
                            Icon(
                                imageVector = if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                                contentDescription = if (isFavorite) "Hapus dari Lagu Disukai" else "Suka",
                                tint = if (isFavorite) EnwaveColors.Rose else EnwaveColors.TextSecondary,
                                modifier = Modifier.size(21.dp)
                            )
                        }
                        if (isDownloaded) {
                            Icon(
                                imageVector = Icons.Rounded.CheckCircle,
                                contentDescription = "Tersimpan Offline",
                                tint = EnwaveColors.StatusHighlight,
                                modifier = Modifier.padding(horizontal = 8.dp).size(20.dp)
                            )
                        } else if (com.enwave.music.data.OfflineDownloadManager.isTrackDownloadable(track)) {
                            IconButton(onClick = { onDownloadTrack(track) }, modifier = Modifier.size(48.dp)) {
                                Icon(Icons.Rounded.Download, contentDescription = "Unduh ke Download/ENWave", tint = EnwaveColors.TextSecondary, modifier = Modifier.size(21.dp))
                            }
                        }
                        IconButton(onClick = { onOpenPlaylistPicker(track) }, modifier = Modifier.size(48.dp)) {
                            Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = "Tambah ke Playlist", tint = EnwaveColors.TextSecondary, modifier = Modifier.size(22.dp))
                        }
                    }
                }
            }

            // Seek Slider & Mono Timestamps
            Slider(
                value = if (isDraggingSlider) dragFraction else liveFraction,
                onValueChange = onDragStartOrChange,
                onValueChangeFinished = onDragEnd,
                enabled = !track.isLive && state.durationMs > 0L,
                colors = SliderDefaults.colors(
                    thumbColor = EnwaveColors.Accent,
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

            // Transport Controls (48dp minimum touch targets)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                IconButton(onClick = onToggleShuffle, modifier = Modifier.size(48.dp)) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Shuffle,
                            contentDescription = "Acak: ${state.shuffleMode.label}",
                            tint = if (state.shuffleMode != ShuffleMode.OFF) EnwaveColors.Accent else EnwaveColors.TextMuted,
                            modifier = Modifier.size(22.dp)
                        )
                        if (state.shuffleMode == ShuffleMode.SMART || state.shuffleMode == ShuffleMode.FLOW) {
                            Text(
                                text = if (state.shuffleMode == ShuffleMode.FLOW) "F" else "S",
                                color = EnwaveColors.OnAccent,
                                fontSize = 8.sp,
                                fontWeight = FontWeight.Black,
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .clip(CircleShape)
                                    .background(EnwaveColors.Accent)
                                    .padding(horizontal = 3.dp)
                            )
                        }
                    }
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
                        CircularProgressIndicator(color = EnwaveColors.OnAccent, strokeWidth = 2.5.dp, modifier = Modifier.size(26.dp))
                    } else {
                        Icon(
                            imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (state.isPlaying) "Jeda" else "Putar",
                            tint = EnwaveColors.OnAccent,
                            modifier = Modifier.size(34.dp)
                        )
                    }
                }
                IconButton(onClick = onNext, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = "Berikutnya", tint = EnwaveColors.TextPrimary, modifier = Modifier.size(34.dp))
                }
                IconButton(onClick = onCycleRepeat, modifier = Modifier.size(48.dp)) {
                    val icon = if (state.repeatMode == RepeatMode.ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat
                    val tint = if (state.repeatMode == RepeatMode.OFF) EnwaveColors.TextMuted else EnwaveColors.Accent
                    Icon(icon, contentDescription = "Ulangi: ${state.repeatMode.wireValue}", tint = tint, modifier = Modifier.size(22.dp))
                }
            }

            // Optional Desktop Handoff Strip (ONLY shown when connected to LAN Desktop)
            if (remoteSync.connected && remoteSync.devices.size > 1) {
                LazyRow(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(remoteSync.devices, key = { it.id }) { dev ->
                        val active = dev.id == remoteSync.activeOutputDeviceId
                        Row(
                            modifier = Modifier
                                .defaultMinSize(minHeight = 36.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .background(if (active) EnwaveColors.Accent.copy(alpha = 0.2f) else EnwaveColors.SurfaceElevated)
                                .border(1.dp, if (active) EnwaveColors.Accent else EnwaveColors.Border, RoundedCornerShape(16.dp))
                                .clickable { onHandoffDevice(dev.id) }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Icon(Icons.Rounded.Devices, contentDescription = null, tint = if (active) EnwaveColors.TextPrimary else EnwaveColors.TextSecondary, modifier = Modifier.size(14.dp))
                            Text(dev.name, color = if (active) EnwaveColors.TextPrimary else EnwaveColors.TextSecondary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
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
                            .defaultMinSize(minHeight = 40.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (selected) EnwaveColors.SurfaceHigh else Color.Transparent)
                            .clickable { onSelectTab(idx) }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            color = if (selected) EnwaveColors.TextPrimary else EnwaveColors.TextSecondary,
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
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
                    reducedMotion = reducedMotion,
                    largeTypography = false,
                    onSeek = onSeek,
                    onAdjustOffset = onAdjustLyricOffset,
                    onResetOffset = onResetLyricOffset
                )
                1 -> QueueTabPanel(
                    state = state,
                    onJumpToIndex = onJumpToQueueIndex,
                    onRemoveQueueEntry = onRemoveQueueEntry,
                    onRemoveIndex = onRemoveFromQueue,
                    onClearUpcoming = onClearUpcoming,
                    onToggleAutoPlay = onToggleAutoPlay,
                    onSelectRecommendationMode = onSelectRecommendationMode,
                    onReplaceAutoPlayEntry = onReplaceAutoPlayEntry
                )
                else -> EqAndAudioTabPanel(
                    state = state,
                    preferredQuality = preferredQuality,
                    onSelectQuality = onSelectQuality,
                    onApplyEq = onApplyEq,
                    onSelectSleepTimer = onSelectSleepTimer,
                    onToggleAutoPlay = onToggleAutoPlay,
                    onSelectCrossfadeSec = onSelectCrossfadeSec,
                    onToggleVolumeNormalization = onToggleVolumeNormalization
                )
            }
        }
    }
}

@Composable
private fun LyricsTabPanel(
    state: PlaybackState,
    track: TrackItem,
    reducedMotion: Boolean,
    largeTypography: Boolean,
    onSeek: (Long) -> Unit,
    onAdjustOffset: (Long) -> Unit,
    onResetOffset: () -> Unit
) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var userScrolledManually by remember(track.id) { mutableStateOf(false) }

    LaunchedEffect(listState.interactionSource, track.id) {
        listState.interactionSource.interactions.collect { interaction ->
            if (interaction is DragInteraction.Start) {
                userScrolledManually = true
            }
        }
    }

    LaunchedEffect(state.activeLyricIndex, userScrolledManually, reducedMotion) {
        if (!userScrolledManually && state.activeLyricIndex >= 0 && state.lyricLines.isNotEmpty()) {
            val target = (state.activeLyricIndex - 2).coerceAtLeast(0)
            if (reducedMotion) {
                listState.scrollToItem(target)
            } else {
                listState.animateScrollToItem(target)
            }
        }
    }

    val showReturnPill by remember(state.activeLyricIndex, userScrolledManually) {
        derivedStateOf {
            val visible = listState.layoutInfo.visibleItemsInfo
            val first = visible.firstOrNull()?.index ?: 0
            val last = visible.lastOrNull()?.index ?: -1
            NowPlayingLogic.shouldShowReturnToActiveLyric(
                activeIndex = state.activeLyricIndex,
                firstVisibleIndex = first,
                lastVisibleIndex = last,
                userScrolledManually = userScrolledManually
            )
        }
    }

    val lyricsState = NowPlayingLogic.resolveLyricsViewState(
        isLoading = state.lyricsLoading,
        isLive = track.isLive,
        syncedLinesCount = state.lyricLines.size,
        plainLyrics = state.plainLyrics
    )

    Box(modifier = Modifier.fillMaxSize()) {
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
                    fontSize = if (largeTypography) 17.sp else 15.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = listOfNotNull(state.playbackQuality, track.artist).joinToString(" · "),
                    color = EnwaveColors.TextSecondary,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                if (lyricsState == LyricsViewState.SYNCED) {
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
                                .defaultMinSize(minHeight = 36.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { onAdjustOffset(-500L) }
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                        )
                        Text(
                            text = offsetLabel,
                            color = if (state.lyricOffsetMs == 0L) EnwaveColors.TextPrimary else EnwaveColors.Amber,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 36.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .clickable(onClick = onResetOffset)
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                        )
                        Text(
                            text = "+0.5d",
                            color = EnwaveColors.TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier
                                .defaultMinSize(minHeight = 36.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .clickable { onAdjustOffset(500L) }
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                        )
                    }
                } else if (lyricsState == LyricsViewState.UNSYNCED) {
                    Spacer(Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(EnwaveColors.SurfaceElevated)
                            .border(1.dp, EnwaveColors.Border, RoundedCornerShape(10.dp))
                            .padding(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            text = "Lirik tidak sinkron · Gulir manual",
                            color = EnwaveColors.TextSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }

            when (lyricsState) {
                LyricsViewState.LOADING -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = EnwaveColors.Accent, modifier = Modifier.size(26.dp))
                    }
                }

                LyricsViewState.LIVE_RADIO -> {
                    Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                        Text(
                            text = "Lirik tidak tersedia untuk siaran radio langsung.",
                            color = EnwaveColors.TextSecondary,
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }

                LyricsViewState.SYNCED -> {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(if (largeTypography) 18.dp else 14.dp)
                    ) {
                        itemsIndexed(state.lyricLines, key = { idx, line -> "${idx}_${line.startMs}" }) { idx, line ->
                            val isActive = idx == state.activeLyricIndex
                            val isPast = idx < state.activeLyricIndex
                            val activeSize = if (largeTypography) 24.sp else 21.sp
                            val activeLineHeight = if (largeTypography) 33.sp else 29.sp
                            val inactiveSize = if (largeTypography) 18.sp else 16.sp
                            val inactiveLineHeight = if (largeTypography) 26.sp else 23.sp

                            if (isActive && line.words.isNotEmpty()) {
                                val activeWord = state.activeWordIndex.coerceIn(0, line.words.lastIndex)
                                val annotated = buildAnnotatedString {
                                    line.words.forEachIndexed { wIdx, word ->
                                        val style = when {
                                            wIdx == activeWord -> SpanStyle(
                                                color = Color(0xFFFFFFFF),
                                                fontWeight = FontWeight.ExtraBold
                                            )
                                            wIdx < activeWord -> SpanStyle(
                                                color = Color(0xFFD4D4D8),
                                                fontWeight = FontWeight.Bold
                                            )
                                            else -> SpanStyle(
                                                color = Color(0xFF737373),
                                                fontWeight = FontWeight.SemiBold
                                            )
                                        }
                                        withStyle(style) { append(word.text) }
                                        if (wIdx < line.words.lastIndex) append(" ")
                                    }
                                }
                                Text(
                                    text = annotated,
                                    fontSize = activeSize,
                                    lineHeight = activeLineHeight,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable {
                                            userScrolledManually = false
                                            onSeek((line.startMs - state.lyricOffsetMs).coerceAtLeast(0L))
                                        }
                                        .padding(vertical = 4.dp)
                                )
                            } else {
                                Text(
                                    text = line.text,
                                    color = when {
                                        isActive -> EnwaveColors.TextPrimary
                                        isPast -> Color(0xFF525252)
                                        else -> Color(0xFF737373)
                                    },
                                    fontSize = if (isActive) activeSize else inactiveSize,
                                    lineHeight = if (isActive) activeLineHeight else inactiveLineHeight,
                                    fontWeight = if (isActive) FontWeight.ExtraBold else FontWeight.Medium,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable {
                                            userScrolledManually = false
                                            onSeek((line.startMs - state.lyricOffsetMs).coerceAtLeast(0L))
                                        }
                                        .padding(vertical = 3.dp)
                                )
                            }
                        }
                        item { Spacer(Modifier.height(72.dp)) }
                    }
                }

                LyricsViewState.UNSYNCED -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(18.dp)
                    ) {
                        item {
                            Text(
                                text = state.plainLyrics.orEmpty(),
                                color = EnwaveColors.TextSecondary,
                                fontSize = if (largeTypography) 17.sp else 15.sp,
                                lineHeight = if (largeTypography) 27.sp else 24.sp,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }
                }

                LyricsViewState.UNAVAILABLE -> {
                    Box(modifier = Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                        Text(
                            text = "Lirik belum tersedia untuk lagu ini.",
                            color = EnwaveColors.TextMuted,
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }

        // Manual scroll recovery pill: "Kembali ke baris aktif"
        if (lyricsState == LyricsViewState.SYNCED && showReturnPill) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 14.dp)
                    .defaultMinSize(minHeight = 44.dp)
                    .clip(RoundedCornerShape(22.dp))
                    .background(EnwaveColors.Accent)
                    .clickable {
                        userScrolledManually = false
                        val target = (state.activeLyricIndex - 2).coerceAtLeast(0)
                        scope.launch {
                            if (reducedMotion) listState.scrollToItem(target)
                            else listState.animateScrollToItem(target)
                        }
                    }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "Kembali ke baris aktif",
                    color = EnwaveColors.OnAccent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

@Composable
private fun QueueTabPanel(
    state: PlaybackState,
    onJumpToIndex: (Int) -> Unit,
    onRemoveQueueEntry: (String) -> Unit,
    onRemoveIndex: (Int) -> Unit,
    onClearUpcoming: () -> Unit,
    onToggleAutoPlay: (Boolean) -> Unit,
    onSelectRecommendationMode: (RecommendationMode) -> Unit,
    onReplaceAutoPlayEntry: (String) -> Unit
) {
    val upcomingEntries = state.upcomingEntries
    val indexedUpcoming = remember(state.queueEntries, state.currentIndex) {
        if (state.currentIndex !in state.queueEntries.indices) emptyList()
        else state.queueEntries.drop(state.currentIndex + 1).mapIndexed { rel, entry ->
            Pair(state.currentIndex + 1 + rel, entry)
        }
    }
    val manualUpcoming = remember(indexedUpcoming) { indexedUpcoming.filter { it.second.origin == QueueOrigin.MANUAL } }
    val collectionUpcoming = remember(indexedUpcoming) { indexedUpcoming.filter { it.second.origin == QueueOrigin.COLLECTION } }
    val autoPlayUpcoming = remember(indexedUpcoming) { indexedUpcoming.filter { it.second.origin == QueueOrigin.AUTOPLAY } }
    val lastUserTrack = (manualUpcoming.lastOrNull() ?: collectionUpcoming.lastOrNull())?.second?.track

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Active track summary
        state.currentTrack?.let { cur ->
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(EnwaveColors.Accent.copy(alpha = 0.12f))
                        .border(1.dp, EnwaveColors.Accent.copy(alpha = 0.3f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Text(
                        text = "SEDANG DIPUTAR",
                        color = EnwaveColors.TextPrimary,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = "${cur.title} · ${cur.artist}",
                        color = EnwaveColors.TextPrimary,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // Section 1: Pilihanmu (Manual user picks — preserved intact!)
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Pilihanmu (${manualUpcoming.size})",
                    color = EnwaveColors.TextPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold
                )
                if (upcomingEntries.isNotEmpty()) {
                    Text(
                        text = "Kosongkan",
                        color = EnwaveColors.Rose,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 40.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onClearUpcoming)
                            .padding(horizontal = 10.dp, vertical = 10.dp)
                    )
                }
            }
        }

        if (manualUpcoming.isEmpty()) {
            item {
                Text(
                    text = "Tambahkan lagu lewat \"Putar Berikutnya\", \"Tambah ke Antrean\", atau usap baris lagu.",
                    color = EnwaveColors.TextMuted,
                    fontSize = 12.sp
                )
            }
        } else {
            items(manualUpcoming, key = { (_, entry) -> "m_${entry.queueEntryId}" }) { (absIdx, entry) ->
                QueueEntryRow(
                    entry = entry,
                    subtitle = entry.track.artist,
                    onClick = { onJumpToIndex(absIdx) },
                    onRemove = {
                        if (entry.queueEntryId.isNotBlank()) onRemoveQueueEntry(entry.queueEntryId)
                        else onRemoveIndex(absIdx)
                    }
                )
            }
        }

        // Optional Collection section when user started a playlist/catalog
        if (collectionUpcoming.isNotEmpty()) {
            item {
                Text(
                    text = "Dari Koleksi (${collectionUpcoming.size})",
                    color = EnwaveColors.TextSecondary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            items(collectionUpcoming, key = { (_, entry) -> "c_${entry.queueEntryId}" }) { (absIdx, entry) ->
                QueueEntryRow(
                    entry = entry,
                    subtitle = entry.track.artist,
                    onClick = { onJumpToIndex(absIdx) },
                    onRemove = {
                        if (entry.queueEntryId.isNotBlank()) onRemoveQueueEntry(entry.queueEntryId)
                        else onRemoveIndex(absIdx)
                    }
                )
            }
        }

        // Section 2: Putar otomatis toggle + Recommendation Mode selector
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(EnwaveColors.SurfaceElevated)
                    .border(1.dp, EnwaveColors.Border, RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = null, tint = EnwaveColors.TextPrimary, modifier = Modifier.size(18.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Putar otomatis",
                                color = EnwaveColors.TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = when {
                                    state.isFetchingAutoPlay -> "Menyiapkan rekomendasi lagu…"
                                    state.autoPlayEnabled -> "Aktif · Lagu senada ditambahkan otomatis"
                                    lastUserTrack != null -> "Nonaktif · Pemutaran berhenti setelah ${lastUserTrack.title}"
                                    else -> "Nonaktif · Pemutaran berhenti setelah lagu ini"
                                },
                                color = EnwaveColors.TextSecondary,
                                fontSize = 11.sp,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Switch(
                        checked = state.autoPlayEnabled,
                        onCheckedChange = onToggleAutoPlay,
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = EnwaveColors.OnAccent,
                            checkedTrackColor = EnwaveColors.Accent
                        )
                    )
                }

                // Mode chips: Senada | Seimbang | Eksplorasi
                if (state.autoPlayEnabled) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        RecommendationMode.entries.forEach { mode ->
                            val selected = state.recommendationMode == mode
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .defaultMinSize(minHeight = 40.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) EnwaveColors.Accent else EnwaveColors.Surface)
                                    .border(
                                        1.dp,
                                        if (selected) EnwaveColors.Accent else EnwaveColors.Border,
                                        RoundedCornerShape(10.dp)
                                    )
                                    .clickable { onSelectRecommendationMode(mode) }
                                    .padding(horizontal = 6.dp, vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = mode.label,
                                    color = if (selected) EnwaveColors.OnAccent else EnwaveColors.TextSecondary,
                                    fontSize = 12.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }

        // Autoplay recommendation entries with honest reason + single-row "Ganti" button
        if (state.autoPlayEnabled) {
            if (autoPlayUpcoming.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 18.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (state.isFetchingAutoPlay) "Mencari rekomendasi yang cocok…" else "Rekomendasi akan segera disiapkan.",
                            color = EnwaveColors.TextMuted,
                            fontSize = 12.sp
                        )
                    }
                }
            } else {
                items(autoPlayUpcoming, key = { (_, entry) -> "a_${entry.queueEntryId}" }) { (absIdx, entry) ->
                    val t = entry.track
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(EnwaveColors.SurfaceElevated)
                            .clickable { onJumpToIndex(absIdx) }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TrackArtwork(url = t.artworkUrl, size = 44.dp, cornerRadius = 8.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${t.title} · ${t.artist}",
                                color = EnwaveColors.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = entry.reason?.takeIf { it.isNotBlank() } ?: "Lagu serupa",
                                color = EnwaveColors.TextSecondary,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Spacer(Modifier.width(6.dp))
                        Row(
                            modifier = Modifier
                                .defaultMinSize(minHeight = 40.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(EnwaveColors.SurfaceHigh)
                                .border(1.dp, EnwaveColors.Border, RoundedCornerShape(10.dp))
                                .clickable { onReplaceAutoPlayEntry(entry.queueEntryId) }
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Ganti lagu", tint = EnwaveColors.TextPrimary, modifier = Modifier.size(14.dp))
                            Text("Ganti", color = EnwaveColors.TextPrimary, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QueueEntryRow(
    entry: QueueEntry,
    subtitle: String,
    onClick: () -> Unit,
    onRemove: () -> Unit
) {
    val t = entry.track
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(EnwaveColors.SurfaceElevated)
            .clickable(onClick = onClick)
            .padding(start = 10.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        TrackArtwork(url = t.artworkUrl, size = 42.dp, cornerRadius = 8.dp)
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(t.title, color = EnwaveColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("$subtitle · ${t.qualityBadgeLabel()}", color = EnwaveColors.TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onRemove, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.Close, contentDescription = "Hapus dari antrean", tint = EnwaveColors.TextMuted, modifier = Modifier.size(18.dp))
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
    onToggleAutoPlay: (Boolean) -> Unit,
    onSelectCrossfadeSec: (Int) -> Unit,
    onToggleVolumeNormalization: (Boolean) -> Unit
) {
    val nativeBands = state.hardwareEqBandHz
    val bandLabels = remember(nativeBands) {
        if (nativeBands.isNotEmpty()) nativeBands.map { com.enwave.music.player.AudioProcessingLogic.formatFreqLabel(it) }
        else EQ_FREQUENCIES
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // B2: Verifiable Stream/File Format vs Device Output Format (never fabricated!)
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(EnwaveColors.SurfaceElevated)
                    .border(1.dp, EnwaveColors.Border, RoundedCornerShape(12.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text("Info Audio Aktual", color = EnwaveColors.TextPrimary, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text(
                    text = "Format file/stream: ${state.actualStreamFormatLabel ?: "Belum tersedia dari stream"}",
                    color = EnwaveColors.TextSecondary,
                    fontSize = 12.sp
                )
                Text(
                    text = "Keluaran perangkat: ${state.deviceOutputFormatLabel ?: "Speaker Perangkat"}",
                    color = EnwaveColors.TextSecondary,
                    fontSize = 12.sp
                )
            }
        }

        // Static EQ Curve Preview (no continuous decorative animation per B1)
        item {
            StaticEqCurvePreview(bandsDb = state.eqSettings.bandsDb, isPlaying = state.isPlaying)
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
                            .defaultMinSize(minHeight = 48.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) EnwaveColors.Accent.copy(alpha = 0.16f) else EnwaveColors.SurfaceElevated)
                            .border(1.dp, if (selected) EnwaveColors.Accent else EnwaveColors.Border, RoundedCornerShape(12.dp))
                            .clickable { onSelectQuality(q) }
                            .padding(vertical = 10.dp, horizontal = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = q.label,
                            color = if (selected) EnwaveColors.TextPrimary else EnwaveColors.TextSecondary,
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
                Text(timerText, color = if (state.sleepTimerOption != SleepTimerOption.OFF) EnwaveColors.TextPrimary else EnwaveColors.TextMuted, fontSize = 12.sp)
            }
            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(SleepTimerOption.entries) { opt ->
                    val active = state.sleepTimerOption == opt
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minHeight = 40.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (active) EnwaveColors.Accent else EnwaveColors.SurfaceElevated)
                            .border(1.dp, if (active) EnwaveColors.Accent else EnwaveColors.Border, RoundedCornerShape(18.dp))
                            .clickable { onSelectSleepTimer(opt) }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = opt.label,
                            color = if (active) EnwaveColors.OnAccent else EnwaveColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
        }

        // Equalizer Presets & Native Device Bands (stored per active audio output route)
        item {
            val bandHeader = if (nativeBands.isNotEmpty()) {
                "Equalizer ${nativeBands.size}-Band Asli (${state.eqSettings.presetName})"
            } else {
                "Equalizer (${state.eqSettings.presetName})"
            }
            Text(bandHeader, color = EnwaveColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text(
                text = "Preset disimpan untuk: ${state.deviceOutputFormatLabel ?: "Default"}",
                color = EnwaveColors.TextMuted,
                fontSize = 11.sp
            )
            Spacer(Modifier.height(8.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(EQ_PRESETS) { preset ->
                    val active = state.eqSettings.presetName == preset.name
                    Box(
                        modifier = Modifier
                            .defaultMinSize(minHeight = 40.dp)
                            .clip(RoundedCornerShape(18.dp))
                            .background(if (active) EnwaveColors.Accent else EnwaveColors.SurfaceElevated)
                            .border(1.dp, if (active) EnwaveColors.Accent else EnwaveColors.Border, RoundedCornerShape(18.dp))
                            .clickable { onApplyEq(EqSettings(preset.name, preset.bandsDb)) }
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = preset.name,
                            color = if (active) EnwaveColors.OnAccent else EnwaveColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                bandLabels.forEachIndexed { idx, freq ->
                    val mappedIdx = if (bandLabels.size == state.eqSettings.bandsDb.size) {
                        idx
                    } else {
                        ((idx.toFloat() / bandLabels.size.coerceAtLeast(1)) * state.eqSettings.bandsDb.size)
                            .toInt()
                            .coerceIn(0, (state.eqSettings.bandsDb.size - 1).coerceAtLeast(0))
                    }
                    val dbVal = state.eqSettings.bandsDb.getOrElse(mappedIdx) { 0f }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = freq,
                            color = EnwaveColors.TextSecondary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.width(38.dp)
                        )
                        Slider(
                            value = dbVal,
                            onValueChange = { newVal ->
                                val updated = state.eqSettings.bandsDb.toMutableList()
                                if (mappedIdx in updated.indices) updated[mappedIdx] = newVal
                                onApplyEq(EqSettings("Kustom", updated))
                            },
                            valueRange = -10f..10f,
                            colors = SliderDefaults.colors(
                                thumbColor = EnwaveColors.Accent,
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

        // B2: Verifiable Normalization, Crossfade 0–12s (0s = Gapless), and Auto-Play
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Normalisasi Volume", color = EnwaveColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(state.normalizationStatusLabel, color = EnwaveColors.TextSecondary, fontSize = 11.sp)
                    }
                    Switch(
                        checked = state.volumeNormalizationEnabled,
                        onCheckedChange = onToggleVolumeNormalization,
                        colors = SwitchDefaults.colors(checkedThumbColor = EnwaveColors.OnAccent, checkedTrackColor = EnwaveColors.Accent)
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Crossfade (0–12 dtk)", color = EnwaveColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = if (state.crossfadeSec == 0) "0 dtk (Gapless)" else "${state.crossfadeSec} dtk",
                            color = EnwaveColors.TextSecondary,
                            fontSize = 12.sp,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                    Text(state.crossfadeStatusLabel, color = EnwaveColors.TextMuted, fontSize = 11.sp)
                    val cfOptions = listOf(0, 2, 3, 5, 8, 12)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(cfOptions) { sec ->
                            val active = state.crossfadeSec == sec
                            Box(
                                modifier = Modifier
                                    .defaultMinSize(minHeight = 40.dp)
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(if (active) EnwaveColors.Accent else EnwaveColors.SurfaceElevated)
                                    .border(1.dp, if (active) EnwaveColors.Accent else EnwaveColors.Border, RoundedCornerShape(18.dp))
                                    .clickable { onSelectCrossfadeSec(sec) }
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (sec == 0) "0d · Gapless" else "${sec}d",
                                    color = if (active) EnwaveColors.OnAccent else EnwaveColors.TextPrimary,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Putar Otomatis Lagu Serupa", color = EnwaveColors.TextPrimary, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    Switch(
                        checked = state.autoPlayEnabled,
                        onCheckedChange = onToggleAutoPlay,
                        colors = SwitchDefaults.colors(checkedThumbColor = EnwaveColors.OnAccent, checkedTrackColor = EnwaveColors.Accent)
                    )
                }
            }
        }
    }
}

/**
 * Clean monochrome EQ profile bar preview reflecting actual slider dB gains
 * without continuous decorative infinite animation (PRD B1).
 */
@Composable
private fun StaticEqCurvePreview(bandsDb: List<Float>, isPlaying: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(42.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(EnwaveColors.SurfaceElevated)
            .border(1.dp, EnwaveColors.Border, RoundedCornerShape(12.dp))
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Bottom
    ) {
        val count = bandsDb.size.coerceAtLeast(10)
        for (i in 0 until count) {
            val db = bandsDb.getOrElse(i) { 0f }.coerceIn(-10f, 10f)
            val fraction = ((db + 10f) / 20f).coerceIn(0.18f, 1f)
            Box(
                modifier = Modifier
                    .width(6.dp)
                    .height((26f * fraction).dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(if (isPlaying) EnwaveColors.Accent else EnwaveColors.TextMuted.copy(alpha = 0.6f))
            )
        }
    }
}
