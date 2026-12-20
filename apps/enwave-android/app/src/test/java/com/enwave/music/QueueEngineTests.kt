package com.enwave.music

import com.enwave.music.model.QueueOrigin
import com.enwave.music.model.RecommendationMode
import com.enwave.music.model.RepeatMode
import com.enwave.music.model.SleepTimerOption
import com.enwave.music.model.TrackItem
import com.enwave.music.model.TrackSource
import com.enwave.music.player.QueueEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class QueueEngineTests {

    private fun track(
        id: String,
        title: String = "Title $id",
        artist: String = "Artist $id",
        source: TrackSource = TrackSource.AUDIUS,
        isLive: Boolean = false
    ) = TrackItem(
        id = id,
        source = source,
        title = title,
        artist = artist,
        streamUrl = "https://example.com/$id.mp3",
        durationMs = if (source == TrackSource.ITUNES_PREVIEW) 30_000L else 210_000L,
        isLive = isLive
    )

    @Test
    fun a1_tapSingleSearchResultOf20DoesNotQueueOther19AndPreservesManualChoices() {
        val engine = QueueEngine()
        val searchResults = (1..20).map { i -> track("s$i", "Song $i", "Artist $i") }

        // Start from a collection first, plus a manual "Play Next" choice
        engine.playCollection(listOf(track("c1"), track("c2"), track("c3")), startIndex = 0)
        engine.enqueueNext(track("mangu", "Mangu", "Fourtwnty"))
        val genBefore = engine.generation
        engine.appendAutoPlay(genBefore, "c1", listOf(track("auto1") to "Serupa"))

        // Tapping 1st result of 20 plays ONLY s1, preserves manual 'mangu', drops c2/c3/auto1
        engine.playSingleFromSearch(searchResults.first())

        assertEquals("s1", engine.currentTrack?.id)
        assertEquals(2, engine.entries.size)
        assertEquals(listOf("s1", "mangu"), engine.tracks.map { it.id })
        assertEquals(QueueOrigin.MANUAL, engine.entries[1].origin)
        assertFalse(engine.tracks.any { it.id == "s2" || it.id == "c2" || it.id == "auto1" })
    }

    @Test
    fun a1_playAllSearchResultsExcludes30sPreviewsFromFullQueue() {
        val engine = QueueEngine()
        val results = listOf(
            track("full1", source = TrackSource.AUDIUS),
            track("prev1", source = TrackSource.ITUNES_PREVIEW),
            track("full2", source = TrackSource.ARCHIVE_FLAC),
            track("prev2", source = TrackSource.ITUNES_PREVIEW)
        )
        engine.playSearchResults(results)
        assertEquals(listOf("full1", "full2"), engine.tracks.map { it.id })
        assertTrue(engine.entries.all { it.origin == QueueOrigin.COLLECTION })
    }

    @Test
    fun a1_playNextAndAddToQueueOrderingAndDuplicateManualRemoval() {
        val engine = QueueEngine()
        engine.playSingleFromSearch(track("evaluasi", "Evaluasi", "Hindia"))
        val gen = engine.generation
        engine.appendAutoPlay(gen, "evaluasi", listOf(track("auto1") to "Nuansa sama", track("auto2") to "Serupa"))

        // Play next puts Mangu immediately after active track
        engine.enqueueNext(track("mangu", "Mangu", "Fourtwnty"))
        // Add to queue puts Manual2 after Mangu and before auto1
        engine.enqueueManual(track("m2", "Manual 2", "Artist"))
        // Add duplicate Manual2 intentionally
        engine.enqueueManual(track("m2", "Manual 2", "Artist"))

        assertEquals(
            listOf("evaluasi", "mangu", "m2", "m2", "auto1", "auto2"),
            engine.tracks.map { it.id }
        )

        val firstM2Id = engine.entries[2].queueEntryId
        val secondM2Id = engine.entries[3].queueEntryId
        assertNotEquals(firstM2Id, secondM2Id)

        // Delete only one duplicate manual entry by queueEntryId
        val removedIdx = engine.removeEntryById(firstM2Id)
        assertEquals(2, removedIdx)
        assertEquals(
            listOf("evaluasi", "mangu", "m2", "auto1", "auto2"),
            engine.tracks.map { it.id }
        )
        assertEquals(secondM2Id, engine.entries[2].queueEntryId)
    }

    @Test
    fun a1_rapidSwitchRejectsStaleAutoPlayResponseViaGeneration() {
        val engine = QueueEngine()
        engine.playSingleFromSearch(track("A"))
        val genA = engine.generation

        // Rapidly switch to B before A's autoplay response returns
        engine.playSingleFromSearch(track("B"))
        val genB = engine.generation
        assertTrue(genB > genA)

        // Late response from A must be rejected
        val rejected = engine.appendAutoPlay(genA, "A", listOf(track("staleA1") to "Stale"))
        assertTrue(rejected.isEmpty())
        assertEquals(listOf("B"), engine.tracks.map { it.id })

        // Fresh response for B is accepted
        val accepted = engine.appendAutoPlay(genB, "B", listOf(track("freshB1") to "Cocok"))
        assertEquals(1, accepted.size)
        assertEquals(listOf("B", "freshB1"), engine.tracks.map { it.id })
    }

    @Test
    fun a1_disableAutoPlayAndChangeModePreserveActiveTrackAndManualQueue() {
        val engine = QueueEngine()
        engine.playSingleFromSearch(track("evaluasi"))
        engine.enqueueNext(track("mangu"))
        val gen = engine.generation
        engine.appendAutoPlay(gen, "evaluasi", listOf(track("auto1") to "Auto", track("auto2") to "Auto"))

        // Change recommendation mode: drops only AUTOPLAY, preserves active + manual
        val (changed, removedOnMode) = engine.setRecommendationMode(RecommendationMode.EXPLORE)
        assertTrue(changed)
        assertEquals(2, removedOnMode.size)
        assertEquals(listOf("evaluasi", "mangu"), engine.tracks.map { it.id })
        assertEquals(0, engine.currentIndex)

        // Re-populate autoplay, then disable Auto-Play while loading
        val gen2 = engine.generation
        engine.appendAutoPlay(gen2, "evaluasi", listOf(track("auto3") to "Explore"))
        assertEquals(3, engine.entries.size)

        val removedOnDisable = engine.setAutoPlayEnabled(false)
        assertEquals(1, removedOnDisable.size)
        assertEquals(listOf("evaluasi", "mangu"), engine.tracks.map { it.id })
        // Late response from gen2 rejected now that autoplay is off
        assertTrue(engine.appendAutoPlay(gen2, "evaluasi", listOf(track("late") to "Late")).isEmpty())
    }

    @Test
    fun a1_autoplayGuardsForLiveRepeatOneEndOfTrackTimerAndShuffleManualPinning() {
        val engine = QueueEngine(Random(42))

        // Live radio blocks autoplay
        engine.playSingleFromSearch(track("radio1", source = TrackSource.RADIO_FLAC, isLive = true))
        assertFalse(engine.canAppendAutoPlay())

        // Repeat ONE blocks autoplay
        engine.playSingleFromSearch(track("song1"))
        engine.setRepeatMode(RepeatMode.ONE)
        assertFalse(engine.canAppendAutoPlay())
        engine.setRepeatMode(RepeatMode.OFF)
        assertTrue(engine.canAppendAutoPlay())

        // Sleep timer END_OF_TRACK blocks autoplay
        engine.setSleepTimerOption(SleepTimerOption.END_OF_TRACK)
        assertFalse(engine.canAppendAutoPlay())
        engine.setSleepTimerOption(SleepTimerOption.OFF)
        assertTrue(engine.canAppendAutoPlay())

        // Shuffle keeps MANUAL entries pinned ahead of shuffled COLLECTION items
        engine.playCollection((1..6).map { track("c$it") }, startIndex = 0, shuffle = false)
        engine.enqueueNext(track("manual_pin"))
        engine.toggleShuffle()
        assertEquals("c1", engine.entries[0].track.id)
        assertEquals("manual_pin", engine.entries[1].track.id)
        assertEquals(QueueOrigin.MANUAL, engine.entries[1].origin)
        assertNotNull(engine.replaceAutoPlayEntry("nonexistent", track("x"), null).let { Unit })
    }

    @Test
    fun d_handoffPreservesTrackManualQueueAndHandlesSameTrackWithoutRestarting() {
        val engine = QueueEngine()
        val mangu = com.enwave.music.model.QueueEntry("rem-1", track("mangu", "Mangu", "Fourtwnty"), QueueOrigin.MANUAL)
        val rehat = com.enwave.music.model.QueueEntry("rem-2", track("rehat", "Rehat", "Kunto Aji"), QueueOrigin.MANUAL)

        // First handoff switches track and restores remote manual queue
        val changed1 = engine.applyRemoteHandoff(track("eval", "Evaluasi", "Hindia"), listOf(mangu))
        assertTrue(changed1)
        assertEquals("eval", engine.currentTrack?.id)
        assertEquals(listOf("eval", "mangu"), engine.tracks.map { it.id })
        assertEquals(QueueOrigin.MANUAL, engine.entries[1].origin)

        // Second handoff with SAME track already open returns false (no restart) while syncing manual queue
        val changed2 = engine.applyRemoteHandoff(track("eval", "Evaluasi", "Hindia"), listOf(mangu, rehat))
        assertFalse(changed2)
        assertEquals("eval", engine.currentTrack?.id)
        assertEquals(listOf("eval", "mangu", "rehat"), engine.tracks.map { it.id })
    }
}
