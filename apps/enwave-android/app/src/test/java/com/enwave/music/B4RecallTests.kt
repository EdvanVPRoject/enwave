package com.enwave.music

import com.enwave.music.data.RecallEngine
import com.enwave.music.data.RecallSessionRow
import com.enwave.music.data.RecallWindow
import com.enwave.music.model.QueueOrigin
import com.enwave.music.model.SessionEndReason
import com.enwave.music.model.TrackItem
import com.enwave.music.model.TrackSource
import com.enwave.music.player.ListeningSessionTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class B4RecallTests {

    private fun localEpoch(tz: TimeZone, year: Int, month1Based: Int, day: Int, hour: Int, min: Int): Long {
        return Calendar.getInstance(tz).apply {
            set(year, month1Based - 1, day, hour, min, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    private fun row(
        id: Long,
        workKey: String,
        artist: String,
        genre: String?,
        activeMs: Long,
        durMs: Long,
        endedAt: Long,
        reason: String = "completed"
    ) = RecallSessionRow(
        id = id,
        trackId = "tr-$id",
        workKey = workKey,
        title = "Song $workKey",
        artist = artist,
        artistNorm = artist.lowercase(),
        genreRaw = genre,
        activePlayedMs = activeMs,
        durationMs = durMs,
        endReason = reason,
        endedAtEpochMs = endedAt
    )

    @Test
    fun emptyMidnightMonthBoundarySeekPauseCrossfadeHandoffDedupAndUnknownGenreMatchHandCalculations() {
        val tz = TimeZone.getTimeZone("GMT+07:00")
        val now = localEpoch(tz, 2026, 12, 15, 14, 0)

        // 1) Empty data -> no division by zero, hidden month comparison, empty genres
        val empty = RecallEngine.aggregate(emptyList(), RecallWindow.MONTH, now, tz)
        assertEquals(0L, empty.totalActiveMs)
        assertEquals(0, empty.totalValidPlays)
        assertNull(empty.monthOverMonthDeltaPct)
        assertTrue(empty.knownGenres.isEmpty())

        // 2) Verify ListeningSessionTracker excludes pause, buffering & seek from activePlayedMs
        val tracker = ListeningSessionTracker()
        val tr = TrackItem("s1", TrackSource.AUDIUS, "Evaluasi", "Hindia", streamUrl = "https://ex/s1.mp3", durationMs = 210_000L)
        tracker.startSession(tr, QueueOrigin.MANUAL, 210_000L, nowMonotonicMs = 0L, initiallyPlaying = true)
        tracker.onPlayingChanged(false, nowMonotonicMs = 60_000L) // +60s active
        tracker.onSeek(nowMonotonicMs = 90_000L) // paused during 60..90s -> +0s
        tracker.onPlayingChanged(true, nowMonotonicMs = 100_000L)
        tracker.onBufferingChanged(true, nowMonotonicMs = 160_000L) // +60s active
        tracker.onBufferingChanged(false, nowMonotonicMs = 175_000L) // buffering -> +0s
        val trackedRes = tracker.finalizeSession(SessionEndReason.COMPLETED, nowMonotonicMs = 235_000L)!! // +60s active
        assertEquals(180_000L, trackedRes.activePlayedMs)

        // 3) Hand-calculated fixture across midnight + month boundary (Nov 30 23:55 -> Dec 1 00:05 = 10 min)
        val dec1_0005 = localEpoch(tz, 2026, 12, 1, 0, 5)
        val dec10_1400 = localEpoch(tz, 2026, 12, 10, 14, 0)
        val rows = listOf(
            // Crosses midnight & month boundary: 300_000 ms in Nov (prev month), 300_000 ms in Dec hour 0
            row(1, "hindia::evaluasi", "Hindia", "INDIE_ID", 600_000L, 210_000L, dec1_0005),
            // Duplicate handoff echo 1.5s later -> MUST deduplicate!
            row(2, "hindia::evaluasi", "Hindia", "INDIE_ID", 600_000L, 210_000L, dec1_0005 + 1_500L),
            // Replay of same work using trackedRes.activePlayedMs (180_000 ms)
            row(3, "hindia::evaluasi", "Hindia", "INDIE_ID", trackedRes.activePlayedMs, 210_000L, dec10_1400),
            // Short 15s track played 11s (>= 70%) -> valid play, UNKNOWN genre excluded!
            row(4, "interlude::short", "Ambient", "UNKNOWN", 11_000L, 15_000L, dec10_1400 + 60_000L),
            // Quick skip 12s of 200s -> counts 12s active time, NOT a valid play
            row(5, "skip::quick", "Tulus", null, 12_000L, 200_000L, dec10_1400 + 120_000L, "skipped"),
            // Technical failure -> excluded completely
            row(6, "err::fail", "Failed", "POP_ID", 40_000L, 200_000L, dec10_1400 + 180_000L, "failed")
        )

        val summary = RecallEngine.aggregate(
            rawRows = rows,
            window = RecallWindow.MONTH,
            nowEpochMs = now,
            timeZone = tz,
            recordingEnabled = true,
            oldestLegacyHistoryMs = localEpoch(tz, 2026, 10, 1, 10, 0)
        )

        // Exact hand-calculated totals:
        // Dec active = 300_000 + 180_000 + 11_000 + 12_000 = 503_000 ms
        assertEquals(503_000L, summary.totalActiveMs)
        // Nov active = 300_000 ms -> delta = ((503_000 - 300_000) / 300_000) * 100 = +67.7%
        assertEquals(300_000L, summary.previousMonthActiveMs)
        assertEquals(67.7, summary.monthOverMonthDeltaPct!!, 0.05)
        assertEquals(3, summary.totalValidPlays)
        assertEquals(1, summary.totalReplays)
        assertEquals(300_000L, summary.hourlyActiveMs[0])
        assertEquals(1, summary.knownGenres.size)
        assertEquals("Indie", summary.knownGenres[0].genre)
        assertEquals(1, summary.mostReplayedTracks.size)
        assertEquals("hindia::evaluasi", summary.mostReplayedTracks[0].workKey)
        assertTrue(summary.hasLegacyAggregateOnlyHistory)
    }
}
