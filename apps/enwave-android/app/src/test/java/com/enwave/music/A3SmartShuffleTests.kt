package com.enwave.music

import com.enwave.music.model.AudioFeatureHint
import com.enwave.music.model.QueueOrigin
import com.enwave.music.model.RepeatMode
import com.enwave.music.model.ShuffleMode
import com.enwave.music.model.TrackItem
import com.enwave.music.model.TrackSource
import com.enwave.music.player.QueueEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class A3SmartShuffleTests {

    private fun track(
        id: String,
        title: String,
        artist: String,
        workKey: String? = null
    ) = TrackItem(
        id = id,
        source = TrackSource.AUDIUS,
        title = title,
        artist = artist,
        streamUrl = "https://example.com/$id.mp3",
        durationMs = 210_000L,
        workKey = workKey
    )

    @Test
    fun a3_edgeSizesZeroOneTwoAndHundredPreserveExactCollectionIds() {
        // 0 entries
        val e0 = QueueEngine(Random(7))
        assertTrue(e0.setShuffleMode(ShuffleMode.SMART).isEmpty())
        assertEquals(ShuffleMode.SMART, e0.shuffleMode)

        // 1 entry
        val e1 = QueueEngine(Random(7))
        e1.playCollection(listOf(track("t1", "Song 1", "Artist A")), startIndex = 0)
        assertTrue(e1.setShuffleMode(ShuffleMode.SMART).isEmpty())
        assertEquals(listOf("t1"), e1.tracks.map { it.id })

        // 2 entries (1 active + 1 upcoming)
        val e2 = QueueEngine(Random(7))
        e2.playCollection(listOf(track("t1", "Song 1", "Artist A"), track("t2", "Song 2", "Artist B")), startIndex = 0)
        val up2 = e2.setShuffleMode(ShuffleMode.SMART)
        assertEquals(1, up2.size)
        assertEquals("t2", up2.first().track.id)

        // 100 entries across 10 artists (10 songs each): Smart Shuffle spreads artists with 0 consecutive repeats
        val artists = (1..10).map { "Artist $it" }
        val hundred = (0 until 100).map { idx ->
            val a = artists[idx / 10]
            track("t$idx", "Track $idx", a)
        }
        val e100 = QueueEngine(Random(12345))
        e100.playCollection(hundred, startIndex = 0, shuffle = false)
        val beforeIds = e100.upcomingEntries.map { it.queueEntryId }.toSet()
        assertEquals(99, beforeIds.size)

        val smartUpcoming = e100.setShuffleMode(ShuffleMode.SMART)
        val afterIds = smartUpcoming.map { it.queueEntryId }.toSet()
        assertEquals("Exact set of collection queueEntryIds must be invariant", beforeIds, afterIds)
        assertEquals(99, smartUpcoming.size)
        assertEquals("t0", e100.currentTrack?.id)

        // Check zero back-to-back same artist in 99 smart-shuffled tracks (10 artists, max 10 each <= ceil(99/2))
        var prevArtist = e100.currentTrack!!.artist
        var consecutiveSame = 0
        for (entry in smartUpcoming) {
            if (entry.track.artist == prevArtist) consecutiveSame++
            prevArtist = entry.track.artist
        }
        assertEquals("Smart shuffle must avoid consecutive same artist when alternatives exist", 0, consecutiveSame)
    }

    @Test
    fun a3_singleArtistAlbumPlaysAllEntriesAndSpreadsIdenticalWorks() {
        val album = listOf(
            track("a1", "Evaluasi", "Hindia", workKey = "hindia::evaluasi"),
            track("a2", "Secukupnya", "Hindia", workKey = "hindia::secukupnya"),
            track("a3", "Secukupnya (Acoustic)", "Hindia", workKey = "hindia::secukupnya"),
            track("a4", "Rumah Ke Rumah", "Hindia", workKey = "hindia::rumah ke rumah"),
            track("a5", "Membasuh", "Hindia", workKey = "hindia::membasuh")
        )
        val engine = QueueEngine(Random(99))
        engine.playCollection(album, startIndex = 0)
        val beforeIds = engine.upcomingEntries.map { it.queueEntryId }.toSet()

        val smart = engine.setShuffleMode(ShuffleMode.SMART)
        assertEquals("Single-artist album must keep ALL entries", beforeIds, smart.map { it.queueEntryId }.toSet())
        assertEquals(4, smart.size)

        // Identical workKey ("hindia::secukupnya") should NOT be adjacent when other works exist
        val secIndices = smart.mapIndexedNotNull { idx, e ->
            if (e.track.workKey == "hindia::secukupnya") idx else null
        }
        assertEquals(2, secIndices.size)
        assertTrue(
            "Identical works should be spread apart",
            kotlin.math.abs(secIndices[1] - secIndices[0]) > 1
        )
    }

    @Test
    fun a3_manualDuplicatesInsertDuringShuffleRestoreOriginalWithoutResurrectingDeletedAndRepeat() {
        val collection = (1..8).map { i -> track("c$i", "Song $i", "Artist ${(i % 4) + 1}") }
        val engine = QueueEngine(Random(2026))
        engine.playCollection(collection, startIndex = 0)
        engine.pushHistory(track("hist1", "History Song", "Old Artist"))

        // Duplicate manual entries + AutoPlay tail
        engine.enqueueManual(track("m1", "Manual Dup", "Tulus"))
        engine.enqueueManual(track("m1", "Manual Dup", "Tulus"))
        engine.appendAutoPlay(engine.generation, "c1", listOf(track("auto1", "Auto Song", "Sal Priadi") to "Serupa"))

        val manualIdsBefore = engine.upcomingEntries.filter { it.origin == QueueOrigin.MANUAL }.map { it.queueEntryId }
        val collectionOrderOriginal = engine.upcomingEntries.filter { it.origin == QueueOrigin.COLLECTION }.map { it.queueEntryId }
        val autoIdBefore = engine.upcomingEntries.first { it.origin == QueueOrigin.AUTOPLAY }.queueEntryId
        assertEquals(2, manualIdsBefore.size)
        assertNotEquals(manualIdsBefore[0], manualIdsBefore[1])

        // Enable SMART shuffle -> manual stays pinned at front, autoplay stays at tail, history & active untouched
        engine.setShuffleMode(ShuffleMode.SMART)
        assertEquals("c1", engine.currentTrack?.id)
        assertEquals(listOf("hist1"), engine.historyStack.map { it.id })
        assertEquals(
            manualIdsBefore,
            engine.upcomingEntries.take(2).map { it.queueEntryId }
        )
        assertEquals(autoIdBefore, engine.upcomingEntries.last().queueEntryId)
        assertEquals(
            collectionOrderOriginal.toSet(),
            engine.upcomingEntries.filter { it.origin == QueueOrigin.COLLECTION }.map { it.queueEntryId }.toSet()
        )

        // Insert another manual track while shuffle is active + delete one collection entry (c4)
        engine.enqueueNext(track("m_live", "Play Next", "Bernadya"))
        val deletedCollectionId = engine.upcomingEntries.first { it.track.id == "c4" }.queueEntryId
        assertNotNull(engine.removeEntryById(deletedCollectionId))

        // Repeat interaction does not lose shuffle or manual entries
        engine.setRepeatMode(RepeatMode.ALL)
        assertEquals(RepeatMode.ALL, engine.repeatMode)
        assertEquals(ShuffleMode.SMART, engine.shuffleMode)

        // Turn shuffle OFF -> restores original relative order of STILL-WAITING collection entries
        // WITHOUT resurrecting deleted c4, keeping m_live + duplicate manuals at front!
        engine.setShuffleMode(ShuffleMode.OFF)
        assertEquals(ShuffleMode.OFF, engine.shuffleMode)
        val remainingCollectionIds = engine.upcomingEntries
            .filter { it.origin == QueueOrigin.COLLECTION }
            .map { it.queueEntryId }
        assertEquals(
            collectionOrderOriginal.filter { it != deletedCollectionId },
            remainingCollectionIds
        )
        assertEquals(listOf("m_live", "m1", "m1"), engine.upcomingEntries.filter { it.origin == QueueOrigin.MANUAL }.map { it.track.id })
    }

    @Test
    fun a3_optionalAudioFeatureHintContractRoundTripsCleanlyForSession2Flow() {
        val tr = track("t_bpm", "Evaluasi", "Hindia").copy(
            audioFeatures = AudioFeatureHint(
                tempoBpm = 118.5,
                energy = 0.72,
                source = "local_metadata",
                algorithmVersion = 1
            )
        )
        val parsed = TrackItem.fromJson(tr.toJson())
        assertNotNull(parsed)
        assertNotNull(parsed!!.audioFeatures)
        assertEquals(118.5, parsed.audioFeatures!!.tempoBpm!!, 0.001)
        assertEquals(0.72, parsed.audioFeatures!!.energy!!, 0.001)
        assertEquals("local_metadata", parsed.audioFeatures!!.source)
    }
}
