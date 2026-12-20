package com.enwave.music

import com.enwave.music.data.HomeFeedBuilder
import com.enwave.music.model.PlayHistoryEntry
import com.enwave.music.model.PlaybackSessionKind
import com.enwave.music.model.QueueOrigin
import com.enwave.music.model.TrackItem
import com.enwave.music.model.TrackSource
import com.enwave.music.player.QueueEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class A4WaveAndRadioTests {

    private fun track(id: String, title: String, artist: String, isLive: Boolean = false) = TrackItem(
        id = id,
        source = if (isLive) TrackSource.RADIO_FLAC else TrackSource.AUDIUS,
        title = title,
        artist = artist,
        streamUrl = "https://example.com/$id.mp3",
        durationMs = if (isLive) 0L else 210_000L,
        isLive = isLive,
        workKey = "${artist.lowercase()}::${title.lowercase()}"
    )

    @Test
    fun a4_waveActivatesSessionAutoPlayWithoutMutatingGlobalPreferenceAndResetsOnRegularPlay() {
        val engine = QueueEngine()
        engine.setAutoPlayEnabled(false)
        assertFalse(engine.autoPlayEnabled)
        assertFalse(engine.effectiveAutoPlayEnabled)

        val seed = track("t1", "Evaluasi", "Hindia")
        engine.startAlgorithmicSession(
            kind = PlaybackSessionKind.WAVE,
            seedTrack = seed,
            initialBatch = listOf(track("t2", "Mangu", "Fourtwnty") to "Wave Personal")
        )
        // Global autoPlayEnabled stays FALSE, while session continuation is active!
        assertFalse("Global autoPlayEnabled preference must remain false", engine.autoPlayEnabled)
        assertTrue("Wave session must enable continuation for this session only", engine.effectiveAutoPlayEnabled)
        assertTrue(engine.canAppendAutoPlay())
        assertEquals(PlaybackSessionKind.WAVE, engine.sessionKind)

        // Switching back to a standard single track restores global autoPlayEnabled = false
        engine.playSingleFromSearch(track("t3", "Monokrom", "Tulus"))
        assertFalse(engine.autoPlayEnabled)
        assertFalse(engine.effectiveAutoPlayEnabled)
        assertFalse(engine.canAppendAutoPlay())
    }

    @Test
    fun a4_trackRadioOnActiveTrackDoesNotRestartAndSupportsUndoOfReplacedCollection() {
        val engine = QueueEngine()
        val col = listOf(
            track("c1", "Evaluasi", "Hindia"),
            track("c2", "Secukupnya", "Hindia"),
            track("c3", "Rumah Ke Rumah", "Hindia")
        )
        engine.playCollection(col, startIndex = 0)
        engine.enqueueManual(track("m1", "Rehat", "Kunto Aji"))

        // Start Radio Lagu on currently playing c1
        val res = engine.startAlgorithmicSession(
            kind = PlaybackSessionKind.TRACK_RADIO,
            seedTrack = col[0],
            initialBatch = listOf(track("r1", "Mangu", "Fourtwnty") to "Radio Lagu"),
            preserveCurrentIfSameTrack = true
        )
        assertTrue("Radio Lagu on currently active track must NOT restart from 0ms", res.keptCurrentTrackWithoutRestart)
        assertEquals(2, res.replacedCollectionCount)
        assertEquals("c1", engine.currentTrack?.id)
        // Manual queue preserved ahead of radio items
        assertEquals(listOf("c1", "m1", "r1"), engine.tracks.map { it.id })
        assertEquals(QueueOrigin.MANUAL, engine.entries[1].origin)

        // Undo ("Urungkan") restores previous upcoming snapshot including c2, c3
        engine.restoreUpcoming(res.previousUpcomingSnapshot)
        assertEquals(listOf("c1", "m1", "c2", "c3"), engine.tracks.map { it.id })
    }

    @Test
    fun a4_simulate30TransitionsAndLateResponseFromWaveToTrackRadioToArtistRadio() {
        val catalog = (1..60).map { i ->
            track("cat$i", "Song $i", "Artist ${(i % 12) + 1}")
        }
        val engine = QueueEngine()

        // Pin two manual user choices that must NEVER be lost across 30 session transitions
        engine.playSingleFromSearch(catalog[0])
        engine.enqueueManual(track("man1", "Manual Keep 1", "Tulus"))
        engine.enqueueManual(track("man2", "Manual Keep 2", "Nadin Amizah"))

        // Specific late-response test: Wave -> Radio Lagu -> Radio Artis where Wave responds LAST
        val waveRes = engine.startAlgorithmicSession(
            kind = PlaybackSessionKind.WAVE,
            seedTrack = catalog[1]
        )
        val trackRadioRes = engine.startAlgorithmicSession(
            kind = PlaybackSessionKind.TRACK_RADIO,
            seedTrack = catalog[2]
        )
        val artistRadioRes = engine.startAlgorithmicSession(
            kind = PlaybackSessionKind.ARTIST_RADIO,
            seedTrack = catalog[3],
            seedArtistName = catalog[3].artist
        )
        assertTrue(artistRadioRes.generation > trackRadioRes.generation)
        assertTrue(trackRadioRes.generation > waveRes.generation)

        // Late responses from Wave and Track Radio MUST be discarded!
        assertTrue(
            "Late Wave response must be rejected",
            engine.appendAutoPlay(waveRes.generation, catalog[1].id, listOf(catalog[40] to "Late Wave")).isEmpty()
        )
        assertTrue(
            "Late Track Radio response must be rejected",
            engine.appendAutoPlay(trackRadioRes.generation, catalog[2].id, listOf(catalog[41] to "Late Track")).isEmpty()
        )
        assertFalse(engine.tracks.any { it.id == "cat40" || it.id == "cat41" })

        // Valid Artist Radio refill accepted and deduplicates concurrent duplicate response!
        val batch = listOf(catalog[10] to "Radio Artis", catalog[11] to "Radio Artis")
        val firstAppend = engine.appendAutoPlay(artistRadioRes.generation, catalog[3].id, batch)
        assertEquals(2, firstAppend.size)
        val duplicateConcurrentAppend = engine.appendAutoPlay(artistRadioRes.generation, catalog[3].id, batch)
        assertTrue("Concurrent duplicate refill must add 0 duplicates", duplicateConcurrentAppend.isEmpty())

        // Simulate 30 rapid transitions with progressive refills when <= 2 remain
        val kinds = listOf(
            PlaybackSessionKind.WAVE,
            PlaybackSessionKind.TRACK_RADIO,
            PlaybackSessionKind.ARTIST_RADIO
        )
        var cursor = 4
        for (step in 0 until 30) {
            val kind = kinds[step % kinds.size]
            val seed = catalog[cursor % catalog.size]
            cursor++
            val prevGen = engine.generation
            val prevSeed = engine.currentTrack?.id.orEmpty()

            val started = engine.startAlgorithmicSession(
                kind = kind,
                seedTrack = seed,
                seedArtistName = seed.artist,
                initialBatch = listOf(catalog[(cursor + 1) % catalog.size] to kind.displayLabel),
                preserveCurrentIfSameTrack = (kind == PlaybackSessionKind.TRACK_RADIO)
            )

            // Late response from previous step must be rejected
            val stale = engine.appendAutoPlay(prevGen, prevSeed, listOf(catalog[(cursor + 20) % catalog.size] to "Stale"))
            assertTrue("Stale transition response at step $step must be discarded", stale.isEmpty())

            // Progressive refill triggers when <= 2 upcoming tracks remain (and dedups concurrent call)
            val refillCandidates = listOf(
                catalog[(cursor + 2) % catalog.size] to kind.displayLabel,
                catalog[(cursor + 3) % catalog.size] to kind.displayLabel
            )
            engine.appendAutoPlay(started.generation, seed.id, refillCandidates)
            engine.appendAutoPlay(started.generation, seed.id, refillCandidates)

            // Verify invariants on every single step:
            // 1. Both manual picks remain intact
            val manualIds = engine.upcomingEntries.filter { it.origin == QueueOrigin.MANUAL }.map { it.track.id }
            assertEquals("Manual queue must never be lost at step $step", listOf("man1", "man2"), manualIds)
            // 2. Zero duplicate track IDs inside AUTOPLAY entries
            val autoIds = engine.upcomingEntries.filter { it.origin == QueueOrigin.AUTOPLAY }.map { it.track.id }
            assertEquals("No duplicate AUTOPLAY entries allowed at step $step", autoIds.size, autoIds.toSet().size)
        }

        // Exhaustion guard stops infinite prefetch loop cleanly
        engine.markCandidatesExhausted()
        assertFalse(engine.canAppendAutoPlay())
        assertFalse(engine.shouldPrefetchAutoPlay())
    }

    @Test
    fun a4_forgottenFavoritesSelectsOnlyVerified30DayOldTracksAndSeparatesUnverified() {
        val now = 1_750_000_000_000L
        val dayMs = 86_400_000L

        val oldFav = track("f_old", "Lama Disukai", "Hindia")
        val recentFav = track("f_recent", "Baru Diputar", "Tulus")
        val unverifiedFav = track("f_unknown", "Tanpa Waktu", "Bernadya")

        val history = listOf(
            PlayHistoryEntry(oldFav, lastPlayedAt = now - 45L * dayMs, playCount = 3),
            PlayHistoryEntry(recentFav, lastPlayedAt = now - 5L * dayMs, playCount = 2)
            // unverifiedFav has NO play_history timestamp!
        )

        val res = HomeFeedBuilder.selectForgottenFavorites(
            favorites = listOf(oldFav, recentFav, unverifiedFav),
            history = history,
            nowEpochMs = now
        )
        assertEquals(listOf("f_old"), res.forgotten.map { it.id })
        assertEquals(listOf("f_unknown"), res.unverifiedTimestamp.map { it.id })

        // Empty when only recent or unverified favorites exist -> section hidden on Home
        val emptyRes = HomeFeedBuilder.selectForgottenFavorites(
            favorites = listOf(recentFav, unverifiedFav),
            history = history,
            nowEpochMs = now
        )
        assertTrue(emptyRes.forgotten.isEmpty())
    }
}
