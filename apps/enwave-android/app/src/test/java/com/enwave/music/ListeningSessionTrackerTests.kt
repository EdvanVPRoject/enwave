package com.enwave.music

import com.enwave.music.data.EnwaveDatabase
import com.enwave.music.model.QueueOrigin
import com.enwave.music.model.SessionEndReason
import com.enwave.music.model.TrackItem
import com.enwave.music.model.TrackSource
import com.enwave.music.player.ListeningSessionTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListeningSessionTrackerTests {

    private fun track(id: String, title: String = "Evaluasi", artist: String = "Hindia", durMs: Long = 200_000L) =
        TrackItem(
            id = id,
            source = TrackSource.AUDIUS,
            title = title,
            artist = artist,
            streamUrl = "https://example.com/$id.mp3",
            durationMs = durMs
        )

    @Test
    fun fiveSecondPlayPlusSixtySecondPausePlusSkipProducesFiveSecondsAndNoBonus() {
        val tracker = ListeningSessionTracker()
        tracker.startSession(track("t1"), QueueOrigin.AUTOPLAY, 200_000L, nowMonotonicMs = 1_000L, initiallyPlaying = true)
        // Plays for 5s -> pauses
        tracker.onPlayingChanged(false, nowMonotonicMs = 6_000L)
        // Paused for 60s -> user skips
        val result = tracker.finalizeSession(SessionEndReason.SKIPPED, nowMonotonicMs = 66_000L)
        assertNotNull(result)
        assertEquals(5_000L, result!!.activePlayedMs)
        assertEquals(SessionEndReason.SKIPPED, result.endReason)
        assertEquals(QueueOrigin.AUTOPLAY, result.origin)

        val delta = ListeningSessionTracker.evaluateSessionDeltas(result)
        assertFalse(delta.isSatisfiedPlay)
        assertTrue(delta.isQuickSkip)
        assertTrue("Quick skip must be light negative, not harsh block", delta.artistDelta < 0.0 && delta.artistDelta > -2.0)

        // Calling finalize again produces null (strictly one outcome per session)
        assertNull(tracker.finalizeSession(SessionEndReason.STOPPED, nowMonotonicMs = 70_000L))
    }

    @Test
    fun bufferingAndSeekingToNinetyPercentDoNotInflateActivePlayDuration() {
        val tracker = ListeningSessionTracker()
        tracker.startSession(track("t1"), QueueOrigin.MANUAL, 200_000L, nowMonotonicMs = 10_000L, initiallyPlaying = true)
        // 5s active play
        tracker.onBufferingChanged(true, nowMonotonicMs = 15_000L)
        // 15s buffering stall -> MUST NOT count
        tracker.onBufferingChanged(false, nowMonotonicMs = 30_000L)
        // 4s active play
        tracker.onSeek(nowMonotonicMs = 34_000L) // user seeks to 90% (180s)
        // 3s more play until track finishes
        val result = tracker.finalizeSession(SessionEndReason.COMPLETED, nowMonotonicMs = 37_000L)!!
        assertEquals(12_000L, result.activePlayedMs) // 5 + 4 + 3 = 12s, NOT 180s or 27s!
        val delta = ListeningSessionTracker.evaluateSessionDeltas(result)
        assertFalse("Seek to 90% with only 12s heard must NOT grant completion bonus", delta.isSatisfiedPlay)
        assertEquals(0.0, delta.artistDelta, 0.001)
    }

    @Test
    fun nextAfterSeventyPercentRealListeningCountsAsSatisfied() {
        val tracker = ListeningSessionTracker()
        tracker.startSession(track("t1"), QueueOrigin.MANUAL, 200_000L, nowMonotonicMs = 0L, initiallyPlaying = true)
        // Listens continuously for 145s (>= 70% of 200s), then presses Next
        val result = tracker.finalizeSession(SessionEndReason.SKIPPED, nowMonotonicMs = 145_000L)!!
        assertEquals(145_000L, result.activePlayedMs)
        val delta = ListeningSessionTracker.evaluateSessionDeltas(result)
        assertTrue(delta.isSatisfiedPlay)
        assertFalse(delta.isQuickSkip)
        assertTrue(delta.artistDelta > 2.0) // Manual origin carries slight positive weight
    }

    @Test
    fun streamFailureNeverPenalizesArtistTasteAndUsesBoundedCooldowns() {
        val tracker = ListeningSessionTracker()
        tracker.startSession(track("t_fail"), QueueOrigin.AUTOPLAY, 200_000L, nowMonotonicMs = 1_000L, initiallyPlaying = false, initiallyBuffering = true)
        val result = tracker.finalizeSession(SessionEndReason.FAILED, nowMonotonicMs = 4_000L)!!
        assertEquals(0L, result.activePlayedMs)
        val delta = ListeningSessionTracker.evaluateSessionDeltas(result)
        assertEquals(0.0, delta.artistDelta, 0.0001)
        assertEquals(0.0, delta.vibeDelta, 0.0001)
        assertFalse(delta.isQuickSkip)

        assertTrue(ListeningSessionTracker.cooldownMsForFailureCount(1) < ListeningSessionTracker.cooldownMsForFailureCount(2))
        assertTrue(ListeningSessionTracker.cooldownMsForFailureCount(2) < ListeningSessionTracker.cooldownMsForFailureCount(3))
    }

    @Test
    fun queueSwitchLastTrackEndAndDeviceHandoffRecordCleanSingleOutcomes() {
        val tracker = ListeningSessionTracker()

        // 1. Queue switch (REPLACED) after 8s -> no quick-skip penalty since replaced directly
        tracker.startSession(track("a"), QueueOrigin.COLLECTION, 200_000L, nowMonotonicMs = 0L, initiallyPlaying = true)
        val replaced = tracker.finalizeSession(SessionEndReason.REPLACED, nowMonotonicMs = 8_000L)!!
        assertEquals(SessionEndReason.REPLACED, replaced.endReason)
        assertEquals(0.0, ListeningSessionTracker.evaluateSessionDeltas(replaced).artistDelta, 0.001)

        // 2. Last track completes naturally (COMPLETED)
        tracker.startSession(track("b"), QueueOrigin.MANUAL, 180_000L, nowMonotonicMs = 10_000L, initiallyPlaying = true)
        val completed = tracker.finalizeSession(SessionEndReason.COMPLETED, nowMonotonicMs = 190_000L)!!
        assertEquals(180_000L, completed.activePlayedMs)
        assertTrue(ListeningSessionTracker.evaluateSessionDeltas(completed).isSatisfiedPlay)

        // 3. Device handoff (STOPPED) after 6s -> no quick-skip penalty
        tracker.startSession(track("c"), QueueOrigin.AUTOPLAY, 200_000L, nowMonotonicMs = 200_000L, initiallyPlaying = true)
        val handoff = tracker.finalizeSession(SessionEndReason.STOPPED, nowMonotonicMs = 206_000L)!!
        assertEquals(SessionEndReason.STOPPED, handoff.endReason)
        assertEquals(0.0, ListeningSessionTracker.evaluateSessionDeltas(handoff).artistDelta, 0.001)
    }

    @Test
    fun timeDecayReducesOlderTasteSignalsAndMigrationStatementsAreNonDestructive() {
        val t0 = 1_700_000_000_000L
        val fresh = ListeningSessionTracker.applyTimeDecay(10.0, t0, t0)
        val half = ListeningSessionTracker.applyTimeDecay(10.0, t0, t0 + 30L * 86_400_000L)
        val quarter = ListeningSessionTracker.applyTimeDecay(10.0, t0, t0 + 60L * 86_400_000L)
        assertEquals(10.0f, fresh, 0.01f)
        assertEquals(5.0f, half, 0.05f)
        assertEquals(2.5f, quarter, 0.05f)

        assertTrue(EnwaveDatabase.DB_VERSION >= 5)
        assertTrue(EnwaveDatabase.MIGRATION_3_TO_4_STATEMENTS.size == 4)
        assertTrue(EnwaveDatabase.MIGRATION_3_TO_4_STATEMENTS.none { it.contains("DROP ", ignoreCase = true) })
        assertTrue(EnwaveDatabase.MIGRATION_3_TO_4_STATEMENTS.none { it.contains("DELETE ", ignoreCase = true) })
        assertTrue(EnwaveDatabase.MIGRATION_4_TO_5_STATEMENTS.any { it.contains("INSERT INTO playlist_items_v5", ignoreCase = true) })
        assertTrue(EnwaveDatabase.MIGRATION_4_TO_5_STATEMENTS.any { it.contains("idx_listening_sessions_ended_at", ignoreCase = true) })
    }
}
