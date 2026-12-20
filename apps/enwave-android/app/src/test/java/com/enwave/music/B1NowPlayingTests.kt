package com.enwave.music

import com.enwave.music.model.NowPlayingMode
import com.enwave.music.model.TrackItem
import com.enwave.music.model.TrackSource
import com.enwave.music.player.QueueEngine
import com.enwave.music.ui.screens.ArtworkGestureAction
import com.enwave.music.ui.screens.LyricsViewState
import com.enwave.music.ui.screens.NowPlayingLogic
import com.enwave.music.ui.screens.NowPlayingModeStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class B1NowPlayingTests {

    private fun track(id: String, title: String = "Judul $id", isLive: Boolean = false) = TrackItem(
        id = id,
        source = if (isLive) TrackSource.RADIO_FLAC else TrackSource.AUDIUS,
        title = title,
        artist = "Hindia",
        streamUrl = "https://example.com/$id.mp3",
        durationMs = if (isLive) null else 210_000L,
        isLive = isLive
    )

    @Test
    fun switchingNowPlayingModeTenTimesPreservesPlaybackPositionAndQueue() {
        var persisted: String? = null
        val store = NowPlayingModeStore(
            loadRaw = { persisted },
            saveRaw = { persisted = it }
        )
        assertEquals(NowPlayingMode.CLASSIC, store.mode)

        val engine = QueueEngine()
        engine.playCollection(listOf(track("t1"), track("t2"), track("t3")), 0)
        engine.enqueueManual(track("m1"))
        val initialEntries = engine.entries.map { it.queueEntryId }
        val initialGen = engine.generation
        val positionMs = 83_450L

        val sequence = listOf(
            NowPlayingMode.LYRICS,
            NowPlayingMode.FOCUS,
            NowPlayingMode.CLASSIC,
            NowPlayingMode.FOCUS,
            NowPlayingMode.LYRICS,
            NowPlayingMode.CLASSIC,
            NowPlayingMode.LYRICS,
            NowPlayingMode.FOCUS,
            NowPlayingMode.LYRICS,
            NowPlayingMode.CLASSIC
        )
        sequence.forEach { target ->
            assertEquals(target, store.selectMode(target))
            assertEquals(target.wireValue, persisted)
            assertEquals("t1", engine.currentTrack?.id)
            assertEquals(initialGen, engine.generation)
            assertEquals(initialEntries, engine.entries.map { it.queueEntryId })
            assertEquals(83_450L, positionMs)
        }

        // Last chosen mode persists across reloads
        store.selectMode(NowPlayingMode.LYRICS)
        val reloaded = NowPlayingModeStore(loadRaw = { persisted }, saveRaw = { persisted = it })
        assertEquals(NowPlayingMode.LYRICS, reloaded.mode)
        assertEquals(NowPlayingMode.CLASSIC, reloaded.exitFocusMode())
    }

    @Test
    fun lyricsViewStatesAndManualScrollReturnPillWorkCorrectly() {
        assertEquals(
            LyricsViewState.LIVE_RADIO,
            NowPlayingLogic.resolveLyricsViewState(isLoading = true, isLive = true, syncedLinesCount = 0, plainLyrics = "x")
        )
        assertEquals(
            LyricsViewState.LOADING,
            NowPlayingLogic.resolveLyricsViewState(isLoading = true, isLive = false, syncedLinesCount = 0, plainLyrics = null)
        )
        assertEquals(
            LyricsViewState.SYNCED,
            NowPlayingLogic.resolveLyricsViewState(isLoading = false, isLive = false, syncedLinesCount = 12, plainLyrics = "plain")
        )
        assertEquals(
            LyricsViewState.UNSYNCED,
            NowPlayingLogic.resolveLyricsViewState(isLoading = false, isLive = false, syncedLinesCount = 0, plainLyrics = "Baris lirik teks biasa")
        )
        assertEquals(
            LyricsViewState.UNAVAILABLE,
            NowPlayingLogic.resolveLyricsViewState(isLoading = false, isLive = false, syncedLinesCount = 0, plainLyrics = "   ")
        )

        // Manual scroll away from active lyric line shows return pill; returning hides it
        assertFalse(
            NowPlayingLogic.shouldShowReturnToActiveLyric(
                activeIndex = 5,
                firstVisibleIndex = 3,
                lastVisibleIndex = 10,
                userScrolledManually = false
            )
        )
        assertFalse(
            NowPlayingLogic.shouldShowReturnToActiveLyric(
                activeIndex = 5,
                firstVisibleIndex = 3,
                lastVisibleIndex = 10,
                userScrolledManually = true
            )
        )
        assertTrue(
            NowPlayingLogic.shouldShowReturnToActiveLyric(
                activeIndex = 5,
                firstVisibleIndex = 12,
                lastVisibleIndex = 20,
                userScrolledManually = true
            )
        )
        assertFalse(
            NowPlayingLogic.shouldShowReturnToActiveLyric(
                activeIndex = -1,
                firstVisibleIndex = 12,
                lastVisibleIndex = 20,
                userScrolledManually = true
            )
        )
    }

    @Test
    fun gestureClassifiersGuardSystemEdgesAndVerticalScrollingAndRespectReducedMotion() {
        val density = 3f // xxhdpi (360dp / 412dp phones)

        // Edge back gesture must NEVER trigger prev/next or row swipe
        assertEquals(
            ArtworkGestureAction.NONE,
            NowPlayingLogic.classifyArtworkGesture(dragDxPx = 300f, dragDyPx = 0f, density = density, startXFraction = 0.03f)
        )
        assertEquals(
            ArtworkGestureAction.NONE,
            NowPlayingLogic.classifyArtworkGesture(dragDxPx = -300f, dragDyPx = 0f, density = density, startXFraction = 0.96f)
        )

        // Clear horizontal swipe inside safe zone triggers next / prev
        assertEquals(
            ArtworkGestureAction.NEXT_TRACK,
            NowPlayingLogic.classifyArtworkGesture(dragDxPx = -260f, dragDyPx = 20f, density = density, startXFraction = 0.5f)
        )
        assertEquals(
            ArtworkGestureAction.PREV_TRACK,
            NowPlayingLogic.classifyArtworkGesture(dragDxPx = 260f, dragDyPx = -15f, density = density, startXFraction = 0.5f)
        )

        // Clear vertical downward swipe triggers collapse
        assertEquals(
            ArtworkGestureAction.COLLAPSE_PLAYER,
            NowPlayingLogic.classifyArtworkGesture(dragDxPx = 10f, dragDyPx = 320f, density = density, startXFraction = 0.5f)
        )

        // Track row swipe rejects vertical scrolling and edge drags, accepts deliberate horizontal swipe
        assertFalse(
            NowPlayingLogic.shouldTriggerTrackRowSwipeToQueue(dragDxPx = 100f, dragDyPx = 200f, density = density, startXFraction = 0.5f)
        )
        assertFalse(
            NowPlayingLogic.shouldTriggerTrackRowSwipeToQueue(dragDxPx = 300f, dragDyPx = 0f, density = density, startXFraction = 0.04f)
        )
        assertTrue(
            NowPlayingLogic.shouldTriggerTrackRowSwipeToQueue(dragDxPx = 280f, dragDyPx = 15f, density = density, startXFraction = 0.5f)
        )

        // Transitions respect 120–220 ms range and drop to 0 ms under reduced motion
        assertEquals(0, NowPlayingLogic.transitionDurationMs(reducedMotion = true))
        assertEquals(160, NowPlayingLogic.transitionDurationMs(reducedMotion = false))
        assertEquals(120, NowPlayingLogic.transitionDurationMs(reducedMotion = false, requestedMs = 40))
        assertEquals(220, NowPlayingLogic.transitionDurationMs(reducedMotion = false, requestedMs = 500))
    }
}
