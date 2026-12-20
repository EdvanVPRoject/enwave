package com.enwave.music

import com.enwave.music.model.QueueEntry
import com.enwave.music.model.QueueOrigin
import com.enwave.music.model.RecommendationMode
import com.enwave.music.model.RepeatMode
import com.enwave.music.model.TrackItem
import com.enwave.music.model.TrackSource
import com.enwave.music.player.ListeningSessionTracker
import com.enwave.music.player.QueueEngine
import com.enwave.music.player.SavedPlaybackSession
import com.enwave.music.player.SessionPersistenceCoordinator
import com.enwave.music.player.SessionSaveTrigger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class A2SessionRestoreTests {

    private fun track(
        id: String,
        title: String,
        artist: String,
        source: TrackSource = TrackSource.AUDIUS,
        durationMs: Long = 210_000L,
        isLive: Boolean = false,
        streamUrl: String = "https://example.com/$id.mp3",
        downloadUrl: String? = null
    ) = TrackItem(
        id = id,
        source = source,
        title = title,
        artist = artist,
        streamUrl = streamUrl,
        downloadUrl = downloadUrl,
        durationMs = durationMs,
        isLive = isLive,
        workKey = "${artist.lowercase()}::${title.lowercase()}"
    )

    @Test
    fun a2_pauseAt0123RestoresPausedWithExactPositionAndDistinctDuplicateManualEntries() {
        val active = track("t1", "Evaluasi", "Hindia", durationMs = 210_000L)
        val dupTrack = track("t2", "Mangu", "Fourtwnty", durationMs = 240_000L)
        val entries = listOf(
            QueueEntry("qe-10", active, QueueOrigin.COLLECTION),
            QueueEntry("qe-11", dupTrack, QueueOrigin.MANUAL),
            QueueEntry("qe-12", dupTrack, QueueOrigin.MANUAL)
        )
        val saved = SavedPlaybackSession(
            currentTrackId = active.id,
            currentWorkKey = active.workKey,
            currentSource = active.source,
            positionMs = 83_000L, // 01:23
            durationMs = 210_000L,
            currentIndex = 0,
            entries = entries,
            shuffleMode = "off",
            repeatMode = RepeatMode.ALL,
            recommendationMode = RecommendationMode.EXPLORE,
            autoPlayEnabled = true,
            completed = false,
            updatedAtEpochMs = 1_700_000_000_000L
        )

        val roundTrip = SavedPlaybackSession.fromJsonString(saved.toJsonString())
        assertNotNull(roundTrip)
        val plan = SessionPersistenceCoordinator.prepareRestore(roundTrip!!)
        assertNotNull(plan)
        assertFalse("Cold restart must restore in PAUSED state (no spontaneous audio)", plan!!.playImmediately)
        assertTrue("Restore must NOT record duplicate history/session", plan.skipHistoryAndSessionRecord)
        assertEquals(83_000L, plan.positionMs)
        assertEquals(RepeatMode.ALL, plan.repeatMode)
        assertEquals(RecommendationMode.EXPLORE, plan.recommendationMode)
        assertEquals(3, plan.entries.size)
        assertEquals("qe-11", plan.entries[1].queueEntryId)
        assertEquals("qe-12", plan.entries[2].queueEntryId)
        assertNotEquals(plan.entries[1].queueEntryId, plan.entries[2].queueEntryId)

        // Restoring into QueueEngine preserves distinct IDs and prevents future ID collision
        val engine = QueueEngine()
        engine.restoreSession(plan)
        assertEquals(0, engine.currentIndex)
        assertEquals(3, engine.entries.size)
        val addedIdx = engine.enqueueManual(track("t3", "Rehat", "Kunto Aji"))
        assertNotNull(addedIdx)
        val allIds = engine.entries.map { it.queueEntryId }
        assertEquals(allIds.size, allIds.toSet().size)
    }

    @Test
    fun a2_periodicPersistenceThrottledToMaxOncePerTenSecondsWhileImmediateEventsSaveAtOnce() {
        val coord = SessionPersistenceCoordinator(periodicIntervalMs = 10_000L)
        assertTrue(coord.shouldPersist(SessionSaveTrigger.PERIODIC, isPlaying = true, nowMs = 1_000L))
        coord.recordPersisted(1_000L)

        // 5 seconds later while playing -> throttled (must NOT write)
        assertFalse(coord.shouldPersist(SessionSaveTrigger.PERIODIC, isPlaying = true, nowMs = 6_000L))
        // 9.999 seconds later -> still throttled
        assertFalse(coord.shouldPersist(SessionSaveTrigger.PERIODIC, isPlaying = true, nowMs = 10_999L))
        // 10.000 seconds later -> allowed
        assertTrue(coord.shouldPersist(SessionSaveTrigger.PERIODIC, isPlaying = true, nowMs = 11_000L))
        coord.recordPersisted(11_000L)

        // Paused periodic tick -> never writes
        assertFalse(coord.shouldPersist(SessionSaveTrigger.PERIODIC, isPlaying = false, nowMs = 30_000L))

        // Immediate events always persist regardless of periodic window
        assertTrue(coord.shouldPersist(SessionSaveTrigger.PAUSE, isPlaying = false, nowMs = 12_000L))
        assertTrue(coord.shouldPersist(SessionSaveTrigger.SEEK_END, isPlaying = true, nowMs = 12_500L))
        assertTrue(coord.shouldPersist(SessionSaveTrigger.QUEUE_CHANGE, isPlaying = true, nowMs = 12_600L))
    }

    @Test
    fun a2_completedSessionNeverResumesAtLastMillisecondAndLiveRadioResumesLiveAtZero() {
        val t1 = track("t1", "Evaluasi", "Hindia", durationMs = 200_000L)
        val t2 = track("t2", "Secukupnya", "Hindia", durationMs = 190_000L)

        // Single track finished at 199,500ms -> returns null (never resumes at last ms)
        val finishedSingle = SavedPlaybackSession(
            currentTrackId = t1.id,
            positionMs = 199_500L,
            durationMs = 200_000L,
            currentIndex = 0,
            entries = listOf(QueueEntry("qe-1", t1, QueueOrigin.MANUAL)),
            completed = false
        )
        assertNull(SessionPersistenceCoordinator.prepareRestore(finishedSingle))

        // Completed track with next queued track -> advances to next at 0ms (paused)
        val finishedWithNext = SavedPlaybackSession(
            currentTrackId = t1.id,
            positionMs = 200_000L,
            durationMs = 200_000L,
            currentIndex = 0,
            entries = listOf(
                QueueEntry("qe-1", t1, QueueOrigin.COLLECTION),
                QueueEntry("qe-2", t2, QueueOrigin.MANUAL)
            ),
            completed = true
        )
        val nextPlan = SessionPersistenceCoordinator.prepareRestore(finishedWithNext)
        assertNotNull(nextPlan)
        assertEquals(1, nextPlan!!.currentIndex)
        assertEquals("t2", nextPlan.activeTrack.id)
        assertEquals(0L, nextPlan.positionMs)
        assertFalse(nextPlan.playImmediately)

        // Live radio always resumes live broadcast at 0ms, paused
        val radio = track("radio:1", "Prambors FM", "Live", source = TrackSource.RADIO_FLAC, durationMs = 0L, isLive = true)
        val savedLive = SavedPlaybackSession(
            currentTrackId = radio.id,
            currentSource = TrackSource.RADIO_FLAC,
            positionMs = 45_000L,
            durationMs = 0L,
            currentIndex = 0,
            entries = listOf(QueueEntry("qe-5", radio, QueueOrigin.MANUAL))
        )
        val livePlan = SessionPersistenceCoordinator.prepareRestore(savedLive)
        assertNotNull(livePlan)
        assertEquals(0L, livePlan!!.positionMs)
        assertFalse(livePlan.playImmediately)
    }

    @Test
    fun a2_missingOfflineFileTriesFallbackOrExplainsWhilePreservingManualQueue() {
        val missingOffline = track(
            id = "audius:off1",
            title = "Hati-Hati di Jalan",
            artist = "Tulus",
            source = TrackSource.OFFLINE,
            streamUrl = "file:///storage/emulated/0/Download/ENWave/deleted.mp3",
            downloadUrl = "https://cdn.example.com/tulus.mp3"
        )
        val manualKeep = track("t2", "Monokrom", "Tulus")
        val saved = SavedPlaybackSession(
            currentTrackId = missingOffline.id,
            currentSource = TrackSource.OFFLINE,
            positionMs = 55_000L,
            durationMs = 240_000L,
            currentIndex = 0,
            entries = listOf(
                QueueEntry("qe-1", missingOffline, QueueOrigin.COLLECTION),
                QueueEntry("qe-2", manualKeep, QueueOrigin.MANUAL)
            )
        )

        // 1) Fallback succeeds -> swaps to online equivalent while keeping 55s position
        val recovered = SessionPersistenceCoordinator.prepareRestore(
            saved = saved,
            offlineFileExists = { false },
            fallbackResolver = { tr -> tr.copy(source = TrackSource.AUDIUS, streamUrl = tr.downloadUrl!!) }
        )
        assertNotNull(recovered)
        assertEquals(TrackSource.AUDIUS, recovered!!.activeTrack.source)
        assertEquals("https://cdn.example.com/tulus.mp3", recovered.activeTrack.streamUrl)
        assertEquals(55_000L, recovered.positionMs)
        assertNull(recovered.warningMessage)

        // 2) Fallback unavailable -> explains clearly & preserves waiting manual queue
        val unrecoverable = SessionPersistenceCoordinator.prepareRestore(
            saved = saved,
            offlineFileExists = { false },
            fallbackResolver = { null }
        )
        assertNotNull(unrecoverable)
        assertTrue(unrecoverable!!.requiresFallbackOnPlay)
        assertNotNull(unrecoverable.warningMessage)
        assertEquals(2, unrecoverable.entries.size)
        assertEquals("qe-2", unrecoverable.entries[1].queueEntryId)
        assertEquals(QueueOrigin.MANUAL, unrecoverable.entries[1].origin)
    }

    @Test
    fun a2_restoredMediaPositionDoesNotInflateActiveListeningTime() {
        val t1 = track("t1", "Evaluasi", "Hindia", durationMs = 200_000L)
        val tracker = ListeningSessionTracker()
        // Restored paused at 83_000ms media position -> active listening starts at 0ms!
        tracker.startSession(
            track = t1,
            origin = QueueOrigin.COLLECTION,
            durationMs = 200_000L,
            nowMonotonicMs = 10_000L,
            initiallyPlaying = false,
            initiallyBuffering = false
        )
        assertEquals(0L, tracker.currentActivePlayedMs(50_000L))
        // User presses Lanjutkan at t=50s and listens for 12s
        tracker.onPlayingChanged(true, 50_000L)
        assertEquals(12_000L, tracker.currentActivePlayedMs(62_000L))
    }
}
