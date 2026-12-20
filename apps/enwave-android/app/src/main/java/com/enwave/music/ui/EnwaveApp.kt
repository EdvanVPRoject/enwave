package com.enwave.music.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.enwave.music.ui.components.MiniPlayerBar
import com.enwave.music.ui.components.PlaylistPickerDialog
import com.enwave.music.ui.components.SettingsDialog
import com.enwave.music.ui.components.TrackActionSheet
import com.enwave.music.ui.screens.CatalogDetailScreen
import com.enwave.music.ui.screens.DownloadsDetailScreen
import com.enwave.music.ui.screens.HistoryDetailScreen
import com.enwave.music.ui.screens.HomeScreen
import com.enwave.music.ui.screens.LibraryScreen
import com.enwave.music.ui.screens.NowPlayingLogic
import com.enwave.music.ui.screens.NowPlayingScreen
import com.enwave.music.ui.screens.PlaylistDetailScreen
import com.enwave.music.ui.screens.RecallScreen
import com.enwave.music.ui.screens.SearchScreen
import com.enwave.music.ui.screens.SimpleTrackCollectionScreen
import com.enwave.music.ui.screens.rememberReducedMotion
import com.enwave.music.ui.theme.EnwaveColors
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

@Composable
fun EnwaveApp(
    viewModel: EnwaveViewModel,
    onMoveToBackground: () -> Unit
) {
    val backStack by viewModel.backStack.collectAsState()
    val currentDest = backStack.lastOrNull() ?: NavDestination.Home
    val isPlayerExpanded by viewModel.isPlayerExpanded.collectAsState()
    val reducedMotion = rememberReducedMotion()
    val overlayAnimMs = NowPlayingLogic.transitionDurationMs(reducedMotion, 180)

    val activeTrackStatus by remember(viewModel) {
        viewModel.playbackState
            .map { Pair(it.currentTrack?.id, it.isPlaying) }
            .distinctUntilChanged()
    }.collectAsState(initial = Pair(null, false))
    val currentTrackId = activeTrackStatus.first
    val isPlaying = activeTrackStatus.second
    val settings by viewModel.settings.collectAsState()
    val homeState by viewModel.homeState.collectAsState()
    val favorites by viewModel.favorites.collectAsState()
    val favoriteIds by viewModel.favoriteIds.collectAsState()
    val playlists by viewModel.playlists.collectAsState()
    val history by viewModel.history.collectAsState()
    val recallSummary by viewModel.recallSummary.collectAsState()
    val offlineRecords by viewModel.offlineRecords.collectAsState()
    val downloadsMap by viewModel.downloadProgress.collectAsState()
    val remoteSync by viewModel.remoteSync.collectAsState()

    val activeCatalog by viewModel.activeCatalog.collectAsState()
    val loadingCatalog by viewModel.loadingCatalog.collectAsState()
    val activePlaylist by viewModel.activePlaylist.collectAsState()

    val searchQuery by viewModel.searchQuery.collectAsState()
    val searchFilter by viewModel.searchFilter.collectAsState()
    val searchResults by viewModel.searchResults.collectAsState()
    val searching by viewModel.searching.collectAsState()
    val searchError by viewModel.searchError.collectAsState()
    val searchHistory by viewModel.searchHistory.collectAsState()

    val actionSheetTrack by viewModel.actionSheetTrack.collectAsState()
    val playlistPickerTrack by viewModel.playlistPickerTrack.collectAsState()
    val showSettings by viewModel.showSettings.collectAsState()
    val toast by viewModel.toast.collectAsState()

    val downloadedIds = remember(offlineRecords) { offlineRecords.map { it.track.id }.toSet() }

    // True step-back navigation: closes dialogs/sheets/player/search/pages one by one before backgrounding
    BackHandler(enabled = true) {
        val consumed = viewModel.handleStepBack()
        if (!consumed) {
            onMoveToBackground()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(EnwaveColors.Background)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
        ) {
            Box(modifier = Modifier.weight(1f)) {
                when (currentDest) {
                    NavDestination.Home -> HomeScreen(
                        homeState = homeState,
                        currentTrackId = currentTrackId,
                        isPlaying = isPlaying,
                        history = history,
                        favoriteIds = favoriteIds,
                        downloadedIds = downloadedIds,
                        desktopConnected = remoteSync.connected,
                        onOpenSettings = { viewModel.setShowSettings(true) },
                        onRefresh = { viewModel.loadHomeData(forceRefresh = true) },
                        onPrimaryPlay = { viewModel.playHomePrimaryCta() },
                        onSaveOnboarding = { artists, genres, dismissed ->
                            viewModel.saveOnboardingPreferences(artists, genres, dismissed)
                        },
                        onToggleOnboardingExpanded = { viewModel.setOnboardingExpanded(it) },
                        onOpenCatalog = { viewModel.openCatalog(it) },
                        onOpenDownloads = { viewModel.openDownloads() },
                        onOpenHistory = { viewModel.openHistory() },
                        onPlayTrack = { viewModel.player.playTrack(it) },
                        onPlayCatalogTracks = { list, idx -> viewModel.player.playQueue(list, idx) },
                        onToggleFavorite = { viewModel.toggleFavorite(it) },
                        onMoreTrack = { viewModel.openActionSheet(it) },
                        onAddToQueue = { viewModel.addToQueueWithUndo(it) }
                    )

                    NavDestination.Search -> SearchScreen(
                        query = searchQuery,
                        filter = searchFilter,
                        results = searchResults,
                        searching = searching,
                        searchError = searchError,
                        searchHistory = searchHistory,
                        currentTrackId = currentTrackId,
                        isPlaying = isPlaying,
                        favoriteIds = favoriteIds,
                        downloadedIds = downloadedIds,
                        downloadsMap = downloadsMap,
                        onQueryChange = { viewModel.updateSearchQuery(it) },
                        onSubmitSearch = { viewModel.submitSearch(it) },
                        onFilterChange = { viewModel.setSearchFilter(it) },
                        onRemoveHistory = { viewModel.removeSearchHistoryItem(it) },
                        onOpenCatalog = { viewModel.openCatalog(it) },
                        onPlayTrack = { viewModel.player.playTrack(it) },
                        onPlayAllResults = { viewModel.player.playSearchResults(it) },
                        onToggleFavorite = { viewModel.toggleFavorite(it) },
                        onMoreTrack = { viewModel.openActionSheet(it) },
                        onAddToQueue = { viewModel.addToQueueWithUndo(it) }
                    )

                    NavDestination.Library -> LibraryScreen(
                        favoritesCount = favorites.size,
                        offlineCount = offlineRecords.size,
                        historyCount = history.size,
                        playlists = playlists,
                        onOpenFavorites = { viewModel.openFavorites() },
                        onOpenDownloads = { viewModel.openDownloads() },
                        onOpenHistory = { viewModel.openHistory() },
                        onOpenRecall = { viewModel.openRecall() },
                        onOpenPlaylist = { viewModel.openPlaylist(it) },
                        onCreatePlaylist = { viewModel.createPlaylist(it) },
                        onDeletePlaylist = { viewModel.deletePlaylist(it) }
                    )

                    is NavDestination.Catalog -> CatalogDetailScreen(
                        catalog = activeCatalog,
                        loading = loadingCatalog,
                        currentTrackId = currentTrackId,
                        isPlaying = isPlaying,
                        favoriteIds = favoriteIds,
                        downloadedIds = downloadedIds,
                        downloadsMap = downloadsMap,
                        onBack = { viewModel.handleStepBack() },
                        onPlayAll = { list, idx, shuf -> viewModel.player.playQueue(list, idx, shuf) },
                        onToggleFavorite = { viewModel.toggleFavorite(it) },
                        onMoreTrack = { viewModel.openActionSheet(it) },
                        onAddToQueue = { viewModel.addToQueueWithUndo(it) }
                    )

                    NavDestination.Favorites -> SimpleTrackCollectionScreen(
                        title = "Lagu Disukai",
                        subtitle = "${favorites.size} lagu favorit",
                        emptyMessage = "Belum ada lagu yang disukai. Ketuk ikon hati pada lagu favoritmu.",
                        tracks = favorites,
                        currentTrackId = currentTrackId,
                        isPlaying = isPlaying,
                        favoriteIds = favoriteIds,
                        downloadedIds = downloadedIds,
                        downloadsMap = downloadsMap,
                        onBack = { viewModel.handleStepBack() },
                        onPlayAll = { list, idx, shuf -> viewModel.player.playQueue(list, idx, shuf) },
                        onToggleFavorite = { viewModel.toggleFavorite(it) },
                        onMoreTrack = { viewModel.openActionSheet(it) },
                        onAddToQueue = { viewModel.addToQueueWithUndo(it) }
                    )

                    NavDestination.Downloads -> DownloadsDetailScreen(
                        records = offlineRecords,
                        currentTrackId = currentTrackId,
                        isPlaying = isPlaying,
                        favoriteIds = favoriteIds,
                        downloadsMap = downloadsMap,
                        onBack = { viewModel.handleStepBack() },
                        onPlayAll = { list, idx, shuf -> viewModel.player.playQueue(list, idx, shuf) },
                        onToggleFavorite = { viewModel.toggleFavorite(it) },
                        onMoreTrack = { viewModel.openActionSheet(it) },
                        onDeleteOffline = { viewModel.deleteOfflineTrack(it) },
                        onAddToQueue = { viewModel.addToQueueWithUndo(it) }
                    )

                    NavDestination.History -> HistoryDetailScreen(
                        entries = history,
                        currentTrackId = currentTrackId,
                        isPlaying = isPlaying,
                        favoriteIds = favoriteIds,
                        downloadedIds = downloadedIds,
                        downloadsMap = downloadsMap,
                        onBack = { viewModel.handleStepBack() },
                        onPlayAll = { list, idx, shuf -> viewModel.player.playQueue(list, idx, shuf) },
                        onToggleFavorite = { viewModel.toggleFavorite(it) },
                        onMoreTrack = { viewModel.openActionSheet(it) },
                        onAddToQueue = { viewModel.addToQueueWithUndo(it) }
                    )

                    NavDestination.Recall -> RecallScreen(
                        summary = recallSummary,
                        onBack = { viewModel.handleStepBack() },
                        onSelectWindow = { viewModel.loadRecallSummary(it) },
                        onToggleRecording = { viewModel.setRecallRecordingEnabled(it) },
                        onConfirmClearRecall = { viewModel.clearRecallData() }
                    )

                    is NavDestination.Playlist -> PlaylistDetailScreen(
                        playlist = activePlaylist,
                        currentTrackId = currentTrackId,
                        isPlaying = isPlaying,
                        favoriteIds = favoriteIds,
                        downloadedIds = downloadedIds,
                        downloadsMap = downloadsMap,
                        onBack = { viewModel.handleStepBack() },
                        onPlayAll = { list, idx, shuf -> viewModel.player.playQueue(list, idx, shuf) },
                        onToggleFavorite = { viewModel.toggleFavorite(it) },
                        onMoreTrack = { viewModel.openActionSheet(it) },
                        onRemoveFromPlaylist = { plId, tId -> viewModel.removeTrackFromPlaylist(plId, tId) },
                        onAddToQueue = { viewModel.addToQueueWithUndo(it) }
                    )
                }
            }

            // Floating Mini Player Bar (isolated recomposition scope)
            if (currentTrackId != null) {
                MiniPlayerBarHost(
                    viewModel = viewModel,
                    favoriteIds = favoriteIds
                )
            }

            // Bottom Navigation Bar (Beranda, Cari, Pustaka)
            NavigationBar(
                containerColor = EnwaveColors.Surface,
                tonalElevation = 0.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
            ) {
                val navColors = NavigationBarItemDefaults.colors(
                    selectedIconColor = EnwaveColors.StatusHighlight,
                    selectedTextColor = EnwaveColors.StatusHighlight,
                    unselectedIconColor = EnwaveColors.TextMuted,
                    unselectedTextColor = EnwaveColors.TextMuted,
                    indicatorColor = EnwaveColors.Accent.copy(alpha = 0.14f)
                )
                NavigationBarItem(
                    selected = currentDest == NavDestination.Home || currentDest is NavDestination.Catalog,
                    onClick = { viewModel.navigateToTab(NavDestination.Home) },
                    icon = { Icon(Icons.Rounded.Home, contentDescription = "Beranda") },
                    label = { Text("Beranda", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
                    colors = navColors
                )
                NavigationBarItem(
                    selected = currentDest == NavDestination.Search,
                    onClick = { viewModel.navigateToTab(NavDestination.Search) },
                    icon = { Icon(Icons.Rounded.Search, contentDescription = "Cari") },
                    label = { Text("Cari", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
                    colors = navColors
                )
                NavigationBarItem(
                    selected = currentDest == NavDestination.Library ||
                        currentDest == NavDestination.Favorites ||
                        currentDest == NavDestination.Downloads ||
                        currentDest == NavDestination.History ||
                        currentDest == NavDestination.Recall ||
                        currentDest is NavDestination.Playlist,
                    onClick = { viewModel.navigateToTab(NavDestination.Library) },
                    icon = { Icon(Icons.Rounded.LibraryMusic, contentDescription = "Pustaka") },
                    label = { Text("Pustaka", fontSize = 11.sp, fontWeight = FontWeight.SemiBold) },
                    colors = navColors
                )
            }
        }

        // Fullscreen NowPlaying Overlay (120–220ms transition, respects system reduced-motion)
        AnimatedVisibility(
            visible = isPlayerExpanded && currentTrackId != null,
            enter = slideInVertically(animationSpec = tween(overlayAnimMs), initialOffsetY = { it }) + fadeIn(tween(overlayAnimMs)),
            exit = slideOutVertically(animationSpec = tween(overlayAnimMs), targetOffsetY = { it }) + fadeOut(tween(overlayAnimMs))
        ) {
            NowPlayingScreenHost(
                viewModel = viewModel,
                preferredQuality = settings.preferredQuality,
                favoriteIds = favoriteIds,
                downloadedIds = downloadedIds,
                remoteSync = remoteSync
            )
        }

        // Toast Pill (with optional Undo action button)
        val playbackError by remember(viewModel) {
            viewModel.playbackState.map { it.errorMessage }.distinctUntilChanged()
        }.collectAsState(initial = null)
        val toastText = toast?.message ?: playbackError
        AnimatedVisibility(
            visible = !toastText.isNullOrBlank(),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .statusBarsPadding()
                .padding(top = 12.dp, start = 16.dp, end = 16.dp)
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(20.dp))
                    .background(EnwaveColors.SurfaceHigh)
                    .border(1.dp, EnwaveColors.Accent.copy(alpha = 0.65f), RoundedCornerShape(20.dp))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = toastText.orEmpty(),
                    color = EnwaveColors.TextPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f, fill = false)
                )
                val actionLabel = toast?.actionLabel
                val onAction = toast?.onAction
                if (!actionLabel.isNullOrBlank() && onAction != null) {
                    Text(
                        text = actionLabel,
                        color = EnwaveColors.StatusHighlight,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable(onClick = onAction)
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }

    // Track Action Bottom Sheet
    actionSheetTrack?.let { tr ->
        val isDl = tr.id in downloadedIds
        TrackActionSheet(
            track = tr,
            isFavorite = tr.id in favoriteIds,
            isDownloaded = isDl,
            onDismiss = { viewModel.dismissActionSheet() },
            onPlayNext = {
                viewModel.player.playNextInQueue(tr)
                viewModel.showToast("Akan diputar berikutnya")
            },
            onAddToQueue = {
                viewModel.addToQueueWithUndo(tr)
            },
            onToggleFavorite = { viewModel.toggleFavorite(tr) },
            onAddToPlaylist = { viewModel.openPlaylistPicker(tr) },
            onDownloadOrDelete = {
                if (isDl) viewModel.deleteOfflineTrack(tr.id)
                else viewModel.downloadTrack(tr)
            },
            onStartTrackRadio = { viewModel.startTrackRadio(tr) },
            onStartArtistRadio = { viewModel.startArtistRadio(tr) },
            onLessLikeThis = { viewModel.submitSoftFeedback(tr, com.enwave.music.model.FeedbackKind.LESS_LIKE_THIS) },
            onLessArtist = { viewModel.submitSoftFeedback(tr, com.enwave.music.model.FeedbackKind.LESS_ARTIST) },
            onBlockTrack = { viewModel.blockTrackExplicitly(tr) }
        )
    }

    // Playlist Picker Dialog
    playlistPickerTrack?.let { tr ->
        PlaylistPickerDialog(
            track = tr,
            playlists = playlists,
            onDismiss = { viewModel.dismissPlaylistPicker() },
            onSelectPlaylist = { plId -> viewModel.addTrackToPlaylist(plId, tr) },
            onCreateAndAdd = { name -> viewModel.createPlaylist(name, tr) }
        )
    }

    // Settings Dialog
    if (showSettings) {
        val tempCacheBytes by viewModel.temporaryCacheBytes.collectAsState()
        SettingsDialog(
            settings = settings,
            remoteSync = remoteSync,
            temporaryCacheBytes = tempCacheBytes,
            onDismiss = { viewModel.setShowSettings(false) },
            onSave = { viewModel.saveSettings(it) },
            onHandoff = { viewModel.handoffToDevice(it) },
            onClearTemporaryCache = { viewModel.clearTemporaryCache() },
            onExportLibraryJson = { cb -> viewModel.exportLibraryBackupJson(cb) },
            onImportLibraryJson = { raw, cb -> viewModel.importLibraryBackupJson(raw, cb) }
        )
    }
}

@Composable
private fun MiniPlayerBarHost(
    viewModel: EnwaveViewModel,
    favoriteIds: Set<String>
) {
    val playbackState by viewModel.playbackState.collectAsState()
    val cur = playbackState.currentTrack ?: return
    MiniPlayerBar(
        state = playbackState,
        isFavorite = cur.id in favoriteIds,
        onExpand = { viewModel.setPlayerExpanded(true) },
        onToggleFavorite = { viewModel.toggleFavorite(cur) },
        onPlayPause = { viewModel.player.togglePlayPause() },
        onNext = { viewModel.player.next() }
    )
}

@Composable
private fun NowPlayingScreenHost(
    viewModel: EnwaveViewModel,
    preferredQuality: com.enwave.music.model.AudioQuality,
    favoriteIds: Set<String>,
    downloadedIds: Set<String>,
    remoteSync: com.enwave.music.data.RemoteSyncSnapshot
) {
    val playbackState by viewModel.playbackState.collectAsState()
    val nowPlayingMode by viewModel.nowPlayingMode.collectAsState()
    val cur = playbackState.currentTrack
    NowPlayingScreen(
        state = playbackState,
        mode = nowPlayingMode,
        onSelectMode = { viewModel.setNowPlayingMode(it) },
        preferredQuality = preferredQuality,
        isFavorite = cur != null && cur.id in favoriteIds,
        isDownloaded = cur != null && cur.id in downloadedIds,
        remoteSync = remoteSync,
        onCollapse = { viewModel.setPlayerExpanded(false) },
        onTogglePlayPause = { viewModel.player.togglePlayPause() },
        onPrev = { viewModel.player.previous() },
        onNext = { viewModel.player.next() },
        onSeek = { viewModel.player.seekTo(it) },
        onToggleShuffle = { viewModel.player.toggleShuffle() },
        onCycleRepeat = { viewModel.player.cycleRepeatMode() },
        onToggleFavorite = { viewModel.toggleFavorite(it) },
        onDownloadTrack = { viewModel.downloadTrack(it) },
        onOpenPlaylistPicker = { viewModel.openPlaylistPicker(it) },
        onMoreTrack = { viewModel.openActionSheet(it) },
        onAdjustLyricOffset = { viewModel.player.adjustLyricOffset(it) },
        onResetLyricOffset = { viewModel.player.resetLyricOffset() },
        onJumpToQueueIndex = { viewModel.player.jumpToQueueIndex(it) },
        onRemoveFromQueue = { viewModel.player.removeFromQueue(it) },
        onRemoveQueueEntry = { viewModel.player.removeQueueEntry(it) },
        onClearUpcoming = { viewModel.clearUpcomingWithUndo() },
        onToggleAutoPlay = { viewModel.player.setAutoPlayEnabled(it) },
        onToggleCrossfade = { viewModel.player.setCrossfadeEnabled(it) },
        onSelectCrossfadeSec = { viewModel.player.setCrossfadeSec(it) },
        onToggleVolumeNormalization = { viewModel.player.setVolumeNormalizationEnabled(it) },
        onSelectRecommendationMode = { viewModel.player.setRecommendationMode(it) },
        onReplaceAutoPlayEntry = { viewModel.player.replaceAutoPlayEntry(it) },
        onSelectQuality = { viewModel.updatePreferredQuality(it) },
        onApplyEq = { viewModel.player.applyEq(it) },
        onSelectSleepTimer = { viewModel.player.setSleepTimer(it) },
        onHandoffDevice = { viewModel.handoffToDevice(it) }
    )
}
