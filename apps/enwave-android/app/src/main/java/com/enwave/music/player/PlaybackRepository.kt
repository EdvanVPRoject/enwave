package com.enwave.music.player

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.ContextCompat
import com.enwave.music.model.EqSettings
import com.enwave.music.model.PlaybackState
import com.enwave.music.model.RepeatMode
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

    fun playTrack(track: TrackItem, startPositionMs: Long = 0L) {
        runOnService(startForeground = true) { it.playSingleTrack(track, startPositionMs) }
    }

    fun playQueue(tracks: List<TrackItem>, startIndex: Int = 0, shuffle: Boolean = false) {
        if (tracks.isEmpty()) return
        runOnService(startForeground = true) { it.playTrackList(tracks, startIndex, shuffle) }
    }

    fun addToQueue(track: TrackItem) {
        runOnService(startForeground = false) { it.enqueueTrack(track) }
    }

    fun playNextInQueue(track: TrackItem) {
        runOnService(startForeground = false) { it.enqueueNext(track) }
    }

    fun removeFromQueue(absoluteIndex: Int) {
        runOnService(startForeground = false) { it.removeQueueIndex(absoluteIndex) }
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

    fun cycleRepeatMode() {
        runOnService(startForeground = false) { it.cycleRepeatMode() }
    }

    fun setRepeatMode(mode: RepeatMode) {
        runOnService(startForeground = false) { it.setRepeatMode(mode) }
    }

    fun setAutoPlayEnabled(enabled: Boolean) {
        runOnService(startForeground = false) { it.setAutoPlayEnabled(enabled) }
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
}
