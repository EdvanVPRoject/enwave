package com.enwave.music.player

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.ContextCompat
import com.enwave.music.model.EqSettings
import com.enwave.music.model.PlaybackSessionKind
import com.enwave.music.model.PlaybackState
import com.enwave.music.model.RecommendationMode
import com.enwave.music.model.RepeatMode
import com.enwave.music.model.ShuffleMode
import com.enwave.music.model.SleepTimerOption
import com.enwave.music.model.TrackItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference

/**
 * Process-wide reactive bridge between Compose UI and EnwavePlaybackService.
 * The Foreground Service owns ExoPlayer, the complete Queue, Lyrics & Auto-Play Engine,
 * and pushes live snapshots here so UI never needs WebView or polling.
 */
class PlaybackController(private val appContext: Context) {

    private val _state = MutableStateFlow(PlaybackState())
    val state: StateFlow<PlaybackState> = _state.asStateFlow()

    @Volatile
    private var serviceRef: WeakReference<EnwavePlaybackService>? = null

    private val pendingCommands = mutableListOf<(EnwavePlaybackService) -> Unit>()

    internal fun attachService(service: EnwavePlaybackService) {
        serviceRef = WeakReference(service)
        val queued = synchronized(pendingCommands) {
            val copy = pendingCommands.toList()
            pendingCommands.clear()
            copy
        }
        queued.forEach { it(service) }
    }

    internal fun detachService(service: EnwavePlaybackService) {
        if (serviceRef?.get() === service) {
            serviceRef = null
        }
    }

    internal fun publishState(newState: PlaybackState) {
        _state.value = newState
    }

    /**
     * Hydrates UI state with a locally restored PAUSED session on cold launch without starting
     * ForegroundService or playing any spontaneous audio (PRD A2).
     */
    fun seedRestoredPausedState(plan: RestoredSessionPlan) {
        if (serviceRef?.get() != null) return
        if (_state.value.currentTrack != null) return
        _state.value = _state.value.copy(
            currentTrack = plan.activeTrack,
            isPlaying = false,
            isBuffering = false,
            positionMs = plan.positionMs,
            durationMs = plan.durationMs,
            queue = plan.entries.map { it.track },
            queueEntries = plan.entries,
            currentIndex = plan.currentIndex,
            shuffleEnabled = plan.shuffleMode != "off",
            shuffleMode = ShuffleMode.fromWire(plan.shuffleMode),
            repeatMode = plan.repeatMode,
            autoPlayEnabled = plan.autoPlayEnabled,
            recommendationMode = plan.recommendationMode,
            errorMessage = plan.warningMessage
        )
    }

    private fun runOnService(startForeground: Boolean = true, block: (EnwavePlaybackService) -> Unit) {
        val svc = serviceRef?.get()
        if (svc != null) {
            svc.postToMain { block(svc) }
            return
        }
        synchronized(pendingCommands) {
            pendingCommands.add(block)
        }
        val intent = Intent(appContext, EnwavePlaybackService::class.java).apply {
            action = EnwavePlaybackService.ACTION_START_SERVICE
        }
        try {
            if (startForeground && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                ContextCompat.startForegroundService(appContext, intent)
            } else {
                appContext.startService(intent)
            }
        } catch (_: Throwable) {
            try {
                appContext.startService(intent)
            } catch (_: Throwable) {}
        }
    }

    internal fun prepareIncomingHandoff(handoffId: String) {
        runOnService {
            val sync = com.enwave.music.EnwaveApplication.instance.desktopSync
            val latest = sync.syncState.value
            if (latest.pendingHandoff?.handoffId == handoffId) {
                sync.onRemoteStateReceived?.invoke(latest)
            }
        }
    }

    fun playTrack(track: TrackItem, startPositionMs: Long = 0L) {
        runOnService(startForeground = true) { it.playSingleTrack(track, startPositionMs) }
    }

    fun playSearchResults(tracks: List<TrackItem>, startIndex: Int = 0, shuffle: Boolean = false) {
        if (tracks.isEmpty()) return
        runOnService(startForeground = true) { it.playSearchResults(tracks, startIndex, shuffle) }
    }

    fun playQueue(tracks: List<TrackItem>, startIndex: Int = 0, shuffle: Boolean = false) {
        if (tracks.isEmpty()) return
        runOnService(startForeground = true) { it.playTrackList(tracks, startIndex, shuffle) }
    }

    fun startWave(
        seedTrack: TrackItem,
        initialTracks: List<TrackItem> = emptyList(),
        onCollectionReplaced: ((Int) -> Unit)? = null
    ) {
        runOnService(startForeground = true) {
            it.startAlgorithmicSession(
                kind = PlaybackSessionKind.WAVE,
                seedTrack = seedTrack,
                seedLabel = "Wave Personal",
                initialTracks = initialTracks,
                preserveCurrentIfSameTrack = false,
                onCollectionReplaced = onCollectionReplaced
            )
        }
    }

    fun startTrackRadio(
        seedTrack: TrackItem,
        initialTracks: List<TrackItem> = emptyList(),
        onCollectionReplaced: ((Int) -> Unit)? = null
    ) {
        runOnService(startForeground = true) {
            it.startAlgorithmicSession(
                kind = PlaybackSessionKind.TRACK_RADIO,
                seedTrack = seedTrack,
                seedLabel = "Radio · ${seedTrack.title}",
                initialTracks = initialTracks,
                preserveCurrentIfSameTrack = true,
                onCollectionReplaced = onCollectionReplaced
            )
        }
    }

    fun startArtistRadio(
        artistName: String,
        seedTrack: TrackItem,
        initialTracks: List<TrackItem> = emptyList(),
        onCollectionReplaced: ((Int) -> Unit)? = null
    ) {
        runOnService(startForeground = true) {
            it.startAlgorithmicSession(
                kind = PlaybackSessionKind.ARTIST_RADIO,
                seedTrack = seedTrack,
                seedLabel = "Radio · $artistName",
                seedArtistName = artistName,
                initialTracks = initialTracks,
                preserveCurrentIfSameTrack = false,
                onCollectionReplaced = onCollectionReplaced
            )
        }
    }

    fun addToQueue(track: TrackItem, onEnqueued: ((String?) -> Unit)? = null) {
        runOnService(startForeground = false) { it.enqueueTrack(track, onEnqueued) }
    }

    fun playNextInQueue(track: TrackItem) {
        runOnService(startForeground = false) { it.enqueueNext(track) }
    }

    fun removeFromQueue(absoluteIndex: Int) {
        runOnService(startForeground = false) { it.removeQueueIndex(absoluteIndex) }
    }

    fun removeQueueEntry(queueEntryId: String) {
        runOnService(startForeground = false) { it.removeQueueEntry(queueEntryId) }
    }

    fun setRecommendationMode(mode: RecommendationMode) {
        runOnService(startForeground = false) { it.setRecommendationMode(mode) }
    }

    fun replaceAutoPlayEntry(queueEntryId: String) {
        runOnService(startForeground = false) { it.replaceAutoPlayEntry(queueEntryId) }
    }

    fun restoreLastClearedUpcoming() {
        runOnService(startForeground = false) { it.restoreLastClearedUpcoming() }
    }

    fun clearUpcomingQueue() {
        runOnService(startForeground = false) { it.clearUpcoming() }
    }

    fun jumpToQueueIndex(absoluteIndex: Int) {
        runOnService(startForeground = true) { it.jumpToIndex(absoluteIndex) }
    }

    fun togglePlayPause() {
        runOnService(startForeground = true) { it.togglePlayPause() }
    }

    fun setPlaying(play: Boolean) {
        runOnService(startForeground = play) { it.setPlaying(play) }
    }

    fun seekTo(positionMs: Long) {
        runOnService(startForeground = false) { it.seekTo(positionMs) }
    }

    fun next() {
        runOnService(startForeground = true) { it.skipToNext() }
    }

    fun previous() {
        runOnService(startForeground = true) { it.skipToPrevious() }
    }

    fun toggleShuffle() {
        runOnService(startForeground = false) { it.toggleShuffle() }
    }

    fun setShuffleMode(mode: ShuffleMode) {
        runOnService(startForeground = false) { it.setShuffleMode(mode) }
    }

    fun cycleRepeatMode() {
        runOnService(startForeground = false) { it.cycleRepeatMode() }
    }

    fun setRepeatMode(mode: RepeatMode) {
        runOnService(startForeground = false) { it.setRepeatMode(mode) }
    }

    fun setAutoPlayEnabled(enabled: Boolean) {
        runOnService(startForeground = false) { it.setAutoPlayEnabled(enabled) }
    }

    fun setCrossfadeEnabled(enabled: Boolean) {
        runOnService(startForeground = false) { it.setCrossfadeEnabled(enabled) }
    }

    fun setCrossfadeSec(seconds: Int) {
        runOnService(startForeground = false) { it.setCrossfadeSec(seconds) }
    }

    fun setVolumeNormalizationEnabled(enabled: Boolean) {
        runOnService(startForeground = false) { it.setVolumeNormalizationEnabled(enabled) }
    }

    fun applyEq(eq: EqSettings) {
        runOnService(startForeground = false) { it.applyEqSettings(eq) }
    }

    fun setSleepTimer(option: SleepTimerOption) {
        runOnService(startForeground = false) { it.setSleepTimer(option) }
    }

    fun adjustLyricOffset(deltaMs: Long) {
        runOnService(startForeground = false) { it.adjustLyricOffset(deltaMs) }
    }

    fun resetLyricOffset() {
        runOnService(startForeground = false) { it.resetLyricOffset() }
    }

    fun clearError() {
        _state.value = _state.value.copy(errorMessage = null)
    }

    fun retryCurrentTrack() {
        runOnService(startForeground = true) { it.retryCurrentTrack() }
    }
}
