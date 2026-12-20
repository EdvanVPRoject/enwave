package com.enwave.music.wear

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.automirrored.rounded.VolumeDown
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.BluetoothConnected
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.Icon
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text

private val WearBg = Color(0xFF000000)
private val WearSurface = Color(0xFF16161A)
private val WearAccent = Color(0xFFFFFFFF)
private val WearHighlight = Color(0xFFE4E4E7)
private val WearRose = Color(0xFFF43F5E)
private val WearTextPrimary = Color(0xFFFAFAFA)
private val WearTextSecondary = Color(0xFFA1A1AA)

private enum class WatchPage {
    PLAYER, QUEUE, LIBRARY
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme {
                EnwaveWatchApp()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        WatchSyncRepository.refreshConnectionAndSync(this)
    }
}

@Composable
private fun EnwaveWatchApp() {
    val context = LocalContext.current
    val state by WatchSyncRepository.state.collectAsState()
    var page by remember { mutableStateOf(WatchPage.PLAYER) }

    LaunchedEffect(Unit) {
        WatchSyncRepository.refreshConnectionAndSync(context)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(WearBg)
    ) {
        when (page) {
            WatchPage.PLAYER -> NowPlayingWatchScreen(
                state = state,
                onPlayPause = { WatchSyncRepository.sendCommand(context, "play_pause") },
                onPrev = { WatchSyncRepository.sendCommand(context, "prev") },
                onNext = { WatchSyncRepository.sendCommand(context, "next") },
                onToggleFav = { WatchSyncRepository.sendCommand(context, "toggle_favorite") },
                onVolDown = { WatchSyncRepository.sendCommand(context, "vol_down") },
                onVolUp = { WatchSyncRepository.sendCommand(context, "vol_up") },
                onOpenQueue = { page = WatchPage.QUEUE },
                onOpenLibrary = { page = WatchPage.LIBRARY },
                onRefresh = { WatchSyncRepository.refreshConnectionAndSync(context) }
            )

            WatchPage.QUEUE -> QueueWatchScreen(
                state = state,
                onBack = { page = WatchPage.PLAYER },
                onSelectIndex = { idx ->
                    WatchSyncRepository.sendCommand(context, "jump_queue", mapOf("index" to idx))
                    page = WatchPage.PLAYER
                }
            )

            WatchPage.LIBRARY -> LibraryWatchScreen(
                state = state,
                onBack = { page = WatchPage.PLAYER },
                onPlayTrack = { trackId ->
                    WatchSyncRepository.sendCommand(context, "play_track_id", mapOf("trackId" to trackId))
                    page = WatchPage.PLAYER
                }
            )
        }
    }
}

@Composable
private fun NowPlayingWatchScreen(
    state: WatchPlaybackState,
    onPlayPause: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onToggleFav: () -> Unit,
    onVolDown: () -> Unit,
    onVolUp: () -> Unit,
    onOpenQueue: () -> Unit,
    onOpenLibrary: () -> Unit,
    onRefresh: () -> Unit
) {
    val progress = if (state.durationMs > 0L) {
        (state.positionMs.toFloat() / state.durationMs.toFloat()).coerceIn(0f, 1f)
    } else 0f

    Box(modifier = Modifier.fillMaxSize()) {
        // Outer circular playback progress ring for round Xiaomi Watch 2 bezel
        Canvas(modifier = Modifier.fillMaxSize().padding(4.dp)) {
            drawArc(
                color = WearSurface,
                startAngle = -90f,
                sweepAngle = 360f,
                useCenter = false,
                style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
            )
            if (progress > 0f) {
                drawArc(
                    color = WearHighlight,
                    startAngle = -90f,
                    sweepAngle = 360f * progress,
                    useCenter = false,
                    style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            // Top Bluetooth status pill
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.BluetoothConnected,
                    contentDescription = null,
                    tint = if (state.connectedPhoneName != null) WearHighlight else WearTextSecondary,
                    modifier = Modifier.size(12.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = state.connectedPhoneName?.let { "ENWave · BT" } ?: "ENWave · Offline",
                    color = if (state.connectedPhoneName != null) WearHighlight else WearTextSecondary,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            }

            // Track Title & Artist
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp)
            ) {
                Text(
                    text = state.title,
                    color = WearTextPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = if (state.quality.isBlank()) state.artist else "${state.quality} · ${state.artist}",
                    color = WearTextSecondary,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Main Transport Controls (Prev / Play-Pause / Next)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Button(
                    onClick = onPrev,
                    modifier = Modifier.size(40.dp),
                    colors = ButtonDefaults.buttonColors(backgroundColor = WearSurface)
                ) {
                    Icon(Icons.Rounded.SkipPrevious, contentDescription = "Prev", tint = WearTextPrimary, modifier = Modifier.size(22.dp))
                }

                Button(
                    onClick = onPlayPause,
                    modifier = Modifier.size(54.dp),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(backgroundColor = WearAccent)
                ) {
                    Icon(
                        imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = "Play/Pause",
                        tint = Color.Black,
                        modifier = Modifier.size(30.dp)
                    )
                }

                Button(
                    onClick = onNext,
                    modifier = Modifier.size(40.dp),
                    colors = ButtonDefaults.buttonColors(backgroundColor = WearSurface)
                ) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = "Next", tint = WearTextPrimary, modifier = Modifier.size(22.dp))
                }
            }

            // Bottom quick actions: Like, Vol-, Vol+, Queue, Library (centered inside round bezel safe zone)
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)
            ) {
                Button(
                    onClick = onToggleFav,
                    modifier = Modifier.size(32.dp),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(backgroundColor = WearSurface)
                ) {
                    Icon(
                        imageVector = if (state.isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        contentDescription = "Suka",
                        tint = if (state.isFavorite) WearRose else WearTextPrimary,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Button(
                    onClick = onVolDown,
                    modifier = Modifier.size(32.dp),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(backgroundColor = WearSurface)
                ) {
                    Icon(Icons.AutoMirrored.Rounded.VolumeDown, contentDescription = "Vol -", tint = WearTextPrimary, modifier = Modifier.size(16.dp))
                }
                Button(
                    onClick = onVolUp,
                    modifier = Modifier.size(32.dp),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(backgroundColor = WearSurface)
                ) {
                    Icon(Icons.AutoMirrored.Rounded.VolumeUp, contentDescription = "Vol +", tint = WearTextPrimary, modifier = Modifier.size(16.dp))
                }
                Button(
                    onClick = onOpenQueue,
                    modifier = Modifier.size(32.dp),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(backgroundColor = WearSurface)
                ) {
                    Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = "Antrean", tint = WearHighlight, modifier = Modifier.size(16.dp))
                }
                Button(
                    onClick = if (state.connectedPhoneName == null) onRefresh else onOpenLibrary,
                    modifier = Modifier.size(32.dp),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(backgroundColor = WearSurface)
                ) {
                    Icon(
                        imageVector = if (state.connectedPhoneName == null) Icons.Rounded.Refresh else Icons.Rounded.LibraryMusic,
                        contentDescription = "Pustaka",
                        tint = WearHighlight,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun QueueWatchScreen(
    state: WatchPlaybackState,
    onBack: () -> Unit,
    onSelectIndex: (Int) -> Unit
) {
    ScalingLazyColumn(
        modifier = Modifier.fillMaxSize().background(WearBg),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        item {
            Chip(
                onClick = onBack,
                label = { Text("← Kembali ke Player", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) },
                colors = ChipDefaults.chipColors(backgroundColor = WearSurface, contentColor = WearHighlight),
                modifier = Modifier.fillMaxWidth()
            )
        }
        item {
            Text(
                text = "Antrean (${state.queue.size})",
                color = WearTextSecondary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
        if (state.queue.isEmpty()) {
            item {
                Text(
                    text = "Belum ada antrean di HP",
                    color = WearTextSecondary,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            }
        } else {
            items(state.queue, key = { "q_${it.queueIndex}_${it.id}" }) { track ->
                val isCur = track.queueIndex == state.currentIndex
                Chip(
                    onClick = { if (track.queueIndex >= 0) onSelectIndex(track.queueIndex) },
                    label = {
                        Text(
                            text = track.title,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = if (isCur) WearHighlight else WearTextPrimary,
                            fontSize = 13.sp,
                            fontWeight = if (isCur) FontWeight.Bold else FontWeight.Medium
                        )
                    },
                    secondaryLabel = {
                        Text(
                            text = track.artist,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = WearTextSecondary,
                            fontSize = 11.sp
                        )
                    },
                    colors = ChipDefaults.chipColors(backgroundColor = WearSurface),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
private fun LibraryWatchScreen(
    state: WatchPlaybackState,
    onBack: () -> Unit,
    onPlayTrack: (String) -> Unit
) {
    ScalingLazyColumn(
        modifier = Modifier.fillMaxSize().background(WearBg),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 22.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        item {
            Chip(
                onClick = onBack,
                label = { Text("← Kembali ke Player", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) },
                colors = ChipDefaults.chipColors(backgroundColor = WearSurface, contentColor = WearHighlight),
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (state.favorites.isNotEmpty()) {
            item {
                Text(
                    text = "Lagu Disukai (${state.favorites.size})",
                    color = WearRose,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            items(state.favorites, key = { "fav_${it.id}" }) { track ->
                Chip(
                    onClick = { onPlayTrack(track.id) },
                    label = {
                        Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, color = WearTextPrimary)
                    },
                    secondaryLabel = {
                        Text(track.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 11.sp, color = WearTextSecondary)
                    },
                    colors = ChipDefaults.chipColors(backgroundColor = WearSurface),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        if (state.history.isNotEmpty()) {
            item {
                Text(
                    text = "Terakhir Diputar",
                    color = WearHighlight,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
            items(state.history, key = { "hist_${it.id}" }) { track ->
                Chip(
                    onClick = { onPlayTrack(track.id) },
                    label = {
                        Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, color = WearTextPrimary)
                    },
                    secondaryLabel = {
                        Text(track.artist, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 11.sp, color = WearTextSecondary)
                    },
                    colors = ChipDefaults.chipColors(backgroundColor = WearSurface),
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        if (state.favorites.isEmpty() && state.history.isEmpty()) {
            item {
                Text(
                    text = "Putar atau sukai lagu di HP dulu agar muncul di jam",
                    color = WearTextSecondary,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            }
        }
    }
}
