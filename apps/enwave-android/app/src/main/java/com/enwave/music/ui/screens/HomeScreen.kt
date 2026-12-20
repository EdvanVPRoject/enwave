package com.enwave.music.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enwave.music.R
import com.enwave.music.model.CatalogDetail
import com.enwave.music.model.PlayHistoryEntry
import com.enwave.music.model.TrackItem
import com.enwave.music.ui.HomeUiState
import com.enwave.music.ui.components.LocalCoverImage
import com.enwave.music.ui.components.TrackArtwork
import com.enwave.music.ui.components.TrackRow
import com.enwave.music.ui.theme.EnwaveColors
import java.util.Calendar

private val ONBOARDING_ARTISTS = listOf(
    "Hindia", "Tulus", "Bernadya", "Fourtwnty", "Nadin Amizah", "Kunto Aji", "The Weeknd", "SZA"
)
private val ONBOARDING_GENRES = listOf(
    "Pop Indonesia", "Indie & Folk", "Akustik Santai", "Lo-Fi & Chill", "Pop Global"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    homeState: HomeUiState,
    currentTrackId: String?,
    isPlaying: Boolean,
    history: List<PlayHistoryEntry>,
    favoriteIds: Set<String>,
    downloadedIds: Set<String>,
    desktopConnected: Boolean,
    onOpenSettings: () -> Unit,
    onRefresh: () -> Unit,
    onPrimaryPlay: () -> Unit,
    onSaveOnboarding: (List<String>, List<String>, Boolean) -> Unit,
    onToggleOnboardingExpanded: (Boolean) -> Unit,
    onOpenCatalog: (String) -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenHistory: () -> Unit,
    onPlayTrack: (TrackItem) -> Unit,
    onPlayCatalogTracks: (List<TrackItem>, Int) -> Unit,
    onToggleFavorite: (TrackItem) -> Unit,
    onMoreTrack: (TrackItem) -> Unit,
    onAddToQueue: ((TrackItem) -> Unit)? = null
) {
    val greeting = remember {
        when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
            in 4..10 -> "Selamat Pagi"
            in 11..14 -> "Selamat Siang"
            in 15..17 -> "Selamat Sore"
            else -> "Selamat Malam"
        }
    }

    val primary = homeState.primaryAction
    val isReturningUser = history.isNotEmpty() || favoriteIds.isNotEmpty()
    val showOnboardingBanner = homeState.onboardingExpanded ||
        (!isReturningUser && !homeState.onboardingDismissed && homeState.onboardingArtists.isEmpty())

    val readyCollections = remember(homeState) {
        listOfNotNull(
            homeState.viralId?.takeIf { it.tracks.isNotEmpty() },
            homeState.viralGlobal?.takeIf { it.tracks.isNotEmpty() },
            homeState.viralSocial?.takeIf { it.tracks.isNotEmpty() },
            homeState.indieId?.takeIf { it.tracks.isNotEmpty() },
            homeState.acousticChill?.takeIf { it.tracks.isNotEmpty() }
        ).ifEmpty {
            if (homeState.loading) {
                listOf(
                    CatalogDetail("viral-id", "Viral Indonesia", "Lagu populer di Indonesia", "cover_viral_id", emptyList()),
                    CatalogDetail("viral-global", "Viral Global", "Tangga lagu internasional", "cover_viral_global", emptyList()),
                    CatalogDetail("indie-id", "Indie Indonesia", "Fourtwnty, Hindia, Fiersa Besari", "cover_indie_id", emptyList())
                )
            } else emptyList()
        }
    }

    val recentTracks = homeState.recentlyPlayed.ifEmpty { history.take(10).map { it.track } }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(EnwaveColors.Background),
        contentPadding = PaddingValues(bottom = 20.dp)
    ) {
        // Minimal monochrome header — no repeated quality labels or empty counters
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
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
                            .size(34.dp)
                            .clip(RoundedCornerShape(8.dp))
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = greeting,
                            color = EnwaveColors.TextPrimary,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (desktopConnected) {
                            Text(
                                text = "Desktop terhubung",
                                color = EnwaveColors.TextSecondary,
                                fontSize = 11.sp,
                                maxLines = 1
                            )
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { onToggleOnboardingExpanded(!homeState.onboardingExpanded) },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            Icons.Rounded.Tune,
                            contentDescription = "Atur selera musik",
                            tint = if (homeState.onboardingExpanded) EnwaveColors.TextPrimary else EnwaveColors.TextSecondary
                        )
                    }
                    IconButton(onClick = onRefresh, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Muat ulang", tint = EnwaveColors.TextSecondary)
                    }
                    IconButton(onClick = onOpenSettings, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Rounded.Settings, contentDescription = "Pengaturan", tint = EnwaveColors.TextPrimary)
                    }
                }
            }
        }

        // Single Primary Music Action (matte #101010 surface, 10dp radius, no gradient/glow)
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(EnwaveColors.Surface)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (!primary.artworkUrl.isNullOrBlank()) {
                        TrackArtwork(url = primary.artworkUrl, size = 56.dp, cornerRadius = 8.dp)
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = primary.title,
                            color = EnwaveColors.TextPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = primary.subtitle,
                            color = EnwaveColors.TextSecondary,
                            fontSize = 13.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Button(
                        onClick = onPrimaryPlay,
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .semantics { contentDescription = primary.buttonLabel },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = EnwaveColors.Accent,
                            contentColor = EnwaveColors.OnAccent
                        )
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(primary.buttonLabel, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }

                if (primary.isResumeSession && primary.progressFraction != null) {
                    LinearProgressIndicator(
                        progress = { primary.progressFraction },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(2.dp)),
                        color = EnwaveColors.TextPrimary,
                        trackColor = EnwaveColors.SurfaceHigh
                    )
                }
            }
        }

        // Offline / Failed state notice (only when offline and no catalogs available)
        if (homeState.offlineError && !homeState.loading) {
            item {
                Spacer(Modifier.height(14.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(EnwaveColors.Surface)
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.CloudOff, contentDescription = null, tint = EnwaveColors.Amber, modifier = Modifier.size(18.dp))
                        Text("Sedang offline", color = EnwaveColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    }
                    Text(
                        text = if (downloadedIds.isNotEmpty()) {
                            "Tersedia ${downloadedIds.size} lagu unduhan di perangkat."
                        } else {
                            "Periksa sambungan internet lalu coba muat ulang."
                        },
                        color = EnwaveColors.TextSecondary,
                        fontSize = 13.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = onRefresh,
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp)
                        ) {
                            Text("Coba lagi", color = EnwaveColors.TextPrimary, fontWeight = FontWeight.SemiBold)
                        }
                        if (downloadedIds.isNotEmpty()) {
                            Button(
                                onClick = onOpenDownloads,
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = EnwaveColors.Accent, contentColor = EnwaveColors.OnAccent)
                            ) {
                                Text("Buka Unduhan", fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            }
        }

        // Compact onboarding strip — placed only when explicitly opened, OR compactly below first music row for new users
        // so the first cover artwork stays immediately visible above the fold on 360dp!
        if (homeState.onboardingExpanded) {
            item {
                Spacer(Modifier.height(14.dp))
                OnboardingPersonalizationCard(
                    initialArtists = homeState.onboardingArtists,
                    initialGenres = homeState.onboardingGenres,
                    onSave = { artists, genres -> onSaveOnboarding(artists, genres, true) },
                    onSkip = { onSaveOnboarding(homeState.onboardingArtists, homeState.onboardingGenres, true) }
                )
            }
        }

        // 1. Baru diputar (no duplicate "Lanjutkan Mendengar" heading!)
        if (recentTracks.isNotEmpty()) {
            item {
                Spacer(Modifier.height(18.dp))
                SectionHeader(title = "Baru diputar", actionLabel = "Semua", onAction = onOpenHistory)
                TrackCarouselRow(
                    tracks = recentTracks,
                    currentTrackId = currentTrackId,
                    onPlayTrack = onPlayTrack
                )
            }
        }

        // 2. Dibuat untuk kamu
        if (homeState.forYouTracks.isNotEmpty()) {
            item {
                Spacer(Modifier.height(20.dp))
                SectionHeader(title = "Dibuat untuk kamu")
                TrackCarouselRow(
                    tracks = homeState.forYouTracks,
                    currentTrackId = currentTrackId,
                    onPlayTrack = { tr ->
                        val idx = homeState.forYouTracks.indexOfFirst { it.id == tr.id }.coerceAtLeast(0)
                        onPlayCatalogTracks(homeState.forYouTracks, idx)
                    }
                )
            }
        }

        // 3. Karena kamu mendengarkan [artis] OR Pilihanmu · [artis]
        val spotlightTitle = homeState.artistSpotlightTitle
        if (!spotlightTitle.isNullOrBlank() && homeState.artistSpotlightTracks.isNotEmpty()) {
            item {
                Spacer(Modifier.height(20.dp))
                SectionHeader(title = spotlightTitle)
                TrackCarouselRow(
                    tracks = homeState.artistSpotlightTracks,
                    currentTrackId = currentTrackId,
                    onPlayTrack = { tr ->
                        val idx = homeState.artistSpotlightTracks.indexOfFirst { it.id == tr.id }.coerceAtLeast(0)
                        onPlayCatalogTracks(homeState.artistSpotlightTracks, idx)
                    }
                )
            }
        }

        // 4. Temukan artis baru
        if (homeState.discoverTracks.isNotEmpty()) {
            item {
                Spacer(Modifier.height(20.dp))
                SectionHeader(title = "Temukan artis baru")
                TrackCarouselRow(
                    tracks = homeState.discoverTracks,
                    currentTrackId = currentTrackId,
                    onPlayTrack = { tr ->
                        val idx = homeState.discoverTracks.indexOfFirst { it.id == tr.id }.coerceAtLeast(0)
                        onPlayCatalogTracks(homeState.discoverTracks, idx)
                    }
                )
            }
        }

        // 4b. Favorit lama (A4: disukai & terakhir diputar >= 30 hari lalu; tersembunyi jika kosong)
        if (homeState.forgottenFavorites.isNotEmpty()) {
            item {
                Spacer(Modifier.height(20.dp))
                SectionHeader(title = "Favorit lama")
                TrackCarouselRow(
                    tracks = homeState.forgottenFavorites,
                    currentTrackId = currentTrackId,
                    onPlayTrack = { tr ->
                        val idx = homeState.forgottenFavorites.indexOfFirst { it.id == tr.id }.coerceAtLeast(0)
                        onPlayCatalogTracks(homeState.forgottenFavorites, idx)
                    }
                )
            }
        }

        // 5. Trending (collections — clean borderless covers with 10dp radius)
        if (readyCollections.isNotEmpty()) {
            item {
                Spacer(Modifier.height(20.dp))
                SectionHeader(title = "Trending")
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    items(readyCollections, key = { it.slug }) { col ->
                        Column(
                            modifier = Modifier
                                .width(146.dp)
                                .clickable { onOpenCatalog(col.slug) }
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(146.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(EnwaveColors.Surface)
                            ) {
                                LocalCoverImage(resName = col.localCoverResName, modifier = Modifier.fillMaxSize())
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(
                                text = col.title,
                                color = EnwaveColors.TextPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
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
        }

        // Compact onboarding card for brand-new users BELOW first visible music row (first cover stays visible on 360dp!)
        if (showOnboardingBanner && !homeState.onboardingExpanded) {
            item {
                Spacer(Modifier.height(18.dp))
                OnboardingPersonalizationCard(
                    initialArtists = homeState.onboardingArtists,
                    initialGenres = homeState.onboardingGenres,
                    onSave = { artists, genres -> onSaveOnboarding(artists, genres, true) },
                    onSkip = { onSaveOnboarding(emptyList(), emptyList(), true) }
                )
            }
        }

        val viralTracks = homeState.viralId?.tracks.orEmpty()
        if (homeState.loading && viralTracks.isEmpty() && homeState.forYouTracks.isEmpty()) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = EnwaveColors.Accent, modifier = Modifier.size(26.dp))
                }
            }
        } else if (viralTracks.isNotEmpty()) {
            item {
                Spacer(Modifier.height(18.dp))
                SectionHeader(
                    title = "Populer di Indonesia",
                    actionLabel = "Semua",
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
                    onMoreClick = { onMoreTrack(track) },
                    onSwipeToQueue = onAddToQueue?.let { cb -> { cb(track) } }
                )
            }
        }

        // Radio Live (strictly separated from algorithmic sessions, hidden when empty)
        if (homeState.radioLive.isNotEmpty()) {
            item {
                Spacer(Modifier.height(20.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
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
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            itemsIndexed(homeState.radioLive.take(5), key = { idx, st -> "radio_${idx}_${st.id}" }) { _, st ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 56.dp)
                        .clickable { onPlayTrack(st) }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(EnwaveColors.Surface),
                        contentAlignment = Alignment.Center
                    ) {
                        if (!st.artworkUrl.isNullOrBlank()) {
                            TrackArtwork(url = st.artworkUrl, size = 44.dp, cornerRadius = 8.dp)
                        } else {
                            Icon(Icons.Rounded.Radio, contentDescription = null, tint = EnwaveColors.TextPrimary)
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = st.title,
                            color = EnwaveColors.TextPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = st.artist,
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
}

@Composable
private fun TrackCarouselRow(
    tracks: List<TrackItem>,
    currentTrackId: String?,
    onPlayTrack: (TrackItem) -> Unit
) {
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(tracks, key = { it.id }) { t ->
            Column(
                modifier = Modifier
                    .width(128.dp)
                    .clickable { onPlayTrack(t) }
            ) {
                TrackArtwork(url = t.artworkUrl, size = 128.dp, cornerRadius = 10.dp)
                Spacer(Modifier.height(7.dp))
                Text(
                    text = t.title,
                    color = EnwaveColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = if (currentTrackId == t.id) FontWeight.Bold else FontWeight.SemiBold,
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OnboardingPersonalizationCard(
    initialArtists: List<String>,
    initialGenres: List<String>,
    onSave: (List<String>, List<String>) -> Unit,
    onSkip: () -> Unit
) {
    var selectedArtists by remember(initialArtists) { mutableStateOf(initialArtists.toSet()) }
    var selectedGenres by remember(initialGenres) { mutableStateOf(initialGenres.toSet()) }
    val canSave = selectedArtists.isNotEmpty() || selectedGenres.isNotEmpty()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(EnwaveColors.Surface)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = "Pilih artis atau nuansa favorit",
            color = EnwaveColors.TextPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ONBOARDING_ARTISTS.forEach { artist ->
                val active = artist in selectedArtists
                Box(
                    modifier = Modifier
                        .defaultMinSize(minHeight = 40.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (active) EnwaveColors.Accent else EnwaveColors.SurfaceHigh)
                        .clickable {
                            selectedArtists = if (active) selectedArtists - artist else selectedArtists + artist
                        }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = artist,
                        color = if (active) EnwaveColors.OnAccent else EnwaveColors.TextPrimary,
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                    )
                }
            }
            ONBOARDING_GENRES.forEach { genre ->
                val active = genre in selectedGenres
                Box(
                    modifier = Modifier
                        .defaultMinSize(minHeight = 40.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (active) EnwaveColors.Accent else EnwaveColors.SurfaceHigh)
                        .clickable {
                            selectedGenres = if (active) selectedGenres - genre else selectedGenres + genre
                        }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = genre,
                        color = if (active) EnwaveColors.OnAccent else EnwaveColors.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                    )
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = onSkip,
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp)
            ) {
                Text("Lewati", color = EnwaveColors.TextSecondary, fontWeight = FontWeight.SemiBold)
            }
            Button(
                onClick = { onSave(selectedArtists.toList(), selectedGenres.toList()) },
                enabled = canSave,
                modifier = Modifier.weight(1f).defaultMinSize(minHeight = 48.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = EnwaveColors.Accent,
                    contentColor = EnwaveColors.OnAccent,
                    disabledContainerColor = EnwaveColors.SurfaceHigh,
                    disabledContentColor = EnwaveColors.TextMuted
                )
            ) {
                Text("Simpan", fontWeight = FontWeight.Bold)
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
            .padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            color = EnwaveColors.TextPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (actionLabel != null && onAction != null) {
            Text(
                text = actionLabel,
                color = EnwaveColors.TextSecondary,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onAction)
                    .padding(horizontal = 8.dp, vertical = 12.dp)
            )
        }
    }
}
