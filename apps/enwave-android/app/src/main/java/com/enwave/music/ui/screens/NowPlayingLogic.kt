package com.enwave.music.ui.screens

import com.enwave.music.model.NowPlayingMode
import kotlin.math.abs

enum class LyricsViewState {
    LOADING,
    LIVE_RADIO,
    SYNCED,
    UNSYNCED,
    UNAVAILABLE
}

enum class ArtworkGestureAction {
    NONE,
    NEXT_TRACK,
    PREV_TRACK,
    COLLAPSE_PLAYER
}

/**
 * Pure, testable B1 Now Playing interaction rules:
 * - Lyrics display state classification (loading, live radio, synced, unsynced, unavailable)
 * - Manual scroll detection for showing "Kembali ke baris aktif"
 * - Non-conflicting gesture thresholds guarding edge system navigation & vertical scrolling
 * - Transition timing within 120–220 ms honoring system reduced-motion preferences
 */
object NowPlayingLogic {

    const val DEFAULT_TRANSITION_MS = 160
    const val MIN_TRANSITION_MS = 120
    const val MAX_TRANSITION_MS = 220

    private const val EDGE_GUARD_FRACTION = 0.08f
    private const val ARTWORK_HORIZONTAL_THRESHOLD_DP = 72f
    private const val PLAYER_COLLAPSE_VERTICAL_THRESHOLD_DP = 96f
    private const val TRACK_ROW_SWIPE_THRESHOLD_DP = 84f

    fun transitionDurationMs(reducedMotion: Boolean, requestedMs: Int = DEFAULT_TRANSITION_MS): Int {
        if (reducedMotion) return 0
        return requestedMs.coerceIn(MIN_TRANSITION_MS, MAX_TRANSITION_MS)
    }

    fun resolveLyricsViewState(
        isLoading: Boolean,
        isLive: Boolean,
        syncedLinesCount: Int,
        plainLyrics: String?
    ): LyricsViewState = when {
        isLive -> LyricsViewState.LIVE_RADIO
        isLoading && syncedLinesCount == 0 && plainLyrics.isNullOrBlank() -> LyricsViewState.LOADING
        syncedLinesCount > 0 -> LyricsViewState.SYNCED
        !plainLyrics.isNullOrBlank() -> LyricsViewState.UNSYNCED
        else -> LyricsViewState.UNAVAILABLE
    }

    fun shouldShowReturnToActiveLyric(
        activeIndex: Int,
        firstVisibleIndex: Int,
        lastVisibleIndex: Int,
        userScrolledManually: Boolean
    ): Boolean {
        if (activeIndex < 0) return false
        if (!userScrolledManually) return false
        if (lastVisibleIndex < firstVisibleIndex) return true
        return activeIndex < firstVisibleIndex || activeIndex > lastVisibleIndex
    }

    /**
     * Classifies a completed drag on the artwork container without stealing:
     * - system back edge gestures (< 8% or > 92% width)
     * - ambiguous diagonal drags
     */
    fun classifyArtworkGesture(
        dragDxPx: Float,
        dragDyPx: Float,
        density: Float,
        startXFraction: Float
    ): ArtworkGestureAction {
        val safeDensity = density.coerceAtLeast(0.5f)
        if (startXFraction < EDGE_GUARD_FRACTION || startXFraction > (1f - EDGE_GUARD_FRACTION)) {
            return ArtworkGestureAction.NONE
        }
        val dxDp = dragDxPx / safeDensity
        val dyDp = dragDyPx / safeDensity
        val absDx = abs(dxDp)
        val absDy = abs(dyDp)

        if (absDx >= ARTWORK_HORIZONTAL_THRESHOLD_DP && absDx >= absDy * 1.4f) {
            return if (dxDp < 0f) ArtworkGestureAction.NEXT_TRACK else ArtworkGestureAction.PREV_TRACK
        }
        if (dyDp >= PLAYER_COLLAPSE_VERTICAL_THRESHOLD_DP && dyDp >= absDx * 1.5f) {
            return ArtworkGestureAction.COLLAPSE_PLAYER
        }
        return ArtworkGestureAction.NONE
    }

    fun shouldCollapseFromHeaderDrag(
        dragDxPx: Float,
        dragDyPx: Float,
        density: Float
    ): Boolean {
        val safeDensity = density.coerceAtLeast(0.5f)
        val dyDp = dragDyPx / safeDensity
        val absDx = abs(dragDxPx / safeDensity)
        return dyDp >= PLAYER_COLLAPSE_VERTICAL_THRESHOLD_DP && dyDp >= absDx * 1.4f
    }

    /**
     * Classifies horizontal swipe on a track row to enqueue with Undo,
     * rejecting system edges and vertical scrolling motions.
     */
    fun shouldTriggerTrackRowSwipeToQueue(
        dragDxPx: Float,
        dragDyPx: Float,
        density: Float,
        startXFraction: Float
    ): Boolean {
        val safeDensity = density.coerceAtLeast(0.5f)
        if (startXFraction < EDGE_GUARD_FRACTION || startXFraction > (1f - EDGE_GUARD_FRACTION)) {
            return false
        }
        val absDx = abs(dragDxPx / safeDensity)
        val absDy = abs(dragDyPx / safeDensity)
        return absDx >= TRACK_ROW_SWIPE_THRESHOLD_DP && absDx >= absDy * 1.6f
    }
}

/**
 * Pure persistence-backed Now Playing mode controller.
 * Switching modes mutates ONLY presentation mode — zero side effects on audio playback or queue.
 */
class NowPlayingModeStore(
    private val loadRaw: () -> String?,
    private val saveRaw: (String) -> Unit
) {
    var mode: NowPlayingMode = NowPlayingMode.fromWire(loadRaw())
        private set

    fun selectMode(next: NowPlayingMode): NowPlayingMode {
        if (next != mode) {
            mode = next
            saveRaw(next.wireValue)
        }
        return mode
    }

    fun exitFocusMode(): NowPlayingMode = selectMode(NowPlayingMode.CLASSIC)
}
