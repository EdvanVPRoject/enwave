package com.enwave.music.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.enwave.music.EnwaveApplication
import com.enwave.music.data.CandidateOrigin
import com.enwave.music.data.HomeFeedBuilder
import com.enwave.music.data.HomePrimaryAction
import com.enwave.music.data.MetadataSanitizer
import com.enwave.music.data.RecommendationCandidate
import com.enwave.music.data.RecommendationEngine
import com.enwave.music.data.RecommendationSeed
import com.enwave.music.model.AppSettings
import com.enwave.music.model.AudioQuality
import com.enwave.music.model.CatalogDetail
import com.enwave.music.model.PlayHistoryEntry
import com.enwave.music.model.PlaylistDetail
import com.enwave.music.model.PlaylistSummary
import com.enwave.music.model.RecommendationMode
import com.enwave.music.model.TrackItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed class NavDestination {
    data object Home : NavDestination()
    data object Search : NavDestination()
    data object Library : NavDestination()
    data class Catalog(val slug: String) : NavDestination()
    data object Favorites : NavDestination()
    data object Downloads : NavDestination()
    data object History : NavDestination()
    data object Recall : NavDestination()
    data class Playlist(val playlistId: String) : NavDestination()
}

enum class SearchFilter(val label: String) {
    ALL("Semua"),
    ORIGINAL("Lagu Utama"),
    REMIX("Remix & DJ"),
    LONG_MIX("Mix Panjang"),
    DOWNLOADABLE("Bisa Diunduh")
}

data class ToastNotification(
    val message: String,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null
)

data class HomeUiState(
    val loading: Boolean = true,
    val offlineError: Boolean = false,
    val viralId: CatalogDetail? = null,
    val viralGlobal: CatalogDetail? = null,
    val viralSocial: CatalogDetail? = null,
    val indieId: CatalogDetail? = null,
    val acousticChill: CatalogDetail? = null,
    val radioLive: List<TrackItem> = emptyList(),
    val primaryAction: HomePrimaryAction = HomePrimaryAction(
        title = "Mulai Wave",
        subtitle = "Pilih lagu atau buka pencarian",
        buttonLabel = "Mulai Wave"
    ),
    val recentlyPlayed: List<TrackItem> = emptyList(),
    val forYouTracks: List<TrackItem> = emptyList(),
    val artistSpotlightTitle: String? = null,
    val artistSpotlightTracks: List<TrackItem> = emptyList(),
    val discoverTracks: List<TrackItem> = emptyList(),
    val forgottenFavorites: List<TrackItem> = emptyList(),
    val onboardingDismissed: Boolean = false,
    val onboardingExpanded: Boolean = false,
    val onboardingArtists: List<String> = emptyList(),
    val onboardingGenres: List<String> = emptyList()
)

class EnwaveViewModel : ViewModel() {

    private val app get() = EnwaveApplication.instance
    val db get() = app.database
    val api get() = app.api
    val downloads get() = app.downloadManager
    val desktopSync get() = app.desktopSync
    val player get() = app.playbackController

    val playbackState = player.state
    val downloadProgress = downloads.downloads
    val offlineRecords = downloads.offlineRecords
    val remoteSync = desktopSync.syncState

    private val _backStack = MutableStateFlow<List<NavDestination>>(listOf(NavDestination.Home))
    val backStack: StateFlow<List<NavDestination>> = _backStack.asStateFlow()

    private val _isPlayerExpanded = MutableStateFlow(false)
    val isPlayerExpanded: StateFlow<Boolean> = _isPlayerExpanded.asStateFlow()

    private val _nowPlayingMode = MutableStateFlow(db.loadNowPlayingMode())
    val nowPlayingMode: StateFlow<com.enwave.music.model.NowPlayingMode> = _nowPlayingMode.asStateFlow()

    private val _settings = MutableStateFlow(db.loadSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _favorites = MutableStateFlow<List<TrackItem>>(emptyList())
    val favorites: StateFlow<List<TrackItem>> = _favorites.asStateFlow()

    private val _favoriteIds = MutableStateFlow<Set<String>>(emptySet())
    val favoriteIds: StateFlow<Set<String>> = _favoriteIds.asStateFlow()

    private val _playlists = MutableStateFlow<List<PlaylistSummary>>(emptyList())
    val playlists: StateFlow<List<PlaylistSummary>> = _playlists.asStateFlow()

    private val _history = MutableStateFlow<List<PlayHistoryEntry>>(emptyList())
    val history: StateFlow<List<PlayHistoryEntry>> = _history.asStateFlow()

    private val _recallSummary = MutableStateFlow(com.enwave.music.data.RecallSummary())
    val recallSummary: StateFlow<com.enwave.music.data.RecallSummary> = _recallSummary.asStateFlow()

    private val _searchHistory = MutableStateFlow<List<String>>(emptyList())
    val searchHistory: StateFlow<List<String>> = _searchHistory.asStateFlow()

    private val _homeState = MutableStateFlow(HomeUiState())
    val homeState: StateFlow<HomeUiState> = _homeState.asStateFlow()

    private val _activeCatalog = MutableStateFlow<CatalogDetail?>(null)
    val activeCatalog: StateFlow<CatalogDetail?> = _activeCatalog.asStateFlow()

    private val _loadingCatalog = MutableStateFlow(false)
    val loadingCatalog: StateFlow<Boolean> = _loadingCatalog.asStateFlow()

    private val _activePlaylist = MutableStateFlow<PlaylistDetail?>(null)
    val activePlaylist: StateFlow<PlaylistDetail?> = _activePlaylist.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _searchFilter = MutableStateFlow(SearchFilter.ALL)
    val searchFilter: StateFlow<SearchFilter> = _searchFilter.asStateFlow()

    private val _searchResults = MutableStateFlow<List<TrackItem>>(emptyList())
    val searchResults: StateFlow<List<TrackItem>> = _searchResults.asStateFlow()

    private val _searching = MutableStateFlow(false)
    val searching: StateFlow<Boolean> = _searching.asStateFlow()

    private val _searchError = MutableStateFlow<String?>(null)
    val searchError: StateFlow<String?> = _searchError.asStateFlow()

    private var searchGeneration: Long = 0L

    private val _actionSheetTrack = MutableStateFlow<TrackItem?>(null)
    val actionSheetTrack: StateFlow<TrackItem?> = _actionSheetTrack.asStateFlow()

    private val _playlistPickerTrack = MutableStateFlow<TrackItem?>(null)
    val playlistPickerTrack: StateFlow<TrackItem?> = _playlistPickerTrack.asStateFlow()

    private val _showSettings = MutableStateFlow(false)
    val showSettings: StateFlow<Boolean> = _showSettings.asStateFlow()

    private val _temporaryCacheBytes = MutableStateFlow(0L)
    val temporaryCacheBytes: StateFlow<Long> = _temporaryCacheBytes.asStateFlow()

    private var cachedPlaylistTracksForOfflineSearch: List<TrackItem> = emptyList()

    private val _toast = MutableStateFlow<ToastNotification?>(null)
    val toast: StateFlow<ToastNotification?> = _toast.asStateFlow()

    private var toastJob: Job? = null
    private var searchJob: Job? = null
    private var lastHistoryTrackId: String? = null

    init {
        hydrateSavedSessionPaused()
        refreshLocalData()
        loadHomeData()
        viewModelScope.launch {
            playbackState.collect { st ->
                val tid = st.currentTrack?.id
                if (tid != null && tid != lastHistoryTrackId) {
                    lastHistoryTrackId = tid
                    delay(400L)
                    refreshHistoryOnly()
                }
            }
        }
    }

    /**
     * A2: Hydrate persisted playback session in PAUSED state on cold app start so Home shows
     * "Lanjutkan" with cover, title, and progress without starting any spontaneous audio.
     */
    private fun hydrateSavedSessionPaused() {
        viewModelScope.launch(Dispatchers.IO) {
            val saved = db.loadPlaybackSession() ?: return@launch
            val plan = com.enwave.music.player.SessionPersistenceCoordinator.prepareRestore(
                saved = saved,
                offlineFileExists = { url ->
                    when {
                        url.startsWith("file://") -> java.io.File(android.net.Uri.parse(url).path.orEmpty()).exists()
                        url.startsWith("/") -> java.io.File(url).exists()
                        else -> true
                    }
                },
                fallbackResolver = { tr ->
                    tr.downloadUrl?.takeIf { it.startsWith("http") }?.let { url ->
                        tr.copy(
                            source = if (tr.id.startsWith("archive:")) com.enwave.music.model.TrackSource.ARCHIVE_FLAC else com.enwave.music.model.TrackSource.AUDIUS,
                            streamUrl = url
                        )
                    }
                }
            ) ?: return@launch
            lastHistoryTrackId = plan.activeTrack.id
            player.seedRestoredPausedState(plan)
            refreshPersonalizedHomeSections()
        }
    }

    fun showToast(msg: String, actionLabel: String? = null, onAction: (() -> Unit)? = null) {
        toastJob?.cancel()
        val note = ToastNotification(msg, actionLabel, onAction)
        _toast.value = note
        toastJob = viewModelScope.launch {
            delay(if (actionLabel != null) 4500L else 2600L)
            if (_toast.value == note) _toast.value = null
        }
    }

    fun dismissToast() {
        toastJob?.cancel()
        _toast.value = null
    }

    fun refreshLocalData() {
        viewModelScope.launch(Dispatchers.IO) {
            val favs = db.listFavorites()
            val pls = db.listPlaylists()
            val hist = db.listHistory(50)
            val sHist = db.listSearchHistory(10)
            _favorites.value = favs
            _favoriteIds.value = favs.map { it.id }.toSet()
            _playlists.value = pls
            _history.value = hist
            _searchHistory.value = sHist
            downloads.refreshOfflineList()
        }
    }

    private fun refreshHistoryOnly() {
        viewModelScope.launch(Dispatchers.IO) {
            _history.value = db.listHistory(50)
        }
    }

    fun loadHomeData(forceRefresh: Boolean = false) {
        viewModelScope.launch {
            if (forceRefresh) api.clearCatalogCache()
            val hasAnyCurrent = _homeState.value.viralId?.tracks?.isNotEmpty() == true
            if (!hasAnyCurrent) {
                val cached = withContext(Dispatchers.IO) {
                    val taste = db.loadTasteProfile()
                    HomeUiState(
                        loading = true,
                        offlineError = false,
                        viralId = db.loadCachedCatalog("viral-id"),
                        viralGlobal = db.loadCachedCatalog("viral-global"),
                        viralSocial = db.loadCachedCatalog("viral-social"),
                        indieId = db.loadCachedCatalog("indie-id"),
                        acousticChill = db.loadCachedCatalog("acoustic-chill"),
                        radioLive = _homeState.value.radioLive,
                        onboardingDismissed = db.isOnboardingDismissed(),
                        onboardingArtists = taste.onboardingArtists,
                        onboardingGenres = taste.onboardingGenres
                    )
                }
                _homeState.value = cached
                refreshPersonalizedHomeSections()
            } else {
                _homeState.update { it.copy(loading = true, offlineError = false) }
            }

            val quality = _settings.value.preferredQuality
            val viralIdJob = async(Dispatchers.IO) {
                api.getCatalog("viral-id", quality).also { if (it.tracks.isNotEmpty()) db.saveCachedCatalog("viral-id", it) }
            }
            val viralGlobalJob = async(Dispatchers.IO) {
                api.getCatalog("viral-global", quality).also { if (it.tracks.isNotEmpty()) db.saveCachedCatalog("viral-global", it) }
            }
            val viralSocialJob = async(Dispatchers.IO) {
                api.getCatalog("viral-social", quality).also { if (it.tracks.isNotEmpty()) db.saveCachedCatalog("viral-social", it) }
            }
            val indieIdJob = async(Dispatchers.IO) {
                api.getCatalog("indie-id", quality).also { if (it.tracks.isNotEmpty()) db.saveCachedCatalog("indie-id", it) }
            }
            val acousticJob = async(Dispatchers.IO) {
                api.getCatalog("acoustic-chill", quality).also { if (it.tracks.isNotEmpty()) db.saveCachedCatalog("acoustic-chill", it) }
            }
            val radioJob = async(Dispatchers.IO) { api.searchRadioFlac("") }

            // Update each section independently as soon as ready
            val viralId = viralIdJob.await()
            if (viralId.tracks.isNotEmpty()) {
                _homeState.update { it.copy(viralId = viralId, offlineError = false) }
                refreshPersonalizedHomeSections()
            }
            val radio = radioJob.await()
            if (radio.isNotEmpty()) {
                _homeState.update { it.copy(radioLive = radio) }
            }

            val viralGlobal = viralGlobalJob.await()
            val viralSocial = viralSocialJob.await()
            val indieId = indieIdJob.await()
            val acoustic = acousticJob.await()

            _homeState.update { prev ->
                val resolvedViralId = viralId.takeIf { it.tracks.isNotEmpty() } ?: prev.viralId
                val resolvedGlobal = viralGlobal.takeIf { it.tracks.isNotEmpty() } ?: prev.viralGlobal
                val resolvedSocial = viralSocial.takeIf { it.tracks.isNotEmpty() } ?: prev.viralSocial
                val resolvedIndie = indieId.takeIf { it.tracks.isNotEmpty() } ?: prev.indieId
                val resolvedAcoustic = acoustic.takeIf { it.tracks.isNotEmpty() } ?: prev.acousticChill
                val resolvedRadio = radio.ifEmpty { prev.radioLive }
                val allEmpty = resolvedViralId?.tracks.isNullOrEmpty() &&
                    resolvedGlobal?.tracks.isNullOrEmpty() &&
                    resolvedIndie?.tracks.isNullOrEmpty() &&
                    resolvedRadio.isEmpty()
                prev.copy(
                    loading = false,
                    offlineError = allEmpty,
                    viralId = resolvedViralId,
                    viralGlobal = resolvedGlobal,
                    viralSocial = resolvedSocial,
                    indieId = resolvedIndie,
                    acousticChill = resolvedAcoustic,
                    radioLive = resolvedRadio
                )
            }
            refreshPersonalizedHomeSections()
        }
    }

    private fun refreshPersonalizedHomeSections() {
        viewModelScope.launch(Dispatchers.IO) {
            val st = _homeState.value
            val taste = db.loadTasteProfile()
            val hist = db.listHistory(40)
            val favs = db.listFavorites()
            val offline = offlineRecords.value.map { it.track }
            val pb = playbackState.value

            val catalogPool = listOfNotNull(
                st.viralId?.tracks,
                st.viralGlobal?.tracks,
                st.viralSocial?.tracks,
                st.indieId?.tracks,
                st.acousticChill?.tracks
            ).flatten()

            val feed = HomeFeedBuilder.build(
                activeTrack = pb.currentTrack,
                activePositionMs = pb.positionMs,
                activeDurationMs = pb.durationMs,
                history = hist,
                favorites = favs,
                offlineTracks = offline,
                catalogPool = catalogPool,
                tasteProfile = taste,
                isOfflineNoCatalog = st.offlineError && catalogPool.isEmpty()
            )

            _homeState.update { prev ->
                prev.copy(
                    primaryAction = feed.primaryAction,
                    recentlyPlayed = feed.recentlyPlayed,
                    forYouTracks = feed.forYouTracks,
                    artistSpotlightTitle = feed.artistSpotlightTitle,
                    artistSpotlightTracks = feed.artistSpotlightTracks,
                    discoverTracks = feed.discoverTracks,
                    forgottenFavorites = feed.forgottenFavorites,
                    onboardingDismissed = db.isOnboardingDismissed(),
                    onboardingArtists = taste.onboardingArtists,
                    onboardingGenres = taste.onboardingGenres
                )
            }
        }
    }

    fun setOnboardingExpanded(expanded: Boolean) {
        _homeState.update { it.copy(onboardingExpanded = expanded) }
    }

    fun saveOnboardingPreferences(artists: List<String>, genres: List<String>, dismissed: Boolean = true) {
        viewModelScope.launch(Dispatchers.IO) {
            db.saveOnboardingPreferences(artists, genres, dismissed)
            _homeState.update {
                it.copy(
                    onboardingDismissed = dismissed,
                    onboardingExpanded = false,
                    onboardingArtists = artists,
                    onboardingGenres = genres
                )
            }
            refreshPersonalizedHomeSections()
            if (artists.isNotEmpty() || genres.isNotEmpty()) {
                showToast("Pilihan selera tersimpan")
            }
        }
    }

    fun playHomePrimaryCta() {
        val current = playbackState.value
        if (current.currentTrack != null) {
            if (!current.isPlaying) player.togglePlayPause()
            setPlayerExpanded(true)
            return
        }
        if (_homeState.value.primaryAction.isOfflineFallback) {
            val offline = offlineRecords.value.map { it.track }
            if (offline.isNotEmpty()) {
                player.playQueue(offline, 0)
                return
            }
            openDownloads()
            return
        }
        val fy = _homeState.value.forYouTracks
        val h = _history.value.firstOrNull()?.track
        val fav = _favorites.value.firstOrNull()
        val viral = _homeState.value.viralId?.tracks.orEmpty()
        val indie = _homeState.value.indieId?.tracks.orEmpty()
        val offline = offlineRecords.value.map { it.track }
        val pool = (fy + listOfNotNull(h, fav) + viral + indie + offline)
            .filter { !it.isLive && it.source != com.enwave.music.model.TrackSource.ITUNES_PREVIEW }
            .distinctBy { it.id }
        val seed = pool.firstOrNull()
        if (seed != null) {
            player.startWave(
                seedTrack = seed,
                initialTracks = pool.drop(1).take(5),
                onCollectionReplaced = { count ->
                    showToast(
                        msg = "Wave dimulai · $count lagu koleksi diganti",
                        actionLabel = "Urungkan",
                        onAction = {
                            player.restoreLastClearedUpcoming()
                            dismissToast()
                        }
                    )
                }
            )
            return
        }
        showToast("Belum ada lagu yang siap diputar")
    }

    fun startTrackRadio(track: TrackItem) {
        if (track.isLive) {
            showToast("Radio Lagu tidak tersedia untuk siaran radio live")
            return
        }
        val alreadyPlaying = playbackState.value.currentTrack?.id == track.id
        player.startTrackRadio(
            seedTrack = track,
            onCollectionReplaced = { count ->
                showToast(
                    msg = "Radio Lagu dimulai · $count lagu koleksi diganti",
                    actionLabel = "Urungkan",
                    onAction = {
                        player.restoreLastClearedUpcoming()
                        dismissToast()
                    }
                )
            }
        )
        if (alreadyPlaying) {
            showToast("Radio Lagu dilanjutkan dari ${track.title}")
        }
    }

    fun startArtistRadio(track: TrackItem) {
        if (track.isLive) {
            showToast("Radio Artis tidak tersedia untuk siaran radio live")
            return
        }
        val primaryNorm = MetadataSanitizer.extractPrimaryArtist(track.artist)
        val related = RecommendationEngine.relatedArtistsFor(primaryNorm).toSet()
        val pool = (
            _homeState.value.forYouTracks +
            _homeState.value.viralId?.tracks.orEmpty() +
            _homeState.value.indieId?.tracks.orEmpty() +
            _favorites.value +
            offlineRecords.value.map { it.track }
        ).distinctBy { it.id }.filter { cand ->
            cand.id != track.id && !cand.isLive && (
                MetadataSanitizer.extractPrimaryArtist(cand.artist) == primaryNorm ||
                MetadataSanitizer.extractPrimaryArtist(cand.artist) in related
            )
        }
        player.startArtistRadio(
            artistName = track.artist,
            seedTrack = track,
            initialTracks = pool.take(5),
            onCollectionReplaced = { count ->
                showToast(
                    msg = "Radio Artis ${track.artist} dimulai · $count lagu koleksi diganti",
                    actionLabel = "Urungkan",
                    onAction = {
                        player.restoreLastClearedUpcoming()
                        dismissToast()
                    }
                )
            }
        )
    }

    fun clearUpcomingWithUndo() {
        val upcomingCount = playbackState.value.upcomingEntries.size
        if (upcomingCount == 0) return
        player.clearUpcomingQueue()
        showToast(
            msg = "Antrean berikutnya dikosongkan",
            actionLabel = "Urungkan",
            onAction = {
                player.restoreLastClearedUpcoming()
                dismissToast()
            }
        )
    }

    // --- Navigation (True Step-Back Stack) ---

    val currentDestination: NavDestination
        get() = _backStack.value.lastOrNull() ?: NavDestination.Home

    fun navigateToTab(tab: NavDestination) {
        _isPlayerExpanded.value = false
        val stack = _backStack.value
        if (stack.lastOrNull() == tab) return
        if (tab == NavDestination.Home) {
            _backStack.value = listOf(NavDestination.Home)
        } else {
            val base = stack.firstOrNull() ?: NavDestination.Home
            _backStack.value = listOf(base, tab)
        }
    }

    fun openCatalog(slug: String) {
        _isPlayerExpanded.value = false
        pushDestination(NavDestination.Catalog(slug))
        loadCatalog(slug)
    }

    fun openFavorites() {
        _isPlayerExpanded.value = false
        refreshLocalData()
        pushDestination(NavDestination.Favorites)
    }

    fun openDownloads() {
        _isPlayerExpanded.value = false
        downloads.refreshOfflineList()
        pushDestination(NavDestination.Downloads)
    }

    fun openHistory() {
        _isPlayerExpanded.value = false
        refreshHistoryOnly()
        pushDestination(NavDestination.History)
    }

    fun openRecall(window: com.enwave.music.data.RecallWindow = _recallSummary.value.window) {
        _isPlayerExpanded.value = false
        loadRecallSummary(window)
        pushDestination(NavDestination.Recall)
    }

    fun loadRecallSummary(window: com.enwave.music.data.RecallWindow = _recallSummary.value.window) {
        viewModelScope.launch(Dispatchers.IO) {
            _recallSummary.value = db.loadRecallSummary(window)
        }
    }

    fun setRecallRecordingEnabled(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            db.setRecallRecordingEnabled(enabled)
            _recallSummary.value = db.loadRecallSummary(_recallSummary.value.window)
        }
        showToast(if (enabled) "Pencatatan Recall diaktifkan" else "Pencatatan Recall dijeda")
    }

    fun clearRecallData() {
        viewModelScope.launch(Dispatchers.IO) {
            db.clearRecallData()
            _recallSummary.value = db.loadRecallSummary(_recallSummary.value.window)
        }
        showToast("Data Recall dihapus. Favorit, playlist & unduhan tetap aman.")
    }

    fun openPlaylist(playlistId: String) {
        _isPlayerExpanded.value = false
        pushDestination(NavDestination.Playlist(playlistId))
        loadPlaylistDetail(playlistId)
    }

    private fun pushDestination(dest: NavDestination) {
        _backStack.update { stack ->
            if (stack.lastOrNull() == dest) stack else stack + dest
        }
    }

    fun setPlayerExpanded(expanded: Boolean) {
        _isPlayerExpanded.value = expanded
    }

    /**
     * B1: Switching Now Playing presentation mode (Classic / Lyrics / Focus) persists preference
     * locally and NEVER restarts audio, resets position, or mutates queue.
     */
    fun setNowPlayingMode(mode: com.enwave.music.model.NowPlayingMode) {
        if (_nowPlayingMode.value == mode) return
        _nowPlayingMode.value = mode
        _settings.update { it.copy(nowPlayingMode = mode) }
        viewModelScope.launch(Dispatchers.IO) {
            db.saveNowPlayingMode(mode)
        }
    }

    fun addToQueueWithUndo(track: TrackItem) {
        player.addToQueue(track) { insertedEntryId ->
            if (!insertedEntryId.isNullOrBlank()) {
                showToast(
                    msg = "Ditambahkan ke antrean: ${track.title}",
                    actionLabel = "Urungkan",
                    onAction = {
                        player.removeQueueEntry(insertedEntryId)
                        dismissToast()
                    }
                )
            } else {
                showToast("Memutar ${track.title}")
            }
        }
    }

    fun openActionSheet(track: TrackItem) {
        _actionSheetTrack.value = track
    }

    fun dismissActionSheet() {
        _actionSheetTrack.value = null
    }

    fun openPlaylistPicker(track: TrackItem) {
        _actionSheetTrack.value = null
        _playlistPickerTrack.value = track
    }

    fun dismissPlaylistPicker() {
        _playlistPickerTrack.value = null
    }

    fun setShowSettings(show: Boolean) {
        _showSettings.value = show
        if (show) refreshTemporaryCacheSize()
    }

    /**
     * Handles system Back step by step. Returns true if consumed inside app, false if already at Home root.
     */
    fun handleStepBack(): Boolean {
        if (_playlistPickerTrack.value != null) {
            _playlistPickerTrack.value = null
            return true
        }
        if (_actionSheetTrack.value != null) {
            _actionSheetTrack.value = null
            return true
        }
        if (_showSettings.value) {
            _showSettings.value = false
            return true
        }
        if (_isPlayerExpanded.value) {
            if (_nowPlayingMode.value == com.enwave.music.model.NowPlayingMode.FOCUS) {
                setNowPlayingMode(com.enwave.music.model.NowPlayingMode.CLASSIC)
                return true
            }
            _isPlayerExpanded.value = false
            return true
        }
        val current = currentDestination
        if (current == NavDestination.Search && _searchQuery.value.isNotBlank()) {
            updateSearchQuery("")
            return true
        }
        val stack = _backStack.value
        if (stack.size > 1) {
            _backStack.value = stack.dropLast(1)
            return true
        }
        return false
    }

    // --- Catalogs & Playlists ---

    private fun loadCatalog(slug: String) {
        viewModelScope.launch {
            // Show already-loaded home catalog instantly if available
            val existing = when (slug) {
                "viral-id" -> _homeState.value.viralId
                "viral-global" -> _homeState.value.viralGlobal
                "viral-social" -> _homeState.value.viralSocial
                "indie-id" -> _homeState.value.indieId
                "acoustic-chill" -> _homeState.value.acousticChill
                else -> null
            }
            if (existing != null && existing.tracks.isNotEmpty()) {
                _activeCatalog.value = existing
                _loadingCatalog.value = false
                return@launch
            }
            _loadingCatalog.value = true
            _activeCatalog.value = null
            val detail = withContext(Dispatchers.IO) {
                api.getCatalog(slug, _settings.value.preferredQuality)
            }
            _activeCatalog.value = detail
            _loadingCatalog.value = false
        }
    }

    private fun loadPlaylistDetail(playlistId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _activePlaylist.value = db.getPlaylistDetail(playlistId)
        }
    }

    // --- Progressive Search (instant local matches + network results appended below) ---

    private fun findLocalMatches(query: String): List<TrackItem> {
        val tokens = query.lowercase().split(Regex("\\s+")).filter { it.isNotBlank() }
        if (tokens.isEmpty()) return emptyList()
        val cachedHome = listOfNotNull(
            _homeState.value.viralId?.tracks,
            _homeState.value.viralGlobal?.tracks,
            _homeState.value.indieId?.tracks,
            _homeState.value.acousticChill?.tracks
        ).flatten()
        val localPool = (offlineRecords.value.map { it.track } +
            _favorites.value +
            cachedPlaylistTracksForOfflineSearch +
            _history.value.map { it.track } +
            cachedHome)
            .distinctBy { it.id }
        return localPool.filter { tr ->
            val hay = "${tr.title} ${tr.artist} ${tr.album.orEmpty()}".lowercase()
            tokens.all { tok -> hay.contains(tok) }
        }.take(12)
    }

    fun updateSearchQuery(q: String, immediate: Boolean = false) {
        _searchQuery.value = q
        searchJob?.cancel()
        searchGeneration++
        val trimmed = q.trim()
        if (trimmed.isEmpty()) {
            _searchResults.value = emptyList()
            _searchError.value = null
            _searching.value = false
            return
        }
        val myGen = searchGeneration
        val instantLocal = findLocalMatches(trimmed)
        _searchResults.value = instantLocal
        _searchError.value = null
        _searching.value = true
        searchJob = viewModelScope.launch {
            if (!immediate) delay(320L)
            executeSearch(trimmed, myGen, instantLocal)
        }
    }

    fun submitSearch(q: String = _searchQuery.value) {
        val trimmed = q.trim()
        if (trimmed.isEmpty()) return
        _searchQuery.value = trimmed
        searchJob?.cancel()
        searchGeneration++
        val myGen = searchGeneration
        val instantLocal = findLocalMatches(trimmed)
        _searchResults.value = instantLocal
        _searchError.value = null
        _searching.value = true
        searchJob = viewModelScope.launch {
            withContext(Dispatchers.IO) {
                db.addSearchHistory(trimmed)
                _searchHistory.value = db.listSearchHistory(10)
            }
            executeSearch(trimmed, myGen, instantLocal)
        }
    }

    private suspend fun executeSearch(query: String, expectedGen: Long, localPrefix: List<TrackItem>) {
        val offline = offlineRecords.value.map { it.track }
        try {
            val remoteResults = withContext(Dispatchers.IO) {
                api.searchAll(query, _settings.value.preferredQuality, offline)
            }
            if (expectedGen != searchGeneration) return
            // Append network results below already-rendered local hits so touched rows never shift!
            val seenIds = HashSet<String>(localPrefix.size + remoteResults.size)
            val merged = mutableListOf<TrackItem>()
            for (loc in localPrefix) {
                if (seenIds.add(loc.id)) merged.add(loc)
            }
            for (rem in remoteResults) {
                if (seenIds.add(rem.id)) merged.add(rem)
            }
            _searchResults.value = merged
            _searchError.value = null
        } catch (_: Throwable) {
            if (expectedGen != searchGeneration) return
            _searchError.value = "Koneksi pencarian gagal. Periksa jaringan lalu coba lagi."
        } finally {
            if (expectedGen == searchGeneration) {
                _searching.value = false
            }
        }
    }

    fun setSearchFilter(filter: SearchFilter) {
        _searchFilter.value = filter
    }

    fun removeSearchHistoryItem(q: String) {
        viewModelScope.launch(Dispatchers.IO) {
            db.removeSearchHistory(q)
            _searchHistory.value = db.listSearchHistory(10)
        }
    }

    // --- Library Actions ---

    fun toggleFavorite(track: TrackItem) {
        viewModelScope.launch(Dispatchers.IO) {
            val added = db.toggleFavorite(track)
            val vibe = com.enwave.music.data.RecommendationEngine.classifyTrackVibe(
                track.title, track.artist, track.category, track.durationMs
            )
            db.syncFavoriteTasteSignal(track = track, isFavorite = added, vibe = vibe)
            val favs = db.listFavorites()
            _favorites.value = favs
            _favoriteIds.value = favs.map { it.id }.toSet()
            app.wearSync.pushFullSyncNow()
            showToast(if (added) "Ditambahkan ke Lagu Disukai" else "Dihapus dari Lagu Disukai")
        }
    }

    fun submitSoftFeedback(track: TrackItem, kind: com.enwave.music.model.FeedbackKind) {
        viewModelScope.launch(Dispatchers.IO) {
            val vibe = RecommendationEngine.classifyTrackVibe(
                track.title, track.artist, track.category, track.durationMs
            )
            db.recordSoftFeedback(track, kind, vibe)
        }
        val msg = when (kind) {
            com.enwave.music.model.FeedbackKind.LESS_LIKE_THIS -> "Akan mengurangi lagu serupa ${track.title}"
            com.enwave.music.model.FeedbackKind.LESS_ARTIST -> "Akan mengurangi rekomendasi ${track.artist}"
            com.enwave.music.model.FeedbackKind.REPLACE_ROW -> "Lagu diganti"
            com.enwave.music.model.FeedbackKind.BLOCK_WORK -> "Tidak akan diputar lagi: ${track.title}"
        }
        showToast(msg)
    }

    fun blockTrackExplicitly(track: TrackItem) {
        viewModelScope.launch(Dispatchers.IO) {
            db.blockTrack(track)
        }
        val state = playbackState.value
        state.queueEntries
            .filter { it.track.id == track.id }
            .forEach { entry ->
                if (state.currentTrack?.id == track.id) {
                    player.next()
                } else {
                    player.removeQueueEntry(entry.queueEntryId)
                }
            }
        showToast(
            msg = "Tidak akan diputar lagi: ${track.title}",
            actionLabel = "Urungkan",
            onAction = {
                unblockTrackExplicitly(track.id)
                dismissToast()
            }
        )
    }

    fun unblockTrackExplicitly(trackId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            db.unblockTrack(trackId)
        }
        showToast("Blokir lagu dibatalkan")
    }

    fun createPlaylist(name: String, initialTrack: TrackItem? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            val created = db.createPlaylist(name)
            if (initialTrack != null) {
                db.addTrackToPlaylist(created.id, initialTrack)
            }
            _playlists.value = db.listPlaylists()
            showToast("Playlist \"${created.name}\" dibuat")
        }
    }

    fun renamePlaylist(playlistId: String, newName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            db.renamePlaylist(playlistId, newName)
            _playlists.value = db.listPlaylists()
            if (_activePlaylist.value?.id == playlistId) {
                _activePlaylist.value = db.getPlaylistDetail(playlistId)
            }
        }
    }

    fun deletePlaylist(playlistId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            db.deletePlaylist(playlistId)
            _playlists.value = db.listPlaylists()
            if (_activePlaylist.value?.id == playlistId) {
                _activePlaylist.value = null
            }
        }
    }

    fun addTrackToPlaylist(playlistId: String, track: TrackItem) {
        viewModelScope.launch(Dispatchers.IO) {
            db.addTrackToPlaylist(playlistId, track)
            _playlists.value = db.listPlaylists()
            if (_activePlaylist.value?.id == playlistId) {
                _activePlaylist.value = db.getPlaylistDetail(playlistId)
            }
            showToast("Ditambahkan ke playlist")
        }
    }

    fun removeTrackFromPlaylist(playlistId: String, trackId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            db.removeTrackFromPlaylist(playlistId, trackId)
            _playlists.value = db.listPlaylists()
            if (_activePlaylist.value?.id == playlistId) {
                _activePlaylist.value = db.getPlaylistDetail(playlistId)
            }
        }
    }

    fun downloadTrack(track: TrackItem) {
        if (!com.enwave.music.data.OfflineDownloadManager.isTrackDownloadable(track)) {
            showToast("Lagu ini hanya tersedia untuk streaming")
            return
        }
        downloads.startDownload(track)
        showToast("Mengunduh ${track.title} ke Download/ENWave/…")
    }

    fun deleteOfflineTrack(trackId: String) {
        downloads.deleteDownload(trackId)
        showToast("Unduhan offline dihapus")
    }

    // --- Settings & Quality ---

    fun updatePreferredQuality(quality: AudioQuality) {
        val updated = _settings.value.copy(preferredQuality = quality)
        _settings.value = updated
        viewModelScope.launch(Dispatchers.IO) {
            db.saveSettings(updated)
            api.clearCatalogCache()
        }
        showToast("Kualitas audio: ${quality.label}")
        if (_searchQuery.value.isNotBlank()) {
            submitSearch(_searchQuery.value)
        }
    }

    fun saveSettings(newSettings: AppSettings) {
        val qualityChanged = newSettings.preferredQuality != _settings.value.preferredQuality
        _settings.value = newSettings
        viewModelScope.launch(Dispatchers.IO) {
            db.saveSettings(newSettings)
            if (qualityChanged) api.clearCatalogCache()
        }
        player.setAutoPlayEnabled(newSettings.autoPlayEnabled)
        desktopSync.configure(newSettings.desktopSyncUrl, newSettings.deviceName)
        showToast("Pengaturan tersimpan")
    }

    fun handoffToDevice(targetDeviceId: String) {
        if (desktopSync.sendHandoff(targetDeviceId, playbackState.value)) {
            showToast("Menyiapkan perangkat tujuan…")
        } else {
            showToast("Periksa koneksi dan lagu yang sedang diputar.")
        }
    }

    // --- B6: Bounded Temporary Cache, Library Backup JSON Export/Import & Retry ---

    private fun buildTempCacheManager(): com.enwave.music.data.BoundedCacheManager {
        val protected = buildSet {
            add(java.io.File(app.filesDir, "enwave_offline"))
            app.getExternalFilesDir(android.os.Environment.DIRECTORY_DOWNLOADS)?.let { add(it) }
            add(java.io.File(android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS), "ENWave"))
        }
        return com.enwave.music.data.BoundedCacheManager(
            cacheDir = app.cacheDir,
            maxBytes = com.enwave.music.data.BoundedCacheManager.DEFAULT_MAX_CACHE_BYTES,
            protectedDirs = protected
        )
    }

    fun refreshTemporaryCacheSize() {
        viewModelScope.launch(Dispatchers.IO) {
            cachedPlaylistTracksForOfflineSearch = db.listAllPlaylistTracks(200)
            val mgr = buildTempCacheManager()
            mgr.trimToBudget()
            _temporaryCacheBytes.value = mgr.currentSizeBytes()
        }
    }

    fun clearTemporaryCache() {
        viewModelScope.launch(Dispatchers.IO) {
            val mgr = buildTempCacheManager()
            val freed = mgr.clearTemporaryCache()
            db.clearCatalogCache()
            api.clearCatalogCache()
            _temporaryCacheBytes.value = mgr.currentSizeBytes()
            val label = com.enwave.music.data.BoundedCacheManager.formatBytesShort(freed)
            showToast("Cache sementara dibersihkan ($label). Unduhan offline tetap aman.")
        }
    }

    fun exportLibraryBackupJson(onReady: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val json = db.exportLibraryJson()
            withContext(Dispatchers.Main) {
                onReady(json)
                showToast("Cadangan pustaka JSON v1 disalin ke clipboard")
            }
        }
    }

    fun importLibraryBackupJson(rawJson: String, onDone: (String) -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = db.importLibraryJson(rawJson)
            val msg = res.fold(
                onSuccess = { sum ->
                    refreshLocalData()
                    _settings.value = db.loadSettings()
                    _nowPlayingMode.value = db.loadNowPlayingMode()
                    sum.formatHumanSummary()
                },
                onFailure = { err ->
                    "Impor dibatalkan: ${err.message ?: "format tidak valid"}"
                }
            )
            withContext(Dispatchers.Main) {
                onDone(msg)
                showToast(msg)
            }
        }
    }

    fun retryCurrentPlayback() {
        player.retryCurrentTrack()
    }
}
