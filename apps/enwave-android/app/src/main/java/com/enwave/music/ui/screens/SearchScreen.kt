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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enwave.music.model.DownloadProgress
import com.enwave.music.model.PlaybackState
import com.enwave.music.model.TrackItem
import com.enwave.music.ui.SearchFilter
import com.enwave.music.ui.components.LocalCoverImage
import com.enwave.music.ui.components.QualityBadgeChip
import com.enwave.music.ui.components.TrackArtwork
import com.enwave.music.ui.components.TrackRow
import com.enwave.music.ui.theme.EnwaveColors

private data class BrowseCard(val slug: String, val title: String, val coverRes: String)

@Composable
fun SearchScreen(
    query: String,
    filter: SearchFilter,
    results: List<TrackItem>,
    searching: Boolean,
    searchError: String? = null,
    searchHistory: List<String>,
    currentTrackId: String?,
    isPlaying: Boolean,
    favoriteIds: Set<String>,
    downloadedIds: Set<String>,
    downloadsMap: Map<String, DownloadProgress>,
    onQueryChange: (String) -> Unit,
    onSubmitSearch: (String) -> Unit,
    onFilterChange: (SearchFilter) -> Unit,
    onRemoveHistory: (String) -> Unit,
    onOpenCatalog: (String) -> Unit,
    onPlayTrack: (TrackItem) -> Unit,
    onPlayAllResults: (List<TrackItem>) -> Unit,
    onToggleFavorite: (TrackItem) -> Unit,
    onMoreTrack: (TrackItem) -> Unit,
    onAddToQueue: ((TrackItem) -> Unit)? = null
) {
    val focusManager = LocalFocusManager.current

    val filtered = remember(results, filter) {
        when (filter) {
            SearchFilter.ALL -> results
            SearchFilter.ORIGINAL -> results.filter { (it.category ?: "Original") == "Original" || it.category == "Cover / Versi" }
            SearchFilter.REMIX -> results.filter { it.category == "Remix / DJ" }
            SearchFilter.LONG_MIX -> results.filter { it.category == "Mix Panjang" }
            SearchFilter.DOWNLOADABLE -> results.filter { com.enwave.music.data.OfflineDownloadManager.isTrackDownloadable(it) }
        }
    }

    val browseCards = remember {
        listOf(
            BrowseCard("viral-id", "Viral Indonesia", "cover_viral_id"),
            BrowseCard("viral-global", "Viral Global", "cover_viral_global"),
            BrowseCard("viral-social", "Trending TikTok & YT", "cover_viral_social"),
            BrowseCard("indie-id", "Indie Indonesia", "cover_indie_id"),
            BrowseCard("acoustic-chill", "Acoustic & Chill", "cover_viral_global")
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(EnwaveColors.Background)
    ) {
        // Search Header
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            Text(
                text = "Cari",
                color = EnwaveColors.TextPrimary,
                fontSize = 24.sp,
                fontWeight = FontWeight.ExtraBold
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text("Judul lagu, penyanyi, atau mood…", color = EnwaveColors.TextMuted, fontSize = 14.sp) },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null, tint = EnwaveColors.TextSecondary) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { onQueryChange("") }) {
                            Icon(Icons.Rounded.Close, contentDescription = "Hapus", tint = EnwaveColors.TextSecondary)
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        focusManager.clearFocus()
                        onSubmitSearch(query)
                    }
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = EnwaveColors.SurfaceElevated,
                    unfocusedContainerColor = EnwaveColors.SurfaceElevated,
                    focusedBorderColor = EnwaveColors.Accent,
                    unfocusedBorderColor = EnwaveColors.Border,
                    focusedTextColor = EnwaveColors.TextPrimary,
                    unfocusedTextColor = EnwaveColors.TextPrimary
                ),
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (query.isNotBlank()) {
            // Filter Chips
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(SearchFilter.entries) { f ->
                    val selected = filter == f
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(20.dp))
                            .background(if (selected) EnwaveColors.Accent else EnwaveColors.SurfaceElevated)
                            .border(
                                1.dp,
                                if (selected) EnwaveColors.Accent else EnwaveColors.Border,
                                RoundedCornerShape(20.dp)
                            )
                            .clickable { onFilterChange(f) }
                            .padding(horizontal = 14.dp, vertical = 7.dp)
                    ) {
                        Text(
                            text = f.label,
                            color = if (selected) EnwaveColors.OnAccent else EnwaveColors.TextPrimary,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 16.dp)
        ) {
            if (query.isBlank()) {
                // Recent Searches
                if (searchHistory.isNotEmpty()) {
                    item {
                        Text(
                            text = "Pencarian Terakhir",
                            color = EnwaveColors.TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                        )
                    }
                    items(searchHistory, key = { "sh_$it" }) { item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSubmitSearch(item) }
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.History, contentDescription = null, tint = EnwaveColors.TextMuted, modifier = Modifier.size(19.dp))
                            Spacer(Modifier.width(12.dp))
                            Text(item, color = EnwaveColors.TextPrimary, fontSize = 14.sp, modifier = Modifier.weight(1f))
                            IconButton(onClick = { onRemoveHistory(item) }, modifier = Modifier.size(30.dp)) {
                                Icon(Icons.Rounded.Close, contentDescription = "Hapus", tint = EnwaveColors.TextMuted, modifier = Modifier.size(16.dp))
                            }
                        }
                    }
                }

                // Browse Collections
                item {
                    Text(
                        text = "Jelajahi Koleksi",
                        color = EnwaveColors.TextPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                    )
                    Column(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        browseCards.chunked(2).forEach { rowCards ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                rowCards.forEach { card ->
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(92.dp)
                                            .clip(RoundedCornerShape(14.dp))
                                            .border(1.dp, EnwaveColors.Border, RoundedCornerShape(14.dp))
                                            .clickable { onOpenCatalog(card.slug) }
                                    ) {
                                        LocalCoverImage(resName = card.coverRes, modifier = Modifier.fillMaxSize())
                                        Box(
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .background(
                                                    Brush.verticalGradient(
                                                        listOf(Color.Black.copy(alpha = 0.2f), Color.Black.copy(alpha = 0.82f))
                                                    )
                                                )
                                        )
                                        Text(
                                            text = card.title,
                                            color = Color.White,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier
                                                .align(Alignment.BottomStart)
                                                .padding(10.dp)
                                        )
                                    }
                                }
                                if (rowCards.size == 1) Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            } else if (searching && filtered.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = EnwaveColors.Accent)
                    }
                }
            } else if (searchError != null && filtered.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 42.dp, horizontal = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = searchError,
                            color = EnwaveColors.TextSecondary,
                            fontSize = 14.sp
                        )
                        Button(
                            onClick = { onSubmitSearch(query) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = EnwaveColors.Accent, contentColor = EnwaveColors.OnAccent)
                        ) {
                            Text("Coba Lagi", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            } else if (filtered.isEmpty() && results.isNotEmpty() && filter != SearchFilter.ALL) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 42.dp, horizontal = 24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = "Tidak ada hasil pada filter \"${filter.label}\".",
                            color = EnwaveColors.TextSecondary,
                            fontSize = 14.sp
                        )
                        Button(
                            onClick = { onFilterChange(SearchFilter.ALL) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = EnwaveColors.Accent, contentColor = EnwaveColors.OnAccent)
                        ) {
                            Text("Tampilkan Semua (${results.size})", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            } else if (filtered.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp, horizontal = 24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "Tidak ada lagu yang cocok untuk \"$query\"",
                            color = EnwaveColors.TextSecondary,
                            fontSize = 14.sp
                        )
                    }
                }
            } else {
                if (searching) {
                    item(key = "progressive_loading_banner") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(
                                color = EnwaveColors.Accent,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(14.dp)
                            )
                            Text(
                                text = "Menampilkan hasil lokal · memuat hasil jaringan…",
                                color = EnwaveColors.TextSecondary,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
                // Featured Top Result + Explicit "Putar semua hasil" action
                val top = filtered.first()
                val fullResultCount = filtered.count { it.source != com.enwave.music.model.TrackSource.ITUNES_PREVIEW }
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Hasil Terbaik",
                            color = EnwaveColors.TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                        if (fullResultCount > 1) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(18.dp))
                                    .background(EnwaveColors.SurfaceElevated)
                                    .border(1.dp, EnwaveColors.Border, RoundedCornerShape(18.dp))
                                    .clickable { onPlayAllResults(filtered) }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    tint = EnwaveColors.StatusHighlight,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Putar semua hasil",
                                    color = EnwaveColors.StatusHighlight,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(EnwaveColors.SurfaceElevated)
                            .border(1.dp, EnwaveColors.Border, RoundedCornerShape(16.dp))
                            .clickable { onPlayTrack(top) }
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TrackArtwork(url = top.artworkUrl, size = 68.dp, cornerRadius = 12.dp)
                        Spacer(Modifier.width(14.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = top.title,
                                color = EnwaveColors.TextPrimary,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = top.artist,
                                color = EnwaveColors.TextSecondary,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(6.dp))
                            QualityBadgeChip(label = top.qualityBadgeLabel(), highlight = true)
                        }
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(EnwaveColors.Accent)
                                .clickable { onPlayTrack(top) },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = "Putar", tint = EnwaveColors.OnAccent, modifier = Modifier.size(26.dp))
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }

                // Remaining results (tapping a single result plays ONLY that song)
                itemsIndexed(filtered.drop(1), key = { idx, track -> "sr_${idx}_${track.id}" }) { _, track ->
                    TrackRow(
                        track = track,
                        isCurrentTrack = currentTrackId == track.id,
                        isPlaying = isPlaying,
                        isFavorite = track.id in favoriteIds,
                        isDownloaded = track.id in downloadedIds,
                        downloadProgress = downloadsMap[track.id],
                        onClick = { onPlayTrack(track) },
                        onFavoriteClick = { onToggleFavorite(track) },
                        onMoreClick = { onMoreTrack(track) },
                        onSwipeToQueue = onAddToQueue?.let { cb -> { cb(track) } }
                    )
                }
            }
        }
    }
}
