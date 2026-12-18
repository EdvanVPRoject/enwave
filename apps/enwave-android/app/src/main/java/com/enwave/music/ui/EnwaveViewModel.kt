package com.enwave.music.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.enwave.music.EnwaveApplication
import com.enwave.music.model.AppSettings
import com.enwave.music.model.AudioQuality
import com.enwave.music.model.CatalogDetail
import com.enwave.music.model.PlayHistoryEntry
import com.enwave.music.model.PlaylistDetail
import com.enwave.music.model.PlaylistSummary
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
    data class Playlist(val playlistId: String) : NavDestination()
}

enum class SearchFilter(val label: String) {
    ALL("Semua"),
    ORIGINAL("Lagu Utama"),
    REMIX("Remix & DJ"),
    LONG_MIX("Mix Panjang"),
    DOWNLOADABLE("Bisa Diunduh")
}

data class HomeUiState(
    val loading: Boolean = true,
    val viralId: CatalogDetail? = null,
    val viralGlobal: CatalogDetail? = null,
    val viralSocial: CatalogDetail? = null,
    val indieId: CatalogDetail? = null,
    val acousticChill: CatalogDetail? = null,
    val radioLive: List<TrackItem> = emptyList()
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

    private val _actionSheetTrack = MutableStateFlow<TrackItem?>(null)
    val actionSheetTrack: StateFlow<TrackItem?> = _actionSheetTrack.asStateFlow()

    private val _playlistPickerTrack = MutableStateFlow<TrackItem?>(null)
    val playlistPickerTrack: StateFlow<TrackItem?> = _playlistPickerTrack.asStateFlow()

    private val _showSettings = MutableStateFlow(false)
    val showSettings: StateFlow<Boolean> = _showSettings.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private var searchJob: Job? = null
    private var lastHistoryTrackId: String? = null

    init {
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

    fun showToast(msg: String) {
        _toastMessage.value = msg
        viewModelScope.launch {
            delay(2600L)
            if (_toastMessage.value == msg) _toastMessage.value = null
        }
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
                    HomeUiState(
                        loading = true,
                        viralId = db.loadCachedCatalog("viral-id"),
                        viralGlobal = db.loadCachedCatalog("viral-global"),
                        viralSocial = db.loadCachedCatalog("viral-social"),
                        indieId = db.loadCachedCatalog("indie-id"),
                        acousticChill = db.loadCachedCatalog("acoustic-chill"),
                        radioLive = _homeState.value.radioLive
                    )
                }
                if (cached.viralId != null || cached.viralGlobal != null) {
                    _homeState.value = cached
                } else {
                    _homeState.update { it.copy(loading = true) }
                }
            } else {
                _homeState.update { it.copy(loading = true) }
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

            // Show Viral ID and Radio progressively as soon as ready instead of blocking on slowest request
            val viralId = viralIdJob.await()
            if (viralId.tracks.isNotEmpty()) {
                _homeState.update { it.copy(viralId = viralId) }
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
                HomeUiState(
                    loading = false,
                    viralId = viralId.takeIf { it.tracks.isNotEmpty() } ?: prev.viralId,
                    viralGlobal = viralGlobal.takeIf { it.tracks.isNotEmpty() } ?: prev.viralGlobal,
                    viralSocial = viralSocial.takeIf { it.tracks.isNotEmpty() } ?: prev.viralSocial,
                    indieId = indieId.takeIf { it.tracks.isNotEmpty() } ?: prev.indieId,
                    acousticChill = acoustic.takeIf { it.tracks.isNotEmpty() } ?: prev.acousticChill,
                    radioLive = radio.ifEmpty { prev.radioLive }
                )
            }
        }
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

    // --- Search ---

    fun updateSearchQuery(q: String, immediate: Boolean = false) {
        _searchQuery.value = q
        searchJob?.cancel()
        if (q.trim().isEmpty()) {
            _searchResults.value = emptyList()
            _searching.value = false
            return
        }
        searchJob = viewModelScope.launch {
            if (!immediate) delay(360L)
            executeSearch(q.trim())
        }
    }

    fun submitSearch(q: String = _searchQuery.value) {
        val trimmed = q.trim()
        if (trimmed.isEmpty()) return
        _searchQuery.value = trimmed
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            withContext(Dispatchers.IO) {
                db.addSearchHistory(trimmed)
                _searchHistory.value = db.listSearchHistory(10)
            }
            executeSearch(trimmed)
        }
    }

    private suspend fun executeSearch(query: String) {
        _searching.value = true
        val offline = offlineRecords.value.map { it.track }
        val results = withContext(Dispatchers.IO) {
            api.searchAll(query, _settings.value.preferredQuality, offline)
        }
        _searchResults.value = results
        _searching.value = false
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
            if (added) {
                val vibe = com.enwave.music.data.RecommendationEngine.classifyTrackVibe(
                    track.title, track.artist, track.category, track.durationMs
                )
                db.recordListeningSignal(
                    track = track,
                    vibe = vibe,
                    playedMs = 0L,
                    totalDurationMs = track.durationMs ?: 0L,
                    isExplicitSkip = false,
                    isLiked = true
                )
            }
            val favs = db.listFavorites()
            _favorites.value = favs
            _favoriteIds.value = favs.map { it.id }.toSet()
            app.wearSync.pushFullSyncNow()
            showToast(if (added) "Ditambahkan ke Lagu Disukai" else "Dihapus dari Lagu Disukai")
        }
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
        val pos = playbackState.value.positionMs
        desktopSync.sendHandoff(targetDeviceId, pos)
        showToast("Memindahkan pemutaran…")
    }
}
