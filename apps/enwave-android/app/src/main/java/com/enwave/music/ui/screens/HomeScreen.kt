package com.enwave.music.ui.screens

import androidx.compose.foundation.Image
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.Whatshot
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enwave.music.R
import com.enwave.music.model.CatalogDetail
import com.enwave.music.model.PlayHistoryEntry
import com.enwave.music.model.PlaybackState
import com.enwave.music.model.TrackItem
import com.enwave.music.ui.HomeUiState
import com.enwave.music.ui.components.LocalCoverImage
import com.enwave.music.ui.components.QualityBadgeChip
import com.enwave.music.ui.components.TrackArtwork
import com.enwave.music.ui.components.TrackRow
import com.enwave.music.ui.theme.EnwaveColors
import java.util.Calendar

private data class QuickTile(
    val title: String,
    val icon: ImageVector,
    val accent: Color,
    val onClick: () -> Unit
)

@Composable
fun HomeScreen(
    homeState: HomeUiState,
    currentTrackId: String?,
    isPlaying: Boolean,
    history: List<PlayHistoryEntry>,
    favoriteIds: Set<String>,
    downloadedIds: Set<String>,
    qualityBadge: String,
    desktopConnected: Boolean,
    onOpenSettings: () -> Unit,
    onRefresh: () -> Unit,
    onOpenCatalog: (String) -> Unit,
    onOpenFavorites: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenHistory: () -> Unit,
    onPlayTrack: (TrackItem) -> Unit,
    onPlayCatalogTracks: (List<TrackItem>, Int) -> Unit,
    onToggleFavorite: (TrackItem) -> Unit,
    onMoreTrack: (TrackItem) -> Unit
) {
    val greeting = remember {
        when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
            in 4..10 -> "Selamat Pagi"
            in 11..14 -> "Selamat Siang"
            in 15..17 -> "Selamat Sore"
            else -> "Selamat Malam"
        }
    }

    val quickTiles = remember(onOpenCatalog, onOpenFavorites, onOpenDownloads, onOpenHistory) {
        listOf(
            QuickTile("Viral Indonesia", Icons.Rounded.Whatshot, EnwaveColors.Accent) { onOpenCatalog("viral-id") },
            QuickTile("Viral Global", Icons.Rounded.Public, EnwaveColors.Cyan) { onOpenCatalog("viral-global") },
            QuickTile("Trending TikTok & YT", Icons.AutoMirrored.Rounded.TrendingUp, EnwaveColors.Amber) { onOpenCatalog("viral-social") },
            QuickTile("Lagu Disukai", Icons.Rounded.Favorite, EnwaveColors.Rose) { onOpenFavorites() },
            QuickTile("Unduhan Offline", Icons.Rounded.DownloadDone, EnwaveColors.Emerald) { onOpenDownloads() },
            QuickTile("Terakhir Diputar", Icons.Rounded.History, Color(0xFFA78BFA)) { onOpenHistory() }
        )
    }

    val collections = remember(homeState) {
        listOfNotNull(
            homeState.viralId ?: CatalogDetail("viral-id", "Viral Indonesia", "Lagu populer & viral di Indonesia", "cover_viral_id", emptyList()),
            homeState.viralGlobal ?: CatalogDetail("viral-global", "Viral Global", "Tangga lagu internasional", "cover_viral_global", emptyList()),
            homeState.viralSocial ?: CatalogDetail("viral-social", "Trending TikTok & YT", "Ramai di TikTok & media sosial", "cover_viral_social", emptyList()),
            homeState.indieId ?: CatalogDetail("indie-id", "Indie Indonesia", "Fourtwnty, Hindia, Fiersa Besari", "cover_indie_id", emptyList()),
            homeState.acousticChill ?: CatalogDetail("acoustic-chill", "Acoustic & Chill", "Akustik, jazz lembut & santai", "cover_viral_global", emptyList())
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(EnwaveColors.Background),
        contentPadding = PaddingValues(bottom = 16.dp)
    ) {
        // Header
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_enwave_brand),
                        contentDescription = "ENWave",
                        modifier = Modifier
                            .size(38.dp)
                            .clip(RoundedCornerShape(10.dp))
                    )
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(
                            text = greeting,
                            color = EnwaveColors.TextPrimary,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        Spacer(Modifier.height(3.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            QualityBadgeChip(label = "Audio: $qualityBadge", highlight = true)
                            if (desktopConnected) {
                                Box(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(EnwaveColors.Accent.copy(alpha = 0.16f))
                                        .padding(horizontal = 6.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = "Desktop Aktif",
                                        color = EnwaveColors.Emerald,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onRefresh) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Muat Ulang", tint = EnwaveColors.TextSecondary)
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Rounded.Settings, contentDescription = "Pengaturan", tint = EnwaveColors.TextPrimary)
                    }
                }
            }
        }

        // 6 Seamless Home Quick Shortcut Tiles (2x3 grid)
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                quickTiles.chunked(2).forEach { rowTiles ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        rowTiles.forEach { tile ->
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .height(56.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(EnwaveColors.SurfaceElevated)
                                    .border(1.dp, EnwaveColors.Border, RoundedCornerShape(12.dp))
                                    .clickable(onClick = tile.onClick)
                                    .padding(horizontal = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(RoundedCornerShape(9.dp))
                                        .background(tile.accent.copy(alpha = 0.16f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = tile.icon,
                                        contentDescription = null,
                                        tint = tile.accent,
                                        modifier = Modifier.size(19.dp)
                                    )
                                }
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    text = tile.title,
                                    color = EnwaveColors.TextPrimary,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    lineHeight = 16.sp,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }

        // Recently Played Carousel
        if (history.isNotEmpty()) {
            item {
                Spacer(Modifier.height(22.dp))
                SectionHeader(title = "Terakhir Diputar", actionLabel = "Lihat Semua", onAction = onOpenHistory)
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(history.take(10), key = { it.track.id }) { entry ->
                        val t = entry.track
                        Column(
                            modifier = Modifier
                                .width(126.dp)
                                .clickable { onPlayTrack(t) }
                        ) {
                            TrackArtwork(url = t.artworkUrl, size = 126.dp, cornerRadius = 14.dp)
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = t.title,
                                color = if (currentTrackId == t.id) EnwaveColors.Emerald else EnwaveColors.TextPrimary,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = t.artist,
                                color = EnwaveColors.TextSecondary,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }

        // Charts & Collections Carousel
        item {
            Spacer(Modifier.height(24.dp))
            SectionHeader(title = "Tangga Lagu & Koleksi")
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                items(collections, key = { it.slug }) { col ->
                    Column(
                        modifier = Modifier
                            .width(156.dp)
                            .clickable { onOpenCatalog(col.slug) }
                    ) {
                        Box(
                            modifier = Modifier
                                .size(156.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .border(1.dp, EnwaveColors.Border, RoundedCornerShape(16.dp))
                        ) {
                            LocalCoverImage(resName = col.localCoverResName, modifier = Modifier.fillMaxSize())
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f))
                                        )
                                    )
                            )
                            if (col.tracks.isNotEmpty()) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .padding(10.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color.Black.copy(alpha = 0.65f))
                                        .padding(horizontal = 8.dp, vertical = 3.dp)
                                ) {
                                    Text(
                                        "${col.tracks.size} lagu",
                                        color = EnwaveColors.Emerald,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = col.title,
                            color = EnwaveColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = col.subtitle,
                            color = EnwaveColors.TextSecondary,
                            fontSize = 12.sp,
                            maxLines = 2,
                            lineHeight = 16.sp,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // Featured Viral Indonesia Tracks Preview
        val viralTracks = homeState.viralId?.tracks.orEmpty()
        if (homeState.loading && viralTracks.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 32.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = EnwaveColors.Accent, modifier = Modifier.size(28.dp))
                }
            }
        } else if (viralTracks.isNotEmpty()) {
            item {
                Spacer(Modifier.height(24.dp))
                SectionHeader(
                    title = "Populer di Indonesia",
                    actionLabel = "Lihat Semua",
                    onAction = { onOpenCatalog("viral-id") }
                )
            }
            itemsIndexed(viralTracks.take(6), key = { idx, track -> "home_viral_${idx}_${track.id}" }) { idx, track ->
                TrackRow(
                    track = track,
                    isCurrentTrack = currentTrackId == track.id,
                    isPlaying = isPlaying,
                    isFavorite = track.id in favoriteIds,
                    isDownloaded = track.id in downloadedIds,
                    onClick = { onPlayCatalogTracks(viralTracks, idx) },
                    onFavoriteClick = { onToggleFavorite(track) },
                    onMoreClick = { onMoreTrack(track) }
                )
            }
        }

        // Radio Live FLAC
        if (homeState.radioLive.isNotEmpty()) {
            item {
                Spacer(Modifier.height(22.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(EnwaveColors.Rose)
                    )
                    Text(
                        text = "Radio Live",
                        color = EnwaveColors.TextPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            itemsIndexed(homeState.radioLive.take(5), key = { idx, st -> "radio_${idx}_${st.id}" }) { _, st ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onPlayTrack(st) }
                        .padding(horizontal = 16.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(46.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(EnwaveColors.SurfaceElevated),
                        contentAlignment = Alignment.Center
                    ) {
                        if (!st.artworkUrl.isNullOrBlank()) {
                            TrackArtwork(url = st.artworkUrl, size = 46.dp, cornerRadius = 10.dp)
                        } else {
                            Icon(Icons.Rounded.Radio, contentDescription = null, tint = EnwaveColors.Emerald)
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = st.title,
                            color = if (currentTrackId == st.id) EnwaveColors.Emerald else EnwaveColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${st.artist} · ${st.formatLabel}",
                            color = EnwaveColors.TextSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    QualityBadgeChip(label = st.qualityBadgeLabel())
                }
            }
        }
    }
}

@Composable
private fun SectionHeader(
    title: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            color = EnwaveColors.TextPrimary,
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold
        )
        if (actionLabel != null && onAction != null) {
            Text(
                text = actionLabel,
                color = EnwaveColors.Emerald,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onAction)
                    .padding(horizontal = 6.dp, vertical = 4.dp)
            )
        }
    }
}
